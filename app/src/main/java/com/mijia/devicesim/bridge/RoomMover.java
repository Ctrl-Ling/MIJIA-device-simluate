/*
 * Author: Ctrl-Ling
 * Last Modified At: 2026-12-20 22:40:00 +08:00
 */
package com.mijia.devicesim.bridge;

import android.content.Context;

import com.mijia.devicesim.core.Log;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import de.robv.android.xposed.XposedHelpers;

/**
 * v658：把真实设备挪到另一个房间 —— 走米家自己的插件 API，不写库、不伪造记录。
 *
 * <p>601 字节码证据（classes10.dex，类块起始行 2001205）：
 * <pre>
 *   Lcom/xiaomi/smarthome/device/api/XmPluginHostApi;
 *     instance() : XmPluginHostApi                      PUBLIC STATIC，有实现
 *     moveDevicesToRoom(String, List, Callback) : void  PUBLIC，有实现（虚分派落到
 *                                                      PluginHostApiImpl，classes11.dex）
 *   Lcom/xiaomi/smarthome/device/api/Callback;
 *     onSuccess(Object) : void
 *     onFailure(int, String) : void
 * </pre>
 *
 * <p>v663 补的第二条路（用户实测第一条只回了 no-ack，看不出原因）：插件 API 只是把请求
 * 转给 <b>plugin service 进程</b>，真正干活的是
 * <pre>
 *   PluginService$1.moveDevicesToRoom(String roomId, List dids, IPluginCallback2 cb)
 *     ① roomId 为空 → "roomId is empty"
 *     ② 按 roomId 在 homeroom 缓存里查 Room，查不到 → "no such room"
 *     ③ Room.getParentid() 当 homeId 再查 Home，查不到 → "no such home"
 *     ④ OooOo00.o0000oo().o0ooOO0(Room, List&lt;did&gt;, Collections.emptyList(), q07)
 * </pre>
 * 第 ④ 步在<b>本进程（米家主进程）</b>也能直接调：homeroom 单例与房间缓存主进程里就有
 * （首页的房间 chip 就是它给的）。所以插件那条路失败时，这里按同样的顺序反射调一次 ——
 * 类名按形状找（601 与 623 的混淆名不一定一样），参数里的回调接口用动态代理兜住。
 *
 * <p>只做「同家庭内换房间」。跨家庭搬设备不是这个接口能干的：米家里的设备归属挂在
 * 家庭账号上，换家庭意味着重新绑定/重新分享，没有给插件的入口，这里如实报 unsupported
 * 而不是让用户以为搬成功了。
 */
public final class RoomMover {

    private static final String API = "com.xiaomi.smarthome.device.api.XmPluginHostApi";
    private static final String CALLBACK = "com.xiaomi.smarthome.device.api.Callback";
    private static final String TAG = "RoomMover";
    /** 等插件 API 回调的上限。它只是转发给 plugin service，正常几百毫秒内回。*/
    private static final long WAIT_PLUGIN_MS = 5000L;
    /** 等直连那一步（本地改 + 云端同步）的上限，比转发长一点。*/
    private static final long WAIT_DIRECT_MS = 6000L;

    private static final String ROOM = "com.xiaomi.smarthome.homeroom.model.Room";

    private RoomMover() {
    }

    /**
     * 把 {@code dids} 挪到 {@code roomId}：先走插件 API，不行再直连 homeroom 单例。
     *
     * @return null = 宿主回报成功；否则是给用户看的错误码
     *         （{@code no-room} / {@code plugin: ...} + {@code 直连: ...} 等原文）
     */
    public static String move(Context ctx, String roomId, List<String> dids) {
        if (ctx == null) return "no-context";
        if (roomId == null || roomId.trim().isEmpty()) return "no-room";
        if (dids == null || dids.isEmpty()) return "no-did";
        ClassLoader cl = ctx.getClassLoader();
        if (cl == null) return "no-classloader";

        String pluginErr = moveViaPlugin(cl, roomId, dids);
        if (pluginErr == null) return null;
        Log.w(TAG + " 插件通道没成（" + pluginErr + "），改直连 homeroom 单例");
        String directErr = moveDirect(cl, roomId, dids);
        if (directErr == null) return null;
        // 两条都失败：把两边的原因都留给用户/日志，别只报一个看不出所以然的 no-ack
        return "插件: " + pluginErr + "；直连: " + directErr;
    }

    /* ---------- 第一条：插件 API ---------- */

    private static String moveViaPlugin(ClassLoader cl, String roomId, List<String> dids) {
        try {
            Class<?> apiCls = XposedHelpers.findClass(API, cl);
            Object api = XposedHelpers.callStaticMethod(apiCls, "instance");
            if (api == null) {
                Log.w(TAG + " 拿不到 XmPluginHostApi.instance()，插件通道放弃");
                return "no-host-api";
            }
            Class<?> cbCls = XposedHelpers.findClass(CALLBACK, cl);
            Reply reply = new Reply();
            Object cb = Proxy.newProxyInstance(cl, new Class<?>[]{cbCls}, reply);
            XposedHelpers.callMethod(api, "moveDevicesToRoom", roomId.trim(), dids, cb);
            Log.v(TAG + " moveDevicesToRoom → room=" + roomId + " 设备 " + dids.size() + " 台");
            return reply.result(WAIT_PLUGIN_MS);
        } catch (Throwable t) {
            Log.w(TAG + " 插件通道异常: " + msg(t));
            return "exception:" + msg(t);
        }
    }

    /* ---------- 第二条：直连 homeroom 单例（PluginService 内部做的就是这一步） ---------- */

    /** 601（11.11.x）的 homeroom 单例是混淆名；623（11.10.x）还叫 HomeManager。两个都试。*/
    private static final String HOMEROOM_601 = "com.xiaomi.smarthome.homeroom.OooOo00";
    private static final String HOMEROOM_623 = "com.xiaomi.smarthome.homeroom.HomeManager";

    private static String moveDirect(ClassLoader cl, String roomId, List<String> dids) {
        String a = moveDirect601(cl, roomId, dids);
        if (a == null) return null;
        String b = moveDirect623(cl, roomId, dids);
        if (b == null) return null;
        return a.equals(b) ? a : (a + " / " + b);
    }

    /**
     * 601 形状（classes11.dex 实测）：
     * <pre>
     *   OooOo00.o0000oo() : OooOo00
     *   OooOo00.OooOoOO   : i37（homeroom 缓存）
     *   i37.OooOOOO(String roomId) : Room
     *   OooOo00.o0ooOO0(Room, List&lt;did&gt;, List, q07) : void
     * </pre>
     */
    private static String moveDirect601(ClassLoader cl, String roomId, List<String> dids) {
        try {
            Class<?> mgrCls = XposedHelpers.findClass(HOMEROOM_601, cl);
            Object mgr = XposedHelpers.callStaticMethod(mgrCls, "o0000oo");
            if (mgr == null) return "单例为空";
            Object repo = readField(mgr, "OooOoOO");
            if (repo == null) return "拿不到房间缓存";
            Method findRoom = null;
            for (Method m : repo.getClass().getMethods()) {
                if (m.getParameterTypes().length != 1) continue;
                if (!String.class.equals(m.getParameterTypes()[0])) continue;
                Class<?> rt = m.getReturnType();
                if (rt == null || !ROOM.equals(rt.getName())) continue;
                findRoom = m;
                break;
            }
            if (findRoom == null) return "缓存里没有按 id 取 Room 的方法";
            Object room = findRoom.invoke(repo, roomId.trim());
            if (room == null) return "no such room（缓存里查不到）";
            // (Room, List, List, 接口) → void
            Method move = null;
            for (Method m : mgrCls.getDeclaredMethods()) {
                Class<?>[] p = m.getParameterTypes();
                if (p.length != 4 || !List.class.isAssignableFrom(p[1])
                        || !List.class.isAssignableFrom(p[2]) || !p[3].isInterface()) continue;
                if (!"void".equals(m.getReturnType().getName())) continue;
                if (p[0].getName() == null || !p[0].getName().endsWith("Room")) continue;
                move = m;
                break;
            }
            if (move == null) return "找不到 o0ooOO0 形状的搬运方法";
            move.setAccessible(true);
            Reply reply = new Reply();
            Object cb = Proxy.newProxyInstance(cl, new Class<?>[]{move.getParameterTypes()[3]}, reply);
            move.invoke(mgr, room, new java.util.ArrayList<String>(dids),
                    Collections.emptyList(), cb);
            Log.v(TAG + " homeroom 直连(601) → room=" + roomId + " 设备 " + dids.size() + " 台");
            return reply.result(WAIT_DIRECT_MS);
        } catch (Throwable t) {
            Log.v(TAG + " 直连(601) 不可用: " + msg(t));
            return "601:" + msg(t);
        }
    }

    /**
     * 623 形状（classes10.dex + index 实测）：
     * <pre>
     *   HomeManager.o000OO00() : HomeManager
     *   HomeManager.OoooOo0(String roomId) : Room
     *   HomeManager.OooO0oo(String homeId) : Home
     *   HomeManager.OoooO(Home, Room, List&lt;did&gt;, eyb$o00Ooo) : void
     * </pre>
     * 回调接口两版一样：onSuccess() + OooO00o(int, X)。
     */
    private static String moveDirect623(ClassLoader cl, String roomId, List<String> dids) {
        try {
            Class<?> mgrCls = XposedHelpers.findClass(HOMEROOM_623, cl);
            Object mgr = XposedHelpers.callStaticMethod(mgrCls, "o000OO00");
            if (mgr == null) return "单例为空";
            Method findRoom = null;
            for (Method m : mgrCls.getMethods()) {
                if (m.getParameterTypes().length != 1) continue;
                if (!String.class.equals(m.getParameterTypes()[0])) continue;
                Class<?> rt = m.getReturnType();
                if (rt == null || !ROOM.equals(rt.getName())) continue;
                findRoom = m;
                break;
            }
            if (findRoom == null) return "没有按 id 取 Room 的方法";
            Object room = findRoom.invoke(mgr, roomId.trim());
            if (room == null) return "no such room（缓存里查不到）";

            // Home：优先按 Room.getParentid() 查，查不到就用当前家庭
            Object home = null;
            try {
                Object homeId = room.getClass().getMethod("getParentid").invoke(room);
                if (homeId instanceof String && !((String) homeId).isEmpty()) {
                    for (Method m : mgrCls.getMethods()) {
                        if (m.getParameterTypes().length != 1) continue;
                        if (!String.class.equals(m.getParameterTypes()[0])) continue;
                        Class<?> rt = m.getReturnType();
                        if (rt == null || !rt.getName().endsWith("model.Home")) continue;
                        home = m.invoke(mgr, homeId);
                        if (home != null) break;
                    }
                }
            } catch (Throwable ignored) {
            }
            if (home == null) {
                for (Method m : mgrCls.getMethods()) {
                    if (m.getParameterTypes().length != 0) continue;
                    Class<?> rt = m.getReturnType();
                    if (rt == null || !rt.getName().endsWith("model.Home")) continue;
                    home = m.invoke(mgr);
                    if (home != null) break;
                }
            }
            if (home == null) return "拿不到家庭对象";

            Method move = null;
            for (Method m : mgrCls.getDeclaredMethods()) {
                Class<?>[] p = m.getParameterTypes();
                if (p.length != 4 || !List.class.isAssignableFrom(p[2]) || !p[3].isInterface()) continue;
                if (!"void".equals(m.getReturnType().getName())) continue;
                if (p[0].getName() == null || !p[0].getName().endsWith("model.Home")) continue;
                if (p[1].getName() == null || !p[1].getName().endsWith("model.Room")) continue;
                move = m;
                break;
            }
            if (move == null) return "找不到 OoooO 形状的搬运方法";
            move.setAccessible(true);
            Reply reply = new Reply();
            Object cb = Proxy.newProxyInstance(cl, new Class<?>[]{move.getParameterTypes()[3]}, reply);
            move.invoke(mgr, home, room, new java.util.ArrayList<String>(dids), cb);
            Log.v(TAG + " homeroom 直连(623) → room=" + roomId + " 设备 " + dids.size() + " 台");
            return reply.result(WAIT_DIRECT_MS);
        } catch (Throwable t) {
            Log.v(TAG + " 直连(623) 不可用: " + msg(t));
            return "623:" + msg(t);
        }
    }

    private static Object readField(Object owner, String name) {
        Class<?> c = owner.getClass();
        while (c != null) {
            try {
                Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                return f.get(owner);
            } catch (NoSuchFieldException ignored) {
                c = c.getSuperclass();
            } catch (Throwable t) {
                return null;
            }
        }
        return null;
    }

    /**
     * 宿主回调的统一接法：两条通道的回调形状不一样（Callback / q07），但都是
     * 「成功一个无参或带参方法 + 失败一个带 code 的方法」。这里只认语义，不认名字。
     */
    private static final class Reply implements java.lang.reflect.InvocationHandler {

        private final CountDownLatch done = new CountDownLatch(1);
        private volatile boolean ok;
        private volatile String err = "";

        /** 等到回调或超时，返回 null（成功）/ 错误串。*/
        String result(long waitMs) {
            try {
                if (!done.await(waitMs, TimeUnit.MILLISECONDS)) {
                    Log.w(TAG + " 等回调超时（" + waitMs + "ms）");
                    return "no-ack(" + waitMs + "ms)";
                }
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                return "interrupted";
            }
            return ok ? null : (err.isEmpty() ? "host-returned-fail" : err);
        }

        @Override
        public Object invoke(Object proxy, Method method, Object[] args) {
            String n = method == null ? "" : method.getName();
            // 反射代理必须自己接住这三个 Object 方法，否则 equals/hashCode 一被调用就抛
            if ("hashCode".equals(n)) return System.identityHashCode(proxy);
            if ("equals".equals(n)) return proxy == (args == null ? null : args[0]);
            if ("toString".equals(n)) return "mijia-sim-room-callback";
            if (n != null && (n.contains("onSuccess") || "onRequestSuccess".equals(n))) {
                ok = true;
                done.countDown();
                return null;
            }
            if (n != null && (n.contains("Fail") || n.contains("fail") || n.contains("Error"))) {
                ok = false;
                err = describe(args);
                done.countDown();
                return null;
            }
            // q07 的失败方法叫 OooO00o(int, ek5)：名字认不出，按「有 int 参数」判失败
            if (args != null && args.length > 0 && args[0] instanceof Integer) {
                ok = false;
                err = describe(args);
                done.countDown();
                return null;
            }
            // 其余（无参且不是 success 的）当成功处理：宿主没有更细的语义了
            ok = true;
            done.countDown();
            return null;
        }

        private static String describe(Object[] args) {
            if (args == null || args.length == 0) return "";
            StringBuilder sb = new StringBuilder();
            for (Object a : args) {
                if (a == null) continue;
                String s = String.valueOf(a);
                if (s.isEmpty()) continue;
                if (sb.length() > 0) sb.append(' ');
                sb.append(s);
            }
            return sb.toString();
        }
    }

    private static String msg(Throwable t) {
        return t == null ? "null" : t.getClass().getSimpleName() + ": " + t.getMessage();
    }
}

/*
 * Author: Ctrl-Ling
 * Last Modified At: 2026-12-20 15:20:00 +08:00
 */
package com.mijia.devicesim.bridge;

import android.content.Context;

import com.mijia.devicesim.core.Log;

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
 * <p>这几个类都是米家<b>公开给第三方插件</b>的 API（包名 {@code device.api}），按设计
 * 不参与 R8 混淆，所以用类名 + 方法名反射是稳的 —— 和 {@link HostApiCaller} 同一套前提。
 *
 * <p>只做「同家庭内换房间」。跨家庭搬设备不是这个接口能干的：米家里的设备归属挂在
 * 家庭账号上，换家庭意味着重新绑定/重新分享，没有给插件的入口，这里如实报 unsupported
 * 而不是让用户以为搬成功了。
 */
public final class RoomMover {

    private static final String API = "com.xiaomi.smarthome.device.api.XmPluginHostApi";
    private static final String CALLBACK = "com.xiaomi.smarthome.device.api.Callback";
    private static final String TAG = "RoomMover";
    /** 等宿主回调的上限。米家这条链是「本地改 + 云端同步」，正常几百毫秒内回。*/
    private static final long WAIT_MS = 4000L;

    private RoomMover() {
    }

    /**
     * 把 {@code dids} 挪到 {@code roomId}。
     *
     * @return null = 宿主回报成功；否则是给用户看的错误码
     *         （{@code no-host-api} / {@code host-api-failed} / {@code timeout} / 宿主原文）
     */
    public static String move(Context ctx, String roomId, List<String> dids) {
        if (ctx == null) return "no-context";
        if (roomId == null || roomId.trim().isEmpty()) return "no-room";
        if (dids == null || dids.isEmpty()) return "no-did";
        ClassLoader cl = ctx.getClassLoader();
        if (cl == null) return "no-classloader";
        try {
            Class<?> apiCls = XposedHelpers.findClass(API, cl);
            Object api = XposedHelpers.callStaticMethod(apiCls, "instance");
            if (api == null) {
                Log.w(TAG + " 拿不到 XmPluginHostApi.instance()，移动请求无法发出");
                return "no-host-api";
            }
            final CountDownLatch done = new CountDownLatch(1);
            final boolean[] ok = {false};
            final String[] err = {""};
            Class<?> cbCls = XposedHelpers.findClass(CALLBACK, cl);
            Object cb = java.lang.reflect.Proxy.newProxyInstance(cl, new Class<?>[]{cbCls},
                    (proxy, method, args) -> {
                        String n = method == null ? "" : method.getName();
                        if ("onSuccess".equals(n)) {
                            ok[0] = true;
                            done.countDown();
                            return null;
                        }
                        if ("onFailure".equals(n)) {
                            if (args != null && args.length > 1 && args[1] != null) {
                                err[0] = String.valueOf(args[1]);
                            } else if (args != null && args.length > 0) {
                                err[0] = String.valueOf(args[0]);
                            }
                            done.countDown();
                            return null;
                        }
                        // 反射代理必须自己接住这三个 Object 方法，否则 equals/hashCode
                        // 一被调用就抛 —— 宿主侧可能拿它做 map 键
                        if ("hashCode".equals(n)) return System.identityHashCode(proxy);
                        if ("equals".equals(n)) return proxy == args[0];
                        if ("toString".equals(n)) return "mijia-sim-room-callback";
                        return null;
                    });
            XposedHelpers.callMethod(api, "moveDevicesToRoom", roomId.trim(), dids, cb);
            Log.v(TAG + " moveDevicesToRoom → room=" + roomId + " 设备 " + dids.size() + " 台");
            if (!done.await(WAIT_MS, TimeUnit.MILLISECONDS)) {
                Log.w(TAG + " 等 moveDevicesToRoom 回调超时（" + WAIT_MS + "ms），按未完成处理");
                return "timeout";
            }
            if (ok[0]) {
                Log.v(TAG + " 移动成功：" + dids.size() + " 台 → " + roomId);
                return null;
            }
            Log.w(TAG + " 移动被宿主拒绝：" + err[0]);
            return err[0].isEmpty() ? "host-api-failed" : err[0];
        } catch (Throwable t) {
            Log.w(TAG + " 移动异常: " + HookMsg(t));
            return "host-api-failed";
        }
    }

    private static String HookMsg(Throwable t) {
        return t == null ? "null" : t.getClass().getSimpleName() + ": " + t.getMessage();
    }
}

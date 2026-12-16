/*
 * Author: WorkBuddy
 * Last Modified At: 2026-11-28 18:45:00 +08:00
 */
package com.mijia.devicesim.core;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 「家庭维度」的公共判定，跑在米家进程里被各注入 Hook 共用。
 *
 * <p>解决三件事：
 * <ol>
 *   <li>设备的 {@code homeId} 归属判定：留空 = 所有家庭（兼容老配置），填了就只进那一个家庭；</li>
 *   <li>运行时的 roomId → homeId 反查表：Home#getRoomList() 时建立，
 *       让只拿到 Room / roomId 的 Hook 也能按家庭过滤；</li>
 *   <li>把米家真实家庭+房间清单汇总成 homes.json 推给模块界面，供「所属家庭 / 所属房间」选择。</li>
 * </ol>
 *
 * <p>纯 Java + org.json，Hook 进程和界面进程都能加载；任何一步失败都吞掉，绝不把米家带崩。
 */
public final class HomeScope {

    private HomeScope() {
    }

    /** roomId → homeId，Home#getRoomList() 时填充。*/
    private static final Map<String, String> sRoomHome = new ConcurrentHashMap<>();

    /**
     * did → homeId，Home#getAllDids()/getDids() 时填充。
     *
     * <p>真设备 bean 往往不带 homeId/roomId，单靠设备对象读不到家庭归属。
     * 改从「Home 的 did 名单」反查：遍历每个家庭的 did 集合，把 did 归到该 homeId。
     * 切家庭时 getAllDids 会重新触发，累积表不会丢。
     */
    private static final Map<String, String> sDeviceHome = new ConcurrentHashMap<>();

    /**
     * 最近一次被米家访问的家庭 id（v348）。
     *
     * <p>共享设备（如被别人共享进来的设备）往往不在任何家庭的 getAllDids() 名单里，
     * 设备 bean 也不带 homeId，导致归属为空、被界面当成「所有家庭可见」。
     * 用户是在某个家庭里看到它的，那个家庭就是它的归属：这里记住最近访问的家庭，
     * 采集时给空归属设备补上。
     */
    private static volatile String sLastHomeId;

    /**
     * v352：是否已完成一轮「全家庭」did 名单扫描。
     *
     * <p>共享设备的判定前提是「所有家庭的 did 名单都采全了，某台设备仍不在其中」。
     * 模块更新/米家重启的瞬间映射表是空的，此时若把查不到归属的设备一律标成共享，
     * 就会把全部真设备塞进「共享设备」分组（用户反馈的 bug）。所以加这道闸：
     * 扫描完成前查不到归属就留空（界面归「全部家庭」，照常可见），只有扫描完成后
     * 仍查不到的才判为共享。手动点开家庭首页本来就会触发 getAllDids，行为不受影响。
     */
    private static volatile boolean sAllHomesScanned;

    /** 每个家庭上次登记的 did 名单签名 {count,sum,xor}，内容不变就不重复 put/落盘（卡顿治理）。*/
    private static final Map<String, long[]> sHomeDidSig = new ConcurrentHashMap<>();

    public static void setAllHomesScanned(boolean value) {
        sAllHomesScanned = value;
    }

    public static boolean isAllHomesScanned() {
        return sAllHomesScanned;
    }

    /** homeId → 家庭信息（名字 + 房间列表），跨多次 getRoomList 累积。*/
    private static final Map<String, JSONObject> sHomes = new LinkedHashMap<>();
    private static volatile String sHomesJson;

    public static void rememberRoom(String roomId, String homeId) {
        if (roomId == null || roomId.isEmpty() || homeId == null || homeId.isEmpty()) return;
        sRoomHome.put(roomId, homeId);
    }

    public static String homeIdOfRoom(Object room, String idFieldValue) {
        if (room != null) {
            try {
                String v = XposedBridgeFieldReader.readString(room, "homeId");
                if (v != null && !v.isEmpty()) return v;
            } catch (Throwable ignored) {
            }
        }
        return idFieldValue == null ? null : sRoomHome.get(idFieldValue);
    }

    public static String homeIdOfRoomId(String roomId) {
        return roomId == null ? null : sRoomHome.get(roomId);
    }

    /**
     * 记录一个家庭的 did 名单：did → homeId。did 元素可能是字符串或 bean。
     *
     * <p>v352：带「是否更新 lastHomeId」开关的版本。
     *
     * <p>自动全家庭扫描会依次点亮每个家庭，若每家都覆盖 lastHomeId，最后一家会被误当成
     * 「用户当前所在家庭」，把真正没归属的设备判到那一家。所以扫描路径传 false。
     *
     * <p>另外加名单签名缓存：米家首页刷新时 getAllDids/getDids 调用极频繁，名单内容不变
     * 就跳过整段 put + 落盘，这是「hook 后米家卡顿」的主要来源之一。
     */
    public static void rememberDeviceHomes(String homeId, Collection<?> dids, boolean updateLast) {
        if (homeId == null || homeId.trim().isEmpty() || dids == null) return;
        // 名单签名：顺序无关的 count/sum/xor，避免每次遍历都重建整张表
        long count = 0, sum = 0, xor = 0;
        for (Object d : dids) {
            String did = stringOfDid(d);
            if (did == null || did.isEmpty()) continue;
            count++;
            long h = did.hashCode();
            sum += h;
            xor ^= h;
        }
        long[] sig = new long[]{count, sum, xor};
        long[] prev = sHomeDidSig.get(homeId);
        if (prev != null && prev[0] == sig[0] && prev[1] == sig[1] && prev[2] == sig[2]) return;
        sHomeDidSig.put(homeId, sig);
        // v421：家庭名单变化 = 切家庭测量窗口起点（只开计数，不碰原有归属逻辑）
        SwitchPerfProbe.onHomeChanged(homeId, (int) count);

        if (updateLast) sLastHomeId = homeId;   // 最近访问的家庭，供空归属（共享）设备补位
        boolean added = false;
        for (Object d : dids) {
            String did = stringOfDid(d);
            if (did != null && !did.isEmpty()) {
                String old = sDeviceHome.put(did, homeId);
                if (!homeId.equals(old)) added = true;
            }
        }
        // v351：映射新增/变化时落盘，进程重启后无需再手动切家庭即可纠正归属。
        if (added) {
            persistDeviceHomes();
            sDeviceHomesChanged = true;
        }
    }

    /** v352：映射本次是否有新增（供节流纠正归属用），读取后清零。*/
    private static volatile boolean sDeviceHomesChanged;

    public static boolean consumeDeviceHomesChanged() {
        boolean v = sDeviceHomesChanged;
        sDeviceHomesChanged = false;
        return v;
    }

    /** v351：把 did→homeId 映射写进持久化文件（做在 root 目录，和 realdevs.json 同源）。*/
    private static void persistDeviceHomes() {
        try {
            JSONObject obj = new JSONObject();
            for (java.util.Map.Entry<String, String> e : sDeviceHome.entrySet()) {
                obj.put(e.getKey(), e.getValue());
            }
            if (obj.length() == 0) return;
            ConfigChannel.writeRootFile(Consts.FILE_DID_HOMES, obj.toString());
        } catch (Throwable t) {
            Log.v("did→家庭映射落盘跳过: " + t);
        }
    }

    /**
     * v351：进程启动时恢复 did→homeId 映射。
     *
     * <p>过去映射表纯内存，米家/模块一重启就空；真设备清单从磁盘恢复时带着上次
     * 误标的 shared 标记，因为查不到归属无法纠正，用户必须手动把每个家庭切一遍
     * 才恢复正常。这里先把映射读回来，种子补全与清单恢复即可当场纠正。
     */
    public static void restoreDeviceHomesFromDisk() {
        try {
            String json = ConfigChannel.rootFile(Consts.FILE_DID_HOMES);
            if (json == null || json.trim().isEmpty()) return;
            JSONObject obj = new JSONObject(json);
            java.util.Iterator<String> keys = obj.keys();
            int n = 0;
            while (keys.hasNext()) {
                String did = keys.next();
                String home = obj.optString(did, "");
                if (did.isEmpty() || home.isEmpty()) continue;
                sDeviceHome.put(did, home);
                if (sLastHomeId == null) sLastHomeId = home;
                n++;
            }
            Log.d("did→家庭映射已从磁盘恢复: " + n + " 条");
        } catch (Throwable t) {
            Log.v("did→家庭映射恢复跳过: " + t);
        }
    }

    /**
     * did → homeId；真设备清单采集时用它补设备 bean 读不到的家庭归属。
     *
     * <p>v350：米家的多路开关在 did 名单里登记的是**主 did**（如 2189294185），
     * 而设备集合里出现的是**子 did**（2189294185.s2/.s3…）。精确匹配不到时去掉
     * {@code .sN} 后缀回退到主 did，否则这批子设备会被当成「不在任何家庭名单」
     * 而误判成共享设备。
     */
    public static String homeIdOfDevice(String did) {
        if (did == null) return null;
        String exact = sDeviceHome.get(did);
        if (exact != null && !exact.isEmpty()) return exact;
        int dot = did.lastIndexOf(".s");
        if (dot > 0 && dot + 2 <= did.length()) {
            String main = did.substring(0, dot);
            String viaMain = sDeviceHome.get(main);
            if (viaMain != null && !viaMain.isEmpty()) return viaMain;
        }
        return exact;
    }

    /** 最近访问的家庭 id；共享设备等没进 did 名单的设备靠它补归属。*/
    public static String lastHomeId() {
        return sLastHomeId;
    }

    private static String stringOfDid(Object d) {
        if (d == null) return null;
        if (d instanceof String) {
            // v579：原来 trim() 调两次 = 名单每元素多一次整串复制（首页 getDids 每帧都进）
            String s = ((String) d).trim();
            return s.isEmpty() ? null : s;
        }
        // 少数实现里 did 是 bean，取常见的 did 字段
        try {
            java.lang.reflect.Method m = getDidMethod(d.getClass());
            if (m == null) return null;
            Object v = m.invoke(d);
            if (v != null) {
                String s = String.valueOf(v).trim();
                return s.isEmpty() ? null : s;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /**
     * v579：{@code getDid} 反射方法按类缓存。
     *
     * <p>名单里 did 是 bean 时，原来每个元素都要走一次 {@code Class.getMethod}（内部要
     * 查方法表 + 复制成员数组）。首页刷新时同一批 bean 会被反复遍历，缓存后只剩 invoke。
     * 用 Map 存「方法或空标记」，找不到的类也记下来，避免每次重试。
     */
    private static final java.util.Map<Class<?>, Object> sGetDidMethods =
            java.util.Collections.synchronizedMap(new java.util.HashMap<Class<?>, Object>());
    private static final Object NO_GET_DID = new Object();

    private static java.lang.reflect.Method getDidMethod(Class<?> cls) {
        Object cached = sGetDidMethods.get(cls);
        if (cached == null) {
            java.lang.reflect.Method m;
            try {
                m = cls.getMethod("getDid");
            } catch (Throwable t) {
                m = null;
            }
            cached = m == null ? NO_GET_DID : m;
            sGetDidMethods.put(cls, cached);
        }
        return cached == NO_GET_DID ? null : (java.lang.reflect.Method) cached;
    }

    /** {@code trim()} 但空白本来就干净时直接返回原串，省一次整串复制。*/
    private static String trimIfNeeded(String s) {
        if (s == null || s.isEmpty()) return s;
        char first = s.charAt(0);
        char last = s.charAt(s.length() - 1);
        boolean padFirst = first <= ' ';
        boolean padLast = last <= ' ';
        if (!padFirst && !padLast) return s;
        return s.trim();
    }

    /**
     * 设备是否属于当前这个家庭。
     * <ul>
     *   <li>设备 homeId 留空 → 所有家庭都进（老配置行为，避免升级后设备凭空消失）；</li>
     *   <li>当前家庭 id 读不到 → 不筛（宁可多显示，不可少显示）；</li>
     *   <li>两边都有值 → 必须相等。</li>
     * </ul>
     */
    public static boolean deviceMatchesHome(SimDevice d, String currentHomeId) {
        if (d == null) return false;
        SwitchPerfProbe.onDeviceMatch();   // v421：逐台归属判定计数（切家庭线性开销）
        // v579：这条按设备逐个调用（首页每次刷新 × 每台），trim 只在真有空白时才复制
        String want = trimIfNeeded(d.homeId);
        if (want == null || want.isEmpty()) return true;
        String cur = trimIfNeeded(currentHomeId);
        if (cur == null || cur.isEmpty()) return true;
        return want.equals(cur);
    }

    /** 记录一个家庭（名字 + 房间），并在内容变化时推 homes.json 给模块界面。*/
    public static void captureHome(Context ctx, String homeId, String homeName, JSONArray rooms) {
        if (homeId == null || homeId.trim().isEmpty()) return;
        try {
            JSONObject old = sHomes.get(homeId);
            JSONObject entry = new JSONObject();
            entry.put("id", homeId);
            entry.put("name", homeName == null || homeName.trim().isEmpty() ? ("家庭 " + homeId) : homeName.trim());
            // v352：getId/did 名单触发时传 null 房间，保留上次 getRoomList 采到的房间，
            // 别覆盖成空数组（否则模块界面「所属房间」列表会突然清空）。
            if (rooms != null && rooms.length() > 0) {
                entry.put("rooms", rooms);
            } else if (old != null) {
                entry.put("rooms", old.optJSONArray("rooms"));
            } else {
                entry.put("rooms", new JSONArray());
            }
            // 内容完全没变就不 put，减少高频触发时的对象 churn
            if (old != null && old.toString().equals(entry.toString())) return;
            sHomes.put(homeId, entry);

            if (rooms != null) {
                for (int i = 0; i < rooms.length(); i++) {
                    JSONObject r = rooms.optJSONObject(i);
                    if (r == null) continue;
                    rememberRoom(r.optString("id"), homeId);
                }
            }
            publish(ctx);
        } catch (Throwable t) {
            Log.v("HomeScope 家庭记录跳过: " + t);
        }
    }

    /** 汇总已见过的所有家庭写进 homes.json；内容没变就不写，避免刷屏。*/
    public static void publish(Context ctx) {
        if (ctx == null) return;
        try {
            JSONArray arr = new JSONArray();
            for (JSONObject o : sHomes.values()) arr.put(o);
            String json = arr.toString();
            if (json.equals(sHomesJson)) return;
            if (ConfigChannel.writeHomes(ctx, json)) sHomesJson = json;
        } catch (Throwable t) {
            Log.v("HomeScope homes.json 推送失败: " + t);
        }
    }

    /**
     * 极小的反射读字符串工具：不想让 HomeScope 依赖 xposed 的 XposedHelpers
     * （界面进程也加载这个类，那边没有 Xposed 运行时）。
     */
    private static final class XposedBridgeFieldReader {
        static String readString(Object target, String name) {
            if (target == null) return null;
            Class<?> c = target.getClass();
            while (c != null && c != Object.class) {
                try {
                    java.lang.reflect.Field f = c.getDeclaredField(name);
                    f.setAccessible(true);
                    Object v = f.get(target);
                    if (v == null) return null;
                    String s = String.valueOf(v);
                    return s.isEmpty() ? null : s;
                } catch (NoSuchFieldException e) {
                    c = c.getSuperclass();
                } catch (Throwable t) {
                    return null;
                }
            }
            return null;
        }
    }
}

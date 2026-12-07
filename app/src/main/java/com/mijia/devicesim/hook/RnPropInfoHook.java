/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-04 01:07:30 +08:00
 */
package com.mijia.devicesim.hook;

import android.content.Context;

import com.mijia.devicesim.core.ConfigRepository;
import com.mijia.devicesim.core.CallLog;
import com.mijia.devicesim.core.Consts;
import com.mijia.devicesim.core.DeviceStateStore;
import com.mijia.devicesim.core.HookReport;
import com.mijia.devicesim.core.Log;
import com.mijia.devicesim.core.MiotSpec;
import com.mijia.devicesim.core.SimDevice;

import org.json.JSONObject;

import java.lang.reflect.Method;
import java.util.Map;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * RN 详情页初始状态：用状态机的值重写 {@code Device.doGetConstants} 里的 {@code propInfo}。
 *
 * <p>这个灯的面板是 RN 插件页（:plugin0）。实测进页面只读一次 NativeModule 的
 * {@code doGetConstants}，里面的 {@code currentDevice.propInfo} 是米家云端缓存描出来的
 * 空壳（值全是空串），页面把开关画成「关」、亮度画成 spec 最小值。页面自身**不发**
 * {@code /miotspec/prop/get}，也不发 {@code get_properties}（18:57 实测整页只发
 * batchdevicedatas + prop/set），所以属性读取层接得再好也没人问 —— 只能在这份初始常量上改。
 *
 * <p>v376 的做法：不再往原来的 WritableNativeMap 里硬塞（putString 打进去读不回来），
 * 而是用 RN 自己的 {@code Arguments.createMap()} 造一张新的 WritableNativeMap，
 * 把 currentDevice 的其它字段按类型原样搬过去，再把 propInfo 换成状态机的值。
 * 换进去的仍是 RN 原生 Map（不是 Java Map），常量转换不会再炸成黑屏。
 *
 * <p>只对启用中的模拟 did 生效；真设备原样放行。
 */
public final class RnPropInfoHook {

    private static final String GROUP = "rnpropinfo";
    private static final String CL_DEVICE =
            "com.xiaomi.smarthome.framework.plugin.rn.nativemodule.MIOTDeviceModuleCore";
    private static final String KEY = "propInfo";
    private static final String KEY_ALT = "mPropInfo";

    private RnPropInfoHook() {
    }

    public static void install(XC_LoadPackage.LoadPackageParam lpparam) {
        Class<?> cls = HookUtil.findClassQuiet(CL_DEVICE, lpparam.classLoader);
        if (cls == null) {
            HookReport.skip(GROUP, CL_DEVICE, "类未加载（非 RN 进程）");
            return;
        }
        int n = HookSniper.hookOnClass(cls, GROUP, new String[]{"doGetConstants"},
                HookSniper.Shape.anyArgs(null), "doGetConstants", PATCH);
        // v385：常量里的 propInfo 是从 RN 运行时持有的 DeviceStat 现取的，光改常量 Map
        // 在 11.10.623 上写不回去（回读还是空串）。直接在源头把这个 DeviceStat 的
        // propInfo 字段换成状态机快照，常量、getDevice()、字段读取三条路一起正。
        int m = HookSniper.hook(lpparam.classLoader, GROUP, CL_RUNTIME,
                new String[]{"Oooooo"},
                HookSniper.Shape.of(null, "DeviceStat", null, null, "int", "boolean"),
                "RNRuntime.Oooooo", PATCH_STAT);
        // 实测 11.10.623 的运行时复用路径不经过 Oooooo（字段由静态 setter 直接写），
        // 但每个 NativeModule 都会 getDevice() 拿同一份 DeviceStat —— 在出口补一次最稳。
        int g = HookSniper.hook(lpparam.classLoader, GROUP, CL_BASE,
                new String[]{"getDevice"},
                HookSniper.Shape.noArgs(null), "Base.getDevice", PATCH_GET_DEVICE);
        HookReport.ok(GROUP, CL_DEVICE, "RN 初始属性注入 " + n + " 个挂点, DeviceStat " + (m + g));
        Log.d("RnPropInfo 已接入: " + n + " 个常量挂点, " + (m + g) + " 个 DeviceStat 挂点");
    }

    private static final String CL_RUNTIME = "com.xiaomi.smarthome.framework.plugin.rn.RNRuntime";
    private static final String CL_BASE =
            "com.xiaomi.smarthome.framework.plugin.rn.nativemodule.MIOTBaseJavaModule";

    /** getDevice() 的出口：返回同一份 DeviceStat，顺手把 propInfo 换成状态机快照。*/
    private static final XC_MethodHook PATCH_GET_DEVICE = new XC_MethodHook() {
        @Override
        protected void afterHookedMethod(MethodHookParam param) {
            try {
                patchDeviceStat(param.getResult());
            } catch (Throwable t) {
                Log.v("RN getDevice 注入放行: " + HookUtil.shortMsg(t));
            }
        }
    };

    /** 运行时初始化时拿到的 DeviceStat：把 propInfo 换成状态机快照再放进去。*/
    private static final XC_MethodHook PATCH_STAT = new XC_MethodHook() {
        @Override
        protected void beforeHookedMethod(MethodHookParam param) {
            try {
                if (param.args == null || param.args.length == 0) return;
                patchDeviceStat(param.args[0]);
            } catch (Throwable t) {
                Log.v("RN DeviceStat 注入放行: " + HookUtil.shortMsg(t));
            }
        }
    };

    /** 把 DeviceStat.propInfo 换成启用中模拟设备的状态机快照；真设备原样放行。*/
    private static void patchDeviceStat(Object stat) {
        if (stat == null) return;
        String did = null;
        try {
            Object d = XposedHelpers.getObjectField(stat, "did");
            if (d instanceof String) did = (String) d;
        } catch (Throwable ignored) {
            // 字段改了名就退回 getter
        }
        if (did == null) {
            try {
                Object d = XposedHelpers.callMethod(stat, "getDid");
                if (d instanceof String) did = (String) d;
            } catch (Throwable ignored) {
            }
        }
        if (did == null || !Consts.isSimulatedDid(did)) return;
        SimDevice dev = ConfigRepository.current().findEnabledByDid(did);
        if (dev == null) return;
        Context ctx = DeviceListHook.context();
        if (ctx == null) return;
        MiotSpec spec = DeviceListHook.specOf(dev);
        if (spec == null) return;
        JSONObject info = DeviceStateStore.propInfo(ctx, dev, spec);
        XposedHelpers.setObjectField(stat, "propInfo", info);
        // v400：像门锁一样把「已连接」写死。门锁详情页能操作，除了完整 GATT 模拟，
        // 还因为 DeviceBeanFactory 造的 Bean 上 isOnline/isConnected=true；而 RN 插件
        // 详情页用的这份 DeviceStat 是另一份（RNRuntime/getDevice 拿到的），此前只改了
        // propInfo，连接字段仍是云端缓存的 false → 插件 JS 判定未连接、卡「连接中…」。
        // 这里对模拟设备把所有常见的连接/在线字段按类型强制写 true/已连接值，真设备放行。
        int n = forceConnected(stat);
        String connSummary = "did=" + did + " fields=" + n;
        if (sConnLogged.add(did)) {
            try {
                CallLog.record(ctx, CallLog.OP_GET, did, dev.model, "devstat-online",
                        "patch", connSummary, 0L, "rn-devicestat-online");
            } catch (Throwable ignored) {
            }
        }
        Log.d("RN DeviceStat 连接字段写死: " + connSummary);
        Log.d("RN DeviceStat.propInfo 注入: " + did + " " + info.optJSONObject("2:1"));
    }

    /**
     * v400：把 DeviceStat 上所有能找到的连接/在线字段写成「已连接」。
     * 兼容 boolean / int / String / Boolean 多种形态，字段不存在就跳过（不同米家版本字段名不一）。
     * 返回实际写入的字段个数，便于诊断埋点确认是否命中。
     */
    private static int forceConnected(Object stat) {
        // boolean / Boolean 字段：直接 true
        String[] boolFields = {
                "isOnline", "online", "isConnected", "connected", "isConnect", "onLine",
                "isOnlineAdvance", "onlineAdvance", "bleConnected", "isBleConnected"
        };
        // int / long 字段：常见的连接态枚举，1 通常表示已连接
        String[] intFields = {
                "connectState", "connectionState", "connect_status", "onlineStatus",
                "deviceState", "state"
        };
        int written = 0;
        for (String f : boolFields) {
            try {
                java.lang.reflect.Field fld = findFieldAnywhere(stat.getClass(), f);
                if (fld == null) continue;
                fld.setAccessible(true);
                Class<?> t = fld.getType();
                if (t == boolean.class || t == Boolean.class) fld.set(stat, Boolean.TRUE);
                else if (t == int.class || t == Integer.class) fld.set(stat, Integer.valueOf(1));
                else if (t == String.class) fld.set(stat, "true");
                else continue;
                written++;
            } catch (Throwable ignored) {
            }
        }
        for (String f : intFields) {
            try {
                java.lang.reflect.Field fld = findFieldAnywhere(stat.getClass(), f);
                if (fld == null) continue;
                Class<?> t = fld.getType();
                if (t != int.class && t != Integer.class && t != long.class && t != Long.class) continue;
                fld.setAccessible(true);
                fld.set(stat, t == long.class || t == Long.class ? Long.valueOf(2) : Integer.valueOf(2));
                written++;
            } catch (Throwable ignored) {
            }
        }
        return written;
    }

    /**
     * v400：在 RN WritableMap（currentDevice 容器）里把连接相关 key 写成已连接。
     * 同时支持 Java Map 和 com.facebook.react.bridge.WritableMap。
     */
    private static int forceConnectedInMap(Object container) {
        if (container == null) return 0;
        int n = 0;
        String[] boolKeys = {"isOnline", "online", "isConnected", "connected", "isConnect", "onLine"};
        String[] intKeys = {"connectState", "connectionState", "onlineStatus", "deviceState", "pid"};
        for (String k : boolKeys) {
            if (putBool(container, k, true)) n++;
        }
        for (String k : intKeys) {
            // pid 特殊：设备类型标识，不能乱改成 2，跳过
            if ("pid".equals(k)) continue;
            if (putInt(container, k, 2)) n++;
        }
        return n;
    }

    private static boolean putBool(Object container, String key, boolean value) {
        try {
            if (container instanceof Map) {
                ((Map<Object, Object>) container).put(key, value);
                return true;
            }
            Method m = container.getClass().getMethod("putBoolean", String.class, boolean.class);
            m.setAccessible(true);
            m.invoke(container, key, value);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private static boolean putInt(Object container, String key, int value) {
        try {
            if (container instanceof Map) {
                ((Map<Object, Object>) container).put(key, value);
                return true;
            }
            Method m = container.getClass().getMethod("putInt", String.class, int.class);
            m.setAccessible(true);
            m.invoke(container, key, value);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 沿类继承链找字段（DeviceStat 的字段可能定义在父类）。 */
    private static java.lang.reflect.Field findFieldAnywhere(Class<?> cls, String name) {
        for (Class<?> c = cls; c != null && c != Object.class; c = c.getSuperclass()) {
            try {
                return c.getDeclaredField(name);
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static final XC_MethodHook PATCH = new XC_MethodHook() {
        @Override
        protected void afterHookedMethod(MethodHookParam param) {
            try {
                Object result = param.getResult();
                if (!(result instanceof Map)) return;
                Map<?, ?> root = (Map<?, ?>) result;

                String did = didOf(param);
                if (did == null) did = didInMap(root);
                if (did == null) {
                    Log.v("RN 常量未识别 did: " + brief(param.args));
                    return;
                }
                if (!Consts.isSimulatedDid(did)) return;
                SimDevice dev = ConfigRepository.current().findEnabledByDid(did);
                if (dev == null) return;

                Object container = root.get("currentDevice");
                Object containerKey = "currentDevice";
                if (container == null) {
                    for (Map.Entry<?, ?> e : root.entrySet()) {
                        if (e.getValue() != null && writable(e.getValue())) {
                            container = e.getValue();
                            containerKey = e.getKey();
                            break;
                        }
                    }
                }
                if (container == null) return;

                Context ctx = DeviceListHook.context();
                MiotSpec spec = DeviceListHook.specOf(dev);
                JSONObject raw = DeviceStateStore.propInfo(ctx, dev, spec);
                String json = stringify(raw, spec).toString();
                logPropInfo(ctx, did, dev, raw);

                Object rebuilt = rebuild(container, json);
                if (rebuilt != null) {
                    // v400：RN 初始常量里的 isOnline/connected 也写死成已连接，
                    // 和 DeviceStat 对象那一份双保险——插件 JS 不管从哪条拿都是「已连接」。
                    int cf = forceConnectedInMap(rebuilt);
                    ((Map<Object, Object>) root).put(containerKey, rebuilt);
                    Log.d("RN 常量连接字段写死: " + did + " fields=" + cf);
                    Log.d("RN 常量改写: " + did + " 2:1=" + value(raw, "2:1")
                            + " 2:2=" + value(raw, "2:2")
                            + " 新容器=" + rebuilt.getClass().getSimpleName()
                            + " 回读=" + cut(read(rebuilt, KEY), 90));
                    logDeviceType(did, rebuilt);
                } else {
                    // 造新 Map 失败时退回直接写；写不进去也不会崩页面
                    put(container, KEY, json);
                    Log.d("RN 常量改写回退: " + did + " 原容器="
                            + container.getClass().getSimpleName()
                            + " 回读=" + cut(read(container, KEY), 90));
                }
            } catch (Throwable t) {
                Log.v("RN 初始属性注入放行: " + HookUtil.shortMsg(t));
            }
        }
    };

    /**
     * did 的几种拿法：参数本身就是 did；参数是 DeviceStat（真机就是传对象）；
     * 对象取不到就按 10 位数字串从 toString 里认 —— 实测 doGetConstants 收的是
     * {@code DeviceStat}，它的 toString 形如 {@code did:9077764739 model:...}。
     */
    private static String didOf(XC_MethodHook.MethodHookParam param) {
        if (param.args == null) return null;
        for (Object a : param.args) {
            if (a == null) continue;
            if (a instanceof String && Consts.isSimulatedDid((String) a)) return (String) a;
            String s = String.valueOf(a);
            if (Consts.isSimulatedDid(s)) return s;
            java.util.regex.Matcher m = DIGITS.matcher(s);
            if (m.find()) return m.group();
            try {
                Method getter = a.getClass().getMethod("getDid");
                Object v = getter.invoke(a);
                if (v != null && Consts.isSimulatedDid(String.valueOf(v))) return String.valueOf(v);
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static final java.util.regex.Pattern DIGITS =
            java.util.regex.Pattern.compile("(?<!\\d)9\\d{9}(?!\\d)");

    /** 参数里认不出 did 时，看返回 map 里的 did 字段（有的版本只放在返回值里）。*/
    private static String didInMap(Map<?, ?> map) {
        for (Map.Entry<?, ?> e : map.entrySet()) {
            String k = String.valueOf(e.getKey());
            Object v = e.getValue();
            if ("did".equals(k) && v != null && Consts.isSimulatedDid(String.valueOf(v))) {
                return String.valueOf(v);
            }
            String s = String.valueOf(v);
            java.util.regex.Matcher m = DIGITS.matcher(s);
            if (m.find()) return m.group();
        }
        return null;
    }

    private static String brief(Object[] args) {
        if (args == null) return "null";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < args.length && sb.length() < 160; i++) {
            if (i > 0) sb.append(", ");
            sb.append(String.valueOf(args[i]));
        }
        if (sb.length() > 160) sb.setLength(160);
        return sb.toString();
    }

    /** 这个容器能不能写：RN WritableMap 的 putString，或普通 Map。*/
    private static boolean writable(Object container) {
        if (container == null) return false;
        if (container instanceof Map) return true;
        for (Method m : container.getClass().getMethods()) {
            if ("putString".equals(m.getName()) && m.getParameterCount() == 2
                    && m.getParameterTypes()[0] == String.class) {
                return true;
            }
        }
        return false;
    }

    private static void put(Object container, String key, String value) {
        if (container instanceof Map) {
            ((Map<Object, Object>) container).put(key, value);
            return;
        }
        Throwable first = null;
        try {
            Class<?> iface = Class.forName("com.facebook.react.bridge.WritableMap", false,
                    container.getClass().getClassLoader());
            Method m = iface.getMethod("putString", String.class, String.class);
            m.invoke(container, key, value);
            return;
        } catch (Throwable t) {
            first = t;
        }
        try {
            Method m = container.getClass().getMethod("putString", String.class, String.class);
            m.setAccessible(true);
            m.invoke(container, key, value);
        } catch (Throwable t) {
            Log.d("RN propInfo 写入失败(" + key + "): " + HookUtil.shortMsg(first) + " / "
                    + HookUtil.shortMsg(t));
        }
    }

    /** 写了到底有没有落进去：Map 直接 get，RN 的 WritableNativeMap 用 getString。*/
    private static String read(Object container, String key) {
        try {
            if (container instanceof Map) {
                Object v = ((Map<?, ?>) container).get(key);
                return v == null ? null : String.valueOf(v);
            }
            Class<?> iface = Class.forName("com.facebook.react.bridge.ReadableMap", false,
                    container.getClass().getClassLoader());
            Method m = iface.getMethod("getString", String.class);
            Object v = m.invoke(container, key);
            return v == null ? null : String.valueOf(v);
        } catch (Throwable t) {
            return "<" + HookUtil.shortMsg(t) + ">";
        }
    }

    /** 每台模拟设备只打一条：RN 侧到底把这个设备当成什么 pid（{@code _miot.Device.type} 读的就是它）。*/
    /** v397：每台设备只记一次插件实际收到的属性值，用来定位「页面读不到 HA 回写」这类问题。*/
    private static final java.util.Set<String> sPropLogged =
            java.util.Collections.newSetFromMap(new java.util.concurrent.ConcurrentHashMap<String, Boolean>());

    private static void logPropInfo(Context ctx, String did, SimDevice dev, JSONObject raw) {
        if (did == null || !sPropLogged.add(did)) return;
        try {
            StringBuilder sb = new StringBuilder();
            String[] keys = {"4:1", "4:2", "4:4", "4:5", "5:1", "10:1", "3:1", "2:1"};
            for (String k : keys) {
                JSONObject one = raw.optJSONObject(k);
                sb.append(k).append('=').append(one == null ? "-" : one.opt("value")).append(' ');
            }
            CallLog.record(ctx, CallLog.OP_GET, did, dev.model, "propInfo",
                    "injected", sb.toString(), 0L, "rn-propinfo");
        } catch (Throwable ignored) {
        }
    }

    private static final java.util.Set<String> sTypeLogged =
            java.util.concurrent.ConcurrentHashMap.newKeySet();

    /** v400：DeviceStat 连接字段写死的一次性埋点去重。 */
    private static final java.util.Set<String> sConnLogged =
            java.util.concurrent.ConcurrentHashMap.newKeySet();

    private static void logDeviceType(String did, Object container) {
        if (did == null || !sTypeLogged.add(did)) return;
        try {
            Method to = container.getClass().getMethod("toHashMap");
            Object map = to.invoke(container);
            if (!(map instanceof Map)) return;
            Map<?, ?> m = (Map<?, ?>) map;
            Log.d("RN 设备类型常量: " + did + " pid=" + m.get("pid") + " type=" + m.get("type")
                    + " isOnline=" + m.get("isOnline") + " ownerId=" + m.get("ownerId"));
        } catch (Throwable t) {
            Log.d("RN 设备类型常量读取失败: " + HookUtil.shortMsg(t));
        }
    }

    /**
     * 用 RN 自己的 {@code Arguments.createMap()} 造一张新的 WritableNativeMap，
     * 把原 currentDevice 的字段按类型搬过去（Map/Array 直接带原生对象），
     * 最后放入新的 propInfo 字符串。
     *
     * <p>为什么不直接改原 Map：WritableNativeMap.putString 实测打进去读不回来；
     * 换成 Java Map 又会让常量转换抛异常（详情页黑屏）。只有「原生 Map 换原生 Map」两条都避开。
     */
    private static Object rebuild(Object src, String propInfo) {
        int step = 0;
        try {
            step = 1;
            ClassLoader cl = src.getClass().getClassLoader();
            Class<?> arguments = Class.forName("com.facebook.react.bridge.Arguments", true, cl);
            Class<?> wm = Class.forName("com.facebook.react.bridge.WritableMap", false, cl);
            Class<?> rm = Class.forName("com.facebook.react.bridge.ReadableMap", false, cl);
            Class<?> ra = Class.forName("com.facebook.react.bridge.ReadableArray", false, cl);
            Class<?> itI = Class.forName("com.facebook.react.bridge.ReadableMapKeySetIterator", false, cl);

            step = 2;
            Object out = arguments.getMethod("createMap").invoke(null);
            step = 3;
            Object it = rm.getMethod("keySetIterator").invoke(src);
            Method hasNextKey = itI.getMethod("hasNextKey");
            Method nextKey = itI.getMethod("nextKey");
            Method getType = rm.getMethod("getType", String.class);
            Method getString = rm.getMethod("getString", String.class);
            Method getBoolean = rm.getMethod("getBoolean", String.class);
            Method getDouble = rm.getMethod("getDouble", String.class);
            Method getMap = rm.getMethod("getMap", String.class);
            Method getArray = rm.getMethod("getArray", String.class);

            Method putNull = wm.getMethod("putNull", String.class);
            Method putBoolean = wm.getMethod("putBoolean", String.class, boolean.class);
            Method putDouble = wm.getMethod("putDouble", String.class, double.class);
            Method putString = wm.getMethod("putString", String.class, String.class);
            Method putMap = wm.getMethod("putMap", String.class, rm);
            Method putArray = wm.getMethod("putArray", String.class, ra);

            step = 4;
            while ((Boolean) hasNextKey.invoke(it)) {
                String k = (String) nextKey.invoke(it);
                if (k == null) continue;
                if (KEY.equals(k) || KEY_ALT.equals(k)) continue;
                Object t = getType.invoke(src, k);   // ReadableType 枚举
                String tn = t instanceof Enum ? ((Enum<?>) t).name() : String.valueOf(t);
                try {
                    if ("Null".equals(tn)) {
                        putNull.invoke(out, k);
                    } else if ("Boolean".equals(tn)) {
                        putBoolean.invoke(out, k, getBoolean.invoke(src, k));
                    } else if ("Number".equals(tn)) {
                        putDouble.invoke(out, k, getDouble.invoke(src, k));
                    } else if ("String".equals(tn)) {
                        putString.invoke(out, k, getString.invoke(src, k));
                    } else if ("Map".equals(tn)) {
                        putMap.invoke(out, k, getMap.invoke(src, k));
                    } else if ("Array".equals(tn)) {
                        putArray.invoke(out, k, getArray.invoke(src, k));
                    } else {
                        Log.d("RN 常量跳过未知类型 " + k + "=" + tn);
                    }
                } catch (Throwable one) {
                    // 单个字段类型搬不过去不能让整张常量表报废：记下来，跳过这个键
                    Log.d("RN 常量键跳过 " + k + " type=" + tn + " "
                            + one.getClass().getSimpleName() + ":" + one.getMessage());
                }
            }
            putString.invoke(out, KEY, propInfo);
            return out;
        } catch (Throwable t) {
            StringBuilder sb = new StringBuilder();
            for (Throwable c = t; c != null && sb.length() < 400; c = c.getCause()) {
                if (sb.length() > 0) sb.append(" <- ");
                sb.append(c.getClass().getSimpleName()).append('(').append(c.getMessage()).append(')');
                if (c.getCause() == c) break;
            }
            Log.d("RN 常量重建失败 step=" + step + " " + sb);
            return null;
        }
    }

    private static String cut(String s, int n) {
        if (s == null) return "null";
        return s.length() > n ? s.substring(0, n) + "…" : s;
    }

    /**
     * 把 {"k":{"value":x,"type":"prop"}} 里的 x 转成字符串，保持云端缓存的形状。
     *
     * <p>v393 例外：连接状态 / 电量必须保留数字。oh3s 插件页读 RN 常量时是拿
     * {@code currentDevice.propInfo["10:1"].value} 直接和枚举 2 比较的；我们过去按云端缓存
     * 习惯一律 String.valueOf，得到的是字符串 "2"，严格比较不过 → 页面依旧判断「未连接」。
     * 这两类属性保持数字，其它属性维持原有字符串形状，避免影响别的设备。
     */
    private static JSONObject stringify(JSONObject raw, MiotSpec spec) {
        JSONObject out = new JSONObject();
        try {
            java.util.Iterator<String> it = raw.keys();
            while (it.hasNext()) {
                String k = it.next();
                JSONObject one = raw.optJSONObject(k);
                Object v = one == null ? null : one.opt("value");
                JSONObject c = new JSONObject();
                MiotSpec.Prop p = propOf(spec, k);
                boolean numeric = v instanceof Number
                        && p != null && (p.isConnectState() || p.isBatteryLevel());
                c.put("value", numeric ? v : (v == null ? "" : String.valueOf(v)));
                c.put("type", "prop");
                out.put(k, c);
            }
        } catch (Throwable t) {
            Log.e("propInfo 字符串化失败", t);
        }
        return out;
    }

    /** "siid:piid" -> spec 属性定义；解析不了返回 null。*/
    private static MiotSpec.Prop propOf(MiotSpec spec, String key) {
        if (spec == null || key == null) return null;
        try {
            String[] parts = key.split(":");
            if (parts.length != 2) return null;
            return spec.findProp(Integer.parseInt(parts[0]), Integer.parseInt(parts[1]));
        } catch (Throwable t) {
            return null;
        }
    }

    private static Object value(JSONObject propInfo, String key) {
        JSONObject one = propInfo.optJSONObject(key);
        return one == null ? null : one.opt("value");
    }
}

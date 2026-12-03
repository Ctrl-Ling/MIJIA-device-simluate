/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-03 17:39:10 +08:00
 */
package com.mijia.devicesim.hook;

import android.content.Context;

import com.mijia.devicesim.core.ConfigRepository;
import com.mijia.devicesim.core.Consts;
import com.mijia.devicesim.core.DeviceStateStore;
import com.mijia.devicesim.core.HookReport;
import com.mijia.devicesim.core.Log;
import com.mijia.devicesim.core.MiotSpec;
import com.mijia.devicesim.core.SimDevice;

import org.json.JSONObject;

import java.lang.reflect.Method;
import java.util.LinkedHashMap;
import java.util.Map;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * RN 详情页初始状态：用状态机的值重写 {@code Device.doGetConstants} 里的 {@code propInfo}。
 *
 * <p>这个灯的面板是 RN 插件页（:plugin0）。它进页面时只读一次 NativeModule 的
 * {@code doGetConstants}，里面的 {@code currentDevice.propInfo} 是米家云端缓存描出来的
 * （假设备没有云端数据，值全是空串），页面据此把开关画成「关」。它**不轮询**
 * {@code /miotspec/prop/get}（实测打开页面只发 batchdevicedatas + prop/set），所以卡片上
 * 开过灯、进详情页还是黑着。重写这份 propInfo 就与首页卡片同源了。
 *
 * <p>只对启用中的模拟 did 生效；容器是 React Native 的 WritableMap 或普通 Map，两种都写。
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
        HookReport.ok(GROUP, CL_DEVICE, "RN 初始属性注入 " + n + " 个挂点");
        Log.d("RnPropInfo 已接入: " + n + " 个挂点");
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
                        if (e.getValue() != null && inject(e.getValue())) {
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
                String json = raw.toString();

                // v375 起只观测不改写：
                //  - NativeMap.putString 打进去读不回来（原生侧没落），页面拿到的仍是云端空壳；
                //  - 整包换成 Java Map 又会让 RN 侧常量转换炸掉，详情页直接黑屏。
                // 两条路都验证失败，先把改写摘掉，保证详情页能正常渲染，再另找入口。
                Log.d("RN 常量观测: " + did + " 2:1=" + value(raw, "2:1")
                        + " 2:2=" + value(raw, "2:2")
                        + " 容器=" + (container == null ? "null" : container.getClass().getSimpleName())
                        + " 原值=" + cut(read(container, KEY), 90)
                        + " 拟写=" + cut(json, 90));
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
    private static boolean inject(Object container) {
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
        // RN 的 WritableMap 实现类可能不是 public：先走接口方法，再退回实现类。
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

    /**
     * 把 RN 的 ReadableMap（WritableNativeMap 也继承它）摊成 Java Map。
     * 标量按类型取；嵌套的 Map/Array 原样带过去（外层转换认这些 native 对象）。
     */
    private static boolean copyNative(Object src, Map<String, Object> out) {
        try {
            ClassLoader cl = src.getClass().getClassLoader();
            Class<?> mapIface = Class.forName("com.facebook.react.bridge.ReadableMap", false, cl);
            Class<?> itIface = Class.forName("com.facebook.react.bridge.ReadableMapKeySetIterator", false, cl);
            Object it = mapIface.getMethod("keySetIterator").invoke(src);
            Method hasNextKey = itIface.getMethod("hasNextKey");
            Method nextKey = itIface.getMethod("nextKey");
            Method getType = mapIface.getMethod("getType", String.class);
            Method getString = mapIface.getMethod("getString", String.class);
            Method getBoolean = mapIface.getMethod("getBoolean", String.class);
            Method getDouble = mapIface.getMethod("getDouble", String.class);
            Method getMap = mapIface.getMethod("getMap", String.class);
            Method getArray = mapIface.getMethod("getArray", String.class);
            while ((Boolean) hasNextKey.invoke(it)) {
                String k = (String) nextKey.invoke(it);
                Object t = getType.invoke(src, k);   // ReadableType 枚举
                String tn = t instanceof Enum ? ((Enum<?>) t).name() : String.valueOf(t);
                if ("Null".equals(tn)) {
                    out.put(k, null);
                } else if ("Boolean".equals(tn)) {
                    out.put(k, getBoolean.invoke(src, k));
                } else if ("Number".equals(tn)) {
                    out.put(k, getDouble.invoke(src, k));
                } else if ("String".equals(tn)) {
                    out.put(k, getString.invoke(src, k));
                } else if ("Map".equals(tn)) {
                    out.put(k, getMap.invoke(src, k));
                } else if ("Array".equals(tn)) {
                    out.put(k, getArray.invoke(src, k));
                }
            }
            return true;
        } catch (Throwable t) {
            Log.d("RN 常量拷贝失败: " + HookUtil.shortMsg(t));
            return false;
        }
    }

    private static String cut(String s, int n) {
        if (s == null) return "null";
        return s.length() > n ? s.substring(0, n) + "…" : s;
    }

    /** 把 {"k":{"value":x,"type":"prop"}} 里的 x 全转成字符串，保持云端缓存的形状。*/
    private static JSONObject stringify(JSONObject raw) {
        JSONObject out = new JSONObject();
        try {
            java.util.Iterator<String> it = raw.keys();
            while (it.hasNext()) {
                String k = it.next();
                JSONObject one = raw.optJSONObject(k);
                Object v = one == null ? null : one.opt("value");
                JSONObject c = new JSONObject();
                c.put("value", v == null ? "" : String.valueOf(v));
                c.put("type", "prop");
                out.put(k, c);
            }
        } catch (Throwable t) {
            Log.e("propInfo 字符串化失败", t);
        }
        return out;
    }

    private static Object value(JSONObject propInfo, String key) {
        JSONObject one = propInfo.optJSONObject(key);
        return one == null ? null : one.opt("value");
    }
}

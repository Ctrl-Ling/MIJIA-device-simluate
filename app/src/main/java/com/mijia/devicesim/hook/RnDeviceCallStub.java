/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-01 12:59:00 +08:00
 */
package com.mijia.devicesim.hook;

import android.content.Context;

import com.mijia.devicesim.bridge.HaBridge;
import com.mijia.devicesim.core.CallLog;
import com.mijia.devicesim.core.ConfigRepository;
import com.mijia.devicesim.core.Consts;
import com.mijia.devicesim.core.DeviceStateStore;
import com.mijia.devicesim.core.Devices;
import com.mijia.devicesim.core.Log;
import com.mijia.devicesim.core.MiioCode;
import com.mijia.devicesim.core.MiotSpec;
import com.mijia.devicesim.core.SimDevice;

import org.json.JSONArray;
import org.json.JSONObject;

import java.lang.reflect.Method;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Set;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * RN 插件页的 JSI 应答层：{@code MIOTDeviceModuleCore.callMethodFromCloud / callMethodFromLocal}。
 *
 * <p>和 {@link RnCloudStub}（{@code MIOTServiceModuleCore.callSmartHomeAPI}）不是同一条路：
 * 新一些的 RN 插件（热水器 17 / 冰箱标准插件等）不经过 Service 模块，而是 JS 直接调
 * {@code MIOTDeviceModule.callMethodFromCloud(did, method, params, extra, callback)}，
 * 由 {@code IRnPluginHostApiProvider} 转云端。实测热水器详情页每 5 秒调一次
 * <pre>
 * callMethodFromCloud("9176617352", "get_properties",
 *   [{"did":"9176617352","siid":2,"piid":6}, …], {}, callback)
 * </pre>
 * 云端没有假设备 → 回调永远不来 → 页面一直「加载中」、控件整片灰。
 *
 * <p>这里对模拟 did 用本地状态机直接应答（格式与云一致），真设备、非属性/动作类方法一律放行。
 *
 * <p>回调形状必须照抄米家自己的实现（11.10.623 反编译坐实）：
 * {@code RnPluginHostApiProviderImpl$o0000O00.OooO00o(String)} 先 {@code Arguments.createMap()}，
 * 再把云返回的 JSON 灌进 {@code WritableMap}，最后
 * {@code callback.invoke(Boolean.TRUE, WritableMap)}。之前这里回的是 JSON 字符串，
 * JS 拿到 {@code data.code} 是 undefined → 判失败 → 继续 5 秒轮询，页面永远转圈。
 */
public final class RnDeviceCallStub {

    private static final String GROUP = "rn-device-call";
    private static final String CL_DEVICE =
            "com.xiaomi.smarthome.framework.plugin.rn.nativemodule.MIOTDeviceModuleCore";

    private static volatile boolean sInstalled;

    /** "did|method" -> 已记过日志，避免轮询刷屏。*/
    private static final Set<String> sLogged = new HashSet<>();

    private RnDeviceCallStub() {
    }

    public static void install(XC_LoadPackage.LoadPackageParam lpparam) {
        if (sInstalled) return;
        sInstalled = true;
        int ok = HookSniper.hook(lpparam.classLoader, GROUP, CL_DEVICE,
                new String[]{"callMethodFromCloud", "callMethodFromLocal"},
                HookSniper.Shape.of(null, "String", "String", "String", "String", "Callback"),
                "callMethodFrom(Cloud|Local)", CALL);
        Log.d("RN 设备方法应答安装: " + ok);
    }

    private static final XC_MethodHook CALL = new XC_MethodHook() {
        @Override
        protected void beforeHookedMethod(MethodHookParam param) {
            try {
                if (param.args == null || param.args.length < 5) return;
                String did = (String) param.args[0];
                String method = (String) param.args[1];
                String params = (String) param.args[2];
                Object cb = param.args[4];
                // v409：归属判定替代纯语法判定，避免 10 位 9 开头的真设备被本地应答成 0。
                if (!Devices.isOwnDid(did) || method == null) return;

                String lower = method.toLowerCase(java.util.Locale.ROOT);

                // 夺舍转发：写属性 / 动作类方法若配了转发目标，把 did 与 params 改成真设备后
                // 放行原方法，让米家走云端下发到真设备（这类方法本地应答会吞掉下发，故必须放行）。
                boolean isWrite = lower.contains("set_properties") || lower.equals("setproperties");
                boolean isAction = lower.contains("action");
                if (isWrite || isAction) {
                    SimDevice fdev = ConfigRepository.current().findEnabledByDid(did);
                    if (fdev != null && com.mijia.devicesim.bridge.ForwardBridge.enabled(fdev)) {
                        String kind = isAction
                                ? com.mijia.devicesim.bridge.ForwardBridge.KIND_ACTION
                                : com.mijia.devicesim.bridge.ForwardBridge.KIND_PROPERTY;
                        // 逐条找规则；RN 一条 params 可能含多个属性，取第一条命中项改写整串
                        com.mijia.devicesim.bridge.ForwardBridge.Rule fr =
                                firstRuleOf(fdev, params, kind);
                        if (fr != null) {
                            String newParams = com.mijia.devicesim.bridge.ForwardBridge
                                    .rewriteRnParams(params, fr, did);
                            param.args[0] = fr.toDid;
                            param.args[2] = newParams;
                            com.mijia.devicesim.bridge.ForwardBridge.record(
                                    DeviceListHook.context(), fdev, did, method, fr);
                            return; // 放行原方法 → 米家原生链路用真 did 下发
                        }
                    }
                }

                JSONObject body = null;
                if (lower.contains("get_properties") || lower.equals("getproperties")) {
                    body = propsBody(did, params);
                } else if (lower.contains("set_properties") || lower.equals("setproperties")) {
                    body = setBody(did, params);
                } else if (lower.contains("action")) {
                    body = actionBody(did, params);
                }
                if (body == null) return;
                Object map = RnMap.toMap(body, cb);
                if (map == null) {
                    // 转成 WritableMap 失败就别拦：让原方法走云端，至少语义不做坏
                    Log.w("RN 设备应答转 WritableMap 失败: " + method);
                    return;
                }
                if (!invokeCallback(cb, Boolean.TRUE, map)) {
                    Log.w("RN 设备应答回不去: " + method);
                    return;
                }
                param.setResult(null);
                logOnce(did, method, body.toString());
            } catch (Throwable t) {
                Log.w("RN callMethodFromCloud 异常: " + HookUtil.shortMsg(t));
            }
        }
    };

    /**
     * 从 RN 的 params 里取第一条 (siid, piid/aiid)，查转发规则。
     * 转发规则是按 from="siid:编号" 匹配的，RN 参数(JSON)没有现成的 did 对象可改，
     * 所以这里先按第一条定位规则，再用 ForwardBridge.rewriteRnParams 改写整串。
     */
    private static com.mijia.devicesim.bridge.ForwardBridge.Rule firstRuleOf(
            SimDevice dev, String params, String kind) {
        JSONArray req = paramsArray(params);
        if (req == null || req.length() == 0) {
            // 无法定位编号时返回默认透传规则（只换 did）
            return com.mijia.devicesim.bridge.ForwardBridge.ruleFor(dev, -1, -1, kind);
        }
        for (int i = 0; i < req.length(); i++) {
            JSONObject o = req.optJSONObject(i);
            if (o == null) continue;
            int siid = o.optInt("siid", -1);
            int sub = kind.equals(com.mijia.devicesim.bridge.ForwardBridge.KIND_ACTION)
                    ? o.optInt("aiid", o.optInt("actionId", -1))
                    : o.optInt("piid", -1);
            if (siid < 0 || sub < 0) continue;
            com.mijia.devicesim.bridge.ForwardBridge.Rule r =
                    com.mijia.devicesim.bridge.ForwardBridge.ruleFor(dev, siid, sub, kind);
            if (r != null) return r;
        }
        return null;
    }

    private static void logOnce(String did, String method, String body) {
        String key = did + "|" + method;
        synchronized (sLogged) {
            if (!sLogged.add(key)) return;
        }
        Log.d("RN 设备本地应答 " + method + " did=" + did + " → " + shorten(body));
    }

    /* ---------- 读属性 ---------- */

    private static JSONObject propsBody(String did, String params) {
        JSONArray req = paramsArray(params);
        if (req == null) return null;
        Context ctx = DeviceListHook.context();
        // HA -> 米家：RN 详情页每几秒轮询一次属性，借这次轮询把 HA 状态拉进本地状态机
        // （节流在 HaBridge 内部；不接这条，HA 改了开关米家面板要等到首页列表刷新才变）。
        HaBridge.pollThrottled(ctx);
        SimDevice dev = ConfigRepository.current().findEnabledByDid(did);
        if (dev == null) {
            // v409：不在清单里的 did 一律不本地应答。原来 dev=null 仍回 code=OK/value=0，
            // 会把真设备的云端真实值吞成 0，面板显示关机或零值。返回 null 让原方法走云端。
            return null;
        }
        MiotSpec spec = DeviceListHook.specOf(dev);
        JSONArray result = new JSONArray();
        try {
            for (int i = 0; i < req.length(); i++) {
                JSONObject o = req.optJSONObject(i);
                if (o == null) continue;
                int siid = o.optInt("siid", -1);
                int piid = o.optInt("piid", -1);
                if (!MiioCode.validProp(siid, piid)) continue;
                Object value = DeviceStateStore.read(ctx, dev, spec, siid, piid);
                if (value == null) {
                    // 型号没有本地 spec（比如 viomi.waterheater.u34）时不知道属性类型，
                    // 但 RN 插件拿到一堆 null 会一直判「没有数据」并 5 秒轮询一次，页面永远「加载中」。
                    // 模拟设备的属性都是数字型（开关 0/1、温度 0、枚举 0），先回 0 让页面有数据可渲染；
                    // 有 spec 的型号仍然走上面的默认值，不受影响。
                    value = 0;
                }
                JSONObject item = new JSONObject();
                item.put("did", did);
                item.put("siid", siid);
                item.put("piid", piid);
                item.put("code", MiioCode.OK);
                item.put("value", value == null ? JSONObject.NULL : value);
                item.put("updateTime", System.currentTimeMillis());
                result.put(item);
            }
            if (result.length() == 0) return null;
            return envelope(result);
        } catch (Throwable t) {
            Log.w("RN 设备读属性拼装失败: " + HookUtil.shortMsg(t));
            return null;
        }
    }

    /* ---------- 写属性 ---------- */

    private static JSONObject setBody(String did, String params) {
        JSONArray req = paramsArray(params);
        if (req == null) return null;
        Context ctx = DeviceListHook.context();
        SimDevice dev = ConfigRepository.current().findEnabledByDid(did);
        if (dev == null) {
            // v409：不在清单里的 did 一律不本地应答。原来 dev=null 仍回 code=OK/value=0，
            // 会把真设备的云端真实值吞成 0，面板显示关机或零值。返回 null 让原方法走云端。
            return null;
        }
        MiotSpec spec = DeviceListHook.specOf(dev);
        JSONArray result = new JSONArray();
        try {
            for (int i = 0; i < req.length(); i++) {
                JSONObject o = req.optJSONObject(i);
                if (o == null || !o.has("value")) continue;
                int siid = o.optInt("siid", -1);
                int piid = o.optInt("piid", -1);
                if (!MiioCode.validProp(siid, piid)) continue;
                // 夺舍转发（v207）：RN set_properties 通道也要触发主动下发。
                com.mijia.devicesim.bridge.ForwardBridge.tryActiveForward(ctx, dev, did,
                        siid, piid, com.mijia.devicesim.bridge.ForwardBridge.KIND_PROPERTY, o.opt("value"));
                Object applied = DeviceStateStore.write(ctx, dev, spec, siid, piid, o.opt("value"));
                // HA 下发已统一下沉到 DeviceStateStore.write()，此处不再重复调用
                JSONObject item = new JSONObject();
                item.put("did", did);
                item.put("siid", siid);
                item.put("piid", piid);
                item.put("code", MiioCode.OK);
                if (applied != null) item.put("value", applied);
                result.put(item);
                Log.d("RN 设备写属性: " + did + " " + siid + "." + piid + "=" + applied);
            }
            if (result.length() == 0) return null;
            CallLog.record(ctx, CallLog.OP_SET, did, dev == null ? "" : dev.model,
                    "rn:set_properties", req.length(), result.length(), 0, "rn-device-call");
            return envelope(result);
        } catch (Throwable t) {
            Log.w("RN 设备写属性拼装失败: " + HookUtil.shortMsg(t));
            return null;
        }
    }

    /* ---------- 动作：先回成功，让页面别报错 ---------- */

    private static JSONObject actionBody(String did, String params) {
        Log.d("RN 设备动作请求: " + did + " " + shorten(params));
        try {
            JSONArray req = paramsArray(params);
            Context ctx = DeviceListHook.context();
            int sent = 0;
            if (req != null) {
                for (int i = 0; i < req.length(); i++) {
                    JSONObject o = req.optJSONObject(i);
                    if (o == null) continue;
                    int siid = o.optInt("siid", -1);
                    int aiid = o.optInt("aiid", o.optInt("actionId", -1));
                    if (siid < 0 || aiid < 0) continue;
                    // 夺舍转发（v207）：RN action 通道也要触发主动下发（动作型开关如 toggle）。
                    com.mijia.devicesim.bridge.ForwardBridge.tryActiveForward(ctx,
                            ConfigRepository.current().findEnabledByDid(did), did,
                            siid, aiid, com.mijia.devicesim.bridge.ForwardBridge.KIND_ACTION, null);
                    HaBridge.onAction(ctx, did, siid, aiid);
                    sent++;
                }
            }
            CallLog.record(ctx, CallLog.OP_ACTION, did, "", "rn:action",
                    req == null ? 0 : req.length(), sent, 0, "rn-device-call");
            return envelope(new JSONArray());
        } catch (Throwable t) {
            Log.w("RN 设备动作拼装失败: " + HookUtil.shortMsg(t));
            return envelopeQuiet();
        }
    }

    private static JSONObject envelopeQuiet() {
        try {
            return envelope(new JSONArray());
        } catch (Throwable ignored) {
            return null;
        }
    }

    /* ---------- 小工具 ---------- */

    private static JSONObject envelope(Object result) throws Exception {
        JSONObject body = new JSONObject();
        body.put("code", MiioCode.OK);
        body.put("message", "ok");
        body.put("result", result);
        return body;
    }

    /** 兼容 {@code [...]} 与 {@code {"params":[...]}} 两种包法。*/
    private static JSONArray paramsArray(String params) {
        if (params == null || params.isEmpty()) return null;
        try {
            String text = params.trim();
            if (text.startsWith("[")) return new JSONArray(text);
            return new JSONObject(text).optJSONArray("params");
        } catch (Throwable t) {
            return null;
        }
    }

    private static String shorten(String text) {
        if (text == null) return "null";
        return text.length() <= 220 ? text : text.substring(0, 220) + "…";
    }

    /** RN 回调约定 {@code invoke(Object[])}；回不去返回 false。*/
    private static boolean invokeCallback(Object callback, Object... values) {
        if (callback == null) return false;
        try {
            Method m = callback.getClass().getMethod("invoke", Object[].class);
            m.setAccessible(true);
            m.invoke(callback, new Object[]{values});
            return true;
        } catch (Throwable t) {
            Log.w("RN 设备应答 invoke 失败: " + HookUtil.shortMsg(t));
            return false;
        }
    }

    /**
     * org.json → RN {@code WritableMap} 的转换。
     *
     * <p>为什么不用模块里直接 import：本工程不带 react-native 的编译依赖（compileOnly 也没配），
     * 只能按类名反射。类名是 RN 自己的稳定 API，方法名也稳定；米家那套混淆的
     * {@code MIOTUtils.OooOOo0} 反而每个版本都可能变，不碰。
     */
    private static final class RnMap {

        private static volatile Object sLoadedFor;
        private static volatile Rn sRn;

        static Object toMap(JSONObject o, Object cb) {
            try {
                Rn rn = rn(cb);
                if (rn == null || o == null) return null;
                return mapOf(o, rn);
            } catch (Throwable t) {
                Log.w("RN JSON→WritableMap 失败: " + HookUtil.shortMsg(t));
                return null;
            }
        }

        private static Rn rn(Object cb) {
            ClassLoader cl = cb.getClass().getClassLoader();
            if (cl == null) cl = RnMap.class.getClassLoader();
            if (sRn != null && sLoadedFor == cl) return sRn;
            synchronized (RnMap.class) {
                if (sRn != null && sLoadedFor == cl) return sRn;
                try {
                    sRn = new Rn(cl);
                    sLoadedFor = cl;
                } catch (Throwable t) {
                    Log.w("RN 反射桥接失败: " + HookUtil.shortMsg(t));
                    sRn = null;
                }
                return sRn;
            }
        }

        private static Object mapOf(JSONObject o, Rn rn) throws Exception {
            Object map = rn.createMap.invoke(null);
            Iterator<String> it = o.keys();
            while (it.hasNext()) {
                String k = it.next();
                Object v = o.opt(k);
                if (v == null || v == JSONObject.NULL) {
                    rn.putNull.invoke(map, k);
                } else if (v instanceof Boolean) {
                    rn.putBoolean.invoke(map, k, v);
                } else if (v instanceof Integer) {
                    rn.putInt.invoke(map, k, v);
                } else if (v instanceof Number) {
                    rn.putDouble.invoke(map, k, ((Number) v).doubleValue());
                } else if (v instanceof JSONObject) {
                    rn.putMap.invoke(map, k, mapOf((JSONObject) v, rn));
                } else if (v instanceof JSONArray) {
                    rn.putArray.invoke(map, k, arrayOf((JSONArray) v, rn));
                } else {
                    rn.putString.invoke(map, k, String.valueOf(v));
                }
            }
            return map;
        }

        private static Object arrayOf(JSONArray a, Rn rn) throws Exception {
            Object arr = rn.createArray.invoke(null);
            for (int i = 0; i < a.length(); i++) {
                Object v = a.opt(i);
                if (v == null || v == JSONObject.NULL) {
                    rn.pushNull.invoke(arr);
                } else if (v instanceof Boolean) {
                    rn.pushBoolean.invoke(arr, v);
                } else if (v instanceof Integer) {
                    rn.pushInt.invoke(arr, v);
                } else if (v instanceof Number) {
                    rn.pushDouble.invoke(arr, ((Number) v).doubleValue());
                } else if (v instanceof JSONObject) {
                    rn.pushMap.invoke(arr, mapOf((JSONObject) v, rn));
                } else if (v instanceof JSONArray) {
                    rn.pushArray.invoke(arr, arrayOf((JSONArray) v, rn));
                } else {
                    rn.pushString.invoke(arr, String.valueOf(v));
                }
            }
            return arr;
        }

        private static final class Rn {
            final Method createMap;
            final Method createArray;
            final Method putNull;
            final Method putBoolean;
            final Method putInt;
            final Method putDouble;
            final Method putString;
            final Method putMap;
            final Method putArray;
            final Method pushNull;
            final Method pushBoolean;
            final Method pushInt;
            final Method pushDouble;
            final Method pushString;
            final Method pushMap;
            final Method pushArray;

            Rn(ClassLoader cl) throws Exception {
                Class<?> args = Class.forName("com.facebook.react.bridge.Arguments", true, cl);
                Class<?> wm = Class.forName("com.facebook.react.bridge.WritableMap", false, cl);
                Class<?> wa = Class.forName("com.facebook.react.bridge.WritableArray", false, cl);
                Class<?> rm = Class.forName("com.facebook.react.bridge.ReadableMap", false, cl);
                Class<?> ra = Class.forName("com.facebook.react.bridge.ReadableArray", false, cl);
                createMap = args.getMethod("createMap");
                createArray = args.getMethod("createArray");
                putNull = wm.getMethod("putNull", String.class);
                putBoolean = wm.getMethod("putBoolean", String.class, boolean.class);
                putInt = wm.getMethod("putInt", String.class, int.class);
                putDouble = wm.getMethod("putDouble", String.class, double.class);
                putString = wm.getMethod("putString", String.class, String.class);
                putMap = wm.getMethod("putMap", String.class, rm);
                putArray = wm.getMethod("putArray", String.class, ra);
                pushNull = wa.getMethod("pushNull");
                pushBoolean = wa.getMethod("pushBoolean", boolean.class);
                pushInt = wa.getMethod("pushInt", int.class);
                pushDouble = wa.getMethod("pushDouble", double.class);
                pushString = wa.getMethod("pushString", String.class);
                pushMap = wa.getMethod("pushMap", rm);
                pushArray = wa.getMethod("pushArray", ra);
            }
        }
    }
}
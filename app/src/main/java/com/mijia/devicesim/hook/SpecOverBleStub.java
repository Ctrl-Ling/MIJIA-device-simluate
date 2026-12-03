/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-03 14:49:50 +08:00
 */
package com.mijia.devicesim.hook;

import android.content.Context;

import com.mijia.devicesim.bridge.ForwardBridge;
import com.mijia.devicesim.core.ConfigRepository;
import com.mijia.devicesim.core.Consts;
import com.mijia.devicesim.core.DeviceStateStore;
import com.mijia.devicesim.core.HookReport;
import com.mijia.devicesim.core.Log;
import com.mijia.devicesim.core.MiotSpec;
import com.mijia.devicesim.core.SimDevice;

import org.json.JSONArray;
import org.json.JSONObject;

import java.lang.reflect.Method;
import java.util.Locale;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * BLE 直连设备的「spec over BLE」本地应答层（小米智能门锁 4 Pro 这类新协议设备）。
 *
 * <p>为什么需要这层：Lumi 老门锁（lumi.lock.*）走的是 {@code 0b / 0107 / 0115}
 * 自定义帧，{@link LockBleSimStub} 在写通道上造假应答就够了。4 Pro（xiaomi.lock.s1）
 * 换成 MIoT spec 走蓝牙：插件 JS 调 {@code MIOTBluetooth.doSpecOperation(did, opCode, json, cb)}，
 * host 端最终进 {@code _m_j.v9r} 的 SpecManager，第一句就是
 * <pre>
 * bleSpecOperation check deviceProtocol(%d) & app ble protocol version(%d)
 * the device not support ble spec protocol!  code=-1008
 * </pre>
 * 假设备在云端没有设备记录，deviceProtocol 判定不过，所以任何 spec 读都是 -1008。
 * 页面拿不到 battery-level（6.1003 / 13.1），就顶一条「门锁电量不足」。
 *
 * <p>做法：在 RN 原生模块出口（{@code doSpecOperation}）对<b>启用的模拟设备</b>直接本地应答，
 * 回给 JS 的形状与原生 SpecManager 完全一致：{@code {"objects":[{"siid","piid","value","code":0}]}}。
 * 读（opCode 2）走 {@link DeviceStateStore}；电量类属性由状态机统一按 100% 回
 * （见 {@link MiotSpec.Prop#isBatteryLevel()}）；写（opCode 0）落本地状态机；
 * 动作（opCode 5）回空 objects（等价于原生「动作已受理、无出参」）。
 * 真设备、非启用设备、解析不了的请求一律放行原方法，一个字节都不改。
 */
public final class SpecOverBleStub {

    private static final String GROUP = "spec-ble-sim";

    /** 大插件 RN 原生模块（:plugin0）。*/
    private static final String CL_CORE =
            "com.xiaomi.smarthome.framework.plugin.rn.nativemodule.MIOTBluetoothModuleCore";
    /** 轻量插件（tiny）原生模块，接口同款。*/
    private static final String CL_TINY =
            "com.xiaomi.smarthome.framework.plugin.tiny.nativemodule.MIOTBluetoothModuleTiny";

    /** 原生 SpecManager 的 opCode：0=写属性，2=读属性，5=动作。*/
    private static final int OP_SET = 0;
    private static final int OP_GET = 2;
    private static final int OP_ACTION = 5;

    private static volatile boolean sInstalled;

    private SpecOverBleStub() {
    }

    public static void install(XC_LoadPackage.LoadPackageParam lpparam) {
        if (sInstalled) return;
        sInstalled = true;
        int n = 0;
        for (String cls : new String[]{CL_CORE, CL_TINY}) {
            // doSpecOperation(String did/mac, int opCode, String json, Callback cb)
            n += HookSniper.hook(lpparam.classLoader, GROUP, cls,
                    new String[]{"doSpecOperation"},
                    HookSniper.Shape.of(null, "String", "int", "String", "Callback"),
                    "doSpecOperation", DO_SPEC);
        }
        Log.d("BLE spec 本地应答安装: " + n + " 处");
        if (n > 0) HookReport.ok(GROUP, CL_CORE, "spec over BLE 本地应答挂载 " + n + " 处");
    }

    private static final XC_MethodHook DO_SPEC = new XC_MethodHook() {
        @Override
        protected void beforeHookedMethod(MethodHookParam param) {
            try {
                Object[] args = param.args;
                if (args == null || args.length < 4) return;
                String token = args[0] instanceof String ? (String) args[0] : null;
                SimDevice dev = resolve(token, param.thisObject);
                if (dev == null) return; // 真设备/未启用：原样放行
                int op = args[1] instanceof Integer ? ((Integer) args[1]).intValue() : -1;
                String payload = args[2] instanceof String ? (String) args[2] : null;
                Object cb = args[3];
                if (cb == null) return;

                String resp = respond(dev, op, payload);
                if (resp == null) return; // 不认识的请求：放行，保持原生行为
                if (!invoke(cb, Boolean.TRUE, resp)) {
                    Log.w("BLE spec 回调 invoke 失败，放行原方法");
                    return;
                }
                param.setResult(null);
                Log.d("假设备 spec-over-BLE: " + dev.model + " op=" + op
                        + " req=" + brief(payload) + " → " + brief(resp));
            } catch (Throwable t) {
                Log.w("BLE spec 本地应答异常: " + HookUtil.shortMsg(t));
            }
        }
    };

    /* ---------- 应答 ---------- */

    private static String respond(SimDevice dev, int op, String payload) {
        if (op == OP_GET) return getProps(dev, payload);
        if (op == OP_SET) return setProps(dev, payload);
        if (op == OP_ACTION) return actionResult(dev, payload);
        return null;
    }

    /** opCode 2：按请求 objects 逐个回值，形状与 SpecManager 一致。*/
    private static String getProps(SimDevice dev, String payload) {
        try {
            JSONArray in = new JSONObject(payload == null ? "{}" : payload).optJSONArray("objects");
            if (in == null || in.length() == 0) return null;
            Context ctx = DeviceListHook.context();
            MiotSpec spec = DeviceListHook.specOf(dev);
            JSONArray out = new JSONArray();
            for (int i = 0; i < in.length(); i++) {
                JSONObject o = in.optJSONObject(i);
                if (o == null) continue;
                int siid = o.optInt("siid", -1);
                int piid = o.optInt("piid", -1);
                if (siid <= 0 || piid <= 0) continue;
                Object value = DeviceStateStore.read(ctx, dev, spec, siid, piid);
                if (value == null && spec != null) {
                    value = spec.defaultValue(spec.findProp(siid, piid));
                }
                if (value == null) continue; // 不知道就不编，别把页面带偏
                out.put(object(siid, piid, value));
            }
            return out.length() == 0 ? null : new JSONObject().put("objects", out).toString();
        } catch (Throwable t) {
            Log.v("spec 读应答拼装失败: " + HookUtil.shortMsg(t));
            return null;
        }
    }

    /** opCode 0：写进本地状态机，回 code 0。*/
    private static String setProps(SimDevice dev, String payload) {
        try {
            JSONArray in = new JSONObject(payload == null ? "{}" : payload).optJSONArray("objects");
            if (in == null || in.length() == 0) return null;
            Context ctx = DeviceListHook.context();
            MiotSpec spec = DeviceListHook.specOf(dev);
            JSONArray out = new JSONArray();
            for (int i = 0; i < in.length(); i++) {
                JSONObject o = in.optJSONObject(i);
                if (o == null || !o.has("value")) continue;
                int siid = o.optInt("siid", -1);
                int piid = o.optInt("piid", -1);
                if (siid <= 0 || piid <= 0) continue;
                Object value = o.opt("value");
                // 夺舍转发：新协议门锁的写通道也走这里，配了 forwardDid 就必须下发到真设备，
                // 否则假设备界面动了、真锁没动（与 RnSpecHook / HostApiPanelHook 同一条约定）
                ForwardBridge.tryActiveForward(ctx, dev, dev.did, siid, piid,
                        ForwardBridge.KIND_PROPERTY, value);
                Object stored = DeviceStateStore.write(ctx, dev, spec, siid, piid, value);
                JSONObject one = object(siid, piid, stored);
                out.put(one);
                Log.d("假设备 spec-over-BLE 写: " + dev.model + " " + siid + "." + piid
                        + "=" + brief(String.valueOf(stored)));
            }
            return out.length() == 0 ? null : new JSONObject().put("objects", out).toString();
        } catch (Throwable t) {
            Log.v("spec 写应答拼装失败: " + HookUtil.shortMsg(t));
            return null;
        }
    }

    /** opCode 5：动作没有出参，回空 objects，JS 会当作「已受理」。*/
    private static String actionResult(SimDevice dev, String payload) {
        try {
            JSONObject req = new JSONObject(payload == null ? "{}" : payload);
            int siid = req.optInt("siid", -1);
            int aiid = req.optInt("aiid", -1);
            // 动作也要能夺舍：开锁 / 添加凭据这类操作在真设备上才是真执行
            ForwardBridge.tryActiveForward(DeviceListHook.context(), dev, dev.did, siid, aiid,
                    ForwardBridge.KIND_ACTION, null);
            // 本地 HA 补丁：上游 v362 的 spec-over-BLE 动作只走夺舍转发，不通知 HA，
            // 门锁 4 Pro/s1 的长按开锁（2:aiid1）走的就是这条，结果 haMap 的 button.press 不触发。
            // 与 RnDeviceCallStub / HostApiPanelHook 对齐，动作链路上补一次 HA 下发。
            com.mijia.devicesim.bridge.HaBridge.onAction(DeviceListHook.context(), dev.did, siid, aiid);
            Log.d("假设备 spec-over-BLE 动作: " + dev.model + " siid=" + siid
                    + " aiid=" + aiid + " in=" + brief(payload));
            return new JSONObject().put("objects", new JSONArray()).toString();
        } catch (Throwable t) {
            return null;
        }
    }

    private static JSONObject object(int siid, int piid, Object value) {
        JSONObject one = new JSONObject();
        try {
            one.put("siid", siid);
            one.put("piid", piid);
            one.put("value", value);
            one.put("code", 0);
        } catch (Throwable ignored) {
        }
        return one;
    }

    /* ---------- 识别模拟设备 ---------- */

    /**
     * args[0] 可能是 did，也可能是 mac（provider 把它当 mac 传给 bleSpecOperation）；
     * 两种都认。都不中再看 RN 模块自己绑的是哪台设备，真设备返回 null。
     */
    private static SimDevice resolve(String token, Object module) {
        if (token != null && !token.isEmpty()) {
            if (Consts.isSimulatedDid(token)) {
                SimDevice dev = ConfigRepository.current().findEnabledByDid(token);
                if (dev != null) return dev;
            }
            String norm = normalize(token);
            if (!norm.isEmpty()) {
                for (SimDevice d : ConfigRepository.current().devices) {
                    if (d != null && d.enabled && norm.equals(normalize(d.mac))) return d;
                }
            }
        }
        // args[0] 为空：问 RN 原生模块当前绑定的设备
        if (module == null) return null;
        try {
            String did = RnSpecHook.didOf(XposedHelpers.callMethod(module, "getDevice"));
            if (did != null && Consts.isSimulatedDid(did)) {
                return ConfigRepository.current().findEnabledByDid(did);
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static String normalize(String mac) {
        if (mac == null) return "";
        return mac.replace(":", "").replace("-", "").replace(" ", "").toLowerCase(Locale.ROOT);
    }

    /* ---------- 小工具 ---------- */

    private static boolean invoke(Object callback, Object... values) {
        if (callback == null) return false;
        try {
            Method m = callback.getClass().getMethod("invoke", Object[].class);
            m.setAccessible(true);
            m.invoke(callback, new Object[]{values});
            return true;
        } catch (Throwable t) {
            Log.v("回 spec 回调失败: " + HookUtil.shortMsg(t));
            return false;
        }
    }

    private static String brief(String s) {
        if (s == null) return "null";
        return s.length() > 160 ? s.substring(0, 160) + "…" : s;
    }
}

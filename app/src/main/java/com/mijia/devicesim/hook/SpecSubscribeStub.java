/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-15 19:05:14 +08:00
 */
package com.mijia.devicesim.hook;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import com.mijia.devicesim.core.ConfigRepository;
import com.mijia.devicesim.core.DeviceStateStore;
import com.mijia.devicesim.core.Devices;
import com.mijia.devicesim.core.HookReport;
import com.mijia.devicesim.core.Log;
import com.mijia.devicesim.core.MiotSpec;
import com.mijia.devicesim.core.Reflect;
import com.mijia.devicesim.core.SimDevice;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Map;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * 设备控制页（RN 插件页）的订阅应答层：{@code PluginHostApiImpl.subscribeDeviceV2}。
 *
 * <p>为什么必须在这里接：详情页（普通面板）由 spec 卡片读已有 {@link SpecCardReadStub} 兜住，
 * 但「更多操作 → 设备控制页」是 {@code PluginRNActivity}（跑在 {@code :plugin0}），它的取数链路是
 * {@code RnDevicePropSubscriber(_m_j.jun).OooOOO0 → PluginHostApiImpl.subscribeDeviceV2(did,..)}
 * —— 订阅成功之后，页面只等推送（{@code PluginSubscribeCallback.onReceive(did, model, attrs)}），
 * 一条属性都不主动读。假设备云端不存在，这台「设备」永远收不到 MQTT 推送，于是页面永远停在
 * spec 默认值（关灯、亮度 1%、色温 2700K），退出重进还是关的 —— 用户看到的就是「不同步、不持久」。
 *
 * <p>做法：订阅的是启用中的模拟设备时，不回主机、直接在本进程把 {@link DeviceStateStore}
 * 的当前快照按云端推送的格式回给插件：
 * <ol>
 *   <li>{@code onSuccess(subId)}：先告诉 RN 订阅成功（jun 会记下 subId、清掉重试定时器）；</li>
 *   <li>{@code onReceive(did, model, attrs)}：attrs 每项 {@code {"key":"siid.piid","value":v,
 *       "timeMillis":t}}，与主进程 SmartHomePropManager 解析的云端推送同构；</li>
 *   <li>原方法跳过 —— 主机不用再去建一个必然收不到数据的订阅。</li>
 * </ol>
 * 取消订阅同样就地回 {@code onSuccess()}。真设备一律放行，一个字节都不改。
 *
 * <p>顺带把 {@code PluginRNActivity$OooOOO.OooO00o}（jun 的监听实现）挂一层：如果别处推了空数组，
 * 就用状态机快照补上，保证 JS 至少拿到一次真实值。
 */
public final class SpecSubscribeStub {

    private static final String GROUP = "simsubscribe";
    private static final String CL_IMPL = "com.xiaomi.smarthome.framework.plugin.mpk.PluginHostApiImpl";
    private static final String CL_ACTIVITY_LISTENER =
            "com.xiaomi.smarthome.framework.plugin.rn.PluginRNActivity$OooOOO";

    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private static volatile boolean sInstalled;

    private SpecSubscribeStub() {
    }

    public static void install(XC_LoadPackage.LoadPackageParam lpparam) {
        if (sInstalled) return;
        sInstalled = true;

        ClassLoader loader = lpparam.classLoader;
        int a = HookSniper.hook(loader, GROUP, CL_IMPL, new String[]{"subscribeDeviceV2"},
                HookSniper.Shape.of(null, "String", "int", "List", "int", "PluginSubscribeCallback"),
                "subscribeDeviceV2", SUBSCRIBE);
        int b = HookSniper.hook(loader, GROUP, CL_IMPL, new String[]{"unsubscribeDeviceV2"},
                HookSniper.Shape.of(null, "String", "int", "List", "String", "PluginUnSubscribeCallback"),
                "unsubscribeDeviceV2", UNSUBSCRIBE);
        // 插件页的监听实现：attrs 为空时补一份状态机快照（不改变非空推送）
        int c = HookSniper.hook(loader, GROUP, CL_ACTIVITY_LISTENER, new String[]{"OooO00o"},
                HookSniper.Shape.of(null, "String", "String", "JSONArray"), "OooO00o", FILL_EMPTY);

        HookReport.ok(GROUP, CL_IMPL, "订阅应答 subscribe=" + a + " unsubscribe=" + b + " listener=" + c);
        Log.d("RN 订阅闸口: subscribe=" + a + " unsubscribe=" + b + " listener=" + c);
    }

    /* ---------- 订阅 ---------- */

    private static final XC_MethodHook SUBSCRIBE = new XC_MethodHook() {
        @Override
        protected void beforeHookedMethod(MethodHookParam param) {
            try {
                Object[] args = param.args;
                if (args == null || args.length == 0) return;
                String did = args[0] instanceof String ? (String) args[0] : null;
                // v409：归属判定替代纯语法判定，真设备订阅不能被本地吞成成功。
                if (did == null || did.isEmpty() || !Devices.isOwnDid(did)) return;

                Context ctx = DeviceListHook.context();
                if (ctx == null) return;
                SimDevice dev = ConfigRepository.current().findEnabledByDid(did);
                if (dev == null) return;
                MiotSpec spec = DeviceListHook.specOf(dev);
                if (spec == null) return;

                Object cb = findCallback(args, "onReceive", 3, "onSuccess", 1);
                if (cb == null) return;

                JSONArray attrs = snapshotAttrs(ctx, dev, spec);
                String subId = "sim_" + did + "_" + System.nanoTime();
                param.setResult(null);

                try {
                    XposedHelpers.callMethod(cb, "onSuccess", subId);
                    XposedHelpers.callMethod(cb, "onReceive", did, dev.model, attrs);
                } catch (Throwable t) {
                    Log.w("RN 订阅应答失败: " + HookUtil.shortMsg(t));
                    return;
                }
                Log.d("RN 订阅(sim): did=" + did + " model=" + dev.model
                        + " subId=" + subId + " 推送 " + attrs.length() + " 项");
                // v537：订阅这一刻 = 页面已挂好 _out_* 监听（subProps 只会在收到 spec 就绪后跑），
                // 这是在「页面还活着且订阅已生效」时补发连接态的唯一确定时机。
                // connect 时直发往往比页面订阅早几十毫秒，页面收不到；这里补一遍。
                LockBleSimStub.onSimPanelSubscribed(param.thisObject, did);
            } catch (Throwable t) {
                Log.w("RN subscribeDeviceV2 异常: " + HookUtil.shortMsg(t));
            }
        }
    };

    private static final XC_MethodHook UNSUBSCRIBE = new XC_MethodHook() {
        @Override
        protected void beforeHookedMethod(MethodHookParam param) {
            try {
                Object[] args = param.args;
                if (args == null || args.length == 0) return;
                String did = args[0] instanceof String ? (String) args[0] : null;
                // v409：归属判定替代纯语法判定，真设备订阅不能被本地吞成成功。
                if (did == null || did.isEmpty() || !Devices.isOwnDid(did)) return;
                Object cb = findCallback(args, "onSuccess", 0);
                if (cb == null) return;
                param.setResult(null);
                XposedHelpers.callMethod(cb, "onSuccess");
                Log.d("RN 取消订阅(sim): did=" + did);
            } catch (Throwable t) {
                Log.w("RN unsubscribeDeviceV2 异常: " + HookUtil.shortMsg(t));
            }
        }
    };

    /* ---------- 监听兜底：空数组就补快照 ---------- */

    private static final XC_MethodHook FILL_EMPTY = new XC_MethodHook() {
        @Override
        protected void beforeHookedMethod(MethodHookParam param) {
            try {
                Object[] args = param.args;
                if (args == null || args.length < 3) return;
                String did = args[0] instanceof String ? (String) args[0] : null;
                // v409：归属判定替代纯语法判定，真设备订阅不能被本地吞成成功。
                if (did == null || did.isEmpty() || !Devices.isOwnDid(did)) return;
                JSONArray attrs = args[2] instanceof JSONArray ? (JSONArray) args[2] : null;
                if (attrs != null && attrs.length() > 0) return;
                Context ctx = DeviceListHook.context();
                if (ctx == null) return;
                SimDevice dev = ConfigRepository.current().findEnabledByDid(did);
                if (dev == null) return;
                MiotSpec spec = DeviceListHook.specOf(dev);
                if (spec == null) return;
                args[2] = snapshotAttrs(ctx, dev, spec);
                Log.d("RN 监听空推送已补快照: did=" + did);
            } catch (Throwable t) {
                Log.v("RN 监听补快照失败: " + HookUtil.shortMsg(t));
            }
        }
    };

    /* ---------- 小工具 ---------- */

    /** 状态机快照 → 云端推送格式 {@code [{"key":"siid.piid","value":v,"timeMillis":t},..]}。*/
    private static JSONArray snapshotAttrs(Context ctx, SimDevice dev, MiotSpec spec) {
        JSONArray arr = new JSONArray();
        long now = System.currentTimeMillis();
        Map<String, Object> snap = DeviceStateStore.snapshot(ctx, dev, spec);
        for (Map.Entry<String, Object> e : snap.entrySet()) {
            Object v = e.getValue();
            if (v == null) continue;
            String key = e.getKey();
            if (key == null || key.isEmpty()) continue;
            // 状态机的键是 "siid:piid"，推送里是 "siid.piid"
            key = key.replace(':', '.');
            try {
                JSONObject one = new JSONObject();
                one.put("key", key);
                one.put("value", v);
                one.put("timeMillis", now);
                arr.put(one);
            } catch (Throwable ignored) {
                // 单条拼不出来不影响整批
            }
        }
        return arr;
    }

    /** 在参数里找回调：带指定方法（名字+参数个数）的那个对象。*/
    private static Object findCallback(Object[] args, Object... nameAndArgc) {
        for (Object a : args) {
            if (a == null) continue;
            boolean ok = true;
            for (int i = 0; i + 1 < nameAndArgc.length; i += 2) {
                String name = (String) nameAndArgc[i];
                int argc = (Integer) nameAndArgc[i + 1];
                if (!hasMethod(a.getClass(), name, argc)) {
                    ok = false;
                    break;
                }
            }
            if (ok) return a;
        }
        return null;
    }

    private static boolean hasMethod(Class<?> c, String name, int argc) {
        return Reflect.hasMethod(c, name, argc);
    }
}

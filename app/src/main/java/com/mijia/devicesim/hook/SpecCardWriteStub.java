/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-16 16:22:00 +08:00
 */
package com.mijia.devicesim.hook;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import com.mijia.devicesim.core.CallLog;
import com.mijia.devicesim.core.ConfigRepository;
import com.mijia.devicesim.core.Consts;
import com.mijia.devicesim.core.DeviceStateStore;
import com.mijia.devicesim.core.HookReport;
import com.mijia.devicesim.core.Log;
import com.mijia.devicesim.core.MiotSpec;
import com.mijia.devicesim.core.Reflect;
import com.mijia.devicesim.core.SimDevice;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * spec 卡片的<b>写</b>闸口：{@code DeviceCardApi$SpecPropertyApi#setDeviceSpecProp} /
 * {@code DeviceCardApi$SpecActionApi#setDeviceSpecAction}（v588）。
 *
 * <p>为什么补这一层：v585–v587 把系统控制中心「融合设备中心」的在线态掰正之后，卡片能进、
 * 能亮，但点开关没反应。原因是融合面板（以及首页 spec 卡）的属性/动作下发<b>不走</b>
 * 详情页那几条已经接管的链路（{@code XmPluginHostApi.setPropertyValue}、
 * {@code callSmartHomeAPI("/miotspec/prop/set")}），而是走自己的 spec 卡通道：
 * <pre>
 * ControlToggleCardItem / ControlXxxCardItem
 *   → y18.OooOO0O(...)                       （读：y18.OooO0OO → DeviceCardApi.OooOO0o，
 *                                             这条已被 SpecCardReadStub 接管）
 *   → DeviceCardApi$SpecPropertyApi.setDeviceSpecProp(Context, List&lt;PropertyParam&gt;, cb)
 *       · 拼 {"params":[{did,siid,piid,value}],"datasource":n} POST /miotspec/prop/set
 *       · 或走本地直连 CardLocalControlHelper（中枢外网状态）后仍回云端
 *   → （动作同理）DeviceCardApi$SpecActionApi.setDeviceSpecAction(Context, ActionParam, cb)
 * </pre>
 * 假 did 在云端不存在，这条请求必然失败 → 卡片点了不动、或者弹「设备离线 / 操作失败」。
 *
 * <p>所以在这里一次接住：整批都是「启用中的模拟设备」才接管（有一条不是就整批放行，
 * 真设备的批次一个字节都不碰），逐条落到 {@link DeviceStateStore#write}，动作走
 * {@link SpecPanelHook#applyActionEffect}，再把结果就地回填到入参对象上、
 * {@code onSuccess} 交回调用方 —— 原方法的网络请求不再发出。
 *
 * <p>转发（夺舍）与 HA 下发都藏在 {@code DeviceStateStore.write} 里，
 * 所以这里不需要重复处理：写成功就等于「HA 收到、真设备收到」。
 */
public final class SpecCardWriteStub {

    private static final String GROUP = "specwrite";
    private static final String CL_PROP_API =
            "com.xiaomi.smarthome.newui.card.DeviceCardApi$SpecPropertyApi";
    private static final String CL_ACTION_API =
            "com.xiaomi.smarthome.newui.card.DeviceCardApi$SpecActionApi";

    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private static volatile boolean sInstalled;

    private SpecCardWriteStub() {
    }

    public static void install(XC_LoadPackage.LoadPackageParam lpparam) {
        if (sInstalled) return;
        sInstalled = true;

        int prop = HookSniper.hook(lpparam.classLoader, GROUP, CL_PROP_API,
                new String[]{"setDeviceSpecProp"},
                HookSniper.Shape.of(null, "Context", "List", null),
                PROP_SET);
        int act = HookSniper.hook(lpparam.classLoader, GROUP, CL_ACTION_API,
                new String[]{"setDeviceSpecAction"},
                HookSniper.Shape.of(null, "Context", "ActionParam", null),
                ACTION);

        if (prop > 0 || act > 0) {
            HookReport.ok(GROUP, "write", "spec 卡片写本地应答（属性 " + prop + " / 动作 " + act + " 个挂点）");
        } else {
            HookReport.skip(GROUP, "write", "没找到 spec 卡片写入口，卡片控制仍走云端");
        }
        Log.d("spec 卡片写闸口: prop=" + prop + " action=" + act);
    }

    /* ---------- 写属性 ---------- */

    private static final XC_MethodHook PROP_SET = new XC_MethodHook() {
        @Override
        protected void beforeHookedMethod(MethodHookParam param) {
            try {
                if (param.args == null || param.args.length < 3) return;
                Object listArg = param.args[1];
                Object callback = param.args[2];
                if (!(listArg instanceof List) || callback == null) return;
                List<?> list = (List<?>) listArg;
                if (list.isEmpty()) return;

                Context ctx = DeviceListHook.context();
                if (ctx == null) return;

                // 整批校验：全部是 PropertyParam、全部属于启用中的模拟设备、spec 都拿得到
                List<Object[]> plan = new ArrayList<>(list.size());
                for (Object p : list) {
                    if (p == null) return;
                    Class<?> c = p.getClass();
                    if (!Reflect.hasMethod(c, "getDid", 0) || !Reflect.hasMethod(c, "getValue", 0)) return;
                    String did = str(call(p, "getDid"));
                    if (did == null || did.isEmpty() || !Consts.isSimulatedDid(did)) return;
                    SimDevice dev;
                    try {
                        dev = ConfigRepository.current().findEnabledByDid(did);
                    } catch (Throwable t) {
                        return;
                    }
                    if (dev == null) return;
                    MiotSpec spec = DeviceListHook.specOf(dev);
                    if (spec == null) return;
                    plan.add(new Object[]{p, dev, spec, did});
                }

                int written = 0;
                for (Object[] row : plan) {
                    Object p = row[0];
                    SimDevice dev = (SimDevice) row[1];
                    MiotSpec spec = (MiotSpec) row[2];
                    String did = (String) row[3];
                    int siid = intOf(call(p, "getSiid"));
                    int piid = intOf(call(p, "getPiid"));
                    Object value = call(p, "getValue");
                    // 主动下发（夺舍）：与其它写通道口径一致，先试真设备
                    try {
                        com.mijia.devicesim.bridge.ForwardBridge.tryActiveForward(ctx, dev, did,
                                siid, piid, com.mijia.devicesim.bridge.ForwardBridge.KIND_PROPERTY, value);
                    } catch (Throwable ignored) {
                    }
                    Object applied = DeviceStateStore.write(ctx, dev, spec, siid, piid, value);
                    try {
                        call(p, "setValue", applied == null ? value : applied);
                    } catch (Throwable ignored) {
                    }
                    try {
                        call(p, "setResultCode", 0);
                    } catch (Throwable ignored) {
                    }
                    try {
                        call(p, "setTimestamp", System.currentTimeMillis());
                    } catch (Throwable ignored) {
                    }
                    written++;
                }

                param.setResult(null);
                final Object cb = callback;
                final List<?> out = list;
                MAIN.post(new Runnable() {
                    @Override
                    public void run() {
                        HookUtil.success(cb, out);
                    }
                });
                Log.d("spec 卡片写属性: did=" + plan.get(0)[3] + " 落 " + written + "/" + plan.size() + " 项");
                CallLog.record(ctx, CallLog.OP_SET, (String) plan.get(0)[3],
                        ((SimDevice) plan.get(0)[1]).model, "spec-card-set", written, plan.size(), 0,
                        "DeviceCardApi.SpecPropertyApi");
            } catch (Throwable t) {
                Log.v("spec 写放行: " + HookUtil.shortMsg(t));
            }
        }
    };

    /* ---------- 动作 ---------- */

    private static final XC_MethodHook ACTION = new XC_MethodHook() {
        @Override
        protected void beforeHookedMethod(MethodHookParam param) {
            try {
                if (param.args == null || param.args.length < 3) return;
                Object ap = param.args[1];
                Object callback = param.args[2];
                if (ap == null || callback == null) return;
                Class<?> c = ap.getClass();
                if (!Reflect.hasMethod(c, "getDid", 0) || !Reflect.hasMethod(c, "getAiid", 0)) return;
                String did = str(call(ap, "getDid"));
                if (did == null || did.isEmpty() || !Consts.isSimulatedDid(did)) return;
                SimDevice dev = ConfigRepository.current().findEnabledByDid(did);
                Context ctx = DeviceListHook.context();
                if (dev == null || ctx == null) return;

                int siid = intOf(call(ap, "getSiid"));
                int aiid = intOf(call(ap, "getAiid"));

                // 主动下发（夺舍）：动作翻译成真设备的另一个 action
                Object actIn = null;
                try {
                    actIn = call(ap, "getIn");
                } catch (Throwable ignored) {
                }
                try {
                    com.mijia.devicesim.bridge.ForwardBridge.ActiveRule ar =
                            com.mijia.devicesim.bridge.ForwardBridge.activeRuleFor(
                                    dev, siid, aiid,
                                    com.mijia.devicesim.bridge.ForwardBridge.KIND_ACTION, actIn);
                    if (ar != null && com.mijia.devicesim.bridge.ForwardBridge.fire(ctx, ar)) {
                        com.mijia.devicesim.bridge.ForwardBridge.record(ctx, dev, did,
                                Consts.actionKey(siid, aiid),
                                com.mijia.devicesim.bridge.ForwardBridge.diagRule(ar));
                        param.setResult(null);
                        final Object cb0 = callback;
                        final Object out0 = ap;
                        MAIN.post(new Runnable() {
                            @Override
                            public void run() {
                                HookUtil.success(cb0, out0);
                            }
                        });
                        return;
                    }
                } catch (Throwable ignored) {
                }

                SpecPanelHook.applyActionEffect(dev, did, siid, aiid, ap);
                try {
                    com.mijia.devicesim.bridge.HaBridge.onAction(ctx, did, siid, aiid);
                } catch (Throwable ignored) {
                }
                try {
                    call(ap, "setResultCode", 0);
                } catch (Throwable ignored) {
                }

                param.setResult(null);
                final Object cb = callback;
                final Object out = ap;
                MAIN.post(new Runnable() {
                    @Override
                    public void run() {
                        HookUtil.success(cb, out);
                    }
                });
                Log.d("spec 卡片动作: " + dev.model + " " + siid + ":" + aiid);
                CallLog.record(ctx, CallLog.OP_ACTION, did, dev.model,
                        Consts.actionKey(siid, aiid), 1, 1, 0, "spec-card-action");
            } catch (Throwable t) {
                Log.v("spec 动作放行: " + HookUtil.shortMsg(t));
            }
        }
    };

    /* ---------- 小工具 ---------- */

    private static Object call(Object target, String name, Object... args) {
        return XposedHelpers.callMethod(target, name, args);
    }

    private static int intOf(Object v) {
        if (v instanceof Number) return ((Number) v).intValue();
        if (v instanceof String) {
            try {
                return Integer.parseInt((String) v);
            } catch (Throwable ignored) {
            }
        }
        return -1;
    }

    private static String str(Object v) {
        return v == null ? null : String.valueOf(v);
    }
}
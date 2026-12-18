/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-09 12:17:22 +08:00
 */
package com.mijia.devicesim.hook;

import android.content.Context;

import com.mijia.devicesim.core.CallLog;
import com.mijia.devicesim.core.ConfigRepository;
import com.mijia.devicesim.core.Consts;
import com.mijia.devicesim.core.DeviceStateStore;
import com.mijia.devicesim.core.Log;
import com.mijia.devicesim.core.MiotSpec;
import com.mijia.devicesim.core.SimDevice;

import java.util.ArrayList;
import java.util.List;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;
import com.mijia.devicesim.logic.Values;

/**
 * 控制面板可交互（plan Phase 4 的核心）。
 *
 * <p>大白话：米家面板点一下开关，最终都会走到 {@code DeviceController} 这一个类上；
 * 这个类负责「把属性读写请求发到云端/局域网」。我们把这个类的几个入口拦下来，
 * 请求不出门，直接查模块自己的状态机 {@link DeviceStateStore}，然后用它原本的回调
 * {@code Callback.onSuccess(...)} 把结果交回去 —— 面板看到的就是「控制成功、数值变了」。
 *
 * <p>为什么只挂这一层就够：插件面板（JS/RN）里的 {@code XmPluginHostApi.getPropertyValues /
 * setPropertyValue / doAction}，实现类内部都是先 {@code getSpecDeviceController(did)} 再调这几个方法
 * （11.9.705 实测，见 docs/HOOKS.md），所以在这里挂一次，主程 UI 和插件面板一起接住；
 * 两层都挂会让同一次调用回调两次，反而把面板搞乱。
 *
 * <p>类名 {@code com.xiaomi.smarthome.device.api.spec.operation.controller.DeviceController}
 * 是公开 API（给插件作者用的），R8 不会改它 —— 这也是这套钩子能长期稳的原因。
 */
public final class SpecPanelHook {

    private static final String GROUP = "control";
    private static final String CL_CONTROLLER =
            "com.xiaomi.smarthome.device.api.spec.operation.controller.DeviceController";
    private static final String CL_PROPERTY_PARAM =
            "com.xiaomi.smarthome.device.api.spec.operation.PropertyParam";
    private static final String CL_DEVICE_STAT = "com.xiaomi.smarthome.device.api.DeviceStat";

    private static volatile ClassLoader sLoader;

    private SpecPanelHook() {
    }

    public static void install(XC_LoadPackage.LoadPackageParam lpparam) {
        sLoader = lpparam.classLoader;
        ClassLoader loader = lpparam.classLoader;
        // 五个入口全按「名字 + 参数形状」挂；设备控制层改名后在同类里按名字兜底。
        // 类晚加载时由侦察兵等，面板第一次打开再补挂也不会漏。
        HookSniper.hook(loader, GROUP, CL_CONTROLLER, new String[]{"getSpecProperties"},
                HookSniper.Shape.of(null, "Context", "List", "Callback"),
                "getSpecProperties", GET_SPEC_PROPS);
        HookSniper.hook(loader, GROUP, CL_CONTROLLER, new String[]{"setSpecProperty"},
                HookSniper.Shape.of(null, "Context", "PropertyParam", "Callback"),
                "setSpecProperty", SET_SPEC_PROPERTY);
        HookSniper.hook(loader, GROUP, CL_CONTROLLER, new String[]{"doAction"},
                HookSniper.Shape.of(null, "Context", "ActionParam", "Callback"),
                "doAction", DO_ACTION);
        HookSniper.hook(loader, GROUP, CL_CONTROLLER, new String[]{"getPropertyValue"},
                HookSniper.Shape.of(null, "int", "int"),
                "getPropertyValue", GET_PROPERTY_VALUE);
        // v362：新版米家（11.11.501）面板/卡片还有一条「直接读 DeviceStat 字段」的路，
        // 不经过 DeviceController。之前只挂控制器，详情页电源开关会读到造 Bean 时的旧值，
        // 表现为「卡片开了、详情页还是关」。这里补上同一个状态机的同步单属性读。
        // 11.10.703 的 DeviceStat 已经是纯 Parcelable（只剩 describeContents/equals 之类），
        // 这条读口不存在了 —— 按可选挂点处理，别再把它算成体检失败。
        HookSniper.hookOptional(loader, GROUP, CL_DEVICE_STAT, new String[]{"getPropertyValue"},
                HookSniper.Shape.of(null, "int", "int"),
                "getPropertyValue", STAT_GET_PROPERTY_VALUE);
        HookSniper.hook(loader, GROUP, CL_CONTROLLER, new String[]{"subscribeProperty"},
                HookSniper.Shape.of(null, "DeviceStat", "List", "Callback"),
                "subscribeProperty", SUBSCRIBE);
    }

    /* ---------- 读 ---------- */

    /**
     * {@code getSpecProperties(Context, List<PropertyParam>, Callback)}：
     * 逐个填本地值，成功回调，原方法不再执行（否则真发请求 → 离线失败 → 面板显示「设备离线」）。
     */
    private static final XC_MethodHook GET_SPEC_PROPS = new XC_MethodHook() {
        @Override
        protected void beforeHookedMethod(MethodHookParam param) {
            String did = didOf(param.thisObject);
            if (!Consts.isSimulatedDid(did)) return;
            try {
                SimDevice dev = ConfigRepository.current().findEnabledByDid(did);
                if (dev == null) return;
                // HA -> 米家：面板读属性时顺带拉一次 HA 状态（内部有节流，不会每次都请求）。
                com.mijia.devicesim.bridge.HaBridge.pollThrottled(DeviceListHook.context());
                MiotSpec spec = DeviceListHook.specOf(dev);
                List<?> params = (List<?>) param.args[1];
                Object callback = param.args[2];
                List<Object> filled = new ArrayList<>();
                long t0 = System.currentTimeMillis();
                if (params != null) {
                    for (Object p : params) {
                        Object v = readOne(dev, spec, p);
                        if (v != MISS) filled.add(v == null ? p : setValueIn(p, v));
                        // 注意：属性值本身可以是 null（未初始化），也要照样回填
                    }
                }
                if (params == null || params.isEmpty()) {
                    filled = snapshotValues(dev, spec);
                }
                HookUtil.success(callback, filled);
                param.setResult(null);
                CallLog.record(DeviceListHook.context(), CallLog.OP_GET, did, dev.model,
                        params == null ? "all" : String.valueOf(params.size()),
                        params == null ? 0 : params.size(), filled.size(),
                        System.currentTimeMillis() - t0, "getSpecProperties");
            } catch (Throwable t) {
                // 兜底：放行原方法，让米家自己走一遍（大概率失败，但不会崩）
                Log.e("本地读属性失败，放行原逻辑", t);
            }
        }
    };

    /** {@code getPropertyValue(int siid, int piid)}：同步单属性读，通用面板和卡片都用它。*/
    private static final XC_MethodHook GET_PROPERTY_VALUE = new XC_MethodHook() {
        @Override
        protected void beforeHookedMethod(MethodHookParam param) {
            String did = didOf(param.thisObject);
            if (!Consts.isSimulatedDid(did)) return;
            try {
                SimDevice dev = ConfigRepository.current().findEnabledByDid(did);
                if (dev == null) return;
                // HA -> 米家：面板读单属性时也拉一次（节流保证同一时刻只拉一次）。
                com.mijia.devicesim.bridge.HaBridge.pollThrottled(DeviceListHook.context());
                MiotSpec spec = DeviceListHook.specOf(dev);
                int siid = (Integer) param.args[0];
                int piid = (Integer) param.args[1];
                Object v = DeviceStateStore.read(DeviceListHook.context(), dev, spec, siid, piid);
                param.setResult(v);
                CallLog.record(DeviceListHook.context(), CallLog.OP_GET, did, dev.model,
                        Consts.propKey(siid, piid), 1, 1, 0, "getPropertyValue");
            } catch (Throwable t) {
                Log.e("getPropertyValue 本地读失败", t);
            }
        }
    };

    /** v362：DeviceStat.getPropertyValue —— 面板/卡片直接读字段那条路，同样走本地状态机。 */
    private static final XC_MethodHook STAT_GET_PROPERTY_VALUE = new XC_MethodHook() {
        @Override
        protected void beforeHookedMethod(MethodHookParam param) {
            String did = didOf(param.thisObject);
            if (!Consts.isSimulatedDid(did)) return;
            try {
                SimDevice dev = ConfigRepository.current().findEnabledByDid(did);
                if (dev == null) return;
                MiotSpec spec = DeviceListHook.specOf(dev);
                int siid = (Integer) param.args[0];
                int piid = (Integer) param.args[1];
                Object v = DeviceStateStore.read(DeviceListHook.context(), dev, spec, siid, piid);
                param.setResult(v);
            } catch (Throwable t) {
                Log.v("DeviceStat 单属性读跳过: " + HookUtil.shortMsg(t));
            }
        }
    };

    /* ---------- 写 ---------- */

    /** {@code setSpecProperty(Context, PropertyParam, Callback)}：写本地状态机并落盘。*/
    private static final XC_MethodHook SET_SPEC_PROPERTY = new XC_MethodHook() {
        @Override
        protected void beforeHookedMethod(MethodHookParam param) {
            Object pp = param.args[1];
            String did = stringOf(pp, "getDid");
            if (!Consts.isSimulatedDid(did)) return;
            try {
                SimDevice dev = ConfigRepository.current().findEnabledByDid(did);
                if (dev == null) return;
                int siid = intOf(pp, "getSiid");
                int piid = intOf(pp, "getPiid");
                Object want = XposedHelpers.callMethod(pp, "getValue");
                MiotSpec spec = DeviceListHook.specOf(dev);
                Context ctx = DeviceListHook.context();

                // 夺舍转发（v205 主动下发）：按值分派到真设备动作
                com.mijia.devicesim.bridge.ForwardBridge.ActiveRule ar =
                        com.mijia.devicesim.bridge.ForwardBridge.activeRuleFor(dev, siid, piid,
                                com.mijia.devicesim.bridge.ForwardBridge.KIND_PROPERTY, want);
                if (ar != null && com.mijia.devicesim.bridge.ForwardBridge.fire(ctx, ar)) {
                    com.mijia.devicesim.bridge.ForwardBridge.record(ctx, dev, did,
                            Consts.propKey(siid, piid) + "=" + brief(want),
                            com.mijia.devicesim.bridge.ForwardBridge.diagRule(ar));
                    HookUtil.success(param.args[2], pp);
                    param.setResult(null);
                    return;
                }
                // 夺舍转发（同构设备）：改写参数 did/编号后放行米家原生链路驱动真设备。
                com.mijia.devicesim.bridge.ForwardBridge.Rule fr =
                        com.mijia.devicesim.bridge.ForwardBridge.ruleFor(dev, siid, piid,
                                com.mijia.devicesim.bridge.ForwardBridge.KIND_PROPERTY);
                if (fr != null && com.mijia.devicesim.bridge.ForwardBridge.rewrite(pp, fr, did)) {
                    com.mijia.devicesim.bridge.ForwardBridge.record(ctx, dev, did,
                            Consts.propKey(siid, piid), fr);
                    return;
                }

                Object stored = DeviceStateStore.write(ctx, dev, spec, siid, piid, want);
                // HA 下发已统一下沉到 DeviceStateStore.write()，此处不再重复调用
                HookUtil.success(param.args[2], pp);
                param.setResult(null);
                CallLog.record(DeviceListHook.context(), CallLog.OP_SET, did, dev.model,
                        Consts.propKey(siid, piid), 1, 1, 0, "setSpecProperty " + brief(want) + " -> " + brief(stored));
            } catch (Throwable t) {
                Log.e("本地写属性失败，放行原逻辑", t);
            }
        }
    };

    /** {@code doAction(Context, ActionParam, Callback)}：离线时动作只记流水、返回成功。*/
    private static final XC_MethodHook DO_ACTION = new XC_MethodHook() {
        @Override
        protected void beforeHookedMethod(MethodHookParam param) {
            Object ap = param.args[1];
            String did = stringOf(ap, "getDid");
            if (!Consts.isSimulatedDid(did)) return;
            try {
                SimDevice dev = ConfigRepository.current().findEnabledByDid(did);
                if (dev == null) return;
                int siid = intOf(ap, "getSiid");
                int aiid = intOf(ap, "getAiid");

                // 夺舍转发（v205 主动下发）：动作翻译成真设备的另一个 action
                Object actIn = null;
                try { actIn = XposedHelpers.callMethod(ap, "getIn"); } catch (Throwable ignored) { }
                com.mijia.devicesim.bridge.ForwardBridge.ActiveRule ar =
                        com.mijia.devicesim.bridge.ForwardBridge.activeRuleFor(dev, siid, aiid,
                                com.mijia.devicesim.bridge.ForwardBridge.KIND_ACTION, actIn);
                if (ar != null && com.mijia.devicesim.bridge.ForwardBridge.fire(
                        DeviceListHook.context(), ar)) {
                    com.mijia.devicesim.bridge.ForwardBridge.record(DeviceListHook.context(), dev, did,
                            Consts.actionKey(siid, aiid),
                            com.mijia.devicesim.bridge.ForwardBridge.diagRule(ar));
                    HookUtil.success(param.args[2], ap);
                    param.setResult(null);
                    return;
                }
                // 夺舍转发（同构设备）：动作改参数 did/编号后放行米家原生链路驱动真设备。
                com.mijia.devicesim.bridge.ForwardBridge.Rule fr =
                        com.mijia.devicesim.bridge.ForwardBridge.ruleFor(dev, siid, aiid,
                                com.mijia.devicesim.bridge.ForwardBridge.KIND_ACTION);
                if (fr != null && com.mijia.devicesim.bridge.ForwardBridge.rewrite(ap, fr, did)) {
                    com.mijia.devicesim.bridge.ForwardBridge.record(DeviceListHook.context(), dev, did,
                            Consts.actionKey(siid, aiid), fr);
                    return;
                }

                // 动作的副作用（比如 toggle 翻转开关）能推出来的就顺手推，推不出来就只回成功
                applyActionEffect(dev, did, siid, aiid, ap);
                // 米家 -> HA：动作也下发（toggle 翻转的开关状态由 applyActionEffect 写入后带上）。
                com.mijia.devicesim.bridge.HaBridge.onAction(DeviceListHook.context(), did, siid, aiid);
                HookUtil.success(param.args[2], ap);
                param.setResult(null);
                CallLog.record(DeviceListHook.context(), CallLog.OP_ACTION, did, dev.model,
                        siid + ":" + aiid, 1, 1, 0, "doAction");
            } catch (Throwable t) {
                Log.e("本地动作失败，放行原逻辑", t);
            }
        }
    };

    /** {@code subscribeProperty(DeviceStat, List, Callback)}：订阅直接回一次当前值。*/
    private static final XC_MethodHook SUBSCRIBE = new XC_MethodHook() {
        @Override
        protected void beforeHookedMethod(MethodHookParam param) {
            String did = didOf(param.thisObject);
            if (!Consts.isSimulatedDid(did)) return;
            try {
                SimDevice dev = ConfigRepository.current().findEnabledByDid(did);
                if (dev == null) return;
                // HA -> 米家：订阅建立时拉一次 HA 状态（节流）。
                com.mijia.devicesim.bridge.HaBridge.pollThrottled(DeviceListHook.context());
                MiotSpec spec = DeviceListHook.specOf(dev);
                List<?> params = (List<?>) param.args[1];
                List<Object> out = new ArrayList<>();
                if (params != null) {
                    for (Object p : params) {
                        Object v = readOne(dev, spec, p);
                        if (v != MISS) out.add(v == null ? p : setValueIn(p, v));
                    }
                } else {
                    out = snapshotValues(dev, spec);
                }
                HookUtil.success(param.args[2], out);
                param.setResult(null);
                CallLog.record(DeviceListHook.context(), CallLog.OP_SUBSCRIBE, did, dev.model,
                        String.valueOf(out.size()), out.size(), out.size(), 0, "subscribeProperty");
            } catch (Throwable t) {
                Log.e("本地订阅失败，放行原逻辑", t);
            }
        }
    };

    /* ---------- 内部 ---------- */

    private static final Object MISS = new Object();

    /**
     * 一个 PropertyParam（或只带 siid/piid 的过滤器）→ 本地值。
     * 返回 {@link #MISS} 表示这个对象不是属性参数，跳过。
     */
    private static Object readOne(SimDevice dev, MiotSpec spec, Object p) {
        try {
            int siid = intOf(p, "getSiid");
            int piid = intOf(p, "getPiid");
            Context ctx = DeviceListHook.context();
            return DeviceStateStore.read(ctx, dev, spec, siid, piid);
        } catch (Throwable t) {
            return MISS;
        }
    }

    /** 把值写回 PropertyParam（{@code setValue(Object)} 返回自身，这里也照样返回对象本身）。*/
    private static Object setValueIn(Object p, Object value) {
        try {
            XposedHelpers.callMethod(p, "setValue", value);
        } catch (Throwable t) {
            Log.v("回填 PropertyParam 失败: " + HookUtil.shortMsg(t));
        }
        return p;
    }

    /** 没给具体属性列表时：把该设备全部可读属性造成长列表交回去。*/
    private static List<Object> snapshotValues(SimDevice dev, MiotSpec spec) {
        List<Object> out = new ArrayList<>();
        if (dev == null || spec == null || sLoader == null) return out;
        try {
            Class<?> pp = XposedHelpers.findClass(CL_PROPERTY_PARAM, sLoader);
            Context ctx = DeviceListHook.context();
            for (MiotSpec.Prop prop : spec.allProps()) {
                if (!prop.readable()) continue;
                Object obj = XposedHelpers.newInstance(pp, dev.did, prop.siid, prop.iid);
                XposedHelpers.callMethod(obj, "setValue",
                        DeviceStateStore.read(ctx, dev, spec, prop.siid, prop.iid));
                out.add(obj);
            }
        } catch (Throwable t) {
            Log.v("构造 PropertyParam 列表失败: " + HookUtil.shortMsg(t));
        }
        return out;
    }

    /**
     * 动作的可见效果：MIoT 里 {@code toggle}（siid:aiid 常见为 power-service 的 toggle）
     * 语义就是翻转同服务的 on 属性；识别不了就什么都不做，只回成功。
     */
    static void applyActionEffect(SimDevice dev, String did, int siid, int aiid, Object ap) {
        try {
            MiotSpec spec = DeviceListHook.specOf(dev);
            if (spec == null) return;
            MiotSpec.Action action = spec.findAction(siid, aiid);
            if (action == null) return;
            // v363：MIoT spec 里动作 type 大小写不固定（实测 airp.mp4 是 "Toggle"），
            // 原来 endsWith("toggle") 大小写敏感，导致 toggle 根本没被识别、电源翻不过来。
            String type = action.type == null ? "" : action.type.toLowerCase(java.util.Locale.ROOT);
            Context ctx = DeviceListHook.context();
            if (type.endsWith("toggle")) {
                // toggle 的定义就是翻转同服务的 power 属性（MIoT 规范里 power 恒为 siid:1）
                MiotSpec.Prop on = spec.findProp(siid, 1);
                if (on != null) {
                    Object cur = DeviceStateStore.read(ctx, dev, spec, on.siid, on.iid);
                    Object next = !truthy(cur);
                    DeviceStateStore.write(ctx, dev, spec, on.siid, on.iid, next);
                    // v362：卡片电源按钮走的是 toggle 动作而不是写属性。留一条明确流水，
                    // 下次诊断就能区分「卡片 toggle 翻转」和「详情页直接写属性」两条通道。
                    CallLog.record(ctx, CallLog.OP_ACTION, did, dev.model,
                            Consts.actionKey(siid, aiid), aiid,
                            1, 0, "toggle -> " + Consts.propKey(on.siid, on.iid) + "=" + brief(next));
                }
            }
        } catch (Throwable t) {
            Log.v("动作效果忽略: " + HookUtil.shortMsg(t));
        }
    }

    private static boolean truthy(Object v) {
        if (v == null) return false;
        if (v instanceof Boolean) return (Boolean) v;
        if (v instanceof Number) return ((Number) v).doubleValue() != 0;
        return !"0".equals(String.valueOf(v)) && !"false".equalsIgnoreCase(String.valueOf(v));
    }

    /**
     * 上一次读 did 的控制器对象与读到的 did。
     *
     * <p>v578：{@code getPropertyValue} 每帧每条属性都会进来，旧实现每次都走一次
     * {@code XposedHelpers.getObjectField}（JNI + 字段解析）。面板一次只读一台设备，
     * 同一个控制器对象会被连续问几十次，按对象身份留一格缓存就够；换了设备对象
     * 身份不等，立刻重新读，不会串味。
     *
     * <p>缓存里的对象用弱引用：详情页关掉后控制器可以被回收，不会因为这一格缓存赖着不放。
     */
    private static final java.lang.ref.WeakReference<Object> DID_HIT_OWNER = new java.lang.ref.WeakReference<>(null);
    private static final java.lang.ref.WeakReference<Object> DID_MISS_OWNER = new java.lang.ref.WeakReference<>(null);
    /** 与上面的弱引用配对：引用被回收时 get() 返回 null，天然让缓存失效。*/
    private static volatile java.lang.ref.WeakReference<Object> sDidHitOwner = DID_HIT_OWNER;
    private static volatile java.lang.ref.WeakReference<Object> sDidMissOwner = DID_MISS_OWNER;
    private static volatile String sDidValue;

    private static String didOf(Object controller) {
        if (controller == null) return null;
        if (controller == sDidHitOwner.get()) return sDidValue;
        if (controller == sDidMissOwner.get()) return null;
        Object v = HookUtil.readFieldQuiet(controller, "did");
        if (v == null) {
            try {
                v = XposedHelpers.callMethod(controller, "getDid");
            } catch (Throwable ignored) {
            }
        }
        if (v == null) {
            // 读不到也别每帧重试一遍反射：同一对象只试一次，换对象再试
            sDidMissOwner = new java.lang.ref.WeakReference<>(controller);
            sDidHitOwner = DID_HIT_OWNER;
            return null;
        }
        sDidValue = String.valueOf(v);
        sDidHitOwner = new java.lang.ref.WeakReference<>(controller);
        sDidMissOwner = DID_MISS_OWNER;
        return sDidValue;
    }

    private static String stringOf(Object target, String getter) {
        try {
            Object v = XposedHelpers.callMethod(target, getter);
            return v == null ? null : String.valueOf(v);
        } catch (Throwable t) {
            return null;
        }
    }

    private static int intOf(Object target, String getter) {
        Object v;
        try {
            v = XposedHelpers.callMethod(target, getter);
        } catch (Throwable t) {
            throw new IllegalArgumentException(getter + " 不可用: " + HookUtil.shortMsg(t));
        }
        if (!(v instanceof Number)) throw new IllegalArgumentException(getter + " 不是数字: " + v);
        return ((Number) v).intValue();
    }

    private static String brief(Object v) {
        return Values.brief(v);
    }
}

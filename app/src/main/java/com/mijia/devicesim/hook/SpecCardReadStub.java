/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-03 20:39:37 +08:00
 */
package com.mijia.devicesim.hook;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import com.mijia.devicesim.core.ConfigRepository;
import com.mijia.devicesim.core.Consts;
import com.mijia.devicesim.core.DeviceStateStore;
import com.mijia.devicesim.core.HookReport;
import com.mijia.devicesim.core.Log;
import com.mijia.devicesim.core.MiotSpec;
import com.mijia.devicesim.core.Reflect;
import com.mijia.devicesim.core.SimDevice;
import com.mijia.devicesim.core.SpecKey;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * spec 卡片属性读的本地应答层：{@code DeviceCardApi.OooOO0o(...)}。
 *
 * <p>为什么最后一层要挂在这里：RN 详情页（{@code PluginRNActivity}）的取数链路是
 * {@code fetchMain → fetchProps(MAIN_PROPS) → _miot.Service.spec.getPropertiesValue(specs)}，
 * 进到 Java 侧之后是
 * {@code PluginHostApiImpl.getPropertyValues → p28.OooO0O0 → DeviceCardApi.OooOO0o}，
 * 最终由 {@code OooOOO0} 拼一个 HTTP POST 打 {@code /miotspec/prop/get}。
 * 假设备云端根本不存在，这条请求必然拿不到值 → 页面一直用 store 里的默认值
 * （{@code power=false}），表现就是「进详情页永远是关灯、亮度 0%，退出再进又复原」。
 *
 * <p>前面的几层（HostApiPanelHook / RnCloudStub / RnSpecHook）都只能在各自的出口成立，
 * 实测详情页这条读压根没经过它们；{@code OooOO0o} 是 p28 唯一汇总入口（整个包里只有
 * p28 调它），所以在这里一次性接住：只要这一批 SpecParam 全部属于启用中的模拟设备，
 * 就按 {@link DeviceStateStore} 的当前值就地回填（value / resultCode=0 / timestamp），
 * 再把回调 {@code onSuccess} 交给它 —— 原方法的网络请求不再发出。
 *
 * <p>安全边界：
 * <ul>
 *   <li>集合里只要有一个不是 {@code PropertyParam}（比如事件 EventParam）→ 整批放行；</li>
 *   <li>只要有一个 did 不是启用中的模拟设备 → 整批放行，真设备一个字节都不碰；</li>
 *   <li>{@code SpecParamFilter} 判为屏蔽的项按原逻辑置 -1001，不回填；</li>
 *   <li>状态机里没有值的项保持原状（页面会按未取到处理），绝不编造。</li>
 * </ul>
 */
public final class SpecCardReadStub {

    private static final String GROUP = "specread";
    private static final String CL_CARD_API = "com.xiaomi.smarthome.newui.card.DeviceCardApi";
    private static final String CL_UPDATER = "com.xiaomi.smarthome.device.SpecStateUpdater";

    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private static volatile boolean sInstalled;

    private SpecCardReadStub() {
    }

    public static void install(XC_LoadPackage.LoadPackageParam lpparam) {
        if (sInstalled) return;
        sInstalled = true;
        // 路线一（11.11.5xx 及更早）：spec 卡聚合器 DeviceCardApi.OooOO0o(Context, Collection, int, filter, cb)。
        // 方法名是混淆名（各版本可能不同），先按名字+形状；名字在但签名变了会自动退回按名全挂
        int n = HookSniper.hook(lpparam.classLoader, GROUP, CL_CARD_API,
                new String[]{"OooOO0o"},
                HookSniper.Shape.of(null, "Context", "Collection", "int", "SpecParamFilter", "c61"),
                "OooOO0o", READ);
        // 路线二（11.11.6xx 起）：外层 DeviceCardApi 被 R8 合并掉了，读请求汇总到未混淆的
        // SpecStateUpdater.updateState(Map<did, Collection<"prop.siid.piid">>, long, cb)，
        // 由历史门面的静态工具类自己拼 /miotspec/prop/get。类名/方法名都未混淆，跨版本最稳。
        int u = HookSniper.hook(lpparam.classLoader, GROUP, CL_UPDATER,
                new String[]{"updateState"},
                HookSniper.Shape.anyArgs(null),
                "updateState", UPDATE);
        if (n > 0 || u > 0) {
            HookReport.ok(GROUP, "spec-read", "属性读本地应答：卡片聚合 " + n + " / 订阅汇总 " + u);
        } else {
            HookReport.skip(GROUP, "spec-read", "两个读入口都没找到，详情页数值仍走云端");
        }
        Log.d("spec 卡片读闸口: 聚合=" + n + " 汇总=" + u);
    }

    /* ---------- 读属性：本地状态机直接应答 ---------- */

    private static final XC_MethodHook READ = new XC_MethodHook() {
        @Override
        protected void beforeHookedMethod(MethodHookParam param) {
            try {
                if (param.args == null) return;
                Collection<?> coll = null;
                Object callback = null;
                Object filter = null;
                Integer source = null;
                for (Object a : param.args) {
                    if (a == null) continue;
                    if (a instanceof Collection) {
                        coll = (Collection<?>) a;
                    } else if (a instanceof Integer) {
                        source = (Integer) a;
                    } else if (hasMethod(a.getClass(), "onSuccess", 1)) {
                        callback = a;
                    } else if (hasMethod(a.getClass(), "filter", 2)) {
                        filter = a;
                    }
                }
                if (coll == null || coll.isEmpty() || callback == null) return;

                Context ctx = DeviceListHook.context();
                if (ctx == null) return;

                // 先整体验一遍：必须是「全部 PropertyParam + 全部启用中的模拟设备」，
                // 有一条不满足就整批放行，免得混着真设备的批次被我们搅坏。
                List<Object[]> plan = new ArrayList<>(coll.size());
                for (Object p : coll) {
                    if (p == null) return;
                    Class<?> c = p.getClass();
                    if (!hasMethod(c, "getPiid", 0) || !hasMethod(c, "setValue", 1)) return;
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

                int filled = 0;
                int blocked = 0;
                int missing = 0;
                long now = System.currentTimeMillis();
                for (Object[] row : plan) {
                    Object p = row[0];
                    // 1) 原有过滤器说「这条屏蔽」—— 保持原语义，置 -1001 不回填
                    if (filter != null) {
                        try {
                            Object r = XposedHelpers.callMethod(filter, "filter",
                                    source == null ? 1 : source.intValue(), p);
                            if (Boolean.TRUE.equals(r)) {
                                call(p, "setResultCode", -1001);
                                blocked++;
                                continue;
                            }
                        } catch (Throwable ignored) {
                            // 过滤器签名对不上就当没有，不影响回填
                        }
                    }
                    int siid = intOf(call(p, "getSiid"));
                    int piid = intOf(call(p, "getPiid"));
                    Object value = DeviceStateStore.read(ctx, (SimDevice) row[1],
                            (MiotSpec) row[2], siid, piid);
                    if (value == null) {
                        // 状态机里没这个属性：保持未取到，页面按默认值处理，不编造
                        missing++;
                        continue;
                    }
                    call(p, "setValue", value);
                    call(p, "setResultCode", 0);
                    try {
                        call(p, "setTimestamp", now);
                    } catch (Throwable ignored) {
                        // 老版本没这个 setter 也无所谓
                    }
                    filled++;
                }

                // 原方法不再发请求；回调交回调用方（p28 的聚合器会自己切主线程）
                param.setResult(null);
                final Object cb = callback;
                final Collection<?> out = coll;
                MAIN.post(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            XposedHelpers.callMethod(cb, "onSuccess", out);
                        } catch (Throwable t) {
                            Log.w("spec 读回调失败: " + HookUtil.shortMsg(t));
                        }
                    }
                });
                Log.d("详情页读属性(spec卡): did=" + plan.get(0)[3] + " 回填 " + filled
                        + "/" + plan.size() + " 项，屏蔽 " + blocked + "，缺值 " + missing);
                if (filled > 0) {
                    com.mijia.devicesim.core.CallLog.record(ctx,
                            com.mijia.devicesim.core.CallLog.OP_GET,
                            str(plan.get(0)[3]), ((SimDevice) plan.get(0)[1]).model,
                            "spec-prop-get", filled, plan.size(), 0, "DeviceCardApi.OooOO0o");
                }
            } catch (Throwable t) {
                Log.v("spec 读放行: " + HookUtil.shortMsg(t));
            }
        }
    };

    /* ---------- 路线二：订阅汇总入口 SpecStateUpdater#updateState ---------- */

    /** 缓存 {@code SpecParam} 类，省掉每次反射查找。*/
    private static volatile Class<?> sSpecParamClass;

    private static final XC_MethodHook UPDATE = new XC_MethodHook() {
        @Override
        protected void beforeHookedMethod(MethodHookParam param) {
            try {
                if (param.args == null) return;
                Map<?, ?> map = null;
                Object callback = null;
                for (Object a : param.args) {
                    if (a instanceof Map) {
                        map = (Map<?, ?>) a;
                    } else if (a != null && hasMethod(a.getClass(), "onSuccess", 1)) {
                        callback = a;
                    }
                }
                if (map == null || map.isEmpty() || callback == null) return;

                Context ctx = DeviceListHook.context();
                if (ctx == null) return;

                // 整批校验：每个 did 都得是启用中的模拟设备、spec 拿得到；有一条不是就整批放行
                for (Object k : map.keySet()) {
                    String did = k == null ? null : String.valueOf(k);
                    if (did == null || did.isEmpty() || !Consts.isSimulatedDid(did)) return;
                    SimDevice dev;
                    try {
                        dev = ConfigRepository.current().findEnabledByDid(did);
                    } catch (Throwable t) {
                        return;
                    }
                    if (dev == null || DeviceListHook.specOf(dev) == null) return;
                }

                Class<?> paramCls = specParamClass(param.method.getDeclaringClass().getClassLoader());
                if (paramCls == null) return;

                // updateState 的 value 集合里除 "prop.siid.piid" 之外，米家还会**追加**一条
                // 「遥控属性」的 key（同样形如 prop.siid.piid），取自
                // nff.OooO0o(device.specUrn) —— 那个工具名字骗人，它返回的不是 urn，
                // 而是在 recommended-standard 服务里找 remote-controllable 属性拼出来的属性 key
                // （异常分支日志：getRemoteControlPropKey specInstance is null）。
                // v589 当时把它当成「specUrn 噪音」剔掉，方向正好相反；v599 改成复刻米家的做法：
                // 保留全部属性 key，再把这条遥控属性补进去（HashSet 天然去重）。
                HashMap<String, Collection<String>> cleaned = new HashMap<>();
                int propKeys = 0;
                for (Map.Entry<?, ?> e : map.entrySet()) {
                    ArrayList<String> keep = new ArrayList<>();
                    Object boxed = e.getValue();
                    if (!(boxed instanceof Collection)) return;
                    for (Object ko : (Collection<?>) boxed) {
                        if (ko == null) continue;
                        String key = String.valueOf(ko);
                        if (!SpecKey.isProp(key)) continue;   // specUrn / action.* / event.* 都不是属性
                        keep.add(key);
                    }
                    propKeys += keep.size();
                    cleaned.put(String.valueOf(e.getKey()), keep);
                }
                if (propKeys == 0) return;   // 一条属性都没有，交给原逻辑

                ArrayList<Object> payload = new ArrayList<>();
                // v599：订阅登记表要跟米家的形态一致 —— 每个 did 的 value 是 HashSet，
                // 并且已经补上「遥控属性」那一条（见上面 remoteControlPropKey 的说明）。
                HashMap<String, Collection<String>> subMap = new HashMap<>();
                long now = System.currentTimeMillis();
                int filled = 0;
                int missing = 0;
                String firstDid = null;
                for (Map.Entry<String, Collection<String>> e : cleaned.entrySet()) {
                    String did = e.getKey();
                    SimDevice dev = ConfigRepository.current().findEnabledByDid(did);
                    MiotSpec spec = dev == null ? null : DeviceListHook.specOf(dev);
                    if (dev == null || spec == null) return;
                    if (firstDid == null) firstDid = did;
                    HashSet<String> subs = new HashSet<>(e.getValue());
                    String remoteKey = spec.remoteControlPropKey();
                    if (!remoteKey.isEmpty()) subs.add(remoteKey);
                    subMap.put(did, subs);
                    for (String key : e.getValue()) {
                        int siid = SpecKey.siid(key);
                        int piid = SpecKey.piid(key);
                        Object p;
                        try {
                            p = XposedHelpers.callStaticMethod(paramCls, "createParam", did, key);
                        } catch (Throwable t) {
                            return;
                        }
                        if (p == null) return;
                        Object value = DeviceStateStore.read(ctx, dev, spec, siid, piid);
                        if (value == null) {
                            // 状态机里没这个属性：不给值，页面按未取到处理，绝不编造
                            missing++;
                            continue;
                        }
                        call(p, "setValue", value);
                        call(p, "setResultCode", 0);
                        try {
                            call(p, "setTimestamp", now);
                        } catch (Throwable ignored) {
                            // 老版本没有这个 setter 也无所谓
                        }
                        payload.add(p);
                        filled++;
                    }
                }

                // 跳过原方法会把它的两个副作用一起带走：
                //   1) mPropSubscriber.OooO0O0(map) —— 登记 did→props，onStateChanged/onTimeChanged
                //      就是靠这张表过滤的，表空了后续任何状态通知都透传不到卡片；
                //   2) u0g.Oooo0oO().Oooo(this) —— 注册到全局状态中心（混淆类名，放弃精确补，
                //      假设备本来也没有 MQTT 推送，卡片刷新走重读）。
                restoreSubscribe(param.thisObject, subMap);

                // 原方法不再发请求（假 did 打云端必然失败）；回调交回调用方
                param.setResult(null);
                final Object cb = callback;
                final ArrayList<Object> out = payload;
                MAIN.post(new Runnable() {
                    @Override
                    public void run() {
                        try {
                            XposedHelpers.callMethod(cb, "onSuccess", out);
                        } catch (Throwable t) {
                            Log.w("spec 订阅读回调失败: " + HookUtil.shortMsg(t));
                        }
                    }
                });
                Log.d("详情页读属性(订阅汇总): did=" + firstDid + " 回填 " + filled
                        + "/" + (filled + missing) + " 项");
                if (filled > 0 && firstDid != null) {
                    SimDevice d0 = ConfigRepository.current().findEnabledByDid(firstDid);
                    com.mijia.devicesim.core.CallLog.record(ctx,
                            com.mijia.devicesim.core.CallLog.OP_GET, firstDid,
                            d0 == null ? null : d0.model,
                            "spec-subscribe-get", filled, filled + missing, 0,
                            "SpecStateUpdater#updateState");
                }
            } catch (Throwable t) {
                Log.v("spec 订阅读放行: " + HookUtil.shortMsg(t));
            }
        }
    };

    /**
     * 补回 {@code SpecStateUpdater.updateState} 被跳过的那一步：{@code mPropSubscriber.OooO0O0(map)}。
     *
     * <p>字段名 {@code mPropSubscriber} 在 11.11.601 里仍是原文（类 {@code SpecStateUpdater} 未混淆），
     * 但它指向的 {@code _m_j.ir4} 是混淆类、方法名跨版本会变，所以按「一个 Map 参数」在运行时限定的
     * 目标对象上找，不做类名字面量依赖。失败只影响状态通知透传，不影响本次读值。
     *
     * <p>入口选择：可能同时存在不止一个「单 Map 参数、返回 void」的方法（父类里再声明一个、
     * 或同一类里参数分别写成 {@code Map} 与 {@code HashMap}）。乱挑一个的后果是把 did→props
     * 登记表写进无关的容器，状态彻底不透传且很难查。所以先按「参数类型精确是 {@code Map}」
     * 收窄，收窄后仍不唯一就按声明顺序取第一个并把候选数量记进日志，方便对照真机日志改。
     */
    private static void restoreSubscribe(Object self, Map<String, Collection<String>> map) {
        if (self == null || map.isEmpty()) return;
        try {
            Object sub = XposedHelpers.getObjectField(self, "mPropSubscriber");
            if (sub == null) return;
            java.util.List<java.lang.reflect.Method> all = new java.util.ArrayList<>();
            for (Class<?> c = sub.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
                java.util.Collections.addAll(all, c.getDeclaredMethods());
            }
            com.mijia.devicesim.core.SubscribeEntryPicker.Entry entry =
                    com.mijia.devicesim.core.SubscribeEntryPicker.pick(all);
            if (entry.method == null) {
                Log.v(entry.staticCandidates > 0
                        ? "spec 订阅登记只找到静态入口(" + entry.staticCandidates + " 个)，已跳过，状态通知可能不透传"
                        : "spec 订阅登记没找到入口，状态通知可能不透传");
                return;
            }
            if (entry.candidates > 1) {
                Log.w("spec 订阅登记入口不唯一(" + entry.candidates + " 个)，取 "
                        + entry.method.getName() + "（参数=" + entry.method.getParameterTypes()[0].getSimpleName()
                        + (entry.method.getParameterTypes()[0] == Map.class ? "，精确 Map" : "，无精确 Map 候选") + "）");
            }
            entry.method.setAccessible(true);
            entry.method.invoke(sub, map);
        } catch (Throwable t) {
            Log.v("spec 订阅登记失败: " + HookUtil.shortMsg(t));
        }
    }

    /** 找 {@code com.xiaomi.smarthome.device.api.spec.operation.SpecParam}（可能被合并改名，找不到就返回 null）。*/
    private static Class<?> specParamClass(ClassLoader loader) {
        Class<?> c = sSpecParamClass;
        if (c != null) return c;
        String[] names = {
                "com.xiaomi.smarthome.device.api.spec.operation.SpecParam",
                "com.miot.spec.operation.SpecParam",
        };
        for (String n : names) {
            try {
                c = XposedHelpers.findClass(n, loader);
                if (c != null) {
                    sSpecParamClass = c;
                    return c;
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    /* ---------- 小工具 ---------- */

    private static boolean hasMethod(Class<?> c, String name, int argc) {
        return Reflect.hasMethod(c, name, argc);
    }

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

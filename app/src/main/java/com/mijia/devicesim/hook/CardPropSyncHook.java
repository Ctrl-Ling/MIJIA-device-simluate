/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-03 17:00:18 +08:00
 */
package com.mijia.devicesim.hook;

import android.content.Context;

import com.mijia.devicesim.bridge.HaBridge;
import com.mijia.devicesim.core.CallLog;
import com.mijia.devicesim.core.ConfigRepository;
import com.mijia.devicesim.core.Consts;
import com.mijia.devicesim.core.DeviceStateStore;
import com.mijia.devicesim.core.Devices;
import com.mijia.devicesim.core.HookReport;
import com.mijia.devicesim.core.Log;
import com.mijia.devicesim.core.MiotSpec;
import com.mijia.devicesim.core.SimDevice;

import org.json.JSONObject;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.LinkedHashMap;
import java.util.Map;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.callbacks.XC_LoadPackage;
import com.mijia.devicesim.logic.Values;

/**
 * 首页卡片快捷按钮 ↔ 详情页面板：双向同步。
 *
 * <p>为什么首页卡片和详情页对不上：详情页读的是模块自己的状态机
 * {@link DeviceStateStore}（走 Host Api / spec 那几条 Hook）；而首页卡片的快捷按钮
 * （开灯/关灯那个圆按钮）根本不碰状态机，它写的是米家自己的共享属性服务
 * {@code com.xiaomi.smarthome.state.StateHolderImpl}（键是 {@code prop.<siid>.<piid>}，
 * 落盘在 {@code files/_StateHolder}），点完再发一条云端 RPC。
 *
 * <p>假设备在云端不存在，那条 RPC 必然失败；失败回调 {@code _m_j.yh3} 会把卡片状态
 * 回滚成旧值 —— 这就是「快捷按钮打开了灯，再点关不掉」的直接原因。详情页又只认状态机，
 * 于是两边各说各话。
 *
 * <p>这层做三件事，全部只对启用中的模拟 did 生效：
 * <ol>
 *   <li>卡片写（{@code notifyPropChangedListener}）→ 同步落进 {@link DeviceStateStore}，
 *       详情页 / HA / 历史立刻看到同一个值；</li>
 *   <li>卡片读（{@code getProp / getPropsMap}）→ 用状态机的值覆盖共享状态，详情页改过的
 *       亮度/开关回到首页时卡片不 stale；</li>
 *   <li>卡片 RPC（{@code ProfileRpcApi.rpcAsync}）→ 假设备直接本地回成功，不再等云端失败
 *       再回滚。</li>
 * </ol>
 *
 * <p>反向（详情页 → 卡片）由 {@link DeviceStateStore.WriteListener} 推：任何写通道落完状态机，
 * 都顺手把同一个值通知给共享状态服务，卡片图标即时刷新。真设备一律放行。
 */
public final class CardPropSyncHook {

    private static final String GROUP = "cardprop";
    private static final String CL_STATE_HOLDER = "com.xiaomi.smarthome.state.StateHolderImpl";
    private static final String CL_VALUE_ENTRY = "com.xiaomi.smarthome.state.ValueEntry";
    private static final String CL_RPC = "com.xiaomi.smarthome.newui.card.DeviceCardApi$ProfileRpcApi";

    private static final String PROP_PREFIX = "prop.";

    /** 共享状态服务实例（本进程里第一次读写时抓到）与它的写入方法。*/
    private static volatile Object sHolder;
    private static volatile Method sNotifyMethod;

    /** {@code ValueEntry.OooO00o(byte, Object, long)}：构造一条属性记录。*/
    private static volatile Method sValueFactory;
    private static volatile Method sEntryValue;
    private static volatile Method sEntryTime;

    /** publish 期间置位：避免「写状态机 → 推共享状态 → 又写状态机」的回环。*/
    private static final ThreadLocal<Boolean> PUBLISHING = new ThreadLocal<>();

    /** notifyPropChangedListener 内部会回调 getPropsMap，这份标志让读 Hook 不要动那个 map。*/
    private static final ThreadLocal<Boolean> IN_NOTIFY = new ThreadLocal<>();
    /** notify 嵌套深度：publish 会重入 notify，用计数保证内层退出不会清掉外层标志。*/
    private static final ThreadLocal<Integer> NOTIFY_DEPTH = new ThreadLocal<>();

    /**
     * v419/4.4：RPC 意图优先标记。卡片点击一定先发 set_propert RPC，在 RPC_LOCAL_OK 里
     * 打一个短标记；NOTIFY 见到标记就放行，避免「1~3 秒内连点两次（开→关）」把第二次
     * 真实用户操作误判成对账而拦掉。只按 did 记时间，不按 key——两次连点通常是同一台。
     */
    private static volatile long sLastRpcIntentMs;
    private static volatile String sLastRpcIntentDid;
    private static final long RPC_INTENT_MS = 2000L;

    /** v419/4.5：打点去重——同 did|key|type|栈 3 秒一条，别把 CallLog 200 条冲掉。*/
    private static final Map<String, Long> sNotifyLogAt = new java.util.concurrent.ConcurrentHashMap<>();
    private static final long NOTIFY_LOG_GAP_MS = 3000L;

    private CardPropSyncHook() {
    }

    public static void install(XC_LoadPackage.LoadPackageParam lpparam) {
        ClassLoader loader = lpparam.classLoader;
        Class<?> holder = HookUtil.findClassQuiet(CL_STATE_HOLDER, loader);
        if (holder == null) {
            HookReport.skip(GROUP, CL_STATE_HOLDER, "类不存在（本进程没有共享属性服务）");
            return;
        }
        resolveValueEntry(loader);
        if (sValueFactory == null) {
            Log.v("CardPropSync: 没找到 ValueEntry 工厂，读方向只能原样放行（写方向仍生效）");
        }

        int n = 0;
        n += HookSniper.hookOnClass(holder, GROUP, new String[]{"notifyPropChangedListener"},
                HookSniper.Shape.of(null, "String", "String", "Object", "long", "byte"),
                "notifyPropChangedListener", NOTIFY);
        n += HookSniper.hookOnClass(holder, GROUP, new String[]{"getPropsMap"},
                HookSniper.Shape.of(null, "String"),
                "getPropsMap", GET_MAP);
        n += HookSniper.hookOnClass(holder, GROUP, new String[]{"getProp"},
                HookSniper.Shape.of(null, "String", "String"),
                "getProp", GET_ONE);

        Class<?> rpc = HookUtil.findClassQuiet(CL_RPC, loader);
        if (rpc != null) {
            n += HookSniper.hookOnClass(rpc, GROUP, new String[]{"rpcAsync"},
                    HookSniper.Shape.of(null, "String", "String", "String", "Param", "Object", null),
                    "rpcAsync", RPC_LOCAL_OK);
            // 4 参重载：老卡片路径，同样可能是「失败回滚」的来源，先探针观察
            n += HookSniper.hookOnClass(rpc, GROUP, new String[]{"rpcAsync"},
                    HookSniper.Shape.of(null, "String", "String", "String", null),
                    "rpcAsync4", RPC_LOCAL_OK4);
        } else {
            HookReport.skip(GROUP, CL_RPC, "卡片 RPC 类不存在（版本差异？）");
        }

        // 详情页 / HA / 语音等所有写通道，落完状态机后推给共享状态服务 → 卡片即时刷新
        DeviceStateStore.setWriteListener(WRITE_SINK);

        HookReport.ok(GROUP, CL_STATE_HOLDER, "卡片属性双向同步 " + n + " 个挂点");
        Log.d("CardPropSync 已接入: " + n + " 个挂点");
    }

    /* ---------- 卡片写 → 状态机 ---------- */

    private static final XC_MethodHook NOTIFY = new XC_MethodHook() {
        @Override
        protected void beforeHookedMethod(MethodHookParam param) {
            // notify 会在内部再调一次 getPropsMap，而且自己那个 publish 也会重入 notify；
            // 用计数而不是布尔位，嵌套层退出时不会把外层标志顺手清掉。
            Integer depth = NOTIFY_DEPTH.get();
            NOTIFY_DEPTH.set(depth == null ? 1 : depth + 1);
            IN_NOTIFY.set(Boolean.TRUE);
            try {
                captureHolder(param);
                if (PUBLISHING.get() != null) return;   // 自己推过来的，状态机已经写过
                if (param.args.length < 3) return;
                String did = str(param.args[0]);
                if (!isOurDevice(did)) return;
                Object value = param.args[2];
                if (value == null) return;              // 只刷新时间，不涉及值
                int[] sp = parsePropKey(str(param.args[1]));
                if (sp == null) return;
                Context ctx = DeviceListHook.context();
                SimDevice dev = ConfigRepository.current().findEnabledByDid(did);
                MiotSpec spec = dev == null ? null : DeviceListHook.specOf(dev);
                if (dev == null) return;

                // type=3 是「云端 RPC 失败 → 回滚成旧值」。假设备云端根本不存在，
                // 这条回滚必然出现，会把用户刚按下的开关弹回去（SpecCardType 路径走
                // SmartHomePropManager.OoooOOo ← _m_j.p28$OooO0OO.OooO0O0）。
                // 直接吞掉：共享状态服务不落旧值，卡片保持在用户按下的状态。
                byte type = argsByte(param.args.length > 4 ? param.args[4] : null);
                if (type == 3) {
                    Log.d("卡片回滚已拦截: " + did + " " + sp[0] + ":" + sp[1]
                            + " " + brief(value));
                    param.setResult(null);
                    return;
                }

                Object current = DeviceStateStore.read(ctx, dev, spec, sp[0], sp[1]);
                if (sameValue(current, value)) return;   // 成功回执/重复写，不重复发 HA

                // v419/4.5：把最有价值的证据从 Log.d 复制进可导出的 CallLog。
                // 三轮排查都看不到「7.4 秒那次 false 是谁写的、type 几、什么栈」，根源就在这里。
                String propKey = sp[0] + ":" + sp[1];
                recordNotify(ctx, did, dev.model, propKey, value, type, "card-notify");

                // v419/4.4：用户刚点过、HA 还没用 last_changed 确认，米家自己把旧值
                // 推回来（列表刷新/对账，无用户手势）→ 不是用户意图，别让它进状态机、
                // 别下发 HA、别形成「错误值→turn_off→回读确认」的自激环。
                // 例外：刚发过 set_propert RPC（2s 内）说明是真实连点，放行。
                Object pending = HaBridge.pendingLocalValue(did, propKey);
                boolean rpcIntent = System.currentTimeMillis() - sLastRpcIntentMs < RPC_INTENT_MS
                        && did.equals(sLastRpcIntentDid);
                if (pending != null && !rpcIntent && !sameValue(pending, value)) {
                    CallLog.record(ctx, CallLog.OP_EVENT, did, dev.model, propKey,
                            brief(value), brief(pending), 0L,
                            "reconcile-blocked type=" + type + " stack=" + stack());
                    param.setResult(null);                        // 不落进共享状态
                    publish(did, sp[0], sp[1], pending, true);     // 反向推回状态机的值，卡片不回弹
                    return;
                }

                Object applied = DeviceStateStore.write(ctx, dev, spec, sp[0], sp[1], value);
                if (applied != null) param.args[2] = applied;   // 共享状态存校正后的值
                Log.d("卡片写属性: " + did + " " + sp[0] + ":" + sp[1]
                        + " " + brief(value) + " → " + brief(applied)
                        + " type=" + type + " | 调用栈: " + stack());
            } catch (Throwable t) {
                Log.v("卡片写同步放行: " + HookUtil.shortMsg(t));
            }
        }

        @Override
        protected void afterHookedMethod(MethodHookParam param) {
            Integer d = NOTIFY_DEPTH.get();
            int left = d == null ? 0 : d - 1;
            if (left <= 0) {
                NOTIFY_DEPTH.remove();
                IN_NOTIFY.remove();
            } else {
                NOTIFY_DEPTH.set(left);
            }
        }
    };

    /* ---------- 卡片读 ← 状态机 ---------- */

    private static final XC_MethodHook GET_ONE = new XC_MethodHook() {
        @Override
        protected void afterHookedMethod(MethodHookParam param) {
            try {
                captureHolder(param);
                if (sValueFactory == null || param.args.length < 2) return;
                String did = str(param.args[0]);
                if (!isOurDevice(did)) return;
                int[] sp = parsePropKey(str(param.args[1]));
                if (sp == null) return;
                Object stored = storedValue(did, sp[0], sp[1]);
                if (stored == null) return;

                Object[] info = entryInfo(param.getResult());   // 值 + 时间一次取
                if (info != null && sameValue(info[0], stored)) return;

                long time = info == null ? 0L : ((Long) info[1]);
                if (time <= 0) time = System.currentTimeMillis();
                Object entry = makeEntry(stored, time);
                if (entry != null) param.setResult(entry);
            } catch (Throwable t) {
                Log.v("卡片读覆盖放行: " + HookUtil.shortMsg(t));
            }
        }
    };

    private static final XC_MethodHook GET_MAP = new XC_MethodHook() {
        @Override
        protected void afterHookedMethod(MethodHookParam param) {
            try {
                captureHolder(param);
                if (sValueFactory == null || param.args.length < 1) return;
                // notifyPropChangedListener 内部会调它，然后往返回的 map 里写新值：
                // 这里换成副本会把它的写丢掉，所以内部调用一律不动。
                if (IN_NOTIFY.get() != null) return;
                String did = str(param.args[0]);
                if (!isOurDevice(did)) return;
                Context ctx = DeviceListHook.context();
                SimDevice dev = ConfigRepository.current().findEnabledByDid(did);
                MiotSpec spec = dev == null ? null : DeviceListHook.specOf(dev);
                if (dev == null) return;

                Object raw = param.getResult();
                // v581：状态机没变、还是同一张属性表，就不会有需要补的值 —— 整段跳过。
                // 首页每绑一次卡片都会进这里，一台 30 属性就是 30 次读 + 30 次比对；
                // 没有这一步，前面所有微优化都是在给「本来就不用做的工作」提速。
                if (raw instanceof Map && !needSweep(did, raw)) {
                    return;
                }
                // 就地改原 map：notifyPropChangedListener 拿到返回值后会往这个 map 里写记录，
                // 换成副本它的写就丢了（mPropsMap 里还是旧值）。原 map 是 synchronizedMap，可写。
                Map<Object, Object> out;
                if (raw instanceof Map) {
                    @SuppressWarnings("unchecked")
                    Map<Object, Object> cast = (Map<Object, Object>) raw;
                    out = cast;
                } else {
                    out = new LinkedHashMap<>();
                }
                long now = System.currentTimeMillis();
                if (spec != null) {
                    for (MiotSpec.Prop p : spec.allProps()) {
                        // v577：键与旧值时间都只取一次 —— 这段是首页卡片每次刷新的全量属性遍历，
                        // 旧实现每条属性都新拼一个 "prop.siid.piid"，还把 entryTime 反射调了两遍。
                        String key = p.stateKey();
                        Object stored = DeviceStateStore.read(ctx, dev, spec, p.siid, p.iid);
                        if (stored == null) continue;
                        Object[] oldInfo = entryInfo(out.get(key));   // 值 + 时间一次取，省一遍反射
                        if (oldInfo != null && sameValue(oldInfo[0], stored)) continue;
                        long oldTime = oldInfo == null ? 0L : ((Long) oldInfo[1]);
                        Object entry = makeEntry(stored, oldTime > 0 ? oldTime : now);
                        if (entry != null) out.put(key, entry);
                    }
                }
                if (out != raw) param.setResult(out);
            } catch (Throwable t) {
                Log.v("卡片批量读覆盖放行: " + HookUtil.shortMsg(t));
            }
        }
    };

    /* ---------- 卡片 RPC：假设备本地回成功 ---------- */

    private static final XC_MethodHook RPC_LOCAL_OK = new XC_MethodHook() {
        @Override
        protected void beforeHookedMethod(MethodHookParam param) {
            try {
                if (param.args.length < 6) return;
                String did = str(param.args[0]);
                if (!isOurDevice(did)) return;
                String method = str(param.args[2]);
                if (method != null && method.contains("propert")) {
                    Log.d("卡片 RPC 探针(6参): " + did + " method=" + method
                            + " args=" + param.args.length);
                }
                // 只放行「写属性」这一条：读属性 / 场景 / 其它 RPC 的回调各不相同，
                // 乱回空 JSON 可能让别的流程解析出错；写属性这条的失败回调才是「开关回滚」元凶。
                if (method == null || !method.startsWith("set_propert")) return;
                markRpcIntent(did);   // v419/4.4：紧随其后的 NOTIFY 是真实用户操作，别当对账拦
                CallLog.record(DeviceListHook.context(), CallLog.OP_EVENT, did, "", method,
                        "", "", 0L, "card-rpc intent");   // v419/4.5：确认「点击是否伴随 RPC」
                Object callback = param.args[5];
                // 云端没有这台设备，请求必然失败 → 失败回调会把卡片回滚成旧值
                // （实测 _m_j.yh3.onFailure 里 notify(旧值, type=3)），所以不再发，直接成功。
                param.setResult(null);
                if (callback != null) {
                    try {
                        Method m = callback.getClass().getMethod("sendSuccessMessage", Object.class);
                        m.invoke(callback, new JSONObject());
                    } catch (Throwable t) {
                        Log.v("卡片 RPC 回调失败: " + HookUtil.shortMsg(t));
                    }
                }
                Log.d("卡片操作本地应答: " + did + " " + method);
            } catch (Throwable t) {
                Log.v("卡片 RPC 本地应答放行: " + HookUtil.shortMsg(t));
            }
        }
    };

    /** 4 参重载（String did, String token, String method, i50 callback）。*/
    private static final XC_MethodHook RPC_LOCAL_OK4 = new XC_MethodHook() {
        @Override
        protected void beforeHookedMethod(MethodHookParam param) {
            try {
                if (param.args.length < 4) return;
                String did = str(param.args[0]);
                if (!isOurDevice(did)) return;
                String method = str(param.args[2]);
                if (method != null && method.contains("propert")) {
                    Log.d("卡片 RPC 探针(4参): " + did + " method=" + method
                            + " args=" + param.args.length);
                }
                if (method == null || !method.startsWith("set_propert")) return;
                markRpcIntent(did);   // v419/4.4：同上，4 参重载
                CallLog.record(DeviceListHook.context(), CallLog.OP_EVENT, did, "", method,
                        "", "", 0L, "card-rpc intent(4)");
                Object callback = param.args[3];
                param.setResult(null);
                if (callback != null) {
                    try {
                        Method m = callback.getClass().getMethod("sendSuccessMessage", Object.class);
                        m.invoke(callback, new JSONObject());
                    } catch (Throwable t) {
                        Log.v("卡片 RPC(4参) 回调失败: " + HookUtil.shortMsg(t));
                    }
                }
                Log.d("卡片操作本地应答(4参): " + did + " " + method);
            } catch (Throwable t) {
                Log.v("卡片 RPC(4参) 放行: " + HookUtil.shortMsg(t));
            }
        }
    };

    /* ---------- 详情页 → 卡片：写完成后的推送 ---------- */

    private static final DeviceStateStore.WriteListener WRITE_SINK = new DeviceStateStore.WriteListener() {
        @Override
        public void onWritten(String did, int siid, int piid, Object applied) {
            publish(did, siid, piid, applied, false);
        }
    };

    /**
     * 把状态机的值推给共享属性服务；没有共享服务（其它进程/未初始化）时静默跳过。
     * @param fromNotify v419/4.4：对账拦截时需要把值反向推回卡片，此时仍在这场 notify 里，
     *                   允许绕过 IN_NOTIFY 检查；PUBLISHING 仍会挡住重入写状态机。
     */
    private static void publish(String did, int siid, int piid, Object value, boolean fromNotify) {
        Object holder = sHolder;
        Method notify = sNotifyMethod;
        if (holder == null || notify == null || value == null) return;
        if (PUBLISHING.get() != null) return;
        if (!fromNotify && IN_NOTIFY.get() != null) return;   // 已经在这场 notify 里，宿主自己会写共享状态
        PUBLISHING.set(Boolean.TRUE);
        try {
            notify.invoke(holder, did, PROP_PREFIX + siid + "." + piid, value,
                    System.currentTimeMillis(), (byte) 1);
        } catch (Throwable t) {
            Log.v("卡片状态推送失败: " + HookUtil.shortMsg(t));
        } finally {
            PUBLISHING.remove();
        }
    }

    /* ---------- 共享状态服务实例 / 方法 ---------- */

    /** 三个 Hook 都过一遍这里：谁先跑到就用谁的 thisObject 和 method。*/
    private static void captureHolder(XC_MethodHook.MethodHookParam param) {
        if (sHolder == null && param.thisObject != null
                && CL_STATE_HOLDER.equals(param.thisObject.getClass().getName())) {
            sHolder = param.thisObject;
            Log.d("CardPropSync: 抓到共享属性服务 " + sHolder);
        }
        if (sNotifyMethod == null && param.method instanceof Method
                && "notifyPropChangedListener".equals(((Method) param.method).getName())) {
            sNotifyMethod = (Method) param.method;
        }
    }

    /* ---------- ValueEntry 反射 ---------- */

    private static void resolveValueEntry(ClassLoader loader) {
        Class<?> ve = HookUtil.findClassQuiet(CL_VALUE_ENTRY, loader);
        if (ve == null) return;
        try {
            for (Method m : ve.getDeclaredMethods()) {
                if (!Modifier.isStatic(m.getModifiers())) continue;
                Class<?>[] p = m.getParameterTypes();
                if (p.length == 3 && p[0] == byte.class && p[1] == Object.class
                        && p[2] == long.class && ve.isAssignableFrom(m.getReturnType())) {
                    m.setAccessible(true);
                    sValueFactory = m;
                    break;
                }
            }
        } catch (Throwable t) {
            Log.v("ValueEntry 工厂解析失败: " + HookUtil.shortMsg(t));
        }
        try {
            sEntryValue = ve.getMethod("OooO0Oo");
            sEntryTime = ve.getMethod("OooO0O0");
        } catch (Throwable first) {
            // 名字换了就按形状找：无参返回 Object = 值，无参返回 long = 时间
            try {
                for (Method m : ve.getDeclaredMethods()) {
                    if (Modifier.isStatic(m.getModifiers()) || m.getParameterCount() != 0) continue;
                    if (m.getReturnType() == Object.class && sEntryValue == null) {
                        m.setAccessible(true);
                        sEntryValue = m;
                    } else if (m.getReturnType() == long.class && sEntryTime == null) {
                        m.setAccessible(true);
                        sEntryTime = m;
                    }
                }
            } catch (Throwable t) {
                Log.v("ValueEntry 取值方法解析失败: " + HookUtil.shortMsg(t));
            }
        }
    }

    /**
     * v581：这台设备这张属性表要不要扫一遍。
     *
     * <p>判据：状态机版本号（{@code DeviceStateStore.version()}）和上次扫过时一样，且还是
     * 同一张 map 实例 —— 那表里已有我们上次写进去的值，不用再比。版本一变（本地写 / HA 回写 /
     * 重置）或者米家换了新 map，就重新扫，所以不会漏掉「米家把旧值写回来」的回滚场景。
     */
    private static final java.util.Map<String, Object[]> sSwept = new java.util.HashMap<String, Object[]>();

    private static boolean needSweep(String did, Object map) {
        long ver = DeviceStateStore.version();
        synchronized (sSwept) {
            Object[] hit = sSwept.get(did);
            Object seen = hit == null ? null : ((java.lang.ref.WeakReference<?>) hit[0]).get();
            if (hit != null && seen == map && ((Long) hit[1]) == ver) return false;
            if (sSwept.size() > 512) sSwept.clear();   // 设备删多了不留垃圾
            sSwept.put(did, new Object[]{new java.lang.ref.WeakReference<Object>(map), ver});
            return true;
        }
    }

    private static Object makeEntry(Object value, long time) {
        Method f = sValueFactory;
        if (f == null) return null;
        try {
            return f.invoke(null, (byte) 1, value, time);
        } catch (Throwable t) {
            Log.v("ValueEntry 构造失败: " + HookUtil.shortMsg(t));
            return null;
        }
    }

    /**
     * v579：ValueEntry 的「值 + 时间戳」按对象身份缓存。
     *
     * <p>首页每次刷新都会走 {@code getPropsMap}（GET_MAP）对整台设备的属性做一遍比对，
     * 每条属性都要读一次旧 entry 的 value 和时间 —— 原实现是两次反射调用（{@code Method.invoke}），
     * 一台 30 属性的设备就是 60 次反射，多设备滑动时全压在 UI 线程。
     * ValueEntry 是不可变值对象（写入时换成新对象），所以按身份缓存结论不会读错；
     * 弱引用表保证米家换下来的 entry 能正常回收。
     */
    private static final java.util.Map<Object, Object[]> sEntryInfo =
            java.util.Collections.synchronizedMap(new java.util.WeakHashMap<Object, Object[]>());

    /** @return {@code [value, Long time]}；entry 为 null 时返回 null。*/
    private static Object[] entryInfo(Object entry) {
        if (entry == null) return null;
        Object[] cached = sEntryInfo.get(entry);
        if (cached != null) return cached;
        Object[] fresh = new Object[]{entryValueRaw(entry), entryTimeRaw(entry)};
        sEntryInfo.put(entry, fresh);
        return fresh;
    }

    private static Object entryValue(Object entry) {
        Object[] info = entryInfo(entry);
        return info == null ? null : info[0];
    }

    private static long entryTime(Object entry) {
        Object[] info = entryInfo(entry);
        return info == null ? 0L : ((Long) info[1]);
    }

    private static Object entryValueRaw(Object entry) {
        if (sEntryValue == null) return null;
        try {
            return sEntryValue.invoke(entry);
        } catch (Throwable t) {
            return null;
        }
    }

    private static long entryTimeRaw(Object entry) {
        if (sEntryTime == null) return 0L;
        try {
            Object v = sEntryTime.invoke(entry);
            return v instanceof Number ? ((Number) v).longValue() : 0L;
        } catch (Throwable t) {
            return 0L;
        }
    }

    /* ---------- 小工具 ---------- */

    private static Object storedValue(String did, int siid, int piid) {
        Context ctx = DeviceListHook.context();
        SimDevice dev = ConfigRepository.current().findEnabledByDid(did);
        if (dev == null) return null;
        MiotSpec spec = DeviceListHook.specOf(dev);
        return DeviceStateStore.read(ctx, dev, spec, siid, piid);
    }

    /**
     * {@code prop.<siid>.<piid>} → [siid, piid]；不是属性键返回 null。
     *
     * <p>v581：卡片每读一条属性都会进来一次，旧实现每次 substring + 两次 parseInt + 新数组。
     * 现在按「点号转冒号」后交给 {@link Consts#parseKey} 的缓存，返回的是共享数组（只读）。
     */
    private static int[] parsePropKey(String key) {
        if (key == null || !key.startsWith(PROP_PREFIX)) return null;
        String rest = key.substring(PROP_PREFIX.length());
        int dot = rest.indexOf('.');
        if (dot <= 0 || dot >= rest.length() - 1) return null;
        return Consts.parseKey(rest.substring(0, dot) + ':' + rest.substring(dot + 1));
    }

    private static boolean isOurDevice(String did) {
        return Devices.isEnabledOwnDid(did);
    }

    private static boolean sameValue(Object a, Object b) {
        if (a == null || b == null) return a == b;
        if (a instanceof Number && b instanceof Number) {
            return ((Number) a).doubleValue() == ((Number) b).doubleValue();
        }
        if (a instanceof Boolean && b instanceof Boolean) return a.equals(b);
        return String.valueOf(a).equals(String.valueOf(b));
    }

    private static String str(Object v) {
        return v == null ? null : String.valueOf(v);
    }

    /** 当前线程调用栈（跳过前几层 Hook 框架帧），用于定位回滚是谁触发的。*/
    private static String stack() {
        StackTraceElement[] st = Thread.currentThread().getStackTrace();
        StringBuilder sb = new StringBuilder();
        int skipped = 0;
        for (int i = 0; i < st.length && sb.length() < 600; i++) {
            String cn = st[i].getClassName();
            if (skipped < 3 && (cn.startsWith("java.lang.Thread")
                    || cn.startsWith("de.robv.android.xposed"))) {
                skipped++;
                continue;
            }
            if (sb.length() > 0) sb.append(" <- ");
            sb.append(st[i].getClassName()).append('.').append(st[i].getMethodName());
        }
        return sb.toString();
    }

    /**
     * v419/4.5：把 NOTIFY 的写入打进可导出的 CallLog（同 did|key|type|栈 3 秒一条）。
     * 诊断包只导出 CallLog，Log.d 里的调用栈永远进不了报告——这是三轮定位不到写入者的根源。
     */
    private static void recordNotify(Context ctx, String did, String model, String key,
                                     Object value, byte type, String note) {
        try {
            String st = stack();
            String dedup = did + "|" + key + "|" + type + "|" + st.hashCode();
            long now = System.currentTimeMillis();
            Long last = sNotifyLogAt.get(dedup);
            if (last != null && now - last < NOTIFY_LOG_GAP_MS) return;
            sNotifyLogAt.put(dedup, now);
            if (sNotifyLogAt.size() > 200) sNotifyLogAt.clear();
            CallLog.record(ctx, CallLog.OP_SET, did, model, key,
                    brief(value), String.valueOf(type), 0L, note + " type=" + type + " stack=" + st);
        } catch (Throwable ignored) {
        }
    }

    /** v419/4.4：记一次卡片 set_propert RPC，给随后的 NOTIFY 打「用户意图」标记。*/
    private static void markRpcIntent(String did) {
        sLastRpcIntentDid = did;
        sLastRpcIntentMs = System.currentTimeMillis();
    }

    private static byte argsByte(Object v) {
        if (v instanceof Number) return ((Number) v).byteValue();
        return 0;
    }

    private static String brief(Object v) {
        return Values.brief(v);
    }
}

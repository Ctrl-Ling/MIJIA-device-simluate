/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-01 12:59:00 +08:00
 */
package com.mijia.devicesim.core;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONObject;

import com.mijia.devicesim.logic.DirtyKeyMerger;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 假设备的实时属性状态机（plan Phase 2 的「内存+持久化属性状态」）。
 *
 * 取值优先级：运行时状态 -> 配置里的属性初值 -> spec 推导的默认值。
 * 写值一律先过 {@link MiotSpec#coerce} ，保证面板再怎么拖都不会出现非法值。
 */
public final class DeviceStateStore {

    private DeviceStateStore() {
    }

    /** did -> ("siid:piid" -> value) */
    private static final Map<String, Map<String, Object>> sState = new ConcurrentHashMap<>();
    /** v393：每台设备的强制默认值只记一条诊断流水，避免读属性刷屏。*/
    private static final java.util.Set<String> sForcedLogged = ConcurrentHashMap.newKeySet();

    private static final Object LOAD_LOCK = new Object();
    private static volatile boolean sLoaded;
    private static volatile boolean sDirty;

    /* v423：状态落盘与跨进程重载统一挪到一条后台线程（原实现取调用方 Looper，
     * 也就是米家主线程：每 400ms 一次跨进程读改写、每次通知一次整份 JSON 解析，
     * 打开界面就卡在这两件事上）。同一条线程保证「先落盘、再重载」的顺序不变。*/
    private static final ScheduledExecutorService sWorker =
            java.util.concurrent.Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "mijia-state-io");
                t.setDaemon(true);
                t.setPriority(Thread.NORM_PRIORITY - 1);
                return t;
            });
    private static volatile ScheduledFuture<?> sPersistFuture;
    private static volatile ScheduledFuture<?> sReloadFuture;
    /** 本进程写过 sState 的次数：重载期间有新写入就放弃这次替换，避免盖掉新值（v417 语义）。*/
    private static final AtomicLong sWriteSeq = new AtomicLong();
    private static final long RELOAD_DEBOUNCE_MS = 250L;
    private static volatile Handler sMainHandler;
    private static volatile boolean sObserving;
    /**
     * v419/3.1：本进程改过哪些键（did|key）。persistNow 只把这些键合并回 Provider，
     * 不再用本进程的全量 sState 整表覆盖——多进程各持一份副本时，整表覆盖会让
     * 「最后落盘者」把别的进程刚写的值整体回退。TOCTOU 窗口缩到同一次读改写。
     */
    private static final java.util.Set<String> sDirtyKeys = ConcurrentHashMap.newKeySet();
    /** v419：resetDevice / clearAll 是删除语义，必须整表覆盖，不能走脏键合并。*/
    private static volatile boolean sFullPersist;
    /** v413：落盘失败限流时间戳，30 秒内只留一条，避免 Provider 被拦时刷屏。*/
    private static long sLastWriteFailWarnMs;
    /* v417：移除 v409 的 sLastFlushedDigest 自写抑制。上游的 sSelfWrite 是恒 false 的死逻辑，
     * 每次 notify 都 reloadFromSource；正是这个「白白重载」让所有进程在每次状态变更后都
     * 收敛到 Provider 的同一份快照。digest 抑制让刚写过的进程跳过 reload、别的进程照常
     * reload，多进程副本在交错写入时停在不同代——列表卡片被刷回旧值、详情页保持新值。*/

    /**
     * 写完成监听：任何通道（详情页 / 卡片 / HA / 语音）落完状态机都回调一次。
     * 首页卡片那一层用它把同一个值推给米家自己的共享属性服务，保证卡片与详情页同源。
     */
    public interface WriteListener {
        void onWritten(String did, int siid, int piid, Object applied);
    }
    private static volatile WriteListener sWriteListener;
    public static void setWriteListener(WriteListener listener) {
        sWriteListener = listener;
    }

    public static void init(Context ctx) {
        ensureLoaded(ctx);
        observeStateChanges(ctx);
    }
    /* v413：移除 v412 的 retireStaleRootState()。它想在米家进程（普通 uid）里把
     * /data/local/tmp 下的残留 state.json 改名，但该目录属 shell/root，普通 uid 无权写，
     * renameTo 必失败 —— 补丁在任何输入下都不改变行为，还留一条「已停用」的误导日志。
     * 根治改在 ConfigChannel.readStateWithSource：直接从 state 读取路径删掉根兜底分支。*/

    /**
     * 界面在「实时调试」页手工改过一个属性值，写的是 Provider 里的 state.json；
     * 米家进程内存里那份如果不再读一次，面板就看不到联动。所以状态也挂观察：
     * 文件一变，内存整体替换。自己刚写的那一次跳过，避免无意义的重载。
     */
    private static void observeStateChanges(Context ctx) {
        if (ctx == null || sObserving) return;
        sObserving = true;
        try {
            Handler handler = Looper.myLooper() != null ? new Handler(Looper.myLooper()) : new Handler(Looper.getMainLooper());
            ctx.getContentResolver().registerContentObserver(
                    ConfigChannel.uri(Consts.PATH_STATE), false,
                    new android.database.ContentObserver(handler) {
                        @Override
                        public void onChange(boolean selfChange) {
                            // v417：回到上游行为——每次状态通知都重载并刷新卡片。
                            // 上游的 sSelfWrite 恒 false（落盘返回时 finally 就清零，回调异步才到），
                            // 所以它每次都 reload，各进程状态副本始终收敛到 Provider 同一份快照。
                            // v409 的 digest 抑制让「刚写过」的进程跳过 reload，多进程交错写入时
                            // 彼此停在不同代：列表卡片读到旧值自动关回、详情页却保持新值。
                            // v423：只做「排队」，250ms 内的连续通知合并成一次；解析与替换在
                            // mijia-state-io 线程完成，主线程不再解析整份 state。
                            scheduleReload(ctx);
                        }
                    });
        } catch (Throwable t) {
            sObserving = false;
            Log.w("注册状态观察失败: " + t);
        }
    }

    /** 丢掉内存里那份，按 Provider/兜底文件重新载入。*/
    public static void reloadFromSource(final Context ctx) {
        long t0 = System.currentTimeMillis();
        final long seq = sWriteSeq.get();
        synchronized (LOAD_LOCK) {
            // v419/3.2：重载前先把本进程还没落盘的脏值同步落一次。
            // v417 删掉 digest 抑制后，onChange 无条件 reload + sState.clear()，
            // 用户在 +0ms 写的新值要 +400ms 才落盘；这 400ms 内任何一次通知都会
            // 从 Provider 读回旧值把新值盖掉（v364 的回弹风暴）。先落盘再重载，
            // 既保住多进程收敛，又不吞掉本进程的新值。落盘失败（Provider 被拦）
            // 就保留内存新值、放弃这次重载——总比显示一个错误的旧值诚实。
            if (!sDirtyKeys.isEmpty()) {
                if (!persistNow(ctx)) {
                    Log.w("状态落盘失败，跳过本次重载以保留本进程新值");
                    return;
                }
            }
        }
        // v423：读 + 解析都在 LOAD_LOCK 之外、并且在后台线程完成；只有最后的整表替换
        // 进锁。解析期间若本进程又写了新值（sWriteSeq 变了），直接放弃这次替换。
        ConfigChannel.Payload p = ConfigChannel.readStateWithSource(ctx);
        Map<String, Map<String, Object>> fresh = parseState(p, ctx);
        synchronized (LOAD_LOCK) {
            if (sWriteSeq.get() != seq) {
                Log.v("重载期间有新写入，跳过本次整表替换以保住新值");
                return;
            }
            sState.clear();
            if (fresh != null) sState.putAll(fresh);
            sLoaded = true;
        }
        // v363：跨进程对齐的关键。HA 回写发生在插件进程，首页卡片 Bean 却登记在主进程。
        // 主进程的 state ContentObserver 收到 notifyStateChanged 后走到这里，重载完状态机，
        // 立刻把本进程还活着的卡片 Bean 按最新状态刷新一遍——这才是"HA 变了卡片跟着变"。
        // v423：Bean 只能在主线程碰，所以从这里 post 回主线程。
        if (ctx != null) mainHandler().post(() -> {
            try {
                DeviceBeanMirror.refreshAll(ctx);
            } catch (Throwable t) {
                Log.v("Bean 对齐失败: " + t);
            }
        });
        long cost = System.currentTimeMillis() - t0;
        if (cost > 50L) Log.v("PERF state-reload " + cost + "ms dids=" + sState.size());   // v423
    }

    /** v423：250ms 去抖；连续通知合并成一次重载。*/
    static void scheduleReload(Context ctx) {
        if (ctx == null) return;
        final Context app = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        synchronized (DeviceStateStore.class) {
            if (sReloadFuture != null) sReloadFuture.cancel(false);
            sReloadFuture = sWorker.schedule(() -> {
                try {
                    reloadFromSource(app);
                } catch (Throwable t) {
                    Log.w("状态重载异常: " + t);
                }
            }, RELOAD_DEBOUNCE_MS, TimeUnit.MILLISECONDS);
        }
    }

    private static Handler mainHandler() {
        Handler h = sMainHandler;
        if (h != null) return h;
        synchronized (DeviceStateStore.class) {
            if (sMainHandler == null) sMainHandler = new Handler(Looper.getMainLooper());
            return sMainHandler;
        }
    }

    /** v423：把 Provider 的状态 JSON 解析成新表，不碰当前 sState。*/
    private static Map<String, Map<String, Object>> parseState(ConfigChannel.Payload p, Context ctx) {
        if (p == null || p.json == null) {
            Log.d("没有历史状态，保留配置初值");
            return null;
        }
        if (!Consts.SOURCE_MIRROR.equals(p.source)) {
            // 真从 Provider/兜底读到的状态才留一份镜像：MIUI 拦自启动时冷启动也能接上上次的面板值
            ConfigChannel.mirrorWrite(ctx, Consts.MIRROR_STATE, p.json);
        }
        Map<String, Map<String, Object>> fresh = new HashMap<>();
        try {
            JSONObject root = new JSONObject(p.json);
            java.util.Iterator<String> dids = root.keys();
            while (dids.hasNext()) {
                String did = dids.next();
                JSONObject per = root.optJSONObject(did);
                if (per == null) continue;
                Map<String, Object> map = new ConcurrentHashMap<>();
                java.util.Iterator<String> keys = per.keys();
                while (keys.hasNext()) {
                    String k = keys.next();
                    Object v = per.opt(k);
                    if (v != null && v != JSONObject.NULL) map.put(k, normalize(v));
                }
                fresh.put(did, map);
            }
        } catch (Throwable t) {
            Log.e("状态解析失败，忽略历史状态", t);
            return null;
        }
        return fresh;
    }

    private static void ensureLoaded(Context ctx) {
        if (sLoaded) return;
        synchronized (LOAD_LOCK) {
            if (sLoaded) return;
            sLoaded = true;
            ConfigChannel.Payload p = ConfigChannel.readStateWithSource(ctx);
            String json = p.json;
            if (json == null) {
                Log.d("没有历史状态，全部用配置初值");
                return;
            }
            if (!Consts.SOURCE_MIRROR.equals(p.source)) {
                // 真从 Provider/兜底读到的状态才留一份镜像：MIUI 拦自启动时冷启动也能接上上次的面板值
                ConfigChannel.mirrorWrite(ctx, Consts.MIRROR_STATE, json);
            }
            try {
                JSONObject root = new JSONObject(json);
                java.util.Iterator<String> dids = root.keys();
                while (dids.hasNext()) {
                    String did = dids.next();
                    JSONObject per = root.optJSONObject(did);
                    if (per == null) continue;
                    Map<String, Object> map = new ConcurrentHashMap<>();
                    java.util.Iterator<String> keys = per.keys();
                    while (keys.hasNext()) {
                        String k = keys.next();
                        Object v = per.opt(k);
                        if (v != null && v != JSONObject.NULL) map.put(k, normalize(v));
                    }
                    sState.put(did, map);
                }
                Log.d("状态载入完成，设备数=" + sState.size());
            } catch (Throwable t) {
                Log.e("状态解析失败，忽略历史状态", t);
            }
        }
    }

    /** org.json 在 Android 上会把整数解析成 Integer/Long/Double，统一成 Integer/Double 存。*/
    private static Object normalize(Object v) {
        if (v instanceof java.math.BigInteger) return ((java.math.BigInteger) v).longValue();
        return v;
    }

    public static Object peek(Context ctx, String did, String key) {
        ensureLoaded(ctx);
        Map<String, Object> per = sState.get(did);
        return per == null ? null : per.get(key);
    }

    /**
     * 读一个属性的当前值。
     * @param dev  配置项（提供初值）
     * @param spec 型号 spec（提供默认值和取值范围）
     */
    public static Object read(Context ctx, SimDevice dev, MiotSpec spec, int siid, int piid) {
        if (dev == null) return null;
        ensureLoaded(ctx);
        String key = Consts.propKey(siid, piid);
        MiotSpec.Prop def = spec == null ? null : spec.findProp(siid, piid);
        // 该属性是否在 haMap 里绑定了 HA 实体：有真实数据源就尊重 HA，不去伪造默认值。
        boolean mapped = dev.hasHaMapping(key);
        // v393：强制默认值必须放在 live 之前。
        // v392 把它放在 live 之后，一旦插件页把「未连接」写回状态机（或历史状态里残留 1），
        // live 就会盖掉强制值，页面依旧显示未连接——这正是 11:17 诊断里看到的现象。
        // 1) 连接状态（connect-state，蓝牙音箱/门锁/麦克风普遍带）：虚拟设备没有真实链路，
        //    没有 HA 映射时一律强制回「已连接」（oh3s 是枚举 2）；配了 HA 映射就走 HA 真实状态。
        if (def != null && def.isConnectState() && !mapped) {
            Object connected = def.connectedValue();
            if (connected != null) {
                logForced(ctx, dev, key, connected, "connect-state->connected");
                return connected;
            }
        }
        // 2) 电量：没有 HA 映射才强制 100（避免「电量不足」拦住添加用户流程）。
        if (def != null && def.isBatteryLevel() && !mapped) return 100;
        Map<String, Object> per = sState.get(dev.did);
        if (per != null) {
            Object live = per.get(key);
            // v396：旧版本 HA 回写会把 media_player 主状态字符串（"paused" 等）灌进
            // media_duration / media_position / aiid 属性，持久化后一直盖着正确值。
            // 这种泄漏值一律当不存在，回落到配置初值。
            if (live != null && !looksLikeHaStateLeak(live)) return live;
        }
        Object initial = dev.initialProps.get(key);
        if (initial != null) return def == null ? initial : spec.coerce(def, initial);
        return def == null ? null : spec.defaultValue(def);
    }

    /**
     * HA 主状态词泄漏识别：这些是 media_player/light 等的 state 字符串，
     * 不可能是米家数值属性或动作属性的合法值。命中即当脏数据丢弃。
     */
    private static boolean looksLikeHaStateLeak(Object v) {
        if (!(v instanceof String)) return false;
        String s = ((String) v).trim().toLowerCase(java.util.Locale.ROOT);
        return "paused".equals(s) || "playing".equals(s) || "idle".equals(s)
                || "standby".equals(s) || "buffering".equals(s)
                || "unavailable".equals(s) || "unknown".equals(s);
    }

    /** 强制默认值落一条流水，诊断导出里能直接看到「连接状态确实被伪造了」。*/
    private static void logForced(Context ctx, SimDevice dev, String key, Object value, String note) {
        String k = dev.did + "|" + key;
        if (!sForcedLogged.add(k)) return;
        try {
            CallLog.record(ctx, CallLog.OP_GET, dev.did, dev.model, key,
                    "forced-default", value, 0L, note);
        } catch (Throwable ignored) {
        }
    }

    /** 写一个属性，返回真正落下的（已按 spec 校正的）值。*/
    public static Object write(Context ctx, SimDevice dev, MiotSpec spec, int siid, int piid, Object value) {
        if (dev == null) return null;
        ensureLoaded(ctx);
        MiotSpec.Prop def = spec == null ? null : spec.findProp(siid, piid);
        Object applied = (spec != null && def != null) ? spec.coerce(def, value) : normalize(value);
        if (applied == null) return null;
        Map<String, Object> per = sState.get(dev.did);
        if (per == null) {
            per = new ConcurrentHashMap<>();
            sState.put(dev.did, per);
        }
        String key = Consts.propKey(siid, piid);
        per.put(key, applied);
        sWriteSeq.incrementAndGet();   // v423：告诉重载线程"本进程刚写过，别拿旧快照盖掉"
        if (ConfigRepository.current().persistState) {
            sDirtyKeys.add(dev.did + "|" + key);   // v419/3.1：记脏键，落盘时只合并这一格
            schedulePersist(ctx);
        }

        // 米家 -> HA 的根治触发点：任何一条写通道（HostApi / SpecPanel / RN setProperty /
        // RN set_properties）最终都会落到这个 write()。把下发挂在这里，就再也不用猜
        // 详情页到底走哪条 Hook、也不会漏掉新出现的通道。
        // 无条件记一条诊断流水：导出里能看到「开关到底有没有被写、写成了什么」。
        try {
            CallLog.record(ctx, CallLog.OP_SET, dev.did, dev.model, Consts.propKey(siid, piid),
                    String.valueOf(value), String.valueOf(applied), 0L, "state.write -> HA");
            com.mijia.devicesim.bridge.HaBridge.onPropertyWritten(ctx, dev.did, siid, piid, applied);
        } catch (Throwable t) {
            Log.v("state.write 触发 HA 下发失败: " + t);
        }
        // 官方 SDS 的本地替代：按秒采样，单设备 1000 条 / 185 天，界面可回放
        DeviceHistory.record(ctx, dev.did, Consts.propKey(siid, piid), applied);
        // v362：本地侧改了状态，首页卡片也要同步——否则卡片开关和详情页电源开关
        // 各显示各的（卡片读造 Bean 时填的 propInfo，详情页读状态机）。
        DeviceBeanMirror.scheduleRefresh(ctx, dev.did, dev, spec);
        // 上游 v367：把刚落下的值推给米家共享属性服务（StateHolderImpl），卡片图标即时刷新。
        // 监听方自己带 PUBLISHING / IN_NOTIFY 重入保护，这里只管叫一声。
        WriteListener wl = sWriteListener;
        if (wl != null) {
            try {
                wl.onWritten(dev.did, siid, piid, applied);
            } catch (Throwable t) {
                Log.v("state.write 写监听回调失败: " + t);
            }
        }
        return applied;
    }

    /** 整台设备的当前状态（spec 里所有属性都补齐，缺的按默认值）。*/
    public static Map<String, Object> snapshot(Context ctx, SimDevice dev, MiotSpec spec) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (dev == null) return out;
        if (spec != null) {
            for (MiotSpec.Prop p : spec.allProps()) {
                out.put(p.key(), read(ctx, dev, spec, p.siid, p.iid));
            }
        }
        ensureLoaded(ctx);
        Map<String, Object> per = sState.get(dev.did);
        if (per != null) {
            // spec 之外手工写进去的值也要能看见；但 v396 之前泄漏进来的 HA 主状态
            // 字符串必须挡掉，否则 propInfo 又把 "paused" 喂给插件页。
            for (Map.Entry<String, Object> e : per.entrySet()) {
                if (looksLikeHaStateLeak(e.getValue())) continue;
                out.put(e.getKey(), e.getValue());
            }
        }
        return out;
    }

    /**
     * 喂给 Device.propInfo / DeviceStat.propInfo 的结构。
     * 米家这里读的是 {"siid:piid":{"value":x}} 形式；真机上如果面板读数不动，
     * 唯一要改的就是这个形状（见 docs/USAGE.md 的「面板读数不动」一节）。
     */
    public static JSONObject propInfo(Context ctx, SimDevice dev, MiotSpec spec) {
        JSONObject root = new JSONObject();
        try {
            for (Map.Entry<String, Object> e : snapshot(ctx, dev, spec).entrySet()) {
                JSONObject one = new JSONObject();
                one.put("value", e.getValue());
                one.put("type", "prop");
                root.put(e.getKey(), one);
            }
        } catch (Throwable t) {
            Log.e("propInfo 构造失败", t);
        }
        return root;
    }

    /** HA 回写：只改状态机并持久化，绝不反向调用 HA，避免形成回环。 */
    public static void applyRemote(Context ctx, String did, String key, Object value) {
        if (ctx == null || did == null || key == null || value == null) return;
        ensureLoaded(ctx);
        Object applied = value;
        // v363：提到 try 外，值相等分支也要用它刷新卡片镜像
        SimDevice dev = ConfigRepository.current().findEnabledByDid(did);
        MiotSpec spec = dev == null ? null : SpecRepository.forModelOnline(ctx, dev.model);
        try {
            String[] parts = key.split(":");
            if (spec != null && parts.length == 2) {
                MiotSpec.Prop def = spec.findProp(Integer.parseInt(parts[0]), Integer.parseInt(parts[1]));
                if (def != null) applied = spec.coerce(def, value);
            }
        } catch (Throwable t) {
            Log.v("HA 状态校正跳过: " + t);
        }
        if (applied == null) return;
        Map<String, Object> per = sState.get(did);
        if (per == null) {
            per = new ConcurrentHashMap<>();
            sState.put(did, per);
        }
        sWriteSeq.incrementAndGet();   // v423
        Object old = per.get(key);
        if (old != null && old.equals(applied)) {
            // v363：值相等也要让首页卡片对齐一次——卡片 Bean 是造列表时用配置初值填的，
            // 可能和状态机不一致（配置 2:1=true，但 HA 已把它回写成 false）。
            // v364：这里只在**本进程**刷卡片，不再 notify 别的进程——值没变就不该惊动
            // 整个状态机，跨进程那边 persistNow 落盘时会各自重载对齐。
            DeviceBeanMirror.scheduleRefresh(ctx, did, dev, spec);
            return;
        }
        per.put(key, normalize(applied));
        DeviceHistory.record(ctx, did, key, applied);
        // v364 修复 v363 引入的回弹风暴：v363 在这里额外调了一次 notifyStateChanged，
        // 但它比 400ms 延迟的 persistNow 先到——各进程（含本进程自己）ContentObserver
        // 立刻 reloadFromSource，从 Provider 读到的还是旧值，把刚写进内存的新值又盖回去。
        // 典型现象：点关→内存 false→立刻 reload 成 true→卡片回绿→再点又是开。
        // 诊断里 191 条 bean-mirror / 每次 REFRESH changed=23~24 就是这么来的。
        // 正确做法：只走 persistNow。ConfigProvider 的 CALL_PUT_STATE 写完文件会自己
        // notify(PATH_STATE)，各进程在"新值已落盘"之后才重载，顺序就对了。
        if (ConfigRepository.current().persistState) {
            sDirtyKeys.add(did + "|" + key);   // v419/3.1：HA 回写也是一次落值
            schedulePersist(ctx);
        }
    }

    public static void resetDevice(Context ctx, String did) {
        ensureLoaded(ctx);
        sState.remove(did);
        sWriteSeq.incrementAndGet();   // v423
        DeviceHistory.forget(did);
        sFullPersist = true;   // v419：删除整台设备，必须整表覆盖（合并无法表达"删"）
        schedulePersist(ctx);
    }

    public static void clearAll(Context ctx) {
        sState.clear();
        sWriteSeq.incrementAndGet();   // v423
        sFullPersist = true;   // v419：清空同理
        schedulePersist(ctx);
    }

    /* ---------- 持久化：合并连续滑动，400ms 落一次盘 ---------- */

    private static final long FLUSH_DELAY_MS = 400L;

    /**
     * v423：落盘改到 mijia-state-io 线程。原实现把 persistNow（跨进程读改写）挂在
     * 调用方 Looper 上，也就是米家主线程，每 400ms 一次；连续拖动滑块时主线程被
     * 这段 I/O 反复打断，是「打开界面就卡」的另一半。
     */
    private static void schedulePersist(Context ctx) {
        sDirty = true;
        if (ctx == null) return;
        final Context app = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        synchronized (DeviceStateStore.class) {
            if (sPersistFuture != null) sPersistFuture.cancel(false);
            sPersistFuture = sWorker.schedule(() -> {
                try {
                    persistNow(app);
                } catch (Throwable t) {
                    Log.w("状态落盘异常: " + t);
                }
            }, FLUSH_DELAY_MS, TimeUnit.MILLISECONDS);
        }
    }

    /**
     * v419/3.1：脏键合并落盘。返回是否写成功——reloadFromSource 据此决定能否安全重载。
     * 整表覆盖只在 sFullPersist（resetDevice/clearAll）或读不到现有状态时兜底。
     */
    public static synchronized boolean persistNow(Context ctx) {
        // v420/P2：无脏键且非删除语义就别写——sDirty 单独为真（并发窗口新增的键已被
        // 上一轮成功路径清掉）时走整表覆盖，正是 3.1 想消除的行为。
        if (!DirtyKeyMerger.needed(sFullPersist, sDirtyKeys)) return true;
        sDirty = false;
        // v422：快照判定抽到 logic.DirtyKeyMerger（纯函数、有单测），行为不变
        java.util.Set<String> snapshot = DirtyKeyMerger.snapshot(sDirtyKeys);
        try {
            JSONObject root = null;
            if (!sFullPersist && !snapshot.isEmpty()) {
                // 先读 Provider 现有状态，只覆盖本进程改过的键，保住别的进程刚写的值。
                String cur = ConfigChannel.readState(ctx);
                if (cur != null) {
                    try { root = new JSONObject(cur); } catch (Throwable ignored) { root = null; }
                }
            }
            if (root == null) {
                // 删除语义 / 读不出来：退回整表（原行为），至少不丢本进程的值
                root = new JSONObject();
                for (Map.Entry<String, Map<String, Object>> e : sState.entrySet()) {
                    JSONObject per = new JSONObject();
                    for (Map.Entry<String, Object> v : new HashMap<>(e.getValue()).entrySet()) {
                        per.put(v.getKey(), v.getValue());
                    }
                    root.put(e.getKey(), per);
                }
            } else {
                for (String slot : snapshot) {
                    String[] parts = DirtyKeyMerger.splitSlot(slot);
                    if (parts == null) continue;
                    String did = parts[0];
                    String key = parts[1];
                    Map<String, Object> per = sState.get(did);
                    if (per == null || !per.containsKey(key)) continue;
                    JSONObject node = root.optJSONObject(did);
                    if (node == null) {
                        node = new JSONObject();
                        root.put(did, node);
                    }
                    node.put(key, per.get(key));
                }
            }
            String json = root.toString();
            boolean ok = ConfigChannel.writeState(ctx, json);
            if (ok) {
                // 写成功只移除本次快照里的键；落盘期间并发新增的脏键留到下一轮。
                DirtyKeyMerger.committed(sDirtyKeys, snapshot);
                sFullPersist = false;
            } else {
                // 写失败留痕：Provider 被 MIUI 拦掉时「改了不生效」有线索；30 秒限流
                long now = System.currentTimeMillis();
                if (now - sLastWriteFailWarnMs >= 30_000L) {
                    sLastWriteFailWarnMs = now;
                    Log.w("状态落盘失败：Provider 写入被拒，面板改动可能不生效（30s 内不再提示）");
                }
            }
            return ok;
        } catch (Throwable t) {
            Log.e("状态落盘失败", t);
            return false;
        }
    }
}

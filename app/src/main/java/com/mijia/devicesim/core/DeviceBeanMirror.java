/*
 * Author: WorkBuddy
 * Last Modified At: 2026-12-03 14:32:00 +08:00
 */
package com.mijia.devicesim.core;

import android.content.Context;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONObject;

import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 假设备 Bean 的弱引用镜像表。
 *
 * <p>米家首页卡片读的是 {@code Device#propInfo} / {@code DeviceStat#propInfo}，
 * 这些字段在造 Bean 时一次性写入；HA 回写只改了 {@link DeviceStateStore}，
 * 米家不会重新造 Bean，于是「HA 变了、虚拟设备没变」。
 *
 * <p>{@link #register(String, Object)} 由 DeviceBeanFactory 在造好 Bean 后登记；
 * {@link #refresh(Context, String, SimDevice, MiotSpec)} 在 HA 状态拉回后把最新快照
 * 就地写回仍在内存里的 Bean。全部用弱引用，不延长米家对象生命周期；
 * 字段找不到就跳过，不影响米家。这里刻意只依赖 Android SDK 和 JDK，
 * 不引用任何 Xposed 类——模块管理界面进程也会加载本类。
 */
public final class DeviceBeanMirror {

    private DeviceBeanMirror() {
    }

    private static final String TAG = "DeviceBeanMirror";
    private static final Map<String, List<WeakReference<Object>>> BEANS = new ConcurrentHashMap<>();
    /** 同一 did 的 Bean 一般只有 1~2 个；设上限防止极端情况下弱引用列表无限膨胀。*/
    private static final int MAX_PER_DID = 16;
    /** 同一 did 的多次回写合并成一次，避免 HA 一次拉回 24 项就重算 24 遍快照。 */
    private static final Map<String, Runnable> PENDING = new ConcurrentHashMap<>();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final long MIRROR_DELAY_MS = 120L;
    /** bean-mirror 诊断流水的节流时间戳（3 秒一条，避免刷爆 callLog）。*/
    private static volatile long sLastMirrorLog;

    public static void register(String did, Object bean) {
        if (did == null || did.isEmpty() || bean == null) return;
        try {
            List<WeakReference<Object>> list = BEANS.get(did);
            if (list == null) {
                list = new ArrayList<>();
                BEANS.put(did, list);
            }
            synchronized (list) {
                for (int i = list.size() - 1; i >= 0; i--) {
                    if (list.get(i).get() == null) list.remove(i);
                }
                for (WeakReference<Object> ref : list) {
                    if (ref.get() == bean) return;
                }
                if (list.size() >= MAX_PER_DID) list.remove(0);
                list.add(new WeakReference<>(bean));
            }
        } catch (Throwable t) {
            Log.v(TAG + " 登记失败: " + t);
        }
    }

    /**
     * v362：任何一侧改了状态都调这个——本地写属性、HA 回写都要走它。
     * 同一个 did 120ms 内的连续变化合并成一次主线程回写，不阻塞调用方。
     */
    public static void scheduleRefresh(final Context ctx, final String did,
                                       final SimDevice dev, final MiotSpec spec) {
        if (ctx == null || did == null || dev == null) return;
        try {
            Runnable r = PENDING.get(did);
            if (r == null) {
                r = new Runnable() {
                    @Override
                    public void run() {
                        PENDING.remove(did);
                        refresh(ctx, did, dev, spec);
                    }
                };
                PENDING.put(did, r);
            }
            MAIN.removeCallbacks(r);
            MAIN.postDelayed(r, MIRROR_DELAY_MS);
        } catch (Throwable t) {
            Log.v(TAG + " 合并回写失败: " + t);
        }
    }

    /**
     * v363：把本进程所有已登记 did 的 Bean 按最新状态机对齐一遍。
     * 由 DeviceStateStore.reloadFromSource 在收到跨进程 state 通知后调用——
     * 这样主进程（卡片 Bean 所在）也能跟上插件进程里 HA 回写的状态变化。
     */
    /** v426：把 150ms 内的多次对齐合并成一次——切家庭/退出详情页时状态通知会连发。*/
    private static volatile boolean sRefreshPending;
    private static volatile android.os.Handler sMainHandler;

    public static void refreshAll(Context ctx) {
        if (ctx == null) return;
        final Context app = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        if (sRefreshPending) return;
        sRefreshPending = true;
        mainHandler().postDelayed(() -> {
            sRefreshPending = false;
            try {
                refreshAllNow(app);
            } catch (Throwable t) {
                Log.v(TAG + " refreshAll 延迟执行失败: " + t);
            }
        }, 150L);
    }

    private static android.os.Handler mainHandler() {
        android.os.Handler h = sMainHandler;
        if (h != null) return h;
        synchronized (DeviceBeanMirror.class) {
            if (sMainHandler == null) sMainHandler = new android.os.Handler(android.os.Looper.getMainLooper());
            return sMainHandler;
        }
    }

    private static void refreshAllNow(Context ctx) {
        if (ctx == null) return;
        SimConfig cfg = ConfigRepository.current();
        if (cfg == null) return;
        int alive = 0;
        for (String did : new ArrayList<>(BEANS.keySet())) {
            try {
                SimDevice dev = cfg.findEnabledByDid(did);
                if (dev == null) continue;
                alive++;
                refresh(ctx, did, dev, SpecRepository.forModelOnline(ctx, dev.model));
            } catch (Throwable t) {
                Log.v(TAG + " refreshAll 单设备跳过 did=" + did + " : " + t);
            }
        }
        // 诊断抓手：能看到本进程有几张卡片被对齐（区分"没刷新"和"刷了还不对"）。
        // v364：节流到 3 秒一条——v363 的每次 HA 回写都记一条，11 秒刷了 191 条，
        // 把 200 条上限的 callLog 撑爆，反而把真正的 SET/ACTION 流水挤没了。
        if (alive > 0 && System.currentTimeMillis() - sLastMirrorLog > 3000L) {
            sLastMirrorLog = System.currentTimeMillis();
            CallLog.record(ctx, CallLog.OP_EVENT, "", "", "bean-mirror",
                    alive, alive, 0L, "refreshAll " + android.os.Process.myPid());
        }
    }

    /** 把当前状态机快照写回该 did 所有还活着的 Bean。失败一律吞掉。 */
    public static void refresh(Context ctx, String did, SimDevice dev, MiotSpec spec) {
        if (ctx == null || did == null || dev == null) return;
        try {
            List<WeakReference<Object>> list = BEANS.get(did);
            if (list == null || list.isEmpty()) return;
            JSONObject propInfo = DeviceStateStore.propInfo(ctx, dev, spec);
            Bundle bundle = propBundle(ctx, dev, spec);
            int touched = 0;
            synchronized (list) {
                for (int i = list.size() - 1; i >= 0; i--) {
                    Object bean = list.get(i).get();
                    if (bean == null) {
                        list.remove(i);
                        continue;
                    }
                    if (setIfPresent(bean, "propInfo", propInfo)) touched++;
                    if (propInfo != null) setIfPresent(bean, "mPropInfo", propInfo.toString());
                    if (bundle != null) setIfPresent(bean, "property", bundle);
                }
            }
            if (touched > 0) Log.v(TAG + " 已把 HA 状态回写到 " + touched + " 个首页卡片对象 did=" + did);
        } catch (Throwable t) {
            Log.v(TAG + " 回写失败: " + t);
        }
    }

    /** 与 DeviceBeanFactory.propBundle 保持同一形状。 */
    private static Bundle propBundle(Context ctx, SimDevice cfg, MiotSpec spec) {
        try {
            Map<String, Object> snap = DeviceStateStore.snapshot(ctx, cfg, spec);
            if (snap.isEmpty()) return null;
            Bundle b = new Bundle();
            for (Map.Entry<String, Object> e : snap.entrySet()) {
                Object v = e.getValue();
                if (v == null) continue;
                String key = e.getKey();
                if (v instanceof Boolean) b.putBoolean(key, (Boolean) v);
                else if (v instanceof Integer) b.putInt(key, (Integer) v);
                else if (v instanceof Number) b.putDouble(key, ((Number) v).doubleValue());
                else b.putString(key, String.valueOf(v));
            }
            return b;
        } catch (Throwable t) {
            return null;
        }
    }

    private static Field findField(Class<?> c, String name) {
        for (Class<?> k = c; k != null && k != Object.class; k = k.getSuperclass()) {
            try {
                return k.getDeclaredField(name);
            } catch (NoSuchFieldException ignored) {
            }
        }
        return null;
    }

    private static boolean setIfPresent(Object target, String name, Object value) {
        if (value == null) return false;
        try {
            Field f = findField(target.getClass(), name);
            if (f == null) return false;
            f.setAccessible(true);
            Class<?> t = f.getType();
            if (t.isInstance(value)) {
                f.set(target, value);
            } else if (t == String.class) {
                f.set(target, String.valueOf(value));
            } else if ((t == int.class || t == Integer.class) && value instanceof Number) {
                f.set(target, ((Number) value).intValue());
            } else if ((t == long.class || t == Long.class) && value instanceof Number) {
                f.set(target, ((Number) value).longValue());
            } else {
                return false;
            }
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 仅供诊断：当前镜像里还活着多少个 Bean。 */
    public static int aliveCount() {
        int n = 0;
        for (List<WeakReference<Object>> list : BEANS.values()) {
            synchronized (list) {
                for (WeakReference<Object> r : list) if (r.get() != null) n++;
            }
        }
        return n;
    }
}

/*
 * v421：切家庭卡顿诊断探针（只采集，不改业务逻辑）
 */
package com.mijia.devicesim.core;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 切家庭卡顿诊断：把「切换耗时 / 配置重载次数 / 逐台处理次数」三个数写成结构化 CallLog，
 * 诊断包导出后直接看分布，不再靠用户描述「大概卡了几秒」。
 *
 * <p>指标口径（相对下一阶段建议报告做了一处修正）：报告把「探测次数」放在 {@code ForwardAligner}
 * 的探测入口，但代码里 {@code ForwardAligner.align()} 是纯 spec 对齐函数，不做任何网络探测。
 * 真正随设备数线性增长、且只在切家庭时被密集调用的是 {@link HomeScope#deviceMatchesHome} 的
 * 逐台归属判定，以及转发规则命中后的 {@code ForwardBridge.tryActiveForward}。因此这里采集
 * {@code matches}（逐台判定次数）与 {@code forwards}（实际转发调用次数）两个数，
 * 它们等价于报告想要的「转发链路逐台处理量」。
 *
 * <p>窗口起点：{@link HomeScope#rememberDeviceHomes} 发现家庭 did 名单签名变化。
 * 窗口终点：{@link com.mijia.devicesim.hook.DeviceListHook} 的 did 列表注入首次补齐。
 * 两个挂点都在米家主进程，计数不会跨进程分裂；探针本身失败全部吞掉，绝不影响列表渲染。
 */
public final class SwitchPerfProbe {

    private SwitchPerfProbe() {
    }

    /** 同一家庭 2s 内的重复名单变化只算一次切换，避免首页高频 getter 刷屏。*/
    private static final long DEDUP_MS = 2000L;
    /** 超过 30s 还没等到列表补齐的窗口直接丢弃，避免误记到下一轮。*/
    private static final long WINDOW_MAX_MS = 30_000L;

    private static volatile String sHomeId = "";
    private static volatile long sStartMs;
    private static volatile int sDidCount;
    private static final AtomicBoolean sOpen = new AtomicBoolean(false);
    private static final AtomicInteger sReloads = new AtomicInteger();
    private static final AtomicInteger sMatches = new AtomicInteger();
    private static final AtomicInteger sForwards = new AtomicInteger();

    /** 家庭 did 名单发生变化：开一个测量窗口。*/
    public static void onHomeChanged(String homeId, int didCount) {
        if (homeId == null || homeId.isEmpty()) return;
        try {
            long now = System.currentTimeMillis();
            if (sOpen.get() && homeId.equals(sHomeId) && now - sStartMs < DEDUP_MS) return;
            // 上窗口没等到列表补齐：补一条超时流水，避免数据静默丢失
            if (sOpen.get() && now - sStartMs >= WINDOW_MAX_MS) flush("timeout", 0, false);
            sHomeId = homeId;
            sStartMs = now;
            sDidCount = didCount;
            sReloads.set(0);
            sMatches.set(0);
            sForwards.set(0);
            sOpen.set(true);
            CallLog.record(ConfigRepository.context(), CallLog.OP_EVENT, "", "", "PERF_SWITCH_START",
                    "home=" + homeId, "dids=" + didCount, 0L, "home-switch-start");
        } catch (Throwable ignored) {
        }
    }

    /** 配置真正重载一次（不是每次 current() 都算）。*/
    public static void onConfigReload(String source) {
        if (sOpen.get()) sReloads.incrementAndGet();
    }

    /** 一次设备归属判定：报告候选 A「逐台处理」的实测替代量。*/
    public static void onDeviceMatch() {
        if (sOpen.get()) sMatches.incrementAndGet();
    }

    /** 一次实际转发下发。*/
    public static void onForward() {
        if (sOpen.get()) sForwards.incrementAndGet();
    }

    /** did 列表首次注入完成：收口窗口并输出三个数。*/
    public static void onListFilled(String where, int size) {
        if (!sOpen.get()) return;
        try {
            long cost = System.currentTimeMillis() - sStartMs;
            if (cost < 0 || cost > WINDOW_MAX_MS) return;
            flush(where == null ? "" : where, size, true);
        } catch (Throwable ignored) {
        }
    }

    private static void flush(String where, int size, boolean matched) {
        if (!sOpen.compareAndSet(true, false)) return;
        long cost = System.currentTimeMillis() - sStartMs;
        String out = "costMs=" + cost
                + " reloads=" + sReloads.get()
                + " matches=" + sMatches.get()
                + " forwards=" + sForwards.get()
                + " size=" + size
                + " expected=" + sDidCount
                + " matched=" + matched;
        CallLog.record(ConfigRepository.context(), CallLog.OP_EVENT, "", "", "PERF_SWITCH_FULL",
                "home=" + sHomeId + " where=" + where, out, cost, "home-switch-full");
    }
}

package com.mijia.devicesim.core;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 夜间自查第 14 轮：「同一个型号只跑一轮在线取」的挂号簿。
 *
 * <p>原实现在 {@link SpecFetcher} 里用两个裸集合做这件事：{@code INFLIGHT} 判在跑、
 * {@code WAITERS} 挂等者，判与挂不是一个原子步，{@code finish()} 先摘队、
 * {@code INFLIGHT.remove()} 在 {@code finally} 才执行。于是刚好在这两步之间来的调用方
 * 会走「判到在跑 → 挂进队伍 → 而队伍刚被摘走没人再来叫」这一条：回调永远不来，
 * 界面表现是「点了没反应，得再点一次」（第 9 轮修过一次同型：请求发不出去）。
 *
 * <p>这里把「判在跑」和「挂号」放进同一把锁，把「摘在跑标记」和「取走等者」也放进同一把锁，
 * 于是只有两种结果：要么排在队伍里、由这一轮的 {@link #end} 一并带走；要么判到没人跑、
 * 自己当发起者。不存在「挂进一个不会有人叫的队伍」。
 */
final class FetchGate {

    /** 结果回话口；{@link SpecFetcher.Listener} 由调用方适配过来，避免这里依赖 Android 类。*/
    interface Waiter {
        void onDone(boolean ok, String model, String payload);
    }

    private final Object lock = new Object();
    private final Set<String> running = new HashSet<>();
    private final Map<String, List<Waiter>> waiting = new HashMap<>();

    /**
     * 想取这个型号。
     *
     * @return {@code true} = 你是这一轮的发起者（必须保证最后调一次 {@link #end}）；
     *         {@code false} = 已经有人在取，你排进队伍，由他的 {@link #end} 把结果带给你。
     */
    boolean begin(String want, Waiter w) {
        if (want == null || want.trim().isEmpty()) return false;
        String k = want.trim();
        synchronized (lock) {
            if (running.add(k)) return true;
            if (w != null) {
                List<Waiter> list = waiting.get(k);
                if (list == null) {
                    list = new ArrayList<>(2);
                    waiting.put(k, list);
                }
                list.add(w);
            }
            return false;
        }
    }

    /**
     * 这一轮结束：摘掉「在跑」标记、把期间排队的等者一次取走交还调用方去回话。
     * 摘标记与取队伍在同一个锁里完成，所以之后再来的 {@link #begin} 一定看到「没人跑」。
     * 对没开始的型号调用返回空表，不抛。
     */
    List<Waiter> end(String want) {
        if (want == null) return new ArrayList<>(0);
        String k = want.trim();
        synchronized (lock) {
            running.remove(k);
            List<Waiter> ws = waiting.remove(k);
            return ws == null ? new ArrayList<>(0) : ws;
        }
    }

    boolean isRunning(String want) {
        if (want == null) return false;
        synchronized (lock) {
            return running.contains(want.trim());
        }
    }

    int runningCount() {
        synchronized (lock) {
            return running.size();
        }
    }

    int waitingCount(String want) {
        if (want == null) return 0;
        synchronized (lock) {
            List<Waiter> list = waiting.get(want.trim());
            return list == null ? 0 : list.size();
        }
    }

    /** 测试与诊断用：清空全部状态（等价于进程重启）。*/
    void reset() {
        synchronized (lock) {
            running.clear();
            waiting.clear();
        }
    }
}

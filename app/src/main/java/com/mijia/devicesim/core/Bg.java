/*
 * Author: WorkBuddy
 * Last Modified At: 2026-12-15 20:30:00 +08:00
 */
package com.mijia.devicesim.core;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 后台线程入口。
 *
 * <p>v573：项目里原来散着三十多处 {@code Bg.io("xxx", r)} —— 每个点各起一条
 * 线程、各自命名、都没有上限。短任务多的时候（切页、点按、轮询回调）线程数会短时冲高，
 * 抓 ANR / systrace 时也看不出它们属于同一批。</p>
 *
 * <p>这里给一个共享池，并保留原来「线程名」的可观测性：任务执行期间把当前线程改名成调用方
 * 给的名字，跑完改回去。所以 logcat、ANR trace、Studio 的 Threads 面板里看到的仍是
 * {@code voice-table-write}、{@code ha-sync-poll} 这种能直接定位的名字。</p>
 *
 * <p>刻意用 cached 池而不是固定大小：现有代码里有「起一条线程等几秒再回主线程」的同步探测
 * （HA 同步、su 探测），固定池碰上嵌套等待会互相饿死。cached 池空闲 60 秒回收，稳态线程数
 * 与并发任务数同阶，不会像固定池那样排队。</p>
 */
public final class Bg {

    private static final AtomicInteger SEQ = new AtomicInteger(0);

    private static final ExecutorService POOL = Executors.newCachedThreadPool(new ThreadFactory() {
        @Override
        public Thread newThread(Runnable r) {
            Thread t = new Thread(r, "mijia-bg-" + SEQ.incrementAndGet());
            t.setDaemon(true);
            return t;
        }
    });

    private Bg() {
    }

    /** 起一个后台任务，不带名字（只在真的没有语义时用）。*/
    public static void io(Runnable r) {
        io(null, r);
    }

    /**
     * 起一个后台任务。
     *
     * @param name 任务名，执行期间就是线程名（≤ 15 字符更利于看 trace）；null 则保持池里的名字
     */
    public static void io(String name, Runnable r) {
        if (r == null) return;
        POOL.execute(() -> {
            Thread t = Thread.currentThread();
            String prev = t.getName();
            if (name != null && !name.isEmpty()) t.setName(name);
            try {
                r.run();
            } catch (Throwable e) {
                // 不兜的话异常直接冒到线程顶层：池里那条线程被回收，日志里只剩一段
                // 「Uncaught exception」栈，看不出是哪个任务——原来 33 处裸线程也是这样丢的。
                Log.w("后台任务失败" + (name == null || name.isEmpty() ? "" : "[" + name + "]")
                        + ": " + e);
            } finally {
                if (name != null && !name.isEmpty()) t.setName(prev);
            }
        });
    }

    /** 当前池里活着的线程数，只给自检/调试用。*/
    public static int poolSize() {
        return POOL instanceof java.util.concurrent.ThreadPoolExecutor
                ? ((java.util.concurrent.ThreadPoolExecutor) POOL).getPoolSize() : -1;
    }
}
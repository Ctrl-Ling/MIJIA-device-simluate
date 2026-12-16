/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-11-10 02:28:13 +08:00
 */
package com.mijia.devicesim.core;

import android.content.Context;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Process;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

/**
 * 控制调用流水（plan Phase 2B 的「最近的控制调用记录」）。
 * 记的是米家面板真的调了什么：入参、出参、耗时，界面调试面板直接读这份。
 */
public final class CallLog {

    private CallLog() {
    }

    public static final String OP_GET = "GET";
    public static final String OP_SET = "SET";
    public static final String OP_ACTION = "ACTION";
    public static final String OP_SUBSCRIBE = "SUBSCRIBE";
    public static final String OP_INJECT = "INJECT";
    public static final String OP_EVENT = "EVENT";
    /** 「完成添加」短路后本地落库，界面上单独一种颜色。*/
    public static final String OP_ACCEPT = "ACCEPT";

    private static final int CAP = 200;
    private static final Deque<Entry> sEntries = new ArrayDeque<>();
    /**
     * v573：自上次成功落盘以来的新记录（与 {@link #sEntries} 同锁保护）。
     * 落盘只发这一批增量，不再整份读+整份写；满了也跟着 CAP 截断，丢掉的最老记录本来也留不住。
     */
    private static final Deque<Entry> sUnflushed = new ArrayDeque<>();
    /* v423：落盘线程独立于调用方。v422 之前 scheduleFlush 取 Looper.myLooper()，
     * 而 record() 大多发生在米家 UI 线程的读属性 hook 里 —— mergeWithStored 的跨进程
     * 读 + 排序 + 回写全部落在主线程，打开列表就是一阵一阵的掉帧。*/
    private static volatile Handler sFlushHandler;
    private static volatile boolean sFlushPending;
    /** v423：GET 读流水降采样窗口。同一 did|key 1 秒内只留一条。*/
    private static final long GET_DEDUP_MS = 1000L;
    private static final java.util.Map<String, Long> sLastGet = new java.util.concurrent.ConcurrentHashMap<>();
    private static final long FLUSH_DELAY_MS = 800L;

    public static class Entry {
        public final long ts = System.currentTimeMillis();
        public final String op;
        public final String did;
        public final String model;
        public final String key;
        public final String input;
        public final String output;
        public final long costMs;
        public final String note;

        Entry(String op, String did, String model, String key, String input, String output, long costMs, String note) {
            this.op = op;
            this.did = did;
            this.model = model;
            this.key = key;
            this.input = input;
            this.output = output;
            this.costMs = costMs;
            this.note = note;
        }

        JSONObject toJson() {
            try {
                JSONObject o = new JSONObject();
                o.put("ts", ts);
                o.put("op", op);
                o.put("did", did == null ? "" : did);
                o.put("model", model == null ? "" : model);
                o.put("key", key == null ? "" : key);
                o.put("in", input == null ? "" : input);
                o.put("out", output == null ? "" : output);
                o.put("ms", costMs);
                o.put("note", note == null ? "" : note);
                return o;
            } catch (Throwable t) {
                return new JSONObject();
            }
        }
    }

    public static void record(Context ctx, String op, String did, String model, String key,
                              Object input, Object output, long costMs, String note) {
        if (OP_GET.equals(op) && dedupGet(did, key)) return;
        add(op, did, model, key, input, output, costMs, note);
        scheduleFlush(ctx);
    }

    /**
     * v423：读流水降采样。面板每读一个属性就记一条，「打开列表 → 满屏 GET → 触发落盘」
     * 的成本远高于这几十条重复记录的信息量，所以同键 1 秒内只留第一条。
     */
    private static boolean dedupGet(String did, String key) {
        String dk = (did == null ? "" : did) + "|" + (key == null ? "" : key);
        long now = System.currentTimeMillis();
        Long last = sLastGet.get(dk);
        if (last != null && now - last < GET_DEDUP_MS) return true;
        if (sLastGet.size() > 512) sLastGet.clear();   // 设备多时防止无限增长
        sLastGet.put(dk, now);
        return false;
    }

    /**
     * v422：只进本进程内存流水、不触发跨进程 flush。
     *
     * <p>给「跨进程读取本身超时」这类事件用：{@link #record} 会 scheduleFlush，
     * 而 flush 里的 mergeWithStored 又要跨进程读 CallLog —— 若那次读也超时并再 record，
     * 就会形成「超时 → flush → 读超时 → 再 record」的自我循环。此处只记内存，
     * 诊断包导出时由 HealthCheck 主动合并本地流水，既能被看到又不会自激。
     */
    public static void recordQuiet(String op, String did, String model, String key,
                                   Object input, Object output, long costMs, String note) {
        add(op, did, model, key, input, output, costMs, note);
    }

    private static Entry add(String op, String did, String model, String key,
                             Object input, Object output, long costMs, String note) {
        Entry e = new Entry(op, did, model, key, brief(input), brief(output), costMs, note);
        synchronized (sEntries) {
            sEntries.addFirst(e);
            while (sEntries.size() > CAP) sEntries.removeLast();
            sUnflushed.addFirst(e);
            while (sUnflushed.size() > CAP) sUnflushed.removeLast();
        }
        // v484：详细日志关闭时不再拼这一长串。热路径上每条注入都会走到这里，
        // 参数先拼好再交给 Log.v 判断，等于白造一个 StringBuilder。
        if (Log.verboseEnabled()) {
            Log.v(op + " " + did + " " + key + " in=" + e.input + " out=" + e.output + " " + costMs + "ms");
        }
        return e;
    }

    public static String snapshotJson() {
        JSONArray a = new JSONArray();
        synchronized (sEntries) {
            for (Entry e : sEntries) a.put(e.toJson());
        }
        return a.toString();
    }

    public static void clear() {
        synchronized (sEntries) {
            sEntries.clear();
            sUnflushed.clear();
        }
    }

    /** 面板上显示一行就够，长数组截断。*/
    private static String brief(Object o) {
        if (o == null) return "";
        String s = o instanceof JSONObject || o instanceof JSONArray ? String.valueOf(o) : String.valueOf(o);
        if (s.length() > 160) return s.substring(0, 157) + "...";
        return s;
    }

    /**
     * v423：落盘改到专用后台线程，并且只保留一个待执行任务（合并突发）。
     * 原来用调用方 Looper + removeCallbacksAndMessages(null)，等于每次读属性都把
     * 「跨进程读 CallLog → 去重排序 → 回写」排到米家主线程上。
     */
    private static void scheduleFlush(Context ctx) {
        if (ctx == null) return;
        if (sFlushPending) return;          // 已排期：这一条会被下一次 flush 一并写入
        sFlushPending = true;
        final Context app = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        flushHandler().postDelayed(() -> flushNow(app), FLUSH_DELAY_MS);
    }

    private static Handler flushHandler() {
        Handler h = sFlushHandler;
        if (h != null) return h;
        synchronized (CallLog.class) {
            if (sFlushHandler == null) {
                HandlerThread t = new HandlerThread("mijia-calllog-flush", Process.THREAD_PRIORITY_BACKGROUND);
                t.start();
                sFlushHandler = new Handler(t.getLooper());
            }
            return sFlushHandler;
        }
    }

    private static void flushNow(Context ctx) {
        sFlushPending = false;
        long t0 = System.currentTimeMillis();
        try {
            // 多进程合并：米家主进程 / pushservice / 小爱进程各自持有一份内存流水，
            // 若各自整份覆盖写回，后写的会把别人的记录冲掉（真机日志里只剩 INJECT 就是这个原因）。
            // v573：只发「上次落盘之后的新记录」，由 Provider 侧去重合并 + 截断；
            // 没新记录就一次跨进程都不做（空闲时原来每 800ms 也要搬 200 条 JSON）。
            java.util.List<Entry> batch;
            JSONArray delta = new JSONArray();
            synchronized (sEntries) {
                if (sUnflushed.isEmpty()) return;
                batch = new java.util.ArrayList<>(sUnflushed);
                for (Entry e : batch) delta.put(e.toJson());
            }
            if (ConfigChannel.appendCallLog(ctx, delta.toString())) {
                synchronized (sEntries) {
                    sUnflushed.removeAll(batch);   // 只摘已经确认写进去的这批
                }
            } else {
                // Provider 追加不可用（老版本模块 / 被拦）：退回整份合并写回，宁可慢也不能丢
                String merged = mergeWithStored(ctx, snapshotJson());
                if (ConfigChannel.writeCallLog(ctx, merged)) {
                    synchronized (sEntries) {
                        sUnflushed.removeAll(batch);
                    }
                }
            }
        } catch (Throwable t) {
            Log.v("调用流水写回失败: " + t);
        } finally {
            long cost = System.currentTimeMillis() - t0;
            if (cost > 100L) Log.v("PERF calllog-flush " + cost + "ms");   // v423：慢盘留痕
        }
    }

    /** 把本进程流水与 Provider 里已有的流水按唯一键合并，新的在前，最多 CAP 条。 */
    private static String mergeWithStored(Context ctx, String mineJson) {
        try {
            java.util.LinkedHashMap<String, JSONObject> byKey = new java.util.LinkedHashMap<>();
            // 先放已有的（其它进程写的），再放本进程的；同键以本进程为准覆盖
            String stored = ConfigChannel.readCallLog(ctx);
            collect(byKey, stored);
            collect(byKey, mineJson);
            java.util.List<JSONObject> list = new java.util.ArrayList<>(byKey.values());
            java.util.Collections.sort(list, new java.util.Comparator<JSONObject>() {
                @Override
                public int compare(JSONObject a, JSONObject b) {
                    long ta = a.optLong("ts", 0), tb = b.optLong("ts", 0);
                    return tb > ta ? 1 : (tb < ta ? -1 : 0);
                }
            });
            JSONArray out = new JSONArray();
            int n = 0;
            for (JSONObject o : list) {
                if (n++ >= CAP) break;
                out.put(o);
            }
            return out.toString();
        } catch (Throwable t) {
            return mineJson;  // 合并失败就用本进程的，至少不丢
        }
    }

    private static void collect(java.util.Map<String, JSONObject> byKey, String json) {
        if (json == null || json.trim().isEmpty()) return;
        try {
            JSONArray arr = new JSONArray(json);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String k = o.optLong("ts", 0) + "|" + o.optString("op", "")
                        + "|" + o.optString("did", "") + "|" + o.optString("key", "")
                        + "|" + o.optString("in", "");
                byKey.put(k, o);
            }
        } catch (Throwable ignored) {
        }
    }
}

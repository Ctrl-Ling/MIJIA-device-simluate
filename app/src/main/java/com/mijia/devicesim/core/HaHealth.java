package com.mijia.devicesim.core;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * v534：HA 同步健康度 —— 从调用流水里读出「上次成功 / 连续失败几轮」，给设置面板常驻一行。
 *
 * <p>为什么要绕流水：轮询跑在米家进程（{@code HaBridge.pollThrottled}），
 * 而设置面板在模块进程，静态变量跨不过去；调用流水是两边都能读的现成通道，
 * 所以由米家进程按「状态翻转或 60s 一次」写一条 {@code note=ha-health} 的条目。
 *
 * <p>本类只做字符串 → 状态的纯计算，方便直接用 JVM 单测覆盖。
 */
public final class HaHealth {

    /** 识别本类条目用的流水 note。*/
    public static final String NOTE = "ha-health";

    private HaHealth() {
    }

    /** 一次健康度快照。 */
    public static final class Status {
        /** 流水里是否有过健康条目（没有 = 还没跑过同步）。*/
        public final boolean known;
        /** 最近一次是成功还是失败。*/
        public final boolean ok;
        /** 连续失败轮数（成功时为 0）。*/
        public final int streak;
        /** 距最近一次健康条目的毫秒数。*/
        public final long ageMs;
        /** 失败原因（HTTP 码 / 异常摘要）。*/
        public final String reason;

        Status(boolean known, boolean ok, int streak, long ageMs, String reason) {
            this.known = known;
            this.ok = ok;
            this.streak = streak;
            this.ageMs = ageMs;
            this.reason = reason == null ? "" : reason;
        }
    }

    /** 解析调用流水原文，取最新一条健康条目。读不懂就返回 unknown，不抛。 */
    public static Status read(long now, String rawLog) {
        if (rawLog == null || rawLog.trim().isEmpty()) return unknown();
        try {
            JSONArray arr = new JSONArray(rawLog);
            // 流水按新→旧存，但导出/合并后顺序不保证，所以取 ts 最大的一条，而不是第一条
            long bestTs = Long.MIN_VALUE;
            String bestOut = null;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null || !NOTE.equals(o.optString("note"))) continue;
                long ts = o.optLong("ts", 0L);
                if (ts >= bestTs) {
                    bestTs = ts;
                    bestOut = o.optString("out", "").trim();
                }
            }
            if (bestOut != null) {
                long age = Math.max(0L, now - bestTs);
                if (bestOut.startsWith("ok")) return new Status(true, true, 0, age, "");
                int streak = 0;
                String reason = "";
                String[] parts = bestOut.split(" ", 3);
                if (parts.length >= 2) {
                    try {
                        streak = Integer.parseInt(parts[1]);
                    } catch (Throwable ignored) {
                        streak = 1;
                    }
                }
                if (parts.length >= 3) reason = parts[2];
                return new Status(true, false, Math.max(1, streak), age, reason);
            }
        } catch (Throwable ignored) {
            // 流水损坏按「未知」处理，不让设置面板崩
        }
        return unknown();
    }

    /** 设置面板那一行的文案。 */
    public static String describe(Status st) {
        if (st == null || !st.known) {
            return "同步状态未知：还没跑过同步（点「测试连接」，或打开米家让它拉一次）";
        }
        if (st.ok) {
            // 成功条目 60 秒才记一次，写具体秒数会让人误以为「59 秒前就不算更新鲜」
            return "同步正常 · 最近一分钟内同步成功";
        }
        StringBuilder sb = new StringBuilder();
        sb.append("连续失败 ").append(st.streak).append(" 次 · 上次失败 ").append(ageText(st.ageMs));
        if (!st.reason.isEmpty()) sb.append("（").append(st.reason).append("）");
        return sb.toString();
    }

    /** 时长口语化：秒 / 分钟 / 小时 / 天。 */
    public static String ageText(long ms) {
        long s = ms / 1000L;
        if (s < 60) return Math.max(0L, s) + " 秒前";
        long m = s / 60L;
        if (m < 60) return m + " 分钟前";
        long h = m / 60L;
        if (h < 24) return h + " 小时前";
        return (h / 24L) + " 天前";
    }

    private static Status unknown() {
        return new Status(false, true, 0, 0L, "");
    }
}

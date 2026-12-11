/*
 * Author: WorkBuddy
 * Last Modified At: 2026-12-12
 */
package com.mijia.devicesim.core;

import java.text.SimpleDateFormat;
import java.util.Calendar;
import java.util.Date;
import java.util.Locale;

/**
 * v546：时间格式的唯一入口。
 *
 * <p>此前全仓 17 处 {@code new SimpleDateFormat(...)}、5 种 pattern 各写一遍，
 * 同一年份有的带年有的不带，秒有的显示有的不显示，语音页一屏里
 * 「14:03:22」和「12-12 14:03」并排放着，看着像两个系统。</p>
 *
 * <p>这里按用途分几档，不再随手拼 pattern：</p>
 * <ul>
 *   <li>{@link #dateTime} / {@link #dateTimeSec}：带年份的完整时间（详情、认证时间、抓取时间）；</li>
 *   <li>{@link #shortDateTime} / {@link #shortSec}：列表流水，同年省年份、跨年自动补上；</li>
 *   <li>{@link #clock}：当天的时刻（诊断日志）；</li>
 *   <li>{@link #stamp}：文件名用的紧凑格式。</li>
 * </ul>
 *
 * <p>SimpleDateFormat 不是线程安全的，所以每次现建（展示场景每次几十条，开销可忽略），
 * 不做静态缓存。</p>
 */
public final class TimeFmt {

    private TimeFmt() {
    }

    /** {@code 2026-12-12 08:05}：需要看年份的完整时间。*/
    public static String dateTime(long ms) {
        return fmt("yyyy-MM-dd HH:mm", ms);
    }

    /** {@code 2026-12-12 08:05:30}：完整时间带秒，用于抓取时间这类要精确到秒的记录。*/
    public static String dateTimeSec(long ms) {
        return fmt("yyyy-MM-dd HH:mm:ss", ms);
    }

    /** {@code 2026-12-12}：只要日期。*/
    public static String date(long ms) {
        return fmt("yyyy-MM-dd", ms);
    }

    /** 列表流水：同年 {@code 12-12 08:05}，跨年自动补成 {@code 2025-12-31 08:05}。*/
    public static String shortDateTime(long ms) {
        return fmt(sameYear(ms) ? "MM-dd HH:mm" : "yyyy-MM-dd HH:mm", ms);
    }

    /** 列表流水带秒：同年 {@code 12-12 08:05:30}，跨年补年份。*/
    public static String shortSec(long ms) {
        return fmt(sameYear(ms) ? "MM-dd HH:mm:ss" : "yyyy-MM-dd HH:mm:ss", ms);
    }

    /** 当天的时刻 {@code 08:05:30}（诊断日志、抓码记录）。*/
    public static String clock(long ms) {
        return fmt("HH:mm:ss", ms);
    }

    /** 文件名用的紧凑格式 {@code 20261212-0805}。*/
    public static String stamp(long ms) {
        return fmt("yyyyMMdd-HHmm", ms);
    }

    private static String fmt(String pattern, long ms) {
        return new SimpleDateFormat(pattern, Locale.ROOT).format(new Date(ms));
    }

    private static boolean sameYear(long ms) {
        Calendar now = Calendar.getInstance();
        Calendar then = Calendar.getInstance();
        then.setTimeInMillis(ms);
        return now.get(Calendar.YEAR) == then.get(Calendar.YEAR);
    }
}

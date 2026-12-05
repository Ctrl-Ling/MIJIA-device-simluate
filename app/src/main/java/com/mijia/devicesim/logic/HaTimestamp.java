/*
 * v422：HA 时间戳解析与权威判定（纯 Java，无 Android 依赖，可 JVM 单测）
 */
package com.mijia.devicesim.logic;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * HA state 的时间戳解析与「谁更新」判定。
 *
 * <p>v420/P1 曾把 attribute 规则误用 last_changed：灯保持 on 只改亮度时 last_changed 不动，
 * 导致 HA 侧改动被永久判为旧快照。这段判定抽到这里，由调用方按规则选字段后传入。
 */
public final class HaTimestamp {

    private HaTimestamp() {
    }

    /**
     * HA 时间字符串 → 毫秒；解析不出来返回 0（调用方退回值比较兜底）。
     * 依次尝试三种格式：带毫秒 / 不带小数 / 纯秒。微秒超过 3 位先截到毫秒。
     */
    public static long parse(String value) {
        if (value == null || value.isEmpty()) return 0L;
        String ms = value.replaceFirst("(\\.\\d{3})\\d*", "$1");
        SimpleDateFormat[] formats = {
                new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSSXXX", Locale.US),
                new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.US),
                new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US)
        };
        for (SimpleDateFormat f : formats) {
            try {
                f.setLenient(false);
                Date d = f.parse(ms);
                if (d != null) return d.getTime();
            } catch (Throwable ignored) {
            }
        }
        return 0L;
    }

    /** 规则读 attributes（brightness / temperature / fan_mode）看 last_updated，读 state 看 last_changed。*/
    public static String fieldFor(boolean attrBasedRule) {
        return attrBasedRule ? "last_updated" : "last_changed";
    }

    /** HA 时间戳明确早于本地写入（含 1s 时钟容差）= 命令前的旧快照。*/
    public static boolean olderThanWrite(long haMs, long localWriteMs) {
        return haMs > 0L && haMs < localWriteMs - 1000L;
    }

    /** 防抖牌超龄：无论有没有 HA 时间戳都必须撤，杜绝牌永挂。*/
    public static boolean expired(long createdAtMs, long nowMs, long maxAgeMs) {
        return nowMs - createdAtMs > maxAgeMs;
    }
}

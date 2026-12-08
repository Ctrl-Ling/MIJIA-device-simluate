/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-08 09:40:00 +08:00
 */
package com.mijia.devicesim.logic;

/**
 * 枚举型 on/off 规则的分发判定。
 *
 * <p>用于门锁这一类：HA 的服务不带参数（{@code lock.lock} / {@code lock.unlock}），
 * 状态却要靠 {@code enumMap} 双向对，所以「米家写了哪个值 → 该调 on 还是 off」
 * 只能由 enumMap 决定。约定沿用现有文档：<b>enumMap 第一条的 HA 值是「期望回写值」</b>，
 * 命中它走 {@code on}，其余走 {@code off}。
 *
 * <p>纯函数，方便 JVM 单测。
 */
public final class EnumOnOff {

    private EnumOnOff() {
    }

    /** enumMap 里第一条的 HA 值；空表返回空串。*/
    public static String firstHaOf(String map) {
        if (map == null || map.isEmpty()) return "";
        for (String pair : map.split(",")) {
            String[] kv = pair.split(":", 2);
            if (kv.length == 2 && !kv[1].trim().isEmpty()) return kv[1].trim();
        }
        return "";
    }

    /**
     * 选出要调用的服务。
     *
     * @return 空串表示没有可用服务（调用方跳过）；{@code off} 为空时退到 {@code on}。
     */
    public static String serviceOf(String map, String haValue, String on, String off) {
        String onS = on == null ? "" : on.trim();
        String offS = off == null ? "" : off.trim();
        if (onS.isEmpty()) return "";
        boolean hitFirst = haValue != null && haValue.trim().equalsIgnoreCase(firstHaOf(map));
        if (hitFirst) return onS;
        return offS.isEmpty() ? onS : offS;
    }
}

/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-18 21:05:00 +08:00
 */
package com.mijia.devicesim.logic;

/**
 * 宽松形状匹配（v628）：方法名还在、签名变了的时候，允许「插了几个参数」也挂上。
 *
 * <p>严格形状（{@code Shape.strictOf}）在签名不符时**直接放弃**。这个取舍在一般挂点上是对的
 * —— 短混淆名（{@code OooOOo0}、{@code OooO0o0}）会被不同类复用，按名硬挂容易挂错。
 * 但对离线防线是致命的：用户实际跑的是 11.10.623，我们只核对过 501/601，
 * 万一 623 给 {@code OooOOo0} 多加了一个参数，严格模式会「报 FAIL 但不挂」，
 * 卡片继续写「设备离线」，而体检页上还明晃晃写着防线没就位 —— 等于什么都没做。
 *
 * <p>放宽的是<b>参数</b>，不放宽<b>返回类型</b>：
 * <pre>
 *   1. 返回类型必须完全一致（{@code void} 就是 {@code void}，{@code View} 就是 {@code View}）
 *   2. 期望参数按顺序在实参里都能找到（允许实参中途插了新参数）
 *   3. 实参个数不得超过期望个数 + {@link #MAX_EXTRA_PARAMS}
 * </pre>
 *
 * <p>第 1 条挡掉了绝大部分误命中：这些短名在别的类上多是返回 {@code Unit}/{@code int}
 * 的同名方法，过不了返回类型这一关。第 3 条挡住「参数完全变了」的情况 ——
 * 那种已经不是插参数，是换了一个方法。
 *
 * <p>纯函数、零依赖，第 17 组单测盯着它。
 */
public final class ShapeLoose {

    /** 允许比期望多出的参数个数。 */
    public static final int MAX_EXTRA_PARAMS = 2;

    private ShapeLoose() {
    }

    /** 返回类型是否接受。{@code wantRet} 为 null 表示不看返回类型。 */
    public static boolean retMatches(String wantRet, String actualRet) {
        if (wantRet == null) return true;
        if (actualRet == null) return false;
        return wantRet.equals(actualRet) || "Object".equals(wantRet);
    }

    /**
     * 宽松匹配。
     *
     * @param wantRet      期望返回类型（简单名），null = 任意
     * @param wantParams   期望参数（简单名，null 元素 = 任意），null/空 = 无参
     * @param actualRet    实参方法返回类型（简单名）
     * @param actualParams 实参方法参数（简单名，Continuation 已归一成 "Continuation"）
     */
    public static boolean matches(String wantRet, String[] wantParams,
                                  String actualRet, String[] actualParams) {
        if (!retMatches(wantRet, actualRet)) return false;
        int want = wantParams == null ? 0 : wantParams.length;
        int got = actualParams == null ? 0 : actualParams.length;
        if (got > want + MAX_EXTRA_PARAMS) return false;
        int wi = 0;
        for (int gi = 0; gi < got && wi < want; gi++) {
            String w = wantParams[wi];
            if (w == null || w.equals(actualParams[gi])) wi++;
        }
        return wi == want;
    }

    /** 给体检页/日志用的一句话。 */
    public static String describe(String wantRet, String[] wantParams) {
        StringBuilder sb = new StringBuilder("(");
        if (wantParams != null) {
            for (int i = 0; i < wantParams.length; i++) {
                if (i > 0) sb.append(',');
                sb.append(wantParams[i] == null ? "*" : wantParams[i]);
            }
        }
        sb.append(')').append(wantRet == null ? "*" : wantRet);
        if (wantParams != null) sb.append(" ±").append(MAX_EXTRA_PARAMS);
        return sb.toString();
    }
}

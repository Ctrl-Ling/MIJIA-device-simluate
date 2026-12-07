/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-08 07:10:00 +08:00
 */
package com.mijia.devicesim.logic;

/**
 * 档位对齐的通用规则：**两端（最低档、最高档）先对齐，中间档位按数量均匀分布**。
 *
 * <p>这条规则不限于风速：米家灯的几档亮度、风扇/净化器/油烟机的风量档、
 * 音量档、开合度档，只要是「有序标量 + 档位数有限」的一对参数都适用；
 * 温度、湿度这类本身就是连续值的，走 1:1 或 numScale，不经过这里。
 *
 * <p>注意连续域下界的一个例外：0 在风速/亮度/音量里表示「关/停」，不是一个档位。
 * 这种参数用 {@code zeroIsOff=true}，最低档落到 1/N 处而不是 0，
 * 否则米家 1 挡会变成 HA 的「关风扇」。
 *
 * <p>纯函数、零依赖，CI 与 LogicSelfTest 都能直接跑。
 */
public final class GearMap {

    private GearMap() {
    }

    /**
     * 米家 n 档里的第 i 个（0-based）→ HA m 档里的第几个（0-based）。
     *
     * <p>端点对齐：i=0 必落到 0，i=n-1 必落到 m-1，中间按
     * {@code i*(m-1)/(n-1)} 四舍五入。8 档 ↔ 3 档 → 2/4/2；3 档 ↔ 3 档 → 一一对应。
     */
    public static int toDiscrete(int i, int n, int m) {
        if (n <= 1 || m <= 1) return 0;
        int idx = i;
        if (idx <= 0) return 0;
        if (idx >= n - 1) return m - 1;
        int out = (int) Math.round((double) idx * (m - 1) / (n - 1));
        if (out < 0) out = 0;
        return Math.min(out, m - 1);
    }

    /**
     * 米家 n 档里的第 i 个（0-based）→ 0-100 百分比。
     *
     * @param zeroIsOff 连续下界 0 是否表示「关/停」。为 true 时最低档取 1/N（7 档 → 14），
     *                  为 false 时严格端点对齐（7 档 → 0/17/33/50/67/83/100）
     */
    public static int toPercent(int i, int n, boolean zeroIsOff) {
        if (n <= 0) return 0;
        int idx = i;
        if (idx < 0) idx = 0;
        if (idx >= n) idx = n - 1;
        if (n == 1) return zeroIsOff ? 100 : 0;
        if (zeroIsOff) return (int) Math.round((idx + 1) * 100d / n);
        return (int) Math.round(idx * 100d / (n - 1));
    }

    /** 同上，落到任意连续区间 [min, max]（温度、湿度这类不是 0-100 的量）。*/
    public static double toRange(int i, int n, double min, double max, boolean zeroIsOff) {
        if (n <= 0) return min;
        int idx = i;
        if (idx < 0) idx = 0;
        if (idx >= n) idx = n - 1;
        if (n == 1) return zeroIsOff ? max : min;
        double base = zeroIsOff ? min + (max - min) / n : min;
        double span = zeroIsOff ? (max - min) * (n - 1) / n : max - min;
        double v = base + (n == 1 ? 0 : span * idx / (n - 1));
        return Math.min(max, Math.max(min, v));
    }
}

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
     * <p>两种情形分别处理，都保证「最低对最低、最高对最高」：
     * <ul>
     *   <li>米家档数 ≥ HA 档数：按比例切段，每个 HA 档至少分 1 个米家档，零头落靠后<br>
     *       8 档 ↔ 3 档 → 2/3/3；7 档 ↔ 3 档 → 2/2/3；5 档 ↔ 3 档 → 1/2/2</li>
     *   <li>米家档数 &lt; HA 档数：在 HA 槽位上等间距取点，步长恒定<br>
     *       3 档 ↔ 5 档 → 0/2/4；4 档 ↔ 5 档 → 0/1/3/4；2 档 ↔ 5 档 → 0/4</li>
     * </ul>
     *
     * <p>不用「i*(m-1)/(n-1) 四舍五入」那种写法：它会把 8 档 ↔ 3 档算成 2/4/2，
     * 中间档吃得太胖。切段法反过来保证「最少的那一档不会被压没」，
     * 也让 8 档 3 档落在 1-2 low / 3-5 medium / 6-8 high，跟手写配置一致。
     */
    public static int toDiscrete(int i, int n, int m) {
        if (n <= 0 || m <= 0) return 0;
        if (n <= 1 || m <= 1) return 0;
        int idx = i;
        if (idx < 0) idx = 0;
        if (idx >= n) idx = n - 1;
        if (n >= m) {
            // 米家档数不比 HA 少：按比例切段，保证每个 HA 档至少分到 1 个米家档，
            // 零头落在靠后的档位上（8 档对 3 档 → 2/3/3，7 档对 3 档 → 2/2/3）
            int picked = 0;
            for (int b = 1; b < m; b++) {
                int boundary = (int) Math.floor(n * (double) b / m);
                // 挡位比 HA 档位少时（例如 2 挡对 3 档），前面的边界算出来是 0，
                // 不能让 index=0 直接跳过第一档
                if (boundary <= 0) continue;
                if (idx >= boundary) picked = b;
            }
            return Math.min(picked, m - 1);
        }
        // 米家档数比 HA 少：切段会退化（3 档对 5 档会切出 0/3/4，中间两档白占），
        // 改成在 HA 的 m 个槽上等间距取点（3 档对 5 档 → 0/2/4，步长恒定为 2）
        return Math.max(0, Math.min(m - 1, (int) Math.round((double) idx * (m - 1) / (n - 1))));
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

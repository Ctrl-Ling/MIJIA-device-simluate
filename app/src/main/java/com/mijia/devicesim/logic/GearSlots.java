/*
 * v464：米家档位 → HA 百分比落点的分组（纯 Java，可 JVM 单测）
 */
package com.mijia.devicesim.logic;

import java.util.Arrays;


/**
 * 米家 n 个固定档位要落到 HA 的 k 个百分比值上时，谁跟谁算一档。
 *
 * <p>背景：HA 的 `fan_modes` 常常只给 0/20/40/60/80/100 这种 20 步进的值，
 * 而米家面板有 7、8 个档。档数比落点多的时候，硬按「最近值」折算会把两个米家档
 * 压到同一个百分比（1档 20、2档 20），回读再按最近反查就永远命靠前那档——
 * 米家界面上看就是「刚调到 2 档自己跳回 1 档」。
 *
 * <p>这里只回答「哪些档并进同一个落点」：同组里只保留第一个作为代表，
 * 其余档在 HA 侧不参与，于是一个百分比只认一个米家档，双向都不跳。
 */
public final class GearSlots {

    private GearSlots() {
    }

    /**
     * 每档落到第几组（0..k-1），单调不减。
     *
     * <p>档数不够分（n &lt;= k）时一一对应、首尾对齐（7 档 → 6 个落点会合并最低两档，
     * 不会去动最高档）；档数比落点多（n &gt; k）时按下界切段。
     */
    public static int[] groups(int n, int k) {
        int[] out = new int[n > 0 ? n : 0];
        if (out.length == 0) return out;
        if (k < 1) k = 1;
        if (n <= k) {
            if (n == 1) {
                out[0] = 0;
                return out;
            }
            for (int i = 0; i < n; i++) {
                out[i] = (int) Math.round((double) i * (k - 1) / (n - 1));
            }
            return out;
        }
        for (int i = 0; i < n; i++) {
            out[i] = (int) ((long) i * k / n);
        }
        return out;
    }

    /** 每组的代表下标（组内第一个）；没有档位落入的组是 -1。*/
    public static int[] representatives(int[] groups, int k) {
        int[] rep = new int[k > 0 ? k : 0];
        Arrays.fill(rep, -1);
        if (groups == null) return rep;
        for (int i = 0; i < groups.length; i++) {
            int g = groups[i];
            if (g >= 0 && g < rep.length && rep[g] < 0) rep[g] = i;
        }
        return rep;
    }
}

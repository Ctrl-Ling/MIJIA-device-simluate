/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-08 07:10:00 +08:00
 */
package com.mijia.devicesim.fan;

import com.mijia.devicesim.logic.GearMap;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * 「首尾对齐 + 中间均分」这条通用档位规则的用例。
 * 不限于风速：灯的亮度档、风扇/净化器/油烟机风量、音量档都走同一套。
 */
public class GearMapTest {

    @Test
    public void endpointsAlwaysMatch() {
        assertEquals(0, GearMap.toDiscrete(0, 8, 3));
        assertEquals(2, GearMap.toDiscrete(7, 8, 3));
        assertEquals(0, GearMap.toDiscrete(0, 100, 5));
        assertEquals(4, GearMap.toDiscrete(99, 100, 5));
        assertEquals(0, GearMap.toPercent(0, 7, false));
        assertEquals(100, GearMap.toPercent(6, 7, false));
        assertEquals(100, GearMap.toPercent(6, 7, true));
    }

    @Test
    public void middleSpreadEvenly_discrete() {
        // 8 档 ↔ 3 档：2/3/3（1-2 low / 3-5 medium / 6-8 high）
        int[] want = {0, 0, 1, 1, 1, 2, 2, 2};
        for (int i = 0; i < 8; i++) assertEquals("i=" + i, want[i], GearMap.toDiscrete(i, 8, 3));
        // 7 档 ↔ 3 档：2/2/3
        int[] want7 = {0, 0, 1, 1, 2, 2, 2};
        for (int i = 0; i < 7; i++) assertEquals("i=" + i, want7[i], GearMap.toDiscrete(i, 7, 3));
    }

    @Test
    public void fewerGearsThanSlots_spreadByEvenStep() {
        // 米家 3 档对 HA 5 档：切段会退化成 0/3/4，必须按等间距取 0/2/4
        assertEquals(0, GearMap.toDiscrete(0, 3, 5));
        assertEquals(2, GearMap.toDiscrete(1, 3, 5));
        assertEquals(4, GearMap.toDiscrete(2, 3, 5));
        // 4 档对 5 档
        assertEquals(0, GearMap.toDiscrete(0, 4, 5));
        assertEquals(4, GearMap.toDiscrete(3, 4, 5));
        // 2 档对 5 档：只能占两端
        assertEquals(0, GearMap.toDiscrete(0, 2, 5));
        assertEquals(4, GearMap.toDiscrete(1, 2, 5));
    }

    @Test
    public void moreGearsThanSlots_neverLeavesSlotEmpty() {
        // 3 档对 2 档：切段 2/1，HA 每个槽都有人
        assertEquals(0, GearMap.toDiscrete(0, 3, 2));
        assertEquals(1, GearMap.toDiscrete(1, 3, 2));
        assertEquals(1, GearMap.toDiscrete(2, 3, 2));
        // 5 档对 3 档：1/2/2（边界 floor(5/3)=1、floor(10/3)=3）
        assertEquals(0, GearMap.toDiscrete(0, 5, 3));
        assertEquals(1, GearMap.toDiscrete(1, 5, 3));
        assertEquals(1, GearMap.toDiscrete(2, 5, 3));
        assertEquals(2, GearMap.toDiscrete(3, 5, 3));
        assertEquals(2, GearMap.toDiscrete(4, 5, 3));
    }

    @Test
    public void sameCountIsIdentity() {
        for (int i = 0; i < 7; i++) assertEquals(i, GearMap.toDiscrete(i, 7, 7));
        for (int i = 0; i < 7; i++) assertEquals((int) Math.round(i * 100d / 6), GearMap.toPercent(i, 7, false));
    }

    @Test
    public void percentZeroIsOff_skipsZero() {
        // 风速 7 档：0% 是「停」，所以最低档落到 14%
        assertEquals(14, GearMap.toPercent(0, 7, true));
        assertEquals(29, GearMap.toPercent(1, 7, true));
        assertEquals(43, GearMap.toPercent(2, 7, true));
        assertEquals(57, GearMap.toPercent(3, 7, true));
        assertEquals(71, GearMap.toPercent(4, 7, true));
        assertEquals(86, GearMap.toPercent(5, 7, true));
        assertEquals(100, GearMap.toPercent(6, 7, true));
    }

    @Test
    public void percentStrictEndpoints_whenZeroIsValid() {
        // 湿度设定这种 0 是有效值的参数：严格 0/17/33/50/67/83/100
        assertEquals(0, GearMap.toPercent(0, 7, false));
        assertEquals(17, GearMap.toPercent(1, 7, false));
        assertEquals(50, GearMap.toPercent(3, 7, false));
        assertEquals(100, GearMap.toPercent(6, 7, false));
    }

    @Test
    public void rangeMapsIntoArbitrarySpan() {
        // 温度档这类不是 0-100 的连续量
        assertEquals(16d, GearMap.toRange(0, 5, 16, 30, false), 1e-9);
        assertEquals(30d, GearMap.toRange(4, 5, 16, 30, false), 1e-9);
        assertEquals(23d, GearMap.toRange(2, 5, 16, 30, false), 1e-9);
    }

    @Test
    public void endpointsAlwaysPinned_acrossAllCombos() {
        // 硬约束：不管两边档数怎么组合，最低档必须落最低槽、最高档必须落最高槽；
        // 且映射结果单调不减（中间只能往高处走，不能出现回退）
        for (int n = 2; n <= 12; n++) {
            for (int m = 2; m <= 12; m++) {
                assertEquals("n=" + n + " m=" + m, 0, GearMap.toDiscrete(0, n, m));
                assertEquals("n=" + n + " m=" + m, m - 1, GearMap.toDiscrete(n - 1, n, m));
                int prev = -1;
                for (int i = 0; i < n; i++) {
                    int cur = GearMap.toDiscrete(i, n, m);
                    assertTrue("n=" + n + " m=" + m + " i=" + i, cur >= prev);
                    prev = cur;
                }
            }
        }
    }

    @Test
    public void percentEndpointsPinned() {
        for (int n = 2; n <= 12; n++) {
            assertEquals("n=" + n, 0, GearMap.toPercent(0, n, false));
            assertEquals("n=" + n, 100, GearMap.toPercent(n - 1, n, false));
            // zeroIsOff 只抬高最低端，最高端永远 100
            assertEquals("n=" + n, 100, GearMap.toPercent(n - 1, n, true));
            assertTrue(GearMap.toPercent(0, n, true) > 0);
        }
    }

    @Test
    public void illegalArgsDoNotThrow() {
        assertEquals(0, GearMap.toDiscrete(-5, 8, 3));
        assertEquals(2, GearMap.toDiscrete(99, 8, 3));
        assertEquals(0, GearMap.toDiscrete(0, 1, 3));
        assertEquals(0, GearMap.toDiscrete(0, 8, 1));
        assertEquals(0, GearMap.toPercent(0, 0, false));
    }
}

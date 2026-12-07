/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-08 07:10:00 +08:00
 */
package com.mijia.devicesim.fan;

import com.mijia.devicesim.logic.GearMap;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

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
        // 8 档 ↔ 3 档：2/4/2
        int[] want = {0, 0, 1, 1, 1, 1, 2, 2};
        for (int i = 0; i < 8; i++) assertEquals("i=" + i, want[i], GearMap.toDiscrete(i, 8, 3));
        // 7 档 ↔ 3 档：2/3/2
        int[] want7 = {0, 0, 1, 1, 1, 2, 2};
        for (int i = 0; i < 7; i++) assertEquals("i=" + i, want7[i], GearMap.toDiscrete(i, 7, 3));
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
    public void illegalArgsDoNotThrow() {
        assertEquals(0, GearMap.toDiscrete(-5, 8, 3));
        assertEquals(2, GearMap.toDiscrete(99, 8, 3));
        assertEquals(0, GearMap.toDiscrete(0, 1, 3));
        assertEquals(0, GearMap.toDiscrete(0, 8, 1));
        assertEquals(0, GearMap.toPercent(0, 0, false));
    }
}

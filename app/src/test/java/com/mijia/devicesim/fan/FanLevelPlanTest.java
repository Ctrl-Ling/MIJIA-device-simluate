/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-07 21:50:00 +08:00
 */
package com.mijia.devicesim.fan;

import com.mijia.devicesim.logic.FanLevelPlan;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * 风速挡位分配的边界用例。
 *
 * <p>期望值取自手工编写、已在真机上跑通的那份 haMap：
 * {@code 3:2 enumMap = 0:auto,8:high,7:high,6:high,5:medium,4:medium,3:medium,2:low,1:low}。
 * 注意这个包不能放 logic 目录：CI 的 compileLogicTest 只编 logic 且 classpath 为空，
 * 带 junit 的测试放进去会直接 build failure。
 */
public class FanLevelPlanTest {

    @Test
    public void eightGearsThreeLevels_matchHandwrittenMap() {
        int[] want = {0, 0, 1, 1, 1, 2, 2, 2};   // 1-2 low, 3-5 medium, 6-8 high
        for (int i = 0; i < 8; i++) {
            assertEquals("gear " + (i + 1), want[i], FanLevelPlan.bucket(i, 8, 3));
        }
    }

    @Test
    public void threeGearsThreeLevels_oneToOne() {
        assertEquals(0, FanLevelPlan.bucket(0, 3, 3));
        assertEquals(1, FanLevelPlan.bucket(1, 3, 3));
        assertEquals(2, FanLevelPlan.bucket(2, 3, 3));
    }

    @Test
    public void twoGearsThreeLevels_firstAndLast() {
        // HA 只报 low/high 两档时，不能把两挡都判成 medium
        assertEquals(0, FanLevelPlan.bucket(0, 2, 3));
        assertEquals(2, FanLevelPlan.bucket(1, 2, 3));
    }

    @Test
    public void fourGearsFourLevels_oneToOne() {
        for (int i = 0; i < 4; i++) {
            assertEquals(i, FanLevelPlan.bucket(i, 4, 4));
        }
    }

    @Test
    public void fiveGearsThreeLevels_lowOneMidTwoHighTwo() {
        assertEquals(0, FanLevelPlan.bucket(0, 5, 3));
        assertEquals(1, FanLevelPlan.bucket(1, 5, 3));
        assertEquals(1, FanLevelPlan.bucket(2, 5, 3));
        assertEquals(2, FanLevelPlan.bucket(3, 5, 3));
        assertEquals(2, FanLevelPlan.bucket(4, 5, 3));
    }

    @Test
    public void outOfRangeAndIllegalArgs_doNotCrash() {
        assertEquals(0, FanLevelPlan.bucket(-3, 8, 3));
        assertEquals(2, FanLevelPlan.bucket(99, 8, 3));
        assertEquals(-1, FanLevelPlan.bucket(0, 0, 3));
        assertEquals(-1, FanLevelPlan.bucket(0, 8, 0));
    }

    @Test
    public void autoAndOff_areNotGears() {
        String[] ha = {"auto", "low", "medium", "high", "off"};
        String[] levels = FanLevelPlan.levels(ha);
        assertEquals(3, levels.length);
        assertEquals("low", levels[0]);
        assertEquals("medium", levels[1]);
        assertEquals("high", levels[2]);

        assertTrue(FanLevelPlan.isAutoOrOff("auto"));
        assertTrue(FanLevelPlan.isAutoOrOff("自动"));
        assertTrue(FanLevelPlan.isAutoOrOff("关"));
        assertTrue(FanLevelPlan.isAutoOrOff(""));
        assertFalse(FanLevelPlan.isAutoOrOff("低速"));
        // 中央空调 0 档是最低风（标签「静音」），不能当自动档丢掉，否则 8 档只剩 7 个点
        assertFalse(FanLevelPlan.isAutoSlot(0, "静音"));
        assertFalse(FanLevelPlan.isAutoSlot(0, "0档"));
        assertTrue(FanLevelPlan.isAutoSlot(0, ""));      // 标签为空时才按惯例当自动/关
        assertTrue(FanLevelPlan.isAutoSlot(0, "Auto"));
        assertTrue(FanLevelPlan.isAutoSlot(5, "关闭"));
        assertFalse(FanLevelPlan.isAutoSlot(1, "低速"));
    }
    @Test
    public void sevenGearsThreeLevels_lowTwoMidTwoHighThree() {
        // 7 档 3 档：边界 floor(7/3)=2、floor(14/3)=4 → 2/2/3。
        // 与 8 档的 2/3/3 同一套边界算法（8 档时命中手写配置：1-2 low / 3-5 medium / 6-8 high）
        int[] want = {0, 0, 1, 1, 2, 2, 2};
        for (int i = 0; i < 7; i++) {
            assertEquals("gear " + (i + 1), want[i], FanLevelPlan.bucket(i, 7, 3));
        }
    }
}

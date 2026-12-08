package com.mijia.devicesim.bridge;

import com.mijia.devicesim.logic.GearSlots;

import org.junit.Test;

import java.util.Arrays;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * v464：档数比 HA 百分比值多时谁跟谁合并。
 *
 * <p>合并方式不对就会出现「两个米家档一个百分比」，回读永远命靠前那档、
 * 面板自己跳档；这里钉住分组单调、首尾不丢、代表组取第一个。
 */
public class GearSlotsTest {

    @Test
    public void fitsExactlyWhenCountMatches() {
        assertArrayEquals(new int[]{0, 1, 2, 3, 4}, GearSlots.groups(5, 5));
    }

    @Test
    public void fewerGearsThanSlotsStretchesEvenly() {
        // 3 档放 6 个落点：0 / 3 / 5（首尾对齐，中间均分）
        assertArrayEquals(new int[]{0, 3, 5}, GearSlots.groups(3, 6));
    }

    @Test
    public void moreGearsThanSlotsMergesTheTail() {
        // 7 档放 5 个值 → 只有 5 组，最低两档并在一起，最高档不被吞
        int[] g = GearSlots.groups(7, 5);
        assertEquals(7, g.length);
        assertEquals(0, g[0]);
        assertEquals(4, g[6]);
        for (int i = 1; i < g.length; i++) {
            assertTrue("必须单调不减: i=" + i, g[i] >= g[i - 1]);
        }
        assertEquals(0, g[1]);   // 1 档和 2 档都落第一组，只有 1 档当代表
    }

    @Test
    public void representativesTakeFirstOfEachGroup() {
        int[] g = {0, 0, 1, 2, 2, 3};
        assertArrayEquals(new int[]{0, 2, 3, 5}, GearSlots.representatives(g, 4));
        // 空组给 -1
        assertEquals(-1, GearSlots.representatives(g, 6)[4]);
    }

    @Test
    public void degenerateInputsDoNotCrash() {
        assertEquals(0, GearSlots.groups(0, 3).length);
        assertArrayEquals(new int[]{0}, GearSlots.groups(1, 3));
        assertEquals(2, GearSlots.representatives(null, 2).length);
        assertArrayEquals(new int[]{-1, -1}, GearSlots.representatives(new int[0], 2));
        assertTrue(Arrays.equals(GearSlots.groups(4, 1), new int[]{0, 0, 0, 0}));
    }
}

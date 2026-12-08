package com.mijia.devicesim.bridge;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * v464/v465：剔除档位后重算落点。
 *
 * <p>面板只有 1-7 的空调，规格里却写着 8 Max档 —— 那一档默认忽略后，
 * 剩下的 7 档再塞进 HA 的 6 个百分比值，必然要合并一对；合并哪一对、
 * 合完还会不会互相跳，就是这里钉的东西。
 */
public class FanRefitTest {

    private static HaAutoMapper.Proposal proposal(List<HaAutoMapper.Slot> slots) {
        HaAutoMapper.Proposal p = new HaAutoMapper.Proposal("3:2", "climate.ac", "风速");
        p.round = true;
        p.percentCand.add("0");
        p.percentCand.add("20");
        p.percentCand.add("40");
        p.percentCand.add("60");
        p.percentCand.add("80");
        p.percentCand.add("100");
        p.slots.addAll(slots);
        return p;
    }

    private static HaAutoMapper.Slot slot(int mi, String label, String ha, boolean ignored) {
        HaAutoMapper.Slot s = new HaAutoMapper.Slot(mi, label);
        s.ha = ha;
        s.ignored = ignored;
        return s;
    }

    @Test
    public void maxGearIgnoredThenSevenGearsMergeOne() {
        List<HaAutoMapper.Slot> slots = new ArrayList<HaAutoMapper.Slot>();
        slots.add(slot(0, "自动", "", true));
        for (int i = 1; i <= 7; i++) {
            slots.add(slot(i, i + "档", String.valueOf(i * 10 + 10), false));
        }
        slots.add(slot(8, "Max档", "", true));   // 面板选不到，已默认忽略
        HaAutoMapper.Proposal p = proposal(slots);

        assertEquals(1, HaAutoMapper.refitPercent(p));
        // 合并在最低两档：2 档被并进 1 档的落点
        assertTrue(find(p, 2).ignored);
        assertFalse(find(p, 1).ignored);
        // 一个百分比只认一个米家档
        java.util.Set<String> used = new java.util.HashSet<String>();
        for (HaAutoMapper.Slot s : p.slots) {
            if (s.ignored || s.ha.isEmpty()) continue;
            assertTrue("落点重复: " + s.ha, used.add(s.ha));
        }
    }

    @Test
    public void untouchedTableKeepsGeneratedSlots() {
        List<HaAutoMapper.Slot> slots = new ArrayList<HaAutoMapper.Slot>();
        slots.add(slot(0, "自动", "", true));
        for (int i = 1; i <= 7; i++) {
            slots.add(slot(i, i + "档", String.valueOf(i * 10 + 10), false));
        }
        HaAutoMapper.Proposal p = proposal(slots);
        // 没剔除任何档 → 不动它，保持生成时的落点
        assertEquals(0, HaAutoMapper.refitPercent(p));
        assertFalse(find(p, 2).ignored);
    }

    private static HaAutoMapper.Slot find(HaAutoMapper.Proposal p, int mi) {
        for (HaAutoMapper.Slot s : p.slots) {
            if (s.mi == mi) return s;
        }
        throw new AssertionError("槽位不存在: " + mi);
    }
}

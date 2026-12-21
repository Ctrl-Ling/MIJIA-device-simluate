package com.mijia.devicesim.ui;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import com.mijia.devicesim.core.SimConfig;
import com.mijia.devicesim.core.SimDevice;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * v685：删除入口「要删的是哪几台」与「一台都没得删」的裁决。
 *
 * <p>要守住四件事：① 同一个 did 传两遍只算一台（否则从后往前删会连带删掉旁边那台）；
 * ② did 是空白时不做兜底匹配（空串会跟另一台空 did 相等，删的是别人）；
 * ③ 想找但确实找不到的台数单独数出来，这样「没得删」才能和「写盘失败」分开；
 * ④ 那句提示不叫失败、也不要求用户「下拉刷新后再删」（刷新后同样没有可删的对象）。</p>
 */
public class DeviceDeleteTargetsTest {

    private static SimDevice dev(String did, String name) {
        SimDevice d = new SimDevice();
        d.did = did;
        d.name = name;
        d.model = "xiaomi.airc.3rf1r1";
        return d;
    }

    private static SimConfig cfg(SimDevice... devices) {
        SimConfig c = new SimConfig();
        c.devices = new ArrayList<SimDevice>(Arrays.asList(devices));
        return c;
    }

    /** 按 deleteMany 的做法真删一遍（从后往前），用来证明「没有多删一台」。*/
    private static void removeAt(SimConfig c, DeviceActions.Targets t) {
        List<Integer> order = new ArrayList<Integer>(t.at);
        Collections.sort(order, Collections.reverseOrder());
        for (int i : order) c.devices.remove(i);
    }

    @Test
    public void 同一台传两遍只算一台_不会连带删掉旁边那台() {
        SimDevice a = dev("1", "客厅");
        SimDevice b = dev("2", "主卧");
        SimDevice c = dev("3", "次卧");
        SimConfig conf = cfg(a, b, c);

        // 同一个实例传两遍（勾选/墓碑里重复出现时的最坏情况）
        DeviceActions.Targets t = DeviceActions.resolve(conf, Arrays.asList(b, b));
        assertEquals("同一台只许算一次", 1, t.gone.size());
        assertEquals("下标只许一个", 1, t.at.size());
        assertEquals(0, t.absent);

        removeAt(conf, t);
        assertEquals("删完只剩两台", 2, conf.devices.size());
        assertTrue("客厅还在", conf.devices.contains(a));
        assertTrue("次卧还在（不许被连带删掉）", conf.devices.contains(c));
        assertFalse(conf.devices.contains(b));
    }

    @Test
    public void 同一个did的两个实例只算一台_且删的是清单里那一台() {
        SimDevice a = dev("1", "客厅");
        SimConfig conf = cfg(a);
        SimDevice stale = dev("1", "客厅（旧行）");

        DeviceActions.Targets t = DeviceActions.resolve(conf, Arrays.asList(stale, a));
        assertEquals(1, t.gone.size());
        assertSame("删的必须是当前配置里的那台实例", a, t.gone.get(0));
        assertEquals(0, t.absent);
    }

    @Test
    public void 空did不做兜底匹配_不许删掉另一台空did的设备() {
        SimDevice blank = dev("", "没有 did 的老配置");
        SimConfig conf = cfg(blank, dev("2", "主卧"));

        DeviceActions.Targets t = DeviceActions.resolve(conf, Collections.singletonList(dev("", "另一台空的")));
        assertTrue("空 did 认不出是哪一台，一台都不许删", t.none());
        assertEquals("要如实记成「不在清单里」", 1, t.absent);

        DeviceActions.Targets spaces = DeviceActions.resolve(conf, Collections.singletonList(dev("   ", "空白 did")));
        assertTrue(spaces.none());
        assertEquals(1, spaces.absent);
        assertEquals("原清单一个字都没动", 2, conf.devices.size());
    }

    @Test
    public void 全都不在清单里_回空且不在的台数照实记() {
        SimConfig conf = cfg(dev("1", "客厅"), dev("2", "主卧"));
        DeviceActions.Targets t = DeviceActions.resolve(conf,
                Arrays.asList(dev("8", "早删了"), dev("9", "也删了"), dev("7", "还删了")));
        assertTrue(t.none());
        assertEquals(3, t.absent);
        assertEquals(0, t.at.size());
        assertEquals("没得删就不许动清单", 2, conf.devices.size());
    }

    @Test
    public void 部分在_只删在的_不在的单独数() {
        SimDevice a = dev("1", "客厅");
        SimConfig conf = cfg(a, dev("2", "主卧"));

        DeviceActions.Targets t = DeviceActions.resolve(conf, Arrays.asList(a, dev("9", "早删了")));
        assertEquals(1, t.gone.size());
        assertEquals(1, t.absent);
        assertSame(a, t.gone.get(0));
    }

    @Test
    public void 闸门_空入参一律回空结果且不抛异常() {
        SimConfig conf = cfg(dev("1", "客厅"));

        assertTrue(DeviceActions.resolve(null, Arrays.asList(dev("1", "x"))).none());
        assertTrue(DeviceActions.resolve(conf, null).none());
        assertTrue(DeviceActions.resolve(conf, new ArrayList<SimDevice>()).none());

        SimConfig noList = new SimConfig();
        noList.devices = null;
        assertTrue(DeviceActions.resolve(noList, Arrays.asList(dev("1", "x"))).none());

        DeviceActions.Targets withNull = DeviceActions.resolve(conf, Arrays.asList((SimDevice) null, dev("1", "客厅")));
        assertEquals("null 入参不算一台", 1, withNull.gone.size());
        assertEquals(0, withNull.absent);
    }

    @Test
    public void 没得删的提示_不说失败也不要求下拉刷新再删一次() {
        String note = DeviceActions.alreadyGoneNote(3, 12);
        assertTrue("要交代勾了几台", note.contains("3"));
        assertTrue("要交代现在共几台", note.contains("12"));
        assertTrue("要告诉用户不用再删", note.contains("不用再删"));
        assertFalse("这不是失败", note.contains("失败"));
        assertFalse("不许让用户再做一遍", note.contains("刷新"));
        assertFalse("不许说是列表过期", note.contains("过期"));

        String zero = DeviceActions.alreadyGoneNote(0, -1);
        assertTrue("空值与负值不许漏成负数", zero.contains("0"));
        assertFalse(zero.contains("-1"));
    }
}

package com.mijia.devicesim.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

/**
 * v544：HA 映射总览的数据整理。
 *
 * <p>这个页面是「一眼看出谁没绑、谁绑重了」，所以最容易错的地方是：把坏条目也算成有效引用
 * （会让共用提醒误报）、把没绑的设备漏掉（用户以为都配好了）。每条用例盯这两点。</p>
 */
public class HaOverviewTest {

    private static SimDevice dev(String name, String room, String haMap) {
        SimDevice d = new SimDevice();
        d.name = name;
        d.roomName = room;
        if (haMap != null) d.extra.put("haMap", haMap);
        return d;
    }

    private static Summarized summarize(List<SimDevice> devices) {
        HaOverview.Summary s = HaOverview.build(devices);
        return new Summarized(s);
    }

    /** 断言辅助：Java 里到处 .devices.get(i) 太啰嗦。*/
    private static final class Summarized {
        final HaOverview.Summary s;

        Summarized(HaOverview.Summary s) {
            this.s = s;
        }

        HaOverview.DeviceRow row(int i) {
            return s.devices.get(i);
        }
    }

    @Test
    public void 正常条目解析出key实体与只读标记() {
        List<HaOverview.Entry> es = HaOverview.parse("[{\"key\":\"2:1\",\"entity\":\"sensor.temp\"},"
                + "{\"key\":\"5:3\",\"entity\":\"switch.power\",\"read\":\"false\"}]");
        assertEquals(2, es.size());
        assertEquals("2:1", es.get(0).key);
        assertEquals("sensor.temp", es.get(0).entity);
        assertFalse(es.get(0).readOnly);
        assertTrue(es.get(1).readOnly);
        assertFalse(es.get(0).broken);
    }

    @Test
    public void 坏条目结构判定() {
        assertTrue("key 不是两段数字", HaOverview.parse("[{\"key\":\"2\",\"entity\":\"sensor.a\"}]")
                .get(0).broken);
        assertTrue("key 是非数字", HaOverview.parse("[{\"key\":\"a:b\",\"entity\":\"sensor.a\"}]")
                .get(0).broken);
        assertTrue("实体不是 domain.object", HaOverview.parse("[{\"key\":\"2:1\",\"entity\":\"sensor\"}]")
                .get(0).broken);
        assertTrue("实体为空", HaOverview.parse("[{\"key\":\"2:1\",\"entity\":\"\"}]")
                .get(0).broken);
        assertFalse(HaOverview.parse("[{\"key\":\"2:1\",\"entity\":\"sensor.a\"}]").get(0).broken);
    }

    @Test
    public void 宽JSON解析失败当没配() {
        assertTrue(HaOverview.parse("{broken").isEmpty());
        assertTrue(HaOverview.parse("[]").isEmpty());
        assertTrue(HaOverview.parse("").isEmpty());
        assertTrue(HaOverview.parse(null).isEmpty());
    }

    @Test
    public void 没绑映射的设备也出现在总览里() {
        List<SimDevice> ds = new ArrayList<>();
        ds.add(dev("客厅空调", "客厅", "[{\"key\":\"2:1\",\"entity\":\"climate.kt\"}]"));
        ds.add(dev("主卧除醛仪", "主卧", null));
        HaOverview.Summary s = summarize(ds).s;
        assertEquals(2, s.devices.size());
        assertEquals(1, s.mapped);
        assertTrue(summarize(ds).row(0).mapped());
        assertFalse(summarize(ds).row(1).mapped());
        assertEquals("没绑的那台不该有 broken 计数", 0, summarize(ds).row(1).broken);
    }

    @Test
    public void 坏条目计入broken但不产生共用() {
        List<SimDevice> ds = new ArrayList<>();
        ds.add(dev("A", "客厅", "[{\"key\":\"\",\"entity\":\"sensor.temp\"}]"));
        ds.add(dev("B", "主卧", "[{\"key\":\"2:1\",\"entity\":\"sensor.temp\"}]"));
        HaOverview.Summary s = summarize(ds).s;
        assertEquals(1, s.broken);
        assertTrue("坏条目不算引用，所以只有一台有效引用", s.shared.isEmpty());
    }

    @Test
    public void 同一实体被两台绑上才算共用() {
        List<SimDevice> ds = new ArrayList<>();
        ds.add(dev("A", "客厅", "[{\"key\":\"2:1\",\"entity\":\"sensor.temp\"}]"));
        ds.add(dev("B", "主卧", "[{\"key\":\"2:1\",\"entity\":\"sensor.temp\"}]"));
        ds.add(dev("C", "书房", "[{\"key\":\"3:2\",\"entity\":\"sensor.hum\"}]"));
        HaOverview.Summary s = summarize(ds).s;
        assertEquals(1, s.shared.size());
        assertEquals("sensor.temp", s.shared.get(0).entity);
        assertEquals(2, s.shared.get(0).deviceNames.size());
    }

    @Test
    public void 三条统计口径() {
        List<SimDevice> ds = new ArrayList<>();
        ds.add(dev("A", "客厅", "[{\"key\":\"2:1\",\"entity\":\"sensor.a\"},"
                + "{\"key\":\"3:1\",\"entity\":\"sensor.b\"}]"));
        ds.add(dev("B", "主卧", "[{\"key\":\"x\",\"entity\":\"sensor.c\"}]"));
        HaOverview.Summary s = summarize(ds).s;
        assertEquals(2, s.mapped);
        assertEquals(3, s.entries);
        assertEquals(1, s.broken);
    }

    @Test
    public void 标题带房间() {
        HaOverview.DeviceRow row = summarize(single("客厅空调", "客厅", "[]")).row(0);
        assertEquals("客厅 · 客厅空调", row.title());
        HaOverview.DeviceRow noRoom = summarize(single("空调", "", "[]")).row(0);
        assertEquals("空调", noRoom.title());
    }

    @Test
    public void 老版单实体字段也能看见() {
        SimDevice old = dev("老设备", "客厅", null);
        old.extra.put("haEntityId", "sensor.legacy");
        HaOverview.Summary s = summarize(single(old)).s;
        assertEquals(1, s.devices.get(0).entries.size());
        assertEquals("sensor.legacy", s.devices.get(0).entries.get(0).entity);
        assertTrue("没有属性名，运行时按单实体回读，算结构待补",
                s.devices.get(0).entries.get(0).broken);
    }

    @Test
    public void 空设备表不抛() {
        HaOverview.Summary s = HaOverview.build(null);
        assertEquals(0, s.devices.size());
        assertEquals(0, s.shared.size());
        assertEquals(0, s.entries);
    }

    private static List<SimDevice> single(String name, String room, String map) {
        List<SimDevice> ds = new ArrayList<>();
        ds.add(dev(name, room, map));
        return ds;
    }

    private static List<SimDevice> single(SimDevice d) {
        List<SimDevice> ds = new ArrayList<>();
        ds.add(d);
        return ds;
    }
}

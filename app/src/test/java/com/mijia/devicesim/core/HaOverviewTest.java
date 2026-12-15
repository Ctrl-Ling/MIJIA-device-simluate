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
 *
 * <p>v546：字段名回归。haMap 条目里写的是 prop（HaAutoMapper 写入、HaBridge 读取都是这个），
 * 上一版总览读成 key，导致每条映射都被判成结构有问题；这里的用例直接用真实字段名，
 * 再改回去会立刻红。</p>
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
    public void 正常条目解析出属性实体与只读标记() {
        List<HaOverview.Entry> es = HaOverview.parse("[{\"prop\":\"2:1\",\"entity\":\"sensor.temp\"},"
                + "{\"prop\":\"5:3\",\"entity\":\"switch.power\",\"read\":\"false\"}]");
        assertEquals(2, es.size());
        assertEquals("2:1", es.get(0).prop);
        assertEquals("sensor.temp", es.get(0).entity);
        assertFalse(es.get(0).readOnly);
        assertTrue(es.get(1).readOnly);
        assertFalse(es.get(0).broken);
        assertEquals("健康条目不该带原因", "", es.get(0).issue);
    }

    /** 回归：真实 haMap 的字段名是 prop，带 attr/caseMap 的完整条目也要判健康。*/
    @Test
    public void 真实haMap字段名prop不被误判() {
        String real = "[{\"prop\":\"2:1\",\"entity\":\"climate.kt\",\"attr\":\"hvac_mode\","
                + "\"caseMap\":\"{\\\"auto\\\":\\\"0\\\"}\"}]";
        HaOverview.Entry e = HaOverview.parse(real).get(0);
        assertEquals("2:1", e.prop);
        assertFalse("这就是编辑页写出来的格式，不该再判结构有问题", e.broken);
    }

    @Test
    public void 坏条目结构判定() {
        assertTrue("缺 prop", HaOverview.parse("[{\"entity\":\"sensor.a\"}]").get(0).broken);
        assertEquals("缺 prop（米家属性 siid:piid）",
                HaOverview.parse("[{\"entity\":\"sensor.a\"}]").get(0).issue);
        assertTrue("实体不是 domain.object",
                HaOverview.parse("[{\"prop\":\"2:1\",\"entity\":\"sensor\"}]").get(0).broken);
        assertTrue("实体为空", HaOverview.parse("[{\"prop\":\"2:1\",\"entity\":\"\"}]").get(0).broken);
        assertTrue("实体带尾点", HaOverview.parse("[{\"prop\":\"2:1\",\"entity\":\"sensor.\"}]")
                .get(0).broken);
        assertFalse(HaOverview.parse("[{\"prop\":\"2:1\",\"entity\":\"sensor.a\"}]").get(0).broken);
    }

    @Test
    public void 同设备内重复prop判结构问题() {
        List<HaOverview.Entry> es = HaOverview.parse("[{\"prop\":\"2:1\",\"entity\":\"sensor.a\"},"
                + "{\"prop\":\"2:1\",\"entity\":\"sensor.b\"}]");
        assertFalse("第一条正常", es.get(0).broken);
        assertTrue("第二条重复映射只最后一条生效", es.get(1).broken);
        assertTrue("原因要说清重复", es.get(1).issue.contains("重复映射"));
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
        ds.add(dev("客厅空调", "客厅", "[{\"prop\":\"2:1\",\"entity\":\"climate.kt\"}]"));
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
        ds.add(dev("A", "客厅", "[{\"prop\":\"\",\"entity\":\"sensor.temp\"}]"));
        ds.add(dev("B", "主卧", "[{\"prop\":\"2:1\",\"entity\":\"sensor.temp\"}]"));
        HaOverview.Summary s = summarize(ds).s;
        assertEquals(1, s.broken);
        assertTrue("坏条目不算引用，所以只有一台有效引用", s.shared.isEmpty());
    }

    @Test
    public void 同一实体被两台绑上才算共用() {
        List<SimDevice> ds = new ArrayList<>();
        ds.add(dev("A", "客厅", "[{\"prop\":\"2:1\",\"entity\":\"sensor.temp\"}]"));
        ds.add(dev("B", "主卧", "[{\"prop\":\"2:1\",\"entity\":\"sensor.temp\"}]"));
        ds.add(dev("C", "书房", "[{\"prop\":\"3:2\",\"entity\":\"sensor.hum\"}]"));
        HaOverview.Summary s = summarize(ds).s;
        assertEquals(1, s.shared.size());
        assertEquals("sensor.temp", s.shared.get(0).entity);
        assertEquals(2, s.shared.get(0).deviceNames.size());
    }

    @Test
    public void 三条统计口径() {
        List<SimDevice> ds = new ArrayList<>();
        ds.add(dev("A", "客厅", "[{\"prop\":\"2:1\",\"entity\":\"sensor.a\"},"
                + "{\"prop\":\"3:1\",\"entity\":\"sensor.b\"}]"));
        ds.add(dev("B", "主卧", "[{\"entity\":\"sensor.c\"}]"));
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
    public void 搜索按设备名房间实体属性匹配() {
        List<SimDevice> ds = new ArrayList<>();
        ds.add(dev("客厅空调", "客厅", "[{\"prop\":\"2:1\",\"entity\":\"climate.kt\"}]"));
        ds.add(dev("主卧除醛仪", "主卧", "[{\"prop\":\"3:2\",\"entity\":\"sensor.pm25\"}]"));
        ds.add(dev("书房灯", "书房", null));
        HaOverview.Summary s = HaOverview.build(ds);
        assertEquals("设备名", 1, HaOverview.filter(s.devices, "空调").size());
        assertEquals("房间", 1, HaOverview.filter(s.devices, "主卧").size());
        assertEquals("实体", 1, HaOverview.filter(s.devices, "climate").size());
        assertEquals("属性", 1, HaOverview.filter(s.devices, "3:2").size());
        assertEquals("大小写不敏感", 1, HaOverview.filter(s.devices, "CLIMATE").size());
        assertEquals("空关键词原样返回", 3, HaOverview.filter(s.devices, "").size());
        assertEquals("null 关键词原样返回", 3, HaOverview.filter(s.devices, null).size());
        assertTrue("没有命中时返回空", HaOverview.filter(s.devices, "冰箱").isEmpty());
        assertTrue("空列表不抛", HaOverview.filter(null, "空调").isEmpty());
    }

    /** v547：筛选胶囊 —— 只看结构有问题 / 只看共用实体，可与关键词叠加。*/
    @Test
    public void 筛选胶囊按结构问题与共用实体过滤() {
        List<SimDevice> ds = new ArrayList<>();
        ds.add(dev("客厅灯", "客厅", "[{\"prop\":\"2:1\",\"entity\":\"light.kt\"}]"));
        ds.add(dev("卧室灯", "卧室", "[{\"prop\":\"2:1\",\"entity\":\"light.kt\"}]"));
        ds.add(dev("坏映射", "书房", "[{\"entity\":\"sensor.a\"}]"));
        HaOverview.Summary s = HaOverview.build(ds);

        assertEquals("全部", 3, HaOverview.filter(s.devices, "", HaOverview.MODE_ALL, s.shared).size());
        List<HaOverview.DeviceRow> broken = HaOverview.filter(
                s.devices, "", HaOverview.MODE_BROKEN, s.shared);
        assertEquals("只有一台坏映射", 1, broken.size());
        assertEquals("坏映射", broken.get(0).device.name);
        List<HaOverview.DeviceRow> shared = HaOverview.filter(
                s.devices, "", HaOverview.MODE_SHARED, s.shared);
        assertEquals("两台抢同一个实体", 2, shared.size());
        assertEquals("关键词和胶囊叠加",
                1, HaOverview.filter(s.devices, "卧室", HaOverview.MODE_SHARED, s.shared).size());
        assertEquals("坏映射没有共用实体，不该混进来",
                0, HaOverview.filter(s.devices, "书房", HaOverview.MODE_SHARED, s.shared).size());
        assertEquals("两参重载仍可用", 3, HaOverview.filter(s.devices, "").size());
        assertEquals("胶囊计数按设备台数", 1, HaOverview.brokenDevices(s.devices));
        assertEquals("空列表计数为 0", 0, HaOverview.brokenDevices(null));
    }

    /** v548：未绑定胶囊 —— 只列一条映射都没绑的设备。*/
    @Test
    public void 未绑定胶囊只列没映射的设备() {
        List<SimDevice> ds = new ArrayList<>();
        ds.add(dev("客厅灯", "客厅", "[{\"prop\":\"2:1\",\"entity\":\"light.kt\"}]"));
        ds.add(dev("还没配", "书房", null));
        HaOverview.Summary s = HaOverview.build(ds);
        List<HaOverview.DeviceRow> rows = HaOverview.filter(
                s.devices, "", HaOverview.MODE_UNMAPPED, s.shared);
        assertEquals(1, rows.size());
        assertEquals("还没配", rows.get(0).device.name);
        assertEquals(1, HaOverview.unmappedDevices(s.devices));
        assertEquals(0, HaOverview.unmappedDevices(null));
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

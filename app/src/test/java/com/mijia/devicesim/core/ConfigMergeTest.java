package com.mijia.devicesim.core;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * 夜间自查第 7 轮：保存前把页面这一台换进最新配置。
 *
 * <p>钉住三件事：①页面上的改动跟着这台一起进最新配置；②最新配置里别人的改动没被盖掉；
 * ③已被别处删掉的设备不会被重新塞回去。</p>
 */
public class ConfigMergeTest {

    private static SimDevice dev(String did, String name) {
        SimDevice d = new SimDevice();
        d.did = did;
        d.name = name;
        d.model = "xiaomi.airp.ua3";
        d.enabled = true;
        return d;
    }

    private static SimConfig cfg(SimDevice... ds) {
        SimConfig c = new SimConfig();
        for (SimDevice d : ds) c.devices.add(d);
        return c;
    }

    @Test
    public void 本页的改动跟着这台进最新配置() {
        SimConfig latest = cfg(dev("1", "主卧空调"), dev("2", "次卧空调"));
        SimDevice page = dev("1", "主卧空调（新名）");
        page.extra.put("haMap", "[{\"prop\":\"2:1\"}]");
        page.cardSize = 2;
        assertTrue(ConfigMerge.replaceDevice(latest, page));
        SimDevice got = latest.findByDid("1");
        assertSame(page, got);                      // 就是本页这一份，不是重新构造的
        assertEquals("主卧空调（新名）", got.name);
        assertEquals("[{\"prop\":\"2:1\"}]", got.extra.get("haMap"));
        assertEquals(2, got.cardSize);              // 用户显式档位跟着走，没被默认值顶掉
        assertEquals(2, latest.size());             // 台数不变，没多也没少
    }

    @Test
    public void 最新配置里别人的改动没被盖掉() {
        SimConfig latest = cfg(dev("1", "源"), dev("2", "甲"), dev("3", "乙"));
        // 复制映射刚落盘：2、3 号在最新配置里有映射
        latest.findByDid("2").extra.put("haMap", "[{\"prop\":\"2:1\",\"entity\":\"climate.a\"}]");
        latest.findByDid("3").extra.put("haMap", "[{\"prop\":\"2:1\",\"entity\":\"climate.b\"}]");
        // 本页这本旧账里 2、3 号还是空的（页面对象一直是这次复制前那份）
        SimConfig pageCfg = cfg(dev("1", "源"), dev("2", "甲"), dev("3", "乙"));
        assertTrue(ConfigMerge.replaceDevice(latest, pageCfg.findByDid("1")));
        assertEquals("[{\"prop\":\"2:1\",\"entity\":\"climate.a\"}]",
                latest.findByDid("2").extra.get("haMap"));
        assertEquals("[{\"prop\":\"2:1\",\"entity\":\"climate.b\"}]",
                latest.findByDid("3").extra.get("haMap"));
    }

    @Test
    public void 换完索引要作废() {
        SimConfig latest = cfg(dev("1", "旧"), dev("2", "甲"));
        assertSame(latest.devices.get(0), latest.findByDid("1"));   // 先把 did 索引建起来
        SimDevice page = dev("1", "新");
        assertTrue(ConfigMerge.replaceDevice(latest, page));
        assertSame(page, latest.findByDid("1"));                    // 不作废就会继续返回被换下那台
    }

    @Test
    public void 已删除的设备不重新塞回去() {
        SimConfig latest = cfg(dev("2", "甲"));
        SimDevice page = dev("1", "主卧空调");
        assertFalse(ConfigMerge.replaceDevice(latest, page));
        assertEquals(1, latest.size());
        assertNull(latest.findByDid("1"));
    }

    @Test
    public void 空输入一律不换() {
        assertFalse(ConfigMerge.replaceDevice(null, dev("1", "甲")));
        assertFalse(ConfigMerge.replaceDevice(cfg(dev("1", "甲")), null));
        SimDevice noDid = dev("  ", "甲");
        SimConfig latest = cfg(dev("1", "甲"));
        assertFalse(ConfigMerge.replaceDevice(latest, noDid));
        assertEquals(1, latest.size());
    }

    @Test
    public void did两侧空白不影响命中() {
        SimConfig latest = cfg(dev(" 1 ", "甲"));
        SimDevice page = dev("1", "甲（改）");
        assertTrue(ConfigMerge.replaceDevice(latest, page));
        assertSame(page, latest.devices.get(0));
    }

    @Test
    public void 映射原文逐条一致() {
        // 复制出去的原文要原样留在配置里：换人写进去的是同一份字符串
        String raw = "[{\"prop\":\"2:1\",\"entity\":\"switch.kt\"},"
                + "{\"prop\":\"3:1\",\"entity\":\"sensor.t\"}]";
        SimConfig latest = cfg(dev("1", "源"));
        SimDevice page = dev("1", "源");
        page.extra.put("haMap", raw);
        assertTrue(ConfigMerge.replaceDevice(latest, page));
        assertEquals(raw, latest.devices.get(0).extra.get("haMap"));
    }
}

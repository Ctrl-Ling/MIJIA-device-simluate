package com.mijia.devicesim.core;

import org.junit.Test;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * 夜间自查第 2 轮：haMap 写入闸门。
 *
 * <p>核心断言只有一条：<b>空串永远走不到</b> {@code HaBridge.setHaMap}。
 * haMap 是整份替换，写空就等于把这台设备已有的映射清掉，而且不会报错。</p>
 */
public class HaMapWritesTest {

    private static Map<String, String> m(String... kv) {
        Map<String, String> out = new LinkedHashMap<String, String>();
        for (int i = 0; i + 1 < kv.length; i += 2) out.put(kv[i], kv[i + 1]);
        return out;
    }

    @Test
    public void 空值判定() {
        assertFalse(HaMapWrites.usable(null));
        assertFalse(HaMapWrites.usable(""));
        assertFalse(HaMapWrites.usable("   "));
        assertFalse(HaMapWrites.usable("\n\t"));
        assertTrue(HaMapWrites.usable("[{\"prop\":\"2:1\",\"entity\":\"switch.kt\"}]"));
    }

    @Test
    public void 空串与空did被剔除() {
        Map<String, String> in = m(
                "1", "",
                "2", "   ",
                "", "[{\"prop\":\"2:1\"}]",
                "3", "[{\"prop\":\"2:1\"}]");
        Map<String, String> out = HaMapWrites.sanitize(in);
        assertEquals(1, out.size());
        assertTrue(out.containsKey("3"));
    }

    @Test
    public void 正常值原样保留_并按did去空白() {
        String json = "[{\"prop\":\"2:1\",\"entity\":\"switch.kt\",\"on\":\"switch.turn_on\"}]";
        Map<String, String> out = HaMapWrites.sanitize(m(" 948174 ", " " + json + " "));
        assertEquals(1, out.size());
        assertEquals(json, out.get("948174"));
    }

    @Test
    public void 空输入返回空_不返回null() {
        assertEquals(0, HaMapWrites.sanitize(null).size());
        assertEquals(0, HaMapWrites.sanitize(m()).size());
    }

    @Test
    public void 去空白后同did只留第一条() {
        // Map 本身不允许同键，这里用「差一个空白的两个 did」模拟同一台被写了两次
        Map<String, String> out = HaMapWrites.sanitize(m(
                "9", "[{\"prop\":\"2:1\",\"entity\":\"a\"}]",
                " 9 ", "[{\"prop\":\"2:1\",\"entity\":\"b\"}]"));
        assertEquals(1, out.size());
        assertTrue(out.get("9").contains("\"a\""));
    }
}

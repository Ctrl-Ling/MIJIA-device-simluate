package com.mijia.devicesim.core;

import org.junit.Test;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.Assert.assertEquals;

/**
 * 夜间自查第 4 轮：撤销的台数由回读证明。
 *
 * <p>旧写法拿快照条数当结果 —— 设备没了、只写进去一半，都照样报「已撤销 N 台」。
 * 这里钉住三件事：读不到也算没还原、内容不同不算还原、键序/空白不同仍算还原（语义比较）。</p>
 */
public class HaMapRestoreTest {

    private static Map<String, String> m(String... kv) {
        Map<String, String> out = new LinkedHashMap<String, String>();
        for (int i = 0; i + 1 < kv.length; i += 2) out.put(kv[i], kv[i + 1]);
        return out;
    }

    @Test
    public void 全部读回一致才报全量() {
        String a = "[{\"prop\":\"2:1\",\"entity\":\"switch.kt\",\"on\":\"switch.turn_on\"}]";
        String b = "[{\"prop\":\"2:4\",\"entity\":\"climate.zw\"}]";
        assertEquals(2, HaMapRestore.confirmed(m("1", a, "2", b), m("1", a, "2", b)));
    }

    @Test
    public void 读不到的设备不算还原() {
        String a = "[{\"prop\":\"2:1\",\"entity\":\"switch.kt\"}]";
        assertEquals(1, HaMapRestore.confirmed(m("1", a, "2", a), m("1", a)));
    }

    @Test
    public void 内容不同不算还原() {
        String a = "[{\"prop\":\"2:1\",\"entity\":\"switch.kt\"}]";
        String other = "[{\"prop\":\"2:1\",\"entity\":\"switch.wo\"}]";
        assertEquals(0, HaMapRestore.confirmed(m("1", a), m("1", other)));
    }

    @Test
    public void 键序与空白不同仍算还原() {
        String snap = "[{\"prop\":\"2:1\",\"entity\":\"switch.kt\",\"on\":\"switch.turn_on\"}]";
        String back = "[ { \"on\":\"switch.turn_on\", \"entity\":\"switch.kt\", \"prop\":\"2:1\" } ]";
        assertEquals(1, HaMapRestore.confirmed(m("1", snap), m("1", back)));
    }

    @Test
    public void 空快照或空回读都报零() {
        String a = "[{\"prop\":\"2:1\",\"entity\":\"switch.kt\"}]";
        assertEquals(0, HaMapRestore.confirmed(null, m("1", a)));
        assertEquals(0, HaMapRestore.confirmed(m(), m("1", a)));
        assertEquals(0, HaMapRestore.confirmed(m("1", a), null));
    }

    @Test
    public void 原来就没有映射的设备_撤销后为空也算还原() {
        assertEquals(1, HaMapRestore.confirmed(m("1", ""), m("1", "  ")));
    }
}

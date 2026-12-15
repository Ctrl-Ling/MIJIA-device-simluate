/*
 * Author: WorkBuddy
 * Last Modified At: 2026-12-11 14:20:00 +08:00
 */
package com.mijia.devicesim.core;

import org.junit.Test;

import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * v532：haMap 引用解析的用例。
 *
 * <p>体检靠它判断「哪些实体该在 HA 里」——少解析一个引用点，就会漏报一个失联实体；
 * 多解析一个（把服务名当实体），就会凭空多报一条 WARN。两种都在这组用例里钉住。
 */
public class HaMapRefsTest {

    @Test
    public void 空值与非数组都不算引用() {
        assertTrue(HaMapRefs.of(null).isEmpty());
        assertTrue(HaMapRefs.of("  ").isEmpty());
        assertTrue(HaMapRefs.of("{}").isEmpty());
        assertTrue(HaMapRefs.of("坏的 json").isEmpty());
    }

    @Test
    public void 普通规则只取_entity() {
        List<String> ids = HaMapRefs.of(
                "[{\"prop\":\"2:1\",\"entity\":\"light.desk\",\"on\":\"light.turn_on\"}]");
        assertEquals(Arrays.asList("light.desk"), ids);
    }

    @Test
    public void caseMap_里的每个开关也算引用() {
        List<String> ids = HaMapRefs.of("[{\"prop\":\"2:3\",\"entity\":\"switch.master\","
                + "\"caseMap\":\"3=switch.sleep|switch.turn_on,5=switch.baby,0=switch.smart\"}]");
        // 主实体 + 三个 case 实体，按出现顺序去重
        assertEquals(Arrays.asList("switch.master", "switch.sleep", "switch.baby", "switch.smart"), ids);
        assertEquals(4, ids.size());
    }

    @Test
    public void 同一实体重复出现只留一条() {
        List<String> ids = HaMapRefs.of("[{\"prop\":\"2:1\",\"entity\":\"light.desk\"},"
                + "{\"prop\":\"2:2\",\"entity\":\"light.desk\"}]");
        assertEquals(Arrays.asList("light.desk"), ids);
    }

    @Test
    public void 缺_entity_或坏项不影响其它项() {
        List<String> ids = HaMapRefs.of("[{\"prop\":\"2:1\"},null,"
                + "{\"prop\":\"2:2\",\"entity\":\"sensor.temp\"}]");
        assertEquals(Arrays.asList("sensor.temp"), ids);
    }

    @Test
    public void 没有_haMap_的老配置回落到单映射字段() {
        SimDevice d = new SimDevice();
        d.extra.put(HaMapRefs.K_LEGACY_ENTITY, " fan.living ");
        assertEquals(Arrays.asList("fan.living"), HaMapRefs.ofDevice(d));
    }

    @Test
    public void 有_haMap_时单映射字段不重复计入() {
        SimDevice d = new SimDevice();
        d.extra.put("haMap", "[{\"prop\":\"2:1\",\"entity\":\"light.desk\"}]");
        d.extra.put(HaMapRefs.K_LEGACY_ENTITY, "light.desk");
        assertEquals(Arrays.asList("light.desk"), HaMapRefs.ofDevice(d));
    }

    @Test
    public void 空设备与无映射返回空() {
        assertTrue(HaMapRefs.ofDevice(null).isEmpty());
        assertTrue(HaMapRefs.ofDevice(new SimDevice()).isEmpty());
    }
}

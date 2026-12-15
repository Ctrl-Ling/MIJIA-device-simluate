package com.mijia.devicesim.core;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/** v535：一个 HA 实体被多台设备映射时的占用索引与提醒文案。 */
public class HaEntityOwnersTest {

    private static SimDevice dev(String did, String name, String haMap) {
        SimDevice d = new SimDevice();
        d.did = did;
        d.name = name;
        HaBridgeStub.setMap(d, haMap);
        return d;
    }

    private static List<SimDevice> list(SimDevice... ds) {
        return new ArrayList<>(Arrays.asList(ds));
    }

    @Test
    public void indexSkipsSelfAndCollectsOwners() {
        List<SimDevice> all = list(
                dev("100", "客厅除湿机", "[{\"prop\":\"2:1\",\"entity\":\"switch.fan\"}]"),
                dev("200", "阳台除湿机", "[{\"prop\":\"2:1\",\"entity\":\"switch.fan\"}]"),
                dev("300", "卧室加湿器", "[{\"prop\":\"2:1\",\"entity\":\"switch.mist\"}]"));

        Map<String, List<String>> idx = HaEntityOwners.index(all, "200");

        assertEquals(1, idx.get("switch.fan").size());
        assertEquals("客厅除湿机", idx.get("switch.fan").get(0));
        assertEquals(1, idx.get("switch.mist").size());
    }

    @Test
    public void emptyMapDevicesAreIgnored() {
        List<SimDevice> all = list(dev("100", "有映射", "[{\"entity\":\"switch.a\"}]"),
                dev("200", "没映射", ""));
        Map<String, List<String>> idx = HaEntityOwners.index(all, "200");
        assertEquals(1, idx.size());
    }

    @Test
    public void sharedReturnsEntitiesInMapOrder() {
        Map<String, List<String>> idx = HaEntityOwners.index(
                list(dev("100", "A", "[{\"entity\":\"sensor.t\"},{\"entity\":\"switch.f\"}]")), "999");
        List<String> shared = HaEntityOwners.shared(
                "[{\"entity\":\"switch.f\"},{\"entity\":\"sensor.t\"},{\"entity\":\"light.x\"}]", idx);
        assertEquals(2, shared.size());
        assertEquals("switch.f", shared.get(0));
        assertEquals("sensor.t", shared.get(1));
    }

    @Test
    public void hintEmptyWhenNothingShared() {
        Map<String, List<String>> idx = HaEntityOwners.index(
                list(dev("100", "A", "[{\"entity\":\"switch.a\"}]")), "999");
        assertEquals("", HaEntityOwners.hint(idx, Arrays.asList("light.b")));
        assertEquals("", HaEntityOwners.hint(idx, new ArrayList<String>()));
    }

    @Test
    public void hintListsOwnersAndCapsAtThree() {
        Map<String, List<String>> idx = HaEntityOwners.index(list(
                dev("1", "A", "[{\"entity\":\"sensor.e1\"},{\"entity\":\"sensor.e2\"},"
                        + "{\"entity\":\"sensor.e3\"},{\"entity\":\"sensor.e4\"}]"),
                dev("2", "B", "[{\"entity\":\"sensor.e4\"}]")), "999");
        String text = HaEntityOwners.hint(idx, Arrays.asList("sensor.e1", "sensor.e2", "sensor.e3", "sensor.e4"));
        assertTrue(text.startsWith("提醒：sensor.e1 已被「A」映射"));
        assertTrue(text.contains("等 4 个实体"));
        assertTrue(text.contains("互相带动"));

        String single = HaEntityOwners.hint(idx, Arrays.asList("sensor.e4"));
        assertTrue(single.contains("「A」、「B」"));
    }

    @Test
    public void ownersTextJoinsWithEnumerationComma() {
        assertEquals("「A」、「B」映射", HaEntityOwners.ownersText(Arrays.asList("A", "B")));
    }

    /** 直接写 dev.extra 里那份 haMap，避免测试依赖 HaBridge 的 Android 侧静态状态。 */
    static final class HaBridgeStub {
        static void setMap(SimDevice d, String json) {
            if (d.extra == null) d.extra = new java.util.LinkedHashMap<>();
            if (json == null || json.trim().isEmpty()) d.extra.remove("haMap");
            else d.extra.put("haMap", json);
        }
    }
}

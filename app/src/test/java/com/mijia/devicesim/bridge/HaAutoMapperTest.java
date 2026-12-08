package com.mijia.devicesim.bridge;

import com.mijia.devicesim.core.MiotSpec;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * 映射器是「一键生成 haMap」的全部逻辑，出错的表现是设备下发到错档位/错模式，
 * 而且错得很安静（面板照常显示）。这里把几条最容易改坏的语义钉住：
 * 空调开关的 off 反查、模式中英文同义归一、7 挡风速的分桶、merge 的替换与删除语义。
 */
public class HaAutoMapperTest {

    /** 一台形态接近真机的空调 spec：5 个属性，风速 0=自动 + 1..7 数值区间。 */
    private static MiotSpec aircon() throws Exception {
        String spec = "{\"type\":\"urn:miot-spec-v2:device:air-conditioner:0000A004:demo:1\","
                + "\"model\":\"demo.aircon\",\"description\":\"测试空调\",\"services\":[{"
                + "\"iid\":2,\"type\":\"urn:miot-spec-v2:service:air-conditioner:0000780A:demo:1\","
                + "\"description\":\"空调\",\"properties\":["
                + "{\"iid\":1,\"type\":\"urn:miot-spec-v2:property:on:00000006:demo:1\",\"description\":\"开关\","
                + "\"format\":\"bool\",\"access\":[\"read\",\"write\",\"notify\"]},"
                + "{\"iid\":2,\"type\":\"urn:miot-spec-v2:property:mode:00000008:demo:1\",\"description\":\"模式\","
                + "\"format\":\"uint8\",\"access\":[\"read\",\"write\",\"notify\"],\"value-list\":["
                + "{\"value\":0,\"description\":\"关\"},{\"value\":1,\"description\":\"自动\"},"
                + "{\"value\":2,\"description\":\"制冷\"},{\"value\":4,\"description\":\"制热\"},"
                + "{\"value\":5,\"description\":\"送风\"},{\"value\":6,\"description\":\"除湿\"}]},"
                + "{\"iid\":3,\"type\":\"urn:miot-spec-v2:property:target-temperature:00000021:demo:1\","
                + "\"description\":\"设定温度\",\"format\":\"float\",\"access\":[\"read\",\"write\"],"
                + "\"value-range\":[16.0,32.0,1.0],\"unit\":\"celsius\"},"
                + "{\"iid\":4,\"type\":\"urn:miot-spec-v2:property:fan-level:00000016:demo:1\","
                + "\"description\":\"风速\",\"format\":\"uint8\",\"access\":[\"read\",\"write\"],"
                + "\"value-list\":[{\"value\":0,\"description\":\"自动\"}],\"value-range\":[1.0,7.0,1.0]},"
                + "{\"iid\":5,\"type\":\"urn:miot-spec-v2:property:swing:0000000F:demo:1\","
                + "\"description\":\"摆风\",\"format\":\"uint8\",\"access\":[\"read\",\"write\"],"
                + "\"value-list\":[{\"value\":0,\"description\":\"关\"},{\"value\":1,\"description\":\"开\"}]}"
                + "]}]}";
        return new MiotSpec(new JSONObject(spec));
    }

    private static HaEntity climate(String... modes) throws Exception {
        JSONObject a = new JSONObject();
        if (modes.length > 0) {
            JSONArray arr = new JSONArray();
            for (String m : modes) arr.put(m);
            a.put("hvac_modes", arr);
        }
        JSONArray fan = new JSONArray();
        for (String f : new String[]{"low", "medium", "high"}) fan.put(f);
        a.put("fan_modes", fan);
        a.put("temperature", 26);
        return new HaEntity("climate.demo_ac", "客厅空调", "cool", a);
    }

    private static HaAutoMapper.Proposal find(List<HaAutoMapper.Proposal> list, String title) {
        for (HaAutoMapper.Proposal p : list) if (title.equals(p.title)) return p;
        return null;
    }

    private static HaAutoMapper.Slot slotOf(HaAutoMapper.Proposal p, int mi) {
        for (HaAutoMapper.Slot s : p.slots) if (s.mi == mi) return s;
        return null;
    }

    /** 空调主状态是 cool/heat 这种模式名，米家开关只有 0/1：非 off 的模式必须全反查成 1，off 只能给 0。 */
    @Test
    public void powerEnumMapMapsEveryNonOffModeToOne() throws Exception {
        List<HaAutoMapper.Proposal> ps = HaAutoMapper.propose(aircon(),
                climate("off", "cool", "heat", "auto", "dry", "fan_only"));
        HaAutoMapper.Proposal power = find(ps, "开关");
        assertNotNull(power);
        assertTrue(power.enumMap.startsWith("0:off,0:false,1:true"));
        for (String m : Arrays.asList("cool", "heat", "auto", "dry", "fan_only")) {
            assertTrue("缺 " + m + " 的反查：" + power.enumMap, power.enumMap.contains("1:" + m));
        }
        assertFalse(power.enumMap.contains("1:off"));
    }

    /** 实体没带 hvac_modes 时不能只生成 0:off：要用 HA 的通用模式值兜底，否则开机就下发不出去。 */
    @Test
    public void powerEnumMapFallsBackWhenHvacModesMissing() throws Exception {
        HaAutoMapper.Proposal power = find(HaAutoMapper.propose(aircon(), climate()), "开关");
        assertNotNull(power);
        for (String m : Arrays.asList("cool", "heat", "auto", "dry", "fan_only", "heat_cool")) {
            assertTrue(power.enumMap.contains("1:" + m));
        }
    }

    /** spec 的 value-list 是中文（制冷/送风/除湿），HA 是英文：必须靠同义词表自动对上，否则全落「需确认」。 */
    @Test
    public void modeSlotsMatchChineseMijiaAgainstEnglishHa() throws Exception {
        HaAutoMapper.Proposal mode = find(HaAutoMapper.propose(aircon(),
                climate("off", "cool", "heat", "auto", "dry", "fan_only")), "模式");
        assertNotNull(mode);
        assertEquals("cool", slotOf(mode, 2).ha);
        assertEquals("heat", slotOf(mode, 4).ha);
        assertEquals("fan_only", slotOf(mode, 5).ha);
        assertEquals("dry", slotOf(mode, 6).ha);
        assertEquals("auto", slotOf(mode, 1).ha);
    }

    /** 7 挡风速 + 3 个 HA 档位：相邻挡位必须落到同一桶，且不能有挡位漏掉（漏了就下发时被丢弃）。 */
    @Test
    public void fanGearsSplitIntoThreeBucketsWithoutGaps() throws Exception {
        HaAutoMapper.Proposal fan = find(HaAutoMapper.propose(aircon(),
                climate("off", "cool", "heat", "auto", "dry", "fan_only")), "风速");
        assertNotNull(fan);
        Set<String> levels = new HashSet<String>(Arrays.asList("low", "medium", "high"));
        List<Integer> gears = new ArrayList<Integer>();
        for (HaAutoMapper.Slot s : fan.slots) if (s.mi >= 1) gears.add(s.mi);
        assertEquals("1..7 七个挡位都要有槽位", 7, gears.size());
        for (int mi = 1; mi <= 7; mi++) {
            HaAutoMapper.Slot s = slotOf(fan, mi);
            assertTrue("挡位 " + mi + " 没分到 HA 档位", levels.contains(s.ha));
        }
        assertEquals("相邻低挡应同桶", slotOf(fan, 1).ha, slotOf(fan, 2).ha);
        assertEquals("相邻高挡应同桶", slotOf(fan, 6).ha, slotOf(fan, 7).ha);
        assertEquals("低中高都该出现",
                3, new HashSet<String>(Arrays.asList(
                        slotOf(fan, 1).ha, slotOf(fan, 3).ha, slotOf(fan, 6).ha)).size());
    }

    /** 重新生成时：同 prop 的旧规则要被替换（不是叠加），dropProps 里的旧规则要删掉，别的 prop 原样保留。 */
    @Test
    public void mergeReplacesSamePropAndDropsUnchecked() throws Exception {
        JSONArray old = new JSONArray();
        old.put(new JSONObject("{\"prop\":\"2:1\",\"entity\":\"climate.demo_ac\",\"attr\":\"old\"}"));
        old.put(new JSONObject("{\"prop\":\"2:3\",\"entity\":\"climate.demo_ac\",\"attr\":\"keep\"}"));
        old.put(new JSONObject("{\"prop\":\"2:9\",\"entity\":\"sensor.humi\",\"attr\":\"stale\"}"));

        List<HaAutoMapper.Proposal> chosen = new ArrayList<HaAutoMapper.Proposal>();
        chosen.add(find(HaAutoMapper.propose(aircon(), climate("off", "cool")), "开关"));
        Set<String> drop = new HashSet<String>();
        drop.add("2:9");

        String merged = HaAutoMapper.merge(old.toString(), chosen, drop);
        JSONArray out = new JSONArray(merged);
        int count21 = 0;
        boolean keep = false, stale = false;
        for (int i = 0; i < out.length(); i++) {
            String prop = out.getJSONObject(i).optString("prop");
            if ("2:1".equals(prop)) {
                count21++;
                assertEquals("旧规则应被新规则覆盖", "climate.turn_on", out.getJSONObject(i).optString("on"));
            }
            if ("2:3".equals(prop)) keep = true;
            if ("2:9".equals(prop)) stale = true;
        }
        assertEquals("同 prop 只能留一条", 1, count21);
        assertTrue("无关 prop 不能被误删", keep);
        assertFalse("勾选但没生成规则的老条目要删掉", stale);
    }
}

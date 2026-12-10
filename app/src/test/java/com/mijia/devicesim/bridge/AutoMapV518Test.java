package com.mijia.devicesim.bridge;

import com.mijia.devicesim.core.MiotSpec;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * v518：编辑入口要跟首次识别给同一套候选与文案；
 * 开关类规则可以改挂到 switch/fan/light/climate，只读数值可以换到 climate 的属性。
 */
public class AutoMapV518Test {

    private static HaEntity e(String id, String name, String state, JSONObject attrs) {
        JSONObject a = attrs == null ? new JSONObject() : attrs;
        try {
            a.put("friendly_name", name);
        } catch (Exception ignored) {
        }
        return new HaEntity(id, name, state, a);
    }

    private static MiotSpec spec(String... props) throws Exception {
        StringBuilder sb = new StringBuilder();
        sb.append("{\"type\":\"urn:miot-spec-v2:device:air-purifier:0000A001:t:1\",\"services\":[{")
                .append("\"iid\":2,\"type\":\"urn:miot-spec-v2:service:air-purifier:00007801:t:1\",\"properties\":[");
        for (int i = 0; i < props.length; i++) {
            if (i > 0) sb.append(',');
            sb.append(props[i]);
        }
        sb.append("]}]}");
        return new MiotSpec(new JSONObject(sb.toString()));
    }

    private static String prop(int iid, String slug, String format, String access, String name, String extra) {
        StringBuilder sb = new StringBuilder();
        sb.append("{\"iid\":").append(iid).append(',');
        sb.append("\"type\":\"urn:miot-spec-v2:property:").append(slug)
                .append(":0000000").append(iid).append(":device:t:1\",");
        sb.append("\"format\":\"").append(format).append("\",\"access\":[");
        String[] acc = access.split(",");
        for (int i = 0; i < acc.length; i++) {
            if (i > 0) sb.append(',');
            sb.append('"').append(acc[i]).append('"');
        }
        sb.append("],\"description\":\"").append(name).append('"');
        if (extra != null && !extra.isEmpty()) sb.append(',').append(extra);
        sb.append('}');
        return sb.toString();
    }

    private static Set<String> ids(List<HaEntity> l) {
        Set<String> s = new HashSet<String>();
        for (HaEntity e : l) s.add(e.id);
        return s;
    }

    @Test
    public void 开关规则编辑后不再被当成只读且候选是控制类() throws Exception {
        MiotSpec s = spec(prop(1, "on", "bool", "read,write", "Switch Status", null));
        JSONObject ca = new JSONObject();
        try {
            ca.put("hvac_modes", new JSONArray().put("off").put("auto"));
        } catch (Exception ignored) {
        }
        List<HaEntity> pool = new ArrayList<HaEntity>();
        pool.add(e("climate.kj", "空气净化", "auto", ca));
        pool.add(e("switch.kj_power", "净化器电源", "on", null));
        pool.add(e("fan.kj_fan", "净化器风速", "on", null));
        pool.add(e("sensor.pm25", "PM2.5", "60", null));

        String haMap = "[{\"prop\":\"2:1\",\"entity\":\"climate.kj\",\"read\":\"true\","
                + "\"on\":\"climate.turn_on\",\"off\":\"climate.turn_off\","
                + "\"enumMap\":\"0:off,1:auto\"}]";
        HaAutoMapper.DevicePlan plan = HaAutoMapper.planFromHaMap(haMap, s, pool);
        HaAutoMapper.Proposal p = null;
        for (HaAutoMapper.Proposal it : plan.items) if ("2:1".equals(it.prop)) p = it;
        assertNotNull(p);
        // 有 on/off，不能再算只读
        assertFalse(p.readOnly);
        assertEquals("开关", p.title);
        Set<String> ids = ids(HaAutoMapper.repointCandidates(p, pool, 0));
        assertTrue(ids.contains("switch.kj_power"));
        assertTrue(ids.contains("fan.kj_fan"));
        assertTrue(ids.contains("climate.kj"));
        assertFalse(ids.contains("sensor.pm25"));
    }

    @Test
    public void 首次与编辑的改挂候选完全一致() throws Exception {
        MiotSpec s = spec(prop(1, "on", "bool", "read,write", "Switch Status", null));
        JSONObject ca = new JSONObject();
        try {
            ca.put("hvac_modes", new JSONArray().put("off").put("auto"));
        } catch (Exception ignored) {
        }
        List<HaEntity> pool = new ArrayList<HaEntity>();
        HaEntity climate = e("climate.kj", "空气净化", "auto", ca);
        pool.add(climate);
        pool.add(e("switch.kj_power", "净化器电源", "on", null));
        pool.add(e("fan.kj_fan", "净化器风速", "on", null));

        HaAutoMapper.Proposal first = null;
        for (HaAutoMapper.Proposal c : HaAutoMapper.propose(s, climate)) {
            if ("2:1".equals(c.prop)) first = c;
        }
        assertNotNull(first);
        String haMap = "[{\"prop\":\"2:1\",\"entity\":\"climate.kj\","
                + "\"on\":\"climate.turn_on\",\"off\":\"climate.turn_off\",\"enumMap\":\"0:off,1:auto\"}]";
        HaAutoMapper.Proposal again = null;
        for (HaAutoMapper.Proposal c : HaAutoMapper.planFromHaMap(haMap, s, pool).items) {
            if ("2:1".equals(c.prop)) again = c;
        }
        assertNotNull(again);
        assertEquals(first.readOnly, again.readOnly);
        assertEquals(first.title, again.title);
        assertEquals(ids(HaAutoMapper.repointCandidates(first, pool, 0)),
                ids(HaAutoMapper.repointCandidates(again, pool, 0)));
    }

    @Test
    public void 只读数值可以换到climate并自动挑温度属性() throws Exception {
        MiotSpec s = spec(prop(2, "temperature", "float", "read", "Temperature",
                "\"unit\":\"°C\""));
        JSONObject ca = new JSONObject();
        try {
            ca.put("current_temperature", 25.5d);
            ca.put("humidity", 58);
            ca.put("hvac_modes", new JSONArray().put("off").put("auto"));
            ca.put("unit_of_measurement", "°C");
        } catch (Exception ignored) {
        }
        List<HaEntity> pool = new ArrayList<HaEntity>();
        pool.add(e("climate.kj", "空气净化", "auto", ca));
        pool.add(e("sensor.temp", "客厅温度", "23.5", null));
        HaAutoMapper.Proposal q = new HaAutoMapper.Proposal("2:2", "sensor.temp", "Temperature");
        q.readOnly = true;
        q.miUnit = "°C";
        Set<String> ids = ids(HaAutoMapper.repointCandidates(q, pool, 0));
        assertTrue(ids.contains("climate.kj"));
        assertEquals("current_temperature", HaAutoMapper.numericAttrOf(pool.get(0), "°C"));
        assertEquals("humidity", HaAutoMapper.numericAttrOf(pool.get(0), "%"));
    }
}

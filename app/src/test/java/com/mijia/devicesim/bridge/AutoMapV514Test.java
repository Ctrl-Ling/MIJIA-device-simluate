package com.mijia.devicesim.bridge;

import com.mijia.devicesim.core.MiotSpec;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * v514：HA 档位比米家多时按等距挑、只读数值的单位换算对全部传感器规则生效。
 */
public class AutoMapV514Test {

    private static HaEntity e(String id, String name, String state, JSONObject attrs) {
        JSONObject a = attrs == null ? new JSONObject() : attrs;
        try {
            a.put("friendly_name", name);
        } catch (Exception ignored) {
        }
        return new HaEntity(id, name, state, a);
    }

    private static MiotSpec spec(String svc, String... props) throws Exception {
        StringBuilder sb = new StringBuilder();
        sb.append("{\"type\":\"urn:miot-spec-v2:device:air-purifier:0000A001:test:1\",\"services\":[{")
                .append("\"iid\":2,\"type\":\"urn:miot-spec-v2:service:").append(svc)
                .append(":00007801:test:1\",\"properties\":[");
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
                .append(":0000000").append(iid).append(":device:test:1\",");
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

    private static String vl3(int v1, String d1, int v2, String d2, int v3, String d3) {
        JSONArray a = new JSONArray();
        addVl(a, v1, d1);
        addVl(a, v2, d2);
        addVl(a, v3, d3);
        return "\"value-list\":" + a.toString();
    }

    private static void addVl(JSONArray a, int v, String d) {
        JSONObject o = new JSONObject();
        try {
            o.put("value", v);
            o.put("description", d);
        } catch (Exception ignored) {
        }
        a.put(o);
    }

    @Test
    public void ha档比米家多时按等距挑到最高档() throws Exception {
        MiotSpec s = spec("fan", prop(5, "fan-level", "uint8", "read,write", "Strong Level",
                vl3(0, "1档", 1, "2档", 2, "3档")));
        List<HaEntity> pool = new ArrayList<HaEntity>();
        JSONObject attrs = new JSONObject();
        JSONArray modes = new JSONArray();
        modes.put("1档");
        modes.put("2档");
        modes.put("3档");
        modes.put("4档");
        try {
            attrs.put("fan_modes", modes);
            attrs.put("hvac_modes", new JSONArray().put("auto"));
        } catch (Exception ignored) {
        }
        pool.add(e("climate.chu_quan_yi", "智能除醛仪 Pro Max 空气净化", "auto", attrs));
        HaAutoMapper.DevicePlan plan = HaAutoMapper.proposeDevice(s, pool);
        JSONArray arr = new JSONArray(plan.json);
        JSONObject rule = null;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o != null && "fan_mode".equals(o.optString("numAttr"))) rule = o;
        }
        assertNotNull(plan.json, rule);
        String em = rule.optString("enumMap");
        assertEquals(em, "0:1档,1:3档,2:4档");
    }

    @Test
    public void 等距只在两侧都是数字档时生效() {
        HaAutoMapper.Proposal p = new HaAutoMapper.Proposal("2:5", "fan.x", "档位");
        for (int i = 0; i < 3; i++) p.slots.add(new HaAutoMapper.Slot(i, "档" + (i + 1)));
        List<String> ha = new ArrayList<String>();
        ha.add("auto");
        ha.add("sleep");
        ha.add("nature");
        ha.add("max");
        HaAutoMapper.spreadGearSlots(p, ha);
        assertEquals("", p.slots.get(0).ha);
    }

    @Test
    public void pm25传感器按单位换算() throws Exception {
        MiotSpec s = spec("environment", prop(1, "pm2.5-density", "uint16", "read", "PM2.5 Density",
                "\"value-range\":[0,600,1],\"unit\":\"mg/m3\""));
        JSONObject attrs = new JSONObject();
        try {
            attrs.put("device_class", "pm25");
            attrs.put("unit_of_measurement", "µg/m³");
        } catch (Exception ignored) {
        }
        HaEntity sen = e("sensor.pm25", "PM2.5 浓度", "60", attrs);
        HaAutoMapper.Proposal p = HaAutoMapper.propose(s, sen).get(0);
        assertEquals("2:1", p.prop);
        assertEquals(1000d, p.numScale, 0.0001d);
        assertEquals("µg/m³", p.haUnit);
        assertEquals("mg/m3", p.miUnit);
    }

    @Test
    public void 甲醛浓度按名字配对时也带单位换算() throws Exception {
        MiotSpec s = spec("environment", prop(4, "formaldehyde-density", "float", "read", "甲醛浓度",
                "\"unit\":\"mg/m3\""));
        JSONObject attrs = new JSONObject();
        try {
            attrs.put("unit_of_measurement", "µg/m³");
        } catch (Exception ignored) {
        }
        HaEntity sen = e("sensor.jia_quan", "智能除醛仪 Pro Max 甲醛浓度", "60", attrs);
        List<HaAutoMapper.Proposal> list = HaAutoMapper.propose(s, sen);
        assertEquals(1, list.size());
        assertEquals("2:4", list.get(0).prop);
        assertEquals(1000d, list.get(0).numScale, 0.0001d);
        assertTrue(list.get(0).warning, list.get(0).warning.contains("单位不同"));
    }
}

package com.mijia.devicesim.bridge;

import com.mijia.devicesim.core.MiotSpec;

import org.json.JSONObject;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * v516：数值/开关类映射的「改挂实体」候选与单位换算。
 */
public class AutoMapV516Test {

    private static HaEntity e(String id, String name, String state, String unit) {
        JSONObject a = new JSONObject();
        try {
            a.put("friendly_name", name);
            if (unit != null && !unit.isEmpty()) a.put("unit_of_measurement", unit);
        } catch (Exception ignored) {
        }
        return new HaEntity(id, name, state, a);
    }

    private static MiotSpec.Prop prop(String propName, String unit) throws Exception {
        MiotSpec spec = new MiotSpec(new JSONObject("{\"type\":\"x\",\"services\":[{"
                + "\"iid\":3,\"type\":\"urn:miot-spec-v2:service:environment:00007801:t:1\","
                + "\"properties\":[{\"iid\":4,\"type\":\"urn:miot-spec-v2:property:pm2.5-density:"
                + "00000004:t:1\",\"format\":\"float\",\"access\":[\"read\"],"
                + "\"description\":\"PM2.5 Density\"" + (unit == null ? "" : ",\"unit\":\"" + unit + "\"")
                + "}]}]}"));
        return spec.allProps().get(0);
    }

    private static HaAutoMapper.Proposal readonly(String entity, String propName, String miUnit) throws Exception {
        MiotSpec.Prop mp = prop(propName, miUnit);
        HaAutoMapper.Proposal q = new HaAutoMapper.Proposal(mp.key(),
                entity, propName == null ? "" : mp.description);
        q.readOnly = true;
        q.miUnit = miUnit == null ? "" : miUnit;
        return q;
    }

    @Test
    public void 只读数值只列传感器类且单位一致的排前面() throws Exception {
        HaAutoMapper.Proposal q = readonly("climate.kt", "PM2.5", "mg/m3");
        List<HaEntity> all = new ArrayList<HaEntity>();
        all.add(e("climate.kt", "客厅空调", "cool", null));
        all.add(e("switch.kt", "空调电源", "on", null));
        all.add(e("sensor.pm25_ug", "卧室 PM2.5", "60", "µg/m³"));
        all.add(e("sensor.pm25_mg", "书房 PM2.5", "0.06", "mg/m3"));
        all.add(e("sensor.temp", "客厅温度", "23.5", "°C"));
        List<HaEntity> out = HaAutoMapper.repointCandidates(q, all, 80);
        assertEquals(3, out.size());
        for (HaEntity c : out) {
            assertFalse(c.id.startsWith("climate."));
            assertFalse(c.id.startsWith("switch."));
        }
        assertEquals("sensor.pm25_mg", out.get(0).id);   // 单位完全一致，排第一
    }

    @Test
    public void 带下发服务的规则只在同域里换() throws Exception {
        HaAutoMapper.Proposal q = new HaAutoMapper.Proposal("2:1", "switch.kt", "Switch Status");
        q.on = "switch.turn_on";
        q.off = "switch.turn_off";
        List<HaEntity> all = new ArrayList<HaEntity>();
        all.add(e("switch.kt", "空调电源", "on", null));
        all.add(e("switch.other", "净化器电源", "off", null));
        all.add(e("sensor.pm25", "PM2.5", "60", "µg/m³"));
        all.add(e("climate.kt", "空调", "cool", null));
        List<HaEntity> out = HaAutoMapper.repointCandidates(q, all, 80);
        // v518 起开关类可以改挂到别的控制实体（switch / input_boolean / fan / light / climate）
        assertEquals(3, out.size());
        java.util.Set<String> doms = new java.util.HashSet<String>();
        for (HaEntity c : out) doms.add(c.domain);
        assertEquals(java.util.Arrays.asList("climate", "switch"),
                new java.util.ArrayList<String>(new java.util.TreeSet<String>(doms)));
        for (HaEntity c : out) assertTrue(!"sensor".equals(c.domain));
    }

    @Test
    public void 改挂后按单位给默认倍数() throws Exception {
        HaAutoMapper.Proposal q = readonly("sensor.x", "PM2.5", "mg/m3");
        q.haUnit = "µg/m³";
        assertEquals(1000d, HaAutoMapper.scaleFor(q), 0.0001d);
        q.haUnit = "mg/m3";
        assertEquals(1d, HaAutoMapper.scaleFor(q), 0.0001d);
        q.haUnit = "";
        assertEquals(1d, HaAutoMapper.scaleFor(q), 0.0001d);
        assertEquals("1000", HaAutoMapper.scaleText(1000d));
    }

    @Test
    public void 单位key归一能认出写法差异() {
        assertEquals(HaAutoMapper.unitKey("µg/m³"), HaAutoMapper.unitKey("μg/m3"));
        assertEquals(HaAutoMapper.unitKey("mg/m³"), HaAutoMapper.unitKey("mg/m3"));
        assertTrue(HaAutoMapper.unitKey("°C").equals(HaAutoMapper.unitKey("℃")));
    }
}

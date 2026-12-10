package com.mijia.devicesim.bridge;

import com.mijia.devicesim.core.MiotSpec;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * v515：把已经生效的 haMap 反向展开成可编辑条目（「编辑当前配置」入口）。
 */
public class AutoMapV515Test {

    private static HaEntity e(String id, String name, String state, JSONObject attrs) {
        JSONObject a = attrs == null ? new JSONObject() : attrs;
        try {
            a.put("friendly_name", name);
        } catch (Exception ignored) {
        }
        return new HaEntity(id, name, state, a);
    }

    private static MiotSpec spec(String svc, String... props) throws Exception {
        return specAt(2, svc, props);
    }

    private static MiotSpec specAt(int iid, String svc, String... props) throws Exception {
        StringBuilder sb = new StringBuilder();
        sb.append("{\"type\":\"urn:miot-spec-v2:device:air-purifier:0000A001:test:1\",\"services\":[{")
                .append("\"iid\":").append(iid).append(",\"type\":\"urn:miot-spec-v2:service:").append(svc)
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

    private static String vl(String... kv) {
        JSONArray a = new JSONArray();
        for (int i = 0; i + 1 < kv.length; i += 2) {
            JSONObject o = new JSONObject();
            try {
                o.put("value", Integer.parseInt(kv[i]));
                o.put("description", kv[i + 1]);
            } catch (Exception ignored) {
            }
            a.put(o);
        }
        return "\"value-list\":" + a.toString();
    }

    private static HaAutoMapper.Proposal byProp(HaAutoMapper.DevicePlan plan, String key) {
        for (HaAutoMapper.Proposal p : plan.items) {
            if (key.equals(p.prop)) return p;
        }
        return null;
    }

    @Test
    public void 模式条目的逐档目标能还原() throws Exception {
        MiotSpec s = spec("air-purifier",
                prop(1, "on", "bool", "read,write", "Switch Status", null),
                prop(4, "mode", "uint8", "read,write", "Mode",
                        vl("0", "智能", "3", "睡眠", "5", "最爱", "6", "挡位")));
        List<HaEntity> pool = new ArrayList<HaEntity>();
        JSONObject a1 = new JSONObject();
        JSONArray opts = new JSONArray().put("智能").put("母婴");
        try {
            a1.put("options", opts);
        } catch (Exception ignored) {
        }
        pool.add(e("select.mode", "工作模式", "智能", a1));
        pool.add(e("switch.sleep", "睡眠模式", "off", new JSONObject()));

        String haMap = "[{\"prop\":\"2:4\",\"entity\":\"select.mode\","
                + "\"caseMap\":\"0=select.mode|select.select_option||option=智能,"
                + "3=switch.sleep|switch.turn_on|switch.turn_off,"
                + "5=select.mode|select.select_option||option=母婴\"}]";
        HaAutoMapper.DevicePlan plan = HaAutoMapper.planFromHaMap(haMap, s, pool);
        assertEquals(1, plan.count);
        HaAutoMapper.Proposal p = byProp(plan, "2:4");
        assertNotNull(p);
        assertEquals(4, p.slots.size());
        assertEquals("智能", p.slots.get(0).ha);
        assertEquals("switch.sleep", p.slots.get(1).altEntity);
        assertEquals("switch.turn_on", p.slots.get(1).altService);
        assertEquals("switch.turn_off", p.slots.get(1).altOff);
        assertEquals("母婴", p.slots.get(2).ha);
        assertTrue(p.slots.get(3).ha.isEmpty());
        assertTrue(p.caseMap.contains("3=switch.sleep|switch.turn_on|switch.turn_off"));
    }

    @Test
    public void 档位enumMap还原成三档且候选来自fan_modes() throws Exception {
        MiotSpec s = spec("fan", prop(5, "fan-level", "uint8", "read,write", "Fan Level",
                vl("0", "1档", "1", "2档", "2", "3档")));
        JSONObject a = new JSONObject();
        JSONArray fm = new JSONArray().put("1档").put("2档").put("3档").put("4档");
        try {
            a.put("fan_modes", fm);
            a.put("hvac_modes", new JSONArray().put("fan_only"));
        } catch (Exception ignored) {
        }
        List<HaEntity> pool = new ArrayList<HaEntity>();
        pool.add(e("climate.kong_jing", "空气净化", "fan_only", a));
        String haMap = "[{\"prop\":\"2:5\",\"entity\":\"climate.kong_jing\","
                + "\"numService\":\"climate.set_fan_mode\",\"numAttr\":\"fan_mode\","
                + "\"enumMap\":\"0:1档,1:2档,2:4档\"}]";
        HaAutoMapper.DevicePlan plan = HaAutoMapper.planFromHaMap(haMap, s, pool);
        HaAutoMapper.Proposal p = byProp(plan, "2:5");
        assertNotNull(p);
        assertEquals(3, p.slots.size());
        assertEquals("1档", p.slots.get(0).ha);
        assertEquals("2档", p.slots.get(1).ha);
        assertEquals("4档", p.slots.get(2).ha);
        assertEquals(4, p.slots.get(0).options.size());
        assertFalse(p.readOnly);
        assertEquals("climate.set_fan_mode", p.numService);
    }

    @Test
    public void 只读传感器保留换算倍数() throws Exception {
        MiotSpec s = specAt(3, "environment", prop(4, "pm2.5-density", "float", "read", "PM2.5 Density",
                "\"unit\":\"mg/m3\""));
        JSONObject a = new JSONObject();
        try {
            a.put("unit_of_measurement", "µg/m³");
        } catch (Exception ignored) {
        }
        List<HaEntity> pool = new ArrayList<HaEntity>();
        pool.add(e("sensor.jia_quan", "甲醛浓度", "60", a));
        String haMap = "[{\"prop\":\"3:4\",\"entity\":\"sensor.jia_quan\",\"numScale\":1000}]";
        HaAutoMapper.DevicePlan plan = HaAutoMapper.planFromHaMap(haMap, s, pool);
        HaAutoMapper.Proposal p = byProp(plan, "3:4");
        assertNotNull(p);
        assertTrue(p.readOnly);
        assertTrue(p.slots.isEmpty());
        assertEquals(1000d, p.numScale, 0.0001d);
        assertEquals("µg/m³", p.haUnit);
        assertEquals("mg/m3", p.miUnit);
        assertEquals("只读同步", p.title);
    }

    @Test
    public void 布尔电源的enumMap原样保留不生成档位() throws Exception {
        MiotSpec s = spec("air-purifier", prop(1, "on", "bool", "read,write", "Switch Status", null));
        JSONObject a = new JSONObject();
        JSONArray hm = new JSONArray().put("off").put("auto").put("fan_only");
        try {
            a.put("hvac_modes", hm);
        } catch (Exception ignored) {
        }
        List<HaEntity> pool = new ArrayList<HaEntity>();
        pool.add(e("climate.kong_jing", "空气净化", "auto", a));
        String haMap = "[{\"prop\":\"2:1\",\"entity\":\"climate.kong_jing\","
                + "\"on\":\"climate.turn_on\",\"off\":\"climate.turn_off\","
                + "\"enumMap\":\"0:off,0:false,1:true,1:auto,1:fan_only\"}]";
        HaAutoMapper.DevicePlan plan = HaAutoMapper.planFromHaMap(haMap, s, pool);
        HaAutoMapper.Proposal p = byProp(plan, "2:1");
        assertNotNull(p);
        assertTrue(p.slots.isEmpty());
        assertEquals("climate.turn_on", p.on);
        assertEquals("0:off,0:false,1:true,1:auto,1:fan_only", p.enumMap);
    }
}

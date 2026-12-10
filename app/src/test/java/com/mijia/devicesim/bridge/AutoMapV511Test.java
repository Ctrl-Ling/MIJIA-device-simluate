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
 * v511：模式多实体 caseMap、档位数值配对、只读数值兜底、系统属性排除。
 *
 * <p>夹具按 xiaomi.airp.mp4（米家空气净化器 / 除醛仪同构）的真实 spec 裁出来：
 * 故障、调试计时、型号/固件这些系统属性必须在候选池外，甲醛浓度要能配到数值属性。
 */
public class AutoMapV511Test {

    // service iid 与 prop iid 都按真机 spec 摆，断言里的 2:4 / 3:2 / 6:1 / 8:1 才有意义
    private static final String SPEC = "{\"type\":\"urn:miot-spec-v2:device:air-purifier:0000A007:test:1\","
            + "\"description\":\"Air Purifier\",\"services\":["
            + "{\"iid\":1,\"type\":\"urn:miot-spec-v2:service:device-information:00007801:test:1\",\"properties\":["
            + prop(1, "manufacturer", "string", "read", "Device Manufacturer") + ","
            + prop(2, "model", "string", "read", "Device Model") + ","
            + prop(4, "firmware-revision", "string", "read", "Current Firmware Version")
            + "]},"
            + "{\"iid\":2,\"type\":\"urn:miot-spec-v2:service:air-purifier:0000780A:test:1\",\"properties\":["
            + prop(1, "on", "bool", "read,write", "Switch Status") + ","
            + prop(2, "fault", "uint8", "read", "Device Fault",
            vl(0, "No Faults", 1, "Particle Sensor Fault", 2, "Temp Sensor Fault", 4, "No Filter")) + ","
            + prop(4, "mode", "uint8", "read,write", "Mode", vl(0, "Auto", 3, "Sleep", 5, "Favorite")) + ","
            + prop(5, "fan-level", "uint8", "read,write", "强效档位", vl(0, "Level1", 1, "Level2", 2, "Level3")) + ","
            + prop(6, "anion", "bool", "read,write", "Anion")
            + "]},"
            + "{\"iid\":3,\"type\":\"urn:miot-spec-v2:service:environment:0000780B:test:1\",\"properties\":["
            + prop(1, "relative-humidity", "uint8", "read", "Relative Humidity", rng(0, 100, 1)) + ","
            + prop(2, "formaldehyde-density", "float", "read", "甲醛浓度", rng(0, 1, 0.001), "mg/m3") + ","
            + prop(3, "pm2.5-density", "uint16", "read", "PM2.5 浓度", rng(0, 600, 1))
            + "]},"
            + "{\"iid\":6,\"type\":\"urn:miot-spec-v2:service:alarm:0000780C:test:1\",\"properties\":["
            + prop(1, "alarm", "uint8", "read,write", "甲醛超标", vl(0, "Off", 1, "On", 1, "On"))
            + "]},"
            + "{\"iid\":8,\"type\":\"urn:miot-spec-v2:service:physical-control-locked:0000780D:test:1\",\"properties\":["
            + prop(1, "physical-controls-locked", "bool", "read,write", "Physical Control Locked")
            + "]},"
            + "{\"iid\":9,\"type\":\"urn:miot-spec-v2:service:custom-service:0000780E:test:1\",\"properties\":["
            + prop(3, "filter-debug-time", "uint16", "write", "滤芯已使用时间-调试用", rng(0, 3500, 1)) + ","
            + prop(1, "moto-speed-rpm", "uint16", "read", "直流电机，每分钟。只上报。调试使用")
            + "]}"
            + "]}";

    private static String prop(int iid, String slug, String format, String access, String name) {
        return prop(iid, slug, format, access, name, "", null);
    }

    private static String prop(int iid, String slug, String format, String access, String name, String extra) {
        return prop(iid, slug, format, access, name, extra, null);
    }

    private static String prop(int iid, String slug, String format, String access, String name,
                               String extra, String unit) {
        StringBuilder sb = new StringBuilder();
        sb.append("{\"iid\":").append(iid).append(',');
        sb.append("\"type\":\"urn:miot-spec-v2:property:").append(slug)
                .append(":0000000").append(iid).append(":device:airp:1\",");
        sb.append("\"format\":\"").append(format).append("\",");
        sb.append("\"access\":[");
        String[] acc = access.split(",");
        for (int i = 0; i < acc.length; i++) {
            if (i > 0) sb.append(',');
            sb.append('"').append(acc[i]).append('"');
        }
        sb.append("],\"description\":\"").append(name).append('"');
        if (unit != null) sb.append(",\"unit\":\"").append(unit).append('"');
        if (extra != null && !extra.isEmpty()) sb.append(',').append(extra);
        sb.append('}');
        return sb.toString();
    }

    private static String vl(int v1, String d1, int v2, String d2, int v3, String d3, int v4, String d4) {
        JSONArray a = new JSONArray();
        addVl(a, v1, d1);
        addVl(a, v2, d2);
        addVl(a, v3, d3);
        addVl(a, v4, d4);
        return "\"value-list\":" + a.toString();
    }

    private static String vl(int v1, String d1, int v2, String d2, int v3, String d3) {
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

    private static String rng(double min, double max, double step) {
        JSONArray a = new JSONArray();
        try {
            a.put(min);
            a.put(max);
            a.put(step);
        } catch (Exception ignored) {
        }
        return "\"value-range\":" + a.toString();
    }

    private static HaEntity e(String id, String name, String state, JSONObject attrs) {
        JSONObject a = attrs == null ? new JSONObject() : attrs;
        try {
            a.put("friendly_name", name);
        } catch (Exception ignored) {
        }
        return new HaEntity(id, name, state, a);
    }

    private static List<HaEntity> pool(String... extraNames) {
        List<HaEntity> out = new ArrayList<HaEntity>();
        out.add(e("switch.quan_yi_pro_max_dian_yuan", "除醛仪 Pro Max 电源", "on", null));
        out.add(e("select.quan_yi_pro_max_gong_zuo_mo_shi", "除醛仪 Pro Max 工作模式", "智能", selectOpts("智能", "母婴")));
        JSONObject num = new JSONObject();
        try {
            num.put("min", 2);
            num.put("max", 11);
            num.put("step", 1);
        } catch (Exception ignored) {
        }
        out.add(e("number.quan_yi_pro_max_qiang_xiao_dang_wei", "除醛仪 Pro Max 强效档位", "5", num));
        JSONObject fan = new JSONObject();
        try {
            fan.put("supported_features", 0);
        } catch (Exception ignored) {
        }
        out.add(e("fan.quan_yi_pro_max_qiang_xiao_jing_hua", "除醛仪 Pro Max 强效净化", "on", fan));
        JSONObject sen = new JSONObject();
        try {
            sen.put("unit_of_measurement", "µg/m³");
        } catch (Exception ignored) {
        }
        out.add(e("sensor.quan_yi_pro_max_jia_quan_nong_du", "除醛仪 Pro Max 甲醛浓度", "60", sen));
        out.add(e("binary_sensor.quan_yi_pro_max_jia_quan_chao_biao", "除醛仪 Pro Max 甲醛超标", "off", null));
        out.add(e("switch.quan_yi_pro_max_tong_suo", "除醛仪 Pro Max 童锁", "off", null));
        for (String n : extraNames) {
            String[] kv = n.split("\\|", 2);
            out.add(e("switch.quan_yi_pro_max_" + kv[0], "除醛仪 Pro Max " + kv[1], "off", null));
        }
        return out;
    }

    private static JSONObject selectOpts(String... options) {
        JSONObject o = new JSONObject();
        JSONArray a = new JSONArray();
        for (String s : options) a.put(s);
        try {
            o.put("options", a);
        } catch (Exception ignored) {
        }
        return o;
    }

    private static HaAutoMapper.Proposal single(String id) throws Exception {
        MiotSpec spec = new MiotSpec(new JSONObject(SPEC));
        for (HaEntity e : pool()) {
            if (!e.id.equals(id)) continue;
            List<HaAutoMapper.Proposal> list = HaAutoMapper.propose(spec, e);
            return list.isEmpty() ? null : list.get(0);
        }
        return null;
    }

    @Test
    public void 整机识别_电源与童锁落位正确() throws Exception {
        HaAutoMapper.DevicePlan plan = HaAutoMapper.proposeDevice(
                new MiotSpec(new JSONObject(SPEC)), pool());
        String json = plan.json;
        assertTrue(json, json.contains("\"prop\":\"2:1\""));
        assertTrue(json, json.contains("\"prop\":\"8:1\""));
        assertTrue(json, json.contains("switch.turn_on"));
    }

    @Test
    public void 整机识别_不碰故障调试与字符串属性() throws Exception {
        HaAutoMapper.DevicePlan plan = HaAutoMapper.proposeDevice(
                new MiotSpec(new JSONObject(SPEC)), pool());
        String json = plan.json;
        assertFalse("调试计时不能被当成档位", json.contains("9:3"));
        assertFalse("电机的调试上报不参与", json.contains("9:1"));
        assertFalse("故障枚举不参与", json.contains("\"prop\":\"2:2\""));
        assertFalse("字符串属性不参与", json.contains("\"prop\":\"1:1\""));
        boolean noted = false;
        for (String n : plan.notes) if (n.contains("已跳过")) noted = true;
        assertTrue("应给一条系统属性汇总提示", noted);
    }

    @Test
    public void 整机识别_甲醛浓度配到数值属性而非字符串() throws Exception {
        HaAutoMapper.DevicePlan plan = HaAutoMapper.proposeDevice(
                new MiotSpec(new JSONObject(SPEC)), pool());
        String json = plan.json;
        assertTrue(json, json.contains("\"prop\":\"3:2\""));
        assertFalse(json, json.contains("\"prop\":\"1:1\""));
    }

    @Test
    public void 单实体_甲醛浓度只读数值带单位换算() throws Exception {
        HaAutoMapper.Proposal p = single("sensor.quan_yi_pro_max_jia_quan_nong_du");
        assertNotNull(p);
        assertEquals("3:2", p.prop);
        assertTrue(p.readOnly);
        assertEquals(1000d, p.numScale, 0.0001d);   // HA µg/m³ → 米家 mg/m³
        assertTrue(p.detail, p.detail.contains("只读数值"));
    }

    @Test
    public void 单实体_档位按区间均分到数值() throws Exception {
        HaAutoMapper.Proposal p = single("number.quan_yi_pro_max_qiang_xiao_dang_wei");
        assertNotNull(p);
        assertEquals("2:5", p.prop);
        assertEquals("0:2,1:3,2:4", p.enumMapOfSlots());
        assertEquals("number.set_value", p.numService);
    }

    @Test
    public void 单实体_无device_class的甲醛超标走布尔兜底() throws Exception {
        HaAutoMapper.Proposal p = single("binary_sensor.quan_yi_pro_max_jia_quan_chao_biao");
        assertNotNull(p);
        assertEquals("6:1", p.prop);
        // v511：on/off 与 true/false 两套都要有，否则 HA→米家 方向不生效
        assertEquals("0:off,0:false,1:on,1:true", p.enumMap);
    }

    @Test
    public void 整机识别_模式拆成多实体时生成caseMap() throws Exception {
        HaAutoMapper.DevicePlan plan = HaAutoMapper.proposeDevice(
                new MiotSpec(new JSONObject(SPEC)), pool("shui_mian_mo_shi|睡眠模式"));
        String json = plan.json;
        assertTrue("应有 caseMap", json.contains("caseMap"));
        assertTrue("select 分发给选项", json.contains("option="));
        assertTrue("switch 也要有落点", json.contains("switch.quan_yi_pro_max_shui_mian_mo_shi"));
        assertEquals(1, json.split("caseMap").length - 1);
    }

    @Test
    public void 同义词_自动与智能视为同一族() throws Exception {
        HaAutoMapper.Proposal p = single("select.quan_yi_pro_max_gong_zuo_mo_shi");
        assertNotNull(p);
        assertEquals("2:4", p.prop);
        String map = p.enumMapOfSlots();
        assertTrue(map, map.contains("0:智能"));    // 自动 ↔ 智能
        assertTrue(map, map.contains("5:母婴"));    // 最爱 ↔ 母婴
    }
}

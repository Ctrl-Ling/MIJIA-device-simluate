package com.mijia.devicesim.bridge;

import com.mijia.devicesim.core.MiotSpec;
import com.mijia.devicesim.logic.CaseParams;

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
 * v512：按值分发（caseMap）不再只服务「净化器模式 → select」，扩到空调 hvac_mode、
 * 风扇 preset、加湿器 mode、热水器 operation_mode、音源 source，以及第二个 select 承接。
 */
public class AutoMapV512Test {

    private static String prop(int iid, String slug, String format, String access, String name, String extra) {
        StringBuilder sb = new StringBuilder();
        sb.append("{\"iid\":").append(iid).append(',');
        sb.append("\"type\":\"urn:miot-spec-v2:property:").append(slug)
                .append(":0000000").append(iid).append(":device:test:1\",");
        sb.append("\"format\":\"").append(format).append("\",");
        sb.append("\"access\":[");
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

    private static String vl(int v1, String d1, int v2, String d2) {
        JSONArray a = new JSONArray();
        addVl(a, v1, d1);
        addVl(a, v2, d2);
        return "\"value-list\":" + a.toString();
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

    private static MiotSpec spec(String type, String svc, String props) throws Exception {
        String json = "{\"type\":\"urn:miot-spec-v2:device:" + type + ":0000A001:test:1\","
                + "\"description\":\"测试设备\",\"services\":[{\"iid\":2,"
                + "\"type\":\"urn:miot-spec-v2:service:" + svc + ":00007801:test:1\","
                + "\"properties\":[" + props + "]}]}";
        return new MiotSpec(new JSONObject(json));
    }

    private static HaEntity e(String id, String name, String state, JSONObject attrs) {
        JSONObject a = attrs == null ? new JSONObject() : attrs;
        try {
            a.put("friendly_name", name);
        } catch (Exception ignored) {
        }
        return new HaEntity(id, name, state, a);
    }

    private static JSONObject attrs(String key, String[] values) {
        JSONObject o = new JSONObject();
        JSONArray a = new JSONArray();
        for (String s : values) a.put(s);
        try {
            o.put(key, a);
        } catch (Exception ignored) {
        }
        return o;
    }

    private static JSONObject withNum(JSONObject o, String k, double v) {
        try {
            o.put(k, v);
        } catch (Exception ignored) {
        }
        return o;
    }

    private static List<HaEntity> one(HaEntity... es) {
        List<HaEntity> l = new ArrayList<HaEntity>();
        for (HaEntity x : es) l.add(x);
        return l;
    }

    private static String ruleOf(HaAutoMapper.DevicePlan plan, String prop) throws Exception {
        JSONArray arr = new JSONArray(plan.json);
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o != null && prop.equals(o.optString("prop"))) return o.toString();
        }
        return "";
    }

    @Test
    public void 空调_睡眠落到另一个开关上() throws Exception {
        MiotSpec s = spec("air-conditioner", "air-conditioner",
                prop(1, "on", "bool", "read,write", "Switch Status", "")
                        + "," + prop(3, "mode", "uint8", "read,write", "Mode",
                        vl3(0, "制冷", 3, "睡眠", 4, "制热")));
        HaAutoMapper.DevicePlan plan = HaAutoMapper.proposeDevice(s, one(
                e("climate.wo_shi_kong_tiao", "卧室空调", "cool",
                        attrs("hvac_modes", new String[]{"cool", "heat"})),
                e("switch.wo_shi_kong_tiao_shui_mian", "卧室空调 睡眠模式", "off", null)));
        String mode = ruleOf(plan, "2:3");
        assertTrue(mode, mode.contains("\"caseMap\":\""));
        assertTrue("制冷要下发 hvac_mode", mode.contains("hvac_mode=cool"));
        assertTrue("睡眠要落到那个 switch", mode.contains("switch.wo_shi_kong_tiao_shui_mian|switch.turn_on|switch.turn_off"));
        assertFalse("caseMap 与 enumMap 互斥", mode.contains("\"enumMap\""));
    }

    @Test
    public void 风扇_预设模式拆到开关() throws Exception {
        MiotSpec s = spec("fan", "fan",
                prop(1, "on", "bool", "read,write", "Switch Status", "")
                        + "," + prop(3, "mode", "uint8", "read,write", "Mode",
                        vl(0, "自动", 1, "睡眠")));
        HaAutoMapper.DevicePlan plan = HaAutoMapper.proposeDevice(s, one(
                e("fan.feng_shan", "风扇", "on", attrs("preset_modes", new String[]{"auto"})),
                e("switch.feng_shan_shui_mian", "风扇 睡眠", "off", null)));
        String mode = ruleOf(plan, "2:3");
        assertTrue(mode, mode.contains("fan.set_preset_mode"));
        assertTrue("预设值走属性参数", mode.contains("preset_mode=auto"));
        assertTrue(mode.contains("switch.feng_shan_shui_mian|switch.turn_on|switch.turn_off"));
    }

    @Test
    public void 加湿器_模式拆到开关() throws Exception {
        MiotSpec s = spec("humidifier", "humidifier",
                prop(1, "on", "bool", "read,write", "Switch Status", "")
                        + "," + prop(3, "mode", "uint8", "read,write", "Mode",
                        vl(0, "智能", 1, "睡眠")));
        HaAutoMapper.DevicePlan plan = HaAutoMapper.proposeDevice(s, one(
                e("humidifier.jia_shi_qi", "加湿器", "on",
                        attrs("available_modes", new String[]{"auto"})),
                e("switch.jia_shi_qi_shui_mian", "加湿器 睡眠", "off", null)));
        String mode = ruleOf(plan, "2:3");
        assertTrue(mode, mode.contains("humidifier.set_mode"));
        assertTrue(mode.contains("mode=auto"));
        assertTrue(mode.contains("switch.jia_shi_qi_shui_mian|switch.turn_on|switch.turn_off"));
    }

    @Test
    public void 热水器_模式走operation_mode() throws Exception {
        MiotSpec s = spec("water-heater", "water-heater",
                prop(3, "mode", "uint8", "read,write", "Mode",
                        vl(0, "加热", 1, "节能")));
        HaAutoMapper.DevicePlan plan = HaAutoMapper.proposeDevice(s, one(
                e("water_heater.re_shui_qi", "热水器", "on",
                        attrs("operation_list", new String[]{"eco", "performance"})),
                e("switch.re_shui_qi_jie_neng", "热水器 节能", "off", null)));
        String mode = ruleOf(plan, "2:3");
        assertTrue(mode, mode.contains("water_heater.set_operation_mode"));
        assertTrue(mode.contains("switch.re_shui_qi_jie_neng"));
    }

    @Test
    public void 音源_走select_source() throws Exception {
        MiotSpec s = new MiotSpec(new JSONObject("{\"type\":\"urn:miot-spec-v2:device:speaker:0000A001:test:1\","
                + "\"services\":[{\"iid\":2,\"type\":\"urn:miot-spec-v2:service:speaker:00007801:test:1\","
                + "\"properties\":["
                + prop(1, "volume", "uint8", "read,write", "Volume", "\"value-range\":[0,100,1]")
                + "," + prop(3, "mode", "uint8", "read,write", "Mode", vl(0, "蓝牙", 1, "音乐"))
                + "]}]}"));
        HaAutoMapper.DevicePlan plan = HaAutoMapper.proposeDevice(s, one(
                e("media_player.yin_xiang", "音箱", "on", attrs("source_list", new String[]{"蓝牙"})),
                e("switch.yin_xiang_yin_yue", "音箱 音乐", "off", null)));
        String mode = ruleOf(plan, "2:3");
        assertTrue(mode, mode.contains("media_player.select_source"));
        assertTrue(mode.contains("switch.yin_xiang_yin_yue|switch.turn_on|switch.turn_off"));
    }

    @Test
    public void 第二个下拉框可以承接对不上的值() throws Exception {
        MiotSpec s = spec("air-purifier", "air-purifier",
                prop(3, "mode", "uint8", "read,write", "Mode",
                        vl(0, "智能", 5, "母婴")));
        HaAutoMapper.DevicePlan plan = HaAutoMapper.proposeDevice(s, one(
                e("select.chu_quan_yi_gong_zuo_mo_shi", "除醛仪 工作模式", "智能",
                        attrs("options", new String[]{"智能"})),
                e("select.chu_quan_yi_bao_hu_mo_shi", "除醛仪 母婴模式", "母婴",
                        attrs("options", new String[]{"母婴"}))));
        String mode = ruleOf(plan, "2:3");
        assertTrue(mode, mode.contains("\"caseMap\":\""));
        assertTrue(mode, mode.contains("option=智能"));
        assertTrue("母婴由第二个 select 承接",
                mode.contains("select.chu_quan_yi_bao_hu_mo_shi|select.select_option||option=母婴"));
    }

    @Test
    public void 比例折算的档位不拆实体() throws Exception {
        MiotSpec s = spec("fan", "fan",
                prop(1, "on", "bool", "read,write", "Switch Status", "")
                        + "," + prop(3, "fan-level", "uint8", "read,write", "Fan Level",
                        vl3(0, "Level1", 1, "Level2", 2, "Level3")));
        HaAutoMapper.DevicePlan plan = HaAutoMapper.proposeDevice(s, one(
                e("fan.feng_shan_dang_wei", "风扇", "on",
                        withNum(new JSONObject(), "percentage_step", 1))));
        String level = ruleOf(plan, "2:3");
        assertFalse("档位是连续量，不能按值拆实体", level.contains("\"caseMap\""));
    }

    @Test
    public void 参数段的属性名判定() throws Exception {
        assertEquals("", CaseParams.attrOf("option=智能"));
        assertEquals("", CaseParams.attrOf("hvac_mode=cool"));
        assertEquals("preset_mode", CaseParams.attrOf("preset_mode=auto"));
        assertEquals("mode", CaseParams.attrOf("mode=auto"));
        assertEquals("operation_mode", CaseParams.attrOf("operation_mode=eco"));
        assertEquals("", CaseParams.attrOf(""));
        assertTrue(CaseParams.match("preset_mode=auto", "auto"));
        assertFalse(CaseParams.match("preset_mode=auto", "on"));
    }
}

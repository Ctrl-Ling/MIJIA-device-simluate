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
 * 整机自动识别：一台净化器在 HA 里是七八个实体，要一次性对成 2:1/2:4/2:5/2:6/3:4/6:1/8:1。
 *
 * <p>最容易错的两处：童锁 switch 被当成电源（因为都是 switch），以及档位偏移算错
 * （HA 的 number 从 2 开始、米家从 0 开始，不补偏移就永远差两档）。
 */
public class DeviceAutoMapTest {

    /** 除醛仪形态的 spec：电源 2:1、模式 2:4、强效档位 2:5、强效净化 2:6、甲醛浓度 3:4、超标 6:1、童锁 8:1。 */
    private static MiotSpec dehumidifier() throws Exception {
        String spec = "{\"type\":\"urn:miot-spec-v2:device:air-purifier:0000A002:demo:1\","
                + "\"model\":\"xiaomi.airp.mp4\",\"description\":\"除醛仪\",\"services\":[{"
                + "\"iid\":2,\"type\":\"urn:miot-spec-v2:service:air-purifier:0000780B:demo:1\","
                + "\"description\":\"除醛仪\",\"properties\":["
                + "{\"iid\":1,\"type\":\"urn:miot-spec-v2:property:on:00000006:demo:1\",\"comment\":\"开关\","
                + "\"format\":\"bool\",\"access\":[\"read\",\"write\",\"notify\"]},"
                + "{\"iid\":4,\"type\":\"urn:miot-spec-v2:property:mode:00000008:demo:1\",\"comment\":\"工作模式\","
                + "\"format\":\"uint8\",\"access\":[\"read\",\"write\",\"notify\"],\"value-list\":["
                + "{\"value\":0,\"comment\":\"智能\"},{\"value\":3,\"comment\":\"睡眠\"},"
                + "{\"value\":5,\"comment\":\"母婴\"}]},"
                + "{\"iid\":5,\"type\":\"urn:miot-spec-v2:property:level:00000002:demo:1\",\"comment\":\"强效档位\","
                + "\"format\":\"uint8\",\"access\":[\"read\",\"write\"],\"value-range\":[0,2,1]},"
                + "{\"iid\":6,\"type\":\"urn:miot-spec-v2:property:on:00000006:demo:2\",\"comment\":\"强效净化\","
                + "\"format\":\"bool\",\"access\":[\"read\",\"write\",\"notify\"]}]},{"
                + "\"iid\":3,\"type\":\"urn:miot-spec-v2:service:environment:00007804:demo:1\","
                + "\"description\":\"环境\",\"properties\":["
                + "{\"iid\":4,\"type\":\"urn:miot-spec-v2:property:formaldehyde:0000000E:demo:1\",\"comment\":\"甲醛浓度\","
                + "\"format\":\"float\",\"access\":[\"read\",\"notify\"],\"unit\":\"mg/m3\"}]},{"
                + "\"iid\":6,\"type\":\"urn:miot-spec-v2:service:alarm:00007805:demo:1\","
                + "\"description\":\"报警\",\"properties\":["
                + "{\"iid\":1,\"type\":\"urn:miot-spec-v2:property:formaldehyde-over:0000000F:demo:1\",\"comment\":\"甲醛超标\","
                + "\"format\":\"uint8\",\"access\":[\"read\",\"notify\"],\"value-list\":["
                + "{\"value\":0,\"comment\":\"未超标\"},{\"value\":1,\"comment\":\"超标\"}]}]},{"
                + "\"iid\":8,\"type\":\"urn:miot-spec-v2:service:child-lock:00007806:demo:1\","
                + "\"description\":\"童锁\",\"properties\":["
                + "{\"iid\":1,\"type\":\"urn:miot-spec-v2:property:child-lock:00000010:demo:1\",\"comment\":\"童锁\","
                + "\"format\":\"bool\",\"access\":[\"read\",\"write\",\"notify\"]}]}]}";
        return new MiotSpec(new JSONObject(spec));
    }

    private static HaEntity ent(String id, String name, String state, String... kv) throws Exception {
        JSONObject a = new JSONObject();
        for (int i = 0; i + 1 < kv.length; i += 2) {
            if ("options".equals(kv[i])) {
                JSONArray arr = new JSONArray();
                for (String s : kv[i + 1].split("/")) arr.put(s);
                a.put("options", arr);
            } else if ("min".equals(kv[i]) || "max".equals(kv[i])) {
                a.put(kv[i], Double.parseDouble(kv[i + 1]));
            } else {
                a.put(kv[i], kv[i + 1]);
            }
        }
        return new HaEntity(id, name, state, a);
    }

    private static List<HaEntity> all() throws Exception {
        List<HaEntity> l = new ArrayList<HaEntity>();
        l.add(ent("switch.zhi_neng_chu_quan_yi_pro_max_dian_yuan", "智能除醛仪Pro Max 电源", "on"));
        l.add(ent("select.zhi_neng_chu_quan_yi_pro_max_gong_zuo_mo_shi",
                "智能除醛仪Pro Max 工作模式", "强效", "options", "智能/强效/母婴"));
        l.add(ent("number.zhi_neng_chu_quan_yi_pro_max_qiang_xiao_dang_wei",
                "智能除醛仪Pro Max 强效档位", "2", "min", "2", "max", "4"));
        l.add(ent("fan.zhi_neng_chu_quan_yi_pro_max_qiang_xiao_jing_hua",
                "智能除醛仪Pro Max 强效净化", "on"));
        l.add(ent("sensor.zhi_neng_chu_quan_yi_pro_max_jia_quan_nong_du",
                "智能除醛仪Pro Max 甲醛浓度", "24.0"));
        l.add(ent("binary_sensor.zhi_neng_chu_quan_yi_pro_max_jia_quan_chao_biao",
                "智能除醛仪Pro Max 甲醛超标", "off"));
        l.add(ent("switch.zhi_neng_chu_quan_yi_pro_max_tong_suo",
                "智能除醛仪Pro Max 童锁", "off"));
        // 干扰：邻居设备的电源，名字也像电源
        l.add(ent("switch.ke_ting_dian_yuan", "客厅 电源", "on"));
        return l;
    }

    private static JSONObject ruleOf(JSONArray arr, String prop) throws Exception {
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o != null && prop.equals(o.optString("prop"))) return o;
        }
        return null;
    }

    @Test
    public void mapsWholePurifierInOnePass() throws Exception {
        HaAutoMapper.DevicePlan plan = HaAutoMapper.proposeDevice(dehumidifier(), all());
        JSONArray arr = new JSONArray(plan.json);
        assertEquals(plan.json, 7, arr.length());

        assertEquals("switch.zhi_neng_chu_quan_yi_pro_max_dian_yuan",
                ruleOf(arr, "2:1").optString("entity"));
        assertEquals("select.zhi_neng_chu_quan_yi_pro_max_gong_zuo_mo_shi",
                ruleOf(arr, "2:4").optString("entity"));
        assertEquals("number.zhi_neng_chu_quan_yi_pro_max_qiang_xiao_dang_wei",
                ruleOf(arr, "2:5").optString("entity"));
        assertEquals("fan.zhi_neng_chu_quan_yi_pro_max_qiang_xiao_jing_hua",
                ruleOf(arr, "2:6").optString("entity"));
        assertEquals("sensor.zhi_neng_chu_quan_yi_pro_max_jia_quan_nong_du",
                ruleOf(arr, "3:4").optString("entity"));
        assertEquals("binary_sensor.zhi_neng_chu_quan_yi_pro_max_jia_quan_chao_biao",
                ruleOf(arr, "6:1").optString("entity"));
    }

    /** 童锁必须落到 8:1，绝不能被当成电源；电源也不能被邻居设备的开关抢走。 */
    @Test
    public void childLockDoesNotStealPower() throws Exception {
        HaAutoMapper.DevicePlan plan = HaAutoMapper.proposeDevice(dehumidifier(), all());
        JSONArray arr = new JSONArray(plan.json);
        JSONObject lock = ruleOf(arr, "8:1");
        assertNotNull(plan.json, lock);
        assertEquals("switch.zhi_neng_chu_quan_yi_pro_max_tong_suo", lock.optString("entity"));
        assertEquals("switch.turn_on", lock.optString("on"));
        assertEquals("switch.turn_off", lock.optString("off"));
    }

    /** HA number 的 min=2、米家 range 从 0 起：必须自动补 numOffset=2，否则永远差两档。 */
    @Test
    public void numberGetsOffsetFromEntityRange() throws Exception {
        HaAutoMapper.DevicePlan plan = HaAutoMapper.proposeDevice(dehumidifier(), all());
        JSONObject num = ruleOf(new JSONArray(plan.json), "2:5");
        assertEquals("number.set_value", num.optString("numService"));
        assertEquals("value", num.optString("numAttr"));
        assertEquals(2.0, num.optDouble("numOffset", 0d), 0.001);
    }

    /** 传感器与超标项只读：只回写米家，不下发 HA。 */
    @Test
    public void sensorsAreReadOnly() throws Exception {
        HaAutoMapper.DevicePlan plan = HaAutoMapper.proposeDevice(dehumidifier(), all());
        JSONArray arr = new JSONArray(plan.json);
        assertTrue(ruleOf(arr, "3:4").toString(), ruleOf(arr, "3:4").optString("numService").isEmpty());
        assertTrue(ruleOf(arr, "6:1").toString(), ruleOf(arr, "6:1").optString("numService").isEmpty());
    }

    /** 没认出来的属性要报出来，不能悄悄少一条。 */
    @Test
    public void reportsUnmatchedProps() throws Exception {
        MiotSpec spec = dehumidifier();
        List<HaEntity> onlyPower = new ArrayList<HaEntity>();
        onlyPower.add(ent("switch.zhi_neng_chu_quan_yi_pro_max_dian_yuan", "智能除醛仪Pro Max 电源", "on"));
        HaAutoMapper.DevicePlan plan = HaAutoMapper.proposeDevice(spec, onlyPower);
        JSONArray arr = new JSONArray(plan.json);
        assertEquals(1, arr.length());
        assertTrue(plan.notes.toString(), plan.notes.size() >= 5);
    }
}

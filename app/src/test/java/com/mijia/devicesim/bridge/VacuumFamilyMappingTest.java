package com.mijia.devicesim.bridge;

import com.mijia.devicesim.core.MiotSpec;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.util.List;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * 扫地机 / 加湿器 / 热水器的自动映射。
 *
 * <p>这三个品类之前在 {@code candidateDomains} 里根本没出现，选实体时用户看不到自己的
 * vacuum / humidifier / water_heater 实体，只能落到 switch 的一条电源规则上。
 * 这批用例盯住三件事：域能筛出来、服务名对得上 HA 的标准服务、能力对不上时给的是
 * 「不支持 + 原因」而不是一条会写坏状态的规则。
 */
public class VacuumFamilyMappingTest {

    private static MiotSpec spec(String service, String props) throws Exception {
        String json = "{\"type\":\"urn:miot-spec-v2:device:demo:0000A001:demo:1\","
                + "\"model\":\"demo." + service + "\",\"description\":\"demo\",\"services\":[{"
                + "\"iid\":2,\"type\":\"urn:miot-spec-v2:service:" + service + ":00007810:demo:1\","
                + "\"description\":\"demo\",\"properties\":[" + props + "]}]}";
        return new MiotSpec(new JSONObject(json));
    }

    private static String prop(int iid, String slug, String format, String access, String extra) {
        return "{\"iid\":" + iid + ",\"type\":\"urn:miot-spec-v2:property:" + slug + ":00000000:demo:1\","
                + "\"description\":\"" + slug + "\",\"format\":\"" + format + "\","
                + "\"access\":[" + access + "]" + (extra == null ? "" : "," + extra) + "}";
    }

    private static String onProp() {
        return "{\"iid\":1,\"type\":\"urn:miot-spec-v2:property:on:00000006:demo:1\",\"description\":\"开关\","
                + "\"format\":\"bool\",\"access\":[\"read\",\"write\",\"notify\"]}";
    }

    /** 扫地机 spec：1 = 工作状态（只读表）、2 = 清扫模式（可写表，101-106）。*/
    private static MiotSpec vacuum() throws Exception {
        String status = "{\"iid\":1,\"type\":\"urn:miot-spec-v2:property:status:00000000:demo:1\","
                + "\"description\":\"Status\",\"format\":\"uint8\",\"access\":[\"read\",\"notify\"],"
                + "\"value-list\":[{\"value\":1,\"description\":\"Idle\"},{\"value\":5,\"description\":\"Sweeping\"},"
                + "{\"value\":6,\"description\":\"Go Charging\"},{\"value\":8,\"description\":\"Charging\"}]}";
        String mode = "{\"iid\":2,\"type\":\"urn:miot-spec-v2:property:mode:00000000:demo:1\","
                + "\"description\":\"Mode\",\"format\":\"uint8\",\"access\":[\"read\",\"write\",\"notify\"],"
                + "\"value-list\":[{\"value\":101,\"description\":\"Silent\",\"comment\":\"静音\"},"
                + "{\"value\":102,\"description\":\"Basic\",\"comment\":\"标准\"},"
                + "{\"value\":103,\"description\":\"Strong\",\"comment\":\"强力\"},"
                + "{\"value\":104,\"description\":\"Full Speed\",\"comment\":\"全速\"}]}";
        return spec("vacuum", status + "," + mode);
    }

    private static HaAutoMapper.Proposal find(List<HaAutoMapper.Proposal> list, String title) {
        for (HaAutoMapper.Proposal p : list) if (title.equals(p.title)) return p;
        return null;
    }

    private static HaAutoMapper.Slot slotOf(HaAutoMapper.Proposal p, int mi) {
        for (HaAutoMapper.Slot s : p.slots) if (s.mi == mi) return s;
        return null;
    }

    private static JSONArray speeds(String... list) {
        JSONArray a = new JSONArray();
        for (String s : list) a.put(s);
        return a;
    }

    /** 清扫模式 ↔ vacuum.set_fan_speed：档位能按描述词对上，服务名和参数名必须准确。*/
    @Test
    public void vacuumModeMapsToSetFanSpeed() throws Exception {
        JSONObject attrs = new JSONObject();
        attrs.put("fan_speed_list", speeds("silent", "basic", "strong", "full_speed"));
        attrs.put("fan_speed", "silent");
        HaEntity e = new HaEntity("vacuum.roborock", "石头扫地机", "docked", attrs);

        List<HaAutoMapper.Proposal> ps = HaAutoMapper.propose(vacuum(), e);
        HaAutoMapper.Proposal mode = find(ps, "清扫模式");
        assertNotNull("扫地机应生成清扫模式规则", mode);
        assertEquals("vacuum.set_fan_speed", mode.numService);
        assertEquals("fan_speed", mode.numAttr);
        assertEquals("六个档位都要进 slots", 4, mode.slots.size());
        assertEquals("silent", slotOf(mode, 101).ha);

        // 扫地机常见的 spec 没有总开关：不该凭空造一条 turn_on/turn_off
        assertNull("没有开关属性就不该生成开关规则", find(ps, "开关"));
    }

    /** HA 没给 fan_speed_list：不能硬生成规则，要给不支持 + 原因。*/
    @Test
    public void vacuumWithoutFanSpeedListIsUnsupported() throws Exception {
        HaEntity e = new HaEntity("vacuum.roborock", "石头扫地机", "docked", new JSONObject());
        HaAutoMapper.Proposal mode = find(HaAutoMapper.propose(vacuum(), e), "清扫模式");
        assertNotNull(mode);
        assertFalse(mode.supported);
        assertTrue(mode.warning.contains("fan_speed_list"));
    }

    /** 只有工作状态、没有清扫模式的机型：给一条「未接」说明，绝不拼 enumMap。*/
    @Test
    public void vacuumWithoutModeReportsStatusUnconnected() throws Exception {
        String status = "{\"iid\":1,\"type\":\"urn:miot-spec-v2:property:status:00000000:demo:1\","
                + "\"description\":\"Status\",\"format\":\"uint8\",\"access\":[\"read\",\"notify\"],"
                + "\"value-list\":[{\"value\":1,\"description\":\"Idle\"}]}";
        HaEntity e = new HaEntity("vacuum.roborock", "石头扫地机", "docked", new JSONObject());
        List<HaAutoMapper.Proposal> ps = HaAutoMapper.propose(spec("vacuum", status), e);
        HaAutoMapper.Proposal p = find(ps, "工作状态（未接）");
        assertNotNull(p);
        assertFalse(p.supported);
        assertTrue(p.slots.isEmpty());
    }

    /** 加湿器：开关 + humidifier.set_humidity，目标湿度走 attributes.humidity。*/
    @Test
    public void humidifierMapsPowerAndTargetHumidity() throws Exception {
        String target = prop(2, "target-humidity", "uint8", "\"read\",\"write\"",
                "\"value-range\":[0.0,100.0,1.0]");
        String cur = prop(3, "relative-humidity", "uint8", "\"read\",\"notify\"", null);
        MiotSpec s = spec("humidifier", onProp() + "," + target + "," + cur);

        JSONObject attrs = new JSONObject();
        attrs.put("humidity", 55);
        attrs.put("current_humidity", 48);
        HaEntity e = new HaEntity("humidifier.xiaomi", "加湿器", "on", attrs);

        List<HaAutoMapper.Proposal> ps = HaAutoMapper.propose(s, e);
        HaAutoMapper.Proposal power = find(ps, "开关");
        assertEquals("humidifier.turn_on", power.on);
        assertEquals("humidifier.turn_off", power.off);

        HaAutoMapper.Proposal hum = find(ps, "设定湿度");
        assertNotNull(hum);
        assertEquals("humidifier.set_humidity", hum.numService);
        assertEquals("humidity", hum.numAttr);

        assertNotNull("当前湿度要有只读同步", find(ps, "当前湿度（仅同步）"));
    }

    /** 热水器：开关 + water_heater.set_temperature。*/
    @Test
    public void waterHeaterMapsPowerAndTargetTemp() throws Exception {
        String target = prop(2, "target-temperature", "float", "\"read\",\"write\"",
                "\"value-range\":[30.0,75.0,1.0]");
        MiotSpec s = spec("water-heater", onProp() + "," + target);

        JSONObject attrs = new JSONObject();
        attrs.put("temperature", 45);
        HaEntity e = new HaEntity("water_heater.viomi", "热水器", "on", attrs);

        List<HaAutoMapper.Proposal> ps = HaAutoMapper.propose(s, e);
        HaAutoMapper.Proposal power = find(ps, "开关");
        assertEquals("water_heater.turn_on", power.on);

        HaAutoMapper.Proposal temp = find(ps, "设定温度");
        assertNotNull(temp);
        assertEquals("water_heater.set_temperature", temp.numService);
        assertEquals("temperature", temp.numAttr);
    }

    /** 预筛：服务类型要能把三个域带出来，否则用户在选择器里根本看不到这些实体。*/
    @Test
    public void candidateDomainsIncludeTheThreeNewFamilies() throws Exception {
        String on = onProp();
        Set<String> vac = HaAutoMapper.candidateDomains(vacuum());
        assertTrue("扫地机要进 vacuum 候选", vac.contains("vacuum"));

        Set<String> hum = HaAutoMapper.candidateDomains(spec("humidifier", on));
        assertTrue(hum.contains("humidifier"));
        assertTrue(hum.contains("climate"));

        Set<String> wh = HaAutoMapper.candidateDomains(spec("water-heater", on));
        assertTrue(wh.contains("water_heater"));

        // 普通插座不能被误判成这三个品类
        Set<String> plug = HaAutoMapper.candidateDomains(spec("plug", on));
        assertFalse(plug.contains("vacuum"));
        assertFalse(plug.contains("humidifier"));
        assertFalse(plug.contains("water_heater"));
    }
}

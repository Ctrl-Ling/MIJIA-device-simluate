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
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * 灯 / 风扇 / 窗帘 / 媒体 / 传感器这几条映射分支的单测。
 * 这些分支出错的表现都很隐蔽：音量差 100 倍、窗帘把「暂停」当「关」、色温按 mired 硬塞进 K。
 */
public class HaAutoMapperBranchTest {

    /** 拼一个单 service 的 spec，properties 由调用方给 JSON 片段。 */
    private static MiotSpec spec(String device, String model, String props) throws Exception {
        String json = "{\"type\":\"urn:miot-spec-v2:device:" + device + ":0000A001:" + model + ":1\","
                + "\"model\":\"" + model + "\",\"description\":\"demo\",\"services\":[{"
                + "\"iid\":2,\"type\":\"urn:miot-spec-v2:service:" + device + ":0000780A:" + model + ":1\","
                + "\"description\":\"demo\",\"properties\":[" + props + "]}]}";
        return new MiotSpec(new JSONObject(json));
    }

    private static String prop(int iid, String slug, String format, String extra) {
        return "{\"iid\":" + iid + ",\"type\":\"urn:miot-spec-v2:property:" + slug + ":00000000:demo:1\","
                + "\"description\":\"" + slug + "\",\"format\":\"" + format + "\","
                + "\"access\":[\"read\",\"write\",\"notify\"]" + (extra == null ? "" : "," + extra) + "}";
    }

    private static String ro(int iid, String slug, String format) {
        return "{\"iid\":" + iid + ",\"type\":\"urn:miot-spec-v2:property:" + slug + ":00000000:demo:1\","
                + "\"description\":\"" + slug + "\",\"format\":\"" + format + "\","
                + "\"access\":[\"read\",\"notify\"]}";
    }

    private static HaEntity entity(String id, String state, String attrsJson) throws Exception {
        return new HaEntity(id, id, state, new JSONObject(attrsJson));
    }

    private static HaAutoMapper.Proposal find(List<HaAutoMapper.Proposal> list, String title) {
        for (HaAutoMapper.Proposal p : list) if (title.equals(p.title)) return p;
        return null;
    }

    /** 米家亮度是 0-100 数值区间时，不能按挡位折算，要走 brightness_pct 直读直发。 */
    @Test
    public void lightBrightnessRangeUsesBrightnessPct() throws Exception {
        MiotSpec s = spec("light", "demo.light",
                prop(1, "on", "bool", null)
                        + "," + prop(2, "brightness", "uint8", "\"value-range\":[1.0,100.0,1.0]"));
        HaEntity e = entity("light.demo", "on", "{\"supported_color_modes\":[\"brightness\"]}");
        HaAutoMapper.Proposal b = find(HaAutoMapper.propose(s, e), "亮度");
        assertNotNull(b);
        assertTrue(b.supported);
        assertEquals("brightness_pct", b.attr);
        assertEquals("light.turn_on", b.numService);
        assertEquals("brightness_pct", b.numAttr);
        assertTrue("区间亮度不该生成挡位表", b.slots.isEmpty());
    }

    /** 米家色温是开尔文，HA 只给 mired（color_temp）：两者不是线性关系，必须拒绝而不是硬映射。 */
    @Test
    public void lightColorTempRejectsMiredOnlyEntity() throws Exception {
        MiotSpec s = spec("light", "demo.ct_light",
                prop(1, "on", "bool", null)
                        + "," + prop(2, "color-temperature", "uint16", "\"value-range\":[2700.0,6500.0,1.0]"));
        HaEntity mired = entity("light.demo", "on",
                "{\"supported_color_modes\":[\"color_temp\"],\"color_temp\":370}");
        HaAutoMapper.Proposal ct = find(HaAutoMapper.propose(s, mired), "色温");
        assertNotNull(ct);
        assertFalse("mired 只能拒绝", ct.supported);
        assertTrue(ct.warning.contains("mired"));

        HaEntity kelvin = entity("light.demo", "on",
                "{\"supported_color_modes\":[\"color_temp\"],\"color_temp_kelvin\":3000}");
        HaAutoMapper.Proposal good = find(HaAutoMapper.propose(s, kelvin), "色温");
        assertNotNull(good);
        assertTrue(good.supported);
        assertEquals("color_temp_kelvin", good.attr);
    }

    /** 风扇实体有 preset_modes、米家是固定挡位：走 set_preset_mode，槽位要按名次对上 low/medium/high。 */
    @Test
    public void fanWithPresetsUsesPresetMode() throws Exception {
        MiotSpec s = spec("fan", "demo.fan",
                prop(1, "on", "bool", null)
                        + "," + prop(2, "fan-level", "uint8", "\"value-list\":["
                        + "{\"value\":1,\"description\":\"低\"},{\"value\":2,\"description\":\"中\"},"
                        + "{\"value\":3,\"description\":\"高\"}]"));
        HaEntity e = entity("fan.demo", "on",
                "{\"preset_modes\":[\"low\",\"medium\",\"high\"],\"preset_mode\":\"low\"}");
        HaAutoMapper.Proposal fan = find(HaAutoMapper.propose(s, e), "风速");
        assertNotNull(fan);
        assertEquals("fan.set_preset_mode", fan.numService);
        assertEquals("preset_mode", fan.numAttr);
        assertEquals("低挡应裸对 low", "low", fan.slots.get(0).ha);
        assertEquals("中挡应裸对 medium", "medium", fan.slots.get(1).ha);
        assertEquals("高挡应裸对 high", "high", fan.slots.get(2).ha);
    }

    /** 米家无极风速 + HA 百分比：直接 1:1 透传，不能生成挡位表。 */
    @Test
    public void fanWideRangePassesPercentageThrough() throws Exception {
        MiotSpec s = spec("fan", "demo.fan2",
                prop(1, "on", "bool", null)
                        + "," + prop(2, "fan-level", "uint8", "\"value-range\":[0.0,100.0,1.0]"));
        HaEntity e = entity("fan.demo2", "on",
                "{\"percentage\":42,\"percentage_step\":1}");
        List<HaAutoMapper.Proposal> ps = HaAutoMapper.propose(s, e);
        HaAutoMapper.Proposal fan = find(ps, "风速");
        assertNotNull(fan);
        assertEquals("percentage", fan.attr);
        assertEquals("fan.set_percentage", fan.numService);
        assertEquals("percentage", fan.numAttr);
        assertTrue("无极区间不该生成挡位表", fan.slots.isEmpty());
    }

    /** 窗帘：开合度走 position；开关的三态（open/closed/opening/closing）必须靠 enumMap 归到 1/0。 */
    @Test
    public void coverMapsPositionAndTriStateEnum() throws Exception {
        MiotSpec s = spec("curtain", "demo.curtain",
                prop(1, "on", "bool", null)
                        + "," + prop(2, "position", "uint8", "\"value-range\":[0.0,100.0,1.0]"));
        HaEntity e = entity("cover.demo", "open", "{\"current_position\":35}");
        List<HaAutoMapper.Proposal> ps = HaAutoMapper.propose(s, e);
        HaAutoMapper.Proposal pos = find(ps, "开合度");
        assertNotNull(pos);
        assertEquals("current_position", pos.attr);
        assertEquals("cover.set_cover_position", pos.numService);
        assertEquals("position", pos.numAttr);
        HaAutoMapper.Proposal onoff = find(ps, "开/关");
        assertNotNull(onoff);
        assertEquals("cover.open_cover", onoff.on);
        assertEquals("cover.close_cover", onoff.off);
        assertTrue("opening/closing 也要落到 1/0",
                onoff.enumMap.contains("1:opening") && onoff.enumMap.contains("0:closing"));
    }

    /** 音量：米家 0-100 ↔ HA 0-1，numScale 必须 0.01；写成 1 就是音量放大 100 倍。 */
    @Test
    public void mediaVolumeScaleIsOneHundredth() throws Exception {
        MiotSpec s = spec("speaker", "demo.speaker",
                prop(1, "volume", "uint8", "\"value-range\":[0.0,100.0,1.0]"));
        HaEntity e = entity("media_player.demo", "playing", "{\"volume_level\":0.35}");
        List<HaAutoMapper.Proposal> ps = HaAutoMapper.propose(s, e);
        HaAutoMapper.Proposal vol = find(ps, "音量");
        assertNotNull(vol);
        assertEquals("volume_level", vol.attr);
        assertEquals("media_player.volume_set", vol.numService);
        assertEquals(0.01d, vol.numScale, 1e-9);
    }

    /** 传感器只做单向同步：必须 readOnly，且生成 JSON 里不能带任何下发服务。 */
    @Test
    public void sensorIsReadOnlyAndFallsBackOnUnavailable() throws Exception {
        MiotSpec s = spec("sensor", "demo.sensor",
                ro(1, "temperature", "float") + "," + ro(2, "relative-humidity", "uint8"));
        HaEntity e = entity("sensor.demo_temp", "unavailable",
                "{\"device_class\":\"temperature\",\"unit_of_measurement\":\"°C\"}");
        List<HaAutoMapper.Proposal> ps = HaAutoMapper.propose(s, e);
        assertEquals("一个实体只该出一条同步规则", 1, ps.size());
        HaAutoMapper.Proposal p = ps.get(0);
        assertTrue(p.readOnly);
        assertTrue("不可用时要提示", p.warning.contains("不可用"));
        JSONObject json = p.toJson();
        assertFalse("只读同步不能有下发入口", json.has("numService") || json.has("on") || json.has("off"));
        assertEquals("2:1", p.prop);
    }

    /** device_class 对不上时不瞎猜：宁可不生成，也不要拿温度属性去接一个湿度实体。 */
    @Test
    public void sensorWithoutKnownDeviceClassProducesNothing() throws Exception {
        MiotSpec s = spec("sensor", "demo.sensor2", ro(1, "illumination", "uint16"));
        HaEntity e = entity("sensor.demo_lux", "12",
                "{\"device_class\":\"illuminance\",\"unit_of_measurement\":\"lx\"}");
        assertTrue(HaAutoMapper.propose(s, e).isEmpty());
        assertNull(find(HaAutoMapper.propose(s, e), "亮度"));
    }
}

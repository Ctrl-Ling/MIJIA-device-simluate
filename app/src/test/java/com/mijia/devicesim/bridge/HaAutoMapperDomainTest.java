package com.mijia.devicesim.bridge;

import com.mijia.devicesim.core.MiotSpec;

import org.json.JSONObject;
import org.junit.Test;

import java.util.Set;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * 能力预筛：决定「选 HA 实体」列表里这台设备能挑哪些域。
 * 筛少了→用户找不到自己的实体；筛多了→选进去才发现映射不出来。
 */
public class HaAutoMapperDomainTest {

    private static MiotSpec spec(String device, String props) throws Exception {
        String json = "{\"type\":\"urn:miot-spec-v2:device:" + device + ":0000A001:demo:1\","
                + "\"model\":\"demo." + device + "\",\"description\":\"demo\",\"services\":[{"
                + "\"iid\":2,\"type\":\"urn:miot-spec-v2:service:" + device + ":0000780A:demo:1\","
                + "\"properties\":[" + props + "]}]}";
        return new MiotSpec(new JSONObject(json));
    }

    private static String prop(int iid, String slug, String format, String access) {
        return "{\"iid\":" + iid + ",\"type\":\"urn:miot-spec-v2:property:" + slug + ":00000000:demo:1\","
                + "\"description\":\"" + slug + "\",\"format\":\"" + format + "\","
                + "\"access\":[" + access + "]}";
    }

    /**
     * 只有开关的插座：只要开关语义通用（turn_on/turn_off），灯/空调/风扇/窗帘/媒体都能接，
     * 所以候选里出现它们是设计意图；但绝不该出现在传感器候选里（传感器要 device_class）。
     */
    @Test
    public void powerOnlyPlugOffersEverySwitchableDomainButNotSensor() throws Exception {
        MiotSpec s = spec("plug", prop(1, "on", "bool", "\"read\",\"write\",\"notify\""));
        Set<String> d = HaAutoMapper.candidateDomains(s);
        for (String domain : new String[]{"switch", "light", "climate", "fan", "cover", "media_player"}) {
            assertTrue("纯开关应能接上 " + domain, d.contains(domain));
        }
        assertFalse("纯开关不该出现在传感器里", d.contains("sensor"));
    }

    /** 带风速的设备（风扇/净化器/油烟机）要同时出现在 climate（空调风）和 fan（风扇）两边。 */
    @Test
    public void fanLevelOffersBothClimateAndFan() throws Exception {
        MiotSpec s = spec("fan", prop(1, "on", "bool", "\"read\",\"write\"")
                + "," + prop(2, "fan-level", "uint8", "\"read\",\"write\""));
        Set<String> d = HaAutoMapper.candidateDomains(s);
        assertTrue(d.contains("fan"));
        assertTrue("空调也靠 fan-level 当风速", d.contains("climate"));
    }

    /** 只读温湿度传感器：要进 sensor，也要能当空调/温控的回读实体（climate）。 */
    @Test
    public void readonlyHumidityOffersSensorAndClimate() throws Exception {
        MiotSpec s = spec("sensor", prop(1, "relative-humidity", "uint8", "\"read\",\"notify\"")
                + "," + prop(2, "temperature", "float", "\"read\",\"notify\""));
        Set<String> d = HaAutoMapper.candidateDomains(s);
        assertTrue(d.contains("sensor"));
        assertTrue(d.contains("climate"));
        assertFalse("传感器不该被当成开关", d.contains("switch"));
    }

    /** 空 spec 不能崩也不能瞎给候选。 */
    @Test
    public void emptySpecYieldsEmptySet() {
        assertTrue(HaAutoMapper.candidateDomains(null).isEmpty());
    }
}

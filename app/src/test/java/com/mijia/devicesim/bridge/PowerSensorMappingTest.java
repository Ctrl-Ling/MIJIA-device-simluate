package com.mijia.devicesim.bridge;

import com.mijia.devicesim.core.MiotSpec;

import org.json.JSONObject;
import org.junit.Test;

import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * HA 功率 / 耗电量属性的自动映射（v503 引入，v506 移除上报道具后保留）。
 *
 * <p>盯两件事：一是 HA 的 power 传感器以前归到 {@code Kind.OTHER} 直接返回 null，取不到属性；
 * 二是米家的「耗电量」（power-consumption）不能被当成电池剩余电量——中文名就叫耗电量，
 * 判 BATTERY 的条件里也含「电量」，顺序写反就串了。
 */
public class PowerSensorMappingTest {

    private static MiotSpec propSpec(String props) throws Exception {
        String json = "{\"type\":\"urn:miot-spec-v2:device:plug:0000A001:demo:1\","
                + "\"model\":\"demo.plug\",\"description\":\"demo\",\"services\":[{"
                + "\"iid\":2,\"type\":\"urn:miot-spec-v2:service:plug:0000780A:demo:1\","
                + "\"properties\":[" + props + "]}]}";
        return new MiotSpec(new JSONObject(json));
    }

    @Test
    public void consumptionIsNotMistakenForBattery() throws Exception {
        MiotSpec s = propSpec(
                "{\"iid\":1,\"type\":\"urn:miot-spec-v2:property:power-consumption:00000000:demo:1\","
                        + "\"description\":\"耗电量\",\"comment\":\"耗电量\",\"format\":\"float\","
                        + "\"access\":[\"read\",\"notify\"],\"unit\":\"kWh\"}");
        JSONObject attrs = new JSONObject();
        attrs.put("device_class", "energy");
        attrs.put("unit_of_measurement", "kWh");
        HaEntity e = new HaEntity("sensor.plug_energy", "插座耗电", "1.23", attrs);

        List<HaAutoMapper.Proposal> ps = HaAutoMapper.propose(s, e);
        assertEquals(1, ps.size());
        assertEquals("耗电量（仅同步）", ps.get(0).title);
        assertTrue(ps.get(0).readOnly);
    }

    @Test
    public void powerSensorMapsToElectricPower() throws Exception {
        MiotSpec s = propSpec(
                "{\"iid\":1,\"type\":\"urn:miot-spec-v2:property:on:00000006:demo:1\",\"description\":\"开关\","
                        + "\"format\":\"bool\",\"access\":[\"read\",\"write\",\"notify\"]},"
                        + "{\"iid\":2,\"type\":\"urn:miot-spec-v2:property:electric-power:00000000:demo:1\","
                        + "\"description\":\"功率\",\"comment\":\"功率\",\"format\":\"float\","
                        + "\"access\":[\"read\",\"notify\"],\"unit\":\"W\"}");
        JSONObject attrs = new JSONObject();
        attrs.put("device_class", "power");
        attrs.put("unit_of_measurement", "W");
        HaEntity e = new HaEntity("sensor.plug_power", "插座功率", "42.5", attrs);

        List<HaAutoMapper.Proposal> ps = HaAutoMapper.propose(s, e);
        assertEquals(1, ps.size());
        assertEquals("功率（仅同步）", ps.get(0).title);
        assertTrue(ps.get(0).readOnly);
    }
}

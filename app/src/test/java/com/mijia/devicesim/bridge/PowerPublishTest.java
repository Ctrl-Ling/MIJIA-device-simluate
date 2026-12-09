package com.mijia.devicesim.bridge;

import com.mijia.devicesim.core.MiotSpec;

import org.json.JSONObject;
import org.junit.Test;

import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * v503：状态上报到 HA 的纯逻辑 + 功率/耗电量属性识别。
 *
 * <p>上报这部分只在后台线程发 HTTP，能在 JVM 里测的就是三个纯函数：实体名怎么拼、
 * 哪些属性该报、报出去带什么 device_class。另外盯住一个容易踩的坑：
 * 米家的「耗电量」（power-consumption）不能被当成电池剩余电量。
 */
public class PowerPublishTest {

    private static MiotSpec propSpec(String props) throws Exception {
        String json = "{\"type\":\"urn:miot-spec-v2:device:plug:0000A001:demo:1\","
                + "\"model\":\"demo.plug\",\"description\":\"demo\",\"services\":[{"
                + "\"iid\":2,\"type\":\"urn:miot-spec-v2:service:plug:0000780A:demo:1\","
                + "\"properties\":[" + props + "]}]}";
        return new MiotSpec(new JSONObject(json));
    }

    @Test
    public void entityIdIsStableAndSanitized() {
        assertEquals("sensor.mijia_sim_123456_2_1", HaPublish.entityId("123456", 2, 1));
        assertEquals("sensor.mijia_sim_ab_c_2_1", HaPublish.entityId("ab.c", 2, 1));
        assertEquals("sensor.mijia_sim__2_1", HaPublish.entityId(null, 2, 1));
    }

    @Test
    public void deviceClassFollowsUnit() {
        assertEquals("temperature", HaPublish.deviceClassOf("celsius", "temperature"));
        assertEquals("temperature", HaPublish.deviceClassOf("℃", "temperature"));
        assertEquals("humidity", HaPublish.deviceClassOf("%", "relative-humidity"));
        // HA 的电池实体就是 device_class=battery 配 % 单位
        assertEquals("battery", HaPublish.deviceClassOf("%", "battery-level"));
        assertEquals("", HaPublish.deviceClassOf("%", "fan-level"));
        assertEquals("power", HaPublish.deviceClassOf("W", "electric-power"));
        assertEquals("energy", HaPublish.deviceClassOf("kWh", "power-consumption"));
        assertEquals("voltage", HaPublish.deviceClassOf("V", "voltage"));
        assertEquals("battery", HaPublish.deviceClassOf("", "battery-level"));
        assertEquals("", HaPublish.deviceClassOf("档", "fan-level"));
    }

    @Test
    public void stateClassIsTotalIncreasingOnlyForEnergy() {
        assertEquals("total_increasing", HaPublish.stateClassOf("energy"));
        assertEquals("measurement", HaPublish.stateClassOf("power"));
        assertEquals("measurement", HaPublish.stateClassOf("temperature"));
    }

    /** 只报有单位的数值；带单位但值是枚举（风速档位）不报，布尔/开关不报。*/
    @Test
    public void onlyNumericWithUnitIsPublished() throws Exception {
        MiotSpec s = propSpec(
                "{\"iid\":1,\"type\":\"urn:miot-spec-v2:property:on:00000006:demo:1\",\"description\":\"开关\","
                        + "\"format\":\"bool\",\"access\":[\"read\",\"write\",\"notify\"]},"
                        + "{\"iid\":2,\"type\":\"urn:miot-spec-v2:property:electric-power:00000000:demo:1\","
                        + "\"description\":\"功率\",\"format\":\"float\",\"access\":[\"read\",\"notify\"],"
                        + "\"unit\":\"W\"},"
                        + "{\"iid\":3,\"type\":\"urn:miot-spec-v2:property:fan-level:00000000:demo:1\","
                        + "\"description\":\"风速\",\"format\":\"uint8\",\"access\":[\"read\",\"write\"],"
                        + "\"unit\":\"档\",\"value-list\":[{\"value\":0,\"description\":\"自动\"}]},"
                        + "{\"iid\":4,\"type\":\"urn:miot-spec-v2:property:battery-level:00000000:demo:1\","
                        + "\"description\":\"电池电量\",\"format\":\"uint8\",\"access\":[\"read\",\"notify\"],"
                        + "\"value-range\":[0.0,100.0,1.0]}");
        boolean power = false, battery = false, level = false, on = false;
        for (MiotSpec.Prop p : s.allProps()) {
            if (p.iid == 2) power = HaPublish.publishable(p);
            if (p.iid == 3) level = HaPublish.publishable(p);
            if (p.iid == 4) battery = HaPublish.publishable(p);
            if (p.iid == 1) on = HaPublish.publishable(p);
        }
        assertTrue("功率有单位，要报", power);
        assertTrue("电池电量要报", battery);
        assertFalse("带单位但是枚举档位，不报", level);
        assertFalse("开关不报", on);
    }

    /** 米家「耗电量」不能被当成电池剩余电量：BATTERY 的判断必须排在其后。*/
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
        HaAutoMapper.Proposal p = ps.get(0);
        assertNotNull(p);
        assertEquals("耗电量（仅同步）", p.title);
        assertTrue(p.readOnly);
    }

    /** HA 的 power 传感器要能对上米家的功率属性（以前归成 OTHER 直接返回 null）。*/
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

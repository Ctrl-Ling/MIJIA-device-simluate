package com.mijia.devicesim.bridge;

import com.mijia.devicesim.core.MiotSpec;
import com.mijia.devicesim.core.SimDevice;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * v683：同型号多台「各配各的」。
 *
 * <p>要守住的两件事：① 两台同型号设备不会双双绑到同一个实体上；
 * ② 已经属于别的设备的实体不再被抢走。</p>
 */
public class SameModelRemapTest {

    private static HaEntity climate(String id, String name) {
        JSONObject a = new JSONObject();
        try {
            a.put("friendly_name", name);
            a.put("hvac_modes", new JSONArray(Arrays.asList("off", "cool", "heat")));
            a.put("min_temp", 16);
            a.put("max_temp", 30);
            a.put("temperature", 26);
            a.put("current_temperature", 27);
        } catch (Exception ignored) {
        }
        return new HaEntity(id, name, "cool", a);
    }

    private static MiotSpec airSpec() {
        String json = "{"
                + "\"type\":\"urn:miot-spec-v2:device:air-conditioner:0000A004:xiaomi-airc-3rf1rl:1\","
                + "\"services\":[{\"iid\":2,\"type\":\"urn:miot-spec-v2:service:air-conditioner:0000780A\","
                + "\"properties\":["
                + "{\"iid\":1,\"type\":\"urn:miot-spec-v2:property:on:00000006\",\"format\":\"bool\",\"access\":[\"read\",\"write\"]},"
                + "{\"iid\":4,\"type\":\"urn:miot-spec-v2:property:mode:00000008\",\"format\":\"uint8\",\"access\":[\"read\",\"write\"],"
                + "\"value-list\":[{\"value\":0,\"description\":\"auto\"},{\"value\":2,\"description\":\"cool\"},{\"value\":3,\"description\":\"heat\"}]},"
                + "{\"iid\":5,\"type\":\"urn:miot-spec-v2:property:target-temperature:00000021\",\"format\":\"float\",\"access\":[\"read\",\"write\"],"
                + "\"value-range\":[16,30,1]},"
                + "{\"iid\":6,\"type\":\"urn:miot-spec-v2:property:temperature:00000020\",\"format\":\"float\",\"access\":[\"read\"]}"
                + "]}]}";
        try {
            return new MiotSpec(new JSONObject(json));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static SimDevice dev(String did, String name, String room) {
        SimDevice d = new SimDevice();
        d.did = did;
        d.name = name;
        d.roomName = room;
        d.model = "xiaomi.airc.3rf1rl";
        return d;
    }

    private static List<String> entitiesIn(String json) {
        List<String> out = new ArrayList<>();
        try {
            JSONArray a = new JSONArray(json);
            for (int i = 0; i < a.length(); i++) {
                String e = a.optJSONObject(i).optString("entity", "");
                if (!e.trim().isEmpty()) out.add(e);
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    @Test
    public void 两台同型号不会绑到同一个实体() {
        List<HaEntity> all = new ArrayList<>();
        all.add(climate("climate.ke_ting", "客厅中央空调"));
        all.add(climate("climate.zhu_wo", "主卧中央空调"));

        List<SimDevice> targets = new ArrayList<>();
        targets.add(dev("1", "主卧中央空调", "主卧"));
        targets.add(dev("2", "客厅中央空调", "客厅"));

        List<SameModelRemap.Plan> plans = SameModelRemap.planAll(
                airSpec(), all, targets, new HashSet<String>());
        assertFalse(plans.isEmpty());

        List<java.util.Set<String>> sets = new ArrayList<>();
        for (SameModelRemap.Plan p : plans) sets.add(new HashSet<>(entitiesIn(p.json)));
        assertEquals(2, sets.size());
        for (int i = 0; i < sets.size(); i++) {
            for (int j = i + 1; j < sets.size(); j++) {
                for (String e : sets.get(i)) {
                    assertFalse("同一实体不该同时属于两台：" + e, sets.get(j).contains(e));
                }
            }
        }
    }

    @Test
    public void 名字对得上时优先给自己那路() {
        List<HaEntity> all = new ArrayList<>();
        all.add(climate("climate.ke_ting", "客厅中央空调"));
        all.add(climate("climate.zhu_wo", "主卧中央空调"));

        List<SimDevice> targets = new ArrayList<>();
        targets.add(dev("1", "主卧中央空调", "主卧"));

        List<SameModelRemap.Plan> plans = SameModelRemap.planAll(
                airSpec(), all, targets, new HashSet<String>());
        assertEquals(1, plans.size());
        assertTrue(plans.get(0).json.contains("climate.zhu_wo"));
        assertFalse(plans.get(0).json.contains("climate.ke_ting"));
    }

    @Test
    public void 别人占着的实体不去抢() {
        List<HaEntity> all = new ArrayList<>();
        all.add(climate("climate.ke_ting", "客厅中央空调"));
        all.add(climate("climate.ci_wo", "次卧中央空调"));

        List<SimDevice> targets = new ArrayList<>();
        targets.add(dev("1", "次卧中央空调", "次卧"));
        HashSet<String> taken = new HashSet<>();
        taken.add("climate.ke_ting");

        List<SameModelRemap.Plan> plans = SameModelRemap.planAll(airSpec(), all, targets, taken);
        assertEquals(1, plans.size());
        assertTrue(plans.get(0).json.contains("climate.ci_wo"));
        assertFalse(plans.get(0).json.contains("climate.ke_ting"));
    }

    @Test
    public void 没有可用实体就不动它() {
        List<SimDevice> targets = new ArrayList<>();
        targets.add(dev("1", "次卧中央空调", "次卧"));
        List<SameModelRemap.Plan> plans = SameModelRemap.planAll(
                airSpec(), new ArrayList<HaEntity>(), targets, new HashSet<String>());
        assertTrue(plans.isEmpty());
    }
}

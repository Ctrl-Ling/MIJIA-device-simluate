package com.mijia.devicesim.bridge;

import com.mijia.devicesim.core.MiotSpec;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.lang.reflect.Constructor;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * v510：自动映射的六处补齐。
 *
 * <ol>
 *   <li>整机识别不再覆盖手工规则（mergeJson）；</li>
 *   <li>实体预筛补 input_boolean / input_number / input_select；</li>
 *   <li>HA 百分比值比米家档位少时，生成阶段就并档，不留两个档同落点；</li>
 *   <li>开关实体按名字落位，童锁不再配成总电源；</li>
 *   <li>没有 device_class 的 binary_sensor 也能配只读同步；</li>
 *   <li>同一品类有多条属性时按实体名择优。</li>
 * </ol>
 */
public class AutoMapV510Test {

    private static MiotSpec spec() throws Exception {
        String json = "{\"type\":\"urn:miot-spec-v2:device:air-purifier:0000A002:demo:1\","
                + "\"model\":\"demo.purifier\",\"description\":\"除醛仪\",\"services\":[{"
                + "\"iid\":2,\"type\":\"urn:miot-spec-v2:service:air-purifier:0000780B:demo:1\","
                + "\"description\":\"除醛仪\",\"properties\":["
                + "{\"iid\":1,\"type\":\"urn:miot-spec-v2:property:on:00000006:demo:1\",\"comment\":\"开关\","
                + "\"format\":\"bool\",\"access\":[\"read\",\"write\",\"notify\"]},"
                + "{\"iid\":7,\"type\":\"urn:miot-spec-v2:property:volume:00000013:demo:1\",\"comment\":\"音量\","
                + "\"format\":\"uint8\",\"access\":[\"read\",\"write\"],\"value-range\":[0,100,1]},"
                + "{\"iid\":5,\"type\":\"urn:miot-spec-v2:property:level:00000002:demo:1\",\"comment\":\"强效档位\","
                + "\"format\":\"uint8\",\"access\":[\"read\",\"write\"],\"value-range\":[0,2,1]},"
                + "{\"iid\":4,\"type\":\"urn:miot-spec-v2:property:mode:00000008:demo:1\",\"comment\":\"工作模式\","
                + "\"format\":\"uint8\",\"access\":[\"read\",\"write\"],\"value-list\":["
                + "{\"value\":0,\"comment\":\"智能\"},{\"value\":3,\"comment\":\"睡眠\"}]}]},{"
                + "\"iid\":8,\"type\":\"urn:miot-spec-v2:service:child-lock:00007806:demo:1\","
                + "\"description\":\"童锁\",\"properties\":["
                + "{\"iid\":1,\"type\":\"urn:miot-spec-v2:property:child-lock:00000010:demo:1\",\"comment\":\"童锁\","
                + "\"format\":\"bool\",\"access\":[\"read\",\"write\",\"notify\"]}]},{"
                + "\"iid\":6,\"type\":\"urn:miot-spec-v2:service:alarm:00007805:demo:1\","
                + "\"description\":\"报警\",\"properties\":["
                + "{\"iid\":1,\"type\":\"urn:miot-spec-v2:property:formaldehyde-over:0000000F:demo:1\","
                + "\"comment\":\"甲醛超标\",\"format\":\"uint8\",\"access\":[\"read\",\"notify\"],"
                + "\"value-list\":[{\"value\":0,\"comment\":\"未超标\"},{\"value\":1,\"comment\":\"超标\"}]}]}]}";
        return new MiotSpec(new JSONObject(json));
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

    /* ---------- 1. 整机识别合并而不是覆盖 ---------- */

    @Test
    public void mergeJsonKeepsManualRulesAndOverwritesSameProp() throws Exception {
        String existing = "[{\"prop\":\"2:1\",\"entity\":\"switch.hand_made\",\"on\":\"switch.turn_on\"},"
                + "{\"prop\":\"8:1\",\"entity\":\"switch.tong_suo\"}]";
        String generated = "[{\"prop\":\"2:1\",\"entity\":\"switch.auto\"}]";

        HaAutoMapper.MergeResult mr = HaAutoMapper.mergeJson(existing, generated);
        JSONArray out = new JSONArray(mr.json);

        assertEquals("同名 prop 必须被本次生成覆盖", 2, out.length());
        assertEquals(1, mr.kept);
        assertEquals(1, mr.generated);
        JSONObject power = out.getJSONObject(0);
        assertEquals("8:1", power.optString("prop"));
        assertEquals("switch.auto", out.getJSONObject(1).optString("entity"));
    }

    @Test
    public void mergeJsonFallsBackWhenExistingIsBroken() throws Exception {
        HaAutoMapper.MergeResult mr = HaAutoMapper.mergeJson("{不是数组", "[{\"prop\":\"2:1\",\"entity\":\"switch.auto\"}]");
        assertEquals(0, mr.kept);
        assertEquals(1, new JSONArray(mr.json).length());
    }

    /* ---------- 2. 实体预筛补 input_* ---------- */

    @Test
    public void candidateDomainsIncludeInputVariants() throws Exception {
        Set<String> d = HaAutoMapper.candidateDomains(spec());
        assertTrue(d.toString(), d.contains("switch"));
        assertTrue(d.toString(), d.contains("input_boolean"));
        assertTrue(d.toString(), d.contains("number"));
        assertTrue(d.toString(), d.contains("input_number"));
        assertTrue(d.toString(), d.contains("select"));
        assertTrue(d.toString(), d.contains("input_select"));
    }

    /* ---------- 3. 百分比值不够时生成阶段就并档 ---------- */

    private static MiotSpec.Prop prop9() throws Exception {
        JSONObject o = new JSONObject();
        o.put("iid", 2);
        o.put("format", "uint8");
        o.put("access", new JSONArray().put("read").put("write").put("notify"));
        JSONArray vl = new JSONArray();
        for (int i = 1; i <= 9; i++) {
            vl.put(new JSONObject().put("value", i).put("description", "Level " + i)
                    .put("comment", i + "档"));
        }
        o.put("value-list", vl);
        Constructor<MiotSpec.Prop> c = MiotSpec.Prop.class.getDeclaredConstructor(int.class, JSONObject.class);
        c.setAccessible(true);
        return c.newInstance(2, o);
    }

    @Test
    public void nineGearsIntoSixPercentsMergesInsteadOfColliding() throws Exception {
        HaAutoMapper.Proposal p = new HaAutoMapper.Proposal("3:2", "climate.ac", "风速");
        HaAutoMapper.fillGearPercentSlots(p, prop9(),
                new JSONArray(java.util.Arrays.asList("17", "33", "50", "67", "83", "100")));

        int live = 0;
        Set<String> haUsed = new HashSet<String>();
        for (HaAutoMapper.Slot s : p.slots) {
            if (s.ignored) continue;
            live++;
            assertTrue("同一百分比不能认两个米家档：" + s.mi + " → " + s.ha, haUsed.add(s.ha));
        }
        assertEquals("6 个落点只能活 6 个档", 6, live);
        assertTrue(p.warning, p.warning.contains("并到"));
        assertEquals("最高档必须保住 100", "100", find(p, 9).ha);
    }

    private static HaAutoMapper.Slot find(HaAutoMapper.Proposal p, int mi) {
        for (HaAutoMapper.Slot s : p.slots) if (s.mi == mi) return s;
        throw new AssertionError("没有 " + mi + " 档");
    }

    /* ---------- 4. 童锁开关不能配成总电源 ---------- */

    @Test
    public void childLockSwitchMapsToChildLockNotPower() throws Exception {
        HaEntity lock = ent("switch.demo_tong_suo", "除醛仪 童锁", "off");
        List<HaAutoMapper.Proposal> ps = HaAutoMapper.propose(spec(), lock);

        assertEquals(1, ps.size());
        HaAutoMapper.Proposal p = ps.get(0);
        assertEquals("8:1", p.prop);
        assertEquals("switch.turn_on", p.on);
        assertEquals("switch.turn_off", p.off);
        assertTrue(p.title, p.title.contains("童锁"));
    }

    @Test
    public void plainSwitchStillMapsToPower() throws Exception {
        HaEntity power = ent("switch.demo_dian_yuan", "除醛仪 电源", "on");
        List<HaAutoMapper.Proposal> ps = HaAutoMapper.propose(spec(), power);
        assertEquals("2:1", ps.get(0).prop);
    }

    /* ---------- 5. 无 device_class 的 binary_sensor ---------- */

    @Test
    public void binarySensorWithoutDeviceClassMapsReadOnly() throws Exception {
        HaEntity over = ent("binary_sensor.demo_jia_quan_chao_biao", "除醛仪 甲醛超标", "off");
        List<HaAutoMapper.Proposal> ps = HaAutoMapper.propose(spec(), over);

        assertEquals(1, ps.size());
        HaAutoMapper.Proposal p = ps.get(0);
        assertEquals("6:1", p.prop);
        assertTrue(p.readOnly);
        // v511：bridge 把 HA 的 on/off 归一成 Boolean，反查时比的是 "true"/"false"，
        // 自动生成的规则必须并写两套，只留 0:off,1:on 的话 HA→米家 方向永远失效。
        assertEquals("0:off,0:false,1:on,1:true", p.enumMap);
    }

    @Test
    public void binarySensorWithUnrelatedNameIsNotGuessed() throws Exception {
        HaEntity odd = ent("binary_sensor.demo_men_ci", "阳台 门磁", "off");
        assertTrue(HaAutoMapper.propose(spec(), odd).isEmpty());
    }

    /* ---------- 6. 属性按实体名择优 ---------- */

    @Test
    public void numberEntityPicksPropByItsName() throws Exception {
        HaEntity level = ent("number.demo_qiang_xiao_dang_wei", "除醛仪 强效档位", "2", "min", "2", "max", "4");
        List<HaAutoMapper.Proposal> ps = HaAutoMapper.propose(spec(), level);

        assertNotNull(ps.toString(), ps.get(0));
        assertEquals("2:5", ps.get(0).prop);        // 不是排在前面的 2:7 音量
        assertEquals(2.0, ps.get(0).numOffset, 0.001);
    }

    @Test
    public void selectEntityPicksEnumProp() throws Exception {
        HaEntity mode = ent("select.demo_gong_zuo_mo_shi", "除醛仪 工作模式", "睡眠",
                "options", "智能/强效/睡眠");
        List<HaAutoMapper.Proposal> ps = HaAutoMapper.propose(spec(), mode);
        assertEquals("2:4", ps.get(0).prop);
    }

    /** 预筛会放进来的域必须真的能生成规则，否则整机识别会把它算成「不认识」。 */
    @Test
    public void everyProposedDomainIsInCandidateDomains() throws Exception {
        List<HaEntity> all = new ArrayList<HaEntity>();
        all.add(ent("switch.demo_dian_yuan", "除醛仪 电源", "on"));
        all.add(ent("switch.demo_tong_suo", "除醛仪 童锁", "off"));
        all.add(ent("number.demo_qiang_xiao_dang_wei", "除醛仪 强效档位", "0"));
        all.add(ent("select.demo_gong_zuo_mo_shi", "除醛仪 工作模式", "智能", "options", "智能/睡眠"));
        all.add(ent("binary_sensor.demo_jia_quan_chao_biao", "除醛仪 甲醛超标", "off"));
        HaAutoMapper.DevicePlan plan = HaAutoMapper.proposeDevice(spec(), all);
        JSONArray arr = new JSONArray(plan.json);
        assertFalse(plan.json, arr.length() == 0);
        assertTrue("四条实体至少要配上三条：" + plan.json, arr.length() >= 4);
    }
}

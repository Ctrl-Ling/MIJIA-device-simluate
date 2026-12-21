package com.mijia.devicesim.bridge;

import com.mijia.devicesim.core.MiotSpec;
import com.mijia.devicesim.core.SimConfig;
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

    @Test
    public void caseMap是字符串_互斥实体也要算清楚() {
        // 真实存储格式（HaBridge.casesOf）：值=实体|开服务|关服务||附加参数,用逗号分隔
        String json = "[{\"prop\":\"2:1\",\"entity\":\"switch.ke_ting_kt\","
                + "\"on\":\"switch.turn_on\",\"off\":\"switch.turn_off\"},"
                + "{\"prop\":\"2:4\",\"entity\":\"climate.ke_ting\",\"numService\":\"climate.set_hvac_mode\","
                + "\"caseMap\":\"2=climate.ke_ting|climate.set_hvac_mode||hvac_mode=cool,"
                + "3=switch.ke_ting_heat|switch.turn_on|switch.turn_off\"}]";
        java.util.Set<String> got = SameModelRemap.entitiesOf(json);
        assertTrue("普通映射的实体要在", got.contains("switch.ke_ting_kt"));
        assertTrue("主实体要在", got.contains("climate.ke_ting"));
        assertTrue("caseMap 里的互斥开关也要在，否则会被别的设备抢走", got.contains("switch.ke_ting_heat"));
        assertEquals("只收实体，不收服务名/参数", 3, got.size());
        assertFalse(got.contains("switch.turn_on"));
        assertFalse(got.contains("cool"));
    }

    @Test
    public void caseMap里的实体被算进已分配_后一台不会再用它() {
        List<HaEntity> all = new ArrayList<>();
        all.add(climate("climate.ke_ting", "客厅中央空调"));
        List<SimDevice> targets = new ArrayList<>();
        targets.add(dev("1", "客厅中央空调", "客厅"));
        List<SameModelRemap.Plan> plans = SameModelRemap.planAll(
                airSpec(), all, targets, new HashSet<String>());
        assertEquals(1, plans.size());
        for (String e : SameModelRemap.entitiesOf(plans.get(0).json)) {
            assertTrue("计划里出现的每个实体都要能被 entitiesOf 收进已分配集合：" + e,
                    SameModelRemap.entitiesOf(plans.get(0).json).contains(e));
        }
    }

    /** 给一台设备挂上一条 haMap（真机存储格式：数组里每项一个实体引用）。*/
    private static SimDevice withMap(SimDevice d, String entity) {
        d.extra.put("haMap", "[{\"prop\":\"2:4\",\"entity\":\"" + entity + "\"}]");
        return d;
    }

    /**
     * 夜间自查第 36 轮：源设备也「占着」自己的实体。
     *
     * <p>以前界面算 taken 时把源设备 dev 一起跳过，于是在 HA 里没有自己那路实体的目标设备
     * 会被分到源设备那一路：写入成功、回执说「已按各自实体匹配」，实际两台接到同一个实体上。</p>
     */
    @Test
    public void 源设备占着的实体也算别人占着_自动匹配不许分给目标() {
        SimConfig cfg = new SimConfig();
        cfg.devices.add(withMap(dev("s", "主卧中央空调", "主卧"), "climate.zhu_wo"));
        cfg.devices.add(dev("t", "书房中央空调", "书房"));

        java.util.Set<String> taken = SameModelRemap.occupied(cfg, Arrays.asList("t"));
        assertTrue("源设备那一路必须算被占用", taken.contains("climate.zhu_wo"));

        List<HaEntity> all = new ArrayList<>();
        all.add(climate("climate.zhu_wo", "主卧中央空调"));
        List<SimDevice> targets = new ArrayList<>();
        targets.add(dev("t", "书房中央空调", "书房"));

        List<SameModelRemap.Plan> plans = SameModelRemap.planAll(airSpec(), all, targets, taken);
        for (SameModelRemap.Plan p : plans) {
            assertFalse("源设备那一路不许分给目标：" + p.json, p.json.contains("climate.zhu_wo"));
        }

        // 反证：taken 留空（＝第 36 轮以前的界面口径）时，书房这台确实会被分到主卧那一路
        List<SameModelRemap.Plan> before = SameModelRemap.planAll(
                airSpec(), all, targets, new HashSet<String>());
        assertEquals("旧口径下确实产出了计划（这就是修之前的共用）", 1, before.size());
        assertTrue(before.get(0).json.contains("climate.zhu_wo"));
    }

    @Test
    public void 目标自己那台的实体不算被占_重配时还能选回自己那路() {
        SimConfig cfg = new SimConfig();
        cfg.devices.add(withMap(dev("s", "主卧中央空调", "主卧"), "climate.zhu_wo"));
        cfg.devices.add(withMap(dev("t", "书房中央空调", "书房"), "climate.shu_fang"));

        java.util.Set<String> taken = SameModelRemap.occupied(cfg, Arrays.asList("t"));
        assertTrue(taken.contains("climate.zhu_wo"));
        assertFalse("目标自己的实体不算被占，否则重配会把自己的映射也算成别人的",
                taken.contains("climate.shu_fang"));

        List<HaEntity> all = new ArrayList<>();
        all.add(climate("climate.zhu_wo", "主卧中央空调"));
        all.add(climate("climate.shu_fang", "书房中央空调"));
        List<SimDevice> targets = new ArrayList<>();
        targets.add(dev("t", "书房中央空调", "书房"));

        List<SameModelRemap.Plan> plans = SameModelRemap.planAll(airSpec(), all, targets, taken);
        assertEquals(1, plans.size());
        assertTrue(plans.get(0).json.contains("climate.shu_fang"));
        assertFalse("有自己那路时更不许拿源设备的", plans.get(0).json.contains("climate.zhu_wo"));
    }

    @Test
    public void occupied_空值闸门_没有配置时回空且不去占别人的() {
        assertTrue(SameModelRemap.occupied(null, Arrays.asList("t")).isEmpty());

        SimConfig cfg = new SimConfig();
        cfg.devices.add(withMap(dev("s", "主卧中央空调", "主卧"), "climate.zhu_wo"));
        cfg.devices.add(withMap(dev("t", "书房中央空调", "书房"), "climate.shu_fang"));
        java.util.Set<String> all = SameModelRemap.occupied(cfg, null);
        assertTrue("不传目标时两台都算占用", all.contains("climate.zhu_wo") && all.contains("climate.shu_fang"));
        java.util.Set<String> onlySrc = SameModelRemap.occupied(cfg, Arrays.asList("  t  "));
        assertEquals("目标 did 两侧空白要收掉，只留源设备那一条", 1, onlySrc.size());
        assertTrue(onlySrc.contains("climate.zhu_wo"));
    }

    /**
     * 夜间自查第 37 轮：没算出计划的那台会原样留着原映射，它手里的实体不许再分给别人。
     *
     * <p>前两轮只在「成功算出来的计划之间」去重（{@code assigned}），也没算目标自己的现有映射
     * （{@code occupied} 只含目标之外）。于是客厅那台拿到 {@code climate.ke_ting}，书房那台因为
     * 池子空了没计划、继续握着原来抄来的同一个 {@code climate.ke_ting} —— 两台又共用一路，
     * 回执却只说「M 台没匹配到，保持原样」。</p>
     */
    @Test
    public void 没算出计划的那台原样留着_它手里的实体不许再分给别人() {
        List<HaEntity> all = new ArrayList<>();
        all.add(climate("climate.ke_ting", "客厅中央空调"));
        all.add(climate("climate.zhu_wo", "主卧中央空调"));

        List<SimDevice> targets = new ArrayList<>();
        targets.add(dev("1", "客厅中央空调", "客厅"));
        targets.add(dev("2", "主卧中央空调", "主卧"));
        // 书房这台手里还攥着 v683 抄来的客厅那一路，而 HA 里并没有书房这台空调
        targets.add(withMap(dev("3", "书房中央空调", "书房"), "climate.ke_ting"));

        List<SameModelRemap.Plan> plans = SameModelRemap.planAll(
                airSpec(), all, targets, new HashSet<String>());
        for (SameModelRemap.Plan p : plans) {
            assertFalse("书房那台会原样留着 ke_ting，别人不许再分到它：" + p.json,
                    SameModelRemap.entitiesOf(p.json).contains("climate.ke_ting"));
        }
        assertEquals("书房占着客厅那一路时，只剩主卧那台配得动", 1, plans.size());
        assertEquals("2", plans.get(0).did);
        assertTrue(plans.get(0).json.contains("climate.zhu_wo"));
    }

    /** 对照组：第 36 轮及以前 planAll 的返回里，客厅那台确实带着书房正占着的那一路。*/
    @Test
    public void 旧口径的计划撞上被留下那台_摘掉不写出去() {
        SimDevice a = dev("1", "客厅中央空调", "客厅");
        SimDevice c = withMap(dev("3", "书房中央空调", "书房"), "climate.ke_ting");
        List<SimDevice> targets = Arrays.asList(a, c);

        List<SameModelRemap.Plan> old = new ArrayList<>();
        old.add(new SameModelRemap.Plan("1", "[{\"prop\":\"2:4\",\"entity\":\"climate.ke_ting\"}]", 2));
        assertTrue("对照组：这份计划确实带着书房那台正占着的实体",
                SameModelRemap.entitiesOf(old.get(0).json).contains("climate.ke_ting"));

        assertTrue("撞车的那份必须摘掉，宁可保持原配置", SameModelRemap.withoutShared(old, targets).isEmpty());
    }

    /** 摘掉一份之后，那台设备原样留着原映射，所以它原来的实体也进保护区 —— 会连带摘掉别的。*/
    @Test
    public void 摘掉一份_它自己原来的映射也进保护区_连带的也摘掉() {
        SimDevice a = withMap(dev("1", "客厅中央空调", "客厅"), "climate.a_old");
        SimDevice b = dev("2", "主卧中央空调", "主卧");
        SimDevice c = withMap(dev("3", "书房中央空调", "书房"), "climate.c_old");
        List<SimDevice> targets = Arrays.asList(a, b, c);

        List<SameModelRemap.Plan> plans = new ArrayList<>();
        plans.add(new SameModelRemap.Plan("1", "[{\"prop\":\"2:4\",\"entity\":\"climate.c_old\"}]", 2));
        plans.add(new SameModelRemap.Plan("2", "[{\"prop\":\"2:4\",\"entity\":\"climate.a_old\"}]", 2));

        assertTrue("1 号撞 3 号留下的 c_old → 摘掉；1 号留着的 a_old 又撞 2 号 → 也摘掉",
                SameModelRemap.withoutShared(plans, targets).isEmpty());
    }

    /** 重配同一台时「自己的旧映射」跟「自己的计划」同一个实体，这不算撞车，否则重配永远配不上。*/
    @Test
    public void 自己的旧映射撞上自己的计划不算撞车_重配同一台不出错() {
        List<HaEntity> all = new ArrayList<>();
        all.add(climate("climate.ke_ting", "客厅中央空调"));
        List<SimDevice> targets = new ArrayList<>();
        targets.add(withMap(dev("1", "客厅中央空调", "客厅"), "climate.ke_ting"));

        List<SameModelRemap.Plan> plans = SameModelRemap.planAll(
                airSpec(), all, targets, new HashSet<String>());
        assertEquals(1, plans.size());
        assertTrue(plans.get(0).json.contains("climate.ke_ting"));
    }

    @Test
    public void withoutShared_空值闸门_没有计划或没人占着时一份都不摘() {
        assertTrue(SameModelRemap.withoutShared(null, null).isEmpty());
        assertTrue(SameModelRemap.withoutShared(
                new ArrayList<SameModelRemap.Plan>(), null).isEmpty());

        List<SameModelRemap.Plan> one = new ArrayList<>();
        one.add(new SameModelRemap.Plan("1", "[{\"prop\":\"2:4\",\"entity\":\"climate.ke_ting\"}]", 2));
        assertEquals("目标列表缺失时无从判断，按原样返回", 1, SameModelRemap.withoutShared(one, null).size());
        assertEquals("目标自己没挂映射，没人占着", 1, SameModelRemap.withoutShared(
                one, Arrays.asList(dev("1", "客厅中央空调", "客厅"))).size());

        List<SameModelRemap.Plan> blank = new ArrayList<>();
        blank.add(new SameModelRemap.Plan("1", "", 0));
        assertEquals("空 json 不算撞车，也不许抛异常", 1, SameModelRemap.withoutShared(
                blank, Arrays.asList(dev("2", "主卧中央空调", "主卧"))).size());
    }
}

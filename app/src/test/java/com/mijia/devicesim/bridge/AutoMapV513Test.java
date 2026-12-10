package com.mijia.devicesim.bridge;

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
 * v513：映射下拉中文化 + 逐档改挂其它实体 + 档位顺序纠偏。
 */
public class AutoMapV513Test {

    private static HaEntity e(String id, String name, String state, JSONObject attrs) {
        JSONObject a = attrs == null ? new JSONObject() : attrs;
        try {
            a.put("friendly_name", name);
        } catch (Exception ignored) {
        }
        return new HaEntity(id, name, state, a);
    }

    private static HaAutoMapper.Proposal gearProposal(String... haOptions) {
        HaAutoMapper.Proposal p = new HaAutoMapper.Proposal("2:5", "fan.feng_shan", "风机档位");
        p.numService = "fan.set_preset_mode";
        p.numAttr = "preset_mode";
        for (String o : haOptions) {
            HaAutoMapper.Slot s = new HaAutoMapper.Slot(0, "1档");
            p.slots.add(s);
        }
        // 三个米家档：0→1档、1→2档、2→3档（标签按顺序）
        p.slots.clear();
        int[] mis = {0, 1, 2};
        String[] labels = {"1档", "2档", "3档"};
        for (int i = 0; i < mis.length; i++) {
            HaAutoMapper.Slot s = new HaAutoMapper.Slot(mis[i], labels[i]);
            for (String o : haOptions) s.options.add(o);
            p.slots.add(s);
        }
        return p;
    }

    @Test
    public void 中文名与显示串() {
        assertEquals("自动", HaAutoMapper.zhOf("auto"));
        assertEquals("送风", HaAutoMapper.zhOf("fan_only"));
        assertEquals("关闭", HaAutoMapper.zhOf("off"));
        assertEquals("制冷", HaAutoMapper.zhOf("cool"));
        assertEquals("自动（auto）", HaAutoMapper.displayOf("auto"));
        assertEquals("1档", HaAutoMapper.displayOf("1档"));
        assertEquals("", HaAutoMapper.zhOf("weird_mode"));
    }

    @Test
    public void 档位错位被按顺序重排() {
        HaAutoMapper.Proposal p = gearProposal("1档", "2档", "3档", "4档");
        p.slots.get(0).ha = "2档";
        p.slots.get(0).inferred = true;
        p.slots.get(1).ha = "1档";
        p.slots.get(2).ha = "2档";
        HaAutoMapper.normalizeGearSlots(p);
        assertEquals("1档", p.slots.get(0).ha);
        assertEquals("2档", p.slots.get(1).ha);
        assertEquals("3档", p.slots.get(2).ha);
        assertFalse(p.slots.get(0).inferred);
    }

    @Test
    public void 已经对的档位不动() {
        HaAutoMapper.Proposal p = gearProposal("1档", "2档", "3档", "4档");
        p.slots.get(0).ha = "1档";
        p.slots.get(1).ha = "2档";
        p.slots.get(2).ha = "3档";
        HaAutoMapper.normalizeGearSlots(p);
        assertEquals("1档", p.slots.get(0).ha);
        assertEquals("3档", p.slots.get(2).ha);
    }

    @Test
    public void 能列出可改挂的开关与下拉() {
        JSONObject opts = new JSONObject();
        JSONArray arr = new JSONArray();
        arr.put("母婴");
        try {
            opts.put("options", arr);
        } catch (Exception ignored) {
        }
        List<HaEntity> pool = new ArrayList<HaEntity>();
        pool.add(e("switch.zhi_neng_chu_quan_yi_shui_mian_mo_shi", "智能除醛仪 睡眠模式", "off", null));
        pool.add(e("select.zhi_neng_chu_quan_yi_gong_zuo_mo_shi", "智能除醛仪 工作模式", "母婴", opts));
        List<String[]> sleep = HaAutoMapper.altTargetsFor("睡眠", pool);
        assertEquals(1, sleep.size());
        assertEquals("switch.zhi_neng_chu_quan_yi_shui_mian_mo_shi", sleep.get(0)[1]);
        assertEquals("switch.turn_on", sleep.get(0)[2]);
        assertEquals("switch.turn_off", sleep.get(0)[3]);
        assertTrue(sleep.get(0)[0].contains("睡眠模式"));
        List<String[]> mom = HaAutoMapper.altTargetsFor("母婴", pool);
        assertEquals(1, mom.size());
        assertEquals("option=母婴", mom.get(0)[4]);
        assertTrue(HaAutoMapper.altTargetsFor("除湿", pool).isEmpty());
    }

    @Test
    public void 改挂的档拼成caseMap() {
        HaAutoMapper.Proposal p = new HaAutoMapper.Proposal("2:4", "select.gong_zuo_mo_shi", "工作模式");
        p.numService = "select.select_option";
        p.numAttr = "option";
        HaAutoMapper.Slot s0 = new HaAutoMapper.Slot(0, "智能");
        s0.ha = "智能";
        HaAutoMapper.Slot s1 = new HaAutoMapper.Slot(3, "睡眠");
        s1.altEntity = "switch.shui_mian_mo_shi";
        s1.altService = "switch.turn_on";
        s1.altOff = "switch.turn_off";
        p.slots.add(s0);
        p.slots.add(s1);
        String cm = p.caseMapOfSlots();
        assertEquals("0=select.gong_zuo_mo_shi|select.select_option||option=智能,"
                + "3=switch.shui_mian_mo_shi|switch.turn_on|switch.turn_off", cm);
        assertTrue(p.caseSummary(), p.caseSummary().contains("3 睡眠 → shui_mian_mo_shi"));
    }

    @Test
    public void 没有改挂时不产生caseMap() {
        HaAutoMapper.Proposal p = new HaAutoMapper.Proposal("2:4", "select.gong_zuo_mo_shi", "工作模式");
        p.numService = "select.select_option";
        p.numAttr = "option";
        HaAutoMapper.Slot s0 = new HaAutoMapper.Slot(0, "智能");
        s0.ha = "智能";
        p.slots.add(s0);
        assertEquals("", p.caseMapOfSlots());
        assertEquals("0:智能", p.enumMapOfSlots());
    }

    @Test
    public void 未落位的档能列出中文名() {
        HaAutoMapper.Proposal p = new HaAutoMapper.Proposal("2:4", "climate.kong_tiao", "模式");
        p.numService = "climate.set_hvac_mode";
        p.numAttr = "hvac_mode";
        HaAutoMapper.Slot s0 = new HaAutoMapper.Slot(0, "自动");
        s0.ha = "auto";
        HaAutoMapper.Slot s1 = new HaAutoMapper.Slot(3, "睡眠");
        HaAutoMapper.Slot s2 = new HaAutoMapper.Slot(5, "最爱");
        p.slots.add(s0);
        p.slots.add(s1);
        p.slots.add(s2);
        List<String> miss = p.missingLabels();
        assertEquals(2, miss.size());
        assertEquals("睡眠", miss.get(0));
        assertEquals("最爱", miss.get(1));
    }

    @Test
    public void 整机识别把承接实体写进caseMap() throws Exception {
        String specJson = "{\"type\":\"urn:miot-spec-v2:device:air-purifier:0000A001:test:1\","
                + "\"services\":[{\"iid\":2,\"type\":\"urn:miot-spec-v2:service:air-purifier:00007801:test:1\","
                + "\"properties\":[{\"iid\":4,\"type\":\"urn:miot-spec-v2:property:mode:00000008:test:1\","
                + "\"format\":\"uint8\",\"access\":[\"read\",\"write\"],\"description\":\"Mode\","
                + "\"value-list\":[{\"value\":0,\"description\":\"智能\"},{\"value\":3,\"description\":\"睡眠\"},"
                + "{\"value\":5,\"description\":\"母婴\"}]}]}]}";
        com.mijia.devicesim.core.MiotSpec spec =
                new com.mijia.devicesim.core.MiotSpec(new JSONObject(specJson));
        JSONObject opts = new JSONObject();
        JSONArray arr = new JSONArray();
        arr.put("智能");
        arr.put("母婴");
        try {
            opts.put("options", arr);
        } catch (Exception ignored) {
        }
        List<HaEntity> pool = new ArrayList<HaEntity>();
        pool.add(e("select.gong_zuo_mo_shi", "除醛仪 工作模式", "智能", opts));
        pool.add(e("switch.shui_mian_mo_shi", "除醛仪 睡眠模式", "off", null));
        HaAutoMapper.DevicePlan plan = HaAutoMapper.proposeDevice(spec, pool);
        JSONObject rule = null;
        JSONArray out = new JSONArray(plan.json);
        for (int i = 0; i < out.length(); i++) {
            JSONObject o = out.optJSONObject(i);
            if (o != null && "2:4".equals(o.optString("prop"))) rule = o;
        }
        assertNotNull(plan.json, rule);
        String cm = rule.optString("caseMap");
        assertTrue(cm, cm.contains("option=智能"));
        assertTrue(cm, cm.contains("switch.shui_mian_mo_shi|switch.turn_on|switch.turn_off"));
        assertFalse("caseMap 与 enumMap 互斥", rule.has("enumMap"));
    }
}

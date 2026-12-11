/*
 * Author: WorkBuddy
 * Last Modified At: 2026-12-11 14:55:00 +08:00
 */
package com.mijia.devicesim.bridge;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * v533：映射「校验这条」的两半 —— 决定核对什么（plan）、解析 HA 的只读响应。
 *
 * <p>这两处一旦算错，用户看到的结论就是反的：实体明明在却报「找不到」，或者服务名
 * 拼错了还提示「通过」。所以按分支逐个钉住。
 */
public class HaRuleProbeTest {

    @Test
    public void 开关域默认核对_turn_on() {
        HaRuleProbe.Plan p = HaRuleProbe.of(rule("switch.living", "", "", "", ""));
        assertEquals("switch.living", p.entity);
        assertEquals("switch.turn_on", p.service);
        assertTrue(p.needsService());
    }

    @Test
    public void 传感器没有可核对的服务() {
        HaRuleProbe.Plan p = HaRuleProbe.of(rule("sensor.pm25", "", "", "", ""));
        assertEquals("sensor.pm25", p.entity);
        assertFalse(p.needsService());
        assertEquals("", HaRuleProbe.defaultToggleService("sensor.pm25"));
        assertEquals("light.turn_on", HaRuleProbe.defaultToggleService("light.desk"));
    }

    @Test
    public void 显式_on_优先于域默认() {
        HaRuleProbe.Plan p = HaRuleProbe.of(rule("switch.living", "switch.turn_off", "", "", ""));
        assertEquals("switch.turn_off", p.service);
    }

    @Test
    public void 数值规则只核对服务不下发() {
        HaRuleProbe.Plan p = HaRuleProbe.of(rule("climate.room", "", "climate.set_temperature", "", ""));
        assertEquals("climate.set_temperature", p.service);
        assertTrue(p.note.contains("不下发"));
    }

    @Test
    public void caseMap_核对第一个开关() {
        HaRuleProbe.Plan p = HaRuleProbe.of(rule("switch.master", "",
                "", "", "3=switch.sleep|switch.turn_off,5=switch.baby"));
        assertEquals("switch.sleep", p.entity);
        assertEquals("switch.turn_off", p.service);
        assertTrue(p.note.contains("2 个开关"));
    }

    @Test
    public void caseMap_没写服务时按域补默认() {
        HaRuleProbe.Plan p = HaRuleProbe.of(rule("switch.master", "", "", "", "5=switch.baby"));
        assertEquals("switch.baby", p.entity);
        assertEquals("switch.turn_on", p.service);
    }

    @Test
    public void 动作服务优先于一切() {
        HaRuleProbe.Plan p = HaRuleProbe.of(rule("media_player.tv", "media_player.turn_on",
                "", "script.wake", ""));
        assertEquals("script.wake", p.service);
    }

    @Test
    public void stateOf_找到实体返回状态_找不到返回_null() {
        String json = "[{\"entity_id\":\"light.desk\",\"state\":\"on\"},"
                + "{\"entity_id\":\"sensor.temp\",\"state\":\"22.5\"}]";
        assertEquals("on", HaRuleProbe.stateOf(json, "light.desk"));
        assertEquals("22.5", HaRuleProbe.stateOf(json, " sensor.temp "));
        assertNull(HaRuleProbe.stateOf(json, "light.nope"));
        assertNull(HaRuleProbe.stateOf("[]", "light.desk"));
        assertNull(HaRuleProbe.stateOf("坏的", "light.desk"));
    }

    @Test
    public void hasService_按域与服务名匹配() {
        String json = "[{\"domain\":\"light\",\"services\":{\"turn_on\":{},\"turn_off\":{}}},"
                + "{\"domain\":\"climate\",\"services\":{\"set_temperature\":{}}}]";
        assertTrue(HaRuleProbe.hasService(json, "light.turn_on"));
        assertTrue(HaRuleProbe.hasService(json, "climate.set_temperature"));
        assertFalse(HaRuleProbe.hasService(json, "light.turn_up"));
        assertFalse(HaRuleProbe.hasService(json, "switch.turn_on"));
        assertFalse(HaRuleProbe.hasService(json, "nonsense"));
        assertFalse(HaRuleProbe.hasService("[]", "light.turn_on"));
    }

    /** 拼一条最小可用的规则 JSON。*/
    private static JSONObject rule(String entity, String on, String numService,
                                   String actionService, String caseMap) {
        JSONObject o = new JSONObject();
        try {
            o.put("entity", entity);
            if (!on.isEmpty()) o.put("on", on);
            if (!numService.isEmpty()) o.put("numService", numService);
            if (!actionService.isEmpty()) o.put("actionService", actionService);
            if (!caseMap.isEmpty()) o.put("caseMap", caseMap);
        } catch (Throwable ignored) {
        }
        return o;
    }

    /* ---------- v536：保存前的结构自查（HaRuleProbe.issues） ---------- */

    @Test
    public void issues_空数组没问题() throws Exception {
        assertTrue(HaRuleProbe.issues(new JSONArray()).isEmpty());
    }

    @Test
    public void issues_缺entity和缺prop都能点出来() throws Exception {
        JSONArray arr = new JSONArray()
                .put(new JSONObject().put("prop", "2:1"))
                .put(new JSONObject().put("entity", "light.a").put("prop", " "));
        java.util.List<String> out = HaRuleProbe.issues(arr);
        assertEquals(2, out.size());
        assertTrue(out.get(0).contains("第 1 条") && out.get(0).contains("entity"));
        assertTrue(out.get(1).contains("第 2 条") && out.get(1).contains("prop"));
    }

    @Test
    public void issues_entity不是domain点object形态要报() throws Exception {
        JSONArray arr = new JSONArray().put(
                new JSONObject().put("entity", "lightxyz").put("prop", "2:1"));
        java.util.List<String> out = HaRuleProbe.issues(arr);
        assertEquals(1, out.size());
        assertTrue(out.get(0).contains("domain.object"));
    }

    @Test
    public void issues_同一prop重复映射只算后面那条生效() throws Exception {
        JSONArray arr = new JSONArray()
                .put(new JSONObject().put("entity", "light.a").put("prop", "2:1"))
                .put(new JSONObject().put("entity", "light.b").put("prop", "3:1"))
                .put(new JSONObject().put("entity", "light.c").put("prop", "2:1"));
        java.util.List<String> out = HaRuleProbe.issues(arr);
        assertEquals(1, out.size());
        assertTrue(out.get(0).contains("第 3 条") && out.get(0).contains("2:1"));
    }

    @Test
    public void issues_正常规则不出声() throws Exception {
        JSONArray arr = new JSONArray()
                .put(new JSONObject().put("entity", "light.a").put("prop", "2:1"))
                .put(new JSONObject().put("entity", "switch.b").put("prop", "2:2").put("numService", "light.turn_on"));
        assertTrue(HaRuleProbe.issues(arr).isEmpty());
    }

    /* ---------- v537：attr 核对（属性名写错 = 面板动、HA 不动） ---------- */

    @Test
    public void of_规则带attr时记下来() throws Exception {
        HaRuleProbe.Plan p = HaRuleProbe.of(new JSONObject()
                .put("entity", "light.a").put("prop", "2:1").put("attr", "brightness"));
        assertEquals("brightness", p.attr);
        assertTrue(p.checksAttr());
        assertEquals("light.turn_on", p.service);
    }

    @Test
    public void of_attr为state或空时不额外核对() throws Exception {
        HaRuleProbe.Plan p1 = HaRuleProbe.of(new JSONObject()
                .put("entity", "sensor.a").put("prop", "3:1"));
        assertFalse(p1.checksAttr());
        HaRuleProbe.Plan p2 = HaRuleProbe.of(new JSONObject()
                .put("entity", "sensor.a").put("prop", "3:1").put("attr", "state"));
        assertFalse(p2.checksAttr());
        assertEquals("state", p2.attr);
    }

    @Test
    public void attributesOf_从清单里取属性键() throws Exception {
        String states = new JSONArray().put(new JSONObject()
                .put("entity_id", "light.a").put("state", "on")
                .put("attributes", new JSONObject().put("brightness", 120).put("color_temp", 300))
        ).toString();
        java.util.Set<String> keys = HaRuleProbe.attributesOf(states, "light.a");
        assertTrue(keys.contains("brightness"));
        assertTrue(keys.contains("color_temp"));
        assertEquals(2, keys.size());
    }

    @Test
    public void attributesOf_实体不在时返回空集() throws Exception {
        String states = new JSONArray().put(new JSONObject()
                .put("entity_id", "light.a").put("state", "on")
                .put("attributes", new JSONObject().put("brightness", 1))).toString();
        assertTrue(HaRuleProbe.attributesOf(states, "light.b").isEmpty());
    }

    @Test
    public void attrKeysText_超过六个只列前六并标总数() throws Exception {
        java.util.Set<String> keys = new java.util.LinkedHashSet<>();
        for (String k : new String[]{"a1", "a2", "a3", "a4", "a5", "a6", "a7", "a8"}) keys.add(k);
        String text = HaRuleProbe.attrKeysText(keys);
        assertTrue(text.contains("a6"));
        assertFalse(text.contains("a8"));
        assertTrue(text.contains("共 8 个"));
        assertEquals("", HaRuleProbe.attrKeysText(new java.util.LinkedHashSet<>()));
    }
}

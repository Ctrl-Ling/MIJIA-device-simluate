package com.mijia.devicesim.voice;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

/**
 * v543：单条口令改说法 / 删除的行为锁。
 *
 * <p>这类操作最怕「改错那一条」：同一个说法可能挂在多个服务上（比如「打开除醛仪」既开电源也开模式），
 * 只按原文定位会连带改错。所以每条用例都盯着「只动三元组对上的那一条，其它字段原样」。</p>
 */
public class VoiceRuleEditTest {

    private static String json(String... entries) {
        JSONObject o = new JSONObject();
        JSONArray rules = new JSONArray();
        try {
            for (String e : entries) {
                String[] p = e.split("\\|", -1);
                JSONObject r = new JSONObject();
                r.put("phrase", p[0]);
                r.put("service", p[1]);
                r.put("entityId", p[2]);
                if (p.length > 3 && !p[3].isEmpty()) {
                    r.put("payload", new JSONObject(p[3]));
                }
                if (p.length > 4 && !p[4].isEmpty()) {
                    r.put("localForward", new JSONObject(p[4]));
                }
                rules.put(r);
            }
            o.put("rules", rules);
            o.put("enabled", true);
        } catch (Exception ignored) {
        }
        return o.toString();
    }

    private static String phraseOf(String json, int index) {
        try {
            return new JSONObject(json).getJSONArray("rules").getJSONObject(index)
                    .optString("phrase", "");
        } catch (Exception e) {
            return "<bad>";
        }
    }

    private static String serviceOf(String json, int index) {
        try {
            return new JSONObject(json).getJSONArray("rules").getJSONObject(index)
                    .optString("service", "");
        } catch (Exception e) {
            return "<bad>";
        }
    }

    private static int count(String json) {
        try {
            return new JSONObject(json).getJSONArray("rules").length();
        } catch (Exception e) {
            return -1;
        }
    }

    @Test
    public void 改说法只动能对上的那一条并保留payload() {
        String src = json("打开除醛仪|switch.turn_on|switch.chuquanyi|{\"a\":1}",
                "打开除醛仪|select.select_option|select.chuquanyi|");
        String out = VoiceRuleEdit.rename(src, "打开除醛仪", "select.select_option",
                "select.chuquanyi", "除醛仪净化");
        assertEquals("除醛仪净化", phraseOf(out, 1));
        assertEquals("第一条保持原样", "打开除醛仪", phraseOf(out, 0));
        try {
            JSONObject r = new JSONObject(out).getJSONArray("rules").getJSONObject(0);
            assertEquals(1, r.getJSONObject("payload").getInt("a"));
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }

    @Test
    public void 改说法保留localForward与别名() {
        String src = "{\"rules\":[{\"phrase\":\"关灯\",\"service\":\"switch.turn_off\",\"entityId\":\"switch.x\","
                + "\"localForward\":{\"did\":\"9\",\"key\":\"2:1\"}}],\"aliases\":{\"灯\":[\"台灯\"]}}";
        String out = VoiceRuleEdit.rename(src, "关灯", "switch.turn_off", "switch.x", "关台灯");
        assertEquals("关台灯", phraseOf(out, 0));
        try {
            JSONObject o = new JSONObject(out);
            assertEquals("9", o.getJSONArray("rules").getJSONObject(0)
                    .getJSONObject("localForward").optString("did"));
            assertTrue(out.contains("台灯"));
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }

    @Test
    public void 找不到三元组返回null() {
        String src = json("开灯|switch.turn_on|switch.x|");
        assertNull(VoiceRuleEdit.rename(src, "开灯", "switch.turn_off", "switch.x", "开灯吧"));
        assertNull(VoiceRuleEdit.rename(src, "不存在", "switch.turn_on", "switch.x", "新说法"));
    }

    @Test
    public void 参数非法直接拒绝() {
        String src = json("开灯|switch.turn_on|switch.x|");
        assertNull("空说法", VoiceRuleEdit.rename(src, "开灯", "switch.turn_on", "switch.x", ""));
        assertNull("纯空格", VoiceRuleEdit.rename(src, "开灯", "switch.turn_on", "switch.x", "   "));
        assertNull("与原说法相同", VoiceRuleEdit.rename(src, "开灯", "switch.turn_on", "switch.x", "开灯"));
        StringBuilder tooLong = new StringBuilder();
        for (int i = 0; i < VoiceRuleEdit.MAX_PHRASE_LEN + 1; i++) tooLong.append('喊');
        assertNull("超长", VoiceRuleEdit.rename(src, "开灯", "switch.turn_on", "switch.x",
                tooLong.toString()));
    }

    @Test
    public void 删除只去掉一条其余原样() {
        String src = json("开灯|switch.turn_on|switch.x|", "关灯|switch.turn_off|switch.x|",
                "开灯|select.select_option|select.x|");
        String out = VoiceRuleEdit.remove(src, "开灯", "switch.turn_on", "switch.x");
        assertEquals(2, count(out));
        assertEquals("关灯", phraseOf(out, 0));
        assertEquals("select.select_option", serviceOf(out, 1));
    }

    @Test
    public void 删除最后一条后rules为空数组但保留enabled() {
        String src = "{\"rules\":[{\"phrase\":\"开灯\",\"service\":\"s\",\"entityId\":\"e\"}],\"enabled\":false}";
        String out = VoiceRuleEdit.remove(src, "开灯", "s", "e");
        assertEquals(0, count(out));
        try {
            assertFalse(new JSONObject(out).optBoolean("enabled", true));
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }

    @Test
    public void 删除找不到返回null() {
        String src = json("开灯|switch.turn_on|switch.x|");
        assertNull(VoiceRuleEdit.remove(src, "关灯", "switch.turn_off", "switch.x"));
    }

    @Test
    public void 坏JSON不抛异常() {
        assertNull(VoiceRuleEdit.rename("{broken", "a", "b", "c", "d"));
        assertNull(VoiceRuleEdit.remove("[]", "a", "b", "c"));
        assertNull(VoiceRuleEdit.rename("{\"rules\":\"not-array\"}", "a", "b", "c", "d"));
    }

    @Test
    public void 重复检测只看同服务同实体() {
        String src = json("开灯|switch.turn_on|switch.x|", "开灯|select.select_option|select.x|");
        assertTrue(VoiceRuleEdit.duplicated(src, "开灯", "switch.turn_on", "switch.x"));
        assertFalse("不同服务允许多条同说法",
                VoiceRuleEdit.duplicated(src, "开灯", "climate.set_hvac_mode", "switch.x"));
        assertFalse(VoiceRuleEdit.duplicated(src, "", "switch.turn_on", "switch.x"));
    }

    @Test
    public void 前后空白在比较时被忽略() {
        String src = json("开灯|switch.turn_on|switch.x|");
        String out = VoiceRuleEdit.rename(src, " 开灯 ", " switch.turn_on ", "switch.x", " 打开灯 ");
        assertEquals("打开灯", phraseOf(out, 0));
    }
}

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
    /** v569：停用只是把 enabled 置 false，条目与参数原样留着，恢复时连键都删掉。*/
    @Test
    public void 停用写false_恢复删键() throws Exception {
        String src = json("开灯|switch.turn_on|switch.x|{\"k\":1}");
        String off = VoiceRuleEdit.setEnabled(src, "开灯", "switch.turn_on", "switch.x", false);
        JSONObject o = new JSONObject(off);
        JSONObject r = o.getJSONArray("rules").getJSONObject(0);
        assertEquals(false, r.getBoolean("enabled"));
        assertEquals("开灯", r.getString("phrase"));
        assertEquals(1, r.getJSONObject("payload").getInt("k"));

        String on = VoiceRuleEdit.setEnabled(off, "开灯", "switch.turn_on", "switch.x", true);
        assertFalse("恢复后不该留下 enabled 键",
                new JSONObject(on).getJSONArray("rules").getJSONObject(0).has("enabled"));
    }

    @Test
    public void 停用状态本来就对时返回null() {
        String src = json("开灯|switch.turn_on|switch.x|");
        assertNull("本来就是启用，再启用没意义",
                VoiceRuleEdit.setEnabled(src, "开灯", "switch.turn_on", "switch.x", true));
        String off = VoiceRuleEdit.setEnabled(src, "开灯", "switch.turn_on", "switch.x", false);
        assertNull(VoiceRuleEdit.setEnabled(off, "开灯", "switch.turn_on", "switch.x", false));
        assertNull(VoiceRuleEdit.setEnabled(src, "关灯", "switch.turn_off", "switch.x", false));
        assertNull(VoiceRuleEdit.setEnabled("{broken", "a", "b", "c", false));
    }

    @Test
    public void 只停用三元组对上的那一条() throws Exception {
        String src = json("开灯|switch.turn_on|switch.x|", "开灯|select.select_option|select.x|");
        String out = VoiceRuleEdit.setEnabled(src, "开灯", "switch.turn_on", "switch.x", false);
        JSONArray rules = new JSONObject(out).getJSONArray("rules");
        assertFalse(rules.getJSONObject(0).optBoolean("enabled", true));
        assertTrue("另一条同说法、不同服务的不该被波及",
                rules.getJSONObject(1).optBoolean("enabled", true));
        assertEquals(1, VoiceRuleEdit.countDisabled(out));
        assertEquals(0, VoiceRuleEdit.countDisabled(src));
        assertEquals(0, VoiceRuleEdit.countDisabled("{broken"));
    }
    /** v570：重新生成口令表时，停用状态要跟着「同一条口令」过去。*/
    @Test
    public void 生成口令表保留停用状态() throws Exception {
        String old = json("开灯|switch.turn_on|switch.x|{\"k\":1}", "关灯|switch.turn_off|switch.x|");
        String off = VoiceRuleEdit.setEnabled(old, "开灯", "switch.turn_on", "switch.x", false);

        // 新表把两条都重排了一遍（顺序相反、payload 相同），停用的那条仍应保持停用
        String newJson = "{\"rules\":["
                + "{\"phrase\":\"关灯\",\"service\":\"switch.turn_off\",\"entityId\":\"switch.x\",\"payload\":{}},"
                + "{\"phrase\":\"开灯\",\"service\":\"switch.turn_on\",\"entityId\":\"switch.x\",\"payload\":{\"k\":1}}"
                + "]}";
        JSONArray rules = new JSONObject(VoiceRuleEdit.preserveDisabled(off, newJson))
                .getJSONArray("rules");
        assertFalse("停用状态没跟过来", rules.getJSONObject(1).optBoolean("enabled", true));
        assertTrue("另一条不该被误停用", rules.getJSONObject(0).optBoolean("enabled", true));
    }

    @Test
    public void 说法或目标变了就当成新口令() throws Exception {
        String old = json("开灯|switch.turn_on|switch.x|");
        String off = VoiceRuleEdit.setEnabled(old, "开灯", "switch.turn_on", "switch.x", false);
        String changed = "{\"rules\":[{\"phrase\":\"开灯\",\"service\":\"switch.turn_off\","
                + "\"entityId\":\"switch.x\",\"payload\":{}}]}";
        JSONArray rules = new JSONArray(
                new JSONObject(VoiceRuleEdit.preserveDisabled(off, changed)).getJSONArray("rules")
                        .toString());
        assertFalse(rules.getJSONObject(0).has("enabled"));
    }

    @Test
    public void 没有停用项时原样返回() {
        String old = json("开灯|switch.turn_on|switch.x|");
        String newJson = "{\"rules\":[{\"phrase\":\"开灯\"}]}";
        assertEquals(newJson, VoiceRuleEdit.preserveDisabled(old, newJson));
        assertEquals(newJson, VoiceRuleEdit.preserveDisabled(null, newJson));
        assertEquals(newJson, VoiceRuleEdit.preserveDisabled("{broken", newJson));
    }
}

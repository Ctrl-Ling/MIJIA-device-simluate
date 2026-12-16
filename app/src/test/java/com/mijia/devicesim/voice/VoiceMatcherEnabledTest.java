package com.mijia.devicesim.voice;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

import org.json.JSONObject;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

/**
 * v569：单条停用的口令不参与任何一层匹配。
 *
 * <p>停用必须真的「喊了不动」，否则界面上那个开关就是个假开关：精确层、倒装层、
 * 归一化层、编辑距离层都可能把它捞回来，所以这里逐层盯一遍。
 */
public class VoiceMatcherEnabledTest {

    private static VoiceRuleStore.Rule rule(String phrase, String service, String entity,
                                            boolean enabled) {
        return new VoiceRuleStore.Rule(phrase, service, entity, new JSONObject(), null, enabled);
    }

    private static List<VoiceRuleStore.Rule> only(VoiceRuleStore.Rule... rules) {
        List<VoiceRuleStore.Rule> out = new ArrayList<VoiceRuleStore.Rule>();
        for (VoiceRuleStore.Rule r : rules) out.add(r);
        return out;
    }

    @Test
    public void 停用后精确匹配不再命中() {
        List<VoiceRuleStore.Rule> rules = only(rule("打开次卧空调", "switch.turn_on", "switch.a", false));
        assertNull(VoiceMatcher.match("打开次卧空调", rules, null));
    }

    @Test
    public void 停用后倒装与模糊层也不再命中() {
        List<VoiceRuleStore.Rule> rules = only(rule("打开次卧空调", "switch.turn_on", "switch.a", false));
        assertNull("倒装形式", VoiceMatcher.match("次卧空调打开", rules, null));
        assertNull("归一化（同音/数字）", VoiceMatcher.match("打开次卧空凋", rules, null));
    }

    @Test
    public void 停用的那条不会被当成冲突源() {
        // 两条同口令、不同动作：正常会被拦成冲突；把其中一条停用后应能正常触发剩下那条
        List<VoiceRuleStore.Rule> rules = only(
                rule("打开除醛仪", "switch.turn_on", "switch.a", false),
                rule("打开除醛仪", "select.select_option", "select.b", true));
        VoiceMatcher.Match m = VoiceMatcher.match("打开除醛仪", rules, null);
        assertNotNull(m);
        assertEquals("select.select_option", m.rule.service);
    }

    @Test
    public void 启用的一条照常命中() {
        List<VoiceRuleStore.Rule> rules = only(
                rule("打开次卧空调", "switch.turn_on", "switch.a", true),
                rule("关闭次卧空调", "switch.turn_off", "switch.a", true));
        VoiceMatcher.Match m = VoiceMatcher.match("帮我打开次卧空调", rules, null);
        assertNotNull(m);
        assertEquals("switch.turn_on", m.rule.service);
    }

    @Test
    public void 全部停用等于没有口令表() {
        List<VoiceRuleStore.Rule> rules = only(
                rule("打开次卧空调", "switch.turn_on", "switch.a", false),
                rule("关闭次卧空调", "switch.turn_off", "switch.a", false));
        assertNull(VoiceMatcher.match("打开次卧空调", rules, null));
    }
}

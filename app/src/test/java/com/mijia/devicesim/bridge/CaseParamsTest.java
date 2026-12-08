package com.mijia.devicesim.bridge;

import com.mijia.devicesim.logic.CaseParams;

import org.junit.Test;

import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * caseMap 参数段：让「米家一个枚举 ↔ HA 若干实体」能混着 select 选项和独立开关。
 *
 * <p>错的表现很安静：选项名差一个字就发不出去，或者对 select 发了 turn_off 被 HA 拒绝，
 * 面板看着没坏、动作没生效。这里钉住解析与匹配两条。
 */
public class CaseParamsTest {

    @Test
    public void parsesMultiplePairs() {
        Map<String, String> m = CaseParams.parse("option=智能&brightness_pct=50");
        assertEquals("智能", m.get("option"));
        assertEquals("50", m.get("brightness_pct"));
        assertEquals(2, m.size());
    }

    @Test
    public void keepsLiteralLookingValuesAsStrings() {
        Map<String, String> m = CaseParams.parse("option=off&level=0");
        assertEquals("off", m.get("option"));
        assertEquals("0", m.get("level"));
    }

    @Test
    public void emptyOrMalformedGivesNothing() {
        assertTrue(CaseParams.parse("").isEmpty());
        assertTrue(CaseParams.parse(null).isEmpty());
        assertTrue(CaseParams.parse("option=").isEmpty());
        assertTrue(CaseParams.parse("=智能").isEmpty());
        assertFalse(CaseParams.has("  "));
    }

    @Test
    public void matchesCurrentOptionState() {
        assertTrue(CaseParams.match("option=智能", "智能"));
        assertTrue(CaseParams.match("option=智能", " 智能 "));
        assertFalse(CaseParams.match("option=智能", "智能模式"));                // 整串比，不做包含
        assertFalse(CaseParams.match("option=智能", "强效"));
    }

    @Test
    public void booleanStatesNeverMatchParametricCases() {
        // switch 的 on/off 不能触发「带参数段」的 case，否则 select 项会被误判成打开
        assertFalse(CaseParams.match("option=智能", Boolean.TRUE));
        assertFalse(CaseParams.match("option=智能", Boolean.FALSE));
        assertFalse(CaseParams.match("option=智能", 1));
    }
}

package com.mijia.devicesim.bridge;

import org.junit.Test;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * 夜间自查第 1 轮：haMap 回读核对必须按语义比，不按原文比。
 *
 * <p>原文比较在「序列化 → 存盘 → 读回」这条路上必然误判，误判的后果是给用户报
 * 「只写入 0/8 台，剩下的写盘没生效」—— 一次假警报足以让人以为又出回溯事故。</p>
 */
public class HaMapCompareTest {

    private static final String A =
            "[{\"prop\":\"2:1\",\"entity\":\"switch.kt\",\"on\":\"switch.turn_on\",\"off\":\"switch.turn_off\"},"
                    + "{\"prop\":\"2:4\",\"entity\":\"climate.kt\",\"numService\":\"climate.set_hvac_mode\","
                    + "\"numAttr\":\"hvac_mode\",\"enumMap\":\"2:cool\"}]";

    @Test
    public void 键序变了仍算相同() {
        String b =
                "[{\"enumMap\":\"2:cool\",\"numAttr\":\"hvac_mode\",\"numService\":\"climate.set_hvac_mode\","
                        + "\"entity\":\"climate.kt\",\"prop\":\"2:4\"},"
                        + "{\"off\":\"switch.turn_off\",\"on\":\"switch.turn_on\",\"entity\":\"switch.kt\",\"prop\":\"2:1\"}]";
        assertTrue(HaMapCompare.same(A, b));
    }

    @Test
    public void 空白与行尾差异不算不同() {
        String b = "\n[ {\"prop\":\"2:1\",\"entity\":\"switch.kt\",\"on\":\"switch.turn_on\",\"off\":\"switch.turn_off\"},\n"
                + "  {\"prop\":\"2:4\",\"entity\":\"climate.kt\",\"numService\":\"climate.set_hvac_mode\","
                + "\"numAttr\":\"hvac_mode\",\"enumMap\":\"2:cool\"} ]\n";
        assertTrue(HaMapCompare.same(A, b));
    }

    @Test
    public void 整数与浮点写法等价() {
        String a = "[{\"prop\":\"2:1\",\"value\":1}]";
        String b = "[{\"prop\":\"2:1\",\"value\":1.0}]";
        assertTrue(HaMapCompare.same(a, b));
    }

    @Test
    public void 少一条规则必须判不同() {
        String b = "[{\"prop\":\"2:1\",\"entity\":\"switch.kt\",\"on\":\"switch.turn_on\",\"off\":\"switch.turn_off\"}]";
        assertFalse(HaMapCompare.same(A, b));
    }

    @Test
    public void 同一个属性换了实体必须判不同() {
        String b = A.replace("switch.kt", "switch.wo");
        assertFalse(HaMapCompare.same(A, b));
    }

    @Test
    public void caseMap里顺序不同算不同() {
        String a = "[{\"prop\":\"2:4\",\"entity\":\"climate.kt\",\"caseMap\":[[2,\"climate.kt\",\"cool\"],[3,\"switch.heat\",\"on\"]]}]";
        String b = "[{\"prop\":\"2:4\",\"entity\":\"climate.kt\",\"caseMap\":[[3,\"switch.heat\",\"on\"],[2,\"climate.kt\",\"cool\"]]}]";
        assertFalse("caseMap 的档位顺序是语义，不能当成等价", HaMapCompare.same(a, b));
    }

    @Test
    public void 空与空数组等价_坏数据不判相同() {
        assertTrue(HaMapCompare.same("", "  "));
        assertTrue(HaMapCompare.same("[]", " [] "));
        assertFalse(HaMapCompare.same("[]", A));
        assertFalse(HaMapCompare.same("{oops", A));
        assertFalse(HaMapCompare.same(A, "{oops"));
    }

    /** 第 10 轮：批量写入的台数只能数「读回来真是这份」的，不数请求条数。*/
    @Test
    public void 回读台数_全部落地() {
        java.util.Map<String, String> want = new java.util.LinkedHashMap<>();
        want.put("1", A);
        want.put("2", A);
        java.util.Map<String, String> back = new java.util.LinkedHashMap<>();
        back.put("1", A);
        // 2 号读回来键序变了：语义仍是这份，必须算落地
        back.put("2", "[{\"prop\":\"2:4\",\"entity\":\"climate.kt\",\"numService\":\"climate.set_hvac_mode\","
                + "\"numAttr\":\"hvac_mode\",\"enumMap\":\"2:cool\"},"
                + "{\"off\":\"switch.turn_off\",\"on\":\"switch.turn_on\",\"entity\":\"switch.kt\",\"prop\":\"2:1\"}]");
        org.junit.Assert.assertEquals(2, HaMapCompare.count(want, back));
    }

    @Test
    public void 回读台数_读不到那台按没落地计() {
        java.util.Map<String, String> want = new java.util.LinkedHashMap<>();
        want.put("1", A);
        want.put("2", A);
        java.util.Map<String, String> back = new java.util.LinkedHashMap<>();
        back.put("1", A);
        // 2 号被删了：读回来根本没有这一台
        org.junit.Assert.assertEquals(1, HaMapCompare.count(want, back));
    }

    @Test
    public void 回读台数_值没落地不能报成功() {
        java.util.Map<String, String> want = new java.util.LinkedHashMap<>();
        want.put("1", A);
        java.util.Map<String, String> back = new java.util.LinkedHashMap<>();
        back.put("1", "[]");                 // 还是覆盖前那份空的：写盘没生效
        org.junit.Assert.assertEquals(0, HaMapCompare.count(want, back));
    }

    @Test
    public void 回读台数_空输入不报成功() {
        org.junit.Assert.assertEquals(0, HaMapCompare.count(null, null));
        org.junit.Assert.assertEquals(0,
                HaMapCompare.count(new java.util.LinkedHashMap<String, String>(), null));
        java.util.Map<String, String> want = new java.util.LinkedHashMap<>();
        want.put("1", A);
        org.junit.Assert.assertEquals(0, HaMapCompare.count(want, null));
    }
}

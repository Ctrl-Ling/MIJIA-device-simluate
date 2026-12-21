/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-22 21:34:00 +08:00
 */
package com.mijia.devicesim.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

/**
 * v685：属性历史还原时的去重口径。
 *
 * <p>历史在 Provider 里是 append-only 行日志，还原只能按台追加；同一份备份导两次，
 * 不去重就会把曲线上的点翻倍、时间轴重叠，看起来像「历史乱了」。
 */
public class HistoryLogTest {

    private static JSONObject point(long t, String k, Object v) throws Exception {
        JSONObject o = new JSONObject();
        o.put("t", t);
        o.put("k", k);
        if (v != null) o.put("v", v);
        return o;
    }

    private static String arr(JSONObject... pts) {
        JSONArray a = new JSONArray();
        for (JSONObject p : pts) a.put(p);
        return a.toString();
    }

    @Test
    public void 全是新点就全带过去() throws Exception {
        String existing = arr(point(1, "2:1", 1));
        String incoming = arr(point(2, "2:1", 2), point(3, "2:2", 3));
        String fresh = HistoryLog.filterNew(existing, incoming);
        assertEquals(2, HistoryLog.count(fresh));
    }

    @Test
    public void 已有的点不再追加() throws Exception {
        String existing = arr(point(1, "2:1", 1), point(2, "2:1", 2));
        String incoming = arr(point(1, "2:1", 1), point(2, "2:1", 2), point(3, "2:1", 3));
        String fresh = HistoryLog.filterNew(existing, incoming);
        assertEquals(1, HistoryLog.count(fresh));
        assertEquals(3L, new JSONArray(fresh).getJSONObject(0).optLong("t"));
    }

    @Test
    public void 同一份备份导第二次一条都不加() throws Exception {
        String backup = arr(point(10, "2:1", 1), point(11, "2:1", 0), point(12, "3:1", "x"));
        String first = HistoryLog.filterNew("", backup);
        assertEquals(3, HistoryLog.count(first));
        // 第二趟：本地已经有这三个点
        String second = HistoryLog.filterNew(backup, backup);
        assertEquals(0, HistoryLog.count(second));
    }

    @Test
    public void 同一时刻不同属性算两个点() throws Exception {
        String existing = arr(point(5, "2:1", 1));
        String incoming = arr(point(5, "2:1", 1), point(5, "2:2", 0));
        assertEquals(1, HistoryLog.count(HistoryLog.filterNew(existing, incoming)));
    }

    @Test
    public void 缺时间或缺属性名的点跳过() throws Exception {
        JSONObject noT = new JSONObject();
        noT.put("k", "2:1");
        JSONObject noK = new JSONObject();
        noK.put("t", 9);
        String incoming = arr(noT, noK, point(9, "2:1", 1));
        assertEquals(1, HistoryLog.count(HistoryLog.filterNew("", incoming)));
    }

    @Test
    public void 坏输入不抛异常() {
        assertEquals("", HistoryLog.filterNew("", "不是数组"));
        assertEquals("", HistoryLog.filterNew("", "\"\""));
        assertEquals(0, HistoryLog.count(null));
        assertEquals(0, HistoryLog.count("{不是数组}"));
        // 本地这份坏了不该把备份里的点全丢掉？—— 本地读不出来时按「一条都没有」，宁可重一点也别丢
        assertEquals(2, HistoryLog.count(HistoryLog.filterNew("{坏}", "[{\"t\":1,\"k\":\"a\"},{\"t\":2,\"k\":\"b\"}]")));
    }

    @Test
    public void 空备份不产生任何点() {
        assertEquals(0, HistoryLog.count(HistoryLog.filterNew("[]", "[]")));
        assertTrue(HistoryLog.filterNew("[]", "[]").startsWith("["));
    }
}

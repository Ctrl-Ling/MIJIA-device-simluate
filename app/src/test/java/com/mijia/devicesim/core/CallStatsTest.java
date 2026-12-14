package com.mijia.devicesim.core;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import static org.junit.Assert.assertEquals;

/** 详情页「模拟使用情况」的分桶统计（v535 建立，v538 修口径）。 */
public class CallStatsTest {

    private static JSONObject entry(long ts, String op, String model, String out) throws Exception {
        JSONObject o = new JSONObject();
        o.put("ts", ts);
        o.put("op", op);
        o.put("model", model);
        o.put("out", out);
        return o;
    }

    private static String log(Object... entries) throws Exception {
        JSONArray arr = new JSONArray();
        for (Object e : entries) arr.put(e);
        return arr.toString();
    }

    @Test
    public void countsAllOpsOfThatModelButOnlyHaFailures() throws Exception {
        String raw = log(
                entry(1000, "GET", "dehumidifier.1", "1"),
                entry(1001, "SET", "dehumidifier.1", "on"),
                entry(1002, "HA", "dehumidifier.1", "ok"),
                entry(1003, "HA", "dehumidifier.1", "HTTP 500"),
                entry(1004, "HA", "aircondition.1", "HTTP 401"));
        CallStats.Tally t = CallStats.ofModel(raw, "dehumidifier.1", 0L);
        assertEquals(4, t.total);
        assertEquals(1, t.localRead);
        assertEquals(1, t.localWrite);
        assertEquals(2, t.ha);
        assertEquals(1, t.failed);
        assertEquals("HTTP 500", t.lastFail);
    }

    @Test
    public void bucketsSplitEventAndOther() throws Exception {
        String raw = log(
                entry(1000, "EVENT", "m", "voice"),
                entry(1001, "ACTION", "m", "ok"),
                entry(1002, "HA", "m", "ok"));
        CallStats.Tally t = CallStats.ofModel(raw, "m", 0L);
        assertEquals(3, t.total);
        assertEquals(1, t.event);
        assertEquals(1, t.other);
        assertEquals(1, t.ha);
        assertEquals(0, t.failed);
    }

    @Test
    public void deviceTallyIgnoresSameModelOtherUnits() throws Exception {
        JSONArray arr = new JSONArray();
        JSONObject a = entry(1000, "HA", "m", "ok");
        a.put("did", "9000000001");
        JSONObject b = entry(1001, "HA", "m", "HTTP 500");
        b.put("did", "9000000002");
        arr.put(a);
        arr.put(b);
        CallStats.Tally t = CallStats.ofDevice(arr.toString(), "9000000001", 0L);
        assertEquals(1, t.total);
        assertEquals(0, t.failed);
    }

    @Test
    public void sinceFiltersOldEntries() throws Exception {
        String raw = log(entry(100, "HA", "m", "HTTP 500"), entry(900, "HA", "m", "ok"));
        CallStats.Tally t = CallStats.ofModel(raw, "m", 500L);
        assertEquals(1, t.total);
        assertEquals(0, t.failed);
    }

    @Test
    public void brokenLogIsEmpty() {
        CallStats.Tally t = CallStats.ofModel("not json", "m", 0L);
        assertEquals(0, t.total);
        assertEquals(0, t.failed);
    }

    @Test
    public void describeZero() {
        assertEquals("24 小时 0 次", CallStats.describe(new CallStats.Tally()));
        assertEquals("24 小时 0 次", CallStats.describe(null));
    }

    @Test
    public void describeSingleKindKeepsOldShape() {
        CallStats.Tally t = new CallStats.Tally();
        t.total = 12;
        t.ha = 12;
        assertEquals("24 小时 12 次", CallStats.describe(t));
    }

    @Test
    public void describeMixedSplitsBucketsAndLabelsHaFailure() {
        CallStats.Tally t = new CallStats.Tally();
        t.total = 10;
        t.localRead = 5;
        t.localWrite = 2;
        t.ha = 3;
        t.failed = 1;
        t.lastFail = "HTTP 401";
        assertEquals("24 小时 10 次（米家读 5 · 米家写 2 · HA 3），HA 失败 1（最近一次 HTTP 401）",
                CallStats.describe(t));
    }

    @Test
    public void opLabelMapsEnglishOps() {
        assertEquals("读", CallStats.opLabel("GET"));
        assertEquals("写", CallStats.opLabel("SET"));
        assertEquals("HA 下发", CallStats.opLabel("HA"));
        assertEquals("事件", CallStats.opLabel("EVENT"));
        assertEquals("×", CallStats.opLabel("×"));
        assertEquals("-", CallStats.opLabel(""));
    }
}

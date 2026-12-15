package com.mijia.devicesim.core;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** v534：HA 同步健康度的流水解析与文案。 */
public class HaHealthTest {

    private static String log(Object... entries) throws Exception {
        JSONArray arr = new JSONArray();
        for (Object e : entries) arr.put(e);
        return arr.toString();
    }

    private static JSONObject entry(long ts, String out) throws Exception {
        JSONObject o = new JSONObject();
        o.put("ts", ts);
        o.put("key", "HEALTH");
        o.put("out", out);
        o.put("note", HaHealth.NOTE);
        return o;
    }

    @Test
    public void emptyLogIsUnknown() {
        HaHealth.Status st = HaHealth.read(1000L, "");
        assertFalse(st.known);
        assertTrue(HaHealth.describe(st).startsWith("同步状态未知"));
    }

    @Test
    public void newestEntryWins() throws Exception {
        String raw = log(entry(500L, "fail 3 HTTP 502"), entry(900L, "ok"));
        HaHealth.Status st = HaHealth.read(1000L, raw);
        assertTrue(st.known);
        assertTrue(st.ok);
        assertEquals(100L, st.ageMs);
    }

    @Test
    public void parsesFailureStreakAndReason() throws Exception {
        String raw = log(entry(500L, "fail 4 HTTP 502"));
        HaHealth.Status st = HaHealth.read(1000L, raw);
        assertFalse(st.ok);
        assertEquals(4, st.streak);
        assertEquals("HTTP 502", st.reason);
        assertEquals(500L, st.ageMs);
    }

    @Test
    public void ignoresForeignNotes() throws Exception {
        JSONObject other = new JSONObject();
        other.put("ts", 900L);
        other.put("out", "ok");
        other.put("note", "ha-bridge");
        HaHealth.Status st = HaHealth.read(1000L, log(other));
        assertFalse(st.known);
    }

    @Test
    public void brokenLogFallsBackToUnknown() {
        assertFalse(HaHealth.read(1000L, "not json").known);
    }

    @Test
    public void ageTextBuckets() {
        assertEquals("0 秒前", HaHealth.ageText(0L));
        assertEquals("59 秒前", HaHealth.ageText(59_000L));
        assertEquals("1 分钟前", HaHealth.ageText(60_000L));
        assertEquals("59 分钟前", HaHealth.ageText(59 * 60_000L));
        assertEquals("1 小时前", HaHealth.ageText(60 * 60_000L));
        assertEquals("1 天前", HaHealth.ageText(24 * 60 * 60_000L));
    }

    @Test
    public void describesOkAndFail() throws Exception {
        HaHealth.Status ok = HaHealth.read(10_000L, log(entry(9_000L, "ok")));
        assertTrue(HaHealth.describe(ok).contains("同步正常"));
        assertTrue(HaHealth.describe(ok).contains("一分钟内"));

        HaHealth.Status bad = HaHealth.read(10_000L, log(entry(1_000L, "fail 2 超时")));
        String text = HaHealth.describe(bad);
        assertTrue(text.contains("连续失败 2 次"));
        assertTrue(text.contains("超时"));
    }
}

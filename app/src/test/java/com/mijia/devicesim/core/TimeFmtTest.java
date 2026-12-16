package com.mijia.devicesim.core;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

import java.util.Calendar;

/**
 * v546：时间格式统一后的回归。
 *
 * <p>重点盯两件事：跨年时列表时间有没有自动补年份（以前只有 MM-dd，跨年就分不清哪年），
 * 以及各档 pattern 有没有在收口时被写歪。</p>
 */
public class TimeFmtTest {

    private static long at(int year, int month, int day, int hour, int minute, int second) {
        Calendar c = Calendar.getInstance();
        c.clear();
        c.set(year, month - 1, day, hour, minute, second);
        return c.getTimeInMillis();
    }

    private static int thisYear() {
        return Calendar.getInstance().get(Calendar.YEAR);
    }

    @Test
    public void 完整时间带年份不带秒() {
        assertEquals("2026-12-12 08:05", TimeFmt.dateTime(at(2026, 12, 12, 8, 5, 30)));
    }

    @Test
    public void 完整时间带秒() {
        assertEquals("2026-12-12 08:05:30", TimeFmt.dateTimeSec(at(2026, 12, 12, 8, 5, 30)));
    }

    @Test
    public void 只要日期() {
        assertEquals("2026-12-12", TimeFmt.date(at(2026, 12, 12, 8, 5, 30)));
    }

    @Test
    public void 时刻只有时分秒() {
        assertEquals("08:05:30", TimeFmt.clock(at(2026, 12, 12, 8, 5, 30)));
    }

    @Test
    public void 文件名紧凑格式() {
        assertEquals("20261212-0805", TimeFmt.stamp(at(2026, 12, 12, 8, 5, 30)));
    }

    @Test
    public void 列表时间同年省年份() {
        assertEquals("12-12 08:05", TimeFmt.shortDateTime(at(thisYear(), 12, 12, 8, 5, 30)));
    }

    @Test
    public void 列表时间跨年补年份() {
        int last = thisYear() - 1;
        assertEquals(last + "-12-31 08:05", TimeFmt.shortDateTime(at(last, 12, 31, 8, 5, 30)));
    }

    @Test
    public void 列表带秒同年与跨年() {
        assertEquals("12-12 08:05:30", TimeFmt.shortSec(at(thisYear(), 12, 12, 8, 5, 30)));
        int last = thisYear() - 1;
        assertEquals(last + "-12-31 08:05:30", TimeFmt.shortSec(at(last, 12, 31, 8, 5, 30)));
    }

    /* ---------- v559：HA ISO-8601 解析从 logic/HaTimestamp 收进来后的回归 ---------- */

    @Test
    public void 解析带毫秒与时区的HA时间() {
        assertEquals(at(2026, 12, 5, 13, 42, 18) + 123L,
                TimeFmt.parseIso("2026-12-05T13:42:18.123+08:00"));
    }

    @Test
    public void HA微秒截到毫秒再解析() {
        // HA 给的是 6 位微秒，超出毫秒的部分直接截掉，不能进毫秒位
        assertEquals(at(2026, 12, 5, 13, 42, 18) + 123L,
                TimeFmt.parseIso("2026-12-05T13:42:18.123456+08:00"));
    }

    @Test
    public void 解析Z结尾与非时区时间() {
        assertEquals(at(2026, 12, 5, 13, 42, 18),
                TimeFmt.parseIso("2026-12-05T05:42:18Z"));
        assertEquals(at(2026, 12, 5, 13, 42, 18),
                TimeFmt.parseIso("2026-12-05T13:42:18"));
    }

    @Test
    public void 解析失败返回0() {
        assertEquals(0L, TimeFmt.parseIso(""));
        assertEquals(0L, TimeFmt.parseIso(null));
        assertEquals(0L, TimeFmt.parseIso("unknown"));
        assertEquals(0L, TimeFmt.parseIso("2026-13-45T99:99:99"));
    }
}

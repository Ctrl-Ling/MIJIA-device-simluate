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
}

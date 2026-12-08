package com.mijia.devicesim.bridge;

import com.mijia.devicesim.logic.EnumOnOff;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

/**
 * 「枚举 + on/off」的分发判定：门锁这类服务不带参数的规则全靠它决定调哪个服务。
 * 判错方向 = 点开锁反而锁上，所以这里把三条边界钉住。
 */
public class EnumOnOffTest {

    private static final String LOCK_MAP = "0:unlocked,1:locked";

    @Test
    public void firstValueCallsOn() {
        assertEquals("lock.unlock", EnumOnOff.serviceOf(LOCK_MAP, "unlocked", "lock.unlock", "lock.lock"));
    }

    @Test
    public void otherValueCallsOff() {
        assertEquals("lock.lock", EnumOnOff.serviceOf(LOCK_MAP, "locked", "lock.unlock", "lock.lock"));
    }

    @Test
    public void caseInsensitiveMatch() {
        assertEquals("lock.unlock", EnumOnOff.serviceOf(LOCK_MAP, "UNLOCKED", "lock.unlock", "lock.lock"));
    }

    @Test
    public void missingOffFallsBackToOn() {
        assertEquals("lock.unlock", EnumOnOff.serviceOf(LOCK_MAP, "locked", "lock.unlock", ""));
    }

    @Test
    public void emptyOnMeansNoService() {
        assertEquals("", EnumOnOff.serviceOf(LOCK_MAP, "unlocked", "", "lock.lock"));
    }

    @Test
    public void firstHaOfSkipsBrokenPairs() {
        assertEquals("unlocked", EnumOnOff.firstHaOf("0:unlocked,broken,1:locked"));
    }
}

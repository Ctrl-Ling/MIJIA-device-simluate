package com.mijia.devicesim.bridge;

import com.mijia.devicesim.logic.IrCommand;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * v471：红外 service call 拼接与波形合法性。
 *
 * <p>这段原先写在 {@code IrShellCommandActivity} 里，是整条「抓码 → 生成命令」链路中
 * 唯一能算错又看不出来的部分：少一个 i32、段数写错、旧签名多带个 s16，
 * 命令发出去只回一个 Parcel 异常，界面看不出来。
 */
public class IrCommandTest {

    @Test
    public void oldSignatureHasNoPackage() {
        String cmd = IrCommand.serviceCall(38000, new int[]{9000, 4500, 560}, null);
        assertEquals("adb shell service call consumer_ir 2 i32 38000 i32 3 i32 9000 i32 4500 i32 560", cmd);
    }

    @Test
    public void newSignatureCarriesPackage() {
        String cmd = IrCommand.serviceCall(38000, new int[]{9000, 4500}, "com.duokan.phone.remotecontroller");
        assertEquals("adb shell service call consumer_ir 2 s16 com.duokan.phone.remotecontroller "
                + "i32 38000 i32 2 i32 9000 i32 4500", cmd);
    }

    @Test
    public void blankPackageFallsBackToOldSignature() {
        assertEquals(-1, IrCommand.serviceCall(38000, new int[]{100}, "  ").indexOf("s16"));
        assertFalse(IrCommand.serviceCall(38000, new int[]{100}, " ").contains("s16"));
    }

    @Test
    public void durationIsMicrosToMillis() {
        // 9000+4500+560 = 14060 µs ≈ 14ms
        assertEquals(14L, IrCommand.durationMs(new int[]{9000, 4500, 560}));
        assertEquals(0L, IrCommand.durationMs(new int[]{}));
        assertEquals(0L, IrCommand.durationMs(null));
    }

    @Test
    public void usableRejectsOutOfBandAndOversize() {
        assertTrue(IrCommand.usable(38000, new int[]{9000, 4500}));
        assertFalse("载波低于 20k", IrCommand.usable(1000, new int[]{9000}));
        assertFalse("载波高于 60k", IrCommand.usable(70000, new int[]{9000}));
        assertFalse("空波形", IrCommand.usable(38000, new int[0]));
        assertFalse("超长", IrCommand.usable(38000, new int[IrCommand.MAX_PULSES + 1]));
        assertFalse("负段", IrCommand.usable(38000, new int[]{9000, -1}));
    }

    @Test
    public void hugePatternStillFitsOneLine() {
        int[] p = new int[IrCommand.MAX_PULSES];
        java.util.Arrays.fill(p, 100);
        String cmd = IrCommand.serviceCall(56000, p, null);
        assertTrue(cmd.startsWith("adb shell service call consumer_ir 2 i32 56000 i32 4096"));
        // 每段一个 i32，段数不能漏
        assertEquals(IrCommand.MAX_PULSES, cmd.split("i32").length - 3);
    }
}

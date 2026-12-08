package com.mijia.devicesim.bridge;

import com.mijia.devicesim.logic.FanResetRule;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * v463：切模式 / 开机 → 风速收回自动，且只在那一刻收一次。
 *
 * <p>坏的表现很讨厌：要么开机后风速还是上次的强风（人吹了一晚上），
 * 要么每次状态同步都把用户刚调好的风速打回自动（手感像坏了）。
 * 这里钉住「谁参与」「关机算不算」「算不算变了」三条。
 */
public class ModeResetFanTest {

    @Test
    public void hvacModeRuleAlwaysJoins() {
        assertTrue(FanResetRule.applies("hvac_mode", "climate.set_hvac_mode", "5:cool,1:heat"));
        // 只按服务名也能认出来（attr 留空的老配置）
        assertTrue(FanResetRule.applies("", "climate.set_hvac_mode", ""));
        assertTrue(FanResetRule.applies("", "climate/set_hvac_mode", ""));
    }

    @Test
    public void powerRuleJoinsOnlyWithBothOffAndOn() {
        // 米家 2:1 电源 → switch on/off，这就是「开机」的触发点
        assertTrue(FanResetRule.applies("", "switch.turn_on", "0:off,1:on"));
        // 只有 off 没有 on 的怪枚举不是电源，别顺手联动
        assertFalse(FanResetRule.applies("", "switch.turn_on", "0:off,1:idle"));
        // 普通模式枚举（非 hvac_mode）不参与
        assertFalse(FanResetRule.applies("mode", "fan.set_speed", "1:low,2:high"));
    }

    @Test
    public void offValueIsResolvedFromEnumMap() {
        assertEquals(Integer.valueOf(0), FanResetRule.miOf("0:off,1:on", "off"));
        assertEquals(Integer.valueOf(1), FanResetRule.miOf("0:off,1:on", "ON"));
        assertNull(FanResetRule.miOf("0:off,1:on", "auto"));
        assertNull(FanResetRule.miOf("", "off"));
    }

    @Test
    public void shutdownDoesNotResetFan() {
        String power = "0:off,1:on";
        assertTrue(FanResetRule.isOff(power, 0));
        assertTrue(FanResetRule.isOff(power, "0"));
        assertTrue(FanResetRule.isOff(power, 0L));
        // 开机（1）不是关机 → 要联动
        assertFalse(FanResetRule.isOff(power, 1));
        // 没有 off 映射的模式规则永远不算关机
        assertFalse(FanResetRule.isOff("5:cool,1:heat", 5));
    }

    @Test
    public void onlyRealChangeCounts() {
        assertTrue(FanResetRule.changed(null, 5));
        assertFalse(FanResetRule.changed(5, 5));
        assertFalse(FanResetRule.changed("5", 5));
        assertTrue(FanResetRule.changed(5, 1));
        // 关机 → 开机 是一次新切换
        assertTrue(FanResetRule.changed(0, 1));
    }
}

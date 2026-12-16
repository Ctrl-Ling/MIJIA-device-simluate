package com.mijia.devicesim.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * v562：设备置顶标记。
 *
 * <p>盯三件事：pinned 要能进出 JSON（重启后还在）、老配置没有这个键时读成 false、
 * 以及它不能算进配置指纹 —— 否则「只置顶了一下」会被增量导入当成设备被改过而覆盖。</p>
 */
public class DevicePinTest {

    private static SimDevice dev() {
        SimDevice d = new SimDevice();
        d.did = "123456789";
        d.model = "yeelink.light.bslamp2";
        d.name = "#客厅灯";
        d.roomName = "客厅";
        d.pinned = true;
        return d;
    }

    @Test
    public void pinnedSurvivesJsonRoundTrip() {
        SimDevice back = SimDevice.fromJson(dev().toJsonSafe());
        assertTrue("置顶要跟着 JSON 走，重启后不能丢", back.pinned);
    }

    @Test
    public void legacyConfigReadsAsNotPinned() throws Exception {
        // 老配置里根本没有 pinned 这个键
        SimDevice back = SimDevice.fromJson(new org.json.JSONObject(
                "{\"did\":\"123456789\",\"model\":\"yeelink.light.bslamp2\"}"));
        assertFalse(back.pinned);
    }

    @Test
    public void pinnedDoesNotChangeFingerprint() {
        SimDevice a = dev();
        a.pinned = false;
        SimDevice b = dev();
        b.pinned = true;
        assertEquals("只改置顶不算配置变化，增量导入不该覆盖", a.configFingerprint(), b.configFingerprint());
    }

    @Test
    public void unpinnedDeviceOmitsKey() {
        SimDevice a = dev();
        a.pinned = false;
        assertFalse("没置顶就不写这个键，配置体积别为默认值涨",
                a.toJsonSafe().has("pinned"));
    }
}
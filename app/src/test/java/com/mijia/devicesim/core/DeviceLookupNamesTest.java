package com.mijia.devicesim.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.fail;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * v604：设备仓库「按 did 查设备」的放行表。
 *
 * <p>这张表决定往哪几个出口注入假设备。漏一个（{@code o00Oo0}）就是 601 选设备页
 * 看不到模拟设备；多放一个附属表就是假设备被当「组内隐藏成员」丢掉，而且极难从日志看出来。
 * 所以两边都要钉住。
 */
public class DeviceLookupNamesTest {

    @Test
    public void 主查询四个入口都放行() {
        assertTrue(DeviceLookupNames.isMainLookup("getDeviceByDid"));
        // 601 的选设备页走 ri7.o00Oo0(did)，与 getDeviceByDid 同签名
        assertTrue(DeviceLookupNames.isMainLookup("o00Oo0"));
        // v605：三段落回的那个 —— 先查 device.module 的内存索引，再查 BleManager
        assertTrue(DeviceLookupNames.isMainLookup("OooOoo"));
        // 同一套内存查询的别名（定时器页、编辑延时页在用）
        assertTrue(DeviceLookupNames.isMainLookup("Ooooo00"));
    }

    @Test
    public void 附属表与集合查询一律不放行() {
        // 隐藏成员表：注进去会被场景页当「组内隐藏成员」丢掉
        assertFalse(DeviceLookupNames.isMainLookup("o00Ooo"));
        assertFalse(DeviceLookupNames.isMainLookup("OooooO0"));
        assertFalse(DeviceLookupNames.isMainLookup("OoooOoO"));
        // 同签名但没证据的其它别名：宁可不动
        assertFalse(DeviceLookupNames.isMainLookup("o0ooOoO"));
        // OooO0o0 的参数是 mac（遍历 values 比对 Device.mac），不是 did
        assertFalse(DeviceLookupNames.isMainLookup("OooO0o0"));
        assertFalse(DeviceLookupNames.isMainLookup("OoooOo0"));
        // 集合/其它查询
        assertFalse(DeviceLookupNames.isMainLookup("getSubDeviceByParentDid"));
        assertFalse(DeviceLookupNames.isMainLookup("getVirtualGroupStatus"));
    }

    @Test
    public void 旧版同签名混淆名不能被误放行() {
        // 501 的 DeviceManagerImpl 上 (String)->Device 共 7 个，这些名字只属于 501，
        // 语义没有逐个核过，不能因为「看着像按 did 查」就放进来
        for (String name : new String[]{"o00000oo", "o0000o0O", "o0000OO0",
                "o0000oOo", "o0000OoO", "OooOO0"}) {
            assertFalse(name, DeviceLookupNames.isMainLookup(name));
        }
    }

    @Test
    public void 空名与null都不放行() {
        assertFalse(DeviceLookupNames.isMainLookup(null));
        assertFalse(DeviceLookupNames.isMainLookup(""));
        assertFalse(DeviceLookupNames.isMainLookup("getdevicebydid"));
    }

    @Test
    public void 放行表就是四个且不可被外部改() {
        assertEquals(4, DeviceLookupNames.mainLookups().size());
        try {
            DeviceLookupNames.mainLookups().add("o00Ooo");
            fail("放行表不该被外部改");
        } catch (UnsupportedOperationException expected) {
            // 只读，符合预期
        }
    }

    @Test
    public void 混淆仓库类名也要被认成设备仓库() {
        org.junit.Assert.assertTrue(DeviceLookupNames.isDeviceManagerClass(
                "com.xiaomi.smarthome.device.impl.DeviceManagerImpl"));
        org.junit.Assert.assertTrue(DeviceLookupNames.isDeviceManagerClass(
                "com.xiaomi.smarthome.device.impl.OooO0O0"));
        org.junit.Assert.assertEquals(2, DeviceLookupNames.deviceManagers().size());
    }

    @Test
    public void 别的包里的同名混淆类不能被当成设备仓库() {
        // 601 全量里 _m_j.xxx 那种混淆名遍地都是，只有 impl 包下这一个算仓库
        org.junit.Assert.assertFalse(DeviceLookupNames.isDeviceManagerClass(
                "_m_j.OooO0O0"));
        org.junit.Assert.assertFalse(DeviceLookupNames.isDeviceManagerClass(
                "com.xiaomi.smarthome.scene.bridge.OooO00o"));
        org.junit.Assert.assertFalse(DeviceLookupNames.isDeviceManagerClass(null));
        org.junit.Assert.assertFalse(DeviceLookupNames.isDeviceManagerClass(""));
    }

    @Test
    public void 仓库上的七个按String查设备里只有四个算主查询() {
        // 601 impl.OooO0O0 上 (String)->Device 实测 7 个。收窄生效时必须只放 4 个，
        // 否则按 mac 的 OooO0o0 和语义未确认的 OoooOo0 / o0ooOoO 也会被注入。
        String[] onMgr = {"getDeviceByDid", "o00Oo0", "OooOoo", "Ooooo00",
                "OooO0o0", "OoooOo0", "o0ooOoO"};
        int main = 0;
        for (String n : onMgr) {
            if (DeviceLookupNames.isMainLookup(n)) main++;
        }
        org.junit.Assert.assertEquals(4, main);
    }
}

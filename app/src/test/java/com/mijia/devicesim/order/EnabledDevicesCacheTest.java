/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-09 10:45:00 +08:00
 */
package com.mijia.devicesim.order;

import com.mijia.devicesim.core.SimConfig;
import com.mijia.devicesim.core.SimDevice;

import org.junit.Test;

import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * v480：{@link SimConfig#enabledDevices()} 缓存的语义测试。
 *
 * <p>缓存要快，但不能「快错」。这里锁住四条失效口径：
 * 设备数量变化、updatedAt 变化、显式 invalidate，以及内容只读。
 */
public class EnabledDevicesCacheTest {

    private static SimDevice dev(String did, String model, boolean enabled, int sort) {
        SimDevice d = new SimDevice();
        d.did = did;
        d.model = model;
        d.enabled = enabled;
        d.sort = sort;
        return d;
    }

    @Test
    public void repeatedCallsReuseSameInstance() {
        SimConfig cfg = new SimConfig();
        cfg.devices.add(dev("9000000001", "m.a", true, 1));
        List<SimDevice> a = cfg.enabledDevices();
        List<SimDevice> b = cfg.enabledDevices();
        assertSame(a, b);
        assertEquals(1, a.size());
    }

    @Test
    public void sizeChangeInvalidates() {
        SimConfig cfg = new SimConfig();
        cfg.devices.add(dev("9000000001", "m.a", true, 1));
        List<SimDevice> a = cfg.enabledDevices();
        cfg.devices.add(dev("9000000002", "m.b", true, 2));
        List<SimDevice> b = cfg.enabledDevices();
        assertNotSame(a, b);
        assertEquals(2, b.size());
    }

    @Test
    public void updatedAtChangeInvalidates() {
        SimConfig cfg = new SimConfig();
        cfg.devices.add(dev("9000000001", "m.a", true, 1));
        cfg.devices.add(dev("9000000002", "m.b", true, 2));
        List<SimDevice> a = cfg.enabledDevices();
        // 原地把第二台关掉，数量不变——只有 save() 刷新的 updatedAt 能让缓存失效
        cfg.devices.get(1).enabled = false;
        cfg.updatedAt = System.currentTimeMillis();
        List<SimDevice> b = cfg.enabledDevices();
        assertNotSame(a, b);
        assertEquals(1, b.size());
    }

    @Test
    public void explicitInvalidateForcesRecompute() {
        SimConfig cfg = new SimConfig();
        cfg.devices.add(dev("9000000001", "m.a", true, 1));
        cfg.devices.add(dev("9000000002", "m.b", true, 2));
        List<SimDevice> a = cfg.enabledDevices();
        cfg.devices.get(0).sort = 9;      // 只改排序，数量与 updatedAt 都不变
        cfg.invalidateEnabledCache();
        List<SimDevice> b = cfg.enabledDevices();
        assertNotSame(a, b);
        assertEquals("9000000002", b.get(0).did);
    }

    @Test
    public void resultIsReadOnly() {
        SimConfig cfg = new SimConfig();
        cfg.devices.add(dev("9000000001", "m.a", true, 1));
        List<SimDevice> list = cfg.enabledDevices();
        try {
            list.add(dev("9000000002", "m.b", true, 2));
            fail("缓存结果应当只读");
        } catch (UnsupportedOperationException expected) {
            // 期望路径
        }
    }

    @Test
    public void filtersDisabledInvalidAndSorts() {
        SimConfig cfg = new SimConfig();
        cfg.devices.add(dev("9000000003", "m.c", true, 2));
        cfg.devices.add(dev("9000000001", "m.a", false, 1));   // 停用
        cfg.devices.add(dev("", "m.b", true, 1));              // did 空 → isValid false
        cfg.devices.add(dev("9000000002", "m.b", true, 1));
        List<SimDevice> list = cfg.enabledDevices();
        assertEquals(2, list.size());
        assertEquals("9000000002", list.get(0).did);   // sort 1，同 sort 按 did
        assertEquals("9000000003", list.get(1).did);
    }

    @Test
    public void injectDisabledGivesEmptyButStillCached() {
        SimConfig cfg = new SimConfig();
        cfg.devices.add(dev("9000000001", "m.a", true, 1));
        cfg.injectEnabled = false;
        List<SimDevice> a = cfg.enabledDevices();
        assertTrue(a.isEmpty());
        List<SimDevice> b = cfg.enabledDevices();
        assertSame(a, b);
    }
}

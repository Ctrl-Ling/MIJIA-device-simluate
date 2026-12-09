/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-09 12:10:00 +08:00
 */
package com.mijia.devicesim.order;

import com.mijia.devicesim.core.SimConfig;
import com.mijia.devicesim.core.SimDevice;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;

/**
 * v497：{@link SimConfig#findByDid} 的 did 索引缓存语义测试。
 *
 * <p>原来是一次线性扫描，hook 侧每次属性读写/应答都跑一遍；改成索引后必须保证
 * 「查得到」「查不到就是真没有」「增删设备后能重建」，不能为了快查出错设备。
 */
public class SimConfigDidIndexTest {

    private static SimDevice dev(String did, boolean enabled) {
        SimDevice d = new SimDevice();
        d.did = did;
        d.model = "m." + did;
        d.enabled = enabled;
        return d;
    }

    private static SimConfig withDevices(int n) {
        SimConfig cfg = new SimConfig();
        for (int i = 0; i < n; i++) cfg.devices.add(dev("9000" + String.format("%06d", i), true));
        return cfg;
    }

    @Test
    public void findsAllDevicesInLargeList() {
        SimConfig cfg = withDevices(1000);
        assertSame(cfg.devices.get(0), cfg.findByDid("9000000000"));
        assertSame(cfg.devices.get(500), cfg.findByDid("9000000500"));
        assertSame(cfg.devices.get(999), cfg.findByDid("9000000999"));
    }

    @Test
    public void missReturnsNull() {
        SimConfig cfg = withDevices(1000);
        assertNull(cfg.findByDid("9000001000"));
        assertNull(cfg.findByDid(""));
        assertNull(cfg.findByDid(null));
    }

    @Test
    public void sizeChangeRebuildsIndex() {
        SimConfig cfg = withDevices(3);
        cfg.findByDid("9000000002");                 // 先把索引建起来
        cfg.devices.add(dev("9000000003", true));    // 数量变化 → 重建
        assertSame(cfg.devices.get(3), cfg.findByDid("9000000003"));
        assertSame(cfg.devices.get(0), cfg.findByDid("9000000000"));
    }

    @Test
    public void explicitInvalidateKeepsIndexCorrect() {
        SimConfig cfg = withDevices(3);
        assertSame(cfg.devices.get(1), cfg.findByDid("9000000001"));
        cfg.invalidateEnabledCache();                // 保存路径会显式失效
        assertSame(cfg.devices.get(1), cfg.findByDid("9000000001"));
    }

    @Test
    public void enabledLookupKeepsOriginalSemantics() {
        SimConfig cfg = new SimConfig();
        cfg.devices.add(dev("9000000001", false));
        cfg.devices.add(dev("9000000002", true));

        assertNull(cfg.findEnabledByDid("9000000001"));    // 停用的查不到
        assertSame(cfg.devices.get(1), cfg.findEnabledByDid("9000000002"));

        cfg.injectEnabled = false;
        cfg.invalidateEnabledCache();
        assertNull(cfg.findEnabledByDid("9000000002"));    // 全局注入关闭后一律查不到
    }

    @Test
    public void disabledFlagChangeDoesNotNeedRebuild() {
        SimConfig cfg = new SimConfig();
        cfg.devices.add(dev("9000000001", true));
        assertSame(cfg.devices.get(0), cfg.findEnabledByDid("9000000001"));
        // 原地停用不改数量也不改 updatedAt：did 映射本身没变，索引可以继续用
        cfg.devices.get(0).enabled = false;
        assertSame(cfg.devices.get(0), cfg.findByDid("9000000001"));
        assertNull(cfg.findEnabledByDid("9000000001"));
    }
}

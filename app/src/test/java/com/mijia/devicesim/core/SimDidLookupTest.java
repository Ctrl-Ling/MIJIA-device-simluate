package com.mijia.devicesim.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;

/**
 * v687：did 是「谁是谁」的唯一凭据，两层却用了两把尺子。
 *
 * <p>{@link SimConfig#findByDid} 一直按原文查（{@code HashMap} 精确键），而 did 是从
 * {@code config.json} 原样读进来的（{@link SimDevice#fromJson} 不 trim）—— 手改或导入的配置
 * 只要带上首尾空白，这台设备就同时「在清单里」和「查不到」：米家侧墓碑同步删不掉它、
 * HA 映射按 did 找活实例找不到它、hook 拿真实 did 读属性读不到它。</p>
 *
 * <p>这里守住三件事：① 带空白的 did 用真实 did 也能查到；② 原文相等永远优先
 * （清单里同时有 {@code "1"} 与 {@code " 1 "} 时不许互相顶替）；③ 索引重建之后立刻能查到
 * （写后立刻读，别让兜底键留在旧索引里）。</p>
 */
public class SimDidLookupTest {

    private static SimDevice dev(String did, String name) {
        SimDevice d = new SimDevice();
        d.did = did;
        d.name = name;
        d.model = "xiaomi.airc.3rf1r1";
        return d;
    }

    private static SimConfig cfg(SimDevice... devices) {
        SimConfig c = new SimConfig();
        c.devices = new ArrayList<SimDevice>(Arrays.asList(devices));
        return c;
    }

    @Test
    public void 带首尾空白的did_按真实did也能查到那台() {
        SimDevice spaced = dev(" 9202631638 ", "除醛仪");
        SimConfig c = cfg(spaced, dev("9202631640", "主卧空调"));

        assertSame("米家给的 did 是干净的，配置里带空白 —— 必须认得出是同一台",
                spaced, c.findByDid("9202631638"));
        assertSame("原文当然也要查得到", spaced, c.findByDid(" 9202631638 "));
        assertNull("不能变成前缀/模糊匹配", c.findByDid("920263163"));
        assertEquals("清单本身一个字都不许动", " 9202631638 ", c.devices.get(0).did);
    }

    @Test
    public void 原文相等优先_只差空白的两台不许互相顶替() {
        SimDevice plain = dev("1", "干净的那台");
        SimDevice spaced = dev(" 1 ", "带空白的那台");
        SimConfig c = cfg(plain, spaced);

        assertSame("原文相等最可信", plain, c.findByDid("1"));
        assertSame("原文相等最可信", spaced, c.findByDid(" 1 "));
        assertEquals("两台都还在，没被合成一台", 2, c.devices.size());
    }

    @Test
    public void 空白did不参与兜底_查空白仍然是没找到() {
        SimDevice blank = dev("", "没有 did 的老配置");
        SimConfig c = cfg(blank, dev("2", "主卧空调"));

        assertNull("空白 did 本身就认不出是谁，不能接别人的查询", c.findByDid("   "));
        assertSame("原文空串是另一回事，照旧命中", blank, c.findByDid(""));
    }

    @Test
    public void 索引重建之后立刻能查到_写后立刻读() {
        SimConfig c = cfg(dev("1", "客厅"));
        assertNull("还没这台", c.findByDid("9202631638"));

        SimDevice added = dev(" 9202631638 ", "新导入的");
        c.devices.add(added);
        c.updatedAt += 1;   // 保存会刷新 updatedAt，did 索引按它重建

        assertSame("加进来、保存过之后就必须立刻查得到", added, c.findByDid("9202631638"));

        c.invalidateEnabledCache();
        assertSame("显式失效后重建也还在", added, c.findByDid("9202631638"));
    }
}

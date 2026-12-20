package com.mijia.devicesim.core;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

/**
 * 夜间自查第 21 轮：读 spec 的三条来源怎么取舍。
 *
 * <p>坑在「Provider 说没有」和「Provider 没读到」被同一根 null 线吞掉：前者（用户在型号库
 * 删掉了这份 spec）绝不能再用本进程镜像顶上，否则「删了还在」一直复活；后者（模块 App 被
 * MIUI 摁着没起来、binder 超时）必须用镜像，冷启动全靠它。这张取舍表就是分界线。</p>
 */
public class SpecSourceTest {

    private static int pick(boolean root, boolean answered, boolean providerJson, boolean mirror) {
        return ConfigChannel.specSource(root, answered, providerJson, mirror);
    }

    @Test
    public void root兜底优先于其它一切() {
        assertEquals(ConfigChannel.SPEC_SRC_ROOT, pick(true, true, true, true));
        assertEquals(ConfigChannel.SPEC_SRC_ROOT, pick(true, false, false, true));
    }

    @Test
    public void Provider应答有内容就用它() {
        assertEquals(ConfigChannel.SPEC_SRC_PROVIDER, pick(false, true, true, true));
        assertEquals(ConfigChannel.SPEC_SRC_PROVIDER, pick(false, true, true, false));
    }

    @Test
    public void Provider应答说没有就不许拿镜像复活() {
        // 用户刚在型号库删掉这份 spec：镜像里那份是过期的，必须当作没有
        assertEquals(ConfigChannel.SPEC_SRC_NONE, pick(false, true, false, true));
        assertEquals(ConfigChannel.SPEC_SRC_NONE, pick(false, true, false, false));
    }

    @Test
    public void 只有连不上才退回镜像() {
        assertEquals(ConfigChannel.SPEC_SRC_MIRROR, pick(false, false, false, true));
    }

    @Test
    public void 连不上又没镜像就是没有() {
        assertEquals(ConfigChannel.SPEC_SRC_NONE, pick(false, false, false, false));
    }
}

package com.mijia.devicesim.core;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * 夜间自查第 21–22 轮：读 spec 的三条来源怎么取舍。
 *
 * <p>坑在「Provider 说没有」和「Provider 没读到」被同一根 null 线吞掉：前者（用户在型号库
 * 删掉了这份 spec）绝不能再用本进程镜像顶上，否则「删了还在」一直复活；后者（模块 App 被
 * MIUI 摁着没起来、binder 超时）必须用镜像，冷启动全靠它。这张取舍表就是分界线。</p>
 *
 * <p>第 22 轮再分一层：Provider 答了、但「文件在却读不出来」也不许当「确实没有」——
 * 那会顺手清掉还能用的镜像。所以 Provider 应答被折成三态（有 / 确实没有 / 读失败）。</p>
 */
public class SpecSourceTest {

    private static int pick(boolean root, int say, boolean mirror) {
        return ConfigChannel.specSource(root, say, mirror);
    }

    /** 第 21 轮口径的简写：answered=有没有应答、providerJson=应答里有没有内容。*/
    private static int pick(boolean root, boolean answered, boolean providerJson, boolean mirror) {
        int say = answered
                ? ConfigChannel.providerSay(null, providerJson)
                : ConfigChannel.SPEC_SAY_UNREAD;
        return pick(root, say, mirror);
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
        // 第 22 轮：明确「没有」的两种写法（文件不存在 / 内容空白）都算没有
        assertEquals(ConfigChannel.SPEC_SRC_NONE, pick(false, ConfigChannel.SPEC_SAY_ABSENT, true));
    }

    @Test
    public void 只有连不上才退回镜像() {
        assertEquals(ConfigChannel.SPEC_SRC_MIRROR, pick(false, false, false, true));
    }

    @Test
    public void 连不上又没镜像就是没有() {
        assertEquals(ConfigChannel.SPEC_SRC_NONE, pick(false, false, false, false));
    }

    @Test
    public void Provider读失败时退回镜像且不许清它() {
        // 文件在、这次读不出来：说不清有没有 —— 用镜像兜底，但不能把它当过期镜像删掉
        assertEquals(ConfigChannel.SPEC_SRC_MIRROR, pick(false, ConfigChannel.SPEC_SAY_FAILED, true));
        assertEquals(ConfigChannel.SPEC_SRC_NONE, pick(false, ConfigChannel.SPEC_SAY_FAILED, false));
        assertFalse(ConfigChannel.mirrorStale(ConfigChannel.SPEC_SAY_FAILED));
        assertFalse(ConfigChannel.mirrorStale(ConfigChannel.SPEC_SAY_UNREAD));
        assertTrue(ConfigChannel.mirrorStale(ConfigChannel.SPEC_SAY_ABSENT));
        assertFalse(ConfigChannel.mirrorStale(ConfigChannel.SPEC_SAY_PRESENT));
    }

    @Test
    public void 应答状态串折成三态() {
        assertEquals(ConfigChannel.SPEC_SAY_PRESENT,
                ConfigChannel.providerSay(ConfigChannel.SPEC_STATE_PRESENT, true));
        // 状态说有、payload 却空：以内容为准，不能凭空造一份
        assertEquals(ConfigChannel.SPEC_SAY_ABSENT,
                ConfigChannel.providerSay(ConfigChannel.SPEC_STATE_PRESENT, false));
        assertEquals(ConfigChannel.SPEC_SAY_ABSENT,
                ConfigChannel.providerSay(ConfigChannel.SPEC_STATE_ABSENT, false));
        assertEquals(ConfigChannel.SPEC_SAY_FAILED,
                ConfigChannel.providerSay(ConfigChannel.SPEC_STATE_FAILED, false));
        // 老版 Provider 不带状态串：沿用第 21 轮口径（有 payload = 有，否则当没有）
        assertEquals(ConfigChannel.SPEC_SAY_PRESENT, ConfigChannel.providerSay(null, true));
        assertEquals(ConfigChannel.SPEC_SAY_ABSENT, ConfigChannel.providerSay(null, false));
        // 有内容时状态串再怎么错也按有内容走
        assertEquals(ConfigChannel.SPEC_SAY_PRESENT,
                ConfigChannel.providerSay(ConfigChannel.SPEC_STATE_FAILED, true));
    }
}

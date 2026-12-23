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

    /* ---------- 第 24 轮：删 spec 的回执要分清「删了几份 / 本来就没有 / 没删成」 ---------- */

    private static int del(boolean answered, boolean ok, boolean hasCount, int count) {
        return ConfigChannel.deleteResult(answered, ok, hasCount, count);
    }

    @Test
    public void 删除回执_没问到Provider绝不当成没导入过() {
        // Provider 没答（进程没起来 / 超时）：这一趟什么都没删，界面必须说「没删成」
        assertEquals(ConfigChannel.DELETE_FAILED, del(false, false, false, 0));
        // 答了但拒绝删（型号空白 / 文件删不掉）：也不是「本来就没有」
        assertEquals(ConfigChannel.DELETE_FAILED, del(true, false, false, 0));
        assertEquals(ConfigChannel.DELETE_FAILED, del(true, false, true, 0));
    }

    @Test
    public void 删除回执_真删掉的份数原样带回() {
        assertEquals(1, del(true, true, true, 1));
        // 大小写兄弟一起删：两份都要报出来，界面才不是「已删除」三个字糊过去
        assertEquals(3, del(true, true, true, 3));
        // 负份数只可能来自坏应答：当 0 份，不许报成负数
        assertEquals(0, del(true, true, true, -2));
    }

    @Test
    public void 删除回执_一份没删与份数未知都不许混() {
        // 删成功但目录里本来就没有：0 份 → 界面说「没导入过」，不再说「已删除」
        assertEquals(0, del(true, true, true, 0));
        // 老版 Provider 不带份数键：只能说「删了」，不能凭空报 0 份（会把成功说成没导入过）
        assertEquals(ConfigChannel.DELETE_UNKNOWN, del(true, true, false, 0));
        // 成功分支不许落进「没删成」
        assertTrue(del(true, true, true, 2) != ConfigChannel.DELETE_FAILED);
        assertTrue(del(true, true, false, 0) != ConfigChannel.DELETE_FAILED);
    }

    /* ---------- 第 35 轮：「没读到结论」与「确实没有」必须分开 ---------- */

    @Test
    public void 三态里只有明确答没有才算问出了结论() {
        // 超时 / 没应答：这一趟什么都没问出来 —— 负缓存不许长期生效
        assertTrue(ConfigChannel.noVerdict(ConfigChannel.SPEC_SAY_UNREAD));
        // 文件在、这次读不出来：更不该当成「本地没有」
        assertTrue(ConfigChannel.noVerdict(ConfigChannel.SPEC_SAY_FAILED));
        // Provider 明确答「没有」才是确定结论
        assertFalse(ConfigChannel.noVerdict(ConfigChannel.SPEC_SAY_ABSENT));
        // 有内容就不存在「没结论」这回事
        assertFalse(ConfigChannel.noVerdict(ConfigChannel.SPEC_SAY_PRESENT));
    }
}

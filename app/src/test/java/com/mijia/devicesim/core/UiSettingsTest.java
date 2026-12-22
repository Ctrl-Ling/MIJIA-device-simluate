/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-22 17:17:00 +08:00
 */
package com.mijia.devicesim.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * v686：界面与手势设置的纯逻辑。
 *
 * <p>六项里真正容易做错的是三处判定：
 * <ul>
 *   <li>缩放百分比夹紧 —— 键盘输入 60 或 300 时不能把界面撑坏；</li>
 *   <li>跨轴拦截 —— 纵向起手的手势整段不能交给切页，否则列表滚着滚着就翻页；</li>
 *   <li>横移返回松手判定 —— 慢慢拖不到 32% 不算，但快速一划要算。</li>
 * </ul>
 */
public class UiSettingsTest {

    /* ---------- 缩放 ---------- */

    @Test
    public void scaleClampsToRange() {
        assertEquals(80, UiSettings.clampScale(60));
        assertEquals(110, UiSettings.clampScale(300));
        assertEquals(100, UiSettings.clampScale(0));
        assertEquals(95, UiSettings.clampScale(95));
    }

    @Test
    public void scaleFactorMatchesPercent() {
        assertEquals(0.8f, UiSettings.densityFactor(80), 0.0001f);
        assertEquals(1.1f, UiSettings.densityFactor(110), 0.0001f);
        assertEquals(1f, UiSettings.densityFactor(100), 0.0001f);
    }

    @Test
    public void scaledDensityDpiUsesBase() {
        assertEquals(384, UiSettings.scaledDensityDpi(480, 80));
        assertEquals(528, UiSettings.scaledDensityDpi(480, 110));
        assertEquals(160, UiSettings.scaledDensityDpi(0, 100));
    }

    @Test
    public void scaleLabelNeverEscapesRange() {
        assertEquals("80%", UiSettings.scaleLabel(10));
        assertEquals("110%", UiSettings.scaleLabel(1000));
        assertEquals("100%", UiSettings.scaleLabel(100));
    }

    /* ---------- 页面切换手势 ---------- */

    @Test
    public void pagerModeKeysRoundTrip() {
        assertEquals(UiSettings.PAGER_CROSS_AXIS, UiSettings.parsePagerMode("cross_axis"));
        assertEquals(UiSettings.PAGER_NATIVE, UiSettings.parsePagerMode("native"));
        assertEquals(UiSettings.PAGER_NATIVE, UiSettings.parsePagerMode(null));
        assertEquals("cross_axis", UiSettings.pagerModeKey(UiSettings.PAGER_CROSS_AXIS));
        assertEquals(UiSettings.PAGER_NATIVE, UiSettings.nextPagerMode(UiSettings.PAGER_CROSS_AXIS));
    }

    @Test
    public void nativeModeOnlyLocksHorizontal() {
        // 横向明显：给横向锁
        assertEquals(UiSettings.AXIS_HORIZONTAL, UiSettings.lockAxis(UiSettings.PAGER_NATIVE, 40f, 4f, 8));
        // 纵向为主：默认模式不给任何锁（老行为），跨轴模式才锁死纵向
        assertEquals(UiSettings.AXIS_NONE, UiSettings.lockAxis(UiSettings.PAGER_NATIVE, 3f, 40f, 8));
        assertEquals(UiSettings.AXIS_VERTICAL, UiSettings.lockAxis(UiSettings.PAGER_CROSS_AXIS, 3f, 40f, 8));
    }

    @Test
    public void crossAxisRejectsDiagonalStart() {
        // 斜着走（45°）：跨轴拦截要求 2.4 倍横向优势，不给横向锁
        assertEquals(UiSettings.AXIS_NONE, UiSettings.lockAxis(UiSettings.PAGER_CROSS_AXIS, 30f, 28f, 8));
        // 明显的横向：仍然接管
        assertEquals(UiSettings.AXIS_HORIZONTAL, UiSettings.lockAxis(UiSettings.PAGER_CROSS_AXIS, 60f, 6f, 8));
    }

    /* ---------- 横移返回 ---------- */

    @Test
    public void swipeBackNeedsDistanceOrSpeed() {
        int width = 1000;
        assertTrue(UiSettings.swipeBackRelease(340f, width, 0f, 3f));
        assertFalse(UiSettings.swipeBackRelease(200f, width, 0f, 3f));
        // 位移不够但速度够：一次快划
        assertTrue(UiSettings.swipeBackRelease(120f, width, 3000f, 3f));
        assertFalse(UiSettings.swipeBackRelease(120f, width, 300f, 3f));
        // 宽度没量出来时一律不返回，避免误触
        assertFalse(UiSettings.swipeBackRelease(999f, 0, 9999f, 3f));
    }

    @Test
    public void swipeBackFollowAndScrimAreBounded() {
        assertEquals(62f, UiSettings.swipeBackFollow(100f), 0.01f);
        assertEquals(0f, UiSettings.swipeBackScrim(-1f), 0.001f);
        assertEquals(0.38f, UiSettings.swipeBackScrim(3f), 0.001f);
        assertEquals(0.19f, UiSettings.swipeBackScrim(0.5f), 0.001f);
    }

    /* ---------- 预测性返回 ---------- */

    @Test
    public void predictiveBackNeedsApi33() {
        assertFalse(UiSettings.predictiveBackSupported(32));
        assertTrue(UiSettings.predictiveBackSupported(33));
        assertFalse(UiSettings.predictiveBackProgressSupported(33));
        assertTrue(UiSettings.predictiveBackProgressSupported(34));
    }

    @Test
    public void predictiveBackAnimationCurve() {
        assertEquals(1f, UiSettings.predictiveScale(0f), 0.0001f);
        assertEquals(0.92f, UiSettings.predictiveScale(1f), 0.0001f);
        assertEquals(0f, UiSettings.predictiveTranslation(0f, 1080), 0.01f);
        assertEquals(129.6f, UiSettings.predictiveTranslation(1f, 1080), 0.5f);
        // 越界进度被夹紧，不会把页面缩成负数
        assertEquals(0.92f, UiSettings.predictiveScale(5f), 0.0001f);
        assertEquals(24f, UiSettings.predictiveRadiusDp(2f), 0.001f);
    }

    /* ---------- 底栏模糊 ---------- */

    @Test
    public void blurTuningIsSane() {
        assertEquals(8, UiSettings.blurSample(1080));
        assertEquals(4, UiSettings.blurSample(200));
        // 采样图 100 宽取不到比值，落到下限 3；4000 宽落到上限 12；中间按 /22 走
        assertEquals(4, UiSettings.blurRadius(100));
        assertEquals(12, UiSettings.blurRadius(4000));
        assertEquals(6, UiSettings.blurRadius(135));
        assertEquals(120L, UiSettings.blurRefreshDelayMs());
        assertFalse(UiSettings.blurSupported(22));
        assertTrue(UiSettings.blurSupported(28));
    }

    /* ---------- 底栏切页弹簧 ---------- */

    @Test
    public void tabSwitchDurationGrowsAndCaps() {
        assertEquals(300, UiSettings.tabSwitchDurationMs(1));
        assertEquals(370, UiSettings.tabSwitchDurationMs(2));
        assertEquals(440, UiSettings.tabSwitchDurationMs(3));
        // 0 / 负数当 1 页处理，不会算出负时长
        assertEquals(300, UiSettings.tabSwitchDurationMs(0));
        assertEquals(300, UiSettings.tabSwitchDurationMs(-3));
        // 跨很多页也封顶 520ms
        assertEquals(520, UiSettings.tabSwitchDurationMs(10));
    }

    @Test
    public void springStartsAtZeroEndsAtOneWithSmallOvershoot() {
        assertEquals(0f, UiSettings.springProgress(0f), 0.0001f);
        assertEquals(0f, UiSettings.springProgress(-2f), 0.0001f);
        assertEquals(1f, UiSettings.springProgress(1f), 0.0001f);
        assertEquals(1f, UiSettings.springProgress(3f), 0.0001f);
        // 起步比线性快：10% 时间走掉一成半，20% 时间走掉四成
        assertTrue(UiSettings.springProgress(0.1f) > 0.1f);
        assertTrue(UiSettings.springProgress(0.2f) > 0.35f);
        // 收尾前过冲 1% 上下（1200 宽屏约 12px），不能大得露出背景
        float peak = 0f;
        for (int i = 0; i <= 1000; i++) {
            peak = Math.max(peak, UiSettings.springProgress(i / 1000f));
        }
        assertTrue("过冲应大于 1", peak > 1f);
        assertTrue("过冲应小于 1.02，实际 " + peak, peak < 1.02f);
    }

    /* ---------- 底栏选中胶囊的拉伸 ---------- */

    @Test
    public void pillStretchGrowsWithSpeedAndCaps() {
        // 静止（或格子宽还没量出来）时就是原宽
        assertEquals(1f, UiSettings.pillStretch(0f, 300), 0.0001f);
        assertEquals(1f, UiSettings.pillStretch(120f, 0), 0.0001f);
        // 慢速：一帧走格子宽的 1/30，几乎看不出
        float slow = UiSettings.pillStretch(10f, 300);
        assertTrue(slow > 1f && slow < 1.03f);
        // 中速：一帧走 1/10 格子宽，拉长约 6%
        assertEquals(1.06f, UiSettings.pillStretch(30f, 300), 0.005f);
        // 快速：到顶也就 10%，不会盖到隔壁 tab
        assertEquals(1f + UiSettings.PILL_MAX_STRETCH, UiSettings.pillStretch(200f, 300), 0.0001f);
        assertEquals(1f + UiSettings.PILL_MAX_STRETCH, UiSettings.pillStretch(-200f, 300), 0.0001f);
    }
}

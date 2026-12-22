/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-22 22:15:00 +08:00
 */
package com.mijia.devicesim.ui;

import android.content.Context;
import android.view.ViewGroup;

import com.mijia.devicesim.R;
import com.mijia.devicesim.core.UiSettings;

/**
 * 悬浮底栏的两套皮（v686）。
 *
 * <p>Mishka 的 {@code FloatingBottomBarStyle} 只有 Glass / IosLike 两个值，这里照搬：
 * <ul>
 *   <li><b>iOS 风格（液态玻璃）</b>：渐变 + 顶部镜面 + 底部内阴影，本模块 v480 起一直是这套；</li>
 *   <li><b>玻璃</b>：一层半透白 + 细描边，平一些。</li>
 * </ul>
 * 另外，开「模糊效果」时换成压低透明度的同名皮，让 {@link DockBlur} 铺在下面那层模糊透上来；
 * 关掉模糊就换回不透明的那张，底栏不会变成半透明的空壳。
 */
public final class DockStyle {

    private DockStyle() {
    }

    public static void apply(Context ctx, ViewGroup dockFrame) {
        if (ctx == null || dockFrame == null) return;
        int style = UiPrefs.barStyle(ctx);
        boolean blur = UiPrefs.blur(ctx);
        int bg;
        if (style == UiSettings.BAR_GLASS) {
            bg = blur ? R.drawable.bg_tab_dock_glass_blur : R.drawable.bg_tab_dock_glass;
        } else {
            bg = blur ? R.drawable.bg_tab_dock_blur : R.drawable.bg_tab_dock;
        }
        dockFrame.setBackgroundResource(bg);
    }
}

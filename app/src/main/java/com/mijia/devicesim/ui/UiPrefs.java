/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-22 21:50:00 +08:00
 */
package com.mijia.devicesim.ui;

import android.content.Context;
import android.content.SharedPreferences;

import com.mijia.devicesim.core.UiSettings;

/**
 * 界面与手势设置的落盘（v686）。
 *
 * <p>单独一个 SharedPreferences（{@code mijia_devicesim_ui}），不跟设备配置混在一起：
 * 这些是「这台手机上的观感偏好」，导入导出配置时不该跟着走，删设备也不该清掉。
 *
 * <p>默认值刻意选成「装上就和以前的界面一样，但六项都在截图那种推荐状态」：
 * 底栏 iOS 液态玻璃、跨轴拦截、横移返回开、预测性返回开、缩放 100%。
 */
public final class UiPrefs {

    private static final String PREF = "mijia_devicesim_ui";

    private static final String K_BLUR = "blur";
    private static final String K_SCALE = "scale";
    private static final String K_PAGER = "pager_mode";
    private static final String K_SWIPE_BACK = "swipe_back";
    private static final String K_BAR_STYLE = "bar_style";
    private static final String K_PREDICTIVE = "predictive_back";
    private static final String K_VERSION = "ui_version";

    public static final boolean DEF_BLUR = true;
    public static final boolean DEF_SWIPE_BACK = true;
    public static final boolean DEF_PREDICTIVE = true;
    public static final int DEF_PAGER = UiSettings.PAGER_CROSS_AXIS;
    public static final int DEF_BAR = UiSettings.BAR_IOS_LIQUID;

    private UiPrefs() {
    }

    private static SharedPreferences p(Context ctx) {
        return ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
    }

    public static boolean blur(Context ctx) {
        return p(ctx).getBoolean(K_BLUR, DEF_BLUR);
    }

    public static int scale(Context ctx) {
        return UiSettings.clampScale(p(ctx).getInt(K_SCALE, UiSettings.SCALE_DEFAULT));
    }

    public static int pagerMode(Context ctx) {
        return UiSettings.parsePagerMode(p(ctx).getString(K_PAGER, UiSettings.pagerModeKey(DEF_PAGER)));
    }

    public static boolean swipeBack(Context ctx) {
        return p(ctx).getBoolean(K_SWIPE_BACK, DEF_SWIPE_BACK);
    }

    public static int barStyle(Context ctx) {
        String raw = p(ctx).getString(K_BAR_STYLE, null);
        if (raw == null) return DEF_BAR;
        return "glass".equals(raw) ? UiSettings.BAR_GLASS : UiSettings.BAR_IOS_LIQUID;
    }

    public static boolean predictiveBack(Context ctx) {
        return p(ctx).getBoolean(K_PREDICTIVE, DEF_PREDICTIVE);
    }

    /** 每次改动都进位；前台界面靠它判断「设置有变，重建一次」。*/
    public static int version(Context ctx) {
        return p(ctx).getInt(K_VERSION, 0);
    }

    public static void setBlur(Context ctx, boolean v) {
        write(ctx, p(ctx).edit().putBoolean(K_BLUR, v));
    }

    public static void setScale(Context ctx, int percent) {
        write(ctx, p(ctx).edit().putInt(K_SCALE, UiSettings.clampScale(percent)));
    }

    public static void setPagerMode(Context ctx, int mode) {
        write(ctx, p(ctx).edit().putString(K_PAGER, UiSettings.pagerModeKey(mode)));
    }

    public static void setSwipeBack(Context ctx, boolean v) {
        write(ctx, p(ctx).edit().putBoolean(K_SWIPE_BACK, v));
    }

    public static void setBarStyle(Context ctx, int style) {
        write(ctx, p(ctx).edit()
                .putString(K_BAR_STYLE, style == UiSettings.BAR_GLASS ? "glass" : "ios_liquid"));
    }

    public static void setPredictiveBack(Context ctx, boolean v) {
        write(ctx, p(ctx).edit().putBoolean(K_PREDICTIVE, v));
    }

    private static void write(Context ctx, SharedPreferences.Editor editor) {
        editor.putInt(K_VERSION, version(ctx) + 1).apply();
    }
}

package com.mijia.devicesim.ui;

import android.content.Context;
import android.content.SharedPreferences;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;

import com.mijia.devicesim.R;

/**
 * 底栏外观（v551）：悬浮 / 液态玻璃 / 磨砂三个开关的唯一读写与套用入口。
 *
 * <p>只影响界面，不进 devices.json、不进配置备份；换机/清数据后回到默认（三个都开）。
 * 「悬浮底栏」只决定形态（悬浮药丸 / 全宽底栏），玻璃与模糊对两种形态都生效；
 * 关掉「液态玻璃」后，模糊没有可作用的玻璃层，ThemeActivity 里会把这一行置灰。
 */
public final class DockStyle {

    public static final String PREF = "ui_theme";
    public static final String KEY_FLOATING = "dock_floating";
    public static final String KEY_GLASS = "dock_glass";
    public static final String KEY_BLUR = "dock_blur";

    private DockStyle() {
    }

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE);
    }

    public static boolean floating(Context ctx) {
        return prefs(ctx).getBoolean(KEY_FLOATING, true);
    }

    public static boolean glass(Context ctx) {
        return prefs(ctx).getBoolean(KEY_GLASS, true);
    }

    public static boolean blur(Context ctx) {
        return prefs(ctx).getBoolean(KEY_BLUR, true);
    }

    public static void set(Context ctx, String key, boolean value) {
        prefs(ctx).edit().putBoolean(key, value).apply();
    }

    /** 按当前开关把底栏的边距、背景、磨砂层重新套一遍。可在 onCreate/onResume 反复调。*/
    public static void apply(Context ctx, View dock) {
        if (ctx == null || dock == null) return;
        boolean floating = floating(ctx);
        boolean glassOn = glass(ctx);
        boolean blurOn = blur(ctx);

        ViewGroup.LayoutParams raw = dock.getLayoutParams();
        if (raw instanceof ViewGroup.MarginLayoutParams) {
            ViewGroup.MarginLayoutParams lp = (ViewGroup.MarginLayoutParams) raw;
            int side = Ui.dp(ctx, floating ? 16 : 0);
            int bottom = Ui.dp(ctx, floating ? 12 : 0);
            if (lp.leftMargin != side || lp.rightMargin != side
                    || lp.bottomMargin != bottom) {
                lp.leftMargin = side;
                lp.rightMargin = side;
                lp.bottomMargin = bottom;
                dock.setLayoutParams(lp);
            }
        }

        if (!floating) {
            // 全宽形态也吃「液态玻璃」：否则关掉悬浮就只剩一条死白条，和设置里的开关对不上
            dock.setBackgroundResource(glassOn
                    ? R.drawable.bg_tab_dock_classic_glass
                    : R.drawable.bg_tab_dock_classic);
            dock.setElevation(Ui.dp(ctx, glassOn ? 12 : 4));
        } else if (!glassOn) {
            dock.setBackgroundResource(R.drawable.bg_tab_dock_solid);
            dock.setElevation(Ui.dp(ctx, 12));
        } else {
            dock.setBackgroundResource(R.drawable.bg_tab_dock);
            dock.setElevation(Ui.dp(ctx, 12));
        }

        View frost = dock.findViewById(R.id.tab_frost);
        if (frost != null) {
            // 磨砂层跟着玻璃走，不再只管悬浮形态；全宽时换成直角，别在下沿露出圆角缺口
            frost.setBackgroundResource(floating
                    ? R.drawable.bg_tab_frost : R.drawable.bg_tab_frost_flat);
            frost.setVisibility(glassOn && blurOn ? View.VISIBLE : View.GONE);
        }
    }
}

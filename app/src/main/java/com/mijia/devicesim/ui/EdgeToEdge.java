/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-18 02:34:00 +08:00
 */
package com.mijia.devicesim.ui;

import android.app.Activity;
import android.graphics.Color;
import android.os.Build;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;

import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;

/**
 * 系统栏适配的唯一入口。Activity 在 setContentView 之后调一次 {@link #apply(Activity)}。
 *
 * <p>做法是真 edge-to-edge：窗口不再自己躲系统栏，页面画到状态栏/手势条后面，
 * 再由这里把该让的位置补回去。
 *
 * <ul>
 *   <li>状态栏/导航栏透明、关掉导航栏对比遮罩（那层灰就它刷的）、图标保持深色；
 *   <li>顶栏（AppCompat 的 ActionBarContainer）吃状态栏高度当上边距；
 *   <li>内容区吃左右（横屏刘海）、底部（导航栏或输入法，取大的那个）内边距；
 *   <li>顶部不让内边距，而是按顶栏底边的实测位置补差（见 {@link #contentTopPadding}）。
 * </ul>
 *
 * <p>insets 拦在 DecorView 上并消费掉：AppCompat 自己也挂了监听，两套一起跑会把
 * 状态栏高度加两遍。
 */
public final class EdgeToEdge {

    private EdgeToEdge() {
    }

    /** 给一个 Activity 打开 edge-to-edge。onCreate 里 setContentView 之后调一次。*/
    public static void apply(Activity act) {
        if (act == null) return;
        Window window = act.getWindow();
        if (window == null) return;

        prepareBars(window);

        final View decor = window.getDecorView();
        final View content = act.findViewById(android.R.id.content);
        if (content == null) return;
        final View actionBar = findActionBar(decor, 0);

        WindowCompat.setDecorFitsSystemWindows(window, false);

        ViewCompat.setOnApplyWindowInsetsListener(decor, (v, insets) -> {
            relayout(content, actionBar, insets);
            // 顶栏是布局时才量出高度的，insets 回调里拿不到，补一次
            v.post(() -> relayout(content, actionBar, ViewCompat.getRootWindowInsets(v)));
            return WindowInsetsCompat.CONSUMED;
        });

        // 顶栏量出高度、转屏、页面切换都会再走一次布局，这里按实际位置重算，防止顶内边距偏小
        content.addOnLayoutChangeListener((v, l, t, r, bt, ol, ot, or_, ob) ->
                relayout(content, actionBar, ViewCompat.getRootWindowInsets(decor)));

        ViewCompat.requestApplyInsets(decor);
    }

    /** 透明系统栏 + 深色图标 + 关掉导航栏对比遮罩。*/
    private static void prepareBars(Window window) {
        if (window == null) return;
        window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.setStatusBarColor(Color.TRANSPARENT);
            window.setNavigationBarColor(Color.TRANSPARENT);
            // 手势导航没有分隔线，不关掉会有一条浅色描边
            window.setNavigationBarDividerColor(Color.TRANSPARENT);
            // 有的 ROM 会无视主题里的 enforceNavigationBarContrast，这里再钉一次
            window.setNavigationBarContrastEnforced(false);
            window.setStatusBarContrastEnforced(false);
        }
        // 小米/澎湃OS 的手势提示线（小白条）看的是旧版沉浸标记：只设透明颜色、不挂
        // LAYOUT_FULLSCREEN / LAYOUT_HIDE_NAVIGATION 时，系统会在虚拟键区域垫一块不透明底色
        //（小米开发者文档「全面屏手势提示线适配说明」方式2：透明颜色 + 三个 LAYOUT flag）。
        // Android 11+ 的 setDecorFitsSystemWindows(false) 不写这组旧 flag，所以这里显式补上。
        final View decor = window.getDecorView();
        if (decor != null) {
            decor.setSystemUiVisibility(decor.getSystemUiVisibility()
                    | View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                    | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                    | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION);
        }
        WindowInsetsControllerCompat controller = WindowCompat.getInsetsController(window, decor);
        if (controller != null) {
            controller.setAppearanceLightStatusBars(true);
            controller.setAppearanceLightNavigationBars(true);
        }
    }

    /** 按 insets 给顶栏和内容让位。会被多次调用，值没变就不动，避免布局死循环。*/
    private static void relayout(View content, View actionBar, WindowInsetsCompat insets) {
        if (insets == null || content == null) return;
        Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars());
        Insets cut = insets.getInsets(WindowInsetsCompat.Type.displayCutout());
        Insets ime = insets.getInsets(WindowInsetsCompat.Type.ime());
        int left = Math.max(bars.left, cut.left);
        int right = Math.max(bars.right, cut.right);
        int top = Math.max(bars.top, cut.top);
        int bottom = Math.max(Math.max(bars.bottom, cut.bottom), ime.bottom);

        if (actionBar != null) {
            ViewGroup.LayoutParams raw = actionBar.getLayoutParams();
            if (raw instanceof ViewGroup.MarginLayoutParams) {
                ViewGroup.MarginLayoutParams lp = (ViewGroup.MarginLayoutParams) raw;
                if (lp.topMargin != top) {
                    lp.topMargin = top;
                    actionBar.setLayoutParams(lp);
                }
            }
        }

        int topPad = contentTopPadding(content, actionBar, top);
        if (content.getPaddingLeft() != left || content.getPaddingTop() != topPad
                || content.getPaddingRight() != right || content.getPaddingBottom() != bottom) {
            content.setPadding(left, topPad, right, bottom);
        }
    }

    /**
     * 内容顶距：按「顶栏底边到内容顶边」的实测位置算，不按高度硬加。
     *
     * <p>不同 AppCompat 屏幕布局下内容位置不一样：顶栏覆盖式（ActionBarOverlayLayout）时内容从 y=0
     * 起画，要让出 状态栏 + 顶栏；普通竖排（abc_screen_simple）时内容本来就在顶栏下面，再让一次
     * 就会空出一大块。用两者的窗口坐标相减，两种布局都只让该让的那一段。
     */
    private static int contentTopPadding(View content, View actionBar, int statusTop) {
        if (actionBar == null) return statusTop;
        int barHeight = actionBar.getHeight();
        if (barHeight <= 0) return statusTop; // 还没量出来，先用状态栏高度，布局完成后再重算
        int[] barLoc = new int[2];
        int[] contentLoc = new int[2];
        actionBar.getLocationInWindow(barLoc);
        content.getLocationInWindow(contentLoc);
        return Math.max(0, barLoc[1] + barHeight - contentLoc[1]);
    }

    /**
     * 找 AppCompat 的顶栏容器。
     *
     * <p>不写死 id：不同 AppCompat 版本的布局里 id 有的是框架 id、有的是库内 id，
     * 按类名找更稳。找不到就返回 null，内容只让状态栏高度。
     */
    private static View findActionBar(View view, int depth) {
        if (view == null || depth > 6) return null;
        if (view.getClass().getSimpleName().contains("ActionBarContainer")) return view;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                View hit = findActionBar(group.getChildAt(i), depth + 1);
                if (hit != null) return hit;
            }
        }
        return null;
    }
}

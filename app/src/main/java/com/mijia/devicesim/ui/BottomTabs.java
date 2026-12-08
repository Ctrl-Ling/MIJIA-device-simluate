/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-08 20:35:00 +08:00
 */
package com.mijia.devicesim.ui;

import android.app.Activity;
import android.content.Intent;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.OvershootInterpolator;
import android.widget.ImageView;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.recyclerview.widget.RecyclerView;

import com.mijia.devicesim.R;

/**
 * 底部四 tab 的接线员（v480 起带液态玻璃动效）。
 *
 * <p>三件事：
 * <ol>
 *   <li>点 tab / 左右滑动去哪：模拟设备、更多 是 {@link MainActivity} 的两页，库和语音是独立页面；</li>
 *   <li>选中胶囊怎么滑：四个 item 等宽，胶囊按目标 item 的边界做位移动画（带一点过冲，像被吸过去）；
 *       新选中的图标同时弹一下再落回，模拟液态玻璃的吸附手感；</li>
 *   <li>往下翻让位、往上翻回来：给 RecyclerView / ScrollView 挂同一套收放。</li>
 * </ol>
 *
 * <p>跨页统一走 {@link #switchTo}：按 tab 序号判断方向，套左右滑动的页面过渡，
 * 不再用系统默认的生硬闪现。
 */
public final class BottomTabs {

    public static final int TAB_DEVICES = 0;
    public static final int TAB_LIBRARY = 1;
    public static final int TAB_VOICE = 2;
    public static final int TAB_MORE = 3;

    /** 浮条高度（include 与代码包边都用这个数）。*/
    public static final int DOCK_HEIGHT_DP = 62;

    /** MainActivity 用它把「切到第几页」接回自己的两页容器。*/
    public interface Host {
        void onTabSelected(int tab);
    }

    /** 发起页带这个 extra 让 MainActivity 直接落在指定页。*/
    public static final String EXTRA_TAB = "com.mijia.devicesim.EXTRA_TAB";
    /** 本页初始 tab；语音/设备库页只做高亮，不用它跳转。*/
    public static final String EXTRA_CURRENT_TAB = "com.mijia.devicesim.EXTRA_CURRENT_TAB";

    private final AppCompatActivity act;
    private final View dock;
    private final View indicator;
    private final View inner;
    private final View[] items;
    private final ImageView[] icons;
    private final TextView libraryLabel;
    private final int[] tabs = {TAB_DEVICES, TAB_LIBRARY, TAB_VOICE, TAB_MORE};
    private final String libraryText;
    private int current;
    private boolean hidden;
    private boolean placed;

    private BottomTabs(AppCompatActivity act, View dock, int current) {
        this.act = act;
        this.dock = dock;
        this.indicator = dock.findViewById(R.id.tab_indicator);
        this.items = new View[]{
                dock.findViewById(R.id.tab_item_devices),
                dock.findViewById(R.id.tab_item_library),
                dock.findViewById(R.id.tab_item_voice),
                dock.findViewById(R.id.tab_item_more)};
        this.icons = new ImageView[]{
                dock.findViewById(R.id.tab_icon_devices),
                dock.findViewById(R.id.tab_icon_library),
                dock.findViewById(R.id.tab_icon_voice),
                dock.findViewById(R.id.tab_icon_more)};
        this.inner = (View) items[0].getParent();
        this.libraryLabel = dock.findViewById(R.id.tab_label_library);
        this.libraryText = libraryLabel == null ? "" : libraryLabel.getText().toString();
        this.current = current;
        for (int i = 0; i < items.length; i++) {
            final int tab = tabs[i];
            items[i].setOnClickListener(v -> onTabClick(tab));
        }
        // 尺寸定下来才知道每个 item 多宽：布局变化时重新贴一次胶囊（方向、横竖屏都吃这套）
        dock.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            if (!placed || (r - l) != (or - ol) || (b - t) != (ob - ot)) {
                placeIndicator(current, false);
                placed = true;
            }
        });
        select(current);
    }

    /** 把浮条接上当前页；current 传本页自己的 tab。*/
    public static BottomTabs attach(AppCompatActivity act, View dock, int current) {
        return new BottomTabs(act, dock, current);
    }

    private void onTabClick(int tab) {
        show();
        if (tab == current) return;
        if (act instanceof Host) {
            ((Host) act).onTabSelected(tab);
            return;
        }
        switchTo(act, current, tab);
    }

    /**
     * 带方向过渡地切到另一个 tab。
     * 目标序号更大 = 向前（新页从右进、旧页往左退），更小 = 向后，两个方向都套左右滑动。
     */
    public static void switchTo(Activity act, int from, int to) {
        if (act == null || from == to) return;
        boolean forward = to > from;
        Intent intent;
        if (to == TAB_LIBRARY) {
            intent = new Intent(act, ModelLibraryActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
        } else if (to == TAB_VOICE) {
            intent = new Intent(act, VoiceRulesActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT);
        } else {
            intent = new Intent(act, MainActivity.class)
                    .putExtra(EXTRA_TAB, to)
                    .addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
                            | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        }
        act.startActivity(intent);
        act.overridePendingTransition(
                forward ? R.anim.tab_slide_in_right : R.anim.tab_slide_in_left,
                forward ? R.anim.tab_slide_out_left : R.anim.tab_slide_out_right);
    }

    /** 只改高亮与胶囊位置；MainActivity 切页后调它同步底部。*/
    public void select(int tab) {
        current = tab;
        for (int i = 0; i < items.length; i++) {
            items[i].setSelected(tabs[i] == tab);
        }
        if (placed) {
            placeIndicator(tab, true);
            bounceIcon(tab);
        } else {
            placeIndicator(tab, false);
            resetIcons();
        }
        show();
    }

    public int currentTab() {
        return current;
    }

    /** 设备库有新版时在 tab 文字后面挂个短标记，不再挤占首页一整行。*/
    public void setLibraryBadge(CharSequence badge) {
        if (libraryLabel == null) return;
        if (badge == null || badge.length() == 0) {
            libraryLabel.setText(libraryText);
        } else {
            libraryLabel.setText(libraryText + " · " + badge);
        }
    }

    /* ---------- 选中胶囊与图标吸附 ---------- */

    private void placeIndicator(int tab, boolean smooth) {
        if (tab < 0 || tab >= items.length) return;
        View item = items[tab];
        if (dock.getWidth() <= 0 || item.getWidth() <= 0 || indicator == null) return;

        int inset = dp(3);
        int width = item.getWidth() - inset * 2;
        ViewGroup.LayoutParams lp = indicator.getLayoutParams();
        if (lp.width != width) {
            lp.width = width;
            indicator.setLayoutParams(lp);
        }
        // item 与 inner 同处浮条内边距里，两者左边重合，所以位移直接用 item.getLeft()
        float target = item.getLeft() + inset;
        indicator.animate().cancel();
        if (!smooth) {
            indicator.setTranslationX(target);
            indicator.setScaleX(1f);
            return;
        }
        indicator.animate()
                .translationX(target)
                .setDuration(300L)
                .setInterpolator(new OvershootInterpolator(1.35f))
                .start();
    }

    /** 新选中的图标弹起约 2dp 再落回；其余图标立即归位，避免两个一起晃。*/
    private void bounceIcon(int tab) {
        resetIcons();
        if (tab < 0 || tab >= icons.length || icons[tab] == null) return;
        final ImageView ic = icons[tab];
        ic.animate()
                .scaleX(1.16f).scaleY(1.16f).translationY(-dp(2))
                .setDuration(160L)
                .setInterpolator(new OvershootInterpolator(3.2f))
                .withEndAction(() -> ic.animate()
                        .scaleX(1f).scaleY(1f).translationY(0f)
                        .setDuration(160L)
                        .setInterpolator(new DecelerateInterpolator())
                        .start())
                .start();
    }

    private void resetIcons() {
        for (ImageView ic : icons) {
            if (ic == null) continue;
            ic.animate().cancel();
            ic.setScaleX(1f);
            ic.setScaleY(1f);
            ic.setTranslationY(0f);
        }
    }

    /* ---------- 滚动收放 ---------- */

    /** 列表往下翻就把浮条滑走、往上翻再滑回来。*/
    public void bindHideOnScroll(@NonNull RecyclerView rv) {
        rv.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrolled(@NonNull RecyclerView v, int dx, int dy) {
                applyScroll(dy);
            }
        });
    }

    /** 整页滚动的页面（语音指令表）同样吃这套。*/
    public void bindHideOnScroll(@NonNull ScrollView sv) {
        sv.setOnScrollChangeListener((v, sx, sy, osx, osy) -> applyScroll(sy - osy));
    }

    private void applyScroll(int dy) {
        if (dy > 7) hide();
        else if (dy < -7) show();
    }

    private void hide() {
        if (hidden) return;
        hidden = true;
        dock.animate()
                .translationY(dock.getHeight() > 0 ? dock.getHeight() + dp(18) : dp(80))
                .alpha(0.85f)
                .setDuration(200L)
                .start();
    }

    /** 切页、回到前台、点 tab 时都要确保浮条在。*/
    public void show() {
        if (!hidden) {
            dock.animate().cancel();
            dock.setTranslationY(0f);
            dock.setAlpha(1f);
            return;
        }
        hidden = false;
        dock.animate()
                .translationY(0f)
                .alpha(1f)
                .setDuration(220L)
                .start();
    }

    private int dp(int v) {
        return Math.round(dock.getResources().getDisplayMetrics().density * v);
    }

    /** 给不适配 AppCompatActivity 的纯 Activity 留个口（目前没有，保留避免误用）。*/
    static Intent tabIntent(Activity from, int tab) {
        return new Intent(from, MainActivity.class)
                .putExtra(EXTRA_TAB, tab)
                .addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT | Intent.FLAG_ACTIVITY_SINGLE_TOP);
    }
}

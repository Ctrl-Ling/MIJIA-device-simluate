/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-08 20:55:00 +08:00
 */
package com.mijia.devicesim.ui;

import android.view.View;
import android.view.ViewGroup;
import android.view.animation.OvershootInterpolator;
import android.widget.ImageView;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.recyclerview.widget.RecyclerView;

import com.mijia.devicesim.R;

/**
 * 底部四 tab 的接线员（v482 起四页同窗）。
 *
 * <p>三件事：
 * <ol>
 *   <li>点 tab / 左右滑动去哪：四页全部住在 {@link MainActivity} 同一个窗口里，切页只是切可见性；</li>
 *   <li>选中胶囊怎么滑：四个 item 等宽，胶囊按目标 item 的边界做位移动画（带一点过冲，像被吸过去）；
 *       新选中的图标同时弹一下再落回，模拟液态玻璃的吸附手感；</li>
 *   <li>往下翻让位、往上翻回来：给 RecyclerView / ScrollView 挂同一套收放。</li>
 * </ol>
 *
 * <p>跨页过渡由宿主 {@link Host#onTabSelected} 统一处理：同一窗口内内容滑入，
 * 浮条原地不动，不再有跨 Activity 的窗口闪现。
 */
public final class BottomTabs {

    public static final int TAB_DEVICES = 0;
    public static final int TAB_LIBRARY = 1;
    public static final int TAB_VOICE = 2;
    public static final int TAB_MORE = 3;


    /** MainActivity 用它把「切到第几页」接回自己的两页容器。*/
    public interface Host {
        void onTabSelected(int tab);
    }

    /** 发起页带这个 extra 让 MainActivity 直接落在指定页。*/
    public static final String EXTRA_TAB = "com.mijia.devicesim.EXTRA_TAB";

    private final AppCompatActivity act;
    private final View dock;
    private final View bubble;
    private final ImageView bubbleIcon;
    private final View inner;
    private final View[] items;
    private final ImageView[] icons;
    private final TextView libraryLabel;
    private final int[] iconRes = {
            R.drawable.ic_tab_devices, R.drawable.ic_tab_library,
            R.drawable.ic_tab_voice, R.drawable.ic_tab_more};
    private final int[] tabs = {TAB_DEVICES, TAB_LIBRARY, TAB_VOICE, TAB_MORE};
    private final String libraryText;
    private int current;
    private boolean hidden;
    private boolean placed;

    private BottomTabs(AppCompatActivity act, View dock, int current) {
        this.act = act;
        this.dock = dock;
        this.bubble = dock.findViewById(R.id.tab_bubble);
        this.bubbleIcon = dock.findViewById(R.id.tab_bubble_icon);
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
            if (!placed) {
                placed = true;
                placeBubble(current, false);
            } else if ((r - l) != (or - ol) || (b - t) != (ob - ot)) {
                placeBubble(current, false);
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
        }
    }

    /** 只改高亮与胶囊位置；MainActivity 切页后调它同步底部。*/
    public void select(int tab) {
        current = tab;
        for (int i = 0; i < items.length; i++) {
            boolean on = tabs[i] == tab;
            items[i].setSelected(on);
            // 选中项的图标藏起来，只留圆块里那一枚，避免一里一外两个图标
            if (icons[i] != null) icons[i].setAlpha(on ? 0f : 1f);
        }
        if (placed) {
            placeBubble(tab, true);
            bounceBubble();
        } else {
            placeBubble(tab, false);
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

    /* ---------- 选中圆块 ---------- */

    /** 把 40dp 圆块贴到目标 item 的中间；圆块比药丸高，顶端会露在药丸外面。*/
    private void placeBubble(int tab, boolean smooth) {
        if (tab < 0 || tab >= items.length || bubble == null) return;
        View item = items[tab];
        if (dock.getWidth() <= 0 || item.getWidth() <= 0) return;

        bubble.setVisibility(View.VISIBLE);
        if (bubbleIcon != null && tab < iconRes.length) {
            bubbleIcon.setImageResource(iconRes[tab]);
        }
        int width = bubble.getWidth() > 0 ? bubble.getWidth() : Ui.dp(act, 40);
        // 圆块 layout_gravity=start，基准 x 已经是 dock 的左内边距；item.getLeft() 相对的是同一层内边距
        float target = item.getLeft() + (item.getWidth() - width) / 2f;
        bubble.animate().cancel();
        if (!smooth) {
            bubble.setTranslationX(target);
            bubble.setScaleX(1f);
            bubble.setScaleY(1f);
            return;
        }
        bubble.animate()
                .translationX(target)
                .setDuration(300L)
                .setInterpolator(new OvershootInterpolator(1.2f))
                .start();
    }

    /** 圆块落到新位置后弹一下，代替原来图标的弹起。*/
    private void bounceBubble() {
        if (bubble == null) return;
        bubble.setScaleX(0.86f);
        bubble.setScaleY(0.86f);
        bubble.animate()
                .scaleX(1f).scaleY(1f)
                .setDuration(220L)
                .setInterpolator(new OvershootInterpolator(2.6f))
                .start();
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
                .translationY(dock.getHeight() > 0 ? dock.getHeight() + Ui.dp(act, 18) : Ui.dp(act, 80))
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

}

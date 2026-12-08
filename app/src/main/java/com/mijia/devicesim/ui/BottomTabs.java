/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-08 19:41:00 +08:00
 */
package com.mijia.devicesim.ui;

import android.app.Activity;
import android.content.Intent;
import android.view.View;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.recyclerview.widget.RecyclerView;

import com.mijia.devicesim.R;

/**
 * 底部四 tab 的接线员：长相在 {@code res/layout/view_bottom_tabs.xml}，这里只管三件事——
 *
 * <ol>
 *   <li>点 tab 去哪：模拟设备 / 更多 是同一个 {@link MainActivity} 的两页，库和语音是独立页面；</li>
 *   <li>高亮谁：选中项加 {@code selected}（图标和文字靠 duplicateParentState 跟着变色）；</li>
 *   <li>往下翻自动让位、往上翻再浮回来：给 RecyclerView / ScrollView 挂同一套收放。</li>
 * </ol>
 *
 * <p>四个页面各含一份同样的浮条，切页用 {@code REORDER_TO_FRONT} 复用已有实例，
 * 不会越点越深、状态也不会被重建。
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
    /** 本页初始 tab；语音/设备库页只做高亮，不用它跳转。*/
    public static final String EXTRA_CURRENT_TAB = "com.mijia.devicesim.EXTRA_CURRENT_TAB";

    private final AppCompatActivity act;
    private final View dock;
    private final View[] items;
    private final TextView libraryLabel;
    private final int[] tabs = {TAB_DEVICES, TAB_LIBRARY, TAB_VOICE, TAB_MORE};
    private final String libraryText;
    private int current;
    private boolean hidden;

    private BottomTabs(AppCompatActivity act, View dock, int current) {
        this.act = act;
        this.dock = dock;
        this.items = new View[]{
                dock.findViewById(R.id.tab_item_devices),
                dock.findViewById(R.id.tab_item_library),
                dock.findViewById(R.id.tab_item_voice),
                dock.findViewById(R.id.tab_item_more)};
        this.libraryLabel = dock.findViewById(R.id.tab_label_library);
        this.libraryText = libraryLabel == null ? "" : libraryLabel.getText().toString();
        this.current = current;
        for (int i = 0; i < items.length; i++) {
            final int tab = tabs[i];
            items[i].setOnClickListener(v -> onTabClick(tab));
        }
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
        if (tab == TAB_LIBRARY) {
            act.startActivity(new Intent(act, ModelLibraryActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT));
        } else if (tab == TAB_VOICE) {
            act.startActivity(new Intent(act, VoiceRulesActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT));
        } else {
            act.startActivity(new Intent(act, MainActivity.class)
                    .putExtra(EXTRA_TAB, tab)
                    .addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
                            | Intent.FLAG_ACTIVITY_SINGLE_TOP));
        }
    }

    /** 只改高亮，不触发跳转；MainActivity 切页后调它同步底部。*/
    public void select(int tab) {
        current = tab;
        for (int i = 0; i < items.length; i++) {
            items[i].setSelected(tabs[i] == tab);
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
                .translationY(dock.getHeight() > 0 ? dock.getHeight() + dp(18) : dp(78))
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

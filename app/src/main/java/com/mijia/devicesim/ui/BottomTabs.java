/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-22 17:17:00 +08:00
 */
package com.mijia.devicesim.ui;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.AccelerateInterpolator;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.OvershootInterpolator;
import android.widget.ImageView;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.recyclerview.widget.RecyclerView;

import com.mijia.devicesim.R;
import com.mijia.devicesim.core.UiSettings;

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
    /** v691：胶囊的位移动画，快速连点 tab 时要能打断上一次。*/
    private ValueAnimator pillAnim;

    private BottomTabs(AppCompatActivity act, View dock, int current) {
        this.act = act;
        this.dock = dock;
        // v667：选中态不再铺一块白色胶囊，布局里的 tab_indicator 已经撤掉。
        // 位置动画那套代码留着（indicator 为空时 placeIndicator 会直接返回），
        // 图标弹一下的手感保持不变。
        // v691：对照「节点 / Mishka」补回来 —— 那块白块观感不对，但 Mishka 的指示器是主题绿 15%
        // 的淡胶囊，压在玻璃上不抢眼。布局里重新有了 tab_indicator，这里接上。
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
            if (!placed) {
                placed = true;
                placeIndicator(current, false);
            } else if ((r - l) != (or - ol) || (b - t) != (ob - ot)) {
                placeIndicator(current, false);
            }
        });
        select(current);
    }

    /** 把浮条接上当前页；current 传本页自己的 tab。*/
    public static BottomTabs attach(AppCompatActivity act, View dock, int current) {
        return new BottomTabs(act, dock, current);
    }

    private void onTabClick(int tab) {
        showNow();
        if (tab == current) return;
        if (act instanceof Host) {
            ((Host) act).onTabSelected(tab);
        }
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
        showNow();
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

        int inset = Ui.dp(act, 4);
        int width = item.getWidth() - inset * 2;
        ViewGroup.LayoutParams lp = indicator.getLayoutParams();
        if (lp.width != width) {
            lp.width = width;
            indicator.setLayoutParams(lp);
        }
        // item 与 inner 同处浮条内边距里，两者左边重合，所以位移直接用 item.getLeft()
        final float target = item.getLeft() + inset;
        indicator.animate().cancel();
        if (pillAnim != null) pillAnim.cancel();
        indicator.setScaleX(1f);
        if (!smooth) {
            indicator.setTranslationX(target);
            return;
        }
        // v691：照 Mishka 的 dampedDrag —— 位移走弹簧（和切页同一套曲线），
        // 途中按每帧位移把胶囊横向拉长一点（最多 10%），落定再收回原宽。
        final float from = indicator.getTranslationX();
        final int cell = item.getWidth();
        final ValueAnimator anim = ValueAnimator.ofFloat(0f, 1f);
        anim.setDuration(UiSettings.TAB_SWITCH_MS);
        anim.setInterpolator(new SpringInterpolator());
        final float[] last = {from};
        anim.addUpdateListener(a -> {
            float p = (Float) a.getAnimatedValue();
            float x = from + (target - from) * p;
            indicator.setTranslationX(x);
            indicator.setScaleX(UiSettings.pillStretch(x - last[0], cell));
            last[0] = x;
        });
        final boolean[] interrupted = {false};
        anim.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationCancel(Animator a) {
                interrupted[0] = true;
            }

            @Override
            public void onAnimationEnd(Animator a) {
                // 被打断（快速连点）时不要归位到旧目标，交给新动画接着滑
                if (interrupted[0]) return;
                indicator.setTranslationX(target);
                indicator.setScaleX(1f);
            }
        });
        pillAnim = anim;
        anim.start();
    }

    /** 新选中的图标弹起约 2dp 再落回；其余图标立即归位，避免两个一起晃。*/
    private void bounceIcon(int tab) {
        resetIcons();
        if (tab < 0 || tab >= icons.length || icons[tab] == null) return;
        final ImageView ic = icons[tab];
        ic.animate()
                .scaleX(1.16f).scaleY(1.16f).translationY(-Ui.dp(act, Ui.SPACE_XS))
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

    /** 往下翻：浮条滑出屏幕（200ms）。已经在外面就不重复播。*/
    private void hide() {
        if (hidden) return;
        hidden = true;
        dock.animate()
                .translationY(dock.getHeight() > 0 ? dock.getHeight() + Ui.dp(act, 18) : Ui.dp(act, 80))
                .alpha(0.85f)
                .setDuration(200L)
                .setInterpolator(new AccelerateInterpolator(1.4f))
                .start();
    }

    /**
     * 往上翻：浮条弹回来（220ms，带一点过冲）。
     *
     * <p>v688：以前这里是「{@code !hidden} 就 cancel + 归位」。上滑时 RecyclerView 每帧都
     * 调一次 {@code applyScroll}，第一帧刚起动画、第二帧就把它取消掉直接归位，看上去
     * 就是「没有弹出动画」。现在只认状态：已经在该露出的状态就什么都不做，让正在播的
     * 动画自己走完；真要立刻归位走 {@link #showNow()}。
     */
    public void show() {
        if (!hidden) return;
        hidden = false;
        dock.animate().cancel();
        dock.animate()
                .translationY(0f)
                .alpha(1f)
                .setDuration(220L)
                .setInterpolator(new OvershootInterpolator(0.85f))
                .start();
    }

    /** 立刻归位、不带动画：切页 / 回前台 / 换 tab 时用，避免浮条在屏幕上滑来滑去。*/
    public void showNow() {
        hidden = false;
        dock.animate().cancel();
        dock.setTranslationY(0f);
        dock.setAlpha(1f);
    }

}

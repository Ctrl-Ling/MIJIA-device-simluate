/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-22 22:05:00 +08:00
 */
package com.mijia.devicesim.ui;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Outline;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.ViewTreeObserver;
import android.widget.FrameLayout;
import android.widget.ImageView;

import com.mijia.devicesim.core.UiSettings;

/**
 * 底栏「表面模糊」（v686）：把浮条下面那一条页面真正模糊掉。
 *
 * <p>Mishka 那边是 Compose 的 backdrop 层；这边没有 backdrop API，做法是：
 * <ol>
 *   <li>把页面根视图按浮条所在的窗口矩形，缩到 1/8 画进一张 Bitmap；</li>
 *   <li>在采样图上做三遍盒式模糊（半径按图宽换算）；</li>
 *   <li>把结果铺在浮条最底层，再由半透明的玻璃底（alpha 调低）压一层。</li>
 * </ol>
 *
 * <p>刷新时机：页面滚动停止 120ms 后、布局变化后、切页后。滚动过程中不刷 ——
 * 每次滚动都抓一帧会把列表的滑动帧率拖下来，而磨砂本身在滚动中也看不出细节。
 *
 * <p>顶栏没有做：本模块的内容区在 ActionBar 下方开始，没有内容从顶栏下面滚过，
 * 抓不出可模糊的东西；顶栏保持不透明底色（设置页里写明了这一点）。
 */
public final class DockBlur {

    private final View source;
    private final ViewGroup dockFrame;
    private final ImageView backdrop;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable refreshTask = this::refresh;
    private Bitmap last;

    private DockBlur(View source, ViewGroup dockFrame) {
        this.source = source;
        this.dockFrame = dockFrame;
        this.backdrop = new ImageView(source.getContext());
        backdrop.setScaleType(ImageView.ScaleType.FIT_XY);
        backdrop.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        dockFrame.addView(backdrop, 0, lp);
        // 圆角裁剪：浮条外框是 32dp 圆角，模糊层不能露出直角
        final float radius = Ui.dp(source.getContext(), 32);
        dockFrame.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), radius);
            }
        });
        dockFrame.setClipToOutline(true);
    }

    /** 给浮条挂上模糊层；返回 null 表示当前设置下不需要模糊。*/
    public static DockBlur attach(View source, ViewGroup dockFrame) {
        if (source == null || dockFrame == null) return null;
        if (!UiPrefs.blur(source.getContext())) return null;
        if (!UiSettings.blurSupported(android.os.Build.VERSION.SDK_INT)) return null;
        DockBlur blur = new DockBlur(source, dockFrame);
        blur.bind();
        return blur;
    }

    private void bind() {
        source.getViewTreeObserver().addOnScrollChangedListener(scrollListener);
        source.addOnLayoutChangeListener(layoutListener);
        source.post(this::refresh);
    }

    private final ViewTreeObserver.OnScrollChangedListener scrollListener = this::schedule;

    private final View.OnLayoutChangeListener layoutListener =
            (v, l, t, r, b, ol, ot, or, ob) -> schedule();

    private Void schedule() {
        handler.removeCallbacks(refreshTask);
        handler.postDelayed(refreshTask, UiSettings.blurRefreshDelayMs());
        return null;
    }

    /** 立刻重抓一次（切页、设置变更时用）。*/
    public void refreshNow() {
        handler.removeCallbacks(refreshTask);
        refresh();
    }

    private void refresh() {
        if (!dockFrame.isAttachedToWindow() || !source.isAttachedToWindow()) return;
        int w = dockFrame.getWidth();
        int h = dockFrame.getHeight();
        if (w <= 0 || h <= 0 || source.getWidth() <= 0) return;

        int[] srcLoc = new int[2];
        int[] dockLoc = new int[2];
        source.getLocationInWindow(srcLoc);
        dockFrame.getLocationInWindow(dockLoc);
        int left = dockLoc[0] - srcLoc[0];
        int top = dockLoc[1] - srcLoc[1];
        // 浮条可能被页面滑动的父容器带着偏移；右上角越界时直接放弃这一帧，下一帧再说
        if (left < 0 || top < 0) return;
        if (left + w > source.getWidth() || top + h > source.getHeight()) return;

        int sample = UiSettings.blurSample(w);
        int sw = Math.max(1, w / sample);
        int sh = Math.max(1, h / sample);
        Bitmap bmp;
        try {
            bmp = Bitmap.createBitmap(sw, sh, Bitmap.Config.ARGB_8888);
        } catch (OutOfMemoryError e) {
            return;
        }
        Canvas canvas = new Canvas(bmp);
        canvas.scale(1f / sample, 1f / sample);
        canvas.translate(-left, -top);
        source.draw(canvas);
        boxBlur(bmp, UiSettings.blurRadius(sw));

        backdrop.setImageBitmap(bmp);
        // 旧图不主动 recycle：ImageView 可能还有一帧没画完，交给 GC 更省事（每张也就几 KB）
        last = bmp;
    }

    /** 三遍盒式模糊：足够得到「磨砂」观感，采样图上几十微秒一趟。*/
    private static void boxBlur(Bitmap bmp, int radius) {
        int w = bmp.getWidth();
        int h = bmp.getHeight();
        if (w < 2 || h < 2 || radius < 1) return;
        int[] src = new int[w * h];
        int[] dst = new int[w * h];
        bmp.getPixels(src, 0, w, 0, 0, w, h);
        for (int pass = 0; pass < 3; pass++) {
            blurHorizontal(src, dst, w, h, radius);
            blurVertical(dst, src, w, h, radius);
        }
        bmp.setPixels(src, 0, w, 0, 0, w, h);
    }

    private static void blurHorizontal(int[] in, int[] out, int w, int h, int r) {
        for (int y = 0; y < h; y++) {
            int row = y * w;
            for (int x = 0; x < w; x++) {
                int a = 0, rr = 0, gg = 0, bb = 0, n = 0;
                int from = Math.max(0, x - r);
                int to = Math.min(w - 1, x + r);
                for (int i = from; i <= to; i++) {
                    int c = in[row + i];
                    a += (c >>> 24) & 0xFF;
                    rr += (c >> 16) & 0xFF;
                    gg += (c >> 8) & 0xFF;
                    bb += c & 0xFF;
                    n++;
                }
                out[row + x] = ((a / n) << 24) | ((rr / n) << 16) | ((gg / n) << 8) | (bb / n);
            }
        }
    }

    private static void blurVertical(int[] in, int[] out, int w, int h, int r) {
        for (int x = 0; x < w; x++) {
            for (int y = 0; y < h; y++) {
                int a = 0, rr = 0, gg = 0, bb = 0, n = 0;
                int from = Math.max(0, y - r);
                int to = Math.min(h - 1, y + r);
                for (int i = from; i <= to; i++) {
                    int c = in[i * w + x];
                    a += (c >>> 24) & 0xFF;
                    rr += (c >> 16) & 0xFF;
                    gg += (c >> 8) & 0xFF;
                    bb += c & 0xFF;
                    n++;
                }
                out[y * w + x] = ((a / n) << 24) | ((rr / n) << 16) | ((gg / n) << 8) | (bb / n);
            }
        }
    }

    /** 退出页面时断开监听，避免浮条被回收后还往回写图。*/
    public void detach() {
        handler.removeCallbacks(refreshTask);
        if (source.getViewTreeObserver().isAlive()) {
            source.getViewTreeObserver().removeOnScrollChangedListener(scrollListener);
        }
        source.removeOnLayoutChangeListener(layoutListener);
        backdrop.setImageDrawable(null);
        // 不 recycle：最后一张可能仍被 ImageView 的绘制指令引用，交给 GC
        last = null;
    }
}

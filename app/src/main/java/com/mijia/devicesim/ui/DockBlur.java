/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-22 20:40:00 +08:00
 */
package com.mijia.devicesim.ui;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Outline;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.LayerDrawable;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.ViewTreeObserver;

import com.mijia.devicesim.core.UiSettings;

/**
 * 底栏「表面模糊」（v686，v688 重做层级）：
 * <ol>
 *   <li>把页面根视图按浮条所在的窗口矩形，缩到 1/8 画进一张 Bitmap；</li>
 *   <li>在采样图上做三遍盒式模糊（半径按采样宽度换算）；</li>
 *   <li>把结果垫在浮条背景的<b>最下面一层</b>，上面的半透白玻璃皮压着它透上来。</li>
 * </ol>
 *
 * <p><b>v688 两个修正</b>：
 * <ul>
 *   <li>v686 把模糊图当子 View 插在 index 0，子 View 画在 background 之上，等于直接盖掉了
 *       玻璃皮 —— 看上去就是「白条上糊了一层灰」。现在改成 {@link LayerDrawable}
 *       [模糊图, 玻璃皮]，模糊永远在玻璃皮下面；</li>
 *   <li>采样时把浮条自己（连同它的 elevation 阴影、右侧米家圆钮）整棵子树跳掉，
 *       否则模糊图里会烙进浮条自己的影子，边框处多出一圈洗不掉的灰。</li>
 * </ul>
 *
 * <p>刷新时机：滚动停止 120ms 后、布局变化后、切页后。滚动过程中不刷 ——
 * 每次滚动都抓一帧会把列表的滑动帧率拖下来，而磨砂本身在滚动中也看不出细节。
 *
 * <p>顶栏没有做：本模块的内容区在 ActionBar 下方开始，没有内容从顶栏下面滚过，
 * 抓不出可模糊的东西；顶栏保持不透明底色（设置页里写明了这一点）。
 */
public final class DockBlur {

    private final View source;
    private final ViewGroup dockFrame;
    /** 浮条自己的外层容器（含米家圆钮），采样时要整块跳过。*/
    private final View dockHost;
    private final Drawable skin;
    private final BlurDrawable blurLayer;
    private final LayerDrawable background;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable refreshTask = this::refresh;
    private Bitmap last;

    private DockBlur(View source, ViewGroup dockFrame) {
        this.source = source;
        this.dockFrame = dockFrame;
        this.dockHost = hostOf(source, dockFrame);

        // 模糊图垫在玻璃皮下面：LayerDrawable 的两层顺序就是绘制顺序
        skin = dockFrame.getBackground();
        blurLayer = new BlurDrawable();
        // skin 是浮条自己那份实例，换下来后没有别人再用，直接当第二层
        background = skin == null
                ? new LayerDrawable(new Drawable[]{blurLayer})
                : new LayerDrawable(new Drawable[]{blurLayer, skin});
        dockFrame.setBackground(background);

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

    /** 找到浮条在 source 下的最外层祖先；找不到就退回浮条自己。*/
    private static View hostOf(View source, View dockFrame) {
        View host = dockFrame;
        View cur = dockFrame;
        while (cur != null) {
            if (cur.getParent() == source) {
                host = cur;
                break;
            }
            if (!(cur.getParent() instanceof View)) break;
            cur = (View) cur.getParent();
        }
        return host;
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
        drawWithout(canvas, source, dockHost);
        boxBlur(bmp, UiSettings.blurRadius(sw));

        blurLayer.set(bmp);
        // 旧图不主动 recycle：绘制指令可能还有一帧没画完，交给 GC 更省事
        last = bmp;
    }

    /**
     * 画 source，但跳过 skip 这棵子树（浮条自己 + 它的阴影）。
     * 走逐个子 View 的方式，父容器本身的 background 仍会由 source.draw 负责不了，
     * 所以额外单独补上 source 自己的背景。
     */
    private static void drawWithout(Canvas canvas, View source, View skip) {
        if (!(source instanceof ViewGroup) || skip == null || skip.getParent() != source) {
            source.draw(canvas);
            return;
        }
        Drawable bg = source.getBackground();
        if (bg != null) {
            canvas.save();
            canvas.translate(source.getScrollX(), source.getScrollY());
            bg.draw(canvas);
            canvas.restore();
        }
        ViewGroup group = (ViewGroup) source;
        for (int i = 0; i < group.getChildCount(); i++) {
            View child = group.getChildAt(i);
            if (child == skip || child.getVisibility() != View.VISIBLE) continue;
            canvas.save();
            canvas.translate(child.getX(), child.getY());
            child.draw(canvas);
            canvas.restore();
        }
    }

    /** 一层只负责把最新那张模糊图铺满底栏的 Drawable；换图不重新建对象。*/
    private static final class BlurDrawable extends Drawable {

        private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
        private Bitmap bitmap;

        void set(Bitmap bmp) {
            bitmap = bmp;
            invalidateSelf();
        }

        @Override
        public void draw(Canvas canvas) {
            Bitmap bmp = bitmap;
            if (bmp == null || bmp.isRecycled()) return;
            canvas.drawBitmap(bmp, null, getBounds(), paint);
        }

        @Override
        public void setAlpha(int alpha) {
            paint.setAlpha(alpha);
        }

        @Override
        public void setColorFilter(ColorFilter cf) {
            paint.setColorFilter(cf);
        }

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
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
                    int ca = (c >>> 24) & 0xFF;
                    // 按 alpha 加权：卡片缝隙是透明的，直接平均会把透明处的黑拖进来发灰
                    a += ca;
                    rr += ((c >> 16) & 0xFF) * ca;
                    gg += ((c >> 8) & 0xFF) * ca;
                    bb += (c & 0xFF) * ca;
                    n++;
                }
                out[row + x] = pack(a / n, rr, gg, bb, a);
            }
        }
    }

    private static int pack(int a, int aa, int gg, int bb, int weight) {
        if (weight <= 0 || a <= 0) return 0;
        int r = aa / weight;
        int g = gg / weight;
        int b = bb / weight;
        return (a << 24) | (r << 16) | (g << 8) | b;
    }

    private static void blurVertical(int[] in, int[] out, int w, int h, int r) {
        for (int x = 0; x < w; x++) {
            for (int y = 0; y < h; y++) {
                int a = 0, rr = 0, gg = 0, bb = 0, n = 0;
                int from = Math.max(0, y - r);
                int to = Math.min(h - 1, y + r);
                for (int i = from; i <= to; i++) {
                    int c = in[i * w + x];
                    int ca = (c >>> 24) & 0xFF;
                    a += ca;
                    rr += ((c >> 16) & 0xFF) * ca;
                    gg += ((c >> 8) & 0xFF) * ca;
                    bb += (c & 0xFF) * ca;
                    n++;
                }
                out[y * w + x] = pack(a / n, rr, gg, bb, a);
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
        blurLayer.set(null);
        // 背景换回纯玻璃皮，避免浮条带着空图层
        if (skin != null && dockFrame.getBackground() == background) {
            dockFrame.setBackground(skin);
        }
        // 不 recycle：最后一张可能仍被绘制指令引用，交给 GC
        last = null;
    }
}

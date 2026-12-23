/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-20 20:10:00 +08:00
 */
package com.mijia.devicesim.ui;

import android.content.Context;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.widget.FrameLayout;

import com.mijia.devicesim.core.UiSettings;

/**
 * 把整页内容包一层，在内容区左右滑就能切 tab。
 *
 * <p>只认「横向明显大于纵向」的滑动：起手先看 dx/dy，横向超过 touchSlop 且至少是纵向的 1.6 倍才接管，
 * 所以列表的上下滚动、长按拖拽排序都不受影响；接管后在手指跟手位移一小段（带阻尼），
 * 松手时超过 56dp 就回调 {@link Listener}，没过就弹回去。
 *
 * <p>不自己画多页：真正的切页交给 MainActivity 的四页容器（v482 起四页同窗，只切可见性），
 * 这样不用把四个页面硬塞进一个 Pager。
 */
public class TabSwipeLayout extends FrameLayout {

    /** 往左滑 = 看下一个 tab；往右滑 = 回上一个 tab。*/
    public interface Listener {
        void onSwipeLeft();

        void onSwipeRight();
    }

    private final int slop;
    private final float threshold;
    private final float maxFollow;

    private Listener listener;
    private View content;
    private float downX;
    private float downY;
    private boolean dragging;
    /** 本条手势起手压在能横滚的子树里（家庭 / 房间 chip 行等）：整段让给它，不接管切页。*/
    private boolean blocked;
    /** v686：页面切换手势模式（默认 / 跨轴拦截），由宿主按设置注入。*/
    private int mode = UiSettings.PAGER_NATIVE;
    /** v686：本条手势锁定的方向；跨轴模式下纵向一旦锁定，整段都不切页。*/
    private int axisLock = UiSettings.AXIS_NONE;

    public TabSwipeLayout(Context context) {
        super(context);
        float density = getResources().getDisplayMetrics().density;
        slop = ViewConfiguration.get(context).getScaledTouchSlop();
        threshold = 56f * density;
        maxFollow = 60f * density;
        setClipChildren(false);
    }

    public void setListener(Listener listener) {
        this.listener = listener;
    }

    /** v686：切换「默认 / 跨轴拦截」，切页时立即生效。*/
    public void setMode(int mode) {
        this.mode = mode;
    }

    @Override
    public void addView(View child, int index, ViewGroup.LayoutParams params) {
        super.addView(child, index, params);
        if (content == null) content = child;
    }

    @Override
    public boolean onInterceptTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = e.getX();
                downY = e.getY();
                dragging = false;
                axisLock = UiSettings.AXIS_NONE;
                blocked = hitsHorizontalScroller(this, e.getX(), e.getY());
                break;
            case MotionEvent.ACTION_MOVE:
                if (blocked) break;
                if (!dragging && e.getPointerCount() == 1) {
                    float dx = e.getX() - downX;
                    float dy = e.getY() - downY;
                    // v686：起手先判方向。跨轴拦截模式下纵向起手 = 整段不切页；
                    // 默认模式保持 v652 的老口径（横向超过 touchSlop 且是纵向 1.6 倍才接管）。
                    if (axisLock == UiSettings.AXIS_NONE) {
                        axisLock = UiSettings.lockAxis(mode, dx, dy, slop);
                        if (axisLock == UiSettings.AXIS_VERTICAL) blocked = true;
                    }
                    if (axisLock == UiSettings.AXIS_HORIZONTAL) {
                        dragging = true;
                        return true;
                    }
                }
                break;
            default:
                break;
        }
        return false;
    }

    /**
     * 起手点是否落在「能横滚」的子树里。
     *
     * <p>v652：v651 是在每个 HorizontalScrollView 上挂 OnTouchListener，靠
     * {@code requestDisallowInterceptTouchEvent(true)} 挡拦截。但 chip 行里每颗 chip 都是可点的 TextView，
     * DOWN 先被子 View 消费，HorizontalScrollView 自己的 onTouch 根本走不到，监听等于没挂 ——
     * 房间多到溢出时右滑仍然被这里接管去切 tab。改成在拦截层做命中判定：起手压在能横滚的子树里，
     * 整段手势一律不接管，由子 View 正常分发。
     */
    private boolean hitsHorizontalScroller(ViewGroup parent, float x, float y) {
        for (int i = parent.getChildCount() - 1; i >= 0; i--) {
            View child = parent.getChildAt(i);
            if (child.getVisibility() != View.VISIBLE) continue;
            float left = child.getX() - parent.getScrollX();
            float top = child.getY() - parent.getScrollY();
            if (x < left || x > left + child.getWidth()
                    || y < top || y > top + child.getHeight()) {
                continue;
            }
            if (child.canScrollHorizontally(1) || child.canScrollHorizontally(-1)) return true;
            if (child instanceof ViewGroup
                    && hitsHorizontalScroller((ViewGroup) child, x - left, y - top)) {
                return true;
            }
        }
        return false;
    }

    /** 无障碍：自定义手势容器要显式实现 performClick，读屏的双击才会落到它身上。*/
    @Override
    public boolean performClick() {
        super.performClick();
        return true;
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_MOVE:
                follow(e.getX() - downX);
                return true;
            case MotionEvent.ACTION_UP: {
                float dx = e.getX() - downX;
                boolean fire = dragging && Math.abs(dx) >= threshold;
                settle();
                dragging = false;
                // 无障碍：抬手算一次点击，读屏的双击才有个落点
                performClick();
                if (fire && listener != null) {
                    if (dx < 0) listener.onSwipeLeft();
                    else listener.onSwipeRight();
                }
                return true;
            }
            case MotionEvent.ACTION_CANCEL:
                settle();
                dragging = false;
                return true;
            default:
                return true;
        }
    }

    /** 跟手位移：阻尼 0.3，最多偏 60dp，避免整页飞出屏幕。*/
    private void follow(float dx) {
        if (content == null) return;
        float offset = Math.max(-maxFollow, Math.min(maxFollow, dx * 0.3f));
        content.setTranslationX(offset);
        content.setAlpha(1f - Math.abs(offset) / maxFollow * 0.06f);
    }

    private void settle() {
        if (content == null) return;
        content.animate()
                .translationX(0f)
                .alpha(1f)
                .setDuration(120L)
                .start();
    }
}

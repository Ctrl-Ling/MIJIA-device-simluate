/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-08 20:35:00 +08:00
 */
package com.mijia.devicesim.ui;

import android.content.Context;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.widget.FrameLayout;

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
                break;
            case MotionEvent.ACTION_MOVE:
                if (!dragging && e.getPointerCount() == 1) {
                    float dx = e.getX() - downX;
                    float dy = e.getY() - downY;
                    if (Math.abs(dx) > slop && Math.abs(dx) > Math.abs(dy) * 1.6f) {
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

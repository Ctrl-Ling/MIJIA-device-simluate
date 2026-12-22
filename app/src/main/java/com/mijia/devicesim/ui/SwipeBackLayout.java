/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-22 21:55:00 +08:00
 */
package com.mijia.devicesim.ui;

import android.content.Context;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.widget.FrameLayout;

import androidx.annotation.NonNull;

import com.mijia.devicesim.core.UiSettings;

/**
 * 「横移返回手势」（v686）：任意位置右滑返回上一页。
 *
 * <p>照 Mishka 设置页里那一项的行为重写（那边是 Compose 的 swipeDismiss，这里是 View 层）：
 * <ul>
 *   <li>起手就横向、且明显大于纵向才接管，纵向滚动照常；</li>
 *   <li>起手压在能横滚的子树（房间 chip 行等）里时整段让给子 View；</li>
 *   <li>跟手带阻尼（0.62），松手看「拖过 32% 屏宽」或「速度 ≥ 900dp/s」，任一达标就返回，否则弹回；</li>
 *   <li>返回时内容整页右移出场，配合 {@link PredictiveBack} 的手势观感。</li>
 * </ul>
 *
 * <p>只包在子页上：主界面右滑是「回上一个 tab」，两者不能抢同一个手势。
 */
public class SwipeBackLayout extends FrameLayout {

    private final int slop;
    private final float density;
    private Runnable onBack;
    private View content;
    private float downX;
    private float downY;
    private boolean dragging;
    private boolean blocked;
    private VelocityTracker tracker;

    public SwipeBackLayout(Context context) {
        super(context);
        density = getResources().getDisplayMetrics().density;
        slop = ViewConfiguration.get(context).getScaledTouchSlop();
        setClipChildren(false);
    }

    public void setOnBack(Runnable onBack) {
        this.onBack = onBack;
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
                blocked = hitsHorizontalScroller(this, e.getX(), e.getY());
                track(e);
                break;
            case MotionEvent.ACTION_MOVE:
                if (blocked) break;
                if (!dragging && e.getPointerCount() == 1) {
                    float dx = e.getX() - downX;
                    float dy = e.getY() - downY;
                    // 只认「往右」且横向明显大于纵向：往左滑留给子 View（比如切页）
                    if (dx > slop && dx > Math.abs(dy) * 1.8f) {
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

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        track(e);
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_MOVE: {
                float dx = e.getX() - downX;
                if (dx > 0) follow(dx);
                return true;
            }
            case MotionEvent.ACTION_UP: {
                float dx = e.getX() - downX;
                float velocity = 0f;
                if (tracker != null) {
                    tracker.computeCurrentVelocity(1000);
                    velocity = tracker.getXVelocity();
                }
                boolean fire = dragging && UiSettings.swipeBackRelease(dx, getWidth(), velocity, density);
                dragging = false;
                if (fire) {
                    flyOut();
                } else {
                    settle();
                }
                // 无障碍：抬手算一次点击，读屏双击才有个落点
                performClick();
                releaseTracker();
                return true;
            }
            case MotionEvent.ACTION_CANCEL:
                dragging = false;
                settle();
                releaseTracker();
                return true;
            default:
                return true;
        }
    }

    @Override
    public boolean performClick() {
        super.performClick();
        return true;
    }

    /** 跟手位移：带阻尼，最多挪到 60% 屏宽，手指再远也不整页飞走。*/
    private void follow(float dx) {
        if (content == null) return;
        float max = getWidth() * 0.6f;
        float offset = Math.min(max, UiSettings.swipeBackFollow(dx));
        content.setTranslationX(offset);
    }

    private void settle() {
        if (content == null) return;
        content.animate().translationX(0f).setDuration(140L).start();
    }

    /** 达标：整页右移出场，动画结束再真正返回，避免半路闪一下。*/
    private void flyOut() {
        if (content == null) {
            runBack();
            return;
        }
        final float target = getWidth() > 0 ? getWidth() : Ui.dp(getContext(), 360);
        content.animate()
                .translationX(target)
                .setDuration(180L)
                .withEndAction(() -> {
                    content.setTranslationX(0f);
                    runBack();
                })
                .start();
    }

    private void runBack() {
        if (onBack != null) onBack.run();
    }

    private void track(MotionEvent e) {
        if (tracker == null) tracker = VelocityTracker.obtain();
        tracker.addMovement(e);
    }

    private void releaseTracker() {
        if (tracker != null) {
            tracker.recycle();
            tracker = null;
        }
    }

    /** 起手点是否落在能横滚的子树里（判定口径与 TabSwipeLayout 一致）。*/
    private boolean hitsHorizontalScroller(ViewGroup parent, float x, float y) {
        for (int i = parent.getChildCount() - 1; i >= 0; i--) {
            View child = parent.getChildAt(i);
            if (child == null || child.getVisibility() != View.VISIBLE) continue;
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

    @NonNull
    @Override
    public String toString() {
        return "SwipeBackLayout";
    }
}

/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-22 22:05:00 +08:00
 */
package com.mijia.devicesim.ui;

import android.view.animation.Interpolator;

import com.mijia.devicesim.core.UiSettings;

/**
 * 弹簧收尾用的插值器（v690）：把 {@link UiSettings#springProgress(float)} 接到属性动画上。
 *
 * <p>曲线本身放在 UiSettings 里，JVM 单测能直接验，不用起 Android 运行时。
 */
public class SpringInterpolator implements Interpolator {

    @Override
    public float getInterpolation(float input) {
        return UiSettings.springProgress(input);
    }
}

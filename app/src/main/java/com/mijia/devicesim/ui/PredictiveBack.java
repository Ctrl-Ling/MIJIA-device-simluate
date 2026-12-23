/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-22 22:00:00 +08:00
 */
package com.mijia.devicesim.ui;

import android.app.Activity;
import android.os.Build;
import android.view.View;
import android.window.BackEvent;
import android.window.OnBackAnimationCallback;
import android.window.OnBackInvokedCallback;
import android.window.OnBackInvokedDispatcher;

import androidx.activity.ComponentActivity;
import androidx.annotation.RequiresApi;

import com.mijia.devicesim.core.UiSettings;

/**
 * 「预测性返回手势」的 View 层实现（v686）。
 *
 * <p>Android 13（API 33）起系统才有 {@link OnBackInvokedDispatcher} 的进度事件，
 * 14（API 34）起才给 {@link OnBackAnimationCallback#onBackProgressed}；所以：
 * <ul>
 *   <li>33：注册回调把返回交回 {@code OnBackPressedDispatcher}，行为与默认一致（开关可关）；</li>
 *   <li>34+：跟着手指进度把整页缩到 92%、右移 12% 屏宽，松手才真正返回；中途取消则弹回。</li>
 * </ul>
 *
 * <p>前提是清单里 {@code android:enableOnBackInvokedCallback="true"}：不开这个开关，
 * 系统根本不会把返回手势交给应用注册的回调。
 */
public final class PredictiveBack {

    private PredictiveBack() {
    }

    public static void install(Activity act, View content) {
        if (act == null || content == null) return;
        if (Build.VERSION.SDK_INT < 33) return;
        if (!UiPrefs.predictiveBack(act)) return;
        if (!(act instanceof ComponentActivity)) return;

        OnBackInvokedDispatcher dispatcher = act.getOnBackInvokedDispatcher();
        if (dispatcher == null) return;
        final ComponentActivity host = (ComponentActivity) act;

        if (Build.VERSION.SDK_INT >= 34) {
            installAnimated(dispatcher, content, host);
        } else {
            dispatcher.registerOnBackInvokedCallback(
                    OnBackInvokedDispatcher.PRIORITY_DEFAULT,
                    (OnBackInvokedCallback) () -> host.getOnBackPressedDispatcher().onBackPressed());
        }
    }

    /** API 34 才有进度回调；单独一层是为了让 lint 认得出「这段只在 34+ 跑」。*/
    @RequiresApi(34)
    private static void installAnimated(OnBackInvokedDispatcher dispatcher, View content,
                                        ComponentActivity host) {
        dispatcher.registerOnBackInvokedCallback(
                OnBackInvokedDispatcher.PRIORITY_DEFAULT,
                new Animated(content, host));
    }

    /** API 34+ 的跟手动画。 */
    @RequiresApi(34)
    private static final class Animated implements OnBackAnimationCallback {

        private final View content;
        private final ComponentActivity act;

        Animated(View content, ComponentActivity act) {
            this.content = content;
            this.act = act;
        }

        @Override
        public void onBackStarted(BackEvent event) {
            reset();
        }

        @Override
        public void onBackProgressed(BackEvent event) {
            float p = event == null ? 0f : event.getProgress();
            content.setScaleX(UiSettings.predictiveScale(p));
            content.setScaleY(UiSettings.predictiveScale(p));
            content.setTranslationX(UiSettings.predictiveTranslation(p, content.getWidth()));
        }

        @Override
        public void onBackInvoked() {
            reset();
            act.getOnBackPressedDispatcher().onBackPressed();
        }

        @Override
        public void onBackCancelled() {
            reset();
        }

        private void reset() {
            content.animate().cancel();
            content.setScaleX(1f);
            content.setScaleY(1f);
            content.setTranslationX(0f);
        }
    }
}

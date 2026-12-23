/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-22 22:40:00 +08:00
 */
package com.mijia.devicesim.ui;

import android.os.Build;
import android.os.Bundle;
import android.widget.SeekBar;
import android.widget.TextView;

import androidx.appcompat.widget.SwitchCompat;

import com.mijia.devicesim.R;
import com.mijia.devicesim.core.Toasts;
import com.mijia.devicesim.core.UiSettings;

/**
 * 「界面与手势」（v686）。
 *
 * <p>六项全部照「节点 / Mishka」的设置页对齐，开关改完立刻落盘：
 * <ul>
 *   <li>模糊 / 底栏样式 / 页面切换手势 / 横移返回 → 存起来，主界面 onResume 发现版本变了就重建；</li>
 *   <li>界面缩放 → 存起来后本页自己 recreate()，当场就能看到字和间距变大变小；</li>
 *   <li>预测性返回 → Android 13 以下置灰，写清「不支持」而不是装作有。</li>
 * </ul>
 */
public class AppearanceActivity extends SimActivity {

    private SwitchCompat switchBlur;
    private SwitchCompat switchPredictive;
    private SwitchCompat switchSwipeBack;
    private TextView textScale;
    private TextView textPager;
    private TextView textBarStyle;
    private SeekBar seekScale;

    private int pagerMode;
    private int barStyle;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_appearance);
        EdgeToEdge.apply(this);

        switchBlur = findViewById(R.id.switch_blur);
        switchPredictive = findViewById(R.id.switch_predictive);
        switchSwipeBack = findViewById(R.id.switch_swipe_back);
        textScale = findViewById(R.id.text_scale);
        textPager = findViewById(R.id.text_pager);
        textBarStyle = findViewById(R.id.text_bar_style);
        seekScale = findViewById(R.id.seek_scale);

        pagerMode = UiPrefs.pagerMode(this);
        barStyle = UiPrefs.barStyle(this);

        bindSwitches();
        bindScale();
        bindCycles();
        refreshLabels();
    }

    private void bindSwitches() {
        switchBlur.setChecked(UiPrefs.blur(this));
        switchBlur.setOnCheckedChangeListener((v, checked) -> {
            UiPrefs.setBlur(this, checked);
            Toasts.show(this, getString(R.string.appearance_saved));
        });
        findViewById(R.id.row_blur).setOnClickListener(v -> switchBlur.toggle());

        boolean apiOk = UiSettings.predictiveBackSupported(Build.VERSION.SDK_INT);
        switchPredictive.setEnabled(apiOk);
        switchPredictive.setChecked(apiOk && UiPrefs.predictiveBack(this));
        TextView predictiveSummary = findViewById(R.id.text_predictive_summary);
        if (!apiOk) {
            predictiveSummary.setText(getString(R.string.appearance_unsupported));
        }
        switchPredictive.setOnCheckedChangeListener((v, checked) -> {
            UiPrefs.setPredictiveBack(this, checked);
            Toasts.show(this, getString(R.string.appearance_saved));
        });
        findViewById(R.id.row_predictive).setOnClickListener(v -> {
            if (!switchPredictive.isEnabled()) {
                Toasts.show(this, getString(R.string.appearance_unsupported));
                return;
            }
            switchPredictive.toggle();
        });

        switchSwipeBack.setChecked(UiPrefs.swipeBack(this));
        switchSwipeBack.setOnCheckedChangeListener((v, checked) -> {
            UiPrefs.setSwipeBack(this, checked);
            Toasts.show(this, getString(R.string.appearance_saved));
        });
        findViewById(R.id.row_swipe_back).setOnClickListener(v -> switchSwipeBack.toggle());
    }

    private void bindScale() {
        seekScale.setProgress(UiSettings.clampScale(UiPrefs.scale(this)));
        seekScale.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                textScale.setText(UiSettings.scaleLabel(progress));
            }

            @Override
            public void onStartTrackingTouch(SeekBar bar) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar bar) {
                int percent = UiSettings.clampScale(bar.getProgress());
                if (percent == UiPrefs.scale(AppearanceActivity.this)) {
                    refreshLabels();
                    return;
                }
                UiPrefs.setScale(AppearanceActivity.this, percent);
                Toasts.show(AppearanceActivity.this,
                        getString(R.string.appearance_scale_applied, UiSettings.scaleLabel(percent)));
                // 缩放走 attachBaseContext，只有重建才能生效；本页当场重建给用户看效果
                recreate();
            }
        });
    }

    private void bindCycles() {
        findViewById(R.id.row_pager).setOnClickListener(v -> {
            pagerMode = UiSettings.nextPagerMode(pagerMode);
            UiPrefs.setPagerMode(this, pagerMode);
            refreshLabels();
            Toasts.show(this, getString(R.string.appearance_saved));
        });
        findViewById(R.id.row_bar_style).setOnClickListener(v -> {
            barStyle = barStyle == UiSettings.BAR_GLASS
                    ? UiSettings.BAR_IOS_LIQUID : UiSettings.BAR_GLASS;
            UiPrefs.setBarStyle(this, barStyle);
            refreshLabels();
            Toasts.show(this, getString(R.string.appearance_saved));
        });
    }

    private void refreshLabels() {
        textScale.setText(UiSettings.scaleLabel(UiPrefs.scale(this)));
        textPager.setText(UiSettings.pagerModeLabel(pagerMode));
        textBarStyle.setText(barStyle == UiSettings.BAR_GLASS
                ? "玻璃" : "iOS 风格（液态玻璃）");
    }
}

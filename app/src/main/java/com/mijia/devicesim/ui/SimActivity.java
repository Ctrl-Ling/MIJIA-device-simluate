/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-22 22:20:00 +08:00
 */
package com.mijia.devicesim.ui;

import android.content.Context;
import android.content.res.Configuration;
import android.os.Bundle;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.appcompat.app.ActionBar;
import androidx.appcompat.app.AppCompatActivity;

import com.mijia.devicesim.core.UiSettings;

/**
 * 所有子页的公共基类。
 *
 * <p>v555：统一顶栏返回箭头；v686 起再挂三件界面能力（只在「界面与手势」里开了才生效）：
 * <ul>
 *   <li><b>界面缩放</b>：在 {@link #attachBaseContext} 按 80–110% 重算 densityDpi，
 *       整页的 dp / sp 一起缩放，和 Mishka 的 {@code LocalDensity} 覆盖同一个效果；</li>
 *   <li><b>横移返回</b>：把内容包进 {@link SwipeBackLayout}，任意位置右滑返回；</li>
 *   <li><b>预测性返回</b>：{@link PredictiveBack} 在 API 33/34+ 接管返回手势。</li>
 * </ul>
 */
public class SimActivity extends AppCompatActivity {

    @Override
    protected void attachBaseContext(Context newBase) {
        super.attachBaseContext(scaledContext(newBase));
    }

    /**
     * 按「界面缩放」重算 density。
     *
     * <p>用 {@code createConfigurationContext} 而不是 {@code applyOverrideConfiguration}：
     * 后者在 {@code attachBaseContext} 里调会抛 IllegalStateException（base 资源已经解析过），
     * 前者拿到的是带新 density 的 Context，AppCompat 之后建视图全走它。
     */
    private static Context scaledContext(Context base) {
        if (base == null) return null;
        int percent = UiPrefs.scale(base);
        if (percent == UiSettings.SCALE_DEFAULT) return base;
        Configuration cfg = new Configuration(base.getResources().getConfiguration());
        int baseDpi = base.getResources().getDisplayMetrics().densityDpi;
        cfg.densityDpi = UiSettings.scaledDensityDpi(baseDpi, percent);
        return base.createConfigurationContext(cfg);
    }

    @Override
    public void onContentChanged() {
        super.onContentChanged();
        installSwipeBack();
    }

    @Override
    protected void onPostCreate(Bundle savedInstanceState) {
        super.onPostCreate(savedInstanceState);
        // 有些页面走 AppCompat 的 setContentView 分支不会再触发 onContentChanged，这里补一次（幂等）
        installSwipeBack();
        ActionBar bar = getSupportActionBar();
        if (bar != null) {
            bar.setDisplayHomeAsUpEnabled(true);
            bar.setDisplayShowHomeEnabled(true);
        }
        PredictiveBack.install(this, contentRoot());
    }

    @Override
    public boolean onOptionsItemSelected(@NonNull MenuItem item) {
        if (item.getItemId() == android.R.id.home) {
            getOnBackPressedDispatcher().onBackPressed();
            return true;
        }
        return super.onOptionsItemSelected(item);
    }

    /** 子类可以关掉横移返回（主界面右滑是「回上一个 tab」，不能抢）。*/
    protected boolean swipeBackEnabled() {
        return UiPrefs.swipeBack(this);
    }

    /** 把内容包一层横移返回容器。已经在里面、或本页不开，就直接返回。*/
    private void installSwipeBack() {
        if (!swipeBackEnabled()) return;
        ViewGroup content = findViewById(android.R.id.content);
        if (content == null || content.getChildCount() != 1) return;
        View child = content.getChildAt(0);
        if (child instanceof SwipeBackLayout) return;
        // 某些主题下 android.R.id.content 指向 ActionBar 外层布局，包了会把顶栏一起拖走
        if (child.getClass().getSimpleName().contains("ActionBar")) return;

        ViewGroup.LayoutParams lp = child.getLayoutParams();
        content.removeViewAt(0);
        SwipeBackLayout wrap = new SwipeBackLayout(this);
        wrap.addView(child, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        wrap.setOnBack(() -> getOnBackPressedDispatcher().onBackPressed());
        content.addView(wrap, lp);
    }

    /** 当前页的最外层视图（预测性返回动画作用在它身上）。*/
    private View contentRoot() {
        ViewGroup content = findViewById(android.R.id.content);
        if (content == null || content.getChildCount() == 0) return null;
        return content.getChildAt(0);
    }
}

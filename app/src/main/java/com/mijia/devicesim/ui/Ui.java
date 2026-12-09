package com.mijia.devicesim.ui;

import android.content.Context;
import android.util.TypedValue;

/**
 * 界面换算的唯一入口。
 *
 * <p>v507 收口：这个模块里 {@code dp()} 曾在 8 个类里各写一份，算法还有三种变体
 * （{@code density * v}、{@code TypedValue.applyDimension}、{@code v * density + 0.5f}）。
 * 物理结果一致，但以后要调整（比如接 densityDpi 或做平板适配）得改 8 处。
 * 现在统一走这里，各页面的 {@code dp()} 保留方法名只为不动几百个调用点。
 */
public final class Ui {

    /** 弹窗里的四种提示色。以前散成 0xFF2E7D32 / 0xFFC62828 / 0xFFB26A00 / 0xFF888888 字面量。*/
    public static final int OK_COLOR = 0xFF2E7D32;
    public static final int ERR_COLOR = 0xFFC62828;
    public static final int WARN_COLOR = 0xFFB26A00;
    public static final int DIM_COLOR = 0xFF888888;
    public static final int NOTE_COLOR = 0xFF666666;

    private Ui() {
    }

    public static int dp(Context ctx, int v) {
        if (ctx == null) return v;
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, v, ctx.getResources().getDisplayMetrics()));
    }
}

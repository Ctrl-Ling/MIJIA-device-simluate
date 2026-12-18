package com.mijia.devicesim.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.util.AttributeSet;
import android.view.View;

import java.util.List;

/**
 * v555：属性历史里的小折线。只画数值型属性，横轴按采样顺序等分（不按真实时间间隔，
 * 避免长时间没变化时把点全挤在右边），纵轴按最小/最大值留 8% 余量。
 *
 * <p>不引图表库：一张 110dp 高的折线，自己画比带进来一个几 MB 的依赖划算。
 */
public final class SparkView extends View {

    private final Paint line = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint dot = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint grid = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint label = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path path = new Path();
    private List<Double> values;

    public SparkView(Context ctx) {
        this(ctx, null);
    }

    public SparkView(Context ctx, AttributeSet attrs) {
        super(ctx, attrs);
        line.setStyle(Paint.Style.STROKE);
        line.setStrokeWidth(Ui.dp(ctx, Ui.SPACE_XS));
        line.setColor(Ui.accent(ctx));
        dot.setStyle(Paint.Style.FILL);
        dot.setColor(Ui.accentDeep(ctx));
        grid.setStyle(Paint.Style.STROKE);
        grid.setStrokeWidth(Ui.dp(ctx, 1));
        grid.setColor(Color.argb(28, 0, 0, 0));
        label.setColor(Ui.muted(ctx));
        label.setTextSize(10f * ctx.getResources().getDisplayMetrics().scaledDensity);
    }

    public void setSeries(List<Double> series) {
        values = series;
        invalidate();
    }

    @Override
    protected void onDraw(Canvas c) {
        super.onDraw(c);
        int w = getWidth();
        int h = getHeight();
        int left = Ui.dp(getContext(), Ui.SPACE_M);
        int right = w - Ui.dp(getContext(), Ui.SPACE_M);
        int top = Ui.dp(getContext(), Ui.SPACE_L);
        int bottom = h - Ui.dp(getContext(), 18);
        if (right <= left || bottom <= top) return;

        c.drawLine(left, top, right, top, grid);
        c.drawLine(left, (top + bottom) / 2f, right, (top + bottom) / 2f, grid);
        c.drawLine(left, bottom, right, bottom, grid);

        if (values == null || values.size() < 2) {
            c.drawText("数值点不足 2 个", left, (top + bottom) / 2f - Ui.dp(getContext(), Ui.SPACE_S), label);
            return;
        }
        double min = Double.MAX_VALUE, max = -Double.MAX_VALUE;
        for (double v : values) {
            if (Double.isNaN(v) || Double.isInfinite(v)) continue;
            min = Math.min(min, v);
            max = Math.max(max, v);
        }
        if (min == Double.MAX_VALUE) return;
        double span = max - min;
        if (span < 1e-9) span = Math.abs(max) < 1e-9 ? 1 : Math.abs(max) * 0.1;
        double pad = span * 0.08;
        double lo = min - pad, hi = max + pad;
        float step = (right - left) / (float) (values.size() - 1);
        path.reset();
        for (int i = 0; i < values.size(); i++) {
            double v = values.get(i);
            float x = left + step * i;
            float y = (float) (bottom - (v - lo) / (hi - lo) * (bottom - top));
            if (i == 0) path.moveTo(x, y);
            else path.lineTo(x, y);
        }
        c.drawPath(path, line);
        float lx = left + step * (values.size() - 1);
        double last = values.get(values.size() - 1);
        float ly = (float) (bottom - (last - lo) / (hi - lo) * (bottom - top));
        c.drawCircle(lx, ly, Ui.dp(getContext(), 3), dot);

        String hiText = trim(max);
        String loText = trim(min);
        c.drawText(hiText, left, top - Ui.dp(getContext(), Ui.SPACE_XS), label);
        c.drawText(loText, left, h - Ui.dp(getContext(), Ui.SPACE_S), label);
    }

    private static String trim(double v) {
        if (Math.abs(v - Math.round(v)) < 1e-6) return String.valueOf(Math.round(v));
        return String.format(java.util.Locale.US, "%.1f", v);
    }
}

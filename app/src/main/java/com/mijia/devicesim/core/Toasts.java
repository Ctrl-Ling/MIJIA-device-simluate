package com.mijia.devicesim.core;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

/**
 * v424 统一提示出口：一个提示位，只报结果。
 *
 * <p>规则：
 * <ul>
 *   <li>同一个提示位，新提示直接顶掉旧的，不再堆叠——一次操作最多留一条；</li>
 *   <li>1.5 秒内完全相同的文案只弹一次（多点触发 / 重载会重复调用）；</li>
 *   <li>过程态（「正在…」「请稍候」「加载中」）一律不弹，只留结果；</li>
 *   <li>文案压到 {@link #MAX_LEN} 字（约两行）以内，超长截断加省略号；上限从 22 提到 40，是因为「先去哪儿配」这类提示恰好被砍在关键半句。</li>
 * </ul>
 */
public final class Toasts {

    /** 单条提示的字数上限。 */
    private static final int MAX_LEN = 40;
    /** 同文去重窗口。 */
    private static final long DEDUPE_MS = 1500L;

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static Toast sLast;
    private static String sLastText;
    private static long sLastAt;

    private Toasts() {
    }

    public static void show(Context ctx, int resId) {
        if (ctx == null) return;
        String s;
        try {
            s = ctx.getString(resId);
        } catch (Throwable t) {
            return;
        }
        show(ctx, s);
    }

    public static void show(final Context ctx, final CharSequence text) {
        if (ctx == null || text == null) return;
        String s = text.toString().trim();
        if (s.isEmpty()) return;
        if (isProgress(s)) return;
        if (s.length() > MAX_LEN) {
            s = s.substring(0, MAX_LEN - 1) + "…";
        }
        final String msg = s;
        final Context app = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        Runnable task = () -> {
            long now = android.os.SystemClock.uptimeMillis();
            if (msg.equals(sLastText) && now - sLastAt < DEDUPE_MS) {
                return;
            }
            sLastText = msg;
            sLastAt = now;
            try {
                if (sLast != null) {
                    sLast.cancel();
                }
                sLast = Toast.makeText(app, msg, Toast.LENGTH_SHORT);
                sLast.show();
            } catch (Throwable ignored) {
                // 提示失败不影响主流程
            }
        };
        if (Looper.myLooper() == Looper.getMainLooper()) {
            task.run();
        } else {
            MAIN.post(task);
        }
    }

    /** 过程态不提示：用户要的是结果，不是「正在…」。 */
    private static boolean isProgress(String s) {
        return s.startsWith("正在") || s.startsWith("请稍候") || s.startsWith("加载中")
                || s.contains("请稍候") || s.contains("进行中");
    }
}

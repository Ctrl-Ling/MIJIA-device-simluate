package com.mijia.devicesim.ui;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.widget.ArrayAdapter;
import android.widget.TextView;

import com.mijia.devicesim.R;
import com.mijia.devicesim.core.Toasts;

import androidx.core.content.ContextCompat;
import androidx.core.graphics.drawable.DrawableCompat;
import android.graphics.drawable.Drawable;

/**
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-08 09:00:00 +08:00
 *
 * <p>与 {@link Ui} 的分工（v546）：Ui 负责造骨架（text / card / pillButton / confirm / info、
 * dp / 颜色 / 字号），这里只负责把已有控件调成统一皮肤，以及复制到剪贴板这类一次性交互。</p>
 *
 * <p>胶囊皮肤的唯一出口。v451 之前首页筛选、实体选择器的类型/分组胶囊各自写了一份
 * styleChip，同一个皮肤改一次要改两三个文件，v450 把选中态统一成绿色实心时就是改了两遍，
 * 下次再调又得同步。这里只留一处定义，调用方只负责传「未选中时应该长什么样」。
 */
public final class UiKit {

    private UiKit() {
    }

    /**
     * 给胶囊上色。
     *
     * @param on            选中态：主色实心 + 白字（与「新增设备」同一颗按钮的观感）
     * @param offBackground 未选中态的背景（首页用透明水波，实体选择器用半透白）
     * @param offTextColor  未选中态的文字色资源
     */
    public static void chip(TextView t, boolean on, int offBackground, int offTextColor) {
        if (t == null) return;
        t.setBackgroundResource(on ? R.drawable.bg_seg_action : offBackground);
        int color = on ? android.R.color.white : offTextColor;
        t.setTextColor(ContextCompat.getColor(t.getContext(), color));
    }

    /**
     * 图标按当前底色染色。排序箭头是墨色/深灰的，压在选中态的绿色实心底上只有 2.5:1 左右的
     * 对比，方向几乎看不出来；这里把它刷白，同时保留图标自带的 alpha（淡的那颗仍然淡），
     * 所以「哪一个是当前方向」还是分得清。
     */
    public static void tintIcon(TextView v, int resId, boolean white) {
        if (v == null) return;
        Drawable d = ContextCompat.getDrawable(v.getContext(), resId);
        if (d == null) {
            v.setCompoundDrawablesWithIntrinsicBounds(0, 0, 0, 0);
            return;
        }
        if (white) {
            d = DrawableCompat.wrap(d).mutate();
            DrawableCompat.setTint(d, android.graphics.Color.WHITE);
        }
        v.setCompoundDrawablesWithIntrinsicBounds(null, null, d, null);
    }

    /** Spinner 皮肤：收起玻璃胶囊 13sp 墨色，展开白底列表（设备编辑页与两个命令页共用）。*/
    public static ArrayAdapter<Object> spinnerAdapter(Context ctx, Object... items) {
        ArrayAdapter<Object> a = new ArrayAdapter<>(ctx, R.layout.item_spinner_glass, items);
        a.setDropDownViewResource(R.layout.item_spinner_dropdown_glass);
        return a;
    }

    /** v555：统一读剪贴板文本；没有内容或不可读时返回空串，不抛异常。*/
    public static String readClipboard(Activity act) {
        if (act == null) return "";
        try {
            ClipboardManager cm = (ClipboardManager) act.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm == null || !cm.hasPrimaryClip()) return "";
            ClipData clip = cm.getPrimaryClip();
            if (clip == null || clip.getItemCount() == 0) return "";
            CharSequence text = clip.getItemAt(0).coerceToText(act);
            return text == null ? "" : text.toString();
        } catch (Throwable t) {
            return "";
        }
    }

    /**
     * 复制到剪贴板。
     *
     * @param emptyMsg  内容为空时的提示
     * @param clipLabel 剪贴板条目标签
     * @param okMsg     复制成功后的提示
     * @return 是否真的写进了剪贴板
     */
    public static boolean copy(Activity act, String text, String emptyMsg,
                               String clipLabel, String okMsg) {
        if (text == null || text.trim().isEmpty()) {
            Toasts.show(act, emptyMsg);
            return false;
        }
        try {
            ClipboardManager cm = (ClipboardManager) act.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) cm.setPrimaryClip(ClipData.newPlainText(clipLabel, text));
            Toasts.show(act, okMsg);
            return true;
        } catch (Throwable t) {
            Toasts.show(act, "复制失败：" + t);
            return false;
        }
    }
}

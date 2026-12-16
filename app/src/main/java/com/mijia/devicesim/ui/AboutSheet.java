package com.mijia.devicesim.ui;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Typeface;
import android.net.Uri;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.text.style.StyleSpan;
import com.mijia.devicesim.core.Log;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.appcompat.app.AlertDialog;
import androidx.core.content.ContextCompat;
import androidx.core.widget.NestedScrollView;

import com.mijia.devicesim.BuildConfig;
import com.mijia.devicesim.R;
import com.mijia.devicesim.core.Consts;
import com.mijia.devicesim.core.Toasts;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;

/**
 * v560：「使用说明与关于」整页，从 {@code MainActivity} 抽出来。
 *
 * <p>这一块（弹窗构建 + 更新日志渲染 + 两个仓库入口 + 打开链接的兜底）原来压在主界面里
 * 占了一百多行，和首页的设备列表、批量操作混在一起；抽出来后主界面只管
 * 「更多 → 关于」这一下点击。</p>
 *
 * <p>顺手收了两个重载的 {@code openUrl}：原来主界面里有一个「只打开」的和一个
 * 「打不开就复制」的，同名不同参，改一处容易漏另一处。现在只有
 * {@link #openUrl(Activity, String, int)} 一份，{@code fallbackMsg} 为 0 时打不开就只提示。</p>
 */
public final class AboutSheet {

    /** 更新日志最多渲染多少条（更早的版本已合并成一条说明）。*/
    private static final int SHOWN = 20;

    private AboutSheet() {
    }

    public static void show(Activity act) {
        if (act == null) return;
        View view = LayoutInflater.from(act).inflate(R.layout.dialog_about, null, false);
        ((TextView) view.findViewById(R.id.about_title)).setText("使用说明与关于");
        TextView version = view.findViewById(R.id.about_version);
        version.setText(act.getString(R.string.about_version_short,
                BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE));
        fillChangelog(act, view.findViewById(R.id.about_log_title), view.findViewById(R.id.about_log_body));
        TextView url = view.findViewById(R.id.about_repo_url);
        url.setText(Consts.REPO_URL.replaceFirst("^https?://", ""));
        TextView upstreamUrl = view.findViewById(R.id.about_upstream_url);
        upstreamUrl.setText(Consts.UPSTREAM_REPO_URL.replaceFirst("^https?://", ""));

        LinearLayout card = (LinearLayout) ((ViewGroup) view).getChildAt(0);
        TextView usageTitle = new TextView(act);
        usageTitle.setText("使用说明");
        Ui.textSize(usageTitle, 15f);
        usageTitle.getPaint().setFakeBoldText(true);
        usageTitle.setTextColor(ContextCompat.getColor(act, R.color.ink));
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tp.topMargin = Ui.dp(act, 14);
        usageTitle.setLayoutParams(tp);
        TextView usageBody = new TextView(act);
        usageBody.setText(R.string.usage_text);
        Ui.textSize(usageBody, 13f);
        usageBody.setLineSpacing(Ui.dp(act, Ui.SPACE_S), 1.05f);
        usageBody.setTextColor(ContextCompat.getColor(act, R.color.ink));
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bp.topMargin = Ui.dp(act, Ui.SPACE_SM);
        usageBody.setLayoutParams(bp);
        int at = card.indexOfChild(version) + 1;
        card.addView(usageTitle, at);
        card.addView(usageBody, at + 1);

        NestedScrollView scroll = new NestedScrollView(act);
        scroll.addView(view, new NestedScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        AlertDialog dlg = new AlertDialog.Builder(act).setView(scroll).create();
        view.findViewById(R.id.about_repo_row).setOnClickListener(
                v -> openUrl(act, Consts.REPO_URL, R.string.msg_repo_copied));
        view.findViewById(R.id.about_upstream_row).setOnClickListener(
                v -> openUrl(act, Consts.UPSTREAM_REPO_URL, R.string.msg_upstream_copied));
        view.findViewById(R.id.about_close).setOnClickListener(v -> dlg.dismiss());
        Ui.glassWindow(dlg);
        dlg.show();
    }

    /**
     * 填「更新日志」独立滚动块：最多列最近 {@link #SHOWN} 条，
     * 每条先一行「版本号 + 日期」（加粗、主题绿），下面缩进列条目。
     * 读不到或为空时只在块内提示，不动标题，不抛给用户。
     */
    private static void fillChangelog(Activity act, TextView title, TextView body) {
        InputStream in = null;
        try {
            in = act.getAssets().open("changelog.json");
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            JSONArray list = new JSONArray(new String(out.toByteArray(), "UTF-8"));
            if (list.length() == 0) {
                title.setText(R.string.about_changelog_title);
                body.setText(R.string.about_changelog_missing);
                return;
            }
            int shown = Math.min(list.length(), SHOWN);
            SpannableStringBuilder sb = new SpannableStringBuilder();
            for (int i = 0; i < shown; i++) {
                JSONObject entry = list.getJSONObject(i);
                if (sb.length() > 0) sb.append("\n\n");
                int headFrom = sb.length();
                sb.append(entry.optString("label"));
                String date = entry.optString("date");
                if (!date.isEmpty()) sb.append("  ").append(date);
                int accent = ContextCompat.getColor(act, R.color.accent_deep);
                sb.setSpan(new StyleSpan(Typeface.BOLD), headFrom, sb.length(),
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                sb.setSpan(new ForegroundColorSpan(accent), headFrom, sb.length(),
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                JSONArray items = entry.optJSONArray("items");
                for (int j = 0; items != null && j < items.length(); j++) {
                    sb.append("\n• ").append(items.getString(j));
                }
            }
            title.setText(R.string.about_changelog_title);
            body.setText(sb);
        } catch (Exception ex) {
            Log.w("读取更新日志失败：" + ex);
            title.setText(R.string.about_changelog_title);
            body.setText(R.string.about_changelog_missing);
        } finally {
            try {
                if (in != null) in.close();
            } catch (Exception ignored) {
            }
        }
    }

    /**
     * 打开外链：打不开（没浏览器）时退回复制链接。
     *
     * @param fallbackMsg 复制成功后的提示文案资源；传 0 表示只提示「没有可打开链接的应用」
     */
    static void openUrl(Activity act, String target, int fallbackMsg) {
        if (act == null || target == null) return;
        try {
            act.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(target)));
        } catch (Exception ex) {
            Log.w("打不开链接，改为复制：" + ex);
            if (fallbackMsg == 0) {
                Toasts.show(act, R.string.msg_open_url_none);
                return;
            }
            UiKit.copy(act, target, "没有可复制的链接", "GitHub", act.getString(fallbackMsg));
        }
    }
}
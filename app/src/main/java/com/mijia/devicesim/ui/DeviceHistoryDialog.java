/*
 * Author: WorkBuddy
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-18 02:48:00 +08:00
 */
package com.mijia.devicesim.ui;

import android.app.Activity;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.AdapterView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;

import androidx.appcompat.app.AlertDialog;

import com.mijia.devicesim.R;
import com.mijia.devicesim.core.DeviceHistory;
import com.mijia.devicesim.core.TimeFmt;
import com.mijia.devicesim.core.Toasts;
import com.mijia.devicesim.logic.Values;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * v557：属性历史弹窗从 MainActivity 抽出来。
 *
 * <p>以前只有列表长按菜单能看历史，详情页明明是最适合看单台设备历史的地方却没有入口。
 * 抽成独立弹窗后，首页长按和详情页「更多」共用同一套筛选、折线和长按写回。</p>
 */
public final class DeviceHistoryDialog {

    private DeviceHistoryDialog() {
    }

    public static void show(final Activity act, final com.mijia.devicesim.core.SimDevice d) {
        if (act == null || d == null) return;
        List<DeviceHistory.Entry> all = DeviceHistory.load(act, d.did);
        if (all.isEmpty()) {
            Toasts.show(act, "这台设备还没有历史记录；在面板上改过属性后会按秒采样");
            return;
        }

        final List<String> keys = new ArrayList<String>();
        final Map<String, Integer> counts = new LinkedHashMap<String, Integer>();
        for (DeviceHistory.Entry e : all) {
            if (e.key == null || e.key.isEmpty()) continue;
            counts.put(e.key, counts.containsKey(e.key) ? counts.get(e.key) + 1 : 1);
        }
        keys.addAll(counts.keySet());
        Collections.sort(keys);
        String[] choices = new String[keys.size() + 1];
        choices[0] = "全部属性 · " + all.size() + " 条";
        for (int i = 0; i < keys.size(); i++) {
            choices[i + 1] = keys.get(i) + " · " + counts.get(keys.get(i)) + " 条";
        }

        View shell = LayoutInflater.from(act).inflate(R.layout.dialog_settings_shell, null, false);
        ((TextView) shell.findViewById(R.id.settings_title)).setText(act.getString(R.string.hist_title, d.name));
        TextView subtitle = shell.findViewById(R.id.settings_subtitle);
        subtitle.setText(R.string.hist_subtitle);
        subtitle.setVisibility(View.VISIBLE);
        LinearLayout box = shell.findViewById(R.id.settings_content);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(0, Ui.dp(act, Ui.SPACE_S), 0, 0);

        Spinner spinner = new Spinner(act);
        spinner.setAdapter(UiKit.spinnerAdapter(act, (Object[]) choices));
        box.addView(spinner, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Ui.dp(act, controlHeight())));

        TextView summary = Ui.text(act, "", 11, false, Ui.muted(act));
        summary.setPadding(Ui.dp(act, Ui.SPACE_S), Ui.dp(act, Ui.SPACE_M), Ui.dp(act, Ui.SPACE_S), 0);
        box.addView(summary);

        SparkView chart = new SparkView(act);
        chart.setVisibility(View.GONE);
        LinearLayout.LayoutParams chartLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Ui.dp(act, 110));
        chartLp.topMargin = Ui.dp(act, Ui.SPACE_SM);
        box.addView(chart, chartLp);
        TextView chartHint = Ui.text(act, "", 11, false, Ui.muted(act));
        chartHint.setVisibility(View.GONE);
        box.addView(chartHint);

        LinearLayout rows = new LinearLayout(act);
        rows.setOrientation(LinearLayout.VERTICAL);
        ScrollView listScroll = new ScrollView(act);
        listScroll.addView(rows);
        box.addView(listScroll, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Ui.dp(act, 300)));

        final int maxRows = 120;
        final Runnable[] rebuild = new Runnable[1];
        rebuild[0] = () -> {
            rows.removeAllViews();
            int which = spinner.getSelectedItemPosition();
            String only = which > 0 && which - 1 < keys.size() ? keys.get(which - 1) : null;
            int shown = 0;
            for (int i = all.size() - 1; i >= 0 && shown < maxRows; i--) {
                DeviceHistory.Entry e = all.get(i);
                if (only != null && !only.equals(e.key)) continue;
                shown++;
                final String key = e.key;
                final String value = e.valueText();
                TextView row = Ui.text(act,
                        TimeFmt.shortSec(e.time) + "   " + key + " = " + value,
                        12, false, Ui.ink(act));
                row.setPadding(Ui.dp(act, Ui.SPACE_SM), Ui.dp(act, 7), Ui.dp(act, Ui.SPACE_SM), Ui.dp(act, 7));
                row.setBackgroundResource(R.drawable.bg_pill_ripple);
                row.setOnClickListener(v -> UiKit.copy(act, key + "=" + value,
                        "这条没有值", "属性历史", "已复制 " + key));
                row.setOnLongClickListener(v -> {
                    Ui.confirm(act, "写回这台设备？", key + " = " + value,
                            "写回", () -> {
                                boolean ok = StateBridge.writeProp(act, d.did, key,
                                        Values.parseLoose(value));
                                Toasts.show(act, ok ? "已写回 " + key : "写回失败，检查米家进程是否在跑");
                            }, null);
                    return true;
                });
                rows.addView(row);
            }
            summary.setText(all.size() > maxRows
                    ? act.getString(R.string.hist_summary_more, shown)
                    : act.getString(R.string.hist_summary, shown));

            List<Double> series = new ArrayList<Double>();
            if (only != null) {
                int taken = 0;
                for (int i = all.size() - 1; i >= 0 && taken < maxRows; i--) {
                    DeviceHistory.Entry e = all.get(i);
                    if (!only.equals(e.key)) continue;
                    if (e.value == null || e.value == JSONObject.NULL) continue;
                    try {
                        series.add(Double.parseDouble(String.valueOf(e.value)));
                        taken++;
                    } catch (Throwable ignored) {
                    }
                }
            }
            if (series.size() >= 2) {
                Collections.reverse(series);
                chart.setSeries(series);
                chart.setVisibility(View.VISIBLE);
                chartHint.setVisibility(View.VISIBLE);
                chartHint.setText(act.getString(R.string.hist_chart_hint, series.size()));
            } else {
                chart.setVisibility(View.GONE);
                chartHint.setVisibility(View.GONE);
            }
        };
        spinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                rebuild[0].run();
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {
            }
        });
        rebuild[0].run();

        final AlertDialog dlg = new AlertDialog.Builder(act).setView(shell).create();
        View neutral = shell.findViewById(R.id.settings_neutral);
        neutral.setVisibility(View.GONE);
        View save = shell.findViewById(R.id.settings_save);
        save.setVisibility(View.GONE);
        TextView close = shell.findViewById(R.id.settings_cancel);
        close.setText("关闭");
        close.setOnClickListener(v -> dlg.dismiss());
        Ui.styleGlassDialog(act, dlg, shell);
        dlg.show();
    }

    /** 历史筛选下拉统一 44dp；这里放一个小工具，避免再散落 40/44 两套。 */
    private static int controlHeight() {
        return 44;
    }
}

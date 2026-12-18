/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-11-10 10:40:36 +08:00
 */
package com.mijia.devicesim.ui;

import com.mijia.devicesim.core.Toasts;
import com.mijia.devicesim.logic.Values;

import android.os.Bundle;
import android.text.InputType;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.appcompat.app.AlertDialog;
import androidx.core.content.ContextCompat;

import com.mijia.devicesim.R;
import com.mijia.devicesim.core.ConfigChannel;
import com.mijia.devicesim.core.HookReport;
import com.mijia.devicesim.core.MiotSpec;
import com.mijia.devicesim.core.SimConfig;
import com.mijia.devicesim.core.SimDevice;
import com.mijia.devicesim.core.SpecRepository;
import com.mijia.devicesim.core.TimeFmt;
import com.mijia.devicesim.databinding.ActivityDebugBinding;
import com.mijia.devicesim.databinding.RowPropBinding;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 实时调试面板：钩子命中报告 + 每台设备的属性状态 + 最近控制调用流水。
 *
 * <p>为什么值得单独一页：plan Phase 6 要求「失败时降级但不影响真实设备」，前提是失败看得见。
 * 米家一升级把类名换了，这一页会直接告诉我是哪一组钩子黄了、哪一组红了，
 * 而不是让我去猜为什么列表空了。
 *
 * <p>数据全部来自 Hook 侧写进 Provider 的 report.json / calllog.json，界面只做展示；
 * 这里的刷新全部由按钮驱动，不做定时轮询 —— 页面上留一份快照，比后台一直转圈更省电量也更可信。
 */
public class DebugActivity extends SimActivity {

    /** 一次最多画多少条：再多手机上滚动也不实用，靠过滤缩小范围。*/
    private static final int MAX_SHOWN = 60;

    private ActivityDebugBinding b;
    private SimConfig cfg;
    /** 最近一次读到的流水原文：过滤时直接在内存里重画，不再读 Provider（v572）。*/
    private String mCallsRaw;
    /** 过滤词（小写），空 = 不过滤。*/
    private String mCallFilter = "";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        b = ActivityDebugBinding.inflate(getLayoutInflater());
        setContentView(b.getRoot());
        EdgeToEdge.apply(this);

        b.btnRefresh.setOnClickListener(v -> refresh());
        b.btnClearLog.setOnClickListener(v -> clearCalls());
        b.reportList.setMovementMethod(new android.text.method.ScrollingMovementMethod());
        b.callLogList.setMovementMethod(new android.text.method.ScrollingMovementMethod());
        // v572：流水以前只画最近 60 条且不说「还有多少」，一下滚到底就没了；
        // 现在给一个过滤框 + 条数提示，找某台设备 / 某个属性不用再翻眼睛。
        b.callLogFilter.addTextChangedListener(new android.text.TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int st, int c, int a) {
            }

            @Override
            public void onTextChanged(CharSequence s, int st, int b2, int c) {
            }

            @Override
            public void afterTextChanged(android.text.Editable e) {
                mCallFilter = e == null ? "" : e.toString().trim().toLowerCase(Locale.ROOT);
                renderCallList();
            }
        });

        refresh();
    }

    private void refresh() {
        UiBackend.ensure(this);
        cfg = UiBackend.config();
        renderStatus();
        renderReport();
        renderState();
        renderCalls();
    }

    /* ---------- 状态 ---------- */

    private void renderStatus() {
        boolean self = UiBackend.moduleActive();
        boolean active = UiBackend.hostInjected(this) || self;
        boolean provider = UiBackend.providerAlive(this);
        StringBuilder sb = new StringBuilder();
        sb.append(getString(R.string.lbl_active)).append("：").append(Labels.yesNo(this, active))
                .append("　").append(getString(R.string.lbl_probe_self)).append("：").append(Labels.yesNo(this, self)).append("　")
                .append(getString(R.string.lbl_provider)).append("：").append(Labels.okFail(this, provider)).append('\n');
        sb.append("注入：").append(cfg.injectEnabled ? "开" : "关")
                .append("　云隔离：").append(cfg.cloudGuard ? "开" : "关")
                .append("　扫描注入：").append(cfg.scanInjection ? "开" : "关")
                .append("　详细日志：").append(cfg.verboseLog ? "开" : "关").append('\n');
        int valid = 0;
        for (com.mijia.devicesim.core.SimDevice d : cfg.devices) if (d.enabled && d.isValid()) valid++;
        sb.append("启用中的假设备：").append(cfg.enabledDevices().size()).append(" / ").append(cfg.size())
                .append(" 台　参与注入：").append(valid).append(" 台");
        if (!active) sb.append('\n').append(getString(R.string.msg_module_inactive));
        else if (!provider) sb.append('\n').append(getString(R.string.msg_provider_dead));
        // v413：state 已不走根兜底，只提示 config 的影子（config 根兜底仍是合法播种流程）
        if (StateBridge.rootConfigShadowed()) {
            sb.append('\n').append(getString(R.string.lbl_root_hint));
        }
        // 两侧各报一次：界面进程读到什么、米家进程读到什么，差在哪一眼就看出来
        sb.append('\n').append(UiBackend.localStatus(this));
        sb.append('\n').append(UiBackend.hostStatus(this));
        b.debugStatus.setText(sb.toString());
    }

    /* ---------- 钩子命中 ---------- */

    private void renderReport() {
        String raw = UiBackend.readReport(this);
        JSONObject o;
        try {
            o = new JSONObject(raw);
        } catch (Throwable t) {
            b.reportSummary.setText("还没有钩子报告：说明米家进程压根没载入模块（未生效 / 未重启作用域）");
            b.reportList.setText("");
            return;
        }
        JSONArray rows = o.optJSONArray("rows");
        int ok = 0, skip = 0, fail = 0;
        if (rows != null) {
            for (int i = 0; i < rows.length(); i++) {
                String s = rows.optJSONObject(i).optString("status");
                if (HookReport.OK.equals(s)) ok++;
                else if (HookReport.SKIP.equals(s)) skip++;
                else if (HookReport.FAIL.equals(s)) fail++;
            }
        }
        b.reportSummary.setText(getString(R.string.lbl_hit_ok) + " " + ok + "　"
                + getString(R.string.lbl_hit_skip) + " " + skip + "　"
                + getString(R.string.lbl_hit_fail) + " " + fail + "　"
                + getString(R.string.lbl_process) + "：" + o.optString("process") + "　"
                + getString(R.string.lbl_version) + "：" + o.optString("moduleVersion"));

        StringBuilder sb = new StringBuilder();
        if (rows != null) {
            // 失败和跳过先看，绿色的往后排
            appendRows(sb, rows, HookReport.FAIL);
            appendRows(sb, rows, HookReport.SKIP);
            appendRows(sb, rows, HookReport.OK);
        }
        b.reportList.setText(sb.length() == 0 ? "报告是空的" : sb.toString());
    }

    private void appendRows(StringBuilder sb, JSONArray rows, String status) {
        for (int i = 0; i < rows.length(); i++) {
            JSONObject r = rows.optJSONObject(i);
            if (!status.equals(r.optString("status"))) continue;
            sb.append(status.charAt(0)).append(' ')
                    .append(r.optString("group")).append(" :: ")
                    .append(r.optString("target"));
            String detail = r.optString("detail");
            if (!detail.isEmpty()) sb.append(" :: ").append(cut(detail, 120));
            sb.append('\n');
        }
    }

    /* ---------- 属性状态 ---------- */

    private void renderState() {
        b.stateContainer.removeAllViews();
        List<SimDevice> devices = cfg.enabledDevices();
        if (devices.isEmpty()) {
            b.stateContainer.addView(textRow("没有启用的模拟设备", null));
            return;
        }
        for (SimDevice d : devices) {
            MiotSpec spec = SpecRepository.forModel(this, d.model);
            b.stateContainer.addView(textRow(d.name + "  " + d.did + "  " + d.model,
                    ContextCompat.getColor(this, R.color.accent)));
            if (spec == null) {
                b.stateContainer.addView(textRow("    无 spec：面板读数只能用配置里的初值", null));
                // spec 缺失时至少把配置初值列出来，不然这页会一片空白
                for (Map.Entry<String, Object> e : d.initialProps.entrySet()) {
                    b.stateContainer.addView(stateRow(d, null, e.getKey(), e.getValue()));
                }
                continue;
            }
            Map<String, Object> live = StateBridge.readDevice(this, d.did);
            for (MiotSpec.Prop p : spec.allProps()) {
                if (!p.readable()) continue;
                Object v = live.get(p.key());
                if (v == null) v = d.initialProps.get(p.key());
                if (v == null) v = spec.defaultValue(p);
                b.stateContainer.addView(stateRow(d, p, p.key(), v));
            }
        }
    }

    /** 一行状态；点开后能直接改值，改完写 Provider，米家进程收到通知重载 → 面板立刻跟着变。*/
    private View stateRow(SimDevice d, MiotSpec.Prop p, String key, Object value) {
        TextView tv = new TextView(this);
        Ui.textSize(tv, 13f);
        tv.setPadding(Ui.dp(this, Ui.SPACE_XL), Ui.dp(this, Ui.SPACE_M), Ui.dp(this, Ui.SPACE_XL), Ui.dp(this, Ui.SPACE_M));
        String label = p == null ? key : (p.name() + "  " + key);
        tv.setText(label + "  =  " + PropRows.display(p, value));
        tv.setOnClickListener(v -> editValue(d, p, key, value));
        return tv;
    }

    private void editValue(SimDevice d, MiotSpec.Prop p, String key, Object current) {
        MiotSpec spec = p == null ? null : SpecRepository.forModel(this, d.model);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(Ui.dp(this, 20), Ui.dp(this, Ui.SPACE_L), Ui.dp(this, 20), 0);

        final Object[] picked = {current};
        final android.widget.EditText freeInput;
        if (p != null && spec != null) {
            // 有 spec：直接用列表页同一套控件，范围/枚举/步进都按 spec 走
            RowPropBinding row = RowPropBinding.inflate(LayoutInflater.from(this), box, true);
            PropRows.bind(row, spec, p, current, (prop, value) -> picked[0] = value);
            freeInput = null;
        } else {
            // 没 spec：只能原样收发，数字串认成数字，其余按字符串
            freeInput = new android.widget.EditText(this);
            freeInput.setInputType(InputType.TYPE_CLASS_TEXT);
            freeInput.setText(String.valueOf(current));
            box.addView(freeInput);
        }

        new AlertDialog.Builder(this)
                .setTitle(d.name + "\n" + key)
                .setView(box)
                .setPositiveButton(R.string.action_save, (dialog, w) -> {
                    Object value = picked[0];
                    if (freeInput != null) value = Values.parseLoose(freeInput.getText().toString().trim());
                    boolean ok = StateBridge.writeProp(this, d.did, key, value);
                    Toasts.show(this, ok ? "已写入：" + value : getString(R.string.msg_save_failed));
                    refresh();
                })
                .setNegativeButton(Ui.cancelText(this), null)
                .setNeutralButton(R.string.action_clear_override, (dialog, w) -> {
                    StateBridge.writeProp(this, d.did, key, null);
                    refresh();
                })
                .show();
    }

    /* ---------- 调用流水 ---------- */

    /** v570：流水在 Provider 里最多 200 条，原来在打开页面时同步读 + 解析，现在与其他两处共用短缓存和后台读。*/
    private void renderCalls() {
        b.callLogList.setText("正在读调用流水…");
        CallLogCache.load(this, this::renderCallsFrom);
    }

    private void renderCallsFrom(String raw) {
        if (isFinishing() || isDestroyed()) return;
        mCallsRaw = raw;
        renderCallList();
    }

    /** 按当前过滤词重画流水；纯内存操作，改一个字就重画不吃 IO（v572）。*/
    private void renderCallList() {
        if (isFinishing() || isDestroyed()) return;
        JSONArray a = null;
        try {
            a = new JSONArray(mCallsRaw == null ? "[]" : mCallsRaw);
        } catch (Throwable ignored) {
        }
        if (a == null || a.length() == 0) {
            b.callLogList.setText("还没有调用记录：先在米家里点开一台假设备的控制面板");
            b.callLogCount.setText("");
            return;
        }
        // 只画最近 MAX_SHOWN 条，但条数提示要说清「一共多少 / 有没有被截」
        int total = a.length();
        StringBuilder sb = new StringBuilder();
        int shown = 0;
        int scanned = 0;
        for (int i = 0; i < total && shown < MAX_SHOWN; i++) {
            JSONObject e = a.optJSONObject(i);
            if (e == null) continue;
            scanned++;
            if (!mCallFilter.isEmpty() && !matches(e, mCallFilter)) continue;
            shown++;
            sb.append(TimeFmt.clock(e.optLong("ts"))).append(' ')
                    .append(cut(e.optString("op"), 8)).append(' ')
                    .append(e.optString("did")).append(' ')
                    .append(e.optString("key"));
            String in = e.optString("in");
            String out = e.optString("out");
            if (!in.isEmpty()) sb.append("  ← ").append(cut(in, 40));
            if (!out.isEmpty()) sb.append("  → ").append(cut(out, 40));
            long ms = e.optLong("ms");
            if (ms >= 0) sb.append(String.format(Locale.ROOT, "  %dms", ms));
            sb.append('\n');
        }
        if (shown == 0) {
            b.callLogList.setText(getString(R.string.debug_calls_none));
        } else {
            b.callLogList.setText(sb.toString());
        }
        boolean truncated = total > MAX_SHOWN && shown >= MAX_SHOWN;
        b.callLogCount.setText(truncated
                ? getString(R.string.debug_calls_truncated, shown, total, MAX_SHOWN)
                : getString(R.string.debug_calls_shown, shown, total));
    }

    /** 过滤：设备 id、属性名、操作、收发值都参与，大小写不敏感。*/
    private static boolean matches(JSONObject e, String q) {
        String[] fields = {"did", "key", "op", "in", "out"};
        for (String f : fields) {
            String v = e.optString(f, "");
            if (!v.isEmpty() && v.toLowerCase(Locale.ROOT).contains(q)) return true;
        }
        return false;
    }

    private void clearCalls() {
        boolean ok = ConfigChannel.writeCallLog(this, "[]");
        CallLogCache.invalidate();
        Toasts.show(this, ok ? R.string.msg_calls_cleared : R.string.msg_save_failed);
        renderCalls();
    }

    /* ---------- 小工具 ---------- */

    private TextView textRow(String text, Integer color) {
        TextView tv = new TextView(this);
        Ui.textSize(tv, 14f);
        tv.setPadding(Ui.dp(this, Ui.SPACE_XL), Ui.dp(this, Ui.SPACE_XL), Ui.dp(this, Ui.SPACE_XL), Ui.dp(this, Ui.SPACE_XS));
        tv.setText(text);
        if (color != null) tv.setTextColor(color);
        return tv;
    }

    private static String cut(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(0, max - 1) + "…";
    }

}

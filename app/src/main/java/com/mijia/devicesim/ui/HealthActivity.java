/*
 * Author: WorkBuddy
 * Last Modified At: 2026-12-01 13:35:00 +08:00
 */
package com.mijia.devicesim.ui;

import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.text.style.StyleSpan;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;

import com.mijia.devicesim.R;
import com.mijia.devicesim.bridge.HaBridge;
import com.mijia.devicesim.core.ConfigRepository;
import com.mijia.devicesim.core.SimConfig;

import java.util.ArrayList;
import java.util.List;

/**
 * 一键体检页：把「配了但没生效」的所有常见原因做成一次自动检查。
 * 结果只呈现 + 给出修复入口，不自动改用户配置（did 迁移需要用户勾选后确认）。
 */
public class HealthActivity extends AppCompatActivity {

    private final Handler ui = new Handler(Looper.getMainLooper());
    private LinearLayout root;
    private LinearLayout checksBox;
    private LinearLayout driftBox;
    private TextView summary;
    private HealthCheck.Result result;
    private SimConfig cfg;
    private final List<CheckBox> driftChecks = new ArrayList<CheckBox>();

    private int C_TEXT, C_SUB, C_ACCENT, C_WARN, C_FAIL, C_OK;

    private final ActivityResultLauncher<String> dumpLauncher =
            registerForActivityResult(new ActivityResultContracts.CreateDocument("application/json"), this::doDump);

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        C_TEXT = ContextCompat.getColor(this, R.color.ink);
        C_SUB = ContextCompat.getColor(this, R.color.ink_muted);
        C_ACCENT = ContextCompat.getColor(this, R.color.accent_deep);
        C_WARN = ContextCompat.getColor(this, R.color.call_set);
        C_FAIL = ContextCompat.getColor(this, R.color.call_set);
        C_OK = ContextCompat.getColor(this, R.color.accent_deep);

        ScrollView scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setFillViewport(true);
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(16);
        root.setPadding(pad, pad, pad, pad);
        scroll.addView(root, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        setContentView(scroll);

        root.addView(text("体检与调试", 19, true, C_ACCENT));
        TextView intro = text("绿=正常，黄=留意，红=点一下直达修复。", 12, false, C_SUB);
        intro.setPadding(0, dp(4), 0, dp(12));
        root.addView(intro);

        // v334：体检与实时调试合并到同一页，排障时不用回菜单再找一次入口。
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        Button run = button("重新体检");
        run.setOnClickListener(v -> startCheck());
        Button debug = button("实时调试");
        debug.setOnClickListener(v -> startActivity(new Intent(this, DebugActivity.class)));
        // v364：原「实时调试包」已合并进来，按钮统一叫「导出诊断包」，一份文件带全部字段。
        Button dump = button("导出诊断包");
        dump.setOnClickListener(v -> dumpLauncher.launch("mijia-devicesim-diagnostic-" + UiBackend.stamp() + ".json"));
        LinearLayout.LayoutParams rp = weight(1f);
        rp.rightMargin = dp(4);
        bar.addView(run, rp);
        LinearLayout.LayoutParams dp2 = weight(1f);
        dp2.leftMargin = dp(4);
        dp2.rightMargin = dp(4);
        bar.addView(debug, dp2);
        LinearLayout.LayoutParams bp = weight(1f);
        bp.leftMargin = dp(4);
        bar.addView(dump, bp);
        root.addView(bar);

        summary = text("正在检查…", 13, true, C_TEXT);
        summary.setPadding(0, dp(12), 0, dp(6));
        root.addView(summary);

        checksBox = card();
        root.addView(checksBox);
        driftBox = card();
        root.addView(driftBox);

        startCheck();
    }

    /** 后台测 HA（唯一会阻塞的一步），测完回主线程渲染整页。*/
    private void startCheck() {
        summary.setText("正在检查…（HA 连接测试最多 4 秒）");
        checksBox.removeAllViews();
        driftBox.removeAllViews();
        UiBackend.ensure(this);
        cfg = UiBackend.config();
        final SimConfig snap = cfg;
        new Thread(() -> {
            HaBridge.TestResult ha = null;
            try {
                if (snap.haEnabled && !snap.haBaseUrl.trim().isEmpty() && !snap.haToken.trim().isEmpty()) {
                    ha = HaBridge.testConnection(snap.haBaseUrl, snap.haToken);
                }
            } catch (Throwable ignored) {
            }
            final HaBridge.TestResult hr = ha;
            ui.post(() -> {
                result = HealthCheck.run(HealthActivity.this, snap, hr);
                render();
            });
        }, "health-check").start();
    }

    private void render() {
        if (result == null) return;
        summary.setText("检查完成：" + result.okCount() + " 项正常 · "
                + result.warnCount() + " 项提醒 · " + result.failCount() + " 项要修");
        summary.setTextColor(result.failCount() > 0 ? C_FAIL : (result.warnCount() > 0 ? C_WARN : C_OK));

        checksBox.removeAllViews();
        for (HealthCheck.Check c : result.checks) {
            TextView row = checkRow(c);
            checksBox.addView(row);
        }

        driftBox.removeAllViews();
        driftChecks.clear();
        if (result.drifts.isEmpty()) {
            TextView none = text("没有疑似 did 漂移的设备。", 13, false, C_SUB);
            driftBox.addView(none);
        } else {
            driftBox.addView(text("疑似 did 漂移（重建真设备后旧 did 失效）", 14, true, C_SUB));
            TextView hint = text("勾选后把转发目标换成新 did；按型号+房间匹配，请确认。", 12, false, C_SUB);
            hint.setPadding(0, dp(3), 0, dp(6));
            driftBox.addView(hint);
            for (HealthCheck.Drift d : result.drifts) {
                CheckBox cb = new CheckBox(this);
                cb.setText(d.title() + "\n  " + d.sub());
                cb.setTextSize(12f);
                cb.setTextColor(C_TEXT);
                cb.setPadding(dp(2), dp(2), dp(2), dp(2));
                driftChecks.add(cb);
                driftBox.addView(cb);
            }
            Button apply = button("一键迁移选中的转发目标");
            apply.setOnClickListener(v -> applyDrifts());
            driftBox.addView(apply);
        }
    }

    private TextView checkRow(HealthCheck.Check c) {
        String mark = c.level == HealthCheck.OK ? "✓ " : (c.level == HealthCheck.WARN ? "! " : "× ");
        SpannableString s = new SpannableString(mark + c.title + "\n" + c.detail);
        int color = c.level == HealthCheck.OK ? C_OK : (c.level == HealthCheck.WARN ? C_WARN : C_FAIL);
        s.setSpan(new ForegroundColorSpan(color), 0, mark.length() + c.title.length(),
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        s.setSpan(new StyleSpan(android.graphics.Typeface.BOLD), 0, mark.length() + c.title.length(),
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        s.setSpan(new ForegroundColorSpan(C_SUB), mark.length() + c.title.length() + 1, s.length(),
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        TextView tv = new TextView(this);
        tv.setText(s);
        tv.setTextSize(13f);
        tv.setLineSpacing(dp(2), 1.2f);
        tv.setPadding(0, dp(8), 0, dp(8));
        if (c.action != null) {
            tv.setOnClickListener(v -> jump(c.action));
        }
        return tv;
    }

    private void jump(String action) {
        Intent intent = null;
        if ("ha".equals(action)) {
            AlertDialog.Builder d = new AlertDialog.Builder(this)
                    .setTitle("HA 连接设置")
                    .setMessage("回到主界面 → 右上角「⋯」→ HA 连接设置，可测试连接。")
                    .setPositiveButton("回主界面", (dd, w) -> finish())
                    .setNegativeButton(android.R.string.cancel, null);
            d.show();
            return;
        }
        if ("voice".equals(action)) intent = new Intent(this, VoiceRulesActivity.class);
        else if ("debug".equals(action)) intent = new Intent(this, DebugActivity.class);
        else if ("restart".equals(action) || action.startsWith("forward:")) intent = new Intent(this, MainActivity.class);
        if (intent != null) {
            intent.setFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP);
            startActivity(intent);
        }
    }

    private void applyDrifts() {
        List<HealthCheck.Drift> picked = new ArrayList<HealthCheck.Drift>();
        for (int i = 0; i < driftChecks.size() && i < result.drifts.size(); i++) {
            if (driftChecks.get(i).isChecked()) picked.add(result.drifts.get(i));
        }
        if (picked.isEmpty()) {
            toast("还没勾选设备");
            return;
        }
        StringBuilder sb = new StringBuilder();
        for (HealthCheck.Drift d : picked) sb.append("· ").append(d.title()).append('\n');
        new AlertDialog.Builder(this)
                .setTitle("确认迁移 " + picked.size() + " 台")
                .setMessage(sb + "\n迁移只改转发目标 did，不动设备名/别名/规则。")
                .setPositiveButton("确认迁移", (d, w) -> {
                    int n = HealthCheck.applyDrifts(this, cfg, picked);
                    toast("已迁移 " + n + " 台，重新体检中");
                    startCheck();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    /** 诊断包：默认脱敏，导出前弹窗让用户选。*/
    private void doDump(Uri uri) {
        if (uri == null) return;
        new AlertDialog.Builder(this)
                .setTitle("诊断包要脱敏吗？")
                .setMessage("脱敏（推荐分享给别人）：令牌打码，方便发群里求助。\n"
                        + "完整（自己备份）：保留令牌，恢复时不需重新填。")
                .setPositiveButton("脱敏", (d, w) -> writeDump(uri, true))
                .setNegativeButton("完整", (d, w) -> writeDump(uri, false))
                .setNeutralButton(android.R.string.cancel, null)
                .show();
    }

    private void writeDump(Uri uri, boolean redact) {
        String json = ConfigRepository.current().toJsonString();
        if (redact) json = HealthCheck.redactConfig(json);
        String bundle = HealthCheck.diagnosticBundle(this, json, redact);
        boolean ok = UiBackend.writeText(this, uri, bundle);
        toast(ok ? "诊断包已导出（含实时调试数据）" : "导出失败");
    }

    // ---------- UI 辅助 ----------

    private LinearLayout card() {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setBackgroundResource(R.drawable.bg_glass_card_faint);
        int p = dp(14);
        c.setPadding(p, p, p, p);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(10);
        c.setLayoutParams(lp);
        return c;
    }

    private TextView text(String s, int sp, boolean bold, int color) {
        TextView tv = new TextView(this);
        tv.setText(s);
        tv.setTextSize(sp);
        tv.setTextColor(color);
        tv.getPaint().setFakeBoldText(bold);
        tv.setGravity(Gravity.START);
        return tv;
    }

    private Button button(String s) {
        Button b = new Button(this);
        b.setText(s);
        b.setTextSize(13);
        b.setBackgroundResource(R.drawable.bg_glass_pill);
        b.setTextColor(ContextCompat.getColorStateList(this, R.color.button_text));
        b.setAllCaps(false);
        b.setMinHeight(dp(40));
        b.setPadding(dp(12), dp(6), dp(12), dp(6));
        b.setStateListAnimator(null);
        return b;
    }

    private LinearLayout.LayoutParams weight(float w) {
        return new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, w);
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }
}

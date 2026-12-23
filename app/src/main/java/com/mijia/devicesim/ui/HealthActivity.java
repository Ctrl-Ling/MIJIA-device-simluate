/*
 * Author: WorkBuddy
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-08 21:10:00 +08:00
 */
package com.mijia.devicesim.ui;

import com.mijia.devicesim.core.Toasts;

import android.annotation.SuppressLint;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.DocumentsContract;
import android.provider.MediaStore;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.text.style.StyleSpan;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.appcompat.app.AlertDialog;

import com.mijia.devicesim.R;
import com.mijia.devicesim.bridge.HaBridge;
import com.mijia.devicesim.core.CallLog;
import com.mijia.devicesim.core.HaMapCleanup;
import com.mijia.devicesim.core.Bg;
import com.mijia.devicesim.core.ConfigChannel;
import com.mijia.devicesim.core.ConfigRepository;
import com.mijia.devicesim.core.Log;
import com.mijia.devicesim.core.ProcessRestarter;
import com.mijia.devicesim.core.SimConfig;
import com.mijia.devicesim.voice.VoiceRuleStore;

import java.io.File;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 一键体检页：把「配了但没生效」的所有常见原因做成一次自动检查。
 * 结果只呈现 + 给出修复入口，不自动改用户配置（did 迁移需要用户勾选后确认）。
 */
public class HealthActivity extends SimActivity {

    private final Handler ui = new Handler(Looper.getMainLooper());
    private LinearLayout root;
    private LinearLayout checksBox;
    private LinearLayout fixBox;
    private LinearLayout driftBox;
    private TextView summary;
    private HealthCheck.Result result;
    private SimConfig cfg;
    private final List<CheckBox> driftChecks = new ArrayList<CheckBox>();

    private int C_TEXT, C_SUB, C_WARN, C_FAIL, C_OK;
    /** v555：体检顺手算出的可修复项；HA 实体清单为 null 表示这次没连上 HA。*/
    private int fixVoice, fixHa;
    private java.util.Set<String> haIds;

    /** v422：体检 / 导出各用一条单线程执行器，串行避免重入，daemon 不拖进程退出。*/
    private static final ExecutorService CHECK_EXEC = namedSingle("health-check");
    private static final ExecutorService EXPORT_EXEC = namedSingle("diag-export");

    private static ExecutorService namedSingle(final String name) {
        return Executors.newSingleThreadExecutor(new ThreadFactory() {
            private final AtomicInteger seq = new AtomicInteger();
            @Override public Thread newThread(Runnable r) {
                Thread t = new Thread(r, name + "-" + seq.incrementAndGet());
                t.setDaemon(true);
                return t;
            }
        });
    }

    /** v422：自检代次，切走页面/重复体检时让旧的后台结果作废，不覆盖新渲染。*/
    private final AtomicInteger checkSeq = new AtomicInteger();
    /** v422：导出防重入，生成期间按钮置灰。*/
    private final AtomicBoolean exporting = new AtomicBoolean(false);
    private Button dumpBtn;
    private TextView dirLabel;

    /** v422：导出打点时间戳（主线程点击 → launch → 用户选定 → 写完）。*/
    private long tClick, tLaunch;

    /** v422：自定义导出目录（OpenDocumentTree 授权后持久化）。*/
    private static final String PREFS = "mijia_export";
    private static final String KEY_DIR_URI = "dir_uri";
    private static final String KEY_DIR_NAME = "dir_name";

    private final ActivityResultLauncher<String> dumpLauncher =
            registerForActivityResult(new ActivityResultContracts.CreateDocument("application/json"), this::doDump);

    /** v422：自定义目录选择（API 28+ 通用的 SAF 目录授权）。*/
    private final ActivityResultLauncher<Uri> dirLauncher =
            registerForActivityResult(new ActivityResultContracts.OpenDocumentTree(), this::onDirPicked);

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        C_TEXT = Ui.ink(this);
        C_SUB = Ui.muted(this);
        C_WARN = Ui.warn(this);   // v537：琥珀警告色，不再和失败红撞色
        C_FAIL = Ui.ERR_COLOR;
        C_OK = Ui.ok(this);

        ScrollView scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setFillViewport(true);
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = Ui.dp(this, 16);
        root.setPadding(pad, pad, pad, pad);
        scroll.addView(root, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        setContentView(scroll);
        EdgeToEdge.apply(this);

        // v549：页面标题交给 ActionBar（带返回箭头），页内不再重复一遍同名大标题
        TextView intro = text("绿=正常，黄=留意，红=点一下直达修复。", 12, false, C_SUB);
        intro.setPadding(0, Ui.dp(this, Ui.SPACE_S), 0, Ui.dp(this, Ui.SPACE_XL));
        root.addView(intro);

        // v334：体检与实时调试合并到同一页，排障时不用回菜单再找一次入口。
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        Button run = button("重新体检");
        run.setOnClickListener(v -> startCheck());
        Button debug = button("实时调试");
        debug.setOnClickListener(v -> startActivity(new Intent(this, DebugActivity.class)));
        // v364：原「实时调试包」已合并进来，按钮统一叫「导出诊断包」，一份文件带全部字段。
        // v422：API 29+ 或已设自定义目录时点一下直存，不再弹系统文件管理；其余仍走 SAF。
        dumpBtn = button("导出诊断包");
        dumpBtn.setOnClickListener(v -> onExportClick());
        LinearLayout.LayoutParams rp = weight(1f);
        rp.rightMargin = Ui.dp(this, Ui.SPACE_S);
        bar.addView(run, rp);
        LinearLayout.LayoutParams dp2 = weight(1f);
        dp2.leftMargin = Ui.dp(this, Ui.SPACE_S);
        dp2.rightMargin = Ui.dp(this, Ui.SPACE_S);
        bar.addView(debug, dp2);
        LinearLayout.LayoutParams bp = weight(1f);
        bp.leftMargin = Ui.dp(this, Ui.SPACE_S);
        bar.addView(dumpBtn, bp);
        root.addView(bar);

        // v422：导出位置一行 —— 显示当前目标 + 自定义目录 + 另存为二级入口。
        LinearLayout dirRow = new LinearLayout(this);
        dirRow.setOrientation(LinearLayout.HORIZONTAL);
        dirRow.setPadding(0, Ui.dp(this, Ui.SPACE_SM), 0, Ui.dp(this, Ui.SPACE_XS));
        dirLabel = text("导出位置：下载/米家设备模拟", 12, false, C_SUB);
        // v641：标签自己吃剩余宽度，不跟药丸共用 weight()，免得被一起钉成 40dp 高。
        dirLabel.setLayoutParams(new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        dirRow.addView(dirLabel);
        Button pickDir = button("指定目录");
        pickDir.setOnClickListener(v -> dirLauncher.launch(null));
        LinearLayout.LayoutParams plp = pillLp(ViewGroup.LayoutParams.WRAP_CONTENT);
        dirRow.addView(pickDir, plp);
        Button resetDir = button("默认");
        resetDir.setOnClickListener(v -> resetDir());
        LinearLayout.LayoutParams rlp = pillLp(ViewGroup.LayoutParams.WRAP_CONTENT);
        rlp.leftMargin = Ui.dp(this, Ui.SPACE_M);
        dirRow.addView(resetDir, rlp);
        root.addView(dirRow);

        updateDirLabel();

        summary = text("正在检查…", 13, true, C_TEXT);
        summary.setPadding(0, Ui.dp(this, Ui.SPACE_XL), 0, Ui.dp(this, Ui.SPACE_SM));
        root.addView(summary);

        checksBox = card();
        root.addView(checksBox);
        fixBox = card();
        root.addView(fixBox);
        driftBox = card();
        root.addView(driftBox);

        // v561：四套诊断入口（本页 / HA 映射总览 / 实时调试 / HA 连接设置里的健康行）以前互不相认，
        // 排障时只能靠记菜单顺序找。这里一句话说清分工，再给一条直达总览的入口。
        LinearLayout footer = card();
        // v583：说明卡以前整块 setPadding(0, 6dp, 0, 0)，把卡片自带的 14dp 横向内边距一起清成 0，
        // 文字和按钮直接贴着卡片左右边线、右侧顶到圆角，与上面几张卡的内缩对不齐。
        // 这里只收紧上下，横向沿用 card() 的 14dp，保证所有卡内容边界一致。
        footer.setPadding(footer.getPaddingLeft(), Ui.dp(this, Ui.SPACE_SM),
                footer.getPaddingRight(), 0);
        // v583：card() 给每张卡 10dp bottomMargin 用来分隔相邻卡；最后一张卡下面没有卡，
        // 再留这 10dp 会让底部空白（26dp）明显大于左右（16dp），底部观感不对称，这里归零。
        ViewGroup.LayoutParams flp = footer.getLayoutParams();
        if (flp instanceof LinearLayout.LayoutParams) {
            ((LinearLayout.LayoutParams) flp).bottomMargin = 0;
        }
        TextView role = text("这一页查的是「模块整体还健康吗」：Hook 是否命中、HA 连得上吗、"
                + "root 可用吗、实时状态跟配置有没有漂移。想看哪台设备漏绑 HA 实体，去「HA 映射总览」；"
                + "想看每条控制调用的流水，去「实时调试」；诊断包在本页导出。", 12, false, C_SUB);
        role.setLineSpacing(0, 1.15f);
        footer.addView(role);
        Button toOverview = button("打开 HA 映射总览");
        toOverview.setOnClickListener(v -> startActivity(new Intent(this, HaOverviewActivity.class)));
        // v584：这颗入口原来是 wrap_content 的小药丸，缩在说明卡左下角，点击热区只有标签那么宽，
        // 和页面上其他整行宽的按钮也不一致。改成整行宽的药丸：左右靠卡片内边距（14dp）内缩，
        // 上留 8dp、下留与左右同宽的 14dp。
        // v641：高度由 pillButton 的 44dp 最小高改成固定 40dp，与本页其他药丸 / 语音页 / 型号库一致。
        LinearLayout.LayoutParams lp = pillLp(ViewGroup.LayoutParams.MATCH_PARENT);
        lp.topMargin = Ui.dp(this, Ui.SPACE_M);
        lp.bottomMargin = footer.getPaddingLeft();   // = 卡片横向内边距 14dp，四边留白成比例
        footer.addView(toOverview, lp);
        root.addView(footer);

        startCheck();
    }

    /**
     * v422 / 6.1 体检整体后台化：主线程只渲染占位和最终结果，所有跨进程读取
     * （ensure/reload、HealthCheck.run 里的 hostInjected/providerAlive/realDevices/findDrifts）
     * 都搬到后台线程，避免体检页打开时主线程被 ContentResolver.call 占住、连带把
     * 「导出诊断包」选择器的启动请求压在队列里。
     */
    private void startCheck() {
        final int seq = checkSeq.incrementAndGet();
        summary.setText(R.string.health_checking);
        checksBox.removeAllViews();
        driftBox.removeAllViews();
        CHECK_EXEC.execute(() -> {
            try {
                // ① 配置重载（跨进程）在后台做
                UiBackend.ensure(HealthActivity.this);
                final SimConfig snap = UiBackend.config();

                // ② HA 连接测试（最多 4 秒）同在后台
                HaBridge.TestResult ha = null;
                // ② HA 连通后顺手拿一份实体 ID 清单，供 ④.5 核对 haMap 指向的实体是否还在
                java.util.Set<String> haIds = null;
                try {
                    if (snap != null && snap.haEnabled && !snap.haBaseUrl.trim().isEmpty()
                            && !snap.haToken.trim().isEmpty()) {
                        ha = HaBridge.testConnection(snap.haBaseUrl, snap.haToken);
                        if (ha != null && ha.ok) {
                            haIds = HaBridge.entityIdsNow(snap.haBaseUrl, snap.haToken);
                            if (haIds.isEmpty()) haIds = null;
                        }
                    }
                } catch (Throwable ignored) {
                }

                // ②.5 root 授权（v478）：su 探测最多 6 秒；本机没有 su 时立刻返回，不弹授权框
                ProcessRestarter.Result root = null;
                try {
                    root = ProcessRestarter.hasRoot();
                } catch (Throwable ignored) {
                }

                // ③ 全量检查（多次跨进程读取）仍在后台
                final HealthCheck.Result hr = HealthCheck.run(HealthActivity.this, snap, ha, root, haIds);
                final java.util.Set<String> ids = haIds;
                int vDead = 0;
                int hDead = 0;
                try {
                    java.util.Set<String> dids = new java.util.HashSet<String>();
                    if (snap != null) for (com.mijia.devicesim.core.SimDevice d : snap.devices) {
                        if (d.did != null) dids.add(d.did);
                    }
                    vDead = VoiceRuleStore.cleanDead(HealthActivity.this, dids, true);
                    hDead = snap == null ? 0 : HaMapCleanup.cleanDead(snap.devices, ids, true);
                } catch (Throwable ignored) {
                }
                final int fv = vDead;
                final int fh = hDead;
                ui.post(() -> {
                    if (seq != checkSeq.get() || isFinishing() || isDestroyed()) return;
                    cfg = snap;
                    result = hr;
                    this.haIds = ids;
                    fixVoice = fv;
                    fixHa = fh;
                    render();
                });
            } catch (Throwable t) {
                Log.w("体检后台执行失败: " + t);
                ui.post(() -> {
                    if (seq != checkSeq.get() || isFinishing() || isDestroyed()) return;
                    summary.setText(Ui.fail(this, R.string.what_health, String.valueOf(t)));
                });
            }
        });
    }

    private void render() {
        if (result == null) return;
        summary.setText(getString(R.string.health_summary,
                result.okCount(), result.warnCount(), result.failCount()));
        summary.setTextColor(result.failCount() > 0 ? C_FAIL : (result.warnCount() > 0 ? C_WARN : C_OK));

        checksBox.removeAllViews();
        for (HealthCheck.Check c : result.checks) {
            TextView row = checkRow(c);
            checksBox.addView(row);
        }

        renderFixCard();

        driftBox.removeAllViews();
        driftChecks.clear();
        if (result.drifts.isEmpty()) {
            // v583：空状态以前单独占一张卡（整张卡只装一行字），夹在检查卡和说明卡之间像一颗孤立气泡，
            // 也破坏了「检查结果都在同一张卡里」的边界。没有漂移时收进检查卡末尾当一条正常结果；
            // 真检出漂移时仍用独立卡承载勾选列表，避免只读结果和可勾选行混在一起。
            driftBox.setVisibility(View.GONE);
            checksBox.addView(checkRow(new HealthCheck.Check(HealthCheck.OK, "did 漂移",
                    "没有疑似 did 漂移的设备。", null)));
        } else {
            driftBox.setVisibility(View.VISIBLE);
            driftBox.addView(text("疑似 did 漂移（重建真设备后旧 did 失效）", 14, true, C_SUB));
            TextView hint = text("勾选后把转发目标换成新 did；按型号+房间匹配，请确认。", 12, false, C_SUB);
            hint.setPadding(0, Ui.dp(this, 3), 0, Ui.dp(this, Ui.SPACE_SM));
            driftBox.addView(hint);
            for (HealthCheck.Drift d : result.drifts) {
                CheckBox cb = new CheckBox(this);
                cb.setText(d.title() + "\n  " + d.sub());
                Ui.textSize(cb, 12f);
                cb.setTextColor(C_TEXT);
                cb.setPadding(Ui.dp(this, Ui.SPACE_XS), Ui.dp(this, Ui.SPACE_XS), Ui.dp(this, Ui.SPACE_XS), Ui.dp(this, Ui.SPACE_XS));
                driftChecks.add(cb);
                driftBox.addView(cb);
            }
            Button apply = button("一键迁移选中的转发目标");
            apply.setOnClickListener(v -> applyDrifts());
            driftBox.addView(apply);
        }
    }

    /** v555：把「查出来」变成「能修」——只放当前确实有东西可修的入口。*/
    private void renderFixCard() {
        if (fixBox == null) return;
        fixBox.removeAllViews();
        if (fixVoice <= 0 && fixHa <= 0) {
            fixBox.setVisibility(View.GONE);
            return;
        }
        fixBox.setVisibility(View.VISIBLE);
        fixBox.addView(text("可一键修复", 15, true, C_TEXT));
        TextView hint = text("删除前会保留上一版；语音口令可在语音页撤销，HA 映射可在配置备份里回滚。",
                12, false, C_SUB);
        hint.setPadding(0, Ui.dp(this, 3), 0, Ui.dp(this, Ui.SPACE_M));
        fixBox.addView(hint);
        if (fixVoice > 0) {
            Button b = button("清理 " + fixVoice + " 条失效语音口令");
            b.setOnClickListener(v -> cleanVoice());
            fixBox.addView(b);
        }
        if (fixHa > 0) {
            Button b = button("清理 " + fixHa + " 条失效 HA 映射");
            b.setOnClickListener(v -> cleanHa());
            fixBox.addView(b);
        }
    }

    private void cleanVoice() {
        Ui.confirm(this, "清理失效语音口令",
                "将摘掉指向已删除设备的本地转发；既没有 HA 目标、又没有本地转发的整条口令会删掉。\n"
                        + "删除前会保留上一版，语音页「撤销上一次改动」可退回。",
                "清理", null, () -> {
                    // v574：清理 = 跨进程读 + 跨进程写，原来直接跑在 UI 线程上（点一下卡几十毫秒）。
                    // 语音页那边早就是后台了，这里对齐。
                    final com.mijia.devicesim.core.SimConfig snapCfg = cfg;
                    Bg.io("health-clean-voice", () -> {
                        java.util.Set<String> dids = new java.util.HashSet<String>();
                        if (snapCfg != null) for (com.mijia.devicesim.core.SimDevice d : snapCfg.devices) {
                            if (d.did != null) dids.add(d.did);
                        }
                        final int n = VoiceRuleStore.cleanDead(this, dids, false);
                        runOnUiThread(() -> {
                            if (isFinishing() || isDestroyed()) return;
                            Toasts.show(this, n > 0
                                    ? "已清理 " + n + " 处失效引用，重新体检中"
                                    : "没有可清理的口令");
                            if (n > 0) startCheck();
                        });
                    });
                }, null);
    }

    private void cleanHa() {
        if (cfg == null || haIds == null) return;
        Ui.confirm(this, "清理失效 HA 映射",
                "只删结构坏了、或 HA 里已经找不到实体的条目；同一条设备上的其它映射不动。\n"
                        + "保存前会自动留一份上一版配置。",
                "清理", null, () -> {
                    // v574：同上一处——结构清理本身很轻，但 save 是一次跨进程整份写配置，
                    // 放 UI 线程等于点一下卡一帧以上。改完再回主线程提示。
                    final com.mijia.devicesim.core.SimConfig snapCfg = cfg;
                    final java.util.Set<String> ids = haIds;
                    Bg.io("health-clean-ha", () -> {
                        final int n = HaMapCleanup.cleanDead(snapCfg.devices, ids, false);
                        boolean ok = false;
                        if (n > 0) {
                            ok = ConfigRepository.save(this, snapCfg);
                            if (ok) ConfigChannel.notifyConfigChanged(this);
                        }
                        final boolean saved = ok;
                        runOnUiThread(() -> {
                            if (isFinishing() || isDestroyed()) return;
                            if (n > 0) {
                                Toasts.show(this, saved
                                        ? "已清理 " + n + " 处失效映射，重新体检中"
                                        : "已清理 " + n + " 处，但保存失败（Provider 不可达）");
                                startCheck();
                            } else {
                                Toasts.show(this, "没有可清理的映射");
                            }
                        });
                    });
                }, null);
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
        Ui.textSize(tv, 13f);
        tv.setLineSpacing(Ui.dp(this, Ui.SPACE_XS), 1.2f);
        tv.setPadding(0, Ui.dp(this, Ui.SPACE_M), 0, Ui.dp(this, Ui.SPACE_M));
        if (c.action != null) {
            tv.setOnClickListener(v -> jump(c.action));
        }
        return tv;
    }

    private void jump(String action) {
        Intent intent = null;
        if ("ha".equals(action)) {
            Ui.confirm(this, "HA 连接设置",
                    "回到主界面 → 底部「更多」→ HA 连接设置，可测试连接。",
                    "回主界面", this::finish);
            return;
        }
        if ("voice".equals(action)) intent = new Intent(this, MainActivity.class)
                .putExtra(BottomTabs.EXTRA_TAB, BottomTabs.TAB_VOICE);
        else if ("debug".equals(action)) intent = new Intent(this, DebugActivity.class);
        else if ("restart".equals(action)) intent = new Intent(this, MainActivity.class)
                .putExtra(BottomTabs.EXTRA_TAB, BottomTabs.TAB_MORE);
        else if (action.startsWith("forward:")) intent = new Intent(this, MainActivity.class);
        else if ("library".equals(action)) intent = new Intent(this, MainActivity.class)
                .putExtra(BottomTabs.EXTRA_TAB, BottomTabs.TAB_LIBRARY);
        else if (action.startsWith("device:")) intent = new Intent(this, DeviceEditActivity.class)
                .putExtra(DeviceEditActivity.EXTRA_DID, action.substring("device:".length()));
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
            Toasts.show(this, "还没勾选设备");
            return;
        }
        StringBuilder sb = new StringBuilder();
        for (HealthCheck.Drift d : picked) sb.append("· ").append(d.title()).append('\n');
        Ui.confirm(this, "确认迁移 " + picked.size() + " 台",
                sb + "\n迁移只改转发目标 did，不动设备名/别名/规则。",
                "确认迁移", null, () -> applyDriftsConfirmed(picked), null);
    }

    /** v545：确认后执行 did 迁移并重体检（从对话框回调里搬出来）。*/
    private void applyDriftsConfirmed(List<HealthCheck.Drift> picked) {
        int n = HealthCheck.applyDrifts(this, cfg, picked);
        Toasts.show(this, "已迁移 " + n + " 台，重新体检中");
        startCheck();
    }

    /* ---------- v422：导出链路（打点 + 后台化 + 直存/自定义目录） ---------- */

    /** 点击「导出诊断包」：记录 t0 / t1，能直存就直存，否则走 SAF 选择器。*/
    private void onExportClick() {
        if (exporting.get()) {
            Toasts.show(this, "正在生成诊断包，请稍候…");
            return;
        }
        tClick = System.currentTimeMillis();
        CallLog.record(this, CallLog.OP_EVENT, "", "", "PERF_EXPORT_CLICK",
                "t0=" + tClick, "", 0, "export-click");

        String custom = customDirUri();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q || custom != null) {
            // 直存路径：不需要系统文件管理，直接问脱敏方式后后台写。
            tLaunch = tClick;
            CallLog.record(this, CallLog.OP_EVENT, "", "", "PERF_EXPORT_LAUNCH",
                    "t1=" + tLaunch, "direct", 0, "export-launch");
            askRedactAndSave(custom);
        } else {
            // API 28 且没设自定义目录：保留原 SAF 流程。
            tLaunch = System.currentTimeMillis();
            CallLog.record(this, CallLog.OP_EVENT, "", "", "PERF_EXPORT_LAUNCH",
                    "t1=" + tLaunch, "saf", 0, "export-launch");
            dumpLauncher.launch(dumpFileName());
        }
    }

    private String dumpFileName() {
        return "mijia-devicesim-diagnostic-" + UiBackend.stamp() + ".json";
    }

    /** SAF 选完位置回调：t2 = 用户选定点。*/
    private void doDump(Uri uri) {
        if (uri == null) return;
        long t2 = System.currentTimeMillis();
        CallLog.record(this, CallLog.OP_EVENT, "", "", "PERF_EXPORT_PICK",
                "t2=" + t2, "saf=" + uri, t2 - tLaunch, "export-pick");
        // v567：与导出配置共用 Ui.redactChoice（按钮顺序、措辞、取消键都一样）
        Ui.redactChoice(this, "诊断包要脱敏吗？", null,
                redact -> writeDump(uri, redact, t2, false));
    }

    /** 直存路径：t2 = 点击后立即进入生成（无选择器等待）。*/
    private void askRedactAndSave(final String customDir) {
        // v567：同上，只多一句「导出后可直接打开或分享」
        Ui.redactChoice(this, "诊断包要脱敏吗？", "导出后可直接打开或分享。",
                redact -> directSave(customDir, redact));
    }

    private void directSave(final String customDir, final boolean redact) {
        long t2 = System.currentTimeMillis();
        CallLog.record(this, CallLog.OP_EVENT, "", "", "PERF_EXPORT_PICK",
                "t2=" + t2, "direct", t2 - tLaunch, "export-pick");
        // 先拿到目标 Uri（这一步在 UI 线程做 MediaStore.insert / DocumentsContract.createDocument，
        // 只是一次轻量 content provider 调用；真正的序列化+写流在后台线程）。
        Uri target = null;
        boolean viaSaf = false;
        try {
            if (customDir != null && !customDir.trim().isEmpty()) {
                target = createInCustomDir(Uri.parse(customDir));
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                target = createInDownloads();
            }
        } catch (Throwable t) {
            Log.w("直存目标创建失败，回退 SAF: " + t);
            target = null;
        }
        if (target == null) {
            // 创建失败（目录权限被撤销等）→ 回退到让用户自己选位置
            viaSaf = true;
            tLaunch = System.currentTimeMillis();
            dumpLauncher.launch(dumpFileName());
            return;
        }
        writeDump(target, redact, t2, viaSaf);
    }

    /**
     * API 29+：写进 Download/米家设备模拟/，不需要任何权限弹窗。
     * 调用方（{@code :352} / {@code :411}）已有 {@code SDK_INT >= Q} 守卫，lint 只在方法内看不出来，
     * 所以这里显式声明，避免每次构建都报一条误报。
     */
    @SuppressLint("NewApi")
    private Uri createInDownloads() {
        ContentValues v = new ContentValues();
        String name = dumpFileName();
        v.put(MediaStore.Downloads.DISPLAY_NAME, name);
        v.put(MediaStore.Downloads.MIME_TYPE, "application/json");
        v.put(MediaStore.Downloads.RELATIVE_PATH,
                Environment.DIRECTORY_DOWNLOADS + "/米家设备模拟");
        return getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v);
    }

    /** 自定义目录：在用户授权的 tree 下新建文档。*/
    private Uri createInCustomDir(Uri treeUri) {
        try {
            String docId = DocumentsContract.getTreeDocumentId(treeUri);
            Uri parent = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId);
            return DocumentsContract.createDocument(getContentResolver(), parent,
                    "application/json", dumpFileName());
        } catch (Throwable t) {
            Log.w("自定义目录建文件失败: " + t);
            return null;
        }
    }

    /** 6.2 导出全链路后台化：拼装 + 双写（临时文件 → 目标 Uri）都在后台线程。*/
    private void writeDump(final Uri uri, final boolean redact, final long t2, final boolean viaSaf) {
        if (!exporting.compareAndSet(false, true)) {
            Toasts.show(this, "正在生成诊断包，请稍候…");
            return;
        }
        setExportUi(true);
        EXPORT_EXEC.execute(() -> {
            boolean ok = false;
            long bytes = 0;
            try {
                String json = ConfigRepository.current().toJsonString();
                if (redact) json = HealthCheck.redactConfig(json);
                String bundle = HealthCheck.diagnosticBundle(HealthActivity.this, json, redact);

                // 先落应用私有临时文件：拼装失败不会在目标位置留下半截文件。
                File tmp = new File(getCacheDir(), "diag-" + System.currentTimeMillis() + ".json");
                if (!writeFile(tmp, bundle)) throw new IllegalStateException("临时文件写入失败");
                bytes = tmp.length();

                // 再复制到用户选定的 Uri（SAF / MediaStore / 自定义目录）。
                ok = copyToUri(uri, tmp);
                if (!tmp.delete()) tmp.deleteOnExit();
            } catch (Throwable t) {
                Log.w("诊断包生成失败: " + t);
            } finally {
                final boolean done = ok;
                final long size = bytes;
                final long t3 = System.currentTimeMillis();
                CallLog.record(this, CallLog.OP_EVENT, "", "", "PERF_EXPORT_WRITE",
                        "t3=" + t3, "bytes=" + size + " ok=" + done, t3 - t2, "export-write");
                ui.post(() -> {
                    setExportUi(false);
                    exporting.set(false);
                    if (done) {
                        offerOpenOrShare(uri);
                    } else {
                        Toasts.show(this, "导出失败");
                    }
                });
            }
        });
    }

    /** 按钮置灰 + 文案，避免重复点击攒下多个导出任务。*/
    private void setExportUi(boolean busy) {
        if (dumpBtn == null) return;
        dumpBtn.setEnabled(!busy);
        dumpBtn.setText(busy ? "正在生成…" : "导出诊断包");
    }

    /** 写临时文件（应用私有目录，一定可写）。*/
    private boolean writeFile(File f, String text) {
        try (OutputStream out = new FileOutputStream(f)) {
            out.write(text.getBytes("UTF-8"));
            out.flush();
            return true;
        } catch (Throwable t) {
            Log.w("写诊断包临时文件失败: " + t);
            return false;
        }
    }

    /** 从临时文件复制到目标 Uri。*/
    private boolean copyToUri(Uri uri, File src) {
        try (InputStream in = new java.io.FileInputStream(src);
             OutputStream out = getContentResolver().openOutputStream(uri, "wt")) {
            if (out == null) return false;
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            out.flush();
            return true;
        } catch (Throwable t) {
            Log.w("诊断包写入目标失败: " + t);
            return false;
        }
    }

    /** 导出成功：给「打开 / 分享」两个入口，不必再翻文件管理。*/
    private void offerOpenOrShare(final Uri uri) {
        new AlertDialog.Builder(this)
                .setTitle("诊断包已导出")
                .setMessage("文件已保存，可直接打开查看或分享出去。")
                .setPositiveButton("打开", (d, w) -> {
                    try {
                        Intent it = new Intent(Intent.ACTION_VIEW);
                        it.setDataAndType(uri, "application/json");
                        it.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                        startActivity(it);
                    } catch (Throwable t) {
                        Toasts.show(this, "没有可用的查看器");
                    }
                })
                .setNegativeButton("分享", (d, w) -> {
                    try {
                        Intent it = new Intent(Intent.ACTION_SEND);
                        it.setType("application/json");
                        it.putExtra(Intent.EXTRA_STREAM, uri);
                        it.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                        startActivity(Intent.createChooser(it, "分享诊断包"));
                    } catch (Throwable t) {
                        Toasts.show(this, "分享失败");
                    }
                })
                .setNeutralButton("完成", null)
                .show();
    }

    /* ---------- v422：自定义导出目录 ---------- */

    private String customDirUri() {
        SharedPreferences p = getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        return p.getString(KEY_DIR_URI, null);
    }

    private void onDirPicked(Uri treeUri) {
        if (treeUri == null) return;
        try {
            // 持久化目录访问权限，下次冷启动仍可直存。
            getContentResolver().takePersistableUriPermission(treeUri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
            String name = displayNameOf(treeUri);
            getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                    .putString(KEY_DIR_URI, treeUri.toString())
                    .putString(KEY_DIR_NAME, name)
                    .apply();
            updateDirLabel();
            Toasts.show(this, "导出目录已设为：" + name);
        } catch (Throwable t) {
            Toasts.show(this, "目录授权失败：" + t);
        }
    }

    private void resetDir() {
        getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .remove(KEY_DIR_URI).remove(KEY_DIR_NAME).apply();
        updateDirLabel();
        Toasts.show(this, "已恢复默认下载目录");
    }

    private void updateDirLabel() {
        if (dirLabel == null) return;
        SharedPreferences p = getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String name = p.getString(KEY_DIR_NAME, null);
        dirLabel.setText(getString(R.string.health_export_dir,
                name == null ? getString(R.string.health_export_dir_default) : name));
    }

    private String displayNameOf(Uri treeUri) {
        try {
            String id = DocumentsContract.getTreeDocumentId(treeUri);
            if (id != null) {
                int colon = id.indexOf(':');
                String leaf = colon >= 0 ? id.substring(colon + 1) : id;
                if (!leaf.isEmpty()) return leaf;
            }
        } catch (Throwable ignored) {
        }
        return "自定义目录";
    }

    // ---------- UI 辅助 ----------

    private LinearLayout card() {
        return Ui.card(this);
    }

    private TextView text(String s, int sp, boolean bold, int color) {
        return Ui.text(this, s, sp, bold, color);
    }

    /** 药丸按钮：统一由 {@link Ui#pillButton} 构建（v532）。*/
    private Button button(String s) {
        Button b = Ui.pillButton(this, s);
        // v641：本页药丸高度统一压到 40dp（与语音页 / 型号库的「一键补齐缺失口令」同高）。
        // pillButton 给的是 44dp 最小高；这里连最小高一起改，动态生成的「清理 N 条…」「一键迁移…」
        // 这些只挂 addView(b)、没有自己 LayoutParams 的按钮也就跟着变成 40dp，不会一页两种高度。
        b.setMinimumHeight(Ui.dp(this, 40));
        return b;
    }

    /** v641：固定 40dp 高的药丸 LayoutParams；宽度按调用点给（通栏 / wrap_content）。*/
    private LinearLayout.LayoutParams pillLp(int width) {
        return new LinearLayout.LayoutParams(width, Ui.dp(this, 40));
    }

    /** 等分一行的药丸（0dp + weight），高度同样 40dp。*/
    private LinearLayout.LayoutParams weight(float w) {
        return new LinearLayout.LayoutParams(0, Ui.dp(this, 40), w);
    }


}

/*
 * Author: WorkBuddy
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-09 11:03:16 +08:00
 */
package com.mijia.devicesim.ui;

import com.mijia.devicesim.core.TimeFmt;
import com.mijia.devicesim.core.Toasts;
import com.mijia.devicesim.logic.ImportKind;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.ForegroundColorSpan;
import android.text.style.StyleSpan;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import com.mijia.devicesim.R;
import com.mijia.devicesim.core.Bg;
import com.mijia.devicesim.core.ConfigChannel;
import com.mijia.devicesim.core.ConfigRepository;
import com.mijia.devicesim.core.Consts;
import com.mijia.devicesim.core.HaHealth;
import com.mijia.devicesim.core.SimConfig;
import com.mijia.devicesim.core.SimDevice;
import com.mijia.devicesim.voice.AliasUtil;
import com.mijia.devicesim.voice.DeviceOrder;
import com.mijia.devicesim.voice.VoiceAutoGen;
import com.mijia.devicesim.voice.VoiceCsv;
import com.mijia.devicesim.voice.VoiceHealth;
import com.mijia.devicesim.voice.VoiceMatcher;
import com.mijia.devicesim.voice.VoiceRuleEdit;
import com.mijia.devicesim.voice.VoiceRuleGrouping;
import com.mijia.devicesim.voice.VoiceRuleStore;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 语音指令表可视化：把 voice.json 里每条口令翻译成「喊什么 → 做什么」的人话对照，
 * 并显示 Hook 实测记录（ASR 抓到文本 / VOICE 命中下发），让使用者一眼看出
 * 哪些口令能用、以及为什么某条口令没生效。
 *
 * <p>v199：按「设备族 + 操作类型」合并同类规则。
 * 空调按房间区分的温度/模式/开关收敛成一张卡；
 * 油烟机/扫地机/除醛仪/风扇等档位类设备的各档选项也收敛成一张卡，
 * 不再一条口令一张卡刷屏。</p>
 *
 * <p>纯代码构建 UI，不额外加 layout 资源，减少改动面。</p>
 *
 * <p>v482：从独立 Activity 改成主界面内的一页（{@link MainActivity} 持有实例）。
 * 继承 {@link android.content.ContextWrapper} 是为了让原代码里的 {@code this}
 * （弹窗、Toast、dp、读配置）继续当 Context 用，生命周期与结果回调由宿主转发。
 */
public class VoiceRulesPage extends android.content.ContextWrapper {

    /** 宿主：主界面；页面不再自己开窗口，所有跳转/结果都经它转发。*/
    private final Activity host;

    VoiceRulesPage(Activity host) {
        super(host);
        this.host = host;
    }

    /**
     * 页面不是 Activity，结果回调只能挂在宿主窗口上；请求码原样传，宿主把结果转发回
     * {@link #handleActivityResult}。这些码只在本页用，不跟主界面的 launcher 冲突。
     */
    private void startActivityForResult(Intent intent, int requestCode) {
        host.startActivityForResult(intent, requestCode);
    }

    // 统一走模块液态玻璃色板：跟编辑页/详情页同一套 ink/accent，不再各页一套灰白。
    private int C_TEXT;   // ink
    private int C_SUB;    // ink_muted
    private int C_ACCENT; // accent_deep
    private int C_WARN;   // v537 琥珀警告色（Ui.warn）

    private ScrollView mScroll;
    private LinearLayout mList;
    private TextView mDiagText;
    /** v543：逐条维护卡默认收起，展开后才建行（上百条口令时不必每次渲染都建一遍）。*/
    private boolean mMaintExpanded = false;

    /** v331：状态卡 / 诊断明细 / 别名与默认指令输入框，默认都收起。 */
    private boolean mStatusExpanded = false;
    private boolean mDiagExpanded = false;
    /** v428：口令对照区搜索过滤（卡片不重建，只改可见性，避免输入时丢焦点）。*/
    private String mFilter = "";
    private final List<View> mFilterViews = new ArrayList<View>();
    private final List<String> mFilterTexts = new ArrayList<String>();
    private Ui.SearchRow mSearch;
    private boolean mAliasEditing = false;
    private boolean mDefaultsEditing = false;
    private final Handler mUi = new Handler(Looper.getMainLooper());
    private final Runnable mDiagPoll = new Runnable() {
        @Override
        public void run() {
            if (mDiagText != null) fillDiagnosis(mDiagText);
            mUi.postDelayed(this, 1500L);
        }
    };

    /** 宿主把本页切到前台时调用：重画 + 启动诊断轮询。*/
    void onShown() {
        render(); // 回到页面就重画，喊话后切回来能看到最新记录
        mUi.removeCallbacks(mDiagPoll);
        mUi.postDelayed(mDiagPoll, 1500L); // 停留在本页时每 1.5s 刷新诊断区
    }

    /** 宿主切走时调用：停掉轮询，别在后台空转。*/
    void onHidden() {
        mUi.removeCallbacks(mDiagPoll);
    }

    /**
     * 建页面视图；只在第一次切到本页时调用一次，之后复用同一份。
     *
     * @param savedInstanceState 进程被回收后重建时传回来，「全部导入」中断提示靠它
     */
    View create(Bundle savedInstanceState) {
        // 与模块其余页面共用同一套色板（见 colors.xml）
        C_TEXT = Ui.ink(this);
        C_SUB = Ui.muted(this);
        C_ACCENT = Ui.accentDeep(this);
        C_WARN = Ui.warn(this);

        ScrollView sv = new ScrollView(this);
        // 背景交给窗口统一画（themes.xml 的 windowBackground = bg_liquid）：
        // 本页再铺一层会被按自身高度重新拉伸，色斑和渐变跟其他页对不上
        // v638：侧边滚动条看着脏，整页滚动静默（其余页面的滚动条也是同轮撤掉的）
        sv.setVerticalScrollBarEnabled(false);
        sv.setScrollbarFadingEnabled(true);
        mScroll = sv;
        mList = new LinearLayout(this);
        mList.setOrientation(LinearLayout.VERTICAL);
        int pad = Ui.dp(host, 14);
        // 底部多留一截：最后几张卡能滚到浮条上方，不被浮条压住
        mList.setPadding(pad, pad, pad, Ui.dp(host, 88));
        mList.setLayoutParams(new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        sv.addView(mList);

        ArrayList<String> leftQ = savedInstanceState == null ? null
                : savedInstanceState.getStringArrayList("import_queue");
        if (leftQ != null && !leftQ.isEmpty()) {
            final int leftN = leftQ.size();
            mList.post(() -> Toasts.show(this, "上次的「全部导入」被中断，还有 " + leftN
                    + " 个文件没处理，请重新导入"));
        }
        // 首帧由宿主切页后调 onShown() 统一渲染，不在这里画
        return sv;
    }

    /** 整页滚动的 ScrollView；主界面拿它挂浮条收放。*/
    ScrollView scroll() {
        return mScroll;
    }

    /**
     * 重新读取并渲染（口令表可能在「生成」或喊话后变化）。
     *
     * <p>v572：以前这里同步 {@code VoiceRuleStore.read()} 读一遍整表、状态卡里再
     * {@code rawSnapshot()} 读一遍，而这个方法在页面上有 15 个调用点，全在主线程。
     * 现在改走 {@link VoiceTableCache}：命中缓存（2 秒内）直接建；没有就先放一行
     * 「正在读口令表…」，后台读完再建整页 —— 点一下「停用」不会再在主线程读两遍表。</p>
     */
    private void render() {
        mList.removeAllViews();
        mFilterViews.clear();
        mFilterTexts.clear();

        VoiceRuleStore.Snapshot hit = VoiceTableCache.peek();
        if (hit != null) {
            buildPage(hit);
            return;
        }
        TextView loading = text(getString(R.string.msg_loading_table), 13, false, C_SUB);
        loading.setPadding(0, Ui.dp(host, Ui.SPACE_XL), 0, Ui.dp(host, Ui.SPACE_XL));
        mList.addView(loading);
        VoiceTableCache.load(this, snap -> {
            if (host.isFinishing() || host.isDestroyed()) return;
            mList.removeAllViews();
            buildPage(snap);
        });
    }

    /** 拿到一份口令表后整页重建（纯 UI，不碰 IO）。*/
    private void buildPage(VoiceRuleStore.Snapshot snap) {
        VoiceRuleStore.Config cfg = snap.config;

        // 页面开头一段功能说明：先讲清这一页是「说什么 → 控制什么」的对照表，
        // 再放生成 / 导出这些动作，第一次进来的人不用靠猜
        TextView intro = text("这一页把模拟设备整理成一张「说什么 → 控制什么」的语音表："
                + "按设备自动生成开 / 关、亮度、挡位、温度这类口令，小爱听到表里的说法就直接控制对应假设备。"
                + "生成后可分组核对、改别名和默认指令；表能在「更多」页导出备份、导入或回退上一版，"
                + "下面「诊断」区用来看最近一次喊话为什么没命中。", 13, false, C_SUB);
        intro.setLineSpacing(Ui.dp(host, 3), 1f);
        LinearLayout.LayoutParams introLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        introLp.bottomMargin = Ui.dp(host, Ui.SPACE_L);
        intro.setLayoutParams(introLp);
        mList.addView(intro);

        buildActionBar();
        buildStatusCard(cfg, snap.raw);
        mList.addView(aliasCard(cfg));
        mList.addView(defaultsCard(cfg));
        mList.addView(probeCard(cfg));
        buildDiagnosisCard();
        buildEffectSection(cfg);
        mList.addView(maintCard(cfg));
    }

    /** 失效口令的构成说明，给状态卡那句话用。*/
    private String describeDead(VoiceHealth.Report h) {
        StringBuilder sb = new StringBuilder();
        if (h.orphanDeleted > 0) sb.append(h.orphanDeleted).append(" 条指向已删除的设备");
        if (h.dangling > 0) {
            if (sb.length() > 0) sb.append("、");
            sb.append(h.dangling).append(" 条没有控制目标");
        }
        return sb.length() == 0 ? "无需清理" : sb.toString();
    }

    /** 清理失效口令：与体检页同一套实现（VoiceRuleStore.cleanDead），写表在后台。*/
    private void doCleanDead(int expected) {
        Ui.confirm(host, "清理 " + expected + " 条失效口令",
                "指向已删除设备的本地转发会被摘掉；既没有 HA 目标、又没有本地转发的整条口令会删掉。\n"
                        + "清理前会保留上一版，可用「更多 → 恢复备份 → 语音指令表上一版」退回。",
                "清理", () -> {
                    final android.content.Context app = host.getApplicationContext();
                    final SimConfig cfg = ConfigRepository.current();
                    Bg.io("voice-clean-dead", () -> {
                        final java.util.Set<String> dids = new java.util.HashSet<>();
                        if (cfg != null) {
                            for (SimDevice d : cfg.devices) {
                                if (d.did != null) dids.add(d.did);
                            }
                        }
                        final int n = VoiceRuleStore.cleanDead(app, dids, false);
                        host.runOnUiThread(() -> {
                            if (host.isFinishing() || host.isDestroyed()) return;
                            Toasts.show(this, n > 0
                                    ? "已清理 " + n + " 处失效引用"
                                    : "没有可清理的口令，表可能刚变过");
                            render();
                        });
                    });
                });
    }

    /** 顶部操作栏：只剩刷新 / 生成（v637 把导出 / 导入 / 回退到备份收进「更多」页）。*/
    private void buildActionBar() {
        // ---- 顶部：操作栏 ----
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        Button btnRefresh = button("刷新");
        // v573：以前这里只调 render()，而 render() 命中 2 秒缓存就直接拿旧表重建，
        // 于是「刚导入 / 刚生成完点刷新」看不到变化，Toast 还照样说「已刷新」。
        // 现在刷新 = 作废表缓存 + 作废流水缓存，都重读一遍再画。
        btnRefresh.setOnClickListener(v -> {
            Toasts.show(this, "正在重读…");
            CallLogCache.invalidate();
            VoiceTableCache.reload(this, snap -> {
                if (host.isFinishing() || host.isDestroyed()) return;
                mList.removeAllViews();
                mFilterViews.clear();
                mFilterTexts.clear();
                buildPage(snap);
                Toasts.show(this, "已刷新");
            });
        });
        // v638：「生成语音指令表」只保留重新生成（整表覆盖）。原来它弹两选一，
        // 而「只补齐缺失」在状态卡里本来就有专门的「一键补齐缺失口令」，同一件事两处入口。
        Button btnGen = button("生成语音指令表");
        btnGen.setOnClickListener(v -> {
            int cur = VoiceRuleStore.read(this).rules.size();
            Ui.confirm(host, "重新生成语音指令表",
                    "整表覆盖重写当前 " + cur + " 条口令（生成前自动备份）；"
                            + "只想补新设备就回上面点「一键补齐缺失口令」。",
                    "重新生成", () -> regenerate(false));
        });
        // v639：回到左右并排（用户要的就是原来那一版布局），但两颗都改成 weight=1 等宽、
        // 中间 8dp 间距、高度 40dp —— 与状态卡里的「一键补齐缺失口令」同高，
        // 不再是一屏三种高度（v638 曾试过上下两行通栏，用户不接受）。
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                0, Ui.dp(host, 40), 1f);
        bar.addView(btnRefresh, rlp);
        LinearLayout.LayoutParams glp = new LinearLayout.LayoutParams(
                0, Ui.dp(host, 40), 1f);
        glp.leftMargin = Ui.dp(host, Ui.SPACE_SM);
        bar.addView(btnGen, glp);
        LinearLayout.LayoutParams barLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        barLp.bottomMargin = Ui.dp(host, Ui.SPACE_L);
        bar.setLayoutParams(barLp);
        mList.addView(bar);

        // v637：导出 / 导入 / 回退到备份三颗按钮撤掉，统一收进「更多」页的
        // 导出中心 / 导入 / 恢复备份 —— 同一件事不再两处各摆一套按钮。
        // 这里只留「刷新」「生成」两颗，页面顶部也就不再出现第二排药丸。
        TextView ioHint = text("导出 / 导入 / 回退到备份在「更多」页统一入口。", 12, false, C_SUB);
        ioHint.setPadding(0, 0, 0, Ui.dp(host, Ui.SPACE_M));
        mList.addView(ioHint);
    }

    /** 状态卡：默认折叠，三角在卡片最右侧（v332）。*/
    /** @param raw 生效那份表的原文（v572：由 {@link VoiceTableCache} 一并给出，不再二次读盘）*/
    private void buildStatusCard(VoiceRuleStore.Config cfg, String raw) {
        // ---- 状态卡：v332 默认折叠，三角挪到卡片最右侧（不再贴在「状态」二字后面）----
        LinearLayout card = card();
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = text("状态", 16, true, C_TEXT);
        title.setLayoutParams(weight(1f));
        final TextView caret = text(mStatusExpanded ? "▴" : "▾", 15, false, C_SUB);
        caret.setGravity(Gravity.END);
        head.addView(title);
        head.addView(caret);
        final LinearLayout statusBody = new LinearLayout(this);
        statusBody.setOrientation(LinearLayout.VERTICAL);
        statusBody.setVisibility(mStatusExpanded ? View.VISIBLE : View.GONE);
        head.setOnClickListener(v -> {
            mStatusExpanded = !mStatusExpanded;
            statusBody.setVisibility(mStatusExpanded ? View.VISIBLE : View.GONE);
            caret.setText(mStatusExpanded ? "▴" : "▾");
        });
        card.addView(head);
        int disabled = 0;
        for (VoiceRuleStore.Rule r : cfg.rules) {
            if (!r.enabled) disabled++;
        }
        statusBody.addView(kv("启用", cfg.enabled ? "是" : "否"));
        // v570：单条停用的口令喊不响，条数里必须能看见，否则「42 条」看不出有 6 条是哑的
        statusBody.addView(kv("口令条数", cfg.rules.size() + " 条"
                + (disabled > 0 ? "（" + disabled + " 条停用）" : "")));
        statusBody.addView(kv("配置来源", sourceName(cfg.source)));
        statusBody.addView(kv("模糊匹配", "开（同音错字 / 倒装 / 中文数字；开关与数字严格区分）"));
        // v571：这一行原来在 render 里同步读整份调用流水，每点一次「停用 / 改 / 删」都在
        // 主线程跨进程读一遍。现在先占位，流水走 CallLogCache 回来再填。
        TextView haRow = kv("HA 连接", getString(R.string.msg_loading));
        statusBody.addView(haRow);
        fillHaStatus(haRow);
        statusBody.addView(kv("自定义别名", cfg.aliases.isEmpty() ? "无"
                : cfg.aliases.size() + " 组设备"));
        statusBody.addView(kv("默认指令", cfg.defaults.isEmpty() ? "无"
                : cfg.defaults.size() + " 条"));
        // v557：别只报条数，直接说「够不够用 / 是不是过期」；有缺口给一键补齐
        // v572：判定从「配置时间戳」改成「清单比对」——改名（口令已同步）、停用一台设备
        // 都会刷新 config.updatedAt，以前一律报「表过期」还弹出「一键补齐」，点了就重生成整表。
        SimConfig devCfg = ConfigRepository.current();
        long cfgAt = devCfg == null ? 0L : devCfg.updatedAt;
        VoiceHealth.Report health = VoiceHealth.check(
                devCfg == null ? null : devCfg.devices, raw, cfgAt);
        statusBody.addView(kv("覆盖设备", health.deviceTotal == 0 ? "没有启用设备"
                : health.covered + "/" + health.deviceTotal
                + (health.missing > 0 ? "（缺 " + health.missing + " 台）" : "")));
        statusBody.addView(kv("表新鲜度", health.verdict()));
        if (health.missing > 0 && !health.missingNames.isEmpty()) {
            String names = TextUtils.join("、", health.missingNames);
            statusBody.addView(kv("缺口令设备", names, 12));
        }
        if (health.cleanable() > 0) {
            statusBody.addView(kv("失效口令", health.cleanable()
                    + " 条喊了不会有动作（"
                    + describeDead(health) + "）", 12));
            // v573：以前这里只说「可在逐条维护里删掉」，20 条失效就得点 20 次；
            // 体检页早就有「清理 N 条」的一键按钮，两页口径还各算各的。现在统一走 cleanDead。
            Button clean = button("清理 " + health.cleanable() + " 条失效口令");
            clean.setOnClickListener(v -> doCleanDead(health.cleanable()));
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(host, 40));
            clp.topMargin = Ui.dp(host, Ui.SPACE_M);
            statusBody.addView(clean, clp);
        }
        if (health.orphanDisabled > 0) {
            statusBody.addView(kv("暂停设备的命令", health.orphanDisabled
                    + " 条指向已停用的设备（设备重新启用后即恢复生效）", 12));
        }
        // 只有「真的缺点令」才给补齐：孤儿口令补不回来，配置时间戳变新也不必重生成整表
        if (health.missing > 0 && !health.emptyTable) {
            Button fix = button("一键补齐缺失口令");
            fix.setOnClickListener(v -> Ui.confirm(host, "补齐缺失口令",
                    "保留现有口令，只给没有口令的启用设备追加；生成前自动备份。",
                    "开始补齐", () -> regenerate(true)));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(host, 40));
            lp.topMargin = Ui.dp(host, Ui.SPACE_M);
            statusBody.addView(fix, lp);
            // 有缺口就默认展开，别把「该补了」藏在折叠卡里
            if (!mStatusExpanded) {
                mStatusExpanded = true;
                statusBody.setVisibility(View.VISIBLE);
                caret.setText("▴");
            }
        }
        statusBody.addView(kv("文件", Consts.ROOT_DIR + "/voice.json", 12));
        card.addView(statusBody);
        mList.addView(card);
    }

    /** 实测诊断：明细默认折叠，展开也只列最近 5 条（v331）。*/
    private void buildDiagnosisCard() {
        // ---- 实测诊断：v331 明细默认折叠，展开也只列最近 5 条 ----
        mList.addView(section("实测诊断（喊话后看这里）"));
        LinearLayout diag = card();
        // v571：诊断区只在停留本页时每 1.5s 自动刷一次；用户刚喊完一句想立刻看到结果时
        // 没法手动催一次，现在标题行右侧给一个「刷新」。
        LinearLayout diagHead = new LinearLayout(this);
        diagHead.setOrientation(LinearLayout.HORIZONTAL);
        diagHead.setGravity(Gravity.CENTER_VERTICAL);
        final TextView diagToggle = text(mDiagExpanded ? "明细（最近5条）▴" : "明细（最近5条）▾",
                13, true, C_ACCENT);
        diagToggle.setLayoutParams(weight(1f));
        diagToggle.setOnClickListener(v -> {
            mDiagExpanded = !mDiagExpanded;
            diagToggle.setText(mDiagExpanded ? "明细（最近5条）▴" : "明细（最近5条）▾");
            if (mDiagText != null) fillDiagnosis(mDiagText);
        });
        // v573：这里和顶部那颗「刷新」同标签不同范围（这颗只重读调用流水），
        // 同一页两个「刷新」让人不知道点哪个；改成直说「重读流水」。
        TextView refresh = text("重读流水", 13, true, C_ACCENT);
        refresh.setPadding(Ui.dp(host, Ui.SPACE_M), 0, 0, 0);
        refresh.setOnClickListener(v -> {
            if (mDiagText != null) CallLogCache.reload(this, raw -> {
                if (host.isFinishing() || host.isDestroyed() || mDiagText == null) return;
                fillDiagnosis(mDiagText, raw);
            });
        });
        diagHead.addView(diagToggle);
        diagHead.addView(refresh);
        diag.addView(diagHead);
        mDiagText = text("", 14, false, C_TEXT);
        mDiagText.setLineSpacing(Ui.dp(host, Ui.SPACE_XS), 1.15f);
        diag.addView(mDiagText);
        mList.addView(diag);
        fillDiagnosis(mDiagText);
    }

    /** 口令 → 效果对照：聚合卡片、搜索框与空态。整段自成一节，只用 cfg 和列表字段。*/
    private void buildEffectSection(VoiceRuleStore.Config cfg) {
        // ---- 口令→效果对照 ----
        // v199：不再按 entityId 一条一条列，改成「设备族 + 操作类型」聚合。
        // 例如 4 房间 × 4 温度 + 5 模式 + 开关 = 37 条空调口令，收敛为 3 张卡；
        // 油烟机各档、扫地机各吸力、除醛仪各模式同样各自收敛为 1 张卡。
        Map<String, VoiceRuleGrouping.Group> groups = new LinkedHashMap<>();
        List<VoiceRuleStore.Rule> others = new ArrayList<>();
        // v428：空调按「家庭 + 房间」合并，需要知道每条口令属于哪台设备
        final SimConfig devCfg0 = ConfigRepository.current();
        final List<SimDevice> devices0 = devCfg0 == null ? new ArrayList<SimDevice>() : devCfg0.devices;
        int liveCount = 0;
        for (VoiceRuleStore.Rule r : cfg.rules) {
            if (!r.valid() || !r.enabled) continue;
            liveCount++;
            VoiceRuleGrouping.Group g = VoiceRuleGrouping.classify(r, devices0, cfg.aliases);
            if (g == null) {
                others.add(r);
                continue;
            }
            VoiceRuleGrouping.Group exist = groups.get(g.key());
            if (exist == null) {
                groups.put(g.key(), g);
            } else {
                exist.merge(g);
            }
        }

        // v570：停用的口令喊不响，不该在「口令 → 效果对照」里冒充可用口令；
        // 条数按启用算，另有停用时在后面标一句，别让人以为凭空少了。
        mList.addView(section("口令 → 效果对照（" + liveCount + " 条口令"
                + (cfg.rules.size() > liveCount ? "，另有 " + (cfg.rules.size() - liveCount)
                        + " 条停用" : "")
                + "，合并为 " + (groups.size() + others.size()) + " 张卡）"));
        TextView cmpHint = text("按设备表顺序。改说法用上面的「默认指令」或「设备别名」；模糊匹配兜同音错字和倒装。",
                12, false, C_SUB);
        cmpHint.setPadding(0, 0, 0, Ui.dp(host, Ui.SPACE_M));
        mList.addView(cmpHint);

        // v428：口令上百条时翻找很累。搜索只切卡片可见性，不重建列表，
        // 所以输入时不会丢焦点，也不会把整页重画一遍。
        // v549：搜索框统一走 Ui.searchRow（与首页、HA 总览同一套外壳 / 字号 / 清除）
        mSearch = Ui.searchRow(this, "搜口令 / 房间 / 设备名");
        mSearch.box.setText(mFilter);
        LinearLayout.LayoutParams searchLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        searchLp.bottomMargin = Ui.dp(host, Ui.SPACE_M);
        mSearch.row.setLayoutParams(searchLp);
        mList.addView(mSearch.row);
        mSearch.box.addTextChangedListener(new android.text.TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {
            }

            @Override
            public void onTextChanged(CharSequence s, int a, int b, int c) {
            }

            @Override
            public void afterTextChanged(android.text.Editable s) {
                mFilter = s == null ? "" : s.toString().trim();
                applyFilter();
            }
        });
        if (liveCount == 0) {
            LinearLayout empty = card();
            empty.addView(text(cfg.rules.isEmpty()
                    ? "还没有口令表，点上方「生成语音指令表」。"
                    : "这张表的 " + cfg.rules.size() + " 条口令全被停用了，"
                            + "下面「单条维护」里可以逐条恢复。", 14, false, C_WARN));
            mList.addView(empty);
        } else {
            // v332：卡片按设备表顺序显示，认不出设备的（历史口令）排末尾。
            final SimConfig devCfg = ConfigRepository.current();
            final List<SimDevice> devices = devCfg == null ? new ArrayList<>() : devCfg.devices;
            List<VoiceRuleGrouping.Group> sortedGroups = new ArrayList<>(groups.values());
            Collections.sort(sortedGroups, new java.util.Comparator<VoiceRuleGrouping.Group>() {
                @Override
                public int compare(VoiceRuleGrouping.Group a, VoiceRuleGrouping.Group b) {
                    int ia = DeviceOrder.indexOfGroup(a.homeKey, a.rooms, a.samplePhrase, devices, cfg.aliases);
                    int ib = DeviceOrder.indexOfGroup(b.homeKey, b.rooms, b.samplePhrase, devices, cfg.aliases);
                    if (ia < 0) ia = Integer.MAX_VALUE;
                    if (ib < 0) ib = Integer.MAX_VALUE;
                    return ia != ib ? ia - ib : a.subject.compareTo(b.subject);
                }
            });
            Collections.sort(others, new java.util.Comparator<VoiceRuleStore.Rule>() {
                @Override
                public int compare(VoiceRuleStore.Rule a, VoiceRuleStore.Rule b) {
                    int ia = DeviceOrder.indexOf(a.phrase, devices, cfg.aliases);
                    int ib = DeviceOrder.indexOf(b.phrase, devices, cfg.aliases);
                    if (ia < 0) ia = Integer.MAX_VALUE;
                    if (ib < 0) ib = Integer.MAX_VALUE;
                    return ia != ib ? ia - ib : a.phrase.compareTo(b.phrase);
                }
            });
            for (VoiceRuleGrouping.Group g : sortedGroups) {
                View v = groupCard(g);
                mList.addView(v);
                mFilterViews.add(v);
                mFilterTexts.add(g.searchText());
            }
            for (VoiceRuleStore.Rule r : others) {
                View v = ruleCard(r);
                mList.addView(v);
                mFilterViews.add(v);
                mFilterTexts.add(r.phrase);
            }
            applyFilter();
        }
    }

    /** 按搜索词切换卡片可见性，并在搜索框右侧显示「命中 / 总数」。*/
    private void applyFilter() {
        if (mFilterViews.size() != mFilterTexts.size()) return;
        String q = mFilter == null ? "" : mFilter.trim();
        int shown = 0;
        for (int i = 0; i < mFilterViews.size(); i++) {
            boolean hit = q.isEmpty() || mFilterTexts.get(i).contains(q);
            mFilterViews.get(i).setVisibility(hit ? View.VISIBLE : View.GONE);
            if (hit) shown++;
        }
        if (mSearch != null) {
            mSearch.count.setText(q.isEmpty() ? "" : shown + " / " + mFilterViews.size());
            mSearch.count.setVisibility(q.isEmpty() ? View.GONE : View.VISIBLE);
        }
    }

    // ---------------- v199：通用分组引擎 ----------------

    /** 渲染合并卡：一张卡 = 一个房间里的同类型设备，所有操作分行列出。*/
    private LinearLayout groupCard(VoiceRuleGrouping.Group g) {
        LinearLayout c = card();
        String prefixText = VoiceRuleGrouping.join(g.prefixes, " / ");
        if (g.prefixes.size() > 2) {
            prefixText = VoiceRuleGrouping.join(new ArrayList<String>(g.prefixes).subList(0, 2), " / ")
                    + " 等 " + g.prefixes.size() + " 台";
        }
        // v542：kind 自 v428 起只会是 DEVICE（按「家庭 + 房间 + 设备类型」聚合），
        // 旧的 TEMP / CLIMATE_MODE 分支已无来源，删掉。
        String title = "喊「" + (TextUtils.isEmpty(prefixText) ? g.family : prefixText) + " …」";
        c.addView(text(title, 15, true, C_ACCENT));

        if ("DEVICE".equals(g.kind)) {
            if (!g.temps.isEmpty()) c.addView(text("  → 温度 " + VoiceRuleGrouping.join(g.temps, " / ") + " 度", 14, false, C_TEXT));
            if (!g.climateModes.isEmpty()) c.addView(text("  → 运行模式 " + VoiceRuleGrouping.join(g.climateModes, " / "), 14, false, C_TEXT));
            if (!g.fans.isEmpty()) c.addView(text("  → 风速 " + VoiceRuleGrouping.join(g.fans, " / "), 14, false, C_TEXT));
            if (!g.gears.isEmpty()) {
                String joined = VoiceRuleGrouping.join(g.gears, " / ");
                // 值本身已带词尾（弱档/强档）就不再补一次
                String tail = TextUtils.isEmpty(g.suffix) || joined.contains(g.suffix) ? "" : " " + g.suffix;
                c.addView(text("  → " + g.gearLabel + " " + joined + tail, 14, false, C_TEXT));
            }
            if (!g.switchModes.isEmpty()) c.addView(text("  → 模式开关 " + VoiceRuleGrouping.join(g.switchModes, " / ") + " 模式", 14, false, C_TEXT));
            if (!g.actions.isEmpty()) c.addView(text("  → " + VoiceRuleGrouping.join(g.actions, " / "), 14, false, C_TEXT));
            if (g.powerOn || g.powerOff) {
                c.addView(text("  → 开关 " + (g.powerOn && g.powerOff ? "打开 / 关闭" : (g.powerOn ? "打开" : "关闭")),
                        14, false, C_TEXT));
            }
            StringBuilder f = new StringBuilder("  共 " + g.ruleCount + " 条口令");
            if (!g.rooms.isEmpty()) f.append("　房间：").append(VoiceRuleGrouping.join(g.rooms, " / "));
            if (g.prefixes.size() > 1) f.append("　设备：").append(VoiceRuleGrouping.join(g.prefixes, " / "));
            f.append("　实体 ").append(g.entities.size()).append(" 个");
            c.addView(text(f.toString(), 12, false, C_SUB));
            return c;
        }

        String suffix = TextUtils.isEmpty(g.suffix) ? VoiceRuleGrouping.commonSuffix(g.variants) : g.suffix;
        String vals = VoiceRuleGrouping.join(VoiceRuleGrouping.stripSuffix(g.variants, suffix), " / ");
        String effect = g.sample == null ? "" : describe(g.sample);
        c.addView(text("  → " + effect, 14, false, C_TEXT));

        StringBuilder foot = new StringBuilder("  共 " + g.variants.size()
                + " 种变化 / " + g.ruleCount + " 条口令");
        if (!g.rooms.isEmpty()) foot.append("　房间：").append(VoiceRuleGrouping.join(g.rooms, " / "));
        if (g.entities.size() == 1) {
            foot.append("　实体：").append(g.entities.iterator().next());
        } else {
            foot.append("　实体 ").append(g.entities.size()).append(" 个");
        }
        c.addView(text(foot.toString(), 12, false, C_SUB));
        return c;
    }

    // ---------------- v543：逐条维护 ----------------

    /** 逐条维护卡：改一条口令的说法、删一条，不用整表导出再导入。*/
    private LinearLayout maintCard(final VoiceRuleStore.Config cfg) {
        LinearLayout c = card();
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = text("逐条维护（改说法 / 删一条）", 15, true, C_TEXT);
        title.setLayoutParams(weight(1f));
        final TextView caret = text(mMaintExpanded ? "▴" : "▾", 15, false, C_SUB);
        caret.setGravity(Gravity.END);
        head.addView(title);
        head.addView(caret);
        c.addView(head);

        TextView hint = text("只改「喊什么」，服务、实体、参数原样保留；改动可在「更多 → 恢复备份」撤销。", 12, false, C_SUB);
        hint.setPadding(0, Ui.dp(host, Ui.SPACE_SM), 0, Ui.dp(host, Ui.SPACE_S));
        c.addView(hint);

        final LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        c.addView(body);
        head.setOnClickListener(v -> {
            mMaintExpanded = !mMaintExpanded;
            if (mMaintExpanded) {
                fillMaintRows(body, cfg);
                body.setVisibility(View.VISIBLE);
            } else {
                body.removeAllViews();
                body.setVisibility(View.GONE);
            }
            caret.setText(mMaintExpanded ? "▴" : "▾");
        });
        if (mMaintExpanded) {
            fillMaintRows(body, cfg);
            body.setVisibility(View.VISIBLE);
        } else {
            body.setVisibility(View.GONE);
        }
        return c;
    }

    /** 展开后的内容：搜索框 + 行列表 + 计数。行按需重建，收起时全部丢弃。*/
    private void fillMaintRows(final LinearLayout body, final VoiceRuleStore.Config cfg) {
        body.removeAllViews();
        Ui.SearchRow search = Ui.searchRow(this, "搜口令 / 实体，例如「空调」或 climate.");
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        body.addView(search.row, slp);
        final LinearLayout rows = new LinearLayout(this);
        rows.setOrientation(LinearLayout.VERTICAL);
        body.addView(rows);
        final TextView count = search.count;
        count.setVisibility(View.VISIBLE);
        rebuildMaintRows(rows, count, cfg, "");
        search.box.addTextChangedListener(new android.text.TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {
            }

            @Override
            public void onTextChanged(CharSequence s, int a, int b, int c) {
            }

            @Override
            public void afterTextChanged(android.text.Editable s) {
                rebuildMaintRows(rows, count, cfg, s == null ? "" : s.toString().trim());
            }
        });
    }

    /** 一次最多建 60 行：口令上百条时全建会卡，靠搜索缩小范围更实际。*/
    private static final int MAINT_ROW_LIMIT = 60;

    private void rebuildMaintRows(LinearLayout rows, TextView count,
                                  VoiceRuleStore.Config cfg, String q) {
        rows.removeAllViews();
        int matched = 0;
        int shown = 0;
        for (VoiceRuleStore.Rule r : cfg.rules) {
            if (!r.valid()) continue;
            String ph = r.phrase == null ? "" : r.phrase;
            String ent = r.entityId == null ? "" : r.entityId;
            if (!q.isEmpty() && !ph.contains(q) && !ent.contains(q)) continue;
            matched++;
            if (shown >= MAINT_ROW_LIMIT) continue;
            rows.addView(maintRow(r));
            shown++;
        }
        if (matched == 0) {
            count.setText(q.isEmpty() ? "表里还没有口令" : "没有匹配的口令");
        } else if (matched > shown) {
            count.setText(getString(R.string.msg_voice_count_more, matched, shown));
        } else {
            count.setText(getString(R.string.msg_voice_count, matched));
        }
    }

    /** 一行：口令原文 + 改/删按钮；下一行小字是服务与实体，便于确认改的是哪一条。*/
    private LinearLayout maintRow(final VoiceRuleStore.Rule r) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setPadding(0, Ui.dp(host, Ui.SPACE_SM), 0, Ui.dp(host, Ui.SPACE_SM));

        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        TextView ph = text(r.phrase == null ? "" : r.phrase, 13, false,
                r.enabled ? C_TEXT : C_SUB);
        ph.setLayoutParams(weight(1f));
        Button edit = button("改");
        Button toggle = button(r.enabled ? "停用" : "启用");
        Button del = button("删");
        del.setTextColor(Ui.warn(this));
        // v570：三颗按钮等宽。「改 / 停用 / 删」字数不同，用 wrap_content 时三颗各自宽窄不一，
        // 一屏里几十行的按钮位置全在跳；统一成同一宽度后右侧对齐。
        int btnW = Ui.dp(host, 52);
        // v640：高度一并压到 40dp，整页药丸（含逐条维护的 改/停用/删）只剩这一种高度
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                btnW, Ui.dp(host, 40));
        blp.leftMargin = Ui.dp(host, Ui.SPACE_S);
        edit.setLayoutParams(blp);
        LinearLayout.LayoutParams blp2 = new LinearLayout.LayoutParams(
                btnW, Ui.dp(host, 40));
        blp2.leftMargin = Ui.dp(host, Ui.SPACE_S);
        toggle.setLayoutParams(blp2);
        LinearLayout.LayoutParams blp3 = new LinearLayout.LayoutParams(
                btnW, Ui.dp(host, 40));
        blp3.leftMargin = Ui.dp(host, Ui.SPACE_S);
        del.setLayoutParams(blp3);
        top.addView(ph);
        top.addView(edit);
        top.addView(toggle);
        top.addView(del);
        row.addView(top);

        TextView meta = text((r.service == null ? "" : r.service) + " → "
                + (r.entityId == null ? "" : r.entityId), 11, false, C_SUB);
        meta.setPadding(0, Ui.dp(host, Ui.SPACE_XS), 0, 0);
        row.addView(meta);

        edit.setOnClickListener(v -> askRename(r));
        toggle.setOnClickListener(v -> doSetEnabled(r, !r.enabled));
        del.setOnClickListener(v -> askDelete(r));
        return row;
    }

    /**
     * v569：单条停用 / 恢复。停用不是删除——条目和参数都留着，喊这句话只是不再触发，
     * 适合「先歇一阵子」而不想丢配置的场景；写回同样吃「更多 → 恢复备份」。
     */
    private void doSetEnabled(VoiceRuleStore.Rule r, boolean enabled) {
        String json = tableRawOrDefault();
        if (json == null || json.trim().isEmpty()) {
            Toasts.show(this, "读不到口令表，先点刷新");
            return;
        }
        String out = VoiceRuleEdit.setEnabled(json, r.phrase, r.service, r.entityId, enabled);
        if (out == null) {
            Toasts.show(this, "没找到这条口令，表可能刚变过，已刷新");
            render();
            return;
        }
        writeTableAsync(out, enabled
                ? "已启用「" + r.phrase + "」"
                : "已停用「" + r.phrase + "」，喊它不再触发，随时能再打开");
    }

    /** 改说法：预填原文，保存前先查空 / 超长 / 与同实体旧口令重复。*/
    private void askRename(final VoiceRuleStore.Rule r) {
        final EditText input = new UiInput(this);
        input.setSingleLine(true);
        Ui.textSize(input, 14f);
        input.setTextColor(C_TEXT);
        input.setHintTextColor(C_SUB);
        input.setBackgroundResource(R.drawable.bg_glass_pill_input);
        input.setPadding(Ui.dp(host, 14), Ui.dp(host, Ui.SPACE_L), Ui.dp(host, 14), Ui.dp(host, Ui.SPACE_L));
        input.setText(r.phrase == null ? "" : r.phrase);
        if (input.getText() != null) input.setSelection(input.getText().length());

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(Ui.dp(host, 20), Ui.dp(host, Ui.SPACE_SM), Ui.dp(host, 20), 0);
        box.addView(input);
        TextView tip = text("最长 " + VoiceRuleEdit.MAX_PHRASE_LEN
                + " 字。服务、实体、参数都不变。", 12, false, C_SUB);
        tip.setPadding(0, Ui.dp(host, Ui.SPACE_SM), 0, 0);
        box.addView(tip);

        new androidx.appcompat.app.AlertDialog.Builder(this)
                .setTitle("改这条口令的说法")
                .setView(box)
                .setPositiveButton(R.string.action_save, (d, w) -> doRename(r, input.getText().toString()))
                .setNegativeButton(Ui.cancelText(this), null)
                .show();
    }

    private void doRename(VoiceRuleStore.Rule r, String newPhrase) {
        String np = newPhrase == null ? "" : newPhrase.trim();
        if (np.isEmpty()) {
            Toasts.show(this, "新说法不能为空");
            return;
        }
        if (np.length() > VoiceRuleEdit.MAX_PHRASE_LEN) {
            Toasts.show(this, "新说法最多 " + VoiceRuleEdit.MAX_PHRASE_LEN + " 字");
            return;
        }
        String json = tableRawOrDefault();
        if (json == null || json.trim().isEmpty()) {
            Toasts.show(this, "读不到口令表，先点刷新");
            return;
        }
        if (VoiceRuleEdit.duplicated(json, np, r.service, r.entityId)) {
            Toasts.show(this, "「" + np + "」已经指向同一个实体了，换个说法");
            return;
        }
        String out = VoiceRuleEdit.rename(json, r.phrase, r.service, r.entityId, np);
        if (out == null) {
            Toasts.show(this, "没找到这条口令，表可能刚变过，已刷新");
            render();
            return;
        }
        writeTableAsync(out, "已改：「" + r.phrase + "」→「" + np + "」");
    }

    private void askDelete(final VoiceRuleStore.Rule r) {
        Ui.confirm(host, "删掉这条口令？",
                "「" + r.phrase + "」→ " + describe(r)
                        + "\n\n删掉以后喊这句话不再控制设备；可在「更多 → 恢复备份」撤销。",
                "删除", () -> doDelete(r));
    }

    private void doDelete(VoiceRuleStore.Rule r) {
        String json = tableRawOrDefault();
        if (json == null || json.trim().isEmpty()) {
            Toasts.show(this, "读不到口令表，先点刷新");
            return;
        }
        String out = VoiceRuleEdit.remove(json, r.phrase, r.service, r.entityId);
        if (out == null) {
            Toasts.show(this, "没找到这条口令，表可能刚变过，已刷新");
            render();
            return;
        }
        writeTableAsync(out, "已删「" + r.phrase + "」，可点「更多 → 恢复备份」撤销");
    }

    /** 一条规则 = 一张小卡（分组识别失败时的兜底）。*/
    private LinearLayout ruleCard(VoiceRuleStore.Rule r) {
        LinearLayout c = card();
        TextView phrase = text("喊「" + r.phrase + "」", 15, true, C_ACCENT);
        c.addView(phrase);
        c.addView(text("  → " + describe(r), 14, false, C_TEXT));
        c.addView(text("  实体：" + r.entityId, 12, false, C_SUB));
        return c;
    }

    /** 把 service + entityId + payload 翻译成人话。*/
    private String describe(VoiceRuleStore.Rule r) {
        String svc = r.service;
        try {
            if ("switch.turn_on".equals(svc)) return "打开 " + human(r.entityId);
            if ("switch.turn_off".equals(svc)) return "关闭 " + human(r.entityId);
            if ("climate.set_temperature".equals(svc)) {
                Object t = r.payload.opt("temperature");
                if (t == null) t = r.payload.opt("temp");
                return "空调设到 " + (t == null ? "?" : t) + " 度";
            }
            if ("climate.set_hvac_mode".equals(svc)) {
                Object m = r.payload.opt("hvac_mode");
                if (m == null) m = r.payload.opt("mode");
                return "空调模式设为 " + VoiceRuleGrouping.modeCn(String.valueOf(m));
            }
            if ("select.select_option".equals(svc)) {
                Object o = r.payload.opt("option");
                return human(r.entityId) + " 设为 " + (o == null ? "?" : o);
            }
            if ("number.set_value".equals(svc)) {
                Object v = r.payload.opt("value");
                return human(r.entityId) + " 设为 " + (v == null ? "?" : v);
            }
            if ("fan.set_percentage".equals(svc)) {
                Object p = r.payload.opt("percentage");
                return human(r.entityId) + " 风速 " + (p == null ? "?" : p) + "%";
            }
            if ("fan.set_speed".equals(svc)) {
                Object p = r.payload.opt("speed");
                return human(r.entityId) + " 风速设为 " + (p == null ? "?" : p);
            }
            if ("vacuum.start".equals(svc)) return "扫地机开始清扫";
            if ("vacuum.stop".equals(svc)) return "扫地机停止清扫";
            if ("vacuum.return_to_base".equals(svc)) return "扫地机回充";
            if ("button.press".equals(svc)) return human(r.entityId) + " 按一下（定位）";
        } catch (Throwable ignored) {
        }
        String payload = r.payload == null || r.payload.length() == 0 ? "" : " " + r.payload.toString();
        return svc + " → " + r.entityId + payload;
    }

    /** 实体 id 去掉 domain 前缀、下划线转空格，读起来像名字。*/
    private String human(String entityId) {
        String s = entityId == null ? "" : entityId;
        int dot = s.indexOf('.');
        if (dot >= 0) s = s.substring(dot + 1);
        return s.replace('_', ' ').trim();
    }

    /** v330：本地试一句，直接调 VoiceMatcher 看会命中哪条，不触发 HA / 真设备。 */
    private LinearLayout probeCard(final VoiceRuleStore.Config cfg) {
        LinearLayout c = card();
        c.addView(text("试一句（本地自测，不会下发）", 15, true, C_TEXT));
        TextView hint = text("本地试匹配，不会真的下发。", 12, false, C_SUB);
        hint.setPadding(0, Ui.dp(host, Ui.SPACE_SM), 0, Ui.dp(host, Ui.SPACE_S));
        c.addView(hint);

        final EditText input = new UiInput(this);
        Ui.textSize(input, 13f);
        input.setTextColor(C_TEXT);
        input.setHintTextColor(C_SUB);
        input.setHint("例如：打开除醛仪 / 除醛仪打开 / 主卧空调26度");
        input.setBackgroundResource(R.drawable.bg_glass_pill_input);
        input.setPadding(Ui.dp(host, 14), Ui.dp(host, Ui.SPACE_L), Ui.dp(host, 14), Ui.dp(host, Ui.SPACE_L));
        LinearLayout.LayoutParams inputLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        // v336：输入框、测试按钮统一内缩 2dp，避免药丸描边贴着卡片内边距看着不齐。
        inputLp.leftMargin = Ui.dp(host, Ui.SPACE_XS);
        inputLp.rightMargin = Ui.dp(host, Ui.SPACE_XS);
        input.setLayoutParams(inputLp);
        c.addView(input);

        Button go = button("测试匹配");
        // v640：高度写死 40dp，跟状态卡「一键补齐缺失口令」同高（原来 wrap_content 落回
        // pillButton 的 44dp 最小高，一页里两种高度）
        LinearLayout.LayoutParams goLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(host, 40));
        goLp.leftMargin = Ui.dp(host, Ui.SPACE_XS);
        goLp.rightMargin = Ui.dp(host, Ui.SPACE_XS);
        goLp.topMargin = Ui.dp(host, Ui.SPACE_L);
        // v337：卡片上下内边距都由 card() 统一给 14dp，不再额外垫底部高度。
        go.setLayoutParams(goLp);
        c.addView(go);

        final TextView result = text("", 13, false, C_TEXT);
        result.setLineSpacing(Ui.dp(host, Ui.SPACE_XS), 1.15f);
        // 未测试时结果区隐藏，卡片下边距与顶部标题一样是 14dp；出结果后再显示。
        result.setVisibility(View.GONE);
        LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rp.topMargin = Ui.dp(host, Ui.SPACE_SM);
        result.setLayoutParams(rp);
        c.addView(result);

        go.setOnClickListener(v -> {
            String s = input.getText() == null ? "" : input.getText().toString().trim();
            if (s.isEmpty()) {
                Toasts.show(this, "先输入一句话");
                return;
            }
            // v333：与运行时下发共用 resolve，默认指令参与匹配本身，「试一句」所见即所得
            VoiceMatcher.Probe p = VoiceMatcher.resolve(s, cfg.rules, cfg.aliases, cfg.defaults);
            if (p.kind == VoiceMatcher.Probe.Kind.HIT) {
                VoiceMatcher.Match hit = p.match;
                VoiceRuleStore.Rule effective = hit.rule;
                StringBuilder body = new StringBuilder("  动作：" + describe(effective));
                if (effective.hasLocalForward()) {
                    body.append("\n  本地米家转发：")
                            .append(effective.localForward.optString("did", ""))
                            .append(" / ").append(effective.localForward.optString("key", ""));
                }
                body.append("\n  识别方式：").append(hit.way);
                String head = hit.via != null
                        ? "✓ 默认指令「" + hit.via + "」→ 执行「" + effective.phrase + "」"
                        : "✓ 会命中「" + effective.phrase + "」";
                setProbeResult(result, head, body.toString(), C_ACCENT);
            } else if (p.kind == VoiceMatcher.Probe.Kind.CONFLICT) {
                setProbeResult(result, "⚠ 这句话被拦下了，不会下发",
                        p.detail + "\n  改别名或简称后重新生成即可。", C_WARN);
            } else {
                setProbeResult(result, "✗ 没命中任何口令",
                        "  检查是否包含口令表里的词；疑问/否定语气、数字不一致也不会触发。",
                        C_WARN);
            }
        });
        return c;
    }

    /** 试一句结果：首行状态色加粗，明细走正文色。 */
    private void setProbeResult(TextView tv, String head, String body, int color) {
        tv.setVisibility(View.VISIBLE);
        SpannableString s = new SpannableString(head + "\n" + body);
        s.setSpan(new ForegroundColorSpan(color), 0, head.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        s.setSpan(new ForegroundColorSpan(C_TEXT), head.length(), s.length(),
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        s.setSpan(new StyleSpan(android.graphics.Typeface.BOLD), 0, head.length(),
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        tv.setText(s);
    }

    /**
     * 读实测调用流水，过滤语音相关记录，给出诊断结论。
     *
     * <p>v570：流水在 Provider 里最多 200 条，而这段以前挂在 render() 里同步跑 ——
     * 每点一次「停用 / 改 / 删」重画一次页面，就在主线程解析一遍全量日志。
     * 现在走 {@link CallLogCache}：2 秒内复用缓存，过期则后台读、回主线程回填。</p>
     */
    private void fillDiagnosis(final TextView tv) {
        String hit = CallLogCache.peek();
        if (hit != null) {
            fillDiagnosis(tv, hit);
            return;
        }
        tv.setText("正在读调用流水…");
        CallLogCache.load(this, raw -> {
            if (host.isFinishing() || host.isDestroyed() || mDiagText != tv) return;
            fillDiagnosis(tv, raw);
        });
    }

    /** 拿到流水原文后真正算结论（纯拼接，不碰 IO）。*/
    private void fillDiagnosis(TextView tv, String rawLog) {
        StringBuilder sb = new StringBuilder();
        int asr = 0, voice = 0, ok = 0, noHa = 0, failed = 0, fuzzy = 0;
        String lastHit = "", lastHitAt = "";
        try {
            JSONArray arr = new JSONArray(TextUtils.isEmpty(rawLog) ? "[]" : rawLog);

            int shown = 0;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String op = o.optString("op", "");
                if (!"ASR".equals(op) && !"VOICE".equals(op) && !"VOICEGEN".equals(op)) continue;
                if ("ASR".equals(op)) {
                    asr++;
                    String asrOut = o.optString("out", "");
                    if (asrOut.contains("（")) fuzzy++; // 归一化/模糊命中会在 out 里标注方式
                    if (asrOut.startsWith("命中 ") && lastHit.isEmpty()) {
                        String hp = asrOut.substring(3);
                        int cut = hp.indexOf("（");
                        if (cut > 0) hp = hp.substring(0, cut);
                        lastHit = hp;
                        lastHitAt = TimeFmt.clock(o.optLong("ts", System.currentTimeMillis()));
                    }
                }
                if ("VOICE".equals(op)) {
                    voice++;
                    String out = o.optString("out", "");
                    if (out.startsWith("HTTP 2")) ok++;
                    else if (out.contains("未配置 HA")) noHa++;
                    else failed++;
                }
                if (shown >= 5) continue; // v331：明细最多列最近 5 条，多了看不过来
                shown++;
                String t = TimeFmt.clock(o.optLong("ts", System.currentTimeMillis()));
                String in = o.optString("in", "");
                String out = o.optString("out", "");
                // 失败 / 异常 / 冲突 / 没命中，统一加 ⚠，折叠时也能靠结论区看到状态
                boolean bad = out.startsWith("HTTP 4") || out.startsWith("HTTP 5")
                        || out.contains("异常") || out.contains("未配置 HA")
                        || out.contains("CONFLICT") || "候选文本".equals(out)
                        || out.startsWith("⚠");
                sb.append(t).append(" ").append(op).append(bad ? " ⚠ " : "  ")
                        .append("“").append(in).append("” → ").append(out);
                String note = o.optString("note", "");
                if (!TextUtils.isEmpty(note) && !"asr-capture".equals(note)
                        && !"voice-no-ha".equals(note) && !"autogen".equals(note)) {
                    sb.append("   [").append(note).append("]");
                }
                sb.append("\n");
            }
        } catch (Throwable t) {
            sb.append("（读取诊断记录失败：").append(t).append("）\n");
        }

        String verdict;
        int color;
        if (asr == 0) {
            verdict = "✗ 没抓到任何语音文本。八成是 LSPosed 没勾小爱 / 装完没重启小爱 / "
                    + "你喊话时用的不是被 Hook 的那个小爱进程。";
            color = C_WARN;
        } else if (voice == 0) {
            verdict = "⚠ Hook 抓到文本了，但没有命中口令。看下面候选文本，"
                    + "确认喊的话包含口令表里的词（如「除醛仪智能模式」）。";
            color = C_WARN;
        } else if (noHa > 0 && ok == 0) {
            verdict = "✗ 口令命中了，但小爱进程读不到 HA 配置（" + noHa + " 次「未配置 HA」）。"
                    + "本版已修复：VoiceBridge 改为走 Provider 读取 HA 地址。请覆盖安装后，"
                    + "重新覆盖安装后，去底部「更多」点一次「重启作用域」再测（它会把小爱一起停掉）。";
            color = C_WARN;
        } else if (ok > 0) {
            verdict = "✓ 已成功下发 HA " + ok + " 次。若设备没反应，去 HA 看实体状态和 HA 连接设置。";
            color = C_ACCENT;
        } else {
            verdict = "⚠ 命中 " + voice + " 次，但下发都失败（" + failed + " 次）。"
                    + "检查 HA 地址/令牌和 HA 是否可达。";
            color = C_WARN;
        }
        // 只有结论首句带状态色（成功绿/失败红），明细走深色，跟编辑页正文一个层次
        String rest = "\n\n抓到文本 " + asr + " 次 / 命中 " + voice
                + " 次 / 下发成功 " + ok + " 次 / 其中模糊命中 " + fuzzy + " 次\n"
                + (lastHit.isEmpty() ? "" : "最近命中：「" + lastHit + "」（" + lastHitAt + "）\n")
                + (mDiagExpanded
                    ? "\n" + (sb.length() == 0 ? "（暂无语音记录）" : sb.toString())
                    : "\n（点上方「明细」看最近 5 条）");
        String full = verdict + rest;
        SpannableString out = new SpannableString(full);
        out.setSpan(new ForegroundColorSpan(color), 0, verdict.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        out.setSpan(new ForegroundColorSpan(C_TEXT), verdict.length(), out.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        out.setSpan(new StyleSpan(android.graphics.Typeface.BOLD), 0, verdict.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        // ⚠ 单独着色：失败/异常一眼能认出来
        int p = 0;
        while ((p = full.indexOf("⚠", p)) >= 0) {
            out.setSpan(new ForegroundColorSpan(C_WARN), p, p + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            p++;
        }
        tv.setText(out);
    }

    /** 默认指令总表的一行：序号 + 设备名 + 喊的口令 → 执行的口令。 */
    private static final class DefaultLine {
        final String mark;
        final String device;
        final String trigger;
        final String target;

        DefaultLine(String mark, String device, String trigger, String target) {
            this.mark = mark;
            this.device = device;
            this.trigger = trigger;
            this.target = target;
        }
    }

    /**
     * v332：按设备表当前顺序整理默认指令。判归属用 {@link DeviceOrder}（简称/别名都认），
     * 认不出设备的（历史遗留 / 自定义）排末尾，用「·」标记，跟别名总表一个口径。
     */
    private List<DefaultLine> orderedDefaultLines(VoiceRuleStore.Config cfg) {
        List<DefaultLine> out = new ArrayList<>();
        SimConfig devCfg = ConfigRepository.current();
        List<SimDevice> devices = devCfg == null ? new ArrayList<>() : devCfg.devices;
        List<Map.Entry<String, String>> sorted =
                new ArrayList<Map.Entry<String, String>>(cfg.defaults.entrySet());
        Collections.sort(sorted, new java.util.Comparator<Map.Entry<String, String>>() {
            @Override
            public int compare(Map.Entry<String, String> a, Map.Entry<String, String> b) {
                int ia = DeviceOrder.indexOf(a.getKey(), devices, cfg.aliases);
                int ib = DeviceOrder.indexOf(b.getKey(), devices, cfg.aliases);
                if (ia < 0) ia = Integer.MAX_VALUE;
                if (ib < 0) ib = Integer.MAX_VALUE;
                return ia != ib ? ia - ib : a.getKey().compareTo(b.getKey());
            }
        });
        for (Map.Entry<String, String> e : sorted) {
            int idx = DeviceOrder.indexOf(e.getKey(), devices, cfg.aliases);
            String mark;
            String dev;
            if (idx >= 0 && idx < devices.size()) {
                mark = String.valueOf(idx + 1);
                dev = devices.get(idx).name == null ? "" : devices.get(idx).name;
            } else {
                mark = "·";
                dev = "";
            }
            out.add(new DefaultLine(mark, dev, e.getKey(), e.getValue()));
        }
        return out;
    }

    /** 默认指令总表一行：序号绿加粗、设备名灰、喊的口令与执行口令深色。 */
    private TextView defaultRow(DefaultLine line) {
        boolean orphan = "·".equals(line.mark);
        String mark = orphan ? "·" : line.mark + ".";
        String devicePart = line.device.isEmpty() ? "" : line.device + "：";
        String prefix = mark + " " + devicePart + "「" + line.trigger + "」→";
        SpannableString s = new SpannableString(prefix + "「" + line.target + "」");
        int markLen = mark.length();
        s.setSpan(new ForegroundColorSpan(orphan ? C_SUB : C_ACCENT), 0, markLen,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        s.setSpan(new StyleSpan(android.graphics.Typeface.BOLD), 0, markLen,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        int prefixLen = prefix.length();
        s.setSpan(new ForegroundColorSpan(C_SUB), markLen, prefixLen,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        s.setSpan(new ForegroundColorSpan(C_TEXT), prefixLen, s.length(),
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        TextView tv = new TextView(this);
        tv.setText(s);
        Ui.textSize(tv, 13f);
        tv.setLineSpacing(Ui.dp(host, Ui.SPACE_XS), 1.15f);
        tv.setPadding(0, Ui.dp(host, 3), 0, Ui.dp(host, 3));
        return tv;
    }

    /** v331：默认指令卡（喊 A 执行 B），输入栏默认收起，按钮在「编辑/保存」间切换。 */
    private LinearLayout defaultsCard(final VoiceRuleStore.Config cfg) {
        LinearLayout c = card();
        c.addView(text("默认指令（喊 A 执行 B）", 15, true, C_TEXT));
        TextView hint = text("喊 A 执行 B，类似语音训练；可逐台在「编辑设备」维护。每行：喊的口令=执行的口令",
                12, false, C_SUB);
        hint.setPadding(0, Ui.dp(host, Ui.SPACE_SM), 0, Ui.dp(host, Ui.SPACE_S));
        c.addView(hint);

        // v332：按设备表顺序显示（跟别名总表同一个口径），认不出设备的排末尾。
        List<DefaultLine> lines = orderedDefaultLines(cfg);
        if (cfg.defaults.isEmpty()) {
            c.addView(text("还没有默认指令。例：打开除醛仪=除醛仪智能模式", 13, false, C_SUB));
        } else {
            for (DefaultLine line : lines) c.addView(defaultRow(line));
        }

        StringBuilder sb = new StringBuilder();
        for (DefaultLine line : lines) {
            if (sb.length() > 0) sb.append('\n');
            sb.append(line.trigger).append('=').append(line.target);
        }
        final EditText input = new UiInput(this);
        input.setText(sb.toString());
        Ui.textSize(input, 13f);
        input.setTextColor(C_TEXT);
        input.setHintTextColor(C_SUB);
        input.setHint("喊的口令=执行的口令（每行一条）");
        input.setInputType(android.text.InputType.TYPE_CLASS_TEXT
                | android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        input.setSingleLine(false);
        input.setHorizontallyScrolling(false);
        input.setGravity(Gravity.TOP | Gravity.START);
        input.setBackgroundResource(R.drawable.bg_glass_pill_input);
        input.setPadding(Ui.dp(host, 14), Ui.dp(host, Ui.SPACE_L), Ui.dp(host, 14), Ui.dp(host, Ui.SPACE_L));
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ilp.topMargin = Ui.dp(host, Ui.SPACE_SM);
        input.setLayoutParams(ilp);
        input.setVisibility(mDefaultsEditing ? View.VISIBLE : View.GONE);
        c.addView(input);

        final Button go = button(mDefaultsEditing ? "保存默认指令" : "编辑默认指令");
        go.setOnClickListener(v -> {
            if (!mDefaultsEditing) {
                mDefaultsEditing = true;
                input.setVisibility(View.VISIBLE);
                go.setText("保存默认指令");
            } else {
                persistDefaults(input);
            }
        });
        // v640：同样压到 40dp，与「一键补齐缺失口令」一致
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(host, 40));
        lp.topMargin = Ui.dp(host, Ui.SPACE_L);
        go.setLayoutParams(lp);
        c.addView(go);
        return c;
    }

    /** 保存默认指令；目标口令不在表里的给提示，但不阻断保存。 */
    private void persistDefaults(EditText input) {
        Map<String, String> map = new LinkedHashMap<String, String>();
        String raw = input.getText() == null ? "" : input.getText().toString();
        for (String line : raw.split("\\r?\\n")) {
            String s = line.trim();
            if (s.isEmpty() || s.startsWith("#")) continue;
            int eq = s.indexOf('=');
            if (eq <= 0 || eq >= s.length() - 1) continue;
            String a = s.substring(0, eq).trim();
            String b = s.substring(eq + 1).trim();
            if (!a.isEmpty() && !b.isEmpty()) map.put(a, b);
        }
        VoiceRuleStore.Config fresh = VoiceRuleStore.read(this);
        int missing = 0;
        for (String target : map.values()) {
            boolean found = false;
            for (VoiceRuleStore.Rule r : fresh.rules) {
                if (r.valid() && target.equals(r.phrase)) { found = true; break; }
            }
            if (!found) missing++;
        }
        boolean ok = VoiceRuleStore.saveDefaults(this, map);
        mDefaultsEditing = false;
        Toasts.show(this, ok
                        ? "默认指令已保存" + (missing > 0 ? "（" + missing + " 条目标不在口令表里，将不生效）" : "")
                        : Ui.fail(this, R.string.what_save, R.string.fail_not_ready));
        if (ok) render();
    }

    /**
     * 设备别名卡（v201）：显示已配置的「规范词 → 叫法」，并给出编辑入口。
     * 编辑用纯文本，一行一组：{@code 设备名=别名1,别名2}。规范词建议用口令表里的设备族名。
     */
    private LinearLayout aliasCard(final VoiceRuleStore.Config cfg) {
        LinearLayout c = card();
        c.addView(text("设备别名（喊别名也能命中）", 15, true, C_TEXT));
        TextView hint = text("两台以上才建议在这里批量改；单台改别名去「编辑设备」。"
                + "两处写的是同一份 voice.json，改完从别的页面回来就会刷新。", 12, false, C_SUB);
        hint.setPadding(0, Ui.dp(host, Ui.SPACE_SM), 0, Ui.dp(host, Ui.SPACE_S));
        c.addView(hint);

        // 总表顺序 = 当前设备表顺序（首页排序会落库到 cfg.devices，这里直接用它的列表顺序），
        // 每台设备单独一行并带序号；不在设备表里的历史别名统一排到末尾，用「·」标记。
        List<AliasLine> lines = orderedAliasLines(cfg);
        if (lines.isEmpty()) {
            c.addView(text("还没有别名。例：除醛仪=除全仪,空气净化器，喊「打开空气净化器」也能命中。",
                    13, false, C_SUB));
        } else {
            for (AliasLine line : lines) c.addView(aliasRow(line));
        }

        // 预填当前别名为可编辑文本：一行一台设备，顺序与设备表一致，改完直接保存
        StringBuilder sb = new StringBuilder();
        for (AliasLine line : lines) {
            if (sb.length() > 0) sb.append('\n');
            sb.append(line.canon).append('=').append(VoiceRuleGrouping.join(line.vals, ","));
        }
        final EditText input = new UiInput(this);
        input.setText(sb.toString());
        Ui.textSize(input, 13f);
        input.setTextColor(C_TEXT);
        input.setHintTextColor(C_SUB);
        input.setHint("设备名=别名1,别名2（每行一组，顺序同设备表）");
        // 每台设备一行：保险起见显式放开多行，别让软键盘的换行把两台设备并成一组
        input.setInputType(android.text.InputType.TYPE_CLASS_TEXT
                | android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        input.setSingleLine(false);
        input.setHorizontallyScrolling(false);
        input.setGravity(Gravity.TOP | Gravity.START);
        // 全圆角药丸输入框：跟编辑页每一格用同一张底（bg_glass_pill_input），不再是一块方角白框
        input.setBackgroundResource(R.drawable.bg_glass_pill_input);
        input.setPadding(Ui.dp(host, 14), Ui.dp(host, Ui.SPACE_L), Ui.dp(host, 14), Ui.dp(host, Ui.SPACE_L));
        LinearLayout.LayoutParams inputLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        inputLp.topMargin = Ui.dp(host, Ui.SPACE_SM);
        input.setLayoutParams(inputLp);
        input.setVisibility(mAliasEditing ? View.VISIBLE : View.GONE);
        c.addView(input);

        // v331：收起时只显示「编辑别名」，点开后输入栏展开、按钮变「保存别名」
        final Button edit = button(mAliasEditing ? "保存别名" : "编辑别名");
        edit.setOnClickListener(v -> {
            if (!mAliasEditing) {
                mAliasEditing = true;
                input.setVisibility(View.VISIBLE);
                edit.setText("保存别名");
            } else {
                saveAliasesFromInput(input);
            }
        });
        // 别名卡是垂直 LinearLayout：用 MATCH_PARENT 宽度，别用 weight(1f)
        // （weight 参数是给横向按钮栏的，垂直布局里会把按钮压成 0 高度导致看不见）
        // v640：高度压到 40dp，跟「一键补齐缺失口令」「测试匹配」等高
        LinearLayout.LayoutParams editLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(host, 40));
        editLp.topMargin = Ui.dp(host, Ui.SPACE_XL); // 跟输入框拉开，参考卡片内各字段之间的间隔
        edit.setLayoutParams(editLp);
        c.addView(edit);
        return c;
    }

    /** 总表的一行：一台设备 + 它的别名；mark 是设备表序号，「·」表示不在设备表里的历史别名。 */
    private static final class AliasLine {
        final String mark;
        final String canon;
        final List<String> vals;

        AliasLine(String mark, String canon, List<String> vals) {
            this.mark = mark;
            this.canon = canon;
            this.vals = vals;
        }
    }

    /**
     * 按设备表当前顺序整理别名行。首页排序会直接改 cfg.devices 的顺序并落库，
     * 所以这里遍历 devices 的列表顺序，就是用户现在看到的设备表顺序；不在表里的别名排末尾。
     */
    private List<AliasLine> orderedAliasLines(VoiceRuleStore.Config cfg) {
        List<AliasLine> out = new ArrayList<>();
        Set<String> used = new LinkedHashSet<>();
        SimConfig devCfg = ConfigRepository.current();
        List<SimDevice> devices = devCfg == null ? new ArrayList<>() : devCfg.devices;
        int pos = 0;
        for (SimDevice d : devices) {
            if (d == null) continue;
            pos++;
            String name = d.name == null ? "" : d.name.trim();
            if (name.isEmpty()) continue;
            List<String> vals = cfg.aliases.get(name);
            String key = name;
            if (vals == null || vals.isEmpty()) {
                // 兼容 # 前缀：分设备编辑存的是 dev.name，这里两种名字都认
                String plain = SimDevice.plainName(d.name, "");
                if (!plain.isEmpty()) {
                    vals = cfg.aliases.get(plain);
                    key = plain;
                }
            }
            if (vals == null || vals.isEmpty()) continue;
            out.add(new AliasLine(String.valueOf(pos), name, vals));
            used.add(key);
        }
        for (Map.Entry<String, List<String>> e : cfg.aliases.entrySet()) {
            if (!used.contains(e.getKey())) out.add(new AliasLine("·", e.getKey(), e.getValue()));
        }
        return out;
    }

    /** 别名总表的一行：序号绿加粗、设备名灰、别名深色；长别名由 TextView 自然换行。 */
    private TextView aliasRow(AliasLine line) {
        boolean orphan = "·".equals(line.mark);
        String mark = orphan ? "·" : line.mark + ".";
        String prefix = mark + " " + line.canon + "：";
        SpannableString s = new SpannableString(prefix + VoiceRuleGrouping.join(line.vals, "、"));
        s.setSpan(new ForegroundColorSpan(orphan ? C_SUB : C_ACCENT), 0, mark.length(),
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        s.setSpan(new StyleSpan(android.graphics.Typeface.BOLD), 0, mark.length(),
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        s.setSpan(new ForegroundColorSpan(C_SUB), mark.length(), prefix.length(),
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        s.setSpan(new ForegroundColorSpan(C_TEXT), prefix.length(), s.length(),
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        TextView tv = new TextView(this);
        tv.setText(s);
        Ui.textSize(tv, 13f);
        tv.setLineSpacing(Ui.dp(host, Ui.SPACE_XS), 1.15f);
        tv.setPadding(0, Ui.dp(host, 3), 0, Ui.dp(host, 3));
        return tv;
    }

    /** 解析输入框的「设备名=别名1,别名2」文本并保存；保存后重画。 */
    private void saveAliasesFromInput(android.widget.EditText input) {
        String raw = input.getText() == null ? "" : input.getText().toString();
        Map<String, List<String>> aliases = new LinkedHashMap<>();
        for (String line : raw.split("\\r?\\n")) {
            String s = line.trim();
            if (s.isEmpty() || s.startsWith("#")) continue;
            int eq = s.indexOf('=');
            if (eq <= 0) continue;
            String key = s.substring(0, eq).trim();
            String rest = s.substring(eq + 1).trim();
            if (key.isEmpty() || rest.isEmpty()) continue;
            // 中英文逗号、顿号、分号都当分隔符，去重保序
            List<String> vals = AliasUtil.splitAliases(rest);
            if (!vals.isEmpty()) aliases.put(key, vals);
        }
        // 批量保存也做一次跨设备冲突检测，提醒用户（不阻断，批量表本就允许手工维护）
        SimConfig cfg = ConfigRepository.current();
        StringBuilder warn = new StringBuilder();
        for (Map.Entry<String, List<String>> e : aliases.entrySet()) {
            List<AliasUtil.Conflict> cs = AliasUtil.findConflicts(
                    cfg == null ? new ArrayList<>() : cfg.devices, null, e.getKey(), e.getValue(), aliases);
            for (AliasUtil.Conflict c : cs) {
                if (!"本机同名".equals(c.kind) && warn.indexOf(c.detail) < 0) {
                    if (warn.length() > 0) warn.append('\n');
                    warn.append(c.detail);
                }
            }
        }
        if (warn.length() > 0) {
            // v545：与设备编辑页单台保存同一套措辞与结构，免得同一类冲突在两处用两种说法
            Ui.confirm(host, "别名有重复", warn + "\n\n仍按当前内容保存？",
                    "仍然保存", "返回修改", () -> persistAliases(aliases), null);
            return;
        }
        persistAliases(aliases);
    }

    private void persistAliases(Map<String, List<String>> aliases) {
        boolean ok = VoiceRuleStore.saveAliases(this, aliases);
        mAliasEditing = false;
        Toasts.show(this, ok ? "别名已保存，对小爱喊一次试试"
                : Ui.fail(this, R.string.what_save, R.string.fail_not_ready));
        if (ok) render();
    }

    /* ---------- v428：口令表导出 / 导入 ---------- */

    private static final int REQ_EXPORT_VOICE = 8801;
    private static final int REQ_IMPORT_VOICE = 8802;
    private static final int REQ_EXPORT_CSV = 8803;
    private static final int REQ_IMPORT_CSV = 8804;
    private static final int REQ_IMPORT_ALL = 8805;
    private String mPendingVoiceJson;
    private String mPendingVoiceCsv;
    /** 「全部导出」：指令表存完立刻接着弹可读表的保存框，中间不打断。 */
    private boolean mExportBoth = false;
    /** 「全部导入」：一次多选选中的几个文件按顺序排队，每个单独确认，确认后自动走下一个。 */
    private java.util.List<Uri> mImportQueue = null;
    /** 全部导入的进度：成功几个、跳过几个、已经确认到第几份指令表（第 2 份起要提醒会覆盖）。 */
    private int mImportDone = 0;
    private int mImportSkip = 0;
    private int mImportJsonSeq = 0;
    /** 当前这轮是不是「全部导入」；单文件导入失败时不该弹「全部导入完成」那种汇总。 */
    private boolean mImportBatch = false;

    /** 当前生效的 voice.json 原文（root 文件 → Provider → 镜像，和生成器同一套读法）。*/
    /**
     * 现表原文：优先用刚画页面时 {@link VoiceTableCache} 读到的那份，省掉一次
     * 「root 文件 → Provider → 镜像」三跳读盘（v572）。
     */
    private String tableRawOrDefault() {
        VoiceRuleStore.Snapshot snap = VoiceTableCache.peek();
        if (snap != null && snap.raw != null && !snap.raw.trim().isEmpty()) return snap.raw;
        return currentVoiceJson();
    }

    /**
     * v572：写口令表挪到后台。
     *
     * <p>改一条 / 停用 / 删一条，以前在 UI 线程上要过 5 次 IO：读现表、再读一次当撤销快照、
     * 写撤销镜像、写 Provider、写 root 文件 + 镜像。表大了（几百条）能明显顿一下。
     * 现在整串都在 {@code voice-table-write} 线程里，写完回主线程重画。</p>
     */
    private void writeTableAsync(final String json, final String okMsg) {
        final android.content.Context app = host.getApplicationContext();
        Bg.io("voice-table-write", () -> {
            boolean ok;
            try {
                ok = VoiceRuleStore.write(app, json);
                if (ok) VoiceRuleStore.notifyChanged(app);
            } catch (Throwable t) {
                ok = false;
            }
            final boolean done = ok;
            host.runOnUiThread(() -> {
                if (host.isFinishing() || host.isDestroyed()) return;
                if (!done) {
                    Toasts.show(VoiceRulesPage.this, "写不进去：配置通道不可用");
                    return;
                }
                render();
                if (okMsg != null) Toasts.show(VoiceRulesPage.this, okMsg);
            });
        });
    }

    /** v573：三跳读取统一收口到 {@link VoiceRuleStore#rawOrDefault}，这里不再自己写一遍。*/
    private String currentVoiceJson() {
        return VoiceRuleStore.rawOrDefault(this);
    }

    private void startExportVoice() {
        // v568：读 voice.json 走的是「root 文件 → Provider → 镜像」三跳，Provider 那一跳可能阻塞；
        // 以前整段在主线程，规则一多（几百条）点导出就卡一下。现在读和解析都在后台，
        // 只有「弹另存为窗口」必须回主线程。
        Bg.io("voice-json-read", () -> {
            final String json = currentVoiceJson();
            host.runOnUiThread(() -> {
                if (host.isFinishing() || host.isDestroyed()) return;
                if (json == null || json.trim().isEmpty()) {
                    mExportBoth = false;
                    Toasts.show(this, "还没有指令表，先点「生成语音指令表」");
                    return;
                }
                mPendingVoiceJson = json;
                // v535：与可读表导出共用「另存为」窗口逻辑，两处原来逐行重复
                if (!startSafExport(REQ_EXPORT_VOICE, "application/json", ".json")) {
                    mPendingVoiceJson = null;
                    mExportBoth = false;
                }
            });
        });
    }

    /**
     * 导出可读表（CSV）：别人不一定看得懂 voice.json 的 payload 和 2:1 属性键，
     * 这里摊成「喊什么 / 发什么服务 / 打到哪个实体 / 参数 / 是否本地转发」，用 Excel 或 WPS 打开就能逐行核。
     * 带 BOM，中文不乱码。
     */
    private void startExportCsv() {
        // v568：读 voice.json + 摊成 CSV 都是 CPU/IO 活（几百条规则时明显），整体挪后台。
        Bg.io("voice-csv", () -> {
            final String json = currentVoiceJson();
            String csv = null;
            String err = null;
            if (json == null || json.trim().isEmpty()) {
                err = "";
            } else {
                try {
                    csv = buildCsv(json);
                } catch (Throwable t) {
                    err = t.getMessage() == null ? t.toString() : t.getMessage();
                }
            }
            final String fCsv = csv;
            final String fErr = err;
            host.runOnUiThread(() -> {
                if (host.isFinishing() || host.isDestroyed()) return;
                if (fErr != null) {
                    if (fErr.isEmpty()) Toasts.show(this, "还没有指令表，先点「生成语音指令表」");
                    else Toasts.show(this, "生成表格失败：" + fErr);
                    return;
                }
                mPendingVoiceCsv = fCsv;
                if (!startSafExport(REQ_EXPORT_CSV, "text/csv", ".csv")) mPendingVoiceCsv = null;
            });
        });
    }

    /** v535：两个导出共用的「另存为」窗口；返回 false 表示窗口没打开（调用方清掉待写内容）。*/
    private boolean startSafExport(int reqCode, String mime, String ext) {
        Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType(mime);
        i.putExtra(Intent.EXTRA_TITLE, "mijia-voice-rules-"
                + TimeFmt.stamp(System.currentTimeMillis()) + ext);
        try {
            startActivityForResult(i, reqCode);
            return true;
        } catch (Throwable t) {
            Toasts.show(this, "打不开保存窗口：" + t.getMessage());
            return false;
        }
    }

    private String buildCsv(String json) throws Exception {
        return VoiceCsv.build(rowsOf(json));
    }

    /** voice.json 的 rules 摊成可读表的行（payload / localForward 序列化成 JSON 串）。*/
    private static List<VoiceCsv.Row> rowsOf(String json) throws Exception {
        List<VoiceCsv.Row> rows = new ArrayList<VoiceCsv.Row>();
        JSONArray rules = new JSONObject(json).optJSONArray("rules");
        if (rules == null) return rows;
        for (int i = 0; i < rules.length(); i++) {
            JSONObject r = rules.optJSONObject(i);
            if (r == null) continue;
            JSONObject payload = r.optJSONObject("payload");
            JSONObject lf = r.optJSONObject("localForward");
            rows.add(VoiceCsv.Row.of(
                    r.optString("phrase", ""),
                    r.optString("service", ""),
                    r.optString("entityId", ""),
                    payload == null || payload.length() == 0 ? "" : payload.toString(),
                    lf == null || lf.length() == 0 ? "" : lf.toString(),
                    r.optBoolean("enabled", true)));
        }
        return rows;
    }

    /** 可读表的行写回 voice.json：顶层字段（开关、别名、默认指令）一律保留，只换 rules。*/
    private static String applyRows(String oldJson, List<VoiceCsv.Row> rows, int[] bad) throws Exception {
        JSONObject root = oldJson == null || oldJson.trim().isEmpty()
                ? new JSONObject() : new JSONObject(oldJson);
        JSONArray arr = new JSONArray();
        for (VoiceCsv.Row r : rows) {
            if (r == null || r.phrase.trim().isEmpty()) continue;
            JSONObject o = new JSONObject();
            o.put("phrase", r.phrase.trim());
            o.put("service", r.service);
            o.put("entityId", r.entity);
            JSONObject payload;
            if (r.payload.isEmpty() || "null".equals(r.payload)) {
                payload = new JSONObject();
            } else {
                try {
                    payload = new JSONObject(r.payload);
                } catch (Throwable t) {
                    bad[0]++;
                    continue; // 参数不是合法 JSON 的行不写进去，避免生成一条喊出来必崩的口令
                }
            }
            o.put("payload", payload);
            // v569：可读表最后一列「启用」= 0 的，写回时带上 enabled:false（=1 不写，保持表干净）
            if (!r.enabled) o.put("enabled", false);
            if (!r.localForward.isEmpty() && !"null".equals(r.localForward)) {
                try {
                    o.put("localForward", new JSONObject(r.localForward));
                } catch (Throwable t) {
                    bad[0]++;
                    continue;
                }
            }
            arr.put(o);
        }
        root.put("rules", arr);
        return root.toString(2);
    }

    /** 导入可读表：选 CSV 文件，先算差异给人看，确认后才写回。*/
    /** 「全部导出」：先存指令表，存完在 onActivityResult 里自动接着弹可读表，不需要点两次。*/
    private void startExportBoth() {
        // v569：这里原来自己先同步读一遍 voice.json 判空，紧接着 startExportVoice() 又在后台读第二遍。
        // 判空交给 startExportVoice（它已经在后台读、后台判），这页只负责标记「存完接着导可读表」。
        mExportBoth = true;
        startExportVoice();
    }

    /** 「全部导入」：文件选择器允许多选，选几个就按顺序问几次。*/
    private void startImportAll() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        try {
            startActivityForResult(i, REQ_IMPORT_ALL);
        } catch (Throwable t) {
            Toasts.show(this, "打不开文件选择器：" + t.getMessage());
        }
    }

    /** 队列里还有就继续下一个：JSON 走整表覆盖、其余按 CSV 合并，各自弹各自的确认框。*/
    private void runNextImport() {
        if (mImportQueue == null || mImportQueue.isEmpty()) {
            boolean batch = mImportBatch;
            int done = mImportDone;
            int skip = mImportSkip;
            mImportQueue = null;
            mImportDone = 0;
            mImportSkip = 0;
            mImportJsonSeq = 0;
            mImportBatch = false;
            if (batch) {
                Toasts.show(this, "全部导入完成：成功 " + done + " 个"
                        + (skip > 0 ? "，跳过 " + skip + " 个" : ""));
            }
            return;
        }
        final Uri u = mImportQueue.remove(0);
        // v565：读文件挪到后台线程，并加 2MB 上限（以前在主线程一次读完任意大小的文件）
        UiBackend.readImportText(this, u, UiBackend.IMPORT_MAX_BYTES, raw -> {
            if (raw == null || raw.trim().isEmpty()) {
                importSkip("文件是空的");
                return;
            }
            // v451：类型判定抽成纯函数（logic/ImportKind，带单测）。以前是就地 startsWith('{')，
            // 判不出来的一律当 CSV 去逐行比对，报出来的错跟真实原因对不上。
            ImportKind.Kind kind = ImportKind.of(raw);
            if (kind == ImportKind.Kind.VOICE_JSON) {
                confirmImportVoice(raw, this::afterImportOne);
            } else if (kind == ImportKind.Kind.CSV) {
                confirmImportCsv(raw, this::afterImportOne);
            } else {
                importSkip("认不出这个文件：既不是指令表 JSON，也不是带表头的可读表");
            }
        }, () -> importSkip(UiBackend.tooLargeText(UiBackend.IMPORT_MAX_BYTES)));
    }

    /** 这一个处理完了（覆盖导入或按表合并都算），计数后走下一个。*/
    private void afterImportOne() {
        mImportDone++;
        runNextImport();
    }

    /** 这个文件不导入（空文件、格式不对、解析失败）：记一次跳过，提示一句，继续下一个。*/
    private void importSkip(String why) {
        mImportSkip++;
        Toasts.show(this, "跳过：" + why);
        runNextImport();
    }

    /** 用户在确认框里点了取消：明确告诉他后面还有几个没导，而不是让队列静默死掉。*/
    private void abortImportQueue() {
        if (!mImportBatch) return;
        int left = mImportQueue == null ? 0 : mImportQueue.size();
        mImportQueue = null;
        mImportDone = 0;
        mImportSkip = 0;
        mImportJsonSeq = 0;
        mImportBatch = false;
        Toasts.show(this, left > 0 ? "已停止：还有 " + left + " 个文件没导入" : "已停止导入");
    }

    private void startImportCsv() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        try {
            startActivityForResult(i, REQ_IMPORT_CSV);
        } catch (Throwable t) {
            Toasts.show(this, "打不开文件选择器：" + t.getMessage());
        }
    }

    /** CSV 与现表逐条比对，列出新增/修改/删除再决定是否落盘。*/
    private void confirmImportCsv(String raw, final Runnable after) {
        if (raw == null || raw.trim().isEmpty()) {
            importSkip("文件是空的");
            return;
        }
        final List<VoiceCsv.Row> rows = VoiceCsv.parse(raw);
        if (rows.isEmpty()) {
            importSkip("一行口令都没读到：第一列要是「口令」，第二列「服务」，第三列「HA实体」");
            return;
        }
        final String oldJson = currentVoiceJson();
        VoiceCsv.Diff diff;
        int bad = 0;
        int dangling = 0;
        try {
            diff = VoiceCsv.compare(rowsOf(oldJson == null ? "" : oldJson), rows);
            for (VoiceCsv.Row r : rows) {
                if (r.dangling()) dangling++;
                if (!r.payload.isEmpty() && !"null".equals(r.payload)) {
                    try {
                        new JSONObject(r.payload);
                    } catch (Throwable t) {
                        bad++;
                    }
                }
            }
        } catch (Throwable t) {
            importSkip("比对失败：" + t.getMessage());
            return;
        }
        StringBuilder msg = new StringBuilder(VoiceCsv.describe(diff));
        if (bad > 0) {
            msg.append("\n\n有 ").append(bad)
                    .append(" 条「参数」列不是合法 JSON，这些行会被跳过。");
        }
        if (dangling > 0) {
            msg.append("\n\n有 ").append(dangling)
                    .append(" 条既没填服务/实体、也没填本地转发，写进去也喊不出动作。");
        }
        if (diff.isEmpty() && bad == 0 && dangling == 0) {
            Ui.confirm(host, "导入可读表", msg.toString(), "知道了", null,
                    () -> {
                        if (after != null) after.run();
                    }, this::abortImportQueue);
            return;
        }
        msg.append("\n\n导入会整表覆盖当前 ").append(VoiceRuleStore.read(this).rules.size())
                .append(" 条口令（开关、别名、默认指令保留）；导入前自动备份一份到 files/voice.import-backup.json。");
        Ui.confirm(host, "导入可读表", msg.toString(), "应用这版", null,
                () -> doImportCsv(oldJson, rows, after), this::abortImportQueue);
    }

    private void doImportCsv(String oldJson, List<VoiceCsv.Row> rows, final Runnable after) {
        String json;
        int[] bad = new int[1];
        try {
            json = applyRows(oldJson, rows, bad);
        } catch (Throwable t) {
            Toasts.show(this, Ui.fail(this, R.string.what_generate, t.getMessage()));
            return;
        }
        if (!saveImportBackup(oldJson)) {
            warnNoBackup(() -> applyImportCsv(json, rows.size() - bad[0], bad[0], after));
            return;
        }
        applyImportCsv(json, rows.size() - bad[0], bad[0], after);
    }

    private void applyImportCsv(String json, int n, int skipped, final Runnable after) {
        boolean ok = VoiceRuleStore.write(this, json);
        if (!ok) {
            Toasts.show(this, Ui.fail(this, R.string.what_import, R.string.fail_not_ready));
            if (after != null) after.run();
            return;
        }
        VoiceRuleStore.notifyChanged(this);
        render();
        Toasts.show(this, skipped > 0
                ? "已导入 " + n + " 条，跳过 " + skipped + " 条参数写坏的行"
                : "已导入 " + n + " 条口令，喊一句试试");
        if (after != null) after.run();
    }

    /**
     * 导入前留一份给「撤销上次导入」。写失败必须让用户知道 ——
     * 以前这里是 catch(Throwable ignored)，备份没写进去也没人知道，
     * 结果撤销按钮点了才发现文件是空的。
     */
    private boolean saveImportBackup(String old) {
        if (old == null || old.trim().isEmpty()) return true; // 本来就没有表，无需备份
        java.io.File f = new java.io.File(getFilesDir(), "voice.import-backup.json");
        java.io.FileOutputStream fo = null;
        try {
            fo = new java.io.FileOutputStream(f);
            fo.write(old.getBytes("UTF-8"));
            fo.flush();
            return f.length() > 0;
        } catch (Throwable t) {
            return false;
        } finally {
            if (fo != null) {
                try {
                    fo.close();
                } catch (Throwable ignored) {
                }
            }
        }
    }

    private void warnNoBackup(final Runnable go) {
        Ui.confirm(host, "没有留下备份",
                "导入前的备份写不进应用目录（可能是存储满了）。\n\n"
                        + "导入之后「撤销上次导入」会不可用，也没法再回到现在这张表。\n仍要导入吗？",
                "仍然导入", null, go, null);
    }

    private void startImportVoice() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        try {
            startActivityForResult(i, REQ_IMPORT_VOICE);
        } catch (Throwable t) {
            Toasts.show(this, "打不开文件选择器：" + t.getMessage());
        }
    }

    /** 宿主在 onSaveInstanceState 里转发过来：只存「全部导入」的中途队列。*/
    void saveState(Bundle outState) {
        // 队列是「全部导入」的中途状态，进程被回收后不可能再续跑，但至少要能告诉用户还剩几个
        if (mImportQueue != null && !mImportQueue.isEmpty()) {
            ArrayList<String> left = new ArrayList<String>();
            for (Uri u : mImportQueue) left.add(u.toString());
            outState.putStringArrayList("import_queue", left);
        }
    }

    /** 宿主在 onActivityResult 里转发过来（页面自己不持有窗口，拿不到结果）。*/
    void handleActivityResult(int requestCode, int resultCode, Intent data) {
        // 多选导入时 getData() 是空的、文件都在 ClipData 里，所以这里只判 data 本身
        if (resultCode != Activity.RESULT_OK || data == null) {
            if (requestCode == REQ_EXPORT_VOICE) mPendingVoiceJson = null;
            if (requestCode == REQ_EXPORT_CSV) mPendingVoiceCsv = null;
            mExportBoth = false;
            mImportQueue = null;
            return;
        }
        Uri uri = data.getData();
        if (requestCode == REQ_IMPORT_ALL) {
            List<Uri> uris = new ArrayList<Uri>();
            android.content.ClipData cd = data.getClipData();
            if (cd != null) {
                for (int k = 0; k < cd.getItemCount(); k++) {
                    Uri u = cd.getItemAt(k).getUri();
                    if (u != null) uris.add(u);
                }
            } else if (uri != null) {
                uris.add(uri);
            }
            if (uris.isEmpty()) {
                Toasts.show(this, "一个文件都没选");
                return;
            }
            mImportQueue = uris;
            mImportBatch = true;
            mImportDone = 0;
            mImportSkip = 0;
            mImportJsonSeq = 0;
            runNextImport();
            return;
        }
        if (uri == null) return;
        if (requestCode == REQ_EXPORT_VOICE) {
            String json = mPendingVoiceJson;
            mPendingVoiceJson = null;
            if (json == null) return;
            // v567：写文件挪到后台，写完再决定要不要接着导可读表
            UiBackend.writeTextAsync(this, uri, json, ok -> {
                if (mExportBoth) {
                    mExportBoth = false;
                    Toasts.show(this, ok ? "指令表已导出，接着选可读表的保存位置" : "指令表导出失败，跳过可读表");
                    if (ok) startExportCsv();
                } else {
                    Toasts.show(this, ok ? "指令表已导出，可发给别人改"
                            : Ui.fail(this, R.string.what_export, R.string.fail_write));
                }
            });
        } else if (requestCode == REQ_EXPORT_CSV) {
            String csv = mPendingVoiceCsv;
            mPendingVoiceCsv = null;
            if (csv == null) return;
            UiBackend.writeTextAsync(this, uri, csv, ok ->
                    Toasts.show(this, ok ? "可读表已导出，用 Excel/WPS 打开即可"
                            : Ui.fail(this, R.string.what_export, R.string.fail_write)));
        } else if (requestCode == REQ_IMPORT_VOICE) {
            // v565：与批量导入同一条读法（后台 + 上限）
            UiBackend.readImportText(this, uri, UiBackend.IMPORT_MAX_BYTES,
                    raw -> confirmImportVoice(raw, null),
                    () -> Toasts.show(this, UiBackend.tooLargeText(UiBackend.IMPORT_MAX_BYTES)));
        } else if (requestCode == REQ_IMPORT_CSV) {
            UiBackend.readImportText(this, uri, UiBackend.IMPORT_MAX_BYTES,
                    raw -> confirmImportCsv(raw, null),
                    () -> Toasts.show(this, UiBackend.tooLargeText(UiBackend.IMPORT_MAX_BYTES)));
        }
    }

    /** 导入前先校验 + 说清后果，确认后才整表覆盖。*/
    private void confirmImportVoice(String raw, final Runnable after) {
        // 第几份指令表：全部导入时连着选两个 JSON，第二个会整表覆盖第一个，必须说清楚
        final int seq = mImportBatch ? ++mImportJsonSeq : 1;
        if (raw == null || raw.trim().isEmpty()) {
            importSkip("文件是空的");
            return;
        }
        String text = raw.trim();
        int s = text.indexOf('{');
        int e = text.lastIndexOf('}');
        if (s < 0 || e <= s) {
            importSkip("这个文件里没认出 JSON");
            return;
        }
        final String json;
        final int total;
        int bad = 0;
        try {
            JSONObject o = new JSONObject(text.substring(s, e + 1));
            JSONArray arr = o.optJSONArray("rules");
            if (arr == null) {
                importSkip("文件里没有 rules 字段，不像是指令表");
                return;
            }
            total = arr.length();
            for (int i = 0; i < arr.length(); i++) {
                JSONObject r = arr.optJSONObject(i);
                if (r == null || r.optString("phrase", "").trim().isEmpty()) {
                    bad++;
                    continue;
                }
                boolean ha = !r.optString("service", "").trim().isEmpty()
                        && !r.optString("entityId", "").trim().isEmpty();
                JSONObject lf = r.optJSONObject("localForward");
                boolean local = lf != null && !lf.optString("did", "").trim().isEmpty();
                if (!ha && !local) bad++;
            }
            json = o.toString(2);
        } catch (Throwable t) {
            importSkip("JSON 解析失败：" + t.getMessage());
            return;
        }
        int now = VoiceRuleStore.read(this).rules.size();
        StringBuilder msg = new StringBuilder();
        msg.append("共 ").append(total).append(" 条口令");
        if (bad > 0) {
            msg.append("，其中 ").append(bad).append(" 条缺 phrase 或既没有 HA 目标也没有本地转发（会照原样写入，喊不出来）");
        }
        msg.append("。\n\n导入会整表覆盖当前 ").append(now).append(" 条口令；")
                .append("导入前自动备份一份到应用 files/voice.import-backup.json。");
        if (seq > 1) {
            msg.append("\n\n注意：这是本次全部导入的第 ").append(seq)
                    .append(" 份指令表，导入后会把前一份整表覆盖掉。");
        }
        Ui.confirm(host,
                seq > 1 ? "导入指令表（第 " + seq + " 份，会覆盖前一份）" : "导入指令表",
                msg.toString(), "覆盖导入",
                () -> doImportVoice(json, after),
                this::abortImportQueue);
    }

    private void doImportVoice(final String json, final Runnable after) {
        final String old = currentVoiceJson();
        if (!saveImportBackup(old)) {
            warnNoBackup(() -> applyImportVoice(json, after));
            return;
        }
        applyImportVoice(json, after);
    }

    private void applyImportVoice(String json, final Runnable after) {
        boolean ok = VoiceRuleStore.write(this, json);
        Toasts.show(this, ok ? "指令表已导入，喊一句试试" : "导入失败：配置未就绪");
        if (ok) {
            VoiceRuleStore.notifyChanged(this);
            render();
        }
        if (after != null) after.run();
    }

    /** 从生成前留下的备份恢复口令表（files/voice.backup.json）。*/
    private String readFileUtf8(java.io.File f) throws java.io.IOException {
        java.io.FileInputStream in = new java.io.FileInputStream(f);
        try {
            byte[] buf = new byte[(int) f.length()];
            int off = 0;
            int n;
            while (off < buf.length && (n = in.read(buf, off, buf.length - off)) > 0) off += n;
            return new String(buf, 0, off, "UTF-8");
        } finally {
            in.close();
        }
    }

    /** v569：供「更多 → 导出中心」直接调用，省得用户再在语音页里找一次导出按钮。*/
    void exportFromCenter() {
        pickExportFormat();
    }

    /** v637：更多页「导入 → 语音指令表」。*/
    void importFromCenter() {
        pickImportFormat();
    }

    /** v637：更多页「恢复备份 → 语音指令表」。*/
    void rollbackFromCenter() {
        pickRollback();
    }

    private void pickExportFormat() {
        Ui.list(this, "导出", new String[]{
                "指令表（voice.json，可再导入回来）",
                "可读表（CSV，Excel 直接打开）",
                "全部（两个都导：先存指令表，接着存可读表）"
        }, (d, w) -> {
            if (w == 0) startExportVoice();
            else if (w == 1) startExportCsv();
            else startExportBoth();
        });
    }

    private void pickImportFormat() {
        Ui.list(this, "导入", new String[]{
                "指令表（voice.json / JSON）",
                "可读表（CSV）",
                "全部（一次选多个文件，按顺序逐个导入）"
        }, (d, w) -> {
            if (w == 0) startImportVoice();
            else if (w == 1) startImportCsv();
            else startImportAll();
        });
    }

    /**
     * 回退到备份：「生成前」和「导入前」两份备份来源不同，但动作都是整表覆盖，
     * 所以合成一个入口按时间/条数列出来，用户按时间点挑就行。
     */
    private void pickRollback() {
        java.io.File gen = new java.io.File(getFilesDir(), "voice.backup.json");
        java.io.File imp = new java.io.File(getFilesDir(), "voice.import-backup.json");
        java.io.File[] cands = {gen, imp};
        String[] kinds = {"生成前", "导入前"};
        List<java.io.File> files = new ArrayList<java.io.File>();
        List<String> labels = new ArrayList<String>();
        for (int i = 0; i < cands.length; i++) {
            java.io.File f = cands[i];
            if (!f.isFile() || f.length() == 0) continue;
            int n = countRules(f);
            String time = fmtTime(f.lastModified());
            files.add(f);
            labels.add(kinds[i] + " · " + time + " · " + (n < 0 ? "?" : n) + " 条");
        }
        // v531：先给「撤销上一次改动」一行——改单条、删一条、切开关也算，不必非得有备份文件。
        final boolean hasUndo = VoiceRuleStore.hasUndo(this);
        if (hasUndo) {
            files.add(0, null);
            labels.add(0, "撤销上一次改动 · " + fmtTime(VoiceRuleStore.undoStamp(this)));
        }
        if (files.isEmpty()) {
            Toasts.show(this, "还没有备份：生成或导入时会自动留一份");
            return;
        }
        Ui.list(this, "回退到备份（当前 " + VoiceRuleStore.read(this).rules.size() + " 条）",
                labels.toArray(new String[0]), (d, w) -> {
                    if (files.get(w) == null) undoLastChange();
                    else confirmRestoreFile(files.get(w), labels.get(w));
                });
    }

    /** 撤销上一次整表写入：改一条口令、删一条、切总开关都走这条路。*/
    private void undoLastChange() {
        int now = VoiceRuleStore.read(this).rules.size();
        String label = fmtTime(VoiceRuleStore.undoStamp(this));
        Ui.confirm(host, "撤销上一次改动",
                "回到 " + label + " 之前那张表（当前 " + now + " 条）。"
                        + "\n\n只留一步：撤销之后这次改动本身也会一起没了，没法再退回现在这张。",
                "撤销", () -> {
                    boolean ok = VoiceRuleStore.undoLast(this);
                    Toasts.show(this, ok ? "已撤销到 " + label + " 之前"
                    : Ui.fail(this, R.string.what_undo, "没有可回退的快照，或配置还没载入完"));
                    render();
                });
    }

    private int countRules(java.io.File f) {
        try {
            JSONArray arr = new JSONObject(readFileUtf8(f)).optJSONArray("rules");
            return arr == null ? 0 : arr.length();
        } catch (Throwable t) {
            return -1;
        }
    }

    private String fmtTime(long ms) {
        return TimeFmt.shortDateTime(ms);
    }

    private void confirmRestoreFile(final java.io.File f, final String label) {
        final String json;
        int n;
        try {
            json = readFileUtf8(f);
            JSONArray arr = new JSONObject(json).optJSONArray("rules");
            n = arr == null ? 0 : arr.length();
        } catch (Throwable t) {
            Toasts.show(this, "备份文件坏了，没法恢复");
            return;
        }
        Ui.confirm(host, "回退到：" + label,
                "会把当前 " + VoiceRuleStore.read(this).rules.size()
                        + " 条整表覆盖成这份备份的 " + n + " 条。\n\n"
                        + "这份之后手工改过的口令会丢，但当前内容会先被备份一次。",
                "回退", null, () -> doRestoreBackup(json, label), null);
    }

    /** v545：确认后整表回退（原样保留备份写入、提示与刷新，只是从对话框回调里搬出来）。*/
    private void doRestoreBackup(String json, String label) {
        boolean ok = VoiceRuleStore.write(this, json);
        Toasts.show(this, ok ? "已回退：" + label
                : Ui.fail(this, R.string.what_rollback, R.string.fail_not_ready));
        if (ok) {
            VoiceRuleStore.notifyChanged(this);
            render();
        }
    }

    private void regenerate() {
        regenerate(false);
    }

    /**
     * @param merge true = 补齐模式，保留现有口令只追加新的；false = 整表重新生成
     */
    private void regenerate(final boolean merge) {
        Toasts.show(this, merge ? "正在补齐，请稍候…" : "正在生成，请稍候…");
        Bg.io("voice-view-gen", () -> {
            final int[] n = {-2};
            final List<String> notes = new ArrayList<String>();
            try {
                n[0] = VoiceAutoGen.generateAndInstall(this, notes, merge);
            } catch (Throwable t) {
                // 以前这里吞掉异常，n 保持初始值 -2，界面就会说「生成失败：没有设备配置」，
                // 把真正的崩溃掩盖成一句误导的原因。用 -3 单独区分。
                n[0] = -3;
                android.util.Log.w("VoiceRules", "口令生成异常", t);
            }
            final int count = n[0];
            mUi.post(() -> {
                String msg = count > 0
                        ? (merge ? "已补齐，共 " + count + " 条口令" : "已生成 " + count + " 条口令")
                        : (count == -1 ? Ui.fail(this, R.string.what_generate, R.string.fail_not_ready)
                        : count == -3 ? Ui.fail(this, R.string.what_generate, "内部错误，详见日志")
                        : Ui.fail(this, R.string.what_generate, "没有设备配置"));
                StringBuilder conflicts = new StringBuilder();
                StringBuilder fixedUp = new StringBuilder();
                StringBuilder selfNote = new StringBuilder();
                for (String note : notes) {
                    if (note == null) continue;
                    StringBuilder box;
                    if (note.startsWith("⚠ 口令冲突")) {
                        box = conflicts;
                    } else if (note.startsWith("已自动区分口令") || note.startsWith("…另有")) {
                        box = fixedUp;
                    } else if (note.startsWith("⚠ 自检")) {
                        box = selfNote;
                    } else {
                        continue;
                    }
                    if (box.length() > 0) box.append('\n');
                    box.append(note);
                }
                // v428：三类提示合成一个弹窗（以前是 if/else，只弹得出一种）
                StringBuilder extra = new StringBuilder();
                if (selfNote.length() > 0) {
                    extra.append(selfNote).append("\n\n");
                }
                if (conflicts.length() > 0) {
                    extra.append("以下冲突口令会被拦下、不执行：\n").append(conflicts).append("\n\n");
                }
                if (fixedUp.length() > 0) {
                    extra.append("已自动区分重名口令：\n").append(fixedUp).append("\n\n");
                }
                if (extra.length() > 0) {
                    Ui.info(host, conflicts.length() > 0 ? "生成完成，有口令需要处理" : "生成完成",
                            msg + "\n\n" + extra
                                    + "想改说法：在「已注入设备 → 编辑设备」里加别名，"
                                    + "或在上面的「默认指令」里做改派；改完用「试一句」复测。");
                } else {
                    Toasts.show(this, msg);
                }
                render();
            });
        });
    }

    // ---------- UI 辅助 ----------

    /** 字段行：标签灰、值深色。跟编辑页「型号 / 接入类型」那类字段一个观感。 */
    private TextView kv(String k, String v) {
        return kv(k, v, 14);
    }

    private TextView kv(String k, String v, int sp) {
        SpannableString s = new SpannableString(k + "：" + v);
        int colon = k.length() + 1;
        s.setSpan(new ForegroundColorSpan(C_SUB), 0, colon, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        s.setSpan(new ForegroundColorSpan(C_TEXT), colon, s.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        TextView tv = new TextView(this);
        tv.setText(s);
        Ui.textSize(tv, sp);
        tv.setLineSpacing(Ui.dp(host, Ui.SPACE_XS), 1.15f);
        tv.setPadding(0, Ui.dp(host, 3), 0, Ui.dp(host, 3));
        return tv;
    }

    private String sourceName(String source) {
        if (Consts.SOURCE_ROOT.equals(source)) return "root 文件";
        if (Consts.SOURCE_PROVIDER.equals(source)) return "模块配置（Provider）";
        if (Consts.SOURCE_MIRROR.equals(source)) return "进程镜像";
        return "无";
    }

    /**
     * 状态卡里的「HA 连接」。
     *
     * <p>v543：以前只看配置里有没有填地址，地址填错、HA 掉线照样显示「已配置」——
     * 和设置面板的健康度、体检页的实测三处结论可能互相打脸。现在读调用流水里的
     * 健康条目（{@link HaHealth}），地址 + 同步结果一起给，没跑过同步就明说「未知」。</p>
     */
    /**
     * 状态卡「HA 连接」的落位：先填地址部分，健康度等流水回来再补。
     *
     * <p>v571：原来整行由 {@code haStatus()} 同步算，其中最贵的一步是读整份调用流水，
     * 而这行挂在 render 里 —— 页面上任何一次点按都会重画、都会在主线程跨进程读一遍日志。
     * 现在地址部分（配置 + 老 ha.json 兜底，都是本地小文件）当场算，
     * 流水走 {@link CallLogCache}：2 秒内命中就直接显示，否则先写「读取中…」。</p>
     */
    private void fillHaStatus(final TextView row) {
        final String where = haWhere();
        if (where == null) {
            row.setText(composeHaStatus("未配置（口令能命中但无法下发）", row));
            return;
        }
        String hit = CallLogCache.peek();
        if (hit != null) {
            row.setText(composeHaStatus(haStatusLine(where, hit), row));
            return;
        }
        row.setText(composeHaStatus(where + " · " + getString(R.string.msg_loading), row));
        CallLogCache.load(this, raw -> {
            if (host.isFinishing() || host.isDestroyed()) return;
            if (row.getParent() == null) return;
            row.setText(composeHaStatus(haStatusLine(where, raw), row));
        });
    }

    /** 地址来源：填了地址就报地址，否则报老用户手动 push 的 ha.json，都没有就是 null。*/
    private String haWhere() {
        try {
            SimConfig cfg = ConfigRepository.current();
            String base = cfg == null ? null : cfg.haBaseUrl;
            // v638：这一行是要被截图发出去的诊断文本，地址只留网段，后两段打码
            if (!TextUtils.isEmpty(base)) return Ui.maskIp(base);
            // 兜底：老用户手动 push 的 ha.json（小文件，同步读一次不心疼）
            return TextUtils.isEmpty(ConfigChannel.rootFile("ha.json")) ? null : "ha.json";
        } catch (Throwable t) {
            return null;
        }
    }

    private String haStatusLine(String where, String rawLog) {
        try {
            HaHealth.Status st = HaHealth.read(System.currentTimeMillis(), rawLog);
            return where + " · " + HaHealth.describe(st);
        } catch (Throwable t) {
            return where + " · 未知";
        }
    }

    /**
     * 把「键：值」两段字色贴回去。kv() 建行时用了两段 ForegroundColorSpan，
     * 直接 setText 会把颜色一起抹掉，所以这里按同样的分段重建一次。
     */
    private SpannableString composeHaStatus(String value, TextView row) {
        SpannableString s = new SpannableString("HA 连接：" + value);
        int colon = "HA 连接".length() + 1;
        s.setSpan(new ForegroundColorSpan(C_SUB), 0, colon, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        s.setSpan(new ForegroundColorSpan(C_TEXT), colon, s.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        return s;
    }

    private LinearLayout card() {
        return Ui.card(this);
    }

    private TextView section(String title) {
        TextView tv = text(title, 15, true, C_SUB);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = Ui.dp(host, Ui.SPACE_M);
        lp.bottomMargin = Ui.dp(host, Ui.SPACE_SM);
        tv.setLayoutParams(lp);
        return tv;
    }

    private TextView text(String s, int sp, boolean bold, int color) {
        return Ui.text(this, s, sp, bold, color);
    }

    /** 药丸按钮：跟编辑页保存/取消/选房间同一套玻璃皮肤。手动设背景与字色，避免不同机型 defStyle 差异。 */
    /** 药丸按钮：统一由 {@link Ui#pillButton} 构建（v532）。*/
    private Button button(String s) {
        return Ui.pillButton(this, s);
    }

    private LinearLayout.LayoutParams weight(float w) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, w);
        lp.rightMargin = Ui.dp(host, Ui.SPACE_SM);
        return lp;
    }

}

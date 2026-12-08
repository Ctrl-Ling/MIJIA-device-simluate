/*
 * Author: WorkBuddy
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-08 20:15:00 +08:00
 */
package com.mijia.devicesim.ui;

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
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;

import com.mijia.devicesim.R;
import com.mijia.devicesim.core.ConfigChannel;
import com.mijia.devicesim.core.ConfigRepository;
import com.mijia.devicesim.core.Consts;
import com.mijia.devicesim.core.SimConfig;
import com.mijia.devicesim.core.SimDevice;
import com.mijia.devicesim.voice.AliasUtil;
import com.mijia.devicesim.voice.DeviceOrder;
import com.mijia.devicesim.voice.VoiceAutoGen;
import com.mijia.devicesim.voice.VoiceCsv;
import com.mijia.devicesim.voice.VoiceMatcher;
import com.mijia.devicesim.voice.VoiceRuleStore;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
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
 */
public class VoiceRulesActivity extends AppCompatActivity {

    // 统一走模块液态玻璃色板：跟编辑页/详情页同一套 ink/accent，不再各页一套灰白。
    private int C_TEXT;   // ink
    private int C_SUB;    // ink_muted
    private int C_ACCENT; // accent_deep
    private int C_WARN;   // call_set

    /** 房间词：出现在口令开头时抽出来放到「房间：」行，主体归一为设备族。*/
    private static final String[] ROOM_WORDS = {
            "主卧", "次卧", "客厅", "书房", "厨房", "阳台", "卫生间",
            "儿童房", "卧室", "餐厅", "主卫", "次卫"
    };
    /** 扫地机/按钮类动作词，用于把动作口令拆成「设备 + 动作」。*/
    private static final String[] ACTION_WORDS = {
            "开始清扫", "停止清扫", "暂停清扫", "回充", "定位", "清扫", "暂停", "继续"
    };
    /** 常见「XX模式」用词，用于把模式口令拆成「设备 + 模式」。*/
    private static final String[] MODE_WORDS = {
            "智能", "睡眠", "母婴", "强力", "标准", "静音", "自动", "强效净化", "除甲醛", "净化"
    };
    /** 允许抽成卡标题后缀的共同词尾。*/
    private static final String[] ALLOWED_SUFFIX = {"模式", "档位", "档", "级"};

    private LinearLayout mList;
    /** 底部浮条；从别的 tab 回来时确保它是露出来的。*/
    private BottomTabs tabs;
    /** 整页滚动内容：跨页切进来时只让它做位移动画，浮条留在原地。*/
    private View pageContent;
    private TextView mDiagText;
    /** v331：状态卡 / 诊断明细 / 别名与默认指令输入框，默认都收起。 */
    private boolean mStatusExpanded = false;
    private boolean mDiagExpanded = false;
    /** v428：口令对照区搜索过滤（卡片不重建，只改可见性，避免输入时丢焦点）。*/
    private String mFilter = "";
    private final List<View> mFilterViews = new ArrayList<View>();
    private final List<String> mFilterTexts = new ArrayList<String>();
    private TextView mFilterCount;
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

    @Override
    protected void onResume() {
        super.onResume();
        if (tabs != null) tabs.show(); // 从别的 tab 回来先让浮条露出来
        render(); // 回到页面就重画，喊话后切回来能看到最新记录
        mUi.postDelayed(mDiagPoll, 1500L); // 停留在本页时每 1.5s 刷新诊断区
    }

    /**
     * 复用已有实例从别的 tab 切回来：窗口零动画，这里补内容滑入 + 胶囊位移。
     * 放到下一帧再做，避开 onResume 里的 render()，否则边重建卡片边滑。
     */
    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (intent == null || tabs == null) return;
        final int fromTab = intent.getIntExtra(BottomTabs.EXTRA_FROM_TAB, -1);
        if (fromTab < 0 || fromTab == BottomTabs.TAB_VOICE) return;
        tabs.selectFrom(fromTab, BottomTabs.TAB_VOICE);
        if (pageContent != null) {
            pageContent.post(() -> BottomTabs.slideIn(pageContent, fromTab, BottomTabs.TAB_VOICE));
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        mUi.removeCallbacks(mDiagPoll); // 离开页面停掉轮询，别空转
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setTitle("语音指令表");

        // 与模块其余页面共用同一套色板（见 colors.xml）
        C_TEXT = ContextCompat.getColor(this, R.color.ink);
        C_SUB = ContextCompat.getColor(this, R.color.ink_muted);
        C_ACCENT = ContextCompat.getColor(this, R.color.accent_deep);
        C_WARN = ContextCompat.getColor(this, R.color.call_set);

        ScrollView sv = new ScrollView(this);
        sv.setBackgroundResource(R.drawable.bg_liquid);
        mList = new LinearLayout(this);
        mList.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(14);
        // 底部多留一截：最后几张卡能滚到浮条上方，不被浮条压住
        mList.setPadding(pad, pad, pad, dp(88));
        mList.setLayoutParams(new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        sv.addView(mList);

        // v475：语音指令表也带同一条底部浮条，点其它 tab 按 REORDER_TO_FRONT 回去
        // v480：内容再包一层 TabSwipeLayout，左右滑切相邻 tab，浮条不跟着动
        android.widget.FrameLayout wrap = new android.widget.FrameLayout(this);
        TabSwipeLayout swipe = new TabSwipeLayout(this);
        swipe.addView(sv, new android.widget.FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        swipe.setListener(new TabSwipeLayout.Listener() {
            @Override
            public void onSwipeLeft() {
                BottomTabs.switchTo(VoiceRulesActivity.this,
                        BottomTabs.TAB_VOICE, BottomTabs.TAB_MORE);
            }

            @Override
            public void onSwipeRight() {
                BottomTabs.switchTo(VoiceRulesActivity.this,
                        BottomTabs.TAB_VOICE, BottomTabs.TAB_LIBRARY);
            }
        });
        wrap.addView(swipe, new android.widget.FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        View dock = LayoutInflater.from(this).inflate(R.layout.view_bottom_tabs, wrap, false);
        android.widget.FrameLayout.LayoutParams dlp = new android.widget.FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(BottomTabs.DOCK_HEIGHT_DP), Gravity.BOTTOM);
        dlp.leftMargin = dlp.rightMargin = dp(14);
        dlp.bottomMargin = dp(8);
        wrap.addView(dock, dlp);
        setContentView(wrap);
        BottomTabs tabs = BottomTabs.attach(this, dock, BottomTabs.TAB_VOICE);
        this.tabs = tabs;
        this.pageContent = sv;
        tabs.bindHideOnScroll(sv);
        // v481：从别的 tab 切进来时，内容滑入 + 胶囊从来源项滑过来（窗口本身零动画）
        int fromTab = getIntent() == null ? -1
                : getIntent().getIntExtra(BottomTabs.EXTRA_FROM_TAB, -1);
        if (fromTab >= 0 && fromTab != BottomTabs.TAB_VOICE) {
            tabs.selectFrom(fromTab, BottomTabs.TAB_VOICE);
            BottomTabs.slideIn(sv, fromTab, BottomTabs.TAB_VOICE);
        }

        ArrayList<String> leftQ = savedInstanceState == null ? null
                : savedInstanceState.getStringArrayList("import_queue");
        if (leftQ != null && !leftQ.isEmpty()) {
            final int leftN = leftQ.size();
            mList.post(() -> Toasts.show(this, "上次的「全部导入」被中断，还有 " + leftN
                    + " 个文件没处理，请重新导入"));
        }
        // 渲染交给 onResume 统一做（它紧跟 onCreate 之后调用），避免画两遍
    }

    /** 重新读取并渲染（口令表可能在「生成」或喊话后变化）。*/
    private void render() {
        mList.removeAllViews();
        mFilterViews.clear();
        mFilterTexts.clear();

        buildActionBar();
        VoiceRuleStore.Config cfg = VoiceRuleStore.read(this);
        buildStatusCard(cfg);
        mList.addView(aliasCard(cfg));
        mList.addView(defaultsCard(cfg));
        mList.addView(probeCard(cfg));
        buildDiagnosisCard();
        buildEffectSection(cfg);
    }

    /** 顶部操作栏：刷新 / 生成，以及导出 / 导入 / 回退到备份（v448 从 9 颗压到 5 颗）。*/
    private void buildActionBar() {
        // ---- 顶部：操作栏 ----
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        Button btnRefresh = button("刷新");
        btnRefresh.setOnClickListener(v -> {
            render();
            Toasts.show(this, "已刷新");
        });
        Button btnGen = button("生成语音指令表");
        btnGen.setOnClickListener(v -> pickGenerateMode());
        bar.addView(btnRefresh, weight(1f));
        bar.addView(btnGen, weight(1f));
        LinearLayout.LayoutParams barLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        barLp.bottomMargin = dp(10);
        bar.setLayoutParams(barLp);
        mList.addView(bar);

        // v448：按钮从 9 颗压到 5 颗。
        //  - 补齐缺失口令并进「生成」：同一件事的两种模式，点开再选；
        //  - 四种导出/导入收成「导出」「导入」两颗，点开选格式；
        //  - 恢复上一版 / 撤销上次导入 收成「回退到备份」：两者来源不同但动作一样，
        //    合并后按「生成前 / 导入前 + 时间 + 条数」列出来让用户挑，不用自己记哪个是哪个。
        LinearLayout ioBar = new LinearLayout(this);
        ioBar.setOrientation(LinearLayout.HORIZONTAL);
        Button btnExport = button("导出");
        btnExport.setOnClickListener(v -> pickExportFormat());
        Button btnImport = button("导入");
        btnImport.setOnClickListener(v -> pickImportFormat());
        Button btnRollback = button("回退到备份");
        btnRollback.setOnClickListener(v -> pickRollback());
        ioBar.addView(btnExport, weight(1f));
        ioBar.addView(btnImport, weight(1f));
        ioBar.addView(btnRollback, weight(1f));
        LinearLayout.LayoutParams ioLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ioLp.bottomMargin = dp(10);
        ioBar.setLayoutParams(ioLp);
        mList.addView(ioBar);
    }

    /** 状态卡：默认折叠，三角在卡片最右侧（v332）。*/
    private void buildStatusCard(VoiceRuleStore.Config cfg) {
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
        statusBody.addView(kv("启用", cfg.enabled ? "是" : "否"));
        statusBody.addView(kv("口令条数", String.valueOf(cfg.rules.size())));
        statusBody.addView(kv("配置来源", sourceName(cfg.source)));
        statusBody.addView(kv("模糊匹配", "开（同音错字 / 倒装 / 中文数字；开关与数字严格区分）"));
        statusBody.addView(kv("HA 连接", haStatus()));
        statusBody.addView(kv("自定义别名", cfg.aliases.isEmpty() ? "无"
                : cfg.aliases.size() + " 组设备"));
        statusBody.addView(kv("默认指令", cfg.defaults.isEmpty() ? "无"
                : cfg.defaults.size() + " 条"));
        statusBody.addView(kv("文件", Consts.ROOT_DIR + "/voice.json", 12));
        card.addView(statusBody);
        mList.addView(card);
    }

    /** 实测诊断：明细默认折叠，展开也只列最近 5 条（v331）。*/
    private void buildDiagnosisCard() {
        // ---- 实测诊断：v331 明细默认折叠，展开也只列最近 5 条 ----
        mList.addView(section("实测诊断（喊话后看这里）"));
        LinearLayout diag = card();
        final TextView diagToggle = text(mDiagExpanded ? "明细（最近5条）▴" : "明细（最近5条）▾",
                13, true, C_ACCENT);
        diagToggle.setOnClickListener(v -> {
            mDiagExpanded = !mDiagExpanded;
            diagToggle.setText(mDiagExpanded ? "明细（最近5条）▴" : "明细（最近5条）▾");
            if (mDiagText != null) fillDiagnosis(mDiagText);
        });
        diag.addView(diagToggle);
        mDiagText = text("", 14, false, C_TEXT);
        mDiagText.setLineSpacing(dp(2), 1.15f);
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
        Map<String, Group> groups = new LinkedHashMap<>();
        List<VoiceRuleStore.Rule> others = new ArrayList<>();
        // v428：空调按「家庭 + 房间」合并，需要知道每条口令属于哪台设备
        final SimConfig devCfg0 = ConfigRepository.current();
        final List<SimDevice> devices0 = devCfg0 == null ? new ArrayList<SimDevice>() : devCfg0.devices;
        for (VoiceRuleStore.Rule r : cfg.rules) {
            if (!r.valid()) continue;
            Group g = classify(r, devices0, cfg.aliases);
            if (g == null) {
                others.add(r);
                continue;
            }
            Group exist = groups.get(g.key());
            if (exist == null) {
                groups.put(g.key(), g);
            } else {
                exist.merge(g);
            }
        }

        mList.addView(section("口令 → 效果对照（" + cfg.rules.size() + " 条口令，"
                + "合并为 " + (groups.size() + others.size()) + " 张卡）"));
        TextView cmpHint = text("按设备表顺序。改说法用上面的「默认指令」或「设备别名」；模糊匹配兜同音错字和倒装。",
                12, false, C_SUB);
        cmpHint.setPadding(0, 0, 0, dp(8));
        mList.addView(cmpHint);

        // v428：口令上百条时翻找很累。搜索只切卡片可见性，不重建列表，
        // 所以输入时不会丢焦点，也不会把整页重画一遍。
        LinearLayout searchBar = new LinearLayout(this);
        searchBar.setOrientation(LinearLayout.HORIZONTAL);
        searchBar.setGravity(Gravity.CENTER_VERTICAL);
        EditText search = new EditText(this);
        search.setSingleLine(true);
        search.setTextSize(13);
        search.setTextColor(C_TEXT);
        search.setHintTextColor(C_SUB);
        search.setHint("搜口令 / 房间 / 设备名");
        search.setBackgroundResource(R.drawable.bg_glass_pill);
        search.setPadding(dp(12), dp(6), dp(12), dp(6));
        search.setText(mFilter);
        mFilterCount = text("", 12, false, C_SUB);
        searchBar.addView(search, weight(1f));
        searchBar.addView(mFilterCount);
        LinearLayout.LayoutParams searchLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        searchLp.bottomMargin = dp(8);
        searchBar.setLayoutParams(searchLp);
        mList.addView(searchBar);
        search.addTextChangedListener(new android.text.TextWatcher() {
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
        if (cfg.rules.isEmpty()) {
            LinearLayout empty = card();
            empty.addView(text("还没有口令表，点上方「生成语音指令表」。", 14, false, C_WARN));
            mList.addView(empty);
        } else {
            // v332：卡片按设备表顺序显示，认不出设备的（历史口令）排末尾。
            final SimConfig devCfg = ConfigRepository.current();
            final List<SimDevice> devices = devCfg == null ? new ArrayList<>() : devCfg.devices;
            List<Group> sortedGroups = new ArrayList<Group>(groups.values());
            Collections.sort(sortedGroups, new java.util.Comparator<Group>() {
                @Override
                public int compare(Group a, Group b) {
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
            for (Group g : sortedGroups) {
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
        if (mFilterCount != null) {
            mFilterCount.setText(q.isEmpty() ? "" : shown + " / " + mFilterViews.size());
        }
    }

    // ---------------- v199：通用分组引擎 ----------------

    /** 一条规则的归并结果。key 相同则合成一张卡。*/
    private static final class Group {
        String kind;    // TEMP / CLIMATE_MODE / POWER / GEAR / MODE / ACTION / OTHER
        String subject; // 归一后的设备族，如「空调」「油烟机」「扫地机」「除醛仪」
        String suffix;  // 卡标题里 XX 后面的词尾：度 / 档 / 模式 / 空
        String samplePhrase;
        VoiceRuleStore.Rule sample;
        final LinkedHashSet<String> variants = new LinkedHashSet<>();
        final LinkedHashSet<String> rooms = new LinkedHashSet<>();
        final LinkedHashSet<String> entities = new LinkedHashSet<>();
        // v428：同类设备按「家庭 + 房间」汇总，一台设备的各种操作都列在同一张卡里
        final LinkedHashSet<String> temps = new LinkedHashSet<>();
        final LinkedHashSet<String> climateModes = new LinkedHashSet<>();
        final LinkedHashSet<String> fans = new LinkedHashSet<>();
        final LinkedHashSet<String> gears = new LinkedHashSet<>();
        final LinkedHashSet<String> switchModes = new LinkedHashSet<>();
        final LinkedHashSet<String> actions = new LinkedHashSet<>();
        final LinkedHashSet<String> prefixes = new LinkedHashSet<>();
        /** 组内全部口令原文，供搜索过滤用。*/
        final List<String> phrases = new ArrayList<String>();
        boolean powerOn;
        boolean powerOff;
        String homeKey = "";
        /** 设备类型：空调 / 油烟机 / 空气净化器……同类型同房间才并成一张卡。*/
        String family = "";
        /** gears 那一行的标签：档位 / 数值。*/
        String gearLabel = "档位";
        int ruleCount;

        String key() {
            if ("DEVICE".equals(kind)) {
                String room = rooms.isEmpty() ? "" : rooms.iterator().next();
                return kind + "|" + homeKey + "|" + room + "|" + family;
            }
            return kind + "|" + subject;
        }

        /** 搜索用的可匹配文本：设备类型 + 设备名 + 房间 + 全部口令。*/
        String searchText() {
            StringBuilder b = new StringBuilder();
            b.append(family).append(' ');
            for (String s : prefixes) b.append(s).append(' ');
            for (String s : rooms) b.append(s).append(' ');
            for (String s : phrases) b.append(s).append(' ');
            return b.toString();
        }

        void add(VoiceRuleStore.Rule r, String variant) {
            if (r.phrase != null) phrases.add(r.phrase);
            if (sample == null) {
                sample = r;
                samplePhrase = r.phrase;
            }
            if (!TextUtils.isEmpty(variant)) variants.add(variant);
            if (!TextUtils.isEmpty(r.entityId)) entities.add(r.entityId);
            ruleCount++;
        }

        void merge(Group other) {
            variants.addAll(other.variants);
            rooms.addAll(other.rooms);
            temps.addAll(other.temps);
            climateModes.addAll(other.climateModes);
            fans.addAll(other.fans);
            gears.addAll(other.gears);
            switchModes.addAll(other.switchModes);
            actions.addAll(other.actions);
            prefixes.addAll(other.prefixes);
            powerOn = powerOn || other.powerOn;
            powerOff = powerOff || other.powerOff;
            if (family.isEmpty()) family = other.family;
            entities.addAll(other.entities);
            if (suffix == null || suffix.isEmpty()) suffix = other.suffix;
            ruleCount += other.ruleCount;
        }
    }

    /**
     * 把一条规则归类到某个设备族 + 操作类型，并抽出可变部分（温度/档位/模式/房间）。
     * 识别不出来就返回 null，交给 ruleCard 单条展示。
     */
    private Group classify(VoiceRuleStore.Rule r, List<SimDevice> devices,
                           Map<String, List<String>> aliases) {
        String svc = r.service == null ? "" : r.service.trim();
        String ph = r.phrase == null ? "" : r.phrase.trim();
        if (ph.isEmpty()) return null;
        SimDevice dev = deviceOf(ph, devices, aliases);
        String prefix;

        // 1) 温度
        if ("climate.set_temperature".equals(svc)) {
            Integer v = tempValue(r);
            prefix = ph.replaceAll("[0-9０-９]+\\s*度$", "").trim();
            Group g = deviceGroup(r, dev, prefix, "空调");
            g.suffix = "度";
            if (v != null) g.temps.add(String.valueOf(v));
            g.add(r, v == null ? null : String.valueOf(v));
            return g;
        }

        // 2) 空调模式
        if ("climate.set_hvac_mode".equals(svc)) {
            Object m = r.payload == null ? null : r.payload.opt("hvac_mode");
            if (m == null && r.payload != null) m = r.payload.opt("mode");
            String cn = modeCn(m == null ? "" : String.valueOf(m));
            prefix = stripWord(ph, cn);
            Group g = deviceGroup(r, dev, prefix, "空调");
            g.climateModes.add(cn);
            g.add(r, cn);
            return g;
        }

        // 3) 空调风速
        if ("climate.set_fan_mode".equals(svc)) {
            String v = gearVariant(r);
            if (!TextUtils.isEmpty(v)) {
                prefix = stripWord(ph, v);
                if (prefix.endsWith("风速")) prefix = prefix.substring(0, prefix.length() - 2).trim();
                Group g = deviceGroup(r, dev, prefix, "空调");
                g.fans.add(v);
                g.add(r, v);
                return g;
            }
        }

        // 4) 档位 / 风速百分比 / 数值
        if ("select.select_option".equals(svc) || "vacuum.set_fan_speed".equals(svc)
                || "fan.set_speed".equals(svc) || "fan.set_percentage".equals(svc)
                || "number.set_value".equals(svc)) {
            String v = gearVariant(r);
            if (!TextUtils.isEmpty(v)) {
                prefix = stripWord(ph, v);
                Group g = deviceGroup(r, dev, prefix, "");
                g.gears.add(v);
                g.gearLabel = "number.set_value".equals(svc) ? "数值" : "档位";
                g.suffix = commonSuffix(g.gears);
                g.add(r, v);
                return g;
            }
        }

        // 5) 模式开关（智能 / 睡眠 / 母婴…）
        if (ph.endsWith("模式") && (svc.endsWith(".turn_on") || svc.endsWith(".turn_off"))) {
            String mode = modeWordBefore("模式", ph);
            if (!TextUtils.isEmpty(mode)) {
                prefix = stripWord(ph, mode + "模式");
                Group g = deviceGroup(r, dev, prefix, "");
                g.switchModes.add(mode);
                g.add(r, mode);
                return g;
            }
        }

        // 6) 电源开关
        String power = powerWord(ph);
        boolean on = svc.endsWith(".turn_on");
        boolean off = svc.endsWith(".turn_off");
        if ((on || off) && !TextUtils.isEmpty(power)) {
            prefix = ph.substring(power.length()).trim();
            Group g = deviceGroup(r, dev, prefix, "");
            if (on) g.powerOn = true;
            if (off) g.powerOff = true;
            g.add(r, on ? "开" : "关");
            return g;
        }

        // 7) 动作类（扫地机 / 按钮）
        if (svc.startsWith("vacuum.") || "button.press".equals(svc)) {
            String act = actionWord(ph);
            if (!TextUtils.isEmpty(act)) {
                prefix = stripWord(ph, act);
                Group g = deviceGroup(r, dev, prefix, "");
                g.actions.add(act);
                g.add(r, act);
                return g;
            }
        }

        return null; // 认不出来就单条展示，绝不硬凑
    }

    /** 渲染合并卡：一张卡 = 一个房间里的同类型设备，所有操作分行列出。*/
    private LinearLayout groupCard(Group g) {
        LinearLayout c = card();
        String prefixText = join(g.prefixes, " / ");
        if (g.prefixes.size() > 2) {
            prefixText = join(new ArrayList<String>(g.prefixes).subList(0, 2), " / ")
                    + " 等 " + g.prefixes.size() + " 台";
        }
        String title;
        switch (g.kind) {
            case "DEVICE":
                title = "喊「" + (TextUtils.isEmpty(prefixText) ? g.family : prefixText) + " …」";
                break;
            case "TEMP":
                title = "喊「" + g.subject + " XX 度」";
                break;
            case "CLIMATE_MODE":
                title = "喊「" + g.subject + " XX」";
                break;
            default:
                title = "喊「" + g.samplePhrase + "」";
                break;
        }
        c.addView(text(title, 15, true, C_ACCENT));

        if ("DEVICE".equals(g.kind)) {
            if (!g.temps.isEmpty()) c.addView(text("  → 温度 " + join(g.temps, " / ") + " 度", 14, false, C_TEXT));
            if (!g.climateModes.isEmpty()) c.addView(text("  → 运行模式 " + join(g.climateModes, " / "), 14, false, C_TEXT));
            if (!g.fans.isEmpty()) c.addView(text("  → 风速 " + join(g.fans, " / "), 14, false, C_TEXT));
            if (!g.gears.isEmpty()) {
                String joined = join(g.gears, " / ");
                // 值本身已带词尾（弱档/强档）就不再补一次
                String tail = TextUtils.isEmpty(g.suffix) || joined.contains(g.suffix) ? "" : " " + g.suffix;
                c.addView(text("  → " + g.gearLabel + " " + joined + tail, 14, false, C_TEXT));
            }
            if (!g.switchModes.isEmpty()) c.addView(text("  → 模式开关 " + join(g.switchModes, " / ") + " 模式", 14, false, C_TEXT));
            if (!g.actions.isEmpty()) c.addView(text("  → " + join(g.actions, " / "), 14, false, C_TEXT));
            if (g.powerOn || g.powerOff) {
                c.addView(text("  → 开关 " + (g.powerOn && g.powerOff ? "打开 / 关闭" : (g.powerOn ? "打开" : "关闭")),
                        14, false, C_TEXT));
            }
            StringBuilder f = new StringBuilder("  共 " + g.ruleCount + " 条口令");
            if (!g.rooms.isEmpty()) f.append("　房间：").append(join(g.rooms, " / "));
            if (g.prefixes.size() > 1) f.append("　设备：").append(join(g.prefixes, " / "));
            f.append("　实体 ").append(g.entities.size()).append(" 个");
            c.addView(text(f.toString(), 12, false, C_SUB));
            return c;
        }

        String suffix = TextUtils.isEmpty(g.suffix) ? commonSuffix(g.variants) : g.suffix;
        String vals = join(stripSuffix(g.variants, suffix), " / ");
        String effect;
        switch (g.kind) {
            case "TEMP":
                effect = "空调设到 " + vals + " 度（说哪个温度就设哪个）";
                break;
            case "CLIMATE_MODE":
                effect = "空调模式设为 " + vals + "（说哪个模式就设哪个）";
                break;
            default:
                effect = g.sample == null ? "" : describe(g.sample);
                break;
        }
        c.addView(text("  → " + effect, 14, false, C_TEXT));

        StringBuilder foot = new StringBuilder("  共 " + g.variants.size()
                + " 种变化 / " + g.ruleCount + " 条口令");
        if (!g.rooms.isEmpty()) foot.append("　房间：").append(join(g.rooms, " / "));
        if (g.entities.size() == 1) {
            foot.append("　实体：").append(g.entities.iterator().next());
        } else {
            foot.append("　实体 ").append(g.entities.size()).append(" 个");
        }
        c.addView(text(foot.toString(), 12, false, C_SUB));
        return c;
    }

    /** 这条口令属于哪台设备；认不出来返回 null。*/
    private SimDevice deviceOf(String phrase, List<SimDevice> devices, Map<String, List<String>> aliases) {
        int i = DeviceOrder.indexOf(phrase, devices, aliases);
        return i >= 0 && devices != null && i < devices.size() ? devices.get(i) : null;
    }

    /**
     * v428：合并卡的最小单位是「家庭 + 房间 + 设备类型」。
     * 一个房间里同类型的几台设备（挂机 + 中央空调、两台除醛仪…）并成一张卡。
     */
    private Group deviceGroup(VoiceRuleStore.Rule r, SimDevice dev, String prefix, String familyHint) {
        Group g = new Group();
        g.kind = "DEVICE";
        String room = dev == null || dev.roomName == null ? "" : dev.roomName.trim();
        if (room.isEmpty()) {
            String ph = r.phrase == null ? "" : r.phrase;
            for (String w : ROOM_WORDS) {
                if (ph.contains(w)) { room = w; break; }
            }
        }
        if (!room.isEmpty()) g.rooms.add(room);
        g.homeKey = dev == null || dev.homeId == null ? "" : dev.homeId;
        g.family = familyOf(dev, prefix, familyHint);
        g.subject = g.family;
        if (!TextUtils.isEmpty(prefix)) g.prefixes.add(prefix);
        return g;
    }

    /** 设备类型：优先按型号判，型号认不出来再用名字里剩下的词。*/
    private String familyOf(SimDevice dev, String prefix, String hint) {
        if (dev != null && dev.model != null) {
            String m = dev.model.toLowerCase(Locale.ROOT);
            if (m.contains("airc")) return "空调";
            if (m.contains("airp")) return "空气净化器";
            if (m.contains("hood")) return "油烟机";
            if (m.contains("airer")) return "晾衣架";
            if (m.contains("lock")) return "门锁";
            if (m.contains("speaker")) return "音箱";
            if (m.contains("car")) return "汽车";
            if (m.contains("vacuum") || m.contains("robot")) return "扫地机";
            if (m.contains("light")) return "灯";
            if (m.contains("switch") || m.contains("plug")) return "开关";
        }
        if (!TextUtils.isEmpty(hint)) return hint;
        String t = prefix == null ? "" : prefix;
        for (String w : ROOM_WORDS) t = t.replace(w, "");
        return t.isEmpty() ? "其它" : t;
    }

    /** 去掉房间前缀，把房间记到 rooms，主体归一为设备族。*/
    private String normalizeRoom(String subject, Set<String> rooms) {
        String s = subject == null ? "" : subject.trim();
        for (String room : ROOM_WORDS) {
            if (s.startsWith(room) && s.length() > room.length()) {
                rooms.add(room);
                return s.substring(room.length()).trim();
            }
        }
        return s;
    }

    /** 把词从口令尾部剥掉，剩下设备名。剥不掉就原样返回。*/
    private String stripWord(String phrase, String word) {
        if (TextUtils.isEmpty(word)) return phrase;
        String p = phrase.trim();
        return p.endsWith(word) ? p.substring(0, p.length() - word.length()).trim() : p;
    }

    /** 从「除醛仪智能模式」里取「智能」：优先已知词表，兜底取「模式」前两字。*/
    private String modeWordBefore(String suffix, String phrase) {
        String core = phrase.trim();
        if (core.endsWith(suffix)) {
            core = core.substring(0, core.length() - suffix.length()).trim();
        }
        for (int i = MODE_WORDS.length - 1; i >= 0; i--) {
            String w = MODE_WORDS[i];
            if (core.endsWith(w)) return w;
        }
        return core.length() >= 2 ? core.substring(core.length() - 2) : core;
    }

    /** 取口令开头的电源词（打开/关闭/开启/关掉）。*/
    private String powerWord(String phrase) {
        String[] words = {"打开", "关闭", "开启", "关掉"};
        for (String w : words) if (phrase.startsWith(w)) return w;
        return "";
    }

    /** 取口令尾部的动作词。长词优先，避免「清扫」抢在「开始清扫」前。*/
    private String actionWord(String phrase) {
        String[] words = ACTION_WORDS;
        // ACTION_WORDS 已按长词在前排列
        for (String w : words) if (phrase.endsWith(w)) return w;
        return "";
    }

    /** 从 payload 里取档位值，英文风速翻成中文。*/
    private String gearVariant(VoiceRuleStore.Rule r) {
        try {
            JSONObject p = r.payload;
            if (p == null) return "";
            Object o = null;
            String[] keys = {"option", "fan_mode", "fan_speed", "speed", "percentage", "value"};
            for (String k : keys) {
                if (p.has(k)) { o = p.opt(k); break; }
            }
            if (o == null) return "";
            String v = String.valueOf(o).trim();
            switch (v) {
                case "quiet": return "静音";
                case "normal": return "标准";
                case "max":
                case "max_plus": return "强力";
                case "low": return "低速";
                case "medium": return "中速";
                case "high": return "高速";
                case "auto": return "自动";
                default: return v;
            }
        } catch (Throwable ignored) {
            return "";
        }
    }

    /** 若所有取值共用同一个安全词尾，卡标题里只写一次 XX 词尾。*/
    private String commonSuffix(Set<String> variants) {
        for (String cand : ALLOWED_SUFFIX) {
            boolean all = !variants.isEmpty();
            for (String v : variants) {
                if (v == null || !v.endsWith(cand)) { all = false; break; }
            }
            if (all) return cand;
        }
        return "";
    }

    private List<String> stripSuffix(Set<String> variants, String suffix) {
        List<String> out = new ArrayList<>();
        for (String v : variants) {
            if (v == null) continue;
            if (!TextUtils.isEmpty(suffix) && v.endsWith(suffix) && v.length() > suffix.length()) {
                out.add(v.substring(0, v.length() - suffix.length()));
            } else {
                out.add(v);
            }
        }
        Collections.sort(out);
        return out;
    }

    private String join(Set<String> set, String sep) {
        StringBuilder sb = new StringBuilder();
        for (String s : set) {
            if (TextUtils.isEmpty(s)) continue;
            if (sb.length() > 0) sb.append(sep);
            sb.append(s);
        }
        return sb.toString();
    }

    private String join(List<String> list, String sep) {
        StringBuilder sb = new StringBuilder();
        for (String s : list) {
            if (TextUtils.isEmpty(s)) continue;
            if (sb.length() > 0) sb.append(sep);
            sb.append(s);
        }
        return sb.toString();
    }

    /** 从规则 payload 取温度值。*/
    private Integer tempValue(VoiceRuleStore.Rule r) {
        try {
            Object t = r.payload.opt("temperature");
            if (t == null) t = r.payload.opt("temp");
            if (t instanceof Number) return ((Number) t).intValue();
            if (t != null) return Integer.valueOf(String.valueOf(t));
        } catch (Throwable ignored) {
        }
        return null;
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
                return "空调模式设为 " + modeCn(String.valueOf(m));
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

    private String modeCn(String m) {
        if (m == null) return "?";
        switch (m) {
            case "cool": return "制冷";
            case "heat": return "制热";
            case "dry": return "除湿";
            case "fan_only": return "送风";
            case "auto": return "自动";
            case "off": return "关机";
            case "on": return "开机";
            default: return m;
        }
    }

    /** v330：本地试一句，直接调 VoiceMatcher 看会命中哪条，不触发 HA / 真设备。 */
    private LinearLayout probeCard(final VoiceRuleStore.Config cfg) {
        LinearLayout c = card();
        c.addView(text("试一句（本地自测，不会下发）", 15, true, C_TEXT));
        TextView hint = text("本地试匹配，不会真的下发。", 12, false, C_SUB);
        hint.setPadding(0, dp(6), 0, dp(4));
        c.addView(hint);

        final EditText input = new EditText(this);
        input.setTextSize(13);
        input.setTextColor(C_TEXT);
        input.setHintTextColor(C_SUB);
        input.setHint("例如：打开除醛仪 / 除醛仪打开 / 主卧空调26度");
        input.setBackgroundResource(R.drawable.bg_glass_pill_input);
        input.setPadding(dp(14), dp(10), dp(14), dp(10));
        LinearLayout.LayoutParams inputLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        // v336：输入框、测试按钮统一内缩 2dp，避免药丸描边贴着卡片内边距看着不齐。
        inputLp.leftMargin = dp(2);
        inputLp.rightMargin = dp(2);
        input.setLayoutParams(inputLp);
        c.addView(input);

        Button go = button("测试匹配");
        LinearLayout.LayoutParams goLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        goLp.leftMargin = dp(2);
        goLp.rightMargin = dp(2);
        goLp.topMargin = dp(10);
        // v337：卡片上下内边距都由 card() 统一给 14dp，不再额外垫底部高度。
        go.setLayoutParams(goLp);
        c.addView(go);

        final TextView result = text("", 13, false, C_TEXT);
        result.setLineSpacing(dp(2), 1.15f);
        // 未测试时结果区隐藏，卡片下边距与顶部标题一样是 14dp；出结果后再显示。
        result.setVisibility(View.GONE);
        LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rp.topMargin = dp(6);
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

    /** 读实测调用流水，过滤语音相关记录，给出诊断结论。*/
    private void fillDiagnosis(TextView tv) {
        StringBuilder sb = new StringBuilder();
        int asr = 0, voice = 0, ok = 0, noHa = 0, failed = 0, fuzzy = 0;
        String lastHit = "", lastHitAt = "";
        try {
            String raw = ConfigChannel.readCallLog(this);
            JSONArray arr = new JSONArray(TextUtils.isEmpty(raw) ? "[]" : raw);
            SimpleDateFormat fmt = new SimpleDateFormat("HH:mm:ss", Locale.getDefault());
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
                        lastHitAt = fmt.format(new Date(o.optLong("ts", System.currentTimeMillis())));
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
                String t = fmt.format(new Date(o.optLong("ts", System.currentTimeMillis())));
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
                    + "去底部「更多」点一次「重启小爱」再测。";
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
        tv.setTextSize(13);
        tv.setLineSpacing(dp(2), 1.15f);
        tv.setPadding(0, dp(3), 0, dp(3));
        return tv;
    }

    /** v331：默认指令卡（喊 A 执行 B），输入栏默认收起，按钮在「编辑/保存」间切换。 */
    private LinearLayout defaultsCard(final VoiceRuleStore.Config cfg) {
        LinearLayout c = card();
        c.addView(text("默认指令（喊 A 执行 B）", 15, true, C_TEXT));
        TextView hint = text("喊 A 执行 B，类似语音训练；可逐台在「编辑设备」维护。每行：喊的口令=执行的口令",
                12, false, C_SUB);
        hint.setPadding(0, dp(6), 0, dp(4));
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
        final EditText input = new EditText(this);
        input.setText(sb.toString());
        input.setTextSize(13);
        input.setTextColor(C_TEXT);
        input.setHintTextColor(C_SUB);
        input.setHint("喊的口令=执行的口令（每行一条）");
        input.setInputType(android.text.InputType.TYPE_CLASS_TEXT
                | android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        input.setSingleLine(false);
        input.setHorizontallyScrolling(false);
        input.setGravity(Gravity.TOP | Gravity.START);
        input.setBackgroundResource(R.drawable.bg_glass_pill_input);
        input.setPadding(dp(14), dp(10), dp(14), dp(10));
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ilp.topMargin = dp(6);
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
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(10);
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
                        : "保存失败（配置未就绪）");
        if (ok) render();
    }

    /**
     * 设备别名卡（v201）：显示已配置的「规范词 → 叫法」，并给出编辑入口。
     * 编辑用纯文本，一行一组：{@code 设备名=别名1,别名2}。规范词建议用口令表里的设备族名。
     */
    private LinearLayout aliasCard(final VoiceRuleStore.Config cfg) {
        LinearLayout c = card();
        c.addView(text("设备别名（喊别名也能命中）", 15, true, C_TEXT));
        TextView hint = text("建议逐台在「编辑设备」设置；此处按设备表顺序批量编辑。", 12, false, C_SUB);
        hint.setPadding(0, dp(6), 0, dp(4));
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
            sb.append(line.canon).append('=').append(join(line.vals, ","));
        }
        final EditText input = new EditText(this);
        input.setText(sb.toString());
        input.setTextSize(13);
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
        input.setPadding(dp(14), dp(10), dp(14), dp(10));
        LinearLayout.LayoutParams inputLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        inputLp.topMargin = dp(6);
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
        LinearLayout.LayoutParams editLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        editLp.topMargin = dp(12); // 跟输入框拉开，参考卡片内各字段之间的间隔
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
        SpannableString s = new SpannableString(prefix + join(line.vals, "、"));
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
        tv.setTextSize(13);
        tv.setLineSpacing(dp(2), 1.15f);
        tv.setPadding(0, dp(3), 0, dp(3));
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
            new androidx.appcompat.app.AlertDialog.Builder(this)
                    .setTitle("别名有重复")
                    .setMessage(warn.toString() + "\n\n仍按当前内容保存？")
                    .setPositiveButton("保存", (d, w) -> persistAliases(aliases))
                    .setNegativeButton("返回修改", null)
                    .show();
            return;
        }
        persistAliases(aliases);
    }

    private void persistAliases(Map<String, List<String>> aliases) {
        boolean ok = VoiceRuleStore.saveAliases(this, aliases);
        mAliasEditing = false;
        Toasts.show(this, ok ? "别名已保存，对小爱喊一次试试" : "保存失败（配置未就绪）");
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
    private String currentVoiceJson() {
        String json = ConfigChannel.rootFile(VoiceRuleStore.FILE_VOICE);
        if (json == null || json.trim().isEmpty()) {
            json = ConfigChannel.providerGet(this, VoiceRuleStore.CALL_GET_VOICE, null);
        }
        if (json == null || json.trim().isEmpty()) {
            json = ConfigChannel.mirrorRead(this, VoiceRuleStore.MIRROR_VOICE);
        }
        return json;
    }

    private void startExportVoice() {
        String json = currentVoiceJson();
        if (json == null || json.trim().isEmpty()) {
            Toasts.show(this, "还没有指令表，先点「生成语音指令表」");
            return;
        }
        mPendingVoiceJson = json;
        Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("application/json");
        i.putExtra(Intent.EXTRA_TITLE, "mijia-voice-rules-"
                + new SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(new Date()) + ".json");
        try {
            startActivityForResult(i, REQ_EXPORT_VOICE);
        } catch (Throwable t) {
            mPendingVoiceJson = null;
            Toasts.show(this, "打不开保存窗口：" + t.getMessage());
        }
    }

    /**
     * 导出可读表（CSV）：别人不一定看得懂 voice.json 的 payload 和 2:1 属性键，
     * 这里摊成「喊什么 / 发什么服务 / 打到哪个实体 / 参数 / 是否本地转发」，用 Excel 或 WPS 打开就能逐行核。
     * 带 BOM，中文不乱码。
     */
    private void startExportCsv() {
        String json = currentVoiceJson();
        if (json == null || json.trim().isEmpty()) {
            Toasts.show(this, "还没有指令表，先点「生成语音指令表」");
            return;
        }
        String csv;
        try {
            csv = buildCsv(json);
        } catch (Throwable t) {
            Toasts.show(this, "生成表格失败：" + t.getMessage());
            return;
        }
        mPendingVoiceCsv = csv;
        Intent i = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("text/csv");
        i.putExtra(Intent.EXTRA_TITLE, "mijia-voice-rules-"
                + new SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(new Date()) + ".csv");
        try {
            startActivityForResult(i, REQ_EXPORT_CSV);
        } catch (Throwable t) {
            mPendingVoiceCsv = null;
            Toasts.show(this, "打不开保存窗口：" + t.getMessage());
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
                    lf == null || lf.length() == 0 ? "" : lf.toString()));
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
        String json = currentVoiceJson();
        if (json == null || json.trim().isEmpty()) {
            Toasts.show(this, "还没有指令表，先点「生成语音指令表」");
            return;
        }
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
        Uri u = mImportQueue.remove(0);
        String raw = UiBackend.readText(this, u);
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
            new androidx.appcompat.app.AlertDialog.Builder(this)
                    .setTitle("导入可读表")
                    .setMessage(msg.toString())
                    .setPositiveButton("知道了", (d, w) -> {
                        if (after != null) after.run();
                    })
                    .setNegativeButton(android.R.string.cancel, (d, w) -> abortImportQueue())
                    .show();
            return;
        }
        msg.append("\n\n导入会整表覆盖当前 ").append(VoiceRuleStore.read(this).rules.size())
                .append(" 条口令（开关、别名、默认指令保留）；导入前自动备份一份到 files/voice.import-backup.json。");
        new androidx.appcompat.app.AlertDialog.Builder(this)
                .setTitle("导入可读表")
                .setMessage(msg.toString())
                .setPositiveButton("应用这版", (d, w) -> doImportCsv(oldJson, rows, after))
                .setNegativeButton(android.R.string.cancel, (d, w) -> abortImportQueue())
                .show();
    }

    private void doImportCsv(String oldJson, List<VoiceCsv.Row> rows, final Runnable after) {
        String json;
        int[] bad = new int[1];
        try {
            json = applyRows(oldJson, rows, bad);
        } catch (Throwable t) {
            Toasts.show(this, "生成配置失败：" + t.getMessage());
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
            Toasts.show(this, "导入失败：配置未就绪");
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
        new androidx.appcompat.app.AlertDialog.Builder(this)
                .setTitle("没有留下备份")
                .setMessage("导入前的备份写不进应用目录（可能是存储满了）。\n\n"
                        + "导入之后「撤销上次导入」会不可用，也没法再回到现在这张表。\n仍要导入吗？")
                .setPositiveButton("仍然导入", (d, w) -> go.run())
                .setNegativeButton(android.R.string.cancel, null)
                .show();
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

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        // 队列是「全部导入」的中途状态，进程被回收后不可能再续跑，但至少要能告诉用户还剩几个
        if (mImportQueue != null && !mImportQueue.isEmpty()) {
            ArrayList<String> left = new ArrayList<String>();
            for (Uri u : mImportQueue) left.add(u.toString());
            outState.putStringArrayList("import_queue", left);
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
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
            boolean ok = UiBackend.writeText(this, uri, json);
            if (mExportBoth) {
                mExportBoth = false;
                Toasts.show(this, ok ? "指令表已导出，接着选可读表的保存位置" : "指令表导出失败，跳过可读表");
                if (ok) startExportCsv();
            } else {
                Toasts.show(this, ok ? "指令表已导出，可发给别人改" : "导出失败：写不进这个位置");
            }
        } else if (requestCode == REQ_EXPORT_CSV) {
            String csv = mPendingVoiceCsv;
            mPendingVoiceCsv = null;
            if (csv == null) return;
            boolean ok = UiBackend.writeText(this, uri, csv);
            Toasts.show(this, ok ? "可读表已导出，用 Excel/WPS 打开即可" : "导出失败：写不进这个位置");
        } else if (requestCode == REQ_IMPORT_VOICE) {
            confirmImportVoice(UiBackend.readText(this, uri), null);
        } else if (requestCode == REQ_IMPORT_CSV) {
            confirmImportCsv(UiBackend.readText(this, uri), null);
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
        new androidx.appcompat.app.AlertDialog.Builder(this)
                .setTitle(seq > 1 ? "导入指令表（第 " + seq + " 份，会覆盖前一份）" : "导入指令表")
                .setMessage(msg.toString())
                .setPositiveButton("覆盖导入", (d, w) -> doImportVoice(json, after))
                .setNegativeButton(android.R.string.cancel, (d, w) -> abortImportQueue())
                .show();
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

    /** 生成按钮现在承载两种模式：整表重生成 / 只补缺失。*/
    private void pickGenerateMode() {
        int cur = VoiceRuleStore.read(this).rules.size();
        new androidx.appcompat.app.AlertDialog.Builder(this)
                .setTitle("生成语音指令表（当前 " + cur + " 条）")
                // v473：补齐是安全且常用的那个动作，放第一；整表覆盖会重写全部口令，挪到第二
                .setItems(new String[]{
                        "只补齐缺失口令（保留现有，只追加新设备的）",
                        "重新生成（整表覆盖，生成前自动备份）"
                }, (d, w) -> regenerate(w == 0))
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void pickExportFormat() {
        new androidx.appcompat.app.AlertDialog.Builder(this)
                .setTitle("导出")
                .setItems(new String[]{
                        "指令表（voice.json，可再导入回来）",
                        "可读表（CSV，Excel 直接打开）",
                        "全部（两个都导：先存指令表，接着存可读表）"
                }, (d, w) -> {
                    if (w == 0) startExportVoice();
                    else if (w == 1) startExportCsv();
                    else startExportBoth();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void pickImportFormat() {
        new androidx.appcompat.app.AlertDialog.Builder(this)
                .setTitle("导入")
                .setItems(new String[]{
                        "指令表（voice.json / JSON）",
                        "可读表（CSV）",
                        "全部（一次选多个文件，按顺序逐个导入）"
                }, (d, w) -> {
                    if (w == 0) startImportVoice();
                    else if (w == 1) startImportCsv();
                    else startImportAll();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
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
        if (files.isEmpty()) {
            Toasts.show(this, "还没有备份：生成或导入时会自动留一份");
            return;
        }
        new androidx.appcompat.app.AlertDialog.Builder(this)
                .setTitle("回退到备份（当前 " + VoiceRuleStore.read(this).rules.size() + " 条）")
                .setItems(labels.toArray(new String[0]), (d, w) -> confirmRestoreFile(files.get(w), labels.get(w)))
                .setNegativeButton(android.R.string.cancel, null)
                .show();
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
        return new SimpleDateFormat("MM-dd HH:mm", Locale.ROOT).format(new Date(ms));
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
        new androidx.appcompat.app.AlertDialog.Builder(this)
                .setTitle("回退到：" + label)
                .setMessage("会把当前 " + VoiceRuleStore.read(this).rules.size()
                        + " 条整表覆盖成这份备份的 " + n + " 条。\n\n"
                        + "这份之后手工改过的口令会丢，但当前内容会先被备份一次。")
                .setPositiveButton("回退", (d, w) -> {
                    boolean ok = VoiceRuleStore.write(this, json);
                    Toasts.show(this, ok ? "已回退：" + label : "回退失败：配置未就绪");
                    if (ok) {
                        VoiceRuleStore.notifyChanged(this);
                        render();
                    }
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void regenerate() {
        regenerate(false);
    }

    /**
     * @param merge true = 补齐模式，保留现有口令只追加新的；false = 整表重新生成
     */
    private void regenerate(final boolean merge) {
        Toasts.show(this, merge ? "正在补齐，请稍候…" : "正在生成，请稍候…");
        new Thread(() -> {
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
                        : (count == -1 ? "生成失败：配置未就绪"
                        : count == -3 ? "生成失败：内部错误，详见日志"
                        : "生成失败：没有设备配置");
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
                    new androidx.appcompat.app.AlertDialog.Builder(this)
                            .setTitle(conflicts.length() > 0 ? "生成完成，有口令需要处理" : "生成完成")
                            .setMessage(msg + "\n\n" + extra
                                    + "想改说法：在「已注入设备 → 编辑设备」里加别名，"
                                    + "或在上面的「默认指令」里做改派；改完用「试一句」复测。")
                            .setPositiveButton("知道了", null)
                            .show();
                } else {
                    Toasts.show(this, msg);
                }
                render();
            });
        }, "voice-view-gen").start();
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
        tv.setTextSize(sp);
        tv.setLineSpacing(dp(2), 1.15f);
        tv.setPadding(0, dp(3), 0, dp(3));
        return tv;
    }

    private String sourceName(String source) {
        if (Consts.SOURCE_ROOT.equals(source)) return "root 文件";
        if (Consts.SOURCE_PROVIDER.equals(source)) return "模块配置（Provider）";
        if (Consts.SOURCE_MIRROR.equals(source)) return "进程镜像";
        return "无";
    }

    private String haStatus() {
        try {
            SimConfig cfg = ConfigRepository.current();
            String base = cfg == null ? null : cfg.haBaseUrl;
            if (!TextUtils.isEmpty(base)) return "已配置 " + base;
            // 兜底：老用户手动 push 的 ha.json
            String file = ConfigChannel.rootFile("ha.json");
            if (!TextUtils.isEmpty(file)) return "已配置（ha.json）";
            return "未配置（口令能命中但无法下发）";
        } catch (Throwable t) {
            return "未知";
        }
    }

    private LinearLayout card() {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        // 跟设备编辑页表单卡用同一张底：bg_glass_card_faint（更透，能透出背景色斑）
        c.setBackgroundResource(R.drawable.bg_glass_card_faint);
        int p = dp(14);
        c.setPadding(p, p, p, p);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(10);
        c.setLayoutParams(lp);
        return c;
    }

    private TextView section(String title) {
        TextView tv = text(title, 15, true, C_SUB);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(8);
        lp.bottomMargin = dp(6);
        tv.setLayoutParams(lp);
        return tv;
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

    /** 药丸按钮：跟编辑页保存/取消/选房间同一套玻璃皮肤。手动设背景与字色，避免不同机型 defStyle 差异。 */
    private Button button(String s) {
        Button b = new Button(this);
        b.setText(s);
        b.setTextSize(13);
        b.setBackgroundResource(R.drawable.bg_glass_pill);
        b.setTextColor(ContextCompat.getColorStateList(this, R.color.button_text));
        b.setAllCaps(false);
        b.setMinHeight(dp(40));
        b.setPadding(dp(14), dp(6), dp(14), dp(6));
        b.setStateListAnimator(null);
        return b;
    }

    private LinearLayout.LayoutParams weight(float w) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, w);
        lp.rightMargin = dp(6);
        return lp;
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}

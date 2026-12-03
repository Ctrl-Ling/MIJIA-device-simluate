/*
 * Author: WorkBuddy
 * Last Modified At: 2026-11-30 09:45:00 +08:00
 */
package com.mijia.devicesim.ui;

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
    private TextView mDiagText;
    /** v331：状态卡 / 诊断明细 / 别名与默认指令输入框，默认都收起。 */
    private boolean mStatusExpanded = false;
    private boolean mDiagExpanded = false;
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
        render(); // 回到页面就重画，喊话后切回来能看到最新记录
        mUi.postDelayed(mDiagPoll, 1500L); // 停留在本页时每 1.5s 刷新诊断区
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
        mList.setPadding(pad, pad, pad, pad);
        mList.setLayoutParams(new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        sv.addView(mList);
        setContentView(sv);
        // 渲染交给 onResume 统一做（它紧跟 onCreate 之后调用），避免画两遍
    }

    /** 重新读取并渲染（口令表可能在「生成」或喊话后变化）。*/
    private void render() {
        mList.removeAllViews();

        // ---- 顶部：操作栏 ----
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        Button btnRefresh = button("刷新");
        btnRefresh.setOnClickListener(v -> {
            render();
            Toast.makeText(this, "已刷新", Toast.LENGTH_SHORT).show();
        });
        Button btnGen = button("生成语音指令表");
        btnGen.setOnClickListener(v -> regenerate());
        bar.addView(btnRefresh, weight(1f));
        bar.addView(btnGen, weight(1f));
        LinearLayout.LayoutParams barLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        barLp.bottomMargin = dp(10);
        bar.setLayoutParams(barLp);
        mList.addView(bar);

        VoiceRuleStore.Config cfg = VoiceRuleStore.read(this);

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
        statusBody.addView(kv("文件", "/data/local/tmp/mijia_devicesim/voice.json", 12));
        card.addView(statusBody);
        mList.addView(card);

        // ---- 设备别名（v201）----
        mList.addView(aliasCard(cfg));

        // ---- v331：默认指令（喊泛化口令时执行指定的具体口令）----
        mList.addView(defaultsCard(cfg));

        // ---- v330：试一句自测（纯本地匹配，不会下发）----
        mList.addView(probeCard(cfg));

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

        // ---- 口令→效果对照 ----
        // v199：不再按 entityId 一条一条列，改成「设备族 + 操作类型」聚合。
        // 例如 4 房间 × 4 温度 + 5 模式 + 开关 = 37 条空调口令，收敛为 3 张卡；
        // 油烟机各档、扫地机各吸力、除醛仪各模式同样各自收敛为 1 张卡。
        Map<String, Group> groups = new LinkedHashMap<>();
        List<VoiceRuleStore.Rule> others = new ArrayList<>();
        for (VoiceRuleStore.Rule r : cfg.rules) {
            if (!r.valid()) continue;
            Group g = classify(r);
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
                    int ia = DeviceOrder.indexOf(a.samplePhrase, devices, cfg.aliases);
                    int ib = DeviceOrder.indexOf(b.samplePhrase, devices, cfg.aliases);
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
            for (Group g : sortedGroups) mList.addView(groupCard(g));
            for (VoiceRuleStore.Rule r : others) mList.addView(ruleCard(r));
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
        int ruleCount;

        String key() {
            return kind + "|" + subject;
        }

        void add(VoiceRuleStore.Rule r, String variant) {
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
            entities.addAll(other.entities);
            if (suffix == null || suffix.isEmpty()) suffix = other.suffix;
            ruleCount += other.ruleCount;
        }
    }

    /**
     * 把一条规则归类到某个设备族 + 操作类型，并抽出可变部分（温度/档位/模式/房间）。
     * 识别不出来就返回 null，交给 ruleCard 单条展示。
     */
    private Group classify(VoiceRuleStore.Rule r) {
        String svc = r.service == null ? "" : r.service.trim();
        String ph = r.phrase == null ? "" : r.phrase.trim();
        if (ph.isEmpty()) return null;

        Group g = new Group();
        g.sample = r;
        g.samplePhrase = ph;
        if (!TextUtils.isEmpty(r.entityId)) g.entities.add(r.entityId);

        // 1) 空调温度：4 房间 × 4 温度 → 一张卡
        if ("climate.set_temperature".equals(svc)) {
            g.kind = "TEMP";
            g.suffix = "度";
            Integer v = tempValue(r);
            String base = ph.replaceAll("[0-9０-９]+\\s*度$", "").trim();
            g.subject = normalizeRoom(base, g.rooms);
            g.add(r, v == null ? null : String.valueOf(v));
            return g;
        }

        // 2) 空调模式：4 房间 × 5 模式 → 一张卡
        if ("climate.set_hvac_mode".equals(svc)) {
            g.kind = "CLIMATE_MODE";
            Object m = r.payload == null ? null : r.payload.opt("hvac_mode");
            if (m == null && r.payload != null) m = r.payload.opt("mode");
            String cn = modeCn(m == null ? "" : String.valueOf(m));
            String base = stripWord(ph, cn);
            g.subject = normalizeRoom(base, g.rooms);
            g.add(r, cn);
            return g;
        }

        // 3) select 档位：油烟机 关/弱/强/爆炒档 → 一张卡
        if ("select.select_option".equals(svc)) {
            Object o = r.payload == null ? null : r.payload.opt("option");
            String opt = o == null ? "" : String.valueOf(o).trim();
            if (!opt.isEmpty()) {
                g.kind = "GEAR";
                g.subject = normalizeRoom(stripWord(ph, opt), g.rooms);
                g.add(r, opt);
                return g;
            }
        }

        // 4) 风速/百分比/数值档位：扫地机 静音/标准/强力、风扇档位 → 一张卡
        if ("vacuum.set_fan_speed".equals(svc) || "fan.set_speed".equals(svc)
                || "fan.set_percentage".equals(svc) || "number.set_value".equals(svc)) {
            String v = gearVariant(r);
            if (!TextUtils.isEmpty(v)) {
                g.kind = "GEAR";
                g.subject = normalizeRoom(stripWord(ph, v), g.rooms);
                g.add(r, v);
                return g;
            }
        }

        // 5) 模式开关：除醛仪 智能/睡眠/母婴 模式 → 一张卡
        //    这类是 switch.turn_on 打不同实体，不是 select 档位，单独归一。
        if (ph.endsWith("模式")
                && ("switch.turn_on".equals(svc) || "switch.turn_off".equals(svc)
                    || "fan.turn_on".equals(svc) || "fan.turn_off".equals(svc))) {
            String mode = modeWordBefore("模式", ph);
            if (!TextUtils.isEmpty(mode)) {
                g.kind = "MODE";
                g.suffix = "模式";
                g.subject = normalizeRoom(stripWord(ph, mode + "模式"), g.rooms);
                g.add(r, mode);
                return g;
            }
        }

        // 6) 电源开关：打开/关闭 <房间><设备> → 一张卡
        String power = powerWord(ph);
        boolean on = "switch.turn_on".equals(svc) || "fan.turn_on".equals(svc);
        boolean off = "switch.turn_off".equals(svc) || "fan.turn_off".equals(svc);
        if ((on || off) && !TextUtils.isEmpty(power)) {
            g.kind = "POWER";
            String core = ph.substring(power.length()).trim();
            g.subject = normalizeRoom(core, g.rooms);
            g.add(r, on ? "开" : "关");
            return g;
        }

        // 7) 扫地机/按钮动作：开始清扫/停止清扫/回充/定位 → 一张卡
        if (svc.startsWith("vacuum.") || "button.press".equals(svc)) {
            String act = actionWord(ph);
            if (!TextUtils.isEmpty(act)) {
                g.kind = "ACTION";
                g.subject = normalizeRoom(stripWord(ph, act), g.rooms);
                g.add(r, act);
                return g;
            }
        }

        return null; // 认不出来就单条展示，绝不硬凑
    }

    /** 渲染合并卡：标题「喊「<设备> XX」」+ 人话效果 + 房间/数量/实体摘要。*/
    private LinearLayout groupCard(Group g) {
        LinearLayout c = card();
        String roomTag = g.rooms.isEmpty() ? "" : "<房间>";
        String suffix = TextUtils.isEmpty(g.suffix) ? commonSuffix(g.variants) : g.suffix;
        String title;
        switch (g.kind) {
            case "TEMP":
                title = "喊「" + roomTag + g.subject + " XX 度」";
                break;
            case "CLIMATE_MODE":
                title = "喊「" + roomTag + g.subject + " XX」";
                break;
            case "GEAR":
                title = "喊「" + g.subject + " XX"
                        + (TextUtils.isEmpty(suffix) ? "" : " " + suffix) + "」";
                break;
            case "MODE":
                title = "喊「" + g.subject + " XX 模式」";
                break;
            case "POWER":
                title = "喊「打开 / 关闭 " + roomTag + g.subject + "」";
                break;
            case "ACTION":
                title = "喊「" + g.subject + " XX」";
                break;
            default:
                title = "喊「" + g.samplePhrase + "」";
                break;
        }
        c.addView(text(title, 15, true, C_ACCENT));

        String vals = join(stripSuffix(g.variants, suffix), " / ");
        String effect;
        switch (g.kind) {
            case "TEMP":
                effect = "空调设到 " + vals + " 度（说哪个温度就设哪个）";
                break;
            case "CLIMATE_MODE":
                effect = "空调模式设为 " + vals + "（说哪个模式就设哪个）";
                break;
            case "GEAR":
                effect = "设为 " + vals + (suffix.isEmpty() ? "" : " " + suffix)
                        + "（说哪个档就设哪个）";
                break;
            case "MODE":
                effect = "打开 " + vals + " 模式";
                break;
            case "POWER":
                effect = "打开 / 关闭对应设备（倒装「" + roomTag + g.subject + "打开」也识别）";
                break;
            case "ACTION":
                effect = vals;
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
            String[] keys = {"option", "fan_speed", "speed", "percentage", "value"};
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
            case "off": return "关闭";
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
                Toast.makeText(this, "先输入一句话", Toast.LENGTH_SHORT).show();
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
                    + "点一次「重启小爱和米家」再测。";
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
        Toast.makeText(this, ok
                        ? "默认指令已保存" + (missing > 0 ? "（" + missing + " 条目标不在口令表里，将不生效）" : "")
                        : "保存失败（配置未就绪）",
                Toast.LENGTH_LONG).show();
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
        Toast.makeText(this, ok ? "别名已保存，对小爱喊一次试试" : "保存失败（配置未就绪）",
                Toast.LENGTH_LONG).show();
        if (ok) render();
    }

    private void regenerate() {
        Toast.makeText(this, "正在生成，请稍候…", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            final int[] n = {-2};
            final List<String> notes = new ArrayList<String>();
            try {
                n[0] = VoiceAutoGen.generateAndInstall(this, notes);
            } catch (Throwable ignored) {
            }
            final int count = n[0];
            mUi.post(() -> {
                String msg = count > 0 ? "已生成 " + count + " 条口令"
                        : (count == -1 ? "生成失败：配置未就绪" : "生成失败：没有设备配置");
                StringBuilder conflicts = new StringBuilder();
                for (String note : notes) {
                    if (note != null && note.startsWith("⚠ 口令冲突")) {
                        if (conflicts.length() > 0) conflicts.append('\n');
                        conflicts.append(note);
                    }
                }
                if (conflicts.length() > 0) {
                    new androidx.appcompat.app.AlertDialog.Builder(this)
                            .setTitle("生成完成，但有口令冲突")
                            .setMessage(msg + "\n\n" + conflicts
                                    + "\n\n冲突口令会被拦下不执行。可在「已注入设备 → 编辑设备」"
                                    + "里改其中一台的别名，再用上面的「试一句」复测。")
                            .setPositiveButton("知道了", null)
                            .show();
                } else {
                    Toast.makeText(this, msg, Toast.LENGTH_LONG).show();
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

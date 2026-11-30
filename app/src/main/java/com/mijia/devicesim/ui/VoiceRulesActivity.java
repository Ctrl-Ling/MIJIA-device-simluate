/*
 * Author: WorkBuddy
 * Last Modified At: 2026-11-30 09:45:00 +08:00
 */
package com.mijia.devicesim.ui;

import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;

import com.mijia.devicesim.core.ConfigChannel;
import com.mijia.devicesim.core.ConfigRepository;
import com.mijia.devicesim.core.Consts;
import com.mijia.devicesim.core.SimConfig;
import com.mijia.devicesim.voice.VoiceAutoGen;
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

    private static final int C_BG = Color.parseColor("#F5F6F8");
    private static final int C_TEXT = Color.parseColor("#222222");
    private static final int C_SUB = Color.parseColor("#666666");
    private static final int C_ACCENT = Color.parseColor("#2E7D32");
    private static final int C_WARN = Color.parseColor("#C62828");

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

        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(C_BG);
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
        btnRefresh.setOnClickListener(v -> render());
        Button btnGen = button("重新生成指令表");
        btnGen.setOnClickListener(v -> regenerate());
        bar.addView(btnRefresh, weight(1f));
        bar.addView(btnGen, weight(1f));
        LinearLayout.LayoutParams barLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        barLp.bottomMargin = dp(10);
        bar.setLayoutParams(barLp);
        mList.addView(bar);

        VoiceRuleStore.Config cfg = VoiceRuleStore.read(this);

        // ---- 状态卡 ----
        LinearLayout card = card();
        TextView title = text("状态", 16, true, C_TEXT);
        card.addView(title);
        card.addView(text(line("启用", cfg.enabled ? "是" : "否"), 14, false, C_TEXT));
        card.addView(text(line("口令条数", String.valueOf(cfg.rules.size())), 14, false, C_TEXT));
        card.addView(text(line("配置来源", sourceName(cfg.source)), 14, false, C_TEXT));
        card.addView(text(line("模糊匹配", "开（同音错字 / 中文数字 / 少字容错；动词前置或后置都识别；开与关、温度数字严格区分）"),
                14, false, C_TEXT));
        card.addView(text(line("HA 连接", haStatus()), 14, false, C_TEXT));
        card.addView(text(line("自定义别名", cfg.aliases.isEmpty() ? "无"
                : cfg.aliases.size() + " 组设备"), 14, false, C_TEXT));
        card.addView(text("文件：/data/local/tmp/mijia_devicesim/voice.json", 12, false, C_SUB));
        mList.addView(card);

        // ---- 设备别名（v201）----
        mList.addView(aliasCard(cfg));

        // ---- 实测诊断 ----
        mList.addView(section("实测诊断（喊话后看这里）"));
        LinearLayout diag = card();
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
        if (cfg.rules.isEmpty()) {
            LinearLayout empty = card();
            empty.addView(text("还没有口令表。点上方「重新生成指令表」，"
                    + "或在菜单里点「生成语音指令表」。", 14, false, C_WARN));
            mList.addView(empty);
        } else {
            for (Group g : groups.values()) mList.addView(groupCard(g));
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

    /** 读实测调用流水，过滤语音相关记录，给出诊断结论。*/
    private void fillDiagnosis(TextView tv) {
        StringBuilder sb = new StringBuilder();
        int asr = 0, voice = 0, ok = 0, noHa = 0, failed = 0, fuzzy = 0;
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
                    if (o.optString("out", "").contains("（")) fuzzy++; // 归一化/模糊命中会在 out 里标注方式
                }
                if ("VOICE".equals(op)) {
                    voice++;
                    String out = o.optString("out", "");
                    if (out.startsWith("HTTP 2")) ok++;
                    else if (out.contains("未配置 HA")) noHa++;
                    else failed++;
                }
                if (shown >= 12) continue;
                shown++;
                String t = fmt.format(new Date(o.optLong("ts", System.currentTimeMillis())));
                String in = o.optString("in", "");
                String out = o.optString("out", "");
                sb.append(t).append(" ").append(op).append("  “")
                        .append(in).append("” → ").append(out).append("\n");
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
                    + "点一次「重启小爱/米家」再测。";
            color = C_WARN;
        } else if (ok > 0) {
            verdict = "✓ 已成功下发 HA " + ok + " 次。若设备没反应，去 HA 看实体状态和 HA 连接设置。";
            color = C_ACCENT;
        } else {
            verdict = "⚠ 命中 " + voice + " 次，但下发都失败（" + failed + " 次）。"
                    + "检查 HA 地址/令牌和 HA 是否可达。";
            color = C_WARN;
        }
        tv.setText(verdict + "\n\n抓到文本 " + asr + " 次 / 命中 " + voice
                + " 次 / 下发成功 " + ok + " 次 / 其中模糊命中 " + fuzzy + " 次\n\n"
                + (sb.length() == 0 ? "（暂无语音记录，先对小爱说一句口令再回来看）" : sb.toString()));
        tv.setTextColor(color);
    }

    /**
     * 设备别名卡（v201）：显示已配置的「规范词 → 叫法」，并给出编辑入口。
     * 编辑用纯文本，一行一组：{@code 设备名=别名1,别名2}。规范词建议用口令表里的设备族名。
     */
    private LinearLayout aliasCard(final VoiceRuleStore.Config cfg) {
        LinearLayout c = card();
        c.addView(text("设备别名（喊别名也能命中）", 15, true, C_TEXT));

        if (cfg.aliases.isEmpty()) {
            c.addView(text("还没有别名。比如给「除醛仪」加叫法：除醛仪=除全仪,空气净化器，"
                    + "之后喊「打开空气净化器」就能命中原来的口令。", 13, false, C_SUB));
        } else {
            for (Map.Entry<String, List<String>> e : cfg.aliases.entrySet()) {
                String vals = join(e.getValue(), " / ");
                c.addView(text("  " + e.getKey() + " → " + vals, 13, false, C_ACCENT));
            }
        }

        // 预填当前别名为可编辑文本，用户在此基础上增删
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, List<String>> e : cfg.aliases.entrySet()) {
            if (sb.length() > 0) sb.append('\n');
            sb.append(e.getKey()).append('=').append(join(e.getValue(), ","));
        }
        final android.widget.EditText input = new android.widget.EditText(this);
        input.setText(sb.toString());
        input.setTextSize(13);
        input.setHint("设备名=别名1,别名2（每行一组）");
        input.setMinLines(2);
        input.setGravity(Gravity.TOP | Gravity.START);
        c.addView(input);

        Button edit = button("保存别名");
        edit.setOnClickListener(v -> saveAliasesFromInput(input));
        c.addView(edit, weight(1f));
        return c;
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
            List<String> vals = new ArrayList<>();
            for (String part : rest.split("[,，、]")) {
                String v = part.trim();
                if (!v.isEmpty()) vals.add(v);
            }
            if (!vals.isEmpty()) aliases.put(key, vals);
        }
        boolean ok = VoiceRuleStore.saveAliases(this, aliases);
        Toast.makeText(this, ok ? "别名已保存，对小爱喊一次试试" : "保存失败（配置未就绪）",
                Toast.LENGTH_LONG).show();
        if (ok) render();
    }

    private void regenerate() {
        Toast.makeText(this, "正在生成，请稍候…", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            final int[] n = {-2};
            try {
                n[0] = VoiceAutoGen.generateAndInstall(this);
            } catch (Throwable ignored) {
            }
            final int count = n[0];
            mUi.post(() -> {
                String msg = count > 0 ? "已生成 " + count + " 条口令"
                        : (count == -1 ? "生成失败：配置未就绪" : "生成失败：没有设备配置");
                Toast.makeText(this, msg, Toast.LENGTH_LONG).show();
                render();
            });
        }, "voice-view-gen").start();
    }

    // ---------- UI 辅助 ----------

    private String line(String k, String v) {
        return k + "：" + v;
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
        c.setBackgroundColor(Color.WHITE);
        int p = dp(12);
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
        lp.topMargin = dp(4);
        lp.bottomMargin = dp(8);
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

    private Button button(String s) {
        Button b = new Button(this);
        b.setText(s);
        b.setTextSize(13);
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

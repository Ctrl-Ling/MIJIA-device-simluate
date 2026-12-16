/*
 * Author: WorkBuddy
 * Last Modified At: 2026-11-29 11:20:00 +08:00
 */
package com.mijia.devicesim.voice;

import android.content.Context;

import com.mijia.devicesim.core.CallLog;
import com.mijia.devicesim.core.ConfigChannel;
import com.mijia.devicesim.core.ConfigRepository;
import com.mijia.devicesim.core.Log;
import com.mijia.devicesim.core.SimConfig;
import com.mijia.devicesim.core.SimDevice;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 从当前米家设备配置（config.json 的 haMap）自动生成语音口令表。
 *
 * <p>对应桌面脚本 gen_voice.py 的 Java 版，逻辑保持一致：
 * 电源开关 -> 打开/关闭{简称}；caseMap 互斥模式 -> {简称}{模式名}；
 * enumMap+numService 档位 -> {简称}{档位名}；空调温度/模式；扫地机动作。
 * 门锁整台、童锁属性一律跳过（高危），避免误喊误触发。
 *
 * <p>实体名映射（ENTITY_FIX）：配置里空调用的是旧名，HA 里已改名。
 * 这里内置一份对应关系；生成后仍由 VoiceRuleStore 在读的时候校验，
 * 读不到的实体不会误下发。
 */
public final class VoiceAutoGen {

    private VoiceAutoGen() {
    }

    private static final String TAG = "VoiceAutoGen";

    /** 设备简称：喊起来顺口。未列出的用设备原名。*/
    private static final Map<String, String> NICK = new LinkedHashMap<String, String>();
    static {
        NICK.put("次卧中央空调", "次卧空调");
        NICK.put("客厅中央空调", "客厅空调");
        NICK.put("书房中央空调", "书房空调");
        NICK.put("主卧中央空调", "主卧空调");
        NICK.put("科沃斯扫地机器人", "扫地机");
        NICK.put("老板油烟机", "油烟机");
        NICK.put("次卧除醛仪", "除醛仪");
    }

    /**
     * 设备简称（喊起来顺口的名字）。v332：抽出为公共方法，供指令表总表 / 设备详情
     * 按同一套简称把默认指令、口令卡片归属到具体设备，保证排序口径与生成口径一致。
     */
    public static String nickOf(String name) {
        return name != null && NICK.containsKey(name) ? NICK.get(name) : name;
    }

    /** 整机跳过：门锁类。*/
    private static boolean skipDevice(String name) {
        return name != null && (name.contains("门锁") || name.toLowerCase(java.util.Locale.ROOT).contains("lock"));
    }

    /** 属性跳过：童锁等。*/
    private static boolean skipEntity(String entity) {
        if (entity == null) return true;
        String e = entity.toLowerCase(java.util.Locale.ROOT);
        return e.contains("tong_suo") || e.contains("child_lock");
    }

    /** 配置里的旧实体名 -> HA 里真实实体名。*/
    private static final Map<String, String> ENTITY_FIX = new LinkedHashMap<String, String>();
    static {
        ENTITY_FIX.put("switch.1104ci_wo_dian_yuan", "switch.ci_wo_zhong_yang_kong_diao_dian_yuan");
        ENTITY_FIX.put("climate.1104ci_wo_wen_kong_qi", "climate.ci_wo_zhong_yang_kong_diao_wen_kong_qi");
        ENTITY_FIX.put("switch.1104ke_ting_dian_yuan", "switch.ke_ting_zhong_yang_kong_diao_dian_yuan");
        ENTITY_FIX.put("climate.1104ke_ting_wen_kong_qi", "climate.ke_ting_zhong_yang_kong_diao_wen_kong_qi");
        ENTITY_FIX.put("switch.1104shu_fang_dian_yuan", "switch.shu_fang_zhong_yang_kong_diao_dian_yuan");
        ENTITY_FIX.put("climate.1104shu_fang_wen_kong_qi", "climate.shu_fang_zhong_yang_kong_diao_wen_kong_qi");
        ENTITY_FIX.put("switch.1104zhu_wo_dian_yuan", "switch.zhu_wo_zhong_yang_kong_diao_dian_yuan");
        ENTITY_FIX.put("climate.1104zhu_wo_wen_kong_qi", "climate.zhu_wo_zhong_yang_kong_diao_wen_kong_qi");
    }

    private static final Map<String, String> HVAC_CN = new LinkedHashMap<String, String>();
    static {
        HVAC_CN.put("cool", "制冷");
        HVAC_CN.put("dry", "除湿");
        HVAC_CN.put("fan_only", "送风");
        HVAC_CN.put("heat", "制热");
        HVAC_CN.put("auto", "自动");
        // v428：挂机 enumMap 里有 0:off，以前直接吐英文「主卧空调off」
        HVAC_CN.put("off", "关机");
        HVAC_CN.put("on", "开机");
    }

    private static final Map<String, String> FAN_SPEED_CN = new LinkedHashMap<String, String>();
    static {
        FAN_SPEED_CN.put("quiet", "静音");
        FAN_SPEED_CN.put("normal", "标准");
        FAN_SPEED_CN.put("max", "强力");
        FAN_SPEED_CN.put("max_plus", "强力");
        // v428：HA 空调风速枚举是 low/medium/high/auto，以前没进表就原样吐英文
        // （「客厅大空调medium」）。补全后统一成中文。
        FAN_SPEED_CN.put("low", "低速");
        FAN_SPEED_CN.put("medium", "中速");
        FAN_SPEED_CN.put("middle", "中速");
        FAN_SPEED_CN.put("high", "高速");
        FAN_SPEED_CN.put("auto", "自动");
    }

    /** 动作服务 -> 中文动作名（只保留高价值、无歧义的）。*/
    private static final Map<String, String> ACTION_CN = new LinkedHashMap<String, String>();
    static {
        ACTION_CN.put("vacuum.start", "开始清扫");
        ACTION_CN.put("vacuum.stop", "停止清扫");
        ACTION_CN.put("vacuum.return_to_base", "回充");
        ACTION_CN.put("button.press", "定位");
    }

    /** caseMap 里 HA 实体 -> 简短模式名（HA original_name 拿不到时的兜底）。*/
    private static final Map<String, String> MODE_CN = new LinkedHashMap<String, String>();
    static {
        MODE_CN.put("switch.switch_chu_quan_yi_zhi_neng_mo_shi_2", "智能模式");
        MODE_CN.put("switch.qian_tang_ming_yuan_1104_shu_fang_zhi_neng_chu_quan_yi_pro_max_shui_mian_mo_shi", "睡眠模式");
        MODE_CN.put("switch.switch_chu_quan_yi_mu_ying_mo_shi", "母婴模式");
    }

    /** 电源/开关类实体的功能名（用于区分「打开除醛仪」和「打开除醛仪强效净化」）。*/
    private static boolean isPower(String entity, String label) {
        String e = entity == null ? "" : entity.toLowerCase(java.util.Locale.ROOT);
        String l = label == null ? "" : label;
        return l.contains("电源") || e.contains("power") || e.contains("dian_yuan");
    }

    public static final class Result {
        public final String json;
        public final int count;
        public final List<String> notes;

        Result(String json, int count, List<String> notes) {
            this.json = json;
            this.count = count;
            this.notes = notes;
        }

        public boolean ok() {
            return json != null;
        }
    }

    /**
     * 生成口令表 JSON。读的是当前进程 ConfigRepository 里的设备配置
     * （界面进程和米家进程都各自持有一份，来源都是 config.json）。
     */
    public static Result generate(Context ctx) {
        return generate(ctx, false);
    }

    /**
     * @param merge true = 补齐模式：保留当前生效表里的每一条口令，只追加新生成且目标不同的，
     *              适合「手工调过几条说法，不想被整表覆盖」的场景。
     */
    public static Result generate(Context ctx, boolean merge) {
        List<String> notes = new ArrayList<String>();
        List<Rule> all = new ArrayList<Rule>();
        try {
            SimConfig cfg = ConfigRepository.current();
            if (cfg == null || cfg.devices == null || cfg.devices.isEmpty()) {
                return new Result(null, 0, singleton("当前没有设备配置，请先导入米家设备配置"));
            }
            for (SimDevice dev : cfg.devices) {
                if (dev == null) continue;
                String name = dev.name == null ? "" : dev.name;
                if (skipDevice(name)) {
                    notes.add("跳过高危设备: " + name);
                    continue;
                }
                String nick = nickOf(name);
                String haMap = dev.extra == null ? null : dev.extra.get("haMap");
                if (haMap == null || haMap.trim().isEmpty()) continue;
                JSONArray rules;
                try {
                    rules = new JSONArray(haMap);
                } catch (Throwable t) {
                    notes.add("haMap 解析失败: " + name);
                    continue;
                }
                sDeviceName = name;
                for (int i = 0; i < rules.length(); i++) {
                    JSONObject r = rules.optJSONObject(i);
                    if (r == null) continue;
                    genOne(nick, r, all, notes);
                }
                sDeviceName = null;
            }
            // v206：带 localForward 的口令是「语音走本地米家转发」的配置，重新生成口令表
            // 不能把它冲掉（和 aliases 同理，属于用户手工维护的内容）。原样读回来参与去重。
            List<Rule> oldLocal = readOldLocalRules(ctx);
            if (!oldLocal.isEmpty()) {
                all.addAll(oldLocal);
                notes.add("保留 " + oldLocal.size() + " 条本地米家转发口令");
            }
            if (merge) {
                int kept = 0;
                // 旧的规则放前面，去重时「先到先得」，手工改过的说法不会被新生成覆盖
                List<Rule> old = readOldRules(ctx);
                for (int i = old.size() - 1; i >= 0; i--) {
                    Rule r = old.get(i);
                    if (r.phrase == null || r.phrase.trim().isEmpty()) continue;
                    all.add(0, r);
                    kept++;
                }
                if (kept > 0) {
                    notes.add("补齐模式：原有 " + kept + " 条口令全部保留，只追加新生成的");
                }
            }
        } catch (Throwable t) {
            Log.w(TAG + " 生成异常: " + t);
            return new Result(null, 0, singleton("生成异常: " + t));
        }

        // 去重（phrase+service+entity+payload+localForward 完全一致才算重复）。
        // v330：以前 payload 没进 key，两条「除醛仪XX」字面一样、只差 payload 的口令
        // 会被静默丢掉一条，用户完全看不出来。现在完整比对目标，重复才丢。
        List<Rule> uniq = new ArrayList<Rule>();
        Map<String, Boolean> seen = new LinkedHashMap<String, Boolean>();
        for (Rule r : all) {
            String k = targetKey(r);
            if (seen.containsKey(k)) continue;
            seen.put(k, Boolean.TRUE);
            uniq.add(r);
        }

        // v428：撞车不再只是警告。先自动区分：能靠设备全名 / 实体功能词分开的就自动改名，
        // 分不开的才落到下面让用户改昵称。
        List<String> autoFixed = new ArrayList<String>();
        disambiguate(uniq, autoFixed);
        if (!autoFixed.isEmpty()) {
            int show = Math.min(autoFixed.size(), 6);
            for (int i = 0; i < show; i++) notes.add("已自动区分口令：" + autoFixed.get(i));
            if (autoFixed.size() > show) {
                notes.add("…另有 " + (autoFixed.size() - show) + " 条同类口令已自动区分");
            }
        }

        // v330：同口令不同目标检测。两台设备简称撞车（如两台「除醛仪」）会生成字面
        // 完全一样的口令，VoiceMatcher 现在会拦下不执行——这里提前告诉用户怎么改。
        Map<String, String> targetOf = new LinkedHashMap<String, String>();
        Set<String> conflicted = new LinkedHashSet<String>();
        for (Rule r : uniq) {
            String sig = targetKey(r);
            String prev = targetOf.get(r.phrase);
            if (prev == null) targetOf.put(r.phrase, sig);
            else if (!prev.equals(sig)) conflicted.add(r.phrase);
        }
        // v428：冲突按「哪两台设备撞了」聚合成一条，129 条里撞几十条也只占几行，
        // 不然弹窗整屏都是同一句话，用户看不出到底该改哪台设备。
        Map<String, List<String>> byPair = new LinkedHashMap<String, List<String>>();
        for (String phrase : conflicted) {
            LinkedHashSet<String> names = new LinkedHashSet<String>();
            for (Rule r : uniq) {
                if (r.phrase.equals(phrase) && r.rawName != null && !r.rawName.trim().isEmpty()) {
                    names.add(r.rawName);
                }
            }
            String key;
            if (names.size() >= 2) key = join(names, " 与 ");
            else if (names.size() == 1) key = names.iterator().next() + " 自身多个属性";
            else key = "历史口令";
            List<String> l = byPair.get(key);
            if (l == null) {
                l = new ArrayList<String>();
                byPair.put(key, l);
            }
            l.add(phrase);
        }
        for (Map.Entry<String, List<String>> e : byPair.entrySet()) {
            List<String> ps = e.getValue();
            StringBuilder sample = new StringBuilder();
            for (int i = 0; i < Math.min(ps.size(), 3); i++) {
                if (sample.length() > 0) sample.append(" / ");
                sample.append('「').append(ps.get(i)).append('」');
            }
            if (ps.size() > 3) sample.append(" 等");
            notes.add("⚠ 口令冲突：" + e.getKey() + " 之间 " + ps.size()
                    + " 条口令字面相同但动作不同，已拦下：" + sample
                    + "；请给其中一台设备改别名或简称");
        }

        // v428：生成完拿每条口令当输入再跑一遍匹配，能提前发现「自己喊自己都命不中」的
        // 死口令（被更长的口令截胡，或被别条抢先命中），此前只有用户实际喊才暴露。
        selfCheck(uniq, notes);

        // 按 phrase 长度降序：更具体的口令先命中，避免子串截胡
        Collections.sort(uniq, new Comparator<Rule>() {
            @Override
            public int compare(Rule a, Rule b) {
                int d = b.phrase.length() - a.phrase.length();
                return d != 0 ? d : a.phrase.compareTo(b.phrase);
            }
        });

        try {
            JSONObject cfg = new JSONObject();
            cfg.put("enabled", true);
            // v557：给口令表留生成时间，配置改过之后能判断「要不要重新生成」
            cfg.put("generatedAt", System.currentTimeMillis());
            cfg.put("minLen", 2);
            cfg.put("maxLen", 60);
            cfg.put("dedupMs", 1200);
            JSONArray arr = new JSONArray();
            for (Rule r : uniq) {
                JSONObject o = new JSONObject();
                o.put("phrase", r.phrase);
                o.put("service", r.service);
                o.put("entityId", r.entity);
                o.put("payload", r.payload == null ? new JSONObject() : r.payload);
                if (r.localForward != null && r.localForward.length() > 0) {
                    o.put("localForward", r.localForward);
                }
                arr.put(o);
            }
            cfg.put("rules", arr);
            // v201：别名是用户手工维护的，重新生成口令表不能把它冲掉。
            // 从当前生效的 voice.json 里读出旧 aliases 原样带过来。
            JSONObject oldAliases = readOldAliases(ctx);
            if (oldAliases != null && oldAliases.length() > 0) cfg.put("aliases", oldAliases);
            // v331：默认指令同样是用户手工维护的，重新生成不能冲掉
            JSONObject oldDefaults = readOldDefaults(ctx);
            if (oldDefaults != null && oldDefaults.length() > 0) cfg.put("defaults", oldDefaults);
            Log.v(TAG + " 生成 " + uniq.size() + " 条口令"
                    + (oldAliases != null ? "，保留 " + oldAliases.length() + " 组别名" : "")
                    + (oldDefaults != null ? "，保留 " + oldDefaults.length() + " 条默认指令" : ""));
            return new Result(cfg.toString(2), uniq.size(), notes);
        } catch (Throwable t) {
            return new Result(null, 0, singleton("JSON 组装失败: " + t));
        }
    }

    /** 一条口令的完整目标签名：字面 + HA 三要素 + 本地转发。 */
    private static String targetKey(Rule r) {
        return nz(r.phrase) + "|" + nz(r.service) + "|" + nz(r.entity) + "|"
                + (r.payload == null ? "" : r.payload.toString()) + "|"
                + (r.localForward == null ? "" : r.localForward.toString());
    }

    private static String nz(String s) {
        return s == null ? "" : s.trim();
    }

    private static List<String> singleton(String s) {
        List<String> l = new ArrayList<String>();
        l.add(s);
        return l;
    }

    /**
     * v428：口令字面撞车时自动区分，不再只提示用户去改设备名。
     *
     * 做法：同一个口令的组里，挑「设备名本来就没被简称折叠过」的那条保留原口令
     * （例如「主卧空调」保留给挂机），其余按下面的顺序补词——
     * 设备全名比简称多出来的那截（主卧空调 → 主卧中央空调）→ 实体功能词（强效净化）
     * → 序号兜底。改完写回 notes 里，让用户知道哪条被改名了。
     */
    private static void disambiguate(List<Rule> rules, List<String> fixedOut) {
        // v428：算法本体挪到 PhraseDisambiguator（纯函数、可 JVM 单测），这里只负责
        // 把 Rule 映射成入参、把改名写回。语义与之前逐条一致。
        List<PhraseDisambiguator.Item> items = new ArrayList<PhraseDisambiguator.Item>();
        for (Rule r : rules) {
            String raw = r.rawName == null ? "" : r.rawName;
            String nick = raw.isEmpty() ? "" : nickOf(raw);
            items.add(new PhraseDisambiguator.Item(r.phrase, raw, nick,
                    r.entity == null ? "" : haNameOf(r.entity)));
        }
        fixedOut.addAll(PhraseDisambiguator.disambiguate(items));
        for (int i = 0; i < rules.size(); i++) rules.get(i).phrase = items.get(i).phrase;
    }

    /**
     * 生成后自检：把每条口令当作一句话喂给 VoiceMatcher，看能不能命中它自己。
     * 命不中或命中了别的条，说明这条口令在实际喊话时是「死口令」。
     * 冲突（同口令不同目标）已在上面单独提示，这里不重复报。
     */
    private static void selfCheck(List<Rule> uniq, List<String> notes) {
        if (uniq == null || uniq.isEmpty()) return;
        List<VoiceRuleStore.Rule> rs = new ArrayList<VoiceRuleStore.Rule>();
        for (Rule r : uniq) {
            rs.add(new VoiceRuleStore.Rule(r.phrase, r.service, r.entity, r.payload, r.localForward));
        }
        int miss = 0;
        int shadowed = 0;
        List<String> samples = new ArrayList<String>();
        for (int i = 0; i < rs.size(); i++) {
            VoiceRuleStore.Rule r = rs.get(i);
            VoiceMatcher.Probe p = VoiceMatcher.probe(r.phrase, rs, null);
            if (p.kind == VoiceMatcher.Probe.Kind.CONFLICT) continue;
            if (p.kind == VoiceMatcher.Probe.Kind.HIT && p.match != null && p.match.rule == r) continue;
            if (p.kind == VoiceMatcher.Probe.Kind.HIT) shadowed++;
            else miss++;
            if (samples.size() < 5) samples.add("「" + r.phrase + "」");
        }
        if (miss + shadowed == 0) return;
        String why;
        if (shadowed > 0 && miss > 0) {
            why = "（被更长口令截胡 " + shadowed + " 条，完全喊不中 " + miss + " 条）";
        } else if (shadowed > 0) {
            why = "（都被更长的口令截胡）";
        } else {
            why = "（完全喊不中）";
        }
        notes.add("⚠ 自检：" + (miss + shadowed) + " 条口令自己喊自己命不中" + why
                + "，例：" + join(samples, "、"));
    }

    private static String join(Iterable<String> items, String sep) {
        StringBuilder b = new StringBuilder();
        for (String s : items) {
            if (s == null) continue;
            if (b.length() > 0) b.append(sep);
            b.append(s);
        }
        return b.toString();
    }

    /** 读取当前 voice.json 的 aliases 字段，供重新生成时原样保留。 */
    /**
     * v570：当前生效的 voice.json 原文。三个 old* 读法原来各自把
     * 「root 文件 → Provider → 镜像」三跳写了一遍，生成一次要读三遍同一份配置。
     */
    private static String readCurrentVoiceJson(Context ctx) {
        String json = ConfigChannel.rootFile(VoiceRuleStore.FILE_VOICE);
        if (json == null) json = ConfigChannel.providerGet(ctx, VoiceRuleStore.CALL_GET_VOICE, null);
        if (json == null) json = ConfigChannel.mirrorRead(ctx, VoiceRuleStore.MIRROR_VOICE);
        return json;
    }

    private static JSONObject readOldAliases(Context ctx) {
        String json = readCurrentVoiceJson(ctx);
        if (json == null) return null;
        try {
            return new JSONObject(json).optJSONObject("aliases");
        } catch (Throwable t) {
            return null;
        }
    }

    /** 读取当前 voice.json 的 defaults 字段，供重新生成时原样保留。 */
    private static JSONObject readOldDefaults(Context ctx) {
        String json = readCurrentVoiceJson(ctx);
        if (json == null) return null;
        try {
            return new JSONObject(json).optJSONObject("defaults");
        } catch (Throwable t) {
            return null;
        }
    }

    /** 读取旧 voice.json 的全部口令（补齐模式用；不区分是否本地转发）。 */
    private static List<Rule> readOldRules(Context ctx) {
        List<Rule> out = new ArrayList<Rule>();
        String json = readCurrentVoiceJson(ctx);
        if (json == null) return out;
        try {
            JSONArray arr = new JSONObject(json).optJSONArray("rules");
            if (arr == null) return out;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject r = arr.optJSONObject(i);
                if (r == null) continue;
                JSONObject payload = r.optJSONObject("payload");
                JSONObject lf = r.optJSONObject("localForward");
                out.add(new Rule(
                        r.optString("phrase", ""),
                        r.optString("service", ""),
                        r.optString("entityId", ""),
                        payload == null ? new JSONObject() : payload,
                        lf));
            }
        } catch (Throwable t) {
            Log.v(TAG + " 读旧口令表失败: " + t);
        }
        return out;
    }

    /** 读取旧 voice.json 里带 localForward 的口令，供重新生成时原样保留。 */
    private static List<Rule> readOldLocalRules(Context ctx) {
        List<Rule> out = new ArrayList<>();
        String json = ConfigChannel.rootFile(VoiceRuleStore.FILE_VOICE);
        if (json == null) json = ConfigChannel.providerGet(ctx, VoiceRuleStore.CALL_GET_VOICE, null);
        if (json == null) json = ConfigChannel.mirrorRead(ctx, VoiceRuleStore.MIRROR_VOICE);
        if (json == null) return out;
        try {
            JSONArray arr = new JSONObject(json).optJSONArray("rules");
            if (arr == null) return out;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject r = arr.optJSONObject(i);
                if (r == null) continue;
                JSONObject lf = r.optJSONObject("localForward");
                if (lf == null || lf.optString("did", "").trim().isEmpty()) continue;
                JSONObject payload = r.optJSONObject("payload");
                out.add(new Rule(
                        r.optString("phrase", ""),
                        r.optString("service", ""),
                        r.optString("entityId", ""),
                        payload == null ? new JSONObject() : payload,
                        lf));
            }
        } catch (Throwable t) {
            Log.v(TAG + " 读旧本地转发口令失败: " + t);
        }
        return out;
    }

    private static final class Rule {
        /** v428：口令撞车时会被自动改写，所以不再是 final。*/
        String phrase;
        final String service;
        final String entity;
        final JSONObject payload;
        final JSONObject localForward;
        /** 生成这条口令的设备原名（区分「主卧中央空调」和「主卧空调」用）；旧规则读回来时为 null。*/
        String rawName;

        Rule(String phrase, String service, String entity, JSONObject payload, JSONObject localForward) {
            this.phrase = phrase;
            this.service = service;
            this.entity = entity;
            this.payload = payload;
            this.localForward = localForward;
        }
    }

    private static void add(List<Rule> out, String phrase, String service, String entity, JSONObject payload) {
        addLocal(out, phrase, service, entity, payload, null);
    }

    private static void addLocal(List<Rule> out, String phrase, String service, String entity,
                                 JSONObject payload, JSONObject localForward) {
        if (phrase == null || phrase.trim().isEmpty()) return;
        // 发 HA 需要 service+entity；只有 localForward 的口令允许两者为空
        boolean ha = service != null && !service.trim().isEmpty()
                && entity != null && !entity.trim().isEmpty();
        boolean local = localForward != null && localForward.optString("did", "").trim().length() > 0;
        if (!ha && !local) return;
        Rule rule = new Rule(phrase, service == null ? "" : service, entity == null ? "" : entity,
                payload == null ? new JSONObject() : payload, localForward);
        rule.rawName = sDeviceName;
        out.add(rule);
    }

    /** add() 时带上的当前设备原名（生成循环里设置，省得每个调用点都多传一个参数）。*/
    private static String sDeviceName = null;

    private static void genOne(String nick, JSONObject r, List<Rule> out, List<String> notes) {
        String entity = r.optString("entity", "");
        if (entity.isEmpty()) return;
        String fixed = ENTITY_FIX.containsKey(entity) ? ENTITY_FIX.get(entity) : entity;
        if (!fixed.equals(entity)) notes.add("实体名已修正: " + entity + " -> " + fixed);
        entity = fixed;
        if (skipEntity(entity)) {
            notes.add("跳过高危属性: " + entity);
            return;
        }

        // 1) 电源/开关
        String on = r.optString("on", "");
        String off = r.optString("off", "");
        if (!on.isEmpty() || !off.isEmpty()) {
            String label = haNameOf(entity);
            boolean power = isPower(entity, label);
            String openPhrase = power ? ("打开" + nick) : ("打开" + nick + label);
            String closePhrase = power ? ("关闭" + nick) : ("关闭" + nick + label);
            if (!on.isEmpty()) add(out, openPhrase, on, entity, null);
            if (!off.isEmpty()) add(out, closePhrase, off, entity, null);
        }

        // 2) caseMap 互斥模式
        String cm = r.optString("caseMap", "");
        if (!cm.isEmpty()) {
            String[] items = cm.split(",");
            for (String item : items) {
                int eq = item.indexOf('=');
                if (eq <= 0 || eq >= item.length() - 1) continue;
                String ent = item.substring(eq + 1).trim();
                if (ent.isEmpty()) continue;
                String mode = haNameOf(ent);
                if (mode.isEmpty()) mode = MODE_CN.containsKey(ent) ? MODE_CN.get(ent) : "";
                if (mode.isEmpty()) continue;
                if (mode.contains(nick)) mode = mode.replace(nick, "").trim();
                String shortMode = mode;
                if (shortMode.startsWith("智能")) shortMode = "智能模式";
                add(out, nick + shortMode, "switch.turn_on", ent, null);
            }
        }

        // 3) enumMap + numService 档位/模式
        String em = r.optString("enumMap", "");
        String svc = r.optString("numService", "");
        String attr = r.optString("numAttr", "");
        boolean fanAttr = attr.toLowerCase(java.util.Locale.ROOT).contains("fan");
        if (!em.isEmpty() && !svc.isEmpty()) {
            String[] items = em.split(",");
            for (String item : items) {
                int c = item.indexOf(':');
                if (c <= 0 || c >= item.length() - 1) continue;
                String label = item.substring(c + 1).trim();
                if (label.isEmpty() || label.equalsIgnoreCase("true") || label.equalsIgnoreCase("false")) continue;
                // v428：按属性选词表。风速和模式的 auto 都是「自动」，
                // 不区分就会生成两条字面一样的「客厅空调自动」。
                String cn = fanAttr
                        ? (FAN_SPEED_CN.containsKey(label) ? FAN_SPEED_CN.get(label)
                        : (HVAC_CN.containsKey(label) ? HVAC_CN.get(label) : label))
                        : (HVAC_CN.containsKey(label) ? HVAC_CN.get(label)
                        : (FAN_SPEED_CN.containsKey(label) ? FAN_SPEED_CN.get(label) : label));
                JSONObject p = new JSONObject();
                try { p.put(attr, label); } catch (Throwable ignored) { }
                // select.select_option 的下发值是中文选项（智能/睡眠），直接拼成
                // 「除醛仪智能」容易被当成形容词，补「模式」二字更像指令
                String phrase;
                if (fanAttr) phrase = nick + "风速" + cn;
                else if (svc.endsWith(".select_option") && !cn.contains("模式")) phrase = nick + cn + "模式";
                else phrase = nick + cn;
                add(out, phrase, svc, entity, p);
            }
        }

        // 4) 空调温度：常用 4 档
        if ("climate.set_temperature".equals(svc)) {
            int[] temps = {26, 24, 28, 22};
            String a = attr.isEmpty() ? "temperature" : attr;
            for (int t : temps) {
                JSONObject p = new JSONObject();
                try { p.put(a, t); } catch (Throwable ignored) { }
                add(out, nick + t + "度", svc, entity, p);
            }
        }

        // 5) 动作类
        String action = r.optString("actionService", "");
        if (ACTION_CN.containsKey(action)) {
            add(out, nick + ACTION_CN.get(action), action, entity, null);
        }
    }

    /** 实体 object_id 里的功能关键词 -> 中文（HA original_name 拿不到时的兜底）。*/
    private static final String[][] ENTITY_WORDS = {
            {"qiang_xiao_jing_hua", "强效净化"},
            {"jia_quan", "甲醛"},
            {"shui_mian", "睡眠"},
            {"tong_suo", "童锁"},
            {"qing_jie", "清洁"},
    };

    /** caseMap 里的实体名可读版本；优先内置表，避免依赖 HA 实时查询。*/
    private static String haNameOf(String entity) {
        if (MODE_CN.containsKey(entity)) return MODE_CN.get(entity);
        if (entity == null) return "";
        String e = entity.toLowerCase(java.util.Locale.ROOT);
        for (String[] w : ENTITY_WORDS) {
            if (e.contains(w[0])) return w[1];
        }
        return "";
    }

    /** 生成并写入 VoiceRuleStore（Provider），返回条数；失败返回 -1。*/
    /**
     * 生成前先留一份旧口令表：自动生成会整表覆盖，用户手工补过的口令不能无声丢掉。
     * 备份落在模块自己的 files/ 目录（界面进程可写，不需要 root）；保留最近两份，
     * 需要恢复时从 files/voice.backup.json（或 .prev.json）取回即可。
     */
    private static void backupExistingRules(Context ctx) {
        try {
            String old = ConfigChannel.providerGet(ctx, VoiceRuleStore.CALL_GET_VOICE, null);
            if (old == null || old.trim().isEmpty()) {
                old = ConfigChannel.rootFile(VoiceRuleStore.FILE_VOICE);
            }
            if (old == null || old.trim().isEmpty()) return;
            java.io.File dir = ctx.getFilesDir();
            java.io.File cur = new java.io.File(dir, "voice.backup.json");
            java.io.File prev = new java.io.File(dir, "voice.backup.prev.json");
            if (cur.isFile()) {
                if (prev.exists()) prev.delete();
                cur.renameTo(prev);
            }
            java.io.FileOutputStream out = new java.io.FileOutputStream(cur);
            try {
                out.write(old.getBytes("UTF-8"));
            } finally {
                out.close();
            }
            Log.v(TAG + " 旧口令表已备份到 files/voice.backup.json");
            CallLog.record(ctx, "VOICEGEN", null, "voice", "生成前备份", "旧口令表已留存",
                    "BACKUP OK", 0L, "backup");
        } catch (Throwable t) {
            Log.w(TAG + " 旧口令表备份失败: " + t);
        }
    }

    public static int generateAndInstall(Context ctx) {
        return generateAndInstall(ctx, null);
    }

    /** notesOut 非 null 时带回生成备注（含 v330 口令冲突提示），供界面弹窗展示。 */
    public static int generateAndInstall(Context ctx, List<String> notesOut) {
        return generateAndInstall(ctx, notesOut, false);
    }

    /** @param merge 见 {@link #generate(Context, boolean)} */
    public static int generateAndInstall(Context ctx, List<String> notesOut, boolean merge) {
        Result r = generate(ctx, merge);
        if (notesOut != null && r.notes != null) notesOut.addAll(r.notes);
        if (!r.ok()) {
            Log.w(TAG + " 生成失败，未写入: " + (r.notes.isEmpty() ? "" : r.notes.get(0)));
            return -1;
        }
        // v570：生成是全量重建，原来每条上的 enabled 不会跟过来；这里按「口令 + 目标签名」
        // 把停用状态回填，避免用户停用过的口令在重新生成后静默复活。
        final String oldJson = readCurrentVoiceJson(ctx);
        final String outJson = VoiceRuleEdit.preserveDisabled(oldJson, r.json);
        final int keptOff = VoiceRuleEdit.countDisabled(outJson);
        backupExistingRules(ctx);
        boolean ok = VoiceRuleStore.write(ctx, outJson);
        if (ok) VoiceRuleStore.notifyChanged(ctx);
        Log.v(TAG + " 写入 " + (ok ? "成功" : "失败") + " rules=" + r.count
                + (keptOff > 0 ? "，保留 " + keptOff + " 条停用" : ""));
        try {
            CallLog.record(ctx, "VOICEGEN", null, "voice", "自动生成",
                    "生成 " + r.count + " 条" + (keptOff > 0 ? "（保留 " + keptOff + " 条停用）" : ""),
                    ok ? "WRITE OK" : "WRITE FAIL", 0L, "autogen");
            // 冲突也进调用流水：诊断包里能看到「口令冲突」记录，不只靠弹窗一闪而过
            for (String n : r.notes) {
                if (n != null && n.startsWith("⚠ 口令冲突")) {
                    CallLog.record(ctx, "VOICEGEN", null, "voice", "口令冲突", n,
                            "CONFLICT", 0L, "autogen");
                }
            }
        } catch (Throwable ignored) {
        }
        return ok ? r.count : -1;
    }
}

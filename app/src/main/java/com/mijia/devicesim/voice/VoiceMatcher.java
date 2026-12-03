package com.mijia.devicesim.voice;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 语音口令模糊匹配（可选增强，下发链路不变）。
 *
 * <p>分四层，越靠前越可信：
 * <ol>
 *   <li>精确包含：原文直接含口令（保持旧行为，最高优先级）；</li>
 *   <li>语序颠倒：「除醛仪打开」与口令「打开除醛仪」等价，动作词需在口令首尾且与主体相邻；</li>
 *   <li>归一化包含：去空格标点 / 全角转半角 / 中文数字转阿拉伯 / 同音字归一后再包含；</li>
 *   <li>受限编辑距离：整句里找与口令最接近的滑窗子串，允许 1~2 个字差异。</li>
 * </ol>
 *
 * <p>三道保护闸，避免「更人性化」变成「误触发真设备」：
 * <ul>
 *   <li>数字序列必须完全一致 —— 26 度绝不会被听成 24 度；</li>
 *   <li>反义词对必须一致 —— 打开不会被判成关闭、制冷不会被判成制热；</li>
 *   <li>疑问句 / 否定句不做模糊触发 —— 「除醛仪打开了吗」「别打开除醛仪」不执行；</li>
 *   <li>最佳分数并列多个候选时直接放弃 —— 有歧义宁可不触发；</li>
 *   <li>同长口令若指向不同动作（同口令两台设备、不同 payload）直接放弃 ——
 *       再也不会静默取第一条而误控真设备（v330）。</li>
 * </ul>
 */
public final class VoiceMatcher {
    private VoiceMatcher() {
    }

    /** 一次匹配的结果。 */
    public static final class Match {
        public final VoiceRuleStore.Rule rule;
        /** 精确 / 归一化 / 模糊 / 默认指令 */
        public final String way;
        /** 编辑距离；精确与归一化为 0 */
        public final int distance;
        /** v333：经默认指令改派时，记录改写成的目标口令；普通命中为 null。 */
        public final String via;

        Match(VoiceRuleStore.Rule rule, String way, int distance) {
            this(rule, way, distance, null);
        }

        Match(VoiceRuleStore.Rule rule, String way, int distance, String via) {
            this.rule = rule;
            this.way = way;
            this.distance = distance;
            this.via = via;
        }

        public boolean fuzzy() {
            return distance > 0 || "归一化".equals(way);
        }
    }

    /**
     * 供界面「试一句」自测使用：能区分「没命中」和「有歧义被拦下」，
     * 普通 match() 两者都返回 null，用户会以为口令没生效。
     */
    public static final class Probe {
        public enum Kind { HIT, MISS, CONFLICT }

        public final Kind kind;
        public final Match match;
        /** 仅 CONFLICT 时有值：哪些口令冲突、为什么拦下。 */
        public final String detail;

        private Probe(Kind kind, Match match, String detail) {
            this.kind = kind;
            this.match = match;
            this.detail = detail;
        }

        public boolean conflict() {
            return kind == Kind.CONFLICT;
        }

        static Probe hit(Match m) {
            return new Probe(Kind.HIT, m, null);
        }

        static Probe miss() {
            return new Probe(Kind.MISS, null, null);
        }

        static Probe conflict(String detail) {
            return new Probe(Kind.CONFLICT, null, detail);
        }
    }

    /** 常见同音 / 近音字组：组内字统一映射到组首字，覆盖小爱 ASR 高频听错场景。 */
    private static final String[][] HOMOPHONE_GROUPS = {
            {"醛", "全", "泉", "权"}, {"除", "厨", "楚"}, {"卧", "握", "窝"},
            {"次", "刺"}, {"客", "课"}, {"厅", "听"}, {"书", "叔"}, {"房", "防"},
            {"主", "住"}, {"智", "至"}, {"效", "校", "笑"}, {"净", "静"},
            {"化", "花"}, {"扫", "嫂"}, {"机", "鸡"}, {"开", "凯"}, {"关", "观"},
            {"停", "婷"}, {"止", "只", "指"}, {"排", "牌"}, {"风", "封"},
            {"能", "嫩"}, {"模", "膜"}, {"式", "事", "是"}, {"睡", "税", "水"},
            {"母", "亩"}, {"婴", "英"}, {"冷", "愣"}, {"热", "惹"},
            {"湿", "诗", "师"}, {"送", "松"}, {"自", "字"}, {"动", "洞"},
            {"爆", "暴"}, {"炒", "吵"}, {"档", "挡"}, {"弱", "若"},
            {"强", "墙", "抢"}, {"音", "印"}, {"回", "汇"}, {"充", "冲"},
            {"定", "订"}, {"位", "卫"}, {"制", "治"}
    };

    private static final Map<Character, Character> HOMOPHONE = new HashMap<Character, Character>();

    static {
        for (String[] group : HOMOPHONE_GROUPS) {
            if (group.length == 0) continue;
            char standard = group[0].charAt(0);
            for (String word : group) {
                for (int i = 0; i < word.length(); i++) {
                    HOMOPHONE.put(word.charAt(i), standard);
                }
            }
        }
    }

    /** 反义词对：phrase 含 A 而原文含 B（或反之）时一律拒绝。先经动作词归一。 */
    private static final String[][] OPPOSITES = {
            {"打开", "关闭"}, {"开始", "停止"}, {"制冷", "制热"}, {"强", "弱"}
    };

    /**
     * 可颠倒语序的动作词，组内是同义说法（关掉≈关闭）。只在动作词位于口令首尾时启用，
     * 「空调设为26度」这类中间动词不会被拦腰截断。
     */
    private static final String[][] ACTION_GROUPS = {
            {"打开", "开启", "开了"},
            {"关闭", "关掉", "关了"},
            {"启动", "开动"},
            {"停止", "停下"},
            {"开始"},
            {"暂停"}
    };

    /** 精确层也拦的硬否定 / 明确疑问句（不含「吧」，礼貌祈使仍是有效指令）。 */
    private static final String[] EXACT_BLOCKERS = {
            "别", "不要", "不用", "不可以", "吗", "呢", "？", "?"
    };

    /** 模糊层一律不触发的疑问 / 否定语气，避免把提问或禁止当成指令。 */
    private static final String[] FUZZY_BLOCKERS = {
            "吗", "呢", "吧", "能不能", "可不可以", "是不是", "是否",
            "别", "不要", "不用", "不可以"
    };

    /**
     * 在当前口令表里找一句话的最佳匹配。
     *
     * @return 命中结果；未命中或有歧义返回 null
     */
    public static Match match(String text, List<VoiceRuleStore.Rule> rules) {
        return match(text, rules, null);
    }

    /**
     * v333：带默认指令的完整解析，运行时下发与界面「试一句」共用这一条链路。
     *
     * <p>默认指令（喊 A 执行 B）必须参与匹配本身，而不是等匹配出结果后再改派。
     * 否则 A 若恰好与别的口令字面撞车（如「打开除醛仪」同时有电源和风速两条），
     * 冲突检测会先把 A 拦下，改派代码根本没机会执行——这正是 v331/v332 的失效根因。
     *
     * <p>流程：先把默认指令的 key 当成"虚拟口令"参与匹配，找到唯一匹配的 key 后，
     * 把它映射到的目标口令当成新文本再走一遍完整匹配（含模糊与别名）。
     * 任何一步出现歧义都不改派，退回原文匹配，保证安全。
     *
     * @param defaults 喊的口令 -> 执行的口令；可为 null
     */
    public static Probe resolve(String text, List<VoiceRuleStore.Rule> rules,
                                Map<String, List<String>> aliases,
                                Map<String, String> defaults) {
        Probe plain = probe(text, rules, aliases);
        if (defaults == null || defaults.isEmpty() || text == null) return plain;

        // 1) 把默认指令的 key 包成虚拟规则，用同一套四层匹配找"用户喊的是哪条默认指令"。
        //    key 允许带"打开"等词，也允许和真实口令字面相同（正是撞车场景）。
        List<VoiceRuleStore.Rule> keyRules = new ArrayList<VoiceRuleStore.Rule>();
        final Map<String, String> keyToTarget = new HashMap<String, String>();
        for (Map.Entry<String, String> e : defaults.entrySet()) {
            String k = e.getKey() == null ? "" : e.getKey().trim();
            String v = e.getValue() == null ? "" : e.getValue().trim();
            if (k.isEmpty() || v.isEmpty()) continue;
            // 用不可能与真实实体重名的占位目标，保证 key 只作为匹配载体、不会下发
            keyRules.add(new VoiceRuleStore.Rule(k, "__default_key__", "__default_key__", null, null));
            keyToTarget.put(k, v);
        }
        if (keyRules.isEmpty()) return plain;
        Match keyHit = matchCore(text, keyRules, null);
        if (keyHit == null && aliases != null && !aliases.isEmpty()) {
            String substituted = applyAliases(text, aliases);
            if (!substituted.equals(text)) keyHit = matchCore(substituted, keyRules, null);
        }
        if (keyHit == null) return plain;

        // 2) 找到 key 后，用它的目标口令当新文本，走完整匹配（模糊/别名都生效）。
        String targetPhrase = keyToTarget.get(keyHit.rule.phrase);
        if (targetPhrase == null || targetPhrase.trim().isEmpty()) return plain;
        StringBuilder conflict = new StringBuilder();
        Match target = matchCore(targetPhrase, rules, conflict);
        if (conflict.length() > 0 || target == null) return plain; // 目标找不到/有歧义，不改派

        return Probe.hit(new Match(target.rule, "默认指令", 0, targetPhrase));
    }

    /**
     * 带解释的匹配探测（只用于界面自测，不改变下发链路）。
     * 命中 / 未命中 / 同口令歧义被拦 三种结果都会明确返回，
     * 方便用户在「试一句」里直接看出冲突口令为什么不会执行。
     */
    public static Probe probe(String text, List<VoiceRuleStore.Rule> rules,
                              Map<String, List<String>> aliases) {
        StringBuilder conflict = new StringBuilder();
        Match m = matchCore(text, rules, conflict);
        if (conflict.length() > 0) return Probe.conflict(conflict.toString());
        if (m != null) return Probe.hit(m);
        if (aliases != null && !aliases.isEmpty() && text != null) {
            String substituted = applyAliases(text, aliases);
            if (!substituted.equals(text)) {
                conflict.setLength(0);
                m = matchCore(substituted, rules, conflict);
                if (conflict.length() > 0) return Probe.conflict(conflict.toString());
                if (m != null) return Probe.hit(m);
            }
        }
        return Probe.miss();
    }

    /**
     * 带自定义设备别名的匹配（v201）。
     *
     * <p>别名是一组「规范名 → 叫法列表」，如 {@code 除醛仪 → [除全仪, 空气净化器]}。
     * 策略：原文先按原有四层匹配，只有没命中时才把文本里的别名替换成规范名再匹配一遍，
     * 保证别名不影响已验证的链路；命中的仍是原始 rule，下发照旧。
     *
     * @param aliases 可为 null；键为规范词，值为该设备的其它叫法
     */
    public static Match match(String text, List<VoiceRuleStore.Rule> rules,
                              Map<String, List<String>> aliases) {
        Match direct = matchCore(text, rules, null);
        if (direct != null) return direct;
        if (aliases == null || aliases.isEmpty() || text == null) return null;
        String substituted = applyAliases(text, aliases);
        if (substituted.equals(text)) return null;
        return matchCore(substituted, rules, null);
    }

    /** 把文本里出现的别名替换成规范词。长别名优先，避免短别名先替换造成错乱。 */
    static String applyAliases(String text, Map<String, List<String>> aliases) {
        if (text == null || aliases == null || aliases.isEmpty()) return text;
        List<String[]> pairs = new ArrayList<String[]>(); // {别名, 规范词}
        for (Map.Entry<String, List<String>> e : aliases.entrySet()) {
            String canon = e.getKey() == null ? "" : e.getKey().trim();
            if (canon.isEmpty() || e.getValue() == null) continue;
            for (String alias : e.getValue()) {
                if (alias == null || alias.trim().isEmpty() || alias.trim().equals(canon)) continue;
                pairs.add(new String[]{alias.trim(), canon});
            }
        }
        if (pairs.isEmpty()) return text;
        // 别名长的先替换，防止「净化器」抢在「空气净化器」前面
        Collections.sort(pairs, new java.util.Comparator<String[]>() {
            @Override
            public int compare(String[] a, String[] b) {
                int d = b[0].length() - a[0].length();
                return d != 0 ? d : a[0].compareTo(b[0]);
            }
        });
        String out = text;
        for (String[] p : pairs) {
            if (out.contains(p[0])) out = out.replace(p[0], p[1]);
        }
        return out;
    }

    /**
     * 原有的四层匹配主体，抽出来供别名兜底复用。
     *
     * @param conflictOut 非 null 时，精确层发现同口令指向不同动作会写入原因并直接返回 null；
     *                    下发链路传 null（行为和以前一样只是不触发），界面自测传缓冲区拿解释。
     */
    private static Match matchCore(String text, List<VoiceRuleStore.Rule> rules,
                                   StringBuilder conflictOut) {
        if (text == null || rules == null || rules.isEmpty()) return null;
        String raw = text.trim();
        if (raw.isEmpty()) return null;
        String tn = normalize(raw);
        if (tn.isEmpty()) return null;

        // 第一层：原始精确包含（旧行为；仅拦「别打开」「打开了吗」这类明确反向语气）
        // v330：以前同长口令命中多条时静默取第一条，两个「除醛仪」指令字面相同但动作不同
        // 就会误控。现在比较目标签名，指向不同动作一律放弃，不能让模糊层再兜回来。
        List<VoiceRuleStore.Rule> exactHits = new ArrayList<VoiceRuleStore.Rule>();
        int exactLen = -1;
        boolean hardBlocked = false;
        for (String b : EXACT_BLOCKERS) {
            if (raw.contains(b)) { hardBlocked = true; break; }
        }
        if (!hardBlocked && !mixedActions(raw)) {
            for (VoiceRuleStore.Rule r : rules) {
                if (!r.valid()) continue;
                if (!raw.contains(r.phrase)) continue;
                if (r.phrase.length() > exactLen) {
                    exactLen = r.phrase.length();
                    exactHits.clear();
                }
                if (r.phrase.length() == exactLen) exactHits.add(r);
            }
        }
        if (!exactHits.isEmpty()) {
            String sig = targetSig(exactHits.get(0));
            for (int i = 1; i < exactHits.size(); i++) {
                if (!sig.equals(targetSig(exactHits.get(i)))) {
                    if (conflictOut != null) {
                        StringBuilder phrases = new StringBuilder();
                        for (VoiceRuleStore.Rule r : exactHits) {
                            if (phrases.indexOf(r.phrase) >= 0) continue;
                            if (phrases.length() > 0) phrases.append(" / ");
                            phrases.append('「').append(r.phrase).append('」');
                        }
                        appendConflictLines(conflictOut,
                                "口令 " + phrases + " 指向不同动作，已阻止触发", exactHits);
                    }
                    return null;
                }
            }
            return new Match(exactHits.get(0), "精确", 0);
        }

        // 第 1.5 层：语序颠倒（「除醛仪打开」==「打开除醛仪」）。
        // 动作词必须在口令首尾、与主体相邻（最多隔两个语气字），且反义词/数字闸全过。
        List<VoiceRuleStore.Rule> revHits = new ArrayList<VoiceRuleStore.Rule>();
        for (VoiceRuleStore.Rule r : rules) {
            if (!r.valid()) continue;
            String pn = normalize(r.phrase);
            if (reorderPass(tn, pn)) revHits.add(r);
        }
        if (!revHits.isEmpty()) {
            VoiceRuleStore.Rule best = bestReorder(revHits, conflictOut);
            if (best != null) return new Match(best, "倒装", 0);
        }

        // 第三层：归一化包含（同音 / 中文数字 / 空格标点容错），仍过保护闸
        List<VoiceRuleStore.Rule> normHits = new ArrayList<VoiceRuleStore.Rule>();
        for (VoiceRuleStore.Rule r : rules) {
            if (!r.valid()) continue;
            String pn = normalize(r.phrase);
            if (pn.length() >= 2 && tn.contains(pn) && protectedPass(tn, pn)) normHits.add(r);
        }
        if (!normHits.isEmpty()) {
            // v330：归一化后字面相同的口令也必须比目标签名。否则「打开除全仪」
            // 虽在精确层躲开冲突，却会在这一层被某一条冲突口令悄悄兜回来。
            int bestLen = -1;
            List<VoiceRuleStore.Rule> top = new ArrayList<VoiceRuleStore.Rule>();
            for (VoiceRuleStore.Rule r : normHits) {
                int len = normalize(r.phrase).length();
                if (len > bestLen) {
                    bestLen = len;
                    top.clear();
                }
                if (len == bestLen) top.add(r);
            }
            String sig = targetSig(top.get(0));
            for (int i = 1; i < top.size(); i++) {
                if (!sig.equals(targetSig(top.get(i)))) {
                    if (conflictOut != null) {
                        appendConflictLines(conflictOut,
                                "同音 / 归一化后相同的口令指向不同动作，已阻止触发", top);
                    }
                    return null;
                }
            }
            return new Match(top.get(0), "归一化", 0);
        }

        // 第四层：受限编辑距离，取唯一最优（同时比较口令的倒装形式）
        Match best = null;
        int bestDistance = Integer.MAX_VALUE;
        boolean tie = false;
        for (VoiceRuleStore.Rule r : rules) {
            if (!r.valid()) continue;
            String pn = normalize(r.phrase);
            if (pn.length() < 2) continue;
            int d = minWindowDistance(tn, pn);
            String flipped = flipAction(pn);
            if (flipped != null) {
                int fd = minWindowDistance(tn, flipped);
                if (fd < d) d = fd;
            }
            if (d > threshold(pn.length())) continue;
            if (!protectedPass(tn, pn)) continue;
            if (d < bestDistance) {
                bestDistance = d;
                best = new Match(r, "模糊", d);
                tie = false;
            } else if (d == bestDistance) {
                tie = true;
            }
        }
        return tie ? null : best;
    }

    /** 给「试一句」列出每一条冲突口令各自指向什么，方便用户知道该改哪台设备。 */
    private static void appendConflictLines(StringBuilder out, String head,
                                            List<VoiceRuleStore.Rule> hits) {
        out.append(head).append("：\n");
        for (VoiceRuleStore.Rule r : hits) {
            String target = nz(r.service) + " / " + nz(r.entityId);
            if (r.hasLocalForward()) {
                target += " / 本地转发 " + r.localForward.optString("did", "");
            }
            out.append("  「").append(r.phrase).append("」→ ").append(target).append('\n');
        }
    }

    /** 目标签名：service + 实体 + 排序后的 payload + 本地转发目标。同签名才算同一条动作。 */
    private static String targetSig(VoiceRuleStore.Rule r) {
        return nz(r.service) + "|" + nz(r.entityId) + "|"
                + jsonSig(r.payload) + "|" + jsonSig(r.localForward);
    }

    private static String nz(String s) {
        return s == null ? "" : s.trim();
    }

    /** JSONObject 的键顺序在解析实现里可能不同，排序后再比较，避免把同一动作误判成冲突。 */
    private static String jsonSig(org.json.JSONObject o) {
        if (o == null || o.length() == 0) return "";
        List<String> keys = new ArrayList<String>();
        java.util.Iterator<String> it = o.keys();
        while (it.hasNext()) keys.add(it.next());
        Collections.sort(keys);
        StringBuilder b = new StringBuilder();
        for (String k : keys) {
            b.append(k).append('=').append(String.valueOf(o.opt(k))).append(';');
        }
        return b.toString();
    }

    private static int threshold(int phraseLength) {
        return phraseLength <= 8 ? 1 : 2;
    }

    private static VoiceRuleStore.Rule longest(List<VoiceRuleStore.Rule> list) {
        VoiceRuleStore.Rule best = list.get(0);
        for (VoiceRuleStore.Rule r : list) {
            if (r.phrase.length() > best.phrase.length()) best = r;
        }
        return best;
    }

    /** 保护闸：疑问/否定语气、数字一致、反义词不串；歧义由调用方处理。 */
    private static boolean protectedPass(String text, String phrase) {
        if (blockedTone(text)) return false;
        if (!digits(text).equals(digits(phrase))) return false;
        String tc = canonicalActions(text);
        String pc = canonicalActions(phrase);
        for (String[] pair : OPPOSITES) {
            boolean pa = pc.contains(pair[0]);
            boolean pb = pc.contains(pair[1]);
            boolean ta = tc.contains(pair[0]);
            boolean tb = tc.contains(pair[1]);
            if ((pa && tb) || (pb && ta)) return false;
        }
        return true;
    }

    private static boolean blockedTone(String text) {
        for (String b : FUZZY_BLOCKERS) {
            if (text.contains(b)) return true;
        }
        return false;
    }

    /** 同一句里同时出现开/关（或开始/停止）等互斥动作，整句放弃，防止串台。 */
    private static boolean mixedActions(String text) {
        String tc = canonicalActions(normalize(text));
        for (String[] pair : OPPOSITES) {
            if (tc.contains(pair[0]) && tc.contains(pair[1])) return true;
        }
        return false;
    }

    /** 同义动作词归一：关掉/关了 -> 关闭，开启/开了 -> 打开。长词优先，避免子串误替换。 */
    private static String canonicalActions(String s) {
        String out = s;
        for (String[] group : ACTION_GROUPS) {
            String canonical = group[0];
            for (int i = group.length - 1; i >= 1; i--) {
                if (!group[i].equals(canonical)) out = out.replace(group[i], canonical);
            }
        }
        return out;
    }

    /**
     * 语序颠倒闸：口令首尾是动作词，正文里该动作词与主体相邻（最多隔 2 个语气字），
     * 且通过疑问/否定、数字、反义词保护。返回 true 才允许进入倒装候选。
     */
    private static boolean reorderPass(String text, String phrase) {
        if (text.length() < 3 || phrase.length() < 3) return false;
        if (blockedTone(text)) return false;
        String tc = canonicalActions(text);
        String pc = canonicalActions(phrase);
        // 数字闸只在口令本身带数字时严格，避免「主卧空调打开，26度」被无关数字误杀
        if (!digits(pc).isEmpty() && !digits(tc).equals(digits(pc))) return false;
        for (String[] pair : OPPOSITES) {
            boolean pa = pc.contains(pair[0]);
            boolean pb = pc.contains(pair[1]);
            boolean ta = tc.contains(pair[0]);
            boolean tb = tc.contains(pair[1]);
            if ((pa && tb) || (pb && ta)) return false;
        }

        String[] group = null;
        String core = null;
        for (String[] g : ACTION_GROUPS) {
            for (String w : g) {
                if (pc.startsWith(w) && pc.length() > w.length() + 1) {
                    group = g;
                    core = pc.substring(w.length());
                    break;
                }
                if (pc.endsWith(w) && pc.length() > w.length() + 1) {
                    group = g;
                    core = pc.substring(0, pc.length() - w.length());
                    break;
                }
            }
            if (group != null) break;
        }
        if (group == null || core == null || core.length() < 2) return false;

        int from = 0;
        while (from <= tc.length() - core.length()) {
            int idx = tc.indexOf(core, from);
            if (idx < 0) return false;
            for (String w : group) {
                int before = tc.lastIndexOf(w, idx);
                if (before >= 0 && idx - (before + w.length()) <= 2) return true;
                int after = tc.indexOf(w, idx + core.length());
                if (after >= 0 && after - (idx + core.length()) <= 2) return true;
            }
            from = idx + 1;
        }
        return false;
    }

    /** 动作词首尾互换：打开除醛仪 -> 除醛仪打开；除醛仪打开 -> 打开除醛仪。 */
    private static String flipAction(String phrase) {
        String pc = canonicalActions(phrase);
        for (String[] g : ACTION_GROUPS) {
            for (String w : g) {
                if (pc.startsWith(w) && pc.length() > w.length() + 1) {
                    return pc.substring(w.length()) + w;
                }
                if (pc.endsWith(w) && pc.length() > w.length() + 1) {
                    return w + pc.substring(0, pc.length() - w.length());
                }
            }
        }
        return null;
    }

    /** 倒装候选中优先「主体最长」的那条；主体长度并列但目标不同就放弃，防误触发。 */
    private static VoiceRuleStore.Rule bestReorder(List<VoiceRuleStore.Rule> hits,
                                                    StringBuilder conflictOut) {
        VoiceRuleStore.Rule best = null;
        int bestLen = -1;
        boolean ambiguous = false;
        for (VoiceRuleStore.Rule r : hits) {
            String pc = canonicalActions(normalize(r.phrase));
            int len = pc.length();
            for (String[] g : ACTION_GROUPS) {
                for (String w : g) {
                    if (pc.startsWith(w)) len -= w.length();
                    else if (pc.endsWith(w)) len -= w.length();
                }
            }
            if (len > bestLen) {
                bestLen = len;
                best = r;
                ambiguous = false;
            } else if (len == bestLen && best != null
                    && !targetSig(r).equals(targetSig(best))) {
                // v330：原来只比 phrase 字面，同口令两台设备会因为字面相同而漏判，
                // 「除醛仪打开」照样静默取第一条。改为比动作目标。
                ambiguous = true;
            }
        }
        if (ambiguous) {
            if (conflictOut != null) {
                appendConflictLines(conflictOut,
                        "倒装口令指向不同动作，已阻止触发", hits);
            }
            return null;
        }
        return best;
    }

    /** 去空格标点、全角转半角、中文数字转阿拉伯、同音字归一。 */
    static String normalize(String s) {
        if (s == null) return "";
        StringBuilder a = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= 0xFF01 && c <= 0xFF5E) c = (char) (c - 0xFEE0); // 全角 -> 半角
            else if (c == 0x3000) c = ' ';
            if (Character.isLetterOrDigit(c)) a.append(c);
        }
        String b = convertChineseNumbers(a.toString());
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < b.length(); i++) {
            char c = b.charAt(i);
            Character hom = HOMOPHONE.get(c);
            out.append(hom == null ? c : hom.charValue());
        }
        return out.toString();
    }

    /** "二十六度" / "二六度" -> "26度"，只影响数字串本身。 */
    private static String convertChineseNumbers(String s) {
        StringBuilder out = new StringBuilder();
        int i = 0;
        while (i < s.length()) {
            char c = s.charAt(i);
            if (isChineseDigit(c)) {
                int j = i;
                StringBuilder buf = new StringBuilder();
                while (j < s.length() && (isChineseDigit(s.charAt(j)) || s.charAt(j) == '十')) {
                    buf.append(s.charAt(j));
                    j++;
                }
                out.append(chineseToArabic(buf.toString()));
                i = j;
            } else {
                out.append(c);
                i++;
            }
        }
        return out.toString();
    }

    private static boolean isChineseDigit(char c) {
        return c == '零' || c == '〇' || c == '一' || c == '二' || c == '两' || c == '三'
                || c == '四' || c == '五' || c == '六' || c == '七' || c == '八' || c == '九';
    }

    private static int digitValue(char c) {
        if (c == '零' || c == '〇') return 0;
        if (c == '一') return 1;
        if (c == '二' || c == '两') return 2;
        if (c == '三') return 3;
        if (c == '四') return 4;
        if (c == '五') return 5;
        if (c == '六') return 6;
        if (c == '七') return 7;
        if (c == '八') return 8;
        if (c == '九') return 9;
        return 0;
    }

    private static String chineseToArabic(String t) {
        if ("十".equals(t)) return "10";
        int pos = t.indexOf('十');
        if (pos >= 0) {
            int tens = pos == 0 ? 1 : digitValue(t.charAt(pos - 1));
            int ones = pos == t.length() - 1 ? 0 : digitValue(t.charAt(pos + 1));
            return String.valueOf(tens * 10 + ones);
        }
        if (t.length() == 1) return String.valueOf(digitValue(t.charAt(0)));
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < t.length(); i++) b.append(digitValue(t.charAt(i)));
        return b.toString();
    }

    private static String digits(String s) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            if (Character.isDigit(s.charAt(i))) b.append(s.charAt(i));
        }
        return b.toString();
    }

    /** 在整句里滑动窗口，找与口令编辑距离最小的子串。 */
    private static int minWindowDistance(String text, String phrase) {
        int len = phrase.length();
        int min = Integer.MAX_VALUE;
        int lo = Math.max(1, len - 2);
        int hi = Math.min(text.length(), len + 2);
        for (int w = lo; w <= hi; w++) {
            for (int i = 0; i + w <= text.length(); i++) {
                int d = editDistance(text.substring(i, i + w), phrase);
                if (d < min) min = d;
            }
        }
        return min;
    }

    private static int editDistance(String a, String b) {
        int n = a.length();
        int m = b.length();
        if (n == 0) return m;
        if (m == 0) return n;
        int[] prev = new int[m + 1];
        int[] cur = new int[m + 1];
        for (int j = 0; j <= m; j++) prev[j] = j;
        for (int i = 1; i <= n; i++) {
            cur[0] = i;
            for (int j = 1; j <= m; j++) {
                int cost = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
                cur[j] = Math.min(Math.min(prev[j] + 1, cur[j - 1] + 1), prev[j - 1] + cost);
            }
            int[] tmp = prev;
            prev = cur;
            cur = tmp;
        }
        return prev[m];
    }
}

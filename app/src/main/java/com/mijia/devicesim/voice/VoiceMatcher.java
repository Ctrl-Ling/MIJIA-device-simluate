package com.mijia.devicesim.voice;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 语音口令模糊匹配（可选增强，下发链路不变）。
 *
 * <p>分三层，越靠前越可信：
 * <ol>
 *   <li>精确包含：原文直接含口令（保持旧行为，最高优先级）；</li>
 *   <li>归一化包含：去空格标点 / 全角转半角 / 中文数字转阿拉伯 / 同音字归一后再包含；</li>
 *   <li>受限编辑距离：整句里找与口令最接近的滑窗子串，允许 1~2 个字差异。</li>
 * </ol>
 *
 * <p>三道保护闸，避免「更人性化」变成「误触发真设备」：
 * <ul>
 *   <li>数字序列必须完全一致 —— 26 度绝不会被听成 24 度；</li>
 *   <li>反义词对必须一致 —— 打开不会被判成关闭、制冷不会被判成制热；</li>
 *   <li>最佳分数并列多个候选时直接放弃 —— 有歧义宁可不触发。</li>
 * </ul>
 */
public final class VoiceMatcher {
    private VoiceMatcher() {
    }

    /** 一次匹配的结果。 */
    public static final class Match {
        public final VoiceRuleStore.Rule rule;
        /** 精确 / 归一化 / 模糊 */
        public final String way;
        /** 编辑距离；精确与归一化为 0 */
        public final int distance;

        Match(VoiceRuleStore.Rule rule, String way, int distance) {
            this.rule = rule;
            this.way = way;
            this.distance = distance;
        }

        public boolean fuzzy() {
            return distance > 0 || "归一化".equals(way);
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

    /** 反义词对：phrase 含 A 而原文含 B（或反之）时一律拒绝。 */
    private static final String[][] OPPOSITES = {
            {"打开", "关闭"}, {"开始", "停止"}, {"制冷", "制热"}, {"强", "弱"}
    };

    /**
     * 在当前口令表里找一句话的最佳匹配。
     *
     * @return 命中结果；未命中或有歧义返回 null
     */
    public static Match match(String text, List<VoiceRuleStore.Rule> rules) {
        if (text == null || rules == null || rules.isEmpty()) return null;
        String raw = text.trim();
        if (raw.isEmpty()) return null;
        String tn = normalize(raw);
        if (tn.isEmpty()) return null;

        // 第一层：原始精确包含（完全保持旧行为，包括倒装的多口令场景）
        VoiceRuleStore.Rule exact = null;
        for (VoiceRuleStore.Rule r : rules) {
            if (!r.valid()) continue;
            if (raw.contains(r.phrase)) {
                if (exact == null || r.phrase.length() > exact.phrase.length()) exact = r;
            }
        }
        if (exact != null) return new Match(exact, "精确", 0);

        // 第二层：归一化包含（同音 / 中文数字 / 空格标点容错），仍过保护闸
        List<VoiceRuleStore.Rule> normHits = new ArrayList<VoiceRuleStore.Rule>();
        for (VoiceRuleStore.Rule r : rules) {
            if (!r.valid()) continue;
            String pn = normalize(r.phrase);
            if (pn.length() >= 2 && tn.contains(pn) && protectedPass(tn, pn)) normHits.add(r);
        }
        if (!normHits.isEmpty()) {
            VoiceRuleStore.Rule best = longest(normHits);
            return new Match(best, "归一化", 0);
        }

        // 第三层：受限编辑距离，取唯一最优
        Match best = null;
        int bestDistance = Integer.MAX_VALUE;
        boolean tie = false;
        for (VoiceRuleStore.Rule r : rules) {
            if (!r.valid()) continue;
            String pn = normalize(r.phrase);
            if (pn.length() < 2) continue;
            int d = minWindowDistance(tn, pn);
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

    /** 三道保护闸：数字一致、反义词不串、无歧义由调用方处理。 */
    private static boolean protectedPass(String text, String phrase) {
        if (!digits(text).equals(digits(phrase))) return false;
        for (String[] pair : OPPOSITES) {
            boolean pa = phrase.contains(pair[0]);
            boolean pb = phrase.contains(pair[1]);
            boolean ta = text.contains(pair[0]);
            boolean tb = text.contains(pair[1]);
            if ((pa && tb) || (pb && ta)) return false;
        }
        return true;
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

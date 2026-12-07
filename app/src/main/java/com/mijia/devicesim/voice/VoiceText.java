package com.mijia.devicesim.voice;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 语音文本归一化。所有方法都是纯函数，不依赖 Android 与 org.json，
 * 所以可以直接在 JVM 上跑单测（{@code app/src/test/.../VoiceTextTest}）。
 *
 * <p>这里收纳的是「一句话怎么变成可比较的串」这一层：
 * 全角转半角、去标点空格、中文数字转阿拉伯、同音字归一、动作词同义、设备别名替换。
 * 匹配算法本身（四层 + 五道闸）留在 {@link VoiceMatcher}，避免这层被业务逻辑污染。
 */
public final class VoiceText {

    private VoiceText() {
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

    /**
     * 可颠倒语序的动作词，组内是同义说法（关掉≈关闭）。只在动作词位于口令首尾时启用，
     * 「空调设为26度」这类中间动词不会被拦腰截断。
     */
    public static final String[][] ACTION_GROUPS = {
            {"打开", "开启", "开了"},
            {"关闭", "关掉", "关了"},
            {"启动", "开动"},
            {"停止", "停下"},
            {"开始"},
            {"暂停"}
    };

    /** 去空格标点、全角转半角、中文数字转阿拉伯、同音字归一。 */
    public static String normalize(String s) {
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

    /** 只留数字。保护闸用它判断「26 度」不会被当成「24 度」。 */
    public static String digits(String s) {
        if (s == null) return "";
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            if (Character.isDigit(s.charAt(i))) b.append(s.charAt(i));
        }
        return b.toString();
    }

    /** 同义动作词归一：关掉/关了 -> 关闭，开启/开了 -> 打开。长词优先，避免子串误替换。 */
    public static String canonicalActions(String s) {
        String out = s == null ? "" : s;
        for (String[] group : ACTION_GROUPS) {
            String canonical = group[0];
            for (int i = group.length - 1; i >= 1; i--) {
                if (!group[i].equals(canonical)) out = out.replace(group[i], canonical);
            }
        }
        return out;
    }

    /**
     * 把文本里出现的别名替换成规范词。长别名优先，避免「净化器」抢在「空气净化器」前面。
     *
     * @param aliases 规范词 -> 其它叫法；可为 null
     */
    public static String applyAliases(String text, Map<String, List<String>> aliases) {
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
}

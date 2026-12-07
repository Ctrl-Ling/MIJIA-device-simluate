/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-07 11:40:00 +08:00
 */
package com.mijia.devicesim.voice;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * v428：口令字面撞车时的改名算法，从 VoiceAutoGen 抽出来做纯函数。
 *
 * <p>原来的实现埋在生成器里、依赖 {@code Log}/{@code Rule}，JVM 单测碰不到；
 * 而这段逻辑一旦回归，用户看到的是「口令全冲突、点了不触发」，
 * 比任何界面错位都严重，所以必须能离线测。
 *
 * <p>判定顺序：同口令的一组里先挑「设备名本来就没被简称折叠过」的那条保原口令
 * （主卧空调 保留给挂机），其余依次补：
 * ① 设备全名比简称多出来的那截（主卧空调 → 主卧中央空调）
 * ② 实体功能词（强效净化）
 * ③ 序号兜底（+2、+3…，跳过已被占用的）
 */
public final class PhraseDisambiguator {

    /** 一条待改名的口令：原名、设备原始名、设备简称、实体可读名。*/
    public static final class Item {
        public String phrase;
        public final String rawName;
        public final String nick;
        public final String label;

        public Item(String phrase, String rawName, String nick, String label) {
            this.phrase = phrase;
            this.rawName = rawName == null ? "" : rawName;
            this.nick = nick == null ? "" : nick;
            this.label = label == null ? "" : label;
        }
    }

    private PhraseDisambiguator() {
    }

    /**
     * 就地改名，返回给用户看的改动清单（「旧」→「新」）。
     * 口令本身不冲突时返回空列表，items 原样不动。
     */
    public static List<String> disambiguate(List<Item> items) {
        List<String> fixed = new ArrayList<String>();
        if (items == null || items.isEmpty()) return fixed;

        Map<String, List<Item>> byPhrase = new LinkedHashMap<String, List<Item>>();
        for (Item it : items) {
            List<Item> g = byPhrase.get(it.phrase);
            if (g == null) {
                g = new ArrayList<Item>();
                byPhrase.put(it.phrase, g);
            }
            g.add(it);
        }

        Set<String> used = new LinkedHashSet<String>(byPhrase.keySet());
        for (Map.Entry<String, List<Item>> e : byPhrase.entrySet()) {
            List<Item> group = e.getValue();
            if (group.size() < 2) continue;

            Item keep = null;
            for (Item it : group) {
                if (it.rawName.equals(it.nick)) {
                    keep = it;
                    break;
                }
            }
            if (keep == null) keep = group.get(0);

            int seq = 1;
            for (Item it : group) {
                if (it == keep) continue;
                String np = null;

                // ① 设备全名比简称多出来的那截
                if (!it.nick.isEmpty() && !it.rawName.equals(it.nick) && it.phrase.contains(it.nick)) {
                    String cand = it.phrase.replaceFirst(Pattern.quote(it.nick),
                            Matcher.quoteReplacement(it.rawName));
                    if (!used.contains(cand)) np = cand;
                }
                // ② 实体功能词
                if (np == null && !it.label.isEmpty() && !it.phrase.contains(it.label)) {
                    String cand = it.phrase + it.label;
                    if (!used.contains(cand)) np = cand;
                }
                // ③ 序号兜底
                if (np == null) {
                    String cand;
                    do {
                        seq++;
                        cand = it.phrase + seq;
                    } while (used.contains(cand));
                    np = cand;
                }
                fixed.add("「" + it.phrase + "」→「" + np + "」");
                it.phrase = np;
                used.add(np);
            }
        }
        return fixed;
    }
}

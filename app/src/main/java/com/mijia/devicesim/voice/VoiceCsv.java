/*
 * Author: WorkBuddy
 * Last Modified At: 2026-12-07 12:10:00 +08:00
 */
package com.mijia.devicesim.voice;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 语音口令表的「可读表」形态：一行一条口令，五列
 * {@code 口令,服务,HA实体,参数,本地转发,启用}（v569 加最后一列，老表缺列时默认启用）。
 *
 * <p>存在的理由只有一个：口令表要能交给别人改。JSON 里全是 {@code 2:1} 属性键和
 * payload 嵌套，别人看不懂；CSV 用 Excel / WPS 就能逐行核。既然导出了，就必须能导回来，
 * 否则「别人改完发给你」这一步就会卡在手工拼 JSON。
 *
 * <p>本类只做纯字符串运算（不碰 Android、不碰 org.json），JSON 与行的互转留在
 * {@code VoiceRulesPage}，这样 CSV 的解析、生成、差异统计都能在 JVM 单测里跑。
 */
public final class VoiceCsv {

    private VoiceCsv() {
    }

    public static final String HEADER = "口令,服务,HA实体,参数,本地转发,启用";

    /** 带 BOM：Excel 双击打开中文不乱码。*/
    public static String build(List<Row> rows) {
        StringBuilder sb = new StringBuilder("\ufeff").append(HEADER).append("\r\n");
        if (rows != null) {
            for (Row r : rows) {
                if (r == null || r.phrase == null || r.phrase.trim().isEmpty()) continue;
                sb.append(cell(r.phrase)).append(',')
                        .append(cell(r.service)).append(',')
                        .append(cell(r.entity)).append(',')
                        .append(cell(r.payload)).append(',')
                        .append(cell(r.localForward)).append(',')
                        .append(cell(r.enabled ? "1" : "0")).append("\r\n");
            }
        }
        return sb.toString();
    }

    private static String cell(String v) {
        if (v == null) return "\"\"";
        return "\"" + v.replace("\"", "\"\"") + "\"";
    }

    /**
     * 解析可读表。容忍 BOM、CRLF、空行、字段里的逗号与换行（引号内），
     * 也容忍别人用 Excel 存成不带引号的朴素 CSV（没有引号就按逗号切）。
     */
    public static List<Row> parse(String csv) {
        List<Row> out = new ArrayList<Row>();
        if (csv == null || csv.trim().isEmpty()) return out;
        String text = csv;
        if (text.startsWith("\ufeff")) text = text.substring(1);
        String[] lines = splitRecords(text);
        boolean first = true;
        for (String line : lines) {
            if (line == null || line.trim().isEmpty()) continue;
            List<String> cols = splitCells(line);
            if (first) {
                first = false;
                String head = cols.isEmpty() ? "" : cols.get(0).trim();
                // 表头行不当作口令；但也别把真口令误判成表头（只认前两列像不像表头）
                boolean looksHead = head.contains("口令") || head.contains("phrase")
                        || (cols.size() >= 2 && cols.get(1).trim().contains("服务"));
                if (looksHead) continue;
            }
            while (cols.size() < 6) cols.add("");
            Row r = new Row();
            r.phrase = cols.get(0).trim();
            r.service = cols.get(1).trim();
            r.entity = cols.get(2).trim();
            r.payload = cols.get(3).trim();
            r.localForward = cols.get(4).trim();
            // 第 6 列「启用」：1/是/空 = 启用，0/否 = 停用。老表没有这一列时按启用处理。
            String en = cols.get(5).trim().toLowerCase(java.util.Locale.ROOT);
            r.enabled = !("0".equals(en) || "false".equals(en) || "否".equals(en)
                    || "停用".equals(en) || "no".equals(en));
            if (r.phrase.isEmpty()) continue;
            out.add(r);
        }
        return out;
    }

    /** 按引号状态切记录：引号内的换行属于同一个单元格。*/
    private static String[] splitRecords(String text) {
        List<String> list = new ArrayList<String>();
        StringBuilder cur = new StringBuilder();
        boolean inQuote = false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '"') {
                inQuote = !inQuote;
                cur.append(c);
            } else if ((c == '\n' || c == '\r') && !inQuote) {
                if (c == '\r' && i + 1 < text.length() && text.charAt(i + 1) == '\n') i++;
                list.add(cur.toString());
                cur.setLength(0);
            } else {
                cur.append(c);
            }
        }
        if (cur.length() > 0) list.add(cur.toString());
        return list.toArray(new String[0]);
    }

    /** 切单元格：支持 "a,b" 与 "" 转义；没有引号时按逗号硬切。*/
    private static List<String> splitCells(String line) {
        List<String> cols = new ArrayList<String>();
        StringBuilder cur = new StringBuilder();
        boolean inQuote = false;
        boolean quoted = false;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (inQuote) {
                if (c == '"') {
                    if (i + 1 < line.length() && line.charAt(i + 1) == '"') {
                        cur.append('"');
                        i++;
                    } else {
                        inQuote = false;
                    }
                } else {
                    cur.append(c);
                }
            } else if (c == '"') {
                inQuote = true;
                quoted = true;
            } else if (c == ',') {
                cols.add(cur.toString());
                cur.setLength(0);
                quoted = false;
            } else {
                cur.append(c);
            }
        }
        cols.add(cur.toString());
        if (!quoted) {
            // 没引号的行：去掉每列首尾空白（Excel 朴素导出会带空格）
            for (int i = 0; i < cols.size(); i++) cols.set(i, cols.get(i).trim());
        }
        return cols;
    }

    /** 一行口令。身份 = 口令 + 目标（HA 三要素或本地转发 did），内容 = 参数 + 转发细节。*/
    public static final class Row {
        public String phrase = "";
        public String service = "";
        public String entity = "";
        public String payload = "";
        public String localForward = "";
        /** v569：这一条是否参与匹配（导出成「1/0」，老表缺这列时默认启用）。*/
        public boolean enabled = true;

        public static Row of(String phrase, String service, String entity,
                             String payload, String localForward) {
            Row r = new Row();
            r.phrase = phrase == null ? "" : phrase;
            r.service = service == null ? "" : service;
            r.entity = entity == null ? "" : entity;
            r.payload = payload == null ? "" : payload;
            r.localForward = localForward == null ? "" : localForward;
            return r;
        }

        public static Row of(String phrase, String service, String entity, String payload,
                             String localForward, boolean enabled) {
            Row r = of(phrase, service, entity, payload, localForward);
            r.enabled = enabled;
            return r;
        }

        public String key() {
            String svc = service.trim();
            String ent = entity.trim();
            String target;
            if (!svc.isEmpty() || !ent.isEmpty()) {
                target = "ha:" + svc + "|" + ent;
            } else {
                target = "lf:" + localForward.trim();
            }
            return phrase.trim() + '\u0001' + target;
        }

        public String content() {
            return payload.trim() + '\u0001' + localForward.trim()
                    + '\u0001' + (enabled ? "1" : "0");
        }

        /** 既没有 HA 目标也没有本地转发，喊了也没动作。*/
        public boolean dangling() {
            return service.trim().isEmpty() && entity.trim().isEmpty()
                    && localForward.trim().isEmpty();
        }
    }

    /** 导入前后的差异，用来先给人看一眼再落盘。*/
    public static final class Diff {
        public int added;
        public int removed;
        public int modified;
        public final List<Row> addedRows = new ArrayList<Row>();
        public final List<Row> removedRows = new ArrayList<Row>();
        public int same;

        public int touched() {
            return added + removed + modified;
        }

        public boolean isEmpty() {
            return touched() == 0;
        }
    }

    public static Diff compare(List<Row> before, List<Row> after) {
        Diff d = new Diff();
        Map<String, Row> old = new LinkedHashMap<String, Row>();
        if (before != null) {
            for (Row r : before) if (r != null) old.put(r.key(), r);
        }
        Map<String, Row> now = new LinkedHashMap<String, Row>();
        if (after != null) {
            for (Row r : after) if (r != null) now.put(r.key(), r);
        }
        for (Map.Entry<String, Row> e : now.entrySet()) {
            Row o = old.get(e.getKey());
            if (o == null) {
                d.added++;
                d.addedRows.add(e.getValue());
            } else if (!o.content().equals(e.getValue().content())) {
                d.modified++;
            } else {
                d.same++;
            }
        }
        for (Map.Entry<String, Row> e : old.entrySet()) {
            if (!now.containsKey(e.getKey())) {
                d.removed++;
                d.removedRows.add(e.getValue());
            }
        }
        return d;
    }

    /** 差异的人话摘要，最多带前后各三条例样，防止弹窗过长。*/
    public static String describe(Diff d) {
        if (d == null) return "";
        if (d.isEmpty()) return "和当前口令表完全一样，没有需要改的地方。";
        StringBuilder sb = new StringBuilder();
        sb.append("新增 ").append(d.added).append(" 条，修改 ").append(d.modified)
                .append(" 条，删除 ").append(d.removed).append(" 条");
        if (d.same > 0) sb.append("，另有 ").append(d.same).append(" 条没动");
        sb.append("。\n");
        if (d.added > 0) {
            sb.append("\n新增：");
            appendSamples(sb, d.addedRows, "+ ");
        }
        if (d.removed > 0) {
            sb.append("\n删除：");
            appendSamples(sb, d.removedRows, "− ");
        }
        sb.append("\n\n改过说法或换了目标的会算作「删旧 + 增新」，所以新增/删除里出现同一台设备很正常。");
        return sb.toString();
    }

    private static void appendSamples(StringBuilder sb, List<Row> rows, String mark) {
        int n = Math.min(3, rows.size());
        for (int i = 0; i < n; i++) {
            if (i > 0) sb.append("、");
            sb.append(mark).append(rows.get(i).phrase);
        }
        if (rows.size() > n) sb.append(" 等 ").append(rows.size()).append(" 条");
    }
}

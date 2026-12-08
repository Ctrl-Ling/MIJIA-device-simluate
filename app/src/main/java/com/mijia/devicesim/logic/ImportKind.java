package com.mijia.devicesim.logic;

import java.util.Locale;

/**
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-08 09:05:00 +08:00
 *
 * <p>「这个文件是指令表还是可读表」的判定。抽成纯函数是为了能单测 —— 全部导入时一次可能选进来
 * 好几个文件，判错了就会把 JSON 当 CSV 去逐行比对，报一堆看不懂的错。
 */
public final class ImportKind {

    public enum Kind {
        /** voice.json（或任何以 JSON 对象开头的文件）。 */
        VOICE_JSON,
        /** 可读表 CSV：第一行是「口令,服务,HA实体,参数,本地转发」这类表头。 */
        CSV,
        /** 既不像 JSON 也不像带表头的 CSV。 */
        UNKNOWN
    }

    private ImportKind() {
    }

    public static Kind of(String raw) {
        if (raw == null) return Kind.UNKNOWN;
        String t = raw;
        // BOM 不是空白字符，trim 不会去掉，必须先剥
        if (t.startsWith("\uFEFF")) t = t.substring(1);
        t = t.trim();
        if (t.isEmpty()) return Kind.UNKNOWN;
        if (t.charAt(0) == '{') return Kind.VOICE_JSON;
        // 缩进过的数组/对象也常见；带引号的 "rules"/"phrase" 一定来自 JSON
        if (t.contains("\"rules\"") || t.contains("\"phrase\"")) return Kind.VOICE_JSON;

        String head = t;
        int nl = head.indexOf('\n');
        if (nl >= 0) head = head.substring(0, nl);
        head = head.replace("\uFEFF", "").trim();
        String low = head.toLowerCase(Locale.ROOT);
        boolean headish = head.contains("口令") || low.contains("phrase");
        boolean sep = head.contains(",") || head.contains(";") || head.contains("\t");
        if (headish && sep) return Kind.CSV;
        return Kind.UNKNOWN;
    }
}

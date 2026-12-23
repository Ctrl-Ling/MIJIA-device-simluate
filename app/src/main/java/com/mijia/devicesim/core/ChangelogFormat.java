package com.mijia.devicesim.core;

import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * {@code assets/changelog.json} 的字段兼容层。
 *
 * <p>这个文件的历史条目混用了三套字段名，而「关于 → 更新日志」原先只认 {@code label} /
 * {@code items} 两个 —— 结果最近二十多版在界面上显示成空白条目（版本号那行是空的、
 * 下面也没有任何条目），用户看到的是几条空行。
 *
 * <p>与其把五十多条历史数据全改写（容易漏、也不好 review），不如让读取端宽容：
 * <ul>
 *   <li>标题：{@code label} → {@code versionName} → {@code version} → 空</li>
 *   <li>条目：{@code items} → {@code changes} → {@code notes} → 空</li>
 * </ul>
 *
 * <p>注意 {@code version} 在历史数据里既有 {@code "v596"} 也有完整版本串
 * {@code "1.26.12181002-v596-release"}，两种都能直接显示，不用特殊处理。
 */
public final class ChangelogFormat {

    private ChangelogFormat() {
    }

    /** 条目标题（版本号那一行）。取不到时返回空串，由调用方决定是否省略。*/
    public static String labelOf(JSONObject entry) {
        if (entry == null) return "";
        String[] keys = {"label", "versionName", "version"};
        for (String k : keys) {
            String v = entry.optString(k, "");
            if (!v.isEmpty()) return v;
        }
        return "";
    }

    /** 条目正文（每条一行）。三个字段名里第一个非空数组生效。*/
    public static List<String> itemsOf(JSONObject entry) {
        List<String> out = new ArrayList<>();
        if (entry == null) return out;
        for (String k : new String[]{"items", "changes", "notes"}) {
            JSONArray arr = entry.optJSONArray(k);
            if (arr == null || arr.length() == 0) continue;
            for (int i = 0; i < arr.length(); i++) {
                String s = arr.optString(i, "");
                if (!s.isEmpty()) out.add(s);
            }
            if (!out.isEmpty()) return out;
        }
        return out;
    }
}

/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-11 17:40:00 +08:00
 */
package com.mijia.devicesim.bridge;

import com.mijia.devicesim.core.MiotSpec;

import java.util.List;
import java.util.Locale;

/**
 * HA 值与名字的文本处理：中英同义词归一、中文显示串、实体 id 缩写。
 *
 * <p>从 {@link HaAutoMapper} 拆出，纯字符串处理、无状态；
 * 以后补同义词表只改这里，不用动映射策略。
 */
public final class HaText {

    private HaText() {
    }


    public static String labelOf(MiotSpec.ValueUnit v) {
        if (v.comment != null && !v.comment.trim().isEmpty()) return v.comment.trim();
        if (v.description != null && !v.description.trim().isEmpty()) return v.description.trim();
        return String.valueOf(v.value);
    }

    public static String joinStrings(List<String> list) {
        StringBuilder sb = new StringBuilder();
        for (String s : list) {
            if (sb.length() > 0) sb.append("/");
            sb.append(s);
        }
        return sb.toString();
    }

    /** 枚举同义词归一：中英文、常见写法都落到同一个 token。*/
    public static String canonical(String s) {
        if (s == null) return "";
        String v = s.toLowerCase(Locale.ROOT)
                .replace("_", "").replace("-", "").replace(" ", "")
                .replace("·", "").replace("/", "");
        switch (v) {
            case "制冷":
            case "冷":
            case "cooling":
            case "cool":
                return "cool";
            case "制热":
            case "热":
            case "heating":
            case "heat":
                return "heat";
            case "除湿":
            case "dehumidify":
            case "dry":
                return "dry";
            case "送风":
            case "风扇":
            case "风扇模式":
            case "fan":
            case "fanon":
                return "fanonly";
            case "自动":
            case "automatic":
            case "auto":
                return "auto";
            case "关机":
            case "关闭":
            case "关":
            case "off":
                return "off";
            case "开":
            case "开启":
            case "on":
                return "on";
            case "低":
            case "低速":
            case "low":
                return "low";
            case "中":
            case "中速":
            case "mid":
            case "medium":
                return "medium";
            case "高":
            case "高速":
            case "high":
                return "high";
            case "上下":
            case "垂直":
            case "vertical":
                return "vertical";
            case "左右":
            case "水平":
            case "horizontal":
                return "horizontal";
            default:
                return v;
        }
    }

    /** HA 常见模式值的中文名（界面与预览用）；认不出的返回空串。*/
    public static String zhOf(String haValue) {
        if (haValue == null) return "";
        String v = haValue.trim().toLowerCase(Locale.ROOT);
        switch (v) {
            case "auto": return "自动";
            case "off": return "关闭";
            case "on": return "开启";
            case "fan_only": return "送风";
            case "cool": return "制冷";
            case "heat": return "制热";
            case "dry": return "除湿";
            case "heat_cool": return "自动冷热";
            case "low": return "低";
            case "medium": return "中";
            case "high": return "高";
            case "medium_low": return "中低";
            case "medium_high": return "中高";
            case "eco": return "节能";
            case "sleep": return "睡眠";
            case "boost": return "强力";
            case "quiet": return "静音";
            case "away": return "离家";
            case "home": return "在家";
            case "performance": return "高效";
            case "manual": return "手动";
            case "swing": return "摆风";
            default: return "";
        }
    }

    /** 界面显示串：认识的加中文，「自动（auto）」；不认识就原样。*/
    public static String displayOf(String haValue) {
        String zh = zhOf(haValue);
        if (zh.isEmpty()) return haValue == null ? "" : haValue;
        return zh + "（" + haValue + "）";
    }

    /** 实体 id 只留 object_id，用于紧凑提示。*/
    public static String shortId(String entityId) {
        if (entityId == null) return "";
        int dot = entityId.indexOf('.');
        return dot > 0 ? entityId.substring(dot + 1) : entityId;
    }
}

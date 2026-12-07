/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-07 19:25:36 +08:00
 */
package com.mijia.devicesim.bridge;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Locale;

/**
 * 一条 HA 实体（来自本地 HA 的 {@code GET /api/states}）。
 *
 * <p>实体选择器以前只留 id / 名称 / state 三列，attributes 整块丢掉；
 * 反向映射恰恰需要 attributes（亮度、色温能力、hvac_modes、温区、当前值…），
 * 所以这里把整条记录带回来，UI 和匹配器共用。
 */
public final class HaEntity {

    public final String id;
    public final String name;
    public final String state;
    public final String domain;
    /** 原始 attributes；字段随集成不同而变，取值一律走 opt。*/
    public final JSONObject attrs;

    public HaEntity(String id, String name, String state, JSONObject attrs) {
        this.id = id == null ? "" : id;
        this.name = name == null ? "" : name;
        this.state = state == null ? "" : state;
        this.attrs = attrs == null ? new JSONObject() : attrs;
        int dot = this.id.indexOf('.');
        this.domain = dot > 0 ? this.id.substring(0, dot) : "";
    }

    /** 直接吃 /api/states 的一条记录：friendly_name 从 attributes 里取。*/
    public HaEntity(String id, String state, JSONObject attrs) {
        this(id, attrs == null ? "" : attrs.optString("friendly_name", ""), state, attrs);
    }

    /** 列表滚动时每行都会回调，名称/摘要/分组/搜索串一律算一次存下来。*/
    private String cName;
    private String cCap;
    private String cGroup;
    private String cSearch;

    public String displayName() {
        if (cName == null) cName = name.trim().isEmpty() ? id : name.trim();
        return cName;
    }

    /** HA 里暂时掉线的实体（路由器重启、集成没起来），选择时排到最后。*/
    public boolean isUnavailable() {
        return "unavailable".equalsIgnoreCase(state) || "unknown".equalsIgnoreCase(state);
    }

    /** 列表里的一行能力摘要；字段缺失就少写几段，不让界面出现 null。*/
    public String capabilitySummary() {
        if (cCap != null) return cCap;
        StringBuilder sb = new StringBuilder();
        JSONArray modes = attrs.optJSONArray("supported_color_modes");
        switch (domain) {
            case "light":
                if (modes != null && modes.length() > 0) append(sb, "模式 " + join(modes));
                if (attrs.has("brightness") || attrs.has("brightness_pct")) append(sb, "可调亮度");
                if (attrs.has("color_temp_kelvin") || attrs.has("color_temp")) append(sb, "可调色温");
                if (attrs.has("rgb_color") || attrs.has("hs_color")) append(sb, "彩色");
                break;
            case "climate": {
                JSONArray hv = attrs.optJSONArray("hvac_modes");
                if (hv != null && hv.length() > 0) append(sb, "模式 " + join(hv));
                JSONArray fan = attrs.optJSONArray("fan_modes");
                if (fan != null && fan.length() > 0) append(sb, "风速 " + join(fan));
                JSONArray swing = attrs.optJSONArray("swing_modes");
                if (swing != null && swing.length() > 0) append(sb, "摆风 " + join(swing));
                if (attrs.has("temperature")) append(sb, "目标 " + attrs.opt("temperature")
                        + attrs.optString("temperature_unit", ""));
                if (attrs.has("current_temperature")) append(sb, "当前 " + attrs.opt("current_temperature")
                        + attrs.optString("temperature_unit", ""));
                break;
            }
            case "fan":
                if (attrs.has("percentage")) append(sb, "转速 " + attrs.opt("percentage") + "%");
                break;
            case "cover":
                if (attrs.has("current_position")) append(sb, "开合 " + attrs.opt("current_position") + "%");
                if (attrs.has("device_class")) append(sb, attrs.optString("device_class"));
                break;
            case "media_player":
                if (attrs.has("volume_level")) append(sb, "音量 " + attrs.opt("volume_level"));
                break;
            case "sensor":
            case "binary_sensor":
                if (attrs.has("device_class")) append(sb, attrs.optString("device_class"));
                if (attrs.has("unit_of_measurement")) append(sb, attrs.optString("unit_of_measurement"));
                break;
            default:
                break;
        }
        if (sb.length() == 0 && !state.isEmpty()) sb.append("状态 ").append(state);
        cCap = sb.toString();
        return cCap;
    }

    /** 选择器分组：自动化/脚本/场景这类不是设备属性，默认折叠掉。*/
    public String groupKey() {
        if (cGroup != null) return cGroup;
        cGroup = groupKey0();
        return cGroup;
    }

    private String groupKey0() {
        switch (domain) {
            case "light": return "灯";
            case "climate": return "空调";
            case "switch":
            case "input_boolean": return "开关插座";
            case "fan": return "风扇";
            case "cover": return "窗帘";
            case "sensor":
            case "binary_sensor": return "传感器";
            case "media_player": return "媒体";
            default: return "其他";
        }
    }

    /** 自动化、脚本、场景、虚拟任务等实体和「设备属性映射」无关，默认不展示。*/
    public boolean hiddenByDefault() {
        switch (domain) {
            case "automation":
            case "script":
            case "scene":
            case "ai_task":
            case "person":
            case "zone":
            case "sun":
            case "weather":
            case "update":
            case "button":
            case "number":
            case "select":
            case "input_number":
            case "input_select":
            case "input_text":
            case "persistent_notification":
            case "conversation":
            case "tts":
            case "todo":
            case "calendar":
            case "event":
            case "tag":
                return true;
            default:
                return false;
        }
    }

    /** 搜索用：名称 + id + 能力摘要，全部小写。每次键入都会查一遍，必须缓存。*/
    public String searchText() {
        if (cSearch == null) {
            cSearch = (displayName() + " " + id + " " + state + " " + capabilitySummary())
                    .toLowerCase(Locale.ROOT);
        }
        return cSearch;
    }

    private static void append(StringBuilder sb, String part) {
        if (part == null || part.trim().isEmpty()) return;
        if (sb.length() > 0) sb.append(" · ");
        sb.append(part.trim());
    }

    private static String join(JSONArray arr) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < arr.length(); i++) {
            String v = arr.optString(i, "");
            if (v.isEmpty()) continue;
            if (sb.length() > 0) sb.append("/");
            sb.append(v);
        }
        return sb.toString();
    }
}

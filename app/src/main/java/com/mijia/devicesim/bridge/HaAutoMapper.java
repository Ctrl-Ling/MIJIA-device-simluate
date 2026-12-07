/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-07 19:25:36 +08:00
 */
package com.mijia.devicesim.bridge;

import com.mijia.devicesim.core.MiotSpec;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * HA 实体能力 → 米家属性 的反向映射器。
 *
 * <p>输入：当前型号的 MIoT spec + 一条 HA 实体（attributes 完整带回）。
 * 输出：一组可直接写进 haMap 的规则，字段与 {@link HaBridge} 的 Rule 一一对应。
 *
 * <p>设计原则：
 * <ul>
 *   <li>按 MIoT spec 的 type 语义段（property 后面那段）+ comment 识别米家属性，
 *       不按 siid:iid 硬编码 —— 不同型号的 siid 排布不一样；</li>
 *   <li>按 HA domain + attributes 识别能力，服务名与参数名按 domain 固定表生成；</li>
 *   <li>枚举用 spec 的 value-list 与 HA 的 hvac_modes / fan_modes / swing_modes 对表，
 *       中英文按同义词归一；</li>
 *   <li>数值按 spec 的 value-range 与 HA 的量纲折算（亮度用 brightness_pct 避开 0-255，
 *       音量用 0.01，温度 1:1 并夹在温区内）；</li>
 *   <li>识别不了的能力不静默生成错规则，标成「需确认」由界面默认不勾选。</li>
 * </ul>
 *
 * <p>纯逻辑，不碰网络、不碰 Android，方便单测。
 */
public final class HaAutoMapper {

    private HaAutoMapper() {
    }

    /** 一条候选映射。字段为空表示不写进 JSON。*/
    public static final class Proposal {
        public final String prop;
        public final String entity;
        public final String propName;
        public String attr = "";
        public String on = "";
        public String off = "";
        public String numService = "";
        public String numAttr = "";
        public String enumMap = "";
        public double numScale = 1d;
        public double numOffset = 0d;
        /** 只读同步规则：没有下发服务，米家侧改动不回 HA。*/
        public boolean readOnly;
        /** false = 能力对不上/缺字段，界面默认不勾选，只展示原因。*/
        public boolean supported = true;
        public String title = "";
        public String detail = "";
        public String warning = "";

        Proposal(String prop, String entity, String propName) {
            this.prop = prop;
            this.entity = entity;
            this.propName = propName == null ? "" : propName;
        }

        public JSONObject toJson() throws Exception {
            JSONObject o = new JSONObject();
            o.put("prop", prop);
            o.put("entity", entity);
            if (!attr.isEmpty()) o.put("attr", attr);
            if (!on.isEmpty()) o.put("on", on);
            if (!off.isEmpty()) o.put("off", off);
            if (!numService.isEmpty()) o.put("numService", numService);
            if (!numAttr.isEmpty()) o.put("numAttr", numAttr);
            if (!enumMap.isEmpty()) o.put("enumMap", enumMap);
            if (numScale != 1d) o.put("numScale", numScale);
            if (numOffset != 0d) o.put("numOffset", numOffset);
            if (!readOnly) o.put("read", "true");
            return o;
        }

        /** 预览行：米家属性 ↔ HA 读/写字段。*/
        public String previewLine() {
            StringBuilder sb = new StringBuilder();
            sb.append(prop).append(' ').append(propName).append("  ↔  ");
            if (readOnly) {
                sb.append("仅读取 state");
            } else if (!attr.isEmpty()) {
                sb.append("attributes.").append(attr);
            } else {
                sb.append("主状态 state");
            }
            if (!on.isEmpty() || !numService.isEmpty()) {
                sb.append("  ／ 下发 ");
                if (!on.isEmpty()) sb.append(on).append(" / ").append(off);
                else sb.append(numService).append('(').append(numAttr).append(')');
            }
            return sb.toString();
        }
    }

    /** 米家属性的语义分类。*/
    private enum Kind {
        POWER, BRIGHTNESS, COLOR_TEMP, MODE, TARGET_TEMP, FAN, SWING,
        POSITION, VOLUME, TEMPERATURE, HUMIDITY, BATTERY, PM25, CO2, OTHER
    }

    /* ---------- 入口 ---------- */

    public static List<Proposal> propose(MiotSpec spec, HaEntity entity) {
        List<Proposal> out = new ArrayList<>();
        if (spec == null || entity == null) return out;
        Set<String> used = new HashSet<>();
        JSONObject a = entity.attrs;
        switch (entity.domain) {
            case "light":
                proposeLight(spec, entity, used, out);
                break;
            case "climate":
                proposeClimate(spec, entity, used, out);
                break;
            case "switch":
            case "input_boolean":
                proposePowerOnly(spec, entity, used, out);
                break;
            case "fan":
                proposeFan(spec, entity, used, out);
                break;
            case "cover":
                proposeCover(spec, entity, used, out);
                break;
            case "media_player":
                proposeMedia(spec, entity, used, out);
                break;
            case "sensor":
            case "binary_sensor":
                proposeSensor(spec, entity, used, out);
                break;
            default:
                // 未知 domain 只在实体确实有 on/off 语义时给电源规则，别乱拼 xxx.set_value
                if ("on".equalsIgnoreCase(entity.state) || "off".equalsIgnoreCase(entity.state)) {
                    proposePowerOnly(spec, entity, used, out);
                }
                break;
        }
        return out;
    }

    /* ---------- 灯 ---------- */

    private static void proposeLight(MiotSpec spec, HaEntity e, Set<String> used, List<Proposal> out) {
        JSONObject a = e.attrs;
        JSONArray colorModes = a.optJSONArray("supported_color_modes");
        boolean supportsBrightness = colorModes == null || containsIgnoreCase(colorModes, "brightness")
                || containsAny(colorModes, "color_temp", "hs", "rgb", "xy", "rgbw", "rgbww", "white");
        boolean supportsColorTemp = colorModes == null || containsIgnoreCase(colorModes, "color_temp");

        MiotSpec.Prop power = take(spec, Kind.POWER, true, used);
        if (power != null) {
            Proposal p = powerRule(power, e, "light.turn_on", "light.turn_off");
            p.title = "开关";
            p.detail = "HA 主状态 on/off 与米家开关双向同步";
            out.add(p);
        }

        MiotSpec.Prop bright = take(spec, Kind.BRIGHTNESS, true, used);
        if (bright != null) {
            Proposal p = new Proposal(bright.key(), e.id, nameOf(bright));
            p.title = "亮度";
            p.attr = "brightness_pct";
            p.numService = "light.turn_on";
            p.numAttr = "brightness_pct";
            p.detail = "HA→米家读 attributes.brightness_pct（0-100%）；米家→HA 用 light.turn_on 下发百分比";
            if (!supportsBrightness) {
                p.supported = false;
                p.warning = "HA 实体只支持开关，没有亮度能力";
            }
            out.add(p);
        }

        MiotSpec.Prop ct = take(spec, Kind.COLOR_TEMP, true, used);
        if (ct != null && supportsColorTemp) {
            Proposal p = new Proposal(ct.key(), e.id, nameOf(ct));
            p.title = "色温";
            p.numService = "light.turn_on";
            if (a.has("color_temp_kelvin")) {
                p.attr = "color_temp_kelvin";
                p.numAttr = "color_temp_kelvin";
                p.detail = "色温按开尔文 1:1 映射；HA 属性 color_temp_kelvin ↔ 米家色温";
            } else {
                p.attr = "color_temp";
                p.numAttr = "color_temp";
                p.supported = false;
                p.warning = "HA 只暴露 mired 色温（color_temp），与米家 K 不是线性关系，先别勾这条";
            }
            out.add(p);
        }
    }

    /* ---------- 空调 ---------- */

    private static void proposeClimate(MiotSpec spec, HaEntity e, Set<String> used, List<Proposal> out) {
        JSONObject a = e.attrs;
        JSONArray hvacModes = a.optJSONArray("hvac_modes");

        MiotSpec.Prop power = take(spec, Kind.POWER, true, used);
        if (power != null) {
            Proposal p = powerRule(power, e, "climate.turn_on", "climate.turn_off");
            p.title = "开关";
            p.detail = "HA 主状态是冷暖模式，这里用 enumMap 把非 off 模式反查成米家「开」";
            p.enumMap = powerEnumMap(hvacModes);
            out.add(p);
        }

        MiotSpec.Prop mode = take(spec, Kind.MODE, true, used);
        if (mode != null && mode.hasValueList()) {
            Proposal p = new Proposal(mode.key(), e.id, nameOf(mode));
            p.title = "模式";
            p.numService = "climate.set_hvac_mode";
            p.numAttr = "hvac_mode";
            p.detail = "读 HA 主状态（hvac mode），下发 climate.set_hvac_mode(hvac_mode)";
            EnumResult er = enumMap(mode, hvacModes);
            p.enumMap = er.map;
            p.warning = er.warning();
            if (er.matched == 0) {
                p.supported = false;
                p.warning = "米家模式值与 HA hvac_modes 对不上，需要手工写 enumMap";
            }
            out.add(p);
        }

        MiotSpec.Prop target = take(spec, Kind.TARGET_TEMP, true, used);
        if (target != null) {
            Proposal p = new Proposal(target.key(), e.id, nameOf(target));
            p.title = "设定温度";
            p.attr = "temperature";
            p.numService = "climate.set_temperature";
            p.numAttr = "temperature";
            p.detail = "HA→米家读 attributes.temperature；米家→HA 下发 climate.set_temperature(temperature)";
            if (!a.has("temperature")) {
                p.supported = false;
                p.warning = "HA 实体没有 temperature 属性";
            }
            out.add(p);
        }

        MiotSpec.Prop fan = take(spec, Kind.FAN, true, used);
        if (fan != null) {
            Proposal p = new Proposal(fan.key(), e.id, nameOf(fan));
            p.title = "风速";
            JSONArray fanModes = a.optJSONArray("fan_modes");
            if (fanModes != null && fanModes.length() > 0) {
                p.numService = "climate.set_fan_mode";
                p.numAttr = "fan_mode";
                p.detail = "读 attributes.fan_mode，下发 climate.set_fan_mode(fan_mode)";
                EnumResult er = enumMap(fan, fanModes);
                p.enumMap = er.map;
                p.warning = er.warning();
                if (er.matched == 0) {
                    p.supported = false;
                    p.warning = "米家风速值与 HA fan_modes 对不上，需要手工写 enumMap";
                }
            } else {
                p.supported = false;
                p.warning = "HA 实体没有 fan_modes；如果它是 fan 实体，请改选 fan.xxx 生成百分比映射";
            }
            out.add(p);
        }

        MiotSpec.Prop swing = take(spec, Kind.SWING, true, used);
        if (swing != null) {
            Proposal p = new Proposal(swing.key(), e.id, nameOf(swing));
            p.title = "摆风";
            JSONArray swings = a.optJSONArray("swing_modes");
            if (swings != null && swings.length() > 0) {
                p.numService = "climate.set_swing_mode";
                p.numAttr = "swing_mode";
                p.detail = "读 attributes.swing_mode，下发 climate.set_swing_mode(swing_mode)";
                EnumResult er = enumMap(swing, swings);
                p.enumMap = er.map;
                p.warning = er.warning();
                if (er.matched == 0) {
                    p.supported = false;
                    p.warning = "米家摆风值与 HA swing_modes 对不上，需要手工写 enumMap";
                }
            } else if (swing.isBool()) {
                // 布尔摆风只能走 set_swing_mode(swing_mode=on/off)，但米家布尔值下发
                // 走的是 on/off 服务（只带 entity_id），没有 numAttr 的入口，
                // 自动规则生成不了正确的下发，标成需手工配置。
                p.supported = false;
                p.warning = "米家摆风是布尔属性，自动规则无法下发；请在 haMap 里手工配 "
                        + "numService=climate.set_swing_mode、numAttr=swing_mode、enumMap=1:on,0:off";
            } else {
                p.supported = false;
                p.warning = "HA 实体没有 swing_modes";
            }
            out.add(p);
        }

        MiotSpec.Prop cur = take(spec, Kind.TEMPERATURE, false, used);
        if (cur != null && a.has("current_temperature")) {
            Proposal p = new Proposal(cur.key(), e.id, nameOf(cur));
            p.title = "当前温度（仅同步）";
            p.attr = "current_temperature";
            p.readOnly = true;
            p.detail = "只把 HA 的 current_temperature 回写到米家只读温度属性，米家侧改动不回 HA";
            out.add(p);
        }

        MiotSpec.Prop hum = take(spec, Kind.HUMIDITY, false, used);
        if (hum != null && a.has("current_humidity")) {
            Proposal p = new Proposal(hum.key(), e.id, nameOf(hum));
            p.title = "当前湿度（仅同步）";
            p.attr = "current_humidity";
            p.readOnly = true;
            p.detail = "只把 HA 的 current_humidity 回写到米家湿度属性";
            out.add(p);
        }
    }

    /* ---------- 开关 / 插座 ---------- */

    private static void proposePowerOnly(MiotSpec spec, HaEntity e, Set<String> used, List<Proposal> out) {
        MiotSpec.Prop power = take(spec, Kind.POWER, true, used);
        if (power == null) return;
        String domain = e.domain;
        Proposal p = powerRule(power, e, domain + ".turn_on", domain + ".turn_off");
        p.title = "开关";
        p.detail = "HA 主状态 on/off ↔ 米家开关";
        out.add(p);
    }

    /* ---------- 风扇 ---------- */

    private static void proposeFan(MiotSpec spec, HaEntity e, Set<String> used, List<Proposal> out) {
        MiotSpec.Prop power = take(spec, Kind.POWER, true, used);
        if (power != null) {
            Proposal p = powerRule(power, e, "fan.turn_on", "fan.turn_off");
            p.title = "开关";
            p.detail = "HA 主状态 on/off ↔ 米家开关";
            out.add(p);
        }

        JSONArray presets = e.attrs.optJSONArray("preset_modes");
        MiotSpec.Prop fan = take(spec, Kind.FAN, true, used);
        if (fan == null) fan = take(spec, Kind.MODE, true, used);
        if (fan == null) return;

        Proposal p = new Proposal(fan.key(), e.id, nameOf(fan));
        p.title = "风速";
        if (fan.hasValueList() && presets != null && presets.length() > 0) {
            p.numService = "fan.set_preset_mode";
            p.numAttr = "preset_mode";
            p.detail = "读 attributes.preset_mode，下发 fan.set_preset_mode(preset_mode)";
            EnumResult er = enumMap(fan, presets);
            p.enumMap = er.map;
            p.warning = er.warning();
            if (er.matched == 0) {
                p.supported = false;
                p.warning = "米家风速枚举与 HA preset_modes 对不上，需要手工写 enumMap";
            }
        } else if (!fan.hasValueList()) {
            p.attr = "percentage";
            p.numService = "fan.set_percentage";
            p.numAttr = "percentage";
            p.detail = "HA→米家读 attributes.percentage；米家→HA 下发 fan.set_percentage(percentage)";
        } else {
            p.supported = false;
            p.warning = "HA 实体没有 preset_modes；米家风速是枚举，暂时对不上";
        }
        out.add(p);
    }

    /* ---------- 窗帘 ---------- */

    private static void proposeCover(MiotSpec spec, HaEntity e, Set<String> used, List<Proposal> out) {
        MiotSpec.Prop pos = take(spec, Kind.POSITION, true, used);
        if (pos != null) {
            Proposal p = new Proposal(pos.key(), e.id, nameOf(pos));
            p.title = "开合度";
            p.attr = "current_position";
            p.numService = "cover.set_cover_position";
            p.numAttr = "position";
            p.detail = "HA→米家读 attributes.current_position；米家→HA 下发 cover.set_cover_position(position)";
            out.add(p);
        }

        MiotSpec.Prop power = take(spec, Kind.POWER, true, used);
        if (power != null) {
            Proposal p = powerRule(power, e, "cover.open_cover", "cover.close_cover");
            p.title = "开/关";
            p.enumMap = "1:open,0:closed,1:opening,0:closing";
            p.detail = "HA 主状态 open/closed ↔ 米家开关；开=open_cover，关=close_cover";
            out.add(p);
        }
    }

    /* ---------- 媒体播放器 ---------- */

    private static void proposeMedia(MiotSpec spec, HaEntity e, Set<String> used, List<Proposal> out) {
        MiotSpec.Prop vol = take(spec, Kind.VOLUME, true, used);
        if (vol == null) return;
        Proposal p = new Proposal(vol.key(), e.id, nameOf(vol));
        p.title = "音量";
        p.attr = "volume_level";
        p.numService = "media_player.volume_set";
        p.numAttr = "volume_level";
        p.numScale = 0.01d;
        p.detail = "米家音量 0-100 → HA volume_level 0-1（numScale 0.01）";
        out.add(p);
    }

    /* ---------- 传感器（只读同步） ---------- */

    private static void proposeSensor(MiotSpec spec, HaEntity e, Set<String> used, List<Proposal> out) {
        String dc = e.attrs.optString("device_class", "").toLowerCase(Locale.ROOT);
        String unit = e.attrs.optString("unit_of_measurement", "");
        Kind kind = Kind.OTHER;
        if ("temperature".equals(dc) || "°C".equals(unit) || "℃".equals(unit)) kind = Kind.TEMPERATURE;
        else if ("humidity".equals(dc) || "%".equals(unit) && "humidity".equals(dc)) kind = Kind.HUMIDITY;
        else if ("battery".equals(dc)) kind = Kind.BATTERY;
        else if ("pm25".equals(dc) || "pm2.5".equals(dc)) kind = Kind.PM25;
        else if ("carbon_dioxide".equals(dc) || "co2".equals(dc)) kind = Kind.CO2;

        MiotSpec.Prop prop = kind == Kind.OTHER ? null : take(spec, kind, false, used);
        if (prop == null) return;

        Proposal p = new Proposal(prop.key(), e.id, nameOf(prop));
        p.title = nameOf(prop) + "（仅同步）";
        p.readOnly = true;
        p.detail = "把 HA 传感器状态回写到米家只读属性；米家侧改动不回 HA";
        if ("unavailable".equalsIgnoreCase(e.state) || "unknown".equalsIgnoreCase(e.state)) {
            p.warning = "实体当前不可用，等 HA 恢复后自动同步";
        }
        out.add(p);
    }

    /* ---------- 规则拼装与枚举对表 ---------- */

    private static Proposal powerRule(MiotSpec.Prop power, HaEntity e, String on, String off) {
        Proposal p = new Proposal(power.key(), e.id, nameOf(power));
        p.on = on;
        p.off = off;
        return p;
    }

    /**
     * 空调电源的回写映射：HA 主状态是 hav mode，不是 on/off。
     * 用 enumMap 把除 off 以外的所有模式都反查成米家 1。
     * 下发方向布尔值先走 bool 分支，不受 enumMap 影响。
     */
    private static String powerEnumMap(JSONArray hvacModes) {
        // valueFromState 对主状态 off 会返回 Boolean.FALSE，String.valueOf 是 "false"，
        // 所以 0 这一档同时认 off 和 false；同理 1 认 true。
        StringBuilder sb = new StringBuilder("0:off,0:false,1:true");
        Set<String> seen = new HashSet<>();
        seen.add("off");
        if (hvacModes != null) {
            for (int i = 0; i < hvacModes.length(); i++) {
                String m = hvacModes.optString(i, "").trim();
                if (m.isEmpty() || "off".equalsIgnoreCase(m) || !seen.add(m.toLowerCase(Locale.ROOT))) continue;
                sb.append(",1:").append(m);
            }
        }
        if (seen.size() == 1) {
            // 实体没给 hvac_modes：用 HA 通用取值兜底
            sb.append(",1:cool,1:heat,1:auto,1:dry,1:fan_only,1:heat_cool");
        }
        return sb.toString();
    }

    private static final class EnumResult {
        String map = "";
        int matched;
        int total;
        String warning() {
            if (total == 0) return "";
            if (matched == 0) return "枚举值全部对不上";
            if (matched < total) return "有 " + (total - matched) + " 个枚举值未自动匹配，请核对";
            return "";
        }
    }

    /** spec 的 value-list ↔ HA 枚举数组，按中英文同义词归一后生成 "米家值:HA字符串,..."。*/
    private static EnumResult enumMap(MiotSpec.Prop prop, JSONArray haValues) {
        EnumResult r = new EnumResult();
        if (prop == null || !prop.hasValueList()) return r;
        r.total = prop.valueList.size();
        if (haValues == null || haValues.length() == 0) return r;
        StringBuilder sb = new StringBuilder();
        Set<Integer> usedMi = new HashSet<>();
        for (int i = 0; i < haValues.length(); i++) {
            String hv = haValues.optString(i, "").trim();
            if (hv.isEmpty()) continue;
            String hc = canonical(hv);
            for (MiotSpec.ValueUnit v : prop.valueList) {
                int mi;
                try {
                    mi = Integer.parseInt(String.valueOf(v.value).trim());
                } catch (Exception ex) {
                    continue;
                }
                if (usedMi.contains(mi)) continue;
                String text = (v.comment == null ? "" : v.comment) + " "
                        + (v.description == null ? "" : v.description);
                String tf = canonical(text);
                if (tf.isEmpty()) continue;   // 没有中文名可对，别拿空串乱匹配
                if (tf.contains(hc) || hc.contains(tf)) {
                    if (sb.length() > 0) sb.append(',');
                    sb.append(mi).append(':').append(hv);
                    usedMi.add(mi);
                    r.matched++;
                    break;
                }
            }
        }
        r.map = sb.toString();
        return r;
    }

    /** 枚举同义词归一：中英文、常见写法都落到同一个 token。*/
    private static String canonical(String s) {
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

    /* ---------- 米家属性查找 ---------- */

    private static MiotSpec.Prop take(MiotSpec spec, Kind kind, boolean writableOnly, Set<String> used) {
        if (spec == null) return null;
        MiotSpec.Prop fallback = null;
        for (MiotSpec.Prop p : spec.allProps()) {
            if (kindOf(p) != kind) continue;
            if (writableOnly && !p.writable()) continue;
            if (used.contains(p.key())) continue;
            if (writableOnly) {
                used.add(p.key());
                return p;
            }
            if (fallback == null) fallback = p;
        }
        if (fallback != null) used.add(fallback.key());
        return fallback;
    }

    private static Kind kindOf(MiotSpec.Prop p) {
        if (p == null) return Kind.OTHER;
        String slug = slugOf(p);
        String text = (slug + " " + safe(p.comment) + " " + safe(p.description)).toLowerCase(Locale.ROOT);
        if (slug.equals("on") || slug.equals("power") || text.contains("开关") || text.contains("电源")) return Kind.POWER;
        if (slug.contains("color-temperature") || slug.contains("color-temp") || text.contains("色温")) return Kind.COLOR_TEMP;
        if (slug.contains("brightness") || text.contains("亮度")) return Kind.BRIGHTNESS;
        if (slug.contains("target-temperature") || text.contains("设定温度") || text.contains("目标温度")) return Kind.TARGET_TEMP;
        if (slug.contains("swing") || text.contains("摆风") || text.contains("扫风")) return Kind.SWING;
        if (slug.contains("fan-level") || slug.contains("fan-speed") || slug.contains("wind-level")
                || text.contains("风速") || text.contains("风量")) return Kind.FAN;
        if (p.hasValueList() && (slug.contains("mode") || text.contains("模式"))) return Kind.MODE;
        if (slug.contains("position") || text.contains("开合") || text.contains("位置")) return Kind.POSITION;
        if (slug.contains("volume") || text.contains("音量")) return Kind.VOLUME;
        if (slug.contains("temperature") || text.contains("温度")) return Kind.TEMPERATURE;
        if (slug.contains("humidity") || text.contains("湿度")) return Kind.HUMIDITY;
        if (slug.contains("battery") || text.contains("电量") || text.contains("电池")) return Kind.BATTERY;
        if (slug.contains("pm2") || text.contains("pm2")) return Kind.PM25;
        if (slug.contains("co2") || text.contains("二氧化碳")) return Kind.CO2;
        return Kind.OTHER;
    }

    /** property URN 的语义段：urn:miot-spec-v2:property:on:00000006:device:light:1 → on。*/
    private static String slugOf(MiotSpec.Prop p) {
        String t = p.type == null ? "" : p.type;
        String[] parts = t.split(":");
        return parts.length >= 4 ? parts[3].toLowerCase(Locale.ROOT) : "";
    }

    private static String nameOf(MiotSpec.Prop p) {
        if (p == null) return "";
        if (p.comment != null && !p.comment.trim().isEmpty()) return p.comment.trim();
        if (p.description != null && !p.description.trim().isEmpty()) return p.description.trim();
        return p.key();
    }

    private static String safe(String s) {
        return s == null ? "" : s;
    }

    private static boolean containsIgnoreCase(JSONArray arr, String needle) {
        if (arr == null) return false;
        for (int i = 0; i < arr.length(); i++) {
            if (needle.equalsIgnoreCase(arr.optString(i, "").trim())) return true;
        }
        return false;
    }

    private static boolean containsAny(JSONArray arr, String... needles) {
        for (String n : needles) if (containsIgnoreCase(arr, n)) return true;
        return false;
    }

    /* ---------- 写回 haMap ---------- */

    /**
     * 把选中的候选合并进现有 haMap：同 prop 的旧条目替换，保留用户别的规则。
     * 解析失败时直接以新规则重建，并把原文本丢掉（调用方已经提示保存）。
     */
    public static String merge(String existing, List<Proposal> chosen) throws Exception {
        JSONArray out = new JSONArray();
        Set<String> props = new HashSet<>();
        for (Proposal p : chosen) props.add(p.prop);
        String raw = existing == null ? "" : existing.trim();
        if (!raw.isEmpty()) {
            try {
                JSONArray old = new JSONArray(raw);
                for (int i = 0; i < old.length(); i++) {
                    JSONObject o = old.optJSONObject(i);
                    if (o == null) continue;
                    String prop = o.optString("prop", "");
                    if (!props.contains(prop)) out.put(o);
                }
            } catch (Exception ignored) {
                // 原文本不是合法数组：以本次生成的规则为准
            }
        }
        for (Proposal p : chosen) out.put(p.toJson());
        return out.toString(2);
    }
}

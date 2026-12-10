/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-07 20:12:11 +08:00
 */
package com.mijia.devicesim.bridge;

import com.mijia.devicesim.core.MiotSpec;
import com.mijia.devicesim.logic.FanLevelPlan;
import com.mijia.devicesim.logic.GearMap;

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

    /** 候选映射的确认状态。*/
    public enum Status {
        /** spec 与 HA 能力一一对应，可直接用。*/
        OK,
        /** 枚举有缺口 / 档位靠推断 / 需要换实体，必须用户确认。*/
        NEEDS_CHOICE,
        /** HA 完全没这个能力，只展示原因。*/
        UNSUPPORTED
    }

    /** 枚举对照表的一行：米家值 ↔ HA 值。*/
    public static final class Slot {
        public final int mi;
        public final String miLabel;
        /** 该实体中可作为映射目标的 HA 值（hvac_modes / fan_modes / ...）。*/
        public final List<String> options = new ArrayList<String>();
        /** 当前选中的 HA 值；空串表示未选。*/
        public String ha = "";
        public boolean ignored;
        /** 这个 HA 值是推断出来的，不是从 spec 文本直接匹配到的。*/
        public boolean inferred;
        /** 这条是「比例折算」出来的档位（无极值反投到 HA 离散档），不是 spec 里原生的枚举项。*/
        public boolean tier;
        /** v513：这一档改由另一个 HA 实体承接（开关走 turn_on/off，下拉走 select_option）。*/
        public String altEntity = "";
        public String altService = "";
        public String altOff = "";
        public String altParams = "";

        public boolean hasAlt() {
            return altEntity != null && !altEntity.trim().isEmpty();
        }

        Slot(int mi, String miLabel) {
            this.mi = mi;
            this.miLabel = miLabel == null ? "" : miLabel;
        }
    }

    /** 一条候选映射。字段为空表示不写进 JSON。*/
    public static final class Proposal {
        public final String prop;
        /** 源实体；设定湿度这类需要换实体的场景会在确认时被改掉。*/
        public String entity;
        public final String propName;
        public String attr = "";
        public String on = "";
        public String off = "";
        public String numService = "";
        public String numAttr = "";
        public String enumMap = "";
        /** 一个米家枚举值分发到多个 HA 实体（select 选项 + 互斥开关）时用（v511）。*/
        public String caseMap = "";
        /** 传感器规则两侧的计量单位（v514），只在确认弹窗里用来提示换算方向。*/
        public String haUnit = "";
        public String miUnit = "";
        public double numScale = 1d;
        public double numOffset = 0d;
        /** 挡位↔百分比折算：enumMap 双向对不上时取最近一档（写 enumRound=true）。*/
        public boolean round;
        /** 只读同步规则：没有下发服务，米家侧改动不回 HA。*/
        public boolean readOnly;
        /** false = 能力对不上/缺字段，界面默认不勾选，只展示原因。*/
        public boolean supported = true;
        public Status status = Status.OK;
        /** 枚举对照表；非空时 enumMap 由用户在界面上选完后生成。*/
        public final List<Slot> slots = new ArrayList<Slot>();
        /** HA 侧多出来、米家没有对应值的枚举（只提示，不写进规则）。*/
        public final List<String> extraHa = new ArrayList<String>();
        /** 比例折算用到的 HA 百分比候选原串（按数值升序）；refitPercent 靠它重算落点。*/
        public final List<String> percentCand = new ArrayList<String>();
        /** 需要用户另选实体（如设定湿度不在 climate 上）。*/
        public boolean needsEntity;
        public String title = "";
        public String detail = "";
        public String warning = "";

        Proposal(String prop, String entity, String propName) {
            this.prop = prop;
            this.entity = entity;
            this.propName = propName == null ? "" : propName;
        }

        /** 用对照表生成 "米家值:HA值,..."；全部忽略时返回空串。*/
        public String enumMapOfSlots() {
            StringBuilder sb = new StringBuilder();
            for (Slot s : slots) {
                if (s.ignored || s.ha == null || s.ha.trim().isEmpty()) continue;
                if (sb.length() > 0) sb.append(',');
                sb.append(s.mi).append(':').append(s.ha.trim());
            }
            return sb.toString();
        }

        /**
         * 有任一档改由其他实体承接时拼 caseMap（v513），否则返回空串。
         *
         * <p>与 {@link #enumMapOfSlots()} 互斥：同一实体内的值仍按「米家值:HA值」，
         * 换实体那几档写成 {@code 值=实体|服务|关服务|参数}。
         */
        public String caseMapOfSlots() {
            StringBuilder sb = new StringBuilder();
            boolean anyAlt = false;
            for (Slot s : slots) {
                if (s.ignored) continue;
                String target;
                if (s.hasAlt()) {
                    target = s.altEntity + "|" + s.altService + "|" + s.altOff;
                    if (!s.altParams.trim().isEmpty()) target = target + "|" + s.altParams;
                    anyAlt = true;
                } else if (s.ha != null && !s.ha.trim().isEmpty()) {
                    if (numService.trim().isEmpty() || numAttr.trim().isEmpty()) return "";
                    target = entity + "|" + numService.trim() + "||" + numAttr.trim() + "=" + s.ha.trim();
                } else {
                    continue;
                }
                if (sb.length() > 0) sb.append(',');
                sb.append(s.mi).append('=').append(target);
            }
            return anyAlt ? sb.toString() : "";
        }

        /** 逐档中文摘要：「0 自动→auto；3 睡眠→switch.睡眠模式」。 */
        public String caseSummary() {
            StringBuilder sb = new StringBuilder();
            for (Slot s : slots) {
                if (s.ignored) continue;
                if (sb.length() > 0) sb.append("；");
                sb.append(s.mi).append(' ');
                if (s.miLabel != null && !s.miLabel.isEmpty()) sb.append(s.miLabel).append(' ');
                if (s.hasAlt()) {
                    sb.append("→ ").append(shortId(s.altEntity));
                } else if (s.ha != null && !s.ha.trim().isEmpty()) {
                    sb.append("→ ").append(displayOf(s.ha));
                } else {
                    sb.append("→ （HA 无对应）");
                }
            }
            return sb.toString();
        }

        /** 没有落位的档（既没对上 HA 选项，也没找到承接实体）的中文名。 */
        public List<String> missingLabels() {
            List<String> out = new ArrayList<String>();
            for (Slot s : slots) {
                if (s.ignored || s.hasAlt()) continue;
                if (s.ha != null && !s.ha.trim().isEmpty()) continue;
                out.add(s.miLabel == null || s.miLabel.isEmpty() ? String.valueOf(s.mi) : s.miLabel);
            }
            return out;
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
            if (!caseMap.isEmpty()) {
                // caseMap 与 enumMap 互斥：bridge 先走 caseMap 分支，两个都写只会让配置难读
                o.put("caseMap", caseMap);
            } else {
                String enums = enumMap;
                if (!slots.isEmpty()) enums = enumMapOfSlots();
                if (!enums.isEmpty()) o.put("enumMap", enums);
                if (round && !enums.isEmpty()) o.put("enumRound", "true");
            }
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
            if (!caseMap.isEmpty()) sb.append("  ／  按值分发：").append(caseSummary());
            else if (!slots.isEmpty()) sb.append("  ／  按下方对照表（" + slots.size() + " 档）");
            else if (!on.isEmpty() || !numService.isEmpty()) {
                sb.append("  ／ 下发 ");
                if (!on.isEmpty()) sb.append(on).append(" / ").append(off);
                else sb.append(numService).append('(').append(numAttr).append(')');
            }
            return sb.toString();
        }
    }

    /** 米家属性的语义分类。*/
    /**
     * 从 spec 反推「这台米家设备可能用得上哪些 HA domain」，给实体选择器做默认预筛。
     *
     * <p>只是粗筛：目的是把 2000 多条压到几十条，能不能真对上仍由 {@link #propose}
     * 逐条算。宁可多放几个 domain，也别把该有的筛掉。
     */
    public static Set<String> candidateDomains(MiotSpec spec) {
        Set<String> out = new HashSet<String>();
        if (spec == null) return out;
        Set<Kind> kinds = new HashSet<Kind>();
        for (MiotSpec.Prop p : spec.allProps()) kinds.add(kindOf(p));
        if (kinds.contains(Kind.BRIGHTNESS) || kinds.contains(Kind.COLOR_TEMP)) out.add("light");
        if (kinds.contains(Kind.MODE) || kinds.contains(Kind.TARGET_TEMP)
                || kinds.contains(Kind.SWING) || kinds.contains(Kind.TARGET_HUMIDITY)) {
            out.add("climate");
        }
        if (kinds.contains(Kind.FAN)) {
            out.add("climate");     // 空调的风速
            out.add("fan");         // 风扇/净化器/油烟机的风量
        }
        if (kinds.contains(Kind.MODE)) {
            out.add("select");      // 新版集成常把模式做成 select
            out.add("input_select");
            // v512：模式值也常被拆成独立开关（睡眠模式 / 静音），不放进预筛就拿不到承接实体
            out.add("switch");
            out.add("input_boolean");
        }
        if (kinds.contains(Kind.LOCK)) out.add("lock");
        if (kinds.contains(Kind.POSITION)) out.add("cover");
        if (kinds.contains(Kind.VOLUME)) out.add("media_player");
        if (kinds.contains(Kind.TEMPERATURE) || kinds.contains(Kind.HUMIDITY)
                || kinds.contains(Kind.BATTERY) || kinds.contains(Kind.PM25)
                || kinds.contains(Kind.CO2)) {
            out.add("sensor");
            out.add("climate");
        }
        // 只读量/数值档位也要进预筛：净化器的甲醛浓度、超标项、档位都是这些域
        boolean hasRange = false, hasReadOnly = false, hasReadOnlyBool = false, hasSwitchable = false;
        for (MiotSpec.Prop p : spec.allProps()) {
            if (p.isBatteryLevel() || p.isConnectState()) continue;
            if (p.range != null && p.writable()) hasRange = true;
            if (!p.writable()) {
                hasReadOnly = true;
                if (p.isBool() || p.hasValueList()) hasReadOnlyBool = true;
            } else if (p.isBool() && kindOf(p) != Kind.POWER) {
                // v510：童锁、提示音、强力这类可写布尔属性走 switch，但 spec 里没有
                // 总电源的设备以前连 switch 域都不进预筛，整机识别永远配不到它们。
                // input_boolean 是同一语义的虚拟开关，一起放进来。
                hasSwitchable = true;
            }
        }
        if (hasSwitchable) {
            out.add("switch");
            out.add("input_boolean");
        }
        if (hasRange) {
            out.add("number");
            out.add("input_number");
        }
        if (hasReadOnly) out.add("sensor");
        if (hasReadOnlyBool) out.add("binary_sensor");
        if (kinds.contains(Kind.POWER)) {
            out.add("switch");
            out.add("light");
            out.add("climate");
            out.add("fan");
            out.add("cover");
            out.add("media_player");
        }
        // 扫地机 / 加湿器 / 热水器按「服务类型」认，比猜属性名稳：
        // 这三种品类在属性上跟开关、风扇重合太多，只看属性会把它们的实体筛进 switch/fan 里。
        if (hasService(spec, "vacuum")) out.add("vacuum");
        if (hasService(spec, "humidifier")) {
            out.add("humidifier");
            out.add("climate");    // 目标湿度的会落在 climate 的 set_humidity 上
        }
        if (hasService(spec, "water-heater") || hasService(spec, "waterheater")
                || hasService(spec, "water_heater")) {
            out.add("water_heater");
        }
        return out;
    }

    /** 服务 URN 的语义段里是否出现某段：urn:miot-spec-v2:service:vacuum:00007810:demo:1 → vacuum。*/
    private static boolean hasService(MiotSpec spec, String seg) {
        if (spec == null) return false;
        for (MiotSpec.Service s : spec.services) {
            String t = s.type == null ? "" : s.type.toLowerCase(Locale.ROOT);
            if (t.contains(":service:" + seg)) return true;
        }
        return false;
    }

    private enum Kind {
        POWER, BRIGHTNESS, COLOR_TEMP, MODE, TARGET_TEMP, FAN, SWING,
        POSITION, VOLUME, TEMPERATURE, HUMIDITY, TARGET_HUMIDITY, BATTERY, PM25, CO2, LOCK,
        /** v503：功率 / 累计电量。以前这两类属性被归成 OTHER，自动映射里永远取不到。*/
        POWER_W, ENERGY, OTHER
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
            case "lock":
                proposeLock(spec, entity, used, out);
                break;
            case "select":
            case "input_select":
                proposeSelect(spec, entity, used, out);
                break;
            case "media_player":
                proposeMedia(spec, entity, used, out);
                break;
            case "sensor":
            case "binary_sensor":
                proposeSensor(spec, entity, used, out);
                break;
            case "number":
                proposeNumber(spec, entity, used, out);
                break;
            case "vacuum":
                proposeVacuum(spec, entity, used, out);
                break;
            case "humidifier":
                proposeHumidifier(spec, entity, used, out);
                break;
            case "water_heater":
                proposeWaterHeater(spec, entity, used, out);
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
            p.numService = "light.turn_on";
            p.numAttr = "brightness_pct";
            if (bright.hasValueList()) {
                // 米家亮度是几档、HA 是无极百分比：按挡位折算，待用户确认
                fillLevelPercentSlots(p, bright, "brightness_pct");
            } else {
                p.attr = "brightness_pct";
                p.detail = "HA→米家读 attributes.brightness_pct（0-100%）；米家→HA 用 light.turn_on 下发百分比";
            }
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
            fillSlots(p, mode, hvacModes, Kind.MODE);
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
            boolean numericModes = isNumericModes(fanModes);
            if (fanModes != null && fanModes.length() > 0 && !numericModes) {
                p.numService = "climate.set_fan_mode";
                p.numAttr = "fan_mode";
                p.detail = "读 attributes.fan_mode，下发 climate.set_fan_mode(fan_mode)";
                if (isWideRange(fan)) {
                    // 米家风速是无极数值（0-100 这种），HA 只有 auto/low/medium/high 几档：
                    // 按区间折算成 33/66/100，双向取最近档（enumRound）
                    fillRangeEnumSlots(p, fan, fanModes, "fan_mode");
                } else {
                    fillSlots(p, fan, fanModes, Kind.FAN);
                }
            } else if (numericModes || hasPercentFan(a)) {
                // HA 侧风速是 0-100 的百分比档（fan_modes 里全是 "0".."100" 这种数字，
                // 或实体声明了百分比调速），而米家是 0-7 这种固定挡位：
                // 第 i 挡折算成 i*100/N，双向取最近档。见 fillLevelPercentSlots。
                p.numService = "climate.set_fan_mode";
                p.numAttr = "fan_mode";
                if (isWideRange(fan)) {
                    // 两边都是连续量：直接 1:1 透传，不折算不吸附
                    p.attr = "fan_mode";
                    p.detail = "HA 与米家都是 0-100 连续调速，1:1 直接透传 attributes.fan_mode";
                } else {
                    fillGearPercentSlots(p, fan, fanModes);
                }
            } else {
                p.supported = false;
                p.status = Status.UNSUPPORTED;
                p.warning = "HA 实体既没有 fan_modes、也没有百分比调速（supported_features 无风速位）；"
                        + "如果它其实是 fan 实体，请改选 fan.xxx 生成百分比映射";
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
                fillSlots(p, swing, swings, Kind.SWING);
            } else if (swing.isBool()) {
                // 布尔摆风只能走 set_swing_mode(swing_mode=on/off)，但米家布尔值下发
                // 走的是 on/off 服务（只带 entity_id），没有 numAttr 的入口，
                // 自动规则生成不了正确的下发，标成需手工配置。
                p.supported = false;
                p.status = Status.UNSUPPORTED;
                p.warning = "米家摆风是布尔属性，自动规则无法下发；请在 haMap 里手工配 "
                        + "numService=climate.set_swing_mode、numAttr=swing_mode、enumMap=1:on,0:off";
            } else {
                p.supported = false;
                p.status = Status.UNSUPPORTED;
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

        // 设定湿度：HA 的 climate 实体分两种 —— 带 humidity 属性的（HA 用 climate.set_humidity
        // 下发目标湿度）可以直接对；只有 current_humidity 的绝不能拿当前湿度顶替，
        // 否则会把「设定 60%」写成「读到湿度 60%」，设定值永远跟着实测跑。
        MiotSpec.Prop targetHum = take(spec, Kind.TARGET_HUMIDITY, true, used);
        if (targetHum != null) {
            Proposal p = new Proposal(targetHum.key(), e.id, nameOf(targetHum));
            p.title = "设定湿度";
            if (a.has("humidity")) {
                p.attr = "humidity";
                p.numService = "climate.set_humidity";
                p.numAttr = "humidity";
                p.detail = "读 attributes.humidity（目标湿度），下发 climate.set_humidity(humidity)";
            } else {
                p.status = Status.NEEDS_CHOICE;
                p.needsEntity = true;
                p.detail = "HA 空调实体没有 humidity（目标湿度）属性，点「选择实体」"
                        + "挑一个 number / input_number / sensor 实体作为目标湿度来源";
                p.warning = "注意别选 current_humidity 这类实测值当设定值，否则目标湿度会跟着实测跑";
            }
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

    /* ---------- 扫地机 / 加湿器 / 热水器 ---------- */

    /**
     * 扫地机：HA 的 vacuum 只有 turn_on/turn_off、start/stop、return_to_base、
     * set_fan_speed 这几类服务，能跟米家属性对上号的只有「清扫模式 ↔ fan_speed」。
     *
     * <p>主状态（docked / cleaning / returning）故意不做双向：HA 侧是字符串枚举、
     * 米家是 uint8 值表，而且米家的 1–8 是工作状态、101–106 才是档位，
     * 硬拼一张 enumMap 会在「回充中」「清扫中」这类中间态上把状态机写坏。
     * 这里留一条 supported=false 的说明项，界面能看见「主状态未接」，比静默少一条规则安全。
     */
    private static void proposeVacuum(MiotSpec spec, HaEntity e, Set<String> used, List<Proposal> out) {
        MiotSpec.Prop power = take(spec, Kind.POWER, true, used);
        if (power != null) {
            Proposal p = powerRule(power, e, "vacuum.turn_on", "vacuum.turn_off");
            p.title = "开关";
            p.detail = "HA 主状态 on/off ↔ 米家开关（多数扫地机没有总开关，spec 里有时才生成）";
            out.add(p);
        }

        MiotSpec.Prop status = takeSlug(spec, "status", false, used);
        MiotSpec.Prop mode = takeSlug(spec, "mode", true, used);
        if (mode == null) mode = take(spec, Kind.MODE, true, used);
        if (mode == null) {
            if (status != null) {
                Proposal p = new Proposal(status.key(), e.id, nameOf(status));
                p.title = "工作状态（未接）";
                p.supported = false;
                p.status = Status.UNSUPPORTED;
                p.warning = "米家扫地机的工作状态（清扫中 / 回充中）是数值表，HA 的 state 是字符串枚举，"
                        + "两边档位不一一对应；要同步请在 haMap 里手工写 enumMap";
                out.add(p);
            }
            return;
        }

        JSONArray speeds = e.attrs.optJSONArray("fan_speed_list");
        Proposal p = new Proposal(mode.key(), e.id, nameOf(mode));
        p.title = "清扫模式";
        if (mode.hasValueList() && speeds != null && speeds.length() > 0) {
            p.numService = "vacuum.set_fan_speed";
            p.numAttr = "fan_speed";
            p.detail = "读 attributes.fan_speed，下发 vacuum.set_fan_speed(fan_speed)";
            fillSlots(p, mode, speeds, Kind.MODE);
        } else {
            p.supported = false;
            p.status = Status.UNSUPPORTED;
            p.warning = "HA 扫地机没给出 fan_speed_list，米家的清扫档位对不上；"
                    + "如果它确实能换挡，就选一个带 fan_speed 的实体，或在 haMap 里手工填 enumMap";
        }
        out.add(p);
    }

    /**
     * 加湿器：HA 的 humidifier 是「开关 + 目标湿度」两件套，米家侧同样是
     * 开关属性 + 设定湿度属性（0–100），两边的百分比口径一致，直接 1:1。
     */
    private static void proposeHumidifier(MiotSpec spec, HaEntity e, Set<String> used, List<Proposal> out) {
        MiotSpec.Prop power = take(spec, Kind.POWER, true, used);
        if (power != null) {
            Proposal p = powerRule(power, e, "humidifier.turn_on", "humidifier.turn_off");
            p.title = "开关";
            p.detail = "HA 主状态 on/off ↔ 米家开关";
            out.add(p);
        }

        // v512：加湿器也有「智能 / 睡眠 / 恒湿」这类模式，以前完全没配，
        // 于是 HA 侧那个模式下拉只能手写。HA 的 humidifier 用 available_modes + set_mode。
        MiotSpec.Prop mode = take(spec, Kind.MODE, true, used);
        if (mode != null && mode.hasValueList()) {
            JSONArray modes = e.attrs.optJSONArray("available_modes");
            if (modes != null && modes.length() > 0) {
                Proposal p = new Proposal(mode.key(), e.id, nameOf(mode));
                p.title = "模式";
                p.numService = "humidifier.set_mode";
                p.numAttr = "mode";
                p.detail = "读 attributes.mode，下发 humidifier.set_mode(mode)";
                fillSlots(p, mode, modes, Kind.MODE);
                out.add(p);
            }
        }

        MiotSpec.Prop target = take(spec, Kind.TARGET_HUMIDITY, true, used);
        if (target == null) target = take(spec, Kind.HUMIDITY, true, used);
        if (target != null) {
            Proposal p = new Proposal(target.key(), e.id, nameOf(target));
            p.title = "设定湿度";
            p.attr = "humidity";
            p.numService = "humidifier.set_humidity";
            p.numAttr = "humidity";
            p.detail = "读 attributes.humidity（目标湿度），下发 humidifier.set_humidity(humidity)";
            p.warning = "确认这是「目标湿度」而不是「当前湿度」属性，否则设定值会跟着实测跑";
            out.add(p);
        }

        MiotSpec.Prop cur = take(spec, Kind.HUMIDITY, false, used);
        if (cur != null && e.attrs.has("current_humidity")) {
            Proposal p = new Proposal(cur.key(), e.id, nameOf(cur));
            p.title = "当前湿度（仅同步）";
            p.attr = "current_humidity";
            p.readOnly = true;
            p.detail = "只把 HA 的 current_humidity 回写到米家湿度属性";
            out.add(p);
        }
    }

    /**
     * 热水器：HA 的 water_heater 用 turn_on/turn_off + set_temperature，
     * 温度走 attributes.temperature，与米家设定温度属性的单位一致（摄氏）。
     */
    private static void proposeWaterHeater(MiotSpec spec, HaEntity e, Set<String> used, List<Proposal> out) {
        MiotSpec.Prop power = take(spec, Kind.POWER, true, used);
        if (power != null) {
            Proposal p = powerRule(power, e, "water_heater.turn_on", "water_heater.turn_off");
            p.title = "开关";
            p.detail = "HA 主状态 on/off ↔ 米家开关";
            out.add(p);
        }

        // v512：热水器的「加热 / 节能 / 预约」也是米家一个枚举对 HA 一组实体
        MiotSpec.Prop mode = take(spec, Kind.MODE, true, used);
        if (mode != null && mode.hasValueList()) {
            JSONArray modes = e.attrs.optJSONArray("operation_list");
            if (modes != null && modes.length() > 0) {
                Proposal p = new Proposal(mode.key(), e.id, nameOf(mode));
                p.title = "模式";
                p.numService = "water_heater.set_operation_mode";
                p.numAttr = "operation_mode";
                p.detail = "读 attributes.operation_mode，下发 water_heater.set_operation_mode(operation_mode)";
                fillSlots(p, mode, modes, Kind.MODE);
                out.add(p);
            }
        }

        MiotSpec.Prop target = take(spec, Kind.TARGET_TEMP, true, used);
        if (target != null) {
            Proposal p = new Proposal(target.key(), e.id, nameOf(target));
            p.title = "设定温度";
            p.attr = "temperature";
            p.numService = "water_heater.set_temperature";
            p.numAttr = "temperature";
            p.detail = "读 attributes.temperature，下发 water_heater.set_temperature(temperature)";
            out.add(p);
        }

        MiotSpec.Prop cur = take(spec, Kind.TEMPERATURE, false, used);
        if (cur != null && e.attrs.has("current_temperature")) {
            Proposal p = new Proposal(cur.key(), e.id, nameOf(cur));
            p.title = "当前温度（仅同步）";
            p.attr = "current_temperature";
            p.readOnly = true;
            p.detail = "只把 HA 的 current_temperature 回写到米家只读温度属性";
            out.add(p);
        }
    }

    /* ---------- 开关 / 插座 ---------- */

    private static void proposePowerOnly(MiotSpec spec, HaEntity e, Set<String> used, List<Proposal> out) {
        // v510：按实体名挑属性。以前固定取 Kind.POWER，选中的「童锁」开关会被配成
        // 整机电源，米家侧一点童锁就把设备关了。
        MiotSpec.Prop target = pickSwitchProp(spec, e, used);
        if (target == null) return;
        String domain = e.domain;
        Kind k = kindOf(target);
        Proposal p = powerRule(target, e, domain + ".turn_on", domain + ".turn_off");
        p.title = k == Kind.POWER ? "开关" : nameOf(target);
        p.detail = k == Kind.POWER
                ? "HA 主状态 on/off ↔ 米家开关"
                : "HA 主状态 on/off ↔ 米家「" + nameOf(target) + "」（按实体名对应，不是总电源）";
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

        boolean hasPresets = presets != null && presets.length() > 0;
        boolean seePercent = e.attrs.has("percentage") || e.attrs.has("percentage_step")
                || (e.attrs.optInt("supported_features", 0) & 1) != 0;

        Proposal p = new Proposal(fan.key(), e.id, nameOf(fan));
        p.title = "风速";
        if (fan.hasValueList() && hasPresets) {
            p.numService = "fan.set_preset_mode";
            p.numAttr = "preset_mode";
            p.detail = "读 attributes.preset_mode，下发 fan.set_preset_mode(preset_mode)";
            fillSlots(p, fan, presets, Kind.FAN);
        } else if (fan.hasValueList()) {
            // 米家固定挡位 vs HA 无极百分比：按 i×100/N 折算成 33/66/100 这类挡位
            p.numService = "fan.set_percentage";
            p.numAttr = "percentage";
            fillLevelPercentSlots(p, fan, "percentage");
            if (!seePercent) {
                p.warning = p.warning.isEmpty()
                        ? "HA 风扇没显示 percentage/supported_features，若下发失败说明它不支持调速"
                        : p.warning + "；HA 风扇没显示调速能力，若下发失败说明它不支持调速";
            }
        } else if (hasPresets) {
            // 米家无极风速 vs HA 预设挡位：把预设按区间折算成米家百分比
            p.numService = "fan.set_preset_mode";
            p.numAttr = "preset_mode";
            fillRangeEnumSlots(p, fan, presets, "preset_mode");
        } else {
            p.attr = "percentage";
            p.numService = "fan.set_percentage";
            p.numAttr = "percentage";
            p.detail = "HA→米家读 attributes.percentage；米家→HA 下发 fan.set_percentage(percentage)";
        }
        out.add(p);
    }

    /* ---------- 窗帘 ---------- */

    /* ---------- 门锁 ---------- */

    /**
     * HA lock 实体 → 米家锁属性。
     *
     * <p>门锁的语法和别的品类不一样：HA 的 state 是 {@code locked} / {@code unlocked}，
     * 服务是 {@code lock.lock} / {@code lock.unlock}（不带参数）。所以规则要写成
     * 「enumMap 双向对状态 + on/off 下发」：
     * <ul>
     *   <li>enumMap 第一条放 {@code unlocked} —— 米家写「未锁」那个值时命中第一条，
     *       走 {@code on}（= unlock）；写「已锁」走 {@code off}；</li>
     *   <li>HA 回读 {@code locked}/{@code unlocked} 时用 enumMap 反查成米家整数。</li>
     * </ul>
     *
     * <p>spec 里没写清「哪档是已锁」时不瞎猜方向：按 0=未锁 / 1=已锁 生成，
     * 状态标成「需确认」，由界面默认不勾选，提示用户显示反了就交换。
     */
    private static void proposeLock(MiotSpec spec, HaEntity e, Set<String> used, List<Proposal> out) {
        MiotSpec.Prop state = take(spec, Kind.LOCK, false, used);
        if (state != null) {
            Proposal p = new Proposal(state.key(), e.id, nameOf(state));
            p.title = "门锁状态";
            p.on = "lock.unlock";
            p.off = "lock.lock";
            if (!state.writable()) {
                p.readOnly = true;
                p.on = "";
                p.off = "";
                p.warning = "这个锁状态属性只读，只能把 HA 的锁状态同步到米家，米家侧点不动";
            } else if (!fillLockSlots(p, state)) {
                Slot un = new Slot(0, "未锁（假设）");
                un.ha = "unlocked";
                Slot lk = new Slot(1, "已锁（假设）");
                lk.ha = "locked";
                p.slots.add(un);
                p.slots.add(lk);
                p.status = Status.NEEDS_CHOICE;
                p.warning = "spec 里锁状态的取值没写清哪档是「已锁」，先按 0=未锁 / 1=已锁；显示反了把两个值调过来";
            }
            out.add(p);
        }

        // 电量：HA 的 lock 实体不一定带 battery，带就一起接上（只读回显）
        String batAttr = e.attrs.has("battery_level") ? "battery_level"
                : (e.attrs.has("battery") ? "battery" : "");
        if (!batAttr.isEmpty()) {
            MiotSpec.Prop bat = take(spec, Kind.BATTERY, false, used);
            if (bat != null) {
                Proposal p = new Proposal(bat.key(), e.id, nameOf(bat));
                p.title = "门锁电量（仅同步）";
                p.attr = batAttr;
                p.readOnly = true;
                out.add(p);
            }
        }
    }

    /** 从 spec 的 value-list 认出「未锁 / 已锁」两档；认不出返回 false。*/
    private static boolean fillLockSlots(Proposal p, MiotSpec.Prop prop) {
        if (!prop.hasValueList()) return false;
        Slot unlocked = null;
        Slot locked = null;
        for (MiotSpec.ValueUnit v : prop.valueList) {
            int mi = intOf(v.value);
            if (mi < 0) continue;
            String t = (safe(v.description) + " " + safe(v.comment)).toLowerCase(Locale.ROOT);
            if (unlocked == null && (t.contains("unlocked") || t.contains("未锁")
                    || t.contains("解锁") || t.contains("开锁") || t.contains("开门"))) {
                unlocked = new Slot(mi, v.description);
                unlocked.ha = "unlocked";
            } else if (locked == null && (t.contains("locked") || t.contains("已锁")
                    || t.contains("上锁") || t.contains("关锁"))) {
                locked = new Slot(mi, v.description);
                locked.ha = "locked";
            }
        }
        if (unlocked == null || locked == null) return false;
        p.slots.add(unlocked);      // 第一条 = on（unlock）对应的值
        p.slots.add(locked);
        return true;
    }

    private static int intOf(Object v) {
        try {
            return (int) Double.parseDouble(String.valueOf(v).trim());
        } catch (Throwable t) {
            return -1;
        }
    }

    /* ---------- 选择器（select） ---------- */

    /**
     * HA 的 select / input_select 实体 → 米家枚举属性。
     *
     * <p>新版第三方集成常把「工作模式」做成一个 select（选项是中文），而不是
     * 「一个模式一个 switch」的互斥开关组。这种实体没有 on/off，主状态就是当前
     * 选项字符串，所以规则写成 {@code enumMap + numService=<domain>.select_option
     * + numAttr=option}：米家整数换中文选项发下去，HA 的中文选项再反查回整数。
     *
     * <p>并不是所有 select 都该映射（「设备位置」这类选择器既不在 spec 里、也不是
     * 米家属性）。用选项名与 spec 枚举名比对：一个都对不上、且数量也不一致的，
     * 直接不生成候选；数量一致但名字对不上的按顺序推断，并标成需确认。
     */
    private static void proposeSelect(MiotSpec spec, HaEntity e, Set<String> used, List<Proposal> out) {
        JSONArray options = e.attrs.optJSONArray("options");
        if (options == null || options.length() == 0) return;
        // v510：按实体名挑枚举属性。原来取「第一个 MODE」，净化器这类设备里
        // 排在前面的是「工作模式」，选中的却是「档位 select」时就会配错整条规则。
        MiotSpec.Prop mode = takeModeWithValues(spec, used, e);
        if (mode == null) return;

        Proposal p = new Proposal(mode.key(), e.id, nameOf(mode));
        p.title = "模式";
        p.numService = e.domain + ".select_option";
        p.numAttr = "option";
        p.detail = "读主状态（当前选项），下发 " + p.numService + "(option)";
        fillSlots(p, mode, options, Kind.MODE);

        int matched = 0;
        for (Slot s : p.slots) if (!s.ha.isEmpty()) matched++;
        if (matched == 0) {
            if (p.slots.size() != options.length()) return;   // 不是同一个属性
            for (int i = 0; i < p.slots.size(); i++) {
                Slot s = p.slots.get(i);
                if (!s.ha.isEmpty()) continue;
                String hv = options.optString(i, "").trim();
                if (hv.isEmpty()) continue;
                s.ha = hv;
                s.inferred = true;
            }
            p.status = Status.NEEDS_CHOICE;
            p.warning = "HA 选项名与米家枚举名对不上，按顺序推断，保存前请逐项核对";
        } else if (p.slots.size() == options.length()) {
            // 只对上几个（「睡眠」对不上「强效」这种）：数量一致就按顺序补上缺的那档，
            // 不补的话米家切到该档会被整条跳过，用户看到的是"点了没反应"
            int empty = 0;
            for (Slot s : p.slots) if (s.ha.isEmpty()) empty++;
            if (empty > 0) {
                for (int i = 0; i < p.slots.size(); i++) {
                    Slot s = p.slots.get(i);
                    if (!s.ha.isEmpty()) continue;
                    String hv = options.optString(i, "").trim();
                    if (hv.isEmpty()) continue;
                    s.ha = hv;
                    s.inferred = true;
                }
                p.status = Status.NEEDS_CHOICE;
                p.warning = "有 " + empty + " 个选项名对不上，已按顺序推断，保存前请核对";
            }
        }
        if (p.enumMapOfSlots().isEmpty()) return;
        out.add(p);
    }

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
        // v512：音箱/电视的「音源 / 输入」在米家是一个枚举，HA 是 source_list + select_source
        MiotSpec.Prop src = take(spec, Kind.MODE, true, used);
        if (src != null && src.hasValueList()) {
            JSONArray sources = e.attrs.optJSONArray("source_list");
            if (sources != null && sources.length() > 0) {
                Proposal p = new Proposal(src.key(), e.id, nameOf(src));
                p.title = "音源";
                p.numService = "media_player.select_source";
                p.numAttr = "source";
                p.detail = "读 attributes.source，下发 media_player.select_source(source)";
                fillSlots(p, src, sources, Kind.MODE);
                out.add(p);
            }
        }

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

    /**
     * 只读数值属性兜底（v511）：有 range 或数值 value-list，且名字与实体名重合 ≥3 字。
     *
     * <p>门槛取 3 字是为了挡住「浓度」这种通用词：甲醛浓度 与 PM2.5 浓度 共享「浓度」两个字，
     * 2 字就能命中，会把甲醛读数写进 PM2.5。3 字（nameScore ≥ 9）才是一眼能确认的同名。
     */
    private static MiotSpec.Prop takeNumericBy(HaEntity e, MiotSpec spec, Set<String> used) {
        if (spec == null) return null;
        MiotSpec.Prop best = null;
        int bestScore = 0;
        for (MiotSpec.Prop p : spec.allProps()) {
            if (isSystemProp(p)) continue;
            if (p.writable() || used.contains(p.key())) continue;
            if (p.isBatteryLevel() || p.isConnectState()) continue;
            if (!isNumericProp(p)) continue;
            int sc = nameScore(e, p);
            if (sc >= 9 && sc > bestScore) {
                bestScore = sc;
                best = p;
            }
        }
        if (best == null) return null;
        used.add(best.key());
        return best;
    }

    /**
     * 两侧单位不同但可换算时的比例（米家值 = HA 值 / scale）；认不出的组合按 1:1 直通。
     */
    private static double unitScale(String haUnit, String miUnit) {
        String h = haUnit == null ? "" : haUnit.trim().toLowerCase(Locale.ROOT);
        String m = miUnit == null ? "" : miUnit.trim().toLowerCase(Locale.ROOT);
        if (h.isEmpty() || m.isEmpty() || h.equals(m)) return 1d;
        boolean haUgm = h.contains("µg/m") || h.contains("ug/m");
        boolean miUgm = m.contains("µg/m") || m.contains("ug/m");
        boolean haMgm = h.contains("mg/m");
        boolean miMgm = m.contains("mg/m");
        if (haUgm && miMgm) return 1000d;              // HA µg/m³ → 米家 mg/m³
        if (haMgm && miUgm) return 0.001d;
        if (h.equals("pa") && m.equals("kpa")) return 0.001d;
        if (h.equals("kpa") && m.equals("pa")) return 1000d;
        if (h.equals("l/min") && m.equals("ml/min")) return 0.001d;
        return 1d;
    }

    private static void proposeSensor(MiotSpec spec, HaEntity e, Set<String> used, List<Proposal> out) {
        String dc = e.attrs.optString("device_class", "").toLowerCase(Locale.ROOT);
        String unit = e.attrs.optString("unit_of_measurement", "");
        boolean numericFallback = false;
        Kind kind = Kind.OTHER;
        if ("temperature".equals(dc) || "°C".equals(unit) || "℃".equals(unit)) kind = Kind.TEMPERATURE;
        else if ("humidity".equals(dc) || ("%".equals(unit) && dc.isEmpty())) kind = Kind.HUMIDITY;
        else if ("battery".equals(dc)) kind = Kind.BATTERY;
        else if ("pm25".equals(dc) || "pm2.5".equals(dc)) kind = Kind.PM25;
        else if ("carbon_dioxide".equals(dc) || "co2".equals(dc)) kind = Kind.CO2;
        else if ("power".equals(dc) || "w".equals(unit.toLowerCase(Locale.ROOT))
                || "watt".equals(unit.toLowerCase(Locale.ROOT))) kind = Kind.POWER_W;
        else if ("energy".equals(dc) || "kwh".equals(unit.toLowerCase(Locale.ROOT))) kind = Kind.ENERGY;

        MiotSpec.Prop prop = kind == Kind.OTHER ? null : takeNamed(spec, kind, false, used, e);
        // v510：binary_sensor 以前只认 device_class（温度/湿度/电量…），
        // 「甲醛超标」「滤芯寿命」这类没有 device_class 的布尔传感器一条都生成不出来，
        // 整机识别里靠 fallbackRule 能凑出来，单实体流程却提示「对不上米家属性」。
        boolean boolFallback = false;
        if (prop == null && "binary_sensor".equals(e.domain)) {
            prop = takeBoolBy(e, spec, used);
            boolFallback = prop != null;
        }
        if (prop == null && !"binary_sensor".equals(e.domain)) {
            // v511：甲醛浓度 / VOC / TDS / 照度 / 滤芯剩余这类只读数值，以前一律 Kind.OTHER，
            // 一条规则都生成不出来；整机识别里还会被兜底配到「设备制造商」这种字符串属性。
            prop = takeNumericBy(e, spec, used);
            numericFallback = prop != null;
        }
        if (prop == null) return;

        Proposal p = new Proposal(prop.key(), e.id, nameOf(prop));
        p.title = nameOf(prop) + "（仅同步）";
        p.readOnly = true;
        p.detail = "把 HA 传感器状态回写到米家只读属性；米家侧改动不回 HA";
        p.haUnit = unit;
        p.miUnit = prop.unit == null ? "" : prop.unit.trim();
        // v514：单位换算不再只服务 takeNumericBy 兜底出来的规则。按 device_class 认出来的
        // PM2.5 / 温度也会遇到「HA µg/m³ ↔ 米家 mg/m³」，以前一律 1:1，甲醛读数直接写错量纲。
        if (!prop.isBool() && !boolFallback) {
            double sc = unitScale(unit, p.miUnit);
            p.detail = "只读数值同步（" + (unit.isEmpty() ? "无单位" : unit) + "）→ 米家"
                    + (p.miUnit.isEmpty() ? "同量纲" : p.miUnit);
            if (sc != 1d) {
                p.numScale = sc;
                p.detail += "，按 ÷" + trimNum(sc) + " 换算";
                p.warning = "两侧单位不同（" + unit + " ↔ " + p.miUnit + "），已按换算系数下发，首次同步后请核对读数";
            }
        }
        if (boolFallback && prop.hasValueList() && !prop.isBool()) {
            // 米家侧是 0/1 值表：HA 的 on/off 必须能反查成整数，否则回写被丢弃。
            // v511：bridge 先把 on/off 归一成 Boolean，反查时比的是 "true"/"false"，
            // 只写 off/on 的话自动生成的规则在 HA→米家 方向永远不生效，两套都要给。
            p.enumMap = "0:off,0:false,1:on,1:true";
        }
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

    /**
     * 给枚举属性生成逐值对照表：每个米家 value-list 项一行，
     * 能按名称对上的直接选中；对不上的用推断值并标 inferred，等用户确认。
     */
    private static void fillSlots(Proposal p, MiotSpec.Prop prop, JSONArray haValues, Kind kind) {
        List<String> ha = new ArrayList<String>();
        Set<String> seen = new HashSet<String>();
        if (haValues != null) {
            for (int i = 0; i < haValues.length(); i++) {
                String hv = haValues.optString(i, "").trim();
                if (hv.isEmpty() || !seen.add(hv.toLowerCase(Locale.ROOT))) continue;
                ha.add(hv);
            }
        }
        Set<String> usedHa = new HashSet<String>();
        List<Slot> missing = new ArrayList<Slot>();
        Set<Integer> listed = new HashSet<Integer>();
        for (MiotSpec.ValueUnit v : prop.valueList) {
            int mi;
            try {
                mi = Integer.parseInt(String.valueOf(v.value).trim());
            } catch (Exception ex) {
                continue;
            }
            listed.add(mi);
            Slot s = new Slot(mi, labelOf(v));
            s.options.addAll(ha);
            String hit = matchHa(s, v, ha);
            if (hit != null) {
                s.ha = hit;
                usedHa.add(hit.toLowerCase(Locale.ROOT));
            } else {
                missing.add(s);
            }
            p.slots.add(s);
        }
        // 风速是重灾区：米家 spec 常把 0:auto 写在 value-list，1..8 挡丢进 value-range，
        // 只按 value-list 生成会得到「只有自动风」的规则，其余挡位下发时直接被丢弃。
        if (kind == Kind.FAN) fillFanRangeSlots(p, prop, ha, listed, missing);

        boolean anyInferred = false;
        for (Slot s : missing) {
            String guess = guessHa(p, s, kind, ha);
            if (guess != null) {
                s.ha = guess;
                s.inferred = true;
                anyInferred = true;
            }
        }

        // v513：数字档按顺序重排，避免 0→2档、1→1档 这种错位与重复
        normalizeGearSlots(p);
        // v514：HA 的档比米家多（除醛仪 4 档 vs 米家 3 档）时，按等距挑，
        // 让最高档也能被米家触达；以前只取前 N 档，米家永远选不到最后一档。
        spreadGearSlots(p, ha);

        for (String hv : ha) {
            if (!usedHa.contains(hv.toLowerCase(Locale.ROOT))) p.extraHa.add(hv);
        }

        int unfilled = 0;
        int inferred = 0;
        for (Slot s : p.slots) {
            if (s.ha.isEmpty()) unfilled++;
            else if (s.inferred) inferred++;
        }
        if (unfilled > 0 || inferred > 0) p.status = Status.NEEDS_CHOICE;
        StringBuilder w = new StringBuilder();
        if (ha.isEmpty()) w.append("HA 实体没有可用的枚举值");
        if (unfilled > 0) {
            if (w.length() > 0) w.append("；");
            w.append("有 ").append(unfilled).append(" 个米家值没自动匹配，请在下表选择（留空=忽略）");
        }
        if (inferred > 0) {
            if (w.length() > 0) w.append("；");
            w.append(inferred).append(" 个值是推断的，已标「推断」，请核对");
        }
        if (!p.extraHa.isEmpty()) {
            if (w.length() > 0) w.append("；");
            w.append("HA 还多出 ").append(joinStrings(p.extraHa)).append("，米家没有对应值");
        }
        p.warning = w.toString();
    }

    /**
     * HA 档位比米家多时，按等距挑（v514）。
     *
     * <p>米家 3 档、HA 1/2/3/4 档：等距取 1档、3档、4档，米家第 3 档就能到 HA 的最高档；
     * 只按顺序取前 3 个的话，最高档永远够不着——除醛仪「最高只能选到 3 档」就是这么来的。
     * 只在两侧都是数字档时生效，并且会标成「推断」，弹窗里可以逐档改选。
     */
    static void spreadGearSlots(Proposal p, List<String> ha) {
        int m = p.slots.size();
        int n = ha == null ? 0 : ha.size();
        if (m < 2 || n <= m) return;
        for (Slot s : p.slots) if (!numericLabel(s.miLabel)) return;
        for (String hv : ha) if (!numericLabel(hv)) return;
        for (int i = 0; i < m; i++) {
            int idx = (int) Math.round((double) i * (n - 1) / (m - 1));
            if (idx < 0) idx = 0;
            if (idx >= n) idx = n - 1;
            Slot s = p.slots.get(i);
            s.ha = ha.get(idx);
            s.inferred = true;
        }
        p.warning = "HA 有 " + n + " 档、米家 " + m + " 档，已按等距挑（" + joinStrings(ha) + "），"
                + "下面可以逐档改选";
    }

    /** 纯数字档标签（1档 / 2级 / 3 / 第4档），用来判断能否按序号等距挑。*/
    private static boolean numericLabel(String s) {
        if (s == null) return false;
        String v = s.trim();
        if (v.isEmpty() || v.length() > 4) return false;
        for (int i = 0; i < v.length(); i++) {
            char c = v.charAt(i);
            if (!Character.isDigit(c) && "档级段第".indexOf(c) < 0) return false;
        }
        return true;
    }

    /**
     * 收集一个「有序标量」属性的档位：优先 value-list，只有零星几项时按 value-range 补。
     *
     * <p>米家同一台设备的 fan-level 可能写成 {@code value-list 1..7}，也可能只写
     * {@code value-range [1,7,1]}，只看其中一种都会漏挡。补出来的档位标签记作「N档」，
     * 后面按名次均分/按比例折算都靠名次，标签只作显示。
     */
    private static List<Slot> collectGears(MiotSpec.Prop prop, List<String> options) {
        List<Slot> all = new ArrayList<Slot>();
        Set<Integer> listed = new HashSet<Integer>();
        for (MiotSpec.ValueUnit v : prop.valueList) {
            int mi;
            try {
                mi = Integer.parseInt(String.valueOf(v.value).trim());
            } catch (Exception ex) {
                continue;
            }
            listed.add(mi);
            Slot s = new Slot(mi, labelOf(v));
            s.options.addAll(options);
            all.add(s);
        }
        if (all.size() < 2 && prop.range != null && prop.range.length >= 2) {
            double min = prop.range[0];
            double max = prop.range[1];
            double step = prop.range.length > 2 && prop.range[2] > 0 ? prop.range[2] : 1d;
            if (max > min && max - min <= 10) {
                int guard = 0;
                for (double v = min; v <= max + 1e-6 && guard < 16; v += step, guard++) {
                    int mi = (int) Math.round(v);
                    if (listed.contains(mi)) continue;
                    Slot s = new Slot(mi, mi + "档");
                    s.options.addAll(options);
                    all.add(s);
                }
            }
        }
        return all;
    }

    /**
     * 米家固定挡位 ↔ HA 0-100 无极百分比。
     *
     * <p>第 i 挡按 {@code i*100/N} 折算（3 挡 → 33/67/100，7 挡 → 14/29/43/57/71/86/100），
     * 自动/关这类非挡位不参与折算；折算值全部标 inferred、整条规则默认不勾选，
     * 由用户核对后再写进 haMap；写 enumRound=true，运行时双向取最近挡位。
     */
    private static void fillLevelPercentSlots(Proposal p, MiotSpec.Prop prop, String haAttr) {
        List<Slot> gears = new ArrayList<Slot>();
        for (Slot s : collectGears(prop, new ArrayList<String>())) {
            String label = canonical(s.miLabel);
            if (label.contains("自动") || label.equals("auto")
                    || label.contains("关") || label.equals("off")
                    || label.contains("空") || label.contains("停")
                    || (s.mi == 0 && label.isEmpty())) {
                // 注意：不能因为 mi==0 就一律当自动档 —— 中央空调的 0 档常是最低风，
                // 硬丢掉会让 8 档只剩 7 个点。只有标签明说是自动/关才跳过。
                // 自动/关不是挡位，不占百分比，留给电源或预设模式
                s.ignored = true;
                p.slots.add(s);
                continue;
            }
            gears.add(s);
            p.slots.add(s);
        }
        int n = gears.size();
        if (n == 0) {
            p.supported = false;
            p.status = Status.UNSUPPORTED;
            p.warning = "米家属性没有可用的固定挡位";
            return;
        }
        List<String> options = new ArrayList<String>();
        for (int i = 0; i < n; i++) options.add(String.valueOf(GearMap.toPercent(i, n, true)));
        for (int i = 0; i < n; i++) {
            Slot s = gears.get(i);
            s.options.addAll(options);
            s.ha = options.get(i);
            s.inferred = true;
        }
        p.attr = haAttr;
        p.round = true;
        p.status = Status.NEEDS_CHOICE;
        p.detail = "HA→米家读 attributes." + haAttr + "；米家→HA 下发 "
                + p.numService + "(" + p.numAttr + ")，双向按最近挡位取整";
        p.warning = "HA 是无极调节（0-100），米家是 " + n + " 个固定挡位；推断为 "
                + joinStrings(options) + "%，勾选前请核对";
    }

    /**
     * v464：用户剔掉某些档位之后，按剩下的档位重算百分比落点，并保证「一个百分比只认一个米家档」。
     *
     * <p>不这么做的话，档数比 HA 的百分比值多时会出现两个米家档同一个落点
     * （1档 20、2档 20），回读按最近反查就永远命靠前那档，米家面板自己跳档。
     * 这里按 {@link com.mijia.devicesim.logic.GearSlots#groups} 分组：组内第一个档占该落点，
     * 同组其余档标忽略（HA 侧表达不了，硬写只会跳档）。
     *
     * @return 被合并掉的档位数量；0 表示每个档都有独立落点
     */
    public static int refitPercent(Proposal p) {
        if (p == null || !p.round || p.percentCand.isEmpty()) return 0;
        List<Slot> keep = new ArrayList<Slot>();
        for (Slot s : p.slots) {
            String lb = canonical(s.miLabel);
            // 自动档绑的是「102」这类编码值，不是百分比，不参与重算
            if (lb.contains("自动") || lb.equals("auto")
                    || lb.contains("关") || lb.equals("off")
                    || lb.contains("空") || lb.contains("停")) continue;
            if (!s.ignored && s.ha != null && !s.ha.trim().isEmpty()) keep.add(s);
        }
        if (keep.isEmpty()) return 0;
        // 落点已经各占一个、没有重复时保持原样，别打乱用户核对过的对照表；
        // 有重复（7 档硬塞 5 个值必然出现）才重排合并
        java.util.Set<String> seenHa = new java.util.HashSet<String>();
        boolean dup = false;
        for (Slot s : keep) {
            if (!seenHa.add(s.ha.trim())) {
                dup = true;
                break;
            }
        }
        int total = 0;
        for (Slot s : p.slots) {
            String lb = canonical(s.miLabel);
            if (lb.contains("自动") || lb.equals("auto") || lb.contains("关") || lb.equals("off")
                    || lb.contains("空") || lb.contains("停")) continue;
            total++;
        }
        if (!dup && keep.size() >= total) return 0;
        java.util.Collections.sort(keep, new java.util.Comparator<Slot>() {
            @Override
            public int compare(Slot a, Slot b) {
                return a.mi < b.mi ? -1 : (a.mi > b.mi ? 1 : 0);
            }
        });
        // 已经被别的槽（自动/关）占住的百分比不能再分给档位
        java.util.Set<String> used = new java.util.HashSet<String>();
        for (Slot s : p.slots) {
            if (s.ignored && s.ha != null && !s.ha.trim().isEmpty()) used.add(s.ha.trim());
        }
        List<String> avail = new ArrayList<String>();
        for (String c : p.percentCand) {
            String t = c == null ? "" : c.trim();
            if (!t.isEmpty() && !used.contains(t)) avail.add(t);
        }
        int k = avail.size();
        int n = keep.size();
        if (k == 0) return 0;
        if (n <= k) {
            // 档数够分：一一对应，别动
            return 0;
        }
        int[] g = com.mijia.devicesim.logic.GearSlots.groups(n, k);
        int[] rep = com.mijia.devicesim.logic.GearSlots.representatives(g, k);
        int merged = 0;
        StringBuilder drop = new StringBuilder();
        for (int i = 0; i < n; i++) {
            Slot s = keep.get(i);
            int gi = g[i];
            int ri = gi >= 0 && gi < rep.length ? rep[gi] : -1;
            if (ri == i) {
                s.ignored = false;
                s.ha = avail.get(gi);
            } else {
                s.ignored = true;
                s.ha = "";
                merged++;
                if (drop.length() > 0) drop.append('、');
                drop.append(s.mi).append(s.miLabel.isEmpty() ? "档" : s.miLabel);
            }
        }
        if (merged > 0) {
            p.warning = "HA 侧只有 " + k + " 个百分比值（" + joinStrings(avail) + "%），"
                    + "米家 " + n + " 档放不下，已把 " + drop + " 并到相邻档；"
                    + "这几档在 HA 上分不出来，改它们时 HA 仍显示相邻档的百分比";
        }
        return merged;
    }

    /**
     * 米家连续数值 ↔ HA 固定枚举的反向折算：第 i 个 HA 值落在数值区间的 i/N 处，
     * 例如米家 0-100 分 3 挡 → 33:low / 66:medium / 100:high。
     */
    private static void fillRangeEnumSlots(Proposal p, MiotSpec.Prop prop, JSONArray haValues, String haAttr) {
        List<String> ha = new ArrayList<String>();
        Set<String> seen = new HashSet<String>();
        if (haValues != null) {
            for (int i = 0; i < haValues.length(); i++) {
                String hv = haValues.optString(i, "").trim();
                if (hv.isEmpty() || !seen.add(hv.toLowerCase(Locale.ROOT))) continue;
                ha.add(hv);
            }
        }
        int n = ha.size();
        if (n == 0) {
            p.supported = false;
            p.status = Status.UNSUPPORTED;
            p.warning = "HA 实体没有可用的枚举值";
            return;
        }
        double min = prop.range != null && prop.range.length > 0 ? prop.range[0] : 0d;
        double max = prop.range != null && prop.range.length > 1 ? prop.range[1] : 100d;
        if (max - min < n) {
            p.supported = false;
            p.status = Status.UNSUPPORTED;
            p.warning = "米家取值范围 " + trimNum(min) + "-" + trimNum(max) + " 太窄，分不出 " + n + " 档";
            return;
        }
        List<String> miVals = new ArrayList<String>();
        for (int i = 1; i <= n; i++) {
            // 0 是「关」，不占档位：第 i 个 HA 档位落在 min + (max-min)*i/n
            double v = GearMap.toRange(i - 1, n, min, max, true);
            miVals.add(String.valueOf((long) Math.floor(v + 1e-6)));
        }
        // 0 档单独处理：比例段从 1/n 处起算，0 本来不在表里，开了 enumRound 之后
        // 米家拖到 0 会被吸附到最低档（0-100 三档 → 0 当成 33 发 low）。
        // 风速 0 通常是「关」或「自动」，优先按 HA 的 auto 记，没有 auto 再记 off。
        String zeroHa = null;
        if (min <= 1e-6) {
            zeroHa = findOption(ha, "auto");
            if (zeroHa == null) zeroHa = findOption(ha, "off");
            if (zeroHa != null) {
                Slot z = new Slot(0, "0（" + zeroHa + "）");
                z.options.addAll(ha);
                z.ha = zeroHa;
                z.tier = true;
                p.slots.add(z);
            }
        }
        for (int i = 0; i < n; i++) {
            Slot s = new Slot(Integer.parseInt(miVals.get(i)), miVals.get(i));
            s.options.addAll(ha);
            s.ha = ha.get(i);
            s.inferred = true;
            s.tier = true;
            p.slots.add(s);
        }
        p.attr = haAttr;
        p.round = true;
        p.status = Status.NEEDS_CHOICE;
        p.detail = "HA→米家读 attributes." + haAttr + "；米家→HA 下发 "
                + p.numService + "(" + p.numAttr + ")，双向按最近值取整";
        p.warning = "米家是无极数值（" + trimNum(min) + "-" + trimNum(max) + "），HA 是 "
                + n + " 个固定挡位；按比例推断为 " + joinPairs(miVals, ha)
                + (zeroHa != null ? "，0 档记为 " + zeroHa : "")
                + "，勾选前请核对";
    }

    /** HA 的 fan_modes 里是不是一串纯数字（"0".."100" 这种百分比档，而不是 low/medium/high）。*/
    private static boolean isNumericModes(JSONArray modes) {
        if (modes == null || modes.length() < 2) return false;
        int numeric = 0;
        for (int i = 0; i < modes.length(); i++) {
            String v = modes.optString(i, "").trim();
            if (v.isEmpty()) continue;
            try {
                Double.parseDouble(v);
                numeric++;
            } catch (Exception ignored) {
            }
        }
        return numeric >= modes.length() * 3 / 4;   // 四分之三以上是数字就按百分比档处理
    }

    /** climate 实体是否声明了百分比风速（部分集成不给 fan_modes，只靠 attributes.percentage）。*/
    private static boolean hasPercentFan(JSONObject a) {
        if (a == null) return false;
        if (a.has("percentage") || a.has("percentage_step")) return true;
        // climate 域的 FAN_MODE 是 bit3（8）；bit0 是 TARGET_TEMPERATURE，不能用它判风速
        return (a.optInt("supported_features", 0) & 8) != 0 && a.has("fan_mode");
    }

    /**
     * 米家固定挡位 ↔ HA 百分比档（0-100）的折算。
     *
     * <p>场景就是中央空调：米家 3:2 是 1..7 共 7 个挡，HA 侧风扇速度是 0-100。
     * 第 i 挡落到 {@code round(i*100/N)}（7 挡 → 14/29/43/57/71/86/100），双向取最近档。
     *
     * <p>和 {@link #fillLevelPercentSlots} 的区别：那边是「HA 只要百分比服务、任意值都收」，
     * 可以直接写自造的 33/66/100；这里 HA 的 fan_modes 是枚举列表，
     * {@code set_fan_mode} 只接受列表里存在的值，所以每个落点必须从候选里挑最近的，
     * 不能硬塞 43 给一个只有 0/25/50/75/100 五档的实体。
     */
    static void fillGearPercentSlots(Proposal p, MiotSpec.Prop prop, JSONArray haValues) {
        java.util.List<Double> cand = new ArrayList<Double>();
        java.util.List<String> candRaw = new ArrayList<String>();
        if (haValues != null) {
            for (int i = 0; i < haValues.length(); i++) {
                String raw = haValues.optString(i, "").trim();
                if (raw.isEmpty()) continue;
                try {
                    cand.add(Double.parseDouble(raw));
                    candRaw.add(raw);
                } catch (Exception ignored) {
                }
            }
        }
        // 候选按数值升序；原串要跟着一起走，否则 candRaw.get(best) 会取到错位的值
        final java.util.List<Double> c0 = cand;
        if (cand.size() > 1) {
            java.util.List<Integer> order = new ArrayList<Integer>();
            for (int i = 0; i < cand.size(); i++) order.add(i);
            java.util.Collections.sort(order, new java.util.Comparator<Integer>() {
                @Override
                public int compare(Integer x, Integer y) {
                    double a = c0.get(x);
                    double b = c0.get(y);
                    return a < b ? -1 : (a > b ? 1 : 0);
                }
            });
            java.util.List<Double> sc = new ArrayList<Double>();
            java.util.List<String> sr = new ArrayList<String>();
            for (Integer idx : order) {
                sc.add(cand.get(idx));
                sr.add(candRaw.get(idx));
            }
            cand = sc;
            candRaw = sr;
        }
        // v466：0-100 之外的值不是百分比档。不少空调集成把「自动」编码成 102 之类，
        // 拿它当落点会让最高一档变成「自动」（米家拨到 7 档、HA 显示自动，看着就是调不动）。
        // 这类值不参与百分比折算，只留给米家的自动档做绑定。
        java.util.List<Double> snap = new ArrayList<Double>();
        java.util.List<String> snapRaw = new ArrayList<String>();
        java.util.List<String> specialRaw = new ArrayList<String>();
        for (int i = 0; i < cand.size(); i++) {
            double v = cand.get(i);
            if (v >= 0 && v <= 100) {
                snap.add(v);
                snapRaw.add(candRaw.get(i));
            } else {
                specialRaw.add(candRaw.get(i));
            }
        }
        if (snap.isEmpty()) {          // 全是怪值（全世界只有 auto 编码），退回全量，别把规则弄空
            snap = cand;
            snapRaw = candRaw;
            specialRaw.clear();
        }
        p.percentCand.addAll(snapRaw);

        String autoHa = null;
        List<Slot> gears = new ArrayList<Slot>();
        for (Slot s : collectGears(prop, candRaw)) {
            String label = canonical(s.miLabel);
            boolean isAuto = label.contains("自动") || label.equals("auto");
            if (isAuto || label.contains("关") || label.equals("off")
                    || label.contains("空") || label.contains("停")) {
                s.ignored = true;      // 自动/关不是挡位，不占百分比
                // 自动档单独绑到那个超出 0-100 的编码值（如 102），双向才对得上
                if (isAuto && autoHa == null && !specialRaw.isEmpty()) {
                    autoHa = specialRaw.get(0);
                    s.ha = autoHa;
                    s.ignored = false;
                }
            } else {
                gears.add(s);
            }
            p.slots.add(s);
        }
        // v465：规格里标着 Max / 最大 / 强力 的顶档，多数米家面板只到 7 档、根本选不到它，
        // 默认忽略；面板真有这一档就在确认页把下拉改回来。剔掉之后再按剩下的档数折算，
        // 免得 8 档硬塞进 6 个百分比值里出现「两档同一个落点」来回跳。
        Slot maxSlot = null;
        if (gears.size() > 1) {
            Slot top = gears.get(gears.size() - 1);
            String tl = canonical(top.miLabel);
            if (tl.contains("max") || tl.contains("最大")
                    || tl.contains("最强") || tl.contains("强力")) {
                maxSlot = top;
                top.ignored = true;
                gears.remove(gears.size() - 1);
            }
        }
        int n = gears.size();
        if (n == 0) {
            p.supported = false;
            p.status = Status.UNSUPPORTED;
            p.warning = "米家风速属性没有可用的固定挡位";
            return;
        }
        StringBuilder pairs = new StringBuilder();
        for (int i = 1; i <= n; i++) {
            double ideal = GearMap.toPercent(i - 1, n, true);
            Slot s = gears.get(i - 1);
            String ha;
            if (snap.isEmpty()) {
                ha = String.valueOf((long) Math.round(ideal));
            } else {
                int best = 0;
                double diff = Double.MAX_VALUE;
                for (int c = 0; c < snap.size(); c++) {
                    double d = Math.abs(snap.get(c) - ideal);
                    if (d < diff) {
                        diff = d;
                        best = c;
                    }
                }
                ha = snapRaw.get(best);
            }
            s.ha = ha;
            s.inferred = true;
            if (pairs.length() > 0) pairs.append('/');
            pairs.append(s.mi).append(':').append(ha);
        }
        p.attr = "fan_mode";
        p.round = true;
        p.status = Status.NEEDS_CHOICE;
        p.detail = "HA 是 0-100 百分比档，米家是 " + n + " 个固定挡位；"
                + "HA→米家按最近百分比反查挡位，米家→HA 下发 climate.set_fan_mode(fan_mode) 百分比";
        // v510：HA 的百分比值比米家档位少时，「最近值」必然撞车（9 档塞 6 个值就是
        // 1/2 档都落 20、3/4 档都落 40）。同落点的两档回读永远命靠前那档，米家面板
        // 自己跳档；生成时直接按 GearSlots 分组并档，跟确认页 refitPercent 同一套规则。
        String refitWarn = null;
        if (snap.size() < n) {
            int merged = refitPercent(p);
            if (merged > 0) {
                refitWarn = p.warning;          // refitPercent 已写好「哪几档并到哪」
                pairs.setLength(0);
                for (Slot s : p.slots) {
                    if (s.ignored || s.ha == null || s.ha.isEmpty()) continue;
                    if (pairs.length() > 0) pairs.append('/');
                    pairs.append(s.mi).append(':').append(s.ha);
                }
            }
        }
        p.warning = "折算后的落点：" + pairs + "，勾选前请核对"
                + (snap.isEmpty() ? "" : "（落点取 HA fan_modes 里最近的值）")
                + (refitWarn == null || refitWarn.isEmpty() ? "" : "；" + refitWarn);
        if (autoHa != null) {
            p.warning += "；HA 把自动编码成 " + autoHa + "（超出 0-100，不算百分比落点），已绑到米家自动档";
        }
        if (maxSlot != null) {
            p.warning += "；规格里的「" + maxSlot.mi + " " + maxSlot.miLabel
                    + "」多数面板选不到，已默认忽略，面板有这档就在下拉里改回来";
        }
    }

    /** 米家风速是宽量程（0-100 这类无极值），按挡位补槽没有意义，要走区间折算。*/
    private static boolean isWideRange(MiotSpec.Prop p) {
        if (p == null || p.range == null || p.range.length < 2) return false;
        double span = p.range[1] - p.range[0];
        // 跨度 > 10 且步进为 1 => 无极或几十档；0-8 这种八挡空调仍按离散挡位处理
        return span > 10;
    }

    /**
     * 按 value-range 补齐风速挡位。
     *
     * <p>很多米家空调的 fan-level 是「value-list 只给 {0:Auto} + value-range [0,8,1]」，
     * 只遍历 value-list 会得到 {@code enumMap: 0:auto} 这种假规则：看着生成成功，
     * 实际上 1-8 挡一条都没有，米家切到中风/高风时下发直接被
     * {@code haEnum} 丢掉（日志里只有「枚举值未在 enumMap 中，跳过」）。
     *
     * <p>这里把 range 里 value-list 没覆盖的值补成槽位，交给后面的名次推断
     * （{@link #guessFanLevel}）按 low/medium/high 均分，标 inferred 等用户确认。
     */
    private static void fillFanRangeSlots(Proposal p, MiotSpec.Prop prop, List<String> ha,
                                          Set<Integer> listed, List<Slot> missing) {
        if (prop.range == null || prop.range.length < 2) return;
        double min = prop.range[0];
        double max = prop.range[1];
        double step = prop.range.length > 2 && prop.range[2] > 0 ? prop.range[2] : 1d;
        if (max <= min || max - min > 10) return;   // 超过 10 档的交给区间折算
        int guard = 0;
        for (double v = min; v <= max + 1e-6 && guard < 16; v += step, guard++) {
            int mi = (int) Math.round(v);
            if (listed.contains(mi)) continue;
            Slot s = new Slot(mi, mi + "档");
            s.options.addAll(ha);
            p.slots.add(s);
            missing.add(s);
        }
    }

    private static String trimNum(double d) {
        return d == Math.rint(d) ? String.valueOf((long) d) : String.valueOf(d);
    }

    private static String joinPairs(List<String> miVals, List<String> ha) {
        StringBuilder sb = new StringBuilder();
        int n = Math.min(miVals.size(), ha.size());
        for (int i = 0; i < n; i++) {
            if (sb.length() > 0) sb.append('/');
            sb.append(miVals.get(i)).append(':').append(ha.get(i));
        }
        return sb.toString();
    }

    /** 一个米家值可能同时有 comment / description / 数字值，三者都拿来跟 HA 值对。*/    private static String matchHa(Slot s, MiotSpec.ValueUnit v, List<String> ha) {
        List<String> tokens = new ArrayList<String>();
        addToken(tokens, v.comment);
        addToken(tokens, v.description);
        addToken(tokens, String.valueOf(v.value));
        for (String hv : ha) {
            String hc = canonical(hv);
            if (hc.isEmpty()) continue;
            for (String token : tokens) {
                String tf = canonical(token);
                if (tf.isEmpty()) continue;
                if (tf.equals(hc) || tf.contains(hc) || hc.contains(tf)
                        || sameFamily(token, hv)) return hv;
            }
        }
        return null;
    }

    private static void addToken(List<String> tokens, String s) {
        if (s == null) return;
        String t = s.trim();
        if (!t.isEmpty() && !tokens.contains(t)) tokens.add(t);
    }

    /**
     * 对不上时的推断：
     * <ul>
     *   <li>风机档位按名次三等分到 low / medium / high；</li>
     *   <li>“空模式/关”推断成 off，“自动”推断成 auto。</li>
     * </ul>
     * 推断值一律标 inferred，界面默认不勾选整条规则。
     */
    private static String guessHa(Proposal p, Slot s, Kind kind, List<String> ha) {
        if (kind == Kind.FAN) {
            String g = guessFanLevel(p, s, ha);
            if (g != null) return g;
        }
        String label = canonical(s.miLabel);
        if (label.contains("空") || label.contains("关") || label.equals("off")) {
            String off = findOption(ha, "off");
            if (off != null) return off;
        }
        if (label.contains("自动") || label.equals("auto")) {
            String auto = findOption(ha, "auto");
            if (auto != null) return auto;
        }
        return null;
    }

    /**
     * 档位均分：按 spec 顺序（排除自动档）把 1..N 挡分到 HA 的档位序列上。
     *
     * <p>以前只认 low/medium/high 三档齐全的情况，HA 只给 low/high 两档、
     * 或给 quiet/low/medium/high 四档时整条推断直接放弃，槽位全留空。
     * 现在按 HA 实际档位的名次四舍五入均分：8 挡 + 3 档 →
     * 1-2 low / 3-5 medium / 6-8 high（和人工手写的老配置一致）。
     */
    private static String guessFanLevel(Proposal p, Slot s, List<String> ha) {
        // 分桶规则抽到 logic.FanLevelPlan（纯函数、CI 有单测）：
        // 8 挡 + low/medium/high → 1-2 low、3-5 medium、6-8 high
        String[] levels = FanLevelPlan.levels(ha.toArray(new String[0]));
        if (levels.length == 0) return null;
        int index = -1;
        int count = 0;
        for (Slot each : p.slots) {
            if (isAutoSlot(each)) continue;
            if (each == s) index = count;
            count++;
        }
        if (index < 0 || count == 0) return null;
        int bucket = FanLevelPlan.bucket(index, count, levels.length);
        return bucket < 0 ? null : levels[bucket];
    }

    private static boolean isAutoSlot(Slot s) {
        return FanLevelPlan.isAutoSlot(s.mi, s.miLabel);
    }

    private static String findOption(List<String> ha, String token) {
        for (String hv : ha) if (token.equals(canonical(hv))) return hv;
        // medium / mid 都认
        if ("medium".equals(token)) {
            for (String hv : ha) if ("mid".equals(canonical(hv))) return hv;
        }
        return null;
    }

    private static String labelOf(MiotSpec.ValueUnit v) {
        if (v.comment != null && !v.comment.trim().isEmpty()) return v.comment.trim();
        if (v.description != null && !v.description.trim().isEmpty()) return v.description.trim();
        return String.valueOf(v.value);
    }

    private static String joinStrings(List<String> list) {
        StringBuilder sb = new StringBuilder();
        for (String s : list) {
            if (sb.length() > 0) sb.append("/");
            sb.append(s);
        }
        return sb.toString();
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

    /* ---------- 米家属性查找 ---------- */

    private static MiotSpec.Prop take(MiotSpec spec, Kind kind, boolean writableOnly, Set<String> used) {
        if (spec == null) return null;
        MiotSpec.Prop fallback = null;
        for (MiotSpec.Prop p : spec.allProps()) {
            if (isSystemProp(p)) continue;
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

    /**
     * 同类属性里按实体名挑最像的那条（v510）。
     *
     * <p>{@link #take} 只取「第一个同类属性」，对档位/选项这类属性很容易串味：
     * 净化器的 number 档位会配到 spec 里排在前面的音量、色温之类。实体名和设备属性名
     * 有 ≥2 字重合时优先取它，一个都不像才退回第一个（保持老行为）。
     */
    private static MiotSpec.Prop takeNamed(MiotSpec spec, Kind kind, boolean writableOnly,
                                           Set<String> used, HaEntity e) {
        if (spec == null) return null;
        MiotSpec.Prop best = null;
        MiotSpec.Prop first = null;
        int bestScore = 0;
        for (MiotSpec.Prop p : spec.allProps()) {
            if (isSystemProp(p)) continue;
            if (kindOf(p) != kind) continue;
            if (writableOnly && !p.writable()) continue;
            if (used.contains(p.key())) continue;
            if (first == null) first = p;
            int sc = nameScore(e, p);
            if (sc > bestScore) {
                bestScore = sc;
                best = p;
            }
        }
        MiotSpec.Prop pick = best != null ? best : first;
        if (pick == null) return null;
        used.add(pick.key());
        return pick;
    }

    /** 可写且带 value-list 的模式属性，按实体名择优（select 流程专用）。*/
    private static MiotSpec.Prop takeModeWithValues(MiotSpec spec, Set<String> used, HaEntity e) {
        if (spec == null) return null;
        MiotSpec.Prop first = null;
        MiotSpec.Prop best = null;
        int bestScore = 0;
        for (MiotSpec.Prop p : spec.allProps()) {
            if (isSystemProp(p)) continue;
            if (kindOf(p) != Kind.MODE || !p.writable() || !p.hasValueList()) continue;
            if (used.contains(p.key())) continue;
            if (first == null) first = p;
            int sc = nameScore(e, p);
            if (sc > bestScore) {
                bestScore = sc;
                best = p;
            }
        }
        MiotSpec.Prop pick = best != null ? best : first;
        if (pick != null) used.add(pick.key());
        return pick;
    }

    /**
     * 开关类实体落到哪个米家可写属性（v510）。
     *
     * <p>以前一律 {@code take(Kind.POWER)}：在实体优先流程里选中一条「童锁」开关，
     * 生成的却是电源映射，米家上点童锁开关直接把整台设备关掉了。这里沿用整机识别的
     * 同名/同锁打分，分数相平才退回电源。
     */
    private static MiotSpec.Prop pickSwitchProp(MiotSpec spec, HaEntity e, Set<String> used) {
        if (spec == null) return null;
        String n = e == null || e.name == null ? "" : e.name;
        boolean looksLock = n.contains("童锁") || n.contains("儿童锁") || n.contains("安全锁")
                || n.contains("开锁") || n.contains("门锁");
        MiotSpec.Prop best = null;
        int bestScore = Integer.MIN_VALUE;
        for (MiotSpec.Prop p : spec.allProps()) {
            if (isSystemProp(p)) continue;
            if (!p.writable()) continue;
            if (!p.isBool() && kindOf(p) != Kind.POWER) continue;
            if (used.contains(p.key())) continue;
            Kind k = kindOf(p);
            int sc = nameScore(e, p);
            if (k == Kind.POWER) sc += 8;
            if (k == Kind.LOCK) sc += looksLock ? 14 : 0;
            if (looksLock && k != Kind.LOCK) sc -= 14;
            if (best == null || sc > bestScore) {
                best = p;
                bestScore = sc;
            }
        }
        if (best != null) used.add(best.key());
        return best;
    }

    /**
     * 只读布尔 / 两值枚举里按名字挑一条（binary_sensor 兜底用）；名字对不上就不猜。
     *
     * <p>v511：以前只收「只读」属性，可米家里「甲醛超标」这类报警位往往写成 read+write，
     * 于是整条规则生成不出来。现在只要名字对上（≥2 字）就收，可写与否不影响只读同步的方向。
     */
    private static MiotSpec.Prop takeBoolBy(HaEntity e, MiotSpec spec, Set<String> used) {
        if (spec == null) return null;
        MiotSpec.Prop best = null;
        int bestScore = 0;
        for (MiotSpec.Prop p : spec.allProps()) {
            if (isSystemProp(p)) continue;
            if (used.contains(p.key())) continue;
            if (p.isBatteryLevel() || p.isConnectState()) continue;
            if (!p.isBool() && !p.hasValueList()) continue;
            int sc = nameScore(e, p);
            if (sc > 0 && sc > bestScore) {
                bestScore = sc;
                best = p;
            }
        }
        if (best == null) return null;
        used.add(best.key());
        return best;
    }

    /**
     * 按 property URN 的语义段精确取属性（{@code urn:miot-spec-v2:property:status:...} → status）。
     *
     * <p>只为扫地机这类「属性名可预期」的品类准备：它们的 spec 里 status / mode 一定是这两个 slug，
     * 而 {@link #take} 按 Kind 只能拿到「第一个同类属性」，会抓到固件版本、房间 ID 这类误报。
     */
    private static MiotSpec.Prop takeSlug(MiotSpec spec, String slug, boolean writableOnly, Set<String> used) {
        if (spec == null) return null;
        for (MiotSpec.Prop p : spec.allProps()) {
            if (!slug.equals(slugOf(p))) continue;
            if (writableOnly && !p.writable()) continue;
            if (used.contains(p.key())) continue;
            used.add(p.key());
            return p;
        }
        return null;
    }

    /**
     * 系统属性：型号、固件、设备 ID、RFID、故障、调试、心跳这类「只上报、不可控」的字段（v511）。
     *
     * <p>以前这些属性全在候选池里，于是「甲醛超标」的 binary_sensor 被配到「设备故障」、
     * 「甲醛浓度」的 sensor 被配到「设备制造商」（字符串属性）。统一在这里挡掉：
     * 字符串格式，以及故障 / 调试 / 心跳 / RFID / 型号 / 固件 / ID 类一律不参与自动映射。
     */
    private static boolean isSystemProp(MiotSpec.Prop p) {
        if (p == null) return true;
        if (p.isString()) return true;
        String slug = slugOf(p);
        String text = (slug + " " + safe(p.comment) + " " + safe(p.description)).toLowerCase(Locale.ROOT);
        if (text.contains("fault") || text.contains("故障")) return true;
        if (text.contains("debug") || text.contains("调试")) return true;
        if (text.contains("heartbeat") || text.contains("心跳")) return true;
        if (text.contains("rfid") || text.contains("流水号") || text.contains("生产时间")) return true;
        if (text.contains("固件") || text.contains("型号") || text.contains("制造商")
                || text.contains("设备id") || text.contains("产品模型")) return true;
        return false;
    }

    /** 模式名同义词：米家说「自动/最爱/睡眠」，HA 说「智能/母婴/夜间」，逐字对不上得靠这张表。*/
    private static final String[][] MODE_SYNONYMS = {
            {"自动", "auto", "智能", "smart", "智慧"},
            {"最爱", "favorite", "母婴", "baby", "收藏", "强效"},
            {"睡眠", "sleep", "夜间", "night", "静音", "quiet"},
            {"手动", "manual", "标准", "normal"},
            {"除湿", "dry", "dehumidify"},
            {"送风", "fanon", "fan_only", "风扇"},
            {"制热", "heat", "heating"},
            {"制冷", "cool", "cooling"},
    };

    /** 两个名字是不是同一族（同一组同义词里都出现即算）。*/
    private static boolean sameFamily(String a, String b) {
        String ca = canonical(a);
        String cb = canonical(b);
        if (ca.isEmpty() || cb.isEmpty()) return false;
        if (ca.equals(cb) || ca.contains(cb) || cb.contains(ca)) return true;
        for (String[] group : MODE_SYNONYMS) {
            boolean ia = false, ib = false;
            for (String w : group) {
                if (ca.contains(w)) ia = true;
                if (cb.contains(w)) ib = true;
            }
            if (ia && ib) return true;
        }
        return false;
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

    /** 名字里的档位数字：「1档」→1、「档3」→3、「2」→2；不是数字档返回 0。*/
    private static int gearNum(String s) {
        if (s == null) return 0;
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("(\\d+)").matcher(s.trim());
        if (!m.find()) return 0;
        try {
            return Integer.parseInt(m.group(1));
        } catch (Exception ex) {
            return 0;
        }
    }

    /**
     * 档位顺序纠偏（v513）。
     *
     * <p>米家 0/1/2 标成「1档/2档/3档」、HA 暴露「1档/2档/3档/4档」时，
     * 以前靠名字近似匹配会出现 0→2档、1→1档、2→2档 这种错位和重复。
     * 只要两侧都是数字档，就按数字升序对位重排；已经正确的不动。
     */
    static void normalizeGearSlots(Proposal p) {
        if (p == null || p.slots.size() < 2) return;
        List<String> ha = p.slots.get(0).options;
        if (ha == null || ha.size() < 2) return;
        for (Slot s : p.slots) if (gearNum(s.miLabel) <= 0) return;
        List<String> sortedHa = new ArrayList<String>();
        for (String hv : ha) {
            if (gearNum(hv) <= 0) return;
            sortedHa.add(hv);
        }
        boolean broken = false;
        int prev = -1;
        for (Slot s : p.slots) {
            if (s.ha == null || s.ha.trim().isEmpty()) continue;
            int n = gearNum(s.ha);
            if (n <= prev) {
                broken = true;
                break;
            }
            prev = n;
        }
        if (!broken) return;
        java.util.Collections.sort(sortedHa, (a, b) -> gearNum(a) - gearNum(b));
        List<Slot> ordered = new ArrayList<Slot>(p.slots);
        java.util.Collections.sort(ordered, (a, b) -> gearNum(a.miLabel) - gearNum(b.miLabel));
        for (int i = 0; i < ordered.size(); i++) {
            Slot s = ordered.get(i);
            s.ha = i < sortedHa.size() ? sortedHa.get(i) : "";
            s.inferred = false;
        }
    }

    /**
     * 属性的语义分类（电源/模式/风速/温度…）。v519 起按 Prop 缓存：整机识别是
     * 500×30 两两打分，domainFit 与 pairScore 各要一次，以前每次都要重新切 slug、
     * 拼小写串再跑三十来条 contains，成了点按钮后卡顿的主因。
     */
    private static final java.util.Map<MiotSpec.Prop, Kind> KIND_CACHE =
            java.util.Collections.synchronizedMap(
                    new java.util.WeakHashMap<MiotSpec.Prop, Kind>());

    private static Kind kindOf(MiotSpec.Prop p) {
        if (p == null) return Kind.OTHER;
        Kind hit = KIND_CACHE.get(p);
        if (hit != null) return hit;
        Kind k = kindOfUncached(p);
        KIND_CACHE.put(p, k);
        return k;
    }

    private static Kind kindOfUncached(MiotSpec.Prop p) {
        String slug = slugOf(p);
        String text = (slug + " " + safe(p.comment) + " " + safe(p.description)).toLowerCase(Locale.ROOT);
        if (slug.equals("on") || slug.equals("power") || text.contains("开关") || text.contains("电源")) return Kind.POWER;
        if ((slug.contains("lock") || text.contains("锁")) && !slug.contains("battery")
                && !text.contains("电量") && !text.contains("电池")) return Kind.LOCK;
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
        if (slug.contains("target-humidity") || text.contains("设定湿度") || text.contains("目标湿度")) {
            return Kind.TARGET_HUMIDITY;
        }
        if (slug.contains("humidity") || text.contains("湿度")) return Kind.HUMIDITY;
        // 功率与累计电量必须排在 BATTERY 之前：米家里「电量」既指电池百分比，
        // 也指耗电量（power-consumption 的中文名就是「耗电量」），
        // 先判耗电再判电池，否则耗电量会被当成电池剩余电量。
        if (slug.contains("electric-power") || text.contains("功率")) return Kind.POWER_W;
        if (slug.contains("power-consumption") || text.contains("耗电") || text.contains("用电量")) {
            return Kind.ENERGY;
        }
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

    private static boolean containsIgnoreCase(List<String> list, String needle) {
        if (list == null || needle == null) return false;
        for (String v : list) {
            if (v != null && v.trim().equalsIgnoreCase(needle.trim())) return true;
        }
        return false;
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

    /* ---------- 整机自动识别 ---------- */

    /** 整机自动识别的结果：一份可直接写进 haMap 的 JSON，外加没认出来的能力。*/
    public static final class DevicePlan {
        public String json = "[]";
        public int count;
        public final List<String> notes = new ArrayList<String>();
        /** v515：逐条展开的候选（「编辑当前配置」直接拿去渲染确认弹窗）。*/
        public final List<Proposal> items = new ArrayList<Proposal>();
    }

    /**
     * 按 spec 反查整台设备：把 HA 实体按「属性 ↔ 实体」打分配对，贪心分配成一份 haMap。
     *
     * <p>为什么不能逐个实体各自提：净化器这类设备在 HA 里被拆成七八个实体（电源 switch、
     * 模式 select、档位 number、净化 fan、浓度 sensor、超标 binary_sensor、童锁 switch），
     * 谁都能对上一个开关属性——童锁会被当成电源、浓度会被当成超标。所以这里做
     * 「一个属性只留一条、一个实体只用一次」的全局分配，分数 = domain 契合 + 名称重合。
     */
    public static DevicePlan proposeDevice(MiotSpec spec, List<HaEntity> all) {
        DevicePlan plan = new DevicePlan();
        if (spec == null || all == null || all.isEmpty()) return plan;

        List<MiotSpec.Prop> props = new ArrayList<MiotSpec.Prop>();
        int skipped = 0;
        for (MiotSpec.Prop p : spec.allProps()) {
            if (!p.readable() && !p.writable()) continue;
            if (p.isBatteryLevel() || p.isConnectState()) continue;   // 电池/连接态不参与
            if (isSystemProp(p)) {                                    // v511：系统属性不参与
                skipped++;
                continue;
            }
            props.add(p);
        }
        java.util.Set<String> domains = candidateDomains(spec);
        List<HaEntity> pool = new ArrayList<HaEntity>();
        for (HaEntity e : all) {
            if (e == null || e.isUnavailable()) continue;
            if (!domains.contains(e.domain)) continue;
            pool.add(e);
        }
        if (pool.size() > 500) pool = pool.subList(0, 500);
        if (props.isEmpty() || pool.isEmpty()) return plan;

        String shared = sharedPrefix(pool);
        List<Object[]> pairs = new ArrayList<Object[]>();
        for (int ei = 0; ei < pool.size(); ei++) {
            for (int pi = 0; pi < props.size(); pi++) {
                int sc = pairScore(pool.get(ei), props.get(pi), shared);
                if (sc >= 10) pairs.add(new Object[]{Integer.valueOf(ei), Integer.valueOf(pi), Integer.valueOf(sc)});
            }
        }
        java.util.Collections.sort(pairs, (a, b) -> ((Integer) b[2]).intValue() - ((Integer) a[2]).intValue());
        boolean[] usedE = new boolean[pool.size()];
        boolean[] usedP = new boolean[props.size()];
        int[] perEntity = new int[pool.size()];
        JSONArray arr = new JSONArray();
        for (Object[] pr : pairs) {
            int ei = ((Integer) pr[0]).intValue();
            int pi = ((Integer) pr[1]).intValue();
            if (usedP[pi] || perEntity[ei] >= maxRulesOf(pool.get(ei).domain)) continue;
            HaEntity e = pool.get(ei);
            MiotSpec.Prop p = props.get(pi);
            Proposal q = null;
            try {
                for (Proposal c : propose(spec, e)) if (c.prop.equals(p.key())) { q = c; break; }
            } catch (Throwable ignored) {
            }
            if (q == null) q = fallbackRule(e, p);
            if (q == null) continue;
            // v512：一个 HA 实体常常要同时承载电源/模式/温度/风速好几条规则
            // （空调、风扇、播放器都是），以前每对成一条就把实体锁死，其余能力全丢。
            usedP[pi] = true;
            perEntity[ei]++;
            usedE[ei] = true;
            if (kindOf(p) == Kind.MODE && supportsCases(e, q)) {
                // v511：米家一个模式枚举常被 HA 拆成 select（智能/母婴）+ 互斥 switch（睡眠），
                // 按 enumMap 只能配到一个实体，另外几个值一切换就被整条丢掉。
                // v512：空调 hvac_mode、风扇 preset、加湿器 mode、热水器模式、播放器音源同一问题。
                // v513：承接实体先填进 slots（界面可逐档改），再统一拼 caseMap。
                fillAltSlots(q, pool, usedE);
                String cm = q.caseMapOfSlots();
                if (!cm.isEmpty()) {
                    q.caseMap = cm;
                    q.enumMap = "";
                    q.status = Status.NEEDS_CHOICE;
                    q.detail = "按值分发：" + q.caseSummary();
                    q.warning = q.warning.isEmpty()
                            ? "这条会按米家值分别去操作多个实体，保存前请核对每个值的目标"
                            : q.warning + "；这条会按米家值分别操作多个实体，请核对";
                }
            }
            try {
                arr.put(q.toJson());
                plan.count++;
            } catch (Throwable ignored) {
            }
        }
        plan.json = arr.toString();
        if (skipped > 0) {
            plan.notes.add("已跳过 " + skipped + " 条系统属性（型号/固件/ID/故障/调试类），不参与映射");
        }
        for (int pi = 0; pi < props.size(); pi++) {
            if (usedP[pi]) continue;
            MiotSpec.Prop p = props.get(pi);
            String note = "没认出对应实体：" + p.key() + " " + nameOf(p);
            // v510：以前只说「没认出」，用户还得自己翻 2000 多条实体找。
            // 这里把还空着、分数够得上匹配线的实体附在后面（只是建议，不写进 haMap）。
            List<String> cands = topCandidates(p, pool, usedE, shared);
            if (!cands.isEmpty()) note += "　候选：" + joinStrings(cands);
            plan.notes.add(note);
        }
        return plan;
    }

    /**
     * 一个 HA 实体最多承载几条规则（v512）。
     *
     * <p>空调/风扇/灯/播放器这类「一个实体多种能力」的域放开到 6 条，其余保持 1 条：
     * 传感器、开关、下拉框再配多条就一定是错配。
     */
    private static int maxRulesOf(String domain) {
        if ("climate".equals(domain) || "fan".equals(domain) || "light".equals(domain)
                || "media_player".equals(domain) || "vacuum".equals(domain)
                || "humidifier".equals(domain) || "water_heater".equals(domain)) return 6;
        return 1;
    }

    /**
     * 把没对上选项的档自动改挂到别的实体（v513）。
     *
     * <p>先找同义的 switch/input_boolean（睡眠模式、静音），再找另一个下拉框里同名选项。
     * 填进 {@link Slot#altEntity} 等字段，界面能逐档看到、也能改；拼 caseMap 由
     * {@link Proposal#caseMapOfSlots()} 统一做。
     */
    private static void fillAltSlots(Proposal q, List<HaEntity> pool, boolean[] usedE) {
        if (q == null || q.slots.isEmpty()) return;
        for (Slot s : q.slots) {
            if (s.ignored || (s.ha != null && !s.ha.trim().isEmpty()) || s.hasAlt()) continue;
            if (s.miLabel == null || s.miLabel.trim().isEmpty()) continue;
            for (int i = 0; i < pool.size(); i++) {
                if (usedE != null && i < usedE.length && usedE[i]) continue;
                String[] hit = altMatch(pool.get(i), s.miLabel);
                if (hit == null) continue;
                if (usedE != null && i < usedE.length) usedE[i] = true;
                s.altEntity = hit[0];
                s.altService = hit[1];
                s.altOff = hit[2];
                s.altParams = hit[3];
                break;
            }
        }
    }

    /**
     * 界面用：某个米家档名能改挂到哪些实体（v513）。
     *
     * <p>返回 {显示名, 实体, 开服务, 关服务, 参数}；开关显示成「睡眠模式（switch.xxx）」，
     * 下拉显示成「工作模式·母婴（select.xxx）」。
     */
    public static List<String[]> altTargetsFor(String label, List<HaEntity> pool) {
        List<String[]> out = new ArrayList<String[]>();
        if (label == null || label.trim().isEmpty() || pool == null) return out;
        for (HaEntity e : pool) {
            String[] hit = altMatch(e, label);
            if (hit == null) continue;
            String shown = hit[4];
            out.add(new String[]{shown, hit[0], hit[1], hit[2], hit[3]});
        }
        return out;
    }

    /** 单个实体与档名同族时返回 {实体, 开服务, 关服务, 参数, 显示名}，否则 null。*/
    private static String[] altMatch(HaEntity e, String label) {
        if (e == null || e.domain == null) return null;
        if ("switch".equals(e.domain) || "input_boolean".equals(e.domain)) {
            if (!sameFamily(label, e.name)) return null;
            return new String[]{e.id, e.domain + ".turn_on", e.domain + ".turn_off", "",
                    e.name + "（" + e.id + "）"};
        }
        if ("select".equals(e.domain) || "input_select".equals(e.domain)) {
            JSONArray opts = e.attrs == null ? null : e.attrs.optJSONArray("options");
            if (opts == null) return null;
            for (int k = 0; k < opts.length(); k++) {
                String o = opts.optString(k, "").trim();
                if (o.isEmpty() || !sameFamily(label, o)) continue;
                return new String[]{e.id, e.domain + ".select_option", "", "option=" + o,
                        e.name + "·" + o + "（" + e.id + "）"};
            }
        }
        return null;
    }

    /**
     * 这条规则能不能按值分发（v512）。
     *
     * <p>条件：属性是枚举模式、规则里已有 slots、且这个 HA 域存在「把某个值当一项下发」的服务。
     * 比例折算出来的档位（{@code tier}）不算——那种是连续量，拆成多个实体反而会跳档。
     */
    private static boolean supportsCases(HaEntity e, Proposal q) {
        if (q == null || q.slots.isEmpty()) return false;
        for (Slot s : q.slots) if (s.tier) return false;
        return slotServiceOf(e == null ? "" : e.domain, q) != null;
    }

    /**
     * 「值 → 服务 + 参数名」对照表（v512）。
     *
     * <p>优先用规则自己已经定好的 numService/numAttr（climate 的 hvac_mode 规则就是这种），
     * 拿不到再按 HA 域查表。返回 null 表示这个域不支持按值分发（灯、窗帘、锁这类）。
     */
    private static String[] slotServiceOf(String domain, Proposal q) {
        if (q != null && !q.numService.trim().isEmpty() && !q.numAttr.trim().isEmpty()) {
            return new String[]{q.numService.trim(), q.numAttr.trim()};
        }
        if ("select".equals(domain) || "input_select".equals(domain)) {
            return new String[]{domain + ".select_option", "option"};
        }
        if ("fan".equals(domain)) return new String[]{"fan.set_preset_mode", "preset_mode"};
        if ("climate".equals(domain)) return new String[]{"climate.set_hvac_mode", "hvac_mode"};
        if ("humidifier".equals(domain)) return new String[]{"humidifier.set_mode", "mode"};
        if ("water_heater".equals(domain)) {
            return new String[]{"water_heater.set_operation_mode", "operation_mode"};
        }
        if ("vacuum".equals(domain)) return new String[]{"vacuum.set_fan_speed", "fan_speed"};
        if ("media_player".equals(domain)) return new String[]{"media_player.select_source", "source"};
        return null;
    }


    /** 某个属性没落位时，从还没被占用的实体里挑最像的两条，附在 notes 里给用户手补。*/
    private static List<String> topCandidates(MiotSpec.Prop p, List<HaEntity> pool,
                                              boolean[] usedE, String shared) {
        List<Object[]> scored = new ArrayList<Object[]>();
        for (int i = 0; i < pool.size(); i++) {
            if (usedE[i]) continue;
            int sc = pairScore(pool.get(i), p, shared);
            if (sc >= 10) scored.add(new Object[]{Integer.valueOf(i), Integer.valueOf(sc)});
        }
        java.util.Collections.sort(scored, new java.util.Comparator<Object[]>() {
            @Override
            public int compare(Object[] a, Object[] b) {
                return ((Integer) b[1]).intValue() - ((Integer) a[1]).intValue();
            }
        });
        List<String> out = new ArrayList<String>();
        for (int i = 0; i < scored.size() && i < 2; i++) {
            out.add(pool.get(((Integer) scored.get(i)[0]).intValue()).id + "(" + scored.get(i)[1] + ")");
        }
        return out;
    }

    /**
     * 同一台设备在 HA 里通常共用一个实体 id 前缀（zhi_neng_chu_quan_yi_pro_max_xxx），
     * 取出现次数最多的那个 token 前缀；同前缀的实体优先，避免把邻居设备的电源配进来。
     */
    private static String sharedPrefix(List<HaEntity> pool) {
        java.util.Map<String, Integer> freq = new java.util.HashMap<String, Integer>();
        for (HaEntity e : pool) {
            String oid = objectId(e.id);
            String[] tk = oid.split("_");
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < tk.length - 1 && i < 10; i++) {
                if (sb.length() > 0) sb.append('_');
                sb.append(tk[i]);
                int n = sb.length();
                if (n < 6) continue;
                Integer c = freq.get(sb.toString());
                freq.put(sb.toString(), c == null ? 1 : c + 1);
            }
        }
        String best = "";
        int bestCount = 0;
        for (java.util.Map.Entry<String, Integer> en : freq.entrySet()) {
            int c = en.getValue();
            if (c < 3) continue;
            if (c > bestCount || (c == bestCount && en.getKey().length() > best.length())) {
                best = en.getKey();
                bestCount = c;
            }
        }
        return best;
    }

    private static String objectId(String entityId) {
        if (entityId == null) return "";
        int dot = entityId.indexOf('.');
        return dot > 0 ? entityId.substring(dot + 1) : entityId;
    }

    /** 属性 ↔ 实体 的契合分：domain 决定能不能用，名称重合决定是不是这个功能。*/
    private static int pairScore(HaEntity e, MiotSpec.Prop p, String sharedPrefix) {
        int s = domainFit(e, p) + nameScore(e, p);
        if (sharedPrefix != null && !sharedPrefix.isEmpty()
                && objectId(e.id).contains(sharedPrefix)) s += 6;
        String n = e.name == null ? "" : e.name;
        boolean looksLock = n.contains("童锁") || n.contains("儿童锁") || n.contains("安全锁");
        Kind k = kindOf(p);
        if (looksLock && k != Kind.LOCK) s -= 14;          // 童锁开关绝不能配成电源
        if (k == Kind.LOCK && !looksLock) s -= 8;
        boolean looksPower = n.contains("电源") || n.contains("开关") || n.contains("开关机");
        if (k == Kind.POWER && looksPower) s += 8;
        // 名字里没「电源/开关」的 switch 不要当主电源：童锁、净化这类开关靠这一条被挡开
        if (k == Kind.POWER && !looksPower && !"fan".equals(e.domain)) s -= 10;
        if (k != Kind.POWER && looksPower && "switch".equals(e.domain)) s -= 8;
        if (k == Kind.FAN && (n.contains("净化") || n.contains("风"))) s += 8;
        return s;
    }

    private static int domainFit(HaEntity e, MiotSpec.Prop p) {
        String d = e.domain;
        Kind k = kindOf(p);
        switch (d) {
            case "switch":
            case "input_boolean":
                if (k == Kind.POWER) return 14;
                if (k == Kind.LOCK) return 4;
                if (p.isBool()) return 6;
                return 2;
            case "select":
            case "input_select":
                if (k == Kind.MODE) return 16;
                return p.hasValueList() ? 8 : 2;
            case "fan":
                // v512：风扇也有预设模式（自动 / 睡眠 / 自然风），以前只认风速，预设一律配丢
                return (k == Kind.FAN || k == Kind.POWER || k == Kind.MODE) ? 14 : 2;
            case "number":
            case "input_number":
                return p.range != null ? 14 : 2;
            case "sensor":
                return (!p.writable() && !p.isBool()) ? 12 : 2;
            case "binary_sensor":
                return (!p.writable() && (p.isBool() || p.hasValueList())) ? 12 : 2;
            case "lock":
                return k == Kind.LOCK ? 16 : 2;
            case "climate":
                return (k == Kind.MODE || k == Kind.FAN || k == Kind.TARGET_TEMP) ? 14 : 2;
            case "humidifier":
                if (k == Kind.MODE) return 16;                 // v512：available_modes
                if (k == Kind.TARGET_HUMIDITY || k == Kind.HUMIDITY) return 14;
                return k == Kind.POWER ? 8 : 2;
            case "water_heater":
                if (k == Kind.MODE) return 16;                 // v512：operation_list
                if (k == Kind.TARGET_TEMP || k == Kind.TEMPERATURE) return 14;
                return k == Kind.POWER ? 8 : 2;
            case "media_player":
                if (k == Kind.MODE) return 14;                 // v512：source_list
                if (k == Kind.VOLUME) return 16;
                return k == Kind.POWER ? 8 : 2;
            case "vacuum":
                return (k == Kind.FAN || k == Kind.POWER) ? 14 : 2;
            default:
                return 2;
        }
    }

    /** 名称重合度：spec 里的中文名/枚举名，与 HA 实体名的最长公共子串（≥2 字才计分）。*/
    /**
     * 一个属性参与比对的全部文案（属性名 + 枚举值名），v519 起预先小写并建「二字组」索引。
     *
     * <p>整机识别是 500 实体 × 30 属性的两两打分，以前每个 pair 都现场 toLowerCase 一遍、
     * 属性带 8 个枚举值时单 pair 就要跑 18 次最长公共子串——这是点按钮卡一下的主因。
     */
    private static final class NameHay {
        final String text;
        private final java.util.HashSet<String> bigrams;

        NameHay(String raw) {
            text = raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
            bigrams = new java.util.HashSet<String>();
            for (int i = 0; i + 1 < text.length(); i++) {
                bigrams.add(text.substring(i, i + 2));
            }
        }

        boolean sharesBigram(String nameLower) {
            if (bigrams.isEmpty()) return false;
            for (int i = 0; i + 1 < nameLower.length(); i++) {
                if (bigrams.contains(nameLower.substring(i, i + 2))) return true;
            }
            return false;
        }
    }

    private static final java.util.Map<MiotSpec.Prop, NameHay[]> HAY_CACHE =
            java.util.Collections.synchronizedMap(
                    new java.util.WeakHashMap<MiotSpec.Prop, NameHay[]>());

    private static NameHay[] haysOf(MiotSpec.Prop p) {
        NameHay[] hit = HAY_CACHE.get(p);
        if (hit != null) return hit;
        List<NameHay> out = new ArrayList<NameHay>();
        addHay(out, p.comment);
        addHay(out, p.description);
        for (MiotSpec.ValueUnit v : p.valueList) {
            addHay(out, v.comment);
            addHay(out, v.description);
        }
        NameHay[] arr = out.toArray(new NameHay[0]);
        HAY_CACHE.put(p, arr);
        return arr;
    }

    private static void addHay(List<NameHay> out, String raw) {
        if (raw == null || raw.trim().isEmpty()) return;
        for (NameHay h : out) if (h.text.equals(raw.trim().toLowerCase(Locale.ROOT))) return;
        out.add(new NameHay(raw));
    }

    private static int nameScore(HaEntity e, MiotSpec.Prop p) {
        String name = e.name == null ? "" : e.name;
        if (name.isEmpty()) return 0;
        int best = 0;
        String lower = name.toLowerCase(Locale.ROOT);
        int cap = lower.length();
        for (NameHay h : haysOf(p)) {
            int max = Math.min(cap, h.text.length());
            if (best >= max || !h.sharesBigram(lower)) continue;
            int n = lcsLower(lower, h.text, best);
            if (n > best) best = n;
        }
        return best >= 2 ? best * 3 : 0;
    }

    /** 已小写的两个串的最长公共子串；best 传当前最优，够长就提前收手。*/
    private static int lcsLower(String x, String y, int best) {
        int limit = Math.min(x.length(), y.length());
        for (int i = 0; i < x.length(); i++) {
            if (x.length() - i <= best) break;
            for (int j = 0; j < y.length(); j++) {
                if (y.length() - j <= best) break;
                int len = 0;
                while (i + len < x.length() && j + len < y.length() && x.charAt(i + len) == y.charAt(j + len)) len++;
                if (len > best) best = len;
            }
        }
        return best;
    }

    /** 最长公共子串（忽略大小写）；中文按字算，2 字即"同一个功能"。*/
    private static int lcs(String a, String b) {
        if (a == null || b == null || a.isEmpty() || b.isEmpty()) return 0;
        String x = a.toLowerCase(Locale.ROOT);
        String y = b.toLowerCase(Locale.ROOT);
        int best = 0;
        for (int i = 0; i < x.length(); i++) {
            for (int j = 0; j < y.length(); j++) {
                int len = 0;
                while (i + len < x.length() && j + len < y.length() && x.charAt(i + len) == y.charAt(j + len)) len++;
                if (len > best) best = len;
            }
        }
        return best;
    }

    /** 没有现成分支能拼出的规则：只读规则、布尔开关、枚举下拉、数值带偏移。*/
    private static Proposal fallbackRule(HaEntity e, MiotSpec.Prop p) {
        if (e == null || p == null) return null;
        if (isSystemProp(p)) return null;            // v511：系统属性永不兜底
        if (!domainAccepts(e, p)) return null;       // v511：类型/名字对不上就不配
        Proposal q = new Proposal(p.key(), e.id, nameOf(p));
        String d = e.domain;
        if (!p.writable()) {
            q.readOnly = true;
        } else if (p.isBool()) {
            q.on = d + ".turn_on";
            q.off = d + ".turn_off";
        } else if (p.hasValueList() && ("select".equals(d) || "input_select".equals(d))) {
            q.numService = d + ".select_option";
            q.numAttr = "option";
            fillSlots(q, p, e.attrs.optJSONArray("options"), Kind.MODE);
            if (q.enumMapOfSlots().isEmpty()) return null;
        } else {
            q.numService = d + ".set_value";
            q.numAttr = "value";
            applyRangeOffset(q, p, e);
        }
        return q;
    }

    /** 数值型属性（uint、int、float、double）：传感器兜底只认真数值，字符串和 bool 不算。 */
    private static boolean isNumericProp(MiotSpec.Prop p) {
        if (p == null || p.isBool() || p.isString()) return false;
        String f = p.format == null ? "" : p.format.toLowerCase(Locale.ROOT);
        return f.startsWith("uint") || f.startsWith("int") || f.equals("float") || f.equals("double");
    }

    /**
     * 兜底前的类型闸门（v511）：整机识别在「拿不到专用候选」时会走 {@link #fallbackRule}，
     * 以前对类型不设限，于是相对湿度被写成 number.set_value、屏亮度被写成 binary_sensor.set_value、
     * 空气质量状态被当成甲醛浓度。这里按 HA domain 只放行语义对得上的属性，
     * 且要求名字至少重合 2 字（传感器类要 3 字，避免「浓度」这种通用词串味）。
     */
    private static boolean domainAccepts(HaEntity e, MiotSpec.Prop p) {
        String d = e.domain;
        if (p.isString()) return false;
        if ("sensor".equals(d)) {
            if (p.writable() || !isNumericProp(p)) return false;
            return nameScore(e, p) >= 9;
        }
        if ("binary_sensor".equals(d)) {
            boolean twoVal = p.hasValueList() && p.valueList.size() == 2;
            if (!p.isBool() && !twoVal) return false;
            return nameScore(e, p) >= 6;
        }
        if ("number".equals(d)) {
            if (!p.writable() || !isNumericProp(p)) return false;
            return nameScore(e, p) >= 6;
        }
        if ("switch".equals(d) || "input_boolean".equals(d)) {
            return p.writable() && p.isBool() && nameScore(e, p) >= 6;
        }
        if ("select".equals(d) || "input_select".equals(d)) {
            return p.writable() && p.hasValueList() && nameScore(e, p) >= 6;
        }
        if ("fan".equals(d)) {
            return (p.isBool() || p.hasValueList() || p.range != null) && nameScore(e, p) >= 6;
        }
        return true;   // 灯/空调/窗帘/锁/扫地机这些专用分支已经先跑过，走到兜底说明类型大致成立
    }

    /** 档位偏移：HA 的 min 与 spec 的 min 差几档就补几，0/1/2 ↔ 2/3/4 这类靠它自动对上。*/
    private static void applyRangeOffset(Proposal q, MiotSpec.Prop p, HaEntity e) {
        if (p == null || p.range == null || e == null || e.attrs == null) return;
        if (!e.attrs.has("min")) return;
        double haMin = e.attrs.optDouble("min", Double.NaN);
        if (Double.isNaN(haMin)) return;
        double miMin = p.range[0];
        double off = haMin - miMin;
        if (off != 0d && Math.abs(off) <= 20d) q.numOffset = off;
    }

    private static void proposeNumber(MiotSpec spec, HaEntity e, Set<String> used, List<Proposal> out) {
        MiotSpec.Prop p = takeRange(spec, used, e);
        if (p == null) {
            // v511：档位类属性常常只有 value-list 没有 range，以前整条规则都生成不出来，
            // 于是「强效档位」这种 number 要么配丢、要么被 fallbackRule 配到别的字段上。
            MiotSpec.Prop gear = takeGearList(spec, used, e);
            if (gear != null) {
                Proposal q = gearNumberProposal(gear, e);
                if (q != null) out.add(q);
            }
            return;
        }
        Proposal q = new Proposal(p.key(), e.id, nameOf(p));
        q.title = "数值";
        q.numService = "number.set_value";
        q.numAttr = "value";
        applyRangeOffset(q, p, e);
        q.detail = "读主状态，下发 number.set_value(value)"
                + (q.numOffset != 0d ? "（自动补偏移 " + (int) q.numOffset + "）" : "");
        out.add(q);
    }

    /** 把米家 N 档均分到 HA number 的 [min, max] 区间：每档一个数值，走 slots → enumMap。*/
    private static Proposal gearNumberProposal(MiotSpec.Prop p, HaEntity e) {
        JSONObject a = e.attrs == null ? new JSONObject() : e.attrs;
        double haMin = a.has("min") ? a.optDouble("min", 0d) : 0d;
        double step = a.has("step") ? a.optDouble("step", 1d) : 1d;
        if (!(step > 0d) || Double.isNaN(step)) step = 1d;
        double haMax = a.has("max") ? a.optDouble("max", Double.NaN) : Double.NaN;
        Proposal q = new Proposal(p.key(), e.id, nameOf(p));
        q.title = "档位";
        q.numService = "number.set_value";
        q.numAttr = "value";
        q.round = true;
        int idx = 0, overflow = 0;
        for (MiotSpec.ValueUnit v : p.valueList) {
            int mi;
            try {
                mi = Integer.parseInt(String.valueOf(v.value).trim());
            } catch (Exception ex) {
                continue;
            }
            double hv = haMin + idx * step;
            idx++;
            if (!Double.isNaN(haMax) && hv > haMax) {
                overflow++;
                continue;
            }
            Slot s = new Slot(mi, labelOf(v));
            s.tier = true;
            s.ha = trimNum(hv);
            s.options.add(s.ha);
            q.slots.add(s);
        }
        if (q.slots.isEmpty()) return null;
        if (overflow > 0) {
            q.status = Status.NEEDS_CHOICE;
            q.warning = "米家有 " + (q.slots.size() + overflow) + " 档，HA 区间只放得下 "
                    + q.slots.size() + " 档，多出的 " + overflow + " 档没有落点";
        }
        q.detail = "按档折算：第 1 档 = HA " + trimNum(haMin) + "，逐档 +" + trimNum(step)
                + "；下发 number.set_value(value)";
        return q;
    }

    /** 可写、有数值区间、且不是空调设定温度那类（那些归 climate 分支）；v510 按实体名择优。*/
    private static MiotSpec.Prop takeRange(MiotSpec spec, Set<String> used, HaEntity e) {
        if (spec == null) return null;
        MiotSpec.Prop first = null;
        MiotSpec.Prop best = null;
        int bestScore = 0;
        int candidates = 0;
        for (MiotSpec.Prop p : spec.allProps()) {
            if (isSystemProp(p)) continue;
            // v511：只写字段（滤芯调试计时、心跳、RFID 写口）读不回来，配上去就是死规则
            if (!p.writable() || !p.readable()) continue;
            if (p.range == null || p.isBool()) continue;
            if (used.contains(p.key())) continue;
            Kind k = kindOf(p);
            if (k == Kind.TARGET_TEMP || k == Kind.TARGET_HUMIDITY || k == Kind.BRIGHTNESS) continue;
            candidates++;
            if (first == null) first = p;
            int sc = nameScore(e, p);
            if (sc > bestScore) {
                bestScore = sc;
                best = p;
            }
        }
        // v511：多个候选、名字一个都对不上时不再「取第一个」——净化器的 number 档位
        // 以前就这样落到了「滤芯已使用时间-调试用」（0-3500）上。只有唯一候选才免打分。
        MiotSpec.Prop pick = best != null ? best : (candidates == 1 ? first : null);
        if (pick != null) used.add(pick.key());
        return pick;
    }

    /**
     * 可写 + 带 value-list 的档位属性（档位常常只写 VL、没有 range），按实体名挑（v511）。
     *
     * <p>只认「档 / 级 / level / step」这类属性名，且实体名也得沾「档」，否则宁可返回 null——
     * 免得把「模式」当成档位、或把「屏亮度」当成风扇档。
     */
    private static MiotSpec.Prop takeGearList(MiotSpec spec, Set<String> used, HaEntity e) {
        if (spec == null) return null;
        MiotSpec.Prop best = null;
        int bestScore = 0;
        for (MiotSpec.Prop p : spec.allProps()) {
            if (isSystemProp(p)) continue;
            if (!p.writable() || !p.hasValueList() || p.valueList.size() < 2) continue;
            if (used.contains(p.key())) continue;
            Kind k = kindOf(p);
            if (k == Kind.MODE || k == Kind.TARGET_TEMP || k == Kind.TARGET_HUMIDITY
                    || k == Kind.BRIGHTNESS || k == Kind.COLOR_TEMP || k == Kind.POSITION) continue;
            String nm = nameOf(p);
            String slug = slugOf(p);
            boolean gearWord = nm.contains("档") || nm.contains("级")
                    || slug.contains("level") || slug.contains("gear") || slug.contains("speed");
            if (!gearWord) continue;
            String en = e == null || e.name == null ? "" : e.name;
            int sc = nameScore(e, p);
            if (sc == 0 && !en.contains("档")) continue;
            if (sc > bestScore) {
                bestScore = sc;
                best = p;
            }
        }
        if (best != null) used.add(best.key());
        return best;
    }

    /* ---------- 写回 haMap ---------- */

    /**
     * 把选中的候选合并进现有 haMap：同 prop 的旧条目替换，保留用户别的规则。
     * 解析失败时直接以新规则重建，并把原文本丢掉（调用方已经提示保存）。
     */
    public static String merge(String existing, List<Proposal> chosen) throws Exception {
        return merge(existing, chosen, null);
    }

    /**
     * @param dropProps 本次勾选但没能生成规则的属性（比如设定湿度还没选来源实体）。
     *                  这些 prop 的旧条目也必须一起删掉，否则旧的错误规则会原地留着
     *                  ——用户看到的就是「重新生成了还是一条老的错误映射」。
     */
    public static String merge(String existing, List<Proposal> chosen, Set<String> dropProps)
            throws Exception {
        JSONArray out = new JSONArray();
        Set<String> props = new HashSet<>();
        for (Proposal p : chosen) props.add(p.prop);
        if (dropProps != null) props.addAll(dropProps);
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

    /* ---------- 已有 haMap 反向展开（编辑当前配置） ---------- */

    /**
     * 把已经生效的 haMap 反向展开成可编辑的条目（v515）。
     *
     * <p>以前「③ 确认映射」只服务自动识别 / 选实体那一次：配置写好以后，想改某一档
     * （米家 3 档对 HA 4 档）或某个换算倍数，只能整段删掉重配。这里按现有 JSON 逐条重建
     * {@link Proposal}：档位表从 caseMap / enumMap 还原、当前选中的 HA 档标出来，
     * 单位换算沿用已存的 numScale，弹窗里改完覆盖同名 prop 即可。
     *
     * <p>不猜新值：还原不出来的档一律留空/忽略，等用户在弹窗里点选。
     */
    /**
     * 把「首次自动识别」的标题/说明抄到编辑态规则上（v518）。
     *
     * <p>同一台设备第一次配和再次编辑必须看到同一套文案，否则「当前温度（仅同步）」会被写成
     * 「只读同步」。只抄文案和缺省单位，不覆盖用户已存的取值。
     */
    private static void alignTextWithPropose(MiotSpec spec, HaEntity he, String propKey, Proposal q) {
        if (he == null || spec == null || q == null) return;
        try {
            for (Proposal cand : propose(spec, he)) {
                if (cand == null || !propKey.equals(cand.prop)) continue;
                if (!cand.title.isEmpty()) q.title = cand.title;
                if (!cand.detail.isEmpty()) q.detail = cand.detail;
                if (q.haUnit.isEmpty()) q.haUnit = cand.haUnit;
                return;
            }
        } catch (Throwable ignored) {
            // propose 依赖实体属性，个别字段缺失时保持编辑态自有文案
        }
    }

    public static DevicePlan planFromHaMap(String json, MiotSpec spec, List<HaEntity> all) {
        DevicePlan plan = new DevicePlan();
        JSONArray arr;
        try {
            arr = new JSONArray(json == null || json.trim().isEmpty() ? "[]" : json.trim());
        } catch (Exception bad) {
            plan.notes.add("当前 haMap 不是合法 JSON 数组，先把 JSON 修好再进来编辑");
            return plan;
        }
        List<HaEntity> pool = all == null ? new ArrayList<HaEntity>() : all;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            String propKey = o.optString("prop", "").trim();
            if (propKey.isEmpty()) continue;
            MiotSpec.Prop mp = propOf(spec, propKey);
            String entityId = o.optString("entity", "").trim();
            HaEntity he = entityOf(pool, entityId);
            if (entityId.isEmpty()) {
                plan.notes.add(propKey + " 这条没有 entity，已跳过");
                continue;
            }
            Proposal q = new Proposal(propKey, entityId, mp == null ? "" : nameOf(mp));
            q.attr = o.optString("attr", "").trim();
            q.on = o.optString("on", "").trim();
            q.off = o.optString("off", "").trim();
            q.numService = o.optString("numService", "").trim();
            q.numAttr = o.optString("numAttr", "").trim();
            q.numScale = o.optDouble("numScale", 1d);
            q.numOffset = o.optDouble("numOffset", 0d);
            q.round = "true".equalsIgnoreCase(o.optString("enumRound", "").trim());
            String caseMap = o.optString("caseMap", "").trim();
            String enumMap = o.optString("enumMap", "").trim();
            // 只读 = 一条下发服务都没有。旧写法让 read:true 单独翻成只读，
            // 结果带 on/off 的开关从编辑入口进来被降级成「只读同步」（v518 修掉）。
            q.readOnly = q.on.isEmpty() && q.numService.isEmpty()
                    && caseMap.isEmpty() && enumMap.isEmpty();
            if (he != null && he.attrs != null) {
                q.haUnit = he.attrs.optString("unit_of_measurement", "").trim();
            }
            if (mp != null && mp.unit != null) q.miUnit = mp.unit.trim();

            Kind kind = mp == null ? Kind.OTHER : kindOf(mp);
            boolean boolProp = mp == null || mp.isBool();
            List<String> opts = slotOptions(he, kind);
            if (!caseMap.isEmpty() && !boolProp) {
                buildSlots(q, mp, opts, caseMap, true);
                if (q.numService.isEmpty() || q.numAttr.isEmpty()) {
                    String[] svc = slotServiceOf(he == null ? "" : he.domain, q);
                    if (svc != null) {
                        q.numService = svc[0];
                        q.numAttr = svc[1];
                    }
                }
                q.caseMap = q.caseMapOfSlots();
                q.detail = "当前按米家值分别去操作："
                        + (q.caseSummary().isEmpty() ? "（暂无可读目标）" : q.caseSummary());
            } else if (!enumMap.isEmpty() && !boolProp) {
                buildSlots(q, mp, opts, enumMap, false);
            }
            if (boolProp && q.slots.isEmpty() && !enumMap.isEmpty()) {
                // 布尔属性上的 enumMap 是「HA 主状态反查成 0/1」（空调电源），原样留着
                q.enumMap = enumMap;
            }
            q.title = titleOf(he, q, kind);
            alignTextWithPropose(spec, he, propKey, q);
            StringBuilder w = new StringBuilder("这是当前生效的配置，改完点「写入 haMap」会覆盖这一条");
            if (he == null) w.append("；HA 里暂时找不到这个实体，下拉为空不代表配置丢了");
            q.warning = w.toString();
            if (he != null && ("unavailable".equalsIgnoreCase(he.state)
                    || "unknown".equalsIgnoreCase(he.state))) {
                q.warning = q.warning + "；实体当前不可用";
            }
            if (!q.slots.isEmpty()) {
                int unused = 0;
                List<String> used = new ArrayList<String>();
                for (Slot sl : q.slots) {
                    if (!sl.ha.isEmpty()) used.add(sl.ha.toLowerCase(Locale.ROOT));
                }
                for (String hv : opts) {
                    if (!used.contains(hv.toLowerCase(Locale.ROOT))) unused++;
                }
                q.extraHa.clear();
                for (String hv : opts) {
                    if (!used.contains(hv.toLowerCase(Locale.ROOT))) q.extraHa.add(hv);
                }
                if (unused > 0) {
                    q.warning = q.warning + "；HA 还有 " + unused + " 个值没落到任何一档";
                }
            }
            q.status = Status.OK;
            plan.items.add(q);
            plan.count++;
        }
        try {
            JSONArray out = new JSONArray();
            for (Proposal q : plan.items) out.put(q.toJson());
            plan.json = out.toString();
        } catch (Throwable ignored) {
        }
        return plan;
    }

    private static String titleOf(HaEntity e, Proposal q, Kind kind) {
        if (!q.on.isEmpty()) return "开关";
        if (q.readOnly) return "只读同步";
        if (!q.slots.isEmpty()) {
            if (kind == Kind.FAN) return "风速";
            if (kind == Kind.MODE) return "模式";
            return "枚举";
        }
        if (!q.numService.isEmpty()) return "数值";
        return "映射";
    }

    private static MiotSpec.Prop propOf(MiotSpec spec, String key) {
        if (spec == null || key == null) return null;
        for (MiotSpec.Prop p : spec.allProps()) {
            if (p != null && key.equals(p.key())) return p;
        }
        return null;
    }

    private static HaEntity entityOf(List<HaEntity> all, String id) {
        if (all == null || id == null || id.trim().isEmpty()) return null;
        for (HaEntity e : all) {
            if (e != null && id.equalsIgnoreCase(e.id)) return e;
        }
        return null;
    }

    /** 该实体在界面上能提供的候选值（hvac_modes / fan_modes / options / ...）。*/
    static List<String> slotOptions(HaEntity e, Kind kind) {
        List<String> out = new ArrayList<String>();
        if (e == null || e.attrs == null) return out;
        JSONArray arr = null;
        String d = e.domain;
        if ("climate".equals(d)) {
            arr = e.attrs.optJSONArray(kind == Kind.FAN ? "fan_modes" : "hvac_modes");
        } else if ("fan".equals(d)) {
            arr = kind == Kind.FAN ? e.attrs.optJSONArray("fan_modes") : e.attrs.optJSONArray("fan_modes");
        } else if ("select".equals(d) || "input_select".equals(d)) {
            arr = e.attrs.optJSONArray("options");
        } else if ("humidifier".equals(d)) {
            arr = e.attrs.optJSONArray("available_modes");
        } else if ("water_heater".equals(d)) {
            arr = e.attrs.optJSONArray("operation_list");
        } else if ("media_player".equals(d)) {
            arr = e.attrs.optJSONArray("source_list");
        } else if ("vacuum".equals(d)) {
            arr = e.attrs.optJSONArray("fan_speed_list");
        }
        if (arr == null) return out;
        Set<String> seen = new HashSet<String>();
        for (int i = 0; i < arr.length(); i++) {
            String v = arr.optString(i, "").trim();
            if (v.isEmpty() || !seen.add(v.toLowerCase(Locale.ROOT))) continue;
            out.add(v);
        }
        return out;
    }

    /**
     * 按 caseMap / enumMap 还原逐档对照表。
     *
     * <p>caseMap 形如 {@code 0=select.模式|select.select_option||option=智能,3=switch.睡眠|switch.turn_on|switch.turn_off}；
     * enumMap 形如 {@code 0:auto,1:fan_only}。表里没有的米家值也补一行（留空），方便接着往上配。
     */
    private static void buildSlots(Proposal q, MiotSpec.Prop mp, List<String> opts,
                                   String table, boolean caseForm) {
        java.util.Map<Integer, String[]> rows = new java.util.LinkedHashMap<Integer, String[]>();
        for (String entry : table.split(",")) {
            char sep = caseForm ? '=' : ':';
            int eq = entry.indexOf(sep);
            if (eq <= 0 || eq >= entry.length() - 1) continue;
            int mi;
            try {
                mi = Integer.parseInt(entry.substring(0, eq).trim());
            } catch (Exception bad) {
                continue;
            }
            String tail = entry.substring(eq + 1).trim();
            if (tail.isEmpty()) continue;
            if (caseForm) {
                String[] parts = tail.split("\\|", -1);
                String[] row = new String[4];
                for (int k = 0; k < 4; k++) row[k] = k < parts.length ? parts[k].trim() : "";
                rows.put(Integer.valueOf(mi), row);
            } else {
                rows.put(Integer.valueOf(mi), new String[]{tail});
            }
        }
        java.util.Map<Integer, String> labels = new java.util.HashMap<Integer, String>();
        List<Integer> order = new ArrayList<Integer>();
        for (Integer mi : rows.keySet()) order.add(mi);
        if (mp != null) {
            for (MiotSpec.ValueUnit v : mp.valueList) {
                int mi;
                try {
                    mi = Integer.parseInt(String.valueOf(v.value).trim());
                } catch (Exception bad) {
                    continue;
                }
                if (!labels.containsKey(Integer.valueOf(mi))) labels.put(Integer.valueOf(mi), labelOf(v));
                if (!rows.containsKey(Integer.valueOf(mi)) && !order.contains(Integer.valueOf(mi))) {
                    order.add(Integer.valueOf(mi));
                }
            }
        }
        for (Integer key : order) {
            int mi = key.intValue();
            String lb = labels.get(key);
            Slot s = new Slot(mi, lb == null ? String.valueOf(mi) : lb);
            s.options.addAll(opts);
            String[] row = rows.get(key);
            if (row != null) {
                if (!caseForm) {
                    s.ha = row[0];
                } else if (row[0].equalsIgnoreCase(q.entity)) {
                    for (String v : com.mijia.devicesim.logic.CaseParams.parse(row[3]).values()) {
                        s.ha = v;
                        break;
                    }
                } else if (!row[0].isEmpty()) {
                    s.altEntity = row[0];
                    s.altService = row[1];
                    s.altOff = row[2];
                    s.altParams = row[3];
                } else {
                    s.ha = "";
                }
            }
            // 当前值必须留在候选里，否则下拉框找不到已选中的那一项
            if (!s.ha.isEmpty() && !containsIgnoreCase(s.options, s.ha)) s.options.add(0, s.ha);
            q.slots.add(s);
        }
    }

    /* ---------- 单条映射「改挂实体」（数值类也能换来源） ---------- */

    /** 规则带 on/off 就是开关类：候选放控制实体，改挂时服务名也要跟着换域。*/
    public static boolean isControlRule(Proposal q) {
        return q != null && (!q.on.isEmpty() || !q.off.isEmpty());
    }

    /**
     * 改挂实体的候选（v516 / v518）。
     *
     * <p>按米家属性的性质分三类放行，不再只看「是不是只读」：
     * <ul>
     *   <li>开关类（规则带 on/off）：switch / input_boolean / fan / light / climate —— 控制类实体本来就该能换；</li>
     *   <li>只读数值：sensor / number / input_number，另外 climate / weather 只要有数值属性
     *       （current_temperature、current_humidity 这类）也放进来，读数照样取得出来；</li>
     *   <li>下发型数值：只在同域里换，服务名（number.set_value 等）不会串。</li>
     * </ul>
     */
    public static List<HaEntity> repointCandidates(Proposal q, List<HaEntity> all, int limit) {
        List<HaEntity> out = new ArrayList<HaEntity>();
        if (q == null || all == null || all.isEmpty()) return out;
        boolean control = isControlRule(q);
        String curDomain = domainOfEntity(q.entity);
        List<HaEntity> pool = new ArrayList<HaEntity>();
        for (HaEntity e : all) {
            if (e == null || e.isUnavailable()) continue;
            if (control) {
                if ("switch".equals(e.domain) || "input_boolean".equals(e.domain)
                        || "fan".equals(e.domain) || "light".equals(e.domain)
                        || "climate".equals(e.domain)) pool.add(e);
            } else if (q.readOnly) {
                if ("sensor".equals(e.domain) || "number".equals(e.domain)
                        || "input_number".equals(e.domain)) {
                    pool.add(e);
                } else if ("climate".equals(e.domain) || "weather".equals(e.domain)) {
                    if (!numericAttrOf(e, q.miUnit).isEmpty()) pool.add(e);
                }
            } else if (!curDomain.isEmpty() && curDomain.equals(e.domain)) {
                pool.add(e);
            }
        }
        java.util.Collections.sort(pool, (a, b) -> repointScore(b, q) - repointScore(a, q));
        int n = limit <= 0 ? pool.size() : Math.min(limit, pool.size());
        for (int i = 0; i < n; i++) out.add(pool.get(i));
        return out;
    }

    /**
     * 从实体属性里挑一个能用的数值属性（climate / weather 用）。
     *
     * <p>climate 的 state 是 cool/heat，取温度必须读 attributes.current_temperature；
     * 所以这类实体不能只看 state 就判「不可用」。
     */
    public static String numericAttrOf(HaEntity e, String miUnit) {
        if (e == null || e.attrs == null) return "";
        List<String> numeric = new ArrayList<String>();
        java.util.Iterator<String> it = e.attrs.keys();
        while (it.hasNext()) {
            String k = it.next();
            Object v = e.attrs.opt(k);
            if (v instanceof Number) numeric.add(k);
        }
        if (numeric.isEmpty()) return "";
        String u = unitKey(miUnit);
        String[] prefer;
        if (u.equals("c") || u.equals("f") || u.startsWith("deg")) {
            prefer = new String[]{"current_temperature", "temperature"};
        } else if (u.contains("%") || u.contains("rh")) {
            prefer = new String[]{"current_humidity", "humidity"};
        } else {
            prefer = new String[]{"value", "density", "concentration"};
        }
        for (String want : prefer) {
            for (String k : numeric) {
                if (k.equalsIgnoreCase(want)) return k;
            }
        }
        for (String k : numeric) {
            if (k.toLowerCase(Locale.ROOT).startsWith("current")) return k;
        }
        return numeric.get(0);
    }

    /** 排序分：开关类看名称重合；数值类看单位、数值属性、当前值是不是数字。*/
    private static int repointScore(HaEntity e, Proposal q) {
        int sc = 0;
        String want = q.propName == null ? "" : q.propName.trim();
        if (!want.isEmpty()) {
            sc += Math.min(60, lcs(e.name.toLowerCase(Locale.ROOT),
                    want.toLowerCase(Locale.ROOT)) * 3);
        }
        String unit = q.miUnit == null ? "" : q.miUnit.trim();
        String u = e.attrs == null ? "" : e.attrs.optString("unit_of_measurement", "").trim();
        if (!unit.isEmpty() && !u.isEmpty()) {
            sc += unitKey(u).equals(unitKey(unit)) ? 1000 : 10;
        }
        if (!isControlRule(q)) {
            String attr = numericAttrOf(e, unit);
            if (!attr.isEmpty() && !isNumberText(e.state)) sc += 300;   // climate/weather 走属性
            if (!isNumberText(e.state) && attr.isEmpty()) sc -= 20;
        }
        return sc;
    }

    /**
     * 改挂候选再按「实体类型 + 关键词」过一遍（v517）。
     *
     * <p>候选动辄几百条（sensor.number 混在一起），弹窗里必须先筛再看：先用类型挑
     * 传感器还是数值，再按键词搜 id / 名称；limit 只截断显示条数，不影响计数。
     */
    public static List<HaEntity> filterRepoints(List<HaEntity> cands, String domain,
                                                String query, int limit) {
        List<HaEntity> out = new ArrayList<HaEntity>();
        if (cands == null) return out;
        String d = domain == null ? "" : domain.trim();
        String q = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        for (HaEntity e : cands) {
            if (e == null) continue;
            if (!d.isEmpty() && !d.equals(e.domain)) continue;
            if (!q.isEmpty()) {
                String hay = (e.id + " " + e.name).toLowerCase(Locale.ROOT);
                if (!hay.contains(q)) continue;
            }
            out.add(e);
        }
        if (limit > 0 && out.size() > limit) return new ArrayList<HaEntity>(out.subList(0, limit));
        return out;
    }

    /** 单位比较前先归一：µg/μg 都写成 ug，m³ 写成 m3，℃ 写成 c。*/
    static String unitKey(String u) {
        if (u == null) return "";
        String s = u.trim().toLowerCase(Locale.ROOT).replace(" ", "");
        s = s.replace("\u00b5g", "ug").replace("\u03bcg", "ug")
                .replace("m³", "m3").replace("°c", "c").replace("℃", "c");
        return s;
    }

    private static boolean isNumberText(String state) {
        if (state == null) return false;
        try {
            Double.parseDouble(state.trim());
            return true;
        } catch (Exception bad) {
            return false;
        }
    }

    private static String domainOfEntity(String id) {
        if (id == null) return "";
        int dot = id.indexOf('.');
        return dot > 0 ? id.substring(0, dot).trim() : "";
    }

    /** 改挂后按两侧单位给默认倍数（1 = 同量纲，不需要换算）。*/
    public static double scaleFor(Proposal q) {
        if (q == null) return 1d;
        return unitScale(q.haUnit, q.miUnit);
    }

    /** 界面显示换算倍数用（1000 而不是 1000.0）。*/
    public static String scaleText(double d) {
        return trimNum(d);
    }

    /** 整机识别的合并结果：合并后的 JSON，加上保留了多少条旧的手工规则。*/
    public static final class MergeResult {
        public String json = "[]";
        public int kept;
        public int generated;
    }

    /**
     * 把整机自动识别的结果合并进已有 haMap（v510）。
     *
     * <p>以前「整机自动识别」直接 {@code setText(plan.json)}，把用户之前一条条手工调好的
     * 规则整段冲掉；重新识别一次就得全部重配。这里改成：生成的 prop 覆盖旧的同名条目，
     * 旧文本里其它 prop 原样保留，界面提示「保留原有 N 条」。
     *
     * <p>旧文本不是合法 JSON 数组时不强行抢救，直接以本次生成为准（调用方本来就要提示保存）。
     */
    public static MergeResult mergeJson(String existing, String generated) {
        MergeResult res = new MergeResult();
        JSONArray fresh;
        try {
            fresh = new JSONArray(generated == null || generated.trim().isEmpty() ? "[]" : generated);
        } catch (Exception bad) {
            fresh = new JSONArray();
        }
        Set<String> props = new HashSet<>();
        for (int i = 0; i < fresh.length(); i++) {
            JSONObject o = fresh.optJSONObject(i);
            if (o != null) props.add(o.optString("prop", ""));
        }
        JSONArray out = new JSONArray();
        String raw = existing == null ? "" : existing.trim();
        try {
            if (!raw.isEmpty()) {
                try {
                    JSONArray old = new JSONArray(raw);
                    for (int i = 0; i < old.length(); i++) {
                        JSONObject o = old.optJSONObject(i);
                        if (o == null) continue;
                        String prop = o.optString("prop", "");
                        if (!prop.isEmpty() && props.contains(prop)) continue;   // 本次生成的要覆盖旧规则
                        out.put(o);
                        res.kept++;
                    }
                } catch (Exception ignored) {
                    // 旧文本不是合法数组：以本次生成的结果为准（已保留的条数一并作废）
                    res.kept = 0;
                    out = new JSONArray();
                }
            }
            for (int i = 0; i < fresh.length(); i++) {
                JSONObject o = fresh.optJSONObject(i);
                if (o != null) out.put(o);
            }
            res.generated = fresh.length();
            res.json = out.toString(2);
        } catch (Exception bad) {
            // 拼装失败（org.json 在个别实现上 put 会抛）：退回只给本次生成的结果，
            // 也不假装合并成功——界面靠 kept=0 就能看出没保留旧规则。
            res.kept = 0;
            res.json = generated == null ? "[]" : generated;
        }
        return res;
    }
}

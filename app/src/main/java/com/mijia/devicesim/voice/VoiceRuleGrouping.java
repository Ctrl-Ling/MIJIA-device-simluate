/*
 * Author: WorkBuddy
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-11
 */
package com.mijia.devicesim.voice;

import com.mijia.devicesim.core.SimDevice;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * v542：口令总表的分组归类引擎，从 {@code ui/VoiceRulesPage} 搬出来。
 *
 * <p>原来这堆逻辑长在页面里（页面 2336 行），但它是纯计算：给它一批
 * {@link VoiceRuleStore.Rule} 和设备表，它回一批 {@link Group}，
 * 既不碰 View 也不读配置。搬出来以后能直接用 JVM 单测锁住行为，
 * 页面只剩「把 Group 画成卡片」。</p>
 *
 * <p>刻意不依赖 {@code android.text.TextUtils}：那是桩代码，本地单测里调用会
 * 抛 RuntimeException。这里用自带的 {@link #empty(String)}。</p>
 */
public final class VoiceRuleGrouping {

    /** 房间词：出现在口令开头时抽出来放到「房间：」行，主体归一为设备族。*/
    private static final String[] ROOM_WORDS = {
            "主卧", "次卧", "客厅", "书房", "厨房", "阳台", "卫生间",
            "儿童房", "卧室", "餐厅", "主卫", "次卫"
    };
    /** 扫地机/按钮类动作词，用于把动作口令拆成「设备 + 动作」。*/
    private static final String[] ACTION_WORDS = {
            "开始清扫", "停止清扫", "暂停清扫", "回充", "定位", "清扫", "暂停", "继续"
    };
    /** 常见「XX模式」用词，用于把模式口令拆成「设备 + 模式」。*/
    private static final String[] MODE_WORDS = {
            "智能", "睡眠", "母婴", "强力", "标准", "静音", "自动", "强效净化", "除甲醛", "净化"
    };
    /** 允许抽成卡标题后缀的共同词尾。*/
    private static final String[] ALLOWED_SUFFIX = {"模式", "档位", "档", "级"};

    private VoiceRuleGrouping() {
    }

    private static boolean empty(String s) {
        return s == null || s.isEmpty();
    }

    /**
     * 一条规则的归并结果。key 相同则合成一张卡。
     *
     * <p>字段开放给同包的页面读取（渲染用），别在别处写。</p>
     */
    public static final class Group {
        /** v428 之后只会是 "DEVICE"：按「家庭 + 房间 + 设备类型」聚合。*/
        public String kind;
        /** 归一后的设备族，如「空调」「油烟机」「扫地机」「除醛仪」。*/
        public String subject;
        /** 卡标题里 XX 后面的词尾：度 / 档 / 模式 / 空。*/
        public String suffix;
        public String samplePhrase;
        public VoiceRuleStore.Rule sample;
        public final LinkedHashSet<String> variants = new LinkedHashSet<>();
        public final LinkedHashSet<String> rooms = new LinkedHashSet<>();
        public final LinkedHashSet<String> entities = new LinkedHashSet<>();
        public final LinkedHashSet<String> temps = new LinkedHashSet<>();
        public final LinkedHashSet<String> climateModes = new LinkedHashSet<>();
        public final LinkedHashSet<String> fans = new LinkedHashSet<>();
        public final LinkedHashSet<String> gears = new LinkedHashSet<>();
        public final LinkedHashSet<String> switchModes = new LinkedHashSet<>();
        public final LinkedHashSet<String> actions = new LinkedHashSet<>();
        public final LinkedHashSet<String> prefixes = new LinkedHashSet<>();
        /** 组内全部口令原文，供搜索过滤用。*/
        public final List<String> phrases = new ArrayList<>();
        public boolean powerOn;
        public boolean powerOff;
        public String homeKey = "";
        /** 设备类型：空调 / 油烟机 / 空气净化器……同类型同房间才并成一张卡。*/
        public String family = "";
        /** gears 那一行的标签：档位 / 数值。*/
        public String gearLabel = "档位";
        public int ruleCount;

        public String key() {
            if ("DEVICE".equals(kind)) {
                String room = rooms.isEmpty() ? "" : rooms.iterator().next();
                return kind + "|" + homeKey + "|" + room + "|" + family;
            }
            return kind + "|" + subject;
        }

        /** 搜索用的可匹配文本：设备类型 + 设备名 + 房间 + 全部口令。*/
        public String searchText() {
            StringBuilder b = new StringBuilder();
            b.append(family).append(' ');
            for (String s : prefixes) b.append(s).append(' ');
            for (String s : rooms) b.append(s).append(' ');
            for (String s : phrases) b.append(s).append(' ');
            return b.toString();
        }

        public void add(VoiceRuleStore.Rule r, String variant) {
            if (r.phrase != null) phrases.add(r.phrase);
            if (sample == null) {
                sample = r;
                samplePhrase = r.phrase;
            }
            if (!empty(variant)) variants.add(variant);
            if (!empty(r.entityId)) entities.add(r.entityId);
            ruleCount++;
        }

        public void merge(Group other) {
            // v542：补齐口令原文。原来漏了这一行，合组后只有首条口令进搜索文本，
            // 同组其它说法搜不到，卡片却被算在「已显示」里。
            phrases.addAll(other.phrases);
            variants.addAll(other.variants);
            rooms.addAll(other.rooms);
            temps.addAll(other.temps);
            climateModes.addAll(other.climateModes);
            fans.addAll(other.fans);
            gears.addAll(other.gears);
            switchModes.addAll(other.switchModes);
            actions.addAll(other.actions);
            prefixes.addAll(other.prefixes);
            powerOn = powerOn || other.powerOn;
            powerOff = powerOff || other.powerOff;
            if (family.isEmpty()) family = other.family;
            entities.addAll(other.entities);
            if (suffix == null || suffix.isEmpty()) suffix = other.suffix;
            ruleCount += other.ruleCount;
        }
    }

    /**
     * 把一条规则归类到某个设备族 + 操作类型，并抽出可变部分（温度/档位/模式/房间）。
     * 识别不出来就返回 null，交给页面单条展示。
     */
    public static Group classify(VoiceRuleStore.Rule r, List<SimDevice> devices,
                                 Map<String, List<String>> aliases) {
        String svc = r.service == null ? "" : r.service.trim();
        String ph = r.phrase == null ? "" : r.phrase.trim();
        if (ph.isEmpty()) return null;
        SimDevice dev = deviceOf(ph, devices, aliases);
        String prefix;

        // 1) 温度
        if ("climate.set_temperature".equals(svc)) {
            Integer v = tempValue(r);
            prefix = ph.replaceAll("[0-9０-９]+\\s*度$", "").trim();
            Group g = deviceGroup(r, dev, prefix, "空调");
            g.suffix = "度";
            if (v != null) g.temps.add(String.valueOf(v));
            g.add(r, v == null ? null : String.valueOf(v));
            return g;
        }

        // 2) 空调模式
        if ("climate.set_hvac_mode".equals(svc)) {
            Object m = r.payload == null ? null : r.payload.opt("hvac_mode");
            if (m == null && r.payload != null) m = r.payload.opt("mode");
            String cn = modeCn(m == null ? "" : String.valueOf(m));
            prefix = stripWord(ph, cn);
            Group g = deviceGroup(r, dev, prefix, "空调");
            g.climateModes.add(cn);
            g.add(r, cn);
            return g;
        }

        // 3) 空调风速
        if ("climate.set_fan_mode".equals(svc)) {
            String v = gearVariant(r);
            if (!empty(v)) {
                prefix = stripWord(ph, v);
                if (prefix.endsWith("风速")) prefix = prefix.substring(0, prefix.length() - 2).trim();
                Group g = deviceGroup(r, dev, prefix, "空调");
                g.fans.add(v);
                g.add(r, v);
                return g;
            }
        }

        // 4) 档位 / 风速百分比 / 数值
        if ("select.select_option".equals(svc) || "vacuum.set_fan_speed".equals(svc)
                || "fan.set_speed".equals(svc) || "fan.set_percentage".equals(svc)
                || "number.set_value".equals(svc)) {
            String v = gearVariant(r);
            if (!empty(v)) {
                prefix = stripWord(ph, v);
                Group g = deviceGroup(r, dev, prefix, "");
                g.gears.add(v);
                g.gearLabel = "number.set_value".equals(svc) ? "数值" : "档位";
                g.suffix = commonSuffix(g.gears);
                g.add(r, v);
                return g;
            }
        }

        // 5) 模式开关（智能 / 睡眠 / 母婴…）
        if (ph.endsWith("模式") && (svc.endsWith(".turn_on") || svc.endsWith(".turn_off"))) {
            String mode = modeWordBefore("模式", ph);
            if (!empty(mode)) {
                prefix = stripWord(ph, mode + "模式");
                Group g = deviceGroup(r, dev, prefix, "");
                g.switchModes.add(mode);
                g.add(r, mode);
                return g;
            }
        }

        // 6) 电源开关
        String power = powerWord(ph);
        boolean on = svc.endsWith(".turn_on");
        boolean off = svc.endsWith(".turn_off");
        if ((on || off) && !empty(power)) {
            prefix = ph.substring(power.length()).trim();
            Group g = deviceGroup(r, dev, prefix, "");
            if (on) g.powerOn = true;
            if (off) g.powerOff = true;
            g.add(r, on ? "开" : "关");
            return g;
        }

        // 7) 动作类（扫地机 / 按钮）
        if (svc.startsWith("vacuum.") || "button.press".equals(svc)) {
            String act = actionWord(ph);
            if (!empty(act)) {
                prefix = stripWord(ph, act);
                Group g = deviceGroup(r, dev, prefix, "");
                g.actions.add(act);
                g.add(r, act);
                return g;
            }
        }

        return null; // 认不出来就单条展示，绝不硬凑
    }

    /** 这条口令属于哪台设备；认不出来返回 null。*/
    public static SimDevice deviceOf(String phrase, List<SimDevice> devices,
                                     Map<String, List<String>> aliases) {
        int i = DeviceOrder.indexOf(phrase, devices, aliases);
        return i >= 0 && devices != null && i < devices.size() ? devices.get(i) : null;
    }

    /**
     * 合并卡的最小单位是「家庭 + 房间 + 设备类型」。
     * 一个房间里同类型的几台设备（挂机 + 中央空调、两台除醛仪…）并成一张卡。
     */
    public static Group deviceGroup(VoiceRuleStore.Rule r, SimDevice dev, String prefix,
                                    String familyHint) {
        Group g = new Group();
        g.kind = "DEVICE";
        String room = dev == null || dev.roomName == null ? "" : dev.roomName.trim();
        if (room.isEmpty()) {
            String ph = r.phrase == null ? "" : r.phrase;
            for (String w : ROOM_WORDS) {
                if (ph.contains(w)) {
                    room = w;
                    break;
                }
            }
        }
        if (!room.isEmpty()) g.rooms.add(room);
        g.homeKey = dev == null || dev.homeId == null ? "" : dev.homeId;
        g.family = familyOf(dev, prefix, familyHint);
        g.subject = g.family;
        if (!empty(prefix)) g.prefixes.add(prefix);
        return g;
    }

    /** 设备类型：优先按型号判，型号认不出来再用名字里剩下的词。*/
    public static String familyOf(SimDevice dev, String prefix, String hint) {
        if (dev != null && dev.model != null) {
            String m = dev.model.toLowerCase(Locale.ROOT);
            if (m.contains("airc")) return "空调";
            if (m.contains("airp")) return "空气净化器";
            if (m.contains("hood")) return "油烟机";
            if (m.contains("airer")) return "晾衣架";
            if (m.contains("lock")) return "门锁";
            if (m.contains("speaker")) return "音箱";
            if (m.contains("car")) return "汽车";
            if (m.contains("vacuum") || m.contains("robot")) return "扫地机";
            if (m.contains("light")) return "灯";
            if (m.contains("switch") || m.contains("plug")) return "开关";
        }
        if (!empty(hint)) return hint;
        String t = prefix == null ? "" : prefix;
        for (String w : ROOM_WORDS) t = t.replace(w, "");
        return t.isEmpty() ? "其它" : t;
    }

    /**
     * 去掉房间前缀，把房间记到 rooms，主体归一为设备族。
     *
     * <p>v199 时代按房间建组的入口，v428 改成按设备聚合后已无人调用，
     * v542 保留为公开工具（行为已被单测覆盖），不再由页面调用。</p>
     */
    public static String normalizeRoom(String subject, Set<String> rooms) {
        String s = subject == null ? "" : subject.trim();
        for (String room : ROOM_WORDS) {
            if (s.startsWith(room) && s.length() > room.length()) {
                rooms.add(room);
                return s.substring(room.length()).trim();
            }
        }
        return s;
    }

    /** 把词从口令尾部剥掉，剩下设备名。剥不掉就原样返回。*/
    public static String stripWord(String phrase, String word) {
        if (empty(word)) return phrase;
        String p = phrase.trim();
        return p.endsWith(word) ? p.substring(0, p.length() - word.length()).trim() : p;
    }

    /** 从「除醛仪智能模式」里取「智能」：优先已知词表，兜底取「模式」前两字。*/
    public static String modeWordBefore(String suffix, String phrase) {
        String core = phrase.trim();
        if (core.endsWith(suffix)) {
            core = core.substring(0, core.length() - suffix.length()).trim();
        }
        for (int i = MODE_WORDS.length - 1; i >= 0; i--) {
            String w = MODE_WORDS[i];
            if (core.endsWith(w)) return w;
        }
        return core.length() >= 2 ? core.substring(core.length() - 2) : core;
    }

    /** 取口令开头的电源词（打开/关闭/开启/关掉）。*/
    public static String powerWord(String phrase) {
        String[] words = {"打开", "关闭", "开启", "关掉"};
        for (String w : words) if (phrase.startsWith(w)) return w;
        return "";
    }

    /** 取口令尾部的动作词。长词优先，避免「清扫」抢在「开始清扫」前。*/
    public static String actionWord(String phrase) {
        // ACTION_WORDS 已按长词在前排列
        for (String w : ACTION_WORDS) if (phrase.endsWith(w)) return w;
        return "";
    }

    /** 从 payload 里取档位值，英文风速翻成中文。*/
    public static String gearVariant(VoiceRuleStore.Rule r) {
        try {
            JSONObject p = r.payload;
            if (p == null) return "";
            Object o = null;
            String[] keys = {"option", "fan_mode", "fan_speed", "speed", "percentage", "value"};
            for (String k : keys) {
                if (p.has(k)) {
                    o = p.opt(k);
                    break;
                }
            }
            if (o == null) return "";
            String v = String.valueOf(o).trim();
            switch (v) {
                case "quiet": return "静音";
                case "normal": return "标准";
                case "max":
                case "max_plus": return "强力";
                case "low": return "低速";
                case "medium": return "中速";
                case "high": return "高速";
                case "auto": return "自动";
                default: return v;
            }
        } catch (Throwable ignored) {
            return "";
        }
    }

    /** 若所有取值共用同一个安全词尾，卡标题里只写一次 XX 词尾。*/
    public static String commonSuffix(Set<String> variants) {
        for (String cand : ALLOWED_SUFFIX) {
            boolean all = !variants.isEmpty();
            for (String v : variants) {
                if (v == null || !v.endsWith(cand)) {
                    all = false;
                    break;
                }
            }
            if (all) return cand;
        }
        return "";
    }

    public static List<String> stripSuffix(Set<String> variants, String suffix) {
        List<String> out = new ArrayList<>();
        for (String v : variants) {
            if (v == null) continue;
            if (!empty(suffix) && v.endsWith(suffix) && v.length() > suffix.length()) {
                out.add(v.substring(0, v.length() - suffix.length()));
            } else {
                out.add(v);
            }
        }
        Collections.sort(out);
        return out;
    }

    public static String join(Set<String> set, String sep) {
        StringBuilder sb = new StringBuilder();
        for (String s : set) {
            if (empty(s)) continue;
            if (sb.length() > 0) sb.append(sep);
            sb.append(s);
        }
        return sb.toString();
    }

    public static String join(List<String> list, String sep) {
        StringBuilder sb = new StringBuilder();
        for (String s : list) {
            if (empty(s)) continue;
            if (sb.length() > 0) sb.append(sep);
            sb.append(s);
        }
        return sb.toString();
    }

    /** 从规则 payload 取温度值。*/
    public static Integer tempValue(VoiceRuleStore.Rule r) {
        try {
            Object t = r.payload.opt("temperature");
            if (t == null) t = r.payload.opt("temp");
            if (t instanceof Number) return ((Number) t).intValue();
            if (t != null) return Integer.valueOf(String.valueOf(t));
        } catch (Throwable ignored) {
        }
        return null;
    }

    /** HA hvac_mode 英文值翻中文。*/
    public static String modeCn(String m) {
        if (m == null) return "?";
        switch (m) {
            case "cool": return "制冷";
            case "heat": return "制热";
            case "dry": return "除湿";
            case "fan_only": return "送风";
            case "auto": return "自动";
            case "off": return "关机";
            case "on": return "开机";
            default: return m;
        }
    }
}

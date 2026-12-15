/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-11 18:20:00 +08:00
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
 * 槽位填充：把 HA 实体上的枚举值 / 百分比 / 档位写进米家属性的 HaAutoMapper.Slot 表。
 *
 * <p>从 {@link HaAutoMapper} 拆出（v541）。这里只管「值怎么对到格子里」：
 * 枚举对表、档位内插、百分比折算与回填、缺失档补推断。识别能力、选哪个属性仍在 HaAutoMapper。
 *
 * <p>纯计算，不碰网络、不碰 Android。
 */
public final class HaSlotFill {

    private HaSlotFill() {
    }


    /**
     * 给枚举属性生成逐值对照表：每个米家 value-list 项一行，
     * 能按名称对上的直接选中；对不上的用推断值并标 inferred，等用户确认。
     */
    public static void fillSlots(HaAutoMapper.Proposal p, MiotSpec.Prop prop, JSONArray haValues, HaAutoMapper.Kind kind) {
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
        List<HaAutoMapper.Slot> missing = new ArrayList<HaAutoMapper.Slot>();
        Set<Integer> listed = new HashSet<Integer>();
        for (MiotSpec.ValueUnit v : prop.valueList) {
            int mi;
            try {
                mi = Integer.parseInt(String.valueOf(v.value).trim());
            } catch (Exception ex) {
                continue;
            }
            listed.add(mi);
            HaAutoMapper.Slot s = new HaAutoMapper.Slot(mi, HaText.labelOf(v));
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
        if (kind == HaAutoMapper.Kind.FAN) fillFanRangeSlots(p, prop, ha, listed, missing);

        boolean anyInferred = false;
        for (HaAutoMapper.Slot s : missing) {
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
        for (HaAutoMapper.Slot s : p.slots) {
            if (s.ha.isEmpty()) unfilled++;
            else if (s.inferred) inferred++;
        }
        if (unfilled > 0 || inferred > 0) p.status = HaAutoMapper.Status.NEEDS_CHOICE;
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
            w.append("HA 还多出 ").append(HaText.joinStrings(p.extraHa)).append("，米家没有对应值");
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
    static void spreadGearSlots(HaAutoMapper.Proposal p, List<String> ha) {
        int m = p.slots.size();
        int n = ha == null ? 0 : ha.size();
        if (m < 2 || n <= m) return;
        for (HaAutoMapper.Slot s : p.slots) if (!numericLabel(s.miLabel)) return;
        for (String hv : ha) if (!numericLabel(hv)) return;
        for (int i = 0; i < m; i++) {
            int idx = (int) Math.round((double) i * (n - 1) / (m - 1));
            if (idx < 0) idx = 0;
            if (idx >= n) idx = n - 1;
            HaAutoMapper.Slot s = p.slots.get(i);
            s.ha = ha.get(idx);
            s.inferred = true;
        }
        p.warning = "HA 有 " + n + " 档、米家 " + m + " 档，已按等距挑（" + HaText.joinStrings(ha) + "），"
                + "下面可以逐档改选";
    }

    /** 纯数字档标签（1档 / 2级 / 3 / 第4档），用来判断能否按序号等距挑。*/
    public static boolean numericLabel(String s) {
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
    public static List<HaAutoMapper.Slot> collectGears(MiotSpec.Prop prop, List<String> options) {
        List<HaAutoMapper.Slot> all = new ArrayList<HaAutoMapper.Slot>();
        Set<Integer> listed = new HashSet<Integer>();
        for (MiotSpec.ValueUnit v : prop.valueList) {
            int mi;
            try {
                mi = Integer.parseInt(String.valueOf(v.value).trim());
            } catch (Exception ex) {
                continue;
            }
            listed.add(mi);
            HaAutoMapper.Slot s = new HaAutoMapper.Slot(mi, HaText.labelOf(v));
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
                    HaAutoMapper.Slot s = new HaAutoMapper.Slot(mi, mi + "档");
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
    public static void fillLevelPercentSlots(HaAutoMapper.Proposal p, MiotSpec.Prop prop, String haAttr) {
        List<HaAutoMapper.Slot> gears = new ArrayList<HaAutoMapper.Slot>();
        for (HaAutoMapper.Slot s : collectGears(prop, new ArrayList<String>())) {
            String label = HaText.canonical(s.miLabel);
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
            p.status = HaAutoMapper.Status.UNSUPPORTED;
            p.warning = "米家属性没有可用的固定挡位";
            return;
        }
        List<String> options = new ArrayList<String>();
        for (int i = 0; i < n; i++) options.add(String.valueOf(GearMap.toPercent(i, n, true)));
        for (int i = 0; i < n; i++) {
            HaAutoMapper.Slot s = gears.get(i);
            s.options.addAll(options);
            s.ha = options.get(i);
            s.inferred = true;
        }
        p.attr = haAttr;
        p.round = true;
        p.status = HaAutoMapper.Status.NEEDS_CHOICE;
        p.detail = "HA→米家读 attributes." + haAttr + "；米家→HA 下发 "
                + p.numService + "(" + p.numAttr + ")，双向按最近挡位取整";
        p.warning = "HA 是无极调节（0-100），米家是 " + n + " 个固定挡位；推断为 "
                + HaText.joinStrings(options) + "%，勾选前请核对";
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
    public static int refitPercent(HaAutoMapper.Proposal p) {
        if (p == null || !p.round || p.percentCand.isEmpty()) return 0;
        List<HaAutoMapper.Slot> keep = new ArrayList<HaAutoMapper.Slot>();
        for (HaAutoMapper.Slot s : p.slots) {
            String lb = HaText.canonical(s.miLabel);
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
        for (HaAutoMapper.Slot s : keep) {
            if (!seenHa.add(s.ha.trim())) {
                dup = true;
                break;
            }
        }
        int total = 0;
        for (HaAutoMapper.Slot s : p.slots) {
            String lb = HaText.canonical(s.miLabel);
            if (lb.contains("自动") || lb.equals("auto") || lb.contains("关") || lb.equals("off")
                    || lb.contains("空") || lb.contains("停")) continue;
            total++;
        }
        if (!dup && keep.size() >= total) return 0;
        java.util.Collections.sort(keep, new java.util.Comparator<HaAutoMapper.Slot>() {
            @Override
            public int compare(HaAutoMapper.Slot a, HaAutoMapper.Slot b) {
                return a.mi < b.mi ? -1 : (a.mi > b.mi ? 1 : 0);
            }
        });
        // 已经被别的槽（自动/关）占住的百分比不能再分给档位
        java.util.Set<String> used = new java.util.HashSet<String>();
        for (HaAutoMapper.Slot s : p.slots) {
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
            HaAutoMapper.Slot s = keep.get(i);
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
            p.warning = "HA 侧只有 " + k + " 个百分比值（" + HaText.joinStrings(avail) + "%），"
                    + "米家 " + n + " 档放不下，已把 " + drop + " 并到相邻档；"
                    + "这几档在 HA 上分不出来，改它们时 HA 仍显示相邻档的百分比";
        }
        return merged;
    }

    /**
     * 米家连续数值 ↔ HA 固定枚举的反向折算：第 i 个 HA 值落在数值区间的 i/N 处，
     * 例如米家 0-100 分 3 挡 → 33:low / 66:medium / 100:high。
     */
    public static void fillRangeEnumSlots(HaAutoMapper.Proposal p, MiotSpec.Prop prop, JSONArray haValues, String haAttr) {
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
            p.status = HaAutoMapper.Status.UNSUPPORTED;
            p.warning = "HA 实体没有可用的枚举值";
            return;
        }
        double min = prop.range != null && prop.range.length > 0 ? prop.range[0] : 0d;
        double max = prop.range != null && prop.range.length > 1 ? prop.range[1] : 100d;
        if (max - min < n) {
            p.supported = false;
            p.status = HaAutoMapper.Status.UNSUPPORTED;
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
                HaAutoMapper.Slot z = new HaAutoMapper.Slot(0, "0（" + zeroHa + "）");
                z.options.addAll(ha);
                z.ha = zeroHa;
                z.tier = true;
                p.slots.add(z);
            }
        }
        for (int i = 0; i < n; i++) {
            HaAutoMapper.Slot s = new HaAutoMapper.Slot(Integer.parseInt(miVals.get(i)), miVals.get(i));
            s.options.addAll(ha);
            s.ha = ha.get(i);
            s.inferred = true;
            s.tier = true;
            p.slots.add(s);
        }
        p.attr = haAttr;
        p.round = true;
        p.status = HaAutoMapper.Status.NEEDS_CHOICE;
        p.detail = "HA→米家读 attributes." + haAttr + "；米家→HA 下发 "
                + p.numService + "(" + p.numAttr + ")，双向按最近值取整";
        p.warning = "米家是无极数值（" + trimNum(min) + "-" + trimNum(max) + "），HA 是 "
                + n + " 个固定挡位；按比例推断为 " + joinPairs(miVals, ha)
                + (zeroHa != null ? "，0 档记为 " + zeroHa : "")
                + "，勾选前请核对";
    }

    /** HA 的 fan_modes 里是不是一串纯数字（"0".."100" 这种百分比档，而不是 low/medium/high）。*/
    public static boolean isNumericModes(JSONArray modes) {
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
    public static boolean hasPercentFan(JSONObject a) {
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
    static void fillGearPercentSlots(HaAutoMapper.Proposal p, MiotSpec.Prop prop, JSONArray haValues) {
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
        List<HaAutoMapper.Slot> gears = new ArrayList<HaAutoMapper.Slot>();
        for (HaAutoMapper.Slot s : collectGears(prop, candRaw)) {
            String label = HaText.canonical(s.miLabel);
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
        HaAutoMapper.Slot maxSlot = null;
        if (gears.size() > 1) {
            HaAutoMapper.Slot top = gears.get(gears.size() - 1);
            String tl = HaText.canonical(top.miLabel);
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
            p.status = HaAutoMapper.Status.UNSUPPORTED;
            p.warning = "米家风速属性没有可用的固定挡位";
            return;
        }
        StringBuilder pairs = new StringBuilder();
        for (int i = 1; i <= n; i++) {
            double ideal = GearMap.toPercent(i - 1, n, true);
            HaAutoMapper.Slot s = gears.get(i - 1);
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
        p.status = HaAutoMapper.Status.NEEDS_CHOICE;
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
                for (HaAutoMapper.Slot s : p.slots) {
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
    public static boolean isWideRange(MiotSpec.Prop p) {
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
    public static void fillFanRangeSlots(HaAutoMapper.Proposal p, MiotSpec.Prop prop, List<String> ha,
                                          Set<Integer> listed, List<HaAutoMapper.Slot> missing) {
        if (prop.range == null || prop.range.length < 2) return;
        double min = prop.range[0];
        double max = prop.range[1];
        double step = prop.range.length > 2 && prop.range[2] > 0 ? prop.range[2] : 1d;
        if (max <= min || max - min > 10) return;   // 超过 10 档的交给区间折算
        int guard = 0;
        for (double v = min; v <= max + 1e-6 && guard < 16; v += step, guard++) {
            int mi = (int) Math.round(v);
            if (listed.contains(mi)) continue;
            HaAutoMapper.Slot s = new HaAutoMapper.Slot(mi, mi + "档");
            s.options.addAll(ha);
            p.slots.add(s);
            missing.add(s);
        }
    }

    public static String trimNum(double d) {
        return d == Math.rint(d) ? String.valueOf((long) d) : String.valueOf(d);
    }

    public static String joinPairs(List<String> miVals, List<String> ha) {
        StringBuilder sb = new StringBuilder();
        int n = Math.min(miVals.size(), ha.size());
        for (int i = 0; i < n; i++) {
            if (sb.length() > 0) sb.append('/');
            sb.append(miVals.get(i)).append(':').append(ha.get(i));
        }
        return sb.toString();
    }

    public static void addToken(List<String> tokens, String s) {
        if (s == null) return;
        String t = s.trim();
        if (!t.isEmpty() && !tokens.contains(t)) tokens.add(t);
    }

    /** 一个米家值可能同时有 comment / description / 数字值，三者都拿来跟 HA 值对。*/
    public static String matchHa(HaAutoMapper.Slot s, MiotSpec.ValueUnit v, List<String> ha) {
        List<String> tokens = new ArrayList<String>();
        addToken(tokens, v.comment);
        addToken(tokens, v.description);
        addToken(tokens, String.valueOf(v.value));
        for (String hv : ha) {
            String hc = HaText.canonical(hv);
            if (hc.isEmpty()) continue;
            for (String token : tokens) {
                String tf = HaText.canonical(token);
                if (tf.isEmpty()) continue;
                if (tf.equals(hc) || tf.contains(hc) || hc.contains(tf)
                        || HaAutoMapper.sameFamily(token, hv)) return hv;
            }
        }
        return null;
    }

    /**
     * 对不上时的推断：
     * <ul>
     *   <li>风机档位按名次三等分到 low / medium / high；</li>
     *   <li>“空模式/关”推断成 off，“自动”推断成 auto。</li>
     * </ul>
     * 推断值一律标 inferred，界面默认不勾选整条规则。
     */
    public static String guessHa(HaAutoMapper.Proposal p, HaAutoMapper.Slot s, HaAutoMapper.Kind kind, List<String> ha) {
        if (kind == HaAutoMapper.Kind.FAN) {
            String g = guessFanLevel(p, s, ha);
            if (g != null) return g;
        }
        String label = HaText.canonical(s.miLabel);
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
    public static String guessFanLevel(HaAutoMapper.Proposal p, HaAutoMapper.Slot s, List<String> ha) {
        // 分桶规则抽到 logic.FanLevelPlan（纯函数、CI 有单测）：
        // 8 挡 + low/medium/high → 1-2 low、3-5 medium、6-8 high
        String[] levels = FanLevelPlan.levels(ha.toArray(new String[0]));
        if (levels.length == 0) return null;
        int index = -1;
        int count = 0;
        for (HaAutoMapper.Slot each : p.slots) {
            if (isAutoSlot(each)) continue;
            if (each == s) index = count;
            count++;
        }
        if (index < 0 || count == 0) return null;
        int bucket = FanLevelPlan.bucket(index, count, levels.length);
        return bucket < 0 ? null : levels[bucket];
    }

    public static boolean isAutoSlot(HaAutoMapper.Slot s) {
        return FanLevelPlan.isAutoSlot(s.mi, s.miLabel);
    }

    public static String findOption(List<String> ha, String token) {
        for (String hv : ha) if (token.equals(HaText.canonical(hv))) return hv;
        // medium / mid 都认
        if ("medium".equals(token)) {
            for (String hv : ha) if ("mid".equals(HaText.canonical(hv))) return hv;
        }
        return null;
    }

    /**
     * 档位顺序纠偏（v513）。
     *
     * <p>米家 0/1/2 标成「1档/2档/3档」、HA 暴露「1档/2档/3档/4档」时，
     * 以前靠名字近似匹配会出现 0→2档、1→1档、2→2档 这种错位和重复。
     * 只要两侧都是数字档，就按数字升序对位重排；已经正确的不动。
     */
    static void normalizeGearSlots(HaAutoMapper.Proposal p) {
        if (p == null || p.slots.size() < 2) return;
        List<String> ha = p.slots.get(0).options;
        if (ha == null || ha.size() < 2) return;
        for (HaAutoMapper.Slot s : p.slots) if (gearNum(s.miLabel) <= 0) return;
        List<String> sortedHa = new ArrayList<String>();
        for (String hv : ha) {
            if (gearNum(hv) <= 0) return;
            sortedHa.add(hv);
        }
        boolean broken = false;
        int prev = -1;
        for (HaAutoMapper.Slot s : p.slots) {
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
        List<HaAutoMapper.Slot> ordered = new ArrayList<HaAutoMapper.Slot>(p.slots);
        java.util.Collections.sort(ordered, (a, b) -> gearNum(a.miLabel) - gearNum(b.miLabel));
        for (int i = 0; i < ordered.size(); i++) {
            HaAutoMapper.Slot s = ordered.get(i);
            s.ha = i < sortedHa.size() ? sortedHa.get(i) : "";
            s.inferred = false;
        }
    }

    /** 名字里的档位数字：「1档」→1、「档3」→3、「2」→2；不是数字档返回 0。*/
    public static int gearNum(String s) {
        if (s == null) return 0;
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("(\\d+)").matcher(s.trim());
        if (!m.find()) return 0;
        try {
            return Integer.parseInt(m.group(1));
        } catch (Exception ex) {
            return 0;
        }
    }
}

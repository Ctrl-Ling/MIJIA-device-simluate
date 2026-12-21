package com.mijia.devicesim.bridge;

import com.mijia.devicesim.core.HaMapRefs;
import com.mijia.devicesim.core.MiotSpec;
import com.mijia.devicesim.core.SimConfig;
import com.mijia.devicesim.core.SimDevice;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * v683：同型号多台设备「各配各的」。
 *
 * <p>v534 的「复制 HA 映射到同型号」是把一台设备的整份 haMap 原样抄过去：客厅、主卧、
 * 次卧、书房四台中央空调最后全指向同一个 {@code climate.xxx}，谁动一下全体跟着动 ——
 * 用户实测的结论是「这个功能并不生效，还是得逐台进详情页改实体」。</p>
 *
 * <p>这里改成：型号相同 → spec 相同 → 属性结构相同，于是每台设备<b>各自</b>跑一遍
 * {@link HaAutoMapper#proposeDevice}，但先把「已经被别的设备占着的实体」从候选里摘掉，
 * 再把名字跟这台设备对得上的实体排前面。这样每台拿到的是自己那一路实体，
 * 而不是同一路实体的四份拷贝。</p>
 *
 * <p>纯逻辑，不碰网络与 Android，可用 JVM 单测覆盖（见 {@code SameModelRemapTest}）。</p>
 */
public final class SameModelRemap {

    private SameModelRemap() {
    }

    /** 一台设备算出来的结果。*/
    public static final class Plan {
        public final String did;
        public final String json;
        public final int count;

        Plan(String did, String json, int count) {
            this.did = did;
            this.json = json;
            this.count = count;
        }
    }

    /**
     * 夜间自查第 36 轮：这一轮<b>不许被抢</b>的实体集合 —— 除目标之外的所有设备已经占着的那批。
     *
     * <p>{@code taken} 的语义一直是「已被<b>目标之外</b>的设备映射的实体」，可界面那边
     * （{@code HaCopySection.beginMatch}）算这个集合时把<b>源设备</b>也跳过了 —— 而源设备
     * 正是「复制到同型号」这个入口的中心，它自己的 {@code climate.zhu_wo} 于是留在候选池里。
     * 目标设备在 HA 里没有自己那路实体时（名字对不上、只有一路空调），
     * {@link #planAll} 就会把源设备那一路分给它：写入成功、回执说「已按各自实体匹配 8 台」，
     * 而实际上两台的属性接到了同一个实体的神经上 —— 正是用户 v683 说的「动一台全体跟着动」。
     * 两个阶段都排除 {@code occupied} 与 {@code assigned}，所以「源设备」是仅剩的那条缝。</p>
     *
     * @param cfg      当前配置
     * @param skipDids 本轮要重配的目标 did（它们自己的实体要重算，不算被占用）
     */
    public static Set<String> occupied(SimConfig cfg, java.util.Collection<String> skipDids) {
        Set<String> out = new LinkedHashSet<String>();
        if (cfg == null || cfg.devices == null) return out;
        Set<String> skip = new LinkedHashSet<String>();
        if (skipDids != null) {
            for (String d : skipDids) {
                if (d == null) continue;
                String t = d.trim();
                if (!t.isEmpty()) skip.add(t);
            }
        }
        for (SimDevice d : cfg.devices) {
            if (d == null || d.did == null) continue;
            if (skip.contains(d.did.trim())) continue;
            out.addAll(HaMapRefs.ofDevice(d));
        }
        return out;
    }

    /**
     * 逐台生成映射。
     *
     * @param spec    这些设备共用的 spec（同型号）
     * @param all     HA 实体全集
     * @param targets 要重配的同型号设备
     * @param taken   已被<b>目标之外</b>的设备映射的实体 id；这些优先不用
     * @return 只包含「确实匹配到规则」的设备；没匹配到的不出现在结果里，交给调用方保留原配置
     */
    public static List<Plan> planAll(MiotSpec spec, List<HaEntity> all,
                                     List<SimDevice> targets, Set<String> taken) {
        List<Plan> out = new ArrayList<Plan>();
        if (spec == null || all == null || targets == null || targets.isEmpty()) return out;
        Set<String> assigned = new LinkedHashSet<String>();
        Set<String> occupied = taken == null ? new LinkedHashSet<String>() : taken;

        for (SimDevice d : targets) {
            if (d == null || d.did == null) continue;
            String hint = label(d);

            // 第一轮：只在自己名下（未被别人占用、也没被本轮前面几台用掉）的实体里挑
            List<HaEntity> pool = filter(all, occupied, assigned, hint, true);
            HaAutoMapper.DevicePlan plan = HaAutoMapper.proposeDevice(spec, pool);

            // 第二轮：留下的实体不够撑起这台（比如客厅那台已经把 climate 拿走），
            //         放宽到「本轮还没被用掉的全体」，让同一实体可被多台共享成最后手段
            if (plan.count < 2) {
                List<HaEntity> loose = filter(all, occupied, assigned, hint, false);
                HaAutoMapper.DevicePlan again = HaAutoMapper.proposeDevice(spec, loose);
                if (again.count > plan.count) plan = again;
            }
            if (plan.count <= 0 || plan.json == null) continue;

            assigned.addAll(entitiesOf(plan.json));
            out.add(new Plan(d.did, plan.json, plan.count));
        }
        return out;
    }

    /**
     * 候选池：剔除被占用的、本轮已分配的；{@code preferName} 为真时只留「跟这台设备名字最像」的那批。
     */
    static List<HaEntity> filter(List<HaEntity> all, Set<String> occupied, Set<String> assigned,
                                 String hint, boolean preferName) {
        List<HaEntity> free = new ArrayList<HaEntity>();
        int best = 0;
        List<Integer> scores = new ArrayList<Integer>();
        for (HaEntity e : all) {
            if (e == null || e.id == null) continue;
            if (occupied.contains(e.id) || assigned.contains(e.id)) continue;
            int sc = preferName ? nameScore(hint, e) : 0;
            free.add(e);
            scores.add(Integer.valueOf(sc));
            if (sc > best) best = sc;
        }
        if (!preferName || best <= 0) return free;
        List<HaEntity> want = new ArrayList<HaEntity>();
        for (int i = 0; i < free.size(); i++) {
            if (scores.get(i).intValue() == best) want.add(free.get(i));
        }
        return want;
    }

    /** 设备名（含房间）与实体显示名共有的 2 字块个数；英文按下划线段再比一次。*/
    static int nameScore(String hint, HaEntity e) {
        String h = norm(hint);
        if (h.isEmpty()) return 0;
        String n = norm(e.name == null || e.name.isEmpty() ? e.id : e.name);
        if (n.isEmpty()) return 0;
        int hit = 0;
        for (int i = 0; i + 2 <= h.length(); i++) {
            if (n.contains(h.substring(i, i + 2))) hit++;
        }
        for (String tok : h.split(" ")) {
            if (tok.length() >= 2 && n.contains(tok)) hit += 2;
        }
        return hit;
    }

    private static String norm(String s) {
        if (s == null) return "";
        return s.toLowerCase(java.util.Locale.ROOT).replace('_', ' ').replace('-', ' ').trim();
    }

    private static String label(SimDevice d) {
        String n = d.name == null ? "" : d.name.trim();
        String r = d.roomName == null ? "" : d.roomName.trim();
        return r.isEmpty() || n.contains(r) ? n : r + n;
    }

    /**
     * 一份 haMap 里用到的全部实体（含 caseMap 里承接的互斥实体）。
     *
     * <p>夜间自查第 3 轮：这里原先按 {@code o.optJSONArray("caseMap")} 取，而 caseMap 在配置里
     * 一直是<b>字符串</b>（{@code "0=select.模式|select.select_option||option=智能,3=switch.睡眠|..."}，
     * 见 {@code HaBridge.casesOf}）。于是这一路永远取不到 caseMap 里的实体，
     * {@code planAll} 的 {@code assigned} 漏记它们，后一台设备可以把前一台的模式互斥开关
     * 当成自己的，用户那句「动一台全体跟着动」就会从这条缝里复活。</p>
     *
     * <p>解析统一交给 {@link HaMapRefs#of(String)}（体检、归属统计用的是同一份解析），
     * 不再这里另写一套。</p>
     */
    public static Set<String> entitiesOf(String json) {
        return new LinkedHashSet<String>(HaMapRefs.of(json));
    }

    /** 摘要：给 Toast / 说明用。*/
    public static String summary(Map<String, String> written, int skipped) {
        int n = written == null ? 0 : written.size();
        if (n == 0) return "没有一台匹配到实体（可能 HA 里没有这些能力的实体）";
        return "已按各自实体匹配 " + n + " 台" + (skipped > 0 ? "，" + skipped + " 台没匹配到、保持原配置" : "");
    }
}

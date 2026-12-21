package com.mijia.devicesim.core;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 夜间自查第 2 轮：haMap **写入闸门**。
 *
 * <p>v683 的「各配各的」最后一步是 {@code HaMapBulk.applyManyAsync}：把一批
 * {@code did → haMap 原文} 写进内存再落盘。它原先只挡了「一条都没命中设备」（{@code hit == 0}），
 * 没挡「某台的值是空串」。haMap 是<b>整份替换</b>语义，一条空串写下去等于把这台设备已有的
 * 映射清空 —— 这正是回溯红线里的「用户设置被覆盖」，而且清空不会报错，界面还会显示写成功。</p>
 *
 * <p>所以写入前统一过一道闸：did 为空、值只有空白、同一 did 重复出现，都在这里处理掉；
 * 一条都不剩时调用方按「没写」处理，不能当成功。</p>
 *
 * <p>纯逻辑，不碰 Android，见 {@code HaMapWritesTest}。</p>
 */
public final class HaMapWrites {

    private HaMapWrites() {
    }

    /**
     * 单份值是否值得写：null / 空串 / 全空白 / <b>空数组或空对象</b>都不算。
     *
     * <p>夜间自查第 15 轮：以前只挡空白串，{@code "[]"} 是能过去的 —— 可它在全仓的口径里
     * 就是「一条映射都没有」（{@code ConfigBundle.hasContent}、编辑页「编辑当前配置」、
     * 总览页 {@code showBulkCopy} 都按 0 条处理）。haMap 是整份替换，把 {@code "[]"} 写下去
     * 等于把这台设备的映射清空，而且读回来「{@code []} 等于 {@code []}」还会确认成功 ——
     * 正是回溯红线里的「用户设置被覆盖」，界面却报「已复制到 N 台」。
     * 所以这里跟 {@code ConfigBundle} 用同一份空值口径（忽略其中的空白字符再比）。
     *
     * <p>夜间自查第 45 轮：上一轮口径只认「整份是 {@code []} / {@code {}}」，<b>空壳规则</b>
     * 照样能过 —— {@code [{}]}、{@code [{ }]}、{@code [null]}、{@code [""]}、
     * {@code [{"prop":"","entity":"   "}]}。这些数组里没有一条能被 Hook 用上，语义与
     * {@code []} 完全一样，而 haMap 是整份替换：写下去这台设备原有的好映射被顶掉，
     * 读回核对还会因为 {@code [{}]} 等于 {@code [{}]} 报「已确认」—— 通则 6 的「0 条被当成功」。
     * 这里按「数组里有没有一条带内容的规则」判：一条都没有就同 {@code []} 处理。
     * 只有 {@code prop} 没有 {@code entity} 的历史写法照旧放行（那是真规则，不能误伤）；
     * 解析不出来的原文也照旧放行（本轮不扩大到非 JSON 输入）。</p>
     */
    public static boolean usable(String json) {
        if (json == null) return false;
        String t = json.trim();
        if (t.isEmpty()) return false;
        StringBuilder sb = new StringBuilder(t.length());
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            if (!Character.isWhitespace(c)) sb.append(c);
        }
        String dense = sb.toString();
        if ("[]".equals(dense) || "{}".equals(dense)) return false;
        // 夜间自查第 45 轮：`[]` 挡住了，但「空壳规则」没挡 —— `[{}]`、`[{ }]`、`[null]`、
        // `[""]`、`[{"prop":""}]` 全都是「一条能用的规则都没有」，haMap 又是整份替换，
        // 写下去的后果跟 `[]` 一模一样：这台设备原有映射被一份没人看得懂的数组顶掉，
        // 而 `HaMapCompare.same("[{}]","[{}]")` 还会确认成功 —— 通则 6 说的「0 条被当成功」。
        if (emptyRules(dense)) return false;
        return true;
    }

    /** 数组里一条「带内容」的规则都没有 —— 与 {@code []} 同义；解析不了就按原文非空处理（不改旧口径）。*/
    private static boolean emptyRules(String dense) {
        if (dense.length() < 2 || dense.charAt(0) != '[') return false;
        JSONArray arr;
        try {
            arr = new JSONArray(dense);
        } catch (Throwable t) {
            return false;
        }
        for (int i = 0; i < arr.length(); i++) {
            if (hasContent(arr.opt(i))) return false;
        }
        return true;
    }

    /** 一个 JSON 值算不算「有内容」：空对象 / 空数组 / null / 全空白串 / null 字面量都不算。*/
    private static boolean hasContent(Object v) {
        if (v == null || v == JSONObject.NULL) return false;
        if (v instanceof JSONObject) {
            JSONObject o = (JSONObject) v;
            java.util.Iterator<String> it = o.keys();
            while (it.hasNext()) {
                if (hasContent(o.opt(it.next()))) return true;
            }
            return false;
        }
        if (v instanceof JSONArray) {
            JSONArray a = (JSONArray) v;
            for (int i = 0; i < a.length(); i++) {
                if (hasContent(a.opt(i))) return true;
            }
            return false;
        }
        if (v instanceof Number || v instanceof Boolean) return true;
        return v.toString().trim().length() > 0;
    }

    /**
     * 夜间自查第 16 轮：从「这一轮请求写的那批 {@code did → 值}」里挑出「真写进去的那批」。
     *
     * <p>{@code HaCopySection.applyPlans} 核对落地台数时，一边拿 {@code receipt.count}（真写进去的）
     * 当分母，一边仍按请求的整批 {@code byDid} 当分子。第 15 轮起 {@code "[]"} 进不了写入，
     * 可那份计划还留在 {@code byDid} 里；如果这台设备当前的映射恰好也是 {@code "[]"}，
     * 语义比较会判它「已确认」，分子反而超过分母，界面报出「只写入 3/2 台」——
     * 用户只会以为写盘坏了一半。分母对了、分子也得对：只数真写进去的那批（教训 1、6）。</p>
     *
     * @param byDid       这一轮请求的内容：did → haMap 原文（可能含被闸门挡下的值）
     * @param writtenDids 真正写进内存并落盘的那批 did（即 {@code receipt.before} 的键）
     * @return 只含真写进去的 did → 原文；请求里没有的 did 不凭空造，重复只留第一条
     */
    public static Map<String, String> written(Map<String, String> byDid,
                                              java.util.Collection<String> writtenDids) {
        Map<String, String> out = new LinkedHashMap<String, String>();
        if (byDid == null || byDid.isEmpty() || writtenDids == null) return out;
        Map<String, String> index = new LinkedHashMap<String, String>();
        for (Map.Entry<String, String> e : byDid.entrySet()) {
            if (e.getKey() == null) continue;
            String k = e.getKey().trim();
            if (k.isEmpty() || index.containsKey(k)) continue;
            index.put(k, e.getValue());
        }
        for (String raw : writtenDids) {
            String did = raw == null ? "" : raw.trim();
            if (did.isEmpty() || out.containsKey(did)) continue;
            if (!index.containsKey(did)) continue;
            out.put(did, index.get(did));
        }
        return out;
    }

    /**
     * 夜间自查第 19 轮：勾选列表里的 did 去空白、丢空、去重（保留顺序）。
     *
     * <p>{@code HaMapBulk.applyAsync} 以前直接拿 {@code targets.size()} 当「勾选了几台」：
     * 同一个 did 出现两次、或某台 did 为空时，分母会虚高，而 {@link #live} 内部是去重的 ——
     * 两头口径不一致，回执就会报「另 1 台」这种根本不存在的差额。</p>
     */
    public static List<String> uniqueDids(Iterable<String> dids) {
        List<String> out = new ArrayList<String>();
        if (dids == null) return out;
        Set<String> seen = new LinkedHashSet<String>();
        for (String raw : dids) {
            String did = raw == null ? "" : raw.trim();
            if (did.isEmpty() || !seen.add(did)) continue;
            out.add(did);
        }
        return out;
    }

    /**
     * 夜间自查第 19 轮：勾选的这批里，有几台已经不在当前清单里。
     *
     * <p>{@code HaMapBulk.applyAsync}（编辑页原样复制、总览页批量复制）以前只报「已复制到 N 台」：
     * 勾了 8 台、中间删掉一台就只说 7 台，一个字不提少的那台 —— 用户只能自己猜是写盘没落地
     * 还是设备被删。{@code applyManyAsync} 第 11 轮已经按原因分开报，这里把同一条口径
     * 补到另一条入口（数与 {@link #live} 同源，不会再出现重复 did 凭空多算一台）。</p>
     */
    public static int missedCount(SimConfig cfg, Iterable<String> dids) {
        List<String> asked = uniqueDids(dids);
        return asked.size() - live(cfg, asked).size();
    }

    /** 成功回执里那半句「另 k 台已经不在当前清单里，没写」；没有差额时返回空串。*/
    public static String skippedNote(int missing) {
        if (missing <= 0) return "";
        return "（另 " + missing + " 台已经不在当前清单里了，这次没写）";
    }

    /** 值不可写时给用户看的原因原文（空值分不清是哪一种时给这一句，不用「操作失败」盖住）。*/
    public static String emptyValueNote(int asked) {
        return "要写的 HA 映射是空的（0 条规则），整份替换会清空原有映射 —— 这次没有写入"
                + (asked > 0 ? "（勾选 " + asked + " 台）" : "");
    }

    /**
     * 过滤出真正要写的 {@code did → json}。
     *
     * <p>保留传入顺序；同一 did 出现多次只留第一条（后写会覆盖前者，静默丢数据比重复更难查）。</p>
     */
    public static Map<String, String> sanitize(Map<String, String> byDid) {
        Map<String, String> out = new LinkedHashMap<String, String>();
        if (byDid == null || byDid.isEmpty()) return out;
        for (Map.Entry<String, String> e : byDid.entrySet()) {
            String did = e.getKey() == null ? "" : e.getKey().trim();
            if (did.isEmpty()) continue;
            if (!usable(e.getValue())) continue;
            if (out.containsKey(did)) continue;
            out.put(did, e.getValue().trim());
        }
        return out;
    }

    /**
     * 按 did 在当前配置里找回<b>活实例</b>。
     *
     * <p>夜间自查第 6 轮：{@code HaMapBulk.applyAsync} 原先直接往调用方递进来的
     * {@code targets} 上写 haMap。这些对象是勾选弹窗打开时从列表里攥着的引用，
     * 中间只要发生过一次 {@code ConfigRepository.reload()}（重载后 sConfig 是全新解析出来的
     * 对象），写进去的就是重载前的孤儿实例：内存没变 → {@code save} 把原样写回 → 返回 ok →
     * 读回核对 0/N。v678 在 {@code DeviceActions.deleteMany} 修过同一类问题（{@code indexOf}
     * 找不到旧实例），批量写映射这条支路当时漏了。</p>
     *
     * <p>这里只认当前配置里的对象：did 已不在清单里的直接丢弃，重复 did 只留一台。</p>
     */
    public static List<SimDevice> live(SimConfig cfg, Iterable<String> dids) {
        List<SimDevice> out = new ArrayList<SimDevice>();
        if (cfg == null || cfg.devices == null || dids == null) return out;
        Set<String> seen = new LinkedHashSet<String>();
        for (String raw : dids) {
            String did = raw == null ? "" : raw.trim();
            if (did.isEmpty() || !seen.add(did)) continue;
            SimDevice d = cfg.findByDid(did);
            if (d != null) out.add(d);
        }
        return out;
    }

    /**
     * 夜间自查第 11 轮：写入计划 —— 分开「真能写的」与「勾选了但当前清单里已经没有了」。
     *
     * <p>这里差的是<b>归因</b>，不是台数。{@code HaMapBulk.applyManyAsync} 原先只把
     * 「一台都没命中」当失败，其余差额一律当作写盘没落地：用户删过一台再来套用，界面说
     * 「只写入 7/8 台，剩下的写盘没生效」—— 那 1 台其实是被删了，用户会去怀疑通道和磁盘，
     * 重试多少次都不会变（教训 6：差额要按原因分开报，不能一句话盖住）。</p>
     */
    public static final class Plan {
        /** 真能写的：did → 要写的 haMap 原文，顺序同输入。*/
        public final Map<String, String> byDid;
        /** 勾选了、但当前清单里已经没有的 did（按输入顺序）。*/
        public final List<String> missing;
        /** 当前配置里一共几台（只用于报原因，不改写入范围）。*/
        public final int total;

        Plan(Map<String, String> byDid, List<String> missing, int total) {
            this.byDid = byDid;
            this.missing = missing;
            this.total = total;
        }

        public int size() {
            return byDid.size();
        }

        public boolean empty() {
            return byDid.isEmpty();
        }

        public int missingCount() {
            return missing.size();
        }

        /** 这次一共要求写几台（能写的 + 已不在清单的）。*/
        public int asked() {
            return byDid.size() + missing.size();
        }
    }

    /** 按当前配置把输入拆成「能写的」与「已不在清单的」；空输入两边都是空。*/
    public static Plan plan(SimConfig cfg, Map<String, String> byDid) {
        Map<String, String> clean = sanitize(byDid);
        Map<String, String> out = new LinkedHashMap<String, String>();
        List<String> missing = new ArrayList<String>();
        int total = cfg == null || cfg.devices == null ? 0 : cfg.devices.size();
        for (Map.Entry<String, String> e : clean.entrySet()) {
            SimDevice d = cfg == null ? null : cfg.findByDid(e.getKey());
            if (d == null) {
                missing.add(e.getKey());
                continue;
            }
            if (out.containsKey(d.did)) continue;
            out.put(d.did, e.getValue());
        }
        return new Plan(out, missing, total);
    }

    /**
     * 「勾选的这几台已经不在当前清单里」的原因原文（带数字）。
     *
     * <p>空输入返回空串 —— 一条都没要求写时不该报「0 台都不在清单里」。</p>
     */
    public static String allMissingNote(Plan plan) {
        if (plan == null || plan.missingCount() == 0) return "";
        return allMissingNote(plan.asked(), plan.total);
    }

    /**
     * 夜间自查第 18 轮：一台都没命中时的原因原文 —— 先分「配置本身是 0 台」还是「这几台被删了」。
     *
     * <p>{@code ConfigRepository.current()} 不会返回 null（读不到就补读两趟，最后按
     * {@code SimConfig.parse(null)} 给出 0 台的空配置），所以「配置通道坏了、这次什么都没读到」
     * 落在调用方眼里就是<b>0 台</b>，而不是 null。以前两条入口都把「一台都没命中」写成
     * 「列表数据过期，退回重进这一页再复制 / 下拉刷新后再删」：真相是通道坏了却说成设备被删，
     * 而且给的是「重进这一页」这种掩盖式兜底（教训 3、9），用户照做多少次都不会变。</p>
     *
     * @param asked 这次要求写几台
     * @param total 当前配置里一共几台（0 表示这一趟没读到配置）
     */
    public static String allMissingNote(int asked, int total) {
        if (asked <= 0) return "";
        if (total <= 0) {
            return "这次读到 0 台配置（要写的 " + asked + " 台一台都没核对上），所以没有写入 —— "
                    + "去「配置自检与修复」看哪条通道坏了";
        }
        return "勾选的 " + asked + " 台已经都不在当前清单里了（现在共 " + total
                + " 台，列表数据过期），这次没有写入";
    }
}

package com.mijia.devicesim.core;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/**
 * 夜间自查第 28 轮：官方库（miot-spec.org）全量清单的「按型号检索」—— 纯文本，不碰网络、不碰 Android。
 *
 * <p>在线取 spec 的两道判断题以前都按<b>逐字</b>比型号：</p>
 * <ol>
 *   <li>{@code scanInstances} 在 7MB 清单里搜 {@code "model":"<型号>"}（{@code indexOf}，区分大小写）；</li>
 *   <li>{@code store} 用 urn 里的「品牌-产品」标记复核，{@code tokenOf(model).equals(tokenOf(want))} 也是逐字。</li>
 * </ol>
 *
 * <p>可这条链上其它每一处都认「忽略大小写」是同一个型号：{@code loadJson} 的兜底、删除的
 * {@code SpecMirror.victims}、清单的 {@code byModel}、读侧的 {@code candidates}、缓存键
 * {@code SpecRepository.key}（第 12 / 23 / 25 / 26 / 27 轮逐个对齐过来的）。于是设备型号写成
 * {@code XIAOMI.AIRP.UA3}（手输、从别处粘、或旧配置里存的就是大写）而官方记录是小写时：
 * 清单检索先搜不到，界面回「官方库里没有这个型号」——其实有；即便搜到了，第二道闸还会以
 * 「返回的 spec 型号对不上」拒收。两处一起把同一个型号当成「另一个型号」。</p>
 *
 * <p>所以这里把两处判断收成同一把尺子：{@link #hits} 只做「值忽略大小写完全相等」的匹配，
 * {@link #sameProduct} 只做「品牌-产品标记忽略大小写相等」。仍然不认同前缀、不拿同族顶替
 * （那是铁律：错 spec 会渲染出一整套假控件）。空白型号一律不匹配 —— 不能让一个空串把整份清单都算命中。</p>
 *
 * <p>第 30 轮：再往前收一层 —— {@link #pickImportModel} 定「导入一份 spec 时型号从哪儿来」
 * （内容 → 批量键 → urn 的唯一命中，配不上就不入库），替掉拿 urn 版本号当型号的
 * {@code SpecFetcher.modelFromUrn}。理由同上：版本号 {@code 1} 不是型号，写下去只会多一份读不到的垃圾。</p>
 */
public final class MiotManifest {

    private MiotManifest() {
    }

    /** {@link #pickImportModel} 的结论：型号从哪一层来。*/
    public static final int FROM_CONTENT = 1;
    public static final int FROM_KEY = 2;
    public static final int FROM_URN = 3;

    /** 清单里每条索引记录的型号键（官方站是压缩过的 JSON，键与值之间没有空格）。*/
    private static final String KEY = "\"model\":\"";

    /**
     * 清单原文里所有「型号与 {@code model} 相同」的记录位置，位置指向该条的 {@code "model"} 键首字节。
     *
     * <p>调用方拿这个位置去截记录（{@code parseHit} 在命中位置往前找最近的 {@code '{'}）。
     * 值必须<b>整段</b>与型号相等：{@code xiaomi.airp.ua3x} / {@code xiaomi.airp.ua} 都不算命中。</p>
     *
     * @param body  全量清单原文（可能为 null）
     * @param model 要查的型号（首尾空白忽略）
     * @return 保序的命中位置；空型号 / 空原文返回空表
     */
    static List<Integer> hits(String body, String model) {
        List<Integer> out = new ArrayList<Integer>();
        if (body == null || model == null) return out;
        String want = model.trim();
        if (want.isEmpty()) return out;
        int from = 0;
        while (true) {
            int idx = body.indexOf(KEY, from);
            if (idx < 0) break;
            int start = idx + KEY.length();
            int end = body.indexOf('"', start);
            if (end < 0) break;
            from = end + 1;
            if (end - start != want.length()) continue;
            if (body.regionMatches(true, start, want, 0, want.length())) out.add(idx);
        }
        return out;
    }

    /**
     * 型号 → urn 里的「品牌-产品」标记：{@code xiaomi.airp.ua3} → {@code xiaomi-ua3}。
     *
     * <p>只有一段的型号（没有点）原样返回；空白返回空串。</p>
     */
    static String productToken(String model) {
        if (model == null) return "";
        String want = model.trim();
        if (want.isEmpty()) return "";
        String[] parts = want.split("\\.");
        return parts.length < 2 ? want : parts[0] + "-" + parts[parts.length - 1];
    }

    /**
     * spec 自带的型号与请求的型号是不是同一个 —— 忽略大小写比「品牌-产品」标记。
     *
     * <p>空型号直接判不同：没写型号的 spec 不能顶替任何一个型号入库（铁律）。</p>
     */
    static boolean sameProduct(String specModel, String wantedModel) {
        String a = productToken(specModel);
        String b = productToken(wantedModel);
        if (a.isEmpty() || b.isEmpty()) return false;
        return a.equalsIgnoreCase(b);
    }

    /* ---------- 第 30 轮：导入一份 spec 时，型号到底从哪儿来 ---------- */

    /**
     * urn 里的「品牌-产品」段：{@code urn:miot-spec-v2:device:air-conditioner:0000A004:xiaomi-3rf1r1:1}
     * → {@code xiaomi-3rf1r1}（0 基下标 5）。
     *
     * <p>下标 6 是<b>版本号</b>（{@code 1}），以前 {@code SpecFetcher.modelFromUrn} 取的就是它，
     * 于是「导入官方 spec」把每份都写到型号 {@code 1} 上互相覆盖。</p>
     *
     * <p>只认 device 级的 miot-spec urn：service / property 的 urn 也带这段，但那不是设备型号；
     * 空白、非 urn、段数不足、类型不是 device 一律回空串（空串不许拿去当型号键）。</p>
     */
    public static String urnToken(String urn) {
        if (urn == null) return "";
        String v = urn.trim();
        if (!v.startsWith("urn:")) return "";
        String[] parts = v.split(":");
        if (parts.length < 6) return "";
        if (!"urn".equals(parts[0]) || !parts[1].startsWith("miot-spec")) return "";
        if (!"device".equals(parts[2])) return "";
        return parts[5].trim();
    }

    /**
     * 给定一批本机已知型号，挑出「品牌-产品」标记与 {@code token} 相同的那些（忽略大小写、保序去重）。
     *
     * <p>只比 {@link #productToken} 整段相等，不认同前缀（{@code xiaomi-airp} 不认 {@code xiaomi-ua3}）。
     * 正因为只比「品牌-产品」，两段型号（{@code xiaomi.ua3}）会和 {@code xiaomi.airp.ua3} 撞在同一个
     * token 上 —— 撞了就必须如实回两条，让调用方判「不确定」，不许自己挑一个。</p>
     */
    public static List<String> modelsForToken(String token, Collection<String> models) {
        List<String> out = new ArrayList<String>();
        if (token == null || models == null) return out;
        String want = token.trim();
        if (want.isEmpty()) return out;
        for (String m : models) {
            if (m == null) continue;
            String name = m.trim();
            if (name.isEmpty()) continue;
            String t = productToken(name);
            if (t.isEmpty() || !t.equalsIgnoreCase(want)) continue;
            boolean dup = false;
            for (int i = 0; i < out.size(); i++) {
                if (out.get(i).equalsIgnoreCase(name)) { dup = true; break; }
            }
            if (!dup) out.add(name);
        }
        return out;
    }

    /** 长得像不像一个型号：有点、没空白（挡住「主卧空调」这种当键的名字）。*/
    private static boolean looksLikeModel(String s) {
        if (s == null) return false;
        int dots = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (Character.isWhitespace(c)) return false;
            if (c == '.') dots++;
        }
        return dots > 0;
    }

    /** {@link #pickImportModel} 的结论：定下来的型号（空＝没定）、来自哪一层、没定时给用户的原文。*/
    public static final class Pick {
        public final String model;
        public final int source;
        public final String why;

        Pick(String model, int source, String why) {
            this.model = model;
            this.source = source;
            this.why = why;
        }

        public boolean ok() {
            return source != 0 && model != null && !model.isEmpty();
        }
    }

    /**
     * 导入一份 spec 时按可信度定型号 —— 同一把尺子，配不上就不入库（不许猜）。
     *
     * <p>顺序：①内容里的 {@code model}（原文写了就一个字不改，也不许被键或 urn 顶掉）；
     * ②批量格式 {@code {型号: spec}} 的键（得长得像型号：有点、没空白）；
     * ③urn 的「品牌-产品」段在本机已知型号里<b>唯一</b>命中（已知里 0 条时再看 {@code wide}）；
     * ④都没定下来就回空型号 + 原因原文，界面照原文报，不写任何键。</p>
     *
     * <p>官方 spec 原文只有 {@code type/description/services}，所以 ③ 是这条残路唯一的救法；
     * 撞上两个型号时宁可不入库，也不能挑一个错键写下去（写错键的 spec 会变成一份永远读不到的
     * 垃圾文件，界面还报「导入成功」）。</p>
     */
    public static Pick pickImportModel(String contentModel, String keyedModel, String urn,
                                       Collection<String> known) {
        return pickImportModel(contentModel, keyedModel, urn, known, null);
    }

    /**
     * 同上，但多一层「型号目录」候选（{@code wide} 可为 null）。
     *
     * <p>第 31 轮：{@code known} 只有「型号库已有 spec + 当前设备列表的型号」，用户若<b>先导入
     * spec、后建设备</b>，这份名单是空的，urn 唯一命中永远落空（只能拒收）。所以把本机型号目录
     * （{@code DeviceCatalog} 的全集）接成第三层：<b>只在 {@code known} 一条都没对上的时候</b>才查它。</p>
     *
     * <p>为什么只在「0 命中」时才放宽，而不是「不够唯一」时也放宽：{@code known} 里已经对上两条
     * 说明本机有两个型号共用一个「品牌-产品」标记，再加一份目录只会多出候选，不会变唯一；
     * 而「已知里 1 条、目录里 2 条」这种情况绝不能拿目录去推翻已知那一条 —— 那等于拿更远的一层
     * 顶掉更近的一层，写错键的代价是一份永远读不到的 spec。</p>
     */
    public static Pick pickImportModel(String contentModel, String keyedModel, String urn,
                                       Collection<String> known, Collection<String> wide) {
        String content = contentModel == null ? "" : contentModel.trim();
        if (!content.isEmpty()) return new Pick(content, FROM_CONTENT, null);
        String keyed = keyedModel == null ? "" : keyedModel.trim();
        if (looksLikeModel(keyed)) return new Pick(keyed, FROM_KEY, null);
        String u = urn == null ? "" : urn.trim();
        if (u.isEmpty()) {
            return new Pick("", 0, "这份 spec 没有 model 字段，也没有 type，推不出是哪个型号");
        }
        String token = urnToken(u);
        if (token.isEmpty()) {
            return new Pick("", 0, "这份 spec 没有 model 字段，type 不是 miot-spec 的 device urn（"
                    + u + "），推不出型号");
        }
        List<String> hit = modelsForToken(token, known);
        if (hit.isEmpty() && wide != null && wide != known) hit = modelsForToken(token, wide);
        if (hit.size() == 1) return new Pick(hit.get(0), FROM_URN, null);
        if (hit.isEmpty()) {
            return new Pick("", 0, "这份 spec 没有 model 字段，urn 只能推成 " + token
                    + "，本机没有对得上的型号");
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < hit.size(); i++) {
            if (i > 0) sb.append('、');
            sb.append(hit.get(i));
        }
        return new Pick("", 0, "这份 spec 没有 model 字段，urn 能对上 " + hit.size()
                + " 个型号（" + sb + "），不确定是哪一个");
    }
}

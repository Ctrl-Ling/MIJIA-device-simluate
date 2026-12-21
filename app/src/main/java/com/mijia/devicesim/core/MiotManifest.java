package com.mijia.devicesim.core;

import java.util.ArrayList;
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
 */
final class MiotManifest {

    private MiotManifest() {
    }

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
}

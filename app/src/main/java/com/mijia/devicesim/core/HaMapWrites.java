package com.mijia.devicesim.core;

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

    /** 单份值是否值得写：null / 空串 / 全空白都不算。*/
    public static boolean usable(String json) {
        return json != null && !json.trim().isEmpty();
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
}

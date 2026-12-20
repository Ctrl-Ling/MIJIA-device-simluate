package com.mijia.devicesim.core;

import java.util.LinkedHashMap;
import java.util.Map;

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
}

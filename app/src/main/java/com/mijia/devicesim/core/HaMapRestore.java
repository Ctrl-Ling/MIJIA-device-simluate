package com.mijia.devicesim.core;

import com.mijia.devicesim.bridge.HaMapCompare;

import java.util.Map;

/**
 * 夜间自查第 4 轮：撤销之后「到底还原了几台」，只能由回读证明。
 *
 * <p>撤销原先的收尾是：把快照写回内存 → {@code save} 返回 true → 报「已撤销 N 台」。
 * 这个 N 是<b>快照条数</b>，不是真正落盘并被读回来的台数：中间任何一台 did 已经不在了、
 * 或者写盘只成功了一部分，用户看到的仍然是「已撤销 8 台」。这正是教训 1 记的那条老账。</p>
 *
 * <p>这里只做一件事：拿回读到的当前 haMap 逐台和快照比（用 {@link HaMapCompare} 的语义比较），
 * 数出真正一致的台数。纯逻辑，见 {@code HaMapRestoreTest}。</p>
 */
public final class HaMapRestore {

    private HaMapRestore() {
    }

    /**
     * @param snapshot 撤销前记下的 {@code did → 原 haMap}
     * @param readBack 回读后 {@code did → 当前 haMap}（读不到的设备不要放进来）
     * @return 真正与快照一致的台数
     */
    public static int confirmed(Map<String, String> snapshot, Map<String, String> readBack) {
        if (snapshot == null || snapshot.isEmpty()) return 0;
        if (readBack == null || readBack.isEmpty()) return 0;
        int n = 0;
        for (Map.Entry<String, String> e : snapshot.entrySet()) {
            String did = e.getKey();
            if (did == null || !readBack.containsKey(did)) continue;
            if (HaMapCompare.same(e.getValue(), readBack.get(did))) n++;
        }
        return n;
    }
}

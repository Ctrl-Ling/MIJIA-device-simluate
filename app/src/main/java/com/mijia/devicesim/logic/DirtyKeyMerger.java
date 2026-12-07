/*
 * v422：状态脏键合并（纯 Java，无 Android 依赖，可 JVM 单测）
 */
package com.mijia.devicesim.logic;

import java.util.HashSet;
import java.util.Set;

/**
 * 状态落盘的脏键快照合并。
 *
 * <p>v419 之前用整表覆盖，会抹掉别的进程刚写的值；v420 又踩过「落盘期间新增的键被 clear()
 * 一起清掉」的竞态。这里把「快照 / 只移除本次提交 / 是否需要落盘」三个判定收成纯函数，
 * 用例 10 直接覆盖并发写新键不被清空。
 */
public final class DirtyKeyMerger {

    private DirtyKeyMerger() {
    }

    /** 无脏键且非删除语义就别写——否则会走整表覆盖，正是要消除的行为。*/
    public static boolean needed(boolean fullPersist, Set<String> dirtyKeys) {
        return fullPersist || (dirtyKeys != null && !dirtyKeys.isEmpty());
    }

    /** 落盘前快照：之后并发新增的键不进本次写入。*/
    public static Set<String> snapshot(Set<String> dirtyKeys) {
        return new HashSet<String>(dirtyKeys);
    }

    /** 写成功后只移除快照里的键；落盘期间新增的留到下一轮。*/
    public static void committed(Set<String> dirtyKeys, Set<String> snapshot) {
        dirtyKeys.removeAll(snapshot);
    }

    /** 脏键槽位 "did|key" 拆成 {did, key}；非法返回 null。*/
    public static String[] splitSlot(String slot) {
        if (slot == null) return null;
        int bar = slot.indexOf('|');
        if (bar <= 0) return null;
        return new String[]{slot.substring(0, bar), slot.substring(bar + 1)};
    }
}

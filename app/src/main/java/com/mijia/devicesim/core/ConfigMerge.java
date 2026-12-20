package com.mijia.devicesim.core;

import java.util.List;

/**
 * 夜间自查第 7 轮：**保存时把页面这一台换进最新配置，而不是整份旧配置写回去**。
 *
 * <p>{@link ConfigRepository#reloadLocked()} 每趟都是 {@code SimConfig.parse(...)} 出来的全新对象，
 * 而界面进程注册了配置观察者（{@code observeChanges} → {@code reloadAsync}）——
 * 任何一次写盘通知（别处保存、复制映射、撤销、导入）都会换掉整份内存配置，
 * 编辑页 {@code onCreate} 时攥住的 {@code cfg} / {@code dev} 随即成为孤儿。</p>
 *
 * <p>孤儿本身不出声，问题在点保存那一刻：{@code doSave} 直接把旧 {@code cfg} 整份写进 Provider，
 * 于是「复制到 8 台」刚落盘的结果、以及别处刚改的东西，被这份旧快照静默盖回去，
 * 界面还报「已保存」。这正是回溯红线里的「用户设置被覆盖」。</p>
 *
 * <p>这里的口径和 v678 宿主进程降级为「字段级合并」同源：<b>本页只对它有资格改的那一台负责</b>。
 * 把页面正在编辑的这一台（带着用户在页面上刚做的改动）按 did 换进最新配置，再整份保存 ——
 * 用户此前的显式设置随对象一起带过去（不重新构造、不逐字段覆盖），别人的改动也不动。</p>
 *
 * <p>纯逻辑，不碰 Android，见 {@code ConfigMergeTest}。</p>
 */
public final class ConfigMerge {

    private ConfigMerge() {
    }

    /**
     * 把 {@code edited} 换进 {@code latest} 里同一 did 的位置。
     *
     * <p>返回 false 表示这次没换：did 为空、参数为空，或者这台已经不在最新清单里
     * （被别处删掉了）。<b>不把已删除的设备重新塞回去</b> —— 那是另一种「用户设置被覆盖」。</p>
     *
     * <p>换完立刻作废 did 索引：{@code enabledStamp()} 只看台数 / {@code updatedAt} / {@code injectEnabled}，
     * 原地替换同一 did 三项都不变，不作废就会继续返回被换下来的旧对象。</p>
     */
    public static boolean replaceDevice(SimConfig latest, SimDevice edited) {
        if (latest == null || edited == null) return false;
        String want = trim(edited.did);
        if (want.isEmpty()) return false;
        List<SimDevice> list = latest.devices;
        if (list == null) return false;
        for (int i = 0; i < list.size(); i++) {
            SimDevice d = list.get(i);
            if (d != null && want.equals(trim(d.did))) {
                list.set(i, edited);
                latest.invalidateEnabledCache();
                return true;
            }
        }
        return false;
    }

    private static String trim(String s) {
        return s == null ? "" : s.trim();
    }
}

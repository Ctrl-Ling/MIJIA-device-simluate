/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-01 12:47:30 +08:00
 */
package com.mijia.devicesim.core;

import java.util.ArrayList;
import java.util.List;

/**
 * 本地定时/倒计时（官方 on_time 语义的模块侧实现）。
 *
 * <p>为什么要有：假设备不在云端，米家的云端定时任务永远下发不到；但「每天 07:30 打开」
 * 这类需求完全是本地的，官方 on_time 也明确按设备所在时区（国内即北京时间）到分钟触发。
 * 所以这里把定时存在 {@link SimDevice#extra} 里，米家进程内的 {@code LocalTimerRunner}
 * 每分钟检查一次，直接写本地状态机。
 *
 * <p>存储格式：{@code extra["timer.<n>"] = "HH:mm|siid:piid|true|false"}，
 * 最后一段是可选单次标记（true 表示触发后自删）。用 extra 的原因：它随 config.json
 * 走 Provider 热更新，界面改完米家进程立刻能读到，不需要新开一条跨进程通道。
 */
public final class LocalTimers {

    private LocalTimers() {
    }

    public static final String KEY_PREFIX = "timer.";

    /** 一条本地定时。*/
    public static final class Timer {
        public final String extraKey;
        /** 24 小时制 HH:mm。*/
        public String time = "07:30";
        public int siid = 2;
        public int piid = 1;
        public boolean value = true;
        /** true = 触发一次就删掉。*/
        public boolean once = false;

        Timer(String extraKey) {
            this.extraKey = extraKey;
        }

        public String label() {
            return time + " → " + (value ? "开" : "关") + "（" + siid + "." + piid + "）" + (once ? " 单次" : "");
        }
    }

    /** 列出设备上所有合法定时，按时间排序。*/
    public static List<Timer> list(SimDevice dev) {
        List<Timer> out = new ArrayList<>();
        if (dev == null || dev.extra == null) return out;
        for (java.util.Map.Entry<String, String> e : dev.extra.entrySet()) {
            if (e.getKey() == null || !e.getKey().startsWith(KEY_PREFIX)) continue;
            Timer t = parse(e.getKey(), e.getValue());
            if (t != null) out.add(t);
        }
        out.sort((a, b) -> a.time.compareTo(b.time));
        return out;
    }

    private static Timer parse(String key, String raw) {
        if (raw == null) return null;
        String[] parts = raw.split("\\|");
        if (parts.length < 3) return null;
        try {
            Timer t = new Timer(key);
            t.time = normalizeTime(parts[0]);
            String[] prop = parts[1].split(":");
            if (prop.length != 2) return null;
            t.siid = Integer.parseInt(prop[0].trim());
            t.piid = Integer.parseInt(prop[1].trim());
            t.value = "true".equalsIgnoreCase(parts[2].trim()) || "1".equals(parts[2].trim());
            t.once = parts.length > 3 && ("true".equalsIgnoreCase(parts[3].trim()) || "1".equals(parts[3].trim()));
            if (t.time.isEmpty()) return null;
            return t;
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** 规整成 HH:mm；非法返回空串。*/
    public static String normalizeTime(String hhmm) {
        if (hhmm == null) return "";
        String s = hhmm.trim();
        int c = s.indexOf(':');
        if (c <= 0 || c >= s.length() - 1) return "";
        try {
            int h = Integer.parseInt(s.substring(0, c).trim());
            int m = Integer.parseInt(s.substring(c + 1).trim());
            if (h < 0 || h > 23 || m < 0 || m > 59) return "";
            return String.format(java.util.Locale.ROOT, "%02d:%02d", h, m);
        } catch (Throwable t) {
            return "";
        }
    }

    /** 加一条定时；时间非法返回 null。同时间同属性覆盖。*/
    public static Timer add(SimDevice dev, String hhmm, int siid, int piid, boolean on, boolean once) {
        String time = normalizeTime(hhmm);
        if (dev == null || time.isEmpty()) return null;
        if (!MiioCode.validProp(siid, piid)) return null;
        for (Timer t : list(dev)) {
            if (t.time.equals(time) && t.siid == siid && t.piid == piid) {
                t.value = on;
                t.once = once;
                save(dev, t);
                return t;
            }
        }
        int n = 1;
        while (dev.extra.containsKey(KEY_PREFIX + n)) n++;
        Timer t = new Timer(KEY_PREFIX + n);
        t.time = time;
        t.siid = siid;
        t.piid = piid;
        t.value = on;
        t.once = once;
        save(dev, t);
        return t;
    }

    private static void save(SimDevice dev, Timer t) {
        dev.extra.put(t.extraKey, t.time + "|" + t.siid + ":" + t.piid + "|" + t.value + "|" + t.once);
    }

    /** 按 extra key 删一条。*/
    public static boolean remove(SimDevice dev, String extraKey) {
        if (dev == null || dev.extra == null || extraKey == null) return false;
        return dev.extra.remove(extraKey) != null;
    }

    /** 一次性定时触发后自删。*/
    public static void remove(SimDevice dev, Timer t) {
        if (t != null) remove(dev, t.extraKey);
    }
}

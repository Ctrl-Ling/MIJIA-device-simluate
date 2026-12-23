/*
 * Author: WorkBuddy
 * Last Modified At: 2026-12-21 18:30:00 +08:00
 */
package com.mijia.devicesim.core;

import org.json.JSONArray;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Collection;

/**
 * 米家侧删除墓碑（{@code removed.json}）的「追加一条」。
 *
 * <p>为什么单独收一处：墓碑原来是在钩子侧按 did 各起一条后台任务跑的
 * （{@code read → 去重 → put → write}），而 {@code Bg} 是 cached 线程池 —— 一次删除调用里
 * 参数带两台假设备，就有两条任务同时读、同时写，后写的那条把先写的整段覆盖掉：
 * 丢掉的墓碑对应的设备下次注入又冒出来，用户看到的就是「删了又活了」，而这个钩子存在的
 * 意义恰好就是修这个（教训 2「写路径要全挂上」＋教训 6「空值/零值、一批多台」）。</p>
 *
 * <p>所以这里只做一件事：把「读 → 合并 → 写」当成一个不可分割的动作 ——
 * 进程内串行、整批只读一次只写一次，且一条都没新增时一个字都不写
 * （不写就不会把别人刚清掉的结论又盖回去）。</p>
 *
 * <p>注意：界面进程清空墓碑（写 {@code []}）与米家进程追加墓碑仍是两个进程，
 * 这里的锁管不到跨进程，那条竞争留在 Provider 侧的原子追加上，本类不做假承诺。</p>
 */
public final class Tombstones {

    /** 墓碑通道的窄接口：真机实现走 {@link ConfigChannel}，单测用内存实现。*/
    public interface Store {
        /** 当前墓碑原文；没有（或没读到）返回 null。*/
        String read();

        /** 覆盖写；null 表示通道收下了这次写，否则是失败原因。*/
        String write(String json);
    }

    /** 合并结果：一次纯计算，不碰任何通道。*/
    public static final class Merge {
        /** 合并后的原文；一条都没新增时就是传进来的原文（调用方据此判断不必写）。*/
        public final String json;
        /** 这次真正新增的 did（按入参顺序，已 trim、已去重）。*/
        public final List<String> added;
        /** 原墓碑解不开、按空表重建了 —— 只影响日志措辞，不影响合并结果。*/
        public final boolean brokenOld;

        Merge(String json, List<String> added, boolean brokenOld) {
            this.json = json;
            this.added = Collections.unmodifiableList(added);
            this.brokenOld = brokenOld;
        }

        /** 一条都没新增：不必写通道。*/
        public boolean nothing() {
            return added.isEmpty();
        }
    }

    /** 一整趟「读 → 合并 → 写」的结果。*/
    public static final class Outcome {
        /** 本该写下去的原文（写失败时也带着，方便把原文摆进日志）。*/
        public final String json;
        /** 这次新增的 did；写失败时也照实列出，是否算成功由 {@link #written()} 说。*/
        public final List<String> added;
        /** null = 写成功；否则是失败原因原文。*/
        public final String error;
        public final boolean brokenOld;

        Outcome(String json, List<String> added, String error, boolean brokenOld) {
            this.json = json;
            this.added = Collections.unmodifiableList(added);
            this.error = error;
            this.brokenOld = brokenOld;
        }

        /** 通道收下了这次写 —— 只代表「写下去了」，要不要当成功口径由调用方决定。*/
        public boolean written() {
            return error == null;
        }

        /** 一条都没新增（不必写）。*/
        public boolean nothing() {
            return added.isEmpty();
        }
    }

    /** 进程内串行点：多条后台任务同时追加墓碑时，读改写不许交叉。*/
    private static final Object LOCK = new Object();

    private Tombstones() {
    }

    /**
     * 纯函数：把 {@code dids} 追到 {@code oldJson} 后面。
     *
     * <ul>
     *   <li>原条目原样保留、顺序不变，原文里的重复也只留第一条；</li>
     *   <li>入参逐个 trim，空串 / 空白 / null 一律不进表；</li>
     *   <li>已经在表里的不再加（同一批里重复的也只算一次）；</li>
     *   <li>原文解不开（半截 JSON、被别的进程写坏）—— 按空表重建，并在 {@code brokenOld} 里说明。</li>
     * </ul>
     */
    public static Merge merge(String oldJson, Collection<String> dids) {
        List<String> all = new ArrayList<>();
        boolean broken = false;
        String old = oldJson == null ? null : oldJson.trim();
        if (old != null && !old.isEmpty()) {
            try {
                JSONArray arr = new JSONArray(old);
                for (int i = 0; i < arr.length(); i++) {
                    String s = arr.optString(i, "");
                    if (s == null || s.isEmpty() || all.contains(s)) continue;
                    all.add(s);
                }
            } catch (Throwable t) {
                broken = true;
                all.clear();
            }
        }
        List<String> added = new ArrayList<>();
        if (dids != null) {
            for (String raw : dids) {
                if (raw == null) continue;
                String d = raw.trim();
                if (d.isEmpty() || all.contains(d)) continue;
                all.add(d);
                added.add(d);
            }
        }
        if (added.isEmpty()) {
            // 一个字都不写：不新增就没有理由覆盖别人的结论
            return new Merge(oldJson, added, broken);
        }
        JSONArray arr = new JSONArray();
        for (String s : all) arr.put(s);
        return new Merge(arr.toString(), added, broken);
    }

    /**
     * 读 → 合并 → 写，整批一次、进程内串行。
     *
     * @param store 墓碑通道（真机 {@link ConfigChannel}，单测内存实现）
     * @param dids  这次要记下的 did（可以是一条也可以是一批）
     */
    public static Outcome record(Store store, Collection<String> dids) {
        if (store == null) {
            return new Outcome(null, new ArrayList<String>(), "墓碑通道为空", false);
        }
        synchronized (LOCK) {
            String old;
            try {
                old = store.read();
            } catch (Throwable t) {
                return new Outcome(null, new ArrayList<String>(), "读墓碑失败: " + t, false);
            }
            Merge m = merge(old, dids);
            if (m.added.isEmpty()) {
                return new Outcome(m.json, m.added, null, m.brokenOld);
            }
            String err;
            try {
                err = store.write(m.json);
            } catch (Throwable t) {
                err = "写墓碑失败: " + t;
            }
            return new Outcome(m.json, m.added, err, m.brokenOld);
        }
    }
}

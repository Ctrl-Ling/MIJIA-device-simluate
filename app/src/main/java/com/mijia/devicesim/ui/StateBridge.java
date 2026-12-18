/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-11-10 02:28:13 +08:00
 */
package com.mijia.devicesim.ui;

import android.content.Context;

import com.mijia.devicesim.core.ConfigChannel;
import com.mijia.devicesim.core.Consts;

import org.json.JSONObject;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 界面侧的属性状态读写。
 *
 * <p>为什么不走 {@code DeviceStateStore}：那份内存缓存属于米家进程，界面进程再持一份
 * 就会出现「两个进程各自改各自的，谁也不知道对方写了什么」。所以界面只做一件事 ——
 * 把 Provider 里的 state.json 读出来、改一格、整个写回去；Provider 写完 notifyChange，
 * 米家进程自己重载，联动就是这么来的。
 *
 * <p>这里每次读写都重新拉一遍文件、不做本地缓存：状态文件很小，
 * 而「读到的必须是最新的」在这个界面上是功能正确性的前提（改完值要看得到变化）。
 */
final class StateBridge {

    private StateBridge() {
    }

    /** 全量状态根对象；读不到就当作空的。*/
    private static JSONObject root(Context ctx) {
        String json = ConfigChannel.readState(ctx);
        if (json == null) return new JSONObject();
        try {
            return new JSONObject(json);
        } catch (Throwable t) {
            return new JSONObject();
        }
    }

    /** 一台设备被面板改过的实时值（没被碰过的属性不在这里，读值时要回落到初值/默认值）。*/
    static Map<String, Object> readDevice(Context ctx, String did) {
        return toMap(root(ctx).optJSONObject(did));
    }

    /** JSONObject 的一层属性 → 有序 Map；null / 空对象都给空表。*/
    private static Map<String, Object> toMap(JSONObject per) {
        Map<String, Object> out = new LinkedHashMap<>();
        if (per == null) return out;
        java.util.Iterator<String> keys = per.keys();
        while (keys.hasNext()) {
            String k = keys.next();
            Object v = per.opt(k);
            if (v != null && v != JSONObject.NULL) out.put(k, v);
        }
        return out;
    }

    /**
     * v582：多台设备的覆盖值，只读一次整份 state。
     *
     * <p>批量重置以前是「N 台设备各调一次 {@link #readDevice}」，每次都要跨进程把整份
     * state.json 读回界面进程再解析一遍 —— 勾 30 台就是 30 次 Binder + 30 次全量解析，
     * 全在主线程上，确认框一确认就卡住。这里一次读完再按 did 拆表。
     */
    static Map<String, Map<String, Object>> readDevices(Context ctx, java.util.Collection<String> dids) {
        Map<String, Map<String, Object>> out = new LinkedHashMap<>();
        if (dids == null || dids.isEmpty()) return out;
        JSONObject all = root(ctx);
        for (String did : dids) {
            if (did == null || did.trim().isEmpty()) continue;
            out.put(did, toMap(all.optJSONObject(did)));
        }
        return out;
    }

    /**
     * v582：一次写掉多台设备的覆盖值（批量重置状态用）。
     *
     * <p>和 {@link #resetDevice} 的区别只在「写几次」：N 台合并成一次读 + 一次写，
     * 米家进程也只需要重载一次。全部都不存在覆盖值时直接返回 true，不做空写。
     */
    static boolean resetDevices(Context ctx, java.util.Collection<String> dids) {
        if (ctx == null || dids == null || dids.isEmpty()) return true;
        JSONObject all = root(ctx);
        boolean touched = false;
        for (String did : dids) {
            if (did == null || did.trim().isEmpty()) continue;
            if (all.has(did)) {
                all.remove(did);
                touched = true;
            }
        }
        if (!touched) return true;
        try {
            return ConfigChannel.writeState(ctx, all.toString());
        } catch (Throwable t) {
            return false;
        }
    }

    /** 写一个属性；value 传 null 表示删掉这一格（回落到配置初值）。返回是否落进 Provider。*/
    static boolean writeProp(Context ctx, String did, String key, Object value) {
        JSONObject root = root(ctx);
        try {
            JSONObject per = root.optJSONObject(did);
            if (per == null) {
                if (value == null) return true;   // 本来就没有这格，删个寂寞
                per = new JSONObject();
                root.put(did, per);
            }
            if (value == null) {
                per.remove(key);
                if (per.length() == 0) root.remove(did);
            } else {
                per.put(key, value);
            }
            return ConfigChannel.writeState(ctx, root.toString());
        } catch (Throwable t) {
            return false;
        }
    }

    /** 清掉一台设备的全部覆盖值，回到配置里的属性初值。*/
    static boolean resetDevice(Context ctx, String did) {
        JSONObject root = root(ctx);
        if (!root.has(did)) return true;
        root.remove(did);
        try {
            return ConfigChannel.writeState(ctx, root.toString());
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * v559：把一台设备的覆盖值整份写回（「重置实时状态」的撤销用）。
     * 传空表等于清掉这台设备的覆盖值，和 {@link #resetDevice} 等效。
     */
    static boolean restoreDevice(Context ctx, String did, Map<String, Object> props) {
        if (ctx == null || did == null || did.trim().isEmpty()) return false;
        JSONObject root = root(ctx);
        try {
            if (props == null || props.isEmpty()) {
                if (!root.has(did)) return true;
                root.remove(did);
            } else {
                JSONObject per = new JSONObject();
                for (Map.Entry<String, Object> e : props.entrySet()) {
                    per.put(e.getKey(), e.getValue());
                }
                root.put(did, per);
            }
            return ConfigChannel.writeState(ctx, root.toString());
        } catch (Throwable t) {
            return false;
        }
    }

    /* v413：移除 rootStateShadowed()。state 读取已不走根兜底（ConfigChannel 方案 A），
     * 根目录残留 state.json 不再影响界面写入，这个提示已失真。
     * config 的根兜底仍是早期 adb 播种的合法流程，rootConfigShadowed() 保留。*/

    static boolean rootConfigShadowed() {
        return ConfigChannel.rootFile("config.json") != null;
    }

    /**
     * 键 "siid:piid" 解析成 {siid, piid}；非法返回 null。
     *
     * <p>v582：原来自己 {@code split(":")} 再两次 {@code parseInt}，和 {@link Consts#parseKey}
     * 是同一件事的第二份实现（而且不认前后空白以外的差异）。收敛到同一份，顺带吃到缓存，
     * 返回的是共享数组（只读，别改）。
     */
    static int[] parseKey(String key) {
        if (key == null) return null;
        // 旧实现会 trim 掉每一段，这里先整体 trim 再交给缓存，容忍 "3 : 1" 之外的空白差异
        return Consts.parseKey(key.trim());
    }
}

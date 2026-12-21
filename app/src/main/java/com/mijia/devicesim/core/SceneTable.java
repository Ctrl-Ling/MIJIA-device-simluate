/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-22 21:10:00 +08:00
 */
package com.mijia.devicesim.core;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 本地场景登记表的编解码与「谁更新」判定（v685）。
 *
 * <p>背景：这份表由米家进程的 {@code hook/LocalSceneStore} 落在<b>宿主进程自己的
 * SharedPreferences</b> 里（{@code mijia_devicesim_local_scenes}），模块界面进程读不到 ——
 * 所以「完整备份」一直没带上自建场景，换机恢复后智能 tab 里那些行全没了。
 *
 * <p>v685 起 Provider 多存一份镜像 {@code scenes.json}，界面侧备份/还原都走它；
 * 米家进程加载时按「哪一份更新」决定用哪一份，还原才能立刻生效、而不是要等米家进程重启。
 *
 * <p>本类只做纯字符串/纯数据的事，方便 JVM 单测：解析兼容老格式（裸数组）、
 * 编码统一成 {@code {"at":毫秒,"records":[...]}}，同 id 以后出现的为准。
 */
public final class SceneTable {

    private SceneTable() {
    }

    /** 一条登记：id / 名字 / 家庭 / 登记时间。字段名与 LocalSceneStore 的落盘格式一致。*/
    public static final class Rec {
        public String id = "";
        public String name = "";
        public String home = "";
        public long ts;

        public Rec() {
        }

        public Rec(String id, String name, String home, long ts) {
            this.id = id == null ? "" : id;
            this.name = name == null ? "" : name;
            this.home = home == null ? "" : home;
            this.ts = ts;
        }
    }

    /** 解析结果：记录 + 这份内容的写入时刻。*/
    public static final class Table {
        public final List<Rec> records = new ArrayList<>();
        public long at;

        public boolean isEmpty() {
            return records.isEmpty();
        }

        public int size() {
            return records.size();
        }
    }

    /** 选定结果：用哪一份、是否来自 Provider（来自 Provider 时调用方要把本地也改写）。*/
    public static final class Choose {
        public final List<Rec> records = new ArrayList<>();
        public long at;
        public boolean fromProvider;

        public boolean isEmpty() {
            return records.isEmpty();
        }
    }

    /**
     * 解析一份登记表。兼容两种形状：
     * <ul>
     *   <li>裸数组 {@code [{id,name,home,ts}]}（v684 及更早的本地落盘）</li>
     *   <li>对象 {@code {"at":毫秒,"records":[...]}}（v685 起）</li>
     * </ul>
     * 空串 / null / 解析失败一律当空表，绝不抛给调用方 —— 这份表坏了不该拖垮场景列表。
     */
    public static Table parse(String json) {
        Table t = new Table();
        if (json == null) return t;
        String s = json.trim();
        if (s.isEmpty()) return t;
        try {
            if (s.charAt(0) == '{') {
                JSONObject o = new JSONObject(s);
                t.at = o.optLong("at", 0L);
                readRecs(o.optJSONArray("records"), t.records);
            } else {
                readRecs(new JSONArray(s), t.records);
            }
        } catch (Throwable bad) {
            Log.w("本地场景表解析失败（按空表继续）: " + bad);
            return new Table();
        }
        dedupe(t.records);
        return t;
    }

    private static void readRecs(JSONArray arr, List<Rec> out) {
        if (arr == null) return;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            String id = o.optString("id", "").trim();
            if (id.isEmpty()) continue;
            out.add(new Rec(id,
                    o.optString("name", ""),
                    o.optString("home", ""),
                    o.optLong("ts", 0L)));
        }
    }

    /** 同 id 只留最后一条：后来的改名/改家庭要盖住旧的。*/
    private static void dedupe(List<Rec> list) {
        Map<String, Rec> byId = new LinkedHashMap<>();
        for (Rec r : list) byId.put(r.id, r);
        list.clear();
        list.addAll(byId.values());
    }

    /** 编码成 {@code {"at":毫秒,"records":[...]}}；空表也照写（还原时需要把旧表清空）。*/
    public static String encode(List<Rec> records, long at) {
        JSONObject o = new JSONObject();
        try {
            o.put("at", at);
            JSONArray arr = new JSONArray();
            if (records != null) {
                for (Rec r : records) {
                    if (r == null || r.id == null || r.id.trim().isEmpty()) continue;
                    JSONObject one = new JSONObject();
                    one.put("id", r.id);
                    one.put("name", r.name == null ? "" : r.name);
                    one.put("home", r.home == null ? "" : r.home);
                    one.put("ts", r.ts);
                    arr.put(one);
                }
            }
            o.put("records", arr);
        } catch (Throwable t) {
            Log.w("本地场景表编码失败: " + t);
            return "{}";
        }
        return o.toString();
    }

    /**
     * 决定用本地那份还是 Provider 那份。
     *
     * <p>规则只有三条，且顺序不能换：
     * <ol>
     *   <li>Provider 那份是空表 → 一律用本地（刚装好/刚升级的机器 Provider 里什么都没有，
     *       不能把用户已经在用的表清掉）</li>
     *   <li>Provider 的 {@code at} 比本地大 → 用 Provider（还原刚写过，必须生效）</li>
     *   <li>其余用本地（本地刚加过一条，别被旧的 Provider 盖回去）</li>
     * </ol>
     * 本地为空、Provider 非空时也落在第 2 条或「本地空」这一支上，取 Provider 不会错。
     */
    public static Choose choose(String localJson, String providerJson) {
        Table local = parse(localJson);
        Table prov = parse(providerJson);
        Choose c = new Choose();
        if (!prov.isEmpty() && prov.at > local.at) {
            c.records.addAll(prov.records);
            c.at = prov.at;
            c.fromProvider = true;
            return c;
        }
        if (local.isEmpty() && !prov.isEmpty()) {
            c.records.addAll(prov.records);
            c.at = prov.at;
            c.fromProvider = true;
            return c;
        }
        c.records.addAll(local.records);
        c.at = local.at;
        return c;
    }

    /** 快照用的一句话（日志/提示），条数为 0 时返回空串。*/
    public static String summary(List<Rec> records) {
        if (records == null || records.isEmpty()) return "";
        return "本地场景 " + records.size() + " 条";
    }
}

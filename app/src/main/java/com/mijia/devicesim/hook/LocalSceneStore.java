/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-11-27 15:41:33 +08:00
 */
package com.mijia.devicesim.hook;

import android.content.Context;
import android.content.SharedPreferences;

import com.mijia.devicesim.core.Bg;
import com.mijia.devicesim.core.ConfigChannel;
import com.mijia.devicesim.core.Log;
import com.mijia.devicesim.core.SceneTable;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 「本地才有」的自动化场景登记表。
 *
 * <p>大白话：假设备所在的家庭在云端根本不存在，米家把场景请求发上去必然失败，
 * 所以这类场景只能由模块在客户端就地判成功（见 {@link SceneCreateLocalHook}）。
 * 判成功以后米家自己只往内存里放一份，重启就没了，而且「智能」tab 的列表是整条云端
 * 链路下发的 —— 云端不知道这条场景，列表里就永远看不到。
 *
 * <p>所以这里把「我们替云端认下来的场景」落一份在宿主进程的 SharedPreferences 里：
 * 保存成功时写一条（id / 名字 / 家庭），列表解析完以后按这张表补行
 * （见 {@link SceneListLocalHook}）。
 *
 * <p>v685：宿主这份界面进程读不到，整份备份一直漏了自建场景。现在每次落盘再异步镜像一份到
 * Provider（{@code scenes.json}，见 {@link ConfigChannel#writeScenes}），备份从那读；
 * 还原写了更新的镜像后，本进程按「哪份更新」自动采纳（{@link SceneTable#choose}），
 * 不用重启米家就能在智能 tab 看到恢复的场景。
 *
 * <p>线程约定：写和读都加同一把锁；persist 在调用线程直接写盘（数据量只有几条，
 * 保存动作本来也不在热路径上）。
 */
public final class LocalSceneStore {

    private static final String PREF_NAME = "mijia_devicesim_local_scenes";
    private static final String KEY_SCENES = "scenes";
    private static final int MAX_RECORDS = 200;

    /** v685：Provider 镜像的采纳节流，避免每次列表解析都跨进程读一遍。*/
    private static final long ADOPT_MIN_MS = 3000L;
    private static long sLastAdoptMs;
    /** 本地这份的写入时刻，镜像按它判断哪份更新。*/
    private static long sAt;

    private static final Object LOCK = new Object();
    private static final List<Record> sRecords = new ArrayList<>();
    private static volatile boolean sLoaded;

    private LocalSceneStore() {
    }

    /** 一条本地场景：列表注入只要 id / 名字 / 家庭，其余字段都是给日志看的。*/
    public static final class Record {
        public String id = "";
        public String name = "";
        public String homeId = "";
        public long createdAt = 0L;

        @Override
        public String toString() {
            return "Record{id=" + id + ", name=" + name + ", home=" + homeId + "}";
        }
    }

    /**
     * 新的本地场景 id：9 开头 9 位数字，稳定落在 int 范围内
     * （米家有些旧字段是 int，时间戳会溢出），并且和真实 scene_id 一眼分得开。
     */
    public static String newSceneId() {
        return String.format(Locale.ROOT, "9%08d", System.currentTimeMillis() % 100_000_000L);
    }

    /** 登记一条（同 id 覆盖）。返回是否真的写进去了。*/
    public static boolean add(String id, String name, String homeId) {
        if (id == null || id.isEmpty()) return false;
        synchronized (LOCK) {
            ensureLoadedLocked();
            Record r = findLocked(id);
            if (r == null) {
                r = new Record();
                r.id = id;
                r.createdAt = System.currentTimeMillis();
                sRecords.add(r);
            }
            if (name != null && !name.isEmpty()) r.name = name;
            if (homeId != null && !homeId.isEmpty()) r.homeId = homeId;
            while (sRecords.size() > MAX_RECORDS) sRecords.remove(0);
            persistLocked();
            Log.d("本地场景登记: " + r + " 共 " + sRecords.size() + " 条");
            return true;
        }
    }

    /** 当前登记表的快照（拷贝，调用方随便改）。*/
    public static List<Record> snapshot() {
        synchronized (LOCK) {
            ensureLoadedLocked();
            adoptFromProviderLocked(false);
            return new ArrayList<>(sRecords);
        }
    }

    /** 这个 scene id 是不是我们登记的本地场景（真实云端 id 永远返回 false）。*/
    public static boolean contains(String id) {
        if (id == null || id.isEmpty()) return false;
        synchronized (LOCK) {
            ensureLoadedLocked();
            return findLocked(id) != null;
        }
    }

    /** 取一条登记的拷贝；没有就返回 null。*/
    public static Record get(String id) {
        if (id == null || id.isEmpty()) return null;
        synchronized (LOCK) {
            ensureLoadedLocked();
            Record r = findLocked(id);
            if (r == null) return null;
            Record copy = new Record();
            copy.id = r.id;
            copy.name = r.name;
            copy.homeId = r.homeId;
            copy.createdAt = r.createdAt;
            return copy;
        }
    }

    /**
     * 给本地场景改名字（智能 tab 的「重命名」落地）。
     *
     * <p>云端改名接口对 9 开头的 id 必然报「场景不存在」，所以只改本地登记表 + 已显示的列表行；
     * 换名后下一次列表解析会用新名字补行。
     */
    public static boolean rename(String id, String name) {
        if (id == null || id.isEmpty()) return false;
        if (name == null) name = "";
        synchronized (LOCK) {
            ensureLoadedLocked();
            Record r = findLocked(id);
            if (r == null) return false;
            r.name = name.trim();
            persistLocked();
            Log.d("本地场景改名: " + r);
            return true;
        }
    }

    /**
     * 删除一条本地场景（智能 tab 的「删除」落地）。
     *
     * <p>只动本地登记表，云端的真实场景永远不在这里面；删除后下一次列表解析不会再补这一行。
     */
    public static boolean remove(String id) {
        if (id == null || id.isEmpty()) return false;
        synchronized (LOCK) {
            ensureLoadedLocked();
            Record r = findLocked(id);
            if (r == null) return false;
            sRecords.remove(r);
            persistLocked();
            Log.d("本地场景删除: " + id + " 剩 " + sRecords.size() + " 条");
            return true;
        }
    }

    /* ---------- 内部 ---------- */

    private static Record findLocked(String id) {
        for (Record r : sRecords) if (id.equals(r.id)) return r;
        return null;
    }

    private static void ensureLoadedLocked() {
        if (sLoaded) return;
        sLoaded = true;
        String raw = spLocalRaw();
        SceneTable.Table t = SceneTable.parse(raw);
        sRecords.clear();
        for (SceneTable.Rec rec : t.records) sRecords.add(toRecord(rec));
        sAt = t.at;
        Log.d("本地场景表恢复 " + sRecords.size() + " 条");
        adoptFromProviderLocked(true);
    }

    /**
     * v685：采纳 Provider 镜像。
     *
     * <p>只在「镜像那份更新」时采纳（规则见 {@link SceneTable#choose}）：整份备份还原会在
     * 镜像里写一个当前时刻的 {@code at}，米家进程这边下次打开智能 tab 就能看到恢复的场景，
     * 不必重启米家；而本地刚加的一条不会被旧镜像盖回去。
     *
     * <p>节流 {@link #ADOPT_MIN_MS}：这条路径由列表解析触发，不能每次解析都跨进程读一遍。
     */
    private static void adoptFromProviderLocked(boolean force) {
        long now = System.currentTimeMillis();
        if (!force && now - sLastAdoptMs < ADOPT_MIN_MS) return;
        sLastAdoptMs = now;
        Context ctx = SimContextHolder.get();
        if (ctx == null) return;
        String remote;
        try {
            remote = ConfigChannel.readScenes(ctx);
        } catch (Throwable t) {
            return;   // Provider 没起来/没权限：保持本地这份，等下次
        }
        if (remote == null || remote.trim().isEmpty()) {
            // v685 迁移：老版本只写过本地，镜像还是空的 —— 把现有这份补一份过去，
            // 否则升级后第一次「完整备份」依旧不带场景
            if (!sRecords.isEmpty()) {
                sAt = now;
                persistLocalLocked();
                mirrorToProviderLocked();
                Log.d("本地场景表首次补镜像 " + sRecords.size() + " 条");
            }
            return;
        }
        SceneTable.Choose c = SceneTable.choose(encodeLocked(), remote);
        if (!c.fromProvider) return;
        sRecords.clear();
        for (SceneTable.Rec rec : c.records) sRecords.add(toRecord(rec));
        sAt = c.at;
        persistLocalLocked();
        Log.d("本地场景表采纳备份镜像 " + sRecords.size() + " 条 at=" + c.at);
    }

    private static Record toRecord(SceneTable.Rec rec) {
        Record r = new Record();
        r.id = rec.id;
        r.name = rec.name;
        r.homeId = rec.home;
        r.createdAt = rec.ts;
        return r;
    }

    private static String spLocalRaw() {
        SharedPreferences sp = prefs();
        if (sp == null) return "";
        try {
            String raw = sp.getString(KEY_SCENES, "");
            return raw == null ? "" : raw;
        } catch (Throwable t) {
            return "";
        }
    }

    private static String encodeLocked() {
        List<SceneTable.Rec> list = new ArrayList<>();
        for (Record r : sRecords) list.add(new SceneTable.Rec(r.id, r.name, r.homeId, r.createdAt));
        return SceneTable.encode(list, sAt);
    }

    private static void persistLocked() {
        sAt = System.currentTimeMillis();
        persistLocalLocked();
        mirrorToProviderLocked();
    }

    /** 只写本地（采纳镜像时用：不能刚采纳就再回写一遍镜像，否则两边 at 互相追）。*/
    private static void persistLocalLocked() {
        SharedPreferences sp = prefs();
        if (sp == null) return;
        try {
            sp.edit().putString(KEY_SCENES, encodeLocked()).apply();
        } catch (Throwable t) {
            Log.w("本地场景表写入失败: " + t);
        }
    }

    /** 镜像写 Provider（备份要读这一份）；异步，失败只记日志，不影响本地这份。*/
    private static void mirrorToProviderLocked() {
        final Context ctx = SimContextHolder.get();
        if (ctx == null) return;
        final String payload = encodeLocked();
        Bg.io("devicesim-scenes", new Runnable() {
            @Override
            public void run() {
                if (!ConfigChannel.writeScenes(ctx, payload)) {
                    Log.w("本地场景表镜像写入失败（只影响整份备份）: " + payload);
                }
            }
        });
    }

    private static SharedPreferences prefs() {
        Context ctx = SimContextHolder.get();
        if (ctx == null) return null;
        try {
            return ctx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
        } catch (Throwable t) {
            return null;
        }
    }
}
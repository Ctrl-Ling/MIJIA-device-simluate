/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-22 20:20:00 +08:00
 */
package com.mijia.devicesim.core;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Base64;

import com.mijia.devicesim.voice.VoiceRuleStore;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * 整份备份的「附属数据」打包与还原（v670）。
 *
 * <p>v555 起整份导出已经在 {@code config.json} 之外挂了一个 {@code extras}，但里面只有三项：
 * {@code voicecmd} / {@code rooms} / {@code realdevs}。其中 {@code voicecmd} 是
 * <b>口令命中后待执行的转发命令队列</b>（小爱进程写、米家进程读），并不是语音指令表 ——
 * 真正的表在 {@code voice.json}。结果就是：用户导了「完整备份」，换机恢复后语音表一张都没回来，
 * 界面还提示「已替换语音指令表」。
 *
 * <p>v670 把 extras 做成一份真正的全量包（{@link #SCHEMA}=2，v685 起为 3），键与归属如下：
 * <pre>
 * voice      voice.json          语音指令表（VoiceRuleStore）
 * rooms      rooms.json          米家房间快照（派生缓存）
 * realdevs   realdevs.json       真设备绑定清单
 * voicecmd   voicecmd.json       转发命令队列（保留旧键，老版本仍能读）
 * modelfav   model-fav.json      型号库收藏 / 最近
 * catalog    {url,checkOnStart,origin}  设备库源与自动检查
 * icons      {id: base64}        自定义图标文件（custom_*.webp）
 * specs      {model: base64}     手动导入的型号规格（specs/*.json）
 * scenes     {at,records}        自建本地场景登记表（v685，米家进程的镜像）
 * removed    ["did", …]          已删设备墓碑（v685，丢了会让删过的设备又回来）
 * history    {did: [{t,k,v}]}    属性历史（v685，按台追加、导入时按 t+k 去重）
 * prefs      {sort,sortDesc,roomView,updateAuto,haRecent}  界面与开关偏好
 * meta       {at,version,counts}
 * </pre>
 *
 * <p>老包（没有 {@code schema}）照样能导入：缺哪些键就跳过哪些，不会把现有数据清空。
 * 还原一律「有就写、没有就不动」，写失败只计数不加异常 —— 设备配置已经落地，附属数据失败不该拦路。
 */
public final class ConfigBundle {

    private ConfigBundle() {
    }

    /**
     * 3 = v685 起再加上本地场景 / 已删设备墓碑 / 属性历史；
     * 2 = v670 的全量域；1/缺省 = v555 的三个旧键。
     *
     * <p>老版本读到不认识的键会直接忽略，所以只加键不改已有键的形状，前后都读得动。
     */
    public static final int SCHEMA = 3;

    public static final String K_SCHEMA = "schema";
    public static final String K_VOICE = "voice";
    public static final String K_VOICECMD = "voicecmd";
    public static final String K_ROOMS = "rooms";
    public static final String K_REALDEVS = "realdevs";
    public static final String K_FAV = "modelfav";
    public static final String K_CATALOG = "catalog";
    public static final String K_ICONS = "icons";
    public static final String K_SPECS = "specs";
    public static final String K_PREFS = "prefs";
    /** v685：自建本地场景（{@code {at,records}}）。*/
    public static final String K_SCENES = "scenes";
    /** v685：已删设备墓碑（{@code ["did", …]}）。*/
    public static final String K_REMOVED = "removed";
    /** v685：属性历史（{@code {did: [{t,k,v}]}}）。*/
    public static final String K_HISTORY = "history";
    public static final String K_META = "meta";

    /* 这些 prefs 名与键归界面各自持有，这里只按名字读写，改键名时两边一起改：
       MainActivity（main_view / update_check）、DeviceEditActivity（ha_picker）。*/
    private static final String PREF_VIEW = "main_view";
    private static final String KEY_SORT = "main.sortField";
    private static final String KEY_SORT_DESC = "main.sortDesc";
    private static final String KEY_ROOM_VIEW = "main.roomView";
    private static final String PREF_UPDATE = "update_check";
    private static final String KEY_UPDATE_AUTO = "auto";
    private static final String PREF_HA_PICKER = "ha_picker";
    private static final String KEY_HA_RECENT = "ha_recent_entities";
    private static final String FAV_FILE = "model-fav.json";

    /** 还原结果：给提示语报数用，不参与逻辑。*/
    public static final class Restored {
        public int voice;
        public int voicecmd;
        public int rooms;
        public int realdevs;
        public int fav;
        public int catalog;
        public int icons;
        public int specs;
        public int prefs;
        /** v685：恢复的场景条数。*/
        public int scenes;
        /** v685：墓碑写了 1 份。*/
        public int removed;
        /** v685：真正追加进去的历史采样点条数。*/
        public int history;
        /** 旧格式包（只有转发命令、没有语音表）时置真，提示语要说明。*/
        public boolean legacyVoice;

        public int total() {
            return voice + voicecmd + rooms + realdevs + fav + catalog + icons + specs + prefs
                    + (scenes > 0 ? 1 : 0) + removed + (history > 0 ? 1 : 0);
        }

        /** 一段人话，列实际写进去的东西；什么都没写返回空串。*/
        public String summary() {
            List<String> parts = new ArrayList<>();
            if (voice > 0) parts.add(legacyVoice ? "转发命令（旧格式，不含语音表）" : "语音表");
            else if (voicecmd > 0) parts.add(legacyVoice ? "转发命令（旧格式，不含语音表）" : "转发命令");
            if (rooms > 0) parts.add("房间");
            if (realdevs > 0) parts.add("真设备绑定");
            if (icons > 0) parts.add("自定义图标 " + icons + " 张");
            if (specs > 0) parts.add("型号规格 " + specs + " 份");
            if (fav > 0) parts.add("型号收藏");
            if (catalog > 0) parts.add("设备库源");
            if (prefs > 0) parts.add("界面偏好");
            if (scenes > 0) parts.add("本地场景 " + scenes + " 条");
            if (removed > 0) parts.add("已删设备墓碑");
            if (history > 0) parts.add("属性历史 " + history + " 点");
            StringBuilder sb = new StringBuilder();
            for (String p : parts) {
                if (sb.length() > 0) sb.append(" / ");
                sb.append(p);
            }
            return sb.toString();
        }
    }

    /* ---------- 采集 ---------- */

    /**
     * 打包附属数据。<b>必须在后台线程调用</b>：里面全是一次 Provider 往返 + 磁盘读。
     *
     * @param redact 分享用途：不带真设备清单（含真机 token），也不带自定义图标（可能是私人照片）
     */
    public static JSONObject collect(Context ctx, boolean redact) {
        if (ctx == null) return null;
        JSONObject ex = new JSONObject();
        int icons = 0;
        int specs = 0;
        try {
            put(ex, K_SCHEMA, SCHEMA);
            putString(ex, K_VOICE, ConfigChannel.providerGet(ctx, VoiceRuleStore.CALL_GET_VOICE, null));
            putString(ex, K_ROOMS, ConfigChannel.providerGet(ctx, Consts.CALL_GET_ROOMS, null));
            // 旧键照旧带上：老版本（≤v669）只认这三个键，带上了它也能还原一部分
            putString(ex, K_VOICECMD, ConfigChannel.providerGet(ctx, Consts.CALL_GET_VOICECMD, null));
            if (!redact) {
                putString(ex, K_REALDEVS, ConfigChannel.providerGet(ctx, Consts.CALL_GET_REALDEVS, null));
                // v685：丢了会让「已经删掉的模拟设备」下次注入又回来
                putString(ex, K_REMOVED, ConfigChannel.readRemoved(ctx));
                // v685：自建场景（米家进程的镜像；这是之前唯一确定会丢的用户数据）
                putString(ex, K_SCENES, ConfigChannel.readScenes(ctx));
            }
            putString(ex, K_FAV, readText(new File(ctx.getFilesDir(), FAV_FILE)));

            JSONObject catalog = new JSONObject();
            catalog.put("url", CatalogUpdater.sourceUrl(ctx));
            catalog.put("checkOnStart", CatalogUpdater.checkOnStart(ctx));
            catalog.put("origin", CatalogUpdater.lastOrigin(ctx));
            ex.put(K_CATALOG, catalog);

            if (!redact) {
                JSONObject iconMap = new JSONObject();
                for (String id : IconStore.listCustom(ctx)) {
                    byte[] bytes = IconStore.readBytes(ctx, id);
                    if (bytes == null || bytes.length == 0) continue;
                    iconMap.put(id, Base64.encodeToString(bytes, Base64.NO_WRAP));
                    icons++;
                }
                if (iconMap.length() > 0) ex.put(K_ICONS, iconMap);
            }

            JSONObject specMap = new JSONObject();
            String manifest = ConfigChannel.listSpecs(ctx);
            if (manifest != null && !manifest.trim().isEmpty()) {
                JSONArray arr = new JSONArray(manifest);
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.optJSONObject(i);
                    String model = o == null ? "" : o.optString("model", "");
                    if (model.isEmpty()) continue;
                    String json = ConfigChannel.providerGet(ctx, Consts.CALL_GET_SPEC, model);
                    if (json == null || json.trim().isEmpty()) continue;
                    specMap.put(model, Base64.encodeToString(
                            json.getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP));
                    specs++;
                }
            }
            if (specMap.length() > 0) ex.put(K_SPECS, specMap);

            if (!redact) {
                JSONObject hist = collectHistory(ctx);
                if (hist != null && hist.length() > 0) ex.put(K_HISTORY, hist);
            }

            JSONObject prefs = new JSONObject();
            SharedPreferences view = ctx.getSharedPreferences(PREF_VIEW, Context.MODE_PRIVATE);
            prefs.put("sort", view.getInt(KEY_SORT, 0));
            prefs.put("sortDesc", view.getBoolean(KEY_SORT_DESC, false));
            prefs.put("roomView", view.getBoolean(KEY_ROOM_VIEW, false));
            prefs.put("updateAuto", ctx.getSharedPreferences(PREF_UPDATE, Context.MODE_PRIVATE)
                    .getBoolean(KEY_UPDATE_AUTO, true));
            String haRecent = ctx.getSharedPreferences(PREF_HA_PICKER, Context.MODE_PRIVATE)
                    .getString(KEY_HA_RECENT, "");
            if (haRecent != null && !haRecent.isEmpty()) prefs.put("haRecent", haRecent);
            ex.put(K_PREFS, prefs);

            JSONObject meta = new JSONObject();
            meta.put("at", System.currentTimeMillis());
            meta.put("icons", icons);
            meta.put("specs", specs);
            JSONObject histMeta = ex.optJSONObject(K_HISTORY);
            if (histMeta != null) {
                int pts = 0;
                java.util.Iterator<String> hit = histMeta.keys();
                while (hit.hasNext()) pts += HistoryLog.count(histMeta.optString(hit.next(), ""));
                meta.put("historyPoints", pts);
            }
            meta.put("redacted", redact);
            ex.put(K_META, meta);
        } catch (Throwable t) {
            Log.w("附属数据打包失败（尽量带上已有的）: " + t);
        }
        return ex.length() > 1 ? ex : null;   // 只剩 schema 也算空
    }

    /** 历史采样总量上限：单份备份别被历史撑成几十 MB，超了按设备顺序截断。*/
    private static final int MAX_HISTORY_POINTS = 20000;

    /**
     * 按台采集属性历史（v685）。
     *
     * <p>为什么按台读：Provider 的「一次读全量」返回一个 {@code {did:[…]}} 大对象，
     * 而 Binder 单次事务只有 1MB 上下；按 did 读每次最多 1000 点（几十 KB），稳。
     * 设备清单从 {@code config.json} 取（只给模拟设备记历史）。
     */
    private static JSONObject collectHistory(Context ctx) {
        JSONObject out = new JSONObject();
        try {
            String cfg = ConfigChannel.readConfig(ctx);
            if (cfg == null || cfg.trim().isEmpty()) return out;
            JSONArray devs = new JSONObject(cfg).optJSONArray("devices");
            if (devs == null) return out;
            int total = 0;
            for (int i = 0; i < devs.length() && total < MAX_HISTORY_POINTS; i++) {
                JSONObject d = devs.optJSONObject(i);
                String did = d == null ? "" : d.optString("did", "").trim();
                if (did.isEmpty()) continue;
                String one = ConfigChannel.readHistory(ctx, did);
                int n = HistoryLog.count(one);
                if (n <= 0) continue;
                out.put(did, one);
                total += n;
            }
        } catch (Throwable t) {
            Log.w("属性历史打包失败（这部分没带上）: " + t);
        }
        return out;
    }

    /* ---------- 描述 ---------- */

    /**
     * 这份 extras 里都装了什么（导入确认框用），按「实际有值」列，不按「可能有」列。
     * 旧包只认三个键时，会明确写出「不含语音表」，避免用户又以为语音表跟着来了。
     */
    public static String describe(JSONObject ex) {
        if (ex == null || ex.length() == 0) return "";
        List<String> parts = new ArrayList<>();
        boolean voice = hasText(ex, K_VOICE);
        if (voice) parts.add("语音表");
        else if (hasText(ex, K_VOICECMD)) parts.add("转发命令队列（不含语音表）");
        if (hasText(ex, K_ROOMS)) parts.add("房间");
        if (hasText(ex, K_REALDEVS)) parts.add("真设备绑定");
        JSONObject icons = ex.optJSONObject(K_ICONS);
        if (icons != null && icons.length() > 0) parts.add("自定义图标 " + icons.length() + " 张");
        JSONObject specs = ex.optJSONObject(K_SPECS);
        if (specs != null && specs.length() > 0) parts.add("型号规格 " + specs.length() + " 份");
        if (hasText(ex, K_FAV)) parts.add("型号收藏");
        if (ex.optJSONObject(K_CATALOG) != null) parts.add("设备库源");
        if (ex.optJSONObject(K_PREFS) != null) parts.add("界面偏好");
        SceneTable.Table st = SceneTable.parse(optText(ex, K_SCENES));
        if (!st.isEmpty()) parts.add("本地场景 " + st.size() + " 条");
        if (hasText(ex, K_REMOVED)) parts.add("已删设备墓碑");
        JSONObject hist = ex.optJSONObject(K_HISTORY);
        if (hist != null && hist.length() > 0) parts.add("属性历史 " + hist.length() + " 台");
        StringBuilder sb = new StringBuilder();
        for (String p : parts) {
            if (sb.length() > 0) sb.append(" / ");
            sb.append(p);
        }
        return sb.toString();
    }

    private static boolean hasText(JSONObject o, String key) {
        String s = optText(o, key);
        return s != null && !s.trim().isEmpty() && !"[]".equals(s.trim()) && !"{}".equals(s.trim());
    }

    /* ---------- 还原 ---------- */

    /** 整份还原：全量包把每一域都写回，老包只有三键。 */
    public static Restored restore(Context ctx, JSONObject ex) {
        Restored r = new Restored();
        if (ctx == null || ex == null) return r;
        String voice = optText(ex, K_VOICE);
        if (voice != null && !voice.trim().isEmpty()) {
            if (VoiceRuleStore.restoreRaw(ctx, voice)) r.voice = 1;
        } else {
            String legacy = optText(ex, K_VOICECMD);
            if (legacy != null && !legacy.trim().isEmpty()) {
                if (ConfigChannel.providerPut(ctx, Consts.CALL_PUT_VOICECMD, null, legacy)) {
                    r.voicecmd = 1;
                    r.legacyVoice = true;
                }
            }
        }
        String voicecmd = optText(ex, K_VOICECMD);
        if (voicecmd != null && !voicecmd.trim().isEmpty()
                && ConfigChannel.providerPut(ctx, Consts.CALL_PUT_VOICECMD, null, voicecmd)) {
            r.voicecmd = 1;
        }
        String rooms = optText(ex, K_ROOMS);
        if (rooms != null && !rooms.trim().isEmpty()
                && ConfigChannel.providerPut(ctx, Consts.CALL_PUT_ROOMS, null, rooms)) {
            r.rooms = 1;
        }
        String realdevs = optText(ex, K_REALDEVS);
        if (realdevs != null && !realdevs.trim().isEmpty()
                && ConfigChannel.providerPut(ctx, Consts.CALL_PUT_REALDEVS, null, realdevs)) {
            r.realdevs = 1;
        }
        String fav = optText(ex, K_FAV);
        if (fav != null && !fav.trim().isEmpty() && writeText(ctx, FAV_FILE, fav)) r.fav = 1;

        JSONObject catalog = ex.optJSONObject(K_CATALOG);
        if (catalog != null) {
            String url = catalog.optString("url", "").trim();
            if (!url.isEmpty()) {
                CatalogUpdater.setSourceUrl(ctx, url);
                r.catalog = 1;
            }
            CatalogUpdater.setCheckOnStart(ctx, catalog.optBoolean("checkOnStart", true));
            String origin = catalog.optString("origin", "").trim();
            if (!origin.isEmpty()) CatalogUpdater.setLastOrigin(ctx, origin);
            r.catalog = 1;
        }

        JSONObject icons = ex.optJSONObject(K_ICONS);
        if (icons != null) {
            java.util.Iterator<String> it = icons.keys();
            while (it.hasNext()) {
                String id = it.next();
                String b64 = icons.optString(id, "");
                if (b64.isEmpty()) continue;
                try {
                    byte[] bytes = Base64.decode(b64, Base64.NO_WRAP);
                    if (IconStore.saveCustom(ctx, id, bytes)) r.icons++;
                } catch (Throwable t) {
                    Log.w("图标还原失败 " + id + ": " + t);
                }
            }
        }

        JSONObject specs = ex.optJSONObject(K_SPECS);
        if (specs != null) {
            java.util.Iterator<String> it = specs.keys();
            while (it.hasNext()) {
                String model = it.next();
                String b64 = specs.optString(model, "");
                if (b64.isEmpty()) continue;
                try {
                    String json = new String(Base64.decode(b64, Base64.NO_WRAP), StandardCharsets.UTF_8);
                    if (ConfigChannel.writeSpec(ctx, model, json)) {
                        // v681：导入完规格要让同进程的负缓存作废，否则「恢复了规格但还是没规格」
                        SpecRepository.invalidate(model);
                        r.specs++;
                    }
                } catch (Throwable t) {
                    Log.w("规格还原失败 " + model + ": " + t);
                }
            }
        }

        // v685：自建场景。写成「当前时刻」，米家进程才认这是新的一份并采纳（见 SceneTable.choose）
        String scenesJson = optText(ex, K_SCENES);
        if (scenesJson != null && !scenesJson.trim().isEmpty()) {
            SceneTable.Table st = SceneTable.parse(scenesJson);
            String out = SceneTable.encode(st.records, System.currentTimeMillis());
            if (ConfigChannel.writeScenes(ctx, out)) r.scenes = st.size();
            else Log.w("场景还原没写进去（Provider 拒绝或没起来）");
        }

        // v685：墓碑（丢了删过的设备会被重新注入）
        String removedJson = optText(ex, K_REMOVED);
        if (removedJson != null && !removedJson.trim().isEmpty()) {
            if (ConfigChannel.writeRemoved(ctx, removedJson)) r.removed = 1;
            else Log.w("墓碑还原没写进去");
        }

        // v685：历史按台追加，先剔掉本地已有的点（同一份备份导两次不该把曲线翻倍）
        JSONObject hist = ex.optJSONObject(K_HISTORY);
        if (hist != null) {
            java.util.Iterator<String> it = hist.keys();
            while (it.hasNext()) {
                String did = it.next();
                String incoming = hist.optString(did, "");
                if (incoming.trim().isEmpty()) continue;
                try {
                    String cur = ConfigChannel.readHistory(ctx, did);
                    String fresh = HistoryLog.filterNew(cur, incoming);
                    int n = HistoryLog.count(fresh);
                    if (n <= 0) continue;
                    if (ConfigChannel.appendHistory(ctx, did, fresh)) r.history += n;
                } catch (Throwable t) {
                    Log.w("历史还原失败 " + did + ": " + t);
                }
            }
        }

        JSONObject prefs = ex.optJSONObject(K_PREFS);
        if (prefs != null) {
            SharedPreferences view = ctx.getSharedPreferences(PREF_VIEW, Context.MODE_PRIVATE);
            SharedPreferences.Editor ed = view.edit().putInt(KEY_SORT, prefs.optInt("sort", 0))
                    .putBoolean(KEY_SORT_DESC, prefs.optBoolean("sortDesc", false))
                    .putBoolean(KEY_ROOM_VIEW, prefs.optBoolean("roomView", false));
            ed.apply();
            ctx.getSharedPreferences(PREF_UPDATE, Context.MODE_PRIVATE).edit()
                    .putBoolean(KEY_UPDATE_AUTO, prefs.optBoolean("updateAuto", true)).apply();
            String haRecent = prefs.optString("haRecent", "");
            if (!haRecent.isEmpty()) {
                ctx.getSharedPreferences(PREF_HA_PICKER, Context.MODE_PRIVATE).edit()
                        .putString(KEY_HA_RECENT, haRecent).apply();
            }
            r.prefs = 1;
        }
        return r;
    }

    /** 「只导语音表」那一档：只写 voice.json，房间与真设备绑定不动。 */
    public static Restored restoreVoiceOnly(Context ctx, JSONObject ex) {
        Restored r = new Restored();
        if (ctx == null || ex == null) return r;
        String voice = optText(ex, K_VOICE);
        if (voice != null && !voice.trim().isEmpty()) {
            if (VoiceRuleStore.restoreRaw(ctx, voice)) r.voice = 1;
            return r;
        }
        // 老包只有 voicecmd：写回去并标成旧格式，界面要明确告诉用户「这份没带语音表」
        String legacy = optText(ex, K_VOICECMD);
        if (legacy != null && !legacy.trim().isEmpty()
                && ConfigChannel.providerPut(ctx, Consts.CALL_PUT_VOICECMD, null, legacy)) {
            r.voicecmd = 1;
            r.legacyVoice = true;
        }
        return r;
    }

    /* ---------- 撤销用快照 ---------- */

    /**
     * 导入前的附属数据快照，只收「可序列化成字符串」的域。
     *
     * <p>图标与规格是增量写入的文件（id 带时间戳、spec 按型号覆盖），撤销时不做回滚：
     * 多出来的图标无害，被覆盖的 spec 与型号库同源。这一点在 HOOKS 里写明了。
     */
    public static JSONObject snapshot(Context ctx) {
        if (ctx == null) return null;
        JSONObject ex = new JSONObject();
        try {
            // 与还原不同：空值也要记成空串，撤销时才能把导入写进去的内容清掉
            ex.put(K_VOICE, nullToEmpty(ConfigChannel.providerGet(ctx, VoiceRuleStore.CALL_GET_VOICE, null)));
            ex.put(K_VOICECMD, nullToEmpty(ConfigChannel.providerGet(ctx, Consts.CALL_GET_VOICECMD, null)));
            ex.put(K_ROOMS, nullToEmpty(ConfigChannel.providerGet(ctx, Consts.CALL_GET_ROOMS, null)));
            ex.put(K_REALDEVS, nullToEmpty(ConfigChannel.providerGet(ctx, Consts.CALL_GET_REALDEVS, null)));
            ex.put(K_FAV, nullToEmpty(readText(new File(ctx.getFilesDir(), FAV_FILE))));
            JSONObject catalog = new JSONObject();
            catalog.put("url", CatalogUpdater.sourceUrl(ctx));
            catalog.put("checkOnStart", CatalogUpdater.checkOnStart(ctx));
            catalog.put("origin", CatalogUpdater.lastOrigin(ctx));
            ex.put(K_CATALOG, catalog);
            // v685：导入会覆盖场景与墓碑，撤销时也要能退回原样
            ex.put(K_SCENES, nullToEmpty(ConfigChannel.readScenes(ctx)));
            ex.put(K_REMOVED, nullToEmpty(ConfigChannel.readRemoved(ctx)));
        } catch (Throwable t) {
            Log.w("附属数据快照失败: " + t);
        }
        return ex.length() > 0 ? ex : null;
    }

    /** 把 {@link #snapshot} 的内容原样写回（含空串：导入写进去的东西要能清掉）。 */
    public static int restoreSnapshot(Context ctx, JSONObject ex) {
        if (ctx == null || ex == null) return 0;
        int n = 0;
        String voice = optText(ex, K_VOICE);
        if (voice != null) {
            if (voice.trim().isEmpty()) n += ConfigChannel.providerPut(ctx, VoiceRuleStore.CALL_PUT_VOICE, null, "{}") ? 1 : 0;
            else if (VoiceRuleStore.restoreRaw(ctx, voice)) n++;
        }
        n += putRaw(ctx, ex, K_VOICECMD, Consts.CALL_PUT_VOICECMD);
        n += putRaw(ctx, ex, K_ROOMS, Consts.CALL_PUT_ROOMS);
        n += putRaw(ctx, ex, K_REALDEVS, Consts.CALL_PUT_REALDEVS);
        String fav = optText(ex, K_FAV);
        if (fav != null && !fav.trim().isEmpty() && writeText(ctx, FAV_FILE, fav)) n++;
        JSONObject catalog = ex.optJSONObject(K_CATALOG);
        if (catalog != null) {
            String url = catalog.optString("url", "").trim();
            if (!url.isEmpty()) CatalogUpdater.setSourceUrl(ctx, url);
            CatalogUpdater.setCheckOnStart(ctx, catalog.optBoolean("checkOnStart", true));
            n++;
        }
        // v685：场景快照原样写回（at 用快照里的时刻，撤销不该比导入更新）
        String scenesSnap = optText(ex, K_SCENES);
        if (scenesSnap != null) {
            SceneTable.Table st = SceneTable.parse(scenesSnap);
            if (ConfigChannel.writeScenes(ctx, SceneTable.encode(st.records, st.at))) n++;
        }
        String removedSnap = optText(ex, K_REMOVED);
        if (removedSnap != null && ConfigChannel.writeRemoved(ctx, removedSnap)) n++;
        return n;
    }

    /* ---------- 小工具 ---------- */

    private static int putRaw(Context ctx, JSONObject ex, String key, String method) {
        String payload = optText(ex, key);
        if (payload == null) return 0;
        return ConfigChannel.providerPut(ctx, method, null, payload) ? 1 : 0;
    }

    private static String optText(JSONObject o, String key) {
        if (o == null || !o.has(key) || o.isNull(key)) return null;
        String s = o.optString(key, "");
        return s;
    }

    private static String nullToEmpty(String s) {
        return s == null ? "" : s;
    }

    private static void put(JSONObject o, String k, Object v) {
        try {
            o.put(k, v);
        } catch (Throwable ignored) {
        }
    }

    /** 空串 / "[]" 不写：和 v555 的老口径一致，包里不留噪音。 */
    private static void putString(JSONObject o, String k, String v) {
        if (v == null) return;
        String t = v.trim();
        if (t.isEmpty() || "[]".equals(t) || "{}".equals(t)) return;
        put(o, k, v);
    }

    private static String readText(File f) {
        if (f == null || !f.isFile() || f.length() == 0L) return null;
        try (FileInputStream in = new FileInputStream(f)) {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
            return new String(bo.toByteArray(), StandardCharsets.UTF_8);
        } catch (Throwable t) {
            Log.w("读文件失败 " + f.getName() + ": " + t);
            return null;
        }
    }

    private static boolean writeText(Context ctx, String name, String text) {
        File f = new File(ctx.getFilesDir(), name);
        File tmp = new File(f.getPath() + ".tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(text.getBytes(StandardCharsets.UTF_8));
            out.flush();
        } catch (Throwable t) {
            tmp.delete();
            Log.w("写文件失败 " + name + ": " + t);
            return false;
        }
        if (tmp.renameTo(f)) return true;
        tmp.delete();
        return false;
    }
}

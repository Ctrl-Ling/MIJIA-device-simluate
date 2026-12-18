/*
 * Author: WorkBuddy
 * Last Modified At: 2026-11-29 10:20:00 +08:00
 */
package com.mijia.devicesim.voice;

import android.content.Context;

import com.mijia.devicesim.core.ConfigChannel;
import com.mijia.devicesim.core.Consts;
import com.mijia.devicesim.core.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Set;
import java.util.List;
import java.util.Map;

/**
 * 语音口令表。独立于米家设备配置，单独一份 voice.json：
 *
 * <pre>
 * {
 *   "enabled": true,
 *   "minLen": 2,
 *   "maxLen": 60,
 *   "dedupMs": 1200,
 *   "rules": [
 *     {"phrase": "打开次卧空调", "service": "switch.turn_on",
 *      "entityId": "switch.1104ci_wo_dian_yuan", "payload": {}},
 *     {"phrase": "空调26度", "service": "climate.set_temperature",
 *      "entityId": "climate.1104ci_wo_wen_kong_qi", "payload": {"temperature": 26}}
 *   ]
 * }
 * </pre>
 *
 * 读取顺序和米家配置一致：root 文件 -> Provider -> 本进程镜像。
 * 语音进程（小爱）里 Provider 常常拉不起模块进程，所以镜像是主力；
 * 每次从 root/Provider 读到就落一份镜像，冷启动也有得用。
 */
public final class VoiceRuleStore {

    private VoiceRuleStore() {
    }

    public static final String PATH_VOICE = "/voice";
    public static final String CALL_GET_VOICE = "getVoice";
    public static final String CALL_PUT_VOICE = "putVoice";
    public static final String FILE_VOICE = "voice.json";
    public static final String MIRROR_VOICE = "mijia_devicesim_voice.json";
    /** v531：上一次整表写入的快照，只留一步，给「撤销上一次改动」用。*/
    public static final String MIRROR_VOICE_UNDO = "mijia_devicesim_voice_undo.json";

    public static final class Rule {
        public final String phrase;
        public final String service;
        public final String entityId;
        public final JSONObject payload;
        /**
         * 可选的「本地米家转发」目标（v206）：命中后除发 HA 外，还经跨进程命令让米家 App
         * 借宿主 API 驱动真设备。格式：
         * <pre>
         * {"did":"假设备did","key":"2:1","kind":"property|action","value":true}
         * </pre>
         * did 填假设备 did，米家进程据此找到 forwardDid/forwardMap，按 key 查转发规则。
         * value 可选（属性写入值 / 动作按值分派用）。为 null 时只走默认透传。
         */
        public final JSONObject localForward;
        /**
         * v569：单条停用。{@code false} 时这条口令保留在表里（可以随时再打开），
         * 但任何一层匹配都不再命中它。缺省 true，老表不用改。
         */
        public final boolean enabled;

        Rule(String phrase, String service, String entityId, JSONObject payload,
             JSONObject localForward) {
            this(phrase, service, entityId, payload, localForward, true);
        }

        Rule(String phrase, String service, String entityId, JSONObject payload,
             JSONObject localForward, boolean enabled) {
            this.phrase = phrase;
            this.service = service;
            this.entityId = entityId;
            this.payload = payload;
            this.localForward = localForward;
            this.enabled = enabled;
        }

        public boolean hasLocalForward() {
            return localForward != null && localForward.optString("did", "").trim().length() > 0;
        }

        /** HA 三要素齐全才算一条有效的 HA 指令；只有 localForward 的口令也能独立成立。*/
        public boolean valid() {
            if (phrase == null || phrase.trim().isEmpty()) return false;
            boolean ha = service != null && !service.trim().isEmpty()
                    && entityId != null && !entityId.trim().isEmpty();
            return ha || hasLocalForward();
        }
    }

    public static final class Config {
        public final boolean enabled;
        public final int minLen;
        public final int maxLen;
        public final long dedupMs;
        public final List<Rule> rules;
        public final String source;
        /** 自定义设备别名：规范词 -> 其它叫法（v201）。 */
        public final Map<String, List<String>> aliases;
        /**
         * v331 默认指令：喊的口令 -> 实际执行的另一条口令（类似小爱的语音训练）。
         * 例如「打开除醛仪」→「除醛仪智能模式」，喊泛化口令时按指定的具体指令执行。
         */
        public final Map<String, String> defaults;

        Config(boolean enabled, int minLen, int maxLen, long dedupMs, List<Rule> rules,
               String source, Map<String, List<String>> aliases,
               Map<String, String> defaults) {
            this.enabled = enabled;
            this.minLen = minLen;
            this.maxLen = maxLen;
            this.dedupMs = dedupMs;
            this.rules = rules;
            this.source = source;
            this.aliases = aliases;
            this.defaults = defaults;
        }
    }

    /**
     * v572：一份「读一次」的快照 —— 解析好的配置 + 原始 JSON。
     *
     * <p>状态卡既要口令条数（用解析后的 Config），又要 generatedAt / aliases（只有原文里有），
     * 以前这两件事分别调 {@code read()} 和 {@code rawSnapshot()}，等于一次重画读两遍整张表。
     * 现在读一遍就都拿到。</p>
     */
    public static final class Snapshot {
        public final Config config;
        /** 生效那份表的原文；三路都读不到时为 null。*/
        public final String raw;

        Snapshot(Config config, String raw) {
            this.config = config;
            this.raw = raw;
        }
    }

    /** 和 ConfigChannel.readConfigWithSource 同构，但走 voice 专用路径。*/
    public static Config read(Context ctx) {
        return readSnapshot(ctx).config;
    }

    /** 读一次，同时给出解析结果与原文（v572）。*/
    public static Snapshot readSnapshot(Context ctx) {
        String root = ConfigChannel.rootFile(FILE_VOICE);
        String source = Consts.SOURCE_ROOT;
        String json = root;
        if (json == null) {
            json = ConfigChannel.providerGet(ctx, CALL_GET_VOICE, null);
            source = Consts.SOURCE_PROVIDER;
            if (json != null) {
                ConfigChannel.mirrorWrite(ctx, MIRROR_VOICE, json);
                // 小爱进程由 LSPosed 注入、带 root 权限：把界面自动生成的口令表
                // 固化一份到 /data/local/tmp，以后冷启动直接读文件，不再依赖
                // MIUI 可能拦掉的跨应用 Provider 拉取。已有 root 文件时不覆盖
                // （用户手工 push 的优先级最高）。
                ConfigChannel.writeRootFile(FILE_VOICE, json);
            }
        }
        if (json == null) {
            json = ConfigChannel.mirrorRead(ctx, MIRROR_VOICE);
            source = Consts.SOURCE_MIRROR;
        }
        if (json == null) {
            return new Snapshot(new Config(false, 2, 60, 1200L, new ArrayList<Rule>(),
                    Consts.SOURCE_NONE, new LinkedHashMap<String, List<String>>(),
                    new LinkedHashMap<String, String>()), null);
        }
        try {
            JSONObject o = new JSONObject(json);
            boolean enabled = o.optBoolean("enabled", true);
            int minLen = Math.max(1, o.optInt("minLen", 2));
            int maxLen = Math.max(minLen, o.optInt("maxLen", 60));
            long dedupMs = Math.max(200L, o.optLong("dedupMs", 1200L));
            List<Rule> rules = new ArrayList<>();
            JSONArray arr = o.optJSONArray("rules");
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject r = arr.optJSONObject(i);
                    if (r == null) continue;
                    JSONObject payload = r.optJSONObject("payload");
                    JSONObject lf = r.optJSONObject("localForward");
                    rules.add(new Rule(
                            r.optString("phrase", ""),
                            r.optString("service", ""),
                            r.optString("entityId", ""),
                            payload == null ? new JSONObject() : payload,
                            lf,
                            r.optBoolean("enabled", true)));
                }
            }
            Map<String, List<String>> aliases = readAliases(o);
            Map<String, String> defaults = readDefaults(o);
            Log.v("语音口令表已载入 source=" + source + " rules=" + rules.size()
                    + " aliases=" + aliases.size() + " defaults=" + defaults.size());
            return new Snapshot(new Config(enabled, minLen, maxLen, dedupMs, rules, source,
                    aliases, defaults), json);
        } catch (Throwable t) {
            Log.w("语音口令表解析失败: " + t);
            return new Snapshot(new Config(false, 2, 60, 1200L, new ArrayList<Rule>(), source,
                    new LinkedHashMap<String, List<String>>(),
                    new LinkedHashMap<String, String>()), json);
        }
    }

    /** 只读取当前别名表（供设备编辑页做冲突检测用，不触发写镜像）。 */
    public static Map<String, List<String>> aliases(Context ctx) {
        return read(ctx).aliases;
    }

    /** 只读取当前默认指令表（供设备编辑页显示/编辑本设备那几条，不触发写镜像）。 */
    public static Map<String, String> defaults(Context ctx) {
        return read(ctx).defaults;
    }

    /** 解析顶层 aliases：{"除醛仪": ["除全仪","空气净化器"], ...}，兼容数组与单个字符串。 */
    private static Map<String, List<String>> readAliases(JSONObject o) {
        Map<String, List<String>> out = new LinkedHashMap<String, List<String>>();
        JSONObject a = o.optJSONObject("aliases");
        if (a == null) return out;
        java.util.Iterator<String> keys = a.keys();
        while (keys.hasNext()) {
            String k = keys.next();
            if (k == null || k.trim().isEmpty()) continue;
            List<String> vals = new ArrayList<String>();
            Object v = a.opt(k);
            if (v instanceof JSONArray) {
                JSONArray arr = (JSONArray) v;
                for (int i = 0; i < arr.length(); i++) {
                    String s = arr.optString(i, "").trim();
                    if (!s.isEmpty()) vals.add(s);
                }
            } else if (v != null) {
                String s = String.valueOf(v).trim();
                if (!s.isEmpty()) vals.add(s);
            }
            out.put(k.trim(), vals);
        }
        return out;
    }

    /** 解析顶层 defaults：{"打开除醛仪": "除醛仪智能模式", ...}。 */
    private static Map<String, String> readDefaults(JSONObject o) {
        Map<String, String> out = new LinkedHashMap<String, String>();
        JSONObject d = o.optJSONObject("defaults");
        if (d == null) return out;
        java.util.Iterator<String> keys = d.keys();
        while (keys.hasNext()) {
            String k = keys.next();
            String v = d.optString(k, "").trim();
            if (k != null && !k.trim().isEmpty() && !v.isEmpty()) out.put(k.trim(), v);
        }
        return out;
    }

    /**
     * 保存默认指令映射（喊的口令 -> 实际执行的口令），不动 rules / aliases。
     */
    public static boolean saveDefaults(Context ctx, Map<String, String> defaults) {
        String json = null;
        String root = ConfigChannel.rootFile(FILE_VOICE);
        if (root != null) json = root;
        if (json == null) json = ConfigChannel.providerGet(ctx, CALL_GET_VOICE, null);
        if (json == null) json = ConfigChannel.mirrorRead(ctx, MIRROR_VOICE);
        try {
            JSONObject o = new JSONObject(json == null ? "{}" : json);
            JSONObject d = new JSONObject();
            for (Map.Entry<String, String> e : defaults.entrySet()) {
                if (e.getKey() == null || e.getKey().trim().isEmpty()) continue;
                if (e.getValue() == null || e.getValue().trim().isEmpty()) continue;
                d.put(e.getKey().trim(), e.getValue().trim());
            }
            if (d.length() > 0) o.put("defaults", d);
            else o.remove("defaults");
            boolean ok = write(ctx, o.toString());
            if (ok) {
                ConfigChannel.writeRootFile(FILE_VOICE, o.toString());
                notifyChanged(ctx);
            }
            return ok;
        } catch (Throwable t) {
            Log.w("保存默认指令失败: " + t);
            return false;
        }
    }

    /**
     * 在当前 voice.json 里更新 aliases 字段并写回（保留 rules 及其它字段原样）。
     * 界面里改别名走这里，不动口令表本身。
     */
    public static boolean saveAliases(Context ctx, Map<String, List<String>> aliases) {
        String json = null;
        String root = ConfigChannel.rootFile(FILE_VOICE);
        if (root != null) json = root;
        if (json == null) json = ConfigChannel.providerGet(ctx, CALL_GET_VOICE, null);
        if (json == null) json = ConfigChannel.mirrorRead(ctx, MIRROR_VOICE);
        try {
            JSONObject o = new JSONObject(json == null ? "{}" : json);
            JSONObject a = new JSONObject();
            for (Map.Entry<String, List<String>> e : aliases.entrySet()) {
                if (e.getKey() == null || e.getKey().trim().isEmpty()) continue;
                if (e.getValue() == null || e.getValue().isEmpty()) continue;
                JSONArray arr = new JSONArray();
                for (String s : e.getValue()) if (s != null && !s.trim().isEmpty()) arr.put(s.trim());
                if (arr.length() > 0) a.put(e.getKey().trim(), arr);
            }
            // 没有别名时移除字段而不是留个空 {}，避免脏数据
            if (a.length() > 0) o.put("aliases", a);
            else o.remove("aliases");
            boolean ok = write(ctx, o.toString());
            if (ok) {
                ConfigChannel.writeRootFile(FILE_VOICE, o.toString()); // root 优先级最高，同步更新
                notifyChanged(ctx);
            }
            return ok;
        } catch (Throwable t) {
            Log.w("保存别名失败: " + t);
            return false;
        }
    }

    /**
     * v555：清理失效口令。
     *
     * <p>规则分两种坏法：本地转发指向已删除设备，但 HA 目标还在 —— 只摘掉 localForward，
     * 保留 HA 指令；既没有 HA 目标、又没有本地转发 —— 整条删掉。
     *
     * @param dryRun true 只统计不落盘
     * @return 修掉的条数（摘转发和删整条都算一条）
     */
    public static int cleanDead(Context ctx, Set<String> liveDids, boolean dryRun) {
        if (ctx == null || liveDids == null) return 0;
        String raw = currentRaw(ctx);
        if (raw == null || raw.trim().isEmpty()) return 0;
        try {
            JSONObject root = new JSONObject(raw);
            JSONArray rules = root.optJSONArray("rules");
            if (rules == null) return 0;
            JSONArray kept = new JSONArray();
            int fixed = 0;
            for (int i = 0; i < rules.length(); i++) {
                JSONObject r = rules.optJSONObject(i);
                if (r == null) continue;
                String service = r.optString("service", "").trim();
                String entity = r.optString("entityId", "").trim();
                boolean hasHa = !service.isEmpty() && !entity.isEmpty();
                JSONObject lf = r.optJSONObject("localForward");
                String lfDid = lf == null ? "" : lf.optString("did", "").trim();
                boolean lfDead = !lfDid.isEmpty() && !liveDids.contains(lfDid);
                boolean noTarget = !hasHa && lfDid.isEmpty();
                if (noTarget) {
                    fixed++;
                    continue;
                }
                if (lfDead) {
                    fixed++;
                    if (!hasHa) continue;
                    r.remove("localForward");
                }
                kept.put(r);
            }
            if (fixed == 0 || dryRun) return fixed;
            root.put("rules", kept);
            if (write(ctx, root.toString())) {
                notifyChanged(ctx);
                return fixed;
            }
        } catch (Throwable t) {
            Log.w("清理失效语音口令失败: " + t);
        }
        return 0;
    }

    /**
     * 删除一台假设备时，顺手清掉 voice.json 里跟它绑定的内容：
     * ① 指向该 did 的本地米家转发口令（localForward.did）；
     * ② 以该设备名为键的别名组。
     * HA 规则（service+entityId）不按设备记 did，无法可靠归属，保留不动。
     * 返回是否发生了写回。
     */
    public static boolean removeForDevice(Context ctx, String did, String deviceName) {
        if (ctx == null) return false;
        String json = null;
        String root = ConfigChannel.rootFile(FILE_VOICE);
        if (root != null) json = root;
        if (json == null) json = ConfigChannel.providerGet(ctx, CALL_GET_VOICE, null);
        if (json == null) json = ConfigChannel.mirrorRead(ctx, MIRROR_VOICE);
        if (json == null) return false;
        try {
            JSONObject o = new JSONObject(json);
            boolean changed = false;

            // ① localForward.did 指向这台设备的口令
            JSONArray rules = o.optJSONArray("rules");
            if (rules != null && did != null && !did.trim().isEmpty()) {
                JSONArray kept = new JSONArray();
                for (int i = 0; i < rules.length(); i++) {
                    Object item = rules.opt(i);
                    JSONObject r = item instanceof JSONObject ? (JSONObject) item : null;
                    JSONObject lf = r == null ? null : r.optJSONObject("localForward");
                    String lfDid = lf == null ? null : lf.optString("did", "");
                    if (did.trim().equals(lfDid)) {
                        changed = true;   // 丢弃这条
                    } else {
                        kept.put(item);
                    }
                }
                if (changed) o.put("rules", kept);
            }

            // ② 别名表里以设备名为键的组
            if (deviceName != null && !deviceName.trim().isEmpty()) {
                JSONObject aliases = o.optJSONObject("aliases");
                if (aliases != null && aliases.has(deviceName.trim())) {
                    aliases.remove(deviceName.trim());
                    changed = true;
                    if (aliases.length() == 0) o.remove("aliases");
                    else o.put("aliases", aliases);
                }
            }

            if (!changed) return false;
            boolean ok = write(ctx, o.toString());
            if (ok) {
                ConfigChannel.writeRootFile(FILE_VOICE, o.toString());
                notifyChanged(ctx);
            }
            return ok;
        } catch (Throwable t) {
            Log.w("删除设备清理语音配置失败: " + t);
            return false;
        }
    }

    /**
     * v559：设备改名后，把这台设备自己的口令里的旧名一起换掉。
     *
     * <p>口令（rules.phrase）是用户喊出来的整句，比如「打开次卧空调」；它既不是别名也不是
     * 默认指令，所以改设备名时不会被 {@code commitAliases}/{@code commitDefaults} 带走。
     * 结果就是设备改叫「书房空调」以后，喊新名字不认、喊旧名字才动 —— 只能去语音页一条条
     * 手改。这里按 localForward.did 认出属于这台设备的口令，把句中的旧名替换成新名。</p>
     *
     * @return 被改写的口令条数（0 表示没有需要同步的）
     */
    public static int renameDevicePhrases(Context ctx, String did, String oldName, String newName) {
        if (ctx == null) return 0;
        String from = oldName == null ? "" : oldName.trim();
        String to = newName == null ? "" : newName.trim();
        if (from.isEmpty() || to.isEmpty() || from.equals(to)) return 0;
        if (did == null || did.trim().isEmpty()) return 0;   // 没有 did 就认不出归属，宁可不改
        String json = ConfigChannel.rootFile(FILE_VOICE);
        if (json == null) json = ConfigChannel.providerGet(ctx, CALL_GET_VOICE, null);
        if (json == null) json = ConfigChannel.mirrorRead(ctx, MIRROR_VOICE);
        if (json == null) return 0;
        try {
            JSONObject o = new JSONObject(json);
            JSONArray rules = o.optJSONArray("rules");
            if (rules == null || rules.length() == 0) return 0;
            int fixed = 0;
            for (int i = 0; i < rules.length(); i++) {
                JSONObject r = rules.optJSONObject(i);
                if (r == null) continue;
                JSONObject lf = r.optJSONObject("localForward");
                String lfDid = lf == null ? "" : lf.optString("did", "").trim();
                if (!did.trim().equals(lfDid)) continue;
                String phrase = r.optString("phrase", "");
                if (phrase.isEmpty() || !phrase.contains(from)) continue;
                r.put("phrase", phrase.replace(from, to));
                fixed++;
            }
            if (fixed == 0) return 0;
            String out = o.toString();
            if (!write(ctx, out)) return 0;
            ConfigChannel.writeRootFile(FILE_VOICE, out);
            notifyChanged(ctx);
            return fixed;
        } catch (Throwable t) {
            Log.w("改名同步语音口令失败: " + t);
            return 0;
        }
    }

    /**
     * 写口令表。三条读路径（root 文件 / Provider / 镜像）优先级是 root > Provider > 镜像，
     * 所以只写 Provider 会出现「写新读旧」：小爱进程把旧表固化到 root 之后，
     * 界面再生成 / 导入 / 改别名，下次读回来还是那张老表。
     * 这里写完统一同步另外两处，保证界面看到的就是真正生效的那份。
     */
    public static boolean write(Context ctx, String json) {
        // v531：写之前留一份「上一张表」，给界面上的「撤销上一次改动」用。
        // 以前只有导入前的备份，改单条口令 / 删一条 / 切开关都是直接覆盖，撤不回来。
        String prev = currentRaw(ctx);
        if (prev != null && !prev.equals(json)) saveUndo(ctx, prev);
        return writeRaw(ctx, json);
    }

    /**
     * 撤销上一次对整表的写入（改单条、删一条、导入、回退都算）。
     * 只留一步：撤销之后快照即清空，避免来回弹。
     */
    public static boolean undoLast(Context ctx) {
        JSONObject snap = undoSnapshot(ctx);
        if (snap == null) return false;
        String prev = snap.optString("json", "");
        if (prev.isEmpty()) return false;
        if (!writeRaw(ctx, prev)) return false;
        clearUndo(ctx);
        notifyChanged(ctx);
        return true;
    }

    public static boolean hasUndo(Context ctx) {
        return undoSnapshot(ctx) != null;
    }

    /** 上一次改动的时间戳（0 = 没有可撤销的）。*/
    public static long undoStamp(Context ctx) {
        JSONObject o = undoSnapshot(ctx);
        return o == null ? 0L : o.optLong("ts", 0L);
    }

    /** 失败也吞掉：撤销只是便利功能，不能因为它把写表拖坏。*/
    private static void saveUndo(Context ctx, String json) {
        try {
            JSONObject o = new JSONObject();
            o.put("ts", System.currentTimeMillis());
            o.put("json", json);
            ConfigChannel.mirrorWrite(ctx, MIRROR_VOICE_UNDO, o.toString());
        } catch (Throwable t) {
            Log.v("留撤销快照失败: " + t);
        }
    }

    private static void clearUndo(Context ctx) {
        try {
            ConfigChannel.mirrorWrite(ctx, MIRROR_VOICE_UNDO, "{}");
        } catch (Throwable t) {
            Log.v("清撤销快照失败: " + t);
        }
    }

    private static JSONObject undoSnapshot(Context ctx) {
        try {
            String s = ConfigChannel.mirrorRead(ctx, MIRROR_VOICE_UNDO);
            if (s == null || s.isEmpty()) return null;
            JSONObject o = new JSONObject(s);
            return o.optString("json", "").isEmpty() ? null : o;
        } catch (Throwable t) {
            return null;
        }
    }

    /** 按 read() 的优先级取当前生效那份原始 JSON，用来当撤销快照。*/
    private static String currentRaw(Context ctx) {
        String root = ConfigChannel.rootFile(FILE_VOICE);
        if (root != null && !root.isEmpty()) return root;
        String p = ConfigChannel.providerGet(ctx, CALL_GET_VOICE, null);
        if (p != null && !p.isEmpty()) return p;
        String m = ConfigChannel.mirrorRead(ctx, MIRROR_VOICE);
        return (m == null || m.isEmpty()) ? null : m;
    }

    /** v549：给「删除设备」撤销用的原始快照（按 read 的优先级取当前生效那份）。*/
    public static String rawSnapshot(Context ctx) {
        return currentRaw(ctx);
    }

    /**
     * v573：口令表原文的唯一入口 —— 「root 文件 → Provider → 镜像」这套三跳读法
     * 以前在三处各写了一遍（{@link #readSnapshot}、语音页、体检的诊断包），
     * 谁改一处就漏一处。现在都走这里。
     *
     * @return 生效那份的原文；三路都空时返回 null
     */
    public static String rawOrDefault(Context ctx) {
        return currentRaw(ctx);
    }

    /** v549：把快照原样写回（含口令、别名、默认指令），并通知小爱侧重读。*/
    public static boolean restoreRaw(Context ctx, String json) {
        if (json == null || json.isEmpty()) return false;
        boolean ok = writeRaw(ctx, json);
        if (ok) notifyChanged(ctx);
        return ok;
    }

    /**
     * 写表代数：每次落盘成功自增。
     *
     * <p>v572：界面侧的口令表缓存靠它判断「手里这份是不是已经被自己写旧了」，
     * 省掉每个写点手动失效缓存（漏一个就会显示旧表）。</p>
     */
    private static final java.util.concurrent.atomic.AtomicLong sWriteGen =
            new java.util.concurrent.atomic.AtomicLong(0L);

    /** 当前写表代数；变了就说明表被写过。*/
    public static long writeGen() {
        return sWriteGen.get();
    }

    /** 真正落盘：Provider + root 文件 + 本进程镜像三处同步，和 write() 原来那套一致。*/
    private static boolean writeRaw(Context ctx, String json) {
        boolean ok = ConfigChannel.providerPut(ctx, CALL_PUT_VOICE, null, json);
        if (!ok || json == null) return ok;
        sWriteGen.incrementAndGet();
        try {
            ConfigChannel.writeRootFile(FILE_VOICE, json);
        } catch (Throwable t) {
            Log.v("口令表同步到 root 文件失败（界面进程通常无权限，可忽略）: " + t);
        }
        if (ctx != null) {
            try {
                ConfigChannel.mirrorWrite(ctx, MIRROR_VOICE, json);
            } catch (Throwable t) {
                Log.w("口令表写进程镜像失败: " + t);
            }
        }
        return true;
    }

    public static void notifyChanged(Context ctx) {
        if (ctx == null) return;
        try {
            ctx.getContentResolver().notifyChange(ConfigChannel.uri(PATH_VOICE), null);
        } catch (Throwable ignored) {
        }
    }
}

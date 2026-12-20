/*
 * Author: WorkBuddy
 * Last Modified At: 2026-12-01 13:30:00 +08:00
 */
package com.mijia.devicesim.ui;

import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;

import com.mijia.devicesim.BuildConfig;
import com.mijia.devicesim.bridge.ForwardBridge;
import com.mijia.devicesim.bridge.HaBridge;
import com.mijia.devicesim.bridge.HaRuleProbe;
import com.mijia.devicesim.core.CallLog;
import com.mijia.devicesim.core.ConfigChannel;
import com.mijia.devicesim.core.ConfigRepository;
import com.mijia.devicesim.core.Consts;
import com.mijia.devicesim.core.HaMapRefs;
import com.mijia.devicesim.core.HookReport;
import com.mijia.devicesim.core.Log;
import com.mijia.devicesim.core.MijiaCompat;
import com.mijia.devicesim.core.MiotSpec;
import com.mijia.devicesim.core.ProcessRestarter;
import com.mijia.devicesim.core.SimConfig;
import com.mijia.devicesim.core.SimDevice;
import com.mijia.devicesim.core.SpecRepository;
import com.mijia.devicesim.voice.AliasUtil;
import com.mijia.devicesim.voice.VoiceRuleStore;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 一键体检：把这几天反复踩过的坑固化成可自动跑的检查项。
 *
 * <p>设计原则：只读、不写配置、不联网（HA 那项由界面在后台线程单独测完传进来）。
 * 每条给「人话结论 + 怎么修」，红色项点一下能跳到对应设置页。
 */
public final class HealthCheck {

    private HealthCheck() {
    }

    public static final int OK = 0;
    public static final int WARN = 1;
    public static final int FAIL = 2;

    public static final class Check {
        public final int level;
        public final String title;
        public final String detail;
        /** 点击后要做的动作：ha / forward:<did> / voice / debug / restart，null = 不可点。*/
        public final String action;

        Check(int level, String title, String detail, String action) {
            this.level = level;
            this.title = title;
            this.detail = detail;
            this.action = action;
        }
    }

    /** 一次体检的完整结果：检查项 + 顺带算出的 did 漂移，给诊断包共用。*/
    public static final class Result {
        public final List<Check> checks = new ArrayList<Check>();
        public final List<Drift> drifts = new ArrayList<Drift>();
        public int okCount() {
            int n = 0;
            for (Check c : checks) if (c.level == OK) n++;
            return n;
        }
        public int warnCount() {
            int n = 0;
            for (Check c : checks) if (c.level == WARN) n++;
            return n;
        }
        public int failCount() {
            int n = 0;
            for (Check c : checks) if (c.level == FAIL) n++;
            return n;
        }
    }

    /** 跑全量检查。HA 连接单独在后台测，结果通过 haResult 传进来（null = 未启用/未测）。*/
    public static Result run(Context ctx, SimConfig cfg, HaBridge.TestResult haResult) {
        return run(ctx, cfg, haResult, null);
    }

    /**
     * v478：带 root 探测结果的版本。rootCheck 为 null 表示本次没测（诊断包等旧调用点）；
     * 传了就在末尾补一条「root 授权」——导入配置失败后不再弹 root 原因，这里给它一个常驻入口。
     */
    public static Result run(Context ctx, SimConfig cfg, HaBridge.TestResult haResult,
                             ProcessRestarter.Result rootCheck) {
        return run(ctx, cfg, haResult, rootCheck, null);
    }

    /**
     * v532：多传一份 HA 实体 ID 集合，用来核对 haMap 指向的实体在 HA 里是否还在。
     * haEntityIds 为 null（诊断包等旧调用点）就跳过这一项，不占一行。
     */
    public static Result run(Context ctx, SimConfig cfg, HaBridge.TestResult haResult,
                             ProcessRestarter.Result rootCheck, Set<String> haEntityIds) {
        Result r = new Result();
        if (cfg == null) cfg = ConfigRepository.current();

        // ① 模块是否真的在跑：以米家进程报告为准。
        // v343：不再拿自挂探针（moduleActive / 勾选自身）当依据——LSPosed 模块不能勾选
        // 自身作用域，那个探针恒为 false，勾选自身对注入/语音毫无作用。真正生效看
        // 米家进程有没有载入模块（host），语音那路单独在下面按流水显示。
        boolean self = UiBackend.moduleActive();
        boolean host = UiBackend.hostInjected(ctx);
        if (self || host) {
            r.checks.add(new Check(OK, "模块已生效",
                    "米家进程" + (host ? "已载入模块，配置/注入可用" : "暂无报告，到「更多」点「重启作用域」后更新；小爱语音独立按流水判定"),
                    null));
        } else {
            r.checks.add(new Check(FAIL, "模块未生效",
                    "LSPosed 里启用本模块、勾选要接管的作用域（米家 / 小爱 / 万能遥控），然后在底部「更多」点「重启作用域」。", "restart"));
        }

        // ② Provider：读写配置的总通道
        boolean provider = UiBackend.providerAlive(ctx);
        r.checks.add(new Check(provider ? OK : FAIL, "配置通道",
                provider ? "Provider 可达，改完配置能立刻生效。"
                        : "Provider 不可达：配置写不进、米家也读不到。检查模块是否完整启用。", null));

        // ③ 配置是否导入 + 有没有启用中的假设备
        int enabled = cfg.enabledDevices().size();
        if (ConfigRepository.loaded() && enabled > 0) {
            String src = ConfigRepository.source();
            r.checks.add(new Check(OK, "设备清单",
                    "已读到 " + cfg.size() + " 台（启用 " + enabled + " 台），来源：" + sourceName(src), null));
        } else if (enabled == 0) {
            r.checks.add(new Check(WARN, "没有启用中的假设备",
                    "清单里 " + cfg.size() + " 台但都没启用，或型号没填。到设备编辑页检查。", null));
        } else {
            r.checks.add(new Check(FAIL, "配置没读到",
                    "打开一次模块界面，或到安全中心给本模块开自启动。", null));
        }

        // ④ HA 连接（界面已异步测好传进来）
        if (haResult == null) {
            r.checks.add(new Check(WARN, "HA 未配置或未开启",
                    "小爱语音走本地米家路线不受影响；要发 HA 需填地址与令牌。", "ha"));
        } else if (haResult.ok) {
            r.checks.add(new Check(OK, "HA 连接", Ui.maskIp(haResult.detail), "ha"));
        } else {
            r.checks.add(new Check(haResult.code == 401 || haResult.code == 403 ? FAIL : WARN,
                    "HA 连接失败", Ui.maskIp(haResult.detail), "ha"));
        }

        // v638：删掉「HA 同步流水」这一项。它读的是米家进程写的健康条目，
        // 从没跑过同步时永远显示「未知」，用户跑过同步也照样未知 —— 一根只会
        // 输出黄字的行，信息量为零；HA 到底通不通已经由上面「HA 连接」直测给出。
        // ④.5 HA 映射校验（v532）：haMap 引用的实体在 HA 侧是否还在。
        // 只测「地址通不通、令牌对不对」不够——实体改名/删除/手抄错一个字母时，
        // 米家侧的操作会被静默丢弃：面板照常响应、HA 一动不动，旧体检却是绿灯。
        if (haResult != null && haResult.ok && haEntityIds != null && !haEntityIds.isEmpty()) {
            r.checks.add(haMapCheck(cfg, haEntityIds));
        }

        // ④.6 映射结构自查（v537）：不需要联网，本地就能看「缺 entity/prop、prop 重复」
        Check structure = haMapStructureCheck(cfg);
        if (structure != null) r.checks.add(structure);

        // ④.7 映射属性是否还在当前型号的 spec 里（v559）：批量改型号后旧 prop 会留在原地
        Check propSpec = haMapSpecCheck(ctx, cfg);
        if (propSpec != null) r.checks.add(propSpec);

        // ⑤ 转发目标 did 是否还在真设备清单里；顺带算出可一键迁移的漂移
        r.drifts.addAll(findDrifts(ctx, cfg));
        Set<String> realDids = realDids(ctx);
        List<SimDevice> fwd = new ArrayList<SimDevice>();
        for (SimDevice d : cfg.devices) if (d.enabled && ForwardBridge.enabled(d)) fwd.add(d);
        if (fwd.isEmpty()) {
            r.checks.add(new Check(OK, "真设备转发", "当前没有配置转发目标，无需检查。", null));
        } else {
            int missing = 0;
            StringBuilder bad = new StringBuilder();
            for (SimDevice d : fwd) {
                String did = d.extra.get(ForwardBridge.K_FORWARD_DID).trim();
                if (!realDids.contains(did)) {
                    missing++;
                    if (bad.length() < 160) bad.append(d.name.isEmpty() ? d.did : d.name).append(" → ").append(did).append("；");
                }
            }
            if (!realDids.isEmpty() && missing > 0) {
                String fix = r.drifts.isEmpty() ? "到编辑页重新选真设备。"
                        : "检测到 " + r.drifts.size() + " 台疑似 did 漂移，可在下方一键迁移。";
                r.checks.add(new Check(FAIL, "转发目标失联 " + missing + " 台",
                        bad + " " + fix, "forward:" + fwd.get(0).did));
            } else if (realDids.isEmpty()) {
                r.checks.add(new Check(WARN, "真设备清单为空",
                        "没拉到真设备清单，无法核对转发目标。进一次米家首页再回来。", null));
            } else {
                r.checks.add(new Check(OK, "真设备转发", fwd.size() + " 台转发目标都在真设备清单里。", null));
            }
        }

        // ⑥ 别名冲突：全表两两检查，找出撞名/撞别名的组
        Map<String, List<String>> aliases;
        try {
            aliases = VoiceRuleStore.aliases(ctx);
        } catch (Throwable t) {
            aliases = new HashMap<String, List<String>>();
        }
        int conflicts = 0;
        StringBuilder cb = new StringBuilder();
        Set<String> seenAlias = new HashSet<String>();
        for (Map.Entry<String, List<String>> e : aliases.entrySet()) {
            String canon = e.getKey();
            List<AliasUtil.Conflict> conflictsHere = AliasUtil.findConflicts(cfg.devices, null, canon,
                    e.getValue() == null ? new ArrayList<String>() : e.getValue(), aliases);
            for (AliasUtil.Conflict c : conflictsHere) {
                if ("本机同名".equals(c.kind)) continue; // 提示级，不算硬冲突
                String k = c.alias + "|" + c.withDevice;
                if (seenAlias.add(k)) {
                    conflicts++;
                    if (cb.length() < 160) cb.append(c.detail).append("；");
                }
            }
        }
        if (conflicts > 0) {
            r.checks.add(new Check(WARN, "别名冲突 " + conflicts + " 处",
                    cb + " 喊的时候可能指向错的设备。", "voice"));
        } else {
            r.checks.add(new Check(OK, "别名检查", "没有发现撞名/撞别名的别名。", "voice"));
        }

        // ⑦ 转发映射格式：toAction 必须是 siid:aiid，toProperty 必须是 siid:piid
        List<String> mapIssues = validateAllForwardMaps(ctx, cfg);
        if (mapIssues.isEmpty()) {
            r.checks.add(new Check(OK, "动作映射格式", "forwardMap 里的编号格式都正确。", null));
        } else {
            StringBuilder mb = new StringBuilder();
            for (String s : mapIssues) {
                if (mb.length() >= 160) break;
                mb.append(s).append("；");
            }
            r.checks.add(new Check(WARN, "动作映射有 " + mapIssues.size() + " 处可疑", mb.toString(), null));
        }

        // ⑧ 钩子报告里有没有 FAIL（黄色 SKIP 是版本自适应正常现象，不算病）
        JSONObject report = UiBackend.hostReport(ctx);
        if (report == null) {
            r.checks.add(new Check(WARN, "钩子报告", "米家还没上报。去「更多」点「重启作用域」后回米家里点开一台假设备，再回来体检。", "debug"));
        } else {
            int fails = 0;
            JSONArray rows = report.optJSONArray("rows");
            if (rows != null) {
                for (int i = 0; i < rows.length(); i++) {
                    JSONObject row = rows.optJSONObject(i);
                    if (row != null && HookReport.FAIL.equals(row.optString("status"))) fails++;
                }
            }
            r.checks.add(new Check(fails == 0 ? OK : WARN, "钩子命中",
                    fails == 0 ? "没有失败的钩子点。" : "有 " + fails + " 个钩子点失败，去实时调试看是哪一组。", "debug"));
        }

        // ⑧c 首页卡片大小（v633）：档位存模块配置、米家侧靠 card-size 组钩子回值。
        //    这里只说「设成几台 + 钩子挂没挂上」，具体渲染效果得真机看。
        if (cfg != null && cfg.devices != null && !cfg.devices.isEmpty()) {
            int big = 0;
            int small = 0;
            int mid = 0;
            for (com.mijia.devicesim.core.SimDevice d : cfg.devices) {
                if (d.cardSize == 2) big++;
                else if (d.cardSize == 1) small++;
                else mid++;
            }
            String hookLine = cardSizeHookLine(report);
            if (big + small == 0) {
                r.checks.add(new Check(OK, "首页卡片大小：全中卡片",
                        "设备编辑页「首页卡片大小」可选大/中/小；" + hookLine, null));
            } else {
                r.checks.add(new Check(OK,
                        "首页卡片大小 " + big + " 大 / " + small + " 小 / " + mid + " 中",
                        hookLine + "改完要让米家重建首页：最近任务里划掉米家再打开，或长按该设备重选一次档位。", null));
            }
        }

        // ⑧d 真实设备换图标（v660）：原来这两组只上报「挂载结果」，挂上了却没命中时体检页仍是绿的。
        //    这里按「挂没挂 → 有没有真命中」两级说，图标改了不生效时能直接分清是哪一段断了。
        if (cfg != null && cfg.realIcons != null && !cfg.realIcons.isEmpty()) {
            String iconLine = iconHookLine(report);
            r.checks.add(new Check(OK, "真实设备换图标 " + cfg.realIcons.size() + " 台", iconLine, "debug"));
        }

        // ⑧b 米家版本适配：601 这一档模块已改在房间分组拼装处补写模拟设备，但还没真机验证，
        //    所以显示成「实验性接管 + 怎么反馈」，而不是之前那句「接不上」。
        try {
            String mijiaVer = ctx.getPackageManager()
                    .getPackageInfo(Consts.TARGET_PACKAGE, 0).versionName;
            String note = MijiaCompat.sceneEditorNote(mijiaVer);
            if (MijiaCompat.sceneEditorExperimental(mijiaVer)) {
                r.checks.add(new Check(WARN, "场景编辑：实验性接管（未真机验证）", note, "debug"));
            } else if (note != null) {
                r.checks.add(new Check(WARN, "场景编辑：当前米家版本接不上", note, null));
            } else {
                r.checks.add(new Check(OK, "米家版本适配",
                        "米家 " + mijiaVer + "，场景/自动化编辑可正常接管。", null));
            }
        } catch (PackageManager.NameNotFoundException ignored) {
            // 没装米家就不用提这一项，别凭空多一条黄
        }

        // ⑨ 语音口令：和语音页状态卡用同一套口径（VoiceHealth），两页不再各算各的。
        //    v573：原来这里自己数一遍「指向已删设备 / 既无 HA 也无本地转发」，不看 enabled，
        //    也不认识「指向已停用设备的休眠口令」；语音页又是另一套，于是同一张表两边数字不同。
        try {
            String voiceRaw = com.mijia.devicesim.voice.VoiceRuleStore.rawOrDefault(ctx);
            com.mijia.devicesim.voice.VoiceHealth.Report vh =
                    com.mijia.devicesim.voice.VoiceHealth.check(cfg.devices, voiceRaw, cfg.updatedAt);
            int cleanable = vh.cleanable();
            if (cleanable > 0) {
                StringBuilder vb = new StringBuilder();
                if (vh.orphanDeleted > 0) vb.append(vh.orphanDeleted).append(" 条指向已删除的设备");
                if (vh.dangling > 0) {
                    if (vb.length() > 0) vb.append("；");
                    vb.append(vh.dangling).append(" 条既没有 HA 目标也没有本地转发");
                }
                r.checks.add(new Check(WARN, "语音口令 " + cleanable + " 条失效",
                        vb + "，这些口令喊了不会有动作；点下面「清理」一次摘掉，或在语音页逐条删。",
                        "voice"));
            } else if (vh.ruleCount > 0) {
                r.checks.add(new Check(OK, "语音口令", vh.ruleCount + " 条口令都指向现有设备。", "voice"));
            }
            if (vh.missing > 0) {
                r.checks.add(new Check(WARN, "语音口令缺 " + vh.missing + " 台设备",
                        "有 " + vh.missing + " 台启用设备没有口令，喊它不会有反应；到语音页「一键补齐缺失口令」。",
                        "voice"));
            }
        } catch (Throwable t) {
            Log.w("语音口令体检失败: " + t);
        }

        // ⑩ 型号库是不是落后：读启动时静默检查记下的时间戳，体检本身不联网。
        try {
            long remote = com.mijia.devicesim.core.CatalogUpdater.knownRemoteTs(ctx);
            com.mijia.devicesim.core.DeviceCatalog cur
                    = com.mijia.devicesim.core.DeviceCatalog.cached();
            long local = cur == null ? 0L : cur.stamp();
            int models = cur == null ? 0 : cur.size();
            if (remote > 0 && local > 0 && remote > local) {
                long days = (remote - local) / 86400L;
                if (days <= 0) days = 1;
                r.checks.add(new Check(WARN, "型号库落后 " + days + " 天",
                        "本机 " + models + " 个型号，仓库里有更新的目录；到型号库页「从仓库更新型号库」即可。",
                        null));
            } else if (remote > 0) {
                r.checks.add(new Check(OK, "型号库", models + " 个型号，已经是仓库最新。", null));
            } else if (local > 0) {
                r.checks.add(new Check(OK, "型号库", models + " 个型号（还没查过仓库，离线也能用）。", null));
            }
        } catch (Throwable t) {
            Log.w("型号库体检失败: " + t);
        }

        // ⑩.5 v533：启用设备的型号是不是还在型号库里。
        // 换源、回滚、仓库下架型号之后，设备取不到 spec，面板会空白；原来只有设备自己的
        // 状态串提一句「无 spec（面板可能空白，需先导入）」，体检这边始终是绿的。
        try {
            int checked = 0;
            int missing = 0;
            StringBuilder bad = new StringBuilder();
            for (SimDevice d : cfg.enabledDevices()) {
                String model = d.model == null ? "" : d.model.trim();
                if (model.isEmpty()) continue;
                checked++;
                boolean absent;
                try {
                    absent = com.mijia.devicesim.core.SpecRepository.forModel(ctx, model) == null;
                } catch (Throwable t) {
                    absent = false;      // 读失败不能当「库里没有」，否则满屏假警告
                }
                if (!absent) continue;
                missing++;
                if (bad.length() < 160) {
                    bad.append(d.name.isEmpty() ? d.did : d.name).append(" → ").append(model).append("；");
                }
            }
            if (missing > 0) {
                r.checks.add(new Check(WARN, "型号在库里找不到 " + missing + " 台",
                        bad + "换源 / 回滚 / 仓库下架型号之后会出现，这类设备面板会是空的。到型号库页搜这个型号，或重新导入 spec。",
                        "library"));
            }
        } catch (Throwable t) {
            Log.w("型号覆盖体检失败: " + t);
        }

        // ⑪ root 授权：重启作用域依赖它，也是导入配置后自动重启的前提。
        // 探测本身会跑一次 su（未授权时会弹系统授权框），只在体检页做，首页不做。
        if (rootCheck != null) {
            if (rootCheck.ok) {
                r.checks.add(new Check(OK, "root 授权",
                        "su 可用，重启作用域能把作用域内进程全部停掉。", null));
            } else {
                r.checks.add(new Check(WARN, "没有 root 权限",
                        rootCheck.message + " 不影响面板控制；只是改作用域、装新版后"
                                + "要手动停止作用域内应用再打开。", null));
            }
        }

        return r;
    }

    private static String sourceName(String src) {
        if (Consts.SOURCE_ROOT.equals(src)) return "root 文件";
        if (Consts.SOURCE_PROVIDER.equals(src)) return "模块配置";
        if (Consts.SOURCE_MIRROR.equals(src)) return "进程镜像";
        return "无";
    }

    /* ---------- ④ did 漂移 ---------- */

    /** 一台真设备的清单条目。*/
    public static final class RealDevice {
        public final String did, name, model, room;
        RealDevice(String did, String name, String model, String room) {
            this.did = did;
            this.name = name;
            this.model = model;
            this.room = room;
        }
    }

    public static List<RealDevice> realDevices(Context ctx) {
        List<RealDevice> out = new ArrayList<RealDevice>();
        String json = ConfigChannel.readRealDevs(ctx);
        if (json == null) return out;
        try {
            JSONArray arr = new JSONArray(json);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String did = o.optString("did", "").trim();
                if (did.isEmpty()) continue;
                out.add(new RealDevice(did, o.optString("name", "").trim(),
                        o.optString("model", "").trim(), o.optString("roomName", "").trim()));
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    /** 编辑页预检用：真设备清单里所有 did。*/
    public static Set<String> realDidsOf(Context ctx) {
        return realDids(ctx);
    }

    private static Set<String> realDids(Context ctx) {
        Set<String> s = new HashSet<String>();
        for (RealDevice d : realDevices(ctx)) s.add(d.did);
        return s;
    }

    /** 疑似 did 漂移：配置里指向的旧 did 不在清单，但按型号+房间能找到唯一一台新设备。*/
    public static final class Drift {
        public final SimDevice fake;
        public final String oldDid;
        public final RealDevice candidate;
        Drift(SimDevice fake, String oldDid, RealDevice candidate) {
            this.fake = fake;
            this.oldDid = oldDid;
            this.candidate = candidate;
        }
        public String title() {
            return (fake.name.isEmpty() ? fake.did : fake.name) + "：" + oldDid + " → " + candidate.did;
        }
        public String sub() {
            return (candidate.name.isEmpty() ? candidate.model : candidate.name)
                    + (candidate.room.isEmpty() ? "" : " · " + candidate.room);
        }
    }
    /**
     * v532：核对 haMap 引用的实体在 HA 里是否存在。
     *
     * <p>只看启用的设备（停用的设备不会下发，报它只会制造噪声）；只认 entity_id 形态的
     * 引用，服务名（climate.set_temperature）不算实体。缺失只报 WARN 不给 FAIL：
     * 有些实体确实是「暂时 unavailable」（HA 那边集成没起来），不代表映射写错。
     */
    static Check haMapCheck(SimConfig cfg, Set<String> haEntityIds) {
        int total = 0;
        int missing = 0;
        String firstDid = null;
        StringBuilder bad = new StringBuilder();
        for (SimDevice d : cfg.enabledDevices()) {
            List<String> refs = HaMapRefs.ofDevice(d);
            if (refs.isEmpty()) continue;
            total += refs.size();
            for (String e : refs) {
                if (haEntityIds.contains(e)) continue;
                missing++;
                if (firstDid == null) firstDid = d.did;
                if (bad.length() < 160) {
                    bad.append(d.name.isEmpty() ? d.did : d.name).append(" → ").append(e).append("；");
                }
            }
        }
        if (total == 0) {
            return new Check(OK, "HA 映射", "没有配置 HA 映射，无需核对。", null);
        }
        // v535：实体允许被多台设备共用（房间温湿度这类天然共享），这里只做附注，不报警
        String sharedNote = "";
        try {
            Map<String, List<String>> owners =
                    com.mijia.devicesim.core.HaEntityOwners.index(cfg.devices, null);
            int shared = 0;
            for (Map.Entry<String, List<String>> e : owners.entrySet()) {
                if (e.getValue() != null && e.getValue().size() >= 2) shared++;
            }
            if (shared > 0) sharedNote = "；其中 " + shared + " 个实体被多台设备共用（允许，动一台会带动另一台）";
        } catch (Throwable ignored) {
        }
        if (missing == 0) {
            return new Check(OK, "HA 映射",
                    total + " 条映射指向的实体都在 HA 里" + sharedNote + "。", null);
        }
        return new Check(WARN, "HA 映射有 " + missing + " 个实体在 HA 里找不到",
                bad + "实体可能被改名/删除，或粘贴时写错。点这一行打开对应设备的映射设置重选。",
                firstDid == null ? null : "device:" + firstDid);
    }


    /**
     * v537：haMap 的结构自查 —— 不需要 HA 在线，也不发任何请求。
     *
     * <p>v536 只在「设备编辑页点保存」时提示结构问题；那意味着得先打开那台设备才发现。
     * 这里扫全部启用设备，把「第几条缺 prop / 缺 entity / prop 重复」一次列出来。
     * 只报 WARN：结构有问题不代表一定不能用（只读规则可以只填 entity），但每一条
     * 运行期都会被静默跳过，症状是「米家面板照常动、HA 一动不动」。
     */
    static Check haMapStructureCheck(SimConfig cfg) {
        if (cfg == null) return null;
        int badCount = 0;
        String firstDid = null;
        StringBuilder bad = new StringBuilder();
        for (SimDevice d : cfg.enabledDevices()) {
            String raw = HaBridge.haMapOf(d).trim();
            if (raw.isEmpty()) continue;
            String name = d.name == null || d.name.isEmpty() ? d.did : d.name;
            JSONArray arr;
            try {
                arr = new JSONArray(raw);
            } catch (Throwable t) {
                badCount++;
                if (firstDid == null) firstDid = d.did;
                if (bad.length() < 200) bad.append(name).append(" → JSON 不是数组；");
                continue;
            }
            List<String> issues = HaRuleProbe.issues(arr);
            if (issues.isEmpty()) continue;
            badCount += issues.size();
            if (firstDid == null) firstDid = d.did;
            if (bad.length() < 200) bad.append(name).append(" → ").append(issues.get(0))
                    .append(issues.size() > 1 ? "（共 " + issues.size() + " 处）；" : "；");
        }
        if (badCount == 0) {
            return new Check(OK, "HA 映射结构",
                    "所有 haMap 都结构完整（entity、prop 齐，没有重复 prop）。", null);
        }
        return new Check(WARN, "HA 映射结构有 " + badCount + " 处问题",
                bad + "这些条目运行期会被跳过：米家面板照常响应、HA 一动不动。"
                        + "点这一行打开对应设备的映射设置改。",
                firstDid == null ? null : "device:" + firstDid);
    }

    /**
     * v559：haMap 里的 prop 在当前型号的 spec 里还存不存在。
     *
     * <p>批量改型号、或者手动把设备换成另一台机器以后，haMap 是原样带过来的：
     * 旧的 2:1 在新型号里可能是完全不同的功能（甚至是只读属性），运行期要么写错东西，
     * 要么被静默跳过 —— 界面上看不出任何异常。这里逐台逐条对 spec 核一遍。</p>
     */
    static Check haMapSpecCheck(Context ctx, SimConfig cfg) {
        if (ctx == null || cfg == null) return null;
        int bad = 0, checked = 0;
        String firstDid = null;
        StringBuilder detail = new StringBuilder();
        for (SimDevice d : cfg.enabledDevices()) {
            String raw = HaBridge.haMapOf(d).trim();
            if (raw.isEmpty()) continue;
            MiotSpec spec = SpecRepository.forModel(ctx, d.model);
            if (spec == null) continue;   // 没 spec 就没法核，交给「型号缺 spec」那条
            JSONArray arr;
            try {
                arr = new JSONArray(raw);
            } catch (Throwable t) {
                continue;   // 结构问题归 haMapStructureCheck
            }
            String name = d.name == null || d.name.isEmpty() ? d.did : d.name;
            int miss = 0;
            String sample = "";
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                String prop = o == null ? "" : o.optString("prop", "").trim();
                if (prop.isEmpty()) continue;
                checked++;
                if (specHasProp(spec, prop)) continue;
                miss++;
                if (sample.isEmpty()) sample = prop;
            }
            if (miss == 0) continue;
            bad += miss;
            if (firstDid == null) firstDid = d.did;
            if (detail.length() < 200) {
                detail.append(name).append("（").append(d.model).append("）→ ")
                        .append(miss).append(" 个属性不在当前型号里");
                if (!sample.isEmpty()) detail.append("，如 ").append(sample);
                detail.append("；");
            }
        }
        if (checked == 0) return null;
        if (bad == 0) {
            return new Check(OK, "HA 映射属性",
                    "已核对的 " + checked + " 条映射，属性在当前型号里都存在。", null);
        }
        return new Check(WARN, "HA 映射属性有 " + bad + " 处对不上",
                detail + "换过型号（批量改型号 / 手动改）以后映射会留在旧属性上："
                        + "米家面板照常响应，HA 那边可能没反应或动错功能。"
                        + "点这一行打开对应设备，按新型号重新生成映射。",
                firstDid == null ? null : "device:" + firstDid);
    }

    public static List<Drift> findDrifts(Context ctx, SimConfig cfg) {
        List<Drift> out = new ArrayList<Drift>();
        List<RealDevice> reals = realDevices(ctx);
        if (reals.isEmpty()) return out;
        Set<String> live = new HashSet<String>();
        for (RealDevice d : reals) live.add(d.did);
        if (cfg == null) return out;
        for (SimDevice d : cfg.devices) {
            if (d.enabled && ForwardBridge.enabled(d)) {
                String old = d.extra.get(ForwardBridge.K_FORWARD_DID).trim();
                if (old.isEmpty() || live.contains(old)) continue;
                RealDevice best = null;
                int bestScore = 0;
                for (RealDevice r : reals) {
                    int score = 0;
                    if (!r.model.isEmpty() && r.model.equals(d.model)) score += 2;
                    if (!r.room.isEmpty() && !d.roomName.isEmpty() && r.room.equals(d.roomName)) score += 1;
                    if (score > bestScore) {
                        bestScore = score;
                        best = r;
                    }
                }
                if (bestScore >= 2) out.add(new Drift(d, old, best));
            }
        }
        return out;
    }

    /** 应用选定的迁移：改 forwardDid 与 forwardMap 里所有 toDid，保存配置。*/
    public static int applyDrifts(Context ctx, SimConfig cfg, List<Drift> picked) {
        if (cfg == null || picked == null || picked.isEmpty()) return 0;
        int n = 0;
        for (Drift d : picked) {
            SimDevice fake = cfg.findByDid(d.fake.did);
            if (fake == null) continue;
            fake.extra.put(ForwardBridge.K_FORWARD_DID, d.candidate.did);
            String raw = fake.extra.get(ForwardBridge.K_FORWARD_MAP);
            if (raw != null && !raw.trim().isEmpty()) {
                try {
                    JSONArray arr = new JSONArray(raw);
                    boolean changed = false;
                    for (int i = 0; i < arr.length(); i++) {
                        JSONObject o = arr.optJSONObject(i);
                        if (o == null) continue;
                        if (d.oldDid.equals(o.optString("toDid", "").trim())) {
                            o.put("toDid", d.candidate.did);
                            changed = true;
                        }
                    }
                    if (changed) fake.extra.put(ForwardBridge.K_FORWARD_MAP, arr.toString());
                } catch (Throwable ignored) {
                }
            }
            n++;
        }
        if (n > 0) {
            ConfigRepository.save(ctx, cfg);
            ConfigChannel.notifyConfigChanged(ctx);
        }
        return n;
    }

    /* ---------- ⑤ 转发映射预检 ---------- */

    /** 检查一台设备的 forwardMap：目标 did 是否在清单、toAction/toProperty 编号格式与 spec 归属。*/
    public static List<String> validateForward(SimDevice dev, String rawMap, Set<String> realDids, Context ctx) {
        List<String> issues = new ArrayList<String>();
        if (dev == null || rawMap == null || rawMap.trim().isEmpty()) return issues;
        String defaultDid = dev.extra == null ? null : dev.extra.get(ForwardBridge.K_FORWARD_DID);
        MiotSpec fakeSpec = SpecRepository.forModel(ctx, dev.model);
        MiotSpec realSpec = null;
        if (defaultDid != null && !defaultDid.trim().isEmpty()) {
            for (RealDevice r : realDevices(ctx)) {
                if (defaultDid.trim().equals(r.did) && !r.model.isEmpty()) {
                    realSpec = SpecRepository.forModel(ctx, r.model);
                    break;
                }
            }
        }
        try {
            JSONArray arr = new JSONArray(rawMap);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String tag = "映射[" + (i + 1) + "]";
                String from = o.optString("from", "").trim();
                if (!keyOk(from)) issues.add(tag + " from 编号格式应为 siid:piid");
                String toDid = o.optString("toDid", defaultDid == null ? "" : defaultDid.trim());
                if (!toDid.isEmpty() && !realDids.isEmpty() && !realDids.contains(toDid))
                    issues.add(tag + " 目标 did 不在真设备清单");
                String action = o.optString("toAction", "").trim();
                String prop = o.optString("toProperty", "").trim();
                if (!action.isEmpty() && !prop.isEmpty())
                    issues.add(tag + " 同时写了 toAction 和 toProperty，只有前者会生效");
                if (!action.isEmpty()) {
                    if (!keyOk(action)) issues.add(tag + " toAction 编号格式应为 siid:aiid");
                    else if (realSpec != null && !specHasAction(realSpec, action))
                        issues.add(tag + " toAction " + action + " 在真设备 spec 里不存在");
                }
                if (!prop.isEmpty()) {
                    if (!keyOk(prop)) issues.add(tag + " toProperty 编号格式应为 siid:piid");
                    else if (realSpec != null && !specHasProp(realSpec, prop))
                        issues.add(tag + " toProperty " + prop + " 在真设备 spec 里不存在");
                }
                // 写反的典型：toProperty 指向的编号在 spec 里其实是 action
                if (!prop.isEmpty() && realSpec != null && specHasAction(realSpec, prop) && !specHasProp(realSpec, prop))
                    issues.add(tag + " toProperty " + prop + " 其实是动作号，应改用 toAction（写反了）");
                if (!action.isEmpty() && realSpec != null && specHasProp(realSpec, action) && !specHasAction(realSpec, action))
                    issues.add(tag + " toAction " + action + " 其实是属性号，应改用 toProperty（写反了）");
                if (fakeSpec != null && !from.isEmpty() && keyOk(from)
                        && !specHasProp(fakeSpec, from) && !specHasAction(fakeSpec, from))
                    issues.add(tag + " from " + from + " 在本机假设备 spec 里不存在");
            }
        } catch (Throwable t) {
            issues.add("forwardMap 不是合法 JSON 数组：" + t.getMessage());
        }
        return issues;
    }

    /** 全量检查所有启用设备的 forwardMap，给体检页用。*/
    /** card-size 组在钩子报告里的那句话；没上报就告诉用户怎么让它上报。*/
    private static String cardSizeHookLine(JSONObject report) {
        if (report == null) return "米家还没上报钩子状态：去「实时调试」点「重启作用域」，再回米家点开一台假设备。";
        JSONArray rows = report.optJSONArray("rows");
        if (rows != null) {
            for (int i = 0; i < rows.length(); i++) {
                JSONObject row = rows.optJSONObject(i);
                if (row == null || !"card-size".equals(row.optString("group"))) continue;
                return "钩子 " + row.optString("status") + "：" + row.optString("detail") + "。";
            }
        }
        return "这一版米家里没有 card-size 钩子记录（米家版本可能改了类名）。";
    }

    /**
     * 真实设备换图标那两组（{@code real-icon} 回图标串 / {@code icon-draw} 换本地图）的状态，
     * 按「挂没挂 → 有没有真命中」两级说（v660 第 79 轮补）。
     */
    private static String iconHookLine(JSONObject report) {
        if (report == null) {
            return "米家还没上报钩子状态：去「实时调试」点「重启作用域」，再回米家看一次设备列表。";
        }
        String mount = null;
        String mountStatus = null;
        String hit = null;
        JSONArray rows = report.optJSONArray("rows");
        if (rows != null) {
            for (int i = 0; i < rows.length(); i++) {
                JSONObject row = rows.optJSONObject(i);
                if (row == null) continue;
                String group = row.optString("group");
                if (!"real-icon".equals(group) && !"icon-draw".equals(group)) continue;
                String target = row.optString("target");
                String detail = row.optString("detail");
                if (target.endsWith("#hit")) {
                    if ("real-icon".equals(group)) hit = detail;
                } else if ("real-icon".equals(group) && mount == null) {
                    mount = detail;
                    mountStatus = row.optString("status");
                }
            }
        }
        if (mount == null && hit == null) {
            return "这一版米家里没有 real-icon 钩子记录（米家版本可能改了类名，或米家进程还没重启加载新模块）。";
        }
        StringBuilder sb = new StringBuilder();
        if (mount != null) sb.append("取图标钩子 ").append(mountStatus).append("：").append(mount).append("。");
        if (hit != null) {
            sb.append("已真命中一次（").append(hit).append("）；列表里没变就重启米家重建首页。");
        } else {
            sb.append("还没命中过：说明宿主没来取这些设备的图，先重启米家并进一次设备列表看看。");
        }
        return sb.toString();
    }

    public static List<String> validateAllForwardMaps(Context ctx, SimConfig cfg) {
        List<String> all = new ArrayList<String>();
        if (cfg == null) return all;
        Set<String> reals = realDids(ctx);
        for (SimDevice d : cfg.devices) {
            if (!d.enabled || !ForwardBridge.enabled(d)) continue;
            String raw = d.extra.get(ForwardBridge.K_FORWARD_MAP);
            if (raw == null || raw.trim().isEmpty()) continue;
            for (String s : validateForward(d, raw, reals, ctx)) {
                all.add((d.name.isEmpty() ? d.did : d.name) + " " + s);
            }
        }
        return all;
    }

    private static boolean keyOk(String s) {
        if (s == null) return false;
        String[] p = s.split(":", -1);
        if (p.length != 2) return false;
        try {
            Integer.parseInt(p[0]);
            Integer.parseInt(p[1]);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private static int[] keyInts(String s) {
        String[] p = s.split(":");
        return new int[]{Integer.parseInt(p[0]), Integer.parseInt(p[1])};
    }

    private static boolean specHasProp(MiotSpec spec, String key) {
        try {
            int[] k = keyInts(key);
            return spec.findProp(k[0], k[1]) != null;
        } catch (Throwable t) {
            return false;
        }
    }

    private static boolean specHasAction(MiotSpec spec, String key) {
        try {
            int[] k = keyInts(key);
            return spec.findAction(k[0], k[1]) != null;
        } catch (Throwable t) {
            return false;
        }
    }

    /* ---------- ② 诊断包 ---------- */

    /** 组装诊断包：脱敏由调用方决定（配置里 token 的处理在导出入口做）。*/
    public static String diagnosticBundle(Context ctx, String configJson, boolean redacted) {
        JSONObject o = new JSONObject();
        try {
            JSONObject meta = new JSONObject();
            meta.put("generatedAt", System.currentTimeMillis());
            meta.put("moduleVersion", BuildConfig.VERSION_NAME);
            meta.put("versionCode", BuildConfig.VERSION_CODE);
            meta.put("android", Build.VERSION.RELEASE + " (SDK " + Build.VERSION.SDK_INT + ")");
            meta.put("device", Build.BRAND + " " + Build.MODEL);
            meta.put("moduleActive", UiBackend.moduleActive());
            meta.put("hostInjected", UiBackend.hostInjected(ctx));
            meta.put("providerAlive", UiBackend.providerAlive(ctx));
            meta.put("redacted", redacted);
            try {
                meta.put("mijiaVersion", ctx.getPackageManager()
                        .getPackageInfo(Consts.TARGET_PACKAGE, 0).versionName);
            } catch (PackageManager.NameNotFoundException ignored) {
            }
            o.put("meta", meta);
            o.put("config", new JSONObject(configJson));
            // v364：原「实时调试包」合并进诊断包。多带三份它独有的字段：
            // state = 状态机快照（判断「配置初值 true 但状态机 false」这类三处不一致，缺它无法定位）；
            // report/callLog 下面已有，导出一份就够，不用再分别导两个文件。
            String stateJson = ConfigChannel.readState(ctx);
            o.put("state", new JSONObject(stateJson == null || stateJson.trim().isEmpty()
                    ? "{}" : stateJson));
            // v422 / 6.3：两份报告键指向同一份内容，只读一次再复用；保留 report 键名，
            // 兼容以前按 report 取数的外部脚本（不减字段）。
            String reportJson = UiBackend.readReport(ctx);
            JSONObject reportObj = new JSONObject(reportJson == null ? "{}" : reportJson);
            o.put("hookReport", reportObj);
            o.put("report", reportObj);
            // v422：把本进程内存流水（含超时的 PROVIDER_TIMEOUT / FALLBACK_UNAVAILABLE，
            // 它们走 recordQuiet 不跨进程 flush）合并进来，诊断包里能看到是哪次读超时。
            o.put("callLog", mergeCallLogs(UiBackend.readCallLog(ctx), CallLog.snapshotJson()));
            // v573：三跳读取统一走 VoiceRuleStore，这里不再复制一份
            String voice = null;
            try {
                voice = VoiceRuleStore.rawOrDefault(ctx);
            } catch (Throwable ignored) {
            }
            o.put("voiceRules", voice == null ? new JSONObject() : new JSONObject(voice));
            // v422 / 6.3：真机清单只读一次，避免重复的跨进程 call。
            String reals = ConfigChannel.readRealDevs(ctx);
            o.put("realDevices", new JSONArray(reals == null ? "[]" : reals));
        } catch (Throwable t) {
            try {
                o.put("error", String.valueOf(t));
            } catch (Throwable ignored) {
            }
        }
        try {
            // v422 / 6.3：整体只序列化一次、不再 toString(2) 二次缩进。诊断包是给程序
            // 读的，缩进的几十毫秒成本换不来可读性；键集合与 v421 完全一致。
            return o.toString();
        } catch (Throwable t) {
            return "{}";
        }
    }

    /**
     * v422：合并「Provider 里的跨进程流水」与「本进程内存流水」。
     * 内存流水里有 recordQuiet 记的 PROVIDER_TIMEOUT / FALLBACK_UNAVAILABLE，
     * 它们不触发跨进程 flush，只能在这里主动并入诊断包。按 ts+op+did+key+in 去重，
     * 与 CallLog.mergeWithStored 的口径一致，避免两份重复计数。
     */
    private static JSONArray mergeCallLogs(String providerJson, String localJson) {
        java.util.LinkedHashMap<String, JSONObject> byKey = new java.util.LinkedHashMap<>();
        collectEntries(byKey, providerJson);
        collectEntries(byKey, localJson);
        List<JSONObject> list = new ArrayList<JSONObject>(byKey.values());
        java.util.Collections.sort(list, new java.util.Comparator<JSONObject>() {
            @Override public int compare(JSONObject a, JSONObject b) {
                long ta = a.optLong("ts", 0), tb = b.optLong("ts", 0);
                return tb > ta ? 1 : (tb < ta ? -1 : 0);
            }
        });
        JSONArray out = new JSONArray();
        for (JSONObject e : list) out.put(e);
        return out;
    }

    private static void collectEntries(java.util.LinkedHashMap<String, JSONObject> byKey, String json) {
        if (json == null || json.trim().isEmpty()) return;
        try {
            JSONArray arr = new JSONArray(json);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String k = o.optLong("ts", 0) + "|" + o.optString("op", "")
                        + "|" + o.optString("did", "") + "|" + o.optString("key", "")
                        + "|" + o.optString("in", "");
                if (!byKey.containsKey(k)) byKey.put(k, o);
            }
        } catch (Throwable ignored) {
        }
    }

    /* ---------- ③ 导出脱敏 ---------- */

    /**
     * 配置导出脱敏：haToken 与每台设备 token 打码，保留地址/型号/规则等排障信息。
     * 脱敏副本只用于分享；自己备份务必选「完整」。
     */
    public static String redactConfig(String json) {
        try {
            JSONObject o = new JSONObject(json);
            if (o.has("haToken") && !o.optString("haToken").isEmpty()) o.put("haToken", "***REDACTED***");
            o.put("_redacted", true);
            JSONArray devs = o.optJSONArray("devices");
            if (devs != null) {
                for (int i = 0; i < devs.length(); i++) {
                    JSONObject d = devs.optJSONObject(i);
                    if (d == null) continue;
                    if (!d.optString("token").isEmpty()) d.put("token", "***REDACTED***");
                }
            }
            return o.toString(2);
        } catch (Throwable t) {
            // v415/5.2：脱敏失败绝不能静默降级成"原文导出"——那样用户选了脱敏、
            // 界面也提示已脱敏，导出的却是含 haToken / device token 的原文。
            // 返回带 _redacted 标记的占位 JSON：即使内容为空，也不会泄露令牌；
            // 调用方按 isRedacted() 识别后照常提示补 token（正常配置不会走到这里）。
            try {
                JSONObject err = new JSONObject();
                err.put("_redacted", true);
                err.put("_redactError", "脱敏失败，已阻止导出以保障令牌安全：" + t);
                return err.toString(2);
            } catch (Throwable ignored) {
                return "{\"_redacted\":true,\"_redactError\":\"脱敏失败，已阻止导出\"}";
            }
        }
    }

    /** 读到的配置是不是脱敏版（导入时提示用户补 token）。*/
    public static boolean isRedacted(String json) {
        try {
            return new JSONObject(json).optBoolean("_redacted", false);
        } catch (Throwable t) {
            return false;
        }
    }
}

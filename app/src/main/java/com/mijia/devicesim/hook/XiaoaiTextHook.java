/*
 * Author: WorkBuddy
 * Last Modified At: 2026-11-29 10:25:00 +08:00
 */
package com.mijia.devicesim.hook;

import android.app.Application;
import android.annotation.SuppressLint;
import android.content.Context;
import android.widget.TextView;

import com.mijia.devicesim.bridge.LocalForwardDispatcher;
import com.mijia.devicesim.core.CallLog;
import com.mijia.devicesim.core.Consts;
import com.mijia.devicesim.core.Log;
import com.mijia.devicesim.voice.DelayedVoiceTasks;
import com.mijia.devicesim.voice.VoiceBridge;
import com.mijia.devicesim.voice.VoiceMatcher;
import com.mijia.devicesim.voice.VoiceRuleStore;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * 小爱同学（手机端）语音文本捕获 PoC。
 *
 * <p>不 hook 小爱任何混淆类，只挂系统 {@link TextView#setText(CharSequence)}：
 * 小爱把用户说的话显示到对话气泡时，一定会走这个 API。拿到文本后与 voice.json 的
 * 口令表做「包含匹配」，命中就调 {@link VoiceBridge} 下发 HA。
 *
 * <p>为什么这样可行：
 * <ol>
 *   <li>TextView.setText 是 Android 框架方法，签名跨版本稳定，小爱升级不会失效；</li>
 *   <li>用户说的话必然显示在界面上（对话气泡），所以一定经过 setText；</li>
 *   <li>口令表在本地，只有精确匹配的文本才触发，误触面积极小。</li>
 * </ol>
 *
 * <p>局限：
 * <ul>
 *   <li>只覆盖手机小爱，不覆盖小爱音箱（音箱指令走小米云，不经过手机界面）；</li>
 *   <li>若小爱用 Compose / 自绘文本且不写 TextView，则捕不到——真机日志会直接显示；</li>
 *   <li>触发前提：LSPosed 作用域勾上「小爱同学」；本模块 handleLoadPackage 才会被调用。</li>
 * </ul>
 */
public final class XiaoaiTextHook {

    private XiaoaiTextHook() {
    }

    private static final String TAG = "XiaoaiVoice";
    private static final String OP_CAPTURE = "ASR";

    @SuppressLint("StaticFieldLeak")   // 进程级常驻，存的是 Application Context，与应用同寿
    private static volatile Context sCtx;
    private static volatile long sLastFire;
    private static volatile String sLastText = "";
    private static volatile VoiceRuleStore.Config sConfig;
    private static volatile long sConfigMtime;

    // 命中口令后，把小爱自己的「暂不支持这个操作」等拒绝回复改写成执行反馈，
    // 避免用户被小爱的 AI 话术误导（模块其实已经成功下发 HA）。
    private static volatile String sLastHitPhrase = "";
    private static volatile long sLastHitTs = 0L;
    private static volatile String sLastRejectText = "";
    private static volatile long sLastRejectTs = 0L;
    private static volatile boolean sRewriting = false;
    private static final long REWRITE_WINDOW_MS = 10000L;
    private static final String[] REJECT_MARKERS = {
            "暂不支持这个操作", "还没有这个场景", "没有找到这个", "听不懂", "无法执行", "不支持这个操作"
    };

    // v407：小爱「多设备消歧」处理。小爱云端把多个同名虚拟设备弹成候选卡片时，
    // 卡片上的「除醛仪母婴模式」「除醛仪智能模式」按钮文本会被 setText 捕获，
    // 各自命中一条规则 → 两个开关都被打开。这里记住候选按钮文字，在消歧期间
    // 把它们识别为「UI 选项」而不是「用户口令」，并按默认指令自动选定目标。
    private static volatile long sDisambigUntil = 0L;
    private static volatile List<VoiceRuleStore.Rule> sDisambigOptions = null;
    private static volatile boolean sDisambigAutoFired = false;
    private static final long DISAMBIG_WINDOW_MS = 15000L;
    private static final java.util.regex.Pattern ORDINAL = java.util.regex.Pattern.compile(
            "第\\s*([0-9一二三四五六七八九十两]+)\\s*个");

    // v407：最近一次已执行的默认指令签名，避免「用户原话命中默认指令」和
    // 「随后消歧卡片自动选定」对同一条规则重复下发。
    private static volatile String sLastFiredSig = "";
    private static volatile long sLastFiredTs = 0L;
    private static volatile String sLastDelaySig = "";
    private static volatile long sLastDelayTs = 0L;

    // v408：反馈 toast 收敛成一条。原来每次 feedbackToast 都 makeText().show()，
    // 小爱流式刷新 TextView 时同一动作会连弹好几条（Android 把多条 Toast 排队逐条显示）。
    // 复用单个 Toast 实例（再 show 会替换当前这条而不是排队）+ 文本去重，
    // 做到「一次动作只看到一条、文案简短」。
    private static android.widget.Toast sToast;
    private static volatile String sLastToastText = "";
    private static volatile long sLastToastTs = 0L;
    private static final long TOAST_DEDUP_MS = 2500L;

    public static void install(XC_LoadPackage.LoadPackageParam lpparam) {
        Log.v(TAG + " install, process=" + lpparam.processName);
        getContext(lpparam);

        try {
            XposedHelpers.findAndHookMethod(Application.class, "onCreate", new XC_MethodHook() {
                @Override
                protected void afterHookedMethod(MethodHookParam param) {
                    if (sCtx == null && param.thisObject instanceof Context) {
                        sCtx = (Context) param.thisObject;
                        Log.v(TAG + " 拿到 Context");
                    }
                }
            });
        } catch (Throwable t) {
            Log.w(TAG + " hook Application.onCreate 失败: " + t);
        }

        try {
            XposedHelpers.findAndHookMethod(TextView.class, "setText", CharSequence.class,
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            // 改写引发的重入 + 我们自己的反馈文本，直接忽略，
                            // 否则反馈文本里含口令会二次命中、重复下发。
                            if (sRewriting) return;
                            Object arg = param.args[0];
                            if (arg == null) return;
                            String text = arg.toString();
                            if (text != null && text.trim().startsWith("✓")) return;
                            onText(text);
                            maybeRewriteReject(param, text);
                        }
                    });
            Log.v(TAG + " TextView.setText 已挂载");
        } catch (Throwable t) {
            Log.e(TAG + " TextView.setText 挂载失败", t);
        }

        // 有些输入法是先 setText("") 再 append()，补一条 append 兜底
        try {
            XposedHelpers.findAndHookMethod(TextView.class, "append", CharSequence.class,
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            if (sRewriting) return;
                            Object arg = param.args[0];
                            if (arg == null) return;
                            String text = arg.toString();
                            if (text != null && text.trim().startsWith("✓")) return;
                            onText(text);
                            maybeRewriteReject(param, text);
                        }
                    });
        } catch (Throwable t) {
            Log.v(TAG + " TextView.append 挂载跳过: " + t);
        }
    }

    /**
     * 小爱命中口令后会自己回一句「暂不支持这个操作」。TTS 语音是系统合成的，没法改，
     * 若强行改气泡文字，就会出现「屏幕写已执行、语音念不支持」的自相矛盾。
     * 因此这里不改气泡，只在命中窗口内弹一条 toast 说明模块真实状态，
     * 让用户把「小爱的回答」和「模块的动作」分开看。
     * sRewriting 仅作防重入占位（toast 不再触发 setText，但保留以防后续扩展）。
     */
    private static void maybeRewriteReject(XC_MethodHook.MethodHookParam param, String text) {
        if (sRewriting || text == null) return;
        String t = text.trim();
        boolean isReject = false;
        for (String m : REJECT_MARKERS) {
            if (t.contains(m)) { isReject = true; break; }
        }
        if (!isReject) return;
        long now = System.currentTimeMillis();
        String phrase = sLastHitPhrase;
        if (phrase == null || phrase.isEmpty() || now - sLastHitTs > REWRITE_WINDOW_MS) return;
        // 同一句拒绝话术只提示一次，避免小爱反复刷新 TextView 时 toast 连弹
        if (t.equals(sLastRejectText) && now - sLastRejectTs < REWRITE_WINDOW_MS) return;

        sLastRejectText = t;
        sLastRejectTs = now;
        feedbackToast("✓ 已执行");
        record(t, "拒绝回复→已提示模块执行", "reject-toast");
        Log.v(TAG + " 拒绝回复已提示: " + t);
    }

    /**
     * 小爱进程的 toast：告知模块真实状态，与 TTS 语音区分开。
     * v408：复用同一个 Toast 实例 + 文案去重。多次 makeText().show() 会各自入队，
     * Android 逐条弹出同一动作的多条反馈；改用 setText()+show() 覆盖当前这条，
     * 并在 TOAST_DEDUP_MS 内跳过相同文案，做到「一次动作只显示一条」。
     */
    private static void feedbackToast(final String msg) {
        try {
            if (sCtx == null || msg == null || msg.isEmpty()) return;
            long now = System.currentTimeMillis();
            if (msg.equals(sLastToastText) && now - sLastToastTs < TOAST_DEDUP_MS) return;
            sLastToastText = msg;
            sLastToastTs = now;
            new android.os.Handler(android.os.Looper.getMainLooper()).post(new Runnable() {
                @Override
                public void run() {
                    try {
                        if (sToast == null) {
                            sToast = android.widget.Toast.makeText(
                                    sCtx, msg, android.widget.Toast.LENGTH_SHORT);
                        } else {
                            sToast.setText(msg);
                            sToast.setDuration(android.widget.Toast.LENGTH_SHORT);
                        }
                        sToast.show();
                    } catch (Throwable ignored) {
                    }
                }
            });
        } catch (Throwable ignored) {
        }
    }

    private static void getContext(XC_LoadPackage.LoadPackageParam lpparam) {
        try {
            Object app = XposedHelpers.callStaticMethod(
                    XposedHelpers.findClass("android.app.ActivityThread", lpparam.classLoader),
                    "currentApplication");
            if (app instanceof Context) sCtx = (Context) app;
        } catch (Throwable ignored) {
        }
    }

    private static void onText(String text) {
        try {
            if (text == null) return;
            String t = text.trim();
            if (t.isEmpty()) return;

            VoiceRuleStore.Config cfg = cfg();
            if (cfg == null || !cfg.enabled || cfg.rules.isEmpty()) return;
            int len = t.length();
            if (len < cfg.minLen || len > cfg.maxLen) return;

            long now = System.currentTimeMillis();
            if (t.equals(sLastText) && now - sLastFire < cfg.dedupMs) return;

            // v407：小爱多设备消歧卡片优先。云端把多个同名虚拟设备弹成选项卡片时，
            // 卡片按钮文字会被 setText 捕获；必须先识别，避免两个选项各自命中规则
            // 导致「母婴模式 + 智能模式」两个开关同时被打开。
            if (maybeHandleDisambiguation(t, cfg, now)) return;

            // v406：先处理「取消定时/延时任务」，再处理「30分钟后关闭次卧空调」。
            // 时长剥离后交给原语音规则表匹配，命中就登记一次性任务，不当场执行。
            if (t.contains("取消") && (t.contains("延时") || t.contains("定时") || t.contains("倒计时"))) {
                int n = DelayedVoiceTasks.clear(sCtx);
                sLastFire = now;
                sLastText = t;
                sLastHitPhrase = "取消延时任务";
                sLastHitTs = now;
                feedbackToast("✓ 已取消 " + n + " 条定时");
                record(t, "取消延时任务 " + n + " 条", "voice-delay-clear");
                return;
            }
            DelayedVoiceTasks.Delay delay = DelayedVoiceTasks.parse(t);
            if (delay != null) {
                VoiceMatcher.Probe rest = VoiceMatcher.resolve(
                        delay.rest, cfg.rules, cfg.aliases, cfg.defaults);
                if (rest.kind == VoiceMatcher.Probe.Kind.HIT) {
                    VoiceRuleStore.Rule dr = rest.match.rule;
                    boolean ok = DelayedVoiceTasks.enqueue(
                            sCtx, t, dr.phrase, dr.service, dr.entityId, dr.payload, delay.minutes);
                    sLastFire = now;
                    sLastText = t;
                    sLastHitPhrase = "延时 " + delay.label + "：" + dr.phrase;
                    sLastHitTs = now;
                    if (ok) {
                        sLastDelaySig = ruleSig(dr);
                        sLastDelayTs = now;
                        feedbackToast("✓ 已设 " + delay.label + "后执行");
                        record(t, "延时任务 " + delay.label + " -> " + dr.phrase, "voice-delay-ok");
                        Log.v(TAG + " 延时语音任务: " + t + " -> " + delay.minutes + "min "
                                + dr.service + " " + dr.entityId);
                    } else {
                        feedbackToast("✗ 定时登记失败");
                        record(t, "延时任务登记失败", "voice-delay-fail");
                    }
                    return;
                }
                if (rest.kind == VoiceMatcher.Probe.Kind.CONFLICT) {
                    record(t, "延时口令冲突·已拦下 " + rest.detail, "voice-delay-conflict");
                    Log.w(TAG + " 延时口令冲突: " + rest.detail);
                    feedbackToast("✗ 口令冲突");
                    return;
                }
            }

            // 分层匹配：精确包含 → 归一化（同音/中文数字/标点）→ 受限编辑距离。
            // 数字一致 / 反义词不串 / 多候选同分放弃 三道闸在 VoiceMatcher 内部，
            // 保证模糊识别不会把「关闭」当成「打开」、把 24 度当成 26 度。
            // v333：默认指令作为匹配的一部分参与（resolve），不再等匹配后再改派——
            // 「打开除醛仪」这类泛化口令即使字面撞车，也能按用户配置落到具体口令。
            VoiceMatcher.Probe probed = VoiceMatcher.resolve(t, cfg.rules, cfg.aliases, cfg.defaults);
            if (probed.kind == VoiceMatcher.Probe.Kind.HIT) {
                VoiceMatcher.Match hit = probed.match;
                VoiceRuleStore.Rule rule = hit.rule;
                String how = (hit.via != null ? "默认指令「" + hit.via + "」" : "命中 " + rule.phrase)
                        + (hit.fuzzy() ? "（" + hit.way + (hit.distance > 0 ? "·差" + hit.distance + "字" : "") + "）" : "");
                sLastFire = now;
                sLastText = t;
                sLastHitPhrase = rule.phrase;
                sLastHitTs = now;
                Log.v(TAG + " 命中口令: " + how + " 原文=" + t);
                record(t, how, rule.service);
                // v428：模糊命中（同音 / 少字 / 倒装）静默执行，用户不知道被识别成了哪条。
                // 小爱气泡与 TTS 改不了，用模块自己的 toast 补一句，让用户能立刻纠偏。
                if (hit.fuzzy()) {
                    String p = rule.phrase == null ? "" : rule.phrase;
                    if (p.length() > 18) p = p.substring(0, 18) + "…";
                    feedbackToast("✓ 识别成「" + p + "」");
                }
                // 两条路线并行：① 发 HA（原有）② 本地米家转发（v206）
                VoiceBridge.fire(sCtx, rule, t);
                if (rule.hasLocalForward()) {
                    LocalForwardDispatcher.enqueue(sCtx, rule.localForward, t);
                }
                return;
            }
            if (probed.kind == VoiceMatcher.Probe.Kind.CONFLICT) {
                // 口令撞车被拦：给出明确诊断，方便用户去改别名/默认指令
                record(t, "口令冲突·已拦下", "asr-conflict");
                Log.w(TAG + " 口令冲突已拦下 原文=" + t + " 原因=" + probed.detail);
                return;
            }
            // 记录候选文本，方便真机确认小爱是否走了 TextView（命中前的诊断）
            record(t, "候选文本", "asr-capture");
        } catch (Throwable t2) {
            // v428：这条链路原来只写 logcat，用户看不到、真机上也不好复现。
            // 记进诊断流水（OP_ASR），出问题时在「调用日志」里能直接看到原文与异常。
            Log.w(TAG + " onText 异常: " + t2);
            record(text, "解析异常 " + t2, "asr-error");
        }
    }

    /**
     * v407：小爱「多设备消歧卡片」处理。
     *
     * <p>现象：喊「打开除醛仪」时小爱云端发现多台同名虚拟设备，弹出
     * 「你有除醛仪母婴模式和除醛仪智能模式，你想操作第几个？」+ 两个选项按钮。
     * setText 钩子会把问句判成 CONFLICT（正确），但两个按钮文字随后各自命中
     * 一条规则，导致母婴 + 智能两个开关同时被打开（bug）。
     *
     * <p>策略：
     * <ol>
     *   <li>识别消歧问句，按出现顺序抽出候选规则；</li>
     *   <li>若某候选取自默认指令的目标口令（如「打开除醛仪」→「打开除醛仪智能模式」），
     *       自动执行该候选一次；</li>
     *   <li>若刚刚登记过同一目标的延时任务，不自动执行，避免延时任务被提前触发；</li>
     *   <li>窗口内把候选按钮文字标记为「UI 选项」直接吞掉，不再当口令下发；</li>
     *   <li>窗口内用户回「第2个」则按序号执行对应候选，便于手动选择。</li>
     * </ol>
     *
     * @return true 表示本条文本已被处理，调用方直接返回
     */
    private static boolean maybeHandleDisambiguation(String t, VoiceRuleStore.Config cfg, long now) {
        if (t == null || cfg == null || cfg.rules.isEmpty()) return false;
        String q = t.trim();

        // ① 消歧问句
        boolean question = q.contains("你想操作第几个") || q.contains("你想控制哪个")
                || q.contains("你想开哪个") || q.contains("你想执行哪个")
                || (q.contains("第几个") && q.contains("你有"));
        if (question) {
            List<VoiceRuleStore.Rule> options = findRulesInOrder(q, cfg.rules);
            if (options.size() < 2) return false; // 不足两个候选，交给常规冲突逻辑
            sDisambigOptions = options;
            sDisambigUntil = now + DISAMBIG_WINDOW_MS;
            sDisambigAutoFired = false;

            VoiceRuleStore.Rule auto = defaultTargetAmong(options, cfg);
            if (auto != null) {
                String sig = ruleSig(auto);
                boolean delayPending = !sLastDelaySig.isEmpty() && sig.equals(sLastDelaySig)
                        && (now - sLastDelayTs) < 30 * 60 * 1000L;
                if (delayPending) {
                    // 上一句刚登记了「半小时后打开…」，此刻小爱弹的消歧卡不能提前执行，
                    // 否则延时形同虚设；只吞按钮，等定时器到点再发。
                    record(q, "消歧卡片·延时任务已登记，不提前执行", "asr-disambig-delay");
                    sLastFire = now;
                    sLastText = q;
                    return true;
                }
                if (!sig.equals(sLastFiredSig) || (now - sLastFiredTs) > 8000L) {
                    fireRule(q, auto, now, "asr-disambig-auto");
                    record(q, "消歧卡片·按默认指令自动选定「" + auto.phrase + "」", "asr-disambig-auto");
                    sDisambigAutoFired = true;
                    feedbackToast("✓ 已执行");
                } else {
                    record(q, "消歧卡片·默认指令刚执行过，跳过", "asr-disambig-dup");
                }
            } else {
                record(q, "消歧卡片·已记录 " + options.size()
                        + " 个选项（回「第N个」选择 / 可配默认指令自动选）", "asr-disambig-options");
            }
            sLastFire = now;
            sLastText = q;
            return true;
        }

        // ② 窗口内：用户回「第N个」→ 按序号执行对应候选
        if (now < sDisambigUntil && sDisambigOptions != null && !sDisambigOptions.isEmpty()) {
            java.util.regex.Matcher om = ORDINAL.matcher(q);
            if (om.find()) {
                int idx = ordinalNumber(om.group(1)) - 1;
                if (idx >= 0 && idx < sDisambigOptions.size()) {
                    VoiceRuleStore.Rule pick = sDisambigOptions.get(idx);
                    if (!sDisambigAutoFired) {
                        fireRule(q, pick, now, "asr-disambig-pick");
                        record(q, "消歧选择·第" + (idx + 1) + "个 → 「" + pick.phrase + "」", "asr-disambig-pick");
                        feedbackToast("✓ 已执行");
                    } else {
                        record(q, "消歧选择·默认指令已执行，忽略序号", "asr-disambig-skip");
                    }
                    sDisambigUntil = 0L;
                    sDisambigOptions = null;
                    sLastFire = now;
                    sLastText = q;
                    return true;
                }
            }
            // ③ 窗口内：候选按钮文字本身是 UI，不是用户口令，吞掉避免重复触发
            for (VoiceRuleStore.Rule r : sDisambigOptions) {
                if (q.equals(r.phrase)) {
                    record(q, "消歧选项按钮·已忽略（非口令）", "asr-disambig-button");
                    sLastFire = now;
                    sLastText = q;
                    return true;
                }
            }
        }
        return false;
    }

    /** 按短语在问句里出现的位置排序，得到「第1个 / 第2个」的顺序。*/
    private static List<VoiceRuleStore.Rule> findRulesInOrder(String text, List<VoiceRuleStore.Rule> rules) {
        List<Object[]> tmp = new ArrayList<Object[]>();
        Set<String> seen = new HashSet<String>();
        for (VoiceRuleStore.Rule r : rules) {
            if (!r.valid() || r.phrase == null) continue;
            int idx = text.indexOf(r.phrase);
            if (idx < 0 || seen.contains(r.phrase)) continue;
            seen.add(r.phrase);
            tmp.add(new Object[]{Integer.valueOf(idx), r});
        }
        Collections.sort(tmp, new Comparator<Object[]>() {
            @Override
            public int compare(Object[] a, Object[] b) {
                return ((Integer) a[0]).intValue() - ((Integer) b[0]).intValue();
            }
        });
        List<VoiceRuleStore.Rule> out = new ArrayList<VoiceRuleStore.Rule>();
        for (Object[] o : tmp) out.add((VoiceRuleStore.Rule) o[1]);
        return out;
    }

    /** 候选项里是否有某一条正好是默认指令的目标口令（如「打开除醛仪」→ 智能模式）。*/
    private static VoiceRuleStore.Rule defaultTargetAmong(List<VoiceRuleStore.Rule> options,
                                                          VoiceRuleStore.Config cfg) {
        if (cfg.defaults == null || cfg.defaults.isEmpty()) return null;
        for (VoiceRuleStore.Rule r : options) {
            for (Map.Entry<String, String> e : cfg.defaults.entrySet()) {
                String target = e.getValue();
                if (target != null && target.contains(r.phrase)) return r;
            }
        }
        return null;
    }

    private static void fireRule(String text, VoiceRuleStore.Rule r, long now, String note) {
        sLastFire = now;
        sLastText = text;
        sLastHitPhrase = r.phrase;
        sLastHitTs = now;
        sLastFiredSig = ruleSig(r);
        sLastFiredTs = now;
        VoiceBridge.fire(sCtx, r, text);
        if (r.hasLocalForward()) LocalForwardDispatcher.enqueue(sCtx, r.localForward, text);
        Log.v(TAG + " 消歧下发 " + note + ": " + r.phrase + " -> " + r.service + " " + r.entityId);
    }

    private static String ruleSig(VoiceRuleStore.Rule r) {
        if (r == null) return "";
        return (r.service == null ? "" : r.service.trim()) + "|"
                + (r.entityId == null ? "" : r.entityId.trim()) + "|" + r.phrase;
    }

    private static int ordinalNumber(String s) {
        if (s == null || s.isEmpty()) return 0;
        if (s.matches("[0-9]+")) {
            try { return Integer.parseInt(s); } catch (Throwable t) { return 0; }
        }
        if ("两".equals(s)) return 2;
        if ("十".equals(s)) return 10;
        int total = 0, cur = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '十') {
                int u = 10;
                cur = cur == 0 ? u : cur * u;
                total += cur;
                cur = 0;
            } else {
                int d = "零一二三四五六七八九".indexOf(c);
                if (d < 0) return 0;
                cur = d;
            }
        }
        return total + cur;
    }

    private static VoiceRuleStore.Config cfg() {
        long mtime = 0L;
        try {
            java.io.File f = new java.io.File(com.mijia.devicesim.core.ConfigChannel.rootDir(),
                    VoiceRuleStore.FILE_VOICE);
            if (f.exists()) mtime = f.lastModified();
        } catch (Throwable ignored) {
        }
        VoiceRuleStore.Config c = sConfig;
        long now = System.currentTimeMillis();
        // 有 root 文件时按 mtime 变化刷新；没有 root 文件（走 Provider/镜像，
        // 比如界面刚点「生成语音指令表」）时每 2 秒重读一次，避免空配置被永久缓存
        // 导致新生成的口令表迟迟不生效。
        boolean fresh = (mtime > 0L) ? (mtime == sConfigMtime) : (now - sConfigMtime < 2000L);
        if (c != null && c.enabled && !c.rules.isEmpty() && fresh) return c;
        c = VoiceRuleStore.read(sCtx);
        sConfig = c;
        sConfigMtime = now;
        return c;
    }

    private static void record(String text, String outcome, String note) {
        try {
            CallLog.record(sCtx, OP_CAPTURE, null, "voice", text, text, outcome, 0L, note);
        } catch (Throwable ignored) {
        }
    }
}

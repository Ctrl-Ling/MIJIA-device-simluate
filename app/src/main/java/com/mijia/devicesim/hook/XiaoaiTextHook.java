/*
 * Author: WorkBuddy
 * Last Modified At: 2026-11-29 10:25:00 +08:00
 */
package com.mijia.devicesim.hook;

import android.app.Application;
import android.content.Context;
import android.widget.TextView;

import com.mijia.devicesim.bridge.LocalForwardDispatcher;
import com.mijia.devicesim.core.CallLog;
import com.mijia.devicesim.core.Consts;
import com.mijia.devicesim.core.Log;
import com.mijia.devicesim.voice.VoiceBridge;
import com.mijia.devicesim.voice.VoiceMatcher;
import com.mijia.devicesim.voice.VoiceRuleStore;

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
        String feedback = "✓ 模块已执行「" + phrase + "」（小爱不认识这句，属正常）";
        feedbackToast(feedback);
        record(t, "拒绝回复→已提示模块执行", "reject-toast");
        Log.v(TAG + " 拒绝回复已提示: " + t + " -> " + feedback);
    }

    /** 小爱进程的 toast：告知模块真实状态，与 TTS 语音区分开。*/
    private static void feedbackToast(final String msg) {
        try {
            if (sCtx == null) return;
            new android.os.Handler(android.os.Looper.getMainLooper()).post(new Runnable() {
                @Override
                public void run() {
                    try {
                        android.widget.Toast.makeText(sCtx, msg, android.widget.Toast.LENGTH_LONG).show();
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
            Log.w(TAG + " onText 异常: " + t2);
        }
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

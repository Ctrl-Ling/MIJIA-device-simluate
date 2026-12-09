/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-08 16:34:10 +08:00
 */
package com.mijia.devicesim.hook;

import android.content.Context;
import android.annotation.SuppressLint;

import com.mijia.devicesim.core.ConfigChannel;
import com.mijia.devicesim.core.Consts;
import com.mijia.devicesim.core.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicInteger;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * v469：万能遥控（Mi Remote）红外抓码。
 *
 * <p>为什么抓这里：万能遥控按键时最终都会走到系统的
 * {@code ConsumerIrManager.transmit(int carrierFrequency, int[] pattern)}
 * （它自己 native 层的 libmiir 也是 JNI 回调这个 Java 方法），而按下那一刻手里
 * 拿到的就是「完整未经压缩的波形」——库里的红外码是云端加密包，本地抠不出来，
 * 这是唯一能拿到真实脉冲序列的位置。
 *
 * <p>抓到不阻塞发射：抄一份参数就丢给后台线程，经 Provider 写进模块的
 * files/ircap.json；界面「生成红外shell命令」把它拼成 service call 命令。
 *
 * <p>同时挂一层 {@code IConsumerIrService$Stub$Proxy#transmit} 兜底：个别 ROM 的
 * 万能遥控会绕过 Manager 直接走 Binder。两层都挂时同一段码会在 Provider 侧
 * 按「1.5 秒内同波形」去重，不会重复入列。
 */
public final class IrCaptureHook {

    private static final String TAG = Consts.LOG_TAG + "/IRCap";
    /** 波形最长保护：正常红外码几百段，超过这个数说明不是按键码，直接丢。*/
    private static final int MAX_PULSES = 4096;
    /** 按住不放会连发同一段码，这个窗口内同波形只记一次。*/
    private static final long DEDUPE_MS = 1200L;

    private static volatile boolean sInstalled;
    @SuppressLint("StaticFieldLeak")   // 进程级常驻，存的是 Application Context，与应用同寿
    private static volatile Context sCtx;
    private static volatile boolean sLoggedContext;
    private static volatile boolean sLoggedFirst;
    private static volatile String sLastKey;
    private static volatile long sLastAt;

    private static final ExecutorService PUSH = Executors.newFixedThreadPool(2, new ThreadFactory() {
        private final AtomicInteger seq = new AtomicInteger();

        @Override
        public Thread newThread(Runnable r) {
            Thread t = new Thread(r, "mijia-ir-cap-" + seq.incrementAndGet());
            t.setDaemon(true);
            t.setPriority(Thread.MIN_PRIORITY);
            return t;
        }
    });

    private IrCaptureHook() {
    }

    public static void install(XC_LoadPackage.LoadPackageParam lpparam) {
        if (lpparam == null || sInstalled) return;
        sInstalled = true;
        grabContext(lpparam.classLoader);
        hookManager(lpparam);
        hookServiceProxy(lpparam);
    }

    /* ---------- 应用 Context：写 Provider 用 ---------- */

    private static void grabContext(ClassLoader cl) {
        // LSPosed 运行时带 AndroidAppHelper，但本项目只引了最小 stub（没有这个类），
        // 所以走反射；拿不到就等 Application.onCreate 补一次。
        try {
            Class<?> helper = Class.forName("de.robv.android.xposed.AndroidAppHelper");
            Object app = helper.getMethod("currentApplication").invoke(null);
            if (app instanceof Context) {
                sCtx = (Context) app;
                Log.d(TAG + " 拿到 Context（AndroidAppHelper）");
                return;
            }
        } catch (Throwable ignored) {
        }
        try {
            XposedHelpers.findAndHookMethod("android.app.Application",
                    cl != null ? cl : IrCaptureHook.class.getClassLoader(),
                    "onCreate", new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            if (param.thisObject instanceof Context) {
                                sCtx = (Context) param.thisObject;
                                if (!sLoggedContext) {
                                    sLoggedContext = true;
                                    Log.d(TAG + " 拿到 Context（Application.onCreate）");
                                }
                            }
                        }
                    });
        } catch (Throwable t) {
            XposedBridge.log(TAG + " 获取 Context 失败: " + t);
        }
    }

    /* ---------- 两层挂点 ---------- */

    private static void hookManager(XC_LoadPackage.LoadPackageParam lpparam) {
        try {
            XposedHelpers.findAndHookMethod("android.hardware.ConsumerIrManager",
                    lpparam.classLoader, "transmit", int.class, int[].class, new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            Object f = param.args[0];
                            Object p = param.args[1];
                            if (f instanceof Integer && p instanceof int[]) {
                                capture((Integer) f, (int[]) p, "manager");
                            }
                        }
                    });
            Log.d(TAG + " ConsumerIrManager.transmit 已挂");
        } catch (Throwable t) {
            XposedBridge.log(TAG + " 挂 ConsumerIrManager.transmit 失败: " + t);
        }
    }

    private static void hookServiceProxy(XC_LoadPackage.LoadPackageParam lpparam) {
        // Android 13+：transmit(String packageName, int carrierFrequency, int[] pattern)
        try {
            XposedHelpers.findAndHookMethod("android.hardware.IConsumerIrService$Stub$Proxy",
                    lpparam.classLoader, "transmit", String.class, int.class, int[].class,
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            Object f = param.args[1];
                            Object p = param.args[2];
                            if (f instanceof Integer && p instanceof int[]) {
                                capture((Integer) f, (int[]) p, "service");
                            }
                        }
                    });
            Log.d(TAG + " IConsumerIrService.Proxy.transmit(String,int,int[]) 已挂");
            return;
        } catch (Throwable ignored) {
        }
        // 旧系统：transmit(int carrierFrequency, int[] pattern)
        try {
            XposedHelpers.findAndHookMethod("android.hardware.IConsumerIrService$Stub$Proxy",
                    lpparam.classLoader, "transmit", int.class, int[].class,
                    new XC_MethodHook() {
                        @Override
                        protected void afterHookedMethod(MethodHookParam param) {
                            Object f = param.args[0];
                            Object p = param.args[1];
                            if (f instanceof Integer && p instanceof int[]) {
                                capture((Integer) f, (int[]) p, "service-old");
                            }
                        }
                    });
            Log.d(TAG + " IConsumerIrService.Proxy.transmit(int,int[]) 已挂");
        } catch (Throwable t) {
            // 新版 ROM 只会命中上面那条，这里失败是正常的，不刷错误
            Log.v(TAG + " 旧版 Proxy 签名未命中: " + t);
        }
    }

    /* ---------- 抓取 ---------- */

    private static void capture(int freq, int[] pattern, String from) {
        try {
            if (freq <= 0 || pattern == null || pattern.length == 0
                    || pattern.length > MAX_PULSES) return;

            // 按住不放会连发：同频率同波形 1.2 秒内只留第一下
            long now = System.currentTimeMillis();
            String key = freq + "/" + pattern.length + "/" + java.util.Arrays.hashCode(pattern);
            if (key.equals(sLastKey) && now - sLastAt < DEDUPE_MS) return;
            sLastKey = key;
            sLastAt = now;

            JSONObject o = new JSONObject();
            o.put("freq", freq);
            JSONArray arr = new JSONArray();
            for (int v : pattern) arr.put(v);
            o.put("pattern", arr);
            o.put("t", now);
            o.put("src", from);
            final String payload = o.toString();

            PUSH.execute(() -> {
                Context ctx = sCtx;
                if (ctx == null) return;
                boolean ok = ConfigChannel.providerPut(ctx, Consts.CALL_PUT_IRCAP, null, payload);
                if (ok && !sLoggedFirst) {
                    sLoggedFirst = true;
                    Log.d(TAG + " 首段红外码已存入（" + freq + "Hz, " + pattern.length + " 段）");
                }
            });
        } catch (Throwable t) {
            Log.v(TAG + " 抓码异常: " + t);
        }
    }
}

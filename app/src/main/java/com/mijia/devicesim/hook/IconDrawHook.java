/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-20 12:20:00 +08:00
 */
package com.mijia.devicesim.hook;

import android.net.Uri;

import com.mijia.devicesim.core.ConfigRepository;
import com.mijia.devicesim.core.Consts;
import com.mijia.devicesim.core.HookReport;
import com.mijia.devicesim.core.IconStore;
import com.mijia.devicesim.core.Log;

import java.util.concurrent.atomic.AtomicInteger;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * 自定义设备图标的最后一公里（v643）。
 *
 * <p>v642 的设想是「把 {@code Device.icon} 写成 {@code content://}，米家自己的图片加载器
 * 能读内容 URI」——静态复核 601 全部 12 个 dex 后确认这条路被两道门挡死：
 * <ol>
 *   <li>{@code _m_j.ni4.o0000oo(SimpleDraweeView, String, int)}（全 App 画设备图的中央助手）：
 *       {@code TextUtils.isEmpty(url)} 或 {@code !url.startsWith("http")} 就 {@code setImageURI(null)}，
 *       等于把图清空；</li>
 *   <li>{@code _m_j.w41.onBindViewHolder}（多设备/网关子设备列表）与
 *       {@code _m_j.jia.onBindViewHolder} 里，图标串要过 {@code L_m_j.urf.o000OO00(url, "https://")}
 *       （就是 Kotlin 的 {@code startsWith}），不满足就换成 {@code L_m_j.de4.OooOOOo(resId)}
 *       拼出来的 {@code res://} 占位图。</li>
 * </ol>
 *
 * <p>所以 v643 不再跟门硬碰：{@code IconStore.url} 给的是 https 形状的假地址
 * （{@code https://icon.mijia-sim.local/<id>}，域名不解析），两道门都放行；图真正落地靠这里 ——
 * 挂 {@code com.facebook.drawee.view.SimpleDraweeView#setImageURI} 的全部重载，
 * 命中假域名就跳过原方法（不让 Fresco 去解析它），改调 {@code setImageURI(content://…)}。
 * 那次调用会再次进来，但 scheme 已经不是我们的前缀，直接放行给 Fresco，
 * 由 {@code LocalContentUriFetchProducer} 走 {@code ConfigProvider#openFile} 拿字节。
 *
 * <p>为什么挂在 Fresco 而不挂 {@code _m_j.ni4}：Drawee 的类名是库名，不随米家混淆变动，
 * 一个挂点覆盖首页卡片、自动化选设备页、多设备列表等所有画设备图的入口；
 * 而 {@code _m_j.ni4}/{@code w41}/{@code jia} 每版都在换名。
 */
public final class IconDrawHook {

    private static final String GROUP = "icon-draw";
    /** Fresco 的 DraweeView，库类名不会被米家混淆（601 实证：setImageURI 有 String/Uri 两族重载）。*/
    private static final String CL_DRAWN = "com.facebook.drawee.view.SimpleDraweeView";
    private static final String M_SET_URI = "setImageURI";

    /** 命中次数：只在前若干次打日志，列表滚动会反复取图。*/
    private static final AtomicInteger sHits = new AtomicInteger();

    private IconDrawHook() {
    }

    public static void install(XC_LoadPackage.LoadPackageParam lpparam) {
        Class<?> clazz = HookUtil.findClassQuiet(CL_DRAWN, lpparam.classLoader);
        if (clazz == null) {
            // 首页还没画过图时 Fresco 可能尚未加载：交给侦察兵等它进内存再挂
            HookScout.await(CL_DRAWN, IconDrawHook::hook);
            return;
        }
        hook(clazz);
    }

    private static void hook(Class<?> clazz) {
        int n = HookUtil.hookAllByName(GROUP, clazz, M_SET_URI, CALLBACK);
        if (n > 0) {
            HookReport.ok(GROUP, CL_DRAWN + "#" + M_SET_URI, "按名全挂 " + n + " 个重载");
        } else {
            HookReport.fail(GROUP, CL_DRAWN + "#" + M_SET_URI, "一个重载都没挂上");
        }
    }

    private static final XC_MethodHook CALLBACK = new XC_MethodHook() {
        @Override
        protected void beforeHookedMethod(MethodHookParam param) {
            try {
                Object[] args = param.args;
                if (args == null || args.length == 0) return;
                Object arg = args[0];
                String url = arg instanceof Uri ? arg.toString()
                        : (arg instanceof String ? (String) arg : null);
                if (!Consts.isIconUrl(url)) return;   // 正常网络图（含重入的 content://）一律放行
                String id = Consts.iconIdFromUrl(url);
                String local = id == null ? null : IconStore.contentUrl(id);
                if (local == null) return;
                // 先算好本地地址再拦原方法：解析失败时宁可让原逻辑跑，也不要留个空白位
                param.setResult(null);
                XposedHelpers.callMethod(param.thisObject, M_SET_URI, Uri.parse(local));
                int n = sHits.incrementAndGet();
                if (n == 1) {
                    // v660：假域名被真正接下并换成本地图；这一条出现就说明「最后一公里」通了
                    HookReport.once(GROUP, M_SET_URI + "#hit",
                            "首次命中 " + id + " → content://（Fresco 已按本地图加载）");
                    HookReport.publish(ConfigRepository.context());
                }
                if (n <= 8) Log.d("图标改本地: " + id + " → " + local + "（第 " + n + " 次）");
            } catch (Throwable t) {
                Log.v("图标改本地失败: " + HookUtil.shortMsg(t));
            }
        }
    };
}

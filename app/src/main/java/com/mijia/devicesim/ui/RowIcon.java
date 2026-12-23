/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-20 23:40:00 +08:00
 */
package com.mijia.devicesim.ui;

import android.content.Context;
import android.graphics.Bitmap;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import android.view.View;
import android.widget.ImageView;

import com.mijia.devicesim.core.IconStore;
import com.mijia.devicesim.core.MijiaIcons;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * v655：设备列表每行行首那张小图（模拟设备与真实设备两段共用）。
 *
 * <p>取值顺序和「米家会画哪张图」对齐，先近后远：
 * <ol>
 *   <li>{@code iconId} —— 用户自己换的那张（{@link IconStore}，files/icons 或 assets）；</li>
 *   <li>型号名 —— 内置图标包 {@code assets/icons/&lt;model&gt;.webp}，1602 张，纯本地；</li>
 *   <li>云端产品图 —— {@link MijiaIcons#iconFor} 查到的米家官方图，交给
 *       {@link ModelIconLoader} 走磁盘缓存，不重复联网。</li>
 * </ol>
 *
 * <p>为什么不直接复用 {@code IconDrawHook} 那条链：那条是给<b>米家进程</b>画的，
 * 走 Fresco + 自家域名；这里是模块自己的进程，本地解码比绕一圈 provider 更快。
 *
 * <p>解码放后台（40dp 缩略图，几十张滚动起来同步解码会掉帧），回来时按 tag 核对，
 * 复用的 View 不会串图。取不到图时保持 {@code INVISIBLE} 而不是 {@code GONE} ——
 * 行高和文字起始位置不跟着图片有没有跳。
 */
final class RowIcon {

    private RowIcon() {
    }

    /** 4MB 够放两三百张 40dp 缩略图，列表来回滚不用重复解码。*/
    private static final LruCache<String, Bitmap> CACHE =
            new LruCache<String, Bitmap>(4 * 1024 * 1024) {
                @Override
                protected int sizeOf(String key, Bitmap value) {
                    return value.getByteCount();
                }
            };

    private static final ExecutorService POOL = Executors.newFixedThreadPool(2, r -> {
        Thread t = new Thread(r, "row-icon");
        t.setPriority(Thread.NORM_PRIORITY - 1);
        t.setDaemon(true);
        return t;
    });

    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    /**
     * 给一行的 ImageView 铺图。
     *
     * @param iconId 用户换过的图标 id，空串/null 表示没换过
     * @param model  型号，空串/null 表示拿不到型号
     * @param px     目标边长（像素）
     */
    static void bind(ImageView iv, String iconId, String model, int px) {
        if (iv == null) return;
        final String id = iconId == null ? "" : iconId.trim();
        final String mdl = model == null ? "" : model.trim();
        if (id.isEmpty() && mdl.isEmpty()) {
            iv.setTag(null);
            iv.setImageDrawable(null);
            iv.setVisibility(View.GONE);
            return;
        }
        final String key = (id.isEmpty() ? "m:" + mdl : "i:" + id) + "@" + px;
        iv.setTag(key);
        Bitmap hit = CACHE.get(key);
        if (hit != null) {
            iv.setImageBitmap(hit);
            iv.setVisibility(View.VISIBLE);
            return;
        }
        iv.setImageDrawable(null);
        iv.setVisibility(View.INVISIBLE);
        final Context app = iv.getContext().getApplicationContext();
        POOL.execute(() -> {
            final Bitmap bmp = decode(app, id, mdl, px);
            if (bmp == null) {
                // 本地两张都没有：退回米家云端产品图。这一步需要网络/磁盘 IO，
                // 交回主线程由 ModelIconLoader 自己排线程，它自带 tag 核对。
                MAIN.post(() -> {
                    if (!key.equals(iv.getTag())) return;
                    String url = MijiaIcons.iconFor(app, mdl);
                    if (url == null) return;
                    iv.setVisibility(View.VISIBLE);
                    ModelIconLoader.load(iv, url, px);
                });
                return;
            }
            MAIN.post(() -> {
                if (!key.equals(iv.getTag())) return;
                CACHE.put(key, bmp);
                iv.setImageBitmap(bmp);
                iv.setVisibility(View.VISIBLE);
            });
        });
    }

    /** 后台解码：先自定义图标，再按型号找内置图标包。都取不到返回 null。*/
    private static Bitmap decode(Context app, String id, String mdl, int px) {
        if (!id.isEmpty()) {
            Bitmap b = IconStore.load(app, id, px);
            if (b != null) return b;
        }
        if (!mdl.isEmpty()) return IconStore.load(app, mdl, px);
        return null;
    }
}

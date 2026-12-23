/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-20 12:45:00 +08:00
 */
package com.mijia.devicesim.core;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * 模拟设备的自定义图标（v642）。
 *
 * <p>米家画设备图只认一个东西：{@code Device.icon} 那串 URL（见 {@link MijiaIcons}）。
 * 以前那串永远是云端 product-center 的图，用户换不了；这里把「换图」拆成两步：
 * 选中的图落盘到模块自己的 {@code files/icons/&lt;id&gt;.webp}，然后让配置记住 id，
 * 注入层把 URL 换成本地地址，由 {@code ConfigProvider#openFile} 把文件递给米家进程里的图片加载器。
 *
 * <p>v643 修正：交给宿主的那串 URL 不能直接是 {@code content://} —— 宿主两处门只放 http/https
 * 前缀（附一百零六）。现在给 {@code https://icon.mijia-sim.local/&lt;id&gt;}，
 * 再由 {@code IconDrawHook} 在 {@code SimpleDraweeView.setImageURI} 处换成 content://。
 *
 * <p>为什么不直接写 {@code file://}：米家读的是 <b>它自己 uid</b> 的路径，模块私有目录
 * 它读不到；走 Provider 才有跨进程读权限，而且 Provider 本来就带调用方 uid 白名单。
 *
 * <p>内置图标包来自 assets/icons，文件名就是型号（{@code yeelink.light.color1.webp}），
 * 共 1602 张，与型号库同一套命名，挑的时候按型号搜就行。
 */
public final class IconStore {

    private IconStore() {
    }

    /** files/icons 与 assets/icons 同名，id 就是不带扩展名的文件名。*/
    private static final String DIR = "icons";
    /**
     * 统一存 WebP（v642 定下来的）：内置包 1602 张原图是 PNG，共 16MB；
     * 转 lossy WebP(q88) 后 3.2MB，画质在设备图这个尺寸看不出差别，而模块本身才 6MB，
     * 不该为了图标包胖三倍。磁盘副本与 assets 用同一套扩展名，省得两处判断。
     */
    private static final String EXT = ".webp";

    /** 自定义图片（相册导入）的 id 前缀，与内置型号区分开。*/
    private static final String CUSTOM_PREFIX = "custom_";

    /** 相册图落盘前的最大边：米家画设备图最大也就一百多 dp，512 足够，太大只是浪费磁盘。*/
    private static final int MAX_SIDE = 512;

    private static volatile String[] sBuiltin;

    /** 内置图标 id 列表（= 型号名，已排序）。整个进程只列一次目录。*/
    public static String[] builtin(Context ctx) {
        String[] cached = sBuiltin;
        if (cached != null) return cached;
        synchronized (IconStore.class) {
            if (sBuiltin != null) return sBuiltin;
            String[] names;
            try {
                Context mod = ModuleContext.of(ctx);
                names = mod == null ? new String[0] : mod.getAssets().list(DIR);
            } catch (Throwable t) {
                Log.w("内置图标列表读取失败: " + t);
                names = new String[0];
            }
            int n = 0;
            String[] ids = new String[names == null ? 0 : names.length];
            for (String name : names == null ? new String[0] : names) {
                if (name == null || !name.toLowerCase(Locale.ROOT).endsWith(EXT)) continue;
                ids[n++] = name.substring(0, name.length() - EXT.length());
            }
            String[] out = Arrays.copyOf(ids, n);
            Arrays.sort(out);
            sBuiltin = out;
            Log.d("内置图标 " + out.length + " 张");
            return out;
        }
    }

    public static File dir(Context ctx) {
        File d = new File(ctx.getFilesDir(), DIR);
        if (!d.exists() && !d.mkdirs()) Log.w("图标目录创建失败: " + d);
        return d;
    }

    public static File file(Context ctx, String id) {
        return new File(dir(ctx), safeName(id) + EXT);
    }

    public static boolean exists(Context ctx, String id) {
        return id != null && !id.isEmpty() && file(ctx, id).isFile();
    }

    /** 文件名只允许型号字符与自定义前缀，挡掉 ../ 这类路径穿越（id 来自配置，配置可被导入）。*/
    static String safeName(String id) {
        if (id == null) return "";
        StringBuilder sb = new StringBuilder(id.length());
        for (int i = 0; i < id.length(); i++) {
            char c = id.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9') || c == '.' || c == '_' || c == '-';
            if (ok) sb.append(c);
        }
        return sb.toString();
    }

    /**
     * 把内置图标复制到 files/icons。已经复制过就直接返回 id（同一张图多台设备共用一份）。
     * 失败返回 null。
     */
    public static String copyBuiltin(Context ctx, String id) {
        String safe = safeName(id);
        if (safe.isEmpty()) return null;
        File dst = new File(dir(ctx), safe + EXT);
        if (dst.isFile() && dst.length() > 0) return safe;
        InputStream in = null;
        FileOutputStream out = null;
        try {
            Context mod = ModuleContext.of(ctx);
            if (mod == null) return null;
            in = mod.getAssets().open(DIR + "/" + safe + EXT);
            out = new FileOutputStream(dst);
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            out.flush();
            return dst.length() > 0 ? safe : null;
        } catch (Throwable t) {
            Log.w("内置图标复制失败 " + safe + ": " + t);
            dst.delete();
            return null;
        } finally {
            closeQuietly(in);
            closeQuietly(out);
        }
    }

    /**
     * 相册/文件选择器给的图：解码 → 缩到最长边 512 → 存成 custom_&lt;时间戳&gt;.webp。
     * 返回新 id；失败返回 null（调用方给个「导入失败」提示就行）。
     */
    public static String importFromUri(Context ctx, Uri uri) {
        if (uri == null) return null;
        InputStream in = null;
        try {
            in = ctx.getContentResolver().openInputStream(uri);
            if (in == null) return null;
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeStream(in, null, bounds);
            closeQuietly(in);
            in = null;
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null;
            BitmapFactory.Options opt = new BitmapFactory.Options();
            int side = Math.max(bounds.outWidth, bounds.outHeight);
            int sample = 1;
            while (side / sample > MAX_SIDE * 2) sample *= 2;
            opt.inSampleSize = sample;
            in = ctx.getContentResolver().openInputStream(uri);
            if (in == null) return null;
            Bitmap bmp = BitmapFactory.decodeStream(in, null, opt);
            if (bmp == null) return null;
            Bitmap scaled = bmp;
            int maxSide = Math.max(bmp.getWidth(), bmp.getHeight());
            if (maxSide > MAX_SIDE) {
                float k = (float) MAX_SIDE / maxSide;
                scaled = Bitmap.createScaledBitmap(bmp,
                        Math.max(1, Math.round(bmp.getWidth() * k)),
                        Math.max(1, Math.round(bmp.getHeight() * k)), true);
                if (scaled != bmp) bmp.recycle();
            }
            String id = CUSTOM_PREFIX + System.currentTimeMillis();
            File dst = file(ctx, id);
            FileOutputStream out = new FileOutputStream(dst);
            boolean ok;
            try {
                ok = scaled.compress(Bitmap.CompressFormat.WEBP, 90, out);
                out.flush();
            } finally {
                closeQuietly(out);
                scaled.recycle();
            }
            return ok ? id : null;
        } catch (Throwable t) {
            Log.w("相册图标导入失败: " + t);
            return null;
        } finally {
            closeQuietly(in);
        }
    }

    /** 缩略图：先看 files/icons，再退回 assets 里同名那张（内置图标没被选过时只有 assets）。*/
    public static Bitmap load(Context ctx, String id, int px) {
        String safe = safeName(id);
        if (safe.isEmpty()) return null;
        File f = new File(dir(ctx), safe + EXT);
        Bitmap bmp = decode(f, px);
        if (bmp != null) return bmp;
        try {
            Context mod = ModuleContext.of(ctx);
            if (mod == null) return null;
            InputStream in = mod.getAssets().open(DIR + "/" + safe + EXT);
            try {
                BitmapFactory.Options opt = new BitmapFactory.Options();
                opt.inSampleSize = sampleFor(mod, DIR + "/" + safe + EXT, px);
                return BitmapFactory.decodeStream(in, null, opt);
            } finally {
                closeQuietly(in);
            }
        } catch (Throwable t) {
            return null;
        }
    }

    private static Bitmap decode(File f, int px) {
        if (f == null || !f.isFile()) return null;
        try {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(f.getAbsolutePath(), bounds);
            BitmapFactory.Options opt = new BitmapFactory.Options();
            int side = Math.max(bounds.outWidth, bounds.outHeight);
            int sample = 1;
            int want = px <= 0 ? 96 : px;
            while (side / sample > want * 2) sample *= 2;
            opt.inSampleSize = sample;
            return BitmapFactory.decodeFile(f.getAbsolutePath(), opt);
        } catch (Throwable t) {
            return null;
        }
    }

    private static int sampleFor(Context mod, String path, int px) {
        try {
            InputStream in = mod.getAssets().open(path);
            try {
                BitmapFactory.Options bounds = new BitmapFactory.Options();
                bounds.inJustDecodeBounds = true;
                BitmapFactory.decodeStream(in, null, bounds);
                int side = Math.max(bounds.outWidth, bounds.outHeight);
                int want = px <= 0 ? 96 : px;
                int sample = 1;
                while (side / sample > want * 2) sample *= 2;
                return sample;
            } finally {
                closeQuietly(in);
            }
        } catch (Throwable t) {
            return 1;
        }
    }

    /**
     * 米家要的 URL（v643 改口径）。
     *
     * <p>v642 这里直接给 {@code content://}，静态复核发现走不通：宿主
     * {@code _m_j.ni4.o0000oo} 先 {@code startsWith("http")}，不满足就 {@code setImageURI(null)}；
     * {@code _m_j.w41 / _m_j.jia.onBindViewHolder} 只认 {@code "https://"} 前缀，否则换成
     * {@code res://} 占位图（见 docs/HOOKS.md 附一百零六）。所以这里给 https 形状的地址，
     * 由 {@link com.mijia.devicesim.hook.IconDrawHook} 在 {@code SimpleDraweeView.setImageURI}
     * 处换成本地 {@code content://}（{@link #contentUrl}）。末尾 {@code ?v=} 让换图后 URL 跟着变，
     * 宿主图片缓存不会继续用旧的。
     */
    public static String url(String id) {
        String safe = safeName(id);
        if (safe.isEmpty()) return null;
        return Consts.ICON_URL_PREFIX + safe + "?v=" + Integer.toHexString(safe.hashCode());
    }

    /** 真正递字节的本地地址：只给 {@link com.mijia.devicesim.hook.IconDrawHook} 用。*/
    public static String contentUrl(String id) {
        String safe = safeName(id);
        if (safe.isEmpty()) return null;
        return Consts.PROVIDER_BASE + "/icon/" + safe + "?v=" + Integer.toHexString(safe.hashCode());
    }

    /**
     * 已落盘的自定义图标 id（{@code custom_*}，已排序）。
     *
     * <p>v670：整份备份要把这些文件一起带走 —— 配置里只记了 id，文件不跟包走的话，
     * 换机后 {@code iconId} 指向不存在的图，设备图就空了。
     */
    public static List<String> listCustom(Context ctx) {
        List<String> out = new java.util.ArrayList<>();
        File[] files = dir(ctx).listFiles((d, name) -> name.startsWith(CUSTOM_PREFIX) && name.endsWith(EXT));
        if (files == null) return out;
        for (File f : files) {
            String id = f.getName().substring(0, f.getName().length() - EXT.length());
            if (f.isFile() && f.length() > 0) out.add(id);
        }
        java.util.Collections.sort(out);
        return out;
    }

    /** 读一张自定义图标的原始字节；读不到返回 null。备份用。*/
    public static byte[] readBytes(Context ctx, String id) {
        File f = file(ctx, id);
        if (!f.isFile() || f.length() == 0) return null;
        try (FileInputStream in = new FileInputStream(f)) {
            java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream((int) f.length());
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
            return bo.toByteArray();
        } catch (Throwable t) {
            Log.w("图标读取失败 " + id + ": " + t);
            return null;
        }
    }

    /**
     * 把备份里的字节写回 {@code files/icons}。
     *
     * <p>只写 {@code custom_*}：内置图来自 assets，包里再塞一份没有意义，也不该让备份去覆盖它。
     * 同名文件已存在且大小一致就跳过（重复导入同一份备份不会反复写盘）。
     */
    public static boolean saveCustom(Context ctx, String id, byte[] bytes) {
        String safe = safeName(id);
        if (!safe.startsWith(CUSTOM_PREFIX) || bytes == null || bytes.length == 0) return false;
        File dst = new File(dir(ctx), safe + EXT);
        if (dst.isFile() && dst.length() == bytes.length) return true;
        File tmp = new File(dst.getPath() + ".tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(bytes);
            out.flush();
        } catch (Throwable t) {
            tmp.delete();
            Log.w("图标写回失败 " + safe + ": " + t);
            return false;
        }
        if (tmp.renameTo(dst)) return true;
        tmp.delete();
        return false;
    }

    /** 删除一张自定义图标（内置的删不掉，删了下次还能复制回来，只是浪费一次 IO）。*/
    public static void deleteCustom(Context ctx, String id) {
        String safe = safeName(id);
        if (!safe.startsWith(CUSTOM_PREFIX)) return;
        File f = new File(dir(ctx), safe + EXT);
        if (f.isFile() && !f.delete()) Log.w("自定义图标删除失败: " + f);
    }

    private static void closeQuietly(java.io.Closeable c) {
        if (c == null) return;
        try {
            c.close();
        } catch (Throwable ignored) {
        }
    }
}

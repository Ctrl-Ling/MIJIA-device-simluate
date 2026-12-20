package com.mijia.devicesim.core;

import java.io.File;
import java.util.Locale;

/**
 * 夜间自查第 13 轮：型号 spec 的「本进程镜像」作废口。
 *
 * <p>{@link ConfigChannel#readSpec} 每成功读到一份 spec 都会顺手往本进程镜像写一份
 * {@code files/specs/<model>.json}（给米家进程 Provider 不通时兜底），
 * {@link SpecFetcher} 落地时也是双写 Provider + 镜像。但删除只删 Provider 那份：
 * 删完再取，{@code readSpec} 依次走「根兜底 → Provider → 本进程镜像」，
 * 前两路都空了、最后一步又把刚删的那份原样取回来 —— 界面上的现象就是
 * 「型号库里删掉了，设备页还显示有这个型号的 spec」，重启前一直如此。
 *
 * <p>删除这类镜像不能算「删用户数据」：它是 {@code readSpec} 读穿时自己写下的副本，
 * 真源是 Provider；Provider 侧确认删成功后这里才作废。同一型号仅大小写/首尾空白不同的
 * 兄弟文件一并删（第 12 轮起型号按忽略大小写认同一份，留着兄弟等于没删）。
 */
public final class SpecMirror {

    private SpecMirror() {
    }

    /** 镜像目录名，与 {@code readSpec} 一致。*/
    static final String DIR = "specs";

    /**
     * 与 {@link ConfigChannel#safeFileName} 同一口径：只保留字母数字与 {@code . - _}，最长 160。
     * {@code readSpec} / {@link SpecFetcher} 落镜像时用的是那个函数，这里必须逐字对齐，
     * 否则「型号里带空格」的镜像就删不掉。
     */
    static String safeName(String raw) {
        if (raw == null || raw.isEmpty()) return "_empty";
        StringBuilder sb = new StringBuilder(raw.length());
        for (int i = 0; i < raw.length() && sb.length() < 160; i++) {
            char c = raw.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')
                    || c == '.' || c == '-' || c == '_';
            sb.append(ok ? c : '_');
        }
        return sb.toString();
    }

    /**
     * 删掉本进程镜像里这份型号的 spec，返回<b>真正删掉的文件数</b>（删不掉的不计，
     * 调用方据此决定要不要说「删干净了」，不拿「调用过」当成功）。
     *
     * <p>{@code .json} 与写一半留下的 {@code .json.tmp} 都算。空白型号一律返回 0：
     * 不能让一个空串把所有 spec 都删掉。
     */
    public static int purge(File filesDir, String model) {
        if (filesDir == null || model == null) return 0;
        String want = model.trim();
        if (want.isEmpty()) return 0;
        File dir = new File(filesDir, DIR);
        if (!dir.isDirectory()) return 0;
        String stem = safeName(want).toLowerCase(Locale.ROOT);
        if (stem.isEmpty() || "_empty".equals(stem)) return 0;
        File[] files = dir.listFiles();
        if (files == null) return 0;
        int dropped = 0;
        for (File f : files) {
            if (f == null || !f.isFile()) continue;
            String name = f.getName();
            if (name.endsWith(".tmp")) name = name.substring(0, name.length() - 4);
            if (!name.toLowerCase(Locale.ROOT).equals(stem + ".json")) continue;
            if (f.delete()) dropped++;
        }
        return dropped;
    }

    /** 这份型号在本进程镜像里还剩几份（含大小写兄弟与 .tmp），给回读校验用。*/
    public static int count(File filesDir, String model) {
        if (filesDir == null || model == null) return 0;
        String want = model.trim();
        if (want.isEmpty()) return 0;
        File dir = new File(filesDir, DIR);
        if (!dir.isDirectory()) return 0;
        String stem = safeName(want).toLowerCase(Locale.ROOT);
        if (stem.isEmpty() || "_empty".equals(stem)) return 0;
        File[] files = dir.listFiles();
        if (files == null) return 0;
        int n = 0;
        for (File f : files) {
            if (f == null || !f.isFile()) continue;
            String name = f.getName();
            if (name.endsWith(".tmp")) name = name.substring(0, name.length() - 4);
            if (name.toLowerCase(Locale.ROOT).equals(stem + ".json")) n++;
        }
        return n;
    }
}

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

    /**
     * 夜间自查第 23 轮：把「哪些文件名算这份型号」抽成纯函数，供 Provider 侧删除共用。
     *
     * <p>读侧（{@link SpecRepository#loadJson}）从第 12 轮起就把「仅大小写 / 首尾空白不同」的
     * 型号认成同一份，而 Provider 的删除只删 {@code safeFileName(model)} 恰好那一个文件：
     * 用户删掉 {@code xiaomi.airp.ua3}，兄弟文件 {@code XIAOMI.AIRP.UA3.json} 还在，
     * 读侧的兜底立刻把它端回来 —— 表现就是「型号库里删了，设备页还在，重启也在」。
     * 读和删必须用同一把尺子，否则删不干净。</p>
     *
     * @param fileStems 目录里的文件名（去掉 {@code .json}）
     * @param model     要删的型号
     * @return 应当删掉的文件名（去 {@code .json}，保持目录顺序，去重）；空白型号返回空表，
     *         绝不能拿一个空串把整个型号库删光
     */
    public static java.util.List<String> victims(java.util.Collection<String> fileStems, String model) {
        java.util.List<String> out = new java.util.ArrayList<>();
        if (fileStems == null || model == null) return out;
        String want = model.trim();
        if (want.isEmpty()) return out;
        String stem = safeName(want).toLowerCase(Locale.ROOT);
        if (stem.isEmpty() || "_empty".equals(stem)) return out;
        java.util.Set<String> seen = new java.util.LinkedHashSet<>();
        for (String raw : fileStems) {
            if (raw == null) continue;
            String name = raw;
            if (name.endsWith(".json")) name = name.substring(0, name.length() - 5);
            if (name.isEmpty()) continue;
            if (!name.toLowerCase(Locale.ROOT).equals(stem)) continue;
            if (seen.add(name)) out.add(name);
        }
        return out;
    }

    /**
     * 夜间自查第 25 轮：把「按文件名列出的一堆 stem」按**读侧的尺子**合并成一份清单。
     *
     * <p>读侧（{@code readSpec} / {@code loadJson} / 第 23 轮的删除）都认「trim + safeName +
     * 忽略大小写」即同一份 spec，而型号清单这条链一直按**文件**列：同一个型号的大小写兄弟会
     * 各占一行、各占一条。后果不只是型号库里多一行 —— 导出全库 spec 时按清单逐条取，
     * {@code forModel} 的兜底又把两条读成同一份内容，导出的 JSON 里就同一型号写了两遍；
     * 整份备份（按 model 做 key）同理多存一份；再导回来还会照着两个大小写各写一个文件，
     * 等于自己把大小写兄弟繁殖出来。</p>
     *
     * <p>这里只做分组，不猜哪个大小写才是「正统」：组内按传入顺序保留**第一个** stem
     * （清单是按文件名排过序的，所以结果稳定），重复的 stem 去掉。空 stem 与 {@code _empty}
     * 一律不进清单（{@code safeName("")} 就是 {@code _empty}，它不是一个型号）。</p>
     *
     * @return 保序的「同一份 spec 的 key → 该 key 下所有 stem」，key 用 trim + safeName + 小写
     */
    public static java.util.LinkedHashMap<String, java.util.List<String>> byModel(
            java.util.Collection<String> fileStems) {
        java.util.LinkedHashMap<String, java.util.List<String>> out = new java.util.LinkedHashMap<>();
        if (fileStems == null) return out;
        for (String raw : fileStems) {
            if (raw == null) continue;
            String stem = raw;
            if (stem.endsWith(".json")) stem = stem.substring(0, stem.length() - 5);
            stem = stem.trim();
            if (stem.isEmpty()) continue;
            String key = safeName(stem).toLowerCase(Locale.ROOT);
            if (key.isEmpty() || "_empty".equals(key)) continue;
            java.util.List<String> group = out.get(key);
            if (group == null) {
                group = new java.util.ArrayList<>();
                out.put(key, group);
            }
            if (!group.contains(stem)) group.add(stem);
        }
        return out;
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

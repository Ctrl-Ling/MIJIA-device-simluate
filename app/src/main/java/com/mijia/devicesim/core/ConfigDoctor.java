/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-20 21:40:00 +08:00
 */
package com.mijia.devicesim.core;

import android.content.Context;

import java.io.File;
import java.io.FileInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.List;

/**
 * v675：配置体检与一键修复。
 *
 * <p>背景：设备列表显示「共 0 台」，但设备可能还在三四个地方各有一份 ——
 * Provider 的 config.json、本进程的本地镜像、{@code /data/local/tmp} 的 adb 兜底文件、
 * 以及保存时轮转出来的上一版备份。以前这些地方谁有内容、谁被写坏，界面上完全看不出来，
 * 只能在「导入成功但还是空」这个现象上反复猜。</p>
 *
 * <p>这里做两件事：</p>
 * <ol>
 *   <li>{@link #scan} 把每个通道的「字节数 + 能解析出几台」摆出来，再附带一次落盘探针，
 *       一眼看出是「写不进去」还是「读的路径不对」；</li>
 *   <li>{@link #repair} 拿台数最多的那一份写回 Provider + 本地镜像，写不进 Provider
 *       就至少让它留在内存里给界面看，别再一次静默清空。</li>
 * </ol>
 */
public final class ConfigDoctor {

    private ConfigDoctor() {
    }

    private static final Charset UTF8 = Charset.forName("UTF-8");
    /** 单份候选的读取上限：配置最多几百 KB，超了就当读坏了，不往内存里灌。*/
    private static final int MAX_READ_BYTES = 2 * 1024 * 1024;

    /** 一个候选来源。*/
    public static final class Entry {
        public final String label;
        public final String json;
        public final int devices;
        public final long bytes;
        /** 这一份的值不值得拿来修复（有内容且解析出设备）。*/
        public final boolean usable;

        Entry(String label, String json) {
            this.label = label;
            this.json = json;
            this.bytes = json == null ? 0 : json.getBytes(UTF8).length;
            int n = 0;
            if (json != null && !json.trim().isEmpty()) {
                try {
                    n = SimConfig.parse(json).size();
                } catch (Throwable t) {
                    n = 0;
                }
            }
            this.devices = n;
            this.usable = n > 0;
        }
    }

    public static final class Scan {
        public String currentSource = Consts.SOURCE_NONE;
        public int currentDevices;
        public final List<Entry> entries = new ArrayList<>();
        /** null 表示落盘正常；否则是写不进去的原因。*/
        public String probeError;
        /** 本模块 files 目录剩余空间，-1 表示取不到。*/
        public long freeBytes = -1;
        /** 最近一次真实保存失败的原因（来自 ConfigRepository），成功过就是 null。*/
        public String lastSaveError;
        /** 台数最多的那一份，没有就是 null。*/
        public Entry best;
    }

    /** 扫一遍所有通道。纯读，不改任何东西，可以随便点。*/
    public static Scan scan(Context ctx) {
        Scan s = new Scan();
        if (ctx == null) return s;
        s.currentSource = ConfigRepository.source();
        try {
            SimConfig cur = ConfigRepository.current();
            s.currentDevices = cur == null ? 0 : cur.size();
        } catch (Throwable ignored) {
            s.currentDevices = 0;
        }

        add(s, "Provider（米家读的就是这份）",
                ConfigChannel.providerGet(ctx, Consts.CALL_GET_CONFIG, null));
        add(s, "本机镜像（上次成功读到的那一份）",
                ConfigChannel.mirrorRead(ctx, Consts.MIRROR_CONFIG));
        add(s, "adb 兜底文件 /data/local/tmp", ConfigChannel.rootFile("config.json"));
        if (s.currentDevices > 0) {
            // 内存里的这一份也列出来：导入后没落盘时，它是唯一还活着的那份
            Entry cur = new Entry("界面内存", currentJson());
            s.entries.add(cur);
        }

        List<File> backups = ConfigRepository.backupFiles(ctx);
        for (int i = 0; i < backups.size(); i++) {
            add(s, "上一版备份" + (i + 1), readFile(backups.get(i)));
        }

        s.probeError = ConfigChannel.probeProviderWrite(ctx);
        s.freeBytes = ConfigChannel.freeBytes(ctx);
        s.lastSaveError = ConfigRepository.lastSaveError();

        for (Entry e : s.entries) {
            if (!e.usable) continue;
            if (s.best == null || e.devices > s.best.devices) s.best = e;
        }
        return s;
    }

    private static void add(Scan s, String label, String json) {
        if (json == null || json.trim().isEmpty()) return;
        s.entries.add(new Entry(label, json));
    }

    private static String currentJson() {
        try {
            SimConfig cur = ConfigRepository.current();
            return cur == null ? null : cur.toJsonString();
        } catch (Throwable t) {
            return null;
        }
    }

    private static String readFile(File f) {
        if (f == null || !f.isFile() || f.length() <= 0 || f.length() > MAX_READ_BYTES) return null;
        try (FileInputStream in = new FileInputStream(f)) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream((int) f.length());
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            String s = new String(bos.toByteArray(), UTF8).trim();
            return s.isEmpty() ? null : s;
        } catch (Throwable t) {
            return null;
        }
    }

    /** 给弹窗用的多行文本。*/
    public static String describe(Scan s) {
        if (s == null) return "没扫出东西";
        StringBuilder b = new StringBuilder();
        b.append("界面这一份：来源 ").append(sourceLabel(s.currentSource))
                .append("，").append(s.currentDevices).append(" 台\n");
        if (s.entries.isEmpty()) {
            b.append("\n四个通道全都是空的 —— 配置确实不在这台设备上了，")
                    .append("只能靠备份文件导入或重新添加。\n");
        } else {
            b.append('\n');
            for (Entry e : s.entries) {
                b.append("· ").append(e.label).append("：").append(e.devices).append(" 台 / ")
                        .append(size(e.bytes)).append('\n');
            }
        }
        b.append("\n数据目录剩余空间：").append(s.freeBytes < 0 ? "取不到" : size(s.freeBytes));
        b.append("\n落盘探针（64KB）：");
        b.append(s.probeError == null ? "写入正常" : "写不进去 —— " + s.probeError);
        if (s.lastSaveError != null && !s.lastSaveError.isEmpty()) {
            b.append("\n最近一次保存失败：").append(s.lastSaveError);
        }
        if (s.best != null) {
            b.append("\n\n台数最多的是「").append(s.best.label).append("」（")
                    .append(s.best.devices).append(" 台）。点下面的按钮把它写回 Provider 和本机镜像。");
        }
        return b.toString();
    }

    /** 拿台数最多的那份写回 Provider + 本机镜像。返回一段可以直接弹给用户看的结果。*/
    public static String repair(Context ctx, Scan s) {
        if (ctx == null || s == null || s.best == null) return "没有可用的候选，没法修复";
        final String json = s.best.json;
        final String from = s.best.label;
        StringBuilder b = new StringBuilder();
        b.append("从「").append(from).append("」修复（").append(s.best.devices).append(" 台）：\n\n");

        String err = ConfigChannel.providerPutError(ctx, Consts.CALL_PUT_CONFIG, null, json);
        if (err == null) {
            b.append("· Provider：写成功\n");
        } else {
            b.append("· Provider：写失败 —— ").append(err).append('\n');
        }
        boolean mirrorOk = ConfigChannel.mirrorWrite(ctx, Consts.MIRROR_CONFIG, json);
        b.append("· 本机镜像：").append(mirrorOk ? "写成功" : "写失败").append('\n');

        if (err == null) ConfigChannel.notifyConfigChanged(ctx);

        ConfigRepository.reload();
        int after = ConfigRepository.current() == null ? 0 : ConfigRepository.current().size();
        String src = ConfigRepository.source();
        b.append("· 重读：").append(after).append(" 台（来源 ").append(sourceLabel(src)).append("）\n");

        // v677：只有在「内存里没有更晚的内容」时才挂到内存上，别拿旧备份盖掉刚改的东西
        int cur = 0;
        try {
            cur = ConfigRepository.current() == null ? 0 : ConfigRepository.current().size();
        } catch (Throwable ignored) {
        }
        if (cur > s.best.devices) {
            b.append("\n· 内存里现在有 ").append(cur)
                    .append(" 台，比这份多，就不覆盖了（如需强制，先导出再导入这份）\n");
            return b.toString();
        }
        if (after <= 0 && err == null) {
            // 写进去了却读不回来：那就是读路径的问题，先把配置挂在内存里给界面看
            ConfigRepository.adoptInMemory(SimConfig.parse(json), Consts.SOURCE_MIRROR);
            after = ConfigRepository.current() == null ? 0 : ConfigRepository.current().size();
            b.append("· 已把这份配置挂在内存里显示：").append(after).append(" 台（没落盘成功前别关应用）\n");
        } else if (err != null) {
            ConfigRepository.adoptInMemory(SimConfig.parse(json), Consts.SOURCE_MIRROR);
            b.append("· Provider 不通，已先把这份配置挂在内存里：").append(from)
                    .append("，可以去「导出配置」存一份出来\n");
        }
        if (after > 0) {
            b.append("\n设备列表应该马上就有内容了。要让米家也认，去「重启作用域」。");
        }
        return b.toString();
    }

    private static String sourceLabel(String source) {
        if (Consts.SOURCE_PROVIDER.equals(source)) return "Provider";
        if (Consts.SOURCE_MIRROR.equals(source)) return "本机镜像";
        if (Consts.SOURCE_ROOT.equals(source)) return "adb 兜底";
        return "没读到";
    }

    private static String size(long bytes) {
        if (bytes < 1024) return bytes + " B";
        return String.format(java.util.Locale.US, "%.1f KB", bytes / 1024.0);
    }
}

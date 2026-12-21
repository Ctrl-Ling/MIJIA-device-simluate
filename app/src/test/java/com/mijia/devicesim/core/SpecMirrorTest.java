package com.mijia.devicesim.core;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.Charset;
import java.util.Locale;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * 夜间自查第 13 轮：删除型号库里的 spec 后，本进程镜像必须真的清空 ——
 * {@code readSpec} 在 Provider 空的时候会退回镜像，镜像留着就等于「删了还在」。
 */
public class SpecMirrorTest {

    private static final Charset UTF8 = Charset.forName("UTF-8");

    private File root;
    private File dir;

    @Before
    public void setUp() throws Exception {
        root = File.createTempFile("specmirror", "dir");
        assertTrue(root.delete());
        assertTrue(root.mkdirs());
        dir = new File(root, SpecMirror.DIR);
        assertTrue(dir.mkdirs());
    }

    @After
    public void tearDown() {
        wipe(root);
    }

    private static void wipe(File f) {
        if (f == null || !f.exists()) return;
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) wipe(k);
        f.delete();
    }

    private static void spec(File dir, String name, String body) throws Exception {
        File f = new File(dir, name);
        try (FileOutputStream out = new FileOutputStream(f)) {
            out.write(body.getBytes(UTF8));
        }
    }

    private static int filesMatching(File dir, String model) {
        String stem = SpecMirror.safeName(model).toLowerCase(Locale.ROOT) + ".json";
        File[] kids = dir.listFiles();
        int n = 0;
        if (kids == null) return 0;
        for (File k : kids) {
            if (!k.isFile()) continue;
            String name = k.getName();
            if (name.endsWith(".tmp")) name = name.substring(0, name.length() - 4);
            if (name.toLowerCase(Locale.ROOT).equals(stem)) n++;
        }
        return n;
    }

    @Test
    public void 删掉后同型号一份不剩_含大小写兄弟与写一半的tmp() throws Exception {
        spec(dir, "xiaomi.airp.ua3.json", "{}");
        spec(dir, "XIAOMI.AIRP.UA3.json", "{}");
        spec(dir, "xiaomi.airp.ua3.json.tmp", "{}");
        spec(dir, "other.json", "{}");
        assertTrue(new File(dir, "keep").mkdirs());

        assertEquals(3, SpecMirror.purge(root, " XIAOMI.AIRP.UA3 "));
        assertEquals(0, SpecMirror.count(root, "xiaomi.airp.ua3"));
        assertEquals(0, filesMatching(dir, "xiaomi.airp.ua3"));
        assertTrue("别的型号不许动", new File(dir, "other.json").isFile());
        assertTrue("目录里的子目录不动", new File(dir, "keep").isDirectory());
    }

    @Test
    public void 再删一次返回零且不动别的文件() throws Exception {
        spec(dir, "xiaomi.airp.ua3.json", "{}");
        spec(dir, "other.json", "{}");
        assertEquals(1, SpecMirror.purge(root, "xiaomi.airp.ua3"));
        assertEquals(0, SpecMirror.purge(root, "xiaomi.airp.ua3"));
        assertTrue(new File(dir, "other.json").isFile());
    }

    @Test
    public void 前缀相同的型号不被误删() throws Exception {
        spec(dir, "xiaomi.airp.ua3x.json", "{}");
        spec(dir, "xiaomi.airp.ua.json", "{}");
        assertEquals(0, SpecMirror.purge(root, "xiaomi.airp.ua3"));
        assertTrue(new File(dir, "xiaomi.airp.ua3x.json").isFile());
        assertTrue(new File(dir, "xiaomi.airp.ua.json").isFile());
        assertEquals(0, filesMatching(dir, "xiaomi.airp.ua3"));
    }

    @Test
    public void 空白型号一条都不删_空值与零值红线() throws Exception {
        spec(dir, "xiaomi.airp.ua3.json", "{}");
        spec(dir, "other.json", "{}");
        assertEquals(0, SpecMirror.purge(root, ""));
        assertEquals(0, SpecMirror.purge(root, "   "));
        assertEquals(0, SpecMirror.purge(root, null));
        assertEquals(2, dir.listFiles().length);
        assertEquals(0, SpecMirror.count(root, ""));
        assertEquals(0, SpecMirror.count(root, "   "));
    }

    @Test
    public void 目录缺失或为空不抛也不报删成功() {
        assertEquals(0, SpecMirror.purge(null, "xiaomi.airp.ua3"));
        assertEquals(0, SpecMirror.purge(new File(root, "没有这个目录"), "xiaomi.airp.ua3"));
        assertEquals(0, SpecMirror.count(new File(root, "没有这个目录"), "xiaomi.airp.ua3"));
    }

    @Test
    public void 型号带空格斜线时按落盘口径找到同一份镜像() throws Exception {
        assertEquals("xiaomi_airp_ua3", SpecMirror.safeName("xiaomi airp/ua3"));
        assertEquals("_empty", SpecMirror.safeName(""));
        spec(dir, "xiaomi_airp_ua3.json", "{}");
        assertEquals(1, SpecMirror.purge(root, "xiaomi airp/ua3"));
        assertEquals(0, SpecMirror.count(root, "xiaomi airp/ua3"));
    }

    @Test
    public void 大小写与空白不同也算同一份_清完回读为零() throws Exception {
        spec(dir, "Xiaomi.Airp.UA3.json", "{}");
        spec(dir, "xiaomi.airp.ua3.json", "{}");
        assertEquals(2, SpecMirror.count(root, "  xiaomi.airp.ua3 "));
        assertEquals(2, SpecMirror.purge(root, "  xiaomi.airp.ua3 "));
        assertEquals(0, SpecMirror.count(root, "XIAOMI.AIRP.UA3"));
        File[] kids = dir.listFiles();
        assertTrue(kids != null && kids.length == 0);
        assertFalse(new File(dir, "xiaomi.airp.ua3.json").exists());
    }

    // ---------- 第 23 轮：Provider 侧删除与读侧用同一把尺子 ----------

    @Test
    public void 删除名单_大小写兄弟一起删_同前缀型号不动() {
        java.util.List<String> stems = java.util.Arrays.asList(
                "xiaomi.airp.ua3", "XIAOMI.AIRP.UA3", "Xiaomi.Airp.Ua3",
                "xiaomi.airp.ua3x", "xiaomi.airp.ua", "other");
        java.util.List<String> v = SpecMirror.victims(stems, "  xiaomi.airp.ua3 ");
        assertEquals(3, v.size());
        assertEquals(java.util.Arrays.asList("xiaomi.airp.ua3", "XIAOMI.AIRP.UA3", "Xiaomi.Airp.Ua3"), v);
        assertFalse(v.contains("xiaomi.airp.ua3x"));
        assertFalse(v.contains("xiaomi.airp.ua"));
    }

    @Test
    public void 删除名单_空白型号一个人都不删() {
        java.util.List<String> stems = java.util.Arrays.asList("a", "b");
        assertEquals(0, SpecMirror.victims(stems, "").size());
        assertEquals(0, SpecMirror.victims(stems, "   ").size());
        assertEquals(0, SpecMirror.victims(stems, null).size());
        assertEquals(0, SpecMirror.victims(null, "a").size());
        assertEquals(0, SpecMirror.victims(stems, "_empty_").size());
    }

    @Test
    public void 删除名单_按safeFileName同一口径_空格与非法字符也认() {
        // 读侧落盘用 ConfigChannel.safeFileName，删侧必须逐字对齐，否则「型号里带空格」删不掉
        java.util.List<String> stems = java.util.Arrays.asList("xiaomi_airp_ua3", "other");
        assertEquals(java.util.Collections.singletonList("xiaomi_airp_ua3"),
                SpecMirror.victims(stems, "xiaomi airp ua3"));
        // 目录名（带 .json）传进来也认，且结果不带后缀
        assertEquals(java.util.Collections.singletonList("Xiaomi.Airp.UA3"),
                SpecMirror.victims(java.util.Arrays.asList("Xiaomi.Airp.UA3.json"), "xiaomi.airp.ua3"));
    }

    @Test
    public void 删除名单_重复名字只出现一次且保序() {
        java.util.List<String> stems = java.util.Arrays.asList("ua3", "ua3", "UA3");
        assertEquals(java.util.Arrays.asList("ua3", "UA3"), SpecMirror.victims(stems, "ua3"));
    }

    /* ---------- 第 25 轮：型号清单也要按「读侧的尺子」合并 ---------- */

    @Test
    public void 清单合并_大小写兄弟并成一条_同前缀型号一份不动() {
        java.util.LinkedHashMap<String, java.util.List<String>> g = SpecMirror.byModel(
                java.util.Arrays.asList("XIAOMI.AIRP.UA3", "xiaomi.airp.ua3", "xiaomi.airp.ua3x", "ua3"));
        // 同一型号两份文件 → 1 条（以前清单里是 2 条，导出全库 spec 就会写两遍）
        assertEquals(3, g.size());
        assertEquals(java.util.Arrays.asList("XIAOMI.AIRP.UA3", "xiaomi.airp.ua3"),
                g.get("xiaomi.airp.ua3"));
        // 组内取第一个是排过序的那个，显示口径稳定
        assertEquals("XIAOMI.AIRP.UA3", g.get("xiaomi.airp.ua3").get(0));
        // 同前缀的另一个型号绝不能被并进来
        assertEquals(java.util.Collections.singletonList("xiaomi.airp.ua3x"), g.get("xiaomi.airp.ua3x"));
        assertEquals(java.util.Collections.singletonList("ua3"), g.get("ua3"));
    }

    @Test
    public void 清单合并_落在同一个文件名的型号算一条() {
        // safeName 把空格换成下划线：两者落的是同一个 specs/xiaomi_airp_ua3.json
        java.util.LinkedHashMap<String, java.util.List<String>> g = SpecMirror.byModel(
                java.util.Arrays.asList("xiaomi airp ua3", "xiaomi_airp_ua3"));
        assertEquals(1, g.size());
        assertEquals("xiaomi airp ua3", g.values().iterator().next().get(0));
        assertEquals(2, g.values().iterator().next().size());
    }

    @Test
    public void 清单合并_空白与_empty不算型号_完全重复只留一次() {
        assertTrue(SpecMirror.byModel(null).isEmpty());
        assertTrue(SpecMirror.byModel(java.util.Arrays.asList("", "  ", "_empty", ".json")).isEmpty());
        java.util.LinkedHashMap<String, java.util.List<String>> g = SpecMirror.byModel(
                java.util.Arrays.asList("a.json", "A", "a"));
        assertEquals(1, g.size());
        // .json 后缀先剥掉，去掉的是同一个 stem：a / A 两条，重复的 a 不再加
        assertEquals(java.util.Arrays.asList("a", "A"), g.get("a"));
    }

    @Test
    public void 读取选文件_名字逐字相同的那份优先_不被排序更前的兄弟顶掉() {
        // 排序后 ["A","a"]：问 "a" 必须读 "a"（大小写逐字相同），问 "A" 读 "A"
        java.util.List<String> stems = java.util.Arrays.asList("A", "a");
        assertEquals("a", first(stems, "a"));
        assertEquals("A", first(stems, "A"));
        // 首尾空白不影响判定
        assertEquals("a", first(stems, "  a  "));
    }

    @Test
    public void 读取选文件_只有大小写不同的兄弟时读它_不再答没有() {
        // 盘上只有 XIAOMI.AIRP.UA3.json，设备型号写的是小写（第 26 轮真因场景）
        java.util.List<String> stems = java.util.Arrays.asList("XIAOMI.AIRP.UA3");
        assertEquals("XIAOMI.AIRP.UA3", first(stems, "xiaomi.airp.ua3"));
        assertEquals("XIAOMI.AIRP.UA3", first(stems, "xiaomi.airp.ua3 "));
        // 带 .json 传进来也认
        assertEquals("XIAOMI.AIRP.UA3", first(java.util.Arrays.asList("XIAOMI.AIRP.UA3.json"), "Xiaomi.Airp.Ua3"));
    }

    @Test
    public void 读取选文件_safeFileName同一口径_空格与非法字符也认() {
        assertEquals("xiaomi_airp_ua3", first(
                java.util.Arrays.asList("xiaomi_airp_ua3"), "xiaomi airp ua3"));
        // 同前缀型号不许顶替：ua3x / ua 都不是 ua3
        java.util.List<String> stems = java.util.Arrays.asList("xiaomi.airp.ua3x", "xiaomi.airp.ua", "other");
        assertNull(first(stems, "xiaomi.airp.ua3"));
        assertNull(first(stems, ""));
        assertNull(first(null, "xiaomi.airp.ua3"));
        assertNull(first(stems, null));
        // 空白型号绝不能挑到某一份（否则空串读走别人的 spec）
        assertNull(first(java.util.Arrays.asList("_empty", "  "), "   "));
    }

    @Test
    public void 读取选文件_多份兄弟时逐字同名优先_否则取第一个匹配() {
        java.util.List<String> stems = java.util.Arrays.asList("XIAOMI.AIRP.UA3", "Xiaomi.Airp.Ua3", "xiaomi.airp.ua3");
        // 逐字同名那份在，就读它（用户/设备写的那个名字优先，行为与改之前一致）
        assertEquals("xiaomi.airp.ua3", first(stems, "xiaomi.airp.ua3"));
        // 换个目录顺序，兜底仍取排序后的第一份（调用方负责排序，这里验证「取第一个匹配」）
        assertEquals("Xiaomi.Airp.Ua3", first(
                java.util.Arrays.asList("Xiaomi.Airp.Ua3", "XIAOMI.AIRP.UA3"), "xiaomi.airp.ua3"));
    }

    @Test
    public void 候选表_逐字同名排第一_其余兄弟按传入顺序跟在后面() {
        java.util.List<String> stems = java.util.Arrays.asList("XIAOMI_AIRP_UA3", "xiaomi_airp_ua3");
        assertEquals(java.util.Arrays.asList("xiaomi_airp_ua3", "XIAOMI_AIRP_UA3"),
                SpecMirror.candidates(stems, "xiaomi_airp_ua3"));
        // 设备型号大小写与两份都不同：两份都留着，按传入（已排序）顺序，先试第一份
        assertEquals(java.util.Arrays.asList("XIAOMI_AIRP_UA3", "xiaomi_airp_ua3"),
                SpecMirror.candidates(stems, "Xiaomi_Airp_Ua3"));
    }

    @Test
    public void 候选表_第一份坏了还能试到第二份_好副本不被坏副本挡住() {
        // 目录里留过一份 0 字节的 XIAOMI_AIRP_UA3.json + 一份好的 xiaomi_airp_ua3.json；
        // 设备型号写「xiaomi airp ua3」（空格，loadJson 的 equalsIgnoreCase 兜底匹配不到下划线那份）
        java.util.List<String> candidates = SpecMirror.candidates(
                java.util.Arrays.asList("XIAOMI_AIRP_UA3", "xiaomi_airp_ua3"), "xiaomi airp ua3");
        // 只有下划线那份读得出来
        java.util.Set<String> readable = new java.util.HashSet<>(java.util.Collections.singletonList("xiaomi_airp_ua3"));
        String picked = null;
        for (String stem : candidates) {
            if (readable.contains(stem)) {
                picked = stem;
                break;
            }
        }
        assertEquals("xiaomi_airp_ua3", picked);   // 改之前只挑第一份，整台设备读不到
        assertEquals(2, candidates.size());
    }

    @Test
    public void 候选表_空白与_empty与同前缀都不进表_去后缀去重保序() {
        assertTrue(SpecMirror.candidates(null, "a").isEmpty());
        assertTrue(SpecMirror.candidates(java.util.Arrays.asList("a"), null).isEmpty());
        assertTrue(SpecMirror.candidates(java.util.Arrays.asList("a"), "   ").isEmpty());
        assertTrue(SpecMirror.candidates(java.util.Arrays.asList("_empty", "  ", "a.json"), " ").isEmpty());
        // 同前缀型号一份都不许进表
        assertTrue(SpecMirror.candidates(
                java.util.Arrays.asList("xiaomi.airp.ua3x", "xiaomi.airp.ua", "other"), "xiaomi.airp.ua3").isEmpty());
        // 带 .json / 重复 / 同型号兄弟才进表：问 b 时只有 b 一份
        assertEquals(java.util.Collections.singletonList("b"),
                SpecMirror.candidates(java.util.Arrays.asList("a.json", "b", "A", "a"), "b"));
        // 问 a：逐字 "a" 排第一，大写兄弟 "A" 跟在后面；重复的 a 不再加
        assertEquals(java.util.Arrays.asList("a", "A"),
                SpecMirror.candidates(java.util.Arrays.asList("a.json", "b", "A", "a"), "a"));
    }

    /** 读侧「挑哪一份」＝候选表第一位（第 27 轮把 lookup 收进 candidates，测试同源）。*/
    private static String first(java.util.Collection<String> stems, String model) {
        java.util.List<String> c = SpecMirror.candidates(stems, model);
        return c.isEmpty() ? null : c.get(0);
    }
}

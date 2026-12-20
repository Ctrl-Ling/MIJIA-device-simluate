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
}

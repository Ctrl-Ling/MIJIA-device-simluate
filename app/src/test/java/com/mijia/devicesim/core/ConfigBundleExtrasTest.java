/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-22 21:45:00 +08:00
 */
package com.mijia.devicesim.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.json.JSONObject;
import org.junit.Test;

/**
 * v685：「完整备份」的附属包到底声明了哪些域。
 *
 * <p>备份漏项最阴的地方是「静默」—— 包导出成功、界面说「已备份」，换机恢复后才发现少了场景。
 * 这里把 {@link ConfigBundle#describe} 与 {@link ConfigBundle.Restored#summary} 这两个纯函数
 * 钉住：新加的三域（场景 / 墓碑 / 历史）必须能被列出来，空值必须不被当成「有」。
 */
public class ConfigBundleExtrasTest {

    private static JSONObject extras(String scenes, String removed, JSONObject hist) throws Exception {
        JSONObject ex = new JSONObject();
        ex.put(ConfigBundle.K_SCHEMA, ConfigBundle.SCHEMA);
        if (scenes != null) ex.put(ConfigBundle.K_SCENES, scenes);
        if (removed != null) ex.put(ConfigBundle.K_REMOVED, removed);
        if (hist != null) ex.put(ConfigBundle.K_HISTORY, hist);
        return ex;
    }

    @Test
    public void 新三域都会被描述出来() throws Exception {
        JSONObject hist = new JSONObject();
        hist.put("did1", "[{\"t\":1,\"k\":\"2:1\",\"v\":1}]");
        hist.put("did2", "[{\"t\":2,\"k\":\"2:1\",\"v\":2}]");
        String desc = ConfigBundle.describe(extras(
                "{\"at\":100,\"records\":[{\"id\":\"9\",\"name\":\"回家\"}]}",
                "[\"didA\",\"didB\"]", hist));
        assertTrue(desc, desc.contains("本地场景 1 条"));
        assertTrue(desc, desc.contains("已删设备墓碑"));
        assertTrue(desc, desc.contains("属性历史 2 台"));
    }

    @Test
    public void 空的场景与空墓碑不算有() throws Exception {
        String desc = ConfigBundle.describe(extras("{\"at\":0,\"records\":[]}", "[]", null));
        assertFalse(desc, desc.contains("本地场景"));
        assertFalse(desc, desc.contains("墓碑"));
        assertFalse(desc, desc.contains("属性历史"));
    }

    @Test
    public void schema_是_3() {
        assertEquals(3, ConfigBundle.SCHEMA);
    }

    @Test
    public void 还原回执会把新三域算进去() {
        ConfigBundle.Restored r = new ConfigBundle.Restored();
        r.scenes = 3;
        r.removed = 1;
        r.history = 12;
        String s = r.summary();
        assertTrue(s, s.contains("本地场景 3 条"));
        assertTrue(s, s.contains("已删设备墓碑"));
        assertTrue(s, s.contains("属性历史 12 点"));
        assertEquals(3, r.total());
    }

    @Test
    public void 什么都没恢复时不吹成功() {
        ConfigBundle.Restored r = new ConfigBundle.Restored();
        assertEquals("", r.summary());
        assertEquals(0, r.total());
    }
}

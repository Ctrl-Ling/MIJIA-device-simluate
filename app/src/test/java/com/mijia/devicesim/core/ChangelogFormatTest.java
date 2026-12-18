package com.mijia.devicesim.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

/**
 * 更新日志的字段兼容读取。线上的 changelog.json 混用了三套字段名，
 * 这里钉住的是「无论哪一套，界面上都不能是空条目」。
 */
public class ChangelogFormatTest {

    private static JSONObject entry(Object... kv) {
        JSONObject o = new JSONObject();
        try {
            for (int i = 0; i < kv.length; i += 2) o.put((String) kv[i], kv[i + 1]);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        return o;
    }

    private static JSONArray arr(String... items) {
        JSONArray a = new JSONArray();
        try {
            for (String s : items) a.put(s);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        return a;
    }

    @Test
    public void 标题按label_versionName_version顺序回落() {
        assertEquals("v600", ChangelogFormat.labelOf(entry("label", "v600", "version", "别的")));
        assertEquals("1.26.12181119-v600-release",
                ChangelogFormat.labelOf(entry("versionName", "1.26.12181119-v600-release", "version", "v600")));
        assertEquals("v596", ChangelogFormat.labelOf(entry("version", "v596")));
        assertEquals("", ChangelogFormat.labelOf(entry("date", "2026-12-18")));
        assertEquals("", ChangelogFormat.labelOf(null));
    }

    @Test
    public void 空字符串不当成有效标题() {
        assertEquals("v595", ChangelogFormat.labelOf(entry("label", "", "version", "v595")));
    }

    @Test
    public void 条目按items_changes_notes顺序回落() {
        List<String> items = ChangelogFormat.itemsOf(entry("items", arr("甲", "乙"), "changes", arr("丙")));
        assertEquals(2, items.size());
        assertEquals("甲", items.get(0));

        List<String> changes = ChangelogFormat.itemsOf(entry("changes", arr("丙", "丁")));
        assertEquals(2, changes.size());
        assertEquals("丁", changes.get(1));

        List<String> notes = ChangelogFormat.itemsOf(entry("notes", arr("戊")));
        assertEquals(1, notes.size());
    }

    @Test
    public void 空数组要回落到下一个字段() {
        List<String> items = ChangelogFormat.itemsOf(entry("items", arr(), "changes", arr("丙")));
        assertEquals(1, items.size());
        assertEquals("丙", items.get(0));
    }

    @Test
    public void 一个都没有时返回空表而不是null() {
        List<String> none = ChangelogFormat.itemsOf(entry("date", "2026-12-18"));
        assertTrue(none.isEmpty());
        assertTrue(ChangelogFormat.itemsOf(null).isEmpty());
    }

    @Test
    public void 数组里的空串会被跳过() {
        List<String> items = ChangelogFormat.itemsOf(entry("items", arr("甲", "", "乙")));
        assertEquals(2, items.size());
        assertEquals("甲", items.get(0));
        assertEquals("乙", items.get(1));
    }
}

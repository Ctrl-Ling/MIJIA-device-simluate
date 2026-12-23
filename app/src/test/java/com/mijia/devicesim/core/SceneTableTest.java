/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-22 21:30:00 +08:00
 */
package com.mijia.devicesim.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

/**
 * v685：本地场景表的编解码与「哪份更新」判定。
 *
 * <p>这几条直接对应备份还原的两种翻车方式：
 * <ul>
 *   <li>还原写了更新的一份，米家进程却还在用旧的 → 用户「恢复了但看不见」</li>
 *   <li>本地刚加一条，被 Provider 里旧镜像盖回去 → 用户「刚建的场景没了」</li>
 * </ul>
 */
public class SceneTableTest {

    private static SceneTable.Rec rec(String id, String name, String home, long ts) {
        return new SceneTable.Rec(id, name, home, ts);
    }

    @Test
    public void 老格式裸数组照样能读() {
        String old = "[{\"id\":\"900000001\",\"name\":\"回家\",\"home\":\"h1\",\"ts\":11},"
                + "{\"id\":\"900000002\",\"name\":\"离家\",\"home\":\"\",\"ts\":22}]";
        SceneTable.Table t = SceneTable.parse(old);
        assertEquals(2, t.size());
        assertEquals(0L, t.at);
        assertEquals("回家", t.records.get(0).name);
        assertEquals("h1", t.records.get(0).home);
        assertEquals(22L, t.records.get(1).ts);
    }

    @Test
    public void 新格式带写入时刻() {
        SceneTable.Table t = SceneTable.parse(
                "{\"at\":1797,\"records\":[{\"id\":\"9\",\"name\":\"a\",\"home\":\"\",\"ts\":1}]}");
        assertEquals(1797L, t.at);
        assertEquals(1, t.size());
        assertEquals("9", t.records.get(0).id);
    }

    @Test
    public void 同id以后出现的为准() {
        SceneTable.Table t = SceneTable.parse("[{\"id\":\"9\",\"name\":\"旧\"},{\"id\":\"9\",\"name\":\"新\"}]");
        assertEquals(1, t.size());
        assertEquals("新", t.records.get(0).name);
    }

    @Test
    public void 空id与坏输入都不抛异常() {
        assertEquals(0, SceneTable.parse("[{\"name\":\"没有 id\"},{\"id\":\"   \"}]").size());
        assertEquals(0, SceneTable.parse("不是 json").size());
        assertEquals(0, SceneTable.parse(null).size());
        assertEquals(0, SceneTable.parse("").size());
        assertEquals(0, SceneTable.parse("{}").size());
    }

    @Test
    public void 编码再解析不丢字段() {
        List<SceneTable.Rec> list = new ArrayList<>();
        list.add(rec("900000001", "回家", "h1", 100L));
        list.add(rec("900000002", "离家", "", 200L));
        String json = SceneTable.encode(list, 555L);
        SceneTable.Table back = SceneTable.parse(json);
        assertEquals(555L, back.at);
        assertEquals(2, back.size());
        assertEquals("900000001", back.records.get(0).id);
        assertEquals("回家", back.records.get(0).name);
        assertEquals("h1", back.records.get(0).home);
        assertEquals(100L, back.records.get(0).ts);
        assertEquals("", back.records.get(1).home);
    }

    @Test
    public void 空表也能编码为合法的空对象() {
        String json = SceneTable.encode(new ArrayList<SceneTable.Rec>(), 7L);
        SceneTable.Table back = SceneTable.parse(json);
        assertEquals(7L, back.at);
        assertTrue(back.isEmpty());
    }

    @Test
    public void 还原写了更新的一份就采用它() {
        String local = "{\"at\":100,\"records\":[{\"id\":\"1\",\"name\":\"本地\"}]}";
        String prov = "{\"at\":200,\"records\":[{\"id\":\"2\",\"name\":\"备份\"}]}";
        SceneTable.Choose c = SceneTable.choose(local, prov);
        assertTrue(c.fromProvider);
        assertEquals(200L, c.at);
        assertEquals(1, c.records.size());
        assertEquals("备份", c.records.get(0).name);
    }

    @Test
    public void 本地刚加过就别被旧镜像盖回去() {
        String local = "{\"at\":300,\"records\":[{\"id\":\"1\",\"name\":\"本地新\"}]}";
        String prov = "{\"at\":200,\"records\":[{\"id\":\"2\",\"name\":\"旧镜像\"}]}";
        SceneTable.Choose c = SceneTable.choose(local, prov);
        assertFalse(c.fromProvider);
        assertEquals("本地新", c.records.get(0).name);
        assertEquals(300L, c.at);
    }

    @Test
    public void 镜像为空一律用本地() {
        String local = "{\"at\":300,\"records\":[{\"id\":\"1\",\"name\":\"本地\"}]}";
        assertFalse(SceneTable.choose(local, null).fromProvider);
        assertFalse(SceneTable.choose(local, "").fromProvider);
        assertFalse(SceneTable.choose(local, "{\"at\":999,\"records\":[]}").fromProvider);
        assertEquals("本地", SceneTable.choose(local, null).records.get(0).name);
    }

    @Test
    public void 本地空就用镜像这份() {
        String prov = "{\"at\":50,\"records\":[{\"id\":\"2\",\"name\":\"备份\"}]}";
        SceneTable.Choose c = SceneTable.choose("", prov);
        assertTrue(c.fromProvider);
        assertEquals("备份", c.records.get(0).name);
    }

    @Test
    public void 两边都空就是空() {
        SceneTable.Choose c = SceneTable.choose(null, null);
        assertTrue(c.isEmpty());
        assertFalse(c.fromProvider);
    }

    @Test
    public void 摘要只在有条目时出现() {
        assertEquals("本地场景 2 条", SceneTable.summary(SceneTable.parse("[{\"id\":\"1\"},{\"id\":\"2\"}]").records));
        assertEquals("", SceneTable.summary(new ArrayList<SceneTable.Rec>()));
    }
}

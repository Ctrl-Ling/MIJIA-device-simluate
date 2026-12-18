/*
 * v590：SpecKey 纯函数用例。
 *
 * 背景：米家 11.11.601 的 SpecStateUpdater#updateState 会在属性 key 之外塞一条 specUrn，
 * 之前解析失败被当成「整批不可接管」，新挂点等于没装。这里把判定钉死。
 */
package com.mijia.devicesim.core;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

public class SpecKeyTest {

    @Test
    public void 正常属性key可以解析() {
        assertTrue(SpecKey.isProp("prop.3.1"));
        assertEquals(3, SpecKey.siid("prop.3.1"));
        assertEquals(1, SpecKey.piid("prop.3.1"));
    }

    @Test
    public void 大序号不越界() {
        assertTrue(SpecKey.isProp("prop.12.10"));
        assertEquals(12, SpecKey.siid("prop.12.10"));
        assertEquals(10, SpecKey.piid("prop.12.10"));
    }

    @Test
    public void specUrn不是属性key() {
        assertFalse(SpecKey.isProp("urn:miot-spec-v2:device:light:0000A001:yeelink-lamp:1"));
        assertFalse(SpecKey.isProp("urn:miot-spec-v2"));
        assertEquals(-1, SpecKey.SEG_INVALID);
    }

    @Test
    public void 动作和事件不算属性() {
        assertFalse(SpecKey.isProp("action.2.1"));
        assertFalse(SpecKey.isProp("event.2.1"));
        assertFalse(SpecKey.isProp("prop.2"));
        assertFalse(SpecKey.isProp("prop."));
        assertFalse(SpecKey.isProp("prop.a.b"));
        assertFalse(SpecKey.isProp("prop.2.1.4"));
        assertFalse(SpecKey.isProp(""));
        assertFalse(SpecKey.isProp(null));
    }

    @Test
    public void 非数字段返回负数() {
        assertEquals(-1, SpecKey.siid("prop.x.1"));
        assertEquals(-1, SpecKey.piid("prop.1.y"));
        assertEquals(-1, SpecKey.seg("prop.1.2", 5));
        assertEquals(-1, SpecKey.seg(null, 1));
    }
}

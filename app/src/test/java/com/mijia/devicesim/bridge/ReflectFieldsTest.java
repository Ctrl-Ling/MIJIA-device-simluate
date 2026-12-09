/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-09 10:40:00 +08:00
 */
package com.mijia.devicesim.bridge;

import com.mijia.devicesim.core.ReflectFields;

import org.junit.Test;

import java.lang.reflect.Field;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

/**
 * v480：字段解析缓存的语义测试。
 *
 * <p>关心三件事：
 * <ol>
 *   <li>本类字段、父类字段都要能找到（和旧 findField 逐层向上一致）；</li>
 *   <li>「确实没有」要能被记住（否则热路径每次探测都要付一次异常）；</li>
 *   <li>缓存的是同一个 Field 实例，读写都走它。</li>
 * </ol>
 */
public class ReflectFieldsTest {

    @SuppressWarnings("unused")
    static class Base {
        String model = "model-base";
        int sort = 3;
    }

    @SuppressWarnings("unused")
    static class Child extends Base {
        String did = "did-child";
    }

    @Test
    public void findsOwnAndInheritedFields() {
        ReflectFields.clear();
        Field own = ReflectFields.find(Child.class, "did");
        assertNotNull(own);
        assertEquals("did", own.getName());

        Field inherited = ReflectFields.find(Child.class, "model");
        assertNotNull(inherited);
        assertEquals(Base.class, inherited.getDeclaringClass());
    }

    @Test
    public void missingIsRemembered() {
        ReflectFields.clear();
        assertNull(ReflectFields.find(Child.class, "noSuchField"));
        // 第二次仍然空，但这次是缓存命中，不再走异常路径
        assertNull(ReflectFields.find(Child.class, "noSuchField"));
        assertTrue(ReflectFields.isMissing(Child.class, "noSuchField"));
        // 有字段的不能被误判成 missing
        assertFalse(ReflectFields.isMissing(Child.class, "did"));
        assertEquals(1, ReflectFields.classCount());
    }

    @Test
    public void readWriteRoundTrip() {
        ReflectFields.clear();
        Child c = new Child();
        assertEquals("did-child", ReflectFields.get(c, "did"));
        assertEquals("model-base", ReflectFields.get(c, "model"));
        assertNull(ReflectFields.get(c, "noSuchField"));

        assertTrue(ReflectFields.set(c, "did", "did-new"));
        assertEquals("did-new", c.did);

        assertFalse(ReflectFields.set(c, "noSuchField", "x"));
    }

    @Test
    public void sameFieldInstanceIsReused() {
        ReflectFields.clear();
        Field a = ReflectFields.find(Child.class, "did");
        Field b = ReflectFields.find(Child.class, "did");
        assertSame(a, b);
    }

    @Test
    public void nullInputsAreSafe() {
        ReflectFields.clear();
        assertNull(ReflectFields.find(null, "x"));
        assertNull(ReflectFields.find(Child.class, null));
        assertNull(ReflectFields.get(null, "did"));
        assertFalse(ReflectFields.isMissing(null, "did"));
    }
}

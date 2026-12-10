package com.mijia.devicesim.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.mijia.devicesim.logic.Values;

import org.junit.Test;

/**
 * v509 抽出的纯函数：值转换与 MAC 归一。
 *
 * <p>这两个函数以前在多个类里各有一份，行为必须逐字一致才允许合并，所以这里把边界值钉住：
 * {@code asBool} 的「认不出返回 null」是刻意的约定（HA 的 {@code unknown} 不能被当成关闭），
 * {@code Mac.normalize} 只保留十六进制字符并转小写。
 */
public class ValuesTest {

    // ---------- Values.asBool ----------

    @Test
    public void asBool_布尔原样返回() {
        assertEquals(Boolean.TRUE, Values.asBool(true));
        assertEquals(Boolean.FALSE, Values.asBool(false));
    }

    @Test
    public void asBool_只认0和1的数字() {
        assertEquals(Boolean.FALSE, Values.asBool(0));
        assertEquals(Boolean.TRUE, Values.asBool(1));
        assertEquals(Boolean.FALSE, Values.asBool(0.0d));
        // 2 既不是开也不是关，属于「认不出」
        assertNull(Values.asBool(2));
        assertNull(Values.asBool(-1));
    }

    @Test
    public void asBool_字符串三种写法且忽略大小写() {
        assertEquals(Boolean.TRUE, Values.asBool("true"));
        assertEquals(Boolean.TRUE, Values.asBool("ON"));
        assertEquals(Boolean.TRUE, Values.asBool(" 1 "));
        assertEquals(Boolean.FALSE, Values.asBool("False"));
        assertEquals(Boolean.FALSE, Values.asBool("off"));
        assertEquals(Boolean.FALSE, Values.asBool("0"));
    }

    @Test
    public void asBool_认不出返回null而不是false() {
        assertNull(Values.asBool("unknown"));
        assertNull(Values.asBool("unavailable"));
        assertNull(Values.asBool(null));
        assertNull(Values.asBool(new Object()));
    }

    // ---------- Values.brief ----------

    @Test
    public void brief_短值不截断() {
        assertEquals("abc", Values.brief("abc"));
        assertEquals("null", Values.brief(null));
        assertEquals("12", Values.brief(12));
    }

    @Test
    public void brief_超长截断并加省略号() {
        String long40 = "0123456789012345678901234567890123456789";   // 正好 40
        assertEquals(long40, Values.brief(long40));
        assertEquals(long40.substring(0, 40) + "…", Values.brief(long40 + "x"));
        assertEquals("0123…", Values.brief("0123456789", 4));
    }

    // ---------- Mac.normalize ----------

    @Test
    public void normalize_只留十六进制并转小写() {
        assertEquals("aabbccddeeff", Mac.normalize("AA:BB:CC:DD:EE:FF"));
        assertEquals("aabbccddeeff", Mac.normalize("aa-bb-cc-dd-ee-ff"));
        assertEquals("aabbccddeeff", Mac.normalize("AA BB CC DD EE FF"));
        assertEquals("aabbccddeeff", Mac.normalize("AABBCCDDEEFF"));
    }

    @Test
    public void normalize_非十六进制字符被丢掉() {
        assertEquals("ab12", Mac.normalize("ab:zz:12"));
        assertEquals("", Mac.normalize(""));
        assertEquals("", Mac.normalize(null));
        assertEquals("", Mac.normalize(": :"));
    }

    @Test
    public void normalize_两种写法归一后相等() {
        assertTrue(Mac.normalize("AA:BB:CC:DD:EE:FF").equals(Mac.normalize("aabbccddeeff")));
    }
}

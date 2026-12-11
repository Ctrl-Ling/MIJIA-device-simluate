package com.mijia.devicesim.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.HashSet;
import java.util.Set;

/**
 * v546：整台设备克隆。
 *
 * <p>盯三件事：必须重生成的（did / token / mac）真的换了，该原样带走的（型号、房间、
 * HA 映射、初始属性）一份不少，而且新旧两台互不影响。</p>
 */
public class DeviceCloneTest {

    private static SimDevice src() {
        SimDevice d = new SimDevice();
        d.did = "123456789";
        d.model = "yeelink.light.bslamp2";
        d.name = "#客厅灯";
        d.roomName = "客厅";
        d.roomId = "0";
        d.homeId = "1";
        d.type = Consts.TYPE_WIFI;
        d.parentDid = "999";
        d.token = "0123456789ABCDEF0123456789ABCDEF";
        d.mac = "28:6C:07:11:22:33";
        d.initialProps.put("power", "on");
        d.extra.put("haMap", "[{\"prop\":\"2:1\",\"entity\":\"light.kt\"}]");
        return d;
    }

    private static Set<String> taken(SimDevice... ds) {
        Set<String> out = new HashSet<>();
        for (SimDevice d : ds) out.add(d.did);
        return out;
    }

    @Test
    public void 该带走的字段全部复制() {
        SimDevice c = DeviceClone.of(src(), taken());
        assertNotNull(c);
        assertEquals("yeelink.light.bslamp2", c.model);
        assertEquals("客厅", c.roomName);
        assertEquals("1", c.homeId);
        assertEquals(Consts.TYPE_WIFI, c.type);
        assertEquals("999", c.parentDid);
        assertEquals("on", c.initialProps.get("power"));
        assertEquals("[{\"prop\":\"2:1\",\"entity\":\"light.kt\"}]", c.extra.get("haMap"));
        assertTrue(c.enabled);
    }

    @Test
    public void did令牌MAC重新生成() {
        SimDevice s = src();
        SimDevice c = DeviceClone.of(s, taken(s));
        assertNotNull(c);
        assertNotEquals("did 不能复用", s.did, c.did);
        assertTrue("did 要走保留段前缀", c.did.startsWith(Consts.SIM_DID_PREFIX));
        assertNotEquals("token 不能复用", s.token, c.token);
        assertEquals("token 是 32 位 hex", 32, c.token.length());
        assertNotEquals("mac 不能复用", s.mac, c.mac);
        assertTrue("mac 格式保持小米 OUI", c.mac.startsWith("28:6C:07:"));
    }

    @Test
    public void 名字加副本且保留井号前缀() {
        SimDevice c = DeviceClone.of(src(), taken());
        assertEquals("#客厅灯 副本", c.name);
    }

    @Test
    public void 新did不与现有设备撞号() {
        SimDevice s = src();
        Set<String> t = taken(s);
        for (int i = 0; i < 50; i++) {
            SimDevice c = DeviceClone.of(s, t);
            assertFalse("撞号了：" + c.did, t.contains(c.did));
            t.add(c.did);
        }
    }

    @Test
    public void 改克隆不影响原设备() {
        SimDevice s = src();
        SimDevice c = DeviceClone.of(s, taken(s));
        c.extra.put("haMap", "[]");
        c.initialProps.put("power", "off");
        assertEquals("原映射不该被改", "[{\"prop\":\"2:1\",\"entity\":\"light.kt\"}]", s.extra.get("haMap"));
        assertEquals("原属性不该被改", "on", s.initialProps.get("power"));
    }

    @Test
    public void 空型号克隆不出来() {
        SimDevice d = new SimDevice();
        d.name = "半成品";
        assertNull(DeviceClone.of(d, taken()));
        assertNull(DeviceClone.of(null, taken()));
    }

    @Test
    public void 排序归零由调用方安排() {
        SimDevice s = src();
        s.sort = 7;
        SimDevice c = DeviceClone.of(s, taken(s));
        assertEquals(0, c.sort);
    }
}

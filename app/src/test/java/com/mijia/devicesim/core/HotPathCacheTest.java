package com.mijia.devicesim.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

/**
 * v576：hook 热路径上的三处缓存 —— haMap 属性集合、spec 属性/动作索引、连接态枚举值。
 *
 * <p>这三个东西原来都是「每次读属性都重新算一遍」：面板每帧每条属性一次
 * JSON 解析 / 两层线性遍历 / 枚举名拼串小写化。改成缓存之后最怕的不是慢，
 * 而是**算错了还一直沿用**，所以这里钉的是「结果与逐次重算一致」+「源变了要立刻失效」。
 */
public class HotPathCacheTest {

    private static void put(JSONObject o, String k, Object v) {
        try {
            o.put(k, v);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static JSONArray arr(Object... items) {
        JSONArray a = new JSONArray();
        for (Object i : items) {
            try {
                a.put(i);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }
        return a;
    }

    private static SimDevice device(String haMap) {
        SimDevice d = new SimDevice();
        d.did = "9000000001";
        d.model = "demo.ac.1";
        d.name = "#演示";
        if (haMap != null) d.extra.put("haMap", haMap);
        return d;
    }

    // ---------- SimDevice.hasHaMapping ----------

    @Test
    public void haMap_命中与未命中都按prop键判断() {
        SimDevice d = device("[{\"prop\":\"2:1\",\"entity\":\"sensor.t\"},"
                + "{\"prop\":\"4:7\",\"entity\":\"switch.p\"}]");
        assertTrue(d.hasHaMapping("2:1"));
        assertTrue(d.hasHaMapping("4:7"));
        assertFalse(d.hasHaMapping("3:1"));
        assertFalse("null 键一律不算绑定", d.hasHaMapping(null));
    }

    @Test
    public void haMap_没有配置时也不算绑定() {
        assertFalse(device(null).hasHaMapping("2:1"));
        assertFalse(device("   ").hasHaMapping("2:1"));
        assertFalse("坏 JSON 按没绑处理，不能抛到面板", device("not-json").hasHaMapping("2:1"));
    }

    @Test
    public void haMap_源串改了缓存立刻失效() {
        SimDevice d = device("[{\"prop\":\"2:1\",\"entity\":\"sensor.t\"}]");
        assertTrue(d.hasHaMapping("2:1"));
        assertFalse(d.hasHaMapping("2:2"));

        // 编辑页把映射换成另一条属性：同一台设备对象、源串变了，结论必须跟着变
        d.extra.put("haMap", "[{\"prop\":\"2:2\",\"entity\":\"sensor.h\"}]");
        assertFalse("旧键不再算命中", d.hasHaMapping("2:1"));
        assertTrue("新键立刻生效", d.hasHaMapping("2:2"));

        // 清空映射：回到「没绑」
        d.extra.remove("haMap");
        assertFalse(d.hasHaMapping("2:2"));
    }

    @Test
    public void haMap_重复读取结果稳定_不会随缓存漂移() {
        SimDevice d = device("[{\"prop\":\"2:1\"},{\"prop\":\"2:2\"}]");
        for (int i = 0; i < 50; i++) {
            assertTrue(d.hasHaMapping("2:1"));
            assertTrue(d.hasHaMapping("2:2"));
            assertFalse(d.hasHaMapping("5:5"));
        }
    }

    // ---------- MiotSpec 索引 ----------

    private static MiotSpec connectSpec() {
        JSONObject raw = new JSONObject();
        put(raw, "type", "urn:miot-spec-v2:device:microphone:0000A0A1:demo-mic:1");
        put(raw, "model", "demo.mic.1");

        JSONArray services = new JSONArray();

        JSONObject s2 = new JSONObject();
        put(s2, "iid", 2);
        JSONObject temp = new JSONObject();
        put(temp, "iid", 1);
        put(temp, "description", "temperature");
        put(temp, "format", "float");
        put(temp, "access", arr("read", "notify"));
        put(temp, "value-range", arr(0, 100));
        put(s2, "properties", arr(temp));
        services.put(s2);

        // 3.1 连接状态（connect-state）：枚举 1=NotConnected 2=Connected
        JSONObject s3 = new JSONObject();
        put(s3, "iid", 3);
        JSONObject conn = new JSONObject();
        put(conn, "iid", 1);
        put(conn, "description", "connect-state");
        put(conn, "format", "int8");
        put(conn, "type", "urn:miot-spec-v2:property:connect-state:00000001:demo:1");
        put(conn, "access", arr("read", "notify"));
        JSONObject v1 = new JSONObject();
        put(v1, "value", 1);
        put(v1, "description", "NotConnected");
        JSONObject v2 = new JSONObject();
        put(v2, "value", 2);
        put(v2, "description", "Connected");
        put(conn, "value-list", arr(v1, v2));
        put(s3, "properties", arr(conn));

        JSONObject action = new JSONObject();
        put(action, "iid", 1);
        put(action, "description", "toggle");
        put(s3, "actions", arr(action));

        services.put(s3);
        put(raw, "services", services);
        return new MiotSpec(raw);
    }

    @Test
    public void specIndex_查表结果与线性查找一致() {
        MiotSpec s = connectSpec();
        MiotSpec.Prop p = s.findProp(3, 1);
        assertNotNull(p);
        assertSame("多次查找必须是同一个 Prop 实例", p, s.findProp(3, 1));
        assertNotNull(s.findProp(2, 1));
        assertNull(s.findProp(3, 9));
        assertNull(s.findProp(9, 1));
        assertNotNull("动作也要走索引", s.findAction(3, 1));
        assertNull(s.findAction(3, 2));
    }

    @Test
    public void specIndex_属性在services里的顺序不影响命中() {
        // 3.1 在 2.1 后面；索引是按 iid 查，不靠遍历顺序
        MiotSpec s = connectSpec();
        assertEquals("3:1", s.findProp(3, 1).key());
        assertEquals("2:1", s.findProp(2, 1).key());
    }

    @Test
    public void 连接态_识别与已连接取值() {
        MiotSpec.Prop conn = connectSpec().findProp(3, 1);
        assertTrue(conn.isConnectState());
        assertEquals("NotConnected 含 connected 子串，必须先排掉", 2, conn.connectedValue());
    }

    @Test
    public void 连接态_取值缓存重复调用一致() {
        MiotSpec.Prop conn = connectSpec().findProp(3, 1);
        Object first = conn.connectedValue();
        for (int i = 0; i < 20; i++) {
            assertEquals("重复取必须是同一个值", first, conn.connectedValue());
        }
        // 非连接态属性不该被误判
        assertFalse(connectSpec().findProp(2, 1).isConnectState());
        assertNull("没有枚举表的属性没有已连接值", connectSpec().findProp(2, 1).connectedValue());
    }

    // ---------- 键字符串缓存 ----------

    @Test
    public void propKey_同一对iid返回同一个字符串实例() {
        String a = Consts.propKey(2, 1);
        String b = Consts.propKey(2, 1);
        assertSame("热路径上每帧都要拼这个键，必须复用", a, b);
        assertEquals("2:1", a);
        assertEquals("内容按 siid:piid 拼，不能因缓存串味", "3:7", Consts.propKey(3, 7));
        // 越界（siid/piid 超出缓存维度）仍要出正确结果，只是不复用实例
        assertEquals("200:300", Consts.propKey(200, 300));
    }

    @Test
    public void stateKey_米家共享状态键只拼一次() {
        MiotSpec.Prop conn = connectSpec().findProp(3, 1);
        String k = conn.stateKey();
        assertSame(k, conn.stateKey());
        assertEquals("prop.3.1", k);
    }

    @Test
    public void 属性判定结论缓存后仍然准确() {
        // 连接态：一次判定之后重复问，结论不变（v578 起是布尔缓存）
        MiotSpec.Prop conn = connectSpec().findProp(3, 1);
        for (int i = 0; i < 10; i++) {
            assertTrue(conn.isConnectState());
            assertFalse("连接态不是电量", conn.isBatteryLevel());
            assertFalse("连接态不是同步态", conn.isSyncState());
        }
        MiotSpec.Prop temp = connectSpec().findProp(2, 1);
        assertFalse(temp.isConnectState());
        assertFalse(temp.isBatteryLevel());
        assertFalse(temp.isSyncState());
    }

    // ---------- 首页滑动热路径（v579） ----------

    @Test
    public void 设备归属判定容忍前后空白() {
        com.mijia.devicesim.core.SimDevice d = new com.mijia.devicesim.core.SimDevice();
        d.homeId = "  homeA  ";
        assertTrue("homeId 带空白时仍应归属", HomeScope.deviceMatchesHome(d, "homeA"));
        assertTrue("当前家庭 id 带空白时也应匹配", HomeScope.deviceMatchesHome(d, "homeA   "));
        assertFalse("不同家庭不匹配", HomeScope.deviceMatchesHome(d, "homeB"));
        d.homeId = "";
        assertTrue("homeId 留空的老配置对所有家庭可见", HomeScope.deviceMatchesHome(d, "homeB"));
        assertTrue("当前家庭读不到时不筛", HomeScope.deviceMatchesHome(d, "  "));
    }

    // ---------- 属性键解析缓存（v581） ----------

    @Test
    public void 属性键解析复用同一份结果() {
        int[] a = Consts.parseKey("2:1");
        assertNotNull(a);
        assertEquals(2, a[0]);
        assertEquals(1, a[1]);
        assertSame("同一条键反复解析必须复用数组，不能再 new", a, Consts.parseKey("2:1"));
        int[] b = Consts.parseKey("18:7");
        assertEquals(18, b[0]);
        assertEquals(7, b[1]);
    }

    @Test
    public void 属性键格式不合法时不缓存也不抛异常() {
        assertNull(Consts.parseKey(null));
        assertNull(Consts.parseKey(""));
        assertNull("缺分隔符", Consts.parseKey("21"));
        assertNull("分隔符在开头", Consts.parseKey(":1"));
        assertNull("分隔符在结尾", Consts.parseKey("2:"));
        assertNull("不是数字", Consts.parseKey("a:b"));
        assertNull("多段", Consts.parseKey("1:2:3"));
    }
}

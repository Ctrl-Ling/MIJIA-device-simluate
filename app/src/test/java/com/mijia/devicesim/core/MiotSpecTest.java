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
 * spec 解析与取值归一：填入模拟设备的每个值都要过 {@link MiotSpec#coerce}，
 * 这里钉住的都是「错了不会崩、只会悄悄写错一个数」的边界。
 *
 * <p>三条最容易被改坏的约定：
 * <ol>
 *   <li>只读数值 {@code defaultValue} 取最小值而不是中位 —— 热水器故障码 0..999999999
 *       取中位 5e8 会被插件按位拆成「6 个故障」；</li>
 *   <li>带 remote-control 的布尔默认 {@code true} —— 否则面板判「远程锁定」；</li>
 *   <li>枚举命中返回的是 spec 里的原值对象，不是入参。</li>
 * </ol>
 */
public class MiotSpecTest {

    // ---------- JSON 构造小工具（org.json 的 put 都声明了 JSONException，这里统一吞成断言失败） ----------

    private static void put(JSONObject o, String k, Object v) {
        try {
            o.put(k, v);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static JSONArray add(JSONArray a, Object v) {
        try {
            a.put(v);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        return a;
    }

    private static JSONArray range(double... v) {
        JSONArray a = new JSONArray();
        for (double d : v) add(a, d);
        return a;
    }

    /** 1=制冷 2=制热 3=送风，按 spec 的成对写法。*/
    private static JSONArray values(Object... pairs) {
        JSONArray a = new JSONArray();
        for (int i = 0; i + 1 < pairs.length; i += 2) {
            JSONObject v = new JSONObject();
            put(v, "value", pairs[i]);
            put(v, "description", pairs[i + 1]);
            add(a, v);
        }
        return a;
    }

    private static JSONObject prop(int iid, String desc, String format,
                                   String[] access, JSONArray range, JSONArray valueList) {
        JSONObject p = new JSONObject();
        put(p, "iid", iid);
        put(p, "description", desc);
        put(p, "format", format);
        JSONArray acc = new JSONArray();
        for (String a : access) add(acc, a);
        put(p, "access", acc);
        if (range != null) put(p, "value-range", range);
        if (valueList != null) put(p, "value-list", valueList);
        return p;
    }

    /** 一台带温度 / 模式 / 故障 / 开关 / 远程控制的假设备。*/
    private static MiotSpec spec() {
        JSONObject raw = new JSONObject();
        put(raw, "type", "urn:miot-spec-v2:device:air-conditioner:0000A004:demo-ac:1");
        put(raw, "model", "demo.ac.1");
        put(raw, "nameCn", "演示空调");

        JSONArray services = new JSONArray();

        // 2.1 温度可写可通知；2.2 模式是枚举；2.3 故障码只读且范围极大
        JSONObject s2 = new JSONObject();
        put(s2, "iid", 2);
        JSONArray p2 = new JSONArray();
        add(p2, prop(1, "temperature", "float",
                new String[]{"read", "write", "notify"}, range(0, 100, 0.5), null));
        add(p2, prop(2, "mode", "int8",
                new String[]{"read", "write", "notify"}, null, values(1, "制冷", 2, "制热", 3, "送风")));
        add(p2, prop(3, "fault", "int32",
                new String[]{"read"}, range(0, 999999999), null));
        put(s2, "properties", p2);
        add(services, s2);

        // 3.1 开关 / 3.2 远程控制：都是布尔
        JSONObject s3 = new JSONObject();
        put(s3, "iid", 3);
        JSONArray p3 = new JSONArray();
        add(p3, prop(1, "on", "bool", new String[]{"read", "write", "notify"}, null, null));
        JSONObject remote = prop(2, "remote-control", "bool",
                new String[]{"read", "write"}, null, null);
        put(remote, "type", "urn:miot-spec-v2:property:remote-control:00000001:demo:1");
        add(p3, remote);
        put(s3, "properties", p3);
        add(services, s3);

        put(raw, "services", services);
        return new MiotSpec(raw);
    }

    // ---------- 解析 ----------

    @Test
    public void typeSegment_取urn第四段() {
        assertEquals("air-conditioner",
                MiotSpec.typeSegment("urn:miot-spec-v2:device:air-conditioner:0000A004:demo:1"));
        assertEquals("", MiotSpec.typeSegment(null));
        assertEquals("", MiotSpec.typeSegment("urn:miot-spec-v2"));
        assertEquals("", MiotSpec.typeSegment(""));
    }

    @Test
    public void 构造_服务与属性都能按siid_piid找回() {
        MiotSpec s = spec();
        assertTrue(s.isValid());
        assertEquals("air-conditioner", s.deviceType());
        assertEquals("演示空调", s.nameCn);

        assertNotNull(s.findProp(2, 1));
        assertNotNull(s.findProp(3, 2));
        assertNull("service 不存在的 siid", s.findProp(9, 1));
        assertNull("同 service 里不存在的 piid", s.findProp(2, 9));
    }

    @Test
    public void 空服务列表视为无效spec() {
        MiotSpec empty = new MiotSpec(new JSONObject());
        assertFalse(empty.isValid());
        assertEquals("设备", empty.category());
        assertTrue(empty.allProps().isEmpty());
    }

    /**
     * 夜间自查第 32 轮：写侧闸门必须与读侧同一把尺子。
     *
     * <p>读侧（{@code SpecRepository.lookup}）判一份 spec 能不能用只看 {@code isValid()}；
     * 写侧（{@code importSpec}）以前只验 JSON 语法，于是这三种空壳都能落盘、回执还报
     * 「入库 1 个型号」，型号库里也确实多了一行 —— 可米家每次读都判无效，面板永远空白。</p>
     */
    @Test
    public void whyUnusable_与isValid同一把尺子_三种空壳都被拦下() {
        String urn = "urn:miot-spec-v2:device:air-purifier:0000A007:xiaomi-ua3:1";

        // 能用的那份：不拦，与 isValid() 一致
        JSONObject good = official(urn);
        assertEquals("", MiotSpec.whyUnusable(good));
        assertTrue(new MiotSpec(good).isValid());

        // ①压根没有 services 键 ②services 是空数组 ③services 里全是 null
        JSONObject noKey = official(urn);
        noKey.remove("services");
        JSONObject emptyArr = official(urn);
        put(emptyArr, "services", new JSONArray());
        JSONObject allNull = official(urn);
        JSONArray nulls = new JSONArray();
        add(nulls, JSONObject.NULL);
        add(nulls, JSONObject.NULL);
        put(allNull, "services", nulls);

        for (JSONObject raw : new JSONObject[]{noKey, emptyArr, allNull}) {
            assertFalse("这三种都要判无效", new MiotSpec(raw).isValid());
            assertFalse("写侧不许比读侧松", MiotSpec.whyUnusable(raw).isEmpty());
        }

        // 原因要能直接给人看：说到 services、说到「读不到」，不用「操作失败」一句盖住
        String why = MiotSpec.whyUnusable(noKey);
        assertTrue(why, why.contains("services"));
        assertTrue(why, why.contains("读不到"));
        // 空内容不许 NPE
        assertFalse(MiotSpec.whyUnusable(null).isEmpty());
    }

    @Test
    public void allProps_摊平结果被缓存() {
        MiotSpec s = spec();
        // 面板构建会反复调，每次 addAll 一遍没必要；缓存后应是同一个只读列表
        assertSame(s.allProps(), s.allProps());
        assertEquals(5, s.allProps().size());
    }

    @Test
    public void editableProps_滤掉纯只读且不可通知的() {
        MiotSpec s = spec();
        // 故障码只有 read，不给面板露出来；其余 4 个可写或可通知
        assertEquals(4, s.editableProps().size());
    }

    // ---------- coerce ----------

    @Test
    public void coerce_枚举命中返回spec原值() {
        MiotSpec s = spec();
        MiotSpec.Prop mode = s.findProp(2, 2);

        assertEquals(2, ((Number) s.coerce(mode, 2)).intValue());
        assertEquals(3, ((Number) s.coerce(mode, "3")).intValue());
        // 不在列表里回落第一个合法值（制冷），而不是原样写进去
        assertEquals(1, ((Number) s.coerce(mode, 9)).intValue());
        assertEquals(1, ((Number) s.coerce(mode, "制冷")).intValue());
    }

    @Test
    public void coerce_布尔认数字_true_false_on_off_中文开() {
        MiotSpec s = spec();
        MiotSpec.Prop on = s.findProp(3, 1);

        assertEquals(Boolean.TRUE, s.coerce(on, 1));
        assertEquals(Boolean.TRUE, s.coerce(on, "true"));
        assertEquals(Boolean.TRUE, s.coerce(on, "ON"));
        assertEquals(Boolean.TRUE, s.coerce(on, "开"));
        assertEquals(Boolean.FALSE, s.coerce(on, 0));
        assertEquals(Boolean.FALSE, s.coerce(on, "off"));
        // 认不出的字符串按「不满足真值条件」处理
        assertEquals(Boolean.FALSE, s.coerce(on, "随便什么"));
    }

    @Test
    public void coerce_浮点先夹到range再按步进取整() {
        MiotSpec s = spec();
        MiotSpec.Prop t = s.findProp(2, 1);

        assertEquals(100.0d, ((Number) s.coerce(t, 200)).doubleValue(), 1e-9);
        assertEquals(0.0d, ((Number) s.coerce(t, -5)).doubleValue(), 1e-9);
        // 25.4 落在 0.5 步进的格点之间，就近取 25.5
        assertEquals(25.5d, ((Number) s.coerce(t, 25.4)).doubleValue(), 1e-9);
        assertEquals(26.0d, ((Number) s.coerce(t, "26")).doubleValue(), 1e-9);
    }

    @Test
    public void coerce_整型是四舍五入不是截断() {
        MiotSpec s = spec();
        MiotSpec.Prop fault = s.findProp(2, 3);

        assertEquals(26L, s.clampInt(fault, 25.6d));
        assertEquals(25L, s.clampInt(fault, 25.4d));
        assertEquals(0L, s.clampInt(fault, -1d));
        // 1e6 精度截断：25.400000000000002 这类浮点噪声不该写进设备
        assertEquals(25.4d, s.clampFloat(fault, 25.400000000000002d), 1e-9);
    }

    @Test
    public void coerce_空输入回落默认值() {
        MiotSpec s = spec();
        MiotSpec.Prop t = s.findProp(2, 1);
        assertNull(s.coerce(null, 1));
        // 可写浮点的默认是中位 50，不是 null
        assertEquals(50.0d, ((Number) s.coerce(t, null)).doubleValue(), 1e-9);
    }

    // ---------- defaultValue ----------

    @Test
    public void defaultValue_只读数值取最小值而不是中位() {
        MiotSpec s = spec();
        MiotSpec.Prop fault = s.findProp(2, 3);
        // 0..999999999 的中位是 5e8，会被插件按位拆成「6 个故障」
        assertEquals(0L, ((Number) s.defaultValue(fault)).longValue());
    }

    @Test
    public void defaultValue_可写数值取中位() {
        MiotSpec s = spec();
        MiotSpec.Prop t = s.findProp(2, 1);
        assertEquals(50.0d, ((Number) s.defaultValue(t)).doubleValue(), 1e-9);
    }

    @Test
    public void defaultValue_远程控制布尔默认允许() {
        MiotSpec s = spec();
        MiotSpec.Prop remote = s.findProp(3, 2);
        MiotSpec.Prop on = s.findProp(3, 1);

        // 读到 false 面板会判「远程锁定」，整页顶黄条、开机按钮点不动
        assertEquals(Boolean.TRUE, s.defaultValue(remote));
        assertEquals(Boolean.FALSE, s.defaultValue(on));
    }

    @Test
    public void defaultValue_字符串属性给空串而不是null() {
        JSONObject raw = new JSONObject();
        JSONArray services = new JSONArray();
        JSONObject svc = new JSONObject();
        put(svc, "iid", 2);
        JSONArray props = new JSONArray();
        add(props, prop(1, "name", "string", new String[]{"read", "write"}, null, null));
        put(svc, "properties", props);
        add(services, svc);
        put(raw, "services", services);

        MiotSpec s = new MiotSpec(raw);
        assertEquals("", s.defaultValue(s.findProp(2, 1)));
    }

    // ---------- v599：遥控属性 key（复刻米家 nff.OooO0o 的行为） ----------

    /** 造一台只带一个服务的 spec，service / property 的 type 可指定。*/
    private static MiotSpec oneService(String svcType, int siid, String propType, int piid) {
        JSONObject raw = new JSONObject();
        JSONArray services = new JSONArray();
        JSONObject svc = new JSONObject();
        put(svc, "iid", siid);
        if (svcType != null) put(svc, "type", svcType);
        JSONArray props = new JSONArray();
        JSONObject p = prop(piid, "remote", "bool", new String[]{"read", "write"}, null, null);
        if (propType != null) put(p, "type", propType);
        add(props, p);
        put(svc, "properties", props);
        add(services, svc);
        put(raw, "services", services);
        return new MiotSpec(raw);
    }

    @Test
    public void remoteControlPropKey_命中recommended服务里的controllable属性() {
        MiotSpec s = oneService(
                "urn:miot-spec-v2:service:recommended-standard:0000780A:demo:1", 3,
                "urn:miot-spec-v2:property:remote-controllable:00000001:demo:1", 2);
        assertEquals("prop.3.2", s.remoteControlPropKey());
    }

    @Test
    public void remoteControlPropKey_没有这条属性时返回空串() {
        // 只有服务名对、属性是别的短名（remote-control 与 remote-controllable 是两个不同的定义）
        MiotSpec other = oneService(
                "urn:miot-spec-v2:service:recommended-standard:0000780A:demo:1", 3,
                "urn:miot-spec-v2:property:remote-control:00000001:demo:1", 2);
        assertEquals("", other.remoteControlPropKey());

        // 属性对、服务不对
        MiotSpec wrongSvc = oneService(
                "urn:miot-spec-v2:service:air-conditioner:0000780A:demo:1", 2,
                "urn:miot-spec-v2:property:remote-controllable:00000001:demo:1", 1);
        assertEquals("", wrongSvc.remoteControlPropKey());

        // 连 type 都没有
        assertEquals("", oneService(null, 2, null, 1).remoteControlPropKey());

        // 米家原实现的第一行就是 isEmpty(urn) 直接返回空串
        assertEquals("", new MiotSpec(new JSONObject()).remoteControlPropKey());
    }

    @Test
    public void remoteControlPropKey_返回的key能被SpecKey认作属性() {
        // 这条 key 是要并进订阅表的，格式必须和 "prop.siid.piid" 一致，否则会被前一步的过滤剔掉
        MiotSpec s = oneService(
                "urn:miot-spec-v2:service:recommended-standard:0000780A:demo:1", 3,
                "urn:miot-spec-v2:property:remote-controllable:00000001:demo:1", 2);
        String key = s.remoteControlPropKey();
        assertTrue(SpecKey.isProp(key));
        assertEquals(3, SpecKey.siid(key));
        assertEquals(2, SpecKey.piid(key));
    }

    /* ---------- 夜间自查第 29 轮：导出时给 spec 补上型号 ---------- */

    /** 官方 instance 的真实形状：只有 type/description/services，没有 model。*/
    private static JSONObject official(String urn) {
        JSONObject o = new JSONObject();
        put(o, "type", urn);
        put(o, "description", "demo");
        JSONArray svcs = new JSONArray();
        add(svcs, new JSONObject());
        put(o, "services", svcs);
        return o;
    }

    @Test
    public void withModel_官方原文没有型号时才补_补进去后能按型号读回() {
        JSONObject raw = official("urn:miot-spec-v2:device:air-conditioner:0000A004:xiaomi-3rf1r1:1");
        assertEquals("", raw.optString("model", ""));

        JSONObject stamped = MiotSpec.withModel(raw, "xiaomi.airc.3rf1r1");
        // 「写后立刻读」：补完再解析一遍，型号必须读得出来，且 services 一条没丢
        assertEquals("xiaomi.airc.3rf1r1", new MiotSpec(stamped).model);
        assertEquals(1, new MiotSpec(stamped).services.size());
        // 原对象不许被改（型号库缓存里那份 raw 还要照旧用）
        assertEquals("", raw.optString("model", ""));
    }

    @Test
    public void withModel_已有的型号一个字都不改() {
        JSONObject raw = official("urn:miot-spec-v2:device:lock:0000A038:xiaomi-s1:1");
        put(raw, "model", "用户手写的.型号");
        // 返回同一个对象，不做副本、不覆盖 —— 不许顶掉用户已有的显式设置
        assertSame(raw, MiotSpec.withModel(raw, "xiaomi.lock.s1"));
        assertEquals("用户手写的.型号", raw.optString("model"));
    }

    @Test
    public void withModel_空型号与坏输入原样返回() {
        JSONObject raw = official("urn:miot-spec-v2:device:light:0000A001:yeelink-bslamp2:1");
        // 型号为空 / 空白 / null：不补，免得把一份 spec 挂到空键上
        assertSame(raw, MiotSpec.withModel(raw, ""));
        assertSame(raw, MiotSpec.withModel(raw, "   "));
        assertSame(raw, MiotSpec.withModel(raw, null));
        assertNull(MiotSpec.withModel(null, "xiaomi.lock.s1"));
        assertEquals("", raw.optString("model", ""));
        // 型号首尾空白先 trim 再写进去，落盘键不会带空格
        JSONObject other = official("urn:miot-spec-v2:device:air-purifier:0000A007:xiaomi-ua3:1");
        assertEquals("xiaomi.airp.ua3",
                MiotSpec.withModel(other, "  xiaomi.airp.ua3  ").optString("model"));
    }
}

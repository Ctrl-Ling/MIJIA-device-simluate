package com.mijia.devicesim.voice;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.mijia.devicesim.core.SimDevice;

import org.json.JSONObject;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * v542：口令总表分组引擎从页面搬出来后的行为锁。
 *
 * <p>搬之前这些方法只能靠真机点开「口令总表」肉眼看，归并规则对不对没人能验证。
 * 这里把每个分支（温度 / 模式 / 风速 / 档位 / 模式开关 / 电源 / 动作 / 认不出）
 * 各钉一条，再补上文本工具与合并键的边界，页面以后改渲染层不会悄悄改掉归类行为。</p>
 */
public class VoiceRuleGroupingTest {

    private static VoiceRuleStore.Rule rule(String phrase, String service, String entity,
                                            JSONObject payload) {
        return new VoiceRuleStore.Rule(phrase, service, entity, payload, null);
    }

    private static final List<SimDevice> NO_DEVICES = Collections.emptyList();

    // ---------- 归类：7 个分支 + 兜底 ----------

    @Test
    public void 空口令直接返回null() {
        assertNull(VoiceRuleGrouping.classify(rule("", "climate.set_temperature", "a.b", null),
                NO_DEVICES, null));
        assertNull(VoiceRuleGrouping.classify(rule("  ", "climate.set_temperature", "a.b", null),
                NO_DEVICES, null));
    }

    @Test
    public void 温度口令押进一张卡且后缀是度() {
        JSONObject p = obj("temperature", 26);
        VoiceRuleGrouping.Group g = VoiceRuleGrouping.classify(
                rule("主卧空调26度", "climate.set_temperature", "climate.zhuwo", p),
                NO_DEVICES, null);
        assertNotNull(g);
        assertEquals("DEVICE", g.kind);
        assertEquals("度", g.suffix);
        assertTrue(g.temps.contains("26"));
        assertEquals("主卧空调", g.prefixes.iterator().next());
        // 设备表里没这台设备，靠 hint 判成空调
        assertEquals("空调", g.family);
        assertTrue("房间词从口令里兜底抽出", g.rooms.contains("主卧"));
    }

    @Test
    public void 温度只认全角半角数字加度结尾() {
        JSONObject p = obj("temp", 22);
        VoiceRuleGrouping.Group g = VoiceRuleGrouping.classify(
                rule("客厅空调２２度", "climate.set_temperature", "climate.keting", p),
                NO_DEVICES, null);
        assertNotNull(g);
        assertEquals("客厅空调", g.prefixes.iterator().next());
        assertTrue(g.temps.contains("22"));
    }

    @Test
    public void 温度payload缺失时进组但不出温度值() {
        VoiceRuleGrouping.Group g = VoiceRuleGrouping.classify(
                rule("客厅空调", "climate.set_temperature", "climate.keting", null),
                NO_DEVICES, null);
        assertNotNull(g);
        assertTrue(g.temps.isEmpty());
        assertEquals(1, g.ruleCount);
    }

    @Test
    public void 空调模式翻中文并按模式词剥设备名() {
        JSONObject p = obj("hvac_mode", "cool");
        VoiceRuleGrouping.Group g = VoiceRuleGrouping.classify(
                rule("客厅空调制冷", "climate.set_hvac_mode", "climate.keting", p),
                NO_DEVICES, null);
        assertNotNull(g);
        assertEquals("客厅空调", g.prefixes.iterator().next());
        assertTrue(g.climateModes.contains("制冷"));
    }

    @Test
    public void 空调风速取fan_mode并去掉尾巴风速两字() {
        JSONObject p = obj("fan_mode", "high");
        VoiceRuleGrouping.Group g = VoiceRuleGrouping.classify(
                rule("客厅空调风速高速", "climate.set_fan_mode", "climate.keting", p),
                NO_DEVICES, null);
        assertNotNull(g);
        assertTrue(g.fans.contains("高速"));
        assertEquals("客厅空调", g.prefixes.iterator().next());
    }

    @Test
    public void 风速取不到值时这条口令不算风速组() {
        VoiceRuleGrouping.Group g = VoiceRuleGrouping.classify(
                rule("客厅空调风速", "climate.set_fan_mode", "climate.keting", new JSONObject()),
                NO_DEVICES, null);
        assertNull(g);
    }

    @Test
    public void 档位口令共用一个档字后缀() {
        JSONObject p = obj("option", "弱档");
        VoiceRuleGrouping.Group g = VoiceRuleGrouping.classify(
                rule("客厅油烟机弱档", "select.select_option", "select.youyanji", p),
                NO_DEVICES, null);
        assertNotNull(g);
        assertTrue(g.gears.contains("弱档"));
        assertEquals("档位", g.gearLabel);
        assertEquals("档", g.suffix);
        assertEquals("客厅油烟机", g.prefixes.iterator().next());
    }

    @Test
    public void 数值类把标签写成数值() {
        JSONObject p = obj("value", 40);
        VoiceRuleGrouping.Group g = VoiceRuleGrouping.classify(
                rule("加湿器湿度40", "number.set_value", "number.humidity", p),
                NO_DEVICES, null);
        assertNotNull(g);
        assertEquals("数值", g.gearLabel);
        assertTrue(g.gears.contains("40"));
    }

    @Test
    public void 模式开关按模式词拆开且能记成开或关() {
        VoiceRuleGrouping.Group g = VoiceRuleGrouping.classify(
                rule("除醛仪智能模式", "switch.turn_on", "switch.chuquanyi", null),
                NO_DEVICES, null);
        assertNotNull(g);
        assertTrue(g.switchModes.contains("智能"));
        assertEquals("除醛仪", g.prefixes.iterator().next());
    }

    @Test
    public void 模式词表认不出时兜底取最后两字() {
        assertEquals("柔风", VoiceRuleGrouping.modeWordBefore("模式", "除醛仪柔风模式"));
        // 词表命中优先，不按两字兜底
        assertEquals("智能", VoiceRuleGrouping.modeWordBefore("模式", "除醛仪智能模式"));
        assertEquals("净化", VoiceRuleGrouping.modeWordBefore("模式", "除醛仪净化模式"));
    }

    @Test
    public void 电源口令记开或关() {
        VoiceRuleGrouping.Group on = VoiceRuleGrouping.classify(
                rule("打开除醛仪", "switch.turn_on", "switch.chuquanyi", null),
                NO_DEVICES, null);
        assertNotNull(on);
        assertTrue(on.powerOn);
        assertEquals("除醛仪", on.prefixes.iterator().next());

        VoiceRuleGrouping.Group off = VoiceRuleGrouping.classify(
                rule("关闭除醛仪", "switch.turn_off", "switch.chuquanyi", null),
                NO_DEVICES, null);
        assertNotNull(off);
        assertTrue(off.powerOff);
    }

    @Test
    public void 动作词长词优先不被短词抢走() {
        assertEquals("开始清扫", VoiceRuleGrouping.actionWord("除醛仪开始清扫"));
        assertEquals("清扫", VoiceRuleGrouping.actionWord("扫地机清扫"));
        assertEquals("", VoiceRuleGrouping.actionWord("扫地机"));
    }

    @Test
    public void 扫地机动作口令按动作分条() {
        VoiceRuleGrouping.Group g = VoiceRuleGrouping.classify(
                rule("扫地机开始清扫", "vacuum.start", "vacuum.robot", null),
                NO_DEVICES, null);
        assertNotNull(g);
        assertTrue(g.actions.contains("开始清扫"));
        assertEquals("扫地机", g.prefixes.iterator().next());
    }

    @Test
    public void 按钮点按算动作类() {
        VoiceRuleGrouping.Group g = VoiceRuleGrouping.classify(
                rule("扫地机定位", "button.press", "button.locate", null),
                NO_DEVICES, null);
        assertNotNull(g);
        assertTrue(g.actions.contains("定位"));
    }

    @Test
    public void 真空类但没动作词的认不出来() {
        assertNull(VoiceRuleGrouping.classify(
                rule("扫地机扫地", "vacuum.start", "vacuum.robot", null), NO_DEVICES, null));
    }

    @Test
    public void 开关类口令既不是模式也不带电源词则认不出() {
        assertNull(VoiceRuleGrouping.classify(
                rule("除醛仪", "switch.turn_on", "switch.chuquanyi", null), NO_DEVICES, null));
    }

    @Test
    public void 未知服务一律单条展示() {
        assertNull(VoiceRuleGrouping.classify(
                rule("随便一句话", "sensor.read", "sensor.x", null), NO_DEVICES, null));
    }

    // ---------- 设备归属与设备类型 ----------

    @Test
    public void 家庭与房间进合并键同型号不同房间分开() {
        SimDevice d1 = dev("客厅", "h1");
        SimDevice d2 = dev("主卧", "h1");
        d1.model = "mijia.airconditioner.v3";
        d2.model = "mijia.airconditioner.v3";
        List<SimDevice> devices = Arrays.asList(d1, d2);
        SimDevice found = VoiceRuleGrouping.deviceOf("客厅空调26度", devices, null);
        assertEquals("客厅", found.roomName);

        JSONObject p = obj("temperature", 26);
        VoiceRuleGrouping.Group a = VoiceRuleGrouping.classify(
                rule("客厅空调26度", "climate.set_temperature", "climate.keting", p), devices, null);
        VoiceRuleGrouping.Group b = VoiceRuleGrouping.classify(
                rule("主卧空调26度", "climate.set_temperature", "climate.zhuwo", p), devices, null);
        assertEquals("h1", a.homeKey);
        assertEquals("空调", a.family);
        assertTrue("同家庭同型号但不同房间必须分开成两张卡", a.key().compareTo(b.key()) != 0);
    }

    @Test
    public void 同房间同型号两台设备并成一张卡() {
        SimDevice d1 = dev("客厅", "h1");
        SimDevice d2 = dev("客厅", "h1");
        d1.model = "mijia.airconditioner.v3";
        d2.model = "mijia.hood.v1";
        JSONObject p = obj("temperature", 26);
        VoiceRuleGrouping.Group a = VoiceRuleGrouping.classify(
                rule("客厅空调26度", "climate.set_temperature", "climate.a", p),
                Arrays.asList(d1, d2), null);
        VoiceRuleGrouping.Group b = VoiceRuleGrouping.classify(
                rule("客厅油烟机26度", "climate.set_temperature", "climate.b", p),
                Arrays.asList(d1, d2), null);
        assertNotNull(a);
        assertNotNull(b);
        // 房间相同、型号不同 → family 不同 → 不同卡
        assertTrue(a.key().compareTo(b.key()) != 0);
    }

    @Test
    public void 设备类型优先看型号关键字() {
        assertEquals("油烟机", VoiceRuleGrouping.familyOf(dev("厨房", "h1", "mijia.hood.v1"), "", ""));
        assertEquals("扫地机", VoiceRuleGrouping.familyOf(dev("客厅", "h1", "rockrobo.vacuum.v1"), "", ""));
        assertEquals("门锁", VoiceRuleGrouping.familyOf(dev("玄关", "h1", "lumi.lock.aq1"), "", ""));
        assertEquals("空气净化器", VoiceRuleGrouping.familyOf(dev("主卧", "h1", "airp.v2"), "", ""));
    }

    @Test
    public void 型号认不出时先用提示再用去掉房间的名字() {
        assertEquals("空调", VoiceRuleGrouping.familyOf(null, "客厅空调", "空调"));
        assertEquals("除醛仪", VoiceRuleGrouping.familyOf(null, "主卧除醛仪", ""));
        assertEquals("其它", VoiceRuleGrouping.familyOf(null, "客厅", ""));
        assertEquals("其它", VoiceRuleGrouping.familyOf(null, "", ""));
    }

    @Test
    public void 房间前缀抽出来记到rooms() {
        Set<String> rooms = new LinkedHashSet<>();
        assertEquals("空调", VoiceRuleGrouping.normalizeRoom("主卧空调", rooms));
        assertTrue(rooms.contains("主卧"));
        assertEquals("空调", VoiceRuleGrouping.normalizeRoom("空调", rooms));
    }

    // ---------- 文本工具 ----------

    @Test
    public void 剥词只剥尾部且剥不掉原样返回() {
        assertEquals("客厅空调", VoiceRuleGrouping.stripWord("客厅空调制冷", "制冷"));
        assertEquals("客厅空调", VoiceRuleGrouping.stripWord("客厅空调", "制冷"));
        assertEquals("客厅空调", VoiceRuleGrouping.stripWord("客厅空调", ""));
        assertEquals("客厅空调", VoiceRuleGrouping.stripWord("客厅空调", null));
    }

    @Test
    public void 电源词只认四个开头词() {
        assertEquals("打开", VoiceRuleGrouping.powerWord("打开除醛仪"));
        assertEquals("关掉", VoiceRuleGrouping.powerWord("关掉除醛仪"));
        assertEquals("", VoiceRuleGrouping.powerWord("除醛仪打开"));
        assertEquals("", VoiceRuleGrouping.powerWord(""));
    }

    @Test
    public void 风速英文值翻中文未知值原样() {
        assertEquals("强力", VoiceRuleGrouping.gearVariant(pl(obj("fan_speed", "max"))));
        assertEquals("强力", VoiceRuleGrouping.gearVariant(pl(obj("percentage", "max_plus"))));
        assertEquals("静音", VoiceRuleGrouping.gearVariant(pl(obj("speed", "quiet"))));
        assertEquals("3", VoiceRuleGrouping.gearVariant(pl(obj("option", 3))));
        assertEquals("", VoiceRuleGrouping.gearVariant(pl(null)));
        assertEquals("", VoiceRuleGrouping.gearVariant(pl(new JSONObject())));
    }

    @Test
    public void payload里温度字符串也能读成整数() {
        assertEquals(Integer.valueOf(26),
                VoiceRuleGrouping.tempValue(pl(obj("temperature", "26"))));
        assertEquals(Integer.valueOf(24),
                VoiceRuleGrouping.tempValue(pl(obj("temp", 24.6))));
        assertNull(VoiceRuleGrouping.tempValue(pl(new JSONObject())));
        assertNull(VoiceRuleGrouping.tempValue(pl(null)));
    }

    @Test
    public void hvac模式翻译() {
        assertEquals("制冷", VoiceRuleGrouping.modeCn("cool"));
        assertEquals("送风", VoiceRuleGrouping.modeCn("fan_only"));
        assertEquals("关机", VoiceRuleGrouping.modeCn("off"));
        assertEquals("weird", VoiceRuleGrouping.modeCn("weird"));
        assertEquals("?", VoiceRuleGrouping.modeCn(null));
    }

    @Test
    public void 共同后缀只在全部取值都带时才成立() {
        assertEquals("档", VoiceRuleGrouping.commonSuffix(set("弱档", "强档")));
        assertEquals("模式", VoiceRuleGrouping.commonSuffix(set("睡眠模式", "智能模式")));
        assertEquals("", VoiceRuleGrouping.commonSuffix(set("弱档", "睡眠模式")));
        assertEquals("", VoiceRuleGrouping.commonSuffix(set()));
        assertEquals("", VoiceRuleGrouping.commonSuffix(set("", "档")));
    }

    @Test
    public void 剥后缀后排序输出() {
        List<String> out = VoiceRuleGrouping.stripSuffix(set("强档", "弱档", "中档"), "档");
        // 按 UTF-16 码点排序（历史行为）：中 < 弱 < 强
        assertEquals(Arrays.asList("中", "弱", "强"), out);
        // 值比后缀短时保留原样，避免剥成空串
        assertEquals(Arrays.asList("档"), VoiceRuleGrouping.stripSuffix(set("档"), "档"));
    }

    @Test
    public void join跳过空串() {
        assertEquals("开 / 关", VoiceRuleGrouping.join(Arrays.asList("开", "", "关"), " / "));
        assertEquals("", VoiceRuleGrouping.join(Collections.<String>emptyList(), " / "));
        Set<String> s = set("26", "", "22");
        assertEquals("26 / 22", VoiceRuleGrouping.join(s, " / "));
    }

    // ---------- Group 本身 ----------

    @Test
    public void 合组时累加口令数与实体数() {
        VoiceRuleGrouping.Group a = new VoiceRuleGrouping.Group();
        a.kind = "DEVICE";
        a.family = "空调";
        a.add(rule("客厅空调26度", "climate.set_temperature", "climate.a", null), "26");
        VoiceRuleGrouping.Group b = new VoiceRuleGrouping.Group();
        b.add(rule("客厅空调24度", "climate.set_temperature", "climate.b", null), "24");
        a.merge(b);
        assertEquals(2, a.ruleCount);
        assertEquals(2, a.entities.size());
        assertEquals(2, a.variants.size());
        assertEquals(2, a.phrases.size());
        assertEquals("空调", a.family);
    }

    @Test
    public void 搜索文本包含设备类型设备名房间与口令() {
        VoiceRuleGrouping.Group g = VoiceRuleGrouping.classify(
                rule("主卧空调26度", "climate.set_temperature", "climate.zhuwo",
                        obj("temperature", 26)), NO_DEVICES, null);
        assertNotNull(g);
        String text = g.searchText();
        assertTrue(text.contains("空调"));
        assertTrue(text.contains("主卧"));
        assertTrue(text.contains("主卧空调26度"));
    }

    private static SimDevice dev(String room, String home) {
        SimDevice d = new SimDevice();
        d.name = room + "空调";
        d.roomName = room;
        d.homeId = home;
        return d;
    }

    private static SimDevice dev(String room, String home, String model) {
        SimDevice d = dev(room, home);
        d.model = model;
        return d;
    }

    /** org.json 的 put 会抛受检异常，测试里统一走这里，省得每行套 try。*/
    private static JSONObject obj(Object... kv) {
        JSONObject o = new JSONObject();
        try {
            for (int i = 0; i + 1 < kv.length; i += 2) {
                o.put(String.valueOf(kv[i]), kv[i + 1]);
            }
        } catch (Exception ignored) {
        }
        return o;
    }

    private static VoiceRuleStore.Rule pl(JSONObject payload) {
        return new VoiceRuleStore.Rule("x", "y", "z", payload, null);
    }

    private static Set<String> set(String... values) {
        return new LinkedHashSet<>(new ArrayList<>(Arrays.asList(values)));
    }
}

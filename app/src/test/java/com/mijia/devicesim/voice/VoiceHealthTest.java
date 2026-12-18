package com.mijia.devicesim.voice;

import com.mijia.devicesim.core.SimDevice;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** v557：口令表覆盖 / 过期检测。 */
public class VoiceHealthTest {

    private static SimDevice dev(String did, String model, String name) {
        SimDevice d = new SimDevice();
        d.did = did;
        d.model = model;
        d.name = name;
        d.enabled = true;
        return d;
    }

    private static String json(long generatedAt, String... phrases) {
        StringBuilder sb = new StringBuilder("{\"rules\":[");
        for (int i = 0; i < phrases.length; i++) {
            if (i > 0) sb.append(',');
            sb.append("{\"phrase\":\"").append(phrases[i])
                    .append("\",\"service\":\"switch.turn_on\",\"entityId\":\"switch.x\"}");
        }
        sb.append("]");
        if (generatedAt > 0) sb.append(",\"generatedAt\":").append(generatedAt);
        return sb.append('}').toString();
    }

    @Test
    public void reportsMissingDevicesByName() {
        List<SimDevice> devices = new ArrayList<>(Arrays.asList(
                dev("1", "plug.1", "客厅插座"),
                dev("2", "plug.1", "主卧插座")));
        VoiceHealth.Report r = VoiceHealth.check(devices, json(1000, "打开客厅插座"), 1000);
        assertEquals(2, r.deviceTotal);
        assertEquals(1, r.covered);
        assertEquals(1, r.missing);
        assertEquals("主卧插座", r.missingNames.get(0));
        assertTrue(r.hasIssue());
    }

    @Test
    public void countsLocalForwardCoverageEvenWhenNameDiffers() {
        String voice = "{\"rules\":[{\"phrase\":\"打开空调\",\"localForward\":{\"did\":\"9\"}}],"
                + "\"generatedAt\":2000}";
        VoiceHealth.Report r = VoiceHealth.check(
                new ArrayList<>(Arrays.asList(dev("9", "aircondition.1", "客厅空调"))), voice, 2000);
        assertEquals(1, r.covered);
        assertEquals(0, r.missing);
        assertFalse(r.hasIssue());
    }

    /** v572：时间戳变新只作提示 —— 设备都覆盖了就不该催人重生成整表。*/
    @Test
    public void staleButFullyCoveredIsNotAnIssue() {
        VoiceHealth.Report r = VoiceHealth.check(
                new ArrayList<>(Arrays.asList(dev("1", "plug.1", "插座"))),
                json(1000, "打开插座"), 3000);
        assertTrue(r.stale);
        assertFalse("配置改过但口令齐全，不该弹「一键补齐」", r.hasIssue());
        assertTrue(r.verdict().contains("不必重生成"));
    }

    /** v572：覆盖判定要认别名，与运行时 VoiceMatcher 一致。*/
    @Test
    public void aliasCoversDevice() {
        String voice = "{\"rules\":[{\"phrase\":\"打开客厅插排\",\"service\":\"switch.turn_on\","
                + "\"entityId\":\"switch.x\"}],"
                + "\"aliases\":{\"客厅插座\":[\"客厅插排\"]},\"generatedAt\":1000}";
        VoiceHealth.Report r = VoiceHealth.check(
                new ArrayList<>(Arrays.asList(dev("1", "plug.1", "客厅插座"))), voice, 1000);
        assertEquals(1, r.covered);
        assertEquals(0, r.missing);
        assertFalse(r.hasIssue());
    }

    /** v572：表里指向已删除设备的启用口令 = 失效口令，喊了不会有反应。*/
    @Test
    public void orphanRuleOnDeletedDeviceIsReported() {
        String voice = "{\"rules\":["
                + "{\"phrase\":\"打开旧插座\",\"localForward\":{\"did\":\"77\"}},"
                + "{\"phrase\":\"打开插座\",\"service\":\"switch.turn_on\",\"entityId\":\"switch.x\"}],"
                + "\"generatedAt\":1000}";
        VoiceHealth.Report r = VoiceHealth.check(
                new ArrayList<>(Arrays.asList(dev("1", "plug.1", "插座"))), voice, 1000);
        assertEquals(1, r.covered);
        assertEquals(1, r.orphanDeleted);
        assertEquals(0, r.orphanDisabled);
        assertTrue("有失效口令，需要用户去清", r.hasIssue());
        assertTrue(r.verdict().contains("已删除"));
    }

    /** v572：设备只是停用（配置里还在）→ 口令休眠，不算失效，也不催补齐。*/
    @Test
    public void ruleOnDisabledDeviceIsDormantNotBroken() {
        SimDevice off = dev("9", "aircondition.1", "客厅空调");
        off.enabled = false;
        String voice = "{\"rules\":[{\"phrase\":\"打开空调\",\"localForward\":{\"did\":\"9\"}}],"
                + "\"generatedAt\":1000}";
        VoiceHealth.Report r = VoiceHealth.check(
                new ArrayList<>(Arrays.asList(off)), voice, 1000);
        assertEquals(0, r.deviceTotal);
        assertEquals(0, r.orphanDeleted);
        assertEquals(1, r.orphanDisabled);
        assertFalse(r.hasIssue());
    }

    @Test
    public void unknownWhenOldVoiceHasNoGeneratedAt() {
        VoiceHealth.Report r = VoiceHealth.check(
                new ArrayList<>(Arrays.asList(dev("1", "plug.1", "插座"))),
                json(0, "打开插座"), 2000);
        assertTrue(r.unknownTime);
        assertFalse(r.stale);
    }

    @Test
    public void emptyTableIsReported() {
        VoiceHealth.Report r = VoiceHealth.check(
                new ArrayList<>(Arrays.asList(dev("1", "plug.1", "插座"))), "{}", 2000);
        assertTrue(r.emptyTable);
        assertTrue(r.verdict().contains("还没有"));
    }
    /** v570：停用的口令喊不响，不能算「这台设备已有口令」。*/
    @Test
    public void disabledRulesDoNotCountAsCoverage() {
        List<SimDevice> devices = new ArrayList<>(Arrays.asList(
                dev("1", "plug.1", "客厅插座")));
        String voice = "{\"rules\":[{\"phrase\":\"打开客厅插座\",\"service\":\"switch.turn_on\","
                + "\"entityId\":\"switch.x\",\"enabled\":false}],\"generatedAt\":1000}";
        VoiceHealth.Report r = VoiceHealth.check(devices, voice, 1000);
        assertEquals(0, r.covered);
        assertEquals(1, r.missing);
        assertEquals(1, r.disabledCount);
        assertTrue("全部停用等于没有口令", r.hasIssue());
    }

    @Test
    public void disabledCountIsZeroForNormalTable() {
        List<SimDevice> devices = new ArrayList<>(Arrays.asList(
                dev("1", "plug.1", "客厅插座")));
        VoiceHealth.Report r = VoiceHealth.check(devices, json(1000, "打开客厅插座"), 1000);
        assertEquals(0, r.disabledCount);
        assertEquals(1, r.covered);
    }

    /** v573：既没有 HA 目标、也没有本地转发的口令 = 失效，结论里要说清是「没有可用目标」。*/
    @Test
    public void danglingRuleIsCountedAndExplained() {
        String voice = "{\"rules\":[{\"phrase\":\"打开旧灯\"}],\"generatedAt\":1000}";
        // 不给设备：避免「设备没口令」抢先占掉结论句，这里只看失效口径。
        VoiceHealth.Report r = VoiceHealth.check(new ArrayList<>(), voice, 1000);
        assertEquals(1, r.dangling);
        assertEquals(0, r.orphanDeleted);
        assertEquals(1, r.cleanable());
        assertTrue(r.hasIssue());
        assertTrue(r.verdict().contains("没有可用目标"));
        assertFalse("没有指向已删除设备，不该写已删除", r.verdict().contains("已删除"));
    }

    /** v573：两类失效并存时，清理条数 = 两者之和（与 cleanDead 返回值同口径）。*/
    @Test
    public void cleanableSumsBothKinds() {
        String voice = "{\"rules\":["
                + "{\"phrase\":\"打开旧灯\"},"
                + "{\"phrase\":\"打开旧插座\",\"localForward\":{\"did\":\"77\"}}],"
                + "\"generatedAt\":1000}";
        VoiceHealth.Report r = VoiceHealth.check(new ArrayList<>(), voice, 1000);
        assertEquals(1, r.dangling);
        assertEquals(1, r.orphanDeleted);
        assertEquals(2, r.cleanable());
        assertTrue(r.verdict().contains("已删除"));
        assertTrue(r.verdict().contains("没有可用目标"));
    }
}

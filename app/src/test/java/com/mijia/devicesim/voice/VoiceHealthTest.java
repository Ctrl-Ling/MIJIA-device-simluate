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

    @Test
    public void flagsStaleWhenConfigSavedAfterGeneration() {
        VoiceHealth.Report r = VoiceHealth.check(
                new ArrayList<>(Arrays.asList(dev("1", "plug.1", "插座"))),
                json(1000, "打开插座"), 3000);
        assertTrue(r.stale);
        assertTrue(r.verdict().contains("重新生成"));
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
}

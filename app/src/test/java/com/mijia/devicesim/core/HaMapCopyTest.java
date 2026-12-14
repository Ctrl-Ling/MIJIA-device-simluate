package com.mijia.devicesim.core;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/** v534：同型号批量复制映射的筛选与文案。 */
public class HaMapCopyTest {

    private static SimDevice dev(String did, String model, String name) {
        SimDevice d = new SimDevice();
        d.did = did;
        d.model = model;
        d.name = name;
        return d;
    }

    private static List<SimDevice> list(SimDevice... ds) {
        return new ArrayList<>(Arrays.asList(ds));
    }

    @Test
    public void picksOnlySameModelOthers() {
        List<SimDevice> all = list(
                dev("100", "dehumidifier.1", "除湿机"),
                dev("200", "dehumidifier.1", "除湿机"),
                dev("300", "dehumidifier.1", "阳台除湿机"),
                dev("400", "aircondition.1", "空调"));

        List<SimDevice> others = HaMapCopy.sameModelOthers(all, "100", "dehumidifier.1");

        assertEquals(2, others.size());
        assertTrue(others.get(0).did.equals("200") || others.get(0).did.equals("300"));
    }

    @Test
    public void emptyModelHasNoTargets() {
        List<SimDevice> all = list(dev("100", "", "手工建的"), dev("200", "", "另一台"));
        assertTrue(HaMapCopy.sameModelOthers(all, "100", "").isEmpty());
    }

    @Test
    public void blankModelIsNotTreatedAsSameFamily() {
        List<SimDevice> all = list(
                dev("100", "dehumidifier.1", "除湿机"),
                dev("200", "   ", "没填型号"));
        assertTrue(HaMapCopy.sameModelOthers(all, "100", "dehumidifier.1").isEmpty());
    }

    @Test
    public void nullListIsSafe() {
        assertTrue(HaMapCopy.sameModelOthers(null, "100", "dehumidifier.1").isEmpty());
    }

    @Test
    public void rowLabelKeepsDidTail() {
        assertEquals("除湿机 · 123456", HaMapCopy.rowLabel("除湿机", "9123456789123456"));
        assertEquals("除湿机 · 12", HaMapCopy.rowLabel("除湿机", "12"));
        assertEquals("未命名设备 · 999", HaMapCopy.rowLabel("", "999"));
    }

    @Test
    public void textsMatchTargets() {
        assertEquals("再次应用映射到同型号的 3 台", HaMapCopy.buttonLabel(3));
        assertTrue(HaMapCopy.confirmMessage(5, 2).contains("5 条映射"));
        assertTrue(HaMapCopy.confirmMessage(5, 2).contains("2 台"));
        assertEquals("已覆盖 2 台 · 点这里撤销", HaMapCopy.appliedNote(2));
    }
}

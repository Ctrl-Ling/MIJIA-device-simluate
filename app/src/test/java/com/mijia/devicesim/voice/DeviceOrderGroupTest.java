/*
 * Author: WorkBuddy
 * Last Modified At: 2026-12-08 18:50:00 +08:00
 *
 * v478：口令卡片按「家庭 + 房间」定位设备序。
 * 复现的缺陷：卡片只拿第一条口令原文反查设备名，设备改名后旧口令不再含新名字，
 * indexOf 全返回 -1，整批卡片退化成按设备名字典序。
 */
package com.mijia.devicesim.voice;

import com.mijia.devicesim.core.SimDevice;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;

public class DeviceOrderGroupTest {

    private static final Map<String, List<String>> NO_ALIAS = new HashMap<String, List<String>>();

    private static SimDevice dev(String home, String room, String name) {
        SimDevice d = new SimDevice();
        d.homeId = home;
        d.roomName = room;
        d.name = name;
        return d;
    }

    private static List<SimDevice> threeDevices() {
        List<SimDevice> list = new ArrayList<SimDevice>();
        list.add(dev("h1", "客厅", "客厅空调"));
        list.add(dev("h1", "书房", "书房空调"));
        list.add(dev("h2", "客厅", "老家客厅空调"));
        return list;
    }

    @Test
    public void renamedDeviceStillOrdersByRoom() {
        List<SimDevice> devices = threeDevices();
        // 口令还是旧设备名，设备已改成「书房空调」：文本匹配认不出
        assertEquals(-1, DeviceOrder.indexOf("把书房那个调到 26 度", devices, NO_ALIAS));
        // 但按家庭 + 房间能定位到第 2 台
        assertEquals(1, DeviceOrder.indexOfGroup("h1",
                Collections.singleton("书房"), "把书房那个调到 26 度", devices, NO_ALIAS));
    }

    @Test
    public void sameRoomNameInOtherHomeDoesNotMatch() {
        List<SimDevice> devices = threeDevices();
        // 房间同名但家庭是 h1，应命中 h1 的客厅（下标 0），不是 h2 的那台
        assertEquals(0, DeviceOrder.indexOfGroup("h1",
                Collections.singleton("客厅"), "空调", devices, NO_ALIAS));
        assertEquals(2, DeviceOrder.indexOfGroup("h2",
                Collections.singleton("客厅"), "空调", devices, NO_ALIAS));
    }

    @Test
    public void emptyRoomFallsBackToHomeOnly() {
        List<SimDevice> devices = threeDevices();
        // 「所有家庭」类卡片（homeKey 空、rooms 空）取设备表第一台
        assertEquals(0, DeviceOrder.indexOfGroup("", null, null, devices, NO_ALIAS));
        // 指定家庭但不限房间：取该家庭第一台
        assertEquals(0, DeviceOrder.indexOfGroup("h1", null, null, devices, NO_ALIAS));
    }

    @Test
    public void unknownHomeFallsBackToText() {
        List<SimDevice> devices = threeDevices();
        // 家庭对不上时退回口令文本，命中「客厅空调」
        assertEquals(1, DeviceOrder.indexOfGroup("h9",
                Collections.singleton("厨房"), "书房空调开到 26 度", devices, NO_ALIAS));
        // 两边都认不出 → -1
        assertEquals(-1, DeviceOrder.indexOfGroup("h9",
                Collections.singleton("厨房"), "随便说一句", devices, NO_ALIAS));
    }

    @Test
    public void emptyDeviceListIsSafe() {
        assertEquals(-1, DeviceOrder.indexOfGroup("h1", Arrays.asList("客厅"), "开灯",
                new ArrayList<SimDevice>(), NO_ALIAS));
        assertEquals(-1, DeviceOrder.indexOfGroup("h1", null, null, null, NO_ALIAS));
    }
}

package com.mijia.devicesim.order;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.mijia.devicesim.core.DeviceOrder;
import com.mijia.devicesim.core.SimDevice;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** 「先按家庭分，再按房间分」的底层顺序。 */
public class DeviceOrderTest {

    private static SimDevice d(String did, String homeId, String room) {
        SimDevice x = new SimDevice();
        x.did = did;
        x.model = "test.model";
        x.name = did;
        x.homeId = homeId;
        x.roomName = room;
        return x;
    }

    private static List<String> dids(List<SimDevice> list) {
        List<String> out = new ArrayList<String>();
        for (SimDevice x : list) out.add(x.did);
        return out;
    }

    /** homes.json 里的家庭顺序、房间顺序就是这里登记的顺序。*/
    private static DeviceOrder.Layout layout() {
        return new DeviceOrder.Layout()
                .addHome("h1", "玉环家").addRoom("h1", "客厅").addRoom("h1", "主卧")
                .addHome("h2", "椒江家").addRoom("h2", "客厅");
    }

    @Test
    public void 家庭在外层_房间在内层() {
        List<SimDevice> list = new ArrayList<SimDevice>(Arrays.asList(
                d("9b", "h2", "客厅"),
                d("9c", "h1", "主卧"),
                d("9a", "h1", "客厅")));
        assertTrue(DeviceOrder.regroup(list, layout()));
        assertEquals(Arrays.asList("9a", "9c", "9b"), dids(list));
    }

    @Test
    public void 同家庭同房间保持原有先后() {
        // 故意把 h2 的一台塞在前面：重排只搬家，不能颠倒同房间内部原本谁先谁后
        List<SimDevice> list = new ArrayList<SimDevice>(Arrays.asList(
                d("9x", "h2", "客厅"),
                d("9z", "h1", "客厅"),
                d("9y", "h1", "客厅")));
        assertTrue(DeviceOrder.regroup(list, layout()));
        assertEquals(Arrays.asList("9z", "9y", "9x"), dids(list));
    }

    @Test
    public void 未登记房间排已知房间之后_按名称() {
        List<SimDevice> list = new ArrayList<SimDevice>(Arrays.asList(
                d("9c", "h1", "书房"),
                d("9b", "h1", "主卧"),
                d("9a", "h1", "客厅")));
        assertTrue(DeviceOrder.regroup(list, layout()));
        assertEquals(Arrays.asList("9a", "9b", "9c"), dids(list));
    }

    @Test
    public void 未指定家庭排最后_但内部仍按房间聚拢() {
        List<SimDevice> list = new ArrayList<SimDevice>(Arrays.asList(
                d("9s1", "", "客厅"),
                d("9h", "h1", "主卧"),
                d("9s2", "", "主卧")));
        assertTrue(DeviceOrder.regroup(list, layout()));
        assertEquals(Arrays.asList("9h", "9s1", "9s2"), dids(list));
    }

    @Test
    public void 已经合规时不动也不重编sort() {
        List<SimDevice> list = new ArrayList<SimDevice>(Arrays.asList(
                d("9a", "h1", "客厅"), d("9b", "h1", "主卧")));
        list.get(0).sort = 7;
        list.get(1).sort = 8;
        assertTrue(DeviceOrder.isGrouped(list, layout()));
        assertFalse(DeviceOrder.regroup(list, layout()));
        assertEquals(7, list.get(0).sort);
        assertEquals(8, list.get(1).sort);
    }

    @Test
    public void 重排后sort从1连续() {
        List<SimDevice> list = new ArrayList<SimDevice>(Arrays.asList(
                d("9b", "h2", "客厅"), d("9a", "h1", "客厅")));
        assertTrue(DeviceOrder.regroup(list, layout()));
        assertEquals(1, list.get(0).sort);
        assertEquals(2, list.get(1).sort);
    }

    @Test
    public void 空房间名归一成默认房间() {
        List<SimDevice> list = new ArrayList<SimDevice>(Arrays.asList(
                d("9b", "h1", "主卧"), d("9a", "h1", "  ")));
        assertTrue(DeviceOrder.regroup(list, layout()));
        // 客厅在 homes.json 里排在主卧前面，空串也要归到客厅而不是自成一组
        assertEquals(Arrays.asList("9a", "9b"), dids(list));
    }

    @Test
    public void 分组键区分家庭_同名房间不并组() {
        assertEquals(DeviceOrder.groupKey(d("9a", "h1", "客厅")),
                DeviceOrder.groupKey(d("9b", "h1", " 客厅 ")));
        assertFalse(DeviceOrder.groupKey(d("9a", "h1", "客厅"))
                .equals(DeviceOrder.groupKey(d("9c", "h2", "客厅"))));
    }
}

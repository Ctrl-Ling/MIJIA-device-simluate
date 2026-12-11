package com.mijia.devicesim.ui;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

/**
 * v545：字号档位归位。
 *
 * <p>代码侧 68 处 setTextSize 全部改走 {@link Ui#textSize}，本用例盯的就是「没有漏网的半档值」：
 * 旧的 11.5 / 10.5 必须落到 12 / 11，其余档位一个都不能被改写。</p>
 */
public class UiSnapSpTest {

    @Test
    public void 已存在的档位保持不变() {
        int[] steps = {10, 11, 12, 13, 14, 15, 16, 18, 20, 24};
        for (int s : steps) {
            assertEquals("档位 " + s + " 不应被改写", s, Ui.snapSp(s));
        }
    }

    @Test
    public void 半档值向大一档归位() {
        assertEquals(12, Ui.snapSp(11.5f));
        assertEquals(11, Ui.snapSp(10.5f));
    }

    @Test
    public void 越界值收到两端() {
        assertEquals(10, Ui.snapSp(8));
        assertEquals(10, Ui.snapSp(9.9f));
        assertEquals(24, Ui.snapSp(30));
        assertEquals(24, Ui.snapSp(25));
    }

    @Test
    public void 中间值就近归位() {
        assertEquals(12, Ui.snapSp(12.4f));
        assertEquals(13, Ui.snapSp(13.4f));
        assertEquals(15, Ui.snapSp(14.6f));
    }

    @Test
    public void 十七只能落到十六或十八() {
        int got = Ui.snapSp(17f);
        assertEquals("17 不是档位，等距时取大一档", 18, got);
        assertEquals(18, Ui.snapSp(17.2f));
        assertEquals(16, Ui.snapSp(16.8f));
    }
}

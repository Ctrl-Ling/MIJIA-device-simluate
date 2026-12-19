package com.mijia.devicesim.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * v597：米家版本能力判定的回归。
 *
 * <p>这条判定的用处只有一个 —— 在体检页如实告诉用户「你这一版米家上，场景编辑认不出模拟设备」。
 * 所以两个方向都要盯住：**该拦的别漏**（601 起必须为 false），**不该拦的别误伤**
 * （501 与 11.10.x 必须为 true）。版本串认不出时按可用处理，不能凭猜测吓人。
 */
public class MijiaCompatTest {

    @Test
    public void 六百零一起场景编辑判为不可用() {
        assertFalse(MijiaCompat.sceneEditorSupported("11.11.601"));
        assertFalse(MijiaCompat.sceneEditorSupported("11.11.700"));
        assertFalse(MijiaCompat.sceneEditorSupported("11.12.0"));
        assertFalse(MijiaCompat.sceneEditorSupported("12.0.0"));
    }

    @Test
    public void 五百零一及更早判为可用() {
        assertTrue(MijiaCompat.sceneEditorSupported("11.11.501"));
        assertTrue(MijiaCompat.sceneEditorSupported("11.11.599"));
        assertTrue(MijiaCompat.sceneEditorSupported("11.10.703"));
        assertTrue(MijiaCompat.sceneEditorSupported("11.9.9"));
        assertTrue(MijiaCompat.sceneEditorSupported("10.99.999"));
    }

    @Test
    public void 带后缀与括号的版本串也能认() {
        // 用户实际装的是「米家-11.11.601(111116011)」这种串
        assertFalse(MijiaCompat.sceneEditorSupported("11.11.601(111116011)"));
        assertTrue(MijiaCompat.sceneEditorSupported("11.11.501 (111115011)"));
        assertTrue(MijiaCompat.sceneEditorSupported("  11.11.501  "));
    }

    @Test
    public void 版本串认不出时按可用处理() {
        assertTrue(MijiaCompat.sceneEditorSupported(null));
        assertTrue(MijiaCompat.sceneEditorSupported(""));
        assertTrue(MijiaCompat.sceneEditorSupported("unavailable"));
        assertTrue(MijiaCompat.sceneEditorSupported("11"));
        assertTrue(MijiaCompat.sceneEditorSupported("11.11"));
    }

    @Test
    public void 提示文案只在不可用时给出且带上版本号() {
        assertNull(MijiaCompat.sceneEditorNote("11.11.501"));
        assertNull(MijiaCompat.sceneEditorNote(null));

        // v603：11.11.601 及以后改走「实验性接管」的提示，这条通用文案留给
        // 结构确实变过的更远版本（次版本号跳走或大版本跳跃）
        String note = MijiaCompat.sceneEditorNote("11.12.0");
        assertNotNull(note);
        assertTrue(note.contains("11.12.0"));
        // 必须说清楚设备控制不受影响，否则用户会以为整个模块坏了
        assertTrue(note.contains("设备控制不受影响"));
    }

    @Test
    public void 实验性接管只覆盖六百零一及以后() {
        // v603：601 的挂点找到了（房间分组构造仍在），不该再被判成「结构性无解」
        assertTrue(MijiaCompat.sceneEditorExperimental("11.11.601"));
        assertTrue(MijiaCompat.sceneEditorExperimental("11.11.601(111116011)"));
        assertTrue(MijiaCompat.sceneEditorExperimental("11.11.700"));
        assertFalse(MijiaCompat.sceneEditorExperimental("11.11.600"));
        assertFalse(MijiaCompat.sceneEditorExperimental("11.11.501"));
        assertFalse(MijiaCompat.sceneEditorExperimental("11.12.0"));
        assertFalse(MijiaCompat.sceneEditorExperimental(null));
    }

    @Test
    public void 实验性提示要说清挂了哪一段并给反馈出口() {
        String note = MijiaCompat.sceneEditorNote("11.11.601");
        assertNotNull(note);
        assertTrue(note.contains("房间分组"));
        assertTrue(note.contains("钩子命中"));
        // 601 仍不是「实测通过」，文案里要留着未验证的措辞
        assertTrue(note.contains("真机"));
    }

    @Test
    public void 实验性提示要交代能力列表的型号限制() {
        // v605：601 的仓库返回值从 gxo 包装变成裸 ArrayList，模块没法给「本地没 TCA 配置」
        // 的型号现造条目 —— 这条限制用户会直接撞上，文案里必须说清并给出可行的绕法
        String note = MijiaCompat.sceneEditorNote("11.11.601");
        assertNotNull(note);
        assertTrue(note.contains("TCA 配置"));
        assertTrue(note.contains("型号"));
    }

    @Test
    public void 实验性提示要说清场景执行走云端这件事() {
        // v605：米家的「执行场景」最终调 scene.api 的服务端接口，模拟设备云端不存在，
        // 点执行不会下发。不写清楚，用户会以为建好就能用
        String note = MijiaCompat.sceneEditorNote("11.11.601");
        assertNotNull(note);
        assertTrue(note.contains("云端"));
        assertTrue(note.contains("HA"));
    }

    @Test
    public void 实验性提示要交代编辑延时页列不出模拟设备() {
        // v605 收尾：「编辑延时」页按 did 查 Tplv2Provider 的云端模板缓存后再筛一遍，
        // 模拟 did 不在云端模板里，补写也会被丢掉 —— 结构性限制，得提前说明
        String note = MijiaCompat.sceneEditorNote("11.11.601");
        assertNotNull(note);
        assertTrue(note.contains("延时"));
        assertTrue(note.contains("云端模板"));
    }

    @Test
    public void 提示文案要给出这一版上的替代做法() {
        // v602：只说「接不上」用户还是不知道怎么办，文案里得点明改走 HA 自动化或语音指令表
        String note = MijiaCompat.sceneEditorNote("11.11.601");
        assertNotNull(note);
        assertTrue(note.contains("HA"));
        assertTrue(note.contains("语音指令表"));
    }

    @Test
    public void 六百零一之后的版本不能说成是六百零一那一版() {
        // 11.11.700 也走 experimental 档，但手上没有它的安装包 —— 文案要是照抄「601 把选设备页
        // 换成了挂起函数」，700 的用户会以为在说别人的事。两档必须分开写。
        String n601 = MijiaCompat.sceneEditorNote("11.11.601");
        assertNotNull(n601);
        assertTrue(n601.startsWith("米家 11.11.601"));

        String n700 = MijiaCompat.sceneEditorNote("11.11.700");
        assertNotNull(n700);
        assertFalse("700 的文案不能以 601 开头", n700.startsWith("米家 11.11.601"));
        assertTrue("要带上用户自己的版本号", n700.contains("11.11.700"));
        assertTrue("要说清没单独核对", n700.contains("没有单独的安装包可核对"));
        // 但边界说明还得在，否则用户不知道该绕什么
        assertTrue(n700.contains("云端"));
        assertTrue(n700.contains("TCA 配置"));
    }
}

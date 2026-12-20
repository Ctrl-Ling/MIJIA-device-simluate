package com.mijia.devicesim.core;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertFalse;

/**
 * 夜间自查第 17 轮：「最近一次失败原因」这一格只属于**这一次尝试**。
 *
 * <p>真因：这格是全局的、谁都能写。以前只有同步 {@code save()} 在开头清它，异步入口
 * {@code saveAsync} 的「这次进程没读到过配置 → 拒写」分支既不写原因也不清旧的 ——
 * 用户点复制/保存失败时，界面读到的是上一次无关动作留下的原因（比如「要写的 HA 映射是空的」），
 * 而真正的毛病是通道坏了。这里钉住的就是「一次尝试开始，上一次的原因一律作废」。</p>
 */
public class ConfigNoteTest {

    @Test
    public void 尝试开始时上一次的原因作废() {
        ConfigRepository.noteUiFailure("要写的 HA 映射是空的（0 条规则），整份替换会清空原有映射");
        assertEquals(true, ConfigRepository.lastSaveError() != null);
        ConfigRepository.beginSaveAttempt();
        assertNull(ConfigRepository.lastSaveError());
    }

    @Test
    public void 本次尝试写的原因照常可读() {
        ConfigRepository.beginSaveAttempt();
        ConfigRepository.noteUiFailure("Provider 未收单；本地镜像 也写不进去");
        assertEquals("Provider 未收单；本地镜像 也写不进去", ConfigRepository.lastSaveError());
    }

    @Test
    public void 作废之后新的原因不会被误清() {
        ConfigRepository.noteUiFailure("旧原因");
        ConfigRepository.beginSaveAttempt();
        ConfigRepository.noteUiFailure("新原因");
        assertEquals("新原因", ConfigRepository.lastSaveError());
    }

    @Test
    public void 异步入口也先作废旧原因() {
        ConfigRepository.noteUiFailure("勾选的这几台已经不在当前清单里了（列表数据过期）");
        final boolean[] got = new boolean[1];
        final boolean[] done = new boolean[1];
        ConfigRepository.saveAsync(null, null, new ConfigRepository.SaveCb() {
            @Override
            public void done(boolean ok) {
                done[0] = true;
                got[0] = ok;
            }
        });
        assertEquals(true, done[0]);
        assertFalse(got[0]);
        // 这次没写成，但它没说原因 —— 界面该退回「通道不可用」，不能报上一次的错
        assertNull(ConfigRepository.lastSaveError());
    }
}

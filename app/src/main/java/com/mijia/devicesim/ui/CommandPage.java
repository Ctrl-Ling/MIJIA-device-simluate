/*
 * Author: Ctrl-Ling
 * Last Modified At: 2026-12-15
 */
package com.mijia.devicesim.ui;

import android.widget.ArrayAdapter;

/**
 * v559：两条「生成 shell 命令」页的公共骨架。
 *
 * <p>{@link ShellCommandActivity}（拼米家 control 广播）与
 * {@link IrShellCommandActivity}（拼 service call consumer_ir）是照着同一个模板长出来的：
 * 上面几个下拉框选对象、中间几行说明、下面一个结果框加「复制/发送」。两边真正重复的只有
 * 三件事：下拉框适配器、程序化回填期间的防触发守卫、复制到剪贴板（含「还没有…」空串文案）。
 * 命令格式与数据源完全不同，所以只抽这三件，不硬合两个页面 —— 合并的结果只会是
 * 一半字段在其中一页永远为空。</p>
 */
public abstract class CommandPage extends SimActivity {

    /**
     * 程序化回填控件期间置 true。
     *
     * <p>选设备后要按型号回填功能/取值下拉框，而 setSelection 会触发 onItemSelected，
     * 于是「回填」被当成「用户改了选项」，命令串跟着重算一遍、还可能把用户手填的值冲掉。</p>
     */
    protected boolean filling;

    /** 下拉框统一用玻璃皮肤（收起/展开两套布局都在 layout/item_spinner_*）。*/
    protected ArrayAdapter<Object> adapter(Object... items) {
        return UiKit.spinnerAdapter(this, items);
    }

    /**
     * 复制结果文本。
     *
     * @param text     要复制的正文；以「还没有」开头的占位串按「没东西可复制」处理
     * @param emptyMsg 没内容时的提示
     * @param clipLabel 剪贴板标签（两个页各用自己的，便于区分来源）
     * @param okMsg    复制成功的提示
     */
    protected void copyCommand(String text, String emptyMsg, String clipLabel, String okMsg) {
        String body = text != null && text.startsWith("还没有") ? null : text;
        UiKit.copy(this, body, emptyMsg, clipLabel, okMsg);
    }
}

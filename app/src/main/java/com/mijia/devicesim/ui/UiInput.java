package com.mijia.devicesim.ui;

import android.content.Context;

import androidx.appcompat.widget.AppCompatEditText;

/**
 * 模块里所有输入框的统一基类（v531）。
 *
 * <p>这里的框填的是 DID、HA 长期令牌、型号名、shell 命令这类「只有用户自己知道」的
 * 值，跟姓名/邮箱/密码毫无关系。系统默认会把它们当成可自动填充字段，弹「用某某账号
 * 填充」的浮层，填进去的是垃圾，还可能把令牌读进自动填充服务的候选里。
 *
 * <p>所以统一关掉：{@code importantForAutofill=no} + {@code saveEnabled=false}。
 * 布局里的 XML 输入框没法走这个类，只能各处加 {@code android:importantForAutofill="no"}。
 */
public class UiInput extends AppCompatEditText {

    public UiInput(Context ctx) {
        super(ctx);
        setImportantForAutofill(IMPORTANT_FOR_AUTOFILL_NO);
        setSaveEnabled(false);
    }
}

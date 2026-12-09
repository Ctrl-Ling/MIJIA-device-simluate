/*
 * Author: WorkBuddy
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-08 20:52:00 +08:00
 */
package com.mijia.devicesim.ui;

import android.content.Intent;
import android.os.Bundle;

import androidx.appcompat.app.AppCompatActivity;

/**
 * 语音指令表的薄壳 Activity（v482）。
 *
 * <p>页面本体已经搬进 {@link VoiceRulesPage}，作为主界面里的一个 tab 页常驻；
 * 这个壳只留给外部按 Activity 方式拉起的老入口（如体检页的「语音」跳转），
 * 外壳只转发生命周期与结果回调，避免页面逻辑出现两份。
 */
public class VoiceRulesActivity extends AppCompatActivity {

    private VoiceRulesPage page;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        page = new VoiceRulesPage(this);
        setContentView(page.create(savedInstanceState));
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (page != null) page.onShown();
    }

    @Override
    protected void onPause() {
        if (page != null) page.onHidden();
        super.onPause();
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        if (page != null) page.saveState(outState);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (page != null) page.handleActivityResult(requestCode, resultCode, data);
    }
}

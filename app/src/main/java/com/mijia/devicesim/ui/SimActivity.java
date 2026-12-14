package com.mijia.devicesim.ui;

import android.os.Bundle;
import android.view.MenuItem;

import androidx.annotation.NonNull;
import androidx.appcompat.app.ActionBar;
import androidx.appcompat.app.AppCompatActivity;

/**
 * v555：所有从主界面进入的子页共用一套顶栏行为。
 *
 * <p>以前 manifest 里都写了 parentActivityName，但没有任何页面调用
 * {@code setDisplayHomeAsUpEnabled}，所以 ActionBar 上从来没有返回箭头；
 * {@code DeviceEditActivity} 甚至处理了 {@code android.R.id.home}，等于在等一个
 * 永远不会出现的箭头。这里在 {@link #onPostCreate} 统一开启，并统一处理点击。
 */
public class SimActivity extends AppCompatActivity {

    @Override
    protected void onPostCreate(Bundle savedInstanceState) {
        super.onPostCreate(savedInstanceState);
        ActionBar bar = getSupportActionBar();
        if (bar != null) {
            bar.setDisplayHomeAsUpEnabled(true);
            bar.setDisplayShowHomeEnabled(true);
        }
    }

    @Override
    public boolean onOptionsItemSelected(@NonNull MenuItem item) {
        if (item.getItemId() == android.R.id.home) {
            getOnBackPressedDispatcher().onBackPressed();
            return true;
        }
        return super.onOptionsItemSelected(item);
    }
}

/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-08 21:10:00 +08:00
 */
package com.mijia.devicesim.ui;

import android.content.Intent;
import android.os.Bundle;
import android.view.Menu;
import android.view.MenuItem;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;

/**
 * 型号库的薄壳 Activity（v482）。
 *
 * <p>型号库本体已经搬进 {@link DeviceLibraryPage}，作为主界面里的一个 tab 页常驻；
 * 这个类只剩「从编辑页进来挑型号」这一条模态路径：宿主 Activity 建页面、
 * 选中一行后把 model + 中文名 setResult 回去，选完即 finish。
 *
 * <p>菜单、目录同步、导入导出都在页面里，壳只负责转发，避免两套逻辑。
 */
public class ModelLibraryActivity extends SimActivity implements DeviceLibraryPage.PickCallback {

    static final String EXTRA_PICK_MODE = "pickMode";
    static final String EXTRA_PICKED_MODEL = "model";
    static final String EXTRA_PICKED_NAME = "modelName";

    private DeviceLibraryPage page;

    // 用于页面里的「导入 / 导出 spec」；挑型号流程用不到，但页面构造需要，一并注册
    private final ActivityResultLauncher<String> importFile =
            registerForActivityResult(new ActivityResultContracts.GetContent(),
                    uri -> {
                        if (page != null) page.doImportSpecs(uri);
                    });
    private final ActivityResultLauncher<String> exportFile =
            registerForActivityResult(new ActivityResultContracts.CreateDocument("application/json"),
                    uri -> {
                        if (page != null) page.doExportSpecs(uri);
                    });

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        boolean pickMode = getIntent() != null && getIntent().getBooleanExtra(EXTRA_PICK_MODE, false);
        page = new DeviceLibraryPage(this, pickMode, importFile, exportFile,
                pickMode ? this : null);
        setContentView(page.create(savedInstanceState));
        EdgeToEdge.apply(this);
    }

    /** 挑型号模式：选中一行就把结果回传给编辑页。*/
    @Override
    public void onPicked(String model, String name) {
        Intent data = new Intent()
                .putExtra(EXTRA_PICKED_MODEL, model)
                .putExtra(EXTRA_PICKED_NAME, name);
        setResult(RESULT_OK, data);
        finish();
    }

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        return page != null && page.onCreateOptionsMenu(menu);
    }

    @Override
    public boolean onPrepareOptionsMenu(Menu menu) {
        return page != null && page.onPrepareOptionsMenu(menu);
    }

    @Override
    public boolean onOptionsItemSelected(@NonNull MenuItem item) {
        if (item.getItemId() == android.R.id.home) {
            return super.onOptionsItemSelected(item);
        }
        return page != null && page.onOptionsItemSelected(item);
    }
}

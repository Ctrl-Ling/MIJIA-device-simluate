package com.mijia.devicesim.ui;

import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.widget.SwitchCompat;

import com.mijia.devicesim.R;

/**
 * 主题（v551）：底栏的三个外观开关，排版照 AppMarket 的「主题」页。
 *
 * <p>改动即存即生效——这里没有保存按钮，返回主界面时 MainActivity.onResume 会重新
 * {@link DockStyle#apply} 一遍。三个开关有依赖：悬浮关了，玻璃和模糊都置灰；
 * 玻璃关了，模糊也置灰，避免出现「开着但看不出变化」的假开关。
 */
public final class ThemeActivity extends AppCompatActivity {

    private SwitchCompat blurSw;
    private SwitchCompat floatSw;
    private SwitchCompat glassSw;
    private View blurRow;
    private View glassRow;

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_theme);
        EdgeToEdge.apply(this);

        if (getSupportActionBar() != null) {
            getSupportActionBar().setDisplayHomeAsUpEnabled(true);
            getSupportActionBar().setTitle(R.string.title_theme);
        }

        LinearLayout list = findViewById(R.id.theme_list);
        LayoutInflater inflater = LayoutInflater.from(this);
        blurRow = addRow(inflater, list, R.string.theme_blur, R.string.theme_blur_desc,
                DockStyle.KEY_BLUR, DockStyle.blur(this), true);
        View floatRow = addRow(inflater, list, R.string.theme_floating, R.string.theme_floating_desc,
                DockStyle.KEY_FLOATING, DockStyle.floating(this), true);
        glassRow = addRow(inflater, list, R.string.theme_glass, R.string.theme_glass_desc,
                DockStyle.KEY_GLASS, DockStyle.glass(this), true);
        blurSw = blurRow.findViewById(R.id.switch_toggle);
        floatSw = floatRow.findViewById(R.id.switch_toggle);
        glassSw = glassRow.findViewById(R.id.switch_toggle);

        floatSw.setOnCheckedChangeListener((b, checked) -> {
            DockStyle.set(this, DockStyle.KEY_FLOATING, checked);
            syncRows();
        });
        glassSw.setOnCheckedChangeListener((b, checked) -> {
            DockStyle.set(this, DockStyle.KEY_GLASS, checked);
            syncRows();
        });
        blurSw.setOnCheckedChangeListener((b, checked) ->
                DockStyle.set(this, DockStyle.KEY_BLUR, checked));
        syncRows();
    }

    /** 一行开关；带 divider 的由调用方在 list 里补。*/
    private View addRow(LayoutInflater inflater, LinearLayout list, int name, int desc,
                        String key, boolean checked, boolean dividerBefore) {
        if (dividerBefore && list.getChildCount() > 0) {
            View line = new View(this);
            line.setBackgroundColor(getColor(R.color.glass_divider));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, Ui.dp(this, 1));
            lp.leftMargin = Ui.dp(this, 14);
            lp.rightMargin = Ui.dp(this, 14);
            list.addView(line, lp);
        }
        View row = inflater.inflate(R.layout.item_switch_row, list, false);
        ((TextView) row.findViewById(R.id.switch_name)).setText(name);
        ((TextView) row.findViewById(R.id.switch_desc)).setText(desc);
        SwitchCompat sw = row.findViewById(R.id.switch_toggle);
        sw.setChecked(checked);
        row.setOnClickListener(v -> {
            if (sw.isEnabled()) sw.setChecked(!sw.isChecked());
        });
        list.addView(row);
        return row;
    }

    /** 按依赖关系置灰：玻璃依赖悬浮，模糊依赖玻璃。*/
    private void syncRows() {
        boolean floating = floatSw != null && floatSw.isChecked();
        setRowEnabled(glassRow, floating);
        boolean glass = floating && glassSw != null && glassSw.isChecked();
        setRowEnabled(blurRow, glass);
    }

    private void setRowEnabled(View row, boolean enabled) {
        if (row == null) return;
        row.setAlpha(enabled ? 1f : 0.42f);
        View sw = row.findViewById(R.id.switch_toggle);
        if (sw != null) sw.setEnabled(enabled);
    }

    @Override
    public boolean onSupportNavigateUp() {
        finish();
        return true;
    }
}

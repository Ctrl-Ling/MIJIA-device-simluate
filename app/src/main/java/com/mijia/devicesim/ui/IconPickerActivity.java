/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-20 12:20:00 +08:00
 */
package com.mijia.devicesim.ui;

import android.content.Intent;
import android.graphics.Bitmap;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.LruCache;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.GridView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;

import com.mijia.devicesim.R;
import com.mijia.devicesim.core.IconStore;
import com.mijia.devicesim.core.Log;
import com.mijia.devicesim.core.Toasts;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 选一张设备图标（v642）。
 *
 * <p>两种来源：内置图标包（assets/icons，1602 张，文件名就是型号，可按型号搜）+ 从相册自己挑一张。
 * 选中后立刻把图落到模块的 {@code files/icons}，把 id 回传给编辑页；编辑页保存时写进
 * {@code SimDevice.iconId}，注入层再把 {@code Device.icon} 换成本地 content:// URL。
 *
 * <p>缩略图是异步解码 + LruCache：1602 张全量存在 assets 里，不能一次性读进内存，
 * GridView 滚到哪儿解到哪儿，并按 px 采样。
 */
public class IconPickerActivity extends SimActivity {

    /** 回传：选中的图标 id；空串 = 恢复「跟随型号」。*/
    public static final String EXTRA_PICKED_ICON = "pickedIcon";

    private static final int THUMB_PX = 128;
    private static final int COLUMNS = 4;

    private final List<String> shown = new ArrayList<>();
    private final ExecutorService pool = Executors.newSingleThreadExecutor();
    private final LruCache<String, Bitmap> thumbs = new LruCache<String, Bitmap>(64) {
        @Override
        protected int sizeOf(String key, Bitmap value) {
            return 1;
        }
    };

    private GridView grid;
    private IconAdapter adapter;
    private String keyword = "";
    /** v660：品类筛选（空串 = 全部）；取值来自型号库的 category，按型号名反查。*/
    private String catFilter = "";
    /** 型号 id → 品类名，只算一次（1602 次 find）；null = 还没算。*/
    private java.util.Map<String, String> catOfId;
    /** 品类 chip 与它们的当前选中态，点选时只切皮肤不重建。*/
    private final List<TextView> catChips = new ArrayList<>();
    private final List<String> catValues = new ArrayList<>();
    private TextView countLabel;

    private final ActivityResultLauncher<String> album =
            registerForActivityResult(new ActivityResultContracts.GetContent(), uri -> {
                if (uri == null) return;
                String id = IconStore.importFromUri(this, uri);
                if (id == null) {
                    Toasts.show(this, "这张图读取失败，换一张试试");
                    return;
                }
                finishWith(id);
            });

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setTitle(R.string.title_icon_picker);
        setContentView(build());
        EdgeToEdge.apply(this);
        applyFilter("");
    }

    private View build() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = Ui.dp(this, 14);
        root.setPadding(pad, Ui.dp(this, 8), pad, pad);

        EditText search = new EditText(this);
        search.setHint(R.string.hint_icon_search);
        search.setSingleLine(true);
        search.setTextSize(14);
        search.setTextColor(getColor(R.color.ink));
        search.setHintTextColor(getColor(R.color.ink_muted));
        search.setBackgroundResource(R.drawable.bg_glass_pill_input);
        search.setPadding(Ui.dp(this, 14), 0, Ui.dp(this, 14), 0);
        search.setMinHeight(Ui.dp(this, 40));
        search.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Ui.dp(this, 40)));
        search.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int a, int b, int c) {
            }

            @Override
            public void onTextChanged(CharSequence s, int a, int b, int c) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                applyFilter(s == null ? "" : s.toString());
            }
        });
        root.addView(search);

        // v660：1602 张按型号名排下来找得眼花，加一排品类 chip（开关/灯/传感器/摄像头…），
        // 品类来自型号库的 category，按图标 id（= 型号）反查；型号库里没有的归「其他」
        root.addView(buildCatRow());

        TextView tip = new TextView(this);
        tip.setText(R.string.hint_icon_pick_note);
        tip.setTextSize(12);
        tip.setTextColor(getColor(R.color.ink_muted));
        tip.setPadding(0, Ui.dp(this, 8), 0, Ui.dp(this, 6));
        root.addView(tip);

        grid = new GridView(this);
        grid.setNumColumns(COLUMNS);
        grid.setHorizontalSpacing(Ui.dp(this, 8));
        grid.setVerticalSpacing(Ui.dp(this, 8));
        grid.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
        grid.setVerticalScrollBarEnabled(false);
        adapter = new IconAdapter();
        grid.setAdapter(adapter);
        grid.setOnItemClickListener((AdapterView<?> parent, View view, int position, long id) -> {
            if (position < 0 || position >= shown.size()) return;
            String model = shown.get(position);
            String saved = IconStore.copyBuiltin(IconPickerActivity.this, model);
            if (saved == null) {
                Toasts.show(IconPickerActivity.this, "图标复制失败（模块资源不可用）");
                return;
            }
            finishWith(saved);
        });
        LinearLayout.LayoutParams gp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        grid.setLayoutParams(gp);
        root.addView(grid);

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(0, Ui.dp(this, 10), 0, 0);

        Button pickAlbum = Ui.pillButton(this, getString(R.string.action_icon_from_album));
        pickAlbum.setOnClickListener(v -> album.launch("image/*"));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, Ui.dp(this, 40), 1f);
        bar.addView(pickAlbum, lp);

        Button reset = Ui.pillButton(this, getString(R.string.action_icon_follow_model));
        reset.setOnClickListener(v -> finishWith(""));
        LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(0, Ui.dp(this, 40), 1f);
        lp2.leftMargin = Ui.dp(this, Ui.SPACE_M);
        bar.addView(reset, lp2);

        root.addView(bar);
        return root;
    }

    /**
     * v660：品类 chip 行。品类与数量都从型号库现算 —— 图标 id 就是型号名，
     * 型号库里查得到就拿它的 category，查不到（自定义图、尚未收录的型号）归「其他」。
     * 超过 12 个品类只列数量最多的 12 个，剩下的一律进「其他」，免得一排几十颗滑不完。
     */
    private View buildCatRow() {
        android.widget.HorizontalScrollView sc = new android.widget.HorizontalScrollView(this);
        sc.setHorizontalScrollBarEnabled(false);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        sc.addView(row, new android.widget.HorizontalScrollView.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, Ui.dp(this, 32)));

        final java.util.LinkedHashMap<String, Integer> counts =
                new java.util.LinkedHashMap<String, Integer>();
        for (String id : IconStore.builtin(this)) {
            String c = categoryOf(id);
            Integer n = counts.get(c);
            counts.put(c, n == null ? 1 : n + 1);
        }
        List<java.util.Map.Entry<String, Integer>> ordered =
                new ArrayList<java.util.Map.Entry<String, Integer>>(counts.entrySet());
        ordered.sort((a, b) -> b.getValue() - a.getValue());

        addCatChip(row, "", "全部 " + IconStore.builtin(this).length);
        int added = 0;
        for (java.util.Map.Entry<String, Integer> e : ordered) {
            if ("其他".equals(e.getKey())) continue;
            if (added >= 12) break;
            addCatChip(row, e.getKey(), e.getKey() + " " + e.getValue());
            added++;
        }
        if (counts.containsKey("其他")) {
            addCatChip(row, "其他", "其他 " + counts.get("其他"));
        }

        countLabel = new TextView(this);
        countLabel.setTextSize(12);
        countLabel.setTextColor(getColor(R.color.ink_muted));
        countLabel.setPadding(Ui.dp(this, 2), Ui.dp(this, 8), 0, Ui.dp(this, 2));
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.addView(sc);
        wrap.addView(countLabel);
        return wrap;
    }

    private void addCatChip(LinearLayout row, final String value, String label) {
        TextView chip = Ui.chip(this, label);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, Ui.dp(this, 32));
        lp.rightMargin = Ui.dp(this, 6);
        chip.setLayoutParams(lp);
        Ui.chipState(chip, value.equals(catFilter));
        chip.setOnClickListener(v -> {
            catFilter = value;
            for (int i = 0; i < catChips.size(); i++) {
                Ui.chipState(catChips.get(i), catValues.get(i).equals(catFilter));
            }
            applyFilter(keyword);
        });
        catChips.add(chip);
        catValues.add(value);
        row.addView(chip);
    }

    /** 图标 id（型号）→ 品类名；查不到归「其他」。结果缓存在 catOfId 里。*/
    private String categoryOf(String id) {
        if (catOfId == null) {
            catOfId = new java.util.HashMap<String, String>();
            com.mijia.devicesim.core.DeviceCatalog cat = null;
            try {
                cat = com.mijia.devicesim.core.DeviceCatalog.cached();
            } catch (Throwable ignore) {
                // 型号库还没加载：全部算「其他」，筛选退化成「全部」，不影响选图
            }
            for (String key : IconStore.builtin(this)) {
                String c = "其他";
                if (cat != null && key != null && !key.startsWith("custom_")) {
                    com.mijia.devicesim.core.DeviceCatalog.Item it = cat.find(key);
                    if (it != null && it.category != null && !it.category.trim().isEmpty()) {
                        c = it.category.trim();
                    }
                }
                catOfId.put(key, c);
            }
        }
        String c = catOfId.get(id);
        return c == null ? "其他" : c;
    }

    private void finishWith(String iconId) {
        Intent data = new Intent().putExtra(EXTRA_PICKED_ICON, iconId == null ? "" : iconId);
        setResult(RESULT_OK, data);
        finish();
    }

    private void applyFilter(String text) {
        keyword = text == null ? "" : text.trim().toLowerCase(java.util.Locale.ROOT);
        String[] all = IconStore.builtin(this);
        shown.clear();
        for (String id : all) {
            if (!catFilter.isEmpty() && !catFilter.equals(categoryOf(id))) continue;
            if (keyword.isEmpty() || id.toLowerCase(java.util.Locale.ROOT).contains(keyword)) {
                shown.add(id);
            }
        }
        if (adapter != null) adapter.notifyDataSetChanged();
        if (countLabel != null) {
            String cat = catFilter.isEmpty() ? "全部" : catFilter;
            countLabel.setText(cat + " · 当前 " + shown.size() + " / " + all.length + " 张"
                    + (keyword.isEmpty() ? "" : "（关键字「" + keyword + "」）"));
        }
        Log.d("图标筛选 " + catFilter + "|" + keyword + " → " + shown.size());
    }

    @Override
    protected void onDestroy() {
        pool.shutdownNow();
        thumbs.evictAll();
        super.onDestroy();
    }

    /** 一格：背景卡片 + 居中缩略图。复用 convertView 时只换图，不重建视图。*/
    private static final class Cell extends FrameLayout {
        final ImageView icon;

        Cell(android.content.Context ctx) {
            super(ctx);
            icon = new ImageView(ctx);
            icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
            int pad = Ui.dp(ctx, 8);
            icon.setPadding(pad, pad, pad, pad);
            icon.setBackgroundResource(R.drawable.bg_glass_card_faint);
            addView(icon, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }
    }

    private final class IconAdapter extends BaseAdapter {

        @Override
        public int getCount() {
            return shown.size();
        }

        @Override
        public Object getItem(int position) {
            return shown.get(position);
        }

        @Override
        public long getItemId(int position) {
            return position;
        }

        @Override
        public View getView(int position, View convertView, ViewGroup parent) {
            Cell cell;
            if (convertView instanceof Cell) {
                cell = (Cell) convertView;
            } else {
                cell = new Cell(IconPickerActivity.this);
            }
            final String id = shown.get(position);
            final ImageView target = cell.icon;
            Bitmap cached = thumbs.get(id);
            if (cached != null) {
                target.setImageBitmap(cached);
                target.setTag(id);
                return cell;
            }
            target.setImageDrawable(null);
            target.setTag(id);
            pool.execute(() -> {
                final Bitmap bmp = IconStore.load(IconPickerActivity.this, id, THUMB_PX);
                if (bmp == null) return;
                thumbs.put(id, bmp);
                runOnUiThread(() -> {
                    if (id.equals(target.getTag())) target.setImageBitmap(bmp);
                });
            });
            return cell;
        }
    }
}

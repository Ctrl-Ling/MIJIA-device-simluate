/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-08 21:10:00 +08:00
 */
package com.mijia.devicesim.ui;

import com.mijia.devicesim.core.Bg;
import com.mijia.devicesim.core.TimeFmt;
import com.mijia.devicesim.core.Toasts;

import android.annotation.SuppressLint;
import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.Menu;
import android.view.MenuItem;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.widget.BaseAdapter;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.PopupWindow;
import android.widget.TextView;

import androidx.activity.result.ActivityResultLauncher;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.mijia.devicesim.R;
import com.mijia.devicesim.core.Consts;
import com.mijia.devicesim.core.CatalogUpdater;
import com.mijia.devicesim.core.ConfigRepository;
import com.mijia.devicesim.core.DeviceCatalog;
import com.mijia.devicesim.core.ModelFavStore;
import com.mijia.devicesim.core.MiotManifest;
import com.mijia.devicesim.core.MiotSpec;
import com.mijia.devicesim.core.SimConfig;
import com.mijia.devicesim.core.SimDevice;
import com.mijia.devicesim.core.SpecFetcher;
import com.mijia.devicesim.core.ConfigChannel;
import com.mijia.devicesim.core.SpecRepository;
import com.mijia.devicesim.databinding.ActivityModelLibraryBinding;
import com.mijia.devicesim.databinding.ItemModelBinding;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 型号库：米家官方分类目录（大类 → 子类 → 型号）+ 已导入 / 内置的 spec，一处看全。
 *
 * <p>目录数据来自米家 APK 自带的 {@code plugin_config_cn-zh_cn}，由
 * {@code tools/gen_catalog.mjs} 压进 {@code assets/catalog/catalog.bin} ——
 * 所以「清洁电器 / 安防」和「洗衣烘干机 / 扫地机器人」这些分组跟米家「手动添加设备」一致，
 * 每行还带官方产品图、中文名和型号。页面上那颗「同步米家目录」会现场再读一遍手机上米家的
 * 同一份资产（不用等模块发版），结果存成快照，下次启动直接读快照。目录读不出来时退回旧的
 * 已知型号清单，不至于空白。
 *
 * <p>两种进入方式：
 * <ul>
 *   <li>普通进入 —— 管理型号库（在线刷新、移除导入的、按型号新建设备）；</li>
 *   <li>选型号模式（{@link #EXTRA_PICK_MODE}）—— 点一行就把 model + 中文名回传给编辑页。</li>
 * <p>v482：从独立 Activity 改成主界面内的一页；挑型号的模态流程仍由
 * {@link ModelLibraryActivity} 这个薄壳承载。继承 {@link android.content.ContextWrapper}
 * 是为了让原代码里的 {@code this}（目录加载、弹窗、Toast、dp）继续当 Context 用，
 * 菜单、ActivityResult 与生命周期由宿主转发。
 */
public class DeviceLibraryPage extends android.content.ContextWrapper {

    /** 挑型号模式下选中一行时回调；普通管理模式为 null。*/
    interface PickCallback {
        void onPicked(String model, String name);
    }

    private final Activity host;
    private final boolean pickMode;
    private final PickCallback pickCallback;
    private final ActivityResultLauncher<String> importFile;
    private final ActivityResultLauncher<String> exportFile;

    /** 汉字 → 拼音首字母（品牌弹窗右侧 A-Z 导览用）；ICU 转一次就缓存，别每行都转。*/
    private static final java.util.Map<Character, String> HAN_INITIAL = new java.util.HashMap<>();

    private ActivityModelLibraryBinding b;
    private DeviceCatalog catalog;
    private final List<DeviceCatalog.Item> shown = new ArrayList<>();
    private final List<String> fallbackModels = new ArrayList<>();
    private Adapter adapter;

    /** 分类 / 子类 / 品牌都是多选：空集合 = 不限，集合内部是「或」。*/
    private final java.util.LinkedHashSet<String> selCats = new java.util.LinkedHashSet<>();
    private final java.util.LinkedHashSet<String> selSubs = new java.util.LinkedHashSet<>();
    private final java.util.LinkedHashSet<String> selBrands = new java.util.LinkedHashSet<>();

    /** v560：浏览范围 0 = 全部，1 = 只看收藏，2 = 按最近使用排序（只当「最近」视图看）。*/
    private int scope = 0;
    /** 收藏/最近的快照：刷新时复用，只有真改过（收藏、清空最近）才重读文件。*/
    private ModelFavStore.Snapshot fav;
    /** 快照是否过期；v561 起不再每次刷新都读两遍 model-fav.json。*/
    private boolean favDirty = true;
    /** 搜索防抖：和首页同一个 150ms 口径，打字时不每键都全量匹配 12,160 条。*/
    private final android.os.Handler searchUi =
            new android.os.Handler(android.os.Looper.getMainLooper());
    private final Runnable searchApply = this::refresh;

    /** 排序字段：1 = 名称，2 = 上市时间；默认就是上市时间。*/
    private int sortField = 2;
    /** 当前字段是否倒序：默认时间倒序（新机在前），点同一个按钮再切一次就翻。*/
    private boolean sortDesc = true;
    /** 同步/恢复正在后台跑：两个按钮都先锁住，别点两下同时解 17MB。*/
    private boolean syncing = false;
    /**
     * v650：品牌 / 类型 / 子类那颗按钮上一次用的维度（0 品牌 / 1 类型 / 2 子类），
     * 只用来在展开的小卡里给当前这一行上主色加粗，按钮正文仍是三词全称。
     */
    private int filterDim = 0;
    /** 筛选面板是否展开；进页面默认展开，向下滑列表时自动收起，点摘要重新展开。*/
    private boolean filterExpanded = true;
    /** 面板收/放的过渡动画；正在跑时再次触发会先取消旧的。*/
    private ValueAnimator filterAnim;
    private static final long FILTER_ANIM_MS = 220;

    /** 品牌名按中文拼音比：排序和 chip 顺序都用它。*/
    private final java.text.Collator coll = java.text.Collator.getInstance(Locale.CHINA);

    DeviceLibraryPage(Activity host, boolean pickMode,
                      ActivityResultLauncher<String> importFile,
                      ActivityResultLauncher<String> exportFile,
                      PickCallback pickCallback) {
        super(host);
        this.host = host;
        this.pickMode = pickMode;
        this.importFile = importFile;
        this.exportFile = exportFile;
        this.pickCallback = pickCallback;
    }

    /**
     * 建页面视图；只在第一次切到本页时调用一次，之后复用。
     * 浮条与左右滑动由主界面统一负责，这里只出内容。
     */
    View create(Bundle savedInstanceState) {
        UiBackend.ensure(host);
        b = ActivityModelLibraryBinding.inflate(getLayoutInflater());
        // 最后几行能滚到浮条上方；浮条下滑隐藏时也不会把内容截在半空
        float density = getResources().getDisplayMetrics().density;
        b.modelList.setClipToPadding(false);
        b.modelList.setPadding(b.modelList.getPaddingLeft(), b.modelList.getPaddingTop(),
                b.modelList.getPaddingRight(), Math.round(80 * density));
        adapter = new Adapter();
        b.modelList.setLayoutManager(new LinearLayoutManager(this));
        b.modelList.setAdapter(adapter);
        // 进页面先别弹输入法：搜索框自动获焦会把半屏列表挡住
        b.getRoot().requestFocus();

        b.inputModelQuery.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int s0, int i1, int i2) {
            }

            @Override
            public void onTextChanged(CharSequence s, int s0, int i1, int i2) {
            }

            @Override
            public void afterTextChanged(Editable e) {
                // v561：150ms 内的连续输入合成一次刷新（首页也是这个口径）
                searchUi.removeCallbacks(searchApply);
                searchUi.postDelayed(searchApply, 150L);
            }
        });

        // v647：品牌/类型/子类 三颗并成一颗 —— 点开先选维度，再进对应的多选弹窗
        b.btnFilterCycle.setOnClickListener(v -> showDimensionChooser());
        b.btnSearchOnline.setOnClickListener(v -> searchOnline());
        b.btnSortName.setOnClickListener(v -> setSortField(1));
        b.btnSortTime.setOnClickListener(v -> setSortField(2));
        updateSortButtons();

        // v647：全部/收藏/最近 三颗并成一颗，点一下顺序换档：全部 → 收藏 → 最近 → 全部
        b.btnScopeCycle.setOnClickListener(v -> setScope((scope + 1) % 3));
        paintScopeButton();

        // 筛选面板默认展开；向下浏览列表时收起，只留一行属性摘要，点摘要再展开
        b.filterSummary.setOnClickListener(v -> setFilterExpanded(true));
        b.modelList.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrolled(@NonNull RecyclerView rv, int dx, int dy) {
                // 只认真正的向上滚动：列表已经在顶、或者面板正在做收放动画时，
                // 这个 dy>0 是回弹/布局变化带出来的，跟着收会让展开动画和收起互相打架（界面抽搐）。
                if (dy > 0 && filterExpanded && filterAnim == null && rv.canScrollVertically(-1)) {
                    setFilterExpanded(false);
                }
            }
        });

        // 已经滑到最顶、还继续往下拽：列表没得滚了，这个手势就当「拉出筛选面板」。
        // 动作放在松手时做，拖动过程中不去改列表高度，避免和顶部的回弹拉伸抢布局（界面抽搐）。
        // 监听只观察不拦截（返回 false），列表原有的回弹/点击/长按都不受影响。
        final int touchSlop = ViewConfiguration.get(this).getScaledTouchSlop();
        b.modelList.addOnItemTouchListener(new RecyclerView.SimpleOnItemTouchListener() {
            /** 到达顶部那一刻的指位：从这之后继续往下拽超过 slop 才算「拉出」。*/
            private float topY;
            /** 本次手势里列表是否已经到顶（按下时就在顶部也算）。*/
            private boolean reachedTop;
            /** 本次手势有没有在到顶之后继续往下拽过。*/
            private boolean pulledAtTop;

            @Override
            public boolean onInterceptTouchEvent(@NonNull RecyclerView rv, @NonNull MotionEvent e) {
                track(rv, e);
                return false;
            }

            @Override
            public void onTouchEvent(@NonNull RecyclerView rv, @NonNull MotionEvent e) {
                track(rv, e);
            }

            private void track(RecyclerView rv, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        // 用屏幕坐标：筛选块收起时列表整体会上移，用视图内坐标会把
                        // 「列表往上移」误算成「手指往下拽」，松手后又把面板弹回来。
                        topY = e.getRawY();
                        reachedTop = !rv.canScrollVertically(-1);
                        pulledAtTop = false;
                        break;
                    case MotionEvent.ACTION_MOVE:
                        if (!reachedTop && !rv.canScrollVertically(-1)) {
                            reachedTop = true;
                            topY = e.getRawY();
                        }
                        if (!filterExpanded && reachedTop && e.getRawY() - topY > touchSlop) {
                            pulledAtTop = true;
                        }
                        break;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        // 松手那一刻列表还得在顶部，才说明这一下是「拉出」而不是顺手滑下去了
                        if (pulledAtTop && !filterExpanded && !rv.canScrollVertically(-1)) {
                            setFilterExpanded(true);
                        }
                        pulledAtTop = false;
                        break;
                }
            }
        });

        loadCatalog();
        return b.getRoot();
    }

    /** 给主界面挂滚动收放用；页面还没建好时为 null。*/
    RecyclerView list() {
        return b == null ? null : b.modelList;
    }

    /* ---------- 型号库自己的菜单（宿主只在型号库 tab 转发过来） ---------- */

    /** 同步目录 / 恢复内置 / 导入 spec / 导出型号库都收在这里，界面把高度留给列表。*/
    boolean onCreateOptionsMenu(Menu menu) {
        host.getMenuInflater().inflate(R.menu.menu_model_library, menu);
        return true;
    }

    /** 同步跑着的时候两项目录操作先置灰，别同时解两遍 17MB。*/
    boolean onPrepareOptionsMenu(Menu menu) {
        setMenuEnabled(menu, R.id.action_sync_mijia, !syncing);
        setMenuEnabled(menu, R.id.action_restore_builtin, !syncing);
        setMenuEnabled(menu, R.id.action_update_catalog, !syncing);
        setMenuEnabled(menu, R.id.action_fill_used_specs, !syncing);
        MenuItem onStart = menu.findItem(R.id.action_check_on_start);
        if (onStart != null) onStart.setChecked(CatalogUpdater.checkOnStart(this));
        return true;
    }

    private static void setMenuEnabled(Menu menu, int id, boolean enabled) {
        MenuItem item = menu.findItem(id);
        if (item != null) item.setEnabled(enabled);
    }

    boolean onOptionsItemSelected(@NonNull MenuItem item) {
        int id = item.getItemId();
        if (id == R.id.action_sync_mijia) {
            syncCatalog();
            return true;
        }
        if (id == R.id.action_update_catalog) {
            updateCatalogFromRepo();
            return true;
        }
        if (id == R.id.action_check_on_start) {
            boolean on = !CatalogUpdater.checkOnStart(this);
            CatalogUpdater.setCheckOnStart(this, on);
            item.setChecked(on);
            Toasts.show(this, on ? "已开启：启动时只比时间戳，不自动下载" : "已关闭启动时检查");
            return true;
        }
        if (id == R.id.action_catalog_source) {
            showSourceDialog();
            return true;
        }
        if (id == R.id.action_restore_builtin) {
            restoreCatalog();
            return true;
        }
        if (id == R.id.action_clear_recent) {
            if (ModelFavStore.recentCount(this) == 0) {
                Toasts.show(this, R.string.msg_scope_recent_empty);
            } else {
                Ui.confirm(host, getString(R.string.action_clear_recent),
                        getString(R.string.msg_recent_clear_confirm, ModelFavStore.recentCount(this)),
                        getString(R.string.action_clear), () -> {
                            ModelFavStore.clearRecents(this);
                            refreshScopeCount();
                            Toasts.show(this, R.string.msg_recent_cleared);
                        });
            }
            return true;
        }
        if (id == R.id.action_fill_used_specs) {
            fillUsedSpecs();
            return true;
        }
        if (id == R.id.action_import_spec_file) {
            importFile.launch("application/json");
            return true;
        }
        if (id == R.id.action_export_specs) {
            exportFile.launch("mijia-devicesim-specs-" + UiBackend.stamp() + ".json");
            return true;
        }
        return false;
    }

    /* ---------- 宿主转发用的小垫片：页面不是 Activity，这些方法统一转给宿主 ---------- */

    private LayoutInflater getLayoutInflater() {
        return LayoutInflater.from(host);
    }

    private void runOnUiThread(Runnable r) {
        host.runOnUiThread(r);
    }

    private void invalidateOptionsMenu() {
        host.invalidateOptionsMenu();
    }

    private boolean isFinishing() {
        return host.isFinishing();
    }

    private boolean isDestroyed() {
        return host.isDestroyed();
    }

    /* ---------- 目录装载 ---------- */

    private void loadCatalog() {
        DeviceCatalog ready = DeviceCatalog.cached();
        if (ready != null) {
            onCatalogReady(ready);
            return;
        }
        b.libraryHint.setText(R.string.msg_catalog_loading);
        Bg.io("catalog-loader", () -> {
            DeviceCatalog loaded = null;
            String error = null;
            try {
                loaded = DeviceCatalog.load(this);
            } catch (Throwable t) {
                error = t.getClass().getSimpleName() + ": " + t.getMessage();
            }
            final DeviceCatalog ok = loaded;
            final String err = error;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                if (ok != null) {
                    onCatalogReady(ok);
                } else {
                    loadFallback(err == null ? "" : err);
                }
            });
        });
    }

    private void onCatalogReady(DeviceCatalog ready) {
        catalog = ready;
        buildFilterBar();
        buildBrandFilter();
        refresh();
    }

    /* ---------- 同步米家目录 ---------- */

    /**
     * 现场读手机上米家 APK 自带的 {@code device_config/plugin_config_cn-zh_cn}，
     * 解完写一份快照到模块私有目录 —— 以后米家升级不用等模块发版。
     * 17MB 的 JSON 走流式解析，扔后台线程，界面先给提示。
     */
    private void syncCatalog() {
        if (syncing) return;
        syncing = true;
        invalidateOptionsMenu();
        b.libraryHint.setText(R.string.msg_catalog_syncing);
        Bg.io("catalog-sync", () -> {
            DeviceCatalog.SyncResult r = null;
            String error = null;
            try {
                r = DeviceCatalog.syncFromMijia(this);
            } catch (Throwable t) {
                error = t.getClass().getSimpleName() + ": " + t.getMessage();
            }
            final DeviceCatalog.SyncResult ok = r;
            final String err = error;
            runOnUiThread(() -> {
                syncing = false;
                if (isFinishing() || isDestroyed()) return;
                invalidateOptionsMenu();
                if (ok == null) {
                    b.libraryHint.setText(getString(R.string.msg_catalog_sync_failed, err == null ? "" : err));
                    return;
                }
                // 换了整份目录，旧的分类/品牌可能整个消失，筛选先清空
                selCats.clear();
                selSubs.clear();
                selBrands.clear();
                CatalogUpdater.setLastOrigin(this, "米家同步");
                onCatalogReady(ok.catalog);
                Toasts.show(this, getString(R.string.msg_catalog_synced, ok.models, ok.mijiaVersion));
            });
        });
    }

    /**
     * 更新源不是人人都用我这个 fork：换成自己的镜像、或内网缓存地址时不该要求重编 APK。
     * 这里弹一个输入框，地址存 SharedPreferences，清空即回默认。
     */
    private void showSourceDialog() {
        String cur = CatalogUpdater.sourceUrl(this);
        final EditText et = new UiInput(this);
        et.setText(CatalogUpdater.isDefaultSource(this) ? "" : cur);
        et.setHint(CatalogUpdater.DEFAULT_URL);
        et.setSingleLine(false);
        et.setMinLines(2);
        Ui.textSize(et, 13f);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) (16 * getResources().getDisplayMetrics().density);
        box.setPadding(pad, pad / 2, pad, 0);
        box.addView(et, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        TextView tip = new TextView(this);
        Ui.textSize(tip, 12f);
        tip.setText("留空 = 用默认源。\n默认：" + CatalogUpdater.DEFAULT_URL
                + "\n要能直接下到 gzip 压缩的 catalog.bin（raw 链接可用）。");
        tip.setPadding(0, pad / 2, 0, 0);
        box.addView(tip);

        new androidx.appcompat.app.AlertDialog.Builder(this)
                .setTitle("型号库更新源")
                .setView(box)
                .setPositiveButton("检查并更新", (d, w) -> {
                    final String url = et.getText().toString().trim();
                    final boolean toDefault = url.isEmpty();
                    try {
                        // 先只验格式，地址不合法就别白跑一次网络
                        if (!toDefault) CatalogUpdater.setSourceUrl(this, url);
                    } catch (Throwable t) {
                        Toasts.show(this, "地址不对：" + t.getMessage());
                        return;
                    }
                    final String target = toDefault
                            ? CatalogUpdater.DEFAULT_URL : CatalogUpdater.sourceUrl(this);
                    Toasts.show(this, "正在检查这个地址…");
                    Bg.io("catalog-probe", () -> {
                        CatalogUpdater.Result pr = CatalogUpdater.probe(this, target);
                        runOnUiThread(() -> {
                            if (isFinishing() || isDestroyed()) return;
                            if (pr.ok) {
                                Toasts.show(this, pr.message);
                                updateCatalogFromRepo();
                            } else {
                                // 不通也给个选择：源可能是内网、要走代理，或临时挂了
                                new androidx.appcompat.app.AlertDialog.Builder(this)
                                        .setTitle("这个地址取不到型号库")
                                        .setMessage(pr.message + "\n\n可以稍后再更新；"
                                                + "要继续用这个源，点「仍然保存」。")
                                        .setPositiveButton("仍然保存", (d2, w2) -> {
                                            try {
                                                CatalogUpdater.setSourceUrl(this,
                                                        toDefault ? "" : url);
                                                Toasts.show(this, "已保存，稍后再点「从仓库更新型号库」");
                                            } catch (Throwable ignored) {
                                            }
                                        })
                                        .setNegativeButton("换回原设置", (d2, w2) -> {
                                            // 上面已写入，这里回滚成原来的地址
                                            try {
                                                CatalogUpdater.setSourceUrl(this,
                                                        cur);
                                            } catch (Throwable ignored) {
                                            }
                                        })
                                        .show();
                            }
                        });
                    });
                })
                .setNeutralButton("只用默认源", (d, w) -> {
                    try {
                        CatalogUpdater.setSourceUrl(this, "");
                    } catch (Throwable ignored) {
                    }
                    Toasts.show(this, "已恢复默认更新源");
                })
                .setNegativeButton(Ui.cancelText(this), null)
                .show();
    }

    /**
     * 从仓库拉最新目录。机内始终保留 APK 内置那份兜底，所以离线、下载失败、
     * 远端文件损坏都只是这次更新失败，型号库照旧可用。
     */
    private void updateCatalogFromRepo() {
        if (syncing) return;
        syncing = true;
        invalidateOptionsMenu();
        b.libraryHint.setText("正在从仓库检查型号库…");
        Bg.io("catalog-update", () -> {
            CatalogUpdater.Result r = CatalogUpdater.update(this);
            if (r.ok) CatalogUpdater.setLastOrigin(this, "仓库");
            runOnUiThread(() -> {
                syncing = false;
                if (isFinishing() || isDestroyed()) return;
                invalidateOptionsMenu();
                b.libraryHint.setText(r.message);
                if (!r.ok || r.catalog == null) {
                    Toasts.show(this, r.message);
                    return;
                }
                selCats.clear();
                selSubs.clear();
                selBrands.clear();
                onCatalogReady(r.catalog);
                Toasts.show(this, r.message);
            });
        });
    }

    /** 删掉同步快照，回到 APK 里打包的那份（发版时由 tools/gen_catalog.mjs 生成）。*/
    private void restoreCatalog() {
        if (syncing) return;
        if (!DeviceCatalog.hasSyncedCache(this)) {
            Toasts.show(this, R.string.msg_catalog_builtin_already);
            return;
        }
        syncing = true;
        invalidateOptionsMenu();
        b.libraryHint.setText(R.string.msg_catalog_loading);
        Bg.io("catalog-restore", () -> {
            DeviceCatalog built = null;
            String error = null;
            try {
                built = DeviceCatalog.reloadBuiltin(this);
            } catch (Throwable t) {
                error = t.getClass().getSimpleName() + ": " + t.getMessage();
            }
            final DeviceCatalog ok = built;
            final String err = error;
            runOnUiThread(() -> {
                syncing = false;
                if (isFinishing() || isDestroyed()) return;
                invalidateOptionsMenu();
                if (ok == null) {
                    b.libraryHint.setText(getString(R.string.msg_catalog_failed, err == null ? "" : err));
                    return;
                }
                selCats.clear();
                selSubs.clear();
                selBrands.clear();
                CatalogUpdater.setLastOrigin(this, "内置");
                onCatalogReady(ok);
                Toasts.show(this, R.string.msg_catalog_restored);
            });
        });
    }

    /** 目录资源坏了/丢了：退回旧的「已知型号」清单，至少还能按型号挑。*/
    private void loadFallback(String error) {
        catalog = null;
        buildFilterBar();
        buildBrandFilter();
        fallbackModels.clear();
        fallbackModels.addAll(SpecRepository.knownModels(this));
        java.util.Collections.sort(fallbackModels);
        b.libraryHint.setText(getString(R.string.msg_catalog_failed, error));
        refresh();
    }

    /* ---------- 筛选 ---------- */

    private void refresh() {
        String q = b.inputModelQuery.getText() == null ? "" : b.inputModelQuery.getText().toString().trim();
        shown.clear();

        if (catalog != null) {
            // 搜索词和筛选条件是「且」：有词就在筛选后的范围里搜，没词就纯筛选
            if (!q.isEmpty()) {
                shown.addAll(catalog.search(q, 300, selCats, selSubs, selBrands));
            } else {
                shown.addAll(catalog.of(selCats, selSubs, selBrands));
            }
        } else {
            String needle = DeviceCatalog.normalize(q);
            for (String m : fallbackModels) {
                if (needle.isEmpty() || DeviceCatalog.normalize(m).contains(needle)) {
                    shown.add(new DeviceCatalog.Item(m, "", "", "", 0, "", ""));
                }
            }
        }

        if (fav == null || favDirty) {
            fav = ModelFavStore.Snapshot.of(this);
            favDirty = false;
        }
        if (scope == 1) {
            // 收藏视图：只留收藏里的，顺序仍走当前排序（收藏本身没有「先后」的含义）
            List<DeviceCatalog.Item> keep = new ArrayList<>();
            for (DeviceCatalog.Item it : shown) if (fav.fav.contains(it.model)) keep.add(it);
            shown.clear();
            shown.addAll(keep);
        } else if (scope == 2) {
            // 最近视图：先滤掉没碰过的，再按「新的在前」排——这时的顺序就是时间，不再套排序字段
            List<DeviceCatalog.Item> keep = new ArrayList<>();
            for (DeviceCatalog.Item it : shown) if (fav.recentRank(it.model) != Integer.MAX_VALUE) keep.add(it);
            shown.clear();
            shown.addAll(keep);
            shown.sort((x, y) -> Integer.compare(fav.recentRank(x.model), fav.recentRank(y.model)));
        }
        if (scope != 2) applySort();
        adapter.notifyDataSetChanged();
        updateHint(q);
        updateFilterSummary();
        paintScopeButton();
    }

    /* ---------- 排序 ---------- */

    /** 切浏览范围：同一档再点一次不回「全部」，避免点了没反应——要回全部点左边那颗。*/
    private void setScope(int next) {
        if (scope == next) return;
        scope = next;
        refresh();
    }

    /**
     * 范围那颗药丸（v647）：文案固定「全部 / 收藏 / 最近」，当前那一档用 accent + 粗体，
     * 其余 ink 常规 —— 一颗按钮说清「有哪几档、现在在哪一档」，且宽度不随档位跳动。
     *
     * <p>v639 的三种字色约定没变：未选中 ink、生效 accent；收藏/最近的条数不再写进按钮
     * （写字宽会跟着条数抖），空态与提示行里已有说明。
     */
    private void paintScopeButton() {
        if (b == null) return;
        String whole = getString(R.string.scope_cycle_label);   // 全部 / 收藏 / 最近
        String[] parts = {getString(R.string.scope_all),
                getString(R.string.scope_fav),
                getString(R.string.scope_recent)};
        android.text.SpannableStringBuilder sb = new android.text.SpannableStringBuilder(whole);
        int at = 0;
        for (int i = 0; i < parts.length; i++) {
            int from = whole.indexOf(parts[i], at);
            if (from < 0) continue;
            int to = from + parts[i].length();
            at = to;
            boolean on = scope == i;
            sb.setSpan(new android.text.style.ForegroundColorSpan(
                            on ? Ui.accent(this) : Ui.ink(this)),
                    from, to, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            if (on) {
                sb.setSpan(new android.text.style.StyleSpan(android.graphics.Typeface.BOLD),
                        from, to, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
        }
        b.btnScopeCycle.setText(sb);
    }

    /** 点同一个按钮再点一次就是正↔倒；换字段从正序开始（默认那档是时间倒序）。*/
    private void setSortField(int field) {
        if (sortField == field) {
            sortDesc = !sortDesc;
        } else {
            sortField = field;
            sortDesc = false;
        }
        updateSortButtons();
        refresh();
    }

    /** 字眼只写字段名，方向交给右边固定 12dp 的三态双三角；默认档是时间倒序，开局就亮下三角。*/
    private void updateSortButtons() {
        b.btnSortName.setText(R.string.sort_name);
        b.btnSortTime.setText(R.string.sort_time);
        setSortIcon(b.btnSortName, sortField == 1);
        setSortIcon(b.btnSortTime, sortField == 2);
    }

    /** 参与排序的那颗：正序亮上三角、倒序亮下三角；没参与的上下都淡，按钮宽度不变。*/
    private void setSortIcon(TextView v, boolean active) {
        int icon = !active ? R.drawable.ic_sort_idle
                : (sortDesc ? R.drawable.ic_sort_desc : R.drawable.ic_sort_asc);
        v.setCompoundDrawablesWithIntrinsicBounds(0, 0, icon, 0);
        // v639：排序两颗也进了同一套药丸，字色跟着「是否生效」走，不再是一屏一个样
        paintFilterState(v, active);
    }

    /** 全页药丸统一的两种态：没筛东西 = ink，筛了/生效 = accent。*/
    private void paintFilterState(android.widget.TextView v, boolean on) {
        if (v == null) return;
        v.setTextColor(on ? Ui.accent(this) : Ui.ink(this));
    }

    private String titleOf(DeviceCatalog.Item it) {
        return it.name.isEmpty() ? it.model : it.name;
    }

    /** 没给上市时间的永远排最后，别让它跑到「最老」那一头。*/
    private static int compareTime(DeviceCatalog.Item a, DeviceCatalog.Item b) {
        long x = a.releasedAt;
        long y = b.releasedAt;
        if (x == y) return 0;
        if (x == 0) return 1;
        if (y == 0) return -1;
        return Long.compare(x, y);
    }

    /** 倒序时「没时间」的照样压到最后：先比有没有时间，再比时间本身。*/
    private static int compareTimeDesc(DeviceCatalog.Item a, DeviceCatalog.Item b) {
        boolean x = a.releasedAt > 0;
        boolean y = b.releasedAt > 0;
        if (x != y) return x ? -1 : 1;
        if (!x) return 0;
        return Long.compare(b.releasedAt, a.releasedAt);
    }

    private void applySort() {
        if (sortField == 1) {
            shown.sort((x, y) -> sortDesc
                    ? coll.compare(titleOf(y), titleOf(x))
                    : coll.compare(titleOf(x), titleOf(y)));
        } else {
            shown.sort(sortDesc
                    ? DeviceLibraryPage::compareTimeDesc
                    : DeviceLibraryPage::compareTime);
        }
    }

    private void updateHint(String q) {
        if (catalog == null) return;   // 退回清单时 hint 写的是失败原因，不要覆盖
        if (shown.isEmpty() && q.isEmpty() && scope == 1) {
            b.libraryHint.setText(R.string.msg_scope_fav_empty);
            return;
        }
        if (shown.isEmpty() && q.isEmpty() && scope == 2) {
            b.libraryHint.setText(R.string.msg_scope_recent_empty);
            return;
        }
        if (!q.isEmpty()) {
            // 搜索和筛选是叠加的：有筛选就把范围一同写出来，别让人以为是全库搜的
            String scope = scopeSummary();
            if (shown.isEmpty()) {
                b.libraryHint.setText(scope.isEmpty()
                        ? getString(R.string.msg_catalog_search_empty, q)
                        : getString(R.string.msg_catalog_search_empty_scoped, scope, q));
                return;
            }
            b.libraryHint.setText(scope.isEmpty()
                    ? getString(R.string.msg_catalog_search, shown.size())
                    : getString(R.string.msg_catalog_search_scoped, scope, shown.size()));
            return;
        }
        if (!selBrands.isEmpty() && selCats.isEmpty() && selSubs.isEmpty()) {
            b.libraryHint.setText(getString(R.string.msg_catalog_brand,
                    joinNames(selBrands, 3), shown.size()));
            return;
        }
        String scope = scopeSummary();
        if (!scope.isEmpty()) {
            b.libraryHint.setText(getString(R.string.msg_catalog_filter, scope, shown.size()));
            return;
        }
        String date = TimeFmt.date(catalog.stamp() * 1000L);
        b.libraryHint.setText(getString(R.string.msg_catalog_ready, catalog.size(), date,
                CatalogUpdater.lastOrigin(this)));
    }

    /* ---------- 分类 / 品牌筛选 ---------- */

    /**
     * 维度那颗药丸（v647）：文案固定「品牌 / 类型 / 子类」，选过东西就在末尾挂总数，
     * 有筛选时转 accent，一眼能看出「这页被筛过」。
     *
     * <p>三个维度都能点：全部类型时也能进子类（看的是全量子类），与 v560 起的老口径一致。
     */
    private void buildFilterBar() {
        if (b == null) return;
        boolean ready = catalog != null;
        b.btnFilterCycle.setEnabled(ready);
        int n = selCats.size() + selSubs.size() + selBrands.size();
        b.btnFilterCycle.setText(n == 0 ? getString(R.string.filter_dimension_label)
                : getString(R.string.filter_dimension_count, n));
        paintFilterState(b.btnFilterCycle, ready && n > 0);
    }

    /**
     * 点维度药丸先问「筛哪一类」，每项后面挂着该维度当前的选中摘要，
     * 选完再进对应的多选弹窗 —— 三层筛选不再各占一行。
     */
    /**
     * v650：维度选择不再是系统列表弹窗，而是贴在按钮正下方的三行小卡（品牌 / 类型 / 子类）。
     * 卡片宽度跟按钮一致、行高 40dp、当前维度上主色加粗；点行先收起卡片再进对应多选弹窗。
     */
    private void showDimensionChooser() {
        if (catalog == null) return;
        View card = LayoutInflater.from(this).inflate(R.layout.popup_dimension_menu, null);
        int[] rows = {R.id.dim_row_brand, R.id.dim_row_cat, R.id.dim_row_sub};
        PopupWindow popup = new PopupWindow(card, b.btnFilterCycle.getWidth(),
                ViewGroup.LayoutParams.WRAP_CONTENT, true);
        popup.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        popup.setOutsideTouchable(true);
        popup.setElevation(Ui.dp(this, 8));
        for (int i = 0; i < rows.length; i++) {
            TextView row = card.findViewById(rows[i]);
            boolean current = (i == filterDim);
            row.setTextColor(getColor(current ? R.color.accent_deep : R.color.ink));
            row.setTypeface(null, current ? android.graphics.Typeface.BOLD
                    : android.graphics.Typeface.NORMAL);
            final int which = i;
            row.setOnClickListener(v -> {
                popup.dismiss();
                filterDim = which;
                buildFilterBar();
                if (which == 0) showBrandPicker();
                else if (which == 1) pickCategory();
                else pickSubcategory();
            });
        }
        popup.showAsDropDown(b.btnFilterCycle, 0, Ui.dp(this, 6));
    }

    /** 当前大类范围里出现过的子类 → 型号数；没选大类时就是全部子类。*/
    private java.util.Map<String, Integer> availableSubs() {
        java.util.Map<String, Integer> counts = new java.util.HashMap<>();
        if (catalog == null) return counts;
        for (DeviceCatalog.Cat c : catalog.cats()) {
            if (!selCats.isEmpty() && !selCats.contains(c.name)) continue;
            for (DeviceCatalog.Sub s : c.subs) counts.merge(s.name, s.items.size(), Integer::sum);
        }
        List<String> names = new ArrayList<>(counts.keySet());
        names.sort(coll);
        java.util.Map<String, Integer> out = new java.util.LinkedHashMap<>();
        for (String n : names) out.put(n, counts.get(n));
        return out;
    }

    private void pickCategory() {
        if (catalog == null) return;
        java.util.Map<String, Integer> counts = new java.util.LinkedHashMap<>();
        for (DeviceCatalog.Cat c : catalog.cats()) counts.put(c.name, c.count);
        showCheckPicker(R.string.title_pick_cat, R.string.hint_cat_search, counts, selCats, picked -> {
            selCats.clear();
            selCats.addAll(picked);
            // 换了大类，已经不在新范围里的子类自动出局
            selSubs.retainAll(availableSubs().keySet());
            afterFilterChange();
        });
    }

    private void pickSubcategory() {
        if (catalog == null) return;
        showCheckPicker(R.string.title_pick_sub, R.string.hint_sub_search, availableSubs(), selSubs, picked -> {
            selSubs.clear();
            selSubs.addAll(picked);
            afterFilterChange();
        });
    }

    /** 任意一级筛选变了：按钮文案、品牌候选、列表结果一起刷新。*/
    private void afterFilterChange() {
        buildFilterBar();
        buildBrandFilter();
        refresh();
    }

    /** 展开 / 收起筛选面板：高度和透明度一起过渡，收起后只留一行属性摘要。*/
    private void setFilterExpanded(boolean expanded) {
        if (filterExpanded == expanded) return;
        filterExpanded = expanded;
        if (!expanded) updateFilterSummary();
        animateFilter(expanded);
    }

    /**
     * 面板和摘要做交叉过渡：一边长高一边缩短，两块的总高度连续变化，
     * 下方列表不会先跳一下再滑。expand = true 表示「摘要退场、面板长出来」。
     */
    private void animateFilter(final boolean expand) {
        final View panel = b.filterPanel;
        final View summary = b.filterSummary;

        // 先放掉旧动画：取消回调里 filterAnim 已经换人，不会误收尾
        if (filterAnim != null) {
            ValueAnimator old = filterAnim;
            filterAnim = null;
            old.cancel();
        }

        int panelFrom;
        int summaryFrom;
        if (expand) {
            panelFrom = 0;
            summaryFrom = summary.getHeight();
            // 先把面板按 0 高摆出来，避免动画前闪一帧全高
            panel.getLayoutParams().height = 0;
            panel.setVisibility(View.VISIBLE);
        } else {
            panelFrom = panel.getHeight();
            summaryFrom = 0;
            // 摘要同样按 0 高现身，跟着动画一起长出来
            summary.getLayoutParams().height = 0;
            summary.setVisibility(View.VISIBLE);
        }

        final int panelTo = expand ? measureHeight(panel) : 0;
        final int summaryTo = expand ? 0 : measureHeight(summary);

        panel.setAlpha(expand ? 0f : 1f);
        summary.setAlpha(expand ? 1f : 0f);

        filterAnim = ValueAnimator.ofFloat(0f, 1f);
        filterAnim.setDuration(FILTER_ANIM_MS);
        filterAnim.setInterpolator(new DecelerateInterpolator());
        filterAnim.addUpdateListener(a -> {
            float f = (float) a.getAnimatedValue();
            setAnimHeight(panel, panelFrom + (panelTo - panelFrom) * f);
            setAnimHeight(summary, summaryFrom + (summaryTo - summaryFrom) * f);
            panel.setAlpha(expand ? f : 1f - f);
            summary.setAlpha(expand ? 1f - f : f);
        });
        filterAnim.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator a) {
                if (filterAnim != a) return;
                filterAnim = null;
                panel.getLayoutParams().height = ViewGroup.LayoutParams.WRAP_CONTENT;
                summary.getLayoutParams().height = ViewGroup.LayoutParams.WRAP_CONTENT;
                panel.setAlpha(1f);
                summary.setAlpha(1f);
                panel.setVisibility(expand ? View.VISIBLE : View.GONE);
                summary.setVisibility(expand ? View.GONE : View.VISIBLE);
                panel.requestLayout();
                summary.requestLayout();
            }
        });
        filterAnim.start();
    }

    /** 动画里直接改 layoutParams 高度，浮点截成整像素。*/
    private void setAnimHeight(View v, float px) {
        v.getLayoutParams().height = Math.max(0, Math.round(px));
        v.requestLayout();
    }

    /** 按父容器可用宽度量 view 的自然高度；GONE 状态下 getHeight() 是 0，只能现量。*/
    private int measureHeight(View v) {
        View parent = (View) v.getParent();
        ViewGroup.MarginLayoutParams lp = (ViewGroup.MarginLayoutParams) v.getLayoutParams();
        int avail = parent.getWidth() - parent.getPaddingLeft() - parent.getPaddingRight()
                - lp.leftMargin - lp.rightMargin;
        v.measure(View.MeasureSpec.makeMeasureSpec(Math.max(0, avail), View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
        return v.getMeasuredHeight();
    }

    /** 摘要行把当前筛选和排序压成一句，收起来也一眼知道自己在看什么范围。*/
    private void updateFilterSummary() {
        if (b == null || catalog == null) return;
        StringBuilder sb = new StringBuilder();
        sb.append(selCats.isEmpty() ? getString(R.string.filter_all_cats) : joinNames(selCats, 2));
        if (!selSubs.isEmpty()) sb.append(" / ").append(joinNames(selSubs, 2));
        sb.append(" · ")
                .append(selBrands.isEmpty() ? getString(R.string.filter_all_brands) : joinNames(selBrands, 2))
                .append(" · ").append(shown.size()).append(" 个 · ")
                .append(sortField == 1 ? getString(R.string.sort_name) : getString(R.string.sort_time))
                .append(getString(sortDesc ? R.string.sort_desc_word : R.string.sort_asc_word));
        b.filterSummaryText.setText(sb.toString());
    }

    /**
     * 品牌筛选收成一颗下拉按钮：当前筛了谁写在按钮上，点开就是全量多选弹窗。
     * 全部大类下有 1708 个品牌，做成 chip 根本摆不下，弹窗里勾完点确定一次生效。
     */
    private void buildBrandFilter() {
        if (b == null) return;
        if (catalog == null) {
            buildFilterBar();
            return;
        }
        java.util.Map<String, Integer> brands = catalog.brands(selCats, selSubs);
        selBrands.retainAll(brands.keySet());   // 换了分类，已经不存在的品牌自动出局
        buildFilterBar();
    }

    /** 按钮上只摆前两个名字，再多写成「等 N 个」，别把按钮撑成两行。*/
    private String brandSummary() {
        return joinNames(selBrands, 2);
    }

    /** 多选集合拼成一行摘要：前 max 个用顿号连，超出的写「等 N 个」。*/
    private static String joinNames(java.util.Collection<String> names, int max) {
        StringBuilder sb = new StringBuilder();
        int i = 0;
        for (String s : names) {
            if (i == max) {
                sb.append(" 等 ").append(names.size()).append(" 个");
                break;
            }
            if (i > 0) sb.append("、");
            sb.append(s);
            i++;
        }
        return sb.toString();
    }

    /** 提示条上的筛选范围：大类 / 子类 / 品牌，都用摘要写法；一个都没选返回空串。*/
    private String scopeSummary() {
        StringBuilder sb = new StringBuilder();
        if (!selCats.isEmpty()) sb.append(joinNames(selCats, 3));
        if (!selSubs.isEmpty()) {
            if (sb.length() > 0) sb.append(" / ");
            sb.append(joinNames(selSubs, 3));
        }
        if (!selBrands.isEmpty()) {
            if (sb.length() > 0) sb.append(" / ");
            sb.append(joinNames(selBrands, 3));
        }
        return sb.toString();
    }

    /** 全量品牌清单：搜品牌名 + 勾选 + 右侧 # A-Z 导览，勾完点确定一次生效。*/
    private void showBrandPicker() {
        if (catalog == null) return;
        java.util.Map<String, Integer> brands = catalog.brands(selCats, selSubs);
        if (brands.isEmpty()) return;
        showCheckPicker(R.string.title_pick_brand, R.string.hint_brand_search, brands, selBrands, picked -> {
            selBrands.clear();
            selBrands.addAll(picked);
            buildBrandFilter();
            refresh();
        });
    }

    /**
     * 通用多选弹窗：搜索 + 勾选 + 右侧 # A-Z 导览。
     * 分类、子类、品牌共用一套 —— 选项上千个时靠搜索定位，勾完点确定一次生效。
     */
    private void showCheckPicker(int titleRes, int hintRes, java.util.Map<String, Integer> options,
                                 java.util.Set<String> selected,
                                 java.util.function.Consumer<java.util.Set<String>> apply) {
        if (options.isEmpty()) return;

        View view = getLayoutInflater().inflate(R.layout.dialog_brand_picker, null);
        final EditText search = view.findViewById(R.id.input_brand_search);
        search.setHint(hintRes);
        final ListView list = view.findViewById(R.id.brand_list);
        final LinearLayout index = view.findViewById(R.id.brand_index);
        View holder = view.findViewById(R.id.brand_list_holder);
        list.setEmptyView(view.findViewById(R.id.brand_empty));

        // 列表高度按屏幕比例给：弹窗里用 weight 没戏（父容器是 wrap_content），直接算死更稳
        int listH = (int) (getResources().getDisplayMetrics().heightPixels * 0.45f);
        holder.getLayoutParams().height = listH;
        // 导览条跟着列表一样高：match_parent 在 wrap_content 行里量不出来，索性一起写死
        index.getLayoutParams().height = listH;

        final CheckAdapter adapter = new CheckAdapter(options, selected);
        list.setAdapter(adapter);
        rebuildCheckIndex(index, list, adapter);

        search.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int s0, int i1, int i2) {
            }

            @Override
            public void onTextChanged(CharSequence s, int s0, int i1, int i2) {
            }

            @Override
            public void afterTextChanged(Editable e) {
                adapter.filter(e.toString());
                list.setSelection(0);
                rebuildCheckIndex(index, list, adapter);
            }
        });

        new AlertDialog.Builder(this)
                .setTitle(titleRes)
                .setView(view)
                .setPositiveButton(R.string.action_ok,
                        (d, w) -> apply.accept(new java.util.LinkedHashSet<>(adapter.picked)))
                .setNeutralButton(R.string.filter_all,
                        (d, w) -> apply.accept(new java.util.LinkedHashSet<>()))
                .setNegativeButton(Ui.cancelText(this), null)
                .show();
    }

    /** 右侧导览条：只列当前结果里出现过的首字母；点或上下滑都能跳过去。*/
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    private void rebuildCheckIndex(LinearLayout bar, final ListView list, final CheckAdapter adapter) {
        bar.removeAllViews();
        final List<Character> letters = new ArrayList<>(adapter.sections.keySet());
        if (letters.size() < 2) return;   // 只剩一个字母或者没结果，导览没意义
        // 导览必须按 A→Z 排，'#' 压最后；之前顺着品牌列表取键，中文拼音一混就乱了
        letters.sort((x, y) -> {
            boolean hx = x == '#';
            boolean hy = y == '#';
            if (hx != hy) return hx ? 1 : -1;
            return Character.compare(x, y);
        });
        for (int i = 0; i < letters.size(); i++) {
            TextView tv = new TextView(this);
            tv.setText(String.valueOf(letters.get(i)));
            Ui.textSize(tv, 10f);
            tv.setGravity(Gravity.CENTER);
            tv.setTextColor(Ui.muted(this));
            tv.setLayoutParams(new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
            bar.addView(tv);
        }
        bar.setOnTouchListener((v, e) -> {
            int h = bar.getHeight();
            if (h <= 0) return false;
            int idx = (int) (e.getY() * letters.size() / h);
            if (idx < 0) idx = 0;
            if (idx >= letters.size()) idx = letters.size() - 1;
            Integer pos = adapter.sections.get(letters.get(idx));
            if (pos != null) list.setSelection(pos);
            if (e.getActionMasked() == android.view.MotionEvent.ACTION_UP) v.performClick();
            return true;
        });
    }

    /**
     * 首字母归类：# / A-Z。中文用 ICU 的 Han-Latin 转拼音取首字母（小米 → x → X），
     * 转不出来的（生僻字、表情）统统归到 #，总比整条导览条错位强。
     */
    @SuppressLint("NewApi")   // android.icu.text 自 API 24 可用，且包在 try 里
    private static char sectionOf(String name) {
        if (name == null || name.isEmpty()) return '#';
        char c = name.charAt(0);
        if (c >= 'a' && c <= 'z') return (char) (c - 'a' + 'A');
        if (c >= 'A' && c <= 'Z') return c;
        if (c < 0x4E00 || c > 0x9FFF) return '#';
        String initial = HAN_INITIAL.get(c);
        if (initial == null) {
            initial = "";
            try {
                String s = android.icu.text.Transliterator.getInstance("Han-Latin")
                        .transliterate(String.valueOf(c));
                for (int i = 0; i < s.length(); i++) {
                    char x = Character.toLowerCase(s.charAt(i));
                    if (x >= 'a' && x <= 'z') {
                        initial = String.valueOf((char) (x - 'a' + 'A'));
                        break;
                    }
                }
            } catch (Throwable ignored) {
            }
            HAN_INITIAL.put(c, initial);
        }
        return initial.isEmpty() ? '#' : initial.charAt(0);
    }

    /** 多选列表（分类/子类/品牌共用）：勾选状态自己存（ListView 会复用行），过滤和导览都基于当前结果。*/
    private class CheckAdapter extends BaseAdapter {

        private final java.util.Map<String, Integer> counts;
        private final List<String> all = new ArrayList<>();
        private final List<String> shown = new ArrayList<>();
        final java.util.Set<String> picked = new java.util.LinkedHashSet<>();
        final java.util.LinkedHashMap<Character, Integer> sections = new java.util.LinkedHashMap<>();

        CheckAdapter(java.util.Map<String, Integer> counts, java.util.Set<String> selected) {
            this.counts = counts;
            all.addAll(counts.keySet());
            all.sort(coll);
            if (selected != null) picked.addAll(selected);
            filter("");
        }

        void filter(String q) {
            String nq = DeviceCatalog.normalize(q);
            shown.clear();
            for (String s : all) {
                if (nq.isEmpty() || DeviceCatalog.normalize(s).contains(nq)) shown.add(s);
            }
            sections.clear();
            for (int i = 0; i < shown.size(); i++) {
                Character c = sectionOf(shown.get(i));
                if (!sections.containsKey(c)) sections.put(c, i);
            }
            notifyDataSetChanged();
        }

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
            View row = convertView != null ? convertView
                    : getLayoutInflater().inflate(R.layout.item_brand_check, parent, false);
            final String name = shown.get(position);
            ((TextView) row.findViewById(R.id.brand_name)).setText(name);
            Integer n = counts.get(name);
            ((TextView) row.findViewById(R.id.brand_count)).setText(n == null ? "" : "（" + n + "）");
            ((CheckBox) row.findViewById(R.id.brand_check)).setChecked(picked.contains(name));
            row.setOnClickListener(v -> {
                if (!picked.remove(name)) picked.add(name);
                notifyDataSetChanged();
            });
            return row;
        }
    }

    /* ---------- 在线 ---------- */

    private void searchOnline() {
        final String model = b.inputModelQuery.getText().toString().trim();
        if (model.isEmpty()) {
            Toasts.show(this, R.string.msg_need_model);
            return;
        }
        setOnlineResult("正在查 miot-spec.org 的 " + model + " …（型号要对得上，例如 xiaomi.plug.mcn003）");
        SpecFetcher.importByModel(this, model, (ok, name, payload) -> {
            if (isFinishing() || isDestroyed()) return;
            if (ok) {
                setOnlineResult("已导入：" + name + "\n" + SpecRepository.describe(this, name));
                refresh();
                Toasts.show(this, R.string.msg_imported);
            } else {
                setOnlineResult(payload);
            }
        });
    }

    /** 只列候选型号：不确定的时候先看有哪些，再点某一条入库。*/
    private void listOnlineCandidates(String model) {
        setOnlineResult("匹配 " + model + " 中…");
        SpecFetcher.listByModel(this, model, (ok, name, payload) -> {
            if (isFinishing() || isDestroyed()) return;
            setOnlineResult(payload);
        });
    }

    /**
     * v557：把「当前设备配置里用到、但本地没有 spec」的型号一次性补齐。
     *
     * <p>不是把整个型号库漫无目的地刷一遍：只补真的在用的型号。每个型号仍然走官方站
     * 的真实校验，取不到就记失败，不拿别的型号顶替。</p>
     */
    private void fillUsedSpecs() {
        SimConfig cfg = ConfigRepository.current();
        if (cfg == null || cfg.devices == null || cfg.devices.isEmpty()) {
            Toasts.show(this, "还没有添加设备，先加一台再补 spec");
            return;
        }
        final List<String> todo = new ArrayList<>();
        for (SimDevice d : cfg.devices) {
            if (d == null) continue;
            String m = d.model == null ? "" : d.model.trim();
            if (m.isEmpty() || todo.contains(m)) continue;
            if (!SpecRepository.hasLocal(this, m)) todo.add(m);
        }
        if (todo.isEmpty()) {
            Toasts.show(this, getString(R.string.msg_fill_specs_none));
            return;
        }
        Ui.confirm(host, "补全已用型号 spec",
                "共 " + todo.size() + " 个型号本地没有 spec。会按顺序逐个查 miot-spec.org，"
                        + "每个型号都要下载一次官方清单，可能比较慢；中途可返回，已补的会保留。",
                "开始补全", () -> runFillSpecs(todo));
    }

    private void runFillSpecs(final List<String> models) {
        final int[] idx = {0};
        final int[] ok = {0};
        final int[] fail = {0};
        final Runnable[] next = new Runnable[1];
        next[0] = () -> {
            if (isFinishing() || isDestroyed()) return;
            if (idx[0] >= models.size()) {
                setOnlineResult("补 spec 完成：" + ok[0] + " 个成功，"
                        + fail[0] + " 个失败（本地已有的不会重复下载）");
                refresh();
                Toasts.show(this, "补 spec 完成：成功 " + ok[0] + "，失败 " + fail[0]);
                return;
            }
            String m = models.get(idx[0]);
            setOnlineResult("补 spec " + (idx[0] + 1) + "/" + models.size() + "：" + m + " …");
            SpecFetcher.fetchForModel(this, m, (success, name, payload) -> {
                if (success) ok[0]++;
                else fail[0]++;
                idx[0]++;
                next[0].run();
            });
        };
        next[0].run();
    }

    private void fetchOneSpec(String model) {
        setOnlineResult("取 " + model + " 的 spec 中…");
        SpecFetcher.importByModel(this, model, (ok, name, payload) -> {
            if (isFinishing() || isDestroyed()) return;
            setOnlineResult(ok ? "已更新 " + name + "：\n" + payload : payload);
            refresh();
        });
    }

    /**
     * 查询结果条只在有话说的时候占位。
     * 空着的时候必须整块 GONE —— 它哪怕没字也带着 6dp 的 paddingTop，
     * 留在布局里会把列表底部那 14dp 留白顶成 20dp，跟首页对不齐。
     */
    private void setOnlineResult(String text) {
        b.onlineResult.setText(text);
        b.onlineResult.setVisibility(text == null || text.isEmpty() ? View.GONE : View.VISIBLE);
    }

    /* ---------- 文件导入导出 ---------- */

    /** 支持两种文件：单个 spec 对象，或 {model:spec} / [spec,...] 的批量格式。*/
    void doImportSpecs(Uri uri) {
        if (uri == null) return;
        // v565：读文件挪到后台并加 2MB 上限 —— spec 批量包可以很大，以前在主线程一次读完
        UiBackend.readImportText(this, uri, UiBackend.IMPORT_MAX_BYTES,
                this::applyImportSpecs,
                () -> Toasts.show(this, UiBackend.tooLargeText(UiBackend.IMPORT_MAX_BYTES)));
    }

    private void applyImportSpecs(String text) {
        if (text == null) {
            Toasts.show(this, R.string.msg_import_failed);
            return;
        }
        int imported = 0;
        // 夜间自查第 30 轮：型号从哪儿来、没定下来为什么，都要如实报。
        int viaUrn = 0;
        int rejected = 0;
        StringBuilder why = new StringBuilder();
        java.util.List<String> known = importCandidates();
        // 第 31 轮：已知名单里对不上时，再看本机型号目录（先导入 spec、后建设备时这份名单是空的）。
        // 目录对象随 load/reloadBuiltin 整个换掉，这里只是拿它的只读视图，不复制 12,338 条。
        DeviceCatalog dir = catalog != null ? catalog : DeviceCatalog.cached();
        java.util.Collection<String> wide = dir == null ? null : dir.allModels();
        int[] tally = {imported, viaUrn, rejected};
        try {
            String trimmed = text.trim();
            if (trimmed.startsWith("[")) {
                JSONArray a = new JSONArray(trimmed);
                for (int i = 0; i < a.length(); i++) {
                    JSONObject o = a.optJSONObject(i);
                    if (o != null) tallyOne(importOne(o, null, known, wide, why), tally);
                }
            } else {
                JSONObject o = new JSONObject(trimmed);
                if (o.has("services")) {
                    tallyOne(importOne(o, null, known, wide, why), tally);
                } else {
                    java.util.Iterator<String> keys = o.keys();
                    while (keys.hasNext()) {
                        String k = keys.next();
                        JSONObject one = o.optJSONObject(k);
                        // {型号: spec} 的键本身就是型号 —— 以前这个键被丢掉了
                        if (one != null) tallyOne(importOne(one, k, known, wide, why), tally);
                    }
                }
            }
        } catch (Throwable t) {
            Toasts.show(this, R.string.msg_import_failed);
            return;
        }
        imported = tally[0];
        viaUrn = tally[1];
        rejected = tally[2];
        String msg;
        if (imported == 0) {
            msg = "没有导入任何型号：" + (why.length() == 0 ? "文件里没有可入库的 spec" : why.toString())
                    + "（共 " + rejected + " 份）";
        } else {
            msg = getString(R.string.msg_imported) + " " + imported + " 个型号";
            if (viaUrn > 0) msg += "（其中 " + viaUrn + " 份按 urn 对上了型号）";
            if (rejected > 0) msg += "；另 " + rejected + " 份没导入：" + why;
        }
        Toasts.show(this, msg);
        refresh();
    }

    /** 一次导入的计数：{入库数, 其中按 urn 认成的, 没导入的}。*/
    private static void tallyOne(int src, int[] t) {
        if (src == 0) {
            t[2]++;
            return;
        }
        t[0]++;
        if (src == MiotManifest.FROM_URN) t[1]++;
    }

    /** 定型号时可以对照的「本机已知型号」：型号库已有的 + 当前设备列表里的型号。*/
    private java.util.List<String> importCandidates() {
        java.util.List<String> out = new ArrayList<>(SpecRepository.knownModels(this));
        try {
            SimConfig cfg = UiBackend.config();
            if (cfg != null) {
                for (SimDevice d : cfg.devices) {
                    if (d != null && d.model != null) out.add(d.model);
                }
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    /**
     * 一个 spec 对象能不能入库 —— 型号跟着 {@link MiotManifest#pickImportModel} 走。
     *
     * <p>以前 model 缺失就 {@code SpecFetcher.modelFromUrn}，那取的是 urn 里的<b>版本号</b>
     * （{@code …:xiaomi-3rf1r1:1} → {@code "1"}），于是每份官方 spec 都写到型号 {@code 1} 上
     * 互相覆盖，界面还报「导入成功」。现在：内容型号 → 批量键 → urn 在已知型号里唯一命中
     * （已知里 0 条时再看型号目录 {@code wide}），都定不下来就不写盘，把原因原文带回界面。</p>
     *
     * @return 型号来自哪一层（{@link MiotManifest#FROM_CONTENT} / {@code FROM_KEY} / {@code FROM_URN}），
     *         0 表示没入库
     */
    private int importOne(JSONObject o, String keyed, java.util.List<String> known,
                          java.util.Collection<String> wide, StringBuilder why) {
        MiotManifest.Pick pick = MiotManifest.pickImportModel(
                o.optString("model", ""), keyed, o.optString("type", ""), known, wide);
        if (!pick.ok()) {
            if (why.length() == 0 && pick.why != null) why.append(pick.why);
            return 0;
        }
        // 夜间自查第 32 轮：型号定下来了还要过内容那道闸（写侧以前只验 JSON 语法，
        // 空壳 spec 能落盘、回执却说「入库 1 个型号」，米家读的时候按无效丢掉）。
        // 没入库的原因原样带回回执，不再只报一个数字。
        StringBuilder fail = new StringBuilder();
        if (SpecRepository.importSpec(this, pick.model, o.toString(), fail)) return pick.source;
        if (why.length() == 0 && fail.length() > 0) why.append(fail);
        return 0;
    }

    /**
     * 导出全库 spec。
     *
     * <p>v567：整件事挪到后台。以前是在 {@code onActivityResult} 里同步跑完：
     * 遍历几百个型号、每个型号都要从磁盘读一份 spec，再 {@code toString(2)} 拼成
     * 几百 KB 的 JSON，最后写 SAF 流 —— 四步全在主线程，选完保存位置界面就定住。</p>
     */
    void doExportSpecs(final Uri uri) {
        if (uri == null) return;
        Bg.io("export-specs", () -> {
            String msg;
            try {
                List<String> known = new ArrayList<>(SpecRepository.knownModels(host));
                java.util.Collections.sort(known);
                JSONArray out = new JSONArray();
                for (String model : known) {
                    MiotSpec spec = SpecRepository.forModel(host, model);
                    // 夜间自查第 29 轮：导出的每份都要带型号 —— 官方 spec 原文没有 model 字段，
                    // 不带的话换机导入只能靠 urn 反推（urn 只有「品牌-产品」，三段型号还原不回来），
                    // 每份都会落到同一个错键上互相覆盖。
                    if (spec != null && spec.raw() != null && spec.raw().length() > 0) {
                        out.put(MiotSpec.withModel(spec.raw(), model));
                    }
                }
                String text;
                try {
                    text = out.toString(2);
                } catch (org.json.JSONException e) {
                    text = out.toString();   // 缩进失败不影响内容，退化成单行
                }
                boolean ok = UiBackend.writeText(host, uri, text);
                msg = ok ? getString(R.string.msg_exported) + " " + out.length() + " 个"
                        : getString(R.string.msg_export_failed);
            } catch (Throwable t) {
                msg = getString(R.string.msg_export_failed);
            }
            final String finalMsg = msg;
            runOnUiThread(() -> Toasts.show(host, finalMsg));
        });
    }

    /* ---------- 行操作 ---------- */

    /** 单击：选型号模式下把型号回传给调用方；平时直接进这台型号的设备详情页。*/
    private void openRow(DeviceCatalog.Item item) {
        if (pickMode) {
            if (pickCallback != null) pickCallback.onPicked(item.model, item.name);
            return;
        }
        openDetail(item);
    }

    private void showRowMenu(DeviceCatalog.Item item) {
        String model = item.model;
        String title = item.name.isEmpty() ? model : item.name + "\n" + model;
        String released = item.releasedAt > 0
                ? "\n认证时间" + TimeFmt.dateTime(item.releasedAt * 1000L) : "";
        final boolean isFav = ModelFavStore.isFav(this, model);
        String[] items = {
                getString(isFav ? R.string.action_fav_remove : R.string.action_fav_add),
                getString(R.string.title_device_detail),
                getString(R.string.action_create_with_model),
                "在线刷新该 spec",
                "匹配更多该型号版本",
                getString(R.string.action_delete_spec),
        };
        Ui.list(this, title,
                SpecRepository.describe(this, model) + "\nurn=" + SpecRepository.urnFor(this, model) + released,
                items, (d, which) -> {
                    if (which == 0) {
                        boolean now = ModelFavStore.toggleFav(this, model);
                        Toasts.show(this, getString(now ? R.string.msg_fav_added : R.string.msg_fav_removed));
                        refreshScopeCount();
                    } else if (which == 1) openDetail(item);
                    else if (which == 2) createDeviceWith(model);
                    else if (which == 3) fetchOneSpec(model);
                    else if (which == 4) listOnlineCandidates(model);
                    else if (which == 5) deleteImportedSpec(model);
                });
    }

    /**
     * 行尾三点只放两个高频项：看详情、删掉导入的 spec。
     * 建/刷新/匹配这些仍留在长按菜单里，免得三点菜单又变成一长串。
     */
    private void showQuickMenu(DeviceCatalog.Item item) {
        final boolean isFav = ModelFavStore.isFav(this, item.model);
        String[] items = {
                getString(isFav ? R.string.action_fav_remove : R.string.action_fav_add),
                getString(R.string.title_device_detail),
                getString(R.string.action_delete_spec),
        };
        Ui.list(this, item.name.isEmpty() ? item.model : item.name, items, (d, which) -> {
            if (which == 0) {
                boolean now = ModelFavStore.toggleFav(this, item.model);
                Toasts.show(this, getString(now ? R.string.msg_fav_added : R.string.msg_fav_removed));
                refreshScopeCount();
            } else if (which == 1) openDetail(item);
            else deleteImportedSpec(item.model);
        });
    }

    private void openDetail(DeviceCatalog.Item item) {
        ModelFavStore.touchRecent(this, item.model);
        refreshScopeCount();
        Intent i = new Intent(this, DeviceDetailActivity.class);
        i.putExtra(DeviceDetailActivity.EXTRA_MODEL, item.model);
        i.putExtra(DeviceDetailActivity.EXTRA_NAME, item.name);
        startActivity(i);
    }

    /** 收藏/最近变过：只把范围那颗药丸的高亮刷一遍，列表该重排时由调用方 refresh。*/
    private void refreshScopeCount() {
        favDirty = true;
        if (fav == null || favDirty) {
            fav = ModelFavStore.Snapshot.of(this);
            favDirty = false;
        }
        paintScopeButton();
        if (scope != 0) refresh();
    }

    /**
     * 夜间自查第 24 轮：删除回执按「删掉几份」分开报。
     *
     * <p>以前只有布尔：本来就没导入过的型号（或只剩内置版本）也回 true，界面照旧说
     * 「已删除」—— 用户回到列表看到那份 spec 还在，又成了「删了还在」；一次删掉
     * 大小写两份时也不吭声。现在：没删成就说没删成并带上原因，一份没删就说没导入过，
     * 删了多份就如实报份数。</p>
     */
    private void deleteImportedSpec(String model) {
        int n = SpecRepository.deleteSpecCount(this, model);
        if (n == SpecRepository.DELETE_FAILED) {
            String why = ConfigChannel.lastPutError();
            Toasts.show(this, "删除失败：" + (why == null ? "配置通道这次没删成" : why));
            return;
        }
        if (n == 0) {
            // 幂等成功但一份都没删：内置版本删不掉，别再说「已删除」
            Toasts.show(this, R.string.msg_spec_not_imported);
        } else if (n > 1) {
            Toasts.show(this, getString(R.string.msg_deleted) + "（同名文件 " + n + " 份一起删了）");
        } else {
            Toasts.show(this, R.string.msg_deleted);
        }
        refresh();
    }

    /** 给宿主（设备页的全局搜索）用：按型号直接走一遍「新建设备」流程。*/
    public void createDevice(String model) {
        createDeviceWith(model);
    }

    private void createDeviceWith(String model) {
        ModelFavStore.touchRecent(this, model);
        SimConfig cfg = UiBackend.config();
        java.util.Set<String> taken = new java.util.HashSet<>();
        for (SimDevice d : cfg.devices) taken.add(d.did);
        SimDevice d = new SimDevice();
        d.did = SimDevice.newDid(taken);
        d.model = model;
        MiotSpec spec = SpecRepository.forModel(this, model);
        DeviceCatalog.Item item = catalog == null ? null : catalog.find(model);
        String base = item != null && !item.name.isEmpty() ? item.name
                : (spec == null ? "模拟设备" : spec.category());
        // 新添加的模拟设备统一带「#」前缀，和其它添加入口保持一致
        d.name = SimDevice.taggedName(base, model);
        d.type = guessType(spec);
        d.token = SimDevice.newToken();
        d.mac = SimDevice.newMac();
        d.sort = cfg.size() + 1;
        d.addedAt = System.currentTimeMillis();
        cfg.devices.add(d);
        // v582：落盘挪到后台。新建这台设备要等结果才跳编辑页，所以跳转放进回调里
        UiBackend.saveAsync(this, cfg, ok -> {
            if (isFinishing() || isDestroyed()) return;
            if (!ok) {
                Toasts.show(this, R.string.msg_save_failed);
                return;
            }
            Intent i = new Intent(this, DeviceEditActivity.class);
            i.putExtra(DeviceEditActivity.EXTRA_DID, d.did);
            // 型号是刚挑的，编辑页进去顺手把 spec 拉下来
            i.putExtra(DeviceEditActivity.EXTRA_AUTO_SPEC, true);
            startActivity(i);
        });
    }

    /** spec 的设备类型决定默认接入类型，省得手工选一遍。*/
    private static String guessType(MiotSpec spec) {
        if (spec == null) return Consts.TYPE_WIFI;
        // 钉死的型号优先：热水器 ymm9 这类在米家是 Wi-Fi 设备，不能按 spec 类别猜成别的
        String fixed = Consts.fixedType(spec.model);
        if (fixed != null) return fixed;
        return spec.deviceType().contains("gateway") ? Consts.TYPE_GATEWAY : Consts.TYPE_WIFI;
    }

    /* ---------- 列表 ---------- */

    private class Adapter extends RecyclerView.Adapter<Holder> {

        @Override
        public int getItemCount() {
            return shown.size();
        }

        @NonNull
        @Override
        public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            return new Holder(ItemModelBinding.inflate(LayoutInflater.from(parent.getContext()), parent, false));
        }

        @Override
        public void onBindViewHolder(@NonNull Holder h, int position) {
            h.bind(shown.get(position));
        }
    }

    private class Holder extends RecyclerView.ViewHolder {

        private final ItemModelBinding i;
        private DeviceCatalog.Item item;

        Holder(ItemModelBinding binding) {
            super(binding.getRoot());
            i = binding;
            // 单击 = 进这台型号的设备详情页；长按才弹总览（型号/urn/认证时间 + 建/刷/匹配/删）
            i.getRoot().setOnClickListener(v -> {
                if (item != null) openRow(item);
            });
            i.getRoot().setOnLongClickListener(v -> {
                if (item != null) showRowMenu(item);
                return true;
            });
            i.modelMore.setOnClickListener(v -> {
                if (item != null) showQuickMenu(item);
            });
        }

        void bind(DeviceCatalog.Item it) {
            item = it;
            boolean named = !it.name.isEmpty();
            i.modelName.setText(named ? it.name : it.model);
            // 第二行：品牌 + 型号；认证时间单独占一行，行内不再挤「… 推出」
            StringBuilder desc = new StringBuilder();
            if (!it.brand.isEmpty()) desc.append(it.brand).append(" · ");
            desc.append(it.model);
            if (it.releasedAt > 0) {
                desc.append('\n').append("认证时间").append(TimeFmt.dateTime(it.releasedAt * 1000L));
            }
            i.modelDesc.setText(desc.toString());
            ModelIconLoader.load(i.modelIcon, it.icon);
        }
    }
}

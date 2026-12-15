/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-09 10:30:00 +08:00
 */
package com.mijia.devicesim.ui;

import com.mijia.devicesim.core.HaOverview;
import com.mijia.devicesim.core.TimeFmt;
import com.mijia.devicesim.core.Toasts;
import com.mijia.devicesim.logic.Values;

import android.content.Intent;
import android.graphics.Typeface;
import android.net.Uri;
import java.net.HttpURLConnection;
import java.net.URL;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.text.style.StyleSpan;
import android.view.LayoutInflater;
import android.view.Menu;
import android.view.MenuItem;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;

import android.widget.AdapterView;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;
import androidx.core.widget.NestedScrollView;
import androidx.recyclerview.widget.ItemTouchHelper;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.mijia.devicesim.BuildConfig;
import com.mijia.devicesim.R;
import com.mijia.devicesim.core.ConfigChannel;
import com.mijia.devicesim.core.CatalogUpdater;
import com.mijia.devicesim.core.Consts;
import com.mijia.devicesim.core.DeviceCatalog;
import com.mijia.devicesim.core.DeviceHistory;
import com.mijia.devicesim.core.DeviceOrder;
import com.mijia.devicesim.core.Log;
import com.mijia.devicesim.core.ProcessRestarter;
import com.mijia.devicesim.core.SimConfig;
import com.mijia.devicesim.core.SimDevice;
import com.mijia.devicesim.databinding.ActivityMainBinding;
import com.mijia.devicesim.databinding.ItemDeviceBinding;
import com.mijia.devicesim.voice.VoiceRuleStore;

import org.json.JSONArray;
import org.json.JSONObject;


import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 主界面：模拟设备清单 + 全局开关 + 配置导入导出。
 *
 * <p>大白话：这一页是假设备的户口本。加一台、改一台、拖顺序，点保存就写进 Provider；
 * Provider 一 notifyChange，米家进程下次读设备列表看到的名单就跟着变，
 * 不需要重编模块、不需要杀进程。
 *
 * <p>行的交互：点整行 = 进编辑；按住左边 ≡ = 拖拽排序；长按整行 = 复制/删除/重置状态；
 * 行尾开关 = 启用/停用这一台（停用不删数据，随时开回来）。
 */
public class MainActivity extends AppCompatActivity implements BottomTabs.Host {

    private ActivityMainBinding b;
    /** 底部浮条：四个 tab 页都住在同一个窗口里，切页只切可见性。*/
    private BottomTabs tabs;
    /** 设备库页：第一次切到「设备库」才建，之后常驻复用。*/
    private DeviceLibraryPage libraryPage;
    /** 语音指令表页：第一次切到「语音指令表」才建，之后常驻复用。*/
    private VoiceRulesPage voicePage;
    /** 进程被回收后重建时留下的 bundle：懒建页面时转交，「全部导入」中断提示靠它。*/
    private Bundle savedState;
    private DeviceAdapter adapter;
    private ItemTouchHelper touchHelper;
    private SimConfig cfg;
    /** 「新增设备」刚建出来、还没进编辑器的那台半成品 did；编辑器没存就把它清掉。*/
    private String pendingBlankDid;
    /** 批量操作模式：行改成勾选态，点行不再进编辑。*/
    private boolean selectionMode = false;
    private final Set<String> selected = new HashSet<String>();
    /** 房间视图：列表按「家庭 → 房间」两级分组，组标题不可拖。*/
    private boolean roomView = false;
    /** 底层顺序依据：homes.json 里的家庭顺序、房间顺序、家庭名。*/
    private DeviceOrder.Layout orderLayout = new DeviceOrder.Layout();
    /** 上次看到的「did → 家庭+房间」快照：只有归属变了才重排，拖动/名称排序不会被回滚。*/
    private Map<String, String> orderMembership;

    /**
     * 首页顶部状态卡的刷新节拍。
     *
     * <p>为什么要轮询：这张卡的「已生效 / 未生效」取决于米家、小爱进程自己上报的信号，
     * 而重启这两个 App 时模块界面常常还停在前台 —— 重建计时器没有发生，onResume 也不触发，
     * 卡上的字就会一直停在重启前的结论上。3 秒看一次，只有文本真的变了才贴上去。
     */
    private static final long STATUS_POLL_MS = 3000L;
    private Handler statusTickHandler;
    private Runnable statusTick;

    /** 本模块最后一次「重启作用域」的时刻，存 prefs（关掉再进来也要记得）。*/
    private static final String KEY_RESTART_AT = "last_restart_at";
    /** 小爱那一路没有进程报告，靠「重启后这段时间内先别宣称已生效」来表达。*/
    private static final long RESTART_TIP_WINDOW_MS = 30L * 60L * 1000L;
    /** 0 = 没重启过。*/
    private long restartAt;
    /** 「更新日志」独立滚动块最多展示的条数，历史再长也不把弹窗拖成一本册子。*/
    private static final int CHANGELOG_SHOWN = 20;
    /**
     * 最近几步批量/整组操作的逆操作（v529 起是栈，最多 {@link #UNDO_DEPTH} 步）。
     *
     * <p>批量改房间、批量启停、整组改名、拖拽排序都只记「改之前是什么」，点撤销就原样写回。
     * 以前只留最近一步：连改两次房间，第一次就再也退不回去。现在后进先出，
     * 每撤销一步自动把下一步的文案顶到撤销条上。
     */
    private final java.util.ArrayDeque<BatchUndo> undoStack = new java.util.ArrayDeque<>();
    /** 撤销最多能退几步；再深的就直接走「恢复上一版配置」。*/
    private static final int UNDO_DEPTH = 5;
    /** 一次拖拽开始前的设备顺序；松手时和当前顺序比对，变了就给一条撤销。*/
    private List<SimDevice> dragStartOrder;
    /** 搜索输入防抖：连续敲字只重建一次列表（设备多时逐字 notifyDataSetChanged 会掉帧）。*/
    private final android.os.Handler searchUi =
            new android.os.Handler(android.os.Looper.getMainLooper());
    private final Runnable searchApply = new Runnable() {
        @Override
        public void run() {
            adapter.reload();
            updateSearchHit();
        }
    };
    /** 设备库静默检查只在本进程跑一次，回到首页不重复发请求。*/
    private static boolean catalogChecked;
    /** 首页搜索词：只在 reload 时过滤，空串表示不过滤。*/
    private String filter = "";
    private final ActivityResultLauncher<Intent> editorLauncher =
            registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), r -> {
                // 先重载，让 cfg 反映编辑器里真正存进去的内容，再判断半成品要不要清
                loadAndRefresh();
                dropUnsavedBlank();
            });
    /** 详情页删除后把回执带回首页，接进同一套撤销栈。 */
    private SimDevice pendingDetailDevice;
    private int pendingDetailIndex = -1;
    private final ActivityResultLauncher<Intent> detailLauncher =
            registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), r -> {
                loadAndRefresh();
                SimDevice deleted = pendingDetailDevice;
                pendingDetailDevice = null;
                int index = pendingDetailIndex;
                pendingDetailIndex = -1;
                if (r.getResultCode() != RESULT_OK || r.getData() == null
                        || !r.getData().getBooleanExtra(DeviceDetailActivity.EXTRA_DELETED, false)) {
                    return;
                }
                if (r.getData().hasExtra(DeviceDetailActivity.EXTRA_DELETED_JSON)) {
                    try {
                        deleted = SimDevice.fromJson(new JSONObject(
                                r.getData().getStringExtra(DeviceDetailActivity.EXTRA_DELETED_JSON)));
                    } catch (Throwable ignored) {
                    }
                }
                if (deleted == null) return;
                index = r.getData().getIntExtra(DeviceDetailActivity.EXTRA_DELETED_INDEX, index);
                final BatchUndo undo = new BatchUndo("删除「" + deleted.name + "」");
                undo.restoreVoice = r.getData().getStringExtra(
                        DeviceDetailActivity.EXTRA_VOICE_SNAPSHOT);
                undo.voiceRemoved = r.getData().getBooleanExtra(
                        DeviceDetailActivity.EXTRA_VOICE_REMOVED, false);
                undo.removed.add(deleted);
                undo.removedAt.add(Math.max(0, index));
                pushUndo(undo);
                showUndoBar();
                toast("已删除，可在撤销条恢复");
            });
    private final ActivityResultLauncher<String> importLauncher =
            registerForActivityResult(new ActivityResultContracts.GetContent(), this::doImport);
    private final ActivityResultLauncher<String> exportLauncher =
            registerForActivityResult(new ActivityResultContracts.CreateDocument("application/json"), this::doExport);
    // 设备库页的 spec 导入/导出：launcher 必须挂在 Activity 上，页面通过构造注入使用
    private final ActivityResultLauncher<String> libraryImport =
            registerForActivityResult(new ActivityResultContracts.GetContent(), uri -> {
                if (uri != null && libraryPage != null) libraryPage.doImportSpecs(uri);
            });
    private final ActivityResultLauncher<String> libraryExport =
            registerForActivityResult(new ActivityResultContracts.CreateDocument("application/json"), uri -> {
                if (uri != null && libraryPage != null) libraryPage.doExportSpecs(uri);
            });

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        savedState = savedInstanceState;
        b = ActivityMainBinding.inflate(getLayoutInflater());

        // 整页包一层横向滑动：内容区左滑去下一个 tab、右滑回上一个（这里只处理自己的两页 + 相邻页）
        // 浮条先从根里摘出来，留在外层不跟着滑：四页共用同一条，滑动时它应该纹丝不动
        final View dock = b.bottomTabs.getRoot();
        final ViewGroup.LayoutParams dockLp = dock.getLayoutParams();
        ((ViewGroup) dock.getParent()).removeView(dock);
        TabSwipeLayout swipe = new TabSwipeLayout(this);
        swipe.addView(b.getRoot(), new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        swipe.setListener(new TabSwipeLayout.Listener() {
            @Override
            public void onSwipeLeft() {
                if (tabs == null) return;
                int next = tabs.currentTab() + 1;
                if (next <= BottomTabs.TAB_MORE) onTabSelected(next);
            }

            @Override
            public void onSwipeRight() {
                if (tabs == null) return;
                int prev = tabs.currentTab() - 1;
                if (prev >= BottomTabs.TAB_DEVICES) onTabSelected(prev);
            }
        });
        FrameLayout shell = new FrameLayout(this);
        shell.addView(swipe, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        shell.addView(dock, dockLp);
        // 底部保持透明：窗口背景就是主题里的液态渐变，手势条那块不再盖白，直接透出背景
        setContentView(shell);
        EdgeToEdge.apply(this);

        // 浮条先接上，再挂列表滚动收放；attach 里会把当前 tab 的高亮点亮
        tabs = BottomTabs.attach(this, dock, BottomTabs.TAB_DEVICES);
        bindListAndGestures();
        bindActions();
        restoreViewState(savedInstanceState);
        applyTabIntent(getIntent());

        restartAt = getPreferences(MODE_PRIVATE).getLong(KEY_RESTART_AT, 0L);
        loadAndRefresh();
        autoRestartOnUpgrade();
    }

    /**
     * 从别的 tab 页点「模拟设备 / 更多」回来时复用本实例：
     * 只切页，不重建列表、不重跑初始化。
     */
    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        applyTabIntent(intent);
    }

    /** 读 EXTRA_TAB 落到对应页；没带就留在「模拟设备」。*/
    private void applyTabIntent(Intent intent) {
        int tab = intent == null ? BottomTabs.TAB_DEVICES
                : intent.getIntExtra(BottomTabs.EXTRA_TAB, BottomTabs.TAB_DEVICES);
        showPage(tab, true);
    }

    /**
     * 四个 tab 页之间切换。四页同窗，只切可见性：
     * animate=true 时新页从侧边滑入、旧页反向退一小段并淡出（序号大 = 往左切）；
     * 目标页第一次出现时懒创建，创建完直接显示，不做位移动画。
     */
    private void showPage(int tab, boolean animate) {
        if (tabs == null) return;
        final int t = clampTab(tab);
        final int old = tabs.currentTab();
        final View in = pageView(t);
        if (in == null) return;
        setTitle(tabTitle(t));
        final View prev = pageViewOrNull(old);
        if (t == old && in.getVisibility() == View.VISIBLE) {
            // 已经停在这一页：不重建，只把底部高亮摆好
            tabs.select(t);
            if (t == BottomTabs.TAB_VOICE && voicePage != null) voicePage.onShown();
            return;
        }
        // 先清掉其余页，避免来回切之后叠在下面抢事件
        View[] all = {b.pageDevices, b.pageMore, b.pageLibrary, b.pageVoice};
        for (View v : all) {
            if (v == null || v == in) continue;
            v.animate().cancel();
            v.setVisibility(View.GONE);
            v.setTranslationX(0f);
            v.setAlpha(1f);
        }
        in.animate().cancel();
        if (!animate || in.getWidth() <= 0) {
            in.setVisibility(View.VISIBLE);
            in.setTranslationX(0f);
            in.setAlpha(1f);
        } else {
            final float w = in.getWidth();
            final boolean forward = t > old;
            in.setVisibility(View.VISIBLE);
            in.setTranslationX(forward ? w * 0.35f : -w * 0.35f);
            in.setAlpha(0f);
            in.animate()
                    .translationX(0f)
                    .alpha(1f)
                    .setDuration(280L)
                    .setInterpolator(new DecelerateInterpolator())
                    .start();
            if (prev != null && prev != in) {
                prev.animate()
                        .translationX(forward ? -w * 0.25f : w * 0.25f)
                        .alpha(0f)
                        .setDuration(200L)
                        .withEndAction(() -> {
                            prev.setVisibility(View.GONE);
                            prev.setTranslationX(0f);
                            prev.setAlpha(1f);
                        })
                        .start();
            }
        }
        if (old == BottomTabs.TAB_VOICE && voicePage != null) voicePage.onHidden();
        tabs.select(t);
        if (t == BottomTabs.TAB_LIBRARY) invalidateOptionsMenu();
        else if (old == BottomTabs.TAB_LIBRARY) invalidateOptionsMenu();
        if (t == BottomTabs.TAB_VOICE && voicePage != null) voicePage.onShown();
        tabs.show();
    }

    /** v557：四个 tab 的顶栏不再一律显示 app 名，跟当前页对齐。*/
    private int tabTitle(int tab) {
        switch (tab) {
            case BottomTabs.TAB_LIBRARY:
                return R.string.title_tab_library;
            case BottomTabs.TAB_VOICE:
                return R.string.title_tab_voice;
            case BottomTabs.TAB_MORE:
                return R.string.title_tab_more;
            default:
                return R.string.title_tab_devices;
        }
    }

    private static int clampTab(int tab) {
        if (tab < BottomTabs.TAB_DEVICES || tab > BottomTabs.TAB_MORE) return BottomTabs.TAB_DEVICES;
        return tab;
    }

    /** 目标页的容器视图；设备库/语音首次访问时在这里懒创建。*/
    private View pageView(int tab) {
        switch (tab) {
            case BottomTabs.TAB_LIBRARY:
                return ensureLibrary();
            case BottomTabs.TAB_VOICE:
                return ensureVoice();
            case BottomTabs.TAB_MORE:
                return b.pageMore;
            default:
                return b.pageDevices;
        }
    }

    /** 只取已经建好的页视图，没建出来就返回 null（做退场动画用，不触发创建）。*/
    private View pageViewOrNull(int tab) {
        switch (tab) {
            case BottomTabs.TAB_LIBRARY:
                return libraryPage == null ? null : b.pageLibrary;
            case BottomTabs.TAB_VOICE:
                return voicePage == null ? null : b.pageVoice;
            case BottomTabs.TAB_MORE:
                return b.pageMore;
            default:
                return b.pageDevices;
        }
    }

    private View ensureLibrary() {
        if (libraryPage == null) {
            libraryPage = new DeviceLibraryPage(this, false, libraryImport, libraryExport, null);
            View v = libraryPage.create(savedState);
            b.pageLibrary.addView(v, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
            RecyclerView list = libraryPage.list();
            if (list != null) tabs.bindHideOnScroll(list);
            invalidateOptionsMenu();
        }
        return b.pageLibrary;
    }

    private View ensureVoice() {
        if (voicePage == null) {
            voicePage = new VoiceRulesPage(this);
            View v = voicePage.create(savedState);
            b.pageVoice.addView(v, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
            ScrollView sc = voicePage.scroll();
            if (sc != null) tabs.bindHideOnScroll(sc);
        }
        return b.pageVoice;
    }

    @Override
    public void onTabSelected(int tab) {
        showPage(tab, true);
    }

    /* ---------- 页面菜单：只有设备库页有自己的 ⋮ 菜单 ---------- */

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        if (tabs != null && tabs.currentTab() == BottomTabs.TAB_LIBRARY && libraryPage != null) {
            return libraryPage.onCreateOptionsMenu(menu);
        }
        return false;
    }

    @Override
    public boolean onPrepareOptionsMenu(Menu menu) {
        return tabs != null && tabs.currentTab() == BottomTabs.TAB_LIBRARY
                && libraryPage != null && libraryPage.onPrepareOptionsMenu(menu);
    }

    @Override
    public boolean onOptionsItemSelected(@NonNull MenuItem item) {
        return tabs != null && tabs.currentTab() == BottomTabs.TAB_LIBRARY
                && libraryPage != null && libraryPage.onOptionsItemSelected(item);
    }

    @Override
    public void onBackPressed() {
        // 不在设备页时，返回先回设备页，而不是直接退出模块
        if (tabs != null && tabs.currentTab() != BottomTabs.TAB_DEVICES) {
            showPage(BottomTabs.TAB_DEVICES, true);
            return;
        }
        super.onBackPressed();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (voicePage != null) voicePage.handleActivityResult(requestCode, resultCode, data);
    }

    @Override
    protected void onSaveInstanceState(@NonNull Bundle outState) {
        super.onSaveInstanceState(outState);
        if (voicePage != null) voicePage.saveState(outState);
        // v548：首页自己的浏览状态也存下来 —— 以前转屏后搜索收起、关键词清空、
        // 排序回默认，而映射总览已经能保留，两页口径不一致。
        if (b == null) return;
        outState.putString(KEY_Q, b.searchBox.getText().toString());
        outState.putBoolean(KEY_Q_OPEN, b.searchRow.getVisibility() == View.VISIBLE);
        outState.putInt(KEY_SORT, sortField);
        outState.putBoolean(KEY_SORT_DESC, sortDesc);
        outState.putBoolean(KEY_ROOM, roomView);
    }

    private static final String KEY_Q = "main.q";
    private static final String KEY_Q_OPEN = "main.qOpen";
    private static final String KEY_SORT = "main.sortField";
    private static final String KEY_SORT_DESC = "main.sortDesc";
    private static final String KEY_ROOM = "main.roomView";

    /** 恢复搜索词 / 展开状态 / 排序 / 房间视图；@param st 为 null 时什么都不做。*/
    private void restoreViewState(Bundle st) {
        if (st == null || b == null) return;
        sortField = st.getInt(KEY_SORT, 0);
        sortDesc = st.getBoolean(KEY_SORT_DESC, false);
        roomView = st.getBoolean(KEY_ROOM, false);
        String q = st.getString(KEY_Q, "");
        filter = q == null ? "" : q.trim();
        b.searchBox.setText(filter);
        b.searchRow.setVisibility(st.getBoolean(KEY_Q_OPEN, false)
                ? View.VISIBLE : View.GONE);
        b.searchClear.setVisibility(filter.isEmpty() ? View.GONE : View.VISIBLE);
        syncFilterChips();
        updateSearchHit();
    }

    /**
     * 列表装配 + 底部浮条的滚动收放：往下翻滑走、往上翻回来。
     * 点击 / 长按 / 拖拽排序照常，收放只动浮条自身，不拦事件。
     */
    private void bindListAndGestures() {
        adapter = new DeviceAdapter();
        b.deviceList.setLayoutManager(new LinearLayoutManager(this));
        b.deviceList.setAdapter(adapter);
        touchHelper = new ItemTouchHelper(new ReorderCallback());
        touchHelper.attachToRecyclerView(b.deviceList);
        tabs.bindHideOnScroll(b.deviceList);
    }

    /** 功能栏、批量栏、搜索框、「更多」页各行的点击与文本监听。*/
    private void bindActions() {
        b.btnAdd.setOnClickListener(v -> addBlank());
        b.btnOpenMijia.setOnClickListener(v -> openMijiaApp());
        checkCatalogQuietly();
        b.btnSortName.setOnClickListener(v -> toggleSort(1));
        b.btnSortTime.setOnClickListener(v -> toggleSort(2));
        b.btnSearch.setOnClickListener(v -> {
            boolean open = b.searchRow.getVisibility() != View.VISIBLE;
            b.searchRow.setVisibility(open ? View.VISIBLE : View.GONE);
            syncFilterChips();
            if (open) {
                b.searchBox.requestFocus();
            } else {
                b.searchBox.setText("");
                b.searchClear.setVisibility(View.GONE);
                updateSearchHit();
            }
        });
        b.searchBox.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s1, int a, int b2, int c) { }
            @Override public void onTextChanged(CharSequence s1, int a, int b2, int c) { }
            @Override public void afterTextChanged(android.text.Editable e) {
                filter = e == null ? "" : e.toString().trim();
                if (b.searchClear != null) {
                    b.searchClear.setVisibility(filter.isEmpty() ? View.GONE : View.VISIBLE);
                }
                // 150ms 内的连续输入合成一次重建；长度短时体感无差别，设备多时不掉帧
                searchUi.removeCallbacks(searchApply);
                searchUi.postDelayed(searchApply, 150L);
            }
        });
        // v548：清除按钮与总览页一致，不用再点一次「搜索」收起才清空
        b.searchClear.setOnClickListener(v -> {
            b.searchBox.setText("");
            updateSearchHit();
        });
        b.btnRoom.setOnClickListener(v -> {
            roomView = !roomView;
            syncFilterChips();
            adapter.reload();
        });
        b.batchExit.setOnClickListener(v -> exitSelection());
        b.batchAll.setOnClickListener(v -> {
            if (cfg == null) return;
            if (selected.size() == cfg.devices.size()) selected.clear();
            else for (SimDevice d : cfg.devices) selected.add(d.did);
            if (selected.isEmpty()) selectionMode = false;
            refreshBatchBar();
            adapter.notifyItemRangeChanged(0, adapter.getItemCount());
        });
        b.batchRoom.setOnClickListener(v -> batchChangeRoom());
        b.batchOn.setOnClickListener(v -> batchEnable(true));
        b.batchOff.setOnClickListener(v -> batchEnable(false));
        b.batchReset.setOnClickListener(v -> batchReset());
        b.batchExport.setOnClickListener(v -> batchExport());
        b.batchDelete.setOnClickListener(v -> batchDelete());
        b.undoDo.setOnClickListener(v -> doUndo());
        b.undoClose.setOnClickListener(v -> b.undoBar.setVisibility(View.GONE));
        updateSortButtons();   // 开局不排序：两颗都是空闲态，列表就是配置里存的原顺序

        // 「更多」页：状态块、总开关下面就是原来 ⋮ 菜单的逐行入口
        b.rowShellCommand.setOnClickListener(v ->
                startActivity(new Intent(this, ShellCommandActivity.class)));
        b.rowIrShellCommand.setOnClickListener(v ->
                startActivity(new Intent(this, IrShellCommandActivity.class)));
        b.rowHealth.setOnClickListener(v ->
                startActivity(new Intent(this, HealthActivity.class)));
        b.rowHaOverview.setOnClickListener(v ->
                startActivity(new Intent(this, HaOverviewActivity.class)));
        b.rowHaSettings.setOnClickListener(v ->
                HaSettingsSheet.show(this, cfg, this::persist, () -> persistQuiet(), this::refreshStatus));
        b.rowMoreSwitches.setOnClickListener(v -> GlobalSwitches.show(this, this::refreshStatus));
        b.rowRestorePrevious.setOnClickListener(v -> restorePreviousConfig());
        b.rowRestartScope.setOnClickListener(v -> confirmRestartScope());
        b.rowCheckUpdate.setOnClickListener(v -> checkUpdate());
        b.rowUsageAbout.setOnClickListener(v -> showUsageAbout());
        b.rowImportConfig.setOnClickListener(v -> {
            // 文件 / 剪贴板共用同一套识别逻辑，入口原来拆成两个菜单项，这里合成一步
            Ui.list(this, "从哪里导入", new String[]{"从文件", "从剪贴板"}, (d, which) -> {
                if (which == 0) importLauncher.launch("application/json");
                else importFromClipboard();
            });
        });
        // v555：导出入口收成一个「导出中心」：先选范围，再选落点，避免首页/批量/更多三处的
        // 导出各说各话；语音指令表和历史流水也在这里统一分流。
        b.rowExportConfig.setOnClickListener(v -> Ui.list(this, "导出什么", new String[]{
                "全部设备配置",
                "到列表里多选（批量导出）",
                "语音指令表"}, (d, which) -> {
            if (which == 1) {
                if (cfg == null || cfg.devices.isEmpty()) {
                    Toasts.show(this, "还没有设备可以导出");
                    return;
                }
                showPage(BottomTabs.TAB_DEVICES, true);
                enterSelection(cfg.devices.get(0).did);
                Toasts.show(this, "勾选要导出的设备，再点底部批量栏的「导出」");
                return;
            }
            if (which == 2) {
                showPage(BottomTabs.TAB_VOICE, true);
                Toasts.show(this, "语音指令表在「语音」页，可逐条复制或导出");
                return;
            }
            Ui.list(this, "导出到哪里", new String[]{
                    "保存到文件 · 脱敏（分享用）",
                    "保存到文件 · 完整（自己备份）",
                    "复制到剪贴板 · 脱敏",
                    "复制到剪贴板 · 完整"}, (d2, dest) -> {
                boolean redact = dest < 2 ? dest == 0 : dest == 2;
                exportRedacted = redact;
                if (dest < 2) {
                    exportLauncher.launch("mijia-devicesim-config-" + UiBackend.stamp()
                            + (redact ? "-shared" : "-backup") + ".json");
                } else {
                    copyConfig(redact);
                }
            });
        }));

        b.switchInject.setOnCheckedChangeListener((v, checked) -> {
            if (cfg == null || cfg.injectEnabled == checked) return;
            cfg.injectEnabled = checked;
            persist();
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (tabs != null) tabs.show(); // 从别的 tab 回来先让浮条露出来
        // 语音页的回前台重画（含诊断轮询）；别的页不受影响
        if (tabs != null && tabs.currentTab() == BottomTabs.TAB_VOICE && voicePage != null) {
            voicePage.onShown();
        }
        // 界面能显示 = 模块进程活着；趁这个窗口喊米家把配置重读一遍
        UiBackend.wakeHost(this);
        loadAndRefresh();
        syncRemovedFromHost();
        startStatusPoll();
    }

    @Override
    protected void onPause() {
        if (voicePage != null) voicePage.onHidden();
        super.onPause();
        stopStatusPoll();
    }

    @Override
    protected void onDestroy() {
        stopStatusPoll();
        // 页面销毁后不该再有回调落进来：refreshStatusSoon() 的两个复位检查（2s/6s）、
        // 设备库静默检查（4s）都还在队列里，按 token=null 一次清空这个 Handler。
        if (statusTickHandler != null) statusTickHandler.removeCallbacksAndMessages(null);
        searchUi.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    /** 从米家/小爱切回来时立刻对一次，不必等下一个 3 秒节拍。*/
    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) pollStatusOnce();
    }

    /* ---------- 状态卡：前台轮询 ---------- */

    private void startStatusPoll() {
        if (statusTickHandler == null) statusTickHandler = new Handler(Looper.getMainLooper());
        if (statusTick == null) {
            statusTick = new Runnable() {
                @Override
                public void run() {
                    pollStatusOnce();
                    if (statusTickHandler != null) {
                        statusTickHandler.postDelayed(this, STATUS_POLL_MS);
                    }
                }
            };
        }
        statusTickHandler.removeCallbacks(statusTick);
        statusTickHandler.postDelayed(statusTick, STATUS_POLL_MS);
        pollStatusOnce();   // 进来先对一次，别让用户盯着旧结论等 3 秒
    }

    private void stopStatusPoll() {
        if (statusTickHandler != null && statusTick != null) {
            statusTickHandler.removeCallbacks(statusTick);
        }
    }

    /** 两秒、六秒后再各对一次：重启动作是异步的，报上来的信号会晚一步。*/
    private void refreshStatusSoon() {
        if (statusTickHandler == null) statusTickHandler = new Handler(Looper.getMainLooper());
        statusTickHandler.postDelayed(this::pollStatusOnce, 2000L);
        statusTickHandler.postDelayed(this::pollStatusOnce, 6000L);
    }

    /**
     * 记下「刚刚重启过」：状态卡立刻改口径为「已重启，打开即生效」，
     * 而不是继续拿上一次进程留下的报告说「已生效」。
     * 米家那边一旦重新上报（capturedAt 晚于这个时刻），判定自动恢复正常。
     */
    private void markRestarted() {
        try {
            restartAt = System.currentTimeMillis();
            getPreferences(MODE_PRIVATE).edit().putLong(KEY_RESTART_AT, restartAt).apply();
        } catch (Throwable t) {
            Log.w("记录重启时刻失败: " + t);
        }
        pollStatusOnce();
        refreshStatusSoon();
    }

    /**
     * 一次状态对账：重算文本，只在「和屏幕上的字不一样」时替换。
     *
     * <p>不重排列表、不重建适配器 —— 设备台数、房间分组只跟随配置变化，轮询不碰它们。
     * 读的是本模块自己的 Provider（同进程），不是跨进程调用，主线程做没有 ANR 风险。
     */
    private void pollStatusOnce() {
        if (isFinishing() || b == null || b.statusText == null) return;
        try {
            String text = composeStatusText();
            if (!text.contentEquals(b.statusText.getText())) {
                b.statusText.setText(text);
            }
        } catch (Throwable t) {
            Log.w("状态卡轮询失败: " + t);
        }
    }

    /* ---------- 米家侧删除反向同步 ---------- */

    /**
     * 米家界面删掉假设备后，hook 会写一条墓碑；这里读到就确认一次，把本地配置同步掉。
     * 官方语义：删除 = 云端解绑，关联自动化会失效，所以文案要写清楚。
     */
    private void syncRemovedFromHost() {
        if (cfg == null) return;
        try {
            String json = ConfigChannel.readRemoved(this);
            if (json == null) return;
            JSONArray arr = new JSONArray(json);
            final java.util.List<SimDevice> hits = new java.util.ArrayList<>();
            StringBuilder names = new StringBuilder();
            for (int i = 0; i < arr.length(); i++) {
                String did = arr.optString(i);
                SimDevice d = cfg.findByDid(did);
                if (d == null) continue;
                hits.add(d);
                if (names.length() > 0) names.append('\n');
                names.append(d.name).append(" / ").append(did);
            }
            // 先清空墓碑：不管用户这次选什么，都不该每次 onResume 重复弹
            ConfigChannel.writeRemoved(this, "[]");
            if (hits.isEmpty()) return;
            Ui.confirm(this, "米家侧已删除 " + hits.size() + " 台模拟设备",
                    names + "\n\n是否同步删除模块配置？删除后关联自动化会失效。",
                    "同步删除", "保留设备", () -> syncDeleteRemoved(hits), null);
        } catch (Throwable t) {
            Log.w("删除墓碑处理失败: " + t);
        }
    }

    /* ---------- 刷新 ---------- */

    /** v545：确认后同步删除米家侧已删掉的那几台（从对话框回调里抽出来，别把循环塞进 lambda）。*/
    private void syncDeleteRemoved(java.util.List<SimDevice> hits) {
        if (cfg == null || hits == null || hits.isEmpty()) return;
        for (SimDevice dev : hits) {
            cfg.devices.remove(dev);
            StateBridge.resetDevice(this, dev.did);
            VoiceRuleStore.removeForDevice(this, dev.did, dev.name);
        }
        persist();
        loadAndRefresh();
        toast("已同步删除 " + hits.size() + " 台");
    }

    private void loadAndRefresh() {
        UiBackend.ensure(this);
        cfg = UiBackend.config();
        b.switchInject.setChecked(cfg.injectEnabled);
        applyHomeRoomOrder();
        adapter.reload();
        refreshStatus();
    }

    /**
     * 底层顺序：先按家庭分，再按房间分（详见 {@link DeviceOrder}）。
     *
     * <p>什么时候动：只有「设备归属被改过」才重排——新增、删掉、改了所属家庭/房间、
     * 批量改房间、导入。单纯拖动 / 按名称时间排序不算改归属，绝不被回滚，
     * 否则用户手动摆好的顺序下次进来就散了。
     */
    private void applyHomeRoomOrder() {
        if (cfg == null) return;
        orderLayout = DeviceOrder.readLayout(this);
        Map<String, String> now = DeviceOrder.membershipOf(cfg.devices);
        if (orderMembership == null) {          // 首次进界面：只记基线，不做写入
            orderMembership = now;
            return;
        }
        if (orderMembership.equals(now)) return;
        orderMembership = now;
        if (!DeviceOrder.regroup(cfg.devices, orderLayout)) return;
        persistQuiet();
        orderMembership = DeviceOrder.membershipOf(cfg.devices);
    }

    /** 状态卡文本：纯计算，构造与轮询共用；不碰列表、不碰适配器。*/
    private String composeStatusText() {
        boolean self = UiBackend.moduleActive();
        boolean host = UiBackend.hostInjected(this);
        long hostAt = UiBackend.hostCapturedAt(this);
        int voiceN = UiBackend.voiceCaptures(this);
        boolean voiceAlive = voiceN > 0;
        // 本模块重启过米家之后，那份报告还是上一次进程留下的：capturedAt 早于重启时刻，
        // 就说明新 Hook 还没进米家进程，此时再说「已生效」是假话。
        boolean hostStale = host && restartAt > 0 && hostAt > 0 && hostAt < restartAt;
        if (hostStale) host = false;
        // 小爱那一路没有进程报告，只能按时间窗口说「已重启，打开即生效」。
        boolean inRestartWindow = restartAt > 0
                && System.currentTimeMillis() - restartAt < RESTART_TIP_WINDOW_MS;
        boolean voiceFreshTip = voiceAlive && inRestartWindow;
        boolean active = host || self || voiceAlive;
        boolean provider = UiBackend.providerAlive(this);
        boolean installed = UiBackend.targetInstalled(this);

        StringBuilder sb = new StringBuilder();
        // 第一行：模块 / 米家 / 小爱语音三路是否生效。全生效时并列一行；
        // 任一未生效就三路各占一行，并说清是「没勾作用域」「没重启」「已重启还没打开」哪一种。
        String mijiaState;
        if (host) {
            mijiaState = "已生效";
        } else if (!installed) {
            mijiaState = "未生效（未安装米家）";
        } else if (hostStale) {
            mijiaState = "已重启，打开米家即生效";
        } else {
            mijiaState = "未生效（重启作用域）";
        }
        boolean allOk = active && host && voiceAlive && !voiceFreshTip;
        if (allOk) {
            sb.append("模块：已生效　米家：已生效　小爱语音：已生效");
        } else {
            sb.append("模块：").append(active ? "已生效" : "未生效");
            sb.append('\n').append("米家：").append(mijiaState);
            sb.append('\n').append("小爱语音：").append(voiceAlive
                    ? (voiceFreshTip ? "已重启，打开小爱即生效（已有 " + voiceN + " 条）"
                                     : "已生效（" + voiceN + " 条）")
                    : "未生效（勾小爱作用域）");
        }

        // 第二行只剩保存时间：设备台数已经挪到下面功能栏那行，同一个数不在这儿再说一遍
        sb.append('\n').append("保存时间：")
                .append(UiBackend.timeText(cfg == null ? 0L : cfg.updatedAt));

        // 第三行：本机模块版本；只有与米家进程 Hook 版本不一致时才提示重启（细节在 UiBackend）
        sb.append('\n').append(UiBackend.localVersionLine(this));

        // 第四行：米家侧上报（字段不变，排版改成缩进对齐）
        sb.append('\n').append(UiBackend.hostReportLine(this));

        // 异常兜底提示：只在真出问题时追加，正常状态保持干净的四行。
        // 「未安装米家」已经并进第一行的括号里，不再单独占一行重复说。
        if (!active) sb.append('\n').append("怎么办：LSPosed 启用本模块 → 勾小爱/米家作用域 → 重启作用域。");
        else if (!provider) sb.append('\n').append(getString(R.string.msg_provider_dead));
        if (StateBridge.rootConfigShadowed()) sb.append('\n').append(getString(R.string.lbl_root_hint));
        return sb.toString();
    }

    private void refreshStatus() {
        // 文本可能已经被 3 秒轮询先写好，这里只在真的不同才替换
        String status = composeStatusText();
        if (!status.contentEquals(b.statusText.getText())) b.statusText.setText(status);

        // v449：首页只报「共 N 台」。「注入 M/N」那个比值要自己减、还要跟下面列表的行数对账，
        // 一旦不一致最容易被当成 bug（启用开关、型号有效性都能让它变），索性整条去掉。
        int enabledN = cfg.enabledDevices().size();
        // 全启用时只说总数；有停用的才补一句，少一个「（启用 N 台）」的括号
        b.deviceCount.setText(enabledN == cfg.size()
                ? "共 " + cfg.size() + " 台"
                : "共 " + cfg.size() + " 台 · 启用 " + enabledN);
        b.emptyHint.setVisibility(cfg.size() == 0 ? View.VISIBLE : View.GONE);
        b.emptyHint.setText(getString(R.string.hint_no_device)
                + (isAnyPathActive() ? "" : "\n" + getString(R.string.msg_module_inactive)));
        refreshBatchBar();
    }

    /** 三路里有没有一条是活的；空列表提示用它决定要不要补一句「去启用模块」。*/
    private boolean isAnyPathActive() {
        return UiBackend.hostInjected(this) || UiBackend.moduleActive()
                || UiBackend.voiceCaptures(this) > 0;
    }


    /**
     * 首页「打开米家」：只做字面意思——用系统 launch intent 把米家拉起来。
     * Manifest 里已声明 <queries package="com.xiaomi.smarthome">，Android 11+ 包可见性没问题。
     * 没装米家或系统没有可启动入口时给个 Toast，不抛异常、不改配置。
     */
    private void openMijiaApp() {
        Intent launch = null;
        try {
            launch = getPackageManager().getLaunchIntentForPackage("com.xiaomi.smarthome");
        } catch (Exception ignored) {
        }
        if (launch == null) {
            Toasts.show(this, "未找到米家 App");
            return;
        }
        try {
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(launch);
        } catch (Exception e) {
            Toasts.show(this, "打开米家失败：" + e.getMessage());
        }
    }

    /* ---------- 增删改 ---------- */

    /**
     * 新增：先落一条最小可用记录再进编辑器。
     * Intent 只带 did，不塞整份 JSON —— 省得 Binder 大小限制和「改了但没保存」的两份状态。
     */
    private void addBlank() {
        Set<String> taken = new HashSet<>();
        for (SimDevice d : cfg.devices) taken.add(d.did);
        SimDevice d = new SimDevice();
        d.did = SimDevice.newDid(taken);
        d.name = SimDevice.taggedName("模拟设备 " + (cfg.size() + 1), null);
        d.type = Consts.TYPE_WIFI;
        d.token = SimDevice.newToken();
        d.mac = SimDevice.newMac();
        d.sort = cfg.size() + 1;
        d.addedAt = System.currentTimeMillis();
        cfg.devices.add(d);
        pendingBlankDid = d.did;
        persist();
        openEditor(d.did);
    }

    /**
     * 编辑器没保存就回来了：那台型号还是空的半成品直接从配置里清掉。
     *
     * <p>为什么要在回来这一瞬间清：型号空的设备 Hook 侧根本不会注入（SimDevice.isValid()
     * 直接过滤），留在列表里只会让人以为「我加了设备但米家没动静」。清完配置立刻生效，
     * 列表和实际注入数量对得上。
     */
    private void dropUnsavedBlank() {
        if (pendingBlankDid == null) return;
        String did = pendingBlankDid;
        pendingBlankDid = null;
        if (cfg == null) return;
        SimDevice d = cfg.findByDid(did);
        if (d == null || d.isValid()) return;
        cfg.devices.remove(d);
        persistQuiet();
        loadAndRefresh();
        toast(getString(R.string.msg_blank_dropped));
    }

    private void openEditor(String did) {
        Intent i = new Intent(this, DeviceEditActivity.class);
        i.putExtra(DeviceEditActivity.EXTRA_DID, did);
        editorLauncher.launch(i);
    }

    private void confirmDelete(final SimDevice d) {
        Ui.confirm(this, null,
                getString(R.string.confirm_delete_title) + "\n" + d.name + " / " + d.did
                        + "\n\n删除 = 云端解绑，关联自动化会失效；删错了可点「撤销」，设备和关联口令会一起回来。",
                getString(R.string.action_delete), () -> {
                    DeviceActions.DeleteReceipt receipt = DeviceActions.delete(this, cfg, d);
                    if (receipt == null) {
                        toast("保存失败，设备没有真正删掉（配置通道不可用）");
                        return;
                    }
                    if (d.did != null && d.did.equals(pendingBlankDid)) pendingBlankDid = null;
                    final BatchUndo undo = new BatchUndo("删除「" + d.name + "」");
                    undo.restoreVoice = receipt.voiceSnapshot;
                    undo.voiceRemoved = receipt.voiceRemoved;
                    undo.removed.add(receipt.device);
                    undo.removedAt.add(receipt.index);
                    applyHomeRoomOrder();
                    refreshStatus();
                    // 删除后列表要立刻少一行：适配器持有的是 cfg.devices 的副本，不 reload 就不会变
                    adapter.reload();
                    pushUndo(undo);
                    showUndoBar();
                    restartAfterEdit("已删除「" + d.name + "」");
                });
    }

    private void showRowMenu(SimDevice d) {
        // v383：编辑模拟设备（点行直接进）、真设备转发（转发开关已在编辑页）从长按菜单移除。
        // v397：新增「导出此设备配置」，导出后可直接粘回来按 DID 增量导入。
        // v473：危险项（删除）沉到最后，常用项（复制、导出）提前，
        // 顺序＝看 → 复制 → 导 → 查历史 → 重置 → 批量 → 删
        // v549：「复制」与「复制到…」本来就是同一件事，旧入口走 copyAsNew 会绕过
        // v547 的副本编号 / 实体后缀 / 共用提醒，这里只留统一入口。
        String[] items = {
                getString(R.string.title_device_detail),
                "复制到…（新设备 / 同型号已有）",
                "导出此设备配置",
                "属性历史",
                getString(R.string.action_reset_state),
                "多选（批量操作）",
                getString(R.string.action_delete),
        };
        Ui.list(this, d.name + "\n" + d.did, items, (dialog, which) -> {
            if (which == 0) openDetail(d);
            else if (which == 1) showCopyMenu(d);
            else if (which == 2) exportDevice(d);
            else if (which == 3) showHistory(d);
            else if (which == 4) {
                if (StateBridge.resetDevice(this, d.did)) toast(getString(R.string.msg_state_reset));
            } else if (which == 5) enterSelection(d.did);
            else if (which == 6) confirmDelete(d);
        });
    }

    /**
     * v548：把「整机克隆」和「复制映射到同型号」合成一个入口 —— 两者都是「把现成配置搬给另一台」，
     * 以前一个在行菜单、一个在编辑页，用户得先想清楚走哪条路。
     */
    private void showCopyMenu(final SimDevice d) {
        String[] opts = {"新建副本（整机克隆）", "同步映射到同型号…"};
        Ui.list(this, "复制「" + d.name + "」到…", opts, (dialog, which) -> {
            if (which == 0) {
                cloneDevice(d);
            } else if (d.extra == null || d.extra.get("haMap") == null
                    || d.extra.get("haMap").trim().isEmpty()) {
                toast("这台还没有 HA 映射，先到编辑页配好再复制");
            } else {
                Intent i = new Intent(this, DeviceEditActivity.class);
                i.putExtra(DeviceEditActivity.EXTRA_DID, d.did);
                i.putExtra(DeviceEditActivity.EXTRA_AUTO_HA_COPY, true);
                editorLauncher.launch(i);
            }
        });
    }

    /**
     * v546：整台克隆 —— 型号、房间、初始属性、HA 映射都带走，DID / 令牌 / MAC 重新生成。
     *
     * <p>以前同型号配十几台要一台台新增、再对着第一台抄一遍。这里克隆完直接进编辑页，
     * 改个名字和房间即可落库。</p>
     */
    private void cloneDevice(final SimDevice src) {
        if (src == null) return;
        CloneDeviceDialog.show(this, cfg, src, created -> {
            if (created.isEmpty()) return;
            loadAndRefresh();
            if (created.size() == 1) {
                openEditor(created.get(0).did);
            } else {
                toast("已克隆 " + created.size() + " 台「"
                        + SimDevice.plainName(src.name, src.model) + "」");
            }
        });
    }

    /** 单设备配置导出：复制到剪贴板，粘回来即按 DID 判定新增/覆盖/跳过。 */
    private void exportDevice(final SimDevice d) {
        askRedaction(redact -> {
            try {
                JSONObject o = d.toJson();
                if (redact) o.put("token", "***REDACTED***");
                String json = o.toString(2);
                UiKit.copy(this, json, "复制失败：没有内容", "米家单设备配置",
                        "已复制「" + (d.name.isEmpty() ? d.model : d.name)
                                + "」配置到剪贴板" + (redact ? "（令牌已脱敏）" : "（完整）"));
            } catch (Throwable t) {
                toast("复制失败：" + t.getMessage());
            }
        });
    }

    /* ---------- 属性历史（本地 SDS） ---------- */

    private void showHistory(SimDevice d) {
        DeviceHistoryDialog.show(this, d);
    }

    private static final String UPDATE_API =
            "https://api.github.com/repos/shinnaluo/MIJIA-device-simluate/releases/latest";
    private static final String RELEASES_URL =
            "https://github.com/shinnaluo/MIJIA-device-simluate/releases";

    /**
     * v555：应用内检查更新 —— 以前只能去仓库手动看，装完就不知道有没有新版。
     * 只读 GitHub 的 latest release；镜像/内网下载仍点「打开 Releases」走浏览器。
     */
    private void checkUpdate() {
        toast("正在检查更新…");
        new Thread(() -> {
            String body = null;
            int code = 0;
            HttpURLConnection conn = null;
            try {
                conn = (HttpURLConnection) new URL(UPDATE_API).openConnection();
                conn.setConnectTimeout(8000);
                conn.setReadTimeout(8000);
                conn.setRequestProperty("Accept", "application/vnd.github+json");
                conn.setRequestProperty("User-Agent", "MijiaDeviceSim");
                code = conn.getResponseCode();
                InputStream in = code >= 200 && code < 300 ? conn.getInputStream() : conn.getErrorStream();
                if (in != null) {
                    ByteArrayOutputStream out = new ByteArrayOutputStream();
                    byte[] buf = new byte[4096];
                    int n;
                    while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                    body = new String(out.toByteArray(), "UTF-8");
                }
            } catch (Throwable t) {
                body = "{\"error\":\"" + t.getClass().getSimpleName() + "\"}";
            } finally {
                if (conn != null) conn.disconnect();
            }
            final String text = body == null ? "" : body;
            final int http = code;
            runOnUiThread(() -> {
                if (http == 404) {
                    Ui.confirm(this, "还没有 Release",
                            "仓库目前没有发布 Release，可以打开 Releases 页看提交记录。",
                            "打开 Releases", "稍后", () -> openReleases(), null);
                    return;
                }
                if (text.isEmpty() || text.startsWith("{\"error\"")) {
                    toast("检查更新失败：" + (text.isEmpty() ? "空响应" : "网络不可达"));
                    return;
                }
                try {
                    JSONObject o = new JSONObject(text);
                    String tag = o.optString("tag_name", "").trim();
                    String name = o.optString("name", tag).trim();
                    String url = o.optString("html_url", RELEASES_URL).trim();
                    String label = name.isEmpty() ? tag : name;
                    int remote = versionCodeOf(tag + " " + name);
                    if (remote > 0 && remote <= BuildConfig.VERSION_CODE) {
                        toast("已是最新（" + BuildConfig.VERSION_NAME + "）");
                        return;
                    }
                    Ui.confirm(this, "发现新版本 " + (tag.isEmpty() ? label : tag),
                            (label.isEmpty() ? "" : label + "\n\n")
                                    + "当前：" + BuildConfig.VERSION_NAME,
                            "打开 Releases", "稍后", () -> openUrl(url), null);
                } catch (Throwable t) {
                    toast("检查更新失败：返回内容不是 Release");
                }
            });
        }, "update-check").start();
    }

    /** 从 tag/标题里挑最大的 v 号数字（v555 / 1.26.1212-v555）。*/
    private static int versionCodeOf(String s) {
        if (s == null) return 0;
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("v?(\\d{3,})").matcher(s);
        int best = 0;
        while (m.find()) {
            try {
                best = Math.max(best, Integer.parseInt(m.group(1)));
            } catch (Throwable ignored) {
            }
        }
        return best;
    }

    private void openReleases() {
        openUrl(RELEASES_URL);
    }

    private void openUrl(String url) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
        } catch (Throwable t) {
            toast("没有可打开链接的应用");
        }
    }

    /** 详情页只认型号和名字：字段从型号库快照里现查，不依赖配置里存了什么。*/
    private void openDetail(SimDevice d) {
        if (d == null) return;
        pendingDetailDevice = d;
        pendingDetailIndex = cfg == null ? -1 : cfg.devices.indexOf(d);
        Intent i = new Intent(this, DeviceDetailActivity.class);
        i.putExtra(DeviceDetailActivity.EXTRA_MODEL, d.model);
        i.putExtra(DeviceDetailActivity.EXTRA_NAME, d.name);
        i.putExtra(DeviceDetailActivity.EXTRA_DID, d.did);
        detailLauncher.launch(i);
    }

    /* ---------- 排序 ---------- */

    /** 名称按中文拼音比，不按码位。*/
    private final java.text.Collator coll = java.text.Collator.getInstance(java.util.Locale.CHINA);

    private String nameOf(SimDevice d) {
        String n = d.name == null ? "" : d.name.trim();
        return n.isEmpty() ? "(未命名)" : n;
    }

    /** 老配置没有 addedAt（0），统一当最早的一批，按原 sort 兜底。*/
    private long addedAtOf(SimDevice d) {
        return d.addedAt > 0 ? d.addedAt : 0L;
    }

    /** 首页排序：0 = 不排序（配置里存的原始顺序），1 = 名称，2 = 时间（加入时间）。
     *  一颗按钮点一下正序、再点倒序、第三下取消排序回到原顺序；换了另一颗就按那颗的正序来。
     *  默认 0：配置本来就是按加入先后存的，一进来就是原顺序，两颗按钮都不亮。*/
    private int sortField = 0;
    private boolean sortDesc = false;
    /** 开始排序前的顺序（did 序列）：排序是立刻落库的，不先记一份，第三次点取消就没得还原。*/
    private List<String> orderBeforeSort;

    private void toggleSort(int field) {
        if (cfg == null || cfg.devices.isEmpty()) return;
        if (sortField != field) {
            // 从「不排序」或另一颗切过来：先记原顺序（已经在排序里换字段就不重记），这颗从正序开始
            if (sortField == 0) orderBeforeSort = didsOf(cfg.devices);
            sortField = field;
            sortDesc = false;
        } else if (!sortDesc) {
            sortDesc = true;
        } else {
            // 第三下：取消排序，恢复成点排序之前那份顺序
            sortField = 0;
            sortDesc = false;
            restoreOrderBeforeSort();
            updateSortButtons();
            return;
        }
        List<SimDevice> ordered = new ArrayList<>(cfg.devices);
        if (field == 1) {
            ordered.sort((x, y) -> coll.compare(nameOf(x), nameOf(y)));
        } else {
            ordered.sort((x, y) -> {
                int c = Long.compare(addedAtOf(x), addedAtOf(y));
                return c != 0 ? c : Integer.compare(x.sort, y.sort);
            });
        }
        if (sortDesc) Collections.reverse(ordered);
        updateSortButtons();
        applyOrder(ordered);
    }

    private List<String> didsOf(List<SimDevice> list) {
        List<String> dids = new ArrayList<>(list.size());
        for (SimDevice d : list) dids.add(d.did);
        return dids;
    }

    /** 照快照把顺序摆回去：快照里没有的设备（排序期间新加的）按当前顺序补在最后。*/
    private void restoreOrderBeforeSort() {
        List<String> snapshot = orderBeforeSort;
        orderBeforeSort = null;
        if (snapshot == null || snapshot.isEmpty()) {
            adapter.reload();
            return;
        }
        Map<String, SimDevice> byDid = new HashMap<>();
        for (SimDevice d : cfg.devices) byDid.put(d.did, d);
        List<SimDevice> restored = new ArrayList<>(cfg.devices.size());
        for (String did : snapshot) {
            SimDevice d = byDid.remove(did);
            if (d != null) restored.add(d);
        }
        for (SimDevice d : cfg.devices) {
            if (byDid.containsKey(d.did)) restored.add(byDid.get(d.did));
        }
        applyOrder(restored);
    }

    /** 字眼固定「名称 / 时间」，方向交给右边那颗固定 12dp 的双箭头，按钮宽度不跟着跳。*/
    private void updateSortButtons() {
        b.btnSortName.setText(R.string.sort_name);
        b.btnSortTime.setText(R.string.sort_time);
        setSortIcon(b.btnSortName, sortField == 1);
        setSortIcon(b.btnSortTime, sortField == 2);
        syncFilterChips();
    }

    /** 分段控件选中态：名称/时间看 sortField，房间看 roomView，搜索看搜索框是否展开。
     *  选中段亮淡绿底 + 深绿字，未选中段透明只留水波 —— 四段在同一颗胶囊里看不出边界，
     *  所以必须有明确的「哪个是开着的」。*/
    private void syncFilterChips() {
        styleChip(b.btnSortName, sortField == 1);
        styleChip(b.btnSortTime, sortField == 2);
        styleChip(b.btnRoom, roomView);
        styleChip(b.btnSearch, b.searchRow.getVisibility() == View.VISIBLE);
    }

    private void styleChip(TextView v, boolean on) {
        // v450 起选中态是绿色实心 + 白字（与「新增设备」同款）；v451 把皮肤收进 UiKit，
        // 首页和设备选择器不再各写一份。
        UiKit.chip(v, on, R.drawable.bg_pill_ripple, R.color.ink);
    }

    /** 正在排序的那颗：正序亮上箭头、倒序亮下箭头；没参与的上下都淡，形状占位照留。*/
    private void setSortIcon(TextView v, boolean active) {
        int icon = !active ? R.drawable.ic_sort_idle
                : (sortDesc ? R.drawable.ic_sort_desc : R.drawable.ic_sort_asc);
        // 选中段是绿色实心底，墨色箭头压上去几乎看不见 —— 选中态把图标刷白，
        // 图标自带的 alpha 差异（一颗实心一颗淡）保留，方向仍然分得清。
        UiKit.tintIcon(v, icon, active);
    }

    /** 排完立刻落库：界面顺序就是注入顺序（sort 重新编号）。
     *  排序只影响显示/注入顺序，动作本身就是即时可见的，不再弹 toast 挡住列表。*/
    private void applyOrder(List<SimDevice> ordered) {
        cfg.devices.clear();
        cfg.devices.addAll(ordered);
        persistQuiet();
        adapter.reload();
    }

    /* ---------- 保存 ---------- */

    /** 拖完/删完按当前顺序重排 sort：注入顺序就是界面顺序，看得见的就是生效的。*/
    private void resequence() {
        for (int i = 0; i < cfg.devices.size(); i++) cfg.devices.get(i).sort = i + 1;
    }

    private void persist() {
        resequence();
        toast(getString(UiBackend.save(this, cfg) ? R.string.msg_saved : R.string.msg_save_failed));
        refreshStatus();
    }

    /** 界面自己收尾的清理（比如删掉没填完的半成品）：写进去就行，别再弹「已保存」打扰。*/
    private boolean persistQuiet() {
        resequence();
        return UiBackend.save(this, cfg);
    }

    /**
     * 归属会变的落库（改房间/删设备/撤销）：存完顺手把「家庭 → 房间」顺序理一遍，
     * 不然改完房间那台设备还赖在原来的位置，用户得重启界面才看得到挪动。
     */
    private boolean persistQuietOrdered() {
        boolean ok = persistQuiet();
        if (ok) applyHomeRoomOrder();
        return ok;
    }

    private void toast(String s) {
        Toasts.show(this, s);
    }

    /**
     * 启动后静默看一眼设备库有没有新版：只拉头部比时间戳，不下载不安装。
     * 有新版就在设备库入口挂一行提示，让人知道该点进去了；没网就什么也不做。
     */
    private void checkCatalogQuietly() {
        if (catalogChecked) {
            showCatalogBadge();
            return;
        }
        if (!CatalogUpdater.checkOnStart(this)) return;
        // 延后几秒再动：别和首屏加载、钩子装配抢 IO
        searchUi.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (isFinishing() || isDestroyed()) return;
                new Thread(() -> {
                    try {
                        DeviceCatalog.load(MainActivity.this); // 顺带把本地目录装起来，才能比 ts
                        CatalogUpdater.quietCheck(MainActivity.this);
                    } catch (Throwable ignored) {
                    }
                    catalogChecked = true;
                    runOnUiThread(MainActivity.this::showCatalogBadge);
                }, "catalog-quiet-check").start();
            }
        }, 4000L);
        showCatalogBadge();
    }

    /** 有新版才挂标记；已经是最新就把标记摘掉，不留一个假的「有新版」。*/
    private void showCatalogBadge() {
        if (b == null || isFinishing() || tabs == null) return;
        long remote = CatalogUpdater.knownRemoteTs(this);
        DeviceCatalog cur = DeviceCatalog.cached();
        long local = cur == null ? 0L : cur.stamp();
        if (remote <= 0 || local <= 0 || remote <= local) {
            tabs.setLibraryBadge(null);
            return;
        }
        long days = (remote - local) / 86400L;
        tabs.setLibraryBadge(days <= 0 ? "有新版" : "新 " + days + " 天");
    }

    /**
     * 恢复上一版配置：每次保存前都会在私有目录留一份旧内容，
     * 这里把那份写回去。做的是整表回滚，所以要先把设备数报清楚再确认。
     */
    private void restorePreviousConfig() {
        final int now = cfg == null ? 0 : cfg.devices.size();
        // v472：备份从 1 代改成 3 代，先让用户挑退回到哪一版
        final java.util.List<java.io.File> files =
                com.mijia.devicesim.core.ConfigRepository.backupFiles(this);
        if (files.isEmpty()) {
            toast("还没有上一版：改过设备并保存一次之后就会留一份");
            return;
        }

        String[] labels = new String[files.size()];
        for (int i = 0; i < files.size(); i++) {
            java.io.File f = files.get(i);
            labels[i] = (i == 0 ? "最新一版" : "更早一版") + " · "
                    + TimeFmt.shortDateTime(f.lastModified())
                    + " · " + Math.max(1, (int) (f.length() / 1024)) + " KB";
        }
        Ui.list(this, "恢复哪一版配置", labels, (d, which) -> confirmRestore(files.get(which), now));
    }

    private void confirmRestore(final java.io.File file, int now) {
        Ui.confirm(this, "恢复这版配置",
                "恢复会用那份整体替换当前 " + now + " 台设备（房间、开关、别名之外的映射都按旧版），"
                        + "当前这版会先被存成新的上一版，需要时还能再恢复回来。",
                "恢复", () -> {
                    int n = com.mijia.devicesim.core.ConfigRepository.restoreBackupFile(this, file);
                    if (n < 0) {
                        toast("恢复失败：读不到备份或配置通道不可用");
                        return;
                    }
                    loadAndRefresh();
                    restartAfterEdit("已恢复上一版（" + n + " 台）");
                });
    }

    /* ---------- 重启 ---------- */

    /**
     * 模块升级后自动「热重启」作用域：仅当版本号变化时强制执行一次，
     * 把米家/小爱的旧进程干掉，下次打开就加载新 Hook，不再需要手动点菜单。
     *
     * <p>版本号先落盘再重启，避免杀进程后再次进入时重复触发；
     * 首次安装（没有旧版本记录）不打扰，只有覆盖升级才走。
     */
    private void autoRestartOnUpgrade() {
        try {
            final String KEY_LAST_VERSION = "last_module_version";
            android.content.SharedPreferences sp = getPreferences(MODE_PRIVATE);
            int last = sp.getInt(KEY_LAST_VERSION, -1);
            int cur = BuildConfig.VERSION_CODE;
            sp.edit().putInt(KEY_LAST_VERSION, cur).apply();
            if (last <= 0 || last == cur) return;   // 首次安装 / 同版本：不做任何事

            toast("模块已更新，正在自动重启作用域…");
            new Thread(() -> {
                ProcessRestarter.Result r = ProcessRestarter.restartAll();
                runOnUiThread(() -> {
                    toast(r.ok
                            ? "已重启作用域，下次打开加载新版本"
                            : "自动重启未完成：" + r.message);
                    if (r.ok) markRestarted();
                });
            }, "auto-restart-on-upgrade").start();
        } catch (Throwable ignored) {
            // 自动重启只是便利项，失败绝不能影响模块正常打开
        }
    }

    /** 重启作用域：不按应用拆分，LSPosed 里勾了哪些宿主就一次全停。 */
    private void confirmRestartScope() {
        new AlertDialog.Builder(this)
                .setTitle("重启作用域")
                .setMessage("强制停止你在 LSPosed 里勾选的作用域进程（米家、小爱、万能遥控），"
                        + "不会自动打开应用；下次打开才加载新 Hook，米家还会重扫一遍真设备清单。\n\n"
                        + "改完任意配置或装新版后用。未保存的编辑不会丢失，需要 root 授权。继续？")
                .setPositiveButton("重启", (d, w) -> restartScope())
                .setNegativeButton(Ui.cancelText(this), null)
                .show();
    }

    private void restartScope() {
        toast("正在重启作用域…");
        new Thread(() -> {
            final ProcessRestarter.Result r = ProcessRestarter.restartAll();
            runOnUiThread(() -> {
                toast(r.ok ? "已重启作用域，下次打开生效" : r.message);
                if (r.ok) markRestarted();
            });
        }, "restart-scope").start();
    }

    /**
     * v478：改完配置直接重启作用域，省掉「再点一次菜单」这一步。
     * 界面进程不受影响（只停作用域内的宿主），所以在操作完成处就能直接调；
     * done 传 null 表示不重复播报操作结果，只报重启结果。
     */
    private void restartAfterEdit(final String done) {
        if (done != null) toast(done);
        new Thread(() -> {
            final ProcessRestarter.Result r = ProcessRestarter.restartAll();
            runOnUiThread(() -> {
                if (r.ok) {
                    toast("已重启作用域，下次打开生效");
                    markRestarted();
                } else {
                    toast("自动重启未完成：" + r.message + " 请手动重启作用域");
                }
            });
        }, "restart-after-edit").start();
    }

    /** 使用说明 + 关于 合并成一页：上半使用说明，下半版本 / 更新日志 / 仓库入口。 */
    private void showUsageAbout() {
        View view = LayoutInflater.from(this).inflate(R.layout.dialog_about, null, false);
        ((TextView) view.findViewById(R.id.about_title)).setText("使用说明与关于");
        TextView version = view.findViewById(R.id.about_version);
        version.setText(getString(R.string.about_version_short,
                BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE));
        fillChangelog(view.findViewById(R.id.about_log_title), view.findViewById(R.id.about_log_body));
        TextView url = view.findViewById(R.id.about_repo_url);
        url.setText(Consts.REPO_URL.replaceFirst("^https?://", ""));
        TextView upstreamUrl = view.findViewById(R.id.about_upstream_url);
        upstreamUrl.setText(Consts.UPSTREAM_REPO_URL.replaceFirst("^https?://", ""));

        LinearLayout card = (LinearLayout) ((ViewGroup) view).getChildAt(0);
        TextView usageTitle = new TextView(this);
        usageTitle.setText("使用说明");
        Ui.textSize(usageTitle, 15f);
        usageTitle.getPaint().setFakeBoldText(true);
        usageTitle.setTextColor(ContextCompat.getColor(this, R.color.ink));
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tp.topMargin = Ui.dp(this, 14);
        usageTitle.setLayoutParams(tp);
        TextView usageBody = new TextView(this);
        usageBody.setText(R.string.usage_text);
        Ui.textSize(usageBody, 13f);
        usageBody.setLineSpacing(Ui.dp(this, 4), 1.05f);
        usageBody.setTextColor(ContextCompat.getColor(this, R.color.ink));
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bp.topMargin = Ui.dp(this, 6);
        usageBody.setLayoutParams(bp);
        int at = card.indexOfChild(version) + 1;
        card.addView(usageTitle, at);
        card.addView(usageBody, at + 1);

        NestedScrollView scroll = new NestedScrollView(this);
        scroll.addView(view, new NestedScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        AlertDialog dlg = new AlertDialog.Builder(this).setView(scroll).create();
        view.findViewById(R.id.about_repo_row).setOnClickListener(
                v -> openUrl(Consts.REPO_URL, R.string.msg_repo_copied));
        view.findViewById(R.id.about_upstream_row).setOnClickListener(
                v -> openUrl(Consts.UPSTREAM_REPO_URL, R.string.msg_upstream_copied));
        view.findViewById(R.id.about_close).setOnClickListener(v -> dlg.dismiss());
        Ui.glassWindow(dlg);
        dlg.show();
    }

    /**
     * 填「更新日志」独立滚动块：最多列最近 {@link #CHANGELOG_SHOWN} 条，
     * 每条先一行「版本号 + 日期」（加粗、主题绿），下面缩进列条目。
     * 读不到或为空时只在块内提示，不动标题，不抛给用户。
     */
    private void fillChangelog(TextView title, TextView body) {
        InputStream in = null;
        try {
            in = getAssets().open("changelog.json");
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            JSONArray list = new JSONArray(new String(out.toByteArray(), "UTF-8"));
            if (list.length() == 0) {
                title.setText(R.string.about_changelog_title);
                body.setText(R.string.about_changelog_missing);
                return;
            }
            int shown = Math.min(list.length(), CHANGELOG_SHOWN);
            SpannableStringBuilder sb = new SpannableStringBuilder();
            for (int i = 0; i < shown; i++) {
                JSONObject entry = list.getJSONObject(i);
                if (sb.length() > 0) sb.append("\n\n");
                int headFrom = sb.length();
                sb.append(entry.optString("label"));
                String date = entry.optString("date");
                if (!date.isEmpty()) sb.append("  ").append(date);
                int accent = ContextCompat.getColor(this, R.color.accent_deep);
                sb.setSpan(new StyleSpan(Typeface.BOLD), headFrom, sb.length(),
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                sb.setSpan(new ForegroundColorSpan(accent), headFrom, sb.length(),
                        Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                JSONArray items = entry.optJSONArray("items");
                for (int j = 0; items != null && j < items.length(); j++) {
                    sb.append("\n• ").append(items.getString(j));
                }
            }
            title.setText(R.string.about_changelog_title);
            body.setText(sb);
        } catch (Exception ex) {
            Log.w("读取更新日志失败：" + ex);
            title.setText(R.string.about_changelog_title);
            body.setText(R.string.about_changelog_missing);
        } finally {
            try {
                if (in != null) in.close();
            } catch (Exception ignored) {
            }
        }
    }

    /** 打开仓库地址（本 fork 或上游）；没有浏览器就直接复制，并给出对应提示。 */
    private void openUrl(String target, int copiedMsgRes) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(target)));
        } catch (Exception ex) {
            Log.w("没有能打开仓库地址的应用，改为复制：" + ex);
            copyUrl(target, copiedMsgRes);
        }
    }

    private void copyUrl(String target, int copiedMsgRes) {
        UiKit.copy(this, target, "没有可复制的链接", "GitHub", getString(copiedMsgRes));
    }

    /**
     * 文件导入：v397 起与剪贴板共用识别逻辑。
     * 整份配置、单台设备 JSON、haMap 数组都能直接读，后续统一按 DID 增量合并。
     */
    private void doImport(Uri uri) {
        if (uri == null) return;
        // 上一次导入没走完就取消时可能留着待还原的附属数据，别串到这一次
        pendingExtras = null;
        String text = UiBackend.readText(this, uri);
        ClipCandidate c = text == null ? null : recognizeClipboard(text);
        if (c == null || c.kind == ClipCandidate.NONE) {
            toast(getString(R.string.msg_import_failed));
            return;
        }
        actOnCandidate(c);
    }

    /** 导入脱敏配置时先打招呼：令牌要自己补回去，否则 HA 会 401。*/
    private void confirmImport(SimConfig parsed, boolean redacted) {
        if (!redacted) {
            applyMerge(planMerge(parsed, false), false);
            return;
        }
        Ui.confirm(this, "这份配置是脱敏版",
                "HA 令牌和设备 token 被打码成 ***REDACTED***，导入后需要到「HA 连接设置」重新填令牌，"
                        + "否则小爱发 HA 会 401。设备清单、别名、转发规则都正常导入。继续？",
                "继续导入", null, () -> applyMerge(planMerge(parsed, true), true), null);
    }

    private void doExport(Uri uri) {
        if (uri == null) return;
        String json = exportJson(exportRedacted);
        boolean ok = UiBackend.writeText(this, uri, json);
        toast(getString(ok ? R.string.msg_exported : R.string.msg_export_failed)
                + (exportRedacted ? "（令牌已脱敏，分享用）" : "（完整备份）"));
    }

    private boolean exportRedacted = true;
    /** 待还原的附属数据，由 actOnCandidate 从导入的 JSON 里拿出来，applyMerge 落地后消费。*/
    private JSONObject pendingExtras;

    /** 导出前问一句：脱敏（发给别人求助）/ 完整（自己留底）。默认脱敏，避免令牌泄露。*/
    private void askRedaction(java.util.function.Consumer<Boolean> then) {
        new AlertDialog.Builder(this)
                .setTitle("导出配置：要脱敏吗？")
                .setMessage("脱敏（推荐分享）：HA 令牌、设备 token 打码，发给别人求助不会泄露密钥。\n\n"
                        + "完整（自己备份）：保留令牌，恢复时不用重新填，但别外传。")
                .setPositiveButton("脱敏（分享用）", (d, w) -> then.accept(true))
                .setNegativeButton("完整（备份用）", (d, w) -> then.accept(false))
                .setNeutralButton(android.R.string.cancel, null)
                .show();
    }

    /* ---------- 剪贴板导入 / 导出 ---------- */

    /** 剪贴板里识别出来的东西：整份配置 / 单台设备 / haMap 映射数组。 */
    private static final class ClipCandidate {
        static final int NONE = 0, CONFIG = 1, DEVICE = 2, MAP = 3;
        int kind = NONE;
        SimConfig config;
        SimDevice device;
        String mapJson;
        String configRaw;
        String raw;
        /** 完整备份里带的附属数据（语音指令表 / 房间 / 真设备绑定）；老备份没有这个键。*/
        JSONObject extras;
    }

    private String readClipboardText() {
        return UiKit.readClipboard(this);
    }

    /** 容忍 ```json 代码块和前后说明文字：只取第一个 { 或 [ 到最后一个 } 或 ]。 */
    private static String stripFences(String raw) {
        if (raw == null) return null;
        String t = raw.trim();
        if (t.startsWith("```")) {
            int nl = t.indexOf('\n');
            if (nl > 0) t = t.substring(nl + 1);
            int end = t.lastIndexOf("```");
            if (end > 0) t = t.substring(0, end);
        }
        return t.trim();
    }

    /** 智能识别剪贴板内容，返回识别结果（NONE = 没认出来）。 */
    private ClipCandidate recognizeClipboard(String raw) {
        ClipCandidate c = new ClipCandidate();
        String text = stripFences(raw);
        c.raw = text;
        if (text == null || text.isEmpty()) return c;
        int brace = text.indexOf('{'), brack = text.indexOf('[');
        int start;
        if (brace >= 0 && (brack < 0 || brace < brack)) start = brace;
        else if (brack >= 0) start = brack;
        else return c;
        int end = Math.max(text.lastIndexOf('}'), text.lastIndexOf(']'));
        if (end <= start) return c;
        String json = text.substring(start, end + 1);
        try {
            if (json.charAt(0) == '{') {
                JSONObject o = new JSONObject(json);
                if (o.has("devices") && (o.has("version") || o.has("haEnabled") || o.has("injectEnabled"))) {
                    SimConfig parsed = SimConfig.parse(json);
                    if (parsed != null && parsed.size() > 0) {
                        c.kind = ClipCandidate.CONFIG;
                        c.config = parsed;
                        c.configRaw = json;
                        c.extras = o.optJSONObject("extras");
                    }
                } else if (o.has("did") && o.has("model")) {
                    c.kind = ClipCandidate.DEVICE;
                    c.device = SimDevice.fromJson(o);
                }
            } else {
                JSONArray arr = new JSONArray(json);
                if (arr.length() > 0) {
                    JSONObject first = arr.optJSONObject(0);
                    if (first != null && first.has("prop") && first.has("entity")) {
                        c.kind = ClipCandidate.MAP;
                        c.mapJson = json;
                    } else if (first != null && first.has("did")) {
                        SimConfig one = new SimConfig();
                        one.devices = SimDevice.listFromJson(arr);
                        if (!one.devices.isEmpty()) {
                            c.kind = ClipCandidate.CONFIG;
                            c.config = one;
                            c.configRaw = json;
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return c;
    }

    /** 直接复制到剪贴板：脱敏与否由调用方定（菜单里已经问过一遍，不再二次弹窗）。*/
    private void copyConfig(boolean redact) {
        if (cfg == null) return;
        try {
            String json = exportJson(redact);
            UiKit.copy(this, json, "复制失败：没有内容", "米家设备模拟配置",
                    "配置已复制到剪贴板（" + cfg.size() + " 台设备，"
                            + (redact ? "令牌已脱敏" : "完整备份") + "）");
        } catch (Throwable t) {
            toast("复制失败：" + t.getMessage());
        }
    }

    /** 剪贴板导入：认出什么就直接按对应方式处理，省得用户先存文件。 */
    private void importFromClipboard() {
        String raw = readClipboardText();
        if (raw == null || raw.trim().isEmpty()) {
            toast("剪贴板是空的");
            return;
        }
        ClipCandidate c = recognizeClipboard(raw);
        if (c.kind == ClipCandidate.NONE) {
            toast("剪贴板里没识别到配置 JSON");
            return;
        }
        actOnCandidate(c);
    }

    private void actOnCandidate(ClipCandidate c) {
        if (c.kind == ClipCandidate.CONFIG) {
            pendingExtras = c.extras;
            confirmImport(c.config, HealthCheck.isRedacted(c.configRaw == null ? "" : c.configRaw));
        } else if (c.kind == ClipCandidate.DEVICE) {
            final SimDevice d = c.device;
            final SimDevice dup = SimDevice.fromJson(d.toJsonSafe());
            final boolean redacted = HealthCheck.isRedacted(c.raw == null ? "" : c.raw);
            SimDevice existing = null;
            for (SimDevice x : cfg.devices) {
                if (x != null && x.did != null && x.did.equals(d.did)) {
                    existing = x;
                    break;
                }
            }
            String verdict;
            if (existing == null) {
                verdict = "新增设备";
            } else if (!existing.configFingerprint().isEmpty()
                    && existing.configFingerprint().equals(d.configFingerprint())) {
                verdict = "跳过（配置未变动）";
            } else {
                verdict = "覆盖同 DID 设备";
            }
            SimConfig one = new SimConfig();
            one.devices.add(d);
            final MergeResult mr = planMerge(one, redacted);
            new AlertDialog.Builder(this)
                    .setTitle("导入单台设备")
                    .setMessage("设备：" + label(d) + "\n按 DID 判定：" + verdict
                            + "\n\n新增 " + mr.added + " / 覆盖 " + mr.replaced
                            + " / 跳过 " + mr.unchanged + "。\n全局设置保持当前值不变。")
                    .setPositiveButton("按 DID 合并", (dd, ww) -> applyMerge(mr, redacted))
                    .setNeutralButton("作为新设备追加", (dd, ww) -> {
                        java.util.Set<String> taken = new HashSet<>();
                        for (SimDevice x : cfg.devices) taken.add(x.did);
                        dup.did = SimDevice.newDid(taken);
                        dup.token = SimDevice.newToken();
                        dup.mac = SimDevice.newMac();
                        dup.name = SimDevice.taggedName(dup.name, dup.model);
                        dup.sort = cfg.size() + 1;
                        dup.addedAt = System.currentTimeMillis();
                        cfg.devices.add(dup);
                        persist();
                        adapter.reload();
                        toast("已新增副本：" + dup.name);
                    })
                    .setNegativeButton(Ui.cancelText(this), null)
                    .show();
        } else if (c.kind == ClipCandidate.MAP) {
            pickDeviceForMap(c.mapJson);
        }
    }

    /** haMap 数组不知道往哪台写，列出来让用户挑。 */
    private void pickDeviceForMap(final String mapJson) {
        if (cfg.devices.isEmpty()) {
            toast("清单里还没有设备，先新增一台");
            return;
        }
        CharSequence[] names = new CharSequence[cfg.devices.size()];
        for (int i = 0; i < cfg.devices.size(); i++) {
            SimDevice d = cfg.devices.get(i);
            names[i] = (d.name.isEmpty() ? d.model : d.name) + " / " + d.did;
        }
        Ui.list(this, "把映射写到哪台设备？", names, (d, which) -> {
            SimDevice dev = cfg.devices.get(which);
            if (dev.extra == null) dev.extra = new java.util.LinkedHashMap<>();
            dev.extra.put("haMap", mapJson);
            persist();
            toast("已写入 haMap：" + dev.name);
        });
    }

    /** 脱敏占位符不能当真令牌落库，否则 HA 请求会带着 ***REDACTED*** 发出去。*/
    private static void scrubRedactedTokens(SimConfig cfg) {
        if (cfg == null) return;
        if ("***REDACTED***".equals(cfg.haToken)) cfg.haToken = "";
        for (SimDevice d : cfg.devices) {
            if (d != null && "***REDACTED***".equals(d.token)) d.token = "";
        }
    }

    /* ---------- v397：增量导入（新增 / 覆盖 / 跳过） ---------- */

    private static final class MergeResult {
        SimConfig config;
        int added, replaced, unchanged;
        final java.util.List<String> changes = new ArrayList<>();
    }

    /**
     * 按设备 DID 合并导入配置，不再整包覆盖：
     * 同 DID 且配置指纹一致 → 跳过；同 DID 但配置变了 → 覆盖；新 DID → 追加。
     * 全局设置（HA 令牌/各类开关）一律以本机当前值为准，避免导入把已填好的令牌冲掉。
     */
    private MergeResult planMerge(SimConfig incoming, boolean redacted) {
        MergeResult r = new MergeResult();
        SimConfig base = SimConfig.parse(UiBackend.config().toJsonString());
        if (base == null) base = new SimConfig();
        if (!redacted) {
            if ((base.haToken == null || base.haToken.isEmpty())
                    && incoming.haToken != null && !incoming.haToken.isEmpty()) {
                base.haToken = incoming.haToken;
            }
            if ((base.haBaseUrl == null || base.haBaseUrl.isEmpty())
                    && incoming.haBaseUrl != null && !incoming.haBaseUrl.isEmpty()) {
                base.haBaseUrl = incoming.haBaseUrl;
            }
        }
        base.updatedAt = System.currentTimeMillis();

        java.util.Map<String, SimDevice> byDid = new java.util.LinkedHashMap<>();
        for (SimDevice d : base.devices) if (d != null && d.did != null) byDid.put(d.did, d);
        java.util.Set<String> taken = new java.util.HashSet<>(byDid.keySet());

        for (SimDevice in : incoming.devices) {
            if (in == null) continue;
            String did = in.did == null ? "" : in.did.trim();
            if (did.isEmpty()) {
                did = SimDevice.newDid(taken);
                in.did = did;
                in.token = SimDevice.newToken();
                in.mac = SimDevice.newMac();
            }
            SimDevice old = byDid.get(did);
            if (old == null) {
                if (in.token == null || in.token.isEmpty()
                        || "***REDACTED***".equals(in.token)) in.token = SimDevice.newToken();
                in.sort = base.devices.size() + 1;
                in.addedAt = System.currentTimeMillis();
                base.devices.add(in);
                byDid.put(did, in);
                taken.add(did);
                r.added++;
                r.changes.add("+ " + label(in));
                continue;
            }
            String oldFp = old.configFingerprint();
            if (!oldFp.isEmpty() && oldFp.equals(in.configFingerprint())) {
                r.unchanged++;
                continue;
            }
            // 覆盖：脱敏配置没有 token，沿用本机原 token，否则设备直接失效
            if (in.token == null || in.token.isEmpty() || "***REDACTED***".equals(in.token)) {
                in.token = old.token == null ? SimDevice.newToken() : old.token;
            }
            in.sort = old.sort;
            in.addedAt = old.addedAt;
            int idx = base.devices.indexOf(old);
            if (idx >= 0) base.devices.set(idx, in);
            else base.devices.add(in);
            byDid.put(did, in);
            r.replaced++;
            r.changes.add("~ " + label(in));
        }
        r.config = base;
        return r;
    }

    private static String label(SimDevice d) {
        String n = (d.name == null || d.name.isEmpty()) ? d.model : d.name;
        return n + " / " + d.did;
    }

    /** 增量导入确认框：把新增/覆盖/跳过数量摆出来，用户确认后才落库。 */
    /**
     * 导出成整份 JSON。完整备份把语音指令表 / 房间 / 真设备绑定一起塞进 {@code extras}，
     * 换机时一个文件就够；脱敏版（给别人看）不带 realdevs —— 那里面是真设备的 token。
     * 老版本读到不认识的 extras 会直接忽略，所以格式是向后兼容的。
     */
    private String exportJson(boolean redact) {
        JSONObject root;
        try {
            root = UiBackend.config().toJson();
        } catch (Throwable t) {
            return "{}";
        }
        JSONObject extras = bundleExtras(redact);
        if (extras != null) {
            try {
                root.put("extras", extras);
            } catch (Throwable ignored) {
            }
        }
        String json;
        try {
            json = root.toString(2);
        } catch (Throwable t) {
            json = "{}";
        }
        return redact ? HealthCheck.redactConfig(json) : json;
    }

    private JSONObject bundleExtras(boolean redact) {
        JSONObject ex = new JSONObject();
        putExtra(ex, "voicecmd", Consts.CALL_GET_VOICECMD);
        putExtra(ex, "rooms", Consts.CALL_GET_ROOMS);
        if (!redact) putExtra(ex, "realdevs", Consts.CALL_GET_REALDEVS);
        return ex.length() > 0 ? ex : null;
    }

    /** v548：撤销用的附属数据快照。与导出不同，空值也记成 [] —— 撤销时要把导入写进去的内容清掉。*/
    private JSONObject snapshotExtras() {
        JSONObject ex = new JSONObject();
        snapshotExtra(ex, "voicecmd", Consts.CALL_GET_VOICECMD);
        snapshotExtra(ex, "rooms", Consts.CALL_GET_ROOMS);
        snapshotExtra(ex, "realdevs", Consts.CALL_GET_REALDEVS);
        return ex;
    }

    private void snapshotExtra(JSONObject ex, String key, String getMethod) {
        String payload = ConfigChannel.providerGet(this, getMethod, null);
        // 读失败（null）就不记这一 key：撤销时宁可保留导入值，也不能把原本有内容的表清空
        if (payload == null) return;
        if (payload.trim().isEmpty()) payload = "[]";
        try {
            ex.put(key, payload);
        } catch (Throwable ignored) {
        }
    }

    private void putExtra(JSONObject ex, String key, String getMethod) {
        String payload = ConfigChannel.providerGet(this, getMethod, null);
        if (payload == null || payload.trim().isEmpty() || "[]".equals(payload.trim())) return;
        try {
            ex.put(key, payload);
        } catch (Throwable ignored) {
        }
    }

    /** 导入完设备后还原附属数据；失败只提示不阻断（设备已经落地了）。*/
    /**
     * v478：导入落库的公共收尾。mode 0=全部 1=只导设备 2=只导语音表。
     * 附属数据整份覆盖曾把「只想补语音表」的人的房间和真设备绑定一起换掉，所以给三档。
     */
    private void commitImport(final MergeResult r, final int mode) {
        scrubRedactedTokens(r.config);
        // v547：导入前整份设备配置留个快照，落盘成功后挂一条「撤销本次导入」。
        // 以前导入覆盖错了只能去「上一版备份」里翻三代备份，分不清哪一份是导入前的。
        final String undoJson = cfg == null ? null : cfg.toJsonString();
        // v548：语音表 / 房间 / 真设备绑定也要能一起退回去，只留设备快照等于半截撤销
        final String undoExtras = mode == 1 ? null : snapshotExtras().toString();
        if (!UiBackend.save(this, r.config)) {
            toast(getString(R.string.msg_save_failed));
            return;
        }
        if (mode == 0) {
            applyExtras();
        } else if (mode == 2) {
            applyExtrasVoiceOnly();
        } else {
            pendingExtras = null;
        }
        loadAndRefresh();
        toast("导入完成：新增 " + r.added + " / 覆盖 " + r.replaced + " / 跳过 " + r.unchanged);
        if (undoJson != null && (r.added > 0 || r.replaced > 0)) {
            BatchUndo undo = new BatchUndo("导入配置");
            undo.restoreJson = undoJson;
            undo.restoreExtras = undoExtras;
            pushUndo(undo);
            showUndoBar();
        }
        // v400：配置落库后检测 root——有权限自动重启宿主，没权限提示手动。
        // 全跳过（没有实际变化）不重启；失败不影响已保存的配置。
        if (r.added > 0 || r.replaced > 0) restartAfterImport();
    }

    /** 只替换语音指令表，房间与真设备绑定保持当前值。*/
    private void applyExtrasVoiceOnly() {
        JSONObject ex = pendingExtras;
        pendingExtras = null;
        if (ex == null) return;
        if (restoreExtra(ex, "voicecmd", Consts.CALL_PUT_VOICECMD) > 0) {
            toast("已替换语音指令表（房间 / 真设备绑定没动）");
        } else {
            toast("这份备份里没有语音指令表，已按只导设备处理");
        }
    }

    private void applyExtras() {
        JSONObject ex = pendingExtras;
        pendingExtras = null;
        if (ex == null) return;
        int n = 0;
        n += restoreExtra(ex, "voicecmd", Consts.CALL_PUT_VOICECMD);
        n += restoreExtra(ex, "rooms", Consts.CALL_PUT_ROOMS);
        n += restoreExtra(ex, "realdevs", Consts.CALL_PUT_REALDEVS);
        if (n > 0) toast("同时替换了 " + n + " 份附属数据（语音指令表 / 房间 / 真设备绑定）");
    }

    private int restoreExtra(JSONObject ex, String key, String putMethod) {
        String payload = ex.optString(key, "");
        if (payload == null || payload.trim().isEmpty()) return 0;
        return ConfigChannel.providerPut(this, putMethod, null, payload) ? 1 : 0;
    }

    private void applyMerge(final MergeResult r, boolean redacted) {
        if (r == null || r.config == null) {
            toast(getString(R.string.msg_import_failed));
            return;
        }
        if (r.added == 0 && r.replaced == 0 && r.unchanged == 0) {
            toast("导入内容与当前配置一致，没有变化");
            return;
        }
        StringBuilder msg = new StringBuilder();
        msg.append("新增 ").append(r.added).append(" 台，覆盖 ").append(r.replaced)
                .append(" 台，跳过 ").append(r.unchanged).append(" 台（未变动）\n");
        if (!r.changes.isEmpty()) {
            msg.append('\n');
            int n = Math.min(6, r.changes.size());
            for (int i = 0; i < n; i++) msg.append(r.changes.get(i)).append('\n');
            if (r.changes.size() > n) msg.append("… 等 ").append(r.changes.size()).append(" 项\n");
        }
        final boolean changed = r.added > 0 || r.replaced > 0;
        msg.append("\n全局设置（HA 令牌、开关）保持当前值不变。");
        if (changed) {
            msg.append("\n\n导入后会自动检测 root 权限：有权限则自动重启作用域让配置立即生效"
                    + "（下次打开应用即可，不会自动弹窗）；无权限则只导入，需你手动重启作用域内的应用。");
        }
        final boolean hasExtras = pendingExtras != null && pendingExtras.length() > 0;
        if (hasExtras) {
            msg.append("\n\n备份里还带了附属数据（语音指令表 / 房间 / 真设备绑定），默认整份替换；"
                    + "只想要其中一部分，按下面选。");
        }
        AlertDialog.Builder ib = new AlertDialog.Builder(this)
                .setTitle("增量导入配置")
                .setMessage(msg.toString());
        if (hasExtras) {
            ib.setItems(new String[]{
                    "全部导入：设备 + 语音表 + 房间 + 真设备绑定",
                    "只导设备：附属数据保持现状",
                    "只导语音表：房间 / 真设备绑定保持现状"},
                    (d, which) -> commitImport(r, which));
            ib.setNegativeButton(Ui.cancelText(this), null);
        } else {
            ib.setPositiveButton(R.string.action_import, (d, w) -> commitImport(r, 0));
            ib.setNegativeButton(Ui.cancelText(this), null);
        }
        ib.show();
    }

    /**
     * v400：配置导入成功后处理重启。先在后台探测 root：
     * 有权限→直接重启；没权限→明确提示需要手动重启（不再提供「仅导入」按钮）。
     * 失败只提示、不回滚（配置已落库）。
     */
    private void restartAfterImport() {
        toast("配置已保存，正在检查 root…");
        new Thread(() -> {
            final ProcessRestarter.Result root = ProcessRestarter.hasRoot();
            if (!root.ok) {
                runOnUiThread(() -> toast("配置已保存。没有 root 权限，请手动重启作用域内应用后生效"));
                return;
            }
            final ProcessRestarter.Result r = ProcessRestarter.restartAll();
            runOnUiThread(() -> toast(r.ok
                    ? "已重启作用域，下次打开生效"
                    : "配置已保存，自动重启失败：" + r.message + "。请手动重启作用域内应用"));
        }, "restart-after-import").start();
    }

    /** 兼容旧调用点：非脱敏整份配置走增量合并。 */
    private void confirmImport(final SimConfig parsed) {
        applyMerge(planMerge(parsed, false), false);
    }

    /* ---------- 批量操作 ---------- */

    /** 房间组头：整组进批量态，7 台客厅不用手点 7 下。家庭也要一起比。 */
    private void selectRoom(String homeId, String room) {
        if (cfg == null || room == null) return;
        selectionMode = true;
        selected.clear();
        for (SimDevice d : cfg.devices) {
            if (!sameRoom(d, homeId, room)) continue;
            selected.add(d.did);
        }
        refreshBatchBar();
        adapter.notifyItemRangeChanged(0, adapter.getItemCount());
        toast("已选中「" + roomLabel(homeId, room) + "」" + selected.size() + " 台");
    }

    /**
     * 这台设备是否属于「该家庭的该房间」。
     * 家庭留空 = 所有家庭（老配置语义），所以空家庭只匹配家庭为空的设备，
     * 不把别的家庭的同名房间一起卷进来。
     */
    private boolean sameRoom(SimDevice d, String homeId, String room) {
        if (d == null) return false;
        String wantHome = homeId == null ? "" : homeId.trim();
        String haveHome = d.homeId == null ? "" : d.homeId.trim();
        if (!wantHome.equals(haveHome)) return false;
        return Consts.effectiveRoom(room).equals(Consts.effectiveRoom(d.roomName));
    }

    /** 组头的可读名：多家庭时才带家庭名，和列表组头保持同一套写法。*/
    private String roomLabel(String homeId, String room) {
        String r = Consts.effectiveRoom(room);
        String h = homeId == null ? "" : homeId.trim();
        return h.isEmpty() ? r : (orderLayout.homeName(h) + " · " + r);
    }

    /** 组头长按：整组改名，也用来把「卧室」并到「主卧」这种同义房间。 */
    private void renameRoom(final String homeId, final String room) {
        if (cfg == null || room == null) return;
        final EditText input = new UiInput(this);
        input.setSingleLine(true);
        input.setText(room);
        input.setSelection(input.getText().length());
        int n = 0;
        for (SimDevice d : cfg.devices) {
            if (sameRoom(d, homeId, room)) n++;
        }
        final int cnt = n;
        final String from = room;
        new AlertDialog.Builder(this)
                .setTitle("重命名「" + roomLabel(homeId, room) + "」（" + cnt + " 台）")
                .setMessage("改成已有房间名即可合并两组，例如把「卧室」改成「主卧」。")
                .setView(input)
                .setPositiveButton("确定", (dlg, w) -> {
                    String to = input.getText().toString().trim();
                    if (to.isEmpty()) {
                        toast("房间名不能为空");
                        return;
                    }
                    if (to.equals(from)) return;
                    BatchUndo undo = new BatchUndo("整组改名「" + from + "」→「" + to + "」");
                    for (SimDevice d : cfg.devices) {
                        if (sameRoom(d, homeId, from)) {
                            undo.renamed = true;
                            undo.rooms.put(d.did, from);
                            d.roomName = to;
                        }
                    }
                    boolean ok = persistQuietOrdered();
                    refreshStatus();
                    adapter.reload();
                    if (ok && !undo.isEmpty()) {
                        pushUndo(undo);
                        showUndoBar();
                    }
                    if (ok) {
                        restartAfterEdit("「" + from + "」的 " + cnt + " 台已改到「" + to + "」");
                    } else {
                        toast("保存失败，房间名没有改");
                    }
                })
                .setNegativeButton(Ui.cancelText(this), null)
                .show();
    }

    private void enterSelection(String did) {
        selectionMode = true;
        selected.clear();
        if (did != null) selected.add(did);
        refreshBatchBar();
        adapter.notifyItemRangeChanged(0, adapter.getItemCount());
    }

    private void exitSelection() {
        selectionMode = false;
        selected.clear();
        refreshBatchBar();
        adapter.notifyItemRangeChanged(0, adapter.getItemCount());
    }

    private void toggleSelect(String did) {
        if (did == null) return;
        if (!selected.remove(did)) selected.add(did);
        if (selected.isEmpty()) selectionMode = false;
        refreshBatchBar();
        adapter.notifyItemRangeChanged(0, adapter.getItemCount());
    }

    private void refreshBatchBar() {
        if (b == null) return;
        b.batchBar.setVisibility(selectionMode ? View.VISIBLE : View.GONE);
        if (!selectionMode) return;
        b.batchCount.setText("已选 " + selected.size() + " 台");
        boolean all = cfg != null && !cfg.devices.isEmpty() && selected.size() == cfg.devices.size();
        b.batchAll.setText(all ? "全不选" : "全选");
    }

    private List<SimDevice> selectedDevices() {
        List<SimDevice> out = new ArrayList<SimDevice>();
        if (cfg == null) return out;
        for (SimDevice d : cfg.devices) if (selected.contains(d.did)) out.add(d);
        return out;
    }

    /** 批量改房间：房间是米家侧分组依据，改完要重启米家才重排。 */
    private void batchChangeRoom() {
        final List<SimDevice> list = selectedDevices();
        if (list.isEmpty()) {
            toast("先勾选设备");
            return;
        }
        final EditText input = new UiInput(this);
        input.setHint("房间名，例如 主卧");
        input.setText(list.get(0).roomName == null ? "" : list.get(0).roomName);
        input.setSelection(input.getText().length());
        new AlertDialog.Builder(this)
                .setTitle("批量改房间（" + list.size() + " 台）")
                .setView(input)
                .setPositiveButton("确定", (dlg, w) -> {
                    String room = input.getText().toString().trim();
                    if (room.isEmpty()) {
                        toast("房间名不能为空");
                        return;
                    }
                    BatchUndo undo = new BatchUndo("批量改房间到「" + room + "」");
                    for (SimDevice dev : list) {
                        if (dev.did != null) undo.rooms.put(dev.did, dev.roomName);
                    }
                    for (SimDevice dev : list) dev.roomName = room;
                    boolean ok = persistQuietOrdered();
                    refreshStatus();
                    if (ok) {
                        pushUndo(undo);
                        showUndoBar();
                    }
                    if (ok) {
                        restartAfterEdit("已把 " + list.size() + " 台改到「" + room + "」");
                    } else {
                        toast("保存失败，房间没有改（检查存储权限）");
                    }
                    exitSelection();
                });
    }

    /** v557：批量把选中设备的本地实时状态打回初始值（只动运行层，不改配置）。*/
    private void batchReset() {
        final List<SimDevice> list = selectedDevices();
        if (list.isEmpty()) {
            toast("先勾选设备");
            return;
        }
        Ui.confirm(this, "重置实时状态（" + list.size() + " 台）",
                "只清本地运行状态，不动配置、房间和 HA 映射；已绑定的真机不受影响。"
                        + "\n\n重置后米家面板会回到初始值。",
                "重置", () -> {
                    int ok = 0;
                    for (SimDevice dev : list) {
                        if (doneReset(dev.did)) ok++;
                    }
                    toast(ok == list.size() ? "已重置 " + ok + " 台"
                            : "已重置 " + ok + " 台，" + (list.size() - ok) + " 台失败（钩子未连上？）");
                    exitSelection();
                    refreshStatus();
                    adapter.notifyDataSetChanged();
                }, null);
    }

    private boolean doneReset(String did) {
        try {
            return StateBridge.resetDevice(this, did);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private void batchEnable(boolean on) {
        final List<SimDevice> list = selectedDevices();
        if (list.isEmpty()) {
            toast("先勾选设备");
            return;
        }
        BatchUndo undo = new BatchUndo("批量" + (on ? "启用" : "停用"));
        for (SimDevice dev : list) {
            if (dev.did != null) undo.enabled.put(dev.did, dev.enabled);
        }
        for (SimDevice dev : list) dev.enabled = on;
        boolean ok = persistQuiet();
        refreshStatus();
        if (ok) {
            pushUndo(undo);
            showUndoBar();
        }
        if (ok) {
            restartAfterEdit("已" + (on ? "启用" : "停用") + " " + list.size() + " 台");
        } else {
            toast("保存失败，启用状态没有改");
        }
        exitSelection();
    }

    /** 批量导出：只导选中的设备，粘回「导入配置」即按 DID 增量合并。 */
    private void batchExport() {
        final List<SimDevice> list = selectedDevices();
        if (list.isEmpty()) {
            toast("先勾选设备");
            return;
        }
        try {
            JSONArray arr = new JSONArray();
            for (SimDevice d : list) arr.put(d.toJson());
            JSONObject root = new JSONObject();
            root.put("devices", arr);
            UiKit.copy(this, root.toString(2), "导出失败：没有内容", "米家设备配置",
                    "已复制 " + list.size() + " 台配置到剪贴板（含令牌）");
        } catch (Throwable t) {
            toast("导出失败：" + t.getMessage());
        }
    }

    /** 搜索命中台数：有词时显示，没有就收起，避免"列表怎么空了"没个交代。*/
    /**
     * 设备页搜索命中提示，兼做「全局搜索」（v529）。
     *
     * <p>以前这里只数设备：「想加个灯，先看看有没有」得先切到型号库再搜一遍。
     * 现在顺手查一眼目录，命中就在提示下面挂一条可点的跳转，点进去直接挑型号新增，
     * 不用来回切 tab。语音表有自己的搜索框，不在这里重复。
     */
    private void updateSearchHit() {
        if (b == null) return;
        if (filter == null || filter.isEmpty()) {
            b.searchHit.setVisibility(View.GONE);
            return;
        }
        int n = adapter == null ? 0 : adapter.countShown();
        List<com.mijia.devicesim.core.DeviceCatalog.Item> models = searchCatalogModels(filter);
        android.text.SpannableStringBuilder sb = new android.text.SpannableStringBuilder(
                n == 0 ? "没搜到「" + filter + "」相关的设备"
                        : "搜到 " + n + " 台（按名称 / 房间 / 型号 / DID 匹配）");
        if (!models.isEmpty()) {
            final int base = sb.length();
            sb.append("　型号库还有 ").append(String.valueOf(models.size()))
                    .append(" 个型号匹配，点这里挑一个新增");
            sb.setSpan(new android.text.style.ClickableSpan() {
                @Override
                public void onClick(@NonNull View v) {
                    showModelMatches();
                }
            }, base, sb.length(), android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            b.searchHit.setMovementMethod(android.text.method.LinkMovementMethod.getInstance());
            b.searchHit.setHighlightColor(android.graphics.Color.TRANSPARENT);
        }
        b.searchHit.setText(sb);
        b.searchHit.setVisibility(View.VISIBLE);
    }

    /** 当前搜索词在型号目录里的命中（目录还没加载就返回空，不为了搜索去同步加载）。*/
    private List<com.mijia.devicesim.core.DeviceCatalog.Item> searchCatalogModels(String query) {
        try {
            com.mijia.devicesim.core.DeviceCatalog c = com.mijia.devicesim.core.DeviceCatalog.cached();
            if (c == null || query == null || query.isEmpty()) return java.util.Collections.emptyList();
            return c.search(query, 200);
        } catch (Throwable t) {
            return java.util.Collections.emptyList();
        }
    }

    /** 型号命中列表：点一行就直接按这个型号新增一台模拟设备。*/
    private void showModelMatches() {
        final List<com.mijia.devicesim.core.DeviceCatalog.Item> hits = searchCatalogModels(filter);
        if (hits.isEmpty()) return;
        final String[] rows = new String[hits.size()];
        for (int i = 0; i < hits.size(); i++) {
            com.mijia.devicesim.core.DeviceCatalog.Item it = hits.get(i);
            rows[i] = it.name + "\n" + it.model;
        }
        Ui.list(this, "型号库匹配「" + filter + "」共 " + hits.size() + " 个", rows, (d, which) -> {
            String model = hits.get(which).model;
            ensureLibrary();
            if (libraryPage != null) libraryPage.createDevice(model);
        });
    }

    /**
     * 批量删除：从配置里删掉，并记下原位置，撤销时按原位插回。
     * 这是唯一会减少设备数的批量操作，所以先把要删的名字亮出来再确认。
     */
    private void batchDelete() {
        final List<SimDevice> list = selectedDevices();
        if (list.isEmpty()) {
            toast("先勾选设备");
            return;
        }
        StringBuilder names = new StringBuilder();
        int show = Math.min(5, list.size());
        for (int i = 0; i < show; i++) {
            if (i > 0) names.append("、");
            names.append(list.get(i).name);
        }
        if (list.size() > show) names.append(" 等 ").append(list.size()).append(" 台");
        final BatchUndo undo = new BatchUndo("批量删除 " + list.size() + " 台");
        Ui.confirm(this, "删除 " + list.size() + " 台设备",
                "将删除：" + names + "\n\n"
                        + "删掉的只是模块里的模拟设备配置，米家那边重启后会跟着消失。"
                        + "删错了可以点「撤销」，也可以到底部「更多」→「恢复上一版配置」。",
                "删除", () -> {
                    // v549：删除前先留一份语音表原样，撤销时连口令/别名一起还原
                    undo.restoreVoice = VoiceRuleStore.rawSnapshot(this);
                    for (SimDevice dev : list) {
                        int idx = cfg.devices.indexOf(dev);
                        if (idx < 0) continue;
                        undo.removed.add(dev);
                        undo.removedAt.add(idx);
                        cfg.devices.remove(idx);
                        // 和单台删除保持一致：状态机复位 + 语音口令/别名一并清掉，
                        // 否则批量删完会留下一堆指向已不存在设备的死口令
                        StateBridge.resetDevice(this, dev.did);
                        if (VoiceRuleStore.removeForDevice(this, dev.did, dev.name)) undo.voiceRemoved = true;
                    }
                    boolean ok = persistQuietOrdered();
                    refreshStatus();
                    adapter.reload();
                    if (ok) {
                        pushUndo(undo);
                        showUndoBar();
                    }
                    if (ok) {
                        restartAfterEdit("已删除 " + undo.removed.size() + " 台");
                    } else {
                        toast("保存失败，设备没有删（配置通道不可用）");
                    }
                    exitSelection();
                });
    }

    /** 记一步可撤销操作；超过 {@link #UNDO_DEPTH} 步就把最早的那步丢掉。*/
    private void pushUndo(BatchUndo u) {
        if (u == null) return;
        undoStack.push(u);
        while (undoStack.size() > UNDO_DEPTH) undoStack.removeLast();
    }

    /** 栈顶那一步；没有就返回 null。*/
    private BatchUndo peekUndo() {
        return undoStack.peek();
    }

    /** 弹出撤销条。文案带上还剩几步，连续改几次时知道能退多远。*/
    private void showUndoBar() {
        BatchUndo top = peekUndo();
        if (b == null || top == null) {
            if (b != null) b.undoBar.setVisibility(View.GONE);
            return;
        }
        int rest = undoStack.size() - 1;
        b.undoText.setText("刚改了：" + top.label
                + (rest > 0 ? "（还能再退 " + rest + " 步）" : "") + "　点右边可还原");
        b.undoBar.setVisibility(View.VISIBLE);
    }

    /** 还原上一步：按 did 把房间名、启用状态写回操作之前，然后落盘。*/
    private void doUndo() {
        if (cfg == null || peekUndo() == null) {
            toast("没有可撤销的操作");
            return;
        }
        BatchUndo u = undoStack.pop();
        b.undoBar.setVisibility(View.GONE);
        if (u.restoreJson != null) {
            undoImport(u);
            return;
        }
        int n = 0;
        // 先按原位置把删掉的设备插回去（从后往前插，前面的索引才不会漂）
        for (int i = u.removed.size() - 1; i >= 0; i--) {
            SimDevice dev = u.removed.get(i);
            int at = u.removedAt.get(i);
            if (at < 0 || at > cfg.devices.size()) at = cfg.devices.size();
            cfg.devices.add(at, dev);
            n++;
        }
        // 拖拽改过顺序的，整体还原成拖动前的排列
        if (u.order != null && u.order.size() == cfg.devices.size()) {
            cfg.devices.clear();
            cfg.devices.addAll(u.order);
            n++;
        }
        for (SimDevice d : cfg.devices) {
            if (d.did == null) continue;
            if (u.rooms.containsKey(d.did)) {
                d.roomName = u.rooms.get(d.did);
                n++;
            }
            if (u.enabled.containsKey(d.did)) {
                d.enabled = u.enabled.get(d.did);
                n++;
            }
        }
        boolean ok = persistQuietOrdered();
        int voice = 0;
        if (ok && u.restoreVoice != null) {
            voice = VoiceRuleStore.restoreRaw(this, u.restoreVoice) ? 1 : 0;
        }
        refreshStatus();
        adapter.reload();
        if (ok && !u.removed.isEmpty()) {
            String tail;
            if (!u.voiceRemoved) tail = "。";
            else if (voice > 0) tail = "，关联的语音口令 / 别名也一并还原。";
            else tail = "。\n语音表快照没取到，口令需要到语音页重新生成。";
            toast("已撤销「" + u.label + "」：设备已插回原位" + tail);
            restartAfterEdit(null);
        } else if (ok) {
            restartAfterEdit("已撤销「" + u.label + "」（" + n + " 处改动）");
        } else {
            toast("撤销没写进配置：存储读不到，改动会在重启后丢失");
        }
        // 栈里还有更早的一步就把它顶到撤销条上，可以连着往回退
        showUndoBar();
    }

    /** 把快照里的附属数据原样写回（包括 []，用来清掉导入写进去的内容）。*/
    private int restoreSnapshotExtras(String json) {
        if (json == null || json.trim().isEmpty()) return 0;
        int n = 0;
        try {
            JSONObject ex = new JSONObject(json);
            n += restoreExtraRaw(ex, "voicecmd", Consts.CALL_PUT_VOICECMD);
            n += restoreExtraRaw(ex, "rooms", Consts.CALL_PUT_ROOMS);
            n += restoreExtraRaw(ex, "realdevs", Consts.CALL_PUT_REALDEVS);
        } catch (Throwable ignored) {
        }
        return n;
    }

    private int restoreExtraRaw(JSONObject ex, String key, String putMethod) {
        String payload = ex.optString(key, null);
        if (payload == null) return 0;
        return ConfigChannel.providerPut(this, putMethod, null, payload) ? 1 : 0;
    }

    /** v547：撤销导入 —— 用导入前的整份快照覆盖回去，再落盘重载。*/
    private void undoImport(BatchUndo u) {
        SimConfig snap = SimConfig.parse(u.restoreJson);
        if (snap == null) {
            toast("撤销失败：导入前的快照读不出来");
            showUndoBar();
            return;
        }
        cfg = snap;
        boolean ok = persistQuietOrdered();
        int extras = restoreSnapshotExtras(u.restoreExtras);
        loadAndRefresh();
        if (ok) {
            toast("已撤销导入：设备配置" + (extras > 0 ? "和 " + extras + " 份附属数据" : "")
                    + "回到导入前");
        } else {
            toast("撤销没写进配置：存储读不到，改动会在重启后丢失");
        }
        showUndoBar();
    }

    /* ---------- 列表 ---------- */

    /** 一步可撤销操作：按 did 记下改动前的房间名与启用状态。*/
    private static final class BatchUndo {
        final String label;
        final Map<String, String> rooms = new HashMap<String, String>();
        final Map<String, Boolean> enabled = new HashMap<String, Boolean>();
        /** 批量删除的设备：撤销时按原位置插回去（越界就放末尾）。*/
        final List<SimDevice> removed = new ArrayList<SimDevice>();
        final List<Integer> removedAt = new ArrayList<Integer>();
        /** 拖拽改变了设备顺序时的原顺序快照。*/
        List<SimDevice> order;
        boolean renamed;
        /** 整份配置导入前的快照；非空时撤销走「整份还原」而不是逐字段回填。*/
        String restoreJson;
        /** 附属数据（语音表 / 房间 / 真绑定）导入前的快照；key 与导出时的 extras 一致。*/
        String restoreExtras;
        /** v549：删除设备前的语音表原样（含口令 / 别名 / 默认指令），撤销时写回。*/
        String restoreVoice;
        /** 这次删除是否真的动过语音表；没动过就不必提示「快照没取到」。*/
        boolean voiceRemoved;

        BatchUndo(String label) {
            this.label = label;
        }

        boolean isEmpty() {
            return restoreJson == null && rooms.isEmpty() && enabled.isEmpty();
        }
    }

    /** 列表行：房间分组标题（device == null）或一台设备。 */
    private static class Row {
        final String header;
        final String room;
        /** 组头所属家庭；设备行留空。整组选中/改名要带上它，否则会跨家庭误伤。*/
        final String homeId;
        final SimDevice device;

        Row(String header, String room, String homeId, SimDevice device) {
            this.header = header;
            this.room = room;
            this.homeId = homeId;
            this.device = device;
        }
    }

    private class DeviceAdapter extends RecyclerView.Adapter<RecyclerView.ViewHolder> {

        private static final int TYPE_HEADER = 1;
        private final List<Row> rows = new ArrayList<Row>();

        void reload() {
            rows.clear();
            if (cfg != null) {
                if (roomView) {
                    // 房间视图：先按家庭分组、再按房间分组，和底层顺序用同一套依据
                    // （homes.json 里米家自己的家庭/房间顺序）。两个家庭的同名房间不会被
                    // 并成一组——并了以后「整组选中 / 整组改名」就会跨家庭误伤。
                    List<SimDevice> visible = new ArrayList<SimDevice>();
                    for (SimDevice d : cfg.devices) if (matches(d)) visible.add(d);
                    Collections.sort(visible, DeviceOrder.comparator(orderLayout));

                    // 只看得见一个家庭时组头不写家庭名，免得每行都拖一句「我的家 · 」
                    Set<String> homesSeen = new HashSet<String>();
                    for (SimDevice d : visible) homesSeen.add(d.homeId == null ? "" : d.homeId.trim());
                    final boolean withHome = homesSeen.size() > 1;

                    LinkedHashMap<String, List<SimDevice>> groups = new LinkedHashMap<String, List<SimDevice>>();
                    Map<String, String[]> groupMeta = new HashMap<String, String[]>();
                    for (SimDevice d : visible) {
                        String key = DeviceOrder.groupKey(d);
                        List<SimDevice> list = groups.get(key);
                        if (list == null) {
                            list = new ArrayList<SimDevice>();
                            groups.put(key, list);
                            groupMeta.put(key, new String[]{d.homeId, Consts.effectiveRoom(d.roomName)});
                        }
                        list.add(d);
                    }
                    // 组内拖拽关着，没法手动调，所以按名称排 —— 至少可预期、找设备时能定位。
                    java.text.Collator coll = java.text.Collator.getInstance(java.util.Locale.CHINA);
                    coll.setStrength(java.text.Collator.PRIMARY);
                    for (Map.Entry<String, List<SimDevice>> e : groups.entrySet()) {
                        final List<SimDevice> list = e.getValue();
                        Collections.sort(list, (x, y) -> {
                            int byName = coll.compare(nz(x.name), nz(y.name));
                            if (byName != 0) return byName;
                            return coll.compare(nz(x.model), nz(y.model));
                        });
                        String[] meta = groupMeta.get(e.getKey());
                        String home = meta == null ? "" : meta[0];
                        String room = meta == null ? Consts.DEFAULT_ROOM : meta[1];
                        rows.add(new Row(DeviceOrder.groupTitle(orderLayout, home, room, withHome)
                                + "　" + list.size() + " 台", room, home, null));
                        for (SimDevice d : list) rows.add(new Row(null, null, null, d));
                    }
                } else {
                    for (SimDevice d : cfg.devices) {
                        if (!matches(d)) continue;
                        rows.add(new Row(null, null, null, d));
                    }
                }
            }
            notifyDataSetChanged();
        }

        /** 当前列表里实际显示了几台（搜索命中数用，组头不算）。*/
        int countShown() {
            int n = 0;
            for (Row r : rows) if (r.device != null) n++;
            return n;
        }

        /**
         * 拖拽后同步内部行序。原来只 notifyItemMoved，rows 还是旧顺序，
         * 一旦滚动触发重新 bind 就会把设备绑到别的行上（房间视图/批量态不拖，走不到这里）。
         */
        void swapRows(int a, int c) {
            if (a < 0 || c < 0 || a >= rows.size() || c >= rows.size()) return;
            Collections.swap(rows, a, c);
        }

        private String nz(String v) {
            return v == null ? "" : v;
        }

        /** 搜索过滤：名称 / 房间 / 型号 / did 任一包含即算命中。 */
        private boolean matches(SimDevice d) {
            if (filter == null || filter.isEmpty()) return true;
            String q = filter.toLowerCase(java.util.Locale.ROOT);
            String[] fields = {d.name, d.roomName, d.model, d.did};
            for (String f : fields) {
                if (f != null && f.toLowerCase(java.util.Locale.ROOT).indexOf(q) >= 0) return true;
            }
            return false;
        }

        @Override
        public int getItemViewType(int position) {
            return rows.get(position).device == null ? TYPE_HEADER : 0;
        }

        @Override
        public int getItemCount() {
            return rows.size();
        }

        @NonNull
        @Override
        public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            if (viewType == TYPE_HEADER) {
                TextView t = new TextView(parent.getContext());
                Ui.textSize(t, 13f);
                t.setTextColor(Ui.muted(MainActivity.this));
                t.setPadding(Ui.dp(MainActivity.this, 18), Ui.dp(MainActivity.this, 12),
                        Ui.dp(MainActivity.this, 8), Ui.dp(MainActivity.this, 4));
                return new HeaderHolder(t);
            }
            return new RowHolder(ItemDeviceBinding.inflate(LayoutInflater.from(parent.getContext()), parent, false));
        }

        @android.annotation.SuppressLint("ClickableViewAccessibility")
        @Override
        public void onBindViewHolder(@NonNull RecyclerView.ViewHolder h, int position) {
            Row r = rows.get(position);
            if (h instanceof RowHolder) {
                ((RowHolder) h).bind(r.device);
            } else {
                HeaderHolder hh = (HeaderHolder) h;
                hh.room = r.room;
                hh.homeId = r.homeId;
                hh.text.setText(r.header);
            }
        }
    }

    /** 房间组头：点一下整组进批量，长按改名（可借此把多种写法合并成一个房间）。 */
    private class HeaderHolder extends RecyclerView.ViewHolder {
        final TextView text;
        String room;
        String homeId;

        HeaderHolder(TextView t) {
            super(t);
            text = t;
            t.setOnClickListener(v -> selectRoom(homeId, room));
            t.setOnLongClickListener(v -> {
                renameRoom(homeId, room);
                return true;
            });
        }
    }

    private class RowHolder extends RecyclerView.ViewHolder {

        private final ItemDeviceBinding i;
        private SimDevice device;

        RowHolder(ItemDeviceBinding binding) {
            super(binding.getRoot());
            i = binding;
            i.dragHandle.setOnTouchListener((v, event) -> {
                // 房间视图里行的位置由房间决定，批量模式下这一行是勾选框，两种情况都不许拖
                if (roomView || selectionMode) return false;
                if (event.getActionMasked() == MotionEvent.ACTION_DOWN) touchHelper.startDrag(this);
                // TalkBack / 无障碍：触摸拖动也要走一次 performClick，否则读屏点不动这颗把手
                if (event.getActionMasked() == MotionEvent.ACTION_UP) v.performClick();
                return false;
            });
            i.getRoot().setOnClickListener(v -> {
                if (selectionMode) {
                    if (device != null) toggleSelect(device.did);
                    return;
                }
                if (device != null) openEditor(device.did);
            });
            i.getRoot().setOnLongClickListener(v -> {
                if (selectionMode) {
                    if (device != null) toggleSelect(device.did);
                } else if (device != null) {
                    showRowMenu(device);
                }
                return true;
            });
            i.deviceMore.setOnClickListener(v -> {
                if (device != null) showRowMenu(device);
            });
        }

        void bind(SimDevice d) {
            device = d;
            boolean picked = selectionMode && selected.contains(d.did);
            i.deviceName.setText(d.name.isEmpty() ? "(未命名)" : d.name);
            i.deviceName.setTextColor(ContextCompat.getColor(MainActivity.this, Labels.typeColorRes(d.type)));
            i.deviceMeta.setText(Labels.meta(MainActivity.this, d));
            i.deviceType.setText(Labels.typeRowLabel(MainActivity.this, d.type));
            i.deviceType.setTextColor(ContextCompat.getColor(MainActivity.this, Labels.typeColorRes(d.type)));
            i.onlineBadge.setText(d.online
                    ? getString(R.string.label_online) : getString(R.string.lbl_offline_word));
            i.onlineBadge.setTextColor(ContextCompat.getColor(MainActivity.this,
                    d.online ? R.color.accent : R.color.offline));

            // 批量态：拖拽条让位给勾选框，三点与开关收起，避免误触改到单台
            i.check.setVisibility(selectionMode ? View.VISIBLE : View.GONE);
            i.check.setText(picked ? "✓" : "○");
            i.check.setTextColor(ContextCompat.getColor(MainActivity.this,
                    picked ? R.color.accent : R.color.ink_muted));
            i.dragHandle.setVisibility(selectionMode || roomView ? View.GONE : View.VISIBLE);
            i.deviceMore.setVisibility(selectionMode ? View.GONE : View.VISIBLE);
            i.deviceSwitch.setVisibility(selectionMode ? View.GONE : View.VISIBLE);
            i.getRoot().setBackgroundResource(picked ? R.drawable.bg_glass_pill_panel : R.drawable.bg_row_input);

            i.deviceSwitch.setOnCheckedChangeListener(null);
            i.deviceSwitch.setChecked(d.enabled);
            i.deviceSwitch.setOnCheckedChangeListener((v, checked) -> {
                if (device != null && device.enabled != checked) {
                    device.enabled = checked;
                    persist();
                }
            });
        }
    }

    /** 只处理上下拖动；左右滑动手势留空，避免误删。*/
    private class ReorderCallback extends ItemTouchHelper.SimpleCallback {

        ReorderCallback() {
            super(ItemTouchHelper.UP | ItemTouchHelper.DOWN, 0);
        }

        @Override
        public boolean isLongPressDragEnabled() {
            return false;
        }

        @Override
        public boolean onMove(@NonNull RecyclerView rv, @NonNull RecyclerView.ViewHolder from,
                              @NonNull RecyclerView.ViewHolder to) {
            // 房间视图/批量模式下行与 cfg.devices 不是一一对应，拖拽一律不接
            if (roomView || selectionMode) return false;
            // recyclerview 1.1.0 里还没有 getBindingAdapterPosition，用当时的等价 API
            int a = from.getAdapterPosition();
            int c = to.getAdapterPosition();
            if (a < 0 || c < 0 || a >= cfg.devices.size() || c >= cfg.devices.size()) return false;
            Collections.swap(cfg.devices, a, c);
            adapter.swapRows(a, c);
            adapter.notifyItemMoved(a, c);
            return true;
        }

        @Override
        public void onSelectedChanged(RecyclerView.ViewHolder vh, int actionState) {
            super.onSelectedChanged(vh, actionState);
            if (actionState == ItemTouchHelper.ACTION_STATE_DRAG) {
                // 拖之前把顺序拍个快照：松手才发现挪错位置时，还能一键回到拖之前
                dragStartOrder = cfg == null ? null : new ArrayList<SimDevice>(cfg.devices);
            }
        }

        @Override
        public void clearView(@NonNull RecyclerView rv, @NonNull RecyclerView.ViewHolder vh) {
            super.clearView(rv, vh);
            persist();
            List<SimDevice> before = dragStartOrder;
            dragStartOrder = null;
            if (before != null && cfg != null && !before.equals(cfg.devices)) {
                BatchUndo undo = new BatchUndo("拖拽调整顺序");
                undo.order = before;
                pushUndo(undo);
                showUndoBar();
            }
            // 手动拖过就是自己排的顺序：排序状态即时作废，两颗按钮回到空闲，别让箭头继续骗人
            if (sortField != 0) {
                sortField = 0;
                sortDesc = false;
                orderBeforeSort = null;
                updateSortButtons();
            }
        }

        @Override
        public void onSwiped(@NonNull RecyclerView.ViewHolder vh, int direction) {
        }
    }
}

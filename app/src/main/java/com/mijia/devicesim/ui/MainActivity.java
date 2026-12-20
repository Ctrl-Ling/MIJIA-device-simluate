/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-21 01:30:00 +08:00
 */
package com.mijia.devicesim.ui;

import com.mijia.devicesim.core.Bg;
import com.mijia.devicesim.core.HaOverview;
import com.mijia.devicesim.core.TimeFmt;
import com.mijia.devicesim.core.Toasts;
import com.mijia.devicesim.logic.Values;

import android.content.Intent;
import android.content.SharedPreferences;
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
import android.view.ViewParent;
import android.view.animation.DecelerateInterpolator;

import android.widget.AdapterView;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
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
import com.mijia.devicesim.core.ConfigRepository;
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
import java.util.Comparator;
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
    /** v645：设备列表页顶栏两段 —— false=模拟设备（默认），true=真实设备（米家账号里的只读清单）。*/
    private boolean realScope = false;
    private RealDeviceAdapter realAdapter;
    /** v654：模拟设备的家庭 / 房间两级筛选（空串 = 全部，与真实设备那两排同规则）。*/
    /** v656：真实设备那一条列表的拖拽器（只改本地显示顺序，不碰米家）。*/
    private ItemTouchHelper realTouchHelper;
    /** v656：上一次加载到的全量真实设备（带筛选拖拽时用它把局部顺序并回全序）。*/
    private List<RealDeviceAdapter.Row> realAll = new ArrayList<RealDeviceAdapter.Row>();
    /**
     * v660：父设备 did → 被折起来的那几行按键。
     *
     * <p>用户要的是「设备列表只显示一台设备，点进去再逐键改图标/改名」——
     * 折叠时把这些子行按父 did 收好，行菜单里的「管理 N 个按键」才拿得到名单。
     */
    /** v661：上次请米家进程补采清单的时间（15 秒内不重复发 ping）。*/
    private long lastRealListPing;

    private final java.util.Map<String, List<RealDeviceAdapter.Row>> realSubsByParent =
            new java.util.HashMap<String, List<RealDeviceAdapter.Row>>();
    private String simHomeId = "";
    private String simRoomId = "";
    /** v646：真实设备的家庭 / 房间两级筛选（空串 = 全部）；显示名与顺序都来自 homes.json。*/
    private String realHomeId = "";
    private String realRoomId = "";
    /** v648：did → 房间、房间 → 家庭，来自 homes.json 里房间的 {@code dids} 名单。*/
    private final java.util.Map<String, String> realRoomByDid = new java.util.HashMap<String, String>();
    /**
     * v658：刚在本模块里挪过房间的 did → 目标房间。米家写回 homes.json 有几秒滞后，
     * 这期间清单里还是旧房间，遮一下免得行内显示「挪完又跳回去」。等米家清单里的
     * 归属跟目标一致了，这里就自动把这台摘掉。
     */
    private final java.util.Map<String, String> realRoomLocalOverride = new java.util.HashMap<String, String>();
    private final java.util.Map<String, String> realHomeOfRoom = new java.util.HashMap<String, String>();
    /** v648：这份清单里有多少台设备带了可用归属（家庭或房间），用来区分「筛空了」和「没采到」。*/
    private int realWithScope;
    private final List<String> realHomeOrder = new ArrayList<String>();
    private final Map<String, String> realHomeNames = new HashMap<String, String>();
    private final Map<String, String> realRoomNames = new HashMap<String, String>();
    /** 家庭 id → 该家庭的房间 id 顺序（房间 chip 按它排，和米家里一致）。*/
    private final Map<String, List<String>> realRoomsByHome = new HashMap<String, List<String>>();
    private ItemTouchHelper touchHelper;
    private SimConfig cfg;
    /** v653：真实设备换图标的选图回执 —— 发起时记 did，回来直接落到 config 的 realIcons。*/
    private String pendingRealIconDid;
    private final ActivityResultLauncher<Intent> realIconLauncher =
            registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), r -> {
                String did = pendingRealIconDid;
                pendingRealIconDid = null;
                if (did == null || did.isEmpty()) return;
                if (r.getResultCode() != RESULT_OK || r.getData() == null) return;
                String id = r.getData().getStringExtra(IconPickerActivity.EXTRA_PICKED_ICON);
                if (id == null) return;
                applyRealIcon(did, id);
            });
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
    /**
     * v567：稳定态降频到 15 秒。
     *
     * <p>以前不管是「刚重启完等米家换进程」还是「已经稳定半天」，都按 3 秒一跳：
     * 每跳一次 Provider + 一次 PackageManager 查询 + 一次 JSON 解析，前台放着不动也一直跑。
     * 现在只有回前台 / 刚重启 / 窗口重新获得焦点后的 60 秒内走 3 秒，其余 15 秒。</p>
     */
    private static final long STATUS_POLL_SLOW_MS = 15_000L;
    private static final long STATUS_FAST_WINDOW_MS = 60_000L;
    /** 快速轮询截止时刻；0 表示已经进稳定态。*/
    private long statusFastUntil;
    private Handler statusTickHandler;
    private Runnable statusTick;

    /** 本模块最后一次「重启作用域」的时刻，存 prefs（关掉再进来也要记得）。*/
    private static final String KEY_RESTART_AT = "last_restart_at";
    /** 小爱那一路没有进程报告，靠「重启后这段时间内先别宣称已生效」来表达。*/
    private static final long RESTART_TIP_WINDOW_MS = 30L * 60L * 1000L;
    /** 0 = 没重启过。*/
    private long restartAt;
    /** 「更新日志」独立滚动块最多展示的条数，历史再长也不把弹窗拖成一本册子。*/
    /**
     * 最近几步批量/整组操作的逆操作（v529 起是栈，最多 {@link #UNDO_DEPTH} 步）。
     *
     * <p>批量改房间、批量启停、整组改名、拖拽排序都只记「改之前是什么」，点撤销就原样写回。
     * 以前只留最近一步：连改两次房间，第一次就再也退不回去。现在后进先出，
     * 每撤销一步自动把下一步的文案顶到撤销条上。
     */
    private final java.util.ArrayDeque<BatchUndo> undoStack = new java.util.ArrayDeque<>();
    /**
     * 撤销最多能退几步；再深的就直接走「恢复上一版配置」。
     *
     * <p>v568：这个数是撤销栈的<b>唯一上限</b>，{@link UndoStore} 的落盘深度
     * （{@code PERSIST_DEPTH}）和详情页交接深度（{@code PENDING_DEPTH}）都得跟着它走 ——
     * 以前三处各写一个魔数（5 / 2 / 3），改上限时只看得到这一处，另外两处就成了暗雷。</p>
     */
    static final int UNDO_DEPTH = 5;
    /** 撤销条里这几步是上次进程落盘的（只有最近两步），文案要说明，别让人以为能退 5 步。*/
    private boolean undoRestoredFromDisk;
    /** 一次拖拽开始前的设备顺序；松手时和当前顺序比对，变了就给一条撤销。*/
    private List<SimDevice> dragStartOrder;
    /**
     * v573：批量态 / 勾选变化的局部刷新标记。
     *
     * <p>以前「点一台、全选、选房间、进退批量态」都是 {@code notifyItemRangeChanged(0, count)}，
     * 不带 payload 就等于把所有行重新 onBindViewHolder 一遍（每行十几次 setText / setTextColor /
     * getColor，还要重建一次开关监听）—— 和代码里「不要全量重绑」的注释正好相反。</p>
     *
     * <p>现在带上这个 payload，绑定只走 {@link RowHolder#bindSelectionState} 那一小段。</p>
     */
    private static final Object PAYLOAD_SELECTION = new Object();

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
                // v558：编辑页保存现在可撤销——它把改之前那份设备整份带回来了
                if (r.getResultCode() != android.app.Activity.RESULT_OK || r.getData() == null) return;
                String before = r.getData().getStringExtra(DeviceEditActivity.EXTRA_UNDO_JSON);
                if (before == null || before.trim().isEmpty()) return;
                SimDevice old;
                try {
                    old = SimDevice.fromJson(new JSONObject(before));
                } catch (Throwable t) {
                    return;   // 快照读不了就当没有撤销，别为此弹错
                }
                if (old.did == null) return;
                SimDevice now = cfg.findByDid(old.did);
                if (now == null) return;   // 保存后又把它删了，没什么可撤的
                if (old.toJsonSafe().toString().equals(now.toJsonSafe().toString())) return;  // 没改动
                BatchUndo undo = new BatchUndo("编辑「" + now.name + "」");
                undo.devicesBefore.put(old.did, before);
                pushUndo(undo);
                showUndoBar();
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
                Toasts.show(this, "已删除，可在撤销条恢复");
            });
    private final ActivityResultLauncher<String> importLauncher =
            registerForActivityResult(new ActivityResultContracts.GetContent(), this::doImport);
    private final ActivityResultLauncher<String> exportLauncher =
            registerForActivityResult(new ActivityResultContracts.CreateDocument("application/json"), this::doExport);
    // v569：批量导出也能落到文件（与整份导出分开一条 launcher，避免共用 exportRedacted 把两种范围搞混）
    private final ActivityResultLauncher<String> batchExportLauncher =
            registerForActivityResult(new ActivityResultContracts.CreateDocument("application/json"), this::doBatchExport);
    /** 批量导出的脱敏选择与选中的 did（退出多选后列表会清空，落文件时靠 did 找回这批设备）。*/
    private boolean batchExportRedacted = true;
    private final java.util.List<String> batchExportDids = new java.util.ArrayList<>();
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
        // v667：底栏外面多包了一层 bottom_dock（四 tab 浮条 + 米家圆钮）——
        // 摘出去的是外层容器，这样两颗东西始终一起收放，不会一个滑走一个留下。
        final View dock = b.bottomDock;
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
        freeHorizontalRows(shell);

        // 浮条先接上，再挂列表滚动收放；attach 里会把当前 tab 的高亮点亮
        tabs = BottomTabs.attach(this, dock, BottomTabs.TAB_DEVICES);
        bindListAndGestures();
        bindActions();
        restoreViewState(savedInstanceState);
        applyTabIntent(getIntent());

        restartAt = getPreferences(MODE_PRIVATE).getLong(KEY_RESTART_AT, 0L);
        loadAndRefresh();
        // v562：把上次进程留下的撤销步骤接回来，撤销条不会因为被杀进程而消失
        restoreUndoStack();
        if (!undoStack.isEmpty()) showUndoBar();
        autoRestartOnUpgrade();
        maybeAutoCheckUpdate();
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

    private android.content.SharedPreferences viewPrefs() {
        return getSharedPreferences(PREFS_VIEW, MODE_PRIVATE);
    }

    /** 排序状态落盘：转屏由 savedInstanceState 管，进程重启由这里管。*/
    private void saveSortState() {
        viewPrefs().edit().putInt(KEY_SORT, sortField).putBoolean(KEY_SORT_DESC, sortDesc).apply();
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
        View[] all = {b.pageDevices.getRoot(), b.pageMore.getRoot(),
                b.pageLibrary, b.pageVoice};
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
                return R.string.tab_library;
            case BottomTabs.TAB_VOICE:
                return R.string.tab_voice;
            case BottomTabs.TAB_MORE:
                return R.string.tab_more;
            default:
                return R.string.tab_devices;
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
                return b.pageMore.getRoot();
            default:
                return b.pageDevices.getRoot();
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
                return b.pageMore.getRoot();
            default:
                return b.pageDevices.getRoot();
        }
    }

    /**
     * v651：横向 chip 行（真实设备的家庭 / 房间）在 TabSwipeLayout 里会被整页滑动抢走手势 ——
     * 房间多了划不动，手指一动反而切到型号库。规则：按下时若这一行内容确实超出可视宽度，
     * 就 {@code requestDisallowInterceptTouchEvent(true)} 让外层不再接管，事件留在行里做滚动；
     * 内容没超出（本来就能一眼看完）则照旧让整页滑动切 tab。
     */
    /**
     * v651 挂的兜底口子；v652 起真正的判定挪到 {@link TabSwipeLayout#onInterceptTouchEvent} 的命中判定
     * （chip 里每颗按钮可点，DOWN 被子 View 消费，这里挂的 OnTouchListener 收不到 DOWN，挡不住拦截）。
     * 保留它是为了让「按在行内空白处」也能声明手势，命中判定兜住 chip 上的那次。
     */
    private void freeHorizontalRows(View root) {
        if (root instanceof HorizontalScrollView) {
            root.setOnTouchListener((v, e) -> {
                if (e.getActionMasked() == MotionEvent.ACTION_DOWN
                        && (v.canScrollHorizontally(1) || v.canScrollHorizontally(-1))) {
                    ViewParent p = v.getParent();
                    if (p != null) p.requestDisallowInterceptTouchEvent(true);
                }
                return false;
            });
            return;
        }
        if (!(root instanceof ViewGroup)) return;
        ViewGroup g = (ViewGroup) root;
        for (int i = 0; i < g.getChildCount(); i++) freeHorizontalRows(g.getChildAt(i));
    }

    private View ensureLibrary() {
        if (libraryPage == null) {
            libraryPage = new DeviceLibraryPage(this, false, libraryImport, libraryExport, null);
            View v = libraryPage.create(savedState);
            b.pageLibrary.addView(v, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
            freeHorizontalRows(v);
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
            freeHorizontalRows(v);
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
        outState.putString(KEY_Q, b.pageDevices.searchBox.getText().toString());
        outState.putBoolean(KEY_Q_OPEN, b.pageDevices.searchRow.getVisibility() == View.VISIBLE);
        outState.putInt(KEY_SORT, sortField);
        outState.putBoolean(KEY_SORT_DESC, sortDesc);
        outState.putBoolean(KEY_ROOM, roomView);
    }

    private static final String KEY_Q = "main.q";
    private static final String KEY_Q_OPEN = "main.qOpen";
    private static final String KEY_SORT = "main.sortField";
    private static final String KEY_SORT_DESC = "main.sortDesc";
    /** v563：排序字段也要跨进程重启活着 —— 顺序本身写进了 sort，chip 却回到「未排序」会自相矛盾。*/
    private static final String PREFS_VIEW = "main_view";
    private static final String KEY_ROOM = "main.roomView";

    /** 恢复搜索词 / 展开状态 / 排序 / 房间视图；@param st 为 null 时什么都不做。*/
    private void restoreViewState(Bundle st) {
        if (b == null) return;
        if (st == null) {
            // v563：进程被杀后重建 —— 排序字段从 prefs 接回来。顺序本身早被写进 sort 了，
            // chip 若显示「未排序」，界面会在「顺序是排好的 / 没排」之间自相矛盾。
            sortField = viewPrefs().getInt(KEY_SORT, 0);
            sortDesc = viewPrefs().getBoolean(KEY_SORT_DESC, false);
            syncFilterChips();
            return;
        }
        sortField = st.getInt(KEY_SORT, 0);
        sortDesc = st.getBoolean(KEY_SORT_DESC, false);
        roomView = st.getBoolean(KEY_ROOM, false);
        String q = st.getString(KEY_Q, "");
        filter = q == null ? "" : q.trim();
        b.pageDevices.searchBox.setText(filter);
        b.pageDevices.searchRow.setVisibility(st.getBoolean(KEY_Q_OPEN, false)
                ? View.VISIBLE : View.GONE);
        b.pageDevices.searchClear.setVisibility(filter.isEmpty() ? View.GONE : View.VISIBLE);
        syncFilterChips();
        updateSearchHit();
    }

    /**
     * v645：顶栏两段切换 —— 模拟设备 / 真实设备。
     *
     * <p>两块是同一个页面里互斥的两块面板：模拟设备那块整体收起（不动它的数据与状态，
     * 切回来还是原样），真实设备面板顶上来。真实设备清单来自米家进程写的 realdevs.json，
     * 每次切过来都重读一遍，米家刚刷完列表就能看见。
     */
    private void setDeviceScope(boolean real) {
        realScope = real;
        b.pageDevices.simPanel.setVisibility(real ? View.GONE : View.VISIBLE);
        b.pageDevices.realPanel.setVisibility(real ? View.VISIBLE : View.GONE);
        styleScopeSegments();
        if (real) {
            loadRealDevices();
        } else {
            adapter.reload();
        }
    }

    /** 两段的外观：选中的那块吃主色底 + 白字，另一块透明玻璃底 + 灰字。*/
    private void styleScopeSegments() {
        b.pageDevices.segSim.setBackgroundResource(
                realScope ? R.drawable.bg_pill_ripple : R.drawable.bg_seg_action);
        b.pageDevices.segSim.setTextColor(realScope ? getColor(R.color.ink_muted) : getColor(R.color.on_accent));
        b.pageDevices.segReal.setBackgroundResource(
                realScope ? R.drawable.bg_seg_action : R.drawable.bg_pill_ripple);
        b.pageDevices.segReal.setTextColor(realScope ? getColor(R.color.on_accent) : getColor(R.color.ink_muted));
    }

    /**
     * v661：按 did 形状推断父设备 —— 米家给多键开关的按键造的 did 常是「父 did + .序号」。
     *
     * <p>只在父 did 确实出现在当前清单里时才认（{@code present} 里查得到），
     * 所以普通 device did 里带点多段（如 {@code 12345.abc}）不会被误判成子设备。
     *
     * @return 父 did；推不出来或父不在清单里都返回空串
     */
    private static String parentOfDid(String did, java.util.Set<String> present) {
        if (did == null || did.isEmpty() || present == null) return "";
        int dot = did.lastIndexOf('.');
        if (dot <= 0 || dot >= did.length() - 1) return "";
        String tail = did.substring(dot + 1);
        for (int i = 0; i < tail.length(); i++) {
            if (!Character.isDigit(tail.charAt(i))) return "";
        }
        String parent = did.substring(0, dot);
        return present.contains(parent) ? parent : "";
    }

    /**
     * v661：打开「真实设备」页时，请米家进程补采一遍清单。
     *
     * <p>采集链挂在「绑定真实设备」开关后面（v353 为治卡顿加的），开关关着就永远吃老数据，
     * 后来才加的 {@code parentId}/{@code isSub} 补不进去 —— 多键开关的按键于是每台一行。
     * 这里通过桥接层发一条 {@code op=pingRealList}，让米家进程<b>只补一次</b>：
     * 采集本身是只读旁路，不改宿主任何对象。15 秒内不重复发，采完自己刷一次列表。
     */
    private void pingRealListCapture() {
        long now = System.currentTimeMillis();
        if (now - lastRealListPing < 15000L) return;
        lastRealListPing = now;
        Bg.io("ping-real-list", () -> {
            String reply = null;
            try {
                org.json.JSONObject cmd = new org.json.JSONObject();
                cmd.put("op", "pingRealList");
                reply = com.mijia.devicesim.core.ConfigChannel.controlResult(this, cmd.toString());
            } catch (Throwable ignored) {
            }
            // v665：Provider 的 control() 回的是 {accepted,seq}，没有 ok 字段 ——
            // v661 这里读 optBoolean("ok") 永远 false，于是「采完刷一次列表」从来没执行过。
            boolean ok = false;
            try {
                if (reply != null) {
                    org.json.JSONObject head = new org.json.JSONObject(reply);
                    ok = head.optBoolean("accepted", false) || head.optLong("seq", 0L) > 0L;
                }
            } catch (Throwable ignored) {
            }
            if (!ok) return;
            // 采集在米家进程里异步跑，等它写完 realdevs.json 再刷一次，新字段才显出来
            runOnUiThread(() -> {
                android.view.View anchor = b == null ? null : b.pageDevices.realList;
                if (anchor != null) anchor.postDelayed(this::loadRealDevices, 1200L);
            });
        });
    }

    /**
     * 读一遍真实设备清单并铺到面板上。空表分两种原因：开关关着（读不到）/ 开了但米家还没采到。
     * 两种都给明确指路，不显示一片空白。
     */
    private void loadRealDevices() {
        pingRealListCapture();
        List<RealDeviceAdapter.Row> all = RealDeviceAdapter.load(this);
        realAll = all;
        parseRealHomes();
        // v659：homes.json 丢了/还没重建时（米家刚重启、归属扫描没跑完），家庭与房间两排
        // 干脆整块消失，用户只看到一片没有筛选的清单。这里用设备清单自带的 homeId/roomId
        // 反推一层兜底 —— 名字只能先拿 id 顶，至少先能按家庭/房间筛。
        if (realHomeOrder.isEmpty()) buildScopeFromDevices(all);
        applyRoomDids(all);
        bindRealHomeChips();
        bindRealRoomChips();

        List<RealDeviceAdapter.Row> inScope = new ArrayList<RealDeviceAdapter.Row>();
        for (RealDeviceAdapter.Row r : all) {
            if (!realHomeId.isEmpty() && !realHomeId.equals(r.homeId)) continue;
            if (!realRoomId.isEmpty() && !realRoomId.equals(r.roomId)) continue;
            inScope.add(r);
        }
        // v658：子设备（多键开关的按键 / 情景开关）默认收进主设备那一行。
        // 判定只用采集到的 parentId：父设备在不在当前清单里都试一次，父设备不在就自己单列，
        // 免得账号里只剩子设备时整台消失。
        int foldedSubs = 0;
        List<RealDeviceAdapter.Row> shown = inScope;
        realSubsByParent.clear();
        if (cfg != null && !cfg.realShowSubKeys) {
            java.util.Set<String> present = new java.util.HashSet<String>();
            for (RealDeviceAdapter.Row r : inScope) present.add(r.did);
            // v663：用户手动指定的父子关系排在宿主 parentId 之后、did 形状兜底之前 ——
            // 三条自动路径都读不到时（附一百二十七 第四节），就靠这一条把按键收成一行。
            for (RealDeviceAdapter.Row r : inScope) {
                if (!r.parentId.isEmpty()) continue;
                // v665：用户拆开过的设备不参与任何自动合并（三条来源一起让路）
                if (cfg.isRealSplit(r.did)) continue;
                String manual = cfg.realParent(r.did);
                if (manual.isEmpty() || !present.contains(manual)) continue;
                r.parentId = manual;
                r.sub = true;
            }
            // v661：清单里没有 parentId 时按 did 形状补父（米家的按键 did 常是「父 did + .序号」）。
            // 采集侧读不到 parentId 的机型靠这条兜底也能折叠，不必等宿主补字段。
            for (RealDeviceAdapter.Row r : inScope) {
                if (!r.parentId.isEmpty()) continue;
                if (cfg.isRealSplit(r.did)) continue;
                String guess = parentOfDid(r.did, present);
                if (guess.isEmpty()) continue;
                r.parentId = guess;
                r.sub = true;
            }
            // v667：名字形状兜底 —— 米家把多键开关的每个按键摊成独立设备，
            // 名字叫「按键2-离家传感器」「情景1-客厅」，而父设备就叫「离家传感器」「客厅」。
            // 采集侧读不到 parentId 的机型（用户的 giot.switch.v54ksm 就是这样）靠这条
            // 也能自动合并成一行，跟米家列表里看到的分组一致，不必手动归一次。
            java.util.Map<String, String> didByName = new java.util.HashMap<String, String>();
            java.util.Map<String, String> roomByName = new java.util.HashMap<String, String>();
            for (RealDeviceAdapter.Row r : inScope) {
                String n = r.name == null ? "" : r.name.trim();
                if (n.isEmpty() || n.equals(r.did)) continue;
                didByName.put(n, r.did);
                roomByName.put(n, r.roomId == null ? "" : r.roomId);
            }
            for (RealDeviceAdapter.Row r : inScope) {
                if (!r.parentId.isEmpty()) continue;
                if (cfg.isRealSplit(r.did)) continue;
                String base = keyBaseName(r.name);
                if (base == null) continue;
                String parent = didByName.get(base);
                if (parent == null || parent.equals(r.did)) continue;
                // 同一个房间里才认：跨房间同名（「客厅」灯 vs「客厅」开关）不能乱并
                String parentRoom = roomByName.get(base);
                if (parentRoom != null && r.roomId != null && !r.roomId.isEmpty()
                        && !parentRoom.isEmpty() && !parentRoom.equals(r.roomId)) continue;
                r.parentId = parent;
                r.sub = true;
            }
            // v665：宿主 parentId 是第一条来源，拆开过的设备在这里也要从子行里摘掉
            for (RealDeviceAdapter.Row r : inScope) {
                if (r.sub && cfg.isRealSplit(r.did)) {
                    r.sub = false;
                    r.parentId = "";
                }
            }
            java.util.Map<String, Integer> subOf = new java.util.HashMap<String, Integer>();
            for (RealDeviceAdapter.Row r : inScope) {
                if (!r.sub || r.parentId.isEmpty() || !present.contains(r.parentId)) continue;
                Integer c = subOf.get(r.parentId);
                subOf.put(r.parentId, c == null ? 1 : c + 1);
                // v660：按父 did 收好，供「管理 N 个按键」用
                List<RealDeviceAdapter.Row> kids = realSubsByParent.get(r.parentId);
                if (kids == null) {
                    kids = new ArrayList<RealDeviceAdapter.Row>();
                    realSubsByParent.put(r.parentId, kids);
                }
                kids.add(r);
            }
            shown = new ArrayList<RealDeviceAdapter.Row>(inScope.size());
            for (RealDeviceAdapter.Row r : inScope) {
                if (r.sub && !r.parentId.isEmpty() && present.contains(r.parentId)) {
                    foldedSubs++;
                    continue;
                }
                Integer c = subOf.get(r.did);
                r.subCount = c == null ? 0 : c;
                shown.add(r);
            }
        }
        // v655：先告诉适配器当前筛选深度，行内第二行据此省掉重复的家庭/房间
        realAdapter.setScope(!realHomeId.isEmpty(), !realRoomId.isEmpty());
        realAdapter.submit(shown, realHomeNames, realRoomNames);

        boolean binding = cfg != null && cfg.realDeviceBinding;
        boolean scoped = !realHomeId.isEmpty() || !realRoomId.isEmpty();
        realWithScope = 0;
        for (RealDeviceAdapter.Row r : all) {
            if (r.shared || !r.homeId.isEmpty() || !r.roomId.isEmpty()) realWithScope++;
        }
        if (all.isEmpty()) {
            b.pageDevices.realCount.setText(R.string.count_real_placeholder);
            b.pageDevices.realEmpty.setText(binding
                    ? R.string.hint_no_real_device : R.string.hint_real_binding_off);
            b.pageDevices.realEmpty.setVisibility(View.VISIBLE);
        } else {
            // v658：计数按「筛选后、折叠前」算，用户看到的仍是这个范围里有多少台设备；
            // 被收起来的按键单独报一句，点这一行就能展开/收起
            String head = scoped
                    ? inScope.size() + " / " + all.size() + " 台真实设备"
                    : all.size() + " 台真实设备";
            boolean expanded = cfg != null && cfg.realShowSubKeys;
            String tail = foldedSubs > 0
                    ? " · 收起 " + foldedSubs + " 个按键（点此展开）"
                    : (expanded && countSubs(all) > 0 ? " · 按键已展开（点此收起）" : "");
            // v659：家庭/房间一个都没有时把原因写在计数行上 —— 以前这两排直接消失，
            // 用户看不出是「本来没有」还是「没采到」，只能干等
            if (realHomeOrder.isEmpty() && realWithScope == 0) {
                tail = tail + " · " + getString(R.string.hint_real_scope_missing);
            }
            b.pageDevices.realCount.setText(head + tail);
            b.pageDevices.realCount.setClickable(true);
            b.pageDevices.realCount.setOnClickListener(v -> toggleRealSubKeys());
            boolean noneInScope = shown.isEmpty();
            // v648：筛空了有两种原因 —— 这个范围确实没设备，或者这批清单压根没带归属。
            // 后一种要指路（回米家刷一次房间），否则用户只会看到一片空白反复切家庭。
            b.pageDevices.realEmpty.setText(realWithScope == 0 && scoped
                    ? R.string.hint_real_no_scope_data : R.string.hint_no_real_in_scope);
            b.pageDevices.realEmpty.setVisibility(noneInScope ? View.VISIBLE : View.GONE);
        }
    }

    /**
     * v659：homes.json 读不到时的兜底 —— 从设备清单里的 homeId / roomId 反推家庭与房间。
     *
     * <p>只填「能确定的东西」：家庭顺序按清单出现顺序、名字先用 id；房间同理。
     * 真正读到了 homes.json 时 {@link #parseRealHomes()} 会整体盖掉这一层，不会留脏值。
     */
    private void buildScopeFromDevices(List<RealDeviceAdapter.Row> rows) {
        if (rows == null || rows.isEmpty()) return;
        java.util.LinkedHashSet<String> homes = new java.util.LinkedHashSet<String>();
        java.util.Map<String, List<String>> roomsByHome =
                new java.util.HashMap<String, List<String>>();
        for (RealDeviceAdapter.Row r : rows) {
            String h = r.homeId == null ? "" : r.homeId;
            String room = r.roomId == null ? "" : r.roomId;
            if (h.isEmpty() && room.isEmpty()) continue;
            if (!h.isEmpty()) homes.add(h);
            if (room.isEmpty()) continue;
            List<String> list = roomsByHome.get(h);
            if (list == null) {
                list = new ArrayList<String>();
                roomsByHome.put(h, list);
            }
            if (!list.contains(room)) list.add(room);
            realRoomNames.put(room, room);
            realHomeOfRoom.put(room, h);
            realRoomByDid.put(r.did, room);
        }
        for (String h : homes) {
            realHomeOrder.add(h);
            realHomeNames.put(h, h);
            List<String> rooms = roomsByHome.get(h);
            realRoomsByHome.put(h, rooms == null ? new ArrayList<String>() : rooms);
        }
        // 只要有家庭就说明这一层是有效的；一个都没有就让它保持空，界面按「没采到归属」提示
    }

    /** v658：清单里一共有几个子设备（按键），用来决定「点此收起」这句提示要不要出现。*/
    private int countSubs(List<RealDeviceAdapter.Row> rows) {
        int n = 0;
        for (RealDeviceAdapter.Row r : rows) if (r.sub) n++;
        return n;
    }

    /** v658：展开 / 收起真实设备里的「按键」行 —— 只改本模块配置，不动米家。*/
    private void toggleRealSubKeys() {
        if (cfg == null) return;
        cfg.realShowSubKeys = !cfg.realShowSubKeys;
        boolean ok = UiBackend.save(this, cfg);
        loadRealDevices();
        if (!ok) Toasts.show(this, Ui.saveFail(this, R.string.what_real_sub_keys));
    }

    /**
     * 读 homes.json：家庭名、房间名、家庭顺序、每个家庭的房间顺序。
     * 米家没写过这份清单时整块为空 —— 界面就只剩「全部家庭 / 全部房间」两颗，不硬凑分组。
     */
    private void parseRealHomes() {
        // v658：先解析到临时结构，解析成功才整体替换。以前是先 clear 再读，米家进程那一瞬
        // 读不到（Provider 超时 / 文件正在重写）就把家庭/房间全清空，两排 chip 整块消失 ——
        // 用户看到的现象就是「改完图标点恢复原图，家庭房间筛选不见了」。
        List<String> homeOrder = new ArrayList<String>();
        Map<String, String> homeNames = new HashMap<String, String>();
        Map<String, String> roomNames = new HashMap<String, String>();
        Map<String, List<String>> roomsByHome = new HashMap<String, List<String>>();
        Map<String, String> roomByDid = new HashMap<String, String>();
        Map<String, String> homeOfRoom = new HashMap<String, String>();
        String json = com.mijia.devicesim.core.ConfigChannel.readHomes(this);
        if (json == null || json.isEmpty()) return;
        try {
            org.json.JSONArray homes = new org.json.JSONArray(json);
            for (int i = 0; i < homes.length(); i++) {
                org.json.JSONObject h = homes.optJSONObject(i);
                if (h == null) continue;
                String id = h.optString("id").trim();
                if (id.isEmpty()) continue;
                String name = h.optString("name").trim();
                homeOrder.add(id);
                homeNames.put(id, name.isEmpty() ? id : name);
                List<String> rooms = new ArrayList<String>();
                org.json.JSONArray arr = h.optJSONArray("rooms");
                if (arr != null) {
                    for (int j = 0; j < arr.length(); j++) {
                        org.json.JSONObject r = arr.optJSONObject(j);
                        if (r == null) continue;
                        String rid = r.optString("id").trim();
                        if (rid.isEmpty() || rooms.contains(rid)) continue;
                        String rname = r.optString("name").trim();
                        rooms.add(rid);
                        roomNames.put(rid, rname.isEmpty() ? rid : rname);
                        homeOfRoom.put(rid, id);
                        // v648：房间自带的 did 名单 —— 设备 bean 上没有家庭/房间字段，
                        // 这份名单是唯一可靠的「这台真机在哪个房间」来源
                        org.json.JSONArray dids = r.optJSONArray("dids");
                        if (dids != null) {
                            for (int k = 0; k < dids.length(); k++) {
                                String did = dids.optString(k, "").trim();
                                if (!did.isEmpty()) roomByDid.put(did, rid);
                            }
                        }
                    }
                }
                roomsByHome.put(id, rooms);
            }
        } catch (Throwable ignored) {
            // 半截清单：能读多少算多少
        }
        // v658：一份家庭都没解析出来（空数组 / 半截）就保留上一次的结果 ——
        // 宁可显示旧的筛选，也不要因为一次读空让整排 chip 消失。
        if (homeOrder.isEmpty() && !realHomeOrder.isEmpty()) return;
        realHomeOrder.clear();
        realHomeOrder.addAll(homeOrder);
        realHomeNames.clear();
        realHomeNames.putAll(homeNames);
        realRoomNames.clear();
        realRoomNames.putAll(roomNames);
        realRoomsByHome.clear();
        realRoomsByHome.putAll(roomsByHome);
        realRoomByDid.clear();
        realRoomByDid.putAll(roomByDid);
        realHomeOfRoom.clear();
        realHomeOfRoom.putAll(homeOfRoom);
    }

    /**
     * v648：把 homes.json 房间里的 did 名单补到设备行上。
     *
     * <p>采集段读不到设备的家庭/房间（宿主 Device 类根本没有这两个字段），
     * 所以 realdevs.json 里那两列常年是空的，表现就是「全部家庭能看到设备、
     * 点进任何一个家庭都是空的」。这里按 did 反查房间、再按房间反查家庭补齐；
     * 行对象本来就已经带出去渲染，就地改字段即可，不重写宿主任何数据。
     */
    private void applyRoomDids(List<RealDeviceAdapter.Row> rows) {
        if (rows == null || rows.isEmpty()) return;
        if (realRoomByDid.isEmpty() && realRoomLocalOverride.isEmpty()) return;
        for (RealDeviceAdapter.Row r : rows) {
            String room = realRoomByDid.get(r.did);
            if (room == null) continue;
            if (r.roomId.isEmpty()) r.roomId = room;
            // 旧清单里的 homeId 可能是别的批次写下的 id，homes.json 里根本不认识它；
            // 这种值留着也筛不出来，按 did 名单重算一次更靠谱
            if (r.homeId.isEmpty() || !realHomeNames.containsKey(r.homeId)) {
                String home = realHomeOfRoom.get(room);
                if (home != null) r.homeId = home;
            }
        }
        // v658：本地刚挪过的设备先按目标房间显示；米家清单追平后自动摘掉（见 loadRealDevices）
        java.util.Iterator<java.util.Map.Entry<String, String>> it =
                realRoomLocalOverride.entrySet().iterator();
        while (it.hasNext()) {
            java.util.Map.Entry<String, String> e = it.next();
            String rid = e.getValue();
            if (rid.equals(realRoomByDid.get(e.getKey()))) {
                it.remove();
                continue;
            }
            for (RealDeviceAdapter.Row r : rows) {
                if (!r.did.equals(e.getKey())) continue;
                r.roomId = rid;
                String home = realHomeOfRoom.get(rid);
                if (home != null) r.homeId = home;
            }
        }
    }

    /**
     * v654：模拟设备的「家庭 / 房间」两排 chip —— 与真实设备面板同一套交互、同一套规则。
     *
     * <p>数据全来自本模块自己的设备清单（{@code SimDevice#homeId} / {@code roomName}），
     * 顺序与组头沿用 {@code DeviceOrder.Layout}（= homes.json 里米家自己的家庭/房间顺序），
     * 所以这两排的先后跟「房间视图」的组顺序完全一致，不会出现两处排序打架。
     *
     * <p>只列「确实有设备」的家庭/房间：只有一个家庭时家庭行整行收起（选了也没得筛），
     * 房间里只剩一个时房间行也收起；当前选中的家庭/房间若被删空，自动退回「全部」。
     */
    private void bindSimScopeChips() {
        final TextView homeDrop = b.pageDevices.simHomeDrop;
        final TextView roomDrop = b.pageDevices.simRoomDrop;
        if (cfg == null) {
            if (homeDrop != null) homeDrop.setVisibility(View.GONE);
            if (roomDrop != null) roomDrop.setVisibility(View.GONE);
            simHomeId = "";
            simRoomId = "";
            return;
        }
        // 家庭：去重后按 homeRank 排；空 homeId 记为「未归属」，不进下拉
        final java.util.LinkedHashSet<String> homes = new java.util.LinkedHashSet<String>();
        for (SimDevice d : cfg.devices) {
            if (!d.enabled) continue;
            homes.add(d.homeId == null ? "" : d.homeId.trim());
        }
        final List<String> homeList = new ArrayList<String>(homes);
        Collections.sort(homeList, new Comparator<String>() {
            @Override
            public int compare(String a, String b) {
                return Integer.compare(orderLayout.homeRank(a), orderLayout.homeRank(b));
            }
        });
        int realHomes = 0;
        for (String h : homeList) if (!h.isEmpty()) realHomes++;
        if (realHomes <= 1) {
            simHomeId = "";
            if (homeDrop != null) homeDrop.setVisibility(View.GONE);
        } else {
            if (!simHomeId.isEmpty() && !homeList.contains(simHomeId)) simHomeId = "";
            List<String> ids = new ArrayList<String>();
            List<String> names = new ArrayList<String>();
            for (String id : homeList) {
                if (id.isEmpty()) continue;
                String name = orderLayout.homeName(id);
                ids.add(id);
                names.add(name == null || name.isEmpty() ? id : name);
            }
            bindScopeDrop(homeDrop, getString(R.string.scope_home),
                    getString(R.string.real_home_all), ids, names, simHomeId, id -> {
                        simHomeId = id;
                        simRoomId = "";
                        bindSimScopeChips();
                        adapter.reload();
                        refreshStatus();
                    });
        }

        // 房间：跟着当前家庭走；家庭没选就列所有家庭下的房间（同名只留一个）
        final java.util.LinkedHashSet<String> rooms = new java.util.LinkedHashSet<String>();
        for (SimDevice d : cfg.devices) {
            if (!d.enabled) continue;
            if (!simHomeId.isEmpty()) {
                String home = d.homeId == null ? "" : d.homeId.trim();
                if (!simHomeId.equals(home)) continue;
            }
            rooms.add(Consts.effectiveRoom(d.roomName));
        }
        final List<String> roomList = new ArrayList<String>(rooms);
        Collections.sort(roomList, new Comparator<String>() {
            @Override
            public int compare(String a, String b) {
                return Integer.compare(orderLayout.roomRank(simHomeId, a), orderLayout.roomRank(simHomeId, b));
            }
        });
        if (roomList.size() <= 1) {
            simRoomId = "";
            if (roomDrop != null) roomDrop.setVisibility(View.GONE);
            return;
        }
        if (!simRoomId.isEmpty() && !roomList.contains(simRoomId)) simRoomId = "";
        List<String> roomIds = new ArrayList<String>();
        List<String> roomNames = new ArrayList<String>();
        for (String room : roomList) {
            roomIds.add(room);
            roomNames.add(room);
        }
        bindScopeDrop(roomDrop, getString(R.string.scope_room),
                getString(R.string.real_room_all), roomIds, roomNames, simRoomId, id -> {
                    simRoomId = id;
                    // v668：选完必须把胶囊重画一遍 —— 只 reload 列表的话，胶囊上还是
                    // 上一次的「全部房间」，要切一次页才更新（用户报的就是这个）。
                    bindSimScopeChips();
                    adapter.reload();
                    refreshStatus();
                });
    }

    /** v667：一级筛选的「下拉胶囊」—— 一颗当前值，点开是全部选项（带勾选）。*/
    private interface ScopePick {
        void onPick(String id);
    }

    /**
     * v667：把一组候选值塞进一颗胶囊。
     *
     * @param pill     目标胶囊；null（老布局/未注入）时静默跳过
     * @param label    级别名（家庭 / 房间）
     * @param allText  「全部」那一项的文字
     * @param ids      候选值，第一项即「全部」用空串表示
     * @param names    与 ids 一一对应的显示名
     * @param selected 当前值，空串＝全部
     */
    private void bindScopeDrop(final TextView pill, final String label, final String allText,
                               final List<String> ids, final List<String> names,
                               final String selected, final ScopePick pick) {
        if (pill == null) return;
        pill.setVisibility(View.VISIBLE);
        String current = allText;
        int at = selected == null || selected.isEmpty() ? -1 : ids.indexOf(selected);
        if (at >= 0) current = names.get(at);
        pill.setText(getString(R.string.scope_drop_format, label, current));
        pill.setOnClickListener(v -> {
            // v668：这里原来用 PopupMenu —— 那是系统默认皮肤（直角、自带大留白、
            // 跟模块的玻璃卡完全两套语言）。改用 Ui.list：跟行菜单、家庭/房间选择
            // 同一套标题 + 列表弹窗，圆角与底色都跟模块一致。
            String mark = "✓  ";
            final CharSequence[] items = new CharSequence[ids.size() + 1];
            items[0] = (at < 0 ? mark : "") + allText;
            for (int i = 0; i < ids.size(); i++) {
                String id = ids.get(i);
                items[i + 1] = ((selected != null && id.equals(selected)) ? mark : "") + names.get(i);
            }
            Ui.list(this, label, items, (d, which) -> {
                d.dismiss();
                pick.onPick(which == 0 ? "" : ids.get(which - 1));
            });
        });
    }

    /** 真实设备的家庭下拉：全部家庭 + 每个家庭。只有一个家庭时不占位置。*/
    private void bindRealHomeChips() {
        if (realHomeOrder.size() <= 1) {
            realHomeId = "";
            b.pageDevices.realHomeDrop.setVisibility(View.GONE);
            return;
        }
        List<String> names = new ArrayList<String>();
        for (String id : realHomeOrder) {
            String name = realHomeNames.get(id);
            names.add(name == null || name.isEmpty() ? id : name);
        }
        bindScopeDrop(b.pageDevices.realHomeDrop, getString(R.string.scope_home),
                getString(R.string.real_home_all), new ArrayList<String>(realHomeOrder), names,
                realHomeId, id -> {
                    realHomeId = id;
                    realRoomId = "";
                    loadRealDevices();
                });
    }

    /** 真实设备的房间下拉：跟着当前家庭走；家庭没选就列全部家庭下的房间。没有房间就收起。*/
    private void bindRealRoomChips() {
        List<String> rooms = new ArrayList<String>();
        if (!realHomeId.isEmpty()) {
            List<String> one = realRoomsByHome.get(realHomeId);
            if (one != null) rooms.addAll(one);
        } else {
            for (String hid : realHomeOrder) {
                List<String> one = realRoomsByHome.get(hid);
                if (one == null) continue;
                for (String rid : one) if (!rooms.contains(rid)) rooms.add(rid);
            }
        }
        TextView pill = b.pageDevices.realRoomDrop;
        if (rooms.isEmpty()) {
            if (pill != null) pill.setVisibility(View.GONE);
            if (!realRoomId.isEmpty()) realRoomId = "";
            return;
        }
        if (!realRoomId.isEmpty() && !rooms.contains(realRoomId)) realRoomId = "";
        List<String> names = new ArrayList<String>();
        for (String rid : rooms) {
            String name = realRoomNames.get(rid);
            names.add(name == null || name.isEmpty() ? rid : name);
        }
        bindScopeDrop(pill, getString(R.string.scope_room),
                getString(R.string.real_room_all), rooms, names, realRoomId, id -> {
                    realRoomId = id;
                    loadRealDevices();
                });
    }

    /**
     * 列表装配 + 底部浮条的滚动收放：往下翻滑走、往上翻回来。
     * 点击 / 长按 / 拖拽排序照常，收放只动浮条自身，不拦事件。
     */
    private void bindListAndGestures() {
        adapter = new DeviceAdapter();
        b.pageDevices.deviceList.setLayoutManager(new LinearLayoutManager(this));
        b.pageDevices.deviceList.setAdapter(adapter);
        touchHelper = new ItemTouchHelper(new ReorderCallback());
        touchHelper.attachToRecyclerView(b.pageDevices.deviceList);
        tabs.bindHideOnScroll(b.pageDevices.deviceList);
        // v645：真实设备清单是另一条只读列表，独立 adapter；拖拽只挂在模拟设备那条上
        realAdapter = new RealDeviceAdapter();
        realAdapter.setOnRowAction(this::showRealRowMenu);
        realAdapter.setOnDragStart(h -> {
            if (realTouchHelper != null) realTouchHelper.startDrag(h);
        });
        b.pageDevices.realList.setLayoutManager(new LinearLayoutManager(this));
        b.pageDevices.realList.setAdapter(realAdapter);
        // v656：真实设备也能拖 —— 拖的是本模块自己的显示顺序（config.json 的 realOrder），
        // 米家侧顺序不动（那部分只有米家自己能改，见附一百一十八）
        realTouchHelper = new ItemTouchHelper(new RealReorderCallback());
        realTouchHelper.attachToRecyclerView(b.pageDevices.realList);
        tabs.bindHideOnScroll(b.pageDevices.realList);
        styleScopeSegments();
    }

    /** 功能栏、批量栏、搜索框、「更多」页各行的点击与文本监听。*/
    private void bindActions() {
        b.pageDevices.segSim.setOnClickListener(v -> setDeviceScope(false));
        b.pageDevices.segReal.setOnClickListener(v -> setDeviceScope(true));
        b.pageDevices.btnAdd.setOnClickListener(v -> addBlank());
        b.btnMijiaEntry.setOnClickListener(v -> openMijiaApp());
        checkCatalogQuietly();
        b.pageDevices.sortDrop.setOnClickListener(v -> showSortMenu());
        b.pageDevices.btnSearch.setOnClickListener(v -> {
            boolean open = b.pageDevices.searchRow.getVisibility() != View.VISIBLE;
            b.pageDevices.searchRow.setVisibility(open ? View.VISIBLE : View.GONE);
            syncFilterChips();
            if (open) {
                b.pageDevices.searchBox.requestFocus();
            } else {
                b.pageDevices.searchBox.setText("");
                b.pageDevices.searchClear.setVisibility(View.GONE);
                updateSearchHit();
            }
        });
        b.pageDevices.searchBox.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s1, int a, int b2, int c) { }
            @Override public void onTextChanged(CharSequence s1, int a, int b2, int c) { }
            @Override public void afterTextChanged(android.text.Editable e) {
                filter = e == null ? "" : e.toString().trim();
                if (b.pageDevices.searchClear != null) {
                    b.pageDevices.searchClear.setVisibility(filter.isEmpty() ? View.GONE : View.VISIBLE);
                }
                // 150ms 内的连续输入合成一次重建；长度短时体感无差别，设备多时不掉帧
                searchUi.removeCallbacks(searchApply);
                searchUi.postDelayed(searchApply, 150L);
            }
        });
        // v548：清除按钮与总览页一致，不用再点一次「搜索」收起才清空
        b.pageDevices.searchClear.setOnClickListener(v -> {
            b.pageDevices.searchBox.setText("");
            updateSearchHit();
        });
        b.pageDevices.batchExit.setOnClickListener(v -> exitSelection());
        b.pageDevices.batchAll.setOnClickListener(v -> {
            if (cfg == null) return;
            // v561：只对「当前看得见的那批」生效。以前是全量 cfg.devices，
            // 搜索/房间视图把列表滤成 3 台时按全选会悄悄选上 30 台，
            // 接着批量删除就把屏幕外的设备一起删了。
            List<String> visible = adapter.visibleDids();
            if (visible.isEmpty()) {
                // v562：搜索没命中时可见集是空的，点「全选」以前是静默返回，看着像按钮坏了
                Toasts.show(this, "当前没有可选的设备（先把搜索框清空或换个关键词）");
                return;
            }
            if (selected.containsAll(visible)) selected.removeAll(visible);
            else selected.addAll(visible);
            if (selected.isEmpty()) selectionMode = false;
            refreshBatchBar();
            adapter.notifyItemRangeChanged(0, adapter.getItemCount(), PAYLOAD_SELECTION);
        });
        b.pageDevices.batchRoom.setOnClickListener(v -> batchChangeRoom());
        b.pageDevices.batchModel.setOnClickListener(v -> batchChangeModel());
        b.pageDevices.batchOn.setOnClickListener(v -> batchEnable(true));
        b.pageDevices.batchOff.setOnClickListener(v -> batchEnable(false));
        b.pageDevices.batchReset.setOnClickListener(v -> batchReset());
        b.pageDevices.batchExport.setOnClickListener(v -> batchExport());
        b.pageDevices.batchDelete.setOnClickListener(v -> batchDelete());
        b.pageDevices.undoDo.setOnClickListener(v -> doUndo());
        b.pageDevices.undoClose.setOnClickListener(v -> b.pageDevices.undoBar.setVisibility(View.GONE));
        updateSortButtons();   // 开局不排序：两颗都是空闲态，列表就是配置里存的原顺序

        // 「更多」页：状态块、总开关下面就是原来 ⋮ 菜单的逐行入口
        b.pageMore.rowShellCommand.setOnClickListener(v ->
                startActivity(new Intent(this, ShellCommandActivity.class)));
        b.pageMore.rowIrShellCommand.setOnClickListener(v ->
                startActivity(new Intent(this, IrShellCommandActivity.class)));
        b.pageMore.rowHealth.setOnClickListener(v ->
                startActivity(new Intent(this, HealthActivity.class)));
        b.pageMore.rowHaOverview.setOnClickListener(v ->
                startActivity(new Intent(this, HaOverviewActivity.class)));
        b.pageMore.rowHaSettings.setOnClickListener(v ->
                HaSettingsSheet.show(this, cfg, this::persist, () -> persistQuiet(), this::refreshStatus));
        b.pageMore.rowMoreSwitches.setOnClickListener(v -> GlobalSwitches.show(this, this::refreshStatus));
        b.pageMore.rowRestorePrevious.setOnClickListener(v ->
                Ui.list(this, "恢复什么", new String[]{"设备配置上一版", "语音指令表上一版"}, (d, which) -> {
                    if (which == 1) {
                        showPage(BottomTabs.TAB_VOICE, true);
                        if (voicePage != null) voicePage.rollbackFromCenter();
                        return;
                    }
                    restorePreviousConfig();
                }));
        b.pageMore.rowRestartScope.setOnClickListener(v -> confirmRestartScope());
        b.pageMore.rowCheckUpdate.setOnClickListener(v -> checkUpdate());
        // v562：启动时自动检查的开关（重开即查一次，供「刚关又想验证」的场景）
        b.pageMore.switchUpdateAuto.setChecked(updateAutoEnabled());
        b.pageMore.switchUpdateAuto.setOnCheckedChangeListener((v, on) -> {
            setUpdateAutoEnabled(on);
            Toasts.show(this, getString(on ? R.string.msg_update_auto_on : R.string.msg_update_auto_off));
            if (on) checkUpdate(true);
        });
        b.pageMore.rowUsageAbout.setOnClickListener(v -> showUsageAbout());
        // v637：语音页那三颗「导出 / 导入 / 回退到备份」收进这里，同一件事只留一套入口。
        b.pageMore.rowImportConfig.setOnClickListener(v ->
                Ui.list(this, "导入什么", new String[]{"全部设备配置", "语音指令表"}, (d, kind) -> {
                    if (kind == 1) {
                        showPage(BottomTabs.TAB_VOICE, true);
                        if (voicePage != null) voicePage.importFromCenter();
                        return;
                    }
                    // 文件 / 剪贴板共用同一套识别逻辑，入口原来拆成两个菜单项，这里合成一步
                    Ui.list(this, "从哪里导入", new String[]{"从文件", "从剪贴板"}, (d2, which) -> {
                        if (which == 0) importLauncher.launch("application/json");
                        else importFromClipboard();
                    });
                }));
        // v555：导出入口收成一个「导出中心」：先选范围，再选落点，避免首页/批量/更多三处的
        // 导出各说各话；语音指令表和历史流水也在这里统一分流。
        b.pageMore.rowExportConfig.setOnClickListener(v -> Ui.list(this, "导出什么", new String[]{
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
                // v569：以前这里只是「跳过去看一眼」，用户选了「导出语音指令表」却一个文件都没拿到。
                // 现在跳过去后直接把语音页的格式选择弹出来（JSON / CSV / 两个都导）。
                showPage(BottomTabs.TAB_VOICE, true);
                if (voicePage != null) voicePage.exportFromCenter();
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

        b.pageMore.switchInject.setOnCheckedChangeListener((v, checked) -> {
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
        invalidateSlowSignals();
        UiBackend.wakeHost(this);
        loadAndRefresh();
        adoptPendingUndo();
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
        if (hasFocus) {
            // v567：从米家/小爱切回来，重新给 60 秒快速窗口
            statusFastUntil = System.currentTimeMillis() + STATUS_FAST_WINDOW_MS;
            pollStatusOnce();
        }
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
                        statusTickHandler.postDelayed(this, statusPollDelay());
                    }
                }
            };
        }
        statusTickHandler.removeCallbacks(statusTick);
        // 回前台：重新进入「快速通道」，接下来 60 秒 3 秒一跳
        statusFastUntil = System.currentTimeMillis() + STATUS_FAST_WINDOW_MS;
        statusTickHandler.postDelayed(statusTick, STATUS_POLL_MS);
        pollStatusOnce();   // 进来先对一次，别让用户盯着旧结论等 3 秒
    }

    /** 当前该按多快轮询：快速窗口内 3 秒，之后 15 秒。*/
    private long statusPollDelay() {
        return System.currentTimeMillis() < statusFastUntil ? STATUS_POLL_MS : STATUS_POLL_SLOW_MS;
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
        if (isFinishing() || b == null || b.pageMore.statusText == null) return;
        try {
            String text = composeStatusText();
            if (!text.contentEquals(b.pageMore.statusText.getText())) {
                b.pageMore.statusText.setText(text);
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
    private static final long REMOVED_CHECK_TTL_MS = 5_000L;
    private long removedCheckedAt;

    private void syncRemovedFromHost() {
        if (cfg == null) return;
        // v564：回前台、切 tab 都会走这里，5 秒内重复回来不必再敲一次 Provider
        long now = System.currentTimeMillis();
        if (now - removedCheckedAt < REMOVED_CHECK_TTL_MS) return;
        removedCheckedAt = now;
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
        if (DeviceActions.deleteMany(this, cfg, hits) == null) {
            Toasts.show(this, Ui.fail(this, R.string.what_delete, R.string.fail_channel));
            return;
        }
        applyHomeRoomOrder();
        loadAndRefresh();
        Toasts.show(this, "已同步删除 " + hits.size() + " 台");
    }

    private void loadAndRefresh() {
        UiBackend.ensure(this);
        cfg = UiBackend.config();
        b.pageMore.switchInject.setChecked(cfg.injectEnabled);
        applyHomeRoomOrder();
        bindSimScopeChips();
        // v564：内容没变就别整表重建。从编辑页/详情页切回来时，以前每次都会
        // notifyDataSetChanged 一遍（所有行重新绑定 + 图标重新解码），设备多时回去那一下明显发涩。
        String key = reloadKey();
        if (!key.equals(lastReloadKey)) {
            adapter.reload();
            lastReloadKey = key;
        }
        refreshStatus();
    }

    /** 上一次重建列表时的「状态指纹」；相同就不重建。*/
    private String lastReloadKey;

    private String reloadKey() {
        if (cfg == null) return "";
        return cfg.updatedAt + "|" + cfg.devices.size() + "|" + cfg.injectEnabled
                + "|" + filter + "|" + roomView + "|" + sortField + "|" + sortDesc
                + "|" + simHomeId + "|" + simRoomId;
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
        // v564：先比归属再决定要不要读 homes.json。以前第一行就 readLayout()，
        // 于是每次回前台（哪怕只是从详情页退回来）都要跨进程把房间清单读一遍。
        Map<String, String> now = DeviceOrder.membershipOf(cfg.devices);
        if (orderMembership == null) {          // 首次进界面：只记基线，不做写入
            orderMembership = now;
            ensureOrderLayout();
            return;
        }
        if (orderMembership.equals(now)) return;
        orderMembership = now;
        ensureOrderLayout(true);
        if (!DeviceOrder.regroup(cfg.devices, orderLayout)) return;
        persistQuiet();
        orderMembership = DeviceOrder.membershipOf(cfg.devices);
    }

    /**
     * 房间顺序依据（homes.json）按需加载：同一份配置进来多次只读一次，
     * 超过 {@link #ORDER_LAYOUT_TTL_MS} 或归属真变了才重读。
     */
    private static final long ORDER_LAYOUT_TTL_MS = 30_000L;
    private long orderLayoutAt;

    private void ensureOrderLayout() {
        ensureOrderLayout(false);
    }

    private void ensureOrderLayout(boolean force) {
        long now = System.currentTimeMillis();
        if (!force && orderLayout != null && now - orderLayoutAt < ORDER_LAYOUT_TTL_MS) return;
        orderLayout = DeviceOrder.readLayout(this);
        orderLayoutAt = now;
    }

    /** 状态卡文本：纯计算，构造与轮询共用；不碰列表、不碰适配器。*/
    private String composeStatusText() {
        // v564：同一轮只读一次米家报告。以前 hostInjected / hostCapturedAt / 底下的
        // hostReportLine、localVersionLine 各自去 Provider 读一遍同一份 report，
        // 3 秒一跳的轮询里等于每秒重复解析三遍；顺带把「有没有装米家」「Provider 通不通」
        // 这种几十秒才变一次的信号缓存起来，别每跳都敲一次 Binder。
        final org.json.JSONObject report = UiBackend.hostReport(this);
        final String mineVersion = UiBackend.moduleVersion(this);
        boolean self = UiBackend.moduleActive();
        boolean host = UiBackend.injected(report, mineVersion);
        long hostAt = UiBackend.capturedAt(report);
        int voiceN = voiceCapturesCached();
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
        boolean provider = providerAliveCached();
        boolean installed = targetInstalledCached();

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
            String voiceState;
            if (voiceAlive) {
                voiceState = voiceFreshTip ? "已重启，打开小爱即生效（已有 " + voiceN + " 条）"
                                           : "已生效（" + voiceN + " 条）";
            } else if (!voiceInstalledCached()) {
                voiceState = "未生效（未安装小爱）";
            } else {
                voiceState = "未生效（勾小爱作用域）";
            }
            sb.append('\n').append("小爱语音：").append(voiceState);
        }

        // 第二行只剩保存时间：设备台数已经挪到下面功能栏那行，同一个数不在这儿再说一遍
        sb.append('\n').append("保存时间：")
                .append(UiBackend.timeText(cfg == null ? 0L : cfg.updatedAt));

        // 第三行：本机模块版本；只有与米家进程 Hook 版本不一致时才提示重启（细节在 UiBackend）
        sb.append('\n').append(UiBackend.localVersionLine(this, report));

        // 第四行：米家侧上报（字段不变，排版改成缩进对齐）
        sb.append('\n').append(UiBackend.hostReportLine(this, report));

        // 异常兜底提示：只在真出问题时追加，正常状态保持干净的四行。
        // 「未安装米家」已经并进第一行的括号里，不再单独占一行重复说。
        if (!active) sb.append('\n').append("怎么办：LSPosed 启用本模块 → 勾小爱/米家作用域 → 重启作用域。");
        else if (!provider) sb.append('\n').append(getString(R.string.msg_provider_dead));
        if (StateBridge.rootConfigShadowed()) sb.append('\n').append(getString(R.string.lbl_root_hint));
        return sb.toString();
    }

    /* ---------- 慢变信号缓存（v564） ---------- */

    /** Provider 通不通、米家装没装，都是几十秒尺度的事，3 秒一跳的轮询不必每次都问。*/
    private static final long SLOW_SIGNAL_TTL_MS = 30_000L;
    private boolean providerAliveCache;
    private long providerAliveAt;
    private boolean targetInstalledCache;
    private long targetInstalledAt;
    private boolean voiceInstalledCache;
    private long voiceInstalledAt;
    private boolean slowSignalValid;

    private boolean providerAliveCached() {
        long now = System.currentTimeMillis();
        if (!slowSignalValid || now - providerAliveAt > SLOW_SIGNAL_TTL_MS) {
            providerAliveCache = UiBackend.providerAlive(this);
            providerAliveAt = now;
            slowSignalValid = true;
        }
        return providerAliveCache;
    }

    private boolean voiceInstalledCached() {
        long now = System.currentTimeMillis();
        if (voiceInstalledAt == 0 || now - voiceInstalledAt > SLOW_SIGNAL_TTL_MS) {
            voiceInstalledCache = UiBackend.voiceInstalled(this);
            voiceInstalledAt = now;
        }
        return voiceInstalledCache;
    }

    private boolean targetInstalledCached() {
        long now = System.currentTimeMillis();
        if (targetInstalledAt == 0 || now - targetInstalledAt > SLOW_SIGNAL_TTL_MS) {
            targetInstalledCache = UiBackend.targetInstalled(this);
            targetInstalledAt = now;
        }
        return targetInstalledCache;
    }

    /** 保存过配置 / 切回前台 / 重启过作用域后，这些信号就该重问了。*/
    private void invalidateSlowSignals() {
        slowSignalValid = false;
        targetInstalledAt = 0;
        voiceInstalledAt = 0;
        voiceCountAt = 0;
    }

    /**
     * 小爱捕获条数：每 3 秒一跳的轮询里，这一项是唯一还在读整份调用日志（Provider 里
     * 最多 200 条）再遍历一遍的活。条数本身是「有就行」的信号，10 秒一批足够 ——
     * 真要立刻看到，切回前台会走 {@link #invalidateSlowSignals()} 重读。
     */
    private static final long VOICE_COUNT_TTL_MS = 10_000L;
    private int voiceCountCache;
    private long voiceCountAt;

    private int voiceCapturesCached() {
        long now = System.currentTimeMillis();
        if (voiceCountAt == 0 || now - voiceCountAt > VOICE_COUNT_TTL_MS) {
            voiceCountCache = UiBackend.voiceCaptures(this);
            voiceCountAt = now;
        }
        return voiceCountCache;
    }

    private void refreshStatus() {
        // 文本可能已经被 3 秒轮询先写好，这里只在真的不同才替换
        String status = composeStatusText();
        if (!status.contentEquals(b.pageMore.statusText.getText())) b.pageMore.statusText.setText(status);

        // v449：首页只报「共 N 台」。「注入 M/N」那个比值要自己减、还要跟下面列表的行数对账，
        // 一旦不一致最容易被当成 bug（启用开关、型号有效性都能让它变），索性整条去掉。
        int enabledN = cfg.enabledDevices().size();
        // 全启用时只说总数；有停用的才补一句，少一个「（启用 N 台）」的括号
        b.pageDevices.deviceCount.setText(enabledN == cfg.size()
                ? "共 " + cfg.size() + " 台"
                : "共 " + cfg.size() + " 台 · 启用 " + enabledN);
        b.pageDevices.emptyHint.setVisibility(cfg.size() == 0 ? View.VISIBLE : View.GONE);
        b.pageDevices.emptyHint.setText(getString(R.string.hint_no_device)
                + (isAnyPathActive() ? "" : "\n" + getString(R.string.msg_module_inactive)));
        refreshBatchBar();
    }

    /** 三路里有没有一条是活的；空列表提示用它决定要不要补一句「去启用模块」。
     *
     *  <p>v571：这里原来直接 {@code UiBackend.voiceCaptures(this)}，等于绕过了上面那个
     *  10 秒缓存 —— refreshStatus（3 秒一跳的轮询里也会走）每跳都在主线程读一整份流水。
     *  条数只是「有没有」的信号，走缓存版即可，切回前台时 {@link #invalidateSlowSignals()}
     *  会把缓存清掉重读。</p>*/
    private boolean isAnyPathActive() {
        return UiBackend.hostInjected(this) || UiBackend.moduleActive()
                || voiceCapturesCached() > 0;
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
        Toasts.show(this, getString(R.string.msg_blank_dropped));
    }

    private void openEditor(String did) {
        Intent i = new Intent(this, DeviceEditActivity.class);
        i.putExtra(DeviceEditActivity.EXTRA_DID, did);
        editorLauncher.launch(i);
    }

    /**
     * v559：单台「重置实时状态」以前点下去就执行、不留退路 —— 面板上手动调过的值
     * （开关、温度、档位）一按全没，而且没有任何回退入口。现在先确认，并把重置前的
     * 覆盖值存进撤销栈，点「撤销」就整份写回。
     */
    private void confirmResetState(final SimDevice d) {
        Ui.confirm(this, "重置实时状态",
                "只清「" + d.name + "」在米家面板上被手动改过的值，回到配置初值；"
                        + "不动配置、房间和 HA 映射，已绑定的真机也不受影响。"
                        + "\n\n重置后可以点底部「撤销」整份还原。",
                getString(R.string.action_reset_state), () -> {
                    Map<String, Object> before = StateBridge.readDevice(this, d.did);
                    // v567：与详情页共用 DeviceActions.resetState，失败原因只说一种
                    String err = DeviceActions.resetState(this, d);
                    if (err != null) {
                        Toasts.show(this, err);
                        return;
                    }
                    BatchUndo undo = new BatchUndo("重置状态「" + d.name + "」");
                    undo.stateBefore.put(d.did, before);
                    pushUndo(undo);
                    showUndoBar();
                    Toasts.show(this, getString(R.string.msg_state_reset));
                    refreshStatus();
                }, null);
    }

    private void confirmDelete(final SimDevice d) {
        Ui.confirm(this, null,
                DeviceActions.deleteConfirmText(this, d),
                getString(R.string.action_delete), () -> {
                    DeviceActions.DeleteReceipt receipt = DeviceActions.delete(this, cfg, d);
                    if (receipt == null) {
                        Toasts.show(this, Ui.saveFail(this, R.string.what_delete));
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
                    afterEdit("已删除「" + d.name + "」");
                });
    }

    /**
     * v660：一台多实体设备（门口四开这类多键开关、情景面板）的按键清单。
     *
     * <p>用户的诉求是列表里只见一台设备，点进去再逐个按键维护 —— 所以图标、名称都按
     * <b>子设备 did</b> 落进 {@code realIcons}/{@code realNames}，米家那边每个按键行
     * 取图时各取各的。卡片大小属于整台设备，这一层不提供。
     */
    private void showEntityPanel(final RealDeviceAdapter.Row parent) {
        if (parent == null) return;
        List<RealDeviceAdapter.Row> kids = realSubsByParent.get(parent.did);
        if (kids == null || kids.isEmpty()) {
            Toasts.show(this, R.string.msg_entities_note);
            return;
        }
        final List<RealDeviceAdapter.Row> list = new ArrayList<RealDeviceAdapter.Row>(kids);
        SimConfig cur = cfg == null ? ConfigRepository.current() : cfg;
        CharSequence[] labels = new CharSequence[list.size()];
        for (int i = 0; i < list.size(); i++) {
            RealDeviceAdapter.Row k = list.get(i);
            boolean iconed = cur != null && !cur.realIcon(k.did).isEmpty();
            labels[i] = iconed ? k.name + " · 已换图标" : k.name;
        }
        Ui.list(this, getString(R.string.title_entities, displayNameOf(parent)),
                getString(R.string.msg_entities_note), labels, (dlg, which) -> {
                    if (which < 0 || which >= list.size()) return;
                    showEntityActions(list.get(which));
                });
    }

    /** v660：单个按键的动作 —— 换图标 / 恢复原图 / 重命名 / 恢复名称。故意没有「卡片大小」。*/
    private void showEntityActions(final RealDeviceAdapter.Row k) {
        if (k == null || k.did.isEmpty()) return;
        SimConfig cur = cfg == null ? ConfigRepository.current() : cfg;
        String iconId = cur == null ? "" : cur.realIcon(k.did);
        final String changeIcon = getString(R.string.action_change_icon);
        final String restoreIcon = getString(R.string.action_restore_icon);
        final String splitChild = getString(R.string.action_split_child);
        final List<String> items = new ArrayList<String>();
        items.add(changeIcon);
        if (!iconId.isEmpty()) items.add(restoreIcon);
        // v665：按键被收进父设备行之后，行本身在列表里就摸不到了 ——
        // 唯一的撤回入口必须留在这里，否则「手滑归并一次就再也拆不开」。
        items.add(splitChild);
        Ui.list(this, k.name, items.toArray(new String[0]), (dlg, which) -> {
            String picked = items.get(which);
            if (changeIcon.equals(picked)) {
                pendingRealIconDid = k.did;
                realIconLauncher.launch(new Intent(this, IconPickerActivity.class));
            } else if (restoreIcon.equals(picked)) {
                if (cfg == null) return;
                cfg.putRealIcon(k.did, "");
                boolean ok = UiBackend.save(this, cfg);
                loadRealDevices();
                Toasts.show(this, ok ? getString(R.string.msg_real_icon_restored)
                        : Ui.saveFail(this, R.string.what_device_icon));
            } else if (splitChild.equals(picked)) {
                if (cfg == null) return;
                cfg.putRealParent(k.did, "");
                cfg.putRealSplit(k.did, true);
                boolean ok = UiBackend.save(this, cfg);
                loadRealDevices();
                Toasts.show(this, ok ? getString(R.string.msg_child_split)
                        : Ui.saveFail(this, R.string.what_device_parent));
            }
        });
    }

    /**
     * v667：从「按键2-离家传感器」里取出父设备名「离家传感器」。
     *
     * <p>米家把多键开关的按键摊成独立设备，显示名是「按键序号-父设备名」，
     * 序号段可能是 按键/情景/开关/键/子键 + 数字。取不到父名返回 null（不参与猜测）。
     */
    private String keyBaseName(String name) {
        if (name == null) return null;
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("^\\s*(按键|情景|开关|子键|键)\\s*\\d+\\s*[-－—_]\\s*(.+?)\\s*$")
                .matcher(name);
        if (!m.matches()) return null;
        String base = m.group(2).trim();
        return base.isEmpty() ? null : base;
    }

    /**
     * v663：真实设备一律显示米家给的名字。
     *
     * <p>v656 曾给真实设备做过「本模块显示名」，但米家里的名字只有米家自己改得了，
     * 只在模块里换个名字对用户没有意义 —— 用户明确要求撤掉这个功能，所以这里也不再读
     * {@code realNames}（旧配置留着不删，只是不生效）。
     */
    private String displayNameOf(RealDeviceAdapter.Row r) {
        return r == null ? "" : r.name;
    }

    /**
     * v653：把选中的图标落到 {@code config.json} 的 realIcons（空串 = 恢复米家原图）。
     *
     * <p>写的是模块自己的配置，不碰宿主库、不碰云端；生效路径是 {@code RealIconHook} 在
     * {@code Device.getIcon()} 处回答 —— 所以只需要米家那边刷新一次列表，不用重启进程。
     *
     * <p>v660：给一台多实体设备的主设备换图时，顺带把它名下<b>还没单独设过图标</b>的按键
     * 一起写上。米家的列表把按键当独立设备各占一行，「只改主设备」在米家里看着就像没生效 ——
     * 逐个设过图的按键不动（尊重用户单独的选择），恢复原图也不连带清（避免把逐键设置误删）。
     */
    private void applyRealIcon(String did, String id) {
        if (cfg == null || did == null || did.isEmpty() || id == null) return;
        cfg.putRealIcon(did, id);
        int touchedSubs = 0;
        String trimmed = id.trim();
        if (!trimmed.isEmpty()) {
            List<RealDeviceAdapter.Row> kids = realSubsByParent.get(did);
            if (kids != null) {
                for (RealDeviceAdapter.Row k : kids) {
                    if (k == null || k.did.isEmpty() || !k.sub) continue;
                    if (!cfg.realIcon(k.did).isEmpty()) continue;
                    cfg.putRealIcon(k.did, trimmed);
                    touchedSubs++;
                }
            }
        }
        boolean ok = UiBackend.save(this, cfg);
        loadRealDevices();
        String msg;
        if (!ok) {
            msg = Ui.saveFail(this, R.string.what_device_icon);
        } else if (trimmed.isEmpty()) {
            msg = getString(R.string.msg_real_icon_restored);
        } else if (touchedSubs > 0) {
            msg = getString(R.string.msg_real_icon_saved_with_subs, touchedSubs);
        } else {
            msg = getString(R.string.msg_real_icon_saved);
        }
        Toasts.show(this, msg);
    }

    /**
     * v653：真实设备行菜单。
     *
     * <p>真实设备的昵称、房间、开关都归米家自己管，模块只做「只影响显示的本地改写」：
     * 换图标（{@code Device.getIcon()} 处回答）+ 卡片大小（{@code CardSizeHook} 按 did 覆盖）。
     * 这两项都写进 {@code config.json} 的 realIcons / realCardSizes，不碰宿主库、不碰云端。
     */
    private void showRealRowMenu(RealDeviceAdapter.Row r) {
        if (r == null || r.did.isEmpty()) return;
        SimConfig cur = cfg == null ? ConfigRepository.current() : cfg;
        String iconId = cur == null ? "" : cur.realIcon(r.did);
        final String changeIcon = getString(R.string.action_change_icon);
        final String restoreIcon = getString(R.string.action_restore_icon);
        final List<String> items = new ArrayList<String>();
        // v660：多实体设备（多键开关/情景面板）先给逐键维护入口，图标按子设备 did 落
        final boolean hasEntities = r.subCount > 0 && realSubsByParent.containsKey(r.did);
        final String manageEntities = hasEntities
                ? getString(R.string.action_manage_entities, r.subCount) : "";
        if (hasEntities) items.add(manageEntities);
        items.add(changeIcon);
        if (!iconId.isEmpty()) items.add(restoreIcon);
        // v663：卡片大小回来了 —— 真机也能设，但米家那边的写入会把这边的档位同步改掉
        // （CardSizeHook 的 WRITE + comFlag 跟随），所以两边谁后改谁说了算。
        final String cardSize = getString(R.string.action_card_size_real);
        items.add(cardSize);
        // v658：移动到房间（同家庭，走米家自己的 moveDevicesToRoom）
        final String moveRoom = getString(R.string.action_move_room);
        items.add(moveRoom);
        // v663：重命名整条撤掉 —— 米家里的名字改不了，只改本模块显示名对用户没意义。
        // 改为「归到父设备」：米家没给 parentId 时，按键默认每台一行，靠这一次指定收成一行。
        final String pickParent = getString(R.string.action_pick_parent);
        final String clearParent = getString(R.string.action_clear_parent);
        final String parentDid = cur == null ? "" : cur.realParent(r.did);
        items.add(pickParent);
        if (!parentDid.isEmpty()) items.add(clearParent);
        Ui.list(this, r.name, items.toArray(new String[0]), (dlg, which) -> {
            String picked = items.get(which);
            if (hasEntities && manageEntities.equals(picked)) {
                showEntityPanel(r);
            } else if (cardSize.equals(picked)) {
                showRealCardSizeMenu(r);
            } else if (moveRoom.equals(picked)) {
                showMoveRealDeviceDialog(r);
            } else if (pickParent.equals(picked)) {
                showRealParentPicker(r);
            } else if (clearParent.equals(picked)) {
                if (cfg == null) return;
                cfg.putRealParent(r.did, "");
                // v665：只清手动指定挡不住宿主 parentId 与 did 形状两条自动来源，
                // 下一次刷新按键又被吸回父设备行 —— 用户说的「撤回无效」就是这个。
                cfg.putRealSplit(r.did, true);
                boolean ok = UiBackend.save(this, cfg);
                loadRealDevices();
                Toasts.show(this, ok ? getString(R.string.msg_parent_cleared)
                        : Ui.saveFail(this, R.string.what_device_parent));
            } else if (changeIcon.equals(picked)) {
                pendingRealIconDid = r.did;
                realIconLauncher.launch(new Intent(this, IconPickerActivity.class));
            } else if (restoreIcon.equals(picked)) {
                if (cfg == null) return;
                cfg.putRealIcon(r.did, "");
                boolean ok = UiBackend.save(this, cfg);
                loadRealDevices();
                Toasts.show(this, ok ? getString(R.string.msg_real_icon_restored)
                        : Ui.saveFail(this, R.string.what_device_icon));
            }
        });
    }

    /**
     * v658：把真实设备挪到别的房间。先选家庭（只有一个就跳过），再选房间。
     *
     * <p>只做<b>同家庭内换房间</b>：米家的设备归属挂在家庭账号上，「换家庭」意味着重新
     * 绑定/重新分享，没有给插件的入口。跨家庭这里如实不给选项，而不是做个假成功。
     */
    private void showMoveRealDeviceDialog(final RealDeviceAdapter.Row r) {
        if (r == null || r.did.isEmpty()) return;
        final List<String> homeIds = new ArrayList<String>();
        final List<String> labels = new ArrayList<String>();
        for (String hid : realHomeOrder) {
            List<String> rooms = realRoomsByHome.get(hid);
            if (rooms == null || rooms.isEmpty()) continue;
            homeIds.add(hid);
            String hn = realHomeNames.get(hid);
            labels.add((hn == null || hn.isEmpty() ? hid : hn) + "  ·  " + rooms.size() + " 个房间");
        }
        if (homeIds.isEmpty()) {
            Toasts.show(this, R.string.msg_move_no_rooms);
            return;
        }
        if (homeIds.size() == 1) {
            showMoveRoomPick(r, homeIds.get(0));
            return;
        }
        Ui.list(this, getString(R.string.title_move_room) + "  ·  " + r.name,
                getString(R.string.msg_move_room_scope),
                labels.toArray(new CharSequence[0]), (dlg, which) -> {
                    if (which < 0 || which >= homeIds.size()) return;
                    showMoveRoomPick(r, homeIds.get(which));
                });
    }

    private void showMoveRoomPick(final RealDeviceAdapter.Row r, final String homeId) {
        List<String> rooms = realRoomsByHome.get(homeId);
        if (rooms == null || rooms.isEmpty()) {
            Toasts.show(this, R.string.msg_move_no_rooms);
            return;
        }
        final List<String> ids = new ArrayList<String>();
        final List<String> names = new ArrayList<String>();
        for (String rid : rooms) {
            if (rid.equals(r.roomId)) continue;      // 已经在这个房间，不用再选
            String rn = realRoomNames.get(rid);
            ids.add(rid);
            names.add(rn == null || rn.isEmpty() ? rid : rn);
        }
        if (ids.isEmpty()) {
            Toasts.show(this, R.string.msg_move_same_room);
            return;
        }
        Ui.list(this, getString(R.string.title_move_room) + "  ·  " + r.name,
                getString(R.string.msg_move_room_hint),
                names.toArray(new CharSequence[0]), (dlg, which) -> {
                    if (which < 0 || which >= ids.size()) return;
                    moveRealDeviceTo(r, ids.get(which), names.get(which));
                });
    }

    /** 发一条 op=moveRoom 命令，等米家进程回执；成功就把本地房间先改过去。*/
    private void moveRealDeviceTo(final RealDeviceAdapter.Row r, final String roomId,
                                  final String roomName) {
        Toasts.show(this, getString(R.string.msg_move_room_working, roomName));
        Bg.io("real-move-room", () -> {
            String reply = null;
            long seq = 0L;
            // v665：Provider 拒收时（没有 seq）要把它给的原因原样带出来，
            // 不能一律说成「命令没被米家进程收走」—— 上一版就是这么被误导了一整轮。
            String reject = "";
            try {
                org.json.JSONObject cmd = new org.json.JSONObject();
                cmd.put("op", "moveRoom");
                cmd.put("roomId", roomId);
                org.json.JSONArray arr = new org.json.JSONArray();
                arr.put(r.did);
                cmd.put("dids", arr);
                reply = com.mijia.devicesim.core.ConfigChannel.controlResult(this, cmd.toString());
                if (reply != null) {
                    org.json.JSONObject head = new org.json.JSONObject(reply);
                    seq = head.optLong("seq", 0L);
                    if (seq <= 0) {
                        reject = head.optString("error", "");
                        if (reject.isEmpty()) reject = "accepted=false";
                    }
                }
            } catch (Throwable ignored) {
            }
            String wait = seq > 0
                    // v667：命令可能落在子进程被跳过、等米家主进程起来才执行，
                    // 15 秒常常等不到（冷启动 + 钩子装配 + 搬房间本身），放宽到 35 秒。
                    ? com.mijia.devicesim.core.ConfigChannel.controlWait(this, seq, 35000L) : null;
            boolean ok = false;
            String err = "";
            if (wait != null) {
                // v663：回执里的 ok / error 在嵌套的 ack 对象里，外层只有 matched/ok。
                // v661 只读了外层 error（永远没有），所以任何失败都显示成「no-ack」，
                // 连米家回的原话（比如 "roomId is empty" / "plugin service not connected"）
                // 都被吞掉了 —— 这就是这个提示看不出原因的直接原因。
                try {
                    org.json.JSONObject envelope = new org.json.JSONObject(wait);
                    boolean matched = envelope.optBoolean("matched", envelope.has("ack"));
                    org.json.JSONObject ack = envelope.optJSONObject("ack");
                    if (ack == null) {
                        ok = envelope.optBoolean("ok", false);
                    } else {
                        ok = ack.optBoolean("ok", false);
                        err = ack.optString("error", "");
                    }
                    if (!ok && err.isEmpty()) {
                        err = matched ? getString(R.string.err_move_no_reason) : "no-ack";
                    }
                } catch (Throwable ignored) {
                }
            } else if (!reject.isEmpty()) {
                // 命令被 Provider 当场拒收（没写进 cmd.json），原因就是它给的那个
                err = getString(R.string.err_move_rejected, reject);
            } else {
                // 连 Provider 都没回话：命令可能压根没写进去（模块进程被冻结）或 binder 挂了
                err = getString(R.string.err_move_no_ack);
            }
            final boolean done = ok;
            final String reason = err;
            runOnUiThread(() -> {
                if (done) {
                    realRoomLocalOverride.put(r.did, roomId);
                    Toasts.show(this, getString(R.string.msg_move_room_done, roomName));
                    loadRealDevices();
                } else {
                    Toasts.show(this, getString(R.string.msg_move_room_fail,
                            reason.isEmpty() ? "no-ack" : reason));
                }
            });
        });
    }

    private void showRowMenu(SimDevice d) {
        // v383：编辑模拟设备（点行直接进）、真设备转发（转发开关已在编辑页）从长按菜单移除。
        // v397：新增「导出此设备配置」，导出后可直接粘回来按 DID 增量导入。
        // v473：危险项（删除）沉到最后，常用项（复制、导出）提前。
        // v638：置顶 / 上移 / 下移 / 卡片大小 / 多选 全部撤掉 ——
        //   排序在列表里拖就是（右侧拖拽条），卡片大小在编辑页那个下拉里，
        //   多选改成「长按行直接进选择态」，都不该在这里再摆一份入口。
        String[] items = {
                getString(R.string.title_device_detail),
                "复制到…（新设备 / 同型号已有）",
                "导出此设备配置",
                "属性历史",
                getString(R.string.action_reset_state),
                getString(R.string.action_delete),
        };
        Ui.list(this, d.name + "\n" + d.did, items, (dialog, which) -> {
            if (which == 0) openDetail(d);
            else if (which == 1) showCopyMenu(d);
            else if (which == 2) exportDevice(d);
            else if (which == 3) showHistory(d);
            else if (which == 4) confirmResetState(d);
            else if (which == 5) confirmDelete(d);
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
                Toasts.show(this, "这台还没有 HA 映射，先到编辑页配好再复制");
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
                Toasts.show(this, "已克隆 " + created.size() + " 台「"
                        + SimDevice.plainName(src.name, src.model) + "」");
            }
        });
    }

    /** 单设备配置导出：复制到剪贴板，粘回来即按 DID 判定新增/覆盖/跳过。 */
    private void exportDevice(final SimDevice d) {
        // v565：实现收进 DeviceActions.exportOne，与详情页那份合并（顺带去掉 askRedaction 这层空壳）
        Ui.redactChoice(this, redact -> DeviceActions.exportOne(this, d, redact));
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
    /* ---------- 启动时静默检查更新（v562） ---------- */

    /** 界面偏好，不进 config.json：它不是模块行为，只是这个 App 的界面习惯。*/
    private static final String PREFS_UPDATE = "update_check";
    private static final String KEY_UPDATE_AUTO = "auto";
    private static final String KEY_UPDATE_AT = "last_at";
    /** 静默检查最短间隔：一天。手动检查不受这个限制。*/
    private static final long UPDATE_INTERVAL_MS = 24L * 3600L * 1000L;

    /**
     * 型号库早就有「启动时静默检查」，模块自身版本却只能进「更多」手点一次，
     * 同一个 App 里两套更新行为。这里补上：默认开、一天最多一次、失败不打扰，
     * 只在真发现新版本时弹一次确认（和手动检查共用同一段解析）。
     */
    private boolean updateAutoEnabled() {
        return getSharedPreferences(PREFS_UPDATE, MODE_PRIVATE).getBoolean(KEY_UPDATE_AUTO, true);
    }

    private void setUpdateAutoEnabled(boolean on) {
        getSharedPreferences(PREFS_UPDATE, MODE_PRIVATE).edit()
                .putBoolean(KEY_UPDATE_AUTO, on).apply();
    }

    private void maybeAutoCheckUpdate() {
        SharedPreferences p = getSharedPreferences(PREFS_UPDATE, MODE_PRIVATE);
        if (!p.getBoolean(KEY_UPDATE_AUTO, true)) return;
        long last = p.getLong(KEY_UPDATE_AT, 0L);
        long now = System.currentTimeMillis();
        if (last > 0 && now - last < UPDATE_INTERVAL_MS) return;
        p.edit().putLong(KEY_UPDATE_AT, now).apply();
        // 等首屏画完再发请求：启动路径上别和配置加载抢时间片
        b.getRoot().postDelayed(() -> {
            if (!isFinishing() && !isDestroyed()) checkUpdate(true);
        }, 1500L);
    }

    /** 手动入口。*/
    private void checkUpdate() {
        checkUpdate(false);
    }

    /**
     * @param silent 启动时的静默检查：不提示「正在检查」、失败不打扰、已是最新也不打扰，
     *               只有真发现更高版本才弹一次。
     */
    private void checkUpdate(final boolean silent) {
        if (!silent) Toasts.show(this, "正在检查更新…");
        Bg.io("update-check", () -> {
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
                // v563：静默检查的「不打扰」判定必须排在所有分支之前。
                // 以前 404 的分支写在它上面，仓库没发 Release 时每次启动都会弹一次确认框。
                if (silent && (http <= 0 || http == 401 || http == 403 || http == 404
                        || http == 429 || http >= 500 || text.isEmpty())) {
                    return;
                }
                if (http == 404) {
                    Ui.confirm(this, "还没有 Release",
                            "仓库目前没有发布 Release，可以打开 Releases 页看提交记录。",
                            "打开 Releases", "稍后", () -> openReleases(), null);
                    return;
                }
                if (http == 403 || http == 429) {
                    Toasts.show(this, "检查更新失败：GitHub 限流（未登录每小时 60 次），"
                            + "过一会儿再试，或直接打开 Releases 页看");
                    return;
                }
                if (http == 401) {
                    Toasts.show(this, "检查更新失败：GitHub 拒绝了请求（401），稍后重试或打开 Releases 页");
                    return;
                }
                if (http >= 500) {
                    Toasts.show(this, "检查更新失败：GitHub 服务端异常（" + http + "），稍后再试");
                    return;
                }
                if (text.isEmpty() || text.startsWith("{\"error\"")) {
                    boolean net = !text.isEmpty();
                    Toasts.show(this, net ? "检查更新失败：网络不可达或超时"
                            : "检查更新失败：GitHub 返回了空内容");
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
                        if (!silent) Toasts.show(this, "已是最新（" + BuildConfig.VERSION_NAME + "）");
                        return;
                    }
                    Ui.confirm(this, "发现新版本 " + (tag.isEmpty() ? label : tag),
                            (label.isEmpty() ? "" : label + "\n\n")
                                    + "当前：" + BuildConfig.VERSION_NAME,
                            "打开 Releases", "稍后", () -> openUrl(url), null);
                } catch (Throwable t) {
                    Toasts.show(this, "检查更新失败：返回内容不是 Release");
                }
            });
        });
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
        // v565：房间视图按米家的家庭/房间顺序分组显示，排序在这边看不太出来，
        // 却会把底层顺序改掉（退出房间视图才发现列表被重排过）—— 干脆不受理，说清原因。
        if (roomView) {
            Toasts.show(this, "房间视图按米家的房间顺序显示；先点「房间」切回列表再排序");
            return;
        }
        if (sortField != field) {
            // 从「不排序」或另一颗切过来：先记原顺序（已经在排序里换字段就不重记），这颗从正序开始
            if (sortField == 0) orderBeforeSort = didsOf(cfg.devices);
            sortField = field;
            sortDesc = false;
        } else if (!sortDesc) {
            sortDesc = true;
        } else {
            // 第三下：取消排序，恢复成点排序之前那份顺序
            // v564：重启之后没有「点排序之前」那份快照了（它只在内存），此时清掉高亮
            // 却什么都不改，就是个假动作。宁可不动，把话说明白。
            if (orderBeforeSort == null) {
                Toasts.show(this, "排序结果已经写进设备顺序，重启后回不到排之前的排列；"
                        + "想调整位置直接拖动行右侧把手");
                return;
            }
            sortField = 0;
            sortDesc = false;
            restoreOrderBeforeSort();
            updateSortButtons();
            saveSortState();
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
        saveSortState();
        applyOrder(ordered);
    }

    /** v563：实现搬到 {@link DeviceOrder#liftPinned}，详情页切置顶也走同一份。*/
    private List<SimDevice> liftPinned(List<SimDevice> src) {
        return DeviceOrder.liftPinned(src);
    }

    /** 按 did 在配置里找一台（撤销插回前的重复检查用）。*/
    private static SimDevice findByDid(SimConfig c, String did) {
        if (c == null || did == null) return null;
        for (SimDevice d : c.devices) if (did.equals(d.did)) return d;
        return null;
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

    /**
     * v667：四段筛选并成一颗「排序：xxx ▾」——文本只反映当前用的那一种，
     * 方向（正序/倒序）留在弹出层的勾选里，胶囊本身不再被箭头撑宽。
     */
    private void updateSortButtons() {
        TextView pill = b.pageDevices.sortDrop;
        if (pill == null) return;
        String field = getString(sortField == 2 ? R.string.sort_time : R.string.sort_name);
        pill.setText(getString(R.string.sort_prefix, field));
        syncFilterChips();
    }

    /** 分段控件选中态：名称/时间看 sortField，房间看 roomView，搜索看搜索框是否展开。
     *  选中段亮淡绿底 + 深绿字，未选中段透明只留水波 —— 四段在同一颗胶囊里看不出边界，
     *  所以必须有明确的「哪个是开着的」。*/
    private void syncFilterChips() {
        TextView pill = b.pageDevices.sortDrop;
        if (pill != null) {
            boolean sorting = sortField != 0 && !roomView;
            pill.setTextColor(getColor(sorting || roomView ? R.color.accent_deep : R.color.ink));
            // 房间视图是「排序」里的第三项，选中时胶囊文本改成「排序：房间」
            if (roomView) pill.setText(getString(R.string.sort_prefix, getString(R.string.row_room)));
        }
        styleChip(b.pageDevices.btnSearch, b.pageDevices.searchRow.getVisibility() == View.VISIBLE);
    }

    /**
     * v667：排序下拉 —— 名称 / 时间 / 房间。
     *
     * <p>「房间」就是原来的房间视图（按米家家庭/房间顺序分组），合并进来之后
     * 顶栏不再需要单独的「房间」段；选中项前面打勾，方向（正序/倒序）跟着名称/时间走。
     */
    private void showSortMenu() {
        if (cfg == null) return;
        String mark = "✓  ";
        CharSequence[] items = new CharSequence[]{
                (sortField == 1 && !roomView ? mark : "") + getString(R.string.sort_by_name),
                (sortField == 2 && !roomView ? mark : "") + getString(R.string.sort_by_time),
                (roomView ? mark : "") + getString(R.string.sort_by_room)};
        Ui.list(this, getString(R.string.sort_title), items, (d, which) -> {
            d.dismiss();
            if (which == 2) {
                roomView = !roomView;
                syncFilterChips();
                updateSortButtons();
                adapter.reload();
                lastReloadKey = reloadKey();
                return;
            }
            if (roomView) {
                roomView = false;
                syncFilterChips();
            }
            toggleSort(which == 1 ? 2 : 1);
        });
    }

    private void styleChip(TextView v, boolean on) {
        // v450 起选中态是绿色实心 + 白字（与「新增设备」同款）；v451 把皮肤收进 UiKit，
        // 首页和设备选择器不再各写一份。
        // v562：未选中态的字色从 ink 改成 ink_muted，与 HA 总览页的筛选胶囊同一条视觉规则
        //（关＝淡墨、开＝绿底白字）。底不同只是因为它套在白药丸外壳里，透明段才看得出边界。
        UiKit.chip(v, on, R.drawable.bg_pill_ripple, R.color.ink_muted);
    }

    /** 排完立刻落库：界面顺序就是注入顺序（sort 重新编号）。
     *  排序只影响显示/注入顺序，动作本身就是即时可见的，不再弹 toast 挡住列表。*/
    private void applyOrder(List<SimDevice> ordered) {
        cfg.devices.clear();
        cfg.devices.addAll(liftPinned(ordered));
        persistQuiet();
        adapter.reload();
    }

    /* ---------- 保存 ---------- */

    /** 拖完/删完按当前顺序重排 sort：注入顺序就是界面顺序，看得见的就是生效的。*/
    private void resequence() {
        if (cfg != null) DeviceOrder.resequence(cfg.devices);
    }

    private void persist() {
        resequence();
        Toasts.show(this, getString(UiBackend.save(this, cfg) ? R.string.msg_saved : R.string.msg_save_failed));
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
                Bg.io("catalog-quiet-check", () -> {
                    try {
                        DeviceCatalog.load(MainActivity.this); // 顺带把本地目录装起来，才能比 ts
                        CatalogUpdater.quietCheck(MainActivity.this);
                    } catch (Throwable ignored) {
                    }
                    catalogChecked = true;
                    runOnUiThread(MainActivity.this::showCatalogBadge);
                });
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
            Toasts.show(this, "还没有上一版：改过设备并保存一次之后就会留一份");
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
                        + "当前这版会先被存成新的上一版，需要时还能再恢复回来。\n\n"
                        + getString(R.string.msg_restore_previous_vs_undo),
                "恢复", () -> {
                    int n = com.mijia.devicesim.core.ConfigRepository.restoreBackupFile(this, file);
                    if (n < 0) {
                        Toasts.show(this, Ui.fail(this, R.string.what_restore, "读不到备份，或配置通道不可用"));
                        return;
                    }
                    loadAndRefresh();
                    // v564：整表回滚之后，撤销栈里那些「删了谁 / 拖了哪几行」是上一世代的增量，
                    // 套到刚恢复的配置上只会插错位置甚至重复。恢复本身就是兜底手段，直接清空。
                    clearUndoStack();
                    afterEdit("已恢复上一版（" + n + " 台）");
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

            Toasts.show(this, "模块已更新，正在自动重启作用域…");
            Bg.io("auto-restart-on-upgrade", () -> {
                ProcessRestarter.Result r = ProcessRestarter.restartAll();
                runOnUiThread(() -> {
                    Toasts.show(this, r.ok
                            ? "已重启作用域，下次打开加载新版本"
                            : "自动重启未完成：" + r.message);
                    if (r.ok) markRestarted();
                });
            });
        } catch (Throwable ignored) {
            // 自动重启只是便利项，失败绝不能影响模块正常打开
        }
    }

    /** 重启作用域：不按应用拆分，LSPosed 里勾了哪些宿主就一次全停。 */
    private void confirmRestartScope() {
        Ui.confirm(this, "重启作用域",
                "强制停止你在 LSPosed 里勾选的作用域进程（米家、小爱、万能遥控），"
                        + "不会自动打开应用；下次打开才加载新 Hook，米家还会重扫一遍真设备清单。\n\n"
                        + "改配置不需要点这里（保存后米家会热重载）；只有在换了模块版本、或米家那边"
                        + "明显没读到新配置时才需要。重启会中断你正在用的米家/小爱。需要 root 授权，继续？",
                "重启", this::restartScope);
    }

    private void restartScope() {
        Toasts.show(this, "正在重启作用域…");
        Bg.io("restart-scope", () -> {
            final ProcessRestarter.Result r = ProcessRestarter.restartAll();
            runOnUiThread(() -> {
                // v644：成功文案带上「到底停掉了几个」，失败文案带上杀不掉的包名
                Toasts.show(this, r.ok
                        ? (r.message.isEmpty() ? "已重启作用域，下次打开生效"
                        : r.message + "，下次打开生效")
                        : r.message);
                if (r.ok) markRestarted();
            });
        });
    }

    /**
     * v558：改完配置只提示，不再顺手 force-stop 三宿主。
     *
     * <p>以前每次改房间 / 启停 / 删除 / 撤销 / 恢复备份都会 {@code am force-stop}
     * 米家、小爱、万能遥控：用户正在用的界面直接黑掉，语音 Hook 还要重扫一遍，
     * 而目的只是让米家重读一份配置——这件事 {@link UiBackend#save} 里的
     * notifyChange 热重载已经做了，两套机制并存属于自我打架。
     *
     * <p>现在只有两种情况还杀进程：模块升级（新 Hook 必须换进程才生效）和
     * 用户在「更多」里主动点「重启作用域」。
     */
    private void afterEdit(String done) {
        if (done != null) Toasts.show(this, done);
        refreshStatusSoon();
    }

    /** 使用说明 + 关于：整页交给 {@link AboutSheet}，这里只留入口（v560 抽出去减主界面长度）。 */
    private void showUsageAbout() {
        AboutSheet.show(this);
    }


    /** 打开仓库地址（本 fork 或上游）；没有浏览器就直接复制，并给出对应提示。 */
    /** v560：只剩一份（原来是「只打开」和「打不开就复制」两个同名重载，容易改漏）。*/
    private void openUrl(String target, int copiedMsgRes) {
        AboutSheet.openUrl(this, target, copiedMsgRes);
    }

    private void openUrl(String target) {
        openUrl(target, 0);
    }

    /**
     * 文件导入：v397 起与剪贴板共用识别逻辑。
     * 整份配置、单台设备 JSON、haMap 数组都能直接读，后续统一按 DID 增量合并。
     */
    /**
     * v564：读文件 + 解析都挪到后台线程，并加体积上限。
     *
     * <p>以前这里在主线程一次性读完整个文件、再解析成 SimConfig：选到一个几十 MB 的
     * JSON（或者误选了一段二进制复制品）就直接卡到 ANR，用户只看到界面僵住。</p>
     */
    private void doImport(final Uri uri) {
        if (uri == null) return;
        // 上一次导入没走完就取消时可能留着待还原的附属数据，别串到这一次
        pendingExtras = null;
        // v567：与其他三个导入入口共用 readImportText（后台读 + 统一上限 + 统一超限提示），
        // 以前这里自己起线程、自己拼一句「文件太大」的文案，上限常量也各定义一份
        UiBackend.readImportText(this, uri, UiBackend.IMPORT_MAX_BYTES, text -> {
            if (isFinishing() || isDestroyed()) return;
            ClipCandidate parsed = null;
            try {
                if (text != null) parsed = recognizeClipboard(text);
            } catch (Throwable t) {
                Log.w("导入解析失败: " + t);
            }
            if (parsed == null || parsed.kind == ClipCandidate.NONE) {
                Toasts.show(this, getString(R.string.msg_import_failed));
                return;
            }
            actOnCandidate(parsed);
        }, () -> {
            if (isFinishing() || isDestroyed()) return;
            Toasts.show(this, UiBackend.tooLargeText(UiBackend.IMPORT_MAX_BYTES));
        });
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

    private void doExport(final Uri uri) {
        if (uri == null) return;
        final boolean redact = exportRedacted;
        // v569：拼装也挪到后台。exportJson 里是 2~3 次跨进程读附属表 + 整份 toString(2) + 脱敏正则，
        // 以前这一段压在主线程上，设备一多，从点「保存」到弹出系统文件框之间就明显顿一下。
        withExportJson(redact, json -> UiBackend.writeTextAsync(this, uri, json, ok -> {
            if (isFinishing() || isDestroyed()) return;
            Toasts.show(this, getString(ok ? R.string.msg_exported : R.string.msg_export_failed)
                    + (redact ? "（令牌已脱敏，分享用）" : "（完整备份）"));
        }));
    }

    /**
     * v569：在后台拼一份导出 JSON，回主线程交给 {@code then}。
     *
     * <p>整份配置导出（文件 / 剪贴板）与批量导出共用这条路径 —— 以前每处都自己
     * {@code exportJson()} 同步跑一遍，等于把最贵的那段留在 UI 线程。</p>
     */
    private void withExportJson(final boolean redact, final java.util.function.Consumer<String> then) {
        Bg.io("config-export", () -> {
            final String json = exportJson(redact);
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                if (then != null) then.accept(json);
            });
        });
    }

    private boolean exportRedacted = true;
    /** 待还原的附属数据，由 actOnCandidate 从导入的 JSON 里拿出来，applyMerge 落地后消费。*/
    private JSONObject pendingExtras;

    /** 导出前问一句：脱敏（发给别人求助）/ 完整（自己留底）。默认脱敏，避免令牌泄露。*/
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
    private void copyConfig(final boolean redact) {
        if (cfg == null) return;
        final int count = cfg.size();
        // v569：与文件导出同一条后台路径，剪贴板只负责最后的粘贴
        withExportJson(redact, json -> UiKit.copy(this, json, "复制失败：没有内容", "米家设备模拟配置",
                "配置已复制到剪贴板（" + count + " 台设备，"
                        + (redact ? "令牌已脱敏" : "完整备份") + "）"));
    }

    /** 剪贴板导入：认出什么就直接按对应方式处理，省得用户先存文件。 */
    private void importFromClipboard() {
        String raw = readClipboardText();
        if (raw == null || raw.trim().isEmpty()) {
            Toasts.show(this, "剪贴板是空的");
            return;
        }
        ClipCandidate c = recognizeClipboard(raw);
        if (c.kind == ClipCandidate.NONE) {
            Toasts.show(this, "剪贴板里没识别到配置 JSON");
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
                        Toasts.show(this, "已新增副本：" + dup.name);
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
            Toasts.show(this, "清单里还没有设备，先新增一台");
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
            Toasts.show(this, "已写入 haMap：" + dev.name);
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
            Toasts.show(this, getString(R.string.msg_save_failed));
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
        Toasts.show(this, "导入完成：新增 " + r.added + " / 覆盖 " + r.replaced + " / 跳过 " + r.unchanged);
        if (undoJson != null && (r.added > 0 || r.replaced > 0)) {
            BatchUndo undo = new BatchUndo("导入配置");
            undo.restoreJson = undoJson;
            undo.restoreExtras = undoExtras;
            // v564：导入前那几步撤销都是旧设备集合上的增量，留着只会和「撤销本次导入」打架
            clearUndoStack();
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
            Toasts.show(this, "已替换语音指令表（房间 / 真设备绑定没动）");
        } else {
            Toasts.show(this, "这份备份里没有语音指令表，已按只导设备处理");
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
        if (n > 0) Toasts.show(this, "同时替换了 " + n + " 份附属数据（语音指令表 / 房间 / 真设备绑定）");
    }

    private int restoreExtra(JSONObject ex, String key, String putMethod) {
        String payload = ex.optString(key, "");
        if (payload == null || payload.trim().isEmpty()) return 0;
        return ConfigChannel.providerPut(this, putMethod, null, payload) ? 1 : 0;
    }

    private void applyMerge(final MergeResult r, boolean redacted) {
        if (r == null || r.config == null) {
            Toasts.show(this, getString(R.string.msg_import_failed));
            return;
        }
        if (r.added == 0 && r.replaced == 0 && r.unchanged == 0) {
            Toasts.show(this, "导入内容与当前配置一致，没有变化");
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
        Toasts.show(this, "配置已保存，正在检查 root…");
        Bg.io("restart-after-import", () -> {
            final ProcessRestarter.Result root = ProcessRestarter.hasRoot();
            if (!root.ok) {
                runOnUiThread(() -> Toasts.show(this, "配置已保存。没有 root 权限，请手动重启作用域内应用后生效"));
                return;
            }
            final ProcessRestarter.Result r = ProcessRestarter.restartAll();
            runOnUiThread(() -> Toasts.show(this, r.ok
                    ? "已重启作用域，下次打开生效"
                    : "配置已保存，自动重启失败：" + r.message + "。请手动重启作用域内应用"));
        });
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
        adapter.notifyItemRangeChanged(0, adapter.getItemCount(), PAYLOAD_SELECTION);
        Toasts.show(this, "已选中「" + roomLabel(homeId, room) + "」" + selected.size() + " 台");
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
                .setPositiveButton(R.string.action_save, (dlg, w) -> {
                    String to = input.getText().toString().trim();
                    if (to.isEmpty()) {
                        Toasts.show(this, "房间名不能为空");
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
                        afterEdit("「" + from + "」的 " + cnt + " 台已改到「" + to + "」");
                    } else {
                        Toasts.show(this, Ui.saveFail(this, R.string.what_room));
                    }
                })
                .setNegativeButton(Ui.cancelText(this), null)
                .show();
    }

    /** 是否正在按关键词过滤：过滤后行序与配置序不同，拖拽排序必须关掉。*/
    private boolean filtered() {
        return filter != null && !filter.isEmpty();
    }

    private void enterSelection(String did) {
        selectionMode = true;
        selected.clear();
        if (did != null) selected.add(did);
        refreshBatchBar();
        adapter.notifyItemRangeChanged(0, adapter.getItemCount(), PAYLOAD_SELECTION);
    }

    private void exitSelection() {
        selectionMode = false;
        selected.clear();
        refreshBatchBar();
        adapter.notifyItemRangeChanged(0, adapter.getItemCount(), PAYLOAD_SELECTION);
    }

    private void toggleSelect(String did) {
        if (did == null) return;
        boolean wasSelection = selectionMode;
        if (!selected.remove(did)) selected.add(did);
        if (selected.isEmpty()) selectionMode = false;
        refreshBatchBar();
        // 只动被点的那一行；批量态本身变了（勾到 0 台自动退出）才整表刷一遍
        if (wasSelection != selectionMode) {
            adapter.notifyItemRangeChanged(0, adapter.getItemCount(), PAYLOAD_SELECTION);
        } else {
            int pos = adapter == null ? -1 : adapter.positionOfDevice(did);
            if (pos >= 0) adapter.notifyItemChanged(pos, PAYLOAD_SELECTION);
            else adapter.notifyItemRangeChanged(0, adapter.getItemCount(), PAYLOAD_SELECTION);
        }
    }

    private void refreshBatchBar() {
        if (b == null) return;
        b.pageDevices.batchBar.setVisibility(selectionMode ? View.VISIBLE : View.GONE);
        if (!selectionMode) return;
        List<String> vis = adapter == null ? new ArrayList<String>() : adapter.visibleDids();
        int visible = vis.size();
        // 有筛选/房间视图时把「看得见的几台」也写出来，别让人以为选中数算错了
        if (visible > 0 && cfg != null && visible < cfg.devices.size()) {
            b.pageDevices.batchCount.setText(getString(R.string.batch_selected_visible, selected.size(), visible));
        } else {
            b.pageDevices.batchCount.setText(getString(R.string.batch_selected, selected.size()));
        }
        boolean all = visible > 0 && selected.containsAll(vis);
        b.pageDevices.batchAll.setText(all ? "全不选" : "全选");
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
            Toasts.show(this, "先勾选设备");
            return;
        }
        final EditText input = new UiInput(this);
        input.setHint("房间名，例如 主卧");
        input.setText(list.get(0).roomName == null ? "" : list.get(0).roomName);
        input.setSelection(input.getText().length());
        new AlertDialog.Builder(this)
                .setTitle("批量改房间（" + list.size() + " 台）")
                .setView(input)
                .setPositiveButton(R.string.action_save, (dlg, w) -> {
                    String room = input.getText().toString().trim();
                    if (room.isEmpty()) {
                        Toasts.show(this, "房间名不能为空");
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
                        afterEdit("已把 " + list.size() + " 台改到「" + room + "」");
                    } else {
                        // v568：模块只有 INTERNET / TRANSMIT_IR，从来没有存储权限，以前那句「检查存储权限」
                        // 把人指去一个根本不存在的开关上。真实原因就是配置写不进去。
                        Toasts.show(this, Ui.saveFail(this, R.string.what_room));
                    }
                    exitSelection();
                });
    }

    /** v557：批量把选中设备的本地实时状态打回初始值（只动运行层，不改配置）。*/
    /**
     * v558：批量改型号。
     *
     * <p>原来只有「改房间」能批量，型号只能进编辑页一台台点 —— 而按型号重绑 spec
     * 恰好是「一批同型号设备都要改」的场景。这里跟改房间共用一套撤销结构，
     * 顺手提醒一句：改型号会换掉属性表，HA 里已经映射的实体名可能对不上。</p>
     */
    private void batchChangeModel() {
        final List<SimDevice> list = selectedDevices();
        if (list.isEmpty()) {
            Toasts.show(this, "先勾选设备");
            return;
        }
        final EditText input = new UiInput(this);
        input.setHint(getString(R.string.batch_model_hint));
        input.setText(list.get(0).model == null ? "" : list.get(0).model);
        input.setSelection(input.getText().length());
        new AlertDialog.Builder(this)
                .setTitle(getString(R.string.batch_model_title, list.size()))
                .setMessage(getString(R.string.batch_model_note))
                .setView(input)
                .setPositiveButton(R.string.action_save, (dlg, w) -> {
                    String model = input.getText().toString().trim();
                    if (model.isEmpty()) {
                        Toasts.show(this, getString(R.string.msg_model_empty));
                        return;
                    }
                    BatchUndo undo = new BatchUndo("批量改型号到「" + model + "」");
                    for (SimDevice dev : list) {
                        if (dev.did == null) continue;
                        undo.models.put(dev.did, dev.model == null ? "" : dev.model);
                    }
                    for (SimDevice dev : list) dev.model = model;
                    boolean ok = persistQuietOrdered();
                    refreshStatus();
                    // 只改了型号，行数/分组没变：定向刷新，别整表重建
                    adapter.notifyRowsChanged();
                    if (ok) {
                        pushUndo(undo);
                        showUndoBar();
                        afterEdit("已把 " + list.size() + " 台改成「" + model + "」");
                    } else {
                        Toasts.show(this, Ui.saveFail(this, R.string.what_model));
                    }
                    exitSelection();
                });
    }

    private void batchReset() {
        final List<SimDevice> list = selectedDevices();
        if (list.isEmpty()) {
            Toasts.show(this, "先勾选设备");
            return;
        }
        Ui.confirm(this, "重置实时状态（" + list.size() + " 台）",
                "只清本地运行状态，不动配置、房间和 HA 映射；已绑定的真机不受影响。"
                        + "\n\n重置后米家面板会回到初始值，点「撤销」可整份还原。",
                "重置", () -> {
                    BatchUndo undo = new BatchUndo("重置 " + list.size() + " 台的实时状态");
                    // v582：原来是「每台读一次快照 + 每台写一次状态」，都是整份 state.json 的
                    // 跨进程读改写；勾 30 台就是 60 次，全在主线程。现在整批读一次、写一次。
                    java.util.List<String> dids = new java.util.ArrayList<String>();
                    for (SimDevice dev : list) {
                        if (dev.did != null && !dev.did.trim().isEmpty()) dids.add(dev.did);
                    }
                    // v559：先留一份覆盖值，撤销才有东西可写回
                    undo.stateBefore.putAll(StateBridge.readDevices(this, dids));
                    boolean ok = StateBridge.resetDevices(this, dids);
                    if (ok) {
                        pushUndo(undo);
                        showUndoBar();
                    }
                    Toasts.show(this, ok ? "已重置 " + dids.size() + " 台"
                            : "重置失败：本地状态写不进去，未做任何修改");
                    exitSelection();
                    refreshStatus();
                    // 重置只动运行状态，列表行不依赖它：定向刷新即可，不必整表重建
                    adapter.notifyRowsChanged();
                }, null);
    }

    private void batchEnable(boolean on) {
        final List<SimDevice> list = selectedDevices();
        if (list.isEmpty()) {
            Toasts.show(this, "先勾选设备");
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
            afterEdit("已" + (on ? "启用" : "停用") + " " + list.size() + " 台");
        } else {
            Toasts.show(this, Ui.saveFail(this, R.string.what_enable));
        }
        exitSelection();
    }

    /**
     * 批量导出：只导选中的设备，粘回「导入配置」即按 DID 增量合并。
     *
     * <p>v569：以前这里是个「只说一次」的快捷方式 —— 直接 {@code d.toJson()} 连令牌一起塞进剪贴板，
     * 提示还写着「（含令牌）」，既不给脱敏选择也不给文件落点；而单台导出、整份导出都会先问一句
     * 「脱敏 / 完整」。同一批数据，三条路径三种规格，误贴一次就是一把令牌外泄。现在统一：
     * 先问脱敏，再问落到剪贴板还是文件。</p>
     */
    private void batchExport() {
        final List<SimDevice> list = selectedDevices();
        if (list.isEmpty()) {
            Toasts.show(this, "先勾选设备");
            return;
        }
        Ui.redactChoice(this, "导出这几台：要脱敏吗？", null, redact ->
                Ui.list(this, "导出到哪里", new String[]{
                        "复制到剪贴板",
                        "保存到文件"}, (d, which) -> {
                    if (which == 0) copySelected(list, redact);
                    else {
                        batchExportRedacted = redact;
                        batchExportDids.clear();
                        for (SimDevice x : list) if (x.did != null) batchExportDids.add(x.did);
                        batchExportLauncher.launch("mijia-devicesim-batch-" + UiBackend.stamp()
                                + (redact ? "-shared" : "-backup") + ".json");
                    }
                }));
    }

    /** 后台拼这几台的 JSON，回主线程写剪贴板。*/
    private void copySelected(final List<SimDevice> list, final boolean redact) {
        Bg.io("batch-export", () -> {
            String text = null;
            try {
                JSONArray arr = new JSONArray();
                for (SimDevice d : list) {
                    JSONObject o = d.toJson();
                    if (redact) o.put("token", "***REDACTED***");
                    arr.put(o);
                }
                JSONObject root = new JSONObject();
                root.put("devices", arr);
                text = root.toString(2);
            } catch (Throwable t) {
                android.util.Log.w("batchExport", "拼装失败", t);
            }
            final String payload = text;
            final int n = list.size();
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                if (payload == null) {
                    Toasts.show(this, Ui.fail(this, R.string.what_export, "拼不出 JSON，详见日志"));
                    return;
                }
                UiKit.copy(this, payload, "导出失败：没有内容", "米家设备配置",
                        "已复制 " + n + " 台配置到剪贴板" + (redact ? "（令牌已脱敏）" : "（含令牌，别外传）"));
            });
        });
    }

    /** 批量导出的文件落点（selectedDevices 会随退出多选而清空，所以用 did 记住这一批）。*/
    private void doBatchExport(final Uri uri) {
        if (uri == null) return;
        final boolean redact = batchExportRedacted;
        final List<SimDevice> picked = new ArrayList<SimDevice>();
        if (cfg != null) {
            for (String did : batchExportDids) {
                SimDevice d = cfg.findByDid(did);
                if (d != null) picked.add(d);
            }
        }
        Bg.io("batch-export-file", () -> {
            String text = null;
            try {
                JSONArray arr = new JSONArray();
                for (SimDevice d : picked) {
                    JSONObject o = d.toJson();
                    if (redact) o.put("token", "***REDACTED***");
                    arr.put(o);
                }
                JSONObject root = new JSONObject();
                root.put("devices", arr);
                text = root.toString(2);
            } catch (Throwable t) {
                android.util.Log.w("batchExport", "拼装失败", t);
            }
            final String payload = text;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                if (payload == null) {
                    Toasts.show(this, Ui.fail(this, R.string.what_export, "拼不出 JSON，详见日志"));
                    return;
                }
                UiBackend.writeTextAsync(this, uri, payload, ok ->
                        Toasts.show(this, getString(ok ? R.string.msg_exported : R.string.msg_export_failed)
                                + "（" + picked.size() + " 台"
                                + (redact ? "，令牌已脱敏）" : "，含令牌）")));
            });
        });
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
            b.pageDevices.searchHit.setVisibility(View.GONE);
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
            b.pageDevices.searchHit.setMovementMethod(android.text.method.LinkMovementMethod.getInstance());
            b.pageDevices.searchHit.setHighlightColor(android.graphics.Color.TRANSPARENT);
        }
        b.pageDevices.searchHit.setText(sb);
        b.pageDevices.searchHit.setVisibility(View.VISIBLE);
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
            Toasts.show(this, "先勾选设备");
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
        // v567：后果说明与单台删除共用一份（以前这句说「只是模块配置、重启后消失」，
        // 和单台的「云端解绑、自动化失效」互相打脸）
        Ui.confirm(this, "删除 " + list.size() + " 台设备",
                DeviceActions.deleteConfirmText(this, list.size(), "将删除：" + names),
                getString(R.string.action_delete), () -> {
                    // v558：跟单台删除共用 DeviceActions.deleteMany —— 落库一次、
                    // 状态机复位与语音清理一口价，撤销靠回执里的原位置插回
                    List<DeviceActions.DeleteReceipt> receipts =
                            DeviceActions.deleteMany(this, cfg, list);
                    if (receipts == null || receipts.isEmpty()) {
                        Toasts.show(this, Ui.saveFail(this, R.string.what_delete));
                        exitSelection();
                        return;
                    }
                    boolean voiceRemoved = false;
                    for (DeviceActions.DeleteReceipt r : receipts) {
                        undo.restoreVoice = r.voiceSnapshot;
                        undo.removed.add(r.device);
                        undo.removedAt.add(r.index);
                        voiceRemoved |= r.voiceRemoved;
                    }
                    undo.voiceRemoved = voiceRemoved;
                    applyHomeRoomOrder();
                    refreshStatus();
                    adapter.reload();
                    pushUndo(undo);
                    showUndoBar();
                    afterEdit("已删除 " + undo.removed.size() + " 台");
                    exitSelection();
                });
    }

    /** 记一步可撤销操作；超过 {@link #UNDO_DEPTH} 步就把最早的那步丢掉。*/
    /**
     * v564：清空撤销栈（连同落盘的那份），撤销条一起收起来。
     * 用在「整表替换」类操作之后：恢复上一版、导入配置。
     */
    private void clearUndoStack() {
        undoStack.clear();
        undoRestoredFromDisk = false;
        UndoStore.save(this, undoStack, cfg);
        if (b != null && b.pageDevices.undoBar != null) b.pageDevices.undoBar.setVisibility(View.GONE);
    }

    private void pushUndo(BatchUndo u) {
        if (u == null) return;
        undoRestoredFromDisk = false;   // 有新操作后，栈里就有本进程的步骤了
        undoStack.push(u);
        while (undoStack.size() > UNDO_DEPTH) undoStack.removeLast();
        // v562：落盘最近两步，App 被杀之后撤销条还能亮（v563：序列化在后台）
        UndoStore.save(this, undoStack, cfg);
    }

    /**
     * v565：收下详情页交过来的步骤（那边重置状态 / 置顶时写进 SharedPreferences）。
     *
     * <p>不这么做的话，「重置状态」在首页可撤销、在详情页不可撤销 —— 而详情页的确认框
     * 也写着「可以点撤销」。现在两边走同一个撤销栈、同一条 doUndo。</p>
     */
    private void adoptPendingUndo() {
        if (cfg == null) return;
        List<BatchUndo> pending = UndoStore.takePending(this);
        if (pending.isEmpty()) return;
        for (BatchUndo u : pending) pushUndo(u);   // 旧→新，最后一步在栈顶
        showUndoBar();
    }

    /** 冷启动时把上次没撤销的步骤接回来；接不上就静默跳过。*/
    private void restoreUndoStack() {
        if (!undoStack.isEmpty()) return;
        List<BatchUndo> fromDisk = UndoStore.load(this, cfg);
        for (BatchUndo u : fromDisk) undoStack.addLast(u);
        undoRestoredFromDisk = !fromDisk.isEmpty();
    }

    /** 栈顶那一步；没有就返回 null。*/
    private BatchUndo peekUndo() {
        return undoStack.peek();
    }

    /** 弹出撤销条。文案带上还剩几步，连续改几次时知道能退多远。*/
    private void showUndoBar() {
        BatchUndo top = peekUndo();
        if (b == null || top == null) {
            if (b != null) b.pageDevices.undoBar.setVisibility(View.GONE);
            return;
        }
        int rest = undoStack.size() - 1;
        b.pageDevices.undoText.setText("刚改了：" + top.label
                + (rest > 0 ? "（还能再退 " + rest + " 步）" : "")
                + (undoRestoredFromDisk ? "（重启后仅保留最近 " + UndoStore.PERSIST_DEPTH + " 步）" : "")
                + "　点右边可还原");
        b.pageDevices.undoBar.setVisibility(View.VISIBLE);
    }

    /** 还原上一步：按 did 把房间名、启用状态写回操作之前，然后落盘。*/
    private void doUndo() {
        if (cfg == null || peekUndo() == null) {
            Toasts.show(this, "没有可撤销的操作");
            return;
        }
        BatchUndo u = undoStack.pop();
        UndoStore.save(this, undoStack, cfg);
        b.pageDevices.undoBar.setVisibility(View.GONE);
        if (u.restoreJson != null) {
            undoImport(u);
            return;
        }
        int n = 0;
        // 先按原位置把删掉的设备插回去（从后往前插，前面的索引才不会漂）
        for (int i = u.removed.size() - 1; i >= 0; i--) {
            SimDevice dev = u.removed.get(i);
            if (dev == null) continue;
            // v563：删除之后又通过导入/克隆出现过同 DID 时，别再插一台 —— 两台同 DID
            // 在米家侧会互相顶替（后注入的那台覆盖前一台），比「撤销没成功」更难查
            if (findByDid(cfg, dev.did) != null) continue;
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
        // 编辑页保存的撤销：整台按旧快照换回去（放在逐字段回填之前，字段级改动可以再覆盖）
        if (!u.devicesBefore.isEmpty()) {
            for (int i = 0; i < cfg.devices.size(); i++) {
                SimDevice cur = cfg.devices.get(i);
                String raw = cur.did == null ? null : u.devicesBefore.get(cur.did);
                if (raw == null) continue;
                try {
                    cfg.devices.set(i, SimDevice.fromJson(new JSONObject(raw)));
                    n++;
                } catch (Throwable ignored) {
                    // 快照坏了就跳过这台，别让整次撤销失败
                }
            }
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
            if (u.models.containsKey(d.did)) {
                d.model = u.models.get(d.did);
                n++;
            }
        }
        int states = 0;
        if (!u.stateBefore.isEmpty()) {
            for (Map.Entry<String, Map<String, Object>> e : u.stateBefore.entrySet()) {
                if (StateBridge.restoreDevice(this, e.getKey(), e.getValue())) states++;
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
            Toasts.show(this, "已撤销「" + u.label + "」：设备已插回原位" + tail);
            afterEdit(null);
        } else if (ok && !u.stateBefore.isEmpty() && n == 0) {
            Toasts.show(this, states > 0 ? "已撤销「" + u.label + "」：实时状态回到重置前"
                    : "撤销没写进状态：存储读不到");
        } else if (ok) {
            afterEdit("已撤销「" + u.label + "」（" + n + " 处改动）");
        } else {
            Toasts.show(this, "撤销没写进配置：存储读不到，改动会在重启后丢失");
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
            Toasts.show(this, Ui.fail(this, R.string.what_undo, "导入前的快照读不出来"));
            showUndoBar();
            return;
        }
        cfg = snap;
        boolean ok = persistQuietOrdered();
        int extras = restoreSnapshotExtras(u.restoreExtras);
        loadAndRefresh();
        if (ok) {
            Toasts.show(this, "已撤销导入：设备配置" + (extras > 0 ? "和 " + extras + " 份附属数据" : "")
                    + "回到导入前");
        } else {
            Toasts.show(this, "撤销没写进配置：存储读不到，改动会在重启后丢失");
        }
        showUndoBar();
    }

    /* ---------- 列表 ---------- */

    /** 一步可撤销操作：按 did 记下改动前的房间名与启用状态。*/
    static final class BatchUndo {
        final String label;
        final Map<String, String> rooms = new HashMap<String, String>();
        final Map<String, Boolean> enabled = new HashMap<String, Boolean>();
        /** 批量改型号：did -> 改之前的型号，撤销时原样写回。*/
        final Map<String, String> models = new HashMap<String, String>();
        /**
         * 编辑页保存：did -> 保存前的整台设备 JSON。
         * 名字 / 型号 / 房间 / 启停 / 类型 / extra（HA 映射、转发）一次全还原，
         * 比逐字段记要少写十几行，也不会漏掉新加的字段。
         */
        final Map<String, String> devicesBefore = new HashMap<String, String>();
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
        /** v559：重置实时状态前的覆盖值（did -> 属性覆盖表），撤销时整份写回。*/
        final Map<String, Map<String, Object>> stateBefore =
                new LinkedHashMap<String, Map<String, Object>>();

        BatchUndo(String label) {
            this.label = label;
        }

        /**
         * 这一步到底改了什么。以前只看 restoreJson / rooms / enabled，
         * 于是「批量删除」「拖拽排序」「整组改名」这些步骤一律被判成空操作，
         * 撤销条不会亮起来（拖动后没法撤回原位就是这么来的）。
         */
        boolean isEmpty() {
            return restoreJson == null && restoreExtras == null && restoreVoice == null
                    && rooms.isEmpty() && enabled.isEmpty() && models.isEmpty()
                    && devicesBefore.isEmpty()
                    && removed.isEmpty()
                    && order == null && !renamed;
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
        /** v560：搜索附加文本（HA 实体 id + 语音别名），按 did 索引。*/
        private Map<String, String> searchExtra;
        /** 建索引时的配置指纹：只有映射/别名真变了才重建（v561）。*/
        private String searchExtraSig;

        void reload() {
            rows.clear();
            if (cfg != null) {
                if (roomView) {
                    // 房间视图：先按家庭分组、再按房间分组，和底层顺序用同一套依据
                    // （homes.json 里米家自己的家庭/房间顺序）。两个家庭的同名房间不会被
                    // 并成一组——并了以后「整组选中 / 整组改名」就会跨家庭误伤。
                    // v568：排序<b>不认置顶</b>。这里的顺序同时决定分组先后，置顶设备若排最前，
                    // 它所在的房间会整组被提到别的房间前面，组内也会被顶乱 —— 和「组内跟米家一致」
                    // 冲突。置顶只在设备视图生效。
                    List<SimDevice> visible = new ArrayList<SimDevice>();
                    for (SimDevice d : cfg.devices) if (matches(d)) visible.add(d);
                    Collections.sort(visible, DeviceOrder.comparator(orderLayout, false));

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
                    // v565：组内不再按名称重排。以前这里偷偷排一遍（理由是「组内拖不动，按名称
                    // 至少可预期」），结果房间视图显示的组内顺序和米家首页房间里的实际顺序是两回事：
                    // 底层顺序改了这边看不出来，这边看到的顺序米家又不认。现在只保留分组，
                    // 组内保持底层顺序，和首页真正一致；要调就拖行右侧把手（同一房间内换位）。
                    for (Map.Entry<String, List<SimDevice>> e : groups.entrySet()) {
                        List<SimDevice> list = e.getValue();
                        String[] meta = groupMeta.get(e.getKey());
                        String home = meta == null ? "" : meta[0];
                        String room = meta == null ? Consts.DEFAULT_ROOM : meta[1];
                        // v566：搜索时这里是「筛过之后」的台数。以前一律写「N 台」，
                        // 明明房间里 12 台、搜完只剩 2 台，组头也照样说「2 台」，
                        // 看着像设备被删了。搜索态明确标出来。
                        boolean filtering = filter != null && !filter.isEmpty();
                        String count = filtering
                                ? getString(R.string.room_group_count_filtered, list.size())
                                : getString(R.string.room_group_count, list.size());
                        rows.add(new Row(DeviceOrder.groupTitle(orderLayout, home, room, withHome)
                                + "　" + count, room, home, null));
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

        /**
         * v559：行内容变了但「有哪些行、怎么分组」没变时用这个。
         *
         * <p>批量改型号、批量重置状态这类改动只改设备的某个字段，重新 {@link #reload()}
         * 会把整个 rows 重排重分组再全表重建，滚动位置和分组动画都跟着抖一下。</p>
         */
        void notifyRowsChanged() {
            if (!rows.isEmpty()) notifyItemRangeChanged(0, rows.size());
        }

        /** 当前列表里真正显示出来的设备 did（组头行不算）；批量全选按住它算。*/
        List<String> visibleDids() {
            List<String> out = new ArrayList<String>();
            for (Row r : rows) {
                if (r.device != null && r.device.did != null) out.add(r.device.did);
            }
            return out;
        }

        /** 第 position 行对应的设备；组头行或越界返回 null。*/
        SimDevice deviceAt(int position) {
            if (position < 0 || position >= rows.size()) return null;
            return rows.get(position).device;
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

        /**
         * 搜索过滤：名称 / 房间 / 型号 / DID / HA 实体 / 语音别名，任一包含即算命中。
         *
         * <p>v560：补上后两列。HA 实体和语音别名都是「用户自己起过的名字」，
         * 搜不到的时候最想按它们找。</p>
         */
        private boolean matches(SimDevice d) {
            // v654：家庭 / 房间两级先过，再谈搜索词
            if (!simHomeId.isEmpty()) {
                String home = d.homeId == null ? "" : d.homeId.trim();
                if (!simHomeId.equals(home)) return false;
            }
            if (!simRoomId.isEmpty() && !simRoomId.equals(Consts.effectiveRoom(d.roomName))) return false;
            if (filter == null || filter.isEmpty()) return true;
            String q = filter.toLowerCase(java.util.Locale.ROOT);
            String[] fields = {d.name, d.roomName, d.model, d.did};
            for (String f : fields) {
                if (f != null && f.toLowerCase(java.util.Locale.ROOT).indexOf(q) >= 0) return true;
            }
            String extra = searchExtras().get(d.did);
            return extra != null && extra.indexOf(q) >= 0;
        }

        /**
         * 摊一次「设备 did → HA 实体 + 语音别名」的小写索引。
         *
         * <p>v561：原来每次 reload 都置空重建，而 reload 不只搜索时触发（切房间视图、
         * 批量操作收尾都会调），等于每次都把几十台设备的 haMap 重新 JSON 解析一遍。
         * 现在按配置指纹判断：只要 haMap 文本、别名表没变就直接复用。</p>
         */
        private Map<String, String> searchExtras() {
            String sig = searchSignature();
            if (searchExtra != null && sig.equals(searchExtraSig)) return searchExtra;
            Map<String, String> out = new HashMap<String, String>();
            if (cfg != null) {
                for (SimDevice d : cfg.devices) {
                    StringBuilder sb = new StringBuilder();
                    for (String e : com.mijia.devicesim.bridge.HaBridge.mappedEntities(d)) {
                        sb.append(e).append('\n');
                    }
                    if (sb.length() > 0) out.put(d.did, sb.toString().toLowerCase(java.util.Locale.ROOT));
                }
            }
            try {
                Map<String, List<String>> alias =
                        com.mijia.devicesim.voice.VoiceRuleStore.aliases(MainActivity.this);
                for (Map.Entry<String, List<String>> e : alias.entrySet()) {
                    List<String> words = e.getValue();
                    if (words == null || words.isEmpty()) continue;
                    StringBuilder sb = new StringBuilder();
                    String prev = out.get(e.getKey());
                    if (prev != null) sb.append(prev).append('\n');
                    for (String w : words) {
                        if (w != null && !w.trim().isEmpty()) sb.append(w.trim()).append('\n');
                    }
                    out.put(e.getKey(), sb.toString().toLowerCase(java.util.Locale.ROOT));
                }
            } catch (Throwable ignored) {
                // 别名读不出来不影响基础搜索
            }
            searchExtra = out;
            searchExtraSig = sig;
            return out;
        }

        /** 便宜的指纹：设备 did + 各自 haMap 文本的哈希，不解析 JSON。*/
        private String searchSignature() {
            StringBuilder sb = new StringBuilder();
            if (cfg != null) {
                for (SimDevice d : cfg.devices) {
                    sb.append(d.did).append(':');
                    String map = d.extra == null ? null : d.extra.get("haMap");
                    if (map != null) sb.append(map.hashCode()).append(':').append(map.length());
                    String single = d.extra == null ? null : d.extra.get("haEntityId");
                    if (single != null) sb.append(single.hashCode());
                    sb.append('|');
                }
            }
            return sb.append('|').append(voiceSig()).toString();
        }

        /**
         * 别名表指纹：本地镜像文件（voice.json 的副本）的长度 + 修改时间。
         *
         * <p>直接问 {@code VoiceRuleStore.aliases()} 会走一趟跨进程 content call 或读
         * /data/local/tmp，每次搜索都来一遍太重；镜像由界面每次保存时写出，用它当"变没变"
         * 的信号最便宜。手工 push 到 /data/local/tmp 的场景这里感知不到（镜像没变），
         * 重启一次 App 即可。</p>
         */
        private String voiceSig() {
            try {
                java.io.File f = com.mijia.devicesim.core.ConfigChannel.mirrorFile(
                        MainActivity.this, com.mijia.devicesim.voice.VoiceRuleStore.MIRROR_VOICE);
                return f == null ? "?" : (f.length() + "@" + f.lastModified());
            } catch (Throwable t) {
                return "?";
            }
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
                t.setPadding(Ui.dp(MainActivity.this, 18), Ui.dp(MainActivity.this, Ui.SPACE_XL),
                        Ui.dp(MainActivity.this, Ui.SPACE_M), Ui.dp(MainActivity.this, Ui.SPACE_S));
                return new HeaderHolder(t);
            }
            return new RowHolder(ItemDeviceBinding.inflate(LayoutInflater.from(parent.getContext()), parent, false));
        }

        /** 某台设备当前在列表里的行号；不在可见集（被过滤 / 房间视图）返回 -1。*/
        int positionOfDevice(String did) {
            if (did == null) return -1;
            for (int i = 0; i < rows.size(); i++) {
                Row r = rows.get(i);
                if (r.device != null && did.equals(r.device.did)) return i;
            }
            return -1;
        }

        @Override
        public void onBindViewHolder(@NonNull RecyclerView.ViewHolder h, int position,
                                     @NonNull List<Object> payloads) {
            // v573：只有「勾选态 / 批量态」变了时，别把整行文字和监听重建一遍
            if (!payloads.isEmpty() && h instanceof RowHolder) {
                Row r = rows.get(position);
                if (r != null && r.device != null) {
                    ((RowHolder) h).bindSelectionState(r.device);
                    return;
                }
            }
            onBindViewHolder(h, position);
        }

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

        // v564：这个把手是「按住就拖」的手势面，本身不是可点控件，所以不需要 performClick，
        // 也把 lint 的 ClickableViewAccessibility 提示显式消掉（不是漏改）。
        // v638：菜单里的「上移 / 下移」撤了（用户只在列表里拖），把手是唯一排序入口。
        @android.annotation.SuppressLint("ClickableViewAccessibility")
        RowHolder(ItemDeviceBinding binding) {
            super(binding.getRoot());
            i = binding;
            i.dragHandle.setOnTouchListener((v, event) -> {
                // 房间视图里行的位置由房间决定，批量态是勾选框，搜索后行序≠配置序 —— 都不许拖
                if (roomView || selectionMode || filtered()) return false;
                if (event.getActionMasked() == MotionEvent.ACTION_DOWN) touchHelper.startDrag(this);
                return false;
            });
            i.getRoot().setOnClickListener(v -> {
                if (selectionMode) {
                    if (device != null) toggleSelect(device.did);
                    return;
                }
                if (device != null) openEditor(device.did);
            });
            // v638：长按整行 = 进入多选（原来长按弹行菜单，与右侧「⋮」两个手势进同一份菜单，
            // 既重复又让人分不清该点哪儿；菜单只留「⋮」一个入口）。
            i.getRoot().setOnLongClickListener(v -> {
                if (device == null) return true;
                if (selectionMode) toggleSelect(device.did);
                else enterSelection(device.did);
                return true;
            });
            i.deviceMore.setOnClickListener(v -> {
                if (device != null) showRowMenu(device);
            });
        }

        /**
         * 只更新和「批量态 / 勾选」有关的几项（v573）。
         *
         * <p>勾选一台设备不影响名字、型号、在线状态这些文字，没必要整行重绑。</p>
         */
        void bindSelectionState(SimDevice d) {
            if (d == null) return;
            boolean picked = selectionMode && selected.contains(d.did);
            i.check.setVisibility(selectionMode ? View.VISIBLE : View.GONE);
            i.check.setText(picked ? R.string.glyph_checked : R.string.glyph_unchecked);
            i.check.setTextColor(ContextCompat.getColor(MainActivity.this,
                    picked ? R.color.accent : R.color.ink_muted));
            i.dragHandle.setVisibility(selectionMode || roomView || filtered() ? View.GONE : View.VISIBLE);
            i.deviceMore.setVisibility(selectionMode ? View.GONE : View.VISIBLE);
            i.deviceSwitch.setVisibility(selectionMode ? View.GONE : View.VISIBLE);
            i.getRoot().setBackgroundResource(picked ? R.drawable.bg_glass_pill_panel : R.drawable.bg_row_input);
        }

        void bind(SimDevice d) {
            device = d;
            boolean picked = selectionMode && selected.contains(d.did);
            i.deviceName.setText(d.name.isEmpty() ? "(未命名)" : d.name);
            i.deviceName.setTextColor(ContextCompat.getColor(MainActivity.this, Labels.typeColorRes(d.type)));
            // v655：家庭/房间已被 chip 筛到具体值时，那一项不再重复写在行里
            i.deviceMeta.setText(Labels.meta(MainActivity.this, d,
                    simHomeId.isEmpty(), simRoomId.isEmpty()));
            i.deviceType.setText(Labels.typeRowLabel(MainActivity.this, d.type));
            i.deviceType.setTextColor(ContextCompat.getColor(MainActivity.this, Labels.typeColorRes(d.type)));
            // v655：行首设备图（换过的图标 → 型号内置图标 → 云端产品图）
            RowIcon.bind(i.deviceIcon, d.iconId, d.model, Ui.dp(MainActivity.this, 40));

            // 批量态：拖拽条让位给勾选框，三点与开关收起，避免误触改到单台
            i.check.setVisibility(selectionMode ? View.VISIBLE : View.GONE);
            i.check.setText(picked ? R.string.glyph_checked : R.string.glyph_unchecked);
            i.check.setTextColor(ContextCompat.getColor(MainActivity.this,
                    picked ? R.color.accent : R.color.ink_muted));
            // v562：搜索过滤后 rows 只含命中的设备，行下标与 cfg.devices 对不上，
            // 这时拖一下会把「不相干的两台」对调并立刻写盘（见 ReorderCallback.onMove）。
            // 房间视图同理（行位置由房间决定），批量态拖拽条让位给勾选框 —— 三种都不给拖。
            i.dragHandle.setVisibility(selectionMode || roomView || filtered() ? View.GONE : View.VISIBLE);
            // v563：置顶状态在行内可见，不用进菜单才知道
            i.pinBadge.setVisibility(d.pinned ? View.VISIBLE : View.GONE);
            i.deviceMore.setVisibility(selectionMode ? View.GONE : View.VISIBLE);
            i.deviceSwitch.setVisibility(selectionMode ? View.GONE : View.VISIBLE);
            i.getRoot().setBackgroundResource(picked ? R.drawable.bg_glass_pill_panel : R.drawable.bg_row_input);

            // v558：总开关关着时单台「已启用」是没有意义的（米家侧查不到任何模拟设备），
            // 以前这里照样能点、也不解释，看上去像点了没反应。现在压暗 + 点一下说清楚。
            final boolean injectOn = cfg != null && cfg.injectEnabled;
            i.deviceSwitch.setAlpha(injectOn ? 1f : 0.45f);
            i.deviceSwitch.setOnCheckedChangeListener(null);
            i.deviceSwitch.setChecked(d.enabled);
            i.deviceSwitch.setOnCheckedChangeListener((v, checked) -> {
                if (!injectOn) {
                    i.deviceSwitch.setChecked(d.enabled);
                    Toasts.show(MainActivity.this, getString(R.string.msg_inject_off_hint));
                    return;
                }
                if (device != null && device.enabled != checked) {
                    // v566：单台启停也进撤销栈。批量启停一直能退，行尾开关却不能，
                    // 而它比批量更容易误触（手指就在行的右端）。
                    device.enabled = checked;
                    persistQuiet();
                    BatchUndo undo = new BatchUndo(getString(checked
                            ? R.string.undo_enable_device : R.string.undo_disable_device,
                            device.name));
                    undo.enabled.put(device.did, !checked);
                    pushUndo(undo);
                    showUndoBar();
                    refreshStatus();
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
            // 房间视图/批量模式/搜索过滤下，行与 cfg.devices 不是一一对应，拖拽一律不接
            if (roomView || selectionMode || filtered()) return false;
            // recyclerview 1.1.0 里还没有 getBindingAdapterPosition，用当时的等价 API
            int a = from.getAdapterPosition();
            int c = to.getAdapterPosition();
            // v562：按 did 定位，而不是直接拿行下标去 swap。上面已经挡掉「行序≠配置序」的几种情况，
            // 这里再按 did 找一次，是为了将来任何新增视图都不用重新审一遍这段。
            SimDevice da = adapter.deviceAt(a);
            SimDevice dc = adapter.deviceAt(c);
            if (da == null || dc == null) return false;
            int ia = cfg.devices.indexOf(da);
            int ic = cfg.devices.indexOf(dc);
            if (ia < 0 || ic < 0) return false;
            Collections.swap(cfg.devices, ia, ic);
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
            // v563：拖完紧跟一条「刚改了：拖拽调整顺序」的撤销条，再弹「已保存」是同一件事说两遍，
            // 还盖住撤销条。这里静默落库，反馈交给撤销条。
            persistQuiet();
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
                saveSortState();
            }
        }

        @Override
        public void onSwiped(@NonNull RecyclerView.ViewHolder vh, int direction) {
        }
    }

    /**
     * v663：真实设备的卡片大小三档（写 {@code realCardSizes}，与宿主档位同为 0 中 / 1 小 / 2 大）。
     *
     * <p>与 v661 的区别：那一版为了不跟米家打架，把真机整条撤掉了。用户要的是<b>两边都能设</b> ——
     * 模块设了就以模块的为准（米家没表态时），米家设了就以米家的为准并同步回模块。
     * 两条读侧（{@code Device.getCardSize} / {@code CardScale$Companion}）都先看
     * {@code Device.comFlag}，米家一旦置位就跟随，所以「谁后改谁生效」。
     */
    private void showRealCardSizeMenu(final RealDeviceAdapter.Row r) {
        if (r == null || r.did.isEmpty()) return;
        SimConfig cur = cfg == null ? ConfigRepository.current() : cfg;
        int now = cur == null ? -1 : cur.realCardSize(r.did);
        final String[] sizes = getResources().getStringArray(R.array.card_sizes);
        final String follow = getString(R.string.action_card_size_follow_host);
        final String[] opts = new String[]{sizes[0], sizes[1], sizes[2], follow};
        Ui.list(this, getString(R.string.title_card_size_real, r.name),
                getString(R.string.msg_card_size_real_scope),
                opts, (dlg, which) -> {
                    if (cfg == null) return;
                    int target = which == 3 ? -1 : (which == 0 ? 2 : (which == 1 ? 0 : 1));
                    cfg.putRealCardSize(r.did, target);
                    boolean ok = UiBackend.save(this, cfg);
                    loadRealDevices();
                    Toasts.show(this, ok
                            ? getString(target < 0 ? R.string.msg_card_size_followed
                            : R.string.msg_card_size_saved, sizes[which == 3 ? 1 : which])
                            : Ui.saveFail(this, R.string.what_device_card_size));
                });
    }

    /**
     * v663：把一台真实设备指定成某个设备的按键（写 {@code realParents}）。
     *
     * <p>为什么需要手动指定：米家的按键在上游是独立 did，宿主 bean 的 {@code parentId}、
     * {@code getParentId()}、{@code isSubDevice()} 三级都可能读不到，did 也常常不带
     * 「父 did + .序号」的形状（附一百二十七 第四节）。三条自动路径全落空时，
     * 列表就只能每台一行 —— 这一次指定让折叠重新成立。
     */
    private void showRealParentPicker(final RealDeviceAdapter.Row r) {
        if (r == null || r.did.isEmpty()) return;
        List<RealDeviceAdapter.Row> all = RealDeviceAdapter.load(this);
        final List<String> ids = new ArrayList<String>();
        final List<String> names = new ArrayList<String>();
        for (RealDeviceAdapter.Row c : all) {
            if (c == null || c.did.isEmpty() || c.did.equals(r.did)) continue;
            // 不能把「自己名下已有的按键」再当父设备，否则两层互指，列表会互相吞
            if (r.did.equals(c.parentId)) continue;
            ids.add(c.did);
            names.add(c.name + (c.roomId == null || c.roomId.isEmpty() ? ""
                    : "  ·  " + roomNameOf(c.roomId)));
        }
        if (ids.isEmpty()) {
            Toasts.show(this, R.string.msg_parent_no_candidate);
            return;
        }
        Ui.list(this, getString(R.string.title_pick_parent, r.name),
                getString(R.string.msg_pick_parent_scope),
                names.toArray(new CharSequence[0]), (dlg, which) -> {
                    if (cfg == null || which < 0 || which >= ids.size()) return;
                    cfg.putRealParent(r.did, ids.get(which));
                    cfg.putRealSplit(r.did, false);
                    boolean ok = UiBackend.save(this, cfg);
                    loadRealDevices();
                    Toasts.show(this, ok ? getString(R.string.msg_parent_saved, names.get(which))
                            : Ui.saveFail(this, R.string.what_device_parent));
                });
    }

    /** 房间 id → 显示名；没名字就回 id。*/
    private String roomNameOf(String roomId) {
        String n = realRoomNames.get(roomId);
        return n == null || n.isEmpty() ? roomId : n;
    }

    /**
     * v656：真实设备列表的本地排序（只有上下拖，没有左右滑）。
     *
     * <p>拖完只写 {@code config.json#realOrder}，米家侧一行不动：米家的设备顺序由账号决定，
     * 模块没有入口去改（附一百一十八 已确认真实设备 bean 连归属字段都读不到）。
     * 筛着家庭/房间拖也成立 —— 落库时把「可见这十几台的先后」并回全量顺序，
     * 没显示出来的那些设备各自留在原来的槽位。
     */
    private class RealReorderCallback extends ItemTouchHelper.SimpleCallback {

        RealReorderCallback() {
            super(ItemTouchHelper.UP | ItemTouchHelper.DOWN, 0);
        }

        @Override
        public boolean isLongPressDragEnabled() {
            return false;
        }

        @Override
        public boolean onMove(@NonNull RecyclerView rv, @NonNull RecyclerView.ViewHolder from,
                              @NonNull RecyclerView.ViewHolder to) {
            int a = from.getAdapterPosition();
            int c = to.getAdapterPosition();
            if (a < 0 || c < 0) return false;
            realAdapter.moveRow(a, c);
            return true;
        }

        @Override
        public void clearView(@NonNull RecyclerView rv, @NonNull RecyclerView.ViewHolder vh) {
            super.clearView(rv, vh);
            if (cfg == null) return;
            List<String> visible = realAdapter.dids();
            if (visible.isEmpty()) return;
            cfg.realOrder = mergeRealOrder(visible);
            boolean ok = UiBackend.save(MainActivity.this, cfg);
            Toasts.show(MainActivity.this, ok ? getString(R.string.msg_real_order_saved)
                    : Ui.saveFail(MainActivity.this, R.string.what_real_order));
        }

        /** 只拖不滑：左右滑动手势一律不接（误触删行这种事故没有第二次机会）。*/
        @Override
        public void onSwiped(@NonNull RecyclerView.ViewHolder vh, int direction) {
        }
    }

    /**
     * 把「当前可见行的顺序」并回全量顺序。
     *
     * <p>做法：先按全量清单（{@link #realAll} 的原始先后）铺一遍，再找出其中属于
     * 可见集的下标（仍按全序升序），把这些槽位依次填成用户刚拖出来的先后。
     * 这样筛着某个房间拖，也不会把别的房间的设备挤乱。
     */
    private List<String> mergeRealOrder(List<String> visible) {
        // v657：基底必须是「当前已有的全序」（cfg.realOrder），不能是 realAll 的加载时顺序。
        // 用加载时顺序当基底会丢改动：先在「全部」里拖过 A/B，再筛到某个房间拖一次，
        // 第二次合并会把 A/B 按加载时顺序写回去 —— 第一次的结果悄悄被撤销。
        List<String> present = new ArrayList<String>();
        for (RealDeviceAdapter.Row r : realAll) {
            if (r.did != null && !r.did.isEmpty() && !present.contains(r.did)) present.add(r.did);
        }
        List<String> full = new ArrayList<String>();
        if (cfg != null && cfg.realOrder != null) {
            for (String did : cfg.realOrder) {
                if (did != null && present.contains(did) && !full.contains(did)) full.add(did);
            }
        }
        for (String did : present) {
            if (!full.contains(did)) full.add(did);
        }
        List<Integer> slots = new ArrayList<Integer>();
        for (int i = 0; i < full.size(); i++) {
            if (visible.contains(full.get(i))) slots.add(Integer.valueOf(i));
        }
        for (int k = 0; k < slots.size() && k < visible.size(); k++) {
            full.set(slots.get(k).intValue(), visible.get(k));
        }
        return full;
    }
}

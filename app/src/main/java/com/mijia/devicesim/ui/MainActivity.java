/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-04 07:58:29 +08:00
 */
package com.mijia.devicesim.ui;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.text.InputType;
import android.view.LayoutInflater;
import android.view.Menu;
import android.view.MenuItem;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.view.animation.DecelerateInterpolator;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;
import androidx.recyclerview.widget.ItemTouchHelper;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.mijia.devicesim.BuildConfig;
import com.mijia.devicesim.R;
import com.mijia.devicesim.bridge.HaBridge;
import com.mijia.devicesim.core.ConfigChannel;
import com.mijia.devicesim.core.Consts;
import com.mijia.devicesim.core.DeviceHistory;
import com.mijia.devicesim.core.Log;
import com.mijia.devicesim.core.ProcessRestarter;
import com.mijia.devicesim.core.SimConfig;
import com.mijia.devicesim.core.SimDevice;
import com.mijia.devicesim.databinding.ActivityMainBinding;
import com.mijia.devicesim.databinding.ItemDeviceBinding;
import com.mijia.devicesim.voice.VoiceRuleStore;

import org.json.JSONArray;
import org.json.JSONObject;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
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
public class MainActivity extends AppCompatActivity {

    private ActivityMainBinding b;
    private DeviceAdapter adapter;
    private ItemTouchHelper touchHelper;
    private SimConfig cfg;
    /** 「新增设备」刚建出来、还没进编辑器的那台半成品 did；编辑器没存就把它清掉。*/
    private String pendingBlankDid;
    /** 顶部三块（状态 / 设备库 / 总开关）是否还摆着；往下翻列表就收起，往上翻再放回来。*/
    private boolean topExpanded = true;
    /** 顶部三块的收/放过渡；正在跑时再触发会先取消旧的，别让两次动画互相抢高度。*/
    private ValueAnimator topAnim;
    private static final long TOP_ANIM_MS = 220;

    private final ActivityResultLauncher<Intent> editorLauncher =
            registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), r -> {
                // 先重载，让 cfg 反映编辑器里真正存进去的内容，再判断半成品要不要清
                loadAndRefresh();
                dropUnsavedBlank();
            });
    private final ActivityResultLauncher<String> importLauncher =
            registerForActivityResult(new ActivityResultContracts.GetContent(), this::doImport);
    private final ActivityResultLauncher<String> exportLauncher =
            registerForActivityResult(new ActivityResultContracts.CreateDocument("application/json"), this::doExport);

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        b = ActivityMainBinding.inflate(getLayoutInflater());
        setContentView(b.getRoot());

        adapter = new DeviceAdapter();
        b.deviceList.setLayoutManager(new LinearLayoutManager(this));
        b.deviceList.setAdapter(adapter);
        touchHelper = new ItemTouchHelper(new ReorderCallback());
        touchHelper.attachToRecyclerView(b.deviceList);

        // 顶部三块跟着翻页走：列表往下翻就整块收起，把高度让给设备列表。
        // 收起的判定跟设备库筛选面板同一套：只认真正的向下滚动（列表还得有内容翻上去了），
        // 回弹 / 布局变化带出来的 dy 不算；收放动画正跑着的时候也不理新的滚动事件。
        // 往回收（dy<0）不在这里展开 —— 设备库那边只有「滑到顶以后再往下拽」才把面板拉回来，
        // 不然列表离顶部还差一截、手指只是往上滑了一下，顶部就提前弹回来（之前就是这个毛病）。
        // 真正的展开动作在下边的手势监听里：到顶后再往下拽超过 slop，松手才放回来。
        b.deviceList.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrolled(@NonNull RecyclerView rv, int dx, int dy) {
                if (dy > 0 && topExpanded && topAnim == null && rv.canScrollVertically(-1)) {
                    setTopExpanded(false);
                }
            }
        });

        // 已经贴顶、没得再往上翻时，往下拽那一下就是「把顶部三块拉回来」。
        // 动作放在松手时做，拖动过程中不动列表高度，免得跟顶部回弹抢布局。
        // 监听只观察不拦截（返回 false），点击 / 长按 / 拖拽排序都不受影响。
        final int touchSlop = ViewConfiguration.get(this).getScaledTouchSlop();
        b.deviceList.addOnItemTouchListener(new RecyclerView.SimpleOnItemTouchListener() {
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
                        // 用屏幕坐标：顶部收起后列表整体上移，用视图内坐标会把「列表上移」误算成「手指下拽」
                        topY = e.getRawY();
                        reachedTop = !rv.canScrollVertically(-1);
                        pulledAtTop = false;
                        break;
                    case MotionEvent.ACTION_MOVE:
                        if (!reachedTop && !rv.canScrollVertically(-1)) {
                            reachedTop = true;
                            topY = e.getRawY();
                        }
                        if (!topExpanded && reachedTop && e.getRawY() - topY > touchSlop) {
                            pulledAtTop = true;
                        }
                        break;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        // 松手那一刻列表还得在顶部，才说明这一下是「拉出」而不是顺手滑下去了
                        if (pulledAtTop && !topExpanded && !rv.canScrollVertically(-1)) {
                            setTopExpanded(true);
                        }
                        pulledAtTop = false;
                        break;
                }
            }
        });

        b.btnAdd.setOnClickListener(v -> addBlank());
        b.btnOpenMijia.setOnClickListener(v -> openMijiaApp());
        b.btnOpenLibrary.setOnClickListener(v ->
                startActivity(new Intent(MainActivity.this, ModelLibraryActivity.class)));
        b.btnSortName.setOnClickListener(v -> toggleSort(1));
        b.btnSortTime.setOnClickListener(v -> toggleSort(2));
        updateSortButtons();   // 开局不排序：两颗都是空闲态，列表就是配置里存的原顺序

        // 状态块固定展开、不可折叠（v371 起去掉折叠头与顶部留白），无需读展开偏好。
        applyStatusExpanded();
        // 顶部三块的手动收放：薄箭头条常驻，展开/收起只翻箭头方向，不换位置
        syncTopToggle();
        b.btnToggleTop.setOnClickListener(v -> setTopExpanded(!topExpanded));
        b.switchInject.setOnCheckedChangeListener((v, checked) -> {
            if (cfg == null || cfg.injectEnabled == checked) return;
            cfg.injectEnabled = checked;
            persist();
        });

        loadAndRefresh();
        autoRestartOnUpgrade();
    }

    @Override
    protected void onResume() {
        super.onResume();
        // 界面能显示 = 模块进程活着；趁这个窗口喊米家把配置重读一遍
        UiBackend.wakeHost(this);
        loadAndRefresh();
        syncRemovedFromHost();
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
            new AlertDialog.Builder(this)
                    .setTitle("米家侧已删除 " + hits.size() + " 台模拟设备")
                    .setMessage(names + "\n\n是否同步删除模块配置？删除后关联自动化会失效。")
                    .setPositiveButton("同步删除", (d, w) -> {
                        for (SimDevice dev : hits) {
                            cfg.devices.remove(dev);
                            StateBridge.resetDevice(this, dev.did);
                            VoiceRuleStore.removeForDevice(this, dev.did, dev.name);
                        }
                        persist();
                        loadAndRefresh();
                        toast("已同步删除 " + hits.size() + " 台");
                    })
                    .setNegativeButton("保留设备", null)
                    .show();
        } catch (Throwable t) {
            Log.w("删除墓碑处理失败: " + t);
        }
    }

    /* ---------- 刷新 ---------- */

    private void loadAndRefresh() {
        UiBackend.ensure(this);
        cfg = UiBackend.config();
        b.switchInject.setChecked(cfg.injectEnabled);
        adapter.reload();
        refreshStatus();
    }

    /** 状态块固定展开：始终显示四行诊断 + 面板底。折叠头已随布局一起移除。*/
    private void applyStatusExpanded() {
        b.statusText.setVisibility(View.VISIBLE);
        b.statusCard.setBackgroundResource(R.drawable.bg_glass_pill_panel);
    }

    /* ---------- 顶部三块的收放 ---------- */

    /** 收起 / 放回顶部三块。跟设备库筛选面板一样只做高度过渡，内容不变形。*/
    private void setTopExpanded(boolean expanded) {
        if (topExpanded == expanded) return;
        topExpanded = expanded;
        syncTopToggle();
        animateTop(expanded);
    }

    /** 收放箭头跟着状态翻：展开时朝上（点了收起），收起时朝下（点了放回来）。*/
    private void syncTopToggle() {
        b.btnToggleTop.setText(topExpanded ? R.string.glyph_arrow_up : R.string.glyph_arrow_down);
        b.btnToggleTop.setContentDescription(getString(topExpanded
                ? R.string.action_collapse_top : R.string.action_expand_top));
    }

    /**
     * 顶部三块的高度过渡：收起时从当前高度缩到 0，展开时从 0 长回自然高度。
     * 展开前必须现量：状态块可能正展开着，自然高度跟上次收起时不一样。
     */
    private void animateTop(final boolean expand) {
        final View panel = b.topPanel;

        // 先放掉旧动画：回调里 topAnim 已经换人，不会误收尾
        if (topAnim != null) {
            ValueAnimator old = topAnim;
            topAnim = null;
            old.cancel();
        }

        int from;
        if (expand) {
            from = 0;
            // 先按 0 高摆出来，避免动画前闪一帧全高
            panel.getLayoutParams().height = 0;
            panel.setVisibility(View.VISIBLE);
        } else {
            from = panel.getHeight();
        }
        final int to = expand ? measureHeight(panel) : 0;
        ((ViewGroup.MarginLayoutParams) panel.getLayoutParams()).height = from;

        panel.setAlpha(expand ? 0f : 1f);

        topAnim = ValueAnimator.ofFloat(0f, 1f);
        topAnim.setDuration(TOP_ANIM_MS);
        topAnim.setInterpolator(new DecelerateInterpolator());
        topAnim.addUpdateListener(a -> {
            float f = (float) a.getAnimatedValue();
            panel.getLayoutParams().height = Math.max(0, Math.round(from + (to - from) * f));
            panel.requestLayout();
            panel.setAlpha(expand ? f : 1f - f);
        });
        topAnim.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator a) {
                if (topAnim != a) return;
                topAnim = null;
                panel.getLayoutParams().height = ViewGroup.LayoutParams.WRAP_CONTENT;
                panel.setAlpha(1f);
                // 收到底就整个 GONE：不占位、不吃点击，展开时再按自然高度长回来
                panel.setVisibility(expand ? View.VISIBLE : View.GONE);
                panel.requestLayout();
            }
        });
        topAnim.start();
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

    private void refreshStatus() {
        boolean self = UiBackend.moduleActive();
        boolean host = UiBackend.hostInjected(this);
        int voiceN = UiBackend.voiceCaptures(this);
        boolean voiceAlive = voiceN > 0;
        // 三条独立通路：米家注入 / 模块自身探针 / 小爱语音 Hook（抓到过语音记录即为活）。
        // 语音这条和米家 report 无关——用户勾了小爱就能用语音，米家 report 停旧版不影响它。
        boolean active = host || self || voiceAlive;
        boolean provider = UiBackend.providerAlive(this);
        boolean installed = UiBackend.targetInstalled(this);

        StringBuilder sb = new StringBuilder();
        // 第一行：模块 / 米家 / 小爱语音三路是否生效。
        // 全生效时并列一行；任一未生效就三路各占一行。
        // 未生效原因保持今日调整前的原文：米家「重启米家」、小爱「勾小爱作用域」，
        // 模块这一路本来就不带括号原因——只有米家新增一个「未安装米家」的判断：
        // 根本没装目标 App 才是「未安装米家」，装了但没上报仍是「重启米家」。
        String mijiaState;
        if (host) {
            mijiaState = "已生效";
        } else if (!installed) {
            mijiaState = "未生效（未安装米家）";
        } else {
            mijiaState = "未生效（重启米家）";
        }
        boolean allOk = active && host && voiceAlive;
        if (allOk) {
            sb.append("模块：已生效　米家：已生效　小爱语音：已生效");
        } else {
            sb.append("模块：").append(active ? "已生效" : "未生效");
            sb.append('\n').append("米家：").append(mijiaState);
            sb.append('\n').append("小爱语音：")
                    .append(voiceAlive ? "已生效（" + voiceN + " 条）" : "未生效（勾小爱作用域）");
        }

        // 第二行：当前设备 / 启用数 / 保存时间
        sb.append('\n').append("当前设备 ").append(cfg.size()).append(" 台（启用 ")
                .append(cfg.enabledDevices().size()).append(" 台）　保存时间：")
                .append(UiBackend.timeText(cfg.updatedAt));

        // 第三行：本机模块版本；只有与米家进程 Hook 版本不一致时才提示重启（细节在 UiBackend）
        sb.append('\n').append(UiBackend.localVersionLine(this));

        // 第四行：米家侧上报（字段不变，排版改成缩进对齐）
        sb.append('\n').append(UiBackend.hostReportLine(this));

        // 异常兜底提示：只在真出问题时追加，正常状态保持干净的四行。
        // 「未安装米家」已经并进第一行的括号里，不再单独占一行重复说。
        if (!active) sb.append('\n').append("未生效：LSPosed 启用本模块，勾小爱/米家后重启对应 App。");
        else if (!provider) sb.append('\n').append(getString(R.string.msg_provider_dead));
        if (StateBridge.rootConfigShadowed()) sb.append('\n').append(getString(R.string.lbl_root_hint));
        b.statusText.setText(sb.toString());

        // 计数只留一个比值：分母 = 配置里的全部设备，分子 = 真会注入的（启用且型号有效）。
        // 以前写成「列表 N 台 · 注入 M 台」，两个数并排还得自己减，现在一眼看完。
        int valid = 0;
        for (SimDevice d : cfg.devices) if (d.enabled && d.isValid()) valid++;
        b.deviceCount.setText("注入 " + valid + "/" + cfg.size());
        b.emptyHint.setVisibility(cfg.size() == 0 ? View.VISIBLE : View.GONE);
        b.emptyHint.setText(getString(R.string.hint_no_device) + (active ? "" : "\n" + getString(R.string.msg_module_inactive)));
    }

    /* ---------- 全局开关 ---------- */

    private void showMoreSwitches() {
        String[] titles = {
                getString(R.string.label_real_device_binding),
                getString(R.string.label_cloud_guard),
                getString(R.string.label_scan_injection),
                getString(R.string.label_persist_state),
                getString(R.string.label_verbose),
                "诊断探针（排障用，默认开）",
                "安全密码绕过（账号级，默认关）",
        };
        final boolean oldProbes = cfg.probesEnabled;
        boolean[] state = {cfg.realDeviceBinding, cfg.cloudGuard, cfg.scanInjection,
                cfg.persistState, cfg.verboseLog, cfg.probesEnabled, cfg.passwordBypass};
        new AlertDialog.Builder(this)
                .setTitle(R.string.title_more_switches)
                .setMultiChoiceItems(titles, state, (d, which, checked) -> state[which] = checked)
                .setPositiveButton(R.string.action_save, (d, w) -> {
                    cfg.realDeviceBinding = state[0];
                    cfg.cloudGuard = state[1];
                    cfg.scanInjection = state[2];
                    cfg.persistState = state[3];
                    cfg.verboseLog = state[4];
                    cfg.probesEnabled = state[5];
                    cfg.passwordBypass = state[6];
                    Log.setVerbose(state[4]);
                    // persist() 写 Provider 会 notify 米家进程 reload，配置监听里会按需触发重采
                    persist();
                    // 探针只在米家进程启动时装配，改开关需重启才生效，明确提示避免误以为没生效
                    if (cfg.probesEnabled != oldProbes) {
                        toast("诊断探针已" + (cfg.probesEnabled ? "开启" : "关闭") + "，重启米家后生效");
                    }
                })
                .setNegativeButton(R.string.action_cancel, null)
                .show();
    }

    /* ---------- HA 桥接配置（写进 config.json，notifyChange 后米家进程热生效） ---------- */

    /**
     * v374：菜单「同步 HA 设备状态」——直接把请求投递给米家进程，不弹框。
     * 对话框里那颗按钮走同一条路（带结果回显），这里只给个 Toast。
     */
    private void syncHaNow() {
        if (cfg == null) return;
        if (!cfg.haEnabled || cfg.haBaseUrl == null || cfg.haBaseUrl.trim().isEmpty()) {
            toast("还没启用 HA 同步：先到「HA 连接设置」填地址和令牌并勾选启用");
            return;
        }
        if (com.mijia.devicesim.core.ConfigRepository.requestHaSync(this)) {
            toast("已通知米家进程同步 HA 设备状态");
            refreshStatus();
            // 结果回读共用等待函数；菜单入口只补一句 Toast，超时静默（理由见等待函数注释）
            awaitHaSync(System.currentTimeMillis(), new HaSyncResultCallback() {
                @Override
                public void onDone(String hit) {
                    if (hit != null) {
                        toast("同步完成：" + hit);
                        refreshStatus();
                    }
                }
            });
        } else {
            toast("投递失败：模块 Provider 不可达");
        }
    }

    /** HA 连接设置：地址 / 令牌 / 间隔全部落在 config.json，不再需要 adb push 文件。 */
    private void showHaSettings() {
        if (cfg == null) return;
        ScrollView scroll = new ScrollView(this);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(6), dp(20), 0);
        scroll.addView(box);

        CheckBox on = new CheckBox(this);
        on.setText("启用 HA 双向同步");
        on.setChecked(cfg.haEnabled);
        box.addView(on);

        EditText url = haField(box, "HA 地址", "http://192.168.1.10:8123",
                cfg.haBaseUrl, InputType.TYPE_TEXT_VARIATION_URI);
        EditText token = haField(box, "长期访问令牌", "HA → 个人资料 → 安全 → 长期访问令牌",
                cfg.haToken, InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        EditText poll = haField(box, "轮询间隔（毫秒）", "1500",
                String.valueOf(cfg.haPollMs > 0 ? cfg.haPollMs : 1500L), InputType.TYPE_CLASS_NUMBER);

        // 测试连接：用输入框当前值直测，不依赖米家进程里的全局 token；结果显示在下方，不关闭对话框
        TextView testHint = new TextView(this);
        testHint.setText("测试连接（用上方地址与令牌，无需先保存）");
        testHint.setTextSize(13f);
        testHint.setTextColor(0xFF666666);
        testHint.setPadding(0, dp(12), 0, dp(2));
        box.addView(testHint);
        Button btnTest = new Button(this);
        btnTest.setText("测试连接");
        btnTest.setBackgroundResource(R.drawable.bg_glass_pill);
        btnTest.setTextColor(ContextCompat.getColorStateList(this, R.color.button_text));
        btnTest.setAllCaps(false);
        box.addView(btnTest);
        TextView testResult = new TextView(this);
        testResult.setText("200=通 · 401=令牌错 · 连不上=地址/网络问题");
        testResult.setTextSize(12f);
        testResult.setTextColor(0xFF888888);
        testResult.setPadding(0, dp(4), 0, dp(4));
        box.addView(testResult);
        btnTest.setOnClickListener(v -> {
            btnTest.setEnabled(false);
            final String u = url.getText().toString().trim();
            final String t = token.getText().toString().trim();
            testResult.setText("正在测试…");
            testResult.setTextColor(0xFF888888);
            new Thread(() -> {
                final HaBridge.TestResult r = HaBridge.testConnection(u, t);
                runOnUiThread(() -> {
                    btnTest.setEnabled(true);
                    testResult.setText(r.detail);
                    testResult.setTextColor(r.ok ? 0xFF2E7D32 : 0xFFC62828);
                });
            }).start();
        });

        // v374：手动同步所有 HA 映射设备的状态。
        // 真正的拉取必须在米家进程里做（回写要落那份内存状态机），这里只投递请求号。
        TextView syncHint = new TextView(this);
        syncHint.setText("同步 HA 设备状态（把所有已映射设备从 HA 拉一遍当前值，用于 HA 侧改过状态后立即对齐）");
        syncHint.setTextSize(13f);
        syncHint.setTextColor(0xFF666666);
        syncHint.setPadding(0, dp(16), 0, dp(2));
        box.addView(syncHint);
        Button btnSync = new Button(this);
        btnSync.setText("立即同步 HA 设备状态");
        btnSync.setBackgroundResource(R.drawable.bg_glass_pill);
        btnSync.setTextColor(ContextCompat.getColorStateList(this, R.color.button_text));
        btnSync.setAllCaps(false);
        box.addView(btnSync);
        TextView syncResult = new TextView(this);
        syncResult.setText("点一次即让米家进程拉取 /api/states，并把变化写回对应假设备");
        syncResult.setTextSize(12f);
        syncResult.setTextColor(0xFF888888);
        syncResult.setPadding(0, dp(4), 0, dp(4));
        box.addView(syncResult);
        btnSync.setOnClickListener(v -> {
            if (!on.isChecked()) {
                syncResult.setText("请先勾选上方「启用 HA 双向同步」并保存");
                syncResult.setTextColor(0xFFC62828);
                return;
            }
            // 先把输入框里的地址/令牌落盘，否则米家进程还在用旧配置拉取
            cfg.haEnabled = on.isChecked();
            cfg.haBaseUrl = url.getText().toString().trim();
            cfg.haToken = token.getText().toString().trim();
            try {
                cfg.haPollMs = Math.max(500L, Long.parseLong(poll.getText().toString().trim()));
            } catch (Exception ignored) {
                cfg.haPollMs = 1500L;
            }
            resequence();
            UiBackend.save(this, cfg);

            boolean ok = com.mijia.devicesim.core.ConfigRepository.requestHaSync(this);
            if (ok) {
                syncResult.setText("已通知米家进程同步，正在等待结果…");
                syncResult.setTextColor(0xFF888888);
                refreshStatus();
                awaitHaSyncResult(syncResult);
            } else {
                syncResult.setText("投递失败：模块 Provider 不可达，"
                        + "请确认模块已在 LSPosed 启用作用域并重启米家");
                syncResult.setTextColor(0xFFC62828);
            }
        });

        new AlertDialog.Builder(this)
                .setTitle("Home Assistant 连接")
                .setView(scroll)
                .setPositiveButton(R.string.action_save, (d, w) -> {
                    cfg.haEnabled = on.isChecked();
                    cfg.haBaseUrl = url.getText().toString().trim();
                    cfg.haToken = token.getText().toString().trim();
                    try {
                        cfg.haPollMs = Math.max(500L, Long.parseLong(poll.getText().toString().trim()));
                    } catch (Exception ignored) {
                        cfg.haPollMs = 1500L;
                    }
                    persist();
                })
                .setNeutralButton("清空", (d, w) -> {
                    cfg.haEnabled = false;
                    cfg.haBaseUrl = "";
                    cfg.haToken = "";
                    cfg.haPollMs = 1500L;
                    persist();
                })
                .setNegativeButton(R.string.action_cancel, null)
                .show();
    }

    /** 弹窗里的一行标签 + 输入框。*/
    private EditText haField(LinearLayout box, String label, String hint, String value, int inputType) {
        TextView t = new TextView(this);
        t.setText(label);
        t.setTextSize(13f);
        t.setPadding(0, dp(10), 0, dp(2));
        box.addView(t);
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setInputType(inputType);
        if (value != null) e.setText(value);
        box.addView(e);
        return e;
    }

    /**
     * v374：投递手动同步后回读结果。
     *
     * <p>米家进程执行完会往调用流水写一条 {@code REFRESH/ui-manual}（成功写
     * {@code changed=N 项}，失败写原因）。这里每 800ms 读一次流水，最多等 8 次（约 6 秒），
     * 找到就停。读不到也不报错 —— 米家进程没在跑时请求只会躺在 config 里，
     * 等它下次起来由 HaSyncWatchdog 消费（那时这句提示就过期了，所以超时文案要中性）。
     */
    private void awaitHaSyncResult(final TextView out) {
        awaitHaSync(System.currentTimeMillis(), new HaSyncResultCallback() {
            @Override
            public void onDone(String hit) {
                if (hit != null) {
                    out.setText("同步完成：" + hit);
                    out.setTextColor(0xFF2E7D32);
                    refreshStatus();
                } else {
                    out.setText("已投递请求，但没等到米家进程的回应。"
                            + "确认米家正在运行（可点首页「打开米家」），"
                            + "它会在这之后自动完成这次同步。");
                    out.setTextColor(0xFFB26A00);
                }
            }
        });
    }

    /** 手动同步结果回调：hit 为结果文案，null 表示超时未等到回应。 */
    private interface HaSyncResultCallback {
        void onDone(String hit);
    }

    /**
     * v410 / T5：两处手动同步（菜单 Toast 入口 + 对话框 TextView 入口）共用的等待函数。
     * 每 800ms 读一次流水，最多 8 次（约 6 秒），找到结果或超时都只回调一次。
     * 轮询与回调都在主线程 Handler 上（findRefreshEntry 是轻量的 Provider 读），
     * UI 回写留在主线程；两个入口超时行为不同——菜单静默、对话框显示提示——由回调各自决定。
     */
    private void awaitHaSync(final long issuedAt, final HaSyncResultCallback cb) {
        final int[] tries = {0};
        final android.os.Handler h = new android.os.Handler(android.os.Looper.getMainLooper());
        h.postDelayed(new Runnable() {
            @Override
            public void run() {
                tries[0]++;
                String hit = findRefreshEntry(issuedAt);
                if (hit != null) {
                    cb.onDone(hit);
                    return;
                }
                if (tries[0] >= 8) {
                    cb.onDone(null);
                    return;
                }
                h.postDelayed(this, 800L);
            }
        }, 800L);
    }

    /** 在调用流水里找一条不早于 issuedAt-2s 的 REFRESH/ui-manual，返回可读结果。*/
    private String findRefreshEntry(long issuedAt) {
        try {
            String raw = ConfigChannel.readCallLog(this);
            if (raw == null || raw.isEmpty()) return null;
            org.json.JSONArray arr = new org.json.JSONArray(raw);
            long floor = issuedAt - 2000L;
            for (int i = 0; i < arr.length(); i++) {
                org.json.JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                if (!"REFRESH/ui-manual".equals(o.optString("key"))) continue;
                if (o.optLong("ts") < floor) continue;
                String outVal = o.optString("out", "");
                long ms = o.optLong("ms", 0L);
                return outVal + (ms > 0 ? "（" + ms + "ms）" : "");
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private int dp(int v) {
        return Math.round(android.util.TypedValue.applyDimension(
                android.util.TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()));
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
            Toast.makeText(this, "未找到米家 App", Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(launch);
        } catch (Exception e) {
            Toast.makeText(this, "打开米家失败：" + e.getMessage(), Toast.LENGTH_SHORT).show();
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

    private void copyDevice(SimDevice src) {
        cfg.devices.add(src.copyAsNew(cfg.devices));
        persist();
        // 复制出来的是新行，必须重载适配器，否则要退出重进才看得见
        adapter.reload();
        toast(getString(R.string.msg_copied));
    }

    private void confirmDelete(SimDevice d) {
        new AlertDialog.Builder(this)
                .setMessage(getString(R.string.confirm_delete_title) + "\n" + d.name + " / " + d.did)
                .setPositiveButton(R.string.action_delete, (x, y) -> {
                    cfg.devices.remove(d);
                    if (d.did != null && d.did.equals(pendingBlankDid)) pendingBlankDid = null;
                    persist();
                    // 删除后列表要立刻少一行：适配器持有的是 cfg.devices 的副本，不 reload 就不会变
                    adapter.reload();
                    // 删除级联：本地状态机 + HA/转发映射（随 extra 一起消失）+ 语音口令/别名
                    StateBridge.resetDevice(this, d.did);
                    VoiceRuleStore.removeForDevice(this, d.did, d.name);
                    // 官方删除语义：删除 = 云端解绑，引用这台设备的自动化会失效（本地场景列表里也会消失）
                    toast(getString(R.string.msg_deleted) + "\n关联自动化会失效（官方删除语义）");
                })
                .setNegativeButton(R.string.action_cancel, null)
                .show();
    }

    private void showRowMenu(SimDevice d) {
        // v383：编辑模拟设备（点行直接进）、真设备转发（转发开关已在编辑页）从长按菜单移除。
        // v397：新增「导出此设备配置」，导出后可直接粘回来按 DID 增量导入。
        String[] items = {
                getString(R.string.title_device_detail),
                getString(R.string.action_copy),
                getString(R.string.action_delete),
                getString(R.string.action_reset_state),
                "属性历史",
                "导出此设备配置",
        };
        new AlertDialog.Builder(this)
                .setTitle(d.name + "\n" + d.did)
                .setItems(items, (dialog, which) -> {
                    if (which == 0) openDetail(d.model, d.name);
                    else if (which == 1) copyDevice(d);
                    else if (which == 2) confirmDelete(d);
                    else if (which == 3) {
                        if (StateBridge.resetDevice(this, d.did)) toast(getString(R.string.msg_state_reset));
                    } else if (which == 4) {
                        showHistory(d);
                    } else if (which == 5) {
                        exportDevice(d);
                    }
                })
                .show();
    }

    /** 单设备配置导出：复制到剪贴板，粘回来即按 DID 判定新增/覆盖/跳过。 */
    private void exportDevice(final SimDevice d) {
        askRedaction(redact -> {
            try {
                JSONObject o = d.toJson();
                if (redact) o.put("token", "***REDACTED***");
                String json = o.toString(2);
                ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm == null) {
                    toast("复制失败：拿不到剪贴板");
                    return;
                }
                cm.setPrimaryClip(ClipData.newPlainText("米家单设备配置", json));
                toast("已复制「" + (d.name.isEmpty() ? d.model : d.name)
                        + "」配置到剪贴板" + (redact ? "（令牌已脱敏）" : "（完整）"));
            } catch (Throwable t) {
                toast("复制失败：" + t.getMessage());
            }
        });
    }

    /* ---------- 属性历史（本地 SDS） ---------- */

    private void showHistory(SimDevice d) {
        java.util.List<DeviceHistory.Entry> list = DeviceHistory.load(this, d.did);
        if (list.isEmpty()) {
            toast("这台设备还没有历史记录；在面板上改过属性后会按秒采样");
            return;
        }
        java.text.SimpleDateFormat fmt =
                new java.text.SimpleDateFormat("MM-dd HH:mm:ss", java.util.Locale.CHINA);
        StringBuilder sb = new StringBuilder();
        int from = Math.max(0, list.size() - 80);
        for (int i = from; i < list.size(); i++) {
            DeviceHistory.Entry e = list.get(i);
            sb.append(fmt.format(new java.util.Date(e.time)))
                    .append("  ").append(e.key).append(" = ").append(e.valueText())
                    .append('\n');
        }
        sb.append("\n本地保留上限：1000 条 / 185 天");
        new AlertDialog.Builder(this)
                .setTitle("属性历史 · " + d.name)
                .setMessage(sb.toString())
                .setPositiveButton("知道了", null)
                .show();
    }

    /** 详情页只认型号和名字：字段从型号库快照里现查，不依赖配置里存了什么。*/
    private void openDetail(String model, String name) {
        Intent i = new Intent(this, DeviceDetailActivity.class);
        i.putExtra(DeviceDetailActivity.EXTRA_MODEL, model);
        i.putExtra(DeviceDetailActivity.EXTRA_NAME, name);
        startActivity(i);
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
    }

    /** 正在排序的那颗：正序亮上箭头、倒序亮下箭头；没参与的上下都淡，形状占位照留。*/
    private void setSortIcon(TextView v, boolean active) {
        int icon = !active ? R.drawable.ic_sort_idle
                : (sortDesc ? R.drawable.ic_sort_desc : R.drawable.ic_sort_asc);
        v.setCompoundDrawablesWithIntrinsicBounds(0, 0, icon, 0);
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
    private void persistQuiet() {
        resequence();
        UiBackend.save(this, cfg);
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }

    /* ---------- 菜单 ---------- */

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        getMenuInflater().inflate(R.menu.menu_main, menu);
        return true;
    }

    @Override
    public boolean onOptionsItemSelected(@NonNull MenuItem item) {
        // v342：恢复 v334 之前更早的样式——⋮ 直接弹出逐行菜单。
        int id = item.getItemId();
        if (id == R.id.menu_view_voice) {
            startActivity(new Intent(this, VoiceRulesActivity.class));
            return true;
        }
        if (id == R.id.menu_health) {
            startActivity(new Intent(this, HealthActivity.class));
            return true;
        }
        if (id == R.id.menu_ha_settings) {
            showHaSettings();
            return true;
        }
        if (id == R.id.menu_ha_sync) {
            syncHaNow();
            return true;
        }
        if (id == R.id.menu_more_switches) {
            showMoreSwitches();
            return true;
        }
        if (id == R.id.menu_restart_apps) {
            confirmRestartApps();
            return true;
        }
        if (id == R.id.menu_import_config) {
            importLauncher.launch("application/json");
            return true;
        }
        if (id == R.id.menu_export_config) {
            askRedaction(redact -> {
                exportRedacted = redact;
                exportLauncher.launch("mijia-devicesim-config-" + UiBackend.stamp()
                        + (redact ? "-shared" : "-backup") + ".json");
            });
            return true;
        }
        if (id == R.id.menu_import_clipboard) {
            importFromClipboard();
            return true;
        }
        if (id == R.id.menu_export_clipboard) {
            exportToClipboard();
            return true;
        }
        if (id == R.id.menu_usage_about) {
            showUsageAbout();
            return true;
        }
        return super.onOptionsItemSelected(item);
    }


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

            toast("模块已更新，正在自动重启小爱和米家…");
            new Thread(() -> {
                ProcessRestarter.Result r = ProcessRestarter.restartAll();
                runOnUiThread(() -> toast(r.ok
                        ? "已自动重启，下次打开米家/小爱即加载新版本"
                        : "自动重启未完成：" + r.message));
            }, "auto-restart-on-upgrade").start();
        } catch (Throwable ignored) {
            // 自动重启只是便利项，失败绝不能影响模块正常打开
        }
    }

    /** 一键重启小爱和米家：LSPosed 改作用域或装新版本后，让 Hook 立即生效。 */
    private void confirmRestartApps() {
        new AlertDialog.Builder(this)
                .setTitle("重启小爱和米家")
                .setMessage("会强制停止小爱同学和米家的全部进程，不会自动打开任何应用；下次你打开它们时才加载新 Hook。\n\n"
                        + "用于 LSPosed 改作用域、装新版本后让 Hook 生效；"
                        + "当前未保存的编辑不会丢失。\n\n"
                        + "需要本模块已获得 root 授权。继续？")
                .setPositiveButton("重启", (d, w) -> restartApps())
                .setNegativeButton(R.string.action_cancel, null)
                .show();
    }

    private void restartApps() {
        toast("正在重启…");
        new Thread(() -> {
            final ProcessRestarter.Result r = ProcessRestarter.restartAll();
            runOnUiThread(() -> toast(r.ok ? "已重启，下次打开生效" : r.message));
        }, "restart-apps").start();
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
        usageTitle.setTextSize(15);
        usageTitle.getPaint().setFakeBoldText(true);
        usageTitle.setTextColor(ContextCompat.getColor(this, R.color.ink));
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tp.topMargin = dp(14);
        usageTitle.setLayoutParams(tp);
        TextView usageBody = new TextView(this);
        usageBody.setText(R.string.usage_text);
        usageBody.setTextSize(13);
        usageBody.setLineSpacing(dp(4), 1.05f);
        usageBody.setTextColor(ContextCompat.getColor(this, R.color.ink));
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bp.topMargin = dp(6);
        usageBody.setLayoutParams(bp);
        int at = card.indexOfChild(version) + 1;
        card.addView(usageTitle, at);
        card.addView(usageBody, at + 1);

        ScrollView scroll = new ScrollView(this);
        scroll.addView(view, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        AlertDialog dlg = new AlertDialog.Builder(this).setView(scroll).create();
        view.findViewById(R.id.about_repo_row).setOnClickListener(
                v -> openUrl(Consts.REPO_URL, R.string.msg_repo_copied));
        view.findViewById(R.id.about_upstream_row).setOnClickListener(
                v -> openUrl(Consts.UPSTREAM_REPO_URL, R.string.msg_upstream_copied));
        view.findViewById(R.id.about_close).setOnClickListener(v -> dlg.dismiss());
        dlg.setOnShowListener(d -> {
            Window w = dlg.getWindow();
            if (w == null) return;
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            WindowManager.LayoutParams lp = w.getAttributes();
            lp.width = WindowManager.LayoutParams.MATCH_PARENT;
            lp.height = WindowManager.LayoutParams.WRAP_CONTENT;
            w.setAttributes(lp);
        });
        dlg.show();
    }

    /**
     * 关于：白卡弹窗。第一行是名字/版本，中间是最近一次更新日志，底部 GitHub 整行可点。
     * 更新日志读 assets/changelog.json 的第一条，文件坏了只降级成「暂无」，不影响主界面。
     */
    private void showAbout() {
        View view = LayoutInflater.from(this).inflate(R.layout.dialog_about, null, false);
        TextView version = view.findViewById(R.id.about_version);
        version.setText(getString(R.string.about_version_short, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE));
        fillChangelog(view.findViewById(R.id.about_log_title), view.findViewById(R.id.about_log_body));
        TextView url = view.findViewById(R.id.about_repo_url);
        url.setText(Consts.REPO_URL.replaceFirst("^https?://", ""));
        TextView upstreamUrl = view.findViewById(R.id.about_upstream_url);
        upstreamUrl.setText(Consts.UPSTREAM_REPO_URL.replaceFirst("^https?://", ""));

        AlertDialog dlg = new AlertDialog.Builder(this).setView(view).create();
        view.findViewById(R.id.about_repo_row).setOnClickListener(
                v -> openUrl(Consts.REPO_URL, R.string.msg_repo_copied));
        view.findViewById(R.id.about_upstream_row).setOnClickListener(
                v -> openUrl(Consts.UPSTREAM_REPO_URL, R.string.msg_upstream_copied));
        view.findViewById(R.id.about_close).setOnClickListener(v -> dlg.dismiss());
        dlg.setOnShowListener(d -> {
            Window w = dlg.getWindow();
            if (w == null) return;
            // 自定义白卡自带 28dp 圆角，系统那层方角底板必须去掉，宽度交给内容去定
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            WindowManager.LayoutParams lp = w.getAttributes();
            lp.width = WindowManager.LayoutParams.MATCH_PARENT;
            lp.height = WindowManager.LayoutParams.WRAP_CONTENT;
            w.setAttributes(lp);
        });
        dlg.show();
    }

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
                title.setText(R.string.about_changelog_missing);
                body.setVisibility(View.GONE);
                return;
            }
            JSONObject entry = list.getJSONObject(0);
            title.setText(getString(R.string.about_changelog_title,
                    entry.optString("label"), entry.optString("date")));
            JSONArray items = entry.optJSONArray("items");
            StringBuilder sb = new StringBuilder();
            for (int i = 0; items != null && i < items.length(); i++) {
                if (sb.length() > 0) sb.append('\n');
                sb.append("• ").append(items.getString(i));
            }
            body.setText(sb);
            body.setVisibility(sb.length() == 0 ? View.GONE : View.VISIBLE);
        } catch (Exception ex) {
            Log.w("读取更新日志失败：" + ex);
            title.setText(R.string.about_changelog_missing);
            body.setVisibility(View.GONE);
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
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm == null) return;
            cm.setPrimaryClip(ClipData.newPlainText("GitHub", target));
            toast(getString(copiedMsgRes));
        } catch (Throwable t) {
            toast("复制失败：" + t.getMessage());
        }
    }

    /**
     * 文件导入：v397 起与剪贴板共用识别逻辑。
     * 整份配置、单台设备 JSON、haMap 数组都能直接读，后续统一按 DID 增量合并。
     */
    private void doImport(Uri uri) {
        if (uri == null) return;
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
        new AlertDialog.Builder(this)
                .setTitle("这份配置是脱敏版")
                .setMessage("HA 令牌和设备 token 被打码成 ***REDACTED***，导入后需要到「HA 连接设置」重新填令牌，"
                        + "否则小爱发 HA 会 401。设备清单、别名、转发规则都正常导入。继续？")
                .setPositiveButton("继续导入", (d, w) -> applyMerge(planMerge(parsed, true), true))
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void doExport(Uri uri) {
        if (uri == null) return;
        String json = UiBackend.config().toJsonString();
        if (exportRedacted) json = HealthCheck.redactConfig(json);
        boolean ok = UiBackend.writeText(this, uri, json);
        toast(getString(ok ? R.string.msg_exported : R.string.msg_export_failed)
                + (exportRedacted ? "（令牌已脱敏，分享用）" : "（完整备份）"));
    }

    private boolean exportRedacted = true;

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
    }

    private String readClipboardText() {
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm == null || !cm.hasPrimaryClip()) return null;
            ClipData.Item item = cm.getPrimaryClip().getItemAt(0);
            CharSequence cs = item == null ? null : item.getText();
            return cs == null ? null : cs.toString();
        } catch (Throwable t) {
            return null;
        }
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

    private void exportToClipboard() {
        if (cfg == null) return;
        askRedaction(redact -> {
            try {
                ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm == null) {
                    toast("复制失败：拿不到剪贴板");
                    return;
                }
                String json = UiBackend.config().toJsonString();
                if (redact) json = HealthCheck.redactConfig(json);
                cm.setPrimaryClip(ClipData.newPlainText("米家设备模拟配置", json));
                toast("配置已复制到剪贴板（" + cfg.size() + " 台设备，"
                        + (redact ? "令牌已脱敏" : "完整备份") + "）");
            } catch (Throwable t) {
                toast("复制失败：" + t.getMessage());
            }
        });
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
                    .setNegativeButton(R.string.action_cancel, null)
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
        new AlertDialog.Builder(this)
                .setTitle("把映射写到哪台设备？")
                .setItems(names, (d, which) -> {
                    SimDevice dev = cfg.devices.get(which);
                    if (dev.extra == null) dev.extra = new java.util.LinkedHashMap<>();
                    dev.extra.put("haMap", mapJson);
                    persist();
                    toast("已写入 haMap：" + dev.name);
                })
                .setNegativeButton(R.string.action_cancel, null)
                .show();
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
            msg.append("\n\n导入后会自动检测 root 权限：有权限则自动重启米家和小爱让配置立即生效"
                    + "（下次打开米家即可，不会自动弹窗）；无权限则只导入，需你手动重启米家。");
        }
        new AlertDialog.Builder(this)
                .setTitle("增量导入配置")
                .setMessage(msg.toString())
                .setPositiveButton(R.string.action_import, (d, w) -> {
                    scrubRedactedTokens(r.config);
                    if (UiBackend.save(this, r.config)) {
                        loadAndRefresh();
                        toast("导入完成：新增 " + r.added + " / 覆盖 " + r.replaced
                                + " / 跳过 " + r.unchanged);
                        // v400：配置落库后检测 root——有权限自动重启宿主，没权限提示手动。
                        // 全跳过（没有实际变化）不重启；失败不影响已保存的配置。
                        if (changed) restartAfterImport();
                    } else {
                        toast(getString(R.string.msg_save_failed));
                    }
                })
                .setNegativeButton(R.string.action_cancel, null)
                .show();
    }

    /**
     * v400：配置导入成功后处理重启。先在后台探测 root：
     * 有权限→直接重启；没权限→明确提示需要手动重启（不再提供「仅导入」按钮）。
     * 失败只提示、不回滚（配置已落库）。
     */
    private void restartAfterImport() {
        toast("配置已保存，正在检测 root 权限…");
        new Thread(() -> {
            final ProcessRestarter.Result root = ProcessRestarter.hasRoot();
            if (!root.ok) {
                runOnUiThread(() -> toast("配置已导入，但当前没有 root 权限，无法自动重启。"
                        + "请手动重启米家（彻底杀掉米家进程后重开）让新配置生效。"
                        + "原因：" + root.message));
                return;
            }
            runOnUiThread(() -> toast("检测到 root 权限，正在自动重启米家和小爱…"));
            final ProcessRestarter.Result r = ProcessRestarter.restartAll();
            runOnUiThread(() -> toast(r.ok
                    ? "已重启，下次打开米家即加载新配置"
                    : "配置已保存，但自动重启未完成：" + r.message
                            + " 请手动重启米家"));
        }, "restart-after-import").start();
    }

    /** 兼容旧调用点：非脱敏整份配置走增量合并。 */
    private void confirmImport(final SimConfig parsed) {
        applyMerge(planMerge(parsed, false), false);
    }

    /* ---------- 列表 ---------- */

    private class DeviceAdapter extends RecyclerView.Adapter<RowHolder> {

        private final List<SimDevice> rows = new ArrayList<>();

        void reload() {
            rows.clear();
            rows.addAll(cfg.devices);
            notifyDataSetChanged();
        }

        @Override
        public int getItemCount() {
            return rows.size();
        }

        @NonNull
        @Override
        public RowHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            return new RowHolder(ItemDeviceBinding.inflate(LayoutInflater.from(parent.getContext()), parent, false));
        }

        @Override
        public void onBindViewHolder(@NonNull RowHolder h, int position) {
            h.bind(rows.get(position));
        }
    }

    private class RowHolder extends RecyclerView.ViewHolder {

        private final ItemDeviceBinding i;
        private SimDevice device;

        RowHolder(ItemDeviceBinding binding) {
            super(binding.getRoot());
            i = binding;
            i.dragHandle.setOnTouchListener((v, event) -> {
                if (event.getActionMasked() == MotionEvent.ACTION_DOWN) touchHelper.startDrag(this);
                return false;
            });
            i.getRoot().setOnClickListener(v -> {
                if (device != null) openEditor(device.did);
            });
            i.getRoot().setOnLongClickListener(v -> {
                if (device != null) showRowMenu(device);
                return true;
            });
            i.deviceMore.setOnClickListener(v -> {
                if (device != null) showRowMenu(device);
            });
        }

        void bind(SimDevice d) {
            device = d;
            i.deviceName.setText(d.name.isEmpty() ? "(未命名)" : d.name);
            i.deviceName.setTextColor(ContextCompat.getColor(MainActivity.this, Labels.typeColorRes(d.type)));
            i.deviceMeta.setText(Labels.meta(MainActivity.this, d));
            i.deviceType.setText(Labels.typeRowLabel(MainActivity.this, d.type));
            i.deviceType.setTextColor(ContextCompat.getColor(MainActivity.this, Labels.typeColorRes(d.type)));
            i.onlineBadge.setText(d.online
                    ? getString(R.string.lbl_online_word) : getString(R.string.lbl_offline_word));
            i.onlineBadge.setTextColor(ContextCompat.getColor(MainActivity.this,
                    d.online ? R.color.accent : R.color.offline));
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
            // recyclerview 1.1.0 里还没有 getBindingAdapterPosition，用当时的等价 API
            int a = from.getAdapterPosition();
            int c = to.getAdapterPosition();
            if (a < 0 || c < 0 || a >= cfg.devices.size() || c >= cfg.devices.size()) return false;
            Collections.swap(cfg.devices, a, c);
            adapter.notifyItemMoved(a, c);
            return true;
        }

        @Override
        public void clearView(@NonNull RecyclerView rv, @NonNull RecyclerView.ViewHolder vh) {
            super.clearView(rv, vh);
            persist();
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

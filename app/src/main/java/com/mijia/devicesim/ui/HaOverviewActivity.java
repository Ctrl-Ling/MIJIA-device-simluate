/*
 * Author: WorkBuddy
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-12
 */
package com.mijia.devicesim.ui;

import androidx.appcompat.app.AlertDialog;
import android.content.Intent;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;


import com.mijia.devicesim.core.Bg;
import com.mijia.devicesim.core.ConfigChannel;
import com.mijia.devicesim.core.ConfigRepository;
import com.mijia.devicesim.bridge.HaBridge;
import com.mijia.devicesim.bridge.HaMapCompare;
import com.mijia.devicesim.bridge.HaRuleProbe;
import com.mijia.devicesim.core.HaMapCopy;
import com.mijia.devicesim.core.HaMapWrites;
import com.mijia.devicesim.core.HaMapRestore;
import com.mijia.devicesim.core.HaOverview;
import com.mijia.devicesim.core.SimConfig;
import com.mijia.devicesim.core.SimDevice;
import com.mijia.devicesim.core.Toasts;

import org.json.JSONArray;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * v544：HA 映射总览。
 *
 * <p>映射以前只能一台台设备点进编辑页核对：哪台漏绑、哪条结构坏了、哪个实体被两台设备同时指到，
 * 都要靠人肉翻整张表。这一页把这些摊平，点任意一行直达那台设备的编辑页去改。</p>
 *
 * <p>v546：顶部加搜索（设备名 / 房间 / 实体 / 属性都能搜），设备多时按页加载，
 * 不再用一句灰字把后面的设备藏起来；结构问题的原因直接显示，跟编辑页保存前的自查同一套文案。</p>
 */
public class HaOverviewActivity extends SimActivity {

    /** 一页多少台：先铺 20 台，剩下的点「加载更多」追加。*/
    private static final int PAGE = 20;

    private LinearLayout root;
    private LinearLayout listBox;
    private HaOverview.Summary sum;
    private String keyword = "";
    private int pageSize = PAGE;
    /** v547：全部 / 只看结构有问题 / 只看共用实体。*/
    private int mode = HaOverview.MODE_ALL;
    private Ui.SearchRow searchRow;
    private TextView chipAll, chipBroken, chipShared, chipUnmapped, countLabel;
    /** onCreate 之后第一次 onResume 不重建，之后每次回来都重读配置（v548）。*/
    private boolean resumedOnce;
    private int C_TEXT, C_SUB, C_WARN;
    /** v557：最近一次「同型号批量复制」的原映射，供撤销一次。*/
    private final Map<String, String> copyUndo = new LinkedHashMap<>();

    private static final String KEY_Q = "haOverview.q";
    private static final String KEY_PAGE = "haOverview.page";
    private static final String KEY_MODE = "haOverview.mode";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        C_TEXT = Ui.ink(this);
        C_SUB = Ui.muted(this);
        C_WARN = Ui.warn(this);

        if (savedInstanceState != null) {
            // v547：转屏 / 页面重建后搜索词、筛选胶囊和已加载页数都还在，不用从头翻
            keyword = savedInstanceState.getString(KEY_Q, "");
            pageSize = Math.max(PAGE, savedInstanceState.getInt(KEY_PAGE, PAGE));
            mode = savedInstanceState.getInt(KEY_MODE, HaOverview.MODE_ALL);
        }

        ScrollView scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setFillViewport(true);
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = Ui.dp(this, 16);
        root.setPadding(pad, pad, pad, pad);
        scroll.addView(root, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        setContentView(scroll);
        EdgeToEdge.apply(this);

        render();
    }

    /** v548：从设备编辑页改完映射返回时重读配置，列表/计数/共用提醒立刻反映改动。*/
    @Override
    protected void onResume() {
        super.onResume();
        if (!resumedOnce) {
            resumedOnce = true;
            return;
        }
        reload();
    }

    private void reload() {
        if (root == null) return;
        root.removeAllViews();
        listBox = null;
        render();
    }

    @Override
    protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putString(KEY_Q, keyword);
        out.putInt(KEY_PAGE, pageSize);
        out.putInt(KEY_MODE, mode);
    }

    private void render() {
        SimConfig cfg = ConfigRepository.current();
        sum = HaOverview.build(cfg == null ? null : cfg.devices);

        // v549：页面标题交给 ActionBar（带返回箭头），页内不再重复一遍同名大标题
        TextView intro = text("每台设备绑了哪些 HA 实体、哪台漏了、哪个实体被多台抢着绑。点一行进那台设备改。",
                12, false, C_SUB);
        intro.setPadding(0, Ui.dp(this, Ui.SPACE_S), 0, Ui.dp(this, Ui.SPACE_XL));
        root.addView(intro);

        TextView brief = text(summaryText(sum), 13, true,
                sum.broken > 0 ? C_WARN : C_TEXT);
        brief.setPadding(0, 0, 0, Ui.dp(this, Ui.SPACE_SM));
        root.addView(brief);

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setPadding(0, 0, 0, Ui.dp(this, Ui.SPACE_L));
        Button copy = Ui.pillButton(this, "复制成文本");
        copy.setOnClickListener(v -> copyText(sum));
        bar.addView(copy);
        if (!copyUndo.isEmpty()) {
            Button undo = Ui.pillButton(this, "撤销上次批量复制");
            LinearLayout.LayoutParams ulp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            ulp.leftMargin = Ui.dp(this, Ui.SPACE_M);
            undo.setOnClickListener(v -> undoCopy());
            bar.addView(undo, ulp);
        }
        root.addView(bar);

        // v561：本页只摊平「映射绑得对不对」，Hook / HA 连通 / root 这些归体检页。
        // 以前两边互不相认，排障要在菜单里来回找，这里给一条直达。
        TextView toHealth = text("映射之外的问题（Hook 命中、HA 连通、root、状态漂移）→ 体检与调试", 12, false, C_SUB);
        toHealth.setPadding(0, 0, 0, Ui.dp(this, Ui.SPACE_L));
        toHealth.setOnClickListener(v -> startActivity(new Intent(this, HealthActivity.class)));
        root.addView(toHealth);

        if (sum.shared.isEmpty() && sum.mapped == 0) {
            LinearLayout empty = Ui.card(this);
            empty.addView(text("还没有任何设备绑 HA 映射。", 13, true, C_TEXT));
            empty.addView(text("想接 Home Assistant：进设备编辑页 → 打开 HA 桥接 → 选实体，自动映射会自动填属性。",
                    12, false, C_SUB));
            root.addView(empty);
            return;
        }

        root.addView(searchBox());
        root.addView(filterChips());
        countLabel = text("", 12, false, C_SUB);
        countLabel.setPadding(0, 0, 0, Ui.dp(this, Ui.SPACE_SM));
        root.addView(countLabel);

        if (!sum.shared.isEmpty()) root.addView(sharedCard(sum));

        listBox = new LinearLayout(this);
        listBox.setOrientation(LinearLayout.VERTICAL);
        root.addView(listBox);
        renderList();
    }

    /** 搜索框 + 一键清除；设备名、房间、实体、属性一起匹配，输入即过滤（本地数据，不需要防抖）。*/
    private LinearLayout searchBox() {
        searchRow = Ui.searchRow(this, "搜设备名、房间、HA 实体或米家属性");
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rlp.bottomMargin = Ui.dp(this, Ui.SPACE_M);
        searchRow.row.setLayoutParams(rlp);
        searchRow.box.setText(keyword);
        searchRow.box.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable e) {
                keyword = e == null ? "" : e.toString();
                pageSize = PAGE;
                renderList();
            }
        });
        return searchRow.row;
    }

    /** v547 / v548：四颗筛选胶囊（全部 / 结构有问题 / 共用实体 / 未绑定），横向可滚。*/
    private android.view.View filterChips() {
        android.widget.HorizontalScrollView hs = new android.widget.HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        hs.setPadding(0, 0, 0, Ui.dp(this, Ui.SPACE_L));
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);

        chipAll = chip("全部 " + sum.devices.size(), HaOverview.MODE_ALL);
        chipBroken = chip("结构有问题 " + HaOverview.brokenDevices(sum.devices) + " 台",
                HaOverview.MODE_BROKEN);
        chipShared = chip("共用实体 " + sum.shared.size() + " 个", HaOverview.MODE_SHARED);
        chipUnmapped = chip("未绑定 " + HaOverview.unmappedDevices(sum.devices) + " 台",
                HaOverview.MODE_UNMAPPED);
        addChip(bar, chipAll);
        addChip(bar, chipBroken);
        addChip(bar, chipShared);
        addChip(bar, chipUnmapped);
        refreshChips();
        hs.addView(bar);
        return hs;
    }

    private void addChip(LinearLayout bar, TextView chip) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.rightMargin = Ui.dp(this, Ui.SPACE_SM);
        bar.addView(chip, lp);
    }

    /** 一颗筛选胶囊：点一下切到对应模式，已选中的那颗亮绿底。皮肤统一走 {@link Ui#chip}。*/
    private TextView chip(String label, final int targetMode) {
        TextView t = Ui.chip(this, label);
        t.setOnClickListener(v -> {
            mode = targetMode;
            pageSize = PAGE;
            refreshChips();
            renderList();
        });
        return t;
    }

    private void refreshChips() {
        if (chipAll == null) return;
        Ui.chipState(chipAll, mode == HaOverview.MODE_ALL);
        Ui.chipState(chipBroken, mode == HaOverview.MODE_BROKEN);
        Ui.chipState(chipShared, mode == HaOverview.MODE_SHARED);
        Ui.chipState(chipUnmapped, mode == HaOverview.MODE_UNMAPPED);
    }

    /** 按当前关键词和筛选胶囊渲染列表；每页 PAGE 台，底部按钮追加下一页。*/
    private void renderList() {
        if (listBox == null || sum == null) return;
        listBox.removeAllViews();
        List<HaOverview.DeviceRow> rows = HaOverview.filter(sum.devices, keyword, mode, sum.shared);
        if (countLabel != null) {
            boolean filtered = !keyword.trim().isEmpty() || mode != HaOverview.MODE_ALL;
            countLabel.setText(filtered
                    ? "筛出 " + rows.size() + " 台 / 共 " + sum.devices.size() + " 台"
                    : "共 " + sum.devices.size() + " 台设备");
        }
        if (rows.isEmpty()) {
            boolean filtered = !keyword.trim().isEmpty() || mode != HaOverview.MODE_ALL;
            TextView none = text(sum.devices.isEmpty() ? "设备表是空的。"
                    : (filtered ? "没有符合条件的设备，换个关键词或切回「全部」。" : "没有匹配的设备，换个关键词试试。"),
                    12, false, C_SUB);
            none.setPadding(0, Ui.dp(this, Ui.SPACE_SM), 0, Ui.dp(this, Ui.SPACE_SM));
            listBox.addView(none);
            if (filtered) {
                Button reset = Ui.pillButton(this, "清除筛选");
                reset.setOnClickListener(v -> {
                    keyword = "";
                    mode = HaOverview.MODE_ALL;
                    pageSize = PAGE;
                    if (searchRow != null) searchRow.box.setText("");
                    refreshChips();
                    renderList();
                });
                LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                rlp.topMargin = Ui.dp(this, Ui.SPACE_SM);
                listBox.addView(reset, rlp);
            }
            return;
        }
        int show = Math.min(rows.size(), pageSize);
        for (int i = 0; i < show; i++) {
            listBox.addView(deviceCard(rows.get(i)));
        }
        int rest = rows.size() - show;
        if (rest > 0) {
            Button more = Ui.pillButton(this, "加载更多（还有 " + rest + " 台）");
            more.setOnClickListener(v -> {
                pageSize += PAGE;
                renderList();
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.topMargin = Ui.dp(this, Ui.SPACE_SM);
            listBox.addView(more, lp);
        }
    }

    private String summaryText(HaOverview.Summary sum) {
        if (sum.devices.isEmpty()) return "设备表是空的。";
        StringBuilder sb = new StringBuilder("共 ").append(sum.devices.size()).append(" 台设备");
        if (sum.mapped == 0) {
            sb.append("，都还没绑映射");
        } else {
            sb.append("，").append(sum.mapped).append(" 台绑了映射，合计 ").append(sum.entries).append(" 条");
        }
        if (sum.broken > 0) sb.append("，其中 ").append(sum.broken).append(" 条结构有问题、运行时不生效");
        return sb.toString();
    }

    /** 共用实体：复制映射时最容易踩，HA 侧看着像「两台设备抢一个实体」。*/
    private LinearLayout sharedCard(HaOverview.Summary sum) {
        LinearLayout card = Ui.card(this);
        card.addView(text("被多台设备共用的实体（" + sum.shared.size() + "）", 13, true, C_WARN));
        TextView hint = text("一台 HA 实体被两台虚拟设备同时指到，回读会互相盖。多半是复制映射时没改实体名。",
                12, false, C_SUB);
        hint.setPadding(0, Ui.dp(this, Ui.SPACE_S), 0, Ui.dp(this, Ui.SPACE_SM));
        card.addView(hint);
        for (HaOverview.SharedEntity se : sum.shared) {
            StringBuilder names = new StringBuilder();
            for (int i = 0; i < se.deviceNames.size(); i++) {
                if (i > 0) names.append("、");
                names.append(se.deviceNames.get(i));
            }
            TextView line = text(se.entity + " ← " + names, 12, false, C_TEXT);
            line.setPadding(0, Ui.dp(this, 3), 0, Ui.dp(this, 3));
            card.addView(line);
        }
        return card;
    }

    private LinearLayout deviceCard(final HaOverview.DeviceRow row) {
        LinearLayout card = Ui.card(this);
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        TextView title = text(row.title(), 13, true, C_TEXT);
        title.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        head.addView(title);
        String badge = row.mapped() ? row.entries.size() + " 条" : "未绑定";
        TextView count = text(badge, 12, false, row.mapped() ? C_SUB : C_WARN);
        head.addView(count);
        card.addView(head);

        if (!row.mapped()) {
            TextView miss = text("这台还没绑 HA 实体。点一下进编辑页 → HA 桥接。", 12, false, C_SUB);
            miss.setPadding(0, Ui.dp(this, Ui.SPACE_S), 0, Ui.dp(this, Ui.SPACE_XS));
            card.addView(miss);
        } else {
            for (HaOverview.Entry e : row.entries) {
                card.addView(entryLine(e));
            }
            if (row.broken > 0) {
                // v546：直接给一条具体原因，跟编辑页保存前自查同一套文案
                String first = "";
                for (HaOverview.Entry e : row.entries) {
                    if (e.broken && !e.issue.isEmpty()) {
                        first = e.issue;
                        break;
                    }
                }
                TextView warn = text("其中 " + row.broken + " 条结构有问题"
                        + (first.isEmpty() ? "" : "（例：" + first + "）")
                        + "。点进编辑页会逐条列出。", 11, false, C_WARN);
                warn.setPadding(0, Ui.dp(this, Ui.SPACE_S), 0, Ui.dp(this, Ui.SPACE_XS));
                card.addView(warn);
            }
        }
        if (row.mapped() && row.device != null) {
            // v558：总览页也能直接试写/试读，不必为了验证一条映射再进编辑页
            Button probe = Ui.pillButton(this, "校验映射（试写/试读）");
            LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            plp.topMargin = Ui.dp(this, Ui.SPACE_M);
            probe.setOnClickListener(v -> probeDevice(row, probe));
            card.addView(probe, plp);
            List<SimDevice> others = HaMapCopy.sameModelOthers(
                    cfgDevices(), row.device.did, row.device.model);
            if (!others.isEmpty()) {
                Button bulk = Ui.pillButton(this, "复制到同型号 " + others.size() + " 台");
                LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                blp.topMargin = Ui.dp(this, Ui.SPACE_M);
                bulk.setOnClickListener(v -> showBulkCopy(row.device, others));
                card.addView(bulk, blp);
            }
        }
        card.setOnClickListener(v -> openDevice(row.device == null ? null : row.device.did));
        return card;
    }

    private LinearLayout entryLine(HaOverview.Entry e) {
        LinearLayout line = new LinearLayout(this);
        line.setOrientation(LinearLayout.HORIZONTAL);
        line.setPadding(0, Ui.dp(this, 3), 0, Ui.dp(this, 3));
        TextView prop = text(e.prop.isEmpty() ? "—" : e.prop, 12, false, e.broken ? C_WARN : C_SUB);
        prop.setLayoutParams(new LinearLayout.LayoutParams(Ui.dp(this, 56), ViewGroup.LayoutParams.WRAP_CONTENT));
        line.addView(prop);
        TextView entity = text(e.entity.isEmpty() ? "（没填实体）" : e.entity, 12, false,
                e.broken ? C_WARN : C_TEXT);
        entity.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        line.addView(entity);
        String tag = e.broken ? "有问题" : (e.readOnly ? "不回读" : "");
        if (!tag.isEmpty()) line.addView(text(tag, 11, false, e.broken ? C_WARN : C_SUB));
        return line;
    }

    /**
     * v558：对这台设备的每条映射跑一次只读校验（实体在不在、服务能不能调、属性读得到吗）。
     *
     * <p>以前只有编辑页「自动映射」的候选项旁边能点校验，已经落库的映射反倒没法验 ——
     * 面板点了没反应时，用户只能自己去 HA 开发者工具里对。</p>
     */
    private void probeDevice(final HaOverview.DeviceRow row, final Button btn) {
        if (row.device == null) return;
        SimConfig cfg = ConfigRepository.current();
        final String url = cfg == null || cfg.haBaseUrl == null ? "" : cfg.haBaseUrl;
        final String token = cfg == null || cfg.haToken == null ? "" : cfg.haToken;
        if (url.trim().isEmpty() || token.trim().isEmpty()) {
            Toasts.show(this, "先到「更多 → HA 连接设置」填地址与长期令牌");
            return;
        }
        JSONArray arr;
        try {
            arr = new JSONArray(HaBridge.haMapOf(row.device));
        } catch (Throwable t) {
            Toasts.show(this, "这台没有可校验的映射");
            return;
        }
        final List<HaRuleProbe.Plan> plans = new ArrayList<HaRuleProbe.Plan>();
        for (int i = 0; i < arr.length(); i++) {
            org.json.JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            plans.add(HaRuleProbe.of(o));
        }
        if (plans.isEmpty()) {
            Toasts.show(this, "这台没有可校验的映射");
            return;
        }
        btn.setEnabled(false);
        btn.setText(getString(com.mijia.devicesim.R.string.verify_progress, 0, plans.size()));
        Bg.io("ha-probe-overview", () -> {
            final StringBuilder sb = new StringBuilder();
            int pass = 0;
            for (int i = 0; i < plans.size(); i++) {
                HaRuleProbe.Plan plan = plans.get(i);
                String out;
                try {
                    out = HaBridge.probeRule(url, token, plan);
                } catch (Throwable t) {
                    out = "✗ 校验异常：" + t;
                }
                boolean ok = out != null && out.startsWith("✓");
                if (ok) pass++;
                sb.append(ok ? "✓ " : "✗ ").append(plan.entity).append('\n')
                        .append(out == null ? "没有返回结果" : out).append("\n\n");
                final int done = i + 1;
                runOnUiThread(() -> {
                    if (!isFinishing() && !isDestroyed()) {
                        btn.setText(getString(com.mijia.devicesim.R.string.verify_progress, done, plans.size()));
                    }
                });
            }
            final int okCount = pass;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                btn.setEnabled(true);
                btn.setText(okCount == plans.size()
                        ? "✓ " + okCount + " 条全部通过"
                        : "✗ " + (plans.size() - okCount) + " 条未通过，点看详情");
                if (okCount == plans.size()) {
                    Toasts.show(this, "映射校验通过：" + okCount + " 条都能用");
                } else {
                    Ui.info(this, "校验结果（" + row.device.name + "）", sb.toString().trim());
                }
            });
        });
    }

    private List<SimDevice> cfgDevices() {
        SimConfig c = ConfigRepository.current();
        return c == null || c.devices == null ? new ArrayList<SimDevice>() : c.devices;
    }

    /** v557：总览页直接选源设备 + 勾目标设备，不用先进编辑页再复制。*/
    private void showBulkCopy(final SimDevice src, final List<SimDevice> others) {
        String raw = HaBridge.haMapOf(src);
        int entries = 0;
        try {
            entries = new JSONArray(raw == null ? "[]" : raw).length();
        } catch (Throwable ignored) {
        }
        if (entries == 0) {
            Toasts.show(this, "这台还没有可复制的映射");
            return;
        }
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        int p = Ui.dp(this, 18);
        wrap.setPadding(p, Ui.dp(this, Ui.SPACE_S), p, Ui.dp(this, Ui.SPACE_S));
        final List<CheckBox> boxes = new ArrayList<>();
        for (SimDevice d : others) {
            CheckBox cb = new CheckBox(this);
            cb.setText(HaMapCopy.rowLabel(d.name, d.did));
            Ui.textSize(cb, 14f);
            cb.setTextColor(Ui.ink(this));
            cb.setChecked(true);
            cb.setPadding(0, Ui.dp(this, Ui.SPACE_SM), 0, Ui.dp(this, Ui.SPACE_SM));
            wrap.addView(cb);
            boxes.add(cb);
        }
        ScrollView sv = new ScrollView(this);
        sv.addView(wrap);
        new AlertDialog.Builder(this)
                .setTitle(com.mijia.devicesim.R.string.dlg_copy_hama_title)
                .setMessage(HaMapCopy.confirmMessage(entries, others.size()))
                .setView(sv)
                .setPositiveButton(com.mijia.devicesim.R.string.action_copy, (d, w) -> {
                    List<SimDevice> picked = new ArrayList<>();
                    for (int i = 0; i < boxes.size(); i++) {
                        if (boxes.get(i).isChecked()) picked.add(others.get(i));
                    }
                    applyBulkCopy(src, picked);
                })
                .setNegativeButton(Ui.cancelText(this), null)
                .show();
    }

    /** v570：写入 / 回滚 / 通知米家与设备编辑页共用 {@link HaMapBulk}，两处不再各写一套。*/
    private void applyBulkCopy(SimDevice src, List<SimDevice> targets) {
        if (targets == null || targets.isEmpty()) {
            Toasts.show(this, "没有勾选设备");
            return;
        }
        String json = HaBridge.haMapOf(src).trim();
        if (json.isEmpty()) {
            Toasts.show(this, "当前设备没有可复制的映射");
            return;
        }
        copyUndo.clear();
        HaMapBulk.applyAsync(this, targets, json, receipt -> {
            if (isFinishing() || isDestroyed()) return;
            if (!receipt.saved) {
                Toasts.show(this, Ui.saveFail(this, com.mijia.devicesim.R.string.what_copy));
                reload();
                return;
            }
            copyUndo.putAll(receipt.before);
            // 夜间自查第 10 轮：save 回调 ok 不等于 Provider 里真是这份。第 5 轮给这一页的
            // 「撤销」补了回读，可「复制」还直接报请求条数 —— 写盘真没落地时这一页说
            // 「已复制到 8 台」，同一件事编辑页却说「只写入 0/8 台」，用户不知道该信哪个。
            // 改成读回来逐台核对，只报真正落地的台数。
            ConfigRepository.reload();
            SimConfig after = ConfigRepository.current();
            Map<String, String> readBack = new LinkedHashMap<>();
            Map<String, String> want = new LinkedHashMap<>();
            for (String did : receipt.before.keySet()) {
                want.put(did, json);
                if (after == null) continue;
                SimDevice d = after.findByDid(did);
                // 读不到的设备不放进来，HaMapCompare.count 会按「没落地」计
                if (d != null) readBack.put(did, HaBridge.haMapOf(d));
            }
            int confirmed = HaMapCompare.count(want, readBack);
            // 夜间自查第 19 轮：与编辑页同口径 —— 勾选里已被删掉的台数单独带一句，别让它在回执里消失
            Toasts.show(this, (confirmed == receipt.count
                    ? "已复制到 " + confirmed + " 台，可撤销一次"
                    : "只写入 " + confirmed + "/" + receipt.count + " 台，写盘没生效")
                    + HaMapWrites.skippedNote(receipt.missing));
            reload();
        });
    }

    private void undoCopy() {
        if (copyUndo.isEmpty()) return;
        // 第 5 轮：撤销台数只能由回读证明。以前只看 HaMapBulk.undo 的返回值就报「已撤销」，
        // 设备已被删掉、或只写进去一部分，界面照样说撤干净了。
        Map<String, String> snapshot = new LinkedHashMap<String, String>(copyUndo);
        boolean ok = HaMapBulk.undo(this, copyUndo);
        int n = snapshot.size();
        int restored = 0;
        if (ok) {
            ConfigRepository.reload();
            SimConfig after = ConfigRepository.current();
            restored = HaMapRestore.confirmed(snapshot,
                    HaMapRestore.readBack(after, snapshot.keySet()));
        }
        copyUndo.clear();
        if (!ok) {
            Toasts.show(this, Ui.fail(this, com.mijia.devicesim.R.string.what_undo,
                    com.mijia.devicesim.R.string.fail_channel));
        } else if (restored == n) {
            Toasts.show(this, "已撤销上次批量复制（" + restored + " 台）");
        } else {
            Toasts.show(this, "只还原 " + restored + "/" + n + " 台，剩下的写盘没生效");
        }
        reload();
    }

    private void openDevice(String did) {
        if (did == null || did.trim().isEmpty()) return;
        Intent i = new Intent(this, DeviceEditActivity.class);
        i.putExtra(DeviceEditActivity.EXTRA_DID, did);
        startActivity(i);
    }

    /** 复制成纯文本，排障时能直接贴出来，不用截图。*/
    private void copyText(HaOverview.Summary sum) {
        StringBuilder sb = new StringBuilder("HA 映射总览\n").append(summaryText(sum)).append('\n');
        for (HaOverview.DeviceRow row : sum.devices) {
            if (!row.mapped()) {
                sb.append("\n").append(row.title()).append("：未绑定\n");
                continue;
            }
            sb.append("\n").append(row.title()).append("：\n");
            for (HaOverview.Entry e : row.entries) {
                sb.append("  ").append(e.prop.isEmpty() ? "—" : e.prop).append(" → ").append(e.entity);
                if (e.broken) sb.append("  [结构有问题]");
                else if (e.readOnly) sb.append("  [不回读]");
                sb.append('\n');
            }
        }
        if (!sum.shared.isEmpty()) {
            sb.append("\n共用实体：\n");
            for (HaOverview.SharedEntity se : sum.shared) {
                sb.append("  ").append(se.entity).append(" ← ");
                for (int i = 0; i < se.deviceNames.size(); i++) {
                    if (i > 0) sb.append("、");
                    sb.append(se.deviceNames.get(i));
                }
                sb.append('\n');
            }
        }
        // v546：统一走 UiKit.copy（顺带处理拿不到剪贴板和异常）
        UiKit.copy(this, sb.toString(), "没有可复制的内容", "HA 映射总览",
                "已复制，可以直接贴出来");
    }

    private TextView text(String s, int sp, boolean bold, int color) {
        return Ui.text(this, s, sp, bold, color);
    }


}

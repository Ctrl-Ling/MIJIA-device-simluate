/*
 * Author: WorkBuddy
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-12
 */
package com.mijia.devicesim.ui;

import android.content.Intent;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.appcompat.app.AppCompatActivity;

import com.mijia.devicesim.R;
import com.mijia.devicesim.core.ConfigRepository;
import com.mijia.devicesim.core.HaOverview;
import com.mijia.devicesim.core.SimConfig;
import com.mijia.devicesim.core.Toasts;

import java.util.List;

/**
 * v544：HA 映射总览。
 *
 * <p>映射以前只能一台台设备点进编辑页核对：哪台漏绑、哪条结构坏了、哪个实体被两台设备同时指到，
 * 都要靠人肉翻整张表。这一页把这些摊平，点任意一行直达那台设备的编辑页去改。</p>
 *
 * <p>v546：顶部加搜索（设备名 / 房间 / 实体 / 属性都能搜），设备多时按页加载，
 * 不再用一句灰字把后面的设备藏起来；结构问题的原因直接显示，跟编辑页保存前的自查同一套文案。</p>
 */
public class HaOverviewActivity extends AppCompatActivity {

    /** 一页多少台：先铺 20 台，剩下的点「加载更多」追加。*/
    private static final int PAGE = 20;

    private LinearLayout root;
    private LinearLayout listBox;
    private HaOverview.Summary sum;
    private String keyword = "";
    private int pageSize = PAGE;
    private int C_TEXT, C_SUB, C_WARN, C_OK;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        C_TEXT = Ui.ink(this);
        C_SUB = Ui.muted(this);
        C_WARN = Ui.warn(this);
        C_OK = Ui.accentDeep(this);

        ScrollView scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setFillViewport(true);
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(16);
        root.setPadding(pad, pad, pad, pad);
        scroll.addView(root, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        setContentView(scroll);
        EdgeToEdge.apply(this);

        render();
    }

    private void render() {
        SimConfig cfg = ConfigRepository.current();
        sum = HaOverview.build(cfg == null ? null : cfg.devices);

        root.addView(text("HA 映射总览", 18, true, C_OK));
        TextView intro = text("每台设备绑了哪些 HA 实体、哪台漏了、哪个实体被多台抢着绑。点一行进那台设备改。",
                12, false, C_SUB);
        intro.setPadding(0, dp(4), 0, dp(12));
        root.addView(intro);

        TextView brief = text(summaryText(sum), 13, true,
                sum.broken > 0 ? C_WARN : C_TEXT);
        brief.setPadding(0, 0, 0, dp(6));
        root.addView(brief);

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setPadding(0, 0, 0, dp(10));
        Button copy = Ui.pillButton(this, "复制成文本");
        copy.setOnClickListener(v -> copyText(sum));
        bar.addView(copy);
        root.addView(bar);

        if (sum.shared.isEmpty() && sum.mapped == 0) {
            LinearLayout empty = Ui.card(this);
            empty.addView(text("还没有任何设备绑 HA 映射。", 13, true, C_TEXT));
            empty.addView(text("想接 Home Assistant：进设备编辑页 → 打开 HA 桥接 → 选实体，自动映射会自动填属性。",
                    12, false, C_SUB));
            root.addView(empty);
            return;
        }

        root.addView(searchBox());

        if (!sum.shared.isEmpty()) root.addView(sharedCard(sum));

        listBox = new LinearLayout(this);
        listBox.setOrientation(LinearLayout.VERTICAL);
        root.addView(listBox);
        renderList();
    }

    /** 搜索框：设备名、房间、实体、属性一起匹配，输入即过滤（本地数据，不需要防抖）。*/
    private EditText searchBox() {
        EditText search = new UiInput(this);
        search.setSingleLine(true);
        search.setHint("搜设备名、房间、HA 实体或米家属性");
        search.setBackgroundResource(R.drawable.bg_glass_pill_input);
        int h = dp(14);
        search.setPadding(h, dp(8), h, dp(8));
        Ui.textSize(search, 13);
        search.setTextColor(C_TEXT);
        search.setHintTextColor(C_SUB);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(10);
        search.setLayoutParams(lp);
        search.addTextChangedListener(new TextWatcher() {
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
        return search;
    }

    /** 按当前关键词渲染列表；每页 PAGE 台，底部按钮追加下一页。*/
    private void renderList() {
        if (listBox == null || sum == null) return;
        listBox.removeAllViews();
        List<HaOverview.DeviceRow> rows = HaOverview.filter(sum.devices, keyword);
        if (rows.isEmpty()) {
            TextView none = text(sum.devices.isEmpty() ? "设备表是空的。" : "没有匹配的设备，换个关键词试试。",
                    12, false, C_SUB);
            none.setPadding(0, dp(6), 0, dp(6));
            listBox.addView(none);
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
            lp.topMargin = dp(6);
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
        hint.setPadding(0, dp(4), 0, dp(6));
        card.addView(hint);
        for (HaOverview.SharedEntity se : sum.shared) {
            StringBuilder names = new StringBuilder();
            for (int i = 0; i < se.deviceNames.size(); i++) {
                if (i > 0) names.append("、");
                names.append(se.deviceNames.get(i));
            }
            TextView line = text(se.entity + " ← " + names, 12, false, C_TEXT);
            line.setPadding(0, dp(3), 0, dp(3));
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
            miss.setPadding(0, dp(4), 0, dp(2));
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
                warn.setPadding(0, dp(4), 0, dp(2));
                card.addView(warn);
            }
        }
        card.setOnClickListener(v -> openDevice(row.device == null ? null : row.device.did));
        return card;
    }

    private LinearLayout entryLine(HaOverview.Entry e) {
        LinearLayout line = new LinearLayout(this);
        line.setOrientation(LinearLayout.HORIZONTAL);
        line.setPadding(0, dp(3), 0, dp(3));
        TextView prop = text(e.prop.isEmpty() ? "—" : e.prop, 12, false, e.broken ? C_WARN : C_SUB);
        prop.setLayoutParams(new LinearLayout.LayoutParams(dp(56), ViewGroup.LayoutParams.WRAP_CONTENT));
        line.addView(prop);
        TextView entity = text(e.entity.isEmpty() ? "（没填实体）" : e.entity, 12, false,
                e.broken ? C_WARN : C_TEXT);
        entity.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        line.addView(entity);
        String tag = e.broken ? "有问题" : (e.readOnly ? "不回读" : "");
        if (!tag.isEmpty()) line.addView(text(tag, 11, false, e.broken ? C_WARN : C_SUB));
        return line;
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

    private void toast(String s) {
        Toasts.show(this, s);
    }

    private int dp(int v) {
        return Ui.dp(this, v);
    }
}

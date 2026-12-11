/*
 * Author: WorkBuddy
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-11
 */
package com.mijia.devicesim.ui;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.appcompat.app.AppCompatActivity;

import com.mijia.devicesim.core.ConfigRepository;
import com.mijia.devicesim.core.HaOverview;
import com.mijia.devicesim.core.SimConfig;
import com.mijia.devicesim.core.Toasts;

/**
 * v544：HA 映射总览。
 *
 * <p>映射以前只能一台台设备点进编辑页核对：哪台漏绑、哪条结构坏了、哪个实体被两台设备同时指到，
 * 都要靠人肉翻整张表。这一页把这些摊平，点任意一行直达那台设备的编辑页去改。</p>
 */
public class HaOverviewActivity extends AppCompatActivity {

    /** 设备表上百台时一页全铺会卡，先列前 40 台，余下的靠搜索/编辑页兜。*/
    private static final int DEVICE_LIMIT = 40;

    private LinearLayout root;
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
        HaOverview.Summary sum = HaOverview.build(cfg == null ? null : cfg.devices);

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

        if (!sum.shared.isEmpty()) root.addView(sharedCard(sum));

        int shown = 0;
        for (HaOverview.DeviceRow row : sum.devices) {
            if (shown >= DEVICE_LIMIT) break;
            root.addView(deviceCard(row));
            shown++;
        }
        if (sum.devices.size() > shown) {
            TextView more = text("还有 " + (sum.devices.size() - shown) + " 台没列出来（设备太多），"
                    + "可在首页搜索或直接进设备编辑页查看。", 12, false, C_SUB);
            more.setPadding(0, dp(4), 0, 0);
            root.addView(more);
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
                TextView warn = text("其中 " + row.broken + " 条结构有问题：key 要写成 siid:piid，"
                        + "实体要写成 domain.object_id，否则保存后也不生效。", 11, false, C_WARN);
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
        TextView key = text(e.key.isEmpty() ? "—" : e.key, 12, false, e.broken ? C_WARN : C_SUB);
        key.setLayoutParams(new LinearLayout.LayoutParams(dp(56), ViewGroup.LayoutParams.WRAP_CONTENT));
        line.addView(key);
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
                sb.append("  ").append(e.key.isEmpty() ? "—" : e.key).append(" → ").append(e.entity);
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
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm == null) {
            toast("剪贴板不可用");
            return;
        }
        cm.setPrimaryClip(ClipData.newPlainText("HA 映射总览", sb.toString()));
        toast("已复制，可以直接贴出来");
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

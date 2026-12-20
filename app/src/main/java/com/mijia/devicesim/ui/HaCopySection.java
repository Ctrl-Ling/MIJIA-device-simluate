/*
 * Author: WorkBuddy
 * Last Modified At: 2026-12-12
 */
package com.mijia.devicesim.ui;

import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;

import com.mijia.devicesim.bridge.HaBridge;
import com.mijia.devicesim.bridge.HaEntity;
import com.mijia.devicesim.bridge.HaMapCompare;
import com.mijia.devicesim.bridge.SameModelRemap;
import com.mijia.devicesim.core.ConfigRepository;
import com.mijia.devicesim.core.HaMapRestore;
import com.mijia.devicesim.core.HaMapWrites;
import com.mijia.devicesim.core.MiotSpec;
import com.mijia.devicesim.core.SpecAwait;
import com.mijia.devicesim.core.SpecFetcher;
import com.mijia.devicesim.core.SpecRepository;
import com.mijia.devicesim.core.HaEntityOwners;
import com.mijia.devicesim.core.HaMapRefs;
import com.mijia.devicesim.core.HaMapCopy;
import com.mijia.devicesim.core.SimConfig;
import com.mijia.devicesim.core.SimDevice;
import com.mijia.devicesim.core.Toasts;

import org.json.JSONArray;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * v546：设备编辑页的「HA 映射复制到同型号」一族（从 3400 行的 DeviceEditActivity 拆出）。
 *
 * <p>这一段自带完整状态：按钮什么时候露出、勾选弹窗、整份覆盖、一次性撤销、共用实体提醒。
 * 之前埋在编辑页里跟设备身份、属性行、转发卡片混在一起，改复制逻辑要在三千行里找。
 * 现在独立成对象，编辑页只负责建按钮、把「刷新」回调传进来。</p>
 */
final class HaCopySection {

    private final AppCompatActivity act;
    private final SimDevice dev;
    private final Button copyButton;
    private final TextView copyNote;
    /** 覆盖/撤销之后通知页面重算摘要与按钮。*/
    private final Runnable onChanged;
    /** 上一次覆盖前的快照，只留一次，撤销完即清。*/
    private final Map<String, String> undo = new LinkedHashMap<>();

    HaCopySection(AppCompatActivity act, SimDevice dev, Button copyButton, TextView copyNote,
                  Runnable onChanged) {
        this.act = act;
        this.dev = dev;
        this.copyButton = copyButton;
        this.copyNote = copyNote;
        this.onChanged = onChanged;
    }

    /** 只在「已有映射 + 存在同型号的其它设备」时露出批量复制入口。*/
    void sync(SimConfig cfgNow, int entries) {
        if (copyButton == null) return;
        List<SimDevice> others = cfgNow == null ? new ArrayList<SimDevice>()
                : HaMapCopy.sameModelOthers(cfgNow.devices, dev.did, dev.model);
        boolean show = entries > 0 && !others.isEmpty();
        copyButton.setVisibility(show ? View.VISIBLE : View.GONE);
        if (show) copyButton.setText(HaMapCopy.buttonLabel(others.size()));
    }

    /** v548：供首页「复制到…」入口远程触发（从编辑页打开时自动弹这个框）。*/
    void open() {
        showCopyToSameModel();
    }

    /** 勾选同型号的其它设备，确认后整份覆盖。*/
    void showCopyToSameModel() {
        SimConfig cfgNow = UiBackend.config();
        String raw = HaBridge.haMapOf(dev);
        int n = 0;
        try {
            n = new JSONArray(raw).length();
        } catch (Throwable ignored) {
        }
        final List<SimDevice> others = HaMapCopy.sameModelOthers(
                cfgNow == null ? null : cfgNow.devices, dev.did, dev.model);
        if (n == 0 || others.isEmpty()) {
            Toasts.show(act, "这台还没有映射，或没有同型号的其它设备");
            return;
        }

        LinearLayout wrap = new LinearLayout(act);
        wrap.setOrientation(LinearLayout.VERTICAL);
        int p = Ui.dp(act, 18);
        wrap.setPadding(p, Ui.dp(act, Ui.SPACE_S), p, Ui.dp(act, Ui.SPACE_S));
        final List<CheckBox> boxes = new ArrayList<>();
        for (SimDevice d : others) {
            CheckBox cb = new CheckBox(act);
            cb.setText(HaMapCopy.rowLabel(d.name, d.did));
            Ui.textSize(cb, 14f);
            cb.setTextColor(Ui.ink(act));
            cb.setChecked(true);
            cb.setPadding(0, Ui.dp(act, Ui.SPACE_SM), 0, Ui.dp(act, Ui.SPACE_SM));
            wrap.addView(cb);
            boxes.add(cb);
        }
        ScrollView sv = new ScrollView(act);
        sv.addView(wrap);

        Map<String, List<String>> owners = HaEntityOwners.index(
                cfgNow == null ? null : cfgNow.devices, dev.did);
        String sharedHint = HaEntityOwners.hint(owners, HaEntityOwners.shared(raw, owners));
        String msg = HaMapCopy.confirmMessage(n, others.size())
                + (sharedHint.isEmpty() ? "" : "\n\n" + sharedHint);

        new AlertDialog.Builder(act)
                .setTitle(com.mijia.devicesim.R.string.dlg_copy_hama_title)
                .setMessage(msg)
                .setView(sv)
                // v683：用户实测「原样复制同一份」在同型号多台时没用 —— 四台空调指着同一个
                // climate 实体，动一台全体跟着动。所以把「各配各的」提成正按钮：
                // 按 spec 逐台自动匹配，谁名下已有的实体优先留给谁；原样复制降为次选。
                .setPositiveButton(com.mijia.devicesim.R.string.action_copy,
                        (d, w) -> pick(boxes, others, this::apply))
                .setNeutralButton("自动匹配", (d, w) -> pick(boxes, others, this::autoMatch))
                .setNegativeButton(Ui.cancelText(act), null)
                .show();
    }

    private void pick(List<CheckBox> boxes, List<SimDevice> all, java.util.function.Consumer<List<SimDevice>> then) {
        List<SimDevice> picked = new ArrayList<>();
        for (int i = 0; i < boxes.size(); i++) {
            if (boxes.get(i).isChecked()) picked.add(all.get(i));
        }
        then.accept(picked);
    }

    /**
     * v683：同型号多台「各配各的」——每台按自己的名字/房间去挑实体，跑一遍整机自动识别。
     *
     * <p>步骤：拉一次 HA 实体 → 后台逐台算（已被别的设备占着的实体先摘出去）→
     * 一次落盘 → <b>重新读回来核对</b>台数。最后这步是关键：以前只要 save 回调 ok 就当成功，
     * 而配置通道出问题时 save 也会回 ok，用户看到「已覆盖 8 台」再去详情页却还是旧映射。</p>
     */
    void autoMatch(List<SimDevice> targets) {
        if (targets == null || targets.isEmpty()) {
            Toasts.show(act, "没有勾选设备");
            return;
        }
        if (!haReady(UiBackend.config())) {
            Toasts.show(act, "先配好 HA 连接并启用桥接");
            return;
        }
        final String model = dev.model == null ? "" : dev.model.trim();
        if (model.isEmpty()) {
            Toasts.show(act, "这台设备还没有填型号，先回编辑页把型号填好");
            return;
        }
        // 夜间自查第 9 轮：本地没有 spec 时不再弹「先补全型号库」让用户自己再点一次 ——
        // 当场在线取一次，等这一趟的结果回来接着匹配（教训 3：让用户多点一步都算没修完）。
        SpecAwait.run(
                () -> SpecRepository.forModelRefresh(act, model),
                done -> {
                    Toasts.show(act, "本地没有 " + model + " 的 spec，正在在线取…");
                    SpecFetcher.importByModel(act, model, (ok, got, payload) -> done.onResult(ok, payload));
                },
                (spec, reason) -> {
                    if (act.isFinishing()) return;
                    if (spec == null) {
                        Ui.info(act, "还取不到这台设备的 spec",
                                reason + "\n\n自动匹配要按 spec 的属性去认实体类型，没有 spec 配不了。"
                                        + "可以去型号库导入这个型号，或先核对设备型号是否写对。");
                        return;
                    }
                    beginMatch(spec, targets);
                });
    }

    private static boolean haReady(SimConfig cfg) {
        String url = cfg == null || cfg.haBaseUrl == null ? "" : cfg.haBaseUrl.trim();
        String token = cfg == null || cfg.haToken == null ? "" : cfg.haToken.trim();
        return cfg != null && cfg.haEnabled && !url.isEmpty() && !token.isEmpty();
    }

    /** spec 到手后真正去拉实体并逐台算。在线取可能等几十秒，这里按现在的配置再核一次。*/
    private void beginMatch(MiotSpec spec, List<SimDevice> targets) {
        SimConfig cfgNow = UiBackend.config();
        if (!haReady(cfgNow)) {
            Toasts.show(act, "先配好 HA 连接并启用桥接");
            return;
        }
        final String url = cfgNow.haBaseUrl.trim();
        final String token = cfgNow.haToken.trim();
        Toasts.show(act, "正在读取 HA 实体…");
        HaBridge.fetchEntities(url, token, (list, error) -> {
            if (act.isFinishing()) return;
            if (error != null) {
                Ui.info(act, "读不到 HA 实体", String.valueOf(error));
                return;
            }
            final List<HaEntity> entities = list == null ? new ArrayList<>() : list;
            // 目标之外还在用这些实体的设备，它们的选择优先保留
            java.util.Set<String> taken = new java.util.LinkedHashSet<>();
            java.util.Set<String> targetDids = new java.util.LinkedHashSet<>();
            for (SimDevice t : targets) if (t.did != null) targetDids.add(t.did);
            for (SimDevice d : cfgNow.devices) {
                if (d == null || d.did == null) continue;
                if (d.did.equals(dev.did) || targetDids.contains(d.did)) continue;
                taken.addAll(HaMapRefs.ofDevice(d));
            }
            final java.util.Set<String> takenFinal = taken;
            new Thread(() -> {
                final List<SameModelRemap.Plan> plans = SameModelRemap.planAll(spec, entities, targets, takenFinal);
                final Map<String, String> byDid = new LinkedHashMap<>();
                for (SameModelRemap.Plan p : plans) byDid.put(p.did, p.json);
                act.runOnUiThread(() -> applyPlans(byDid, targets.size()));
            }, "mijia-sim-remap").start();
        });
    }

    private void applyPlans(Map<String, String> byDid, int total) {
        if (byDid.isEmpty()) {
            Toasts.show(act, "没有一台匹配到实体，保持原配置");
            return;
        }
        undo.clear();
        HaMapBulk.applyManyAsync(act, byDid, receipt -> {
            if (!receipt.saved) {
                if (onChanged != null) onChanged.run();
                Toasts.show(act, Ui.saveFail(act, com.mijia.devicesim.R.string.what_copy));
                return;
            }
            undo.putAll(receipt.before);
            // 重新读盘核对：save 回了 ok 不等于 Provider 里真的是这份
            ConfigRepository.reload();
            SimConfig after = UiBackend.config();
            // 夜间自查第 16 轮：分子也只能数「真写进去的那批」（receipt.before），不能按请求的
            // byDid 数。第 15 轮起 "[]" 进不了写入，那份计划却还留在 byDid 里；它当前的映射
            // 若恰好也是 "[]"，语义比较会把它算成「已确认」，confirmed 反而超过 receipt.count，
            // 界面报出「只写入 3/2 台，剩下的写盘没生效」。总览页第 10 轮就是按 before 数的。
            Map<String, String> want = HaMapWrites.written(byDid, receipt.before.keySet());
            Map<String, String> readBack = new LinkedHashMap<>();
            if (after != null) {
                for (String did : want.keySet()) {
                    SimDevice d = after.findByDid(did);
                    if (d != null) readBack.put(did, HaBridge.haMapOf(d));
                }
            }
            int confirmed = HaMapCompare.count(want, readBack);
            if (onChanged != null) onChanged.run();
            if (copyNote != null) {
                copyNote.setText("已各自匹配 " + confirmed + " 台 · 点这里撤销");
                copyNote.setVisibility(View.VISIBLE);
            }
            // 夜间自查第 11 轮：勾选里已被删掉的台数（receipt.missing）不算「写盘没生效」，
            // 分母也只取真正写进去的台数 —— 否则删过一台再来套用，界面会说
            // 「只写入 7/8 台，剩下的写盘没生效」，指错方向。
            int expect = receipt.count;
            int skipped = receipt.missing;
            if (confirmed == expect) {
                Toasts.show(act, skipped > 0
                        ? "已按各自实体匹配 " + confirmed + " 台；另有 " + skipped
                                + " 台已经不在当前清单里了（列表数据过期），这次没写"
                        : "已按各自实体匹配 " + confirmed + " 台（" + (total - confirmed) + " 台没匹配到，保持原样）");
            } else {
                Toasts.show(act, "只写入 " + confirmed + "/" + expect + " 台，剩下的写盘没生效"
                        + (skipped > 0 ? "；另有 " + skipped + " 台已经不在当前清单里了" : ""));
            }
        });
    }

    /**
     * 写入 + 立即落盘（页面里未保存的文本框不受影响，只有映射会写出去）。
     *
     * <p>v570：写内存 / 落盘 / 失败回滚 / 通知米家重读统一走 {@link HaMapBulk}，
     * 和 HA 总览页那条路径共用同一套后果；以前这里保存失败只弹一句提示，
     * 内存里的覆盖既不回滚，也不通知米家进程重读。</p>
     */
    private void apply(List<SimDevice> targets) {
        if (targets == null || targets.isEmpty()) {
            Toasts.show(act, "没有勾选设备");
            return;
        }
        String json = HaBridge.haMapOf(dev).trim();
        // 夜间自查第 15 轮：空映射有两种写法（空串 / "[]"）。以前只挡空串，"[]" 会被当成
        // 一份真映射复制出去，把这 N 台已有的映射整份清空，读回核对还会确认成功。
        if (!HaMapWrites.usable(json)) {
            Toasts.show(act, "当前设备没有可复制的映射（0 条规则）");
            return;
        }
        undo.clear();
        HaMapBulk.applyAsync(act, targets, json, receipt -> {
            if (!receipt.saved) {
                if (onChanged != null) onChanged.run();
                Toasts.show(act, Ui.saveFail(act, com.mijia.devicesim.R.string.what_copy));
                return;
            }
            undo.putAll(receipt.before);
            // v683：save 回调 ok 不等于 Provider 里真是这份，读回来数一遍再报
            ConfigRepository.reload();
            SimConfig after = UiBackend.config();
            int confirmed = 0;
            if (after != null) {
                for (String did : receipt.before.keySet()) {
                    SimDevice d = after.findByDid(did);
                    if (d != null && HaMapCompare.same(json, HaBridge.haMapOf(d))) confirmed++;
                }
            }
            if (onChanged != null) onChanged.run();
            if (copyNote != null) {
                copyNote.setText(HaMapCopy.appliedNote(confirmed));
                copyNote.setVisibility(View.VISIBLE);
            }
            // 夜间自查第 19 轮：勾选里已被删掉的台数（receipt.missing）以前在这一页直接消失，
            // 勾 8 台只报「已复制到 7 台」，用户没法分清是写盘没落地还是设备被删
            Toasts.show(act, (confirmed == receipt.count
                    ? "已复制到 " + confirmed + " 台，可撤销一次"
                    : "只写入 " + confirmed + "/" + receipt.count + " 台，写盘没生效")
                    + HaMapWrites.skippedNote(receipt.missing));
            if (confirmed > 0) remindChangeEntities(targets, json);
        });
    }

    /**
     * v683：复制完不是结束 —— 型号相同只说明「属性结构一样」，HA 里每台是各自独立的实体。
     *
     * <p>用户明确要求：复制可以留，但必须提醒去改各自的实体。这里给一份可点的设备清单：
     * 点哪台就进那台的详情页，直奔「HA 映射设置」；只提醒不阻断，原样复制对「就是要联动」
     * 的场景仍然成立。</p>
     */
    private void remindChangeEntities(List<SimDevice> targets, String json) {
        if (targets == null || targets.isEmpty()) return;
        SimConfig cfgNow = UiBackend.config();
        if (cfgNow == null) return;
        List<SimDevice> live = new ArrayList<>();
        for (SimDevice t : targets) {
            SimDevice d = cfgNow.findByDid(t.did);
            if (d != null) live.add(d);
        }
        if (live.isEmpty()) return;
        java.util.Set<String> entities = SameModelRemap.entitiesOf(json);
        StringBuilder who = new StringBuilder();
        int shown = 0;
        for (String e : entities) {
            if (shown++ >= 3) {
                who.append(" 等 ").append(entities.size()).append(" 个");
                break;
            }
            if (who.length() > 0) who.append("、");
            who.append(e);
        }
        final CharSequence[] rows = new CharSequence[live.size()];
        for (int i = 0; i < live.size(); i++) {
            rows[i] = HaMapCopy.rowLabel(live.get(i).name, live.get(i).did);
        }
        String msg = "这 " + live.size() + " 台现在和当前设备用同一批实体：\n" + who
                + "\n\n同型号只说明属性结构一样，HA 里每台是各自独立的实体。"
                + "要各自单独控制，就点下面的设备，进它的「HA 映射设置」把实体改成那一路。"
                + "\n（复制可撤销一次，就在这一页底部。）";
        Ui.list(act, "复制完成，还差一步：改各自实体", msg, rows, (d, which) -> {
            if (which < 0 || which >= live.size()) return;
            android.content.Intent i = new android.content.Intent(act, DeviceEditActivity.class);
            i.putExtra(DeviceEditActivity.EXTRA_DID, live.get(which).did);
            act.startActivity(i);
        });
    }

    /** 撤销上一次批量覆盖（只保留一次，快照用完即清）。*/
    void undoLast() {
        if (undo.isEmpty()) return;
        boolean ok = HaMapBulk.undo(act, undo);
        int n = undo.size();
        // v683 自查第 4 轮：撤销的台数也由回读证明，不拿快照条数当结果
        int restored = 0;
        if (ok) {
            ConfigRepository.reload();
            SimConfig after = UiBackend.config();
            Map<String, String> readBack = new LinkedHashMap<>();
            if (after != null) {
                for (String did : undo.keySet()) {
                    SimDevice d = after.findByDid(did);
                    // 读不到的设备不放进来，HaMapRestore 会按「没还原」计
                    if (d != null) readBack.put(did, HaBridge.haMapOf(d));
                }
            }
            restored = HaMapRestore.confirmed(undo, readBack);
        }
        undo.clear();
        if (copyNote != null) copyNote.setVisibility(View.GONE);
        if (onChanged != null) onChanged.run();
        if (!ok) {
            Toasts.show(act, Ui.fail(act, com.mijia.devicesim.R.string.what_undo,
                    com.mijia.devicesim.R.string.fail_channel));
        } else if (restored == n) {
            Toasts.show(act, "已撤销 " + restored + " 台");
        } else {
            Toasts.show(act, "只还原 " + restored + "/" + n + " 台，剩下的写盘没生效");
        }
    }

    /** 算「当前 haMap 里哪些实体已被别的设备映射」，写进提醒行；没有就隐藏。*/
    static void ownerHint(AppCompatActivity act, SimDevice dev, TextView out, String haMapRaw) {
        if (out == null) return;
        SimConfig cfgNow = UiBackend.config();
        Map<String, List<String>> idx = HaEntityOwners.index(
                cfgNow == null ? null : cfgNow.devices, dev.did);
        String text = HaEntityOwners.hint(idx, HaEntityOwners.shared(haMapRaw, idx));
        out.setText(text);
        out.setVisibility(text.isEmpty() ? View.GONE : View.VISIBLE);
    }
}

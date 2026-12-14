/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-11-12 09:38:57 +08:00
 */
package com.mijia.devicesim.ui;

import com.mijia.devicesim.core.TimeFmt;
import com.mijia.devicesim.core.Toasts;

import android.content.Intent;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.widget.SwitchCompat;

import com.mijia.devicesim.R;
import com.mijia.devicesim.core.ConfigChannel;
import com.mijia.devicesim.core.ConfigRepository;
import com.mijia.devicesim.core.DeviceCatalog;
import com.mijia.devicesim.core.MiotLabels;
import com.mijia.devicesim.core.MiotSpec;
import com.mijia.devicesim.core.SimConfig;
import com.mijia.devicesim.core.SimDevice;
import com.mijia.devicesim.core.SpecRepository;
import com.mijia.devicesim.databinding.ActivityDeviceDetailBinding;
import com.mijia.devicesim.databinding.RowDetailFieldBinding;
import com.mijia.devicesim.databinding.RowPropBinding;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 设备详情：把米家型号目录里这台设备的 68 个原始字段全摆出来。
 *
 * <p>为什么单独开一页：列表只要 7 个字段就能排好，但排查「为什么这个型号显示得不对」时，
 * 剩余 61 个字段（渠道、配网方式、网关标记、版本门槛……）才是线索。这些字段只在需要时才扫
 * details.bin / details-synced.bin，不拖慢列表。
 *
 * <p>排版照苹果技术规格页：顶部产品大图 + 名称，下面按「设备与型号 / 商品与运营 / 配网与连接」
 * 分三张卡片，每行左边中文名 + 英文键，右边原值；值太长就右对齐换行。图能点开看大图。
 */
public class DeviceDetailActivity extends SimActivity {

    static final String EXTRA_MODEL = "model";
    static final String EXTRA_NAME = "name";
    /** v555：从设备列表进来时带 did，详情页统计和动作都按这一台，不再只按型号。*/
    static final String EXTRA_DID = "did";
    /** v557：删除回执，回首页接进同一套撤销栈。 */
    public static final String EXTRA_DELETED = "deleted";
    public static final String EXTRA_DELETED_JSON = "deleted_json";
    public static final String EXTRA_DELETED_INDEX = "deleted_index";
    public static final String EXTRA_VOICE_SNAPSHOT = "voice_snapshot";
    public static final String EXTRA_VOICE_REMOVED = "voice_removed";

    /** 分组一：这台设备是谁。*/
    private static final String[][] BASIC = {
            {"icon_real", "产品图"},
            {"model", "型号"},
            {"name", "设备名称"},
            {"name_smartconfig", "智能配网名称"},
            {"desc", "描述"},
            {"brand_name", "品牌名称"},
            {"brand_id", "品牌 ID"},
            {"cate_name", "大类"},
            {"subcategory_id", "子类 ID"},
            {"pid", "产品 ID"},
            {"pd_id", "产品库 ID"},
            {"inherit_id", "继承型号 ID"},
            {"model_regex", "型号正则"},
            {"min_app_version", "最低 App 版本"},
            {"min_app_version_ios", "最低 iOS 版本"},
            {"verified_time", "认证时间"},
            {"change_time", "更新时间"},
    };

    /** 分组二：米家怎么运营它、能不能绑。*/
    private static final String[][] PRODUCT = {
            {"rank", "排序权重"},
            {"status", "状态"},
            {"ios_status", "iOS 状态"},
            {"display_type_list", "展示类型"},
            {"channel", "渠道"},
            {"space", "空间"},
            {"sc_type", "配网类型"},
            {"sc_status", "配网状态"},
            {"sc_type_more", "扩展配网类型"},
            {"sc_type_more_v2", "扩展配网类型 v2"},
            {"sc_failed", "配网失败标记"},
            {"sc_visible", "配网可见"},
            {"ios_sc_visible", "iOS 配网可见"},
            {"bind_confirm", "绑定确认"},
            {"permission_control", "权限控制"},
            {"wexin_share", "微信分享"},
            {"ct_offline_enter", "离线进入"},
            {"op_history", "运营历史"},
            {"voice_control", "语音控制"},
            {"voice_ctrl_ed", "语音控制编辑"},
            {"member_cnt", "成员数"},
            {"ios_asset", "iOS 资源"},
            {"relations", "关联设备"},
            {"resolve_type", "解析类型"},
            {"privacy_ver", "隐私版本"},
            {"is_visible_thirdcloud_device", "三方云可见"},
            {"is_native", "原生设备"},
            {"localizations", "本地化语言"},
            {"use_xiaoaidev", "使用小爱设备"},
    };

    /** 分组三：用什么协议、怎么连。*/
    private static final String[][] NET = {
            {"fiveG_wifi", "5G Wi-Fi"},
            {"eth_type", "以太网类型"},
            {"bt_rssi", "蓝牙 RSSI"},
            {"bt_bind_style", "蓝牙绑定方式"},
            {"bt_match", "蓝牙匹配"},
            {"bt_is_secure", "蓝牙加密"},
            {"bt_gateway", "蓝牙网关"},
            {"mesh_gateway", "Mesh 网关"},
            {"infrared_gateway", "红外网关"},
            {"zigbee_gateway", "Zigbee 网关"},
            {"plc_gateway", "PLC 网关"},
            {"matter_gateway", "Matter 网关"},
            {"proxy_gateway", "代理网关"},
            {"link_rssi", "链路 RSSI"},
            {"support_uwb", "UWB 支持"},
            {"ssid_type", "SSID 类型"},
            {"centre", "中心节点"},
            {"car_iot_tag", "车联标签"},
            {"is_matter_type", "Matter 类型"},
            {"is_mesh_wifi_device", "Mesh Wi-Fi 设备"},
            {"wpa3_securitymode", "WPA3 模式"},
            {"icon_bluetooth_pairing", "蓝牙配对图"},
    };

    private ActivityDeviceDetailBinding b;
    private String model;
    private String displayName;
    private String did;
    private String iconUrl;
    private MiotSpec spec;
    private boolean specExpanded;
    private boolean statusFilling;
    private boolean statusPropsExpanded;
    private boolean statusPropsInited;
    private List<MiotSpec.Prop> statusPropList;
    private SimDevice statusDevice;
    private static final int DETAIL_SPEC_COUNT = 68;
    private final ExecutorService pool = Executors.newSingleThreadExecutor();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        b = ActivityDeviceDetailBinding.inflate(getLayoutInflater());
        setContentView(b.getRoot());
        EdgeToEdge.apply(this);
        setTitle(R.string.title_device_detail);

        model = getIntent() == null ? null : getIntent().getStringExtra(EXTRA_MODEL);
        displayName = getIntent() == null ? null : getIntent().getStringExtra(EXTRA_NAME);
        did = getIntent() == null ? null : getIntent().getStringExtra(EXTRA_DID);
        if (model == null) model = "";
        if (displayName == null) displayName = "";
        if (did == null) did = "";

        b.detailName.setText(displayName.isEmpty() ? model : displayName);
        b.detailModel.setText(model.isEmpty() ? getString(R.string.msg_detail_no_model) : model);

        b.detailImage.setOnClickListener(v -> showLargeImage());
        setupActions();
        setupStatusCard();

        if (did == null || did.trim().isEmpty()) {
            b.statusCard.setVisibility(View.GONE);
        }
        b.specToggle.setOnClickListener(v -> {
            specExpanded = !specExpanded;
            applySpecFold();
        });
        applySpecFold();

        if (model.trim().isEmpty()) {
            b.detailState.setText(R.string.msg_detail_no_model);
            return;
        }

        b.detailState.setText(R.string.msg_detail_loading);
        pool.execute(() -> {
            JSONObject fields = DeviceCatalog.detailFields(this, model);
            runOnUiThread(() -> applyFields(fields));
        });
    }

    @Override
    protected void onResume() {
        super.onResume();
        renderStatusCard();
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        pool.shutdownNow();
    }

    /* ---------- 数据 → 界面 ---------- */

    private void applyFields(JSONObject f) {
        if (isFinishing() || isDestroyed()) return;
        if (f == null) {
            b.detailState.setText(R.string.msg_detail_not_found);
            return;
        }
        b.detailState.setVisibility(View.GONE);

        // 名字听调用方的：从设备列表进来显示你自己起的名字，从型号库进来就是官方名；
        // 只有没传名字时才回落到目录里的官方名。
        String name = f.optString("name", "");
        if (displayName.isEmpty() && !name.isEmpty()) b.detailName.setText(name);
        String m = f.optString("model", "");
        if (!m.isEmpty()) b.detailModel.setText(m);

        StringBuilder meta = new StringBuilder();
        String brand = f.optString("brand_name", "");
        if (!brand.isEmpty()) meta.append(brand).append(" · ");
        String cate = f.optString("cate_name", "");
        if (!cate.isEmpty()) meta.append(cate);
        long released = f.optLong("verified_time", 0);
        if (released > 0) {
            if (meta.length() > 0) meta.append(" · ");
            meta.append("认证时间").append(TimeFmt.dateTime(released * 1000L));
        }
        b.detailMeta.setText(meta);

        iconUrl = f.optString("icon_real", "").trim();
        if (!iconUrl.isEmpty()) {
            ModelIconLoader.load(b.detailImage, iconUrl, heroPx());
        } else {
            b.detailImage.setImageDrawable(null);
        }

        renderGroup(b.listBasic, BASIC, f);
        renderGroup(b.listProduct, PRODUCT, f);
        renderGroup(b.listNet, NET, f);
        renderUsage();
        renderStatusCard();
    }

    /** v555：从列表进来时给「编辑 / 克隆 / 删除」，从型号库进来没有 did，就不显示动作条。*/
    private void setupActions() {
        if (did == null || did.trim().isEmpty()) {
            b.detailActions.setVisibility(View.GONE);
            return;
        }
        b.detailActions.removeAllViews();
        b.detailActions.setVisibility(View.VISIBLE);
        addAction("编辑", false, this::editThis);
        addAction("克隆", false, this::cloneThis);
        addAction("更多", false, this::showMore);
        addAction("删除", true, this::deleteThis);
    }

    private void addAction(String label, boolean danger, Runnable task) {
        Button btn = Ui.pillButton(this, label);
        if (danger) btn.setTextColor(Ui.ERR_COLOR);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                0, Ui.dp(this, 44), 1f);
        lp.setMarginStart(Ui.dp(this, 4));
        lp.setMarginEnd(Ui.dp(this, 4));
        btn.setLayoutParams(lp);
        btn.setOnClickListener(v -> task.run());
        b.detailActions.addView(btn);
    }

    /* ---------- v557 状态与控制 ---------- */

    private void setupStatusCard() {
        b.statusEnable.setOnCheckedChangeListener((v, checked) -> {
            if (statusFilling) return;
            setEnabled(checked);
        });
        b.statusHa.setOnClickListener(v -> editThis());
        b.statusInitial.setOnClickListener(v -> editThis());
        b.statusPropToggle.setOnClickListener(v -> {
            statusPropsExpanded = !statusPropsExpanded;
            renderStatusProps();
        });
    }

    private void setEnabled(boolean checked) {
        SimConfig cfg = UiBackend.config();
        SimDevice dev = cfg == null ? null : cfg.findByDid(did);
        if (dev == null) return;
        boolean before = dev.enabled;
        dev.enabled = checked;
        if (!UiBackend.save(this, cfg)) {
            dev.enabled = before;
            statusFilling = true;
            b.statusEnable.setChecked(before);
            statusFilling = false;
            Toasts.show(this, "保存失败，启用状态没有改");
            return;
        }
        ConfigChannel.notifyConfigChanged(this);
        b.statusSummary.setText(checked ? R.string.detail_status_enabled
                : R.string.detail_status_disabled);
    }

    private void applySpecFold() {
        b.specToggle.setText(getString(specExpanded ? R.string.detail_spec_close
                : R.string.detail_spec_open, DETAIL_SPEC_COUNT));
        int vis = specExpanded ? View.VISIBLE : View.GONE;
        b.groupBasic.setVisibility(vis);
        b.groupProduct.setVisibility(vis);
        b.groupNet.setVisibility(vis);
    }

    /**
     * 刷新状态卡。只在从设备列表进来（有 did）时调用；从型号库进来没有可写的运行时状态。
     */
    private void renderStatusCard() {
        if (b == null || did == null || did.trim().isEmpty()) return;
        SimConfig cfg = UiBackend.config();
        SimDevice dev = cfg == null ? null : cfg.findByDid(did);
        statusDevice = dev;
        if (dev == null) {
            b.statusSummary.setText(R.string.detail_status_gone);
            b.statusEnable.setEnabled(false);
            b.statusHa.setText(R.string.detail_ha_none);
            b.statusInitial.setText("");
            b.statusProps.removeAllViews();
            b.statusPropToggle.setText(getString(R.string.detail_props_open, 0));
            return;
        }
        statusFilling = true;
        b.statusEnable.setEnabled(true);
        b.statusEnable.setChecked(dev.enabled);
        statusFilling = false;
        b.statusSummary.setText(dev.enabled ? R.string.detail_status_enabled
                : R.string.detail_status_disabled);

        int ha = 0;
        try {
            String raw = dev.extra == null ? null : dev.extra.get("haMap");
            if (raw != null && !raw.trim().isEmpty()) ha = new JSONArray(raw).length();
        } catch (Throwable ignored) {
        }
        b.statusHa.setText(ha > 0 ? getString(R.string.detail_ha_map, ha)
                : getString(R.string.detail_ha_none));
        b.statusInitial.setText(getString(R.string.detail_initial_summary,
                dev.initialProps == null ? 0 : dev.initialProps.size()));

        spec = SpecRepository.forModel(this, model);
        if (spec == null) {
            statusPropList = null;
            statusPropsExpanded = false;
            statusPropsInited = true;
            b.statusProps.removeAllViews();
            b.statusPropToggle.setText(getString(R.string.detail_props_open, 0));
            TextView tv = Ui.text(this, getString(R.string.detail_no_spec), 12, false, Ui.muted(this));
            tv.setPadding(0, Ui.dp(this, 6), 0, 0);
            b.statusProps.addView(tv);
            return;
        }
        List<MiotSpec.Prop> props = spec.editableProps();
        if (props.isEmpty()) props = spec.allProps();
        statusPropList = props;
        if (!statusPropsInited) {
            statusPropsExpanded = props.size() <= 8;
            statusPropsInited = true;
        }
        renderStatusProps();
    }

    private void renderStatusProps() {
        if (b == null) return;
        b.statusProps.removeAllViews();
        if (statusDevice == null || statusPropList == null) {
            b.statusPropToggle.setText(getString(R.string.detail_props_open, 0));
            b.statusProps.setVisibility(View.GONE);
            return;
        }
        int n = statusPropList.size();
        b.statusPropToggle.setText(getString(statusPropsExpanded
                ? R.string.detail_props_close : R.string.detail_props_open, n));
        b.statusProps.setVisibility(statusPropsExpanded ? View.VISIBLE : View.GONE);
        if (!statusPropsExpanded) return;

        Map<String, Object> live = StateBridge.readDevice(this, statusDevice.did);
        for (MiotSpec.Prop p : statusPropList) {
            final boolean ha = statusDevice.hasHaMapping(p.key());
            final boolean readOnly = !p.writable() || ha;
            Object v = live.get(p.key());
            if (v == null && statusDevice.initialProps != null) {
                v = statusDevice.initialProps.get(p.key());
            }
            if (v == null) v = spec.defaultValue(p);
            final RowPropBinding[] rowRef = new RowPropBinding[1];
            rowRef[0] = PropRows.add(b.statusProps, this, spec, p, v, (prop, value) -> {
                if (readOnly) return;
                boolean ok = StateBridge.writeProp(this, statusDevice.did, prop.key(), value);
                if (!ok) {
                    Toasts.show(this, "写回失败，检查米家进程是否在跑");
                    return;
                }
                if (rowRef[0] != null) {
                    rowRef[0].propValue.setText(PropRows.display(prop, value));
                }
            });
            RowPropBinding row = rowRef[0];
            String label = MiotLabels.propLabel(p);
            if (ha) label += " · " + getString(R.string.detail_prop_ha);
            else if (!p.writable()) label += " · " + getString(R.string.detail_prop_ro);
            row.propLabel.setText(label);
            if (readOnly) {
                row.propSwitch.setEnabled(false);
                row.propSpinner.setEnabled(false);
                row.propInput.setEnabled(false);
                row.propSeek.setEnabled(false);
                row.getRoot().setAlpha(0.72f);
            }
        }
    }

    private void showMore() {
        SimConfig cfg = UiBackend.config();
        final SimDevice dev = cfg == null ? null : cfg.findByDid(did);
        if (dev == null) {
            Toasts.show(this, "这台设备已不在配置里");
            return;
        }
        Ui.list(this, getString(R.string.detail_more_title), new String[]{
                getString(R.string.action_history),
                getString(R.string.action_reset_state),
                getString(R.string.action_sync_map),
                getString(R.string.action_export_device)
        }, (dialog, which) -> {
            if (which == 0) {
                DeviceHistoryDialog.show(this, dev);
            } else if (which == 1) {
                Ui.confirm(this, getString(R.string.action_reset_state),
                        "只清本地状态，不动配置和 HA 映射；重启米家后会按初始值重新起。",
                        getString(R.string.action_reset_state), () -> {
                            if (StateBridge.resetDevice(this, dev.did)) {
                                renderStatusCard();
                                Toasts.show(this, getString(R.string.msg_detail_state_reset));
                            } else {
                                Toasts.show(this, "重置失败：读不到本地状态");
                            }
                        }, null);
            } else if (which == 2) {
                if (!DeviceActions.hasHaMap(dev)) {
                    Toasts.show(this, getString(R.string.msg_no_ha_map));
                    return;
                }
                Intent i = new Intent(this, DeviceEditActivity.class);
                i.putExtra(DeviceEditActivity.EXTRA_DID, dev.did);
                i.putExtra(DeviceEditActivity.EXTRA_AUTO_HA_COPY, true);
                startActivity(i);
            } else if (which == 3) {
                exportThis(dev);
            }
        });
    }

    private void exportThis(final SimDevice dev) {
        Ui.list(this, "导出配置：要脱敏吗？", new String[]{
                "完整（含令牌）", "脱敏（令牌替换为 ***）"
        }, (dialog, which) -> {
            try {
                JSONObject o = dev.toJson();
                if (which == 1) o.put("token", "***REDACTED***");
                UiKit.copy(this, o.toString(2), "复制失败：没有内容", "米家单设备配置",
                        "已复制「" + (dev.name.isEmpty() ? dev.model : dev.name)
                                + "」配置" + (which == 1 ? "（令牌已脱敏）" : "（完整）"));
            } catch (Throwable t) {
                Toasts.show(this, "复制失败：" + t.getMessage());
            }
        });
    }

    private void editThis() {
        Intent i = new Intent(this, DeviceEditActivity.class);
        i.putExtra(DeviceEditActivity.EXTRA_DID, did);
        startActivity(i);
    }

    private void cloneThis() {
        SimConfig cfg = UiBackend.config();
        SimDevice src = cfg == null ? null : cfg.findByDid(did);
        if (src == null) {
            Toasts.show(this, "这台设备已不在配置里");
            return;
        }
        CloneDeviceDialog.show(this, cfg, src, created -> {
            if (created.isEmpty()) return;
            if (created.size() == 1) {
                Intent i = new Intent(this, DeviceEditActivity.class);
                i.putExtra(DeviceEditActivity.EXTRA_DID, created.get(0).did);
                startActivity(i);
            } else {
                Toasts.show(this, "已克隆 " + created.size() + " 台「"
                        + SimDevice.plainName(src.name, src.model) + "」");
            }
        });
    }

    private void deleteThis() {
        SimConfig cfg = UiBackend.config();
        SimDevice src = cfg == null ? null : cfg.findByDid(did);
        if (src == null) {
            Toasts.show(this, "这台设备已不在配置里");
            return;
        }
        Ui.confirm(this, "删除「" + src.name + "」",
                "会从模块配置里移除这台模拟设备，并清掉本地状态和指向它的语音口令；"
                        + "删错了可回列表点「撤销」。",
                "删除", null, () -> {
                    DeviceActions.DeleteReceipt receipt = DeviceActions.delete(this, cfg, src);
                    if (receipt == null) {
                        Toasts.show(this, "删除失败：配置写不进去");
                        return;
                    }
                    Intent data = new Intent();
                    data.putExtra(EXTRA_DELETED, true);
                    data.putExtra(EXTRA_DELETED_JSON, receipt.device.toJsonSafe().toString());
                    data.putExtra(EXTRA_DELETED_INDEX, receipt.index);
                    data.putExtra(EXTRA_VOICE_SNAPSHOT, receipt.voiceSnapshot);
                    data.putExtra(EXTRA_VOICE_REMOVED, receipt.voiceRemoved);
                    setResult(RESULT_OK, data);
                    Toasts.show(this, "已删除「" + src.name + "」，可在列表撤销");
                    finish();
                });
    }

    /**
     * 这个型号在本机的模拟使用情况（v531）。
     *
     * <p>以前「这台到底被米家调用过没有」只能去调试页翻全量流水，还得自己找型号。
     * 调用流水只存在米家进程的内存里，应用进程能拿到的是 Provider 落盘的那份快照，
     * 所以这里读 {@link UiBackend#readCallLog} 再按 model 过滤。
     */
    private void renderUsage() {
        b.listUsage.removeAllViews();
        final String selfDid = did == null ? "" : did.trim();
        java.util.List<SimDevice> same = new java.util.ArrayList<>();
        SimDevice self = null;
        int enabled = 0;
        try {
            SimConfig cfg = ConfigRepository.current();
            if (cfg != null) {
                for (SimDevice d : cfg.devices) {
                    if (model.equals(d.model)) {
                        same.add(d);
                        if (d.enabled) enabled++;
                    }
                    if (!selfDid.isEmpty() && selfDid.equals(d.did)) self = d;
                }
            }
        } catch (Throwable ignored) {
        }

        // 流水按时间倒序取前 5 条；同时统计 24 小时内的调用次数
        java.util.List<JSONObject> hits = new java.util.ArrayList<>();
        long dayAgo = System.currentTimeMillis() - 24L * 60 * 60 * 1000;
        com.mijia.devicesim.core.CallStats.Tally tally = null;
        try {
            String rawLog = UiBackend.readCallLog(this);
            // v555：带 did 时按这一台统计；从型号库进来没有 did，才退回同型号合计
            tally = selfDid.isEmpty()
                    ? com.mijia.devicesim.core.CallStats.ofModel(rawLog, model, dayAgo)
                    : com.mijia.devicesim.core.CallStats.ofDevice(rawLog, selfDid, dayAgo);
            JSONArray arr = new JSONArray(rawLog);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                if (!selfDid.isEmpty()) {
                    if (!selfDid.equals(o.optString("did", ""))) continue;
                } else if (!model.equals(o.optString("model", ""))) {
                    continue;
                }
                if (hits.size() < 5) hits.add(o);
            }
        } catch (Throwable ignored) {
        }

        java.util.List<String[]> rows = new java.util.ArrayList<>();
        if (!selfDid.isEmpty()) {
            String name = self == null ? "这台已不在配置里" : self.name;
            rows.add(new String[]{"这台设备", "did",
                    name + (self == null ? "" : (self.enabled ? "（启用）" : "（停用）"))});
        }
        if (same.isEmpty()) {
            rows.add(new String[]{"同型号", "count", "还没建过这个型号的模拟设备"});
        } else {
            rows.add(new String[]{"同型号", "count", same.size() + " 台（启用 " + enabled + " 台）"});
        }
        if (hits.isEmpty()) {
            rows.add(new String[]{"最近调用", "log",
                    same.isEmpty() ? "没有调用记录" : "24 小时 0 次；调用一次后这里会出现时间与结果"});
        } else {
            rows.add(new String[]{"最近调用", "log",
                    com.mijia.devicesim.core.CallStats.describe(tally) + "；下面是最近 5 条"});
            for (JSONObject o : hits) {
                String key = o.optString("key", "");
                String in = o.optString("in", "");
                String out = o.optString("out", "");
                String detail = (key.isEmpty() ? "" : key + " = ") + in;
                if (!out.isEmpty()) detail += " → " + out;
                long ms = o.optLong("ms", 0);
                if (ms > 0) detail += "  " + ms + "ms";
                rows.add(new String[]{timeStamp(o.optLong("ts", 0)),
                        com.mijia.devicesim.core.CallStats.opLabel(o.optString("op", "")), detail});
            }
        }

        LayoutInflater inf = LayoutInflater.from(this);
        for (int i = 0; i < rows.size(); i++) {
            RowDetailFieldBinding row = RowDetailFieldBinding.inflate(inf, b.listUsage, false);
            row.fieldLabel.setText(rows.get(i)[0]);
            row.fieldKey.setText(rows.get(i)[1]);
            row.fieldValue.setText(rows.get(i)[2]);
            final String label = rows.get(i)[0];
            row.getRoot().setOnLongClickListener(v -> {
                copyValue(label, row.fieldValue.getText().toString());
                return true;
            });
            row.fieldDivider.setVisibility(i == rows.size() - 1 ? View.GONE : View.VISIBLE);
            b.listUsage.addView(row.getRoot());
        }
    }

    /** 流水时间戳：当天的只显示时分秒，隔天的带上月日时分秒（与首页属性历史同一口径）。*/
    private static String timeStamp(long ts) {
        if (ts <= 0) return "--";
        java.util.Calendar now = java.util.Calendar.getInstance();
        java.util.Calendar c = java.util.Calendar.getInstance();
        c.setTimeInMillis(ts);
        boolean today = now.get(java.util.Calendar.YEAR) == c.get(java.util.Calendar.YEAR)
                && now.get(java.util.Calendar.DAY_OF_YEAR) == c.get(java.util.Calendar.DAY_OF_YEAR);
        // v547：隔天也带秒，跟首页属性历史的 shortSec 对齐；跨年会自动补年份
        return today ? TimeFmt.clock(ts) : TimeFmt.shortSec(ts);
    }

    private void renderGroup(LinearLayout list, String[][] defs, JSONObject fields) {
        list.removeAllViews();
        LayoutInflater inf = LayoutInflater.from(this);
        for (int i = 0; i < defs.length; i++) {
            RowDetailFieldBinding row = RowDetailFieldBinding.inflate(inf, list, false);
            String label = defs[i][1];
            row.fieldLabel.setText(label);
            row.fieldKey.setText(defs[i][0]);
            row.fieldValue.setText(valueOf(fields, defs[i][0]));
            // 长按整行复制这一项的原文：排查时直接粘到聊天/文档里，不用手抄 URL
            row.getRoot().setOnLongClickListener(v -> {
                copyValue(label, row.fieldValue.getText().toString());
                return true;
            });
            // 每张卡片最后一行不画发丝线，否则卡片底边会多出一道悬浮的线
            row.fieldDivider.setVisibility(i == defs.length - 1 ? View.GONE : View.VISIBLE);
            list.addView(row.getRoot());
        }
    }

    /** 值复制到剪贴板；空值没意义，静默跳过。*/
    private void copyValue(String label, String value) {
        // v546：剪贴板收口到 UiKit.copy，空值给一句提示而不是静默——用户点了一下没反应更迷惑
        UiKit.copy(this, value, "这个字段是空的，没有可复制的内容", label,
                getString(R.string.msg_copied_field, label));
    }

    /** 原值怎么显示：时间字段转成可读日期，数组拼成逗号串，空值标「（空）」。*/
    private String valueOf(JSONObject f, String key) {
        Object v = f.opt(key);
        if (v == null || v == JSONObject.NULL) return getString(R.string.label_detail_empty);
        if (v instanceof String) {
            String s = ((String) v).trim();
            return s.isEmpty() ? getString(R.string.label_detail_empty) : s;
        }
        if (v instanceof JSONArray) {
            JSONArray a = (JSONArray) v;
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < a.length(); i++) {
                if (sb.length() > 0) sb.append(", ");
                sb.append(a.opt(i));
            }
            return sb.length() == 0 ? "[]" : sb.toString();
        }
        if (v instanceof Boolean) {
            return ((Boolean) v) ? "true" : "false";
        }
        if (v instanceof Number) {
            long n = ((Number) v).longValue();
            if (("verified_time".equals(key) || "change_time".equals(key)) && n > 0) {
                return TimeFmt.dateTime(n * 1000L);
            }
            return String.valueOf(v);
        }
        return String.valueOf(v);
    }

    /* ---------- 大图 ---------- */

    private void showLargeImage() {
        if (iconUrl == null || iconUrl.isEmpty()) return;
        int width = Math.max(Ui.dp(this, 240),
                getResources().getDisplayMetrics().widthPixels - Ui.dp(this, 48));
        ImageView iv = new ImageView(this);
        iv.setAdjustViewBounds(true);
        iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        iv.setLayoutParams(new ViewGroup.LayoutParams(width, ViewGroup.LayoutParams.WRAP_CONTENT));

        new AlertDialog.Builder(this)
                .setView(iv)
                .setPositiveButton(R.string.action_close, null)
                .show();
        // 大图按屏宽解码，缩略图那套 144px 缓存在这里不够用
        ModelIconLoader.load(iv, iconUrl, width);
    }

    private int heroPx() {
        return Math.max(Ui.dp(this, 180), getResources().getDisplayMetrics().widthPixels - Ui.dp(this, 72));
    }

}

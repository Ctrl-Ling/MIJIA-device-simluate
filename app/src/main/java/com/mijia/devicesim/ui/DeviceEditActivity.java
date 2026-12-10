/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-07 20:12:11 +08:00
 */
package com.mijia.devicesim.ui;

import com.mijia.devicesim.core.Devices;
import com.mijia.devicesim.core.Toasts;

import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.activity.OnBackPressedCallback;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;

import org.json.JSONArray;
import org.json.JSONObject;

import com.mijia.devicesim.R;
import com.mijia.devicesim.bridge.ForwardAligner;
import com.mijia.devicesim.bridge.ForwardBridge;
import com.mijia.devicesim.bridge.HaAutoMapper;
import com.mijia.devicesim.bridge.HaBridge;
import com.mijia.devicesim.bridge.HaEntity;
import com.mijia.devicesim.core.ConfigChannel;
import com.mijia.devicesim.core.Consts;
import com.mijia.devicesim.core.DeviceCatalog;
import com.mijia.devicesim.core.MiotSpec;
import com.mijia.devicesim.core.SimConfig;
import com.mijia.devicesim.core.SimDevice;
import com.mijia.devicesim.core.SpecFetcher;
import com.mijia.devicesim.core.SpecRepository;
import com.mijia.devicesim.voice.AliasUtil;
import com.mijia.devicesim.voice.DeviceOrder;
import com.mijia.devicesim.voice.VoiceRuleStore;
import com.mijia.devicesim.databinding.ActivityDeviceEditBinding;
import com.mijia.devicesim.databinding.RowPropBinding;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * 单台模拟设备的编辑页。
 *
 * <p>这里改的是同一个 {@link SimDevice} 对象 —— 它是 {@link SimConfig#devices} 里的那个实例，
 * 所以「保存并生效」只要把整份配置写回 Provider；点「取消」则整体重载，本地不留半成品。
 *
 * <p>属性初值一改动就同时写一份实时状态：这样还没保存设备也能立刻在米家面板上看到变化，
 * 但正式的值来源仍然是配置（下次没状态覆盖时回落到的地方）。
 */
public class DeviceEditActivity extends AppCompatActivity {

    static final String EXTRA_DID = "did";
    /** 从型号库新建设备时带上：进来就自动把 spec 拉下来，不用再点「在线取 spec」。*/
    static final String EXTRA_AUTO_SPEC = "autoSpec";
    private static final String EXTRA_MODEL = "model";

    private ActivityDeviceEditBinding b;
    private SimConfig cfg;
    private SimDevice dev;
    private MiotSpec spec;
    private final Map<String, RowPropBinding> propRows = new LinkedHashMap<>();

    /** 程序正在往控件回填时置真，避免回填触发监听器又写回一次值。*/
    private boolean filling;

    /** 进页面那一刻的内容指纹：返回时拿它跟当前值对比，判断有没有动了没保存的修改。*/
    private String savedSignature;
    /** 进页面时的设备名：改名后用它把旧名下的别名迁到新名。*/
    private String aliasOriginalName;

    /* 真设备转发映射卡片 */
    private TextView fwdTargetText;
    private Button fwdPickButton;
    private android.widget.LinearLayout fwdPickRow;
    private TextView fwdMapSummary;
    private EditText fwdMapField;
    /** v382：卡片顶部的开关；关掉 = 转发 hook 不生效，下面的选择区整体收起。*/
    private androidx.appcompat.widget.SwitchCompat fwdSwitch;
    /** 开关下面的内容容器（简介 + 选设备 + 摘要）。*/
    private LinearLayout fwdBody;
    /** 选中的真设备型号（对齐要用它的 spec），仅内存态；did/map 落在 dev.extra。*/
    private String fwdRealModel = "";
    private String fwdRealName = "";

    /* v382：HA 映射卡片（从长按菜单搬来的） */
    private androidx.appcompat.widget.SwitchCompat haSwitch;
    private LinearLayout haBody;

    /** 当前打开的「HA 映射设置」弹窗；映射生成成功后用它就地收起、回编辑页。*/
    private AlertDialog haMapDialog;
    /** 生成映射成功后的收尾动作（关弹窗 + 回编辑页）。由 HA 映射弹窗建立，用完即清。*/
    private Runnable haMapAfterWrite;
    private TextView haMapSummary;

    /* 语音别名卡片 */
    private EditText aliasField;
    private TextView aliasConflictText;

    /* v332 语音默认指令卡片：喊设备的泛化口令时默认执行哪条具体指令 */
    private EditText defaultField;
    private TextView defaultHintText;

    private final ActivityResultLauncher<Intent> modelPicker =
            registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), r -> {
                if (r.getResultCode() != RESULT_OK || r.getData() == null) return;
                String model = r.getData().getStringExtra(ModelLibraryActivity.EXTRA_PICKED_MODEL);
                String pickedName = r.getData().getStringExtra(ModelLibraryActivity.EXTRA_PICKED_NAME);
                if (model != null && !model.isEmpty()) {
                    b.inputModel.setText(model);
                    // 型号库里带中文名时，顺手把设备名填成「#米家扫地机器人6Pro」。
                    // 只有新设备（名字还空着 / 已带 #）才补前缀，老设备用户改过的名字不动。
                    if (pickedName != null && !pickedName.isEmpty()) {
                        String cur = dev.name == null ? "" : dev.name.trim();
                        dev.name = (cur.isEmpty() || cur.startsWith(SimDevice.NAME_PREFIX))
                                ? SimDevice.taggedName(pickedName, pickedName)
                                : SimDevice.plainName(pickedName, pickedName);
                        b.inputName.setText(dev.name);
                    }
                    reloadSpec();
                    // 刚挑完型号：本地没有 spec 就直接去官方库拉，别让人再点一次
                    autoFetchSpecIfMissing();
                }
            });

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        UiBackend.ensure(this);
        cfg = UiBackend.config();

        b = ActivityDeviceEditBinding.inflate(getLayoutInflater());
        setContentView(b.getRoot());

        String did = getIntent() == null ? null : getIntent().getStringExtra(EXTRA_DID);
        dev = did == null ? null : cfg.findByDid(did);
        if (dev == null) {
            Toasts.show(this, "配置里没有这台设备（可能已被删除）");
            finish();
            return;
        }

        setTitle(dev.name.isEmpty() ? dev.did : dev.name);
        b.editDid.setText(dev.did + "　　" + getString(R.string.label_sort) + " " + dev.sort);

        fillIdentityFields();
        setupTypeSpinner();
        setupForwardCard();
        setupHaCard();
        setupAliasCard();
        setupDefaultCard();
        setupButtons();
        setupPropFold();

        reloadSpec();
        if (getIntent() != null && getIntent().getBooleanExtra(EXTRA_AUTO_SPEC, false)) {
            autoFetchSpecIfMissing();
        }

        // 进页面先把「干净」的指纹记下来；之后返回时跟它比，改过就弹二次确认
        aliasOriginalName = dev.name;
        savedSignature = contentSignature();
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                if (hasUnsavedChanges()) confirmLeave();
                else leaveWithoutSaving();
            }
        });
    }

    /** 编辑页右上角只有一项「设备详情」：型号库的那些原始字段放溢出菜单，不占表单地方。*/
    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        getMenuInflater().inflate(R.menu.menu_device_edit, menu);
        return true;
    }

    @Override
    public boolean onOptionsItemSelected(@NonNull MenuItem item) {
        if (item.getItemId() == android.R.id.home) {
            // 标题栏的返回箭头也走同一套「有没有改过」的判断，别从这就绕过确认框
            getOnBackPressedDispatcher().onBackPressed();
            return true;
        }
        if (item.getItemId() == R.id.action_device_detail) {
            Intent i = new Intent(this, DeviceDetailActivity.class);
            i.putExtra(DeviceDetailActivity.EXTRA_MODEL, dev.model);
            i.putExtra(DeviceDetailActivity.EXTRA_NAME, dev.name);
            startActivity(i);
            return true;
        }
        return super.onOptionsItemSelected(item);
    }

    /* ---------- 未保存的修改 ---------- */

    /** 把会写进配置的字段压成一个字符串；属性初值按键名排序，避免 Map 顺序不同误判成改动。*/
    private String contentSignature() {
        StringBuilder sb = new StringBuilder(256);
        sb.append(dev.name).append('\u0000')
                .append(dev.model).append('\u0000')
                .append(dev.homeId).append('\u0000')
                .append(dev.roomName).append('\u0000')
                .append(dev.parentDid).append('\u0000')
                .append(dev.token).append('\u0000')
                .append(dev.mac).append('\u0000')
                .append(dev.online).append('\u0000')
                .append(dev.type).append('\u0000');
        if (dev.extra != null) {
            sb.append("fwdDid=").append(dev.extra.get(ForwardBridge.K_FORWARD_DID)).append('|');
            sb.append("fwdMap=").append(dev.extra.get(ForwardBridge.K_FORWARD_MAP)).append('|');
            // v382：两个开关的显式标记与 haMap 都算「改过」，返回时才会提醒保存
            sb.append("fwdOn=").append(dev.extra.get(ForwardBridge.K_FORWARD_ON)).append('|');
            sb.append("haOn=").append(ForwardBridge.isOn(dev) ? "1" : "0")
                    .append(HaBridge.isDeviceSwitchOn(dev) ? "1" : "0").append('|');
            sb.append("haMap=").append(HaBridge.haMapOf(dev)).append('|');
        }
        sb.append("alias=").append(aliasField == null ? "" : aliasField.getText().toString()).append('|');
        sb.append("default=").append(defaultField == null ? "" : defaultField.getText().toString()).append('|');
        for (Map.Entry<String, Object> e : new TreeMap<>(dev.initialProps).entrySet()) {
            sb.append(e.getKey()).append('=').append(String.valueOf(e.getValue())).append('\u0000');
        }
        return sb.toString();
    }

    private boolean hasUnsavedChanges() {
        return savedSignature != null && !savedSignature.equals(contentSignature());
    }

    /** 编辑过但没保存就返回：给一次反悔的机会 —— 保存 / 放弃修改 / 继续编辑。*/
    private void confirmLeave() {
        new AlertDialog.Builder(this)
                .setTitle(R.string.dlg_unsaved_title)
                .setMessage(R.string.dlg_unsaved_msg)
                .setPositiveButton(R.string.action_save, (d, w) -> save())
                .setNeutralButton(R.string.action_discard, (d, w) -> {
                    UiBackend.revert(this);
                    leaveWithoutSaving();
                })
                .setNegativeButton(R.string.action_keep_editing, null)
                .show();
    }

    /** 什么都不写，直接走人；已保存的配置不受影响，内存里的改动由调用方决定要不要回滚。*/
    private void leaveWithoutSaving() {
        setResult(RESULT_CANCELED);
        finish();
    }

    /** 型号定了、本地又没 spec 时自动去 miot-spec.org 拉一份；已有 spec 就不打扰网络。*/
    private void autoFetchSpecIfMissing() {
        if (spec != null || dev.model == null || dev.model.trim().isEmpty()) return;
        fetchSpecOnline();
    }

    /* ---------- 基础信息 ---------- */

    private void fillIdentityFields() {
        filling = true;
        b.inputName.setText(dev.name);
        b.inputModel.setText(dev.model);
        b.inputHome.setText(dev.homeId);
        b.inputRoom.setText(dev.roomName);
        b.inputParentDid.setText(dev.parentDid);
        b.inputToken.setText(dev.token);
        b.inputMac.setText(dev.mac);
        b.switchOnline.setChecked(dev.online);
        filling = false;

        b.inputName.addTextChangedListener(once((s) -> dev.name = s));
        b.inputHome.addTextChangedListener(once((s) -> dev.homeId = s.trim()));
        b.inputRoom.addTextChangedListener(once((s) -> {
            // 手动输入房间名 = 解除房间 id 绑定（id 只在「选择房间」时写入，
            // 这样米家给房间改名后仍能按 id 跟随）
            dev.roomId = "";
            dev.roomName = s;
        }));
        b.inputParentDid.addTextChangedListener(once((s) -> dev.parentDid = s));
        b.inputToken.addTextChangedListener(once((s) -> dev.token = s.toUpperCase(java.util.Locale.ROOT)));
        b.inputMac.addTextChangedListener(once((s) -> dev.mac = s.toUpperCase(java.util.Locale.ROOT)));

        // 型号改动会影响 spec，单独处理：失焦时重载属性编辑器
        b.inputModel.addTextChangedListener(once((s) -> dev.model = s.trim()));
        b.inputModel.setOnFocusChangeListener((v, hasFocus) -> {
            if (!hasFocus) reloadSpec();
        });
        b.switchOnline.setOnCheckedChangeListener((v, checked) -> dev.online = checked);
    }

    private interface TextSink {
        void accept(String s);
    }

    /** 一个只关心「现在文本是什么」的 TextWatcher。*/
    private TextWatcher once(TextSink sink) {
        return new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable e) {
                if (filling) return;
                sink.accept(e == null ? "" : e.toString());
            }
        };
    }

    private void setupTypeSpinner() {
        ArrayAdapter<CharSequence> a = ArrayAdapter.createFromResource(this,
                R.array.device_types, R.layout.item_spinner_glass);
        a.setDropDownViewResource(R.layout.item_spinner_dropdown_glass);
        b.spinnerType.setAdapter(a);
        b.spinnerType.setBackgroundResource(R.drawable.bg_glass_pill_input);
        b.spinnerType.setPopupBackgroundResource(R.drawable.bg_glass_popup);
        b.spinnerType.setPadding(dp(12), 0, dp(10), 0);
        b.spinnerType.setSelection(Labels.typeIndex(dev.type), false);
        b.spinnerType.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                dev.type = Labels.typeFromIndex(DeviceEditActivity.this, position);
                updateParentRowVisibility();
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {
            }
        });
        updateParentRowVisibility();
    }

    /* ---------- 米家三方设备转发映射卡片 ---------- */

    private int dp(int v) {
        return Ui.dp(this, v);
    }

    /** 药丸形胶囊：模块里可点的筛选/开关小按钮都用它，不再出现系统 Spinner 的湖蓝大方块。*/
    private TextView chipView(String label) {
        TextView t = new TextView(this);
        t.setText(label);
        t.setTextSize(12f);
        t.setGravity(Gravity.CENTER);
        t.setSingleLine(true);
        t.setPadding(dp(12), dp(6), dp(12), dp(6));
        t.setBackgroundResource(R.drawable.bg_glass_pill);
        t.setTextColor(getColor(R.color.ink_muted));
        return t;
    }

    /** 胶囊的选中 / 未选中两态；皮肤统一在 UiKit 里定义，这层只决定未选中长什么样。*/
    private void styleChip(TextView t, boolean on) {
        UiKit.chip(t, on, R.drawable.bg_glass_pill, R.color.ink_muted);
    }

    /** 一组胶囊里只有一颗亮：分组筛选是单选。*/
    private void syncChips(List<TextView> chips, int sel) {
        for (int i = 0; i < chips.size(); i++) styleChip(chips.get(i), i == sel);
    }

    /**
     * Spinner 换成模块皮肤：收起是玻璃胶囊 + 墨色 13sp，展开是白底列表。
     * 系统默认的 simple_spinner_item 在这种浅色玻璃弹窗上是一片湖蓝方块，非常突兀。
     */
    private void styleSpinner(android.widget.Spinner sp, List<String> opts) {
        ArrayAdapter<String> ad = new ArrayAdapter<String>(this, R.layout.item_spinner_glass, opts);
        ad.setDropDownViewResource(R.layout.item_spinner_dropdown_glass);
        sp.setAdapter(ad);
        sp.setBackgroundResource(R.drawable.bg_glass_pill_input);
        sp.setPadding(dp(12), 0, dp(10), 0);
        sp.setPopupBackgroundResource(R.drawable.bg_glass_popup);
    }

    /** 勾选框的勾换成主色绿，文字回到模块的 12sp 墨色，不再跟系统走湖蓝。*/
    private void tintCheck(android.widget.CheckBox cb) {
        int[][] states = new int[][]{new int[]{android.R.attr.state_checked}, new int[]{}};
        int[] colors = new int[]{getColor(R.color.accent), getColor(R.color.ink_muted)};
        cb.setButtonTintList(new android.content.res.ColorStateList(states, colors));
        cb.setTextSize(12f);
        cb.setTextColor(getColor(R.color.ink));
    }

    /** 说明文字装进淡玻璃卡片：弹窗里不再是一大段裸灰字贴在标题下面。*/
    private TextView helpCard(String text) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(11.5f);
        t.setLineSpacing(dp(3), 1f);
        t.setTextColor(getColor(R.color.ink_muted));
        t.setBackgroundResource(R.drawable.bg_glass_card_faint);
        t.setPadding(dp(14), dp(11), dp(14), dp(11));
        return t;
    }

    /** 实体列表的一行：名称一行、[分组] entity_id + 能力摘要一行，跟模块设备行同一套排版。*/
    private class EntityRowAdapter extends android.widget.BaseAdapter {
        final List<HaEntity> items = new ArrayList<HaEntity>();
        /** 多选批量映射时勾中的实体 id。*/
        final java.util.Set<String> selected = new java.util.HashSet<String>();

        @Override public int getCount() { return items.size(); }
        @Override public Object getItem(int i) { return i >= 0 && i < items.size() ? items.get(i) : null; }
        @Override public long getItemId(int i) { return i; }

        @Override
        public View getView(int position, View reuse, ViewGroup parent) {
            LinearLayout row;
            if (reuse instanceof LinearLayout) {
                row = (LinearLayout) reuse;
            } else {
                row = new LinearLayout(DeviceEditActivity.this);
                row.setOrientation(LinearLayout.VERTICAL);
                row.setPadding(dp(10), dp(9), dp(10), dp(9));
                TextView title = new TextView(DeviceEditActivity.this);
                title.setId(android.R.id.text1);
                title.setTextSize(14f);
                title.setTextColor(getColor(R.color.ink));
                title.setSingleLine(true);
                title.setEllipsize(android.text.TextUtils.TruncateAt.END);
                row.addView(title);
                TextView sub = new TextView(DeviceEditActivity.this);
                sub.setId(android.R.id.text2);
                sub.setTextSize(11f);
                sub.setTextColor(getColor(R.color.ink_muted));
                sub.setPadding(0, dp(2), 0, 0);
                row.addView(sub);
            }
            HaEntity e = items.get(position);
            boolean picked = selected.contains(e.id);
            TextView title = row.findViewById(android.R.id.text1);
            title.setText(picked ? "✓ " + e.displayName() : e.displayName());
            title.setTextColor(getColor(picked ? R.color.accent_deep : R.color.ink));
            String cap = e.capabilitySummary();
            ((TextView) row.findViewById(android.R.id.text2)).setText(
                    "[" + e.groupKey() + "] " + e.id + (cap.isEmpty() ? "" : "\u3000" + cap));
            return row;
        }
    }

    private void toast(String msg) {
        Toasts.show(this, msg);
    }

    /**
     * 动态构建「米家三方设备映射」卡片：选一台账号里真实存在的设备，自动对齐动作编号。
     * 配置落在 dev.extra 的 forwardDid / forwardMap，随 config.json 一起保存。
     *
     * <p>v382：卡片顶部改成开关。关掉后写 forwardOn=0，转发 hook 一律不生效，下面的
     * 「选择真设备 / 对齐摘要 / 动作映射 JSON」整块收起；打开才恢复原来的样子。
     * 和下方的 HA 映射互斥：打开转发会把 HA 开关关掉。
     */
    private void setupForwardCard() {
        // v353：绑定真实设备是全局开关项（⋮ → 更多开关），默认关闭。
        // 关闭时整张转发卡片 + 动作映射框都不显示、不参与编辑，等同于没有这个功能；
        // 打开后才恢复原来的绑定/对齐/透传行为。
        SimConfig curCfg = UiBackend.config();
        boolean bindingOn = curCfg != null && curCfg.realDeviceBinding;
        b.forwardContainer.setVisibility(bindingOn ? View.VISIBLE : View.GONE);
        if (!bindingOn) {
            fwdSwitch = null;
            fwdBody = null;
            fwdMapField = null;
            b.fwdMapContainer.setVisibility(View.GONE);
            return;
        }

        LinearLayout box = b.forwardContainer;
        box.removeAllViews();

        // 标题 + 开关同一行
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = new TextView(this);
        title.setText("米家三方设备映射（可选）");
        title.setTextSize(15f);
        title.setTextColor(getColor(R.color.ink));
        title.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        head.addView(title);
        fwdSwitch = new androidx.appcompat.widget.SwitchCompat(this);
        head.addView(fwdSwitch);
        box.addView(head);

        // 开关下面的正文
        fwdBody = new LinearLayout(this);
        fwdBody.setOrientation(LinearLayout.VERTICAL);
        box.addView(fwdBody);

        TextView intro = new TextView(this);
        intro.setText("把假设备的开关/动作转发给一台真设备。选好会自动对齐动作编号，"
                + "也可手改；留空不转发。");
        intro.setTextSize(12f);
        intro.setTextColor(getColor(R.color.ink_muted));
        intro.setPadding(0, dp(2), 0, dp(6));
        fwdBody.addView(intro);

        android.widget.LinearLayout row = new android.widget.LinearLayout(this);
        row.setOrientation(android.widget.LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        fwdPickRow = row;

        // 选中真设备后：左边是药丸输入框（显示已选设备），右边是药丸按钮，
        // 跟本页「所属家庭 / 所属房间」两行完全同款：44dp 高、14sp、同一张药丸底。
        fwdTargetText = new TextView(this);
        fwdTargetText.setTextSize(13f);
        fwdTargetText.setTextColor(getColor(R.color.ink));
        fwdTargetText.setBackgroundResource(R.drawable.bg_glass_pill_input);
        fwdTargetText.setPadding(dp(14), dp(8), dp(14), dp(8));
        fwdTargetText.setMinimumHeight(dp(44));
        fwdTargetText.setGravity(Gravity.CENTER_VERTICAL);
        fwdTargetText.setSingleLine(true);
        fwdTargetText.setEllipsize(android.text.TextUtils.TruncateAt.END);
        row.addView(fwdTargetText);

        Button pick = pillButton("选择真设备");
        fwdPickButton = pick;
        pick.setOnClickListener(v -> pickRealDevice());
        row.addView(pick);
        fwdBody.addView(row);

        fwdMapSummary = new TextView(this);
        fwdMapSummary.setTextSize(12f);
        fwdMapSummary.setTextColor(getColor(R.color.ink_muted));
        fwdMapSummary.setPadding(0, dp(6), 0, dp(2));
        fwdBody.addView(fwdMapSummary);

        // 动作映射 JSON 挪到独立容器（XML 里位于「所属房间」下方），不再挤在转发卡片里
        android.widget.LinearLayout mapBox = b.fwdMapContainer;
        mapBox.removeAllViews();
        TextView mapLabel = new TextView(this);
        mapLabel.setText("动作映射 JSON（自动生成，可手改；留空=整台透传）");
        mapLabel.setTextSize(12f);
        mapLabel.setTextColor(getColor(R.color.ink_muted));
        mapLabel.setPadding(0, dp(10), 0, dp(2));
        mapBox.addView(mapLabel);

        fwdMapField = new EditText(this);
        fwdMapField.setHint("[{\"from\":\"2:1\",\"to\":\"2:1\",\"kind\":\"property\"}]");
        fwdMapField.setInputType(android.text.InputType.TYPE_CLASS_TEXT
                | android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        fwdMapField.setMinLines(2);
        fwdMapField.setTextSize(12f);
        fwdMapField.setBackgroundResource(R.drawable.bg_glass_pill_input);
        fwdMapField.setPadding(dp(12), dp(10), dp(12), dp(10));
        mapBox.addView(fwdMapField);

        // 回填已有配置
        String did = dev.extra == null ? null : dev.extra.get(ForwardBridge.K_FORWARD_DID);
        String map = dev.extra == null ? null : dev.extra.get(ForwardBridge.K_FORWARD_MAP);
        if (map != null) fwdMapField.setText(map);
        // 进页面时 fwdRealName/Model 是空的：从真实设备清单按 did 找回名字，别只显示裸 did
        if (did != null && !did.trim().isEmpty() && fwdRealName.isEmpty()) {
            try {
                JSONArray arr = new JSONArray(ConfigChannel.readRealDevs(this));
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.optJSONObject(i);
                    if (o == null || !did.equals(o.optString("did").trim())) continue;
                    fwdRealName = o.optString("name").trim();
                    fwdRealModel = o.optString("model").trim();
                    break;
                }
            } catch (Throwable ignored) {
            }
        }
        refreshForwardSummary(did, map);

        // 开关初值：显式 forwardOn 优先，老配置（只有 forwardDid）也算开
        filling = true;
        fwdSwitch.setChecked(ForwardBridge.isOn(dev));
        filling = false;
        fwdSwitch.setOnCheckedChangeListener((v, checked) -> {
            if (filling) return;
            if (checked) {
                // 互斥：HA 让位（UI 和存储一起关）
                HaBridge.setDeviceSwitch(dev, false);
                if (haSwitch != null) {
                    filling = true;
                    haSwitch.setChecked(false);
                    filling = false;
                }
            }
            ForwardBridge.setOn(dev, checked);
            refreshMappingSections();
            String curDid = dev.extra == null ? null : dev.extra.get(ForwardBridge.K_FORWARD_DID);
            String curMap = fwdMapField == null ? null : fwdMapField.getText().toString();
            refreshForwardSummary(curDid, curMap);
        });

        refreshMappingSections();
    }

    /**
     * v382：HA 映射卡片（原来在主页长按菜单里，现在搬到转发卡片下面）。
     * 顶部开关控制 hook 是否生效；打开时下面才出现「HA 映射设置」按钮，
     * 点开只编辑 haMap 这一个配置项。和真设备转发互斥。
     */
    private void setupHaCard() {
        LinearLayout box = b.haContainer;
        box.removeAllViews();

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = new TextView(this);
        title.setText("HA 映射（Home Assistant）");
        title.setTextSize(15f);
        title.setTextColor(getColor(R.color.ink));
        title.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        head.addView(title);
        haSwitch = new androidx.appcompat.widget.SwitchCompat(this);
        head.addView(haSwitch);
        box.addView(head);

        haBody = new LinearLayout(this);
        haBody.setOrientation(LinearLayout.VERTICAL);
        box.addView(haBody);

        TextView intro = new TextView(this);
        intro.setText("把模拟设备和 Home Assistant 实体双向映射：HA 改了会回写米家，"
                + "米家操作也会下发到 HA。和真设备转发互斥，只能开一个。");
        intro.setTextSize(12f);
        intro.setTextColor(getColor(R.color.ink_muted));
        intro.setPadding(0, dp(2), 0, dp(6));
        haBody.addView(intro);

        haMapSummary = new TextView(this);
        haMapSummary.setTextSize(12f);
        haMapSummary.setTextColor(getColor(R.color.ink_muted));
        haMapSummary.setPadding(0, 0, 0, dp(6));
        haBody.addView(haMapSummary);

        Button settings = pillButton("HA 映射设置");
        settings.setOnClickListener(v -> showHaMapDialog());
        haBody.addView(settings, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(44)));

        filling = true;
        haSwitch.setChecked(HaBridge.isDeviceSwitchOn(dev));
        filling = false;
        haSwitch.setOnCheckedChangeListener((v, checked) -> {
            if (filling) return;
            if (checked) {
                // 互斥：转发让位（UI 和存储一起关）
                ForwardBridge.setOn(dev, false);
                if (fwdSwitch != null) {
                    filling = true;
                    fwdSwitch.setChecked(false);
                    filling = false;
                }
            }
            HaBridge.setDeviceSwitch(dev, checked);
            refreshMappingSections();
        });

        refreshMappingSections();
    }

    /** 按两个开关的当前值刷新：正文显隐、动作映射框显隐、HA 摘要。*/
    private void refreshMappingSections() {
        SimConfig curCfg = UiBackend.config();
        boolean bindingOn = curCfg != null && curCfg.realDeviceBinding;
        boolean fwdOn = bindingOn && fwdSwitch != null && fwdSwitch.isChecked() && ForwardBridge.isOn(dev);
        boolean haOn = haSwitch != null && haSwitch.isChecked() && HaBridge.isDeviceSwitchOn(dev);

        if (fwdBody != null) fwdBody.setVisibility(fwdOn ? View.VISIBLE : View.GONE);
        b.fwdMapContainer.setVisibility(fwdOn && fwdMapField != null ? View.VISIBLE : View.GONE);
        if (haBody != null) haBody.setVisibility(haOn ? View.VISIBLE : View.GONE);

        if (haOn) prefetchHaEntities();
        if (haMapSummary != null) {
            String raw = HaBridge.haMapOf(dev);
            int n = 0;
            if (!raw.trim().isEmpty()) {
                try { n = new JSONArray(raw).length(); } catch (Throwable ignored) { }
            }
            if (n == 0) {
                haMapSummary.setText("还没有映射：点下面按钮填 haMap（Home Assistant 实体和属性的对应表）。");
            } else {
                haMapSummary.setText("已配置 " + n + " 条映射；打开开关并保存后生效。");
            }
        }
    }

    /**
     * v382：HA 映射配置弹窗 —— 按用户要求只保留第一个配置项 haMap，
     * 其余单映射字段（haEntityId/haProp/haOn/haOff/…）不再展示。
     * 文本直接写回 dev.extra，页面点「保存」时才落盘。
     *
     * <p>v436：排版跟编辑页统一 —— 说明放进淡玻璃卡片，JSON 用等宽字 + 玻璃输入底，
     * 弹窗打开时不抢焦点、不弹键盘（原来 JSON 一露出来就被键盘顶掉大半屏）。
     */
    private void showHaMapDialog() {
        // 弹窗里三个按钮都要这份实体清单，进来的瞬间先在后台拉好
        prefetchHaEntities();
        final LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setPadding(dp(18), dp(8), dp(18), dp(4));
        // 容器先抢焦点：EditText 就不会在弹窗一打开时自动获焦、把键盘弹起来
        wrap.setFocusable(true);
        wrap.setFocusableInTouchMode(true);

        wrap.addView(helpCard("haMap 是 JSON 数组，每项一条映射。常用字段："
                + "prop（米家属性 siid:piid）、entity（HA 实体 id）、attr（读哪个属性，默认 state）、"
                + "on / off（开关服务）、numService / numAttr（数值下发）、"
                + "actionService / actionPayload（动作）。"), new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // v433：实体优先的反向映射 —— 先选 HA 实体，再按 MIoT-Spec-V2 把它的
        // 能力（亮度/色温/模式/温区…）对到这台米家设备的属性上，勾选后写入 haMap。
        Button pick = pillButton("从 HA 选实体（自动反向映射米家属性）");
        LinearLayout.LayoutParams pickLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(42));
        pickLp.topMargin = dp(10);
        pickLp.bottomMargin = dp(10);
        wrap.addView(pick, pickLp);

        // v462：一台设备一次配完 —— 按 spec 把电源/模式/档位/净化/传感器一次扫成整套 haMap
        Button auto = pillButton("整机自动识别（一台设备一次配完）");
        LinearLayout.LayoutParams autoLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(42));
        autoLp.bottomMargin = dp(10);
        wrap.addView(auto, autoLp);

        // v515：配置写好以后想改某一档（米家 3 档 ↔ HA 4 档）或某个换算倍数时，
        // 以前只能整段删掉重配；这里按现有 haMap 摊开成同一个确认弹窗，逐条改。
        Button edit = pillButton("编辑当前配置（逐条调整现有 haMap）");
        LinearLayout.LayoutParams editLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(42));
        editLp.bottomMargin = dp(10);
        wrap.addView(edit, editLp);

        TextView label = new TextView(this);
        label.setText("映射内容（可直接编辑）");
        label.setTextSize(11f);
        label.setTextColor(getColor(R.color.ink_muted));
        label.setPadding(dp(4), 0, 0, dp(4));
        wrap.addView(label);

        final EditText field = new EditText(this);
        field.setTextSize(11.5f);
        field.setTypeface(android.graphics.Typeface.MONOSPACE);
        field.setMinLines(6);
        field.setMaxLines(12);   // 再长就在框内滚动，弹窗本身不跟着长到屏幕外
        field.setGravity(Gravity.TOP | Gravity.START);
        field.setInputType(android.text.InputType.TYPE_CLASS_TEXT
                | android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        field.setBackgroundResource(R.drawable.bg_glass_input);
        field.setPadding(dp(12), dp(10), dp(12), dp(10));
        field.setTextColor(getColor(R.color.ink));
        field.setHintTextColor(getColor(R.color.ink_muted));
        field.setText(HaBridge.haMapOf(dev));
        field.setHint("[{\"prop\":\"2:1\",\"entity\":\"light.xxx\"}]");
        wrap.addView(field, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        pick.setOnClickListener(v -> startEntityPicker(field));
        auto.setOnClickListener(v -> startAutoMap(field));
        edit.setOnClickListener(v -> startEditCurrentMap(field));

        ScrollView sv = new ScrollView(this);
        sv.addView(wrap);

        final AlertDialog dlg = new AlertDialog.Builder(this)
                .setTitle("HA 映射设置（haMap）")
                .setView(sv)
                .setPositiveButton("保存", null)     // 点下去先别关，校验通过才算数
                .setNeutralButton("清空映射", null)
                .setNegativeButton("取消", null)
                .create();
        haMapDialog = dlg;
        haMapAfterWrite = () -> {
            if (haMapDialog != null && haMapDialog.isShowing()) haMapDialog.dismiss();
            haMapDialog = null;
            haMapAfterWrite = null;
        };
        dlg.setOnDismissListener(x -> haMapDialog = null);
        dlg.setOnShowListener(x -> {
            // 焦点留给容器 + 软键盘初始隐藏：JSON 一打开就能整段看见
            field.clearFocus();
            wrap.requestFocus();
            if (dlg.getWindow() != null) {
                dlg.getWindow().setSoftInputMode(
                        android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
            }
            dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
                String text = field.getText().toString().trim();
                if (!text.isEmpty()) {
                    try {
                        new JSONArray(text);
                    } catch (Throwable t) {
                        toast("haMap 不是合法的 JSON 数组，先别保存");
                        return;      // 不关弹窗，就地改
                    }
                }
                HaBridge.setHaMap(dev, text);
                refreshMappingSections();
                toast(text.isEmpty() ? "已清空 HA 映射（保存页面后生效）"
                        : "HA 映射已写入（保存页面后生效）");
                dlg.dismiss();
            });
            dlg.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v -> {
                HaBridge.setHaMap(dev, "");
                refreshMappingSections();
                dlg.dismiss();
            });
        });
        dlg.show();
    }

    /* ---------- HA 实体选择器：实体 → 米家属性反向映射 ---------- */

    /**
     * 流程入口：
     * <ol>
     *   <li>先确认「更多 tab → HA 连接设置」里地址/令牌已配、桥接已启用，没配就提示去配；</li>
     *   <li>用那份配置直连本地 HA 拉 /api/states，失败弹「检查配置 + 重试」；</li>
     *   <li>实体优先：选一条 HA 实体，再按它的 attributes 生成候选米家属性映射；</li>
     *   <li>勾选后合并进 haMap 文本，点弹窗「保存」才落盘。</li>
     * </ol>
     */
    /** v462：整机自动识别 —— 一次拉全部实体，按 spec 把整台设备的属性配成一整套 haMap。*/
    private void startAutoMap(final EditText field) {
        MiotSpec spec = SpecRepository.forModel(this, dev.model);
        if (spec == null) {
            toast("这台设备还没有规格，先去型号库补全 " + dev.model + " 的 spec");
            return;
        }
        SimConfig cfg = UiBackend.config();
        String url = cfg == null || cfg.haBaseUrl == null ? "" : cfg.haBaseUrl.trim();
        String token = cfg == null || cfg.haToken == null ? "" : cfg.haToken.trim();
        if (url.isEmpty() || token.isEmpty() || !cfg.haEnabled) {
            toast("先在 底部「更多」tab → HA 连接设置 里填好地址、令牌，并打开 HA 桥接");
            return;
        }
        Toasts.show(this, "正在读取 HA 实体并自动匹配…");
        HaBridge.fetchEntities(url, token, (list, error) -> {
            if (isFinishing()) return;
            if (error != null) {
                showHaFetchError(field, spec, url, token, error);
                return;
            }
            // v519：500 个实体 × 几十个属性要在主线程跑两百毫秒，按钮点下去会「卡一下」才弹窗。
            // 打分挪到后台，算完再回主线程写 JSON / 弹摘要。
            final java.util.List<HaEntity> entities = list;
            MAP_POOL.execute(() -> {
                HaAutoMapper.DevicePlan computed;
                try {
                    computed = HaAutoMapper.proposeDevice(spec, entities);
                } catch (Throwable t) {
                    computed = null;
                }
                final HaAutoMapper.DevicePlan plan = computed;
                runOnUiThread(() -> showAutoMapResult(field, plan));
            });
        });
    }

    /** 后台算映射用的单线程池，避免和主线程抢（识别一次几百毫秒）。*/
    private static final java.util.concurrent.ExecutorService MAP_POOL =
            java.util.concurrent.Executors.newSingleThreadExecutor();

    /** 把 HA 实体清单提前塞进缓存：用户点「整机识别 / 选实体 / 编辑配置」时直接命中。*/
    private void prefetchHaEntities() {
        SimConfig cfg = UiBackend.config();
        if (cfg == null || !cfg.haEnabled) return;
        String url = cfg.haBaseUrl == null ? "" : cfg.haBaseUrl.trim();
        String token = cfg.haToken == null ? "" : cfg.haToken.trim();
        if (url.isEmpty() || token.isEmpty()) return;
        HaBridge.prefetchEntities(url, token);
    }

    /** 整机识别结果：合并进现有 haMap，弹「生成了几条 / 哪些没认出来」。*/
    private void showAutoMapResult(final EditText field, final HaAutoMapper.DevicePlan plan) {
        if (isFinishing() || plan == null) {
            if (plan == null) toast("自动识别出错，换用「从 HA 选实体」逐条配");
            return;
        }
        if (plan.count == 0) {
            String tip = "没匹配上任何实体，先确认 HA 里这台设备的实体名带型号关键词";
            if (!plan.notes.isEmpty()) tip += "\n\n没认出的属性：\n· " + plan.notes.get(0);
            toast(tip);
            return;
        }
        // v510：整机识别改成合并 —— 以前直接 setText 会把手工调好的规则整段冲掉
        HaAutoMapper.MergeResult mr = HaAutoMapper.mergeJson(field.getText().toString(), plan.json);
        field.setText(mr.json);
        field.clearFocus();
        StringBuilder sb = new StringBuilder("已自动生成 " + plan.count + " 条映射");
        if (mr.kept > 0) {
            sb.append("，保留原有 ").append(mr.kept).append(" 条手工规则（同名属性以本次为准）");
        }
        sb.append("，核对后点保存");
        if (!plan.notes.isEmpty()) {
            sb.append("\n\n没认出的属性（可手动补）：\n");
            for (String n : plan.notes) sb.append("· ").append(n).append('\n');
        }
        new AlertDialog.Builder(this)
                .setTitle("整机自动识别")
                .setMessage(sb.toString().trim())
                .setPositiveButton("知道了", null)
                .show();
    }

    /** v515：不重新识别，直接把现有 haMap 展开成确认弹窗，用来改档位 / 换算倍数。*/
    private void startEditCurrentMap(final EditText field) {
        MiotSpec spec = SpecRepository.forModel(this, dev.model);
        if (spec == null) {
            toast("这台设备还没有规格，先去型号库补全 " + dev.model + " 的 spec");
            return;
        }
        SimConfig cfg = UiBackend.config();
        String url = cfg == null || cfg.haBaseUrl == null ? "" : cfg.haBaseUrl.trim();
        String token = cfg == null || cfg.haToken == null ? "" : cfg.haToken.trim();
        if (url.isEmpty() || token.isEmpty() || !cfg.haEnabled) {
            new AlertDialog.Builder(this)
                    .setTitle("还没连上 Home Assistant")
                    .setMessage("编辑现有映射要先从 HA 读回这些实体（档位候选、单位都取自实体属性）。"
                            + "\n\n打开底部「更多」tab → HA 连接设置，填好地址和长期访问令牌，"
                            + "并打开「启用 HA 桥接」，保存后回来再试。")
                    .setPositiveButton("知道了", null)
                    .show();
            return;
        }
        String text = field.getText() == null ? "" : field.getText().toString().trim();
        if (text.isEmpty() || "[]".equals(text)) {
            toast("当前还没有映射，先用上面两个按钮配一份");
            return;
        }
        fetchHaEntitiesForEdit(field, spec, url, token, true);
    }

    private void fetchHaEntitiesForEdit(final EditText field, final MiotSpec spec,
                                       final String url, final String token, final boolean firstTry) {
        Toasts.show(this, firstTry ? "正在读取 HA 实体…" : "正在重试…");
        HaBridge.fetchEntities(url, token, (list, error) -> {
            if (isFinishing()) return;
            if (error != null) {
                new AlertDialog.Builder(this)
                        .setTitle("读取 HA 实体失败")
                        .setMessage(error + "\n\n编辑现有映射要先读回实体清单，"
                                + "连不上就展不开档位候选。")
                        .setPositiveButton("重试", (d, w) -> fetchHaEntitiesForEdit(field, spec, url, token, false))
                        .setNegativeButton("取消", null)
                        .show();
                return;
            }
            showCurrentMapDialog(field, spec, list);
        });
    }

    private void showCurrentMapDialog(final EditText field, final MiotSpec spec,
                                      final List<HaEntity> all) {
        HaAutoMapper.DevicePlan plan = HaAutoMapper.planFromHaMap(field.getText().toString(), spec, all);
        if (plan.items.isEmpty()) {
            toast(plan.notes.isEmpty() ? "当前 haMap 里没有能展开的条目" : plan.notes.get(0));
            return;
        }
        StringBuilder head = new StringBuilder("当前已配置 " + plan.count + " 条");
        if (!plan.notes.isEmpty()) {
            head.append("　（").append(plan.notes.get(0)).append("）");
        }
        head.append("\n改完点「写入 haMap」，只覆盖这些同名属性，其它条目原样保留");
        showProposalList(field, spec, plan.items, head.toString(), all, "编辑当前配置");
    }

    private void startEntityPicker(final EditText field) {
        MiotSpec spec = SpecRepository.forModel(this, dev.model);
        if (spec == null) {
            toast("这台设备还没有规格，先去型号库补全 " + dev.model + " 的 spec");
            return;
        }
        SimConfig cfg = UiBackend.config();
        String url = cfg == null || cfg.haBaseUrl == null ? "" : cfg.haBaseUrl.trim();
        String token = cfg == null || cfg.haToken == null ? "" : cfg.haToken.trim();
        if (url.isEmpty() || token.isEmpty()) {
            new AlertDialog.Builder(this)
                    .setTitle("还没配置 HA 连接")
                    .setMessage("从 HA 选实体需要先连上你的 Home Assistant。\n\n"
                            + "打开底部「更多」tab → HA 连接设置，填好 HA 地址"
                            + "（例如 http://192.168.1.10:8123）和长期访问令牌，保存后回来再试。")
                    .setPositiveButton("知道了", null)
                    .show();
            return;
        }
        if (!cfg.haEnabled) {
            new AlertDialog.Builder(this)
                    .setTitle("HA 桥接未启用")
                    .setMessage("地址和令牌已经有了，但 HA 桥接总开关还关着。\n\n"
                            + "打开底部「更多」tab → HA 连接设置，打开「启用 HA 桥接」并保存，"
                            + "再回来选实体。")
                    .setPositiveButton("知道了", null)
                    .show();
            return;
        }
        fetchHaEntities(field, spec, url, token, true);
    }

    private void fetchHaEntities(final EditText field, final MiotSpec spec,
                                 final String url, final String token, final boolean firstTry) {
        Toasts.show(this, firstTry ? "正在读取 HA 实体…" : "正在重试…");
        HaBridge.fetchEntities(url, token, (list, error) -> {
            if (isFinishing()) return;
            if (error != null) {
                showHaFetchError(field, spec, url, token, error);
                return;
            }
            if (list.isEmpty()) {
                toast("HA 已经连上，但里面没有任何实体");
                return;
            }
            showEntityPicker(field, spec, list, url, token);
        });
    }

    /** 访问失败：把错误原文 + 该检查哪几项一起摊开，给「重试」入口。*/
    private void showHaFetchError(final EditText field, final MiotSpec spec,
                                  final String url, final String token, String error) {
        new AlertDialog.Builder(this)
                .setTitle("读取 HA 实体失败")
                .setMessage(error + "\n\n请检查：\n"
                        + "· 手机和 HA 主机在同一局域网（HA 地址 " + url + "）\n"
                        + "· 底部「更多」tab → HA 连接设置 里的地址和端口（默认 8123）\n"
                        + "· 长期访问令牌是否被删除或过期\n"
                        + "· HA 服务本身是否在运行")
                .setPositiveButton("重试", (d, w) -> fetchHaEntities(field, spec, url, token, false))
                .setNegativeButton("取消", null)
                .show();
    }

    /** ② 选 HA 实体：分组胶囊 + 搜索 + 可选辅助实体；控件一律走模块的玻璃皮肤。 */
    private void showEntityPicker(final EditText field, final MiotSpec spec,
                                  final List<HaEntity> all, final String url, final String token) {
        // 实体一多（2000+），三处开销最贵：排序里反复拼字符串、每次键入全表重算搜索串、
        // 切分组时全表扫。这里分别用「缓存」「防抖」「预分桶」压掉。
        final Map<String, Integer> recentIdx = recentIndex();
        final List<HaEntity> sorted = new ArrayList<HaEntity>(all);
        java.util.Collections.sort(sorted, (a, b) -> {
            int ra = rankOf(recentIdx, a.id);
            int rb = rankOf(recentIdx, b.id);
            if (ra != rb) return ra - rb;            // 最近用过的置顶
            int ua = a.isUnavailable() ? 1 : 0;
            int ub = b.isUnavailable() ? 1 : 0;
            if (ua != ub) return ua - ub;            // 掉线的沉底
            int g = a.groupKey().compareTo(b.groupKey());
            return g != 0 ? g : a.displayName().compareToIgnoreCase(b.displayName());
        });
        final Map<String, List<HaEntity>> byGroup = new java.util.HashMap<String, List<HaEntity>>();
        int usable = 0;
        for (HaEntity e : sorted) {
            if (!e.hiddenByDefault()) usable++;
            String k = e.groupKey();
            List<HaEntity> bucket = byGroup.get(k);
            if (bucket == null) {
                bucket = new ArrayList<HaEntity>();
                byGroup.put(k, bucket);
            }
            bucket.add(e);
        }
        final int usableCount = usable;
        final List<HaEntity> shown = new ArrayList<HaEntity>();

        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setPadding(dp(16), dp(8), dp(16), dp(2));

        // 搜索框：和编辑页每个输入格用同一张玻璃胶囊底，不再是系统带下划线的方框
        final EditText search = new EditText(this);
        search.setSingleLine(true);
        search.setTextSize(13f);
        search.setTextColor(getColor(R.color.ink));
        search.setHintTextColor(getColor(R.color.ink_muted));
        search.setHint("搜名称或 entity_id，例如 客厅 / light.");
        search.setBackgroundResource(R.drawable.bg_glass_pill_input);
        search.setPadding(dp(14), dp(8), dp(14), dp(8));
        wrap.addView(search, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(44)));

        // 分组：横向可滑的胶囊条。原来是系统 Spinner，展开是一大片湖蓝方块，
        // 压在浅色玻璃弹窗上像块补丁；胶囊条跟首页筛选、语音页同一套皮肤。
        // 「推荐」排第一并默认选中：从 spec 反推这台米家设备能用上的 domain，
        // 2000+ 条先压成几十条，找不到再切到「全部」。
        final java.util.Set<String> recDomains = HaAutoMapper.candidateDomains(spec);
        final String[] groups = {"推荐", "全部", "最近", "灯", "空调", "开关插座", "风扇", "窗帘", "传感器", "媒体", "其他"};
        final int[] selGroup = {0};
        final boolean[] aux = {false};
        final List<TextView> chips = new ArrayList<TextView>();
        final Runnable[] refillRef = new Runnable[1];

        LinearLayout strip = new LinearLayout(this);
        strip.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < groups.length; i++) {
            final int idx = i;
            TextView c = chipView(groups[i]);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, dp(32));
            lp.rightMargin = dp(6);
            strip.addView(c, lp);
            chips.add(c);
            c.setOnClickListener(v -> {
                selGroup[0] = idx;
                syncChips(chips, selGroup[0]);
                if (refillRef[0] != null) refillRef[0].run();
            });
        }
        // 辅助实体是「开关」不是单选，所以单独一颗、不参与 syncChips（可以让它和分组同时亮）
        TextView auxChip = chipView("＋辅助实体");
        LinearLayout.LayoutParams auxLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(32));
        auxLp.rightMargin = dp(6);
        strip.addView(auxChip, auxLp);
        auxChip.setOnClickListener(v -> {
            aux[0] = !aux[0];
            styleChip(auxChip, aux[0]);
            if (refillRef[0] != null) refillRef[0].run();
        });
        syncChips(chips, selGroup[0]);

        android.widget.HorizontalScrollView hs = new android.widget.HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        hs.addView(strip);
        LinearLayout.LayoutParams hsLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(38));
        hsLp.topMargin = dp(8);
        wrap.addView(hs, hsLp);


        final EntityRowAdapter ad = new EntityRowAdapter();
        android.widget.ListView lv = new android.widget.ListView(this);
        lv.setAdapter(ad);
        lv.setDivider(null);
        lv.setDividerHeight(0);
        lv.setBackgroundResource(R.drawable.bg_glass_input);
        lv.setClipToPadding(false);
        lv.setPadding(dp(4), dp(4), dp(4), dp(4));
        LinearLayout.LayoutParams lvLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(300));
        lvLp.topMargin = dp(6);
        wrap.addView(lv, lvLp);

        // 多选批量映射：长按勾一条进入多选态，底部出操作条；一次把多个实体写成一份 haMap
        final LinearLayout batchBar = new LinearLayout(this);
        batchBar.setOrientation(LinearLayout.HORIZONTAL);
        batchBar.setGravity(Gravity.CENTER_VERTICAL);
        batchBar.setVisibility(View.GONE);
        final TextView batchText = new TextView(this);
        batchText.setTextSize(12f);
        batchText.setTextColor(getColor(R.color.ink));
        batchText.setLayoutParams(new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        batchBar.addView(batchText);
        // v449：取消多选 / 批量映射不是两颗各自为政的按钮，而是一颗胶囊里的左右两段 ——
        // 外层描边把两段框成整体，左段透明走水波、右段绿色实心，等宽等高、中间不留缝。
        // 这样「退出多选」和「执行批量」在视觉上是同一个控件上的两个分区，逻辑相近但不是同一个动作。
        LinearLayout batchAction = new LinearLayout(this);
        batchAction.setOrientation(LinearLayout.HORIZONTAL);
        // 外壳改用更实的底 + 更硬的描边：这层浅玻璃上，半透白胶囊的轮廓根本看不出来
        batchAction.setBackgroundResource(R.drawable.bg_seg_group);
        batchAction.setElevation(dp(2));
        batchAction.setPadding(dp(2), dp(2), dp(2), dp(2));
        TextView batchClear = new TextView(this);
        batchClear.setText("取消多选");
        batchClear.setTextSize(12f);
        batchClear.setTextColor(getColor(R.color.ink_muted));
        batchClear.setGravity(Gravity.CENTER);
        batchClear.setBackgroundResource(R.drawable.bg_pill_ripple);
        LinearLayout.LayoutParams clearLp = new LinearLayout.LayoutParams(0, dp(30), 1f);
        batchAction.addView(batchClear, clearLp);
        TextView batchGo = new TextView(this);
        batchGo.setText("批量映射");
        batchGo.setTextSize(12f);
        batchGo.setTextColor(0xFFFFFFFF);
        batchGo.setGravity(Gravity.CENTER);
        batchGo.setBackgroundResource(R.drawable.bg_seg_action);
        LinearLayout.LayoutParams goLp = new LinearLayout.LayoutParams(0, dp(30), 1f);
        batchAction.addView(batchGo, goLp);
        LinearLayout.LayoutParams actLp = new LinearLayout.LayoutParams(
                dp(196), ViewGroup.LayoutParams.WRAP_CONTENT);
        actLp.leftMargin = dp(6);
        batchBar.addView(batchAction, actLp);
        LinearLayout.LayoutParams barLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        barLp.topMargin = dp(2);
        wrap.addView(batchBar, barLp);

        final Runnable batchUpd = () -> {
            int n = ad.selected.size();
            batchBar.setVisibility(n == 0 ? View.GONE : View.VISIBLE);
            if (n > 0) batchText.setText("已选 " + n + " 条");
        };
        batchClear.setOnClickListener(v -> {
            ad.selected.clear();
            ad.notifyDataSetChanged();
            batchUpd.run();
        });

        final TextView count = new TextView(this);
        count.setTextSize(11f);
        count.setTextColor(getColor(R.color.ink_muted));
        count.setPadding(dp(4), dp(6), 0, 0);
        wrap.addView(count);

        final AlertDialog dlg = new AlertDialog.Builder(this)
                .setTitle("② 选 HA 实体（共 " + sorted.size() + " 条）")
                .setView(wrap)
                .setNegativeButton("取消", null)
                .create();

        final Runnable refill = new Runnable() {
            @Override
            public void run() {
                String q = search.getText().toString().trim();
                fillEntityList(ad, shown, sorted, byGroup, recentIdx, recDomains,
                        q, groups[Math.max(0, selGroup[0])], aux[0]);
                String more = shown.size() >= usableCount ? "" : "（已按分组/搜索收窄）";
                count.setText("当前 " + shown.size() + " 条 / 可选 " + usableCount + " 条" + more
                        + "；点一条进入属性映射确认");
                batchUpd.run();
            }
        };
        refillRef[0] = refill;
        refill.run();

        // 2000+ 实体时每敲一个字就全表过滤一次会卡输入框；停手 180ms 再算
        final Handler debounce = new Handler(Looper.getMainLooper());
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s1, int a, int b, int c) { }
            @Override public void onTextChanged(CharSequence s1, int a, int b, int c) { }
            @Override public void afterTextChanged(Editable e) {
                debounce.removeCallbacks(refill);
                debounce.postDelayed(refill, 180);
            }
        });
        lv.setOnItemClickListener((parent, view, position, id) -> {
            if (position < 0 || position >= shown.size()) return;
            HaEntity hit = shown.get(position);
            if (!ad.selected.isEmpty()) {         // 已在多选态：单击即勾选
                togglePick(ad, hit, batchUpd);
                return;
            }
            rememberRecent(hit.id);
            showProposalDialog(field, spec, hit, all);
            dlg.dismiss();
        });
        lv.setOnItemLongClickListener((parent, view, position, id) -> {
            if (position < 0 || position >= shown.size()) return true;
            togglePick(ad, shown.get(position), batchUpd);
            return true;
        });
        batchGo.setOnClickListener(v -> {
            List<HaEntity> picked = new ArrayList<HaEntity>();
            for (HaEntity e : shown) {
                if (ad.selected.contains(e.id)) picked.add(e);
            }
            if (picked.isEmpty()) {
                toast("先长按勾选要映射的实体");
                return;
            }
            applyBatchMap(field, spec, picked, dlg);
        });
        dlg.setOnShowListener(x -> {
            if (dlg.getWindow() != null) {
                dlg.getWindow().setSoftInputMode(
                        android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
            }
        });
        dlg.setOnDismissListener(x -> debounce.removeCallbacksAndMessages(null));

        dlg.show();
    }

    /**
     * 过滤 + 填充列表；shown 与 adapter.items 顺序一一对应。
     *
     * <p>v444：不再硬截 300 条 —— 那会让「搜客厅」只搜到前 300 条里的客厅，用户以为没有。
     * ListView 本身只画可见行，2000 个引用放进来不占什么内存，反而搜索更准。
     */
    private void fillEntityList(EntityRowAdapter ad, List<HaEntity> shown,
                                List<HaEntity> all, Map<String, List<HaEntity>> byGroup,
                                Map<String, Integer> recentIdx,
                                java.util.Set<String> recDomains,
                                String query, String group,
                                boolean showAux) {
        String q = query == null ? "" : query.trim().toLowerCase(java.util.Locale.ROOT);
        ad.items.clear();
        shown.clear();
        List<HaEntity> pool;
        if ("推荐".equals(group)) {
            if (recDomains == null || recDomains.isEmpty()) {
                pool = all;      // spec 里推不出能力就别收窄，等于「全部」
            } else {
                pool = new ArrayList<HaEntity>();
                for (HaEntity e : all) {
                    if (recDomains.contains(e.domain)) pool.add(e);
                }
            }
        } else if ("最近".equals(group)) {
            pool = new ArrayList<HaEntity>();
            for (HaEntity e : all) {
                if (rankOf(recentIdx, e.id) != Integer.MAX_VALUE) pool.add(e);
            }
        } else if ("全部".equals(group)) {
            pool = all;
        } else {
            List<HaEntity> bucket = byGroup.get(group);
            pool = bucket == null ? new ArrayList<HaEntity>() : bucket;
        }
        for (HaEntity e : pool) {
            if (e.hiddenByDefault() && !showAux) continue;
            if (!q.isEmpty() && e.searchText().indexOf(q) < 0) continue;
            ad.items.add(e);
            shown.add(e);
        }
        ad.notifyDataSetChanged();
    }

    private static final String PREF_PICKER = "ha_picker";
    private static final String PREF_HA_RECENT = "ha_recent_entities";
    private static final int RECENT_MAX = 12;

    private static int rankOf(Map<String, Integer> recentIdx, String id) {
        Integer r = recentIdx == null ? null : recentIdx.get(id);
        return r == null ? Integer.MAX_VALUE : r;
    }

    /** 最近确认过的实体（最多 12 条），用来置顶和「最近」分组。*/
    private Map<String, Integer> recentIndex() {
        Map<String, Integer> m = new java.util.HashMap<String, Integer>();
        String[] ids = recentList();
        for (int i = 0; i < ids.length; i++) {
            if (!m.containsKey(ids[i])) m.put(ids[i], i);
        }
        return m;
    }

    private String[] recentList() {
        String raw = getSharedPreferences(PREF_PICKER, MODE_PRIVATE).getString(PREF_HA_RECENT, "");
        if (raw == null || raw.trim().isEmpty()) return new String[0];
        String[] parts = raw.split("\n");
        List<String> out = new ArrayList<String>();
        for (String p : parts) {
            String t = p == null ? "" : p.trim();
            if (!t.isEmpty()) out.add(t);
        }
        return out.toArray(new String[0]);
    }

    private void rememberRecent(String id) {
        if (id == null || id.trim().isEmpty()) return;
        String key = id.trim();
        List<String> ids = new ArrayList<String>();
        for (String s : recentList()) ids.add(s);
        ids.remove(key);
        ids.add(0, key);
        while (ids.size() > RECENT_MAX) ids.remove(ids.size() - 1);
        StringBuilder sb = new StringBuilder();
        for (String s : ids) {
            if (sb.length() > 0) sb.append('\n');
            sb.append(s);
        }
        getSharedPreferences(PREF_PICKER, MODE_PRIVATE).edit()
                .putString(PREF_HA_RECENT, sb.toString()).apply();
    }

    private void togglePick(EntityRowAdapter ad, HaEntity e, Runnable updater) {
        if (!ad.selected.remove(e.id)) ad.selected.add(e.id);
        ad.notifyDataSetChanged();
        if (updater != null) updater.run();
    }

    /**
     * 多选批量写入：只写「唯一确定」的映射（status=OK、且不需要另选来源实体），
     * 需要逐值确认 / 换实体的仍留给单条弹窗 —— 批量替用户拍板会写进错规则。
     *
     * <p>同一属性被多个实体都能覆盖时只取第一个，后面的计重复，避免后写的把前面的冲掉。
     */
    private void applyBatchMap(final EditText field, final MiotSpec spec,
                               final List<HaEntity> picked, final AlertDialog dlg) {
        List<HaAutoMapper.Proposal> chosen = new ArrayList<HaAutoMapper.Proposal>();
        java.util.Set<String> props = new java.util.HashSet<String>();
        int needChoice = 0;
        int unsupported = 0;
        int noMap = 0;
        int dup = 0;
        for (HaEntity e : picked) {
            List<HaAutoMapper.Proposal> ps = HaAutoMapper.propose(spec, e);
            if (ps.isEmpty()) {
                noMap++;
                continue;
            }
            for (HaAutoMapper.Proposal p : ps) {
                if (p.status == HaAutoMapper.Status.OK && !p.needsEntity) {
                    if (!props.add(p.prop)) {
                        dup++;
                        continue;
                    }
                    chosen.add(p);
                } else if (p.status == HaAutoMapper.Status.NEEDS_CHOICE || p.needsEntity) {
                    needChoice++;
                } else {
                    unsupported++;
                }
            }
        }
        if (chosen.isEmpty()) {
            toast("这 " + picked.size() + " 条实体里没有可直接写入的映射"
                    + (needChoice > 0 ? "（" + needChoice + " 条待确认，请点单条处理）" : "")
                    + (noMap > 0 ? "（" + noMap + " 条对不上米家属性）" : ""));
            return;
        }
        try {
            String merged = HaAutoMapper.merge(field.getText().toString(), chosen, props);
            field.setText(merged);
            HaBridge.setHaMap(dev, merged);
            refreshMappingSections();
            for (HaEntity e : picked) rememberRecent(e.id);
            toast("已批量写入 " + chosen.size() + " 条映射（来自 " + picked.size() + " 个实体）"
                    + (needChoice > 0 ? "，跳过 " + needChoice + " 条待确认" : "")
                    + (dup > 0 ? "，" + dup + " 条被前面的实体覆盖" : "")
                    + (noMap > 0 ? "，" + noMap + " 条对不上" : "")
                    + "；点右上「保存」生效");
            dlg.dismiss();
            Runnable after = haMapAfterWrite;
            haMapAfterWrite = null;
            if (after != null) after.run();
        } catch (Throwable t) {
            toast("批量生成 haMap 失败：" + t.getMessage());
        }
    }

    /** ③ 按实体能力生成候选映射；对不上的枚举在弹窗里逐值确认后写回 haMap。*/
    private void showProposalDialog(final EditText field, final MiotSpec spec,
                                    final HaEntity entity, final List<HaEntity> allEntities) {
        final List<HaAutoMapper.Proposal> proposals = HaAutoMapper.propose(spec, entity);
        String head = entity.id + "　[" + entity.state + "]"
                + (entity.capabilitySummary().isEmpty() ? "" : "\n" + entity.capabilitySummary());
        if (proposals.isEmpty()) {
            new AlertDialog.Builder(this)
                    .setTitle("对不上米家属性")
                    .setMessage(head + "\n\n这个实体的能力（domain=" + entity.domain
                            + "）和当前型号的 MIoT spec 没有可自动对应的属性。\n"
                            + "可以换个实体，或手工在 haMap 里写规则。")
                    .setPositiveButton("知道了", null)
                    .show();
            return;
        }
        showProposalList(field, spec, proposals, head, allEntities, "③ 确认映射");
    }

    /**
     * v515：确认弹窗的统一入口 —— 自动识别的候选、批量勾选后的单条、以及
     * 「编辑当前配置」按现有 haMap 还原出的条目，都走这套界面。
     */
    private void showProposalList(final EditText field, final MiotSpec spec,
                                  final List<HaAutoMapper.Proposal> proposals, final String head,
                                  final List<HaEntity> allEntities, final String titleBase) {
        int needChoice = 0;
        int unsupported = 0;
        for (HaAutoMapper.Proposal p : proposals) {
            if (p.status == HaAutoMapper.Status.NEEDS_CHOICE) needChoice++;
            else if (p.status == HaAutoMapper.Status.UNSUPPORTED) unsupported++;
        }

        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setPadding(dp(16), dp(6), dp(16), dp(4));
        TextView headView = new TextView(this);
        headView.setText(head);
        headView.setTextSize(12f);
        headView.setTextColor(getColor(R.color.ink_muted));
        headView.setPadding(0, 0, 0, dp(6));
        wrap.addView(headView);

        TextView summary = new TextView(this);
        summary.setText("共 " + proposals.size() + " 条：已匹配 " + (proposals.size() - needChoice - unsupported)
                + " · 待确认 " + needChoice + " · 无法映射 " + unsupported);
        summary.setTextSize(12f);
        summary.setTextColor(getColor(R.color.ink));
        summary.setPadding(0, 0, 0, dp(6));
        wrap.addView(summary);

        final List<android.widget.CheckBox> boxes = new ArrayList<android.widget.CheckBox>();
        final List<HaAutoMapper.Proposal> boxed = new ArrayList<HaAutoMapper.Proposal>();
        final java.util.Map<HaAutoMapper.Proposal, List<android.widget.Spinner>> slotSpinners =
                new java.util.HashMap<HaAutoMapper.Proposal, List<android.widget.Spinner>>();
        final java.util.Map<android.widget.Spinner, List<String>> spinnerOptions =
                new java.util.HashMap<android.widget.Spinner, List<String>>();
        // v513：下拉里同时混着「本实体的模式值」和「改挂到别的开关/下拉」，两张表按位置对齐
        final java.util.Map<android.widget.Spinner, List<String>> spinnerRaw =
                new java.util.HashMap<android.widget.Spinner, List<String>>();
        final java.util.Map<HaAutoMapper.Proposal, EditText> scaleInputs =
                new java.util.IdentityHashMap<HaAutoMapper.Proposal, EditText>();
        final java.util.Map<android.widget.Spinner, List<String[]>> spinnerAlt =
                new java.util.HashMap<android.widget.Spinner, List<String[]>>();

        for (HaAutoMapper.Proposal p : proposals) {
            android.widget.CheckBox cb = new android.widget.CheckBox(this);
            tintCheck(cb);
            String suffix = p.readOnly ? "（只读同步）" : "";
            if (p.status == HaAutoMapper.Status.NEEDS_CHOICE) suffix += "（待确认）";
            if (p.status == HaAutoMapper.Status.UNSUPPORTED) suffix += "（无法映射）";
            cb.setText(p.title + "　" + p.prop + suffix);
            cb.setTextSize(13f);
            cb.setChecked(p.status == HaAutoMapper.Status.OK && p.supported);
            cb.setEnabled(p.supported && !p.needsEntity);
            wrap.addView(cb);
            boxes.add(cb);
            boxed.add(p);

            TextView detail = new TextView(this);
            detail.setText(p.previewLine() + (p.detail.isEmpty() ? "" : "\n" + p.detail));
            detail.setTextSize(11f);
            detail.setTextColor(getColor(R.color.ink_muted));
            detail.setPadding(dp(30), 0, 0, dp(2));
            wrap.addView(detail);

            // v516：数值/开关类映射也能换来源实体 —— 米家的甲醛、温度这些在 HA 里常常
            // 挂错地方（挂在 climate 属性上、或名字对不上），这里直接改挂到别的 sensor。
            if (p.slots.isEmpty() && p.caseMap.isEmpty()) {
                final TextView srcLine = new TextView(this);
                srcLine.setText("来源实体　" + p.entity
                        + (p.haUnit.isEmpty() ? "" : "（" + p.haUnit + "）"));
                srcLine.setTextSize(11f);
                srcLine.setTextColor(getColor(R.color.ink));
                srcLine.setPadding(dp(30), 0, 0, dp(2));
                wrap.addView(srcLine);
                Button repoint = pillButton("改挂实体…（换成别的 HA 实体 / 传感器）");
                LinearLayout.LayoutParams rpLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, dp(38));
                rpLp.leftMargin = dp(30);
                rpLp.bottomMargin = dp(4);
                wrap.addView(repoint, rpLp);
                repoint.setOnClickListener(v -> showRepointPicker(p, srcLine, scaleInputs, allEntities));
            }

            if (p.needsEntity) {
                final android.widget.CheckBox fcb = cb;
                final TextView src = new TextView(this);
                src.setText("来源实体：未选择");
                src.setTextSize(11f);
                src.setTextColor(getColor(R.color.ink));
                src.setPadding(dp(30), 0, 0, dp(2));
                wrap.addView(src);
                Button choose = pillButton("选择实体…");
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, dp(38));
                lp.leftMargin = dp(30);
                lp.bottomMargin = dp(4);
                wrap.addView(choose, lp);
                choose.setOnClickListener(v -> chooseSourceEntity(p, allEntities, fcb, src));
            }

            // v514：档位行改为始终可见。以前只有「待确认」的规则才给逐档下拉，
            // 自动配齐的档位（例如 0:1档,1:2档,2:3档）根本没有地方改成 4 档。
            if (!p.slots.isEmpty()) {
                final List<android.widget.Spinner> sps = new ArrayList<android.widget.Spinner>();
                for (HaAutoMapper.Slot s : p.slots) {
                    LinearLayout row = new LinearLayout(this);
                    row.setOrientation(LinearLayout.HORIZONTAL);
                    row.setGravity(Gravity.CENTER_VERTICAL);
                    row.setPadding(dp(30), 0, 0, dp(2));
                    TextView mi = new TextView(this);
                    mi.setText(s.mi + "　" + s.miLabel + (s.inferred ? "（推断）" : ""));
                    mi.setTextSize(12f);
                    mi.setLayoutParams(new LinearLayout.LayoutParams(0,
                            ViewGroup.LayoutParams.WRAP_CONTENT, 0.45f));
                    row.addView(mi);
                    // v513：本实体选项显示中文（自动（auto）），并把「改挂到别的开关/下拉」列进同一个下拉
                    List<String> shown = new ArrayList<String>();
                    List<String> raws = new ArrayList<String>();
                    List<String[]> alts = new ArrayList<String[]>();
                    shown.add("（忽略）");
                    raws.add("");
                    alts.add(null);
                    for (String hv : s.options) {
                        shown.add(HaAutoMapper.displayOf(hv));
                        raws.add(hv);
                        alts.add(null);
                    }
                    List<String[]> extras = HaAutoMapper.altTargetsFor(s.miLabel, allEntities);
                    for (String[] a : extras) {
                        shown.add("改挂 " + a[0]);
                        raws.add("");
                        alts.add(a);
                    }
                    android.widget.Spinner sp = new android.widget.Spinner(this);
                    styleSpinner(sp, shown);
                    int sel = 0;
                    for (int k = 1; k < raws.size(); k++) {
                        if (!raws.get(k).isEmpty() && raws.get(k).equals(s.ha)) {
                            sel = k;
                            break;
                        }
                        String[] a = alts.get(k);
                        if (a != null && a[1].equals(s.altEntity) && a[4].equals(s.altParams)) {
                            sel = k;
                        }
                    }
                    sp.setSelection(sel);
                    sp.setLayoutParams(new LinearLayout.LayoutParams(0,
                            ViewGroup.LayoutParams.WRAP_CONTENT, 0.55f));
                    row.addView(sp);
                    wrap.addView(row);
                    sps.add(sp);
                    spinnerOptions.put(sp, shown);
                    spinnerRaw.put(sp, raws);
                    spinnerAlt.put(sp, alts);
                }
                slotSpinners.put(p, sps);
            }
            // v514：只读数值（甲醛浓度这类）给一个换算系数输入框。
            // 米家值 = HA 值 ÷ 倍数；HA 用 µg/m³、米家按 mg/m³ 时填 1000，反了填 0.001。
            if (p.readOnly && p.slots.isEmpty() && p.on.isEmpty() && p.off.isEmpty()
                    && p.numService.isEmpty()) {
                LinearLayout srow = new LinearLayout(this);
                srow.setOrientation(LinearLayout.HORIZONTAL);
                srow.setGravity(Gravity.CENTER_VERTICAL);
                srow.setPadding(dp(30), dp(2), 0, dp(2));
                TextView tip = new TextView(this);
                tip.setTextSize(11f);
                String units = (p.haUnit.isEmpty() && p.miUnit.isEmpty()) ? ""
                        : "（HA " + (p.haUnit.isEmpty() ? "无单位" : p.haUnit)
                        + " → 米家 " + (p.miUnit.isEmpty() ? "无单位" : p.miUnit) + "）";
                tip.setText("换算 米家 = HA ÷" + units);
                tip.setLayoutParams(new LinearLayout.LayoutParams(0,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 0.6f));
                srow.addView(tip);
                EditText et = new EditText(this);
                et.setSingleLine(true);
                et.setInputType(android.text.InputType.TYPE_CLASS_NUMBER
                        | android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL);
                et.setText(String.valueOf(p.numScale));
                et.setTextSize(12f);
                et.setLayoutParams(new LinearLayout.LayoutParams(0,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 0.4f));
                srow.addView(et);
                wrap.addView(srow);
                scaleInputs.put(p, et);
            }
            if (!p.warning.isEmpty()) {
                TextView warn = new TextView(this);
                warn.setText("⚠ " + p.warning);
                warn.setTextSize(11f);
                warn.setTextColor(Ui.WARN_COLOR);
                warn.setPadding(dp(30), 0, 0, dp(4));
                wrap.addView(warn);
            }
        }

        ScrollView sv = new ScrollView(this);
        sv.addView(wrap);

        new AlertDialog.Builder(this)
                .setTitle(titleBase + (needChoice > 0
                        ? "（" + needChoice + " 条待确认）"
                        : "（" + proposals.size() + " 条）"))
                .setView(sv)
                .setPositiveButton("写入 haMap", (d, w) -> {
                    List<HaAutoMapper.Proposal> chosen = new ArrayList<HaAutoMapper.Proposal>();
                    // 勾了但生成不出来的（没选来源实体 / 枚举全忽略）：旧规则要一起删，
                    // 不然旧的错映射原地留着，用户以为没生效
                    java.util.Set<String> superseded = new java.util.HashSet<String>();
                    int skipped = 0;
                    int mergedSlots = 0;
                    for (int i = 0; i < boxes.size(); i++) {
                        if (!boxes.get(i).isChecked()) continue;
                        HaAutoMapper.Proposal p = boxed.get(i);
                        if (p.needsEntity) {   // 还没选来源实体，不能写
                            skipped++;
                            superseded.add(p.prop);
                            continue;
                        }
                        EditText scaleBox = scaleInputs.get(p);
                        if (scaleBox != null) {
                            try {
                                double sc = Double.parseDouble(scaleBox.getText().toString().trim());
                                if (sc > 0d) p.numScale = sc;
                            } catch (Throwable ignored) {
                                // 填坏了就保持原值，不拦保存
                            }
                        }
                        List<android.widget.Spinner> sps = slotSpinners.get(p);
                        if (sps != null && !sps.isEmpty()) {
                            for (int j = 0; j < sps.size() && j < p.slots.size(); j++) {
                                android.widget.Spinner sp = sps.get(j);
                                HaAutoMapper.Slot s = p.slots.get(j);
                                List<String> raws = spinnerRaw.get(sp);
                                List<String[]> alts = spinnerAlt.get(sp);
                                int pos = sp.getSelectedItemPosition();
                                if (raws == null || pos <= 0 || pos >= raws.size()) {
                                    s.ignored = true;
                                    s.ha = "";
                                    s.altEntity = "";
                                    s.altService = "";
                                    s.altOff = "";
                                    s.altParams = "";
                                } else if (alts != null && alts.get(pos) != null) {
                                    String[] a = alts.get(pos);
                                    s.ignored = false;
                                    s.ha = "";
                                    s.altEntity = a[1];
                                    s.altService = a[2];
                                    s.altOff = a[3];
                                    s.altParams = a[4];
                                } else {
                                    s.ignored = false;
                                    s.ha = raws.get(pos);
                                    s.altEntity = "";
                                    s.altService = "";
                                    s.altOff = "";
                                    s.altParams = "";
                                }
                            }
                            // v464：剔掉面板上不存在的档（如规格里写了但面板不显示的「Max 档」）后，
                            // 按剩下的档位重算百分比落点，避免两个米家档同一个百分比互相跳
                            if (p.round) {
                                int mergedCount = HaAutoMapper.refitPercent(p);
                                if (mergedCount > 0) mergedSlots += mergedCount;
                            }
                            // v513：有档改挂到别的实体就写成 caseMap；否则清掉旧 caseMap
                            String cm = p.caseMapOfSlots();
                            p.caseMap = cm;
                            if (!cm.isEmpty()) p.enumMap = "";
                            // 枚举全被忽略但又有下发服务：写出去会变成把数字塞进 hvac_mode
                            if (p.enumMapOfSlots().isEmpty() && p.caseMap.isEmpty()
                                    && (!p.numService.isEmpty() || !p.on.isEmpty())) {
                                skipped++;
                                superseded.add(p.prop);
                                continue;
                            }
                        }
                        chosen.add(p);
                    }
                    if (chosen.isEmpty()) {
                        toast(skipped > 0 ? "没有可写入的映射（" + skipped + " 条未确认）" : "没有勾选任何映射");
                        return;
                    }
                    try {
                        String merged = HaAutoMapper.merge(field.getText().toString(), chosen, superseded);
                        field.setText(merged);
                        // 生成完直接落到这台设备上，并关掉映射弹窗回编辑页：
                        // v437 之前只改了弹窗里的文本框，人还得再点弹窗「保存」、
                        // 再点页面「保存」，看上去既不结束也不回退。
                        HaBridge.setHaMap(dev, merged);
                        refreshMappingSections();
                        toast("已生成 " + chosen.size() + " 条映射并写入设备"
                                + (skipped > 0 ? "（跳过 " + skipped + " 条未确认）" : "")
                                + (mergedSlots > 0 ? "（其中 " + mergedSlots + " 档 HA 分不出，已并到相邻档）" : "")
                                + "，点右上「保存」生效");
                        Runnable after = haMapAfterWrite;
                        haMapAfterWrite = null;   // 只收尾一次
                        if (after != null) after.run();
                    } catch (Throwable t) {
                        toast("生成 haMap 失败：" + t.getMessage());
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    /**
     * v516 / v517：改挂来源实体。
     *
     * <p>只读数值（PM2.5、甲醛、温度、湿度）可以从任意 sensor/number 里另选一条，
     * 选完按新单位重算默认换算倍数；带下发服务的规则只在同域里换，服务名不会串。
     * v517：候选先按实体类型（传感器 / 数值 / 辅助数值）筛，再按键词搜 id 和名称。
     */
    private void showRepointPicker(final HaAutoMapper.Proposal p, final TextView srcLine,
                                   final java.util.Map<HaAutoMapper.Proposal, EditText> scaleInputs,
                                   final List<HaEntity> all) {
        final List<HaEntity> cands = HaAutoMapper.repointCandidates(p, all, 0);
        if (cands.isEmpty()) {
            toast(p.readOnly ? "HA 里没有可用的 sensor / number 实体可换"
                    : "HA 里没有同域的实体可换（开关只能换开关，下拉只能换下拉）");
            return;
        }

        final LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setPadding(dp(14), dp(6), dp(14), dp(2));

        final EditText search = new EditText(this);
        search.setSingleLine(true);
        search.setHint("搜实体 ID 或名称，例如 甲醛 / pm25 / hai_xin");
        search.setTextSize(12f);
        wrap.addView(search, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 类型筛选：只列候选里真出现的域，避免点了空页
        final List<String> domains = new ArrayList<String>();
        domains.add("");
        java.util.Set<String> seen = new java.util.LinkedHashSet<String>();
        for (HaEntity e : cands) seen.add(e.domain);
        for (String d : seen) domains.add(d);

        final String[] picked = new String[]{""};
        final List<Button> chips = new ArrayList<Button>();
        LinearLayout chipRow = new LinearLayout(this);
        chipRow.setOrientation(LinearLayout.HORIZONTAL);
        for (String d : domains) {
            Button chip = pillButton(domainLabel(d));
            chip.setTextSize(11f);
            chip.setMinHeight(dp(32));
            chip.setMinimumHeight(dp(32));
            chip.setPadding(dp(10), 0, dp(10), 0);
            chip.setLayoutParams(new LinearLayout.LayoutParams(0,
                    dp(36), 1f));
            chipRow.addView(chip);
            chips.add(chip);
        }
        wrap.addView(chipRow);

        final TextView count = new TextView(this);
        count.setTextSize(11f);
        count.setTextColor(getColor(R.color.ink_muted));
        count.setPadding(dp(2), dp(2), 0, dp(2));
        wrap.addView(count);

        final LinearLayout listBox = new LinearLayout(this);
        listBox.setOrientation(LinearLayout.VERTICAL);
        ScrollView listScroll = new ScrollView(this);
        listScroll.addView(listBox);
        wrap.addView(listScroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(340)));

        final AlertDialog[] holder = new AlertDialog[1];
        final Runnable[] render = new Runnable[1];
        render[0] = () -> {
            for (int i = 0; i < chips.size(); i++) {
                String d = domains.get(i);
                chips.get(i).setText((d.equals(picked[0]) ? "● " : "○ ") + domainLabel(d));
            }
            String q = search.getText() == null ? "" : search.getText().toString();
            int total = HaAutoMapper.filterRepoints(cands, picked[0], q, 0).size();
            List<HaEntity> shown = HaAutoMapper.filterRepoints(cands, picked[0], q, 60);
            count.setText(total == 0 ? "没有匹配的实体" :
                    "匹配 " + total + " 条" + (total > shown.size() ? "，先显示前 " + shown.size() + " 条（输入关键词缩小范围）" : ""));
            listBox.removeAllViews();
            for (HaEntity e : shown) {
                LinearLayout row = new LinearLayout(this);
                row.setOrientation(LinearLayout.VERTICAL);
                row.setPadding(dp(4), dp(6), dp(4), dp(6));
                TextView main = new TextView(this);
                String unit = e.attrs.optString("unit_of_measurement", "").trim();
                boolean cur = e.id.equalsIgnoreCase(p.entity);
                String attr = p.readOnly ? HaAutoMapper.numericAttrOf(e, p.miUnit) : "";
                String shownVal = e.state;
                if (!attr.isEmpty()) {
                    Object v = e.attrs.opt(attr);
                    shownVal = v == null ? e.state : String.valueOf(v);
                }
                main.setText((cur ? "✔ " : "") + e.name + "　" + shownVal
                        + (unit.isEmpty() ? "" : " " + unit));
                main.setTextSize(13f);
                main.setTextColor(getColor(R.color.ink));
                row.addView(main);
                TextView sub = new TextView(this);
                sub.setText(e.id + (attr.isEmpty() ? "" : "　读 attributes." + attr));
                sub.setTextSize(10.5f);
                sub.setTextColor(getColor(R.color.ink_muted));
                row.addView(sub);
                row.setOnClickListener(v -> {
                    applyRepoint(p, e, srcLine, scaleInputs);
                    if (holder[0] != null) holder[0].dismiss();
                });
                listBox.addView(row);
            }
        };
        for (int i = 0; i < chips.size(); i++) {
            final String d = domains.get(i);
            chips.get(i).setOnClickListener(v -> {
                picked[0] = d;
                render[0].run();
            });
        }
        search.addTextChangedListener(new android.text.TextWatcher() {
            public void beforeTextChanged(CharSequence cs, int a, int b, int c) {
            }

            public void onTextChanged(CharSequence cs, int a, int b, int c) {
                if (render[0] != null) render[0].run();
            }

            public void afterTextChanged(android.text.Editable e) {
            }
        });

        render[0].run();
        ScrollView outer = new ScrollView(this);
        outer.addView(wrap);
        holder[0] = new AlertDialog.Builder(this)
                .setTitle("改挂实体（" + (p.propName.isEmpty() ? p.prop : p.propName) + "）")
                .setView(outer)
                .setNegativeButton("取消", null)
                .show();
    }

    /** 类型的中文名。*/
    private String domainLabel(String domain) {
        if (domain == null || domain.isEmpty()) return "全部";
        if ("sensor".equals(domain)) return "传感器";
        if ("number".equals(domain)) return "数值";
        if ("input_number".equals(domain)) return "辅助数值";
        if ("switch".equals(domain)) return "开关";
        if ("input_boolean".equals(domain)) return "辅助开关";
        if ("climate".equals(domain)) return "空调";
        if ("fan".equals(domain)) return "风扇";
        if ("select".equals(domain)) return "下拉";
        if ("input_select".equals(domain)) return "辅助下拉";
        if ("weather".equals(domain)) return "天气";
        return domain;
    }

    /** 把选中的实体写回这条规则，并按新单位刷新换算倍数。*/
    private void applyRepoint(final HaAutoMapper.Proposal p, final HaEntity sel,
                              final TextView srcLine,
                              final java.util.Map<HaAutoMapper.Proposal, EditText> scaleInputs) {
        p.entity = sel.id;
        if (HaAutoMapper.isControlRule(p)) {
            // 换了实体就得换服务名，否则会把 climate.turn_on 发给 switch
            p.on = sel.domain + ".turn_on";
            p.off = sel.domain + ".turn_off";
            p.attr = "";
        } else if (p.readOnly) {
            // climate / weather 的 state 是 cool / sunny，数值在属性里
            p.attr = HaAutoMapper.numericAttrOf(sel, p.miUnit);
        }
        p.haUnit = sel.attrs.optString("unit_of_measurement", "").trim();
        if (!p.haUnit.isEmpty()) {
            double sc = HaAutoMapper.scaleFor(p);
            if (sc != 1d) p.numScale = sc;
        }
        srcLine.setText("来源实体　" + p.entity
                + (p.attr.isEmpty() ? "" : " · " + p.attr)
                + (p.haUnit.isEmpty() ? "" : "（" + p.haUnit + "）"));
        EditText et = scaleInputs.get(p);
        if (et != null) et.setText(HaAutoMapper.scaleText(p.numScale));
        if (p.readOnly && p.numService.isEmpty()) {
            p.detail = "只读同步：" + p.entity
                    + (p.attr.isEmpty() ? " 的主状态" : " 的 attributes." + p.attr);
        }
    }

    /** 设定湿度这类属性不在 climate 实体上：从已拉到的实体里挑一个 number/sensor。*/
    private void chooseSourceEntity(final HaAutoMapper.Proposal p, final List<HaEntity> all,
                                    final android.widget.CheckBox cb, final TextView src) {
        final List<HaEntity> candidates = new ArrayList<HaEntity>();
        for (HaEntity e : all) {
            if (e.hiddenByDefault()) continue;
            switch (e.domain) {
                case "number":
                case "input_number":
                case "sensor":
                    candidates.add(e);
                    break;
                default:
                    break;
            }
        }
        if (candidates.isEmpty()) {
            toast("HA 里没有 number / input_number / sensor 实体可当来源");
            return;
        }
        java.util.Collections.sort(candidates, (a, b) -> a.id.compareToIgnoreCase(b.id));

        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setPadding(dp(16), dp(6), dp(16), 0);
        final EditText search = new EditText(this);
        search.setSingleLine(true);
        search.setHint("搜实体名，例如 湿度 / humidity");
        wrap.addView(search);
        final List<HaEntity> shown = new ArrayList<HaEntity>();
        final ArrayAdapter<String> ad = new ArrayAdapter<String>(this, android.R.layout.simple_list_item_1);
        android.widget.ListView lv = new android.widget.ListView(this);
        lv.setAdapter(ad);
        wrap.addView(lv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(280)));

        final AlertDialog dlg = new AlertDialog.Builder(this)
                .setTitle("选「" + p.title + "」的来源实体")
                .setView(wrap)
                .setNegativeButton("取消", null)
                .create();

        final Runnable refill = new Runnable() {
            @Override
            public void run() {
                String q = search.getText().toString().trim().toLowerCase(java.util.Locale.ROOT);
                ad.clear();
                shown.clear();
                for (HaEntity e : candidates) {
                    if (!q.isEmpty() && e.searchText().indexOf(q) < 0) continue;
                    ad.add(e.displayName() + "　" + e.id
                            + (e.attrs.has("unit_of_measurement")
                            ? "　[" + e.attrs.optString("unit_of_measurement") + "]" : ""));
                    shown.add(e);
                    if (shown.size() >= 200) break;
                }
                ad.notifyDataSetChanged();
            }
        };
        refill.run();
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s1, int a, int b, int c) { }
            @Override public void onTextChanged(CharSequence s1, int a, int b, int c) { }
            @Override public void afterTextChanged(Editable e) { refill.run(); }
        });
        lv.setOnItemClickListener((parent, view, position, id) -> {
            if (position < 0 || position >= shown.size()) return;
            HaEntity picked = shown.get(position);
            p.entity = picked.id;
            p.attr = "";
            p.numService = "";
            p.numAttr = "";
            p.readOnly = false;
            if ("number".equals(picked.domain)) {
                p.numService = "number.set_value";
                p.numAttr = "value";
            } else if ("input_number".equals(picked.domain)) {
                p.numService = "input_number.set_value";
                p.numAttr = "value";
            } else if ("sensor".equals(picked.domain)) {
                p.readOnly = true;   // 传感器只能读
            }
            p.needsEntity = false;
            src.setText("来源实体：" + picked.id + (p.readOnly ? "（只读）" : ""));
            cb.setEnabled(true);
            cb.setChecked(true);
            dlg.dismiss();
        });
        dlg.show();
    }

    /** 跟 XML 里 @style/Widget.MijiaSim.Button.Pill 一致的药丸按钮：代码构建不能靠 defStyleAttr 指 style。 */
    private Button pillButton(String label) {
        Button b = new Button(this);
        b.setText(label);
        b.setTextSize(14f);
        b.setBackgroundResource(R.drawable.bg_glass_pill);
        b.setTextColor(androidx.core.content.ContextCompat.getColorStateList(this, R.color.button_text));
        b.setAllCaps(false);
        b.setMinimumHeight(dp(44));
        b.setPadding(dp(14), dp(6), dp(14), dp(6));
        b.setStateListAnimator(null);
        return b;
    }

    /** 刷新卡片上的目标摘要与转发状态行。*/
    private void refreshForwardSummary(String did, String map) {
        boolean on = did != null && !did.trim().isEmpty();
        // 未选设备：整行只有一个大药丸按钮（同语音页「保存别名」）；
        // 已选设备：药丸输入框 + 药丸按钮，同本页选家庭/选房间的排版。
        if (fwdPickButton != null && fwdTargetText != null && fwdPickRow != null) {
            if (on) {
                fwdTargetText.setVisibility(View.VISIBLE);
                fwdTargetText.setLayoutParams(new LinearLayout.LayoutParams(0, dp(44), 1f));
                LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, dp(44));
                bp.leftMargin = dp(8);
                fwdPickButton.setLayoutParams(bp);
            } else {
                fwdTargetText.setVisibility(View.GONE);
                fwdPickButton.setLayoutParams(new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, dp(44)));
            }
        }
        if (on) {
            String label = fwdRealName.isEmpty()
                    ? "真设备 " + did
                    : fwdRealName + (fwdRealModel.isEmpty() ? "" : " · " + fwdRealModel) + " · " + did;
            fwdTargetText.setText(label);
        } else {
            fwdTargetText.setText("未选择（不转发）");
        }
        if (!on) {
            fwdMapSummary.setText("当前不转发：操作只改假设备本地状态。");
        } else {
            int n = 0;
            String raw = map == null ? fwdMapField.getText().toString().trim() : map.trim();
            if (!raw.isEmpty()) {
                try { n = new JSONArray(raw).length(); } catch (Throwable ignored) { }
            }
            fwdMapSummary.setText(n == 0
                    ? "整台透传：只换 did，编号原样下发（适合两台设备编号一致）。"
                    : "已对齐 " + n + " 条映射（见下方 JSON）。");
        }
    }

    /** 真实设备行：界面选择器里的一台设备（昵称 + did + 型号 + 家庭名）。
     *  v347：字段必须有默认空串。「不转发」那行只赋 did/name，model 曾是 null，
     *  渲染时 r.model.isEmpty() 直接 NPE —— 这就是从 v344 起列表一直走降级路径的根因。*/
    private static class RealRow {
        String did = "", name = "", model = "", homeId = "", homeName = "";
        boolean shared;   // v348：共享设备（归属靠最近访问的家庭补），只在所属家庭出现
    }

    /**
     * 从真实设备清单里挑一台转发目标；含「不转发」选项。
     *
     * <p>v343：清单跨家庭累积后，先按家庭筛选（多于一个家庭时），再以玻璃卡片列出设备，
     * 每行只突出昵称（效仿设备库的列表样式），did 收进副行小字，不再一大坨挤在一起。
     */
    private void pickRealDevice() {
        final List<RealRow> all = loadRealRows();
        if (all.isEmpty()) {
            toast("还没读到米家真实设备。请打开米家首页让设备列表刷新一次，再回来选。");
            return;
        }

        // 家庭来源以 homes.json 为准（模块已知的全部家庭），而不是只看清单里出现的 homeId：
        // 老清单设备可能都还没 homeId，但家庭本身是明确的，仍应先让用户选家庭。
        final Map<String, String> homeNames = loadHomeNames();
        final List<String> familyIds = new ArrayList<>(homeNames.keySet());
        // 清单里出现但 homes.json 没有的 homeId 也补进来（未登记家庭）
        for (RealRow r : all) {
            String h = r.homeId == null ? "" : r.homeId;
            if (!h.isEmpty() && !familyIds.contains(h)) familyIds.add(h);
        }
        // v349：共享设备（被别人共享进来、不属于任何家庭 did 名单）单独成组，
        // 既不混进普通家庭列表，也能在一个明确入口全部找到。
        int sharedCount = 0;
        for (RealRow r : all) if (r.shared) sharedCount++;
        final String sharedKey = "__shared_devices__";
        final int finalSharedCount = sharedCount;

        // 只有一个家庭且没有共享设备时直接列设备，不多一层筛选
        if (familyIds.size() <= 1 && sharedCount == 0) {
            showRealDeviceList(all, homeNames, "全部家庭");
            return;
        }
        // 多家庭（或有共享设备）：先选分组。第一项「全部家庭」兜底。
        final List<String> ordered = new ArrayList<>();
        ordered.add("");                       // 空 = 全部
        for (String id : familyIds) if (!id.isEmpty() && !ordered.contains(id)) ordered.add(id);
        if (sharedCount > 0) ordered.add(sharedKey);   // 共享设备分组放最后

        final List<String> familyLabels = new ArrayList<>();
        for (String h : ordered) {
            if (h.isEmpty()) { familyLabels.add("全部家庭"); continue; }
            if (sharedKey.equals(h)) { familyLabels.add("共享设备（" + finalSharedCount + "）"); continue; }
            String nm = homeNames.get(h);
            familyLabels.add(nm == null || nm.isEmpty() ? "家庭 " + h : nm);
        }
        new AlertDialog.Builder(this)
                .setTitle("选择家庭")
                .setItems(familyLabels.toArray(new String[0]), (d, which) -> {
                    final String hid = ordered.get(which);
                    final String picked = familyLabels.get(which);
                    // 关键：先把家庭对话框关掉，等这一轮点击完全结束再弹设备列表。
                    // v344 在 setItems 的回调里直接 show 第二个对话框，部分机型上
                    // 前一个对话框的 dismiss 会把刚弹出来的窗口一起带走，表现为
                    // 「选完家庭直接退回主界面，根本没看到设备列表」。
                    d.dismiss();
                    new Handler(Looper.getMainLooper()).post(() -> {
                        try {
                            List<RealRow> subset;
                            if (hid.isEmpty()) {
                                subset = all;  // 全部家庭
                            } else if (sharedKey.equals(hid)) {
                                // v349：共享设备分组——列出全部共享设备
                                subset = new ArrayList<>();
                                for (RealRow r : all) if (r.shared) subset.add(r);
                            } else {
                                subset = new ArrayList<>();
                                for (RealRow r : all) {
                                    String rh = r.homeId == null ? "" : r.homeId;
                                    // v349：共享设备不混进任何普通家庭，只在「共享设备」分组出现。
                                    if (r.shared) continue;
                                    if (rh.equals(hid)) subset.add(r);
                                }
                            }
                            showRealDeviceList(subset, homeNames, picked);
                        } catch (Throwable t) {
                            // 不让异常把整个编辑页带走：至少给出可看懂的提示
                            toast("打开设备列表失败：" + HookMsg(t));
                        }
                    });
                })
                .show();
    }

    /** 读 homes.json 的 homeId → 家庭名。*/
    private Map<String, String> loadHomeNames() {
        Map<String, String> out = new LinkedHashMap<>();
        String raw = ConfigChannel.readHomes(this);
        if (raw == null) return out;
        try {
            JSONArray hs = new JSONArray(raw);
            for (int i = 0; i < hs.length(); i++) {
                JSONObject h = hs.optJSONObject(i);
                if (h == null) continue;
                out.put(h.optString("id"), h.optString("name"));
            }
        } catch (Throwable ignored) { }
        return out;
    }

    /** 手机 / 平板 / 手环手表等个人设备不作为转发目标（与采集层同规则）。*/
    private static boolean isPersonalDevice(String did, String model) {
        return Devices.isPersonal(did, model);
    }

    /** 读真实设备清单（跨家庭累积），解析成 RealRow 列表。*/
    private List<RealRow> loadRealRows() {
        List<RealRow> out = new ArrayList<>();
        String json = ConfigChannel.readRealDevs(this);
        if (json == null) return out;
        try {
            JSONArray arr = new JSONArray(json);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                RealRow r = new RealRow();
                r.did = o.optString("did").trim();
                if (r.did.isEmpty()) continue;
                r.name = o.optString("name").trim();
                r.model = o.optString("model").trim();
                r.homeId = o.optString("homeId").trim();
                r.shared = o.optBoolean("shared", false);
                // 手机 / 平板 / 手环不是可控转发目标，老清单里残留的也在这里挡掉
                if (isPersonalDevice(r.did, r.model)) continue;
                if (r.name.isEmpty()) r.name = r.model.isEmpty() ? r.did : r.model;
                out.add(r);
            }
        } catch (Throwable t) {
            toast("真实设备清单解析失败：" + HookMsg(t));
        }
        return out;
    }

    /** 玻璃卡片设备列表：设备库同款「左产品图 + 右昵称粗体 + 型号/家庭小字」。*/
    private void showRealDeviceList(final List<RealRow> rows, final Map<String, String> homeNames,
                                    final String pickedHome) {
        final String title = "选一台米家真设备（" + (pickedHome == null ? "全部家庭" : pickedHome) + "）";
        // 设备库型号目录（按 model 找产品图），没加载过就加载一次；加载失败则只显示文字
        DeviceCatalog catalog = DeviceCatalog.cached();
        if (catalog == null) {
            try {
                catalog = DeviceCatalog.load(this);
            } catch (Throwable ignored) {
                // 目录不可用时仍可绑定，只是没有图片
            }
        }
        final DeviceCatalog catalogForList = catalog;
        try {
            ScrollView scroll = new ScrollView(this);
            LinearLayout box = new LinearLayout(this);
            box.setOrientation(LinearLayout.VERTICAL);
            int p = dp(10);
            box.setPadding(p, dp(4), p, dp(4));

            // 「不转发」置顶，跟设备库行同高，不占图
            RealRow none = new RealRow();
            none.did = "";
            none.name = "不转发（恢复本地状态）";
            addRealDeviceRow(box, none, homeNames, null);

            for (final RealRow r : rows) {
                String iconUrl = "";
                if (catalog != null && r.model != null && !r.model.isEmpty()) {
                    DeviceCatalog.Item it = catalog.find(r.model);
                    if (it != null && it.icon != null) iconUrl = it.icon;
                }
                addRealDeviceRow(box, r, homeNames, iconUrl);
            }
            scroll.addView(box, new ScrollView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            pickDialog = new AlertDialog.Builder(this)
                    .setTitle(title)
                    .setView(scroll)
                    .setNegativeButton(R.string.action_cancel, null)
                    .create();
            pickDialog.show();
        } catch (Throwable t) {
            // v345 的降级列表只有昵称，用户反馈看不到型号/图标；这里改为同样走
            // addRealDeviceRow（型号+图标+家庭都在），并把异常原因显示出来便于定位。
            toast("设备列表改用兼容样式：" + HookMsg(t));
            final List<RealRow> fallback = new ArrayList<>(rows);
            RealRow none = new RealRow();
            none.did = "";
            none.name = "不转发（恢复本地状态）";
            fallback.add(0, none);
            try {
                LinearLayout fbox = new LinearLayout(this);
                fbox.setOrientation(LinearLayout.VERTICAL);
                int fp = dp(10);
                fbox.setPadding(fp, dp(4), fp, dp(4));
                for (RealRow r : fallback) {
                    String url = "";
                    if (catalogForList != null && r.model != null && !r.model.isEmpty()) {
                        DeviceCatalog.Item it = catalogForList.find(r.model);
                        if (it != null && it.icon != null) url = it.icon;
                    }
                    addRealDeviceRow(fbox, r, homeNames, url);
                }
                ScrollView fs = new ScrollView(this);
                fs.addView(fbox, new ScrollView.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
                pickDialog = new AlertDialog.Builder(this)
                        .setTitle(title)
                        .setView(fs)
                        .setNegativeButton(R.string.action_cancel, null)
                        .create();
                pickDialog.show();
            } catch (Throwable t2) {
                // 最后一档：连自定义行都构建不出来时，至少把型号一起显示出来
                String[] labels = new String[fallback.size()];
                for (int i = 0; i < fallback.size(); i++) {
                    RealRow r = fallback.get(i);
                    labels[i] = (r.name == null ? "" : r.name)
                            + (r.model == null || r.model.isEmpty() ? "" : "　" + r.model);
                }
                new AlertDialog.Builder(this)
                        .setTitle(title)
                        .setItems(labels, (dd, w) -> applyRealDevice(fallback.get(w)))
                        .setNegativeButton(R.string.action_cancel, null)
                        .show();
            }
        }
    }

    /** 单行真设备：左产品图（48dp）+ 右昵称/型号·家庭，样式对齐设备库 item_model。*/
    private void addRealDeviceRow(LinearLayout box, final RealRow r,
                                  final Map<String, String> homeNames, String iconUrl) {
        // null-safe 双保险：即使外部传进来的 RealRow 字段没初始化也不炸
        final String nameText = r.name == null ? "" : r.name;
        final String modelText = r.model == null ? "" : r.model;
        final String didText = r.did == null ? "" : r.did;
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackgroundResource(R.drawable.bg_glass_card_faint);
        row.setPadding(dp(8), dp(4), dp(12), dp(4));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(7);
        row.setLayoutParams(lp);

        ImageView icon = new ImageView(this);
        icon.setLayoutParams(new LinearLayout.LayoutParams(dp(48), dp(48)));
        icon.setBackgroundResource(R.drawable.bg_model_icon);
        icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
        icon.setContentDescription(null);
        ModelIconLoader.load(icon, iconUrl);
        row.addView(icon);

        LinearLayout textCol = new LinearLayout(this);
        textCol.setOrientation(LinearLayout.VERTICAL);
        textCol.setLayoutParams(new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        textCol.setPadding(dp(10), 0, 0, 0);

        TextView name = new TextView(this);
        name.setText(nameText);
        name.setTextSize(15f);
        name.setTextColor(getColor(R.color.ink));
        name.getPaint().setFakeBoldText(true);
        name.setSingleLine(true);
        name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        textCol.addView(name);

        StringBuilder sub = new StringBuilder();
        if (!modelText.isEmpty()) sub.append(modelText);
        else if (!didText.isEmpty()) sub.append(didText);  // 型号缺失时至少给个可辨认的标识
        String hn = homeNames.get(r.homeId);
        if (hn != null && !hn.isEmpty()) {
            if (sub.length() > 0) sub.append("　·　");
            sub.append(hn);
        }
        if (r.shared) {
            if (sub.length() > 0) sub.append("　·　");
            sub.append("共享");
        }
        if (sub.length() > 0) {
            TextView meta = new TextView(this);
            meta.setText(sub.toString());
            meta.setTextSize(11f);
            meta.setTextColor(getColor(R.color.ink_muted));
            meta.setPadding(0, dp(2), 0, 0);
            textCol.addView(meta);
        }
        row.addView(textCol);

        row.setOnClickListener(v -> applyRealDevice(r));
        box.addView(row);
    }

    /** 选中一台真设备（或「不转发」）后写回配置；玻璃列表和降级列表共用。*/
    private void applyRealDevice(RealRow r) {
        if (r.did.isEmpty()) {
            dev.extra.remove(ForwardBridge.K_FORWARD_DID);
            dev.extra.remove(ForwardBridge.K_FORWARD_MAP);
            fwdRealModel = "";
            fwdRealName = "";
            fwdMapField.setText("");
            refreshForwardSummary(null, null);
            toast("已关闭转发");
        } else {
            dev.extra.put(ForwardBridge.K_FORWARD_DID, r.did);
            fwdRealModel = r.model;
            fwdRealName = r.name;
            refreshForwardSummary(r.did, null);
            autoAlign(r.did, r.model);
        }
        if (pickDialog != null) pickDialog.dismiss();
    }

    /** 当前打开的真设备选择弹窗，选中后关掉。*/
    private AlertDialog pickDialog;

    /**
     * 选好真设备后自动对齐：拿真设备型号 spec（本地没有就在线取）与假设备 spec 比对，
     * 生成 forwardMap 草稿填进 JSON 框。取不到 spec 时如实提示，不猜编号。
     */
    private void autoAlign(String realDid, String realModel) {
        if (realModel == null || realModel.isEmpty()) {
            fwdMapField.setText("");
            dev.extra.remove(ForwardBridge.K_FORWARD_MAP);
            fwdMapSummary.setText("真设备没有型号信息，无法自动对齐；可留空整台透传或手填映射。");
            return;
        }
        MiotSpec realSpec = SpecRepository.forModel(this, realModel);
        if (realSpec != null) {
            applyAlign(realSpec, realModel);
            return;
        }
        // 本地没有该真设备 spec：在线取，取回后再对齐
        fwdMapSummary.setText("正在在线获取真设备 spec（" + realModel + "）…");
        SpecFetcher.importByModel(this, realModel, (ok, model, payload) -> {
            if (isFinishing() || isDestroyed()) return;
            MiotSpec fetched = SpecRepository.forModel(this, realModel);
            if (fetched != null) {
                applyAlign(fetched, realModel);
            } else {
                fwdMapField.setText("");
                dev.extra.remove(ForwardBridge.K_FORWARD_MAP);
                refreshForwardSummary(realDid, null);
                fwdMapSummary.setText("取不到该真设备的 spec（非标/射频设备常见）："
                        + "可留空整台透传，或在下方手填映射。");
            }
        });
    }

    /** 用两份 spec 跑对齐，把草稿写进 JSON 框与 extra。*/
    private void applyAlign(MiotSpec realSpec, String realModel) {
        MiotSpec fakeSpec = spec;   // onCreate 里 reloadSpec() 已按假设备型号加载
        ForwardAligner.Result result = ForwardAligner.align(fakeSpec, realSpec);
        if (result.total == 0) {
            fwdMapField.setText("");
            dev.extra.remove(ForwardBridge.K_FORWARD_MAP);
            fwdMapSummary.setText("假设备还没加载 spec，无法自动对齐；先确认上方型号能取到 spec。");
            return;
        }
        if (result.matched == 0) {
            fwdMapField.setText("");
            dev.extra.remove(ForwardBridge.K_FORWARD_MAP);
            fwdMapSummary.setText("两台设备功能对不上（多为非标设备）：建议留空整台透传，或手填映射。");
            return;
        }
        fwdMapField.setText(result.mapJson);
        dev.extra.put(ForwardBridge.K_FORWARD_MAP, result.mapJson);
        StringBuilder sb = new StringBuilder(result.summary()).append("：\n");
        for (ForwardAligner.Line line : result.lines) {
            sb.append("· ").append(line.display()).append('\n');
        }
        if (result.matched < result.total) {
            sb.append("未匹配的 ").append(result.total - result.matched)
                    .append(" 项走整台透传（编号原样），如两边编号不同请手改 JSON。");
        }
        fwdMapSummary.setText(sb.toString().trim());
    }

    private static String HookMsg(Throwable t) {
        String s = t == null ? "" : String.valueOf(t);
        return s.length() > 100 ? s.substring(0, 100) : s;
    }

    /* ---------- 语音别名卡片（v204） ---------- */

    /**
     * 动态构建「语音别名」卡片：给这台设备敲几个别名，喊别名也能命中它的口令。
     * 别名存在 voice.json 顶层 aliases（键=设备名），随「保存」一起写回；不单独存 config。
     */
    private void setupAliasCard() {
        android.widget.LinearLayout box = b.aliasContainer;
        box.removeAllViews();

        TextView title = new TextView(this);
        title.setText("语音别名（喊别名也能控制这台）");
        title.setTextSize(15f);
        title.setTextColor(getColor(R.color.ink));
        box.addView(title);

        TextView intro = new TextView(this);
        intro.setText("填这台设备的其它叫法，逗号隔开。保存时检查重名，小爱喊起来更准。");
        intro.setTextSize(12f);
        intro.setTextColor(getColor(R.color.ink_muted));
        intro.setPadding(0, dp(2), 0, dp(6));
        box.addView(intro);

        aliasField = new EditText(this);
        aliasField.setHint("如：除全仪,空气净化器，甲醛仪");
        aliasField.setTextSize(13f);
        aliasField.setBackgroundResource(R.drawable.bg_glass_pill_input);
        aliasField.setPadding(dp(12), dp(10), dp(12), dp(10));
        box.addView(aliasField);

        aliasConflictText = new TextView(this);
        aliasConflictText.setTextSize(12f);
        aliasConflictText.setPadding(0, dp(4), 0, dp(2));
        box.addView(aliasConflictText);

        // 回填这台设备已有的别名（键是设备名）；改名前的旧名另由 save() 迁移
        Map<String, List<String>> all = VoiceRuleStore.aliases(this);
        List<String> mine = all.get(dev.name);
        if (mine != null && !mine.isEmpty()) {
            aliasField.setText(AliasUtil.joinAliases(mine));
        }
        // 边输边查冲突
        aliasField.addTextChangedListener(once(s -> refreshAliasConflicts()));
        refreshAliasConflicts();
    }

    /** 实时检查别名是否与其它设备名/别名冲突，把结果写进提示行。 */
    private void refreshAliasConflicts() {
        if (aliasField == null || aliasConflictText == null) return;
        List<String> vals = AliasUtil.splitAliases(aliasField.getText().toString());
        if (vals.isEmpty()) {
            aliasConflictText.setText("未填别名：小爱只能用设备名「" + dev.name + "」喊它。");
            aliasConflictText.setTextColor(getColor(R.color.ink_muted));
            return;
        }
        List<AliasUtil.Conflict> conflicts = checkAliasConflicts(vals);
        if (conflicts.isEmpty()) {
            aliasConflictText.setText("✓ 无冲突：" + vals.size() + " 个别名都可用。");
            aliasConflictText.setTextColor(getColor(R.color.accent_deep));
        } else {
            StringBuilder sb = new StringBuilder("⚠ 检测到 " + conflicts.size() + " 处冲突：\n");
            for (AliasUtil.Conflict c : conflicts) sb.append("· ").append(c.detail).append('\n');
            sb.append("保存时会再次提醒；建议换个别名避免喊错设备。");
            aliasConflictText.setText(sb.toString().trim());
            aliasConflictText.setTextColor(getColor(R.color.call_set));
        }
    }

    private List<AliasUtil.Conflict> checkAliasConflicts(List<String> vals) {
        Map<String, List<String>> all = VoiceRuleStore.aliases(this);
        return AliasUtil.findConflicts(cfg.devices, dev.did, dev.name, vals, all);
    }

    /**
     * 把这台设备的别名写进 voice.json：读全表 → 只替换自己这一个键 → 写回。
     * 设备改名时顺手删掉旧键，避免旧名下残留一套别名。别名写失败只提示，不阻断设备配置保存。
     */
    private void commitAliases(String oldName) {
        if (aliasField == null) return;
        List<String> vals = AliasUtil.splitAliases(aliasField.getText().toString());
        Map<String, List<String>> all = new LinkedHashMap<>(VoiceRuleStore.aliases(this));
        String canon = dev.name.trim();
        if (oldName != null && !oldName.trim().isEmpty() && !oldName.trim().equals(canon)) {
            all.remove(oldName.trim());
        }
        if (vals.isEmpty()) all.remove(canon);
        else all.put(canon, vals);
        boolean ok = VoiceRuleStore.saveAliases(this, all);
        if (!ok) toast("别名保存失败（配置未就绪），设备其它改动已保存");
    }

    /* ---------- v332 语音默认指令卡片（跟别名同理，按设备存） ---------- */

    /**
     * 动态构建「默认指令」卡片：喊这台设备的泛化口令时，默认执行哪条具体指令。
     * 跟别名一样存在 voice.json 顶层 defaults，但键按设备归属解析（喊的口令里带简称/别名），
     * 保存时只替换「属于这台设备」的几条，不动别的设备。
     */
    private void setupDefaultCard() {
        android.widget.LinearLayout box = b.defaultContainer;
        box.removeAllViews();

        TextView title = new TextView(this);
        title.setText("默认指令（喊通用口令时执行哪条）");
        title.setTextSize(15f);
        title.setTextColor(getColor(R.color.ink));
        box.addView(title);

        TextView intro = new TextView(this);
        intro.setText("没说模式时按这里指定的执行。例：打开除醛仪=除醛仪智能模式。"
                + "每行一条，目标须在指令表里存在。");
        intro.setTextSize(12f);
        intro.setTextColor(getColor(R.color.ink_muted));
        intro.setPadding(0, dp(2), 0, dp(6));
        box.addView(intro);

        defaultField = new EditText(this);
        defaultField.setHint("如：打开除醛仪=除醛仪智能模式");
        defaultField.setTextSize(13f);
        defaultField.setSingleLine(false);
        defaultField.setHorizontallyScrolling(false);
        defaultField.setGravity(Gravity.TOP | Gravity.START);
        defaultField.setInputType(android.text.InputType.TYPE_CLASS_TEXT
                | android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        defaultField.setBackgroundResource(R.drawable.bg_glass_pill_input);
        defaultField.setPadding(dp(12), dp(10), dp(12), dp(10));
        box.addView(defaultField);

        defaultHintText = new TextView(this);
        defaultHintText.setTextSize(12f);
        defaultHintText.setPadding(0, dp(4), 0, dp(2));
        box.addView(defaultHintText);

        // 回填属于这台设备的默认指令（按简称/别名认领，见 DeviceOrder）
        Map<String, String> all = VoiceRuleStore.defaults(this);
        Map<String, List<String>> aliases = VoiceRuleStore.aliases(this);
        StringBuilder sb = new StringBuilder();
        int mine = 0;
        for (Map.Entry<String, String> e : all.entrySet()) {
            if (!DeviceOrder.mentions(e.getKey(), dev, aliases)) continue;
            if (sb.length() > 0) sb.append('\n');
            sb.append(e.getKey()).append('=').append(e.getValue());
            mine++;
        }
        if (mine > 0) defaultField.setText(sb.toString());
        refreshDefaultHint();

        defaultField.addTextChangedListener(once(s -> refreshDefaultHint()));
    }

    /** 提示行：校验目标口令是否都在指令表里，给即时反馈（不阻断保存）。 */
    private void refreshDefaultHint() {
        if (defaultField == null || defaultHintText == null) return;
        String raw = defaultField.getText() == null ? "" : defaultField.getText().toString();
        int lines = 0;
        for (String line : raw.split("\\r?\\n")) {
            if (!line.trim().isEmpty() && !line.trim().startsWith("#")) lines++;
        }
        if (lines == 0) {
            defaultHintText.setText("未填默认指令：喊通用口令按原样执行。");
            defaultHintText.setTextColor(getColor(R.color.ink_muted));
            return;
        }
        // 目标是否在指令表：只提示，不阻断（用户可能先填默认指令、后生成指令表）
        VoiceRuleStore.Config vc = VoiceRuleStore.read(this);
        int targetMissing = 0;
        for (String line : raw.split("\\r?\\n")) {
            int eq = line.indexOf('=');
            if (eq <= 0 || eq >= line.length() - 1) continue;
            String target = line.substring(eq + 1).trim();
            boolean found = false;
            for (VoiceRuleStore.Rule r : vc.rules) {
                if (r.valid() && target.equals(r.phrase)) { found = true; break; }
            }
            if (!found) targetMissing++;
        }
        if (targetMissing > 0) {
            defaultHintText.setText("已填 " + lines + " 条；其中 " + targetMissing
                    + " 条旧目标不在表里，保存时会以输入框为准。");
            defaultHintText.setTextColor(getColor(R.color.call_set));
        } else {
            defaultHintText.setText("✓ " + lines + " 条默认指令。");
            defaultHintText.setTextColor(getColor(R.color.accent_deep));
        }
    }

    /**
     * 把这台设备的默认指令写回 voice.json：读全表 → 删掉属于本设备（含旧名）的键 →
     * 加入输入框的新键 → 写回。设备改名时旧名那几条一并迁移。
     */
    private void commitDefaults(String oldName) {
        if (defaultField == null) return;
        Map<String, String> all = new LinkedHashMap<>(VoiceRuleStore.defaults(this));
        Map<String, List<String>> aliases = VoiceRuleStore.aliases(this);
        // 删掉属于本设备的旧键（旧名也要认，避免改名后残留两套）
        java.util.Iterator<Map.Entry<String, String>> it = all.entrySet().iterator();
        while (it.hasNext()) {
            String k = it.next().getKey();
            if (DeviceOrder.mentions(k, dev, aliases)) {
                it.remove();
                continue;
            }
            if (oldName != null && !oldName.trim().isEmpty()
                    && !oldName.trim().equals(dev.name)) {
                SimDevice probe = new SimDevice();
                probe.name = oldName;
                if (DeviceOrder.mentions(k, probe, aliases)) it.remove();
            }
        }
        // 加入输入框里这台设备的新键
        String raw = defaultField.getText() == null ? "" : defaultField.getText().toString();
        for (String line : raw.split("\\r?\\n")) {
            String s = line.trim();
            if (s.isEmpty() || s.startsWith("#")) continue;
            int eq = s.indexOf('=');
            if (eq <= 0 || eq >= s.length() - 1) continue;
            String a = s.substring(0, eq).trim();
            String b = s.substring(eq + 1).trim();
            if (!a.isEmpty() && !b.isEmpty()) all.put(a, b);
        }
        if (!VoiceRuleStore.saveDefaults(this, all)) {
            toast("默认指令保存失败（配置未就绪），设备其它改动已保存");
        }
    }

    /** 子设备才有「父网关」这一栏，WiFi 独立设备留着只会让人误填。*/
    private void updateParentRowVisibility() {
        boolean sub = Consts.TYPE_ZIGBEE_SUB.equals(dev.type) || Consts.TYPE_BLE_MESH.equals(dev.type);
        int vis = sub ? View.VISIBLE : View.GONE;
        b.parentRow.setVisibility(vis);
        b.labelParentRow.setVisibility(vis);
    }

    private void setupButtons() {
        b.btnPickModel.setOnClickListener(v -> {
            Intent i = new Intent(this, ModelLibraryActivity.class);
            i.putExtra(ModelLibraryActivity.EXTRA_PICK_MODE, true);
            modelPicker.launch(i);
        });
        b.btnPickParent.setOnClickListener(v -> pickGateway());
        b.btnPickHome.setOnClickListener(v -> pickHome());
        b.btnPickRoom.setOnClickListener(v -> pickRoom());
        b.btnToken.setOnClickListener(v -> {
            dev.token = SimDevice.newToken();
            b.inputToken.setText(dev.token);
        });
        b.btnMac.setOnClickListener(v -> {
            dev.mac = SimDevice.newMac();
            b.inputMac.setText(dev.mac);
        });
        b.btnFetchSpec.setOnClickListener(v -> fetchSpecOnline());
        b.btnResetState.setOnClickListener(v -> {
            if (StateBridge.resetDevice(this, dev.did)) {
                Toasts.show(this, R.string.msg_state_reset);
                rebuildPropRows();
            }
        });
        b.btnSave.setOnClickListener(v -> save());
        b.btnCancel.setOnClickListener(v -> {
            UiBackend.revert(this);
            setResult(RESULT_CANCELED);
            finish();
        });
    }

    private void pickGateway() {
        List<SimDevice> cands = new ArrayList<>();
        for (SimDevice d : cfg.devices) {
            if (Consts.TYPE_GATEWAY.equals(d.type) || Consts.TYPE_WIFI.equals(d.type)) {
                if (!d.did.equals(dev.did)) cands.add(d);
            }
        }
        String[] names = new String[cands.size() + 1];
        names[0] = getString(R.string.label_none_gateway);
        for (int i = 0; i < cands.size(); i++) {
            SimDevice d = cands.get(i);
            names[i + 1] = d.name + " / " + d.did;
        }
        new AlertDialog.Builder(this)
                .setTitle(R.string.title_pick_gateway)
                .setItems(names, (d, which) -> {
                    dev.parentDid = which == 0 ? "" : cands.get(which - 1).did;
                    b.inputParentDid.setText(dev.parentDid);
                })
                .show();
    }

    /**
     * 家庭选择：清单由米家进程在访问 Home 对象时推过来（见 HomeScope → homes.json）。
     * 第一项「所有家庭」= 清空 homeId，设备在每个家庭都出现（老行为）。
     */
    private void pickHome() {
        List<String> names = new ArrayList<>();
        names.add(getString(R.string.home_all));
        final List<String> ids = new ArrayList<>();
        ids.add("");
        String json = ConfigChannel.readHomes(this);
        if (json != null) {
            try {
                JSONArray arr = new JSONArray(json);
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.optJSONObject(i);
                    if (o == null) continue;
                    String id = o.optString("id").trim();
                    String name = o.optString("name").trim();
                    if (id.isEmpty()) continue;
                    if (name.isEmpty()) name = id;
                    names.add(name + "  (" + id + ")");
                    ids.add(id);
                }
            } catch (Throwable ignored) {
            }
        }
        if (names.size() == 1) {
            Toasts.show(this, R.string.msg_homes_empty);
        }
        new AlertDialog.Builder(this)
                .setTitle(R.string.title_pick_home)
                .setItems(names.toArray(new String[0]), (d, which) -> {
                    dev.homeId = ids.get(which);
                    b.inputHome.setText(dev.homeId);
                    // 换了家庭，原来填的房间可能不在新家庭里：清空并提示重新选
                    if (which > 0 && !dev.roomName.isEmpty()) {
                        dev.roomName = "";
                        dev.roomId = "";
                        b.inputRoom.setText("");
                    }
                })
                .show();
    }

    /**
     * 房间选择：清单由米家进程在 {@code Home#getRoomList()} 时推过来（见 DeviceListHook）。
     * 选了具体家庭时只列该家庭的房间；没选家庭就列全部（老行为）。
     */
    private void pickRoom() {
        List<String> names = new ArrayList<>();
        List<String> ids = new ArrayList<>();
        String json = ConfigChannel.readHomes(this);
        String homeId = dev.homeId == null ? "" : dev.homeId.trim();
        if (json != null) {
            try {
                JSONArray arr = new JSONArray(json);
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject home = arr.optJSONObject(i);
                    if (home == null) continue;
                    if (!homeId.isEmpty() && !homeId.equals(home.optString("id"))) continue;
                    JSONArray rooms = home.optJSONArray("rooms");
                    if (rooms == null) continue;
                    for (int j = 0; j < rooms.length(); j++) {
                        JSONObject o = rooms.optJSONObject(j);
                        if (o == null) continue;
                        String name = o.optString("name").trim();
                        if (!name.isEmpty() && !names.contains(name)) {
                            names.add(name);
                            ids.add(o.optString("id"));
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
        }
        // 兼容还没推过 homes.json 的老用户：退回旧的扁平 rooms.json
        if (names.isEmpty()) {
            String flat = ConfigChannel.readRooms(this);
            if (flat != null) {
                try {
                    JSONArray arr = new JSONArray(flat);
                    for (int i = 0; i < arr.length(); i++) {
                        JSONObject o = arr.optJSONObject(i);
                        if (o == null) continue;
                        String name = o.optString("name").trim();
                        if (!name.isEmpty() && !names.contains(name)) {
                            names.add(name);
                            ids.add(o.optString("id"));
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
        }
        if (names.isEmpty()) {
            Toasts.show(this, R.string.msg_rooms_empty);
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle(R.string.title_pick_room)
                .setItems(names.toArray(new String[0]), (d, which) -> {
                    dev.roomName = names.get(which);
                    // 程序化回填不触发 TextWatcher（filling 闸），回填后再落 id
                    b.inputRoom.setText(dev.roomName);
                    dev.roomId = ids.get(which) == null ? "" : ids.get(which);
                })
                .show();
    }

    /* ---------- 属性初值区折叠（默认收起，减少长 spec 设备的滑动卡顿） ---------- */

    private boolean propsExpanded = false;

    private void setupPropFold() {
        applyPropFold();
        b.propHeader.setOnClickListener(v -> {
            propsExpanded = !propsExpanded;
            applyPropFold();
        });
    }

    private void applyPropFold() {
        b.propContainer.setVisibility(propsExpanded ? android.view.View.VISIBLE : android.view.View.GONE);
        b.propHint.setVisibility(propsExpanded ? android.view.View.GONE : android.view.View.VISIBLE);
        b.propToggle.setText(propsExpanded
                ? R.string.status_arrow_open : R.string.status_arrow_closed);
        // 首次展开时才真正构建属性行：折叠状态下不渲染，进入页面更快、滑动更流畅
        if (propsExpanded && propRows.isEmpty() && spec != null) rebuildPropRows();
    }

    /* ---------- spec 与属性初值 ---------- */

    private void reloadSpec() {
        spec = SpecRepository.forModel(this, dev.model);
        b.specSummary.setText(spec == null
                ? getString(R.string.msg_spec_missing)
                : SpecRepository.describe(this, dev.model));
        // 折叠时不构建属性行；展开时由 applyPropFold 按需构建
        if (propsExpanded) rebuildPropRows();
    }

    private void rebuildPropRows() {
        filling = true;
        b.propContainer.removeAllViews();
        propRows.clear();
        if (spec != null) {
            // 一次读完全量实时状态，别每个属性都跑一趟 Provider
            Map<String, Object> live = StateBridge.readDevice(this, dev.did);
            List<MiotSpec.Prop> props = spec.editableProps();
            if (props.isEmpty()) props = spec.allProps();
            for (MiotSpec.Prop p : props) {
                Object v = currentValue(p, live);
                RowPropBinding row = PropRows.add(b.propContainer, this, spec, p, v, this::onPropEdited);
                propRows.put(p.key(), row);
            }
        }
        filling = false;
    }

    /** 取值顺序：实时状态 > 配置初值 > spec 默认值 —— 和 Hook 侧 DeviceStateStore.read 一致。*/
    private Object currentValue(MiotSpec.Prop p, Map<String, Object> live) {
        Object v = live.get(p.key());
        if (v != null) return v;
        Object init = dev.initialProps.get(p.key());
        return init != null ? init : spec.defaultValue(p);
    }

    private void onPropEdited(MiotSpec.Prop p, Object value) {
        if (filling) return;
        dev.initialProps.put(p.key(), value);
        StateBridge.writeProp(this, dev.did, p.key(), value);
        RowPropBinding row = propRows.get(p.key());
        if (row != null) row.propValue.setText(PropRows.display(p, value));
    }

    private void fetchSpecOnline() {
        if (dev.model.trim().isEmpty()) {
            Toasts.show(this, R.string.msg_need_model);
            return;
        }
        b.specSummary.setText("正在从 miot-spec.org 取 " + dev.model + " …");
        SpecFetcher.importByModel(this, dev.model.trim(), (ok, model, payload) -> {
            if (!isFinishing() && !isDestroyed()) {
                b.specSummary.setText(ok ? "已导入 spec：" + model + "\n" + SpecRepository.describe(this, dev.model)
                        : "在线导入失败：" + payload);
            }
            if (ok) reloadSpec();
        });
    }

    /* ---------- 保存 ---------- */

    private void save() {
        if (dev.model.trim().isEmpty()) {
            Toasts.show(this, R.string.msg_need_model);
            return;
        }
        // 别名若有硬冲突（撞别的设备名/别名），先提醒并让用户确认，避免喊错设备
        List<String> vals = aliasField == null ? new ArrayList<>()
                : AliasUtil.splitAliases(aliasField.getText().toString());
        final List<AliasUtil.Conflict> hard = new ArrayList<>();
        for (AliasUtil.Conflict c : checkAliasConflicts(vals)) {
            if (!"本机同名".equals(c.kind)) hard.add(c);
        }
        if (!hard.isEmpty()) {
            StringBuilder sb = new StringBuilder();
            for (AliasUtil.Conflict c : hard) sb.append("· ").append(c.detail).append('\n');
            sb.append("继续保存会让这些别名指向不确定，建议改名或返回修改。");
            new AlertDialog.Builder(this)
                    .setTitle("别名与其它设备冲突")
                    .setMessage(sb.toString().trim())
                    .setPositiveButton("仍然保存", (d, w) -> checkForwardThenSave())
                    .setNegativeButton("返回修改", null)
                    .show();
            return;
        }
        checkForwardThenSave();
    }

    /** 保存前预检动作映射：编号写反、目标 did 失效当场提醒，别等喊小爱没反应再回头查。*/
    private void checkForwardThenSave() {
        String fwdDid = dev.extra == null ? null : dev.extra.get(ForwardBridge.K_FORWARD_DID);
        String raw = fwdMapField == null ? null : fwdMapField.getText().toString().trim();
        if (fwdDid == null || fwdDid.trim().isEmpty() || raw == null || raw.isEmpty()) {
            doSave();
            return;
        }
        final List<String> issues = HealthCheck.validateForward(dev, raw,
                HealthCheck.realDidsOf(this), this);
        if (issues.isEmpty()) {
            doSave();
            return;
        }
        StringBuilder sb = new StringBuilder();
        for (String s : issues) sb.append("· ").append(s).append('\n');
        sb.append("\n这些问题会让转发不生效或打错设备，建议先修；仍要保存也可以。");
        new AlertDialog.Builder(this)
                .setTitle("动作映射预检：" + issues.size() + " 处可疑")
                .setMessage(sb.toString().trim())
                .setPositiveButton("仍然保存", (d, w) -> doSave())
                .setNegativeButton("返回修改", null)
                .show();
    }

    /** 真正落库：设备配置 + 语音别名（两份文件）。*/
    private void doSave() {
        dev.model = dev.model.trim();
        // 转发映射 JSON 以输入框为准（用户可能在自动对齐后手改过）
        if (fwdMapField != null) {
            String fwdMap = fwdMapField.getText().toString().trim();
            String fwdDid = dev.extra == null ? null : dev.extra.get(ForwardBridge.K_FORWARD_DID);
            if (fwdDid != null && !fwdDid.trim().isEmpty()) {
                if (fwdMap.isEmpty()) dev.extra.remove(ForwardBridge.K_FORWARD_MAP);
                else dev.extra.put(ForwardBridge.K_FORWARD_MAP, fwdMap);
            }
        }
        if (dev.token.isEmpty() && !Consts.TYPE_ZIGBEE_SUB.equals(dev.type)) dev.token = SimDevice.newToken();
        if (UiBackend.save(this, cfg)) {
            commitAliases(aliasOriginalName);
            commitDefaults(aliasOriginalName);
            Toasts.show(this, R.string.msg_saved);
            setResult(RESULT_OK);
            finish();
        } else {
            Toasts.show(this, R.string.msg_save_failed);
        }
    }
}

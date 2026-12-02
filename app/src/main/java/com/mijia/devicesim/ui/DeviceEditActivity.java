/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-01 14:17:10 +08:00
 */
package com.mijia.devicesim.ui;

import android.content.Intent;
import android.os.Bundle;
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
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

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
import com.mijia.devicesim.core.ConfigChannel;
import com.mijia.devicesim.core.Consts;
import com.mijia.devicesim.core.MiotSpec;
import com.mijia.devicesim.core.SimConfig;
import com.mijia.devicesim.core.SimDevice;
import com.mijia.devicesim.core.SpecFetcher;
import com.mijia.devicesim.core.SpecRepository;
import com.mijia.devicesim.voice.AliasUtil;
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
    /** 选中的真设备型号（对齐要用它的 spec），仅内存态；did/map 落在 dev.extra。*/
    private String fwdRealModel = "";
    private String fwdRealName = "";

    /* 语音别名卡片 */
    private EditText aliasField;
    private TextView aliasConflictText;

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
            Toast.makeText(this, "配置里没有这台设备（可能已被删除）", Toast.LENGTH_SHORT).show();
            finish();
            return;
        }

        setTitle(dev.name.isEmpty() ? dev.did : dev.name);
        b.editDid.setText(dev.did + "　　" + getString(R.string.label_sort) + " " + dev.sort);

        fillIdentityFields();
        setupTypeSpinner();
        setupForwardCard();
        setupAliasCard();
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
        }
        sb.append("alias=").append(aliasField == null ? "" : aliasField.getText().toString()).append('|');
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
                R.array.device_types, android.R.layout.simple_spinner_item);
        a.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        b.spinnerType.setAdapter(a);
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
        return Math.round(android.util.TypedValue.applyDimension(
                android.util.TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()));
    }

    private void toast(String msg) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
    }

    /**
     * 动态构建「米家三方设备映射」卡片：选一台账号里真实存在的设备，自动对齐动作编号。
     * 配置落在 dev.extra 的 forwardDid / forwardMap，随 config.json 一起保存。
     */
    private void setupForwardCard() {
        android.widget.LinearLayout box = b.forwardContainer;
        box.removeAllViews();

        TextView title = new TextView(this);
        title.setText("米家三方设备映射（可选）");
        title.setTextSize(15f);
        title.setTextColor(getColor(R.color.ink));
        box.addView(title);

        TextView intro = new TextView(this);
        intro.setText("把这台假设备的开关/动作转发给账号里一台真实设备执行。"
                + "选好真设备后会自动对齐动作编号，也可在下面手动改。留空不转发。");
        intro.setTextSize(12f);
        intro.setTextColor(getColor(R.color.ink_muted));
        intro.setPadding(0, dp(2), 0, dp(6));
        box.addView(intro);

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
        box.addView(row);

        fwdMapSummary = new TextView(this);
        fwdMapSummary.setTextSize(12f);
        fwdMapSummary.setTextColor(getColor(R.color.ink_muted));
        fwdMapSummary.setPadding(0, dp(6), 0, dp(2));
        box.addView(fwdMapSummary);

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

    /** 从真实设备清单里挑一台转发目标；含「不转发」选项。*/
    private void pickRealDevice() {
        String json = ConfigChannel.readRealDevs(this);
        final List<String> labels = new ArrayList<>();
        final List<String> dids = new ArrayList<>();
        final List<String> models = new ArrayList<>();
        labels.add("（不转发，恢复本地状态）");
        dids.add("");
        models.add("");
        if (json != null) {
            try {
                JSONArray arr = new JSONArray(json);
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.optJSONObject(i);
                    if (o == null) continue;
                    String did = o.optString("did").trim();
                    if (did.isEmpty()) continue;
                    String name = o.optString("name").trim();
                    String model = o.optString("model").trim();
                    dids.add(did);
                    models.add(model);
                    labels.add((name.isEmpty() ? model : name) + "  ·  " + did
                            + (model.isEmpty() ? "" : "\n" + model));
                }
            } catch (Throwable t) {
                toast("真实设备清单解析失败：" + HookMsg(t));
            }
        }
        if (labels.size() == 1) {
            toast("还没读到米家真实设备。请打开米家首页让设备列表刷新一次，再回来选。");
        }
        new AlertDialog.Builder(this)
                .setTitle("选一台米家真设备（转发目标）")
                .setItems(labels.toArray(new String[0]), (d, which) -> {
                    String did = dids.get(which);
                    if (did.isEmpty()) {
                        dev.extra.remove(ForwardBridge.K_FORWARD_DID);
                        dev.extra.remove(ForwardBridge.K_FORWARD_MAP);
                        fwdRealModel = "";
                        fwdRealName = "";
                        fwdMapField.setText("");
                        refreshForwardSummary(null, null);
                        toast("已关闭转发");
                        return;
                    }
                    dev.extra.put(ForwardBridge.K_FORWARD_DID, did);
                    fwdRealModel = models.get(which);
                    fwdRealName = labels.get(which).split("  ·  ")[0];
                    refreshForwardSummary(did, null);
                    autoAlign(did, fwdRealModel);
                })
                .show();
    }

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
        intro.setText("填这台设备的其它叫法，多个用逗号隔开（中英文逗号都行）。"
                + "保存时会自动检查有没有跟别的设备重名，对与小爱喊起来更准。");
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
                Toast.makeText(this, R.string.msg_state_reset, Toast.LENGTH_SHORT).show();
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
            Toast.makeText(this, R.string.msg_homes_empty, Toast.LENGTH_LONG).show();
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
            Toast.makeText(this, R.string.msg_rooms_empty, Toast.LENGTH_LONG).show();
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
            Toast.makeText(this, R.string.msg_need_model, Toast.LENGTH_SHORT).show();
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
            Toast.makeText(this, R.string.msg_need_model, Toast.LENGTH_SHORT).show();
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
            Toast.makeText(this, R.string.msg_saved, Toast.LENGTH_SHORT).show();
            setResult(RESULT_OK);
            finish();
        } else {
            Toast.makeText(this, R.string.msg_save_failed, Toast.LENGTH_SHORT).show();
        }
    }
}

/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-08 15:38:06 +08:00
 */
package com.mijia.devicesim.ui;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.TextView;

import androidx.appcompat.app.AppCompatActivity;

import com.mijia.devicesim.R;
import com.mijia.devicesim.core.ConfigChannel;
import com.mijia.devicesim.core.ConfigRepository;
import com.mijia.devicesim.core.Consts;
import com.mijia.devicesim.core.MiotLabels;
import com.mijia.devicesim.core.MiotSpec;
import com.mijia.devicesim.core.SimConfig;
import com.mijia.devicesim.core.SimDevice;
import com.mijia.devicesim.core.SpecFetcher;
import com.mijia.devicesim.core.SpecRepository;
import com.mijia.devicesim.core.Toasts;
import com.mijia.devicesim.databinding.ActivityShellCommandBinding;

import org.json.JSONArray;
import org.json.JSONObject;

import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * v458：命令生成页。把「模拟设备 / 真设备 + spec 里的属性或动作」翻译成两条可直接粘贴的命令：
 *
 * <pre>
 *   adb shell content call --uri content://com.mijia.devicesim.provider --method control --arg &lt;base64&gt;
 *   adb shell am broadcast -a com.mijia.devicesim.CONTROL -n com.mijia.devicesim/.bridge.ControlReceiver \
 *       --es did 9816517057 --es op set --es key 2:6 --es value true
 * </pre>
 *
 * <p>为什么要给用户生成而不是让用户自己拼：{@code content call --extra} 传不了 JSON（按冒号切段），
 * {@code --arg} 又必须整段 Base64；spec 里的 key 是 siid:piid、值是枚举或区间，人肉拼十次错九次。
 * 这里按 spec 列出可选项，生成的东西拿起来就能跑。发送按钮走的是和脚本同一条 Provider 通道，
 * 顺手用 op=wait 把回执捞回来，方便当场确认。
 */
public class ShellCommandActivity extends AppCompatActivity {

    private static final Charset UTF8 = Charset.forName("UTF-8");
    private static final String URI_BASE = "content://" + Consts.PROVIDER_AUTHORITY;
    private static final String AM_BASE = "adb shell am broadcast -a " + Consts.ACTION_CONTROL
            + " -n " + Consts.MODULE_PACKAGE + "/.bridge.ControlReceiver";

    /** 设备下拉的一行：模拟设备或真设备。*/
    private static final class Dev {
        final String did;
        final String model;
        final String name;
        final boolean sim;

        Dev(String did, String model, String name, boolean sim) {
            this.did = did;
            this.model = model;
            this.name = name;
            this.sim = sim;
        }

        @Override
        public String toString() {
            String tag = sim ? "模拟" : "真机";
            return tag + "：" + name + "（" + did + "）";
        }
    }

    /** 功能下拉的一行：属性或动作。*/
    private static final class Fn {
        final String key;
        final String label;
        final boolean action;
        final MiotSpec.Prop prop;

        Fn(String key, String label, boolean action, MiotSpec.Prop prop) {
            this.key = key;
            this.label = label;
            this.action = action;
            this.prop = prop;
        }

        @Override
        public String toString() {
            return label;
        }
    }

    /** 「功能值」下拉的一行：显示文案 + 真正要下发到命令里的值。*/
    private static final class ValOpt {
        final Object value;
        final String label;

        ValOpt(Object value, String label) {
            this.value = value;
            this.label = label;
        }

        @Override
        public String toString() {
            return label;
        }
    }

    /** 「执行模式」下拉的一行：收起只显示 label，展开时下面带一句 desc。*/
    private static final class ModeOpt {
        final String label;
        final String desc;

        ModeOpt(String label, String desc) {
            this.label = label;
            this.desc = desc;
        }

        @Override
        public String toString() {
            return label;
        }
    }

    /** 执行模式三项，顺序即 currentCommand 里的 0/1/2 下标，不能动。*/
    private static final ModeOpt[] MODES = new ModeOpt[]{
            new ModeOpt("本地状态（只改假设备）",
                    "命令只落在模块自己的模拟状态里，不碰米家/真机。"),
            new ModeOpt("仅真机（只下发）",
                    "不写模拟状态，借米家宿主把同样的属性/动作转发到在模块配置里绑定的真实设备。"),
            new ModeOpt("两边都做",
                    "模拟状态和真设备同时执行。"),
    };

    private ActivityShellCommandBinding b;
    private final List<Dev> devices = new ArrayList<>();
    private final List<Fn> fns = new ArrayList<>();
    /** 程序化回填时会触发监听器，用这个标记避免自己打自己。*/
    private boolean filling;
    /** v463：正在在线取 spec 的型号（同一会话里同一型号只打一次网络）。*/
    private final java.util.Set<String> fetching = new java.util.HashSet<>();
    /** v463：取过但失败/官方库没有的型号，避免每次选中都重扫 7MB 清单。*/
    private final java.util.Set<String> failed = new java.util.HashSet<>();

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        b = ActivityShellCommandBinding.inflate(getLayoutInflater());
        setContentView(b.getRoot());
        setTitle("生成 Shell 命令");

        b.spMode.setAdapter(modeAdapter());
        b.spOp.setAdapter(adapter("set 设置值", "call 调用动作", "toggle 翻转", "reset 恢复初值"));
        // 下拉弹出列表换成模块的白色玻璃弹窗，不再跟系统走默认样式
        b.spDevice.setPopupBackgroundResource(R.drawable.bg_glass_popup);
        b.spMode.setPopupBackgroundResource(R.drawable.bg_glass_popup);
        b.spOp.setPopupBackgroundResource(R.drawable.bg_glass_popup);
        b.spKey.setPopupBackgroundResource(R.drawable.bg_glass_popup);
        b.spValue.setPopupBackgroundResource(R.drawable.bg_glass_popup);

        loadDevices();
        b.spDevice.setOnItemSelectedListener(new SimpleSelect() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                if (filling) return;
                Dev d = position >= 0 && position < devices.size() ? devices.get(position) : null;
                fillDevice(d);
            }
        });

        b.spKey.setOnItemSelectedListener(new SimpleSelect() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                if (filling) return;
                Fn f = position >= 0 && position < fns.size() ? fns.get(position) : null;
                fillFunction(f);
            }
        });

        // v464：功能值下拉。布尔给 true/false，枚举按 spec 的 value-list 动态生成，
        // 数值区间/文本没有可枚举值，退回下面的输入框。
        b.spValue.setOnItemSelectedListener(new SimpleSelect() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                if (!filling) refreshOutput();
            }
        });

        TextWatcher watcher = new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int st, int c, int a) { }
            @Override public void onTextChanged(CharSequence s, int st, int b2, int c) { }
            @Override public void afterTextChanged(Editable s) {
                if (!filling) refreshOutput();
            }
        };
        b.etDid.addTextChangedListener(watcher);
        b.etKey.addTextChangedListener(watcher);
        b.etValue.addTextChangedListener(watcher);
        b.etArgs.addTextChangedListener(watcher);

        b.btnCopyCall.setOnClickListener(v -> copy(b.tvCmd.getText().toString(), "content 命令"));
        b.btnCopyAm.setOnClickListener(v -> copy(b.tvCmdAm.getText().toString(), "广播命令"));
        b.btnDescribe.setOnClickListener(v -> showDescribe());
        b.btnSend.setOnClickListener(v -> sendAndWait());
    }

    /* ---------- 设备与功能列表 ---------- */

    private void loadDevices() {
        devices.clear();
        try {
            ConfigRepository.init(getApplicationContext());
            SimConfig cfg = ConfigRepository.current();
            if (cfg != null && cfg.devices != null) {
                for (SimDevice d : cfg.devices) {
                    if (d == null || !d.enabled || d.did == null || d.did.isEmpty()) continue;
                    String name = d.name == null || d.name.isEmpty() ? d.model : d.name;
                    devices.add(new Dev(d.did, d.model, name, true));
                }
            }
        } catch (Throwable ignored) {
        }
        try {
            JSONArray arr = new JSONArray(String.valueOf(ConfigChannel.readRealDevs(this)));
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String did = o.optString("did", "").trim();
                if (did.isEmpty()) continue;
                String model = o.optString("model", "").trim();
                String name = o.optString("name", "").trim();
                if (name.isEmpty()) name = model.isEmpty() ? did : model;
                devices.add(new Dev(did, model, name, false));
            }
        } catch (Throwable ignored) {
        }
        b.spDevice.setAdapter(adapter(devices.toArray()));
        if (!devices.isEmpty()) fillDevice(devices.get(0));
    }

    private void fillDevice(Dev d) {
        filling = true;
        try {
            fns.clear();
            if (d == null) {
                b.etDid.setText("");
                b.etKey.setText("");
                b.tvHint.setText("没选到设备：请回设备库添加或导入模拟设备后再来。");
                refreshKeysAdapter();
                return;
            }
            b.etDid.setText(d.did);
            // 真设备没有本地 spec 时也允许选「动作」，只是列表为空、无处可选
            b.boxMode.setVisibility(d.sim ? View.VISIBLE : View.GONE);
            // v463：以前只认 forModelOnline 的返回值，可它是同步的——首次没有 spec 时永远给 null，
            // 页面也不会在异步补取完成后刷新，表现就是「功能列表一直是空的」。
            // 现在：本地有就用本地；没有就发起一次在线补取，回来后原地重填当前设备。
            MiotSpec spec = d.model.isEmpty() ? null : SpecRepository.forModel(this, d.model);
            if (spec == null) kickFetch(d);
            if (spec != null) {
                for (MiotSpec.Service s : spec.services) {
                    for (MiotSpec.Prop p : s.properties) {
                        fns.add(new Fn(p.key(), MiotLabels.propLabel(p), false, p));
                    }
                    for (MiotSpec.Action a : s.actions) {
                        fns.add(new Fn(a.key(), "动作 " + a.name() + " " + a.key(), true, null));
                    }
                }
            }
            if (spec != null) {
                b.tvHint.setText("共 " + fns.size() + " 个功能，选中会自动带出 key 与值格式。");
            } else if (!d.model.isEmpty() && fetching.contains(d.model)) {
                b.tvHint.setText("本地没有 " + d.model + " 的 spec，正在在线获取"
                        + "（要拉全量清单约 7MB，稍等）…");
            } else if (!d.model.isEmpty() && failed.contains(d.model)) {
                b.tvHint.setText("取不到 " + d.model + " 的 spec（详见上方提示），功能列表为空；"
                        + "可回设备库重新导入该型号。");
            } else {
                b.tvHint.setText("该型号没有可用 spec（尝试在线取）：功能列表为空，可回设备库重新导入。");
            }
            refreshKeysAdapter();
            if (!fns.isEmpty()) {
                // 默认落在第一个可写属性上：列表按 spec 顺序，1:1 常是只读的 manufacturer，
                // 直接选中它生成的 set 命令必然白跑，用户还得自己往下找。
                int pick = firstWritable();
                b.spKey.setSelection(pick, false);
                fillFunction(fns.get(pick));
            } else {
                b.etKey.setText("");
            }
        } finally {
            filling = false;
            refreshOutput();
        }
    }

    /**
     * v463：本地没 spec 就发起一次在线补取。
     *
     * <p>只在 Activity 存活期间补，不落任何「后台任务」；同一型号成功后
     * SpecFetcher 会写库 + 失效缓存，回调里重填当前设备即可看到功能列表。
     * 失败原因直接写到提示行，避免用户以为页面卡死。
     */
    private void kickFetch(final Dev d) {
        if (d == null || d.model.isEmpty()) return;
        if (fetching.contains(d.model) || failed.contains(d.model)) return;
        fetching.add(d.model);
        SpecFetcher.fetchForModel(this, d.model, (ok, model, payload) -> {
            fetching.remove(d.model);
            if (isFinishing() || isDestroyed()) return;
            if (!ok) {
                failed.add(d.model);
                b.tvHint.setText("取 " + d.model + " 的 spec 失败：" + payload
                        + "。功能列表为空，可回设备库手动导入。");
                return;
            }
            SpecRepository.invalidate(model);
            Dev cur = selectedDevice();
            if (cur != null && d.did.equals(cur.did)) {
                fillDevice(cur);
            }
        });
    }

    private void refreshKeysAdapter() {
        b.spKey.setAdapter(adapter(fns.toArray()));
    }

    /** 第一个可写属性的下标；没有可写属性就退回 0（动作或只读）。*/
    private int firstWritable() {
        for (int i = 0; i < fns.size(); i++) {
            MiotSpec.Prop p = fns.get(i).prop;
            if (p != null && p.writable()) return i;
        }
        return 0;
    }

    /**
     * v464：选中功能后回填 key 与「功能值」。
     *
     * <p>key 只读展示（由功能列表带出，手填容易打错 siid/piid）。
     * 功能值能枚举就出下拉：bool → true/false，枚举 → spec 的 value-list（带中文）；
     * 数值区间、文本这类没有固定可选项的，退回输入框并给出范围提示。
     */
    private void fillFunction(Fn f) {
        if (f == null) {
            b.etKey.setText("");
            b.wrapValue.setVisibility(View.GONE);
            b.etValue.setVisibility(View.VISIBLE);
            return;
        }
        filling = true;
        try {
            b.etKey.setText(f.key);
            b.spOp.setSelection(f.action ? 1 : 0, false);
            boolean enumerable = f.prop != null && (f.prop.isBool() || f.prop.hasValueList());
            List<ValOpt> opts = enumerable ? valueOptions(f.prop) : null;
            if (opts != null && !opts.isEmpty()) {
                b.wrapValue.setVisibility(View.VISIBLE);
                b.etValue.setVisibility(View.GONE);
                b.spValue.setAdapter(adapter(opts.toArray()));
                b.spValue.setSelection(defaultIndex(opts, defaultValue(f.prop)), false);
            } else {
                b.wrapValue.setVisibility(View.GONE);
                b.etValue.setVisibility(View.VISIBLE);
                if (f.prop != null) {
                    b.etValue.setHint(valueHint(f.prop));
                    if (b.etValue.getText().toString().trim().isEmpty()) {
                        Object def = defaultValue(f.prop);
                        b.etValue.setText(def == null ? "" : String.valueOf(def));
                    }
                } else {
                    b.etValue.setHint("动作入参 value（可空）");
                }
            }
            b.boxArgs.setVisibility(f.action ? View.VISIBLE : View.GONE);
        } finally {
            filling = false;
            refreshOutput();
        }
    }

    /** 按属性类型生成「功能值」下拉项：bool 固定两项，枚举取 spec 的 value-list。*/
    private static List<ValOpt> valueOptions(MiotSpec.Prop p) {
        List<ValOpt> out = new ArrayList<>();
        if (p.isBool()) {
            out.add(new ValOpt(Boolean.TRUE, "true"));
            out.add(new ValOpt(Boolean.FALSE, "false"));
            return out;
        }
        for (MiotSpec.ValueUnit vu : p.valueList) {
            out.add(new ValOpt(vu.value, MiotLabels.valueTitle(vu.value, vu.description)));
        }
        return out;
    }

    /** 默认值对应的下拉下标；对不上就选第一项。*/
    private static int defaultIndex(List<ValOpt> opts, Object def) {
        if (def != null) {
            for (int i = 0; i < opts.size(); i++) {
                Object v = opts.get(i).value;
                if (v != null && String.valueOf(v).equals(String.valueOf(def))) return i;
            }
        }
        return 0;
    }

    private static String valueHint(MiotSpec.Prop p) {
        if (p.isBool()) return "true / false";
        if (p.hasValueList()) {
            StringBuilder sb = new StringBuilder("可选：");
            for (MiotSpec.ValueUnit v : p.valueList) {
                sb.append(v.value).append(' ');
            }
            return sb.toString().trim();
        }
        if (p.range != null && p.range.length >= 2) {
            return "范围 " + num(p.range[0]) + " ~ " + num(p.range[1])
                    + (p.range.length > 2 ? " 步进 " + num(p.range[2]) : "");
        }
        if (p.isString()) return "文本";
        return "数值";
    }

    private static Object defaultValue(MiotSpec.Prop p) {
        if (p.isBool()) return Boolean.FALSE;
        if (p.hasValueList() && !p.valueList.isEmpty()) return p.valueList.get(0).value;
        if (p.range != null && p.range.length >= 1) return p.range[0];
        return null;
    }

    /* ---------- 命令拼装 ---------- */

    /** 当前四项拼出来的命令 JSON；填不全返回 null。*/
    private JSONObject currentCommand() {
        try {
            String did = b.etDid.getText().toString().trim();
            String key = b.etKey.getText().toString().trim();
            if (did.isEmpty()) return null;
            int opIdx = b.spOp.getSelectedItemPosition();
            String op = opIdx == 1 ? "call" : opIdx == 2 ? "toggle" : opIdx == 3 ? "reset" : "set";
            if (!"reset".equals(op) && !key.matches("\\d+:\\d+")) return null;

            JSONObject o = new JSONObject();
            o.put("did", did);
            o.put("op", op);
            if (!key.isEmpty()) o.put("key", key);

            Dev d = selectedDevice();
            // 真设备没有 mode 概念；模拟设备按「执行模式」下拉带上 local/forward/both
            if (d != null && !d.sim) {
                // 真设备没有 mode 概念
            } else {
                int modeIdx = b.spMode.getSelectedItemPosition();
                o.put("mode", modeIdx == 1 ? "forward" : modeIdx == 2 ? "both" : "local");
            }

            if ("set".equals(op) || ("call".equals(op))) {
                // v464：能枚举的功能值直接取下拉选中项（布尔/枚举保持原类型），
                // 区间/文本没有可选项时走手填框解析。
                if (b.wrapValue.getVisibility() == View.VISIBLE) {
                    Object sel = b.spValue.getSelectedItem();
                    if (sel instanceof ValOpt) o.put("value", ((ValOpt) sel).value);
                } else {
                    Object value = parseValue(b.etValue.getText().toString().trim());
                    if (value != null) o.put("value", value);
                }
            }
            if ("call".equals(op)) {
                String args = b.etArgs.getText().toString().trim();
                if (args.startsWith("[")) o.put("args", new JSONArray(args));
            }
            return o;
        } catch (Throwable t) {
            return null;
        }
    }

    private Dev selectedDevice() {
        int pos = b.spDevice.getSelectedItemPosition();
        return pos >= 0 && pos < devices.size() ? devices.get(pos) : null;
    }

    private static Object parseValue(String s) {
        if (s == null || s.isEmpty()) return null;
        if ("true".equalsIgnoreCase(s)) return Boolean.TRUE;
        if ("false".equalsIgnoreCase(s)) return Boolean.FALSE;
        try {
            if (s.matches("-?\\d+")) return Long.parseLong(s);
            if (s.matches("-?\\d+\\.\\d+")) return Double.parseDouble(s);
            if (s.startsWith("{") || s.startsWith("[")) return new JSONObject("{\"v\":" + s + "}").opt("v");
        } catch (Throwable ignored) {
        }
        return s;
    }

    private void refreshOutput() {
        JSONObject cmd = currentCommand();
        if (cmd == null) {
            b.tvCmd.setText("把 did / key 填完就会出现命令");
            b.tvCmdAm.setText("");
            return;
        }
        String json = cmd.toString();
        String b64 = android.util.Base64.encodeToString(
                json.getBytes(UTF8), android.util.Base64.NO_WRAP);
        b.tvCmd.setText("adb shell content call --uri " + URI_BASE
                + " --method control --arg " + b64);
        b.tvCmdAm.setText(amCommand(cmd));
    }

    /** 广播版：每个 extra 独立，不受 content call 的冒号切分限制。*/
    private static String amCommand(JSONObject cmd) {
        StringBuilder sb = new StringBuilder(AM_BASE);
        sb.append(" --es did ").append(cmd.optString("did"));
        sb.append(" --es op ").append(cmd.optString("op"));
        if (cmd.has("key")) sb.append(" --es key ").append(cmd.optString("key"));
        if (cmd.has("mode")) sb.append(" --es mode ").append(cmd.optString("mode"));
        Object v = cmd.opt("value");
        if (v != null && v != JSONObject.NULL) {
            sb.append(" --es value ").append(String.valueOf(v));
        }
        if (cmd.has("args")) sb.append(" --es args '").append(cmd.optJSONArray("args")).append('\'');
        return sb.toString();
    }

    /* ---------- 按钮 ---------- */

    private void copy(String text, String what) {
        if (text == null || text.trim().isEmpty()) {
            Toasts.show(this, "还没有生成内容");
            return;
        }
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("mijia-sim-command", text));
            Toasts.show(this, "已复制" + what);
        } catch (Throwable t) {
            Toasts.show(this, "复制失败：" + t);
        }
    }

    /** 走和脚本同一条通道：先 control 拿 seq，再 op=wait 等执行回执。*/
    private void sendAndWait() {
        final JSONObject cmd = currentCommand();
        if (cmd == null) {
            Toasts.show(this, "先选设备、填 key");
            return;
        }
        b.tvAck.setText("发送中…");
        final String json = cmd.toString();
        new Thread(() -> {
            String reply = ConfigChannel.controlResult(ShellCommandActivity.this, json);
            long seq = 0L;
            if (reply != null) {
                try {
                    seq = new JSONObject(reply).optLong("seq", 0L);
                } catch (Throwable ignored) {
                }
            }
            String wait = seq > 0
                    ? ConfigChannel.controlWait(ShellCommandActivity.this, seq, 8000L) : null;
            final String out = "收单：" + String.valueOf(reply) + "\n回执：" + String.valueOf(wait);
            runOnUiThread(() -> b.tvAck.setText(out));
        }, "cmd-wait").start();
    }

    /** describe：把这台设备 spec 派生的属性/动作清单打进下方文本框，方便核对 key。*/
    private void showDescribe() {
        String did = b.etDid.getText().toString().trim();
        if (did.isEmpty()) {
            Toasts.show(this, "先选设备或填 did");
            return;
        }
        b.tvAck.setText("读取功能清单…");
        new Thread(() -> {
            final String out = ConfigChannel.describe(this, did);
            runOnUiThread(() -> b.tvAck.setText(
                    "describe：\n" + (out == null ? "读不到（Provider 不可达或型号无 spec）" : out)));
        }, "cmd-describe").start();
    }

    /* ---------- 小工具 ---------- */

    private ArrayAdapter<Object> adapter(Object... items) {
        // 与设备编辑页同一套 Spinner 皮肤：收起玻璃胶囊 13sp 墨色，展开白底列表
        ArrayAdapter<Object> a = new ArrayAdapter<>(this,
                R.layout.item_spinner_glass, items);
        a.setDropDownViewResource(R.layout.item_spinner_dropdown_glass);
        return a;
    }

    /** 执行模式专用：收起只显示短标签，展开每项下面多一行灰字说明。*/
    private ArrayAdapter<ModeOpt> modeAdapter() {
        return new ArrayAdapter<ModeOpt>(this, R.layout.item_spinner_glass, MODES) {
            @Override
            public View getDropDownView(int position, View convertView, ViewGroup parent) {
                View v = LayoutInflater.from(getContext())
                        .inflate(R.layout.item_spinner_dropdown_desc, parent, false);
                ModeOpt o = getItem(position);
                ((TextView) v.findViewById(R.id.tv_title)).setText(o == null ? "" : o.label);
                ((TextView) v.findViewById(R.id.tv_desc)).setText(o == null ? "" : o.desc);
                return v;
            }
        };
    }

    private static String num(double d) {
        return d == Math.rint(d) ? String.valueOf((long) d) : String.format(Locale.ROOT, "%.2f", d);
    }

    /** 只关心选中事件的点击适配器。*/
    private abstract static class SimpleSelect implements AdapterView.OnItemSelectedListener {
        @Override
        public void onNothingSelected(AdapterView<?> parent) {
        }
    }
}

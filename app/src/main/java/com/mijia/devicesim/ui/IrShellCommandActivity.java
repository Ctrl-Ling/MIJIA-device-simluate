/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-08 16:47:32 +08:00
 */
package com.mijia.devicesim.ui;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.hardware.ConsumerIrManager;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;

import com.mijia.devicesim.R;
import com.mijia.devicesim.core.ConfigChannel;
import com.mijia.devicesim.core.Consts;
import com.mijia.devicesim.core.Toasts;
import com.mijia.devicesim.databinding.ActivityIrShellCommandBinding;

import org.json.JSONArray;
import org.json.JSONObject;

import java.lang.reflect.Method;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * v469：生成红外 shell 命令。
 *
 * <p>万能遥控（Mi Remote）按键时不把红外码存在本地，云端下发的也是加密包，
 * 所以没法从数据库里直接抠出波形。这里换一条路：模块在万能遥控进程里挂住
 * {@code ConsumerIrManager.transmit(int, int[])}，每按一次键就把真实发射的
 * 载波频率与整段脉冲抄下来（见 hook/IrCaptureHook），经 Provider 落到
 * files/ircap.json，本页把它拼成一条可直接执行的命令：
 *
 * <pre>
 *   adb shell service call consumer_ir 2 s16 com.duokan.phone.remotecontroller \
 *       i32 38000 i32 45 i32 4300 i32 4500 ...
 * </pre>
 *
 * <p>参数顺序不是猜的：本机 Android 16 的 IConsumerIrService 签名是
 * {@code transmit(String packageName, int carrierFrequency, int[] pattern)}，
 * Binder 的数组参数按「长度 + 元素」展开，所以要在频率后面补一个 i32 段数。
 * 旧系统没有包名参数，本页会按运行时的接口签名自动选格式。
 */
public class IrShellCommandActivity extends AppCompatActivity {

    /** 一段抓到的波形。*/
    private static final class Cap {
        final int freq;
        final int[] pattern;
        final long time;

        Cap(int freq, int[] pattern, long time) {
            this.freq = freq;
            this.pattern = pattern;
            this.time = time;
        }

        String label(int index) {
            return "#" + (index + 1) + " · " + String.format(Locale.ROOT, "%.1f", freq / 1000f)
                    + " kHz · " + pattern.length + " 段 · " + clock(time);
        }

        static String clock(long t) {
            return new SimpleDateFormat("HH:mm:ss", Locale.ROOT).format(new Date(t));
        }
    }

    private ActivityIrShellCommandBinding b;
    private final List<Cap> caps = new ArrayList<>();
    /** 程序化回填时别触发选中回调。*/
    private boolean filling;
    /** 一次抓都没抓到过时，把「作用域可能没勾」的提示亮出来。*/
    private boolean everEmpty = true;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        b = ActivityIrShellCommandBinding.inflate(getLayoutInflater());
        setContentView(b.getRoot());
        setTitle("生成红外Shell命令");

        b.spCap.setPopupBackgroundResource(R.drawable.bg_glass_popup);
        b.spCap.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                if (!filling) showSelected();
            }

            @Override
            public void onNothingSelected(AdapterView<?> parent) {
            }
        });

        b.btnOpenRemote.setOnClickListener(v -> openRemote());
        b.btnRefresh.setOnClickListener(v -> {
            Toasts.show(this, "正在读抓码…");
            refresh();
        });
        b.btnClear.setOnClickListener(v -> confirmClear());
        b.btnCopy.setOnClickListener(v -> copy(b.tvCmd.getText().toString()));
        b.btnTest.setOnClickListener(v -> testSend());
    }

    @Override
    protected void onResume() {
        super.onResume();
        // 从万能遥控按完键回来，自动把新抓到的码读进来，不用再点一次刷新
        refresh();
    }

    /* ---------- 读取抓码 ---------- */

    private void refresh() {
        new Thread(() -> {
            final String json = ConfigChannel.providerGet(
                    getApplicationContext(), Consts.CALL_GET_IRCAP, null);
            final List<Cap> parsed = parse(json);
            runOnUiThread(() -> apply(parsed, json));
        }, "ir-cap-read").start();
    }

    private static List<Cap> parse(String json) {
        List<Cap> out = new ArrayList<>();
        if (json == null || json.trim().isEmpty()) return out;
        try {
            JSONArray arr = new JSONArray(json);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                int freq = o.optInt("freq", 0);
                JSONArray p = o.optJSONArray("pattern");
                if (freq <= 0 || p == null || p.length() == 0) continue;
                int[] pattern = new int[p.length()];
                boolean bad = false;
                for (int k = 0; k < p.length(); k++) {
                    pattern[k] = p.optInt(k, -1);
                    if (pattern[k] < 0) {
                        bad = true;
                        break;
                    }
                }
                if (bad) continue;
                out.add(new Cap(freq, pattern, o.optLong("t", 0L)));
            }
        } catch (Throwable ignored) {
        }
        return out;
    }

    private void apply(List<Cap> parsed, String raw) {
        if (isFinishing() || isDestroyed()) return;
        caps.clear();
        // 最新的排最上面：刚按的那一下通常就是用户想复刻的
        for (int i = parsed.size() - 1; i >= 0; i--) caps.add(parsed.get(i));

        filling = true;
        try {
            if (caps.isEmpty()) {
                b.spCap.setAdapter(adapter("还没有抓到的码，先去万能遥控按一下"));
                b.spCap.setSelection(0, false);
            } else {
                Object[] items = new Object[caps.size()];
                for (int i = 0; i < caps.size(); i++) items[i] = caps.get(i).label(i);
                b.spCap.setAdapter(adapter(items));
                b.spCap.setSelection(0, false);
            }
        } finally {
            filling = false;
        }
        showSelected();

        if (!caps.isEmpty()) {
            everEmpty = false;
            b.tvScope.setText("抓码通道：已收到 " + caps.size() + " 段。列表最多保留 "
                    + IRCAP_MAX + " 段，新的挤掉最旧的。");
        } else if (everEmpty) {
            b.tvScope.setText("抓码通道：暂无数据。LSPosed 作用域里要有「万能遥控」；"
                    + "勾完要强制停止万能遥控再重开，旧进程不会加载新钩子。");
        }
    }

    private void showSelected() {
        Cap c = selected();
        if (c == null) {
            b.tvDetail.setText("选一段码，下面就会出现它的参数和命令。");
            b.tvCmd.setText("还没有可生成的命令");
            b.tvResult.setText("");
            return;
        }
        StringBuilder detail = new StringBuilder();
        detail.append("载波 ").append(c.freq).append(" Hz（")
                .append(String.format(Locale.ROOT, "%.1f", c.freq / 1000f)).append(" kHz）\n");
        detail.append("段数 ").append(c.pattern.length).append(" · 估算时长 ")
                .append(String.format(Locale.ROOT, "%.2f", durationMs(c.pattern) / 1000f)).append(" 秒\n");
        detail.append("抓取时间 ").append(new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT)
                .format(new Date(c.time))).append('\n');
        detail.append("波形前 12 段：");
        int n = Math.min(12, c.pattern.length);
        for (int i = 0; i < n; i++) {
            if (i > 0) detail.append(", ");
            detail.append(c.pattern[i]);
        }
        if (c.pattern.length > n) detail.append(", …");
        b.tvDetail.setText(detail.toString());
        b.tvCmd.setText(command(c));
        b.tvResult.setText("");
    }

    private Cap selected() {
        int pos = b.spCap.getSelectedItemPosition();
        return pos >= 0 && pos < caps.size() ? caps.get(pos) : null;
    }

    /* ---------- 生成命令 ---------- */

    /** 脉冲总时长（微秒）。红外波形的脉冲就是「亮/灭」交替的微秒数。*/
    private static long durationMs(int[] pattern) {
        long sum = 0L;
        for (int v : pattern) sum += v;
        return sum / 1000L;
    }

    private static String command(Cap c) {
        StringBuilder sb = new StringBuilder("adb shell service call consumer_ir 2 ");
        if (needsPackageArg()) {
            // 本机 Android 16 的服务接口是 transmit(String packageName, int freq, int[] pattern)
            sb.append("s16 ").append(Consts.IR_REMOTE_PACKAGE).append(' ');
        }
        sb.append("i32 ").append(c.freq);
        sb.append(" i32 ").append(c.pattern.length);
        for (int v : c.pattern) sb.append(" i32 ").append(v);
        return sb.toString();
    }

    /**
     * 服务接口到底要不要包名参数：直接看运行时 IConsumerIrService 的 Proxy 签名，
     * 比按 SDK_INT 猜可靠（各家 ROM 的移植进度不一样）。反射被拦时退回按版本判断。
     */
    private static boolean needsPackageArg() {
        try {
            Class<?> proxy = Class.forName("android.hardware.IConsumerIrService$Stub$Proxy");
            boolean sawTransmit = false;
            for (Method m : proxy.getDeclaredMethods()) {
                if (!"transmit".equals(m.getName())) continue;
                sawTransmit = true;
                Class<?>[] ps = m.getParameterTypes();
                if (ps.length == 3 && ps[0] == String.class) return true;
            }
            if (sawTransmit) return false;
        } catch (Throwable ignored) {
        }
        return Build.VERSION.SDK_INT >= 34;
    }

    /* ---------- 按钮 ---------- */

    private void copy(String text) {
        if (text == null || text.trim().isEmpty() || text.startsWith("还没有")) {
            Toasts.show(this, "先选一段抓到的码");
            return;
        }
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("mijia-ir-command", text));
            Toasts.show(this, "已复制红外命令");
        } catch (Throwable t) {
            Toasts.show(this, "复制失败：" + t);
        }
    }

    /** 本机试发：模块自己申请了 TRANSMIT_IR（普通权限，装包即给），不经过 shell。*/
    private void testSend() {
        final Cap c = selected();
        if (c == null) {
            Toasts.show(this, "先选一段抓到的码");
            return;
        }
        b.tvResult.setText("试发中…");
        new Thread(() -> {
            String out;
            try {
                ConsumerIrManager ir = (ConsumerIrManager) getSystemService(Context.CONSUMER_IR_SERVICE);
                if (ir == null) {
                    out = "本机没有红外服务";
                } else if (!ir.hasIrEmitter()) {
                    out = "本机没有红外发射器";
                } else {
                    ir.transmit(c.freq, c.pattern);
                    out = "已发射：载波 " + c.freq + " Hz，" + c.pattern.length + " 段，"
                            + String.format(Locale.ROOT, "%.2f", durationMs(c.pattern) / 1000f) + " 秒";
                }
            } catch (Throwable t) {
                out = "发射失败：" + t;
            }
            final String text = out;
            runOnUiThread(() -> {
                if (!isFinishing() && !isDestroyed()) b.tvResult.setText(text);
            });
        }, "ir-test-send").start();
    }

    private void openRemote() {
        try {
            Intent i = getPackageManager().getLaunchIntentForPackage(Consts.IR_REMOTE_PACKAGE);
            if (i == null) {
                Toasts.show(this, "没找到万能遥控，先装一个");
                return;
            }
            startActivity(i);
        } catch (Throwable t) {
            Toasts.show(this, "打不开万能遥控：" + t);
        }
    }

    private void confirmClear() {
        if (caps.isEmpty()) {
            Toasts.show(this, "列表本来就是空的");
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle("清空抓码列表")
                .setMessage("会把已经抓到的 " + caps.size() + " 段波形全部删掉，删了只能回万能遥控重新按。")
                .setPositiveButton("清空", (d, w) -> {
                    new Thread(() -> {
                        ConfigChannel.providerPut(getApplicationContext(),
                                Consts.CALL_CLEAR_IRCAP, null, null);
                        runOnUiThread(() -> {
                            Toasts.show(this, "已清空");
                            refresh();
                        });
                    }, "ir-cap-clear").start();
                })
                .setNegativeButton(R.string.action_cancel, null)
                .show();
    }

    /* ---------- 小工具 ---------- */

    private static final int IRCAP_MAX = 40;

    private ArrayAdapter<Object> adapter(Object... items) {
        ArrayAdapter<Object> a = new ArrayAdapter<>(this, R.layout.item_spinner_glass, items);
        a.setDropDownViewResource(R.layout.item_spinner_dropdown_glass);
        return a;
    }
}

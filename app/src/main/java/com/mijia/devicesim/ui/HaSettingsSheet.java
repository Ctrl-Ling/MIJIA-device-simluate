/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-18 02:48:00 +08:00
 */
package com.mijia.devicesim.ui;

import android.app.Activity;
import androidx.appcompat.app.AlertDialog;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.appcompat.widget.SwitchCompat;
import androidx.core.content.ContextCompat;

import com.mijia.devicesim.core.Bg;
import com.mijia.devicesim.R;
import com.mijia.devicesim.bridge.HaBridge;
import com.mijia.devicesim.core.ConfigChannel;
import com.mijia.devicesim.core.ConfigRepository;
import com.mijia.devicesim.core.HaHealth;
import com.mijia.devicesim.core.SimConfig;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.function.Consumer;

/**
 * HA 连接设置弹窗 + 手动同步的等待逻辑。
 *
 * <p>v505 从 {@code MainActivity} 抽出来：这一整块（弹窗构建、连接测试、投递同步、
 * 每 800ms 回读调用流水）自成闭环，只依赖 Activity、配置对象和三个「保存后要做的事」的回调，
 * 放在主界面里既占长度也难单独改。搬出来以后 {@code MainActivity} 少了 230 行，
 * 首页那一行点击变成调用本类。
 */
public final class HaSettingsSheet {

    private final Activity act;
    private final SimConfig cfg;
    private final Runnable persist;
    /** 静默保存（同步按钮用：不弹「已保存」，内部自己 resequence）。*/
    private final Runnable saveQuiet;
    private final Runnable refresh;

    private HaSettingsSheet(Activity act, SimConfig cfg,
                            Runnable persist, Runnable saveQuiet, Runnable refresh) {
        this.act = act;
        this.cfg = cfg;
        this.persist = persist;
        this.saveQuiet = saveQuiet;
        this.refresh = refresh;
    }

    /**
     * 弹出设置页。
     *
     * @param persist   「保存」按钮：落盘 + Toast（主界面负责备份与 Provider 通知）
     * @param saveQuiet 同步按钮：落盘但不弹 Toast（内部已 resequence，保证 did 号是最新的）
     * @param refresh   刷新首页状态卡
     */
    public static void show(Activity act, SimConfig cfg,
                            Runnable persist, Runnable saveQuiet, Runnable refresh) {
        if (act == null || cfg == null) return;
        new HaSettingsSheet(act, cfg, persist, saveQuiet, refresh).show();
    }

    private void show() {
        // v555：和「更多开关」共用白玻璃设置壳，底部按钮不再交给系统 AlertDialog 画。
        View shell = LayoutInflater.from(act).inflate(R.layout.dialog_settings_shell, null, false);
        ((TextView) shell.findViewById(R.id.settings_title)).setText(R.string.ha_settings_title);
        TextView subtitle = shell.findViewById(R.id.settings_subtitle);
        subtitle.setText(R.string.ha_settings_subtitle);
        subtitle.setVisibility(View.VISIBLE);
        LinearLayout box = shell.findViewById(R.id.settings_content);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(0, Ui.dp(act, Ui.SPACE_SM), 0, 0);

        // 开关风格跟模块全局一致（浅灰关 / 主色绿开），不用系统 CheckBox 方框
        SwitchCompat on = new SwitchCompat(act);
        on.setText(R.string.ha_switch_enable);
        Ui.textSize(on, 14f);
        on.setTextColor(ContextCompat.getColor(act, R.color.ink));
        on.setChecked(cfg.haEnabled);
        on.setPadding(0, Ui.dp(act, Ui.SPACE_M), 0, Ui.dp(act, Ui.SPACE_M));
        box.addView(on);

        // v534：同步健康度常驻一行 —— 以前只有点「测试连接」才知道 HA 掉没掉
        TextView healthLine = hint("", 12f, 0, Ui.dp(act, Ui.SPACE_M));
        box.addView(healthLine);
        refreshHealth(healthLine);

        EditText url = field(box, "HA 地址", "http://192.168.1.10:8123",
                cfg.haBaseUrl, InputType.TYPE_TEXT_VARIATION_URI);
        EditText token = field(box, "长期访问令牌", "HA → 个人资料 → 安全 → 长期访问令牌",
                cfg.haToken, InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        EditText poll = field(box, "轮询间隔（毫秒，基础值）", "1500",
                String.valueOf(cfg.haPollMs > 0 ? cfg.haPollMs : 1500L), InputType.TYPE_CLASS_NUMBER);
        // v561：以前这一格只写「轮询间隔」，用户填 500 会以为熄屏也 0.5 秒刷一次。
        // 实际还有两档硬编码下限，这里把「填的值只是基础频率」讲明白。
        TextView pollHint = hint("填的是基础频率，下限 500 毫秒。实际不会比这更快，只会更慢："
                + "息屏时最慢 10 秒一次，一台设备都没参与 HA 时退到 60 秒一次；"
                + "HA 连续失败还会按 3/10/30/60 秒退避。", 12f, Ui.dp(act, Ui.SPACE_XS), Ui.dp(act, Ui.SPACE_S));
        pollHint.setTextColor(Ui.DIM_COLOR);
        box.addView(pollHint);

        // 测试连接：用输入框当前值直测，不依赖米家进程里的全局 token
        TextView testHint = hint("测试连接（用上方地址与令牌，无需先保存）", 13f, Ui.dp(act, Ui.SPACE_XL), Ui.dp(act, Ui.SPACE_XS));
        box.addView(testHint);
        Button btnTest = pillButton("测试连接");
        box.addView(btnTest);
        TextView testResult = hint("200=通 · 401=令牌错 · 连不上=地址/网络问题", 12f, Ui.dp(act, Ui.SPACE_S), Ui.dp(act, Ui.SPACE_S));
        box.addView(testResult);
        // v560：明文 HTTP 说明。HA 内网地址基本都是 http://，拦不掉也不该拦，但得说清风险
        TextView plainHint = hint("用 http:// 时地址、令牌和状态都在局域网里明文传输（含令牌）；"
                + "建议只在内网使用，不要把 8123 端口映射到公网，外网请走 HTTPS 反向代理。",
                12f, Ui.dp(act, Ui.SPACE_S), Ui.dp(act, Ui.SPACE_S));
        plainHint.setTextColor(Ui.DIM_COLOR);
        box.addView(plainHint);
        btnTest.setOnClickListener(v -> {
            btnTest.setEnabled(false);
            final String u = url.getText().toString().trim();
            final String t = token.getText().toString().trim();
            testResult.setText("正在测试…");
            testResult.setTextColor(Ui.DIM_COLOR);
            Bg.io("ha-state-sync", () -> {
                final HaBridge.TestResult r = HaBridge.testConnection(u, t);
                act.runOnUiThread(() -> {
                    btnTest.setEnabled(true);
                    testResult.setText(r.detail);
                    testResult.setTextColor(r.ok ? Ui.OK_COLOR : Ui.ERR_COLOR);
                    refreshHealth(healthLine);
                });
            });
        });

        // 手动同步所有 HA 映射设备：真正的拉取在米家进程做（回写要落那份内存状态机），
        // 这里只投递请求号，再回读流水。
        TextView syncHint = hint("同步 HA 设备状态（把所有已映射设备从 HA 拉一遍当前值，"
                + "用于 HA 侧改过状态后立即对齐）", 13f, Ui.dp(act, 16), Ui.dp(act, Ui.SPACE_XS));
        box.addView(syncHint);
        Button btnSync = pillButton("立即同步 HA 设备状态");
        box.addView(btnSync);
        TextView syncResult = hint(act.getString(R.string.ha_sync_hint),
                12f, Ui.dp(act, Ui.SPACE_S), Ui.dp(act, Ui.SPACE_S));
        box.addView(syncResult);
        btnSync.setOnClickListener(v -> {
            if (!on.isChecked()) {
                syncResult.setText(R.string.ha_need_enable);
                syncResult.setTextColor(Ui.ERR_COLOR);
                return;
            }
            // 先把输入框里的地址/令牌落盘，否则米家进程还在用旧配置拉取
            applyFields(on, url, token, poll);
            saveQuiet.run();

            boolean ok = ConfigRepository.requestHaSync(act);
            if (ok) {
                syncResult.setText(R.string.ha_syncing);
                syncResult.setTextColor(Ui.DIM_COLOR);
                refresh.run();
                awaitHaSyncResult(syncResult, healthLine);
            } else {
                syncResult.setText(R.string.ha_sync_fail);
                syncResult.setTextColor(Ui.ERR_COLOR);
            }
        });

        final AlertDialog dlg = new AlertDialog.Builder(act).setView(shell).create();
        shell.findViewById(R.id.settings_cancel).setOnClickListener(v -> dlg.dismiss());
        TextView neutral = shell.findViewById(R.id.settings_neutral);
        neutral.setText("清空");
        neutral.setVisibility(View.VISIBLE);
        neutral.setOnClickListener(v -> {
            cfg.haEnabled = false;
            cfg.haBaseUrl = "";
            cfg.haToken = "";
            cfg.haPollMs = 1500L;
            persist.run();
            dlg.dismiss();
        });
        shell.findViewById(R.id.settings_save).setOnClickListener(v -> {
            applyFields(on, url, token, poll);
            persist.run();
            dlg.dismiss();
        });
        Ui.styleGlassDialog(act, dlg, shell);
        dlg.show();
    }

    /**
     * 读流水里的健康条目并刷到那一行；读不到就是「未知」，不报错。
     *
     * <p>v571：原来直接在主线程 {@code readCallLog} 再解析 —— 打开设置弹窗、点完「测试连接」、
     * 手动同步成功后各来一次，日志一多就是三处卡顿。改走 {@link CallLogCache}。</p>
     */
    private void refreshHealth(final TextView out) {
        String hit = CallLogCache.peek();
        if (hit != null) {
            applyHealth(out, hit);
            return;
        }
        out.setText("同步健康度：" + act.getString(R.string.msg_loading));
        CallLogCache.load(act, raw -> {
            if (act.isFinishing()) return;
            applyHealth(out, raw);
        });
    }

    private void applyHealth(TextView out, String rawLog) {
        HaHealth.Status st = HaHealth.read(System.currentTimeMillis(), rawLog);
        out.setText(HaHealth.describe(st));
        out.setTextColor(st.known && !st.ok ? Ui.ERR_COLOR : Ui.DIM_COLOR);
    }

    private void applyFields(SwitchCompat on, EditText url, EditText token, EditText poll) {
        cfg.haEnabled = on.isChecked();
        cfg.haBaseUrl = url.getText().toString().trim();
        cfg.haToken = token.getText().toString().trim();
        try {
            cfg.haPollMs = Math.max(500L, Long.parseLong(poll.getText().toString().trim()));
        } catch (Exception ignored) {
            cfg.haPollMs = 1500L;
        }
    }

    private void awaitHaSyncResult(final TextView out, final TextView health) {
        awaitHaSync(act, System.currentTimeMillis(), hit -> {
            if (hit != null) {
                out.setText(act.getString(R.string.ha_sync_done, hit));
                out.setTextColor(Ui.OK_COLOR);
                refresh.run();
                CallLogCache.invalidate();   // 刚跑完一轮同步，别让 2 秒缓存把旧健康度端回来
                refreshHealth(health);
            } else {
                out.setText(R.string.ha_sync_delivered);
                out.setTextColor(Ui.WARN_COLOR);
            }
        });
    }

    /**
     * 手动同步结果回读：每 800ms 读一次调用流水，最多 8 次（约 6 秒）。
     *
     * <p>米家进程执行完会写一条 {@code REFRESH/ui-manual}（成功写 {@code changed=N 项}，
     * 失败写原因）。读不到不报错 —— 米家没在跑时请求会躺在 config 里等它下次起来消费。
     * 菜单入口（超时静默）和对话框入口（超时给提示）共用它，行为差异由回调决定。
     */
    public static void awaitHaSync(final Activity act, final long issuedAt, final Consumer<String> cb) {
        if (act == null || cb == null) return;
        final int[] tries = {0};
        final Handler h = new Handler(Looper.getMainLooper());
        final Runnable[] tick = new Runnable[1];
        tick[0] = new Runnable() {
            @Override
            public void run() {
                if (act.isFinishing()) return;
                tries[0]++;
                // v571：这一拍原来是主线程跨进程读整份流水，8 拍就是 8 次卡顿。
                // 现在每拍丢到后台读，结果回主线程再决定要不要继续。
                Bg.io("ha-sync-poll", () -> {
                    final String hit = findRefreshEntry(act, issuedAt);
                    act.runOnUiThread(() -> {
                        if (act.isFinishing()) return;
                        if (hit != null) {
                            cb.accept(hit);
                            return;
                        }
                        if (tries[0] >= 8) {
                            cb.accept(null);
                            return;
                        }
                        h.postDelayed(tick[0], 800L);
                    });
                });
            }
        };
        h.postDelayed(tick[0], 800L);
    }

    /** 在调用流水里找一条不早于 issuedAt-2s 的 REFRESH/ui-manual，返回可读结果。*/
    private static String findRefreshEntry(Activity act, long issuedAt) {
        try {
            String raw = ConfigChannel.readCallLog(act);
            if (raw == null || raw.isEmpty()) return null;
            JSONArray arr = new JSONArray(raw);
            long floor = issuedAt - 2000L;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                if (!HaBridge.REFRESH_KEY_UI_MANUAL.equals(o.optString("key"))) continue;
                if (o.optLong("ts") < floor) continue;
                String outVal = o.optString("out", "");
                long ms = o.optLong("ms", 0L);
                return outVal + (ms > 0 ? "（" + ms + "ms）" : "");
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private EditText field(LinearLayout box, String label, String hint, String value, int inputType) {
        TextView t = new TextView(act);
        t.setText(label);
        Ui.textSize(t, 13f);
        t.setPadding(0, Ui.dp(act, Ui.SPACE_L), 0, Ui.dp(act, Ui.SPACE_XS));
        box.addView(t);
        EditText e = new UiInput(act);
        e.setHint(hint);
        e.setInputType(inputType);
        if (value != null) e.setText(value);
        box.addView(e);
        return e;
    }

    private TextView hint(String text, float size, int pt, int pb) {
        TextView t = new TextView(act);
        t.setText(text);
        Ui.textSize(t, size);
        t.setTextColor(Ui.NOTE_COLOR);
        t.setPadding(0, pt, 0, pb);
        return t;
    }

    /** 药丸按钮：统一由 {@link Ui#pillButton} 构建（v532）。*/
    private Button pillButton(String text) {
        return Ui.pillButton(act, text);
    }

}

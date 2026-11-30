/*
 * Author: WorkBuddy
 * Last Modified At: 2026-11-29 12:35:00 +08:00
 */
package com.mijia.devicesim.ui;

import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;

import com.mijia.devicesim.core.ConfigChannel;
import com.mijia.devicesim.core.ConfigRepository;
import com.mijia.devicesim.core.Consts;
import com.mijia.devicesim.core.SimConfig;
import com.mijia.devicesim.voice.VoiceAutoGen;
import com.mijia.devicesim.voice.VoiceRuleStore;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * 语音指令表可视化：把 voice.json 里每条口令翻译成「喊什么 → 做什么」的人话对照，
 * 并显示 Hook 实测记录（ASR 抓到文本 / VOICE 命中下发），让使用者一眼看出
 * 哪些口令能用、以及为什么某条口令没生效。
 *
 * <p>纯代码构建 UI，不额外加 layout 资源，减少改动面。
 */
public class VoiceRulesActivity extends AppCompatActivity {

    private static final int C_BG = Color.parseColor("#F5F6F8");
    private static final int C_TEXT = Color.parseColor("#222222");
    private static final int C_SUB = Color.parseColor("#666666");
    private static final int C_ACCENT = Color.parseColor("#2E7D32");
    private static final int C_WARN = Color.parseColor("#C62828");

    private LinearLayout mList;
    private TextView mDiagText;
    private final Handler mUi = new Handler(Looper.getMainLooper());
    private final Runnable mDiagPoll = new Runnable() {
        @Override
        public void run() {
            if (mDiagText != null) fillDiagnosis(mDiagText);
            mUi.postDelayed(this, 1500L);
        }
    };

    @Override
    protected void onResume() {
        super.onResume();
        render(); // 回到页面就重画，喊话后切回来能看到最新记录
        mUi.postDelayed(mDiagPoll, 1500L); // 停留在本页时每 1.5s 刷新诊断区
    }

    @Override
    protected void onPause() {
        super.onPause();
        mUi.removeCallbacks(mDiagPoll); // 离开页面停掉轮询，别空转
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setTitle("语音指令表");

        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(C_BG);
        mList = new LinearLayout(this);
        mList.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(14);
        mList.setPadding(pad, pad, pad, pad);
        mList.setLayoutParams(new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        sv.addView(mList);
        setContentView(sv);
        // 渲染交给 onResume 统一做（它紧跟 onCreate 之后调用），避免画两遍
    }

    /** 重新读取并渲染（口令表可能在「生成」或喊话后变化）。*/
    private void render() {
        mList.removeAllViews();

        // ---- 顶部：操作栏 ----
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        Button btnRefresh = button("刷新");
        btnRefresh.setOnClickListener(v -> render());
        Button btnGen = button("重新生成指令表");
        btnGen.setOnClickListener(v -> regenerate());
        bar.addView(btnRefresh, weight(1f));
        bar.addView(btnGen, weight(1f));
        LinearLayout.LayoutParams barLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        barLp.bottomMargin = dp(10);
        bar.setLayoutParams(barLp);
        mList.addView(bar);

        VoiceRuleStore.Config cfg = VoiceRuleStore.read(this);

        // ---- 状态卡 ----
        LinearLayout card = card();
        TextView title = text("状态", 16, true, C_TEXT);
        card.addView(title);
        card.addView(text(line("启用", cfg.enabled ? "是" : "否"), 14, false, C_TEXT));
        card.addView(text(line("口令条数", String.valueOf(cfg.rules.size())), 14, false, C_TEXT));
        card.addView(text(line("配置来源", sourceName(cfg.source)), 14, false, C_TEXT));
        card.addView(text(line("模糊匹配", "开（同音错字 / 中文数字 / 少字容错；开与关、温度数字严格区分）"),
                14, false, C_TEXT));
        card.addView(text(line("HA 连接", haStatus()), 14, false, C_TEXT));
        card.addView(text("文件：/data/local/tmp/mijia_devicesim/voice.json", 12, false, C_SUB));
        mList.addView(card);

        // ---- 实测诊断 ----
        mList.addView(section("实测诊断（喊话后看这里）"));
        LinearLayout diag = card();
        mDiagText = text("", 14, false, C_TEXT);
        mDiagText.setLineSpacing(dp(2), 1.15f);
        diag.addView(mDiagText);
        mList.addView(diag);
        fillDiagnosis(mDiagText);

        // ---- 口令→效果对照 ----
        // 同名温度规则合并展示：4 房间 × 4 温度原本 16 张卡刷屏，
        // 按「房间空调」聚成 4 张，每张列出可用温度，清爽很多。
        java.util.LinkedHashMap<String, java.util.List<VoiceRuleStore.Rule>> tempGroups =
                new java.util.LinkedHashMap<>();
        for (VoiceRuleStore.Rule r : cfg.rules) {
            if (!r.valid()) continue;
            if ("climate.set_temperature".equals(r.service)) {
                java.util.List<VoiceRuleStore.Rule> g = tempGroups.get(r.entityId);
                if (g == null) { g = new java.util.ArrayList<>(); tempGroups.put(r.entityId, g); }
                g.add(r);
            }
        }
        java.util.Set<String> mergedEntities = new java.util.HashSet<>(tempGroups.keySet());

        mList.addView(section("口令 → 效果对照（" + cfg.rules.size() + " 条口令，按设备合并）"));
        if (cfg.rules.isEmpty()) {
            LinearLayout empty = card();
            empty.addView(text("还没有口令表。点上方「重新生成指令表」，"
                    + "或在菜单里点「生成语音指令表」。", 14, false, C_WARN));
            mList.addView(empty);
        } else {
            // 先输出合并后的温度组
            for (java.util.Map.Entry<String, java.util.List<VoiceRuleStore.Rule>> e : tempGroups.entrySet()) {
                mList.addView(tempGroupCard(e.getKey(), e.getValue()));
            }
            // 再输出其余单条规则（跳过已合并的温度）
            for (VoiceRuleStore.Rule r : cfg.rules) {
                if (!r.valid()) continue;
                if (mergedEntities.contains(r.entityId)
                        && "climate.set_temperature".equals(r.service)) continue;
                mList.addView(ruleCard(r));
            }
        }
    }

    /** 一组同设备温度规则 = 一张卡：喊「主卧空调 22/24/26/28 度」→ 设到对应温度。*/
    private LinearLayout tempGroupCard(String entityId, java.util.List<VoiceRuleStore.Rule> group) {
        LinearLayout c = card();
        // 标题：从第一条口令里抽出房间名（去掉末尾温度数字），如「主卧空调」
        String room = roomFromPhrase(group.get(0).phrase);
        c.addView(text("喊「" + room + " XX 度」", 15, true, C_ACCENT));
        StringBuilder temps = new StringBuilder();
        java.util.List<Integer> vals = new java.util.ArrayList<>();
        for (VoiceRuleStore.Rule r : group) {
            Integer v = tempValue(r);
            if (v != null && !vals.contains(v)) vals.add(v);
        }
        java.util.Collections.sort(vals);
        for (Integer v : vals) {
            if (temps.length() > 0) temps.append(" / ");
            temps.append(v);
        }
        c.addView(text("  → 空调设到 " + temps + " 度（说哪个温度就设哪个）", 14, false, C_TEXT));
        c.addView(text("  共 " + vals.size() + " 档温度　实体：" + entityId, 12, false, C_SUB));
        return c;
    }

    /** 口令「主卧空调22度」→「主卧空调」；抽不出则原样返回。*/
    private String roomFromPhrase(String phrase) {
        if (phrase == null) return "空调";
        String p = phrase.trim();
        int idx = -1;
        for (int i = 0; i < p.length(); i++) {
            char ch = p.charAt(i);
            if (ch >= '0' && ch <= '9') { idx = i; break; }
        }
        return idx > 0 ? p.substring(0, idx) : p;
    }

    /** 从规则 payload 取温度值。*/
    private Integer tempValue(VoiceRuleStore.Rule r) {
        try {
            Object t = r.payload.opt("temperature");
            if (t == null) t = r.payload.opt("temp");
            if (t instanceof Number) return ((Number) t).intValue();
            if (t != null) return Integer.valueOf(String.valueOf(t));
        } catch (Throwable ignored) {
        }
        return null;
    }

    /** 一条规则 = 一张小卡：大字口令 + 人话效果 + 实体 id。*/
    private LinearLayout ruleCard(VoiceRuleStore.Rule r) {
        LinearLayout c = card();
        TextView phrase = text("喊「" + r.phrase + "」", 15, true, C_ACCENT);
        c.addView(phrase);
        c.addView(text("  → " + describe(r), 14, false, C_TEXT));
        c.addView(text("  实体：" + r.entityId, 12, false, C_SUB));
        return c;
    }

    /** 把 service + entityId + payload 翻译成人话。*/
    private String describe(VoiceRuleStore.Rule r) {
        String svc = r.service;
        try {
            if ("switch.turn_on".equals(svc)) return "打开 " + human(r.entityId);
            if ("switch.turn_off".equals(svc)) return "关闭 " + human(r.entityId);
            if ("climate.set_temperature".equals(svc)) {
                Object t = r.payload.opt("temperature");
                if (t == null) t = r.payload.opt("temp");
                return "空调设到 " + (t == null ? "?" : t) + " 度";
            }
            if ("climate.set_hvac_mode".equals(svc)) {
                Object m = r.payload.opt("hvac_mode");
                if (m == null) m = r.payload.opt("mode");
                return "空调模式设为 " + modeCn(String.valueOf(m));
            }
            if ("select.select_option".equals(svc)) {
                Object o = r.payload.opt("option");
                return human(r.entityId) + " 设为 " + (o == null ? "?" : o);
            }
            if ("number.set_value".equals(svc)) {
                Object v = r.payload.opt("value");
                return human(r.entityId) + " 设为 " + (v == null ? "?" : v);
            }
            if ("fan.set_percentage".equals(svc)) {
                Object p = r.payload.opt("percentage");
                return human(r.entityId) + " 风速 " + (p == null ? "?" : p) + "%";
            }
            if ("fan.set_speed".equals(svc)) {
                Object p = r.payload.opt("speed");
                return human(r.entityId) + " 风速设为 " + (p == null ? "?" : p);
            }
            if ("vacuum.start".equals(svc)) return "扫地机开始清扫";
            if ("vacuum.stop".equals(svc)) return "扫地机停止清扫";
            if ("vacuum.return_to_base".equals(svc)) return "扫地机回充";
            if ("button.press".equals(svc)) return human(r.entityId) + " 按一下（定位）";
        } catch (Throwable ignored) {
        }
        String payload = r.payload == null || r.payload.length() == 0 ? "" : " " + r.payload.toString();
        return svc + " → " + r.entityId + payload;
    }

    /** 实体 id 去掉 domain 前缀、下划线转空格，读起来像名字。*/
    private String human(String entityId) {
        String s = entityId == null ? "" : entityId;
        int dot = s.indexOf('.');
        if (dot >= 0) s = s.substring(dot + 1);
        return s.replace('_', ' ').trim();
    }

    private String modeCn(String m) {
        if (m == null) return "?";
        switch (m) {
            case "cool": return "制冷";
            case "heat": return "制热";
            case "dry": return "除湿";
            case "fan_only": return "送风";
            case "auto": return "自动";
            case "off": return "关闭";
            default: return m;
        }
    }

    /** 读实测调用流水，过滤语音相关记录，给出诊断结论。*/
    private void fillDiagnosis(TextView tv) {
        StringBuilder sb = new StringBuilder();
        int asr = 0, voice = 0, ok = 0, noHa = 0, failed = 0, fuzzy = 0;
        try {
            String raw = ConfigChannel.readCallLog(this);
            JSONArray arr = new JSONArray(TextUtils.isEmpty(raw) ? "[]" : raw);
            SimpleDateFormat fmt = new SimpleDateFormat("HH:mm:ss", Locale.getDefault());
            int shown = 0;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String op = o.optString("op", "");
                if (!"ASR".equals(op) && !"VOICE".equals(op) && !"VOICEGEN".equals(op)) continue;
                if ("ASR".equals(op)) {
                    asr++;
                    if (o.optString("out", "").contains("（")) fuzzy++; // 归一化/模糊命中会在 out 里标注方式
                }
                if ("VOICE".equals(op)) {
                    voice++;
                    String out = o.optString("out", "");
                    if (out.startsWith("HTTP 2")) ok++;
                    else if (out.contains("未配置 HA")) noHa++;
                    else failed++;
                }
                if (shown >= 12) continue;
                shown++;
                String t = fmt.format(new Date(o.optLong("ts", System.currentTimeMillis())));
                String in = o.optString("in", "");
                String out = o.optString("out", "");
                sb.append(t).append(" ").append(op).append("  “")
                        .append(in).append("” → ").append(out).append("\n");
            }
        } catch (Throwable t) {
            sb.append("（读取诊断记录失败：").append(t).append("）\n");
        }

        String verdict;
        int color;
        if (asr == 0) {
            verdict = "✗ 没抓到任何语音文本。八成是 LSPosed 没勾小爱 / 装完没重启小爱 / "
                    + "你喊话时用的不是被 Hook 的那个小爱进程。";
            color = C_WARN;
        } else if (voice == 0) {
            verdict = "⚠ Hook 抓到文本了，但没有命中口令。看下面候选文本，"
                    + "确认喊的话包含口令表里的词（如「除醛仪智能模式」）。";
            color = C_WARN;
        } else if (noHa > 0 && ok == 0) {
            verdict = "✗ 口令命中了，但小爱进程读不到 HA 配置（" + noHa + " 次「未配置 HA」）。"
                    + "本版已修复：VoiceBridge 改为走 Provider 读取 HA 地址。请覆盖安装后，"
                    + "点一次「重启小爱/米家」再测。";
            color = C_WARN;
        } else if (ok > 0) {
            verdict = "✓ 已成功下发 HA " + ok + " 次。若设备没反应，去 HA 看实体状态和 HA 连接设置。";
            color = C_ACCENT;
        } else {
            verdict = "⚠ 命中 " + voice + " 次，但下发都失败（" + failed + " 次）。"
                    + "检查 HA 地址/令牌和 HA 是否可达。";
            color = C_WARN;
        }
        tv.setText(verdict + "\n\n抓到文本 " + asr + " 次 / 命中 " + voice
                + " 次 / 下发成功 " + ok + " 次 / 其中模糊命中 " + fuzzy + " 次\n\n"
                + (sb.length() == 0 ? "（暂无语音记录，先对小爱说一句口令再回来看）" : sb.toString()));
        tv.setTextColor(color);
    }

    private void regenerate() {
        Toast.makeText(this, "正在生成，请稍候…", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            final int[] n = {-2};
            try {
                n[0] = VoiceAutoGen.generateAndInstall(this);
            } catch (Throwable ignored) {
            }
            final int count = n[0];
            mUi.post(() -> {
                String msg = count > 0 ? "已生成 " + count + " 条口令"
                        : (count == -1 ? "生成失败：配置未就绪" : "生成失败：没有设备配置");
                Toast.makeText(this, msg, Toast.LENGTH_LONG).show();
                render();
            });
        }, "voice-view-gen").start();
    }

    // ---------- UI 辅助 ----------

    private String line(String k, String v) {
        return k + "：" + v;
    }

    private String sourceName(String source) {
        if (Consts.SOURCE_ROOT.equals(source)) return "root 文件";
        if (Consts.SOURCE_PROVIDER.equals(source)) return "模块配置（Provider）";
        if (Consts.SOURCE_MIRROR.equals(source)) return "进程镜像";
        return "无";
    }

    private String haStatus() {
        try {
            SimConfig cfg = ConfigRepository.current();
            String base = cfg == null ? null : cfg.haBaseUrl;
            if (!TextUtils.isEmpty(base)) return "已配置 " + base;
            // 兜底：老用户手动 push 的 ha.json
            String file = ConfigChannel.rootFile("ha.json");
            if (!TextUtils.isEmpty(file)) return "已配置（ha.json）";
            return "未配置（口令能命中但无法下发）";
        } catch (Throwable t) {
            return "未知";
        }
    }

    private LinearLayout card() {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setBackgroundColor(Color.WHITE);
        int p = dp(12);
        c.setPadding(p, p, p, p);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(10);
        c.setLayoutParams(lp);
        return c;
    }

    private TextView section(String title) {
        TextView tv = text(title, 15, true, C_SUB);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(4);
        lp.bottomMargin = dp(8);
        tv.setLayoutParams(lp);
        return tv;
    }

    private TextView text(String s, int sp, boolean bold, int color) {
        TextView tv = new TextView(this);
        tv.setText(s);
        tv.setTextSize(sp);
        tv.setTextColor(color);
        tv.getPaint().setFakeBoldText(bold);
        tv.setGravity(Gravity.START);
        return tv;
    }

    private Button button(String s) {
        Button b = new Button(this);
        b.setText(s);
        b.setTextSize(13);
        return b;
    }

    private LinearLayout.LayoutParams weight(float w) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, w);
        lp.rightMargin = dp(6);
        return lp;
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}

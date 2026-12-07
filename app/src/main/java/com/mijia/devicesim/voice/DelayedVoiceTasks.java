/*
 * Author: WorkBuddy
 * Last Modified At: 2026-12-04 16:00:00 +08:00
 */
package com.mijia.devicesim.voice;

import android.content.Context;

import com.mijia.devicesim.core.ConfigChannel;
import com.mijia.devicesim.core.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 语音延时任务：把「30分钟后关闭次卧空调」这类说法拆成时长 + 普通语音口令，
 * 并把待执行任务写进 root 目录下的 delayedtasks.json。
 *
 * <p>小爱进程负责解析和登记，米家进程 {@link com.mijia.devicesim.bridge.DelayedVoiceRunner}
 * 负责到点执行 HA 服务。两个进程都读同一份 root 文件，MIUI 拦不住；
 * 米家进程常驻，所以杀掉小爱也不会丢任务。
 */
public final class DelayedVoiceTasks {

    private DelayedVoiceTasks() {
    }

    private static final String TAG = "VoiceDelay";
    public static final String FILE = "delayedtasks.json";
    private static final int MAX_TASKS = 50;

    /** 解析出来的时长 + 剩余口令。*/
    public static final class Delay {
        public final int minutes;
        public final String rest;
        public final String label;

        Delay(int minutes, String rest, String label) {
            this.minutes = minutes;
            this.rest = rest;
            this.label = label;
        }
    }

    // 句首时长：「半小时后」「25分钟后」「两个小时后」「十分钟后」「一刻钟后」
    private static final Pattern LEADING_DELAY = Pattern.compile(
            "^\\s*(?:小爱同学\\s*[，,、]?\\s*)?(?:帮我\\s*)?(半|一刻钟|一刻|[0-9零一二三四五六七八九十百两]+)\\s*(个)?\\s*(小时|分钟|分|时)?(钟)?\\s*(之?后|以后)?\\s*");

    /** 返回 null 表示这句话没有可识别的句首时长。*/
    public static Delay parse(String text) {
        if (text == null) return null;
        Matcher m = LEADING_DELAY.matcher(text);
        if (!m.find()) return null;
        String num = m.group(1);
        String unit = m.group(3);
        int minutes;
        if ("半".equals(num)) {
            if (unit == null) return null;
            minutes = ("小时".equals(unit) || "时".equals(unit)) ? 30 : 1;
        } else if ("一刻".equals(num) || "一刻钟".equals(num)) {
            minutes = 15;
        } else {
            int n = number(num);
            if (n <= 0 || unit == null) return null;
            minutes = ("小时".equals(unit) || "时".equals(unit)) ? n * 60 : n;
        }
        if (minutes <= 0 || minutes > 60 * 24) return null;
        String rest = text.substring(m.end()).trim();
        if (rest.length() < 2) return null;
        String label = minutes % 60 == 0
                ? (minutes / 60) + "小时" : minutes + "分钟";
        return new Delay(minutes, rest, label);
    }

    /** 中文数字（含「两」「半」由调用方处理）与阿拉伯数字转 int。*/
    private static int number(String s) {
        if (s == null || s.isEmpty()) return -1;
        if (s.matches("[0-9]+")) {
            try { return Integer.parseInt(s); } catch (Throwable t) { return -1; }
        }
        int total = 0;
        int cur = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '十' || c == '百') {
                int unit = c == '十' ? 10 : 100;
                cur = cur == 0 ? unit : cur * unit;
                total += cur;
                cur = 0;
            } else {
                int d = digit(c);
                if (d < 0) return -1;
                cur = d;
            }
        }
        total += cur;
        return total;
    }

    private static int digit(char c) {
        switch (c) {
            case '零': case '〇': return 0;
            case '一': return 1;
            case '二': case '两': return 2;
            case '三': return 3;
            case '四': return 4;
            case '五': return 5;
            case '六': return 6;
            case '七': return 7;
            case '八': return 8;
            case '九': return 9;
            default: return -1;
        }
    }

    /** 登记一条延时任务；同一句口令 + 同一到期时间（5 秒内）只登记一次。*/
    public static boolean enqueue(Context ctx, String phrase, String actionPhrase,
                                  String service, String entityId, JSONObject payload, int minutes) {
        if (ctx == null || service == null || entityId == null || minutes <= 0) return false;
        try {
            JSONArray arr = read(ctx);
            long now = System.currentTimeMillis();
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                if (actionPhrase.equals(o.optString("actionPhrase", ""))
                        && Math.abs(now + minutes * 60000L - o.optLong("executeAt", 0L)) < 5000L) {
                    Log.v(TAG + " 重复延时任务，跳过: " + phrase);
                    return true;
                }
            }
            JSONObject task = new JSONObject();
            task.put("id", String.valueOf(now) + "-" + (int) (Math.random() * 100000));
            task.put("createdAt", now);
            task.put("executeAt", now + minutes * 60000L);
            task.put("minutes", minutes);
            task.put("phrase", phrase == null ? "" : phrase);
            task.put("actionPhrase", actionPhrase == null ? "" : actionPhrase);
            task.put("service", service.trim());
            task.put("entityId", entityId.trim());
            task.put("payload", payload == null ? new JSONObject() : payload);
            arr.put(task);
            while (arr.length() > MAX_TASKS) arr.remove(0);
            boolean ok = write(ctx, arr);
            Log.v(TAG + " 登记延时任务 " + ok + ": " + minutes + "分钟后 " + actionPhrase
                    + " -> " + service + " " + entityId);
            return ok;
        } catch (Throwable t) {
            Log.w(TAG + " 登记失败: " + t);
            return false;
        }
    }

    /**
     * v407：读取顺序 Provider → root 文件兜底。
     * 小爱/米家进程都是普通 uid，写不了 root 目录，所以正常路径只有 Provider 一份；
     * root 兜底只服务「用户自己 adb 放文件」的调试场景。
     */
    public static JSONArray read(Context ctx) {
        JSONArray arr = new JSONArray();
        String raw = ConfigChannel.readDelayTasks(ctx);
        if (raw == null || raw.trim().isEmpty()) raw = ConfigChannel.rootFile(FILE);
        if (raw == null || raw.trim().isEmpty()) return arr;
        try {
            JSONArray parsed = new JSONArray(raw);
            for (int i = 0; i < parsed.length(); i++) {
                JSONObject o = parsed.optJSONObject(i);
                if (o != null && o.optLong("executeAt", 0L) > 0L) arr.put(o);
            }
        } catch (Throwable t) {
            Log.v(TAG + " 任务文件解析失败，按空处理: " + t);
        }
        return arr;
    }

    /** v407：Provider 主通道（先写 .tmp 再 rename 由 Provider 内部保证原子）。*/
    public static boolean write(Context ctx, JSONArray arr) {
        String json = arr.toString();
        if (ConfigChannel.writeDelayTasks(ctx, json)) return true;
        // root 兜底：仅 adb/root 环境写得动，普通进程会静默失败，不影响主通道。
        File dir = ConfigChannel.rootDir();
        try {
            if (!dir.isDirectory() && !dir.mkdirs()) return false;
            File dst = new File(dir, FILE);
            File tmp = new File(dir, FILE + ".tmp");
            FileOutputStream out = new FileOutputStream(tmp);
            try {
                out.write(json.getBytes("UTF-8"));
                out.flush();
            } finally {
                out.close();
            }
            if (dst.exists() && !dst.delete()) return false;
            return tmp.renameTo(dst);
        } catch (Throwable t) {
            Log.w(TAG + " 写任务文件失败: " + t);
            return false;
        }
    }

    /** 小爱说「取消延时任务」时清空待执行队列。*/
    public static int clear(Context ctx) {
        try {
            JSONArray arr = read(ctx);
            int n = arr.length();
            write(ctx, new JSONArray());
            return n;
        } catch (Throwable t) {
            return 0;
        }
    }
}

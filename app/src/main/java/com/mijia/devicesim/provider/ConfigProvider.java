/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-08 16:41:58 +08:00
 */
package com.mijia.devicesim.provider;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.Binder;
import android.os.Bundle;
import android.os.Process;

import com.mijia.devicesim.core.ConfigChannel;
import com.mijia.devicesim.core.ConfigPreference;
import com.mijia.devicesim.core.Consts;
import com.mijia.devicesim.core.HomeLaunch;
import com.mijia.devicesim.core.Log;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStreamReader;
import java.io.FileOutputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.Charset;
import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 配置的唯一落地点，跑在本模块进程里。所有数据都是 UTF-8 JSON 文件：
 * <pre>
 *   files/config.json          设备清单（唯一数据源）
 *   files/state.json           每台假设备的属性实时值
 *   files/specs/&lt;model&gt;.json   型号 MIoT spec 库
 *   files/report.json          钩子命中报告（Hook 层写，界面读）
 *   files/calllog.json         最近控制调用记录（Hook 层写，界面读）
 *   files/rooms.json           米家真实房间清单（米家进程写，界面读）
 *   files/homes.json           米家家庭+房间清单，按家庭分组（米家进程写，界面读）
 *   files/realdevs.json        米家真实已配设备清单 did/model/name（米家进程写，界面读）
 *   files/voicecmd.json        语音命中后的本地米家转发命令（小爱进程写，米家进程读并执行）
 *   files/cmd.json             v457 shell 控制命令（模块侧写，米家进程 CmdExecutor 执行）
 *   files/cmdack.json          v457 控制命令回执（米家进程写，界面/脚本读）
 *   files/removed.json         米家侧已删除的模拟设备 did 墓碑（米家写、界面读后清理）
 *   files/history.json         属性历史（按 did 分组的秒级采样，界面回放）
 *   files/ircap.json           万能遥控发射的真实红外波形（载波+脉冲，万能遥控进程写，界面读）
 * </pre>
 * 写入后 notifyChange，米家进程里注册的 ContentObserver 立刻重载，不需要重编模块或杀进程。
 */
public class ConfigProvider extends ContentProvider {

    private static final Charset UTF8 = Charset.forName("UTF-8");
    private static final String FILE_CONFIG = "config.json";
    private static final String FILE_STATE = "state.json";
    private static final String FILE_REPORT = "report.json";
    private static final String FILE_CALLLOG = "calllog.json";
    private static final String FILE_ROOMS = "rooms.json";
    private static final String FILE_HOMES = "homes.json";
    private static final String FILE_REALDEVS = "realdevs.json";
    private static final String FILE_VOICE = "voice.json";
    private static final String FILE_VOICECMD = "voicecmd.json";
    /** v457：shell 控制命令与回执。*/
    private static final String FILE_CMD = "cmd.json";
    private static final String FILE_CMDACK = "cmdack.json";
    /** v407：小爱语音延时任务队列。*/
    private static final String FILE_DELAYTASKS = "delaytasks.json";
    private static final String FILE_REMOVED = "removed.json";
    /** v685：本地场景登记表的镜像（米家进程写、界面侧备份/还原读写）。*/
    private static final String FILE_SCENES = "scenes.json";
    private static final String FILE_HISTORY = "history.json";
    /** v558：属性历史改成 append-only 行日志，一行一个采样点。*/
    private static final String FILE_HISTORY_LOG = "history.log";
    /** v469：万能遥控按键抓到的红外波形（hook/IrCaptureHook 写，界面读）。*/
    private static final String FILE_IRCAP = "ircap.json";
    private static final String DIR_SPECS = "specs";
    /** v642：自定义设备图标的 URI 段（{@code content://…/icon/<id>}）与磁盘目录（files/icons）。*/
    private static final String PATH_ICON = "icon";
    private static final String DIR_ICON = "icons";
    /** 单个 Blob 上限：spec 最大也就几百 KB，1MB 足够，超出直接拒绝而不是截断。*/
    private static final int MAX_BYTES = 2 * 1024 * 1024;

    /**
     * 白名单：只有这些进程可以读写本 Provider。
     * config.json 里带 HA 长期令牌，exported="true" 又不能关（米家/小爱在各自进程里跨进程调用），
     * 所以在入口按 callingUid 校验，堵住手机上任意 App 读写配置。
     * 米家 + 小爱四个包与 Consts.VOICE_PACKAGES 完全一致，避免语音链路被挡在门外。
     */
    private static final String[] TRUSTED_PACKAGES = {
            "com.mijia.devicesim",          // 模块自身（管理界面 / 生成口令表）
            Consts.TARGET_PACKAGE,          // com.xiaomi.smarthome 米家注入 + 上报房间
            "com.miui.voiceassist",         // 超级小爱：读口令表 + HA 配置
            "com.miui.voiceassistProxy",    // 超级小爱 Proxy
            "com.xiaomi.voiceassistant",    // 小爱备用进程
            "com.xiaomi.mibrain.speech",    // 小爱语音备用进程
            Consts.IR_REMOTE_PACKAGE,       // v469 万能遥控：抓码写 ircap.json
            "com.android.shell"             // adb shell 调试通道
    };

    /** 调用方是不是「system uid 且不是本进程」（本进程读写配置不需要脱敏）。*/
    private static boolean isSystemUidCaller() {
        try {
            int uid = Binder.getCallingUid();
            return uid == 1000 && uid != Process.myUid();
        } catch (Throwable t) {
            return false;
        }
    }

    /** 把配置里的 HA 长期令牌抹成空串，其它字段原样保留。解析失败就整份不返回（宁缺勿泄）。*/
    private static String redactHaToken(String json) {
        if (json == null || json.trim().isEmpty()) return json;
        try {
            JSONObject o = new JSONObject(json);
            if (!o.has("haToken")) return json;
            o.put("haToken", "");
            return o.toString();
        } catch (Throwable t) {
            Log.w("配置脱敏失败，按空返回: " + t);
            return null;
        }
    }

    /** 入口鉴权：同进程直接放行；跨进程按 uid 反查包名比对白名单。*/
    private boolean callerTrusted(String method) {
        try {
            int uid = Binder.getCallingUid();
            if (uid == Process.myUid()) return true;
            // MIUI 的系统应用（如超级小爱）可能跑在 system uid 而非独立 uid，
            // 放行以免白名单漏包打断已验证的语音链路；系统 UID 应用本身已是高信任级。
            //
            // v558 窄化：system uid 只放行读取与运行时数据写入，不再放行整份配置写入。
            // 配置里带 haToken / haUrl，任意以 uid 1000 运行的进程都能改写它，等于把
            // 长期令牌的写权限摊给了所有系统进程；而 super 小爱只要读口令表、写 voicecmd.json，
            // 不需要替用户改设备清单。写配置只有模块自己的界面该做（同进程已直接放行）。
            if (uid == 1000) {
                if (Consts.CALL_PUT_CONFIG.equals(method)) {
                    Log.w("Provider 拒绝 system uid 写整份配置");
                    return false;
                }
                return true;
            }
            String[] pkgs = getContext() == null ? null
                    : getContext().getPackageManager().getPackagesForUid(uid);
            if (pkgs != null) {
                for (String p : pkgs) {
                    for (String t : TRUSTED_PACKAGES) {
                        if (t.equals(p)) return true;
                    }
                }
            }
            Log.w("Provider 拒绝未授权调用 uid=" + uid + " method=" + method
                    + " pkgs=" + (pkgs == null ? "null" : Arrays.toString(pkgs)));
            return false;
        } catch (Throwable t) {
            Log.w("Provider 鉴权异常，拒绝 " + method + ": " + t);
            return false;
        }
    }

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public String getType(Uri uri) {
        String path = uri == null ? null : uri.getPath();
        if (path != null && path.startsWith("/" + PATH_ICON + "/")) return "image/webp";
        return "application/json";
    }

    /**
     * v642：把自定义设备图标（{@code content://…/icon/<id>}）递给米家进程的图片加载器。
     *
     * <p>为什么走 Provider：米家读的是它自己 uid 能访问的路径，模块私有目录里的
     * {@code files/icons} 它读不到；{@code file://} 直接被 SELinux 挡回，只有跨进程
     * 的文件描述符这条路是通的，而且本 Provider 已经在入口按 callingUid 做过白名单，
     * 不会把图标目录开放给手机上任意 App。
     *
     * <p>只放行读：mode 含写标志直接拒绝。
     */
    @Override
    public android.os.ParcelFileDescriptor openFile(Uri uri, String mode)
            throws java.io.FileNotFoundException {
        String path = uri == null ? null : uri.getPath();
        if (path == null || !path.startsWith("/" + PATH_ICON + "/")) {
            throw new java.io.FileNotFoundException("未知路径: " + path);
        }
        boolean write = mode != null && (mode.contains("w") || mode.contains("a")
                || mode.contains("t"));
        if (write) throw new java.io.FileNotFoundException("图标只读: " + mode);
        if (!callerTrusted("openFile:" + path)) {
            throw new java.io.FileNotFoundException("调用方未授权: " + path);
        }
        String id = path.substring(path.lastIndexOf('/') + 1);
        File f = new File(new File(getContext().getFilesDir(), DIR_ICON), id + ".webp");
        if (!f.isFile()) throw new java.io.FileNotFoundException("没有这张图标: " + f);
        return android.os.ParcelFileDescriptor.open(f,
                android.os.ParcelFileDescriptor.MODE_READ_ONLY);
    }

    /** 老 API 的加载器走这个入口（openFile 是它的默认实现，这里显式转发一下更直观）。*/
    @Override
    public android.content.res.AssetFileDescriptor openAssetFile(Uri uri, String mode)
            throws java.io.FileNotFoundException {
        android.os.ParcelFileDescriptor pfd = openFile(uri, mode);
        return pfd == null ? null : new android.content.res.AssetFileDescriptor(pfd, 0, -1);
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) {
        String path = uri.getPath();
        MatrixCursor cursor = new MatrixCursor(new String[]{"path", "payload"});
        if (!callerTrusted("query:" + path)) return cursor;
        if (Consts.PATH_SPEC.equals(path)) {
            for (String model : listSpecModels()) cursor.addRow(new Object[]{model, null});
            return cursor;
        }
        cursor.addRow(new Object[]{path, read(fileForSpecOrPlain(path, uri))});
        return cursor;
    }

    /** 整段 JSON 就是载荷的方法：允许用 --arg 传入，绕开 content 命令按冒号切 --extra 的限制。*/
    private static boolean isJsonArgMethod(String method) {
        return Consts.CALL_PUT_CONFIG.equals(method)
                || Consts.CALL_PUT_STATE.equals(method)
                || Consts.CALL_PUT_CMD.equals(method)
                || Consts.CALL_PUT_CMDACK.equals(method)
                || Consts.CALL_CONTROL.equals(method)
                || Consts.CALL_PUT_IRCAP.equals(method);
    }

    @Override
    public Bundle call(String method, String arg, Bundle extras) {
        Bundle reply = new Bundle();
        if (!callerTrusted(method)) {
            // 不返回任何 payload；写入方拿到 ok=false，读取方拿到 null 后走 root/镜像兜底
            reply.putBoolean(ConfigChannel.EXTRA_OK, false);
            return reply;
        }
        String payload = extras == null ? null : extras.getString(ConfigChannel.EXTRA_PAYLOAD);
        // v457：adb shell 的 `content` 命令用 ":" 切 --extra，JSON 里满屏冒号（含 "siid:piid"），
        // 走 --extra 一律 Binding not well formed。这些「整段 JSON 就是载荷」的方法统一支持 --arg，
        // 脚本里写 --arg '{"did":"...","key":"2:1"}' 即可。
        if (payload == null && isJsonArgMethod(method)) payload = arg;
        // v457：adb shell 里 JSON 的引号会被宿主 shell 吃掉，脚本最稳的写法是把整条命令
        // Base64 编码后放 --arg（字母数字 +/= 不含引号冒号，一路不会被拆）。这里自动解码。
        if (payload != null && isJsonArgMethod(method) && !payload.trim().startsWith("{")) {
            try {
                byte[] raw = android.util.Base64.decode(payload.trim(), android.util.Base64.DEFAULT);
                payload = new String(raw, UTF8);
            } catch (Throwable ignored) {
                // 不是 Base64 就按原样交给下面校验，返回坏 JSON 错误
            }
        }
        try {
            switch (method == null ? "" : method) {
                case Consts.CALL_PING:
                    reply.putString(ConfigChannel.EXTRA_PAYLOAD, "1");
                    break;
                case Consts.CALL_PUT_PROBE: {
                    // v675：配置读不到时，必须能分清是「Provider 写不进去」还是「读的路径不对」。
                    // 这里只写一个几十字节的探针文件，失败时把异常原样带回去给界面显示。
                    String probe = extras == null ? null
                            : extras.getString(ConfigChannel.EXTRA_PAYLOAD);
                    String err = probeWrite(probe);
                    reply.putBoolean(ConfigChannel.EXTRA_OK, err == null);
                    reply.putString(ConfigChannel.EXTRA_PAYLOAD, err == null ? "ok" : err);
                    break;
                }
                case Consts.CALL_GET_CONFIG: {
                    String cfgJson = read(FILE_CONFIG);
                    // v559：uid 1000（system / 超级小爱）能读整份配置，但读回来的 HA 长期令牌
                    // 是全模块最敏感的东西 —— 它等于 HA 的完全访问权，而 system uid 是所有
                    // 系统进程共用的一张通行证。读取侧同样抹掉，跟 v558 的写侧窄化对齐。
                    // 真需要令牌的地方（模块界面、米家进程内的 HaBridge）都在自己进程里
                    // 走 ConfigRepository，不经过这里。
                    if (isSystemUidCaller()) cfgJson = redactHaToken(cfgJson);
                    reply.putString(ConfigChannel.EXTRA_PAYLOAD, cfgJson);
                    break;
                }
                case Consts.CALL_PUT_CONFIG: {
                    // v678：整份配置的最后一道闸。米家进程（uid 白名单里有 com.xiaomi.smarthome）
                    // 冷启动读不到配置时内存里是 0 台，它的卡片大小钩子照样会 save 一次 ——
                    // 那次写入以前会把整份 15 台写成 0 台，顺手把镜像是也盖掉。
                    // 这里直接按「盘上这份」比：非强制时，「0 台」不许覆盖「有设备」的配置。
                    boolean force = extras != null
                            && extras.getBoolean(Consts.EXTRA_FORCE_EMPTY, false);
                    int incoming = ConfigPreference.deviceCount(payload);
                    int existing = ConfigPreference.deviceCount(read(FILE_CONFIG));
                    if (!force && incoming == 0 && existing > 0) {
                        Log.w("Provider 拒绝用 0 台覆盖盘上的 " + existing + " 台（调用方 uid="
                                + android.os.Binder.getCallingUid() + "）");
                        ConfigChannel.notePutBlockedEmpty(existing);
                        reply.putBoolean(ConfigChannel.EXTRA_OK, false);
                        reply.putString(ConfigChannel.EXTRA_PAYLOAD, "blocked-empty:" + existing);
                        break;
                    }
                    reply.putBoolean(ConfigChannel.EXTRA_OK, write(FILE_CONFIG, payload));
                    notify(Consts.PATH_CONFIG);
                    break;
                }
                case Consts.CALL_MERGE_CONFIG: {
                    // v678：米家进程（宿主）不再整份覆盖配置，只提交「它改动的设备」。
                    // 合并 base=盘上这份，在 Provider 内部读-改-写，宿主永远没法把清单写少。
                    reply.putBoolean(ConfigChannel.EXTRA_OK, mergeConfig(payload));
                    notify(Consts.PATH_CONFIG);
                    break;
                }
                case Consts.CALL_GET_STATE:
                    reply.putString(ConfigChannel.EXTRA_PAYLOAD, read(FILE_STATE));
                    break;
                case Consts.CALL_PUT_STATE:
                    reply.putBoolean(ConfigChannel.EXTRA_OK, write(FILE_STATE, payload));
                    notify(Consts.PATH_STATE);
                    break;
                case Consts.CALL_GET_SPEC: {
                    // 第 22 轮：带上「这份 spec 到底怎么了」，客户端才敢决定能不能清镜像。
                    boolean[] failed = new boolean[1];
                    String specJson = readSpec(arg, failed);
                    reply.putString(ConfigChannel.EXTRA_SPEC_STATE, specJson != null
                            ? ConfigChannel.SPEC_STATE_PRESENT
                            : (failed[0] ? ConfigChannel.SPEC_STATE_FAILED
                                         : ConfigChannel.SPEC_STATE_ABSENT));
                    reply.putString(ConfigChannel.EXTRA_PAYLOAD, specJson);
                    break;
                }
                case Consts.CALL_PUT_SPEC:
                    reply.putBoolean(ConfigChannel.EXTRA_OK, writeSpec(arg, payload));
                    notify(Consts.PATH_SPEC);
                    break;
                case Consts.CALL_LIST_SPEC:
                    reply.putString(ConfigChannel.EXTRA_PAYLOAD, specManifest());
                    break;
                case Consts.CALL_DELETE_SPEC: {
                    // 第 24 轮：把「删掉了几份」一起回过去 —— 一个型号可能有两份（仅大小写不同），
                    // 界面要按真实份数报，不能一律说「已删除」。
                    int dropped = deleteSpec(arg);
                    reply.putBoolean(ConfigChannel.EXTRA_OK, dropped >= 0);
                    reply.putInt(ConfigChannel.EXTRA_DELETED, dropped < 0 ? 0 : dropped);
                    notify(Consts.PATH_SPEC);
                    break;
                }
                case Consts.CALL_GET_REPORT:
                    reply.putString(ConfigChannel.EXTRA_PAYLOAD, read(FILE_REPORT));
                    break;
                case Consts.CALL_PUT_REPORT:
                    reply.putBoolean(ConfigChannel.EXTRA_OK, write(FILE_REPORT, payload));
                    notify(Consts.PATH_REPORT);
                    break;
                case Consts.CALL_GET_CALLLOG:
                    reply.putString(ConfigChannel.EXTRA_PAYLOAD, read(FILE_CALLLOG));
                    break;
                case Consts.CALL_PUT_CALLLOG:
                    reply.putBoolean(ConfigChannel.EXTRA_OK, write(FILE_CALLLOG, payload));
                    notify(Consts.PATH_CALLLOG);
                    break;
                case Consts.CALL_APPEND_CALLLOG:
                    reply.putBoolean(ConfigChannel.EXTRA_OK, appendCallLog(payload));
                    notify(Consts.PATH_CALLLOG);
                    break;
                case Consts.CALL_GET_ROOMS:
                    reply.putString(ConfigChannel.EXTRA_PAYLOAD, read(FILE_ROOMS));
                    break;
                case Consts.CALL_PUT_ROOMS:
                    reply.putBoolean(ConfigChannel.EXTRA_OK, write(FILE_ROOMS, payload));
                    notify(Consts.PATH_ROOMS);
                    break;
                case Consts.CALL_GET_HOMES:
                    reply.putString(ConfigChannel.EXTRA_PAYLOAD, read(FILE_HOMES));
                    break;
                case Consts.CALL_PUT_HOMES:
                    reply.putBoolean(ConfigChannel.EXTRA_OK, write(FILE_HOMES, payload));
                    notify(Consts.PATH_HOMES);
                    break;
                case Consts.CALL_GET_REALDEVS:
                    reply.putString(ConfigChannel.EXTRA_PAYLOAD, read(FILE_REALDEVS));
                    break;
                case Consts.CALL_PUT_REALDEVS:
                    reply.putBoolean(ConfigChannel.EXTRA_OK, write(FILE_REALDEVS, payload));
                    notify(Consts.PATH_REALDEVS);
                    break;
                case "getVoice":
                    reply.putString(ConfigChannel.EXTRA_PAYLOAD, read(FILE_VOICE));
                    break;
                case "putVoice":
                    reply.putBoolean(ConfigChannel.EXTRA_OK, write(FILE_VOICE, payload));
                    notify("/voice");
                    break;
                case Consts.CALL_GET_VOICECMD:
                    reply.putString(ConfigChannel.EXTRA_PAYLOAD, read(FILE_VOICECMD));
                    break;
                case Consts.CALL_PUT_VOICECMD:
                    reply.putBoolean(ConfigChannel.EXTRA_OK, write(FILE_VOICECMD, payload));
                    notify(Consts.PATH_VOICECMD);
                    break;
                case Consts.CALL_GET_DELAYTASKS:
                    reply.putString(ConfigChannel.EXTRA_PAYLOAD, read(FILE_DELAYTASKS));
                    break;
                case Consts.CALL_PUT_DELAYTASKS:
                    reply.putBoolean(ConfigChannel.EXTRA_OK, write(FILE_DELAYTASKS, payload));
                    notify(Consts.PATH_DELAYTASKS);
                    break;
                case Consts.CALL_GET_SCENES:
                    reply.putString(ConfigChannel.EXTRA_PAYLOAD, read(FILE_SCENES));
                    break;
                case Consts.CALL_PUT_SCENES:
                    reply.putBoolean(ConfigChannel.EXTRA_OK, write(FILE_SCENES, payload));
                    notify(Consts.PATH_SCENES);
                    break;
                case Consts.CALL_GET_REMOVED:
                    reply.putString(ConfigChannel.EXTRA_PAYLOAD, read(FILE_REMOVED));
                    break;
                case Consts.CALL_PUT_REMOVED:
                    reply.putBoolean(ConfigChannel.EXTRA_OK, write(FILE_REMOVED, payload));
                    notify(Consts.PATH_REMOVED);
                    break;
                case Consts.CALL_GET_HISTORY:
                    reply.putString(ConfigChannel.EXTRA_PAYLOAD, readHistoryFor(arg));
                    break;
                case Consts.CALL_APPEND_HISTORY:
                    reply.putBoolean(ConfigChannel.EXTRA_OK, appendHistory(arg, payload));
                    notify(Consts.PATH_HISTORY);
                    break;
                case Consts.CALL_CONTROL: {
                    JSONObject r = control(payload);
                    reply.putString(ConfigChannel.EXTRA_PAYLOAD, r.toString());
                    reply.putBoolean(ConfigChannel.EXTRA_OK, r.optBoolean("accepted", false));
                    break;
                }
                case Consts.CALL_DESCRIBE: {
                    JSONObject r = describe(arg != null ? arg : payload);
                    reply.putString(ConfigChannel.EXTRA_PAYLOAD, r.toString());
                    reply.putBoolean(ConfigChannel.EXTRA_OK,
                            !r.has("error") || "no-spec".equals(r.optString("error")));
                    break;
                }
                case Consts.CALL_GET_CMD:
                    reply.putString(ConfigChannel.EXTRA_PAYLOAD, read(FILE_CMD));
                    break;
                case Consts.CALL_PUT_CMD:
                    reply.putBoolean(ConfigChannel.EXTRA_OK, write(FILE_CMD, payload));
                    notify(Consts.PATH_CMD);
                    break;
                case Consts.CALL_GET_CMDACK:
                    reply.putString(ConfigChannel.EXTRA_PAYLOAD, read(FILE_CMDACK));
                    break;
                case Consts.CALL_PUT_CMDACK:
                    reply.putBoolean(ConfigChannel.EXTRA_OK, write(FILE_CMDACK, payload));
                    notify(Consts.PATH_CMDACK);
                    break;
                case Consts.CALL_GET_IRCAP:
                    reply.putString(ConfigChannel.EXTRA_PAYLOAD, read(FILE_IRCAP));
                    break;
                case Consts.CALL_PUT_IRCAP:
                    reply.putBoolean(ConfigChannel.EXTRA_OK, appendIrCapture(payload));
                    notify(Consts.PATH_IRCAP);
                    break;
                case Consts.CALL_CLEAR_IRCAP:
                    reply.putBoolean(ConfigChannel.EXTRA_OK, write(FILE_IRCAP, "[]"));
                    notify(Consts.PATH_IRCAP);
                    break;
                default:
                    Log.w("Provider 收到未知方法: " + method);
                    reply.putBoolean(ConfigChannel.EXTRA_OK, false);
            }
        } catch (Throwable t) {
            Log.e("Provider call " + method + " 异常", t);
            reply.putBoolean(ConfigChannel.EXTRA_OK, false);
        }
        return reply;
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        throw new UnsupportedOperationException("use call()");
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        throw new UnsupportedOperationException("use call()");
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        throw new UnsupportedOperationException("use call()");
    }

    /* ---------- 文件操作 ---------- */

    private Context appContext() {
        Context c = getContext();
        return c != null ? c.getApplicationContext() : null;
    }

    private File root() {
        return appContext().getFilesDir();
    }

    private String fileForSpecOrPlain(String path, Uri uri) {
        if (Consts.PATH_CONFIG.equals(path)) return FILE_CONFIG;
        if (Consts.PATH_STATE.equals(path)) return FILE_STATE;
        if (Consts.PATH_REPORT.equals(path)) return FILE_REPORT;
        if (Consts.PATH_CALLLOG.equals(path)) return FILE_CALLLOG;
        if (Consts.PATH_ROOMS.equals(path)) return FILE_ROOMS;
        if (Consts.PATH_HOMES.equals(path)) return FILE_HOMES;
        if (Consts.PATH_REALDEVS.equals(path)) return FILE_REALDEVS;
        if (Consts.PATH_VOICECMD.equals(path)) return FILE_VOICECMD;
        if (Consts.PATH_DELAYTASKS.equals(path)) return FILE_DELAYTASKS;
        if (Consts.PATH_CMD.equals(path)) return FILE_CMD;
        if (Consts.PATH_CMDACK.equals(path)) return FILE_CMDACK;
        if (Consts.PATH_IRCAP.equals(path)) return FILE_IRCAP;
        if (Consts.PATH_SCENES.equals(path)) return FILE_SCENES;
        if ("/voice".equals(path)) return FILE_VOICE;
        List<String> seg = uri.getPathSegments();
        if (seg.size() >= 2 && Consts.PATH_SPEC.substring(1).equals(seg.get(0))) return specFile(seg.get(1));
        return FILE_CONFIG;
    }

    private String specFile(String model) {
        return DIR_SPECS + File.separator + ConfigChannel.safeFileName(model) + ".json";
    }

    /* ---------- 属性历史（SDS 本地版） ---------- */

    /** 官方 SDS 上限语义：单设备保留 1000 条 / 185 天，超出按时间淘汰。*/
    private static final int HISTORY_MAX_PER_DEVICE = 1000;
    private static final long HISTORY_RETENTION_MS = 185L * 24L * 3600L * 1000L;
    private static final Object HISTORY_LOCK = new Object();

    /** v421：历史改为环形缓冲——撞到预算就覆盖最旧采样，不再停写。留 64KB 余量给 write() 的 2MB 硬上限。*/
    private static final int HISTORY_BUDGET_BYTES = MAX_BYTES - 64 * 1024;

    /**
     * 读某台设备的属性历史数组；did 为空时返回整份（{did: [...]}）。
     *
     * <p>v558：存储从「按 did 分组的大 JSON」改成 append-only 行日志 {@code history.log}，
     * 一行一个采样点 {@code {"d":did,"t":毫秒,"k":"siid:piid","v":值}}。</p>
     *
     * <p>为什么改：旧实现每来一个采样点都要把整份 history.json 读出来、parse、追加、
     * 再整体序列化写回（撞预算时还要全局排序），而调用方是米家进程的写入路径，
     * 一次同步跨进程调用就是几百 KB 起的读写。改成追加一行之后，写入是 O(1)，
     * 代价只在「打开属性历史」这一次读取上。</p>
     */
    private String readHistoryFor(String did) {
        synchronized (HISTORY_LOCK) {
            try {
                migrateHistoryOnce();
                File f = historyLogFile();
                if (!f.isFile()) {
                    return did == null || did.isEmpty() ? null : new JSONArray().toString();
                }
                long cutoff = System.currentTimeMillis() - HISTORY_RETENTION_MS;
                Map<String, List<JSONObject>> buckets = new LinkedHashMap<String, List<JSONObject>>();
                BufferedReader br = new BufferedReader(new InputStreamReader(
                        new FileInputStream(f), UTF8));
                try {
                    String line;
                    while ((line = br.readLine()) != null) {
                        if (line.isEmpty()) continue;
                        JSONObject o;
                        try {
                            o = new JSONObject(line);
                        } catch (Throwable bad) {
                            continue;   // 半行/坏行跳过，别让一行毁掉整次回放
                        }
                        if (o.optLong("t", 0L) < cutoff) continue;
                        String d = o.optString("d", "");
                        if (d.isEmpty()) continue;
                        List<JSONObject> list = buckets.get(d);
                        if (list == null) {
                            list = new ArrayList<JSONObject>();
                            buckets.put(d, list);
                        }
                        list.add(o);
                    }
                } finally {
                    br.close();
                }

                if (did != null && !did.isEmpty()) {
                    JSONArray arr = new JSONArray();
                    List<JSONObject> list = buckets.get(did);
                    if (list != null) {
                        int from = Math.max(0, list.size() - HISTORY_MAX_PER_DEVICE);
                        for (int i = from; i < list.size(); i++) arr.put(pointOf(list.get(i)));
                    }
                    return arr.toString();
                }
                JSONObject root = new JSONObject();
                for (Map.Entry<String, List<JSONObject>> e : buckets.entrySet()) {
                    JSONArray arr = new JSONArray();
                    List<JSONObject> list = e.getValue();
                    int from = Math.max(0, list.size() - HISTORY_MAX_PER_DEVICE);
                    for (int i = from; i < list.size(); i++) arr.put(pointOf(list.get(i)));
                    if (arr.length() > 0) root.put(e.getKey(), arr);
                }
                return root.toString();
            } catch (Throwable t) {
                Log.w("历史读取失败 did=" + did + ": " + t);
                return null;
            }
        }
    }

    /** 行日志里的一行 -> 界面要的 {t,k,v}（去掉 d，和旧格式保持一致）。*/
    private static JSONObject pointOf(JSONObject line) throws org.json.JSONException {
        JSONObject o = new JSONObject();
        o.put("t", line.optLong("t", 0L));
        o.put("k", line.optString("k", ""));
        o.put("v", line.has("v") ? line.opt("v") : JSONObject.NULL);
        return o;
    }

    private File historyLogFile() {
        return new File(root(), FILE_HISTORY_LOG);
    }

    /** 旧版 history.json 只在第一次访问时迁移一次，迁完删掉；失败就留着下次再试。*/
    private void migrateHistoryOnce() {
        File legacy = new File(root(), FILE_HISTORY);
        if (!legacy.isFile()) return;
        try {
            String all = read(FILE_HISTORY);
            StringBuilder sb = new StringBuilder();
            if (all != null) {
                JSONObject old = new JSONObject(all);
                java.util.Iterator<String> keys = old.keys();
                while (keys.hasNext()) {
                    String d = keys.next();
                    JSONArray arr = old.optJSONArray(d);
                    if (arr == null) continue;
                    for (int i = 0; i < arr.length(); i++) {
                        JSONObject one = arr.optJSONObject(i);
                        if (one == null) continue;
                        JSONObject line = new JSONObject();
                        line.put("d", d);
                        line.put("t", one.optLong("t", 0L));
                        line.put("k", one.optString("k", ""));
                        line.put("v", one.has("v") ? one.opt("v") : JSONObject.NULL);
                        sb.append(line.toString()).append('\n');
                    }
                }
            }
            if (sb.length() > 0) {
                FileOutputStream out = new FileOutputStream(historyLogFile(), true);
                try {
                    out.write(sb.toString().getBytes(UTF8));
                } finally {
                    out.close();
                }
            }
            if (!legacy.delete()) Log.w("旧 history.json 删除失败，下次再迁");
            Log.d("属性历史已迁移到 history.log");
        } catch (Throwable t) {
            Log.w("属性历史迁移失败（保留旧文件）: " + t);
        }
    }

    /* ---------- v457：shell 控制命令 ---------- */

    /** 命令序号必须单调：同毫秒连发两条时靠它保证不重复。*/
    private static final AtomicLong S_CMD_SEQ = new AtomicLong(0L);

    /**
     * 统一控制入口：校验 + 补 seq + 落盘 + notify。
     *
     * <p>这里只做「收单」，不执行——真机控制必须借宿主 API，只有米家进程能调；
     * 模拟设备的统一写通道（{@code DeviceStateStore.write}）也带着卡片/HA/历史副作用，
     * 放在宿主进程执行才不会漏。执行结果由米家进程的 CmdExecutor 写回 cmdack.json。
     */
    private JSONObject control(String payload) {
        JSONObject r = new JSONObject();
        try {
            if (payload == null || payload.trim().isEmpty()) return cmdErr(r, "empty");
            JSONObject o;
            try {
                o = new JSONObject(payload);
            } catch (Throwable t) {
                return cmdErr(r, "bad-json");
            }
            String did = o.optString("did", "").trim();
            String op = o.optString("op", "set").trim().toLowerCase(Locale.ROOT);
            String key = o.optString("key", "").trim();
            String mode = o.optString("mode", "local").trim().toLowerCase(Locale.ROOT);
            // v458：op=wait 不是控制命令，是「等某条命令的回执」——它不落 cmd.json，
            // 直接在 Provider 线程上盯 cmdack.json，最多等 timeout 毫秒。
            if ("wait".equals(op)) return waitAck(o);
            // v658：op=moveRoom 是「把真实设备挪到另一个房间」——它按房间 + did 清单发，
            // 没有单台 did 也没有属性 key，走的是和脚本命令同一条 cmd.json 通道；
            // 真正的执行在米家进程的 CmdExecutor 里（反射宿主 moveDevicesToRoom）。
            // v665：op 在上面已经 toLowerCase 过，这里必须比小写 —— v663 比的是 "moveRoom"，
            // 永远不成立，于是 moveRoom 掉进下面的 no-did 分支：返回里没有 seq，
            // 界面拿不到 seq 就当成「命令没被米家进程收走」，实际是这条分支根本没进过。
            if ("moveroom".equals(op) || "pingreallist".equals(op)) {
                long seq = o.optLong("seq", 0L);
                if (seq <= 0) seq = nextCmdSeq();
                o.put("seq", seq);
                if ("pingreallist".equals(op)) o.put("op", "pingRealList");
                boolean ok = write(FILE_CMD, o.toString());
                if (ok) {
                    notify(Consts.PATH_CMD);
                    // v668：只有真的要让宿主干活（搬房间）才把米家拉起来。
                    // pingRealList 只是请宿主顺手补采一次清单，冒然拉前台等于用户
                    // 每点一下「真实设备」页就被弹去米家一次 —— 用户明确说不要。
                    if ("moveroom".equals(op)) maybeLaunchHome();
                }
                r.put("accepted", ok);
                r.put("seq", seq);
                if (!ok) r.put("error", "write-failed");
                return r;
            }
            if (did.isEmpty()) return cmdErr(r, "no-did");
            if (!"set".equals(op) && !"call".equals(op)
                    && !"toggle".equals(op) && !"reset".equals(op)) {
                return cmdErr(r, "bad-op");
            }
            if (!"reset".equals(op) && !key.matches("\\d+:\\d+")) return cmdErr(r, "bad-key");
            if (!"local".equals(mode) && !"forward".equals(mode) && !"both".equals(mode)) {
                return cmdErr(r, "bad-mode");
            }
            long seq = o.optLong("seq", 0L);
            if (seq <= 0) seq = nextCmdSeq();
            o.put("seq", seq);
            o.put("mode", mode);
            boolean ok = write(FILE_CMD, o.toString());
            if (ok) {
                notify(Consts.PATH_CMD);
                // v463：米家被 MIUI 杀后台时没人来收单，命令就白写了。
                // 配置开了 autoLaunchHome 就在这里兜一下：探活发现确实没进程才拉起，
                // 拉起后 CmdExecutor 装钩子时会自己捡 cmd.json，不用再补发。
                maybeLaunchHome();
            }
            r.put("accepted", ok);
            r.put("seq", seq);
            if (!ok) r.put("error", "write-failed");
            return r;
        } catch (Throwable t) {
            Log.w("control 处理失败: " + t);
            return cmdErr(r, "exception");
        }
    }

    /** v463：并发守卫，防止一次连发多条命令时起一堆 su 进程。 */
    private static final java.util.concurrent.atomic.AtomicBoolean S_LAUNCHING =
            new java.util.concurrent.atomic.AtomicBoolean(false);

    /**
     * 配置开关打开时，异步探一下米家进程：确实死透了才拉起。
     *
     * <p>为什么要探活而不是无脑 am start：米家活着时 am start 会把它切到前台，
     * 用户正在别的界面操作就会被弹屏打断；而且活着的情况下 CmdExecutor 本来就在收单，
     * 根本不需要拉。探活要用 root 的 pidof（应用 uid 读不到别的进程 /proc）。
     * <p>探测结果 UNKNOWN（su 被拒、超时）一律当活着处理，绝不误拉起。
     */
    private void maybeLaunchHome() {
        if (!autoLaunchHome()) return;
        if (!S_LAUNCHING.compareAndSet(false, true)) return;
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    HomeLaunch.State st = HomeLaunch.probe();
                    if (st == HomeLaunch.State.DEAD) {
                        boolean started = HomeLaunch.start();
                        Log.d("自动拉起米家: " + started);
                    }
                } catch (Throwable e) {
                    Log.w("自动拉起米家失败: " + e);
                } finally {
                    S_LAUNCHING.set(false);
                }
            }
        }, "mijia-auto-launch");
        t.setDaemon(true);
        t.start();
    }

    private boolean autoLaunchHome() {
        try {
            String raw = read(FILE_CONFIG);
            if (raw == null) return false;
            return new JSONObject(raw).optBoolean("autoLaunchHome", false);
        } catch (Throwable t) {
            return false;
        }
    }

    private static JSONObject cmdErr(JSONObject r, String why) {
        try {
            r.put("accepted", false);
            r.put("error", why);
        } catch (Throwable ignored) {
        }
        return r;
    }

    private static long nextCmdSeq() {
        long now = System.currentTimeMillis();
        long prev = S_CMD_SEQ.get();
        long next = Math.max(now, prev + 1);
        S_CMD_SEQ.set(next);
        return next;
    }

    /**
     * v458：等回执。脚本里常见写法是「发一条命令，等它真的执行完再决定下一步」，
     * 但执行在米家进程，Provider 只能盯 cmdack.json。
     *
     * <p>参数：{@code {"op":"wait","seq":123,"timeout":3000}}，seq 必填（就是 control 返回的那个），
     * timeout 默认 3000ms、上限 30000ms。返回 {@code {"accepted":bool,"matched":bool,"ack":{...}}}。
     * 这里阻塞的是 Provider 的 binder 线程，shell 的 `content call` 会同步等到返回，正好符合脚本语义。
     */
    private JSONObject waitAck(JSONObject q) {
        JSONObject r = new JSONObject();
        try {
            long target = q.optLong("seq", 0L);
            long timeout = Math.max(200L, Math.min(30000L, q.optLong("timeout", 3000L)));
            if (target <= 0) return cmdErr(r, "no-seq");
            long deadline = System.currentTimeMillis() + timeout;
            JSONObject ack = null;
            while (true) {
                String raw = read(FILE_CMDACK);
                if (raw != null && !raw.trim().isEmpty()) {
                    try {
                        JSONObject one = new JSONObject(raw);
                        // 必须精确对上目标 seq：cmdack 只留最后一条，拿「>=」比会把
                        // 别的命令（seq 更大）的回执当成自己的，脚本会读到别人的结果。
                        if (one.optLong("seq", 0L) == target) {
                            ack = one;
                            break;
                        }
                    } catch (Throwable ignored) {
                    }
                }
                if (System.currentTimeMillis() >= deadline) break;
                try {
                    Thread.sleep(40L);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
            r.put("seq", target);
            r.put("accepted", ack != null);
            r.put("matched", ack != null);
            if (ack != null) {
                r.put("ok", ack.optBoolean("ok", false));
                r.put("ack", ack);
            } else {
                r.put("timedOut", true);
            }
            return r;
        } catch (Throwable t) {
            Log.w("waitAck 异常: " + t);
            return cmdErr(r, "exception");
        }
    }

    /**
     * v458：把型号 spec 压成「脚本能直接用」的清单：属性 key/中文名/格式/取值范围/枚举，
     * 动作 key/中文名/入参。did 与 model 二选一：只给 did 时按 config.json / realdevs.json 反查。
     */
    private JSONObject describe(String raw) {
        JSONObject r = new JSONObject();
        try {
            String did = "";
            String model = "";
            String source = "";
            if (raw != null) {
                String a = raw.trim();
                if (a.startsWith("{")) {
                    JSONObject q = new JSONObject(a);
                    did = q.optString("did", "").trim();
                    model = q.optString("model", "").trim();
                } else if (a.matches("\\d+")) {
                    did = a;
                } else if (!a.isEmpty()) {
                    model = a;
                }
            }

            if (model.isEmpty() && !did.isEmpty()) {
                // 先找假设备：config.json 里 did 是唯一键
                try {
                    JSONObject cfg = new JSONObject(read(FILE_CONFIG) == null ? "{}" : read(FILE_CONFIG));
                    JSONArray ds = cfg.optJSONArray("devices");
                    for (int i = 0; ds != null && i < ds.length(); i++) {
                        JSONObject d = ds.optJSONObject(i);
                        if (d == null || !did.equals(d.optString("did", "").trim())) continue;
                        model = d.optString("model", "").trim();
                        source = "sim";
                        break;
                    }
                } catch (Throwable ignored) {
                }
                // 再找真设备清单
                if (model.isEmpty()) {
                    try {
                        String all = read(FILE_REALDEVS);
                        JSONArray arr = all == null ? null : new JSONArray(all);
                        for (int i = 0; arr != null && i < arr.length(); i++) {
                            JSONObject o = arr.optJSONObject(i);
                            if (o == null || !did.equals(o.optString("did", "").trim())) continue;
                            model = o.optString("model", "").trim();
                            source = "real";
                            break;
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
            if (model.isEmpty()) return cmdErr(r, "unknown-device");

            r.put("did", did);
            r.put("model", model);
            if (!source.isEmpty()) r.put("source", source);

            String specJson = readSpec(model);
            if (specJson == null) {
                r.put("spec", false);
                r.put("hint", "本地没有该型号 spec：先在型号库导入，或等在线取到再试");
                return r;
            }
            JSONObject spec = new JSONObject(specJson);
            JSONArray services = spec.optJSONArray("services");
            JSONArray props = new JSONArray();
            JSONArray actions = new JSONArray();
            for (int i = 0; services != null && i < services.length(); i++) {
                JSONObject svc = services.optJSONObject(i);
                if (svc == null) continue;
                int siid = svc.optInt("iid", 0);
                JSONArray ps = svc.optJSONArray("properties");
                for (int j = 0; ps != null && j < ps.length(); j++) {
                    JSONObject p = ps.optJSONObject(j);
                    if (p == null) continue;
                    JSONObject one = new JSONObject();
                    one.put("key", siid + ":" + p.optInt("iid", 0));
                    one.put("type", p.optString("type", ""));
                    one.put("name", p.optString("description", ""));
                    if (!p.optString("comment", "").isEmpty()) one.put("comment", p.optString("comment"));
                    one.put("format", p.optString("format", ""));
                    JSONArray acc = p.optJSONArray("access");
                    StringBuilder sb = new StringBuilder();
                    for (int k = 0; acc != null && k < acc.length(); k++) {
                        String one2 = acc.optString(k);
                        if ("read".equals(one2)) sb.append('r');
                        else if ("write".equals(one2)) sb.append('w');
                        else if ("notify".equals(one2)) sb.append('n');
                    }
                    one.put("access", sb.toString());
                    JSONArray vr = p.optJSONArray("value-range");
                    if (vr != null) one.put("range", vr);
                    JSONArray vl = p.optJSONArray("value-list");
                    if (vl != null) {
                        JSONArray vals = new JSONArray();
                        for (int k = 0; k < vl.length(); k++) {
                            JSONObject v = vl.optJSONObject(k);
                            if (v == null) continue;
                            JSONObject vv = new JSONObject();
                            vv.put("value", v.opt("value"));
                            vv.put("desc", v.optString("description", ""));
                            vals.put(vv);
                        }
                        one.put("values", vals);
                    }
                    props.put(one);
                }
                JSONArray as = svc.optJSONArray("actions");
                for (int j = 0; as != null && j < as.length(); j++) {
                    JSONObject a = as.optJSONObject(j);
                    if (a == null) continue;
                    JSONObject one = new JSONObject();
                    one.put("key", siid + ":" + a.optInt("iid", 0));
                    one.put("type", a.optString("type", ""));
                    one.put("name", a.optString("description", ""));
                    JSONArray ins = a.optJSONArray("in");
                    JSONArray inList = new JSONArray();
                    for (int k = 0; ins != null && k < ins.length(); k++) {
                        JSONObject ip = ins.optJSONObject(k);
                        if (ip == null) continue;
                        JSONObject ipp = new JSONObject();
                        ipp.put("name", ip.optString("description", ip.optString("type", "")));
                        ipp.put("format", ip.optString("format", ""));
                        inList.put(ipp);
                    }
                    if (inList.length() > 0) one.put("in", inList);
                    actions.put(one);
                }
            }
            r.put("spec", true);
            r.put("props", props);
            r.put("actions", actions);
            return r;
        } catch (Throwable t) {
            Log.w("describe 异常: " + t);
            return cmdErr(r, "exception");
        }
    }

    /* ---------- v469：万能遥控抓码 ---------- */

    /** 列表上限：40 段足够覆盖家里常用按键，再多的旧码没有保留价值。*/
    private static final int IRCAP_MAX = 40;
    /** 同波形去重窗口：按住不放连发、或 Manager/Proxy 两层重复命中时只留一条。*/
    private static final long IRCAP_DEDUPE_MS = 1500L;
    private static final Object IRCAP_LOCK = new Object();

    /**
     * 追加一段红外波形：payload = {"freq":38000,"pattern":[...],"t":毫秒,"src":"manager"}。
     *
     * <p>只做校验、去重、封顶，不解释波形——波形的语义（是开机还是 26 度）在万能遥控里，
     * 模块只负责把这一下原样抄下来。写入仍是 .tmp + rename，抓码和界面读取不会互相截断。
     */
    /** 调用流水最多留这么多条（与 {@code CallLog.CAP} 同值，Provider 侧独立兜底）。*/
    private static final int CALLLOG_CAP = 200;
    private static final Object CALLLOG_LOCK = new Object();

    /**
     * v573：调用流水增量追加。payload 是一个 JSON 数组（本进程自上次落盘以来的新记录）。
     *
     * <p>两条历史：① 早期各进程各自整份覆盖写，后写的把别人的冲掉（真机只剩 INJECT）；
     * ② 改成「先读整份、合并、再整份写回」，正确但每 800ms 搬 200 条 JSON，属于写放大。
     * 现在合并放在 Provider 里做一次，调用方只发增量，跨进程读也省了。</p>
     */
    private boolean appendCallLog(String payload) {
        if (payload == null || payload.trim().isEmpty()) return false;
        synchronized (CALLLOG_LOCK) {
            try {
                java.util.LinkedHashMap<String, JSONObject> byKey = new java.util.LinkedHashMap<>();
                // 先放已有的（其它进程写的），再放本进程新记录，同键以新记录为准覆盖
                collectCallLog(byKey, read(FILE_CALLLOG));
                collectCallLog(byKey, payload);
                java.util.List<JSONObject> list = new java.util.ArrayList<>(byKey.values());
                java.util.Collections.sort(list, new java.util.Comparator<JSONObject>() {
                    @Override
                    public int compare(JSONObject a, JSONObject b) {
                        long ta = a.optLong("ts", 0), tb = b.optLong("ts", 0);
                        return tb > ta ? 1 : (tb < ta ? -1 : 0);
                    }
                });
                JSONArray out = new JSONArray();
                int n = 0;
                for (JSONObject o : list) {
                    if (n++ >= CALLLOG_CAP) break;
                    out.put(o);
                }
                return write(FILE_CALLLOG, out.toString());
            } catch (Throwable t) {
                Log.w("调用流水追加失败: " + t);
                return false;
            }
        }
    }

    /** 按 (ts+op+did+key+in) 去重收集；键格式与 {@code CallLog} 那边保持一致。*/
    private static void collectCallLog(java.util.Map<String, JSONObject> byKey, String json) {
        if (json == null || json.trim().isEmpty()) return;
        try {
            JSONArray arr = new JSONArray(json);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String k = o.optLong("ts", 0) + "|" + o.optString("op", "")
                        + "|" + o.optString("did", "") + "|" + o.optString("key", "")
                        + "|" + o.optString("in", "");
                byKey.put(k, o);
            }
        } catch (Throwable ignored) {
        }
    }

    private boolean appendIrCapture(String payload) {
        if (payload == null) return false;
        JSONObject one;
        try {
            one = new JSONObject(payload);
        } catch (Throwable t) {
            Log.w("抓码参数不是 JSON: " + t);
            return false;
        }
        int freq = one.optInt("freq", 0);
        JSONArray p = one.optJSONArray("pattern");
        if (freq <= 0 || p == null || p.length() == 0) return false;
        long t = one.optLong("t", 0L);
        if (t <= 0L) t = System.currentTimeMillis();
        synchronized (IRCAP_LOCK) {
            try {
                JSONArray arr;
                String all = read(FILE_IRCAP);
                try {
                    arr = all == null ? new JSONArray() : new JSONArray(all);
                } catch (Throwable ignored) {
                    arr = new JSONArray();
                }
                JSONObject last = arr.optJSONObject(arr.length() - 1);
                if (last != null
                        && last.optInt("freq", 0) == freq
                        && t - last.optLong("t", 0L) < IRCAP_DEDUPE_MS
                        && samePattern(last.optJSONArray("pattern"), p)) {
                    // 同一段码的连发：不重复入列，但把时间推到最后一次，列表按「最近按过」排
                    last.put("t", t);
                    return write(FILE_IRCAP, arr.toString());
                }
                one.put("t", t);
                arr.put(one);
                while (arr.length() > IRCAP_MAX) arr.remove(0);
                return write(FILE_IRCAP, arr.toString());
            } catch (Throwable e) {
                Log.e("抓码写入失败", e);
                return false;
            }
        }
    }

    private static boolean samePattern(JSONArray a, JSONArray b) {
        if (a == null || b == null || a.length() != b.length()) return false;
        for (int i = 0; i < a.length(); i++) {
            if (a.optInt(i, -1) != b.optInt(i, -2)) return false;
        }
        return true;
    }

    /**
     * 追加一批采样点（payload 是 JSON 数组，元素 {"t":毫秒,"k":"siid:piid","v":值}），
     * 直接往 {@code history.log} 末尾写行：O(1)，不再读整份、不再整体重写。
     *
     * <p>185 天与单设备 1000 条在「读」时裁剪；总容量只在文件超过预算时做一次压缩，
     * 压缩频率取决于采样量，通常是几天才一次。</p>
     */
    private boolean appendHistory(String did, String payload) {
        if (did == null || did.isEmpty() || payload == null) return false;
        JSONArray add;
        try {
            add = new JSONArray(payload);
        } catch (Throwable t) {
            Log.w("历史追加参数非法 did=" + did + ": " + t);
            return false;
        }
        synchronized (HISTORY_LOCK) {
            try {
                migrateHistoryOnce();
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < add.length(); i++) {
                    JSONObject one = add.optJSONObject(i);
                    if (one == null) continue;
                    JSONObject line = new JSONObject();
                    line.put("d", did);
                    line.put("t", one.optLong("t", System.currentTimeMillis()));
                    line.put("k", one.optString("k", ""));
                    line.put("v", one.has("v") ? one.opt("v") : JSONObject.NULL);
                    sb.append(line.toString()).append('\n');
                }
                if (sb.length() == 0) return true;
                File f = historyLogFile();
                FileOutputStream out = new FileOutputStream(f, true);
                try {
                    out.write(sb.toString().getBytes(UTF8));
                } finally {
                    out.close();
                }
                compactHistoryIfNeeded(f);
                return true;
            } catch (Throwable t) {
                Log.e("历史追加失败 did=" + did, t);
                return false;
            }
        }
    }

    /**
     * 总容量兜底：文件超过 {@link #HISTORY_BUDGET_BYTES} 时重写一遍，丢掉过期采样、
     * 每台设备只留最近 1000 条。写入走 .tmp + rename，中途被杀不会留下半个文件。
     */
    private void compactHistoryIfNeeded(File f) {
        try {
            if (f.length() <= HISTORY_BUDGET_BYTES) return;
            long t0 = System.currentTimeMillis();
            long cutoff = System.currentTimeMillis() - HISTORY_RETENTION_MS;
            Map<String, List<JSONObject>> buckets = new LinkedHashMap<String, List<JSONObject>>();
            BufferedReader br = new BufferedReader(new InputStreamReader(
                    new FileInputStream(f), UTF8));
            try {
                String line;
                while ((line = br.readLine()) != null) {
                    if (line.isEmpty()) continue;
                    JSONObject o;
                    try {
                        o = new JSONObject(line);
                    } catch (Throwable bad) {
                        continue;
                    }
                    if (o.optLong("t", 0L) < cutoff) continue;
                    String d = o.optString("d", "");
                    if (d.isEmpty()) continue;
                    List<JSONObject> list = buckets.get(d);
                    if (list == null) {
                        list = new ArrayList<JSONObject>();
                        buckets.put(d, list);
                    }
                    list.add(o);
                }
            } finally {
                br.close();
            }
            File tmp = new File(f.getAbsolutePath() + ".tmp");
            FileOutputStream os = new FileOutputStream(tmp);
            try {
                for (Map.Entry<String, List<JSONObject>> e : buckets.entrySet()) {
                    List<JSONObject> list = e.getValue();
                    int from = Math.max(0, list.size() - HISTORY_MAX_PER_DEVICE);
                    for (int i = from; i < list.size(); i++) {
                        os.write(list.get(i).toString().getBytes(UTF8));
                        os.write('\n');
                    }
                }
            } finally {
                os.close();
            }
            if (!tmp.renameTo(f)) {
                tmp.delete();
                Log.w("历史压缩改名失败，保留原文件");
                return;
            }
            Log.d("属性历史已压缩 " + (System.currentTimeMillis() - t0) + "ms -> " + f.length() + "B");
        } catch (Throwable t) {
            Log.w("历史压缩失败（保留原文件）: " + t);
        }
    }

    /** v675：落盘探针。返回 null 表示写成功，否则返回「异常类名: 消息」。*/
    private String probeWrite(String payload) {
        File f = new File(root(), "probe.json");
        try {
            File dir = root();
            if (!dir.isDirectory() && !dir.mkdirs()) {
                return "files 目录建不出来: " + dir.getAbsolutePath();
            }
            String body0 = payload == null || payload.isEmpty()
                    ? ("{\"ts\":" + System.currentTimeMillis() + "}") : payload;
            byte[] body = body0.getBytes(UTF8);
            try (FileOutputStream out = new FileOutputStream(f)) {
                out.write(body);
                out.flush();
                try {
                    out.getFD().sync();
                } catch (Throwable ignored) {
                }
            }
            long len = f.length();
            if (len <= 0) return "写进去长度是 0: " + f.getAbsolutePath();
            return null;
        } catch (Throwable t) {
            return t.getClass().getSimpleName() + ": " + t.getMessage()
                    + " @ " + f.getAbsolutePath();
        }
    }

    private String read(String rel) {
        if (rel == null) return null;
        File f = new File(root(), rel);
        if (!f.isFile()) return null;
        try (FileInputStream in = new FileInputStream(f)) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream((int) Math.max(64, f.length()));
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            String s = new String(bos.toByteArray(), UTF8);
            return s.trim().isEmpty() ? null : s;
        } catch (Throwable t) {
            Log.e("Provider 读取失败 " + rel, t);
            return null;
        }
    }

    /**
     * v678：字段级合并写。
     *
     * <p>载荷：{@code {"upsert":[设备对象...], "realCardSizes":{did:size}}}。
     * 以盘上那份为基底：同 did 只覆盖「宿主爱改的那几格」（cardSize），没有的 did 追加；
     * 不删任何设备 —— 删设备的只有模块自己的界面。
     */
    private boolean mergeConfig(String payload) {
        if (payload == null) return false;
        try {
            org.json.JSONObject o = new org.json.JSONObject(payload);
            String cur = read(FILE_CONFIG);
            com.mijia.devicesim.core.SimConfig base = com.mijia.devicesim.core.SimConfig.parse(cur);
            if (base == null) base = new com.mijia.devicesim.core.SimConfig();
            org.json.JSONArray upsert = o.optJSONArray("upsert");
            int added = 0, touched = 0;
            if (upsert != null) {
                java.util.List<com.mijia.devicesim.core.SimDevice> list =
                        com.mijia.devicesim.core.SimDevice.listFromJson(upsert);
                for (com.mijia.devicesim.core.SimDevice d : list) {
                    // v679：这里只要求有 did。isValid 还要 token/型号齐全，缺一样就把这台整条丢掉，
                    // 卡片档位跟着一起丢。合并写只补不删，放宽准入没有风险。
                    if (d == null || d.did == null || d.did.trim().isEmpty()) continue;
                    com.mijia.devicesim.core.SimDevice have = base.findByDid(d.did);
                    if (have == null) {
                        base.devices.add(d);
                        added++;
                    } else {
                        if (d.cardSize >= 0) have.cardSize = d.cardSize;
                        if (d.enabled) have.enabled = true;
                        touched++;
                    }
                }
            }
            org.json.JSONObject sizes = o.optJSONObject("realCardSizes");
            if (sizes != null) {
                java.util.Iterator<String> it = sizes.keys();
                while (it.hasNext()) {
                    String did = it.next();
                    int v = sizes.optInt(did, -1);
                    if (did != null && !did.isEmpty()) base.putRealCardSize(did, v);
                }
            }
            base.version = com.mijia.devicesim.core.SimConfig.CURRENT_VERSION;
            base.updatedAt = System.currentTimeMillis();
            boolean ok = write(FILE_CONFIG, base.toJsonString());
            Log.d("宿主合并写配置：新增 " + added + " 台、更新 " + touched + " 台，盘上共 " + base.size() + " 台，结果=" + ok);
            return ok;
        } catch (Throwable t) {
            Log.w("宿主合并写配置失败: " + t);
            return false;
        }
    }

    private boolean write(String rel, String payload) {        if (payload == null) return false;
        if (payload.getBytes(UTF8).length > MAX_BYTES) {
            Log.w("Provider 拒绝写入超大内容 " + rel);
            return false;
        }
        File f = new File(root(), rel);
        File parent = f.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs()) return false;
        // 先写 .tmp 再 rename：避免米家进程正好在读时拿到半截 JSON
        File tmp = new File(parent, f.getName() + ".tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(payload.getBytes(UTF8));
            out.flush();
        } catch (Throwable t) {
            Log.e("Provider 写入失败 " + rel, t);
            return false;
        }
        if (!tmp.renameTo(f)) {
            if (!f.delete() || !tmp.renameTo(f)) {
                Log.w("Provider rename 失败 " + rel);
                return false;
            }
        }
        return true;
    }

    private String readSpec(String model) {
        return readSpec(model, null);
    }

    /**
     * 夜间自查第 22 轮：读 spec 时把「这份确实没有」与「文件在但这次读不出来」分开。
     *
     * <p>老实现两者都回 null，客户端只能靠「有没有应答」粗分，于是「应答了但瞬时读失败」
     * 会被判成「确实没有」，顺手清掉它的本地镜像。{@code failed} 不为空时，只有 IO 出错
     * （文件在、读不出来）才置 true；文件不存在、内容空白都算「确实没有」。</p>
     */
    private String readSpec(String model, boolean[] failed) {
        if (failed != null) failed[0] = false;
        if (model == null || model.trim().isEmpty()) return null;
        File exact = new File(root(), specFile(model));
        if (exact.isFile()) {
            String json = readSpecFile(exact, model, failed);
            if (json != null) return json;
            // 逐字同名那份是空文件：当坏副本处理，接着试同一型号的其它副本。
            // 读失败（IO 异常）不在此列 —— 那趟说不清有没有，直接回 null 让客户端保留镜像。
            if (failed != null && failed[0]) return null;
        }
        // 第 27 轮：副本一份坏了换下一份，跟清单（specManifest 逐份试）用同一套判断 ——
        // 否则同一个目录会出现「清单说有、读说没有」，好的副本被坏副本挡住。
        List<String> stems = listSpecModels();
        java.util.Collections.sort(stems);
        String exactName = exact.getName();
        for (String stem : com.mijia.devicesim.core.SpecMirror.candidates(stems, model)) {
            File f = new File(root(), DIR_SPECS + File.separator + stem + ".json");
            if (!f.isFile() || f.getName().equals(exactName)) continue;
            String json = readSpecFile(f, stem, failed);
            if (json != null) return json;
        }
        return null;
    }

    /** 读一份 spec 文件：内容空白算「没有」，IO 出错才算「读失败」（置 failed）。*/
    private String readSpecFile(File f, String model, boolean[] failed) {
        try (FileInputStream in = new FileInputStream(f)) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream((int) Math.max(64, f.length()));
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            String s = new String(bos.toByteArray(), UTF8);
            return s.trim().isEmpty() ? null : s;
        } catch (Throwable t) {
            if (failed != null) failed[0] = true;
            Log.e("Provider 读取 spec 失败 " + model, t);
            return null;
        }
    }

    private boolean writeSpec(String model, String payload) {
        if (model == null || model.isEmpty() || payload == null) return false;
        return write(specFile(model), payload);
    }

    /**
     * 夜间自查第 23 轮：删除必须与读取同一把尺子。
     *
     * <p>读侧 {@code SpecRepository.loadJson} 会把「仅大小写 / 首尾空白不同」的型号认成同一份，
     * 而这里以前只删 {@code safeFileName(model)} 恰好那一个文件：删掉 {@code xiaomi.airp.ua3}
     * 之后兄弟文件 {@code XIAOMI.AIRP.UA3.json} 还在，读侧兜底立刻把它端回来 ——
     * 「删了还在」，重启也一样。现在把目录里所有同一型号的文件一起删，
     * 全部删成功才算成功；一个都没找到（本来就没有）仍旧回 true，保持幂等。</p>
     */
    private int deleteSpec(String model) {
        if (model == null || model.trim().isEmpty()) return -1;
        File dir = new File(root(), DIR_SPECS);
        File[] files = dir.listFiles((d, name) -> name.endsWith(".json"));
        List<String> stems = new ArrayList<>();
        if (files != null) {
            for (File f : files) {
                String name = f.getName();
                stems.add(name.substring(0, name.length() - 5));
            }
        }
        List<String> victims = com.mijia.devicesim.core.SpecMirror.victims(stems, model);
        int dropped = 0;
        for (String stem : victims) {
            File f = new File(dir, stem + ".json");
            if (f.delete()) {
                dropped++;
            } else if (f.exists()) {
                // 文件还在却没删掉（锁/权限）：整趟算失败，别让界面报「已删除」
                Log.w("删 spec 文件失败（仍在）: " + f.getName());
                return -1;
            }
            // delete() 返回 false 且 exists() 为 false：另一进程刚好也删了，算删掉
        }
        return dropped;
    }

    private List<String> listSpecModels() {
        List<String> out = new ArrayList<>();
        File dir = new File(root(), DIR_SPECS);
        File[] files = dir.listFiles((d, name) -> name.endsWith(".json"));
        if (files != null) {
            for (File f : files) out.add(f.getName().substring(0, f.getName().length() - 5));
        }
        return out;
    }

    /** 型号库清单：model 名从 spec 内容里取，文件名只是索引。*/
    private String specManifest() {
        StringBuilder sb = new StringBuilder("[");
        File dir = new File(root(), DIR_SPECS);
        File[] files = dir.listFiles((d, name) -> name.endsWith(".json"));
        if (files != null) {
            Arrays.sort(files);
            List<String> stems = new ArrayList<>();
            for (File f : files) stems.add(f.getName().substring(0, f.getName().length() - 5));
            // 第 25 轮：清单按「读侧同一把尺子」合并 —— 同一型号的大小写兄弟是一个型号两份文件，
            // 不是两个型号。以前按文件逐条列，型号库多一行、导出全库 spec 同一型号写两遍、
            // 整份备份多存一份，导回来还会再繁殖一对大小写兄弟。
            java.util.Map<String, List<String>> groups =
                    com.mijia.devicesim.core.SpecMirror.byModel(stems);
            boolean first = true;
            for (List<String> group : groups.values()) {
                // 组内取第一份**读得出来**的：兄弟里有一份坏了，不能让整个型号从清单里消失
                String picked = null;
                String json = null;
                for (String stem : group) {
                    json = read(DIR_SPECS + File.separator + stem + ".json");
                    if (json != null) {
                        picked = stem;
                        break;
                    }
                }
                if (picked == null || json == null) continue;
                if (!first) sb.append(',');
                first = false;
                sb.append("{\"model\":\"").append(escape(picked))
                        .append("\",\"bytes\":").append(json.length())
                        .append(",\"copies\":").append(group.size()).append('}');
            }
        }
        return sb.append(']').toString();
    }

    private static String escape(String s) {
        return s.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    private void notify(String path) {
        try {
            Context c = appContext();
            if (c == null) return;
            c.getContentResolver().notifyChange(ConfigChannel.uri(path), null);
        } catch (Throwable t) {
            Log.v("notifyChange 失败 " + path + ": " + t);
        }
    }
}

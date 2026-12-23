/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-20 12:45:00 +08:00
 */
package com.mijia.devicesim.core;

/**
 * 全局常量。这个类会被米家进程加载，所以只放字符串和纯函数，不能碰任何 Android 组件。
 */
public final class Consts {

    private Consts() {
    }

    /** 注入目标：米家。*/
    public static final String TARGET_PACKAGE = "com.xiaomi.smarthome";
    /** 语音注入目标：手机小爱同学（多个包名/进程，按 LSPosed 勾到的实际进程匹配）。*/
    public static final String[] VOICE_PACKAGES = {
            "com.miui.voiceassist",
            "com.miui.voiceassistProxy",
            "com.xiaomi.voiceassistant",
            "com.xiaomi.mibrain.speech"
    };
    /** 本模块自身包名，用于 LSPosed 里的「模块是否生效」自挂检测。*/
    public static final String MODULE_PACKAGE = "com.mijia.devicesim";
    /** v678：Provider 写整份配置时的「允许写成 0 台」标记；只有模块自己的界面会带上。*/
    public static final String EXTRA_FORCE_EMPTY = "forceEmpty";
    /** v469：万能遥控包名。只在这个进程里挂红外发射口，抓按键波形。*/
    public static final String IR_REMOTE_PACKAGE = "com.duokan.phone.remotecontroller";
    /** logcat / LSPosed 日志里的统一前缀，方便 {@code logcat | grep} 过滤。*/
    public static final String LOG_TAG = "MijiaSim";

    /**
     * 仓库地址：只在这里维护一份，「关于」页展示 / 复制 / 跳转都用它。
     *
     * <p>开源合规：本仓库 fork 自 Ctrl-Ling/MIJIA-device-simluate，两者都未声明 License
     * （GitHub API license=null）。因此这里同时保留 fork 与上游地址、标注原作者，
     * 不虚构任何开源协议名。
     */
    public static final String REPO_URL = "https://github.com/shinnaluo/MIJIA-device-simluate";
    /** 上游仓库：fork 来源，保留署名与跳转，符合 GitHub fork 的引用惯例。*/
    public static final String UPSTREAM_REPO_URL = "https://github.com/Ctrl-Ling/MIJIA-device-simluate";

    public static final String PROVIDER_AUTHORITY = "com.mijia.devicesim.provider";
    public static final String PROVIDER_BASE = "content://" + PROVIDER_AUTHORITY;

    /**
     * v643：自定义设备图标交给宿主的那串 URL 用的「假主机」。
     *
     * <p>宿主画设备图前后有两道门，都只放行 http 开头的 URL（见 docs/HOOKS.md 附一百零六）：
     * {@code _m_j.ni4.o0000oo} 里 {@code startsWith("http")}，否则 {@code setImageURI(null)}；
     * {@code _m_j.w41 / _m_j.jia.onBindViewHolder} 里 {@code startsWith("https://")}，
     * 否则换成 {@code res://} 占位图。所以 v642 直接给 {@code content://} 会被两道门全挡掉，
     * 图根本到不了加载器。v643 改成先给一个 https 形状的地址（域名不解析、永不联网），
     * 由 {@code IconDrawHook} 在 {@code SimpleDraweeView.setImageURI} 处换回本地 content://。
     */
    public static final String ICON_URL_HOST = "icon.mijia-sim.local";
    public static final String ICON_URL_PREFIX = "https://" + ICON_URL_HOST + "/";

    /** 这串 URL 是不是我们自己的图标地址（宿主真实图片不会命中这个域名）。*/
    public static boolean isIconUrl(String url) {
        return url != null && url.length() > ICON_URL_PREFIX.length()
                && url.startsWith(ICON_URL_PREFIX);
    }

    /** 从图标 URL 取图标 id（去掉域名前缀与 {@code ?v=} 尾巴）。*/
    public static String iconIdFromUrl(String url) {
        if (!isIconUrl(url)) return null;
        String rest = url.substring(ICON_URL_PREFIX.length());
        int q = rest.indexOf('?');
        if (q >= 0) rest = rest.substring(0, q);
        int slash = rest.lastIndexOf('/');
        if (slash >= 0) rest = rest.substring(slash + 1);
        return rest.isEmpty() ? null : rest;
    }

    /** 配置：设备清单（唯一数据源，界面写、Hook 读）。*/
    public static final String PATH_CONFIG = "/config";
    /** 运行时属性状态：每个假设备当前 siid:piid 取值。*/
    public static final String PATH_STATE = "/state";
    /**
     * v457：shell/脚本控制命令通道。模块侧（Provider / 广播）写入，米家进程
     * {@code CmdExecutor} 监听后统一执行——模拟设备写状态、真设备借宿主 API 下发。
     */
    public static final String PATH_CMD = "/cmd";
    /** v457：控制命令的执行回执（米家进程写，模块界面 / adb 脚本读）。*/
    public static final String PATH_CMDACK = "/cmdack";
    /** 型号 spec 库：model -> MIoT spec JSON。*/
    public static final String PATH_SPEC = "/spec";
    /** 钩子命中报告：哪些点挂上了、哪些没挂上。*/
    public static final String PATH_REPORT = "/report";
    /** 最近控制调用记录（get/set/action）。*/
    public static final String PATH_CALLLOG = "/calllog";
    /** 米家的真实房间清单（米家写、模块界面读，供「所属房间」选择器用）。*/
    public static final String PATH_ROOMS = "/rooms";
    /** 米家的家庭+房间清单（按家庭分组，米家写、模块界面读）。*/
    public static final String PATH_HOMES = "/homes";
    /** 米家账号里真实已配设备清单 did/model/name（米家写、模块界面读，供「真设备转发」选择）。*/
    public static final String PATH_REALDEVS = "/realdevs";
    /**
     * 语音本地转发命令队列：小爱进程命中口令后写入，米家进程监听并借宿主 API 下发真设备。
     * 与 HA 路线并行，两者互不干扰（voice.json 的 rule 可同时带 HA 实体与 localForward）。
     */
    public static final String PATH_VOICECMD = "/voicecmd";
    /**
     * v407：小爱语音延时任务队列（小爱进程登记、米家进程到点执行）。
     * 必须从 root 文件改走 Provider：小爱进程是普通 uid，写不了
     * /data/local/tmp/mijia_devicesim/，原实现 100% 报「root 目录不可写」。
     */
    public static final String PATH_DELAYTASKS = "/delaytasks";
    /**
     * 米家侧删除/解绑假设备的墓碑清单（米家进程写、模块界面读）。
     * 官方语义：删除 = 云端解绑，关联自动化会失效；模块只负责把本地配置同步掉。
     */
    public static final String PATH_REMOVED = "/removed";
    /** 属性历史（SDS 本地版）：米家进程按秒采样写入，界面按 did 回放。*/
    public static final String PATH_HISTORY = "/history";
    /**
     * v685：本地场景登记表的跨进程镜像（米家进程写、界面侧备份/还原读写）。
     *
     * <p>登记表本身在宿主进程的 SharedPreferences 里，界面进程读不到，整份备份就漏了
     * 自建场景。多这一份镜像，备份带上、还原后米家进程按「哪份更新」自动采纳。
     */
    public static final String PATH_SCENES = "/scenes";
    /** v469：万能遥控按键抓到的红外波形（万能遥控进程写、界面读）。*/
    public static final String PATH_IRCAP = "/ircap";

    /**
     * 无 root 场景的兜底目录。Magisk 环境下用户可以用 adb/终端把同一份 JSON 放进去，
     * 读的时候优先这个目录，界面写的时候写 Provider。
     */
    public static final String ROOT_DIR = "/data/local/tmp/mijia_devicesim";

    /** v351：进程启动时 did→家庭 映射的持久化文件名（解决重启后共享误判）。*/
    public static final String FILE_DID_HOMES = "did-homes.json";
    /** v351：重启后主动重采真设备清单的标记文件（ProcessRestarter 写，米家 Hook 读）。*/
    public static final String FLAG_RESCAN_REALDEVS = "rescan-realdevs.flag";

    /* ---------- Provider call 方法名 ---------- */
    public static final String CALL_PING = "ping";    public static final String CALL_PUT_CONFIG = "putConfig";
    /** v678：宿主进程（米家）只做字段级合并写，不整份覆盖。*/
    public static final String CALL_MERGE_CONFIG = "mergeConfig";
    public static final String CALL_GET_CONFIG = "getConfig";
    /** v675：只写一个 10 字节探针文件，验证 Provider 侧到底能不能落盘（配置读不到时用来分清读写哪一头坏）。*/
    public static final String CALL_PUT_PROBE = "putProbe";
    public static final String CALL_PUT_STATE = "putState";
    public static final String CALL_GET_STATE = "getState";
    public static final String CALL_PUT_SPEC = "putSpec";
    public static final String CALL_GET_SPEC = "getSpec";
    public static final String CALL_LIST_SPEC = "listSpec";
    public static final String CALL_DELETE_SPEC = "deleteSpec";
    public static final String CALL_PUT_REPORT = "putReport";
    public static final String CALL_GET_REPORT = "getReport";
    public static final String CALL_PUT_CALLLOG = "putCallLog";
    public static final String CALL_GET_CALLLOG = "getCallLog";
    /** v573：调用流水按「增量追加」写回，Provider 侧合并去重，调用方不再整份读+整份写。*/
    public static final String CALL_APPEND_CALLLOG = "appendCallLog";
    public static final String CALL_PUT_ROOMS = "putRooms";
    public static final String CALL_GET_ROOMS = "getRooms";
    public static final String CALL_PUT_HOMES = "putHomes";
    public static final String CALL_GET_HOMES = "getHomes";
    public static final String CALL_PUT_REALDEVS = "putRealDevs";
    public static final String CALL_GET_REALDEVS = "getRealDevs";
    public static final String CALL_PUT_VOICECMD = "putVoiceCmd";
    public static final String CALL_GET_VOICECMD = "getVoiceCmd";
    /** v407：延时任务读写（小爱写、米家读，均经 Provider 落到模块 files 目录）。*/
    public static final String CALL_PUT_DELAYTASKS = "putDelayTasks";
    public static final String CALL_GET_DELAYTASKS = "getDelayTasks";
    public static final String CALL_PUT_REMOVED = "putRemoved";
    public static final String CALL_GET_REMOVED = "getRemoved";
    /** v685：本地场景登记表的跨进程镜像（整份备份要带上自建场景）。*/
    public static final String CALL_PUT_SCENES = "putScenes";
    public static final String CALL_GET_SCENES = "getScenes";
    public static final String CALL_GET_HISTORY = "getHistory";
    public static final String CALL_APPEND_HISTORY = "appendHistory";
    /**
     * v457：统一控制入口。payload 是一条控制命令 JSON：
     * <pre>{"did":"...","op":"set|call|toggle|reset","key":"siid:piid|siid:aiid",
     * "value":...,"args":[{"name":"x","value":1}],"mode":"local|forward|both","seq":123}</pre>
     * Provider 只负责补 seq 并落盘 + notify，真正的执行在米家进程的 CmdExecutor。
     */
    public static final String CALL_CONTROL = "control";
    /**
     * v458：按 did/model 返回 spec 派生的属性/动作清单，给脚本生成命令用。
     * arg 传 did（纯数字）或 model（含点的型号名），也接受 {"did":"..."} / {"model":"..."}。
     */
    public static final String CALL_DESCRIBE = "describe";
    /**
     * v458：广播控制入口。explicit 广播到本模块的 ControlReceiver，
     * 单个 extras 装 did/op/key/value/mode/args，绕过 content call 的 --extra 冒号限制。
     * 只接受 root / shell / system / 本模块自身发来的广播。
     */
    public static final String ACTION_CONTROL = "com.mijia.devicesim.CONTROL";
    public static final String CALL_PUT_CMD = "putCmd";
    public static final String CALL_GET_CMD = "getCmd";
    public static final String CALL_PUT_CMDACK = "putCmdAck";
    public static final String CALL_GET_CMDACK = "getCmdAck";
    /** v469：红外抓码读写（万能遥控进程追加、界面读、界面清空）。*/
    public static final String CALL_PUT_IRCAP = "putIrCapture";
    public static final String CALL_GET_IRCAP = "getIrCapture";
    public static final String CALL_CLEAR_IRCAP = "clearIrCapture";

    /* ---------- 假设备身份约定 ---------- */
    /**
     * 保留 did 段：真实米家 did 是 10~11 位纯数字且不会以 "9" 开头（9 段留给本项目），
     * 再叠加 extra 里的 {@link #EXTRA_SIMULATED} 标记位，云端下发的同 did 设备不会互相误伤。
     */
    public static final String SIM_DID_PREFIX = "9";
    public static final int SIM_DID_LENGTH = 10;
    /** Device.extra / propInfo 里标记「这是我造的假设备」。*/
    public static final String EXTRA_SIMULATED = "mijiaSimulated";
    /** 配置里保存的 token 段：miio 设备需要 32 位 hex，本地生成即可。*/
    public static final int TOKEN_LENGTH = 32;

    /** 属性状态 map 的键格式：siid:piid。*/
    public static final String KEY_SEPARATOR = ":";
    /** 动作调用记录键格式：siid:aiid。*/
    public static final String ACTION_SEPARATOR = ":";

    /* ---------- 设备接入类型（配置层，和米家 pid 的映射在 hook/DeviceBeanFactory）---------- */
    public static final String TYPE_WIFI = "wifi";
    public static final String TYPE_BLE = "ble";
    public static final String TYPE_BLE_MESH = "blemesh";
    public static final String TYPE_ZIGBEE_SUB = "zigbee";
    public static final String TYPE_GATEWAY = "gateway";

    /**
     * 少数型号的接入类型是定死的：历史配置或「蓝牙扫描页添加」那条链路可能把它写成 ble，
     * 但它在米家那边本来就是 Wi-Fi 设备，按蓝牙注入会多出 BLE 相关的判断（网关、蓝牙状态）。
     * 这里登记的是「型号 -> 唯一正确的类型」，读到配置时按它纠正，返回 null 表示沿用配置值。
     */
    private static final java.util.Map<String, String> FIXED_TYPES = new java.util.HashMap<>();

    static {
        // 米家智能电热水器（ymm9）是 Wi-Fi 接入，不能当 BLE 子设备注入
        FIXED_TYPES.put("xiaomi.waterheater.ymm9", TYPE_WIFI);
    }

    public static String fixedType(String model) {
        return model == null ? null : FIXED_TYPES.get(model);
    }

    /* ---------- 宿主本地镜像（last-known-good）---------- */
    /**
     * 配置镜像的文件名。写在「当前进程自己的」files 目录里：
     * 跑在米家进程时就是米家的目录，跑在本模块界面进程时就是模块的目录，
     * 两个进程各留各的，谁也不碰谁的数据，SELinux 一行都不用改。
     * 用途只有一个：MIUI 的自启动管控拦住米家拉起本模块 Provider 时，
     * 冷启动仍然能拿到上一次成功读到的配置，不至于整场空转。
     */
    public static final String MIRROR_CONFIG = "mijia_devicesim_config.json";
    /** 属性状态镜像，同上。*/
    public static final String MIRROR_STATE = "mijia_devicesim_state.json";
    /* ---------- 配置读取来源（界面与报告都用这套可见文案的键）---------- */
    /** 来源：adb/root 手工灌的 /data/local/tmp 文件。*/
    public static final String SOURCE_ROOT = "root";
    /** 来源：本模块 Provider（跨进程实时读）。*/
    public static final String SOURCE_PROVIDER = "provider";
    /** 来源：宿主进程里的本地镜像（Provider 当时不可达）。*/
    public static final String SOURCE_MIRROR = "mirror";
    /** 来源：什么都没读到，按空配置放行真实逻辑。*/
    public static final String SOURCE_NONE = "none";

    /** 新增模拟设备的默认房间。老配置里 roomName 为空的也按这个房间算。*/
    public static final String DEFAULT_ROOM = "客厅";

    /**
     * 配置里的房间名 → 实际归属房间。空串/空白统一当作 {@link #DEFAULT_ROOM}，
     * 这样「新增就进客厅」和「别在老配置里到处重复」是同一条规则。
     */
    public static String effectiveRoom(String roomName) {
        if (roomName == null) return DEFAULT_ROOM;
        String t = roomName.trim();
        return t.isEmpty() ? DEFAULT_ROOM : t;
    }

    public static boolean isSimulatedDid(String did) {
        if (did == null || did.length() != SIM_DID_LENGTH) return false;
        if (did.charAt(0) != '9') return false;
        for (int i = 0; i < did.length(); i++) {
            char c = did.charAt(i);
            if (c < '0' || c > '9') return false;
        }
        return true;
    }

    /**
     * v577：属性键缓存。
     *
     * <p>{@code propKey} 在面板读属性的热路径上被调用（每条属性每帧一次），旧实现每次
     * 拼一个新字符串 —— 这些键只是 map 的查询键，内容在 siid/piid 范围内完全可复用。
     * 按 siid/piid 惰性缓存，面板一屏几十条属性、几十帧下来省掉上千次分配。
     * 越界的 siid/piid 直接走原路径拼接，不建大表。
     */
    private static final int KEY_CACHE_DIM = 64;
    private static final String[][] KEY_CACHE = new String[KEY_CACHE_DIM][];

    public static String propKey(int siid, int piid) {
        if (siid < 0 || siid >= KEY_CACHE_DIM || piid < 0 || piid >= KEY_CACHE_DIM) {
            return siid + KEY_SEPARATOR + piid;
        }
        String[] row = KEY_CACHE[siid];
        if (row == null) {
            row = new String[KEY_CACHE_DIM];
            KEY_CACHE[siid] = row;
        }
        String key = row[piid];
        if (key == null) {
            key = siid + KEY_SEPARATOR + piid;
            row[piid] = key;
        }
        return key;
    }

    /**
     * v581：{@code "1:2"} → {@code [1, 2]}，按 key 串缓存解析结果。
     *
     * <p>HA 回写（applyRemote）和卡片属性读（GET_ONE）都要把键拆回 siid/piid，旧实现每次
     * {@code split(":")} 加两次 {@code parseInt}，一轮轮询十几项、一次卡片刷新几十条属性，
     * 全是同一个键的重复解析。键串本身由 {@link #propKey} 复用，这里按串缓存就够了。
     *
     * @return 解析结果数组（共享实例，调用方不得改写）；格式不对返回 null
     */
    public static int[] parseKey(String key) {
        if (key == null || key.isEmpty()) return null;
        int[] hit = KEY_PARSE_CACHE.get(key);
        if (hit != null) return hit;
        int colon = key.indexOf(KEY_SEPARATOR);
        if (colon <= 0 || colon >= key.length() - 1) return null;
        int siid;
        int piid;
        try {
            siid = Integer.parseInt(key.substring(0, colon));
            piid = Integer.parseInt(key.substring(colon + 1));
        } catch (Throwable t) {
            return null;
        }
        int[] parsed = new int[]{siid, piid};
        if (KEY_PARSE_CACHE.size() > 512) KEY_PARSE_CACHE.clear();   // 键空间有限，超了就重来
        KEY_PARSE_CACHE.put(key, parsed);
        return parsed;
    }

    private static final java.util.Map<String, int[]> KEY_PARSE_CACHE =
            new java.util.concurrent.ConcurrentHashMap<String, int[]>();

    public static String actionKey(int siid, int aiid) {
        return siid + ACTION_SEPARATOR + aiid;
    }
}

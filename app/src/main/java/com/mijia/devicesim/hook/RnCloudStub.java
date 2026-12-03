/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-03 15:50:22 +08:00
 */
package com.mijia.devicesim.hook;

import android.content.Context;

import com.mijia.devicesim.core.ConfigRepository;
import com.mijia.devicesim.core.Consts;
import com.mijia.devicesim.core.DeviceStateStore;
import com.mijia.devicesim.core.HookReport;
import com.mijia.devicesim.core.Log;
import com.mijia.devicesim.core.MiioCode;
import com.mijia.devicesim.core.MiotSpec;import com.mijia.devicesim.core.SimDevice;

import org.json.JSONArray;
import org.json.JSONObject;

import java.lang.reflect.Method;
import java.util.HashSet;
import java.util.Set;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * RN 插件页的「云端应答」层：{@code MIOTService.callSmartHomeAPI(path, params, callback)}。
 *
 * <p>为什么要有这一层（v102/v103 实测）：
 * <ul>
 *   <li>v102 —— 页面把 spec 拿到、骨架渲染完，插件启动时还要查一次隐私授权：
 *       {@code /device/batchdevicedatas [{"did":"...","props":["prop.s_auth_config"]}]}。
 *       假设备云端不存在 → 返回 null → {@code code:-1018} → {@code pluginLegalInformationCheck}
 *       直接失败，整页数据流停住（「加载中」/「—— ℃」/控件全灰）。</li>
 *   <li>v103 —— 隐私这关过了之后（日志变成 {@code ProtocolManager_NoNeedToGetPrivacyChanges}），
 *       页面开始每 3 秒轮询 {@code /miotspec/prop/get}，这条同样打云端，假设备永远没有值，
 *       所以页面继续「加载中」。属性读写必须由本地状态机回答。</li>
 * </ul>
 *
 * <p>应答格式的出处（都不是猜的）：
 * <ul>
 *   <li>隐私：同一个插件 bundle 里的 {@code Service.smarthome.batchGetDeviceDatas} 用法是
 *       {@code t[deviceID]['prop.s_auth_config']}，值里 {@code privacyAuthed:true} 表示已授权；</li>
 *   <li>属性：{@code RnPluginHostApiProviderImpl.Ooooo00} 把 prop/get|set 转给
 *       {@code XmPluginHostApi.doSpecRequest}，回调 {@code _m_j.c2d.onSuccess} 最终
 *       {@code callback.invoke([true, jsonString]}) —— 所以回给 JS 的永远是
 *       {@code (Boolean, String)}，String 里是米家云那套 {@code {"code":0,"result":[...]}}。</li>
 * </ul>
 *
 * <p>真设备、别的 path 一律放行，一个字节都不改。
 */
public final class RnCloudStub {

    private static final String GROUP = "rncloud";
    private static final String CL_SERVICE =
            "com.xiaomi.smarthome.framework.plugin.rn.nativemodule.MIOTServiceModuleCore";

    /** 批量读属性（隐私授权状态也走这条）。*/
    private static final String PATH_BATCH_GET = "/device/batchdevicedatas";
    /** 批量写属性：门锁「保存密码」就是拿这条落 s_userInfo_data。*/
    private static final String PATH_BATCH_SET = "/v2/device/batch_set_props";
    /** 单/多属性读，页面轮询的主通道。*/
    private static final String PATH_PROP_GET = "/miotspec/prop/get";
    /** 属性写（开关、调温都走这条）。*/
    private static final String PATH_PROP_SET = "/miotspec/prop/set";
    /** 动作（模式切换之类）。*/
    private static final String PATH_ACTION = "/miotspec/action";
    /** 设备设置批量读（海拔/定位授权/防冻通知开关都在这）。*/
    private static final String PATH_SETTING_GET = "/v2/device/getsettingv2";
    /** 设备设置写。*/
    private static final String PATH_SETTING_SET = "/device/setsetting";
    /** 新架构（spec 门锁，如 4 Pro）用户/凭证云端存储的键（UserManager 里叫 cloudKeyUsers/Operations）。*/
    private static final String KEY_STD_LOCK_USERS = "prop.s_stdLockSync.users";
    private static final String KEY_STD_LOCK_OPS = "prop.s_stdLockSync.operations";
    /** 旧架构门锁的用户组云端存储读（{@code getThirdUserConfigsForOneKey}）。*/
    private static final String PATH_THIRD_USER_GET = "/user/get_third_user_config";
    /** 同上，写回（{@code setThirdUserConfigsForOneKey}）。*/
    private static final String PATH_THIRD_USER_SET = "/user/set_third_user_config";

    private static volatile boolean sInstalled;

    /** 同一条 path + 同一台设备只记一条应答日志，别把日志刷爆。*/
    private static final Set<String> sAnswered = new HashSet<>();

    /** "did|key" -> value：本进程内记住插件写过的设备设置。*/
    private static final java.util.Map<String, String> sSettings =
            new java.util.concurrent.ConcurrentHashMap<>();

    /** "did|prop" -> value：batch_set_props 写过的属性（s_userInfo_data 等），读回时原样给。*/
    private static final java.util.Map<String, String> sProps =
            new java.util.concurrent.ConcurrentHashMap<>();

    /** "model|key" -> data：旧架构门锁的用户组（third user config），读回时原样给。*/
    private static final java.util.Map<String, String> sThirdUser =
            new java.util.concurrent.ConcurrentHashMap<>();

    private RnCloudStub() {
    }

    public static void install(XC_LoadPackage.LoadPackageParam lpparam) {
        if (sInstalled) return;
        sInstalled = true;

        int ok = HookSniper.hook(lpparam.classLoader, GROUP, CL_SERVICE,
                new String[]{"callSmartHomeAPI"},
                HookSniper.Shape.of(null, "String", "String", "Callback"),
                "callSmartHomeAPI", CALL);
        // 同一个方法还有 ReadableMap 参数的重载：旧门锁插件的 getThirdUserConfigsForOneKey
        // 走的是这一版，只挂 String 版本会漏（用户组读不到就永远「未添加用户」）。
        int okMap = HookSniper.hook(lpparam.classLoader, GROUP, CL_SERVICE,
                new String[]{"callSmartHomeAPI"},
                HookSniper.Shape.of(null, "String", "ReadableMap", "Callback"),
                "callSmartHomeAPI", CALL);
        Log.d("RN 云端应答安装: callSmartHomeAPI=" + (ok + okMap) + "(str=" + ok + ",map=" + okMap + ")");
    }

    private static final XC_MethodHook CALL = new XC_MethodHook() {
        @Override
        protected void beforeHookedMethod(MethodHookParam param) {
            try {
                if (param.args == null || param.args.length < 3) return;
                String path = (String) param.args[0];
                String params = paramsToJson(param.args[1]);
                Object cb = param.args[2];
                if (path == null) return;

                String body;
                if (PATH_BATCH_GET.equals(path)) {
                    String did = firstSimDid(params);
                    if (did == null) return; // 真设备：原样走云端
                    body = batchGetBody(did, params);
                } else if (PATH_BATCH_SET.equals(path)) {
                    body = batchSetBody(params);
                } else if (PATH_PROP_GET.equals(path)) {
                    body = propGetBody(params);
                } else if (PATH_PROP_SET.equals(path)) {
                    body = propSetBody(params);
                } else if (PATH_ACTION.equals(path)) {
                    body = actionBody(params);
                } else if (PATH_SETTING_GET.equals(path)) {
                    body = settingGetBody(params);
                } else if (PATH_SETTING_SET.equals(path)) {
                    body = settingSetBody(params);
                } else if (PATH_THIRD_USER_GET.equals(path)) {
                    body = thirdUserGetBody(params);
                } else if (PATH_THIRD_USER_SET.equals(path)) {
                    body = thirdUserSetBody(params);
                } else {
                    return;
                }
                if (body == null) return;

                if (!invokeCallback(cb, Boolean.TRUE, body)) {
                    Log.w("RN 云端应答回不去: " + path);
                    return;
                }
                param.setResult(null);
                logOnce(path, body);
            } catch (Throwable t) {
                Log.w("RN callSmartHomeAPI 异常: " + HookUtil.shortMsg(t));
            }
        }
    };

    private static void logOnce(String path, String body) {
        String key = path + "|" + body.length();
        synchronized (sAnswered) {
            if (!sAnswered.add(key)) return;
        }
        Log.d("RN 本地应答 " + path + " → " + shorten(body));
    }

    /* ---------- /device/batchdevicedatas：隐私授权 + 已写属性回读 ---------- */

    /**
     * 请求：{@code [{"did":"...","props":["prop.s_auth_config","prop.s_userInfo_data"]}]}。
     * 应答：{@code {"code":0,"message":"ok","result":{"<did>":{"<prop>":"<值>"}}}}。
     *
     * <p>隐私授权给默认「已授权」；其他属性若被 {@code /v2/device/batch_set_props}
     * 写过（门锁保存密码落的就是 {@code prop.s_userInfo_data}），原样回；
     * 没写过的键不回 —— 插件拿不到会走自己的本地文件兜底，行为跟真机一致。
     */
    private static String batchGetBody(String did, String params) {
        try {
            JSONObject props = new JSONObject();
            auth(props, "prop.s_auth_config");

            JSONArray arr = paramsArray(params);
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.optJSONObject(i);
                    if (o == null) continue;
                    String reqDid = o.optString("did", "");
                    if (!did.equals(reqDid)) continue;
                    JSONArray keys = o.optJSONArray("props");
                    if (keys == null) continue;
                    for (int k = 0; k < keys.length(); k++) {
                        String key = keys.optString(k, "");
                        if (key.isEmpty() || props.has(key)) continue;
                        String value = sProps.get(did + "|" + key);
                        if (value == null && isSimLockDid(did)) {
                            // 新架构门锁（4 Pro 等）把「用户/凭证」放在云端 prop.s_stdLockSync.*：
                            // 假设备云端没有 → users 为空 → 首页永远「请添加用户 / 无法上锁」。
                            // 没被插件写过时补一份默认管理员（uid 0 = Owner）+ 1 条密码凭证，
                            // 页面按真机语义显示已有用户；插件后续写入仍以 sProps 里的为准。
                            if (KEY_STD_LOCK_USERS.equals(key)) value = defaultStdLockUsers();
                            else if (KEY_STD_LOCK_OPS.equals(key)) value = defaultStdLockOperations();
                        }
                        if (value != null) props.put(key, value);
                    }
                }
            }

            JSONObject result = new JSONObject();
            result.put(did, props);
            return envelope(result);
        } catch (Throwable t) {
            Log.w("RN 云端应答拼装失败: " + HookUtil.shortMsg(t));
            return null;
        }
    }

    /** 隐私授权键的值。*/
    private static void auth(JSONObject props, String key) throws Exception {
        JSONObject auth = new JSONObject();
        auth.put("privacyAuthed", true);
        props.put(key, auth.toString());
    }

    /* ---------- /v2/device/batch_set_props：批量写属性（保存密码） ---------- */

    /**
     * 插件「保存密码」的落库通道：{@code Service.smarthome.batchSetDeviceDatas}
     * → {@code MIOTRPC.standardCall("/v2/device/batch_set_props", [{did, props:{prop.xxx: 值}}])}。
     * 假设备云端不存在，真打过去只会拿到 {@code no did ... permit}，插件随后弹
     * 「操作失败-保存数据失败」。
     *
     * <p>这里按真机成功语义回 {@code {"code":0,"result":{}}}：插件收到成功后会执行
     * {@code setDataToLocalFile} 落本地缓存，并把写过的属性记进 {@link #sProps}，
     * 后面 {@link #PATH_BATCH_GET} 读回时原样给。请求里只要混了真设备就整包放行。
     */
    private static String batchSetBody(String params) {
        JSONArray req = paramsArray(params);
        if (req == null || req.length() == 0) return null;
        try {
            for (int i = 0; i < req.length(); i++) {
                JSONObject o = req.optJSONObject(i);
                if (o == null) continue;
                String did = o.optString("did", "");
                if (!Consts.isSimulatedDid(did)) return null; // 真设备：原样走云端
                JSONObject props = o.optJSONObject("props");
                if (props == null) continue;
                java.util.Iterator<String> it = props.keys();
                while (it.hasNext()) {
                    String key = it.next();
                    String value = props.optString(key, null);
                    if (key == null || value == null) continue;
                    sProps.put(did + "|" + key, value);
                    Log.d("RN 属性写入: " + did + " " + key + " len=" + value.length());
                }
            }
            return envelope(new JSONObject());
        } catch (Throwable t) {
            Log.w("RN batch_set_props 拼装失败: " + HookUtil.shortMsg(t));
            return null;
        }
    }

    /* ---------- /miotspec/prop/get：读属性 ---------- */

    /**
     * 请求形如 {@code {"params":[{"did":"...","siid":2,"piid":1}, ...]}}；
     * 应答按米家云格式逐条回 {@code {"did","siid","piid","code":0,"value","updateTime"}}。
     * 只要有一条是真设备就不接管，整包放行。
     */
    private static String propGetBody(String params) {
        JSONArray req = paramsArray(params);
        if (req == null || req.length() == 0) return null;
        Context ctx = DeviceListHook.context();
        JSONArray result = new JSONArray();
        int answered = 0;
        try {
            for (int i = 0; i < req.length(); i++) {
                JSONObject o = req.optJSONObject(i);
                if (o == null) continue;
                String did = o.optString("did", "");
                if (!Consts.isSimulatedDid(did)) return null; // 混了真设备：不接管
                int siid = o.optInt("siid", -1);
                int piid = o.optInt("piid", -1);
                if (!MiioCode.validProp(siid, piid)) continue;

                SimDevice dev = ConfigRepository.current().findEnabledByDid(did);
                MiotSpec spec = dev == null ? null : DeviceListHook.specOf(dev);
                Object value = DeviceStateStore.read(ctx, dev, spec, siid, piid);

                JSONObject item = new JSONObject();
                item.put("did", did);
                item.put("siid", siid);
                item.put("piid", piid);
                item.put("code", MiioCode.OK);
                item.put("value", value == null ? JSONObject.NULL : value);
                item.put("updateTime", System.currentTimeMillis());
                result.put(item);
                answered++;
            }
            if (answered == 0) return null;
            return envelope(result);
        } catch (Throwable t) {
            Log.w("RN prop/get 拼装失败: " + HookUtil.shortMsg(t));
            return null;
        }
    }

    /* ---------- /miotspec/prop/set：写属性 ---------- */

    private static String propSetBody(String params) {
        JSONArray req = paramsArray(params);
        if (req == null || req.length() == 0) return null;
        Context ctx = DeviceListHook.context();
        JSONArray result = new JSONArray();
        try {
            for (int i = 0; i < req.length(); i++) {
                JSONObject o = req.optJSONObject(i);
                if (o == null) continue;
                String did = o.optString("did", "");
                if (!Consts.isSimulatedDid(did)) return null;
                int siid = o.optInt("siid", -1);
                int piid = o.optInt("piid", -1);
                if (!MiioCode.validProp(siid, piid)) continue;
                if (!o.has("value")) continue;

                SimDevice dev = ConfigRepository.current().findEnabledByDid(did);
                MiotSpec spec = dev == null ? null : DeviceListHook.specOf(dev);
                // 夺舍转发（v207）：RN /miotspec/prop/set 通道也要触发主动下发。
                com.mijia.devicesim.bridge.ForwardBridge.tryActiveForward(ctx, dev, did,
                        siid, piid, com.mijia.devicesim.bridge.ForwardBridge.KIND_PROPERTY, o.opt("value"));
                Object applied = DeviceStateStore.write(ctx, dev, spec, siid, piid, o.opt("value"));

                JSONObject item = new JSONObject();
                item.put("did", did);
                item.put("siid", siid);
                item.put("piid", piid);
                item.put("code", MiioCode.OK);
                if (applied != null) item.put("value", applied);
                result.put(item);
                Log.d("RN 详情页写属性: " + did + " " + siid + "." + piid + "=" + applied);
            }
            return envelope(result);
        } catch (Throwable t) {
            Log.w("RN prop/set 拼装失败: " + HookUtil.shortMsg(t));
            return null;
        }
    }

    /* ---------- /miotspec/action：动作 ---------- */

    /**
     * 动作目前只回「成功」让页面别报错，并把参数记进日志 ——
     * 洗衣机的启动/暂停这类动作要按 spec 的 action 定义落到状态上，等看到真实请求再补。
     *
     * <p>两种包法都要认：热水器用 {@code {"params":[...]}}，洗衣机用
     * {@code {"params":{"did":...,"siid":6,"aiid":1,"in":[]}}}（实测）。
     */
    private static String actionBody(String params) {
        JSONObject obj = objectOf(params);
        if (obj != null) {
            JSONObject one = obj.optJSONObject("params");
            if (one == null) return null;
            if (!Consts.isSimulatedDid(one.optString("did", ""))) return null;
            Log.d("RN 动作请求: " + shorten(params));
            // 夺舍转发（v207）：RN /miotspec/action 单动作通道也要触发主动下发。
            try {
                String did = one.optString("did", "");
                int siid = one.optInt("siid", -1);
                int aiid = one.optInt("aiid", one.optInt("actionId", -1));
                com.mijia.devicesim.bridge.ForwardBridge.tryActiveForward(DeviceListHook.context(),
                        ConfigRepository.current().findEnabledByDid(did), did,
                        siid, aiid, com.mijia.devicesim.bridge.ForwardBridge.KIND_ACTION, one.opt("in"));
                // 本地 HA 补丁：上游动作通道只做夺舍转发，不通知 HA；门锁开锁走这条时 haMap 不触发。
                com.mijia.devicesim.bridge.HaBridge.onAction(DeviceListHook.context(), did, siid, aiid);
            } catch (Throwable ignored) {
            }
            try {
                return envelope(new JSONObject());
            } catch (Throwable t) {
                return null;
            }
        }
        JSONArray req = paramsArray(params);
        if (req == null || req.length() == 0) return null;
        for (int i = 0; i < req.length(); i++) {
            JSONObject o = req.optJSONObject(i);
            if (o == null) continue;
            if (!Consts.isSimulatedDid(o.optString("did", ""))) return null;
        }
        Log.d("RN 动作请求: " + shorten(params));
        // 夺舍转发（v207）：RN /miotspec/action 批量动作通道也要触发主动下发。
        for (int i = 0; i < req.length(); i++) {
            JSONObject o = req.optJSONObject(i);
            if (o == null) continue;
            try {
                String did = o.optString("did", "");
                int siid = o.optInt("siid", -1);
                int aiid = o.optInt("aiid", o.optInt("actionId", -1));
                com.mijia.devicesim.bridge.ForwardBridge.tryActiveForward(DeviceListHook.context(),
                        ConfigRepository.current().findEnabledByDid(did), did,
                        siid, aiid, com.mijia.devicesim.bridge.ForwardBridge.KIND_ACTION, o.opt("in"));
                // 本地 HA 补丁：批量动作通道同样补 HA 下发。
                com.mijia.devicesim.bridge.HaBridge.onAction(DeviceListHook.context(), did, siid, aiid);
            } catch (Throwable ignored) {
            }
        }
        try {
            return envelope(new JSONArray());
        } catch (Throwable t) {
            return null;
        }
    }

    /* ---------- /v2/device/getsettingv2 与 /device/setsetting：设备设置 ---------- */

    /**
     * 插件每次回前台都会读一次设置（{@code Service.smarthome.getDeviceSettingV2}）：
     * <pre>
     * {"did":"...","settings":["push_enable_35813","push_enable_35814",
     *                           "hightMode","latitude","locationAgree","showLocationRequestWindow"]}
     * </pre>
     * 读到的 {@code res.result.settings} 直接决定要不要弹「海拔模式」授权窗：
     * 插件里是 {@code var _requestLocation = (state.showLocationRequestWindow) !== "1"}
     * 以及 {@code locationAgree === "1" && highAltitudeMode != undefined} 才走正常路径。
     * 假设备云端没有这条记录 → 每次都当「没授权过」→ 每次弹窗。
     *
     * <p>默认值取「已同意 + 已检查海拔（普通模式）+ 防冻通知已开」，
     * 也就是真机用户点过一次同意之后的状态；写过的值记在本进程里，语义上和真机一致。
     */
    private static String settingGetBody(String params) {
        JSONObject req = objectOf(params);
        if (req == null) return null;
        String did = req.optString("did", "");
        if (!Consts.isSimulatedDid(did)) return null;

        JSONArray keys = req.optJSONArray("settings");
        JSONObject settings = new JSONObject();
        try {
            if (keys == null || keys.length() == 0) {
                // 不带 keys = 真机返回整包设置。插件用这份数据判断「有没有添加过用户」
                // （settings 里只要出现 keyid_* 就算添加过），所以本进程写过的全部回给插件；
                // 默认用户状态下再补一个凭证键，保证「未添加用户」不再误报。
                java.util.Iterator<java.util.Map.Entry<String, String>> it =
                        sSettings.entrySet().iterator();
                while (it.hasNext()) {
                    java.util.Map.Entry<String, String> e = it.next();
                    String k = e.getKey();
                    if (k == null || !k.startsWith(did + "|")) continue;
                    String plain = k.substring(did.length() + 1);
                    if (plain.isEmpty() || plain.equals("null")) continue;
                    settings.put(plain, e.getValue());
                }
                if (isSimLockDid(did) && !hasKeyId(settings)) {
                    settings.put(DEFAULT_KEYID_KEY, DEFAULT_KEYID_VALUE);
                }
            } else {
                for (int i = 0; i < keys.length(); i++) {
                    String key = keys.optString(i, "");
                    if (key.isEmpty()) continue;
                    String value = settingValue(did, key);
                    if (value == null && DEFAULT_KEYID_KEY.equals(key)) value = DEFAULT_KEYID_VALUE;
                    settings.put(key, value);
                }
            }
            JSONObject result = new JSONObject();
            result.put("settings", settings);
            return envelope(result);
        } catch (Throwable t) {
            Log.w("RN settings 读拼装失败: " + HookUtil.shortMsg(t));
            return null;
        }
    }

    /** 默认用户对应的凭证设置键：格式与真机 {@code 'keyid_' + parseInt(hex,16) + '_ali'} 一致。*/
    private static final String DEFAULT_KEYID_KEY = "keyid_2147614721_ali";
    /** 真机这个键存的是推送里的使用者名；值本身不影响「是否添加过用户」的判断。*/
    private static final String DEFAULT_KEYID_VALUE = "我";

    private static boolean hasKeyId(JSONObject settings) {
        java.util.Iterator<String> it = settings.keys();
        while (it.hasNext()) {
            if (it.next().contains("keyid_")) return true;
        }
        return false;
    }

    /**
     * 写设置：{@code {"did":"...","settings":{"locationAgree":"1"}}}。
     * 插件对结果只看成功/失败（{@code .catch(function () {})} 之后照常继续），回空 result 就够。
     */
    private static String settingSetBody(String params) {
        JSONObject req = objectOf(params);
        if (req == null) return null;
        String did = req.optString("did", "");
        if (!Consts.isSimulatedDid(did)) return null;
        JSONObject settings = req.optJSONObject("settings");
        if (settings != null) {
            java.util.Iterator<String> it = settings.keys();
            while (it.hasNext()) {
                String key = it.next();
                String value = settings.optString(key, null);
                if (key == null || value == null) continue;
                sSettings.put(did + "|" + key, value);
                Log.d("RN 设备设置写入: " + did + " " + key + "=" + value);
            }
        }
        try {
            return envelope(new JSONObject());
        } catch (Throwable t) {
            return null;
        }
    }

    /** 当前设置值：本进程写过的优先，否则给「真机用户已点过同意」那套默认值。*/
    private static String settingValue(String did, String key) {
        String live = sSettings.get(did + "|" + key);
        if (live != null) return live;
        if (key.startsWith("push_enable")) return "1";
        if ("locationAgree".equals(key)) return "1";
        if ("showLocationRequestWindow".equals(key)) return "1";
        // hightMode / latitude：ALTITUDE_MODE_CHECKED = "1" = 已检查、普通海拔
        if ("hightMode".equals(key)) return "1";
        if ("latitude".equals(key)) return "1";
        return null;
    }

    /* ---------- /user/get|set_third_user_config：旧架构门锁的用户组 ---------- */

    /**
     * 旧架构（MCN01 等）把用户组存在 third user config 里，实测请求：
     * <pre>
     * 读 {"model":"lumi.lock.mcn01","keys":[5500]}
     * 写 [{"model":"lumi.lock.mcn01","key":5500,"data":"{\"<did>\":{\"userGroupList\":[…]}}"}]
     * </pre>
     * 假设备云端没有这条记录，插件退到本地存储，两边都空就显示「未添加用户」。
     * 这里按真机语义接管：写过的原样记住、读回；从没写过就给一份默认用户
     * （1 个管理员 + 1 个开锁密码），页面立刻有用户可管。
     */
    private static String thirdUserGetBody(String params) {
        JSONObject req = objectOf(params);
        if (req == null) return null;
        String model = req.optString("model", "");
        if (!isSimLockModel(model)) return null; // 真门锁：原样走云端
        int key = 5500;
        JSONArray keys = req.optJSONArray("keys");
        if (keys != null && keys.length() > 0) key = keys.optInt(0, 5500);
        try {
            String data = sThirdUser.get(model + "|" + key);
            if (data == null) data = defaultLockUserData(model);
            // 真云端这条接口把内容放在顶层 data（插件 fetchThirdUserConfig 直接读 res.data，
            // SDK 的 _parseMainkeysValue 才会自己剥 result）。放进 result 里插件拿不到，
            // 用户组永远是空表 —— 用户管理页一片空白、首页一直「未添加用户」。
            JSONObject body = new JSONObject();
            body.put("code", MiioCode.OK);
            body.put("message", "ok");
            body.put("data", data);
            Log.d("RN 用户组读应答 " + model + " key=" + key + " len=" + data.length());
            return body.toString();
        } catch (Throwable t) {
            Log.w("RN 用户组读拼装失败: " + HookUtil.shortMsg(t));
            return null;
        }
    }

    private static String thirdUserSetBody(String params) {
        JSONArray req = paramsArray(params);
        if (req == null || req.length() == 0) return null;
        try {
            for (int i = 0; i < req.length(); i++) {
                JSONObject o = req.optJSONObject(i);
                if (o == null) continue;
                if (!isSimLockModel(o.optString("model", ""))) return null; // 混了真门锁：整包放行
            }
            for (int i = 0; i < req.length(); i++) {
                JSONObject o = req.optJSONObject(i);
                if (o == null) continue;
                String model = o.optString("model", "");
                int key = o.optInt("key", 5500);
                String data = o.optString("data", null);
                if (data == null) continue;
                sThirdUser.put(model + "|" + key, data);
                Log.d("RN 用户组写入 " + model + " key=" + key + " len=" + data.length());
            }
            return envelope(new JSONObject());
        } catch (Throwable t) {
            Log.w("RN 用户组写拼装失败: " + HookUtil.shortMsg(t));
            return null;
        }
    }

    /**
     * 新架构门锁（4 Pro）默认用户表，键是 uid：
     * <pre>{"0":{"uid":0,"type":0,...}}</pre>
     * type 0 对应 spec 里 user-type 的 {@code Owner}，插件 {@code hasOwner()} 就是按它判的。
     */
    private static String defaultStdLockUsers() {
        try {
            long now = System.currentTimeMillis() / 1000;
            JSONObject owner = new JSONObject();
            owner.put("uid", 0);
            owner.put("type", 0);
            owner.put("code", 0);
            owner.put("name", "我");
            owner.put("avatar", "custom");
            owner.put("time", now);
            JSONObject users = new JSONObject();
            users.put("0", owner);
            return users.toString();
        } catch (Throwable t) {
            Log.w("RN 默认用户拼装失败: " + HookUtil.shortMsg(t));
            return null;
        }
    }

    /**
     * 新架构门锁默认凭证表，键是 oid：{@code {"1":{"uid":0,"oid":1,"method":3,...}}}。
     * method 3 = spec 里 operation-method 的 {@code PassWord}；插件把它当分组键，
     * 只要 Owner 名下有任意一条凭证，首页就不会再顶「请添加用户」。
     */
    private static String defaultStdLockOperations() {
        try {
            long now = System.currentTimeMillis() / 1000;
            JSONObject pwd = new JSONObject();
            pwd.put("uid", 0);
            pwd.put("oid", 1);
            pwd.put("method", 3);
            pwd.put("code", 0);
            pwd.put("name", "密码 01");
            pwd.put("time", now);
            JSONObject ops = new JSONObject();
            ops.put("1", pwd);
            return ops.toString();
        } catch (Throwable t) {
            Log.w("RN 默认凭证拼装失败: " + HookUtil.shortMsg(t));
            return null;
        }
    }

    /** 默认用户：1 个管理员，带 1 个开锁密码；结构与插件自己写回来的 deviceData 一致。*/
    private static String defaultLockUserData(String model) throws Exception {        JSONObject password = new JSONObject();
        password.put("groupId", 1);
        password.put("id", 1);
        password.put("name", "密码 01");
        password.put("number", 1);
        password.put("authority", 1);
        password.put("type", 2);
        password.put("timeInternal", 0);

        JSONObject group = new JSONObject();
        group.put("userGroupId", 1);
        group.put("userGroupType", 1);
        group.put("passwordList", new JSONArray().put(password));
        group.put("fingerprintList", new JSONArray());
        group.put("nfcList", new JSONArray());

        JSONObject deviceData = new JSONObject();
        deviceData.put("userGroupList", new JSONArray().put(group));

        JSONObject byDid = new JSONObject();
        byDid.put(simDidOfModel(model), deviceData);
        return byDid.toString();
    }

    /** 该 did 是不是「模拟 + 门锁」。*/
    private static boolean isSimLockDid(String did) {
        try {
            com.mijia.devicesim.core.SimDevice dev = ConfigRepository.current().findEnabledByDid(did);
            return dev != null && dev.model != null && dev.model.contains(".lock.");
        } catch (Throwable t) {
            return false;
        }
    }

    /** 该 model 下有没有模拟门锁设备。*/
    private static boolean isSimLockModel(String model) {
        if (model == null || !model.contains(".lock.")) return false;
        try {
            for (com.mijia.devicesim.core.SimDevice d : ConfigRepository.current().devices) {
                if (d != null && d.enabled && model.equals(d.model)) return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    /** 型号对应的第一台模拟设备 did；找不到给空串（结构仍然合法）。*/
    private static String simDidOfModel(String model) {
        try {
            for (com.mijia.devicesim.core.SimDevice d : ConfigRepository.current().devices) {
                if (d != null && d.enabled && model.equals(d.model)) return d.did;
            }
        } catch (Throwable ignored) {
        }
        return "";
    }

    /* ---------- 小工具 ---------- */

    /**
     * 参数可能是 String，也可能是 RN 的 {@code ReadableMap}/{@code ReadableArray}
     * （插件不同调用点用了不同重载）。统一转成 JSON 文本，后面的解析只认文本。
     */
    private static String paramsToJson(Object arg) {
        if (arg == null) return null;
        if (arg instanceof String) return (String) arg;
        try {
            Method toMap = arg.getClass().getMethod("toHashMap");
            Object map = toMap.invoke(arg);
            if (map instanceof java.util.Map) return new JSONObject((java.util.Map<?, ?>) map).toString();
        } catch (Throwable ignored) {
        }
        try {
            Method toList = arg.getClass().getMethod("toArrayList");
            Object list = toList.invoke(arg);
            if (list instanceof java.util.List) return new JSONArray((java.util.List<?>) list).toString();
        } catch (Throwable ignored) {
        }
        return arg.toString();
    }

    private static JSONObject objectOf(String params) {
        if (params == null || params.isEmpty()) return null;
        try {
            String text = params.trim();
            return text.startsWith("{") ? new JSONObject(text) : null;
        } catch (Throwable t) {
            return null;
        }
    }

    private static String envelope(Object result) throws Exception {
        JSONObject body = new JSONObject();
        body.put("code", MiioCode.OK);
        body.put("message", "ok");
        body.put("result", result);
        return body.toString();
    }

    /** 兼容 {@code {"params":[...]}} / {@code [...]} 两种请求包法。*/
    private static JSONArray paramsArray(String params) {
        if (params == null || params.isEmpty()) return null;
        try {
            String text = params.trim();
            if (text.startsWith("[")) return new JSONArray(text);
            JSONObject o = new JSONObject(text);
            JSONArray arr = o.optJSONArray("params");
            return arr;
        } catch (Throwable t) {
            return null;
        }
    }

    /** 请求体里第一个假 did；真设备返回 null。*/
    private static String firstSimDid(String params) {
        JSONArray arr = paramsArray(params);
        if (arr == null) {
            try {
                String did = new JSONObject(params.trim()).optString("did", "");
                return Consts.isSimulatedDid(did) ? did : null;
            } catch (Throwable t) {
                return null;
            }
        }
        for (int i = 0; i < arr.length(); i++) {
            JSONObject o = arr.optJSONObject(i);
            if (o == null) continue;
            String did = o.optString("did", "");
            if (Consts.isSimulatedDid(did)) return did;
        }
        return null;
    }

    private static String shorten(String text) {
        if (text == null) return "null";
        return text.length() <= 220 ? text : text.substring(0, 220) + "…";
    }

    /** 按 RN 回调约定 {@code invoke(Object[])} 回值；回不去返回 false 让原方法继续跑。*/
    private static boolean invokeCallback(Object callback, Object... values) {
        if (callback == null) return false;
        try {
            Method m = callback.getClass().getMethod("invoke", Object[].class);
            m.setAccessible(true);
            m.invoke(callback, new Object[]{values});
            return true;
        } catch (Throwable t) {
            Log.w("RN 云端应答 invoke 失败: " + HookUtil.shortMsg(t));
            return false;
        }
    }
}

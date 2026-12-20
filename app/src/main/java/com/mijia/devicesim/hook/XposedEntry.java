/*
 * Author: Ctrl-Ling
 * Last Modified By: Ctrl-Ling
 * Last Modified At: 2026-12-20 21:20:00 +08:00
 */
package com.mijia.devicesim.hook;

import android.content.Context;

import com.mijia.devicesim.core.ConfigRepository;
import com.mijia.devicesim.core.Consts;
import com.mijia.devicesim.core.DeviceStateStore;
import com.mijia.devicesim.core.HookReport;
import com.mijia.devicesim.core.Log;
import com.mijia.devicesim.core.ModuleContext;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * 模块入口（{@code assets/xposed_init} 里写的就是这个类）。
 *
 * <p>大白话：LSPosed 往米家每个进程里塞模块时都会调 {@link #handleLoadPackage}，
 * 我们在这里按进程分工，把四类钩子挂上：
 * <ol>
 *   <li>{@link SimContextHolder}：先弄到一个 Context，后面读配置全靠它；</li>
 *   <li>{@link HookRegistry} + {@link DeviceListHook}：把假设备塞进设备列表和 Home 的 did 名单；</li>
 *   <li>{@link SpecPanelHook}：面板点开关不联网，走本地状态机；</li>
 *   <li>{@link CloudSyncGuard}：云端下发列表时别把假设备冲掉。</li>
 * </ol>
 *
 * <p>另外本模块也会被注入到自己身上（用户手动在工作区里勾上本模块时），所以界面进程会走到
 * {@link #hookSelf()} —— 用「自挂探针」证明框架确实在给本模块下钩子，界面上的「已生效」不是猜的。
 * v572：{@code xposed_scope} 推荐列表里已去掉本模块自己 —— LSPosed 不会给模块自勾，
 * 列在推荐项里只会让用户白勾。
 */
public class XposedEntry implements IXposedHookLoadPackage {

    private static final String TAG = Consts.LOG_TAG;
    private static volatile boolean sTargetInstalled;
    private static volatile boolean sBooted;

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
        if (lpparam == null || lpparam.packageName == null) return;

        if (Consts.MODULE_PACKAGE.equals(lpparam.packageName)) {
            hookSelf();
            return;
        }
        // v469：万能遥控进程——只挂红外发射口，把按键波形抄给「生成红外shell命令」页。
        // 和米家/小爱两条链路完全独立，只勾万能遥控也能单独工作。
        if (Consts.IR_REMOTE_PACKAGE.equals(lpparam.packageName)) {
            IrCaptureHook.install(lpparam);
            return;
        }
        // 手机小爱：只挂系统 TextView.setText，拿用户说的话 -> 口令表 -> HA。
        // 与米家那条链路完全独立，不注入米家时也能单独生效（LSPosed 只勾小爱即可）。
        for (String voicePkg : Consts.VOICE_PACKAGES) {
            if (voicePkg.equals(lpparam.packageName)) {
                XiaoaiTextHook.install(lpparam);
                return;
            }
        }
        if (!Consts.TARGET_PACKAGE.equals(lpparam.packageName)) return;
        if (sTargetInstalled) return;
        sTargetInstalled = true;

        String process = lpparam.processName == null ? "?" : lpparam.processName;
        HookReport.setProcess(process);
        XposedBridge.log(TAG + " 载入，进程=" + process);
        try {
            SimContextHolder.install(lpparam);
            Context ctx = SimContextHolder.get();
            if (ctx != null) {
                bootstrap(ctx);
                // 米家进程已经活着才启用模块时，Instrumentation 那条拿 Application 的
                // 钩子已经过了；这里用反射兜底拿到的 Application 再挂一次生命周期触发。
                if (ctx instanceof android.app.Application) {
                    HaUiSyncTrigger.install((android.app.Application) ctx);
                }
            }

            // 侦察兵最先上线：后面所有「类可能还没加载」的挂点都由它等着，
            // 页面类进内存时自动交给狙击手补挂（见 HookScout / HookSniper）
            HookScout.install(lpparam);
            HookRegistry.install(lpparam);
            DeviceListHook.install(lpparam);
            // v349：自动抓取账号里所有家庭的 did 归属，不必手动把每个家庭切一遍
            HomeAutoScanHook.install(lpparam);
            // 米家侧删除/解绑假设备 → 写墓碑，模块界面收到后确认同步（官方删除语义）
            DeviceRemovalHook.install(lpparam);
            // 新版首页房间列表的出口兜底：HomeManager 的 (Room)->List 返回后按房间补假设备
            // （新版首页不再读 Home#getDids，而是按 did 解析 Device 后过滤，见 HomeRoomDeviceHook 注释）
            HomeRoomDeviceHook.install(lpparam);
            // 「常用 / 全部」两个聚合 tab 的设备仓库出口：ixn.(String)->List 返回后补模拟设备
            // （默认 tab 走 OooO0o 频次列表 + getDeviceByDid 二次解析，假 did 必被丢，见 NormalRoomDeviceHook 注释）
            NormalRoomDeviceHook.install(lpparam);
            // 「全屋」tab（默认首页）真正的设备来源：homeroom 频次设备仓库 (String)->List 出口，
            // 假 did 不在频次表里永远解析不到，这条不补首页就一直是空的（见 FreqDeviceHook 注释）
            FreqDeviceHook.install(lpparam);
            // 自动化触发条件：假设备没有云端场景配置会被过滤掉，这里给它们补一份；
            // 选设备页还会用 _m_j.dxe#OooOO0(did) 二次解析，同一条路直接放行（见 SceneConfigHook 注释）
            defer(() -> SceneConfigHook.install(lpparam));   // v425：页面级挂点，推迟到首帧之后
            // 11.10.623 真正的保存出口（t5n.OooOooo / x0p.OooO0OO）含模拟设备就地判成功；
            // v93/v111 的 dpd/o29 死点位已删（见 SceneCreateLocalHook 注释）
            defer(() -> SceneCreateLocalHook.install(lpparam));   // v425：页面级挂点，推迟到首帧之后
            // 保存成功但「智能」tab 列表不见：623 列表行是 qjq，解析完按本地场景表补行
            defer(() -> SceneListLocalHook.install(lpparam));   // v425：页面级挂点，推迟到首帧之后
            // 补出来的 #行云端查不到详情，米家会把它记进「正在拉详情」集合且永远还不掉，
            // 而长按多选的入口第一句就是「该集合非空 → 弹操作失败」；这里把本地 id 的详情请求就地跳过
            defer(() -> SceneDetailGuard.install(lpparam));   // v425：页面级挂点，推迟到首帧之后
            // 本地场景查不到场景对象，选择态刷新时重命名/复制/删除三个按钮全被算成「不可用」；
            // 这里对「恰好选中一条本地场景」强制显示底栏三个按钮，点击走本地改名/复制/删除
            // （见 SceneMenuLocalHook 注释）
            defer(() -> SceneMenuLocalHook.install(lpparam));   // v425：页面级挂点，推迟到首帧之后
            // 选设备页的数据源遍历的是 Room#getDids()/Home#getDids()，假 did 不在名单里就遍历不到；
            // 按房间名把启用中的模拟设备补进名单（见 RoomDidsHook 注释）
            defer(() -> RoomDidsHook.install(lpparam));   // v425：页面级挂点，推迟到首帧之后
            // 选完设备之后那一页「可触发能力列表」：本地 TCA 库里没有假型号，靠这里补数据（见 SceneTcaDataHook）
            defer(() -> SceneTcaDataHook.install(lpparam));   // v425：页面级挂点，推迟到首帧之后
            // 11.10.623 起能力页改走 specscene 新仓库，旧挂点全失效；这层把假 did 的查询改成
            // 「必走远端 + 借同品类型号」，页面才列得出可触发能力（见 SceneTcaSeedHook 注释）
            defer(() -> SceneTcaSeedHook.install(lpparam));   // v425：页面级挂点，推迟到首帧之后
            // 编辑页「不在当前家庭/部分功能已失效/创建点不了」：623 把家庭判定搬进
            // lhr$OooO0O0 的四个谓词，这里对启用中的模拟 did 一律放行（见 SceneDeviceStateHook）
            defer(() -> SceneDeviceStateHook.install(lpparam));   // v425：页面级挂点，推迟到首帧之后
            // 选设备页总出口：623 的 SpecSceneDeviceListViewModel 按「本地 TCA 库有没有可触发能力」
            // 过滤，模拟 did 永远过不了；这里补名单 + 并入 TCA 结果集（见 ScenePickerListHook）
            defer(() -> ScenePickerListHook.install(lpparam));   // v425：页面级挂点，推迟到首帧之后
            // 同一症状的校验码层兜底：a38 单条校验码 + who 汇总校验码对模拟设备清零，
            // 黄条和「创建」闸门都吃这组码（见 SceneValidationHook）
            defer(() -> SceneValidationHook.install(lpparam));   // v425：页面级挂点，推迟到首帧之后
            // 卡片页「更多操作」：恢复米家原插件链路，只打点不拦截（见 CardMoreActionHook）
            CardMoreActionHook.install(lpparam);
            SpecPanelHook.install(lpparam);
            // 详情页真正常走的那条：插件 Host API（getPropertyValues / setPropertyValue / doAction /
            // getDeviceProp）。不挂这层，页面读不到假设备属性就弹「数据获取异常」、控件全灰、开关点了没反应
            HostApiPanelHook.install(lpparam);
            // v379 观测：详情页首次读值到底叫了实现类的哪个方法（见 HostApiProbe 注释）
            // v411：诊断探针可在「更多开关」关掉，默认开保持原诊断行为
            if (ConfigRepository.current().probesEnabled) {
                deferProbe(() -> HostApiProbe.install(lpparam));   // v427：诊断探针，首帧 8 秒后再扫
            } else {
                HookReport.skip("probes", "HostApiProbe", "用户已关闭诊断探针");
            }
            // v380 观测：JS 手里的 Provider 对象（JSI 直调）被叫了哪些方法——
            // 属性读不走 NativeModule，也不走 HostApi，只能在这层现形（见 RnProviderProbe）
            if (ConfigRepository.current().probesEnabled) {
                deferProbe(() -> RnProviderProbe.install(lpparam));   // v427：诊断探针，首帧 8 秒后再扫
            } else {
                HookReport.skip("probes", "RnProviderProbe", "用户已关闭诊断探针");
            }
            // 上游 v367（issue #7）：首页卡片快捷按钮 ↔ 详情页双向同步——卡片写落状态机、
            // 卡片读被状态机覆盖、假设备卡片 RPC 本地回成功；并通过 WriteListener 反向推卡片。
            CardPropSyncHook.install(lpparam);
            // v585：系统控制中心「融合设备中心」的在线态不在主进程里算 —— 它经
            // content://com.xiaomi.smarthome.control_state（米家 :widgetControl 进程）取数，
            // 在线与否只认云端那张 is_online 表。这里把假 did 补进去，虚拟设备才不显示离线
            // （见 ControlCenterStateHook 注释）
            ControlCenterStateHook.install(lpparam);
            // 首页卡片大小三档（v632）：模拟设备没有 comFlag/云端大卡配置，档位由模块回答
            CardSizeHook.install(lpparam);
            // v643：自定义设备图标最后一公里 —— 宿主两处门只放 https 前缀，给的假 https 地址
            // 在这里被换成本地 content://（见 IconDrawHook 注释与 docs/HOOKS.md 附一百零六）
            IconDrawHook.install(lpparam);
            // v653：真实设备换图标 —— 在 Device.getIcon()/getLogo() 处回答本模块的图标映射
            // （模拟设备那批是造 bean 时写字段，这里只碰真实 did，见 RealIconHook 注释）
            RealIconHook.install(lpparam);
            // v588：融合面板/首页 spec 卡的控制不走详情页那几条通道 —— 它自己拼
            // /miotspec/prop/set 与 /miotspec/action（DeviceCardApi$SpecPropertyApi /
            // $SpecActionApi）。假 did 在云端不存在，所以卡片点得动但设备不动。
            // 这里把「整批都是模拟设备」的下发接进本地状态机（见 SpecCardWriteStub 注释）
            SpecCardWriteStub.install(lpparam);
            // RN 插件页（PluginRNActivity）的观测层：桥上每一句 JS→native 调用打一行，
            // 用来定位详情页到底从哪个 NativeModule 读属性（见 RnBridgeProbe 注释）
            if (ConfigRepository.current().probesEnabled) {
                deferProbe(() -> RnBridgeProbe.install(lpparam));   // v427：诊断探针，首帧 8 秒后再扫
            } else {
                HookReport.skip("probes", "RnBridgeProbe", "用户已关闭诊断探针");
            }
            // RN 详情页真正的数据闸口：MIOTSpec.getSpecString / getProperty / setProperty。
            // 页面打开时 did 传的是 null，拿不到 spec 就永远「加载中」、控件全灰（见 RnSpecHook 注释）
            RnSpecHook.install(lpparam);
            // RN 页面进页面只读一次 doGetConstants.propInfo 且不轮询属性：这份值是云端缓存
            // 描出来的空壳，详情页因此把开关画成「关」。用状态机的值重写它（见 RnPropInfoHook）
            RnPropInfoHook.install(lpparam);
            // v381：RN 详情页的属性读最终落到 DeviceCardApi.OooOO0o → HTTP /miotspec/prop/get，
            // 假设备云端不存在 → 页面永远画默认「关灯」。这层对全模拟批次用状态机就地应答（见 SpecCardReadStub）
            SpecCardReadStub.install(lpparam);
            // v384：「更多操作 → 设备控制页」走 PluginRNActivity 的 subscribeDeviceV2，
            // 订阅成功后只等云端推送；假设备收不到推送 → 页面永远默认「关灯」。这层对模拟设备
            // 就地回 onSuccess + onReceive（状态机快照），退出重进照样拿到当前值（见 SpecSubscribeStub）
            SpecSubscribeStub.install(lpparam);
            // spec 下发之后插件还要查一次云端隐私授权（/device/batchdevicedatas），
            // 假设备云端不存在 → code -1018，页面卡在「加载中」；这条由本地直接回「已授权」（见 RnCloudStub）
            RnCloudStub.install(lpparam);
            // 新版 RN 插件不经 Service 模块，走 JSI 直调 callMethodFromCloud：同一条本地状态机回答
            // get_properties / set_properties / action（见 RnDeviceCallStub）
            RnDeviceCallStub.install(lpparam);
            // 走蓝牙网关的假设备（子擎存在传感器 / 人体传感器 2 这类 BLE  accessory）：
            // 插件页会问「网关连上没」，云端答案永远是没连 → 顶部红条「未连接蓝牙网关」；
            // 这层只对启用的假 mac/did 回「已连接」（见 BleGatewayStub 注释）
            defer(() -> BleGatewayStub.install(lpparam));   // v425：页面级挂点，推迟到首帧之后
            // 门锁这类直连 BLE 的插件页：JS 的 connect / checkBleConnectedFromNative 对
            // 模拟 mac 一律回「已连接」，否则点「添加用户」弹「蓝牙未连接」（见 BleConnectStub）
            defer(() -> BleConnectStub.install(lpparam));   // v425：页面级挂点，推迟到首帧之后
            // 门锁这类直连 BLE 的插件页：补「虚拟外设」应答层 —— 连上后广播服务/特征值发现，
            // setNotify / write 回成功，batteryInfo / addPassword 造应答帧；否则点「下一步」
            // 会因为 _notifyState=notifyError 静默失败（见 LockBleSimStub）
            defer(() -> LockBleSimStub.install(lpparam));   // v425：页面级挂点，推迟到首帧之后
            // 上游 v362：4 Pro（xiaomi.lock.s1）这类新协议门锁走 spec-over-BLE，
            // 原生 SpecManager 对假设备一律 -1008，页面读不到电量就顶「电量不足」；
            // 在 RN 原生模块出口本地应答，真设备原样放行（见 SpecOverBleStub）
            defer(() -> SpecOverBleStub.install(lpparam));   // v425：页面级挂点，推迟到首帧之后
            // 门锁「验证安全密码」UI 层绕过（仅模拟设备）：让 JS 认为密码正确、继续发起
            // unlock action，动作仍走 RnDeviceCallStub → HA。真设备不碰（见 LockPasswordBypass 注释）
            defer(() -> LockPasswordBypass.install(lpparam));   // v425：页面级挂点，推迟到首帧之后
            // 账号级「验证安全密码」弹窗（PaymentCheckPasswordActivity）绕过：
            // 真机定位确认门锁那个密码框是账号支付级校验、不是蓝牙密码，v180 挂错链。
            // 这条走 Activity 成功路径直接放行，让门锁详情页不再被挡（见 SecurityPasswordBypass 注释）
            defer(() -> SecurityPasswordBypass.install(lpparam));   // v425：页面级挂点，推迟到首帧之后
            // 插件宿主自带的「设备 PIN」判断（PluginHostActivity.doCreate → openVerfyPincode）：
            // 模拟门锁进门锁操作页时被拉去「验证安全密码」，这里在判断出口吞掉调用（见 DevicePinVerifyBypass 注释）
            defer(() -> DevicePinVerifyBypass.install(lpparam));   // v425：页面级挂点，推迟到首帧之后
            // 「更多操作」的标准插件候选兜底：本机元配置白名单里有型号，但服务端 category 映射没下发时补上候选
            defer(() -> StdPluginRouteHook.install(lpparam));   // v425：页面级挂点，推迟到首帧之后
            CloudSyncGuard.install(lpparam);
            defer(() -> AddFlowHook.install(lpparam));   // v425：页面级挂点，推迟到首帧之后
            // 「设备已重置 → 扫描中」这一页的原生卡片注入 + 点击短路（重写版，见 ScanPageHook 注释）
            defer(() -> ScanPageHook.install(lpparam));   // v425：页面级挂点，推迟到首帧之后
            // 蓝牙型号的「扫描设备」页（ScanChooseBluetoothDeviceV2），另一套字段、同一个思路
            defer(() -> BleScanPageHook.install(lpparam));   // v425：页面级挂点，推迟到首帧之后

            HookReport.ok("entry", process, "首屏挂点安装完成，共 " + HookUtil.installedCount() + " 个挂点");
            publishSoon();
            // v425：场景 / 门锁 BLE / 扫描页 / 诊断探针这些「页面级」挂点，统一推迟到首帧之后。
            // 原来一次冷启动要在 2 秒内挂 300+ 个方法（诊断包里 install 段 46587→48874 就是这段），
            // 模块更新后第一次打开米家就卡在这里。首屏真正需要的是列表/属性/卡片这条链，已在上面挂完。
            scheduleDeferred(process);
        } catch (Throwable t) {
            // 任何一步炸了都不能把米家带崩
            HookUtil.hookFailed("entry", process, t);
            XposedBridge.log(TAG + " 安装钩子异常: " + t);
        }
    }

    /* ---------- v425：页面级挂点延迟安装 ---------- */

    private static final long DEFERRED_INSTALL_DELAY_MS = 1200L;
    private static final long PROBE_INSTALL_DELAY_MS = 8000L;
    private static final java.util.List<Runnable> sDeferred = new java.util.ArrayList<>();
    private static final java.util.List<Runnable> sProbes = new java.util.ArrayList<>();

    private static void defer(Runnable r) {
        synchronized (sDeferred) {
            sDeferred.add(r);
        }
    }

    private static void deferProbe(Runnable r) {
        synchronized (sProbes) {
            sProbes.add(r);
        }
    }

    /**
     * v427：延迟挂点从「主线程 postDelayed」改成「后台线程」。
     *
     * <p>v425 的 1.2 秒只是排队，实际执行仍然在主线程：v426 的诊断包里延迟组从 1.3 秒
     * 拖到 5.0 秒才跑完（场景 0.4 秒、探针 0.8 秒，中间全是等主线程空档），而这段时间
     * 正好是米家自己加载首屏的时间，所以「首次打开」依旧卡。现在这批挂点在
     * mijia-hook-defer 线程上跑，主线程只负责装完后刷新一次界面。
     *
     * <p>诊断探针（HostApiProbe / RnProviderProbe / RnBridgeProbe）要反射铺开几百个方法，
     * 单独再往后放 8 秒。
     */
    private static void scheduleDeferred(final String process) {
        Thread t = new Thread(() -> {
            try {
                Thread.sleep(DEFERRED_INSTALL_DELAY_MS);
            } catch (InterruptedException ignored) {
            }
            int ok = runAll(sDeferred);
            HookReport.ok("entry", "deferred", "延迟挂点完成 " + ok + " 个");
            publishSoon();
            try {
                Thread.sleep(PROBE_INSTALL_DELAY_MS);
            } catch (InterruptedException ignored) {
            }
            int probeOk = runAll(sProbes);
            if (probeOk > 0) {
                HookReport.ok("entry", "probes", "诊断探针完成 " + probeOk + " 个");
                publishSoon();
            }
        }, "mijia-hook-defer");
        t.setDaemon(true);
        t.setPriority(Thread.NORM_PRIORITY - 1);
        t.start();
    }

    private static int runAll(java.util.List<Runnable> list) {
        java.util.List<Runnable> copy;
        synchronized (list) {
            copy = new java.util.ArrayList<>(list);
            list.clear();
        }
        int ok = 0;
        for (Runnable r : copy) {
            try {
                r.run();
                ok++;
            } catch (Throwable t) {
                XposedBridge.log(TAG + " 延迟挂点失败: " + t);
            }
        }
        return ok;
    }

    /**
     * Context 一到就做的初始化：读配置、观察变更、加载状态机。
     * 由 {@link SimContextHolder#attach} 回调过来，所以只跑一次。
     */
    static void bootstrap(Context ctx) {
        if (ctx == null || sBooted) return;
        sBooted = true;
        try {
            ModuleContext.of(ctx);
            ConfigRepository.init(ctx);
            DeviceStateStore.init(ctx);
            com.mijia.devicesim.bridge.HaBridge.init(ctx);
            // v352：真设备种子补全依赖配置，而 install() 早于 bootstrap()（那时配置还是空的）。
            // 配置一就绪就补一次转发目标（射频控制器等只在某些出口出现的真设备），随后
            // 每次配置变更（用户绑定/解绑）也重跑，保证选择器里始终能看到已绑定的真设备。
            // v353：绑定真实设备开关默认关，整条真设备链路空转；这里监听 0→1 的跳变，
            // 打开瞬间补一次全家庭重扫 + 种子补全，不必等米家下次刷新列表。
            final boolean[] bindingWasOn = {false};
            ConfigRepository.addListener(new Runnable() {
                @Override
                public void run() {
                    // v374：界面「同步 HA 设备状态」请求（config.haSyncReq）
                    HaSyncWatchdog.onConfigChanged(SimContextHolder.get());
                    DeviceListHook.reseedAndRefresh();
                    boolean on = DeviceListHook.bindingEnabled();
                    if (on && !bindingWasOn[0]) {
                        HomeAutoScanHook.requestRescan();
                    }
                    bindingWasOn[0] = on;
                }
            });
            // 夜间自查第 20 轮：Provider 每次 put/delete spec 都 notify PATH_SPEC，但上面那个
            // 观察者只盯 PATH_CONFIG —— 给米家进程侧的 spec 正缓存补上跨进程作废入口，
            // 否则模块界面换了同型号 spec 后，这边仍按旧 spec 渲染面板与自动化直到进程重启。
            com.mijia.devicesim.core.SpecRepository.watchSpecChanges(ctx);
            // v374：先装上监听端，再补一次冷启动的残留检查
            HaSyncWatchdog.install(ctx);
            bindingWasOn[0] = DeviceListHook.bindingEnabled();
            DeviceListHook.reseedAndRefresh();
            // v206：语音本地米家转发——监听小爱进程写的命令队列，借宿主 API 驱动真设备
            com.mijia.devicesim.bridge.VoiceCmdExecutor.install(ctx);
            // v406：小爱语音登记的「X分钟后开关设备」一次性任务，由米家进程常驻执行
            com.mijia.devicesim.bridge.DelayedVoiceRunner.install(ctx);
            // v457：shell/脚本控制命令——模拟设备走状态写通道，真设备借宿主 API 下发
            com.mijia.devicesim.bridge.CmdExecutor.install(ctx);
            HookReport.ok("bootstrap", ctx.getClass().getName(),
                    "配置设备数=" + ConfigRepository.current().size());
            publishSoon();
        } catch (Throwable t) {
            sBooted = false;
            HookUtil.hookFailed("bootstrap", "ConfigRepository/DeviceStateStore", t);
        }
    }

    /** 报告落 Provider：界面「钩子命中」页读这个；Provider 不通时留根目录兜底。*/
    static void publishSoon() {
        try {
            Context ctx = SimContextHolder.get();
            if (ctx == null) return;
            HookReport.publish(ctx);
        } catch (Throwable t) {
            Log.v("报告发布失败: " + HookUtil.shortMsg(t));
        }
    }

    /* ---------- 自挂激活检测 ---------- */

    /**
     * 探针在 {@link ActivationProbe} 里，挂上以后界面就能读到真实激活状态。
     * 单独一个类是因为界面进程不能加载带 Xposed 签名的类（stubs 是 compileOnly，运行时不存在）。
     */
    private static void hookSelf() {
        try {
            XposedHelpers.findAndHookMethod(ActivationProbe.class, "probe", int.class, new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    param.setResult(true);
                }
            });
        } catch (Throwable ignored) {
            // 模块不在自己作用域里，探针会如实返回 false
        }
    }

}

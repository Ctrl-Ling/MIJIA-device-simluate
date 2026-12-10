# 门锁模拟：虚拟 BLE 外设与验收流程

<cite>
**本文档引用的文件**   
- [LockBleSimStub.java](file://app/src/main/java/com/mijia/devicesim/hook/LockBleSimStub.java)
- [BleConnectStub.java](file://app/src/main/java/com/mijia/devicesim/hook/BleConnectStub.java)
- [HookRegistry.java](file://app/src/main/java/com/mijia/devicesim/hook/HookRegistry.java)
- [AddFlowHook.java](file://app/src/main/java/com/mijia/devicesim/hook/AddFlowHook.java)
- [XposedEntry.java](file://app/src/main/java/com/mijia/devicesim/hook/XposedEntry.java)
- [Consts.java](file://app/src/main/java/com/mijia/devicesim/core/Consts.java)
- [SimConfig.java](file://app/src/main/java/com/mijia/devicesim/core/SimConfig.java)
- [HookUtil.java](file://app/src/main/java/com/mijia/devicesim/hook/HookUtil.java)
</cite>

## 目录

1. [定位与设计目标](#定位与设计目标)
2. [Hook 入口与安装时机](#hook-入口与安装时机)
3. [服务族与特征值设计](#服务族与特征值设计)
4. [setNotify → writeHexString → CRC 应答链路](#setnotify--writexerstring--crc-应答链路)
5. [加密直通与发现事件 Context 锚定](#加密直通与发现事件-context-锚定)
6. [凭证回发与验收页推进机制](#凭证回发与验收页推进机制)
7. [触发方式与现象判断](#触发方式与现象判断)
8. [排错清单](#排错清单)
9. [帧构造参考与扩展新品牌门锁服务的步骤](#帧构造参考与扩展新品牌门锁服务的步骤)
10. [结论](#结论)

## 定位与设计目标

`LockBleSimStub` 是一个「纯 native 出口层的假智能门锁」实现，它只做一件事：**把米家锁添加流程中走到 `MIOTBluetoothModuleCore` / `MIOTBluetoothModuleTiny` 的那条 BLE 链路补齐为一条完全成功的通路**。

它的核心约束非常明确：

| 约束 | 实现方式 | 为什么重要 |
|---|---|---|
| 只对已启用中的模拟设备生效 | 每次调用都经过 `isSimCall(args, module)` / `isSimMac(mac)` / `isSimDid(did)` 三重校验 | 真设备的任何一次连接、读写、解密都不会被改变 |
| 全部在 native 模块出口完成 | Hook 点集中在 `setNotifyWithCallback`、`writeBlock`、`writeHexStringWithCallback`、`discoverServices`、`discoverCharacteristics`、`toggleLockXiaoMiBLE` 等原生方法上 | 不在 JS 里改 UI、不绕到页面层，失败概率最低 |
| 不加延迟与定时器 | `guide_emit_gap_ms = 1000` 只是「节流最小间隔」，实际节奏由 RN 的 `JSTimers.callTimers` 心跳和 `receiveTouches` 触摸触发；长按开锁用 `SystemClock.uptimeMillis()` 算差值也不阻塞 | 不把异常从 JNI 抛回米家进程 |
| 不连真实蓝牙栈 | `discoverServices` / `discoverCharacteristics` 直接组装广播 Intent，不继续调原生 SDK | 避免蓝牙驱动超时、`getBattery` promise reject、`addUserWithPw` 静默失败 |

代码注释里记录的经典现场是：**`_notifyState` 一直停留在 `notifyError`**，因此 `writeDataToBle` 一进门就 `return`，`getBattery()` 的 Promise 拒绝，`addUserWithPw` 静默失败，添加页面纹丝不动。`LockBleSimStub` 要补的是这条链路的前半截：先让 `setNotify` 成功，再按收到的 cmd 造出带 CRC16 的应答帧并回给 JS。

这一设计对初学者有一个直观意义：**只改 UI 无法解决这个问题**，因为真正停住的不是按钮颜色，而是 BLE 底层状态机——特征值设不上 notify，JS 侧根本没有能力决定“下一步”。虚拟 BLE 的目的就是把“没有射频”的设备伪装成一个满足协议约定的 BLE 外设，让上层米家逻辑走完自己写的判定条件。

对于有经验的开发者，需要抓住的关键点是：**所有行为都是同步 hook + 同步回调，没有任何 `Thread.sleep`、`Handler.postDelayed` 或业务级定时器参与主流程**；`onGuideHeartbeat` 里的时间比较只是保证同一拍最多上报一次舌位，真正的节拍来自 RN 运行时。

**本节来源**
- [LockBleSimStub.java:21-96](file://app/src/main/java/com/mijia/devicesim/hook/LockBleSimStub.java#L21-L96)

## Hook 入口与安装时机

`LockBleSimStub` 本身不负责注册，它在 `XposedEntry.handleLoadPackage` 中作为米家进程的最后一批设备级钩子之一挂上：

```mermaid
flowchart TD
    Xposed["XposedEntry.handleLoadPackage"] --> SimCtx["SimContextHolder.install<br/>拿到应用 Context"]
    SimCtx --> Bootstrap["bootstrap(ctx)"]
    Bootstrap --> Scout["HookScout.install<br/>侦察兵上线"]
    Scout --> Registry["HookRegistry.install<br/>已知类 + 指纹扫描"]
    Registry --> DeviceList["DeviceListHook.install<br/>首页/房间 did 名单注入"]
    DeviceList --> BleGate["BleGatewayStub.install<br />蓝牙网关直连"]
    BleGate --> BleConn["BleConnectStub.install<br />connect / checkConnected"]
    BleConn --> LockSim["LockBreSimStub.install<br />虚拟外设应答"]
    LockSim --> SpecBle["SpecOverBleStub.install<br />spec over BLE 属性"]
    SpecBle --> Pass["其余设备级 Hook 依次安装"]
```

**图表来源**
- [XposedEntry.java:168-184](file://app/src/main/java/com/mijia/devicesim/hook/XposedEntry.java#L168-L184)
- [HookRegistry.java:77-87](file://app/src/main/java/com/mijia/devicesim/hook/HookRegistry.java#L77-L87)
- [AddFlowHook.java:130-152](file://app/src/main/java/com/mijia/devicesim/hook/AddFlowHook.java#L130-L152)

### 开关常量

| 名称 | 取值位置 | 含义 |
|---|---|---|
| `GROUP = "lock-ble-sim"` | `LockBleSimStub` 内部常量 | 日志分组、Hook 报告分组，便于 `logcat | grep` 和界面上的「钩子命中」页筛选 |
| `persist.mijia.lockble` | Android 系统属性 | 读取值为 `"0"` 时整个 stub 提前返回，等价于关闭；取不到这个字段也视为开启 |
| `CL_CORE` | `com.xiaomi.smarthome.framework.plugin.rn.nativemodule.MIOTBluetoothModuleCore` | 大插件 RN 原生模块，主流门锁定向此类 |
| `CL_TINY` | `com.xiaomi.smarthome.framework.plugin.tiny.nativemodule.MIOTBluetoothModuleTiny` | 轻量插件版本，接口签名一致 |
| `CL_SVC_CORE` | `com.xiaomi.smarthome.framework.plugin.rn.nativemodule.MIOTServiceModuleCore` | RN 服务桥（云端 RPC），用于接住门锁验收页挂载时对 `getsettingv2` 要 SN 的调用 |
| `CL_SVC_TINY` | `com.xiaomi.smarthome.framework.plugin.tiny.nativemodule.MIOTServiceModuleTiny` | tiny 版的同功能 service 模块 |

`enabled()` 的实现特点是：**失败不阻止启用**。如果 `android.os.SystemProperties` 不可用，stub 默认走开，这符合「不影响宿主运行」的安全原则；同时 `install` 开头也有 `sInstalled` 单实例保护，重复安装不会重复挂 Hook。

### 两个原生模块变体与 RN 服务桥的差异

`LockBleSimStub` 和 `BleConnectStub` 分别持有自己的 `CL_CORE` / `CL_TINY` 字符串常量，这说明：**同一份业务语义需要适配两套原生入口类名**，而不能假设只有一个模块存在。区别如下：

| 维度 | 原生模块端（`CL_CORE` / `CL_TINY`） | RN 服务桥端（`CL_SVC_CORE` / `CL_SVC_TINY`） |
|---|---|---|
| 作用 | 提供 BLE connect / setNotify / write / discover / toggle / encrypt / decrypt | 提供 `callSmartHomeAPI`，承担云端 RPC |
| 关键 Hook | `setNotifyWithCallback`、`writeBlock`、`writeHexStringWithCallback`、`discoverServices`、`discoverCharacteristics`、`toggleLockXiaoMiBLE`、`encryptMessageXiaoMiBLE`、`decryptMessageXiaoMiBLE`、`miotBleEncrypt`、`miotBleDecrypt` | `callSmartHomeAPI`（仅拦截索要 SN 的那条 RPC） |
| 返回形态 | `(Boolean.TRUE, code)`、`(Boolean.TRUE, body)`、`invoke(cb, int)` | 成功时调用 `Callback`，失败走原逻辑 |
| 是否必须 | 没有它们，`_notifyState` 永远是错误码 | 没有它，验收页 `await getLockSN` 永远停在原地 |
| 是否全量拦截 | 全部拦截，但内部仍按 `isSimCall` 放行真设备 | 按参数内容区分：只要不是要 SN 的 RPC 就原样放行 |
| 典型失败现象 | `writeHexStringWithCallback` 未回调 → toast「蓝牙未连接」 | `getsettingv2` 不回调 → 加密码按钮点下去无任何反应 |

值得注意的是，`encryptLockMessage` 只在 `CL_CORE` 路径下挂一个 Hook，说明它是大插件专属封装；tiny 插件走的是另外几条通用加解密入口。`callSmartHomeAPI` 则用 `for (String cls : new String[]{CL_SVC_CORE, CL_SVC_TINY})` 成对安装，确保两个 RN 出口同时具备 SN 应答能力。

**本节来源**
- [LockBleSimStub.java:99-111](file://app/src/main/java/com/mijia/devicesim/hook/LockBleSimStub.java#L99-L111)
- [LockBleSimStub.java:377-408](file://app/src/main/java/com/mijia/devicesim/hook/LockBleSimStub.java#L377-L408)
- [LockBleSimStub.java:1561-1576](file://app/src/main/java/com/mijia/devicesim/hook/LockBleSimStub.java#L1561-L1576)
- [BleConnectStub.java:39-64](file://app/src/main/java/com/mijia/devicesim/hook/BleConnectStub.java#L39-L64)

## 服务族与特征值设计

小米锁的 0100 家族与 Lumi 的 FF60 家族共用同一张发现表，但各插件只认自己那一行。这个设计解决了「多品牌共存互不干扰」以及「新增品牌只需加一行」的需求。

```mermaid
graph TB
    subgraph "锁服务族表"
        Profile1["Profile[0]<br/>00000100 / 0101 LED / 0102 notify"]
        Profile2["Profile[1]<br/>0000FF60 / FF61 FF62 FF63 FF64"]
    end

    Profile1 --> Xiaomi["小米锁 plugin0<br/>service=0100<br/>chars=0101,0102"]
    Profile2 --> Lumi["Lumi 直连 lock.mcn01<br/>service=FF60<br/>chars=FF62,FF61,FF64,FF63"]

    Xiaomi --> Discover["BleConnectManager<br/>bluetoothDiscoverSucceededCount"]
    Lumi --> Discover

    Discover --> Check{"count > 3 ?"}
    Check -->|"是"| Flag["PlugGlobalDefined.directConnectFlag = true"]
    Check -->|"否"| Toast["toast 蓝牙未连接"]
```

**图表来源**
- [LockBleSimStub.java:127-162](file://app/src/main/java/com/mijia/devicesim/hook/LockBleSimStub.java#L127-L162)
- [LockBleSimStub.java:181-188](file://app/src/main/java/com/mijia/devicesim/hook/LockBleSimStub.java#L181-L188)

### DISCOVERY_PROFILES 表结构

| 索引 | 元素 0（服务 UUID） | 元素 1..N（特征值 UUID） | 使用方 | 特点 |
|---|---|---|---|---|
| 0 | `00000100-0065-6C62-2E74-6F696D2E696D` | `00000102`, `00000101` | 小米锁 plugin0 / lumi bundle 的 `LUMI_*` 配置 | 通知写在本服务；LED 单独一个特征值 |
| 1 | `0000FF60-2333-5B1E-9D7C-C687FD2F04F2` | `0000FF62`, `0000FF61`, `0000FF64`, `0000FF63` | `lumi.lock.mcn01` 及类似 Lumi 直连设备 | 写入特征值是 `FF61`，OTA 通道分 `FF63`/`FF64` |

两张表通过 `discoveryProfiles()` 暴露给 `BleConnectStub.connectResultMap`，后者按相同顺序拼装 `{uuid, chars}` 列表放进 `connect` 的第二个回调参数。也就是说，**连接回调里的服务列表与服务发现广播使用的就是同一张数据源**，两条投递路径不可能口径不一致。

### 双播互不干扰的原因

两条广播分别是：

- `discoverservices_callback`：携带 `emit_mac` 与 `emit_uuid=[服务]`。
- `discovercharacteristics_callback`：携带 `emit_mac`、`emit_serviceid` 与 `emit_uuid=[特征值数组]`。

不同品牌的差异在于请求的特征值集合：小米锁请求 `[0102]`，而 Lumi 的 `BleConnectManager` 会要求收齐四个特征值事件后，才把 `directConnectFlag` 置为 `true`。这两者发生在不同的 SDK 状态机上，广播 action 虽然同名但 mac 唯一，且各插件只处理自己订阅的那组 UUID，所以并发广播不会互相覆盖。

### 真设备不进此路径的判据

三个判据组合起来：

1. `enabled()` 为真；
2. `isSimCall(args, module)` 命中：任一入参是模拟 MAC，或者当前 RN 模块绑定的设备是已启用的模拟 did；
3. `macArg` / `findFrameArg` 能解析出 MAC 与 hex 帧。

任何一个为假，stub 要么直接返回，要么不构造应答；`LockBleSimStub.isSimCall` 还会退回到 `BleConnectStub.isSimModule(module)`，形成对 RN 上下文绑定的兜底判定。

**本节来源**
- [LockBleSimStub.java:127-162](file://app/src/main/java/com/mijia/devicesim/hook/LockBleSimStub.java#L127-L162)
- [LockBleSimStub.java:181-188](file://app/src/main/java/com/mijia/devicesim/hook/LockBleSimStub.java#L181-L188)
- [LockBleSimStub.java:1493-1516](file://app/src/main/java/com/mijia/devicesim/hook/LockBleSimStub.java#L1493-L1516)

## setNotify → writeHexString → CRC 应答链路

这是整套模拟最核心的数据流：JS 发起连接 → `BleConnectStub` 回「已连接」→ 广播服务/特征值发现 → `LockBleSimStub` 接住 `setNotify` 与 write 调用 → 解析 cmd → 造应答帧 → 本地广播送回 RNEventReceiver。

```mermaid
sequenceDiagram
    participant JS as "JS 插件层"
    participant Core as "MIOTBluetoothModuleCore/Tiny"
    participant Stub as "LockBleSimStub"
    participant Conn as "BleConnectStub"
    participant Receiver as "RNEventReceiver / _m_j.mm8"
    participant Sdk as "BleConnectManager"

    JS->>Conn: "connect(mac, type, options, cb)"
    Conn->>Stub: "onSimConnected(thisObject, args)"
    Conn-->>JS: "(TRUE, {services: [...])"
    Note over JS,Sdk: "JS 置 isConnected=true 并开始找服务"

    JS->>Stub: "discoverServices(mac, uuids)"
    Stub->>Receiver: "broadcast discoverservices_callback"

    JS->>Stub: "discoverCharacteristics(mac, uuids, serviceUUID)"
    Stub->>Receiver: "broadcast discovercharacteristics_callback"

    JS->>Stub: "setNotifyWithCallback(mac, enable, svc, char, cb)"
    Stub-->>JS: "(TRUE, 0)，_notifyState=notifyOk"

    JS->>Stub: "writeHexStringWithCallback(mac, svc, char, hex, type, cb)"
    Stub->>Stub: "buildReplies(hex)"
    Stub->>Stub: "replyFor(cmd)"
    Stub->>Stub: "f1+cmd+body+crc16(frame)"
    Stub->>Receiver: "broadcast character_changed"
    Receiver-->>JS: "JS 收到应答，resolve 添加用户"

    Note over Stub,SDK: "discoverSucceededCount 达 4 后 directConnectFlag=true"
```

**图表来源**
- [BleConnectStub.java:198-214](file://app/src/main/java/com/mijia/devicesim/hook/BleConnectStub.java#L198-L214)
- [LockBleSimStub.java:236-367](file://app/src/main/java/com/mijia/devicesim/hook/LockBleSimStub.java#L236-L367)
- [LockBleSimStub.java:472-740](file://app/src/main/java/com/mijia/devicesim/hook/LockBleSimStub.java#L472-L740)

### setNotifyWithCallback 回 (TRUE, 0)

Hook 位于 `SET_NOTIFY_OK`，参数顺序固定为 `(mac, enable, serviceId, charId, cb)`。它不做任何协议检查：

1. 开关必须开启；
2. 必须是模拟设备；
3. 回调对象不能为空；
4. `invoke(cb, Boolean.TRUE, Integer.valueOf(0))` 成功后设置 `param.setResult(null)`；
5. 打出一行含 serviceId 与 charId 的去重日志。

关键细节是：**日志 key 里带了 `svcId:charId`**。如果 FF64（OTA notify）没有在日志中出现，说明管理器还没有走到 `discoverSucceeded`，红口白牙地排除了「特征值数量不够」以外的原因。这也是为什么这个 Hook 不只是回成功——它还承担了诊断职责。

### writeHexStringWithCallback 与 writeBlock 的应答链

这两个 Hook 共享一套应答构建逻辑，差异只在成功回调的第一个返回值：

| 方法 | 成功返回值 | 额外行为 |
|---|---|---|
| `writeHexStringWithCallback` | `(Boolean.TRUE, codeOk)` | `codeOk(loader)` 优先取 `XmBluetoothManager$Code.toString(0)`，否则退回 `Integer(0)` |
| `writeBlock` | `Integer(0)` | 更早期的 SDK 只用 int 表示结果 |

两者的解析流程一致：

1. 校验参数个数、是否为模拟调用；
2. 从任意入参找出 MAC 六段冒号格式；
3. 从任意入参找出长度为偶数的纯 hex 帧（兼容老协议的 `f0xx…` 与 Lumi 的 `02xx…`）；
4. 若找不到 hex，退回到本次会话最近一次写入缓存 `sLastFrame[mac]`；
5. 调用 `buildReplies(hex)`；
6. 回调失败时记录警告并放行原方法；
7. 成功后逐条 `postReply(module, mac, reply)`，并调用 `noteWrite(module, mac, hex)` 记录 0129 工作模式切换。

`findFrameArg` 的匹配规则是：**长度不小于 6、偶数长度、正则 `[0-9A-Fa-f]+`**。这条规则刻意不要求以 `f0` 开头，因为它还要覆盖 Lumi 的 `02` 主命令。

### f1 + cmd + args + crc16 的字节顺序

`replyFor` 负责老协议的后半段：输入形如 `f0XX...`，输出形如 `f1XX<body>crc16`。参与的门令包括：

| cmd | body 含义 | 备注 |
|---|---|---|
| `0b` | batteryInfo：state=`00`、doorState=`00`、battery=`64`=100%、workDays=`012c`、lockState=`00`、usbState=`40`（锂电池在位）、lithiumBattery=`64`、lithiumDay=`0064` | JS 侧按两位 hex 依次取，对应 state/doorState/battery/workDays/lockState/usbState/lithiumBattery/lithiumDay |
| `03` | addPassword：state=`00` + uid（4 位十六进制，自增，上限 `0xffff`） | 每次调用 `sUidSeq.getAndIncrement() & 0xffff`，初始从 1 开始，两位十六进制起步更接近真锁 |
| `02` | 对时 | 只回 `00` |
| `21` | 自动升级 | 把去掉 crc 的原参数字段原样拼在状态之后，供 `getSendTxt` 展示 |
| 其它 | 返回 null，交给上游超时逻辑 | 不打断页面既有行为 |

注意 `0b` 和 `03` 各自维护了一个自增位置：batteryInfo 用 `sUidSeq`，addPassword 也复用同一个原子计数器，这样每次添加密码都会得到一个不同的 UID。

### 与 JS getCrc16 的一致性保证

CRC16 通过 `CRC_TAB` 查表实现，多项式表共 16 项，按「每字节两次查表」的方式推进：

```mermaid
flowchart TD
    Start(["crc16(hex)"]) --> Init["res = 0xffff"]
    Init --> Loop{"i + 1 < hex.length() ?"}
    Loop -->|"是"| Parse["b = parseInt(hex[i..i+2], 16)"]
    Parse --> Err{"NumberFormatError ?"}
    Err -->|"是"| Fallback["返回 0000"]
    Err -->|"否"| Step["res = CRC_TAB[(b ^ res) & 15] ^ (res >>> 4)<br/>res = CRC_TAB[((b >>> 4) ^ res) & 15] ^ (res >>> 4)"]
    Step --> Advance["i += 2"]
    Advance --> Loop
    Loop -->|"否"| Result["sprintf(%04x, res & 0xffff)"]
```

**图表来源**
- [LockBleSimStub.java:1080-1095](file://app/src/main/java/com/mijia/devicesim/hook/LockBleSimStub.java#L1080-L1095)

一致性靠两点保障：

1. **多项式表是显式常量**，不与 JS 的生成脚本耦合，移植成本低；
2. **循环步长按字符而不是按字节**，`parseInt` 失败时整体回退为 `0000`，而不是把坏字节当成 0 污染后续计算——这是一个容易踩坑的地方，因为 CRC 一旦错一位，后面整条链都会错。

需要特别说明的是：JS 侧的 `getCrc16` 和这里 `crc16` 的运算结构是“逐位对照”关系，不是互相调用。仓库中没有找到 JS 的 CRC 源，文档只能以 Java 实现为准做验证；如果要在新平台复现，应按同样的 16 项表和双查表步进实现。

**本节来源**
- [LockBleSimStub.java:236-367](file://app/src/main/java/com/mijia/devicesim/hook/LockBleSimStub.java#L236-L367)
- [LockBleSimStub.java:472-740](file://app/src/main/java/com/mijia/devicesim/hook/LockBleSimStub.java#L472-L740)
- [LockBleSimStub.java:989-1102](file://app/src/main/java/com/mijia/devicesim/hook/LockBleSimStub.java#L989-L1102)

## 加密直通与发现事件 Context 锚定

### 加解密方法原样透传

五条 Hook 共用 `PASS_THROUGH_HEX` 语义：

| 方法 | 签名要点 | 参数选择策略 |
|---|---|---|
| `encryptMessageXiaoMiBLE` | `(mac, data, cb)` | 优先取 hex 帧，其次倒数第二个 String，最后第一个 String |
| `decryptMessageXiaoMiBLE` | 同上 | 同上 |
| `miotBleEncrypt` | 同上 | 同上 |
| `miotBleDecrypt` | 同上 | 同上 |
| `encryptLockMessage` | `(mac, cb)` | 只在大插件模块挂 |

它们的统一约定是：**native 签名里第一个 String 是 mac，绝不能把它当作帧回给 JS**。如果误把 mac 当成 hex 写出去，JS 永远收不到正确应答，表现是“添加了但无响应”，这与 BLE 链路失败症状非常接近，最容易误判。

`pickPayload` 的选择优先级是：`findFrameArg` → `args[length-2]` → `args[0]`。失败时返回 null，透传桩也就不会回任何东西，从而保持“假设备不碰安全芯片”的前提。

### 发现事件 Context 为何不能随便选

这是整个链路中最容易被忽视、也最致命的一环。`sendDiscovery` 的注释记录了真实故障：系统自己在发发现事件时使用的是 `CommonApplication` 对应的 mm8 实例；如果用插件进程的 `ReactApplicationContext` 去取 mm8，会得到另一个 LocalBroadcastManager 实例，**广播已经发出，但接收者是空的，logcat 只有我们自己的“已发出”日志，RNEventReceiver 一条 `discoverservices_callback` 都没有**。

由此导出三层投递顺序：

```mermaid
flowchart TD
    Entry(["sendDiscovery(ctx, loader, intent)"]) --> AppCtx["取 Application Context：<br/>ctx.getApplicationContext() 或 appContext(loader)"]
    AppCtx --> Mm8App{"mm8（Application Context）可用？"}
    Mm8App -->|"是"| UseApp["tryMm8(app, loader, intent)"]
    Mm8App -->|"否"| Mm8Self{"mm8（当前 ctx）可用？"}
    Mm8Self -->|"是"| UseSelf["tryMm8(ctx, loader, intent)"]
    Mm8Self -->|"否"| Direct["sendViaReceiver<br/>ActivityThread → RNEventReceiver.onReceive"]
    Direct --> Rcf{"_m_j.rcf 可取？"}
    UseApp --> End(["结束"])
    UseSelf --> End
    Direct --> Rcf
    Rcf -->|"是"| RcfSend["_m_j.rcf 发送"]
    Rcf -->|"否"| Sys["ctx.sendBroadcast"]
    RcfSend --> End
    Sys --> End
```

**图表来源**
- [LockBleSimStub.java:1197-1253](file://app/src/main/java/com/mijia/devicesim/hook/LockBleSimStub.java#L1197-L1253)
- [LockBleSimStub.java:1298-1362](file://app/src/main/java/com/mijia/devicesim/hook/LockBleSimStub.java#L1298-L1362)
- [LockBleSimStub.java:1372-1425](file://app/src/main/java/com/mijia/devicesim/hook/LockBleSimStub.java#L1372-L1425)

三层兜底的理由是明确的：第一层 `_m_j.mm8.OooO0O0(Context).OooO0Oo(Intent)` 是最精确路径；第二层是当前 Context 上的同一 API；第三层 `currentRnReceiver()` 从 `ActivityThread.mActivities` 里按类型找 `*RNEventReceiver`，再用 `new Handler(Looper.getMainLooper()).post(() -> r.onReceive(...))` 在主线程派发。这个兜底的价值在于：**即使 mm8 混淆名变了，发现事件仍然落在真实的 `onReceive` 上**，不受混淆名影响。

第四层兜底才是普通的 `LocalBroadcastManager` 与系统广播，`sendLocal` 的注释明确指出：**rcf/LBM 兜底等于把事件扔进黑洞**，因为它们上面没有注册 RNEventReceiver 的 filter。

### Context 锚定与应用级会话隔离

当前插件页的 RN 事件接收器被缓存到两个静态字段：

| 字段 | 类型 | 用途 |
|---|---|---|
| `sRnReceiver` | `BroadcastReceiver` | 当 mm8 不可用时用来直达 `onReceive` |
| `sRnReceiverCtx` | `Activity` | 做存活判断，`isFinishing()` / `isDestroyed()` 都清空缓存 |

`currentRnReceiver()` 的查找逻辑是按 `ActivityThread.currentActivityThread()` → `mActivities` → 每个 record 的 `activity` → Activity 的声明字段里查找类型后缀为 `RNEventReceiver` 的成员变量。**这一步避免了按硬编码字段名反射，也更适应不同版本的混淆命名。**

需要提醒的是：**当前实现没有用 mac 或 did 作为 map key 存放 RN receiver**，因此“跨会话串扰”的边界主要依赖以下三点：

1. `sRnReceiverCtx` 在 Activity 销毁时清空；
2. `isSimCall` / `isSimMac` / `isSimDid` 每次都重新读配置，已禁用设备自然不过；
3. 验收到期后 0129 `00` 会把 `sGuidePhase` 切回 `PHASE_OFF`，后续定时推送不再产出应答。

严格来说，如果同一进程内多个锁的验收页同时打开，receiver 引用会被最新的那个覆盖，后续推送可能落到当前前台页。若要扩展到“按 mac 锚定 application context”，应把 receiver 改为 `ConcurrentHashMap<String, WeakReference<BroadcastReceiver>>`，key 统一用 `normalizeMac(mac)`。现有实现适合大多数单锁场景，属于可接受的简化。

**本节来源**
- [LockBleSimStub.java:378-408](file://app/src/main/java/com/mijia/devicesim/hook/LockBleSimStub.java#L378-L408)
- [LockBleSimStub.java:1145-1196](file://app/src/main/java/com/mijia/devicesim/hook/LockBleSimStub.java#L1145-L1196)
- [LockBleSimStub.java:1197-1253](file://app/src/main/java/com/mijia/devicesim/hook/LockBleSimStub.java#L1197-L1253)
- [LockBleSimStub.java:1298-1362](file://app/src/main/java/com/mijia/devicesim/hook/LockBleSimStub.java#L1298-L1362)

## 凭证回发与验收页推进机制

### 指纹 / 密码 / 蓝牙凭据类型的回发格式

`buildReplies` 对主命令 `02`（用户域）的处理是：**先回显 `82 + subCmd + 00`**，表示该命令成功；然后在 `subCmd == 01` 或 `03` 时追加一条“用户 ID 变更上报”。上报里的凭证类型**不写死**，而是从请求帧里提取：

- 老架构（`subCmd = 01`）：`02 06 状态 类型字节 组号 凭证 id 小端 timeInternal 编号小端`；
- 新架构 DM5（`subCmd = 13`）：`02 15 状态 权限 凭证位 操作 组号 凭证 id 时间 编号`。

两类上报都用 `hexAt(sendHex, pos, fallback)` 读取请求帧里的组号和类型位，取不到就用 `42` / `01` 等安全默认值。`typeByte` 的高 2 位代表权限、低 3 位代表凭证类型（`41` 指纹、`42` 密码）。

为什么要照抄类型：插件侧的 `addCredentialToServer` 会根据 `type` 把凭证分到 `passwordList` 或 `fingerprintList`，而指纹成功页的 `AddFingerprintSuccPage` 只会在 `fingerprintList` 中查找当前 user。如果把指纹回发到密码桶，最后一页会因为拿不到 `this.user` 而崩溃，表现为“点击完成没有反应”。

UID 的来源是 `nextCredId()`，即 `sUidSeq.getAndIncrement() & 0xffff`；`fmt4` 固定输出 4 位十六进制，`fmt2` 固定输出 2 位，`swapBytes` 按两字节倒序用于小端编码。

### 添加密码跳转

添加密码的成功判定依赖两层：

1. JS 层 `addPassword` 的 `send()` 靠 `82 03 00` 这样的成功状态 resolve Promise；
2. 页面看到 02 开头的上报后，才会跳转到密码管理页或添加成功页。

因此，**仅有 `82 03 00` 还不够**，缺少上报那条路径会导致密码页一直挂着。这也是 `buildUserIdReportOld` 和 `buildUserIdReportDm5` 的存在理由。

### 验收页 7 步舌位帧自动推进

验收页的推进不是一个纯粹的定时器驱动，而是一个“外部事件驱动的有限状态机”。

```mermaid
stateDiagram-v2
    [*] --> Off
    Off --> AwaitStart : "0129 01 写入"
    AwaitStart --> Run : "用户在勾选「已开门」后按下开始"
    Run --> Run : "JSTimers 心跳每隔约 1 秒推送下一条舌位"
    Run --> Run : "第 3 步前等待下一次 用户点下一步"
    Run --> Done : "GUIDE_STATUS_SEQ 用完"
    Done --> Off : "0129 00 退出安装模式"
    Run --> Off : "0129 00"
```

**图表来源**
- [LockBleSimStub.java:654-713](file://app/src/main/java/com/mijia/devicesim/hook/LockBleSimStub.java#L654-L713)
- [LockBleSimStub.java:714-830](file://app/src/main/java/com/mijia/devicesim/hook/LockBleSimStub.java#L714-L830)

#### 阶段定义

| 阶段常量 | 数值 | 语义 |
|---|---|---|
| `PHASE_OFF` | 0 | 未进入验收页或未安装 |
| `PHASE_AWAIT_START` | 1 | 检测到 `0129 01`，等待“开始” |
| `PHASE_RUN` | 2 | 已开始，按心跳推舌位 |
| `PHASE_DONE` | 3 | 序列用完 |

`sGuideModule` 和 `sGuideMac` 记录本次序列所属的 RN 模块与 mac；`GUIDE_LOCK` 保护这四个变量与游标 `sGuideCursor`、`sNextTapSeen`、`sCheckboxSeen`、`sLastEmitAt`。

#### 七种舌位状态

| 序号 | 舌位 | 对应页面动作 |
|---|---|---|
| 0 | `04` | 斜舌伸出 → 自动过 |
| 1 | `05` | 斜舌 + reverse → 需 `checkLocked` 认可 reverse |
| 2 | `40` | 方舌缩回；需要先收到 `指南_NEXT_TAP_INDEX` 处的下一次用户点击 |
| 3 | `10` | 方舌伸出 → 自动过 |
| 4 | `04` | 斜舌再伸出 |
| 5 | `40` | 斜舌再次缩回 |
| 6 | `04` | 关门后才认钥匙插入，随后触发 `2A` 检测 |
| 7 | `44` | 最终态：jiao=1、xie=1 |

初始状态为 `44`，满足 `start(-1)` 要求“斜舌、方舌都要伸出”才能进入第 1 步。第 3 步需要 `sNextTapSeen`，这是通过 `onGuideTouches` 识别“下一步”按钮设置的；`GUIDE_NEXT_TAP_INDEX = 2` 表示索引从 0 计数，第三个元素就是需要用户主动推进的那一步。

#### 心跳节拍的实现

心跳只通过两条桥梁事件接入：

- `JSTimers.callTimers`：JS 运行时每个定时器都会走到这里，验收页倒计时本质是 1Hz 的 `setTimeout`；
- `RCTEventEmitter.receiveTouches`：每次触摸都走这条，用 `pageY` 区分勾选框与底部主按钮。

`onGuideHeartbeat` 里做了两重保护：

1. 全局只维护 `GUIDE_LOCK`；
2. `now - sLastEmitAt < GUIDE_EMIT_GAP_MS` 时直接 return，保证同一拍内不重复推送。

推送的内容是 `0109` + status + `00`；日志中会打印“第 n/8 拍”。当游标到达末尾时把阶段设为 `PHASE_DONE`，后续心跳不再产出任何帧。

#### “下次点按”门控

第 3 步（`GUIDE_NEXT_TAP_INDEX`）只有在 `sNextTapSeen == true` 时才推进。`sNextTapSeen` 由 `onGuideTouches` 在 `PHASE_RUN` 且游标已到该索引后的一次有效主按钮点击中置位，同时重置 `sLastEmitAt` 保证下一拍可以立即推送。

#### “已开门”勾选的必要性

`onGuideTouches` 对 pageY 的判定分为三段：

- 勾选带：约 `0.82 * H` ~ `0.90 * H`；
- 主按钮带：约 `0.915 * H` ~ `0.955 * H`；
- 其他高度直接返回。

由于错误页的“重试”按钮和主按钮带高度重合，**没有“先见到勾选”的前置标记，就无法区分开始与重试**。所以主按钮点击在进入 `PHASE_AWAIT_START` 时必须满足 `sCheckboxSeen == true`，否则会按错误页重试或误触处理。这段判断正是 `guides_checkbox_seen` 语义的实现。

`screenHeightDp()` 从 `Resources.getSystem().getDisplayMetrics()` 推导：`heightPixels / density`，异常时保底 800dp。

#### 验收完成后长按开锁的状态回推

`toggleLockXiaoMiBLE(uuid, cmd, timeout, cb)` 同样被接管：

- 成功回调 `(Boolean.TRUE, Boolean.TRUE)`，让 Promise resolve；
- `cmd == 0` 表示解锁，推 `811506`（verificationPassed，界面显示“已开锁 / 请下压把手开门”）；
- `cmd == 1` 表示关锁，推 `811505`（doorLocked，“已关门 / 安全守护中”）。

这是一个设备侧状态上报，不依赖定时器。页面下次读取 0107 时仍会回到 `doorLocked`，因此不会留下“开锁后长期停在已开锁”的不合现实状态。

**本节来源**
- [LockBleSimStub.java:651-830](file://app/src/main/java/com/mijia/devicesim/hook/LockBleSimStub.java#L651-L830)
- [LockBleSimStub.java:831-988](file://app/src/main/java/com/mijia/devicesim/hook/LockBleSimStub.java#L831-L988)
- [LockBleSimStub.java:388-454](file://app/src/main/java/com/mijia/devicesim/hook/LockBleSimStub.java#L388-L454)

## 触发方式与现象判断

### 启用与关闭

| 开关 | 取值 | 效果 |
|---|---|---|
| `persist.mijia.lockble` | 非 `"0"`（含取不到） | 全部 Hook 生效 |
| `persist.mijia.lockble` | `"0"` | `enabled()` 返回 false，所有回调分支提前返回，不做任何改写 |
| `SimConfig.injectEnabled` | false | 配置总开关，`enabledDevices()` 直接返回空集，MAC 和 DID 都不命中 |
| `SimConfig.passwordBypass` | true | 跳过账号安全密码 UI，仅配合模拟门锁场景 |

`persist.mijia.lockble=0` 后重启米家的预期表现是：**BLE 直连行为全部回归真实 SDK**，因此会出现原本的错误画面 —— 连接失败、`_notifyState=notifyError`、`addUserWithPw` 静默失败。这本身也是一个回归手段，方便确认某个问题确实由虚拟外设产生。

### 建议观察的日志关键字

| 关键字 | 位置 | 说明 |
|---|---|---|
| `useBleSim=true` | 设备识别相关路径 | 表示本次调用判定为使用了 BLE 模拟 |
| `_notifyState=notifyOk` | BLE 状态传播路径 | `setNotifyWithCallback` 返回 `(TRUE, 0)` 后的期望结果 |
| `directConnectFlag` | Lumi 侧 SDK 状态机 | 特征值收集数达到 4 后才会置位；不置位时点“添加密码”弹出“蓝牙未连接” |
| `假外设 setNotify` | `SET_NOTIFY_OK` | 含 charId，FF64 出现才说明管理器走到了 discoverSucceeded |
| `假外设 write` | `WRITE_OK` / `WRITE_BLOCK_OK` | 含 cmd 与 hex |
| `门锁验收:` | `noteWrite` / `onGuideHeartbeat` | 标注 `0129 01` 挂载完成、等待开始、注入舌位 N/8 拍 |
| `发现事件出口` | `sendDiscovery` | mm8-app / mm8-ctx / direct / rcf 四段分流记录 |

### 现象判断流程

```mermaid
flowchart TD
    P0["添加门锁卡住"] --> Q1{"log 里有 useBleSim=true 吗"}
    Q1 -->|"否"| CheckBle["检查 persist.mijia.lockble 与 injectEnabled"]
    Q1 -->|"是"| Q2{"有 _notifyState=notifyOk 吗"}
    Q2 -->|"否"| NotifyFail["检查 setNotify charId 与 discoverCharacteristics 广播"]
    Q2 -->|"是"| Q3{"有 write:cmd 日志吗"}
    Q3 -->|"否"| WriteFail["检查 findFrameArg、sLastFrame、macArg"]
    Q3 -->|"是"| Q4{"页面还在 toast 蓝牙未连接吗"}
    Q4 -->|"是"| ConnectFlag["检查 discoverSucceededCount 与 directConnectFlag"]
    Q4 -->|"否"| Ok["链路正常，继续看业务应答是否正确"]
    CheckBle --> End(["调整开关后重启观察"])
    NotifyFail --> End
    WriteFail --> End
    ConnectFlag --> End
    Ok --> End
```

**图表来源**
- [LockBleSimStub.java:236-367](file://app/src/main/java/com/mijia/devicesim/hook/LockBleSimStub.java#L236-L367)
- [LockBleSimStub.java:1493-1516](file://app/src/main/java/com/mijia/devicesim/hook/LockBleSimStub.java#L1493-L1516)
- [BleConnectStub.java:54-92](file://app/src/main/java/com/mijia/devicesim/hook/BleConnectStub.java#L54-L92)

**本节来源**
- [LockBleSimStub.java:236-367](file://app/src/main/java/com/mijia/devicesim/hook/LockBleSimStub.java#L236-L367)
- [LockBleSimStub.java:1561-1576](file://app/src/main/java/com/mijia/devicesim/hook/LockBleSimStub.java#L1561-L1576)
- [BleConnectStub.java:54-92](file://app/src/main/java/com/mijia/devicesim/hook/BleConnectStub.java#L54-L92)
- [SimConfig.java:42-60](file://app/src/main/java/com/mijia/devicesim/core/SimConfig.java#L42-L60)

## 排错清单

### 1. writeHexStringWithCallback 未回调导致 toast「蓝牙未连接」

**现象**：`setNotify` 成功，页面也跳到了添加密码，但点击下一步后弹 toast，没有后续写入。

**排查步骤**：

1. 查看是否有 `假外设 write 入参` / `假外设 write 成功 cmd=` 日志。没有前者说明参数不足或早 return；没有后者说明回调失败。
2. 若是“成功”日志存在但没有业务应答，检查 `macArg` 能否匹配六段冒号格式 MAC。
3. 若是两者都没有，确认 `isSimCall` 是否被 MAC/DID 过滤掉：可能是 `SimConfig.injectEnabled=false`，或配置里没有 `mac`，或该 did 不在 `devices` 里。
4. 如果是 v316 之后的参数布局变化，检查 `findFrameArg` 是否漏掉了真正的 hex 参数；当前实现会顺带查 `sLastFrame[mac]`，因此上一封未被识别的明文帧仍可被复用。
5. 确认 `lastArg(args)` 取到的确实是 Callback。参数少于 6 个时会直接 return。

**定位思路**：`CODE_OK` 返回的是 `XmBluetoothManager$Code.toString(0)`，取不到退回 `Integer(0)`。如果第二个参数被 JS 解释为非 success，就需要改用整数 0 或按版本号动态选择类型。

### 2. 服务族 UUID 不匹配

**现象**：连接成功，但 SDK 一直停在“未连接 / 请尽量靠近门锁”，`directConnectFlag` 永远不置位。

**原因**：`DISCOVERY_PROFILES` 里的 UUID 和服务/特征值顺序必须与具体型号固件匹配。Lumi 的 `BleConnectManager` 严格要求 `FF62/FF61/FF64/FF63` 四个特征值都收到后再把 `bluetoothDiscoverSucceededCount` 推到 4 以上。

**排查步骤**：

1. 对比 `discoverServices` 日志里的 `服务=` 字段与 `LOCKBleSimStub.UUID_SERVICE` / `UUID_LUMI_SERVICE` 是否一致。
2. 查看 `discoverCharacteristics:` service 后面的 `特征值=` 是否完整。
3. 核对 `CONNECT_OK` 生成的 services 列表：`connectResultMap` 遍历的是 `LockBleSimStub.discoveryProfiles()`，所以**修改表必须成对改**，否则连接回调里有的广播里没有。
4. 如果某型号新增了 OTA 特征值，应在 Profile[1] 尾部补充，而不建议拆成第二条 profile 造成两份广播。

### 3. 帧 CRC 校验失败

**现象**：write 返回成功，但 JS 侧报 CRC 错误；或者某条命令的应答一直不被解析。

**原因**：crc16 的输入是 `f1 + cmd + body`，不含 `f1` 本身之外的多余字段；`replyFor` 里的每个 case 都必须把 body 补到预期字节数，否则 js 侧按固定偏移取字段时会错位。

**排查步骤**：

1. 先看 `crc16` 是否抛出 `NumberFormatException`，抛出时会退回 `0000`，这会立刻表现为 CRC 全 0。
2. 检查 `h.length() < 8 || !h.startsWith("f0")` 的守卫：`21` 自动升级走的是 `args = h.substring(4, h.length()-4)`，如果旧命令没删干净，`length()-4` 可能变成负范围。
3. 逐条比对 `0b` 的 8 个域：`state + doorState + battery + workDays + lockState + usbState + lithiumBattery + lithiumDay`。
4. 注意 `0b` 与 `03` 共用 `sUidSeq`：反复添加后会不断递增，如果业务层用 UID 去关联上一条记录，会出现“每次添加都换 UID”的现象。

### 4. 凭证类型字段错位

**现象**：添加指纹或密码成功跳转，但最后在凭证列表里找不到刚添加的记录，或者点完成崩溃。

**原因**：上报里类型字节来自请求帧。如果请求帧里 4 字节之后的位置没有合法 hex，`hexAt` 会退回 `42`（密码）。这意味着指纹请求可能被报成密码。

**排查步骤**：

1. 打印 `buildUserIdReportOld` / `buildUserIdReportDm5` 之前，先用 `hexAt(sendHex, 6, ...)` 看请求帧第 6 位是什么。
2. 确认是旧架构还是 DM5 架构：`subCmd` 为 `01` 走老路径，`13` 走 `0215`。
3. 如果报出来的组号是 `01` 但真锁不是，说明请求帧的 group 字段偏移和当前型号不一致。
4. 不要把上报里的凭证桶写死；应始终遵循请求帧中的权限位与凭证位。

### 5. 发现事件“发出了但收不到”

**现象**：logcat 里有 `发现事件出口:`，但页面不跳转。

**原因**：`sendDiscovery` 的第一路径是 Application Context 的 mm8。用插件 Context 取到的是另一个 LocalBroadcastManager，事件进不了 RNEventReceiver。

**排查步骤**：

1. 看 `discovery:route` 输出是哪一段：`mm8-app`、`mm8-ctx`、`direct`、`rcf`。
2. 如果只有 `rcf` 或系统广播，说明 mm8 的混淆名 `OooO0O0` / `OooO0Oo` 在当前 dex 里不存在，已进入兜底分支。
3. 检查 `currentRnReceiver()` 是否能取得 `ActivityThread` 与 `mActivities`；在某些被杀回收的 Activity 上会返回 null。
4. 如果 Activity 已被 finish 或 destroyed，`sRnReceiverCtx` 会清空，之后只会走 LBM / 系统广播。

### 6. 验收页 7 步不推进

**现象**：进入验收页后一直停在第一步，或到第三步不动。

**排查步骤**：

1. 是否出现过 `门锁验收: 挂载完成（0129 01），等待「开始」`。没有这句说明 `noteWrite` 的 `0129` 前缀或 `substring(4,6)` 不匹配。
2. 是否有 `门锁验收: 收到「开始」，开始推进 7 步`。没有说明 `sCheckboxSeen` 为 false 或 pageY 不在 `0.915H~0.955H`。
3. 第三步前必须有一行 `门锁验收: 收到「下一步」`。
4. 确认 `JSTimers` 事件是否可达：这类探针依赖 `onBridgeEvent(module, method, payload)` 的转发，如果探针 Hook 没有挂在正确的 RN Bridge 入口，`sGuidePhase == PHASE_OFF` 的保护会让一切静默。
5. 屏幕密度异常时 `screenHeightDp()` 回退 800dp，此时 dp 阈值会偏小，可能导致勾选区和按钮区重叠失效。

### 7. 真设备被误改

正常情况下不应发生，因为 `isSimCall` 依赖的是 `SimConfig` 中的 `devices` 列表。如果发现真设备也被改：

1. 检查 `injectEnabled`；
2. 检查配置里的 `mac` 是否与真设备 MAC 碰巧撞号（`normalizeMac` 只保留十六进制并转小写，忽略大小写和冒号）；
3. 检查是否存在以 `9` 开头的 did 被意外写成了真实 did。

**本节来源**
- [LockBleSimStub.java:472-740](file://app/src/main/java/com/mijia/devicesim/hook/LockBleSimStub.java#L472-L740)
- [LockBleSimStub.java:989-1102](file://app/src/main/java/com/mijia/devicesim/hook/LockBleSimStub.java#L989-L1102)
- [LockBleSimStub.java:1197-1362](file://app/src/main/java/com/mijia/devicesim/hook/LockBleSimStub.java#L1197-L1362)
- [BleConnectStub.java:477-538](file://app/src/main/java/com/mijia/devicesim/hook/BleConnectStub.java#L477-L538)

## 帧构造参考与扩展新品牌门锁服务的步骤

### protocolCode 帧构造参考

仓库未包含 JS 的 `protocolCode` 源码，因此以下规则来源于 `LockBleSimStub` 对协议的反向工程，可作为新实现的基准描述：

| 方向 | 首字节 | 命令 | 正文 | 校验 |
|---|---|---|---|---|
| JS 发出（老协议） | `f0` | cmd 两位 | args 若干 | CRC16（4 位 hex） |
| 模拟应答（老协议） | `f1` | cmd 两位 | 对应 body | CRC16（与 `getCrc16` 同源） |
| JS 发出（Lumi 用户域） | `02` | subCmd | 组号、权限、凭证位等 | 由插件侧处理 |
| Lumi 应答用户域 | `82` | subCmd 原样 + `00` 状态 | 见上报格式 | — |
| Lumi 系统域 | `01` | 08/07/15/29/2A | 锁舌 / 信息 / 工作模式 / 钥匙插入 | — |
| Lumi 系统域应答 | `81` | subCmd 原样 + 状态 | 见正文 | — |
| Lumi 日志域读 | `03` + `0a` | — | 长包：先 `830a 00 0100` 通告长度，再 `3f0a ff DEVICE_INFO_HEX` | — |

命令字段的构造要点：

- `replyFor` 只关心 `0b`、`03`、`02`、`21` 四种老协议命令；
- `buildReplies` 里 `01` 系统域处理 `08`、`07`、`15`、`29`、`2a`，并紧跟一条 `8115 05`；
- `02` 用户域一律回 `82 + subCmd + 00`，`01` / `13` 再追加用户 ID 上报；
- `03 0a` 特殊为两包结构；
- 其他命令返回 null，不伪造应答，以免破坏页面的正常超时降级。

### 扩展新品牌门锁服务的步骤

按照现有结构的扩展方式，新增一个品牌至少涉及以下改动：

1. **新增一组 UUID 常量**，放在 `LockBleSimStub` 顶部常量区域，与小米、Lumi 并列。
2. **在 `DISCOVERY_PROFILES` 增加一行**：第一个元素是新服务 UUID，其后是该服务下的特征值。不要直接改动已有两行的顺序，因为 `connectResultMap` 依赖索引。
3. **决定是否需要在 `connectResultMap` 之外增加 discoveryProfiles 之外的连接回报**：目前 `connectResultMap` 直接使用 `discoveryProfiles()`，所以新增一行不需要改 `BleConnectStub`。
4. **如果需要新的协议命令**：
   - 写在 `buildReplies` 的 `mainCmd` 分支下；
   - 需要 CRC 的老协议条目写进 `replyFor` 的 switch；
   - 新用户 ID 上报写进专用 builder，并用 `hexAt` 从请求帧抽取权限、类型、组号。
5. **更新鉴权路径**：确认新命令是否走 `isSimCall` 判定。目前所有 Hook 都在入口处判断 `enabled()` 和 `isSimCall`，一般无需再改判定逻辑。
6. **更新日志分组与 Hook 报告**：本文件使用单一 `GROUP = "lock-ble-sim"`，日志会自动归组；如果新增独立 Hook 类，应仿照 `BleConnectStub` 的 `probes` 风格单独起 group。
7. **增加测试观察点**：参考 `setNotify:svcId:charId`、`write:`、`toggleLock`、`发现事件出口` 的形式，给出可 grep 的关键日志，否则扩完无法确认是否真的走了新分支。

### 扩展时的边界条件

| 情况 | 建议做法 |
|---|---|
| 新协议同时需要老协议 CRC 和 Lumi 上报 | 分别写在 `replyFor` 和 `buildReplies` 中，不要混在一起 |
| 新服务有多个特征值 | 全部写入同一 profile，顺序要稳定，`BLUETOOTH_MODULE` 会按顺序累计 discover count |
| 新命令会改变设备外观状态 | 像 `toggleLockXiaoMiBLE` 一样，在成功回调之后主动推一条状态上报，而不是依赖页面轮询 |
| 新命令需要凭据类型 | 用 `hexAt` 从请求帧抽取，不要写死 |
| 新命令会影响验收 | 检查 `noteWrite` 的 `0129` 匹配长度；如果业务帧不以 `0129` 开头，应加一个独立的业务标识，避免误触发安装模式 |
| 新版本方法改名 | 仿照现有实现使用 `HookSniper` 的形状兜底，不要只写死类名字符串 |

**本节来源**
- [LockBleSimStub.java:127-162](file://app/src/main/java/com/mijia/devicesim/hook/LockBleSimStub.java#L127-L162)
- [LockBleSimStub.java:831-988](file://app/src/main/java/com/mijia/devicesim/hook/LockBleSimStub.java#L831-L988)
- [BleConnectStub.java:477-538](file://app/src/main/java/com/mijia/devicesim/hook/BleConnectStub.java#L477-L538)

## 结论

`LockBleSimStub` 的设计取舍可以用一句话概括：**用最少的 native Hook，把“没有真实 BLE 射频”的门锁伪装成满足协议约定的外设，使米家添加流程的所有判定条件都能在本地满足**。

它对三种读者的价值不同：

- **初学者**：理解为什么“只改 UI 不行”——因为 `_notifyState` 停留在错误码后，真正的阻塞点在 native 模块出口。虚拟 BLE 的价值是把这条阻塞链路从“真实设备缺失”改成“由 stub 同步填充”。
- **有经验开发者**：关注 `f1 + cmd + args + crc16` 的拼接点、`CRC_TAB` 与 JS `getCrc16` 的一致性、`discoverServices/discoverCharacteristics` 双广播与 `directConnectFlag` 的关系、以及 `sGuideModule` / `sGuideMac` 组成的本次添加会话锚定。
- **维护者**：遵循三条纪律——新增协议命令只加分支不改入口；新增 UUID 只加 profile 不改索引；新增报错必须有可 grep 的日志，而不是只在 logcat 里靠时间线猜测。

需要继续保持的现状是：不开启 `persist.mijia.lockble` 时不调用任何假逻辑；对真设备不写任何状态；不对页面加入 `sleep` 或业务级定时器；失败一律记日志并放行原方法。这些约束共同保证了这个 stub 既能跑通完整的添加流程，又能在版本迭代中尽快退化回宿主的真实行为。
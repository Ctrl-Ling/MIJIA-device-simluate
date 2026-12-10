# API 参考与协议说明

<cite>
**本文档引用的文件**   
- [ConfigProvider.java](file://app/src/main/java/com/mijia/devicesim/provider/ConfigProvider.java)
- [ConfigChannel.java](file://app/src/main/java/com/mijia/devicesim/core/ConfigChannel.java)
- [Consts.java](file://app/src/main/java/com/mijia/devicesim/core/Consts.java)
- [DeviceHistory.java](file://app/src/main/java/com/mijia/devicesim/core/DeviceHistory.java)
- [HaHttp.java](file://app/src/main/java/com/mijia/devicesim/core/HaHttp.java)
- [HaBridge.java](file://app/src/main/java/com/mijia/devicesim/bridge/HaBridge.java)
- [OFFICIAL_API_MAP.md](file://docs/OFFICIAL_API_MAP.md)
- [THIRD_PARTY_POSSESSION.md](file://docs/THIRD_PARTY_POSSESSION.md)
- [sim_devices_example.json](file://sim_devices_example.json)
- [HA_BRIDGE.md](file://HA_BRIDGE.md)
- [ha-bridge-mapping.md](file://skill/mijia-sim-ha-bridge/references/ha-bridge-mapping.md)
</cite>

## 目录

1. [引言](#引言)
2. [内容提供者通道全表](#内容提供者通道全表)
3. [Home Assistant HTTP API 对接规范](#home-assistant-http-api-对接规范)
4. [外部系统契约](#外部系统契约)
5. [官方 API 映射表补充](#官方-api-映射表补充)
6. [三方拥有设备转发补充说明](#三方拥有设备转发补充说明)
7. [双设备配置示例](#双设备配置示例)
8. [依赖关系与调用时序](#依赖关系与调用时序)
9. [故障排查指南](#故障排查指南)

## 引言

本章节是系统的对外契约式文档，覆盖三类边界：

- **ContentProvider 通道**：模块进程暴露的 Android `content://` 接口，是所有 JSON 数据的唯一落地点。
- **Home Assistant HTTP API**：模块作为下游把命令 POST 到 HA 的服务端点。
- **外部系统契约**：小米米家宿主 API、PropInfo 回传以及 `sim_devices_example.json` 的导入格式。

所有路径、字段、方法名和错误码均以源码与项目说明为准；对未在当前代码中实现的约定仅作为参考来源引用。

## 内容提供者通道全表

### URI 总表

模块的 ContentProvider 授权为 `com.mijia.devicesim.provider`，基础 URI 为 `content://com.mijia.devicesim.provider`。以下每个 `<path>` 都在 `Consts` 中集中维护，并通过 `providerGet / providerPut` 以 `getContentResolver().call()` 调用对应的 `CALL_*` 方法名。

| URI | 含义 | 读方法 | 写方法 | 是否需要鉴权 | 是否支持 notifyChange |
| --- | --- | --- | --- | --- | --- |
| `/config` | 设备清单与模块开关（唯一数据源） | `getConfig` | `putConfig` | 需要 | 写入后广播 |
| `/state` | 各假设备当前 `siid:piid` 取值 | `getState` | `putState` | 需要 | 写入后广播 |
| `/report` | Hook 命中报告 | `getReport` | `putReport` | 需要 | 写入后广播 |
| `/calllog` | 最近控制调用记录 | `getCallLog` | `putCallLog` | 需要 | 写入后广播 |
| `/rooms` | 米家真实房间清单 | `getRooms` | `putRooms` | 需要 | 写入后广播 |
| `/homes` | 家庭与房间分组清单 | `getHomes` | `putHomes` | 需要 | 写入后广播 |
| `/realdevs` | 已配真实设备 did/model/name | `getRealDevs` | `putRealDevs` | 需要 | 写入后广播 |
| `/voicecmd` | 语音命中后的本地转发命令 | `getVoiceCmd` | `putVoiceCmd` | 需要 | 写入后广播 |
| `/history` | 属性历史，按 `did` 或整表返回 | `getHistory` | `appendHistory` | 需要 | 追加后广播 |
| `/ircap` | 万能遥控红外波形 | `getIrCapture` | `putIrCapture` | 需要 | 写入或清空后广播 |
| `/cmd` | v457 shell 控制命令队列 | `getCmd` | `putCmd` | 需要 | 写入后广播 |
| `/cmdack` | v457 命令执行回执 | `getCmdAck` | `putCmdAck` | 需要 | 写入后广播 |

此外还有 `/spec`（按型号取 spec、列列表、写入或删除）、`/delaytasks`（v407 延时任务）、`/removed`（删除墓碑）、`/voice`（语音口令表），它们共享同一鉴权逻辑。`Spec` 通道的 query 还支持路径形式 `/spec/<model>`，由 `fileForSpecOrPlain` 解析后落到 `assets/specs/` 中的单个 spec 文件。

**鉴权规则**

`ConfigProvider.callerTrusted` 接受同进程直调；跨进程调用会查询 `Binder.getCallingUid()` 对应包名，只有白名单内的包可读写。白名单包括：

| 白名单包 | 用途 |
| --- | --- |
| `com.mijia.devicesim` | 模块自身管理界面与命令生成 |
| `com.xiaomi.smarthome` | 米家注入层 |
| `com.miui.voiceassist` | 超级小爱 |
| `com.miui.voiceassistProxy` | 超级小爱代理进程 |
| `com.xiaomi.voiceassistant` | 小爱备用进程 |
| `com.xiaomi.mibrain.speech` | 小爱语音备用进程 |
| `com.duokan.phone.remotecontroller` | v469 万能遥控进程 |
| `com.android.shell` | adb shell 调试通道 |

另外 uid 等于 `1000`（MIUI 系统应用场景）也被放行，避免语音链路被误挡。任何不通过校验的方法调用都只设置 `EXTRA_OK = false`，不抛出业务异常。

**返回值与错误语义**

所有 `call(...)` 结果通过 `Bundle` 返回：

| 键 | 类型 | 含义 |
| --- | --- | --- |
| `ok` (`EXTRA_OK`) | Boolean | 写入成功、ping 可达、鉴权通过等布尔结果 |
| `payload` (`EXTRA_PAYLOAD`) | String | UTF-8 JSON 字符串，读方法的主要载荷 |
| `arg` (`EXTRA_ARG`) | String | 附加参数位，部分读方法用其指定 `did` 等 |
| `accepted` | Boolean | 控制命令是否被接受写入 cmd 队列 |

通用失败路径由 `try/catch` 包裹，最终一律返回 `ok=false`，并在日志中以 `Provider call <method> 异常` 记录。

**通知机制**

每次 `write(...)` 成功后调用 `notify(path)`；`ConfigChannel.notifyConfigChanged` 还负责把 `/config` 变更广播给所有已注册的 `ContentObserver`，使米家进程可以热重载而不重启。Provider 读取默认有 800ms 超时，超时后走兜底目录或 last-known-good 镜像，并记录 `PROVIDER_TIMEOUT` 诊断事件。

**Section sources**
- [ConfigProvider.java:1-90](file://app/src/main/java/com/mijia/devicesim/provider/ConfigProvider.java#L1-L90)
- [ConfigProvider.java:92-180](file://app/src/main/java/com/mijia/devicesim/provider/ConfigProvider.java#L92-L180)
- [ConfigProvider.java:180-280](file://app/src/main/java/com/mijia/devicesim/provider/ConfigProvider.java#L180-L280)
- [ConfigProvider.java:430-520](file://app/src/main/java/com/mijia/devicesim/provider/ConfigProvider.java#L430-L520)
- [ConfigChannel.java:20-120](file://app/src/main/java/com/mijia/devicesim/core/ConfigChannel.java#L20-L120)
- [Consts.java:60-140](file://app/src/main/java/com/mijia/devicesim/core/Consts.java#L60-L140)

### URI 详细行为表

| URI | 方法 | 主要参数 | 返回值 | 备注 |
| --- | --- | --- | --- | --- |
| `/config` | `getConfig` | 无 | `config.json` | 唯一数据源，含 `haEnabled`、`haBaseUrl`、`haToken` 等 |
| `/config` | `putConfig` | `extra.payload` 即 JSON | `{ ok }` | 同时广播 `/config` |
| `/state` | `getState` | 无 | state JSON | 假设备属性实时值 |
| `/state` | `putState` | `extra.payload` | `{ ok }` | 触发落盘与历史采样 |
| `/calllog` | `getCallLog` | 无 | 最近调用记录数组 | 按时间倒序回放 |
| `/calllog` | `putCallLog` | `extra.payload` | `{ ok }` | 覆盖写入 |
| `/history` | `getHistory` | `arg` 为 `did` | 单设备或整表历史 | 环形缓冲，超过 1000 条/185 天时淘汰最旧 |
| `/history` | `appendHistory` | `did` + `[{"t","k","v"}]` | `{ ok }` | 按秒节流，超出预算只覆盖最旧采样 |
| `/cmd` | `getCmd` | 无 | cmd JSON | 模块侧写入、米家侧消费 |
| `/cmd` | `putCmd` | cmd JSON | `{ ok }` | 写入后可能自动探活拉起米家 |
| `/cmdack` | `getCmdAck` | 无 | ack 数组 | 米家侧写入 |
| `/cmdack` | `putCmdAck` | ack JSON | `{ ok }` | 供脚本判断 wait 匹配 |
| `/ircap` | `getIrCapture` | 无 | 波形数组 | 追加模式写入 |
| `/ircap` | `putIrCapture` | 新波形 | `{ ok }` | 追加一条 |
| `/cmd` / `/cmdack` / `/ircap` | `control` | `did / op / key / mode / seq` | `{ accepted, seq, error? }` | `set/call/toggle/reset/wait`，`local/forward/both` |
| `/desc` | `describe` | `did` 或 `model` | 派生的属性/动作列表 | 缺 spec 时仍返回空集合，不报错 |
| `/spec/<model>` | `listSpec` | 无 | model 列表 | 由 spec manifest 生成 |
| `/spec/<model>` | `getSpec` | arg=model | model spec JSON | 不存在时 `no-spec` |
| `/spec/<model>` | `putSpec` | `extra.payload` | `{ ok }` | 最大 2MB |
| `/spec/<model>` | `deleteSpec` | arg=model | `{ ok }` | 写入后广播 `/spec` |

**统一控制入口 `control` 的完整约束**

`control` 不做实际下发，只做校验、补序号、落盘并通知：

| 请求字段 | 必填 | 含义 |
| --- | --- | --- |
| `did` | 是 | 目标设备标识 |
| `op` | 是 | `set`、`call`、`toggle`、`reset`、`wait`（wait 不落盘，直接盯 cmdack） |
| `key` | 非 reset 时必填 | 形如 `siid:piid` 或 `siid:aiid` |
| `mode` | 否，默认 `local` | `local`、`forward`、`both` |
| `seq` | 否 | 单调自增序号；为空由 Provider 从当前毫秒推进 |
| `value` / `args` | 按需 | 随控制动作携带 |
| `timeout` | wait 时有效 | 默认 3000ms，上限 30000ms |

失败原因集中在 `error` 字段：`empty`、`bad-json`、`no-did`、`bad-op`、`bad-key`、`bad-mode`、`write-failed`、`exception`。`wait` 在满足 `matched=true` 时才认为找到回执。

**Section sources**
- [ConfigProvider.java:280-430](file://app/src/main/java/com/mijia/devicesim/provider/ConfigProvider.java#L280-L430)
- [ConfigProvider.java:520-700](file://app/src/main/java/com/mijia/devicesim/provider/ConfigProvider.java#L520-L700)
- [Consts.java:140-200](file://app/src/main/java/com/mijia/devicesim/core/Consts.java#L140-L200)

## Home Assistant HTTP API 对接规范

### URL 与服务端点

模块不是 Home Assistant 的 REST 客户端，而是通过 HA 提供的服务端口调用 HA。连接出口统一收敛到 `HaHttp.open(baseUrl, token, method, path, body)`，它负责拼 URL、设置鉴权头与 UTF-8 JSON 体。

| 方向 | 方法 | URL | 请求头 | 典型响应 |
| --- | --- | --- | --- | --- |
| 状态轮询 | GET | `<baseUrl>/api/states` | `Authorization: Bearer <token>`<br/>`Accept: application/json` | 完整实体表 JSON 对象 |
| 连接测试 | GET | `<baseUrl>/api/` | 同上 | HA 版本信息 |
| 命令下发 | POST | `<baseUrl>/api/services/<domain>/<service>` | `Authorization: Bearer <token>`<br/>`Content-Type: application/json; charset=utf-8` | `{ "response": null }` 或服务定义体 |

`open` 默认连接超时为 2000ms、读取超时为 2500ms；`testConnection` 使用 3500ms。body 为 `null` 时保持无 output、无 `Content-Type`，以兼容 GET `/api/states` 与连接测试。

### 认证方式

认证固定为 Bearer：

- Token 来源：HA → 个人资料 → 安全 → 长期访问令牌。
- 请求头为 `Authorization: Bearer <token>`，其余由 `HaHttp` 自动生成。
- Token 也可放在 app 内配置的 `haToken` 或兜底文件 `/data/local/tmp/mijia_devicesim/ha.json` 中；若同时在 app 填写地址，则以 app 配置优先。

### 401 / 404 / 网络异常的判别

| 现象 | 判别方式 | 处置建议 |
| --- | --- | --- |
| 401/403 | HA 返回未授权 | Token 错误、过期或被撤销；重新生成长期访问令牌 |
| 404 | 服务端点不存在 | 多半地址写成 80/443 而非 8123；或 `entity.service` 拼错 |
| 400 | 服务参数不符 | 核对 `numAttr`、`option` 等服务文档 |
| 连接失败 | 底层 `IOException` 或超时 | 检查手机与 HA 是否同网段、HA 是否在运行 |

HA BRIDGE 文档明确区分了这四种：`401/403` 是令牌问题，`404` 是地址或端口，网络层失败是连通性问题。由于 `HaHttp.close` 吞掉全部异常，这些失败不会上抛到米家主链。

### 并发合并与时序约束

| 阶段 | 约束 | 依据 |
| --- | --- | --- |
| 米家 → HA 合并发 | 同一属性 180ms 内多次写入合并为最后一次 | `HaBridge.onPropertyWritten` 的 180ms 窗口 |
| 状态落盘 | DeviceStateStore 约 400ms 落盘 | `SimConfig` 与 `DeviceStateStore` 的刷新周期 |
| 历史采样 | 同一 `(did, key)` 每秒最多一条 | `DeviceHistory.MIN_INTERVAL_MS = 1000` |
| 历史容量 | 每设备 1000 条、保留 185 天 | `DeviceHistory` + `ConfigProvider.appendHistory` |
| HA → 米家轮询 | 默认 1500ms，下限 500ms，整表 GET `/api/states` | `haPollMs`，最小值限制 |
| 回调防环 | 应用远程值不调回 HA | `DeviceStateStore.applyRemote()` 显式绕过 HA 回调 |
| 线程隔离 | 轮询与 HTTP 使用独立池 | `HaBridge` 的轮询线程与 `HaHttp` 的断开封装 |

**并发时序要点**

1. 用户在米家面板操作一个属性，Hook 进入本地状态机。
2. 状态写入成功后 `HaBridge.onPropertyWritten` 进入 180ms 合并窗口，窗口到期才发出一次 HA 调用。
3. HA 收到 POST 后立刻返回，但模块不会等待它再把响应推回米家；面板值已经更新。
4. 下一轮轮询读到 HA 的状态变化后，`applyRemote()` 只改写本地状态机，不反向再发一遍。
5. 属性历史在写入时按秒去重，避免拖动滑条产生数十条无用记录。
6. 轮询频率越高越接近同步，但代价是拉取更多实体；设备量大时应放大 `haPollMs`。

```mermaid
sequenceDiagram
    participant User as "米家用户"
    participant Hook as "HostApiPanelHook"
    participant Store as "DeviceStateStore"
    participant Merge as "HaBridge 合并窗"
    participant Http as "HaHttp"
    participant HA as "HomeAssistant"
    participant Poll as "轮询线程"

    User->>Hook: "设置 2:1"
    Hook->>Store: "本地写属性"
    Store->>Merge: "提交合并"
    Store->>Store: "异步落盘"
    Merge->>Http: "合并后 POST service"
    Http->>HA: "Authorization: Bearer"
    HA-->>Http: "HTTP 响应"
    Note over Merge,HA: "不阻塞前端，失败静默"
    Poll->>HA: "GET /api/states"
    HA-->>Poll: "实体表"
    Poll->>Store: "applyRemote() 不回环"
    Store-->>User: "面板值刷新"
```

**图表来源**
- [HaBridge.java:1-120](file://app/src/main/java/com/mijia/devicesim/bridge/HaBridge.java#L1-L120)
- [HaHttp.java:20-69](file://app/src/main/java/com/mijia/devicesim/core/HaHttp.java#L20-L69)
- [DeviceHistory.java:20-60](file://app/src/main/java/com/mijia/devicesim/core/DeviceHistory.java#L20-L60)

**Section sources**
- [HaHttp.java:1-69](file://app/src/main/java/com/mijia/devicesim/core/HaHttp.java#L1-L69)
- [HA_BRIDGE.md:1-80](file://HA_BRIDGE.md#L1-L80)
- [ha-bridge-mapping.md:1-40](file://skill/mijia-sim-ha-bridge/references/ha-bridge-mapping.md#L1-L40)
- [DeviceHistory.java:1-102](file://app/src/main/java/com/mijia/devicesim/core/DeviceHistory.java#L1-L102)

## 外部系统契约

### 小米米家宿主 API

`docs/OFFICIAL_API_MAP.md` 记录了「官方能力 → 宿主实现 → 模块 Hook」的完整对照。其中与本模块交互最紧密的三条如下：

| 官方能力 | 宿主位置 | 模块处理位置 | 契约要点 |
| --- | --- | --- | --- |
| `getPropertyValues` | `XmPluginHostApi` 实现类 | `HostApiPanelHook` | 由本地状态机应答 |
| `setPropertyValue` | 同上 | `HostApiPanelHook` + `DeviceStateStore.write` | 写状态 → 触发 HA 合并 → 写历史 |
| `doAction` | 同上或 `RnDeviceCallStub` | `HostApiPanelHook` / `RnDeviceCallStub` | 动作在本机接受 |
| RN `batchdevicedatas` / `prop.get-set` / `action` | `MIOTServiceModuleCore.callSmartHomeAPI` | `RnCloudStub` | 统一返回 miIO 应答码 |

miIO 应答码遵循 `0 / 1 / -70xxxyzzz` 体系，`MiioCode` 统一封装；echo did 一律回显请求中的 did。RN 两条通道都经过这个统一码，因此上层判定只需看码，不需要区分具体通路。

### PropInfo 回传协议

`hook/RnPropInfoHook.java` 参与 PropInfo 链路，用于让 MIoT spec 相关调用走模块可控流程。与之配套的 spec 语义键由 `SpecKeys.java` 统一管理，转发和 HA 对齐都基于 `urn:miot-spec-v2:<kind>:<key>:...` 语义键，而不是按私有枚举编号硬编码。

该契约的关键点是：**属性与动作都以语义键为中心**。上游改动 enum 编号不会影响本模块，只要 spec 中的语义键保持稳定。

### 模拟设备控制命令

除了宿主 API，模块还提供 v457/v458 控制台通道，适合自动化脚本、adb 调试或 UI 调试页面使用。

| 通道 | 方向 | 数据形态 | 生命周期 |
| --- | --- | --- | --- |
| `content://.../cmd` | 模块 → 米家 | 控制命令 JSON | 米家侧消费后即被清理 |
| `content://.../cmdack` | 米家 → 模块 | 执行回执 | 脚本按 `seq` 匹配 |
| `describe(did/model)` | 模块内部 | 派生属性/动作清单 | 一次查询 |
| `control(payload)` | 调用方 → Provider | 带校验的控制载荷 | Provider 写盘不执行 |

`control` 与 `putCmd` 的关系是“收单”与“待命”：Provider 接收并确认顺序号，真机控制必须经由米家进程的 `CmdExecutor` 完成，结果写回 cmdack，再由 `wait` 或轮询消费。

**Section sources**
- [OFFICIAL_API_MAP.md:1-94](file://docs/OFFICIAL_API_MAP.md#L1-L94)
- [Consts.java:140-200](file://app/src/main/java/com/mijia/devicesim/core/Consts.java#L140-L200)

## 官方 API 映射表补充

`docs/OFFICIAL_API_MAP.md` 是一份回归矩阵，不是协议格式，但它定义了哪些能力是**模块本地替代**、哪些只是观测点。

| 类别 | 本地替代项 | 影响范围 |
| --- | --- | --- |
| 设备生命周期 | 墓碑、设备列表注入、设备归属房间 | 删除同步、房间改名/移动 |
| 属性与事件 | `getPropertyValues` / `setPropertyValue` / `doAction` | 统一走 miIO 应答码与语义键 |
| 属性历史 | 本地 SDS 替代云端 SDS | 1000 条/185 天、按秒采样 |
| 定时与自动化 | 本地 `on_time`、本地场景保存、自动化 2.0 元数据 | 分钟精度，本地生效 |
| OTA | 统一返回无新固件 | 关闭升级红点 |
| 百科与耗材 | 本地 catalog 详情、属性化耗材 | 缺失详情回退型号名 |
| 安全 | 蓝牙密码与账号安全弹窗绕过（默认关闭） | 需显式开启 |
| 方言应答 | miIO 码、did echo、节流去抖 | 影响 RN 两条通道 |

其中“本轮落地状态”一栏逐条标注了位置，例如统一节流去抖落在 `HaBridge.onPropertyWritten` 的 180ms 合并与 `DeviceStateStore` 的 400ms 落盘。这是理解并发语义最重要的两个锚点。

**Section sources**
- [OFFICIAL_API_MAP.md:1-94](file://docs/OFFICIAL_API_MAP.md#L1-L94)

## 三方拥有设备转发补充说明

`THIRD_PARTY_POSSESSION.md` 描述的是**第二条独立链路**：假设备 ←→ 真米家设备转发，而不是 HA 桥接。

核心规则：

| 维度 | 行为 |
| --- | --- |
| 触发点 | 标准属性写、标准动作、RN 插件调用 |
| 处理方式 | 不改业务逻辑，只改 `did`（及可选 `toDid`） |
| 是否进本地状态机 | 不再进入 |
| 是否走 HA | 不再走 HA |
| 关闭方式 | 清空 `forwardDid` |
| 可观测性 | `CallLog.op=EVENT`，`note=forward-bridge` |
| 编号不一致 | 填 `forwardMap` 精确映射 |
| 风险等级 | 门锁、燃气、大功率插座不建议转发 |

映射数组每项支持 `from`、`to`、`kind`（`property` 或 `action`）、`toDid`。未命中规则的条目回退为整台透传，也就是说没有 spec 的设备也能以 `did` 替换方式直通。

**Section sources**
- [THIRD_PARTY_POSSESSION.md:1-112](file://docs/THIRD_PARTY_POSSESSION.md#L1-L112)

## 双设备配置示例

`sim_devices_example.json` 是可导入的全量配置样例，包含两台设备：一盏灯和一个插座。它的结构由 `SimConfig` 与 `SimDevice` 共同约束。

### 顶层字段

| 字段 | 类型 | 作用 |
| --- | --- | --- |
| `version` | Number | 配置格式版本，当前为 1 |
| `injectEnabled` | Boolean | 是否在米家首页注入模拟设备 |
| `realDeviceBinding` | Boolean | 是否开启三方真设备绑定选择 |
| `cloudGuard` | Boolean | 云控守卫 |
| `scanInjection` | Boolean | 扫描页注入 |
| `acceptShortCircuit` | Boolean | 接受短路场景 |
| `persistState` | Boolean | 重启后持久化状态 |
| `verboseLog` | Boolean | 输出详细日志 |
| `passwordBypass` | Boolean | 安全密码绕过 |
| `probesEnabled` | Boolean | 探针与探测 |
| `updatedAt` | Number | 更新时间戳 |
| `haEnabled` | Boolean | 是否启用 HA 双向同步 |
| `haBaseUrl` | String | HA 地址，如 `http://IP:8123` |
| `haToken` | String | 长生命访问令牌 |
| `haPollMs` | Number | 轮询间隔，示例为 1500 |
| `devices` | Array | 设备列表 |

### 设备对象字段

| 字段 | 类型 | 是否必填 | 含义 |
| --- | --- | --- | --- |
| `did` | String | 是 | 以 `9` 开头的保留段，示例 `900713245x` |
| `model` | String | 是 | 决定界面的型号，例如 `yeelink.light.bslamp2`、`xiaomi.plug.mcn003` |
| `name` | String | 是 | 展示名，示例使用 `#` 前缀 |
| `roomName` | String | 是 | 房间名称，例如 `客厅` |
| `type` | String | 是 | 接入类型，示例均为 `wifi` |
| `enabled` | Boolean | 是 | 是否启用该设备 |
| `props` | Object | 是 | `siid:piid` → 取值，例如 `"2:1": true` |
| `roomId` | String | 否 | 房间 ID，稳定优于房间名 |
| `homeId` | String | 否 | 家庭 ID |
| `sort` | Number | 否 | 排序优先级 |
| `addedAt` | Number | 否 | 创建时间戳 |
| `extra` | Object | 否 | 扩展字段，承载 `haEnabled` 与 `haMap` |

### haMap 数组字段

`extra.haMap` 是一个 JSON 数组字符串，每条规则针对一个 `prop`：

| 字段 | 必填 | 含义 |
| --- | --- | --- |
| `prop` | 是 | 属性标识，形如 `2:1` |
| `entity` | 是 | HA 实体 id |
| `attr` | 否 | attributes 键，缺省用 `state` |
| `on` | 否 | 布尔打开服务 |
| `off` | 否 | 布尔关闭服务 |
| `numService` | 否 | 数值服务 |
| `numAttr` | 否 | 数值参数名 |
| `actionService` | 否 | 动作服务 |
| `actionPayload` | 否 | 动作额外参数，JSON 字符串 |
| `haEnabled` | 否 | 设备级 HA 开关 |

第一行示例把 `2:1` 映射到 `light.living_room` 的 `state`，并把 `2:2` 映射为亮度；第二行把插座的 `2:1` 映射到 `switch.tv_plug`，同时指定 `actionService` 与 `actionPayload`。

**Section sources**
- [sim_devices_example.json:1-58](file://sim_devices_example.json#L1-L58)
- [HA_BRIDGE.md:80-160](file://HA_BRIDGE.md#L80-L160)
- [ha-bridge-mapping.md:40-110](file://skill/mijia-sim-ha-bridge/references/ha-bridge-mapping.md#L40-L110)

## 依赖关系与调用时序

```mermaid
graph TB
    Script["adb/shell/脚本"] --> Provider["ConfigProvider"]
    MiHome["米家进程"] --> Provider
    Voice["小爱进程"] --> Provider
    IR["万能遥控进程"] --> Provider
    Shell["Android Shell"] --> Provider

    Provider --> ConfigFile["config.json / state.json / report.json<br/>calllog / rooms / homes / realdevs"]
    Provider --> History["history.json"]
    Provider --> Cmd["cmd.json / cmdack.json / ircap.json"]

    Storage["ConfigChannel 兜底目录<br/>/data/local/tmp/mijia_devicesim"] --> Provider
    Mirror["last-known-good 镜像"] --> Storage

    Hook["HostApiPanelHook / SpecPanelHook"] --> State["DeviceStateStore"]
    State --> Bridge["HaBridge"]
    State --> HistoryClient["DeviceHistory"]

    Bridge --> Http["HaHttp"]
    Http --> HA["HomeAssistant REST"]
    Poll["轮询线程"] --> HA

    HistoryClient --> History
```

**图表来源**
- [ConfigProvider.java:1-90](file://app/src/main/java/com/mijia/devicesim/provider/ConfigProvider.java#L1-L90)
- [ConfigChannel.java:20-120](file://app/src/main/java/com/mijia/devicesim/core/ConfigChannel.java#L20-L120)
- [HaBridge.java:1-120](file://app/src/main/java/com/mijia/devicesim/bridge/HaBridge.java#L1-L120)
- [HaHttp.java:20-69](file://app/src/main/java/com/mijia/devicesim/core/HaHttp.java#L20-L69)
- [DeviceHistory.java:20-60](file://app/src/main/java/com/mijia/devicesim/core/DeviceHistory.java#L20-L60)

## 故障排查指南

| 症状 | 定位路径 | 建议检查 |
| --- | --- | --- |
| 所有 read 返回空 | 先看日志里的 `provider-get-timeout` | 是否被 MIUI 阻止，改用兜底文件或 last-known-good |
| 写入成功但米家没刷新 | 检查 `EXTRA_OK` 与 `notify` | 确认白名单包是否匹配 |
| 控制面板点击后 HA 无响应 | HA 日志 | 是否为 404、400 或 token 401 |
| HA 改了但米家不动 | `read` 与 `attr` | 是否误写 `read:"false"`，attributes 键是否一致 |
| 数值换算反向 | `numScale` / `numOffset` | 注意下行先缩放后偏移 |
| HA 多设备时延迟高 | `haPollMs` | 把轮询放宽到 3000~5000ms |
| 属性历史丢失 | `minIntervalMs` | 一秒内相同 `(did, key)` 不会重复记录 |
| 命令写了没人执行 | cmd 队列 | 米家进程是否存活；开启 `autoLaunchHome` 后仍可能因 `su` 不可用而跳过启动 |
| 转发未发生 | CallLog 的 `forward-bridge` | 确认 `forwardDid` 不以 `9` 开头；确认 `from`/`to` 对齐 |
| HA 报 400 | 服务文档 | 核对 `numAttr`、`option` 是否与集成期望完全一致 |

Provider 层对绝大多数异常采取“失败即 false + 日志”，目的是保证 Hook 层抛异常不会导致米家崩溃；HA 侧同样吞掉全部 IO 异常。排障时应优先打开详细日志，并分别观察 `MijiaSim` 标签、`HaBridge` 日志、CallLog 与 cmdack。

**Section sources**
- [ConfigProvider.java:90-180](file://app/src/main/java/com/mijia/devicesim/provider/ConfigProvider.java#L90-L180)
- [ConfigProvider.java:700-780](file://app/src/main/java/com/mijia/devicesim/provider/ConfigProvider.java#L700-L780)
- [HaHttp.java:60-69](file://app/src/main/java/com/mijia/devicesim/core/HaHttp.java#L60-L69)
- [ha-bridge-mapping.md:110-173](file://skill/mijia-sim-ha-bridge/references/ha-bridge-mapping.md#L110-L173)

## 性能注意事项

- Provider 读取超时为 800ms，超时任务在 daemon 线程池中取消引用，不阻塞主线程退出。
- 属性历史采用环形缓冲并按秒去重，防止滑条连发撑爆 `history.json`。
- HA 轮询是全表 GET `/api/states`，设备多时不应贴 500ms。
- `control` 写盘后仅在确实发现米家进程死亡时才会尝试拉起，并用 `AtomicBoolean` 防止并发起多个子进程。
- `HaHttp` 的连接关闭对所有异常做空指针保护，避免释放资源本身成为崩溃点。

## 结论

本系统的对外契约由三层组成：

1. **ContentProvider** 提供 URI 形式的 JSON 数据面，承担配置、状态、历史、命令、波形与探测报告；鉴权基于 calling uid 与信任包白名单。
2. **HA HTTP API** 只接受 `Bearer` 认证，通过 `HaHttp` 统一连接与超时；失败按 401、404、400、网络异常四象限判别，并发通过 180ms 属性合并、400ms 落盘、1s 历史采样与整表轮询组合达成准双向同步。
3. **外部契约**以官方 API 映射表与 PropInfo/语义键为中心，配合 v457/v458 控制通道、三方真设备转发以及可直接导入的双设备示例文件，构成脚本与第三方集成的稳定输入面。

对外部系统的调用都应视为幂等友好、失败可恢复的副作用通道；任何网络层或校验失败都不应中断米家主链路。
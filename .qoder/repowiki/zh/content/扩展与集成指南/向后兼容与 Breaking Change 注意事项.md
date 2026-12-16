# 向后兼容与 Breaking Change 注意事项

<cite>
**本文档引用的文件**   
- [ha.json.example](file://ha.json.example)
- [HA_BRIDGE.md](file://HA_BRIDGE.md)
- [sim_devices_example.json](file://sim_devices_example.json)
- [ConfigProvider.java](file://app/src/main/java/com/mijia/devicesim/provider/ConfigProvider.java)
- [SimConfig.java](file://app/src/main/java/com/mijia/devicesim/core/SimConfig.java)
- [ForwardBridge.java](file://app/src/main/java/com/mijia/devicesim/bridge/ForwardBridge.java)
- [HaAutoMapper.java](file://app/src/main/java/com/mijia/devicesim/bridge/HaAutoMapper.java)
- [ConfigChannel.java](file://app/src/main/java/com/mijia/devicesim/core/ConfigChannel.java)
- [USAGE.md](file://docs/USAGE.md)
- [THIRD_PARTY_POSSESSION.md](file://docs/THIRD_PARTY_POSSESSION.md)
- [forward-map-example.json](file://skill/mijia-sim-ha-bridge/assets/forward-map-example.json)
- [ha-map-example.json](file://skill/mijia-sim-ha-bridge/assets/ha-map-example.json)
</cite>

## 目录

1. [文档目标与适用范围](#文档目标与适用范围)
2. [配置格式演进总览](#配置格式演进总览)
3. `haMap` 字段的演进与迁移策略
4. `forwardMap` 的格式变更与已有配置行为
5. 读取优先级与版本兼容性意义
6. Provider 鉴权边界与最小权限建议
7. Breaking change 发布检查清单
8. 上游同步后的补丁重打注意事项
9. 新旧格式对照表
10. 因版本不匹配无法启动的常见报错与恢复方案
11. [结论与日常维护建议](#结论与日常维护建议)

## 文档目标与适用范围

本文面向升级该仓库时负责向后兼容的人员：发布新版本前，需要确认配置结构、默认值、鉴权入口和上游补丁是否仍然满足既有用户。

核心判断原则如下：

1. **已有 JSON 字段只降级、不破坏**。解析失败必须返回可用默认值或空配置，不能把异常抛出到米家热路径。
2. **新字段必须有显式默认值**。老配置没有该键时，补齐逻辑要回到当前稳定语义。
3. **新增能力默认关闭**。只有明确需要高频开销、可被副作用影响安全性的开关才默认关闭；否则先观察再收敛。
4. **用户可见行为差异必须体现在 changelog**。如果升级后行为改变，但旧配置依然合法，就属于 breaking change，需要版本号提示与回滚路径。
5. **鉴权白名单扩展必须同时说明风险**。新增允许调用的包名不是纯功能改动，而是跨进程信任面变化。
6. **所有兼容规则都应以代码实现为准**，文档和示例只做契约说明。

## 配置格式演进总览

项目当前使用两层“版本 + schemaVersion”来描述兼容状态：

| 位置 | 含义 | 兼容策略 |
|---|---|---|
| `SimConfig.version` | 旧版数值键，仍保留，用于向上兼容最早的一批数据 | 老配置读到 `1` 会升到当前值 |
| `SimConfig.schemaVersion` | 给人看的语义版本，导出和体检可见 | 始终写成 `CURRENT_VERSION` |
| `SimDevice.extra.haMap` | 每设备的 HA 映射数组（字符串化） | 新增配置用 `haMap`；旧单键兼容读取 |
| `SimDevice.extra.forwardMap` | 真设备转发映射数组（字符串化） | 未传 `toDid` 时继承 `forwardDid` |
| `config.json` | 唯一数据源，通过 ContentProvider 写入并广播 | Provider 写后 `notifyChange`，无需重启 |

```mermaid
flowchart TD
    A["旧 config.json"] --> B["SimConfig.fromJson"]
    B --> C["migrate 清理废弃字段<br/>补齐默认字段"]
    C --> D["输出稳定 shape"]
    D --> E["ContentProvider 持久化"]
    E --> F["各进程镜像副本"]
    F --> G["运行时读取"]
```

**图表来源**
- [SimConfig.java:1-281](file://app/src/main/java/com/mijia/devicesim/core/SimConfig.java#L1-L281)
- [ConfigProvider.java:1-991](file://app/src/main/java/com/mijia/devicesim/provider/ConfigProvider.java#L1-L991)

**小节来源**
- [SimConfig.java:1-281](file://app/src/main/java/com/mijia/devicesim/core/SimConfig.java#L1-L281)
- [USAGE.md:120-140](file://docs/USAGE.md#L120-L140)

## haMap 字段的演进与迁移策略

### 旧 push 格式与新式 haMap 的区别

早期 HA 桥接依赖手工 push 的 `ha.json`，其典型结构是根级连接信息加上简单实体对齐；新的 HA 桥接则把每台的映射收进设备级的 `extra.haMap` 数组，并把连接信息纳入 `config.json`。

| 维度 | 旧版 push 方式 | 新式 haMap 方式 |
|---|---|---|
| 存放位置 | `/data/local/tmp/mijia_devicesim/ha.json` | 模块 app 的 `config.json` |
| 连接参数 | push 文件中包含地址、token、轮询间隔等 | `haEnabled` / `haBaseUrl` / `haToken` / `haPollMs` / `haSyncReq` |
| 配置来源 | root 文件兜底通道 | 优先走 App 内的 Provider 实时通道 |
| 生效时机 | 读兜底文件 | Provider 写入后 `notifyChange`，其他进程重载 |
| 覆盖关系 | 一旦在界面填写 HA 地址，就不再以 push 文件为主 | 旧 `ha.json` 只作为可读兜底，不再权威 |
| 迁移信号 | 无显式信号 | 首次使用「HA 连接设置」即视为开始迁移 |
| 切回路径 | 界面上的清空操作可回到兜底行为 | 清除 App 内配置后重新走兜底 |

`ha.json.example` 目前仍保留，主要承担两个职责：

1. 记录 HA 长期访问令牌的占位写法，提醒用户不要直接提交真实 token。
2. 让开发者快速理解 `baseUrl`、`token`、`pollMs` 三个关键参数的实际取值形式。

当用户第一次在「HA 连接设置」中填入地址并保存时，`config.json` 中的 `haBaseUrl`、`haToken`、`haPollMs` 成为权威值。旧版本的 push `ha.json` 仍可被识别，但不会覆盖 App 已填写的配置。

### 何时应该迁移

建议在以下情况执行迁移：

| 触发条件 | 建议动作 |
|---|---|
| 新版本把 HA 连接接入 Provider 通道 | 打开「HA 连接设置」，填写地址与长期访问令牌 |
| 当前仍靠 push `ha.json` 控制启停 | 先在界面确认双向同步可以正常工作，再移除手工 push 的文件 |
| 需要多台设备批量更新映射 | 把每个设备的 `extra.haMap` 统一整理为可导入的 config 格式 |
| 调试发现界面填了地址但推送文件仍在起效 | 用界面清空按钮切回兜底后再对比 |

`sim_devices_example.json` 提供的是可直接导入的 `config.json` 格式样例，其中的 `extra.haMap` 已是标准 haMap 数组形式，适合用来验证导入链路，而不应再当成旧版 `ha.json` 解释。

### haMap 内部字段的新旧兼容

`HaAutoMapper` 生成的规则与 `HaBridge` 使用的 Rule 保持一致：

- `prop` 必填，形如 `siid:piid`。
- `entity` 必填。
- `attr`、`on`、`off`、`numService`、`numAttr`、`enumMap`、`enumRound`、`numOffset`、`numScale`、`read` 等按需写入。
- 新增的映射字段若为空，JSON 序列化时会跳过，因此老客户端不会因为不认识完整规则而崩溃。
- 已经弃用的 `haEntityId`、`haProp`、`haOn` 等旧单映射键仍兼容读取；新配置请统一使用 `haMap` 数组。

```mermaid
sequenceDiagram
    participant User as "模块管理界面"
    participant Bridge as "ConfigRepository"
    participant Provider as "ConfigProvider"
    participant File as "files/config.json"
    participant Home as "米家进程"

    User->>Bridge: "保存 HA 连接或 haMap 规则"
    Bridge->>Provider: "PUT config"
    Provider->>File: "先写 .tmp 再 rename"
    Provider->>Home: "notifyChange"
    Home->>Provider: "GET config"
    Home-->>User: "热重载后生效"
```

**图表来源**
- [SimConfig.java:220-281](file://app/src/main/java/com/mijia/devicesim/core/SimConfig.java#L220-L281)
- [ConfigProvider.java:900-991](file://app/src/main/java/com/mijia/devicesim/provider/ConfigProvider.java#L900-L991)
- [HA_BRIDGE.md:35-45](file://HA_BRIDGE.md#L35-L45)

**小节来源**
- [ha.json.example:1-6](file://ha.json.example#L1-L6)
- [HA_BRIDGE.md:35-45](file://HA_BRIDGE.md#L35-L45)
- [HA_BRIDGE.md:115-174](file://HA_BRIDGE.md#L115-L174)
- [sim_devices_example.json:1-58](file://sim_devices_example.json#L1-L58)
- [HaAutoMapper.java:1-200](file://app/src/main/java/com/mijia/devicesim/bridge/HaAutoMapper.java#L1-L200)

## forwardMap 的格式变更与已有配置行为

### 关键字段语义

真设备转发配置写在 `SimDevice.extra` 中：

| 字段 | 类型 | 是否必填 | 默认行为 |
|---|---|---|---|
| `forwardDid` | 字符串 | 转发开启时需要 | 指定目标真 did |
| `forwardMap` | 字符串化的 JSON 数组 | 可选 | 留空或空数组表示整台透传 |
| `forwardOn` | 字符串 | 可选 | `"1"` 或 `"true"` 视为开 |
| `from` | 字符串 | map 项中指明假设备编号 | 精确匹配 `siid:subId` |
| `to` | 字符串 | 可选 | 缺省等于 `from` |
| `kind` | 字符串 | 可选 | 缺省使用当前通道属性或动作语义 |
| `toDid` | 字符串 | 可选 | 该项缺省时继承 `forwardDid` |

### 格式升级带来的影响

| 变更点 | 已有配置的行为 | 开发注意事项 |
|---|---|---|
| `toDid` 不再要求每项重复填写 | 缺失时自动取 `forwardDid` | 升级后不应强制重写旧 map 项 |
| `kind` 缺失时自动推断为当前调用通道 | 历史纯透传映射仍能命中 | 读取时必须区分 property 与 action 编号 |
| 透传行为保持未变 | 没写 `forwardMap` 或写 `[]` 仍按 `forwardDid` 原编号下发 | 不可把空 map 改成强制全匹配 |
| `forwardOn` 未写时按是否有 `forwardDid` 推断 | 老用户的隐式开启仍然有效 | 新代码必须沿用相同推断逻辑 |
| HA 同步开启时转发被视为关闭 | 防同设备同时向两个方向下发 | 互斥判断要在读写两侧同时执行 |

```mermaid
flowchart TD
    Start(["收到设备操作"]) --> CheckOn{"forwardOn 是否开启？"}
    CheckOn -->|否| Default["走本地状态机"]
    CheckOn -->|是| CheckHa{"HA 桥接是否开启？"}
    CheckHa -->|是| ForwardBlocked["转发视为关闭"]
    CheckHa -->|否| Lookup["按 from 精确查找 forwardMap"]
    Lookup --> Hit{"是否命中？"}
    Hit -->|是| UseRule["使用 to / toDid / kind"]
    Hit -->|否| DefaultRule["默认透传：<br/>to=from，toDid=forwardDid"]
    UseRule --> Rewrite["改写参数对象编号与目标 did"]
    DefaultRule --> Rewrite
    Rewrite --> Release["放行米家原生链路"]
    Release --> End(["结束"])
    Default --> End
    ForwardBlocked --> Default
```

**图表来源**
- [ForwardBridge.java:1-200](file://app/src/main/java/com/mijia/devicesim/bridge/ForwardBridge.java#L1-L200)

**小节来源**
- [ForwardBridge.java:1-200](file://app/src/main/java/com/mijia/devicesim/bridge/ForwardBridge.java#L1-L200)
- [forward-map-example.json:1-24](file://skill/mijia-sim-ha-bridge/assets/forward-map-example.json#L1-L24)
- [THIRD_PARTY_POSSESSION.md:40-112](file://docs/THIRD_PARTY_POSSESSION.md#L40-L112)

## 读取优先级与版本兼容性意义

系统对配置的读取顺序是：

1. adb/root 兜底文件。
2. ContentProvider 实时配置。
3. 本进程的 last-known-good 镜像。

这并不只是一个性能优化，而是兼容策略的核心：

- 兜底文件允许离线灌入配置，也允许灰度回归，但会覆盖界面的保存结果。
- Provider 是默认首选写入通道；它失败时不能把空配置当作权威，否则会误判成“设备全部消失”。
- last-known-good 在每个进程独立存在，避免 MIUI 杀进程导致跨进程调用抛错后，整个米家进程进入持续空读。

```mermaid
flowchart TD
    Request["某进程请求配置"] --> RootDir["检查 adb/root 兜底目录"]
    RootDir --> RootHit{"找到可用文件？"}
    RootHit -->|是| UseRoot["使用兜底文件"]
    RootHit -->|否| CallProvider["调用 ConfigProvider"]
    CallProvider --> ProviderOk{"调用成功且有数据？"}
    ProviderOk -->|是| SaveMirror["刷新本进程 last-known-good 镜像"]
    ProviderOk -->|否| LoadMirror["加载本进程镜像文件"]
    SaveMirror --> Return["返回配置"]
    LoadMirror --> MirrorHit{"镜像非空？"}
    MirrorHit -->|是| Return
    MirrorHit -->|否| ReportNone["上报 none 来源"]
    ReportNone --> Return
```

**图表来源**
- [ConfigChannel.java:1-509](file://app/src/main/java/com/mijia/devicesim/core/ConfigChannel.java#L1-L509)
- [USAGE.md:109-175](file://docs/USAGE.md#L109-L175)

### 为什么这个优先级对兼容很重要

1. **升级后可以滚动修复**：如果新版本 `config.json` 有问题，可以通过临时替换兜底文件快速回滚。
2. **避免崩溃传播**：Provider 读不到时不缓存 null，Hook 层再次请求时才重试，降低冷启动阶段崩溃概率。
3. **多进程一致性**：镜像是本地副本，因此同一份 remote source 在冷启动场景可能短暂不一致，需要以 `notifyChange` 与内存态机为准。
4. **诊断能力**：调试页上报的 `root`、`provider`、`mirror`、`none` 能直接定位是渠道问题还是配置文件本身的问题。

**小节来源**
- [ConfigChannel.java:1-509](file://app/src/main/java/com/mijia/devicesim/core/ConfigChannel.java#L1-L509)
- [USAGE.md:109-175](file://docs/USAGE.md#L109-L175)
- [ConfigProvider.java:1-200](file://app/src/main/java/com/mijia/devicesim/provider/ConfigProvider.java#L1-L200)

## Provider 鉴权边界与最小权限建议

`ConfigProvider` 是所有 JSON 文件的唯一读写者，包括 `config.json`、`state.json`、`report.json`、`calllog.json`、`rooms.json`、`homes.json`、`realdevs.json`、`voicecmd.json`、`cmd.json`、`cmdack.json`、`removed.json`、`history.json` 和 `ircap.json`。

鉴权入口由 `callerTrusted` 实现，逻辑为：

| 调用方特征 | 判定 |
|---|---|
| 同进程 uid | 直接放行 |
| uid 为 `1000` | 放行，因为 MIUI 系统应用可能跑在 system uid |
| 包名在白名单 | 放行 |
| 其他情况 | 拒绝，写入返回 `ok=false`，读取不返回 payload |

受保护的受控总线文件涉及账号、网络凭据和设备映射：

| 文件 | 风险点 | 保护要点 |
|---|---|---|
| `config.json` | 含 HA 长期访问令牌 | 禁止任意 APK 读取；adb shell 走可信包 `com.android.shell` |
| `state.json` | 包含属性实时值与控制写入 | 仅允许模块和管理链 |
| `realdevs.json` | 暴露账号内真实设备 did 与模型 | 不应开放给外部业务脚本 |
| `rooms.json` / `homes.json` | 暴露家庭房间拓扑 | 仅限宿主与 UI 链路 |
| `voicecmd.json` | 小爱语音命中的本地转发命令 | 受 `VOICE_PACKAGES` 白名单约束 |
| `ircap.json` | 万能遥控红外波形 | 只允许万能遥控进程与界面 |
| `cmd.json` / `cmdack.json` | v457 shell 控制通道 | 接受整段 JSON 时需做大小限制与解码校验 |
| `report.json` / `calllog.json` | 运行日志与命令日志 | 日志不得上传敏感字段 |

`isJsonArgMethod` 方法列出的整段 JSON 载荷方法包括配置写入、状态写入、命令、回执、控制和红外抓码；这些方法会从 `--arg` 接收原始 JSON，并自动尝试 Base64 解码，从而绕过 Android `content` 命令按冒号切分 `--extra` 的限制。这个能力提升了脚本可用性，但也意味着脚本端传入的数据要经过长度、编码和后续校验三重约束。

### 最小权限建议

1. **不要把整个 provider 的 authority 当作公开 API**。除现有白名单外，新增包名必须逐项评估。
2. **长生命周期令牌只留在 `config.json` 中**，不在日志、报告、调用记录里明文输出。
3. **真实设备清单与房间数据不做对外共享**；它们不是第三方集成需要的通用数据接口。
4. **对 JSON 载荷维持 2MB 上限**；超大数据应返回失败，而不是截断写入半结构化 JSON。
5. **脚本调用应使用经 Base64 打包的最小参数**，避免命令行直接夹带 token。
6. **任何新增 read/write/call 入口都要补充两条说明**：谁调用、泄露了什么、非法调用会被记录在哪条日志上。
7. **`uid == 1000` 的放行是安全妥协**，不是开放给普通用户应用的权限；增加系统 UID 类行为时要特别谨慎。

**小节来源**
- [ConfigProvider.java:1-200](file://app/src/main/java/com/mijia/devicesim/provider/ConfigProvider.java#L1-L200)
- [ConfigProvider.java:900-991](file://app/src/main/java/com/mijia/devicesim/provider/ConfigProvider.java#L900-L991)

## Breaking change 发布检查清单

新版本发布前应逐项确认以下内容：

| 检查项 | 验证方式 | 不符合时的处置 |
|---|---|---|
| 版本号与 schemaVersion 是否一致 | 比较 `SimConfig.CURRENT_VERSION` 和导出文件 | 不同步时补上迁移路径 |
| 字段标记为废弃但没有兼容读取 | 用不含新键的 JSON 解析 | 恢复 optXXX + 默认值 |
| 旧字段是否还能回填旧值 | 导入含 `haEntityId` / `haProp` / `haOn` 的老配置 | 不允许覆盖用户已有映射 |
| 默认值是否会改变老用户行为 | 对比升级前后 `SimConfig.fromJson` 的结果 | 默认值应保持或明确列为 breaking change |
| 新默认能力是否可能造成性能或副作用 | 查看默认开关是否开启高频采集 | 高频能力默认关闭 |
| Provider 鉴权白名单是否新增 | 审查 `TRUSTED_PACKAGES` 变动 | 逐包说明安全理由 |
| 配置损坏时是否仍返回可用对象 | 用脏 JSON、超大 JSON、Base64 失败串测试 | 解析失败只能降为 `empty()` |
| 写盘是否可能留下半成品 | 确认 `.tmp` + `renameTo` 流程 | 不能直接覆盖正在被读的 JSON |
| notifyChange 是否在每次成功写入后执行 | 检查 PUT 入口 | 热重载失效需立即修复 |
| 用户可见行为是否与上一版本不同 | 对比界面提示、日志来源、跳转路径 | 在 changelog 中标明 |
| 回滚方案是否存在 | 尝试从最近 3 版备份恢复 | 恢复入口必须能单独工作 |
| 上游同步后是否保留了桥接补丁 | 运行幂等补丁脚本并查看 skip 日志 | 冲突文件先解冲突再运行脚本 |

## 上游同步后的补丁重打注意事项

本 fork 的 HA 桥接能力建立在若干具体源码之上，包括 HA 桥接核心、设备状态回写、设备列表轮询、Xposed bootstrap、配置字段注入以及界面菜单入口。把这些改动向更稳定的上游合并时，最容易出现两类问题：

1. **行级 diff 冲突**。例如常量名、Hook 方法签名、消息格式、日志标签、UI 菜单位置发生了变化。
2. **语义补丁被静默丢弃**。如果脚本只按固定注释锚点匹配，那么上游改动会把锚点移走，导致部分补丁未应用。

推荐的维护方式：

| 步骤 | 目的 | 注意点 |
|---|---|---|
| 在干净上游仓库执行幂等脚本 | 自动 SKIP 已打锚点、补打未打补丁 | 脚本必须兼容 CRLF/LF |
| 先查看 SKIP 日志 | 确认哪些改动被识别为已存在 | 误报会导致下次仍冲突 |
| 查看生成本地备份 | 文件名通常为带 `.ha-bridge-orig` 后缀的原文件 | 不要直接删除，可作为解冲突参考 |
| 手动解冲突后重新编译 | 避免只在 gradle 任务间部分编译 | 用 `./gradlew assembleDebug` 生成最终产物 |
| 安装后验证三个入口 | Provider、HA 连接设置、HA 映射 | 任一环节失效都不算修复完成 |
| 对比 git diff 是否多出意外修改 | 防止编辑器自动格式化污染补丁 | 只接受必要解冲突 |

幂等脚本的输入是当前分支的工作区，因此不要在混入大量未提交更改的环境下直接执行。若上游重构规模很大，可先把桥接能力拆成更小的独立提交，减少单次重打成本。

**小节来源**
- [HA_BRIDGE.md:1-35](file://HA_BRIDGE.md#L1-L35)
- [HA_BRIDGE.md:160-174](file://HA_BRIDGE.md#L160-L174)

## 新旧格式对照表

本节把最容易混淆的三个配置维度放在一起对比。

| 配置项 | 旧形式 | 新形式 | 迁移影响 |
|---|---|---|---|
| HA 连接 | `ha.json` 根级 baseUrl/token/pollMs | `config.json` 中的 `haEnabled`、`haBaseUrl`、`haToken`、`haPollMs` | 页面填入后，push 文件退为兜底 |
| HA 映射 | 设备级 `haEntityId`、`haProp`、`haOn` 等散列键 | 设备 `extra.haMap` 中的 JSON 数组字符串 | 旧键兼容读取，新增配置一律走 `haMap` |
| 真设备目标 | 仅 `forwardDid` | `forwardDid` + 可选 `forwardMap` | 未写 `forwardMap` 时仍整台透传 |
| forwardMap 目标 did | 每条规则可能重复填写 | `toDid` 缺省继承 `forwardDid` | 已有 map 仍可工作 |
| 转发开关 | 只凭是否填写 did 推断 | 新增 `forwardOn`，仍兼容推断 | 不影响既有用户行为 |
| 配置读取 | 只依赖 push 文件或 Provider | 兜底文件 → Provider → last-known-good | 冷启动容错更强，诊断更清晰 |
| 生效方式 | push 完通常需要重启或重新加载 | Provider `notifyChange` 热重载 | 不再必须杀进程 |
| 配置备份 | 单文件备份 | 最近 3 版自动备份 | 支持多次回滚 |
| 示例文件 | `ha.json.example` | `sim_devices_example.json` | 前者仍是连接参数参考，后者是可导入的全量样例 |

```mermaid
graph TB
    OldHa["旧 ha.json"] --> Legacy["仅作为兜底"]
    AppConfig["App 内 HA 连接"] --> Config["config.json"]
    Config --> Provider["ConfigProvider"]
    Legacy --> Provider
    Provider --> State["state.json"]
    Provider --> DeviceList["config.json devices"]
    Provider --> Mapping["device extra.haMap"]
    Provider --> Forwarding["device extra.forwardDid / forwardMap"]
```

**图表来源**
- [ha.json.example:1-6](file://ha.json.example#L1-L6)
- [sim_devices_example.json:1-58](file://sim_devices_example.json#L1-L58)
- [ConfigProvider.java:1-200](file://app/src/main/java/com/mijia/devicesim/provider/ConfigProvider.java#L1-L200)
- [ForwardBridge.java:1-200](file://app/src/main/java/com/mijia/devicesim/bridge/ForwardBridge.java#L1-L200)

## 因版本不匹配无法启动的常见报错与恢复方案

| 现象 | 最可能的原因 | 恢复方案 |
|---|---|---|
| 打开米家后假设备全部消失 | Provider 不可达时，上层把空结果当作权威 | 检查模块是否启用；用 `getReport` 查看当前来源 |
| 日志出现 “Unknown authority” | 模块进程被 MIUI 杀死，跨进程回调抛出 | 先打开一次模块界面唤醒服务，再打开米家 |
| 保存配置后首页无变化 | `notifyChange` 未被触发，或首页仍在读缓存 | 下拉刷新，或退出米家再进；检查 Provider 日志 |
| Provider 写入返回失败 | payload 过大、磁盘路径不可写、rename 失败 | 查看 Provider 写入日志，清理残留 tmp 后重试 |
| 配置解析失败导致米家行为异常 | 脏 JSON 或字段形状突变 | `SimConfig.parse` 会返回空配置，但仍需恢复最近一次备份 |
| 新版把默认开关改掉后行为异常 | 老配置未包含新字段，补齐逻辑给了新默认值 | 回退到上一版配置或手动编辑默认值 |
| 锁或空调映射看起来反向 | `enumMap` 首项与 on/off 对应关系不正确 | 按规则调整枚举顺序或使用「需确认」项重新选择 |
| 转发了但真设备没反应 | `forwardDid` 不是真实在线设备，或 `forwardMap` 的 `from`/`to` 编号不一致 | 用“选真设备”重新对齐，或打开实时调试核对 `forward-bridge` 流水 |
| 切换模式后风速被重置 | `modeResetFan` 默认为开 | 在该规则上设置为关闭，或指定明确的 `modeResetFanValue` |
| 同步上游后桥接功能丢失 | 补丁锚点被上游移动，脚本未识别 | 重新运行幂等脚本，并检查 `.ha-bridge-orig` 备份 |

恢复顺序建议：

1. 先确认模块在 LSPosed 中启用、作用域正确。
2. 用模块首页检查三项状态：框架生效、Provider 连通、米家已装。
3. 查看当前读取来源，先区分是渠道问题还是文件内容问题。
4. 恢复到最近一次成功的配置备份。
5. 如果怀疑是 new breaking change，再检查对应字段默认值是否改变了用户可见行为。
6. 对于 `forwardDid` 相关故障，先看调用日志中是否有转发记录，再查真实设备在线状态。

**小节来源**
- [SimConfig.java:240-281](file://app/src/main/java/com/mijia/devicesim/core/SimConfig.java#L240-L281)
- [Usage:120-175](file://docs/USAGE.md#L120-L175)
- [ConfigProvider.java:900-991](file://app/src/main/java/com/mijia/devicesim/provider/ConfigProvider.java#L900-L991)
- [THIRD_PARTY_POSSESSION.md:80-112](file://docs/THIRD_PARTY_POSSESSION.md#L80-L112)
- [HA_BRIDGE.md:35-45](file://HA_BRIDGE.md#L35-L45)

## 结论与日常维护建议

向后兼容的核心不是“记住每个历史字段”，而是遵守固定的设计准则：

1. **解析层永远返回可用对象**。失败走 `empty()`，失败原因进入日志，不让 Hook 层崩溃。
2. **迁移只做填充和清洗**。已知废弃键被移除，缺失键补齐默认值，但已有用户值不被覆盖。
3. **高副作用能力默认关闭**。诊断探针、真设备绑定、扫码注入等都需要显式打开。
4. **配置文件有单一落地点**。所有写入必须经 `ConfigProvider`，并在成功后通知所有观察者。
5. **读取有三层兜底**。root 文件、实时 Provider、进程镜像依次构成容错体系。
6. **鉴权必须随功能增长一起审计**。新增包名就是扩大信任面，应逐个给出理由。
7. **示例文件是契约，不是实现**。`ha.json.example` 用于连接参数提示，可导入样例在 `sim_devices_example.json` 中，真正决定行为的代码在 `SimConfig`、`ForwardBridge`、`HaAutoMapper` 与 `ConfigProvider` 中。
8. **发布前至少跑一次“老配置到新配置”的端到端转换测试**，覆盖 haMap、forwardMap、鉴权白名单、Provider 写入、`notifyChange` 和热重载。

未来新增 breaking change 时，应按本文第 7 节的检查清单逐项打分。如果有任何一条为否，就说明这次发布对既有用户来说还不可用。
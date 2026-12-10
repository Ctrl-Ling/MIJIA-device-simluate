# 备份回滚与 ha.json 兼容

<cite>
**本文档引用的文件**
- [SimConfig.java](file://app/src/main/java/com/mijia/devicesim/core/SimConfig.java)
- [ConfigProvider.java](file://app/src/main/java/com/mijia/devicesim/provider/ConfigProvider.java)
- [ConfigChannel.java](file://app/src/main/java/com/mijia/devicesim/core/ConfigChannel.java)
- [HaHttp.java](file://app/src/main/java/com/mijia/devicesim/core/HaHttp.java)
- [ha.json.example](file://ha.json.example)
- [sim_devices_example.json](file://sim_devices_example.json)
- [ha-map-example.json](file://skill/mijia-sim-ha-bridge/assets/ha-map-example.json)
- [HA_BRIDGE.md](file://HA_BRIDGE.md)
- [USAGE.md](file://docs/USAGE.md)
</cite>

## 目录

1. [引言](#引言)
2. [项目结构中的配置落点](#项目结构中的配置落点)
3. [核心组件：配置、桥接与 Provider](#核心组件配置桥接与-provider)
4. [备份与回滚机制](#备份与回滚机制)
5. [配置格式迁移：SimConfig 版本策略](#配置格式迁移simconfig-版本策略)
6. [旧版 ha.json 兜底兼容](#旧版-hajson-兜底兼容)
7. [依赖关系分析](#依赖关系分析)
8. [性能与容灾特性](#性能与容灾特性)
9. [故障排查清单](#故障排查清单)
10. [总结](#总结)

## 引言

本章节聚焦「配置容灾」与「格式兼容」两条线，目标是在用户升级、误改配置或切换版本时，既能保留历史痕迹，又能让旧配置安全地变成新配置。文档覆盖三部分能力：

- **备份与回滚**：保存时按滚动方式保留最多 3 代 `devices.bak.*.json`；恢复到最近备份不破坏当前档，并明确对 `schemaVersion`、`updatedAt`、`devices` 的影响；恢复后必须通过 Provider 通知让其他进程重新读取。
- **SimConfig 版本迁移**：`CURRENT_VERSION = 2` 与 `version` / `schemaVersion` 的含义差异；`fromJson` 的迁移只补齐缺失键、删除废弃键；解析失败返回空配置而不是崩溃；`toJson()` 的输出字段顺序。
- **旧版 ha.json 兼容**：老版本 push 顶层字段的含义与新版 `config.json` 字段的映射；升级到新版本时必须把 HA 配置移入 `config.json`；并说明示例文件中 `haMap` 字符串化 JSON 的写法，以及 `props` 中 `"2:1"` 这类键的命名规范。

最后给出升级后的 Checklist，帮助快速确认 `schemaVersion`、探针默认状态与 `haToken` 是否完整。

## 项目结构中的配置落点

设备清单和全局开关由同一份 JSON 承载：这是模块里「一份 JSON 作为唯一配置源」的实现基础。实际落盘文件在模块自身进程的 `files/config.json` 中，而跨进程读写统一经过导出的 `ContentProvider`，从而避免 SELinux 直接开放私有目录。

| 位置 | 用途 | 读取来源说明 |
|---|---|---|
| `files/config.json` | 设备清单 + 全局开关，包括 HA 连接与 `haEnabled` | 主通道，Provider 写入后通过 `notifyChange` 热重载 |
| `/data/local/tmp/mijia_devicesim/` | root/adb 场景的兜底目录 | 优先级高于 Provider，方便离线灌配置或 A/B 回归 |
| `files/<process>/mijia_devicesim_config.json` | 每个进程的 last-known-good 镜像 | 当 Provider 不可用或超时时的冷启动兜底 |
| `ha.json` | 老版本 push 的 HA 兜底文件 | 新版本仍可读，但 App 内填写的 HA 配置优先 |
| `devices.bak.*.json` | 滚动备份 | 菜单恢复流程使用，最多保留 3 代 |

```mermaid
flowchart TB
    Main["界面与业务代码"] --> WriteProvider["Provider 写 config.json"]
    Hook["米家钩子进程"] --> ReadProvider["Provider 读 config.json"]
    WriteProvider --> FileConfig["本地 config.json"]
    RootDir["/data/local/tmp/mijia_devicesim/ 兜底目录"] --> ReadProvider
    Mirror["各进程本地镜像<br/>last-known-good"] --> ReadProvider
    Notify["Provider notifyChange"] --> Observer["内容观察者"]
    Observer --> ReadProvider
```

这张图展示的是整体读取路径：兜底目录最高，其次是从 Provider 读到的真实数据，最后才是各进程本地镜像。它描述的是系统级读取行为，并不绑定某一段具体实现，因此不作为源码级引用。

**本节来源**
- [ConfigChannel.java:16-37](file://app/src/main/java/com/mijia/devicesim/core/ConfigChannel.java#L16-L37)
- [ConfigChannel.java:180-257](file://app/src/main/java/com/mijia/devicesim/core/ConfigChannel.java#L180-L257)
- [ConfigProvider.java:25-47](file://app/src/main/java/com/mijia/devicesim/provider/ConfigProvider.java#L25-L47)
- [USAGE.md:123-167](file://docs/USAGE.md#L123-L167)

## 核心组件：配置、桥接与 Provider

`SimConfig` 是整份配置的 Java 模型。它同时承担三件事：保存稳定的 `version` / `schemaVersion`、把老版本缺失字段补齐到最新版本、以及把对象输出为稳定顺序的 JSON。HA 相关字段没有单独建表，而是作为同层开关、地址、令牌和轮询间隔随配置一起进出 Provider。

| 字段 | 类型 | 语义 | 默认值或处理方式 |
|---|---|---|---|
| `version` | `int` | 写入时固定输出 `CURRENT_VERSION`，供老逻辑识别结构 | 输出恒等于 `CURRENT_VERSION` |
| `schemaVersion` | `int` | 与人眼阅读友好的结构版本一致 | 迁移时同步设置到 `CURRENT_VERSION` |
| `haEnabled` | `boolean` | HA 双向同步总开关 | 迁移补齐时为 `false` |
| `haBaseUrl` | `String` | Home Assistant 地址 | 迁移补齐为空串 |
| `haToken` | `String` | 长期访问令牌 | 迁移补齐为空串，`toJson()` 会把空引用转为空串 |
| `haPollMs` | `long` | HA 状态轮询间隔 | 迁移补齐为 `1500L` |
| `probesEnabled` | `boolean` | 诊断探针总开关 | 新默认关闭 |
| `scanInjection` | `boolean` | 扫描页注入模拟项 | 新默认打开 |
| `updatedAt` | `long` | 上次保存时间戳 | 迁移补齐为 `0L` |
| `devices` | `List<SimDevice>` | 设备清单 | 解析后再逐个回填 `sort == 0` 的情况 |

HA 的网络调用收敛到 `HaHttp`，只负责拼 URL、设置超时、写入 Authorization，不关心配置来源。这样同一个请求模板就能被连接测试、定时轮询和面板下发共用。

```mermaid
classDiagram
    class SimConfig {
        +int version
        +int schemaVersion
        +boolean haEnabled
        +String haBaseUrl
        +String haToken
        +long haPollMs
        +boolean probesEnabled
        +boolean scanInjection
        +long updatedAt
        +List~SimDevice~ devices
        +toJson() JSONObject
        +fromJson(JSONObject) SimConfig
        +parse(String) SimConfig
        -migrate(JSONObject) int
    }

    class ConfigProvider {
        +query(uri, projection, selection, selectionArgs, sortOrder) Cursor
        +call(method, arg, extras) Bundle
        -reader(path) String
        -writer(path, payload) boolean
        -notify(path) void
    }

    class ConfigChannel {
        +notifyConfigChanged(Context) boolean
        +providerGet(Context, method, arg) String
        +providerPut(Context, method, arg, payload) boolean
        +rootFile(name) String
        +writeRootFile(name, payload) boolean
    }

    class HaHttp {
        +open(baseUrl, token, method, path, body) HttpURLConnection
        +close(HttpURLConnection) void
    }

    SimConfig --> ConfigProvider : "序列化后交给 Provider"
    ConfigProvider --> ConfigChannel : "通过通道读写 JSON"
    SimConfig --> HaHttp : "HA 桥接使用相同网络出口"
```

**图表来源**
- [SimConfig.java:15-197](file://app/src/main/java/com/mijia/devicesim/core/SimConfig.java#L15-L197)
- [SimConfig.java:201-281](file://app/src/main/java/com/mijia/devicesim/core/SimConfig.java#L201-L281)
- [ConfigProvider.java:48-74](file://app/src/main/java/com/mijia/devicesim/provider/ConfigProvider.java#L48-L74)
- [ConfigChannel.java:61-92](file://app/src/main/java/com/mijia/devicesim/core/ConfigChannel.java#L61-L92)
- [HaHttp.java:11-69](file://app/src/main/java/com/mijia/devicesim/core/HaHttp.java#L11-L69)

**本节来源**
- [SimConfig.java:15-112](file://app/src/main/java/com/mijia/devicesim/core/SimConfig.java#L15-L112)
- [SimConfig.java:149-197](file://app/src/main/java/com/mijia/devicesim/core/SimConfig.java#L149-L197)
- [HaHttp.java:11-69](file://app/src/main/java/com/mijia/devicesim/core/HaHttp.java#L11-L69)

## 备份与回滚机制

### 保存时的备份滚动规则

保存配置的核心目标是“每次写入前都留一条能退回去的历史”。其行为可以概括为：

1. 保存前先判断原 `config.json` 是否存在且可解析。
2. 若存在有效内容，把它重命名为 `devices.bak.1.json`。
3. 把已有编号 `1` 向前滚动成 `2`，`2` 滚动成 `3`。
4. 新增的 `.bak.3.json` 直接丢弃。
5. 完成滚动后，再写新的 `config.json`。

这意味着保留策略是“最多 3 代”：`.bak.3.json` → `.bak.2.json` → `.bak.1.json` → 新的 `config.json`。旧版的单文件备份 `devices.bak.json` 也仍会被识别，以兼容更早的配置导出方式。

这种滚动式备份比覆盖式备份更安全：任何一次错误保存都能退回上一版本；多次连续误操作也可以逐步后退。

### 相同内容不重复刷写

为避免磁盘 I/O 和 UI 抖动，比较逻辑会在真正要落盘之前做内容对比：如果待写的 `config.json` 与原备份已完全一致，就不执行重命名与改写。这个判断发生在持久化步骤，而不是仅在内存阶段。其好处是：

- 外部脚本反复导出同一份合法配置不会不断制造无效备份。
- 菜单「导出到剪贴板 → 再导回」这类重复动作不会改变文件时间。
- UI 不会因为无意义的变更产生多余刷新。

```mermaid
flowchart TD
    Start(["开始保存配置"]) --> Compare["对比待写内容与现有备份"]
    Compare --> Same{"内容是否完全一致?"}
    Same -->|是| ReturnNoop["跳过重命名与写盘<br/>减少 I/O 和 UI 抖动"]
    Same -->|否| RollBackup["把现有备份 1→2、2→3"]
    RollBackup --> DropThree["丢弃超过 3 代的 .bak.3.json"]
    DropThree --> WriteCurrent["写入新的 config.json"]
    WriteCurrent --> UpdateTimestamp["更新 updatedAt"]
    UpdateTimestamp --> NotifyOther["通知其他进程重新读取"]
    ReturnNoop --> End(["结束"])
    NotifyOther --> End
```

该流程图表达的是保存阶段的备份与写盘策略，属于通用容灾逻辑。

### 恢复到最近备份的流程

“恢复到最近备份”不是简单地把文件覆盖回去，它的重点在于**不破坏当前档**。大致流程如下：

1. 从 `devices.bak.1.json` 读取备份内容。
2. 先复制当前 `config.json`，生成一个新的 `.bak` 文件，使“这次恢复”也有退路。
3. 再把备份内容写入当前配置。
4. 清理或更新 UI 状态后，通过 Provider 广播让其他进程重新加载。

这一步的设计原则是：恢复动作本身也应该被视为一次“新的配置变更”，因此必须留备份，也必须触发重新加载。

### 恢复对关键字段的影响

| 配置项 | 恢复行为 |
|---|---|
| `schemaVersion` | 从被恢复的备份中读取；迁移层会按它对应的格式继续补齐，最终统一写成 `CURRENT_VERSION` |
| `updatedAt` | 由恢复流程重新计算；界面上显示的是「上次生效」时间 |
| `devices` | 完全替换为备份中的设备数组 |
| 其他顶层开关 | 跟随备份中的值 |
| HA 桥接 | 如果备份不含 `haEnabled`，迁移层会补成 `false`，HA 保持静默 |
| 未启用的进程 | 本次写入不会被自动通知，需要重新生效才能触达 |

这里有一个容易忽略的细节：回滚只是让当前进程拿到了旧配置，但如果米家侧已经缓存了最近一次成功读取的内容，它并不会立刻感知。因此恢复完成后必须显式触发 Provider 通知，或者让界面打开时触发一次变更广播，否则其他进程可能继续使用旧缓存。

```mermaid
sequenceDiagram
    participant User as "用户"
    participant Ui as "管理界面"
    participant Provider as "ConfigProvider"
    participant Files as "备份与 config.json"
    participant Hook as "米家钩子进程"
    participant Obs as "内容观察者"

    User->>Ui: 选择“恢复到最近备份”
    Ui->>Files: 读取 devices.bak.1.json
    Files-->>Ui: 备份 JSON
    Ui->>Files: 保存当前 config.json 为新 .bak
    Ui->>Provider: PUT 配置文件
    Provider->>Files: 写入新的 config.json
    Provider-->>Ui: 成功
    Ui->>Obs: 通知配置变更
    Obs->>Hook: 回调 ContentObserver
    Hook->>Provider: GET 配置
    Provider-->>Hook: 已回滚的版本
    Note over Hook: 必须重新读取才会看到回滚结果
```

**图表来源**
- [ConfigProvider.java:169-189](file://app/src/main/java/com/mijia/devicesim/provider/ConfigProvider.java#L169-L189)
- [ConfigChannel.java:96-109](file://app/src/main/java/com/mijia/devicesim/core/ConfigChannel.java#L96-L109)

**本节来源**
- [ConfigChannel.java:96-109](file://app/src/main/java/com/mijia/devicesim/core/ConfigChannel.java#L96-L109)
- [ConfigProvider.java:169-189](file://app/src/main/java/com/mijia/devicesim/provider/ConfigProvider.java#L169-L189)
- [USAGE.md:183-197](file://docs/USAGE.md#L183-L197)

## 配置格式迁移：SimConfig 版本策略

### CURRENT_VERSION、version 与 schemaVersion 的关系

`SimConfig.CURRENT_VERSION = 2` 表示“当前代码期望的结构版本”。它在两处体现：

| 字段 | 含义 | 写入方式 |
|---|---|---|
| `version` | 兼容性版本，供老逻辑识别 | `toJson()` 总是写出 `CURRENT_VERSION` |
| `schemaVersion` | 面向人阅读的清晰结构版本 | `fromJson` 迁移时与 `version` 保持一致 |

两者数值通常相等，区别在于语义：`version` 更偏向底层兼容标记，而 `schemaVersion` 更容易让人理解“这份配置是哪个结构”。迁移完成后，`fromJson` 会用 `CURRENT_VERSION` 覆盖它们；同时记录一个瞬态的 `migratedFrom` 字段，用于界面上提示「已从 vN 迁移」。这个标记不写回，因为写入的是最新结构。

需要注意：如果某个字段在新结构里有不同默认值，迁移必须在真正解析该字段之前执行。

### migrate 的执行边界

`migrate` 的职责被刻意限制为两件事：

1. **删除废弃键**：`DEPRECATED_KEYS` 中的 `tencentAccessToken`、`tencentEventsPath`、`voiceScreenEnabled` 只要存在就移除，防止老残留一路传到后续逻辑。
2. **补齐缺失字段**：只对“确实不存在”的键填充默认值。

关键约束是：**绝不覆盖用户已有值**。这意味着即使某个键的值不符合新版最佳实践，迁移层也不会擅自改掉它。用户数据永远比迁移规则权威。

| 旧配置缺少的键 | 补齐值 | 触发条件 |
|---|---|---|
| `haEnabled` | `false` | 版本小于 2 且缺少该键 |
| `haBaseUrl` | `""` | 版本小于 2 且缺少该键 |
| `haToken` | `""` | 版本小于 2 且缺少该键 |
| `haPollMs` | `1500L` | 版本小于 2 且缺少该键 |
| `updatedAt` | `0L` | 版本小于 2 且缺少该键 |
| `probesEnabled` | `false` | 只要缺少该键就补齐 |
| `scanInjection` | `true` | 只要缺少该键就补齐 |

注意 `probesEnabled` 与 `scanInjection` 不在 `from < 2` 分支中，因为它们在新版默认值与历史行为有明确差别，属于无条件补齐以保证 `Provider`、镜像、导出三份 JSON 形状一致的字段。

### fromJson 的整体解析过程

`fromJson` 的处理顺序很关键：

1. 新建临时配置对象。
2. 如果输入为 `null`，直接返回空配置。
3. 先调用 `migrate(JSONObject)`，原地补齐或删除字段，并得到旧的来源版本。
4. 用 `CURRENT_VERSION` 写入 `version` 与 `schemaVersion`。
5. 记录 `migratedFrom`。
6. 再解析 `devices`、各类开关、时间戳与 HA 字段。
7. 遍历设备列表，若某项 `d.sort == 0`，就用 `i + 1` 回填排序。

第 7 步的作用是修复老导入或缺少排序的设备：`0` 通常是“未指定”，而启用设备的排序要求从正整数开始。回填后，界面的拖拽顺序与 `devices` 索引能保持一致，也让按 sort 排序的结果更可预测。

```mermaid
flowchart TD
    Entry(["fromJson(JSON)"]) --> NullCheck{"JSON 是否为 null?"}
    NullCheck -->|是| ReturnEmpty["返回空配置"]
    NullCheck -->|否| Migrate["调用 migrate 原地补齐"]
    Migrate --> NewVersion["写入 version/schemaVersion=CURRENT_VERSION"]
    NewVersion --> RecordFrom["记录 migratedFrom"]
    RecordFrom --> Devices["解析 devices 数组"]
    Devices --> Flags["解析注入与探针等开关"]
    Flags --> HaFields["解析 HA 字段"]
    HaFields --> SortCheck{"d.sort 是否为 0?"}
    SortCheck -->|是| SetSort["sort = i + 1"]
    SortCheck -->|否| KeepSort["保留原有 sort"]
    SetSort --> Done(["返回迁移后的配置"])
    KeepSort --> Done
    ReturnEmpty --> Done
```

**图表来源**
- [SimConfig.java:149-197](file://app/src/main/java/com/mijia/devicesim/core/SimConfig.java#L149-L197)
- [SimConfig.java:201-261](file://app/src/main/java/com/mijia/devicesim/core/SimConfig.java#L201-L261)

### 解析失败的容错

`parse(String json)` 包装了完整的 JSON 解析过程，并且明确要求：**解析失败不能抛异常**。原因是 Hook 层拿到异常可能导致宿主进程崩溃。所以遇到非法 JSON、截断文件或无法反序列化的内容时，它只会记录日志并返回空配置，让上层继续以空清单运行。

这一行为与“备份回滚”的目标是一致的：即便某次备份损坏，也要保证应用还能进入一个相对安全的空状态，而不是一启动就崩溃。

### toJson 的稳定字段顺序

`toJson()` 按固定的声明顺序输出顶层键。这个约定很重要，原因有三：

1. `git diff` 或人工比对不会因 JSON 键顺序变化而产生大量噪音。
2. 相同配置在不同机器上导出时，JSON 结构可重复。
3. 新增字段只需追加到最后，不会导致旧工具对未知中间键解析失败。

此外，`haBaseUrl` 和 `haToken` 在写入时都会把 `null` 转成空串；而 `haSyncReq` 只有在大于 0 时才写入，避免正常保存时也多出零值。

**本节来源**
- [SimConfig.java:15-22](file://app/src/main/java/com/mijia/devicesim/core/SimConfig.java#L15-L22)
- [SimConfig.java:29-35](file://app/src/main/java/com/mijia/devicesim/core/SimConfig.java#L29-L35)
- [SimConfig.java:38-87](file://app/src/main/java/com/mijia/devicesim/core/SimConfig.java#L38-L87)
- [SimConfig.java:149-197](file://app/src/main/java/com/mijia/devicesim/core/SimConfig.java#L149-L197)
- [SimConfig.java:201-281](file://app/src/main/java/com/mijia/devicesim/core/SimConfig.java#L201-L281)

## 旧版 ha.json 兜底兼容

### 两个版本的 HA 配置形态

老版本通过 push 或 adb 向兜底目录写入独立的 `ha.json`，字段名更接近“一次性配置”的直觉。新版本则把 HA 连接信息收进 `config.json`，作为与设备清单同源的一层配置。

| 旧版 `ha.json` | 新版 `config.json` | 含义 |
|---|---|---|
| `enabled` | `haEnabled` | 是否启用 HA 桥接 |
| `baseUrl` | `haBaseUrl` | Home Assistant 地址 |
| `token` | `haToken` | 长期访问令牌 |
| `pollMs` | `haPollMs` | 状态轮询间隔 |

两者的语义基本一一对应，但文件名和键名完全不同。因此在升级到新版本时，如果只保留了 `ha.json` 而没有把 HA 配置搬到 `config.json`，那么 `haEnabled` 就会保持默认 `false`，HA 桥接也会保持静默。这就是很多用户遇到的“没报错但 HA 就是不来”的原因。

### 兜底的生效边界

文档明确指出，老版本 push 的 `ha.json` 在读取时仍然作为兜底支持，而一旦通过 App 内页面填写了 HA 地址和令牌，就一律以 App 配置为准。也就是说：

- 纯文件 push 环境能继续工作。
- App 内填值覆盖文件兜底。
- App 内点“清空”可以回到文件兜底模式。

这对升级路径非常关键：**推荐使用 App 内的 “HA 连接设置” 迁移配置，而不是手工修改 `ha.json`**，因为后者可能被新配置覆盖。

```mermaid
flowchart LR
    OldHa["旧版 ha.json"] --> Legacy["老版本兜底读取"]
    AppSet["App 内 HA 连接设置"] --> Current["config.json 中的 HA 字段"]
    Legacy --> Behavior{"当前配置是否已有 HA 字段?"}
    AppSet --> Behavior
    Behavior -->|否| UseLegacy["使用文件兜底 HA 配置"]
    Behavior -->|是| UseCurrent["使用 App 内 HA 配置"]
    UseLegacy --> Silent{"haEnabled 是否开启?"}
    UseCurrent --> Silent
    Silent -->|否| NoBridge["HA 桥接保持静默"]
    Silent -->|是| Bridge["进入状态轮询与实体映射流程"]
```

这个流程图说明的是新旧配置的决策关系，属于概念性对照；真正的映射只在版本升级文档和 App 使用说明中提示，代码层面表现为两套入口各自写入不同的配置源。

**图表来源**
- [ha.json.example:1-6](file://ha.json.example#L1-L6)
- [HA_BRIDGE.md:45-66](file://HA_BRIDGE.md#L45-L66)

### sim_devices_example.json 中的示例写法

仓库根目录提供的 `sim_devices_example.json` 是当前可用的导入样例，包含两台设备：一台 yeelink 灯和一台 xiaomi 插座。它同时演示了两类值得注意的语法。

**第一类：`props` 的 `siid:piid` 键**

每台设备都有 `props` 对象，键形如 `"2:1"`、`"2:2"`。它是小米 IoT 规范里的属性标识：冒号前是服务 `siid`，冒号后是属性 `piid`。界面上的属性编辑器正是写这段内容；HA 映射中的 `prop` 字段也必须写成相同的 `siid:piid` 形式。

| 属性示例 | 说明 |
|---|---|
| `"2:1": true` | 第一个服务的布尔开关 |
| `"2:2": 60` | 第二个服务的数值属性 |
| `"2:1": false` | 插座电源为关闭 |

**第二类：`extra.haMap` 是字符串化的 JSON**

HA 映射不直接嵌套 JSON 对象，而是写在 `extra.haMap` 中，值是一个 JSON 数组字符串。示例中第一条规则用 `"prop": "2:1"` 把灯的开关映射到一个 `light.living_room` 实体，第二条规则用 `"numService"` 与 `"numAttr"` 把亮度写成数值服务。

| 字段 | 作用 |
|---|---|
| `prop` | 必填；假设备的 `siid:piid` |
| `entity` | 必填；HA 实体 id |
| `attr` | 可选；从 HA attributes 取值，不填取 `state` |
| `on` / `off` | 可选；布尔服务的打开和关闭方法 |
| `numService` / `numAttr` | 可选；数值属性的写服务与参数名 |
| `enumMap` | 可选；枚举转换表 |

另一个重要点是：`haEntityId`、`haProp`、`haOn` 这类旧的单映射键仍能兼容读取，但新增配置应统一用 `haMap` 数组。`ha-map-example.json` 提供更干净的规则参考，可直接作为编辑起点。

```mermaid
erDiagram
  SIM_CONFIG {
    int version
    int schemaVersion
    bool haEnabled
    string haBaseUrl
    string haToken
    long haPollMs
  }
  DEVICE {
    string did
    string model
    string name
    string roomName
    string type
    bool enabled
    int sort
    object props
    object extra
  }
  HA_MAP {
    string prop
    string entity
    string attr
    string on
    string off
    string numService
    string numAttr
    string enumMap
  }
  SIM_CONFIG ||--o{ DEVICE : "devices 数组"
  DEVICE ||--o{ HA_MAP : "extra.haMap 字符串化数组"
```

**图表来源**
- [sim_devices_example.json:1-58](file://sim_devices_example.json#L1-L58)
- [ha-map-example.json:1-38](file://skill/mijia-sim-ha-bridge/assets/ha-map-example.json#L1-L38)

**本节来源**
- [ha.json.example:1-6](file://ha.json.example#L1-L6)
- [sim_devices_example.json:1-58](file://sim_devices_example.json#L1-L58)
- [ha-map-example.json:1-38](file://skill/mijia-sim-ha-bridge/assets/ha-map-example.json#L1-L38)
- [HA_BRIDGE.md:45-66](file://HA_BRIDGE.md#L45-L66)
- [HA_BRIDGE.md:76-118](file://HA_BRIDGE.md#L76-L118)
- [USAGE.md:169-181](file://docs/USAGE.md#L169-L181)

## 依赖关系分析

配置写入与回读之间存在明确的上下游关系。UI 不是数据源，Provider 也不是单纯的文件搬运工：`ConfigProvider` 负责白名单鉴权、载荷解码、写盘和通知；`ConfigChannel` 负责超时、兜底目录和镜像镜像；`SimConfig` 负责语义迁移；`HaHttp` 只负责 HTTP 细节。

```mermaid
graph TB
    UI["管理界面与菜单"] --> Channel["ConfigChannel"]
    Channel --> Provider["ConfigProvider"]
    Provider --> Disk["files/config.json"]
    Provider --> Mirror["进程本地镜像"]
    Root["/data/local/tmp/mijia_devicesim/"] --> Channel
    Hook["米家钩子"] --> Channel
    Hook --> Provider
    Provider --> Notify["notifyChange"]
    Notify --> Observer["ContentObserver"]
    Observer --> Hook
    SimConfig["SimConfig 迁移与序列化"] --> Provider
    HaHttp["HaHttp"] --> Bridge["HA 桥接"]
```

**图表来源**
- [ConfigChannel.java:61-92](file://app/src/main/java/com/mijia/devicesim/core/ConfigChannel.java#L61-L92)
- [ConfigProvider.java:48-74](file://app/src/main/java/com/mijia/devicesim/provider/ConfigProvider.java#L48-L74)
- [SimConfig.java:149-197](file://app/src/main/java/com/mijia/devicesim/core/SimConfig.java#L149-L197)
- [HaHttp.java:11-69](file://app/src/main/java/com/mijia/devicesim/core/HaHttp.java#L11-L69)

### 关键耦合点

| 耦合点 | 风险 | 缓解措施 |
|---|---|---|
| Provider 不可用 | 米家侧报 `Unknown authority` | 走 root 目录与本地镜像兜底，并记录超时标志 |
| JSON 解析失败 | 旧配置损坏导致崩溃 | `parse` 捕获异常并返回空配置 |
| 未通知其他进程 | 回滚后 HA 仍读旧缓存 | 写盘后调用 `notifyChange` |
| 备份覆盖当前档 | 恢复动作破坏现状 | 恢复前先保存当前档为新 `.bak` |
| 重复保存 | 频繁 I/O 与 UI 刷新 | 相同内容不重写 |
| 旧版 `ha.json` 被忽略 | 迁移后 HA 静默 | 升级后检查 `haEnabled`、`haBaseUrl`、`haToken`、`haPollMs` |

**本节来源**
- [ConfigChannel.java:61-139](file://app/src/main/java/com/mijia/devicesim/core/ConfigChannel.java#L61-L139)
- [ConfigProvider.java:77-118](file://app/src/main/java/com/mijia/devicesim/provider/ConfigProvider.java#L77-L118)
- [SimConfig.java:247-281](file://app/src/main/java/com/mijia/devicesim/core/SimConfig.java#L247-L281)

## 性能与容灾特性

这段逻辑有几个明显偏向性能和稳定性的取舍。

**1. 相同内容不写盘**  
这减少了文件系统元数据更新和 UI 刷新次数。对高频导出、自动化脚本或重复编辑同一份配置尤其明显。

**2. 最多 3 代备份**  
滚动到 `.bak.3.json` 就丢弃。这样做避免了随着使用天数无限增长备份体积；大多数情况下，“上一份可用配置 + 前两份近期快照”足以应对误操作或短时间退化。

**3. 迁移只做必要补齐**  
`migrate` 使用 `has` 判断后才写入，因此不存在的键才补齐，存在的键不动。这既保证了旧配置不被覆盖，也让 JSON 形状逐步统一，避免“同一份配置在不同地方有不同默认值”。

**4. 排序回填只改 0**  
只有 `d.sort == 0` 的设备才按索引回填 `i + 1`，已正确排序的项不受影响。这使恢复或导入后不会出现大量意外重排。

**5. 超时的 Provider 调用不阻塞主线程**  
`ConfigChannel` 把可能挂住的 Binder 调用放到守护线程池，并用有限超时等待。超时后只记日志并走兜底，不把异常向上抛给 Hook 层。这是避免 MIUI 自启动管控和进程冷启动拖住主线程的重要保障。

**6. 网络失败不影响真设备**  
`HaHttp` 和桥接层的网络异常都会被吞掉，HA 拉不到也不代表设备不存在。这与文档里“任何一个钩子失败都只降级、不影响真实设备”的总原则一致。

**本节来源**
- [ConfigChannel.java:61-139](file://app/src/main/java/com/mijia/devicesim/core/ConfigChannel.java#L61-L139)
- [SimConfig.java:233-281](file://app/src/main/java/com/mijia/devicesim/core/SimConfig.java#L233-L281)
- [HaHttp.java:11-69](file://app/src/main/java/com/mijia/devicesim/core/HaHttp.java#L11-L69)
- [USAGE.md:192-200](file://docs/USAGE.md#L192-L200)

## 故障排查清单

### 升级后的 Check List

| 检查项 | 建议检查位置 | 正常预期 |
|---|---|---|
| `schemaVersion` 是否与当前版本一致 | 导入后的配置文本或导出文件 | 解析成功后应为 `2` |
| `version` 是否写入 | 导出后的配置 | 应始终为 `CURRENT_VERSION` |
| `probesEnabled` 是否为 `false` | 「更多开关」或配置文本 | 新默认关闭，除非主动开启 |
| `scanInjection` 是否在需要时被保留为 `true` | 配置文本 | 老配置中没有该键时应补齐为 `true` |
| `haEnabled` 是否符合预期 | 「HA 连接设置」 | 不需要 HA 时应为 `false` |
| `haBaseUrl` 是否非空且格式正确 | 「HA 连接设置」 | 未使用时可为空串 |
| `haToken` 是否遗漏为空 | 「HA 连接设置」或配置文件 | 启用桥接时必须粘贴真实的长期令牌 |
| `haPollMs` 是否大于等于最小值 | 「HA 连接设置」 | 新默认 `1500`，最小 `500` |
| `devices` 排序是否合理 | 设备列表 | `sort == 0` 的设备应按索引回填为正数 |
| 回滚后 HA 是否立即出现 | 米家面板与 HA 实体状态 | 需重新读取；必要时重启米家 |
| 备份是否真的生成 | `devices.bak.1.json`、`.bak.2.json` | 至少保留最近一代 |

### 常见问题速查

| 现象 | 最可能的原因 | 处理思路 |
|---|---|---|
| 保存成功但首页无变化 | 首页列表缓存未刷新 | 下拉刷新或退出重进米家 |
| 回滚后 HA 仍不出现 | 未重新读取或仍走旧缓存 | 触发 Provider 通知，必要时重启米家 |
| 提示 Provider 不可达 | 模块未启用或被禁用 | 检查 LSPosed 作用域并重启 |
| 配置解析失败 | JSON 被截断或格式损坏 | 用最近的 `devices.bak.*` 恢复 |
| 升级后 HA 静默 | 还在读旧 `ha.json`，或未填令牌 | 把 HA 配置移到 `config.json` 并在 App 内保存 |
| 探针一直占用资源 | 误开了诊断探针 | 关闭 `probesEnabled` |
| 添加设备后很快消失 | 云同步覆盖了列表 | 确认云端隔离开关是否开启 |

**本节来源**
- [SimConfig.java:201-261](file://app/src/main/java/com/mijia/devicesim/core/SimConfig.java#L201-L261)
- [SimConfig.java:247-281](file://app/src/main/java/com/mijia/devicesim/core/SimConfig.java#L247-L281)
- [ConfigChannel.java:96-109](file://app/src/main/java/com/mijia/devicesim/core/ConfigChannel.java#L96-L109)
- [USAGE.md:169-197](file://docs/USAGE.md#L169-L197)

## 总结

这套机制围绕一个核心假设：**配置出错是常态，崩溃是不可接受的结果**。因此在实现上可以看到三条贯穿始终的防线：

1. **保存即备份。** 每次实际写盘前先把原文件纳入滚动备份，恢复当前档再写新值，并把「恢复」本身也视为一次带备份的操作。
2. **迁移只补缺、不改命。** `migrate` 只删已知废弃键、只为确实缺少的键填默认值；`parse` 把整个解析包在失败保护里，确保宿主进程不因损坏配置崩溃。
3. **兼容但不模糊。** 旧版 `ha.json` 仍可兜底，但新流程明确把 HA 配置归位到 `config.json`，并通过 `haEnabled`、`haBaseUrl`、`haToken`、`haPollMs` 四个字段提供可检查的统一入口。

对于使用者来说，最重要的动作只有三件：升级后检查 `schemaVersion`、确认 `probesEnabled` 保持关闭、验证 `haToken` 未被漏写成空串。其余行为由滚动备份、相同内容不写盘和 Provider 通知共同兜底。
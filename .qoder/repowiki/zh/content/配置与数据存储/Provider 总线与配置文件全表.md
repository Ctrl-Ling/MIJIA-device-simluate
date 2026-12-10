# Provider 总线与配置文件全表

<cite>
**本文档引用的文件**
- [ConfigProvider.java](file://app/src/main/java/com/mijia/devicesim/provider/ConfigProvider.java)
- [Consts.java](file://app/src/main/java/com/mijia/devicesim/core/Consts.java)
</cite>

## 目录

1. [总览：为什么需要这个 Provider](#总览为什么需要这个-provider)
2. [项目结构中的定位](#项目结构中的定位)
3. [配置文件与调用方法全表](#配置文件与调用方法全表)
4. [鉴权链路：callerTrusted()](#鉴权链路callattrustedt)
5. [call() 分发流程](#call-分发流程)
6. [JSON 载荷、--arg 与 Base64 自动解码](#json-载荷--arg-与-base64-自动解码)
7. [query()、getType() 与内部读写辅助函数](#querytype-与内部读写辅助函数)
8. [控制命令：control() 与 cmdack 轮询](#控制命令control-与-cmdack-轮询)
9. [描述接口：describe()](#描述接口describe)
10. [红外抓码与属性历史](#红外抓码与属性历史)
11. [文件大小上限与解析失败降级](#文件大小上限与解析失败降级)
12. [config.json 最小可用结构与关键字段](#configjson-最小可用结构与关键字段)
13. [常见问题与排查建议](#常见问题与排查建议)

## 总览：为什么需要这个 Provider

`com.mijia.devicesim.provider.ConfigProvider` 是模块数据的**唯一落地点**。它把一个普通的 Android `ContentProvider` 改造成了「进程间配置总线」：所有设备清单、运行状态、Hook 报告、语音命令、控制回执、型号 spec、属性历史等数据，最终都写进模块私有 `files/` 目录下的 UTF-8 JSON 文件；其他进程通过 `call(method, arg, extras)` 访问，无需 root、不需要重编 APK。

关键设计点：

- `onCreate()` 只返回 `true`，不创建任何数据库或表结构。
- 数据类型不是 SQL，而是以字符串路径区分的 JSON 文件。
- 写入后统一调用 `notify(path)`，触发 ContentObserver 的 `onChange()`，米家进程立刻重载，不必杀进程。
- 所有调用先过 `callerTrusted()` 白名单校验，未授权时返回 `ok=false` 且**不抛异常**，避免跨进程方因异常而中断主逻辑。

```mermaid
graph TB
    subgraph "模块进程"
        CP["ConfigProvider<br/>唯一数据落地点"]
        FS["私有 files/<br/>UTF-8 JSON 文件"]
    end

    subgraph "米家进程 com.xiaomi.smarthome"
        HOOK["Hook 层<br/>上报房间/真实设备/历史"]
        EXEC["CmdExecutor<br/>读取 cmd.json 并执行"]
    end

    subgraph "小爱进程"
        VOICE["小爱语音命中<br/>voicecmd / delaytasks"]
    end

    subgraph "系统 / 外部"
        SHELL["adb shell / Root Shell"]
        UI["模块管理界面"]
        IR["万能遥控进程"]
    end

    SHELL --> CP
    UI --> CP
    HOOK --> CP
    EXEC --> CP
    VOICE --> CP
    IR --> CP
    CP --> FS
```

**图表来源**
- [ConfigProvider.java:1-40](file://app/src/main/java/com/mijia/devicesim/provider/ConfigProvider.java#L1-L40)
- [ConfigProvider.java:40-105](file://app/src/main/java/com/mijia/devicesim/provider/ConfigProvider.java#L40-L105)

**本节来源**
- [ConfigProvider.java:1-105](file://app/src/main/java/com/mijia/devicesim/provider/ConfigProvider.java#L1-L105)

## 项目结构中的定位

`ConfigProvider` 位于 `com.mijia.devicesim.provider` 包中，依赖常量集中在 `core.Consts`。这种划分让 `Consts` 保持纯字符串和纯函数，可被米家进程直接加载而不引入 Android 组件，同时 Provider 作为唯一数据入口，屏蔽了具体文件路径与 URI 映射的细节。

```mermaid
classDiagram
    class ConfigProvider {
        +onCreate() boolean
        +getType(Uri) String
        +query(Uri, projection, selection, selectionArgs, sortOrder) Cursor
        +call(String method, String arg, Bundle extras) Bundle
        -callerTrusted(String method) boolean
        -read(String rel) String
        -write(String rel, String payload) boolean
        -readSpec(String model) String
        -writeSpec(String model, String payload) boolean
        -deleteSpec(String model) boolean
        -listSpecModels() List~String~
        -specManifest() String
        -control(String payload) JSONObject
        -describe(String raw) JSONObject
        -waitAck(JSONObject q) JSONObject
        -appendHistory(String did, String payload) boolean
        -appendIrCapture(String payload) boolean
        -trimHistoryToBudget(JSONObject root) void
        -maybeLaunchHome() void
        -autoLaunchHome() boolean
        -notify(String path) void
    }

    class Consts {
        +PROVIDER_AUTHORITY
        +PROVIDER_BASE
        +PATH_CONFIG
        +PATH_STATE
        +PATH_SPEC
        +PATH_CMD
        +PATH_CMDACK
        +PATH_REPORT
        +PATH_CALLLOG
        +PATH_ROOMS
        +PATH_HOMES
        +PATH_REALDEVS
        +PATH_VOICECMD
        +PATH_DELAYTASKS
        +PATH_REMOVED
        +PATH_HISTORY
        +PATH_IRCAP
        +CALL_PING
        +CALL_CONTROL
        +CALL_DESCRIBE
    }

    ConfigProvider --> Consts : "引用 URI 路径与 call 方法名"
```

**图表来源**
- [ConfigProvider.java:34-105](file://app/src/main/java/com/mijia/devicesim/provider/ConfigProvider.java#L34-L105)
- [Consts.java:60-120](file://app/src/main/java/com/mijia/devicesim/core/Consts.java#L60-L120)
- [Consts.java:150-235](file://app/src/main/java/com/mijia/devicesim/core/Consts.java#L150-L235)

**本节来源**
- [Consts.java:60-120](file://app/src/main/java/com/mijia/devicesim/core/Consts.java#L60-L120)
- [Consts.java:150-235](file://app/src/main/java/com/mijia/devicesim/core/Consts.java#L150-L235)

## 配置文件与调用方法全表

下表按「文件 → 用途 → 主要写入方 → 主要读取方 → Provider 方法」列出全部持久化数据。所有文件均为 UTF-8 JSON，落在模块私有 `files/` 目录；specs 下按 `<model>.json` 命名。

| 文件 | 用途 | 主要写入方 | 主要读取方 | Provider 读取 | Provider 写入 |
|---|---|---|---|---|---|
| `config.json` | 设备清单与全局开关，模拟设备的唯一数据源 | 模块管理界面、脚本、Hook | Hook、界面、Describe、Control | `getConfig` | `putConfig` |
| `state.json` | 每台假设备的当前 siid:piid 取值 | Hook 层同步、状态桥 | 界面、回放 | `getState` | `putState` |
| `report.json` | Hook 层挂载命中报告 | Hook 层 | 模块界面 | `getReport` | `putReport` |
| `calllog.json` | 最近 get/set/action 调用记录 | Hook 层 | 模块界面 | `getCallLog` | `putCallLog` |
| `rooms.json` | 米家真实房间清单 | 米家进程 | 模块界面（房间选择器） | `getRooms` | `putRooms` |
| `homes.json` | 家庭+房间分组数据 | 米家进程 | 模块界面 | `getHomes` | `putHomes` |
| `realdevs.json` | 已配真设备 did/model/name | 米家进程 | 模块界面（真设备转发选择） | `getRealDevs` | `putRealDevs` |
| `voice.json` | 语音口令表 | 模块侧生成、用户编辑 | 超级小爱进程 | `getVoice` | `putVoice` |
| `voicecmd.json` | 小爱命中口令后的本地转发命令 | 小爱进程 | 米家进程 | `getVoiceCmd` | `putVoiceCmd` |
| `cmd.json` | v457 shell 控制命令 | 模块侧 ControlReceiver / CallLog 脚本 | CmdExecutor | `getCmd` | `putCmd` |
| `cmdack.json` | v457 控制回执 | 米家进程 CmdExecutor | 模块界面 / adb 脚本 | `getCmdAck` | `putCmdAck` |
| `delaytasks.json` | v407 小爱语音延时任务队列 | 小爱进程 | 米家进程到点执行 | `getDelayTasks` | `putDelayTasks` |
| `removed.json` | 米家侧删除/解绑的模拟设备墓碑 | 米家进程 | 模块界面清理 | `getRemoved` | `putRemoved` |
| `history.json` | 属性时序采样，按 did 分组 | 米家进程 SDS 本地版 | 界面回放 | `getHistory` | `appendHistory` |
| `ircap.json` | v469 万能遥控按键波形列表 | 万能遥控进程 | 模块界面 | `getIrCapture` | `putIrCapture` |

**本节来源**
- [ConfigProvider.java:14-40](file://app/src/main/java/com/mijia/devicesim/provider/ConfigProvider.java#L14-L40)
- [ConfigProvider.java:41-57](file://app/src/main/java/com/mijia/devicesim/provider/ConfigProvider.java#L41-L57)
- [Consts.java:80-120](file://app/src/main/java/com/mijia/devicesim/core/Consts.java#L80-L120)

### URI 与文件的路径映射

Provider 内部用 `Uri.getPath()` 区分普通 JSON 文件和 specs 文件。`query()` 的 `fileForSpecOrPlain()` 完成以下映射：`/config`、`/state`、`/report`、`/calllog`、`/rooms`、`/homes`、`/realdevs`、`/voicecmd`、`/delaytasks`、`/cmd`、`/cmdack`、`/ircap` 对应各自文件名；`/voice` 对应 `voice.json`；`/spec/<model>` 落到 `specs/<model>.json`；其余默认回到 `config.json`。

```mermaid
flowchart TD
    Start(["进入 query(uri)"]) --> GetPath["取出 uri.getPath()"]
    GetPath --> Trusted{"callerTrusted(query)<br/>通过?"}
    Trusted -->|"否"| EmptyCursor["返回空 MatrixCursor"]
    Trusted -->|"是"| CheckSpec{"path == /spec ?"}
    CheckSpec -->|"是"| ListModels["遍历 specs/<model>.json<br/>构造 {path,payload} 行"]
    CheckSpec -->|"否"| MapFile["fileForSpecOrPlain(path, uri)"]
    MapFile --> ReadFile["read(file)"]
    ReadFile --> OneRow["返回一行 {path, payload}"]
    ListModels --> End(["结束"])
    OneRow --> End
    EmptyCursor --> End
```

**图表来源**
- [ConfigProvider.java:106-133](file://app/src/main/java/com/mijia/devicesim/provider/ConfigProvider.java#L106-L133)
- [ConfigProvider.java:303-340](file://app/src/main/java/com/mijia/devicesim/provider/ConfigProvider.java#L303-L340)

**本节来源**
- [ConfigProvider.java:106-133](file://app/src/main/java/com/mijia/devicesim/provider/ConfigProvider.java#L106-L133)
- [ConfigProvider.java:303-340](file://app/src/main/java/com/mijia/devicesim/provider/ConfigProvider.java#L303-L340)

## 鉴权链路：callerTrusted()

`callerTrusted(method)` 是横切所有 `insert/delete/update/call/query` 的第一道闸门。其判断顺序为：

1. 读取 `Binder.getCallingUid()`。
2. **同进程放行**：`uid == Process.myUid()` 直接返回 `true`。这是模块自己的 Activity、广播与 Hook 共享数据的基础。
3. **MIUI system uid 放行**：`uid == 1000` 直接返回 `true`。代码注释说明 MIUI 的系统应用可能跑在 system uid 而非独立 uid，放行是为了避免误断已验证的语音链路，且系统级应用本身已是高信任等级。
4. **包名白名单比对**：通过 `getContext().getPackageManager().getPackagesForUid(uid)` 拿到该 uid 对应的全部包名，再逐个与 `TRUSTED_PACKAGES` 比较。
5. 未命中则打一条告警日志并返回 `false`。
6. 整个方法包裹 `try/catch(Throwable)`，任一步出错都视为拒绝，而不是把错误向上抛出。

`call()` 在未信任时立即构造响应体 `EXTRA_OK = false`，**不继续处理 method 分支**，因此不会执行 `notify()`，也不会暴露未授权数据。读取方拿到 `ok=false` 或 `payload=null` 后应走 adb/root 兜底，而不是依赖此返回值驱动主流程。

`TRUSTED_PACKAGES` 包含：

- 模块自身 `com.mijia.devicesim`
- 米家 `com.xiaomi.smarthome`
- 超级小爱与代理 `com.miui.voiceassist`、`com.miui.voiceassistProxy`
- 小爱备用进程 `com.xiaomi.voiceassistant`
- 小爱语音备用进程 `com.xiaomi.mibrain.speech`
- 万能遥控包 `Consts.IR_REMOTE_PACKAGE`
- adb shell `com.android.shell`

注意：虽然 `android.Manifest.permission.BIND_CONTENT_PROVIDER` 能限制声明式绑定，但本模块把 Provider 设为 `exported="true"` 以便米家/小爱在各进程内跨进程调用，因此白名单才是真正有效的权限边界。

```mermaid
flowchart TD
    Entry(["call(...) 或 query(...)"]) --> GetUid["Binder.getCallingUid()"]
    GetUid --> SameProc{"是同进程?"}
    SameProc -->|"是"| Trust["放行"]
    SameProc -->|"否"| IsSystem{"uid == 1000?"}
    IsSystem -->|"是"| Trust
    IsSystem -->|"否"| Pkgs["getPackagesForUid(uid)"]
    Pkgs --> Match{"任一包名命中 TRUSTED_PACKAGES?"}
    Match -->|"是"| Trust
    Match -->|"否"| Deny["记录警告日志<br/>返回 false"]
    Trust --> Proceed["继续处理请求"]
    Deny --> NoPayload["call 中放入 EXTRA_OK=false<br/>并直接返回"]
```

**图表来源**
- [ConfigProvider.java:58-89](file://app/src/main/java/com/mijia/devicesim/provider/ConfigProvider.java#L58-L89)
- [ConfigProvider.java:135-141](file://app/src/main/java/com/mijia/devicesim/provider/ConfigProvider.java#L135-L141)

**本节来源**
- [ConfigProvider.java:58-89](file://app/src/main/java/com/mijia/devicesim/provider/ConfigProvider.java#L58-L89)
- [ConfigProvider.java:135-141](file://app/src/main/java/com/mijia/devicesim/provider/ConfigProvider.java#L135-L141)

## call() 分发流程

`call()` 的输入是 `(method, arg, extras)`，输出始终是 `Bundle`，字段约定：

- `ConfigChannel.EXTRA_OK`：布尔值。写入类方法表示是否成功；未知方法、解析失败、异常、未授权时一般为 `false`。
- `ConfigChannel.EXTRA_PAYLOAD`：字符串载荷。GET 系列返回 JSON 文本；`control` 与 `describe` 返回 JSON 字符串；`listSpec` 返回 manifest 字符串。

分发表的关键语义如下：

| 方法 | 参数位置 | 核心行为 | 通知 URI |
|---|---|---|---|
| `ping` | 无 | 返回 `"1"`，常用于健康探测 | 无 |
| `getConfig` | 无 | 读 `config.json` | 无 |
| `putConfig` | `EXTRA_PAYLOAD` | 写入 `config.json` | `PATH_CONFIG` |
| `getState` | 无 | 读 `state.json` | 无 |
| `putState` | `EXTRA_PAYLOAD` | 写入 `state.json` | `PATH_STATE` |
| `getSpec` | `arg` | 按型号读 `specs/<model>.json` | 无 |
| `putSpec` | `EXTRA_PAYLOAD` | 写入指定型号 spec | `PATH_SPEC` |
| `listSpec` | 无 | 返回 `{model,bytes}` 清单 | 无 |
| `deleteSpec` | `arg` | 删除 `specs/<model>.json` | `PATH_SPEC` |
| `getReport` | 无 | 读 `report.json` | 无 |
| `putReport` | `EXTRA_PAYLOAD` | 写入 `report.json` | `PATH_REPORT` |
| `getCallLog` | 无 | 读 `calllog.json` | 无 |
| `putCallLog` | `EXTRA_PAYLOAD` | 写入 `calllog.json` | `PATH_CALLLOG` |
| `getRooms` | 无 | 读 `rooms.json` | 无 |
| `putRooms` | `EXTRA_PAYLOAD` | 写入 `rooms.json` | `PATH_ROOMS` |
| `getHomes` | 无 | 读 `homes.json` | 无 |
| `putHomes` | `EXTRA_PAYLOAD` | 写入 `homes.json` | `PATH_HOMES` |
| `getRealDevs` | 无 | 读 `realdevs.json` | 无 |
| `putRealDevs` | `EXTRA_PAYLOAD` | 写入 `realdevs.json` | `PATH_REALDEVS` |
| `getVoice` | 无 | 读 `voice.json` | 无 |
| `putVoice` | `EXTRA_PAYLOAD` | 写入 `voice.json` | `"/voice"` |
| `getVoiceCmd` | 无 | 读 `voicecmd.json` | 无 |
| `putVoiceCmd` | `EXTRA_PAYLOAD` | 写入 `voicecmd.json` | `PATH_VOICECMD` |
| `getDelayTasks` | 无 | 读 `delaytasks.json` | 无 |
| `putDelayTasks` | `EXTRA_PAYLOAD` | 写入 `delaytasks.json` | `PATH_DELAYTASKS` |
| `getRemoved` | 无 | 读 `removed.json` | 无 |
| `putRemoved` | `EXTRA_PAYLOAD` | 写入 `removed.json` | `PATH_REMOVED` |
| `getHistory` | `arg`=did | 按 did 过滤 history | 无 |
| `appendHistory` | `EXTRA_PAYLOAD` | 追加并裁剪 history | `PATH_HISTORY` |
| `control` | `EXTRA_PAYLOAD` | 校验 + 补 seq + 写 cmd.json | `PATH_CMD` |
| `describe` | `arg`，为空则回退到 payload | 按 did/model 派生 props/actions | 无 |
| `getCmd` | 无 | 读 `cmd.json` | 无 |
| `putCmd` | `EXTRA_PAYLOAD` | 写入 `cmd.json` | `PATH_CMD` |
| `getCmdAck` | 无 | 读 `cmdack.json` | 无 |
| `putCmdAck` | `EXTRA_PAYLOAD` | 写入 `cmdack.json` | `PATH_CMDACK` |
| `getIrCapture` | 无 | 读 `ircap.json` | 无 |
| `putIrCapture` | `EXTRA_PAYLOAD` | 追加并去重波形 | `PATH_IRCAP` |
| `clearIrCapture` | 无 | 覆写为 `[]` | `PATH_IRCAP` |

`Control.insert/delete/update` 均抛出 `UnsupportedOperationException("use call()")`，强制调用方使用统一的 call 通道。

```mermaid
sequenceDiagram
    participant Caller as "调用进程"
    participant Provider as "ConfigProvider.call()"
    participant Auth as "callerTrusted()"
    participant Files as "私有 files 目录"
    participant Notify as "notifyChange()"

    Caller->>Provider: call(method, arg, extras)
    Provider->>Auth: 校验 callingUid
    alt 未通过白名单
        Auth-->>Provider: false
        Provider-->>Caller: Bundle(EXTRA_OK=false)
    else 通过
        Auth-->>Provider: true
        Provider->>Provider: 解析 --extra/arg/Base64
        Provider->>Files: read/write
        alt 是写入操作
            Provider->>Notify: notify(Consts.PATH_*)
        end
        Provider-->>Caller: Bundle(EXTRA_OK, EXTRA_PAYLOAD)
    end
```

**图表来源**
- [ConfigProvider.java:135-200](file://app/src/main/java/com/mijia/devicesim/provider/ConfigProvider.java#L135-L200)
- [ConfigProvider.java:200-300](file://app/src/main/java/com/mijia/devicesim/provider/ConfigProvider.java#L200-L300)

**本节来源**
- [ConfigProvider.java:135-300](file://app/src/main/java/com/mijia/devicesim/provider/ConfigProvider.java#L135-L300)

## JSON 载荷、--arg 与 Base64 自动解码

Android 的 `content` 命令通过 `:` 切割 `--extra key:value`，而控制 JSON 里常见 `siid:piid` 这类冒号，导致正常载荷无法传入。为此 `call()` 对“整段 JSON 就是载荷”的方法做特殊处理：

- `isJsonArgMethod(method)` 判定列表：`putConfig`、`putState`、`putCmd`、`putCmdAck`、`control`、`putIrCapture`。
- 这些方法优先使用 `EXTRA_PAYLOAD`；如果为 `null`，改用 `arg`。
- 当 `arg` 不以 `{` 开头时，尝试按 **Base64** 解码后再交给后续校验。解码失败不会抛错，而是保留原串由上层 JSON 解析器报错。

这使脚本可以这样传参：先把完整 JSON 做 Base64，再放 `--arg`；或者直接把 JSON 放在 `--extra payload` 中。对于非 JSON 载荷方法，仍走原来的 `:` 切分规则。

`call()` 外层还有一个 `try/catch(Throwable)`，任何分支异常都会记录错误日志并把 `EXTRA_OK` 置为 `false`，保证调用方不会因为异常崩溃。

**本节来源**
- [ConfigProvider.java:135-165](file://app/src/main/java/com/mijia/devicesim/provider/ConfigProvider.java#L135-L165)
- [ConfigProvider.java:165-300](file://app/src/main/java/com/mijia/devicesim/provider/ConfigProvider.java#L165-L300)

## query()、getType() 与内部读写辅助函数

### getType()

`getType(Uri)` 固定返回 `application/json`。这意味着外部以 ContentProvider 方式查询的客户端会把它当作纯文本/JSON 内容，而不是数据库行集。

### query() 的两条路径

- `/spec`：调用 `listSpecModels()`，逐行返回 `{path, payload}`，其中 `payload` 为 `null`，`path` 为模型名。调用方需自行拼接 `content://authority/spec/<model>` 取正文。
- 其他路径：`fileForSpecOrPlain()` 映射到文件名后调用 `read()`，返回单行 `{path, payload}`。

### read(rel)

- 通过 `root()` 得到 `Context.getFilesDir()`。
- 文件不存在直接返回 `null`。
- 使用 `FileInputStream` + 16KB 缓冲读到内存，再以 `UTF-8` 解码。
- 若结果为空白字符串则返回 `null`；异常时记录错误并返回 `null`。

### write(rel, payload)

- `payload` 为 `null` 返回 `false`。
- 字节长度超过 `MAX_BYTES` 返回 `false`，不截断。
- 父目录不存在时会尝试 `mkdirs()`。
- 先写到 `<name>.tmp`，再 `renameTo()` 目标文件；若 rename 失败则尝试删除目标后再次 rename。
- 采用 `.tmp + rename` 的目的是避免米家进程在 `read()` 中段读到半截 JSON。

### readSpec/describe/control 相关辅助

- `readSpec(model)` 通过 `specFile(model)` 定位 `specs/<安全名称>.json` 再委托给 `read()`。
- `writeSpec(model, payload)` 同理。
- `deleteSpec(model)` 判断文件是否存在并删除。
- `listSpecModels()` 仅枚举 `DIR_SPECS` 下以 `.json` 结尾的文件，去掉后缀得到模型名。
- `specManifest()` 遍历 spec 文件，从**文件名**导出 `{model, bytes}` 清单，并做反斜杠与引号的转义，避免 JSON 注入。

```mermaid
flowchart LR
    Model["模型名"] --> Safe["ConfigChannel.safeFileName(model)"]
    Safe --> Spec["specs/&lt;safe&gt;.json"]
    Spec --> Read["read(specFile)"]
    Model --> Delete["specs/&lt;safe&gt;.json 是否存在"]
    Delete -->|"是"| Remove["f.delete()"]
    Delete -->|"否"| Exists["已不存在，返回 true"]
```

**图表来源**
- [ConfigProvider.java:303-340](file://app/src/main/java/com/mijia/devicesim/provider/ConfigProvider.java#L303-L340)
- [ConfigProvider.java:880-940](file://app/src/main/java/com/mijia/devicesim/provider/ConfigProvider.java#L880-L940)

**本节来源**
- [ConfigProvider.java:106-133](file://app/src/main/java/com/mijia/devicesim/provider/ConfigProvider.java#L106-L133)
- [ConfigProvider.java:303-340](file://app/src/main/java/com/mijia/devicesim/provider/ConfigProvider.java#L303-L340)
- [ConfigProvider.java:860-940](file://app/src/main/java/com/mijia/devicesim/provider/ConfigProvider.java#L860-L940)

## 控制命令：control() 与 cmdack 轮询

`control(payload)` 是 m457 的统一控制收单入口。它只做**校验、补序号、落盘与通知**，真正下发命令的工作留在米家进程的 `CmdExecutor`。这样做的原因是：模拟设备写状态、真设备调用宿主 API 都需要宿主上下文，放在 Provider 线程或外部进程不安全，容易漏掉卡片更新、HA 同步与历史副作用。

参数语义：

| 字段 | 默认值 | 含义 |
|---|---|---|
| `did` | 必填 | 设备标识 |
| `op` | `set` | `set`、`call`、`toggle`、`reset`、`wait` |
| `key` | 空 | `siid:piid` 或 `siid:aiid`；`reset` 可不传 |
| `mode` | `local` | `local`、`forward`、`both` |
| `seq` | 自动生成 | 单调递增序列号 |
| `timeout` | `wait` 专用 | 等待回执超时毫秒数，默认 3000，范围 200–30000 |

校验顺序为：空负载 → JSON 合法性 → `did` 是否为空 → `op` 是否在允许集合中 → `key` 是否匹配 `\d+:\d+` → `mode` 是否合法。之后补充 `seq` 与 `mode`，写入 `cmd.json` 并通知米家进程。若 `autoLaunchHome` 已打开，还会异步探测米家进程是否存活；仅在确实已退出时才拉起，避免 `am start` 打断用户前台操作。

`waitAck(q)` 实现 `op=wait` 的语义：阻塞 Provider 的 binder 线程，循环读取 `cmdack.json` 直到出现与目标 `seq` 完全相等的回执或超时。注意这里是**严格相等**比较，因为 `cmdack.json` 通常只保留最后一条回执，用 `>=` 会把更大 `seq` 的命令回执误判成当前命令的结果。

`nextCmdSeq()` 基于 `System.currentTimeMillis()` 与原子计数器，保证同毫秒内的连发也不重复。

```mermaid
flowchart TD
    CStart(["control(payload)"]) --> Empty{"payload 为空?"}
    Empty -->|"是"| Err1["bad-json / empty"]
    Empty -->|"否"| Parse["new JSONObject"]
    Parse --> OkJson{"JSON 合法?"}
    OkJson -->|"否"| Err1
    OkJson -->|"是"| DidCheck{"did 为空?"}
    DidCheck -->|"是"| ErrDid["no-did"]
    DidCheck -->|"否"| OpCheck{"op 合法?"}
    OpCheck -->|"否"| ErrOp["bad-op"]
    OpCheck -->|"是"| KeyCheck{"非 reset 且 key != \\d+:\\d+"}
    KeyCheck -->|"是"| ErrKey["bad-key"]
    KeyCheck -->|"否"| ModeCheck{"mode 合法?"}
    ModeCheck -->|"否"| ErrMode["bad-mode"]
    ModeCheck -->|"是"| Seq["生成或继承 seq"]
    Seq --> WriteCmd["write(cmd.json)"]
    WriteCmd --> Notify["notify(PATH_CMD)"]
    Notify --> Launch{"autoLaunchHome?"}
    Launch -->|"是"| Probe["异步 probe 米家进程"]
    Launch -->|"否"| Done(["accepted, seq"])
    Probe --> Done
```

**图表来源**
- [ConfigProvider.java:341-400](file://app/src/main/java/com/mijia/devicesim/provider/ConfigProvider.java#L341-L400)
- [ConfigProvider.java:400-460](file://app/src/main/java/com/mijia/devicesim/provider/ConfigProvider.java#L400-L460)
- [ConfigProvider.java:460-530](file://app/src/main/java/com/mijia/devicesim/provider/ConfigProvider.java#L460-L530)

**本节来源**
- [ConfigProvider.java:341-460](file://app/src/main/java/com/mijia/devicesim/provider/ConfigProvider.java#L341-L460)

## 描述接口：describe()

`describe(raw)` 用于根据 did 或 model 生成“脚本可直接用”的属性与动作清单，适合配合 `getSpec` 与 `control` 做自动化。

入口解析策略依次尝试：

1. 首字符是 `{` → 当作 JSON，取 `did` 或 `model`。
2. 纯数字串 → 当作 did。
3. 非空非数字串 → 当作 model。

did→model 的反查顺序是：先在 `config.json` 的 `devices` 数组中查找，找到后标记 `source=sim`；否则在 `realdevs.json` 数组中查找，找到后标记 `source=real`。两者都没命中则返回 `{error:"unknown-device"}`。

找到 model 后加载 `specs/<model>.json`。没有 spec 时返回 `{spec:false, hint:"..."}`，`describe` 的 OK 状态也按 `!r.has("error") || error=="no-spec"` 计算，使下游脚本可以区分“没有规格书”和“真正的错误”。

规范解析阶段遍历 `services`，把每个 service 的 properties 与 actions 展开为扁平列表：

- property 的键为 `siid:piid`，字段含 `type`、`name`、可选 `comment`、`format`、`access`、`range`、`values`。
- action 的键为 `siid:aiid`，字段含 `type`、`name`，以及可选 `in` 入参列表。
- access 被压缩为 `r`、`w`、`n` 组成的短串。

全部处理包裹在 try/catch 中，异常时统一转为 `{accepted:false, error:"exception"}`。

```mermaid
flowchart TD
    DEntry(["describe(raw)"]) --> ParseRaw["解析 did / model"]
    ParseRaw --> SimCheck{"did 有效?"}
    SimCheck -->|"否"| Unknown1["unknown-device"]
    SimCheck -->|"是"| LoadSim["从 config devices 取 model"]
    LoadSim --> RealCheck{"仍未找到?"}
    RealCheck -->|"是"| LoadReal["从 realdevs.json 取 model"]
    RealCheck -->|"否"| LoadSpec["readSpec(model)"]
    LoadReal --> LoadSpec
    LoadSpec --> SpecOk{"有 spec?"}
    SpecOk -->|"否"| NoSpec["spec=false + hint"]
    SpecOk -->|"是"| Expand["展开 services → props + actions"]
    Expand --> Return(["OK + props + actions"])
```

**图表来源**
- [ConfigProvider.java:530-650](file://app/src/main/java/com/mijia/devicesim/provider/ConfigProvider.java#L530-L650)
- [ConfigProvider.java:650-750](file://app/src/main/java/com/mijia/devicesim/provider/ConfigProvider.java#L650-L750)

**本节来源**
- [ConfigProvider.java:530-750](file://app/src/main/java/com/mijia/devicesim/provider/ConfigProvider.java#L530-L750)

## 红外抓码与属性历史

### 红外抓码 appendIrCapture()

payload 应为 `{freq, pattern, t, src}`，其中 `pattern` 是数值数组。校验通过后：

- 读取现有 `ircap.json`，非法旧内容会被静默替换为空列表。
- 若最后一条与本次 `freq`、`pattern` 相同且时间差小于 `IRCAP_DEDUPE_MS`，则视为连发，不新增条目，只更新时间戳。
- 新条目追加到最后，超出 `IRCAP_MAX = 40` 时从队首淘汰。
- 使用 `IRCAP_LOCK` 加锁，避免并发写入破坏 JSON。

这一层的职责只是“原样抄波形”，波形本身的开机、温度、音量等业务语义由万能遥控端定义。

### 属性历史 appendHistory()

`appendHistory(did, payload)` 接收 JSON 数组，元素形如 `{"t":毫秒, "k":"siid:piid", "v":值}`。处理顺序为：

1. 解析 payload，非法时返回 `false`。
2. 加 `HISTORY_LOCK`，按 did 归组。
3. 新增采样点后整体做 185 天时间裁剪。
4. 再做每设备最多 1000 条裁剪。
5. 调用 `trimHistoryToBudget(root())` 把总大小压回预算。
6. 用 `write()` 原子落盘。

`readHistoryFor(did)` 支持 do=空时返回整份历史；did 非空时按 did 取子数组，解析失败返回 `null` 并打警告日志。`trimHistoryToBudget()` 会把所有设备的所有采样点摊平，按 `t` 升序排序，从最旧开始删到总量低于 `HISTORY_BUDGET_BYTES`；随后清空不再有任何条目的 did 桶。预算值是 `MAX_BYTES - 64KB`，预留空间供 `write()` 的临时文件开销。

```mermaid
flowchart TD
    HStart(["appendHistory(did, payload)"]) --> JsonOk{"payload 是数组?"}
    JsonOk -->|"否"| HFalse(["false"])
    JsonOk -->|"是"| Lock["HISTORY_LOCK"]
    Lock --> Merge["合并到根对象 did 桶"]
    Merge --> TimeCut["剔除早于 185 天的采样"]
    TimeCut --> PerDevice{"每条 > 1000?"}
    PerDevice -->|"是"| KeepN["保留最新 1000 条"]
    PerDevice -->|"否"| Budget["trimHistoryToBudget"]
    KeepN --> Budget
    Budget --> Write["write(history.json)"]
    Write --> HTrue(["true"])
```

**图表来源**
- [ConfigProvider.java:750-860](file://app/src/main/java/com/mijia/devicesim/provider/ConfigProvider.java#L750-L860)
- [ConfigProvider.java:800-860](file://app/src/main/java/com/mijia/devicesim/provider/ConfigProvider.java#L800-L860)

**本节来源**
- [ConfigProvider.java:750-860](file://app/src/main/java/com/mijia/devicesim/provider/ConfigProvider.java#L750-L860)

## 文件大小上限与解析失败降级

`MAX_BYTES = 2 * 1024 * 1024`（2MB）是单个 Blob 的上限。它主要用于两类场景：

- `write()` 在写之前对 UTF-8 字节长度做硬检查，超出直接返回 `false`，不做截断。
- `trimHistoryToBudget()` 使用 `MAX_BYTES - 64KB` 作为环形缓冲总预算，防止属性历史无限增长。

降级策略体现为“返回失败值，而不是向上传播异常”：

- `read()` 文件缺失、IO 失败、内容为空时返回 `null`。
- `describe()`、`control()`、`appendHistory()`、`appendIrCapture()`、`trimHistoryToBudget()` 的解析/IO 分支一律 `catch Throwable`，记录日志并返回 `null`、`false` 或带 `error` 字段的响应对象。
- `waitAck()`、`maybeLaunchHome()`、`autoLaunchHome()` 等后台逻辑同样 catch 所有异常。
- `call()` 最外层 catch 会把所有未预期错误收敛为 `EXTRA_OK=false`。
- `describe()` 对 `no-spec` 做了特殊处理：即使报出 `error`，OK 位仍可视为成功，供调用方区分“缺少规格书”与“内部错误”。

这使 Provider 可以作为稳定中间层：Hook、Shell、米家进程、小爱进程、万能遥控进程都可以可靠调用，不会因为某个畸形 spec 或损坏的历史文件导致宿主崩溃。

**本节来源**
- [ConfigProvider.java:56-60](file://app/src/main/java/com/mijia/devicesim/provider/ConfigProvider.java#L56-L60)
- [ConfigProvider.java:440-460](file://app/src/main/java/com/mijia/devicesim/provider/ConfigProvider.java#L440-L460)
- [ConfigProvider.java:860-910](file://app/src/main/java/com/mijia/devicesim/provider/ConfigProvider.java#L860-L910)
- [ConfigProvider.java:910-940](file://app/src/main/java/com/mijia/devicesim/provider/ConfigProvider.java#L910-L940)

## config.json 最小可用结构与关键字段

`config.json` 是设备清单与全局开关的载体。它必须能被 `JSONObject(read(FILE_CONFIG) == null ? "{}" : read(FILE_CONFIG))` 安全解析，因此空对象也能通过多数兼容性检查。最小的可用结构包含版本号和空的 `devices` 数组：

```text
{
  "version": 1,
  "injectEnabled": true,
  "devices": []
}
```

关键字段及其作用可归纳为：

| 字段 | 类型 | 说明 |
|---|---|---|
| `version` | 数值 | 配置版本号，便于升级与兼容逻辑判断 |
| `injectEnabled` | 布尔 | 全局注入开关，控制模拟功能是否生效 |
| `devices` | 数组 | 模拟设备清单，是模块的数据源；每项含 `did`、`model` 等身份信息 |
| `autoLaunchHome` | 布尔 | 决定是否在写入 `cmd.json` 且米家已退出时自动拉起床层 |

实际运行时还需要 `state.json` 才能看到各设备的实时 siid:piid 取值。`describe()` 会以 `config.json` 作为 did→model 的第一索引，若 `devices` 为空或未匹配 to，则会继续查询 `realdevs.json`；若都没有，才返回 `unknown-device`。

**本节来源**
- [ConfigProvider.java:580-620](file://app/src/main/java/com/mijia/devicesim/provider/ConfigProvider.java#L580-L620)
- [ConfigProvider.java:425-440](file://app/src/main/java/com/mijia/devicesim/provider/ConfigProvider.java#L425-L440)

## 常见问题与排查建议

### 调用返回 `ok=false` 但不报异常

首先怀疑鉴权失败。确认调用进程 uid 是否满足以下条件之一：

- 与 Provider 进程 UID 相同。
- UID 为 `1000`。
- 任一包名命中 `TRUSTED_PACKAGES`。

未授权调用只会设置 `EXTRA_OK=false`，日志中会出现 `Provider 拒绝未授权调用 uid=` 前缀。如果脚本是通过普通 App 调用而不是 `com.android.shell`，就会走到这里。

### 整段 JSON 带冒号时报错

如果是 `putConfig`、`putState`、`putCmd`、`putCmdAck`、`control`、`putIrCapture` 之一，应使用 `--extra payload`；如果仍需通过 `--arg` 传参，请先 Base64 编码，因为 Provider 会对非 `{` 开头的 arg 自动解码。不要把裸 JSON 放进默认的 `:` 切分流程。

### 控制命令写了但设备没反应

`control()` 只负责把命令写入 `cmd.json` 并通知。若米家进程不在后台，只有 `autoLaunchHome` 开启时才会异步探测并拉起。真正执行在 `CmdExecutor`，回执应通过 `getCmdAck` 或 `op=wait` 获取。轮询超时后返回 `timedOut=true`，不要把它当作“未收到回执就一定是发送失败”。

### 历史文件变大或被截断

历史记录有三级保护：185 天保留、每设备 1000 条、全量 2MB 预算。若发现数据变少，应先确认是被时间阈值还是数量阈值裁剪；`trimHistoryToBudget()` 失败会记录 `历史环形裁剪失败（保留未裁剪内容）`，此时原始内容仍保留在磁盘。

### 抓码反复出现相同波形

这是去重逻辑的预期行为：同一频率、相同 pattern、且时间在 1500 毫秒内的采集会被合并，只更新时间戳并保持在最多 40 条。如果确实需要多条，请间隔超过窗口或改变 pattern。

### 改完 JSON 后界面不刷新

确认写入路径调用了 `notify(Consts.PATH_*)`。`getVoice` / `putVoice` 的特殊之处是 notify 使用的是 `"/voice"` 字符串而不是 `PATH_VOICE`。如果自定义路径没有对应 notify，注册了 ContentObserver 的一方就不会收到回调。

**本节来源**
- [ConfigProvider.java:58-89](file://app/src/main/java/com/mijia/devicesim/provider/ConfigProvider.java#L58-L89)
- [ConfigProvider.java:135-165](file://app/src/main/java/com/mijia/devicesim/provider/ConfigProvider.java#L135-L165)
- [ConfigProvider.java:230-260](file://app/src/main/java/com/mijia/devicesim/provider/ConfigProvider.java#L230-L260)
- [ConfigProvider.java:750-860](file://app/src/main/java/com/mijia/devicesim/provider/ConfigProvider.java#L750-L860)
- [ConfigProvider.java:940-960](file://app/src/main/java/com/mijia/devicesim/provider/ConfigProvider.java#L940-L960)
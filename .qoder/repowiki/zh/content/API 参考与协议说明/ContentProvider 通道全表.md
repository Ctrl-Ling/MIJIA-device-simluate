# ContentProvider 通道全表

<cite>
**本文引用的文件**
- [ConfigProvider.java](file://app/src/main/java/com/mijia/devicesim/provider/ConfigProvider.java)
- [Consts.java](file://app/src/main/java/com/mijia/devicesim/core/Consts.java)
- [ConfigChannel.java](file://app/src/main/java/com/mijia/devicesim/core/ConfigChannel.java)
</cite>

## 目录
1. [引言](#引言)
2. [通道总览](#通道总览)
3. [两种读取路径对比](#两种读取路径对比)
4. [call() 方法全表](#call-方法全表)
5. [鉴权机制](#鉴权机制)
6. [Payload 格式与限制](#payload-格式与限制)
7. [control 命令协议](#control-命令协议)
8. [describe 协议](#describe-协议)
9. [兜底读取顺序与镜像](#兜底读取顺序与镜像)
10. [完整调用链路时序图](#完整调用链路时序图)
11. [典型客户端示例](#典型客户端示例)
12. [故障排查要点](#故障排查要点)
13. [结论](#结论)

## 引言
本节是本项目进程间通信契约的集中说明，聚焦 `ContentProvider` 通道。该 Provider 是模块配置数据的「唯一落地点」，运行在模块自身进程中；米家、超级小爱、万能遥控和 shell 都通过它读写 JSON 文件。所有契约以 `com.mijia.devicesim.provider` 为 authority，统一由 `ConfigProvider.call()` 处理请求，再由 `ConfigChannel` 负责跨进程超时、本地镜像与兜底。

## 通道总览
- **角色**：`ConfigProvider` 是配置数据持久化的中心节点。写入后调用 `notifyChange(...)`，让各进程注册的 `ContentObserver` 立即重载最新数据。
- **URI 基准**：
  - authority：`com.mijia.devicesim.provider`
  - 基地址常量：`Consts.PROVIDER_BASE = "content://com.mijia.devicesim.provider"`
  - 通用构建方式：`ConfigChannel.uri(path)`，等价于 `base + path`
- **path 与用途**：

| path | 含义 | 主要写入方 | 主要读取方 | 变更通知 |
|---|---|---|---|---|
| `/config` | 设备清单与 HA 等配置（唯一数据源） | 模块 UI / 脚本 / hook | 各进程 Hook | 写后 `notify(PATH_CONFIG)` |
| `/state` | 每台假设备属性实时值 | 模块侧状态机 | 各进程状态机 | 写后 `notify(PATH_STATE)` |
| `/report` | Hook 命中报告 | hook | 界面与诊断 | 写后 `notify(PATH_REPORT)` |
| `/calllog` | 最近控制记录 | hook | 界面 | 写后 `notify(PATH_CALLLOG)` |
| `/rooms` | 真实房间清单 | 米家 | 界面 | 写后 `notify(PATH_ROOMS)` |
| `/homes` | 家庭+房间分组清单 | 米家 | 界面 | 写后 `notify(PATH_HOMES)` |
| `/realdevs` | 已配真实设备清单 | 米家 | 界面 | 写后 `notify(PATH_REALDEVS)` |
| `/voicecmd` | 语音命中的本地转发命令 | 小爱进程 | 米家进程 | 写后 `notify(PATH_VOICECMD)` |
| `/delaytasks` | v407 语音延时任务队列 | 小爱进程 | 米家进程 | 写后 `notify(PATH_DELAYTASKS)` |
| `/removed` | 被删除模拟设备的墓碑 | 米家 | 界面 | 写后 `notify(PATH_REMOVED)` |
| `/history` | 属性历史采样 | 米家进程 | 界面 | 写后 `notify(PATH_HISTORY)` |
| `/ircap` | 万能遥控抓到的红外波形 | 万能遥控进程 | 界面 | 写/清空后 `notify(PATH_IRCAP)` |
| `/spec/{model}.json` | 型号 spec 库（`query` 支持按 model 列表） | 模块 | 各进程 | 增删后 `notify(PATH_SPEC)` |
| `/cmd` | v457 控制命令（模块读、米家执行） | 模块侧 | CmdExecutor | 写后 `notify(PATH_CMD)` |
| `/cmdack` | v457 控制回执（米家写） | 米家进程 | 模块/脚本 | 写后 `notify(PATH_CMDACK)` |

`query()` 仅用于整段读取或列出 spec；真正的双向契约全部走 `call()`。

**章节来源**
- [ConfigProvider.java:47-113](file://app/src/main/java/com/mijia/devicesim/provider/ConfigProvider.java#L47-L113)
- [Consts.java:68-132](file://app/src/main/java/com/mijia/devicesim/core/Consts.java#L68-L132)
- [ConfigChannel.java:130-136](file://app/src/main/java/com/mijia/devicesim/core/ConfigChannel.java#L130-L136)

## 两种读取路径对比
Provider 对外暴露两种读取方式，二者适用场景不同。

| 维度 | `query()` | `call()` |
|---|---|---|
| 入口 | `Cursor query(Uri, ...)` | `Bundle call(String method, String arg, Bundle extras)` |
| 典型 URI | `content://.../config` | `content://.../config`（method=`getConfig`） |
| 返回值类型 | `Cursor`，固定列 `{"path", "payload"}` | `Bundle`，键 `EXTRA_PAYLOAD`、`EXTRA_OK`、`EXTRA_ARG` |
| payload | 单个行返回当前 path 对应文件的整段 UTF-8 JSON；spec path 下每行一个 model，payload 为空 | 由 method 决定；get 系列放入 `EXTRA_PAYLOAD`，put 系列放入 `EXTRA_OK` |
| 鉴权 | 先调 `callerTrusted("query:" + path)` | 先调 `callerTrusted(method)` |
| 写能力 | 无（Provider 中 `insert/delete/update` 一律抛不支持） | 有；含大量 put 系列 method |
| 适合场景 | 一次性拉取整段 JSON 或枚举 spec 型号 | 真正主通道，含参数、鉴权、write + notify |
| 类型 | `getType()` 统一返回 `application/json` | 同左 |
| 失败表现 | 拒绝时返回空 `MatrixCursor` | 拒绝或异常时只回 `ok=false`，不写 payload |

```mermaid
flowchart TD
    A["调用方"] --> B{"选择路径"}
    B -->|整段读取| C["ContentResolver.query<br/>列：path, payload"]
    B -->|参数化访问| D["ContentResolver.call<br/>method + arg + extras"]
    D --> E["ConfigProvider.call<br/>switch method"]
    E --> F["read()/write()<br/>JSON 文件 IO"]
    F --> G{"是否需要通知"}
    G -->|是| H["notifyChange(uri)"]
    G -->|否| I["直接返回 Bundle"]
    H --> J["其他进程的 Observer 热重载"]
    C --> K["Provider.query<br/>返回 Cursor"]
    E --> L["EXTRA_PAYLOAD / EXTRA_OK"]
```

**图表来源**
- [ConfigProvider.java:142-158](file://app/src/main/java/com/mijia/devicesim/provider/ConfigProvider.java#L142-L158)
- [ConfigProvider.java:170-203](file://app/src/main/java/com/mijia/devicesim/provider/ConfigProvider.java#L170-L203)
- [ConfigProvider.java:204-381](file://app/src/main/java/com/mijia/devicesim/provider/ConfigProvider.java#L204-L381)

**章节来源**
- [ConfigProvider.java:125-138](file://app/src/main/java/com/mijia/devicesim/provider/ConfigProvider.java#L125-L138)
- [ConfigProvider.java:142-158](file://app/src/main/java/com/mijia/devicesim/provider/ConfigProvider.java#L142-L158)
- [ConfigProvider.java:170-203](file://app/src/main/java/com/mijia/devicesim/provider/ConfigProvider.java#L170-L203)
- [ConfigProvider.java:204-381](file://app/src/main/java/com/mijia/devicesim/provider/ConfigProvider.java#L204-L381)

## call() 方法全表
以下 table 覆盖 Provider 中所有受支持的 method。除特别标注外，get 系列返回 `EXTRA_PAYLOAD`，put 系列返回 `EXTRA_OK`；`EXTRA_PAYLOAD` 为空表示没有内容，不等于错误码。

| method | 是否需鉴权 | arg 语义 | 请求体 `extras` | 返回值字段 | 触发 `notifyChange` |
|---|---|---|---|---|---|
| `ping` | 是 | 无 | 无 | `EXTRA_PAYLOAD="1"` | 否 |
| `getConfig` | 是 | 无 | 无 | `EXTRA_PAYLOAD=config.json` | 否 |
| `putConfig` | 是 | 无 | `EXTRA_PAYLOAD`=合法 JSON | `EXTRA_OK=true/false` | 是 `PATH_CONFIG` |
| `getState` | 是 | 无 | 无 | `EXTRA_PAYLOAD=state.json` | 否 |
| `putState` | 是 | 无 | `EXTRA_PAYLOAD`=状态 JSON | `EXTRA_OK=true/false` | 是 `PATH_STATE` |
| `getSpec` | 是 | `model` | 无 | `EXTRA_PAYLOAD=model spec JSON` | 否 |
| `putSpec` | 是 | `model` | `EXTRA_PAYLOAD`=spec JSON | `EXTRA_OK=true/false` | 是 `PATH_SPEC` |
| `listSpec` | 是 | 无 | 无 | `EXTRA_PAYLOAD`=spec 清单数组 | 否 |
| `deleteSpec` | 是 | `model` | 无 | `EXTRA_OK=true/false` | 是 `PATH_SPEC` |
| `getReport` | 是 | 无 | 无 | `EXTRA_PAYLOAD=report.json` | 否 |
| `putReport` | 是 | 无 | `EXTRA_PAYLOAD`=report JSON | `EXTRA_OK=true/false` | 是 `PATH_REPORT` |
| `getCallLog` | 是 | 无 | 无 | `EXTRA_PAYLOAD=calllog.json` | 否 |
| `putCallLog` | 是 | 无 | `EXTRA_PAYLOAD`=calllog JSON | `EXTRA_OK=true/false` | 是 `PATH_CALLLOG` |
| `getRooms` | 是 | 无 | 无 | `EXTRA_PAYLOAD=rooms.json` | 否 |
| `putRooms` | 是 | 无 | `EXTRA_PAYLOAD`=rooms JSON | `EXTRA_OK=true/false` | 是 `PATH_ROOMS` |
| `getHomes` | 是 | 无 | 无 | `EXTRA_PAYLOAD=homes.json` | 否 |
| `putHomes` | 是 | 无 | `EXTRA_PAYLOAD`=homes JSON | `EXTRA_OK=true/false` | 是 `PATH_HOMES` |
| `getRealDevs` | 是 | 无 | 无 | `EXTRA_PAYLOAD=realdevs.json` | 否 |
| `putRealDevs` | 是 | 无 | `EXTRA_PAYLOAD`=realdevs JSON | `EXTRA_OK=true/false` | 是 `PATH_REALDEVS` |
| `getVoiceCmd` | 是 | 无 | 无 | `EXTRA_PAYLOAD=voicecmd.json` | 否 |
| `putVoiceCmd` | 是 | 无 | `EXTRA_PAYLOAD`=voicecmd JSON | `EXTRA_OK=true/false` | 是 `PATH_VOICECMD` |
| `getDelayTasks` | 是 | 无 | 无 | `EXTRA_PAYLOAD=delaytasks.json` | 否 |
| `putDelayTasks` | 是 | 无 | `EXTRA_PAYLOAD`=delaytasks JSON | `EXTRA_OK=true/false` | 是 `PATH_DELAYTASKS` |
| `getRemoved` | 是 | 无 | 无 | `EXTRA_PAYLOAD=removed.json` | 否 |
| `putRemoved` | 是 | 无 | `EXTRA_PAYLOAD`=removed JSON | `EXTRA_OK=true/false` | 是 `PATH_REMOVED` |
| `getHistory` | 是 | did | 无 | `EXTRA_PAYLOAD`={did} 数组或整份 history | 否 |
| `appendHistory` | 是 | did | `EXTRA_PAYLOAD`=历史条目数组 | `EXTRA_OK=true/false` | 是 `PATH_HISTORY` |
| `control` | 是 | 可选 control JSON | `EXTRA_PAYLOAD`=control JSON；当方法名位于 isJsonArgMethod 时可省略 extra 而用 arg | `{accepted, seq}` 及可能的 error | 收到单后 `PATH_CMD` |
| `describe` | 是 | did 或 model | 可选 JSON payload 作为备用来源 | 属性/动作清单；`no-spec` 不视为错误 | 否 |
| `getCmd` | 是 | 无 | 无 | `EXTRA_PAYLOAD=cmd.json` | 否 |
| `putCmd` | 是 | 无 | `EXTRA_PAYLOAD`=cmd JSON | `EXTRA_OK=true/false` | 是 `PATH_CMD` |
| `getCmdAck` | 是 | 无 | 无 | `EXTRA_PAYLOAD=cmdack.json` | 否 |
| `putCmdAck` | 是 | 无 | `EXTRA_PAYLOAD`=cmdack JSON | `EXTRA_OK=true/false` | 是 `PATH_CMDACK` |
| `getIrCapture` | 是 | 无 | 无 | `EXTRA_PAYLOAD=ircap.json` | 否 |
| `putIrCapture` | 是 | 无 | `EXTRA_PAYLOAD`=红外片段 JSON | `EXTRA_OK=true/false` | 是 `PATH_IRCAP` |
| `clearIrCapture` | 是 | 无 | 无 | `EXTRA_OK=true/false` | 是 `PATH_IRCAP` |
| `getVoice` | 是 | 无 | 无 | `EXTRA_PAYLOAD=voice.json` | 否 |
| `putVoice` | 是 | 无 | `EXTRA_PAYLOAD`=voice JSON | `EXTRA_OK=true/false` | 是 `/voice` |
| 未知 method | 是 | 无 | 可能包含 `EXTRA_PAYLOAD` | 仅 `EXTRA_OK=false` | 否 |

说明：
- 需要额外参数的 get/put 方法统一把 key 放在 `arg`，例如 `describe`、`getSpec`、`appendHistory`。
- 大载荷 write 操作使用 `EXTRA_PAYLOAD`；同时这些方法名还可通过 `--arg` 传入，以绕过 shell 的冒号切分限制。
- 未鉴权或通过校验但未实现的方法会返回 `ok=false`；不会抛出上层异常。

**章节来源**
- [ConfigProvider.java:170-203](file://app/src/main/java/com/mijia/devicesim/provider/ConfigProvider.java#L170-L203)
- [ConfigProvider.java:204-381](file://app/src/main/java/com/mijia/devicesim/provider/ConfigProvider.java#L204-L381)
- [ConfigProvider.java:383-395](file://app/src/main/java/com/mijia/devicesim/provider/ConfigProvider.java#L383-L395)

## 鉴权机制
`callerTrusted()` 是所有 `call()` 与 `query()` 的共同入口保护逻辑，优先级如下：

1. **同进程放行**：`Binder.getCallingUid() == Process.myUid()`。模块内部互调直接通过。
2. **system uid 放行**：uid 等于 `1000` 即放行，以兼容 MIUI 语音服务等系统级应用；这类组件本身已是高信任级别。
3. **包名单白名单比对**：调用方非 system 且非本进程时，按 uid 反查 `PackageManager.getPackagesForUid(uid)`，只要任一包名列在白名单即放行。
4. **默认拒绝**：无法识别或不在白名单则拒绝。日志会记录 uid、method 与包名；拒绝时不写 payload，仅回 `ok=false`。

白名单及其用途：

| 包名 | 用途 |
|---|---|
| `com.mijia.devicesim` | 模块自身，管理界面与生成口令表 |
| `com.xiaomi.smarthome` | 米家注入、房间/家庭/真实设备上报 |
| `com.miui.voiceassist` | 超级小爱主进程 |
| `com.miui.voiceassistProxy` | 超级小爱 Proxy |
| `com.xiaomi.voiceassistant` | 小爱备用进程 |
| `com.xiaomi.mibrain.speech` | 小爱语音备用进程 |
| `com.duokan.phone.remotecontroller` | 万能遥控抓红外波形 |
| `com.android.shell` | adb shell 调试通道 |

此外，`call()` 外层有一个 `try/catch Throwable`，任何 method 分支中抛出的异常都会被捕获并转为 `ok=false`，确保调用方拿到的始终是安全结构。

**章节来源**
- [ConfigProvider.java:100-139](file://app/src/main/java/com/mijia/devicesim/provider/ConfigProvider.java#L100-L139)
- [ConfigProvider.java:170-203](file://app/src/main/java/com/mijia/devicesim/provider/ConfigProvider.java#L170-L203)
- [ConfigProvider.java:371-381](file://app/src/main/java/com/mijia/devicesim/provider/ConfigProvider.java#L371-L381)

## Payload 格式与限制
- **字节上限**：硬编码 `MAX_BYTES = 2 * 1024 * 1024`，单个 Blob 超出直接拒绝，而不是静默截断。历史追加预算还会预留约 64 KB 给通用 `write()`。
- **JSON 合法性**：非法 JSON 不会被 Provider 吞掉——它会抛异常，最终落到外层 catch，返回 `ok=false`。上游业务层因此拿到错误而非半块数据。
- **Base64 自动解码**：对属于 `isJsonArgMethod` 的方法，如果 `arg` 不以 `{` 开头，尝试 Base64 解码得到原始 JSON。这条机制专门绕开 adb shell 里 JSON 字符串被宿主解析、以及冒号切分 extra 导致的 `Binding not well formed` 问题。
- **JSON-as-arg 方法集合**：`putConfig`、`putState`、`putCmd`、`putCmdAck`、`control`、`putIrCapture`。它们既接受 `extras[EXTRA_PAYLOAD]`，也接受 `--arg`，便于 shell 脚本稳定传参。
- **providerGet 超时保护**：`ConfigChannel.providerGet` 使用 daemon 线程池提交 binder 调用，并以 `PROVIDER_TIMEOUT_MS = 800ms` 超时；超时时设置 `ThreadLocal` 标记 `TimedOut`，记录 CallLog，再返回 null 交由兜底逻辑处理。
- **同步阻塞语义**：Provider 内部分支（如 `waitAck`）可能阻塞 binder 线程；这对 shell 的 `content call --method ...` 反而是有利语义，因为调用方需要同步等待回执。

**章节来源**
- [ConfigProvider.java:62-66](file://app/src/main/java/com/mijia/devicesim/provider/ConfigProvider.java#L62-L66)
- [ConfigProvider.java:160-169](file://app/src/main/java/com/mijia/devicesim/provider/ConfigProvider.java#L160-L169)
- [ConfigProvider.java:170-203](file://app/src/main/java/com/mijia/devicesim/provider/ConfigProvider.java#L170-L203)
- [ConfigProvider.java:371-381](file://app/src/main/java/com/mijia/devicesim/provider/ConfigProvider.java#L371-L381)
- [ConfigChannel.java:64-112](file://app/src/main/java/com/mijia/devicesim/core/ConfigChannel.java#L64-L112)
- [ConfigChannel.java:114-173](file://app/src/main/java/com/mijia/devicesim/core/ConfigChannel.java#L114-L173)

## control 命令协议
`control` 是统一控制入口。它只做收单：校验、补 `seq`、写 `cmd.json`、通知米家，并把控制权交给 `CmdExecutor` 执行。

### 请求体字段

| 字段 | 类型 | 必填 | 默认值 | 含义 |
|---|---|---|---|---|
| `did` | 字符串 | 是 | 无 | 目标设备 id；空即 `no-did` |
| `op` | 字符串 | 否 | `set` | `set`、`call`、`toggle`、`reset`；`wait` 是回执等待子协议 |
| `key` | 字符串 | 非 `reset` 时必填 | 无 | 属性或动作键；形式为 `siid:piid` 或 `siid:aiid`，必须匹配数字模式 |
| `value` | 任意 | 视 op 而定 | 无 | 属性值 |
| `args` | 数组 | 视 op 而定 | `[]` | 动作入参 |
| `mode` | 字符串 | 否 | `local` | `local`、`forward`、`both` |
| `seq` | 整数 | 否 | 自增序号 | 单调序号，相同毫秒连发保证不重复 |

### 验证结果

| 情况 | `accepted` | `error` | 其他结果 |
|---|---:|---|---|
| payload 为空 | `false` | `empty` | — |
| JSON 非法 | `false` | `bad-json` | — |
| 缺少 did | `false` | `no-did` | — |
| key 不匹配 `数字:数字` | `false` | `bad-key` | — |
| op 不属于允许集合 | `false` | `bad-op` | — |
| mode 不在允许集合 | `false` | `bad-mode` | — |
| 落盘 cmd.json 成功 | `true` | 无 | `seq` |
| 落盘 cmd.json 失败 | `false` | `write-failed` | `seq` |
| 控制分支抛出异常 | `false` | `exception` | — |

### `wait` 子操作
`wait` 不是普通控制命令，它不落 `cmd.json`，而是在 Provider 线程轮询 `cmdack.json`，直到出现匹配 `seq` 的回执或超时。

| 参数 | 必填 | 默认值 | 限制 | 含义 |
|---|---|---|---|---|
| `op` | 是 | — | `"wait"` | 声明走回执等待流程 |
| `seq` | 是 | 无 | `>0` | 与一次 `control` 返回的序号一致 |
| `timeout` | 否 | 3000 | 下限 200、上限 30000 | 最大等待时间 |

返回值：

| 字段 | 含义 |
|---|---|
| `accepted` | 是否在 timeout 内命中目标回执 |
| `matched` | 与 `accepted` 等价，表示本轮精确匹配到 |
| `seq` | 查询的目标序号 |
| `ok` | 来自 cmdack 的成功标志 |
| `ack` | 回执对象，仅在找到时存在 |
| `timedOut` | 仅在未命中时返回 `true` |

### 自动拉起米家的幂等守卫
成功落单后会异步检查配置项 `autoLaunchHome`：
- 若关闭则不做任何事；
- 开启时才使用 `AtomicBoolean S_LAUNCHING` 做并发守卫，确保一次连发不拉起多个 su 进程；
- 先用 root 的进程探测函数确认米家确实处于 DEAD，才调用启动；探测结果为 UNKNOWN 一律当“活着”处理，绝不误拉；
- 启动线程标记为 daemon，避免拖住进程退出。

**章节来源**
- [ConfigProvider.java:328-336](file://app/src/main/java/com/mijia/devicesim/provider/ConfigProvider.java#L328-L336)
- [ConfigProvider.java:433-525](file://app/src/main/java/com/mijia/devicesim/provider/ConfigProvider.java#L433-L525)
- [ConfigProvider.java:527-583](file://app/src/main/java/com/mijia/devicesim/provider/ConfigProvider.java#L527-L583)
- [ConfigProvider.java:585-644](file://app/src/main/java/com/mijia/devicesim/provider/ConfigProvider.java#L585-L644)

## describe 协议
`describe` 按设备身份返回由 spec 派生的属性与动作清单，供脚本批量生成命令。

输入约定（二选一或同时传）：
- `arg` 为纯数字时被当作 `did`；
- `arg` 为包含点的名称时被当作 `model`；
- `arg` 是 JSON 对象时优先读取 `did`，再回退 `model`；
- 仍无 model 时，用 `extras[EXTRA_PAYLOAD]` 作为备选描述。

匹配顺序：
1. 从 `config.json` 的 `devices` 表中按 did 查找模型，记录 source 为 `sim`；
2. 再从 `realdevs.json` 查找，source 记录为 `real`；
3. 找不到模型返回 `unknown-device`。

返回结构：
- `did`、`model`；如有来源则附 `source`；
- `spec=true` 时表示 spec 有效；此时附带 `props` 与 `actions`：
  - 属性每项含 `key`、`type`、`name`、可选 `comment`、`format`、`access`（`rwn`）、`range`、`values`；
  - 动作每项含 `key`、`type`、`name`，必要时附 `in` 入参列表；
- `spec=false` 时表示本地没有该型号 spec，并附加 `hint` 引导导入。
- **`no-spec` 不是错误**：`describe` 在 `OK` 判断上把 `no-spec` 当作正常结果，以便脚本继续工作。

**章节来源**
- [ConfigProvider.java:342-349](file://app/src/main/java/com/mijia/devicesim/provider/ConfigProvider.java#L342-L349)
- [ConfigProvider.java:646-780](file://app/src/main/java/com/mijia/devicesim/provider/ConfigProvider.java#L646-L780)

## 兜底读取顺序与镜像
为避免 Provider 冷启动失败导致宿主整个空转，读取逻辑实现了多级来源。

- **根目录优先**：`/data/local/tmp/mijia_devicesim/` 下的文件可被 root/shell 直接放置。读取配置时会先尝试此处 `config.json`。
- **Provider 实时读取**：通过 `ConfigChannel.providerGet(CALL_GET_CONFIG)`；若成功则重置退避窗口，并返回 `SOURCE_PROVIDER`。
- **宿主本地镜像**：最后一次成功读到的 JSON 保存在进程自己的 files 目录，命名为配置镜像和状态镜像常量。
- **最终降级**：三者都空则返回 `SOURCE_NONE`，并在诊断日志中标记 `FALLBACK_UNAVAILABLE`。

此外还有读优化与职责边界：
- Provider 未就绪时的退避：连续 `SOURCE_NONE` 期间在 800 ms 内不再反复跨进程调用，仅回退本地镜像；
- `state` 的读取不再包含根目录分支，因为它被设计为运行时真源只走 Provider；
- `spec` 读取也是「根 → Provider → 本地镜像」顺序，从 Provider 读到就同步写一份本地镜像；
- 每次实际读取成功后，相关逻辑都会在进程内 mirror 中保留一份 last-known-good，用于 MIUI 限制冷启动拉取的场景。

```mermaid
flowchart TD
    Start(["读取起点"]) --> CheckRoot["尝试 /data/local/tmp 根文件"]
    CheckRoot --> RootHit{"root 命中？"}
    RootHit -->|是| ReturnRoot["返回 SOURCE_ROOT"]
    RootHit -->|否| Backoff{"上次读取失败且未超过退避窗口？"}
    Backoff -->|是| SkipProvider["跳过 Provider 直走镜像"]
    Backoff -->|否| TryProvider["调用 ConfigProvider.getConfig"]
    TryProvider --> ProviderOk{"Provider 成功？"}
    ProviderOk -->|是| UseProvider["返回 SOURCE_PROVIDER"]
    ProviderOk -->|否| ReadMirror["读进程本地镜像"]
    SkipProvider --> ReadMirror
    ReadMirror --> MirrorOk{"镜像存在？"}
    MirrorOk -->|是| UseMirror["返回 SOURCE_MIRROR"]
    MirrorOk -->|否| RecordMiss["记录 FALLBACK_UNAVAILABLE"]
    RecordMiss --> ReturnNone["返回 SOURCE_NONE"]
```

**图表来源**
- [ConfigChannel.java:265-315](file://app/src/main/java/com/mijia/devicesim/core/ConfigChannel.java#L265-L315)
- [ConfigChannel.java:317-335](file://app/src/main/java/com/mijia/devicesim/core/ConfigChannel.java#L317-L335)
- [ConfigChannel.java:436-459](file://app/src/main/java/com/mijia/devicesim/core/ConfigChannel.java#L436-L459)

**章节来源**
- [ConfigChannel.java:25-52](file://app/src/main/java/com/mijia/devicesim/core/ConfigChannel.java#L25-L52)
- [ConfigChannel.java:185-229](file://app/src/main/java/com/mijia/devicesim/core/ConfigChannel.java#L185-L229)
- [ConfigChannel.java:265-315](file://app/src/main/java/com/mijia/devicesim/core/ConfigChannel.java#L265-L315)
- [ConfigChannel.java:317-335](file://app/src/main/java/com/mijia/devicesim/core/ConfigChannel.java#L317-L335)
- [ConfigChannel.java:436-459](file://app/src/main/java/com/mijia/devicesim/core/ConfigChannel.java#L436-L459)
- [Consts.java:207-236](file://app/src/main/java/com/mijia/devicesim/core/Consts.java#L207-L236)

## 完整调用链路时序图
下图展示「调用方 → ConfigChannel → ContentResolver.call → ConfigProvider.call → 写文件 → notifyChange → 其他进程 Observer 热重载」的端到端过程。`control` 写入后还会异步探活并幂等地启动米家，随后由 CmdExecutor 消费 `cmd.json` 并回填 `cmdack.json`。

```mermaid
sequenceDiagram
    participant Caller as "调用方"
    participant Channel as "ConfigChannel"
    participant Resolver as "ContentResolver"
    participant Provider as "ConfigProvider"
    participant Files as "files 目录"
    participant Home as "米家进程 CmdExecutor"

    Caller->>Channel: providerPut(method, arg, payload)
    Channel->>Resolver: call(uri, method, arg, extras)
    Resolver->>Provider: call(...)
    Provider->>Provider: callerTrusted(method)
    Provider->>Files: write(FILE, payload)
    Provider->>Resolver: notifyChange(uri)
    Provider-->>Resolver: Bundle{EXTRA_OK}
    Resolver-->>Channel: Bundle
    Channel-->>Caller: ok 标识

    Note over Provider,Files: 写入成功后通知所有注册观察者
    Resolver->>Home: Observer 回调并重新读取状态或配置
    Home-->Files: 消费 cmd.json 并执行
    Home-->>Files: 写入 cmdack.json
```

**图表来源**
- [ConfigChannel.java:147-183](file://app/src/main/java/com/mijia/devicesim/core/ConfigChannel.java#L147-L183)
- [ConfigProvider.java:170-203](file://app/src/main/java/com/mijia/devicesim/provider/ConfigProvider.java#L170-L203)
- [ConfigProvider.java:204-381](file://app/src/main/java/com/mijia/devicesim/provider/ConfigProvider.java#L204-L381)
- [ConfigProvider.java:474-525](file://app/src/main/java/com/mijia/devicesim/provider/ConfigProvider.java#L474-L525)

## 典型客户端示例
以下示例侧重接口形态，具体实现位置见引用段落。

- **adb shell 使用 `content call`**：
  - base：`content://com.mijia.devicesim.provider`
  - get 配置：`method=getConfig`，不带 `--extra`，从 `EXTRA_PAYLOAD` 取 JSON。
  - put 配置：`method=putConfig`，通过 `--extra payload=...` 传递完整 JSON。
  - 传含冒号的指令：当方法为 `putConfig`、`putState`、`putCmd`、`putCmdAck`、`control`、`putIrCapture` 之一时，可直接用 `--arg` 传 Base64 或裸 JSON，无需担心冒号切分 extra。
  - 示例模板见参考链接。

- **Android 端 `ConfigChannel` 封装**：
  - `providerGet(ctx, method, arg)`：带 800 ms 超时与 daemon 线程包装，适用于读取。
  - `providerPut(ctx, method, arg, payload)`：写入并返回 `EXTRA_OK`，适用于写。
  - `control(ctx, json)`：把 control JSON 经 `CALL_CONTROL` 下发。
  - `controlWait(ctx, seq, timeoutMs)`：通过内部构造 `op=wait` 请求等待回执。
  - `describe(ctx, didOrModel)`：获取 spec 派生清单。

具体代码实现集中在 [ConfigChannel.java:147-183](file://app/src/main/java/com/mijia/devicesim/core/ConfigChannel.java#L147-L183)、[ConfigChannel.java:436-538](file://app/src/main/java/com/mijia/devicesim/core/ConfigChannel.java#L436-L538)。

**章节来源**
- [ConfigChannel.java:147-183](file://app/src/main/java/com/mijia/devicesim/core/ConfigChannel.java#L147-L183)
- [ConfigChannel.java:436-538](file://app/src/main/java/com/mijia/devicesim/core/ConfigChannel.java#L436-L538)

## 故障排查要点
- **始终拿到 `ok=false`**：首先确认调用方包名是否在白名单；非 system 且非本进程的 uid 会被 `callerTrusted()` 拒绝并只返回 `ok=false`。
- **`--extra payload` 乱码或解析失败**：JSON 含冒号时优先用 `--arg`；若 `--arg` 不是 `{` 开头，Provider 会自动尝试 Base64 解码后再解析。
- **`control` 长期无回执**：检查 `seq` 是否正确；`wait` 的 `timeout` 上限为 30000 ms；`cmdack.json` 只保留最后一条回执，因此 `wait` 必须用精确 `seq` 匹配，否则可能与后续回执冲突。
- **Provider 长时间无响应**：`providerGet` 会因 800 ms 超时中断，并返回 null 进入 fallback；可用 `lastGetTimedOut()` 区分“真正无数据”和“超时降级”。
- **MIUI 冷启动后读取为空**：读取流程已进入 root→provider→mirror 三段；若仍为空，会在诊断日志中留下 `FALLBACK_UNAVAILABLE`，建议检查 `ROOT_DIR` 权限、Provider 是否被拦、以及镜像是否存在。
- **`describe` 无 `props`**：可能是 `no-spec` 的正常分支，查看 `spec=false` 与 `hint` 提示。

**章节来源**
- [ConfigProvider.java:100-139](file://app/src/main/java/com/mijia/devicesim/provider/ConfigProvider.java#L100-L139)
- [ConfigProvider.java:170-203](file://app/src/main/java/com/mijia/devicesim/provider/ConfigProvider.java#L170-L203)
- [ConfigProvider.java:585-644](file://app/src/main/java/com/mijia/devicesim/provider/ConfigProvider.java#L585-L644)
- [ConfigProvider.java:646-780](file://app/src/main/java/com/mijia/devicesim/provider/ConfigProvider.java#L646-L780)
- [ConfigChannel.java:114-173](file://app/src/main/java/com/mijia/devicesim/core/ConfigChannel.java#L114-L173)
- [ConfigChannel.java:265-315](file://app/src/main/java/com/mijia/devicesim/core/ConfigChannel.java#L265-L315)

## 结论
`ConfigProvider` 在本项目中扮演配置中心的角色，统一以 `ContentProvider.call()` 提供鉴权、JSON 落盘与变更后广播。`ConfigChannel` 在其之上补齐超时、daemon 线程池、本地镜像与多级兜底。`control` 与 `describe` 分别承载了“下发命令并等回执”和“按 spec 导出可用 API”两个关键扩展点。掌握 `call()` 全表、鉴权链路与兜底策略，即可稳定地接入模块的数据通道与命令通道。
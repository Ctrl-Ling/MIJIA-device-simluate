# 红外抓码与 Shell 命令生成

<cite>
**本文引用的文件**
- [IrCaptureHook.java](file://app/src/main/java/com/mijia/devicesim/hook/IrCaptureHook.java)
- [IrShellCommandActivity.java](file://app/src/main/java/com/mijia/devicesim/ui/IrShellCommandActivity.java)
- [ConfigChannel.java](file://app/src/main/java/com/mijia/devicesim/core/ConfigChannel.java)
- [ConfigProvider.java](file://app/src/main/java/com/mijia/devicesim/provider/ConfigProvider.java)
- [Consts.java](file://app/src/main/java/com/mijia/devicesim/core/Consts.java)
- [IrCommand.java](file://app/src/main/java/com/mijia/devicesim/logic/IrCommand.java)
- [ModuleContext.java](file://app/src/main/java/com/mijia/devicesim/core/ModuleContext.java)
</cite>

## 目录

1. [引言](#引言)
2. [项目结构定位](#项目结构定位)
3. [核心组件](#核心组件)
4. [架构总览](#架构总览)
5. [关键流程深度解析](#关键流程深度解析)
6. [数据形态与持久化](#数据形态与持久化)
7. [从界面到 service call 命令](#从界面到-shell-call-命令)
8. [依赖关系分析](#依赖关系分析)
9. [性能与保护特性](#性能与保护特性)
10. [操作闭环示例](#操作闭环示例)
11. [故障排查](#故障排查)
12. [结论](#结论)

## 引言

本章节说明如何让「万能遥控」在按下真实设备按键时，把完整的红外波形拉出来，并把这段波形自动翻译成可直接粘贴进 ADB shell 或自动化动作的 `service call consumer_ir` 指令。整个链路涉及三类角色：

- **录制侧**：在万能遥控进程内 Hook 系统发射接口，拿到原始载波频率和脉冲序列，去重后写入共享配置。
- **存储侧**：模块通过 Content Provider 成为数据唯一落盘点，同时提供 root 本地兜底路径。
- **展示侧**：调试界面的「生成红外 Shell 命令」读取最新抓码条目，拼接出带包名、频率、段数和脉冲数组的命令，支持复制与本机试发。

这套设计的关键点是：红外抓码不依赖云端下发的加密库，也不依赖数据库表，而是走 Android 系统 `ConsumerIrManager.transmit` 这个唯一的真实发射入口。

[无具体源码引用需求]

## 项目结构定位

红外抓码相关的代码集中在四个包中：

| 层次 | 包 | 职责 |
|---|---|---|
| Hook 层 | `hook/IrCaptureHook` | 拦截万能遥控的红外发射入口，完成参数校验、防连发重复和异步写盘 |
| Provider 层 | `provider/ConfigProvider` | 白名单鉴权、`ircap.json` 追加写入、读取与清空 |
| 通道层 | `core/ConfigChannel` | 对 Provider 调用加超时保护，并提供 `/data/local/tmp/mijia_devicesim/` 本地兜底 |
| 界面层 | `ui/IrShellCommandActivity` | 读取抓码列表、生成命令、复制到剪贴板、本机试发 |
| 纯逻辑层 | `logic/IrCommand` | 载波范围、段数上限、时长估算与命令字符串拼接，可单独跑单测 |
| 常量层 | `core/Consts` | 目标应用包名、Provider 路径、抓码方法名、兜底目录 |
| 辅助上下文 | `core/ModuleContext` | 米家进程获取模块自身 Context，用于读取内置 spec（非抓码直接依赖） |

```mermaid
graph TB
    subgraph "万能遥控进程"
        Remote["万能遥控<br/>真实按键"]
        Manager["ConsumerIrManager.transmit"]
        ServiceProxy["IConsumerIrService Proxy.transmit"]
    end

    subgraph "模块进程"
        Capture["IrCaptureHook<br/>参数校验 / 去抖 / 异步写盘"]
        Provider["ConfigProvider<br/>白名单 + ircap.json"]
        Channel["ConfigChannel<br/>超时保护"]
    end

    subgraph "调试界面进程"
        Activity["IrShellCommandActivity"]
        Logic["IrCommand<br/>命令拼接"]
    end

    Remote --> Manager
    Remote --> ServiceProxy
    Manager --> Capture
    ServiceProxy --> Capture
    Capture --> Channel
    Channel --> Provider
    Activity --> Channel
    Activity --> Logic
```

**图表来源**
- [IrCaptureHook.java:49-212](file://app/src/main/java/com/mijia/devicesim/hook/IrCaptureHook.java#L49-L212)
- [ConfigProvider.java:77-197](file://app/src/main/java/com/mijia/devicesim/provider/ConfigProvider.java#L77-L197)
- [ConfigChannel.java:97-170](file://app/src/main/java/com/mijia/devicesim/core/ConfigChannel.java#L97-L170)
- [IrShellCommandActivity.java:73-177](file://app/src/main/java/com/mijia/devicesim/ui/IrShellCommandActivity.java#L73-L177)
- [IrCommand.java:20-62](file://app/src/main/java/com/mijia/devicesim/logic/IrCommand.java#L20-L62)

**节引用来源**
- [IrCaptureHook.java:1-213](file://app/src/main/java/com/mijia/devicesim/hook/IrCaptureHook.java#L1-L213)
- [ConfigProvider.java:1-200](file://app/src/main/java/com/mijia/devicesim/provider/ConfigProvider.java#L1-L200)
- [Consts.java:1-150](file://app/src/main/java/com/mijia/devicesim/core/Consts.java#L1-L150)

## 核心组件

### IrCaptureHook：红外抓码钩子

这是整个功能的起点。它的注释已经说明了选择位置的理由：万能遥控按下按键最终都会走到系统的 `ConsumerIrManager.transmit(int carrierFrequency, int[] pattern)`；而系统原生红外驱动 `libmiir` 同样是 JNI 回调到这个 Java 方法。真正有意义的波形只能在「即将发射出去」的那一刻取得。库里的编码包来自云端，没有对应的解密能力，因此无法从数据库或云端下发包里还原出逐段脉冲。

主要成员：

| 名称 | 类型 | 作用 |
|---|---|---|
| `MAX_PULSES` | `int = 4096` | 正常按键码几百段，超过这个数值更可能是采样噪声或错误码，直接丢弃 |
| `DEDUPE_MS` | `long = 1200` | 按住按钮会连续发射同一段，1200 毫秒内相同波形只记录第一次 |
| `sLastKey` / `sLastAt` | 静态字段 | 保存上次记录的 `频率/段数/数组哈希` 和时间戳 |
| `PUSH` | 固定大小 2 的线程池 | 名为 `mijia-ir-cap-*`、守护级、`MIN_PRIORITY` 的低优先级线程 |

安装入口接收 `LoadPackageParam`，先抓取 `Context`，再分别挂 `ConsumerIrManager.transmit` 和 `IConsumerIrService$Stub$Proxy#transmit`。`Context` 优先通过 `AndroidAppHelper.currentApplication()` 取，失败则改为 hook `android.app.Application.onCreate`，这样即使最小依赖里没有 `AndroidAppHelper` 也不会导致 Hook 加载失败。

**节引用来源**
- [IrCaptureHook.java:24-125](file://app/src/main/java/com/mijia/devicesim/hook/IrCaptureHook.java#L24-L125)
- [IrCaptureHook.java:127-200](file://app/src/main/java/com/mijia/devicesim/hook/IrCaptureHook.java#L127-L200)

### ConfigChannel：跨进程数据通道

这个类不只是 JSON 读写，还为所有跨 Provider 的同步调用做了「超时 + 守护线程 + 镜像兜底」的包装。

关键点：

- `PROVIDER_TIMEOUT_MS = 800`：ContentResolver.call 本身没有超时，对方进程冷启动或无响应时会一直阻塞，这里用独立线程池配合 `Future.get(800ms)` 兜住。
- `EXTRA_PAYLOAD` / `EXTRA_ARG` / `EXTRA_OK`：统一进出 Bundle 的载荷键名。
- `ROOT_DIR`：`/data/local/tmp/mijia_devicesim`，适合有 root 或 adb 的用户离线灌入同样格式的 JSON 做对比测试。
- `lastGetTimedOut()`：供上层在诊断报告中标记本次读取是否走了超时兜底。
- `notifyConfigChanged`：写入后通知米家侧注册过的 `ContentObserver`，避免靠定时器猜变更。

抓码写入不走主线程，而是由捕获逻辑提交给 `PUSH.execute(...)`；读取侧则由 UI 层的 `IrShellCommandActivity` 自行开新线程调用。

**节引用来源**
- [ConfigChannel.java:20-170](file://app/src/main/java/com/mijia/devicesim/core/ConfigChannel.java#L20-L170)
- [ConfigChannel.java:171-200](file://app/src/main/java/com/mijia/devicesim/core/ConfigChannel.java#L171-L200)

### ConfigProvider：ircap.json 的唯一落盘点

Provider 注释明确列出各文件的用途，其中 `ircap.json` 的标注是「万能遥控发射的真实红外波形，万能遥控进程写，界面读」。它的作用不仅仅是写入：

1. 白名单判断：调用方必须是模块自身、小米智能家居相关包、小爱系列包或 `com.android.shell`。
2. `CALL_PUT_IRCAP`：作为可携带完整 JSON 载荷的方法之一，接受 Base64 或原生 JSON 字符串。
3. `CALL_GET_IRCAP`：返回当前 `ircap.json` 的全部内容。
4. `CALL_CLEAR_IRCAP`：清空红外抓码列表。
5. `isJsonArgMethod`：让 `putIrCapture` 可以通过 `--arg` 传入整段 JSON，绕过 `content` 命令按冒号切分 `--extra` 的问题。

Provider 层不会直接把 payload 塞满内存；它只在鉴权和切换分支后交给实际的文件写入逻辑，并对超出限制的 Blob 使用上限保护。

**节引用来源**
- [ConfigProvider.java:1-120](file://app/src/main/java/com/mijia/devicesim/provider/ConfigProvider.java#L1-L120)
- [ConfigProvider.java:121-197](file://app/src/main/java/com/mijia/devicesim/provider/ConfigProvider.java#L121-L197)

### IrShellCommandActivity：抓码展示与命令生成

这是零基础用户最需要接触的一页。它继承 `AppCompatActivity`，负责：

- 通过 `config://.../ircap` 读取抓码数组。
- 反序列化为内部 `Cap`，再用 `IrCommand.usable` 二次筛选。
- 按「最新在前」倒序填充下拉框。
- 显示载波频率、段数、估算时长、抓取时间，以及前 12 段波形。
- 根据运行时反射结果决定是否需要在 `service call consumer_ir 2` 后面补 `s16 <包名>`。
- 支持复制、本机试发、打开万能遥控、清空抓码。

页面还有一个 `refresh()`，在 `onResume()` 自动调用，所以从万能遥控回来时可以不用手工刷新。

**节引用来源**
- [IrShellCommandActivity.java:52-177](file://app/src/main/java/com/mijia/devicesim/ui/IrShellCommandActivity.java#L52-L177)
- [IrShellCommandActivity.java:178-241](file://app/src/main/java/com/mijia/devicesim/ui/IrShellCommandActivity.java#L178-L241)
- [IrShellCommandActivity.java:242-339](file://app/src/main/java/com/mijia/devicesim/ui/IrShellCommandActivity.java#L242-L339)

### IrCommand：纯函数逻辑

这条链路里最容易出错的是 service call 命令的拼接顺序，因此把它拆成无上下文的纯函数类，并允许放在 JVM 单元测试运行。

| 成员 | 含义 |
|---|---|
| `FREQ_MIN = 20000` | 下限 20 kHz |
| `FREQ_MAX = 60000` | 上限 60 kHz |
| `MAX_PULSES = 4096` | 截断阈值 |
| `usable(freq, pattern)` | 检查频率、段数、负数段 |
| `durationMs(pattern)` | 微秒累加后除以 1000，得到约多少毫秒 |
| `serviceCall(freq, pattern, packageName)` | 拼出 `adb shell service call consumer_ir 2 ...` |

当 `packageName` 不为空时，它会插入 `s16 <包名>` 参数，表示系统的新签名服务接口需要包名。

**节引用来源**
- [IrCommand.java:1-63](file://app/src/main/java/com/mijia/devicesim/logic/IrCommand.java#L1-L63)

## 架构总览

下面的时序图展示一次完整抓取到命令生成的过程。注意「首次落盘」的提示只在模块进程的第一条有效波形处输出一次，不会刷屏。

```mermaid
sequenceDiagram
    participant User as "用户"
    participant Remote as "万能遥控"
    participant Manager as "ConsumerIrManager.transmit"
    participant Hook as "IrCaptureHook"
    participant Channel as "ConfigChannel"
    participant Provider as "ConfigProvider"
    participant File as "ircap.json"
    participant Activity as "IrShellCommandActivity"
    participant Command as "IrCommand"

    User->>Remote: 按下电视遥控器按键
    Remote->>Manager: 传频率与 pattern
    Manager->>Hook: afterHookedMethod
    Hook->>Hook: MAX_PULSES 长度与 DEDUPE_MS 判重
    alt 通过校验且未重复
        Hook->>Channel: providerPut putIrCapture
        Channel->>Provider: ContentResolver.call
        Provider->>File: 追加一段 JSON
        Channel-->>Hook: ok
    else 重复或非法
        Hook-->>Manager: 直接丢
    end

    User->>Activity: 打开「生成红外 Shell 命令」
    Activity->>Channel: providerGet getIrCapture
    Channel->>Provider: query payload
    Provider-->>Channel: JSON 数组
    Channel-->>Activity: 字符串
    Activity->>Command: usable + serviceCall
    Command-->>Activity: service call 命令
    Activity-->>User: 显示、可复制、可试发
```

**图表来源**
- [IrCaptureHook.java:140-212](file://app/src/main/java/com/mijia/devicesim/hook/IrCaptureHook.java#L140-L212)
- [IrShellCommandActivity.java:119-177](file://app/src/main/java/com/mijia/devicesim/ui/IrShellCommandActivity.java#L119-L177)
- [IrShellCommandActivity.java:242-275](file://app/src/main/java/com/mijia/devicesim/ui/IrShellCommandActivity.java#L242-L275)
- [ConfigChannel.java:133-170](file://app/src/main/java/com/mijia/devicesim/core/ConfigChannel.java#L133-L170)
- [IrCommand.java:53-62](file://app/src/main/java/com/mijia/devicesim/logic/IrCommand.java#L53-L62)

## 关键流程深度解析

### 为什么选 `ConsumerIrManager.transmit` 而不是数据库或云端包

库内编码包是云端下发、本地不可解密的。如果只能读云配置，那么在不同批次云端推送之间会有漂移，并且没有对应解密逻辑时根本看不到真正的脉冲序列。

`ConsumerIrManager.transmit(int carrierFrequency, int[] pattern)` 是系统层面真正向硬件 IR 发送参数的地方；官方原生驱动 `libmiir` 也经由 JNI 回调到这个 Java 方法。因此：

- 拿到的不是库里的模型 ID 或云端索引。
- 拿到的也不是压缩后的缓存片段。
- 拿到的是一段由宿主系统驱动实际发射出去的完整脉冲序列。

这也是该 Hook 能工作的前提。

**节引用来源**
- [IrCaptureHook.java:17-47](file://app/src/main/java/com/mijia/devicesim/hook/IrCaptureHook.java#L17-L47)

### 双重 Hook 兜底

主 Hook 是：

- `android.hardware.ConsumerIrManager.transmit(int, int[])`

备 Hook 是：

- `android.hardware.IConsumerIrService$Stub$Proxy.transmit(String, int, int[])`，适配 Android 13 及以上引入包名的版本；
- 找不到三参签名时回退到旧版 `transmit(int, int[])`。

这种「先试较新版本，失败再试旧版本」的写法避免了 ROM 差异导致的 Hook 挂载失败。两类 Hook 最终都进入同一个 `capture` 方法，并在 Provider 侧以 1200 毫秒窗口去重。

```mermaid
flowchart TD
    Start(["发射请求"]) --> CheckManager{"命中 ConsumerIrManager?"}
    CheckManager -->|"是"| ToCaptureA["按两参签名提取 freq/pattern"]
    CheckManager -->|"否"| CheckProxy{"命中 IConsumerIrService Proxy?"}
    CheckProxy -->|"3 参签名"| ToCaptureB["按三参签名提取 freq/pattern"]
    CheckProxy -->|"2 参签名"| ToCaptureC["按旧签名提取 freq/pattern"]
    CheckProxy -->|"都没命中"| End(["不处理"])
    ToCaptureA --> Validate
    ToCaptureB --> Validate
    ToCaptureC --> Validate
    Validate["freq > 0<br/>pattern 非空<br/>length <= MAX_PULSES"]
    Validate --> Dedupe["1200 ms 同频同段同哈希只记一次"]
    Dedupe --> Write["异步提交低优先级线程写入 ircap.json"]
    Write --> End
```

**图表来源**
- [IrCaptureHook.java:127-200](file://app/src/main/java/com/mijia/devicesim/hook/IrCaptureHook.java#L127-L200)

**节引用来源**
- [IrCaptureHook.java:127-200](file://app/src/main/java/com/mijia/devicesim/hook/IrCaptureHook.java#L127-L200)

### 保护与线程模型

保护项包括：

| 保护 | 位置 | 行为 |
|---|---|---|
| 超长波形截断 | `IrCaptureHook.MAX_PULSES = 4096` | 一上来就 return，不让异常波形污染 `ircap.json` |
| 去抖窗口 | `IrCaptureHook.DEDUPE_MS = 1200L` | 长按连发同一按键不会反复入列 |
| 低频带过滤 | `IrCommand.FREQ_MIN = 20000`、`FREQ_MAX = 60000` | 把非常规频率筛掉 |
| 段内负数拒绝 | `IrCommand.usable` | 任何 `< 0` 的元素直接视为无效 |
| UI 解析过滤 | `parse(json)` | 再次检查 `freq <= 0`、`pattern` 为空、元素为负数 |
| 界面最大保留 | `IrShellCommandActivity.IRCAP_MAX = 40` | 最多显示 40 段，新的挤掉最旧的 |

线程模型如下：

- `PUSH` 是大小为 2 的 `ExecutorService`。
- 线程名形如 `mijia-ir-cap-1`、`mijia-ir-cap-2`。
- 线程设为 daemon，优先级为 `Thread.MIN_PRIORITY`。
- `capture` 只是拷贝参数并提交任务，不会等 `providerPut` 结束，从而不阻塞万能遥控的发射线程。
- 读取端 `refresh()` 也自己起名字为 `ir-cap-read` 的线程。

这意味着：即使命中大量发射，也不会拖慢主发射路径；Provider 超时时，`ConfigChannel` 的 800 毫秒等待发生在后台线程，不会卡住 UI。

**节引用来源**
- [IrCaptureHook.java:60-99](file://app/src/main/java/com/mijia/devicesim/hook/IrCaptureHook.java#L60-L99)
- [IrCaptureHook.java:140-212](file://app/src/main/java/com/mijia/devicesim/hook/IrCaptureHook.java#L140-L212)
- [IrShellCommandActivity.java:119-177](file://app/src/main/java/com/mijia/devicesim/ui/IrShellCommandActivity.java#L119-L177)
- [ConfigChannel.java:75-96](file://app/src/main/java/com/mijia/devicesim/core/ConfigChannel.java#L75-L96)

### 去重键与长按连发

去重用的 key 格式是：

- `频率 + "/" + pattern.length + "/" + Arrays.hashCode(pattern)`

只要载波频率、段数、脉冲内容三者相同，且在 `DEDUPE_MS = 1200` 毫秒之内到达，第二次就会被跳过。这是为了应对长按某个功能键时系统短时间内反复调用的情况。

```mermaid
stateDiagram-v2
    [*] --> Idle
    Idle --> First : "收到首个有效波形"
    First --> Depleted : "1200 ms 内重复相同 key"
    Depleted --> First : "key 变化或间隔超过 1200 ms"
    First --> Written : "提交低优先级线程写入"
    Written --> Idle : "不阻塞原调用"
    Depleted --> Idle : "不重复写盘"
```

**图表来源**
- [IrCaptureHook.java:140-190](file://app/src/main/java/com/mijia/devicesim/hook/IrCaptureHook.java#L140-L190)

**节引用来源**
- [IrCaptureHook.java:140-190](file://app/src/main/java/com/mijia/devicesim/hook/IrCaptureHook.java#L140-L190)

## 数据形态与持久化

Provider 注释已经把 `ircap.json` 的数据归属写清楚：由万能遥控进程写，由界面读。

JSON 中的字段定义：

| 字段 | 类型 | 含义 |
|---|---|---|
| `freq` | number | 载波频率，单位 Hz |
| `pattern` | array[number] | 脉冲序列，单位微秒 |
| `t` | number | 捕获时的系统毫秒时间戳 |
| `src` | string | 数据来源标记，值为 `manager`、`service` 或 `service-old` |

写入顺序：

1. `IrCaptureHook.capture` 构造 `JSONObject`，转为字符串。
2. 通过 `ConfigChannel.providerPut(ctx, CALL_PUT_IRCAP, null, payload)` 提交。
3. `ConfigProvider` 在白名单通过后作为 `call` 分支落盘。
4. 写入成功后 `notifyChange`，触发已注册的观察者。
5. `IrShellCommandActivity.refresh()` 拉取最新数组，`parse` 后按倒序放入列表。

`src` 值对使用者没有影响，但排查时可看出这次波形走的是普通 `ConsumerIrManager` 还是 Binder Proxy。`t` 可用于区分多次按键，界面上会以 `yyyy-MM-dd HH:mm:ss` 显示。

持久化的两个入口：

- 正常路径：Provider 所在模块进程文件目录下的 `ircap.json`。
- root/离线路径：`/data/local/tmp/mijia_devicesim/ircap.json`，优先级高于 Provider，便于离线灌入样本进行回归验证。

此外，UI 层还维护一个仅本地可见的最大列表容量 40；超过后会挤掉最早的条目，防止界面被长时间抓码撑大。

**节引用来源**
- [ConfigProvider.java:20-120](file://app/src/main/java/com/mijia/devicesim/provider/ConfigProvider.java#L20-L120)
- [ConfigProvider.java:121-197](file://app/src/main/java/com/mijia/devicesim/provider/ConfigProvider.java#L121-L197)
- [IrCaptureHook.java:140-212](file://app/src/main/java/com/mijia/devicesim/hook/IrCaptureHook.java#L140-L212)
- [IrShellCommandActivity.java:119-177](file://app/src/main/java/com/mijia/devicesim/ui/IrShellCommandActivity.java#L119-L177)

## 从界面到 service call 命令

### 参数来源

`showSelected()` 会从当前选中的 `Cap` 中取出：

- 载波 `c.freq`
- `pattern` 数组
- 抓取时间戳

然后计算：

- 频率 k 值：`freq / 1000`
- 段数：`pattern.length`
- 估算时长：`durationMs(pattern)`，再把微秒换算成毫秒，最后转成秒显示

### 频率与占空比映射规则

这里的映射遵循以下事实：

1. **频率不是模式位，就是原始频率**。`carrierFrequency` 是整数 Hz，由万能遥控在调用 `transmit` 前决定，不能由模块反向推断。
2. **pattern 已经是脉冲序列，不需要重新编码**。每一段是微秒级的高电平或低电平持续时间，直接按 `i32` 元素拼进命令即可。
3. **占空比不单独出现在 service call 里**。占空比是由高频载波与 low/high 脉冲比例共同形成的物理效果；本节任务是把那段已经确定的波形原样导出，因此不修改脉冲值。
4. **包名是新签名的可选参数**。是否补 `s16 <包名>` 不靠 SDK 版本硬猜，而是通过反射 `android.hardware.IConsumerIrService$Stub$Proxy` 是否有长度为 3、首参为 `String` 的 `transmit` 方法判定；反射失败才回退到 `Build.VERSION.SDK_INT >= 34`。
5. **空参数降级到 `null`**。`command(Cap)` 把 `needsPackageArg()` 的结果传入 `IrCommand.serviceCall`，不需要时包名为 null，从而生成不带包名的旧格式命令。

### 命令拼接逻辑

```mermaid
flowchart TD
    Input["选中 Cap：freq、pattern、time"] --> Usable{"IrCommand.usable 通过?"}
    Usable -->|"否"| Disabled["命令区保持占位提示"]
    Usable -->|"是"| Package{"Proxy 含 String 首参 transmit?"}
    Package -->|"是"| WithPkg["service call 2 s16 包名 i32 freq i32 n i32 v1 ..."]
    Package -->|"否"| WithoutPkg["service call 2 i32 freq i32 n i32 v1 ..."]
    WithPkg --> Detail["显示频率、段数、时长、前 12 段"]
    WithoutPkg --> Detail
    Detail --> Output["复制到剪贴板或直接执行"]
```

**图表来源**
- [IrShellCommandActivity.java:242-275](file://app/src/main/java/com/mijia/devicesim/ui/IrShellCommandActivity.java#L242-L275)
- [IrCommand.java:53-62](file://app/src/main/java/com/mijia/devicesim/logic/IrCommand.java#L53-L62)

### 复制与本机试发

- 「复制」会把当前命令文本交给 `UiKit.copy`，键名为 `mijia-ir-command`，标题是中文提示。
- 「本机试发」不走 shell，而是直接通过 `Context.CONSUMER_IR_SERVICE` 拿 `ConsumerIrManager`：
  - 若无此服务，显示「本机没有红外服务」。
  - 若 `hasIrEmitter()` 为 false，显示「本机没有红外发射器」。
  - 否则调用 `ir.transmit(c.freq, c.pattern)`，并显示频率、段数与估算时长。
- 「打开万能遥控」通过包名 `Com.s.duokan.phone.remotecontroller` 的 launch intent 启动。
- 「清空抓码」确认后发送 `clearIrCapture`，随后自动 `refresh()`。

**节引用来源**
- [IrShellCommandActivity.java:276-339](file://app/src/main/java/com/mijia/devicesim/ui/IrShellCommandActivity.java#L276-L339)

## 依赖关系分析

```mermaid
classDiagram
    class IrCaptureHook {
        -int MAX_PULSES
        -long DEDUPE_MS
        -String sLastKey
        -long sLastAt
        +install(lpparam) void
        +capture(freq, pattern, from) void
    }

    class ConfigChannel {
        +String EXTRA_PAYLOAD
        +String EXTRA_ARG
        +String EXTRA_OK
        +long PROVIDER_TIMEOUT_MS
        +providerGet(ctx, method, arg) String
        +providerPut(ctx, method, arg, payload) boolean
        +writeRootFile(name, payload) boolean
        +rootDir() File
        +rootFile(name) String
    }

    class ConfigProvider {
        +onCreate() boolean
        +call(method, arg, extras) Bundle
        +callerTrusted(method) boolean
    }

    class Consts {
        +String IR_REMOTE_PACKAGE
        +String PATH_IRCAP
        +String ROOT_DIR
        +String CALL_PUT_IRCAP
        +String CALL_GET_IRCAP
        +String CALL_CLEAR_IRCAP
    }

    class IrShellCommandActivity {
        +refresh() void
        +command(cap) String
        +testSend() void
        +openRemote() void
    }

    class IrCommand {
        +int FREQ_MIN
        +int FREQ_MAX
        +int MAX_PULSES
        +usable(freq, pattern) boolean
        +durationMs(pattern) long
        +serviceCall(freq, pattern, pkg) String
    }

    IrCaptureHook --> Consts : "使用抓码方法名与包名"
    IrCaptureHook --> ConfigChannel : "写入抓码"
    IrShellCommandActivity --> ConfigChannel : "读取抓码"
    IrShellCommandActivity --> IrCommand : "校验与拼命令"
    ConfigProvider --> Consts : "PATH_IRCAP、方法名"
    IrShellCommandActivity --> Consts : "IR_REMOTE_PACKAGE"
```

**图表来源**
- [IrCaptureHook.java:49-99](file://app/src/main/java/com/mijia/devicesim/hook/IrCaptureHook.java#L49-L99)
- [IrCaptureHook.java:140-212](file://app/src/main/java/com/mijia/devicesim/hook/IrCaptureHook.java#L140-L212)
- [IrShellCommandActivity.java:73-118](file://app/src/main/java/com/mijia/devicesim/ui/IrShellCommandActivity.java#L73-L118)
- [IrShellCommandActivity.java:242-275](file://app/src/main/java/com/mijia/devicesim/ui/IrShellCommandActivity.java#L242-L275)
- [ConfigChannel.java:97-170](file://app/src/main/java/com/mijia/devicesim/core/ConfigChannel.java#L97-L170)
- [IrCommand.java:20-62](file://app/src/main/java/com/mijia/devicesim/logic/IrCommand.java#L20-L62)
- [Consts.java:65-150](file://app/src/main/java/com/mijia/devicesim/core/Consts.java#L65-L150)

耦合特点：

- Hook 与 UI 不互相依赖，二者只通过 `ConfigChannel` 与 Provider 交换 JSON。
- 命令拼接逻辑下沉到 `IrCommand`，避免活动类承担过多格式化细节。
- Provider 鉴权把万能遥控包加入信任列表，使抓码能合法写入。
- `IrCommand` 没有任何 Android API 依赖，适合单独做单测，也能帮助确认频率和段数边界条件。

[无额外节引用来源]

## 性能与保护特性

| 方面 | 实现方式 | 收益 |
|---|---|---|
| 发射不阻塞 | `capture` 立即把 payload 提交给 `PUSH` | 万能遥控按键不卡顿 |
| 背景开销可控 | `newFixedThreadPool(2)`、daemon、`MIN_PRIORITY` | 批量按键不会抢占前台 |
| 单次读超时 | `PROVIDER_TIMEOUT_MS = 800` | 对方进程无响应也不会永久阻塞 |
| Provider 阻塞隔离 | 专用 `cfg-provider-get-*` 线程池 | 后续读取不会被超时任务排队的 single queue 堵死 |
| 畸形数据防护 | Hook 层 `MAX_PULSES` + `Usable` + UI `parse` | 防止 `ircap.json` 被超大或负数数组污染 |
| 高频重复抑制 | `DEDUPE_MS = 1200` | 长按时不会因为多次同波形打满缓存 |
| 界面列表上限 | `IRCAP_MAX = 40` | 长时间抓码不无限增长 |
| 镜像兜底 | `ProviderTimeout → last-known-good` | 模块进程退出后 UI 仍能看到最近一次成功读取 |
| 日志控制 | Hook 异常打印 `Log.v`，首次落盘只记一次 | 日常使用不刷 logcat |

值得注意的一点是：`PUSH` 与 `ConfigChannel.PROVIDER_IO` 是两个不同线程池。前者专门服务红外捕获，后者专门服务配置读取。这种拆分意味着红外捕获不会因为 UI 的一次 Provider 超时等待而被串到另一个队列上。

**节引用来源**
- [IrCaptureHook.java:60-99](file://app/src/main/java/com/mijia/devicesim/hook/IrCaptureHook.java#L60-L99)
- [IrCaptureHook.java:140-212](file://app/src/main/java/com/mijia/devicesim/hook/IrCaptureHook.java#L140-L212)
- [ConfigChannel.java:75-170](file://app/src/main/java/com/mijia/devicesim/core/ConfigChannel.java#L75-L170)
- [IrShellCommandActivity.java:332-339](file://app/src/main/java/com/mijia/devicesim/ui/IrShellCommandActivity.java#L332-L339)

## 操作闭环示例

### 第一步：准备抓码环境

1. 确保 LSPosed 已生效，且作用域包含万能遥控包。
2. 强制停止并重启万能遥控，让新 Hook 真正加载——代码注释指出旧进程不会重新加载新钩子。
3. 打开「生成红外 Shell 命令」页面。
4. 点击「打开万能遥控」，或在系统自带万能遥控页面中选择目标设备。

若页面顶部仍提示抓码通道暂无数据，应重点确认两点：

- 作用域确实勾选了万能遥控进程。
- 已进入该进程的当前生命周期，使其完成了 `Application.onCreate`。

### 第二步：抓取真实波形

在万能遥控中点击一个稳定的按键，例如电视开关机或音量增大。预期发生的事：

- `ConsumerIrManager.transmit` 或 `IConsumerIrService.Proxy.transmit` 被命中。
- 波形通过 `freq`、`pattern`、`t`、`src` 写入 `ircap.json`。
- 首次有效落盘后，模块进程 log 中只输出一次带频率和段数的通知。
- `IrShellCommandActivity` 回到前台或通过 `refresh()` 读到新条目后，会把这段码排在列表首位。

此时页面应显示类似信息：载波几十 kHz、数百段、估算时长零点几秒，并给出前 12 段脉冲值。

### 第三步：生成并复制命令

在下拉框确认选择刚才的那一段，然后点击「复制」。此时命令行大致是 `adb shell service call consumer_ir 2` 开头，后面跟：

- 可选的 `s16 com.duokan.phone.remotecontroller`
- `i32 <载波频率>`
- `i32 <段数>`
- 依次 `i32 <脉冲值>`

命令是否需要包名取决于 `IConsumerIrService$Stub$Proxy` 的实际签名；如果反射发现不存在三参 `transmit`，或者全部 `transmit` 方法的首参都不是字符串，就不会拼 `s16`。

### 第四步：执行命令并观察设备

将命令粘贴到 ADB shell 后执行。这一步本质是让系统按照刚录下来的频率与脉冲再次发射一次同样的信号。理想结果是目标电视或其他红外设备执行相同的动作。

如果设备上无任何响应，不要立刻改波形。优先按下面排查表确认问题位置。

### 第五步：可选：本机试发

点「本机试发」可以让模块自己直接调用 `ConsumerIrManager.transmit`，好处是不经过 shell 权限，适合快速验证这段 `pattern` 本身能不能被当前手机的红外驱动发射。若这里也报「本机没有红外服务」或「没有红外发射器」，说明问题不在 service call 拼接，而在设备或驱动。

**节引用来源**
- [IrShellCommandActivity.java:119-177](file://app/src/main/java/com/mijia/devicesim/ui/IrShellCommandActivity.java#L119-L177)
- [IrShellCommandActivity.java:242-275](file://app/src/main/java/com/mijia/devicesim/ui/IrShellCommandActivity.java#L242-L275)
- [IrShellCommandActivity.java:276-339](file://app/src/main/java/com/mijia/devicesim/ui/IrShellCommandActivity.java#L276-L339)

## 故障排查

### 没有波形落盘

可能的根因与核对点：

1. **Hook 没挂上**
   - `hookManager` 与 `hookServiceProxy` 各自 catch 了 Throwable 并输出日志。
   - 如果 `ConsumerIrManager.transmit` 找不到或挂上抛错，会在 XposedBridge 日志中体现。
   - 新版 ROM 可能只命中 `IConsumerIrService$Stub$Proxy.transmit(String, int, int[])`，旧版方法报错是正常的，不应误判为失败。

2. **作用域错误**
   - `IrCaptureHook` 只在万能遥控进程中安装 Hook；如果只在米家进程中启用，看不到该进程的红外发射。
   - UI 提示中明确写出：作用域要有「万能遥控」，并且要重启该进程。

3. **频率或长度被拒**
   - `freq <= 0` 直接返回。
   - `pattern == null || length == 0` 直接返回。
   - `length > MAX_PULSES` 直接返回。
   - UI 的 `parse(json)` 还会再次检查 `freq <= 0` 与元素为负数。

4. **去抖窗口误杀**
   - 如果同一时刻反复发射完全相同的 `freq/pattern`，`DEDUPE_MS = 1200` 只会让第一条入列。
   - 这通常是正确行为；只有在希望统计每次连发时才需要调整预期。

5. **Provider 被拒绝**
   - 调用方需进入 `TRUSTED_PACKAGES`，其中包含 `com.mijia.devicesim`、小米智能家居相关包、小爱系列包、`com.duokan.phone.remotecontroller` 和 `com.android.shell`。
   - 非信任包调用会得到 `ok=false`；读取端拿不到 payload 会走本地镜像或 null 兜底。

6. **Provider 超时**
   - `providerGet` 默认等 800 毫秒；超时返回 null 并写一条 `PROVIDER_TIMEOUT` 的事件记录。
   此时界面看到的是上一次成功镜像的内容，或空列表。

**节引用来源**
- [IrCaptureHook.java:90-125](file://app/src/main/java/com/mijia/devicesim/hook/IrCaptureHook.java#L90-L125)
- [IrCaptureHook.java:127-212](file://app/src/main/java/com/mijia/devicesim/hook/IrCaptureHook.java#L127-L212)
- [ConfigProvider.java:77-120](file://app/src/main/java/com/mijia/devicesim/provider/ConfigProvider.java#L77-L120)
- [ConfigChannel.java:133-170](file://app/src/main/java/com/mijia/devicesim/core/ConfigChannel.java#L133-L170)
- [IrShellCommandActivity.java:153-177](file://app/src/main/java/com/mijia/devicesim/ui/IrShellCommandActivity.java#L153-L177)

### 波形过短或被丢弃

如果抓到的段落明显不完整，优先考虑：

- 万能遥控采集到的是半截帧。
- 设备响应很快，后续重复脉冲又被 1200 毫秒窗口归并。
- `parse(json)` 遇到元素为负数会整段跳过。
- `IrCommand.usable` 会把超出 60000 Hz 的频率直接判为不可用。

修复方向不是盲目扩大 `MAX_PULSES`，而是先确认按键稳定、设备距离合适、中间没有强干扰光源或遮挡。

**节引用来源**
- [IrCommand.java:29-51](file://app/src/main/java/com/mijia/devicesim/logic/IrCommand.java#L29-L51)
- [IrCaptureHook.java:140-190](file://app/src/main/java/com/mijia/devicesim/hook/IrCaptureHook.java#L140-L190)
- [IrShellCommandActivity.java:127-152](file://app/src/main/java/com/mijia/devicesim/ui/IrShellCommandActivity.java#L127-L152)

### service call 执行后设备无响应

建议按以下步骤缩小范围：

1. **先在本机试发**  
   点击页面中的「本机试发」。如果能成功点亮本机附近设备，说明波形可用，问题更可能在 shell 权限或目标设备距离。

2. **确认包名参数是否正确**  
   只有当 `IConsumerIrService$Stub$Proxy` 中存在首参为字符串的 `transmit` 方法时才需要 `s16 <包名>`。如果系统实际用的是旧签名却带了包名，也可能不被识别。

3. **确认命令确实是 `consumer_ir` 的第 2 个方法**  
   命令模板固定为 `adb shell service call consumer_ir 2`。

4. **确认 pulse 数量与第一个 `i32 <n>` 一致**  
   `IrCommand.serviceCall` 先写频率，再写 `n = pattern.length`，最后逐个写 pulse；两者由同一段数组派生，一般不会不一致，除非手动篡改已复制的命令。

5. **确认目标设备和遥控器协议一致**  
   抓码取自万能遥控对真实设备的发射，不代表任意红外头都能以任意功率覆盖长距离。

6. **检查是否是去抖造成的假重复**  
   如果设备只动一次，但怀疑多发了，应先确认是否在 1200 毫秒窗口内触发了多条 capture。

7. **检查 Provider 是否真的写入**  
   可用 `getIrCapture` 读取 `ircap.json` 确认数组中有 `freq`、`pattern`、`t`、`src`；没有字段就不是「命令错」，而是「抓码根本没进来」。

**节引用来源**
- [IrShellCommandActivity.java:242-339](file://app/src/main/java/com/mijia/devicesim/ui/IrShellCommandActivity.java#L242-L339)
- [IrCommand.java:53-62](file://app/src/main/java/com/mijia/devicesim/logic/IrCommand.java#L53-L62)
- [IrCaptureHook.java:140-212](file://app/src/main/java/com/mijia/devicesim/hook/IrCaptureHook.java#L140-L212)

## 结论

红外抓码与 Shell 命令生成是一条「从真实系统发射瞬间回溯波形」的设计：它绕开云端加密库，也避开无法解析的数据库字段，直接利用 `ConsumerIrManager.transmit` 和 Binder Proxy 这两个平台级入口拿到完整脉冲。之后的保护机制保证这些数据既安全又可控：

- 用 `MAX_PULSES = 4096` 截断异常长码；
- 用 `DEDUPE_MS = 1200` 抑制长按连发；
- 用 `FREQ_MIN/FREQ_MAX` 和 `usable` 排除不可能来自按键的波形；
- 用低优先级守护线程和 800 毫秒 Provider 超时保护主流程；
- 用 Provider 白名单限制跨进程写入；
- 用 `ircap.json` 的 `freq`、`pattern`、`t`、`src` 字段形成可审计、可诊断、可复放的数据体；
- 用 `IrCommand` 这一纯函数保证 service call 拼接的可测试性。

对用户而言，真正可执行的闭环是：万能遥控按键 → 确认 `ircap.json` 出现一条波形 → 回到「生成红外 Shell 命令」复制命令 → 粘贴进 shell 或自动化动作 → 观察设备。若过程中波形缺失，应按 Hook 挂载、作用域、频率长度过滤、去抖窗口、Provider 鉴权与超时的顺序逐一核对；若命令执行无效，则优先用本机试发把「波形有问题」和「shell/驱动/距离」两个问题拆开。

[无具体源码引用需求]
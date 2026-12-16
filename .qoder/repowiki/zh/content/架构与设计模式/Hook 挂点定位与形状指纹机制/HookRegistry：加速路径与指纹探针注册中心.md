# HookRegistry：加速路径与指纹探针注册中心

<cite>
**本文档引用的文件**   
- [HookRegistry.java](file://app/src/main/java/com/mijia/devicesim/hook/HookRegistry.java)
- [DeviceListHook.java](file://app/src/main/java/com/mijia/devicesim/hook/DeviceListHook.java)
- [HookUtil.java](file://app/src/main/java/com/mijia/devicesim/hook/HookUtil.java)
- [XposedEntry.java](file://app/src/main/java/com/mijia/devicesim/hook/XposedEntry.java)
- [AddFlowHook.java](file://app/src/main/java/com/mijia/devicesim/hook/AddFlowHook.java)
- [HookReport.java](file://app/src/main/java/com/mijia/devicesim/core/HookReport.java)
</cite>

## 目录

1. [引言](#引言)
2. [项目在钩子层面的结构](#项目在钩子层面的结构)
3. [核心组件](#核心组件)
4. [架构总览](#架构总览)
5. [详细组件分析](#详细组件分析)
6. [依赖关系分析](#依赖关系分析)
7. [性能考虑](#性能考虑)
8. [常见问题与排障](#常见问题与排障)
9. [结论](#结论)

## 引言

`HookRegistry` 是米家设备模拟器模块中「版本自适应」阶段的核心调度器。它负责在 LSPosed 挂载后尽快把设备管理器层挂上，同时准备一个仅临时工作的类加载指纹探针，作为备用发现机制。

它的设计目标不是追求一次 100% 命中已知类名，而是保证两种场景都不影响米家运行：

- **已知类还在**：走快速路径，零额外开销直接挂满。
- **类名变了**：形状校验失败会被记录为跳过，由类加载时的指纹路径继续寻找；找不到也不会抛错退出。

这种设计把「升级导致全部失效」和「升级导致应用崩溃」两道风险都降级为「某条报告变黄、部分假设备暂时不可见」。

## 项目在钩子层面的结构

钩子安装由 `XposedEntry.handleLoadPackage` 统一入口分发，目标包被识别后会依次安装宿主上下文、侦察探测、注册中心、设备列表注入以及其他页面级钩子。`HookRegistry.install()` 处于这个安装链路的中部，承担设备管理层两阶段定位。

```mermaid
flowchart LR
    Entry["XposedEntry<br/>handleLoadPackage"] --> Scout["HookScout<br/>类加载侦察"]
    Entry --> Registry["HookRegistry<br/>加速路径 + 指纹路径"]
    Entry --> DeviceList["DeviceListHook<br/>did 与对象出口注入"]
    Entry --> Others["其他业务 Hook<br/>首页、房间、RN、蓝牙等"]
    Registry --> Known["KNOWN_MANAGERS<br/>逐类名查找"]
    Known --> Shape{"Shape 校验通过？"}
    Shape -- "否" --> Skip["HookReport.skip<br/>交给指纹路径"]
    Shape -- "是" --> Install["DeviceListHook.hookDeviceManager"]
    Registry --> Fingerprint["FINGERPRINT<br/>ClassLoader.loadClass 观察者"]
    Fingerprint --> Worth{"worthChecking<br/>粗筛"}
    Worth -- "否" --> Pass["不做反射，直接返回"]
    Worth -- "是" --> Check["looksLikeDeviceManager"]
    Check -- "命中" --> Count["sManagersHooked 递增"]
    Count --> Enough{"达到 ENOUGH？"}
    Enough -- "是" --> Stop["stopFingerprinting()<br/>摘掉 loadClass 钩子"]
    Enough -- "否" --> Probe["AddFlowHook.probe<br/>补充扫描实现类"]
```

**图示来源** 
- [XposedEntry.java:60-140](file://app/src/main/java/com/mijia/devicesim/hook/XposedEntry.java#L60-L140)
- [HookRegistry.java:78-118](file://app/src/main/java/com/mijia/devicesim/hook/HookRegistry.java#L78-L118)
- [HookRegistry.java:120-190](file://app/src/main/java/com/mijia/devicesim/hook/HookRegistry.java#L120-L190)
- [AddFlowHook.java:1-80](file://app/src/main/java/com/mijia/devicesim/hook/AddFlowHook.java#L1-L80)

### 关键常量与全局状态

| 名称 | 位置 | 作用 |
|---|---|---|
| `GROUP` | `HookRegistry` | 报告分组名为 `registry`，方便界面按组过滤。 |
| `KNOWN_MANAGERS` | `HookRegistry` | 按实测类名列出的候选设备管理器数组，含新版显式锚点与旧版兼容项。 |
| `ENOUGH` | `HookRegistry` | 认为设备层已足够覆盖的计数阈值，当前为 3。 |
| `EXPLICIT_ANCHORS` | `HookRegistry` | 不经过形状校验、命中即挂的类名单，主要用于自身不带集合 getter 的实现类。 |
| `sChecked` | `HookRegistry` | 指纹探针中已完成粗筛与检查的类名去重集合。 |
| `sManagersHooked` | `HookRegistry` | 累计挂上的设备管理器方法数，同时也是是否进入指纹阶段的判断依据。 |
| `sLoaderUnhooks` | `HookRegistry` | `loadClass` 观察器的所有 `Unhook` 引用，用于达到阈值后批量卸载。 |
| `sBusy` | `HookRegistry` | 线程局部标识，防止 `getDeclaredMethods()` 引发的递归类加载再次触发同一回调。 |
| `FINGERPRINT` | `HookRegistry` | 包装 `afterHookedMethod` 的观察器，负责粗筛、去重、防护、命中处理与阈值判定。 |

**小节来源**
- [HookRegistry.java:39-77](file://app/src/main/java/com/mijia/devicesim/hook/HookRegistry.java#L39-L77)

## 核心组件

本节聚焦 `HookRegistry` 的两级定位设计与对外接口。

### 加速路径：`install(XC_LoadPackage.LoadPackageParam)`

加速路径负责在进程内尽早把设备管理器挂上。流程如下：

1. 遍历 `KNOWN_MANAGERS`。
2. 调用 `HookUtil.findClassQuiet` 取得候选类。找不到就 `continue`，只计入后续汇总统计，不计为失败。
3. 若候选类名不在 `EXPLICIT_ANCHORS` 中，则必须通过 `DeviceListHook.looksLikeDeviceManager(c)` 的形状校验。校验失败记 `skip(可能已改名，交给指纹路径)`，不做任何反射挂点。
4. 通过后调用 `DeviceListHook.hookDeviceManager(c)` 统计挂上的方法数，并累加到 `sManagersHooked`。
5. 全部候选结束后写出一条 `ok(known-managers, ...)` 报告，内容包括本进程命中的方法总数与候选类数量。
6. 调用 `startFingerprinting()`。

```mermaid
flowchart TD
    Start["install(LoadPackageParam)"] --> Loop["遍历 KNOWN_MANAGERS"]
    Loop --> Find["HookUtil.findClassQuiet(name, loader)"]
    Find --> Found{"找到类？"}
    Found -- "否" --> Next["跳过，继续下一个候选"]
    Found -- "是" --> Explicit{"属于 EXPLICIT_ANCHORS？"}
    Explicit -- "是" --> TryHook["直接 hookDeviceManager"]
    Explicit -- "否" --> Shape{"looksLikeDeviceManager 通过？"}
    Shape -- "否" --> ReportSkip["HookReport.skip<br/>交给指纹路径"]
    Shape -- "是" --> TryHook
    TryHook --> Accumulate["累加 sManagersHooked"]
    Accumulate --> Next
    Next --> More{"还有候选？"}
    More -- "是" --> Loop
    More -- "否" --> Done["ok known-managers"]
    Done --> FP["startFingerprinting()"]
```

**图示来源**
- [HookRegistry.java:78-118](file://app/src/main/java/com/mijia/devicesim/hook/HookRegistry.java#L78-L118)
- [HookUtil.java:34-49](file://app/src/main/java/com/mijia/devicesim/hook/HookUtil.java#L34-L49)

#### `KNOWN_MANAGERS` 中的新旧锚点

`KNOWN_MANAGERS` 目前包含以下候选方向：

- 新版设备管理器实现类，例如 `com.xiaomi.smarthome.device.impl.DeviceManagerImpl`。这类类位于首页卡片点击链路上，`DeviceListHook.looksLikeDeviceManager` 的形状条件会把它挡掉，因此需要加入 `EXPLICIT_ANCHORS`。
- 未混淆但名字仍可能变化的稳定管理门面，例如 `com.xiaomi.smarthome.device.SmartHomeDeviceManager`。它的 by-did 查询形状较稳定，可以作为补挂点。
- 旧版混淆锚点，例如 `_m_j.zxf`、`_m_j.ob7`，以及 `OooO0O0`、`o00oO0o` 之类的变体。新版本前两类通常被 R8 改成无关类，且部分目标类已不存在；这些条目保留是为了兼容历史版本。即使不再命中，也不会引发异常，只会通过 `findClassQuiet` 返回空或形状校验返回假值。

不要删除这些旧锚点。它们的作用不是每次都命中，而是让 `HookReport` 有机会输出「SKIP」，从而把问题暴露到界面上，而不是静默退化。

**小节来源**
- [HookRegistry.java:41-62](file://app/src/main/java/com/mijia/devicesim/hook/HookRegistry.java#L41-L62)

### 指纹路径：`startFingerprinting()` 与 `FINGERPRINT`

`startFingerprinting()` 的职责是按需启动、并在达到阈值时主动关闭类加载观察。

| 分支 | 行为 |
|---|---|
| `sManagersHooked >= ENOUGH` | 打印日志后直接返回，不再挂 `loadClass`。 |
| 框架返回空集合 | 写入 `fail(ClassLoader#loadClass, 框架未返回任何挂点)`，`sLoaderUnhooks` 保持为空引用。 |
| 成功挂上 | 把 `unhooks` 保存进 `sLoaderUnhooks`，写入 `ok(ClassLoader#loadClass, 指纹观察中)`。 |
| 抛出异常 | 通过 `HookUtil.hookFailed` 写入失败报告。 |

`FINGERPRINT.afterHookedMethod` 的完整处理顺序是：

1. 如果 `sBusy` 已是真值，立即返回，避免反射触发的二次回调进入同一路径。
2. 取 `loadClass` 返回值，如果不是 `Class` 实例则跳过。
3. 取类全名，传给 `worthChecking(name)`。
4. 用 `sChecked` 去重，已检查过则跳过。
5. 设置 `sBusy = true` 后再进入可能反射的逻辑。
6. 如果 `looksLikeDeviceManager(clazz)` 命中，累加 `sManagersHooked`；达到 `ENOUGH` 后调用 `stopFingerprinting()`。
7. 否则调用 `AddFlowHook.probe(clazz)` 做扫描实现类的补充探测。
8. 无论命中还是失败，都在 `finally` 中清理 `sBusy`。

```mermaid
stateDiagram-v2
    [*] --> 空闲
    空闲 --> 观察中 : "startFingerprinting()"
    观察中 --> 等待更多 : "命中的设备管理器不足 ENOUGH"
    等待更多 --> 等待更多 : "新类载入且值得检查"
    等待更多 --> 摘除 : "sManagersHooked >= ENOUGH"
    观察中 --> 失败 : "hookAllMethods 返回空或抛异常"
    失败 --> 空闲 : "无法再开启观察"
    摘除 --> 完成 : "逐条 unhook() 并清空 sLoaderUnhooks"
    完成 --> [*]
```

**图示来源**
- [HookRegistry.java:120-190](file://app/src/main/java/com/mijia/devicesim/hook/HookRegistry.java#L120-L190)

#### `worthChecking` 字符串粗筛

`worthChecking` 只做字符串比较，不执行反射。输入可能是内部类或匿名类，形式如 `DeviceScanManager$1`，因此在进入包名前会先去掉 `$` 及其后面的内容。

筛选规则可以理解为三类：

- **感兴趣的业务包**：以 `com.xiaomi.smarthome` 或 `com.miot` 开头，直接通过。
- **明确排除的系统与三方库包**：以 `android.`、`java.`、`javax.`、`kotlin.`、`org.`、`com.google.`、`retrofit2.`、`okhttp`、`okio` 等开头的类会被拒绝。
- **短包混淆模式**：去掉包末尾段后，若整条包路径没有点且长度不超过 6，或通过最后一次 `.` 后只剩一段且该段长度不超过 12，则认为是短包混化名。

这层粗筛非常关键：它是指纹路径里唯一能在类频繁加载时保持低开销的关卡。真正昂贵的 `getDeclaredMethods()` 只在通过粗筛之后才执行。

```mermaid
flowchart TD
    Raw["rawName"] --> NullCheck{"不为 null？"}
    NullCheck -- "否" --> Reject["返回 false"]
    NullCheck -- "是" --> Trim["去掉 $ 后的内部类名"]
    Trim --> Business{"以 smarthome 或miot 开头？"}
    Business -- "是" --> Accept["返回 true"]
    Business -- "否" --> System{"以系统或排除包开头？"}
    System -- "是" --> Reject
    System -- "否" --> LastDot["找最后一个 ."]
    LastDot --> HasPkg{"存在包段？"}
    HasPkg -- "否" --> Reject
    HasPkg -- "是" --> Short{"包名很短？"}
    Short -- "是" --> Accept
    Short -- "否" --> Reject
```

**图示来源**
- [HookRegistry.java:146-185](file://app/src/main/java/com/mijia/devicesim/hook/HookRegistry.java#L146-L185)

### 性能开关：为什么要在挂满后立刻摘掉指纹探针

`ClassLoader.loadClass` 会在大部分应用生命周期内不断被调用，尤其是米家首页展示大量卡片、刷新设备列表、读取属性时。如果 `FINGERPRINT` 一直存活，每次 `loadClass` 都可能执行：

- 结果类型判断。
- 字符串切割和包前缀比对。
- 通过 `sChecked` 的哈希查找。
- 极少数情况下还会执行 `looksLikeDeviceManager`，最终触发 `getDeclaredMethods()` 反射。

`oks` 路径已经确认 `ENOUGH=3` 个设备管理器挂满后，说明模块需要的核心钩子基本到位。此时常驻观察者会带来持续、难以量化的热路径开销，这是指纹路径唯一的性能风险。因此 `stopFingerprinting()` 在达到阈值后逐个调用 `unhook()`，并把 `sLoaderUnhooks` 置空。

此外，`sBusy` 还解决了一个更隐蔽的性能问题：读取 `clazz.getDeclaredMethods()` 会要求 JVM 加载该类相关元数据，而元数据加载本身可能再次进入 `loadClass`。如果没有 `ThreadLocal<Boolean>` 防护，同一个线程可能在同一轮设备探测中反复递归触发指纹逻辑。

**小节来源**
- [HookRegistry.java:120-190](file://app/src/main/java/com/mijia/devicesim/hook/HookRegistry.java#L120-L190)

### 对外接口语义

| 接口 | 参数 | 返回值语义 | 适用场景 |
|---|---|---|---|
| `install(XC_LoadPackage.LoadPackageParam)` | 进程类加载参数 | `void` | 在目标进程启动时安装加速路径，并在必要时启动指纹路径。 |
| `managersHooked()` | 无 | `int` | 返回当前设备管理器累计挂上的方法数，可用于诊断页、自检或外部脚本判断。 |
| `fingerprinting()` | 无 | `boolean` | 返回 `sLoaderUnhooks` 是否为非空，表示 `loadClass` 观察器仍处于工作态。 |

`managersHooked()` 返回的是 `sManagersHooked` 的快照，它由加速路径与指纹路径共同更新。`fingerprinting()` 适合用来回答“是否正在扫描类加载”，但不等于“是否曾经启动过指纹路径”——因为挂满后会被主动置空。

**小节来源**
- [HookRegistry.java:100-190](file://app/src/main/java/com/mijia/devicesim/hook/HookRegistry.java#L100-L190)

## 架构总览

下图把 `HookRegistry` 放在整个 LSPosed 安装链路和设备注入链路中解释。

```mermaid
graph TB
    subgraph "框架层"
        Xposed["XposedBridge"]
        Loader["ClassLoader.loadClass"]
    end

    subgraph "入口层"
        Entry["XposedEntry"]
        Scout["HookScout / HookSniper"]
    end

    subgraph "注册层"
        Registry["HookRegistry"]
        Util["HookUtil"]
    end

    subgraph "设备注入层"
        DeviceList["DeviceListHook"]
        AddFlow["AddFlowHook"]
    end

    subgraph "报告层"
        Report["HookReport"]
    end

    Entry --> Scout
    Entry --> Registry
    Entry --> DeviceList
    Registry --> Util
    Registry --> DeviceList
    Registry --> AddFlow
    Registry --> Loader
    Registry --> Report
    DeviceList --> Report
    AddFlow --> Report
    Util --> Report
```

**图示来源**
- [XposedEntry.java:60-140](file://app/src/main/java/com/mijia/devicesim/hook/XposedEntry.java#L60-L140)
- [HookRegistry.java:1-190](file://app/src/main/java/com/mijia/devicesim/hook/HookRegistry.java#L1-L190)
- [HookUtil.java:1-221](file://app/src/main/java/com/mijia/devicesim/hook/HookUtil.java#L1-L221)
- [DeviceListHook.java:1-120](file://app/src/main/java/com/mijia/devicesim/hook/DeviceListHook.java#L1-L120)
- [AddFlowHook.java:1-120](file://app/src/main/java/com/mijia/devicesim/hook/AddFlowHook.java#L1-L120)
- [HookReport.java:1-127](file://app/src/main/java/com/mijia/devicesim/core/HookReport.java#L1-L127)

## 详细组件分析

### `HookRegistry` 内部结构

```mermaid
classDiagram
    class HookRegistry {
        -String GROUP
        -String[] KNOWN_MANAGERS
        -int ENOUGH
        -Set~String~ EXPLICIT_ANCHORS
        -Set~String~ sChecked
        -int sManagersHooked
        -Set~XC_MethodHook.Unhook~ sLoaderUnhooks
        -ThreadLocal~Boolean~ sBusy
        -XC_MethodHook FINGERPRINT
        +install(lpparam) void
        -startFingerprinting() void
        -worthChecking(name) boolean
        -stopFingerprinting() void
        +managersHooked() int
        +fingerprinting() boolean
    }

    class DeviceListHook {
        +install(lpparam) void
        +looksLikeDeviceManager(c) boolean
        +hookDeviceManager(c) int
    }

    class HookUtil {
        +findClassQuiet(name, loader) Class
        +hookFailed(group, sig, t) void
    }

    class AddFlowHook {
        +probe(clazz) void
    }

    class HookReport {
        +ok(group, target, detail) void
        +skip(group, target, detail) void
        +fail(group, target, detail) void
    }

    HookRegistry --> DeviceListHook : "形状校验与方法挂点"
    HookRegistry --> HookUtil : "按类名安全取类"
    HookRegistry --> AddFlowHook : "补充扫描实现类"
    HookRegistry --> HookReport : "输出 OK/SKIP/FAIL"
```

**图示来源**
- [HookRegistry.java:39-190](file://app/src/main/java/com/mijia/devicesim/hook/HookRegistry.java#L39-L190)
- [DeviceListHook.java:1-120](file://app/src/main/java/com/mijia/devicesim/hook/DeviceListHook.java#L1-L120)
- [HookUtil.java:34-221](file://app/src/main/java/com/mijia/devicesim/hook/HookUtil.java#L34-L221)
- [AddFlowHook.java:1-120](file://app/src/main/java/com/mijia/devicesim/hook/AddFlowHook.java#L1-L120)
- [HookReport.java:20-70](file://app/src/main/java/com/mijia/devicesim/core/HookReport.java#L20-L70)

### 加速路径与指纹路径的顺序

```mermaid
sequenceDiagram
    participant Entry as "XposedEntry"
    participant Registry as "HookRegistry"
    participant Util as "HookUtil"
    participant Target as "设备管理器类"
    participant Hook as "DeviceListHook"
    participant Load as "XposedBridge.loadClass"
    participant Finger as "FINGERPRINT"
    participant Reporter as "HookReport"

    Entry->>Registry: install(lpparam)
    Registry->>Target: findClassQuiet(已知类名)
    Target-->>Registry: 类或空
    alt 未命中
        Registry->>Reporter: skip(可能已改名)
    else 命中
        Registry->>Hook: looksLikeDeviceManager 或直接挂
        Hook-->>Registry: 挂上方法数
    end
    Registry->>Reporter: ok(known-managers, 方法数)
    Registry->>Registry: startFingerprinting()
    alt 已挂满
        Registry-->>Entry: 不挂 loadClass
    else 未满
        Registry->>Load: hookAllMethods(loadClass)
        Load-->>Registry: Unhook 集合
        Registry->>Reporter: ok(ClassLoader#loadClass, 指纹观察中)
    end
    Note over Load,Finger: 类加载期间重复回调直到达到 ENOUGH
```

**图示来源**
- [XposedEntry.java:60-140](file://app/src/main/java/com/mijia/devicesim/hook/XposedEntry.java#L60-L140)
- [HookRegistry.java:78-190](file://app/src/main/java/com/mijia/devicesim/hook/HookRegistry.java#L78-L190)
- [HookReport.java:20-70](file://app/src/main/java/com/mijia/devicesim/core/HookReport.java#L20-L70)

### 从 README 或 HOOKS 查到新版本类名后补进 `KNOWN_MANAGERS` 的完整示例

假设你在 README 或 `docs/HOOKS.md` 中看到新版本首页卡片点击链路的设备管理器实现类为 `com.example.newhome.NewDeviceManagerImpl`，推荐按以下步骤维护 `KNOWN_MANAGERS` 和 `EXPLICIT_ANCHORS`：

1. 先在 `KNOWN_MANAGERS` 增加该类名。
2. 运行一次后查看 `HookReport` 中 `registry::known-managers` 是否统计了方法数。
3. 如果新增条目出现 `shape mismatch, leaving to fingerprint path`，说明 `looksLikeDeviceManager` 拒绝了它。
4. 如果该类确实需要在形状校验外挂入，把它同时加入 `EXPLICIT_ANCHORS`。
5. 如果该校验拒绝是正确的，比如类名确实已被 R8 替换成无用类，那么不要加入 `EXPLICIT_ANCHORS`，让它在旧版兼容条目下保持 SKIP 状态，使界面可见退化为正常行为。
6. 如果新类只是扫描注入的新出口，优先确认已有 `AddFlowHook` 是否能覆盖；`HookRegistry` 主要负责设备管理器层，扫描结果补充应交给 `AddFlowHook` 或对应页面 Hook。

建议新增条目时遵循这条优先级：

- 能确定稳定类名 → 登记 `KNOWN_MANAGERS`。
- 形状校验稳定通过 → 不加 `EXPLICIT_ANCHORS`，交由默认形状分支处理。
- 确有必要绕过形状校验 → 再放入 `EXPLICIT_ANCHORS`。
- 类名不稳定 → 依靠 `FINGERPRINT` 与 `AddFlowHook.probe`。

**小节来源**
- [HookRegistry.java:41-77](file://app/src/main/java/com/mijia/devicesim/hook/HookRegistry.java#L41-L77)
- [AddFlowHook.java:80-140](file://app/src/main/java/com/mijia/devicesim/hook/AddFlowHook.java#L80-L140)

## 依赖关系分析

`HookRegistry` 不直接持有业务上下文，也没有持久化状态，依赖面很小，耦合集中在三个方向：

| 依赖 | 使用方式 | 耦合原因 |
|---|---|---|
| `HookUtil.findClassQuiet` | 安全取出候选类，缓存结果，失败返回空 | 避免主流程因类不存在而抛异常 |
| `DeviceListHook.looksLikeDeviceManager` | 按方法名与返回值集合特征匹配设备管理器 | 加速路径对未知类名的唯一校验 |
| `DeviceListHook.hookDeviceManager` | 根据形状决定具体挂哪些方法 | 实际挂点统一收口 |
| `AddFlowHook.probe` | 指纹未命中设备管理器时尝试探测扫描实现类 | 保留添加流程探测的后路 |
| `HookReport.ok / skip / fail` | 记录加速、跳过和失败状态 | 版本自适配的诊断基础 |
| `XposedBridge.hookAllMethods` | 建立 `ClassLoader.loadClass` 观察 | 指纹观察的生命线 |

```mermaid
graph LR
    Registry["HookRegistry"] --> Util["HookUtil"]
    Registry --> Dlh["DeviceListHook"]
    Registry --> Aff["AddFlowHook"]
    Registry --> Bridge["XposedBridge"]
    Registry --> Report["HookReport"]
    Aff --> Report
    Dlh --> Report
```

**图示来源**
- [HookRegistry.java:78-190](file://app/src/main/java/com/mijia/devicesim/hook/HookRegistry.java#L78-L190)
- [HookUtil.java:34-221](file://app/src/main/java/com/mijia/devicesim/hook/HookUtil.java#L34-L221)
- [DeviceListHook.java:1-120](file://app/src/main/java/com/mijia/devicesim/hook/DeviceListHook.java#L1-L120)
- [AddFlowHook.java:80-140](file://app/src/main/java/com/mijia/devicesim/hook/AddFlowHook.java#L80-L140)
- [HookReport.java:20-70](file://app/src/main/java/com/mijia/devicesim/core/HookReport.java#L20-L70)

### 循环依赖风险评估

`HookRegistry` 通过静态方法调用 `DeviceListHook`，`DeviceListHook` 又通过静态方法被其他 Hook 调用，而 `HookRegistry` 在 `install` 中并不回调 `DeviceListHook.install`，所以这里形成的是单向职责依赖，而非类加载级循环依赖。

真正的潜在风险在于反射造成的类加载回调，已通过 `sBusy` 和 `sChecked` 双重隔离：

- `sChecked` 阻止同一类在单次指纹扫描中重复检查。
- `sBusy` 阻止递归进入 `FINGERPRINT`。
- `stopFingerprinting()` 保证观察期有明确终点。

**小节来源**
- [HookRegistry.java:78-190](file://app/src/main/java/com/mijia/devicesim/hook/HookRegistry.java#L78-L190)

## 性能考虑

| 关注点 | 现状 | 优化理由 |
|---|---|---|
| 类名枚举开销 | 每个候选类只查一次，结果带 `HookUtil` 类加载缓存 | 减少 `XposedHelpers.findClass` 重复查找 |
| 形状校验范围 | 只对成功命中的非显式锚点执行 | 避免对每个类都反射 |
| 类加载回调代价 | 字符串粗筛、去重表查找为主 | 反射仅在极少量通过粗筛的类上触发 |
| 常驻回调代价 | 达到 `ENOUGH` 后逐个 `unhook()` | 避免每帧热路径扫描全部类加载 |
| 反射递归 | `sBusy` 为 `ThreadLocal<Boolean>` | 防止 `getDeclaredMethods()` 再触发 `loadClass` |
| 并发安全 | `ConcurrentHashMap` 风格的键集、`volatile` 计数器 | 多个钩子点和可能的多线程环境不会破坏计数 |
| 终止安全 | `stopFingerprinting()` 对 `null` 做保护 | 防止观察器从未建立就被卸载 |

`FINGERPRINT` 是唯一常驻的 Xposed 观察者。如果把它长期留在生产进程上，其成本会与设备数量、屏幕刷新、滚动刷新、详情页打开次数近似成正比；而在 `ENOUGH=3` 已满足需求后，它就不再提供新功能。因此「挂满即摘」不是可选优化，而是防止热路径污染的关键措施。

`HookReport` 本身只在构造快照时被消费，`install` 和 `afterHookedMethod` 只追加一行记录，因此不应担心常规 Hook 路径产生大量 JSON 序列化开销。

## 常见问题与排障

### `KNOWN_MANAGERS` 里的旧锚点在新版会跳过，能否删除？

不应删除。

`_m_j.zxf`、`_m_j.ob7` 以及其它旧混淆名在当前版本通常不再对应真实设备管理器。它们的行为是：

- `findClassQuiet` 找不到类，返回 `null`，循环跳过；
- 找到但不是 `EXPLICIT_ANCHORS`，`looksLikeDeviceManager` 不匹配；
- 输出 `HookReport.skip(可能已改名，交给指纹路径)`；
- 后续 `startFingerprinting()` 接管剩余发现。

这一过程会让诊断页显示一条明确的黄行，而不是静默失败。删除后你会失去这条线索，只能看到「某个版本起效果退化」，很难判断是类名变了、包路径变了还是形状规则变了。

### 如何区分「应该改名单」和「应该保持 SKIP」？

| 现象 | 建议 |
|---|---|
| 新版类名稳定且具备设备管理器形状 | 加入 `KNOWN_MANAGERS`，并通过 `looksLikeDeviceManager` |
| 类名稳定但形状被拒绝，确实是我们要的目标 | 同时加入 `EXPLICIT_ANCHORS` |
| 类名只是短期混淆，实际功能已由 `DeviceListHook` 通过形状兜底 | 保持 SKIP，依赖指纹路径 |
| 旧版 R8 改名后指向无关类 | 保留 SKIP 日志以便版本对比 |
| 新出口属于扫描结果注入 | 优先考虑 `AddFlowHook` 或对应页面 Hook，不要硬塞进设备管理器名单 |

### 指纹路径为什么有时完全不启动？

如果 `sManagersHooked >= ENOUGH` 已经在 `KNOWN_MANAGERS` 循环结束时成立，`startFingerprinting()` 会直接返回。这是正常短路，不代表故障。只有当已知类别不够时才启用 `loadClass` 观察器。

### `ClassLoader#loadClass` 报 `框架未返回任何挂点` 怎么办？

这说明 `XposedBridge.hookAllMethods(ClassLoader.class, "loadClass", FINGERPRINT)` 返回空集合。常见原因是：

- Xposed/LSPosed 运行时版本差异。
- `loadClass` 在当前 ClassLoader 树上没有可挂重载。
- 框架内部做了 Hook 点隐藏或沙箱限制。

此时应保持 `sLoaderUnhooks` 为空引用，`install()` 仍然会通过 `ok(known-managers, ...)` 收尾，不会因为指纹失败导致整个模块崩溃。界面应显示 `HOOK_REPORT_FAIL`，提示使用者这是「备用发现路径不可用」，而不是「设备注入失败」。

### `sBusy` 是否会导致漏判？

`setBusy` 发生在通过粗筛和去重之后。如果同一次 `loadClass` 回调内的反射再次触发 `loadClass`，就会提前返回。这样做是为了安全：反射本身可能再次请求同一个类或关联类，如果不切断，可能无限消耗栈空间。

代价是同一轮反射过程中对兄弟类不再重复探测。由于 `sChecked` 已在设置忙标志前完成本次类名登记，重复触发不会被误判为「不同类」，因此整体行为是安全的降级。

### 如何通过报告快速判断状态？

| 期望结果 | 报告中对应的典型标记 |
|---|---|
| 已知锚点命中 | `OK registry::known-managers` 中方法数大于 0 |
| 旧锚点版本迁移 | `SKIP registry::_m_j.*` 带有形状不匹配详情 |
| 指纹探针未启动 | 缺少 `OK ClassLoader#loadClass :: 指纹观察中` |
| 框架不支持挂 `loadClass` | `FAIL ClassLoader#loadClass :: 框架未返回任何挂点` |
| 挂满后仍在运行 | `fingerprinting()` 仍为真，属于未达阈值或未调用卸载分支 |

**小节来源**
- [HookRegistry.java:78-190](file://app/src/main/java/com/mijia/devicesim/hook/HookRegistry.java#L78-L190)
- [HookUtil.java:34-221](file://app/src/main/java/com/mijia/devicesim/hook/HookUtil.java#L34-L221)
- [HookReport.java:20-127](file://app/src/main/java/com/mijia/devicesim/core/HookReport.java#L20-L127)
- [AddFlowHook.java:80-160](file://app/src/main/java/com/mijia/devicesim/hook/AddFlowHook.java#L80-L160)

## 结论

`HookRegistry` 用一种可观察、可降级、可回收的方式实现了版本自适应的 Hook 注册中心。

- 加速路径用 `KNOWN_MANAGERS` 做确定性命中，失败不抛错，只留 `SKIP`。
- 指纹路径用 `loadClass` 作短期探测器，只在未挂满时运行，挂满后立即卸载，避免常驻性能损耗。
- `worthChecking`、`sChecked`、`sBusy` 构成三层缓冲，把昂贵反射控制到最小范围。
- `managersHooked()` 和 `fingerprinting()` 为诊断页和集成测试提供了清晰的布尔与数值观测点。
- `EXPLICIT_ANCHORS` 明确标注那些形状规则过于保守、但确实需要直接挂的目标。
- 旧版混淆类名保留为兼容锚点，使每次升级都能输出可定位的迁移日志。

维护这份注册中心的最佳实践是：**能用稳定类名就登记 `KNOWN_MANAGERS`，只在选择性绕过形状校验时使用 `EXPLICIT_ANCHORS`，对类名不稳定的入口则交给指纹路径和相关扫描 Hook。** 这样既能获得最少的热路径开销，又能保证米家在升级过程中始终表现为一处报告变黄，而不是整个应用不可用。
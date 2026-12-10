# 新增 Hook 点标准流程

<cite>
**本文档引用的文件**
- [XposedEntry.java](file://app/src/main/java/com/mijia/devicesim/hook/XposedEntry.java)
- [HookRegistry.java](file://app/src/main/java/com/mijia/devicesim/hook/HookRegistry.java)
- [HookScout.java](file://app/src/main/java/com/mijia/devicesim/hook/HookScout.java)
- [HookSniper.java](file://app/src/main/java/com/mijia/devicesim/hook/HookSniper.java)
- [HookUtil.java](file://app/src/main/java/com/mijia/devicesim/hook/HookUtil.java)
- [DeviceListHook.java](file://app/src/main/java/com/mijia/devicesim/hook/DeviceListHook.java)
- [AddFlowHook.java](file://app/src/main/java/com/mijia/devicesim/hook/AddFlowHook.java)
- [CloudSyncGuard.java](file://app/src/main/java/com/mijia/devicesim/hook/CloudSyncGuard.java)
- [BleConnectStub.java](file://app/src/main/java/com/mijia/devicesim/hook/BleConnectStub.java)
- [CardMoreActionHook.java](file://app/src/main/java/com/mijia/devicesim/hook/CardMoreActionHook.java)
- [HomeAutoScanHook.java](file://app/src/main/java/com/mijia/devicesim/hook/HomeAutoScanHook.java)
- [HostApiPanelHook.java](file://app/src/main/java/com/mijia/devicesim/hook/HostApiPanelHook.java)
- [HookReport.java](file://app/src/main/java/com/mijia/devicesim/core/HookReport.java)
- [UiBackend.java](file://app/src/main/java/com/mijia/devicesim/ui/UiBackend.java)
- [GlobalSwitches.java](file://app/src/main/java/com/mijia/devicesim/ui/GlobalSwitches.java)
</cite>

## 目录

1. [引言](#引言)
2. [项目结构](#项目结构)
3. [核心组件](#核心组件)
4. [架构总览](#架构总览)
5. [详细组件分析](#详细组件分析)
6. [依赖关系分析](#依赖关系分析)
7. [性能考量](#性能考量)
8. [单测要求](#单测要求)
9. [UI 接入](#ui-接入)
10. [新增 Hook 点完整步骤模板](#新增-hook-点完整步骤模板)
11. [常见失败原因与排查](#常见失败原因与排查)
12. [结论](#结论)

## 引言

本仓库是一个通过 Xposed / LSPosed 注入米家 App（`com.xiaomi.smarthome`）的设备模拟器。开发者要新增一个 Hook 点时，最关键的约束是：**不能把米家版本升级写成“直接崩溃”**，而是要写成“这一条钩子黄掉、假设备暂时不出现”，并把原因写进 `HookReport`，让用户在界面上看到是哪一行失败。

围绕这条原则，整个 Hook 体系被拆成「入口分发 → 注册表 → 形状定位 → 侦察等待 → 狙击挂载」五段。文档面向想给米家添加新 HookPoint（hook point，挂点）的开发者，逐层说明：

- `XposedEntry` 如何根据包名分流到对应 Hook 实现类；
- `HookRegistry.register(...)` 实际实现的位置（当前代码已迁移为 `install` / `hook(...)` 方法族），以及命名约定；
- 「形状指纹（shape fingerprint）」定位法；
- `HookScout`（侦察）与 `HookSniper`（狙击）的职责划分；
- `defer` 延迟挂点机制；
- 单元测试与 UI 暴露方式。

术语统一使用代码里出现的 **HookPoint**、**shape（形状）**、**defer（延迟）**、**HookRegistry**。

## 项目结构

Hook 相关代码集中在 `app/src/main/java/com/mijia/devicesim/hook` 下，按职责分为四层：

| 层次 | 文件 | 职责 |
| --- | --- | --- |
| 入口与进程分发 | `XposedEntry.java` | 识别模块自身进程、万能遥控进程、小爱进程、米家目标进程，并装配各链路的 Hook |
| 注册调度 | `HookRegistry.java` | 已知类名直挂 + ClassLoader 形状嗅探（方案 6 版本自适应） |
| 形状定位 | `HookSniper.java` | 名字 → 名字+形状 → 纯形状三级解析，并报告命中方式 |
| 类加载侦察 | `HookScout.java` | 观察 `loadClass` / `findClass`，维护待挂队列与 TCA 仓库形状探测 |
| 安全壳 | `HookUtil.java` | 反射查找、去重安装、字段读写与调用封装 |

UI 侧通过 `UiBackend` 读取报告，通过 `GlobalSwitches` 暴露全局开关。

```mermaid
graph TB
    Entry["XposedEntry<br/>进程与 Hook 分发"] --> Registry["HookRegistry<br/>已知类名 + 指纹路径"]
    Entry --> Scout["HookScout<br/>loadClass 侦察"]
    Registry --> Sniper["HookSniper<br/>三级 shape 定位"]
    Scout --> Sniper
    Sniper --> Util["HookUtil<br/>反射与安全壳"]
    Sniper --> Report["HookReport<br/>OK / SKIP / FAIL"]
    Report --> Uib["UiBackend<br/>状态与报告"]
    Switches["GlobalSwitches<br/>全局开关弹窗"] --> Uib
```

**图示来源**
- [XposedEntry.java:1-110](file://app/src/main/java/com/mijia/devicesim/hook/XposedEntry.java#L1-L110)
- [HookRegistry.java:1-120](file://app/src/main/java/com/mijia/devicesim/hook/HookRegistry.java#L1-L120)
- [HookScout.java:1-90](file://app/src/main/java/com/mijia/devicesim/hook/HookScout.java#L1-L90)
- [HookSniper.java:1-80](file://app/src/main/java/com/mijia/devicesim/hook/HookSniper.java#L1-L80)
- [HookUtil.java:1-40](file://app/src/main/java/com/mijia/devicesim/hook/HookUtil.java#L1-L40)
- [HookReport.java:1-60](file://app/src/main/java/com/mijia/devicesim/core/HookReport.java#L1-L60)
- [UiBackend.java:1-40](file://app/src/main/java/com/mijia/devicesim/ui/UiBackend.java#L1-L40)
- [GlobalSwitches.java:1-40](file://app/src/main/java/com/mijia/devicesim/ui/GlobalSwitches.java#L1-L40)

**章节来源**
- [XposedEntry.java:1-216](file://app/src/main/java/com/mijia/devicesim/hook/XposedEntry.java#L1-L216)
- [HookRegistry.java:1-190](file://app/src/main/java/com/mijia/devicesim/hook/HookRegistry.java#L1-L190)

## 核心组件

### `XposedEntry`：模块入口与 Hook 分发

`XposedEntry` 实现了 `IXposedHookLoadPackage`，它是 `assets/xposed_init` 中登记的唯一入口。它不做业务逻辑，只做三件事：

1. **进程分流**：对模块自身进程调用 `hookSelf()`，做“自挂探针”；对 IR 远程控制进程只挂红外采集；对小爱语音进程挂文本捕获；其余全部交给目标米家进程。
2. **初始化底座**：`bootstrap(Context)` 初始化 `ModuleContext`、`ConfigRepository`、`DeviceStateStore`，并注册配置监听、HA 同步哨兵、语音命令执行等常驻能力。
3. **装配 HookChain**：依次调用 `HookScout.install`、`HookRegistry.install`、`DeviceListHook.install`，以及一系列场景、卡片、RN、BLE、门锁等 Hook 类。

其中 `handleLoadPackage` 中有一处关键设计：如果 `SimContextHolder.get()` 拿到的不是 `Application`（例如先通过 Instrumentation 注入再走这里），会再次触发 `HaUiSyncTrigger.install(application)`，保证生命周期链路不会漏掉。

**章节来源**
- [XposedEntry.java:22-110](file://app/src/main/java/com/mijia/devicesim/hook/XposedEntry.java#L22-L110)
- [XposedEntry.java:305-387](file://app/src/main/java/com/mijia/devicesim/hook/XposedEntry.java#L305-L387)

### `HookRegistry`：注册调度的两处位置

需要特别说明的是：仓库中并没有叫 `register(...)` 的方法，注册调度实现在两个位置：

| 方法 | 位置 | 语义 |
| --- | --- | --- |
| `install(XC_LoadPackage.LoadPackageParam)` | `HookRegistry` | 扫描 `KNOWN_MANAGERS`，用 `looksLikeDeviceManager(c)` 做双重校验，未通过的交给指纹路径 |
| `startFingerprinting()` | `HookRegistry` | 当已知类名未能挂满 `ENOUGH`（3 个）时，hook `ClassLoader.loadClass`，对新载入类做形状探测 |

`KNOW_MANAGERS` 中的字符串既是「已知锚点列表」，也是注册表的候选来源。`EXPLICIT_ANCHORS` 专门放行那些不需要走 `looksLikeDeviceManager` 强校验的直接锚点，例如首页卡片点击实现的 `DeviceManagerImpl` —— 这个类本身不带集合 getter，但它的 by-did 查询是补假设备的关键出口。

**章节来源**
- [HookRegistry.java:20-120](file://app/src/main/java/com/mijia/devicesim/hook/HookRegistry.java#L20-L120)

### `HookScout`：侦察兵

侦察兵的职责是「盯住类加载的那一刻，只做发现、不做挂载」。它 hook `ClassLoader.loadClass` 和 `BaseDexClassLoader.findClass`，在 `afterHookedMethod` 中完成三类工作：

1. **待挂名单派发**：优先检查 `sPending`，命中则整批执行并移除；
2. **包前缀粗筛**：仅关注 `WATCH` 里的四个包；
3. **深度形状探测**：对 `DEEP` 两个包下的顶层类做一次轻量反射，检测同时具备 `(String, Continuation)` 与 `(String, String, Continuation)` 形状的类，这类就是 TCA 能力仓库的候选。

`IN_PROBE` 这个 `ThreadLocal` 用于防止「反射触发类加载 → 又进入 PROBE 回调」的死循环。

**章节来源**
- [HookScout.java:1-90](file://app/src/main/java/com/mijia/devicesim/hook/HookScout.java#L1-L90)
- [HookScout.java:160-259](file://app/src/main/java/com/mijia/devicesim/hook/HookScout.java#L160-L259)

### `HookSniper`：狙击手与 shape 定位

狙击手负责把「目标描述」真正变成已挂上的 `Method` 数。它提供三个公开入口：

- `hook(loader, group, className, names, shape, nameRegex, callback)`
- `hook(loader, group, classNames[], names, shape, nameRegex, callback)`
- `hookOnClass(clazz, group, names, shape, nameRegex, callback)`
- `hookOptional(...)` / `hookDeferred(...)` 系列用于可缺失或插件 dex 的目标

三级解析链在 `resolve(...)` 中完成：

| 级别 | 匹配条件 | 返回值 |
| --- | --- | --- |
| 名字 + 形状 | 类名对 + 方法名对 + 参数/返回类型符合 `Shape` | `"名字+形状"` 或 `"名字+形状（部分重载）"` |
| 名字 | 方法名在但参数变了，退回全挂，让回调运行时分派 | `"名字（形状已变，全挂；实际 …）"` |
| 形状 | 连方法名都换，按「参数个数 + 参数类型 + nameRegex」扫描 | `"形状"` 或 `"形状+模式"` |

`Shape.matches(Method)` 会把参数类型转成 `getSimpleName()` 做字符串比对；对于 Kotlin 协程的 `Continuation` 做了特殊处理：实测混淆后参数类型是 `cy5`，所以不走类名直比，而是沿接口/父类递归寻找带 `resumeWith(Object)` 接口的类，深度上限 6。

`mount(...)` 决定报告级别：有命中记 OK，命中但已挂过记 SKIP，无命中且无兜底记 FAIL，并把本类方法形状摘要写进 detail，方便下次照着改常量。

**章节来源**
- [HookSniper.java:1-130](file://app/src/main/java/com/mijia/devicesim/hook/HookSniper.java#L1-L130)
- [HookSniper.java:280-400](file://app/src/main/java/com/mijia/devicesim/hook/HookSniper.java#L280-L400)
- [HookSniper.java:401-530](file://app/src/main/java/com/mijia/devicesim/hook/HookSniper.java#L401-L530)

### `HookUtil`：安全壳

`HookUtil` 承担所有会被外部修改反射的操作风险隔离：

| 方法 | 用途 |
| --- | --- |
| `findClassQuiet(name, loader)` | 查找类并用 `sClassCache` 缓存结果 |
| `hookMethod(group, clazz, methodName, callback, ...paramTypes)` | 先精确签名挂，失败退化为按名全挂，再失败才 FAIL |
| `hookAllByName(group, clazz, methodName, callback)` | 沿继承链逐个 `hookMethod` |
| `hookByClassName(group, loader, className, methodName, callback, ...paramTypes)` | 找不到类只记 SKIP |
| `readFieldQuiet(...)` / `setFieldQuiet(...)` | 带 `ReflectFields` 否定缓存的字段读写 |
| `invokeQuiet(receiver, clazz, methodName, paramTypes, args)` | 找到即调、找不到返回 null |
| `shortMsg(Throwable)` | 截断到 200 字符的异常信息 |

**章节来源**
- [HookUtil.java:1-95](file://app/src/main/java/com/mijia/devicesim/hook/HookUtil.java#L1-L95)
- [HookUtil.java:96-221](file://app/src/main/java/com/mijia/devicesim/hook/HookUtil.java#L96-L221)

## 架构总览

下面这张图把“从包名到最终 Hook”的完整链路串起来。注意 `HookRegistry` 与 `HookScout` 都会挂 `ClassLoader.loadClass`，前者只在不足 3 个管理器时启动，后者始终常驻直到主动停止。

```mermaid
sequenceDiagram
    participant Xepo as "XposedBridge"
    participant Entry as "XposedEntry"
    participant Scout as "HookScout"
    participant Reg as "HookRegistry"
    participant Sniper as "HookSniper"
    participant Report as "HookReport"

    Xepo->>Entry: handleLoadPackage(Lpparam)
    Entry->>Scout: install(lpparam)
    Entry->>Reg: install(lpparam)
    Reg->>Reg: 遍历 KNOWN_MANAGERS
    alt 数量 < ENOUGH
        Reg->>Xepo: hookAllMethods(ClassLoader, loadClass)
    end
    Note over Entry,Xepo: defer() 的 Runnable 由 scheduleDeferred 延后执行

    Xepo->>Scout: afterHookedMethod(loadClass)
    Scout->>Sniper: await(className, watcher)
    Sniper->>Sniper: hook(...)
    Sniper->>Sniper: resolve(names, shape, nameRegex)
    Sniper->>Xepo: hookMethod(Method, callback)
    Sniper->>Report: ok / skip / fail
    Entry->>Report: publishSoon()
    Report-->>Scout: snapshotJson()
```

**图示来源**
- [XposedEntry.java:40-110](file://app/src/main/java/com/mijia/devicesim/hook/XposedEntry.java#L40-L110)
- [HookRegistry.java:100-140](file://app/src/main/java/com/mijia/devicesim/hook/HookRegistry.java#L100-L140)
- [HookScout.java:160-210](file://app/src/main/java/com/mijia/devicesim/hook/HookScout.java#L160-L210)
- [HookSniper.java:175-245](file://app/src/main/java/com/mijia/devicesim/hook/HookSniper.java#L175-L245)
- [HookReport.java:80-127](file://app/src/main/java/com/mijia/devicesim/core/HookReport.java#L80-L127)

## 详细组件分析

### 形状指纹定位法：为什么不用硬编码字节码偏移

「形状指纹」的核心思想是：**用方法签名加参数类型作为稳定特征，而不是记录 .dex 里的字节偏移**。理由有三：

1. **R8 只改名称不改签名语义**。把 `Foo#OooO0OO(String, Continuation)` 改成 `Bar#xzz(int, Object)` 时，只要参数个数、顺序、是否 `Continuation` 没变，`Shape.matches` 仍能认出来；
2. **回退链天然容错**。即使 shape 全部失败，还有「名字全挂」和「形状+nameRegex」两条后路，`describe(...)` 会把本类方法形状一并写入 report，下次升级可以直接照着改常量；
3. **卸载成本可控**。`HookRegistry.startFingerprinting()` 一旦 `sManagersHooked >= ENOUGH`，就会调用 `stopFingerprinting()` 摘掉 `loadClass` 钩子，不给米家留常驻开销；`HookScout` 也有 `MAX_PROBE = 20000` 的总量上限与 `DEEP_MAX = 600` 的形状探测上限。

`Shape` 类的典型构造方式是 `Shape.of("ReturnType", "P1", "P2")`：返回类型传 `null` 表示不看返回类型，空参数组表示无参方法，任意参数用 `Shape.anyArgs(ret)`。

```mermaid
flowchart TD
    Start(["解析目标"]) --> FindClass["HookUtil.findClassQuiet"]
    FindClass --> Found{"类是否已加载"}
    Found -->|否| Await["HookScout.await 登记"]
    Await --> Return0["返回 0，稍后重新跑"]
    Found -->|是| Resolve["HookSniper.resolve"]
    Resolve --> ByName["按 names 查同名方法"]
    ByName --> NameEmpty{"是否有同名方法"}
    NameEmpty -->|是| ShapeMatch["按 Shape.matches 过滤"]
    ShapeMatch --> Hit{"命中非空"}
    Hit -->|是| Mount["hookHits → hookOnce"]
    Hit -->|否| BackToName["退回按名全挂"]
    BackToName --> ReportA["报告：名字（形状已变）"]
    NameEmpty -->|否| ScanShape["allDeclared 按形状扫描"]
    ScanShape --> HasPattern{"是否有 nameRegex"}
    HasPattern -->|是| ReportB["报告：形状+模式"]
    HasPattern -->|否| ReportC["报告：形状"]
    Mount --> Done(["返回挂上数量"])
```

**图示来源**
- [HookSniper.java:175-245](file://app/src/main/java/com/mijia/devicesim/hook/HookSniper.java#L175-L245)
- [HookSniper.java:246-320](file://app/src/main/java/com/mijia/devicesim/hook/HookSniper.java#L246-L320)
- [HookSniper.java:370-400](file://app/src/main/java/com/mijia/devicesim/hook/HookSniper.java#L370-L400)
- [HookUtil.java:32-95](file://app/src/main/java/com/mijia/devicesim/hook/HookUtil.java#L32-L95)

**章节来源**
- [HookRegistry.java:1-120](file://app/src/main/java/com/mijia/devicesim/hook/HookRegistry.java#L1-L120)
- [HookScout.java:1-90](file://app/src/main/java/com/mijia/devicesim/hook/HookScout.java#L1-L90)
- [HookSniper.java:1-130](file://app/src/main/java/com/mijia/devicesim/hook/HookSniper.java#L1-L130)

### HookScout 与 HookSniper 的职责边界

| 维度 | `HookScout`（侦察） | `HookSniper`（狙击） |
| --- | --- | --- |
| 是否挂载 | 绝不 | 唯一挂载方 |
| 触发时机 | `loadClass` / `findClass` after | 被显式调用或 `await` 回调 |
| 输入 | `Class<?>` 实例 | 类名、类实例、方法名数组、`Shape`、`nameRegex` |
| 输出 | 派发 `Watcher.onLoaded`、记录疑似仓库报告 | `int` 挂上数量 + `HookReport` 行 |
| 防御手段 | `IN_PROBE` 防递归、`sSeen` 去重、包前缀白名单 | `sHooked` 按 `类#方法/参数@回调类` 去重、`hookOnce` 保护 |
| 生命周期 | 随进程常驻，可通过 `stop()` 收工 | 一次性任务，无全局常驻态 |

`HookScout` 里的 `Watched` / `await` 是一对注册-触发关系：`await(className, watcher)` 把同一个类名的多个 `Watcher` 收集到 `ArrayList` 中，`deliver(...)` 整批执行，避免重复触发。

**章节来源**
- [HookScout.java:90-160](file://app/src/main/java/com/mijia/devicesim/hook/HookScout.java#L90-L160)
- [HookScout.java:201-259](file://app/src/main/java/com/mijia/devicesim/hook/HookScout.java#L201-L259)
- [HookSniper.java:370-530](file://app/src/main/java/com/mijia/devicesim/hook/HookSniper.java#L370-L530)

### defer 延迟挂点

页面级挂点不能放在 `handleLoadPackage` 顶部直接 `install(...)`，因为这时很多 Activity/ViewModel 还没进内存，`Class.forName` 会失败。解决方案分两层：

**第一层：类尚未加载时用 `HookScout.await`。**
`HookSniper.hook(...)` 内部先 `HookUtil.findClassQuiet(className, loader)`；失败就调用 `HookScout.await(className, c -> mount(...))`，并把日志写进 `HookReport.skip`。这是「类延迟」问题。

**第二层：类已加载但仍需首帧之后。**
`XposedEntry` 用私有 `defer(Runnable)` 把所有页面级 `install(...)` 装进 `sDeferred` 列表，再由 `scheduleDeferred(process)` 在一个后台线程 `mijia-hook-defer` 里睡 `DEFERRED_INSTALL_DELAY_MS`（1200ms）后 `runAll(sDeferred)` 执行；诊断探针单独走 `sProbes`，额外多睡 `PROBE_INSTALL_DELAY_MS`（8000ms）。

`runAll` 的做法很关键：先锁内复制整份列表并 `list.clear()`，再在线程外逐个 `r.run()` 并 try-catch。这样既避免互相阻塞，也让单个延迟 Hook 失败不会打断后续 Hook，同时每次成功后都调一次 `publishSoon()`，保证界面实时刷新。

```mermaid
stateDiagram-v2
    [*] --> 登记 : defer(InstallRunnable)
    登记 --> 排队 : 加入 sDeferred / sProbes
    排队 --> 首次延时 : scheduleDeferred 主线程退出
    首次延时 --> 执行 : 后台线程 sleep 1.2s
    执行 --> 发布 : runAll 后 publishSoon()
    发布 --> 探针延时 : 可选挂 8s
    探针延时 --> 探针执行 : runAll(sProbes)
    探针执行 --> [*]
```

**图示来源**
- [XposedEntry.java:232-304](file://app/src/main/java/com/mijia/devicesim/hook/XposedEntry.java#L232-L304)

**章节来源**
- [XposedEntry.java:100-145](file://app/src/main/java/com/mijia/devicesim/hook/XposedEntry.java#L100-L145)
- [XposedEntry.java:232-304](file://app/src/main/java/com/mijia/devicesim/hook/XposedEntry.java#L232-L304)
- [HookSniper.java:175-245](file://app/src/main/java/com/mijia/devicesim/hook/HookSniper.java#L175-L245)

### HookReport 报告体系

每条 Hook 行为都会产生一条 `Row`：`group`、`target`、`status`、`detail`、`ts`。`status` 只有三个取值：`OK`、`SKIP`、`FAIL`。快照 JSON 会带上：

- `process`：进程名；
- `moduleVersion`：当前 apk 版本名；
- `capturedAt`：快照时间；
- `configSource` / `configDevices` / `injectDevices` / `injectEnabled`：米家侧读到什么；
- `requestedModel`：正在进行的添加流程型号；
- `rows`：所有 Hook 行数组。

注意 `snapshotJson` 内部 `try { } catch { return "{}"; }`：即使取版本名抛异常也不会影响报告产出。`count(status)` 供界面统计各级数量。

**章节来源**
- [HookReport.java:1-127](file://app/src/main/java/com/mijia/devicesim/core/HookReport.java#L1-L127)

## 依赖关系分析

Hook 层内部存在清晰的单向依赖：入口 → 注册表/侦察 → 狙击 → 安全壳，无反向引用。`UiBackend` 与 `GlobalSwitches` 只读 Hook 产出的报告，不进入 `hook` 包。

```mermaid
graph LR
    XposedEntry --> DeviceListHook
    XposedEntry --> HookScout
    XposedEntry --> HookRegistry
    XposedEntry --> SceneConfigHook
    XposedEntry --> AddFlowHook
    XposedEntry --> CardMoreActionHook
    XposedEntry --> HostApiPanelHook
    XposedEntry --> CloudSyncGuard
    XposedEntry --> BleConnectStub
    XposedEntry --> HomeAutoScanHook
    HookRegistry --> DeviceListHook
    HookScout --> HookSniper
    HookSniper --> HookUtil
    HookSniper --> HookReport
    UiBackend --> HookReport
    GlobalSwitches --> UiBackend
```

**图示来源**
- [XposedEntry.java:40-216](file://app/src/main/java/com/mijia/devicesim/hook/XposedEntry.java#L40-L216)
- [HookRegistry.java:100-140](file://app/src/main/java/com/mijia/devicesim/hook/HookRegistry.java#L100-L140)
- [HookScout.java:160-210](file://app/src/main/java/com/mijia/devicesim/hook/HookScout.java#L160-L210)
- [HookSniper.java:175-245](file://app/src/main/java/com/mijia/devicesim/hook/HookSniper.java#L175-L245)
- [UiBackend.java:1-40](file://app/src/main/java/com/mijia/devicesim/ui/UiBackend.java#L1-L40)
- [GlobalSwitches.java:1-40](file://app/src/main/java/com/mijia/devicesim/ui/GlobalSwitches.java#L1-L40)

**章节来源**
- [XposedEntry.java:40-216](file://app/src/main/java/com/mijia/devicesim/hook/XposedEntry.java#L40-L216)

## 性能考量

Hook 体系对性能的几处刻意优化值得新建 Hook 时保持一致：

| 优化点 | 位置 | 效果 |
| --- | --- | --- |
| 已知类名直挂 | `HookRegistry.install` | 正常版本零反射、零分支，一次命中 |
| 指纹路径自动摘除 | `stopFingerprinting()` | 达到 `ENOUGH=3` 后立即 unhook |
| 前缀粗筛不反射 | `worthChecking` | 所有判断都是字符串比较 |
| 类加载去重 | `sBusy` / `sSeen` | 同一类不重复探测 |
| 反射探测上限 | `MAX_PROBE=20000`、`DEEP_MAX=600` | 防止内存被刷爆 |
| 形状探测限顶层类 | `deepWanted` 排除 `$` | 少一半反射 |
| 方法缓存 | `HookUtil.sClassCache`、`sMethodCache` | 反复反射不再堆栈 |
| 字段否定缓存 | `ReflectFields.isMissing` | 不存在字段不再抛异常 |
| 延迟组独立线程 | `scheduleDeferred` 的后台线程 | 不在主线程拖首屏 |

另外，`runAll` 中每个 `r.run()` 都 try-catch，确保某个延迟 Hook 抛异常不会影响同批次其他 Hook。

[本节提供通用指导，不直接分析具体源码片段]

## 单测要求

项目中已有稳定的单测组织方式，可以按这套方式扩展新 Hook 点的测试覆盖。

### 纯逻辑部分必须落到 `app/src/test/java`

现有测试覆盖了桥接层、泛化逻辑、订单、语音等纯 Java 逻辑，例如 `VoiceTextTest`、`VoiceCsvTest`、`FanAutoCodeTest`、`GearSlotsTest`、`IrCommandTest`、`EnumOnOffTest`、`CaseParamsTest` 等。这些测试的特点是：

- 不使用 Android framework；
- 用 JUnit 的 `@Test`、`assertEquals`、`assertTrue`、`assertNotEquals`、`assertFalse`；
- 直接断言方法返回值与边界情况，如空对象、空字符串、默认值。

因此，任何 Hook 点内部的**转换规则、状态机决策、数据映射、序列号生成等纯逻辑**，都应从 Hook 类中抽到独立工具类或静态方法，然后放到 `app/src/test/java/<对应包>/...Test.java` 下覆盖：

- 正向用例；
- 空值与空集合；
- 默认行为；
- 参数越界、非法枚举。

### Hook 相关逻辑的验证方式

Hook 相关逻辑无法脱离米家进程做端到端测试，因此项目采用「间接断言」的方式：

1. **Hook 路径**：通过 `HookReport.snapshotJson()` 拿到 status 与 detail，确认是 `OK`、`SKIP` 还是 `FAIL`。`HookReport.count(OK/SKIP/FAIL)` 可直接计数；
2. **边界条件**：`Shape.matches` 的行为（返回类型为 `Object` 视为宽松、Continuation 按接口结构识别）应单独测试，可用 Mock 的 `Method` 做对照；
3. **反射安全壳**：`ReflectFieldsTest` 已示范如何用测试验证字段查找的短路逻辑，新建 Hook 若引入新的字段访问，也应仿照这种风格追加用例。

### 建议的单测清单

- [ ] 新增 Hook 点对 `HookReport` 打出的 status 是否符合预期；
- [ ] 目标类名变化时，shape/nameRegex 降级是否正确；
- [ ] `await` 延迟路径在类之后才加载时仍会命中；
- [ ] `defer` 路径不会因为 `Runnable` 抛异常而中断后续 Hook；
- [ ] `hookOptional` 在方法被删除时只记 `SKIP` 不影响体检红线；
- [ ] `hookDeferred` 在主 dex 为空壳时能登记并重试。

**章节来源**
- [HookReport.java:80-127](file://app/src/main/java/com/mijia/devicesim/core/HookReport.java#L80-L127)
- [HookSniper.java:100-175](file://app/src/main/java/com/mijia/devicesim/hook/HookSniper.java#L100-L175)
- [HookUtil.java:96-180](file://app/src/main/java/com/mijia/devicesim/hook/HookUtil.java#L96-L180)

## UI 接入

### `UiBackend`：读取 Hook 报告的唯一渠道

`UiBackend` 是界面这一侧的公共底座，所有「真实生效」的判断都来自 Hook 进程经 Provider 回写的报告，界面不猜：

| 方法 | 作用 |
| --- | --- |
| `ensure(ctx)` / `config()` / `save()` / `revert()` | 配置缓存初始化与保存 |
| `moduleActive()` | 模块是否在「本模块自己的作用域」内成功自挂 |
| `providerAlive(ctx)` | Provider 是否可达 |
| `wakeHost(ctx)` | 通知 Host 进程重新读配置 |
| `hostReport(ctx)` | 解析 `configSource`、`moduleVersion`、`injectDevices`、`injectEnabled`、`process` |
| `hostStatus(ctx)` | 组合后的可读状态文案 |
| `hostInjected(ctx)` | 以 report 为准判断是否真的被钩住 |
| `localStatus(ctx)` | 本地 side 的配置来源与设备数 |

特别注意 `hostInjected(ctx)` 的实现逻辑：如果 `moduleVersion` 无法获取就认为「可能有效」（兼容测试环境），否则必须与 report 中的版本号完全一致才算注入成功。这与 `moduleActive()` 是两个不同信号 —— `moduleActive()` 只能说明框架给模块自己下了钩子，而 Hook 点是在米家进程里生效的，两者不能混用。

**章节来源**
- [UiBackend.java:24-140](file://app/src/main/java/com/mijia/devicesim/ui/UiBackend.java#L24-L140)
- [UiBackend.java:201-316](file://app/src/main/java/com/mijia/devicesim/ui/UiBackend.java#L201-L316)

### `GlobalSwitches`：全局开关弹窗

`GlobalSwitches.show(Activity act, Runnable onSaved)` 负责展示 8 个全局开关的弹窗。其内部维护了 `names[]`、`descs[]` 与 `state[]` 三组并列数组，分别对应 `SimConfig` 中的字段。保存时会按序写回 `cfg.realDeviceBinding`、`cfg.cloudGuard`、`cfg.scanInjection`、`cfg.persistState`、`cfg.verboseLog`、`cfg.probesEnabled`、`cfg.passwordBypass`、`cfg.autoLaunchHome`，然后调用 `UiBackend.save(act, cfg)`。

新增功能开关的标准做法：

1. 在 `SimConfig` 上新增布尔字段；
2. 在 `GlobalSwitches` 的 `names[]` / `descs[]` / `state[]` 三处各插一行，保持索引一致；
3. 保存分支里写回字段；
4. 在 Hook 实现类里读取该字段，决定是执行 Hook 逻辑还是跳过。

注意弹窗中有一条提示：`probesEnabled` 的变化需要重启小爱 / 米家才生效，因为它在进程启动时才装配诊断探针。

**章节来源**
- [GlobalSwitches.java:40-150](file://app/src/main/java/com/mijia/devicesim/ui/GlobalSwitches.java#L40-L150)

### 菜单与入口

Hook 点的可见性通常由 `GlobalSwitches` 的统一弹窗承载；`UiBackend.hostStatus()` 输出的一整段文案是用户在「关于 / 体检」页看到的 Hook 侧真相。新增 Hook 后，务必确认：

- `HookReport` 中新增了明确 `group` 与 `target` 的行，否则界面上看不到这条线；
- 如果是可选能力，优先使用 `HookSniper.hookOptional(...)`，避免体检页出现红色。

[本节描述接入惯例，不涉及具体代码改动]

## 新增 Hook 点完整步骤模板

假设你要新增一个 HookPoint，目标是拦截某个米家方法。请按以下步骤执行：

### 第一步：确定目标

- 目标类名（可能是 `com.xiaomi.smarthome.*`，也可能是 R8 短包 `_m_j.xxx`）；
- 方法名或至少方法形状（返回类型 + 参数简单类名）；
- 是否需要 `nameRegex` 兜底（例如 `"[oO0]{6,9}"` 限制混淆名长度）；
- 是否可缺失：版本演进导致接口删除时用 `hookOptional`；

### 第二步：创建 Hook 实现类

建议新建一个 `xxxHook.java`，遵循已有命名约定：

- 类名以 `Hook` 结尾（如 `DeviceListHook`、`SceneConfigHook`、`CardMoreActionHook`）；
- 提供一个 `install(XC_LoadPackage.LoadPackageParam lpparam)` 静态方法作为装配入口；
- 内部用一个 `GROUP` 常量作为 `group`，保证 `HookReport` 分组聚合；
- 优先使用 `HookSniper.Shape.of(...)` 描述期望签名，而非死方法名；
- 所有 Hook 动作统一走 `HookSniper` / `HookUtil`，不要在 Hook 实现里直接抛异常。

### 第三步：选择挂载方式

| 情况 | 推荐 API |
| --- | --- |
| 类一定已加载 | `HookSniper.hook(loader, GROUP, class, names, shape, regex, cb)` |
| 一个逻辑可能落在多个类名上 | `HookSniper.hook(loader, GROUP, classNames[], names, shape, regex, cb)` |
| 已有 `Class<?>`（实现类通过反射获得） | `HookSniper.hookOnClass(clazz, GROUP, names, shape, regex, cb)` |
| 方法可能被删 | `HookSniper.hookOptional(...)` |
| 目标在插件 dex | `HookSniper.hookDeferred(...)` |
| 已由外层选好 `Method` | `HookSniper.hookResolved(method, cb)` |
| 只需要按名全挂并退化 | `HookUtil.hookMethod(...)` / `hookAllByName(...)` |
| 找不到类只记 SKIP | `HookUtil.hookByClassName(...)` |

### 第四步：处理延迟

- 如果目标类可能在 `install` 时被加载：直接用 `HookSniper.hook(...)`，它会内部走 `HookScout.await`，`HookReport` 会记 `skip(...)` 并写明「类尚未加载，已交侦察兵等待（加载后自动挂）」；
- 如果类已加载，但需要首帧之后（Activity/ViewModel）：在 `XposedEntry` 中用 `defer(() -> XxxHook.install(lpparam))` 包裹；
- 如果是诊断探针类：改用 `deferProbe(() -> ...)`, 8 秒后再执行；
- 如果目标仅在插件 dex 中，且主 dex 可能有同名占位类：用 `hookDeferred`，内部会自动登记同名类再次加载后重试。

### 第五步：注册

在 `XposedEntry.handleLoadPackage(...)` 的「米家目标进程」分支里调用 `XxxHook.install(lpparam)`。需要首帧之后再挂载的统一放进 `defer(...)` / `deferProbe(...)`，其余紧跟在 `HookRegistry.install`、`DeviceListHook.install` 之后。

参考现有注册的写法，比如：

- `CloudSyncGuard.install(...)` 直接挂 `setDids`；
- `AddFlowHook.install(...)` 挂扫描与页面生命周期；
- `BleConnectStub.install(...)` 挂 BLE 连接桩；
- `HomeAutoScanHook.install(...)` 挂家庭模型解析；
- `HostApiPanelHook.install(...)` 挂 Host API 属性读写；
- `CardMoreActionHook.install(...)` 挂插件回调。

### 第六步：写出报告

每个 Hook 点必须写报告，哪怕失败。可用的三条语句是：

- `HookReport.ok(group, target, detail)` —— 成功；
- `HookReport.skip(group, target, detail)` —— 本次跳过；
- `HookReport.fail(group, target, detail)` —— 失败。

`detail` 里尽量给出人类可读原因，例如 `'形状已变，实际 Foo(String, int)->void'`。这样升级后用户打开界面就能看出这次是靠名字还是靠形状活下来的。

### 第七步：单元测试

- 纯逻辑部分抽到工具方法，写进 `app/src/test/java` 对应包下的 `*Test.java`；
- Hook 路径行为通过 `HookReport.count(status)` 或 `snapshotJson().getJSONObject("rows")` 断言；
- 边界条件：null Loader、null className、空 names、空 shape、空 nameRegex、重复调用、类加载后延迟命中；
- `Shape.matches` 的正反例单独覆盖。

### 第八步：运行校验

运行时的核验顺序应为：

1. 打开底部「更多」→「关于 / 体检 / 调试」页，确认 `UiBackend.hostReportLine(ctx)` 输出的 `HOOK_HIT` 行没有新增 `FAIL`；
2. 核对 `configSource` / `injectDevices` / `injectEnabled` / `process` 是否合理；
3. 对比 `UiBackend.localStatus(ctx)` 与 `hostStatus(ctx)`，确认两侧数据来源一致；
4. 如果是可选 Hook，确认没有红色，且 `HookReport` 中是 `SKIP`；
5. 如果是延迟 Hook，确认延迟 1.2 秒 / 8 秒后报告被刷新。

**章节来源**
- [XposedEntry.java:40-216](file://app/src/main/java/com/mijia/devicesim/hook/XposedEntry.java#L40-L216)
- [HookSniper.java:175-400](file://app/src/main/java/com/mijia/devicesim/hook/HookSniper.java#L175-L400)
- [HookUtil.java:96-180](file://app/src/main/java/com/mijia/devicesim/hook/HookUtil.java#L96-L180)
- [HookReport.java:60-127](file://app/src/main/java/com/mijia/devicesim/core/HookReport.java#L60-L127)
- [UiBackend.java:201-316](file://app/src/main/java/com/mijia/devicesim/ui/UiBackend.java#L201-L316)

## 常见失败原因与排查

### 1. 作用域未勾选

**症状**：`UiBackend.moduleActive()` 永远返回 false，`ActivationProbe` 的 probe 方法没被接管，宿主报告里没有 process 字段。

**原因**：LSPosed 的作用域里没有勾选模块自身（`xposed_scope` 第二项）或目标包。

**排查**：查看 `XposedEntry.hookSelf()` 的 catch 分支——它吞掉了异常并留下 `isActive()` 为 false 的真实结果；`UiBackend.moduleActive()` 只是透传这个探针值。

### 2. 目标类未加载

**症状**：`HookReport` 里出现 `target: <类名>, status: SKIP, detail: 类尚未加载，已交侦察兵等待（加载后自动挂）`。

**原因**：`HookSniper.hook(...)` 在 `HookUtil.findClassQuiet` 阶段拿不到类。

**排查**：
- 如果是页面类，这是预期行为，等待 `HookScout.PROBE` 的 `onLoaded` 回调即可；
- 如果长时间没有 OK，检查类名拼写与 `Classloader` 是否来自 `lpparam.classLoader`；
- 若是插件 dex 目标，改用 `hookDeferred`，它会登记同名类再次加载后重试。

### 3. 反射失败

**症状**：报告中出现 `FAIL`，detail 里有 `NoSuchMethodException`、`NoSuchFieldException`、`ClassNotFoundException` 或混淆类不可访问的信息。

**原因**：`findAndHookMethod` 参数类型与运行时不一致，或字段名变化。

**排查**：
- `HookUtil.hookMethod` 已自动退化到 `hookAllByName`，先看 detail 是否为 `按名全挂 N 个重载（原精确签名失败: …）`；
- 若无重载匹配，会落 `HookReport.fail` 并把 `HookUtil.shortMsg(t)` 截断后写入；
- 字段读写应一律走 `readFieldQuiet` / `setFieldQuiet`，不要裸 `getField(...).get(...)`；
- 如果频繁出现 `NoSuchField`，注意 `ReflectFields` 的否定缓存已经生效，不要把 NoSuchField 当作正常分支。

### 4. 形状误判

**症状**：`HookReport` 出现 `fail(...)，没有方法符合形状；本类方法形状: Foo(a, b)->C; Bar(x)->Y; …`。

**原因**：`Shape.matches` 的参数数量或对 `Continuation` 的结构识别不符合新版本。

**排查**：
- 优先加 `nameRegex` 收窄范围，避免把整个类的所有 `(String, Continuation)` 查询都挂上；
- 若 method 名字保留但参数增加，`resolve` 会退回「名字全挂」并自动把实际形状写进 report，下一次直接据此修改 `Shape` 常量；
- `Continuation` 的特殊处理只认带 `resumeWith(Object)` 的接口，不要假定简单类名一定是 `Continuation`。

### 5. 重复挂载

**症状**：同一方法被两个 Hook 竞争，导致其中一个的应答层被静默丢弃，从而出现 `callSmartHomeAPI=0` 之类的后端现象。

**原因**：`HookSniper.hookOnce` 的去重键是 `类#方法名/参数数@回调类名`。

**排查**：确保两个用途不同的 Hook 传入不同的 `XC_MethodHook` 实例；匿名回调类名由声明处决定，因此不同声明处的同名匿名类也能互斥。

### 6. 延迟 Hook 被中断

**症状**：部分 `defer(...)` 没有执行。

**原因**：`scheduleDeferred` 使用的是后台守护线程，理论上不会被主线程阻塞；但如果 `runAll` 中的某条 `Runnable` 抛出异常，**只有这一条会被跳过**，其余继续执行。

**排查**：检查 `HookReport` 中 `entry.deferred` 行的 detail，确认返回数量与实际 `defer()` 数量是否一致。

### 7. 诊断探针开关无效

**症状**：开了 `probesEnabled` 但诊断 Hook 没有挂。

**原因**：`XposedEntry` 只在 `bootstrap` 之前评估 `ConfigRepository.current().probesEnabled`，而探针的装配在 `deferProbe` 之后 8 秒才真正执行。

**排查**：保存后需在底部「更多」页重启小爱 / 米家，并在下次启动时观察 `entry.probes` 行。

**章节来源**
- [XposedEntry.java:305-387](file://app/src/main/java/com/mijia/devicesim/hook/XposedEntry.java#L305-L387)
- [HookUtil.java:32-180](file://app/src/main/java/com/mijia/devicesim/hook/HookUtil.java#L32-L180)
- [HookSniper.java:370-530](file://app/src/main/java/com/mijia/devicesim/hook/HookSniper.java#L370-L530)
- [UiBackend.java:100-240](file://app/src/main/java/com/mijia/devicesim/ui/UiBackend.java#L100-L240)

## 结论

给米家新增 HookPoint 的标准流程可以概括为一句：**「用 shape 锁定，用 report 解释，用 scout/sniper 解决延迟，用 defer 解决首帧。」**

具体落地要点：

1. Hook 注册入口统一通过 `XposedEntry.handleLoadPackage` → `XxxHook.install(lpparam)`，不再新增散落的 `register` 调用点；
2. 类名/方法名必须允许「升级后改名」，能用 `Shape` 就别硬抄签名；
3. `HookScout` 与 `HookSniper` 分工清晰：前者只负责发现与派发，后者负责三级解析与去重挂载；
4. 页面级挂点必须包进 `defer(() -> ...)`，诊断探针用 `deferProbe(() -> ...)`；
5. 每一行 Hook 行为都要落 `HookReport`，三种状态都有含义，界面只读不编；
6. 纯逻辑进 `app/src/test/java`，Hook 相关逻辑通过 `HookReport` 的 status/detail 与 shape 边界用例一起验证；
7. 能力对外只经过 `UiBackend` 与 `GlobalSwitches`，新增开关同步维护 `names` / `descs` / `state` 三组数组。

按这份模板落地，可以在米家任何一次升级后，仅凭 `HookReport` 的 detail 与 `describe(clazz)` 输出，快速知道是改了类名、加了参数、换了方法名，还是类根本还没加载。

[本节为总结，不直接分析具体源码文件]

## v510 修订：v502–v510 的增补（2026-12-10 手工补写）

> 本节由维护者手工补写，不是 Qoder 自动导出内容。导出基准为 `ba9275b`（v499），此处按 v510 代码现状补齐 v502–v510 的缺口。引用行号以提交 `459fcac` 为准。

v508 起，回调反射不再各写一份。挂新 hook 时按这个顺序：

1. **找挂点**：仍按形状指纹（`HookRegistry` / `HookScout` / `HookSniper`）定位，不写死混淆名。
2. **判回调**：`boolean ok = Reflect.hasInvoke(callback);`（[Reflect.java:22](file://app/src/main/java/com/mijia/devicesim/core/Reflect.java#L22)）
3. **执行回调**：`Reflect.invoke(callback, args...)`，返回 true / false；异常在内部吞掉，按「未接住」处理即可（[Reflect.java:37](file://app/src/main/java/com/mijia/devicesim/core/Reflect.java#L37)）。
4. **枚举可挂方法**：`Method[] ms = Reflect.hookable(SomeClass.class);` 已过滤 static / synthetic / bridge，直接遍历挂（[Reflect.java:55](file://app/src/main/java/com/mijia/devicesim/core/Reflect.java#L55)）。

它替代掉的旧样板是 8 行 `getMethod("invoke") → setAccessible(true) → invoke(...)` + try/catch，一个 hook 点一份、一共 9 份。

两条 v509 的收尾约定同样适用于新页面：

- 注册在 Activity / 页面里的延迟任务，在 `onDestroy` 里 `removeCallbacksAndMessages(null)` 取消；一次性 lambda 不能只靠「下次进来重置」兜底。
- 列表整体换数据用 `notifyDataSetChanged()`，只有选择态变化用 `notifyItemRangeChanged(0, adapter.getItemCount())`，避免整表重绘。

**v510 增补来源**
- [Reflect.java:22](file://app/src/main/java/com/mijia/devicesim/core/Reflect.java#L22)
- [Reflect.java:37](file://app/src/main/java/com/mijia/devicesim/core/Reflect.java#L37)
- [Reflect.java:55](file://app/src/main/java/com/mijia/devicesim/core/Reflect.java#L55)

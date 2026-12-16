# HA HTTP 接口与认证

<cite>
**本文档引用的文件**   
- [HaHttp.java](file://app/src/main/java/com/mijia/devicesim/core/HaHttp.java)
- [HaBridge.java](file://app/src/main/java/com/mijia/devicesim/bridge/HaBridge.java)
- [SimConfig.java](file://app/src/main/java/com/mijia/devicesim/core/SimConfig.java)
- [ConfigProvider.java](file://app/src/main/java/com/mijia/devicesim/provider/ConfigProvider.java)
- [DeviceListHook.java](file://app/src/main/java/com/mijia/devicesim/hook/DeviceListHook.java)
- [HostApiPanelHook.java](file://app/src/main/java/com/mijia/devicesim/hook/HostApiPanelHook.java)
- [VoiceBridge.java](file://app/src/main/java/com/mijia/devicesim/voice/VoiceBridge.java)
- [ForwardBridge.java](file://app/src/main/java/com/mijia/devicesim/bridge/ForwardBridge.java)
- [HealthCheck.java](file://app/src/main/java/com/mijia/devicesim/ui/HealthCheck.java)
- [OFFICIAL_API_MAP.md](file://docs/OFFICIAL_API_MAP.md)
- [sim_devices_example.json](file://sim_devices_example.json)
</cite>

## 目录

1. [引言](#引言)
2. [项目结构](#项目结构)
3. [核心组件](#核心组件)
4. [架构总览](#架构总览)
5. [详细组件分析](#详细组件分析)
6. [依赖关系分析](#依赖关系分析)
7. [性能与超时约束](#性能与超时约束)
8. [故障排查指南](#故障排查指南)
9. [结论](#结论)

## 引言

`HA_HTTP` 章节描述的是「小米设备模拟器 ↔ Home Assistant」之间**假设备实体状态同步的双向桥接协议**。它只负责把米家 App 上的开关、亮度、档位等属性，翻译成 Home Assistant 服务调用；再把 HA 的状态推回米家。它**不是语音入口**：小爱语音走独立通道 `XiaoaiTextHook` → `VoiceBridge`，二者共享 `haBaseUrl` / `haToken`，但请求链路互不影响。

本模块的核心安全假设是：**HA 长期访问令牌（`haToken`）是明文存放在 `config.json` 中的用户凭据**，因此真正的权限边界由 Provider 的 `callerTrusted()` 白名单承担，而不是靠进程隔离或加密落盘。所有对外暴露 `haToken` 的行为（诊断包导出、调试界面拷贝）都必须显式脱敏。

## 项目结构

HA HTTP 桥接相关代码分布在四个层次：

| 层次 | 文件 | 职责 |
| --- | --- | --- |
| 出站出口 | `core/HaHttp.java` | 唯一 HTTP 请求构造点，统一 URL、鉴权头、Content-Type、超时 |
| 业务桥接 | `bridge/HaBridge.java` | 轮询 `/api/states`、合并写入、服务下发、连接测试 |
| 注入层 | `hook/HostApiPanelHook.java`、`hook/DeviceListHook.java` | 拦截米家面板写属性、在列表读取时触发轮询 |
| 配置承载 | `core/SimConfig.java`、`provider/ConfigProvider.java` | `haEnabled`、`haBaseUrl`、`haToken`、`haPollMs` 持久化与白名单校验 |

```mermaid
graph TB
    A["米家设备面板"] --> B["HostApiPanelHook<br/>setPropertyValue / doAction"]
    B --> C["DeviceStateStore"]
    C --> D["HaBridge.onPropertyWritten<br/>180ms 合并窗口"]
    D --> E["HaHttp.open<br/>POST /api/services/{domain}/{service}"]

    F["DeviceListHook<br/>getDeviceList / getDids"] --> G["HaBridge.pollThrottled<br/>haPollMs 节流"]
    G --> H["HaHttp.open<br/>GET /api/states"]
    H --> I["DeviceStateStore.applyRemote"]

    J["管理界面"] --> K["HaBridge.testConnection<br/>GET /api/"]
    K --> L["HaHttp.open<br/>TEST_TIMEOUT_MS"]

    M["VoiceBridge"] -. "共用 baseUrl/token" .-> E
```

**图表来源**   
- [HaHttp.java:1-69](file://app/src/main/java/com/mijia/devicesim/core/HaHttp.java#L1-L69)
- [HaBridge.java:1290-1484](file://app/src/main/java/com/mijia/devicesim/bridge/HaBridge.java#L1290-L1484)
- [DeviceListHook.java:540-580](file://app/src/main/java/com/mijia/devicesim/hook/DeviceListHook.java#L540-L580)

**本节来源**   
- [HaHttp.java:1-69](file://app/src/main/java/com/mijia/devicesim/core/HaHttp.java#L1-L69)
- [HaBridge.java:1-120](file://app/src/main/java/com/mijia/devicesim/bridge/HaBridge.java#L1-L120)
- [ConfigProvider.java:57-200](file://app/src/main/java/com/mijia/devicesim/provider/ConfigProvider.java#L57-L200)

## 核心组件

### `HaHttp` —— 唯一出站出口

`HaHttp` 是一个最终类且只有私有构造，不提供实例字段，仅暴露静态方法。它在头部注释中明确说明自己的使命：此前 `HaBridge.open()`、`VoiceBridge.open()`、`HaBridge.testConnection()` 各自重复拼 URL、设超时、写 `Authorization` 和 body；收敛后全部走这里，避免「改一处漏两处」。

关键契约：

| 契约项 | 行为 |
| --- | --- |
| 常规重载 | `(baseUrl, token, method, path, body)`，内部转调带超时的重载 |
| 完整重载 | 追加 `connectTimeoutMs`、`readTimeoutMs`，供 `testConnection` 使用 |
| `body == null` | 按 GET 语义处理：不 `setDoOutput`、不写 `Content-Type` |
| `body != null` | 开启 `setDoOutput(true)`，设置 `Content-Type: application/json; charset=utf-8`，以 UTF-8 写出并 flush/close |
| 常量超时 | `CONNECT_TIMEOUT_MS = 2000`、`READ_TIMEOUT_MS = 2500`、`TEST_TIMEOUT_MS = 3500` |
| 请求头 | `Authorization: Bearer <token>`、`Accept: application/json` |
| 连接复用 | `setUseCaches(false)` + `setDoInput(true)` |
| 统一关闭 | `close(HttpURLConnection)` 空指针安全、异常吞掉 |

由于 `open(baseUrl + path)` 直接拼接字符串，调用方必须保证 `baseUrl` 不以 `/` 结尾（`HaBridge` 用 `trimTrailingSlash` 和 `normalizeBase` 保证），否则会出现双斜杠路径。这是本次契约中最容易踩坑的一点。

**本节来源**   
- [HaHttp.java:1-69](file://app/src/main/java/com/mijia/devicesim/core/HaHttp.java#L1-L69)

### `HaBridge` —— 双向同步与连接检测

`HaBridge` 对外只提供 `static` 入口，内部持有以下静态全局态：

| 字段 | 含义 |
| --- | --- |
| `sBaseUrl` / `sToken` | 当前生效的 HA 地址与长期令牌 |
| `sPollMs` | 轮询间隔，取值不低于 `Math.max(500L, …)`，默认 `1500L` |
| `sLastPoll` | 上一次轮询时间戳 |
| `sFailStreak` / `sLastFailOutcome` | 失败连续计数与最近失败摘要 |
| `CONFIG_PATH` | 老版兜底配置文件路径 `/data/local/tmp/mijia_devicesim/ha.json` |

#### 配置加载优先级

1. 先判断 `SimConfig.current().haBaseUrl` 是否非空：若来自管理界面则走“App 模式”，签名为 `app|base|token|pollMs`；
2. 否则读 `ha.json` 文件，签名形如 `file|lastModified`；
3. 两次签名相等则跳过（`sConfigSig` 去重），避免每次列表读取都重建轮询状态；
4. 真正重载完成后清零 `sLastPoll` 并调用 `markHaOk()`，使指数退避回到常速。

注意 `reloadConfigIfChanged()` 里对老文件的字段名用的是 `enabled`、`baseUrl`、`token`、`pollMs`，与 `config.json` 里的 `haEnabled`、`haBaseUrl`、`haToken`、`haPollMs` **命名不同**，二者不能混填。

#### 轮询节奏

`pollThrottled(ctx)` 被挂在 `DeviceListHook.appendDevices()`、RN 设备属性读取、Spec 面板等多个位置。它的节流逻辑是：**先判时间窗，再 reload 配置，再判 ready，最后才更新时间戳并发请求**。这与早期“先 reload 后节流”的顺序差异巨大——早版会让 1.5s 节流形同虚设。

`effectivePollGap()` 实现指数退避：`sFailStreak ≤ 0` 返回 `sPollMs`；失败步长为 `[3000, 10000, 30000, 60000]`，取与 `sPollMs` 的最大值；成功一次即 `markHaOk()` 归零。`manual` 入口（`refreshNow`）不走这条计算，可立即重试，用于“从 HA 选实体”这类用户主动操作。

#### 连接测试

`testConnection(baseUrl, token)` 接收原始输入，不做任何全局配置假设：

| 判定分支 | 条件 | 返回值语义 |
| --- | --- | --- |
| 参数缺失 | `baseUrl` 为空或 `token` 为空 | `ok=false, code=0`，提示补齐 |
| 成功 | HTTP 2xx | `ok=true` |
| 401 / 403 | — | `ok=false`，提示重新生成长期访问令牌 |
| 404 | — | `ok=false`，提示端口可能不是 8123 |
| 网络异常 | `catch (Throwable t)` | `ok=false, code=0`，拼接截断后的异常信息 |

测试使用 `GET /api/`，且 `connectTimeoutMs` 与 `readTimeoutMs` 均传 `TEST_TIMEOUT_MS`。它**不会修改已建立的轮询任务**，也不会读写 `sBaseUrl` / `sToken`，因此页面保存后立即生效（write config.json → notifyChange → 米家热重载）。

**本节来源**   
- [HaBridge.java:380-490](file://app/src/main/java/com/mijia/devicesim/bridge/HaBridge.java#L380-L490)
- [HaBridge.java:1290-1484](file://app/src/main/java/com/mijia/devicesim/bridge/HaBridge.java#L1290-L1484)

## 架构总览

```mermaid
sequenceDiagram
    participant UI as "管理界面"
    participant CFG as "ConfigProvider.call"
    participant HB as "HaBridge.reloadConfigIfChanged"
    participant DL as "DeviceListHook"
    participant HTTP as "HaHttp.open"
    participant HA as "HomeAssistant REST"

    UI->>CFG: CALL_PUT_CONFIG(config.json)
    CFG->>CFG: callerTrusted(uid) 校验白名单
    CFG->>CFG: write("config.json") + notify("/config")
    CFG-->>UI: ok=true
    Note over UI,CFG: notifyChange 触发 ConfigChannel 监听

    DL->>HB: pollThrottled(ctx)
    HB->>HB: 有效时间窗 >= haPollMs ?
    HB->>HB: reloadConfigIfChanged()
    HB->>HTTP: open(getStates, null)
    HTTP->>HA: GET /api/states<br/>Authorization: Bearer <token><br/>Accept: application/json
    HA-->>HTTP: 200 JSON 数组
    HTTP-->>HB: HttpURLConnection
    HB->>DL: DeviceStateStore.applyRemote()
    Note over DL,HA: applyRemote 不回写 HA，避免回声循环
```

**图表来源**   
- [HaBridge.java:380-490](file://app/src/main/java/com/mijia/devicesim/bridge/HaBridge.java#L380-L490)
- [HaBridge.java:511-535](file://app/src/main/java/com/mijia/devicesim/bridge/HaBridge.java#L511-L535)
- [HaHttp.java:31-56](file://app/src/main/java/com/mijia/devicesim/core/HaHttp.java#L31-L56)
- [ConfigProvider.java:170-200](file://app/src/main/java/com/mijia/devicesim/provider/ConfigProvider.java#L170-L200)

## 详细组件分析

### 1. `HaHttp.open()` 方法契约

| 参数 | 类型 | 必填 | 约束 |
| --- | --- | --- | --- |
| `baseUrl` | `String` | 是 | 需含 `http://` 或 `https://`；不应以 `/` 结尾 |
| `token` | `String` | 是 | 会被拼成 `Bearer <token>`，前后空白**不**自动 trim |
| `method` | `String` | 是 | 通常 `"GET"` / `"POST"` |
| `path` | `String` | 是 | 以 `/` 开头，例如 `/api/states` |
| `body` | `String` | 否 | `null` 时表示无请求体，等价 GET |
| `connectTimeoutMs` | `int` | 可选 | 底层 `setConnectTimeout` |
| `readTimeoutMs` | `int` | 可选 | 底层 `setReadTimeout` |

**`body == null` 时的分支判定**（见 `HaHttp.open` 三处重载后的真实实现）：

1. 创建 `URL`，打开 `HttpURLConnection`；
2. 设置 `RequestMethod`、两个 timeout、关闭缓存、开启 input；
3. 无条件写入 `Authorization` 与 `Accept` 请求头；
4. **仅当 `body != null` 时才** `setDoOutput(true)`、写入 `Content-Type`、取得 output stream、写出 UTF-8 字节、flush、finally close。

这意味着 `GET /api/states`、`GET /api/`、`GET /api/states/{entityId}` 都不会设置 `Content-Type`，也不会写入 body，从而符合 HA 期望。

**常见错误对照**：

| 现象 | 根因 | 修正 |
| --- | --- | --- |
| HA 返回 401 | `token` 前有空格导致 `Bearer  TOKEN` | 调用前先 `.trim()` |
| HA 返回 415 / 无法解析 body | 给 GET 传了 body | 将 `body` 置为 `null` |
| 请求体乱码 | 用了平台默认编码而非 UTF-8 | 保持 `StandardCharsets.UTF_8` |
| 连接泄漏 | 忘记 `close` | 统一通过 `HaHttp.close()` 或在 finally 中关闭 |

**本节来源**   
- [HaHttp.java:31-56](file://app/src/main/java/com/mijia/devicesim/core/HaHttp.java#L31-L56)

### 2. 超时常量表

| 常量 | 值 | 使用位置 | 设计意图 |
| --- | --- | --- | --- |
| `CONNECT_TIMEOUT_MS` | `2000` ms | 常规 `open(baseUrl, token, method, path, body)` | 与收敛前的 `HaBridge.open()` / `VoiceBridge.open()` 一致 |
| `READ_TIMEOUT_MS` | `2500` ms | 同上 | 响应慢时及时释放连接，避免积压 |
| `TEST_TIMEOUT_MS` | `3500` ms | `testConnection()`、`loadEntities()` | 连接测试需要更宽裕的首包等待；同时覆盖 connect + read |

**为什么这三个位置收敛到相同行为：** 重构前 `HaBridge.open()`、`VoiceBridge.open()`、`HaBridge.testConnection()` 各自复制了一整段 `HttpURLConnection` 配置；任何一处超时改动如果没同步另一处，就会产生“面板控制很快失败、但测试链接显示成功”这种难以复现的问题。收敛之后，所有出站路径的 Header、超时、输出流生命周期都由同一处实现，新增一个出口只需多调用一次 `open(...)`。

### 3. 请求 - 响应判定规则表

| HTTP 码 | 判定 | 上层表现 |
| --- | --- | --- |
| `200..299` | 正常 | 解析 JSON；`testConnection` 返回 `ok=true` |
| `401 / 403` | 令牌无效 | `testConnection` 提示“重新生成令牌”；`fetchEntities` 携带错误回调 |
| `404` | entity 不存在 或 domain/端口错误 | 提示“检查端口是否为 8123”；`loadEntities` 直接返回空列表 |
| `5xx` | 服务端异常 | 记录错误并标记 `markHaFail()`，进入指数退避 |
| `0`（网络层） | 超时 / 主机不可达 / DNS 失败 | `TestResult.code = 0`，`detail` 包含截断后的异常消息 |

**关于 401 / 404 的差异：**

- `401 / 403` 表示 HA 可达且识别出请求，但 `long_lived_access_token` 失效、过期或被撤销；
- `404` 在 `testConnection` 场景下意味着“这不是 Home Assistant”——最典型的情况是把 `baseUrl` 错写成 `http://192.168.1.10:8123/api`（多余后缀）或者端口不是 8123。

**异常一律吞掉的保证：** `HaHttp.close()` 捕获 `Throwable` 并忽略；`HaBridge` 各分支在 catch 中只记日志、填充 `error` 文本、返回 `ok=false`，**绝不抛出到 `HostApiPanelHook` 或 `DeviceListHook`**。`HaBridge` 类级注释明确写明 “Failure is always swallowed. This code must never break Mi Home.”，这是它最重要的运行契约之一。

```mermaid
flowchart TD
    Start(["onPropertyWritten / testConnection"]) --> Ready{"配置 ready？"}
    Ready -->|否| Skip["返回本地 OK 或 TestResult.ok=false"]
    Ready -->|是| HttpCall["HaHttp.open(method, path, body)"]
    HttpCall --> NetOk{"HTTP 层成功？"}
    NetOk -->|否| MarkFail["markHaFail(outcome)<br/>进入指数退避"]
    MarkFail --> Skip
    NetOk --> Status{"状态码？"}
    Status -->|"2xx"| Parse["解析 JSON"]
    Status -->|"401/403"| TokenErr["标记令牌无效<br/>不抛异常"]
    Status -->|"404"| NotFound["标记地址不对<br/>不抛异常"]
    Status -->|"其他"| OtherErr["记录错误并退回节流水"]
    Parse --> Apply["applyRemote / deliver"]
    Apply --> End(["结束"])
    TokenErr --> End
    NotFound --> End
    OtherErr --> End
    Skip --> End
```

**图表来源**   
- [HaBridge.java:490-560](file://app/src/main/java/com/mijia/devicesim/bridge/HaBridge.java#L490-L560)
- [HaBridge.java:1315-1390](file://app/src/main/java/com/mijia/devicesim/bridge/HaBridge.java#L1315-L1390)

### 4. 轮询与去抖约束

| 环节 | 实现位置 | 约束 |
| --- | --- | --- |
| `haPollMs` 最小值 | `reloadConfigIfChanged()` | `Math.max(500L, cfg.haPollMs > 0 ? cfg.haPollMs : 1500L)` |
| 默认轮询间隔 | 同上 | `haPollMs ≤ 0` 时用 `1500` |
| 主节流点 | `pollThrottled(ctx)` | 两次调用间隔小于 `effectivePollGap()` 直接返回 |
| 触发来源 | `DeviceListHook.appendDevices()`、RN 属性读取、Spec 面板 | 米家进程内执行，进程被杀后仍存活 |
| 指数退避 | `effectivePollGap()` | 失败步长 `[3s, 10s, 30s, 60s]`，成功归零 |
| 属性写入合并 | `onPropertyWritten()` | 约 `180ms` 内多次 `set` 只发最后一次 |
| 状态落盘 | `DeviceStateStore.write` | 约 `400ms` 合并一次磁盘 IO |
| 历史采样 | `DeviceHistory` | 按秒采样，单设备上限 1000 条 / 185 天 |
| 并发写同一 entity | HA 侧幂等服务 | 同一服务调用顺序即最终值，重复调用视为刷新 |

合并的意义在源码注释中讲得很清楚：RGB / 色温滑条一次拖动会连发几十条 `set`，逐条 POST 会把 HA 和米家两侧的状态打乱。合并窗口只保留最后一次有效值，因此下游看到的是“滑动终点”，而不是滑动过程中的噪声序列。

并发写同一 entity 的假设建立在 Home Assistant 的服务 API 上：**同一个 `{domain}.{service}` 多次调用是幂等的**，最终值就是最后一次调用的载荷。若业务需要严格顺序与防重，应在上层加 sequence id 或基于 entity 的锁，目前模块未实现该层。

**本节来源**   
- [HaBridge.java:380-490](file://app/src/main/java/com/mijia/devicesim/bridge/HaBridge.java#L380-L490)
- [OFFICIAL_API_MAP.md:1-94](file://docs/OFFICIAL_API_MAP.md#L1-L94)

### 5. 连接检测接口

`testConnection(baseUrl, token)` 是唯一不需要全局 `sBaseUrl` / `sToken` 的连接入口，原因有两点：

1. 管理 App 进程的这些全局变量尚未初始化；
2. 用户在输入框中新输入的地址/令牌还没有保存到 `config.json`。

流程要点：

| 步骤 | 行为 |
| --- | --- |
| 入参校验 | 为空则立即返回 `TestResult` |
| 地址规整 | 缺 `http://` 补前缀；循环去掉尾部 `/` |
| 实际请求 | `HaHttp.open(url, token.trim(), "GET", "/api/", null, TEST, TEST)` |
| 结果分类 | 2xx 成功 / 401/403 令牌无效 / 404 地址非 HA / 其他 `HA 返回 HTTP x` |
| 失败详情 | 截断前 90 字符的 `t.getMessage()` |
| 资源回收 | `finally { close(c); }` |

页面保存后立即生效的实现链是：管理界面写 `config.json` → `ConfigProvider.CALL_PUT_CONFIG` 调用 `notify("/config")` → 米家端 `ConfigChannel` 监听器 → `HaBridge.reloadConfigIfChanged()` 比较签名 → 签名变化才真正替换 `sBaseUrl` / `sToken` / `sPollMs`。这个“配置指纹”机制保证了**编辑过程中重复保存不会产生额外网络请求**。

**本节来源**   
- [HaBridge.java:1315-1390](file://app/src/main/java/com/mijia/devicesim/bridge/HaBridge.java#L1315-L1390)
- [ConfigProvider.java:170-200](file://app/src/main/java/com/mijia/devicesim/provider/ConfigProvider.java#L170-L200)

### 6. 认证安全要点

`haToken` 的安全模型非常直白：**明文落盘 + 进程白名单防护**，没有加密、没有 Android Keystore、也没有运行时抹除。

| 风险点 | 保护措施 |
| --- | --- |
| `haToken` 明文存放 | 位于 `config.json`，由宿主 app 自身目录保护 |
| 外部 App 读取配置 | `ConfigProvider.callerTrusted()` 按 `Binder.getCallingUid()` 反查包名比对白名单 |
| 系统应用 UID | UID 为 `1000` 直接放行（超级小爱等系统级场景） |
| 跨包失败 | 返回 `ok=false`，读取方拿到 null 后回 root/镜像兜底 |
| 导出的诊断包 | `HealthCheck` 把非空 `haToken` 替换为 `***REDACTED***` |
| 仓库泄露 | 示例文件中使用占位 `REPLACE_WITH_HA_LONG_LIVED_ACCESS_TOKEN` |

`TRUSTED_PACKAGES` 白名单包含：模块自身 `com.mijia.devicesim`、目标包 `com.xiaomi.smarthome`、超级小爱 `com.miui.voiceassist` 及 `com.miui.voiceassistProxy`、小爱备用 `com.xiaomi.voiceassistant`、语音备用 `com.xiaomi.mibrain.speech`、万能遥控 `Consts.IR_REMOTE_PACKAGE`，以及 `com.android.shell`。注意注释中指出，**“super Xiaoai” 的系统应用可能跑在 system uid 而非独立 uid**，因此 UID 1000 也要放行，否则已验证的语音链路会被误伤。

**不建议把 token 推入仓库的原因：** 一旦落入 Git，就会变成可被公开检索的长期凭据。`haToken` 可以直接发起任意 Home Assistant 服务调用，包括开灯关灯、解除警报、读写状态。因此应始终用占位符提交，并由用户在设备上粘贴。

**本节来源**   
- [ConfigProvider.java:57-160](file://app/src/main/java/com/mijia/devicesim/provider/ConfigProvider.java#L57-L160)
- [HealthCheck.java:655-690](file://app/src/main/java/com/mijia/devicesim/ui/HealthCheck.java#L655-L690)
- [sim_devices_example.json:1-20](file://sim_devices_example.json#L1-L20)

### 7. 典型调用链示例

#### 7.1 米家面板写属性 → `HaBridge` → HA 服务调用

一条典型的“米家 → HA”下行链如下：

```mermaid
sequenceDiagram
    participant Panel as "米家设备详情页"
    participant Hook as "HostApiPanelHook.setPropertyValue"
    participant State as "DeviceStateStore.write"
    participant Bridge as "HaBridge.onPropertyWritten"
    participant Merge as "180ms 合并窗口"
    participant Down as "HaHttp.open"
    participant HA as "HomeAssistant"

    Panel->>Hook: setPropertyValue(did, siid, piid, value)
    Hook->>State: 写入本地状态机
    State->>Merge: 延迟派发给 onPropertyWritten
    Merge->>Bridge: onPropertyWritten(ctx, did, siid, piid, value)
    Bridge->>Bridge: 查找 SimDevice.extra.haMap 映射
    Bridge->>Down: POST http://{baseUrl}/api/services/{domain}/{service}<br/>body = {domain_attr: value}
    Down->>HA: Authorization: Bearer <token><br/>Content-Type: application/json; charset=utf-8
    HA-->>Down: 200 {message: success}
    Down-->>Bridge: HttpURLConnection
    Bridge->>Bridge: doPoll(reason="cmd", false) 拉回新状态
```

**请求体约定**：数值型服务使用 `{numAttr: value}` 形式，如 `{brightness: 60}`、{temperature: 21}；布尔开关使用 `{state: true}`；枚举服务直接下发字符串。具体字段名由配置中的 `attr` / `numAttr` 决定。

#### 7.2 反向读取 HA 状态

上行链路是纯 GET 拉取 + 内存落盘：

1. `DeviceListHook` 读取设备清单；
2. 命中 `HaBridge.pollThrottled(ctx)`；
3. 若距上次轮询 ≥ `effectivePollGap()`，调用 `doPoll(ctx, "poll", false)`；
4. `GET /api/states` 得到全部 entity 数组；
5. 按 `device_id` / `domain` 匹配到对应 `SimDevice`；
6. 调用 `DeviceStateStore.applyRemote()` 写入内存；
7. **关键点：`applyRemote` 不回写 HA，形成单向回环**。

#### 7.3 curl 等价命令

| 场景 | 等价命令 |
| --- | --- |
| 检测连通性 | `curl -H "Authorization: Bearer YOUR_TOKEN" http://192.168.1.10:8123/api/` |
| 拉取全部实体 | `curl -H "Authorization: Bearer YOUR_TOKEN" http://192.168.1.10:8123/api/states` |
| 获取单个实体 | `curl -H "Authorization: Bearer YOUR_TOKEN" http://192.168.1.10:8123/api/states/light.living_room` |
| 下发开关 | `curl -X POST -H "Authorization: Bearer YOUR_TOKEN" -H "Content-Type: application/json" -d '{"entity_id": "light.living_room"}' http://192.168.1.10:8123/api/services/light/turn_on` |
| 下发数值 | `curl -X POST -H "Authorization: Bearer YOUR_TOKEN" -H "Content-Type: application/json" -d '{"brightness": 60}' http://192.168.1.10:8123/api/services/light/turn_on` |

#### 7.4 常见报错对照表

| 报错 | 触发路径 | 根因 | 建议 |
| --- | --- | --- | --- |
| `请先填 HA 地址` | `testConnection` | `baseUrl` 为 null/空 | 填入完整 `http://host:port` |
| `请先填长期访问令牌` | `testConnection` / `loadEntities` | `token` 为空 | 在 HA 控制台生成 |
| `令牌无效` | `testConnection`、`loadEntities` | 401 / 403 | 重新生成，检查是否过期 |
| `地址不是 Home Assistant` | `testConnection`、`loadEntities` | 404 | 确认端口 8123，不要带尾随 `/api` |
| `连不上` | `testConnection` | DNS/超时/主机不可达 | 检查局域网互通与防火墙 |
| `HA 返回 HTTP xxx` | `testConnection`、`loadEntities` | 非 2xx 且不在已知分支 | 抓包看真实响应 |
| 面板控件变灰 / 点击无反应 | `HostApiPanelHook` | 真设备云端不存在 → 走云端失败 | 确保 did 为模拟 did，已走本地状态机 |

**本节来源**   
- [HaBridge.java:1315-1484](file://app/src/main/java/com/mijia/devicesim/bridge/HaBridge.java#L1315-L1484)
- [HostApiPanelHook.java:1-80](file://app/src/main/java/com/mijia/devicesim/hook/HostApiPanelHook.java#L1-L80)
- [ForwardBridge.java:1-40](file://app/src/main/java/com/mijia/devicesim/bridge/ForwardBridge.java#L1-L40)

## 依赖关系分析

```mermaid
classDiagram
    class HaHttp {
        +CONNECT_TIMEOUT_MS int
        +READ_TIMEOUT_MS int
        +TEST_TIMEOUT_MS int
        +open(baseUrl, token, method, path, body) HttpURLConnection
        +open(baseUrl, token, method, path, body, connectTimeoutMs, readTimeoutMs) HttpURLConnection
        +close(conn) void
    }

    class HaBridge {
        +sBaseUrl String
        +sToken String
        +sPollMs long
        +pollThrottled(ctx) void
        +refreshNow(ctx) void
        +onPropertyWritten(ctx, did, siid, piid, value) void
        +testConnection(baseUrl, token) TestResult
        +fetchEntities(ctx, cb) void
        +fetchEntities(baseUrl, token, cb) void
        +normalizeBase(baseUrl) String
    }

    class SimConfig {
        +haEnabled boolean
        +haBaseUrl String
        +haToken String
        +haPollMs long
    }

    class ConfigProvider {
        +callerTrusted(method) boolean
        +call(method, arg, extras) Bundle
    }

    class DeviceListHook {
        +install(lpparam) void
        +reseedAndRefresh() void
    }

    class HostApiPanelHook {
        +install(lpparam) void
    }

    class VoiceBridge {
        +open(...)
    }

    HaBridge --> HaHttp : "使用统一出口"
    HaBridge --> SimConfig : "读取配置"
    HaBridge --> DeviceListHook : "被其轮询驱动"
    DeviceListHook --> HaBridge : "调用 pollThrottled"
    HostApiPanelHook --> HaBridge : "属性写入触发"
    ConfigProvider --> SimConfig : "持久化 haJson 字段"
    VoiceBridge --> HaHttp : "共用出站出口"
```

**图表来源**   
- [HaHttp.java:1-69](file://app/src/main/java/com/mijia/devicesim/core/HaHttp.java#L1-L69)
- [HaBridge.java:380-490](file://app/src/main/java/com/mijia/devicesim/bridge/HaBridge.java#L380-L490)
- [SimConfig.java:90-240](file://app/src/main/java/com/mijia/devicesim/core/SimConfig.java#L90-L240)
- [ConfigProvider.java:57-200](file://app/src/main/java/com/mijia/devicesim/provider/ConfigProvider.java#L57-L200)

**耦合说明**：`HaHttp` 是图中唯一的叶子出口，没有任何上游依赖；`HaBridge` 对 `SimConfig`、`DeviceListHook`、`HostApiPanelHook` 都是**松耦合**——它们只通过静态方法或实例回调交互，没有字段持有关系；`ConfigProvider` 与 `SimConfig` 通过 JSON 字段名解耦，这也是老版 `ha.json` 字段名与新版 `config.json` 字段名不一致却能共存的原因。

**潜在循环风险**：`HaBridge.doPoll` 成功后会再次触发 `DeviceStateStore` 更新，而 `DeviceStateStore` 又可能在某些分支回写属性；代码通过 `applyRemote` 不回调 HA 的明确约定来阻断这条可能的环，属于**设计层面防止死循环**，而非运行时锁。

**本节来源**   
- [HaHttp.java:1-69](file://app/src/main/java/com/mijia/devicesim/core/HaHttp.java#L1-L69)
- [HaBridge.java:1-120](file://app/src/main/java/com/mijia/devicesim/bridge/HaBridge.java#L1-L120)

## 性能与超时约束

### 超时预算分配

| 阶段 | 预算 | 说明 |
| --- | --- | --- |
| TCP 握手 + TLS 协商 | `CONNECT_TIMEOUT_MS = 2000` ms | 移动端弱网下首包常见抖动区间 |
| 首个响应字节 | `READ_TIMEOUT_MS = 2500` ms | 覆盖短响应（如 200 个 entity）的大半部分 |
| 连接测试 | `TEST_TIMEOUT_MS = 3500` ms | 管理界面单次体验要求更高容忍度 |
| 轮询退避下限 | `haPollMs`，最小 500 ms | 高频下拉会立刻淹没日志 |
| 属性合并窗口 | ≈180 ms | 抑制滑条拖动期间的密集调用 |
| 状态落盘 | ≈400 ms | 减少 `config.json` / `state.json` 频繁 IO |
| 历史采样 | 1s | 控制 `history.json` 体积 |

### 带宽与响应量

- `/api/states` 返回全量 entity 数组，每个对象含 `entity_id`、`state`、`attributes`。当设备规模达到几百台时，单次响应可能接近 MB 级别，`readAll()` 会先把整个 InputStream 装入内存字节数组再解码。
- 建议在配置大量实体后观察 `haPollMs` 与日志量；若发现轮询明显拖慢首页帧率，应适当上调 `haPollMs` 或精简 `haMap` 条目。
- 指数退避已经把连续失败的网络请求压到了最低频率（最多 60s 一次），这对“HA 关机期间日志刷屏”的防御很关键。

### 并发假设

- `HaHttp` 本身不维护连接池，每次 `open` 都会 `openConnection()`，因此频繁请求会新建 socket。
- 属性合并只在 `HaBridge` 内部做，多个线程同时进入 `onPropertyWritten` 时会落到同一个合并队列（`AtomicLong` 时间戳 + 单队列入队），因此**同一设备的连续写入保序**；跨设备的写入顺序不保证。
- 并发写同一 service 的最终值是**最后一次到达的那次**，这与 HA 服务幂等语义匹配。

[本节提供通用指导，无需特定文件引用]

## 故障排查指南

### 排障优先级

| 步骤 | 检查内容 | 定位方式 |
| --- | --- | --- |
| 1 | `config.json` 是否存在 `haEnabled: true`、非空 `haBaseUrl`、非空 `haToken` | 检查文件前几行 |
| 2 | 管理界面“测试连接”是否成功 | 依赖 `testConnection()`，独立于全局配置 |
| 3 | 是否走了 `ha.json` 兜底 | 查看诊断 CallLog 中 `fromApp` 与 `ready` 字段 |
| 4 | 是否为 401 / 403 | 令牌过期或角色不足 |
| 5 | 是否为 404 | 端口不是 8123 或 `baseUrl` 自带 `/api` |
| 6 | 是否为 `code=0` 的网络异常 | 看 `detail` 中截断的前 90 字符 |
| 7 | 轮询是否被退避压住 | `sFailStreak` 对应的 `effectivePollGap()` |
| 8 | 页面控件是否变灰 | 真设备 did 不在米家云，走云端会失败 |

### 关键日志入口

- CallLog 中的 `OP_HA` 条目，key 为 `CONFIG`，值含 `enabled`、`base=`、`fromApp=`、`ready=`；
- `markHaFail()` 会在失败摘要第一次出现时打印 `HA 连续失败 N 次: outcome`；
- `reloadConfigIfChanged()` 的 catch 分支打印 `HA 配置载入失败，同步关闭`，此时 `sEnabled` 被置为 false；
- `HostApiPanelHook` 中对 OTA / DESC 的放行日志以 `Log.v` 输出，不阻塞主线。

### 常见陷阱清单

| 陷阱 | 现象 | 规避 |
| --- | --- | --- |
| `baseUrl` 尾随 `/` | `open()` 拼出 `//api/states` | 始终通过 `normalizeBase` / `trimTrailingSlash` |
| `token` 首尾空格 | 401，日志看不出原因 | 传参前 `.trim()` |
| 给 GET 写了 body | 415 或请求体畸形 | body 为空时保持 `null` |
| 忘记 `close` | socket 耗尽、偶发连接超时 | 使用 `HaHttp.close()` 或 try-finally |
| 在主页线程直接测连接 | ANR / 卡顿 | `testConnection()` 必须子线程调用 |
| 误把 token 提交仓库 | 长期凭据泄露 | 使用占位符并在 README 中标注 |

**本节来源**   
- [HaBridge.java:1290-1484](file://app/src/main/java/com/mijia/devicesim/bridge/HaBridge.java#L1290-L1484)
- [HaHttp.java:57-69](file://app/src/main/java/com/mijia/devicesim/core/HaHttp.java#L57-L69)

## 结论

`HaHttp` + `HaBridge` 共同构成了 Home Assistant 双向桥接的稳定契约面：`HaHttp` 收敛了全部出站 HTTP 细节，保证鉴权头、超时、输出流生命周期的一致性；`HaBridge` 在其之上封装了配置指纹、轮询节流、指数退避与“失败静默”这一最重要的稳定性保证。语音链路虽然共用地址与令牌，但通过独立的 `VoiceBridge` 通道隔离，两者互不干扰。

对于使用者，最需要记住的四条是：

1. 所有 HA 请求**必须**经过 `HaHttp.open()`，不允许自行拼接 `HttpURLConnection`；
2. `haPollMs` 最小 500ms，默认 1500ms，过小会放大失败风暴；
3. 所有非 2xx 响应都不应向上抛，必须由业务层解释并降级；
4. `haToken` 明文落盘，必须通过 `callerTrusted()` 白名单 + 诊断包脱敏共同防护，绝不能入仓。

[本节总结全文观点，不直接分析具体文件，故不附加来源]
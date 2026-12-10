## 概述

本仓库的「配置系统」并非基于通用框架（无 YAML/TOML/.env），而是以 **Android ContentProvider 为唯一落盘入口 + UTF-8 JSON 文本文件** 的多进程共享机制。它承担三类职责：

1. 应用级开关与设备清单（`SimConfig`）；
2. 多进程间配置读写通道（`ConfigProvider` + `ConfigChannel` + `ConfigRepository`）；
3. 版本迁移、备份恢复，以及反射字段解析缓存、did 索引缓存等热路径性能优化。

## 关键组件与文件

| 组件 | 作用 | 位置 |
|---|---|---|
| `SimConfig` | 配置的内存对象模型，含全局开关与 `devices[]`，维护 enabled / did 双缓存 | `app/src/main/java/com/mijia/devicesim/core/SimConfig.java` |
| `ConfigProvider` | Android `ContentProvider`，所有 JSON 文件的唯一读写者、鉴权与 `notifyChange` 广播 | `app/src/main/java/com/mijia/devicesim/provider/ConfigProvider.java` |
| `ConfigChannel` | 面向调用方的 Provider 访问 API（`providerGet` / `providerPut` / `call("control")` 等） | `app/src/main/java/com/mijia/devicesim/core/ConfigChannel.java` |
| `ConfigRepository` | 进程内单例缓存 + `ContentObserver` 监听 + last-known-good 镜像 | `app/src/main/java/com/mijia/devicesim/core/ConfigRepository.java` |
| `Consts` | Provider authority、URI PATH_* 常量、CALL_* 方法名、ROOT_DIR | `app/src/main/java/com/mijia/devicesim/core/Consts.java` |
| `ReflectFields` | v480 起新增：按 Class 分桶的 Field 解析结果缓存（含否定语义） | `app/src/main/java/com/mijia/devicesim/core/ReflectFields.java` |
| `CallLog` | 控制调用流水，v484 在热路径加 `Log.verboseEnabled()` 短路避免参数拼接开销 | `app/src/main/java/com/mijia/devicesim/core/CallLog.java` |
| `CatalogUpdater` | 在线设备库更新器，`DEFAULT_URL` 指向 Ctrl-Ling 主仓库 | `app/src/main/java/com/mijia/devicesim/core/CatalogUpdater.java` |
| `HaBridge` / `HaAutoMapper` / `DeviceStateStore` | HA 桥接与状态机（随 config.json 的 `ha*` 开关控制） | `bridge/`, `core/` |
| `Mac` | v509 收口的 MAC 归一化与模拟设备判定 | `app/src/main/java/com/mijia/devicesim/core/Mac.java` |
| `ModuleFlags` | v509 收口、从 `persist.*` 系统属性读开关 | `app/src/main/java/com/mijia/devicesim/core/ModuleFlags.java` |
| `Ui` | v507 收口 dp / 颜色 / text 工厂 | `app/src/main/java/com/mijia/devicesim/ui/Ui.java` |
| `Values` | v509 收口 `asBool` / `brief` 宽松转换 | `app/src/main/java/com/mijia/devicesim/logic/Values.java` |

外部样例：根目录 `ha.json.example`（HA 独立示例配置）、`sim_devices_example.json`（完整 `config.json` 格式范例）。
版本号集中于 `app/version.properties`（`versionName=1.26.12092316-v509-release`、`versionCode=509`）。

## 分层架构与约定

### 1. 数据层（Provider 只认路径）
`ConfigProvider` 内部用一组 `FILE_*` 常量映射到模块 `files/` 目录下的 JSON 文件，包括：`config.json`（设备清单 + 全局开关，唯一数据源）、`state.json`、`report.json`、`calllog.json`、`rooms.json`、`homes.json`、`realdevs.json`，以及 `voicecmd.json`、`delaytasks.json`、`removed.json`、`history.json`、`ircap.json`、`cmd.json`、`cmdack.json` 等子链路数据，和 `specs/<model>.json` 型号 spec 库。写入后统一调用 `notifyChange(uri)`，其他进程的 `ConfigRepository` 通过 `ContentObserver` 收到回调并 `reload()`。因此修改配置不需要重编模块或重启米家进程。

### 2. 安全层（按调用方 uid 白名单）
`ConfigProvider.callerTrusted(...)` 是全部读写的入口守卫：同进程直接放行；跨进程时按 `Binder.getCallingUid()` 反查包名，与 `TRUSTED_PACKAGES` 比对。任意 APK 无法通过 content:// 读带 token 的 `config.json`。UI 层经 `ControlReceiver` / `CmdExecutor` 走同一套校验。

### 3. 访问层（ConfigChannel）
把 Provider URI 包装成 `get/set` 静态方法族（`readConfig` / `writeConfig`、`readStateWithSource` / `writeState`、`describe`、`putSpec` / `getSpec`）。实现两个健壮性策略：
- **镜像回退（last-known-good）**：Provider 不可达时从 `files/` 下同名文件读取镜像，来源标记为 `SOURCE_MIRROR`。这使 root 环境下可以直接 adb 把 JSON 放入 `/data/local/tmp/mijia_devicesim/` 播种（`Consts.ROOT_DIR`），失败时仍可用旧值。
- **指数退避防抖**：短时间内连续读取失败会跳过 Provider，避免在热路径上反复敲崩溃的 Provider。

### 4. 模型层（SimConfig + 版本化）
`SimConfig` 是所有配置的顶层对象，字段即全局开关（`injectEnabled`、`realDeviceBinding`、`cloudGuard`、`scanInjection`、`acceptShortCircuit`、`persistState`、`verboseLog`、`probesEnabled`、`passwordBypass`、`autoLaunchHome`、`updatedAt`）以及 `haEnabled` / `haBaseUrl` / `haToken` / `haPollMs` / `haSyncReq` 等 HA 桥接选项。核心特性：
- **结构版本号**：`version` 与 `schemaVersion` 双写（v2 自 v302 起）。读入时走 `migrate(JSONObject)`，只做两件事——删废弃键（`tencentAccessToken`、`tencentEventsPath`、`voiceScreenEnabled`）、补齐缺失字段默认值，**不覆盖已有值**。
- `toJson()` / `fromJson()` 互为镜像，新增字段时在两边都要同步写入默认值。
- `enabledDevices()` 负责过滤 `enabled && isValid()` 并按 `sort` / `did` 排序；**v484 起增加启用设备列表缓存**（`sEnabledCache` / `sEnabledStamp`），失效口径为 `devices.size()` + `updatedAt` + `injectEnabled` 任一变化，外层返回 `Collections.unmodifiableList` 冻结副本。
- **v497 新增 did → SimDevice 索引缓存**（`sByDid` / `sByDidStamp`）：`findByDid` / `findEnabledByDid` 走 `byDidIndex()` 做 O(1) 查找替代原 O(n) 线性扫描，与 `enabledDevices()` 共用 `enabledStamp()` 失效口径。
- `invalidatedEnabledCache()` 用于保存、导入等结构化修改后显式失效，增删设备由 size 变化触发重建。

### 5. 持久化与备份
`ConfigRepository` 维护进程内 `volatile SimConfig sConfig` 单例、`source()`、`loaded()`，并通过 `ContentObserver` 注册变化监听。提供 **3 代滚动备份**（`devices.bak.{1..3}.json`，兼容旧版 `devices.bak.json`），`BACKUP_GENERATIONS = 3`，改错后可逐代回滚。备份逻辑仅在内容确实变化时才刷写，避免重复保存冲刷历史版本；恢复时也先把当前配置留成新的一版，因此「恢复」操作本身也能再撤回来。

### 6. 反射字段解析缓存（v480）
`ReflectFields` 按 Class 分桶 `ConcurrentHashMap<String,Object>` 缓存成功解析的 `Field`，以及**否定语义**：用 `MISSING` 哨兵保存「类层次都翻完确实没有该字段」的结论，后续探测直接返回 null，不再抛异常；`UNRESOLVED` 哨兵用于表示一次性失败（SecurityException 等），不入缓存，下次重试。缓存上限 `MAX_CLASSES = 512`，超出后整体清空重来。暴露 `find/get/set/isMissing/classCount/clear` 五组 API。

### 7. 构建期 / 工具层配置

- `gradle.properties`、`build.gradle`、`settings.gradle` 定义统一的 Android SDK / compileSdk / module 结构与 LSPosed 插件。
- `app/version.properties` 与 `version.properties` 集中声明版本号。
- `tools/gen_catalog.mjs`、`tools/gen_names.mjs` 为生成 catalog / 名称表的脚本，配合 `app/src/main/assets/catalog/` 资源。
- `.github/workflows/build-apk.yml` 是构建流水线定义。
- Catalog 更新默认地址 `CatalogUpdater.DEFAULT_URL` 指向 Ctrl-Ling 主仓库 (`MIJIA-device-simluate`)，用户可通过 Preference `catalog_updater/source_url` 自行切换。

## 测试层（配置相关断言）
tests 新增与配置 / 桥接映射相关的 JUnit 用例：`PowerSensorMappingTest`、`VacuumFamilyMappingTest`、`MiotSpecTest`、`ValuesTest`、`SimConfigDidIndexTest`，以及桥接层的 `HaAutoMapperBranchTest` / `HaAutoMapperDomainTest` 等。

## 约束与设计规则

- **JSON 是唯一数据源**：`SimConfig` 类注释明确说明「界面和 Hook 层读写的是同一份 JSON」，这是 plan 中「一份 JSON 作为唯一配置源」的直接实现。
- **所有写入走 Provider 鉴权**：`ConfigProvider.callerTrusted` 被每个 `query/call` 调用，未授权返回空结果，写入方拿不到 payload。
- **变更必须通知**：每次 `write(FILE_*, ...)` 后紧跟 `notify(Consts.PATH_*)`，否则 `ConfigRepository` 观察不到变化。
- **读优先 Provider → 镜像**：`ConfigRepository` 的语义是 Provider 不可达才退镜像，且镜像来源要能区分（`sSource`），不能把空视为权威。
- **新版本开关默认关闭**：凡是影响性能或需要特殊权限的开关（`probesEnabled`、`passwordBypass`、`autoLaunchHome`、`realDeviceBinding`），`fromJson` 一律使用 `optBoolean(key, false)`，确保升级不改变行为。
- **迁移规则权威低于用户数据**：`migrate` 明确不重写已有字段，未知字段原样保留。
- **Mirror 只反映「确实从 Provider 读到的值」**：`ConfigChannel.writeState` 的注释指出镜像绝不能记录一个写失败的假值。
- **spec 单个 Blob 上限**：`MAX_BYTES = 2MB`，超出直接拒绝而不截断。
- **PATH 常量唯一来源**：所有 URI PATH、CALL_* 方法名、PROVIDER_AUTHORITY 集中在 `Consts`，不得散落字符串。
- **反射探测不使用异常驱动正常路径**：`ReflectFields.find` / `get` / `set` / `isMissing` 对外不抛出字段不存在异常，`resolve` 内部的三态返回值决定缓存是否写入；`isMissing` 仅命中缓存，不在未命中时触发解析。
- **日志短路在参数构造前**：`CallLog.record.add` 先在 verbose 开启时才拼长串（v484），避免每条注入都在 verbose 关闭时白造 StringBuilder。
- **Catalog 更新源可运行时切换**：`sourceUrl(ctx)` 读取 Preference `catalog_updater/source_url`，为空则回退 `DEFAULT_URL`；设置时校验必须以 `http://` 或 `https://` 开头。
- **Catalog URL 单一事实点**：更换仓库只需改 `CatalogUpdater.DEFAULT_URL` 一行（目前指向 `https://raw.githubusercontent.com/Ctrl-Ling/MIJIA-device-simluate/main/app/src/main/assets/catalog/catalog.bin`）。
- **MAC 判定口径单一**：`Mac.normalize` / `isSimulated` 是唯一的实现，不再在每个 BLE stub 里各写一份（v509 收口）。
- **模块级系统属性开关单一入口**：`ModuleFlags.systemFlag` 集中从 `SystemProperties` 读标志（v509 收口），避免不同 stub 认不同的开关。`bleConnect()` / `lockBle()` 分别封装 `persist.mijia.bleconn`、`persist.mijia.lockble`，取值不是 `"0"` 即视为开，读不到属性退回 fallback。
- **布尔 / 短值转换口径单一**：`Values.asBool` 与 `brief` 是唯一实现，供 `HaBridge` 与面板 hook 共用（v509 收口）。
- **dp / 颜色 / text 换算唯一入口**：`Ui.dp()`、`Ui.text()` 与四种提示色常量集中管理（v507 收口），消除原先在 8 个类里各写一份密度换算导致的变体。
- **源码 Author 行与维护者追踪**：配置相关文件头统一标注 `Author: Ctrl-Ling` 与 `Last Modified By/At`，便于追溯最后改动人及时间（如 `SimConfig.java` 最后一行为 `2026-12-09 09:53:00 +08:00`）。
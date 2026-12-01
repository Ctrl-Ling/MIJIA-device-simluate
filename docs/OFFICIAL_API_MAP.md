# 官方 API → 宿主实现 → 模块 Hook 映射表

本文件把小米 IoT 开发者文档里的公开能力，对应到米家 App（11.10.623）里的宿主实现类/方法，
再对应到本模块的挂点与本地替代实现。用途：版本升级后按这张表逐项回归，避免「哪条链路挂了全靠猜」。

> 约定：`宿主` 指 `com.xiaomi.smarthome` 里的真实类（名字可能随版本混淆）；`模块` 指本仓库的 Hook/核心类。
> 表中标「本地替代」的，是假设备云端不存在、由模块就地实现官方语义的能力。

## 1. 设备生命周期

| 官方能力 | 宿主实现（已知） | 模块 Hook / 实现 | 说明 |
| --- | --- | --- | --- |
| 删除/解绑设备（`miIO.restore` 语义） | `Home#removeDevice` / `DeviceManager#removeDevice`（名字随版本） | [DeviceRemovalHook.java](../app/src/main/java/com/mijia/devicesim/hook/DeviceRemovalHook.java) + [MainActivity.java](../app/src/main/java/com/mijia/devicesim/ui/MainActivity.java) | 只观测删除入口，写墓碑；界面确认后同步删本地配置。文案明确「关联自动化会失效」 |
| 本地状态重置 | 无（假设备无云端） | `StateBridge.resetDevice` / `DeviceStateStore.resetDevice` | 删除/手动重置时清状态与采样节流表 |
| 设备列表注入 | `HomeManager`/频次设备仓库/`Home#getDids` 等 | `DeviceListHook` / `FreqDeviceHook` / `HomeRoomDeviceHook` / `NormalRoomDeviceHook` / `RoomDidsHook` | 真设备行一律不删不过滤 |

## 2. 房间 / 家庭

| 官方能力 | 宿主实现 | 模块 Hook | 说明 |
| --- | --- | --- | --- |
| 房间列表 | `Home#getRoomList()` | `HomeRoomDeviceHook` / `HomeScope.captureHome` | 推 homes.json 给界面选房间 |
| 设备归属房间 | `Room#getDids()` | `RoomDidsHook` | **先按 roomId 匹配，roomName 兜底**；房间改名不断链 |
| 房间改名/移动 | `Room#name` 变化 | 同上（roomId 稳定） | 老配置无 roomId 时才按名字匹配 |
| 聚合 tab（常用/全部） | 房间仓库 `(String)->List` | `NormalRoomDeviceHook` | 聚合 tab 补全部，真实房间按 roomId/名字 |

## 3. 属性读写 / 事件

| 官方能力 | 宿主实现 | 模块 Hook / 实现 | 说明 |
| --- | --- | --- | --- |
| `getPropertyValues` | `XmPluginHostApi` 实现类 | `HostApiPanelHook` | 本地状态机应答 |
| `setPropertyValue` | 同上 | `HostApiPanelHook` + `DeviceStateStore.write` | 落状态 → HA 合并下发 → 历史采样 |
| `doAction` | 同上 / `RnDeviceCallStub` | `HostApiPanelHook` / `RnDeviceCallStub` | 动作本地接受 |
| RN `batchdevicedatas` / `prop.get/set` / `action` | `MIOTServiceModuleCore.callSmartHomeAPI` | `RnCloudStub` | 统一 miIO 应答码（`MiioCode`） |
| 属性历史（SDS） | 官方云端 SDS | [DeviceHistory.java](../app/src/main/java/com/mijia/devicesim/core/DeviceHistory.java) + Provider `/history` | **本地替代**：按秒采样、单设备 1000 条 / 185 天；界面「属性历史」回放 |
| 属性/动作语义键 | `urn:miot-spec-v2:<kind>:<key>:...` | [SpecKeys.java](../app/src/main/java/com/mijia/devicesim/core/SpecKeys.java) | 转发/HA 对齐统一用语义键，不按私有枚举 |

## 4. 定时 / 自动化

| 官方能力 | 宿主实现 | 模块实现 | 说明 |
| --- | --- | --- | --- |
| 本地定时 `on_time` | 云端定时任务 | [LocalTimers.java](../app/src/main/java/com/mijia/devicesim/core/LocalTimers.java) + [LocalTimerRunner.java](../app/src/main/java/com/mijia/devicesim/hook/LocalTimerRunner.java) | **本地替代**：北京时间、分钟精度；存 `SimDevice.extra["timer.n"]`，界面「本地定时」可增删 |
| 自动化场景保存 | `t5n.OooOooo` / `x0p.OooO0OO` | `SceneCreateLocalHook` / `SceneListLocalHook` / `SceneMenuLocalHook` | 本地场景就地判成功并在列表补行 |
| 自动化能力 2.0 元数据 | 控制台「自动化配置」 | `SceneTcaSeedHook` / `SceneTcaDataHook.synthesize` | 按设备自身 spec 现造能力条目（did/sa_id/payload_json 均为模拟设备自己的），不借真实设备 |

## 5. 网络配置

| 官方能力 | 宿主实现 | 模块 Hook | 说明 |
| --- | --- | --- | --- |
| Wi-Fi 扫描页注入 | `RescanWifiV2Activity` + 网格适配器 | `ScanPageHook` | SSID 按官方 `型号("."→"-") + _miap + 4 位` 规则生成 |
| 蓝牙扫描页注入 | `ScanChooseBluetoothDeviceV2` | `BleScanPageHook` | 注入 `BleDeviceGroup`，并写 authType（锁=1、Mesh=5、普通 BLE 无 FE95=3） |
| 靠近配网 | 宿主系统弹窗 | 无（依赖小米模组与后台开关） | 与模块无关，文档里已注明 |

## 6. 固件 / 耗材 / 百科

| 官方能力 | 宿主实现 | 模块 Hook / 实现 | 说明 |
| --- | --- | --- | --- |
| 固件检查 / OTA | `XmPluginHostApi#checkFirmwareUpdate` 等 | `HostApiPanelHook`（OTA_NONE） | 假设备统一回 null = 无新固件，屏蔽红点/升级入口 |
| 设备百科 / 介绍 | 云端详情接口 | `HostApiPanelHook`（DESC）+ `DeviceCatalog.detailFields` | 本地 catalog 详情字段优先，缺失回「名字（型号）」 |
| 耗材百分比 | 属性 `prop.*`（如滤芯寿命） | `DeviceStateStore` 既有属性通道 | 耗材本质是属性，已在 spec 属性里读写；未单列 UI |

## 7. 安全 / 密码

| 官方能力 | 宿主实现 | 模块 Hook | 说明 |
| --- | --- | --- | --- |
| 门锁蓝牙密码 | `MIOTServiceModuleCore#verifyLockPassword` | `LockPasswordBypass` | 仅模拟 did；**默认关**，模块设置「安全密码绕过」或 `persist.mijia.lockpw=1` 才开 |
| 账号安全密码弹窗 | `PaymentCheckPasswordActivity` 失败回调 | `SecurityPasswordBypass` | **默认关**；同上开关或 `persist.mijia.secpwd=1` |

## 8. 方言 / 应答规范

| 官方规范 | 模块实现 | 说明 |
| --- | --- | --- |
| miIO 应答码 `0 / 1 / -70xxxyzzz` | [MiioCode.java](../app/src/main/java/com/mijia/devicesim/core/MiioCode.java) | RN 两条通道统一使用；siid/piid 必须是数字 |
| did 回显一致 | `MiioCode.echoDid` + 两条 RN 通道 | 应答 did 一律取请求 did |
| 本地节流/去抖 | `HaBridge.onPropertyWritten`（180ms 合并）、`DeviceStateStore` 400ms 落盘、历史 1s 采样 | 滑条连发只发最后一次 |

## 9. 本轮 15 点落地状态

| # | 优化点 | 状态 | 位置 |
| --- | --- | --- | --- |
| 1 | 删除设备级联清理 | 已实现 | `MainActivity.confirmDelete` + `StateBridge.resetDevice` + `VoiceRuleStore` |
| 2 | 米家侧删除反向同步 | 已实现（确认框） | `DeviceRemovalHook` + `syncRemovedFromHost` |
| 3 | 房间改名/移动跟随 | 已实现（roomId 优先） | `SimDevice.roomId` + `RoomDidsHook`/`HomeRoomDeviceHook`/`NormalRoomDeviceHook` + 编辑页 |
| 5 | 本地定时/倒计时 | 已实现（开关定时，分钟精度） | `LocalTimers` + `LocalTimerRunner` + 行菜单 |
| 6 | 属性历史 SDS | 已实现（本地 1000 条/185 天） | `DeviceHistory` + Provider `/history` + 行菜单回放 |
| 8 | 固件升级统一「无新固件」 | 已实现（按方法名挂载） | `HostApiPanelHook.OTA_NONE` |
| 9 | 耗材/百科/推送本地补齐 | 部分实现（百科；耗材走属性通道） | `HostApiPanelHook.DESC` |
| 10 | 官方错误码统一 | 已实现 | `MiioCode` + `RnCloudStub` / `RnDeviceCallStub` |
| 11 | Spec 语义键统一 | 已实现 | `SpecKeys` + `ForwardAligner` |
| 13 | 自动化能力 2.0 | 已覆盖（沿用现有合成层） | `SceneTcaDataHook.synthesize` 已按设备自身 MIoT spec 现造触发/条件/动作条目（did/sa_id/payload 全是自己的），本轮未改 |
| 14 | BLE auth_type | 已实现（锁=1/Mesh=5/普通=3） | `BleScanPageHook.applyAuthType` |
| 15 | 配网 SSID/引导 | 已核对（SSID 规则与官方一致；catalog 无 `name_smartconfig` 字段，未改生成式） | `ScanPageHook.ssidFor` |
| 18 | 密码绕过默认策略 | 已实现（默认关闭 + 显式开关） | `SimConfig.passwordBypass` + 两个 bypass + 设置多选 |
| 19 | 本地节流/合并 | 已实现 | `HaBridge` 180ms 合并 + 历史按秒采样 |
| 20 | 官方 API 映射表 | 已实现 | 本文件 |

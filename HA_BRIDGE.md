# HA 双向同步桥接（Home Assistant ↔ 米家模拟设备）

本 fork 在原版 MIJIA-device-simluate 基础上增加了一个桥接层：让米家 App 里的模拟设备与 Home Assistant 的实体双向同步。这样在 HA 里改了状态，米家面板能看到；在米家面板点开关，HA 里的真实设备会跟着动作。语音入口（小爱）另说，这一层只负责"假设备 ↔ HA"的状态打通。

提交：`56e73ad`（feat: add Home Assistant two-way sync bridge for simulated devices）

## 改了什么

| 文件 | 改动 |
|---|---|
| `app/src/main/java/com/mijia/devicesim/bridge/HaBridge.java` | 新增。核心桥接类 |
| `core/DeviceStateStore.java` | 新增 `applyRemote()`：HA 回写只改状态机、不回调 HA，避免回环 |
| `hook/HostApiPanelHook.java` | 面板写属性 / 触发动作后，调 `HaBridge.onPropertyWritten` / `onAction` 下发到 HA |
| `hook/DeviceListHook.java` | 米家读设备列表时调 `HaBridge.pollThrottled`，轮询挂在米家进程，不怕 MIUI 杀模块进程 |
| `hook/XposedEntry.java` | bootstrap 时调 `HaBridge.init` |

没有改 `SimConfig` / `SimDevice` / UI，全部复用现有的 `extra` 字段。所有网络失败都被吞掉，绝不影响真设备。

## 怎么用

### 1. 编译

```bash
./gradlew assembleDebug
```

需要 JDK 17 + Android SDK。装到手机后 LSPosed 启用本模块，作用域勾米家，重启米家。

### 2. 配置 HA 连接

生成一个 HA 长期访问令牌（HA → 个人资料 → 安全 → 长期访问令牌），把 `ha.json.example` 改成实际值，push 到手机：

```bash
adb shell mkdir -p /data/local/tmp/mijia_devicesim
adb push ha.json.example /data/local/tmp/mijia_devicesim/ha.json
adb shell chmod 600 /data/local/tmp/mijia_devicesim/ha.json
```

`ha.json` 字段：

- `enabled`：总开关
- `baseUrl`：HA 地址，如 `http://192.168.1.10:8123`
- `token`：长期访问令牌
- `pollMs`：状态轮询间隔，默认 1500ms，最小 500ms

文件支持热改：改完 mtime 变了就重新载入，不用重启米家。

### 3. 给假设备加映射

在每台模拟设备的 `extra` 里填（用模块的"导入/导出配置"），字段：

| 字段 | 说明 |
|---|---|
| `haEntityId` | **必填**，HA 实体 id，如 `light.living_room` |
| `haProp` | 状态写到假设备的哪个属性，默认 `2:1` |
| `haOn` / `haOff` | 开关类服务，如 `light.turn_on` / `light.turn_off`；不填则按实体 domain 自动拼 `turn_on`/`turn_off` |
| `haAttr` | 从 HA attributes 取值（如 `brightness`），不填则取 `state` |
| `haNumService` / `haNumAttr` | 数值属性回写：服务名 + 参数名，如 `light.turn_on` + `brightness` |
| `haActionService` | 按钮动作对应的服务 |
| `haActionPayload` | 动作的额外参数，JSON 字符串，如 `{"brightness_pct": 50}` |

参考 `sim_devices_example.json`（灯 + 插座两台示例）。

### 4. 验证

- 米家面板点开关 → HA 实体变化
- HA 里改实体状态 → 米家面板约 1.5 秒内刷新
- LSPosed 日志里搜 `HaBridge` 能看到载入、命令下发等记录

## 同步上游后如何重打补丁

上游更新后，本 fork 的桥接改动可能冲突。工作区里的 `apply_ha_bridge_patch.py` 是幂等的补丁脚本：

```bash
python apply_ha_bridge_patch.py <上游仓库根路径>
```

已打过的锚点会自动 SKIP，未打的会补上并备份原文件为 `*.ha-bridge-orig`。脚本兼容 CRLF/LF 两种换行符。

## 限制

- 语音入口不在这层：喊小爱 → HA 的口令映射还没做，需要另接（Hook 小爱 App 或轮询小爱对话记录）
- HA 与手机要同局域网
- 假设备仍只在这台装了 LSPosed 的手机的米家里可见
- 本机无 JDK/Android SDK，**未做完整编译验证**，需要你在自己环境编译一次真机验证

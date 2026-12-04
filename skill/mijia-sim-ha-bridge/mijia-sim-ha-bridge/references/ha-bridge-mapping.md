# HA 桥接：模拟设备 → Home Assistant 实体

## 原理一句话

米家面板对假设备的一次读/写/动作，被 Hook 转成对 HA REST API 的 GET/POST；HA 侧实体状态被轮询，回写进本地状态机让米家面板刷新。桥接层核心是 `bridge/HaBridge.java`，配合 `core/DeviceStateStore.applyRemote()` 做 HA→米家回写时不回调 HA，避免回环。

## 三条数据通道（理解这个才不会"改了没生效"）

米家进程读配置按 **root 兜底文件 → Provider 实时 → 本地镜像** 顺序，读到任一条就停，并上报 `configSource`（`root`/`provider`/`mirror`/`none`）。

1. **root 兜底文件**（优先级最高）：`/data/local/tmp/mijia_devicesim/` 下 `config.json`、`state.json`、`specs/<model>.json`。可离线灌配置做 A/B 回归；但**界面保存会被它盖住**，主界面和调试页检测到此层会提示。
2. **Provider 实时**（默认）：界面写 → 模块 `files/config.json` → Provider `call()` → 米家读，`notifyChange` 立刻热重载，**不用重编、不用杀进程**。
3. **本地镜像**：每个进程各自在 `files/mijia_devicesim_config.json` 留 last-known-good，前两条都读不到时顶上，冷启动不空转。

原因：MIUI 的 `WakePathChecker` 禁止米家这类后台应用拉起模块进程，Provider 跨进程访问会抛 `Unknown authority`，看起来像"配置空了"。两个无定时器对策：界面每次打开都 `notifyChange` 喊一嗓子；Provider 读失败不缓存空配置，等下次真正要用时自动重试。

查看当前走哪条：
```
adb shell content call --uri content://com.mijia.devicesim.provider/config --method getReport
```
看 `configSource` / `configDevices` / `injectDevices`。

## 指导用户做初始连接配置（可直接照念的步骤）

1. 用户先在 HA 生成长期访问令牌：HA → 个人资料 → 安全 → 长期访问令牌，复制。
2. 打开模块 → 右上角「⋮」→「HA 连接设置」。
3. 勾"启用 HA 双向同步"；地址填 `http://<HA的IP>:8123`（注意是 http 加端口，末尾不要斜杠）；粘贴令牌；轮询间隔默认 1500ms，最小 500ms。
4. **先点"测试连接"再保存**——测试的是输入框当前值，不用先保存。判读：
   - 绿字 = 通；
   - 401 = 令牌错/失效；
   - 404 = 地址不是 HA（端口或路径错）；
   - 连不上 = 网络不通，或 `100.74.x.x` 这类 Tailscale 地址手机没连上 Tailscale。
5. 保存。配置写进 config.json，Provider `notifyChange` 让米家进程当场热重载。
6. 老版本 push 的 `/data/local/tmp/mijia_devicesim/ha.json` 仍可读，但**一旦在 app 里填了地址就以 app 配置为准**，点"清空"可切回文件兜底。

## 映射字段全表（长按设备 →「HA 映射」）

| 字段 | 说明 |
|---|---|
| `haEntityId` | **必填**，HA 实体 id，如 `light.living_room` |
| `haProp` | 状态写到假设备的哪个属性，默认 `2:1` |
| `haOn` / `haOff` | 开关类服务，如 `light.turn_on` / `light.turn_off`；不填则按实体 domain 自动拼 `turn_on`/`turn_off` |
| `haAttr` | 从 HA attributes 取值（如 `brightness`），不填取 `state` |
| `haNumService` / `haNumAttr` | 数值属性回写：服务名 + 参数名，如 `light.turn_on` + `brightness` |
| `haActionService` | 按钮动作对应的服务 |
| `haActionPayload` | 动作额外参数，JSON 字符串，如 `{"brightness_pct": 50}` |

留空字段自动清除；"清空映射"一键移除。字段都存在 `SimDevice.extra` 里，没有新增数据模型。

### 服务路径写法（踩过 404 的坑）

服务名点号写法必须转成斜杠：
```java
// "light.turn_on" -> "/api/services/light/turn_on"
private static String servicePath(String service) {
    String s = service == null ? "" : service.trim();
    int dot = s.indexOf('.');
    if (dot > 0 && !s.contains("/")) s = s.substring(0, dot) + "/" + s.substring(dot + 1);
    return "/api/services/" + s;
}
```
写 `light.turn_on` 却直接拼到 `/api/services/light.turn_on` 会 404。

## 高级映射：caseMap / numOffset（一设备多实体、档位偏移）

当米家一个枚举属性要按值分发到不同 HA 实体，或数值要偏移时，用 `HaBridge.Rule` 的扩展字段：

- **`caseMap`**：米家枚举值 → 不同 HA 实体，互斥。真实案例（除醛仪）：米家 `2:4` 的 `0自动/3睡眠/5最爱/6关机`，映射到 HA 三个独立 switch——自动→智能开关、睡眠→睡眠开关、最爱→母婴开关；关机时全部关。
- **`numOffset`**：数值下发/回写加偏移。案例：米家 `2:5` 档位 `0/1/2` 映射 HA 的 `2/3/4`，`numOffset=2`。

两个方向（米家→HA 下发、HA→米家回写）都要接，否则界面回显错位。

## 同步节流

- `HaBridge.onPropertyWritten` 做 180ms 合并，滑条连发只发最后一次。
- `DeviceStateStore` 400ms 落盘；属性历史按秒采样（单设备 1000 条 / 185 天）。
- 轮询默认 1500ms，挂在米家进程（`DeviceListHook` 读设备列表时调 `pollThrottled`），不怕 MIUI 杀模块进程。

## 验收与排错

- 米家面板点开关 → HA 实体变化；HA 改实体 → 面板约 1.5s 刷新。
- 实时调试里看最近控制流水：`op=HA`，`in=/api/services/...`，`out=HTTP 200`。
  - `HTTP 400` 多半是服务路径/参数名错（见上）。
  - `401` 令牌错。
  - 流水里根本没有 HA 行 = 面板所在子进程没被注入，或该设备开了转发（转发与 HA 互斥）。
- 语音命中但小爱答"我还在学习中"：看 VOICE 流水 out，401=令牌错，200 仍无反应=HA 侧实体问题。
- "本地那条正常不代表 HA 那条也正常"——两条路线独立，分开验。

## Haier 中央空调映射实战（v404–v405，第三方空调范本）

五台 Haier 中央空调（`9784479287`/`9526415185`/`9008412408`/`9378673484`/`9088948174`，家庭 `504001865015`）按美的空调需求映射到米家，配置整包一次导入（按 DID 增量合并：新增/覆盖/跳过，同 DID 不重复建设备）。踩过的坑：

- **enumMap 多对一，反查取第一个匹配项**：`miEnum()` 反查 HA 值→米家值时取 enumMap 里**第一个**匹配项。风速若写 `7:high,8:high`，HA 回写 `high` 会掉到 7（低档）。正确写法把期望回写值放最前：`0:auto,8:high,7:high,6:high,5:medium,4:medium,3:medium,2:low,1:low`（high→8 最高档）。
- **HA 侧 `climate.fan_modes` 只有 auto/low/medium/high**，`high` 即最高档（设备实际约 80%，不存在 100% 可控档位）。别在 HA 侧造 100% 档。
- **模式切换自动重置风速**：`hvac_mode` 规则切换模式（值真变化，米家/HA 两侧均可）会自动把同设备 `fan_mode` 重置成 enumMap 里的 auto；电源规则（enumMap 含 off）不触发。可用 `modeResetFan=false` 关闭。
- **电源 Boolean 别被 enumMap 拦截**（v404）：`HaBridge` 下发时，仅当 value 是 Boolean（或「非 enum 且字符串」）才当开关处理；enumMap 非空时字符串值不应误判。判断式：
  ```java
  boolean isEnum = !enumMap.isEmpty();
  Boolean bool = (value instanceof Boolean) ? asBoolean(value)
      : ((!isEnum && value instanceof String) ? asBoolean(value) : null);
  ```
  否则米家点电源 HA 无反应。
- **温湿度**：湿度走百分比 `numScale`/`numOffset` 对齐；HA 主状态不要污染数值属性（v396 已修）。

## 同步上游后重打补丁

工作区有幂等脚本 `apply_ha_bridge_patch.py`：
```bash
python apply_ha_bridge_patch.py <上游仓库根路径>
```
已打过的锚点自动 SKIP，未打的补上并备份 `*.ha-bridge-orig`，兼容 CRLF/LF。

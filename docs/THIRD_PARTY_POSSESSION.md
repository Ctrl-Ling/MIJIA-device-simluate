# 用第三方设备「夺舍」米家设备：可行性与方案

> 需求：像 HA 集成里的假设备夺舍米家设备那样，用已接入米家的通用第三方设备
> （情景 mesh 开关、射频控制器等）来「夺舍」成另一类米家设备（如电动窗帘），
> 在米家里得到窗帘的设备界面与控制点，实现升降/开合/开关灯等，实际动作落到第三方设备。

## 结论

**这个能力在现有架构里已经实现了 80%，剩下的主要是配置工作，不是重新造轮子。**
现有「假设备 ↔ HA 实体」桥接本身就是一次完整的夺舍：米家看到的是一台由本模块伪造的
设备（假 did + 型号 + spec 界面），读数和动作都由本地状态机 / HA 应答。
把 HA 侧的后端从「真正的 HA 窗帘实体」换成「射频控制器 / mesh 开关」，
对模块来说只是 `haMap` 里服务名和参数不同，**无需改一行代码**。

真正需要动手的只有两处缺口，都有明确做法（见下文「待开发」）。

## 现有架构怎么实现夺舍的（三层）

| 层 | 现有机制 | 关键代码 |
|---|---|---|
| 身份层：米家显示成什么设备 | 假设备用 `model` 冒充某型号；spec 按型号取（内置 assets/specs + 在线官方库），决定米家出什么控件界面 | `DeviceListHook.specOf` → `SpecRepository.forModelOnline`；`SimDevice.model` |
| 读数层：状态从哪来 | `initialProps` 本地状态机；HA 开启时 `HaBridge.pollThrottled` 轮询 HA 实体、按 `haMap` 回写米家 props | `DeviceStateStore`、`HaBridge.pollNow` |
| 动作层：按钮按下去做什么 | 面板 setProperty / doAction 被 Hook 拦截，查 `haMap` 转成 HA service POST | `HostApiPanelHook`、`SpecPanelHook`、`HaBridge.onAction` |

设备的全部定义在 `SimDevice`：
- `did`：占用 `9` 开头的 10 位保留段（`Consts.isSimulatedDid`），这是"我造的"身份；
- `model`：米家型号，决定 spec / 界面；
- `initialProps` / `extra.haMap`：读数与动作的映射规则。

`haMap` 每项支持的字段（`HaBridge.Rule`）：
`haEntityId`（HA 实体）、`haProp`（读到哪个米家属性，默认 `2:1`）、`haAttr`（读哪个 HA 属性）、
`haOn`/`haOff`（开关服务）、`haNumService`/`haNumAttr`（数值服务）、
`haActionService`/`haActionPayload`（动作服务）、`read=false`（不回写）。

## 用射频控制器夺舍电动窗帘：怎么配

假设 HA 里已有一个射频控制器实体（比如 `switch.rf_controller` 或 `button.press`），
米家想显示成一台电动窗帘并可升降：

1. **加一台假设备**：model 填一个真实窗帘型号（让米家出窗帘 spec 与控件界面）。
   注意：现内置 specs 只有 10 个、无窗帘，但 `forModelOnline` 会按型号在线取官方 spec，
   所以填真实型号即可；若某型号在线取不到，把该 spec JSON 放进 `assets/specs/<model>.json`。
2. **配读数**：若射频控制器不回报开合度，就用 `initialProps` 固定一个状态
   （如全关 0%），米家界面仍能显示；若 HA 侧有状态传感器，用 `haMap` 的 `haProp`/`haAttr` 回写。
3. **配动作**：把窗帘 spec 的 open/close/stop/pause 动作（aiid）通过 `haMap` 的
   `haActionService` 映射到射频控制器的服务。例如：
   - 窗帘「打开」→ `switch.turn_on`（发一条射频学习码对应的开关）
   - 窗帘「关闭」→ `switch.turn_off`
   - 若射频控制器是"发码"型，可能需要预先把「升/降/停」录成 HA script/scene，
     再映射到 `script.turn_on` + `haActionPayload`（指定 entity_id）。

**关键点**：动作映射的粒度受限于第三方设备本身。射频控制器通常只能"发某个码"，
无法真正回报"窗帘现在开到 37%"。所以读数层要么用本地状态机模拟，
要么在 HA 侧补一个状态传感器。**能做到"控制点像窗帘、能升降开合"，
但"真实开合度反馈"取决于第三方设备是否上报状态**。

## 待开发的两处缺口

### 缺口 1：在线 spec 取不到时的兜底（推荐先做）

`forModelOnline` 依赖在线取官方 spec。若某窗帘型号取不到，米家出不了正确界面。
做法：把常用窗帘型号的 spec JSON 放进 `assets/specs/`，与现有 10 个内置 spec 同目录。
这是纯数据工作，风险为零。

### 缺口 2：把"夺舍"做成界面里的一键模板（易用性）

现状：`haMap` 要在设备编辑页逐项手填，普通用户门槛高。
做法：在设备编辑页加一个「设备模板」下拉，选「电动窗帘（射频控制器）」后自动填入：
预设 model、spec、`haMap` 动作映射骨架。用户只需改 HA 实体名。
这是 UI 增强，不改核心链路。

## 边界与风险

- **不是真设备**：米家自动化里它是一台本地模拟设备，云端不认；跨设备联动（如"开门后开窗帘"）
  若走米家云端自动化会失效，除非联动也在本机 Hook 链路内。
- **状态真实性**：射频/红外类设备多为单向发码，没有状态回读，读数靠本地状态机模拟，
  存在"界面显示与真实状态不同步"的可能。用 HA 侧状态传感器可缓解。
- **型号需真实存在**：`model` 必须是米家真有的型号，否则 spec 取不到、界面出不来。
- **高危设备跳过**：门锁类在 `VoiceAutoGen.skipDevice` 里被跳过；夺舍也建议避开门锁、
  燃气等安全相关设备，防止误操作。

## 建议的推进顺序

1. 先确认你 HA 里射频控制器的**具体实体与服务**（是 switch / button 还是 script/scene）。
2. 选一个真实窗帘型号，验证 `forModelOnline` 能否取到 spec，取不到就补内置 spec。
3. 手动配一台假设备跑通（不改代码），确认米家出窗帘界面、按钮能触发射频动作。
4. 跑通后再决定是否做「一键模板」UI，降低以后配置门槛。

只要第 3 步能跑通，这个需求本质就完成了，第 4 步只是锦上添花。

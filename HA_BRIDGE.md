# HA 双向同步桥接（Home Assistant ↔ 米家模拟设备）

本 fork 在原版 MIJIA-device-simluate 基础上增加了一个桥接层：让米家 App 里的模拟设备与 Home Assistant 的实体双向同步。这样在 HA 里改了状态，米家面板能看到；在米家面板点开关，HA 里的真实设备会跟着动作。语音入口（小爱）另说，这一层只负责"假设备 ↔ HA"的状态打通。

提交：`56e73ad`（桥接核心）、`b0df997`（文档）、后续提交（app 内可视化配置）。完整历史见 `git log`。

## 改了什么

| 文件 | 改动 |
|---|---|
| `app/src/main/java/com/mijia/devicesim/bridge/HaBridge.java` | 新增。核心桥接类 |
| `core/DeviceStateStore.java` | 新增 `applyRemote()`：HA 回写只改状态机、不回调 HA，避免回环 |
| `hook/HostApiPanelHook.java` | 面板写属性 / 触发动作后，调 `HaBridge.onPropertyWritten` / `onAction` 下发到 HA |
| `hook/DeviceListHook.java` | 米家读设备列表时调 `HaBridge.pollThrottled`，轮询挂在米家进程，不怕 MIUI 杀模块进程 |
| `hook/XposedEntry.java` | bootstrap 时调 `HaBridge.init` |
| `core/SimConfig.java` | 增加 `haEnabled` / `haBaseUrl` / `haToken` / `haPollMs`，随 `config.json` 走 Provider 通道 |
| `ui/MainActivity.java`、`res/menu/menu_main.xml` | 新增「HA 连接设置」菜单和「HA 映射」长按项，全部在 app 里点选填写 |

每台设备的映射仍复用现有 `SimDevice.extra` 字段（界面长按即可编辑），没有新增数据模型。所有网络失败都被吞掉，绝不影响真设备。

## 怎么用

### 1. 编译

```bash
./gradlew assembleDebug
```

需要 JDK 17 + Android SDK。装到手机后 LSPosed 启用本模块，作用域勾米家，重启米家。

### 2. 配置 HA 连接（App 内完成，无需 adb / root）

1. HA → 个人资料 → 安全 → 生成长期访问令牌。
2. 打开模块管理界面 → 右上角菜单 → **HA 连接设置**：
   - 勾选「启用 HA 双向同步」
   - HA 地址：`http://192.168.1.10:8123`
   - 粘贴长期访问令牌
   - 轮询间隔默认 1500ms（最小 500ms）
3. 点**保存**。配置写进 `config.json`，经 ContentProvider `notifyChange` 让米家进程当场热重载——不用重启米家，不用 push 文件。

> 兼容性：老版本 push 的 `/data/local/tmp/mijia_devicesim/ha.json` 仍作为兜底可读；但一旦在 app 里填了 HA 地址，就以 app 配置为准（界面点「清空」可切回文件兜底）。

### 3. 给假设备加映射（App 内完成）

编辑页 → **「HA 映射设置」** → 三个按钮：**整机自动识别**（按 spec 一次配齐）、**从 HA 选实体**（单条反向映射）、**编辑当前配置**（改已有映射）。弹窗底部也能直接改 JSON 数组。一条规则对应一个属性 ↔ 一个 HA 实体的映射，多条规则统一存进设备的 `extra.haMap` 数组：

| 字段 | 说明 |
|---|---|
| `prop` | **必填**，假设备的属性 `siid:piid`，如 `2:1` / `2:4` / `4:7` |
| `entity` | **必填**，HA 实体 id，如 `light.living_room` |
| `attr` | 从 HA attributes 取值（如 `brightness`），不填则取 `state` |
| `on` / `off` | 布尔服务，如 `light.turn_on` / `light.turn_off`；不填则按实体 domain 自动拼 `turn_on`/`turn_off` |
| `numService` / `numAttr` | 数值属性回写：服务名 + 参数名，如 `climate.set_temperature` + `temperature` |
| `actionService` / `actionPayload` | 按钮动作对应的服务与额外参数（JSON 字符串，如 `{"brightness_pct": 50}`） |
| `enumMap` | 枚举转换表 `米家整数:HA字符串,...`，如 `2:cool,3:dry,4:fan_only,5:heat,6:auto`；多对一时把期望回写值放最前 |
| `caseMap` | 一个米家枚举 ↔ 多个 HA 开关（互斥组），如 `3=switch.睡眠,5=switch.母婴,0=switch.智能` |
| `enumRound` | `"true"` = enumMap 双向对不上时按最近值吸附。用于「米家固定挡位 ↔ HA 0-100 百分比」这类折算（7 挡 → 14/29/43/57/71/86/100，回读时取最近一档）；`自动`/`关`这类档位不参与吸附。「从 HA 选实体」自动生成的这类规则会自动写它 |
| `numOffset` / `numScale` | 数值偏移与缩放（先缩放后偏移：HA=mi*scale+offset） |
| `read` | `"false"` 表示 HA→米家不回写这条，默认回写 |
| `modeResetFan` | `"false"` 关闭「切换 hvac_mode 时把风速重置为 auto」，默认开启 |

### 门锁（lock）怎么写

HA 的锁服务 `lock.lock` / `lock.unlock` **不带参数**，状态又只有 `locked` / `unlocked`，所以门锁规则是「enumMap 对状态 + on/off 决定调哪个服务」：

```json
[{"prop":"3:1","entity":"lock.front_door","on":"lock.unlock","off":"lock.lock","enumMap":"0:unlocked,1:locked"}]
```

- **enumMap 第一条 = 调 `on` 时对应的值**，所以 `unlocked` 必须排第一（米家 0 = 未锁）；
- 米家点开锁写「未锁」→ 命中第一条 → 调 `lock.unlock`；写「已锁」→ 调 `lock.lock`；
- HA 改锁 → `locked`/`unlocked` 反查成 1/0 同步到米家，面板状态跟着变；
- 编辑页「从 HA 选实体」选到 `lock.*` 时已能自动生成这条；spec 没写清方向时会按 0=未锁 / 1=已锁 生成并标「需确认」，显示反了把两个值对调即可；
- 电量：HA 锁实体 attributes 带 `battery_level` 时，会再自动生成一条只读规则；
- 只配 `on`/`off` 不带 `enumMap` 也能开锁，但**状态不会回显**（HA 的 `locked` 灌不进 0/1）。

### 下拉选择器（select / input_select）怎么写

新版第三方集成常把「工作模式」做成一个下拉选择器：实体是 `select.*`，**没有 on/off**，主状态就是当前选项字符串（中文，如「智能」），服务是 `select.select_option`，参数是 `option`。这类属性用「enumMap 双向对值 + numService/numAttr」写：

```json
[{"prop":"2:4","entity":"select.zhi_neng_chu_quan_yi_pro_max_gong_zuo_mo_shi","enumMap":"0:智能,3:睡眠,5:母婴","numService":"select.select_option","numAttr":"option"}]
```

- 米家写 3 → `select.select_option(option="睡眠")`；HA 改成「智能」→ 反查成 0 同步到米家；
- **enumMap 里的字符串必须和 HA 的 `options` 一字不差**（大小写不敏感、整串比较）。写成「睡眠」而实体选项叫「睡眠模式」，HA 会直接拒收；
- 编辑页「从 HA 选实体」选到 `select.*` 时能自动生成：选项名与米家枚举名对得上就直接用 HA 原串；一个都对不上但数量一致时按顺序推断并标「需确认」；数量也不一致的（如「设备位置」这种选择器）不生成候选；
- `input_select.*` 同理，服务名自动用 `input_select.select_option`。

**混合模式：一部分档位走 select 选项、一部分走独立 switch。** 有些集成只把部分模式做成 select（如「智能/强效/母婴」），米家那边还有一档「睡眠」没有对应选项，用户在 HA 里另建了一个 switch 表示它。这时给 caseMap 的每一项加第 4 段「参数」，让没有 on/off 语义的实体也能按档位下发：

```json
{"prop":"2:4","entity":"select.zhi_neng_chu_quan_yi_pro_max_gong_zuo_mo_shi",
 "caseMap":"0=select.zhi_neng_chu_quan_yi_pro_max_gong_zuo_mo_shi|select.select_option||option=智能,3=switch.zhi_neng_chu_quan_yi_pro_max_shui_mian_mo_shi,5=select.zhi_neng_chu_quan_yi_pro_max_gong_zuo_mo_shi|select.select_option||option=母婴"}
```

- 第 4 段格式 `k=v&k2=v2`，会原样合并进下发的 payload；
- 带参数段的项在别的档位命中时**不发关**（select 没有 turn_off，发了会被 HA 拒绝），只发命中那项；
- 读回：带参数段的项拿实体状态与该参数值**整串比**（select 的 state 就是选项名），不带参数的项仍按 on/off 判定；布尔状态不参与参数比对；
- 读回时间戳取命中的那一项，不是规则的主实体。

除醛仪 Pro Max 完整一份（电源、模式混合、档位、净化、浓度、超标、童锁）：

```json
[{"prop":"2:1","entity":"switch.zhi_neng_chu_quan_yi_pro_max_dian_yuan","on":"switch.turn_on","off":"switch.turn_off"},
 {"prop":"2:4","entity":"select.zhi_neng_chu_quan_yi_pro_max_gong_zuo_mo_shi","caseMap":"0=select.zhi_neng_chu_quan_yi_pro_max_gong_zuo_mo_shi|select.select_option||option=智能,3=switch.zhi_neng_chu_quan_yi_pro_max_shui_mian_mo_shi,5=select.zhi_neng_chu_quan_yi_pro_max_gong_zuo_mo_shi|select.select_option||option=母婴"},
 {"prop":"2:5","entity":"number.zhi_neng_chu_quan_yi_pro_max_qiang_xiao_dang_wei","numService":"number.set_value","numAttr":"value","numOffset":2},
 {"prop":"2:6","entity":"fan.zhi_neng_chu_quan_yi_pro_max_qiang_xiao_jing_hua","on":"fan.turn_on","off":"fan.turn_off"},
 {"prop":"3:4","entity":"sensor.zhi_neng_chu_quan_yi_pro_max_jia_quan_nong_du"},
 {"prop":"6:1","entity":"binary_sensor.zhi_neng_chu_quan_yi_pro_max_jia_quan_chao_biao","enumMap":"0:false,1:true"},
 {"prop":"8:1","entity":"switch.zhi_neng_chu_quan_yi_pro_max_tong_suo","on":"switch.turn_on","off":"switch.turn_off"}]
```

留空的字段会自动清除，点「清空映射」可一键移除整条规则。`sim_devices_example.json`（灯 + 插座两台示例）是可以直接导入的 haMap 格式样例。旧版 `haEntityId` / `haProp` / `haOn` 等单映射键仍兼容读取，但新增配置请统一用 haMap 数组。

### 档位比 HA 百分比值多的时候

有些米家空调规格里列了 8 个风速值（最后一档写作 `Max档`），但面板上只能选到 1–7。这类名字里带 Max / 最大 / 强力 的顶档，生成时**默认就是「（忽略）」**；面板上真有这一档，在确认页的下拉里改回来即可。剔掉之后会按剩下的档位数重算百分比落点。

即便剔掉了，HA 侧的可落点百分比也可能比分段少。以 1104 书房那台为例，下拉是 `20 / 40 / 60 / 80 / 100` 五档加一个「自动」——注意「自动」在集成内部编码成 **`102`** 这种超出 0–100 的值，不是百分比：v468 起这类值不参与折算，而是单独绑到米家的自动档（`0:102`），否则最高一档会吸到 102，米家拨满风、HA 反而显示「自动」，看着就是风速调不动。

档数仍多于百分比落点时，模块不会把两个米家档折成同一个百分比（那会形成 `1:20, 2:20`，回读按最近反查永远命中靠前那档，米家面板自己跳档），而是**同一落点只留一个代表档**，多出来的档在 HA 侧不参与。写入成功的提示里会说明合并了几档。7 档塞 5 个值的结果就是 `0:102,1:20,3:40,4:60,6:80,7:100`（2、5 档被并到相邻档）。

### 切模式 / 开机 → 风速回自动

空调这类设备的常见要求是：换模式、每次开机，风速都从「自动」起步，但之后手动调的风速要能留住。模块默认就按这个来（每条规则上 `modeResetFan` 默认 `true`）：

- 触发点只有两个：`climate.set_hvac_mode` 真的换了模式；电源规则（`2:1` 那种 `0:off,1:on`）从关机变开机。
- **只在值真的变化的那一刻收一次**，之后你在米家或 HA 调的风速不会被再次打回自动。
- **关机不联动**（对已 off 的 climate 发 `set_fan_mode` 多数集成会返回 400）。
- 风速落点默认从 fan 规则的 `enumMap` 反查 `auto`（海尔配置是 `0:auto`），也可以在该规则上写 `modeResetFanValue` 指定某个米家档位。
- 单独不想要就在这条规则上写 `"modeResetFan": false`。

### 整机自动识别（一台设备一次配完）

映射弹窗里除了「从 HA 选实体」，还有一个「整机自动识别」：它一次拉全部实体，按这台米家设备型号的 spec（电源 / 模式 / 档位 / 风速 / 浓度 / 超标 / 童锁…）把能对上的实体一次配成整套 haMap。

- 配对分数 = `domain 契合` + `名称最长公共子串` + `同一 entity_id 前缀加成`，然后做「一个属性只留一条、一个实体只用一次」的全局分配。所以童锁 switch 不会被当成电源，邻居家的「客厅 电源」也抢不走本机 2:1。
- `number` 实体的档位偏移按 `HA min − 米家 range 起点` 自动算（0/1/2 ↔ 2/3/4 这类不用再手写 `numOffset`）。
- 下拉选项只对上一部分时（米家叫「睡眠」、HA 叫「强效」这种译名差），会按顺序补齐并标「需确认」，不再整档跳过。
- 没认出来的属性会在结果里逐条列出来，可手动补一条规则。

已知边界：同型号多台设备、或集成把实体名起得毫无共同时，前缀加成会失效，需要在结果里人工核对；只读传感器只做 HA → 米家单向。

### 编辑已有映射 / 改挂实体（v515–v519）

配好之后要调整，不用整段删掉重配：

- **编辑当前配置**：把 `extra.haMap` 反向展开成同一张确认表——`enumMap`/`caseMap` 还原成逐档当前值、只读数值沿用 `numScale`、布尔属性上的 `enumMap` 原样保留。改完点写入，只覆盖同名 `prop`，其它条目不动。
- **逐档手选**：HA 档数多于米家时先按等距挑（米家 3 档 ↔ HA 4 档 → 1/3/4 档），确认行常显下拉，可逐档改；HA 多出来的档位在提示里列出。
- **改挂实体**（每条规则一个按钮，弹窗带类型 chip + 关键词搜索）：
  - 开关类（规则带 `on`/`off`）：候选放行 `switch` / `input_boolean` / `fan` / `light` / `climate`，选中后 `on`/`off` 自动改写成新域（`climate.turn_on` → `switch.turn_on`）。
  - 只读数值：候选放行 `sensor` / `number` / `input_number`，以及带数值属性的 `climate` / `weather`（自动挑 `current_temperature`、`current_humidity`，没单位时沿用米家侧量纲）。
  - 下发型数值：只在同域里换，避免 `set_value` / `select_option` 串味。
- **单位换算**：只读数值按两侧量纲自动算倍数（µg/m³↔mg/m³=1000、Pa↔kPa=0.001、L/min↔ml/min=0.001），也能在「米家 = HA ÷ N」里手填。
- 首次识别与「编辑当前配置」用同一套候选与文案：带 `on`/`off` 的规则不会被旧配置里的 `read:true` 误判成只读。

### 映射弹窗为什么不再等（v519）

- HA 实体清单在进程内缓存 20 秒（超过 20 秒、2 分钟内先给旧清单再后台刷新），进编辑页和打开映射弹窗时已提前预取，三个入口不再各拉一遍 `/api/states`。
- 整机识别的配对打分（500 实体 × 几十属性）在后台线程执行；属性语义分类与名称索引按属性缓存，热路径从约 190ms 降到约 80ms。

### 4. 验证

- 米家面板点开关 → HA 实体变化
- HA 里改实体状态 → 米家面板约 1.5 秒内刷新
- LSPosed 日志里搜 `HaBridge` 能看到载入、命令下发等记录

## 深入资料

本文只保留 App 内的配置步骤与 `haMap` 字段表。协议细节、真设备转发、排障案例维护在给 AI 助手的手册里，避免两处各写一份：

- [`skill/mijia-sim-ha-bridge/references/ha-bridge-mapping.md`](skill/mijia-sim-ha-bridge/references/ha-bridge-mapping.md) — HA 映射协议与状态对账时序
- [`skill/mijia-sim-ha-bridge/references/real-device-forward.md`](skill/mijia-sim-ha-bridge/references/real-device-forward.md) — 真设备转发配置与限制
- [`skill/mijia-sim-ha-bridge/references/troubleshooting.md`](skill/mijia-sim-ha-bridge/references/troubleshooting.md) — 常见故障与诊断包解读

## 同步上游后如何重打补丁

上游更新后，本 fork 的桥接改动可能冲突。工作区里的 `apply_ha_bridge_patch.py` 是幂等的补丁脚本：

```bash
python apply_ha_bridge_patch.py <上游仓库根路径>
```

已打过的锚点会自动 SKIP，未打的会补上并备份原文件为 `*.ha-bridge-orig`。脚本兼容 CRLF/LF 两种换行符。

## 限制

- 语音入口不在这层：喊小爱 → HA 的口令映射由独立的 `voice/` + `hook/XiaoaiTextHook.java` 实现，见 README「小爱语音控制」章节。这一层仍只负责假设备 ↔ HA 的状态同步。
- HA 与手机要同局域网
- 假设备仍只在这台装了 LSPosed 的手机的米家里可见
- 本机无 JDK/Android SDK，**未做完整编译验证**，需要你在自己环境编译一次真机验证

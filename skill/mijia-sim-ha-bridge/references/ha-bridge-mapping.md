# HA 桥接：连接设置与 haMap 完整参考

## 0. 它怎么工作（一句话）

米家进程里对假设备的读写被 Hook 住，转成对 HA REST API 的调用；另一个方向靠**轮询** HA 的实体状态，回写到假设备的状态机，面板才会跟着变。所以是「下发实时、回写有 1~2 秒延迟」的准双向，不是长连接。

## 1. 连接设置

入口：模块主界面 `更多 → HA 连接设置`。

| 字段 | 填什么 | 默认/限制 |
| --- | --- | --- |
| 地址 | `http://IP:8123`，可省略 `http://`，结尾斜杠会自动去掉 | — |
| 长期访问令牌 | HA → 个人资料 → 安全 → 长期访问令牌 → 创建（只显示一次） | — |
| 轮询间隔 | 毫秒 | 默认 1500，**下限 500**，填更小会被抬到 500 |

保存后通过 Provider 热重载，**不需要重启米家**。

## 2. 「测试连接」怎么读结果

按钮用**输入框里的当前值**直测，不必先保存，可以边改边试。它请求的是 `GET /api/`：

| 返回 | 含义 | 处置 |
| --- | --- | --- |
| 连接成功 · 令牌有效 | 地址与令牌都对 | 保存 |
| `401` / `403` | 令牌错、过期或已撤销 | 重新生成令牌，注意别多复制空格 |
| `404` | 地址指向的不是 HA | 九成是端口写成 80/443，改 8123 |
| 连不上：… | 网络层失败 | 手机与 HA 是否同网段、HA 是否在跑、地址是否写错 |

## 3. haMap 的结构

`haMap` 是一个 **JSON 数组**，每项一条映射，一条只负责一个米家属性 `prop`：

```json
[
  {"prop": "2:1", "entity": "light.living_room", "on": "light.turn_on", "off": "light.turn_off"},
  {"prop": "2:2", "entity": "light.living_room", "attr": "brightness",
   "numService": "light.turn_on", "numAttr": "brightness", "numScale": 2.55}
]
```

写在编辑页「HA 映射（Home Assistant）」的弹窗里，保存后还要**打开卡片上的开关**再保存一次才生效。

## 3.5 配好之后怎么改（v515–v519）

三个入口里，「编辑当前配置」是事后调整的正门：把设备 `extra.haMap` 反向展开成同一张确认表（`enumMap`/`caseMap` 还原成逐档当前值，只读数值沿用 `numScale`），改完只覆盖同名 `prop`。

- **逐档**：HA 档数多于米家时默认等距挑（3 档 ↔ 4 档 → 1/3/4），确认行常显下拉，可逐档改。
- **改挂实体**：开关类候选是 `switch`/`input_boolean`/`fan`/`light`/`climate`（选中后 `on`/`off` 自动换成新域）；只读数值候选是 `sensor`/`number`/`input_number`，外加带数值属性的 `climate`/`weather`（自动取 `current_temperature`、`current_humidity`）；下发型数值只在同域换。
- **换算**：只读数值按两侧量纲自动算倍数（µg/m³↔mg/m³=1000、Pa↔kPa=0.001），也能手填「米家 = HA ÷ N」。
- **口径统一**：带 `on`/`off` 的规则不会被旧配置里的 `read:true` 误判成只读，首次识别与再次编辑给同一套候选和文案。

## 4. 字段全表

| 字段 | 必填 | 作用 | 示例 |
| --- | --- | --- | --- |
| `prop` | 是 | 米家属性，`siid:piid` | `"2:1"` |
| `entity` | 是 | HA 实体 id | `"light.living_room"` |
| `attr` | 否 | 回写时从 HA `attributes` 取哪个键；默认读 `state` | `"brightness"` |
| `on` / `off` | 否 | 布尔服务；留空按 entity 的 domain 自动拼 `turn_on` / `turn_off` | `"light.turn_on"` |
| `numService` | 否 | 数值下发服务 | `"light.turn_on"`、`"climate.set_temperature"` |
| `numAttr` | 否 | 数值参数名，必须与服务文档一致 | `"brightness"`、`"temperature"` |
| `actionService` | 否 | 动作下发服务，留空回退到 `on`，再回退到 `domain.turn_on` | `"script.turn_on"` |
| `actionPayload` | 否 | 动作的额外参数，**JSON 对象字符串**，会与 `entity_id` 合并 | `"{\"entity_id\":\"script.movie\"}"` |
| `read` | 否 | 写 `"false"` 表示 HA→米家不回写这条；默认回写 | `"false"` |
| `enumMap` | 否 | 枚举转换表 `"米家整数:HA字符串,..."` | `"2:cool,3:dry,4:fan_only,5:heat,6:auto"` |
| `enumRound` | 否 | 写 `"true"` 时，`enumMap` 双向对不上就按**最近值**吸附。用于「米家固定挡位 ↔ HA 0-100 百分比」这类换算（7 挡 → 14/29/43/57/71/86/100，回读时取最近一条）；`自动`/`关`这类档位不参与吸附，**超出 0-100 的值（如 102 = 自动）也不算百分比落点**，会单独绑到自动档 | `"true"` |
| `caseMap` | 否 | 一个米家枚举 → 多个 HA 开关（互斥组） | `"3=switch.sleep,5=switch.baby,0=switch.auto"` |
| `numOffset` | 否 | 数值偏移，默认 0；下发 `value+offset`，回写 `value-offset` | `2` |
| `numScale` | 否 | 数值缩放，默认 1，必须 > 0；下发 `value*scale`，回写 `value/scale`；与 offset 同时存在时**先缩放后偏移** | `2.55` |
| `modeResetFan` | 否 | 默认 `true`：切 `hvac_mode` 时把同设备 `fan_mode` 重置为 `enumMap` 里的 auto | `"false"` 关闭 |
| `modeResetFanValue` | 否 | 指定重置用的米家风速整数；默认从 fan 规则的 `enumMap` 反查 auto | `"0"` |

## 5. 三个方向各走哪条路

| 方向 | 触发 | 用到的字段 |
| --- | --- | --- |
| 米家 → HA（布尔） | 面板开关 | `on` / `off`（留空按 domain 拼） |
| 米家 → HA（数值） | 滑亮度、调温度 | `numService` + `numAttr` + `numScale` / `numOffset` |
| 米家 → HA（动作） | 按按钮、执行场景 | `actionService` + `actionPayload` |
| HA → 米家 | 轮询到变化 | `attr`（默认 `state`）+ 反查 `enumMap` / `caseMap`，受 `read` 控制 |

两个实现细节值得记住：

- 服务名写 `light.turn_on` 或 `light/turn_on` 都行，代码只把**第一个点**换成斜杠；只写 `turn_on` 会变成 `/api/services/turn_on` → 404。
- 连续拖动滑条时，同一属性的多次下发会在 **180ms 内合并**，只发最后一次，不会把 HA 打满。

## 6. 五个常用配方

**① 开关灯**

```json
{"prop":"2:1","entity":"light.living_room","on":"light.turn_on","off":"light.turn_off"}
```

**② 亮度（量程换算）**

米家亮度 0-100，HA `brightness` 0-255：

```json
{"prop":"2:2","entity":"light.living_room","attr":"brightness",
 "numService":"light.turn_on","numAttr":"brightness","numScale":2.55}
```

若用 `brightness_pct`（0-100），则 `numScale` 留空。

**③ 空调温度 + 模式**

```json
[
  {"prop":"2:1","entity":"climate.bedroom","on":"climate.turn_on","off":"climate.turn_off"},
  {"prop":"2:2","entity":"climate.bedroom","attr":"temperature",
   "numService":"climate.set_temperature","numAttr":"temperature"},
  {"prop":"2:4","entity":"climate.bedroom","attr":"hvac_mode",
   "enumMap":"2:cool,3:dry,4:fan_only,5:heat,6:auto"}
]
```

模式是米家整数 ↔ HA 字符串，必须用 `enumMap`；HA 回写时是拿字符串反查整数，所以 HA 那边的值必须正好是 `cool`/`auto` 这种，不会匹配 `Cool` 或中文。

**④ 一个模式对多个开关（互斥组）**

米家只有一个「模式」枚举，HA 却是三个独立开关：

```json
{"prop":"2:4","entity":"switch.mode_sleep",
 "caseMap":"3=switch.mode_sleep,5=switch.mode_baby,0=switch.mode_auto"}
```

语义：米家写入 3 → 打开 `switch.mode_sleep`、关闭其余两个；HA 回写时看哪个是 on，就回写它的米家值。`entity` 在这里只作占位，真正生效的是 `caseMap`。

**⑤ 档位偏移**

米家档位 0/1/2 对应 HA 的 2/3/4：

```json
{"prop":"2:5","entity":"fan.bedroom","attr":"percentage",
 "numService":"fan.set_percentage","numAttr":"percentage","numOffset":2}
```

## 7. 常见失败模式

| 现象 | 原因 | 处置 |
| --- | --- | --- |
| 保存时提示不是合法 JSON 数组 | 写成了对象、或用单引号 | 外层 `[ ]`，字符串用双引号 |
| 面板按了 HA 没反应 | 卡片开关没打开；或服务名 404 | 打开开关保存；补全 `domain.service` |
| HA 返回 400 | `numAttr` 与服务参数名不一致 | 对照 HA 服务文档改参数名，如 `brightness` vs `brightness_pct` |
| HA 改了面板不动 | `read:"false"`；`attr` 写错；或还没到下一轮轮询 | 去掉 `read`，核对 attributes 键名，等 1.5s |
| 数值方向反了 / 差一个固定值 | 只配了 `numScale` 没配 `numOffset`，或比例反了 | 下发是 `mi*scale+offset`，回写是 `(ha-offset)/scale` |
| 切模式后风速自己变了 | `modeResetFan` 默认 true | 不想重置就写 `"false"` |
| 色温怎么都不准 | 色温是 mired ↔ 开尔文，非线性，scale/offset 表达不了 | 只映射开关与亮度，色温交给 HA 侧模板/自动化 |
| 一条规则改了没生效 | 有 root 兜底文件盖住了界面保存；或同一 `prop` 有两条规则 | 看 `getReport` 的 `configSource`；同属性去重 |

## 8. 验收清单

1. 面板开 → HA 实体 `on`；面板关 → `off`。
2. HA 里改状态 → 1~2 秒内面板跟着变。
3. 滑亮度 → HA 数值按 `numScale` 换算正确（0-100 → 0-255）。
4. `实时调试` 里能看到 HA 行且 `out=200`。
5. 断网后 HA 操作有明确失败日志，不卡住米家。

## 9. 性能与边界

- 轮询是**整表拉取**，设备多、实体多时把间隔调到 3000~5000ms，别贴着 500ms。
- 只支持 HA 的 REST 服务调用与状态读取，不支持 WebSocket 推送、不支持模板渲染。
- `entity` 必须已存在；拼错不会报错，只会静默不动作——先在 HA 开发者工具里确认实体在。
- 一台假设备可以写多条规则，但每条只对应一个 `prop`；**同一 `prop` 写两条时，数组里靠前的那条生效**，后面的被忽略。
- `prop` 可以写 `"*"`（或留空）作为兜底规则：任何没被精确匹配的属性都会落到它上面。只在确实想让所有读写都指向同一个实体时用，排错时容易误判。

## 门锁（lock）配方

HA 的锁服务不带参数，所以不能像开关那样只写 `on`/`off`，也不该配 `numService`：

```json
[{"prop":"3:1","entity":"lock.front_door","on":"lock.unlock","off":"lock.lock","enumMap":"0:unlocked,1:locked"}]
```

- `enumMap` 第一条必须是 `unlocked`（对应 `on`=unlock），米家写「未锁」值时才会调开锁；
- 漏了 `enumMap` 也能开锁，但 HA 的 `locked`/`unlocked` 回读不进来，面板状态不跟着变；
- 「从 HA 选实体」选 `lock.*` 会自动生成整条（含方向判定，判不出时标需确认）；
- 电量单独一条只读规则；门磁/开门记录这类事件暂不在映射器里自动生成。

## 10. 配完怎么确认「真的通」（v533 / v536 / v537）

以前配完只能回米家面板点一下、再切 HA 看实体动没动；实体被改名或服务名拼错时，
米家面板照常响应、HA 一动不动，用户根本不知道该改哪儿。

映射弹窗里现在有两条**只读**校验，都不下发写命令，点了不会把灯打开：

| 入口 | 核对的 | 网络请求 |
| --- | --- | --- |
| 「校验这条规则」 | 单条：实体在不在、服务名对不对、`attr` 属性在不在 | 两次（`/api/states/<entity>` + `/api/services`） |
| 「校验全部规则（一次查完，只读）」 | 整份 haMap 逐条 | 固定两次（`/api/states` + `/api/services`），与规则条数无关 |

结果弹窗写「共 N 条：X 条通过，Y 条要改（只读校验，没下发任何命令）」，并逐条列出
序号、实体、原因；`attr` 写错时还会列出实体实际有的属性（`brightness / color_temp …`）。

保存前另做**结构自查**（不联网）：缺 `entity`、`entity` 不是 `domain.object` 形态、
缺 `prop`、同一个 `prop` 重复映射（只有最后一条生效）——有问题先弹确认再落盘。
体检里的「HA 映射结构」是同一套规则，扫全部启用设备，点到具体哪台的第几条。

注意 `read` 的语义别记反：写 `"false"` 是**HA→米家不回写**（HA 那边变了不回灌面板），
米家→HA 的下发照旧；它不是「这条规则不下发」。

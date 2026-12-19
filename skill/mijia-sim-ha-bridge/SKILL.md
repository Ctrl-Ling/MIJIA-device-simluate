---
name: mijia-sim-ha-bridge
description: 米家设备模拟模块（MIJIA-device-simluate 深度定制 fork）的实战手册——先选型号，再把假设备接到三条路线之一：HA 桥接（haMap，双向）、真设备转发（forwardDid/forwardMap，单向夺舍）、本地状态机与语音口令。当任务涉及模拟设备选型、haMap 字段与量程换算、HA 地址/长期令牌/测试连接/轮询、真设备转发与家庭共享设备筛选、小爱语音口令、给普通用户写安装与连接引导，或排查「面板不联动 / HA 没反应 / 真设备选不到 / 转发不动作 / 详情页一直连接中 / 开绑定后切家庭卡顿」时使用。
---

# 米家设备模拟实战手册：选型 · HA 桥接 · 真设备转发

这份手册的初衷只有一个：**拿到模块的人能自己从“装好”走到“能用”，出问题时 5 分钟内知道该看哪条路线、拿什么证据。** 所以全文按「先分流 → 再配置 → 再验收 → 坏了查哪」组织，不讲代码架构。

编译签名、上游 PR、CI 不在本手册范围（旧版这部分引用的是仓库外的私有目录和脚本，别人拿到跑不通）。需要发版请看仓库自己的 README。

## 一、先分流：用户的动作最终落到哪

| 路线 | 动作落到哪 | 关键配置 | 前置 |
| --- | --- | --- | --- |
| A · HA 桥接 | Home Assistant 实体，**双向** | `haMap` | HA 可达 + 长期令牌有效 |
| B · 真设备转发 | 账号里一台真设备，**单向下发** | `forwardDid` / `forwardMap` | 绑定开关打开过一次 + 真设备在线 |
| C · 本地状态机 | 只改假设备本地状态，供面板回显 | 无 | 无 |
| C+ · 语音口令 | 喊一句 → 落到 A / B / C | `voice.json`（自动生成） | LSPosed 勾了「小爱同学」 |

判断口诀：

- 要「在米家面板里看见 HA 的状态」→ A。
- 要「用米家面板／小爱替代一台真设备的遥控器」→ B。
- 只想让面板有反馈、小爱能读个数 → C，不用配。
- **同一台假设备上 A 与 B 互斥**：界面里开一个会自动关掉另一个，运行时 HA 也优先。

决策树：

```text
用户想让假设备控制某样东西
├─ 还没定模拟成哪个米家型号 → 先做型号选型（第三节）
├─ 目标是 HA 里的实体 → 路线 A
├─ 目标是米家里已有的真设备 → 路线 B
├─ 只想面板回显 / 小爱读状态 → 路线 C，无需配置
└─ 想喊一句就动作 → 先配 A 或 B，再生成语音口令（第六节）
```

## 二、四个必须先记住的底层事实

1. **配置读取有三层，Provider 是准的**：界面保存 → Provider → 各进程镜像，改完热重载，不用重启米家。`/data/local/tmp/mijia_devicesim/` 下的 root 文件只是兜底，**存在同名文件时会盖住界面保存**——「改了没生效」先查这一层；设备状态（state）自 v413 起只认 Provider，改 root 下的状态文件没有用。
2. **did 分段**：`9` 开头 10 位是本模块保留的假设备号。真设备通常 10~11 位、不以 9 开头。转发目标误填 9 开头的号会被当成设备自身，转发静默失效。
3. **spec 是面板的门槛**：型号 spec 取不到，米家详情页会一直「连接中」、按钮全灰，后面所有映射都白搭。新增型号先点编辑页「在线取 spec」确认能取到。
4. **互斥与副作用**：HA 优先于转发；转发执行时**不写本地状态机**，所以真设备动了、假设备面板不会跟着变。这是设计，不是 bug。

## 三、步骤 0：型号选型（决定后面顺不顺）

面板是 spec 渲染出来的，型号选错，后面怎么配都别扭。**匹配度 = 功能覆盖 × 面板可渲染 × 无云端依赖服务，不是属性越多越好。**

五步：盘清 HA 侧可写实体 → 定 MIoT 品类（`light`/`airconditioner`/`lock`/`vacuum`…）→ 拉候选型号 spec 逐项比对属性与动作编号和取值 → 审查面板能不能渲染（小米自家 > 第三方；含地图/摄像头服务慎选）→ 一台覆盖不全就拆两台。

落配置时只改 `model` / `props` / `haMap`，**保留 did、名称、房间这些身份字段**，否则米家里的位置和自动化会乱。

品类级的坑换型号救不了：门锁的安全密码流程、扫地机的「连接中」占位、带摄像头的锁。四个真实换型案例和详细比对法见 `references/device-matching.md`。

## 四、路线 A：HA 桥接

1. **HA 侧**：个人资料 → 安全 → 长期访问令牌 → 创建，复制（只显示一次）。
2. **模块侧**：`更多 → HA 连接设置` → 地址 `http://IP:8123`（不带结尾斜杠）+ 令牌 + 轮询间隔（默认 1500ms，最小 500ms）→ 点「测试连接」。**用输入框当前值直测，不必先保存**：绿字=通；`401/403`=令牌错；`404`=地址不是 HA（多半端口写成 80/443）；连不上=不同网段或地址错。
3. **找实体**：HA → 开发者工具 → 状态，抄 `entity_id`，别抄友好名。
4. **填映射**（三个入口，先试自动）：
   - **整机自动识别**：编辑页 → 打开 HA 开关 →「HA 映射设置」→ 一次按型号 spec 配齐电源/模式/档位/风速/浓度/童锁，结果合并进现有 haMap（同名属性以本次为准）。
   - **从 HA 选实体**：先勾米家属性（如 `2:1` 开关、`2:2` 亮度），再搜 HA 实体（2000+ 条也能边打边筛），选中即生成一条规则；空调/风扇这类枚举+数值混合的型号会一次生成多条。
   - **编辑当前配置**：已配好的映射反向展开成同一张确认表，改档位 / 填单位换算 / 换实体，写入只覆盖同名 `prop`。
   - **手写**：同页底部直接填 **JSON 数组** → 保存。开关不开，填了也不生效。
   - **多台一起配**：先给一台配好，再在设备行菜单 →「复制到…」→「同型号已有设备（只推 HA 映射）」；首页「多选」只做改房间 / 启停 / 导出 / 删除，不提供批量映射。

   **配完先校验（只读，v533/v536）**：映射弹窗里「校验这条规则」查单条、「校验全部规则（一次查完，只读）」整份查一遍——只拉一次 `/api/states`、一次 `/api/services` 再本地逐条比对，结果写「共 N 条：X 条通过，Y 条要改」，`attr` 写错还会列出实体实际有哪些属性。**只读，点了不会把灯打开**；保存时另有结构自查（缺 `entity`/`prop`、`prop` 重复）先弹确认。体检里也有「HA 映射结构」一项，不需要 HA 在线。

   注意 `read` 别记反：写 `"false"` 是**HA→米家不回写**，米家→HA 照旧下发。

   **多台配完统一核对（v544 / v546）**：`更多 → HA 映射总览` 逐台列出「属性 → 实体」，结构有问题的条目标黄并写原因（`prop` 非 `siid:piid`、实体非 `domain.object_id`、同一台内 `prop` 重复）；判定与编辑页保存前自查同一套 `HaMapRule`，两边不再各说各话。顶部搜索支持设备名 / 房间 / 实体 / 属性（v549 起与首页、语音页共用 `Ui.searchRow`：同一套输入底、13sp、清除与筛出计数），下面四颗筛选胶囊「全部 / 结构有问题 / 共用实体 / 未绑定」可与关键词叠加（横向可滚），筛选后顶部显示「筛出 X 台 / 共 Y 台」；从编辑页返回会自动重读配置；设备多时按 20 台一页「加载更多」，转屏保留关键词与筛选。被两台及以上设备同时指到的实体单独警示——回读会互相盖，多半是复制映射或整机克隆后没改实体名（克隆确认框可勾选自动加 `_copy` 后缀）。点任意一行直达那台设备的编辑页，底部「复制成文本」方便贴出来排查。

   确认弹窗里三件事按需做：**逐档手选**（HA 4 档 ↔ 米家 3 档默认 1/3/4，可改）、**改挂实体**（开关类换 switch/input_boolean/fan/light/climate；只读数值换 sensor/number/input_number 或 climate/weather 的数值属性；弹窗带类型筛选与搜索）、**填换算倍数**（只读数值按量纲自动算，如 µg/m³↔mg/m³=1000，也能手填）。
5. **最小样例**（开关灯）：

```json
[{"prop":"2:1","entity":"light.living_room","on":"light.turn_on","off":"light.turn_off"}]
```

6. **验收三向**：米家按 → HA 变；HA 改 → 1~2 秒内面板跟着变；米家滑亮度 → HA 按比例变。三向都对才叫通。

完整的 17 个字段、量程换算、模式枚举与「一个值对多个开关」的写法，见 `references/ha-bridge-mapping.md`；可直接改的样例见 `assets/ha-map-example.json`。

## 五、路线 B：真设备转发

1. **开绑定**：`更多 → 更多开关 → 绑定真实设备`。打开后编辑页才出现「米家三方设备映射（可选）」卡片，也才会去读账号里的真设备清单。
2. **选目标**：编辑页 → 该卡片 → `选择真设备` → 多家庭先选家庭（第一项「全部家庭」看全量，最后「共享设备」看被共享进来的）→ 选设备。模块会拉真设备 spec 自动对齐动作编号，生成草稿 JSON。选中后**打开卡片右上角的转发开关**（会自动关掉 HA）。
3. **对不齐就透传**：真设备没型号信息、取不到 spec（射频/非标常见），或两台功能对不上——**把 JSON 留空**。留空不是没配，是「整台透传」：只换 did，参数原样转发，最稳。
4. **验收**：米家按一下 → 真设备动；`更多 → 体检与调试 → 实时调试` 里出现 `op=EVENT` / `note=forward-bridge` 的行；真设备状态不会回写面板（单向，正常）。
5. **配完关掉全局绑定**：`更多开关 → 绑定真实设备` 关掉。转发执行只读每台设备自己的转发开关，不看全局绑定，**已配好的转发照常工作**，只是编辑页卡片隐藏；这一步能明显减轻首页与切家庭的负担，要改再打开。

规则格式、主动下发（把「按一下」变成「设成某个值」）、家庭与共享设备、种子回退、高危边界，见 `references/real-device-forward.md`；样例见 `assets/forward-map-example.json`。

## 六、路线 C：本地状态机与语音

- 什么都不配时，假设备就是一块**本地面板**：开关、亮度走本地状态机，不联网，重启米家仍在。小爱读状态也走这里。
- **系统控制中心的「融合设备中心」读的是同一份在线开关**：模块里把某台设备的「在线」关掉，控制中心那张卡也显示离线；打开则显示正常。v587 起展开卡片不会再被云端在线表翻成「设备离线」；v606 又补上另一条同现象的来源 —— 展开卡片的副标题 `updateSubTitle` 靠 `DeviceInfo` 里的云端 `mijiaParams` 短路，模拟设备没有这份数据，会被 `pid != 6` 判成离线，现在对在线模拟设备直接跳过这次副标题刷新；v607 把 501 上换了名字的同一入口（`o0000OOo` / `o00000oO`）也接上；v608 索性不依赖名字，改成按形状兜底扫描。v588 起卡片里的开关、模式键也已接进模块状态机（`SpecCardWriteStub` 接管 `DeviceCardApi$SpecPropertyApi` / `$SpecActionApi`），v589 起读回路加了 601 的 `SpecStateUpdater#updateState` 锚点，点一下会落状态并同步 HA；滑条类控件以实机回显为准。
- 语音：`更多 → 语音指令表 → 生成语音指令表`，从设备配置自动生成口令（门锁解锁、童锁这类已排除），同页可配别名、试一句自测。前提是 LSPosed 里勾了「小爱同学」，且改完作用域点过「重启作用域」。
- 语音只负责「听懂」，动作仍落到 A/B/C 三条，所以**语音不动作时先确认对应路线本身是通的**。

## 七、教用户时怎么讲

不要一上来抛 JSON。按这个顺序成功率最高：

1. 先消除顾虑：这是本地假设备，数据不出手机，不动账号里的真设备（除非你主动配转发）。
2. 只让用户做一件事：把 HA 地址和令牌填进去、点测试连接、看到绿字。
3. 给一条最小 haMap（一个开关），跑通三个方向，再教第二条。
4. 转发反过来：先让他选中真设备、看到「对齐成功」，再解释 JSON。

逐句话术、让用户做的验收动作、描述不清时该收哪些证据，见 `references/user-onboarding.md`。

## 八、最贵的坑（按被问频率排）

| 现象 | 真正原因 | 处置 |
| --- | --- | --- |
| 长按设备找不到「HA 映射 / 真设备转发」 | 入口 v383 起改到编辑页 | 点设备行进编辑页，看两张卡片 |
| 填 `haEntityId` 之类不生效 | 单映射字段 v382 起不再展示，只认 `haMap` | 改成 `haMap` 数组 |
| haMap 保存被拒 | 写成了对象不是数组 | 外层必须有 `[ ]` |
| 调 HA 服务 404 | 服务名只写 `turn_on`，缺域名 | 写全 `light.turn_on`（参数名不匹配是 400） |
| 亮度数值不对 | 量程不同，直接透传 | 亮度 0-100 ↔ 0-255 用 `numScale`≈2.55 |
| 色温怎么调都不准 | mired 与开尔文是非线性关系 | 只映射开关+亮度，色温交给 HA 侧转换 |
| 模式映射乱跳 | 一个整数对 HA 多个开关 | 用 `caseMap`，别硬塞 `enumMap` |
| 挡位回读总差一档 | 米家固定挡位与 HA 0-100 百分比不是整点对应 | 规则加 `enumRound:"true"`，回读取最近档 |
| 一台台手配太慢 | 没用批量入口 | 首页长按 →「多选」→「批量映射 HA」 |
| 风速只有 3 档，HA 有 4 档 | 档数不一致，自动只挑到 3 档 | 确认弹窗逐档选（默认 1/3/4），或改挂到另一个档位实体 |
| 甲醛/PM2.5 面板没数字 | 公开 spec 没这个属性，自动配不上 | 确认弹窗「改挂实体」→ 选对应 sensor，再填倍率（mg/m³↔µg/m³=1000） |
| 改挂列表里没有开关/空调 | 旧版按「是否只读」筛候选 | v518 起开关类会列出 switch/fan/light/climate；只读数值额外给 climate/weather 的数值属性 |
| 映射弹窗打开慢 | 每次点都重拉 /api/states | v519 起清单缓存 20 秒并预取；仍慢就是 HA 响应慢，不是模块卡 |
| HA 改了米家不动 | `read:"false"`、没配 `attr`、或还没到下一轮轮询 | 去掉 `read`，补 `attr`，等 1.5s |
| 真设备清单是空的 | 绑定没开；或目标在别的家庭/是共享设备 | 开绑定；切到那个家庭打开一次 |
| 配好转发没动作 | 该设备 HA 开关还开着；或映射对不上 | 关 HA 开关；改回整台透传 |
| 开绑定后切家庭很卡 | 开绑定后首页读列表会去扫真设备（v424 起改首帧后 3s 才扫 + 1.5s 防抖） | 配完关掉绑定，转发仍生效 |
| 刚打开米家那几秒真设备清单是旧的 | v424 起真设备链路在首帧后约 3 秒才跑 | 等 3~5 秒再看，不用重启 |
| 提示比以前少了、过程提示不弹 | v424 起统一提示：过程态不弹、同文 1.5 秒只弹一次、超 22 字截断 | 设计如此，结果提示仍在 |
| 诊断包里没有 probes / 场景页记录 | v427 起页面级挂点 1.2 秒后才装、探针 8 秒后才扫 | 打开米家 10 秒后再导出 |
| 详情页一直「连接中」 | spec 没取到 | 编辑页「在线取 spec」，取不到换型号 |
| 米家里正常，控制中心「融合设备中心」显示「设备离线」 | 融合面板不看主进程 `DeviceBean.isOnline`，走 `control_state` Provider + 云端批量在线接口 | 升到 v587 及以上（补云端在线表并守住 `Device#toggleOnline`）；仍显示先确认模块里该设备「在线」开关是开着的 |
| 融合卡片展开后才变离线（列表里正常、点开就写「设备离线」） | 副标题 `updateSubTitle(DeviceInfo, Device, View)` 自己算了一遍，跟 `toggleOnline` 改的在线标记无关。它的短路条件 `hide` 只看 `DeviceInfo.getPrivateData()` 里有没有云端下发的 `mijiaParams`：真机都有，一进方法就返回空副标题；模拟设备的 `DeviceInfo` 是本地按假 did 拼的，没有这份数据，短路失效，于是 `pid != 6` 这条把非蓝牙类模拟设备直接判离线（`PID_BLUETOOTH = 6`，`PID_MIIO = 0`）。整串判定其实是蓝牙卡片专用分支：末条 `v6.Oooo(model)` 是 `model.split(".")[1] == "car"`（判车类），不是在线判定。另外 `BleDevice.isOnlineAdvance()` 恒返回 true、基类则直接 `return isOnline`，这条链本身也帮不上忙 | 升到 v608 及以上。做法是对「did 属于模块配置 + 已启用 + 在线」的设备提前结束副标题刷新，卡片留空白副标题；把设备设成离线时照常显示。v608 起挂点不再只认名字：按名字挂完再补一次纯形状扫描，`(DeviceInfo, Device, View)` / `(DeviceInfo, View)` 两个形状在每个 host 上最多只有 1 个方法，换版本改混淆名也还能命中；501 上推出来的是融合面板 `o0000OOo`、控制中心卡片 `o00000oO`，601 是 `OooOOo0`。v609 起取设备标识也做了两路兜底：先读 `Device` 的 `did` 字段（失败再 `getDid()`），取不到才退 `DeviceInfo.getId()`，两路都空就放行——避免 `id` 语义一变，修复静默失效却不报错。v610 起四处挂载统一 optional，缺一个不会在体检页刷红。v611 补齐调用链证据：601 的 `createCardRoot` 会调到这个入口（4 处调用点），501 的 `o0000OOo` 零调用、生效的是卡片侧 `o00000oO`。v587 的 `toggleOnline` guard 保留但它不是这个现象的原因；日志搜「展开卡片副标题已跳过」确认挂上了 |
| 想确认「在线」还有没有别的读法 | 数 `const-string "prop.online"`：601 上 23 处。凡主动读在线值的全走 `_m_j.y4f.OooOO0`（v619 挂点）；其余「无 y4f 调用」的都是 `onStateChanged` 推送回调，模拟 did 云端不存在、永远收不到推送，分支本来就死。`OooOO0o(did)Map` 返回整表但 8 处调用没有一处读在线 |
| 601 上在线属性接了还是有一半没用 | `_m_j.y4f` 上有两个读取入口：`OooOO0(did,key)` 和 `OooO(Device,key)`，方法体逐条同构、查同一张表。v619 只接了前者，v620 补上后者（4 处调用：卡片属性解析、spec 属性读取）。体检页「两个读取入口都已接管」才算齐 |
| 卡片副标题前几版都挡住了，还是有设备写「设备离线」 | 融合面板有第三条路：云端下发 JSON 渲染卡片时，`OooOOo(View, JSONObject)` 自己拼「 | 设备离线」，判的是 JSON 里的 `commonInfo.isOnline`，既不经过 `updateSubTitle` 也不经过纯函数 | v627 起在 JSON 建卡入口 `OooO0OO(DeviceInfo, JSONObject, I, Z, Z)` 记建卡栈、副标题层把 `isOnline` 按成 true；体检页看「融合面板 JSON 渲染的副标题已接管」这行 | `docs/HOOKS.md` 附三十五 |
| grep dexdump 里的资源 id 一个都不中 | dexdump 会把 `const` 的 int 按浮点显示，真正的 hex 在行尾注释里、且没有 `0x` 前缀（`// #7f0c052d`） | 搜 `#7f0c052d` 而不是 `0x7f0c052d`；资源 id 先用 `aapt2 dump resources <apk> \| grep 文案` 拿到 | `docs/HOOKS.md` 附三十五第一节 |
| 体检页说「核心 1/2，缺卡片副标题」但卡片其实正常 | v623 的判定只认「建卡 + 改参」兜底，501 那种「(DeviceInfo, View) 入口直挡」不算命中（v626 修） | 先跑 `python3 tools/mijia_offline_audit.py <apk>` 看卡片侧走的是哪条路；显示「入口直挡」就是误报，v626 起不再报 | `docs/HOOKS.md` 附三十四 |
| 换了个米家版本，想知道离线修复还生效不 | 手工 dump + grep 一轮几十分钟还容易看错（v611 就因截断的 dex 得出过反向结论） | 一条命令：`python3 tools/mijia_offline_audit.py hookapk/xxx.apk --workdir /tmp/aud<版本>`，它把四道防线的形状、调用次数、属性仓库落点全列出来，末尾直接给出体检页预测 | `docs/HOOKS.md` 附三十四第四节 |
| 副标题纯函数在 501 上找不到 `_m_j.np3` | 这个锚点跟属性仓库一个毛病：独立类名跨版本不可移植。501 上它在两个 host 的内部类里（`ControlViewHostService$OooO00o`、`MiJiaControlViewHostService$OooO0O0`） | v626 起改成候选列表，在就挂；501 上这条本来也不是必需（入口已挡住），挂上只是多一层 | `docs/HOOKS.md` 附三十四第三节 |
| 卡片副标题时好时坏、偶尔闪一下「设备离线」 | v618 的「入口嵌套」归因已被 v625 推翻（`OooO0o0` 的两个调用者 `createCardRoot$default` / `OooO0o` 是并列关系，互不嵌套） | 栈式标记保留即可。真凶候选：`OooO0o0` 体内 `View.post(Runnable)` 的异步路径（ThreadLocal 已清空）、或云端在线表时序。复现时抓日志看「卡片副标题已接管」是否只打一次（CAS 单次，别据此判断没生效） | `docs/HOOKS.md` 附二十九勘误 |
| 体检页说「加强层 1/2 未命中」需要处理吗 | 四道防线不同级。核心层（副标题跳过 / 卡片改参）在 UI 入口、不经属性仓库，决定卡片是否写「设备离线」；加强层（属性读取两个入口）覆盖详情页等其它读 `prop.online` 的地方，依赖属性仓库类名、换版本最易失效 | v623 起分开报。核心 2/2 就是用户报的问题已修好；加强缺了只会让详情页等处的在线状态不同步，不用回退版本 | `hook/ControlCenterStateHook.java`、`docs/HOOKS.md` 附三十三 |
| 换到没核对过的米家版本（如 623），怕防线整条不生效 | 六个副标题挂点原来是「严格形状」：方法名还在但签名变了就**不挂**，卡片照样写「设备离线」，体检页还写着防线没就位 | v628 起改成「严格优先 + 宽松兜底」：返回类型必须一致、允许方法中途插参数（最多 2 个）。体检页出现「其中 N 处靠宽松形状兜底」就说明签名漂移了，照报告里的实际形状改 `Shape` 常量 | `logic/ShapeLoose`、`docs/HOOKS.md` 附三十六 |
| 体检页说「其中 1 处靠宽松形状兜底」要不要紧 | 不是故障，是提示：这版靠放宽规则把挂点挂上了 | 功能正常，但建议按报告里的「实际 (…) void」把 `Shape.looseOf(...)` 改回 `strictOf(...)` 精确形状，下一版就不用兜底了 | `hook/HookSniper.java`、`logic/ShapeLoose` |
| 换版本后 JSON 建卡路径还是不生效，怀疑改错了键 | 601 的 `OooOOo` 先用 `move-result-object v10` 把根 json 覆盖成 `commonInfo`，再读 `commonInfo.isOnline` —— 不是根上的 `isOnline` | 我们 put 的就是 `commonInfo.isOnline`，位置对。若某版本改读根键，dexdump 里看 `const-string "isOnline"` 前面有没有 `optJSONObject("commonInfo")` 就能判 | `docs/HOOKS.md` 附三十七 |
| 纯形状兜底把同形状的兄弟方法也挂上了，会不会重复写副标题 | 601 融合 host 上 `OooOOo` 与 `OooOOoo` 同形状：前者写副标题（含「 \| 设备离线」），后者只把 `json.title.value` 写进标题 TextView 并上色，不碰 commonInfo | 多挂无害，不用加排除条件。两个都由 JSON 建卡入口 `OooO0OO` 相邻调用、吃同一份 json | `docs/HOOKS.md` 附三十七 |
| 升级到 11.10.623 后卡片又写「设备离线」（或体检页说 JSON 路径只挂到一半） | 623 用 501 那种 JSON 副标题顺序，但名字又叫 `o0000OO0`（501 是 `o0000Oo0`、601 是 `OooOOo(View,JSONObject)`），按名挂的常量一个都不中；虽然空名形状兜底也能挂上，但会把标题 `o0000OO` 一起扫 | v631 已补 `M_CARD_ROOT_JSON_623` / `M_FUSION_SUBTITLE_JSON_623`；核对用 `tools/mijia_string_refs.py <apk> <设备离线 id>`，623 是 `0x7f0c051d` | `docs/HOOKS.md` 附四十二 |
| 打完包发现「关于 → 更新日志」看不到这一版 / README 还写着上一版 | 一版要手改六处（version.properties、changelog.json 首条、README 版本行与五版表、docs/CHANGELOG 首行与时间戳、HOOKS 时间戳、repowiki 总览），漏一处编译和单测都发现不了；也可能是改了 changelog 却忘了 `--rerun-tasks` | `python3 tools/check_version_consistency.py --apk <apk>`：核七件事，含包内 `assets/changelog.json`；退出码 0 才算过 | `docs/HOOKS.md` 附四十一 |
| 想知道「设备离线」这段文案这一版还有哪几处会写 / 某一版扫出来 0 命中 | 501 走 R 类静态字段（`sget ...$o00Ooo;.oO0oo00o:I` + `getString`），字面量不在字节码里；601 是 R8 内联的 32 位字面量（`const v9, #int … // #7f0c052d`）。按字面量 grep 在 501 上必然 0 命中，别当成「没有这功能」 | `python3 tools/mijia_string_refs.py <apk> <id[,id]>` 两套机制一起扫；资源 id 用 `aapt2 dump resources` + grep 文案拿到 | `docs/HOOKS.md` 附四十 |
| 501 上展开融合面板的模拟设备卡片，仍然写「设备离线」（601 已好） | 501 的 JSON 建卡支路不走 `o00000oO(DeviceInfo, View)` 入口，而是 `OoooOoO → o0000OOO(图)/o0000Oo(标题)/o0000Oo0(副标题)` 自己刷；副标题方法参数顺序与 601 相反：`o0000Oo0(JSONObject, View)` vs `OooOOo(View, JSONObject)`，v627/v628 那条形状在 501 上一条都不命中 | v630 起每个版本各挂一对按名挂点，守卫改成在入参里找带 `commonInfo` 的 JSONObject（不写死下标） | `docs/HOOKS.md` 附三十九 |
| 体检页「钩子命中」里有一条灰的：控制中心在线表 / `ControlDataUtils` 说「类尚未加载，加载后自动挂」 | 601 起这个类被 R8 整体改名了，只剩 `ControlDataUtils$updateChangeDevice$1$1` 这类内部类带原前缀，外层类取不到；501 上完好（`OoooOOo(Context,List,Map,Map)V` 3 次调用）。注意这不是 FAIL：`hook()` 遇类缺失是 SKIP + 侦察兵 | v629 起挂前先探类，不在就显式记 SKIP 写明「这一版没有这个类、由云端批量查在线接口接管」且不登记侦察兵；601 的在线态本来就靠 `DeviceApi.getDeviceOnline` 兜，不用管这条 | `docs/HOOKS.md` 附三十八 |
| 换米家版本后不知道离线修复到底命中没有 | 四道防线（副标题跳过 / 卡片改参 / 属性读取两个入口）分散在体检页三条文案里 | v622 起体检页有一条汇总：「离线防线 4/4 已就位」= 闭环；「N/4，缺：…」= 那几处没挂上；「0/4」= 形状全变了，要重新定锚 | `hook/ControlCenterStateHook.java`、`docs/HOOKS.md` 附三十三 |
| 下拉控制中心磁贴显示设备离线 | 磁贴在线态来自 `DeviceShadowEntity` 构造点读的 `Device.isOnline` 字段，不走 `prop.online` | 属性 hook 管不到这条：查 `Device.isOnline` 是谁改成 false 的（`toggleOnline` 的 guard 是否还在），不要加属性 hook | `docs/HOOKS.md` 附三十三 |
| 升级米家后在线属性挂了、日志里没有「属性 prop.online 已接管」 | 属性仓库的类名每个版本都不一样：501 叫 `com.xiaomi.smarthome.state.SmartHomePropManager#Oooo00O(did,key)`（106 处调用），601 被 R8 改成 `_m_j.y4f#OooOO0(did,key)`（97 处）；**501 上的 `_m_j.y4f` 其实是个 JSON 解析器**（只有 `<init>` 和 `parse`）。硬编码任一名字只在一版生效 | 升到 v621 起改为「候选逐个试、类存在才挂」：601 混淆名 / 501 真名 / 从内部类 `SmartHomePropManager$onChanged$1` 的构造参数动态推（内部类名没被混淆，第一个参数就是改名后的外部类）。体检页会写出命中的类名 | `hook/ControlCenterStateHook.java`、`logic/PropStoreLocator.java`、`docs/HOOKS.md` 附三十二 |
| 601 上「设备离线」反复出现、前几版一直没根治 | 根在属性读取：`_m_j.y4f.OooOO0(did,key)` 查本地状态仓库，模拟 did 永远查不到 → 读 `prop.online` 恒为 null，副标题把 null 当「不是 FALSE」照拼离线。v619 起在该入口对「启用且在线的模拟设备 + `prop.online`」直接回答 `TRUE`；日志搜「属性 prop.online 已接管」确认命中 |
| 601 上「设备离线」大部分时候好了、偶尔还闪一下 | 建卡标记原来是单值 `ThreadLocal`，卡片入口会嵌套调自己，内层 `after` 的 `remove()` 把外层的 TRUE 一起清掉，回到外层离线参数不再被按成 FALSE。v618 起改成栈式（`logic/BuildMarkStack`），出栈只恢复上一层 |
| 体检页反复出现「命中 N 个但都已经挂过」，但功能正常 | 形状表在按名挂完之后又无条件补扫了一遍，`hookOnce` 去重挡住后记了 SKIP。v617 起改成按名挂上就不扫形状，只有名字全不中才兜底 |
| 升到 601 后卡片展开仍写「设备离线」、日志里有 `subtitle hidden did=…` | 601 卡片走的是另一条路径：`OooO0o0(DeviceInfo,I,Z,Z)View` 体内直接调 `_m_j.np3.OooO00o` 拼副标题，`computeSubtitleOutcome` 那条是死代码 | 升到 v615 及以上（入口 ThreadLocal + 纯函数改 `args[4]`）；体检页看「控制中心卡片副标题」这一项，记 SKIP 说明只挂到一半 |
| 日志里从来没有「展开卡片副标题已跳过」/「卡片副标题已接管」 | `DeviceInfo.getId()` 返回的是 `d:<did>`，不剥前缀就查不到设备，于是永远放行 | 升到 v615 及以上（统一 `didOfInfo` 剥 `d:`）；若仍没有，说明连 `Device` 入参都没读到，按 `docs/HOOKS.md` 附二十七排查 |
| 融合卡片点开关没反应、设备不动 | 卡片下发走 `DeviceCardApi$SpecPropertyApi#setDeviceSpecProp`（自己拼 `/miotspec/prop/set`），假 did 在云端不存在 | 升到 v588 及以上（SpecCardWriteStub 接管整批模拟设备的下发）；仍未动先看「调用记录」里有没有 `spec-card-set` |
| 601 上点了模拟设备进不去（提示插件缺失 / 一直转圈） | 601 把 `StdPluginConfig` 合并进 `standard.OooO0o`、方法名全重排，v590 以前的路由钩子挂空 | 升到 v591 及以上；日志搜「标准插件路由安装」，看 `601=[候选/型号/白名单]` 三个数是否都不为 0 |
| 601 上房间 tab 看不到模拟设备 | `HomeManager` 合并成 `homeroom.OooOo00`，房间出口变成 `(Room,mq3)->List` | 升到 v591 及以上（扫描放宽到 1–2 参并能识别合并后的宿主）；日志搜「home-room」 |
| 米家 11.11.6xx（601 等）上详情页数值不跟随、开关回弹 | 601 做了激进 R8 合并，外层 `DeviceCardApi` 的类型描述符都被消掉，v588 的读挂点 `DeviceCardApi.OooOO0o` 挂空 | 升到 v589 及以上（新增 `SpecStateUpdater#updateState` 读路线）；日志里搜「spec 卡片读闸口」看「汇总」个数是否 &gt;0 |
| 601 上「全屋」tab / 分享页看不到模拟设备 | 601 的频次仓库与 `_m_j.tv6` 都没了，落点换成 `homeroom.o00Ooo#OooO0Oo(String)`（家庭设备缓存） | 升到 v592 及以上；v591 及以前在 601 上会因同名静态方法 `OooO00o(o00Ooo)V` 误挂，等于没生效 |
| 601 上开模拟设备后米家闪退 / 日志有 Boolean 转 ArrayList 之类的类型转换异常 | v591 给标准插件路由加 601 第二条路时，候选出口沿用了老名字 `OooO0oO`，而 601 这个同名方法就是白名单判定本身 `(String,String):Z`；「名字在但形状全变」的兜底会把候选钩子挂上去，命中模拟型号时 `setResult(List)` 覆盖掉 boolean 返回值 | 升到 v594 及以上（601 候选改真名 `OooO0OO` + 严格形状）；日志搜「标准插件路由(候选)」 |
| 远程控制的属性（如「遥控」开关）只在详情页变、首页卡片不回显 | 601 的 `SpecStateUpdater#updateState` 会给每台设备**追加**一条订阅 —— `nff.OooO0o(device.specUrn)` 名字骗人，返回的是 `recommended-standard` 服务里 `remote-controllable` 属性的 key（`prop.siid.piid`）；v598 及以前把它当 specUrn 噪音剔掉，这条补偿就丢了 | 升到 v599 及以上（`MiotSpec#remoteControlPropKey` 复刻该查找、value 改 `HashSet` 并补这条）；仍不回显就说明这台设备的 spec 里短名是 `remote-control` 而非 `remote-controllable`，本来就没有这条补偿，检查 `haMap` 与轮询 |
| 面板数值/开关状态一直不动，但控制能下发、日志也没有报错 | 订阅登记表没写进真正的订阅对象：11.11.501 的 `DevicePropSubscriber` 上有两个 `static (Map)V` 与真正的实例入口 `OooO0Oo(Map)`，反射不排静态就会调错 —— 实例参数被忽略、照样走通、不抛异常 | 升到 v600 及以上（`core/SubscribeEntryPicker` 排掉静态、精确 `Map` 优先）；日志里若出现「spec 订阅登记只找到静态入口」说明该版本形状又变了，把这条贴出来 |
| 601 上自动化建好了、场景也存住了，但点执行模拟设备没反应 | 米家场景的执行是调云端 API —— `MiJiaControlServiceImpl#executeScene` 最终走 `scene.api` 的服务端接口，云端拆解动作再经云-设备通道下发；模拟设备云端并不存在，所以云端不会给它发指令 | 这不是 bug，是边界：米家侧只能「建 / 存 / 看」，真执行要用 HA 自动化（模拟设备已映射成 HA 实体，HA 在本机执行，改状态后模块会把属性同步回米家）。体检页 601 的说明里也写了这条 |
| 601 上选完模拟设备，进「触发 / 条件 / 执行动作」详情页是空列表（提示暂无可用能力） | `SceneTcaSeedHook` 写死的三个类名在 601 全被改名（`SpecSceneConfigRepository`→`OooOOOO`、`LocalDataResource`→`scene.dao.OooO`、`TcaDetailSelectViewModel`→`o00oO0o`），类找不到就只记 skip，形状兜底也没用 → 整条链挂空；其中过期判定 `isConfigExpired` 换到了 `scene.dao.OooO#OooO`，ViewModel 启动加载换成 `o00oO0o#OooOO0O()`、型号字段换成 `OooOooo`（初值空串） | 升到 v605 及以上（601 专用 `install601()` 补这两处）；三路造数据仍不挂，而且已经核对过原因（不是没查）：601 的条目是 `_m_j.t14`（POJO）套 `wzf`（14 参构造、还挂 `rbf`/`xd6`/`zhb`），而 623 那串名字在 601 上全被重分配 —— `_m_j.aps` 整个不存在，`x38` 成了文件过滤器、`a94` 成了动画回调、`oOO00000` 是 BigInteger 包装、`und` 是 `(long,int,byte[])`；自己造等于重做一套 UI 数据模型，塞错会让场景编辑页崩溃（比空列表更糟），所以不挂。**这一页是空的但设备能选到**：601 的缓存查询就是 `getDeviceByDid(did).model` → 按型号查本地 `device_config_v3_tca_simple`，所以先看这个型号在米家本地有没有 TCA 配置 —— 没有的话 601 上就是出不来（`gxo` 包装已不存在，模块造不了），换个米家已有配置的常见型号即可。日志搜「TCA 补数据 601 挂点」看两个数是否都 ≥1，再看有没有「TCA 过期判定改未过期 did=」 |
| 601 上把模拟设备选进自动化并保存，回看场景卡片却显示「设备缺失」 | 场景卡片列表（`scene.ui.list.OooO0OO`）、创建自动化页、定时器页走的是 `DeviceManagerImpl#OooOoo(did)`，它三段回落：先查 601 新加的 `device.module.OooO.OooO0o0(did)` 内存索引、再 `OooO.OooO(did)` 兜底、最后 `BleManager.getDeviceByDid` —— 假设备三处都没有；`Ooooo00(did)` 是同一套内存查询的别名（定时器页、编辑延时页在用） | 升到 v605 及以上（放行 `OooOoo` 与 `Ooooo00`）；注意 `OooO0o0` 的参数是 **mac** 不是 did，别一起放行也别拿它当按 did 查的证据 |
| 601 上给模拟设备建自动化时选不到设备 / 场景卡片显示设备缺失 | 两层原因：① 601 选设备页走接口 `_m_j.ri7`，其实现类 `DeviceManagerImpl` 上除 `getDeviceByDid` 外还有 `o00Oo0` 这一个同签名的按 did 查询，而模块的收窄规则把它一起跳过了 → 模拟 did 查出 null，设备被丢；② 取数出口从同步列表改成挂起函数 + Flow，老挂点不存在 | 升到 v604 及以上（放行 `o00Oo0`，源头就认识模拟设备）；v603 的房间分组补写仍在兜底。体检页显示「场景编辑：实验性接管（未真机验证）」；若仍看不到，看体检页「钩子命中」里 `o00Oo0` 是否 FAIL，并按三层顺序看日志：① `TCA 过滤放行 N 个模拟 did`（能力闸门）→ ② `findDeviceById null: did=`（按 did 解析）→ ③ `选设备名单补 N 台模拟设备（601 房间分组）`（终点兜底）；期间可改在 HA 侧建自动化或走语音指令表 |
| 体检页说「有 N 个钩子点失败」但功能都正常 | 失败明细里的类在目标版本上确实存在、只是方法名被 R8 挪走，形状兜底又没命中，`HookSniper` 就记成 FAIL 而不是 SKIP | 升到 v598 及以上（清掉三处假失败：`_m_j.x0p`、`specscene.manager.OooOo00`、`PluginHostApiImpl#setCurrentDid`）；仍报错就点「实时调试」看是哪一组，按 `docs/HOOKS.md` 附五对账 |
| 某功能挂了 hook 但完全不生效、体检页还显示 OK | 挂点方法在目标版本上零调用（编译器内联后留下的孤儿方法），hook 能装上但永远不触发，体检只会说「挂上了」 | 先 `python3 tools/mijia_callgraph.py build <apk> <索引目录>` 建调用表，再 `count <索引目录> <类名> <方法名>` 看次数；0 次时工具会自己给方向（漏包名会列同名候选及次数、方法名错会列该类真实有调用的方法），再按 `docs/HOOKS.md` 附二十五的判定表定性 —— 框架回调 / RN bridge / 协程续体属于正常，普通业务方法零调用才是死挂 |

## 九、排错入口：三件套 + 一条命令

按顺序，别一上来猜：

1. `更多 → 体检与调试 → 一键体检`：绿/黄/红，点红色项直达修复。
2. `实时调试`：看 Hook 有没有命中、属性有没有下发。转发找 `note=forward-bridge`，HA 找 `out=200`。
3. `导出诊断包`：脱敏配置 + 流水，用户发这个比截图有用。**导出前先在米家里正常用 10 秒**：v427 起页面级挂点 1.2 秒后才装、诊断探针 8 秒后才扫，太早导出只能拿到安装时间线。
4. 需要看进程实际读到的配置（USB 调试时）：

```bash
adb shell content call --uri content://com.mijia.devicesim.provider/config --method getReport
```

看 `configSource`（读的是哪一层）、`configDevices`、`injectDevices`。**不要拿 root 目录下的文件当证据**，米家读的不一定是它。

按现象对照的完整表在 `references/troubleshooting.md`。

## 十、文件索引

| 文件 | 什么时候读 |
| --- | --- |
| `references/device-matching.md` | 选型号、换型号、面板渲染不全 |
| `references/ha-bridge-mapping.md` | 配 haMap、量程、枚举、多实体、回写异常 |
| `references/real-device-forward.md` | 配转发、整台透传、主动下发、家庭与共享设备 |
| `references/user-onboarding.md` | 给普通用户写步骤、答疑、收证据 |
| `references/troubleshooting.md` | 按现象查原因 |
| `README.md` | 维护这份 skill 的人看：结构、约定、本版改了什么 |
| `assets/*.json` | 可直接改的合法样例 |

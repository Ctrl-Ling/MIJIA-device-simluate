# voice.json 自定义规则与 CSV 进阶写法

<cite>
**本文档引用的文件**
- [voice.example.json](file://app/src/main/assets/voice.example.json)
- [XiaoaiTextHook.java](file://app/src/main/java/com/mijia/devicesim/hook/XiaoaiTextHook.java)
- [VoiceBridge.java](file://app/src/main/java/com/mijia/devicesim/bridge/VoiceBridge.java)
- [VoiceCmdExecutor.java](file://app/src/main/java/com/mijia/devicesim/bridge/VoiceCmdExecutor.java)
- [VoiceRuleStore.java](file://app/src/main/java/com/mijia/devicesim/voice/VoiceRuleStore.java)
- [VoiceMatcher.java](file://app/src/main/java/com/mijia/devicesim/voice/VoiceMatcher.java)
- [VoiceText.java](file://app/src/main/java/com/mijia/devicesim/voice/VoiceText.java)
- [PhraseDisambiguator.java](file://app/src/main/java/com/mijia/devicesim/voice/PhraseDisambiguator.java)
- [AliasUtil.java](file://app/src/main/java/com/mijia/devicesim/voice/AliasUtil.java)
- [VoiceAutoGen.java](file://app/src/main/java/com/mijia/devicesim/voice/VoiceAutoGen.java)
- [VoiceCsv.java](file://app/src/main/java/com/mijia/devicesim/voice/VoiceCsv.java)
- [ImportKind.java](file://app/src/main/java/com/mijia/devicesim/logic/ImportKind.java)
- [ForwardTargets.java](file://app/src/main/java/com/mijia/devicesim/bridge/ForwardTargets.java)
- [VoiceRulesActivity.java](file://app/src/main/java/com/mijia/devicesim/ui/VoiceRulesActivity.java)
- [VoiceRulesPage.java](file://app/src/main/java/com/mijia/devicesim/ui/VoiceRulesPage.java)
- [ImportKindTest.java](file://app/src/test/java/com/mijia/devicesim/voice/ImportKindTest.java)
- [VoiceCsvTest.java](file://app/src/test/java/com/mijia/devicesim/voice/VoiceCsvTest.java)
</cite>

## 目录
1. [简介](#简介)
2. [项目结构](#项目结构)
3. [核心组件](#核心组件)
4. [架构总览](#架构总览)
5. [详细组件分析](#详细组件分析)
6. [依赖分析](#依赖分析)
7. [性能考量](#性能考量)
8. [故障排查清单](#故障排查清单)
9. [结论](#结论)
10. [附录：可直接使用的配置片段](#附录可直接使用的配置片段)

## 简介

`voice.json` 是「米家设备模拟器」中一个完全独立的语音指令表，独立于米家设备配置（config.json）。它的职责是把小爱同学说出的自然语言，翻译成对 Home Assistant（HA）的 HTTP 调用，或者把操作转发给米家进程驱动真设备。整个链路从「拦截 TextView 文本」开始，经过口令匹配、别名替换、默认指令改写，最终落到 HA REST 接口或本地转发。

本文面向两类读者：一类是想手写几条定制口令的用户；另一类是想用 CSV 批量导入、做增量合并的高级用户。文档会逐字段解释 voice.json，说明 CSV 的导入语义、别名与歧义消解机制，以及模糊匹配的保护闸（防止误触真设备），最后给出诊断页命中统计的解读方法和未命中的排查清单。

## 项目结构

语音相关代码分布在三个包层：

- `hook` 层：`XiaoaiTextHook` 负责拦截小爱 UI 上的文本（`TextView.setText` / `append`），把口令交给匹配器。
- `voice` 层：`VoiceRuleStore` 读解析 voice.json；`VoiceMatcher` 执行四层匹配与保护闸；`VoiceText` 做文本归一化与别名替换；`AliasUtil` 做别名冲突检测；`PhraseDisambiguator` 做同口令改名；`VoiceAutoGen` 从设备配置自动生成口令表；`VoiceCsv` 做可读表（CSV）的解析与差异计算。
- `ui` 层：`VoiceRulesActivity` 是旧入口壳，真实页面在 `VoiceRulesPage` 内以主界面 Tab 形式常驻。

```mermaid
graph TB
    subgraph "小爱进程"
        H["XiaoaiTextHook<br/>拦截 setText/append"]
        S["VoiceRuleStore.Config<br/>读取 voice.json"]
        M["VoiceMatcher<br/>四层匹配 + 保护闸"]
        A["AliasUtil / VoiceText<br/>别名替换与归一"]
    end
    subgraph "桥接层"
        B["VoiceBridge<br/>转发 HA REST"]
        C["VoiceCmdExecutor<br/>监听 voicecmd.json"]
        T["ForwardTargets<br/>主动下发统一实现"]
    end
    subgraph "米家进程"
        F["ForwardBridge<br/>宿主 API 驱动真设备"]
        L["LocalForwardDispatcher<br/>写命令队列"]
    end
    H --> S
    H --> M
    M --> B
    M --> C
    B -->|"POST /api/services/"| H["Home Assistant"]
    C --> L
    L --> F
    F --> T
```

**图表来源**
- [XiaoaiTextHook.java:1-120](file://app/src/main/java/com/mijia/devicesim/hook/XiaoaiTextHook.java#L1-L120)
- [VoiceRuleStore.java:1-80](file://app/src/main/java/com/mijia/devicesim/voice/VoiceRuleStore.java#L1-L80)
- [VoiceBridge.java:1-80](file://app/src/main/java/com/mijia/devicesim/bridge/VoiceBridge.java#L1-L80)
- [VoiceCmdExecutor.java:1-60](file://app/src/main/java/com/mijia/devicesim/bridge/VoiceCmdExecutor.java#L1-L60)

**章节来源**
- [XiaoaiTextHook.java:1-120](file://app/src/main/java/com/mijia/devicesim/hook/XiaoaiTextHook.java#L1-L120)
- [VoiceRuleStore.java:1-80](file://app/src/main/java/com/mijia/devicesim/voice/VoiceRuleStore.java#L1-L80)
- [VoiceRulesActivity.java:1-54](file://app/src/main/java/com/mijia/devicesim/ui/VoiceRulesActivity.java#L1-L54)

## 核心组件

### XiaoaiTextHook：语音入口

`XiaoaiTextHook` 不 hook 小爱任何混淆类，只挂系统 `TextView.setText`（并补一条 `append` 兜底）。原因是：小爱把用户说的话显示到对话气泡时一定会走这个 API，签名跨版本稳定，而口令表在本地只有精确匹配的文本才触发，误触面积极小。它维护的静态变量包括：最近一次命中口令、最近一次拒绝回复、去抖时间戳、Toast 实例与文案去重等。

安装时会尝试 hook `Application.onCreate` 以拿到 `Context`，然后挂载 `setText` 与 `append`。在命中窗口内若收到小爱自己说的「暂不支持这个操作」等拒绝话术，会用 toast 提示模块实际已执行，避免用户被 AI 话术误导。对于 v407 的多设备消歧，会记住候选按钮文字并把它们识别为 UI 选项而非用户口令。

**章节来源**
- [XiaoaiTextHook.java:1-200](file://app/src/main/java/com/mijia/devicesim/hook/XiaoaiTextHook.java#L1-L200)

### VoiceBridge：HA REST 转发

`VoiceBridge` 把命中后的口令发给 HA，路径固定为 `/api/services/<domain>/<service>`（点号换斜杠）。它有自己的单线程线程池和 HA 配置缓存（三级兜底：root → Provider → 本进程镜像，再退到手动 push 的 `ha.json`）。对外暴露两个入口：`fire(rule, phrase)` 从规则对象组装 payload；`fireRaw(service, entityId, payload, phrase)` 供延时任务直接使用。两者都记录诊断日志。

**章节来源**
- [VoiceBridge.java:1-200](file://app/src/main/java/com/mijia/devicesim/bridge/VoiceBridge.java#L1-L200)

### VoiceCmdExecutor 与 ForwardTargets：本地转发链路

`VoiceCmdExecutor` 在米家进程侧用 `ContentObserver` 监听 `voicecmd.json`（带 seq 去抖），按 did 找到启用中的假设备，按 key（`siid:编号`）+ kind 查 forwardMap 的主动下发规则，最终调 `ForwardBridge.fire`。v458 后转发实现统一到 `ForwardTargets`：先查 activeRule（带 value/toAction 的精确匹配），命中则交给 `ForwardBridge.fire`；否则用 forwardDid + forwardMap 编号映射构造宿主参数直接下发。属性写入调 setPropertyValue，动作下发调 doAction。

**章节来源**
- [VoiceCmdExecutor.java:1-137](file://app/src/main/java/com/mijia/devicesim/bridge/VoiceCmdExecutor.java#L1-L137)
- [ForwardTargets.java:1-137](file://app/src/main/java/com/mijia/devicesim/bridge/ForwardTargets.java#L1-L137)

## 架构总览

下面这张时序图展示一次完整语音命中的调用链：从小爱说话开始，到 HA 被调用或本地转发完成。

```mermaid
sequenceDiagram
    participant User as "用户"
    participant Hook as "XiaoaiTextHook"
    participant Store as "VoiceRuleStore"
    participant Match as "VoiceMatcher"
    participant Alias as "AliasUtil / VoiceText"
    participant Bridge as "VoiceBridge"
    participant Exec as "VoiceCmdExecutor"
    participant Fwd as "ForwardTargets"

    User->>Hook: 对小爱说出「打开次卧空调」
    Hook->>Store: read(ctx) 取得 Config(rules, aliases, defaults)
    Hook->>Match: match(text, rules)
    Match->>Alias: applyAliases 别名替换
    Match-->>Hook: Match(rule, way, distance)
    alt rule 含 localForward
        Hook->>Exec: 写 voicecmd.json (did/key/kind/value)
        Exec->>Fwd: action / property (activeRule 优先)
        Fwd-->>Exec: success / failed
    else rule 有效 HA 三要素
        Hook->>Bridge: fire(rule, phrase)
        Bridge->>Bridge: reloadIfChanged(加载 ha.json)
        Bridge-->>Hook: true/false
    end
```

**图表来源**
- [XiaoaiTextHook.java:120-200](file://app/src/main/java/com/mijia/devicesim/hook/XiaoaiTextHook.java#L120-L200)
- [VoiceRuleStore.java:80-200](file://app/src/main/java/com/mijia/devicesim/voice/VoiceRuleStore.java#L80-L200)
- [VoiceBridge.java:120-200](file://app/src/main/java/com/mijia/devicesim/bridge/VoiceBridge.java#L120-L200)
- [VoiceCmdExecutor.java:60-137](file://app/src/main/java/com/mijia/devicesim/bridge/VoiceCmdExecutor.java#L60-L137)

## 详细组件分析

### voice.json 完整字段表

顶层字段控制匹配行为，`rules` 数组的每一条是一个口令规则。`valid()` 判定：`phrase` 非空即合法；若同时有 `service` + `entityId` 则为有效的 HA 指令；若仅有 `localForward`（did 非空）也可独立成立，表示只做本地转发不发 HA。

| 字段 | 类型 | 必填 | 说明 | 默认值 |
| --- | --- | --- | --- | --- |
| `enabled` | boolean | 否 | 是否启用语音匹配 | `true` |
| `minLen` | int | 否 | 口令最小长度 | `2` |
| `maxLen` | int | 否 | 口令最大长度 | `60` |
| `dedupMs` | long | 否 | 同一句口令的去抖间隔 | `1200` |
| `rules` | array | 否 | 口令规则列表 | `[]` |
| `aliases` | object | 否 | 设备别名表：规范词 -> 其它叫法 | `{}` |
| `defaults` | object | 否 | 默认指令：喊 A 执行 B | `{}` |

每条 `rules` 内的规则字段：

| 字段 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- |
| `phrase` | string | 是 | 用户说的话，用于包含匹配 |
| `service` | string | 条件必填 | HA 服务名，如 `switch.turn_on`，点号会被换成斜杠构成 URL 路径 |
| `entityId` | string | 条件必填 | HA 实体 ID，如 `switch.xxx` |
| `payload` | object | 否 | 附加参数，会被合并进请求体 |
| `localForward` | object | 否 | 本地米家转发目标，含 `did`（假设备 did）、`key`（`siid:piid`）、`kind`（`property`/`action`）、可选 `value` |

`do_action` 等纯动作类型的 service 不需要 payload；温度、模式这类属性写入则需要对应 payload（例如 `"temperature": 26`）。示例可参考仓库自带的 `voice.example.json`。

**章节来源**
- [VoiceRuleStore.java:60-140](file://app/src/main/java/com/mijia/devicesim/voice/VoiceRuleStore.java#L60-L140)
- [VoiceRuleStore.java:200-389](file://app/src/main/java/com/mijia/devicesim/voice/VoiceRuleStore.java#L200-L389)
- [voice.example.json:1-26](file://app/src/main/assets/voice.example.json#L1-L26)

### CSV 导入规范与 ImportKind 语义

CSV 是一张「可读表」，每一行代表一条口令，五列分别为：`口令,服务,HA实体,参数,本地转发`。导出时使用 Excel 友好的 BOM（`\ufeff`）与 `\r\n` 换行，保证双击打开中文不乱码。`VoiceCsv.build` 生成 BOM + 表头 + 各行；`parse` 容忍 BOM、CRLF、空行、单元格内的逗号与换行（引号内），也兼容别人用 Excel 存成的朴素 CSV（不带引号就按逗号切）。

`ImportKind.of(raw)` 决定该文件按哪条链路处理：若首字符是 `{` 或内容包含 `"rules"` / `"phrase"`（带引号），视为 `VOICE_JSON`；若第一行包含中文「口令」或英文 `phrase`，且同时包含 `,` / `;` / `\t` 之一，视为 `CSV`；否则为 `UNKNOWN`。BOM 在判断前已被剥掉。

导入采用增量合并语义，依据 `Row.key()`（`短语 + \u0001 + ha:service\|entity 或 lf:localForward`）作为身份键，`content()`（`payload + \u0001 + localForward`）作为内容键：

- **新增**：新文件的某条 `key` 在当前表中不存在 → `added++`，计入 `addedRows`。
- **删除**：当前表有的 `key` 在新文件中消失 → `removed++`，计入 `removedRows`。
- **修改**：`key` 相同但 `content` 不同（口令不变、参数或转发细节变了）→ `modified++`。
- **同名不同目标**：同一句话打到两台设备（key 不同）既不算冲突也不算修改，算作一条新增。
- **改说法或换目标**：用户只改了 `phrase`，由于 key 变了会被当作「删旧 + 增新」，这是预期行为，差异摘要会提醒这一点。

`describe(d)` 产出人话摘要，最多带前后各三条例样，避免弹窗过长；无变更时输出「完全一样」。

**章节来源**
- [ImportKind.java:1-48](file://app/src/main/java/com/mijia/devicesim/logic/ImportKind.java#L1-L48)
- [VoiceCsv.java:1-200](file://app/src/main/java/com/mijia/devicesim/voice/VoiceCsv.java#L1-L200)
- [VoiceCsv.java:140-265](file://app/src/main/java/com/mijia/devicesim/voice/VoiceCsv.java#L140-L265)
- [ImportKindTest.java:1-68](file://app/src/test/java/com/mijia/devicesim/voice/ImportKindTest.java#L1-L68)
- [VoiceCsvTest.java:1-152](file://app/src/test/java/com/mijia/devicesim/voice/VoiceCsvTest.java#L1-L152)

### 别名与歧义消解

别名挂在 voice.json 顶层 `aliases`，键是**设备名**——因为口令表的 `phrase` 由设备名生成（见 `VoiceAutoGen`），所以语音里把别名替换成设备名后就能命中原口令。`VoiceText.applyAliases` 按别名长度降序替换，避免短别名抢先截断长别名。

`AliasUtil.splitAliases` 把别名输入切成列表：中英文逗号、顿号、分号、换行都当分隔符，去空白、去重、保序。`findConflicts` 做三类冲突检测（从重到轻）：

1. 别名 == 其它设备的名称（替换后会串到那台设备）；
2. 别名 == 其它设备名下已有的别名（两台设备同一叫法，替换结果不确定）；
3. 别名 == 本机名称（提示级，无意义但不硬拦）。

多同名设备的歧义消解由 `PhraseDisambiguator.disambiguate` 完成：同一个口令的一组里，挑「设备名本来就没被简称折叠过」的那条保留原口令（例如主卧空调 保留给挂机），其余依次补：① 设备全名比简称多出来的那截（`主卧空调 → 主卧中央空调`）→ ② 实体功能词（`强效净化`）→ ③ 序号兜底（`+2、+3…`，跳过已被占用的）。`VoiceAutoGen.generate` 内部通过 `disambiguate` 包装这一算法，并把改动记入 notes。

`VoiceMatcher.resolve` 在运行时把 `defaults`（喊 A 执行 B）当成虚拟口令参与匹配，命中唯一匹配的 key 后再用目标口令走一遍完整匹配（含模糊与别名）；任何一步出现歧义都不改派，退回原文匹配。

```mermaid
flowchart TD
    Start(["别名输入"]) --> Split["splitAliases 切词去重保序"]
    Split --> Conflicts{"findConflicts 检测"}
    Conflicts -->|1. 撞其它设备名称| Report1["报告名称冲突"]
    Conflicts -->|2. 撞其它设备别名| Report2["报告别名冲突"]
    Conflicts -->|3. 与本机同名| Report3["提示本机同名"]
    Conflicts -->|无冲突| Use["保存并生效"]
    Report1 --> Use
    Report2 --> Use
    Report3 --> Use
```

**图表来源**
- [AliasUtil.java:1-150](file://app/src/main/java/com/mijia/devicesim/voice/AliasUtil.java#L1-L150)
- [PhraseDisambiguator.java:1-114](file://app/src/main/java/com/mijia/devicesim/voice/PhraseDisambiguator.java#L1-L114)
- [VoiceAutoGen.java:350-420](file://app/src/main/java/com/mijia/devicesim/voice/VoiceAutoGen.java#L350-L420)

**章节来源**
- [AliasUtil.java:1-150](file://app/src/main/java/com/mijia/devicesim/voice/AliasUtil.java#L1-L150)
- [VoiceText.java:1-192](file://app/src/main/java/com/mijia/devicesim/voice/VoiceText.java#L1-L192)
- [PhraseDisambiguator.java:1-114](file://app/src/main/java/com/mijia/devicesim/voice/PhraseDisambiguator.java#L1-L114)
- [VoiceMatcher.java:200-300](file://app/src/main/java/com/mijia/devicesim/voice/VoiceMatcher.java#L200-L300)

### 高级匹配：四层匹配与保护闸

`VoiceMatcher` 的分层策略如下：

| 层级 | 名称 | 含义 | 优先级 |
| --- | --- | --- | --- |
| 1 | 精确包含 | 原文直接含口令（保持旧行为） | 最高 |
| 1.5 | 语序颠倒 | 「除醛仪打开」与「打开除醛仪」等价，动作词需在口令首尾且与主体相邻 | 次高 |
| 3 | 归一化包含 | 去空格标点 / 全角转半角 / 中文数字转阿拉伯 / 同音字归一后再包含 | 中 |
| 4 | 受限编辑距离 | 整句里找与口令最接近的滑窗子串，允许 1~2 个字差异 | 最低 |

三道保护闸（第 3/4 层额外受 `protectedPass` 约束）：

- 数字序列必须完全一致 —— 26 度绝不会听成 24 度；
- 反义词对必须一致 —— 打开不会判成关闭、制冷不会判成制热（`OPPOSITES` 组）；
- 疑问句 / 否定句不做模糊触发（`FUZZY_BLOCKERS` 组）。

此外还有几道软保护：最佳分数并列多个候选时直接放弃（有歧义宁可不触发）；同长口令若指向不同动作（同口令两台设备、不同 payload）直接放弃（v330，不再静默取第一条）。`targetSig` 用 `service|entityId|排序后的 payload|localForward` 做动作签名比较，保证真正不同的动作不会被错误放行。阈值策略：口令长度 ≤ 8 允许 1 字差异，更长允许 2 字差异。

```mermaid
flowchart TD
    Entry(["matchCore(text, rules)"]) --> RawTrim["trim + normalize"]
    RawTrim --> Layer1{"第 1 层：精确包含"}
    Layer1 -->|命中| SigCheck{"目标签名唯一？"}
    SigCheck -->|是| ReturnExact["返回 Match(\"精确\")"]
    SigCheck -->|否| Conflict1["阻止触发（不同动作）"]
    Layer1 -->|未命中| Layer15{"第 1.5 层：语序颠倒"}
    Layer15 -->|命中| ReorderBest{"主体最长且唯一？"}
    ReorderBest -->|是| ReturnRev["返回 Match(\"倒装\")"]
    ReorderBest -->|否| Conflict2["阻止触发（歧义）"]
    Layer15 -->|未命中| Layer3{"第 3 层：归一化包含"}
    Layer3 -->|命中| NormUnique{"归一后口令唯一？"}
    NormUnique -->|是| ReturnNorm["返回 Match(\"归一化\")"]
    NormUnique -->|否| Conflict3["阻止触发"]
    Layer3 -->|未命中| Layer4{"第 4 层：受限编辑距离"}
    Layer4 -->|存在最优| Protect{"数字 + 反义词保护闸通过？"}
    Protect -->|是| ReturnFuzzy["返回 Match(\"模糊\", distance)"]
    Protect -->|否| Block["拒绝触发"]
    Layer4 -->|并列最优| Conflict4["阻止触发（并列歧义）"]
```

**图表来源**
- [VoiceMatcher.java:1-180](file://app/src/main/java/com/mijia/devicesim/voice/VoiceMatcher.java#L1-L180)
- [VoiceMatcher.java:200-551](file://app/src/main/java/com/mijia/devicesim/voice/VoiceMatcher.java#L200-L551)
- [VoiceText.java:1-192](file://app/src/main/java/com/mijia/devicesim/voice/VoiceText.java#L1-L192)

**章节来源**
- [VoiceMatcher.java:1-578](file://app/src/main/java/com/mijia/devicesim/voice/VoiceMatcher.java#L1-L578)
- [VoiceText.java:1-192](file://app/src/main/java/com/mijia/devicesim/voice/VoiceText.java#L1-L192)

### 诊断页中的命中统计解读

诊断区位于 `VoiceRulesPage` 的「实测诊断（喊话后看这里）」卡片中，默认折叠，展开仅列最近 5 条。页面进入前台时启动 1.5 秒轮询刷新诊断区。诊断数据来自 CallLog 中 `OP_VOICE` 与 `voice-local-forward` 两条事件：

- `voice-no-ha`：未配置 HA 连接，忽略语音指令；
- `voice-delay-no-ha`：延时指令因未配置 HA 被忽略；
- `forwarded`：已转发成功；
- `no-device`：找不到假设备 did；
- `no-forward`：假设备未配 forwardDid；
- `bad-key`：key 格式错误；
- `FAIL`：转发失败，无匹配规则且兜底下发失败；
- `reject-toast`：命中窗口内收到了小爱的拒绝回复并已提示。

解读建议：先看 `voice-no-ha` 是否出现（确认 base_url 与 token 正确）；再按 `outcome` 列筛选，`forwarded` 代表成功，其余均为失败原因；若命中了但被阻断，查看界面上的冲突提示（`CONFLICT` 状态会列出具体哪条口令指向不同动作）。

**章节来源**
- [VoiceRulesPage.java:250-320](file://app/src/main/java/com/mijia/devicesim/ui/VoiceRulesPage.java#L250-L320)
- [VoiceBridge.java:180-200](file://app/src/main/java/com/mijia/devicesim/bridge/VoiceBridge.java#L180-L200)
- [VoiceCmdExecutor.java:110-137](file://app/src/main/java/com/mijia/devicesim/bridge/VoiceCmdExecutor.java#L110-L137)

## 依赖分析

```mermaid
graph LR
    XH["XiaoaiTextHook"] --> VRS["VoiceRuleStore"]
    XH --> VM["VoiceMatcher"]
    XH --> VT["VoiceText"]
    XH --> VB["VoiceBridge"]
    XH --> VC["VoiceCmdExecutor"]
    VM --> VT
    VM --> VD["VoiceDeviceOrder"]
    VC --> FT["ForwardTargets"]
    VC --> FB["ForwardBridge"]
    FT --> FAC["HostApiCaller"]
    VT --> AU["AliasUtil"]
    VG["VoiceAutoGen"] --> PD["PhraseDisambiguator"]
    VG --> VRS
    VP["VoiceRulesPage"] --> VRS
    VP --> VM
    VP --> AC["AliasUtil"]
    VP --> AVG["VoiceAutoGen"]
    VP --> CSV["VoiceCsv"]
```

**图表来源**
- [XiaoaiTextHook.java:1-120](file://app/src/main/java/com/mijia/devicesim/hook/XiaoaiTextHook.java#L1-L120)
- [VoiceMatcher.java:1-80](file://app/src/main/java/com/mijia/devicesim/voice/VoiceMatcher.java#L1-L80)
- [VoiceAutoGen.java:1-60](file://app/src/main/java/com/mijia/devicesim/voice/VoiceAutoGen.java#L1-L60)
- [VoiceCsv.java:1-40](file://app/src/main/java/com/mijia/devicesim/voice/VoiceCsv.java#L1-L40)

依赖关系清晰分层：hook 层只负责捕获与调度，匹配逻辑集中在 `voice` 包（纯函数 + 少量 Android 调用），下行链路由 `bridge` 层的 `VoiceBridge` 与 `ForwardTargets` 收口。`VoiceAutoGen` 与 `PhraseDisambiguator` 分离使得改名算法可以离线 JVM 单测，避免回归影响用户感知最严重的口令冲突问题。

**章节来源**
- [VoiceAutoGen.java:1-100](file://app/src/main/java/com/mijia/devicesim/voice/VoiceAutoGen.java#L1-L100)
- [VoiceCsv.java:1-40](file://app/src/main/java/com/mijia/devicesim/voice/VoiceCsv.java#L1-L40)

## 性能考量

- **文本捕获防重入**：`sRewriting` 标志防止 feedback toast 再次触发 setText，形成无限回环。
- **Toast 收敛**：复用单个 Toast 实例 + 文案去重（`TOAST_DEDUP_MS = 2500ms`），Android 会把多条 makeText().show() 排队逐条显示，改用 setText()+show() 覆盖当前这条，做到一次动作只显示一条。
- **HA 配置懒加载**：`VoiceBridge.reloadIfChanged` 只在 sig 变化时重建 base_url 与 token，并用单线程线程池异步发起 POST。
- **语音命令去抖**：`VoiceCmdExecutor.sLastSeq` 保证同一条命令只执行一次。
- **模糊匹配开销**：四层匹配在规则数较多时有线性扫描成本，但每层都有提前短路（精确命中即返回），且 edit distance 仅在前三层都未命中时才遍历全部规则。
- **诊断轮询**：页面在前台时每 1.5 秒刷新一次诊断区，离开即移除回调，避免后台空转。

[本节为通用性能讨论，不直接分析具体文件]

## 故障排查清单

当语音未命中时，可按以下顺序逐项检查：

1. **确认 voice.json 已生效**：查看诊断页「状态」卡的「启用」「配置来源」「HA 连接」。source 可能是 `root` / `provider` / `mirror` / `none`；`none` 表示三者都没读到，需要检查 provider 或 root 文件权限。
2. **检查 HA 连接**：若 outcome 为 `voice-no-ha` 或 `voice-delay-no-ha`，说明 base_url 为空。`VoiceBridge` 的三级兜底（root → Provider → mirror → 手动 push 的 `ha.json`）需确保至少一级能读到。
3. **检查口令长度限制**：`minLen` / `maxLen` 会在解析时被钳制（`minLen ≥ 1`，`maxLen ≥ minLen`）。超长或过短的口令可能被过滤。
4. **检查是否被保护闸拦截**：若含疑问/否定语气（`吗`、`呢`、`别`、`不要` 等）、数字不一致、反义词对矛盾，会在第 3/4 层被 `protectedPass` 拒绝。
5. **检查是否因歧义被放弃**：若最佳分数并列或多条精确命中指向不同动作，会返回 null 并记录冲突详情。可使用界面上「试一句」配合 `Probe.Kind.CONFLICT` 查看具体是哪条口令冲突。
6. **检查 alias 替换是否导致意外**：别名替换发生在未命中精确/倒装后才触发，若替换后仍然没命中，可能是别名拼写与实际设备名不符。
7. **检查 default 指令改写**：若 `defaults` 中的 key 与真实口令字面撞车，`resolve` 会先按 key 匹配，命中后再用目标口令重新匹配；若目标不存在或有歧义，整体退回原文匹配。
8. **检查 localForward 目标**：若 only 本地转发，`service`/`entityId` 可为空；但 `did` 必须存在且假设备 must be enabled 且有 `forwardDid`，否则会被 `VoiceCmdExecutor` 按 `no-device` 或 `no-forward` 忽略。
9. **检查 key 格式**：`key` 必须是 `siid:piid` 形式，否则记录 `bad-key` 并被忽略。
10. **检查文件是否为 UNKNOWN**：导入时若 `ImportKind.of` 返回 `UNKNOWN`，文件既不被当 JSON 也不被当 CSV 处理，需检查第一行是否含「口令」/`phrase` 且含分隔符。

**章节来源**
- [VoiceMatcher.java:300-551](file://app/src/main/java/com/mijia/devicesim/voice/VoiceMatcher.java#L300-L551)
- [VoiceRuleStore.java:200-389](file://app/src/main/java/com/mijia/devicesim/voice/VoiceRuleStore.java#L200-L389)
- [ImportKind.java:30-48](file://app/src/main/java/com/mijia/devicesim/logic/ImportKind.java#L30-L48)
- [VoiceCmdExecutor.java:70-137](file://app/src/main/java/com/mijia/devicesim/bridge/VoiceCmdExecutor.java#L70-L137)

## 结论

`voice.json` 的设计围绕三条主线：**安全**（保护闸与歧义放弃，宁可漏触发不误触发真设备）、**可控**（顶层开关、别名、默认指令、增量导入差异预览）、**易用**（可读 CSV 让非技术人员也能参与维护）。XiaoaiTextHook 以极低的侵入性拦截文本，VoiceMatcher 用四层渐进式匹配平衡容错与精度，VoiceBridge 与 VoiceCmdExecutor 分别承载 HA 转发和本地转发两条出口。理解这些边界条件后，用户可以放心地手写定制口令、批量导入表格，并在诊断页快速定位「为什么这句没生效」。

[本节为总结性内容，不直接分析具体文件]

## 附录：可直接使用的配置片段

### voice.json 基础片段（摘自示例）

参考 [voice.example.json](file://app/src/main/assets/voice.example.json)，包含 `enabled`、`minLen`、`maxLen`、`dedupMs` 和 `rules` 数组。每条规则的 `phrase` 为用户口令，`service` 为目标服务（`switch.turn_on` / `switch.turn_off` / `climate.set_temperature`），`entityId` 为目标实体，`payload` 携带附加参数（如 `{"temperature": 26}`）。

### 带本地转发的口令片段

可在规则中加入 `localForward`，其 `did` 填假设备 did，`key` 填 `siid:piid`，`kind` 填 `property` 或 `action`，可选 `value`。该口令会经 VoiceCmdExecutor 落盘为 voicecmd.json，由米家进程侧转发到宿主 API 驱动真设备，不走 HA。

### CSV 样例头部与行

CSV 五列分别为 `口令,服务,HA实体,参数,本地转发`。参数列可放置 JSON 字符串（支持嵌套逗号，需用双引号包裹）；本地转发列同样放 JSON。注意：只改 `phrase` 不改目标的行在差异统计中会被计为「删旧 + 增新」，这是 `Row.key()` 基于短语命名的预期行为。

**章节来源**
- [voice.example.json:1-26](file://app/src/main/assets/voice.example.json#L1-L26)
- [VoiceCsv.java:1-120](file://app/src/main/java/com/mijia/devicesim/voice/VoiceCsv.java#L1-L120)
- [VoiceCsvTest.java:1-152](file://app/src/test/java/com/mijia/devicesim/voice/VoiceCsvTest.java#L1-L152)
- [VoiceRuleStore.java:60-140](file://app/src/main/java/com/mijia/devicesim/voice/VoiceRuleStore.java#L60-L140)
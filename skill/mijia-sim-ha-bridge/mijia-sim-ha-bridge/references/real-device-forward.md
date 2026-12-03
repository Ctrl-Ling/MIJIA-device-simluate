# 真设备转发（"夺舍"）：模拟设备 → 米家真实设备

## 需求与结论

米家里已有一台真设备（射频控制器、情景 mesh 开关、智能插座等），想再建一台假的、用更贴切的界面（如电动窗帘），操作假设备时把命令转发给真设备执行。**界面/语音入口是假的，动作落到真设备。**

v202+ 已实现，且不需要反编译宿主 API、不需要 HA、不需要定期维护。核心做法：假设备被操作时，把米家参数对象里的 `did`（及可选编号）改成真设备的值，然后**放行米家原生链路**——米家用自己的云端/局域网通道把命令下发给真设备。因为此刻 did 已是真 did，本模块其余 Hook 的"是否假设备"判断一律为否、自动放行，不会递归、不会被本地状态机吞掉。

这与 HA 桥接是**两条独立通道**：HA 桥接 POST 到 Home Assistant；转发直接借米家链路驱动真设备。**转发开启的设备不再走本地状态机/HA 下发**（互斥）。

## 配置流程（v203+ 推荐，2 步，不用手打 did/编号）

1. **让模块读到真设备清单**：装好模块后打开一次米家 App 首页，让设备列表刷新——米家进程把账号里真实已配设备 `did/model/name` 推给模块（只推真设备，自动排除假设备）。"还没读到"就多刷一次首页再回来。
2. **新增假设备时直接选**：新建/编辑设备页，型号下方就是「米家三方设备映射」卡片：
   - 点「选择真设备」→ 列出账号里所有真设备（带名字、型号、did）→ 选一台；
   - 模块按两台设备的 MIoT spec **自动对齐动作编号**（按官方功能语义键匹配，不按私有枚举），逐条列出对齐结果、填进草稿 JSON，**可手改**；
   - 保存即可。

老入口仍在：设备列表长按 →「真设备转发」可快速改 did/映射，完全兼容。

### 全局开关（v353+）

「绑定真实设备」是全局开关（更多开关里，默认关）：
- 关闭时设备详情页**不显示**三方映射卡片，真设备采集整条链空转（`captureRealDevices`/`publishRealDevs`/`remember` 等先过闸），根治 hook 后的米家卡顿。
- 开关 0→1 跳变时主动触发全家庭重扫，打开瞬间即补采，无需重启。
- 关绑定后"刷新真设备列表"完全不需要（采集链空转）；但**装新版本首次打开仍会自动重启一次**让新 Hook 注入（必须）。

## 家庭 / 房间 / 共享设备（v343-v352 积累的经验）

- **清单跨家庭累积**：`captureRealDevices()` 不能每次用当前设备集合整体覆盖 `realdevs.json`，否则切家庭把上个家庭设备冲掉（曾导致公牛晾衣架在 A 家庭绑定的真设备切到 B 家庭就失联）。改为按 did 累积，每条带 `homeId`。
- **homeId 三层判定**：设备 bean 直读 `homeId/homeID/houseId` → `roomId` 经 `HomeScope.homeIdOfRoomId` 反查 → did 名单（`Home#getAllDids/getDids`）反查。米家只对当前家庭调 `getAllDids`，v349 起用 `HomeAutoScanHook` hook `Home.parse/mergeDids` 缓存所有 Home 对象，延迟 1.2s 快扫 + 15s 兜底，自动抓全所有家庭归属。
- **共享设备**：米家不把共享设备放进任何家庭的 `getAllDids`。判定必须是"全家庭名单采全后仍查不到归属"才算共享，加 `isAllHomesScanned()` 闸门——否则模块更新/重启瞬间映射表为空，会把所有设备误标共享（v352 修）。共享设备在 UI 单列「共享设备」分组，家庭选择列表最后一项，不混入普通家庭。
- **子设备 `.sN` 回退主 did**：米家 did 名单登记的是主 did（如 `2189294185`），设备集合里是子 did（`.s2/.s3`），精确匹配全失败会被误标共享。`HomeScope.homeIdOfDevice()` 去 `.sN` 后缀回退主 did。
- **个人设备过滤**：手机/平板 did 以 `phone.` 开头、model=`mphone.phone.online`；小米手环 `miwear.watch.*`；还有 huami/amazfit/miband/xiaomi.watch/xiaomi.band/mijia.* ——采集和 UI 两层都过滤，不作为转发目标。
- **bean 识别**：`looksLikeDeviceBean` 不能只认 4 个精确类名，`giot.etool.*`（Gra 射频控制器）等新 bean 会被跳过。放宽为 `com.xiaomi.smarthome.device.*` 包 + 有 did 字段。
- **磁盘恢复**：内存表 `sRealDevsByDid` 重启即清，只在设备集合出口出现才重采，某些页设备永久丢。install 时从 `realdevs.json` 恢复；did→家庭映射也落盘（`did-homes.json`），恢复顺序：**先恢复映射 → 再恢复清单 → 无条件 refreshRealDevsFamily() 当场纠正**。
- **转发种子**：已绑定转发目标（`extra.forwardDid` / `forwardMap[].toDid`）即使采不到也建种子行（name 用 did 兜底、标 seed），按真 did 查到 bean 时补全型号/名称。**种子必须读内存配置**（`ConfigRepository.current()`），不能 `ConfigChannel.readConfig(null)`——后者只读 root 文件、读不到 Provider 配置；且 install() 早于 bootstrap()，要挂 ConfigRepository 监听 + 立即补一次。

## 映射规则格式（可选）

JSON 数组，每项：
```json
[
  {"from":"2:1", "to":"2:1", "kind":"property"},
  {"from":"2:2", "to":"2:1", "kind":"action", "toDid":"1234567890"}
]
```

| 字段 | 含义 |
|---|---|
| `from` | 假设备侧的 `siid:编号` |
| `to` | 真设备侧 `siid:编号`（缺省 = from） |
| `kind` | `property`（属性，编号 piid）或 `action`（动作，编号 aiid） |
| `toDid` | 可选，该项单独指定目标真 did（缺省用 `forwardDid`） |

- 不配或配 `[]`：**整台透传**，只换 did，siid/piid/aiid 原样。适合两台设备用同一套 MIoT 编号。
- 配了规则：按 `from` 精确匹配，没匹配到的回退整台透传。
- 一条 params 含多个属性的（RN 通道），按第一条命中项改写整串。
- **编号不一致必须精确映射**，否则命令发到真设备错误属性/动作，表现为"没反应"。

## 覆盖的 Hook 通道

| 通道 | Hook 位置 | 转发方式 |
|---|---|---|
| 标准属性写 | `HostApiPanelHook` / `SpecPanelHook` 的 setPropertyValue / setSpecProperty | 改 `PropertyParam` did/编号后放行原方法 |
| 标准动作 | 两处的 doAction | 改 `ActionParam` did/编号后放行 |
| RN 插件 | `RnDeviceCallStub` 的 set_properties / action | 改 `callMethodFromCloud` did 参数与 params JSON 后放行 |

真设备**必须是米家里真实存在、在线的设备**——命令最终走米家链路，云端认这台设备才成功。

## 可观测性

每次转发写一条 CallLog（`op=EVENT`、`note=forward-bridge`）：`假did/操作 → 真did/编号`。
- 有记录 → 已下发，去真设备看动作；
- 没记录 → 查 `forwardDid` 是否填对、是否 9 开头假 did。

## 边界与风险（务必读）

- **单向发码设备无状态回读**：射频/红外通常只发码、不回报"窗帘开到 37%"。假设备读数仍靠本地状态机模拟，**界面可能与真实状态不同步**。要缓解只能在真设备侧补状态传感器，超出本模块范围。
- **高危设备跳过**：门锁、燃气、大功率插座**不建议转发**，误操作有真实物理后果。
- **联动范围**：转发由米家原生链路下发，真设备参与的云端自动化照常生效；但**假设备本身仍是本地模拟，云端不认它**。
- **转发与 HA 互斥**，清空 forwardDid 恢复原行为。

## 验证顺序（低成本起步）

1. 先选一台**无害真设备**（智能插座或射频开关），别一上来用窗帘电机/门锁。
2. 建假设备，配 `forwardDid` 整台透传，操作假设备，看流水有没有 `forward-bridge`。
3. 看真设备有没有实际动作。有 → 链路通；再换界面型号、用 `forwardMap` 调编号。
4. 编号对不上时开"实时调试"看真设备的可调用属性/动作编号，据此填 `from`/`to`。

只要第 3 步跑通，需求本质就完成了，后续只是换界面和调编号。

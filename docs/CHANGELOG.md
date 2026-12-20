<!--
  Author: Ctrl-Ling
  Last Modified By: Ctrl-Ling
  Last Modified At: 2026-12-22 09:20:00 +08:00
-->

# 版本历史

本 fork 的完整版本记录（相对上游新增的部分），按版本号倒序。同一行里的多个版本（如 `v180–v184`）表示那几次改动一起发布。

- 最近几版在 [README](../README.md#版本历史本-fork) 里也有摘要。
- App 内「关于 → 更新日志」读的是 `app/src/main/assets/changelog.json`，只保留最近若干条，内容与本表一致。
- 想了解某个版本为什么这么改，用 `git log --grep=vNNN` 定位当时的提交说明。
- 本表每个版本都在本地出包验收；提交到上游的 PR 走 head 分支 `feat/v558-upstream`（[PR #28](https://github.com/Ctrl-Ling/MIJIA-device-simluate/pull/28)，覆盖 v602 起全部提交），仓库主线分支仍是 `feat/v433-order`。
- v631 之后还有一批**纯文档/工具提交**（静态自查，不占版本号，故不在下表）：`docs/HOOKS.md` 附四十六–附七十九 把在线态来源、两版 `createCardRoot` 全图、`Device`/`BleDevice` 判等契约、小组件缓存写侧、`mainpage/env` 云端直读等逐条结案，逐轮过程见 `docs/night-check-log.md`。

| 版本 | 日期 | 内容 |
|---|---|---|
| v665 | 2026-12-22 | 「移动到房间」的致命大小写错误：`ConfigProvider.control()` 与 `CmdExecutor.once()/exec()` 都是 `String op = ...toLowerCase(Locale.ROOT)`，随后却与驼峰字面量 `"moveRoom"` / `"pingRealList"` 比较 —— 恒不成立，两条分支从未执行。于是 moveRoom 掉进 Provider 的 `did.isEmpty()` 分支返回 `{accepted:false,error:"no-did"}`（无 seq），界面 `seq=0` → `wait=null` → 只显示 `err_move_no_ack`「命令没被米家进程收走」，与真因无关。改法：三处一律比小写；`pingreallist` 在 Provider 里新增一条不需要 did 的通道（写 cmd.json + notify + maybeLaunchHome + 回 seq）。失败提示新增 `err_move_rejected`：Provider 拒收时把它的 `error` 原样带出。归并可撤回：`SimConfig.realSplit`（did 集合）记录「拆成独立一行」，折叠的三条来源（宿主 `parentId` / `realParents` / did 形状）全部让路；逐键面板 `showEntityActions` 新增拆开入口（按键折叠后行本身已不可见，这是唯一撤回点）；「取消归属」与「归到父设备」同步写/清 `realSplit`。另外修 `pingRealListCapture` 读 `optBoolean("ok")` —— Provider 回的是 `{accepted,seq}`，从来没有 `ok`，所以 v661 的「采完刷一次列表」也没生效 |
| v664 | 2026-12-22 | 修 v663 直连通道在 623 上的挑法错误：`com.xiaomi.smarthome.homeroom.HomeManager` 在 classes25.dex 里声明了三个 PUBLIC `(String)→Room` —— `o000OOO`（经 `_m_j/eyb.Oooo0oo`，比 `Room.getId()`）、`OoooOo0`（经 `eyb.OooOo0o`，比 `Room.getName()`）、`OoooOoO`（经 `HomeManager$OooOOOO.o0OOO0o`，也比 `Room.getName()`）。v663 按「第一个同形状」取方法，落到按名字那两个时房间 id 进去恒为 null，623 直连必然报「no such room」。现在 `roomById()` 调用后拿返回值 `Room.getId()` 与 roomId 回验，对不上换下一个；再兜底 `currentHome()` + `Home.getRoomList()` 按 id 找；家庭对象按 `Room.getParentid()` → `(String)→Home` 且用 `Home.getId()` 回验，取不到再退回当前家庭 |
| v663 | 2026-12-21 | ①卡片大小改回「两边都能设」+ 双向同步：真机读 `realCardSizes`，米家写档位时同步落库，读侧发现 `comFlag` 与本地不一致就以 comFlag 为准回写（谁后改谁生效）。②移动房间：回执改读嵌套 `ack`（v661 读外层 error 永远为空，所以任何失败都显示 no-ack），并把执行挪到工作线程；新增直连 homeroom 单例的退化路径。③按键折叠新增手动父设备（`realParents`）。④撤掉真实设备重命名（`realNames` 不再读）|
| v662 | 2026-12-21 | 修 v661 `Ui.HeaderListAdapter` 的回收串样：只重写 `getView` 给第 0 项改样式，表头被回收后会套到普通选项上（灰字 + 20dp 内边距）。补 `getViewTypeCount()/getItemViewType()` 分两种 view type，表头与选项各自回收；一屏放得下的弹窗看不出，设备/房间多的列表会明显错位 |
| v661 | 2026-12-21 | 用户三条回执。①**卡片大小改由米家说了算**：v660 只修掉 `-1` 漏进读侧，真机上仍调不动，因为 v653 允许给真实设备存本地档位、读侧一压就把米家的写盖掉。现在真实设备整体不覆盖（`cardSizeOverride` 对非模拟 did 直接返回 `NO_OVERRIDE`，`realCardSizes` 旧值失效但不删库），行菜单撤掉「卡片大小」；模拟设备新增 `hostVerdict(Device)`，宿主 `comFlag` 的 bit6/bit11 已被置起时 `GET_CARD_SIZE`/`RESOLVE` 全部让路。②**移动到房间弹窗没有选项的真因**：`Ui.list(msg, items)` 用 `setMessage`+`setItems` 双设，部分机型只画说明、列表项整块不渲染（v633 在导出弹窗上撞过一次），改成「说明作不可点表头」的 `HeaderListAdapter`，18 处调用点一并修好。③**多实体设备仍每台一行**：`DeviceListHook.captureRealDevices` 被 `bindingEnabled()` 门控，转发开关关着就永远吃老清单，`parentId`/`isSub` 补不进去 —— 新增 `forceCaptureOnce()` + `op=pingRealList`（界面开真实设备页时 ping，只放行一轮采集），并加 `parentOfDid` 按「父 did.序号」形状兜底认父 |
| v660 | 2026-12-21 | 用户四条回执。①**修「模块装着时米家里调不动卡片大小」**：`CardSizeHook.cardSizeOverride` 对真实设备走 `return cfg.realCardSize(did)`，而 `SimConfig.realCardSize` 用 `-1` 表示「没设过（跟随米家）」、`CardSizeHook` 的哨兵却是 `Integer.MIN_VALUE` —— 于是 `-1` 被当成合法档位 `param.setResult(-1)` 回给 `Device.getCardSize()`，601/623 的 `CardScale` 解析与首页 `UIModel$DeviceModel.scale` 也一并吃到 `-1`（`scaleFor` 落到 Middle 分支），所有真实设备的卡片大小被钉死、米家里长按「設為大/小卡片」写回了 `comFlag` 也被读侧压掉。改为 `int real = cfg.realCardSize(did); return real < 0 ? NO_OVERRIDE : real;`。②**多实体设备收成一台、点进去逐键维护**：`MainActivity.loadRealDevices` 折叠时把子行按父 did 收进 `realSubsByParent`，主设备行菜单第一项改成「按键/情景开关（共 N 个）」，`showEntityPanel` 列出每个按键（名称 + 是否已换图标），`showEntityActions` 提供换图标/恢复原图/重命名/恢复名称，**刻意不含卡片大小**（大小属于整台设备）。③**修「改多实体设备图标不生效」**：米家的列表把按键当独立设备各占一行，只改主设备 did 时那些按键行当然不变 —— `applyRealIcon` 现在给主设备换图时，把它名下 `cfg.realIcon(subDid)` 仍为空的按键一起写上同一个图标（逐个设过的不动；恢复原图只清主设备，避免误删逐键设置）。④**图标库品类筛选**：`IconPickerActivity` 新增品类 chip 行（`buildCatRow`/`addCatChip`），品类来自 `DeviceCatalog.find(model).category`（图标 id 即型号名，1602 次 find 结果缓存在 `catOfId`），超过 12 个品类只列数量最多的 12 个、其余归「其他」，底部实时显示「品类 · 当前 N / 全量 M 张（关键字…）」；原有关键字搜索保留。⑤顺带补图标链可观测性：`HookReport.once`（同 group+target 只记一次）、`RealIconHook`/`IconDrawHook` 首次真命中各上报一条 `#hit`，体检页新增 ⑧d「真实设备换图标」按「挂没挂 → 有没有真命中」两级说明 |
| v659 | 2026-12-21 | 修「装完 v658 家庭房间筛选整个消失」。真因不在 v658 的改动本身：两排 chip 的唯一数据源是 `homes.json`，而这份清单由米家进程在「家庭归属扫描」过程中写 —— 装模块必须重启米家，重启后到扫描跑完之间它是空的，`parseRealHomes` 拿不到就只能让 `realHomeOrder` 为空、`bindRealHomeChips` 整排 GONE，而 `realEmpty` 那句指路只在「筛空了」时才显示，于是用户看到的是一片没有任何筛选、也没有任何说明的清单。修法分两层：①`MainActivity.buildScopeFromDevices` 在 `realHomeOrder` 为空时用设备清单自带的 `homeId`/`roomId` 反推家庭与房间（家庭顺序按清单出现顺序、名字先用 id），`realRoomNames`/`realHomeOfRoom`/`realRoomByDid` 一并填上，保证只要设备带归属就有 chip；真读到 `homes.json` 时 `parseRealHomes` 整体覆盖这一层，不留脏值。②`realHomeOrder` 为空且 `realWithScope == 0` 时（一份归属都没有）在计数行追加 `hint_real_scope_missing`「家庭/房间还没采到，重启米家后进一次设备列表再回来」，把「本来就没有家庭」与「还没采到」分开 |
| v658 | 2026-12-21 | 真实设备页三件事。①**按键折叠**：601 反汇编确认 `com.xiaomi.smarthome.device.Device` 自带 `parentId`/`parentModel` 字段与 `isSubDevice()`/`getParentId()` 方法（类块 plain dump 1783179 起，实例字段 59 个），多键开关的按键与情境面板的情景开关在米家里就是独立 did 的虚拟设备，所以会一台台平铺进 `realdevs.json`。采集段补记 `parentId`/`isSub` 并纳入「有没有变化」的判定；`RealDeviceAdapter.Row` 加同名字段与 `subCount`，第二行给子设备标「按键」、给父设备标「含 N 键」；`loadRealDevices` 在筛选之后做折叠（父设备不在当前清单就自己单列，不会整台消失），计数行改成可点，`SimConfig.realShowSubKeys`（默认 false，false 不写盘）控制展开/收起。②**移动到房间**：真实设备行菜单加「移动到房间」，同家庭内两级选（家庭 → 房间，已在该房间的不列）；命令 `{"op":"moveRoom","roomId":..,"dids":[..]}` 走既有的 `cmd.json` 通道（`ConfigProvider.control` 为它放宽 did/key 校验），米家进程的 `CmdExecutor` 分流到新建的 `bridge/RoomMover` —— 反射宿主公开插件 API `XmPluginHostApi.instance().moveDevicesToRoom(String,List,Callback)`（601 索引确认 `instance()``()LXmPluginHostApi;` 为 PUBLIC STATIC 有实现、`moveDevicesToRoom` 为 PUBLIC 有实现、`Callback` 只有 `onSuccess(Object)`/`onFailure(int,String)`），用 `Proxy` 接回调、最多等 4s，结果按 `ok`/`error` 回执。成功后 `MainActivity.realRoomLocalOverride` 先把这台按目标房间显示，等米家 `homes.json` 的 did 归属追平就自动摘掉。跨家庭不做：米家设备归属挂家庭账号，没有给插件的入口。③**修「恢复原图后家庭/房间筛选整个消失」**：`ConfigChannel.cachedList` 在 loader 返回 null 时回退上一次成功读到的那份（不看 TTL，`writeXxx` 仍会 invalidate），`parseRealHomes` 改为解析到临时结构、一份家庭都没解析出来就保留上一次结果 —— 以前是先 clear 再读，米家那一瞬读不到就把两排 chip 清空 |
| v657 | 2026-12-21 | 修 v656 `MainActivity.mergeRealOrder` 的基底选择：原实现用 `realAll`（本次加载的原始顺序）铺全序，只在「全部家庭」拖一次没问题，但「先在全部拖、再筛到某房间拖」的第二次合并会把第一次的先后按加载时顺序写回 —— 表现为前一次拖拽被悄悄撤销。改为以 `cfg.realOrder` 为基底（只保留 `realAll` 里确实还存在的 did），再把没排过的新 did 按其原始顺序补到末尾，最后把可见集所占槽位依次填成新先后；顺带把 `lastModified` 提醒写进注释 |
| v656 | 2026-12-21 | 行首版式统一 + 真实设备本地排序与重命名：`item_device.xml` 把 `device_icon` 挪到 `drag_handle` 之后（左起 把手/设备图/名称），`item_real_device.xml` 新增同款 `real_drag`（28dp、`drag_handle_glyph`、`drag_handle` 色）；`SimConfig` 增 `List<String> realOrder` 与 `Map<String,String> realNames`（`toJson` 空表不写、`fromJson` 缺键即空，附 `realRank/realName/putRealName`）；`RealDeviceAdapter.load` 用 `Collections.sort` 按 `realRank` 稳定排序（未排过的排在后面且保持米家原序）、`onBindViewHolder` 优先显示别名、新增 `moveRow/dids` 与 `OnDragStart` 回调；`MainActivity` 给 `realList` 挂 `RealReorderCallback`（`ItemTouchHelper` 仅 UP/DOWN、`isLongPressDragEnabled=false`、按住把手 `startDrag`），`clearView` 时用 `mergeRealOrder` 把可见顺序并回全量顺序写 `config.json#realOrder`；真实设备行菜单新增「重命名（只改本模块显示）/ 恢复米家名称」，`showRealRenameDialog` 走 `putRealName` + `UiBackend.save`，弹窗明确说明米家侧不变 |
| v655 | 2026-12-20 | 设备列表行首加设备图 + 行内第二行按筛选自适应：新增 `ui/RowIcon`（`LruCache` 4MB + 2 线程后台解码，tag 核对防串图，取不到时保持 `INVISIBLE` 不跳行），取值顺序 `iconId`（用户换过）→ `model`（`assets/icons` 内置 1602 张）→ `MijiaIcons.iconFor` 云端产品图并交 `ModelIconLoader` 走磁盘缓存；`item_device.xml` 增 `device_icon` 40dp 玻璃砖（`bg_model_icon` + 4dp 内缩 + `fitCenter`），`item_real_device.xml` 的 `real_icon` 改同一套样式并恒显示；`online_badge` 从模拟设备行删除（`RowHolder.bind` 里对应两行代码一并去掉）；`Labels.meta(ctx,d,showHome,showRoom)` 与 `RealDeviceAdapter.setScope(homeFiltered,roomFiltered)` 实现「筛到具体值的那一维不再写进行内」——具体家庭+全部房间只写房间、双具体只剩型号、全部+全部照旧全写、全部家庭+具体房间只写家庭 |
| v654 | 2026-12-20 | 模拟设备列表加「家庭 / 房间」两级筛选（与真实设备面板同交互）：`page_devices.xml` 的 `sim_panel` 增加 `sim_home_scroll`/`sim_home_bar`、`sim_room_scroll`/`sim_room_bar` 两排 `HorizontalScrollView`；`MainActivity.bindSimScopeChips` 从 `cfg.devices`（只算启用设备）去重得家庭与房间，按 `DeviceOrder.Layout.homeRank/roomRank` 排序，`realChip` 复用同一套 32dp 玻璃 chip；`DeviceAdapter.matches` 在搜索词之前先过 `simHomeId`/`simRoomId`，`reloadKey` 带上两个 id 保证切 chip 必重建；只有一个家庭（未归属不计）时家庭行收起、房间只剩一个时房间行收起，当前选中项被删空自动退回「全部」；房间视图的分组顺序与两排 chip 顺序同源，不打架 |
| v653 | 2026-12-20 | 真实设备可编辑（本地显示层）：`SimConfig` 增 `realIcons`/`realCardSizes`（按 did 存，缺键 = 跟随米家）；新增 `hook/RealIconHook` 挂 `com.xiaomi.smarthome.device.Device#getIcon()`/`#getLogo()`（601 反汇编两方法同在该类，原型 `()Ljava/lang/String;`），命中映射就返回 `IconStore.url` 的假 https，交 `IconDrawHook` 落地成本地 content://；`CardSizeHook` 三处读侧（`getCardSize` / `CardScale$Companion` 解析 / 首页 `UIModel` 构造函数）改走 `cardSizeOverride`，真实 did 读 `realCardSizes`；`RealDeviceAdapter` 行加缩略图与点击回调，`MainActivity` 新增真实设备行菜单（更换图标 / 恢复米家原图 / 卡片大小四档）与 `applyRealIcon`；写入口一律 `UiBackend.save` 落 `config.json`，不碰宿主库、不碰云端 |
| v652 | 2026-12-20 | 修「v651 之后真实设备房间多时还是划不动、一划仍然切页」：真因是 v651 把手势声明挂在 `HorizontalScrollView` 的 `OnTouchListener` 上，而 chip 行里每颗 chip 都是带 `OnClickListener` 的 `TextView`，`ACTION_DOWN` 先被子 View 消费，`HorizontalScrollView` 自己的 `onTouch` 不执行 ⇒ `requestDisallowInterceptTouchEvent(true)` 从未发出。改法是把判定挪到拦截层：`TabSwipeLayout` 新增 `blocked` 与 `hitsHorizontalScroller(ViewGroup,x,y)`，`ACTION_DOWN` 时递归遍历可见子树（跳过 GONE 页），落点落在 `canScrollHorizontally(±1)` 的 View 上就整段手势不接管、不跟手、不切页；`MainActivity.freeHorizontalRows` 保留为「按在行内空白处」的兜底并在注释里写明分工 |
| v651 | 2026-12-20 | 修横向 chip 行被整页滑动手势抢走：`TabSwipeLayout.onInterceptTouchEvent` 在横向位移超 slop 时就接管，`HorizontalScrollView` 里的房间 chip 因此划不动、反而切到型号库。新增 `MainActivity.freeHorizontalRows(View)`（递归遍历页面，给每个 `HorizontalScrollView` 挂 `OnTouchListener`：`ACTION_DOWN` 时若 `canScrollHorizontally(±1)` 就 `getParent().requestDisallowInterceptTouchEvent(true)`，内容不溢出则不声明），在 `setContentView` 后对 `shell`、以及 `ensureLibrary`/`ensureVoice` 懒加载的页根各跑一遍 |
| v650 | 2026-12-20 | 型号库维度选择改形态：`showDimensionChooser` 由 `AlertDialog.setItems` 换成锚在 `btn_filter_cycle` 下沿的 `PopupWindow`（新布局 `popup_dimension_menu.xml`，`bg_glass_popup` 底、宽随按钮、行高 40dp、`showAsDropDown(anchor,0,6dp)`），三行只写「品牌 / 类型 / 子类」，当前 `filterDim` 那行 `accent_deep` + BOLD，点行先 `dismiss` 再进 `showBrandPicker`/`pickCategory`/`pickSubcategory`；按钮正文回到 `filter_dimension_label` 全称 + ` · N`，`filterDimName()` 与 `title_pick_dimension`、`dim_item_fmt` 两条文案删除 |
| v649 | 2026-12-20 | 型号库维度丸精简 + 真实设备行去标签：`btn_filter_cycle` 不再写「品牌 / 类型 / 子类」全称，新增 `filterDim`（0/1/2）记住上次选的维度，按钮正文只写该维度名（`dim_brand`/`dim_cat`/`dim_sub`），末尾挂 ` · N`（`filter_dimension_count` 改成 `%1$s · %2$d`），点开仍弹 `title_pick_dimension` 三选一并回写 `filterDim`；`filter_dimension_label` 与 `real_device_tag` 两条文案删除，`item_real_device` 去掉 `real_type` 标签、第二行直接 `real_meta`（型号 · 房间 · 家庭） |
| v648 | 2026-12-20 | 真实设备归属重对齐：`roomsArray` 追加房间 `dids`（来自 `Room.dids`，host 601 字节码确认 `Device` 无 homeId/roomId 字段），`MainActivity.parseRealHomes` 建 `realRoomByDid`/`realHomeOfRoom`，新增 `applyRoomDids` 在渲染前按 did 反查房间再反查家庭补齐（homeId 不认识或为空才覆盖），空态按 `realWithScope` 分「范围内没有设备」与「清单没带归属」（`hint_real_no_scope_data`）两种 |
| v647 | 2026-12-20 | 型号库筛选区并丸：范围三颗（全部/收藏/最近）合成 `btn_scope_cycle`，点击 `(scope+1)%3` 顺序换档，文案固定、当前档 `SpannableString` 上 accent + BOLD 其余 ink（条数移出按钮，避免字宽抖动）；品牌/类型/子类三颗合成 `btn_filter_cycle`，点击先弹 `title_pick_dimension` 三项（每项带该维度当前摘要），选完进 `showBrandPicker`/`pickCategory`/`pickSubcategory`，有筛选时按钮挂 `· N` 并转 accent；两颗各占一半宽并排一行（40dp 玻璃药丸）；`filter_panel` 只剩「数量/同步日期 + 排序」一行，`buildFilterBar` 改为只画这颗维度丸 |
| v646 | 2026-12-20 | 真实设备面板收口：`item_real_device` 换成与 `item_device` 同一套骨架（名称 `text_16` 粗体 + 「真机」标签 `accent_deep` + 型号/房间/家庭 `text_13` 灰字、`minHeight` 64dp、同一玻璃底与内边距）；`DeviceListHook.captureRealDevices` 采集段新增写 `roomId`（v646，原只用于反查 homeId），`RealDeviceAdapter` 随之暴露 homeId/roomId 并由 `MainActivity` 用 `homes.json` 的家庭名/房间名与顺序拼出两排筛选 chip（无房间整行收起、单家庭时家庭行收起）；计数改「N / M 台」；模拟设备顶部 `btn_add`/`btn_open_mijia` 由 44dp 药丸压到 34dp（`minHeight=0`、`text_13`），与 `seg_sim/seg_real` 同高 |
| v645 | 2026-12-20 | 设备列表页两段化：底部首个 tab `tab_devices` 文案「模拟设备」→「设备列表」（`lbl_devices` 同步），`page_devices.xml` 顶部加两段药丸（`seg_sim` / `seg_real`），模拟设备整块收进 `sim_panel`、真实设备另起 `real_panel`（`real_count` + `real_list` + `real_empty`）。真实设备由新类 `ui/RealDeviceAdapter` 读 `ConfigChannel.readRealDevs`（米家进程写的 realdevs.json）渲染只读行 `item_real_device`（昵称 + 「型号 · did · 共享」）；切段时 `MainActivity.setDeviceScope` 只切可见性并重读清单，模拟设备那块的数据、筛选、搜索、批量栏、拖拽一律不动；空表按 `cfg.realDeviceBinding` 分「开关关着去更多开关」与「回米家刷一次」两种指路 |
| v644 | 2026-12-20 | 修「编辑后点重启不生效」：`ProcessRestarter` 旧命令把循环用 `;` 串成一条，`am force-stop` 报错也照样打印结尾哨兵，于是界面报「已重启」而米家进程没死（只有从最近任务划掉重开才生效）。改成逐包 `pm path` 判是否安装 → `am force-stop` → `pidof` 复查 → `pm list users` 枚举后 `am force-stop --user` 再停一遍（分身/工作资料里的实例）→ `kill -9` 兜底 → 再复查，结局按 MISSING/DEAD/ALIVE 汇总：有 ALIVE 直接报「这些应用杀不掉：包名(pid …)」，一个都没停掉则提示确认 LSPosed 作用域；成功文案带上「已停止 N 个应用进程」 |
| v643 | 2026-12-20 | 修 v642「图标不显示」：静态复核 601 全部 12 个 dex，确认宿主画设备图有两道门 ——`_m_j.ni4.o0000oo` 里 `startsWith("http")` 否则 `setImageURI(null)`，`_m_j.w41 / _m_j.jia.onBindViewHolder` 里 `startsWith("https://")` 否则换 `res://` 占位图，v642 交上去的 `content://` 两道门都过不了。改法：`Device.icon` 给 `https://icon.mijia-sim.local/<id>?v=…`（域名不解析）先过门，新增 `IconDrawHook` 挂 Fresco `SimpleDraweeView#setImageURI` 全部重载，命中自家域名就跳过原方法、改调本地 `content://…/icon/<id>`，字节仍由 `ConfigProvider#openFile` 递给米家；挂点选库类名而非混淆的 `_m_j` 助手，一个挂点覆盖首页卡片/自动化选设备页/多设备列表 |
| v642 | 2026-12-20 | 模拟设备支持自定义图标：编辑页「设备图标」默认跟随型号，点开是内置 1602 张产品图（按型号命名、可搜），也可从相册选一张 —— 选中即落到 `files/icons/<id>`，注入层把 `Device.icon` 换成本模块 Provider 的 `content://…/icon/<id>?v=…`，由米家自己的图片加载器取图（Picasso 自带 content:// 处理器，不用挂加载代码）；内置包 PNG→WebP(q88)，16MB 压到 3.2MB |
| v641 | 2026-12-20 | 体检页药丸高度统一到 40dp：「重新体检 / 实时调试 / 导出诊断包」三颗等分按钮、「指定目录 / 默认」两颗行内药丸（并补 8dp 间距）、说明卡底部「打开 HA 映射总览」整行药丸，以及动态生成的「一键迁移选中的转发目标」「清理 N 条失效…」全部 40dp —— 做法是连 `pillButton` 的 44dp 最小高一起改掉，不靠父容器 LP 硬切 |
| v640 | 2026-12-20 | 语音指令表整页药丸高度收口到 40dp：「测试匹配」「编辑默认指令/保存默认指令」「编辑别名/保存别名」以及逐条维护的「改 / 停用·启用 / 删」全部从 44dp 压到 40dp，与「一键补齐缺失口令」同高 |
| v639 | 2026-12-20 | 型号库按钮样式收口：搜索 / 全部·收藏·最近 / 品牌 / 类型 / 子类 / 名称·时间排序统一成 40dp 玻璃药丸 + ink 字，筛了才转主色绿；语音指令表顶部「刷新」「生成语音指令表」恢复左右并排（各半宽、8dp 间距），高度 44→40dp 与「一键补齐缺失口令」一致 |
| v638 | 2026-12-20 | 十项界面回执：删「HA 同步流水」与「立即同步 HA 设备状态」；全页去滚动条；行菜单瘦身到 6 项、长按行进多选；型号库搜索拆两颗药丸；语音页按钮改整行宽、生成只做重新生成；药丸宽度统一；HA 地址展示打码；「恢复上一版配置」去掉括号 |
| v637 | 2026-12-19 | 语音页撤掉「导出 / 导入 / 回退到备份」三颗按钮（与「更多」页重复），顶部只留刷新/生成；「更多 → 导入」与「恢复上一版」各加一层范围选择，语音指令表在这两处都能整表导入/回退 |
| v636 | 2026-12-19 | 编辑页药丸按钮补间距：底部「取消/保存」12dp→16dp；「HA 映射设置」与「再次应用映射到同型号」之间补 10dp（原来上下贴死） |
| v635 | 2026-12-19 | 设备编辑页底部「取消 / 保存」间距 8dp→12dp（3x 屏上 8dp 看不出缝，两个药丸像连成一条） |
| v634 | 2026-12-19 | 卡片大小改成模块内直接设：设备列表长按菜单加「首页卡片大小：大/中/小」；`UIModel$DeviceModel` 构造后按档位改写 `scale` 字段（首页网格吃模型里那份 CardScale）；Bean 注入继续同步 `comFlag` 位 |
| v633 | 2026-12-19 | 诊断包导出弹窗修好（列表项不渲染 → 三个明确按钮、说明压两行）；卡片档位另写进设备 Bean 的 `comFlag` 位，宿主自己的路径也认；体检页新增「首页卡片大小 X 大/Y 小/Z 中」+ 钩子状态，并说明改完要让米家重建首页 |
| v632 | 2026-12-19 | 模拟设备支持大/中/小三档卡片：`getCardSize()` 读 `comFlag` 位、大卡还要过云端 `isTinyMaxScaleAvailable`、写入口打 `/v2/home/card_scale_set`，假 did 三处全断。新增 `CardSizeHook`（读档位/解析 CardScale/拦写入口）+ `SimDevice.cardSize` + 编辑页三档下拉 |
| v631 | 2026-12-18 | 11.10.623 的包拿到了（豌豆荚历史版本页直链，md5 与页面一致）。六处挂点形状全在，但名字一个都对不上：JSON 建卡入口 601 `OooO0OO` / 501 `OoooOoO` / 623 `OoooOOo`，JSON 副标题 601 `(View,JSONObject)` / 501 `o0000Oo0` / 623 `o0000OO0` —— 补两个 623 常量，按名先挂。审计脚本原来只认一种参数顺序，623 上报「一条都没有」，改成「一个挂点多套可接受形状」。另结两个悬案：详情页状态文字读 `prop.online` 与 `Device.isOnline`（两条都已守住，不需要第七个挂点）；`ri7.OoooOo0` / `o0ooOoO` 是 5/7 号缓存取，调用者不在 `specscene` 下 |
| v630 | 2026-12-18 | 501 的 JSON 建卡路径补上：参数顺序与 601 相反（`o0000Oo0(JSONObject, View)` vs `OooOOo(View, JSONObject)`），原来那条形状在 501 不命中，而 501 这一支不走入口直挡；守卫改成按「带 commonInfo 的 JSONObject」找参，501 入口 `OoooOoO` 与副标题各补一条按名挂点；审计脚本核心 ③ 认两种顺序，体检页预测口径对齐产品（核心 2/2，JSON 单列） |
| v629 | 2026-12-18 | 601 上 `ControlDataUtils` 被 R8 整体改名，「控制中心在线表」这层从来没挂上过（一直靠 `DeviceApi.getDeviceOnline` 兜）；原来它只留一条「类尚未加载，已交侦察兵」的 SKIP（601 上永不兑现），改成挂前先探类、不在就显式 SKIP 写原因；顺带扫全仓 143 处非可选挂点，约 20 处引用的类只在一版存在 |
| v628 | 2026-12-18 | 离线防线抗签名漂移：六个挂点从 `strictOf` 改 `looseOf`（返回类型必须一致、允许插参数最多 2 个），抽 `logic/ShapeLoose` + 第 17 组 14 条单测；体检页标出「其中 N 处靠宽松形状兜底」；同时勘误 v627 —— 融合面板 JSON 建卡是 `d:` 前缀设备的常规路径（`createView` 分流），不是「配置变化才走」 |
| v627 | 2026-12-18 | 补上第三条副标题路径：融合面板 JSON 渲染（`createCardRootFromJson → OooO0OO → OooOOo(View,JSONObject)`），判离线看 JSON 的 `commonInfo.isOnline`，不经 `updateSubTitle` 也不经纯函数；JSON 建卡入口记栈标记 + 副标题刷写按成 true；审计脚本加第三项核对 |
| v626 | 2026-12-18 | 离线防线判定修正：核心② 从「只认建卡+改参」改成「入口直挡 或 建卡+改参」，501 不再误报核心 1/2；副标题纯函数加 501 两个内部类候选；新增 `tools/mijia_offline_audit.py` 离线审计脚本 |
| v625 | 2026-12-18 | 勘误 v618：`OooO0o0` 并不嵌套调自己（`createCardRoot$default` 只调它、不调 `OooO0o`），单值标记不会丢；栈式保留等价更稳；核实核心防线四个方法调用次数全 > 0 |
| v624 | 2026-12-18 | `mijia_callgraph.py count` 零调用时给方向（漏包名 / 方法名错 / 类不存在三种提示）；补证 501 上 `_m_j.y4f` 整类是死的 |
| v623 | 2026-12-18 | 体检页离线防线分核心/加强两层，核心在即算修好；核实核心层两个挂点认形状、参数类型跨包未混淆，抗改名 |
| v622 | 2026-12-18 | 体检页离线防线汇总（4/4 / 缺哪几道）；查清磁贴在线态读 `Device.isOnline` 而非 `prop.online`，无需接管 |
| v621 | 2026-12-18 | 属性仓库类名跨版本不稳定（501 `SmartHomePropManager` / 601 `_m_j.y4f`），改成候选逐个试 + 从保留的内部类构造参数动态推；抽 `logic/PropStoreLocator` + 6 条单测（50 条） |
| v620 | 2026-12-18 | 补挂 `_m_j.y4f#OooO(Device,key)`（与 `OooOO0` 同构，4 处调用），在线属性的两个读取入口都接管 |
| v619 | 2026-12-18 | 在属性读取总闸 `_m_j.y4f#OooOO0` 对「启用且在线的模拟设备 + `prop.online`」直接回答 `TRUE`，从根上断掉离线副标题；抽 `logic/PropOnlineFill` + 7 条单测（44 条） |
| v618 | 2026-12-18 | 601 卡片的建卡标记改栈式，修嵌套时内层出栈吃掉外层标记、副标题又写「设备离线」；抽 `logic/BuildMarkStack` + 6 条单测（37 条） |
| v617 | 2026-12-18 | 形状兜底改成「按名挂到就不扫」，消掉体检页的「命中 N 个但都已经挂过」SKIP；行为不变 |
| v616 | 2026-12-18 | 抽 `logic/DeviceIds.stripDidPrefix` 并补 7 条用例（24→31）；601 卡片入口 `OooO0o0` 补空名字形状兜底；`_m_j.np3` 保持按名挂 |
| v615 | 2026-12-18 | 601 卡片第二条副标题路径 `OooO0o0(DeviceInfo,IZZ)View` 接住（入口 ThreadLocal + `_m_j.np3.OooO00o` 改 `args[4]`）；修 `DeviceInfo.getId()` 的 `d:` 前缀，v609 兜底此前对无 `Device` 入参的入口一直空转 |
| v614 | 2026-12-18 | 勘误：501 融合面板 `o0000OOo` 实有 3 处调用（`createCardRoot` × 2 + `o000000o` × 1），与 601 同构，v607 挂点本就生效；v611 的「501 零调用」源于单 dex dump 被截断（36MB），非代码问题 |
| v613 | 2026-12-18 | 挂点自检：新增 `tools/mijia_callgraph.py`（dump 全部 dex 统计 invoke 目标，601 建库 14.8s / 30.7 万条）；175 处挂点中 43 处有直接调用、27 处零调用经核查全为间接调用（Activity 生命周期 / 定时回调 / RN JS bridge / 接口回调 / 协程续体），无死挂；`batchCheckTCA$1` 经父类 `BaseContinuationImpl.resumeWith` 分派，v603 挂点有效 |
| v612 | 2026-12-18 | 勘误：`v6.Oooo(String)Z` 是 `model.split(".")[1] == "car"`（判车类），不是在线判定；该串判定属蓝牙卡片专用分支，非蓝牙设备第一条件即判离线 |
| v611 | 2026-12-18 | 补齐调用链证据：601 的 `OooOOo0` 有 4 处调用点（含 `createCardRoot`），确认 hook 会被跑到；501 的 `o0000OOo` 零调用，501 上生效的是卡片侧 `o00000oO` |
| v610 | 2026-12-18 | 副标题挂载四条统一 optional（缺失记 SKIP 不记 FAIL）；查清 601 卡片 host 的 `computeSubtitleOutcome` 为零调用死代码，该变体本就没有副标题刷新 |
| v609 | 2026-12-18 | 副标题跳过逻辑取 did 改为两路兜底：优先 `Device` 上的 `did` 字段（失败退 `getDid()`），取不到再用 `DeviceInfo.getId()`；两路都空则放行，避免 `id` 语义变化时静默失效 |
| v608 | 2026-12-18 | 挂点改为形状兜底。按名字挂完再补「空名字 + 形状」一遍（`resolve()` 在名字全不中时按形状扫全类），把「换一版混淆名就全落空」的问题从根上堵住；返回类型收紧为 `void`，601 缺失的那个形状记 SKIP 不记 FAIL |
| v607 | 2026-12-18 | 离线修复覆盖 501。v606 只挂了 601 的 `OooOOo0`，501 上同一入口叫 `o0000OOo(DeviceInfo, Device, View)`、控制中心卡片叫 `o00000oO(DeviceInfo, View)`，现在三个名字两种形状一起挂；并确认 501 的副标题纯函数在 host 内部类、601 在独立 `_m_j/s1a`，两者签名一致但都不带 did |
| v606 | 2026-12-18 | 展开卡片误报离线。副标题 `updateSubTitle` 依赖 `DeviceInfo` 里的云端 `mijiaParams` 短路，模拟设备没有这份数据，于是 `pid != 6`（蓝牙）把非蓝牙模拟设备判成离线；改为对在线模拟设备跳过副标题刷新，挂点用形状严格匹配避开 `OooOOo0` 在别处的同名不同义方法 |
| v605 | 2026-12-18 | 601 兼容收尾，重点是「能碰的接上、碰不了的说清」。补挂三处：仓库三段回落里的 `OooOoo`（`device.module.OooO.OooO0o0` → `OooO.OooO` → `BleManager`）与它的别名 `Ooooo00` 放行，解「选进去了但回看场景卡片显示设备缺失」；能力列表的过期判定挪到 `scene.dao.OooO#OooO`、ViewModel 补型号挪到 `o00oO0o#OooOO0O`（601 把 `SpecSceneConfigRepository`/`LocalDataResource`/`TcaDetailSelectViewModel` 三个类名全改了，原挂点全空）。三条结论写进体检文案：场景执行走 `scene.api` 云端接口、模拟设备云端不存在所以点执行不下发；编辑延时页按 `did` 查 `Tplv2Provider.OooOO0`（唯一写入点是 `EntranceDisplayDataSource$updateData$1` 解析云端 JSON）所以补写必然被筛掉；自己造能力条目得逆出 `_m_j.t14` + 14 参 `wzf` 一整套 UI 数据模型，造错会崩，风险不对等不挂。另核对三件事：501 的选设备出口/仓库三路/VM 字段都在（`M_COLLECT` 写 `OooOOO` 但 501 只有 `OooOOo0`，靠兜底正则命中）、放行表跨版本回归（501 无 `OooOoo`/`Ooooo00`，空转）、`pcf` 四字段顺序用宿主的构造点实证 |
| v604 | 2026-12-18 | **找到 601 选设备页看不到模拟设备的直接原因**，比 v603 的房间分组挂点更上一层。线索来自 601 的 `Oooo000#getAllData` 字节码里的两条日志串：`findDeviceById null: did=` 与 `batchCheckTCA filtered(no TCA capability): `。顺着 `getAllData` 的取数看，它拿 `ri7` 接口的两种按 did 查询交替使用 —— `getDeviceByDid`（未分配那组）与 `o00Oo0`（按房间那组）；而 `ri7` 的实现类 `com.xiaomi.smarthome.device.impl.OooO0O0`（= `DeviceManagerImpl`）正是模块唯一挂设备仓库的地方。问题出在 `DeviceListHook#isAuxTableLookup` 这条收窄规则：它对 `DeviceManagerImpl` 一直是「只注字面名 `getDeviceByDid`，别的全跳过」（这条规则当初是为了避免把假设备塞进隐藏成员表、被场景页当「组内隐藏成员」丢掉），于是 `o00Oo0` 从未被挂 —— 模拟 did 在这半边查出来是 null，设备在「`Room.getDids()` 里有 did、按 did 解析 Device 失败」这一步被丢掉。这个类的 `(String)->Device` 方法一共有 7 个（`o00Oo0` / `o0ooOoO` / `OooO0o0` / `Ooooo00` / `OoooOo0` / `OooOoo`），全放行风险太大，所以只按证据放 `o00Oo0`：601 dex 全量数了它的 10 个调用点 —— `zef`（扬声器组取名）×2、`specscene.manager.Oooo000` ×2、`specscene.device.EditDurationDeviceList`、`_m_j.hia`、`_m_j.ifg`、配网页 `InitNameBaseActivity` / `InitDeviceMoreSettingActivity` / `InitLightGroupControlActivity`，**没有一处是隐藏成员语义**。判定抽到 `core/DeviceLookupNames`（`Collections.unmodifiableSet`，只读），`DeviceListHook#isAuxTableLookup` 改为调它；注入本身仍是窄口的（`BY_DID` 只在 did 落在保留段时才 `setResult`，真实 did 走原逻辑）。v603 的房间分组补写保留为兜底：源头认识模拟设备后它通常按 did 去重后什么也不做，宿主万一又改了取数形状，第 2 层还能兜住。顺带把这道过滤之前的闸门复核清楚：`OooOOOO#OooO0o0` 就是 `batchCheckTCA` 本体（它自己的日志串 `batchCheckTCA: total=` / `, expired=` / `, mode=` / `TCAFlow` 能对上），返回 Set，调用方在遍历 `Room.getDids()` 时按 `Set.contains` 筛；而模块挂的 `SpecSceneConfigRepository$batchCheckTCA$1#invokeSuspend` 只是它的转发层（字节码两句：`invoke-virtual OooO0o0` + `return-object`），外层类 class_def 在 601 已不存在、内层类名却原样保留，所以闸门照样挂得上。于是三层防线各管一段、顺序也定下来了：① TCA 闸门放行（v589）→ ② 按 did 解析出 Device（v604 补 `o00Oo0`）→ ③ 房间分组补写兜底（v603），排查就按日志 `TCA 过滤放行 N 个模拟 did` / `findDeviceById null: did=` / `选设备名单补 N 台模拟设备（601 房间分组）` 的顺序看。单测 457 → 461 例 |
| v603 | 2026-12-18 | **推翻 v597–v602 的「601 场景编辑结构性无解」**。前几版把 601 判成无解，根子在用混淆名去查类（`specscene.manager.OooOOOO` 之类）都查不到，于是推成「被 R8 合并掉了」。实际上 601 的 `com/xiaomi/smarthome/specscene` 包还有 3,706 行方法，只是**外层类被混淆、内层 `$xxx$1` 常保留原名** —— 用未混淆的内层类名反推宿主混淆名（`$1` 的 `<init>` 第一个参数类型），`SpecSceneConfigRepository` → `OooOOOO`、`SpecSceneDeviceListViewModel` → `Oooo000`，两条就都对上了。逐字节码看完 `getAllData` 后，真实情况是：601 把选设备页的数据出口从同步的 `OooOOO(): List<DeviceInfo>` 改成了挂起函数 + `MutableSharedFlow`，**同步返回列表那个点没了**（这正是模块第一挂点静默 FAIL 的原因），但**每个房间分组仍在原构造点拼出来** —— `(roomId, roomName, List<DeviceInfo>, isDefault)` 四字段的 `_m_j.fff`，元素是 `(did, model, name, icon)` 四 String 的 `_m_j.pcf`，与 501/623 的 `OooO00o(did, model, name, icon)` 同构，且第一个字段名仍是 `OooO00o`，读 did 的老代码不用改。据此新增 601 挂点：`XposedHelpers.findAndHookConstructor(_m_j.fff, String, String, List, boolean)`，在 `beforeHookedMethod` 里把该房间缺的模拟设备补进列表，与 623 的返回值补写共用新的 `injectSimItems`。防护：列表元素必须是 `_m_j.pcf` 才动手（短混淆名可能被别的页面共用，宁可不动）、按 did 去重、列表不可写（`Arrays.asList` 之类）时逐条 try 后放弃、全程 `Log.v`。配套把体检页从「接不上」改成「实验性接管（未真机验证）」，文案点明挂了哪一段、怎么反馈、以及没生效时先改走 HA 自动化或语音指令表；`MijiaCompat` 新增 `sceneEditorExperimental`（601 及以后为 true）。**这一版无真机验证**，601 上仍需进米家 → 自动化 → 新建 → 选设备实测。单测 455 → 457 例 |
| v602 | 2026-12-18 | 两件事，都是把 v600 那条经验往回收一遍。① **体检提示补上「怎么办」**：601 上「场景编辑接不上」只说限制不说去处，用户看完还是不知道能怎么绕 —— 文案里补一句「改在 HA 侧建自动化（模拟设备已经映射成 HA 实体），或走模块里的语音指令表」，并补一例单测钉住这两条替代路径。② **把 `isPlainInstance` 抽成共用判定并用到回调挑选上**：`SubscribeEntryPicker` 原来内联判「非静态」，抽成 `isPlainInstance`（非静态 + 非合成）后 `SceneCreateLocalHook#findSuccessMethod` 也跟着用 —— 它按名字 `onSuccess` + 单参挑回调方法，若回调类里带一个同名的静态重载，反射调用时接收者被忽略、调用照样成功，结果回调就打到了静态方法上；合成桥方法同理（参数被擦成 `Object`，会在「可赋值」兜底里顶掉真正那个）。顺带把两版 dex 索引重建（`/tmp` 被清）复核了一遍 v600 的判定在两版上的实际结果：601 的 `_m_j.ir4` 只有 `OooO0O0(Ljava/util/Map;)V` 一个候选且是实例方法，501 的 `com.xiaomi.smarthome.devicesubscribe.DevicePropSubscriber` 是 `static OooO0o(Map)` / `static OooO0o0(Map)` / 实例 `OooO0Oo(Map)`，两个静态被正确排掉、挑中实例那个；`mPropSubscriber` 字段名字符串在 601 的 `classes10.dex` 与 501 的 `classes16.dex` 里都存在，`getObjectField` 按名取不会落空。另外把仓库里所有「扫描 `getDeclaredMethods` 后反射调用」的点过了一遍：`HomeScope#getDidMethod` 只取零参 `getDid`，误挑静态只会抛参数不匹配、被 catch 成 null，属于安全失败；其余点都是按名字交给 `XposedBridge` 挂 hook，不存在挑选问题。单测 450 → 455 例 |
| v601 | 2026-12-18 | 把前面几版叠到上游新主线，并修掉「更新日志」的空白条目。上游在 11:11 ~ 11:14 往 main 推了 `6ec325d7`（v599：去掉更多页内重复的「更多」标题）与 `6d808590`（v600：修 HA 连接设置 / 更多开关弹窗偶发掉帧），版本号把 v599 / v600 占了；这两次提交只碰 UI 层（`DeviceHistoryDialog`、`GlobalSwitches`、`HaSettingsSheet`、`Ui`、`bg_pill_pressed.xml`、`page_more.xml`、`version.properties`），与我这边的内核改动没有文件交集，所以做法是以 `upstream/main` 为新基线、把我的文件整体叠上去，版本顺延到 v601。顺带发现并修掉一个长期存在的显示问题：`AboutSheet` 的更新日志只读 `label` 与 `items` 两个字段，而 `changelog.json` 里混用了三套写法（`label/items` 26 条、`version/versionName/date/changes` 十多条、`notes` 2 条），落在这两套之外的历史条目在界面上就是**空行** —— 版本号那行是空的、下面也没有条目。改法是加一层 `core/ChangelogFormat` 做字段兼容（标题按 `label` → `versionName` → `version` 回退，正文按 `items` → `changes` → `notes` 回退，空数组也继续往下找），`AboutSheet` 只负责排版；这样五十多条历史数据不用改写就能正常显示，新条目也只要写一套。补 `ChangelogFormatTest` 6 例：三种标题来源、空串不被当成有效标题、三种正文来源、空数组回落、全都没有时返回空表、数组里的空串跳过。单测 444 → 450 例 |
| v600 | 2026-12-18 | 接着 v599 往下核，两件事。① **确认 v599 的补偿对 501 也成立**：反编译 501 的 `SpecStateUpdater#updateState(Map,JL_m_j/z51;)V`（`classes16.dex`），流程与 601 一致 —— `new HashSet()` 空集 + `new HashSet(v)` 复制、`SmartHomeDeviceManager.OooOo0(did)` 拿 Device、`L_m_j/wqr;.OooOo00(String)String` 算遥控 key、`TextUtils.isEmpty` 非空才 `Collection.add`、最后 `DevicePropSubscriber.OooO0Oo(Map)`。`_m_j.wqr` 就是 `SpecUtils`，里面两个版本的方法都在（`getRemoteControlPropKey` 与带 rawData 兜底和 IO 线程判断的 `getRemoteControlPropKey2`），说明这不是 601 新加的花样、而是长期存在的一步。（顺带修一个自己的误判：第一遍 grep 用的是 `L_m_j/wqr;->`，而 dexdump 输出里类与方法之间是点号，假阴性。）② **修 501 上的真实隐患**：`DevicePropSubscriber` 有 `static OooO0o(Map)` / `static OooO0o0(Map)` / 实例 `OooO0Oo(Map)` 三个「单 Map + void」方法，我们按「单 Map 参数 + void」反射挑选、根本没排静态 —— 而反射调静态方法时实例参数被忽略、照样走通，一旦挑中静态那个，did→props 登记表就写进了与订阅无关的静态容器：不抛异常、日志干净，只是状态再也不透传，属于最难查的一类。改法是把挑选抽成 `core/SubscribeEntryPicker`（纯类、可 JVM 单测）：单参数 + 参数是 `Map` + 返回 `void` + **非静态**，参数精确写成 `Map` 的优先于 `HashMap`；`SpecCardReadStub` 只剩「沿继承链收集方法表 → 交给它挑 → invoke」，并且当只找到静态入口时单独写一条日志说明「已跳过」，不再和「没找到入口」混在一起。补 `SubscribeEntryPickerTest` 7 例：501 形状（两静态 + 一实例）选中实例、601 形状（唯一实例）命中、精确 Map 优先于 HashMap、形状不符全不算、只有静态时返回空并单独计数、空表与 null 不炸、父类声明的入口也能选中。单测 437 → 444 例 |
| v599 | 2026-12-18 | 补上米家会给每台设备**追加**的那条订阅。起因是给 v595 遗留的「`restoreSubscribe` payload 类型是推定」做验证，反编译 601 的 `SpecStateUpdater#updateState(Map,JL_m_j/b80;)V` 后发现 `nff.OooO0o(device.specUrn)` 的返回值根本不是 urn —— 它去 `o0O0O00.OooO0o0(urn)` 拿 `SpecDevice`，遍历服务找 `getTypeName()` 为 `recommended-standard` 的那一个，再在其属性里找 `getTypeName()` 为 `remote-controllable` 的，返回 `"prop." + service.getIid() + "." + property.getIid()`；找不到返回空串。异常分支打印的 `getRemoteControlPropKey specInstance is null` 就是它的真名。所以米家给每台设备补的是**遥控属性 key**（形如 `prop.2.1`），不是 specUrn，v589 那条注释把方向写反了 —— 我们把它当「非属性 key 的噪音」剔掉，等于米家原本会补的一条订阅被我们吞了，远程控制的状态回执可能缺一条。改法：`MiotSpec` 新增 `remoteControlPropKey()`（用现成的 `typeSegment` 取 urn 第四段比对 `recommended-standard` / `remote-controllable`，按 `iid` 拼 key），`SpecCardReadStub` 在接管时对每个 did 把 value 复制成 `HashSet` 再并进这条 key，`restoreSubscribe` 收到的就是`Map<String, Collection<String>>` 且形态与米家一致。顺带确认 value 的元素始终是字符串、不是 `SpecParam` 对象（v595 的担心可以放下）。补 `MiotSpecTest` 三例：命中返回 `prop.3.2`、四种不命中（属性短名是 `remote-control` 而非 `remote-controllable`、服务名不对、无 type、空 spec）返回空串、产出的 key 能被 `SpecKey.isProp/siid/piid` 认对。单测 434 → 437 例 |
| v598 | 2026-12-18 | 把「会刷红体检的假失败」清掉。起因是给 v597 的版本提示做交叉验证：把 `HookSniper` 的 FAIL 语义读清后发现 `mount` 在「类存在、名字不在、但有形状兜底」时会记 **FAIL**（不是 SKIP），而 `SpecCardReadStub` 那条读路线让我怀疑 501 上会假红 —— 查完发现 501 的 `SpecStateUpdater` 也有 `updateState`，那处没问题。但顺着把两个版本的 dex 索引都建起来（501 861,892 行 / 601 546,100 行，84 dex / 12 dex），对所有 `hook` 调用做了一次「锚定类真实方法表」对账，揪出三处真会记 FAIL 的：① `SceneCreateLocalHook` 的 `_m_j.x0p` —— 501 上它是长按监听器（只有 `<init>(j1p,int)` 与 `onLongClick(View)`），601 上整个类不存在；场景保存实际走 `SceneOperationManager` 那条路，功能一直是好的，只是体检白红一条。② `SceneTcaDataHook` 的 `specscene.manager.OooOo00` —— 501 是 lambda（`invoke()`），601 是 Flow 收集器（`emit()`），两版都不是仓库，精确名 `OooOO0` 扫不到。③ `BleGatewayStub` 的 `PluginHostApiImpl#setCurrentDid` —— 两版方法表里都没有，只在插件进程的宿主实现里有。三处全部改成 `hookOptional`，正是 `docs/HOOKS.md` 附三早就写下的原则（跨版本被 R8 挪走的锚点挂不上属正常，只记 SKIP）。顺带反编译了 601 的 `standard.OooO0o`：`OooO0o` 与 `OooO0oO` 两个 `(String,String)boolean` **都是白名单判定**（前者异常分支打印 `get isWhiteListContained err: `，走 `anf` 取 category 再拼 `model_list`；后者少一步 category 映射），所以白名单那条挂两个不是误挂，v594 只定性了其中一个，这次补齐。单测 434 例 0 失败、lint 0 errors / 74 warnings 均不变 |
| v597 | 2026-12-18 | 把「601 起场景编辑接不上」从排查结论落成用户能看见的提示。新增 `core/MijiaCompat`，按米家 `versionName` 判定场景/自动化编辑能否接管，阈值取 `11.11.600`：`11.11.501` 实测可用，`11.11.601` 起场景系的类被大幅合并、取数入口整体迁到 Flow + suspend，模块没有可靠的同步注入点。体检页据此多一项 —— 601 及以上显示黄色「场景编辑：当前米家版本接不上」，并在正文里写明设备控制（首页卡片、详情页、融合面板、房间视图）不受影响，免得用户以为整个模块坏了；501 及更早显示绿色「米家版本适配」。版本串认不出（没装米家、格式异常）时不显示这一项、按可用处理，不拿猜出来的结论吓人。补 `MijiaCompatTest` 5 例覆盖两个方向：该拦的 601/700/11.12/12.0 全拦，不该误伤的 501/599/11.10/10.99 全放，带括号后缀能认，认不出按可用。单测 429 → 434 例 |
| v596 | 2026-12-18 | 修 CI 红。`TimeFmtTest` 里三例 `parseIso` 用例（解析带毫秒与时区的 HA 时间 / HA 微秒截到毫秒 / Z 结尾与非时区）在 GitHub runner 上失败，本地始终是绿的。根因是**测试自身依赖运行机器的时区**：`at(...)` 用 `Calendar.getInstance()` 拼期望值，而 `parseIso` 对带时区的 ISO 串只认字面时区、对不带时区的串才用 JVM 默认时区。本地 UTC+8 时两者互相抵消，UTC 的 runner 上就打架 —— `parseIso("...T13:42:18.123+08:00")` 解出绝对时刻（UTC 05:42:18），`at(2026,12,5,13,42,18)` 在 UTC 上给的却是 UTC 13:42:18。改法是把整个测试类的默认时区钉死：`@BeforeClass` 设 Asia/Shanghai、`@AfterClass` 还原，这样格式化、`at()`、`parseIso` 三边用的是同一个时区，任何机器结果一致。生产代码 `parseIso` 一行没动 —— 它的语义本来就是对的。另外顺带确认了全量单测在 UTC 下也是 429 例 0 失败，没有别的时区依赖 |
| v595 | 2026-12-18 | 两件事。① **订阅登记入口的唯一性**：`restoreSubscribe` 原来按「单 Map 参数、返回 void」挨个试、第一个能调就返回，而目标对象上可能同时存在不止一个这种形状（父类再声明一个、或参数分别写成 `Map` 与 `HashMap`），乱挑一个的后果是把 did→props 登记表写进无关容器，状态彻底不透传且极难查。改成先按「参数类型精确是 `Map`」收窄，收窄后仍不唯一就按声明顺序取第一个并把候选数量、选中方法名记进日志，方便对照真机日志再改。② **`_m_j` 锚点补查**：v594 那轮扫描跳过了所有 `_m_j.*` 混淆锚点，这次补齐 17 个 —— 13 个的类在 601 已不存在（走 skip，无风险），剩下 4 个「类名还在」的全是 R8 重名巧合（`_m_j.dxe` 只剩 `(View)V`、`_m_j.awe` 是 Jackson、`_m_j.aag` 只有 `invoke(Object)Object`、`_m_j.osf` 只有 `<clinit>`），形状都对不上，全部静默失效但不会误挂。顺带把场景仓库 `OooOOOO` 与 `o00oO0o` 的方法表扫完，确认 601 的取数出口全是 suspend，唯一同步的 `OooOo0o(Home,Set)` 是 did 分类统计、`OooOO0o(List,je6)` 是已有列表的分组映射 —— 都不构成注入点，结论连同 `SceneTcaSeedHook` 的 `OooOoo0` 缺失一起写进 `docs/HOOKS.md` 附三 |
| v594 | 2026-12-18 | 修 v591 在 601 分支引入的误挂。背景：v591 给 `StdPluginRouteHook` 加 601 第二条路时，候选出口沿用了老版本的 `M_CANDIDATES="OooO0oO"`，而 601 里 `standard.OooO0o` 恰好有一个同名方法 `OooO0oO(String,String):Z` —— 它就是白名单判定本身。`HookSniper.resolve` 在「名字命中但形状全不符」时默认按名兜底，于是候选钩子被挂到了白名单方法上：`CANDIDATES.after` 看到 `args[0]` 是型号、`args[1]` 是类目，形状凑巧能过前置判断，一旦 `resolveStdModel` 命中就 `setResult(ArrayList)` 把 `boolean` 返回值整个覆盖掉，米家侧转 Boolean 直接炸。修法：601 分支改用自己的真名 `M_CANDIDATES_601="OooO0OO"`（601 实测 `(String,String):ArrayList`）+ `Shape.strictOf`，名字再丢时仍由 `NAME_RE` 的方法名模式扫描兜底。另外把跨全部 hook 的静态误挂扫描跑通并逐条比对：75 个挂点、55 个锚定类在 601 存在，其余同名点要么形状逐项吻合、要么属于「重载里有一支匹配」的正常情况，只有这一处是真不符 |
| v593 | 2026-12-18 | 给挂点加「严格形状」。背景：601 的 R8 合并把很多同名但形状完全无关的方法塞进同一个类，而 `HookSniper` 原来的兜底是「名字在、形状全变 → 按名全挂，由回调自己分派」（为的是米家加个参数还能挂上）。v592 的 `OooO00o(o00Ooo)V` 就是被这条兜底挂错的。新增 `Shape.strictOf(...)`：严格模式下遇到形状全变直接报问题、不挂；`Shape.of` 行为不变，按点位逐个迁移。首批把 `SceneConfigHook` 的两处改严格 —— 601 里 `OooOOO0` 已变成 `(Context,boolean,ArrayList×4,Pair,kef,boolean)V` 的模板批量入口，宽松兜底会挂上去拿到完全无关的参数。另把 601 的适配现状整理成表写进 `docs/HOOKS.md`（附二）：设备控制主路径六项全部可用；挂空的是场景/自动化编辑相关的七个点位（`_m_j.dxe` 已变成 RecyclerView ViewHolder、`SceneListViewModel` 等整身改成 Flow），并注明这类点位必须靠真机日志定位 |
| v592 | 2026-12-18 | 更正 v591 的一个判断，并修掉由此暴露的真 bug。① 601 上「全屋设备列表」并非无处可挂：`homeroom.o00Ooo#OooO0Oo(String):List` 还在，是它内部 `HashMap<String,List>` 按 homeId 取家庭设备缓存，被分享页 / 消息中心调用 —— 虽不是原频次表，但仍是本模块唯一还能拿到的「一整个家庭的设备列表」出口，注入进去至少让这些页面看得到模拟设备。② 同一个 `o00Ooo` 上还有同名的静态方法 `OooO00o(o00Ooo)V`：`hookStore` 原来只按名字挑出口，601 上会选中它、把假设备塞进一个 void 方法（`setResult` 到 void 上是无意义的写）。出口识别改为「名字 + 形状」双重校验（`hasExport`：必须真有 `name(String)->List/ArrayList`），中段选择与 `resolveStore` 的四个候选判断一起换掉，顺带删掉旧的 `hasMethod`。③ 顺带查到 `CommonRoomRepository` 的合并后宿主是 `feature.vm.repository.OooO0o`，但那类整身都是 suspend 方法、没有同步设备列表出口，不再作为候选。另：`_m_j.tv6` 在 601 还在，但已变成一个 lambda（只有 `invoke()`），不是仓库 |
| v591 | 2026-12-18 | 继续补 601 上的挂空点。① `StdPluginRouteHook`：601 把 `StdPluginConfig` 整个类合并进 `framework.plugin.standard.OooO0o`（同包只剩 `StdPluginConfig$1` 这个匿名 `CoreAsyncTask` 残留，`<init>(String)` 是 static、没有 outer 字段，反推不出宿主），方法名全部重排但形状对得上 —— 候选 `(String,String)->ArrayList`、型号 `(String,String)->String`、白名单两个 `(String,String)->boolean`，改按形状 + 名字模式 `[oO0]{6,9}` 再挂一遍，老类保留；② `HomeRoomDeviceHook`：601 的 `HomeManager` 变成 `homeroom.OooOo00`（`OooO0O0(String):Home`、`OooO0Oo():Home`、`o0000oo()` 单例与原 API 一一对应），房间设备出口变成 `o0000O0O(Room, mq3):List` 多一个参数，扫描放宽到 1–2 个参数、首个参数是 Room，两个宿主类都试。③ 顺带否掉一个错误假设：`OooOo00#o0000O(String):ArrayList` 看着像频次出口，反编译后确认它只是从 `_m_j.p07` 的 homeId→Room 表里取房间 id，不是设备列表 —— `FreqDeviceHook` 在 601 仍无可信落点，保持跳过 |
| v590 | 2026-12-18 | 修 v589 读接管的两处硬伤。① `updateState` 的 value 集合里米家自己会塞一条 specUrn，v589 把它当解析失败整批放行，新挂点实际一次都没生效 —— 改为只认三段式 `prop.<siid>.<piid>`，其余跳过；解析抽成 `core/SpecKey` 并补 5 条单测。② 用 `setResult(null)` 跳过原方法时连带丢了 `mPropSubscriber.OooO0O0(map)`（did→props 登记表，`onStateChanged/onTimeChanged` 靠它过滤），改为按字段名反射补回。 |
| v589 | 2026-12-18 | 适配米家 **11.11.601**（R8 激进合并）：外层 `DeviceCardApi` 连类型描述符都被消掉（12 个 dex 里字符串出现 0 次），v588 的读接管 `DeviceCardApi.OooOO0o` 在 601 上直接挂空，详情页数值退回云端。新增第二条读路线，锚到未混淆的 `SpecStateUpdater#updateState(Map<did, Collection<"prop.siid.piid">>, long, cb)` —— 601 的读请求最终都由这里汇总发出，类名与方法名跨版本都未混淆。两条路线并存（谁先到谁接），都找不到按 skip 上报；回调按 `ArrayList<SpecParam>` 回填（`createParam` + `DeviceStateStore` + `setValue/setResultCode(0)/setTimestamp`），假 did 的云端请求不再发出；整批校验与「取不到值不编造」口径不变。另确认 601 的设备管理器合并到 `device.impl.OooO0O0`（含 `getDeviceByDid` 与集合 getter），现有 `KNOWN_MANAGERS` 第 4 位即可命中，无需改动 |
| v588 | 2026-12-16 | 融合面板 / 首页 spec 卡的控制接进本地状态机：新增 `SpecCardWriteStub`，hook `DeviceCardApi$SpecPropertyApi#setDeviceSpecProp` 与 `$SpecActionApi#setDeviceSpecAction`（融合卡自己拼 `/miotspec/prop/set`、`/miotspec/action`，假 did 在云端不存在，所以此前点了不动）。整批都是启用中的模拟设备才接管，逐条落 `DeviceStateStore`（连带 HA 下发与夺舍转发），`setResultCode(0)` 后回 `onSuccess`，原云端请求不再发出；有一条不是模拟设备就整批放行 |
| v587 | 2026-12-16 | 修「展开卡片就显示设备离线」：`MiJiaControlViewHostService` 拿到单台设备在线结果后直接 `Device#toggleOnline(is_online!=0)`，云端不认假 did 于是被翻成离线 —— 新增 toggleOnline 守卫（模拟设备按模块在线开关保持），并把云端在线表合并改成「就地纠正」已存在的 did 而不是只追加 |
| v586 | 2026-12-16 | 融合设备中心在线态改从上游接管：hook `DeviceApi#getDeviceOnline` 并把回调 onSuccess 里的响应 list 补上假 did（is_online 跟模块在线开关），控制中心/桌面卡片/米家控制中心页共用这一份响应；v585 的 ControlDataUtils 下游补表保留兜底 |
| v585 | 2026-12-16 | 融合设备中心（系统控制中心）在线态修正：新增 ControlCenterStateHook，在米家 :widgetControl 进程给开启中的模拟设备补 is_online 表与名字表（在线 1/离线 0），并在 MijiaStateRequest#call 上留诊断打点 |
| v584 | 2026-12-16 | 体检页「打开 HA 映射总览」改为整行宽长按钮（点击热区从标签宽扩到整行），上下补留白、高度沿用 44dp |
| v583 | 2026-12-16 | 体检页说明卡恢复 14dp 横向内边距（不再贴边/顶圆角）、去掉多余底部外边距、did 漂移空状态并入检查卡不再单独成卡 |
| v582 | 2026-12-16 | 滑条松手才提交（拖动期间零写入）、批量重置/删除合并为一次状态读写、克隆/新建/开关/置顶/映射复制改后台落盘、状态键解析复用缓存、详情页心跳收起时降频 |
| v581 | 2026-12-16 | 卡片属性同步加版本闸（未写过就不扫表）、详情页停留期跟随状态机 2 秒自更新、编辑页保存移出主线程、属性键解析缓存、HA 五处 GET 请求收敛并统一还池 |
| v580 | 2026-12-16 | HA 操作响应提速：开关类零延迟下发（原来和无极滑条共用 180ms 合并窗）、HA 请求改连接复用不再每次重握手、轮询独占线程不挡命令、命令后不再无脑重拉全量 states、改完映射保存即刻生效 |
| v579 | 2026-12-15 | 首页多设备滑动掉帧：did 读取按设备身份缓存、房间注入先筛后造、卡片属性比对按 ValueEntry 身份缓存、两条每帧必写日志降为详细日志、归属判定去掉重复 trim |
| v578 | 2026-12-15 | 继续降开销：面板读取 did 改为按控制器身份缓存（不再每属性一次反射）；电量/连接态/同步态判定结论缓存成布尔；haMap 判空去掉 trim 复制 |
| v577 | 2026-12-15 | 继续降开销：属性键 siid:piid 与卡片状态键 prop.siid.piid 按范围缓存；卡片刷新时重复的旧值时间反射调用收口；设备图补齐标记改 did → 型号 映射（零分配）；家庭登记的房间清单去掉一次序列化+解析往返 |
| v576 | 2026-12-15 | 降 hook 开销一批：haMap 属性判定按源串缓存（面板每帧每属性不再重复解析 JSON）；spec 属性/动作查找改索引（不再线性遍历）；连接态/电量/同步态的 type 小写化与枚举值算一次存下来；HA 规则与 caseMap 解析按设备实例缓存；真设备清单采集加 800ms 节流 |
| v575 | 2026-12-15 | 房间/家庭/真设备三份清单加 30 秒缓存 + ContentObserver 即时失效（编辑页弹窗不再连续跨进程读）；两处输入框补无障碍/自动填充标记；「重启米家」提示改为指向真实入口「更多 → 重启作用域」 |
| v574 | 2026-12-15 | 后台任务池兜底异常不再静默丢线程；体检页两处清理（语音口令 / HA 映射）挪后台，不再卡 UI；清理提示统一「N 处失效引用」并区分保存失败 |
| v573 | 2026-12-15 | 合并上游 v560 音箱 Wi-Fi 事件与 FE95 服务族；语音页刷新真重读 + 状态卡一键清理失效口令；语音健康三处口径合一；口令表读取收口 rawOrDefault；调用流水改增量追加（不再整份读+整份写）；批量勾选改 payload 局部刷新；33 处裸线程收进 Bg 池；小爱未安装与未勾作用域分开提示 |
| v572 | 2026-12-15 | 语音页一次读表走 2 秒缓存（不再主线程读两遍）、新鲜度改清单比对（不再误报重生成）、覆盖判定认别名、新增失效/休眠口令体检、单条停改删挪后台、调试页流水加过滤与条数提示、清死代码与多余权限声明 |
| v571 | 2026-12-15 | 语音状态卡「HA 连接」改后台读（2 秒缓存）、HA 设置弹窗健康度与手动同步回读挪出主线程并在同步后作废缓存、流水并发读合并成一次、诊断区加「刷新」、首页空态复用条数缓存、「读取中…」资源化 |
| v570 | 2026-12-15 | 重新生成口令表保留单条停用、停用不再算覆盖并在状态卡/效果对照可见、HA 映射复制两套实现合一（失败统一回滚+通知）、详情页/语音页/调试页调用流水改短缓存+后台读、语音行内三颗按钮等宽、生成时配置读取三遍收一遍 |
| v569 | 2026-12-15 | 批量导出先问脱敏（不再夹带令牌）、导出中心「语音指令表」直接弹格式选择、导出拼接挪后台、弹窗按钮文案走资源、59 处拼装式 setText 收进资源、语音口令可单条停用（CSV 多一列「启用」） |
| v568 | 2026-12-15 | 失败提示统一为「{动作}失败：{原因}」并删掉误导性的「检查存储权限」、房间视图不再认置顶、语音表导出（读+转 CSV）挪后台、重启入口说明与按钮名对齐、撤销深度常量收口、删 UiBackend.readText 死代码 |
| v567 | 2026-12-15 | 批量删除后果说明与单台统一、重置状态两页合流、Shell 命令页标题资源化、诊断包脱敏并入统一选择、状态卡轮询分级与版本名缓存、四处导出后台化、首页导入共用 readImportText、临时诊断收进详细日志、详情页房间行、首页布局拆 include |
| v566 | 2026-12-15 | 万能遥控包可见性补齐（装了也提示没找到）、详情页启用开关受总开关守卫、单台启停进撤销栈（首页行尾 + 详情页）、详情页「更多」顺序对齐首页行菜单、删除确认文案两页统一、使用说明补齐置顶/上移下移/房间视图规则、房间视图搜索组头标「筛选后 N 台」、新增文案资源化 |
| v565 | 2026-12-15 | 房间视图组内顺序与米家一致并可上移/下移、房间视图下排序 chip 停用、语音/可读表/spec 导入后台化与 2MB 上限、详情页重置状态与置顶接入撤销栈、真设备选择器后台解析目录、状态卡小爱条数缓存、单设备导出合并、清 v564 残渣 |
| v564 | 2026-12-15 | 克隆不继承置顶、恢复/导入后清撤销栈、状态卡一次轮询只读一份 report、回前台不再全表重建、导入 2MB 上限与后台解析、重启后取消排序改为提示、详情页「复制到…」入口统一、行菜单上移/下移、拖拽把手移出无障碍树、撤销深度说明 |
| v563 | 2026-12-15 | 静默检查 404 误弹修复、保存链路的备份读/轮转移出主线程、撤销栈世代校验与 DID 去重、撤销序列化后台化、置顶行内图钉、详情页置顶入口、脱敏弹窗统一、拖拽后不再弹已保存、排序状态跨重启、菜单箭头无障碍 |
| v562 | 2026-12-15 | 搜索/过滤态拖拽写坏顺序修复（改按 DID 定位、过滤态隐藏把手）、二级页配置改后台重读、撤销栈落盘可跨重启（最近两步）、型号库最近使用补全克隆与编辑、启动静默检查模块更新（一天一次开关）、首页筛选胶囊未选中态统一淡墨、设备置顶（排序与房间视图都留在最前）、详情页顶栏收敛为三个按钮（删除沉入更多）、首页菜单抽公共 style（998→722 行）、删 ModelFavStore.maxRecent 死代码、搜索无命中时全选给提示 |
| v561 | 2026-12-15 | 批量全选按可见集（修搜索/房间过滤后误删）、HA 轮询间隔说明补下限与退避、型号库搜索防抖与收藏缓存、首页搜索索引指纹缓存、型号库菜单重排、收藏入口与提示文案、撤销 vs 恢复上一版区分、备份规则与标题资源化、诊断入口互链、删死代码与 toast 包装收口、lint 开 UnusedResources |
| v560 | 2026-12-15 | 同步快照也切 16 片、HA 轮询阈值降到 10、搜索并入 HA 实体与语音别名、型号库收藏/最近、更新日志瘦身 157KB、文案资源化与输入弹窗统一「保存」、HA 明文风险提示、检查更新失败分档、关于页抽出主界面 |
| v559 | 2026-12-15 | HA 轮询按映射实体取/空闲 60 秒/息屏降频、详情资产切 16 片、改名同步口令、重置状态可撤销、映射属性对 spec 体检、确认框与命令页骨架收口、uid 1000 读配置抹令牌、微间距常量 |
| v558 | — | 保存不再 force-stop 三宿主（改配置走热重载，只有升级/手点才杀进程）；设备百科详情字段 LRU 缓存；属性历史改 append-only 行日志（写入 O(1) 并自动迁移旧 history.json）；删除三份实现合并为 `deleteMany`、排序归一到 `DeviceOrder`、撤销不再漏记拖拽/批量删除/整组改名；批量改型号；编辑页保存可撤销；HA 总览逐台「校验映射（试写/试读）」；总开关关时单台开关压暗说明；延时语音空队列退避 60s；system uid 禁写整份配置；两页 30 条文案与底栏标签/占位符/主按钮色进资源，44dp 与 30dp 缩进具名常量；清 3 处无用代码 |
| v557 | — | 删除/克隆统一到 `DeviceActions`（详情删除可撤销）；详情页状态与控制卡 + 规格折叠；语音表覆盖/过期体检与一键补齐；型号库补全已用型号 spec；HA 总览同型号批量复制可撤销；批量栏两行 6 动作 + 批量重置；四 tab 标题与 44dp 搜索/控件统一；提示色与关于页箭头收口；381 例单测、lint 0 error |
| v556 | — | 残留审计清理：删不存在 `proguard-rules.pro` 引用、6 个失效 import、16 个无引用 layout ID；小爱 setText/append 回调合并、宽松值解析与玻璃弹窗窗口参数收口；不改功能，376 例单测全过、lint 0 error |
| v555 | — | v555：页面返回箭头/设置弹窗/44dp 控件/语义绿/文案资源化统一；体检可一键清理失效语音与 HA 映射；详情页按 DID 统计并带动编辑/克隆/删除；批量克隆 1–20 台；HA 映射模板复制粘贴；属性历史可按属性筛选/画折线/长按写回；更多页检查更新；导出中心收口与失效 import 清理 |
| v554 | — | 体积收口：release 压缩 dex（6.9MB → 2.58MB，整包约 6.16MB），删掉 lint 报出的 `call_set` / `action_copy` 两处无用资源；顶层类全量可达，无整类残留 |
| v553 | — | 底栏固定为悬浮玻璃药丸，模糊/液态玻璃恒定开启；删除「关闭悬浮」的全宽样式、三开关「主题」页及相关资源，设置页去掉「外观」分组 |
| v552 | — | 关掉悬浮后的全宽底栏不再是死白条：同样吃液态玻璃（上浅下实的半透明），玻璃+模糊在全宽形态也生效、磨砂层换直角；主题页依赖改为「悬浮只管形态、模糊只依赖玻璃」，全宽栏加 12dp 阴影、顶部分隔线补 gravity；悬浮药丸几何不变 |
| v551 | — | 底栏去掉 v550 的实心圆块，改回淡玻璃镜片 + 图标/文字居中；保留 64dp / 16dp / 12dp 几何；新增「主题」页三开关（模糊 / 悬浮底栏 / 液态玻璃，含依赖置灰），设置存 SharedPreferences；模糊为磨砂近似 |
| v550 | — | 底栏对齐 AppMarket「软件」页：药丸 64dp 高、两侧 16dp、离手势条 12dp；选中胶囊换成 40dp 圆形色块（露出药丸 8dp、跟手滑动 + 过冲 + 弹一下），选中图标反白、原槽位隐藏；列表底部留白 88dp；删除旧 `bg_tab_indicator`，lint 警告 193→189 |
| v549 | — | 复制入口只留「复制到…」（删掉旧的静默复制与 `copyAsNew`，不再绕过副本编号/实体后缀）；单台删除进撤销栈并按原位置插回，语音表快照随撤销写回；搜索框收口 `Ui.searchRow`（总览/语音，语音补清除）；胶囊皮肤只留 `UiKit.chip` 一套；HA 总览与体检页去掉页内重复大标题；体检页统一叫「体检与调试」；18 处单选列表弹窗收口 `Ui.list`；372 例单测、lint 0 error |
| v548 | — | 总览返回自动重读 + 「未绑定」胶囊 + 「筛出 X / 共 Y」；胶囊收口 `Ui.chip`（13sp/32dp）；首页搜索 13sp + 清除 + 状态保存；导入撤销连语音表/房间/真绑定一起回滚；行菜单「整机克隆」并为「复制到…」；DeviceEdit 16 处 TextView 改走 `Ui.text`，无障碍补 `performClick` |
| v547 | — | 整机克隆补编号（副本 / 副本 2…）与「给实体加 `_copy` 后缀」选项，克隆前列出已在用该实体的设备；HA 总览加筛选胶囊（全部 / 结构有问题 / 共用实体）+ 搜索清除 + 转屏保留状态；设备详情流水隔天也带秒；8 个本地 `dp()` 转发全删（约 300 处调用点直连 `Ui.dp`）；`pillButton` 与药丸样式最小高 40 → 44dp；剪贴板 / 文件导入落盘后可一步撤销 |
| v546 | — | 修 HA 映射总览字段名 bug（`key` → `prop`，判定收进 `HaMapRule` 与编辑页共用）；总览页加搜索与「加载更多」；剪贴板 6 处收口 `UiKit.copy`、新增 `Ui.info`；时间格式统一 `TimeFmt`（跨年补年份）；体检拆出「HA 同步流水」；编辑页复制同型号一族拆成 `HaCopySection`；新增「整机克隆」（重生成 DID / 令牌 / MAC） |
| v545 | — | 破坏性确认框继续收口（`Ui.confirm` 增加自定义负按钮文案与取消回调，9 处手写 Builder 改走同一入口，调用点 7→18）；代码侧字号全走 `Ui.textSize` 并按十档归位（69 处替换，11.5/10.5 归到 12/11）；别名两个入口的文案与冲突措辞对齐 |
| v544 | — | 新增「HA 映射总览」页（更多 → 数据段）：逐台列出属性→实体、坏条目、跨设备共用实体（回读会互相盖），点行直达设备编辑页，可复制成文本；新增 `HaOverview` 与 10 例单测 |
| v543 | — | 语音页 HA 状态改读 `HaHealth` 流水（地址 + 成功/连续失败与原因）；新增「逐条维护」卡（改说法 / 删一条，走 `VoiceRuleStore` 自带撤销快照）；新增 `VoiceRuleEdit`（三元组定位、只动第一条、保留 payload/转发/别名）与 10 例单测 |
| v542 | — | 结构拆分第三刀：口令总表的分组归类引擎（8 个归类分支 / 文本工具 / 合并键，416 行）搬到 `VoiceRuleGrouping`，`VoiceRulesPage` 2336→1920 行；顺手修掉「合组后只有首条口令进搜索文本」的问题，删掉 TEMP / CLIMATE_MODE 死分支；新增 33 例单测 |
| v541 | — | 结构拆分第二刀：槽位填充一族（枚举对表 / 档位内插 / 百分比折算回填 / 缺档推断，22 个方法约 750 行）搬到 `HaSlotFill`，`HaAutoMapper` 3421→2675 行；`Kind` 提为 public，其余辅助方法仍 private；行为不变 |
| v540 | — | 代码结构：HaAutoMapper 的文本处理（中英同义词归一、中文显示串、实体 id 缩写、枚举值标签、列表拼接）搬到新类 HaText，3548→3422 行；行为与 v539 一致，288 例单测全过 |
| v539 | — | 更正 `read` 字段说明（`"false"` = HA→米家不回写，不是「不下发」）；使用说明、skill 的 HA 桥接文档、wiki 总览同步到 v538 的实际行为 |
| v538 | — | 详情页统计口径修正（总数含全部 op、失败只算 HA，改为分桶展示）；流水 op 列中文化；使用说明改成四段；映射摘要报只读条数与结构问题；两个「校验结果」弹窗区分；`Ui.warn` 统一入口 |
| v537 | — | 警告色与失败色分离（新增 `Ui.warn` 琥珀，体检/语音/编辑页 4 处原来都取失败红）；「更多」页十行入口分四段（脚本/调试/数据/进程）；体检新增「HA 映射结构」（本地扫全部设备，缺 entity/prop、prop 重复）；映射说明卡补 caseMap 与 read；校验补核对 attr 属性名 |
| v536 | — | 提示上限 22→40 字（「先去哪儿配 HA」不再被砍掉后半句）；映射弹窗新增「校验全部规则」（一次拉实体与服务清单、本地逐条比对，结果给通过/要改条数）；保存 haMap 前自查缺 entity/prop、entity 形态、prop 重复 |
| v535 | — | HA 实体支持多台设备共用，第 2 台起在映射弹窗、选实体列表、同型号覆盖确认框里提示已被谁映射（只提醒不拦截）；详情页使用情况区分成功/失败次数；按钮高度收成 44/42/38 三档；语音页两个导出合并；体检「失败」改红（原来与警告同色） |
| v534 | — | HA 映射新增「应用到同型号的其它 N 台」（勾选整份覆盖 + 一次撤销）；HA 连接设置常驻同步健康度（成功/连续失败次数与原因，不再靠「测试连接」发现掉线）；字号阶梯收口（体检页 19→18、编辑页标签 15→13，dimens 写明七档）；次级文字色收 `Ui.muted` |
| v533 | — | 映射弹窗新增「校验这条」（只读核对实体与服务名，不发写命令）；体检新增「型号在库里找不到」；「取消」按钮三种写法收成 `Ui.cancelText`；正文主色收成 `Ui.ink` |
| v532 | — | 药丸按钮收成 `Ui.pillButton`（修掉四处 12/13/14sp 与最小宽不一致）；体检新增「HA 映射校验」（映射指向的实体在 HA 里找不到时提醒，可点行直达设备编辑页）；卡片标题统一 16sp；拆开 305 行的 `showProposalList` 与 239 行的 `showEntityPicker`，清掉只写不读的 `spinnerOptions` 和三个未用参数 |
| v531 | — | 输入框统一关自动填充；型号详情页新增「模拟使用情况」（台数 / 24h 调用 / 最近 5 条）；语音口令表支持撤销上一次改动；布局左右内边距改 start/end |
| v530 | — | 一致性收尾：调试页 px 内边距改 dp、HA 写命令加一次重试、五处破坏性确认框收进 `Ui.confirm` |
| v529 | — | UI 一致性 + 重复收口：两处系统白板弹窗改 AppCompat、术语统一为「型号库」、四组重复小工具合并、撤销改五步栈；新增设备页→型号库的全局搜索入口 |
| v528 | — | 仓库卫生收口：签名库移出版本库（`keystore/` 进 `.gitignore`，构建仍读本机文件）、删 `HookScout` 三个无调用方法、清两处未用 import、`VoiceCsv` 注释指向已删的 `VoiceRulesActivity` 修正；行为不变 |
| v527 | — | 清最后一批死物：删掉无入口的 VoiceRulesActivity 壳与从未读取的 voice.example.json，README 两处过期数字（模块表、单测 79→234）改正；历史 APK 清掉 836 MB |
| v526 | — | 全局死代码清理：删 28 个无调用点的成员（旧备份接口、诊断接口、历史工具方法）、一个从未安装的 CACHE_BY hook、只写不读的偏好项和一条无用权限，净减 269 行；行为不变 |
| v525 | — | 全面屏适配收尾整理：`EdgeToEdge` 去掉用不上的参数、内部方法收私有、顶栏查找合并成单一递归入口，注释改成当前做法；删掉 v521～v523 白色层留下的过期说明（视觉与 v524 一致） |
| v524 | — | 底部改回透明：撤掉白色渐隐与白底，手势条那块直接露出窗口的液态渐变，和页面同一层底色；只保留按导航栏高度的让位与关闭系统对比遮罩 |
| v523 | — | 底部硬边界彻底盖掉：屏幕最底到 65dp 铺 97% 白，与玻璃 tab 条底边同色，条底不再出现硬边，同时盖住系统手势条后面的底色 |
| v522 | — | 修 v521 的两处视觉：内容顶距改为按顶栏底边实测位置算，不再重复让出一个状态栏（页面第一行不再空出老大一截）；底部白色渐隐的峰值挪到浮条底边的高度，玻璃条底边与背景同色，硬分界消失，屏幕最底留约 62% 白让手势条仍可见 |
| v521 | — | 修全面屏两处视觉：内容顶距补上标题栏高度，页面第一行不再被玻璃标题压住；首页窗口背景底部加 72dp 淡白渐隐，玻璃 tab 条与手势条色带之间不再有横向分界 |
| v520 | — | 全面屏适配：9 个页面统一 edge-to-edge，状态栏/导航栏透明并关掉导航栏对比遮罩（手势模式那层灰底）；顶栏吃状态栏高度、内容按系统栏与输入法高度让位，小白条不再压住底部 tab 与保存按钮；只改模块自己的窗口，米家本体页面不受影响 |
| v519 | — | 映射弹窗提速：HA 实体清单进程内缓存（20 秒秒开、2 分钟内先给旧结果再后台刷新）+ 编辑页/映射弹窗预取；整机识别打分挪到后台线程；kindOf 与 nameScore 文案索引按属性缓存，热路径 190ms→80ms；全量 234 例 0 失败 |
| v518 | — | 改挂候选补控制类（switch / input_boolean / fan / light / climate），只读数值可换到 climate / weather 的数值属性；改写挂自动换服务名与属性；首次识别与「编辑当前配置」统一候选和文案（开关规则不再被 read 标记误判成只读）；补 AutoMapV518Test 3 例，全量 234 例 0 失败 |
| v517 | — | 改挂实体弹窗加「类型筛选 + 关键词搜索」：按 sensor/number/input_number 分档、边输边筛 id 与名称，列表两行显示（名称+当前值+单位 / 实体 ID）、当前生效项带 ✔，最多先列 60 条；补 AutoMapV517Test 4 例，全量 231 例 0 失败 |
| v516 | — | 数值/开关类映射支持「改挂实体」：只读数值可从任意 sensor/number 另选一条（按单位、名称排序），选完按新单位重算倍数；下发类规则限定同域换，避免服务名串味；补 AutoMapV516Test 4 例，全量 227 例 0 失败 |
| v515 | — | haMap 弹窗新增「编辑当前配置」：把已生效的 haMap 反向展开成同一个确认弹窗（enumMap/caseMap 还原成逐档当前值、只读数值沿用 numScale、布尔直挂 enumMap 原样保留），改完只覆盖同名属性；补 AutoMapV515Test 4 例，全量 223 例 0 失败 |
| v514 | — | 档位逐档手选：HA 档数多于米家时先按等距挑（米家 3 档 → 1/3/4 档）、再逐档改选，自动配齐的档位也常显下拉；只读数值规则按单位自动换算（µg/m³↔mg/m³、Pa↔kPa、L/min↔ml/min），并给出「米家 = HA ÷ 倍数」手填框；补 AutoMapV514Test 4 例，全量 219 例 0 失败 |
| v513 | — | 确认映射弹窗：HA 模式/风速显示中文；每档可改挂同义开关或其它下拉（保存自动拼 caseMap）；档位错位按顺序纠正；对不上的米家值逐档标出中文名待选 |
| v512 | — | 按值分发扩域：caseMap 从「净化器模式 → select」扩到空调 hvac_mode、风扇预设、加湿器模式、热水器 operation_mode、音源 source（input_select 同等支持），值还能落到第二个下拉框；反向回写按属性取 preset_mode/mode/operation_mode 判断当前 case；空调/风扇/灯/播放器一个实体可承载最多 6 条规则（其余域仍 1 条）；加湿器/热水器/播放器补模式提案；预筛补 switch/input_boolean；补 AutoMapV512Test 8 例，全量 207 例 0 失败 |
| v511 | — | 自动映射增强：模式属性可跨实体分发（caseMap，米家「自动/最爱」↔ HA「智能/母婴」+ 睡眠开关）、同义词表、number 档位按 HA 区间均分（空调风扇同一套配对思路）、只读数值传感器按名字配对并带单位换算、故障/调试/型号类系统属性统一排除、兜底配对加类型闸门（湿度不再被写成 number、屏亮度不再被写成二值传感器）、报警位并写 off/false 与 on/true；补 AutoMapV511Test 8 例，全量 199 例 0 失败 |
| v510 | — | 自动映射六处补齐：整机识别改成按属性合并（不再覆盖手工规则）、没认出的属性附候选实体、预筛补 input_boolean/number/select、开关按实体名落位（童锁不再当电源）、无 device_class 的 binary_sensor 可配、档位比百分比值多时生成阶段即并档避免跳档；补 AutoMapV510Test 11 例 |
| v509 | — | 跨类重复方法收口：10 组同名同体辅助函数（MAC 归一、asBool、brief、hasMethod、TextView 工厂、归属判定、boundDid、SystemProperties、静默关闭）合并到 core/Mac、core/ModuleFlags、core/Quiet、logic/Values；补 ValuesTest 9 例；另修休眠期延迟任务、选择态改范围刷新、补 MiotSpecTest 14 例 |
| v508 | — | 重复代码整合：core/Reflect（回调反射样板 9 份收成 1）、ui/Ui.dp（换算 8 份收成 1）、提示色与流水键常量化；再删 10 个孤立常量 |
| v507 | — | 死代码清理：孤立方法 syncHaNow、4 类死资源、53 条未使用 import；lint UnusedResources 归零 |
| v506 | — | 移除实验性的「状态上报 HA」（会造重复实体、未映射属性是假数据）；保留功率/耗电量映射修复 |
| v505 | — | 上报实体持久清单（删设备也能清）、体检第 ⑫ 项 HA 上报、584 处硬编码换成 dimen 刻度、HA 设置弹窗抽成 HaSettingsSheet |
| v504 | — | 打开上报开关即全量推一次、值去重（值不变不重写）、实体名兜底；上限 800 个实体防一次灌太多 |
| v503 | — | 假设备数值属性可上报为 HA 实体（`POST /api/states`，`sensor.mijia_sim_*`，默认关）；自动映射支持功率 / 耗电量品类 |
| v502 | — | 补扫地机 / 加湿器 / 热水器三个 HA 域映射；新增尺寸刻度；修一处 Activity 静态引用泄漏 |
| v501 | — | 合并上游扫描页适配 11.10.703（u2b 网格注入假设备卡片、点击即落库）；含 v500 性能收敛 |
| v500 | — | 性能：类加载回调只查 4 个关注包（不再先扫 21 个拒列前缀）；全屋频次注入改「先判后造」，did 取配置值不再反射 bean |
| v499 | — | 合并上游 v497（体检页 23 个失败钩子点改为可选挂点、频次出口适配 11.10.703、场景类挂点改插件 dex 延迟挂载）；含 v498 的 did 索引与属性清单缓存 |
| v498 | — | 性能：`findByDid` 从线性扫描改为 did 索引缓存，属性清单（spec 全量属性）摊平一次后缓存；单测补到 149 例 |
| v497 | — | 合并上游 v485–v496（型号库到米家 11.10.703、更多开关玻璃卡弹窗、自适应桌面图标）；「重启小爱 / 重启米家」并回一个「重启作用域」，按 LSPosed 勾选的作用域一次全停；修复合并上游时更新日志缺括号导致关于页解析失败 |
| v484 | — | 合并上游 v479–v483（四 tab 主页重构 + 型号库/语音表并入主窗口）；热路径性能收敛：设备列表出口「先判后造」（已在列表里的假设备不再重复构造）、字段探测加否定缓存（不存在的 did/model 等不再靠异常驱动）、启用设备列表与房间 did 名单加短期缓存；诊断日志与探针流水降噪；单测补到 143 例 |
| v479 | — | 合并上游关于页改版（署名「主分支 / 联合分支」、更新日志独立滚动块列最近 20 条、副标题统一）；README 与 skill 手册同步 v477/v478 的提示口径、导入三档与自动重启行为 |
| v478 | — | 口令卡片改按「家庭+房间」定位设备序（设备改名后不再整批失序）；体检补「root 授权」项；恢复备份/批量改房间/启用停用/删除/撤销后自动重启作用域；导入配置可选「全部 / 只导设备 / 只导语音表」三档；状态卡与兜底提示口径统一为「重启作用域」 |
| v477 | — | 重启提示再精简：root 提示不点名 Magisk/KernelSU、三条失败原因统一句式并压到 30 字内；弹窗正文 130→60 字；导入后自动重启三条 toast 减为两条（去掉无信息量的中间一条），无 root 提示从 150 字压成一句；删掉成功后从未显示的兜底文案 |
| v476 | — | 重启相关提示统一成「重启作用域」，不再列举具体应用（作用域随时会扩，文案列不全反而误导）：重启弹窗、进行中/完成 toast、导入后自动重启、以及改房间/删除/恢复备份后的生效提示都换口径 |
| v475 | — | 「重启小爱和米家」改名「重启作用域」，重启范围补上万能遥控（v470 起它也是作用域宿主，之前改名后只停米家和小爱，抓码进程不会被刷新）；首页 ⋮ 定稿顺序，导入/导出/恢复相邻、重启作用域与 HA 连接设置相邻、「更多开关」回到倒数第二；应用内使用说明重写，11 个菜单项全列，能力逐条覆盖 |
| v474 | — | 「更多开关」从首页 ⋮ 移出，收进「体检与调试」页尾部并改名「全局开关」——8 个开关一年改不了两次，而这组本来就是排障/实验项，和探针、日志、诊断包同一批动作；首页菜单剩 10 项 |
| v473 | — | 菜单按用途重排（不再按「哪个功能后加的」排）：首页 ⋮ 分成 数据 / 连接与开关 / 配置搬运 / 收尾 四段，导入、导出、恢复上一版三件相邻；型号库 ⋮ 按 拿库 → 建库 → 换源 → 自动检查 → 兜底恢复 排；设备长按菜单把「删除」沉到最后；语音页生成模式把安全常用的「只补齐缺失口令」提到第一位 |
| v472 | — | 完整备份补全：导出 JSON 带 `extras`（语音指令表 / 房间 / 真设备绑定），换机一个文件就够；脱敏导出不含真设备 token。菜单 14 项压到 11 项（导入/导出各留一个入口，来源在弹窗里选；删重复的「同步 HA」）。「恢复上一版」从 1 代改成 3 代并可选版本 |
| v471 | — | 修广播控制在 Android 9–13 上的静默失效（getSentFromUid 是 API 34 才有的）；红外命令拼接抽 `logic/IrCommand` 并补单测 |
| v470 | — | 新增「红外抓码 → 生成红外Shell命令」：hook `ConsumerIrManager.transmit` 抓真实波形写 `ircap.json`；原命令页改名「生成米家Shell命令」；编辑页型号块提到首行 |
| v468 | — | 风速：HA 把「自动」编码成 102 这类超出 0-100 的值时不再当百分比落点（否则最高档拨过去 HA 显示自动），改绑米家自动档；落点重复即合并，不再依赖剔档触发 |
| v465 | — | 风速顶档（Max / 最大 / 强力）默认忽略：面板只到 7 档的空调不再凭空多一档；剔档后按剩余档数重算落点，未剔除时不动原有对照表 |
| v464 | — | 档数多于 HA 百分比值时的落点唯一化：同组只留代表档，杜绝「1/2 档都是 20% 互相跳」；剔除不存在的档（如 Max 档）后自动按剩余档数重算；修 fan_modes 非升序时落点错位 |
| v463 | — | 切工作模式 / 每次开机后风速自动收回「自动」；只在这两个瞬间收一次，之后手动调风不被覆盖；关机不联动（避免 set_fan_mode 被 HA 拒）；判定抽 `logic/FanResetRule` |
| v462 | — | HA 映射新增「整机自动识别」：按型号 spec 一次配完电源/模式/档位/净化/传感器/童锁；分数 = domain 契合 + 名称重合 + 同前缀，全局一对一分配（童锁不再被当电源）；number 自动补 `numOffset`；预筛补 number/sensor/binary_sensor |
| v461 | `caseMap` 支持参数段（`值=实体 | 服务\|\|k=v`）：枚举档位可直接落到 select 选项，带参数的项不发关、读回按状态整串比对。除醛仪模式改为「智能/母婴走 select + 睡眠走 switch」；`logic/CaseParams` + 5 例单测 |
| v460 | — | HA 映射支持 `select`/`input_select`（新版集成的「工作模式」下拉）：生成 `enumMap + select.select_option`，选项带后缀也能认、但落 HA 原串；对不上的按顺序推断并标「需确认」，数量不一致的（如「设备位置」）不生成。除醛仪 Pro Max 按新实体重写（电源/童锁带区域前缀、模式改 select） |
| v459 | — | 首页状态卡改成活的：前台 3 秒对账 + 窗口聚焦即刷；重启小爱/米家后立刻改口「已重启，打开即生效」，米家重新上报后自动恢复；状态文本抽 `composeStatusText()`，只变才贴 |
| v458 | — | 场景「当…」条件项：按设备自身 spec 生成属性/事件条件项进条件页（结构同触发项），sc_id 另起 100 万号段；号段分配抽成 `logic/TcaSeq`，自检 19 → 24 项；依据 11.11.501 原版 APK 取证（`OooOOoo` 白名单 = {101,103,104,108}，只作用于仓库自组列表） |
| v457 | — | 门锁映射：`lock` 域进映射器（状态双向 + 开锁/上锁 + 电量自动生成）；写路径支持「enumMap + on/off」组合，修掉「配了 enumMap 就开不了锁」；单测 79 → 91 |
| v456 | — | 文档整理：`docs/HOOKS.md` 补 57 个 hook 类索引（此前 49 个类搜不到）、`docs/USAGE.md` 第九节按 v448+ 界面重写、`HA_BRIDGE.md` 补 `enumRound`、`sim_devices_example.json` 补到当前 schema |
| v455 | — | 结构整理：语音页 render 218 行拆成 14 行骨架 + 4 个构建方法；首页 onCreate 146 行拆成 11 行骨架 + 两个绑定方法（纯搬移，无行为改动） |
| v454 | — | 映射器其余分支补 8 例单测（灯/风扇/窗帘/媒体/传感器）；能力预筛 candidateDomains 补 4 例；README 版本表顺序修正 |
| v453 | — | haMap 映射器补 5 个单测；生成失败不再误报「没有设备配置」；lint error 归零并进 CI 门禁 |
| v452 | — | 离线型号库评估保留；ScanResult 低版本反射兜底；prefs 写入失败留痕；首页状态卡去重；Locale/死资源/线程名清理 |
| v451 | — | 全部导入失败继续+汇总、多份指令表提示覆盖；排序箭头选中刷白；chip 皮肤收进 UiKit；类型判定抽 ImportKind + 9 单测 |
| v450 | — | 筛选胶囊选中态统一绿实心白字；批量多选条胶囊加重描边与投影 |
| v449 | — | 导入/导出各加「全部」；首页去掉「注入 M/N」并重做功能栏（图标分段 + 新增/米家）；区域筛选下线；批量按钮改胶囊左右分段 |
| v448 | — | 区域改走 areas()+area_entities（修 AllStates 报错）；语音页按钮 9→5（生成含补齐、导出/导入各一颗、恢复合并为回退到备份） |
| v447 | — | 修复区域筛选一直为空（Jinja set 不跨 for 作用域，改用 dict.update 原地累积）；区域读取失败显示原因并可重试 |
| v446 | — | 实体选择器加「推荐」分组（按 spec 反推候选域）+ 长按多选「批量映射」，一次写入多个实体的确定性规则 |
| v445 | — | 选 HA 实体支持「区域（房间）」筛选：类型 + 区域两级收窄，区域表由 HA 模板接口在服务端算（area_name），失败不影响选实体 |
| v444 | — | HA 实体选择器适配上千实体：字段缓存 + 搜索防抖 + 取消 300 条截断 + 「最近」分组置顶 + 掉线实体沉底 |
| v443 | — | 离散分档改为按比例切段：8 档对 3 档 = 2/3/3、7 档对 3 档 = 2/2/3；米家档比 HA 少时（3 档对 5 档）按等间距取 0/2/4。最低/最高档永远对齐（v442 的四舍五入法 2/4/2 作废） |
| v442 | — | 档位映射统一为「首尾对齐 + 中间均分」（GearMap）：不限风速，亮度/音量/净化器/油烟机风量通用；8 档对 3 档改为 2/4/2；value-range 型档位补槽 |
| v441 | — | 米家固定挡位 ↔ HA 0-100 百分比档：按 i*100/N 折算（8 档 → 12/25/37/50/62/75/87/100），双向取最近档；0 档只在标签为自动/关时才排除，中央空调 0-7 八档不再少一档；米家 1-7 挡 ↔ HA 0-100 百分比：第 i 挡折算 i×100/N（7 挡 → 14/28/43/57/71/86/100），落点取 HA fan_modes 里最近的值；HA 侧百分比档（全数字 fan_modes）不再被判成「没有 fan_modes」 |
| v440 | — | 0-100 无极风速反投 HA 离散档时，0 档单独记 auto/off，不再被 enumRound 吸附成最低档 |
| v439 | — | haMap 生成逻辑补强：风速按 value-range 补齐挡位并按名次均分（8 挡+3 档 → 1-2 low / 3-5 medium / 6-8 high）、无极风速按 33/66/100 折算；设定湿度优先 climate.set_humidity，不再拿 current_humidity 顶替；勾了却没生成的属性会连带删掉旧规则 |
| v438 | — | 从 HA 选实体生成映射后自动写进设备并收起弹窗回编辑页，不再需要手动点两层保存 |
| v437 | — | 界面统一：HA 实体选择器的分组换成胶囊筛选条、实体列表双行显示；haMap 弹窗说明卡片化、JSON 等宽字 + 圆角底、打开不再弹键盘；设备类型/挡位下拉与勾选框同套皮肤 |
| v436 | — | 设备列表底层顺序：先按家庭再按房间（跟随米家的家庭/房间顺序）；房间视图改两级分组，整组选中/改名按家庭收口；拖动与名称排序不被回滚 |
| v434–v435 | — | 上游：HA 实体优先反向映射米家属性（映射逐条确认）、挡位↔百分比智能折算 |
| v432 | — | 设备列表热路径去重复劳动：规格延迟求值 + 负缓存、图标只补一次、反射方法缓存、混淆入口解析一次、应答日志收敛 |
| v431 | — | 修导入备份静默失败、启动静默检查型号库、「启动时检查更新」开关、体检加语音口令失效与型号库落后、搜索防抖 |
| v430 | — | 设备配置上一版备份与恢复、撤销上次导入、换源预检、批量删除（级联清理）、搜索命中数、拖拽调序可撤销 |
| v429 | — | CSV 可读表回导 + 导入差异预览、型号库来源标注与更新源可换、批量操作撤销、房间视图组内排序、VoiceCsv 单测 10 例 |
| v428 | — | 语音纯函数与单测、补齐缺失口令、模糊命中提示、首页房间视图/搜索/批量操作、HA 实体选择器、型号库在线更新（保留离线兜底）、CSV 可读表、拖拽行序修复 |
| v423–v427 | — | 性能治理：落盘移出主线程、真设备链路防抖、页面挂点延后、配置指纹、卡片刷新合并、延迟挂点转后台线程 |
| v427 | — | 延迟挂点从主线程改到后台线程（mijia-hook-defer，优先级降一档）；三个反射探针再后置到首帧后 8s。实测同步挂点安装 126–154ms，延迟组从 5.06s 降到 1.2s 量级 |
| v426 | — | 设备卡片刷新 150ms 合并：DeviceBeanMirror.refreshAll 加 sRefreshPending 合并窗口，正文逻辑移入 refreshAllNow，消除退出详情页上滑时同帧多次全表刷新 |
| v425 | — | 25 个页面级挂点延迟到首帧后 1.2s；配置读取加 800ms 未命中退避（窗口内只走镜像）；HomeWant / 房间缓存由 cfg 引用比较改为 stamp(cfg) 指纹比较 |
| v424 | — | 真设备链路延迟启动与防抖（首帧后 3s 进 mijia-realdev 线程；did 名单变化 1.5s 防抖；房间名 2s 缓存）；新增 core/Toasts 统一提示：单提示位、1.5s 同文去重、过程态不弹、22 字上限 |
| v423 | 调用记录与状态落盘移出主线程：CallLog 走 mijia-calllog-flush 线程（单任务合并 + GET 按 did\ | key 1s 去重）；DeviceStateStore 落盘/重载统一进 mijia-state-io 单线程，锁外解析、锁内换表，sWriteSeq 防旧快照回盖 |
| v422 | — | 导出诊断包卡顿治理：四段时间戳打点 + 体检/导出后台化 + 去重读与单次序列化 + 跨进程 800ms 超时兜底；默认直存下载目录并支持自定义 SAF 目录 |
| v421 | — | 切家庭卡顿诊断埋点（切换耗时/配置重载/逐台判定走 CallLog）；属性历史改环形缓冲不再停写；判定逻辑抽纯函数并补 10 用例自检 + CI 先测后出包 |
| v420 | — | 修复 v419 引入的 P0 防抖牌永不撤（立牌前移 + 15s 硬上限 + 仅映射设备立牌）；P1 属性规则改看 last_updated；P2 脏键快照合并与 caseMap 命中实体时间戳；P3 时间解析三格式兼容 |
| v419 | — | 结构性修复列表卡片回弹四根因：脏键合并落盘（3.1）+ 重载前先落盘（3.2）+ HA last_changed 判权威（3.4）+ 卡片对账写拦截（3.3）+ CallLog 打点（3.5） |
| v418 | — | HA 回写防抖改为「值追上才撤牌」（30s 硬上限）：修复回前台全量回写（间隔超旧 4s 窗口）把 HA 未收敛旧值刷回导致列表卡片弹回 off、详情页保持 on 的残余问题 |
| v417 | — | 列表与详情页开关状态绑定：移除 digest 自写抑制，状态通知每次都重载并刷新卡片（对齐上游），解决列表开关打开后自动关回、详情页保持打开的问题 |
| v416 | — | 修复状态双真源：writeState 恢复只写 Provider、删除后台镜像写线程，解决列表与详情页开关状态不匹配；v415 的状态镜像两项改动已撤回，其余安全/提示/文档改动保留 |
| v415 | — | 复审修正：allowBackup=false + 脱敏 fail-open 修复（6.1/5.2）；历史 2MB 上限可见提示（5.5）；示例与手册改 haMap 格式（5.4）。状态镜像无条件写 + 移出主线程两项已被 v416 撤回 |
| v414 | — | 复审稳态优化：轮询节流前移（6.6）；HA 离线 3/10/30/60s 指数退避 + 同错流水只记一条（3.2）；writeState 成功同步落镜像消除读写不对称（2.5.4） |
| v413 | — | 状态来源根治：从读取路径彻底移除 state 根兜底分支（v412 的改名补丁无效已删除），state 只认 Provider 与镜像；落盘失败加 30 秒限流日志，MIUI 拦截时有线索可查 |
| v412 | — | 复审修复：停用残留根兜底 state.json（只认 Provider）；落盘只在写入成功时登记指纹；指纹升级为「长度:hashCode」；版本信息同步到 v412 |
| v411 | — | 诊断探针开关：三个探针改为可配，默认开，「更多开关 → 全局开关」可关，重启米家生效 |
| v410 | — | 重构：抽取 HaHttp 统一 HA 请求；手动/对话框同步轮询合并；仓库瘦身（移出 recon、删 stubs/重复技能包、截图重压缩 7.7MB→968KB） |
| v409 | — | 代码审查 P2 修复：HA 写回主线程回调异常兜底；设备归属改用 isOwnDid 避免误伤真设备；状态落盘自写抑制改为内容指纹 |
| v383–v408 | — | Haier 空调 HA 映射与电源/自动风/风速档位修正；小爱语音延时任务（Provider 通道）、消歧默认指令与 Toast 收敛；家庭/房间列表显示全部家庭 |
| v361 | — | 本轮发版：README 按 v361 能力重写，打包 release |
| v359–v360 | — | 长按开锁直通（不再弹「解锁失败」）；开锁后主动上报状态，页面切到「已开锁」 |
| v357–v358 | — | 门锁补齐 0107 读锁信息应答（不再误判未连接）；主动推 8115 锁状态保持订阅一致 |
| v343–v353 | — | 跨家庭真设备读取与家庭选择、共享归属判定、真设备自动抓取、转发种子、绑定真实设备总闸（默认关）、卡顿根治 |
| v339 | — | 发现事件改由应用级 Context 发广播，锚定 SDK 自己的 discover 调用时机 |
| v324–v332 | — | Lumi 门锁添加密码跳「添加成功」、指纹凭证按请求帧回类型、验收页 7 步自动推进、默认用户配置按云端语义应答 |
| v314–v322 | — | 门锁虚拟 BLE 外设应答层、双服务族广播、密码保存走本地云端应答、用户域 02xx 应答 |
| v309–v312 | — | 发现的设备卡片名带 #；门锁安全密码判断层绕过；假设备「本地蓝牙已连接」应答 |
| v303 | — | 官方文档优化点落地：删除同步、房间跟随、本地定时、属性历史、OTA/百科本地、错误码统一、节流 |
| v301–v302 | — | 隐藏滚动条 → 一键体检、诊断包、脱敏导出选择、did 漂移迁移、转发预检、配置 schemaVersion 迁移 |
| v300 | — | 2.0.0 大版本：别名总表按设备顺序逐台换行、三方设备映射「选择真设备」药丸 UI 统一 |
| v202–v206 | — | 多家庭与剪贴板导入导出、HA 桥接 RN 适配、配置/单设备/haMap 导入识别、本地米家语音路线、异构设备「主动下发」转发、流水多进程合并 |
| v201 | — | 自定义设备别名：给设备配多个口语叫法，别名存 voice.json 且重新生成不丢 |
| v198–v200 | — | 语音模糊匹配（同音/中文数字/漏字）+ 保护闸 → 同类设备合并展示 → 语序颠倒容错与同义动词 |
| v196–v197 | — | 修复改名：删掉名字开头的 # 不再被自动纠正加回 → 新设备默认不带 #（后续 v309 统一为带 # 的展示语义） |
| v195 | — | 配置 Provider 加调用方白名单鉴权 → versionCode 集中到 version.properties 并自动进位 |
| v194 | — | 导出调试包令牌打码 → 生成口令表前自动备份旧表 → 补齐 v189–v194 更新日志 |
| v191–v193 | — | 拒绝话术 toast 反馈 → 界面状态修正 → 指令表精简与状态卡版本修正 |
| v189–v190 | — | 可视化指令表 + 重启 toast → 修复小爱进程读不到 HA 配置 |
| v185–v188 | — | 小爱语音 PoC → 模块内自动生成口令表 → 一键重启/剪贴板识别 → 开源署名与作用域更新 |
| v180–v184 | — | 门锁密码绕过探针、模式分发、账号安全密码绕过、门锁拦截 + 扫地机 a64 spec |

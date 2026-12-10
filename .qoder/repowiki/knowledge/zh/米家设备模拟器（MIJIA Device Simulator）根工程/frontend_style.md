## 样式体系概览

本仓库是一个纯 Android 应用，不包含 CSS / SCSS / Tailwind 等 Web 前端资源。UI 外观完全由 `app/src/main/res/` 下的 Android Resource（XML drawable、values、layout）和 `AppCompatActivity` + `Theme.AppCompat.Light` 支撑。

**视觉主题关键词：液态玻璃（Liquid Glass）**
根 theme 文件用中文注释把这套设计命名为「液态玻璃」——半透明白卡片 + 底部雾蓝/雾绿渐变 + 四个软色斑 (`blob_mint` / `blob_blue` / `blob_violet` / `blob_amber`)，控件以圆角药丸、描边白线、内发光构建层次。深色模式不被启用：themes.xml 中明确声明 `parent="Theme.AppCompat.Light"`，并附带注释说明「固定走浅色，不跟系统深色模式翻」，原因是深底会吃掉半透白的通透感，先做对浅色再谈深色。

## 关键资源文件

- `app/src/main/res/values/themes.xml`：`Theme.MijiaSim`（继承 `Theme.AppCompat.Light`）集中注入 `colorPrimary` / `windowBackground` / `textColorPrimary` / `switchStyle` / `actionBarStyle` / `popupMenuStyle` / `alertDialogTheme`；并派生 `Widget.MijiaSim.Switch`、`Widget.MijiaSim.ActionBar`、`TextAppearance.MijiaSim.*`、`ThemeOverlay.MijiaSim.Dialog`、`Widget.MijiaSim.PopupMenu.*`、`Widget.MijiaSim.Button.Pill`、`Widget.MijiaSim.Button.Primary`。
- `app/src/main/res/values/colors.xml`：按语义分组——`accent` / `accent_deep` 主色绿；`type_wifi|ble|mesh|zigbee|gateway|offline|call_set` 接入类型色；`liquid_sky|liquid_mist|liquid_depth`、`blob_*` 背景与色斑；`glass_top/bottom/soft/stroke`、`pill_fill/pressed/disabled`、`glass_input_fill`、`row_fill`、`dialog_fill`、`popup_top/bottom` 各层透明级；`ink` / `ink_muted` / `button_text_disabled` / `glass_divider` 文字与分割级；`switch_track_off/on` / `switch_thumb_off/on` 开关皮肤。
- `app/src/main/res/drawable/`：`bg_liquid.xml`（windowBackground，雾白渐变 + 四团径向色斑 + 底部 45% 渐隐），其余 `bg_glass_card*` / `bg_glass_pill*` / `bg_row_*` / `bg_tab_*` / `bg_seg_*` / `bg_glass_popup` / `bg_glass_dialog` / `bg_glass_input*` / `bg_pill_ripple` 统一实现半透白 + 1dp 白描边 + 99dp 圆角的 shape / selector 组合。
- `app/src/main/res/color/button_text.xml`、`switch_thumb.xml`、`switch_track.xml`、`tab_item_color.xml`：状态列表色。
- `app/src/main/res/layout/`：全部使用 Android XML Layout（`FrameLayout` + `LinearLayout` + 控件 + style 引用）。
- `app/src/main/res/values/dimens.xml`（v502+ 起新增）：公共间距与字号刻度，分为两组命名——`space_2` ~ `space_24`（2dp 步进，单位 dp）、`text_10` ~ `text_24`（1sp 步进，单位 sp）。文件内注释刻意说明：**不一次性替换全部硬编码，只在新改的布局与本次批量对齐处使用，避免无意义的巨量 diff**——这是一种渐进式对齐策略而非硬性迁移约定。

## 架构约定

1. **主题集中在 values，控件皮肤集中在 drawables**。layout 中通过 `style="@style/Widget.MijiaSim.Button.Pill"`、`android:background="@drawable/bg_glass_pill"`、`android:textColor="@color/ink"` 引用资源，不把颜色/尺寸硬编码进 layout（少数例外如搜索框 hint 等）。
2. **透明度分层语义明确**：`glass_top=#E6FFFFFF` / `glass_bottom=#99FFFFFF` / `glass_soft=#66FFFFFF` 区分表层/中层/柔化；弹窗为完全不透明白 `popup_top/#FFFFFFFF`（保证压在列表上可读），编辑页大卡片使用更淡的 `glass_card_faint_top=#A6FFFFFF` / `glass_card_faint_bottom=#3DFFFFFF`。
3. **无障碍对比度被显式考虑**：`colors.xml` 中 `type_wifi` 等接入类型色注明「色值都压过明度，16sp 粗体压在浅色玻璃上也读得清」；`glass_divider=#14000000` 在白色玻璃背景上形成淡墨色发丝线。
4. **无深色适配策略**：主题锁定浅色，window/statusBar/navigationBar 全透明，`windowLightStatusBar=true`、`windowLightNavigationBar=true`，顶栏透明让内容铺满到屏幕边。
5. **Action Bar 压缩与透明化**：`actionBarSize=37dp`（约默认 56dp 的 2/3），内容区省出高度给列表；ActionBar 背景置为 `@android:color:transparent` 且 `elevation=0dp`，标题左缘对齐 `14dp` 与正文一致。
6. **Switch 全局换肤**：在 Theme 里挂一次 `switchStyle=@style/Widget.MijiaSim.Switch`，四个页面的 `SwitchCompat` 自动替换为「浅灰轨道 (`#9ED2D8DD`) + 近白圆点 (`#FFFDFEFE`)」，打开态才亮成主色绿。
7. **药丸按钮需显式清空 tint**：`Widget.MijiaSim.Button.Pill` 中 `backgroundTint/@null` 显式置空，否则父样式 `Widget.AppCompat.Button` 自带的 `?attr/colorButtonNormal` 会把半透白玻璃整个染成实心绿（themes.xml 中有对应中文注释解释这一坑）。
8. **弹出层行为约定**：`Widget.MijiaSim.PopupMenu.Overflow` 设置 `overlapAnchor=false` 与 `dropDownVerticalOffset=6dp`，使三点菜单从 ⋮ 按钮下浮出而非覆盖它。
9. **间距与字号刻度的增量采用约定而非强制约束**：dimens.xml 的注释表明新资源按需引入刻度，历史布局中的硬编码数值保留不动，因此新增布局应优先引用 `@dimen/space_*` 与 `@dimen/text_*`，但现有布局不受此要求驱动去改写。

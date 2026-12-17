# 视觉规范（强制）

这份规范不是建议。`UiDesignSpecTest` 会在每次 `:androidApp:testDebugUnitTest`（CI 同款）里执行，
违反即构建失败。目的是防止「每块单看还行、合起来不协调」再次出现。

## 1. 明度阶梯（最优先）

界面层级靠**明度差**建立，不靠阴影。

| 层级 | Token | 浅色 | 深色 |
| --- | --- | --- | --- |
| 页面 | `C.Bg` | `#DFDDE6` | `#090B0E` |
| 卡片 | `C.Card` | `#FBFAFD` | `#1E232B` |
| 内嵌块 | `C.Tonal` | `#ECE9F2` | `#2B313B` |
| 更深内嵌 | `C.TonalStrong` | `#E2DFE9` | `#353C47` |
| 输入 | `C.Field` | `#FFFFFF` | `#14181F` |

硬性阈值（测试会算 WCAG 对比度）：

- 浅色：卡片/页面 ≥ **1.25:1**；内嵌/卡片 ≥ **1.12:1**
- 深色：卡片/页面 ≥ **1.20:1**；内嵌/卡片 ≥ **1.12:1**
- 正文/卡片 ≥ 7:1，次要文字 ≥ 4.5:1，弱化文字/卡片和内嵌 ≥ 4.5:1
- 主色/主色浅底、成功/成功浅底、危险/危险浅底、提示/提示浅底、警告/警告浅底 ≥ 4.5:1

新增或修改颜色必须同时满足以上阈值。不要用阴影去「补」层级。

**编辑页分组层级**：同一个「触发器 / 条件 / 动作」分组只允许一张白色 `C.Card`。组内条目行保持透明，用 `C.Divider` 的 1dp 分隔线区分；不要再把每条条目做成 `C.Tonal` 内嵌卡。`C.Tonal` 只用于组件图标容器、真正嵌套的块和输入类控件。

**拖动态例外**：拖动中的条目可以临时使用 `C.Card` 实底 + `Corners.Md` 和轻阴影/1dp 描边，表明它已离开列表；Miuix 阴影不超过 3dp，拖拽结束后立即恢复普通行。不得用 18dp 阴影或灰色内嵌卡充当拖拽反馈。

## 2. 圆角

只有三种容器圆角，其余一律胶囊：

- `Corners.Md`（20dp）：行、内嵌块、输入框、小卡片
- `Corners.Card`（28dp）：页面级卡片
- `Corners.Sheet`（32dp）：仅模态面板
- 控件（按钮、chip、开关、图标按钮）用 `Capsule()`

**禁止**：在 `RoundedRectangle(...)` / `RoundedCornerShape(...)` 里写死 `xx.dp`；
禁止新增第四种容器圆角。`Corners.Sm`、`Corners.Input` 已删除。

有机形状（`PolygonShape(Clover4/Cookie9)`）只用于指令图标底，不得用于容器或装饰。

**组件条目图标**：编辑器条目统一使用 34dp `Capsule` + `C.Tonal` 容器，内部 `LineIcon` 20dp；容器尺寸不属于新增圆角 token。列表页卡片图标可以继续使用 46dp 有机底，但条目行不得让图标裸奔。

## 3. 强调色

蓝色（`C.Primary`）只表达三件事：

1. 主操作（运行、创建、确认）
2. 选中态（当前分类、当前导航、开关）
3. 链接

另有一个受控例外：**组件条目的输出变量按钮**使用 `RowIconButton(style = RowIconStyle.PrimarySoft)`（`C.PrimarySoft` 底 + `C.Primary` 图标），作为工具入口；每个条目最多一个，不得扩散到其他行内图标。

其余一律中性：

- 行内图标：`C.OnSurfaceVar`（禁用态 `C.Muted`）
- 普通/次级按钮胶囊：`C.Tonal` 底 + `C.OnSurface` 字（`EditorPill`、`StatusPillButton(primary = false)`）
- 危险操作按钮/文案：`C.BadSoft` 底 + `C.Bad` 字（二次确认激活态 `C.Bad` 底 + `C.OnPrimary` 字），仅用于不可逆清除/删除动作；空数据时置灰禁用，**禁止用 `C.Primary` 蓝色承载危险操作**
- 行内删除：统一 `DeleteItemButton`（内部 `RowIconButton(Ic.TrashMin)`）：`C.Tonal` 底 + `C.OnSurfaceVar` 图标、禁用 `C.Muted`；危险红只出现在菜单项、确认对话框和 `EditorPill(danger = true)` / `EditorPrimaryPill(danger = true)`；**禁止用 `Ic.Close` 承担删除语义**
- 状态色（成功/危险/警告）只用于真实状态，不用于装饰；**纯只读已达标状态（「已授予」「已允许」）使用 `LineIcon(Ic.Check, C.GoodText, 16.dp)` + 文字展示，不得包成可点击样式的胶囊按钮**

基线禁止增加 `primaryIcon`（`LineIcon(..., C.Primary`）数量；输出变量按钮的例外已计入基线，不能再用它扩大其它行内图标。

## 4. 玻璃

`drawBackdrop(...)` 只允许出现在浮动层：导航、顶栏、面板、菜单、浮动按钮。
内容卡片必须不透明。允许的文件白名单在 `UiDesignSpecTest.GLASS_FILES`，新增需评审。

所有玻璃表面必须调用 `glassEffects(...)`，不要在调用点直接写 `vibrancy/blur/lens`：

- 顺序固定为 `色控 → 模糊 → 颗粒 → 折射`（库要求 color filter ⇒ blur ⇒ lens）。
- 参数只从 `GlassTokens` 取，新增档位要先加 token。
- 折射默认开启色散；矩形之类的非圆角形状必须传 `lensEnabled = false`（否则 lens 会抛异常）。
- 高光分级：`GlassHighlight.Panel`（大面，Ambient）、`Chrome`（菜单/条）、`Control`（小控件）、`Flat`（凹陷）。
- 内阴影分级：`glassInnerPanel()` / `glassInnerControl()`，随主题变化。
- 颗粒由内置 AGSL 噪点着色器提供，幅度在 `GlassTokens.Grain`，静态噪点，不要改成逐帧变化。

### 玻璃控件

- 参数滑块用 `LiquidSlider`（替换普通 Slider / 自绘滑条），分段选择用 `GlassSegmented`。
- 两者都从 `LocalGlassBackdrop` 取背板；为 null 时会退化为不透明控件，因此不要在无宿主的地方硬编码 `drawBackdrop`。
- 面板通过 `exportedBackdrop` 导出自身表面，内部控件拿到的是「页面 + 面板」的组合背板。

### 旧系统降级

- `RenderEffect` 需要 Android 12，`RuntimeShader`（折射/色散/高光/颗粒）需要 Android 13。
- 所有玻璃填充必须经过 `glassFill(color)`：不支持特效时自动提升到 92% 不透明度。
- 玻璃表面加 `glassFallbackRim(shape)`，不支持特效时补 1px 边线，避免只剩一块透明矩形。
- 折射参数有硬上限（由 `GlassTokens` 测试强制）：高度 ≤ 最小圆角，强度 ≤ 控件高度。

## 5. 字号与间距

- 字号只能用 `Type.*`；禁止新增 `xx.sp`（`lineHeight` 同理）。**自动强制**。
- 间距走 8dp 网格：4/8/12/16/24；历史遗留的 6/10/14/18 只允许减少。**靠评审**（未纳入自动检查）。
- 全局紧凑密度（`Tokens.kt` 的 `Compact`，所有页面默认）：页边距 `PageInset`（Miuix 12 / 玻璃 16）、段间距 `SectionGap=8`、卡片内边距 `CardPadding=12`、卡片/列表间距 `CardGap=8`、设置行 `RowMinHeight=52` / `RowVertical=8`、分组标题 top `4/10` + bottom `2`、脚注垂直 `8`、列表卡图标底座 `38`、空态图标底座 `44`、分割线起点 `50/56`。页面不得另写一套 `16/20` 局部 inset。
- 编辑页分组卡使用 `Compact.CardPadding`（12dp）内边距；组内条目行使用 10dp 水平 / 8dp 垂直内边距，条目之间只放 1dp `C.Divider`，不再额外留 8dp 卡片间距。Miuix 模式也按此节奏。
- 字重只用 `Normal` 与 `SemiBold`；标题可用 `Bold`，正文不要 Bold。**靠评审**。

## 6. 图标

- 尺寸只允许 16、20、24dp，按角色选值，禁止在调用点手写其它尺寸（12/13/14/15/17/18/22/34/36/38 等）：
  - 16dp：胶囊/标签/状态徽标辅助图形、字段内清除（`InlineClearButton`）；
  - 20dp：`RowIconButton`、`EditorPill` / `EditorAddButton` / `PrimaryButton` 内图标、菜单项图标；
  - 24dp：`TopBarIconButton` 与页面级大图标（空态/加载/引擎主控）。
- 共享 token 与组件：`ActionGlyph`（20dp）、`TopBarGlyph`（24dp）、`InlineClearButton`（ClearGlyph 16dp）；新增交互图标必须复用 `ActionButtons.kt` / `EditorGlassPanels.kt` / `TopBar.kt` 的既有入口，不在调用点写字面量。
- 语义固定：`Ic.TrashMin`=删除实体/条目，`Ic.Close`=关闭/取消/清除，`Ic.Plus`/`Ic.Minus`=增/减，排序只用 `Ic.ChevronUp`（下移 `rotate(180f)`），`Ic.Check`=完成编辑。禁止用字符 `＋`、`+`、`－`、`×`、`›` 掩饰图标。
- 图标颜色遵循第 3 节。
- 新增图标必须补 `editorLabel`（穷举 `when` 会强制你补）。

### 6.1 按钮角色与唯一实现（强制）

| 角色 | 唯一组件 | MIUIX | 玻璃 | 尺寸 | 图标 | 用途 |
| --- | --- | --- | --- | --- | --- | --- |
| 文本胶囊 | `EditorPill` | Miuix `Button` | 透明 / `C.Tonal` 胶囊 | 触达高 ≥48dp | `Ic?` 20dp | 普通次级操作 |
| 主操作 | `EditorPrimaryPill` / `PrimaryButton` | Miuix `Button` | 主色胶囊 | 触达高 ≥48dp | `Ic?` 20dp | 面板唯一蓝色 CTA |
| 新增/添加 | `EditorAddButton` | Miuix `Button` | 胶囊 | 触达高 ≥48dp | 强制 `Ic.Plus` 20dp | 列表/条件添加 |
| 行内图标 | `RowIconButton` | Miuix `IconButton` | 40dp 触达 + 32dp 圆底 | 40dp 触达 / 32dp 视觉 / 20dp 字形 | 任意 | 行内工具动作 |
| 轻量文字动作 | `InlineTextAction` | Miuix `TextButton` / `Button` | `Row + editorAction`，透明/卡片/筛选/反色胶囊 | 40dp 触达，16dp 图标，13sp Label | `Ic?` 16dp（Link 用 ChevronRight） | 行内链接、全文、新建分类、仅已开启；禁止裸 `Box + 文本 + pressable` |
| 字段清除 | `InlineClearButton` | `RowIconButton` | 同上 | 40dp / 32dp / 16dp Close | `Ic.Close` | 输入框尾清除 |
| 行内删除 | `DeleteItemButton` | `RowIconButton` | 同上 | 40dp / 32dp / 20dp | `Ic.TrashMin` | 删除条目/条件/分支 |
| 顶栏图标 | `TopBarIconButton` | Miuix `IconButton` | 玻璃按钮 | 48dp 触达 / 24dp 图标 | 任意 | 页头/顶栏操作 |
| 顶栏文字 | `TopBarTextButton` | Miuix `Button` | 玻璃胶囊 | 48dp 触达 / 24dp 图标 | `Ic?` | 页头文字操作 |

- MIUIX 必须落到 Miuix `Button` / `IconButton`；玻璃分支由共享 primitive 的 `editorAction` 提供按钮角色与语义标签。
- 禁止页面内新建 `Box + clickable/pressable + LineIcon` 的私有按钮；确需新角色时先改本规范，并只在 `ActionButtons.kt` / `EditorGlassPanels.kt` / `TopBar.kt` 增加唯一实现。
- 触达是硬下限：`RowIconButton` 40dp、`TopBarIconButton` 48dp、`EditorPill*` / `EditorAddButton` 高 ≥48dp；视觉圆底 32dp 只是外观，不得缩小触达。
- `EditorAddButton` 文本禁止再写 `+` / `＋`；`StatusPillButton` 仅作状态/权限动作，`EditorRunButton`、`ExecButton`、`ToolbarChip` / `ToolbarIconChip` 是稠密工作台专用按钮例外，不在普通编辑器行内使用。
- 列表操作范式：新增=`EditorAddButton`，行内图标=`RowIconButton`，删除=`DeleteItemButton`，上下移=`RowIconButton(Ic.ChevronUp, rotateDeg = 180f)`，步进=`RowIconButton(Ic.Minus / Ic.Plus)`，布尔启停=`LiquidToggle` / `Switch` 而不是文字按钮。
- 列表排序：编辑器列表与悬浮工具按钮/按钮内单击、长按任务列表统一用 `DragReorderColumn` 支持**整行长按拖动**，不新增拖拽把手；松手后才提交一次顺序变更并持久化，拖动期间禁用该行输出/删除按钮，页面滚动用 `rememberEditorAutoScroll` 在视口上下 72dp 自动滚动。拖起行顶部画 2dp 主色插入线，命中位置按邻居行高 + 间距的半程切换；已支持拖动排序的悬浮工具按钮/任务列表移除重复的「上移/下移」图标按钮，只保留删除。

## 7. 双 UI（液态玻璃 / Miuix）

设置 → 外观 → 界面风格 可以切换两套外观，切换立即生效并持久化。
**默认是 Miuix**：没有保存过选择的用户（包括升级上来的旧安装）启动后进入 Miuix；
显式选过玻璃模式的用户保持玻璃模式。

- **玻璃模式**：采用第 1–6 节的全部规则（明度阶梯、玻璃、色散、颗粒等）；设置页及全部子页（`pageKey >= 30`）跳过 `AmbientBackground` 环境光斑以保证列表文字对比度。
- **Miuix 模式**：引入 `top.yukonga.miuix.kmp:miuix-ui` 与 `miuix-preference`（`0.9.5-rc05`），使用扁平通栏、系统化排版与原生控件；`glassEffects` 自动跳过渲染特效，`glassFill` 返回不透明填充，环境色斑关闭。

组件通过 `AppStyle.current` 分流，同一份布局渲染两种 primitive：

| 能力 | 玻璃 | Miuix（默认） |
| --- | --- | --- |
| 通用卡片（概览 / 指令 / 编辑器） | `PressCard` 自绘 | `Card` |
| 设置页容器（`GroupCard` / `NoteCard`） | **纯平通栏 `Column` + 内缩分割线 / 无框脚注** | **纯平通栏 `Column` + 内缩分割线 / 无框脚注** |
| 开关 | `LiquidToggle` | `Switch` |
| 滑块 | `LiquidSlider` | `Slider` |
| 按钮 | `EditorPill` / `EditorAddButton` / `EditorPrimaryPill` / `PrimaryButton` / `RowIconButton` / `DeleteItemButton` / `TopBarIconButton` / `TopBarTextButton` | Miuix `Button` / `IconButton` |
| 设置行 / 摘要行 | `ListRow` 自绘（`trailing != null` 时 `pressable` 仅绑左侧内容，防与开关双触发） | `BasicComponent` |
| 选项选择器（策略/枚举） | `GlassSegmented` | `WindowSpinnerPreference` / `WindowDropdownPreference` |
| 轻量页签切换 | `GlassSegmented` | `TabRow`（含 3dp 内轨背景防同色融合） |
| 底部导航 | `LiquidBottomTabs`（低高度底部渐隐 `navBottom + 96.dp`，内容留白 `navBottom + 116.dp`） | 原生悬浮 Dock `FloatingNavigationBar` + `FloatingNavigationBarItem`（居中胶囊、纯图标、`showDivider = dark` 深色描边；**禁止叠画底部渐隐遮罩**） |
| 顶部工具条 | 折叠玻璃顶栏 + `LiquidButton` 胶囊 | 原生 `SmallTopAppBar` + `MiuixScrollBehavior`；外层固定测量高度（`statusTop + 52.dp`）以 `graphicsLayer` 上滑收起，状态栏区域以 `C.Bg` 保护带隔离；与悬浮 Dock 共用 `chromeVisible` 显隐状态 |
| 滚动回弹与触觉 | 普通 `verticalScroll` | `scrollEndHaptic()` + `overScrollVertical()` 联动 `MiuixScrollBehavior` |
| 应用内即时提示 | 根部 `AppSnackbarOverlay` 胶囊浮条（统一 `AppFeedback.show`，防重复连点） | 根部 Miuix `SnackbarHost`（统一 `AppFeedback.show`，禁止 UI 层直接调 `Toast.makeText`） |
| 输入框 | 自绘 `C.Field` + `1dp C.Divider` 容器 + `BasicTextField` | `MiuixTextField`（`TextFieldState`） |
| 面板 / 菜单 / 浮条 | `drawBackdrop` 玻璃表面 | 不透明 `Card` / 常驻组合 `WindowDialog(show = ...)` + `ActiveAppOverlay` 互斥弹层 |

新增共享组件时必须同时提供两种渲染分支；玻璃规范只约束玻璃分支。
Miuix 模式下的颜色、圆角由 `MiuixLightPalette` / `MiuixDarkPalette` 与 `Corners` 动态提供。
顶栏与行内图标尺寸在两种风格下相同（24dp / 20dp）。

### Miuix 与双风格安全区约束

Miuix 是扁平设计，靠分割线和原生控件层级区分区域，因此：

- **豁免第 1 节的明度阶梯阈值**（卡片/页面 ≥1.25 等）：Miuix 卡片与页面的实际对比度约 1.1:1。
  正文、次要文字、危险色等文本对比度仍然适用。
- **主色改用 `#0965CC`**（深色模式 `#5B9DFF`），使主色按钮上的白字达到 4.5:1；Miuix 默认的
  `#3482FF` 只有约 3.6:1。
- **`footnote2` 提升到 12sp**：Miuix 默认 11sp 低于第 5 节的中文可读性下限。
- **间距允许 12dp**：Miuix 的 `SmallTitle` + `Card` 组合使用 12/16dp，其余仍走 8dp 网格。
- **不建立 backdrop 录制层**：Miuix 模式不执行 `drawBackdrop` / `layerBackdrop`，顶栏、菜单、
  弹层使用原生组件，`glassEffects` 的提前返回只作为玻璃分支的兜底。
- **Miuix 悬浮 Dock 禁止叠画底部渐隐遮罩**：仅玻璃模式浮动胶囊底栏在底部绘制低高度渐隐遮罩（`navBottom + 96.dp`），同时 `PageColumn` 底部留白为 `navBottom + 116.dp`；Miuix 使用原生 `FloatingNavigationBar` 居中悬浮 Dock（背景延伸至其后方），严禁叠画渐隐白雾导致页面末行发灰像被禁用；浅色以白胶囊 + 10dp 软阴影保持通透，深色通过 `showDivider = dark` 显示原生 0.75dp `dividerLine` 超椭圆描边。
- **玻璃模式设置页无光斑且高对比**：`pageKey >= 30` 时关闭 `AmbientBackground`；玻璃 `ListRow` 副标题使用 `C.OnSurfaceVar`（禁止使用低对比 `C.Muted`）；当行尾含 `LiquidToggle` 或 `StatusPillButton` 时，`Modifier.pressable` 仅挂在左侧内容区，防止点按开关触发双切换。
- **优先原生 Preference 列表而非堆叠 `TabRow`**：多个策略/枚举选项位于同一张卡片内时，Miuix 分支使用 `WindowSpinnerPreference`（带选项副标题说明）或 `WindowDropdownPreference`（简洁列表），并由 `HorizontalDivider` 分隔；外层须有 `MiuixTheme` + `Scaffold` / 弹层宿主承接窗口浮层。
- **不做 Monet 动态取色覆盖 `C.*`**：系统壁纸取色无法保证第 1 节的明度阶梯与 WCAG 对比度阈值。
- **系统返回**：保留平台预测性返回（Predictive Back）与 Compose `BackHandler`；禁止自定义拦截系统边缘手势。
- **单根 `MiuixTheme` 与统一 `AppFeedback` 提示通道**：`App.kt` 最外层通过 `AppThemeRoot` 单次包裹 `MiuixTheme`（覆盖授权绕道页与主壳）；所有 UI 层即时反馈统一经 `AppFeedback.show(...)` 注入根级 `AppSnackbarOverlay`（Miuix 走 `SnackbarHost`，1200ms 同文案防连点去重），禁止 UI 页面直接调用 `Toast.makeText`。
- `MiuixTheme` 的配色由同一份调色板派生（`miuixColorScheme`），组件与 `C.*` 不再各用一套颜色。
- **UI 单测隔离**：`androidApp` 的 Compose UI 单测使用 `forkEvery = 1` 防止双风格全局状态串扰。

## 8. 强制执行与基线

`UiDesignSpecTest` 扫描 `androidApp/src/main/java/com/flowglass/demo/ui/*.kt`（`Tokens.kt` 除外）以及全局浮窗 `system/clipboard/ClipboardOverlayScreen.kt`、`ClipboardOverlay.kt`：

| 规则 | 含义 | 状态 |
| --- | --- | --- |
| `rawColor` | `Color(0x...)` 只能出现在 `Tokens.kt` | 强制 |
| `rawRadius` | 圆角不得写死 dp | 强制 |
| `hardcodedSp` | 字号不得写死 sp | 强制（基线冻结） |
| `iconSize` | `LineIcon` 尺寸必须在 16/20/24 | 强制（基线清零） |
| `primaryIcon` | 行内图标不得新增主色用法 | 强制（基线冻结） |
| `rawGlassEffect` | 玻璃参数只能出现在 `GlassTheme.kt` | 强制 |
| `legacyButton` | 禁止已删除的私有图标按钮 API 回流（`EditorIconButton` 等） | 强制 |
| 明度阶梯 / 文本对比 | 第 1 节的所有比值 | 强制（数值断言） |
| 玻璃白名单 | 只有浮动层可以 `drawBackdrop` | 强制 |
| 页头 | 详情页统一 `DetailTopBar`；页头行与内容同为 16dp 内边距；标题只用 `Type.Title` | 强制（`TopBarLayoutTest` + 评审） |

历史债冻结在 `.github/ui-design-baseline.json`：只允许持平或减少。
确实要调整时：

```bash
# 先改代码，再重算基线，然后人工检查 diff
FLOWGLASS_UI_BASELINE_UPDATE=1 ./gradlew --no-configuration-cache :androidApp:testDebugUnitTest --tests "com.flowglass.demo.design.UiDesignSpecTest"
```

Windows PowerShell:

```powershell
$env:FLOWGLASS_UI_BASELINE_UPDATE="1"; ./gradlew --no-configuration-cache :androidApp:testDebugUnitTest --tests "com.flowglass.demo.design.UiDesignSpecTest"
Remove-Item Env:FLOWGLASS_UI_BASELINE_UPDATE
```

基线数字变大必须在 PR 里说明理由；`rawColor`、`rawRadius` 和玻璃白名单应当保持为零/不扩张。

## 9. 页头与标题

页头只有两类，不得混用：

| 页面 | 组件 | 结构 |
| --- | --- | --- |
| 根页面（底部导航的四个主页） | `SmallTopAppBar`（Miuix） / `LargePageHeader`（玻璃） | 无返回；标题 `Type.Title` 20sp（不再是 28/32sp 大标题）；左右 `Compact.PageInset`，顶部 statusTop + `Compact.SectionGap` |
| 详情页（任何带返回的页面：指令编辑、块页、参数页、输出页、选择器、执行记录、执行日志、代码帮助、脚本编辑、设置子页、权限页） | `DetailTopBar` | 48dp 行高；左侧返回按钮（44dp 可视 / 48dp 触摸）；标题左对齐 `Type.Title` 20sp Bold；可选副标题 `Type.Caption`；尾部操作使用 `TopBarIconButton` / `TopBarTextButton` |

`TopBarIconButton` 图标 24dp（MIUIX/玻璃一致），触达 48dp。

- 详情页页头整行左右内边距统一为 `TopBarPageInset`（跟随 `Compact.PageInset`：Miuix 12dp / 玻璃 16dp），顶部统一 `Compact.SectionGap`。页面 Column 已经使用 `Compact.PageInset` 时，页头不要再重复加内边距。
- 标题必须留在页头行内并垂直居中。禁止在页头下方再画第二行标题，也禁止把标题改成居中或移到按钮行之外。
- **禁止与顶栏重复的首分组标题**：当 `DetailTopBar` 已展示页面名称时（如「主题」「界面风格」「备份与恢复」「应用调试」等），页面正文首个 `GroupTitle` 禁止与顶栏同名。
- **入口行名与子页顶栏一致**：入口行标题必须与进入后的 `SettingsPage.title()` / `titleOf()` 一致（如设置页入口「主题」对应顶栏「主题」）。
- **禁止底部堆叠返回按钮**：二/三级页面统一由 `DetailTopBar` 左上角 `<` 与系统返回键逐级回退（`SettingsPage.parentOf()`），禁止在正文底部另放「返回…」主按钮。
- 标题字号：根页/详情页统一 `Type.Title` 20sp；页头里不允许写死 `sp`。
- 页头背景跟随页面 `C.Bg`；详情页页头不使用玻璃。玻璃只出现在根页面滚动折叠后的顶栏，或面板/弹层自己的 `SheetTopBar`。
- 面板与弹层用 `SheetTopBar`（标题在左、关闭在右、`Ic.Close` + 「关闭」），不属于页面页头，也不要求返回按钮。
- 尾部可以有多个操作（例如脚本页的帮助、运行、完成），统一 48dp 触摸高度，按从左到右的重要性排列。
- `TopBar.kt` 的 `TopBarControlVisual`（44dp）、`TopBarControlTouch`（48dp）、`TopBarPageInset`（跟随 `Compact.PageInset`）是唯一来源，由 `TopBarLayoutTest` 断言，不得在页面里另写一套尺寸。
- **Miuix 主壳顶栏联动滚动显隐**：根页与设置子页的 `SmallTopAppBar` 与悬浮 Dock 共用 `chromeVisible`，仅在实际向下滚动且 `currentScroll.value > 24.dp` 时收起；向上回滑、惯性/程序化回到顶部、切换根页或设置子页时立即浮回。收起时外层保留 `statusTop + 52.dp` 固定测量高度避免列表跳动，标题行以 `graphicsLayer { translationY = -topBarHide * 52.dp.toPx(); alpha = 1f - topBarHide }` 滑入并裁切在状态栏下沿，隐藏后原区域点击须穿透到下方列表行；最上层保留 `statusTop` 高度的 `C.Bg` 状态栏衬底，列表文字不得与系统状态栏图标重叠。搜索框打开（`state.query != null`）或新建/模板等浮层打开（`activeOverlay != null`）时强制锁定顶栏可见；不可滚动的短页不得因误触滑动隐藏顶栏或底栏。独立授权绕道页、指令编辑页等详情页顶栏保持常驻。

## 10. 关键页面排版约定

- **概览页（`HomeScreen.kt`）**：状态主卡内三列指标采用 `Modifier.weight(1f)` 等宽分布，删除无信息增量的装饰徽章；「常用一键指令」在 0 条数据时隐藏右上「全部 >」，仅显示空态引导。
- **指令列表页（`CommandList.kt`）**：当指令总数为 0 时隐藏「共 0 条 / 仅已开启」零计数筛选行，保留分组栏、右上「＋」菜单与中心空态引导。指令卡片只显示图标、标题和最多 1 行描述，不再显示 `cmd.meta`（「任务 N 项」）或「上次 …」元信息行；数据字段保留，仅移除列表卡展示。
- **指令编辑页（`CommandEditor.kt` / `CommandEditorPolicies.kt`）**：
  - Miuix 下使用 `miuix-preference` 的 `WindowSpinnerPreference`、`WindowDropdownPreference` 与 `BasicComponent`（替代纵向堆叠多个 `TabRow`）；
  - 规则名输入框位于顶部独立行，支持空标题占位与清除；
  - 「自动监听」卡片标题固定为「自动监听」，开关状态与说明放副标题，仅开启时显示高亮 `ListenStatePill`；
  - 顶栏右侧仅保留「更多（…）」入口（内含「流程大纲」等指令级操作）；「运行」按钮位于任务卡片标题行（「添加」旁），在任务为空时以 `C.Tonal` 底 + `C.Muted` 字弱化呈现、点击弹「请先添加至少一个任务后再运行」提示，有任务时一键执行/停止全部任务；点击单个任务动作左侧图标弹出的悬浮菜单首位提供「运行此动作」，支持以规则上下文单独调试该步骤（停用步骤临时执行一次不改启停态）；
  - 触发器 / 条件 / 任务分组在数量为 0 时隐藏冗余 `0` 计数；
  - 次要规则策略（运行侧、触发匹配、重复触发策略）默认收起在「进阶选项」卡片内，摘要行使用带标签格式（`执行：… · 触发：… · 冲突：…`）；
  - 组件行图标采用 `C.OnSurfaceVar`（不把非主操作图标全部染成主色）。
- **代码编辑器（脚本 / Shell / Java）**：统一使用 `Sora Editor 0.24.7` + 纯 Java `Joni` TextMate（`SoraEditorHost` + `SoraThemeBridge` 随 `C.*` 同步深浅色，**禁止引入 `oniguruma-native`** 避免长脚本文本原生线程栈溢出）。页面由 `DetailTopBar`（简短不截断副标题 + 帮助/运行/完成）+ 单张 `C.Card` 工作台（精简工具条 + 代码区）+ 紧贴底部的快捷符号条构成；高频动作（如「插入变量」）固定在快捷符号条首位，不在页面底部堆叠冗余按钮栏。

## 11. 设置页纯平通栏架构与菜单规范

整个设置体系（设置首页、全部设置子页、日志中心及子页、编辑器「去授权」打开的权限页）统一由 `PageColumn(flat = page >= 30)` 驱动，遵循**纯平通栏列表（彻底去卡片）**原则：

- **视觉结构**：
  - 禁止白色圆角卡片（`Card` / 卡片式 `GroupCard`）、顶部 `StatusCard` 仪表盘与灰底 `NoteCard`；
  - `GroupCard` 渲染为全宽透明 `Column`，行间用 `1.dp` 内缩分割线（`padding(horizontal = 20.dp)`）；
  - `GroupTitle` 统一使用 `C.OnSurfaceVar` 保持清晰层级；
  - `NoteCard` 渲染为底部无背景无边框的说明段落，多条要点使用 `• ` 分条换行，避免粘连成大段灰字。
- **权威目录树**：
  - **系统**：
    - `运行环境`（`SettingsPage.Runtime`）：二级入口「权限管理」「Root 与 LSPosed」；直接展平 4 项后台保活（忽略电池优化、允许后台运行、自启动管理、锁定最近任务）与执行层级；
    - `无障碍管理`（`SettingsPage.Accessibility`）：一级独立入口，不嵌套在「运行环境」内；含「保活状态」（本应用未开启时内联「快速启用本应用无障碍」）、「已安装的无障碍服务」与「Root 兜底模块」。
  - **功能设置**：
    - `边缘手势`（`SettingsPage.Gesture`）：滑块标题与说明标明数值范围（`2%–15%`、`25%–100%`），文案去技术黑话；
    - `全局剪贴板`（`SettingsPage.Clipboard`）：默认自动去重不设开关；分「记录」「存储」「显示」三组；
    - `快捷磁贴`（`SettingsPage.QuickTiles` → `SettingsPage.QuickTileEditor`）：支持 9 个独立磁贴槽位（1–3 默认启用，4–9 按需启用并同步 `PackageManager` 组件态）；一级页提供控制中心横向预览条与纯平槽位列表（Android 13+ 支持一键调用系统原生弹窗添加到控制中心）；二级编辑页在 Miuix 与液态玻璃双风格下统一弹窗选择器，支持双态实时预览、自动保存带清除键的描边输入框（名称与 Android 10+ 副标题）、`IconPickerDialog` 自定义单色图标、点击自动翻转高亮布尔变量及悬空引用告警；
    - `快捷面板`（`SettingsPage.QuickPanels` → `SettingsPage.QuickPanelEditor`）：支持多预设、2×2/3×3/4×4/5×5 网格、自定义面板与格子 ICON/名称、槽位绑定一键指令、默认屏幕中下 `(50%, 78%)` 且支持拖动/滑块自定义位置、外观跟随主题、点击默认自动关闭；由 `action.quick_panel` 动作唤出；区别于任务流动态动作 `action.show_floating_tool` / `action.close_floating_tool`（按标签 ID 管理、可拖动、支持上下文变量及按钮独立单击/长按任务，配置内嵌在任务动作编辑页 `FloatingToolEditorPage`）。
  - **数据与日志**：
    - `变量`（`SettingsPage.Variables`）：顶行「自定义变量 + 新建」不重复文案；变量类型用胶囊 `BadgePill` 展示；分组顺序固定为 `系统环境`、`内置变量`、`输出变量`、`局部变量`、`全局变量`；系统环境与内置/输出只读，系统环境 token 显示为 `{env.名字}`，内置仅 `{上一步结果}`；插入变量弹窗保持当前居中窗口（不全屏），顶部标签页单行可横滑切换非空分类，列表限制在窗口可用高度内独立滚动，底部取消固定可达；
    - `日志记录`（`SettingsPage.Logs`）：**唯一总开关「启用日志记录」** + 「管理」「分类日志」两段；子页 `LogTrace` → `LogTraceDetail` 与 `LogChannel` 均走原生 `DetailTopBar` 逐级返回（详见 `docs/logging-architecture.md`）；
    - `备份与恢复`（`SettingsPage.Backup`）：拆为「备份与导入」（导出完整备份、从文件导入指令、从剪贴板导入指令）与「恢复」（从备份恢复、选择恢复前自动副本）两组，恢复行须说明会覆盖当前数据并先留安全副本。
  - **外观**：`界面风格`（`SettingsPage.UiStyle`）、`主题`（`SettingsPage.Theme`）。
  - **关于**：`版本`、`开源组件`（`SettingsPage.Licenses` → `SettingsPage.LicenseDetail`）。
- **极简开关原则**：
  - 默认常驻或行为由勾选列表唯一决定的能力不设冗余开关（前台服务保活默认常驻、剪贴板自动去重、无障碍保活直接由服务勾选列表决定、LSPosed 钩子由模块作用域自动生效）；
  - 日志系统仅保留唯一总开关「启用日志记录」，不设分通道开关或请求头/正文开关。

## 12. 空态、状态表达与表单控件规范

- **空态引导（`EmptyState`）**：主 CTA 一律采用实心主色胶囊（`C.Primary` 底 + `C.OnPrimary` 字），紧凑纵向间距，确保空屏视觉焦点高于上方筛选芯片。
- **纯平页复选框（`SelectionMark`）**：在纯平背景（`C.Bg`）上渲染未勾选态时，**必须**绘制清晰描边（`1.5.dp`，`C.OnSurfaceVar.copy(alpha = 0.55f)` + `C.Field` 底），避免未勾选框与背景融合隐身；勾选态使用 `C.Primary` 实心圆 + `Ic.Check`。
- **纯平页文本输入**：纯平列表内的单行输入（如「磁贴名称」）必须带明确视觉边界（`C.Field` 实底 + `Corners.Md` + `1.dp` `C.Divider` 描边），禁止无边框悬浮占位文字。
- **字段内清除**：一律 `InlineClearButton`（40dp 触达、32dp 视觉圆底、16dp `Ic.Close` 字形）；`StatusPillButton` 不作为普通行内操作按钮。
- **状态与操作分层**：
  - 必需权限缺失使用 `StatusPillButton(primary = true)` + 汇总 `C.WarnText` 高亮「缺 N 项必需」；可选权限缺失使用 `StatusPillButton(primary = false)`；已授予/已允许一律使用绿色对勾 + 文字（非按钮形态）。
  - 不可逆清空操作（清空剪贴板、清空全部日志）使用危险红（`StatusPillButton(danger = true)` 或 `valueColor = C.Bad`），数据为空时置灰禁用或配合二次确认。
- **真实可读的空值与环境文案**：禁止暴露裸英文 `unknown` 或无语义 `—`——未识别厂商时隐藏厂商值；未安装 Root 管理器时显示「未安装」+ 次级「重新检测」；无系统跳转入口的手工项明确标注「手动操作」；列表副标题与状态列不得重复同一状态词（如不同时出现「未启用」与「等待开启」）。

## 13. 动效

动效规范独立维护于 [`docs/uiux-motion.md`](uiux-motion.md)（规范文本已按 Miuix `0.9.5-rc05` 的 `miuix-guidelines` / `miuix-components` 审核，P0/P1 静态整改与自动门禁已补，尚待真机复审），审核清单与整改记录见 [`docs/uiux-motion-audit.md`](uiux-motion-audit.md)。本章只保留与视觉规范交叉的入口，详细规则不在此重复。

- **Miuix 默认分支**：`MUST` 使用原生组件动效（`WindowDialog` / `OverlayDialog`、`WindowBottomSheet` / `OverlayBottomSheet`、`*DropdownMenu` / `*ListPopup`、`NavigationBarItem` / `FloatingNavigationBar` / `FloatingNavigationBarItem`），弹窗/弹层/菜单在 `show = false` 时保持组合直到退场完成；禁止 `if (show) Dialog` 或 `if (!show) return` 截断退场。
- **同级页切换**：`3+` 个同级页（本项目底部 4 个标签）直接切换；只有 `2` 页关系允许约 `300 ms` 的 `EaseInOut` 平移，并共用单一选中协调者；不得让所有同级页共用一套自定义横滑淡入淡出。
- **玻璃模式**：允许 §1–6 的玻璃品牌外观与自定义动效，但必须使用共享令牌/已登记例外，并受活跃可见性与低动效门控；装饰性动效不得进入 Miuix 分支。
- **长按拖动排序**：沿用 §6.1 的 `DragReorderColumn` 契约（整行长按、无把手、2dp 主色插入线、邻居半行阈值、松手一次提交、边缘自动滚动）；已支持拖动的列表不再重复显示上移/下移箭头。
- **审核/审批状态**：规范文本有条件通过；P0/P1 静态整改与自动门禁已补，真机/模拟器视觉与帧率复审通过前不得宣称动效合规，复审通过后更新 `docs/uiux-motion.md` 的审批记录与 [`uiux-motion-audit.md`](uiux-motion-audit.md)。

## 14. 全局浮窗与独立覆盖窗

全局覆盖窗（如全局剪贴板 `ClipboardOverlay`）运行在页面树之外，由 `WindowManager` 承载 `ComposeView`；其内部界面与页面同级受本规范约束。

- **Miuix 宿主**：Miuix 分支必须在覆盖窗根部使用单一 `MiuixTheme` + `MiuixScaffold`，底部面板用 `OverlayBottomSheet`，详情/确认用 `OverlayDialog`。不得在覆盖窗 ComposeView 中再创建平台 `Dialog`，也不得用自绘遮罩、拖拽头部或 `BackHandler` 替代 Miuix 宿主；返回、预测性返回与外部点击由 `Overlay*` 的 `onDismissRequest` 统一处理。覆盖窗 ComposeView 使用 application context，必须额外通过 `CompositionLocalProvider(LocalNavigationEventDispatcherOwner provides owner)`（`OverlayNavigationOwnerProvider`）提供 `NavigationEventDispatcherOwner`，否则 Miuix `NavigationBackHandler` 在组合时抛 `No NavigationEventDispatcher was provided via LocalNavigationEventDispatcherOwner`；平台返回必须转发到 `DirectNavigationEventInput`，无原生处理器时由 `NavigationEventDispatcher` 的 fallback 回到 `OnBackPressedDispatcher`。
- **窗口生命周期**：关闭动作只置面板 `show = false`，等待 `onDismissFinished` 后才 `WindowManager.removeView` 并销毁窗口 lifecycle；窗口保留兜底清理超时，避免 Compose 异常导致覆盖层常驻。`onClose` 对界面是关闭请求，不得直接移除视图。
- **安全区与系统栏**：覆盖窗保留全屏透明窗口以绘制遮罩，但 Miuix 分支只使用 `OverlayBottomSheet` 的默认安全区与 IME 处理，不再叠加 `navigationBarsPadding()` / `imePadding()`；`layoutInDisplayCutoutMode` 必须与宿主安全区一致。窗口附加时按覆盖层主题设置状态栏/导航栏图标明暗；状态栏位于遮罩上，导航栏随面板背景切换。
- **控件与触控**：Miuix 分支的按钮、输入、卡片、详情弹层只使用 Miuix 公开组件或共享封装（`IconButton`、`TextField` / `MiuixTextField`、`Card`、`Button` / `TextButton`、`InlineTextAction`、`Overlay*`）；触控目标不小于 40dp，图标只用 16/20/24dp，行内图标用 `C.OnSurfaceVar`，禁止新增 `C.Primary` 行内图标。全局剪贴板已取消顶部「全部/已置顶/链接/一键指令」筛选标签分页及条数/保留天数副标题，只在紧凑标题行保留搜索与关闭（40dp）；如需筛选改走搜索或既有详情操作，不恢复标签栏；玻璃分支如保留自绘面板，可保有品牌外观，但触控目标、图标尺寸、退场令牌与完成后再清理窗口的契约相同。
- **自动门禁**：`UiDesignSpecTest` 同时扫描 `system/clipboard/ClipboardOverlayScreen.kt` 与 `ClipboardOverlay.kt`；新增全局覆盖层界面必须加入扫描范围，并至少有 Robolectric 用例覆盖原生宿主渲染、搜索框聚焦与 `onDismissFinished` 清理。覆盖窗必须另有使用 application context 的 ComposeView 组合回归测试（`ClipboardOverlayNavigationOwnerTest`），确保 `NavigationEventDispatcherOwner` 被显式提供。
- **紧凑剪贴板**：顶部不显示条数/保留天数/仅本机副标题，不提供筛选标签分页或「一键指令」标签模式；标题行只保留搜索与关闭，垂直内距压到最小并保持 40dp 触控。底部不提供操作提示、「清空未置顶」/「清空全部」栏及二次确认；清理由既有设置页的数据管理入口负责，不保留隐藏手势或空占位。卡片、表头和列表间距使用紧凑值（卡片 `insideMargin` 12/6/8/6，列表间距 6dp），「全文」使用共享 `InlineTextAction`。`CompactDensityTest` 与 `ClipboardOverlayMiuixTest` 对移除标签页、底栏和紧凑值做回归。

## 15. Miuix 组件宿主与参数经验清单

以下规则来自全局剪贴板浮窗的真机整改，细节 API 以本机 Miuix skills（`miuix-guidelines` / `miuix-components`，`0.9.5-rc05` commit `a5e9370f2d553ff5c5c2c559df088a4312b0eced`）为准；开工前先加载两个 skill，禁止凭记忆猜 Miuix 参数、import 或 Defaults。

- **应用上下文宿主必须补齐 owner**：独立 `WindowManager` 覆盖窗的 `ComposeView` 使用 application context，不经过 `ComponentActivity`。除 `LifecycleOwner` / `SavedStateRegistryOwner` / `OnBackPressedDispatcherOwner` 外，还必须显式提供 `LocalNavigationEventDispatcherOwner`（`NavigationEventDispatcher` + `DirectNavigationEventInput`，fallback 回到 `OnBackPressedDispatcher`）；平台返回转发到 `NavigationEventInput`。漏提供会在 Miuix `OverlayBottomSheet` 的 `NavigationBackHandler` 首次组合时抛 `No NavigationEventDispatcher was provided via LocalNavigationEventDispatcherOwner`。
- **测试必须走真实上下文**：`ComponentActivity` 自带的 `NavigationEventDispatcherOwner` 会掩盖覆盖窗问题；全局覆盖窗至少有一个 application context `ComposeView` 组合回归用例（参考 `ClipboardOverlayNavigationOwnerTest`）。语义树中的 `Text` 即使在视觉上被省略号截断，仍可能是完整字符串；判定截断要看实际宽度/布局或真机截图。
- **宿主选型**：Activity 页面内受页面范围约束 -> `Overlay*`；Activity 内跨页面独立窗口 -> `Window*`；独立 `WindowManager` 覆盖窗内部 -> 透明 `MiuixScaffold` + `OverlayBottomSheet` / `OverlayDialog`，不要在 application context 中再用 `Window*` 创建平台 Dialog。弹层保持组合，`show = false` 后等 `onDismissFinished` 再清理；不要用 `if (show)` 卸载。
- **Miuix 默认安全区**：`Overlay*` / `Window*` 的 `defaultWindowInsetsPadding = true` 已处理状态栏、导航栏、输入法与 cutout；覆盖窗内不要再手动叠 `navigationBarsPadding()` / `imePadding()`。系统栏图标明暗随覆盖层主题设置，状态栏在遮罩上、导航栏随面板背景。
- **四标签 TabRow 截断**：`TabRow` 默认 `minWidth = 76.dp`、`maxWidth = 98.dp`、标签左右各 `12.dp` 内边距、body1；360dp 屏浮窗内容四等分后每项约 75dp，扣内边距只剩约 51dp，四个中文字符必然省略。4 个短中文分类用 `TabRowWithContour`（`minWidth = 62.dp` / `maxWidth = 84.dp`、无标签内边距、body2、`itemSpacing = 5.dp`），或改用更少标签/原生选择器；保留 `Role.Tab`、选中态与水平滚动。
- **Material 3 参数陷阱（先查 `miuix-components/references/`）**：
  - `ButtonDefaults` 同时服务 `Button` 与 `TextButton`（无 `TextButtonDefaults`，无 `containerColor`）；
  - 输入用 `TextField(state = rememberTextFieldState(), label = ...)`，无 `placeholder` / `isError` / `supportingText`；`Checkbox` 用 `ToggleableState`；
  - `Card(cornerRadius, insideMargin)` 无 `shape` / `elevation` / `border`；
  - Preference 行用 `startAction` / `endActions` / `bottomAction`；`OverlayDropdownMenu` / `OverlayIconDropdownMenu` 自带展开态（无 `expanded` 参数）；
  - `SnackbarHost(state = ...)` 用 `state`（不是 `hostState`）；`NavigationBarItem` 图标是 `ImageVector`（symbol 用 `.toImageVector()`）；
  - `TabRow` 用 `selectedTabIndex` / `onTabSelected`，`GlassTabRow` / `GlassScrollableTabRow` / `GlassSegmentedTabRow` 用 `selectedIndex` / `onSelect`；`Scaffold` 的 `topBar` / `bottomBar` / `content` 内直接读 `MutableState`（避免 Strong Skipping 下捕获旧值）；
  - 低层锚定弹窗使用 Miuix `PopupPositionProvider`，列表菜单用 `DropdownImpl(item = DropdownItem(...), onSelectedIndexChange = ...)`；不要混用 Material/Compose 的 `PopupPositionProvider`；
  - 引用 `MiuixIcons.Symbol.*` / `Symbol` / `rememberSymbolPainter` 时显式添加 `miuix-icons-symbol` 依赖，不要猜符号名。
- **验收口径**：编译与 Robolectric 通过不等于 Miuix 视觉/手势达标；涉及弹层、页面切换、覆盖窗或 TabRow 的改动必须实屏（真机优先）核对并截图，分别报告 compile / 单测 / 真机视觉结果。

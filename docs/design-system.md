# 通用视觉与 UX 设计系统（跨主题强制契约）

> 定位：本文件定义 Flowglass **所有主题 UX 共同遵守**的视觉语义、信息架构、交互、无障碍与自动化门禁底线。
> 主题专属实现规范已拆分至 [`docs/themes/`](themes/README.md)：
> - 多主题能力矩阵与新增主题接入清单：[`docs/themes/README.md`](themes/README.md)
> - Miuix 默认主题（`0.9.5-rc05`）：[`docs/themes/miuix.md`](themes/miuix.md)
> - 液态玻璃主题（Liquid Glass）：[`docs/themes/liquid-glass.md`](themes/liquid-glass.md)
> - 通用动效分册：[`docs/uiux-motion.md`](uiux-motion.md)

这份规范不是建议。`UiDesignSpecTest`、`TopBarLayoutTest`、`CompactDensityTest` 会在每次 `:androidApp:testDebugUnitTest`（CI 同款）里执行，违反即构建失败。

---

## 1. 语义令牌与可读性底线

所有界面颜色必须从 `Tokens.kt` 的语义令牌（`C.*`）读取，**禁止在业务 UI 文件中写死 `Color(0x...)`**。

### 1.1 WCAG 文本与语义色对比度硬阈值（全主题强制）

任何现有或新增主题的浅/深色 `Palette` 都必须满足以下对比度底线：

- 正文 / 卡片 ≥ **7.0:1**
- 次要文字 / 卡片 ≥ **4.5:1**
- 弱化文字 / 卡片与内嵌块 ≥ **4.5:1**
- 主色 / 主色浅底、成功 / 成功浅底、危险 / 危险浅底、提示 / 提示浅底、警告 / 警告浅底 ≥ **4.5:1**
- 主色按钮文字 / 主色、危险按钮文字 / 危险 ≥ **4.5:1**

### 1.2 容器层级约定
- **材质与表面阶梯由各主题分册定义**：液态玻璃的五级明度阶梯硬阈值见 [`themes/liquid-glass.md`](themes/liquid-glass.md#1-明度阶梯强制数值门禁)；Miuix 的扁平配色映射与豁免说明见 [`themes/miuix.md`](themes/miuix.md#2-配色映射与通用规范豁免)。
- **编辑页分组层级**：同一个「触发器 / 条件 / 动作」分组只允许一张 `C.Card`。组内条目行保持透明，用 `C.Divider` 的 1dp 分隔线区分；不要再把每条条目做成 `C.Tonal` 内嵌卡。`C.Tonal` 只用于组件图标容器、真正嵌套的块和输入类控件。
- **拖动态例外**：拖动中的条目可临时使用 `C.Card` 实底 + `Corners.Md` 与轻阴影/1dp 描边表明已离开列表（扁平/Miuix 阴影 ≤ 3dp），拖拽结束后立即恢复普通行；不得用 18dp 重阴影或灰色内嵌卡充当拖拽反馈。

---

## 2. 形状与圆角角色

全应用只允许三种容器圆角 Token，其余控件一律使用胶囊 `Capsule()`：

- `Corners.Md`：行、内嵌块、输入框、小卡片
- `Corners.Card`：页面级卡片
- `Corners.Sheet`：仅模态面板
- `Capsule()`：按钮、chip、开关、图标按钮

（具体 dp 数值由各主题在 `Tokens.kt` 动态提供，例如 Miuix 为 `16 / 20 / 24dp`，液态玻璃为 `20 / 28 / 32dp`。）

- **禁止**：在 `RoundedRectangle(...)` / `RoundedCornerShape(...)` 中写死 `xx.dp`；禁止新增第四种容器圆角（`Corners.Sm`、`Corners.Input` 已删除）。
- **有机形状**：`PolygonShape(Clover4 / Cookie9)` 只用于指令图标底，不得用于容器或装饰。
- **组件条目图标**：编辑器条目统一使用 34dp `Capsule` + `C.Tonal` 容器，内部 `LineIcon` 20dp；列表页卡片图标使用紧凑有机底，条目行不得让图标裸奔。

---

## 3. 强调色与语义色

主色（`C.Primary`）只表达三件事：

1. 主操作（运行、创建、确认）
2. 选中态（当前分类、当前导航、开关）
3. 链接

另有一个受控例外：**组件条目的输出变量按钮**使用 `RowIconButton(style = RowIconStyle.PrimarySoft)`（`C.PrimarySoft` 底 + `C.Primary` 图标），作为工具入口；每个条目最多一个，不得扩散到其他行内图标。

其余一律中性或语义专色：

- 行内图标：`C.OnSurfaceVar`（禁用态 `C.Muted`）；基线禁止增加 `primaryIcon`（`LineIcon(..., C.Primary`）数量。
- 普通/次级按钮胶囊：`C.Tonal` 底 + `C.OnSurface` 字（`EditorPill`、`StatusPillButton(primary = false)`）。
- 危险操作按钮/文案：`C.BadSoft` 底 + `C.Bad` 字（二次确认激活态 `C.Bad` 底 + `C.OnPrimary` 字），仅用于不可逆清除/删除动作；空数据时置灰禁用，**禁止用 `C.Primary` 承载危险操作**。
- 行内删除：统一 `DeleteItemButton`（内部 `RowIconButton(Ic.TrashMin)`）：`C.Tonal` 底 + `C.OnSurfaceVar` 图标、禁用 `C.Muted`；危险红只出现在菜单项、确认对话框和 `EditorPill(danger = true)` / `EditorPrimaryPill(danger = true)`；**禁止用 `Ic.Close` 承担删除语义**。
- 状态色（成功/危险/警告）只用于真实状态，不用于装饰；**纯只读已达标状态（「已授予」「已允许」）使用 `LineIcon(Ic.Check, C.GoodText, 16.dp)` + 文字展示，不得包成可点击样式的胶囊按钮**。

---

## 4. 字号、间距与全局紧凑密度

- **字号与行高**：只能使用 `Type.*` 与 `LineHeight.*`；**禁止新增 `xx.sp` 字面量**（自动门禁强制）；中文可读性硬下限为 **12sp**（`Type.Caption`）。
- **字重**：只用 `Normal` 与 `SemiBold`；标题可用 `Bold`，正文不用 `Bold`。
- **间距网格**：默认走 8dp 网格（`4 / 8 / 12 / 16 / 24`）；历史遗留的 `6 / 10 / 14 / 18` 只允许减少。
- **全局紧凑密度（`Tokens.kt` 的 `Compact`，所有页面默认）**：
  - 页边距 `PageInset`（按主题：Miuix 12dp / 玻璃 16dp）；
  - 段间距 `SectionGap = 8dp`、卡片内边距 `CardPadding = 12dp`、卡片/列表间距 `CardGap = 8dp`；
  - 设置行 `RowMinHeight = 52dp` / `RowVertical = 8dp`、分组标题 top `4 / 10dp` + bottom `2dp`、脚注垂直 `8dp`；
  - 列表卡图标底座 `38dp`、空态图标底座 `44dp`、分割线起点 `DividerStart`（Miuix 50dp / 玻璃 56dp）；
  - 页面不得另写一套 `16 / 20` 局部 page inset（`CompactDensityTest` 断言）。
- **编辑页分组卡节奏**：外层使用 `Compact.CardPadding`（12dp）内边距；组内条目行使用 10dp 水平 / 8dp 垂直内边距，条目间只放 1dp `C.Divider`，不额外留 8dp 卡片间距。

---

## 5. 图标与按钮唯一实现

### 5.1 图标规范
- **三档尺寸（`iconSize` 基线清零，强制）**：只允许 **16 / 20 / 24dp**，禁止在调用点手写其他尺寸（12/13/14/15/17/18/22/34/36/38 等）：
  - `16dp`：胶囊/标签/状态徽标辅助图形、字段内清除（`InlineClearButton`）；
  - `20dp`：`RowIconButton`、`EditorPill` / `EditorAddButton` / `PrimaryButton` 内图标、菜单项图标（`ActionGlyph`）；
  - `24dp`：`TopBarIconButton`（`TopBarGlyph`）与页面级大图标（空态/加载/引擎主控）。
- **语义固定**：`Ic.TrashMin` = 删除实体/条目，`Ic.Close` = 关闭/取消/清除，`Ic.Plus` / `Ic.Minus` = 增/减，排序只用 `Ic.ChevronUp`（下移 `rotate(180f)`），`Ic.Check` = 完成编辑。**禁止用字符 `＋`、`+`、`－`、`×`、`›` 代替图标**。
- 新增内置图标必须补全 `editorLabel`（穷举 `when` 强制）；资产图标库（Tabler / Lucide）规范见 [`icons.md`](icons.md)。

### 5.2 按钮角色与唯一实现（强制）

按钮只允许复用 `ActionButtons.kt` / `EditorGlassPanels.kt` / `TopBar.kt` 中的共享组件，禁止页面内自造 `Box + clickable/pressable + LineIcon` 按钮，也禁止已删除私有 API（`EditorIconButton`、`VariableRowIconButton`、`CircleIconButton`、`IconActionButton`、`MiniActionChip`）回流（`legacyButton` 强制）：

| 角色 | 唯一组件 | 尺寸与触达 | 图标 | 用途 |
| --- | --- | --- | --- | --- |
| 文本胶囊 | `EditorPill` | 触达高 ≥ 48dp | `Ic?` 20dp | 普通次级操作 |
| 主操作 | `EditorPrimaryPill` / `PrimaryButton` | 触达高 ≥ 48dp | `Ic?` 20dp | 面板唯一主色 CTA |
| 新增/添加 | `EditorAddButton` | 触达高 ≥ 48dp | 强制 `Ic.Plus` 20dp | 列表/条件添加（文本禁写 `+` / `＋`） |
| 行内图标 | `RowIconButton` | 40dp 触达 / 32dp 视觉 | 20dp | 行内工具动作 |
| 轻量文字动作 | `InlineTextAction` | 40dp 触达，13sp Label | `Ic?` 16dp（Link 用 ChevronRight） | 行内链接、全文、新建分类、仅已开启；禁裸 `Box + 文本 + pressable` |
| 字段清除 | `InlineClearButton` | 40dp 触达 / 32dp 视觉 | `Ic.Close` 16dp | 输入框尾清除 |
| 行内删除 | `DeleteItemButton` | 40dp 触达 / 32dp 视觉 | `Ic.TrashMin` 20dp | 删除条目/条件/分支 |
| 顶栏图标 | `TopBarIconButton` | 48dp 触达 / 44dp 视觉 | 24dp | 页头/顶栏操作 |
| 顶栏文字 | `TopBarTextButton` | 48dp 触达 / 44dp 视觉 | `Ic?` 24dp | 页头文字操作 |

- 触达下限不可缩水（视觉圆底 32/44dp 只是外观）；各主题的底层控件落点（如 Miuix `Button` / `IconButton`、玻璃 `editorAction` 胶囊）见 [`themes/README.md`](themes/README.md)。
- 例外范围：`StatusPillButton` 仅作状态/权限动作；`EditorRunButton`、`ExecButton`、`ToolbarChip` / `ToolbarIconChip` 仅用于稠密工作台，不得进入普通编辑器行内。
- 列表操作范式：新增 = `EditorAddButton`，行内图标 = `RowIconButton`，删除 = `DeleteItemButton`，上下移 = `RowIconButton(Ic.ChevronUp, rotateDeg = 180f)`，步进 = `RowIconButton(Ic.Minus / Ic.Plus)`，**布尔启停必须用开关控件（`Switch` / `LiquidToggle`），不得做成文字按钮**。
- **列表长按拖动排序**：编辑器列表与悬浮工具按钮/按钮内单击、长按任务列表统一用 `DragReorderColumn` 支持**整行长按拖动**（无拖拽把手、松手一次提交、拖动期间禁用行内输出/删除按钮、视口上下 72dp 自动滚动、2dp 主色插入线、越过邻居半行高 + 间距切换位置）；已支持拖动排序的列表不再重复保留上移/下移按钮。

---

## 6. 多主题 UX 架构入口

- 在 **设置 → 外观 → 界面风格** 中可即时切换主题并持久化，**默认主题为 Miuix**。
- 新增共享控件时，**必须同时为全部已注册 `UiStyle` 提供完整分支**，并严格遵守各主题专属规范：
  - 横向能力矩阵与**新增主题接入清单**：[`docs/themes/README.md`](themes/README.md)
  - Miuix 默认主题规范（含悬浮 Dock、顶栏滚动收起、参数陷阱）：[`docs/themes/miuix.md`](themes/miuix.md)
  - 液态玻璃主题规范（含明度阶梯、玻璃管线、旧系统降级与例外）：[`docs/themes/liquid-glass.md`](themes/liquid-glass.md)
- **统一即时反馈通道**：所有 UI 层短提示统一经 `AppFeedback.show(...)` 路由至根级 `AppSnackbarOverlay`（1200ms 同文案去重），**禁止在 UI 页面直接调用 `Toast.makeText`**。
- **系统返回**：保留平台预测性返回（Predictive Back）与 Compose `BackHandler`，禁止自定义拦截系统边缘手势。

---

## 7. 页头、导航与返回契约

页头只有两类页面级形态 + 一类弹层形态，不得混用：

| 形态 | 适用范围 | 结构契约 |
| --- | --- | --- |
| 根页面页头 | 底部导航 4 个根页（概览 / 自动指令 / 一键指令 / 设置） | 无返回按钮；标题统一 `Type.Title` 20sp（不再使用 28/32sp 大标题）；各主题具体组件与滚动收起策略见 [`themes/README.md`](themes/README.md) |
| 详情页页头 | 所有带返回的页面（指令编辑、块页、参数页、输出页、选择器、执行记录、执行日志、代码帮助、脚本编辑、设置子页、权限页） | `DetailTopBar`（48dp 行高、左侧返回 44dp 可视 / 48dp 触达、标题左对齐 `Type.Title` 20sp Bold、可选 `Type.Caption` 副标题、尾部 `TopBarIconButton` / `TopBarTextButton`）；Miuix 设置子页由主壳 `SmallTopAppBar` 承载 |
| 弹层页头 | 模态面板与 Sheet | `SheetTopBar`（标题在左、关闭在右、`Ic.Close` + 「关闭」），不属于页面页头，不要求返回按钮 |

硬性约定：

- 详情页页头左右内边距统一为 `TopBarPageInset`（跟随 `Compact.PageInset`），顶部统一 `Compact.SectionGap`；父列已有 `Compact.PageInset` 时不得重复叠加。
- `TopBar.kt` 的 `TopBarControlVisual`（44dp）、`TopBarControlTouch`（48dp）、`TopBarPageInset` 是唯一尺寸来源（`TopBarLayoutTest` 强制断言）。
- 标题必须留在页头行内并垂直居中；禁止在页头下方画第二行标题。
- **禁止与顶栏重复的首分组标题**：当顶栏已展示页面名时（如「主题」「界面风格」「备份与恢复」「应用调试」等），正文首个 `GroupTitle` 禁止与顶栏同名（`UiDesignSpecTest` 强制断言）。
- **入口行名与子页顶栏一致**：入口行标题必须与进入后的 `SettingsPage.title()` / `titleOf()` 一致。
- **禁止底部堆叠返回按钮**：二/三级页面统一由左上角返回与系统返回逐级回退（`SettingsPage.parentOf()`），禁止在正文底部另放「返回…」主按钮。

---

## 8. 关键页面排版约定

- **概览页（`HomeScreen.kt`）**：状态主卡内三列指标采用 `Modifier.weight(1f)` 等宽分布，不加无信息增量装饰徽章；「常用一键指令」在 0 条数据时隐藏右上「全部 >」，仅显示空态引导。
- **指令列表页（`CommandList.kt`）**：指令总数为 0 时隐藏「共 0 条 / 仅已开启」零计数筛选行，保留分组栏、右上「＋」菜单与中心空态引导；卡片只显示图标、标题和最多 1 行描述，不显示 `cmd.meta` 或「上次 …」元信息行（数据字段保留）。
- **指令编辑页（`CommandEditor.kt` / `CommandEditorPolicies.kt`）**：
  - 规则名输入框位于顶部独立行，支持空标题占位与清除；
  - 「自动监听」卡片标题固定为「自动监听」，开关状态与说明放副标题，仅开启时显示高亮 `ListenStatePill`；
  - 顶栏右侧仅保留「更多（…）」入口（含「流程大纲」等指令级操作）；「运行」按钮位于任务卡片标题行（「添加」旁），空任务时以 `C.Tonal` 底 + `C.Muted` 字弱化呈现并提示先添加任务；单步动作左侧图标悬浮菜单首位提供「运行此动作」；
  - 触发器 / 条件 / 任务数量为 0 时隐藏冗余 `0` 计数；次要规则策略默认收起在「进阶选项」卡片内，摘要行格式 `执行：… · 触发：… · 冲突：…`；
  - 组件行图标采用 `C.OnSurfaceVar`。
- **代码编辑器（脚本 / Shell / Java）**：统一使用 **Sora Editor `0.24.7`** + 纯 Java `Joni` TextMate（`SoraEditorHost` + `SoraThemeBridge` 随 `C.*` 同步深浅色，**禁止引入 `oniguruma-native`**）。布局为 `DetailTopBar` + 单张 `C.Card` 工作台 + 紧贴底部的快捷符号条；高频动作（如「插入变量」）固定在快捷符号条首位，底部不堆叠冗余按钮栏。

---

## 9. 设置页纯平通栏架构与菜单规范

整个设置体系（设置首页、全部设置子页、日志中心及子页、编辑器「去授权」打开的权限页）统一由 `PageColumn(flat = page >= 30)` 驱动，在**所有主题下**均遵循**纯平通栏列表（彻底去卡片）**原则（`UiDesignSpecTest` 强制断言）：

- **视觉结构**：禁止白色圆角卡片、`StatusCard` 仪表盘与灰底 `NoteCard`；`GroupCard` 为全宽透明 `Column` + `1.dp` 内缩分割线；`GroupTitle` 使用 `C.OnSurfaceVar`；`NoteCard` 为无框无底说明段落，多条要点以 `• ` 分条换行。
- **权威目录树**：
  - **系统**：
    - `运行环境`（`SettingsPage.Runtime`）：二级入口「权限管理」「Root 与 LSPosed」；展平 4 项后台保活（忽略电池优化、允许后台运行、自启动管理、锁定最近任务）与执行层级；
    - `无障碍管理`（`SettingsPage.Accessibility`）：一级独立入口，含「保活状态」（未开启时内联「快速启用本应用无障碍」）、「已安装的无障碍服务」与「Root 兜底模块」。
  - **功能设置**：
    - `边缘手势`（`SettingsPage.Gesture`）：滑块标明数值范围（`2%–15%`、`25%–100%`），文案去技术黑话；
    - `全局剪贴板`（`SettingsPage.Clipboard`）：默认自动去重不设开关；分「记录」「存储」「显示」三组；
    - `快捷磁贴`（`SettingsPage.QuickTiles` → `SettingsPage.QuickTileEditor`）：9 槽位（1–3 默认启用，4–9 按需同步 `PackageManager`），一级页含控制中心预览条与纯平槽位列表，二级页双态预览、自动保存描边输入框、`IconPickerDialog`、布尔变量高亮与悬空引用告警；
    - `快捷面板`（`SettingsPage.QuickPanels` → `SettingsPage.QuickPanelEditor`）：多预设、2×2 至 5×5 网格、自定义位置（默认 `(50%, 78%)`）、绑定一键指令，由 `action.quick_panel` 唤出（区别于任务流动态 `action.show_floating_tool`）。
  - **数据与日志**：
    - `变量`（`SettingsPage.Variables`）：顶行「自定义变量 + 新建」不重复文案；类型用胶囊 `BadgePill`；分组顺序固定为 `系统环境`、`内置变量`、`输出变量`、`局部变量`、`全局变量`；系统环境显示 `{env.名字}`，内置仅 `{上一步结果}`；插入变量弹窗保持居中窗口，顶部单行可横滑分类标签、列表独立滚动、底部取消固定可达；
    - `日志记录`（`SettingsPage.Logs`）：**唯一总开关「启用日志记录」** + 「管理」「分类日志」两段（详见 [`logging-architecture.md`](logging-architecture.md)）；
    - `备份与恢复`（`SettingsPage.Backup`）：拆为「备份与导入」与「恢复」两组，恢复行须说明会覆盖当前数据并先留安全副本。
  - **外观**：`界面风格`（`SettingsPage.UiStyle`）、`主题`（`SettingsPage.Theme`）。
  - **关于**：`版本`、`开源组件`（`SettingsPage.Licenses` → `SettingsPage.LicenseDetail`）。
- **极简开关原则**：默认常驻或由勾选列表唯一决定的能力不设冗余开关（前台保活、剪贴板自动去重、无障碍保活总开关、LSPosed 作用域钩子）；日志系统仅保留唯一总开关「启用日志记录」（`UiDesignSpecTest` 强制断言）。

---

## 10. 空态、表单、文案与无障碍语义规范

- **空态引导（`EmptyState`）**：主 CTA 一律实心主色胶囊（`C.Primary` 底 + `C.OnPrimary` 字），紧凑纵向间距，视觉焦点高于筛选芯片。
- **纯平页复选框（`SelectionMark`）**：未勾选态必须绘制清晰描边（`1.5.dp`，`C.OnSurfaceVar.copy(alpha = 0.55f)` + `C.Field` 底）；勾选态使用 `C.Primary` 实心圆 + `Ic.Check`。
- **纯平页单行输入**：必须带明确视觉边界（`C.Field` 实底 + `Corners.Md` + `1.dp C.Divider` 描边，或主题原生带底/描边输入框），禁止无边框悬浮占位文字。
- **字段内清除**：一律 `InlineClearButton`（40dp 触达、32dp 视觉圆底、16dp `Ic.Close`）。
- **状态与操作分层**：必需权限缺失用 `StatusPillButton(primary = true)` + `C.WarnText`「缺 N 项必需」；可选权限缺失用 `StatusPillButton(primary = false)`；已授予/已允许一律绿色对勾 + 文字；不可逆清空用危险红并配空态禁用或二次确认。
- **可读文案与去黑话**：禁止暴露裸英文 `unknown` 或无语义 `—`——未识别厂商时隐藏厂商值；未安装 Root 管理器显示「未安装」+ 次级「重新检测」；无系统跳转入口的手工项明确标注「手动操作」；列表副标题与状态列不得重复同一状态词。
- **无障碍与多语言基线**：
  - 所有纯图标交互控件（顶栏操作、悬浮 Dock 项、行内图标按钮、字段清除、关闭按钮）**必须**提供准确中文 `contentDescription`；导航标签须正确暴露 `Role.Tab` 与 `Selected`，支持重按返回时补充可访问性标签或 `CustomAccessibilityAction`；
  - 文本展示遵循中文优先清晰表达（配置保留 `zh` / `en` localeFilters），不得只依赖 Compose 语义树 `Text` 判定布局无截断（视觉省略号截断后语义文本仍完整，须按实际宽度或真机截图复核）。

---

## 11. 全局浮窗与独立覆盖窗通用契约

运行在 Activity 树之外的全局覆盖窗（`WindowManager` + `ComposeView`，如 `ClipboardOverlay`）与页面受同等级设计约束：

- **统一退场生命周期**：关闭操作只置面板 `show = false`，等待退场完成回调（如 `onDismissFinished`）后再执行 `WindowManager.removeView` 并销毁窗口 lifecycle，同时保留兜底超时清理避免覆盖层常驻；`onClose` 不得直接同步移除视图。
- **控件、触控与自动扫描**：触控目标 ≥ 40dp，图标只用 16 / 20 / 24dp，行内图标用 `C.OnSurfaceVar`（禁新增 `C.Primary`）；`UiDesignSpecTest` 已纳入 `system/clipboard/ClipboardOverlayScreen.kt` 与 `ClipboardOverlay.kt`，新增全局覆盖窗必须同步加入扫描范围并补充宿主/退场/application context 组合回归测试。
- **紧凑剪贴板布局**：顶部不显示条数/保留天数/仅本机副标题，不提供筛选标签分页或「一键指令」标签模式，紧凑标题行只保留搜索与关闭（40dp 触控）；底部不提供操作提示及清空栏（清理由设置页数据管理入口负责）；卡片内距紧凑（`12 / 6 / 8 / 6`、列表间距 `6dp`），「全文」复用 `InlineTextAction`。
- **分主题宿主细则**：Miuix 覆盖窗宿主与 `LocalNavigationEventDispatcherOwner` 见 [`themes/miuix.md`](themes/miuix.md#5-全局覆盖窗-miuix-宿主契约)；玻璃面板退场见 [`themes/liquid-glass.md`](themes/liquid-glass.md#5-品牌动效与已登记例外)。

---

## 12. 动效规范入口

跨主题通用动效原则、退场生命周期、低动效与可见性门控、列表拖动契约、测试与审批记录独立维护于 [`docs/uiux-motion.md`](uiux-motion.md)；历史审计清单与整改记录见 [`docs/uiux-motion-audit.md`](uiux-motion-audit.md)；各主题专属动效映射与品牌例外归口于 [`docs/themes/miuix.md`](themes/miuix.md) 与 [`docs/themes/liquid-glass.md`](themes/liquid-glass.md)。

---

## 13. 强制门禁与基线

`UiDesignSpecTest` 扫描 `androidApp/src/main/java/com/flowglass/demo/ui/*.kt`（`Tokens.kt` 除外）及 `system/clipboard/ClipboardOverlay*.kt`：

| 规则 / 测试 | 含义 | 状态 |
| --- | --- | --- |
| `rawColor` | `Color(0x...)` 只能出现在 `Tokens.kt` | 强制 |
| `rawRadius` | 圆角不得写死 dp | 强制 |
| `hardcodedSp` | 字号不得写死 sp | 强制（基线冻结） |
| `iconSize` | `LineIcon` 尺寸必须在 16 / 20 / 24 | 强制（基线清零） |
| `primaryIcon` | 行内图标不得新增主色用法 | 强制（基线冻结） |
| `rawGlassEffect` | 玻璃参数只能出现在 `GlassTheme.kt` | 强制 |
| `legacyButton` | 禁止已删除私有图标按钮 API 回流 | 强制 |
| `rawDialog` / 动效静态门禁 | 业务页禁裸 `Dialog(` / `DialogProperties(`，原生宿主与覆盖窗生命周期断言 | 强制 |
| 对比度与明度阶梯 | 全主题 WCAG 文本对比 + 液态玻璃明度阶梯数值断言 | 强制 |
| `GLASS_FILES` 白名单 | 只有浮动层白名单文件允许 `drawBackdrop(` | 强制 |
| `TopBarLayoutTest` / `CompactDensityTest` | 页头尺寸（44 / 48dp）、`Compact.*` 令牌与紧凑布局回归 | 强制 |

历史债冻结在 `.github/ui-design-baseline.json`，只允许持平或减少。确需更新基线时先改代码再重算并人工审查 diff：

```bash
FLOWGLASS_UI_BASELINE_UPDATE=1 ./gradlew --no-configuration-cache :androidApp:testDebugUnitTest --tests "com.flowglass.demo.design.UiDesignSpecTest"
```

Windows PowerShell：

```powershell
$env:FLOWGLASS_UI_BASELINE_UPDATE="1"; ./gradlew --no-configuration-cache :androidApp:testDebugUnitTest --tests "com.flowglass.demo.design.UiDesignSpecTest"
Remove-Item Env:FLOWGLASS_UI_BASELINE_UPDATE
```

基线数字变大必须在 PR 中说明理由；`rawColor`、`rawRadius` 与 `GLASS_FILES` 白名单应保持为零或不扩张。

# 多主题 UX 架构与接入规范

> 定位：本目录存放各套主题 UX 的**专属实现规范**。所有主题共同遵守的语义令牌、对比度底线、按钮与图标角色、信息架构、无障碍语义、通用动效与门禁基线统一定义在 [`../design-system.md`](../design-system.md) 与 [`../uiux-motion.md`](../uiux-motion.md)。

Flowglass 采用**多主题 UX 架构**：在 **设置 → 外观 → 界面风格** 中可即时切换主题并持久化，各主题共享同一套数据、业务规则、页面结构与语义令牌（`Tokens.kt`），仅在主题适配层替换材质、组件原语、壳层导航与动效表现。

- **主壳与浮窗底座**：主题能力由 `UiStyle` 枚举属性显式声明（`usesGlassBackdrop`、`palette(dark)`、`pageInset`、`dividerStart`、`corners`、`selectorIcon`）；Miuix 与液态玻璃主壳分别在 `MiuixShellChrome.kt`、`GlassShellChrome.kt`（同包顶层文件，保持 `UiDesignSpecTest` 扫描）。应用上下文覆盖窗统一走 `OverlayHost`（`system/exec/ActionOverlays.kt`），实现 `NavigationEventDispatcherOwner` 并通过 `OverlayNavigationOwnerProvider` 注入 `LocalNavigationEventDispatcherOwner`，返回事件经 `DirectNavigationEventInput` 转发。
- **默认主题**：**Miuix**（无已保存偏好或升级自旧安装时默认进入 Miuix；用户显式选择的主题持久化并优先）。
- **状态与持久化**：由 `UiStyle.kt`（`UiStyle` / `AppStyle.current`）持有运行时状态，`AppearanceSettings.readUiStyle` / `writeUiStyle` 负责持久化。
- **测试隔离**：`androidApp` 的 Compose UI 单测统一开启 `forkEvery = 1`，防止主题全局状态 `AppStyle.current` 跨测试类串扰。

---

## 1. 现行主题分册索引

| 主题 | `UiStyle` | 默认 | 必加载 Skill | 专属规范 | 定位摘要 |
| --- | --- | --- | --- | --- | --- |
| **Miuix** | `UiStyle.MIUIX` | 是 | `miuix-guidelines`、`miuix-components` | [miuix.md](miuix.md) | 基于 Miuix `0.9.5-rc05` 的扁平系统化原生体验：紧凑滚动收起顶栏、居中悬浮 Dock、原生弹层/菜单/控件 |
| **液态玻璃** | `UiStyle.GLASS` | 否 | 无（纯本仓规范） | [liquid-glass.md](liquid-glass.md) | 基于 `backdrop/` 的折射/模糊/静态颗粒悬浮材质与 M3E 有机形状品牌体验，含旧系统自动降级 |
| **COUI** | `UiStyle.COUI` | 否 | `coui-ui-design` | [coui.md](coui.md) | ColorOS 17 反转画布（`#F0F1F3` / `#000000`）、连续超椭圆、根设置大标题 + 搜索胶囊、弹性物理、`44×24dp` 开关与 25px 毛玻璃悬浮底栏（含实底降级） |

> 未来计划扩展的新主题（如 Material 3 Expressive 等）按本页第 3 节接入，在 `docs/themes/<theme>.md` 新增独立分册并在下表横向加列。

> **COUI 能力摘要**：`usesGlassBackdrop = false`、`usesChromeBackdrop = true`（仅 `CouiShellChrome.kt` 悬浮底栏/返回键采样 `:backdrop`，降透明/API<33 自动回退实底 `#FAFAFA`/`#1E1E1E`）；设置页保持纯平通栏；色板与控件/菜单/覆盖窗细节见 [coui.md](coui.md)。

---

## 2. 跨主题能力矩阵

所有共享组件按 `AppStyle.current` 分流；同一业务布局只维护一份，按主题渲染对应原语：

| 能力域 | Miuix（默认，见 [miuix.md](miuix.md)） | 液态玻璃（见 [liquid-glass.md](liquid-glass.md)） | 跨主题硬约束（见 [`design-system.md`](../design-system.md)） |
| --- | --- | --- | --- |
| 调色板与材质 | `MiuixLightPalette` / `MiuixDarkPalette` -> `miuixColorScheme`（扁平实底，豁免玻璃明度阶梯） | `LightPalette` / `DarkPalette`（严格明度阶梯数值门禁）+ 浮动层 `drawBackdrop` | 正文 ≥ 7:1、次要/状态 ≥ 4.5:1；禁用写死 `Color(0x...)` |
| 根页顶栏 | 原生 `SmallTopAppBar` + `MiuixScrollBehavior`，外层固定高度防抖、`graphicsLayer` 联动滚动收起 + 状态栏 `C.Bg` 护栏 | 滚动折叠玻璃顶栏 + `LargePageHeader` + `LiquidButton` 胶囊 | 标题统一 `Type.Title` 20sp；详情页统一 `DetailTopBar` |
| 底部导航 | 原生居中悬浮 Dock `FloatingNavigationBar` + `FloatingNavigationBarItem`（纯图标、`showDivider = dark`、禁叠渐隐遮罩） | `LiquidBottomTabs` 悬浮胶囊 + 低高度底部渐隐（`navBottom + 96.dp`）+ 内容留白（`navBottom + 116.dp`） | 4 目的地语义一致；重按「设置」返回设置首页；编辑页隐藏 |
| 通用卡片（概览/指令/编辑器） | Miuix `Card` | 自绘 `PressCard`（不透明内容卡） | 内容卡禁止模糊；圆角只用 `Corners.*` |
| 设置页容器（`page >= 30`） | 纯平通栏 `Column` + 内缩分割线 + 无框脚注 + `BasicComponent` | 纯平通栏 `Column` + 内缩分割线 + 无框脚注 + `ListRow`（跳过 `AmbientBackground`） | 彻底去卡片、去仪表盘、去灰底 `NoteCard` |
| 按钮与行内图标 | Miuix `Button` / `TextButton` / `IconButton` | 共享胶囊/圆底 + `editorAction` 语义 | 必须复用 `ActionButtons.kt` / `TopBar.kt` 唯一实现；触达 ≥ 40/48dp；图标 16/20/24dp |
| 开关 / 滑块 / 输入框 | `Switch` / `Slider` / `MiuixTextField`（`TextFieldState`） | `LiquidToggle` / `LiquidSlider` / `C.Field` 描边 `BasicTextField` | 布尔启停禁止文字按钮；纯平输入必须有边界 |
| 选择器 / 轻量页签 | `WindowSpinnerPreference` / `WindowDropdownPreference` / `TabRow`（4 项紧凑用 `TabRowWithContour`） | `GlassSegmented` | 禁止无意义纵向堆叠多个 `TabRow` |
| 弹窗 / 底部面板 / 菜单 | `AppDialog`（`WindowDialog`）/ `WindowBottomSheet` / `WindowListPopup` + `DropdownImpl` | `AppDialog` 玻璃退场 / `EditorGlassPanel` / `AnchoredMenu`（唯一 `Popup` 例外） | 常驻组合等退场完成；单模态互斥；禁裸 `Dialog` |
| 即时反馈 | 根部 Miuix `SnackbarHost` | 根部玻璃胶囊 `AppSnackbarOverlay` | 统一走 `AppFeedback.show`（1200ms 去重），禁 UI 调 `Toast.makeText` |
| 全局覆盖窗（剪贴板等） | 根部透明 `MiuixScaffold` + `OverlayBottomSheet` / `OverlayDialog` + `LocalNavigationEventDispatcherOwner` | 自绘玻璃面板 + `MotionTokens` 退场 | 关闭置 `show = false`，退场完成后才 `removeView`；纳入 `UiDesignSpecTest` |
| 滚动、页面切换与动效 | `scrollEndHaptic()` + `overScrollVertical()`；3+ 同级页直接切换；原生组件动效 | `verticalScroll`；`MotionTokens` 登记的品牌动效（受可见性与低动效门控） | 禁止新魔法 `tween`/弹簧；遵循系统低动效 |

---

## 3. 新增主题 UX 接入清单（Onboarding Checklist）

后续新增第 3 套及更多主题 UX（例如 COUI、Material 3 Expressive 等）时，**必须按以下清单完整落地**，禁止只改局部页面导致其余页面样式撕裂或回退到错误分支：

### 3.1 规范与 Skill 准备
1. 若目标主题基于第三方设计体系或已有对应 Skill，先在 `AGENTS.md`「主题 UX Skill 与分册路由」中登记其 Skill 名称、版本基线与文档入口；
2. 在本目录新建 `docs/themes/<theme>.md`，至少覆盖以下 6 节：
   - 定位、依赖版本与 Skill 要求；
   - 调色板、材质与对比度策略（含任何通用豁免的书面依据）；
   - 壳层规范（顶栏、底栏、滚动、安全区与状态栏）；
   - 控件、弹窗、弹层、菜单与反馈原语映射；
   - 全局独立覆盖窗宿主与生命周期；
   - 参数陷阱、旧系统降级与专属验收清单。
3. 更新本页第 1 节索引表与第 2 节跨主题能力矩阵，并在 [`../README.md`](../README.md) 登记。

### 3.2 令牌与主题注册
1. 在 `UiStyle.kt` 新增枚举值并补全显式能力属性（`usesGlassBackdrop`、`pageInset`、`dividerStart`、`corners`、`selectorIcon` 与 `palette(dark)`），主壳实现放入 `MiuixShellChrome.kt` / `GlassShellChrome.kt` 同包文件；中文名称/简介同步登记；
2. 在 `Tokens.kt` 新增浅/深两套 `Palette`，补全 `C.palette`、`Corners`、`Compact` 分流，并确保所有文本与语义色满足 `design-system.md` 第 1 节 WCAG 硬阈值；
3. 检查现有代码中的布尔写法（例如 `AppStyle.current == UiStyle.MIUIX` 或 `!= UiStyle.MIUIX`）：新增第 3 套主题时，**必须把隐含二选一的 `if / else` 全面重构为穷举 `when (AppStyle.current)`**，避免新主题误落入玻璃特效或 Miuix 专属分支（特别排查 `GlassTheme.kt`、`App.kt`、`ActionButtons.kt`、`Components.kt`、`AppDialog.kt`、`AnchoredMenu.kt`、`EditorGlassPanels.kt`、`AppSnackbar.kt`、`SettingsScreens.kt`、`ClipboardOverlayScreen.kt`）。

### 3.3 组件与宿主全覆盖
新增主题必须实现第 2 节矩阵中的全部能力域，重点核查：
- 根页顶栏、底栏、4 根页切换与设置子页返回；
- 纯平设置体系（`PageColumn(flat = page >= 30)` 保持无卡片）；
- `ActionButtons.kt` 全部共享按钮角色与 40/48dp 触达；
- 弹窗（`AppDialog`）、底部面板、锚定菜单、根级 `AppFeedback` 提示；
- 全局覆盖窗（`ClipboardOverlayScreen` 等）的独立宿主、返回处理与退场后清理；
- 明确是否需要玻璃/模糊：非玻璃主题不得进入 `drawBackdrop` / `AmbientBackground`。

### 3.4 自动化门禁与实屏验收
1. 补充/扩展 `UiDesignSpecTest` 对新主题调色板对比度及材质边界的断言；
2. 新增 Robolectric 冒烟测试（参考 `MiuixNavigationSmokeTest`、`MiuixTextFieldTest`、`MiuixUxAlignmentTest`），覆盖主题持久化切换、4 根页导航、弹窗退场、覆盖窗组合与返回；
3. 递增候选包 `versionCode` / `versionName`，在真机（优先）或模拟器完成新主题浅/深色实屏走查并截图复核，同时回归核验 Miuix 默认态与液态玻璃态无退化。

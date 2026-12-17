# Miuix 主题 UX 规范（默认风格）

> 定位：Flowglass 默认主题（`UiStyle.MIUIX`）的专属设计与实现规范。跨主题通用底线见 [`../design-system.md`](../design-system.md) 与 [`../uiux-motion.md`](../uiux-motion.md)，多主题能力矩阵见 [`README.md`](README.md)。

---

## 1. 版本基线与 Skill 强制约定

- **依赖基线**：`top.yukonga.miuix.kmp:miuix-ui` 与 `miuix-preference`，固定版本 **`0.9.5-rc05`**（上游 pinned commit `a5e9370f2d553ff5c5c2c559df088a4312b0eced`）。
- **必加载 Skill**：凡是改动 Miuix 主题相关的布局、控件、设置页、页头/底栏、弹层/菜单/页面切换、动效或全局覆盖窗，**开工前必须先加载 `miuix-guidelines` 与 `miuix-components`**（`skill_view(name='miuix-guidelines')`、`skill_view(name='miuix-components')`）：
  - `miuix-guidelines`：页面归属、布局/间距、设置页与依赖控件、弹层生命周期、状态/反馈/滚动与低动效规则；
  - `miuix-components`：Miuix `0.9.5-rc05` 精确模块、import、参数签名、Defaults、宿主陷阱。
- **禁止凭记忆猜 API**：一律先查 `miuix-components` 的 `references/`；仅在缺失或遇到真实编译/行为差异时再按技能指引查 pinned 源码，并在交付报告中如实区分 `target-source-verified` / `compile-verified` / `runtime-verified` / 未验证。

---

## 2. 配色映射与通用规范豁免

Miuix 是扁平、无模糊的系统化设计，靠分割线、浅底对比与原生控件层级区分区域：

- **单一调色板来源**：`Tokens.kt` 中 `MiuixLightPalette` / `MiuixDarkPalette` 经 `miuixColorScheme(C.palette, dark)` 派生 `MiuixTheme` 的 `Colors`，确保 Miuix 原生组件与业务 `C.*` 令牌严格同源，避免组件与所在容器出现色阶差。
- **豁免液态玻璃的明度阶梯阈值**：Miuix 卡片与页面背景的实际明度对比度约 `1.1:1`，不适用液态玻璃的卡片/页面 ≥ 1.25:1 阶梯断言；**所有文本与语义色 WCAG 对比度底线（≥ 7:1 / ≥ 4.5:1）依然强制适用**。
- **主色加深以满足 4.5:1**：浅色主色使用 `#0965CC`（深色 `#5B9DFF`），替代 Miuix 默认 `#3482FF`（白字对比度仅约 3.6:1），确保主色按钮上白字达标。
- **字号底线**：通过 `MiuixTextStyles = defaultTextStyles(footnote2 = TextStyle(fontSize = Type.Caption))` 将 Miuix 默认 `11sp` 的 `footnote2` 提升至 `12sp`，守住中文可读性下限。
- **间距与圆角**：页边距 `Compact.PageInset = 12.dp`（`TopBarPageInset` 同步跟随）；`SmallTitle` + `Card` 组合允许 `12.dp / 16.dp` 节奏；容器圆角紧凑取 `Corners.Md = 16.dp`、`Corners.Card = 20.dp`、`Corners.Sheet = 24.dp`。
- **不做 Monet 动态取色覆盖 `C.*`**：系统壁纸取色无法保证全场景 WCAG 文本对比度阈值。
- **不建立 backdrop 录制层**：Miuix 模式不执行 `drawBackdrop` / `layerBackdrop`，环境光斑（`AmbientBackground`）关闭；`glassEffects` 提前返回与 `glassFill` 不透明兜底仅作安全防线。

---

## 3. 主壳、顶栏、悬浮 Dock 与滚动规范

### 3.1 单根 `MiuixTheme` 与宿主
- `App.kt` 最外层由 `AppThemeRoot` 单次包裹 `MiuixTheme`（覆盖授权绕道页与主壳），`MiuixUxAlignmentTest` 强制断言 `App.kt` 中仅允许 1 处 `MiuixTheme(`。
- `MiuixScaffold` 的 `topBar` / `bottomBar` / `content` 内部直接读取 `MutableState`（避免 Strong Skipping 捕获旧值）。

### 3.2 紧凑顶栏与联动滚动隐藏
- **组件**：根页与设置子页统一使用原生 `SmallTopAppBar` + `MiuixScrollBehavior`（`CompactDensityTest` 强制断言），不再使用 32sp 大标题 `TopAppBar`。
- **联动滚动显隐**：主壳（4 个根页 + 设置子页）顶栏与底部悬浮 Dock 共用 `chromeVisible` 状态：
  - **隐藏条件**：仅当列表实际发生向下滚动（`onPostScroll` `consumed.y < -4f`）且 `currentScroll.value > 24.dp` 时收起；不可滚动的短页不得因误触滑动隐藏顶栏或底栏。
  - **恢复条件**：向上回滑、惯性或程序化回到顶部（`derivedStateOf` 粗粒度 `atTop` 阈值）、切换根页或设置子页时立即浮回；搜索框打开（`state.query != null`）或新建/模板浮层打开（`activeOverlay != null`）时强制锁定顶栏可见。
  - **零抖动实现与状态栏护栏**：外层容器保留 `statusTop + 52.dp` 固定测量高度避免 `innerPadding.top` 抖动；标题行先以 `clipRect(top = statusTop.toPx())` 裁切、再以内层 `graphicsLayer { translationY = -topBarHide * slidePx; alpha = 1f - topBarHide }` 滑入状态栏下沿，确保隐藏后原区域点击**穿透**到下方列表行；最顶层叠放 `statusTop` 高度的 `C.Bg` 状态栏实底衬底，列表文字绝不与系统状态栏图标重叠。
  - **详情页常驻**：独立授权绕道页（`authorizationPage`）、指令编辑页等详情页顶栏保持常驻不自动隐藏。

### 3.3 原生悬浮 Dock 底栏
- **组件**：使用 Miuix 原生 `FloatingNavigationBar` + `FloatingNavigationBarItem` 居中胶囊 Dock（48×48dp 触控区、纯图标、`NavVectorIcons` 缓存矢量图、目的地名称通过 `contentDescription` 暴露给无障碍）。
- **`modifier` 陷阱**：`FloatingNavigationBar` 的 `modifier` 参数挂在内层胶囊 `Row` 且位于 `dropShadow` / `squircleBackground` **之后**；**禁止**传 `.fillMaxWidth()`，也**禁止**直接把 `graphicsLayer { translationY }` 挂到 `FloatingNavigationBar`（会导致内容移走而胶囊底色/阴影滞留）。`testTag("bottom-navigation")` 与滚动下沉动画必须挂在外层透明、无背景、无裁剪的 `Box` 上。
- **对比度与遮罩**：
  - 浅色模式靠白胶囊（`surfaceContainer`）+ 原生 10dp 软阴影呈现悬浮层次；
  - 深色模式启用 `showDivider = dark`，显示原生 `0.75.dp` `dividerLine` 超椭圆描边防止与 `#121212` 背景粘连；
  - **严禁叠画底部渐隐遮罩**（`UiDesignSpecTest` 强制断言），页面背景连续延伸到悬浮 Dock 后方与两侧，`PageColumn` 底部留白由 `scaffoldPadding.calculateBottomPadding() + 24.dp` 保证末行滚出 Dock 上方。
- **交互**：重按已选中的「设置」图标返回设置首页；进入指令编辑页时隐藏底栏。

### 3.4 滚动链路与即时反馈
- **滚动与触觉**：可滚动容器只挂一条 `scrollEndHaptic()` + `overScrollVertical(onOffsetChanged = { scrollBehavior?.state?.overscrollOffset = it })` + `nestedScroll(scrollBehavior.nestedScrollConnection)` 链路；禁止双重 `NestedScrollConnection`。
- **即时反馈**：所有 UI 层提示统一走 `AppFeedback.show(...)` 注入根部 Miuix `SnackbarHost`（1200ms 同文案防连点去重），禁止页面直接调用 `Toast.makeText`。

---

## 4. 原生组件、弹层、菜单与动效契约

Miuix 分支遵循 **原生优先（MUST）**，不得自绘控件复制内部动效：

| 场景 | Miuix 强制选型 | 关键约束 |
| --- | --- | --- |
| 通用卡片 | `Card(cornerRadius, insideMargin)` | 无 `shape` / `elevation` / `border` 参数；设置页（`page >= 30`）禁止使用卡片 |
| 按钮 | `Button` / `TextButton` / `IconButton` | 通过 `ActionButtons.kt` / `TopBar.kt` 共享入口封装；不额外叠加 `pointerInput` 缩放 |
| 表单与选项 | `Switch`、`Slider`、`MiuixTextField`、`BasicComponent`、`WindowSpinnerPreference`、`WindowDropdownPreference` | 多个策略/枚举优先原生 Preference + `HorizontalDivider`，避免纵向堆叠多个 `TabRow` |
| 轻量页签 | `TabRow` / `TabRowWithContour` | 普通 2–3 项用 `TabRow`（含 3dp 内轨防融合）；**360dp 屏 4 个中文短标签**必须用 `TabRowWithContour`（62/84dp、无标签内边距、body2、`itemSpacing = 5dp`）防省略截断 |
| 居中弹窗 | `AppDialog`（内部 `WindowDialog`）或覆盖窗内 `OverlayDialog` | 保持 `show` 常驻组合，用 `DialogMotion.Default`；禁止裸 `Dialog(` 或 `if (show)` 卸载 |
| 底部面板 | `WindowBottomSheet` / `OverlayBottomSheet` | 保持 `show` 常驻组合，用 `SheetMotion.Default`；清理草稿放在 `onDismissFinished` |
| 锚定/长按菜单 | `WindowListPopup` + `DropdownImpl` / `*DropdownMenu` | 禁止裸 `Popup`；低层定位只用 Miuix `PopupPositionProvider` |
| 同级页面切换 | **3+ 同级页直接切换**（`key(activePageKey)`）；仅 2 页关系允许 ~300ms `EaseInOut` | `UiDesignSpecTest` 强制断言；禁止给 4 个底部标签套横向滑动 `AnimatedContent` |
| 系统返回与进度 | 保留平台 Predictive Back 与 `BackHandler`；进度优先原生 `CircularProgressIndicator` / `LinearProgressIndicator` | 禁止自定义拦截系统边缘手势；禁止在 Miuix 挂载玻璃环境光斑/旋转光晕 |

### 宿主选型边界
- **Activity 页面内受页面范围约束** → `Overlay*`（挂载到页面 `MiuixScaffold` 的 `MiuixPopupHost`）；
- **Activity 内跨页面独立窗口** → `Window*`；
- **独立 `WindowManager` 覆盖窗内部** → 根部放透明 `MiuixScaffold` + `OverlayBottomSheet` / `OverlayDialog`，**严禁**在 application context 中使用 `Window*` 再创建平台 Dialog。

---

## 5. 全局覆盖窗 Miuix 宿主契约

全局覆盖窗（`WindowManager` + `ComposeView`，如全局剪贴板 `ClipboardOverlay`）运行在 Activity 树之外，使用 application context：

1. **宿主结构**：覆盖窗根部必须使用单一 `MiuixTheme` + 透明 `MiuixScaffold`，底部面板用 `OverlayBottomSheet`，详情/确认用 `OverlayDialog`；禁止自绘遮罩、拖拽头部或另挂 `BackHandler` 与原生弹层争抢返回。
2. **必须补齐 `LocalNavigationEventDispatcherOwner`**：application context 不经过 `ComponentActivity`，除 `LifecycleOwner` / `SavedStateRegistryOwner` / `OnBackPressedDispatcherOwner` 外，**必须**通过 `OverlayNavigationOwnerProvider` 显式提供 `LocalNavigationEventDispatcherOwner`（`NavigationEventDispatcher` + `DirectNavigationEventInput`，fallback 回到 `OnBackPressedDispatcher`），并把平台返回转发到 `DirectNavigationEventInput`。漏提供会在 `OverlayBottomSheet` / `OverlayDialog` 的 `NavigationBackHandler` 首次组合时直接抛出 `No NavigationEventDispatcher was provided via LocalNavigationEventDispatcherOwner`。
3. **退场与窗口移除**：关闭动作只置 `show = false`，等待 `onDismissFinished` 回调后才执行 `WindowManager.removeView` 并销毁窗口 lifecycle，同时保留兜底超时清理。
4. **安全区不双重叠加**：`Overlay*` 的 `defaultWindowInsetsPadding = true` 已处理状态栏、导航栏、IME 与 display cutout，覆盖窗内不再手动叠 `navigationBarsPadding()` / `imePadding()`；窗口附加时按主题设置状态栏/导航栏图标明暗。
5. **真实上下文回归测试**：`ComponentActivity` 自带 `NavigationEventDispatcherOwner` 会掩盖缺 owner 问题；每个全局覆盖窗必须至少有一项使用 application context `ComposeView` 的组合测试（参考 `ClipboardOverlayNavigationOwnerTest`）。

---

## 6. Miuix `0.9.5-rc05` 参数陷阱与实屏验收清单

开发与评审 Miuix 分支时，重点避开以下高频 Material 3 迁移陷阱：

- **按钮配色**：`ButtonDefaults` 同时服务 `Button` 与 `TextButton`（`buttonColors` / `buttonColorsPrimary` / `textButtonColors` / `textButtonColorsPrimary`），**无 `TextButtonDefaults`**，也**无 `containerColor`**。
- **输入框**：`TextField(state = rememberTextFieldState(), label = ...)`（业务统一封装 `MiuixTextField`），**无 `placeholder` / `isError` / `supportingText`**。
- **卡片与复选框**：`Card(cornerRadius, insideMargin)` 无 `shape` / `elevation` / `border`；`Checkbox` 使用 `state = ToggleableState(checked)`。
- **Preference 与下拉菜单**：Preference 行插槽为 `startAction` / `endActions` / `bottomAction`；`OverlayDropdownMenu` / `OverlayIconDropdownMenu` 内部自管展开态（无 `expanded` 入参）；列表菜单用 `DropdownImpl(item = DropdownItem(...), onSelectedIndexChange = ...)`。
- **Snackbar 与导航项**：`SnackbarHost(state = ...)` 参数名是 `state`（不是 `hostState`）；`NavigationBarItem` 与 `FloatingNavigationBarItem` 的 `icon` 均接收 `ImageVector`（`MiuixIcons.Symbol.*` 需经 `remember` 缓存 `.toImageVector()`）。
- **TabRow 参数不对称**：普通 `TabRow` / `TabRowWithContour` 用 `selectedTabIndex` / `onTabSelected`；Glass 系列 `GlassTabRow` / `GlassSegmentedTabRow` 用 `selectedIndex` / `onSelect`。
- **变量符号图标**：使用 `MiuixIcons.Symbol.*` / `Symbol` / `rememberSymbolPainter` 时必须显式添加 `miuix-icons-symbol` 依赖，禁止猜 Material 图标名。
- **视觉截断与实屏验收口径**：语义树中的 `Text` 即使在视觉上被省略号截断，仍返回完整字符串；编译与 Robolectric 通过**不等于**视觉/手势达标。涉及顶栏、悬浮 Dock、弹层、页面切换、覆盖窗或 `TabRow` 的改动，必须在真机（优先）或模拟器核验浅/深色并截图复核，交付时分开报告编译、单测与真机结果。

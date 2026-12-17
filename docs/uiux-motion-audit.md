# UI/UX 动效规范审核报告

> 审核对象：[`uiux-motion.md`](uiux-motion.md) 及 `main`（`f3382f9`）对应实现。
> 审核依据：Miuix `0.9.5-rc05` 的 `miuix-guidelines`（`references/rules/state-and-performance.md`、`page-shell.md`、`design-system.md`、`workflows.md`）与 `miuix-components`（`overlays-and-windows.md`、`controls-and-menus.md`、`rc05-migration.md`）。
> 现行分册说明：主题专属规范现已拆分至 [`docs/themes/miuix.md`](themes/miuix.md) 与 [`docs/themes/liquid-glass.md`](themes/liquid-glass.md)；本文件作为历史审计证据与 §5 整改台账保留。
> 审核方式：源码静态审计 + 现有测试范围核对；**未进行新的真机帧率/视觉测量**。文中的修复方案为待实施方案，不在本次文档审计中改业务代码。
> 整改记录：见 §5（已实施批次与剩余项）。

## 1. 审核结论

- **规范文本**：**有条件通过**。已整理为独立强制文档 [`uiux-motion.md`](uiux-motion.md)，明确 Miuix 默认分支与玻璃品牌例外、动效角色矩阵、令牌、可见性/低动效要求和验收标准。
- **现有实现**：**不通过**。共发现 **P0 2 项、P1 4 项、P2 2 项**；其中 P0 属于组件/生命周期与页面切换架构级不合规，整改并复审前不能宣称全应用动效已符合 Miuix 规范。

| 级别 | 数量 | 含义 |
| --- | --- | --- |
| P0 | 2 | 违反 Miuix 原生组件/生命周期或页面切换核心规则，阻断动效合规审批 |
| P1 | 4 | 自定义动效绕开原生能力、无限动画治理或令牌不统一，影响一致性与性能 |
| P2 | 2 | 文档漂移与门禁/验证缺口 |

## 2. 不合格/不合规清单（按优先级）

### P0-1 Miuix 弹窗体系未接入：30 处裸 `Dialog(`，20 个文件，近乎全部弹窗无退场生命周期

**规范依据**：`miuix-guidelines` 的 `design-system.md`「使用 Miuix 公开组件」；`overlays-and-windows.md`「Overlay/Window 选型」与「Keep all Overlay*/Window* composables composed while show becomes false so hide animations and onDismissFinished complete」；`rc05-migration.md` 的 `DialogMotion` 预设。

**证据**：

- 源码快照中共有 **30 处 `androidx.compose.ui.window.Dialog(`**，分布在 **20 个 UI 文件**：
  `ApplicationListPage.kt:382`、`ApplicationParameterPicker.kt:86`、`ClipboardSettingsPage.kt:354,471`、`CommandEditor.kt:1693`、`CommandEditorPolicies.kt:421`、`CommandTransferUi.kt:69,132`、`ComponentEditorPage.kt:562`、`FloatingToolButtonEditorPage.kt:488`、`IconPicker.kt:261`、`LogCenterPage.kt:651`、`LogChannelViewerPage.kt:246,305`、`ParamFields.kt:530`、`ParamPickers.kt:181,263`、`PermissionPrompt.kt:125`、`QuickPanelEditorPage.kt:440,679`、`QuickTileEditorPage.kt:417,525,646`、`QuickTilesSettingsPage.kt:428,459`、`SettingsScreens.kt:1052,1415`、`VariableConditionEditor.kt:180`、`VariableManagerPage.kt:145,225`。
- 对比：Miuix 弹窗只有 `CommandEditor.kt:1660` 一处 `WindowDialog`，而且仅在 Miuix 分支使用；玻璃分支 `1692` 仍是 `if (!show) return` + 裸 `Dialog`。
- 常见调用方式是 `if (showXxx) XxxDialog(...)` 或函数开头 `if (!show) return`（如 `FloatingToolButtonEditorPage.kt:390-406`、`QuickTileEditorPage.kt:351-418`、`LogCenterPage.kt:365-405`、`VariableManagerPage.kt:125-128`）。当 `show` 变 `false` 时整个弹窗立即卸载，没有退场帧，也不会收到 `onDismissFinished` 等价阶段。
- 这些裸 `Dialog` 同时绕过 Miuix 的 `WindowDialog` / `OverlayDialog` 宿主、`DialogMotion.Default`/`Glass`、系统安全区/键盘约束和统一预测性返回行为。

**解释**：Miuix 默认体验把“弹窗显隐”建模为带生命周期的组件状态，而不是 Composable 的存在与否。条件卸载会截断退场动画、造成硬切；同时玻璃/默认两套自定义壳与 Miuix 原生对话框动效不一致，违反“优先公开组件”。

**修改方案**：

1. 新增唯一共享封装（建议 `AppDialog.kt`，按宿主需要选择 `WindowDialog` 或 `OverlayDialog`）：参数 `show: Boolean` 始终组合；内容放 `content`；退场清理放 `onDismissFinished`；Miuix 分支使用 `WindowDialog`/`OverlayDialog` 默认 `DialogMotion.Default`（玻璃表面经审批才用 `DialogMotion.Glass` 或 `surface` 槽），不覆盖内部时长。
2. 按文件分批迁移 30 处：先迁移共用组件（`IconPicker`、`CommandTransferUi`、`ParamPickers`、`PermissionPrompt`、`LogConfirmDialog` 等 1 个封装可覆盖多处调用），再迁移页面私有弹窗；禁止再在页面里写裸 `Dialog`。
3. 删除 `if (show) XxxDialog(...)` / `if (!show) return` 写法；父层保持弹窗函数在 `show = false` 时仍在组合树上。涉及状态清理时改用 `onDismissFinished`，避免提前清空标题/草稿导致退场空白。
4. 在 `UiDesignSpecTest` 或新增动效静态测试中禁止业务 UI 文件出现 `Dialog(`（只允许 `AppDialog.kt` 内部或明确白名单），并补退场生命周期回归测试。

**验收**：Miuix 默认态下打开→关闭任意弹窗能看到退场帧；`show=false` 后不立即卸载内容；无裸 `Dialog(` 调用；快速连点开关/切换弹窗不叠两个模态。

---

### P0-2 底部 4 个标签共用自定义 `AnimatedContent` 横滑淡入淡出，违反 Miuix 同级页切换规则

**规范依据**：`miuix-guidelines` 的 `page-shell.md`「Tabs and Pagers」：**2 pages -> smooth `EaseInOut`（~300 ms baseline）**；**3+ pages -> direct switch** via one shared coordinator across tabs & bottom nav；固定同级页边缘 `overscrollEffect = null`。

**证据**：

- `App.kt:399-423` 的 `PageSwitchHost` 对所有页面使用一个 `AnimatedContent`，转场为自定义 `slideInHorizontally/slideOutHorizontally(width / 12)` + `fadeIn(tween(160))` / `fadeOut(tween(120))`，位移动画 `tween(220, FastOutSlowInEasing)` 全部写死。
- `Dests` 为 4 个底部标签（首页/自动指令/一键指令/设置）；全部通过此横滑淡入淡出切换，没有“3+ 页直接切换”，也没有一个共享的同级页选择协调器/`HorizontalPager` 动效政策。
- 同一套 `AnimatedContent` 也承载 `30+` 设置子页切换，导致底部标签与设置详情使用同一幻灯片动效，与 Miuix 默认的原生页面/导航动效不一致。
- `App.kt:774-786` 的玻璃底栏 `NavIcon` 另有 360ms keyframes 弹跳（`1.15f at 140ms`），属于玻璃品牌动效但未登记到统一令牌/例外表。

**解释**：Miuix 的页面切换不是“所有页面都做同一段横向滑动”。同级页有数量阈值：2 页才允许约 300ms EaseInOut，3+ 页应直接切换并保持选中状态稳定；否则高频率底栏切换产生持续大位移动画，既不符合 HyperOS 的克制节奏，也与玻璃/原生组件动效不一致。当前自定义 220ms/160ms/120ms 还是硬编码，无法统一调整。

**修改方案**：

1. 在 `PageSwitchHost` 前增加统一 `PageSwitchPolicy`：Miuix 默认下 `Dests.size >= 3` 的底部标签切换**直接切换**（不加 `AnimatedContent` 位移动画）；仅当确有 2 个同级页关系时使用 `FastOutSlowInEasing`/`EaseInOut` 约 300ms 平移，并复用单一选中态与导航锁。
2. 设置详情层级切换不要复用底部标签动效：走既有预测性返回/导航宿主；Miuix 默认不额外叠加自绘横滑，必要转场交由 Miuix 导航能力。
3. 如需将同级页迁移为 `HorizontalPager`，按 `page-shell.md` 统一选中协调器、2/3+ 策略、边缘 `overscrollEffect = null` 与离屏页不运行动画；不要在每页内部各自持有选中状态。
4. 玻璃模式若保留胶囊底栏/品牌滑动，登记为 §6 例外并只使用令牌（至少把 `220/160/120` 和 `NavIcon` 的 360ms keyframes 统一集中），不能混入 Miuix 默认分支。

**验收**：Miuix 默认 4 个底部标签切换不出现横向滑动；快速连点底栏/返回不残留旧页动效；2 页特例若启用为约 300ms EaseInOut；设置详情返回保留系统预测性返回。

---

### P1-1 锚定菜单/长按菜单仍使用裸 `Popup` 与自研缩放动效，未使用 Miuix 菜单家族

**规范依据**：`miuix-components` 的 `controls-and-menus.md`「Choose a Preference or Menu Family」要求锚定动作/多选菜单使用 `*DropdownMenu` 家族；`overlays-and-windows.md` 规定弹层生命周期和列表弹窗安全区夹紧；`miuix-guidelines` 要求公开组件优先。

**证据**：

- `AnchoredMenu.kt:93-98` 直接使用 `androidx.compose.ui.popup.Popup`，`MenuTransitionHost`（`199-210`）用 `Animatable<Float>` 自研 `0→1`/`1→0` 缩放淡入淡出；`MENU_MIN_SCALE = 0.25f`（`AnchoredMenu.kt:226`）与 `pressOriginTransition` 手动计算 `alpha/scale/transformOrigin`。
- 源码快照中 `OverlayDropdownMenu`/`WindowDropdownMenu`/`OverlayIconDropdownMenu`/`OverlayListPopup` 等 Miuix 菜单调用为 **0**；只有 13 处 `WindowSpinnerPreference`/`WindowDropdownPreference` 选择器。
- `MenuSurface` 虽有平铺/Miuix 分支，但动效仍走自研 `Popup` + 缩放，且无法直接获得 Miuix 列表弹窗的安全区夹紧、返回处理与 `onDismissFinished` 契约。

**解释**：菜单是高频短停留浮层，Miuix 统一了弹层定位、安全区、列表高度和退场/返回生命周期；裸 `Popup` 自研 `0.25→1` 缩放既不是 Miuix 动效参数，也会在边缘、长列表、预测性返回场景与页面其他弹层不一致。

**修改方案**：

1. Miuix 分支按菜单内容迁移：纯动作/多选使用 `OverlayDropdownMenu` / `WindowDropdownMenu` 或图标版，长列表使用 `OverlayListPopup` + `ListPopupColumn`（按宿主是否需要 `Scaffold` 选择 Overlay/Window；不要传外部 `expanded`，由组件自管状态）。
2. `AnchoredMenu.kt` 的 `Popup`/`MenuTransitionHost` 仅保留给玻璃品牌分支；在 Miuix 分支不再进入该路径。
3. 若玻璃自绘菜单保留，补契约测试：`show=false` 保留最后请求完成退场、`onDismissRequest` 返回键关闭、无双重模态；`MENU_MIN_SCALE` 和时长进入 §3 令牌化清单。
4. 迁移后检查所有调用方（长按动作菜单、更多菜单、快捷选择菜单）的 `onDismiss` 清理时点与选中回调，避免 `Popup` 移除后焦点/输入拦截差异。

**验收**：Miuix 默认态所有锚定菜单/长按菜单使用 Miuix 组件且打开/关闭有原生动效；菜单靠近屏幕边缘/底部/键盘时不被裁切；返回键与点外部关闭行为一致；无裸 `Popup` 进入 Miuix 分支。

---

### P1-2 面板/底部弹层/全屏编辑器自绘缩放淡入，未使用 Miuix Sheet/Dialog motion

**规范依据**：`overlays-and-windows.md` 的 `SheetMotion`/`DialogMotion` 预设与 `Keep composed` 规则；`miuix-guidelines` 要求优先公开弹层组件；`rc05-migration.md` 的 `DialogMotion.Glass` 居中/底部附着区分。

**证据**：

- `EditorGlassPanels.kt:49-63` 对所有 `EditorGlassPanel` 使用 `animateFloatAsState(0.96→1, spatial())` 与 `0→1` 透明度 `effect()`；Miuix 分支只是将其画成不透明 `C.Card`（`EditorGlassPanels.kt:88-98`），仍是自绘面板而非 `WindowBottomSheet`/`OverlayBottomSheet` 或其默认 `SheetMotion`。
- `CommandEditor.kt:96-102` 全屏指令编辑器使用 `AnimatedVisibility(fadeIn(effect()) + scaleIn(spatial(), 0.96f))` 进入/退出；Miuix 默认没有使用导航宿主转场。
- 仓库内没有任何 `WindowBottomSheet` / `OverlayBottomSheet` / `GlassBottomSheet` 调用；底部/模态面板全部由自绘 `EditorGlassPanel` 或页面内条件渲染完成。
- `EditorGlassPanel` 的玻璃分支 `drawBackdrop`/`GlassTokens` 本身属于合法玻璃例外，但 Miuix 分支缺少 Miuix 原生弹层动效和生命周期。

**解释**：Miuix 弹层/底部弹层内置 `SheetMotion` 的弹簧、拖拽/返回和遮罩节奏，且玻璃与居中/底部附着有明确预设。自绘 0.96 缩放淡入不仅在 Miuix 模式重复造轮子，还无法使用原生拖拽/取消/滚动联动，顶部栏/底部导航的安全区与焦点行为也不一致。

**修改方案**：

1. 先把编辑器面板按语义分类：底部动作面板 -> `WindowBottomSheet`/`OverlayBottomSheet`（Miuix 默认用 `SheetMotion.Default`）；居中确认/筛选/选择 -> `WindowDialog`/`OverlayDialog`；全屏编辑器 -> 导航栈页面（保留预测性返回）。
2. Miuix 分支不再渲染自绘 `EditorGlassPanel` 缩放层；玻璃分支继续保留现有玻璃外观和 `spatial/effect`，但退场/状态清理按 §2.2 的 `show` 常驻和 `onDismissFinished` 契约实现。
3. `CommandEditorHost` 的全屏缩放/淡入在 Miuix 分支移除，由导航/页面切换策略负责；玻璃分支若保留则统一登记到 §6 例外并复用页面转场令牌。
4. 验证弹层打开时只有一个遮罩/模态、返回键先关弹层再回退页面、键盘弹出时底部面板高度受 IME/安全区约束。

**验收**：Miuix 默认态面板使用对应原生 Sheet/Dialog 且有原生退场/拖拽行为；玻璃分支视觉不回归；全屏编辑器进入/退出不残留遮罩或焦点。

---

### P1-3 无限装饰动画可见性/低动效治理不完整

**规范依据**：`state-and-performance.md`「Motion and High-Frequency State」：动画作用于拥有层；无限协程/动画绑定活跃可见性（离屏或 `alpha = 0` 不会自动取消）；`miuix-guidelines` 要求装饰性动效不承担唯一状态表达。

**证据**：

- `Components.kt:493-495` 的 `ScallopButton` 无条件创建 `rememberInfiniteTransition` 并驱动 `glowA/glowS`（2400ms 反转循环），即使 `running=false` 或页面不可见仍在订阅帧时钟；旋转循环虽只在 `running` 时启动，但也不检查 `rememberMotionEnabled()`。
- `Components.kt:416-426` 的 `rememberMotionEnabled()` 使用 `remember(context)` 一次性读取 `Settings.Global.ANIMATOR_DURATION_SCALE`，应用运行期间系统设置变化不会更新；只在 `AmbientBackground`、`StatusPill`、`Blob`、`staggerIn` 4 处被使用。
- `States.kt:85-87` 的 `LoadingScreen` 900ms 脉冲动画无 `motionEnabled`/可见性门控；`CommandList.kt:459-462` 的 `Spinner` 800ms/700ms 双无限动画为自绘 Canvas；`EdgeHintOverlay.kt:154-169` 使用 `ValueAnimator` 无限重复，虽在 `onDetachedFromWindow` 停止，但未检查系统动画比例且仅按页面方向启动。
- 正面证据：`shimmer(active)` 仅在 `active=true` 时注册无限动画（`Components.kt:665-674`）；`LoadingScreen`/`States` 的脉冲仅加载页可见时挂载；但整体治理依赖各调用点自觉，未形成统一门禁。

**解释**：Miuix 规则明确要求无限动效绑定活动可见性，否则离屏页/暂停态仍消耗帧与电量，且低动效用户仍看到装饰运动。`ScallopButton` 是最明确的现有违规（暂停后光晕仍呼吸）。功能性进度（执行中 Spinner）与装饰性呼吸需区分：前者可保留功能状态，但装饰层必须门控。

**修改方案**：

1. 让 `rememberMotionEnabled()` 观察 `Settings.Global.ANIMATOR_DURATION_SCALE`（如 `DisposableEffect` + `ContentObserver` 或 Compose `MotionDurationScale` 读取），设置变化即时生效；测试可注入假设定值。
2. `ScallopButton` 以 `running && motionOk` 键创建旋转与 `rememberInfiniteTransition`/呼吸；`running=false` 直接渲染静态状态。`LoadingScreen` 脉冲在 `motionEnabled=false` 时显示静态图标；`EdgeHintOverlay` 根据动画比例停/启并确保隐藏/离屏即 `stopMotion()`。
3. 区分 `Spinner`（功能性加载）与装饰 breathing：功能性加载在 Miuix 模式优先改用 `CircularProgressIndicator`，玻璃模式保留自绘；自绘实现必须绑定挂载/可见且不跨离屏页运行。
4. 为无限动画加回归测试：切换 tab/关闭 gl/暂停引擎后无动画帧请求（可通过测试注入帧时钟计数或 Robolectric 可见状态断言）；`ANIMATOR_DURATION_SCALE=0` 时装饰动画归零。

**验收**：引擎暂停、页面离屏、应用低动效设置下，无装饰性无限动画继续订阅；恢复可见/开启后正常恢复；功能状态仍由文字/图标/semantics 可读。

---

### P1-4 自定义动效时序、缩放和弹簧值散落，缺少统一令牌

**规范依据**：`state-and-performance.md` 要求优先原生组件动效、避免每帧/分散实现；规范文档要求单一来源；`miuix-components` 的 Miuix 默认 `DialogMotion`/`SheetMotion` 预设有明确语义，不应在业务层重写。

**证据**（`main` `f3382f9` 扫描）：

- 仅 `Tokens.kt:385-388` 定义 `spatial()`（0.8/380）与 `effect()`（1/1600）。
- 自定义硬编码时序/缩放：`App.kt:410,415,418`（220/160/120ms）、`App.kt:779`（360ms keyframes）、`Components.kt:299`（3200ms）、`Components.kt:489`（20_000ms）、`Components.kt:494-495`（2400ms）、`Components.kt:670`（1100ms）、`States.kt:87`（900ms）、`CommandList.kt:461-462`（800/700ms）、`EdgeHintOverlay.kt:161`（1150ms）、`AnchoredMenu.kt:226`（`MENU_MIN_SCALE=0.25f`）。
- 拖起初次回位 `spring(0.78f, 420f)` 在 `DragReorderColumn.kt:168,177` 与 `CommandEditor.kt:1548,1557,1955,1964` 重复；`Components.kt:609,617` 另有 `spring(0.45/500)` 和 `spring(1/300)` 特例。
- `EditorGlassPanel` 的 `0.96f` 初始缩放也散落在调用点（`EditorGlassPanels.kt:50`）。

**解释**：并非所有自定义数值都天然错误；例如 `spatial()`/`effect()` 已经是项目玻璃品牌的统一基础。但大量时长/缩放/弹簧散落在页面和组件中，无法审计“哪些是 Miuix 默认、哪些是玻璃品牌例外”，后续容易继续复制导致动效漂移，也无法有依据地做低动效和性能审查。

**修改方案**：

1. 在 `Tokens.kt` 增补/归档明确的动效令牌（或独立 `MotionTokens.kt`）：Miuix 原生预设只引用组件默认，不复制数值；玻璃自定义令牌至少包括 `GlassPageSwitch`、`GlassPanelEnter/Exit`、`GlassMenuScale`（0.25）、`DragLiftScale`（1.01）、`DragReturnSpring`（0.78/420）、装饰循环时长表。
2. 将 `App.kt`、`Components.kt`、`States.kt`、`CommandList.kt`、`EdgeHintOverlay.kt`、`AnchoredMenu.kt` 中原始数值替换为令牌，或在 §6 例外表逐项登记“仅玻璃/仅装饰”的理由与允许值。
3. 与 P0-2/P1-1/P1-2 联动：动效迁移为 Miuix 原生组件后删除对应自定义数值，只保留玻璃品牌分支令牌。

**验收**：`grep` 页面/组件层无新增散落 `tween(数字)`/`spring(damping..., stiffness...)` 直接字面量（除 `Tokens.kt` 与已登记例外封装）；动效改动只需改令牌一处。

---

### P2-1 动效规范缺少自动门禁与回归测试

**规范依据**：`docs/design-system.md` §8 的强制规则体系；`miuix-guidelines` 的 UI Review 证据表要求把结构/交互/运行时结论分开。

**证据**：

- `UiDesignSpecTest.kt` 现有规则只检查颜色/圆角/字号/图标/玻璃参数/页头/布局源码，没有动效规则，也没有禁止裸 `Dialog`/`Popup` 或 `if (show) Dialog` 的静态检查。
- 现有 `FloatingToolDragReorderTest` 覆盖了长按拖动顺序持久化，但没有覆盖弹窗退场、页面切换策略、低动效/无限动画停止、菜单打开/返回等动效行为。
- 本次审核只能给出源码静态结论；没有新的帧率/掉帧/真机视觉测量。

**解释**：没有自动门禁时，本报告中的 P0/P1 会随新页面继续扩散；只靠“编译通过/截图看一次”无法防止弹窗硬切或再把 4 个底部标签套上横滑动效。

**修改方案**：

1. 在 `UiDesignSpecTest` 增加源码规则（白名单仅 `AppDialog.kt` 等封装）：禁止业务 UI 裸 `Dialog(`、裸 `Popup(`（Miuix 分支）、`if (show)` 包裹弹层；检查页面切换不使用无策略 `AnimatedContent`（该项可能需要人工评审 + 测试双轨）。
2. 增加 Compose/Robolectric 动效回归：`show=false` 弹窗组件保持组合至 `onDismissFinished`（可通过回调/内容节点寿命断言）、3+ 标签切换无转场、低动效设置下装饰动画静止、记录拖拽阈值/回位持久化。
3. 在真机/模拟器补视觉验收：弹窗关闭退场帧、底部面板、锚定菜单、页面切换、后台/暂停态无限动画；性能优化需给出实际帧率/耗电测量，不用源码推断替代。

**验收**：上述静态和 Robolectric 用例加入 CI 快速守卫；真机验收截图/录屏归档到输出目录并在 PR 标出实际执行范围。

---

### P2-2 动效文档与实现存在漂移：`docs/task-chain.md` §4.2 描述未落地能力

**规范依据**：`AGENTS.md`「改哪里，先读哪篇」要求现行文档与源码一致；`workflows.md` 的 UI Review 先核对目标源码再给结论。

**证据**：

- `docs/task-chain.md:270-284` 的「4.2 拖动整块」写有“整棵子树跟随手指、原位置留半透明占位、落点任意层同级插入线 + 目标缩进提示、拖到块头右侧热区放入块内、拖进子树变红回弹、break 拖出循环提示”等。
- 当前 `CommandEditor.kt` 的 `ActionList`/`ActionTreeRow` 及共享 `DragReorderColumn.kt` 的实际行为是：列表同级预览顺序、`animatePlacement()` 让位、拖起行顶部 2dp 主色插入线、`graphicsLayer` 浮层阴影，**没有**半透明占位、整棵子树跟随、跨层级热区放入块/缩进提示和 `break` 约束手势。
- `docs/task-chain.md:280` 的“长按行可在同级拖动排序”与当前一致；但“4.2”整体像未来态蓝图，不是现行实现规范。

**解释**：把未实现的跨层级拖拽蓝图写成现行规范，会误导实施者按不存在的交互改代码，也会让本次审核的“动效规范”与真实行为不一致。需要先标明实现状态或拆成“现行列表排序”与“待实现蓝图”。

**修改方案**：

1. 将 `docs/task-chain.md` §4.2 拆为「已实现：同级行整行长按拖动排序（共享 `DragReorderColumn` 契约，含插入线/浮层/自动滚动，无半透明占位）」与「待实现蓝图（跨层级整棵子树拖动、缩进提示、放入块内、break/子树约束）」并明确状态。
2. 本次动效规范只引用已实现行为；跨层级拖动若未来实施，先按 `miuix-guidelines` 评估是否引入可复用的拖拽组件/状态所有者，再改规范与测试。
3. 在 `AGENTS.md` 的文档索引标注动效规范入口与审核报告，避免继续以旧段落作为实现依据。

**验收**：文档中每条拖拽描述均能在 `DragReorderColumn.kt` / `CommandEditor.kt` 找到对应代码或明确标为“待实现”；未来态计划不与现行强制门禁混淆。

---

## 3. 已核对为合规/合理的部分

- **玻璃静态颗粒**：`GlassTheme.kt:167` 明确静态噪点，未逐帧动画；`AmbientBackground` 以 30fps 节流并有 `motion` 门控（`AmbientBackground.kt:25-42`）。
- **展开/收起**：`CommandEditorPolicies.kt:111,160,546` 使用 `AnimatedVisibility + expandVertically/shrinkVertically(spatial()) + fadeIn/out(effect())`；静态内容不靠动画传达状态。
- **列表拖动（共享层）**：`DragReorderColumn`/`CommandEditor.ActionList` 已共享抬起背景、圆角、阴影（Miuix 3dp/玻璃 10dp）、顶部 2dp 主色插入线、半行阈值、松手提交和边缘自动滚动；`FloatingToolDragReorderTest` 覆盖持久化/阈值/真实点按。
- **选择器原生动效**：`CommandEditorPolicies`、`CommandHooksEditorPage`、`CommandQuitEditorPage`、`FloatingToolEditorPage` 等已使用 13 处 `WindowSpinnerPreference`/`WindowDropdownPreference`；`ComponentEditorPage` 使用原生下拉，未全部堆叠自定义 `TabRow`。
- **Snackbar 统一通道**：`AppSnackbar.kt` 根部 Miuix `SnackbarHost` + 玻璃胶囊二分支；UI 层无新增直接 `Toast` 路径（本次检查有既有约束回归）。
- **Miuix 滚动链**：根页面与编辑器 `scrollEndHaptic().overScrollVertical()` 链路存在；本次报告不重复列出既有滚动缺陷（需后续单独按 `page-shell.md` 验证连接唯一性）。

## 4. 建议整改批次（给出实施顺序，不在本次改代码）

1. **Batch A（P0-1 弹窗底座）**：新增 `AppDialog` 共享封装 + 先迁移 `IconPicker`/`LogConfirmDialog`/`PermissionPrompt` 等高复用弹窗 + 静态禁用裸 `Dialog`；每迁一组跑定向 UI 测试。
2. **Batch B（P0-2 页面策略）**：拆分底部标签与详情路由转场；Miuix 4 标签直接切换，2 页特例 300ms；玻璃品牌例外令牌化并登记。
3. **Batch C（P1-1/P1-2 菜单与面板）**：Miuix 分支迁 `*DropdownMenu`/`*ListPopup`/`WindowBottomSheet`；玻璃自绘菜单/面板保留并由 `onDismissFinished`/`show` 常驻约束。
4. **Batch D（P1-3/P1-4）**：`rememberMotionEnabled` 可观察 + 无限动画门控 + 动效令牌集中 + P2-1 测试门禁；最后修 `docs/task-chain.md` §4.2 漂移。
5. 每批合并前以真机/模拟器验证对应动效并记录实际执行范围；P0/P1 全部关闭后再把本报告状态改为“复审通过”。

## 5. 整改执行记录（alpha257）

**状态：P0/P1 已完成代码整改；静态门禁已补；尚待真机/模拟器视觉复审与运行时退场/性能验收，不宣称全应用合规。**

- **P0-1 已关闭**：新增 `AppDialog.kt`（Miuix 分支 `WindowDialog` + `DialogMotion.Default`，玻璃分支保留品牌表面并等待退场完成）。30 处业务裸 `Dialog(` 全部迁移（唯一平台 `Dialog` 只在 `AppDialog.kt` 内部）；调用方改为 `show = ...` + 保留最后数据，删除 `if (show) XxxDialog` / `if (!show) return` 截断。
- **P0-2 已关闭**：`PageSwitchHost` 在 Miuix 分支 4 个标签直接切换（`key(activePageKey) { pageContent(...) }`）；玻璃 `AnimatedContent` 保留为品牌例外并使用 `MotionTokens.GlassPage*`。
- **P1-1 已关闭**：Miuix 的锚点菜单、`OverlayMenu`、`ItemQuickMenu`、长按 `CommandMenuOverlay`、`CommandCreateMenu` 统一走 `WindowListPopup` + `DropdownImpl`；`MenuTransitionHost` / `MenuSurface` 的玻璃动效仅在玻璃模式分支执行。
- **P1-2 已关闭**：`EditorGlassPanel` Miuix 底部面板使用 `WindowBottomSheet`，居中面板使用 `AppDialog`/`WindowDialog`；`CommandEditorHost` Miuix 分支不再自定义缩放淡入；玻璃面板保留自绘表面并增加 `show` 退场生命周期。
- **P1-3 已关闭**：`rememberMotionEnabled()` 观察系统 `ANIMATOR_DURATION_SCALE`；`ScallopButton` 旋转/光晕、`LoadingScreen` 脉冲、`Spinner`、`shimmer` 均受低动效门控；`EdgeHintOverlay` 启动前检查动画比例；`Blob`/`AmbientBackground` 维持活跃可见性门控。
- **P1-4 已关闭**：新增 `MotionTokens` 集中玻璃页面/弹窗/面板/菜单/装饰循环/拖拽回位/按压弹簧令牌；`grep` UI 源码无未令牌化的 `tween(数字)` 或 `spring(dampingRatio=...)` 字面量。
- **P2-1 部分关闭**：`UiDesignSpecTest` 新增 `rawDialog` 冻结规则（基线 0）及动效宿主断言（`WindowDialog`/`WindowListPopup`/`DropdownImpl`/`WindowBottomSheet`/`key(activePageKey)`/低动效门控）；Robolectric 测试 harness 支持原生弹窗窗口布局。待补：真实帧率/掉帧测量、退场生命周期和低动效专项运行时回归、真机录屏验收。
- **P2-2 已关闭**：`docs/task-chain.md` §4.2 拆为「同级列表拖动排序（已实现）」与「跨层级整块拖动（蓝图，尚未实现）」，与 `DragReorderColumn`/编辑页实现一致。

**本轮验证范围**：`UiDesignSpecTest`、`ActionButtonsTest`、`EditorPanelMiuixTest`、`UiLayoutAuditRegressionTest`、`CommandCreateMenuLayoutTest` 及菜单/弹窗/面板/编辑器定向 UI 回归批次全部通过；未运行模拟器/真机帧率或视觉测量，故保留“待真机复审”。

## 6. 补充审查：全局剪贴板浮窗（2026-12-17）

**审查对象**：`system/clipboard/ClipboardOverlay.kt`、`ClipboardOverlayScreen.kt` 与浮窗截图；依据 `miuix-guidelines` / `miuix-components`（`0.9.5-rc05`）。**结论：Miuix 分支不通过；整改已完成静态验证，待真机复审。**

| 问题 | 证据 | 整改 |
| --- | --- | --- |
| Miuix 分支没有原生 BottomSheet/弹层宿主，关闭即 `removeView` | 旧实现只包 `MiuixTheme`，自绘遮罩/拖拽/`BackHandler`，关闭无退场 | 覆盖窗根部 `MiuixScaffold` + `OverlayBottomSheet` 承载面板、`OverlayDialog` 承载详情；`onClose` 变为关闭请求，`show=false` 后等 `onDismissFinished` 再 `finishHide()`；保留超时兜底；Miuix 分支移除竞争 `BackHandler` |
| 自绘控件与过小触控目标 | 旧实现 `OverlayIconButton` 36dp、`RowIconAction` 32dp、`FilterChip` 与清空文字约 26dp、`BasicTextField` 搜索 | Miuix 分支改用原生 `IconButton`（≥40dp）、`TabRowWithContour`、`MiuixTextField`、`Card`、`Button`/`TextButton`、`OverlayDialog`；玻璃分支操作区也扩到 40/48dp |
| 图标/动效令牌越界 | 快捷指令图标 18dp、置顶与详情图标 `C.Primary`、搜索 `tween(220)` 与拖拽 `108dp`/`1_100f` 字面量 | 图标统一 16/20/24dp 且行内用 `C.OnSurfaceVar`；玻璃搜索/拖拽改走 `MotionTokens.GlassClipboardSearchMs` / `GlassSheetDismissDp` / `GlassSheetDismissVelocity`，玻璃退场用 `GlassDialogExitMs`；Miuix 分支不执行自绘动画 |
| 安全区与系统栏双重处理 | 旧实现 `LAYOUT_NO_LIMITS` + 手动 `navigationBarsPadding().imePadding()`，未设系统栏图标外观 | Miuix 分支由 `OverlayBottomSheet` 默认安全区/IME 处理，不再手动叠加；覆盖窗附加时按 `C.dark` 设置状态栏/导航栏图标明暗（状态栏位于遮罩上、导航栏随面板背景） |
| 门禁漏扫 `system/clipboard` | `UiDesignSpecTest.uiSources()` 只扫描 `ui/` | 扫描范围扩展到 `ClipboardOverlayScreen.kt`、`ClipboardOverlay.kt`，并新增浮窗宿主/详情 `OverlayDialog`/`TabRowWithContour`/`onDismissFinished`/搜索原生输入断言；新增 `ClipboardOverlayMiuixTest` 验证原生宿主渲染、搜索框聚焦与退场清理 |

**验证范围**：`ClipboardPrivacyContractTest`、`ClipboardOverlayBackTest`、`ClipboardOverlayMiuixTest`、`UiDesignSpecTest` 及全量 debug 单测；未运行真机/模拟器视觉与手势验收，保留待真机复审。

**保留项**：剪贴板浮窗文案仍按仓库现状硬编码中文，未单独迁移 `strings.xml`（避免在全局文案规范未统一前形成局部特例）；Miuix 分支返回键统一按 `OverlayBottomSheet` 语义关闭面板，搜索可通过原生搜索框尾部清除按钮收起。真机/模拟器视觉与手势验收尚未执行。

### 6.1 alpha258 真机崩溃与 alpha259 修复

- **现象**：用户真机打开全局剪贴板浮窗（Miuix 分支）立即闪退；`channels/crash/2026-12-17.log` 显示 `java.lang.IllegalStateException: No NavigationEventDispatcher was provided via LocalNavigationEventDispatcherOwner`，栈顶为 Miuix `OverlayBottomSheet` 的 `NavigationBackHandler` 首次组合。
- **根因**：覆盖窗 `ComposeView` 使用 application context，不经过 `ComponentActivity`，只注入了 Lifecycle/SavedState/OnBackPressedDispatcher owner，没有 `NavigationEventDispatcherOwner`；Robolectric 用例此前在 `ComponentActivity` 中运行，Activity context 自带 owner，未覆盖这一差异。
- **修复**：`OverlayWindow` 实现 `NavigationEventDispatcherOwner`（`NavigationEventDispatcher` + `DirectNavigationEventInput`，fallback 回到 `OnBackPressedDispatcher`）；覆盖窗根部通过 `OverlayNavigationOwnerProvider`（`LocalNavigationEventDispatcherOwner`）显式提供 owner；`OverlayBackContainer` 的平台返回转发到 owner，再由 `DirectNavigationEventInput.backStarted/backCompleted` 驱动 Miuix `NavigationBackHandler`，无处理器时走 fallback；窗口移除时 dispose dispatcher。新增 `ClipboardOverlayNavigationOwnerTest` 用 application context 的 `ComposeView` 复现真实窗口组合并断言不崩溃。
- **真机验收**：alpha259 需用户在真机确认打开浮窗、返回、外部点击、搜索、复制/输入与关闭均正常。


### 6.2 alpha259 标签截断反馈与 alpha260 修复

- **现象**：真机截图显示 Miuix 浮窗顶部四个分类标签中「已置顶」「一键指令」出现省略号，标签间距与左右留白也显得拥挤。
- **根因**：Miuix `TabRow` 默认最小宽度 76dp、每个标签左右各 12dp 内边距，且使用 body1 字号；360dp 屏减去浮窗左右 16dp 后，四个等宽标签每项约 75dp，扣掉 24dp 内边距只剩约 51dp，不足以放下 4 个中文字符。
- **修复**：改用同属 Miuix 原生组件的 `TabRowWithContour`（最小 62dp / 最大 84dp、无标签内边距、body2 字号，四标签在 360dp 下各约 78dp，可完整显示「全部 / 已置顶 N / 链接 / 一键指令」）；标签仍保留原生 `Role.Tab`、选中态与水平滚动能力。`UiDesignSpecTest` 断言更新为 `TabRowWithContour`，规范见 `docs/design-system.md` §14。

### 6.3 经验沉淀与门禁补强

- **应用上下文是独立测试面**：`ComponentActivity` 测试会自带 `NavigationEventDispatcherOwner`，无法证明 `WindowManager` 覆盖窗可用；覆盖窗改动必须跑 application context `ComposeView` 用例。
- **语义不等于可见文本**：Compose `Text` 的语义仍返回完整字符串，`TabRow` 视觉截断不会被语义断言捕获；四标签布局要按实际宽度/截图确认。已把宿主与 `TabRowWithContour` 经验写入 `docs/design-system.md` §15、`docs/uiux-motion.md` §5，并要求在 `AGENTS.md` 中先调用 `miuix-guidelines` 与 `miuix-components` skill。

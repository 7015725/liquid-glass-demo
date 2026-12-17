# UI/UX 动效规范

> 定位：`docs/design-system.md` 的动效分册，约束应用内页面、弹层、菜单、反馈、列表拖动与装饰动效。
> 基线：Miuix `0.9.5-rc05`（commit `a5e9370f2d553ff5c5c2c559df088a4312b0eced`）的 `miuix-guidelines` 与 `miuix-components`。
> 执行要求：改 UI/动效前先调用 `skill_view(name='miuix-guidelines')` 与 `skill_view(name='miuix-components')`，用后者核对精确 API/参数/宿主播（`AGENTS.md`「Miuix Skill 调用规范」）。
> 审核状态：规范文本**有条件通过**；现有实现 P0/P1 静态整改与自动门禁已完成，真机视觉/帧率复审前仍不得宣称全应用动效已符合 Miuix 规范。整改清单与记录见 [`uiux-motion-audit.md`](uiux-motion-audit.md)。

本规范使用 `MUST`（强制）、`SHOULD`（推荐）、`MAY`（可选）。用户明确需求优先于规范；无法遵守时必须记录例外理由、替代行为和审批状态。

## 1. 原则

1. **原生优先（MUST）**：Miuix 默认模式直接使用 Miuix 公开组件及其自带动效（`WindowDialog` / `OverlayDialog`、`WindowBottomSheet` / `OverlayBottomSheet`、`*DropdownMenu` / `*ListPopup`、`NavigationBarItem` / `FloatingNavigationBar` / `FloatingNavigationBarItem`、`TopAppBar`、`Switch` / `Slider` / `TabRow` 等），不得用自绘控件复制内部动效。
2. **动画作用于拥有层（MUST）**：位移、缩放、透明度放到 `graphicsLayer` / `draw` / 已测量布局，不在每帧把高频值写回组合状态；`derivedStateOf` 只处理粗粒度阈值（如 `scroll > 0`），不读取连续浮点滚动值。
3. **退场必须有生命周期（MUST）**：弹窗、弹层、菜单、Snackbar 在 `show = false` 时保持组合直到退场动画完成；有 `onDismissFinished` / 清理回调的组件以回调作为清理时点，禁止 `if (show) Dialog`、`if (!show) return` 截断动画。
4. **无限动效绑定可见状态（MUST）**：旋转、呼吸、光晕、抖动、扫描线等无限动画只在对应元素可见且处于活跃状态时运行；离屏页、`alpha = 0`、暂停/停止状态不得偷偷订阅帧时钟。
5. **低动效可读（MUST）**：遵循系统 `ANIMATOR_DURATION_SCALE` / Compose `MotionDurationScale`；装饰性动画在系统关闭动画或应用低动效设置下停止或缩减，状态仍必须通过文字、图标、颜色或语义表达出来，不得只靠动效传达。
6. **单一来源（MUST）**：自定义玻璃动效只使用 `Tokens.kt` 的 `spatial()` / `effect()` 或本文件批准的动效令牌；禁止在页面散落新的魔法 `tween`、弹簧参数与缩放常量。Miuix 原生控件保持默认 `DialogMotion` / `SheetMotion`，不覆盖其内部时间曲线。
7. **触觉与手势一致（SHOULD）**：长按抬起、滚动边缘、下拉刷新只在组件拥有者层调用一次触觉/滚动回调；禁止双重 `NestedScrollConnection` 或同一手势多层触发。

## 2. 动效角色与组件矩阵

| 场景 | Miuix 默认（MUST） | 玻璃模式（允许品牌化，但遵守 §3/§4） | 禁止 |
| --- | --- | --- | --- |
| 底部导航/同级页切换 | `3+` 个同级页面直接切换；仅 `2` 页关系允许约 `300 ms` 的 `EaseInOut` 平移动画，并由单一协调者持有选中态与导航锁 | 可保留 `LiquidBottomTabs` 自定义胶囊动效，但同一时刻只动画一个激活态，且低动效设置下关闭位移动画 | 用 `AnimatedContent` 给 4 个底部标签都套横向滑动 + 淡入淡出；每页各自维护选中态或导航锁 |
| 导航栈/详情路由 | Miuix 导航宿主与原生返回进度/predictive back；返回和转场由导航拥有者统一处理 | 现有 `rememberPredictiveBackModifier` 可保留，但只作为玻璃视觉层，不建立第二套返回栈 | 页面自己拦截返回并播放一套独立退场动画 |
| 对话框 | `WindowDialog` 或 `OverlayDialog`（按宿主选择），保持 `show` 常驻组合；使用 `DialogMotion.Default`（居中为大屏/默认缩放淡入淡出）；`DialogMotion.Glass` 仅用于玻璃表面 | 可使用带玻璃 `surface` 的 Miuix 宿主或经审批的玻璃外观，但退场/生命周期仍按 Miuix 契约 | 在 Miuix 分支继续用 `androidx.compose.ui.window.Dialog` + `if (show)`；弹窗卸载即消失 |
| 底部弹层/模态面板 | `WindowBottomSheet` 或 `OverlayBottomSheet`，使用 `SheetMotion.Default`；保持 `show` 常驻组合；玻璃模式 `GlassBottomSheet` 使用 `SheetMotion.Glass` | `EditorGlassPanel` 等自绘玻璃面板可作为玻璃模式例外，但必须有抬起/退场时长令牌、遮罩同步与返回取消 | Miuix 分支用自绘 `animateFloatAsState` 缩放 + 淡入代替 Miuix 弹层；弹层打开时叠多个页级弹层 |
| 锚定菜单/长按菜单/列表弹窗 | `OverlayDropdownMenu` / `WindowDropdownMenu` / `OverlayIconDropdownMenu` / `OverlayListPopup`（按内容与宿主选型），保留安全区夹紧、键盘/返回与原生菜单动效 | `MenuTransitionHost` / `AnchoredMenu` 可作为玻璃模式品牌菜单；保留最后一次 request 播放退场，以 `spatial()` 进入、`effect()` 退出 | Miuix 模式继续用裸 `Popup` + 自定义 `Animatable` 缩放（如 `MENU_MIN_SCALE = 0.25f`）且不迁移菜单组件 |
| 展开/收起（策略、检查项、分组） | `AnimatedVisibility` + `expandVertically(spatial())` / `shrinkVertically(spatial())` + `fadeIn/out(effect())` 或原生行展开 | 同左；动效参数来自令牌 | 点击后直接 `if (expanded)` 硬切内容；不同页面各自定义一套时长 |
| 按钮/行按压 | Miuix `Button` / `IconButton` / `Row` 自带反馈；不额外叠第二套 scale/alpha | 现有 `pressable(0.92f–0.98f)` 使用 `spatial()`，同一节点不重复叠加 | 为 Miuix 原生按钮再包一层 `pointerInput` 缩放；按下无反馈或颜色/语义不同步 |
| 字段清除、开关、滑块 | `Switch` / `Slider` / `TextField` / `SearchClearButton` 等原生契约 | `LiquidToggle` / `LiquidSlider` / `InlineClearButton` 保持现有品牌动效 | 用文字按钮替代开关/滑块；清除按钮自绘尺寸 |
| 滚动、回弹、刷新 | 列表/页滚动拥有者只挂一条 `scrollEndHaptic()` + `overScrollVertical()` 链路；`PullToRefresh` 自己拥有 connection 时列表不再重复挂 | 玻璃滚动可保留自定义渐变遮罩，但不得重复消费滚动手势 | 同时安装两份 Overscroll/刷新连接；在 Miuix 底栏叠画底部渐隐动画 |
| 列表长按拖动排序 | 无原生等价组件时允许共享自定义；整行长按，拖起行实底 `C.Card` + `Corners.Md` + 阴影（Miuix 阴影 ≤ 3dp + 1dp 描边）+ 顶部 2dp 主色插入线；越过邻居半行（行高 + 间距）才换位；松手一次提交，页面视口 72dp 边缘自动滚动 | 同左；玻璃阴影 10dp；拖起期间屏蔽行内按钮 | 增加拖拽把手；拖起用 `C.Tonal` 灰块掩盖浮层；按原位置/未过半行就提前换位 |
| 加载/进度 | 能用 Miuix `CircularProgressIndicator` / `LinearProgressIndicator` 时优先原生；`LoadingScreen` 若是应用冷启动独占页，可保留既有脉冲但必须受低动效/可见性约束 | 保留自绘 `Spinner` 作为玻璃品牌元素，但不得在离屏持续运行 | 在 Miuix 页面里自绘 Canvas 旋转器替代原生进度控件；无限加载动画在页面不可见时仍运行 |
| 应用内提示 | 根部 `SnackbarHost` 原生显示；短反馈与去重由 `AppFeedback` 统一 | 根部玻璃胶囊 `AnimatedVisibility`，使用 `effect()` / `spatial()`；离开/切换时保持宿主在根部 | 页面直接 `Toast.makeText`；在页面内部另挂第二套 Snackbar 实现 |
| 玻璃装饰环境动效 | 不在 Miuix 模式运行 | `AmbientBackground` 低频（约 30fps）、`Blob` 仅在 `active && motionEnabled` 时运行动画；颗粒噪点必须静态 | 逐帧变化颗粒/噪点；环境光斑或光晕在后台/不可见时运行 |

### 2.1 页面与导航动效的判定

- **同级页数量先判定再选动效**：底部 4 个标签属于 `3+` 同级页，按 Miuix 规则直接切换；不得把“所有页面切换都有滑动动画”当成通用规则。
- **2 页关系**才使用约 `300 ms` 的 `EaseInOut` 平移；进入/退出语义由同一导航拥有者决定，不能在页面里手写方向。
- 若使用 `HorizontalPager` 承载同级页：固定同级页边缘 `overscrollEffect = null`，保留内部列表自己的滚动/刷新；不预组合/运行离屏页扫描或动画，除非有明确性能与状态保留依据。
- 设置详情层级变化属于导航栈/详情路由，不套用底部标签的滑动规则；用原生导航/系统预测性返回，页面仅消费结果。

### 2.2 弹层动效的判定

- **先决定表面拥有者**：需要页面 `Scaffold` 弹层宿主且受页面范围约束 -> `Overlay*`；仍在 Activity 窗口内但跨页面/需要独立窗口 -> `Window*`。若宿主自身已经是独立 `WindowManager` 覆盖窗（如全局剪贴板浮窗），覆盖窗就是窗口拥有者：在覆盖窗根部放入透明 `MiuixScaffold`，内部使用 `OverlayBottomSheet` / `OverlayDialog`，不要用 `Window*` 在 application context 里再创建平台 Dialog。不要为了省宿主而在 Miuix 页面直接使用裸 `Dialog`/`Popup`。
- **覆盖窗生命周期**：覆盖窗中的 Miuix 面板关闭时只置 `show = false`，等 `Overlay*` 的 `onDismissFinished` 后再 `WindowManager.removeView` 并销毁 lifecycle；禁止点击关闭立即卸载，也禁止在 Miuix 分支另挂一套 `BackHandler`/外部点击遮罩与 `Overlay*` 争抢返回。玻璃分支保留自绘面板时必须同样使用 `MotionTokens` 退场时长并在退场完成后清理窗口。覆盖窗 ComposeView 使用 application context 时必须显式提供 `NavigationEventDispatcherOwner`（`LocalNavigationEventDispatcherOwner`），并把平台返回转发到 `DirectNavigationEventInput`；漏提供会在 Miuix `NavigationBackHandler` 首次组合时直接崩溃。
- **先决定动效预设**：居中对话框用 `DialogMotion.Default`（居中 `Glass` 复用默认缩放/淡入淡出，`0.8` 起始缩放，进入约 `300 ms`、退出约 `200 ms`）；底部附着玻璃弹层用 `SheetMotion.Glass` 的弹簧预设（进入约 `0.84` 缩放/`300 ms`，退出约 `0.97`/`330 ms`）。预设由组件默认提供，业务层不得复制数字或覆盖重启。
- **退场完成再清理**：需要重置草稿/焦点/请求状态时使用 `onDismissFinished`，不要在 `show = false` 的同一次重组中立即清掉内容或卸载宿主。
- **同一时刻只保留一个页级模态**：`ActiveAppOverlay` 或各页唯一 overlay 槽位互斥，避免两个弹层各自播放进入/退场造成双遮罩、双返回争抢。

### 2.3 列表拖动的共享契约

- 唯一共享实现：`DragReorderColumn`（悬浮工具按钮列表、按钮配置页单击/长按任务列表）与指令编辑页既有动作/配置列表遵循同一抬起、阈值、插入线、阴影、松手提交与边缘自动滚动契约。
- 排序必须有稳定 key（实体 id / 稳定行 id），不得用会随排序变化的下标作 `key`；松手后才写父状态，拖动过程只更新本地预览顺序。
- 支持拖动排序的列表不再重复显示「上移/下移」图标按钮；删除保留并遵守删除语义。

## 3. 动效令牌

### 3.1 已有共享令牌（唯一定义在 `androidApp/src/main/java/com/flowglass/demo/ui/Tokens.kt`）

| 令牌 | 定义 | 用途 |
| --- | --- | --- |
| `spatial()` | `spring(dampingRatio = 0.8f, stiffness = 380f)` | 位移、缩放、尺寸、页面/面板位置变化、拖起初次抬起 |
| `effect()` | `spring(dampingRatio = 1f, stiffness = 1600f)` | 透明度、颜色、淡入淡出、轻量反馈 |
| `pressable(scale)` | 现有 `0.92f–0.98f` 按压比例 | 玻璃自绘按钮/行按压；同一节点只调用一次 |
| `DragReorder` 抬起 | 行高 + 间距的 50% 阈值；松手回位 `spring(0.78f, 420f)`（应提升为共享令牌） | 列表长按拖动排序 |

### 3.2 Miuix 默认预设（由 Miuix 组件拥有，业务禁止重写）

| 场景 | 规范值/契约 | 说明 |
| --- | --- | --- |
| 同级页切换 | 2 页：`EaseInOut`，约 `300 ms`；3+ 页：直接切换 | 由共享导航拥有者执行；非逐页自建 |
| 居中对话框 | `DialogMotion.Default`（Glass 居中复用默认缩放/淡入淡出） | 起始缩放 `0.8`；进入约 `300 ms`、退出约 `200 ms` |
| 底部附着玻璃弹层 | `SheetMotion.Glass` 弹簧预设 | 进入 `0.84` / 约 `300 ms`；退出 `0.97` / 约 `330 ms` |
| 玻璃底部弹层头部 band | 线性 `100 ms` 渐隐 | `scrollOffset() > 0.5f` 触发；每次 dismiss session 重置 |
| 滚动/回弹/触觉 | `scrollEndHaptic()` + `overScrollVertical()` | 一个滚动容器只有一条链；刷新拥有 connection 时不重复 |

### 3.3 自定义品牌动效（仅玻璃模式允许，必须令牌化）

以下属于项目品牌例外，须在 §6 例外表登记并使用共享令牌/明确常量，不得进入 Miuix 默认分支：

- 环境光斑 `AmbientBackground`：低频约 30fps，随主题/模式变化；不可见或低动效时停止。
- 玻璃英雄按钮 `ScallopButton` 旋转/光晕：仅玻璃模式；旋转 20s 线性循环、光晕 2400ms 呼吸，必须由运行状态 + 可见性 + 低动效共同门控。
- 玻璃胶囊底栏 `LiquidBottomTabs`、玻璃滚动遮罩、胶囊提示/菜单的缩放淡入淡出。
- `DragReorderColumn` 的整行拖动、`EditorGlassPanel` 的玻璃面板抬起/退场（若保留自绘玻璃实现）。

## 4. 可见性、低动效与性能约束

- 无限动画以 `running/active`、页面/弹层可见性、`motionEnabled` 为键；动画协程或 `Animatable` 在键变化时取消并回到静止值。不得依赖“离屏页面自然暂停”来省帧。
- `rememberMotionEnabled()` 必须能观察系统 `ANIMATOR_DURATION_SCALE` 变化（当前仅首次读取，列入整改）；使用 `MotionDurationScale` 或受生命周期管理的观察者，设置变化后无需重启页面即可生效。
- 不在 `composition` 中每帧写入状态；需要连续动画时使用 `Animatable` / `animateFloatAsState` + `graphicsLayer` / `draw` 读取；`rememberInfiniteTransition` 只在可见活跃节点上创建有效动画。
- 玻璃噪点必须静态（`GlassTheme.kt` 已声明），不得改成逐帧变化；环境光斑可降频，但需真机帧率/耗电实测后调参，不能只凭源码判断性能达标。
- 动画不得改变可点击区域、焦点顺序或无障碍语义；低动效关闭时所有状态与操作仍可用。
- 禁止在 Miuix 默认分支使用自绘进度/自绘菜单/裸 `Dialog` 获取动效；需要新动效先查 Miuix 公开组件，确无等价组件才可申请例外。

## 5. 测试与验收

1. **退场生命周期**：弹窗/弹层 `show: true -> false` 必须能看到退场帧，并验证清理发生在 `onDismissFinished` 或退场完成后；静态扫描禁止业务页面直接 `Dialog(` / `if (show)` 包裹弹层（允许例外集中封装）。
2. **页面切换**：4 个底部标签切换不得逐次横滑；2 页关系约 300ms；快速连点/连续切换不残留错误选中态，离屏页不保持活跃动画。
3. **菜单/弹层**：Miuix 模式使用 `*DropdownMenu`/`*ListPopup`/`*Dialog`/`*BottomSheet` 原生组件；弹层在返回键、预测性返回、外部点击、切换主题时退场和清理正确；同一时刻只有一个页级模态。
4. **低动效/可见性**：系统动画比例置 0、应用后台/离屏、引擎暂停后再恢复，装饰动画停止或恢复；状态文字/语义仍完整。
5. **性能证据**：自定义连续动画需给出实际帧率/掉帧/耗电测量（渲染测试或真机），仅源码审查不得标记性能已达标。
6. **运行时验收**：涉及 Miuix 弹层/页面/手势的改动必须在真机或模拟器实际点击、长按、返回，并分别在 Miuix 默认态与必要玻璃态核对；编译和 Robolectric 通过不等于视觉/手势通过。
7. **全局覆盖窗**：Miuix 分支必须验证 `OverlayBottomSheet`/`OverlayDialog` 的显示、返回/外部点击与 `onDismissFinished` 后窗口移除；禁止 Miuix 分支自绘遮罩或另挂 `BackHandler` 与弹层争抢返回。玻璃分支退场使用 `MotionTokens` 并在完成后清理覆盖窗。
8. **Miuix 经验回归**：覆盖窗至少有一个使用 application context `ComposeView` 的组合测试（`ComponentActivity` 自带 `NavigationEventDispatcherOwner` 会掩盖缺 owner）；涉及 4 个标签的 `TabRow` 必须改用 `TabRowWithContour` 或实屏测量无省略号，不能只依赖 semantics 文本（截断后语义仍是完整字符串）。

## 6. 例外表与审批记录

### 6.1 已登记例外（仅玻璃模式）

| 例外 | 位置 | 替代行为 | 约束 |
| --- | --- | --- | --- |
| 玻璃环境光斑/Blob | `AmbientBackground.kt`、`Components.kt` | 低频自绘背景动效 | 仅玻璃模式；低动效/不可见时停止；Miuix 不挂载 |
| 玻璃英雄按钮旋转/光晕 | `Components.kt ScallopButton` | 自绘品牌动效 | 仅玻璃模式；运行状态 + 低动效 + 可见性门控；Miuix 使用原生 `Button` |
| 玻璃面板 | `EditorGlassPanels.kt` | 自绘面板抬起/退场 | 仅玻璃模式；退场生命周期按 Miuix 契约；Miuix 分支应改用原生弹层 |
| 长按拖动排序 | `DragReorderColumn.kt`、`CommandEditor.kt` | 共享自定义排序交互 | 整行长按、无把手、阈值/插入线/阴影按 §2.3；Miuix 与玻璃共用（无原生等价组件） |
| 玻璃菜单/胶囊提示 | `AnchoredMenu.kt`、`AppSnackbar.kt` | 玻璃表面动效 | 仅玻璃模式；Miuix 分支必须使用原生命令/弹层组件 |
| 全局剪贴板玻璃面板 | `system/clipboard/ClipboardOverlayScreen.kt` | 玻璃分支保留自绘底部面板与品牌遮罩 | 仅玻璃模式；退场使用 `MotionTokens.GlassDialogExitMs`，完成后才移除覆盖窗；Miuix 分支必须使用 `OverlayBottomSheet` + `OverlayDialog` 宿主 |

### 6.2 审批记录

| 日期 | 审核范围 | 结论 | 后续条件 |
| --- | --- | --- | --- |
| 2026-12-16 | `docs/uiux-motion.md` 规范文本与 `main` 当前实现（`f3382f9`） | **规范文本：有条件通过；实现审核：不通过** | 按 [`uiux-motion-audit.md`](uiux-motion-audit.md) 修复 P0/P1 并复审；P0 未修复前不得将 Miuix 弹层/页面动效标记为合规 |

审批人：Hermes（按 Miuix `0.9.5-rc05` `miuix-guidelines` / `miuix-components` 审核）；最终产品验收由项目负责人确认。

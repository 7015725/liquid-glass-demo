# 通用 UI/UX 动效规范（跨主题分册）

> 定位：[`docs/design-system.md`](design-system.md) 的动效分册，约束所有主题 UX 共同遵守的页面、弹层、菜单、反馈、列表拖动与装饰动效契约。
> 主题专属动效实现与例外分别归口于：
> - Miuix 默认主题（`0.9.5-rc05`）：[`docs/themes/miuix.md`](themes/miuix.md)
> - 液态玻璃品牌例外：[`docs/themes/liquid-glass.md`](themes/liquid-glass.md)
> - 历史审计与整改台账：[`docs/uiux-motion-audit.md`](uiux-motion-audit.md)
>
> 审核状态：规范文本**有条件通过**；P0/P1 静态整改与自动门禁已完成，真机全量帧率/视觉复审通过前不得宣称全应用动效已完全合规。

本规范使用 `MUST`（强制）、`SHOULD`（推荐）、`MAY`（可选）。用户明确需求优先于规范；无法遵守时必须记录例外理由、替代行为与审批状态。

---

## 1. 跨主题核心原则

1. **主题原生优先（MUST）**：凡采用系统/组件库设计语言的主题（如 Miuix 默认主题），直接使用其公开组件及内置动效，不得用自绘控件复制内部动效；自绘特效主题（如液态玻璃）须在对应主题分册登记全部品牌动效例外。
2. **动画作用于拥有层（MUST）**：位移、缩放、透明度放到 `graphicsLayer` / `draw` / 已测量布局，不在每帧把高频值写回组合状态；`derivedStateOf` 只处理粗粒度阈值（如 `scroll <= threshold`），不读取连续浮点滚动值。
3. **退场必须有生命周期（MUST）**：弹窗、弹层、菜单、Snackbar、全局覆盖窗在 `show = false` 时保持组合直到退场动画完成；有 `onDismissFinished` / 清理回调的组件以回调作为清理时点，禁止 `if (show) Dialog`、`if (!show) return` 截断退场。
4. **无限动效绑定可见状态（MUST）**：旋转、呼吸、光晕、抖动、扫描线等无限动画只在对应元素可见且处于活跃状态时运行；离屏页、`alpha = 0`、暂停/停止状态不得订阅帧时钟。
5. **低动效可读（MUST）**：遵循系统 `ANIMATOR_DURATION_SCALE` / Compose `MotionDurationScale`；装饰性动画在系统关闭动画或低动效模式下停止或缩减，所有状态仍必须通过文字、图标、颜色或语义清晰表达。
6. **动效令牌单一来源（MUST）**：自定义动效只允许使用 `Tokens.kt` 的 `spatial()`、`effect()` 与 `MotionTokens`，禁止在业务页面散落新的魔法 `tween`、弹簧参数或缩放常量；原生组件保持默认动效预设，业务层不得覆写其内部曲线。
7. **触觉与手势一致（SHOULD）**：长按抬起、滚动边缘、下拉刷新只在拥有者层调用一次触觉/滚动回调；禁止双重 `NestedScrollConnection` 或同一手势多层触发。

---

## 2. 动效角色与跨主题契约矩阵

各主题具体组件类名、参数与品牌例外见对应 [`docs/themes/`](themes/README.md) 分册，下表锁定跨主题共通边界与禁止项：

| 场景 | 通用契约（MUST） | 主题落点 | 严禁（FORBIDDEN） |
| --- | --- | --- | --- |
| 底部导航 / 同级页切换 | `3+` 个同级页直接切换；仅 `2` 页关系允许约 `300 ms` `EaseInOut` 平移；由单一协调者持有选中态 | Miuix：`key(activePageKey)` + 原生 `FloatingNavigationBar`（见 [`themes/miuix.md`](themes/miuix.md)）；玻璃：登记例外（见 [`themes/liquid-glass.md`](themes/liquid-glass.md)） | 给 4 个同级底部标签默认套横向滑动；每页各自维护选中态 |
| 顶栏 / 底栏联动滚动显隐 | 外层保持固定测量防列表跳动；仅在可滚动页面实际下滚过阈值后隐藏；回顶/切页/打开搜索或浮层强制恢复；隐藏后点击须穿透 | Miuix：`SmallTopAppBar` + `FloatingNavigationBar` 共用 `chromeVisible`；玻璃：折叠玻璃顶栏 + `LiquidBottomTabs` | 滚动每帧改 `Scaffold` 测量高度导致列表抖动；短页误隐藏；隐藏后吞掉列表点击 |
| 导航栈 / 详情路由 | 保留平台预测性返回（Predictive Back）与统一返回栈 | 详见各主题分册 | 页面自建第二套返回栈或拦截系统边缘手势 |
| 对话框 | 统一走 `AppDialog`；`show = false` 保持组合等退场完成再清理 | Miuix：`WindowDialog` / `OverlayDialog`（`DialogMotion.Default`）；玻璃：`MotionTokens.GlassDialogExitMs` | 业务页直接写裸 `Dialog(` 或 `if (show)` 截断退场 |
| 底部弹层 / 模态面板 | 保持 `show` 常驻组合；同一时刻只允许一个页级模态（`ActiveAppOverlay` 互斥） | Miuix：`WindowBottomSheet` / `OverlayBottomSheet`；玻璃：`EditorGlassPanel` 令牌化退场 | 弹层打开时叠加双模态双遮罩；`show = false` 立即清空草稿造成退场空白 |
| 锚定菜单 / 列表弹窗 | 保证安全区夹紧、返回关闭与完整退场生命周期 | Miuix：`WindowListPopup` + `DropdownImpl` / `*DropdownMenu`；玻璃：`AnchoredMenu` 唯一 `Popup` 例外 | 非玻璃主题使用裸 `Popup` + 硬编码缩放 |
| 展开 / 收起 | 统一使用 `AnimatedVisibility` + `expandVertically(spatial())` / `shrinkVertically(spatial())` + `fadeIn/out(effect())` | 全主题共用 | 各页自造时长或点击硬切 |
| 按钮 / 行按压 | 不在同一节点叠加两套按压缩放 | Miuix：原生组件反馈；玻璃：`pressable(0.92f–0.98f)` | 为原生按钮再包一层 `pointerInput` 缩放 |
| 滚动、回弹与刷新 | 每个滚动容器只挂一条滚动/回弹连接 | Miuix：`scrollEndHaptic()` + `overScrollVertical()`；玻璃：`verticalScroll` + 低高度渐隐 | 双重 Overscroll/刷新连接；在 Miuix 底栏叠画渐隐白雾 |
| 列表长按拖动排序 | 唯一共享实现 `DragReorderColumn`（见第 3 节） | 全主题共用（无原生等价组件） | 增加拖拽把手；未过邻居半行提前换位；拖起用灰块掩盖 |
| 加载与即时反馈 | 优先主题原生进度条与根级 `AppFeedback` 提示通道 | Miuix：原生进度条 + `SnackbarHost`；玻璃：`Spinner` + 胶囊 `AppSnackbarOverlay` | 页面直接调 `Toast.makeText`；离屏运行无限加载动画 |
| 装饰环境动效 | 必须受可见性 + 低动效门控，不得跨主题泄漏 | 仅液态玻璃主题登记例外（见 [`themes/liquid-glass.md`](themes/liquid-glass.md#5-品牌动效与已登记例外)） | 在 Miuix 或其他扁平主题运行玻璃光斑/光晕；逐帧动态噪点 |

---

## 3. 列表长按拖动排序共享契约

- **唯一实现**：`DragReorderColumn`（悬浮工具按钮列表、按钮单击/长按任务列表）与指令编辑页列表共享同一交互契约；
- **视觉与阈值**：整行长按抬起，拖起行实底 `C.Card` + `Corners.Md` + 轻阴影（Miuix ≤ 3dp + 1dp 描边；玻璃 10dp）+ 顶部 2dp 主色插入线；越过邻居半行（行高 + 间距）才换位；视口上下 72dp 边缘自动滚动；
- **状态安全**：必须使用稳定实体 ID 作 `key`（禁止用可变下标）；拖动过程只更新本地预览顺序并禁用行内输出/删除按钮，松手后一次提交并持久化；已支持拖动排序的列表移除重复的上移/下移按钮。

---

## 4. 动效令牌（唯一定义在 `Tokens.kt`）

| 令牌 | 定义 | 适用范围 |
| --- | --- | --- |
| `spatial()` | `spring(dampingRatio = 0.8f, stiffness = 380f)` | 位移、缩放、尺寸、顶底栏收起/浮回、面板位置与拖起抬起 |
| `effect()` | `spring(dampingRatio = 1f, stiffness = 1600f)` | 透明度、颜色、淡入淡出、轻量状态反馈 |
| `MotionTokens.DragReturn` | `spring(dampingRatio = 0.78f, stiffness = 420f)` | 长按拖动松手回位 |
| `MotionTokens.Glass*` / 品牌循环令牌 | 见 `Tokens.kt` 与 [`themes/liquid-glass.md`](themes/liquid-glass.md#5-品牌动效与已登记例外) | **仅限液态玻璃主题例外**与共享退场基准 |

> Miuix 原生预设（`DialogMotion.Default`、`SheetMotion.Default`、2 页 ~300ms `EaseInOut` 等）由组件内部拥有，业务代码不得复制数字或覆写。

---

## 5. 可见性、低动效与性能约束

- 无限动画必须以 `running / active`、页面/弹层可见性、`rememberMotionEnabled()` 共同为键；键失效时立即取消协程并回到静止值，不得依赖“离屏自然暂停”。
- `rememberMotionEnabled()` 必须感知系统 `ANIMATOR_DURATION_SCALE` 变化，无需重启页面即可生效。
- 禁止在组合阶段每帧写入高频状态；连续动画通过 `Animatable` / `animateFloatAsState` + `graphicsLayer` / `draw` 消费。
- 动画不得破坏可点击区域、焦点顺序或无障碍语义；低动效关闭时所有功能与状态表达完整可用。

---

## 6. 测试与验收标准

1. **退场生命周期**：弹窗、弹层、菜单与覆盖窗 `show: true -> false` 必须保留退场帧并在完成回调后清理；`UiDesignSpecTest` 静态门禁锁定零裸 `Dialog(` / `DialogProperties(`。
2. **页面与顶底栏联动**：4 根页切换无横滑残影；长页下滑顶底栏平滑隐藏且原顶栏区域点击穿透；短页下滑不误隐藏；回顶/切页立即恢复。
3. **全局覆盖窗**：验证退场后才 `removeView`，覆盖窗须含 application context `ComposeView` 组合回归测试。
4. **低动效与性能证据**：系统动画比例置 0、后台切回、暂停引擎后装饰动画正确启停；自定义连续动画需在真机实测帧率与体感，不能仅凭源码审阅宣称性能达标。
5. **实屏验收**：涉及弹层、页面切换、顶底栏滚动或覆盖窗的改动，必须在真机（优先）或模拟器对默认主题（Miuix）与受影响主题（如液态玻璃）实屏操作并截图复核。

---

## 7. 例外登记索引与审批记录

- **主题品牌例外**：全部液态玻璃专属动效例外集中维护于 [`docs/themes/liquid-glass.md`](themes/liquid-glass.md#5-品牌动效与已登记例外)（未来新增特效主题同理登记在其各自 `docs/themes/<theme>.md` 中）。
- **跨主题共享例外**：`DragReorderColumn` 整行长按拖动排序（见第 3 节，因各原生组件库无等价组件）。

### 审批记录

| 日期 | 审核范围 | 结论 | 后续条件 |
| --- | --- | --- | --- |
| 2026-12-16 | `docs/uiux-motion.md` 规范文本与 `main` 实现（`f3382f9`） | **规范文本：有条件通过；初始实现审核：不通过** | P0/P1 静态整改与自动门禁已按 [`uiux-motion-audit.md`](uiux-motion-audit.md) §5 完成；待全量真机帧率/视觉复审通过后更新结论 |

审批人：Hermes（按 Miuix `0.9.5-rc05` `miuix-guidelines` / `miuix-components` 审核）；最终产品验收由项目负责人确认。

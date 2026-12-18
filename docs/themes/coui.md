# COUI（ColorOS 17）主题规范

> 定位：Flowglass 多主题 UX 的第 3 套主题（`UiStyle.COUI`）。本分册记录 COUI 的调色板与 WCAG 校准、连续超椭圆与壳层材质、控件/菜单/弹层原语映射、RK4 越界物理、Oplus ROM 触感降级与门禁清单。所有主题共享的语义令牌、对比度底线、按钮/图标角色与信息架构见 [`../design-system.md`](../design-system.md) 与 [`../uiux-motion.md`](../uiux-motion.md)。

## 1. 定位、依赖与设计来源

- **设计来源**：`coui-ui-design` Skill（ColorOS 16/17 / COUI，基于 OPPO/OnePlus 系统应用的 1:1 还原规范）。
- **依赖路线**：纯库内 Compose 原语实现，只复用已有 `io.github.kyant0:shapes:1.2.1` 与 `:backdrop`；**不引入** `io.github.itoseo:coui`（其 `minSdk = 31`、MPL-2.0 且传递依赖 `androidx.navigation3.ui`，与 Flowglass `minSdk = 26` 及多 API 兼容门禁冲突）。全部能力（`minSdk = 26` 到最新 SDK）由本项目掌控并受 R8 裁剪。
- **默认主题**：仍为 Miuix（`UiStyle.MIUIX`）。COUI 作为「设置 → 外观 → 界面风格」第 3 个并列选项，用户显式选择后持久化。
- **能力位**：`UiStyle.COUI` 声明 `usesGlassBackdrop = false`、`usesChromeBackdrop = true`、`pageInset = 16.dp`、`dividerStart = 16.dp`，圆角为 `md = 16.dp / card = 20.dp / sheet = 28.dp`。

## 2. 调色板、材质与对比度策略

COUI 采用 ColorOS 17 的**反转画布**层级：浅色画布 `#F0F1F3` + 纯白卡片 `#FFFFFF`；深色 AMOLED 纯黑 `#000000` + 抬升卡片 `#1C1C1E`。成功/警告/危险等语义色沿用已通过门禁的 `LightPalette` / `DarkPalette`，只覆写画布、主色、文字与控件色：

- 亮色：`primary = #0060EB`（白字 `5.42:1`，`primarySoft = #E3EEFF` 上 `4.63:1`）、`onSurface = #191919`、`onSurfaceVar = #4E5157`、`muted = #61646B`（`tonal = #E8E9EB` 上 `4.88:1`）。
- 深色：`primary = #5C9DFF`（`onPrimary = #06121F` 上 `6.93:1`，`primarySoft = #142A47` 上 `5.32:1`）、`onSurface = #EBEBF0`、`onSurfaceVar = #B5B5BC`、`muted = #98989F`（`tonal = #2C2C2E` 上 `4.86:1`）。
- 这两套色板由 `UiDesignSpecTest.textStaysReadableOnEverySurface` 全量校验（正文/卡片 ≥ 7:1，其余 ≥ 4.5:1）。
- **明度阶梯豁免**：与 Miuix 相同，COUI 是平铺系统主题，不接入 `UiDesignSpecTest.verifyLadder` 的玻璃明度阶梯（COUI 亮色 card/bg 约 `1.13:1`，暗色 `1.23:1`，低于 1.25 阈值）；层次靠 ColorOS 画布/卡片反差与 1dp 分割线表达。
- **零硬编码**：所有 COUI 色值集中在 `Tokens.kt` 的 `CouiLightPalette` / `CouiDarkPalette` / `CouiChromeTokens`；动效参数集中在 `CouiMotionTokens`。新文件不得出现 `Color(0x...)`、字面量圆角、`sp` 字面量或 `LineIcon(..., C.Primary, ...)`（设计基线对新文件预算为 0）。

## 3. 壳层规范（顶栏、底栏、滚动、安全区与降级）

- **顶栏**：`CouiMainShell` 内 `CouiRootTopBar` 置于状态栏下方。设置根页高 160dp：左上为 `46dp` 圆形毛玻璃返回键（点击回到概览 Tab），下方为 `32sp` Bold 大标题，再下方为 `42dp` 全胶囊搜索框（`#FFFFFF`/`#1C1C1E` + 1dp hairline，点击弹出设置项搜索浮层并跳转）；其余根页高 64dp、`Type.Title` Medium 标题，指令页右侧保留搜索与 `testTag("command-create")` 圆形新建按钮及锚点；设置子页高 64dp，顶部以 6dp 毛玻璃 `drawBackdrop` 覆盖滚动内容并叠加 0.86 不透明度画布 scrim，标题为 `20sp` Medium，左侧为 `46dp` 视觉 / `48dp` 热区的圆形返回键与 `coui_back_arrow_normal` 同款宽翼 `1.4dp` 圆角箭头。
- **悬浮底栏**：`CouiFloatingNavBar` 高 56dp、`Capsule()`，`navigationBarsPadding()` 上方 16dp、水平 16dp；内部 12dp 横向 padding、8dp 项间距、每项最大 70dp（360dp 屏 4 项恰好 70dp，320dp 窄屏按 `weight(1f)` 均分至约 60dp）。保留 `testTag("bottom-navigation")`、4 项 `Role.Tab` 语义与设置子页「返回设置首页」自定义动作；选中项只用实心/负空间图标 + 加粗标签与 `#141414`/`#FAFAFA` 前景，不再显示常驻选中胶囊；无静止光斑。整胶囊支持横向滑选（手指滑过实时高亮，抬手提交）、按压 `0.985` spring、径向 touch spotlight，图标 24dp + `Type.Caption`（12sp，中文可读性底线）单行不截断。
- **毛玻璃与防自采样**：页面内容层挂 `layerBackdrop(backdrop)`；顶栏与悬浮底栏位于该层之外通过 `drawBackdrop` 采样。`GlassTheme.kt` 的 `couiBarGlassEffects` 使用原始 25px 模糊（暗色不再叠加玻璃品牌 ×1.18 倍率）、`12/24dp` 透镜、`0.85dp` 高光与 `24dp / 4.8dp` 焦散阴影（`C.NavShadow = 0x2D000000`）；底栏按 ColorOS 17 双层色（亮 `ColorDodge` + `Luminosity`，暗 `Overlay` + `Luminosity`）混合，并叠加 1dp 边缘光（亮 `0x40FFFFFF` / 暗 `0xCCFFFFFF`）。返回键走独立的 `couiBackGlassEffects`：`4dp` 模糊、`10/20dp` 透镜、`0.75dp` 高光（亮 `0.90` / 暗 `0.45`）、`18dp / 5dp` 阴影（亮 `0x17000000` / 暗 `0x52000000`）与 `0xB8F6F7F9` / `0x28FFFFFF` 表面。
- **自动降级**：API < 33、低端机、`GraphicsCapability.blurActive()` 为假或用户开启「降低透明与折射」时，`couiChromeBlurActive()` 返回假：底栏退回 `C.NavSurface`（`#FAFAFA` / `#1E1E1E`）+ 1dp 细边 + 柔阴影，返回键退回半透明画布填充 + 细边 + 10dp 柔阴影。
- **禁止项**：COUI 壳层禁止 `AmbientBackground` 彩色光斑、底部渐隐 `Brush.verticalGradient` 遮罩与 `MiuixTheme`；内容卡片与设置页永远实底。
- **设置页**：设置首页与全部子页（`page >= 30`）保持纯平通栏（`PageColumn(flat = true)`），COUI 通过 `CouiListRow` 呈现无涟漪整行按压、无行首图标、16dp 缩进 1dp 分割线、16dp 卡片内边距、14dp 行垂直内距与 44×24dp 弹性开关；分组标题为 `13sp` Medium `C.Muted`，总缩进 32dp（16dp 页边 + 16dp 内距）且不画顶部分隔线。

## 4. 控件、弹层、菜单与反馈原语映射

| 能力 | COUI 实现 | 关键约束 |
| --- | --- | --- |
| 开关 | `CouiSwitch`（`CouiControls.kt`） | 44×24dp 轨道，18dp 白滑块，切换进度 `p ≈ 0.347` 处 1.3x 横向拉伸；支持手指横向拖拽切换、可选 `loading` 旋转弧（`800ms` 线性）；`Role.Switch` + `302` 触感 |
| 滑块 | `CouiSlider` | 18dp 粗胶囊轨道（亮 `#E5E6EA` / 暗 `#2C2C2E`），13.6dp 白滑块由主色填充包裹并带 `+0.7dp` 偏移的 1.5dp 环境阴影（亮 `0x26000000` / 暗 `0x38000000`）；整轨可点可拖；仅当调用方提供 `hapticDetents` 时跨刻度触发 `308` 触感，连续参数不再伪造 5% 刻度 |
| 输入框 | `ThemedTextField`（分发）→ `CouiTextField` | 哑光 `C.Field` + `Corners.Md` + 聚焦 1dp 主色描边；透明容器模式自动去除边框与内距（用于标题行/内联行） |
| 卡片 / 主按钮 | `CouiCard` / `CouiPillButton` / `CouiIconButton` | `RoundedRectangle(Corners.Card)`（20dp 超椭圆）；`Capsule()` 按钮最小高 46dp、16sp Medium 标签；`couiPressable` 0.97 缩放弹簧，零 Material 涟漪；`StatusPillButton` 与 `pressable` 在 COUI 下统一转发到 COUI 胶囊/按压体系并触发 `302` 触感 |
| 分段器 | `CouiSegmented` | `Capsule()` 轨道 + `C.Tonal` + 3dp 内距，选中胶囊平滑滑移 |
| 菜单 | `CouiMenuSurface` / `CouiMenuTransitionHost` | 28dp 超椭圆 + 哑光 `C.GlassStrong` + 1px 细边 + 8dp 上下内距 + 44dp 行高、20dp 前导图标 + 12dp 间距，行按压为 8dp 横缩进 14dp 圆角 pill；三通道（缩放/透明度/路径）独立响应弹簧，退场必须等弹簧收敛后才卸载；`AnchoredMenu`、`OverlayMenu`、`ItemQuickMenu`、`CommandCreateMenu` 全部走 COUI 宿主（前者仍只保留 1 个 `Popup(`），`ItemQuickMenu` 不再显示状态胶囊/圆形图标底盒 |
| 弹窗 / 面板 | `AppDialog` / `EditorGlassPanel` + `CouiScaleVisibility` | `AppDialog` 由 `CouiScaleVisibility` 并行驱动缩放（`0.90 → 1.0`）与透明度弹簧，退场动画完成才置 `alive = false`；`EditorGlassPanel` 以 Open/Close spring 驱动遮罩与面板并在收敛后卸载；对话框容器统一使用 `Corners.Dialog`（COUI = 28dp 连续超椭圆），不调用 `drawBackdrop` |
| 页面切换 | `App.kt` `PageSwitchHost` | 4 根页直接切换；设置层级变化以 `340ms`、`CubicBezierEasing(0.20, 0, 0, 1)` 整页滑入/滑出 |
| 即时反馈 | `AppSnackbarOverlay` | 复用瞬态消息通道，在悬浮底栏上方渲染胶囊提示 |

## 5. 越界物理、动效与 ROM 触感

- **越界回弹**：`CouiOverscroll.kt` 实现 Compose 原生 `OverscrollFactory` / `OverscrollEffect`，内核为纯 Kotlin 的 `CouiSpringOverScroller`：渐进拖拽阻尼 `0.40 * (1 - |offset| / viewport)`、RK4 积分（`friction = 12.19`、`tension = 16f * 2.15f`，`dt` 钳位 1/30s 防掉帧发散）、惯性撞边饱和 `over * limit / sqrt(over² + limit²)`（`limit = viewport * 0.3731`），并在 `|velocity| > 6000px/s` 的反向 fling 时先把位移归零再把余速交还内层列表。`CouiTranslateNode` 只读取整像素 `offsetYPx`、`placeWithLayer` 设置 `translationY` 与 `clip = true`，避免浮点偏移逐帧失效布局。`CouiThemeRoot` 通过 `LocalOverscrollFactory` 供给 Lazy 列表；单屏 `verticalScroll`（`PageColumn`、`CommandEditor`、流程序列）显式传入 `overscrollEffect = rememberCouiOverscrollEffect()`，不叠加 `nestedScroll + pointerInput + graphicsLayer` 拼接。
- **动效令牌**：`CouiMotionTokens` 将 ColorOS `(response, bounce)` 转换为 Compose `SpringSpec`；菜单三通道、开关、按压/释放、返回键 `spring(0.70, 600)`、底栏恢复 `spring(0.90, 500)` 与 280ms 隐藏缓动、50dp 方向滞回阈值均登记在令牌内，统一受 `rememberMotionEnabled()` 低动效门控。
- **触感**：`CouiHaptics.kt` 封装 `302`（开关/通用轻触）、`307`（拖拽释放且越界累计 ≥ 10px 或 fling 撞边）、`308`（滑块刻度）；非 Oplus ROM 依次降级到 `302` → API 34 的 `SEGMENT_TICK(26)` → `CLOCK_TICK`，`307` 在非 Oplus 静默跳过。所有调用检查 `view.isAttachedToWindow`。

## 6. 全局覆盖窗宿主与生命周期

- `ClipboardOverlay`、`ActionOverlays.OverlayThemeWrapper` 的 `when (AppStyle.current)` 为 `COUI` 包一层 `CouiThemeRoot { content() }`（不套 `MiuixTheme`）。
- 剪贴板浮窗使用自绘抽屉分支（`miuix = AppStyle.current.usesMiuixControls` 为假）：顶部两角为 `couiTopSheetShape()`（`UnevenRoundedRectangle` 连续超椭圆 28dp）而非平面 `RoundedCornerShape`，卡片/详情浮层使用连续 `RoundedRectangle(Corners.Card/Dialog)`；实底 `C.Bg`（无玻璃渐变高光）；COUI 下透明度由 `sheetAlpha` 的 Open/Close 弹簧通道驱动，退场收敛后才调用 `onDismissFinished = { finishDismiss() }` → 宿主 `finishHide()` 移除窗口。
- 运行于 `applicationContext` 的覆盖窗必须继续使用 `OverlayNavigationOwnerProvider` 转发系统返回，返回后不得残留透明窗口。

## 7. 验证与门禁

- `UiDesignSpecTest`：COUI 色板对比度、`CouiShellChrome.kt` 纳入 `GLASS_FILES`（仅壳层可 `drawBackdrop`）以及「无 AmbientBackground / 无底部渐隐 / 无 MiuixTheme」断言。
- `CompactDensityTest` / `TopBarLayoutTest`：`UiStyle.COUI` 的 `Compact.PageInset == TopBarPageInset == 16.dp`。
- `CouiControlsAndMotionTest`（纯 JVM）：RK4 阻尼/37.31% 饱和/收敛、色板对比度、动效令牌有效性。
- `CouiShellAndThemeUiTest`（Robolectric 单 `@Test` 顺序执行）：4 Tab 切换、界面风格页选项与持久化、开关/滑块/分段器/输入框/菜单、窄屏底栏与设置导航。
- `ArchitectureManifestSyncTest` + `.github/scripts/architecture_manifest.py --sync/--check` 同步 `docs/themes/coui.md` 登记。
- 实屏走查：COUI 浅色/深色 AMOLED、剪贴板与执行对话框覆盖窗、320dp/360dp 窄屏底栏、开启「降低透明与折射」后的实底回退，以及 Miuix ↔ COUI ↔ 液态玻璃三主题切换与重启持久化。

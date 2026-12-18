# COUI（ColorOS 17）主题规范

> 定位：Flowglass 多主题 UX 的第 3 套主题（`UiStyle.COUI`）。本分册记录 COUI 的调色板与 WCAG 校准、连续超椭圆与壳层材质、控件/菜单/弹层原语映射、RK4 越界物理、Oplus ROM 触感降级与门禁清单。所有主题共享的语义令牌、对比度底线、按钮/图标角色与信息架构见 [`../design-system.md`](../design-system.md) 与 [`../uiux-motion.md`](../uiux-motion.md)。

## 1. 定位、依赖与设计来源

- **设计来源**：`coui-ui-design` Skill（ColorOS 16/17 / COUI，基于 OPPO/OnePlus 系统应用的 1:1 还原规范）。
- **依赖路线**：纯库内 Compose 原语实现，只复用已有 `io.github.kyant0:shapes:1.2.1` 与 `:backdrop`；**不引入** `io.github.itoseo:coui`（其 `minSdk = 31`、MPL-2.0 且传递依赖 `androidx.navigation3.ui`，与 Flowglass `minSdk = 26` 及多 API 兼容门禁冲突）。全部能力（`minSdk = 26` 到最新 SDK）由本项目掌控并受 R8 裁剪。
- **默认主题**：仍为 Miuix（`UiStyle.MIUIX`）。COUI 作为「设置 → 外观 → 界面风格」第 3 个并列选项，用户显式选择后持久化。
- **能力位**：`UiStyle.COUI` 声明 `usesGlassBackdrop = false`、`usesChromeBackdrop = true`、`pageInset = 16.dp`、`dividerStart = 52.dp`，圆角为 `md = 16.dp / card = 20.dp / sheet = 28.dp`。

## 2. 调色板、材质与对比度策略

COUI 采用 ColorOS 17 的**反转画布**层级：浅色画布 `#F0F1F3` + 纯白卡片 `#FFFFFF`；深色 AMOLED 纯黑 `#000000` + 抬升卡片 `#1C1C1E`。成功/警告/危险等语义色沿用已通过门禁的 `LightPalette` / `DarkPalette`，只覆写画布、主色、文字与控件色：

- 亮色：`primary = #0060EB`（白字 `5.42:1`，`primarySoft = #E3EEFF` 上 `4.63:1`）、`onSurface = #191919`、`onSurfaceVar = #4E5157`、`muted = #61646B`（`tonal = #E8E9EB` 上 `4.88:1`）。
- 深色：`primary = #5C9DFF`（`onPrimary = #06121F` 上 `6.93:1`，`primarySoft = #142A47` 上 `5.32:1`）、`onSurface = #EBEBF0`、`onSurfaceVar = #B5B5BC`、`muted = #98989F`（`tonal = #2C2C2E` 上 `4.86:1`）。
- 这两套色板由 `UiDesignSpecTest.textStaysReadableOnEverySurface` 全量校验（正文/卡片 ≥ 7:1，其余 ≥ 4.5:1）。
- **明度阶梯豁免**：与 Miuix 相同，COUI 是平铺系统主题，不接入 `UiDesignSpecTest.verifyLadder` 的玻璃明度阶梯（COUI 亮色 card/bg 约 `1.13:1`，暗色 `1.23:1`，低于 1.25 阈值）；层次靠 ColorOS 画布/卡片反差与 1dp 分割线表达。
- **零硬编码**：所有 COUI 色值集中在 `Tokens.kt` 的 `CouiLightPalette` / `CouiDarkPalette` / `CouiChromeTokens`；动效参数集中在 `CouiMotionTokens`。新文件不得出现 `Color(0x...)`、字面量圆角、`sp` 字面量或 `LineIcon(..., C.Primary, ...)`（设计基线对新文件预算为 0）。

## 3. 壳层规范（顶栏、底栏、滚动、安全区与降级）

- **顶栏**：`CouiMainShell` 内 `CouiRootTopBar` 高 64dp，置于状态栏下方；根页使用 `Type.Title` SemiBold 标题，指令页右侧为搜索与 `testTag("command-create")` 圆形新建按钮并记录菜单锚点；设置子页左侧为 44dp 视觉 / 48dp 热区的圆形返回键。
- **悬浮底栏**：`CouiFloatingNavBar` 高 56dp、`Capsule()`，悬浮于 `navigationBarsPadding()` 上方 12dp，保留 `testTag("bottom-navigation")`、4 项语义与设置子页「返回设置首页」自定义动作；窄屏下在可用宽度内按 `weight(1f)` 均分，图标 24dp + `Type.Caption`（12sp）单行不截断。
- **毛玻璃与防自采样**：页面内容层挂 `layerBackdrop(backdrop)`；顶栏与悬浮底栏位于该层之外通过 `drawBackdrop` 采样。`GlassTheme.kt` 的 `couiBarGlassEffects` 使用 25px 模糊 + 可选的透镜/高光/24dp 柔阴影；底栏按 ColorOS 17 双层色（亮 `ColorDodge` + `Luminosity`，暗 `Overlay` + `Luminosity`）混合。
- **自动降级**：API < 33、低端机、`GraphicsCapability.blurActive()` 为假或用户开启「降低透明与折射」时，`couiChromeBlurActive()` 返回假：底栏退回 `C.NavSurface`（`#FAFAFA` / `#1E1E1E`）+ 1dp 细边 + 柔阴影，返回键退回 `C.Card` + 细边。
- **禁止项**：COUI 壳层禁止 `AmbientBackground` 彩色光斑、底部渐隐 `Brush.verticalGradient` 遮罩与 `MiuixTheme`；内容卡片与设置页永远实底。
- **设置页**：设置首页与全部子页（`page >= 30`）保持纯平通栏（`PageColumn(flat = true)`），COUI 通过 `CouiListRow` 呈现无涟漪按压、52dp 起点缩进分割线与 44×24dp 弹性开关。

## 4. 控件、弹层、菜单与反馈原语映射

| 能力 | COUI 实现 | 关键约束 |
| --- | --- | --- |
| 开关 | `CouiSwitch`（`CouiControls.kt`） | 44×24dp 轨道，18dp 白滑块，切换进度 `p ≈ 0.347` 处 1.3x 横向拉伸；`Role.Switch` + `302` 触感 |
| 滑块 | `CouiSlider` | 18dp 粗胶囊轨道，13.6dp 白滑块由主色填充包裹；整轨可点可拖，跨 5% 刻度触发 `308` 触感 |
| 输入框 | `ThemedTextField`（分发）→ `CouiTextField` | 哑光 `C.Field` + `Corners.Md` + 聚焦 1dp 主色描边；透明容器模式自动去除边框与内距（用于标题行/内联行） |
| 卡片 / 主按钮 | `CouiCard` / `CouiPillButton` / `CouiIconButton` | `RoundedRectangle(Corners.Card)`（20dp 超椭圆）；`Capsule()` 按钮；`couiPressable` 0.97 缩放弹簧，零 Material 涟漪 |
| 分段器 | `CouiSegmented` | `Capsule()` 轨道 + `C.Tonal` + 3dp 内距，选中胶囊平滑滑移 |
| 菜单 | `CouiMenuSurface` / `CouiMenuTransitionHost` | 28dp 超椭圆 + 哑光 `C.GlassStrong` + 1px 细边 + 8dp 上下内距 + 44dp 行高；三通道（缩放/透明度/路径）独立响应弹簧；`AnchoredMenu` 仍只保留 1 个 `Popup(` |
| 弹窗 / 面板 | `AppDialog` / `EditorGlassPanel` + `CouiScaleVisibility` | 保持 `show = false` 组合直至 180ms 退场收敛；全屏遮罩 `C.Scrim` + 28dp 面板，不调用 `drawBackdrop` |
| 页面切换 | `App.kt` `PageSwitchHost` | 4 根页直接切换；设置层级变化以 `340ms`、`CubicBezierEasing(0.20, 0, 0, 1)` 整页滑入/滑出 |
| 即时反馈 | `AppSnackbarOverlay` | 复用瞬态消息通道，在悬浮底栏上方渲染胶囊提示 |

## 5. 越界物理、动效与 ROM 触感

- **越界回弹**：`CouiOverscroll.kt` 实现 Compose 原生 `OverscrollFactory` / `OverscrollEffect`，内核为纯 Kotlin 的 `CouiSpringOverScroller`：渐进拖拽阻尼 `0.40 * (1 - |offset| / viewport)`、RK4 积分（`friction = 12.19`、`tension = 16f * 2.15f`，`dt` 钳位 1/30s 防掉帧发散）、惯性撞边饱和 `viewport * 0.3731`。`CouiThemeRoot` 通过 `LocalOverscrollFactory` 供给 Lazy 列表；单屏 `verticalScroll`（`PageColumn`、`CommandEditor`、流程序列）显式传入 `overscrollEffect = rememberCouiOverscrollEffect()`，不叠加 `nestedScroll + pointerInput + graphicsLayer` 拼接。
- **动效令牌**：`CouiMotionTokens` 将 ColorOS `(response, bounce)` 转换为 Compose `SpringSpec`；菜单三通道、开关、按压/释放、底栏隐藏 280ms、回弹弹簧均登记在令牌内，统一受 `rememberMotionEnabled()` 低动效门控。
- **触感**：`CouiHaptics.kt` 封装 `302`（开关/通用轻触）、`307`（越界进入）、`308`（滑块刻度）；非 Oplus ROM 依次降级到 `302` → API 34 的 `SEGMENT_TICK(26)` → `CLOCK_TICK`，`307` 在非 Oplus 静默跳过。所有调用检查 `view.isAttachedToWindow`。

## 6. 全局覆盖窗宿主与生命周期

- `ClipboardOverlay`、`ActionOverlays.OverlayThemeWrapper` 的 `when (AppStyle.current)` 为 `COUI` 包一层 `CouiThemeRoot { content() }`（不套 `MiuixTheme`）。
- 剪贴板浮窗使用自绘抽屉分支（`miuix = AppStyle.current.usesMiuixControls` 为假）：28dp 顶部圆角、实底 `C.Bg`（无玻璃渐变高光）、拖动/返回/关闭均走 `sheetVisible = false` → 退场延时 → `onDismissFinished = { finishDismiss() }` → 宿主 `finishHide()` 移除窗口。
- 运行于 `applicationContext` 的覆盖窗必须继续使用 `OverlayNavigationOwnerProvider` 转发系统返回，返回后不得残留透明窗口。

## 7. 验证与门禁

- `UiDesignSpecTest`：COUI 色板对比度、`CouiShellChrome.kt` 纳入 `GLASS_FILES`（仅壳层可 `drawBackdrop`）以及「无 AmbientBackground / 无底部渐隐 / 无 MiuixTheme」断言。
- `CompactDensityTest` / `TopBarLayoutTest`：`UiStyle.COUI` 的 `Compact.PageInset == TopBarPageInset == 16.dp`。
- `CouiControlsAndMotionTest`（纯 JVM）：RK4 阻尼/37.31% 饱和/收敛、色板对比度、动效令牌有效性。
- `CouiShellAndThemeUiTest`（Robolectric 单 `@Test` 顺序执行）：4 Tab 切换、界面风格页选项与持久化、开关/滑块/分段器/输入框/菜单、窄屏底栏与设置导航。
- `ArchitectureManifestSyncTest` + `.github/scripts/architecture_manifest.py --sync/--check` 同步 `docs/themes/coui.md` 登记。
- 实屏走查：COUI 浅色/深色 AMOLED、剪贴板与执行对话框覆盖窗、320dp/360dp 窄屏底栏、开启「降低透明与折射」后的实底回退，以及 Miuix ↔ COUI ↔ 液态玻璃三主题切换与重启持久化。

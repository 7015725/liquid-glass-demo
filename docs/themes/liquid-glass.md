# 液态玻璃（Liquid Glass）主题 UX 规范

> 定位：Flowglass 品牌特效主题（`UiStyle.GLASS`）的专属材质、光影、控件与品牌动效规范。跨主题通用底线见 [`../design-system.md`](../design-system.md) 与 [`../uiux-motion.md`](../uiux-motion.md)，多主题能力矩阵见 [`README.md`](README.md)。

液态玻璃主题结合 `backdrop/`（AndroidLiquidGlass，Apache-2.0，**禁止修改库源码**）的折射、模糊、静态颗粒与 Material 3 Expressive 有机形状，在保持可读性底线的前提下提供通透悬浮层次。

---

## 1. 明度阶梯（强制数值门禁）

内容层级靠**明度差**建立，不靠堆阴影。`LightPalette` 与 `DarkPalette`（`Tokens.kt`）定义五级表面阶梯：

| 层级 | Token | 浅色 | 深色 |
| --- | --- | --- | --- |
| 页面 | `C.Bg` | `#DFDDE6` | `#090B0E` |
| 卡片 | `C.Card` | `#FBFAFD` | `#1E232B` |
| 内嵌块 | `C.Tonal` | `#ECE9F2` | `#2B313B` |
| 更深内嵌 | `C.TonalStrong` | `#E2DFE9` | `#353C47` |
| 输入 | `C.Field` | `#FFFFFF` | `#14181F` |

**硬性阈值（由 `UiDesignSpecTest.surfaceLadderKeepsLayersDistinguishable` 数值断言，违反即构建失败）**：

- **浅色**：卡片 / 页面 ≥ **1.25:1**；内嵌 / 卡片 ≥ **1.12:1**；
- **深色**：卡片 / 页面 ≥ **1.20:1**；内嵌 / 卡片 ≥ **1.12:1**；
- **选中浅底可辨识**：`primarySoft` 与 `card` 或 `bg` 对比度 ≥ **1.05:1**；
- 所有文本与语义色同时满足 [`../design-system.md`](../design-system.md) 第 1 节 WCAG 对比度下限（≥ 7:1 / ≥ 4.5:1）。

新增或调整液态玻璃色板时，不得用高模糊阴影替代明度差。

---

## 2. 玻璃渲染管线与 `GlassTokens`

### 2.1 浮动层白名单（强制）
- `drawBackdrop(...)` **只允许出现在浮动层**：导航、顶栏、面板、菜单、浮动按钮。
- **内容卡片必须不透明**（`PressCard` 实底 `C.Card`），不得对滚动内容卡片做实时背景模糊。
- 允许调用 `drawBackdrop(` 的文件由 `UiDesignSpecTest.GLASS_FILES` 白名单锁定（当前为 `AnchoredMenu.kt`、`App.kt`、`CommandList.kt`、`EditorGlassPanels.kt`、`GlassSegmented.kt`），扩充白名单需显式评审。

### 2.2 统一特效链与参数规范
- 所有玻璃表面必须通过 `GlassTheme.kt` 的 `glassEffects(...)` 渲染，**禁止在调用点直接写 `vibrancy` / `blur` / `lens` / `themedBlur` 等底层调用**（`UiDesignSpecTest` 的 `rawGlassEffect` 规则强制拦截）。
- 特效链顺序固定为：**`色控（themedVibrancy） → 模糊（blur） → 静态颗粒（glassGrain） → 折射（lens）`**（遵循库要求的 `color filter ⇒ blur ⇒ lens`）。
- 模糊与折射档位只从 `GlassTokens` 读取（`ChromeBlur`、`MenuBlur`、`PanelBlur`、`BarBlur`、`ButtonBlur`、`LensHeight`、`LensAmount`、`PanelLensHeight`、`PanelLensAmount`、`Grain`）；新增档位须先定义 Token。
- **折射与色散约束**：
  - 折射默认开启色散（`chromaticAberration = true`）；
  - 全宽矩形等非圆角形状（如折叠玻璃顶栏 `RectangleShape`）**必须传 `lensEnabled = false`**，否则 lens 着色器会抛异常；
  - 折射安全上限由 `UiDesignSpecTest.glassTokensStayWithinShaderLimits` 强制断言：`LensHeight` / `PanelLensHeight` ≤ `Corners.Md`，`LensAmount` ≤ `48.dp`，`PanelLensAmount` ≤ `56.dp`，`Grain` ∈ `0f..0.15f`。
- **高光、内阴影与颗粒**：
  - 高光分级：`GlassHighlight.Panel`（大面，Ambient 1dp）、`Chrome`（菜单/条）、`Control`（小控件）、`Flat`（凹陷）；
  - 内阴影分级：`glassInnerPanel()` / `glassInnerControl()`，随深浅色动态切换；
  - 颗粒由内置 AGSL 着色器提供（约 4% 幅度），**必须保持静态噪点**，禁止改成逐帧变化的动态噪点（否则模糊下会出现明显闪烁与耗电飙升）。

### 2.3 背板传递（`LocalGlassBackdrop`）
- 主页面通过 `Modifier.layerBackdrop(backdrop)` 录制背景，经 `CompositionLocalProvider(LocalGlassBackdrop provides backdrop)` 向深层控件传递背板。
- 面板通过 `exportedBackdrop` 导出「页面 + 面板」组合背板，供内部 `LiquidSlider` / `GlassSegmented` 采样。
- 当 `LocalGlassBackdrop.current == null` 时，玻璃控件自动退化为不透明控件，不得在无宿主处硬编码 `drawBackdrop`。

---

## 3. 旧系统分级降级

| Android 版本 | 图形能力 | 液态玻璃表现 |
| --- | --- | --- |
| Android 13+（API 33+） | `RuntimeShader` + `RenderEffect` | 完整折射、色散、静态颗粒、高光与模糊 |
| Android 12（API 31–32） | `RenderEffect` | 启用实时模糊，跳过着色器折射与颗粒 |
| Android 8–11（API 26–30） | 无 `RenderEffect` | `glassFill(color)` 自动将填充提升至 ≥ 92% 不透明度；`glassFallbackRim(shape)` 补 1dp `C.Divider` 描边，避免退化为难以辨认的透明块 |

所有玻璃填充色**必须**经过 `glassFill(color)`，玻璃表面**必须**附加 `glassFallbackRim(shape)`。

---

## 4. 壳层、专属控件与对比度护栏

- **圆角与密度**：页边距 `Compact.PageInset = 16.dp`（`TopBarPageInset` 同步跟随）；容器圆角取 `Corners.Md = 20.dp`、`Corners.Card = 28.dp`、`Corners.Sheet = 32.dp`。
- **顶栏**：根页顶部内嵌 `LargePageHeader`（`Type.Title` 20sp），随滚动在 `20dp..64dp` 区间淡出折叠，同时顶部 `RectangleShape` 玻璃顶栏淡入（`lensEnabled = false`）；指令页右上操作承载在玻璃 `LiquidButton` 胶囊内。详情页使用纯平 `DetailTopBar`（不使用玻璃顶栏）。
- **底栏与渐隐遮罩**：
  - 使用 `LiquidBottomTabs` + `LiquidBottomTab` 悬浮玻璃胶囊（含拖动切换与无障碍 `CustomAccessibilityAction` 重按返回设置首页）；
  - 仅液态玻璃分支在背板层底部绘制低高度渐隐遮罩（高度 `navBottom + 96.dp`，`0f -> Transparent`、`0.72f -> C.Bg`、`1f -> C.Bg`），配合 `PageColumn` 底部留白 `navBottom + 116.dp`，避免玻璃胶囊采样到锐利截断的文字。
- **专属控件**：开关用 `LiquidToggle`，参数滑块用 `LiquidSlider`，分段/轻量页签用 `GlassSegmented`，按钮复用 `ActionButtons.kt` / `TopBar.kt` 玻璃分支（`editorAction` 语义 + 40/48dp 触达）。
- **纯平设置页高对比护栏（强制）**：
  - 设置首页及全部子页（`pageKey >= 30`）**跳过 `AmbientBackground` 环境光斑**，保证无卡片通栏文字的清晰对比度；
  - 玻璃 `ListRow` 副标题统一使用 `C.OnSurfaceVar`（禁止低对比 `C.Muted`）；
  - 当行尾包含 `LiquidToggle` 或 `StatusPillButton` 时，`Modifier.pressable` 仅挂在左侧内容区，与尾随控件隔离，防止点按开关触发双切换。

---

## 5. 品牌动效与已登记例外

液态玻璃允许在遵循 [`../uiux-motion.md`](../uiux-motion.md) 通用原则（渲染层动画、退场生命周期、可见性与低动效门控、唯一令牌）的前提下保留品牌化动效；**下列例外仅限液态玻璃分支，严禁回流到 Miuix 或其他扁平主题**：

| 品牌动效例外 | 位置 | 令牌与契约 | 门控约束 |
| --- | --- | --- | --- |
| 环境光斑 / Blob | `AmbientBackground.kt`、`Components.kt` | 低频约 30fps 背景柔光 | 仅 `pageKey < 30`、可见且低动效开启时运行；不可见或低动效关闭时停止 |
| 引擎英雄按钮旋转 / 光晕 | `Components.kt`（`ScallopButton`） | `MotionTokens.ScallopRotateMs`（20s）/ `ScallopGlowMs`（2400ms） | 必须由 `running` + 可见性 + `rememberMotionEnabled()` 共同门控（`UiDesignSpecTest` 断言） |
| 玻璃页面转场 | `App.kt`（`PageSwitchHost`） | `MotionTokens.GlassPageDurationMs` / `GlassPageFadeInMs` / `GlassPageFadeOutMs` | 仅玻璃分支使用（`UiDesignSpecTest` 断言令牌化） |
| 玻璃胶囊底栏 & 图标弹跳 | `LiquidBottomTabs.kt`、`App.kt`（`NavIcon`） | `MotionTokens.GlassNavIconBounceMs`（360ms） | 同一时刻只动画一个激活态；低动效下关闭额外位移 |
| 按钮 / 行按压 | `ActionButtons.kt`、`Components.kt` | `pressable(0.92f–0.98f)` 使用 `spatial()` | 同一节点只调用一次，不得重复叠加 |
| 锚定玻璃菜单 | `AnchoredMenu.kt`、`MenuTransitionHost` | `spatial()` 进入、`effect()` 退出、`MotionTokens.GlassMenuMinScale` | 唯一允许的裸 `Popup(` 例外（`UiDesignSpecTest` 锁定计数 = 1）；保留最后一次请求完成退场 |
| 玻璃对话框 / 模态面板 | `AppDialog.kt`、`EditorGlassPanels.kt` | `MotionTokens.GlassDialogExitMs` / `GlassPanelStartScale` / `GlassSheetDismissDp` | 必须保留 `show = false` 退场生命周期后再清理 |
| 全局剪贴板玻璃面板 | `system/clipboard/ClipboardOverlayScreen.kt` | `MotionTokens.GlassDialogExitMs` | 退场动画完成后才 `WindowManager.removeView`；触控目标与图标尺寸与主界面同标 |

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

另有一个受控例外：**组件条目的输出变量按钮**允许使用 `C.PrimarySoft` 底 + `C.Primary` 图标，作为工具入口；每个条目最多一个，不得扩散到其他行内图标。

其余一律中性：

- 行内图标：`C.OnSurfaceVar`（禁用态 `C.Muted`）
- 普通按钮/胶囊：`C.Tonal` 底 + `C.OnSurface` 字（`EditorPill` 已按此实现）
- 行内删除：`C.Tonal` 底 + `C.Muted` 图标（`Ic.TrashMin`，不用裸 `×`）；危险红只出现在菜单项和确认对话框
- 状态色（成功/危险/警告）只用于真实状态，不用于装饰

基线禁止增加 `LineIcon(..., C.Primary` 的数量；输出变量按钮的例外已计入基线，不能再用它扩大其它行内图标。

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
- 间距走 8dp 网格：4/8/16/24；历史遗留的 6/10/14/18 只允许减少。**靠评审**（未纳入自动检查）。
- 编辑页分组卡使用 14dp 内边距；组内条目行使用 12dp 水平/垂直内边距，条目之间只放 1dp `C.Divider`，不再额外留 8dp 卡片间距。Miuix 模式也按此节奏。
- 字重只用 `Normal` 与 `SemiBold`；标题可用 `Bold`，正文不要 Bold。**靠评审**。

## 6. 图标

- 尺寸只允许 16、20、24dp。
- 图标颜色遵循第 3 节。
- 新增图标必须补 `editorLabel`（穷举 `when` 会强制你补）。

## 7. 双 UI（液态玻璃 / Miuix）

设置 → 外观 → 界面风格 可以切换两套外观，切换立即生效并持久化。
**默认是 Miuix**：没有保存过选择的用户（包括升级上来的旧安装）启动后进入 Miuix；
显式选过玻璃模式的用户保持玻璃模式。

- **玻璃模式**：采用第 1–6 节的全部规则（明度阶梯、玻璃、色散、颗粒等）。
- **Miuix 模式**：引入 `top.yukonga.miuix.kmp:miuix-ui` 与 `miuix-preference`（`0.9.5-rc05`），使用扁平卡片、系统化排版与原生控件；`glassEffects` 自动跳过渲染特效，`glassFill` 返回不透明填充，环境色斑关闭。

组件通过 `AppStyle.current` 分流，同一份布局渲染两种 primitive：

| 能力 | 玻璃 | Miuix |
| --- | --- | --- |
| 卡片 | `PressCard` / `GroupCard` 自绘 | `Card` |
| 开关 | `LiquidToggle` | `Switch` |
| 滑块 | `LiquidSlider` | `Slider` |
| 按钮 | `EditorPill` / `PrimaryButton` | `TextButton` / `Button` |
| 设置行 / 摘要行 | `ListRow` 自绘 | `BasicComponent` |
| 选项选择器（策略/枚举） | `GlassSegmented` | `WindowSpinnerPreference` / `WindowDropdownPreference` |
| 轻量页签切换 | `GlassSegmented` | `TabRow` |
| 底部导航 | `LiquidBottomTabs` | `NavigationBar` |
| 顶部工具条 | 折叠玻璃顶栏 + `LiquidButton` 胶囊 | 不透明页面条 + 卡片胶囊 |
| 输入框 | 自绘 Card/Tonal 容器 + `BasicTextField` | `MiuixTextField`（`TextFieldState`） |
| 面板 / 菜单 / 浮条 | `drawBackdrop` 玻璃表面 | 不透明 `Card` / 原生弹层 |

新增共享组件时必须同时提供两种渲染分支；玻璃规范只约束玻璃分支。
Miuix 模式下的颜色、圆角由 `MiuixLightPalette` / `MiuixDarkPalette` 与 `Corners` 动态提供。

### Miuix 与系统集成约束

Miuix 是扁平设计，靠分割线和原生控件层级区分区域，因此：

- **豁免第 1 节的明度阶梯阈值**（卡片/页面 ≥1.25 等）：Miuix 卡片与页面的实际对比度约 1.1:1。
  正文、次要文字、危险色等文本对比度仍然适用。
- **主色改用 `#0965CC`**（深色模式 `#5B9DFF`），使主色按钮上的白字达到 4.5:1；Miuix 默认的
  `#3482FF` 只有约 3.6:1。
- **`footnote2` 提升到 12sp**：Miuix 默认 11sp 低于第 5 节的中文可读性下限。
- **间距允许 12dp**：Miuix 的 `SmallTitle` + `Card` 组合使用 12/16dp，其余仍走 8dp 网格。
- **不建立 backdrop 录制层**：Miuix 模式不执行 `drawBackdrop` / `layerBackdrop`，顶栏、菜单、
  弹层使用原生组件，`glassEffects` 的提前返回只作为玻璃分支的兜底。
- **优先原生 Preference 列表而非堆叠 `TabRow`**：多个策略/枚举选项位于同一张卡片内时，Miuix 分支使用 `WindowSpinnerPreference`（带选项副标题说明）或 `WindowDropdownPreference`（简洁列表），并由 `HorizontalDivider` 分隔；外层须有 `MiuixTheme` + `Scaffold` / 弹层宿主承接窗口浮层。
- **不做 Monet 动态取色覆盖 `C.*`**：系统壁纸取色无法保证第 1 节的明度阶梯与 WCAG 对比度阈值。
- **系统返回**：保留平台预测性返回（Predictive Back）与 Compose `BackHandler`；禁止自定义拦截系统边缘手势。
- `MiuixTheme` 的配色由同一份调色板派生（`miuixColorScheme`），组件与 `C.*` 不再各用一套颜色。
- **UI 单测隔离**：`androidApp` 的 Compose UI 单测使用 `forkEvery = 1` 防止双风格全局状态串扰。

## 8. 强制执行与基线

`UiDesignSpecTest` 扫描 `androidApp/src/main/java/com/flowglass/demo/ui/*.kt`（`Tokens.kt` 除外）：

| 规则 | 含义 | 状态 |
| --- | --- | --- |
| `rawColor` | `Color(0x...)` 只能出现在 `Tokens.kt` | 强制 |
| `rawRadius` | 圆角不得写死 dp | 强制 |
| `hardcodedSp` | 字号不得写死 sp | 强制（基线冻结） |
| `iconSize` | `LineIcon` 尺寸必须在 16/20/24 | 强制（基线冻结） |
| `primaryIcon` | 行内图标不得新增主色用法 | 强制（基线冻结） |
| `rawGlassEffect` | 玻璃参数只能出现在 `GlassTheme.kt` | 强制 |
| 明度阶梯 / 文本对比 | 第 1 节的所有比值 | 强制（数值断言） |
| 玻璃白名单 | 只有浮动层可以 `drawBackdrop` | 强制 |
| 页头 | 详情页统一 `DetailTopBar`；页头行与内容同为 16dp 内边距；标题只用 `Type.Title` | 强制（`TopBarLayoutTest` + 评审） |

历史债冻结在 `.github/ui-design-baseline.json`：只允许持平或减少。
确实要调整时：

```bash
# 先改代码，再重算基线，然后人工检查 diff
FLOWGLASS_UI_BASELINE_UPDATE=1 ./gradlew :androidApp:testDebugUnitTest --tests "com.flowglass.demo.design.UiDesignSpecTest"
```

Windows PowerShell:

```powershell
$env:FLOWGLASS_UI_BASELINE_UPDATE="1"; ./gradlew :androidApp:testDebugUnitTest --tests "com.flowglass.demo.design.UiDesignSpecTest"
Remove-Item Env:FLOWGLASS_UI_BASELINE_UPDATE
```

基线数字变大必须在 PR 里说明理由；`rawColor`、`rawRadius` 和玻璃白名单应当保持为零/不扩张。

## 9. 页头

页头只有两类，不得混用：

| 页面 | 组件 | 结构 |
| --- | --- | --- |
| 根页面（底部导航的四个主页） | `LargePageHeader` | 无返回；大标题 `Type.PageTitle` 28sp（Miuix 用 `Type.MiuixPageTitle` 32sp）；左右 16dp，顶部 statusTop + 8dp（与右上浮动胶囊同一条中线） |
| 详情页（任何带返回的页面：指令编辑、块页、参数页、输出页、选择器、执行记录、执行日志、代码帮助、脚本编辑、设置子页） | `DetailTopBar` | 48dp 行高；左侧返回按钮（44dp 可视 / 48dp 触摸）；标题左对齐 `Type.Title` 20sp Bold；可选副标题 `Type.Caption`；尾部操作使用 `TopBarIconButton` / `TopBarTextButton` |

- 详情页页头整行左右与顶部内边距统一为 `TopBarPageInset`（16dp）。页面的 Column 已经 `padding(16.dp)` 时，页头不要再重复加内边距。
- 标题必须留在页头行内并垂直居中。禁止在页头下方再画第二行标题，也禁止把标题改成居中或移到按钮行之外。
- 标题字号只允许 `Type.Title`；根页面只允许 `Type.PageTitle` / `Type.MiuixPageTitle`。页头里不允许写死 `sp`。
- 页头背景跟随页面 `C.Bg`；详情页页头不使用玻璃。玻璃只出现在根页面滚动折叠后的顶栏，或面板/弹层自己的 `SheetTopBar`。
- 面板与弹层用 `SheetTopBar`（标题在左、关闭在右、`Ic.Close` + 「关闭」），不属于页面页头，也不要求返回按钮。
- 尾部可以有多个操作（例如脚本页的帮助、运行、完成），统一 48dp 触摸高度，按从左到右的重要性排列。
- `TopBar.kt` 的 `TopBarControlVisual`（44dp）、`TopBarControlTouch`（48dp）、`TopBarPageInset`（16dp）是唯一来源，由 `TopBarLayoutTest` 断言，不得在页面里另写一套尺寸。

## 10. 关键页面排版约定

- **代码编辑器（脚本 / Shell / Java）**：统一使用 `Sora Editor` + TextMate（`SoraEditorHost` + `SoraThemeBridge` 随 `C.*` 同步深浅色）。页面由 `DetailTopBar`（简短不截断副标题 + 帮助/运行/完成）+ 单张 `C.Card` 工作台（精简工具条 + 代码区）+ 紧贴底部的快捷符号条构成；高频动作（如「插入变量」）固定在快捷符号条首位，不在页面底部堆叠冗余按钮栏。
- **概览 / 状态主卡**：突出核心指标与单一状态胶囊，删除无信息增量的装饰性徽章和重复小字；主数值与单位保持清晰主次，辅助指标一行横排。
- **次要配置折叠卡片**：编辑页中的低频策略项（如「进阶选项」）默认收起为可折叠卡片，标题行显示当前配置摘要与旋转展开箭头；展开后按当前风格渲染（Miuix 使用 `WindowSpinnerPreference` / `WindowDropdownPreference` + `BasicComponent`，玻璃使用 `GlassSegmented`）。

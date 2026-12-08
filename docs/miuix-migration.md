# Miuix 迁移记录

本文记录 Miuix（扁平界面）与液态玻璃双风格并存后的范围、例外与后续约定。
视觉规则的强制来源仍是 `docs/design-system.md`（§7 为 Miuix 例外），本文不替代规范。

## 结论

- Miuix 是**默认界面**：没有保存过选择的安装（含升级安装）进入 Miuix；显式选过玻璃的用户保持玻璃。
- 两套风格共用同一份布局与数据，只在共享组件内部通过 `AppStyle.current == UiStyle.MIUIX` 分流。
- **玻璃分支行为与视觉不变**；Miuix 分支使用原生控件或扁平表面。
- 生产页面没有「只做玻璃、未做 Miuix」的遗留分支；未迁移项是刻意不引入的能力，见下文。

## 分流骨架

| 层 | 玻璃 | Miuix |
| --- | --- | --- |
| 主题 | `FluidGlassTheme` / 玻璃 token | `MiuixTheme(miuixColorScheme(C.palette, dark))` |
| 壳层 | 折叠玻璃顶栏 + 胶囊浮动按钮 | 不透明页面条 + 卡片胶囊 |
| 底栏 | `LiquidBottomTabs` | `NavigationBar` |
| 卡片 | `PressCard` / `GroupCard` 自绘 | `Card` / `BasicComponent` |
| 输入 | `BasicTextField` + 自绘容器 | `MiuixTextField`（`TextFieldState`） |
| 分段 | `GlassSegmented` 自绘胶囊 | 原生 `TabRow` |
| 开关 / 滑块 | `LiquidToggle` / `LiquidSlider` | `Switch` / `Slider` |
| 面板 / 菜单 / 浮条 | `drawBackdrop` 玻璃 | 不透明 `Card` / 胶囊 |

共享组件必须同时提供两种渲染；新增组件不要只写玻璃分支。

## 令牌与例外

- 颜色全部来自 `C.*`；`MiuixTheme` 的配色由 `miuixColorScheme(C.palette, dark)` 派生，不再使用
  `lightColorScheme()` 默认值。
- 主色 `#0965CC`（深色 `#5B9DFF`），保证主色按钮白字 ≥ 4.5:1。
- 字号只用 `Type.*`；Miuix 大标题用 `Type.MiuixPageTitle`（32sp）。
- 圆角只用 `Corners.Md/Card/Sheet`；控件用 `Capsule()`。
- 图标只允许 16/20/24dp。
- Miuix 豁免明度阶梯阈值、允许 12dp 间距、`footnote2` 提升到 12sp；详见 `docs/design-system.md` §7。

## 已完成范围

- 壳层：顶栏、右上角胶囊、底栏、页面容器（Miuix 不建立 backdrop 录制层）。
- 分段控件：Miuix `TabRow` 外包 3dp 的 `C.Tonal` 轨道，选中的卡片色药丸保留可见边框，不会与白色卡片融合。
- 指令列表：卡片、长按锚点菜单、重命名弹窗、撤销条、搜索层、分类栏。
- 编辑器：标题、开关、分段策略、侧面板、块/条件/循环、变量行与变量插入（保留光标位置）。
- 参数输入：文本、数字、时长、循环次数、等待超时、步进器、描述、应用/日志/组件/图标搜索、
  应用手动输入、命令搜索层。
- 设置：主列表及各子页（含界面风格、外观、备份恢复、权限、层级、日志、剪贴板等）。
- 组件编辑与输出页：组件参数草稿、输出变量改名与保存。
- 详情页顶栏、图标尺寸与 `contentDescription` 语义。

## 未迁移 / 刻意不做

| 项 | 原因 |
| --- | --- |
| `miuix-nav`、`miuix-glass` | 本项目有自己的导航与玻璃实现；为单个 API 引入整套依赖不划算 |
| Miuix 的 backdrop 录制 / 玻璃组件 | 扁平风格不需要；`glassEffects` 在 Miuix 下提前返回，仅作玻璃分支兜底 |
| 环境色斑 `AmbientBackground` | 只在玻璃模式挂载 |

## 测试

| 测试 | 覆盖 |
| --- | --- |
| `MiuixStyleTest` | 默认风格与调色板派生 |
| `MiuixNavigationSmokeTest` | 四个主 tab 在 Miuix 下渲染与切换 |
| `MiuixSettingsPageTest` | 设置子页（界面风格）渲染与行点击 |
| `MiuixEditorSmokeTest` | 编辑器标题框/开关为 Miuix 控件，标题写入草稿 |
| `MiuixOutputPageTest` | 输出页多个 Miuix 输入框、改名保存 |
| `MiuixTextFieldTest` / `MiuixTextFieldFilterTest` | 适配器双向同步、`digitsOnly`/`truncated` |
| `PressCardMiuixTest` / `EditorPanelMiuixTest` / `GlassSegmentedMiuixTest` | 卡片、面板、分段控件分支 |
| `MiuixSearchOverlayTest` | 搜索层与退出搜索语义 |

UI 测试按类隔离（`forkEvery = 1`），新场景单独成类，避免 Compose 时钟互相影响。

## 新增组件检查单

1. 组件内先判 `AppStyle.current == UiStyle.MIUIX`，写 Miuix 分支后 `return`，玻璃分支保持原实现。
2. 颜色/字号/圆角/图标尺寸走 `C.*`、`Type.*`、`Corners.*`、16/20/24dp。
3. 输入用 `MiuixTextField`（需要光标时用 `TextFieldState` 重载）；过滤用 `digitsOnly` / `truncated`。
4. 为 Miuix 分支补一个独立测试类；玻璃分支的既有测试不得改动预期。

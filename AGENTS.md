# AGENTS.md

Flowglass（流光自动化）：Android 自动化 App（包名 `com.flowglass.demo`）。
技术栈：Kotlin + Jetpack Compose + **多主题 UX 架构（当前默认 Miuix `0.9.5-rc05` / COUI / 液态玻璃，支持扩展）** + Sora Editor `0.24.7`（纯 Java `Joni` TextMate 高亮）。

模块边界：
- `engine/` — KMP 纯逻辑（`commonMain`），不依赖 Android SDK。
- `androidApp/` — UI、多主题适配层、触发宿主、系统服务与 LSPosed 钩子。
- `backdrop/` — AndroidLiquidGlass 库源码（Apache-2.0），**禁止修改**。

---

## 构建、测试与验证（JDK 21）

所有 Gradle 命令**一律加 `--no-configuration-cache`**：

```bash
./gradlew :androidApp:assembleDebug --no-configuration-cache
./gradlew :androidApp:testDebugUnitTest --no-configuration-cache
./gradlew :engine:testAndroidHostTest --no-configuration-cache
./gradlew :androidApp:lintRelease --no-configuration-cache
./gradlew :androidApp:assembleRelease --no-configuration-cache   # R8，较慢
```

- 定向单测：`./gradlew :androidApp:testDebugUnitTest --tests "com.flowglass.demo.ui.SomeTest" --no-configuration-cache`
- 门禁脚本：`.github/scripts/` 下的 Python 检查随 CI 运行；改文档披露或版本元数据后执行 `python3 -m unittest discover -s .github/scripts` 自查。
- **架构清单刷新与校验**：改包结构、内置组件、Hook、权限、主题或设置路由后，按 [`docs/architecture.md`](docs/architecture.md) 运行 `FLOWGLASS_ARCH_MANIFEST_UPDATE=1 ./gradlew :androidApp:testDebugUnitTest --tests "com.flowglass.demo.design.ArchitectureManifestSyncTest" --no-configuration-cache`，再运行 `python3 .github/scripts/architecture_manifest.py --sync` 刷新 `.github/architecture-manifest.json` 与 `docs/architecture-index.md`；只读校验运行 `python3 .github/scripts/architecture_manifest.py --check`（CI 自动执行 `test_architecture_manifest.py`）。
- **候选包版本严禁复用**：只要某一 `versionCode` / `versionName` 的候选 APK 已发给用户验证，后续任何改动重新出包都必须先严格递增 `versionCode` 与 `versionName`，避免同名缓存或同版本号静默跳过覆盖安装。
- **UI 改动必须做实屏核验**：改 UI 布局、配色、主题或交互后，须在真机（优先）或模拟器安装最新包走查并截图复核（涵盖默认 Miuix 态与受影响主题态），不得仅凭编译或 Robolectric 通过认定视觉/手势达标，交付时分开报告编译、单测与实屏结果。

---

## 红线（不可违反）

1. **禁止闭源第三方逆向资料入库。** 任何闭源自动化软件的反编译内容、内部类名、字段名、动作 ID、注册表或文件格式，不得出现在代码、注释、测试、`docs/`、PR 描述或提交信息中。原始参考留在本机 `outputs/`。
2. **绝不直接推送 `main`。** 推 `main` 会触发构建并发布 `latest` Release。一律开独立分支 + PR 合并；提交前检查 `git status`，禁止顺手提交本机未跟踪/临时文件（`outputs/`、`.idea/`、`application.backup`）或非本任务引起的本地 `gradle/libs.versions.toml` 改动。
3. **签名材料不入库。** keystore 与密码仅保存在本机 `~/.flowglass/` 与 CI `release` environment。
4. **视觉、多主题与动效规范是强制门禁。** 由 `UiDesignSpecTest`、`TopBarLayoutTest`、`CompactDensityTest` 强制断言（详见 [`docs/design-system.md`](docs/design-system.md)、[`docs/uiux-motion.md`](docs/uiux-motion.md) 与 [`docs/themes/README.md`](docs/themes/README.md)）；`UiDesignSpecTest` 已覆盖全部 `system/` 浮窗源码与全部已注册主题（含 Miuix 与液态玻璃）的 WCAG 对比度：
   - **令牌与对比度**：禁止写死 `Color(0x...)`、圆角 `dp`、字号 `sp`；统一用 `Tokens.kt` 的 `C.*`、`Corners.*`、`Type.*`、`Compact.*`；所有主题均须满足 WCAG 文本与语义色对比度（正文 ≥ 7:1、次要/状态 ≥ 4.5:1、中文最小 12sp）。
   - **页头与导航**：根页统一 `Type.Title` 20sp 紧凑顶栏（Miuix 用 `SmallTopAppBar` 联动滚动收起 + 居中悬浮 Dock `FloatingNavigationBar`；玻璃用 `LargePageHeader` + 折叠顶栏 + `LiquidBottomTabs`）；详情页统一 `DetailTopBar`（`TopBarPageInset` 跟随 `Compact.PageInset`）；禁止在顶栏下重复同名 `GroupTitle` 或正文底部堆叠「返回」按钮；入口行名须与子页顶栏一致。
   - **设置页纯平无卡片**：设置首页及全部子页（`PageColumn(flat = page >= 30)`，含编辑器跳转的授权页）在**所有主题下**均为纯平通栏列表 + 分组标题 + 细分割线 + 无框脚注，禁止白色圆角卡片、`StatusCard` 仪表盘与灰底 `NoteCard`。
   - **极简开关与单总开关**：默认常驻或由勾选列表决定的能力不设冗余开关；日志系统**仅保留唯一总开关「启用日志记录」**。
   - **多主题完整分流与隔离**：新增共享控件须同时实现全部已注册 `UiStyle` 分支；非玻璃主题禁止进入 `drawBackdrop` / `AmbientBackground` 或叠画底部渐隐遮罩；纯只读状态用绿色对勾文字而非胶囊按钮；危险清空用危险红（`C.Bad` / `C.BadSoft`）并配空态禁用或二次确认。
   - **按钮与图标唯一实现**：按钮只允许复用 `ActionButtons.kt` / `EditorGlassPanels.kt` / `TopBar.kt` 共享组件，禁止私有 `Box + clickable/pressable + LineIcon` 按钮与 `legacyButton` 回流；删除统一 `DeleteItemButton`（`Ic.TrashMin`），`Ic.Close` 只表关闭/取消/清除；布尔启停用开关而非文字按钮；图标尺寸只用 16 / 20 / 24dp（`iconSize` 基线清零），禁止用 `＋ + － × ›` 字符代替图标。
   - **动效与全局覆盖窗**：通用动效规则见 [`docs/uiux-motion.md`](docs/uiux-motion.md)（P0/P1 静态门禁已补，未做全量真机帧率/视觉复审前不得宣称全应用动效合规；历史台账见 [`docs/uiux-motion-audit.md`](docs/uiux-motion-audit.md)）。业务页禁裸 `Dialog(`，弹层与覆盖窗保持 `show = false` 组合直至退场完成（`onDismissFinished` 后再 `removeView`）；无限装饰动画受活跃可见性与低动效门控；全局覆盖窗须纳入 `UiDesignSpecTest` 扫描并补 application context 组合测试。
5. **Hook 写面受白名单锁定。** `HookSurfaceAuditTest` 锁定允许拦截和写入设置的范围；新增系统侧写操作必须先更新审计白名单与规范文档。

---

## 主题 UX Skill 与分册调用规范（UI / UX / 动效强制）

凡是改动 UI、多主题适配、设置页、按钮/图标、顶底栏、弹层/菜单/页面切换/动效或全局覆盖窗，**开工前必须按改动涉及的主题加载对应 Skill 与主题规范分册**：

| 改动范围 | 必加载 Skill | 必读权威规范 |
| --- | --- | --- |
| 通用 UI、令牌、按钮/图标、纯平设置页、页头、无障碍、空态 | 涉及 Miuix 时加载 `miuix-guidelines`、`miuix-components` | [`docs/design-system.md`](docs/design-system.md)、[`docs/icons.md`](docs/icons.md) |
| **Miuix 主题（默认，`0.9.5-rc05`）** | `skill_view('miuix-guidelines')`、`skill_view('miuix-components')` | [`docs/themes/miuix.md`](docs/themes/miuix.md) |
| **液态玻璃主题（Liquid Glass）** | — | [`docs/themes/liquid-glass.md`](docs/themes/liquid-glass.md) |
| **COUI 主题（ColorOS 17）** | `skill_view('coui-ui-design')` | [`docs/themes/coui.md`](docs/themes/coui.md) |
| **新增第 N 套主题 UX**（如 M3 等） | 对应主题 Skill（如有） | [`docs/themes/README.md`](docs/themes/README.md)（接入清单 + 能力矩阵）、[`docs/design-system.md`](docs/design-system.md) |
| 动效、弹窗/弹层/菜单/页面切换、全局覆盖窗 | 涉及 Miuix 时加载 `miuix-guidelines`、`miuix-components` | [`docs/uiux-motion.md`](docs/uiux-motion.md)、对应 [`docs/themes/`](docs/themes/README.md) 分册、[`docs/uiux-motion-audit.md`](docs/uiux-motion-audit.md) |

跨主题高频防坑铁律（各主题完整参数陷阱、宿主播与示例见对应 `docs/themes/<theme>.md`）：

- **禁止凭记忆猜第三方 UI 库 API**：涉及 Miuix `0.9.5-rc05`（commit `a5e9370f2d553ff5c5c2c559df088a4312b0eced`）或未来引入的其他组件库，一律先查对应 Skill `references/` 与主题分册，缺失再核对 pinned 源码。
- **独立覆盖窗补齐 owner 并用真实上下文测试**：`WindowManager` 覆盖窗 `ComposeView` 运行在 application context，没有 `ComponentActivity`，必须显式提供 `LocalNavigationEventDispatcherOwner`（`OverlayNavigationOwnerProvider`）并转发平台返回；必须补 application context `ComposeView` 组合回归测试。
- **语义树文本不等于无视觉截断**：Compose `Text` 在视觉省略后语义树仍返回完整字符串，标签栏/窄屏排版必须按实测宽度或真机截图确认。
- **单测隔离与精炼**：`androidApp` 保持 `forkEvery = 1` + `maxParallelForks` 并行，防止全局主题状态 `AppStyle.current` 与 Compose 时钟跨测试类串扰；同领域回归用例优先合并到现有测试类（不按单个小场景新开碎片文件），不依赖 Android 框架的纯逻辑单测不加 `@RunWith(RobolectricTestRunner::class)`；同类内组合多个 `ScreenHarness` 场景时放在同一个 `@Test` 方法内顺序执行，避免 Robolectric 在方法间重置主线程 Looper 导致 `AndroidUiDispatcher` 失联。

---

## 改哪里，先读哪篇

按需只读与当前任务直接相关的规范（完整索引见 [`docs/README.md`](docs/README.md)）：

| 改动领域 | 必读文档 / Skill |
| --- | --- |
| 系统架构、模块边界、状态持久化、多主题与浮窗底座、编码形态与清单维护、CI 与语言策略 | [`docs/architecture.md`](docs/architecture.md)、[`docs/architecture-index.md`](docs/architecture-index.md)（自动生成，禁止手改） |
| 通用 UI、令牌、纯平设置页、页头、按钮与图标、编辑器、空态与无障碍 | [`docs/design-system.md`](docs/design-system.md)、[`docs/icons.md`](docs/icons.md) |
| 多主题架构、跨主题矩阵、新增主题 UX | [`docs/themes/README.md`](docs/themes/README.md) + 对应主题分册/Skill |
| Miuix 默认主题（悬浮 Dock、滚动顶栏、原生弹层、覆盖窗宿主与参数陷阱） | `skill_view('miuix-guidelines')`、`skill_view('miuix-components')`、[`docs/themes/miuix.md`](docs/themes/miuix.md) |
| 液态玻璃主题（明度阶梯、`GlassTokens`、旧系统降级、玻璃品牌动效） | [`docs/themes/liquid-glass.md`](docs/themes/liquid-glass.md) |
| 动效、弹窗/弹层/菜单/页面切换、全局覆盖窗生命周期 | [`docs/uiux-motion.md`](docs/uiux-motion.md)、[`docs/uiux-motion-audit.md`](docs/uiux-motion-audit.md) + 对应主题分册 |
| 日志系统、单总开关、5 条诊断通道、脱敏与流式 ZIP 导出 | [`docs/logging-architecture.md`](docs/logging-architecture.md) |
| 新增/修改触发器、动作、流程块与输出 | [`docs/output-variables.md`](docs/output-variables.md)、[`docs/component-output-checklist.md`](docs/component-output-checklist.md) |
| 变量语法、作用域、类型与展开 | [`docs/variables.md`](docs/variables.md) |
| 触发器匹配模式、重复触发、各类触发器能力边界 | [`docs/trigger-matching-and-repeat.md`](docs/trigger-matching-and-repeat.md)、[`docs/triggers-catalog.md`](docs/triggers-catalog.md) |
| 任务链控制流与执行预算 | [`docs/task-chain.md`](docs/task-chain.md) |
| JavaScript 脚本动作与安全披露 | [`docs/javascript-script-action.md`](docs/javascript-script-action.md) |
| LSPosed Hook、Binder、Root `force_stop` 写面 | [`docs/hook-write-policy.md`](docs/hook-write-policy.md)、[`docs/lsposed-hook-surface.md`](docs/lsposed-hook-surface.md) |
| SystemUI 钩子 / 应用方法钩子 | [`docs/systemui-hooks.md`](docs/systemui-hooks.md)、[`docs/method-hooks.md`](docs/method-hooks.md) |
| 无障碍保活 / 备份恢复与后台队列 | [`docs/a11y-keepalive.md`](docs/a11y-keepalive.md)、[`docs/restore-and-background-boundaries.md`](docs/restore-and-background-boundaries.md) |
| 发版与版本号基线 | [`docs/release-version-check.md`](docs/release-version-check.md) |

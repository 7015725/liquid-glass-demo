# AGENTS.md

Flowglass（流光自动化）：Android 自动化 App（包名 `com.flowglass.demo`）。
技术栈：Kotlin + Jetpack Compose + **双 UI 架构（默认 Miuix `0.9.5-rc05` / 液态玻璃）** + Sora Editor `0.24.7`（纯 Java `Joni` TextMate 高亮）。

模块边界：
- `engine/` — KMP 纯逻辑（`commonMain`），不依赖 Android SDK。
- `androidApp/` — UI、触发宿主、系统服务与 LSPosed 钩子。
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
- **候选包版本严禁复用**：只要某一 `versionCode` / `versionName` 的候选 APK 已发给用户验证，后续任何改动重新出包都必须先严格递增 `versionCode` 与 `versionName`，避免同名缓存或同版本号静默跳过覆盖安装。
- **UI 改动必须做实屏核验**：改 UI 布局、配色或交互后，须在模拟器或真机安装最新包走查并截图复核（涵盖 Miuix 默认态与必要的玻璃态），不得仅凭编译通过认定视觉达标。

---

## 红线（不可违反）

1. **禁止闭源第三方逆向资料入库。** 任何闭源自动化软件的反编译内容、内部类名、字段名、动作 ID、注册表或文件格式，不得出现在代码、注释、测试、`docs/`、PR 描述或提交信息中。原始参考留在本机 `outputs/`。
2. **绝不直接推送 `main`。** 推 `main` 会触发构建并发布 `latest` Release。一律开独立分支 + PR 合并；提交前检查 `git status`，禁止顺手提交本机未跟踪/临时文件（`outputs/`、`.idea/`、`application.backup`）或非本任务引起的本地 `gradle/libs.versions.toml` 改动。
3. **签名材料不入库。** keystore 与密码仅保存在本机 `~/.flowglass/` 与 CI `release` environment。
4. **视觉与 UX 规范是强制门禁。** `docs/design-system.md` 由 `UiDesignSpecTest`、`TopBarLayoutTest` 强制断言：
   - **令牌**：禁止写死 `Color(0x...)`、圆角 `dp`、字号 `sp`；统一用 `Tokens.kt` 的 `C.*`、`Corners.*`、`Type.*`。
   - **页头**：根页用 `LargePageHeader`，详情页用 `DetailTopBar`（`TopBarPageInset = 16.dp`）；禁止在页头下重复同名 `GroupTitle` 或底部堆叠「返回」按钮；入口行名须与子页顶栏标题一致。
   - **设置页纯平无卡片**：设置首页及全部子页（`PageColumn(flat = page >= 30)`，含编辑器跳转的授权页）统一为**纯平通栏列表 + 分组标题 + 细分割线 + 无框脚注**，禁止白色圆角卡片、`StatusCard` 仪表盘与灰底 `NoteCard`。
   - **极简开关与单总开关**：默认常驻或由勾选列表决定的能力（前台保活、剪贴板去重、无障碍保活总开关）不设冗余开关；日志系统**仅保留一个总开关「启用日志记录」**。
   - **双 UI 与对比度**：新增共享控件须同时实现 Miuix 与玻璃分支；Miuix 实底底栏禁止叠画底部渐隐遮罩；玻璃模式设置页跳过环境色斑且 `ListRow` 点击区与尾随开关隔离防双触发；纯只读状态用绿色对勾文字而非胶囊按钮；危险清空用危险红（`C.Bad`/`C.BadSoft`）并配确认或空态禁用。
   - **按钮与图标唯一实现**：按钮只允许复用 `ActionButtons.kt` / `EditorGlassPanels.kt` / `TopBar.kt` 的共享组件（`EditorPill`、`EditorPrimaryPill`、`EditorAddButton`、`RowIconButton`、`DeleteItemButton`、`InlineClearButton`、`TopBarIconButton`、`TopBarTextButton`），禁止页面内自造 `Box + clickable/pressable + LineIcon` 按钮；`EditorAddButton` 强制 `Ic.Plus`，删除统一 `DeleteItemButton`（`Ic.TrashMin`），`Ic.Close` 只表关闭/取消/清除；布尔启停用 `LiquidToggle` / `Switch`，不得做成文字按钮。图标尺寸只用 16/20/24dp（`ActionGlyph` / `TopBarGlyph` / 字段清除 16dp），`iconSize` 基线已清零，`legacyButton` 规则禁止 `EditorIconButton`、`VariableRowIconButton`、`CircleIconButton`、`IconActionButton`、`MiniActionChip` 回流；禁止用 `＋ + － × ›` 字符代替图标。细则见 `docs/design-system.md` §3/§6/§6.1/§12。
   - **动效规范（整改完成，待真机复审）**：动效分册见 `docs/uiux-motion.md`，按 Miuix `0.9.5-rc05` 审核；`docs/uiux-motion-audit.md` 记录审核项、证据与 §5 整改记录。Miuix 默认分支必须使用原生弹窗/弹层/菜单/页面动效（业务页统一用 `AppDialog`，禁止裸 `Dialog`；菜单用 `WindowListPopup`/`DropdownImpl`；底部面板用 `WindowBottomSheet`；页面 3+ 同级标签直接切换，只有 2 页用约 300ms EaseInOut），弹层 `show=false` 时保持组合直到退场完成，禁止 `if (show) Dialog`；无限装饰动画必须绑定活跃可见性/低动效设置；禁止在页面散落新 `tween`/弹簧/缩放字面量，自定义玻璃动效只走 `MotionTokens` 与已登记例外。P0/P1 静态门禁已补（`UiDesignSpecTest`），未做真机帧率/视觉复审前不得宣称全应用动效合规。**全局覆盖窗**（`WindowManager` + ComposeView，如全局剪贴板）的 Miuix 分支必须在覆盖窗根部放 `MiuixTheme` + `MiuixScaffold`，用 `OverlayBottomSheet` 承载面板、`OverlayDialog` 承载详情（不要用 `Window*` 在 application context 再起平台 Dialog）；关闭只置 `show=false`，等 `onDismissFinished` 后才 `removeView` 销毁 lifecycle，禁止自绘遮罩/`BackHandler` 与原生弹层争抢返回；玻璃分支保留自绘面板时同样用 `MotionTokens` 退场并在完成后清理。覆盖窗 UI 与 `ui/` 同受图标（16/20/24）、触控目标（≥40dp）、行内图标不得 `C.Primary` 的约束，`UiDesignSpecTest` 已把 `system/clipboard/ClipboardOverlay*.kt` 纳入扫描，新增全局浮窗须加入扫描并补原生宿主/退场单测。改 UI/弹层/菜单/页面切换前先读该规范与审计报告。
5. **Hook 写面受白名单锁定。** `HookSurfaceAuditTest` 锁定允许拦截和写入设置的范围；新增系统侧写操作必须先更新审计白名单与规范文档。

---

## 改哪里，先读哪篇

按需只读与当前任务直接相关的规范（完整索引见 [`docs/README.md`](docs/README.md)）：

| 改动领域 | 必读文档 |
| --- | --- |
| UI、双风格（Miuix/玻璃）、纯平设置页、页头、按钮与图标、编辑器、概览与空态 | `docs/design-system.md`、`docs/icons.md` |
| 全局浮窗、覆盖窗、剪贴板浮窗 | `docs/design-system.md` §14、`docs/uiux-motion.md` §2.2、`docs/uiux-motion-audit.md` §6 |
| 动效、弹窗/弹层/菜单/页面切换、低动效与性能 | `docs/uiux-motion.md`、`docs/uiux-motion-audit.md` |
| 日志系统、单总开关、5 条诊断通道、脱敏与流式 ZIP 导出 | `docs/logging-architecture.md` |
| 新增/修改触发器、动作、流程块与输出 | `docs/output-variables.md`、`docs/component-output-checklist.md` |
| 变量语法、作用域、类型与展开 | `docs/variables.md` |
| 触发器匹配模式、重复触发、各类触发器能力边界 | `docs/trigger-matching-and-repeat.md`、`docs/triggers-catalog.md` |
| 任务链控制流与执行预算 | `docs/task-chain.md` |
| JavaScript 脚本动作与安全披露 | `docs/javascript-script-action.md` |
| LSPosed Hook、Binder、Root `force_stop` 写面 | `docs/hook-write-policy.md`、`docs/lsposed-hook-surface.md` |
| SystemUI 钩子 / 应用方法钩子 | `docs/systemui-hooks.md`、`docs/method-hooks.md` |
| 无障碍保活 / 备份恢复与后台队列 | `docs/a11y-keepalive.md`、`docs/restore-and-background-boundaries.md` |
| 发版与版本号基线 | `docs/release-version-check.md` |

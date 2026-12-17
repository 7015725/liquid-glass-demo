# Flowglass 架构总览

> 本文是现行架构入口，只记录跨模块边界与不变量；主题、动效、变量、触发器与安全边界仍以对应专题文档为准。

## 1. 模块边界与依赖方向

Flowglass 是单仓库 Gradle 多模块工程（`settings.gradle.kts`：`:engine`、`:androidApp`、`:backdrop`）：

```text
:engine (KMP commonMain)  ←  :androidApp  →  :backdrop (只读外部玻璃库源码)
```

- **`:engine`**：纯 Kotlin Multiplatform 逻辑，不依赖 Android SDK。负责组件元数据与规则模型、触发器匹配与调度、任务链执行、变量与输出、参数编码/迁移（`RuleDocument.CURRENT_FORMAT_VERSION = 9`）。主要目录：`engine/src/commonMain/kotlin/com/flowglass/engine/`。
- **`:androidApp`**：唯一可安装应用（`com.flowglass.demo`）。承载 Compose UI 与多主题适配、`AppState`/持久化、系统服务（无障碍、通知监听、悬浮窗、快捷设置磁贴）、触发宿主与 LSPosed 钩子。入口：`MainActivity` → `FlowGlassApp()`；`FlowApp` 负责进程级初始化。
- **`:backdrop`**：Kyant AndroidLiquidGlass 库源码（Apache-2.0），只读；玻璃主题通过 `drawBackdrop`/`layerBackdrop` 采样，不修改库源码。
- **依赖方向**：`androidApp` 依赖 `engine` 与 `backdrop`；`engine` 不反向依赖 Android 或 `androidApp`。新增系统能力时宿主实现留在 `androidApp/system/`，可复用协议与数据模型沉到 `engine`。

## 2. 状态管理与持久化

```text
MainActivity → FlowGlassApp → AppRuntime (进程单例)
                               ├─ AppState（Model.kt，Compose 快照状态）
                               ├─ CommandStore（commands.json）
                               ├─ StorageQueue（串行写队列）
                               └─ AppLogStore / DiagnosticLogStore
```

- **唯一进程所有者**：`AppRuntime`（`ui/AppPersistence.kt`）同时服务 Activity 与同进程触发前台服务，避免双方各持一份状态互相覆盖；`AppState` 含 Compose `SnapshotStateList`/`SnapshotStateMap`，只在主线程创建，读取走 `StoreLoadCache`。
- **写入路径**：`observeStoredState` 对 `state.snapshot()` 做 500ms 防抖后调用 `requestSave`；写入排队到 `StorageQueue`，按 epoch 丢弃过期候选。`CommandStore` 用 `AtomicFile` + 全局 `storeLock`，写后校验读回字节，失败保留原文件并上报 `storageError`。
- **迁移与修复**：旧文件经 `LegacyFileMigration` 迁移，写前通过 `backupBeforeWrite` 保留备份；`CommandStore.repair`/`commitRestore` 用于备份恢复事务；未知或废弃触发器字段按 fail-closed 处理，不静默丢弃或重写。
- **恢复边界**：恢复备份会保留未保存草稿/授权不继承的安全边界，并禁止在恢复事务期间被普通保存覆盖。详见 [restore-and-background-boundaries.md](restore-and-background-boundaries.md)。

## 3. 多主题 UX 与浮窗架构

```text
UiStyle 能力契约（UiStyle.kt）
  └─ palette(dark) / usesGlassBackdrop / pageInset / dividerStart / corners / selectorIcon
      ├─ Tokens.kt：C.*、Corners.*、Compact.*、MotionTokens.*
      ├─ App.kt：AppThemeRoot、导航/滚动状态、PageSwitchHost、PageColumn、ScrollThumb
      ├─ MiuixShellChrome.kt：Miuix 授权绕道壳、SmallTopAppBar 滚动联动、FloatingNavigationBar
      └─ GlassShellChrome.kt：玻璃主壳、折叠玻璃顶栏、LiquidBottomTabs、NavIcon
```

- **能力枚举而非二元判断**：`UiStyle.entries` 显式声明调色板、是否使用玻璃 backdrop、页边距、分割线起点、圆角集合与选择器图标；新增主题必须穷举补齐。新增完整接入清单见 [themes/README.md](themes/README.md)。
- **设计令牌唯一来源**：`Tokens.kt` 的 `C.*`、`Corners.*`、`Compact.*`、`Type.*`、`MotionTokens.*`；业务页面禁止写死原始颜色、圆角、字号与散落 `tween`。
- **顶底栏联动**：`App.kt` 持有共享 `chromeVisible` / `topBarHide` / `navHide` 与 `NestedScrollConnection`；Miuix 壳层实现顶栏 `SmallTopAppBar` 收起/恢复与状态栏保护带，玻璃壳层维持既有折叠玻璃顶栏与底部渐隐遮罩（仅 `usesGlassBackdrop` 主题渲染）。
- **全局浮窗宿主**：`ActionOverlays.kt` 的 `OverlayHost` 使用 application context `ComposeView`，统一实现 `LifecycleOwner`、`SavedStateRegistryOwner`、`OnBackPressedDispatcherOwner` 与 `NavigationEventDispatcherOwner`；`OverlayNavigationOwnerProvider` 向 `LocalNavigationEventDispatcherOwner` 注入 owner，平台返回经 `DirectNavigationEventInput` 转发，`MiuixTheme` 根包装只对 Miuix 主题启用。剪贴板全局浮窗独立走 `ClipboardOverlay`/`ClipboardOverlayScreen` 的等价宿主生命周期（`show=false` 等 `onDismissFinished` 后再移除视图）。
- **门禁**：`UiDesignSpecTest` 覆盖全部主题调色板 WCAG 对比度、全部 `system/` 浮窗源码与令牌/组件规则；`CompactDensityTest`、`TopBarLayoutTest` 与 `HookSurfaceAuditTest` 锁定紧凑布局、顶栏尺寸与 Hook 写面。

## 4. 系统能力四层模型

| 层 | 运行位置/入口 | 能力示例 | 规范入口 |
| --- | --- | --- | --- |
| **普通 API** | App 进程，`androidApp/system/`、`NormalTasks` | 通知、媒体、网络、音量、应用内任务链与动作 | [task-chain.md](task-chain.md)、[output-variables.md](output-variables.md) |
| **无障碍** | `FlowAccessibilityService` 与 `system/a11y/` | 无障碍事件监听、手势注入、保活/启用 | [a11y-keepalive.md](a11y-keepalive.md)、[triggers-catalog.md](triggers-catalog.md) |
| **Root** | `system/Root.kt` / `RootSession` / `RootTasks` | 受控 shell、系统设置写入、输入与跨应用操作 | [hook-write-policy.md](hook-write-policy.md) |
| **LSPosed** | `xposed/`（`system_server`/SystemUI 进程） | 只读事件观察、白名单拦截、SystemUI 独立只读钩子 | [lsposed-hook-surface.md](lsposed-hook-surface.md)、[systemui-hooks.md](systemui-hooks.md)、[method-hooks.md](method-hooks.md) |

动作层注册在 `system/exec/ActionLayers.kt`（`NORMAL` / `ROOT`；`XPOSED` 动作当前无实现）并由引擎 `BuiltInActions`/`BuiltInComponents` 元数据与覆盖测试约束；触发器来源与层实现由 `TriggerLayers`/`TriggerTypes` 统一声明。任何新钩子先改注册表与 `HookSurfaceAuditTest` 白名单，不得绕过写策略。

## 5. 测试、CI 与多语言策略

- **PR 快速门禁**：`.github/workflows/build.yml` 的 `Run fast static design and hook guards`（仅 `pull_request`）执行 `UiDesignSpecTest`、`CompactDensityTest`、`TopBarLayoutTest`、`HookSurfaceAuditTest`；同 job 的 Python 脚本守卫（`Check report and signing workflow guards`）与 `assembleDebug` 一并校验。
- **显式全量**：手动 `workflow_dispatch` 勾选 `full_checks` 才运行 `:engine:testAndroidHostTest`、`:androidApp:testDebugUnitTest`、完整 `lintRelease` 与测试计数上报；平时不自动跑全量。
- **发布链**：合并 `main` 后触发 `Build APK` 的 `build` → `sign` → `publish`（正式签名仅在受保护 `release` environment）；发版前按 [release-version-check.md](release-version-check.md) 校验候选与上一正式发布基线（`versionCode` 严格递增、`versionName`/APK 文件名不得复用）。
- **真机验收**：编译与 Robolectric 通过不等于实屏视觉/手势达标；涉及 UI/主题/浮窗/钩子的改动须按主题规范在真机（优先）或模拟器截图走查。
- **多语言策略**：当前为**中文优先**；系统级声明/组件标签等资源集中在 `values/strings.xml`，业务界面文案仍主要直接写在代码与文档中，**尚未做全量多语言抽取**；新增系统级声明走资源文件，不在本轮假称已完成全量 i18n。

## 6. 相关规范索引

- 视觉与通用 UX：[design-system.md](design-system.md)、[uiux-motion.md](uiux-motion.md)
- 主题分册：[themes/miuix.md](themes/miuix.md)、[themes/liquid-glass.md](themes/liquid-glass.md)
- 变量与组件：[variables.md](variables.md)、[output-variables.md](output-variables.md)、[component-output-checklist.md](component-output-checklist.md)
- 运行与发布：[logging-architecture.md](logging-architecture.md)、[release-version-check.md](release-version-check.md)

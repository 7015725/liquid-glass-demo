<!-- 本文件由 .github/scripts/architecture_manifest.py --render 自动生成，禁止手改。 -->

# Flowglass 架构清单与关联索引

> **自动生成，禁止手改。** 本文件由 `.github/scripts/architecture_manifest.py --render` 从 `.github/architecture-manifest.json` 确定性渲染；机器可读单一真源是清单 JSON，人工维护的模块/包职责在 `.github/architecture-packages.json`。源码注册表变化后依次运行 `ArchitectureManifestSyncTest`（`FLOWGLASS_ARCH_MANIFEST_UPDATE=1`）与 `architecture_manifest.py --sync`。

> **统计**：Gradle 模块 3 · 源码包 29 · 映射表/注册表 24 · 内置组件 235（触发器 88 / 条件 48 / 动作 88 / 流程块 11） · Hook 41 · 权限 19 · 设置路由 28 · 主题 3

## 1. Gradle 模块清单

| 模块 | 层次 | 只读 | 依赖 | 职责 |
| --- | --- | --- | --- | --- |
| `:engine` | domain-kmp | 否 | — | KMP 纯逻辑引擎：组件元数据、规则/触发器调度、任务链执行、变量与输出、旧存档迁移；不依赖 Android SDK |
| `:androidApp` | app | 否 | `:engine, :backdrop` | Android 应用：Compose 多主题 UI、全局覆盖窗宿主、系统服务与触发宿主、LSPosed 钩子 |
| `:backdrop` | library | 是 | — | Kyant AndroidLiquidGlass 玻璃材质库源码（Apache-2.0，只读） |

## 2. 源码包索引表

| 模块 | 包路径 | 源码目录 | 层次 | 职责 | 核心入口文件 |
| --- | --- | --- | --- | --- | --- |
| `:engine` | `com.flowglass.engine` | `engine/src/commonMain/kotlin/com/flowglass/engine` | domain-kmp | 引擎公共 API：组件元数据与注册表、规则模型与校验、任务执行、变量与模板、输出目录 | `Component.kt`<br>`BuiltInComponents.kt`<br>`BuiltInActions.kt`<br>`BuiltInBlocks.kt`<br>`ComponentRegistry.kt`<br>`Rule.kt`<br>`Execution.kt`<br>`Output.kt`<br>`Variables.kt` |
| `:engine` | `com.flowglass.engine.log` | `engine/src/commonMain/kotlin/com/flowglass/engine/log` | domain-kmp | 引擎执行追踪与脱敏规则 | `Trace.kt`<br>`TraceRedaction.kt` |
| `:engine` | `com.flowglass.engine.methodhook` | `engine/src/commonMain/kotlin/com/flowglass/engine/methodhook` | domain-kmp | 应用方法钩子模型、解析规则与线协议编解码 | `MethodHookModel.kt`<br>`MethodHookResolver.kt`<br>`MethodHookWire.kt` |
| `:engine` | `com.flowglass.engine.trigger` | `engine/src/commonMain/kotlin/com/flowglass/engine/trigger` | domain-kmp | 触发器模型/分发、系统规则快照与 system_server 动作白名单 | `TriggerModel.kt`<br>`TriggerDispatcher.kt`<br>`SystemActionWhitelist.kt`<br>`SystemRuleSnapshot.kt`<br>`SystemRunReport.kt` |
| `:engine` | `com.flowglass.engine` | `engine/src/androidMain/kotlin/com/flowglass/engine` | platform-kmp | Android 平台旧文件迁移与写前备份实现 | `LegacyFileMigration.kt` |
| `:androidApp` | `com.flowglass.demo` | `androidApp/src/main/java/com/flowglass/demo` | app-entry | 应用入口：Application 初始化与单 Activity Compose 宿主 | `FlowApp.kt`<br>`MainActivity.kt` |
| `:androidApp` | `com.flowglass.demo.liquid` | `androidApp/src/main/java/com/flowglass/demo/liquid` | theme-glass | 液态玻璃主题自绘控件：底栏、按钮、滑块与开关 | `LiquidBottomTabs.kt`<br>`LiquidBottomTab.kt`<br>`LiquidButton.kt`<br>`LiquidToggle.kt`<br>`LiquidSlider.kt` |
| `:androidApp` | `com.flowglass.demo.system` | `androidApp/src/main/java/com/flowglass/demo/system` | system | 系统能力门面：权限目录、Root 授权/会话、保活、快捷指令与规则发布 | `Perms.kt`<br>`Root.kt`<br>`RootGrants.kt`<br>`KeepAlive.kt`<br>`SystemRulePublisher.kt`<br>`SystemHookSettings.kt`<br>`SystemUiSettings.kt` |
| `:androidApp` | `com.flowglass.demo.system.a11y` | `androidApp/src/main/java/com/flowglass/demo/system/a11y` | system-service | 无障碍保活策略、服务目录、启用器与保活巡查 | `A11yKeepAlivePolicy.kt`<br>`A11yServiceCatalog.kt`<br>`A11yServiceEnabler.kt`<br>`A11yWatchdog.kt`<br>`A11yDirectWriter.kt` |
| `:androidApp` | `com.flowglass.demo.system.clipboard` | `androidApp/src/main/java/com/flowglass/demo/system/clipboard` | system-service | 全局剪贴板历史、归档、覆盖窗宿主与 Miuix/玻璃界面 | `ClipboardOverlay.kt`<br>`ClipboardOverlayScreen.kt`<br>`ClipboardArchive.kt`<br>`ClipboardHistoryStore.kt` |
| `:androidApp` | `com.flowglass.demo.system.exec` | `androidApp/src/main/java/com/flowglass/demo/system/exec` | system-exec | 执行层：动作/条件宿主实现、Normal/Root 任务分派与全局浮窗宿主 | `ActionLayers.kt`<br>`ActionOverlays.kt`<br>`ExecutionEngine.kt`<br>`NormalTasks.kt`<br>`RootTasks.kt`<br>`RootSession.kt`<br>`AndroidConditionProvider.kt` |
| `:androidApp` | `com.flowglass.demo.system.floatingtool` | `androidApp/src/main/java/com/flowglass/demo/system/floatingtool` | system-service | 动态悬浮工具窗口管理与共享渲染内容 | `FloatingToolManager.kt`<br>`FloatingToolOverlayContent.kt` |
| `:androidApp` | `com.flowglass.demo.system.log` | `androidApp/src/main/java/com/flowglass/demo/system/log` | system-service | 单总开关日志系统：SQLite 执行追踪、5 条诊断通道、导出与崩溃回捞 | `AppLogStore.kt`<br>`DiagnosticLogStore.kt`<br>`LogSettings.kt`<br>`AsyncFileLogSink.kt`<br>`ProcessExitReasonRecorder.kt` |
| `:androidApp` | `com.flowglass.demo.system.quickpanel` | `androidApp/src/main/java/com/flowglass/demo/system/quickpanel` | system-service | 快捷面板预设模型、持久化与悬浮覆盖窗 | `QuickPanelOverlay.kt`<br>`QuickPanelOverlayContent.kt`<br>`QuickPanelStore.kt`<br>`QuickPanelModels.kt` |
| `:androidApp` | `com.flowglass.demo.system.privileged` | `androidApp/src/main/java/com/flowglass/demo/system/privileged` | system-exec | 特权常驻 app_process 通道与 Shizuku 双兼容操作层：二进制帧 RPC、内存截屏、零 fork 输入注入、后台剪贴板与前台查询 | `PrivilegedProtocol.kt`<br>`PrivilegedBackend.kt`<br>`PrivilegedOps.kt`<br>`PrivilegedDaemonMain.kt`<br>`AppProcessPrivilegedClient.kt` |
| `:androidApp` | `com.flowglass.demo.system.quicktile` | `androidApp/src/main/java/com/flowglass/demo/system/quicktile` | system-service | 快捷设置磁贴槽位注册、配置持久化、安装与图标渲染 | `QuickTileRegistry.kt`<br>`QuickTileCoordinator.kt`<br>`QuickTileInstaller.kt`<br>`QuickTileStore.kt` |
| `:androidApp` | `com.flowglass.demo.system.script` | `androidApp/src/main/java/com/flowglass/demo/system/script` | system-exec | 脚本运行时与原生基建桥：QuickJS-NG 现代 ES2023 沙箱引擎、Rhino 兼容路由与 16KB 原生核心桥 | `JsScriptRuntime.kt`<br>`QuickJsRuntime.kt`<br>`NativeRuntimeBridge.kt` |
| `:androidApp` | `com.flowglass.demo.system.vision` | `androidApp/src/main/java/com/flowglass/demo/system/vision` | system-exec | 原生 C++ 屏幕视觉与底层输入桥：多点找色、粗精两级 ZNCC 找图、画面静止检测与 evdev/uinput 接口 | `NativeVision.kt`<br>`NativeInputBridge.kt`<br>`ScreenVisionActions.kt` |
| `:androidApp` | `com.flowglass.demo.system.ext` | `androidApp/src/main/java/com/flowglass/demo/system/ext` | system-service | 按需扩展包底座：.fgpack 签名/SHA-256/16KB ELF 校验、只读 DexClassLoader 与离线 OCR/语音 SPI 运行时 | `ExtensionManifest.kt`<br>`ExtensionVerifier.kt`<br>`ExtensionPackManager.kt`<br>`ExtensionRuntimeActions.kt` |
| `:androidApp` | `com.flowglass.demo.system.dexkit` | `androidApp/src/main/java/com/flowglass/demo/system/dexkit` | system-service | 主进程独立 DexKit 字节码定位与指纹/版本缓存：仅辅助只读系统钩子抗 ROM 漂移与应用方法调用查找，绝不注入 system_server 或目标进程 | `HookResolutionCache.kt`<br>`DexKitScanner.kt`<br>`SystemHookDexResolver.kt`<br>`AppMethodDexFinder.kt` |
| `:androidApp` | `com.flowglass.demo.system.trigger` | `androidApp/src/main/java/com/flowglass/demo/system/trigger` | system-trigger | 触发宿主与来源：服务、监听器、规则映射、Hook 订阅与调度 | `TriggerService.kt`<br>`TriggerHost.kt`<br>`TriggerLayers.kt`<br>`TriggerSources.kt`<br>`TriggerMapping.kt`<br>`SystemHookSubscriptions.kt`<br>`TriggerWorker.kt` |
| `:androidApp` | `com.flowglass.demo.ui` | `androidApp/src/main/java/com/flowglass/demo/ui` | ui | 共享页面、主题令牌、双主题壳层、编辑器与设置页 | `App.kt`<br>`MiuixShellChrome.kt`<br>`GlassShellChrome.kt`<br>`Tokens.kt`<br>`UiStyle.kt`<br>`Components.kt`<br>`SettingsScreens.kt`<br>`CommandList.kt`<br>`CommandEditor.kt`<br>`Model.kt`<br>`AppPersistence.kt` |
| `:androidApp` | `com.flowglass.demo.ui.editor` | `androidApp/src/main/java/com/flowglass/demo/ui/editor` | ui | Sora 脚本编辑器宿主、TextMate 语法加载与品牌主题桥接 | `SoraEditorHost.kt`<br>`SoraTextMateRegistry.kt`<br>`FlowglassScriptLanguage.kt` |
| `:androidApp` | `com.flowglass.demo.xposed` | `androidApp/src/main/java/com/flowglass/demo/xposed` | xposed | system_server LSPosed 入口、Hook 声明/桥接/写策略、系统侧动作目录与规则快照 | `XposedEntry.kt`<br>`Api102Entry.kt`<br>`SystemHook.kt`<br>`SystemHookCandidates.kt`<br>`HookSpec.kt`<br>`HookWritePolicy.kt`<br>`HookBridge.kt`<br>`SystemActionCatalog.kt` |
| `:androidApp` | `com.flowglass.demo.xposed.a11y` | `androidApp/src/main/java/com/flowglass/demo/xposed/a11y` | xposed | system_server 无障碍保活观察与写回钩子 | `A11yKeepAliveHook.kt`<br>`A11yKeepAliveProtocol.kt`<br>`A11yRepairWorker.kt`<br>`A11yConnectionOps.kt` |
| `:androidApp` | `com.flowglass.demo.xposed.method` | `androidApp/src/main/java/com/flowglass/demo/xposed/method` | xposed | 应用方法钩子服务端/客户端、Binder 通道与配置发布 | `MethodHookEventService.kt`<br>`MethodHookBinderClient.kt`<br>`MethodHookConfigPublisher.kt`<br>`MethodHookInstaller.kt` |
| `:androidApp` | `com.flowglass.demo.xposed.systemui` | `androidApp/src/main/java/com/flowglass/demo/xposed/systemui` | xposed | SystemUI 只读观察钩子、Binder 事件服务与边缘/展开门控 | `SystemUiHook.kt`<br>`SystemUiHookCandidates.kt`<br>`SystemUiEventService.kt`<br>`SystemUiEventClient.kt`<br>`SystemUiProtocol.kt` |
| `:backdrop` | `com.kyant.backdrop` | `backdrop/src/commonMain/kotlin/com/kyant/backdrop` | library | AndroidLiquidGlass 公共 API 与玻璃效果/阴影实现（只读，禁止修改） | `Backdrop.kt`<br>`DrawBackdropModifier.kt`<br>`RuntimeShader.kt` |
| `:androidApp` | `com.flowglass.demo.system.compat` | `androidApp/src/main/java/com/flowglass/demo/system/compat` | app | 设备兼容性评估：六态模型、组件约束表、只读能力探针、运行时失败归因与脱敏报告 | `ComponentCompatModel.kt`<br>`ComponentCompatCatalog.kt`<br>`DeviceCompatEvaluator.kt`<br>`DeviceCapabilityProbe.kt`<br>`ComponentCompatEvidenceStore.kt` |

## 3. 全仓映射表 / 注册表总目录

| 名称 | 类别 | 编码形态 | 源码 | 防漂移门禁 |
| --- | --- | --- | --- | --- |
| BuiltInComponents / ComponentRegistry | 组件元数据总表 | `declarative-code`（代码内声明式） | `engine/src/commonMain/kotlin/com/flowglass/engine/BuiltInComponents.kt` | `ComponentLayerDeclarationTest`<br>`LayerImplementationCoverageTest`<br>`ArchitectureManifestSyncTest` |
| OutputCatalog | 变量输出模型总表 | `declarative-code`（代码内声明式） | `engine/src/commonMain/kotlin/com/flowglass/engine/Output.kt` | `OutputVariablesTest`<br>`ArchitectureManifestSyncTest` |
| ActionLayers | 动作执行层注册表 | `hardcoded`（硬编码） | `androidApp/src/main/java/com/flowglass/demo/system/exec/ActionLayers.kt` | `LayerImplementationCoverageTest`<br>`ArchitectureManifestSyncTest` |
| TriggerLayers | 触发器执行层注册表 | `hardcoded`（硬编码） | `androidApp/src/main/java/com/flowglass/demo/system/trigger/TriggerLayers.kt` | `LayerImplementationCoverageTest`<br>`ArchitectureManifestSyncTest` |
| SystemActionWhitelist | system_server 规则执行白名单 | `hardcoded`（硬编码） | `engine/src/commonMain/kotlin/com/flowglass/engine/trigger/SystemActionWhitelist.kt` | `SystemActionWhitelistTest`<br>`ArchitectureManifestSyncTest` |
| SystemActionCatalog | 系统侧动作目录 | `hardcoded`（硬编码） | `androidApp/src/main/java/com/flowglass/demo/xposed/SystemActionCatalog.kt` | `SystemActionCatalogTest` |
| SystemHookFamily | Hook 家族位掩码 | `declarative-code`（代码内声明式） | `androidApp/src/main/java/com/flowglass/demo/xposed/SystemHookFamily.kt` | `HookSurfaceAuditTest`<br>`ArchitectureManifestSyncTest` |
| SystemHookCandidates | system_server Hook 注册表 | `declarative-code`（代码内声明式） | `androidApp/src/main/java/com/flowglass/demo/xposed/SystemHookCandidates.kt` | `HookSurfaceAuditTest`<br>`ArchitectureManifestSyncTest` |
| SystemUiHookCandidates | SystemUI 只读 Hook 注册表 | `declarative-code`（代码内声明式） | `androidApp/src/main/java/com/flowglass/demo/xposed/systemui/SystemUiHookCandidates.kt` | `HookSurfaceAuditTest`<br>`ArchitectureManifestSyncTest` |
| HookWritePolicy | Hook 写面准入策略 | `declarative-code`（代码内声明式） | `androidApp/src/main/java/com/flowglass/demo/xposed/HookWritePolicy.kt` | `HookSurfaceAuditTest` |
| SystemHookSubscriptions | 规则到 Hook 家族的订阅映射 | `hardcoded`（硬编码） | `androidApp/src/main/java/com/flowglass/demo/system/trigger/SystemHookSubscriptions.kt` | `SystemHookSubscriptionsTest`<br>`ArchitectureManifestSyncTest` |
| Perms.all | 运行时权限与系统设置授权目录 | `hardcoded`（硬编码） | `androidApp/src/main/java/com/flowglass/demo/system/Perms.kt` | `ComponentPermissionsTest`<br>`ArchitectureManifestSyncTest` |
| TriggerTypes.sourceOf | 触发器类型到事件源映射 | `hardcoded`（硬编码） | `engine/src/commonMain/kotlin/com/flowglass/engine/trigger/TriggerModel.kt` | `ArchitectureManifestSyncTest` |
| NormalTasks | 普通层动作实现分派 | `hardcoded`（硬编码） | `androidApp/src/main/java/com/flowglass/demo/system/exec/NormalTasks.kt` | `LayerImplementationCoverageTest` |
| RootTasks | Root 层动作实现分派 | `hardcoded`（硬编码） | `androidApp/src/main/java/com/flowglass/demo/system/exec/RootTasks.kt` | `LayerImplementationCoverageTest` |
| CommandCatalog.display | 组件编辑器显示名与搜索目录 | `hardcoded`（硬编码） | `androidApp/src/main/java/com/flowglass/demo/ui/CommandCatalog.kt` | `CanonicalDisplayTest` |
| SettingsPage | 设置子页路由表与层级树 | `hardcoded`（硬编码） | `androidApp/src/main/java/com/flowglass/demo/ui/SettingsScreens.kt` | `SettingsRuntimeHierarchyTest`<br>`ArchitectureManifestSyncTest` |
| QuickTileRegistry | 快捷设置磁贴槽位注册表 | `hardcoded`（硬编码） | `androidApp/src/main/java/com/flowglass/demo/system/quicktile/QuickTileRegistry.kt` | `QuickTilesSettingsUiTest` |
| UiStyle | 多主题枚举与能力契约 | `hardcoded`（硬编码） | `androidApp/src/main/java/com/flowglass/demo/ui/UiStyle.kt` | `UiDesignSpecTest`<br>`ArchitectureManifestSyncTest` |
| 图标资源索引（index.json + paths/**） | 图标目录与矢量路径资源 | `softcoded-asset`（JSON 软编码） | `androidApp/src/main/assets/icons/index.json`<br>`androidApp/src/main/assets/icons/paths`<br>`tools/icons/generate_icons.py` | `test_architecture_manifest.py` |
| TextMate 语言与主题资源 | 脚本编辑器语法与主题 | `softcoded-asset`（JSON 软编码） | `androidApp/src/main/assets/textmate/languages.json`<br>`androidApp/src/main/assets/textmate/themes`<br>`androidApp/src/main/java/com/flowglass/demo/ui/editor/SoraTextMateRegistry.kt` | `test_architecture_manifest.py` |
| UI 设计门禁基线 | 历史样式债计数基线 | `softcoded-asset`（JSON 软编码） | `.github/ui-design-baseline.json` | `UiDesignSpecTest` |
| 发布版本基线 | 上一正式发布版本标识 | `softcoded-asset`（JSON 软编码） | `.github/release-baseline.json` | `test_release_baseline_workflow.py` |
| 架构清单单一真源 | 机器可读架构清单与语义关联矩阵 | `softcoded-asset`（JSON 软编码） | `.github/architecture-manifest.json` | `ArchitectureManifestSyncTest`<br>`test_architecture_manifest.py` |

## 4. 内置组件跨层关联总表

### 触发器（88）

| typeId | 名称 | 分类 | 执行层 | 权限 | 触发源 | Hook Family | system_server 白名单 | 输出数 |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| `trigger.accessibility_changed` | 无障碍服务变更 | 系统 | `NORMAL` | — | BROADCAST | — | 否 | 2 |
| `trigger.activity` | Activity 生命周期 | 应用 | `XPOSED` | — | SYSTEM | ACTIVITY | 否 | 4 |
| `trigger.app_crash` | 应用崩溃 / ANR | 应用 | `XPOSED` | — | SYSTEM | CRASH | 否 | 3 |
| `trigger.app_foreground` | 应用前台/离开 | 应用 | `XPOSED`<br>`ROOT`<br>`NORMAL` | `foreground_app` | APP | FOREGROUND | 否 | 2 |
| `trigger.app_foreground_any` | 任意应用前台/离开 | 应用 | `XPOSED`<br>`ROOT`<br>`NORMAL` | `foreground_app` | APP | FOREGROUND | 否 | 3 |
| `trigger.app_method_call` | 应用方法调用 | 应用 | `XPOSED` | — | METHOD_HOOK | — | 否 | 6 |
| `trigger.app_process` | 应用进程启动/结束 | 应用 | `XPOSED` | — | SYSTEM | PROCESS | 否 | 2 |
| `trigger.audio_focus` | 音频焦点 | 媒体 | `XPOSED` | — | SYSTEM | AUDIO | 否 | 2 |
| `trigger.back_nav` | 返回导航 | 手势 | `ROOT` | — | ROOT_INPUT | — | 否 | 2 |
| `trigger.back_nav_done` | 返回导航完成 | 手势 | `XPOSED` | — | SYSTEM | BACK_NAV | 否 | 2 |
| `trigger.back_nav_start` | 返回导航开始 | 手势 | `XPOSED` | — | SYSTEM | BACK_NAV | 否 | 1 |
| `trigger.battery_full` | 电池充满 | 设备 | `NORMAL` | — | BATTERY | — | 否 | 1 |
| `trigger.battery_level` | 电量 | 设备 | `NORMAL` | — | BATTERY | — | 否 | 1 |
| `trigger.battery_low` | 电量低于 | 设备 | `NORMAL` | — | BATTERY | — | 否 | 1 |
| `trigger.battery_overheat` | 电池过热 | 设备 | `NORMAL` | — | BATTERY | — | 否 | 1 |
| `trigger.battery_temperature` | 电池温度变化 | 设备 | `NORMAL` | — | BATTERY | — | 否 | 1 |
| `trigger.bluetooth` | 蓝牙连接/断开 | 网络 | `NORMAL` | `bluetooth_connect` | BLUETOOTH | — | 否 | 2 |
| `trigger.bluetooth_status` | 蓝牙开关 | 网络 | `NORMAL` | `bluetooth_connect` | BLUETOOTH | — | 否 | 2 |
| `trigger.boot_completed` | 开机完成 | 设备 | `NORMAL` | — | BOOT | — | 否 | 1 |
| `trigger.broadcast` | 收到广播 | 系统 | `NORMAL` | — | BROADCAST | — | 否 | 4 |
| `trigger.browser_intercept` | 浏览器拦截 | 系统 | `NORMAL` | — | BROWSER | — | 否 | 4 |
| `trigger.browser_url` | 浏览器地址 | 系统 | `NORMAL` | `a11y` | A11Y | — | 否 | 3 |
| `trigger.calendar_changed` | 日历变更 | 系统 | `NORMAL` | `calendar` | CALENDAR | — | 否 | 1 |
| `trigger.call_state` | 通话状态 | 电话 | `NORMAL` | `phone_state` | PHONE | — | 否 | 1 |
| `trigger.charging` | 充电状态 | 设备 | `NORMAL` | — | POWER | — | 否 | 1 |
| `trigger.clipboard_changed` | 剪贴板发生变化 | 系统 | `XPOSED`<br>`NORMAL` | — | CLIPBOARD | CLIPBOARD | 否 | 4 |
| `trigger.corner_swipe` | 角落滑动 | 手势 | `ROOT` | — | ROOT_INPUT | GESTURE | 否 | 3 |
| `trigger.dark_mode_status` | 深色模式开关 | 设备 | `NORMAL` | — | BROADCAST | — | 否 | 1 |
| `trigger.dnd_status` | 免打扰开关 | 设备 | `NORMAL` | — | BROADCAST | — | 否 | 1 |
| `trigger.dynamic_shortcut` | 动态快捷方式 | 应用 | `XPOSED` | — | SHORTCUT | SHORTCUT | 否 | 2 |
| `trigger.edge_gesture` | 边缘手势 | 手势 | `ROOT` | — | ROOT_INPUT | GESTURE | 否 | 4 |
| `trigger.first_unlock` | 首次解锁 | 设备 | `NORMAL` | — | SCREEN | — | 否 | 1 |
| `trigger.foreground_service` | 前台服务 | 应用 | `XPOSED` | — | SYSTEM | FOREGROUND_SERVICE | 否 | 2 |
| `trigger.headset` | 耳机插入/拔出 | 设备 | `NORMAL` | — | HEADSET | — | 否 | 3 |
| `trigger.http_request` | HTTP 请求 | 网络 | `NORMAL` | `local_network` | HTTP | — | 否 | 5 |
| `trigger.ime_visibility` | 输入法显示/隐藏 | 系统 | `XPOSED`<br>`NORMAL` | `a11y` | SYSTEM | IME | 否 | 2 |
| `trigger.intent_received` | 收到 Intent | 系统 | `NORMAL` | — | INTENT | — | 否 | 3 |
| `trigger.key_advanced` | 按键（高级） | 按键 | `XPOSED` | — | SYSTEM | KEYS | 否 | 4 |
| `trigger.key_combine` | 组合键 | 按键 | `XPOSED` | — | SYSTEM | KEYS | 否 | 2 |
| `trigger.key_event` | 按键 | 按键 | `XPOSED` | — | SYSTEM | KEYS | 否 | 2 |
| `trigger.keyguard` | 锁屏 / 解锁 | 设备 | `XPOSED` | — | SYSTEM | KEYGUARD | 否 | 1 |
| `trigger.locale_changed` | 区域设置变更 | 系统 | `NORMAL` | — | BROADCAST | — | 否 | 1 |
| `trigger.location_enter` | 进入地点 | 位置 | `NORMAL` | `location` | LOCATION | — | 否 | 2 |
| `trigger.location_exit` | 离开地点 | 位置 | `NORMAL` | `location` | LOCATION | — | 否 | 2 |
| `trigger.location_status` | 定位开关 | 设备 | `NORMAL` | — | BROADCAST | — | 否 | 1 |
| `trigger.logcat` | Logcat 匹配 | 系统 | `ROOT` | — | LOGCAT | — | 否 | 4 |
| `trigger.media` | 媒体播放状态 | 媒体 | `XPOSED` | — | SYSTEM | MEDIA | 否 | 3 |
| `trigger.media_track` | 媒体曲目变化 | 媒体 | `NORMAL` | `notification_listener` | MEDIA | — | 否 | 4 |
| `trigger.menu_action` | 点击界面元素 | 系统 | `NORMAL` | `a11y` | A11Y | — | 否 | 4 |
| `trigger.missed_call` | 未接来电 | 电话 | `NORMAL` | `phone_state` | PHONE | — | 否 | 1 |
| `trigger.mobile_data_status` | 移动数据开关 | 网络 | `NORMAL` | — | BROADCAST | — | 否 | 1 |
| `trigger.next_alarm_changed` | 下一个闹钟变化 | 系统 | `NORMAL` | — | BROADCAST | — | 否 | 2 |
| `trigger.notification` | 收到通知 | 通知 | `NORMAL` | `notification_listener` | NOTIFICATION | — | 否 | 8 |
| `trigger.notification_removed` | 通知已移除 | 通知 | `NORMAL` | `notification_listener` | NOTIFICATION | — | 否 | 6 |
| `trigger.notification_updated` | 通知更新 | 通知 | `NORMAL` | `notification_listener` | NOTIFICATION | — | 否 | 9 |
| `trigger.package_change` | 应用安装/卸载/更新 | 应用 | `NORMAL` | — | BROADCAST | — | 否 | 3 |
| `trigger.power_connected` | 插入充电器 | 设备 | `NORMAL` | — | POWER | — | 否 | 1 |
| `trigger.power_disconnected` | 拔出充电器 | 设备 | `NORMAL` | — | POWER | — | 否 | 1 |
| `trigger.power_save_status` | 省电模式开关 | 设备 | `NORMAL` | — | BROADCAST | — | 否 | 1 |
| `trigger.qs_tile` | 快速设置磁贴 | 系统 | `NORMAL`<br>`XPOSED` | `a11y` | A11Y | QS_TILE | 否 | 4 |
| `trigger.quick_setting` | 快速设置点击 | 系统 | `NORMAL` | — | TILE | — | 否 | 1 |
| `trigger.screen_gesture` | 屏幕手势 | 手势 | `ROOT` | — | ROOT_INPUT | — | 否 | 3 |
| `trigger.screen_node` | 屏幕节点匹配 | 系统 | `NORMAL` | `a11y` | A11Y | — | 否 | 4 |
| `trigger.screen_off` | 熄屏 | 设备 | `NORMAL` | — | SCREEN | — | 否 | 1 |
| `trigger.screen_on` | 亮屏 | 设备 | `NORMAL` | — | SCREEN | — | 否 | 1 |
| `trigger.screen_rotation` | 屏幕旋转 | 设备 | `NORMAL` | — | BROADCAST | — | 否 | 2 |
| `trigger.setting_changed` | 系统设置变更 | 系统 | `NORMAL` | — | BROADCAST | — | 否 | 3 |
| `trigger.shade` | 状态栏拉出 / 收起 | 系统 | `XPOSED` | — | SYSTEM_UI | SHADE | 否 | 1 |
| `trigger.share_received` | 接收到分享 | 应用 | `NORMAL` | — | SHARE | — | 否 | 3 |
| `trigger.shortcut` | 桌面快捷方式 | 应用 | `NORMAL` | `a11y` | A11Y | — | 否 | 3 |
| `trigger.shutdown` | 设备关闭 | 系统 | `NORMAL` | — | BROADCAST | — | 否 | 1 |
| `trigger.sms_received` | 收到短信 | 电话 | `NORMAL` | `sms` | SMS | — | 否 | 2 |
| `trigger.storage_low` | 存储空间不足 | 设备 | `NORMAL` | — | BROADCAST | — | 否 | 1 |
| `trigger.storage_media` | 存储卡挂载/卸载 | 设备 | `NORMAL` | — | BROADCAST | — | 否 | 2 |
| `trigger.system_time_changed` | 系统时间/时区变更 | 系统 | `NORMAL` | — | BROADCAST | — | 否 | 1 |
| `trigger.task_removed` | 任务从最近列表移除 | 应用 | `XPOSED` | — | SYSTEM | TASK | 否 | 2 |
| `trigger.tick` | 周期滴答 | 定时 | `NORMAL` | — | BROADCAST | — | 否 | 1 |
| `trigger.time` | 时间 | 定时 | `NORMAL` | — | TIME | — | 否 | 1 |
| `trigger.time_fixed` | 时段内定时 | 定时 | `NORMAL` | — | TIME | — | 否 | 1 |
| `trigger.time_random` | 时段内随机 | 定时 | `NORMAL` | — | TIME | — | 否 | 1 |
| `trigger.usb_device` | USB 插入/拔出 | 设备 | `NORMAL` | — | BROADCAST | — | 否 | 3 |
| `trigger.user_present` | 解锁 | 设备 | `NORMAL` | — | SCREEN | — | 否 | 1 |
| `trigger.vpn_status` | VPN 连接状态 | 网络 | `NORMAL` | — | BROADCAST | — | 否 | 1 |
| `trigger.wallpaper_changed` | 壁纸已更改 | 系统 | `NORMAL` | — | BROADCAST | — | 否 | 1 |
| `trigger.wifi` | WiFi 连接/断开 | 网络 | `NORMAL` | `location` | WIFI | — | 否 | 2 |
| `trigger.wifi_signal` | WiFi 信号变化 | 网络 | `NORMAL` | — | WIFI | — | 否 | 3 |
| `trigger.wifi_status` | WiFi 开关 | 网络 | `NORMAL` | — | WIFI | — | 否 | 2 |
| `trigger.window_focus` | 窗口焦点 | 应用 | `NORMAL` | `a11y` | A11Y | — | 否 | 3 |

### 条件（48）

| typeId | 名称 | 分类 | 执行层 | 权限 | 触发源 | Hook Family | system_server 白名单 | 输出数 |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| `condition.airplane_mode` | 飞行模式 | 设备 | `NORMAL` | — | — | — | 否 | 0 |
| `condition.always_true` | 恒为真 | 流程控制 | `NORMAL` | — | — | — | 否 | 0 |
| `condition.app_audio_focus` | 应用音频焦点 | 应用 | `XPOSED` | — | — | AUDIO | 否 | 0 |
| `condition.app_has_notification` | 应用存在通知 | 应用 | `NORMAL` | `notification_listener` | — | — | 否 | 0 |
| `condition.app_has_task` | 应用存在最近任务 | 应用 | `ROOT` | — | — | — | 否 | 0 |
| `condition.app_process_state` | 应用进程状态 | 应用 | `NORMAL` | — | — | PROCESS | 否 | 0 |
| `condition.app_window_focus` | 应用窗口焦点 | 应用 | `NORMAL` | `a11y` | — | — | 否 | 0 |
| `condition.available_memory` | 可用内存 | 设备 | `NORMAL` | — | — | — | 否 | 0 |
| `condition.battery_range` | 电量范围 | 设备 | `NORMAL` | — | — | — | 否 | 0 |
| `condition.bluetooth_connected` | 蓝牙连接 | 网络 | `NORMAL` | `bluetooth_connect` | — | — | 否 | 0 |
| `condition.bluetooth_nearby` | 附近存在蓝牙设备 | 网络 | `NORMAL` | `bluetooth_scan` | — | — | 否 | 0 |
| `condition.calendar_day_type` | 日期类型 | 定时 | `NORMAL` | — | — | — | 否 | 0 |
| `condition.call_state` | 通话状态 | 设备 | `NORMAL` | — | — | — | 否 | 0 |
| `condition.charge_type` | 充电方式 | 设备 | `NORMAL` | — | — | — | 否 | 0 |
| `condition.charging` | 充电状态 | 设备 | `NORMAL` | — | — | — | 否 | 0 |
| `condition.current_activity` | 当前页面（Activity） | 应用 | `XPOSED`<br>`ROOT`<br>`NORMAL` | — | — | ACTIVITY | 否 | 0 |
| `condition.dnd_state` | 勿扰状态 | 设备 | `NORMAL` | `dnd` | — | — | 否 | 0 |
| `condition.flashlight_state` | 手电筒状态 | 设备 | `NORMAL` | — | — | — | 否 | 0 |
| `condition.foreground_app` | 前台应用 | 应用 | `XPOSED`<br>`ROOT`<br>`NORMAL` | — | — | FOREGROUND | 否 | 0 |
| `condition.headset_connected` | 耳机连接 | 设备 | `NORMAL` | — | — | — | 否 | 0 |
| `condition.ime_visible` | 输入法可见 | 应用 | `XPOSED`<br>`NORMAL` | `a11y` | — | IME | 否 | 0 |
| `condition.js_expression` | JavaScript 表达式 | 流程控制 | `NORMAL` | — | — | — | 否 | 0 |
| `condition.keyguard_locked` | 锁屏状态 | 设备 | `NORMAL` | — | — | — | 否 | 0 |
| `condition.mobile_data` | 移动数据开关 | 网络 | `NORMAL` | — | — | — | 否 | 0 |
| `condition.network_type` | 网络类型 | 网络 | `NORMAL` | — | — | — | 否 | 0 |
| `condition.notification_panel` | 通知栏展开 | 应用 | `XPOSED` | — | — | SHADE | 否 | 0 |
| `condition.qs_tile_state` | 快捷磁贴状态 | 应用 | `XPOSED` | — | — | QS_TILE | 否 | 0 |
| `condition.ringer_mode` | 铃音模式 | 设备 | `NORMAL` | — | — | — | 否 | 0 |
| `condition.rule_enabled` | 指令开关状态 | 流程控制 | `NORMAL` | — | — | — | 否 | 0 |
| `condition.screen_color_match` | 屏幕取色匹配 | 屏幕 | `ROOT`<br>`NORMAL` | `a11y` | — | — | 否 | 0 |
| `condition.screen_image_exists` | 屏幕存在图像 | 屏幕 | `ROOT`<br>`NORMAL` | `a11y` | — | — | 否 | 0 |
| `condition.screen_node_exists` | 屏幕存在节点 | 屏幕 | `NORMAL` | `a11y` | — | — | 否 | 0 |
| `condition.screen_node_text` | 屏幕节点文本 | 屏幕 | `NORMAL` | `a11y` | — | — | 否 | 0 |
| `condition.screen_on_duration` | 亮屏时长 | 设备 | `NORMAL` | — | — | — | 否 | 0 |
| `condition.screen_orientation` | 屏幕方向 | 设备 | `NORMAL` | — | — | — | 否 | 0 |
| `condition.screen_region_stable` | 屏幕区域静止 | 屏幕 | `ROOT`<br>`NORMAL` | `a11y` | — | — | 否 | 0 |
| `condition.screen_state` | 屏幕状态 | 设备 | `NORMAL` | — | — | — | 否 | 0 |
| `condition.screen_stay_awake` | 屏幕常亮状态 | 设备 | `NORMAL` | — | — | — | 否 | 0 |
| `condition.screen_text_ocr` | 屏幕存在文字(OCR) | 屏幕 | `ROOT`<br>`NORMAL` | `a11y` | — | — | 否 | 0 |
| `condition.sensors_off` | 传感器隐私开关 | 设备 | `ROOT`<br>`NORMAL` | — | — | — | 否 | 0 |
| `condition.service_running` | 服务正在运行 | 应用 | `ROOT`<br>`NORMAL` | — | — | — | 否 | 0 |
| `condition.time_range` | 时间段 | 定时 | `NORMAL` | — | — | — | 否 | 0 |
| `condition.trigger_count` | 周期计数条件 | 流程控制 | `NORMAL` | — | — | — | 否 | 0 |
| `condition.variable` | 变量判断 | 流程控制 | `ROOT`<br>`NORMAL` | — | — | — | 否 | 0 |
| `condition.vpn_connected` | VPN 状态 | 网络 | `NORMAL` | — | — | — | 否 | 0 |
| `condition.weekday` | 星期 | 定时 | `NORMAL` | — | — | — | 否 | 0 |
| `condition.wifi_connected` | WiFi 连接 | 网络 | `NORMAL` | — | — | — | 否 | 0 |
| `condition.wifi_signal` | WiFi 信号等级 | 网络 | `NORMAL` | — | — | — | 否 | 0 |

### 动作（88）

| typeId | 名称 | 分类 | 执行层 | 权限 | 触发源 | Hook Family | system_server 白名单 | 输出数 |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| `action.adjust_volume` | 精细音量控制 | 设备 | `NORMAL` | — | — | — | 否 | 1 |
| `action.airplane_mode` | 飞行模式 | 网络 | `ROOT`<br>`NORMAL` | — | — | — | 否 | 1 |
| `action.app_state` | 应用管控 | 应用 | `ROOT` | — | — | — | 否 | 1 |
| `action.audio_focus` | 音频焦点控制 | 设备 | `NORMAL` | — | — | — | 否 | 1 |
| `action.audio_record` | 录音控制 | 设备 | `NORMAL` | `record_audio` | — | — | 否 | 1 |
| `action.auto_brightness` | 自动亮度 | 设备 | `ROOT`<br>`NORMAL` | `write_settings` | — | — | 否 | 1 |
| `action.auto_rotate` | 自动旋转 | 设备 | `ROOT`<br>`NORMAL` | `write_settings` | — | — | 否 | 1 |
| `action.biometric_verify` | 生物识别验证 | 设备 | `NORMAL` | — | — | — | 否 | 1 |
| `action.bluetooth_switch` | 开关蓝牙 | 网络 | `ROOT`<br>`NORMAL` | `bluetooth_connect` | — | — | 否 | 1 |
| `action.click_node` | 点击屏幕节点 | 屏幕 | `NORMAL` | `a11y` | — | — | 否 | 1 |
| `action.click_notification` | 点击通知或按钮 | 通知 | `NORMAL` | `notification_listener` | — | — | 否 | 1 |
| `action.click_ocr_text` | 识别文字并点击 | 屏幕 | `ROOT`<br>`NORMAL` | `a11y` | — | — | 否 | 3 |
| `action.close_floating_tool` | 关闭悬浮工具 | 通知 | `NORMAL` | — | — | — | 否 | 1 |
| `action.copy_clipboard` | 复制到剪贴板 | 文本 | `NORMAL` | — | — | — | 否 | 1 |
| `action.dark_mode` | 深色模式 | 设备 | `ROOT` | — | — | — | 否 | 1 |
| `action.delay` | 延时等待 | 流程控制 | `NORMAL` | — | — | — | 是 | 1 |
| `action.display_image` | 悬浮预览图片 | 通知 | `NORMAL` | `overlay` | — | — | 否 | 1 |
| `action.dnd_switch` | 开关勿扰 | 设备 | `ROOT`<br>`NORMAL` | `dnd` | — | — | 否 | 1 |
| `action.download_file` | 下载文件 | 网络 | `NORMAL` | `local_network` | — | — | 否 | 2 |
| `action.expand_panel` | 通知栏与快捷面板 | 通知 | `ROOT`<br>`NORMAL` | `a11y` | — | — | 否 | 1 |
| `action.find_color` | 查找屏幕颜色 | 屏幕 | `ROOT`<br>`NORMAL` | `a11y` | — | — | 否 | 3 |
| `action.find_image` | 查找屏幕图像 | 屏幕 | `ROOT`<br>`NORMAL` | `a11y` | — | — | 否 | 4 |
| `action.flashlight` | 手电筒 | 设备 | `NORMAL` | — | — | — | 否 | 1 |
| `action.force_stop` | 强制停止应用 | 应用 | `ROOT` | — | — | — | 否 | 1 |
| `action.get_app_info` | 获取应用信息 | 应用 | `NORMAL` | — | — | — | 否 | 4 |
| `action.get_location` | 获取当前位置 | 设备 | `NORMAL` | `location` | — | — | 否 | 3 |
| `action.get_screen_on_time` | 获取亮屏时长 | 设备 | `NORMAL` | — | — | — | 否 | 1 |
| `action.global_action` | 系统导航 | 设备 | `ROOT`<br>`NORMAL` | `a11y` | — | — | 是 | 1 |
| `action.hotspot_switch` | 个人热点 | 网络 | `ROOT`<br>`NORMAL` | — | — | — | 否 | 1 |
| `action.http_request` | HTTP 请求 | 网络 | `NORMAL` | `local_network` | — | — | 否 | 2 |
| `action.inject_key` | 模拟按键 | 屏幕 | `ROOT` | — | — | — | 否 | 1 |
| `action.input_text` | 输入文本 | 文本 | `ROOT`<br>`NORMAL` | `a11y` | — | — | 否 | 1 |
| `action.java_code` | 执行 Java 代码 | 脚本 | `NORMAL` | — | — | — | 否 | 1 |
| `action.launch_app` | 启动应用 | 应用 | `ROOT`<br>`NORMAL` | — | — | — | 是 | 1 |
| `action.location_switch` | 定位开关 | 设备 | `ROOT`<br>`NORMAL` | — | — | — | 否 | 1 |
| `action.map_navigate` | 地图导航 | 应用 | `NORMAL` | — | — | — | 否 | 1 |
| `action.master_sync` | 自动同步 | 设备 | `ROOT`<br>`NORMAL` | — | — | — | 否 | 1 |
| `action.media_control` | 媒体控制 | 设备 | `NORMAL` | — | — | — | 否 | 1 |
| `action.mobile_data` | 移动数据 | 网络 | `ROOT`<br>`NORMAL` | — | — | — | 否 | 1 |
| `action.nfc_switch` | NFC 开关 | 网络 | `ROOT`<br>`NORMAL` | — | — | — | 否 | 1 |
| `action.ocr_screen` | 屏幕文字识别 | 屏幕 | `ROOT`<br>`NORMAL` | `a11y` | — | — | 否 | 5 |
| `action.open_clipboard_history` | 全局剪贴板 | 文本 | `NORMAL` | `overlay` | — | — | 否 | 1 |
| `action.open_url` | 打开网页 | 网络 | `NORMAL` | — | — | — | 是 | 1 |
| `action.play_ringtone` | 播放提示音 | 设备 | `NORMAL` | — | — | — | 否 | 1 |
| `action.post_notification` | 发送通知 | 通知 | `NORMAL` | `notify` | — | — | 否 | 1 |
| `action.qr_code` | 二维码生成与解析 | 文本 | `ROOT`<br>`NORMAL` | — | — | — | 否 | 6 |
| `action.quick_panel` | 打开快捷面板 | 通知 | `NORMAL` | `overlay` | — | — | 否 | 1 |
| `action.read_clipboard` | 读取剪贴板 | 文本 | `NORMAL` | — | — | — | 否 | 1 |
| `action.read_node_text` | 读取节点文本 | 屏幕 | `NORMAL` | `a11y` | — | — | 否 | 2 |
| `action.regex_match` | 正则匹配 | 文本 | `NORMAL` | — | — | — | 否 | 3 |
| `action.regex_replace` | 正则替换 | 文本 | `NORMAL` | — | — | — | 否 | 1 |
| `action.remove_notification` | 移除通知 | 通知 | `NORMAL` | `notification_listener` | — | — | 否 | 1 |
| `action.ringer_mode` | 响铃模式 | 设备 | `NORMAL` | — | — | — | 否 | 1 |
| `action.root_shell` | 执行 Shell(Root) | 脚本 | `ROOT` | — | — | — | 否 | 3 |
| `action.screen_flash` | 屏幕闪光提醒 | 通知 | `NORMAL` | `overlay` | — | — | 否 | 1 |
| `action.screen_power` | 屏幕电源 | 设备 | `ROOT`<br>`NORMAL` | `a11y` | — | — | 否 | 1 |
| `action.screen_rotation` | 固定屏幕方向 | 设备 | `ROOT`<br>`NORMAL` | `write_settings` | — | — | 否 | 1 |
| `action.screen_timeout` | 屏幕超时 | 设备 | `ROOT`<br>`NORMAL` | `write_settings` | — | — | 否 | 1 |
| `action.script` | 执行 JavaScript | 脚本 | `NORMAL` | — | — | — | 否 | 1 |
| `action.scroll_page` | 页面滚动 | 屏幕 | `NORMAL` | `a11y` | — | — | 否 | 1 |
| `action.send_sms` | 发送短信 | 通知 | `NORMAL` | `send_sms` | — | — | 否 | 1 |
| `action.sensors_off` | 停用传感器 | 设备 | `ROOT` | — | — | — | 否 | 1 |
| `action.service_control` | 启停应用服务 | 应用 | `ROOT` | — | — | — | 否 | 1 |
| `action.set_brightness` | 调节亮度 | 设备 | `ROOT`<br>`NORMAL` | `write_settings` | — | — | 否 | 1 |
| `action.set_rule_enabled` | 开关自动指令 | 流程控制 | `NORMAL` | — | — | — | 否 | 1 |
| `action.set_volume` | 调节音量 | 设备 | `NORMAL` | — | — | — | 是 | 1 |
| `action.set_wallpaper` | 设置壁纸 | 设备 | `NORMAL` | — | — | — | 否 | 1 |
| `action.share_content` | 系统分享 | 文本 | `NORMAL` | — | — | — | 否 | 1 |
| `action.show_danmu` | 悬浮弹幕提示 | 通知 | `NORMAL` | `overlay` | — | — | 否 | 1 |
| `action.show_dialog` | 交互对话框 | 通知 | `NORMAL` | `overlay` | — | — | 否 | 3 |
| `action.show_floating_tool` | 显示悬浮工具 | 通知 | `NORMAL` | `overlay` | — | — | 否 | 1 |
| `action.sim_network` | SIM 与网络模式 | 网络 | `ROOT` | — | — | — | 否 | 1 |
| `action.speak` | 文字朗读 | 设备 | `NORMAL` | — | — | — | 否 | 1 |
| `action.speech_to_text` | 离线语音转文字 | 设备 | `NORMAL` | `record_audio` | — | — | 否 | 1 |
| `action.start_activity` | 启动页面与 Intent | 应用 | `ROOT`<br>`NORMAL` | — | — | — | 否 | 1 |
| `action.stay_awake` | 保持屏幕常亮 | 设备 | `ROOT`<br>`NORMAL` | — | — | — | 否 | 1 |
| `action.stop_all_runs` | 停止所有指令 | 流程控制 | `NORMAL` | — | — | — | 否 | 1 |
| `action.swipe` | 滑动屏幕 | 屏幕 | `ROOT`<br>`NORMAL` | `a11y` | — | — | 否 | 1 |
| `action.switch_last_app` | 切换上一个应用 | 应用 | `ROOT`<br>`NORMAL` | `a11y` | — | — | 否 | 1 |
| `action.take_screenshot` | 截屏并保存 | 屏幕 | `ROOT`<br>`NORMAL` | `a11y` | — | — | 否 | 1 |
| `action.tap` | 点击坐标 | 屏幕 | `ROOT`<br>`NORMAL` | `a11y` | — | — | 否 | 1 |
| `action.text_edit_action` | 文本编辑操作 | 屏幕 | `NORMAL` | `a11y` | — | — | 否 | 1 |
| `action.text_process` | 文本处理 | 文本 | `NORMAL` | — | — | — | 否 | 1 |
| `action.toast` | Toast 提示 | 通知 | `NORMAL` | — | — | — | 否 | 1 |
| `action.vibrate` | 振动 | 设备 | `NORMAL` | — | — | — | 是 | 1 |
| `action.wait_ui_idle` | 等待界面稳定 | 屏幕 | `NORMAL` | `a11y` | — | — | 否 | 1 |
| `action.wifi_connect` | 连接或断开 WiFi | 网络 | `ROOT` | — | — | — | 否 | 1 |
| `action.wifi_switch` | 开关 WiFi | 网络 | `ROOT`<br>`NORMAL` | — | — | — | 否 | 1 |

### 流程块（11）

| typeId | 名称 | 分类 | 执行层 | 权限 | 触发源 | Hook Family | system_server 白名单 | 输出数 |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| `action.delete_var` | 删除变量 | 流程控制 | `NORMAL` | — | — | — | 否 | 1 |
| `action.noop` | 空动作与备注 | 流程控制 | `NORMAL` | — | — | — | 否 | 1 |
| `action.run_rule` | 执行另一条指令 | 流程控制 | `NORMAL` | — | — | — | 否 | 2 |
| `action.set_var` | 设置变量 | 流程控制 | `NORMAL` | — | — | — | 否 | 1 |
| `block.break` | 跳出循环 | 流程控制 | `NORMAL` | — | — | — | 否 | 1 |
| `block.foreach` | 遍历列表 | 流程控制 | `NORMAL` | — | — | — | 否 | 2 |
| `block.if` | 如果 | 流程控制 | `NORMAL` | — | — | — | 否 | 1 |
| `block.loop` | 循环 | 流程控制 | `NORMAL` | — | — | — | 否 | 1 |
| `block.stop` | 停止任务 | 流程控制 | `NORMAL` | — | — | — | 否 | 1 |
| `block.switch` | 多分支匹配 | 流程控制 | `NORMAL` | — | — | — | 否 | 1 |
| `block.wait_until` | 等待直到 | 流程控制 | `NORMAL` | — | — | — | 否 | 1 |

## 5. LSPosed 与 SystemUI Hook 清单

共 41 个 Hook（`com.android.systemui` 5 / `system_server` 36）；`intent` 区分只读观察与可拦截写入。

| 进程 | Family | Label | 目标类 # 方法 | 意图 | 拦截白名单 |
| --- | --- | --- | --- | --- | --- |
| `com.android.systemui` | KEYGUARD | `systemui.keyguard.notify` | `com.android.systemui.statusbar.policy.KeyguardStateControllerImpl#notifyKeyguardState` | 只读观察 | 否 |
| `com.android.systemui` | QS_TILE | `systemui.qs.click` | `com.android.systemui.qs.tileimpl.QSTileImpl#click` | 只读观察 | 否 |
| `com.android.systemui` | SHADE | `systemui.shade.fully-changed` | `com.android.systemui.statusbar.StatusBarStateControllerImpl#onShadeExpansionFullyChanged` | 只读观察 | 否 |
| `com.android.systemui` | SHADE | `systemui.shade.manager` | `com.android.systemui.shade.ShadeExpansionStateManager#onShadeExpansionFullyChanged` | 只读观察 | 否 |
| `com.android.systemui` | SHADE | `systemui.shade.or-qs-expanded` | `com.android.systemui.statusbar.StatusBarStateControllerImpl#onShadeOrQsExpanded` | 只读观察 | 否 |
| `system_server` | FOREGROUND | `activityRecord.setState` | `com.android.server.wm.ActivityRecord#setState` | 只读观察 | 否 |
| `system_server` | FOREGROUND | `atms.setLastResumedActivityUncheckLocked` | `com.android.server.wm.ActivityTaskManagerService#setLastResumedActivityUncheckLocked` | 只读观察 | 否 |
| `system_server` | FOREGROUND | `atms.setResumedActivityUncheckLocked` | `com.android.server.wm.ActivityTaskManagerService#setResumedActivityUncheckLocked` | 只读观察 | 否 |
| `system_server` | FOREGROUND | `task.setResumedActivity` | `com.android.server.wm.Task#setResumedActivity` | 只读观察 | 否 |
| `system_server` | FOREGROUND | `taskFragment.setResumedActivity` | `com.android.server.wm.TaskFragment#setResumedActivity` | 只读观察 | 否 |
| `system_server` | PROCESS | `ams.cleanUpApplicationRecordLocked` | `com.android.server.am.ActivityManagerService#cleanUpApplicationRecordLocked` | 只读观察 | 否 |
| `system_server` | PROCESS | `ams.handleAppDiedLocked` | `com.android.server.am.ActivityManagerService#handleAppDiedLocked` | 只读观察 | 否 |
| `system_server` | PROCESS | `ams.startProcessLocked` | `com.android.server.am.ActivityManagerService#startProcessLocked` | 只读观察 | 否 |
| `system_server` | PROCESS | `processList.startProcessLocked` | `com.android.server.am.ProcessList#startProcessLocked` | 只读观察 | 否 |
| `system_server` | CRASH | `ams.handleApplicationCrashInner` | `com.android.server.am.ActivityManagerService#handleApplicationCrashInner` | 只读观察 | 否 |
| `system_server` | CRASH | `anrHelper.appNotResponding` | `com.android.server.am.AnrHelper#appNotResponding` | 只读观察 | 否 |
| `system_server` | KEYGUARD | `keyguard.setKeyguardShown` | `com.android.server.wm.KeyguardController#setKeyguardShown` | 只读观察 | 否 |
| `system_server` | MEDIA | `media.onSessionDied` | `com.android.server.media.MediaSessionService#onSessionDied` | 只读观察 | 否 |
| `system_server` | MEDIA | `media.onSessionPlaybackStateChanged` | `com.android.server.media.MediaSessionService#onSessionPlaybackStateChanged` | 只读观察 | 否 |
| `system_server` | FOREGROUND_SERVICE | `services.setServiceForegroundInnerLocked` | `com.android.server.am.ActiveServices#setServiceForegroundInnerLocked` | 只读观察 | 否 |
| `system_server` | CLIPBOARD | `clipboard.setPrimaryClip` | `com.android.server.clipboard.ClipboardService$ClipboardImpl#setPrimaryClip` | 只读观察 | 否 |
| `system_server` | KEYS | `ims.interceptKeyBeforeDispatching` | `com.android.server.input.InputManagerService#interceptKeyBeforeDispatching` | 只读观察 | 否 |
| `system_server` | KEYS | `pwm.interceptKeyBeforeQueueing` | `com.android.server.policy.PhoneWindowManager#interceptKeyBeforeQueueing` | 拦截 | 是 |
| `system_server` | TASK | `ats.onRecentTaskRemoved` | `com.android.server.wm.ActivityTaskSupervisor#onRecentTaskRemoved` | 只读观察 | 否 |
| `system_server` | AUDIO | `mediaFocusControl.abandonAudioFocus` | `com.android.server.audio.MediaFocusControl#abandonAudioFocus` | 只读观察 | 否 |
| `system_server` | AUDIO | `mediaFocusControl.requestAudioFocus` | `com.android.server.audio.MediaFocusControl#requestAudioFocus` | 只读观察 | 否 |
| `system_server` | IME | `imms.hideCurrentInputLocked` | `com.android.server.inputmethod.InputMethodManagerService#hideCurrentInputLocked` | 只读观察 | 否 |
| `system_server` | IME | `imms.hideSoftInput` | `com.android.server.inputmethod.InputMethodManagerService#hideSoftInput` | 只读观察 | 否 |
| `system_server` | IME | `imms.setInputShown` | `com.android.server.inputmethod.InputMethodManagerService#setInputShown` | 只读观察 | 否 |
| `system_server` | IME | `imms.showCurrentInputLocked` | `com.android.server.inputmethod.InputMethodManagerService#showCurrentInputLocked` | 只读观察 | 否 |
| `system_server` | IME | `imms.showSoftInput` | `com.android.server.inputmethod.InputMethodManagerService#showSoftInput` | 只读观察 | 否 |
| `system_server` | IME | `imms.updateSystemUiLocked` | `com.android.server.inputmethod.InputMethodManagerService#updateSystemUiLocked` | 只读观察 | 否 |
| `system_server` | IME | `legacyImms.hideSoftInput` | `com.android.server.InputMethodManagerService#hideSoftInput` | 只读观察 | 否 |
| `system_server` | IME | `legacyImms.showSoftInput` | `com.android.server.InputMethodManagerService#showSoftInput` | 只读观察 | 否 |
| `system_server` | BACK_NAV | `backNav.doneLambda` | `com.android.server.wm.BackNavigationController#lambda$startBackNavigation$1` | 只读观察 | 否 |
| `system_server` | BACK_NAV | `backNav.onBackNavigationDone` | `com.android.server.wm.BackNavigationController#onBackNavigationDone` | 只读观察 | 否 |
| `system_server` | BACK_NAV | `backNav.startBackNavigation` | `com.android.server.wm.BackNavigationController#startBackNavigation` | 只读观察 | 否 |
| `system_server` | SHORTCUT | `launcherApps.startShortcut` | `com.android.server.pm.LauncherAppsService$LauncherAppsImpl#startShortcut` | 只读观察 | 否 |
| `system_server` | SHORTCUT | `shortcutService.startShortcut` | `com.android.server.pm.ShortcutService#startShortcut` | 只读观察 | 否 |
| `system_server` | GESTURE | `inputFilter.sendInputEvent` | `android.view.InputFilter#sendInputEvent` | 拦截 | 是 |
| `system_server` | GESTURE | `inputManager.start` | `com.android.server.input.InputManagerService#start` | 只读观察 | 否 |

## 6. 权限目录与组件反向关联表

| 权限 key | 名称 | 必需 | 引用组件 typeId |
| --- | --- | --- | --- |
| `notify` | 通知 | 是 | `action.post_notification` |
| `write_settings` | 修改系统设置 | 否 | `action.auto_brightness`<br>`action.auto_rotate`<br>`action.screen_rotation`<br>`action.screen_timeout`<br>`action.set_brightness` |
| `dnd` | 勿扰权限 | 否 | `condition.dnd_state`<br>`action.dnd_switch` |
| `bluetooth_connect` | 蓝牙连接 | 否 | `trigger.bluetooth`<br>`trigger.bluetooth_status`<br>`condition.bluetooth_connected`<br>`action.bluetooth_switch` |
| `bluetooth_scan` | 蓝牙扫描 | 否 | `condition.bluetooth_nearby` |
| `local_network` | 本地网络 | 否 | `trigger.http_request`<br>`action.download_file`<br>`action.http_request` |
| `battery` | 忽略电池优化 | 是 | — |
| `a11y` | 无障碍服务 | 是 | `trigger.browser_url`<br>`trigger.ime_visibility`<br>`trigger.menu_action`<br>`trigger.qs_tile`<br>`trigger.screen_node`<br>`trigger.shortcut`<br>`trigger.window_focus`<br>`condition.app_window_focus`<br>`condition.ime_visible`<br>`condition.screen_color_match`<br>`condition.screen_image_exists`<br>`condition.screen_node_exists`<br>`condition.screen_node_text`<br>`condition.screen_region_stable`<br>`condition.screen_text_ocr`<br>`action.click_node`<br>`action.click_ocr_text`<br>`action.expand_panel`<br>`action.find_color`<br>`action.find_image`<br>`action.global_action`<br>`action.input_text`<br>`action.ocr_screen`<br>`action.read_node_text`<br>`action.screen_power`<br>`action.scroll_page`<br>`action.swipe`<br>`action.switch_last_app`<br>`action.take_screenshot`<br>`action.tap`<br>`action.text_edit_action`<br>`action.wait_ui_idle` |
| `notification_listener` | 通知使用权 | 否 | `trigger.media_track`<br>`trigger.notification`<br>`trigger.notification_removed`<br>`trigger.notification_updated`<br>`condition.app_has_notification`<br>`action.click_notification`<br>`action.remove_notification` |
| `phone_state` | 电话状态 | 否 | `trigger.call_state`<br>`trigger.missed_call` |
| `sms` | 接收短信 | 否 | `trigger.sms_received` |
| `calendar` | 读取日历 | 否 | `trigger.calendar_changed` |
| `foreground_app` | 前台应用 | 是 | `trigger.app_foreground`<br>`trigger.app_foreground_any` |
| `overlay` | 悬浮窗 | 否 | `action.display_image`<br>`action.open_clipboard_history`<br>`action.quick_panel`<br>`action.screen_flash`<br>`action.show_danmu`<br>`action.show_dialog`<br>`action.show_floating_tool` |
| `usage` | 使用情况访问 | 否 | — |
| `alarm` | 精确闹钟 | 否 | — |
| `location` | 位置信息 | 否 | `trigger.location_enter`<br>`trigger.location_exit`<br>`trigger.wifi`<br>`action.get_location` |
| `record_audio` | 麦克风录音 | 否 | `action.audio_record`<br>`action.speech_to_text` |
| `send_sms` | 发送短信 | 否 | `action.send_sms` |

## 7. 设置子页路由映射表与主题 UX 分册索引

### 7.1 设置子页路由

| ID | 常量名 | 顶栏标题 | 父页面 | 层级 | 进程重建可恢复 |
| --- | --- | --- | --- | --- | --- |
| 0 | `Main` | 设置 | —（根页） | 0 | 否 |
| 1 | `KeepAlive` | 运行环境 | 0（Main） | 1 | 是 |
| 2 | `Root` | Root 与 LSPosed | 18（Runtime） | 2 | 是 |
| 3 | `LSPosed` | Root 与 LSPosed | 18（Runtime） | 2 | 是 |
| 4 | `Permissions` | 权限管理 | 18（Runtime） | 2 | 是 |
| 5 | `Appearance` | 主题 | 0（Main） | 1 | 是 |
| 6 | `Layers` | 运行环境 | 0（Main） | 1 | 是 |
| 7 | `Backup` | 备份与恢复 | 0（Main） | 1 | 是 |
| 8 | `Variables` | 变量 | 0（Main） | 1 | 是 |
| 9 | `A11yManager` | 无障碍管理 | 0（Main） | 1 | 是 |
| 10 | `Logs` | 日志记录 | 0（Main） | 1 | 是 |
| 11 | `Clipboard` | 全局剪贴板 | 0（Main） | 1 | 是 |
| 12 | `UiStyle` | 界面风格 | 0（Main） | 1 | 是 |
| 13 | `Licenses` | 开源组件 | 0（Main） | 1 | 是 |
| 14 | `LicenseTabler` | Tabler 许可证 | 13（Licenses） | 2 | 是 |
| 15 | `LicenseLucide` | Lucide 许可证 | 13（Licenses） | 2 | 是 |
| 16 | `Gesture` | 边缘手势 | 0（Main） | 1 | 是 |
| 17 | `QuickTiles` | 快捷磁贴 | 0（Main） | 1 | 是 |
| 18 | `Runtime` | 运行环境 | 0（Main） | 1 | 是 |
| 19 | `Privileged` | Root 与 LSPosed | 18（Runtime） | 2 | 是 |
| 20 | `LogTrace` | 执行追踪 | 10（Logs） | 2 | 否 |
| 21 | `LogChannel` | 分类日志 | 10（Logs） | 2 | 否 |
| 22 | `LogTraceDetail` | 链路详情 | 20（LogTrace） | 3 | 否 |
| 23 | `QuickPanels` | 快捷面板 | 0（Main） | 1 | 是 |
| 24 | `QuickPanelEditor` | 编辑快捷面板 | 23（QuickPanels） | 2 | 否 |
| 25 | `QuickTileEditor` | 编辑快捷磁贴 | 17（QuickTiles） | 2 | 否 |
| 26 | `DeviceCompat` | 设备兼容体检 | 18（Runtime） | 2 | 是 |
| 27 | `Extensions` | 扩展能力 | 18（Runtime） | 2 | 是 |

### 7.2 主题 UX 分册

| 主题 ID | 名称 | 规范文档 |
| --- | --- | --- |
| `GLASS` | 液态玻璃 | `docs/themes/liquid-glass.md` |
| `MIUIX` | Miuix | `docs/themes/miuix.md` |
| `COUI` | COUI | `docs/themes/coui.md` |

---

_本文件无时间戳，输出仅取决于 `.github/architecture-manifest.json`；修改源码后请重新同步，不要手改。_

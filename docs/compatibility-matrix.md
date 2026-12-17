# 多设备、多 Android 版本与多 OS 兼容性矩阵

本文件是 Flowglass 在 **Android 8.0（API 26）→ Android 17（API 37）**、主流 OEM ROM、窄屏/大字号/横屏/分屏/折叠屏/平板上的能力边界、降级策略与验收基线。涉及 `backdrop/` 的玻璃材质只在外层通过 `GraphicsCapability` / `glassFill` / `glassFallbackRim` 降级，**不得修改 `backdrop/` 源码**。

## 1. Android 版本能力与降级表

| 能力 | API 26–27（Android 8.0–8.1） | API 28–29（Android 9–10） | API 30–32（Android 11–12L） | API 33–36（Android 13–16） | API 37+（Android 17） |
| --- | --- | --- | --- | --- | --- |
| 全屏覆盖窗刘海模式 | 不写入 cutout mode | `LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES`（`DisplayWindowCompat`） | `ALWAYS` + `setFitInsetsTypes(0)`（仅 `DisplayWindowCompat` 允许出现 `ALWAYS`） | 同左 | 同左 |
| 玻璃渲染档位 | `OPAQUE_FALLBACK`：高不透明填充 + 1dp 描边 | `OPAQUE_FALLBACK` | API 31–32 `BLUR_ONLY`（仅模糊，无 AGSL 折射）；API 33+ `FULL_AGSL` | `FULL_AGSL` | `FULL_AGSL` |
| 低内存 / 省电 / 用户「降低透明与折射」 | 强制 `OPAQUE_FALLBACK`，玻璃高光关闭 | 同左 | 同左 | 同左 | 同左 |
| 系统主题强制深色 | `values/themes.xml` 基线，深色走 `values-night/` | `values-v29/themes.xml` 显式 `forceDarkAllowed=false`，阻断 OEM 二次反色 | `values-v30/themes.xml` `always` 边到边 | 同左 | 同左 |
| 启动深色零闪白 | `values-night/themes.xml` 深色 `bg` + `windowLightStatusBar=false` | 同左 | 同左 | 同左 | 同左 |
| 运行时权限 | 常规权限 | 常规权限 | 精确闹钟（`SCHEDULE_EXACT_ALARM`，API 31+） | 通知权限（`POST_NOTIFICATIONS`）、受限设置（API 33+）、快捷磁贴添加（API 33+） | 新增 `ACCESS_LOCAL_NETWORK`（出站访问私网 / `.local` 需授权） |
| 广播注册 | 动态 `registerReceiver` 可无 flag | 同左但统一包裹 API 33+ 分支 / `ContextCompat` | `RECEIVER_EXPORTED` / `RECEIVER_NOT_EXPORTED` 分支按 SDK 33 生效 | API 33+ 必须显式导出标志或使用 `ContextCompat.registerReceiver` | 同左 |
| 前台服务 / 保活 | 传统后台服务 | 同左 | API 31+ `ForegroundServiceStartNotAllowedException` 需捕获并记录诊断 | API 34+ 前台类型（`SPECIAL_USE` / `LOCATION` 升级） | 同左 |
| 网络与位置 | `WifiManager.connectionInfo` 回退 | 同左 | API 31+ 优先 `NetworkCapabilities.transportInfo as? WifiInfo`；`Geocoder` API 33+ 异步 `GeocodeListener` + 4s 超时 | 同左 | 出站私网失败提示本地网络权限授权 |

## 2. OEM ROM 兼容差异与兜底

| ROM 家族 | 识别来源（公开字段/包名） | 重点兼容项 | Flowglass 兜底 |
| --- | --- | --- | --- |
| 小米 HyperOS / MIUI | `Build.MANUFACTURER` / `BRAND`、`miui.intent.action.APP_PERM_EDITOR` | 后台弹出界面、自启动白名单、强制深色 | `KeepAlive` 提供后台弹出设置入口；`forceDarkAllowed=false`；缺失入口安全回退应用详情页 |
| ColorOS / 一加 / realme | `MANUFACTURER`/`BRAND`、`com.oplus.battery` / `com.oplus.safecenter` | 自启动、后台弹窗、增强保活（ECM） | 覆盖 `oplus` 电池/安全中心入口；不可解析时回退系统应用详情 |
| OriginOS / vivo / iQOO | `vivo` / `iqoo`、`com.vivo.permissionmanager` 等 | 后台弹出、自启动 | 提供可打开则打开、否则详情页的保活入口 |
| 华为 HarmonyOS | `huawei` | 启动管理、后台限制 | 仅使用公开设置入口，不依赖闭源内部接口 |
| 荣耀 MagicOS | `honor` / `hihonor`、`com.hihonor.systemmanager` | 启动管理与后台弹窗 | 同左 |
| 三星 One UI | `samsung`、`com.samsung.android.sm_cn` | 电池优化、后台限制 | 同左 |
| 联想 ZUI | `lenovo` / `zuk` / `motorola`、`com.zui.safecenter` | 自启动与后台限制 | 同左 |
| 魅族 Flyme | `meizu` | 后台限制 | 同左 |
| AOSP / Pixel | 其余 | 原生权限与电池优化 | 显示「系统权限管理」/原生路径 |

> ROM 识别只读 `Build` 公开字段与系统管家包名，不包含任何闭源第三方应用的逆向资料。`DeviceCompatProfile` 与「运行环境 → 设备与系统兼容」展示真实的系统版本、ROM、图形档位、低内存/省电、受限设置、本地网络权限（API 37+）、精确闹钟与快捷磁贴能力，不输出 `unknown`/`—`。

## 3. UI/UX 多形态一致性规则

- **窄屏 / 小机（如 `w320dp`）**：顶栏、底栏与悬浮 Dock 使用 `heightIn(min = ...)` 包裹内容，不固定裁切文字；4 个 Dock 项完整可见且不重叠。
- **大字号 / 无障碍缩放（`fontScale = 1.5–2.0`）**：`DetailTopBar`、`TopBarTextButton`、`FloatingNavigationBar`、`LiquidBottomTabs` 必须随文字内容增长或保持 ≥ 44dp 触控目标，无零高、无文字越界；Miuix 顶栏 `fontScale > 1.15` 使用自适应高度并按实测 `onSizeChanged` 驱动滚动位移。
- **横屏 / 分屏 / 自由小窗**：所有页面读取 `rememberWindowContainerHeightDp()`（优先 `LocalWindowInfo.containerSize`，回退 `LocalConfiguration`）而非整屏 `screenHeightDp`；`EditorGlassPanel` 高度 ≤ 容器高度 × 0.78 且不越出视口。
- **挖孔 / 曲面屏**：横向安全区统一使用 `displayCutoutHorizontalPadding()`（`WindowInsets.displayCutout.only(Horizontal)`），竖屏为 0dp、横屏/侧挖孔避让；覆盖窗使用 `DisplayWindowCompat.applyFullScreenCutoutMode`。
- **平板 / 折叠屏展开态**：保留 `widthIn(max = 680.dp).fillMaxWidth()` 的居中内容列与居中悬浮 Dock，不引入额外分栏或破坏既有密度契约。

## 4. 分层实屏验收矩阵

每次交付 APK 时严格区分 **编译 / 单测 / 实屏** 三项证据；未执行的实屏项目如实标注。

| 层级 | 设备/环境 | 必测主题与模式 | 核验项 |
| --- | --- | --- | --- |
| Tier 1 | Android 14–16 主力真机（HyperOS / ColorOS / AOSP） | Miuix 浅/深 + Glass 浅/深 | 深色冷启动零白闪；开启 OEM 强制深色后对比度与玻璃不被反色；根页顶栏滚动收起/回弹/隐藏点击穿透；悬浮 Dock 居中不挡底项；三键与手势导航无遮挡 |
| Tier 1 | Android 9/10/11（API 28–30）真机或模拟器 | Glass 浅/深 + Miuix 浅/深 | `EdgeHintOverlay`、`FloatingTool`、`QuickPanel`、`ScreenPickerOverlay` 触发不崩溃（无 API 30 `ALWAYS` 越界）；`LiquidBottomTabs` 自动高不透明 + 1dp 描边，无滚动文字穿透 |
| Tier 1 | 窄屏 320dp + 大字号 1.5x/2.0x + 横屏/分屏 + 平板/折叠屏 840dp | Miuix 默认 + Glass | 顶栏主副标题无上下截断；横屏挖孔侧内容/返回键不被遮挡；分屏/小窗弹层不溢出；旋转/折叠切换后 Tab/设置位置保持 |
| Tier 2 | HyperOS / ColorOS（一加）/ ZUI 专项 | Miuix 默认 | 后台弹窗/自启动入口可打开；录点/录滑动后立即回放点击位置与十字星重合无 Y 偏移；「设备与系统兼容」值准确无 `unknown`/`—`；`logcat -s FlowGlass*` 中 Hook 降级与 FGS 启动日志清晰 |

## 5. 自动化回归入口

- `MultiSdkCompatibilityTest`：API 26/30/32/33/34/35 下的 cutout 模式、玻璃降级、`OverlayHost` 双主题宿主、权限目录/FGS 类型状态与本地网络主机分类。
- `MultiDeviceUiConsistencyTest`：大字号 2.0x（Miuix/Glass）文本条增长、横屏/分屏 `EditorGlassPanel` 视口约束。
- `NarrowDeviceNavigationTest`：320dp 窄屏 4 个 Dock 项边界/不重叠/设置页导航（双主题）。
- `TabletFoldableLayoutTest`：840dp 平板/折叠屏 680dp 居中内容列与居中悬浮 Dock。
- `UiDesignSpecTest`：`values-v29` 禁用强制深色、`values-night` 深色状态栏、全源码 `ALWAYS` 常量约束、`OverlayHost` 导航宿主、`LiquidBottomTabs` 玻璃降级填充与动态广播导出标志静态守卫。
- `UiDesignSpecTest` 全主题 WCAG 对比度断言覆盖 `LightPalette` / `DarkPalette` / `MiuixLightPalette` / `MiuixDarkPalette`。

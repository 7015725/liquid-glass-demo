# Flowglass（流光自动化）

面向 Android 的模块化自动化应用（包名 `com.flowglass.demo`，最低支持 Android 8.0 / API 26）。基于 Kotlin + Jetpack Compose 构建，采用**多主题 UI 架构（当前内置默认 Miuix / 液态玻璃，支持扩展）**，按普通 API、无障碍、Root 与 LSPosed 分层提供自动化能力。

---

## 核心特性

### 1. 多主题 UI 风格（即时切换并持久化）
在 **设置 → 外观 → 界面风格** 中切换（主题规范与扩展指南见 [`docs/themes/README.md`](docs/themes/README.md)）：
- **Miuix（默认）**：基于 `miuix-ui` / `miuix-preference`（`0.9.5-rc05`），扁平通栏、居中悬浮 Dock、滚动收起紧凑顶栏与原生控件，不依赖渲染特效；设置页全系采用纯平通栏列表（无白色卡片框）。
- **液态玻璃（Liquid Glass）**：结合 Material 3 Expressive 有机形状与折射 / 模糊 / 静态颗粒特效。Android 13+ 支持完整折射，Android 12 启用模糊，更低版本自动降级为高不透明度表面。

### 2. 任务链与变量引擎
- **自动指令 & 一键指令**：支持规则级触发器匹配（`ANY` / `ALL`）、条件匹配（`ALL` / `ANY` / `NONE`）与重复触发策略（丢弃 / 排队 / 重启 / 并行）。
- **任务链 v2**：嵌套条件与循环流程块、指令间串联、步骤与循环预算保护、随时手动停止。
- **统一变量体系**：内置变量、组件输出变量（`{变量名}`）、指令变量（`{rule.变量名}`）与全局变量（`{global.变量名}`），支持一键复制完整变量表达式与引用同步改名。
- **脚本工作台**：内置 JavaScript（Rhino 1.9.2，无沙箱）、Shell 与 Java 代码编辑动作，集成 **Sora Editor `0.24.7`** + TextMate 语法高亮与快捷符号条。

### 3. 分层系统能力
- **普通 API**：WiFi / 蓝牙 / 移动数据 / 定位 / 免打扰 / 深色模式 / 省电 / VPN 等状态监听、系统广播与定时/时段随机、电话/短信/通知/日历/媒体、外部入口（显式 Intent、本机 HTTP、快捷设置磁贴、系统分享）。
- **无障碍**：窗口焦点、屏幕节点匹配、界面元素点击、浏览器地址栏读取，以及多目标无障碍保活（LSPosed + 应用巡查 + KernelSU/Magisk Root 模块三层兜底）。
- **Root**：内核级边缘/屏幕/角落手势与返回导航、Logcat 正则监听、受控应用强制停止（`action.force_stop`）。
- **LSPosed（Modern API 102 + Classic 兼容）**：
  - `system_server` 只读事件观察与受控按键 / 区域手势拦截（白名单审计锁定）；
  - `SystemUI` 独立只读钩子（快捷磁贴、通知栏展开、锁屏状态）；
  - 用户态只读应用方法钩子（`trigger.app_method_call`，HMAC + Binder 通道）。

---

## 模块结构

| 模块 | 说明 |
| --- | --- |
| `engine/` | KMP 纯逻辑引擎（`commonMain`）：组件目录、触发器调度、任务链解释器、变量与输出模型，不依赖 Android SDK |
| `androidApp/` | Android 应用本体：双风格 Compose UI、Sora 脚本编辑器、触发宿主、系统服务与 LSPosed 钩子 |
| `backdrop/` | [Kyant0/AndroidLiquidGlass](https://github.com/Kyant0/AndroidLiquidGlass) 库源码（Apache-2.0，仅保留 Android 目标） |

---

## 本地构建与测试

环境要求：**JDK 21**、Android SDK（`compileSdk 37` / `minSdk 26`）。所有 Gradle 命令均需携带 `--no-configuration-cache`：

```bash
# 构建 Debug APK
./gradlew :androidApp:assembleDebug --no-configuration-cache

# 运行核心单测（Android UI / 系统集成 + 引擎纯逻辑）
./gradlew :androidApp:testDebugUnitTest --no-configuration-cache
./gradlew :engine:testAndroidHostTest --no-configuration-cache

# Lint 与 Release 构建（Release 需配置固定签名，详见 androidApp/build.gradle.kts）
./gradlew :androidApp:lintRelease --no-configuration-cache
./gradlew :androidApp:assembleRelease --no-configuration-cache
```

- 合并到 `main` 后，GitHub Actions 自动执行全套测试、门禁检查与构建，并将 APK 发布至 Releases 的 `latest`。
- 开发规范、红线与工程文档见 [`AGENTS.md`](AGENTS.md) 与 [`docs/README.md`](docs/README.md)。

---

## 开源许可与致谢

- **液态玻璃效果**：来自 [Kyant0/AndroidLiquidGlass](https://github.com/Kyant0/AndroidLiquidGlass)（Apache-2.0），源码位于 `backdrop/`（许可原件见 `backdrop/LICENSE`，APK 内随附 `androidApp/src/main/assets/licenses/AndroidLiquidGlass-LICENSE.txt`）；`androidApp/.../liquid/` 下的玻璃控件改编自其示例。
- **UI 与图形**：[Miuix](https://github.com/compose-miuix-ui/miuix)、Jetpack Compose 与 `androidx.graphics:graphics-shapes`（M3E 有机形状）。
- **代码编辑器与脚本**：[Sora Editor](https://github.com/Rosemoe/sora-editor) + TextMate / Joni（语法许可见 `androidApp/src/main/assets/textmate/LICENSES.txt`）、Mozilla Rhino。
- **图标**：Tabler Icons / Lucide（详见 [`docs/icons.md`](docs/icons.md)）。

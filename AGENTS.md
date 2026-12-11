# AGENTS.md

Flowglass（流光自动化）：Android 自动化 App（包名 `com.flowglass.demo`）。
技术栈：Kotlin + Jetpack Compose + **双 UI 架构（默认 Miuix `0.9.5-rc05` / 液态玻璃）** + Sora Editor `0.24.7`（脚本工作台）。

模块边界：
- `engine/` — KMP 纯逻辑（`commonMain`），不依赖 Android SDK。
- `androidApp/` — UI、触发宿主、系统服务与 LSPosed 钩子。
- `backdrop/` — AndroidLiquidGlass 库源码（Apache-2.0），**禁止修改**。

---

## 构建、测试与模拟器验证（JDK 21）

所有 Gradle 命令**一律加 `--no-configuration-cache`**：

```bash
./gradlew :androidApp:assembleDebug --no-configuration-cache
./gradlew :androidApp:testDebugUnitTest --no-configuration-cache
./gradlew :engine:testAndroidHostTest --no-configuration-cache
./gradlew :androidApp:lintRelease --no-configuration-cache
./gradlew :androidApp:assembleRelease --no-configuration-cache   # R8，较慢
```

- 定向单测：`./gradlew :androidApp:testDebugUnitTest --tests "com.flowglass.demo.ui.SomeTest" --no-configuration-cache`
- CI 额外执行 `.github/scripts/` 下的门禁脚本（详见 `.github/workflows/build.yml`）；改脚本或文档披露措辞时可用 `python -m unittest discover -s .github/scripts -p "test_user_disclosures.py"` 自查。
- **模拟器实时更新（强制流程）**：每完成一项涉及 App 代码或 UI 的任务，在单测通过后**必须将最新 debug 包部署到已连接的模拟器/设备**（若改过 Gradle 配置先执行 Gradle Sync，再 deploy `:androidApp`），确保用户直接在模拟器上看到最新效果。

---

## 红线（不可违反）

1. **禁止闭源第三方逆向资料入库。** 任何闭源自动化软件的反编译内容、内部类名、字段名、动作 ID、注册表或文件格式，不得出现在代码、注释、测试、`docs/`、PR 描述或提交信息中。原始参考留在本机 `outputs/`。
2. **绝不直接推送 `main`。** 推 `main` 会触发构建并发布 `latest` Release。一律开独立分支 + PR 合并；提交前检查 `git status`，禁止顺手提交本机未跟踪/临时文件（`outputs/`、`.idea/`、`application.backup`）或非本任务引起的本地 `gradle/libs.versions.toml` 改动。
3. **签名材料不入库。** keystore 与密码仅保存在本机 `~/.flowglass/` 与 CI `release` environment。
4. **视觉与 UI 规范是强制门禁。** `docs/design-system.md` 由 `UiDesignSpecTest`、`TopBarLayoutTest` 强制断言：
   - 禁止写死 `Color(0x...)`、圆角 `dp`、字号 `sp`；统一使用 `Tokens.kt` 的 `C.*`、`Corners.*`、`Type.*`。
   - 详情页页头统一使用 `DetailTopBar`（`TopBarPageInset = 16.dp`），不另画第二行标题。
   - 双 UI 新增控件必须同时实现 Miuix 与玻璃分支；Miuix 策略/枚举选择优先 `miuix-preference`（`WindowSpinnerPreference` / `WindowDropdownPreference` + `BasicComponent`）与折叠次要卡片，避免纵向堆叠多个 `TabRow`。
5. **Hook 写面受白名单锁定。** `HookSurfaceAuditTest` 锁定允许拦截和写入设置的范围；新增系统侧写操作必须先更新审计白名单与规范文档。

---

## 改哪里，先读哪篇

按需只读与当前任务直接相关的规范（完整索引见 [`docs/README.md`](docs/README.md)）：

| 改动领域 | 必读文档 |
| --- | --- |
| UI、双风格（Miuix/玻璃）、页头、编辑器、概览卡 | `docs/design-system.md`、`docs/icons.md` |
| 新增/修改触发器、动作、流程块与输出 | `docs/output-variables.md`、`docs/component-output-checklist.md` |
| 变量语法、作用域、类型与展开 | `docs/variables.md` |
| 触发器匹配模式、重复触发、各类触发器能力边界 | `docs/trigger-matching-and-repeat.md`、`docs/triggers-catalog.md` |
| 任务链控制流与执行预算 | `docs/task-chain.md` |
| JavaScript 脚本动作与安全披露 | `docs/javascript-script-action.md` |
| LSPosed Hook、Binder、Root `force_stop` 写面 | `docs/hook-write-policy.md`、`docs/lsposed-hook-surface.md` |
| SystemUI 钩子 / 应用方法钩子 | `docs/systemui-hooks.md`、`docs/method-hooks.md` |
| 无障碍保活 / 备份恢复与后台队列 | `docs/a11y-keepalive.md`、`docs/restore-and-background-boundaries.md` |
| 发版与版本号基线 | `docs/release-version-check.md` |

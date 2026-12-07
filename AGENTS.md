# AGENTS.md

Flowglass（流光自动化）：Android 自动化 App。Kotlin + Jetpack Compose + Material 3 Expressive，
液态玻璃视觉。应用 ID `com.flowglass.demo`。

模块：`engine/`（KMP 纯逻辑，代码在 `commonMain`）、`androidApp/`（UI 与系统集成）、
`backdrop/`（AndroidLiquidGlass 库源码，Apache-2.0，勿改）。

## 构建与验证（JDK 21）

构建一律加 `--no-configuration-cache`：

```bash
./gradlew :androidApp:assembleDebug --no-configuration-cache
./gradlew :androidApp:testDebugUnitTest --no-configuration-cache
./gradlew :engine:testAndroidHostTest --no-configuration-cache
./gradlew :androidApp:lintRelease --no-configuration-cache
./gradlew :androidApp:assembleRelease --no-configuration-cache   # R8，慢
```

CI 跑同样的命令，另加 `.github/scripts/` 下的门禁脚本（`.github/workflows/build.yml`）。

## 红线

1. **禁止闭源第三方逆向资料入库。** Tasker、MacroDroid、AutoCMD、ShortX 等闭源软件的反编译
   内容，以及内部类名、字段名、动作 ID、注册表、文件格式，不得进入代码、注释、测试、docs、
   PR 描述或提交信息。只能描述公开的功能与用法，原始材料留在本机 `outputs/`。
2. **不动 `main`。** 推送到 `main` 会立刻构建并发布 `latest` Release。一律分支 + PR。
3. **签名材料不入库。** keystore 与密码只存在于本机 `~/.flowglass/` 和 CI 的 `release`
   environment，不写进仓库、日志或 PR。
4. **视觉规范是强制的。** `docs/design-system.md` 的约束由 `UiDesignSpecTest` 断言，不是建议。
   禁止写死 `dp`、`sp`、`Color(0x...)`。

## 改哪里，先读哪篇

| 改动 | 必读 |
| --- | --- |
| UI、颜色、圆角、字号、图标 | `docs/design-system.md`、`docs/icons.md` |
| 触发器、动作、流程块 | `docs/output-variables.md`、`docs/component-output-checklist.md` |
| 变量语法、作用域、类型 | `docs/variables.md` |
| 触发器匹配、重复触发 | `docs/trigger-matching-and-repeat.md` |
| LSPosed Hook、Binder、系统侧写操作 | `docs/hook-write-policy.md`、`docs/lsposed-hook-surface.md` |
| 方法钩子 | `docs/method-hooks-core.md`、`docs/method-hooks-channel.md`、`docs/method-hooks-trigger.md` |
| 无障碍保活 | `docs/a11y-keepalive.md` |
| 备份、恢复、后台 | `docs/restore-and-background-boundaries.md` |
| 任务链 | `docs/task-chain.md` |
| JavaScript 动作 | `docs/javascript-script-action.md` |
| 发版、版本号 | `docs/release-version-check.md` |

各分类触发器（按键、状态、广播、C1、C2/C3、外部入口、电话短信日历媒体）见 `docs/README.md`。

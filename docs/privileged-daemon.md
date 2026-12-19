# 特权常驻通道（`app_process` + Shizuku 兼容契约）

> 对应实现包：`com.flowglass.demo.system.privileged`（`:androidApp`）。本组件仅作为已授权特权层的低延迟快通道，**绝不触发额外 Root 弹窗**，任何单能力不可用或通信异常均自动无感回退回既有 `RootSessions` Shell 路径。

## 1. 架构与进程形态

- **零运行时 `.dex` 释放**：通过已授权的 `su -c "exec env CLASSPATH=<base.apk> /system/bin/app_process64 /system/bin --nice-name=flowglass_daemon com.flowglass.demo.system.privileged.PrivilegedDaemonMain"` 直接加载只读 `base.apk`。
- **按需类加载与安全**：ART 只加载 `PrivilegedDaemonMain` 及其依赖的极少量类，不触碰 Compose / Miuix / Sora / Rhino；符合 Android 14+ 只读 DCL 与 SELinux `apk_data_file` 约束。
- **双兼容分层**：
  - `PrivilegedBackend`：主进程异步接口契约；Phase 1 由 `AppProcessPrivilegedClient` 实现，后续接入 Shizuku 时仅需新增 `ShizukuUserService` 包装层复用同一套 `PrivilegedOps`。
  - `PrivilegedOps`：封装 API 26–37 反射兼容层（输入注入、内存截屏、后台剪贴板、前台任务查询）。

## 2. 二进制帧协议（`PrivilegedProtocol`）

- 使用父子进程独占 `stdin` / `stdout` 管道（不监听外部 Socket，避免 SELinux 拦截与第三方进程接入）。
- 守护进程启动时捕获原始 `FileDescriptor.out` 并把 `System.out` 重定向到 `System.err`，杜绝框架日志污染二进制流。
- 帧头固定 20 字节大端格式：`MAGIC("FGPD", 4B) + version(2B) + op(2B) + reqId(4B) + status(2B) + reserved(2B) + payloadLen(4B)`，单帧上限 32 MiB。
- 握手阶段跳过 `su` 可能输出的前置噪声 banner，直至捕获 `FGPD` + `READY` 帧；主进程关闭或崩溃导致 `stdin` EOF 时守护进程立即自退出，无僵尸残留。

## 3. 能力与降级规则

| 能力 | 快通道实现 | 回退路径 |
| --- | --- | --- |
| `TAP` / `SWIPE` / `INJECT_KEY` | `InputManagerGlobal` / `InputManager#injectInputEvent` | `RootSessions` (`input tap/swipe/keyevent`) |
| `CAPTURE_SCREEN` (`PNG` / `RAW_RGBA` + 区域裁剪) | `IWindowManager#captureDisplay` / `ScreenCapture` / `SurfaceControl` | `RootSessions` (`screencap -p`) |
| `GET_CLIPBOARD` / `SET_CLIPBOARD` | `IClipboard`（`com.android.shell` 身份） | 本进程 `ClipboardManager` |
| `GET_TOP_ACTIVITY` | `IActivityTaskManager` / `IActivityManager` | `RootSessions` (`dumpsys activity activities`) |

- 单项隐藏 API 在特定 OEM ROM 上不可用时返回 `PrivilegedResult.Unsupported`，仅该调用回退 Shell，**不触发守护进程熔断**。
- 连续 2 次进程启动/握手失败后进入 60 秒熔断冷却，冷却期内直接走 Shell 兜底；深度体检中的 `root.privileged_daemon` 只读探针可显式 `forceRetry = true` 立即复测。

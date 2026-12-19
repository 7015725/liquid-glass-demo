# 应用方法钩子（`trigger.app_method_call`）

用户态只读方法 Hook：在目标应用进程内观察指定方法调用，提取固定调用信息与声明式字段值，经校验后的 Binder 通道上报到触发引擎。

## 1. 数据与本地存储

- **`MethodHookSpec`**：目标 `packageName` + `userId`、`className`、`methodName`、可选 `paramCount` / `paramTypes`、提取项（`MethodExtraction`）、每分钟上限与突发上限。新建钩子默认关闭，需在设置页手动开启。
- **`MethodExtraction`**：用户命名的变量（允许中文），来源仅限 `ARGUMENT`（带参数下标）或 `RESULT`；`path` 为点分隔字段路径，空串表示对象本身。
- **独立存储**：存放在独立于 `commands.json` 的 `MethodHookFile(formatVersion=1)`。未知字段忽略；版本不符或 JSON 损坏时 **fail-closed**，保留原文件并停止写入，不用空配置覆盖。
- **密钥隔离**：每个钩子的 32 字节随机 HMAC token 只存放在 app-private `SharedPreferences`（`method_hook_secrets`）及框架 remote preferences，不进入 `method-hooks.json`、指令导出、日志、广播或备份。

## 2. 方法解析、安装与只读提取

- **作用域要求**：目标应用必须在 LSPosed 作用域勾选并重启进程。入口只对 `packageName` 匹配的普通应用进程安装，排除 `android`（`system_server`）、`com.android.systemui` 和本应用 `com.flowglass.demo`。
- **安装时机**：classic 入口在 `handleLoadPackage`、modern API 101/102 在 `onPackageLoaded` 先 hook `Application#attach(Context)`；拿到 `Context` 后按 `packageName + userId` 过滤，再在目标进程类加载器就绪后解析。每个进程独立安装、独立限流、独立上报，状态键为 `package@userId/processName`。
- **重载收敛（`MethodHookResolver`）**：仅在目标类声明的方法中按 `paramCount` / `paramTypes` 精确过滤；必须收敛到**唯一 1 个方法**，否则记 `NotFound` / `Ambiguous` 不安装，并把原因上报到设置页。
- **只读与提取（`MethodValueReader`）**：通过 `HookBridge.hookMethod` 的 after 回调只读参数副本和返回值，不提供改参数、改返回值或跳过原方法的接口。提取仅支持声明式字段路径，不执行方法或脚本；最终值 `toString()` 截断至 512 字符，缺字段/null/异常一律返回 `null`，双层 guard 吞掉异常不穿透目标进程。

## 3. Binder 事件通道与信任边界

目标进程 `bindService` 到导出的 `MethodHookEventService`（无签名权限）。每个上报包依次校验：

1. **UID 级入口预算**：按 `Binder.getCallingUid()` 限流（2400/分、突发 600），未知 `hookId` 也计入。
2. **调用方校验**：解析外层包定位 `hookId` 对应的 spec 与 token，校验调用 UID、用户 ID 及 `getPackagesForUid` 包含目标包（早于钩子预算，防止外部应用挤占配额）。
3. **钩子级预算**：目标进程内每钩子 token bucket（默认 60/分、突发 10）先限流；App 侧再按 `maxCallsPerMinute × 8`（默认 480/分）限流。超限为**终态拒绝**，宿主返回 `true` 让客户端出队而非阻塞重试。
4. **HMAC 与防重放**：对精确 UTF-8 `body` 验证 HMAC-SHA256；通过后校验包名/用户/进程名、时间戳窗口（±5 分钟）、新 session 单调更新与严格递增 `seq`。
5. **变量白名单**：事件最多携带「5 个固定元数据 + 本钩子声明提取项」；变量名经 `trim` 归一化后必须命中声明，未知变量直接拒绝，值截断 512 字符。

**队列与断连保护**：
- 每进程共享一条有界队列（最多 256 条），发送器任务队列也有界（256 个任务，满则丢最旧），队首单包最多等 30 秒，超时丢弃（若丢弃的是 `hello` 则重新武装）。
- `onServiceDisconnected` 保留未过期数据，重连后先发 `hello` 再发队首；`onBindingDied` 仅清理当前已登记绑定并重绑。
- **信任边界**：勾选作用域即表示信任目标应用；同 UID 代码理论上可通过反射读取自身 token。本机制防范**其他应用伪造与重放**，不提供同 UID 内密码学隔离。跨用户/分身要求目标用户内可访问本 App 服务，不做跨用户绕过。

## 4. 触发器与输出变量

- 内置触发器 `trigger.app_method_call`（分类「应用」，仅 Xposed 层），参数 `hook` 仅支持从设置页已创建钩子列表点选，精确匹配 `hook.id`。
- **固定输出**（只读，可在输出页改名/禁用）：`{调用应用}`、`{调用用户}`、`{调用进程}`、`{调用方法}`（`类名#方法名`）、`{调用签名}`、`{调用标识}`（来自 `hook.id`）。
- **动态输出**：用户在提取项里命名的中文变量（如 `{订单号}`）直接作为触发器动态输出进入执行上下文，无前缀、只读、不可被脚本或「设置变量」覆盖。保存钩子时与所有已有局部、全局、内置及其他输出名查重，冲突即拒绝。完整规则见 [`output-variables.md`](output-variables.md)。
- **订阅补发与版本兼容**：`ACTION_CONFIG` 2 秒内容限流被命中时会按持久化最新值延迟补发，避免 A→B→A 或清空时状态错位；系统钩子读取参数按类型定位，不依赖固定下标。

## 5. 主进程 DexKit 辅助查找与版本升级重算（Phase 5）

`com.flowglass.demo.system.dexkit.AppMethodDexFinder` 在 **Flowglass 主进程内** 直接读取目标应用的 `ApplicationInfo.sourceDir`（无需 Root，也不向目标应用加载 `libdexkit.so`）：

- 支持按常量字符串、包名/类名片段、方法名片段、返回值与参数类型/数量检索目标 APK 中的候选方法；
- 扫描结果按 `(packageName, longVersionCode, queryHash)` 写入 `HookResolutionCache`，目标应用升级导致 `longVersionCode` 变化时自动失效并重算；
- 重算 `MethodHookSpec` 遵循 `MethodHookResolver` 的 **fail-closed** 约束：仅当特征精确收敛到唯一 1 个方法时更新坐标，命中 0 个或多个候选一律拒绝覆盖。


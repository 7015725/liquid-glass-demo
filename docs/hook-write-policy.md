# Hook 写面与 Binder 调用规范

本项目不再把“只观察”作为不可突破的产品边界。系统侧能力可以在明确、可审计、可关闭的前提下执行以下操作：

1. **观察**：读取参数、字段、返回值，不改变系统行为。
2. **拦截**：跳过原方法或替换返回值，但必须同时满足：
   - `HookSpec.intent = INTERCEPT`；
   - `HookSpec.interceptAllowed = true`；
   - `HookWritePolicy` 未被全局 `observeOnly` 关闭；
   - 该拦截有明确的规则/配置来源，不能无条件拦截。

   当前只有两个方法级写点：`pwm.interceptKeyBeforeQueueing` 用于按规则吞按键，
   `inputFilter.sendInputEvent` 用于链式消费命中区域的手势。后者只在系统已有
   `AccessibilityInputFilter` 等外来 filter 时启用，**不得替换无障碍 filter**；只有系统
   完全没有 filter 时才退回自己安装 `IInputFilter`。新增第三个写点必须先改
   `HookSurfaceAuditTest` 的白名单。
3. **Binder 调用**：允许在系统侧钩子中通过 Binder/AIDL 调用系统服务或应用服务，但必须：
   - 在专用 HandlerThread / 协程中执行，不在被 Hook 方法的锁内同步调用；
   - 对失败、超时、SecurityException 做兜底；
   - 不把系统对象、Context、Intent 长期持有在队列里。
4. **设置写入**：仅限明确的写入点（如无障碍保活），新增写入必须单独评审并加入审计白名单。

## 禁止事项

- 在 Hook 回调里执行阻塞式 IPC、文件 IO 或等待用户输入。
- 无规则依据地吞掉返回、按键、返回导航或触摸事件。
- 把用户输入直接拼进系统命令或 Binder 参数。
- 为了单个 ROM 的私有类名而无条件开启新 Hook；必须保留检测点不可用时的降级路径。

## 分层

- **system_server**：`SystemHook` 负责系统服务观察、拦截与系统级事件。
- **SystemUI**：`SystemUiHook` 负责 QS 磁贴、状态栏等 SystemUI 事件；必须单独配置 LSPosed 作用域。
- **应用进程**：无障碍、Root `getevent`、Logcat 等作为普通层实现。
- **Binder**：跨进程查询/通知走显式接口；同步调用只允许在系统侧专用线程，且必须有超时。

## Root 写动作：`action.force_stop`

`action.force_stop` 是唯一不经过 LSPosed 的 Root 写动作：

- 参数仅接受 `package` 或 `package@userId`；包名须匹配 `[A-Za-z][A-Za-z0-9_]*(\.[A-Za-z0-9_]+)*`，`userId` 为 `0–999999`（默认 `0`），严禁任何 Shell 元字符。
- 硬拒绝 `android`、`com.android.systemui`、`com.flowglass.demo` 以及系统查询到的所有桌面启动器包名。
- 在 App 进程校验后以固定格式 `am force-stop --user <userId> <package>` 在现有 Root 会话执行，超时 30 秒，输出截断/超时/非 0 退出一律返回失败不重试；无 Root 授权时不可用，不降级。

## 审计

- `HookSurfaceAuditTest` 负责检查拦截 spec 的 allowlist、跳过原方法的文件范围、Binder/设置写入点。
- 新增拦截或写入必须同步更新 `docs/lsposed-hook-surface.md` 与本文件，否则按回归处理。

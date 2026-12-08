# SystemUI 只读钩子

SystemUI 进程有独立的 LSPosed 作用域，不能复用 system_server 的钩子，也不能复用它的广播通道。本模块因此增加了一条独立的、只读的 SystemUI 观察链路，默认关闭。

## 支持的事件

| 事件 | 触发条件 | 引擎入口 |
| --- | --- | --- |
| 快速设置磁贴点击 | 用户点击 `QSTileImpl` | `trigger.qs_tile` |
| 状态栏展开 / 收起 | 通知栏完全展开或收起 | `trigger.shade` |
| 锁屏 / 解锁 | `KeyguardStateControllerImpl` 状态边沿 | `trigger.keyguard` |

快速设置磁贴仍可通过无障碍点击触发；SystemUI 钩子只是第二条只读来源，两条来源会按「同一文字 + 不同来源 + 短时间窗」去重。锁屏仍可由 system_server 钩子提供，SystemUI 来源用于 system_server 路径不可用的 ROM，同样自动去重。

## 作用域

需要在 LSPosed 中同时勾选：

- `流光自动化`（本应用）
- `系统界面` / `com.android.systemui`（仅使用上述事件时）

系统框架（`android` / `system`）作用域仍只负责 system_server 事件。两个开关互相独立：只开 SystemUI 也可以使用磁贴、状态栏和锁屏事件。

## 实现约束

- **只读**：`SystemUiHook` 只实现 `ObserveCallback`，不跳过原方法、不改返回值、不改参数。
- **按方法名安装**：同一事件在不同 ROM 上的重载可能不同（例如 `QSTileImpl.click(View)` 与 `click(Expandable)`），安装器按方法名 hook 所有重载，不写死参数类型。
- **候选互斥**：状态栏展开优先使用 `onShadeExpansionFullyChanged(Boolean)`，不存在时才回退到 `setState(int, boolean)`；同一事件不会安装两次。
- **上下文**：从 `SystemUIApplication#onCreate` / `SystemUIService#onCreate` 获取 `Context`，不依赖 `AndroidAppHelper.currentApplication()` 的时序。
- **失败隔离**：所有回调都经 `HookFailureGuard` 包裹；一个检测点缺失只影响对应事件族。

## 回传通道

SystemUI 是 `android.uid.systemui`，无法持有本应用的签名权限。因此：

1. 应用导出 `SystemUiEventService`（只有 `send(String)` 一个方法）。
2. SystemUI 通过 `bindService` 连接；服务校验调用方包名必须是 `com.android.systemui`。
3. 每个包都是 `{"body":"...","mac":"..."}`；`mac` 是 HMAC-SHA256 over 精确 body，token 只存在应用私有 prefs 和 LSPosed remote prefs。
4. body 带 `session` 与单调 `seq`；服务拒绝重复/倒退的 seq 和超出 ±2 分钟的时间戳。
5. 入口有粗粒度每分钟预算；超量包直接丢弃，不排队放大。

token 不会出现在广播、日志、命令 JSON 或备份中。

## 状态

设置 → LSPosed → 「SystemUI 钩子」：

- 未连接：SystemUI 进程没有加载模块，检查作用域并重启 SystemUI。
- 已连接但开关关闭：钩子已加载，打开开关即可。
- 等待心跳：已连接但近期没有事件；点击一个磁贴或展开通知栏可验证。
- 部分检测点不可用：当前 ROM 缺少某个候选类/方法。

## 验证

1. LSPosed 勾选 SystemUI，重启 SystemUI（或重启设备）。
2. 打开设置页开关。
3. 新建规则：快速设置磁贴 → 匹配「WLAN」；或状态栏展开 → 已展开。
4. 点击磁贴 / 下拉通知栏，确认规则执行；重复操作不应双触发。
5. 关闭开关后再次操作，确认不再产生事件。

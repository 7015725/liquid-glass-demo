# LSPosed 只读事件（alpha7–alpha12）

> 本文件描述的是 OBSERVE 家族；按键拦截的写面见 `lsposed-hook-surface.md`。

本阶段只增加系统框架侧的只读观察，不修改任何系统方法、参数或返回值。在 LSPosed 中勾选作用域并重启后自动启用，应用内没有总开关；
进程/崩溃事件只在至少一条启用规则订阅时才采集，异常只写入 LSPosed 日志，不进入
system_server。

## 新增组件

| 组件 | 作用 | 执行层 |
| --- | --- | --- |
| `trigger.app_process` | 应用进程启动 / 结束，参数支持 `package@userId` | LSPosed |
| `trigger.app_crash` | 应用崩溃 / ANR；只发送事件类型，不读取堆栈或异常文本 | LSPosed |
| `trigger.keyguard` | 锁屏 / 解锁；只观察 `setKeyguardShown` 的状态边沿 | LSPosed |
| `trigger.media` | 媒体播放 / 暂停 / 停止；只观察媒体会话状态，不控制播放 | LSPosed |
| `trigger.key_event` / `trigger.key_advanced` / `trigger.key_combine` | 按键、按键手势、双键组合；默认只读观察，可对单键开启拦截（电源键除外） | LSPosed |
| `trigger.foreground_service` | 前台服务进入 / 退出；只观察状态，不读取通知内容 | LSPosed |
| `trigger.activity` | Activity 启动 / 停止 / 销毁；只观察状态与类名，不读取页面内容 | LSPosed |
| `trigger.task_removed` | 任务从最近列表移除；只观察任务身份，不读取快照 | LSPosed |
| `trigger.app_foreground_any` | 任意应用前台 / 离开；与 `trigger.app_foreground` 共用前台事件源 | 普通 / Root / LSPosed |
| `trigger.audio_focus` | 音频焦点获得 / 失去；只读取调用包名和请求结果 | LSPosed |
| `trigger.ime_visibility` | 输入法显示 / 隐藏；只读取输入法包名 | LSPosed |
| `trigger.window_focus` | 窗口焦点获得 / 失去；基于无障碍窗口信息 | 普通 |
| `trigger.screen_node` | 屏幕节点文本 / View ID 匹配；只读节点树 | 普通 |
| `trigger.logcat` | 系统日志正则匹配；需要 Root，可能包含敏感信息 | Root |
| `condition.app_process_state` | 读取 App 侧最近一次进程事件缓存；缓存 120 秒过期后按不满足处理 | 普通 |

`trigger.app_foreground` 仍保留普通、Root、LSPosed 三种执行方式。进程、崩溃/ANR、锁屏、媒体和前台服务触发器有意只声明
LSPosed 层，不提供假的普通回退；没有系统钩子时规则显示「等待系统钩子」。

## 订阅与隐私

- 作用域勾选并重启后自动启用；没有应用内总开关，钩子只按启用规则订阅的族发送事件。
- `TriggerHost` 只把启用规则实际使用的族写入配置：
  - 前台规则：`FOREGROUND`
  - 进程规则：`PROCESS`
  - 崩溃 / ANR 规则：`CRASH`
  - 锁屏规则：`KEYGUARD`
  - 媒体规则：`MEDIA`
  - 前台服务规则：`FOREGROUND_SERVICE`
  - Activity 生命周期规则：`ACTIVITY`
  - 任务移除规则：`TASK`
  - 音频焦点规则：`AUDIO`
  - 输入法显隐规则：`IME`
- 进程和崩溃事件额外携带启用规则中的应用 `package` / `package@userId` 白名单。钩子在
  system_server 内先按白名单过滤，不匹配的进程不进入队列。
- 广播只包含包名、userId、事件类型、时间戳和序号，不含标题、正文、异常堆栈、ANR reason
  或其他系统对象。
- 广播使用显式组件和 signature 权限；App 丢弃未知事件、非法包名、非法 userId、过期状态。

## 线程与失败处理

- 钩子回调只复制 allowlist 中的原始值，并按事件族放入有界队列；队列满时丢最旧事件。
- 真正的广播在独立 `HandlerThread` 上发送，避免在 AMS/WMS 锁内调用系统服务。
- 每个 hook 回调和 post 出去的 Runnable 都由 `HookFailureGuard` 包裹；任何 ROM 差异只记录
  日志并跳过该事件。
- 进程事件 750ms 去重；进程结束的 `restarting=true` 视为重启，不发送「结束」。
- 锁屏只在 `setKeyguardShown` 的布尔值变化时发送；`keyguardGoingAway` 不当作已解锁。
- 媒体只发送播放 / 暂停 / 停止三个状态；同一媒体会话只有状态变化时才发送，忽略缓冲和错误等中间态。
- 前台服务只在进入 / 退出前台状态时发送；按 `package@userId` 去重，不读取通知标题或正文。
- 状态握手沿用 alpha6：钩子发 `ACTION_LOADED`，App 回发开关、订阅和
  `app_knows_loaded=true`；心跳携带各族已安装的检测点数量。

## 广播风暴防护（alpha12）

- 根因：钩子每收到一条 `ACTION_STATE` / `ACTION_CONFIG` 都会重置心跳并立即发一次
  `ACTION_HEARTBEAT`；App 收到心跳后启动 `TriggerService`，其 `refreshAppSource()` 又发送
  `ACTION_CONFIG`，于是形成「状态 → 心跳 → 配置 → 状态」的紧循环。
- 钩子侧：相同内容的状态/配置直接丢弃；`startHeartbeat` 幂等，已有心跳时不重置、不立即补发；
  `ACTION_LOADED` 同一内容最少间隔 2 秒；状态日志最多每 2 秒一条。
- App 侧：状态和配置按「动作 + 开关 + loaded + 族 + 包名」去重，同一内容 2 秒内最多发送一次；
  重复心跳不重复写状态、不重复启动服务。
- 这些防护是独立于握手正确性的第二道闸门：即使将来握手逻辑再出错，消息数量也有上限。

## 已验证范围

- 单元测试：事件模型、触发器匹配、条件失败关闭、订阅过滤、有界队列、异常隔离和广播内容。
- 真机验证以用户设备为准；本 PR 不修改模拟器，也不附带截图。
- `ActivityManagerService#startProcessLocked`、`#cleanUpApplicationRecordLocked`、
  `#handleApplicationCrashInner` 和 `AnrHelper#appNotResponding` 的实际重载因 ROM 而异，需在
  ColorOS 14 / Android 14 真机确认。

## 空闲心跳与广播用户（alpha171）

- **限定用户**：钩子位于 `system_server`，原来的 `Context.sendBroadcast` 每次都会打印
  `Calling a method in the system process without a qualified user` 的调用栈。现在统一通过
  `Context.sendBroadcastAsUser(..., UserHandle.of(ActivityManager.getCurrentUser()))` 发送，
  保留普通广播作为受限 ROM 的回退。
- **按需心跳**：`ACTION_STATE` / `ACTION_CONFIG` 新增 `trigger_families`，把「启用规则实际
  订阅的族」与「剪贴板等辅助族」分开。只有
  - 存在规则订阅系统事件，或
  - 钩子持有系统侧规则快照，或
  - App 在最近 90 秒内联系过钩子（前台界面每 30 秒发一次 `ACTION_WATCH`）

  才继续每 20 秒发心跳；否则自动停发。这样既保留设置页的存活指示，又不会每 20 秒唤醒
  已被 ROM 冻结的后台进程。
- **空转事件**：接收器在规则已发布但对应事件族为 0 时，不再为一条无人消费的事件启动前台
  服务（进程事件仍写入 `SystemEventCache`，保证「正在运行」条件后续可用）。
- **前台剪贴板**：系统钩子在线时由 system_server 归档；App 侧监听器不再重复读取。Android 10+
  且 App 不在前台时直接跳过读取，避免系统打印 `ClipboardService: Denying clipboard access`。

## 规则快照投递与所有权（alpha171）

- **双通道投递**：规则快照同时写入 App 普通 `SharedPreferences("system_runtime")` 和 API 101/102
  框架的 remote preferences，并在 `ACTION_RULES_UPDATED` 广播中携带同一份 JSON
  （`rules_json` / `rules_hash` / `rules_version`，上限 96 KB）。钩子优先使用广播内联快照，
  读不到 remote prefs 或字号超限时回退到 prefs。`ACTION_LOADED` 和 App 进程启动时会用
  `announce` 重发当前快照，system_server 重启后不必等下一次规则编辑。
- **所有权以钩子确认为准**：`acceptedSystemIds` 只有同时满足
  - 钩子回传的 `runtime_version >=` 已写入快照版本，且
  - `SystemHookSettings.isAlive` 为真

  才把规则视为系统侧持有。否则 App 继续执行，避免「快照写成功但钩子读不到」导致规则静默失效。
  钩子确认新版本时，接收器会通知活动宿主立即重算 `lastRules`，防止短暂双跑。
- **拒绝过期回滚**：`RuleSnapshotStore` 拒绝版本更旧且生成时间更早的快照，并记录
  `system-runtime stale snapshot ignored`；从备份恢复的低版本但新时间戳仍可应用。
- **Toast 归应用侧**：`action.toast` 从系统动作白名单移除。Toast 依赖应用窗口令牌，且
  ColorOS 的 system_server 内 `Toast` 初始化会失败（`ExceptionInInitializerError`），
  含 Toast 的规则整体回退到 App 执行。

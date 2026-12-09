# SystemUI 只读钩子

SystemUI 进程有独立的 LSPosed 作用域，不能复用 system_server 的钩子，也不能复用它的广播通道。本模块因此增加了一条独立的、只读的 SystemUI 观察链路；在 LSPosed 中勾选作用域并重启后自动启用，应用内没有开关。

## 支持的事件

| 事件 | 检测点（AOSP 公开类名） | 线上 `kind` | 引擎入口 |
| --- | --- | --- | --- |
| 快速设置磁贴点击 | `QSTileImpl#click` | `qs_tile` | `trigger.qs_tile` |
| 通知栏露出 / 收起 | Android 14：`StatusBarStateControllerImpl#onShadeExpansionFullyChanged`；15/16：`StatusBarStateControllerImpl#onShadeOrQsExpanded`；14 回退：`ShadeExpansionStateManager#onShadeExpansionFullyChanged` | `shade` | `trigger.shade` |
| 锁屏 / 解锁 | `KeyguardStateControllerImpl#notifyKeyguardState` | `keyguard` | `trigger.keyguard` |

快速设置磁贴仍可通过无障碍点击触发；SystemUI 钩子只是第二条只读来源，两条来源会按「同一文字 + 不同来源 + 短时间窗」去重。锁屏仍可由 system_server 钩子提供，SystemUI 来源用于 system_server 路径不可用的 ROM，同样自动去重。

## 值域与语义（线上契约）

线上值域由 `TriggerServiceEventMappingTest` 钉死；改值域会先让该测试变红。

| 事件 | 线上字段 | 值域 | 语义 |
| --- | --- | --- | --- |
| `qs_tile` | `label` | 磁贴标题文本，如 `WLAN` | 用户点了磁贴；**不代表磁贴动作已执行**，也没有开关状态字段 |
| `shade` | `state` | `expanded` / `collapsed` | `expanded` = 通知栏已露出（含部分拉出）；`collapsed` = 完全收起 |
| `keyguard` | `state` | `locked` / `unlocked` | 锁屏显示 / 开始消失；`TriggerService` 在边界归一为 `data["event"] = locked` / `unlocked` |

**`shade` 的 `expanded` 不是「完全展开」。** AOSP 14 的 `NotificationPanelViewController#updatePanelExpanded` 里是 `!isFullyCollapsed() || mExpectingSynthesizedDown`，而 `isFullyCollapsed()` 是 `mExpandedFraction <= 0.0f`。所以：

- 手指下拉露出一点点就会出 `expanded`，松手回弹再出 `collapsed`；
- 面板完全没动也可能出 `expanded`：输入焦点转移（`CentralSurfacesImpl#onInputFocusTransfer(start=true)` → `startWaitingForExpandGesture()`）会置 `mExpectingSynthesizedDown`；
- 真正的「完全展开」是另一个量（14 的 `isFullyExpanded()`、15+ 的 `ShadeInteractor#isAnyFullyExpanded`），这条回调不暴露它；要区分需新增触发器/字段，先提契约提案。

**版本差异**（同一事件，检测点按顺序尝试）：

| Android | 检测点 | 值的来源 |
| --- | --- | --- |
| 14 | `StatusBarStateControllerImpl#onShadeExpansionFullyChanged` | `!isFullyCollapsed() \|\| mExpectingSynthesizedDown` |
| 15 / 16 | `StatusBarStateControllerImpl#onShadeOrQsExpanded` | `ShadeInteractor#isAnyExpanded`（shade 或 QS 展开） |
| 14 回退 | `ShadeExpansionStateManager#onShadeExpansionFullyChanged` | 与 14 首选相同，公开扇出点 |

15/16 的候选由 StateFlow 驱动，订阅时会回放当前值。钩子可能在回放之后才挂上（SystemUI 已在运行、中途加入作用域），所以模块只丢弃**首个 `collapsed`** 作为基线，首个 `expanded` 照常发射：回放被看到时不会出现假 `collapsed`，回放已被消费时也不会吞掉第一次真实下拉。线上值域仍是 `expanded` / `collapsed`，没有第三个值。

`peeking` 等其他取值一律在 `TriggerService` 边界丢弃，不进入引擎。

**keyguard 的 `unlocked` 早于桌面可见。** AOSP 在 `StatusBarKeyguardViewManager#hide()` 入口就上报 `showing=false`，比启动器真正显示早一个解锁动画的时长。规则里接「打开某应用」时，引擎侧应留短缓冲，或明确接受这个提前量。

**`qs_tile` 是「点了」，不是「执行了」。** AOSP 的 `click()` 先过 `FalsingManager.isFalseTap`，被过滤的误触不会执行，但钩子已经上报；基类 `click()` 也不检查 `mState.disabled`，点不可用磁贴可能上报；长按走 `secondaryClick`/`longClick`，未覆盖。

## 作用域

需要在 LSPosed 中同时勾选：

- `流光自动化`（本应用）
- `系统界面` / `com.android.systemui`（仅使用上述事件时）
- `系统框架` / `system`（仅使用 system_server 事件时）

模块的 `scope.list` 已把 `system` 和 `com.android.systemui` 声明为推荐作用域，LSPosed 会把它们标为「推荐」；首次配置可直接用「使用推荐」。两个作用域互相独立；没有应用内开关，勾选并重启即生效。

## 实现约束

- **只读**：`SystemUiHook` 只实现 `ObserveCallback`，不跳过原方法、不改返回值、不改参数。
- **按方法名安装**：同一事件在不同 ROM 上的重载可能不同（例如 `QSTileImpl.click(View)` 与 `click(Expandable)`），安装器按方法名 hook 所有重载，不写死参数类型。
- **候选互斥**：状态栏按顺序尝试 `StatusBarStateControllerImpl#onShadeExpansionFullyChanged`（14）→ `StatusBarStateControllerImpl#onShadeOrQsExpanded`（15/16）→ `ShadeExpansionStateManager#onShadeExpansionFullyChanged`（14 回退）。只安装第一个命中的方法，同一事件不会安装两次；15/16 候选的首个 `collapsed` 回放由模块丢弃。
- **不再用 `setState` 兜底**：`setState(int, boolean)` 是 `StatusBarState` 状态机入口，语义不同；且 `StatusBarStateControllerImpl.isExpanded()` 返回的 `mIsExpanded` 只由首选回调更新，缺首选点的 ROM 上它永远读不到 `expanded=true`，只会产生假的 `collapsed`。
- **边沿去重**：AOSP 自己已经过滤重复回调（`mIsExpanded != isExpanded`、`mShowing == showing && mOccluded == occluded`）；模块侧 `SystemUiEdgeGate` 只负责「一次回调边沿 = 一条事件」，覆盖模块重载/重新订阅的窗口，不是防框架双回调。
- **订阅变化重置**：该事件族退订或作用域移除时清空边沿记忆，避免重新加入后第一次回调被旧状态吞掉。
- **上下文**：从 `SystemUIApplication#onCreate` / `SystemUIService#onCreate` 获取 `Context`，不依赖 `AndroidAppHelper.currentApplication()` 的时序。
- **失败隔离**：所有回调都经 `HookFailureGuard` 包裹；一个检测点缺失只影响对应事件族。实际安装的是哪条候选只看 logcat `FlowGlass/SystemUIHook` 的 `installed systemui.shade.*` 行；设置页只有计数，没有候选名字段。

## 回传通道

SystemUI 是 `android.uid.systemui`，无法持有本应用的签名权限。因此：

1. 应用导出 `SystemUiEventService`（只有 `send(String)` 一个方法）。
2. SystemUI 通过 `bindService` 连接；服务用 `Binder.getCallingUid()` 反查包名，必须包含 `com.android.systemui`。
3. 每个包都是 `{"body":"...","mac":"..."}`；`mac` 是 HMAC-SHA256 over 精确 body，token 只存在应用私有 prefs 和 LSPosed remote prefs。
4. body 带 `session` 与单调 `seq`；服务拒绝重复/倒退的 seq、旧 session 的包和超出 ±2 分钟的时间戳。`hello` 开启新 session 并把 seq 归零。
5. body 上限 4096 字符、包上限 8192 字符、`label` 上限 256 字符、`state` 上限 32 字符；超限直接拒绝，不解析。
6. 入口有每分钟 300 包的预算；超量包直接丢弃，不排队放大。

token 不会出现在广播、日志、命令 JSON 或备份中。通道的负例（重放、倒退 seq、篡改 body、错 token、过期时间戳、超长 body、未知 kind、旧 session）都在 `SystemUiHookProtocolTest` 里。

## 状态

设置 → LSPosed → 「钩子状态」里有两行：系统框架、SystemUI。SystemUI 的状态直接对应 `SystemUiSettings.Status`：

- `NOT_LOADED`：SystemUI 进程没有加载模块，检查作用域并重启 SystemUI。
- `LOADED_WAITING`：已连接但超过 60 秒没有事件；点击一个磁贴或拉一下通知栏可验证。
- `NO_HOOKS`：已连接，但当前 ROM 一个检测点都没装上，或所需事件族无可用的检测点。
- `READY`：钩子可用，所需事件族齐全。

`LOADED_DISABLED` 仅为旧版本兼容保留；当前版本没有应用内开关，正常路径不会出现。

## 验证

1. LSPosed 勾选 SystemUI，重启 SystemUI（或重启设备）。
2. 新建规则：快速设置磁贴 → 匹配「WLAN」；或状态栏 → 已拉出；或锁屏 → 解锁。
3. 点击磁贴 / 下拉通知栏，确认规则执行；重复操作不应双触发。
4. 轻拉 20% 后松手，应看到一对 `expanded → collapsed`（证明 `expanded` 是「已露出」，不是「完全展开」）；两条边沿各恰好一次，没有重复。
5. 重启 SystemUI 后不应出现假 `collapsed`（15/16 首帧基线）。
6. 真机证据请给 `logcat -s FlowGlass*` 原始片段、事件 `at/seq/kind/label`、`versionName` 与 ROM；模拟器验不了 SystemUI 钩子。

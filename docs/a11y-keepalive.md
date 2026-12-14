# 无障碍保活（多目标）

设置 → 系统 → 无障碍管理（一级独立页面，不嵌套在「运行环境」内）：列出设备上已安装的无障碍服务（本应用固定置顶）。
**列表勾选是唯一开关（不设独立保活总开关）**：勾选一个尚未开启的服务时，会先用 Root 立即把它写进
`enabled_accessibility_services`（与系统设置里的开关等价；Android 13+ 还会先放行该包的
`ACCESS_RESTRICTED_SETTINGS`），之后由三层保活持续保持开启。系统无障碍总开关被关闭（例如取消
唯一的服务会连带置 0）也会重新打开。取消勾选只取消保活，不会关闭系统里已经开启的服务；取消全部勾选或点击列表底部的「清空全部保活勾选」即停止保活。

## 后端与优先级

三层并行、互相兜底，任一层可用即生效：

| 层 | 前提 | 观察点 |
| --- | --- | --- |
| LSPosed 钩子 | 模块在作用域内启用，且 `AccessibilityServiceConnection` 存在 | 连接生命周期 + `unbindLocked` + 设置观察者 `onChange` |
| 应用内巡查 | 勾选列表非空且应用进程存活 | 每 10 秒轮询 |
| Root 模块 | `/data/adb/modules/flowglass_a11y_keepalive` 已安装 | `service.sh` 开机立即一轮，之后每 10 秒 |

页面为纯平通栏列表（无顶部状态卡片），分为「保活状态」（含刷新列表；本应用未开启无障碍时内联「快速启用本应用无障碍」+「Root 启用」按钮）、「已安装的无障碍服务」（圆形描边复选框 `SelectionMark` + 右侧状态文案 + 有勾选时显示「清空全部保活勾选」）与「Root 兜底模块（KernelSU / Magisk）」三组；LSPosed 钩子检测点状态显示在底部无框脚注中。

## LSPosed 钩子

- 断线后在专用 `HandlerThread` 上调用框架自己的 `bindLocked()`，不自己构造 binder、不改服务列表。
- 同一组件串行重试，退避 500ms / 1.5s / 3s，10 分钟内最多 3 次；绑定后 1.5 秒验证 `mService != null`，成功即清零计数。
- 调用前持有连接对象的 `mLock`；框架仍认为 `mBound=true` 但 `mService==null` 时先 `unbindLocked()`。
- 每个回调和任务都由 `HookFailureGuard` 包裹，异常只进 LSPosed 日志，不向 system_server 抛出。
- 只观察连接生命周期，不进入只读事件总线（见 `lsposed-hook-surface.md`）。
- 钩子在连接解绑与设置观察者 `onChange` 时，1.5 秒后核对勾选列表并把缺失的组件写回（每组件 60 秒节流）；这是模块里唯一的状态写入，边界见 `lsposed-hook-surface.md`。

## Root 模块（KernelSU / Magisk）

安装位置与运行时文件：

| 路径 | 作用 |
| --- | --- |
| `/data/adb/modules/flowglass_a11y_keepalive/module.prop` | 模块声明，KernelSU 与 Magisk 通用 |
| `/data/adb/modules/flowglass_a11y_keepalive/service.sh` | 开机由模块管理器执行 |
| `/data/adb/flowglass/a11y_keepalive.conf` | 勾选的服务，一行一个 `包名/类名` |
| `/data/adb/flowglass/a11y_keepalive.log` | 最近 200 行操作日志 |
| `/data/adb/flowglass/a11y_keepalive.pid` | 单实例锁 |

巡检逻辑（Root 模块，开机立即跑一轮，之后每 10 秒一轮）：

- 勾选组件已在列表：`pidof` 仍能查到进程则跳过；进程消失 → 从列表移除再写回重绑，失败则还原。
- 勾选组件不在列表（被关闭或移除）：先 `appops set <包名> ACCESS_RESTRICTED_SETTINGS allow`
  （Android 13+，失败忽略），再追加组件、打开总开关，并回读验证。
- 目标应用被 force-stop、已卸载 → 跳过；同一组件 60 秒内只处理一次。
- 不读取系统无障碍总开关：关闭唯一的服务会连带把总开关置 0，这里仍按勾选列表加回。

## 应用内巡查

保活开启且应用进程存活（前台保活服务）时，每 10 秒检查同一份勾选列表：

- 持有 `WRITE_SECURE_SETTINGS`（Root 一键授权里的「修改安全设置」项）时直接
  `Settings.Secure.putString`，不用每次开 shell；没有该权限则回退到与按钮相同的 Root 脚本
  （共享 root shell 失败后再试一次性 `su -c`）。
- 开机广播到达时先执行一轮，并拉起前台保活服务；ROM 丢弃开机广播时由 Root 模块兜底。
- force-stop 的应用不碰；每组件同样 60 秒节流。

## 不会写回的情况

- 勾选列表为空（取消全部勾选或点击「清空全部保活勾选」会清空），或该行未勾选。
- 对应应用被强行停止（`FLAG_STOPPED` / `stopped=true`）或已卸载。
- 应用进程与 Root 模块都不存在（二者互为兜底）。
- 同一组件的 60 秒节流窗口内。

## 「受限设置」与 ECM

Android 13 起，侧载安装（installer 不是应用商店）的包会被置上 `ACCESS_RESTRICTED_SETTINGS`
限制，系统设置里的无障碍开关因此不可用；应用信息 → 右上角 ⋮ → 允许受限制的设置 切换的正是
这个 appop。部分 ROM（实测 ColorOS/一加，Android 14）在此之上还有「增强确认模式」（ECM）：
即使组件已写入 `enabled_accessibility_services`，`AccessibilityManagerService` 也可能把它剔除：

```
[isAccessibilityTargetAllowed]False, ecmEnabled = true ,mode = 2, packageName = com.flowglass.demo
Skipping enabling service disallowed by device admin policy
```

「用 Root 启用无障碍」（以及 Root 一键授权里的「无障碍服务」项）会先
`appops set <包名> ACCESS_RESTRICTED_SETTINGS allow` 并回读，再幂等追加
`enabled_accessibility_services`、打开总开关，最后回读验证。联想 Android 14 真机实测可用；
ECM 的日志里把安装来源改成 `com.android.shell` 或 `com.android.vending` 都不解除，说明它不看
installer 字段。若 appop 放行后写入仍被丢弃（`verify_failed`），页面会提示到 应用信息 → ⋮ →
允许受限制的设置 手动确认一次；没有这个 appop 的旧系统会按普通写入处理。

## 验证

- 钩子加载：LSPosed 日志中出现 `a11y keepalive hooks=N`（N 为安装的检测点数量）。
- 页面底部脚注：`钩子已加载` / `钩子已加载，但本 ROM 找不到连接点` / `钩子未加载`。
- 触发一次断线（系统设置里关闭再打开该服务），行状态依次为 `已断开` → `恢复中` → `已恢复`。
- 把某个勾选服务从系统无障碍列表移除，应用内巡查或 Root 模块应在 10 秒内把它加回，行状态变为 `已恢复`。
- Root 模块：`su -c 'tail -n 20 /data/adb/flowglass/a11y_keepalive.log'`，应看到 `started`、
  `enable <组件>` 与 `rebind <组件>` 记录。

## 已知限制

- 钩子依赖 ROM 中的字段名 `mComponentName` / `mLock` / `mService` / `mBound`；字段缺失时该次重绑记为失败并受 3 次上限约束。
- 设置观察者的类名因 ROM 而异（AOSP 10 为 `AccessibilityManagerService$AccessibilityContentObserver`，部分版本为 `$SettingsObserver`），两个候选都会尝试；都没有时依靠 `unbindLocked`、应用巡查与 Root 模块。
- Root 模块的 `pidof` 依赖 toybox/busybox，Android 10+ 自带。
- KernelSU 设备尚未实机验证；KernelSU 与 Magisk 都以 root 执行 `<module>/service.sh`，脚本按 POSIX 编写。

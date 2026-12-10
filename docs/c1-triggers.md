# C1 触发器：Activity 生命周期、任务移除、任意应用前台与进程

本批在现有 LSPosed 系统钩子和普通前台监听之上增加 3 个触发器，并补充应用进程启动/结束。它们只读取生命周期与任务状态，不读取页面内容、最近任务快照或输入内容。

| typeId | 名称 | 参数 | 说明 |
|---|---|---|---|
| `trigger.activity` | Activity 生命周期 | `event`: started/stopped/destroyed/any；可选 `package`、`className` | Activity 进入前台（RESUMED）、停止或销毁 |
| `trigger.task_removed` | 任务从最近列表移除 | 可选 `package` | 任务从最近任务列表清理时触发 |
| `trigger.app_foreground_any` | 任意应用前台/离开 | `state`: foreground/background；可选 `package` | 不预先指定包名，任何应用切换前台或离开前台 |
| `trigger.app_process` | 应用进程启动/结束 | `event`: started/ended；可选 `package`，留空表示任意应用 | 需要 LSPosed 系统钩子；只观察进程启动/结束，不读取堆栈 |

## 实现与边界

- `trigger.activity` 复用 `ActivityRecord#setState` 观察点，与“应用前台/离开”共用同一个系统钩子。`RESUMED` 映射为 `started`，`STOPPING`/`STOPPED` 合并为 `stopped`，`DESTROYED` 映射为 `destroyed`。
- 生命周期状态按 `ActivityRecord` 做弱引用去重，同一个状态不会重复上报；不同 Activity 分别计算。
- Activity 类名从 `ActivityRecord` 的 `mActivityComponent` 或 `info.name` 读取。ROM 字段布局不同导致读不到类名时，事件仍会发送，但 `className` 过滤不会匹配。
- `trigger.task_removed` 观察 `ActivityTaskManagerService#cleanUpRemovedTaskLocked`。该路径同时覆盖用户从最近任务滑掉和系统清理；不区分具体原因。
- 任务的应用身份从 `Task.realActivity`（ComponentName）读取，失败时回退到 `mCallingPackage`。整个过程不读取 `Intent` extras 或最近任务缩略图。
- `trigger.app_foreground_any` 使用现有的前台事件源：
  - 有可用 LSPosed 钩子时由系统侧 `ActivityRecord` 事件驱动；
  - 否则回退到无障碍窗口事件或使用情况访问轮询，与 `trigger.app_foreground` 相同。
- 前台事件只携带新的前台应用。宿主在分发前记录上一个前台应用，并把 `app.previous` 附在事件上，因此 `background` 输出的是刚刚离开的应用，而不是新应用。
- 服务重启后的第一个前台事件没有历史，`background` 不会补触发。

## 权限与执行层

- `trigger.activity`、`trigger.task_removed` 需要 LSPosed 系统钩子，声明为 XPOSED 专用。
- `trigger.app_process` 的 `package` 留空时，系统钩子会观察所有应用的进程事件；事件量可能明显高于指定包名，建议只在确实需要时使用。
- `trigger.app_foreground_any` 支持 XPOSED、Root 和普通方式；普通方式需要无障碍服务或使用情况访问权限，与 `trigger.app_foreground` 一致。
- 新增的系统钩子 family 只做只读观察，不修改系统状态：
  - `ACTIVITY`：Activity 生命周期；
  - `TASK`：最近任务移除。

## 兼容性

- Activity 状态枚举在不同 Android 版本中名称略有差异；只识别 `RESUMED`、`STOPPING`、`STOPPED`、`DESTROYED`，其他状态忽略。
- `cleanUpRemovedTaskLocked` 是 AOSP 12–15 的路径；定制 ROM 若改名或移除该方法，`trigger.task_removed` 会显示检测点不可用，而不会静默误报。
- 多用户/分身通过 `package@userId` 区分；普通前台监听只覆盖主用户。
- 事件频率可能较高（尤其是 Activity 生命周期），建议配合包名或类名过滤，避免规则被系统页面频繁触发。

## 测试

- 引擎：生命周期事件、包名与类名过滤、任务移除任意/指定包名、任意前台与离开事件的上一个应用。
- 钩子注册表：新增 family 的位值保持追加式、每个 family 至少有一个检测点、任务钩子的参数布局。
- 安装计划：Activity 与 Task family 的安装计数、原有安装顺序不变。
- 显示基线：3 个新触发器的名称与参数摘要。

# 触发器目录与能力边界

本页按能力域汇总各内置触发器的参数、语义、权限与系统限制。规则级匹配模式（`ANY`/`ALL`）、重复触发策略、多来源去重和正则过滤规则见 [`trigger-matching-and-repeat.md`](trigger-matching-and-repeat.md)。

> **通用边界**：所有应用侧监听器随触发器前台服务存活；应用被系统强行停止后不会收到广播或事件，直至用户再次打开。规则级 2 秒防抖始终生效。

---

## 1. 状态与连接（普通 API）

仅使用普通系统 API、动态广播和 `ContentObserver`，不依赖 Root / LSPosed。

| typeId | 名称 | 参数 | 主要输出 | 类型 / 说明 |
| --- | --- | --- | --- | --- |
| `trigger.wifi_status` | WiFi 开关 | `state`: `any`/`on`/`off` | `trigger.wifi.enabled`、`state` | 状态型；总开关（非连断） |
| `trigger.wifi_signal` | WiFi 信号变化 | `minLevel`: `any`/`level_zero`…`level_four` | `ssid`、`rssi`、`level` | 事件型；按等级去重；SSID 需定位权限 |
| `trigger.bluetooth_status` | 蓝牙开关 | `state`: `any`/`on`/`off` | `trigger.bluetooth.enabled`、`state` | 状态型；沿用 `BLUETOOTH_CONNECT` |
| `trigger.mobile_data_status` | 移动数据开关 | `state`: `any`/`on`/`off` | `trigger.mobile_data.enabled` | 状态型；优先 `TelephonyManager.isDataEnabled`，回退 `Settings.Global` |
| `trigger.location_status` | 定位开关 | `state`: `any`/`on`/`off` | `trigger.location.enabled` | 状态型；仅观察开关，不读取位置 |
| `trigger.dnd_status` | 免打扰开关 | `state`: `any`/`on`/`off` | `trigger.dnd.enabled` | 状态型 |
| `trigger.dark_mode_status` | 深色模式开关 | `state`: `any`/`on`/`off` | `trigger.dark_mode.enabled` | 状态型；由 configuration change 推导 |
| `trigger.power_save_status` | 省电模式开关 | `state`: `any`/`on`/`off` | `trigger.power_save.enabled` | 状态型 |
| `trigger.vpn_status` | VPN 连接状态 | `state`: `any`/`on`/`off` | VPN 状态 | 状态型；监听 `TRANSPORT_VPN`，不读配置名 |
| `trigger.usb_device` | USB 插入/拔出 | `event`: `any`/`attached`/`detached` | `usb.action`/`product`/`manufacturer` | 事件型；部分设备无产品/厂商名 |
| `trigger.screen_rotation` | 屏幕旋转 | `rotation`: `any`/0/90/180/270 | `rotation.degree`/`surface` | 事件型；默认屏幕旋转，仅角度变化时发 |

**状态型通用语义**：启动时只建立基线不补触发；仅真实变化时发事件；`ALL` 模式经 `TriggerEnvironment` 读当前状态；读取失败或无权限返回未知，不伪造 `off`。

---

## 2. 系统广播、时间与设备事件（普通 API）

全部为**事件型**（不新增权限，不依赖 Root / LSPosed）：

| typeId | 名称 | 参数 | 主要输出 / 说明 |
| --- | --- | --- | --- |
| `trigger.broadcast` | 收到广播 | `actions`、可选 `dataScheme` | 动态 `RECEIVER_EXPORTED`，同时注册无 data 与 scheme 过滤器。**无来源认证，任何应用可伪造**，UI 须保留安全提示 |
| `trigger.system_time_changed` | 系统时间/时区变更 | `event`: `any`/`date`/`time`/`timezone` | `trigger.system_time.kind`；零点也会触发 `date` |
| `trigger.next_alarm_changed` | 下一个闹钟变化 | 可选 `package` | `trigger.alarm.time`/`package`；取消时为空 |
| `trigger.time_random` | 时段内随机 | `start`、`end`、`days` | 复用 `AlarmScheduler`，跨午夜落次日；受 Doze 影响 |
| `trigger.time_fixed` | 时段内定时 | `start`、`end`、`time`、`days` | 固定时刻须在时段内，否则排程报错 |
| `trigger.tick` | 周期滴答 | `interval`: 5–86400s | 非精确闹钟，息屏/Doze 可能延后 |
| `trigger.battery_level` | 电量 | `direction`:含 `any` | `any` 为事件型（30s 冷却 + 2s 防抖）；阈值方向为状态型 |
| `trigger.battery_full` | 电池充满 | 无 | 未充满→充满边沿触发，启动已满不补发 |
| `trigger.battery_overheat` | 电池过热 | `temperature`: 30–80°C | 低于→达到阈值边沿触发；部分设备无温度字段 |
| `trigger.battery_temperature` | 电池温度变化 | `direction`、`temperature` | `any` 按温度变化去重，阈值按边沿触发 |
| `trigger.first_unlock` | 首次解锁 | 无 | 基于 `UserManager.isUserUnlocked`，启动已解锁不补发 |
| `trigger.shutdown` | 设备关闭 | 无 | 关机前可执行时间极短，长任务可能中断 |
| `trigger.storage_media` | 存储卡挂载/卸载 | `event`: `any`/`mounted`/`unmounted`/`removed` | 仅针对可移动存储 |
| `trigger.storage_low` | 存储空间不足 | `threshold`: 0–100% | 低存储广播 + 每 60s `StatFs`，低于阈值期间最多 30 分钟一次 |
| `trigger.locale_changed` | 区域设置变更 | 无 | 仅语言/区域，不含时区 |
| `trigger.package_change` | 应用安装/卸载/更新 | `event`: `any`/`added`/`removed`/`replaced` | 忽略带 `EXTRA_REPLACING` 的中间事件，更新只触发一次 |
| `trigger.wallpaper_changed` | 壁纸已更改 | 无 | 依赖 `ACTION_WALLPAPER_CHANGED`，个别 ROM 可能不发 |
| `trigger.setting_changed` | 系统设置变更 | `namespace`: `system`/`secure`/`global`；`key` | `ContentObserver` 精确匹配键名，读失败值为空 |
| `trigger.accessibility_changed` | 无障碍服务变更 | 无 | 监听 `enabled_accessibility_services` |

---

## 3. 电话、短信、通知、日历与媒体

全部为**事件型**；仅存在启用规则时注册，缺权限不注册且不绕过系统限制：

- **通话状态 & 未接来电**（`READ_PHONE_STATE`）：通话状态输出 `ringing`/`offhook`/`idle`；未接来电仅由 `ringing → idle` 边沿推断，不读通话记录（无法区分未接与拒接），双卡不区分卡槽。
- **收到短信**（`RECEIVE_SMS`）：仅读当前新短信（长短信按分片拼接，不读历史收件箱与彩信）；发送方精确匹配，正文支持包含/精确/正则（大小写不敏感，≤512 字符）。输出 `短信发送方`、`短信内容`。
- **通知收到 / 更新 / 已移除**（通知使用权）：
  - 支持应用、标题、正文、副文本、类别、渠道 ID、常驻状态及关键字匹配方式（包含/精确/正则，含 `|` 的正则无损结构化存储）。
  - 明确排除本应用自身前台通知，防止自触发循环。
  - `trigger.notification_updated` 仅在展示字段变化时触发（首次发布不算），最多跟踪 128 个通知 key。
- **媒体曲目变化**（通知使用权）：读取媒体会话元数据变化，输出 `曲目标题`、`艺术家`、`专辑`、`媒体应用`；开启不补发，不控播放。
- **日历变更**（`READ_CALENDAR`）：仅监听日历事件表增删改，不读取事件详情；受厂商日历提供方实现影响。

---

## 4. 外部入口

全部为**事件型**，受 Android 后台启动限制：

| 触发器 | typeId | 入口与安全边界 |
| --- | --- | --- |
| 收到 Intent | `trigger.intent_received` | 显式发往 `com.flowglass.demo/.system.trigger.IntentTriggerReceiver`（无隐式 filter，**不校验令牌**，任何应用/adb 可触发）。仅转发基本类型 extra（≤32 项、≤4 KiB、单值 ≤512 字符），不转发 Parcelable/FD/嵌套 Intent。输出 `Intent动作`、`Intent数据`、`额外参数` |
| HTTP 请求 | `trigger.http_request` | 默认仅监听 `127.0.0.1:8765`（选「局域网」才绑 `0.0.0.0`，Android 17+ 需本地网络权限），端口 `1024–65535`。**不校验令牌**；支持 `GET`/`POST`/`PUT`，请求体 ≤64 KiB，每来源 60 次/分；返回 `202`/`400`/`405`/`429`/`503`；不支持 keep-alive/分块/TLS。输出 `方法`、`路径`、`查询串`、`正文`、`HTTP来源` |
| 快速设置点击 | `trigger.quick_setting` | 用户手动添加「流光」磁贴后点击触发，无额外参数 |
| 接收到分享 | `trigger.share_received` | 接收 `ACTION_SEND`（`text/plain`、`image/*`），读取 `EXTRA_TEXT` / `EXTRA_STREAM` / MIME 后立即结束，不申请持久 URI 权限、不复制文件 |

---

## 5. 应用、Activity、焦点、输入法与界面元素

| typeId | 名称 | 执行层 | 核心语义与边界 |
| --- | --- | --- | --- |
| `trigger.activity` | Activity 生命周期 | LSPosed | 复用 `ActivityRecord#setState`（`started`/`stopped`/`destroyed`），按 `ActivityRecord` 弱引用去重；高频率，建议配包名/类名过滤 |
| `trigger.task_removed` | 任务移除 | LSPosed | 观察 `ActivityTaskSupervisor#onRecentTaskRemoved`（RecentTasks 回调），读取 `Task.realActivity` / `mUserId`，不读 extras/缩略图 |
| `trigger.app_foreground_any` | 任意应用前台/离开 | XPOSED / Root / 普通 | 宿主维护 `app.previous` 使 `background` 输出离开的应用；重启首事件无历史不补发 `background` |
| `trigger.app_process` | 应用进程启动/结束 | LSPosed | `package` 留空观察所有应用（事件量高，按需使用） |
| `trigger.window_focus` | 窗口焦点 | 普通（无障碍） | 过滤状态栏/导航栏/输入法，首次采样建基线 |
| `trigger.audio_focus` | 音频焦点 | LSPosed | 观察 `MediaFocusControl#request/abandonAudioFocus` |
| `trigger.ime_visibility` | 输入法显隐 | LSPosed / 普通（无障碍） | 双通道观察：LSPosed 钩子监听 `IMMS#show/hideSoftInput`、`show/hideCurrentInputLocked`、`setInputShown`、`updateSystemUiLocked`（兼容 Android 10–15 包名与字段迁移），无障碍监听 `TYPE_INPUT_METHOD` 窗口显隐并跨源去重 |
| `trigger.screen_node` | 屏幕节点匹配 | 普通（无障碍） | 只读；单次遍历上限 300 节点 / 12 层，最小间隔 400ms，同节点指纹 5s 去重 |
| `trigger.qs_tile` / `menu_action` / `shortcut` | 磁贴 / 点击界面元素 / 桌面快捷方式 | 普通（无障碍） | 共用只读点击监听按来源包区分 scope；`qs_tile` 另可由 `SystemUiHook` 提供（见 [`systemui-hooks.md`](systemui-hooks.md)） |
| `trigger.browser_url` | 浏览器地址 | 普通（无障碍） | 仅读指定浏览器活动窗口可见地址栏，同地址去重 |
| `trigger.browser_intercept` | 浏览器拦截 | 普通 | 导出无签名权限 `ACTION_VIEW/BROWSABLE` Activity，仅收 http(s)，发出事件后转发默认浏览器 |
| `trigger.dynamic_shortcut` | 动态快捷方式 | LSPosed | 观察 `ShortcutService#startShortcut` |
| `trigger.logcat` | Logcat 匹配 | Root | 正则匹配 + 可选 tag/level |

---

## 6. 按键触发器与拦截（LSPosed）

依赖 `system_server` 作用域（优先 `PhoneWindowManager#interceptKeyBeforeQueueing`，失败退回 `InputManagerService#interceptKeyBeforeDispatching`）。仅对启用规则订阅的键码装计时器（`keys` 字段为 `键码:掩码` 列表，最多 16 键；掩码：1 普通 / 2 单击 / 4 双击 / 8 三击 / 16 长按 / 32 组合键）。

| typeId | 匹配 | 输出变量 |
| --- | --- | --- |
| `trigger.key_event` | 指定键码首次 DOWN | `{按键码}`、`{按键名称}` |
| `trigger.key_advanced` | 单击 / 双击 / 三击 / 长按 | 上述 + `{手势}`、`{按压次数}` |
| `trigger.key_combine` | 两键同时按住（顺序无关；三键按住按两两上报） | `{按键码一}`、`{按键码二}` |

- **时延设置**（设置 → 系统钩子 → 按键识别，即时下发）：长按默认 500ms（200–2000ms），多击间隔默认 300ms（100–1000ms）。仅配单击抬起即发；配多击时单击需等待窗口结束；长按后不再补单击。
- **去重**：去重最近 64 条 `(deviceId, keyCode, action, downTime, eventTime)` 完全一致事件；不猜测缺失身份。
- **按键拦截**：默认关闭；开启「拦截按键」后在 `PhoneWindowManager` 前跳过原方法（退回 `InputManagerService` 时不可用）。按下瞬间无法区分长短按，短按会一并被吞。**电源键（26）禁止拦截**（编辑器与钩子双保险拒绝）。

---

## 7. 手势与返回导航（Root / LSPosed）

| typeId | 名称 | 执行层 | 说明 |
| --- | --- | --- | --- |
| `trigger.edge_gesture` | 边缘手势 | Root（+ LSPosed 可选拦截） | `segment` 将单边三等分为 `start`/`middle`/`end`（默认 `any`），输出 `gesture.segment` |
| `trigger.corner_swipe` | 角落滑动 | Root（+ LSPosed 可选拦截） | 与 `edge_gesture` 同时产生时优先调度；若角落规则执行则丢弃本次 `edge_gesture` |
| `trigger.screen_gesture` | 屏幕手势 | Root | 方向 + 最小距离 |
| `trigger.back_nav` | 返回导航 | Root | `mode`: `gesture`/`button`/`any`；`side` |
| `trigger.back_nav_start` / `back_nav_done` | 返回导航开始/完成 | LSPosed | 观察 `BackNavigationController`，`done` 携带 `triggerBack` |

- **Root 识别**：通过 `su -c "getevent -lp"` 读取坐标范围、`getevent -lt` 读取事件，仅在存在启用手势规则时启动，停用即销毁子进程；手势结束时一次性上报，适配屏幕旋转。
- **全局热区设置**（设置 → 手势 → 边缘手势）：触摸区域厚度 2%–15%（默认 6%）、长度 25%–100%（默认 100%，由中点对称缩短），同时作用于 Root 识别与系统拦截。预览浮层优先 `TYPE_ACCESSIBILITY_OVERLAY`，回退 `TYPE_APPLICATION_OVERLAY`。
- **手势拦截（区域级）**：开启「拦截手势」后，命中区域（边缘按 `segment`、角落按角落掩码）的整段 MotionEvent 在 `system_server` 被消费（同一段内方向不匹配也会被吞，fail-open 防触摸卡死）。当系统已有外来 `IInputFilter`（如 TalkBack 等声明 `canPerformGestures` 的无障碍服务所安装的 `AccessibilityInputFilter`）时，通过 `InputFilter.sendInputEvent` 链式跳过而非替换，**绝不破坏无障碍手势注入**；仅无外来 filter 时回退安装自有 `IInputFilter`。

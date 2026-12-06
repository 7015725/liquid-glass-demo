# 状态与连接触发器（A1）

本批触发器只使用应用进程内的普通系统 API、动态广播和轻量 ContentObserver，不新增 Root / LSPosed
依赖。所有触发器都随前台触发服务存活；应用被强行停止后不会收到事件。

## 触发器

| typeId | 名称 | 参数 | 主要输出 | 说明 |
|---|---|---|---|---|
| `trigger.wifi_status` | WiFi 开关 | `state`: `any` / `on` / `off` | `trigger.wifi.enabled`、`trigger.wifi.state` | WiFi 总开关，不是连接/断开 |
| `trigger.wifi_signal` | WiFi 信号变化 | `minLevel`: `any` / `level_zero`…`level_four` | `ssid`、`rssi`、`level` | 只在信号等级变化时发送；SSID 需定位权限 |
| `trigger.bluetooth_status` | 蓝牙开关 | `state`: `any` / `on` / `off` | `trigger.bluetooth.enabled`、`state` | 蓝牙总开关，不是设备连接 |
| `trigger.mobile_data_status` | 移动数据开关 | `state`: `any` / `on` / `off` | `trigger.mobile_data.enabled` | 依赖系统设置/Telephony；不同 ROM 可能有差异 |
| `trigger.location_status` | 定位开关 | `state`: `any` / `on` / `off` | `trigger.location.enabled` | 只观察总开关，不读取位置 |
| `trigger.dnd_status` | 免打扰开关 | `state`: `any` / `on` / `off` | `trigger.dnd.enabled` | 免打扰过滤模式变化 |
| `trigger.dark_mode_status` | 深色模式开关 | `state`: `any` / `on` / `off` | `trigger.dark_mode.enabled` | 由 configuration change 推导 |
| `trigger.power_save_status` | 省电模式开关 | `state`: `any` / `on` / `off` | `trigger.power_save.enabled` | 系统省电模式 |
| `trigger.usb_device` | USB 插入/拔出 | `event`: `any` / `attached` / `detached` | `usb.action`、`usb.product`、`usb.manufacturer` | 部分设备不提供产品名/厂商名 |
| `trigger.screen_rotation` | 屏幕旋转 | `rotation`: `any` / `rotation_zero` / `rotation_ninety` / `rotation_one_eighty` / `rotation_two_seventy` | `rotation.degree`、`rotation.surface` | 默认屏幕旋转，不代表应用窗口旋转 |
| `trigger.notification_updated` | 通知更新 | 复用通知过滤条件 | 原有通知字段 + `notification.updated` | 首次发布不算更新；原 `trigger.notification` 仍会收到更新 |

## 状态语义

- WiFi、蓝牙、移动数据、定位、免打扰、深色模式、省电模式是**状态型**触发器：
  - 启动时只建立基线，不补触发；
  - 状态真正变化时发送一次事件；
  - `ALL` 规则通过 `TriggerEnvironment` 读取当前状态，不依赖历史边沿；
  - 读取失败或权限不足时返回未知，不伪造 `off`。
- WiFi 信号和 USB/旋转是事件型触发器。
- WiFi 信号按信号等级去重，避免 RSSI 高频回调刷屏；输出仍保留本次 RSSI。
- 通知更新只在该通知 key 的展示字段（标题、正文、副文本、类别、渠道、常驻标记、发布时间）变化时发送；
  最多跟踪 128 个通知 key，移除时清理。

## 权限与兼容性

- `trigger.wifi_status` / `trigger.wifi_signal`：不需要额外权限；SSID 读取受定位权限限制，读不到时省略。
- `trigger.bluetooth_status`：沿用蓝牙连接触发的 `bluetooth_connect` 权限声明。
- `trigger.mobile_data_status`：优先读取 `TelephonyManager.isDataEnabled`，失败时回退到
  `Settings.Global`；部分 ROM 不提供稳定广播。
- `trigger.location_status`、`trigger.dnd_status`、`trigger.dark_mode_status`、
  `trigger.power_save_status`：不新增权限。
- `trigger.usb_device`：动态接收系统 USB 广播；产品名/厂商名可能为空。
- `trigger.screen_rotation`：读取默认显示器的旋转值；配置变化可能由其他原因触发，但只在角度变化时发送。
- `trigger.notification_updated`：需要通知使用权，沿用通知触发器权限。

## 测试

- 引擎测试覆盖状态匹配、`ALL` 实时状态、WiFi 信号最低等级、USB/旋转过滤、通知更新 kind。
- `UiCatalogTest` 会检查新 typeId 已出现在编辑器的触发器面板。
- 真机建议至少验证：WiFi 开关、蓝牙开关、移动数据、定位、免打扰、深色模式、省电模式、USB、旋转、
  通知更新；热点/手电等兼容性项目不在本批。

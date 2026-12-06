# A2 触发器：广播、时间与设备状态

本批在 A1 状态/连接触发器之后增加 6 个普通 API 触发器，不扩大 Xposed 依赖。

| typeId | 名称 | 参数 | 说明 |
|---|---|---|---|
| `trigger.broadcast` | 收到广播 | `actions`、可选 `dataScheme` | 用户指定 action；广播可被任何应用伪造 |
| `trigger.battery_temperature` | 电池温度变化 | `direction`、`temperature` | 任意变化或越过阈值 |
| `trigger.first_unlock` | 首次解锁 | 无 | 开机后第一次解锁；启动时已解锁不补触发 |
| `trigger.vpn_status` | VPN 连接状态 | `state`: any/on/off | 系统 VPN 出现或消失 |
| `trigger.time_random` | 时段内随机 | `start`、`end`、`days` | 每天在时段内随机一个时刻 |
| `trigger.time_fixed` | 时段内定时 | `start`、`end`、`time`、`days` | 固定时刻必须在时段内 |

## 实现与边界

- `trigger.broadcast` 使用动态导出接收器；`RECEIVER_EXPORTED` 是接收其他应用广播的必要条件，因此
  该触发器没有来源认证。UI 中必须保留安全提示。
- 用户广播同时注册无 data 过滤器与 data scheme 过滤器，避免带 `https://` 等 data 的广播因为
  IntentFilter 不匹配而被系统丢弃。
- `battery_temperature` 复用现有电池广播；方向为 `any` 时按温度变化去重，阈值方向按边沿触发。
- `first_unlock` 用 `UserManager.isUserUnlocked` 初始化；如果服务启动时已经解锁，不会假装首次解锁。
- `vpn_status` 通过 `ConnectivityManager` 的 `TRANSPORT_VPN` 网络回调判断；不读取 VPN 配置名。
- 时间随机/固定复用现有 AlarmScheduler，事件仍使用 `TriggerKinds.TIME` 并携带目标规则/触发器索引；
  `TriggerPlan.timeBindings` 会包含这三种时间触发器。
- 时间随机在窗口内选择目标时刻；窗口跨午夜时结束时间落在次日。
- 时间固定若配置时刻不在窗口内，排程会失败并保留现有错误处理路径。

## 兼容性

- 电池温度：部分设备不报告 `EXTRA_TEMPERATURE`，此时不会触发。
- 首次解锁：依赖 `UserManager.isUserUnlocked`；旧系统或受限 ROM 可能返回不可用。
- VPN：只识别系统活动网络上的 VPN transport，不区分应用内 VPN 或未建立活动网络的配置。
- 广播：任何应用都能发送；不要把敏感动作放在无确认的规则里。
- 时间随机：不是精确闹钟；Doze/省电策略仍可能延后。

## 测试

- 引擎：电池温度边沿、首次解锁、VPN 状态、用户广播 action/data scheme、随机/固定目标匹配。
- 调度：固定窗口和随机窗口都落在配置范围内；现有夏令时与时钟变更测试继续通过。
- 广播：用户 action 能注册接收器并输出 action/scheme/data。

# 按键触发器

三个只读触发器，由 LSPosed 系统钩子在 `system_server` 内观察按键：

| 触发器 | 匹配 | 变量 |
| --- | --- | --- |
| `trigger.key_event` | 指定键码按下（首次 DOWN） | `{按键码}`、`{按键名称}` |
| `trigger.key_advanced` | 指定键码 + 单击/双击/三击/长按 | 上面两个 + `{手势}`、`{按压次数}` |
| `trigger.key_combine` | 两个键同时按住，顺序无关 | `{按键码一}`、`{按键码二}` |

## 观察点

`PhoneWindowManager#interceptKeyBeforeQueueing` 的 after-hook，只读参数里的 `KeyEvent`；
失败时退回 `InputManagerService#interceptKeyBeforeDispatching`。两个点只装第一个成功的，
避免重复上报。

## 订阅

只为启用规则里配置的键码安装计时器。配置广播的 `keys` 字段是 `键码:掩码` 列表
（最多 16 个键）：

- 1 普通按键、2 单击、4 双击、8 三击、16 长按、32 组合键。

## 手势时延

- 只配置单击：抬起即触发。
- 配置了双击或三击：单击要等多击窗口（300 毫秒）结束。
- 长按阈值 500 毫秒；长按触发后不再补一次单击。

## 边界

- 不拦截：音量键仍会改音量，电源键仍会亮/息屏，系统原有组合键行为不变。
- 键码随 ROM 略有差异，用 `adb shell getevent -l` 或编辑器里的常用键列表确认。
- 需要 LSPosed 作用域包含 `system`；只勾选应用本身不生效。
- 三键同时按住会为每一对键各上报一次，只有规则里配置的那一对会命中。

# C2 / C3 触发器：焦点、输入法、手势与界面点击

本批继续补充系统级触发器。FlowGlass 采用自己的语义：**ShortX 只作为能力参考，不追求字段或 matcher 兼容**。系统侧能力允许受控拦截与 Binder 调用，具体边界见 `hook-write-policy.md`。

## 本批新增

| typeId | 名称 | 参数 | 执行层 |
|---|---|---|---|
| `trigger.window_focus` | 窗口焦点 | `state`: gained/lost/any；可选 `package`、`titleContains` | 普通（无障碍） |
| `trigger.audio_focus` | 音频焦点 | `state`: gained/lost/any；可选 `package` | LSPosed |
| `trigger.ime_visibility` | 输入法显示/隐藏 | `state`: shown/hidden/any；可选输入法 `package` | LSPosed |
| `trigger.screen_node` | 屏幕节点匹配 | 可选 `text`、`viewId`、`package`；`matchMode` | 普通（无障碍） |
| `trigger.logcat` | Logcat 匹配 | `pattern` 正则；可选 `tag`、`level` | Root |
| `trigger.edge_gesture` | 边缘手势 | `edge`、`segment`、`direction`、`minDistance` | Root |
| `trigger.screen_gesture` | 屏幕手势 | `direction`、`minDistance` | Root |
| `trigger.corner_swipe` | 角落滑动 | `corner`、`direction`、`minDistance` | Root |
| `trigger.back_nav` | 返回导航 | `mode`: gesture/button/any；`side` | Root |
| `trigger.qs_tile` | 快速设置磁贴 | `label`、`matchMode` | 普通（无障碍） |
| `trigger.menu_action` | 点击界面元素 | 可选 `text`、`viewId`、`package`；`matchMode` | 普通（无障碍） |
| `trigger.browser_url` | 浏览器地址 | `package`、可选 `contains`、`scheme` | 普通（无障碍） |
| `trigger.shortcut` | 桌面快捷方式 | `label`、`matchMode` | 普通（无障碍） |
| `trigger.back_nav_start` | 返回导航开始 | 无 | LSPosed |
| `trigger.back_nav_done` | 返回导航完成 | `triggerBack` | LSPosed |
| `trigger.dynamic_shortcut` | 动态快捷方式 | 可选 `package`、`shortcutId` | LSPosed |
| `trigger.browser_intercept` | 浏览器拦截 | 可选 `contains`、`scheme` | 普通 |

### 焦点与输入法

- 窗口焦点通过无障碍交互窗口列表读取，过滤状态栏、导航栏和输入法窗口；第一次采样只建立基线。
- 音频焦点观察 `MediaFocusControl#requestAudioFocus` / `abandonAudioFocus`，只读取调用包名和请求结果；共享焦点按最近一次成功请求近似。
- 输入法显隐观察 `InputMethodManagerService#showSoftInput` / `hideSoftInput`，同时声明 Android 10 旧包名与 Android 11+ 新包名。

### Root 手势

- 通过 `su -c "getevent -lp"` 读取触摸设备坐标范围，再通过 `su -c "getevent -lt"` 读取内核输入事件。
- 手势在手势结束时一次性上报，触摸移动过程不进入事件队列。
- `edge_gesture` 的 `segment` 按边缘方向把整条边三等分：左/右边缘从上到下为 `start` / `middle` / `end`，上/下边缘从左到右为 `start` / `middle` / `end`；默认 `any`（整条边），旧规则行为不变。事件同时输出 `gesture.segment`。
- 角落起点会同时产生 `corner_swipe` 和 `edge_gesture` 事件；`TriggerHost` 先调度 `corner_swipe`，如果角落规则实际执行，则同一次物理手势的 `edge_gesture` 事件被丢弃（角落规则优先）。没有角落规则命中时，边缘规则仍可工作在角落。报告顺序为 `corner_swipe` 在 `edge_gesture` 之前。
- 支持自然方向与旋转后的方向/边缘/角落判断；返回手势按左/右边缘向内滑动识别，返回键按输入设备 `KEY_BACK` 识别。
- 只有启用了手势规则的宿主才会启动 `getevent`，停止规则后立即销毁子进程。
- `边缘手势` / `角落滑动` 可开启 `拦截手势`。开启后，从所选边缘/角落开始的整段触摸会在 system_server 输入过滤器（`android.view.IInputFilter`）中被消费，底层应用和 SystemUI 都收不到。边缘规则按 `segment` 只消费所选三分之一；角落规则仍按角落掩码消费。这是**区域级**语义，不是只消费匹配方向的那一段：同一段内方向不匹配的手势也会被吞（v1 限制，方向感知回放留待后续）。
- `IInputFilter` 是 oneway 协议：`install(IInputFilterHost)`、`uninstall()`、`filterInputEvent(InputEvent, int)`。过滤器安装后系统不再自行分发设备事件，**每一条事件都必须通过 `IInputFilterHost.sendInputEvent()` 回注**；不转发即等于消费。FlowGlass 在专用线程上逐条决定，异常时 fail-open 回注，避免触摸失效。
- 系统同一时刻只允许一个 `IInputFilter`。无障碍服务只要声明了 `canPerformGestures`（TalkBack/Tasker/Eta/ShortX 常见），AOSP 就会安装 `AccessibilityInputFilter`；FlowGlass **不会替换它**，而是在 `android.view.InputFilter.sendInputEvent()` 上链式跳过命中区域的 MotionEvent。只有系统没有任何 filter 时，FlowGlass 才安装自己的 `IInputFilter` 作为回退。因此无障碍手势注入不会被拦截规则破坏。
- 输入过滤器/链式钩子只在至少一条启用的拦截规则存在时生效；所有规则关闭拦截后放行全部事件。

### 边缘手势全局设置

- `设置 → 手势 → 边缘手势` 提供两项全局参数：
  - `触摸区域厚度`：2%–15%，默认 6%。左右边缘按屏幕宽度计算，上/下边缘按屏幕高度计算。
  - `触摸区域长度`：25%–100%，默认 100%。从边缘中点向两端对称缩短，缩短后角落和状态栏附近不再参与边缘手势。
- 拖动滑杆会显示约 2.6 秒的 12 段彩色预览。预览优先使用 FlowGlass 无障碍服务的 `TYPE_ACCESSIBILITY_OVERLAY`，没有时回退到 `TYPE_APPLICATION_OVERLAY`（需要悬浮窗权限），不会使用普通应用无法添加的 `TYPE_SYSTEM_OVERLAY`。
- 两项同时作用于 Root 识别和 system_server 输入过滤器；修改后如果 system hook 代码刚更新过，需要重启一次让新协议生效。
- 滑动识别距离仍由规则级 `minDistance` 控制；关闭全部手势仍使用“自动指令”总开关。

### 无障碍点击与节点

- `qs_tile`、`menu_action`、`shortcut` 共用一个点击监听：按来源包区分 scope（SystemUI / 桌面 / 普通应用），引擎再按 label、文本、View ID、包名过滤。
- `browser_url` 只在指定浏览器包的活动窗口里查找地址栏节点；同一地址只上报一次，地址变化后才再次触发。
- `browser_intercept` 通过 exported `ACTION_VIEW/BROWSABLE` Activity 接收 http/https 链接，发出事件后转发给默认浏览器；如果系统已有默认浏览器，链接通常不会进入该 Activity。按产品决策，该 Activity **不设签名权限**，任何应用都可以调用；只接受 http(s)，并且只做“通知 + 转发”。
- `screen_node` 最多遍历 300 个节点、12 层，扫描间隔至少 400 ms，同一节点指纹 5 秒内只触发一次。
- 所有节点与点击能力都只读，不点击、不输入、不修改节点。

### 系统侧返回与快捷方式

- `back_nav_start` / `back_nav_done` 观察 `BackNavigationController.startBackNavigation` 与 `onBackNavigationDone`；done 会携带“是否真的执行返回”。
- `dynamic_shortcut` 观察 `ShortcutService.startShortcut`，扫描目标包名与 shortcutId；不同 Android 版本的重载参数顺序不同，当前实现做保守扫描。
- 这两项需要 LSPosed system_server 作用域；未加载时规则显示等待系统钩子。
- 按新的 `docs/hook-write-policy.md`，系统钩子允许受控拦截与 Binder 调用；当前这批先提供观察与身份数据，吞掉返回/触摸必须等系统侧规则配置接入。

## 边界

- `qs_tile` 基于 SystemUI 的无障碍点击事件，可能包含其他系统 UI 控件；用 label 精确过滤可降低误报。
- `menu_action` 是“点击界面元素”的通用能力，无法严格区分菜单项和普通控件。
- `shortcut` 只能看到桌面图标/快捷方式的标签，不能区分动态快捷方式和普通应用图标。
- `browser_url` 依赖浏览器暴露的可见地址栏节点；不同浏览器可能只显示域名，不显示完整 URL。
- Root 手势依赖 `getevent` 设备事件；部分 ROM 的触摸设备没有标准 ABS 范围时会显示不可用，而不会静默误报。
- `trigger.any_fact` 仍未实现：它容易破坏类型化匹配并造成规则噪声。

## 测试

- 引擎：焦点、输入法、Logcat、手势方向/边缘/角落、返回方式/侧、点击 scope、浏览器 URL 协议/域名。
- 手势分类：自然方向、横屏旋转、短距离和长按过滤。
- `getevent -lp` 解析：真实 OnePlus PJE110 输出。
- Logcat 解析：brief 格式、带空格 Tag、缺 PID、超长行。
- 真机验证（OnePlus PJE110 / Android 14）：
  - `getevent` 成功识别触摸设备，注入内核级滑动后规则触发并显示 Toast。
  - 点击蓝牙快速设置磁贴触发 `qs_tile` 规则。
  - Chrome 打开 `https://example.com` 触发 `browser_url` 规则。

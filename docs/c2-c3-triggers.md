# C2 / C3 触发器：焦点、输入法、无障碍节点与 Logcat

本批继续补充系统级触发器。原则仍然是只读观察、可降级、可解释边界；依赖 SystemUI/启动器私有路径的部分单独列出，不与本批混在一起发布。

## 本批新增

| typeId | 名称 | 参数 | 执行层 |
|---|---|---|---|
| `trigger.window_focus` | 窗口焦点 | `state`: gained/lost/any；可选 `package`、`titleContains` | 普通（无障碍） |
| `trigger.audio_focus` | 音频焦点 | `state`: gained/lost/any；可选 `package` | LSPosed |
| `trigger.ime_visibility` | 输入法显示/隐藏 | `state`: shown/hidden/any；可选输入法 `package` | LSPosed |
| `trigger.screen_node` | 屏幕节点匹配 | 可选 `text`、`viewId`、`package`；`matchMode` | 普通（无障碍） |
| `trigger.logcat` | Logcat 匹配 | `pattern` 正则；可选 `tag`、`level` | Root |

### 窗口焦点

- 通过无障碍服务的交互窗口列表读取当前焦点窗口，过滤状态栏、导航栏和输入法窗口。
- 第一次采样只建立基线，不补触发；之后包名或窗口标题变化时依次发出 `lost` / `gained`。
- 这是“应用窗口焦点”的无障碍近似，不是 WMS 内部 `mCurrentFocus`，因此不会因为同一应用内部的子窗口切换而误报所有变化。

### 音频焦点

- 观察 AOSP `MediaFocusControl#requestAudioFocus` / `abandonAudioFocus`，只读取调用包名和请求结果。
- 只有 `AUDIOFOCUS_REQUEST_GRANTED` 才记为 `gained`；新应用获得焦点时，上一个应用补发 `lost`。
- 音频焦点允许共享/延迟，本实现按“最近一次成功请求”近似；文档与 UI 均不承诺完整焦点栈。

### 输入法显示/隐藏

- 观察 `InputMethodManagerService#showSoftInput` / `hideSoftInput`，同时声明 Android 10 的旧包名与 Android 11+ 的新包名。
- 只读取 `mCurMethodId`（输入法组件）中的包名，不读取输入内容、候选词或用户按键。
- `showSoftInput` 返回 false 视为未显示；不按“键盘高度”推断，避免悬浮键盘/分屏误判。

### 屏幕节点匹配

- 基于无障碍服务的活动窗口节点树，最多遍历 300 个节点、12 层。
- 扫描间隔至少 400 ms，同一节点指纹 5 秒内只触发一次；规则文本/ID 过滤在宿主侧先做一次，引擎再校验。
- 只读取可见节点的文本、内容描述、View ID、类名和包名；不点击、不输入、不修改节点。

### Logcat 匹配

- 通过 `su -c "logcat -v brief"` 读取日志；普通应用在 Android 4.1+ 无法读取其他进程日志。
- 每秒最多处理 100 行，单行最多 4096 字符；正则、Tag、级别在引擎侧再次校验。
- Logcat 可能包含其他应用的敏感信息；该触发器只声明 Root 层，并在描述中明确提示。

## 暂缓的 C3 项

以下项目依赖 SystemUI、Launcher 或厂商私有事件流。当前模块明确不加载 SystemUI（`XposedEntry` / `Api101Entry` 直接跳过），在没有目标 ROM 真机验证前不应硬接：

| 项目 | 原因 |
|---|---|
| 边缘/屏幕/角落/返回手势 | SystemUI 手势导航入口，类名与坐标协议随版本和 ROM 变化大 |
| 任意 QS 磁贴点击 | SystemUI `QSTileImpl` 路径；现有 `trigger.quick_setting` 只覆盖流光磁贴 |
| 上下文菜单项 | 没有稳定的系统级事件；应用内菜单需要逐应用 Hook |
| 浏览器 URL 拦截 | 需要浏览器/Intent 私有 Hook，隐私边界不清 |
| 动态快捷方式 | Launcher 私有路径；不同启动器实现差异大 |
| 任意事件（any_fact） | 会破坏类型化匹配并造成规则噪声，不建议实现 |

这些项如果继续推进，建议单独建立 SystemUI 只读模块，并在至少一个 Android 12–15 真机上逐项验证安装数、事件频率与开关边界。

## 测试

- 引擎：窗口焦点状态/包名/标题、音频焦点与输入法状态、屏幕节点文本/View ID/包名、Logcat 正则/Tag/级别。
- Logcat 解析：brief 格式、带空格 Tag、缺 PID、超长行。
- 钩子注册表：AUDIO / IME family 位值、安装计数、候选参数布局。
- 显示基线：5 个新触发器的名称与参数摘要。

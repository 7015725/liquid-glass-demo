# 文档索引

Flowglass 的规范都放在这个目录。这是给人和 AI agent 共用的入口：先读仓库根的
[`AGENTS.md`](../AGENTS.md)（构建命令、红线、改动到文档的映射），再按下面的索引查具体规范。

状态说明：

- **强制** — 由单元测试断言，违反会让 CI 失败，不是建议
- **现行** — 与当前实现一致，可作为实现依据
- **快照** — 写作时锁定某个 alpha 版本；改动相关代码前先核对现状
- **历史** — 保留作设计记录，不要据此实现
- **参考** — 外部能力对照；结论可看，实现细节禁止入库

## 变量与输出

| 文档 | 内容 | 状态 |
| --- | --- | --- |
| [variables.md](variables.md) | 变量语法、作用域前缀、类型、各调用点行为、生命周期、迁移 | 现行 |
| [output-variables.md](output-variables.md) | 输出变量权威说明：五个变量域、`OutputSpec`/`OutputBinding`、命名冲突、运行期解析顺序、输出矩阵 | 现行 |
| [component-output-checklist.md](component-output-checklist.md) | 新增或修改触发器、动作、流程块时逐项确认 | 现行 |

## 任务与流程

| 文档 | 内容 | 状态 |
| --- | --- | --- |
| [task-chain.md](task-chain.md) | 任务链 v2：块控制流、指令串联、安全上限、编辑器 | 现行 |
| [task-flow.md](task-flow.md) | 任务流程 v1 设计稿，已被 task-chain 取代 | 历史 |
| [javascript-script-action.md](javascript-script-action.md) | JavaScript 动作（Rhino 1.9.2，无沙箱）的执行与结果写入 | 现行 |

## 触发器

| 文档 | 内容 | 状态 |
| --- | --- | --- |
| [trigger-matching-and-repeat.md](trigger-matching-and-repeat.md) | 规则级匹配模式（ALL/ANY）与重复触发策略、默认值、持久化字段 | 现行 |
| [status-triggers.md](status-triggers.md) | A1 状态与连接：WiFi 开关/信号、蓝牙开关等，只用普通系统 API | 现行 |
| [a2-triggers.md](a2-triggers.md) | A2 广播、电池温度、首次解锁、VPN、时段随机/定时 | 现行 |
| [system-broadcast-triggers.md](system-broadcast-triggers.md) | M1 系统事件广播：时间/时区、下一个闹钟、存储卡挂载 | 现行 |
| [c1-triggers.md](c1-triggers.md) | C1 Activity 生命周期、任务移除、任意应用前台 | 现行 |
| [c2-c3-triggers.md](c2-c3-triggers.md) | C2 焦点与输入法、C3 手势与界面点击 | 现行 |
| [key-triggers.md](key-triggers.md) | 三个按键触发器；观察与拦截（需 LSPosed 系统钩子） | 现行 |
| [phone-sms-calendar-media-triggers.md](phone-sms-calendar-media-triggers.md) | 电话、短信、日历、媒体六类触发器；通知触发器字段扩展 | 现行 |
| [external-entry-triggers.md](external-entry-triggers.md) | 外部入口：显式 Intent、本机 HTTP、快速设置磁贴、系统分享 | 现行 |

## 系统侧能力

| 文档 | 内容 | 状态 |
| --- | --- | --- |
| [hook-write-policy.md](hook-write-policy.md) | 写面规范：观察/拦截/Binder/设置写入的准入条件、禁止事项、分层、审计 | 强制 |
| [lsposed-hook-surface.md](lsposed-hook-surface.md) | 每处钩子的读写归属：哪些只观察、哪些会改写 | 强制 |
| [lsposed-readonly-events.md](lsposed-readonly-events.md) | OBSERVE 家族只读事件清单 | 快照 alpha7–alpha12 |
| [xposed-bridge.md](xposed-bridge.md) | Xposed 入口适配层：把框架回调翻译成内部事件 | 快照 alpha17 |
| [method-hooks-core.md](method-hooks-core.md) | 方法钩子规格、解析与本地存储（不含安装） | 快照 alpha19 |
| [method-hooks-channel.md](method-hooks-channel.md) | 方法钩子事件通道与安装条件、作用域 | 快照 alpha20 |
| [method-hooks-trigger.md](method-hooks-trigger.md) | 内置触发器 `trigger.method_hook` 与参数 `hook` | 快照 alpha21 |
| [root-force-stop.md](root-force-stop.md) | 唯一不经 LSPosed 的 Root 写动作 `action.force_stop` | 现行 |

## 运行时边界

| 文档 | 内容 | 状态 |
| --- | --- | --- |
| [a11y-keepalive.md](a11y-keepalive.md) | 无障碍保活：多目标选择、后端、限制 | 现行 |
| [restore-and-background-boundaries.md](restore-and-background-boundaries.md) | 恢复、后台与草稿边界；恢复不继承执行授权 | 现行 |

## 视觉

| 文档 | 内容 | 状态 |
| --- | --- | --- |
| [design-system.md](design-system.md) | 明度阶梯、圆角、强调色、玻璃、字号、图标、双 UI，以及 8 项强制执行项 | 强制 |
| [icons.md](icons.md) | 图标来源（Tabler/Lucide）、许可、新增图标要求 | 现行 |

## 发布

| 文档 | 内容 | 状态 |
| --- | --- | --- |
| [release-version-check.md](release-version-check.md) | 发布版本基线门禁：`output-metadata.json` 与 `.github/release-baseline.json` 比对 | 现行 |

## 参考

| 文档 | 内容 | 状态 |
| --- | --- | --- |
| [shortx-reference-analysis.md](shortx-reference-analysis.md) | 阶段契约、失败语义的对照分析 | 参考 ⚠️ |

> ⚠️ 该篇依据外部闭源应用的内部实现写成。只有「阶段契约 / 失败语义 / 完成≠成功」这类能力层结论可以借鉴；
> 其中任何类名、字段名、动作 ID、注册表、文件格式都禁止复制进代码、注释、测试或其它文档。

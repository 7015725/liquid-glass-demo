# 文档索引

本目录仅保留**现行有效**的工程规范（共 19 篇）。开工前先读根目录 [`AGENTS.md`](../AGENTS.md)（构建命令、红线、模拟器验证与速查映射），再按领域查阅。

> **状态**：`强制` = 由单元测试或 CI 门禁断言，违反即构建失败；`现行` = 与当前代码一致的权威规范。

## 视觉与 UI

| 文档 | 内容 | 状态 |
| --- | --- | --- |
| [design-system.md](design-system.md) | 色彩明度阶梯、圆角、强调色、玻璃特效、字号图标、Miuix/玻璃双 UI、页头、纯平设置页架构、空态与交互规范、全局浮窗与覆盖窗规范、Miuix 组件宿主与参数经验清单、强制基线 | 强制 |
| [uiux-motion.md](uiux-motion.md) | UI/UX 动效规范分册：Miuix 原生动效优先、弹窗/弹层/菜单/页面切换、动效令牌、可见性与低动效、玻璃例外与审批记录 | 现行（规范审核通过；P0/P1 已整改，静态门禁已补；待真机复审） |
| [uiux-motion-audit.md](uiux-motion-audit.md) | 动效规范审核报告：P0/P1/P2 不合规项、源码证据、解释与整改方案、整改执行记录 | 现行 |
| [icons.md](icons.md) | 图标来源（Tabler / Lucide）、许可与新增图标 `editorLabel` 要求 | 现行 |

## 变量、组件与执行

| 文档 | 内容 | 状态 |
| --- | --- | --- |
| [variables.md](variables.md) | 变量语法、作用域前缀、类型、各调用点行为、生命周期与迁移 | 现行 |
| [output-variables.md](output-variables.md) | 输出变量权威规范：变量域、`OutputSpec`/`OutputBinding`、冲突规则与解析顺序 | 现行 |
| [component-output-checklist.md](component-output-checklist.md) | 新增或修改触发器、动作、流程块时的逐项自检清单 | 现行 |
| [task-chain.md](task-chain.md) | 任务链 v2：嵌套控制流块、指令串联、执行预算与手动停止 | 现行 |
| [javascript-script-action.md](javascript-script-action.md) | JavaScript 动作（Rhino 1.9.2，无沙箱）API、模板字符串与安全边界 | 现行 |

## 触发器

| 文档 | 内容 | 状态 |
| --- | --- | --- |
| [trigger-matching-and-repeat.md](trigger-matching-and-repeat.md) | 规则级匹配模式（`ANY`/`ALL`/`NONE`）、重复触发策略（`DROP`/`QUEUE`/`RESTART`/`PARALLEL`）、多来源去重 | 现行 |
| [triggers-catalog.md](triggers-catalog.md) | 全部触发器按域目录：状态/连接、系统广播、电话短信日历媒体、外部入口、应用/界面、按键、手势与权限边界 | 现行 |

## 系统侧能力与 Hook

| 文档 | 内容 | 状态 |
| --- | --- | --- |
| [hook-write-policy.md](hook-write-policy.md) | 写面规范：观察/拦截/Binder/设置写入准入、Root `action.force_stop` 边界、分层与审计 | 强制 |
| [lsposed-hook-surface.md](lsposed-hook-surface.md) | `HookBridge` / API 102 入口、全量 Hook 注册清单、写面与 fail-open、`HookSurfaceAuditTest` | 强制 |
| [systemui-hooks.md](systemui-hooks.md) | SystemUI 独立只读钩子（`qs_tile` / `shade` / `keyguard`）线上契约与 Android 14–16 差异 | 现行 |
| [method-hooks.md](method-hooks.md) | 应用方法钩子（`trigger.app_method_call`）：解析、只读提取、Binder HMAC 通道与信任边界 | 现行 |

## 运行时边界与发布

| 文档 | 内容 | 状态 |
| --- | --- | --- |
| [a11y-keepalive.md](a11y-keepalive.md) | 独立「无障碍管理」页多目标保活：三层后端（LSPosed / 应用巡查 / Root 模块）与限制 | 现行 |
| [logging-architecture.md](logging-architecture.md) | 单总开关日志中心：SQLite 执行追踪 + 5 条异步诊断文件通道、崩溃/退出回捞、脱敏、仅存本机与流式 ZIP 导出 | 现行 |
| [restore-and-background-boundaries.md](restore-and-background-boundaries.md) | 备份恢复不继承授权、未保存草稿、后台钩子队列与 `occurredAt` 时间语义 | 现行 |
| [release-version-check.md](release-version-check.md) | 发布版本基线门禁：`output-metadata.json` 与 `.github/release-baseline.json` 比对 | 现行 |

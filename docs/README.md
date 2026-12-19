# 文档索引

本目录仅保留**现行有效**的工程规范（共 29 篇）。开工前先读根目录 [`AGENTS.md`](../AGENTS.md)（构建命令、红线、主题 Skill 路由与速查映射），再按领域查阅。

> **状态**：`强制` = 由单元测试或 CI 门禁断言，违反即构建失败；`现行` = 与当前代码一致的权威规范。

## 架构与索引

| 文档 | 内容 | 状态 |
| --- | --- | --- |
| [architecture.md](architecture.md) | 模块分层与依赖方向、启动/服务链路与持久化迁移、多主题 UX 与覆盖窗底座、四层系统能力、编码形态原则与架构清单维护、CI 与多语言边界 | 现行 |
| [architecture-index.md](architecture-index.md) | 全量包索引、组件跨层关联矩阵、LSPosed/SystemUI Hook 清单、权限反向索引、设置路由树、主题分册索引与映射表总目录；由脚本确定性渲染，**禁止手改** | 强制 · 自动生成 |

## 视觉与通用 UX 规范（跨主题）

| 文档 | 内容 | 状态 |
| --- | --- | --- |
| [design-system.md](design-system.md) | 跨主题通用设计系统：语义令牌、WCAG 对比度底线、圆角、强调色、紧凑密度、图标与按钮唯一实现、页头、纯平设置页架构、空态/表单/无障碍、覆盖窗通用契约与强制门禁基线 | 强制 |
| [uiux-motion.md](uiux-motion.md) | 跨主题通用 UI/UX 动效规范：核心原则、退场生命周期、角色矩阵、列表拖动契约、令牌、可见性与低动效门控、验收与审批记录 | 现行（规范审核通过；P0/P1 已整改，静态门禁已补；待真机全量复审） |
| [uiux-motion-audit.md](uiux-motion-audit.md) | 动效规范历史审核报告：P0/P1/P2 不合规项、源码证据、整改方案与 §5 执行台账 | 现行 |
| [icons.md](icons.md) | 图标来源（Tabler / Lucide）、许可、持久化与新增图标 `editorLabel` 要求 | 现行 |

## 主题 UX 规范（`docs/themes/`，可插拔扩展）

| 文档 | 内容 | 状态 |
| --- | --- | --- |
| [themes/README.md](themes/README.md) | 多主题 UX 架构总览、跨主题能力矩阵、**新增第 N 套主题 UX 准入规范与 Checklist** | 现行 |
| [themes/miuix.md](themes/miuix.md) | Miuix 默认主题（`0.9.5-rc05`）：Skill 强制要求、配色豁免、滚动收起顶栏、居中悬浮 Dock、原生控件与弹层、覆盖窗 `LocalNavigationEventDispatcherOwner` 宿主与参数陷阱清单 | 强制 |
| [themes/liquid-glass.md](themes/liquid-glass.md) | 液态玻璃主题：明度阶梯硬阈值、`GlassTokens`/`glassEffects` 管线与 `GLASS_FILES` 白名单、Android 8–13 分级降级、玻璃壳层控件与已登记品牌动效例外 | 强制 |
| [themes/coui.md](themes/coui.md) | COUI（ColorOS 17）主题：反转画布与 WCAG 校准色板、连续超椭圆、44×24dp 弹性开关、18dp 粗胶囊滑块、RK4 越界物理、3 通道菜单弹簧、Oplus 触感降级与 25px 毛玻璃悬浮底栏（含实底降级） | 强制 |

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
| [privileged-daemon.md](privileged-daemon.md) | 特权常驻通道（`app_process` + Shizuku 兼容契约）：二进制帧 RPC、高速截屏与输入注入、熔断与降级边界 | 现行 |
| [native-vision-input.md](native-vision-input.md) | 原生屏幕视觉引擎（多点找色、ZNCC 找图、画面静止检测）与 Linux `evdev`/`uinput` 触控桥 | 现行 |
| [extensions.md](extensions.md) | 按需签名扩展包体系（`.fgpack`）：Ed25519/SHA-256/16KB ELF 校验、只读 DCL 加载与离线 OCR/语音 SPI | 现行 |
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
| [compatibility-matrix.md](compatibility-matrix.md) | 多设备 / API 26–37 / OEM ROM 能力降级表、UI/UX 多形态规则、分层实屏验收矩阵与自动化回归入口 | 现行 |

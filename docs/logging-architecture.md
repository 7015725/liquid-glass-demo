# 日志与诊断架构（现行）

本文档描述 Flowglass 的双层日志架构、5 条异步诊断文件通道、轮转与磁盘预算、尾部读取、崩溃同步落盘、脱敏与本地存储边界、流式 ZIP 导出格式，以及日志中心双风格 UI 结构。

## 1. 双层架构概览

Flowglass 将**面向用户的结构化执行审计**与**面向排障的轻量文本诊断**解耦为两层，共用同一套 `LogSettings` 偏好存储（`flowglass_logs`）与统一脱敏内核 `TraceRedaction`：

| 层级 | 核心实现 | 存储路径 | 用途 | 清理/预算机制 |
| --- | --- | --- | --- | --- |
| 执行追踪（审计层） | `AppLogStore` + `LogDatabase` | 私有数据库 `flowglass-logs.db`（WAL） | 规则触发、条件求值、动作执行、配置变更与存储异常的结构化 `TraceEvent` | 按 `retentionDays`（默认 7 天）与 `maxRows`（默认 50,000）裁剪 |
| 诊断通道（文件层） | `DiagnosticLogStore` + `FlowLog` + `AsyncFileLogSink` | 私有目录 `files/logs/<channel>/` | 5 条按领域隔离的异步文本日志，覆盖应用调试、HTTP、脚本、方法钩子与崩溃 | 按天切分 + 单文件体积轮转（`.bak`）+ 通道保留天数 + 目录字节上限 |

- `AppRuntime` 持有进程级单例 `logStore` 与 `diagnosticLogs`。当用户开启「应用调试」通道（`debugFileLogEnabled`）时，`logStore.onAccepted` 会把通过级别过滤的审计摘要镜像写入 `app` 通道。
- 开启 `writeLogcat`（默认开启）时，`AppLogStore` 与显式请求 `mirrorLogcat = true` 的诊断写入会将截断至 800 字符的脱敏单行摘要输出至 Logcat（审计 tag 为 `FlowGlass`），便于 `adb logcat` 实时观察。

## 2. 执行追踪层（SQLite）

- **表结构与索引**：`LogDatabase`（schema v1）启用 WAL 模式，单表 `trace_events` 保存索引列（`id`、`trace_id`、`run_id`、`at_ms`、`level`、`kind`、`status`、`rule_id`、`source`、`component_type`、`message`）及完整 JSON `payload`，建有按时间、链路、规则、类型/级别的 4 个索引。
- **有界异步写入**：`AppLogStore.record(...)` 不在调用线程操作数据库，而是写入默认容量 `2,048` 的内存队列；溢出时丢弃队列中最旧记录并累加 `droppedCount()`。后台 `Dispatchers.IO` 协程以每批最多 `64` 条的非独占事务（`beginTransactionNonExclusive`）批量插入。
- **清理节奏**：启动时清理一次、每写入 `256` 条清理一次、空闲期间每 `6` 小时定时清理一次，并暴露 `flush(timeoutMs)`、`trimNow()` 与 `clear()`。存储写入失败时经 `storageFailureReported` 限频向 Logcat 报错并入队一条 `STORAGE` 追踪事件。

## 3. 五条诊断文件通道

`DiagnosticChannel` 定义 5 条目录与工作线程完全隔离的诊断通道：

| 通道 ID | 目录 | 展示名称 | 默认开关 | 默认保留天数 | 单文件上限 | 目录总预算 | 记录内容 |
| --- | --- | --- | --- | --- | --- | --- | --- |
| `app` | `files/logs/app/` | 应用调试 | 关闭 | 3 天 | 5 MiB | 20 MiB | 启动、触发器宿主、引擎边界与系统诊断（级别受审计级别映射门控） |
| `http` | `files/logs/http/` | HTTP 请求 | 关闭 | 2 天 | 5 MiB | 20 MiB | 出站 HTTP 动作、下载与入站 HTTP 触发器（末尾附 `\| HTTP_JSON=...`） |
| `script` | `files/logs/script/` | 脚本输出 | 关闭 | 3 天 | 5 MiB | 20 MiB | JavaScript 与 Java 脚本输出、执行耗时与异常 |
| `hook` | `files/logs/hook/` | 方法钩子 | 关闭 | 2 天 | 5 MiB | 20 MiB | LSPosed / 方法钩子 / SystemUI 只读诊断事件 |
| `crash` | `files/logs/crash/` | 崩溃日志 | **开启** | 14 天 | 2 MiB | 10 MiB | 未捕获异常与脚本崩溃同步落盘记录 |

- 除 `app` 通道额外受 `LogSettings.diagnosticLevel`（`TraceLevel` → `DiagnosticLevel`）过滤外，其余 4 条通道由各自布尔开关直接控制，关闭时 `FlowLog` / `DiagnosticLogStore` 快速短路返回，零磁盘写入。

## 4. `AsyncFileLogSink` 队列、轮转与容错

- **独立有界队列**：每条通道按需懒创建单一 daemon 线程 `flowglass-log-<id>`，配备容量 `4,096` 的有界队列。队满时淘汰最旧 `Record` 并递增 `droppedCount()`，确保高频日志永不阻塞主线程或触发器线程。
- **批量刷盘**：使用 8 KiB `BufferedOutputStream` + UTF-8 `OutputStreamWriter`，每积累 `64` 条或间隔 `500 ms` 刷盘一次；遇到 `ERROR` 级别记录立即刷盘。
- **Worker 容错**：单条写入或轮转发生 `Throwable` 时捕获并回调 `fallbackLog`，关闭损坏写入器并释放控制命令（`Flush` / `Clear` / `Trim`）的 `CountDownLatch`，保证工作线程不死锁也不退出。
- **日切、体积轮转与段首标记**：
  - 活跃文件按日命名为 `yyyy-MM-dd.log`。新建、轮转或清空后首行统一写入段首标记：`===== session|rotated|cleared yyyy-MM-dd HH:mm:ss | channel=<id> | version=<ver> =====`。
  - 单条写入预计超过 `maxFileBytes` 时，将当前 `.log` 原子重命名为 `yyyy-MM-dd.log.bak`（仅保留一份 `.bak`），再开启新的当日 `.log`。
- **磁盘预算裁剪**：在切日、轮转、每 60 秒节流窗口或手动 `trimNow()` 时执行：先删除早于通道 `channelRetentionDays` 的非活跃文件；若目录总字节仍超 `maxDirBytes`，按修改时间与文件名从旧到新淘汰非活跃文件。

## 5. `TailLogReader` 安全尾读（防 OOM）

- 日志查看页严禁整文件 `readLines()`。`TailLogReader.readTail` 使用 `RandomAccessFile` 从文件尾反向定位，单次最多读取 `512 KiB`（`DEFAULT_MAX_BYTES`）并保留最后 `500` 行（`DEFAULT_MAX_LINES`；UI 允许按 500 行递增展开至 `2,000` 行）。
- 当读取起点位于文件中段（`startOffset > 0`）时，丢弃首个 `\n` 之前的残片字节，避免切断 UTF-8 多字节序列或产生半行乱码。
- 逐行解析时间戳后的 `V/D/I/W/E` 级别；若行内包含 ` | HTTP_JSON=` 标记，调用 `HttpLogEntry.tryParseLine` 提取结构化字段供详情弹窗展示。

## 6. `CrashLogHandler` 崩溃同步落盘

- `CrashLogHandler.installProcessDefault(context, store)` 安装为进程默认 `Thread.UncaughtExceptionHandler`，保留并继续委派给原有的 `previous` 处理器，使用 `AtomicBoolean` 防止递归异常死循环。
- 崩溃发生时不走异步队列，而是在同步锁内直接向 `files/logs/crash/yyyy-MM-dd.log` 追加脱敏后的摘要与堆栈（堆栈上限 `12,288` 字符），并依次执行 `writer.flush()` 与 `FileDescriptor.sync()`，提高进程终止前落盘成功率。
- `FlowLog.recordCrash(...)` 亦可供关键异常捕获点主动触发同步记录。

## 7. 脱敏策略与仅存本机边界

### 7.1 写入前脱敏（`TraceRedaction`）

所有审计记录与诊断通道均在入队前完成脱敏与长度上限裁切（诊断正文 `4,096` 字符、堆栈 `8,192` 字符、HTTP 正文 `2,048` 字符）：

- **敏感键屏蔽**：匹配 `token`、`password`、`secret`、`authorization`、`cookie`、`api[-_]?key`、`clipboard.(text|content)`、`剪贴板内容`（不区分大小写）以及 `ParamEditor.TOKEN` / `sensitive = true` 参数，统一替换为 `***`。
- **URL 脱敏（`redactUrl`）**：将 URL 中 `userinfo@host` 的认证段替换为 `***@host`，将敏感 query 参数值替换为 `***`，并替换已知运行时敏感变量值。
- **头与自由文本脱敏（`redactHeaders` / `redactFreeText`）**：脱敏 `Authorization` / `Proxy-Authorization`、`Cookie` / `Set-Cookie` 及常见内联 `token/password/secret/api_key/access_token/refresh_token` 键值对。
- **HTTP 二级隐私开关（Opt-in）**：`httpLogIncludeBodyAndHeaders` 默认**关闭**。关闭时只记录方向、方法、脱敏 URL、状态码、耗时、链路 ID 与错误；显式开启后，请求/响应头与正文仍先经过 `redactHeaders` / `redactFreeText` 和 `2,048` 字符截断再落盘。

### 7.2 仅存本机（排除云备份与换机迁移）

全部日志——包括 SQLite 审计库（`flowglass-logs.db`、`-wal`、`-shm`）与 `files/logs/` 下 5 条诊断通道文件——均属于设备本地运行态敏感数据，**仅保存在本机应用私有目录**。

以下两份系统配置已显式 `<exclude>` 上述全部数据库与目录：
- `androidApp/src/main/res/xml/backup_rules.xml`（Android 11 及以下自动备份）
- `androidApp/src/main/res/xml/data_extraction_rules.xml`（Android 12+ `<cloud-backup>` 与 `<device-transfer>`）

## 8. 统一流式 ZIP 导出

- `LogExport.buildZip` 保留既有兼容性，仅输出 `logs.txt` + `logs.json`。
- 生产导出通过 `LogExportFiles.writeToStream(...)` 调用 `LogExport.writeFullZip(OutputStream, ...)`，先调用 `store.flush` 与 `diagnostics.exportFiles()`（内部 `flushAll`），再以 8 KiB 缓冲流式写入 ZIP 并逐条目计算 SHA-256：
  - `logs.txt`：当前筛选结果的可读文本导出；
  - `logs.json`：当前筛选结果的结构化 JSON 数组（上限 `50,000` 条）；
  - `channels/<channel>/<file>`：5 条诊断通道现存全部 `.log` 与 `.log.bak` 文件；
  - `meta.json`：导出时间、应用版本、Android SDK、设备型号、审计与通道开关快照、SQLite 与各通道丢弃计数，以及所有导出条目的 `path`、`bytes`、`sha256` 清单。
- **两条导出入口**：
  - **系统分享（`LogExportFiles.write`）**：写入 `cacheDir/log-exports/<name>.tmp` 后原子重命名为 `.zip`（异常时 `finally` 清理 `.tmp`，目录自动淘汰只留最近 5 份 ZIP），经固定 `FileProvider` authority `com.flowglass.demo.logfiles` 通过 `ACTION_SEND` 分享。
  - **SAF 保存到文件**：通过 `ActivityResultContracts.CreateDocument("application/zip")` 拿到目标 `Uri` 后直接流式写入 `LogExportFiles.writeToStream(...)`。

## 9. 日志中心 UI 结构

`LogCenterPage` 与 `LogChannelViewerPage` 同时支持 **Miuix** 与 **液态玻璃** 双风格，遵循 `docs/design-system.md` 强制令牌门禁（零 raw color/radius/sp/primaryIcon 违例）：

- **顶部分段切换**：使用 `GlassSegmented`（Miuix 渲染带 3dp 轨道的 `TabRow`，玻璃模式渲染胶囊分段控件）在「执行追踪」与「诊断通道」之间切换。
- **执行追踪视图**：防抖关键词搜索、`AnchoredMenu` 级别与保留天数选择、仅看触发器异常、分页加载、点击进入 `LogTraceDetailPage`（支持「复制链路」与点击单条事件复制）、分享 ZIP / SAF「保存 ZIP 到文件」；「清空日志」与「缩短保留天数」均要求二次确认，缩短确认后调用 `store.trimNow()` + `diagnostics.trimAll()`（不在 `LaunchedEffect` 中监听偏好变化自动删数据）。
- **诊断通道视图**：展示总开启数/文件数/占用体积/丢弃数状态卡、5 条通道列表（状态、文件数、体积、丢弃数、行内即时开关、点击进入 `LogChannelViewerPage`）、HTTP 头/正文二级隐私开关、批量导出与清空所有通道确认弹窗。
- **单通道查看页（`LogChannelViewerPage`）**：后台 IO 尾部加载、按需展开更早行、关键词搜索、刷新、复制全部可见行、点击行弹出详情弹窗（HTTP 条目结构化展示并支持「复制此行」）、丢弃计数显示、通道开关与清空该通道二次确认。

## 10. 与其它子系统的边界

- **与 `RunLog` 指令执行历史**：`RunLog` 属于规则近期运行摘要，独立于日志中心；清空执行追踪或诊断通道不会清空 `RunLog`。
- **与 `LogcatSource` 触发器**：`LogcatSource` 仅读取系统实时 Logcat 流用于规则触发匹配，不依赖也不写入 `files/logs/`。
- **与 LSPosed Hook 写面**：`hook` 诊断通道仅记录应用侧收到的只读事件与诊断状态，不改变 `docs/hook-write-policy.md` 与 `HookSurfaceAuditTest` 锁定的系统侧写面边界。

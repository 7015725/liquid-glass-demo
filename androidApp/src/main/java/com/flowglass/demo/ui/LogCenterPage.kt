package com.flowglass.demo.ui

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.flowglass.demo.liquid.LiquidToggle
import com.flowglass.demo.system.log.AppLogStore
import com.flowglass.demo.system.log.ChannelStatus
import com.flowglass.demo.system.log.DiagnosticChannel
import com.flowglass.demo.system.log.DiagnosticLogStore
import com.flowglass.demo.system.log.LogExport
import com.flowglass.demo.system.log.LogExportFiles
import com.flowglass.demo.system.log.LogFilter
import com.flowglass.demo.system.log.LogSettings
import com.flowglass.engine.log.TraceEvent
import com.flowglass.engine.log.TraceKind
import com.flowglass.engine.log.TraceLevel
import com.flowglass.engine.log.TraceStatus
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.kyant.shapes.Capsule
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private const val PAGE_SIZE = 100

private val TRIGGER_KINDS = setOf(TraceKind.EVENT, TraceKind.MATCH, TraceKind.CONDITION)
private val TRIGGER_FAILURES = setOf(TraceStatus.FAILURE)

private data class LogResults(
    val filter: LogFilter,
    val generation: Int,
    val rows: List<TraceEvent>,
    val total: Int,
)

/** Full structured log view; reached from Settings -> 日志记录 and the overview card. */
@Composable
internal fun LogCenterPage(
    store: AppLogStore,
    state: AppState,
    onBack: (() -> Unit)? = null,
    // A query seam so the paging cases can hold one page open while the filter changes; the
    // defaults are the production store, unchanged.
    queryLogs: suspend (LogFilter) -> List<TraceEvent> = { query ->
        withContext(Dispatchers.IO) { store.query(query) }
    },
    countLogs: (LogFilter) -> Int = { store.count(it) },
    pageSize: Int = PAGE_SIZE,
    levelPicker: @Composable (TraceLevel, (TraceLevel) -> Unit) -> Unit =
        { level, onSelect -> LogLevelPicker(level, onSelect) },
    retentionPicker: @Composable (Int, (Int) -> Unit) -> Unit =
        { days, onSelect -> LogRetentionPicker(days, onSelect) },
    exportFile: (Context, List<TraceEvent>, LogFilter) -> Uri =
        { ctx, events, filter -> LogExportFiles.write(ctx, events, filter) },
    diagnostics: DiagnosticLogStore? = null,
) {
    val context = LocalContext.current
    val settings = remember { LogSettings(context) }
    val scope = rememberCoroutineScope()
    var activeTab by remember { mutableIntStateOf(0) }
    var activeChannel by remember { mutableStateOf<DiagnosticChannel?>(null) }
    var auditEnabled by remember { mutableStateOf(settings.enabled) }
    var auditLevel by remember { mutableStateOf(settings.level) }
    var retentionDays by remember { mutableIntStateOf(settings.retentionDays) }
    var filter by remember { mutableStateOf(LogFilter(limit = pageSize, minLevel = settings.level)) }
    var search by remember { mutableStateOf("") }
    var results by remember { mutableStateOf<LogResults?>(null) }
    var pagingFrom by remember { mutableStateOf<LogResults?>(null) }
    var refresh by remember { mutableIntStateOf(0) }
    var diagRefresh by remember { mutableIntStateOf(0) }
    var raw by remember { mutableStateOf(settings.includeRawEvents) }
    var detailTraceId by remember { mutableStateOf<String?>(null) }
    var exporting by remember { mutableStateOf(false) }
    var confirmClearAudit by remember { mutableStateOf(false) }
    var confirmClearAllChannels by remember { mutableStateOf(false) }
    var pendingShorterRetention by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    var channelEnabled by remember {
        mutableStateOf(DiagnosticChannel.entries.associateWith { settings.isChannelEnabled(it) })
    }
    var httpIncludeBody by remember { mutableStateOf(settings.httpLogIncludeBodyAndHeaders) }
    var channelStatuses by remember { mutableStateOf<List<ChannelStatus>>(emptyList()) }
    var pendingSafFilter by remember { mutableStateOf<LogFilter?>(null) }
    var pendingSafTotal by remember { mutableIntStateOf(LogExport.MAX_ROWS) }

    fun isCurrent(page: LogResults): Boolean =
        results === page && page.filter == filter && page.generation == refresh

    // A new search invalidates visible results immediately, even while the query is debounced.
    fun currentCompletedResults(): LogResults? =
        results?.takeIf { isCurrent(it) && it.filter.search == search }

    suspend fun collectExportEvents(exportFilter: LogFilter, maxCount: Int): List<TraceEvent> {
        val rows = mutableListOf<TraceEvent>()
        var offset = 0
        val cap = minOf(maxCount.coerceAtLeast(0), LogExport.MAX_ROWS)
        while (rows.size < cap) {
            val page = queryLogs(exportFilter.copy(offset = offset, limit = 500))
            if (page.isEmpty()) break
            rows += page
            offset += page.size
            if (rows.size >= cap) break
        }
        return rows
    }

    val saveZipLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/zip"),
    ) { uri ->
        val exportFilter = pendingSafFilter ?: filter
        val exportLimit = pendingSafTotal
        pendingSafFilter = null
        if (uri == null || exporting) return@rememberLauncherForActivityResult
        exporting = true
        scope.launch {
            try {
                val events = withContext(Dispatchers.IO) {
                    collectExportEvents(exportFilter, exportLimit)
                }
                withContext(Dispatchers.IO) {
                    val resolvedDiagnostics = diagnostics
                        ?: runCatching { AppRuntime.of(context).diagnosticLogs }.getOrNull()
                    val out = context.contentResolver.openOutputStream(uri)
                        ?: throw IllegalStateException("无法打开目标文件")
                    out.use { stream ->
                        LogExportFiles.writeToStream(
                            context = context,
                            output = stream,
                            events = events,
                            filter = exportFilter,
                            diagnostics = resolvedDiagnostics,
                            store = store,
                        )
                    }
                }
                Toast.makeText(context, "已保存日志 ZIP", Toast.LENGTH_SHORT).show()
            } catch (t: Throwable) {
                Toast.makeText(
                    context,
                    "保存失败：${t.message ?: t.javaClass.simpleName}",
                    Toast.LENGTH_SHORT,
                ).show()
            } finally {
                exporting = false
            }
        }
    }

    fun launchExport(exportFilter: LogFilter, totalRows: Int) {
        if (exporting) return
        exporting = true
        scope.launch {
            try {
                val events = withContext(Dispatchers.IO) {
                    collectExportEvents(exportFilter, totalRows)
                }
                val uri = withContext(Dispatchers.IO) {
                    exportFile(context, events, exportFilter)
                }
                val send = Intent(Intent.ACTION_SEND).apply {
                    type = "application/zip"
                    putExtra(Intent.EXTRA_STREAM, uri)
                    clipData = ClipData.newUri(context.contentResolver, "日志导出", uri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                context.startActivity(Intent.createChooser(send, "导出日志"))
            } catch (t: Throwable) {
                Toast.makeText(
                    context,
                    "导出失败：${t.message ?: t.javaClass.simpleName}",
                    Toast.LENGTH_SHORT,
                ).show()
            } finally {
                exporting = false
            }
        }
    }

    fun exportLogs() {
        // An already dispatched click can outlive the enabled row. Re-read the live snapshot.
        val completed = currentCompletedResults() ?: return
        launchExport(completed.filter, completed.total)
    }

    fun launchSafExportForCurrentTab() {
        if (exporting) return
        val completed = currentCompletedResults()
        if (activeTab == 0 && completed == null) return
        pendingSafFilter = completed?.filter ?: filter
        pendingSafTotal = completed?.total ?: LogExport.MAX_ROWS
        saveZipLauncher.launch(LogExport.fileName(System.currentTimeMillis()))
    }

    fun exportLogsFromDiagnosticsTab() {
        val completed = currentCompletedResults()
        launchExport(completed?.filter ?: filter, completed?.total ?: LogExport.MAX_ROWS)
    }

    fun toggleChannel(channel: DiagnosticChannel, next: Boolean) {
        val old = channelEnabled[channel] ?: settings.isChannelEnabled(channel)
        if (old == next) return
        channelEnabled = channelEnabled + (channel to next)
        settings.setChannelEnabled(channel, next)
        store.recordConfig(channel.title, old, next)
        diagRefresh++
    }

    fun toggleHttpBody(next: Boolean) {
        val old = httpIncludeBody
        if (old == next) return
        httpIncludeBody = next
        settings.httpLogIncludeBodyAndHeaders = next
        store.recordConfig("HTTP请求头与正文", old, next)
    }

    val firstPage = filter
    val generation = refresh
    LaunchedEffect(firstPage, generation) {
        val result = queryLogs(firstPage)
        val count = withContext(Dispatchers.IO) { countLogs(firstPage) }
        if (firstPage == filter && generation == refresh) {
            results = LogResults(firstPage, generation, result, count)
        }
    }

    // Avoid querying SQLite on every keystroke; the field stays responsive while debounce runs.
    LaunchedEffect(search) {
        delay(250)
        if (filter.search != search) {
            filter = filter.copy(search = search, offset = 0)
            refresh++
        }
    }

    LaunchedEffect(activeTab, activeChannel, diagRefresh) {
        if (activeTab == 1 && activeChannel == null) {
            channelEnabled = DiagnosticChannel.entries.associateWith { settings.isChannelEnabled(it) }
            httpIncludeBody = settings.httpLogIncludeBodyAndHeaders
            channelStatuses = withContext(Dispatchers.IO) {
                diagnostics?.channelStatuses() ?: DiagnosticChannel.entries.map { ch ->
                    ChannelStatus(
                        channel = ch,
                        enabled = settings.isChannelEnabled(ch),
                        fileCount = 0,
                        totalBytes = 0L,
                        droppedCount = 0L,
                        activeFile = File(ch.dirName, "empty.log"),
                    )
                }
            }
        }
    }

    val traceId = detailTraceId
    if (traceId != null) {
        LogTraceDetailPage(store, traceId) { detailTraceId = null }
        return
    }

    val selectedChannel = activeChannel
    if (selectedChannel != null && diagnostics != null) {
        LogChannelViewerPage(
            channel = selectedChannel,
            diagnostics = diagnostics,
            settings = settings,
            onConfigChange = { key, oldVal, newVal -> store.recordConfig(key, oldVal, newVal) },
            onBack = {
                activeChannel = null
                diagRefresh++
            },
        )
        return
    }

    val tabBackdrop = LocalGlassBackdrop.current ?: rememberLayerBackdrop()
    Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
        GlassSegmented(
            options = listOf("执行追踪", "诊断通道"),
            selected = activeTab,
            backdrop = tabBackdrop,
            modifier = Modifier.testTag("log-center-tabs"),
            onSelect = { activeTab = it },
        )
    }

    var k = 0
    if (activeTab == 0) {
        val visibleResults = currentCompletedResults()
        val rows = visibleResults?.rows.orEmpty()
        val total = visibleResults?.total
        val loadingMore = visibleResults != null && pagingFrom === visibleResults
        val dropped = store.droppedCount()
        val loadStateLabel = when {
            total == null -> "查询中"
            rows.size < total -> "已加载 ${rows.size}"
            else -> "全部已加载"
        }
        val traceSummary = buildList {
            add(if (auditEnabled) "记录中" else "已关闭")
            add("保留 $retentionDays 天")
            add("级别 ${auditLevel.name}")
            if (dropped > 0L) add("已丢弃 $dropped 条")
        }.joinToString(" · ")

        GroupTitle("筛选", k++)
        GroupCard(k++) {
            ListRow(
                Row1(
                    Ic.Timer,
                    "${total?.toString() ?: "—"} 条匹配日志",
                    value = loadStateLabel,
                    sub = traceSummary,
                    valueColor = if (auditEnabled) C.GoodText else C.Muted,
                ),
                true,
            )
            LogSearchField(search) { search = it }
            levelPicker(auditLevel) { next ->
                val old = auditLevel
                // Record before lowering the accepted level, otherwise the CONFIG trace
                // itself can be filtered out by the new threshold.
                store.recordConfig("日志级别", old.name, next.name)
                auditLevel = next
                settings.level = next
                filter = filter.copy(minLevel = next, offset = 0)
                refresh++
            }
            val triggerFailuresOnly =
                filter.kinds == TRIGGER_KINDS && filter.statuses == TRIGGER_FAILURES
            ListRow(
                Row1(
                    Ic.Info,
                    "只看触发器异常",
                    if (triggerFailuresOnly) "已开启" else null,
                    sub = "仅显示触发、匹配、条件中的失败记录",
                    onClick = {
                        filter = if (triggerFailuresOnly) {
                            filter.copy(kinds = emptySet(), statuses = emptySet(), offset = 0)
                        } else {
                            filter.copy(
                                kinds = TRIGGER_KINDS,
                                statuses = TRIGGER_FAILURES,
                                offset = 0,
                            )
                        }
                        refresh++
                    },
                ),
                false,
            )
        }

        GroupTitle("记录策略", k++)
        GroupCard(k++) { bd ->
            ListRow(
                Row1(Ic.Timer, "启用日志记录", sub = "关闭后只保留已有日志"),
                true,
            ) {
                LiquidToggle({ auditEnabled }, { next ->
                    val old = auditEnabled
                    // Disabling is recorded before the sink starts rejecting every new event.
                    if (old && !next) store.recordConfig("启用日志记录", old, next)
                    auditEnabled = next
                    settings.enabled = next
                    if (!old && next) store.recordConfig("启用日志记录", old, next)
                    refresh++
                }, bd, label = "启用日志记录")
            }
            retentionPicker(retentionDays) { next ->
                val old = retentionDays
                if (next < old) {
                    pendingShorterRetention = old to next
                } else {
                    retentionDays = next
                    settings.retentionDays = next
                    store.recordConfig("保留天数", old, next)
                    refresh++
                }
            }
            ListRow(
                Row1(
                    Ic.Message,
                    "记录事件正文",
                    sub = "通知、短信、HTTP 等原文；token/密码仍会脱敏",
                ),
                true,
            ) {
                LiquidToggle({ raw }, { next ->
                    val old = settings.includeRawEvents
                    raw = next
                    settings.includeRawEvents = next
                    store.recordConfig("记录事件正文", old, next)
                }, bd, label = "记录事件正文")
            }
            ListRow(
                Row1(
                    Ic.Share,
                    "导出日志",
                    sub = when {
                        visibleResults == null -> "查询完成后可导出"
                        exporting -> "正在生成 ZIP…"
                        else -> "分享当前筛选与全部诊断通道（ZIP：logs.txt + logs.json + channels/* + meta.json）"
                    },
                    onClick = if (visibleResults == null || exporting) null else ::exportLogs,
                ),
                true,
            )
            ListRow(
                Row1(
                    Ic.Archive,
                    "保存 ZIP 到文件",
                    sub = when {
                        visibleResults == null -> "查询完成后可保存"
                        exporting -> "正在保存 ZIP…"
                        else -> "通过系统文件选择器将全量日志 ZIP 保存到本机"
                    },
                    onClick = if (visibleResults == null || exporting) null else ::launchSafExportForCurrentTab,
                ),
                true,
            )
            ListRow(
                Row1(
                    Ic.Trash,
                    "清空日志",
                    sub = "只清空执行追踪日志，不影响指令执行历史与诊断通道",
                    onClick = { confirmClearAudit = true },
                ),
                false,
            )
        }

        GroupTitle("日志结果", k++)
        GroupCard(k++) {
            if (visibleResults == null) {
                EmptyState(Ic.Timer, "正在加载日志…", "正在查询当前筛选。")
            } else if (rows.isEmpty()) {
                EmptyState(
                    Ic.Info,
                    "暂无日志",
                    if (search.isNotBlank()) "没有匹配「$search」的日志。" else "触发器或手动运行后，这里会出现完整链路。",
                )
            } else {
                rows.forEachIndexed { index, event ->
                    LogRow(
                        event,
                        expanded = false,
                        onClick = { detailTraceId = event.traceId },
                    )
                    if (index < rows.lastIndex) LogDivider()
                }
            }
        }
        if (visibleResults != null && total != null && rows.size < total) {
            Spacer(Modifier.height(10.dp))
            EditorPill(
                if (loadingMore) "正在加载…" else "加载更多（已显示 ${rows.size} / $total）",
                "加载更多日志",
            ) {
                if (!isCurrent(visibleResults) || pagingFrom === visibleResults) return@EditorPill
                val pageFilter = visibleResults.filter.copy(offset = visibleResults.rows.size)
                pagingFrom = visibleResults
                scope.launch {
                    try {
                        val more = queryLogs(pageFilter)
                        // Snapshot identity also pins the cursor to the rows that requested this page.
                        if (isCurrent(visibleResults)) {
                            results = visibleResults.copy(rows = visibleResults.rows + more)
                        }
                    } finally {
                        if (pagingFrom === visibleResults) pagingFrom = null
                    }
                }
            }
        }
        NoteCard(k++, "执行追踪（SQLite）与诊断通道文件均仅保存在本机应用私有目录，不随系统云备份或换机迁移。")
    } else {
        val enabledCount = channelEnabled.values.count { it }
        val totalFiles = channelStatuses.sumOf { it.fileCount }
        val totalBytes = channelStatuses.sumOf { it.totalBytes }
        val totalDropped = channelStatuses.sumOf { it.droppedCount }
        val diagSummary = buildList {
            add("共 $totalFiles 个文件")
            add("占用 ${formatLogBytes(totalBytes)}")
            if (totalDropped > 0L) add("已丢弃 $totalDropped 条")
            add("仅存本机")
        }.joinToString(" · ")

        GroupTitle("通道列表", k++)
        GroupCard(k++) { bd ->
            ListRow(
                Row1(
                    Ic.Layers,
                    "$enabledCount/${DiagnosticChannel.entries.size} 个通道已开启",
                    value = if (enabledCount > 0) "运行中" else "未开启",
                    sub = diagSummary,
                    valueColor = if (enabledCount > 0) C.GoodText else C.Muted,
                ),
                true,
            )
            DiagnosticChannel.entries.forEachIndexed { index, channel ->
                val st = channelStatuses.firstOrNull { it.channel == channel }
                val isOn = channelEnabled[channel] ?: settings.isChannelEnabled(channel)
                val statusLabel = if (isOn) "已开启" else "已关闭"
                val fileCount = st?.fileCount ?: 0
                val bytesText = formatLogBytes(st?.totalBytes ?: 0L)
                val dropText = st?.droppedCount?.takeIf { it > 0L }?.let { " · 已丢弃 $it 条" }.orEmpty()
                val summary = "$statusLabel · $fileCount 个文件 · $bytesText$dropText\n${channel.subtitle}"
                ListRow(
                    Row1(
                        channel.icon(),
                        channel.title,
                        sub = summary,
                        onClick = if (diagnostics != null) ({ activeChannel = channel }) else null,
                    ),
                    divider = index < DiagnosticChannel.entries.lastIndex,
                ) {
                    LiquidToggle(
                        selected = { isOn },
                        onSelect = { next -> toggleChannel(channel, next) },
                        backdrop = bd,
                        label = "启用${channel.title}",
                    )
                }
            }
        }

        GroupTitle("隐私与维护", k++)
        GroupCard(k++) { bd ->
            ListRow(
                Row1(
                    Ic.Message,
                    "记录 HTTP 请求头与正文",
                    sub = "隐私提示：可能包含业务请求与响应内容；默认关闭，开启后仍对凭据与敏感键脱敏",
                    onClick = { toggleHttpBody(!httpIncludeBody) },
                ),
                true,
            ) {
                LiquidToggle(
                    selected = { httpIncludeBody },
                    onSelect = ::toggleHttpBody,
                    backdrop = bd,
                    label = "记录 HTTP 请求头与正文",
                )
            }
            ListRow(
                Row1(
                    Ic.Share,
                    "导出日志",
                    sub = if (exporting) "正在生成 ZIP…" else "分享执行追踪与全部诊断通道 ZIP",
                    onClick = if (exporting) null else ::exportLogsFromDiagnosticsTab,
                ),
                true,
            )
            ListRow(
                Row1(
                    Ic.Archive,
                    "保存 ZIP 到文件",
                    sub = if (exporting) "正在保存 ZIP…" else "通过系统文件选择器将全量日志 ZIP 保存到本机",
                    onClick = if (exporting) null else ::launchSafExportForCurrentTab,
                ),
                true,
            )
            ListRow(
                Row1(
                    Ic.Trash,
                    "清空所有诊断通道",
                    sub = "清空 5 条诊断通道文件并写入新段首，不影响执行追踪",
                    onClick = if (diagnostics != null) ({ confirmClearAllChannels = true }) else null,
                ),
                false,
            )
        }

        NoteCard(
            k++,
            "全部日志（SQLite 执行追踪与 5 条诊断通道文件）仅保存在本机应用私有目录（files/logs/），不随系统云备份或换机迁移。各通道按天轮转、单文件上限 5 MiB（崩溃 2 MiB）并保留 .bak，超出目录预算自动淘汰旧文件；HTTP/脚本/参数在写入前脱敏；Logcat 触发器仅监听实时系统日志流，与此处的诊断文件相互独立。",
        )
    }

    if (onBack != null) {
        Spacer(Modifier.height(10.dp))
        PrimaryButton("返回", Ic.Back, onBack)
    }

    if (confirmClearAudit) {
        LogConfirmDialog(
            title = "清空执行追踪日志？",
            body = "会清空本地 SQLite 中的全部执行追踪记录，不影响指令执行历史与诊断通道文件。此操作无法撤销。",
            confirmLabel = "确认清空",
            destructive = true,
            onDismiss = { confirmClearAudit = false },
            onConfirm = {
                confirmClearAudit = false
                store.clear()
                refresh++
            },
        )
    }

    if (confirmClearAllChannels) {
        LogConfirmDialog(
            title = "清空所有诊断通道？",
            body = "会清空 5 条诊断通道的全部日志文件并写入新的段首标记，不影响执行追踪。此操作无法撤销。",
            confirmLabel = "确认清空",
            destructive = true,
            onDismiss = { confirmClearAllChannels = false },
            onConfirm = {
                confirmClearAllChannels = false
                scope.launch {
                    withContext(Dispatchers.IO) { diagnostics?.clearAll() }
                    diagRefresh++
                }
            },
        )
    }

    pendingShorterRetention?.let { (oldDays, nextDays) ->
        LogConfirmDialog(
            title = "缩短保留天数？",
            body = "保留天数将从 $oldDays 天缩短到 $nextDays 天。确认后会立即清理超期的执行追踪记录与过期诊断日志文件，且无法撤销。",
            confirmLabel = "确认缩短",
            destructive = true,
            onDismiss = { pendingShorterRetention = null },
            onConfirm = {
                pendingShorterRetention = null
                retentionDays = nextDays
                settings.retentionDays = nextDays
                store.recordConfig("保留天数", oldDays, nextDays)
                scope.launch {
                    withContext(Dispatchers.IO) {
                        store.trimNow()
                        diagnostics?.trimAll()
                    }
                    refresh++
                    diagRefresh++
                }
            },
        )
    }
}

@Composable
private fun LogLevelPicker(
    current: TraceLevel,
    onSelect: (TraceLevel) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    var anchor by remember { mutableStateOf<Rect?>(null) }
    Box(
        Modifier.onGloballyPositioned {
            val bounds = it.boundsInWindow()
            if (anchor != bounds) anchor = bounds
        },
    ) {
        ListRow(
            Row1(
                Ic.Search,
                "级别",
                current.logLabel(),
                sub = "点按选择最低日志级别",
                onClick = { open = true },
            ),
            true,
        )
    }
    if (open) {
        AnchoredMenu(
            anchor = anchor,
            onDismiss = { open = false },
            items = TraceLevel.entries.map { level ->
                MenuItemSpec(
                    label = (if (level == current) "✓ " else "") + level.logLabel(),
                    icon = if (level == current) Ic.Check else null,
                ) {
                    open = false
                    onSelect(level)
                }
            },
        )
    }
}

@Composable
private fun LogRetentionPicker(
    current: Int,
    onSelect: (Int) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    var anchor by remember { mutableStateOf<Rect?>(null) }
    Box(
        Modifier.onGloballyPositioned {
            val bounds = it.boundsInWindow()
            if (anchor != bounds) anchor = bounds
        },
    ) {
        ListRow(
            Row1(
                Ic.Timer,
                "保留天数",
                "$current 天",
                sub = "到期后自动清理；点按选择保留时长",
                onClick = { open = true },
            ),
            true,
        )
    }
    if (open) {
        AnchoredMenu(
            anchor = anchor,
            onDismiss = { open = false },
            items = logRetentionOptions(current).map { days ->
                MenuItemSpec(
                    label = (if (days == current) "✓ " else "") + "$days 天",
                    icon = if (days == current) Ic.Check else null,
                ) {
                    open = false
                    onSelect(days)
                }
            },
        )
    }
}

@Composable
internal fun LogSearchField(
    value: String,
    placeholder: String = "搜索消息、参数、规则或 trace",
    onValueChange: (String) -> Unit,
) {
    if (AppStyle.current == UiStyle.MIUIX) {
        MiuixTextField(
            value, onValueChange,
            Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp).testTag("log-search"),
            singleLine = true,
            placeholder = placeholder,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            leadingIcon = { LineIcon(Ic.Search, C.Muted, 20.dp) },
            trailingIcon = if (value.isNotEmpty()) {
                {
                    Box(
                        Modifier.size(24.dp).clip(Capsule()).background(C.Tonal).pressable(0.92f) { onValueChange("") },
                        contentAlignment = Alignment.Center,
                    ) { LineIcon(Ic.Close, C.OnSurfaceVar, 16.dp) }
                }
            } else {
                null
            },
        )
        return
    }
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp)
            .heightIn(min = 46.dp).clip(Capsule()).background(C.Field).padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        LineIcon(Ic.Search, C.Muted, 18.dp)
        Box(Modifier.weight(1f).padding(horizontal = 8.dp)) {
            if (value.isEmpty()) T(placeholder, Type.BodySm, color = C.Muted)
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = true,
                textStyle = TextStyle(color = C.OnSurface, fontSize = Type.BodySm),
                cursorBrush = SolidColor(C.Primary),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                modifier = Modifier.fillMaxWidth().testTag("log-search"),
            )
        }
        if (value.isNotEmpty()) {
            Box(
                Modifier.width(30.dp).height(30.dp).clip(Capsule()).background(C.Tonal)
                    .pressable(0.92f) { onValueChange("") },
                contentAlignment = Alignment.Center,
            ) { LineIcon(Ic.Close, C.OnSurfaceVar, 15.dp) }
        }
    }
}

@Composable
private fun LogTraceDetailPage(store: AppLogStore, traceId: String, onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    val context = LocalContext.current
    var events by remember(traceId) { mutableStateOf(emptyList<TraceEvent>()) }
    var loaded by remember(traceId) { mutableStateOf(false) }

    LaunchedEffect(traceId) {
        events = withContext(Dispatchers.IO) {
            store.query(LogFilter(traceId = traceId, minLevel = TraceLevel.TRACE, limit = 500))
                .sortedBy { it.atEpochMs }
        }
        loaded = true
    }

    var k = 0
    val first = events.firstOrNull()
    val traceDetailSub = listOf(
        "trace ${traceId.take(8)}",
        first?.ruleName ?: first?.source ?: "系统",
        first?.kind?.name ?: "等待记录",
    ).joinToString(" · ")

    GroupTitle("链路详情", k++)
    GroupCard(k++) {
        ListRow(
            Row1(
                Ic.Timer,
                "${events.size} 个事件",
                sub = traceDetailSub,
            ),
            false,
        )
    }

    GroupTitle("时间线", k++)
    GroupCard(k++) {
        when {
            !loaded -> Box(Modifier.fillMaxWidth().padding(18.dp)) { T("正在读取…", Type.Label, color = C.Muted) }
            events.isEmpty() -> EmptyState(Ic.Info, "没有找到该链路", "日志可能已被清理。")
            else -> events.forEachIndexed { index, event ->
                LogRow(
                    event,
                    expanded = true,
                    onClick = {
                        copyTextToClipboard(context, "追踪事件", formatSingleTraceEvent(event))
                    },
                )
                if (index < events.lastIndex) LogDivider()
            }
        }
    }

    if (events.isNotEmpty()) {
        Box(Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
            EditorPill("复制链路", "复制链路") {
                copyTextToClipboard(context, "链路 $traceId", formatTraceEventsForCopy(traceId, events))
            }
        }
    }

    Box(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
        PrimaryButton("返回日志列表", Ic.Back, onBack, Modifier.fillMaxWidth())
    }
}

private fun formatSingleTraceEvent(event: TraceEvent): String {
    val time = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).format(Date(event.atEpochMs))
    return buildString {
        append('[').append(time).append("] ")
        append(event.level.name).append(' ').append(event.kind.name).append('/').append(event.status.name)
        append(' ').append(event.ruleName ?: event.componentTypeId ?: event.source ?: "系统")
        append(" trace=").append(event.traceId)
        if (event.message.isNotBlank()) append('\n').append(event.message)
        if (event.detail.isNotBlank() && event.detail != event.message) append('\n').append(event.detail)
        if (event.eventData.isNotEmpty()) append("\n事件：").append(event.eventData)
        if (event.params.isNotEmpty()) append("\n参数：").append(event.params)
        if (event.outputs.isNotEmpty()) append("\n输出：").append(event.outputs)
        if (!event.errorCode.isNullOrBlank()) append("\n错误：").append(event.errorCode)
        if (!event.errorStack.isNullOrBlank()) append('\n').append(event.errorStack)
    }
}

private fun formatTraceEventsForCopy(traceId: String, events: List<TraceEvent>): String = buildString {
    appendLine("Flowglass 执行链路 trace=$traceId（共 ${events.size} 个事件）")
    events.forEach { event ->
        appendLine()
        appendLine(formatSingleTraceEvent(event))
    }
}.trimEnd()

@Composable
private fun LogRow(event: TraceEvent, expanded: Boolean, onClick: (() -> Unit)?) {
    val time = remember(event.atEpochMs) {
        SimpleDateFormat("MM-dd HH:mm:ss", Locale.getDefault()).format(Date(event.atEpochMs))
    }
    Column(
        Modifier.fillMaxWidth()
            .then(if (onClick != null) Modifier.pressable(0.985f, onClick) else Modifier)
            .padding(horizontal = 18.dp, vertical = 10.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            T(event.kind.name, Type.Caption, FontWeight.Bold, levelColor(event.level))
            Spacer(Modifier.width(8.dp))
            T(time, Type.Caption, color = C.Muted)
            Spacer(Modifier.width(8.dp))
            T(
                event.ruleName ?: event.componentTypeId ?: "系统",
                Type.Label,
                FontWeight.Medium,
                maxLines = 1,
                modifier = Modifier.weight(1f),
            )
            if (onClick != null && !expanded) {
                Spacer(Modifier.width(8.dp))
                LineIcon(Ic.ChevronRight, C.Muted, 16.dp)
            }
        }
        Spacer(Modifier.height(3.dp))
        T(
            event.message.ifBlank { event.detail }.ifBlank { event.status.name },
            Type.Label,
            color = if (event.status == TraceStatus.FAILURE) C.Bad else C.OnSurfaceVar,
            maxLines = if (expanded) Int.MAX_VALUE else 2,
        )
        if (event.detail.isNotBlank() && event.detail != event.message) {
            T(event.detail, Type.Caption, color = C.Muted, maxLines = if (expanded) Int.MAX_VALUE else 2)
        }
        T(
            "${event.traceId.take(8)} · ${event.status.name}${event.durationMs?.let { " · ${it}ms" }.orEmpty()}",
            Type.Caption,
            color = C.Muted,
        )
        if (expanded) {
            LogMap("事件", event.eventData)
            LogMap("参数", event.params)
            LogMap("输出", event.outputs)
            if (!event.errorCode.isNullOrBlank()) T("错误：${event.errorCode}", Type.Caption, color = C.Bad)
            val stack = event.errorStack
            if (!stack.isNullOrBlank()) {
                T(stack, Type.Caption, color = C.Muted, maxLines = 12)
            }
        }
    }
}

@Composable
private fun LogMap(label: String, values: Map<String, String>) {
    if (values.isEmpty()) return
    Spacer(Modifier.height(4.dp))
    T("$label：${values.entries.joinToString(" · ") { "${it.key}=${it.value}" }}", Type.Caption, color = C.Muted)
}

private fun levelColor(level: TraceLevel): Color = when (level) {
    TraceLevel.ERROR -> C.Bad
    TraceLevel.WARN -> C.WarnText
    TraceLevel.INFO -> C.GoodText
    TraceLevel.DEBUG, TraceLevel.TRACE -> C.Muted
}

@Composable
private fun LogDivider() {
    Box(
        Modifier.fillMaxWidth().padding(start = 18.dp, end = 18.dp).height(1.dp)
            .background(C.Divider),
    )
}

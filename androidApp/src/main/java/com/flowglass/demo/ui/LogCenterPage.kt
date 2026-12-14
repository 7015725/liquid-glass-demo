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
import com.kyant.shapes.Capsule
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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

/** Unified single-switch log center; reached from Settings -> 日志记录 and the overview card. */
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
    onOpenExecutionTrace: (() -> Unit)? = null,
    onOpenChannel: ((DiagnosticChannel) -> Unit)? = null,
    initialShowExecutionTrace: Boolean = false,
) {
    val context = LocalContext.current
    val settings = remember { LogSettings(context) }
    val scope = rememberCoroutineScope()
    var showLocalExecutionTrace by remember { mutableStateOf(initialShowExecutionTrace) }
    var activeLocalChannel by remember { mutableStateOf<DiagnosticChannel?>(null) }
    var localDetailTraceId by remember { mutableStateOf<String?>(null) }
    var loggingEnabled by remember { mutableStateOf(settings.enabled) }
    var auditLevel by remember { mutableStateOf(settings.level) }
    var retentionDays by remember { mutableIntStateOf(settings.retentionDays) }
    var traceCount by remember { mutableStateOf<Int?>(null) }
    var refresh by remember { mutableIntStateOf(0) }
    var exporting by remember { mutableStateOf(false) }
    var showExportChoice by remember { mutableStateOf(false) }
    var confirmClearAll by remember { mutableStateOf(false) }
    var pendingShorterRetention by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    var channelStatuses by remember { mutableStateOf<List<ChannelStatus>>(emptyList()) }
    var pendingSafFilter by remember { mutableStateOf<LogFilter?>(null) }
    var pendingSafTotal by remember { mutableIntStateOf(LogExport.MAX_ROWS) }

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
        val exportFilter = pendingSafFilter ?: LogFilter(limit = pageSize, minLevel = auditLevel)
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

    fun launchShareExport(exportFilter: LogFilter, totalRows: Int) {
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

    fun launchSafExport(exportFilter: LogFilter, totalRows: Int) {
        if (exporting) return
        pendingSafFilter = exportFilter
        pendingSafTotal = totalRows
        saveZipLauncher.launch(LogExport.fileName(System.currentTimeMillis()))
    }

    LaunchedEffect(auditLevel, refresh, diagnostics) {
        traceCount = withContext(Dispatchers.IO) { countLogs(LogFilter(limit = pageSize, minLevel = auditLevel)) }
        if (diagnostics != null) {
            channelStatuses = withContext(Dispatchers.IO) { diagnostics.channelStatuses() }
        }
    }

    // Standalone fallback subviews when LogCenterPage is hosted directly (e.g. unit tests).
    val standaloneTraceId = localDetailTraceId
    if (standaloneTraceId != null) {
        LogTraceDetailPage(store, standaloneTraceId) { localDetailTraceId = null }
        return
    }
    val standaloneChannel = activeLocalChannel
    if (standaloneChannel != null && diagnostics != null) {
        LogChannelViewerPage(
            channel = standaloneChannel,
            diagnostics = diagnostics,
            settings = settings,
            onBack = {
                activeLocalChannel = null
                refresh++
            },
        )
        return
    }
    if (showLocalExecutionTrace) {
        BackHandler {
            showLocalExecutionTrace = false
            refresh++
        }
        ExecutionTracePage(
            store = store,
            queryLogs = queryLogs,
            countLogs = countLogs,
            pageSize = pageSize,
            levelPicker = levelPicker,
            exportFile = exportFile,
            allowClear = true,
            onOpenTraceDetail = { localDetailTraceId = it },
        )
        return
    }

    fun setMasterLogging(next: Boolean) {
        val old = loggingEnabled
        if (old == next) return
        if (old && !next) store.recordConfig("启用日志记录", old, next)
        loggingEnabled = next
        settings.setAllLoggingEnabled(next)
        if (!old && next) store.recordConfig("启用日志记录", old, next)
        refresh++
    }

    var k = 0
    GroupTitle("管理", k++)
    GroupCard(k++) { bd ->
        ListRow(
            Row1(
                Ic.Timer,
                "启用日志记录",
                sub = "开启后记录执行追踪与分类日志；关闭后仅保留已有日志",
                onClick = { setMasterLogging(!loggingEnabled) },
            ),
            true,
        ) {
            LiquidToggle({ loggingEnabled }, ::setMasterLogging, bd, label = "启用日志记录")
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
        levelPicker(auditLevel) { next ->
            val old = auditLevel
            store.recordConfig("日志级别", old.name, next.name)
            auditLevel = next
            settings.level = next
            refresh++
        }
        ListRow(
            Row1(
                Ic.Share,
                "导出日志",
                sub = if (exporting) "正在生成 ZIP…" else "打包执行追踪与分类日志为 ZIP（可分享或保存到本机）",
                onClick = if (exporting) null else ({ showExportChoice = true }),
            ),
            true,
        )
        ListRow(
            Row1(
                Ic.Trash,
                "清空全部日志",
                value = "清空",
                sub = "清空执行追踪与全部诊断文件，不影响规则和配置",
                valueColor = C.Bad,
                onClick = { confirmClearAll = true },
            ),
            false,
        )
    }

    GroupTitle("分类日志", k++)
    GroupCard(k++) {
        val traceValue = when {
            traceCount == null -> "加载中…"
            traceCount == 0 -> "暂无日志"
            else -> "$traceCount 条"
        }
        ListRow(
            Row1(
                Ic.Timer,
                "执行追踪",
                value = traceValue,
                sub = "规则触发、条件判断与动作执行链路",
                onClick = {
                    if (onOpenExecutionTrace != null) onOpenExecutionTrace()
                    else showLocalExecutionTrace = true
                },
            ),
            divider = diagnostics != null,
        )
        if (diagnostics != null) {
            DiagnosticChannel.entries.forEachIndexed { index, channel ->
                val st = channelStatuses.firstOrNull { it.channel == channel }
                val bytesText = formatLogBytes(st?.totalBytes ?: 0L)
                val dropSuffix = st?.droppedCount?.takeIf { it > 0L }?.let { " · 已丢弃 $it 条" }.orEmpty()
                ListRow(
                    Row1(
                        channel.icon(),
                        channel.title,
                        value = bytesText,
                        sub = "${channel.subtitle}$dropSuffix",
                        onClick = {
                            if (onOpenChannel != null) onOpenChannel(channel)
                            else activeLocalChannel = channel
                        },
                    ),
                    divider = index < DiagnosticChannel.entries.lastIndex,
                )
            }
        }
    }

    NoteCard(k, "全部日志仅保存在本机应用私有目录，凭据自动脱敏，不参与系统云备份或换机迁移。")

    if (onBack != null) {
        Box(Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
            PrimaryButton("返回", Ic.Back, onBack, Modifier.fillMaxWidth())
        }
    }

    if (showExportChoice) {
        LogExportChoiceDialog(
            onDismiss = { showExportChoice = false },
            onShare = {
                showExportChoice = false
                val exportFilter = LogFilter(limit = pageSize, minLevel = auditLevel)
                launchShareExport(exportFilter, traceCount ?: LogExport.MAX_ROWS)
            },
            onSaveFile = {
                showExportChoice = false
                val exportFilter = LogFilter(limit = pageSize, minLevel = auditLevel)
                launchSafExport(exportFilter, traceCount ?: LogExport.MAX_ROWS)
            },
        )
    }

    if (confirmClearAll) {
        LogConfirmDialog(
            title = "清空全部日志？",
            body = "会清空本地 SQLite 执行追踪记录与全部诊断日志文件，不影响规则和执行历史。此操作无法撤销。",
            confirmLabel = "确认清空",
            destructive = true,
            onDismiss = { confirmClearAll = false },
            onConfirm = {
                confirmClearAll = false
                store.clear()
                scope.launch {
                    withContext(Dispatchers.IO) { diagnostics?.clearAll() }
                    refresh++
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
                }
            },
        )
    }
}

/** Dedicated flat list view for SQLite execution traces: search, failure filter, rows and paging. */
@Composable
internal fun ExecutionTracePage(
    store: AppLogStore,
    queryLogs: suspend (LogFilter) -> List<TraceEvent> = { query ->
        withContext(Dispatchers.IO) { store.query(query) }
    },
    countLogs: (LogFilter) -> Int = { store.count(it) },
    pageSize: Int = PAGE_SIZE,
    levelPicker: (@Composable (TraceLevel, (TraceLevel) -> Unit) -> Unit)? = null,
    exportFile: ((Context, List<TraceEvent>, LogFilter) -> Uri)? = null,
    allowClear: Boolean = false,
    onOpenTraceDetail: (String) -> Unit,
) {
    val context = LocalContext.current
    val settings = remember { LogSettings(context) }
    val scope = rememberCoroutineScope()
    var auditLevel by remember { mutableStateOf(settings.level) }
    var filter by remember { mutableStateOf(LogFilter(limit = pageSize, minLevel = settings.level)) }
    var search by remember { mutableStateOf("") }
    var results by remember { mutableStateOf<LogResults?>(null) }
    var pagingFrom by remember { mutableStateOf<LogResults?>(null) }
    var refresh by remember { mutableIntStateOf(0) }
    var exporting by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }

    fun isCurrent(page: LogResults): Boolean =
        results === page && page.filter == filter && page.generation == refresh

    fun currentCompletedResults(): LogResults? =
        results?.takeIf { isCurrent(it) && it.filter.search == search }

    LaunchedEffect(filter, refresh) {
        val currentFilter = filter
        val gen = refresh
        val rows = queryLogs(currentFilter)
        val count = withContext(Dispatchers.IO) { countLogs(currentFilter) }
        if (currentFilter == filter && gen == refresh) {
            results = LogResults(currentFilter, gen, rows, count)
        }
    }

    LaunchedEffect(search) {
        delay(250)
        if (filter.search != search) {
            filter = filter.copy(search = search, offset = 0)
            refresh++
        }
    }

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
    val triggerFailuresOnly = filter.kinds == TRIGGER_KINDS && filter.statuses == TRIGGER_FAILURES

    var k = 0
    GroupTitle("筛选", k++)
    GroupCard(k++) {
        LogSearchField(search) { search = it }
        levelPicker?.invoke(auditLevel) { next ->
            val old = auditLevel
            store.recordConfig("日志级别", old.name, next.name)
            auditLevel = next
            settings.level = next
            filter = filter.copy(minLevel = next, offset = 0)
            refresh++
        }
        ListRow(
            Row1(
                Ic.Info,
                "只看触发器异常",
                value = if (triggerFailuresOnly) "已开启" else null,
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
            divider = exportFile != null || allowClear,
        )
        if (exportFile != null) {
            ListRow(
                Row1(
                    Ic.Share,
                    "导出日志",
                    sub = if (exporting) "正在生成 ZIP…" else "导出当前筛选条件下的执行追踪",
                    onClick = if (visibleResults == null || exporting) null else ({
                        val completed = currentCompletedResults() ?: return@Row1
                        exporting = true
                        scope.launch {
                            try {
                                val exportedRows = withContext(Dispatchers.IO) {
                                    val out = mutableListOf<TraceEvent>()
                                    var offset = 0
                                    val cap = minOf(completed.total.coerceAtLeast(0), LogExport.MAX_ROWS)
                                    while (out.size < cap) {
                                        val page = queryLogs(completed.filter.copy(offset = offset, limit = 500))
                                        if (page.isEmpty()) break
                                        out += page
                                        offset += page.size
                                    }
                                    out
                                }
                                val uri = withContext(Dispatchers.IO) {
                                    exportFile(context, exportedRows, completed.filter)
                                }
                                val send = Intent(Intent.ACTION_SEND).apply {
                                    type = "application/zip"
                                    putExtra(Intent.EXTRA_STREAM, uri)
                                    clipData = ClipData.newUri(context.contentResolver, "日志导出", uri)
                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                }
                                context.startActivity(Intent.createChooser(send, "导出日志"))
                            } finally {
                                exporting = false
                            }
                        }
                    }),
                ),
                divider = allowClear,
            )
        }
        if (allowClear) {
            ListRow(
                Row1(
                    Ic.Trash,
                    "清空日志",
                    sub = "清空执行追踪日志",
                    onClick = { confirmClear = true },
                ),
                divider = false,
            )
        }
    }

    GroupTitle("日志结果", k++)
    GroupCard(k++) {
        ListRow(
            Row1(
                Ic.Timer,
                "${total?.toString() ?: "—"} 条匹配日志",
                value = loadStateLabel,
                sub = buildList {
                    add("级别 ${auditLevel.logLabel()}")
                    if (dropped > 0L) add("已丢弃 $dropped 条")
                }.joinToString(" · "),
                valueColor = C.GoodText,
            ),
            divider = true,
        )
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
                    onClick = { onOpenTraceDetail(event.traceId) },
                )
                if (index < rows.lastIndex) LogDivider()
            }
        }
    }
    if (visibleResults != null && total != null && rows.size < total) {
        Box(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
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
                        if (isCurrent(visibleResults)) {
                            results = visibleResults.copy(rows = visibleResults.rows + more)
                        }
                    } finally {
                        if (pagingFrom === visibleResults) pagingFrom = null
                    }
                }
            }
        }
    }
    if (confirmClear) {
        LogConfirmDialog(
            title = "清空执行追踪日志？",
            body = "会清空本地 SQLite 中的全部执行追踪记录，此操作无法撤销。",
            confirmLabel = "确认清空",
            destructive = true,
            onDismiss = { confirmClear = false },
            onConfirm = {
                confirmClear = false
                store.clear()
                refresh++
            },
        )
    }
}

@Composable
private fun LogExportChoiceDialog(
    onDismiss: () -> Unit,
    onShare: () -> Unit,
    onSaveFile: () -> Unit,
) {
    androidx.compose.ui.window.Dialog(
        onDismissRequest = onDismiss,
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(
            Modifier.fillMaxWidth().padding(horizontal = 24.dp),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(com.kyant.shapes.RoundedRectangle(Corners.Card))
                    .background(C.Card)
                    .padding(20.dp),
                verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(10.dp),
            ) {
                T("导出日志 ZIP", Type.Section, FontWeight.Bold)
                T("包含执行追踪（logs.txt / logs.json）与全部诊断通道文件。", Type.Label, color = C.OnSurfaceVar)
                PrimaryButton("直接分享 ZIP", Ic.Share, onShare, Modifier.fillMaxWidth())
                Box(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 44.dp)
                        .clip(Capsule())
                        .background(C.Tonal)
                        .pressable { onSaveFile() },
                    contentAlignment = Alignment.Center,
                ) {
                    T("保存 ZIP 到文件", Type.BodySm, FontWeight.SemiBold, C.OnSurface)
                }
                Box(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 40.dp)
                        .clip(Capsule())
                        .pressable { onDismiss() },
                    contentAlignment = Alignment.Center,
                ) {
                    T("取消", Type.BodySm, FontWeight.Medium, C.Muted)
                }
            }
        }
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
internal fun LogTraceDetailPage(store: AppLogStore, traceId: String, onBack: () -> Unit) {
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
        ) {
            if (events.isNotEmpty()) {
                StatusPillButton("复制链路", false) {
                    copyTextToClipboard(context, "链路 $traceId", formatTraceEventsForCopy(traceId, events))
                }
            }
        }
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

package com.flowglass.demo.ui

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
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
) {
    val context = LocalContext.current
    val settings = remember { LogSettings(context) }
    val scope = rememberCoroutineScope()
    var filter by remember { mutableStateOf(LogFilter(limit = pageSize, minLevel = settings.level)) }
    var search by remember { mutableStateOf("") }
    var results by remember { mutableStateOf<LogResults?>(null) }
    var pagingFrom by remember { mutableStateOf<LogResults?>(null) }
    var refresh by remember { mutableIntStateOf(0) }
    var raw by remember { mutableStateOf(settings.includeRawEvents) }
    var detailTraceId by remember { mutableStateOf<String?>(null) }
    var exporting by remember { mutableStateOf(false) }

    fun isCurrent(page: LogResults): Boolean =
        results === page && page.filter == filter && page.generation == refresh

    // A new search invalidates visible results immediately, even while the query is debounced.
    fun currentCompletedResults(): LogResults? =
        results?.takeIf { isCurrent(it) && it.filter.search == search }

    fun exportLogs() {
        // An already dispatched click can outlive the enabled row. Re-read the live snapshot.
        val completed = currentCompletedResults() ?: return
        if (exporting) return
        exporting = true
        scope.launch {
            try {
                val events = withContext(Dispatchers.IO) {
                    val rows = mutableListOf<TraceEvent>()
                    var offset = 0
                    while (rows.size < LogExport.MAX_ROWS) {
                        val page = queryLogs(completed.filter.copy(offset = offset, limit = 500))
                        if (page.isEmpty()) break
                        rows += page
                        offset += page.size
                        if (rows.size >= completed.total) break
                    }
                    rows
                }
                val uri = withContext(Dispatchers.IO) {
                    exportFile(context, events, completed.filter)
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

    val traceId = detailTraceId
    if (traceId != null) {
        LogTraceDetailPage(store, traceId) { detailTraceId = null }
        return
    }

    val visibleResults = currentCompletedResults()
    val rows = visibleResults?.rows.orEmpty()
    val total = visibleResults?.total
    val loadingMore = visibleResults != null && pagingFrom === visibleResults
    var k = 0
    StatusCard(
        k++,
        Ic.Timer,
        "日志记录",
        if (settings.enabled) "记录中" else "已关闭",
        settings.enabled,
        total?.toString() ?: "—",
        "条匹配日志",
        listOf(
            "保留 ${settings.retentionDays} 天",
            "级别 ${settings.level.name}",
            when {
                total == null -> "查询中"
                rows.size < total -> "已加载 ${rows.size}"
                else -> "全部已加载"
            },
        ),
    )

    GroupTitle("筛选", k++)
    GroupCard(k++) {
        LogSearchField(search) { search = it }
        levelPicker(settings.level) { next ->
            val old = settings.level
            // Record before lowering the accepted level, otherwise the CONFIG trace
            // itself can be filtered out by the new threshold.
            store.recordConfig("日志级别", old.name, next.name)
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
            LiquidToggle({ settings.enabled }, { next ->
                val old = settings.enabled
                // Disabling is recorded before the sink starts rejecting every new event.
                if (old && !next) store.recordConfig("启用日志记录", old, next)
                settings.enabled = next
                if (!old && next) store.recordConfig("启用日志记录", old, next)
                refresh++
            }, bd, label = "启用日志记录")
        }
        retentionPicker(settings.retentionDays) { next ->
            val old = settings.retentionDays
            settings.retentionDays = next
            store.recordConfig("保留天数", old, next)
            refresh++
        }
        ListRow(
            Row1(Ic.Message, "记录事件正文",
                sub = "通知、短信、HTTP 等原文；token/密码仍会脱敏"),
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
                Ic.Share, "导出日志",
                sub = when {
                    visibleResults == null -> "查询完成后可导出"
                    exporting -> "正在生成 ZIP…"
                    else -> "导出当前筛选的全部日志（ZIP：logs.txt + logs.json）"
                },
                onClick = if (visibleResults == null || exporting) null else ::exportLogs,
            ),
            true,
        )
        ListRow(
            Row1(
                Ic.Trash, "清空日志", sub = "只清空全局日志，不影响执行记录",
                onClick = {
                    store.clear()
                    refresh++
                },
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
    if (total != null && rows.size < total) {
        Spacer(Modifier.height(10.dp))
        EditorPill(
            if (loadingMore) "正在加载…" else "加载更多（已显示 ${rows.size} / $total）",
            "加载更多日志",
        ) {
            val page = visibleResults ?: return@EditorPill
            if (!isCurrent(page) || pagingFrom === page) return@EditorPill
            val pageFilter = page.filter.copy(offset = page.rows.size)
            pagingFrom = page
            scope.launch {
                try {
                    val more = queryLogs(pageFilter)
                    // Snapshot identity also pins the cursor to the rows that requested this page.
                    if (isCurrent(page)) results = page.copy(rows = page.rows + more)
                } finally {
                    if (pagingFrom === page) pagingFrom = null
                }
            }
        }
    }
    if (onBack != null) {
        Spacer(Modifier.height(10.dp))
        PrimaryButton("返回", Ic.Back, onBack)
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
    StatusCard(
        k++,
        Ic.Timer,
        "链路详情",
        "trace ${traceId.take(8)}",
        true,
        "${events.size}",
        "个事件",
        listOf(
            first?.ruleName ?: first?.source ?: "系统",
            first?.kind?.name ?: "等待记录",
        ),
    )

    GroupTitle("时间线", k++)
    GroupCard(k++) {
        when {
            !loaded -> Box(Modifier.fillMaxWidth().padding(18.dp)) { T("正在读取…", Type.Label, color = C.Muted) }
            events.isEmpty() -> EmptyState(Ic.Info, "没有找到该链路", "日志可能已被清理。")
            else -> events.forEachIndexed { index, event ->
                LogRow(event, expanded = true, onClick = null)
                if (index < events.lastIndex) LogDivider()
            }
        }
    }

    Spacer(Modifier.height(10.dp))
    PrimaryButton("返回日志列表", Ic.Back, onBack)
}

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
            if (onClick != null) {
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

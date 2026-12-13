package com.flowglass.demo.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.flowglass.demo.liquid.LiquidToggle
import com.flowglass.demo.system.log.ChannelStatus
import com.flowglass.demo.system.log.DiagnosticChannel
import com.flowglass.demo.system.log.DiagnosticLevel
import com.flowglass.demo.system.log.DiagnosticLogStore
import com.flowglass.demo.system.log.HttpDirection
import com.flowglass.demo.system.log.LogLineItem
import com.flowglass.demo.system.log.LogSettings
import com.flowglass.demo.system.log.TailLogReader
import com.flowglass.demo.system.log.TailReadResult
import com.kyant.shapes.Capsule
import com.kyant.shapes.RoundedRectangle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.TextButton
import java.util.Locale

private const val MAX_EXPANDED_LINES = 2_000

private fun spacedPrefix(prefix: String, title: String): String {
    val first = title.firstOrNull()
    return if (first != null && first.code < 128 && first.isLetterOrDigit()) {
        "$prefix $title"
    } else {
        "$prefix$title"
    }
}

@Composable
internal fun LogChannelViewerPage(
    channel: DiagnosticChannel,
    diagnostics: DiagnosticLogStore,
    settings: LogSettings,
    onConfigChange: (String, Any?, Any?) -> Unit = { _, _, _ -> },
    readStatus: () -> ChannelStatus? = {
        diagnostics.channelStatuses().firstOrNull { it.channel == channel }
    },
    onBack: () -> Unit,
) {
    BackHandler(onBack = onBack)
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var enabled by remember(channel) { mutableStateOf(settings.isChannelEnabled(channel)) }
    var includeBody by remember(channel) { mutableStateOf(settings.httpLogIncludeBodyAndHeaders) }
    var search by remember(channel) { mutableStateOf("") }
    var maxLines by remember(channel) { mutableIntStateOf(TailLogReader.DEFAULT_MAX_LINES) }
    var refresh by remember(channel) { mutableIntStateOf(0) }
    var result by remember(channel) { mutableStateOf<TailReadResult?>(null) }
    var dropped by remember(channel) { mutableLongStateOf(0L) }
    var activeFileName by remember(channel) { mutableStateOf<String?>(null) }
    var selectedLine by remember(channel) { mutableStateOf<LogLineItem?>(null) }
    var confirmClear by remember(channel) { mutableStateOf(false) }

    fun toggleChannel(next: Boolean) {
        val old = enabled
        if (old == next) return
        enabled = next
        settings.setChannelEnabled(channel, next)
        onConfigChange(channel.title, old, next)
    }

    fun toggleHttpBody(next: Boolean) {
        val old = includeBody
        if (old == next) return
        includeBody = next
        settings.httpLogIncludeBodyAndHeaders = next
        onConfigChange("HTTP请求头与正文", old, next)
    }

    LaunchedEffect(channel, maxLines, refresh) {
        val loaded = withContext(Dispatchers.IO) {
            val tail = diagnostics.readChannelTail(channel, maxLines = maxLines)
            val status = readStatus()
            val name = status?.takeIf { it.fileCount > 0 }?.activeFile?.name
            Triple(tail, status?.droppedCount ?: 0L, name)
        }
        result = loaded.first
        dropped = loaded.second
        activeFileName = loaded.third
    }

    val allLines = result?.lines.orEmpty()
    val filtered = remember(allLines, search) {
        val q = search.trim()
        if (q.isEmpty()) allLines else allLines.filter { it.text.contains(q, ignoreCase = true) }
    }

    var k = 0
    val channelSummary = buildList {
        add("${filtered.size} 行可见日志")
        add(formatLogBytes(result?.fileBytes ?: 0L))
        add("保留 ${settings.channelRetentionDays(channel)} 天")
        if (dropped > 0L) add("已丢弃 $dropped 条")
    }.joinToString(" · ")

    GroupTitle("通道控制", k++)
    GroupCard(k++) { bd ->
        ListRow(
            Row1(
                channel.icon(),
                channel.title,
                value = if (enabled) "记录中" else "已关闭",
                sub = channelSummary,
                valueColor = if (enabled) C.GoodText else C.Muted,
            ),
            true,
        )
        ListRow(
            Row1(
                channel.icon(),
                spacedPrefix("启用", channel.title),
                sub = channel.subtitle,
                onClick = { toggleChannel(!enabled) },
            ),
            true,
        ) {
            LiquidToggle(
                selected = { enabled },
                onSelect = ::toggleChannel,
                backdrop = bd,
                label = spacedPrefix("启用", channel.title),
            )
        }
        if (channel == DiagnosticChannel.HTTP) {
            ListRow(
                Row1(
                    Ic.Message,
                    "记录 HTTP 请求头与正文",
                    sub = "隐私提示：可能包含业务请求与响应内容；默认关闭，开启后仍对凭据与敏感键脱敏",
                    onClick = { toggleHttpBody(!includeBody) },
                ),
                true,
            ) {
                LiquidToggle(
                    selected = { includeBody },
                    onSelect = ::toggleHttpBody,
                    backdrop = bd,
                    label = "记录 HTTP 请求头与正文",
                )
            }
        }
        LogSearchField(search, placeholder = "搜索通道日志关键词") { search = it }
        ListRow(
            Row1(
                Ic.Refresh,
                "刷新",
                sub = activeFileName?.let { "当前文件：$it" } ?: "读取最新尾部日志",
            ) {
                refresh++
            },
            true,
        )
        ListRow(
            Row1(
                Ic.Copy,
                "复制全部可见行",
                sub = "将当前 ${filtered.size} 行复制到剪贴板",
            ) {
                if (filtered.isNotEmpty()) {
                    copyTextToClipboard(context, channel.title, filtered.joinToString("\n") { it.text })
                }
            },
            true,
        )
        ListRow(
            Row1(
                Ic.Trash,
                "清空该通道",
                sub = "清空该通道日志文件并写入新段首，不影响其它通道",
            ) {
                confirmClear = true
            },
            false,
        )
    }

    GroupTitle("日志内容", k++)
    GroupCard(k++) {
        val current = result
        when {
            current == null -> EmptyState(Ic.Timer, "正在读取日志…", "正在从文件尾安全加载。")
            filtered.isEmpty() -> EmptyState(
                Ic.Info,
                "暂无日志内容",
                when {
                    search.isNotBlank() -> "没有匹配「$search」的行。"
                    !enabled -> "开启上方开关后，新的${channel.title}会写入这里。"
                    else -> "尚未产生新的${channel.title}。"
                },
            )
            else -> {
                filtered.asReversed().forEachIndexed { idx, line ->
                    ChannelLogLineRow(line) { selectedLine = line }
                    if (idx < filtered.lastIndex) ChannelLogDivider()
                }
            }
        }
    }

    if (result?.truncated == true && maxLines < MAX_EXPANDED_LINES) {
        Box(Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
            EditorPill("加载更早日志（当前上限 $maxLines 行）", "加载更早通道日志") {
                maxLines = (maxLines + 500).coerceAtMost(MAX_EXPANDED_LINES)
            }
        }
    }

    NoteCard(k++, "该通道日志仅保存在本机应用私有目录，不参与系统云备份或换机迁移。")
    Box(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
        PrimaryButton("返回日志中心", Ic.Back, onBack, Modifier.fillMaxWidth())
    }

    if (confirmClear) {
        LogConfirmDialog(
            title = "${spacedPrefix("清空", channel.title)}？",
            body = "会清空该通道当前和已轮转的日志文件，并写入新的段首标记。此操作无法撤销。",
            confirmLabel = "确认清空",
            destructive = true,
            onDismiss = { confirmClear = false },
            onConfirm = {
                confirmClear = false
                scope.launch {
                    withContext(Dispatchers.IO) { diagnostics.clearChannel(channel) }
                    refresh++
                }
            },
        )
    }

    selectedLine?.let { line ->
        LogLineDetailDialog(line, onDismiss = { selectedLine = null }) {
            copyTextToClipboard(context, "日志行", line.text)
            selectedLine = null
        }
    }
}

@Composable
private fun ChannelLogLineRow(line: LogLineItem, onClick: () -> Unit) {
    val color = when (line.level) {
        DiagnosticLevel.ERROR -> C.Bad
        DiagnosticLevel.WARN -> C.WarnText
        DiagnosticLevel.INFO -> C.OnSurface
        DiagnosticLevel.DEBUG, DiagnosticLevel.VERBOSE -> C.OnSurfaceVar
        null -> C.Muted
    }
    Column(
        Modifier.fillMaxWidth()
            .pressable(0.985f, onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        val http = line.httpEntry
        if (http != null) {
            val dir = if (http.direction == HttpDirection.OUTBOUND) "出站" else "入站"
            val status = http.statusCode?.toString() ?: "失败"
            T(
                "$dir ${http.method} · $status · ${http.durationMs}ms",
                Type.Caption,
                FontWeight.SemiBold,
                color,
                maxLines = 1,
            )
            T(http.url, Type.Label, color = C.OnSurfaceVar, maxLines = 2)
        } else {
            T(line.text, Type.Label, color = color, maxLines = 4, lineHeight = LineHeight.Label)
        }
    }
}

@Composable
private fun ChannelLogDivider() {
    Box(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp).height(1.dp).background(C.Divider),
    )
}

@Composable
internal fun LogConfirmDialog(
    title: String,
    body: String,
    confirmLabel: String,
    destructive: Boolean = false,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Column(
            Modifier.padding(horizontal = 24.dp).widthIn(max = 380.dp).fillMaxWidth()
                .clip(RoundedRectangle(Corners.Card))
                .background(C.Card)
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            T(title, Type.CardTitle, FontWeight.SemiBold)
            T(body, Type.Label, color = C.OnSurfaceVar, lineHeight = LineHeight.BodySm)
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            ) {
                EditorPill("取消", "取消", action = onDismiss)
                LogDialogConfirmButton(confirmLabel, destructive = destructive, onClick = onConfirm)
            }
        }
    }
}

@Composable
private fun LogDialogConfirmButton(
    label: String,
    destructive: Boolean,
    onClick: () -> Unit,
) {
    val bg = if (destructive) C.Bad else C.Primary
    val fg = if (destructive) C.OnBad else C.OnPrimary
    if (AppStyle.current == UiStyle.MIUIX) {
        TextButton(
            text = label,
            onClick = onClick,
            modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = label },
            colors = ButtonDefaults.textButtonColors(color = bg, textColor = fg),
        )
        return
    }
    Box(
        Modifier.heightIn(min = 48.dp)
            .clip(Capsule())
            .background(bg)
            .editorAction(label, onClick)
            .padding(horizontal = 18.dp, vertical = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        T(label, Type.BodySm, FontWeight.SemiBold, fg, maxLines = 1)
    }
}

@Composable
private fun LogLineDetailDialog(
    line: LogLineItem,
    onDismiss: () -> Unit,
    onCopy: () -> Unit,
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Column(
            Modifier.padding(horizontal = 24.dp).widthIn(max = 400.dp).fillMaxWidth()
                .clip(RoundedRectangle(Corners.Card))
                .background(C.Card)
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            val http = line.httpEntry
            T(if (http != null) "HTTP 请求详情" else "日志行详情", Type.CardTitle, FontWeight.SemiBold)
            Column(
                Modifier.fillMaxWidth().heightIn(max = 360.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (http != null) {
                    val dir = if (http.direction == HttpDirection.OUTBOUND) "出站请求" else "入站触发器"
                    T("方向：$dir", Type.Label, FontWeight.SemiBold)
                    T("方法：${http.method}", Type.Label, color = C.OnSurfaceVar)
                    T("地址：${http.url}", Type.Label, color = C.OnSurfaceVar)
                    T(
                        "状态：${http.statusCode?.toString() ?: "无响应"} · 耗时 ${http.durationMs} ms",
                        Type.Label,
                        color = C.OnSurfaceVar,
                    )
                    http.traceId?.takeIf { it.isNotBlank() }?.let {
                        T("链路：$it", Type.Label, color = C.OnSurfaceVar)
                    }
                    http.error?.takeIf { it.isNotBlank() }?.let {
                        T("错误：$it", Type.Label, color = C.Bad)
                    }
                    if (http.requestHeaders.isNotEmpty()) {
                        T("请求头：\n${formatHeaderMap(http.requestHeaders)}", Type.Caption, color = C.Muted)
                    }
                    http.requestBody?.let { T("请求体：$it", Type.Caption, color = C.Muted) }
                    if (http.responseHeaders.isNotEmpty()) {
                        T("响应头：\n${formatHeaderMap(http.responseHeaders)}", Type.Caption, color = C.Muted)
                    }
                    http.responseBody?.let { T("响应体：$it", Type.Caption, color = C.Muted) }
                } else {
                    T(line.text, Type.Label, color = C.OnSurfaceVar, lineHeight = LineHeight.Label)
                }
            }
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            ) {
                EditorPill("关闭", "关闭", action = onDismiss)
                EditorPrimaryPill("复制此行", "复制此行", action = onCopy)
            }
        }
    }
}

private fun formatHeaderMap(headers: Map<String, String>): String =
    headers.entries.joinToString("\n") { "${it.key}=${it.value}" }

internal fun DiagnosticChannel.icon(): Ic = when (this) {
    DiagnosticChannel.APP -> Ic.List
    DiagnosticChannel.HTTP -> Ic.Globe
    DiagnosticChannel.SCRIPT -> Ic.Terminal
    DiagnosticChannel.HOOK -> Ic.Puzzle
    DiagnosticChannel.CRASH -> Ic.Shield
}

internal fun formatLogBytes(bytes: Long): String = when {
    bytes <= 0L -> "0 B"
    bytes < 1024L -> "$bytes B"
    bytes < 1024L * 1024L -> "${bytes / 1024L} KB"
    else -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
}

internal fun copyTextToClipboard(context: Context, label: String, text: String) {
    val manager = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    manager.setPrimaryClip(ClipData.newPlainText(label, text))
    Toast.makeText(context, "已复制", Toast.LENGTH_SHORT).show()
}

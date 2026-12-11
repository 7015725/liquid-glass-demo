package com.flowglass.demo.ui

import android.content.pm.ApplicationInfo
import android.database.sqlite.SQLiteException
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.flowglass.demo.liquid.LiquidToggle
import com.flowglass.demo.system.Grant
import com.flowglass.demo.system.Perms
import com.flowglass.demo.system.SystemHookSettings
import com.flowglass.demo.system.clipboard.ClipboardArchive
import com.flowglass.demo.system.clipboard.ClipboardHistoryStore
import com.flowglass.demo.system.clipboard.ClipboardOverlay
import com.flowglass.demo.system.clipboard.ClipboardSettings
import com.flowglass.demo.xposed.ModuleStatus
import com.kyant.shapes.RoundedRectangle
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val RetentionOptions = listOf(7, 14, 30, 90)

@Composable
internal fun ClipboardSettingsPage() = ClipboardSettingsPage(Dispatchers.IO)

@Composable
internal fun ClipboardSettingsPage(retentionDispatcher: CoroutineDispatcher, now: () -> Long = System::currentTimeMillis) {
    val ctx = LocalContext.current
    val settings = remember { ClipboardSettings(ctx) }
    val store = remember { ClipboardHistoryStore(ctx) }
    var enabled by remember { mutableStateOf(settings.enabled) }
    var mergeDuplicates by remember { mutableStateOf(settings.mergeDuplicates) }
    var ignoredPackages by remember { mutableStateOf(settings.ignoredPackages) }
    var retention by remember { mutableStateOf(settings.retentionDays) }
    var count by remember { mutableStateOf(0) }
    var clearArmed by remember { mutableStateOf(false) }
    var choosingRetention by remember { mutableStateOf(false) }
    var editingIgnoredApps by remember { mutableStateOf(false) }
    var shorterRetention by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    val scope = rememberCoroutineScope()

    fun dismissRetention() {
        choosingRetention = false
        shorterRetention = null
    }

    fun changeRetention(from: Int, days: Int, confirmedShortening: Boolean) {
        dismissRetention()
        if (!scope.isActive) return
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            val accepted = settings.changeRetention(days, from, confirmedShortening) ?: return@launch
            if (!confirmedShortening) return@launch
            // Once accepted, closing the page cannot cancel the operation. The process-wide
            // retention policy can still supersede it before it starts. Own the DB handle here.
            try {
                val refreshed = withContext(NonCancellable + retentionDispatcher) {
                    val history = ClipboardHistoryStore(ctx.applicationContext, now = now)
                    try {
                        if (settings.trimHistory(history, accepted)) history.count() else null
                    } finally {
                        history.close()
                    }
                }
                if (refreshed != null) {
                    count = refreshed
                    ClipboardArchive.notifyChanged()
                }
            } catch (_: SQLiteException) {
                Toast.makeText(ctx.applicationContext, "保留期限已更改，但本次清理未完成", Toast.LENGTH_SHORT).show()
            }
        }
    }

    DisposableEffect(settings) {
        onDispose(settings.observeRetention { retention = it })
    }
    DisposableEffect(store) {
        onDispose { store.close() }
    }
    LaunchedEffect(store) {
        ClipboardArchive.changes.collect {
            val latestCount = withContext(Dispatchers.IO) { runCatching { store.count() }.getOrNull() }
            if (latestCount != null) count = latestCount
        }
    }

    Column(
        Modifier
            .fillMaxWidth()
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        GroupTitle("记录", 0)
        GroupCard(1) { bd ->
            ListRow(
                Row1(
                    Ic.Copy,
                    "记录剪贴板变化",
                    value = if (enabled) "开启" else "关闭",
                    sub = "全局监听需要 LSPosed 系统钩子；无钩子时只在应用可见时记录",
                    valueColor = if (enabled) C.GoodText else C.Muted,
                ),
                true,
            ) {
                LiquidToggle({ enabled }, {
                    enabled = it
                    settings.enabled = it
                    ClipboardArchive.sync(ctx)
                }, bd, label = "记录剪贴板变化")
            }
            ListRow(
                Row1(
                    Ic.Refresh,
                    "合并重复记录",
                    sub = "重复复制相同内容时合并为一条并置顶到最新",
                ),
                true,
            ) {
                LiquidToggle({ mergeDuplicates }, { on ->
                    mergeDuplicates = on
                    settings.mergeDuplicates = on
                    if (on) {
                        scope.launch {
                            val latest = withContext(Dispatchers.IO) {
                                runCatching {
                                    store.deduplicateExisting()
                                    store.count()
                                }.getOrNull()
                            }
                            if (latest != null) {
                                count = latest
                                ClipboardArchive.notifyChanged()
                            }
                        }
                    }
                }, bd, label = "合并重复记录")
            }
            ListRow(
                Row1(
                    Ic.Shield,
                    "忽略的应用",
                    value = if (ignoredPackages.isEmpty()) "未设置" else "${ignoredPackages.size} 个",
                    sub = "不记录指定应用的复制内容（如密码管理器）",
                    onClick = { editingIgnoredApps = true },
                ),
                false,
            )
        }

        GroupTitle("存储", 2)
        GroupCard(3) {
            ListRow(
                Row1(
                    Ic.Timer,
                    "保留天数",
                    "$retention 天",
                    sub = "超过保留期的未置顶记录会在启动和写入时清理",
                    onClick = { choosingRetention = true },
                ),
                true,
            )
            ListRow(
                Row1(
                    Ic.Archive,
                    "记录条数",
                    "$count / ${settings.maxEntries}",
                    sub = "最多保留 ${settings.maxEntries} 条，旧的未置顶记录自动删除",
                ),
                true,
            )
            ListRow(
                Row1(
                    Ic.Trash,
                    if (clearArmed) "再次确认清空" else "清空全部记录",
                    sub = "置顶记录会保留；清空后不可恢复，不影响指令和日志",
                ),
                false,
            ) {
                PrimaryButton(if (clearArmed) "确认" else "清空", Ic.Trash, {
                    if (clearArmed) {
                        clearArmed = false
                        scope.launch {
                            val remaining = withContext(Dispatchers.IO) {
                                store.clear(includePinned = false)
                                store.count()
                            }
                            count = remaining
                            ClipboardArchive.notifyChanged()
                        }
                    } else {
                        clearArmed = true
                    }
                })
            }
        }

        GroupTitle("显示", 4)
        GroupCard(5) {
            val overlayGranted = Settings.canDrawOverlays(ctx)
            ListRow(
                Row1(
                    Ic.Grid,
                    "悬浮窗权限",
                    value = if (overlayGranted) "已授予" else "未授予",
                    sub = if (overlayGranted) {
                        "全局剪贴板动作可以在其他应用上显示浮窗"
                    } else {
                        "全局剪贴板动作需要在其他应用上显示浮窗 · 点击授权"
                    },
                    valueColor = if (overlayGranted) C.GoodText else C.Muted,
                    onClick = if (overlayGranted) null else ({
                        Perms.all.firstOrNull { it.key == "overlay" }?.let { item ->
                            when (val grant = item.grant) {
                                is Grant.Page -> Perms.open(ctx, grant.intent(ctx))
                                is Grant.Runtime -> Toast.makeText(
                                    ctx,
                                    "请在系统设置中授予悬浮窗",
                                    Toast.LENGTH_SHORT,
                                ).show()
                            }
                        }
                    }),
                ),
                true,
            )
            val lsposedReady = SystemHookSettings.isAlive(ctx)
            ListRow(
                Row1(
                    Ic.Puzzle,
                    "LSPosed 系统钩子",
                    value = if (lsposedReady) "已就绪" else "未就绪",
                    sub = "全局后台记录依赖系统钩子 · 点击打开管理器",
                    valueColor = if (lsposedReady) C.GoodText else C.Muted,
                    onClick = {
                        val manager = ModuleStatus.managerPackage(ctx)
                        val intent = manager?.let { ctx.packageManager.getLaunchIntentForPackage(it) }
                        if (intent != null) Perms.open(ctx, intent)
                        else Toast.makeText(
                            ctx,
                            "未找到 LSPosed / Vector 管理器",
                            Toast.LENGTH_SHORT,
                        ).show()
                    },
                ),
                true,
            )
            ListRow(
                Row1(
                    Ic.Copy,
                    "预览浮窗",
                    sub = "立即打开浮窗，检查布局与搜索",
                ),
                false,
            ) {
                PrimaryButton("打开浮窗", Ic.Copy, {
                    if (!ClipboardOverlay.show(ctx)) {
                        Toast.makeText(
                            ctx,
                            "请先授予悬浮窗权限",
                            Toast.LENGTH_SHORT,
                        ).show()
                    }
                })
            }
        }
        NoteCard(
            6,
            "剪贴板历史是敏感数据：只保存在应用私有数据库，不导出、不参与云备份；系统标记为敏感的密码内容会自动跳过，日志中的正文会被脱敏。",
        )
    }

    if (choosingRetention) {
        val shownDays = retention
        val shortening = shorterRetention?.takeIf { it.first == shownDays }
        ClipboardRetentionDialog(
            current = shownDays,
            shorter = shortening?.second,
            onSelect = { days ->
                when {
                    days < shownDays -> shorterRetention = shownDays to days
                    days > shownDays -> changeRetention(shownDays, days, confirmedShortening = false)
                    else -> dismissRetention()
                }
            },
            onConfirm = { shortening?.let { (from, days) -> changeRetention(from, days, confirmedShortening = true) } },
            onDismiss = ::dismissRetention,
        )
    }

    if (editingIgnoredApps) {
        IgnoredPackagesDialog(
            selected = ignoredPackages,
            onToggle = { pkg ->
                val updated = if (pkg in ignoredPackages) ignoredPackages - pkg else ignoredPackages + pkg
                ignoredPackages = updated
                settings.ignoredPackages = updated
            },
            onDismiss = { editingIgnoredApps = false },
        )
    }
}

private data class InstalledAppItem(val packageName: String, val label: String)

@Composable
private fun IgnoredPackagesDialog(
    selected: Set<String>,
    onToggle: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val ctx = LocalContext.current
    var query by remember { mutableStateOf("") }
    var apps by remember { mutableStateOf<List<InstalledAppItem>?>(null) }

    LaunchedEffect(Unit) {
        apps = withContext(Dispatchers.IO) {
            runCatching {
                val pm = ctx.packageManager
                pm.getInstalledApplications(0)
                    .filter { info ->
                        val isUserApp = (info.flags and ApplicationInfo.FLAG_SYSTEM) == 0 ||
                            (info.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0
                        isUserApp && info.packageName != ctx.packageName
                    }
                    .map { info ->
                        InstalledAppItem(
                            packageName = info.packageName,
                            label = pm.getApplicationLabel(info).toString().ifBlank { info.packageName },
                        )
                    }
                    .sortedBy { it.label.lowercase() }
            }.getOrDefault(emptyList())
        }
    }

    val filtered = remember(apps, query, selected) {
        val term = query.trim().lowercase()
        val list = apps.orEmpty()
        val knownPkgs = list.mapTo(HashSet(list.size)) { it.packageName }
        val extraSelected = selected.filter { it !in knownPkgs }.map { InstalledAppItem(it, it) }
        (extraSelected + list)
            .filter { item ->
                term.isEmpty() ||
                    item.label.lowercase().contains(term) ||
                    item.packageName.lowercase().contains(term)
            }
            .sortedWith(compareByDescending<InstalledAppItem> { it.packageName in selected }.thenBy { it.label.lowercase() })
    }

    Dialog(onDismissRequest = onDismiss) {
        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedRectangle(Corners.Card))
                .background(C.Card)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            T("忽略的应用", Type.Section, FontWeight.Bold)
            T(
                "开启 LSPosed 系统钩子时，已勾选应用的复制内容不会写入历史。",
                Type.Caption,
                color = C.Muted,
            )
            Row(
                Modifier
                    .fillMaxWidth()
                    .height(40.dp)
                    .clip(CircleShape)
                    .background(C.Field)
                    .padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                LineIcon(Ic.Search, C.Muted, 16.dp)
                Spacer(Modifier.width(8.dp))
                Box(Modifier.weight(1f)) {
                    BasicTextField(
                        value = query,
                        onValueChange = { query = it },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        textStyle = TextStyle(color = C.OnSurface, fontSize = Type.BodySm),
                        cursorBrush = SolidColor(C.Primary),
                    )
                    if (query.isEmpty()) {
                        T("搜索应用名或包名", Type.BodySm, color = C.Muted, maxLines = 1)
                    }
                }
            }

            if (apps == null) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(140.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Spinner(C.Primary, 20.dp)
                }
            } else if (filtered.isEmpty()) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(100.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    T("没有匹配的应用", Type.BodySm, color = C.Muted)
                }
            } else {
                LazyColumn(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(max = 280.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    items(filtered, key = { it.packageName }) { item ->
                        val checked = item.packageName in selected
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedRectangle(Corners.Md))
                                .background(if (checked) C.PrimarySoft else C.Tonal)
                                .clickable { onToggle(item.packageName) }
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                T(
                                    item.label,
                                    Type.BodySm,
                                    if (checked) FontWeight.SemiBold else FontWeight.Normal,
                                    if (checked) C.Primary else C.OnSurface,
                                    maxLines = 1,
                                )
                                T(item.packageName, Type.Caption, color = C.Muted, maxLines = 1)
                            }
                            if (checked) {
                                Spacer(Modifier.width(8.dp))
                                Box(
                                    Modifier
                                        .size(20.dp)
                                        .clip(CircleShape)
                                        .background(C.Primary),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    LineIcon(Ic.Check, C.OnPrimary, 16.dp)
                                }
                            }
                        }
                    }
                }
            }

            EditorPill("完成", "关闭忽略应用列表", Modifier.fillMaxWidth(), onDismiss)
        }
    }
}

@Composable
private fun ClipboardRetentionDialog(
    current: Int,
    shorter: Int?,
    onSelect: (Int) -> Unit,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    Dialog(onDismissRequest = onDismiss) {
        Column(
            Modifier.fillMaxWidth().clip(RoundedRectangle(Corners.Md)).background(C.Card)
                .verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (shorter == null) {
                T("选择保留天数", Type.Section, FontWeight.Bold)
                T("当前保留 $current 天", Type.Label, color = C.OnSurfaceVar)
                RetentionOptions.chunked(2).forEach { options ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (days in options) {
                            EditorPill("$days 天", "$days 天", Modifier.weight(1f)) { onSelect(days) }
                        }
                    }
                }
                EditorPill("取消", "取消更改保留天数", Modifier.fillMaxWidth(), onDismiss)
            } else {
                T("缩短保留期限？", Type.Section, FontWeight.Bold)
                T(
                    "保留期限将从 $current 天缩短到 $shorter 天。确认后会立即清理超过 $shorter 天的未置顶历史记录，且不可恢复。",
                    Type.Label, color = C.OnSurfaceVar,
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    EditorPill("取消", "取消更改保留天数", Modifier.weight(1f), onDismiss)
                    EditorPill("确认缩短", "确认缩短保留天数", Modifier.weight(1f), onConfirm)
                }
            }
        }
    }
}

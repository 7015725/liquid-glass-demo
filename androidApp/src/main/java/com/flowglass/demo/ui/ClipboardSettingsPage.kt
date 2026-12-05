package com.flowglass.demo.ui

import android.database.sqlite.SQLiteException
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
import kotlinx.coroutines.delay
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
    var retention by remember { mutableStateOf(settings.retentionDays) }
    var count by remember { mutableStateOf(0) }
    var clearArmed by remember { mutableStateOf(false) }
    var choosingRetention by remember { mutableStateOf(false) }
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
                if (refreshed != null) count = refreshed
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
        while (true) {
            val latestCount = withContext(Dispatchers.IO) { runCatching { store.count() }.getOrNull() }
            if (latestCount != null) count = latestCount
            delay(2_000)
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
        }

        GroupTitle("存储", 2)
        GroupCard(3) {
            ListRow(
                Row1(
                    Ic.Timer,
                    "保留天数",
                    "$retention 天",
                    sub = "超过保留期的记录会在启动和写入时清理",
                    onClick = { choosingRetention = true },
                ),
                true,
            )
            ListRow(
                Row1(
                    Ic.Archive,
                    "记录条数",
                    "$count / ${settings.maxEntries}",
                    sub = "最多保留 ${settings.maxEntries} 条，旧的自动删除",
                ),
                true,
            )
            ListRow(
                Row1(
                    Ic.Trash,
                    if (clearArmed) "再次确认清空" else "清空全部记录",
                    sub = "不可恢复；不会影响指令和日志",
                ),
                false,
            ) {
                PrimaryButton(if (clearArmed) "确认" else "清空", Ic.Trash, {
                    if (clearArmed) {
                        store.clear()
                        count = 0
                        clearArmed = false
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
                                is Grant.Runtime -> android.widget.Toast.makeText(
                                    ctx,
                                    "请在系统设置中授予悬浮窗",
                                    android.widget.Toast.LENGTH_SHORT,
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
                        else android.widget.Toast.makeText(
                            ctx,
                            "未找到 LSPosed / Vector 管理器",
                            android.widget.Toast.LENGTH_SHORT,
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
                        android.widget.Toast.makeText(
                            ctx,
                            "请先授予悬浮窗权限",
                            android.widget.Toast.LENGTH_SHORT,
                        ).show()
                    }
                })
            }
        }
        NoteCard(
            6,
            "剪贴板历史是敏感数据：只保存在应用私有数据库，不导出、不参与云备份；日志中的剪贴板正文会被脱敏。",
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
                T("选择保留天数", 18.sp, FontWeight.Bold)
                T("当前保留 $current 天", 13.sp, color = C.OnSurfaceVar)
                RetentionOptions.chunked(2).forEach { options ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (days in options) {
                            EditorPill("$days 天", "$days 天", Modifier.weight(1f)) { onSelect(days) }
                        }
                    }
                }
                EditorPill("取消", "取消更改保留天数", Modifier.fillMaxWidth(), onDismiss)
            } else {
                T("缩短保留期限？", 18.sp, FontWeight.Bold)
                T(
                    "保留期限将从 $current 天缩短到 $shorter 天。确认后会立即清理超过 $shorter 天的历史记录，且不可恢复。",
                    13.sp, color = C.OnSurfaceVar, lineHeight = 19.sp,
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    EditorPill("取消", "取消更改保留天数", Modifier.weight(1f), onDismiss)
                    EditorPill("确认缩短", "确认缩短保留天数", Modifier.weight(1f), onConfirm)
                }
            }
        }
    }
}

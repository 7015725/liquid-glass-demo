package com.flowglass.demo.ui

import android.content.ComponentName
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.flowglass.demo.system.FlowAccessibilityService
import com.flowglass.demo.system.Root
import com.flowglass.demo.system.RootInfo
import com.flowglass.demo.system.a11y.A11yKeepAliveSettings
import com.flowglass.demo.system.a11y.A11yKsuModule
import com.flowglass.demo.system.a11y.A11yKsuModuleRunner
import com.flowglass.demo.system.a11y.A11yRow
import com.flowglass.demo.system.a11y.A11yServiceEnabler
import com.flowglass.demo.system.a11y.productionRunner
import com.flowglass.demo.system.a11y.A11yRowModel
import com.flowglass.demo.system.a11y.A11yServiceCatalog
import com.flowglass.demo.system.a11y.A11yServiceEntry
import com.kyant.shapes.Capsule
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Settings → 无障碍管理.
 *
 * Standalone flat page for managing accessibility service keep-alive across installed apps.
 * No redundant master switch: the checked service list is the single source of truth.
 */
@Composable
internal fun A11yManagerPage() {
    val ctx = LocalContext.current
    var revision by remember { mutableIntStateOf(0) }
    var entries by remember { mutableStateOf<List<A11yServiceEntry>>(emptyList()) }
    var master by remember { mutableStateOf(false) }
    var targets by remember { mutableStateOf(A11yKeepAliveSettings.targets(ctx)) }
    var statuses by remember { mutableStateOf(A11yKeepAliveSettings.statuses(ctx)) }
    var backend by remember { mutableStateOf(A11yKeepAliveSettings.backendLabel(ctx)) }
    var ksu by remember { mutableStateOf(A11yKeepAliveSettings.isKsuInstalled(ctx)) }
    var rootNote by remember { mutableStateOf("") }
    val moduleAction = remember { A11yRootAction() }
    val selfAction = remember { A11yRootAction() }
    var selfNote by remember { mutableStateOf("") }
    var busyRows by remember { mutableStateOf(emptySet<String>()) }
    var actionNote by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    // Derived from the class rather than a string constant: a rename must not leave the script
    // writing a component the framework never resolves.
    val selfComponent = remember(ctx) {
        ComponentName(ctx, FlowAccessibilityService::class.java).flattenToString()
    }

    suspend fun syncRootConfig() {
        if (!ksu) return
        val info = Root.check(request = false)
        if (!info.granted) return
        // The conf file is the module's whole input; an empty list means keep-alive is off.
        A11yKsuModule.refresh(productionRunner(info), A11yKeepAliveSettings.targets(ctx))
    }

    // Same sequence for the self button and every list row: the shared root shell may refuse
    // `settings`, and a one-shot `su -c` (exactly what a terminal uses) often still writes.
    suspend fun enableViaRoot(info: RootInfo, component: String): A11yServiceEnabler.Result {
        val first = A11yServiceEnabler.enable(productionRunner(info), component)
        if (first !is A11yServiceEnabler.Result.Failed) return first
        return A11yServiceEnabler.enable(
            A11yKsuModuleRunner { script ->
                Root.runProcess(
                    listOf(info.suPath, "-c", script),
                    timeoutMs = 30_000,
                    outputLimit = 8_000,
                )
            },
            component,
        )
    }

    LaunchedEffect(revision) {
        entries = withContext(Dispatchers.IO) { A11yServiceCatalog.load(ctx, ctx.packageName) }
        master = A11yServiceCatalog.masterEnabled(ctx)
        targets = A11yKeepAliveSettings.targets(ctx)
    }
    // The page polls while it is composed: the hook reports asynchronously and there is no push
    // channel into Compose. Leaving the page cancels the loop.
    LaunchedEffect(Unit) {
        A11yKeepAliveSettings.broadcastConfig(ctx)
        while (true) {
            delay(2_000)
            targets = A11yKeepAliveSettings.targets(ctx)
            statuses = A11yKeepAliveSettings.statuses(ctx)
            backend = A11yKeepAliveSettings.backendLabel(ctx)
        }
    }

    val rows = remember(entries, targets, statuses) { A11yRowModel.build(entries, targets, statuses) }
    // Shared by the row and the mark itself: a tap must never be swallowed by another row's
    // in-flight root request, and unchecking must not try to open the service again.
    fun toggleRow(row: A11yRow) {
        val selectedNow = A11yKeepAliveSettings.toggleTarget(ctx, row.component)
        val updatedTargets = A11yKeepAliveSettings.targets(ctx)
        A11yKeepAliveSettings.setEnabled(ctx, updatedTargets.isNotEmpty(), seed = false)
        targets = updatedTargets
        backend = A11yKeepAliveSettings.backendLabel(ctx)
        scope.launch { runCatching { syncRootConfig() } }
        // 勾选一个还没开启的服务 = 立即用 Root 打开它；取消勾选不碰系统里的服务。
        if (selectedNow && !row.enabled && row.component !in busyRows) {
            actionNote = ""
            busyRows = busyRows + row.component
            scope.launch {
                try {
                    runCatching {
                        val info = Root.check(request = true)
                        if (!info.granted) {
                            actionNote = "已加入保活列表；未获得 Root，暂时无法打开"
                        } else {
                            val verdict = enableViaRoot(info, row.component)
                            actionNote = A11yServiceEnabler.describe(verdict)
                            revision++
                        }
                    }.onFailure { actionNote = "打开失败：${it.javaClass.simpleName}" }
                } finally {
                    busyRows = busyRows - row.component
                }
            }
        }
    }

    fun clearAllTargets() {
        A11yKeepAliveSettings.setTargets(ctx, emptySet())
        A11yKeepAliveSettings.setEnabled(ctx, false, seed = false)
        targets = emptySet()
        backend = A11yKeepAliveSettings.backendLabel(ctx)
        com.flowglass.demo.system.a11y.A11yWatchdog.sync(ctx)
        A11yKeepAliveSettings.broadcastConfig(ctx)
        scope.launch { runCatching { syncRootConfig() } }
    }

    var k = 0
    val statusSub = buildString {
        append(if (master) "系统无障碍已开启" else "系统无障碍未开启")
        if (targets.isNotEmpty()) append(" · 已保活 ${targets.size} 项（$backend）")
    }
    val selfOn = entries.firstOrNull { it.isSelf }?.enabled == true
    GroupTitle("保活状态", k++)
    GroupCard(k++) {
        ListRow(
            Row1(
                Ic.Accessibility,
                if (targets.isNotEmpty()) "保活中 · ${targets.size} 项" else "无障碍服务保活",
                sub = statusSub,
            ),
            divider = entries.isNotEmpty() && !selfOn,
        ) {
            StatusPillButton("刷新列表", false) { revision++ }
        }
        // Sideloaded builds cannot flip this switch in Settings ("restricted settings") and every
        // update reinstates the block, so offer the root write right where the problem shows up.
        if (entries.isNotEmpty() && !selfOn) {
            ListRow(
                Row1(
                    Ic.Accessibility,
                    "快速启用本应用无障碍",
                    sub = selfNote.ifEmpty { "侧载受限时用 Root 放行受限设置并直接开启" },
                ),
                divider = false,
            ) {
                StatusPillButton(if (selfAction.busy) "处理中…" else "Root 启用", true) {
                    if (selfAction.busy) return@StatusPillButton
                    scope.launch {
                        selfNote = try {
                            selfAction.run(
                                check = { Root.check(request = true) },
                            ) { info ->
                                val verdict = enableViaRoot(info, selfComponent)
                                revision++
                                A11yServiceEnabler.describe(verdict)
                            } ?: return@launch
                        } catch (failure: Exception) {
                            if (failure is kotlinx.coroutines.CancellationException) throw failure
                            "失败：${failure.javaClass.simpleName}"
                        }
                    }
                }
            }
        }
    }
    GroupTitle("已安装的无障碍服务", k++)
    GroupCard(k++) {
        if (rows.isEmpty()) {
            ListRow(Row1(Ic.Info, "没有找到无障碍服务", sub = "请先在系统设置里开启至少一个无障碍服务"), false)
        }
        rows.forEachIndexed { index, row ->
            val shown = if (row.component in busyRows) "正在启用…" else row.stateText
            ListRow(
                Row1(
                    Ic.Accessibility,
                    row.title,
                    sub = row.subtitle,
                    value = shown,
                    valueColor = if (row.ok) C.GoodText else C.Muted,
                    onClick = { toggleRow(row) },
                ),
                divider = index < rows.lastIndex || targets.isNotEmpty(),
            ) {
                // ListRow hides `value` whenever a trailing slot is supplied, so the state text has
                // to live in the slot; otherwise 已恢复/运行中/已断开 never render.
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (shown.isNotEmpty()) {
                        T(
                            shown,
                            Type.Label,
                            color = if (row.ok) C.GoodText else C.Muted,
                            maxLines = 1,
                        )
                        Spacer(Modifier.width(10.dp))
                    }
                    SelectionMark(row.selected) { toggleRow(row) }
                }
            }
        }
        if (targets.isNotEmpty()) {
            ListRow(
                Row1(
                    Ic.Close,
                    "清空全部保活勾选",
                    value = "${targets.size} 项",
                    sub = "仅取消保活，不会关闭系统里已开启的无障碍服务",
                    onClick = { clearAllTargets() },
                ),
                divider = false,
            )
        }
    }
    if (actionNote.isNotEmpty()) NoteCard(k++, actionNote)
    GroupTitle("Root 兜底模块（KernelSU / Magisk）", k++)
    GroupCard(k++) {
        ListRow(
            Row1(
                Ic.Shield,
                if (ksu) "Root 模块已安装" else "Root 模块未安装",
                sub = rootNote.ifEmpty {
                    "LSPosed 钩子不可用时的兜底：service.sh 每 10 秒巡检一次"
                },
            ),
            false,
        ) {
            StatusPillButton(
                when {
                    moduleAction.busy -> "处理中…"
                    ksu -> "卸载"
                    else -> "安装"
                },
                !ksu,
            ) {
                if (moduleAction.busy) return@StatusPillButton
                rootNote = "正在获取 Root…"
                scope.launch {
                    rootNote = try {
                        moduleAction.run(
                            check = { Root.check(request = true) },
                        ) { info ->
                            val runner = productionRunner(info)
                            if (ksu) {
                                val result = A11yKsuModule.uninstall(runner)
                                if (result.exitCode == 0) {
                                    A11yKeepAliveSettings.setKsuInstalled(ctx, false)
                                    ksu = false
                                    "已卸载 Root 模块"
                                } else {
                                    "卸载失败（${result.exitCode}）"
                                }
                            } else {
                                val script = withContext(Dispatchers.IO) {
                                    ctx.assets.open("a11y-keepalive/service.sh")
                                        .bufferedReader().use { it.readText() }
                                }
                                val result = A11yKsuModule.install(
                                    runner, script, A11yKeepAliveSettings.targets(ctx),
                                )
                                if (result.exitCode == 0) {
                                    A11yKsuModule.ensureRunning(runner)
                                    A11yKeepAliveSettings.setKsuInstalled(ctx, true)
                                    ksu = true
                                    backend = A11yKeepAliveSettings.backendLabel(ctx)
                                    "已安装，开机自动运行"
                                } else {
                                    "安装失败（${result.exitCode}）"
                                }
                            }
                        } ?: return@launch
                    } catch (failure: Exception) {
                        if (failure is kotlinx.coroutines.CancellationException) throw failure
                        "失败：${failure.javaClass.simpleName}"
                    }
                }
            }
        }
    }
    NoteCard(
        k,
        "以勾选列表为准，勾选即保活并尝试用 Root 开启，取消勾选只停保活不关系统服务。" +
            "LSPosed 钩子状态：" + when {
                A11yKeepAliveSettings.isHookLoaded(ctx) && !A11yKeepAliveSettings.isHookSupported(ctx) ->
                    "已加载但本 ROM 无连接点"
                A11yKeepAliveSettings.isHookLoaded(ctx) ->
                    "已加载（${A11yKeepAliveSettings.hookCount(ctx).coerceAtLeast(0)} 个检测点）"
                else -> "未加载，将使用应用内 10 秒巡查或 Root 模块兜底"
            } + "。",
    )
}

/** Circular tick used by the checkbox rows; visible border on flat surfaces when unchecked. */
@Composable
internal fun SelectionMark(selected: Boolean, onClick: (() -> Unit)? = null) {
    Box(
        Modifier
            .size(24.dp)
            .clip(Capsule())
            .background(if (selected) C.Primary else C.Field)
            .then(
                if (selected) Modifier
                else Modifier.border(1.5.dp, C.OnSurfaceVar.copy(alpha = 0.55f), Capsule()),
            )
            .then(if (onClick != null) Modifier.clickable { onClick() } else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        if (selected) LineIcon(Ic.Check, C.OnPrimary, 16.dp)
    }
}

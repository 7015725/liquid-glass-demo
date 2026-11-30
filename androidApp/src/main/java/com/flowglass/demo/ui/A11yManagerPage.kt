package com.flowglass.demo.ui

import android.content.ComponentName
import androidx.compose.foundation.background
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
import androidx.compose.ui.unit.sp
import com.flowglass.demo.liquid.LiquidToggle
import com.flowglass.demo.system.FlowAccessibilityService
import com.flowglass.demo.system.Root
import com.flowglass.demo.system.RootInfo
import com.flowglass.demo.system.a11y.A11yKeepAliveSettings
import com.flowglass.demo.system.a11y.A11yKsuModule
import com.flowglass.demo.system.a11y.A11yKsuModuleRunner
import com.flowglass.demo.system.a11y.A11yServiceEnabler
import com.flowglass.demo.system.a11y.productionRunner
import com.flowglass.demo.system.a11y.A11yRowModel
import com.flowglass.demo.system.a11y.A11yServiceCatalog
import com.flowglass.demo.system.a11y.A11yServiceEntry
import com.kyant.shapes.RoundedRectangle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Settings → 无障碍管理. The scrolling container and horizontal padding come from PageColumn in
 * App.kt; this page only emits its sections, exactly like the other settings pages.
 */
@Composable
internal fun A11yManagerPage() {
    val ctx = LocalContext.current
    var revision by remember { mutableIntStateOf(0) }
    var entries by remember { mutableStateOf<List<A11yServiceEntry>>(emptyList()) }
    var master by remember { mutableStateOf(false) }
    var enabled by remember { mutableStateOf(A11yKeepAliveSettings.isEnabled(ctx)) }
    var targets by remember { mutableStateOf(A11yKeepAliveSettings.targets(ctx)) }
    var statuses by remember { mutableStateOf(A11yKeepAliveSettings.statuses(ctx)) }
    var backend by remember { mutableStateOf(A11yKeepAliveSettings.backendLabel(ctx)) }
    var ksu by remember { mutableStateOf(A11yKeepAliveSettings.isKsuInstalled(ctx)) }
    var rootNote by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var selfBusy by remember { mutableStateOf(false) }
    var selfNote by remember { mutableStateOf("") }
    var rowBusy by remember { mutableStateOf("") }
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
        // The conf file is the module's whole input: write an empty one when keep-alive is off,
        // otherwise a stopped keep-alive would still be enforced from /data/adb.
        val active = A11yKeepAliveSettings.isEnabled(ctx)
        A11yKsuModule.refresh(
            productionRunner(info),
            if (active) A11yKeepAliveSettings.targets(ctx) else emptySet(),
        )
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
        enabled = A11yKeepAliveSettings.isEnabled(ctx)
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
    var k = 0
    StatusCard(
        k++, Ic.Accessibility, "无障碍保活",
        backend, backend != "未启用",
        "${targets.size}", "个服务已选",
        listOf(
            if (master) "系统无障碍已开启" else "系统无障碍已关闭",
            when {
                A11yKeepAliveSettings.isHookLoaded(ctx) && !A11yKeepAliveSettings.isHookSupported(ctx) ->
                    "钩子已加载，但本 ROM 找不到连接点"
                A11yKeepAliveSettings.isHookLoaded(ctx) ->
                    "钩子已加载 · ${A11yKeepAliveSettings.hookCount(ctx).coerceAtLeast(0)} 个检测点"
                else -> "钩子未加载"
            },
            "应用内巡查：每 10 秒检查一次勾选的服务（需 Root 或「修改安全设置」）",
        ),
        action = {
            PrimaryButton("刷新列表", Ic.Refresh, { revision++ }, Modifier.fillMaxWidth())
        },
    )
    GroupTitle("总开关", k++)
    GroupCard(k++) { bd ->
        ListRow(
            Row1(
                Ic.Shield,
                "启用无障碍保活",
                if (enabled) "已开启" else "默认关闭",
                sub = "勾选的服务被关闭时自动重新打开；要停止请关闭这个开关",
            ),
            true,
        ) {
            LiquidToggle({ enabled }, { on ->
                enabled = on
                A11yKeepAliveSettings.setEnabled(ctx, on)
                targets = A11yKeepAliveSettings.targets(ctx)
                if (on) {
                    com.flowglass.demo.system.a11y.A11yWatchdog.start(ctx)
                    com.flowglass.demo.system.a11y.A11yWatchdog.enforceOnceAsync(ctx)
                } else {
                    com.flowglass.demo.system.a11y.A11yWatchdog.stop()
                }
                scope.launch { runCatching { syncRootConfig() } }
            }, bd)
        }
    }
    // Sideloaded builds cannot flip this switch in Settings ("restricted settings") and every
    // update reinstates the block, so offer the root write right where the problem shows up.
    val selfOn = entries.firstOrNull { it.isSelf }?.enabled == true
    if (entries.isNotEmpty() && !selfOn) {
        GroupTitle("本应用的无障碍服务", k++)
        GroupCard(k++) {
            ListRow(
                Row1(
                    Ic.Accessibility,
                    "流光自动化的无障碍服务未开启",
                    sub = selfNote.ifEmpty { "侧载安装被系统限制；Root 会先放行「受限设置」，再写入系统启用的无障碍列表" },
                    value = if (selfBusy) "处理中…" else "未开启",
                    valueColor = C.Muted,
                ),
                false,
            )
        }
        GroupCard(k++) {
            PrimaryButton(
                "用 Root 启用无障碍",
                Ic.Shield,
                {
                    if (selfBusy) return@PrimaryButton
                    selfBusy = true
                    scope.launch {
                        runCatching {
                            val info = Root.check(request = true)
                            if (!info.granted) {
                                selfNote = "未获得 Root 权限"
                                return@launch
                            }
                            val verdict = enableViaRoot(info, selfComponent)
                            selfNote = A11yServiceEnabler.describe(verdict)
                            revision++
                        }.onFailure { selfNote = "失败：${it.javaClass.simpleName}" }
                        selfBusy = false
                    }
                },
                Modifier.fillMaxWidth(),
            )
        }
    }
    GroupTitle("已安装的无障碍服务", k++)
    GroupCard(k++) {
        if (rows.isEmpty()) {
            ListRow(Row1(Ic.Info, "没有找到无障碍服务", sub = "请先在系统设置里开启至少一个无障碍服务"), false)
        }
        rows.forEachIndexed { index, row ->
            val shown = if (rowBusy == row.component) "正在启用…" else row.stateText
            ListRow(
                Row1(
                    Ic.Accessibility,
                    row.title,
                    sub = row.subtitle,
                    value = shown,
                    valueColor = if (row.ok) C.GoodText else C.Muted,
                    onClick = {
                        if (rowBusy.isEmpty()) {
                            // Toggle first: when the switch is still off, seeding the self target in
                            // setEnabled() would cancel the tap for the self row (seed + toggle).
                            A11yKeepAliveSettings.toggleTarget(ctx, row.component)
                            if (!enabled) {
                                enabled = true
                                A11yKeepAliveSettings.setEnabled(ctx, true, seed = false)
                            }
                            targets = A11yKeepAliveSettings.targets(ctx)
                            scope.launch { runCatching { syncRootConfig() } }
                            // 勾选一个还没开启的服务 = 立即用 Root 打开它：写入的就是系统设置
                            // 里那个开关改的 enabled_accessibility_services。
                            if (!row.enabled) {
                                actionNote = ""
                                rowBusy = row.component
                                scope.launch {
                                    runCatching {
                                        val info = Root.check(request = true)
                                        if (!info.granted) {
                                            actionNote = "未获得 Root 权限，无法自动打开；请到系统无障碍设置里手动启用"
                                        } else {
                                            val verdict = enableViaRoot(info, row.component)
                                            actionNote = A11yServiceEnabler.describe(verdict)
                                            revision++
                                        }
                                    }.onFailure { actionNote = "打开失败：${it.javaClass.simpleName}" }
                                    rowBusy = ""
                                }
                            }
                        }
                    },
                ),
                divider = index < rows.lastIndex,
            ) {
                // ListRow hides `value` whenever a trailing slot is supplied, so the state text has
                // to live in the slot; otherwise 已恢复/运行中/已断开 never render.
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (shown.isNotEmpty()) {
                        T(
                            shown,
                            13.sp,
                            color = if (row.ok) C.GoodText else C.Muted,
                            maxLines = 1,
                        )
                        Spacer(Modifier.width(10.dp))
                    }
                    SelectionMark(row.selected)
                }
            }
        }
    }
    if (actionNote.isNotEmpty()) NoteCard(k++, actionNote)
    GroupTitle("Root 模块（KernelSU / Magisk）", k++)
    GroupCard(k++) { bd ->
        ListRow(
            Row1(
                Ic.Shield,
                if (ksu) "Root 模块已安装" else "Root 模块未安装",
                sub = rootNote.ifEmpty {
                    "LSPosed 钩子不可用时的兜底：service.sh 每 30 秒巡检一次"
                },
                value = if (ksu) "已安装" else "未安装",
                valueColor = if (ksu) C.GoodText else C.Muted,
            ),
            false,
        )
    }
    GroupCard(k++) {
        PrimaryButton(
            when {
                busy -> "处理中…"
                ksu -> "卸载 Root 模块"
                else -> "安装 Root 模块"
            },
            Ic.Shield,
            {
                if (busy) return@PrimaryButton
                busy = true
                rootNote = "正在获取 Root…"
                scope.launch {
                    runCatching {
                        val info = Root.check(request = true)
                        if (!info.granted) {
                            rootNote = "未获得 Root 权限"
                            return@launch
                        }
                        val runner = productionRunner(info)
                        if (ksu) {
                            val result = A11yKsuModule.uninstall(runner)
                            if (result.exitCode == 0) {
                                A11yKeepAliveSettings.setKsuInstalled(ctx, false)
                                ksu = false
                                rootNote = "已卸载 Root 模块"
                            } else {
                                rootNote = "卸载失败（${result.exitCode}）"
                            }
                        } else {
                            val script = withContext(Dispatchers.IO) {
                                ctx.assets.open("a11y-keepalive/service.sh")
                                    .bufferedReader().use { it.readText() }
                            }
                            val result = A11yKsuModule.install(
                                runner, script,
                                if (A11yKeepAliveSettings.isEnabled(ctx)) {
                                    A11yKeepAliveSettings.targets(ctx)
                                } else {
                                    emptySet()
                                },
                            )
                            if (result.exitCode == 0) {
                                A11yKsuModule.ensureRunning(runner)
                                A11yKeepAliveSettings.setKsuInstalled(ctx, true)
                                ksu = true
                                backend = A11yKeepAliveSettings.backendLabel(ctx)
                                rootNote = "已安装，开机自动运行"
                            } else {
                                rootNote = "安装失败（${result.exitCode}）"
                            }
                        }
                    }.onFailure { rootNote = "失败：${it.javaClass.simpleName}" }
                    busy = false
                }
            },
            Modifier.fillMaxWidth(),
        )
    }
    NoteCard(
        k,
        "列表只读取系统已安装的无障碍服务。勾选尚未开启的服务会用 Root 立即打开它；取消勾选只取消保活，" +
            "不会关闭系统里已经开启的服务。保活开启后，应用内巡查每 10 秒、Root 模块开机及每 10 秒、LSPosed 在服务" +
            "被关闭时立即检查：勾选的服务被关闭会重新打开（包括系统无障碍总开关被连带关掉的情况）；" +
            "要停止请关闭上面的保活开关。应用被强行停止或卸载后无法恢复。",
    )
}

/** Square tick used by the checkbox rows; the project has no Material3 dependency. */
@Composable
internal fun SelectionMark(selected: Boolean) {
    Box(
        Modifier.size(24.dp).clip(RoundedRectangle(8.dp))
            .background(if (selected) C.Primary else C.Tonal),
        contentAlignment = Alignment.Center,
    ) {
        if (selected) LineIcon(Ic.Check, C.OnPrimary, 16.dp)
    }
}

package com.flowglass.demo.ui

import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.flowglass.demo.liquid.LiquidSlider
import com.flowglass.demo.system.Grant
import com.flowglass.demo.system.KeepAlive
import com.flowglass.demo.system.PermItem
import com.flowglass.demo.system.Perms
import com.flowglass.demo.system.Root
import com.flowglass.demo.system.RootGrantResult
import com.flowglass.demo.system.SystemHookSettings
import com.flowglass.demo.system.SystemUiSettings
import com.flowglass.demo.system.exec.JavaCodeGate
import com.flowglass.demo.system.RootGrants
import com.flowglass.demo.system.SysTick
import com.flowglass.demo.system.exec.LayerHeadline
import com.flowglass.demo.system.exec.LayerState
import com.flowglass.demo.system.exec.LayerStatus
import com.flowglass.demo.system.exec.label
import com.flowglass.engine.ExecutionLayer
import com.flowglass.demo.xposed.ModuleStatus
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.kyant.shapes.Capsule
import com.kyant.shapes.RoundedRectangle
import kotlin.math.roundToInt
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.io.File

/** Settings sub pages. 0 = main list. */
object SettingsPage {
    const val Main = 0
    const val KeepAlive = 1
    const val Root = 2
    const val LSPosed = 3
    const val Permissions = 4
    const val Appearance = 5
    const val Layers = 6
    const val Backup = 7
    const val Variables = 8
    const val A11yManager = 9
    const val Logs = 10
    const val Clipboard = 11
    const val UiStyle = 12
    const val Licenses = 13
    const val LicenseTabler = 14
    const val LicenseLucide = 15
    const val Gesture = 16
    const val QuickTiles = 17
    const val Runtime = 18
    const val Privileged = 19

    fun title(p: Int) = when (p) {
        Runtime, Layers -> "运行环境"
        KeepAlive, A11yManager -> "后台与无障碍保活"
        Privileged, Root, LSPosed -> "Root 与 LSPosed"
        Permissions -> "权限管理"
        Appearance -> "外观"
        Backup -> "备份与恢复"
        Variables -> "变量"
        Logs -> "日志记录"
        Clipboard -> "全局剪贴板"
        UiStyle -> "界面风格"
        Licenses -> "开源组件"
        LicenseTabler -> "Tabler 许可证"
        LicenseLucide -> "Lucide 许可证"
        Gesture -> "边缘手势"
        QuickTiles -> "快捷磁贴配置"
        else -> "设置"
    }

    fun parentOf(page: Int): Int = when (page) {
        Permissions, KeepAlive, A11yManager, Privileged, Root, LSPosed -> Runtime
        LicenseTabler, LicenseLucide -> Licenses
        else -> Main
    }

    fun depth(page: Int): Int = when (page) {
        Main -> 0
        Permissions, KeepAlive, A11yManager, Privileged, Root, LSPosed,
        LicenseTabler, LicenseLucide -> 2
        else -> 1
    }

    fun isRestorable(page: Int): Boolean = page in KeepAlive..Privileged
}

@Composable
fun SettingsHost(
    state: AppState,
    page: Int,
    themeMode: ThemeMode = ThemeMode.SYSTEM,
    onThemeModeChange: (ThemeMode) -> Unit = {},
) {
    when (page) {
        SettingsPage.Runtime, SettingsPage.Layers -> RuntimeEnvironmentPage(state)
        SettingsPage.KeepAlive, SettingsPage.A11yManager -> KeepAliveAndA11yPage()
        SettingsPage.Privileged, SettingsPage.Root, SettingsPage.LSPosed -> PrivilegedAccessPage(state)
        SettingsPage.Permissions -> PermissionsPage(state)
        SettingsPage.Appearance -> AppearancePage(themeMode, onThemeModeChange)
        SettingsPage.Backup -> BackupRestorePage(state, themeMode, onThemeModeChange)
        SettingsPage.Variables -> VariableManagerPage(state)
        SettingsPage.Logs -> {
            val runtime = AppRuntime.of(LocalContext.current)
            LogCenterPage(runtime.logStore, state, diagnostics = runtime.diagnosticLogs)
        }
        SettingsPage.Clipboard -> ClipboardSettingsPage()
        SettingsPage.UiStyle -> UiStylePage()
        SettingsPage.Licenses -> LicensesPage(state)
        SettingsPage.LicenseTabler -> LicensePage("tabler", "Tabler Icons", "https://tabler.io/icons")
        SettingsPage.LicenseLucide -> LicensePage("lucide", "Lucide", "https://lucide.dev")
        SettingsPage.Gesture -> GesturePage()
        SettingsPage.QuickTiles -> QuickTilesPage(state)
        else -> SettingsMain(state, themeMode)
    }
}

// ================================================================ shared bits

internal data class Row1(
    val ic: Ic,
    val label: String,
    val value: String? = null,
    val sub: String? = null,
    val upDown: Boolean = false,
    val valueColor: Color = C.Muted,
    val onClick: (() -> Unit)? = null,
)

@Composable
internal fun GroupTitle(text: String, index: Int) {
    T(text, Type.Label, FontWeight.SemiBold, C.Muted, Modifier.padding(start = 8.dp, top = 10.dp).staggerIn(index))
}

/** A grouped card; its background doubles as a backdrop so glass toggles inside can refract it. */
@Composable
internal fun GroupCard(index: Int, content: @Composable ColumnScope.(Backdrop) -> Unit) {
    if (AppStyle.current == UiStyle.MIUIX) {
        // Miuix card: flat surface, no exported backdrop needed because controls are native.
        Card(Modifier.fillMaxWidth().staggerIn(index), cornerRadius = Corners.Card) {
            content(rememberLayerBackdrop())
        }
        return
    }
    val bd = rememberLayerBackdrop()
    val shape = RoundedRectangle(Corners.Card)
    Box(Modifier.fillMaxWidth().staggerIn(index).clip(shape)) {
        Box(Modifier.matchParentSize().layerBackdrop(bd).background(C.Card))
        Column(Modifier.fillMaxWidth()) { content(bd) }
        Box(Modifier.matchParentSize().cardRim(shape))
    }
}

@Composable
private fun Divider() {
    val start = if (AppStyle.current == UiStyle.MIUIX) 46.dp else 60.dp
    val end = if (AppStyle.current == UiStyle.MIUIX) 16.dp else 20.dp
    Box(Modifier.padding(start = start, end = end).fillMaxWidth().height(1.dp).background(C.Divider))
}

@Composable
internal fun ListRow(row: Row1, divider: Boolean, trailing: (@Composable () -> Unit)? = null) {
    if (AppStyle.current == UiStyle.MIUIX) {
        BasicComponent(
            modifier = Modifier.fillMaxWidth(),
            title = row.label,
            summary = row.sub,
            startAction = { LineIcon(row.ic, C.OnSurfaceVar, 22.dp) },
            endActions = {
                if (trailing != null) {
                    trailing()
                } else {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        if (row.value != null) T(row.value, Type.Body, color = row.valueColor)
                        if (row.onClick != null || row.upDown) {
                            LineIcon(if (row.upDown) Ic.UpDown else Ic.ChevronRight, C.Muted, 20.dp)
                        }
                    }
                }
            },
            onClick = row.onClick,
        )
        if (divider) Divider()
        return
    }
    Column {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 72.dp)
                .then(if (row.onClick != null) Modifier.pressable(0.98f) { row.onClick?.invoke() } else Modifier)
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            LineIcon(row.ic, C.OnSurfaceVar, 22.dp)
            Spacer(Modifier.width(18.dp))
            Column(Modifier.weight(1f)) {
                T(row.label, Type.CardTitle, FontWeight.Medium)
                if (row.sub != null) {
                    Spacer(Modifier.height(2.dp))
                    T(row.sub, Type.Caption, color = C.Muted, lineHeight = LineHeight.Tight)
                }
            }
            Spacer(Modifier.width(8.dp))
            if (trailing != null) {
                trailing()
            } else {
                if (row.value != null) {
                    T(row.value, Type.Body, color = row.valueColor)
                    Spacer(Modifier.width(4.dp))
                }
                if (row.onClick != null || row.upDown) {
                    LineIcon(if (row.upDown) Ic.UpDown else Ic.ChevronRight, C.Muted, 18.dp)
                }
            }
        }
        if (divider) Divider()
    }
}

@Composable
internal fun StatusPillButton(text: String, primary: Boolean, onClick: () -> Unit) {
    val bg by animateColorAsState(if (primary) C.Primary else C.GoodSoft, effect(), label = "pbBg")
    val fg by animateColorAsState(if (primary) C.OnPrimary else C.GoodText, effect(), label = "pbFg")
    Box(
        Modifier.clip(Capsule()).background(bg).pressable { onClick() }.padding(horizontal = 14.dp, vertical = 7.dp)
    ) { T(text, Type.Label, FontWeight.SemiBold, fg) }
}

@Composable
internal fun PrimaryButton(text: String, ic: Ic, onClick: () -> Unit, modifier: Modifier = Modifier) {
    if (AppStyle.current == UiStyle.MIUIX) {
        Button(
            onClick = onClick,
            modifier = modifier,
            colors = ButtonDefaults.buttonColors(color = C.Primary, contentColor = C.OnPrimary),
        ) {
            LineIcon(ic, C.OnPrimary, 20.dp)
            Spacer(Modifier.width(8.dp))
            T(text, Type.Body, FontWeight.SemiBold, C.OnPrimary)
        }
        return
    }
    Row(
        modifier.clip(Capsule()).background(C.Primary).pressable { onClick() }
            .padding(horizontal = 20.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center
    ) {
        LineIcon(ic, C.OnPrimary, 18.dp)
        Spacer(Modifier.width(8.dp))
        T(text, Type.Body, FontWeight.SemiBold, C.OnPrimary)
    }
}

/** Hero-style status card used by every sub page. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun StatusCard(
    index: Int,
    ic: Ic,
    title: String,
    pill: String,
    ok: Boolean,
    big: String,
    unit: String,
    chips: List<String>,
    action: (@Composable () -> Unit)? = null,
    busy: Boolean = false,
) {
    PressCard(
        Modifier.fillMaxWidth().staggerIn(index),
        foreground = Modifier.shimmer(busy),
        background = {
            Box(Modifier.matchParentSize()) {
                Blob(
                    (if (ok) C.Primary else C.Muted).copy(alpha = 0.12f),
                    Modifier.size(200.dp).align(Alignment.TopEnd).padding(start = 0.dp),
                    seed = index + 5,
                    active = busy,
                )
            }
        }
    ) {
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(36.dp).clip(PolygonShape(M3EShapes.Clover4)).background(if (ok) C.PrimarySoft else C.Tonal),
                    contentAlignment = Alignment.Center
                ) { LineIcon(ic, if (ok) C.Primary else C.OnSurfaceVar, 18.dp) }
                Spacer(Modifier.width(10.dp))
                T(title, Type.Section, FontWeight.Bold, modifier = Modifier.weight(1f))
                StatusPill(pill, ok)
            }
            Spacer(Modifier.height(16.dp))
            Row(verticalAlignment = Alignment.Bottom) {
                AnimatedContent(big, transitionSpec = { fadeIn(effect()) togetherWith fadeOut(effect()) }, label = "big") {
                    T(it, Type.HeroMd, FontWeight.Bold, tabular = true)
                }
                Spacer(Modifier.width(6.dp))
                T(unit, Type.Label, color = C.Muted, modifier = Modifier.padding(bottom = 8.dp))
            }
            Spacer(Modifier.height(10.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) { chips.forEach { TonalChip(it) } }
            if (action != null) {
                Spacer(Modifier.height(16.dp))
                action()
            }
        }
    }
}

@Composable
internal fun NoteCard(index: Int, text: String) {
    Row(
        Modifier.fillMaxWidth().staggerIn(index).clip(RoundedRectangle(Corners.Md)).background(C.Tonal).padding(16.dp)
    ) {
        LineIcon(Ic.Info, C.OnSurfaceVar, 18.dp)
        Spacer(Modifier.width(10.dp))
        T(text, Type.Label, color = C.OnSurfaceVar, lineHeight = LineHeight.BodySm)
    }
}

@Composable
private fun tick(): Int = SysTick.tick

// ================================================================ main list

@Composable
private fun SettingsMain(state: AppState, themeMode: ThemeMode) {
    val ctx = LocalContext.current
    val t = tick()
    val keepReady = remember(t) { keepAliveReady(ctx) }
    val granted = remember(t) { Perms.all.count { it.check(ctx) } }
    val a11yTargets = remember(t) { com.flowglass.demo.system.a11y.A11yKeepAliveSettings.targets(ctx).size }
    // LayerStatus is a plain process-wide snapshot, not Compose state. Keep a local state copy so
    // the row updates as soon as the passive probe below finishes instead of showing "普通" until
    // the user opens the runtime environment page and comes back.
    var layers by remember { mutableStateOf(LayerStatus.current()) }
    LaunchedEffect(t) {
        val info = Root.check(request = false)
        state.root = if (state.root?.granted == true) state.root else info
        LayerStatus.updateRoot(info)
        val active = runCatching { ModuleStatus.isActive() }.getOrDefault(false)
        LayerStatus.updateLsposed(active, systemHookReady = SystemHookSettings.isAlive(ctx))
        layers = LayerStatus.current()
    }
    val modes = listOf("省电", "均衡", "极速")

    var k = 0
    // Grouped sections:
    // 1. 运行环境 — single consolidated entry summarizing execution layer, permissions, and keep-alive.
    // 2. 功能设置 — standalone feature configuration (gestures, global clipboard, quick tiles).
    // 3. 数据与日志 — variables, logs, backup & restore.
    // 4. 外观 — UI style & theme.
    // 5. 关于 — version & open-source licenses.
    GroupTitle("系统", k++)
    GroupCard(k++) {
        val layersHeadline = LayerHeadline.of(layers)
        val envSummary = buildString {
            append("权限 $granted/${Perms.all.size}")
            append(" · ")
            append(if (keepReady >= 2) "保活就绪" else "保活待配置")
            if (a11yTargets > 0) append(" · 无障碍 $a11yTargets 项")
        }
        val envReady = layersHeadline.ok && granted == Perms.all.size && keepReady >= 2
        ListRow(
            Row1(
                Ic.Layers,
                "运行环境",
                layersHeadline.big,
                sub = envSummary,
                valueColor = if (envReady) C.GoodText else C.Muted,
            ) { state.settingsPage = SettingsPage.Runtime },
            false,
        )
    }
    GroupTitle("功能设置", k++)
    GroupCard(k++) {
        val thickness = remember(t) { (SystemHookSettings.gestureThickness(ctx) * 100).roundToInt() }
        val length = remember(t) { (SystemHookSettings.gestureActiveLength(ctx) * 100).roundToInt() }
        ListRow(Row1(Ic.Tap, "边缘手势", "$thickness% · $length%",
            sub = "触发厚度与活跃长度") { state.settingsPage = SettingsPage.Gesture }, true)
        ListRow(Row1(Ic.Copy, "全局剪贴板", sub = "历史记录与全局浮窗") {
            state.settingsPage = SettingsPage.Clipboard
        }, true)
        val boundTileCount = remember(t) {
            com.flowglass.demo.system.trigger.QuickTileSlots.readAll(ctx).count { it.cmdId > 0L }
        }
        ListRow(Row1(Ic.Grid, "快捷磁贴配置",
            if (boundTileCount > 0) "$boundTileCount/3 已绑定" else "3 个槽位",
            sub = "绑定指令到控制中心磁贴") {
            state.settingsPage = SettingsPage.QuickTiles
        }, false)
    }
    GroupTitle("数据与日志", k++)
    GroupCard(k++) {
        ListRow(Row1(Ic.Variable, "变量", sub = "内置、局部与全局变量") { state.settingsPage = SettingsPage.Variables }, true)
        ListRow(Row1(Ic.Timer, "日志记录", sub = "查看、筛选与导出") { state.settingsPage = SettingsPage.Logs }, true)
        ListRow(Row1(Ic.Archive, "备份与恢复", sub = "导入导出与整体备份") { state.settingsPage = SettingsPage.Backup }, false)
    }
    GroupTitle(if (UiFeatures.SHOW_RUN_MODE) "外观与行为" else "外观", k++)
    GroupCard(k++) {
        ListRow(
            Row1(Ic.Layers, "界面风格", AppStyle.current.label, sub = AppStyle.current.description) {
                state.settingsPage = SettingsPage.UiStyle
            },
            true,
        )
        ListRow(Row1(themeMode.icon(), "主题", themeMode.label, sub = themeMode.description) {
            state.settingsPage = SettingsPage.Appearance
        }, UiFeatures.SHOW_RUN_MODE)
        if (UiFeatures.SHOW_RUN_MODE) {
            ListRow(Row1(Ic.Gauge, "运行模式", modes[state.mode], upDown = true) { state.mode = (state.mode + 1) % 3 }, false)
        }
    }
    GroupTitle("关于", k++)
    GroupCard(k++) {
        ListRow(Row1(Ic.Info, "版本", appVersionName(ctx)), true)
        ListRow(Row1(Ic.Puzzle, "开源组件", sub = "图标、界面与图形库的许可") {
            state.settingsPage = SettingsPage.Licenses
        }, false)
    }
}

private fun ThemeMode.icon(): Ic = when (this) {
    ThemeMode.SYSTEM -> Ic.Phone
    ThemeMode.LIGHT -> Ic.Sun
    ThemeMode.DARK -> Ic.Moon
}

@Composable
private fun GesturePage() {
    val ctx = LocalContext.current
    val t = tick()
    val preview = remember { EdgeHintController(ctx) }
    DisposableEffect(preview) { onDispose { preview.detach() } }
    var thickness by remember { mutableStateOf(SystemHookSettings.gestureThickness(ctx) * 100f) }
    var length by remember { mutableStateOf(SystemHookSettings.gestureActiveLength(ctx) * 100f) }
    var k = 0
    GroupTitle("边缘触发区域", k++)
    GroupCard(k++) { _ ->
        Column(Modifier.fillMaxWidth().padding(20.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                T("触摸区域厚度", Type.Body, FontWeight.Medium)
                T("${thickness.roundToInt()}%", Type.Body, color = C.Primary, tabular = true)
            }
            Spacer(Modifier.height(6.dp))
            LiquidSlider(
                value = thickness,
                onValueChange = {
                    thickness = it
                    SystemHookSettings.setGestureThickness(ctx, it / 100f)
                    preview.show(it / 100f, length / 100f)
                },
                valueRange = 2f..15f,
                backdrop = LocalGlassBackdrop.current,
                tag = "settings-gesture-thickness",
            )
            T(
                "从屏幕边缘向内算起的触发宽度；左右按屏幕宽度、上下按屏幕高度。",
                Type.Label,
                color = C.Muted,
            )
            Spacer(Modifier.height(22.dp))
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                T("触摸区域长度", Type.Body, FontWeight.Medium)
                T("${length.roundToInt()}%", Type.Body, color = C.Primary, tabular = true)
            }
            Spacer(Modifier.height(6.dp))
            LiquidSlider(
                value = length,
                onValueChange = {
                    length = it
                    SystemHookSettings.setGestureActiveLength(ctx, it / 100f)
                    preview.show(thickness / 100f, it / 100f)
                },
                valueRange = 25f..100f,
                backdrop = LocalGlassBackdrop.current,
                tag = "settings-gesture-length",
            )
            T(
                "从边缘中点向两端对称缩短；缩短后角落和状态栏附近不再参与边缘手势。",
                Type.Label,
                color = C.Muted,
            )
        }
    }
    val canPreview = remember(t) { preview.canPreview() }
    if (!canPreview) {
        GroupTitle("预览权限", k++)
        GroupCard(k++) {
            ListRow(
                Row1(
                    Ic.Grid,
                    "悬浮窗权限",
                    "去授权",
                    sub = "拖动滑杆时的边缘预览需要悬浮窗，或启用 FlowGlass 无障碍服务",
                ) {
                    Perms.all.firstOrNull { it.key == "overlay" }?.let { item ->
                        (item.grant as? Grant.Page)?.let { grant -> Perms.open(ctx, grant.intent(ctx)) }
                    }
                },
                false,
            )
        }
    }
    NoteCard(
        k,
        "拖动滑杆会显示约 2.6 秒的边缘预览。厚度和长度同时作用于 Root 识别与 system_server 过滤器；过滤器代码刚更新过时需重启一次。",
    )
}

@Composable
private fun LicensesPage(state: AppState) {
    val ctx = LocalContext.current
    fun open(url: String) {
        runCatching { ctx.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url))) }
    }
    var k = 0
    GroupTitle("图标", k++)
    GroupCard(k++) {
        ListRow(Row1(Ic.Grid, "Tabler Icons", "查看", "6,898 个图标 · MIT · tabler.io/icons") {
            state.settingsPage = SettingsPage.LicenseTabler
        }, true)
        ListRow(Row1(Ic.Puzzle, "Lucide", "查看", "2,181 个图标 · ISC · lucide.dev") {
            state.settingsPage = SettingsPage.LicenseLucide
        }, false)
    }
    GroupTitle("界面与图形", k++)
    GroupCard(k++) {
        ListRow(Row1(Ic.Layers, "Miuix", "Apache-2.0", sub = "HyperOS 风格组件库") {
            open("https://github.com/compose-miuix-ui/miuix")
        }, true)
        ListRow(Row1(Ic.Bolt, "AndroidLiquidGlass", "Apache-2.0", sub = "液态玻璃与背板效果") {
            open("https://github.com/Kyant0/AndroidLiquidGlass")
        }, true)
        ListRow(Row1(Ic.Gauge, "graphics-shapes", "Apache-2.0", sub = "Material 形状") {
            open("https://developer.android.com/jetpack/androidx/releases/graphics")
        }, true)
        ListRow(Row1(Ic.Terminal, "sora-editor", "LGPL-2.1", sub = "脚本代码编辑器与 TextMate 高亮") {
            open("https://github.com/Rosemoe/sora-editor")
        }, false)
    }
    NoteCard(k, "Tabler 与 Lucide 的完整许可证随应用分发，可点击条目在应用内查看；其余项目点击后在浏览器打开主页。")
}

/** Full license text bundled with the icon assets, shown in-app. */
@Composable
private fun LicensePage(asset: String, project: String, url: String) {
    val ctx = LocalContext.current
    val text by produceState("正在读取许可证…") {
        value = withContext(Dispatchers.IO) {
            runCatching {
                ctx.assets.open("icons/licenses/$asset.txt").use { it.readBytes().decodeToString() }
            }.getOrDefault("无法读取许可证文本。")
        }
    }
    var k = 0
    GroupTitle(project, k++)
    GroupCard(k++) {
        ListRow(Row1(Ic.Link, "$project 主页", sub = url) {
            runCatching {
                ctx.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url)))
            }
        }, false)
    }
    GroupTitle("许可证全文", k++)
    GroupCard(k++) {
        Column(Modifier.padding(20.dp)) {
            T(text, Type.Caption, color = C.OnSurfaceVar)
        }
    }
    NoteCard(k, "此文本来自随应用打包的 $project 上游许可证。再分发或修改图标时请保留版权与许可声明。")
}

@Composable
private fun UiStylePage() {
    val ctx = LocalContext.current
    var k = 0
    GroupTitle("界面风格", k++)
    GroupCard(k++) {
        UiStyle.entries.forEachIndexed { index, style ->
            ListRow(
                Row1(
                    ic = if (style == UiStyle.GLASS) Ic.Layers else Ic.Grid,
                    label = style.label,
                    sub = style.description,
                    onClick = {
                        AppStyle.current = style
                        AppearanceSettings.writeUiStyle(ctx, style)
                    },
                ),
                divider = index < UiStyle.entries.lastIndex,
            ) {
                if (AppStyle.current == style) LineIcon(Ic.Check, C.Primary, 20.dp)
            }
        }
    }
    NoteCard(k, "切换会立即应用到整个 App。两种风格共用同一套数据、规则与权限，不改变任何行为。")
}

@Composable
private fun AppearancePage(mode: ThemeMode, onModeChange: (ThemeMode) -> Unit) {
    var k = 0
    GroupTitle("外观", k++)
    GroupCard(k++) {
        ThemeMode.entries.forEachIndexed { i, option ->
            ListRow(
                Row1(
                    ic = option.icon(),
                    label = option.label,
                    sub = option.description,
                    onClick = { onModeChange(option) },
                ),
                divider = i < ThemeMode.entries.lastIndex,
            ) {
                if (option == mode) LineIcon(Ic.Check, C.Primary, 20.dp)
            }
        }
    }
    NoteCard(k, "跟随系统会随 Android 的深色模式即时切换；选择浅色或深色后，App 会记住你的选择。")
}

internal fun appVersionName(ctx: Context): String = runCatching {
    val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        ctx.packageManager.getPackageInfo(ctx.packageName, PackageManager.PackageInfoFlags.of(0))
    } else {
        @Suppress("DEPRECATION")
        ctx.packageManager.getPackageInfo(ctx.packageName, 0)
    }
    info.versionName
}.getOrNull().orEmpty().ifBlank { "—" }

private fun keepAliveReady(ctx: Context): Int {
    var n = 0
    if (KeepAlive.isIgnoringBattery(ctx)) n++
    if (Perms.all.first { it.key == "notify" }.check(ctx)) n++
    return n
}

// ================================================================ Runtime environment hub

@Composable
private fun RuntimeEnvironmentPage(state: AppState) {
    val ctx = LocalContext.current
    val t = tick()
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var snapshot by remember { mutableStateOf(LayerStatus.current()) }
    val headline = LayerHeadline.of(snapshot)
    val granted = remember(t) { Perms.all.count { it.check(ctx) } }
    val keepReady = remember(t) { keepAliveReady(ctx) }
    val a11yTargets = remember(t) { com.flowglass.demo.system.a11y.A11yKeepAliveSettings.targets(ctx).size }
    val lsposed = remember(t) { ModuleStatus.isActive() }

    LaunchedEffect(Unit) {
        // Entering this page must not depend on FlowApp.onCreate: if the hook loaded while the
        // process was already alive, this state broadcast lets it replay its loaded announcement.
        SystemHookSettings.broadcastState(ctx)
        val info = Root.check(request = false)
        state.root = if (state.root?.granted == true) state.root else info
        snapshot = LayerStatus.refresh(requestRoot = false, systemHookReady = SystemHookSettings.isAlive(ctx))
    }

    val root = state.root
    val rootGranted = root?.granted == true
    val rootLabel = when {
        rootGranted -> "已授权"
        root?.suFound == true -> "待授权"
        else -> "未检测到"
    }
    val lsposedLabel = if (lsposed) "已激活" else "未激活"
    val privilegedValue = when {
        rootGranted && lsposed -> "已就绪"
        rootGranted -> "Root 已授权"
        lsposed -> "LSPosed 已激活"
        else -> "未启用"
    }
    val keepSummary = buildString {
        append(if (keepReady >= 2) "白名单就绪" else "白名单 $keepReady/2")
        if (a11yTargets > 0) append(" · 无障碍 $a11yTargets 项")
    }

    var k = 0
    StatusCard(
        k++, Ic.Layers, "当前层级",
        headline.pill,
        headline.ok,
        headline.big, headline.unit,
        listOf("动作：${headline.actionLabel}", "事件：${headline.eventLabel}"),
        busy = busy,
        action = {
            EditorPill("刷新状态", "重新检测各层状态") {
                if (!busy) {
                    SystemHookSettings.broadcastState(ctx)
                    scope.launch {
                        busy = true
                        val info = Root.check(request = false)
                        state.root = if (state.root?.granted == true) state.root else info
                        snapshot = LayerStatus.refresh(requestRoot = false, systemHookReady = SystemHookSettings.isAlive(ctx))
                        busy = false
                    }
                }
            }
        },
    )
    GroupTitle("环境配置", k++)
    GroupCard(k++) {
        ListRow(
            Row1(
                Ic.Lock,
                "权限管理",
                "$granted/${Perms.all.size} 已授权",
                sub = "查看每项权限用途，已授 Root 时可一键补齐",
                valueColor = if (granted == Perms.all.size) C.GoodText else C.Muted,
            ) { state.settingsPage = SettingsPage.Permissions },
            true,
        )
        ListRow(
            Row1(
                Ic.Shield,
                "后台与无障碍保活",
                keepSummary,
                sub = "电池优化、自启动白名单与无障碍服务保活",
                valueColor = if (keepReady >= 2) C.GoodText else C.Muted,
            ) { state.settingsPage = SettingsPage.KeepAlive },
            true,
        )
        ListRow(
            Row1(
                Ic.Key,
                "Root 与 LSPosed",
                privilegedValue,
                sub = "Root：$rootLabel · LSPosed：$lsposedLabel",
                valueColor = if (rootGranted || lsposed) C.GoodText else C.Muted,
            ) { state.settingsPage = SettingsPage.Privileged },
            false,
        )
    }
    GroupTitle("各层状态", k++)
    GroupCard(k++) {
        ListRow(
            Row1(
                Ic.Shield,
                "普通",
                snapshot.normal.label(),
                sub = "应用进程内实现；具体权限按组件声明检查",
                valueColor = if (snapshot.normal == LayerState.READY) C.GoodText else C.Muted,
            ),
            true,
        )
        ListRow(
            Row1(
                Ic.Key,
                "Root",
                snapshot.stateOf(ExecutionLayer.ROOT).label(),
                sub = snapshot.details[ExecutionLayer.ROOT] ?: "未检测",
                valueColor = if (snapshot.stateOf(ExecutionLayer.ROOT) == LayerState.READY) C.GoodText else C.Muted,
            ),
            true,
        )
        ListRow(
            Row1(
                Ic.Puzzle,
                "LSPosed",
                snapshot.stateOf(ExecutionLayer.XPOSED).label(),
                sub = snapshot.details[ExecutionLayer.XPOSED] ?: "未检测",
                valueColor = if (snapshot.stateOf(ExecutionLayer.XPOSED) == LayerState.READY) C.GoodText else C.Muted,
            ),
            false,
        )
    }
    NoteCard(
        k,
        "动作按 Root → 普通选择，事件触发器按 LSPosed → Root → 普通选择。Root 自动路径只复用已有授权，不主动弹授权框；LSPosed 只有在系统前台钩子就绪后才算可用。",
    )
}

// ================================================================ Root & LSPosed (merged)

@Composable
private fun PrivilegedAccessPage(state: AppState) {
    val ctx = LocalContext.current
    val t = tick()
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }

    val active = remember(t) { ModuleStatus.isActive() }
    val version = remember(t) { ModuleStatus.frameworkVersion() }
    val hookStatus = remember(t) { SystemHookSettings.status(ctx) }
    val systemUiStatus = remember(t) { SystemUiSettings.status(ctx) }
    val managerInstalled = remember(t) { ModuleStatus.managerPackage(ctx) != null }

    LaunchedEffect(Unit) {
        if (state.root == null) state.root = Root.check(request = false)
        SystemHookSettings.broadcastState(ctx)
        SystemUiSettings.broadcastConfig(ctx)
    }

    val r = state.root
    val granted = r?.granted == true
    val hookStatusText = when (hookStatus) {
        SystemHookSettings.Status.NOT_LOADED -> "未加载"
        SystemHookSettings.Status.LOADED_DISABLED -> "已加载"
        SystemHookSettings.Status.LOADED_WAITING -> "等待心跳"
        SystemHookSettings.Status.NO_HOOKS -> "检测点缺失"
        SystemHookSettings.Status.FAMILY_UNAVAILABLE -> "事件族缺失"
        SystemHookSettings.Status.READY -> "正常"
    }
    val systemUiStatusText = when (systemUiStatus) {
        SystemUiSettings.Status.NOT_LOADED -> "未连接"
        SystemUiSettings.Status.LOADED_DISABLED -> "已连接"
        SystemUiSettings.Status.LOADED_WAITING -> "等待心跳"
        SystemUiSettings.Status.NO_HOOKS -> "检测点不可用"
        SystemUiSettings.Status.READY -> "正常"
    }

    var k = 0
    StatusCard(
        k++, Ic.Key, "Root 状态",
        when { granted -> "已授权"; r?.suFound == true -> "待授权"; else -> "未检测到" }, granted,
        if (granted) "已授权" else if (r?.suFound == true) "未授权" else "无 Root",
        if (granted) r.uidLine else "",
        listOf(r?.manager ?: "检测中…").filter { it != "—" }.ifEmpty { listOf("未安装 Root 管理器") },
        busy = busy,
        action = {
            PrimaryButton(
                if (granted) "重新检测" else "申请 Root 权限", Ic.Key,
                {
                    if (!busy) scope.launch {
                        busy = true
                        val refreshed = Root.check(request = true, refresh = true)
                        state.root = refreshed
                        LayerStatus.updateRoot(refreshed)
                        busy = false
                    }
                },
                Modifier.fillMaxWidth(),
            )
        },
    )
    GroupTitle("Root 详情", k++)
    GroupCard(k++) {
        ListRow(Row1(Ic.Puzzle, "Root 管理器", r?.manager ?: "—"), true)
        ListRow(Row1(Ic.Terminal, "su 路径", r?.suPath ?: "—"), true)
        ListRow(Row1(Ic.Shield, "当前身份", if (granted) "uid=0 (root)" else "普通应用"), false)
    }

    StatusCard(
        k++, Ic.Puzzle, "LSPosed 模块",
        if (active) "已激活" else "未激活", active,
        if (active) "已激活" else "未激活", "",
        if (active) {
            listOf(
                "Xposed API $version",
                if (ModuleStatus.isModern()) "作用域：本应用 + 系统框架（system）+ 系统界面"
                else "作用域：本应用 + 系统框架（android）+ 系统界面",
            )
        } else listOf("需要 LSPosed 框架"),
        action = {
            PrimaryButton("打开 LSPosed 管理器", Ic.Puzzle, {
                val manager = ModuleStatus.managerPackage(ctx)
                val i = manager?.let { ctx.packageManager.getLaunchIntentForPackage(it) }
                if (i != null) Perms.open(ctx, i) else state_toast(ctx)
            }, Modifier.fillMaxWidth())
        },
    )
    GroupTitle("钩子状态", k++)
    GroupCard(k++) {
        ListRow(
            Row1(
                Ic.Puzzle,
                "系统框架",
                hookStatusText,
                sub = "前台、进程、崩溃、媒体、按键等只读事件",
                valueColor = if (hookStatus == SystemHookSettings.Status.READY) C.GoodText else C.Muted,
            ),
            true,
        )
        ListRow(
            Row1(
                Ic.Grid,
                "SystemUI",
                systemUiStatusText,
                sub = "快速设置磁贴、状态栏拉出、锁屏；需「系统界面」作用域",
                valueColor = if (systemUiStatus == SystemUiSettings.Status.READY) C.GoodText else C.Muted,
            ),
            false,
        )
    }
    if (!active) {
        GroupTitle("激活步骤", k++)
        GroupCard(k++) {
            val steps = listOf(
                Triple("安装并启用模块", "LSPosed 管理器 → 模块 → 流光自动化", managerInstalled || active),
                Triple("勾选作用域", "勾选「流光自动化」「系统框架」和「系统界面」", active),
                Triple("重启设备", "作用域变更后重启；钩子自动生效，无需应用内开关", active),
            )
            steps.forEachIndexed { i, (title, sub, done) ->
                StepRow(i + 1, title, sub, done, i < steps.lastIndex)
            }
        }
    }
    NoteCard(
        k,
        "Root 用于执行 Shell 及系统级动作（一键授予系统权限已整合到「权限管理」页）。LSPosed 作用域勾选并重启后自动生效，应用内没有开关；钩子只读观察系统事件，不读取通知内容。",
    )
}

@Composable
private fun RootGrantDialog(count: Int, busy: Boolean, onCancel: () -> Unit, onConfirm: () -> Unit) {
    Dialog(onDismissRequest = onCancel, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(
            Modifier.fillMaxSize().background(C.ScrimSubtle),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                Modifier.padding(horizontal = 24.dp).widthIn(max = 380.dp).fillMaxWidth()
                    .clip(RoundedRectangle(Corners.Card)).background(C.Card).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                T("用 Root 授予所需权限？", Type.Section, FontWeight.Bold)
                T(
                    "将逐项执行 $count 组固定命令（pm grant、appops、settings put、cmd notification 等），" +
                        "每项执行后都会重新检查结果。此操作不会自动运行，也不会修改规则。",
                    Type.Label,
                    color = C.OnSurfaceVar,
                    lineHeight = LineHeight.BodySm,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(
                        Modifier.weight(1f).heightIn(min = 44.dp).clip(Capsule()).background(C.Tonal)
                            .pressable { onCancel() },
                        contentAlignment = Alignment.Center,
                    ) { T("取消", Type.BodySm, FontWeight.SemiBold) }
                    Box(
                        Modifier.weight(1f).heightIn(min = 44.dp).clip(Capsule()).background(C.Primary)
                            .pressable { if (!busy) onConfirm() },
                        contentAlignment = Alignment.Center,
                    ) { T(if (busy) "执行中…" else "开始授予", Type.BodySm, FontWeight.SemiBold, C.OnPrimary) }
                }
            }
        }
    }
}

private fun state_toast(ctx: Context) {
    android.widget.Toast.makeText(ctx, "未找到 LSPosed 管理器，请从通知栏进入", android.widget.Toast.LENGTH_SHORT).show()
}

@Composable
private fun StepRow(n: Int, title: String, sub: String, done: Boolean, divider: Boolean) {
    Column {
        Row(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(26.dp), contentAlignment = Alignment.Center) {
                if (done) {
                    CheckBadge(true, 26.dp)
                } else {
                    Box(Modifier.size(26.dp).clip(Capsule()).background(C.Tonal), contentAlignment = Alignment.Center) {
                        T("$n", Type.Label, FontWeight.Bold, C.OnSurfaceVar)
                    }
                }
            }
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                T(title, Type.Body, FontWeight.SemiBold, if (done) C.OnSurface else C.OnSurfaceVar)
                T(sub, Type.Caption, color = C.Muted, lineHeight = LineHeight.Tight)
            }
        }
        if (divider) Box(Modifier.padding(start = 60.dp, end = 20.dp).fillMaxWidth().height(1.dp).background(C.Divider))
    }
}

// ================================================================ Permissions

@Composable
private fun PermissionsPage(state: AppState) {
    val ctx = LocalContext.current
    val t = tick()
    val scope = rememberCoroutineScope()
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { SysTick.tick++ }
    val status = remember(t) { Perms.all.associate { it.key to it.check(ctx) } }
    val granted = status.values.count { it }
    val total = Perms.all.size
    val requiredMissing = Perms.all.count { it.required && status[it.key] != true }
    val progress by animateFloatAsState(granted / total.toFloat(), spatial(), label = "permProgress")
    var grantConfirm by remember { mutableStateOf(false) }
    var grantBusy by remember { mutableStateOf(false) }
    var grantResults by remember { mutableStateOf<List<RootGrantResult>>(emptyList()) }

    LaunchedEffect(Unit) {
        if (state.root == null) state.root = Root.check(request = false)
    }
    val rootInfo = state.root
    val rootGranted = rootInfo?.granted == true

    fun request(p: PermItem) {
        if (p.key == "notify" && (Build.VERSION.SDK_INT < 33 ||
                ctx.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) == android.content.pm.PackageManager.PERMISSION_GRANTED)) {
            Perms.open(ctx, android.content.Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, ctx.packageName))
            return
        }
        when (val g = p.grant) {
            is Grant.Runtime -> launcher.launch(g.permissions.toTypedArray())
            is Grant.Page -> Perms.open(ctx, g.intent(ctx))
        }
    }

    var k = 0
    StatusCard(
        k++, Ic.Lock, "授权概况",
        if (requiredMissing == 0) "必需项已齐" else "缺 $requiredMissing 项必需", requiredMissing == 0,
        "$granted/$total", "项已授予",
        listOf("必需 ${Perms.all.count { it.required }} 项", "可选 ${Perms.all.count { !it.required }} 项"),
        busy = grantBusy,
        action = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(Modifier.fillMaxWidth().height(8.dp).clip(Capsule()).background(C.Tonal)) {
                    Box(Modifier.fillMaxWidth(progress).height(8.dp).clip(Capsule()).background(C.Primary))
                }
                if (rootGranted) {
                    PrimaryButton(
                        if (granted < total) "用 Root 一键授予缺失权限" else "用 Root 重新校对权限",
                        Ic.Shield,
                        { if (!grantBusy) grantConfirm = true },
                        Modifier.fillMaxWidth(),
                    )
                }
            }
        },
    )
    if (grantResults.isNotEmpty()) {
        GroupTitle("上次授予结果", k++)
        GroupCard(k++) {
            grantResults.forEachIndexed { i, result ->
                ListRow(
                    Row1(
                        Ic.Shield,
                        result.label,
                        value = if (result.success) "成功" else "失败",
                        sub = result.detail,
                        valueColor = if (result.success) C.GoodText else C.Bad,
                    ),
                    divider = i < grantResults.lastIndex,
                )
            }
        }
    }
    listOf(true to "必需权限", false to "可选权限").forEach { (req, title) ->
        val items = Perms.all.filter { it.required == req }
        GroupTitle(title, k++)
        GroupCard(k++) {
            items.forEachIndexed { i, p ->
                val ok = status[p.key] == true
                ListRow(Row1(p.ic, p.name, sub = p.purpose), i < items.lastIndex) {
                    StatusPillButton(if (ok) "已授予" else "去授权", !ok) { request(p) }
                }
            }
        }
    }
    NoteCard(k++, "每项权限都只用于上面写明的用途，不收集、不上传任何数据。授权后返回本页会自动刷新状态。")
    if (grantConfirm && rootInfo != null) {
        RootGrantDialog(
            count = RootGrants.specs(ctx).size,
            busy = grantBusy,
            onCancel = { if (!grantBusy) grantConfirm = false },
            onConfirm = {
                if (!grantBusy) {
                    grantConfirm = false
                    scope.launch {
                        grantBusy = true
                        grantResults = runCatching {
                            RootGrants.grant(ctx, rootInfo)
                        }.getOrElse { error ->
                            listOf(
                                RootGrantResult(
                                    key = "root_grants",
                                    label = "Root 辅助授权",
                                    success = false,
                                    detail = error.message ?: "执行失败",
                                ),
                            )
                        }
                        grantBusy = false
                        SysTick.tick++
                        AppRuntime.of(ctx).state?.permissionsEpoch =
                            (AppRuntime.of(ctx).state?.permissionsEpoch ?: 0) + 1
                    }
                }
            },
        )
    }
}


// ================================================================ backup & restore

@Composable
private fun BackupRestorePage(
    state: AppState,
    themeMode: ThemeMode,
    onThemeModeChange: (ThemeMode) -> Unit,
) {
    val context = LocalContext.current
    val runtime = remember(context) { AppRuntime.of(context.applicationContext) }
    val scope = rememberCoroutineScope()
    var pending by remember { mutableStateOf<ParsedImport?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }
    // The system file picker can outlive the Activity. Keep the payload in AppState: it survives
    // recreation without putting a multi-megabyte backup into the saved-state Bundle.
    val exportText = state.pendingExportText
    var safetyFiles by remember { mutableStateOf<List<File>?>(null) }
    var restoring by remember { mutableStateOf(false) }
    var restoreJob by remember { mutableStateOf<Job?>(null) }
    var restoreError by remember { mutableStateOf<String?>(null) }
    // Once the durable repair write starts, dismissing must not cancel it: a committed document
    // that never reaches the UI would resurface on the next launch. The window is milliseconds.
    var committing by remember { mutableStateOf(false) }
    // Single-command append has the same window: keep the dialog open until the write and the
    // publication have both finished, so no committed import is left without its success notice.
    var importing by remember { mutableStateOf(false) }
    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json"),
    ) { uri ->
        val text = state.pendingExportText
        state.pendingExportText = null
        if (uri != null && text == null) {
            notice = "导出内容已失效，请重新导出"
        }
        if (uri != null && text != null) {
            scope.launch {
                val error = runCatching {
                    withContext(Dispatchers.IO) {
                        context.contentResolver.openOutputStream(uri)?.bufferedWriter()?.use { it.write(text) }
                            ?: error("无法打开目标文件")
                    }
                }.exceptionOrNull()
                notice = if (error == null) "完整备份已导出" else "导出失败：${error.message.orEmpty()}"
            }
        }
    }
    fun open(uri: android.net.Uri, expected: ImportKind) {
        val previewState = AppState(state.snapshot())
        scope.launch {
            try {
                val parsed = withContext(Dispatchers.IO) {
                    val text = context.contentResolver.openInputStream(uri)?.use { readImportText(it) }
                        ?: error("无法读取文件")
                    // 纯文本解析放到 IO 线程：2MB 的合法文件在低端机上也会压住主线程。
                    parseImport(text, previewState)
                }
                require(parsed.kind == expected) {
                    if (expected == ImportKind.BACKUP) "这不是完整备份文件" else "这是完整备份文件，请使用「从备份恢复」"
                }
                pending = parsed
                notice = null
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                notice = "读取失败：${error.message.orEmpty()}"
            }
        }
    }
    val commandLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { open(it, ImportKind.COMMAND) }
    }
    val backupLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { open(it, ImportKind.BACKUP) }
    }

    var k = 0
    GroupTitle("备份与恢复", k++)
    GroupCard(k++) {
        ListRow(
            Row1(Ic.Share, "导出完整备份", sub = "全部指令、全局变量和设置") {
                runCatching { exportBackupJson(state, themeMode, readBackupAppSettings(context)) }
                    .onSuccess { text ->
                        state.pendingExportText = text
                        val stamp = SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date())
                        exportLauncher.launch("flowglass-backup-$stamp.json")
                    }
                    .onFailure { notice = "导出失败：${it.message.orEmpty()}" }
            },
            true,
        )
        ListRow(
            Row1(Ic.Copy, "从文件导入指令", sub = "导入前会预览内容，不会覆盖现有指令") {
                commandLauncher.launch(arrayOf("application/json", "text/plain", "application/octet-stream"))
            },
            true,
        )
        ListRow(
            Row1(Ic.Copy, "从剪贴板导入", sub = "JSON 文本；导入前会预览") {
                val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                val text = clipboard?.primaryClip?.takeIf { it.itemCount > 0 }
                    ?.getItemAt(0)?.coerceToText(context)?.toString()
                if (text.isNullOrBlank()) {
                    notice = "剪贴板里没有可导入的文本"
                } else {
                    val previewState = AppState(state.snapshot())
                    scope.launch {
                        try {
                            val parsed = withContext(Dispatchers.IO) { parseImport(text, previewState) }
                            require(parsed.kind == ImportKind.COMMAND) { "剪贴板是完整备份，请使用「从备份恢复」" }
                            pending = parsed
                        } catch (cancel: CancellationException) {
                            throw cancel
                        } catch (error: Exception) {
                            notice = "导入失败：${error.message.orEmpty()}"
                        }
                    }
                }
            },
            true,
        )
        ListRow(
            Row1(Ic.Refresh, "从备份恢复", sub = "恢复前自动备份当前数据") {
                backupLauncher.launch(arrayOf("application/json", "text/plain", "application/octet-stream"))
            },
            true,
        )
        ListRow(
            Row1(Ic.Refresh, "选择恢复前自动副本", sub = "查看本机保存的安全副本，预览后确认恢复") {
                val previewState = AppState(state.snapshot())
                scope.launch {
                    try {
                        safetyFiles = withContext(Dispatchers.IO) {
                            listSafetyBackups(File(context.filesDir, "backups"), previewState)
                        }
                        notice = null
                    } catch (cancel: CancellationException) {
                        throw cancel
                    } catch (error: Exception) {
                        notice = "读取副本失败：${error.message.orEmpty()}"
                    }
                }
            },
            false,
        )
    }
    NoteCard(k++, "导入的文件一律视为不可信，导入预览会列出触发器、条件和任务；含 Root Shell、HTTP 请求、执行另一条指令或脚本时会用红色提示，Root-only 动作会标注「需要 Root」。自动指令导入后默认关闭。备份包含 App 内设置，但不包含 Root 授权；恢复失败不会发布新状态，无法核验磁盘回滚时会停止保存并提示重新恢复可靠的备份。")
    notice?.let { NoteCard(k++, it) }

    safetyFiles?.let { files ->
        Dialog(
            onDismissRequest = { safetyFiles = null },
            properties = DialogProperties(usePlatformDefaultWidth = false),
        ) {
            Column(
                Modifier.fillMaxWidth().padding(24.dp).clip(RoundedRectangle(Corners.Card))
                    .background(C.Card).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                T("恢复前自动副本", Type.Title, FontWeight.Bold)
                Column(
                    Modifier.fillMaxWidth().heightIn(max = 430.dp).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (files.isEmpty()) T("暂无可恢复的安全副本", Type.Label, color = C.Muted)
                    files.forEach { file ->
                        Column(
                            Modifier.fillMaxWidth().clip(RoundedRectangle(Corners.Md)).background(C.Tonal)
                                .pressable {
                                    safetyFiles = null
                                    val previewState = AppState(state.snapshot())
                                    scope.launch {
                                        try {
                                            pending = withContext(Dispatchers.IO) { readSafetyBackup(file, previewState) }
                                            notice = null
                                        } catch (cancel: CancellationException) {
                                            throw cancel
                                        } catch (error: Exception) {
                                            notice = "读取副本失败：${error.message.orEmpty()}"
                                        }
                                    }
                                }.padding(14.dp),
                        ) { T(file.name, Type.Label, FontWeight.SemiBold) }
                    }
                }
                Column(
                    Modifier.fillMaxWidth().clip(Capsule()).background(C.Tonal)
                        .pressable { safetyFiles = null }.padding(horizontal = 16.dp, vertical = 12.dp),
                ) { T("取消", Type.BodySm, FontWeight.SemiBold) }
            }
        }
    }

    pending?.let { parsed ->
        ImportPreviewDialog(
            preview = parsed.preview,
            onDismiss = {
                // Dismissing (button, back or outside tap) during a restore or append cancels the
                // pending action so it can never publish an unexpected state after the dialog closed.
                if (!committing && !importing) {
                    restoreJob?.cancel()
                    restoreJob = null
                    restoring = false
                    restoreError = null
                    pending = null
                }
            },
            confirmBusy = restoring || importing,
            statusMessage = restoreError,
            onConfirm = {
                if (!restoring && !importing) {
                    restoreError = null
                    if (parsed.kind == ImportKind.BACKUP) {
                        // Capture immutable inputs on main; all serialization and disk I/O below
                        // run on Dispatchers.IO so a slow safety copy cannot block the UI.
                        val attempt = runCatching { restoreSafetyInput(context, state) }
                        val input = attempt.getOrNull()
                        if (input == null) {
                            notice = "操作失败，原数据未改变：" + attempt.exceptionOrNull()?.message.orEmpty()
                        } else {
                            restoring = true
                            // LAZY so `job` is initialized before a synchronous failure can reach
                            // finally; the identity check keeps a dismissed run from clearing a
                            // newer one.
                            lateinit var job: Job
                            job = scope.launch(start = CoroutineStart.LAZY) {
                                try {
                                    val safety = withContext(Dispatchers.IO) {
                                        writeRestoreSafety(File(context.filesDir, "backups"), input)
                                    }
                                    // Durable repair transaction before anything becomes live: a
                                    // restore that cannot be written must not report success.
                                    committing = true
                                    // The durable write happens with saving still blocked; the state
                                    // becomes live inside the transaction, and only then does saving
                                    // resume. A flush in between cannot queue the old document.
                                    val restored = parsed.converted.disarmedAfterRestore()
                                    val preserved = runtime.commitRestore(
                                        restored,
                                        // Consent bookkeeping can fail; it must do so before the
                                        // disk write and before the live document is torn down.
                                        beforePublish = {
                                            JavaCodeGate.markImported(
                                                context,
                                                restored.autoCmds + restored.oneTaps,
                                            )
                                        },
                                    ) {
                                        state.replaceWith(restored)
                                        // The old failure banner no longer describes the store.
                                        state.storageError = null
                                    }
                                    if (pending === parsed) pending = null
                                    val settingsError = runCatching {
                                        val theme = parsed.preview.themeMode
                                        if (theme != null) {
                                            AppearanceSettings.write(context, theme)
                                            onThemeModeChange(theme)
                                        }
                                        // Background capabilities are not implied by restoring data.
                                        parsed.settings?.let { applyBackupAppSettings(context, it.appSettings, includeBackground = false) }
                                    }.exceptionOrNull()
                                    val kept = preserved?.let { "；修复前存档保留为 ${it.name}" }.orEmpty()
                                    notice = if (settingsError == null) {
                                        "已恢复备份并写入本地存档；自动指令与引擎已保持关闭，请检查后手动开启。原数据已保存到 ${safety.name}$kept"
                                    } else {
                                        "已恢复备份并写入本地存档；自动指令与引擎已保持关闭，请检查后手动开启。原数据已保存到 ${safety.name}$kept（外观未能应用：${settingsError.message.orEmpty()}）"
                                    }
                                } catch (cancel: CancellationException) {
                                    throw cancel
                                } catch (rollbackUnknown: RestoreRollbackUnknownException) {
                                    // Never claim the old data is intact when the rollback could not
                                    // be verified; the message already says saving is stopped.
                                    restoreError = rollbackUnknown.message.orEmpty()
                                    notice = restoreError
                                } catch (error: Exception) {
                                    restoreError = "恢复失败，原数据未改变：${error.message.orEmpty()}"
                                    notice = restoreError
                                } finally {
                                    committing = false
                                    if (restoreJob === job) {
                                        restoreJob = null
                                        restoring = false
                                    }
                                }
                            }
                            restoreJob = job
                            job.start()
                        }
                    } else {
                        // The append is durable before it is live: report success only after the
                        // write and its read-back verification have both completed.
                        importing = true
                        // LAZY so `job` is initialized before a synchronous protected-store
                        // rejection; the identity check keeps a stale run from clearing a newer one.
                        lateinit var job: Job
                        job = scope.launch(start = CoroutineStart.LAZY) {
                            try {
                                val count = parsed.preview.commands.size
                                runtime.commitCommandImport(
                                    state,
                                    parsed,
                                    beforePublish = {
                                        JavaCodeGate.markImported(
                                            context,
                                            parsed.converted.autoCmds + parsed.converted.oneTaps,
                                        )
                                    },
                                )
                                notice = "已导入 $count 条指令，已写入本地存档"
                                state.storageError = null
                                if (pending === parsed) pending = null
                            } catch (cancel: CancellationException) {
                                throw cancel
                            } catch (error: Exception) {
                                restoreError = "操作失败，原数据未改变：${error.message.orEmpty()}"
                                notice = restoreError
                            } finally {
                                if (restoreJob === job) {
                                    restoreJob = null
                                    importing = false
                                }
                            }
                        }
                        restoreJob = job
                        job.start()
                    }
                }
            },
        )
    }
}

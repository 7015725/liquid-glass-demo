package com.flowglass.demo.design

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.flowglass.demo.ui.Corners
import com.flowglass.demo.ui.DarkPalette
import com.flowglass.demo.ui.GlassTokens
import com.flowglass.demo.ui.LightPalette
import com.flowglass.demo.ui.Palette
import com.flowglass.demo.ui.UiStyle
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.pow

/**
 * Enforces docs/design-system.md. The palette checks are numeric; the source checks freeze the
 * current debt in .github/ui-design-baseline.json and fail whenever it grows. A deliberate change
 * regenerates the baseline with FLOWGLASS_UI_BASELINE_UPDATE=1 (see the doc).
 */
class UiDesignSpecTest {
    // ---------------------------------------------------------------- palette

    @Test
    fun surfaceLadderKeepsLayersDistinguishable() {
        verifyLadder(LightPalette, minCardOverBg = 1.25, minTonalOverCard = 1.12)
        verifyLadder(DarkPalette, minCardOverBg = 1.20, minTonalOverCard = 1.12)
    }

    @Test
    fun textStaysReadableOnEverySurface() {
        for (style in UiStyle.entries) {
            for (dark in listOf(false, true)) {
                val palette = style.palette(dark)
                atLeast(palette.onSurface, palette.card, 7.0, "$style ${palette.name}: 正文/卡片")
                atLeast(palette.onSurfaceVar, palette.card, 4.5, "$style ${palette.name}: 次要文字/卡片")
                atLeast(palette.muted, palette.card, 4.5, "$style ${palette.name}: 弱化文字/卡片")
                atLeast(palette.muted, palette.tonal, 4.5, "$style ${palette.name}: 弱化文字/内嵌")
                atLeast(palette.primary, palette.primarySoft, 4.5, "$style ${palette.name}: 主色/主色浅底")
                atLeast(palette.goodText, palette.goodSoft, 4.5, "$style ${palette.name}: 成功文字/成功浅底")
                atLeast(palette.bad, palette.badSoft, 4.5, "$style ${palette.name}: 危险文字/危险浅底")
                atLeast(palette.mid, palette.midSoft, 4.5, "$style ${palette.name}: 提示文字/提示浅底")
                atLeast(palette.warnText, palette.warnSoft, 4.5, "$style ${palette.name}: 警告文字/警告浅底")
                atLeast(palette.onPrimary, palette.primary, 4.5, "$style ${palette.name}: 主色按钮文字")
                atLeast(palette.onBad, palette.bad, 4.5, "$style ${palette.name}: 危险按钮文字")
            }
        }
    }

    private fun verifyLadder(palette: Palette, minCardOverBg: Double, minTonalOverCard: Double) {
        val cardOverBg = contrast(palette.card, palette.bg)
        val tonalOverCard = contrast(palette.tonal, palette.card)
        assertTrue(
            "${palette.name}: 卡片与页面只有 ${fmt(cardOverBg)}:1，至少需要 $minCardOverBg:1。" +
                "层次靠明度，不靠阴影。",
            cardOverBg >= minCardOverBg,
        )
        assertTrue(
            "${palette.name}: 内嵌块与卡片只有 ${fmt(tonalOverCard)}:1，至少需要 $minTonalOverCard:1。",
            tonalOverCard >= minTonalOverCard,
        )
        assertTrue(
            "${palette.name}: 主色浅底与卡片几乎没有区别（${fmt(contrast(palette.primarySoft, palette.card))}:1），" +
                "选中态必须能被看出来。",
            contrast(palette.primarySoft, palette.card) >= 1.05 || contrast(palette.primarySoft, palette.bg) >= 1.05,
        )
    }

    private fun atLeast(foreground: Color, background: Color, minimum: Double, label: String) {
        val ratio = contrast(foreground, background)
        assertTrue("$label 只有 ${fmt(ratio)}:1，低于 $minimum:1", ratio >= minimum)
    }

    // ---------------------------------------------------------------- source rules

    @Test
    fun glassTokensStayWithinShaderLimits() {
        // The refraction height must not exceed the smallest corner radius or corners tear.
        assertTrue(
            "LensHeight ${GlassTokens.LensHeight} 超过最小圆角 ${Corners.Md}",
            GlassTokens.LensHeight <= Corners.Md,
        )
        assertTrue(
            "PanelLensHeight ${GlassTokens.PanelLensHeight} 超过最小圆角 ${Corners.Md}",
            GlassTokens.PanelLensHeight <= Corners.Md,
        )
        assertTrue(
            "LensAmount ${GlassTokens.LensAmount} 超过 48dp 控件高度",
            GlassTokens.LensAmount <= 48.dp,
        )
        assertTrue(
            "PanelLensAmount ${GlassTokens.PanelLensAmount} 超过 56dp",
            GlassTokens.PanelLensAmount <= 56.dp,
        )
        assertTrue("Grain 应保持在 0..0.15 之间", GlassTokens.Grain in 0f..0.15f)
    }

    @Test
    fun sourceStylingMatchesTheFrozenBaseline() {
        val found = RULES.associateWith { rule -> countViolations(rule) }
        val baseline = readBaseline()
        if (System.getenv("FLOWGLASS_UI_BASELINE_UPDATE") == "1") {
            writeBaseline(found)
            println("已重写 .github/ui-design-baseline.json：请检查 diff 后再提交。")
            return
        }
        val problems = mutableListOf<String>()
        for ((rule, counts) in found) {
            val allowed = baseline[rule].orEmpty()
            for ((file, count) in counts) {
                val budget = allowed[file] ?: 0
                if (count > budget) {
                    problems += "$rule: $file 现有 $count 处，基线只允许 $budget 处"
                }
            }
        }
        if (problems.isNotEmpty()) {
            throw AssertionError(
                "违反 docs/design-system.md：\n" + problems.joinToString("\n") +
                    "\n\n请改用 token；确属历史遗留时，用 FLOWGLASS_UI_BASELINE_UPDATE=1 重算基线并说明原因。",
            )
        }
    }

    @Test
    fun crossDeviceAndOsCompatibilityContractsHold() {
        val res = REPO_ROOT.resolve("androidApp/src/main/res")
        val v29 = File(res, "values-v29/themes.xml")
        assertTrue("缺少 values-v29/themes.xml", v29.isFile)
        assertTrue(
            "API 29+ 必须在主题里关闭 OEM 强制深色（forceDarkAllowed=false）",
            v29.readText().contains("forceDarkAllowed\">false<"),
        )
        val night = File(res, "values-night/themes.xml")
        assertTrue("缺少深色启动主题 values-night/themes.xml", night.isFile)
        val nightText = night.readText()
        assertTrue("深色启动主题必须关闭浅色状态栏以消除闪白", nightText.contains("windowLightStatusBar\">false<"))
        assertTrue(
            "深色启动背景必须是深色资源值",
            Regex("""<color name="bg">#[0-9A-Fa-f]{6}</color>""").containsMatchIn(nightText) &&
                !nightText.contains("#FFFFFF", ignoreCase = true),
        )

        val compat = SRC_DIR.resolve("system/DisplayWindowCompat.kt")
        assertTrue("缺少统一全屏窗口兼容 helper", compat.isFile)
        val compatText = compat.readText()
        assertTrue("ALWAYS 必须仅用于 API 30+ 分支", "sdkInt >= Build.VERSION_CODES.R" in compatText)
        SRC_DIR.walkTopDown().filter { it.isFile && it.extension == "kt" }.forEach { file ->
            if ("LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS" !in file.readText()) return@forEach
            assertTrue(
                "只有 DisplayWindowCompat 可以出现 ALWAYS，${file.name} 必须复用 helper",
                file.name == "DisplayWindowCompat.kt",
            )
        }
        assertTrue(
            "禁止在 API 28/29 分支使用 ALWAYS",
            !Regex("""SDK_INT\s*>=\s*(?:28|Build\.VERSION_CODES\.P)[\s\S]{0,240}LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS""")
                .containsMatchIn(compatText),
        )

        val overlays = SRC_DIR.resolve("system/exec/ActionOverlays.kt").readText()
        assertTrue(
            "OverlayHost 必须提供 NavigationEventDispatcherOwner 与 OverlayNavigationOwnerProvider",
            "NavigationEventDispatcherOwner" in overlays && "OverlayNavigationOwnerProvider" in overlays,
        )
        assertTrue(
            "LiquidBottomTabs 必须走 glassFill 降级填充",
            "glassFill(" in SRC_DIR.resolve("liquid/LiquidBottomTabs.kt").readText(),
        )

        val receiverCall = Regex("""(?<!ContextCompat\.)\bregisterReceiver\s*\(""")
        val stickyBattery = Regex("""registerReceiver\s*\(\s*null\s*,""")
        SRC_DIR.walkTopDown().filter { it.isFile && it.extension == "kt" }.forEach { file ->
            val text = file.readText()
            var searchFrom = 0
            while (true) {
                val match = receiverCall.find(text, searchFrom) ?: break
                searchFrom = match.range.last + 1
                if (stickyBattery.find(text, match.range.first)?.range?.first == match.range.first) continue
                val window = text.substring(
                    maxOf(0, match.range.first - 420),
                    minOf(text.length, match.range.last + 520),
                )
                val guarded = "RECEIVER_EXPORTED" in window || "RECEIVER_NOT_EXPORTED" in window ||
                    "receiverFlags(" in window || "SDK_INT >= 33" in window ||
                    "SDK_INT >= Build.VERSION_CODES.TIRAMISU" in window
                assertTrue(
                    "${file.name} 的动态 registerReceiver 必须显式声明导出标志或使用 API 33+ 兼容分支",
                    guarded,
                )
            }
        }
    }

    @Test
    fun glassBlurStaysOnFloatingChrome() {
        val offenders = uiSources().filter { file ->
            file.name !in GLASS_FILES && "drawBackdrop(" in file.readText()
        }.map { it.name }
        assertTrue(
            "玻璃模糊只允许用于浮动层（导航、顶栏、面板、菜单、按钮），内容卡片必须不透明；违规文件：$offenders",
            offenders.isEmpty(),
        )
    }

    @Test
    fun settingsFlatLayoutAndBottomScrimFollowUxSpec() {
        val appSource = stripComments(UI_DIR.resolve("App.kt").readText())
        assertTrue(
            "设置体系（page >= 30）必须走纯平容器 PageColumn(flat = page >= 30)",
            "flat = page >= 30" in appSource,
        )
        val glassShell = stripComments(UI_DIR.resolve("GlassShellChrome.kt").readText())
        val miuixShell = stripComments(UI_DIR.resolve("MiuixShellChrome.kt").readText())
        assertTrue(
            "Miuix 实底底栏禁止叠画底部渐隐遮罩；底部渐变仅允许在 usesGlassBackdrop 主题的玻璃壳层渲染",
            Regex("""if\s*\([^)]*AppStyle\.current\.usesGlassBackdrop[^)]*\)\s*Box\(.{0,260}Brush\.verticalGradient""", RegexOption.DOT_MATCHES_ALL)
                .containsMatchIn(glassShell),
        )
        assertTrue(
            "Miuix 壳层不得出现底部渐隐遮罩或玻璃顶栏",
            "Brush.verticalGradient" !in miuixShell && "drawBackdrop(" !in miuixShell,
        )
        val couiShell = stripComments(UI_DIR.resolve("CouiShellChrome.kt").readText())
        assertTrue(
            "COUI 壳层禁止进入环境光斑或底部渐隐遮罩",
            "AmbientBackground" !in couiShell && "Brush.verticalGradient" !in couiShell,
        )
        assertTrue("COUI 壳层不得引用 MiuixTheme", "MiuixTheme" !in couiShell)
        val settingsSource = stripComments(UI_DIR.resolve("SettingsScreens.kt").readText())
        val groupCardBlock = settingsSource.substringAfter("internal fun GroupCard(").substringBefore("internal fun NoteCard(")
        assertTrue(
            "设置页 GroupCard 必须保持纯平通栏列表，禁止使用 MiuixCard 或卡片背景",
            "MiuixCard(" !in groupCardBlock && "Corners.Card" !in groupCardBlock,
        )
    }

    @Test
    fun logCenterExposesOnlySingleMasterSwitch() {
        val logCenter = stripComments(UI_DIR.resolve("LogCenterPage.kt").readText())
        val logViewer = stripComments(UI_DIR.resolve("LogChannelViewerPage.kt").readText())
        assertTrue(
            "日志中心必须保留唯一总开关「启用日志记录」",
            "\"启用日志记录\"" in logCenter,
        )
        assertTrue(
            "日志中心与单通道页不得暴露分通道开关或 HTTP 头/正文开关",
            "ToggleRow(" !in logCenter &&
                "ToggleRow(" !in logViewer &&
                "LiquidToggle(" !in logViewer &&
                "记录 HTTP 请求头与正文" !in logCenter &&
                "记录 HTTP 请求头与正文" !in logViewer &&
                "记录事件正文" !in logCenter,
        )
    }

    @Test
    fun detailSubpagesDoNotDuplicateTopBarGroupTitles() {
        val appearance = stripComments(UI_DIR.resolve("Appearance.kt").readText())
        val settings = stripComments(UI_DIR.resolve("SettingsScreens.kt").readText())
        val logViewer = stripComments(UI_DIR.resolve("LogChannelViewerPage.kt").readText())
        val quickPanels = stripComments(UI_DIR.resolve("QuickPanelsSettingsPage.kt").readText())
        val quickTiles = stripComments(UI_DIR.resolve("QuickTilesSettingsPage.kt").readText())
        val forbidden = listOf(
            "Appearance.kt" to (appearance to listOf("GroupTitle(\"外观\")", "GroupTitle(\"主题\")", "GroupTitle(\"界面风格\")")),
            "SettingsScreens.kt" to (settings to listOf("GroupTitle(\"备份与恢复\")")),
            "LogChannelViewerPage.kt" to (logViewer to listOf("GroupTitle(channel.title)")),
            "QuickPanelsSettingsPage.kt" to (quickPanels to listOf("GroupTitle(\"快捷面板\")")),
            "QuickTilesSettingsPage.kt" to (quickTiles to listOf("GroupTitle(\"快捷磁贴\")", "GroupTitle(\"快捷磁贴配置\")")),
        )
        val hits = forbidden.flatMap { (file, pair) ->
            pair.second.filter { it in pair.first }.map { "$file: $it" }
        }
        assertTrue(
            "详情页 DetailTopBar 已显示页面名，禁止在正文重复同名 GroupTitle：$hits",
            hits.isEmpty(),
        )
    }

    @Test
    fun motionDialogsMenusAndPanelsUseNativeHosts() {
        val rawDialog = Regex("""(?<![A-Za-z0-9_.])Dialog\(""")
        val dialogOffenders = uiSources()
            .filter { it.name != "AppDialog.kt" }
            .filter { rawDialog.containsMatchIn(stripComments(it.readText())) }
            .map { it.name }
        assertTrue(
            "业务页面不得直接使用平台 Dialog，统一走 AppDialog：$dialogOffenders",
            dialogOffenders.isEmpty(),
        )
        val appDialog = stripComments(UI_DIR.resolve("AppDialog.kt").readText())
        assertTrue("AppDialog 的 Miuix 分支必须使用 WindowDialog", "WindowDialog(" in appDialog)
        assertTrue("AppDialog 必须保留玻璃分支的退场生命周期", "GlassDialogExitMs" in appDialog)

        val anchored = stripComments(UI_DIR.resolve("AnchoredMenu.kt").readText())
        assertTrue("Miuix 锚点菜单必须使用 WindowListPopup", "WindowListPopup(" in anchored)
        assertTrue("Miuix 菜单行必须使用原生 DropdownImpl", "DropdownImpl(" in anchored)
        assertTrue("玻璃菜单的 raw Popup 只能是例外分支", "if (!show) return" in anchored)

        val panels = stripComments(UI_DIR.resolve("EditorGlassPanels.kt").readText())
        assertTrue("Miuix 底部面板必须使用 WindowBottomSheet", "WindowBottomSheet(" in panels)
        assertTrue("Miuix 居中面板必须复用 AppDialog/WindowDialog", "AppDialog(show = show" in panels)

        val components = stripComments(UI_DIR.resolve("Components.kt").readText())
        val scallop = components.substringAfter("fun ScallopButton(").substringBefore("// ---------------------------------------------------------------- selection controls")
        assertTrue("ScallopButton 必须读取低动效设置", "rememberMotionEnabled()" in scallop)
        assertTrue("ScallopButton 光晕必须受 motionOk 门控", "if (motionOk)" in scallop)
        val app = stripComments(UI_DIR.resolve("App.kt").readText())
        assertTrue("Miuix 3+ 同级标签必须直接切换", "key(activePageKey) { pageContent(activePageKey) }" in app)
        assertTrue("玻璃页面转场必须使用共享 token", "MotionTokens.GlassPageDurationMs" in app)
        val actionOverlays = stripComments(SRC_DIR.resolve("system/exec/ActionOverlays.kt").readText())
        assertTrue(
            "OverlayHost 必须向覆盖窗注入 NavigationEventDispatcherOwner 并转发平台返回",
            "OverlayNavigationOwnerProvider(this@OverlayHost)" in actionOverlays &&
                "navigationInput.backCompleted()" in actionOverlays,
        )
        val floatingTool = stripComments(SRC_DIR.resolve("system/floatingtool/FloatingToolOverlayContent.kt").readText())
        val rawTween = Regex("""tween\(\s*\d+""")
        assertTrue("浮窗动效不得硬编码 tween 毫秒", rawTween.find(floatingTool) == null && rawTween.find(actionOverlays) == null)

        val clipboard = stripComments(SRC_DIR.resolve("system/clipboard/ClipboardOverlayScreen.kt").readText())
        assertTrue(
            "全局浮窗 Miuix 分支必须使用 Miuix Scaffold + OverlayBottomSheet 宿主",
            "MiuixScaffold(" in clipboard && "OverlayBottomSheet(" in clipboard,
        )
        assertTrue("全局浮窗详情必须使用 Miuix OverlayDialog", "OverlayDialog(" in clipboard)
        assertTrue("全局浮窗不再使用筛选标签分页", "TabRowWithContour(" !in clipboard && "FilterChip(" !in clipboard)
        assertTrue("全局浮窗保留搜索与关闭入口", "\"搜索\"" in clipboard && "\"关闭\"" in clipboard)
        assertTrue(
            "全局浮窗关闭后必须等 onDismissFinished 再清理窗口",
            "onDismissFinished = { finishDismiss() }" in clipboard,
        )
        val miuixSearch = clipboard.substringAfter("private fun ClipboardMiuixSearchField(")
            .substringBefore("@Composable\nprivate fun MiuixClipboardDetailDialog")
        assertTrue("全局浮窗 Miuix 搜索框必须使用 ThemedTextField（内部分发 Miuix/COUI）", "ThemedTextField(" in miuixSearch)
        assertTrue("全局浮窗 Miuix 搜索框不得退回 BasicTextField", "BasicTextField(" !in miuixSearch)

        val overlayWindow = stripComments(SRC_DIR.resolve("system/clipboard/ClipboardOverlay.kt").readText())
        assertTrue(
            "全局覆盖窗必须等面板 onDismissFinished 后再移除窗口",
            "onDismissFinished = { finishHide() }" in overlayWindow,
        )
        assertTrue(
            "全局覆盖窗销毁时必须释放全局引用",
            "ClipboardOverlay.onWindowClosed(this)" in overlayWindow,
        )
        assertTrue(
            "全局覆盖窗必须在应用上下文 ComposeView 中提供 NavigationEventDispatcherOwner",
            "OverlayNavigationOwnerProvider(this@OverlayWindow)" in overlayWindow &&
                "LocalNavigationEventDispatcherOwner provides owner" in overlayWindow,
        )
        assertTrue(
            "全局覆盖窗必须把平台返回转发到 NavigationEventInput",
            "navigationInput.backStarted(NavigationEvent())" in overlayWindow &&
                "navigationInput.backCompleted()" in overlayWindow,
        )
    }

    @Test
    fun motionSourceRulesStayFrozenAtZero() {
        val text = stripComments(UI_DIR.resolve("AnchoredMenu.kt").readText())
        assertTrue("AnchoredMenu 只允许一个玻璃 Popup 例外", Regex("""(?<![A-Za-z0-9_.])Popup\(""").findAll(text).count() == 1)
        val all = uiSources().filter { it.name != "AppDialog.kt" }.joinToString("\n") { stripComments(it.readText()) }
        assertTrue("禁止再出现裸 DialogProperties", "DialogProperties(" !in all)
    }

    private fun countViolations(rule: String): Map<String, Int> = uiSources()
        .filter { file -> rule != "rawGlassEffect" || file.name != "GlassTheme.kt" }
        .filter { file -> rule != "rawDialog" || file.name != "AppDialog.kt" }
        .map { file -> file.name to violations(rule, stripComments(file.readText())) }
        .filter { it.second > 0 }
        .toMap()

    /** Removes comments so an example such as `// 12.sp` in prose is not counted as code. */
    private fun stripComments(text: String): String {
        val out = StringBuilder(text.length)
        var i = 0
        var quote: Char? = null
        while (i < text.length) {
            val ch = text[i]
            if (quote != null) {
                out.append(ch)
                if (ch == '\\' && i + 1 < text.length) {
                    out.append(text[i + 1])
                    i += 2
                    continue
                }
                if (ch == quote) quote = null
                i++
                continue
            }
            when {
                ch == '"' || ch == '\'' -> { quote = ch; out.append(ch); i++ }
                ch == '/' && i + 1 < text.length && text[i + 1] == '/' -> {
                    while (i < text.length && text[i] != '\n') { out.append(' '); i++ }
                }
                ch == '/' && i + 1 < text.length && text[i + 1] == '*' -> {
                    while (i + 1 < text.length && !(text[i] == '*' && text[i + 1] == '/')) {
                        out.append(if (text[i] == '\n') '\n' else ' ')
                        i++
                    }
                    if (i + 1 < text.length) { out.append("  "); i += 2 }
                }
                else -> { out.append(ch); i++ }
            }
        }
        return out.toString()
    }

    private fun violations(rule: String, text: String): Int = when (rule) {
        "rawColor" -> Regex("""Color\(0x""").findAll(text).count()
        "rawRadius" -> Regex("""(?:RoundedRectangle|RoundedCornerShape)\([^)]*\b\d+(?:\.\d+)?\.dp""")
            .findAll(text).count()
        "hardcodedSp" -> Regex("""\b\d+(?:\.\d+)?\.sp\b""").findAll(text).count()
        "iconSize" -> lineIconCalls(text).count { args ->
            val size = args.getOrNull(2)?.trim() ?: return@count false
            val literal = Regex("""^(\d+(?:\.\d+)?)\.dp$""").matchEntire(size) ?: return@count false
            literal.groupValues[1].toFloat() !in ICON_SIZES
        }
        "primaryIcon" -> lineIconCalls(text).count { it.getOrNull(1)?.trim() == "C.Primary" }
        // Every glass surface must go through glassEffects() so colour filter → blur → lens
        // stay in order and the chromatic/depth flags cannot drift per call site.
        "rawGlassEffect" -> Regex("""themedVibrancy\(\)|themedBlur\(|themedLens[XY]\(|\blens\(|\bblur\(""")
            .findAll(text).count()
        "legacyButton" -> Regex("""\b(?:EditorIconButton|VariableRowIconButton|CircleIconButton|IconActionButton|MiniActionChip)\s*\(""")
            .findAll(text).count()
        "rawDialog" -> Regex("""(?<![A-Za-z0-9_.])Dialog\(""").findAll(text).count()
        else -> error("unknown rule $rule")
    }

    /** Splits a composable call's argument list, honouring nested (), {}, [] and string literals. */
    private fun lineIconCalls(text: String): List<List<String>> {
        val calls = mutableListOf<List<String>>()
        var searchFrom = 0
        while (true) {
            val start = text.indexOf("LineIcon(", searchFrom)
            if (start < 0) break
            val open = start + "LineIcon".length
            var depth = 0
            var j = open
            var quote: Char? = null
            while (j < text.length) {
                val ch = text[j]
                if (quote != null) {
                    if (ch == '\\') j++ else if (ch == quote) quote = null
                } else when (ch) {
                    '"', '\'' -> quote = ch
                    '(', '{', '[' -> depth++
                    ')', '}', ']' -> {
                        depth--
                        if (depth == 0) break
                    }
                }
                j++
            }
            if (j >= text.length) break
            calls += splitArguments(text.substring(open + 1, j))
            searchFrom = j + 1
        }
        return calls
    }

    private fun splitArguments(args: String): List<String> {
        val out = mutableListOf<String>()
        val current = StringBuilder()
        var depth = 0
        var quote: Char? = null
        for (ch in args) {
            if (quote != null) {
                current.append(ch)
                if (ch == quote) quote = null
                continue
            }
            when (ch) {
                '"', '\'' -> { quote = ch; current.append(ch) }
                '(', '{', '[' -> { depth++; current.append(ch) }
                ')', '}', ']' -> { depth--; current.append(ch) }
                ',' -> if (depth == 0) { out += current.toString(); current.clear() } else current.append(ch)
                else -> current.append(ch)
            }
        }
        if (current.isNotBlank()) out += current.toString()
        return out.map { it.trim() }
    }

    // ---------------------------------------------------------------- files

    private fun uiSources(): List<File> {
        val ui = UI_DIR.listFiles { file -> file.isFile && file.name.endsWith(".kt") && file.name != "Tokens.kt" }
            ?.sortedBy { it.name }
            ?: error("找不到 UI 源码目录：$UI_DIR")
        val overlay = listOf(
            "system/clipboard/ClipboardOverlayScreen.kt",
            "system/clipboard/ClipboardOverlay.kt",
            "system/exec/ActionOverlays.kt",
            "system/exec/ScreenPickerOverlay.kt",
            "system/quickpanel/QuickPanelOverlay.kt",
            "system/quickpanel/QuickPanelOverlayContent.kt",
            "system/floatingtool/FloatingToolOverlayContent.kt",
        ).map { SRC_DIR.resolve(it) }.filter { it.isFile }
        assertTrue("全系统浮窗源码必须全部纳入扫描", overlay.size == 7)
        return ui + overlay
    }

    private fun readBaseline(): Map<String, Map<String, Int>> {
        if (!BASELINE_FILE.exists()) return emptyMap()
        val root = Json.parseToJsonElement(BASELINE_FILE.readText()).jsonObject["rules"]?.jsonObject ?: return emptyMap()
        return root.mapValues { (_, value) ->
            value.jsonObject.mapValues { (_, count) -> count.jsonPrimitive.int }
        }
    }

    private fun writeBaseline(found: Map<String, Map<String, Int>>) {
        val json = buildJsonObject {
            put("version", 1)
            put("comment", "由 UiDesignSpecTest 生成：只记录历史遗留数量，禁止增长。")
            put("rules", buildJsonObject {
                for ((rule, counts) in found) {
                    put(rule, buildJsonObject {
                        for ((file, count) in counts) put(file, count)
                    })
                }
            })
        }
        BASELINE_FILE.parentFile?.mkdirs()
        BASELINE_FILE.writeText(Json { prettyPrint = true }.encodeToString(kotlinx.serialization.json.JsonObject.serializer(), json) + "\n")
    }

    private fun contrast(a: Color, b: Color): Double {
        val la = luminance(a)
        val lb = luminance(b)
        return (maxOf(la, lb) + 0.05) / (minOf(la, lb) + 0.05)
    }

    private fun luminance(color: Color): Double =
        0.2126 * channel(color.red) + 0.7152 * channel(color.green) + 0.0722 * channel(color.blue)

    private fun channel(value: Float): Double {
        val v = value.toDouble()
        return if (v <= 0.03928) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4)
    }

    private fun fmt(value: Double) = String.format(java.util.Locale.US, "%.2f", value)

    private companion object {
        val RULES = listOf("rawColor", "rawRadius", "hardcodedSp", "iconSize", "primaryIcon", "rawGlassEffect", "legacyButton", "rawDialog")
        val ICON_SIZES = setOf(16f, 20f, 24f)

        /** Floating chrome may blur the backdrop; content surfaces must stay opaque. */
        val GLASS_FILES = setOf(
            "AnchoredMenu.kt", "GlassShellChrome.kt", "CommandList.kt", "EditorGlassPanels.kt",
            // Controls that are themselves glass; they only draw inside a floating host.
            "GlassSegmented.kt",
            "CouiShellChrome.kt",
        )

        val REPO_ROOT: File by lazy {
            var dir = File(System.getProperty("user.dir")).absoluteFile
            while (dir.parentFile != null && !File(dir, "settings.gradle.kts").exists()) dir = dir.parentFile
            dir
        }
        val UI_DIR: File by lazy { SRC_DIR.resolve("ui") }
        val SRC_DIR: File by lazy { REPO_ROOT.resolve("androidApp/src/main/java/com/flowglass/demo") }
        val BASELINE_FILE: File by lazy { REPO_ROOT.resolve(".github/ui-design-baseline.json") }
    }
}

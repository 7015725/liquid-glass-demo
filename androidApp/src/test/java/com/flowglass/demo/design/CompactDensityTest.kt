package com.flowglass.demo.design

import androidx.compose.ui.unit.dp
import com.flowglass.demo.ui.AppStyle
import com.flowglass.demo.ui.Compact
import com.flowglass.demo.ui.UiStyle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class CompactDensityTest {
    private val repoRoot: File by lazy {
        generateSequence(File(System.getProperty("user.dir")).absoluteFile) { it.parentFile }
            .first { File(it, "settings.gradle.kts").exists() }
    }
    private val uiDir get() = File(repoRoot, "androidApp/src/main/java/com/flowglass/demo/ui")
    private val systemDir get() = File(repoRoot, "androidApp/src/main/java/com/flowglass/demo/system")
    private fun src(name: String) = File(uiDir, name).readText()

    @Test
    fun compactTokensMatchPreviewSpec() {
        val saved = AppStyle.current
        try {
            AppStyle.current = UiStyle.GLASS
            assertEquals(16.dp, Compact.PageInset)
            AppStyle.current = UiStyle.MIUIX
            assertEquals(12.dp, Compact.PageInset)
            AppStyle.current = UiStyle.COUI
            assertEquals(16.dp, Compact.PageInset)
        } finally {
            AppStyle.current = saved
        }
        assertEquals(8.dp, Compact.SectionGap)
        assertEquals(12.dp, Compact.CardPadding)
        assertEquals(8.dp, Compact.CardGap)
        assertEquals(52.dp, Compact.RowMinHeight)
        assertEquals(8.dp, Compact.RowVertical)
        assertEquals(4.dp, Compact.GroupTitleFirstTop)
        assertEquals(10.dp, Compact.GroupTitleTop)
        assertEquals(2.dp, Compact.GroupTitleBottom)
        assertEquals(8.dp, Compact.NoteVertical)
        assertEquals(38.dp, Compact.IconTile)
    }

    @Test
    fun pageShellAndRootHeadersUseCompactTokens() {
        val app = src("App.kt")
        val top = src("TopBar.kt")
        assertTrue("PageColumn 应使用 Compact.PageInset", "Compact.PageInset" in app)
        assertTrue("PageColumn 应使用 Compact.SectionGap", "Compact.SectionGap" in app)
        assertTrue("Miuix 根页应使用 SmallTopAppBar", "SmallTopAppBar(" in src("MiuixShellChrome.kt"))
        assertTrue("LargePageHeader 标题应为 Type.Title", "fontSize: TextUnit = Type.Title" in top)
        assertTrue("TopBarPageInset 应跟随 Compact", "TopBarPageInset: Dp get() = Compact.PageInset" in top)
    }

    @Test
    fun sharedComponentsReadCompactTokens() {
        assertTrue("PressCard 默认内边距应读 Compact", "contentPadding: Dp = Compact.CardPadding" in src("Components.kt"))
        assertTrue("EmptyState 应读 Compact.EmptyIconTile", "Compact.EmptyIconTile" in src("States.kt"))
        assertTrue("GroupTitle 应读 Compact.GroupTitleTop", "Compact.GroupTitleTop" in src("SettingsScreens.kt"))
        assertTrue("ListRow 应读 Compact.RowMinHeight", "Compact.RowMinHeight" in src("SettingsScreens.kt"))
        assertTrue("NoteCard 应读 Compact.NoteVertical", "Compact.NoteVertical" in src("SettingsScreens.kt"))
    }

    @Test
    fun rawTextButtonsMoveToSharedInlineTextAction() {
        assertTrue("应新增共享 InlineTextAction", "internal fun InlineTextAction(" in src("ActionButtons.kt"))
        val command = src("CommandList.kt")
        assertTrue("重命名取消按钮不得继续是裸 pressable", ".pressable { state.renaming = null }" !in command)
        assertTrue("CommandList 应使用 InlineTextAction", "InlineTextAction(" in command)
    }

    @Test
    fun homeUsesCompactHeroAndQuickTiles() {
        val home = src("HomeScreen.kt")
        assertTrue("首页主数字应为 HeroCompact", "Type.HeroCompact" in home)
        assertTrue("首页快捷指令卡应使用最小 88dp 而非固定高度", "heightIn(min = 88.dp)" in home)
        assertTrue("首页快捷卡标题应允许两行", "maxLines = 2" in home)
        assertTrue("三列快捷卡不再重复轻点执行副文案", "轻点执行" !in home)
        assertTrue("首页快捷执行入口应使用共享文字动作", "InlineTextAction(" in home)
    }

    @Test
    fun commandListRemovesMetaRowAndUsesCompactCards() {
        val command = src("CommandList.kt")
        assertTrue("指令卡间距应使用 Compact.CardGap", "Compact.CardGap" in command)
        assertTrue("指令卡图标应使用 Compact.IconTile", "Compact.IconTile" in command)
        assertTrue("指令卡内容内边距应使用 Compact.CardPadding", "Compact.CardPadding" in command)
        assertTrue("卡片按钮默认文案应为「执行」", "idleLabel: String = \"执行\"" in command)
        assertTrue("指令卡描述应限制为 1 行", "maxLines = 1, lineHeight = LineHeight.Label" in command)
        assertFalse("指令卡不再显示 cmd.meta", "T(cmd.meta" in command)
        assertFalse("指令卡不再显示上次执行行", "上次 \${cmd.lastRun}" in command)
        assertTrue("一键指令数量并入分类栏右侧", "trailing = if (all.isNotEmpty())" in command)
        assertFalse("不再保留单独 ListHeader 行", "private fun ListHeader(" in command)
        assertTrue("分类栏支持 trailing 槽", "trailing: (@Composable () -> Unit)?" in src("CommandCategoryBar.kt"))
    }

    @Test
    fun clipboardHasNoFooterOrClearAction() {
        val clipboard = File(systemDir, "clipboard/ClipboardOverlayScreen.kt").readText()
        assertFalse("不应保留底部操作提示（输入）", "轻点输入 · 长按看全文" in clipboard)
        assertFalse("不应保留底部操作提示（复制）", "轻点复制 · 长按看全文" in clipboard)
        assertFalse("不应保留清空未置顶", "清空未置顶" in clipboard)
        assertFalse("不应保留清空全部", "清空全部" in clipboard)
        assertFalse("不应保留二次确认状态", "confirmClear" in clipboard)
        assertFalse("不应保留清空回调", "onClear" in clipboard)
        assertFalse("不应保留筛选标签分页", "TabRowWithContour" in clipboard || "FilterChip(" in clipboard)
        assertFalse("不应保留一键指令筛选模式", "quickCommandsMode" in clipboard)
        assertFalse("不应保留顶部条数/保留天数小字", "retentionDays" in clipboard || "仅本机" in clipboard)
        assertTrue("标题行上下内距应紧凑", "padding(start = 12.dp, end = 8.dp, bottom = 4.dp)" in clipboard)
    }

    @Test
    fun pagesDoNotDeclareLocalOldPageInsets() {
        uiDir.listFiles { f -> f.isFile && f.name.endsWith(".kt") }!!.forEach { file ->
            val text = file.readText()
            assertTrue(
                "${file.name} 不应再声明 16/20 的局部 page inset",
                "val inset = if (AppStyle.current == UiStyle.MIUIX)" !in text,
            )
        }
        assertTrue("CommandEditor 应使用 Compact.PageInset", "Compact.PageInset" in src("CommandEditor.kt"))
        assertTrue("CommandEditorBlocks 应使用 Compact.PageInset", "Compact.PageInset" in src("CommandEditorBlocks.kt"))
        assertTrue("FloatingToolEditorPage 应使用 Compact.PageInset", "Compact.PageInset" in src("FloatingToolEditorPage.kt"))
        assertTrue("FloatingToolButtonEditorPage 应使用 Compact.PageInset", "Compact.PageInset" in src("FloatingToolButtonEditorPage.kt"))
        assertTrue("QuickPanelEditorPage 应使用 Compact.PageInset", "Compact.PageInset" in src("QuickPanelEditorPage.kt"))
        assertTrue("QuickTilesSettingsPage 应使用 Compact.PageInset", "Compact.PageInset" in src("QuickTilesSettingsPage.kt"))
    }

    @Test
    fun overlaysUseCompactChrome() {
        val qp = File(systemDir, "quickpanel/QuickPanelOverlayContent.kt").readText()
        val ft = File(systemDir, "floatingtool/FloatingToolOverlayContent.kt").readText()
        assertTrue("快捷面板外壳 padding 应紧凑", "padding(horizontal = 12.dp, vertical = 10.dp)" in qp)
        assertTrue("快捷面板格间距应紧凑", "if (span >= 5) 5.dp else 6.dp" in qp)
        assertTrue("快捷面板默认 tile 高应为 72dp", "else -> 72.dp" in qp)
        assertTrue("悬浮工具外壳水平 padding 应紧凑", "outerPaddingH = if (clean.appearance.showDragHandle) 8.dp" in ft)
        assertTrue("悬浮工具默认档 padV 应紧凑", "padV = if (showLabel) 7.dp else 9.dp" in ft)
    }
}

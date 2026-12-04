package com.flowglass.demo.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.view.ViewGroup
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h640dp-xhdpi")
class CommandCategoryLayoutTest {
    private fun bothThemesAndPages(check: (ScreenHarness, String) -> Unit) {
        val previousDark = C.dark
        try {
            for (dark in listOf(true, false)) for (auto in listOf(true, false)) {
                C.dark = dark
                val category = newCategory(auto, "类别")
                var selected: String? by mutableStateOf(null)
                val page = if (auto) "auto" else "onetap"
                ScreenHarness { CompositionLocalProvider(LocalDensity provides Density(2f, 1f)) {
                    Box(Modifier.width(360.dp)) {
                        CommandCategoryBar(listOf(category), selected, auto) { selected = it }
                    }
                } }.use { ui ->
                    check(ui, "category-$page-all")
                    ui.touch(ui.tagNode("category-$page-${category.id}"))
                    assertEquals(category.id, selected)
                    check(ui, "category-$page-${category.id}")
                }
            }
        } finally {
            C.dark = previousDark
        }
    }

    @Test fun selectedTextIsActuallyWhiteFourteenSpInBothThemesAndPages() {
        bothThemesAndPages { ui, tag ->
            val chip = ui.tagNode(tag)
            assertTrue(chip.config[SemanticsProperties.Selected])
            val text = chip.children.single { it.config.getOrNull(SemanticsActions.GetTextLayoutResult) != null }
            val style = layout(text).layoutInput.style
            assertEquals("Native选中正文必须白字：dark=${C.dark} tag=$tag", Color.White, style.color)
            assertEquals("两主题沿用14sp", 14.sp, style.fontSize)
        }
    }

    @OptIn(ExperimentalComposeUiApi::class)
    private fun renderedBackground(ui: ScreenHarness, tag: String): Int {
        fun roots(view: View): List<View> = if (view is ViewRootForTest) listOf(view) else if (view is ViewGroup)
            (0 until view.childCount).flatMap { roots(view.getChildAt(it)) } else emptyList()
        val root = roots(ui.activity.window.decorView).single()
        val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        try {
            root.draw(Canvas(bitmap))
            val bounds = ui.tagNode(tag).boundsInRoot
            // Inside the capsule at top-center, clear of both glyphs and antialiased edges.
            val pixel = bitmap.getPixel(bounds.center.x.toInt(), (bounds.top + 6f).toInt())
            println("Native背景采样 dark=${C.dark} tag=$tag bounds=$bounds argb=${pixel.toUInt().toString(16)}")
            System.getenv("FLOWGLASS_CATEGORY_EVIDENCE")?.let { directory ->
                val file = java.io.File(directory, "native-${if (C.dark) "dark" else "light"}-$tag.png")
                file.parentFile.mkdirs()
                file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }
            return pixel
        } finally {
            bitmap.recycle()
        }
    }

    @Test fun selectedBackgroundIsActuallyBlueInBothThemesAndPages() {
        bothThemesAndPages { ui, tag ->
            assertTrue(ui.tagNode(tag).config[SemanticsProperties.Selected])
            assertEquals("Native选中胶囊必须蓝底：dark=${C.dark} tag=$tag",
                LightPalette.primary.toArgb(), renderedBackground(ui, tag))
        }
    }

    private fun layout(node: SemanticsNode): TextLayoutResult {
        val values = mutableListOf<TextLayoutResult>()
        assertTrue(requireNotNull(node.config[SemanticsActions.GetTextLayoutResult].action).invoke(values))
        return values.single()
    }
    @Test fun selectedLabelKeepsWhiteTextAndOriginalFourteenSp() {
        for (auto in listOf(true, false)) {
            ScreenHarness { Box(Modifier.width(360.dp)) { CommandCategoryBar(emptyList(), null, auto) {} } }.use { ui ->
                val chip = ui.tagNode("category-${if (auto) "auto" else "onetap"}-all")
                val text = chip.children.single { it.config.getOrNull(SemanticsActions.GetTextLayoutResult) != null }
                val style = layout(text).layoutInput.style
                assertEquals("选中分类必须白字，不是蓝字浅底", C.OnPrimary, style.color)
                assertEquals("沿用原分类栏14sp字号", with(androidx.compose.ui.unit.Density(1f)) { 14.dp.toSp() }, style.fontSize)
            }
        }
    }
    @Test fun ordinaryShortNamesShowFiveCompleteSlotsAndLongNamesEllipsizeOnlyDisplay() {
        for (count in listOf(0, 2, 4, 8)) {
            val categories = (1..count).map { newCategory(false, "类别$it") }
            ScreenHarness { CompositionLocalProvider(LocalDensity provides Density(2f, 1f)) {
                Box(Modifier.width(360.dp)) { CommandCategoryBar(categories, null, false) {} }
            } }.use { ui ->
                val viewport = ui.tagNode("category-bar-onetap").boundsInRoot
                val chips = ui.nodes().filter { it.config.getOrNull(SemanticsProperties.TestTag)?.startsWith("category-onetap-") == true }
                val complete = chips.filter { it.boundsInRoot.width > 0 && it.boundsInRoot.left >= viewport.left && it.boundsInRoot.right <= viewport.right }
                assertEquals(minOf(count + 1, 5), complete.size)
                complete.forEach { chip ->
                    val text = chip.children.single { it.config.getOrNull(SemanticsActions.GetTextLayoutResult) != null }
                    assertEquals(1, layout(text).lineCount)
                    assertFalse("短分类应绘制完整而不是只保留语义", layout(text).isLineEllipsized(0))
                }
            }
        }
        val full = "完整分类名称".repeat(10)
        val categories = listOf(newCategory(false, full)) + (1..7).map { newCategory(false, "类别$it") }
        ScreenHarness { Box(Modifier.width(360.dp)) { CommandCategoryBar(categories, null, false) {} } }.use { ui ->
            val chip = ui.tagNode("category-onetap-${categories.first().id}")
            assertEquals(full, chip.labels().single())
            val text = chip.children.single { it.config.getOrNull(SemanticsActions.GetTextLayoutResult) != null }
            assertTrue(layout(text).isLineEllipsized(0))
            assertEquals(full, categories.first().name)
        }
    }
    @Test fun narrowAndLargeFontRemainSingleLineReadableScrollableWithFirstAndLastReachable() {
        for (scale in listOf(1f, 1.6f)) {
            val categories = (1..8).map { newCategory(false, "类别$it") }
            ScreenHarness { CompositionLocalProvider(LocalDensity provides Density(2f, scale)) {
                Box(Modifier.width(280.dp)) { CommandCategoryBar(categories, null, false) {} }
            } }.use { ui ->
                val viewport = ui.tagNode("category-bar-onetap").boundsInRoot
                val first = ui.tagNode("category-onetap-all")
                assertTrue(first.boundsInRoot.height >= 96f)
                ui.dragCategoryBar(false, towardEnd = true)
                assertTrue("窄屏末项可达", ui.tagNode("category-onetap-${categories.last().id}").boundsInRoot.width > 0)
                ui.dragCategoryBar(false, towardEnd = false)
                assertTrue(ui.tagNode("category-onetap-all").boundsInRoot.width > 0)
                ui.nodes().filter { it.config.getOrNull(SemanticsProperties.TestTag)?.startsWith("category-onetap-") == true && it.boundsInRoot.width > 0 }
                    .forEach { assertEquals(viewport.top, it.boundsInRoot.top, 1f) }
            }
        }
    }
    private fun assertFullyVisible(ui: ScreenHarness, auto: Boolean, id: String?) {
        val page = if (auto) "auto" else "onetap"
        val viewport = ui.tagNode("category-bar-$page").boundsInRoot
        val chip = ui.tagNode("category-$page-${id ?: "all"}")
        val actual = chip.boundsInRoot
        assertTrue("所选项必须实际绘制完整宽度：page=$page id=$id viewport=$viewport bounds=$actual measured=${chip.size}",
            actual.width > 0f && actual.left >= viewport.left && actual.right <= viewport.right &&
                kotlin.math.abs(actual.width - chip.size.width) <= 1f)
        assertTrue("所选触控区域仍至少48dp", chip.size.height >= 96)
    }

    private fun fewerThanFiveLongNamesRevealOnlyOnEntryOrSelection(auto: Boolean) {
        for (width in listOf(360, 280)) for (scale in listOf(1f, 1.6f)) {
            var categories by mutableStateOf((1..3).map { newCategory(auto, "$it" + "长".repeat(63)) })
            var selected: String? by mutableStateOf(categories.last().id)
            var mounted by mutableStateOf(true)
            ScreenHarness { CompositionLocalProvider(LocalDensity provides Density(2f, scale)) {
                if (mounted) Box(Modifier.width(width.dp)) {
                    CommandCategoryBar(categories, selected, auto) { selected = it }
                }
            } }.use { ui ->
                assertFullyVisible(ui, auto, selected)
                val page = if (auto) "auto" else "onetap"
                val chip = ui.tagNode("category-$page-$selected")
                val text = chip.children.single { it.config.getOrNull(SemanticsActions.GetTextLayoutResult) != null }
                assertEquals(1, layout(text).lineCount)
                assertTrue("64字符长名仅绘制省略，不能靠完整语义冒充可见", layout(text).isLineEllipsized(0))
                ui.dragCategoryBar(auto, towardEnd = false)
                assertFullyVisible(ui, auto, null)
                assertEquals("真实拖动不筛选", categories.last().id, selected)
                assertEquals(0f, ui.tagNode("category-$page-$selected").boundsInRoot.width, 0f)
                mounted = false; ui.pump()
                mounted = true; ui.pump(40)
                assertFullyVisible(ui, auto, selected)
                ui.dragCategoryBar(auto, towardEnd = false)
                val scrollBeforeAppend = ui.nodes().single {
                    it.config.getOrNull(SemanticsProperties.HorizontalScrollAxisRange) != null
                }.config[SemanticsProperties.HorizontalScrollAxisRange].value()
                categories = categories + newCategory(auto, "追加")
                ui.pump(40)
                val scrollAfterAppend = ui.nodes().single {
                    it.config.getOrNull(SemanticsProperties.HorizontalScrollAxisRange) != null
                }.config[SemanticsProperties.HorizontalScrollAxisRange].value()
                assertEquals("目录追加及4→5槽宽变化不能强拉用户滚位", scrollBeforeAppend, scrollAfterAppend, 0f)
                ui.touch(ui.tagNode("category-$page-all"))
                assertNull("只有实际点击才筛选", selected)
                selected = categories.last().id; ui.pump(40)
                assertFullyVisible(ui, auto, selected)
                selected = null; ui.pump(40)
                assertFullyVisible(ui, auto, null)
            }
        }
    }

    @Test fun autoFewerThanFiveLongNamesRestoreActualVisibleBounds() {
        fewerThanFiveLongNamesRevealOnlyOnEntryOrSelection(true)
    }

    @Test fun oneTapFewerThanFiveLongNamesRestoreActualVisibleBounds() {
        fewerThanFiveLongNamesRevealOnlyOnEntryOrSelection(false)
    }

    @Test fun nativeShortNamesAtMostFiveStayCompleteOnBothPages() {
        for (auto in listOf(true, false)) for (count in 0..4) {
            val categories = (1..count).map { newCategory(auto, "类$it") }
            val selected = categories.lastOrNull()?.id
            ScreenHarness { CompositionLocalProvider(LocalDensity provides Density(2f, 1f)) {
                Box(Modifier.width(360.dp)) { CommandCategoryBar(categories, selected, auto) {} }
            } }.use { ui ->
                assertFullyVisible(ui, auto, selected)
                val page = if (auto) "auto" else "onetap"
                val chips = ui.nodes().filter {
                    it.config.getOrNull(SemanticsProperties.TestTag)?.startsWith("category-$page-") == true
                }
                assertEquals(count + 1, chips.size)
                chips.forEach { chip ->
                    assertFullyVisible(ui, auto, chip.config[SemanticsProperties.TestTag].removePrefix("category-$page-").takeUnless { it == "all" })
                    val text = chip.children.single { it.config.getOrNull(SemanticsActions.GetTextLayoutResult) != null }
                    assertFalse("普通短名不省略", layout(text).isLineEllipsized(0))
                    assertEquals(14.sp, layout(text).layoutInput.style.fontSize)
                }
            }
        }
    }

    @Test fun actualPagesRestoreLongSelectionAfterPageReturnAndNewActivity() {
        for ((width, scale) in listOf(360 to 1f, 280 to 1.6f)) {
            val autoCategories = (1..3).map { newCategory(true, "$it" + "长".repeat(63)) }
            val tapCategories = (1..3).map { newCategory(false, "$it" + "长".repeat(63)) }
            val state = AppState().apply {
                setEngineRunning(false)
                engineUi = engineUi.copy(categories = autoCategories + tapCategories)
            }
            restoreNavigation(state, NavSnapshot(tab = 1, autoCategoryId = autoCategories.last().id,
                oneTapCategoryId = tapCategories.last().id))
            // A fresh real Activity is the second entry, not a hand-written geometry fixture.
            repeat(2) {
                var autoPage by mutableStateOf(true)
                ScreenHarness { CompositionLocalProvider(LocalDensity provides Density(2f, scale)) {
                    Column(Modifier.width(width.dp)) {
                        if (autoPage) AutoCommandsScreen(state) else OneTapCommandsScreen(state)
                    }
                } }.use { ui ->
                    for (auto in listOf(true, false, true, false)) {
                        autoPage = auto; ui.pump(40)
                        val selected = if (auto) state.autoCategoryId else state.oneTapCategoryId
                        assertFullyVisible(ui, auto, selected)
                        ui.dragCategoryBar(auto, towardEnd = false)
                        assertEquals("实际页面拖动不改变分类", selected,
                            if (auto) state.autoCategoryId else state.oneTapCategoryId)
                    }
                }
            }
        }
    }

    @Test fun entryRestoresLastIntoViewAndUserDragDoesNotPullItBackOnDataAppend() {
        var categories by mutableStateOf((1..8).map { newCategory(false, "类别$it") })
        val selected = categories.last().id
        ScreenHarness { Box(Modifier.width(360.dp)) { CommandCategoryBar(categories, selected, false) {} } }.use { ui ->
            assertTrue("进入即显示恢复选中项", ui.tagNode("category-onetap-$selected").boundsInRoot.width > 0)
            ui.dragCategoryBar(false, towardEnd = false)
            assertTrue(ui.tagNode("category-onetap-all").boundsInRoot.width > 0)
            assertEquals(0f, ui.tagNode("category-onetap-$selected").boundsInRoot.width, 0f)
            categories = categories + newCategory(false, "新类别")
            ui.pump(40)
            assertEquals("用户拖走后追加目录不能强拉", 0f, ui.tagNode("category-onetap-$selected").boundsInRoot.width, 0f)
        }
    }
}

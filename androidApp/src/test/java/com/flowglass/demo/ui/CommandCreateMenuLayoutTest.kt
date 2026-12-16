package com.flowglass.demo.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h640dp-xhdpi")
class CommandCreateMenuLayoutTest {
    @Test fun pageMenusFitNarrowLargeFontInBothThemesAndDismissBeforeCommandCallback() {
        val before = C.dark
        try {
            for (dark in listOf(false, true)) for (auto in listOf(false, true)) {
                C.dark = dark
                val calls = mutableListOf<String>()
                var open by mutableStateOf(true)
                val anchor = Rect(432f, 16f, 528f, 112f)
                ScreenHarness { CompositionLocalProvider(LocalDensity provides Density(2f, 1.6f)) {
                    val progress = remember { Animatable(1f) }
                    val backdrop = rememberLayerBackdrop()
                    Box(Modifier.width(280.dp).height(480.dp)) {
                        if (open) CommandCreateMenu(show = true, anchor, auto, progress, backdrop,
                            onDismiss = { calls += "dismiss"; open = false },
                            onCommand = { calls += "command" }, onCategory = { calls += "category" })
                    }
                } }.use { ui ->
                    ui.pump(60)
                    val menu = ui.tagNode("command-create-menu").boundsInRoot
                    assertTrue(menu.top >= anchor.bottom)
                    assertEquals("右侧与＋对齐", anchor.right, menu.right, 1f)
                    assertTrue(menu.left >= 16f && menu.right <= 544f)
                    val rows = ui.nodes().filter { it.config.getOrNull(SemanticsProperties.Role) == Role.Button }
                    assertEquals(listOf(if (auto) "新建自动指令" else "新建一键指令", "新建分类"), rows.flatMap { it.labels() })
                    rows.forEach { row ->
                        assertTrue("48dp真实触控区域", row.boundsInRoot.height >= 96f)
                        val text = row.children.single { it.config.getOrNull(SemanticsActions.GetTextLayoutResult) != null }
                        val layouts = mutableListOf<TextLayoutResult>()
                        assertTrue(text.config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layouts))
                        assertFalse("窄屏大字号菜单文案完整", layouts.single().isLineEllipsized(0))
                    }
                    ui.touch(rows.first())
                    assertEquals(listOf("dismiss", "command"), calls)
                    assertFalse(ui.hasTag("command-create-menu"))
                }
            }
        } finally { C.dark = before }
    }
}

package com.flowglass.demo.compat

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.flowglass.demo.liquid.LiquidBottomTab
import com.flowglass.demo.liquid.LiquidBottomTabs
import com.flowglass.demo.ui.C
import com.flowglass.demo.ui.DetailTopBar
import com.flowglass.demo.ui.EditorGlassPanel
import com.flowglass.demo.ui.Ic
import com.flowglass.demo.ui.MiuixTextStyles
import com.flowglass.demo.ui.NavVectorIcons
import com.flowglass.demo.ui.ScreenHarness
import com.flowglass.demo.ui.T
import com.flowglass.demo.ui.TopBarTextButton
import com.flowglass.demo.ui.Type
import com.flowglass.demo.ui.UiStyle
import com.flowglass.demo.ui.AppStyle
import com.flowglass.demo.ui.labels
import com.flowglass.demo.ui.miuixColorScheme
import com.flowglass.demo.ui.tagNode
import com.flowglass.demo.ui.text
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import top.yukonga.miuix.kmp.basic.FloatingNavigationBar
import top.yukonga.miuix.kmp.basic.FloatingNavigationBarItem
import top.yukonga.miuix.kmp.theme.MiuixTheme

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class MultiDeviceUiConsistencyTest {
    private var savedStyle = UiStyle.MIUIX

    @After
    fun tearDown() {
        AppStyle.current = savedStyle
    }

    private fun SemanticsNode.walk(): List<SemanticsNode> = listOf(this) + children.flatMap { it.walk() }

    private fun SemanticsNode.allText(): List<String> =
        walk().flatMap { it.text() + it.labels() }

    @Test
    @Config(sdk = [35], qualifiers = "w360dp-h800dp-xhdpi")
    fun largeFontScaleExpandsTextBarsWithoutZeroOrClippedBounds() {
        savedStyle = AppStyle.current
        try {
            for (style in listOf(UiStyle.MIUIX, UiStyle.GLASS)) {
                AppStyle.current = style
                val density = RuntimeEnvironment.getApplication().resources.displayMetrics.density
                val fontScale = 2f
                ScreenHarness(widthPx = 720, heightPx = 1600, fontScale = fontScale) {
                    MiuixTheme(
                        colors = miuixColorScheme(C.palette, dark = false),
                        textStyles = MiuixTextStyles,
                    ) {
                        Column(Modifier.fillMaxSize()) {
                            Box(Modifier.fillMaxWidth().testTag("detail-bar")) {
                                DetailTopBar(
                                    onBack = {},
                                    title = { T("大字号长标题", Type.Title, FontWeight.Bold) },
                                    subtitle = "辅助说明文字",
                                )
                            }
                            Box(Modifier.testTag("text-button")) {
                                TopBarTextButton(label = "保存", onClick = {})
                            }
                            if (style == UiStyle.GLASS) {
                                val backdrop = rememberLayerBackdrop()
                                Box(Modifier.testTag("bottom-tabs")) {
                                    LiquidBottomTabs(
                                        selectedTabIndex = { 0 },
                                        onTabSelected = {},
                                        backdrop = backdrop,
                                        tabsCount = 2,
                                    ) {
                                        LiquidBottomTab(selected = true, onClick = {}) {
                                            T("首页", Type.Caption)
                                        }
                                        LiquidBottomTab(selected = false, onClick = {}) {
                                            T("设置", Type.Caption)
                                        }
                                    }
                                }
                            } else {
                                Box(Modifier.testTag("floating-nav")) {
                                    FloatingNavigationBar {
                                        FloatingNavigationBarItem(
                                            selected = true,
                                            onClick = {},
                                            icon = NavVectorIcons.forDestination(Ic.Home, selected = true),
                                            label = "首页",
                                        )
                                    }
                                }
                            }
                        }
                    }
                }.use { ui ->
                    ui.pump(20)
                    val detail = ui.tagNode("detail-bar").boundsInRoot
                    assertTrue("${style}: DetailTopBar 高度应随大字号内容增长（${detail.height}px）", detail.height > 48f * density)
                    val button = ui.nodes().first { "保存" in it.allText() }.boundsInRoot
                    assertTrue("${style}: TopBarTextButton 不能出现零高（$button）", button.height > 0f)
                    assertTrue("${style}: TopBarTextButton 至少保持 44dp 触达（${button.height}px）", button.height >= 44f * density - 1f)
                    val buttonText = ui.nodes().first { "保存" in it.text() }.boundsInRoot
                    assertTrue("${style}: 保存文字不能越出按钮顶边", buttonText.top >= button.top - 1f)
                    assertTrue("${style}: 保存文字不能越出按钮底边", buttonText.bottom <= button.bottom + 1f)
                    if (style == UiStyle.GLASS) {
                        val tabs = ui.tagNode("bottom-tabs").boundsInRoot
                        assertTrue("Glass: LiquidBottomTabs 不能零高", tabs.height > 0f)
                        assertTrue("Glass: LiquidBottomTabs 保持 64dp 最小高度", tabs.height >= 64f * density - 1f)
                    } else {
                        val nav = ui.tagNode("floating-nav").boundsInRoot
                        assertTrue("Miuix: FloatingNavigationBar 不能零高（$nav）", nav.height > 0f)
                        assertTrue("Miuix: FloatingNavigationBar 必须位于视口内", nav.bottom <= 1600f + 1f)
                    }
                }
            }
        } finally {
            AppStyle.current = savedStyle
        }
    }

    @Test
    @Config(sdk = [35], qualifiers = "w640dp-h360dp-land-xhdpi")
    fun landscapePanelStaysInsideViewport() = verifyPanelInsideViewport(widthPx = 1280, heightPx = 720)

    @Test
    @Config(sdk = [35], qualifiers = "w360dp-h400dp-xhdpi")
    fun splitScreenPanelStaysInsideViewport() = verifyPanelInsideViewport(widthPx = 720, heightPx = 800)

    private fun verifyPanelInsideViewport(widthPx: Int, heightPx: Int) {
        savedStyle = AppStyle.current
        AppStyle.current = UiStyle.GLASS
        try {
            ScreenHarness(widthPx = widthPx, heightPx = heightPx) {
                val backdrop = rememberLayerBackdrop()
                EditorGlassPanel(
                    show = true,
                    backdrop = backdrop,
                    title = "分屏面板",
                    bottom = true,
                    onClose = {},
                ) {
                    repeat(12) { index -> T("面板内容行 $index", Type.Body) }
                }
            }.use { ui ->
                ui.pump(24)
                val surface = ui.tagNode("editor-panel-surface").boundsInRoot
                assertTrue("面板宽度不能越出视口", surface.width > 0f && surface.left >= -1f && surface.right <= widthPx + 1f)
                assertTrue("面板高度不能越出视口", surface.height > 0f && surface.top >= -1f && surface.bottom <= heightPx + 1f)
                assertTrue(
                    "面板高度必须受容器高度 * 0.78 约束，实际 ${surface.height}px / ${heightPx}px",
                    surface.height <= heightPx * 0.78f + 2f,
                )
            }
        } finally {
            AppStyle.current = savedStyle
        }
    }
}

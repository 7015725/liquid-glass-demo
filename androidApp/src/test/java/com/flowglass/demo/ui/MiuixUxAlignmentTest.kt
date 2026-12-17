package com.flowglass.demo.ui

import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeProvider
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h640dp-xhdpi")
class MiuixUxAlignmentTest {

    private var savedStyle: UiStyle = UiStyle.GLASS
    private lateinit var savedClock: () -> Long

    @Before
    fun setUp() {
        savedStyle = AppStyle.current
        savedClock = AppFeedback.clockMs
        AppFeedback.resetForTests()
    }

    @After
    fun tearDown() {
        AppStyle.current = savedStyle
        AppFeedback.clockMs = savedClock
        AppFeedback.resetForTests()
    }

    @Test
    fun appFeedbackDeduplicatesRapidIdenticalMessages() {
        var now = 10_000L
        AppFeedback.clockMs = { now }

        assertTrue(AppFeedback.show("已复制"))
        assertEquals("已复制", AppFeedback.lastMessage)

        now += 400L
        assertFalse("短时间内重复相同提示应被去重", AppFeedback.show("已复制"))

        assertTrue("不同文案不应被去重", AppFeedback.show("已保存日志 ZIP"))
        assertEquals("已保存日志 ZIP", AppFeedback.lastMessage)

        now += 1500L
        assertTrue("超过去重窗口后允许再次提示", AppFeedback.show("已保存日志 ZIP"))
    }

    @Test
    fun miuixShellRendersNativeTopBarNavItemsSubpageAndSnackbarFeedback() {
        AppStyle.current = UiStyle.MIUIX
        ScreenHarness { FlowGlassApp() }.use { ui ->
            fun tab(label: String) = ui.nodes().single {
                it.config.getOrNull(SemanticsProperties.Role) == Role.Tab &&
                    label in (it.text() + it.labels() + it.children.flatMap { child -> child.text() + child.labels() })
            }
            fun dockTabs() = ui.nodes().filter { node ->
                node.config.getOrNull(SemanticsProperties.Role) == Role.Tab &&
                    generateSequence(node) { it.parent }.any {
                        it.config.getOrNull(SemanticsProperties.TestTag) == "bottom-navigation"
                    }
            }
            fun tabLabel(node: androidx.compose.ui.semantics.SemanticsNode): String? =
                (node.text() + node.labels() + node.children.flatMap { child -> child.text() + child.labels() })
                    .firstOrNull { it in listOf("概览", "自动指令", "一键指令", "设置") }

            val tabs = dockTabs()
            assertEquals("悬浮 Dock 应保留四个目的地", listOf("概览", "自动指令", "一键指令", "设置"), tabs.mapNotNull(::tabLabel))
            val left = tabs.minOf { it.boundsInRoot.left }
            val right = tabs.maxOf { it.boundsInRoot.right }
            val density = org.robolectric.RuntimeEnvironment.getApplication().resources.displayMetrics.density
            val screenWidth = ui.nodes().maxOf { it.boundsInRoot.right }
            assertTrue("悬浮 Dock 不应铺满全宽", right - left < screenWidth - 16f * density)
            val dockCenter = (left + right) / 2f
            assertTrue(
                "悬浮 Dock 应水平居中，偏差=${kotlin.math.abs(dockCenter - screenWidth / 2f)}px",
                kotlin.math.abs(dockCenter - screenWidth / 2f) <= 4f * density,
            )

            // Native FloatingNavigationBarItem exposes Role.Tab + Selected semantics and labels.
            assertTrue(tab("概览").config.getOrNull(SemanticsProperties.Selected) == true)

            // Touch-switch to Auto commands and verify native TopAppBar trailing create action
            ui.touch(tab("自动指令"))
            ui.pump(8)
            assertTrue(tab("自动指令").config.getOrNull(SemanticsProperties.Selected) == true)
            assertTrue("自动指令页顶栏应提供新建按钮", ui.hasTag("command-create"))

            // Touch-switch to Settings and verify native navigation
            ui.touch(tab("设置"))
            ui.pump(8)
            assertTrue(tab("设置").config.getOrNull(SemanticsProperties.Selected) == true)
            assertTrue("设置页应渲染", ui.hasTextContaining("运行环境"))

            // Enter a settings subpage, then expose and invoke the TalkBack reselect action.
            ui.click("界面风格")
            ui.pump(12)
            assertTrue("应进入界面风格子页", ui.hasTextContaining("切换后立即应用到整个 App"))
            val selectedSettings = tab("设置")
            assertTrue(
                "设置子页应选中设置标签",
                selectedSettings.config.getOrNull(SemanticsProperties.Selected) == true,
            )
            assertTrue(
                "设置子页应通过 TalkBack 暴露「返回设置首页」自定义操作",
                ui.hasCustomAccessibilityAction(selectedSettings, "返回设置首页"),
            )
            assertTrue(
                "执行 TalkBack 返回设置首页动作应成功",
                ui.performCustomAccessibilityAction(selectedSettings, "返回设置首页"),
            )
            ui.pump(12)
            assertTrue("TalkBack 返回设置首页后应回到设置首页", ui.hasTextContaining("运行环境"))
            assertFalse("TalkBack 返回设置首页后不应停留在子页", ui.hasTextContaining("切换后立即应用到整个 App"))
            assertFalse(
                "回到设置首页后不再暴露返回设置首页自定义操作",
                ui.hasCustomAccessibilityAction(tab("设置"), "返回设置首页"),
            )

            // Enter a settings subpage again, then re-tap Settings to return to its root.
            ui.click("界面风格")
            ui.pump(12)
            ui.touch(tab("设置"))
            ui.pump(12)
            assertTrue("重按设置应返回设置首页", ui.hasTextContaining("运行环境"))
            assertFalse("重按设置后不应停留在子页", ui.hasTextContaining("切换后立即应用到整个 App"))

            // Root SnackbarHost displays transient feedback from AppFeedback.show
            assertTrue(AppFeedback.show("已复制测试变量"))
            ui.pump(8)
            assertTrue("Miuix SnackbarHost 应展示 AppFeedback 消息", ui.hasTextContaining("已复制测试变量"))
        }
    }

    @Test
    fun uiScreensUseAppFeedbackInsteadOfRawToastAndSingleMiuixThemeRoot() {
        val uiDir = locateUiSourceDir()
        val toastCallers = uiDir.listFiles { f -> f.isFile && f.extension == "kt" }
            .orEmpty()
            .filter { file -> "Toast.makeText" in file.readText() }
            .map { it.name }
        assertTrue(
            "UI 层不应再直接调用 Toast.makeText，应统一走 AppFeedback/SnackbarHost，残留文件: $toastCallers",
            toastCallers.isEmpty(),
        )

        val appSource = File(uiDir, "App.kt").readText()
        val miuixThemeCalls = Regex("""MiuixTheme\s*\(""").findAll(appSource).count()
        assertEquals("App.kt 只能有 1 处根级 MiuixTheme 包装", 1, miuixThemeCalls)
    }

    private fun ScreenHarness.accessibilityProvider(): AccessibilityNodeProvider {
        fun roots(v: View): List<View> = if (v is ViewRootForTest) listOf(v) else if (v is ViewGroup) {
            (0 until v.childCount).flatMap { roots(v.getChildAt(it)) }
        } else emptyList()
        return requireNotNull(roots(activity.window.decorView).single().accessibilityNodeProvider)
    }

    private fun ScreenHarness.customAccessibilityAction(
        node: SemanticsNode,
        label: String,
    ): Pair<AccessibilityNodeProvider, AccessibilityNodeInfo.AccessibilityAction>? {
        val provider = accessibilityProvider()
        val info = provider.createAccessibilityNodeInfo(node.id) ?: return null
        val action = info.actionList.firstOrNull {
            it.label?.toString() == label &&
                it.id != AccessibilityNodeInfo.ACTION_CLICK &&
                it.id != AccessibilityNodeInfo.ACTION_LONG_CLICK
        } ?: return null
        return provider to action
    }

    private fun ScreenHarness.hasCustomAccessibilityAction(node: SemanticsNode, label: String): Boolean =
        customAccessibilityAction(node, label) != null

    private fun ScreenHarness.performCustomAccessibilityAction(node: SemanticsNode, label: String): Boolean {
        val (provider, action) = customAccessibilityAction(node, label) ?: return false
        return provider.performAction(node.id, action.id, null)
    }

    private fun locateUiSourceDir(): File {
        val candidates = listOf(
            File("src/main/java/com/flowglass/demo/ui"),
            File("androidApp/src/main/java/com/flowglass/demo/ui"),
        )
        return candidates.first { it.isDirectory }
    }
}

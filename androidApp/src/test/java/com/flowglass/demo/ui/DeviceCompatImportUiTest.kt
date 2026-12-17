package com.flowglass.demo.ui

import android.app.Application
import androidx.compose.runtime.Composable
import com.flowglass.demo.system.compat.ComponentCompatEvidenceStore
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** Import preview local compatibility warning. Isolated for a clean dialog window. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35], qualifiers = "w360dp-h640dp-xhdpi")
class DeviceCompatImportUiTest {
    private var savedStyle = UiStyle.GLASS

    @Before
    fun setUp() {
        savedStyle = AppStyle.current
        AppStyle.current = UiStyle.MIUIX
        AppFeedback.resetForTests()
        ComponentCompatEvidenceStore.clearAllForTest(RuntimeEnvironment.getApplication())
    }

    @After
    fun tearDown() {
        AppStyle.current = savedStyle
        AppFeedback.resetForTests()
    }

    @Composable
    private fun Themed(content: @Composable () -> Unit) {
        MiuixTheme(
            colors = miuixColorScheme(C.palette, dark = false),
            textStyles = MiuixTextStyles,
        ) { content() }
    }

    @Test
    fun importPreviewMarksLocalIncompatibleSteps() {
        val app = RuntimeEnvironment.getApplication()
        val state = AppState()
        val command = Cmd(
            id = 1001L,
            auto = false,
            ic = Ic.Power,
            title = "打开手电筒",
            desc = "导入预检测试",
            actions = listOf(
                CommandItem(1002L, "手电筒", "开启", Ic.Power, "action.flashlight"),
            ),
        )
        state.oneTaps.add(command)
        val json = exportCommandJson(state, command)
        val parsed = parseImport(json, state, app)
        val preview = parsed.preview.commands.single()
        assertTrue(
            "导入预览应标出本机不兼容步骤：${preview.compatIssues}",
            preview.compatIssues.any { it.contains("手电筒") && it.contains("闪光灯") },
        )
        ScreenHarness {
            Themed {
                ImportPreviewDialog(
                    show = true,
                    preview = parsed.preview,
                    onDismiss = {},
                    onConfirm = {},
                )
            }
        }.use { ui ->
            ui.await("导入预览应显示本机不兼容提示", 5_000) {
                ui.hasTextContaining("本机 1 项不兼容", dialog = true) ||
                    ui.hasTextContaining("本机 1 项不兼容", dialog = false)
            }
            assertTrue((ui.nodes(true) + ui.nodes(false)).any { node ->
                node.text().any { it.contains("手电筒") && it.contains("闪光灯") }
            })
        }
    }
}

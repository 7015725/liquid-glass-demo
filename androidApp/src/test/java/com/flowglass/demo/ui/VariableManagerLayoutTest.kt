package com.flowglass.demo.ui

import android.view.View
import android.view.ViewGroup
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import com.flowglass.engine.VariableScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * Verifies VariableManagerPage omits the duplicate page title and VariableDetailDialog stays
 * scrollable and actionable on compact screens. Isolated in its own class per harness convention.
 */
@OptIn(ExperimentalComposeUiApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h480dp-xhdpi")
class VariableManagerLayoutTest {
    private fun layoutLatestDialog(widthPx: Int = 720, heightPx: Int = 760) {
        val decor = ShadowDialog.getLatestDialog()?.window?.decorView ?: return
        decor.measure(
            View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(heightPx, View.MeasureSpec.EXACTLY),
        )
        decor.layout(0, 0, widthPx, heightPx)
        fun walk(v: View): List<ViewRootForTest> =
            (if (v is ViewRootForTest) listOf(v) else emptyList()) +
                (if (v is ViewGroup) (0 until v.childCount).flatMap { walk(v.getChildAt(it)) } else emptyList())
        walk(decor).forEach { it.measureAndLayoutForTest() }
    }

    @Test
    fun variableManagerOmitsDuplicateHeaderAndDetailDialogSavesOnCompactScreen() {
        val before = AppStyle.current
        val state = AppState()
        state.createVariable(VariableScope.GLOBAL, null, "城市", "text", "默认城市", "北京")
        try {
            AppStyle.current = UiStyle.MIUIX
            EditorFollowupUiHarness {
                MiuixTheme(colors = miuixColorScheme(C.palette, dark = false)) {
                    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp)) {
                        VariableManagerPage(state)
                    }
                }
            }.use { ui ->
                val standaloneHeaders = ui.nodes().filter { node ->
                    node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == "变量" } == true
                }
                assertTrue("变量管理子页不应再渲染重复的「变量」大标题", standaloneHeaders.isEmpty())

                ui.click("{城市}")
                ui.await("变量详情弹窗应打开") {
                    layoutLatestDialog()
                    ui.hasTag("variable-value", dialog = true)
                }

                val valueField = ui.nodes(dialog = true).first {
                    it.config.getOrNull(SemanticsProperties.TestTag) == "variable-value"
                }
                requireNotNull(valueField.config[SemanticsActions.SetText].action).invoke(AnnotatedString("上海"))
                ui.pump(8)
                layoutLatestDialog()

                ui.click("保存变量", dialog = true)
                assertFalse("保存后应关闭变量详情弹窗", ui.hasTag("variable-value", dialog = true))
                assertEquals("\"上海\"", state.engineGlobals["城市"]?.toString())
            }
        } finally {
            AppStyle.current = before
        }
    }
}

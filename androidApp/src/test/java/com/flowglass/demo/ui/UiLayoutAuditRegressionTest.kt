package com.flowglass.demo.ui

import android.view.View
import android.view.ViewGroup
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.flowglass.engine.VariableScope
import com.flowglass.engine.VariableType
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import top.yukonga.miuix.kmp.theme.MiuixTheme
import kotlin.math.abs

/** Geometry and interaction regression tests for the cross-page UI layout audit fixes. */
@OptIn(ExperimentalComposeUiApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h640dp-xhdpi")
class UiLayoutAuditRegressionTest {
    private fun layoutLatestDialog(widthPx: Int = 720, heightPx: Int = 1280) {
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
    fun miuixTextFieldKeepsHorizontalPaddingAroundLeadingAndTrailingIcons() {
        val before = AppStyle.current
        try {
            AppStyle.current = UiStyle.MIUIX
            ScreenHarness {
                MiuixTheme(colors = miuixColorScheme(C.palette, dark = false)) {
                    Column(Modifier.fillMaxWidth().padding(16.dp)) {
                        ThemedTextField(
                            value = "",
                            onValueChange = {},
                            modifier = Modifier.fillMaxWidth().testTag("audit-search"),
                            singleLine = true,
                            placeholder = "搜索内容",
                            leadingIcon = {
                                Box(Modifier.size(20.dp).testTag("audit-leading")) {
                                    LineIcon(Ic.Search, C.Muted, 20.dp)
                                }
                            },
                            trailingIcon = {
                                Box(Modifier.size(24.dp).testTag("audit-trailing")) {
                                    LineIcon(Ic.Close, C.OnSurfaceVar, 16.dp)
                                }
                            },
                        )
                    }
                }
            }.use { ui ->
                val density = ui.activity.resources.displayMetrics.density
                val field = ui.tagNode("audit-search").boundsInRoot
                val leading = ui.tagNode("audit-leading").boundsInRoot
                val trailing = ui.tagNode("audit-trailing").boundsInRoot
                val placeholder = ui.nodes().first { "搜索内容" in it.text() }.boundsInRoot

                assertTrue(
                    "左侧搜索图标不能贴死边框，leftInset=${(leading.left - field.left) / density}dp",
                    leading.left - field.left >= 15f * density,
                )
                assertTrue(
                    "搜索图标与占位文字之间必须保留间距，gap=${(placeholder.left - leading.right) / density}dp",
                    placeholder.left - leading.right >= 7f * density,
                )
                assertTrue(
                    "右侧清空按钮不能贴死边框，rightInset=${(field.right - trailing.right) / density}dp",
                    field.right - trailing.right >= 11f * density,
                )
            }
        } finally {
            AppStyle.current = before
        }
    }

    @Test
    fun importPreviewDialogButtonsCenterTheirLabels() {
        val state = AppState()
        val cmd = state.create(auto = false)
        val preview = parseImport(exportCommandJson(state, cmd), state).preview

        ScreenHarness {
            ImportPreviewDialog(
                show = true,
                preview = preview,
                onDismiss = {},
                onConfirm = {},
            )
        }.use { ui ->
            layoutLatestDialog()
            val density = ui.activity.resources.displayMetrics.density
            val dialogNodes = ui.nodes(dialog = true)
            val cancelText = dialogNodes.first { "取消" in it.text() }
            val confirmText = dialogNodes.first { "确认导入" in it.text() }
            val cancelButton = requireNotNull(cancelText.parent)
            val confirmButton = requireNotNull(confirmText.parent)

            assertTrue("取消胶囊按钮应撑满半宽", cancelButton.boundsInRoot.width > cancelText.boundsInRoot.width * 2)
            val cancelOffsetDp = abs(cancelText.boundsInRoot.center.x - cancelButton.boundsInRoot.center.x) / density
            val confirmOffsetDp = abs(confirmText.boundsInRoot.center.x - confirmButton.boundsInRoot.center.x) / density
            assertTrue("取消按钮文案必须水平居中，偏差=${cancelOffsetDp}dp", cancelOffsetDp <= 2f)
            assertTrue("确认导入按钮文案必须水平居中，偏差=${confirmOffsetDp}dp", confirmOffsetDp <= 2f)
        }
    }

    @Test
    fun multilineVariableTextFieldTopAlignsInsertButtonInMiuixMode() {
        val before = AppStyle.current
        val variable = VariableOption(
            name = "剪贴板",
            scope = VariableScope.BUILTIN,
            type = VariableType.TEXT,
            note = "",
            value = "",
            references = 0,
        )
        try {
            AppStyle.current = UiStyle.MIUIX
            ScreenHarness {
                MiuixTheme(colors = miuixColorScheme(C.palette, dark = false)) {
                    Column(Modifier.fillMaxWidth().padding(16.dp)) {
                        VariableTextField(
                            value = "",
                            tag = "multiline-var-field",
                            variables = listOf(variable),
                            multiline = true,
                            onValue = {},
                        )
                    }
                }
            }.use { ui ->
                val density = ui.activity.resources.displayMetrics.density
                val field = ui.tagNode("multiline-var-field").boundsInRoot
                val insertBtn = ui.tagNode("multiline-var-field-insert-variable").boundsInRoot

                assertTrue(
                    "多行模板输入框至少应达到 4 行高度，实际=${field.height / density}dp",
                    field.height >= 80f * density,
                )
                assertTrue(
                    "插入变量按钮必须与多行输入框顶部对齐而非垂直居中，delta=${abs(insertBtn.top - field.top) / density}dp",
                    abs(insertBtn.top - field.top) <= 12f * density,
                )
            }
        } finally {
            AppStyle.current = before
        }
    }
}

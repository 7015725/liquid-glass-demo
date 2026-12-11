package com.flowglass.demo.ui

import android.content.ClipboardManager
import android.content.Context
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import com.flowglass.engine.OutputBinding
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * The component output sub page renders full braced variable tokens for tap-to-copy and switches
 * into Miuix inline editing when the edit button is clicked. Kept as its own class because the
 * harness isolates Compose scenarios per class.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h640dp-xhdpi")
class MiuixOutputPageTest {
    @Test
    fun outputNamesDisplayFullBracesCopyOnTapAndEditInMiuix() {
        val before = AppStyle.current
        val state = AppState()
        val cmd = state.create(auto = false)
        state.addItem(
            cmd.id,
            CommandSection.ACTIONS,
            CommandCatalog.options(CommandSection.ACTIONS).single { it.typeId == "action.post_notification" },
        )
        val item = requireNotNull(state.find(cmd.id)).actions.single()
        val initialName = item.outputs.first().name
        val expectedToken = "{$initialName}"
        var saved: List<OutputBinding>? = null
        try {
            AppStyle.current = UiStyle.MIUIX
            ScreenHarness {
                MiuixTheme(colors = miuixColorScheme(C.palette, dark = false)) {
                    ComponentOutputPage(
                        item = item,
                        section = CommandSection.ACTIONS,
                        cmdTitle = cmd.title,
                        onBack = {},
                        onSave = { saved = it },
                    )
                }
            }.use { ui ->
                assertTrue("输出页必须在 Miuix 下渲染", ui.hasTag("component-output-page"))
                assertTrue("默认单行应展示带花括号的完整变量名", ui.texts().contains(expectedToken))
                assertTrue("未改名时不再单独重复展示裸字段标签", ui.texts().none { it == initialName })

                ui.click("复制变量$expectedToken")
                val clipboard = RuntimeEnvironment.getApplication()
                    .getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                assertEquals(
                    "点击变量名应复制含花括号的完整变量",
                    expectedToken,
                    clipboard.primaryClip?.getItemAt(0)?.text?.toString(),
                )

                val editNode = ui.nodes().firstOrNull {
                    it.config.getOrNull(SemanticsProperties.TestTag)?.startsWith("output-edit-") == true
                }
                assertNotNull("右侧必须有修改图标按钮", editNode)
                val editLabel = editNode!!.config.getOrNull(SemanticsProperties.ContentDescription)?.first()
                ui.click(requireNotNull(editLabel))

                val fieldTag = ui.nodes()
                    .mapNotNull { it.config.getOrNull(SemanticsProperties.TestTag) }
                    .firstOrNull { it.startsWith("output-name-") }
                assertNotNull("点击修改后必须展开 Miuix 输入框", fieldTag)

                ui.type(requireNotNull(fieldTag), "通知结果")
                assertEquals("输入必须回写到草稿", "通知结果", ui.fieldText(fieldTag))
                assertTrue(
                    "改名后小字说明应自动补出原字段名",
                    ui.texts().any { it.contains("$initialName · ") },
                )

                ui.click("保存输出变量")
                assertEquals("保存必须携带新名字", "通知结果", saved?.first()?.name)
                assertTrue("保存后所有输出默认启用", saved?.all { it.enabled } == true)
            }
        } finally {
            AppStyle.current = before
        }
    }
}

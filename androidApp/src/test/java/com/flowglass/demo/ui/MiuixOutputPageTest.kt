package com.flowglass.demo.ui

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import com.flowglass.engine.OutputBinding
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * The component output sub page uses one Miuix field per binding; saving must keep the edited
 * names. Kept as its own class because the harness isolates Compose scenarios per class.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h640dp-xhdpi")
class MiuixOutputPageTest {
    @Test
    fun outputNamesUseMiuixFieldsAndSaveTheDraft() {
        val before = AppStyle.current
        val state = AppState()
        val cmd = state.create(auto = false)
        state.addItem(
            cmd.id,
            CommandSection.ACTIONS,
            CommandCatalog.options(CommandSection.ACTIONS).single { it.typeId == "action.post_notification" },
        )
        val item = requireNotNull(state.find(cmd.id)).actions.single()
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
                val fieldTag = ui.nodes()
                    .mapNotNull { it.config.getOrNull(SemanticsProperties.TestTag) }
                    .firstOrNull { it.startsWith("output-name-") }
                assertNotNull("输出页必须为每个输出渲染 Miuix 输入框", fieldTag)

                ui.type(requireNotNull(fieldTag), "通知结果")
                assertEquals("输入必须回写到草稿", "通知结果", ui.fieldText(fieldTag))

                ui.click("保存输出变量")
                assertEquals("保存必须携带新名字", "通知结果", saved?.first()?.name)
                assertTrue("保存后所有输出默认启用", saved?.all { it.enabled } == true)
            }
        } finally {
            AppStyle.current = before
        }
    }
}

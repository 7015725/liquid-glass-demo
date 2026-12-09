package com.flowglass.demo.ui

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import com.flowglass.demo.system.SystemUiSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Isolate interactive frames from static diagnostics in a separate Robolectric class. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h640dp-xhdpi")
class SystemUiSwitchUiTest {
    @Test fun disabledDiagnosticIsVisibleAndTheSwitchStillPersists() {
        for (style in UiStyle.entries) {
            withSystemUiDiagnostic(SystemUiSettings.Status.LOADED_DISABLED, style) { ui ->
                assertTrue(ui.hasTextContaining("已连接但开关关闭"))
                // This row has no navigation action. Miuix puts the switch action inside the
                // labeled wrapper, so click the Switch role rather than the wrapper's text.
                fun switch(): SemanticsNode {
                    fun descendants(node: SemanticsNode): List<SemanticsNode> =
                        listOf(node) + node.children.flatMap(::descendants)
                    val labeled = ui.nodes().single { node ->
                        val desc = node.config.getOrNull(SemanticsProperties.ContentDescription)
                            ?.joinToString(" ") ?: ""
                        // The group title is now 「SystemUI 钩子（状态）」; only the toggle label matches exactly.
                        desc == "SystemUI 钩子"
                    }
                    return descendants(labeled).single {
                        it.config.getOrNull(SemanticsProperties.Role) == Role.Switch &&
                            it.config.getOrNull(SemanticsActions.OnClick)?.action != null
                    }
                }
                assertEquals(ToggleableState.Off,
                    switch().config.getOrNull(SemanticsProperties.ToggleableState))
                assertTrue(requireNotNull(switch().config[SemanticsActions.OnClick].action).invoke())
                ui.pump()
                assertTrue("开关必须写回现有设置，不能只改 Compose 状态",
                    SystemUiSettings.isEnabled(RuntimeEnvironment.getApplication()))
                ui.await("$style 开关持久化后必须在语义树中变为开启") {
                    switch().config.getOrNull(SemanticsProperties.ToggleableState) == ToggleableState.On
                }
            }
        }
    }
}

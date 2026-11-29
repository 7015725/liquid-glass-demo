package com.flowglass.demo.ui

import com.flowglass.engine.RuleUiMetadata
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 引擎开关必须活过重启：重启后是「监听中」还是「已暂停」完全取决于这里。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class EngineRunningPersistenceTest {

    private fun sample(running: Boolean) = PersistedAppState(
        autoCmds = listOf(
            Cmd(
                id = 1, auto = true, ic = Ic.Bolt, title = "按键测试", desc = "",
                triggers = listOf(CommandItem(2, "按键", "24 | 开启", Ic.Bolt, "trigger.key_event")),
                actions = listOf(
                    CommandItem(3, "Toast 提示", "提示 {按键码2}{按键名称2}", Ic.Message, "action.toast"),
                ),
            ),
        ),
        oneTaps = emptyList(),
        logs = emptyList(),
        running = running,
        mode = 1,
        engineUi = RuleUiMetadata(running = running, mode = 1),
    )

    @Test
    fun runningTrueSurvivesTheDocumentRoundTrip() {
        val document = sample(true).toRuleDocument()
        assertTrue("the document must carry running=true", document.ui.running)
        assertTrue(document.toPersistedAppState().running)
    }

    @Test
    fun runningFalseAlsoRoundTrips() {
        assertEquals(false, sample(false).toRuleDocument().toPersistedAppState().running)
    }

    @Test
    fun theJsonEncodeDecodeKeepsItToo() {
        val json = AppStateJson.encode(sample(true))
        val decoded = AppStateJson.decode(json)
        assertTrue(decoded.running)
        assertTrue(decoded.engineUi.running)
    }
}

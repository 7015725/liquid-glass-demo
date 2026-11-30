package com.flowglass.demo.ui

import android.os.Looper
import com.flowglass.engine.LocalVariable
import com.flowglass.engine.Rule
import com.flowglass.engine.RuleComponent
import com.flowglass.engine.RuleDocument
import com.flowglass.engine.RuleType
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ResetLocalVariableTypeTest {
    @get:org.junit.Rule val folder = TemporaryFolder()

    @Test fun incompatibleTextUsesFirstValidatedIntegerOnReopen() =
        checkTwoRuns("text", JsonPrimitive("就绪"), expected = 41)

    @Test fun convertibleTextKeepsItsResetValueAsAnInteger() =
        checkTwoRuns("text", JsonPrimitive("007"), expected = 7)

    @Test fun sameTypeResetKeepsItsOriginalValueNotTheLastAssignment() =
        checkTwoRuns("int", JsonPrimitive(5), expected = 5)

    private fun setInteger(op: String, value: String) = RuleComponent("action.set_var", params = mapOf(
        "name" to JsonPrimitive("计数"), "type" to JsonPrimitive("int"),
        "op" to JsonPrimitive(op), "value" to JsonPrimitive(value),
        "scope" to JsonPrimitive("local"), "retain" to JsonPrimitive("false"),
    ))

    private fun checkTwoRuns(type: String, initial: JsonPrimitive, expected: Int) = runBlocking {
        val local = LocalVariable("计数", type, initial, resetEachRun = true, note = "重置基线")
        val rule = Rule(id = "local-reset", name = "局部重置", type = RuleType.MANUAL, enabled = true,
            locals = listOf(local), actions = listOf(setInteger("set", "41"), setInteger("add", "1")))
        val file = File(folder.root, "commands.json")
        var store = CommandStore(file)
        store.load()
        var state = AppState(RuleDocument(rules = listOf(rule)).toPersistedAppState())
        val saved = mutableListOf<LocalVariable>()
        for (run in 1..2) {
            state.bindExecutionContext(RuntimeEnvironment.getApplication())
            val job = requireNotNull(state.execute(state.oneTaps.single(), this, "第 $run 次"))
            withTimeout(10_000) {
                while (!job.isCompleted) {
                    shadowOf(Looper.getMainLooper()).idle()
                    delay(10)
                }
            }
            val log = state.logs.first()
            assertEquals("第 $run 次", log.reason)
            assertTrue("第 $run 次应成功：${log.detail}", log.ok)
            assertEquals(listOf("计数 = 41", "计数 = 42"), log.steps.map { it.detail })

            assertTrue(store.save(state.snapshot()))
            store = CommandStore(file)
            val loaded = store.load()
            assertNull(loaded.error)
            state = loaded.appState()
            saved += state.engineRules.single().locals.single()
        }
        val expectedLocal = local.copy(type = "int", initial = JsonPrimitive(expected))
        assertEquals(listOf(expectedLocal, expectedLocal), saved)
    }
}

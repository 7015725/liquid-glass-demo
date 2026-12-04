package com.flowglass.demo.system.trigger

import android.os.Looper
import com.flowglass.demo.ui.AppState
import com.flowglass.demo.ui.Cmd
import com.flowglass.demo.ui.CommandItem
import com.flowglass.demo.ui.Ic
import com.flowglass.engine.GlobalVariableMeta
import com.flowglass.engine.LegacyCommandMigration
import com.flowglass.engine.LocalVariable
import com.flowglass.engine.Rule
import com.flowglass.engine.RulePresentation
import com.flowglass.engine.RuleType
import com.flowglass.engine.RuleUiMetadata
import com.flowglass.engine.trigger.TriggerEvent
import com.flowglass.engine.trigger.TriggerKinds
import com.flowglass.engine.trigger.TriggerSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * 自动指令顶层条件在规则执行器之外求值：TriggerHost 交给调度器的持久变量表必须和运行体一样，
 * 同时提供 `global.` / `rule.` 显式别名和局部遮蔽全局的裸名，否则 `{global.城市}` 读不到值。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TriggerConditionScopeTest {
    private fun await(timeoutMs: Long = 10_000, condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline && !condition()) {
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
    }

    @Test
    fun topLevelConditionReadsScopedLocalAndGlobalAtTheHostEntry() {
        val context = RuntimeEnvironment.getApplication()
        val cmdId = 1L
        val ruleId = LegacyCommandMigration.uuidForLegacyId(cmdId)
        val state = AppState().apply {
            bindExecutionContext(context)
            setEngineRunning(true)
            // 同名局部遮蔽全局：裸名取局部，显式前缀必须仍能拿到各自作用域的值。
            engineGlobals = mapOf("城市" to JsonPrimitive("北京市"))
            engineGlobalMeta = mapOf("城市" to GlobalVariableMeta(type = "text"))
            engineRules = listOf(
                Rule(
                    id = ruleId,
                    name = "作用域条件",
                    type = RuleType.AUTO,
                    enabled = true,
                    locals = listOf(LocalVariable("城市", "text", JsonPrimitive("本地市"))),
                ),
            )
            engineUi = RuleUiMetadata(
                presentation = mapOf(ruleId to RulePresentation(legacyId = cmdId)),
            )
            autoCmds.add(
                Cmd(
                    id = cmdId,
                    auto = true,
                    ic = Ic.Bolt,
                    title = "作用域条件",
                    desc = "",
                    triggers = listOf(CommandItem(11L, "亮屏", "", Ic.Sun, "trigger.screen_on")),
                    conditions = listOf(
                        CommandItem(
                            12L, "全局判断", "{global.城市}|eq|北京市", Ic.Variable, "condition.variable",
                        ),
                        CommandItem(
                            13L, "局部判断", "{rule.城市}|eq|本地市", Ic.Variable, "condition.variable",
                        ),
                    ),
                    actions = listOf(CommandItem(14L, "提示", "ok", Ic.Message, "action.toast")),
                    enabled = true,
                ),
            )
        }
        val host = TriggerHost(
            context = context,
            state = state,
            scope = CoroutineScope(Dispatchers.Main.immediate + SupervisorJob()),
            onStatus = { _, _ -> },
            onShouldStop = {},
        )
        try {
            host.start()
            await { host.isRunning }
            host.emit(TriggerEvent(TriggerKinds.SCREEN_ON, TriggerSource.SCREEN, System.currentTimeMillis()))
            await { state.logs.isNotEmpty() }

            val log = state.logs.first()
            assertFalse("顶层条件应通过并执行，实际被跳过：${log.detail}", log.skipped)
            assertTrue("执行应成功：${log.detail}", log.ok)
        } finally {
            host.stop(cancelAlarms = false)
        }
    }
}

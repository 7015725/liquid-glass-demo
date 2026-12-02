package com.flowglass.demo.system.trigger

import com.flowglass.demo.ui.Cmd
import com.flowglass.demo.ui.CommandItem
import com.flowglass.demo.ui.Ic
import com.flowglass.demo.xposed.SystemHookFamily
import com.flowglass.engine.trigger.TriggerComponent
import com.flowglass.engine.trigger.TriggerRule
import com.flowglass.engine.trigger.TriggerTypes
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * FG-EV-10：「应用进程状态」只读取 PROCESS 事件填充的缓存。规则只把它当条件、没有进程触发器时，
 * 仍必须请求 PROCESS 族并把目标包加入观察列表，否则缓存永远没有来源。
 *
 * 条件可能位于 if / loop / wait 块或分支中；它们不是规则级条件，但订阅扫描必须看见。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ProcessConditionSubscriptionTest {

    private fun processCondition(id: Long, identity: String) = CommandItem(
        id, "应用进程状态", "$identity | 运行中", Ic.Grid, "condition.app_process_state",
    )

    private fun topLevelRule(enabled: Boolean = true) = Cmd(
        id = 30,
        auto = true,
        ic = Ic.Sun,
        title = "亮屏且应用在运行",
        desc = "",
        triggers = listOf(CommandItem(31, "亮屏", "", Ic.Sun, "trigger.screen_on")),
        conditions = listOf(processCondition(32, "com.watched@10")),
        actions = listOf(CommandItem(33, "Toast 提示", "命中", Ic.Message, "action.toast")),
        enabled = enabled,
    )

    private fun nestedRule() = Cmd(
        id = 40,
        auto = true,
        ic = Ic.Sun,
        title = "如果块内进程条件",
        desc = "",
        triggers = listOf(CommandItem(41, "亮屏", "", Ic.Sun, "trigger.screen_on")),
        actions = listOf(
            CommandItem(
                id = 42,
                name = "如果",
                parameter = "",
                ic = Ic.Puzzle,
                typeId = "block.if",
                conditions = listOf(processCondition(43, "com.nested@10")),
                children = listOf(CommandItem(44, "Toast 提示", "命中", Ic.Message, "action.toast")),
            ),
        ),
    )

    @Test
    fun aProcessConditionAloneRequestsProcessEventsForItsPackage() {
        val rule = topLevelRule().toTriggerRule()
        assertEquals(
            "进程条件必须请求 PROCESS 族",
            SystemHookFamily.PROCESS.mask,
            SystemHookSubscriptions.requiredFamilies(listOf(rule)) and SystemHookFamily.PROCESS.mask,
        )
        assertEquals(
            "进程条件的目标包必须进入观察列表",
            setOf("com.watched@10"),
            SystemHookSubscriptions.watchedPackages(listOf(rule)),
        )
    }

    @Test
    fun aProcessConditionInsideAnIfBlockRequestsProcessEventsForItsPackage() {
        val rule = nestedRule().toTriggerRule()
        assertFalse(
            "块内条件不得提升为规则门禁",
            rule.conditions.any { it.typeId == "condition.app_process_state" },
        )
        assertEquals(
            "if 块内的进程条件同样必须请求 PROCESS 族",
            SystemHookFamily.PROCESS.mask,
            SystemHookSubscriptions.requiredFamilies(listOf(rule)) and SystemHookFamily.PROCESS.mask,
        )
        assertEquals(
            "if 块内进程条件的目标包必须进入观察列表",
            setOf("com.nested@10"),
            SystemHookSubscriptions.watchedPackages(listOf(rule)),
        )
    }

    @Test
    fun aDisabledProcessConditionSubscribesNothing() {
        val rule = topLevelRule(enabled = false).toTriggerRule()
        assertEquals(
            "禁用规则的条件不得订阅进程事件",
            0,
            SystemHookSubscriptions.requiredFamilies(listOf(rule)) and SystemHookFamily.PROCESS.mask,
        )
        assertEquals(
            "禁用规则不得留下观察包",
            emptySet<String>(),
            SystemHookSubscriptions.watchedPackages(listOf(rule)),
        )
    }

    @Test
    fun explicitTargetsKeepTheFullWatchBudgetAheadOfConditions() {
        val explicit = (0 until 128).map { i ->
            TriggerRule(
                id = "app$i",
                cmdId = 1_000L + i,
                name = "app$i",
                enabled = true,
                triggers = listOf(
                    TriggerComponent(
                        typeId = TriggerTypes.APP_PROCESS,
                        name = "process",
                        params = mapOf("package" to JsonPrimitive("com.app$i@0")),
                    ),
                ),
            )
        }
        val withCondition = listOf(topLevelRule().toTriggerRule()) + explicit
        val watched = SystemHookSubscriptions.watchedPackages(withCondition)
        assertEquals("观察名额仍是 128", 128, watched.size)
        assertTrue(
            "显式目标 com.app127 不得被条件包挤掉；实际=${watched.toList().takeLast(3)}",
            watched.any { it.startsWith("com.app127") },
        )
        assertFalse("满额时条件包让位给显式目标", "com.watched@10" in watched)
    }

    @Test
    fun loopWaitAndBranchConditionsAreObservedWithoutBecomingTopLevelGates() {
        fun process(id: Long, identity: String) = processCondition(id, identity)
        val outer = CommandItem(
            45, "循环", "条件成立时一直循环 | 3", Ic.Puzzle, "block.loop",
            conditions = listOf(process(46, "com.loop")),
            children = listOf(
                CommandItem(
                    47, "等待直到", "1 秒 | 250 毫秒", Ic.Puzzle, "block.wait_until",
                    conditions = listOf(process(48, "com.wait@11")),
                ),
            ),
        )
        val rule = nestedRule().copy(actions = listOf(outer)).toTriggerRule()
        assertEquals(
            "嵌套 if/loop/wait 条件都应声明观察身份",
            setOf("com.loop", "com.wait@11"),
            SystemHookSubscriptions.watchedPackages(listOf(rule)),
        )
        assertEquals(
            "嵌套条件不得变成规则级条件",
            emptyList<String>(),
            rule.conditions.map { it.typeId },
        )
    }
}

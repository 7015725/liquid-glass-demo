package com.flowglass.demo.ui

import com.flowglass.engine.MatchMode
import com.flowglass.engine.MatchSpec
import org.junit.Assert.assertTrue
import org.junit.Test

/** C2 编辑期提示：不完整块、循环外跳出、目标丢失与自调用成环。 */
class TaskValidationTest {
    private fun item(id: Long, type: String, name: String, parameter: String = "", children: List<CommandItem> = emptyList(), conditions: List<CommandItem> = emptyList()) =
        CommandItem(id, name, parameter, Ic.Bolt, type, children = children, conditions = conditions)

    private fun state(vararg cmds: Cmd): AppState = AppState().apply { oneTaps.clear(); oneTaps.addAll(cmds) }

    private fun cmd(id: Long, title: String, actions: List<CommandItem>) =
        Cmd(id = id, auto = false, ic = Ic.Bolt, title = title, desc = "", actions = actions)

    @Test
    fun incompleteIfReportsConditionAndBody() {
        val state = state(cmd(1, "测试", listOf(item(10, "block.if", "如果"))))
        val issues = state.validationIssues(state.oneTaps[0])
        assertTrue(issues.any { it.contains("缺少条件") })
        assertTrue(issues.any { it.contains("还没有任何步骤") })
    }

    @Test
    fun breakOutsideLoopIsReported() {
        val state = state(cmd(1, "测试", listOf(item(10, "block.break", "跳出循环"))))
        assertTrue(state.validationIssues(state.oneTaps[0]).any { it.contains("不在循环内") })
    }

    @Test
    fun missingCallTargetIsReported() {
        val state = state(cmd(1, "测试", listOf(item(10, "action.run_rule", "执行另一条指令", "不存在的指令|等它执行完再继续"))))
        assertTrue(state.validationIssues(state.oneTaps[0]).any { it.contains("找不到目标指令") })
    }

    @Test
    fun selfCallIsReportedAsCycle() {
        val state = state(cmd(1, "自己", listOf(item(10, "action.run_rule", "执行另一条指令", "自己|等它执行完再继续"))))
        assertTrue(state.validationIssues(state.oneTaps[0]).any { it.contains("成环") })
    }

    @Test
    fun unsupportedMatchModesAndUnknownComponentsAreReported() {
        val state = state(
            cmd(1, "测试", listOf(item(10, "action.future", "未来动作")))
                .copy(triggerMatch = MatchSpec(mode = MatchMode.CUSTOM, atLeast = 1))
                .copy(conditionMatch = MatchSpec(mode = MatchMode.CUSTOM)),
        )
        val issues = state.validationIssues(state.oneTaps.single())

        assertTrue(issues.any { it.contains("触发器匹配方式未实现") })
        assertTrue(issues.any { it.contains("条件匹配方式未实现") })
        assertTrue(issues.any { it.contains("类型未注册") })
    }

    @Test
    fun completeIfHasNoIssues() {
        val state = state(
            cmd(1, "测试", listOf(
                item(10, "block.if", "如果", children = listOf(item(11, "action.toast", "屏幕提示", "ok")),
                    conditions = listOf(item(12, "condition.charging", "充电状态", "charging"))),
            )),
        )
        assertTrue(state.validationIssues(state.oneTaps[0]).isEmpty())
    }

    @Test
    fun duplicatedCallEdgesStayLinearAndRealCycleIsReported() {
        fun call(target: String, id: Long) = CommandItem(id, "执行 $target", "$target|", Ic.Bolt, "action.run_rule")
        val chain = AppState()
        repeat(6) { level ->
            val actions = if (level == 5) {
                listOf(CommandItem(level * 1000L + 1, "提示", "", Ic.Bolt, "action.toast"))
            } else {
                (1..30).map { edge -> call("R${level + 1}", level * 1000L + edge) }
            }
            chain.autoCmds.add(Cmd(id = level + 1L, auto = true, ic = Ic.Bolt, title = "R$level", desc = "", actions = actions, enabled = false))
        }
        val started = System.nanoTime()
        val issues = chain.validationIssues(chain.autoCmds.first())
        val elapsedMs = (System.nanoTime() - started) / 1_000_000
        org.junit.Assert.assertFalse("合法链条不应报成环：$issues", issues.any { it.contains("成环") })
        assertTrue("校验耗时 ${elapsedMs}ms，超过 1000ms", elapsedMs < 1000)

        val cyclic = AppState().apply {
            autoCmds.add(Cmd(id = 1L, auto = true, ic = Ic.Bolt, title = "甲", desc = "", actions = listOf(call("乙", 11)), enabled = false))
            autoCmds.add(Cmd(id = 2L, auto = true, ic = Ic.Bolt, title = "乙", desc = "", actions = listOf(call("甲", 21)), enabled = false))
        }
        assertTrue(cyclic.validationIssues(cyclic.autoCmds.first()).any { it.contains("成环") })
    }

    @Test
    fun a11yRootActionClearsBusyOnDenyRetryAndFailure() = kotlinx.coroutines.runBlocking {
        fun info(granted: Boolean) = com.flowglass.demo.system.RootInfo(
            suFound = true, granted = granted, uidLine = "uid=0(root)", manager = "KernelSU", suPath = "/system/bin/su",
        )
        val a1 = A11yRootAction()
        var acted = 0
        org.junit.Assert.assertEquals(A11yRootAction.DENIED, a1.run({ info(false) }, { acted++; "unused" }))
        org.junit.Assert.assertFalse(a1.busy)
        org.junit.Assert.assertEquals(0, acted)

        val a2 = A11yRootAction()
        var checks = 0
        org.junit.Assert.assertEquals(A11yRootAction.DENIED, a2.run({ checks++; info(false) }, { "unused" }))
        org.junit.Assert.assertEquals("已启用", a2.run({ checks++; info(true) }, { "已启用" }))
        org.junit.Assert.assertEquals(2, checks)

        val a3 = A11yRootAction()
        assertTrue(runCatching { a3.run({ info(true) }, { throw IllegalStateException("boom") }) }.isFailure)
        org.junit.Assert.assertFalse(a3.busy)
    }

    @Test
    fun actionMoveReordersAndReparentsSafely() {
        fun toast(id: Long, text: String) = CommandItem(id, "Toast 提示", text, Ic.Bell, "action.toast")
        fun blockIf(id: Long, children: List<CommandItem>) = CommandItem(
            id, "如果", "", Ic.Puzzle, "block.if", children = children, conditions = listOf(toast(90, "条件")),
        )
        fun tree() = listOf(toast(1, "A"), blockIf(2, listOf(toast(3, "B"))), toast(4, "C"))
        fun host(item: CommandItem) = item.typeId == "block.if" || item.typeId == "block.loop"

        org.junit.Assert.assertEquals(listOf(1L, 4L, 2L), tree().moveItem(4, -1).map { it.id })
        org.junit.Assert.assertEquals(listOf(2L, 1L, 4L), tree().moveItem(1, 1).map { it.id })

        val into = tree().moveIntoPreviousBlock(4, ::host)
        org.junit.Assert.assertEquals(listOf(1L, 2L), into.map { it.id })
        org.junit.Assert.assertEquals(listOf(3L, 4L), into[1].children.map { it.id })

        val out = tree().moveOutOfBlock(3)
        org.junit.Assert.assertEquals(listOf(1L, 2L, 3L, 4L), out.map { it.id })
        assertTrue(out[1].children.isEmpty())

        org.junit.Assert.assertEquals(tree(), tree().moveOutOfBlock(1))
        org.junit.Assert.assertEquals(tree(), tree().moveIntoPreviousBlock(2, ::host))
        org.junit.Assert.assertFalse(tree().canMoveIntoPreviousBlock(2, ::host))
        assertTrue(tree().canMoveIntoPreviousBlock(4, ::host))
    }
}

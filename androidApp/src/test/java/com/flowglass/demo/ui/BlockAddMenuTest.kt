package com.flowglass.demo.ui

import com.flowglass.demo.system.exec.itemAtPath
import com.flowglass.engine.BlockKind
import org.junit.Assert.assertEquals
import org.junit.Test

/** The block footer menu must expose only the additions valid for that block/mode. */
class BlockAddMenuTest {
    private fun labels(
        block: BlockKind?,
        timesLoop: Boolean,
        branches: List<CommandBranch> = emptyList(),
    ): List<String> = blockAddActions(block, timesLoop, branches).map { it.label }

    @Test
    fun ifMenuListsStepsConditionsAndOnlyTheMissingElse() {
        assertEquals(listOf("步骤", "条件", "否则"), labels(BlockKind.IF, timesLoop = false))
        assertEquals(
            listOf("步骤", "条件"),
            labels(BlockKind.IF, timesLoop = false, branches = listOf(CommandBranch())),
        )
    }

    @Test
    fun loopAndWaitMenusFollowTheirModes() {
        assertEquals(listOf("步骤", "条件"), labels(BlockKind.LOOP, timesLoop = false))
        assertEquals(listOf("步骤"), labels(BlockKind.LOOP, timesLoop = true))
        assertEquals(listOf("条件"), labels(BlockKind.WAIT, timesLoop = false))
    }

    @Test
    fun branchMenuKeepsOnlyItsOwnAdditions() {
        // A branch's conditions are edited in the branch header; its body only accepts steps.
        // One entry means BlockAddButton runs the action directly with no popup.
        assertEquals(listOf("步骤"), branchAddActions().map { it.label })
    }

    @Test
    fun processTriggerPackageIsOptional() {
        val meta = com.flowglass.engine.BuiltInComponents.triggers.first { it.typeId == "trigger.app_process" }
        org.junit.Assert.assertFalse(meta.params.first { it.key == "package" }.required)
    }

    @Test
    fun predictiveBackProgressIsClampedToZeroOne() {
        assertEquals(0f, predictiveBackOffset(-0.4f), 0f)
        assertEquals(0f, predictiveBackOffset(0f), 0f)
        assertEquals(0.35f, predictiveBackOffset(0.35f), 0f)
        assertEquals(1f, predictiveBackOffset(1.4f), 0f)
    }

    @Test
    fun nestedItemAtPathResolvesChildrenAndBranches() {
        val child = CommandItem(2, "子", "", Ic.Bolt, "action.delay")
        val branchChild = CommandItem(3, "分支子", "", Ic.Bolt, "action.delay")
        val block = CommandItem(1, "如果", "", Ic.Bolt, "block.if", children = listOf(child),
            branches = listOf(CommandBranch(children = listOf(branchChild))))
        val cmd = Cmd(10, false, Ic.Bolt, "t", "", actions = listOf(block))
        assertEquals(1L, cmd.itemAtPath(listOf(0))?.id)
        assertEquals(2L, cmd.itemAtPath(listOf(0, 0))?.id)
        assertEquals(3L, cmd.itemAtPath(listOf(0, -1, 0))?.id)
    }

    @Test
    fun durationPickerParsesValidUnitsAndRejectsInvalid() {
        assertEquals("1" to "秒", parseDuration("1 秒"))
        assertEquals("1.5" to "分钟", parseDuration("1.5 分钟"))
        assertEquals("500" to "毫秒", parseDuration("500毫秒"))
        org.junit.Assert.assertNull(parseDuration(""))
        org.junit.Assert.assertNull(parseDuration("10"))
        org.junit.Assert.assertNull(parseDuration("1 小时"))
    }

    @Test
    fun logMenuOptionsOrderLevelsAndPreserveCustomRetention() {
        assertEquals(
            listOf("错误", "警告", "信息", "调试", "跟踪"),
            com.flowglass.engine.log.TraceLevel.entries.map { it.logLabel() },
        )
        assertEquals(listOf(7, 14, 30), logRetentionOptions(7))
        assertEquals(listOf(3, 7, 14, 30), logRetentionOptions(3))
    }

    @Test
    fun shellReexecutionWarningFlagsEvalAndShellCWithVariablesOnly() {
        org.junit.Assert.assertNotNull(shellReexecutionWarning("eval {payload}"))
        org.junit.Assert.assertNotNull(shellReexecutionWarning("sh -c {payload}"))
        org.junit.Assert.assertNotNull(shellReexecutionWarning("bash -c \"echo {payload}\""))
        org.junit.Assert.assertNotNull(shellReexecutionWarning("EVAL {payload}"))
        listOf(
            "echo {payload}", "eval %{payload}", "eval \${HOME}",
            "eval echo hello", "evaluate the result", "sh -c 'echo hello'", "",
        ).forEach { org.junit.Assert.assertNull(shellReexecutionWarning(it)) }
    }

    @Test
    fun notificationDisplayFormattingAndRoundTrip() {
        val meta = requireNotNull(com.flowglass.engine.BuiltInComponents.registry().find("action.post_notification"))
        val emptyTitle = CommandItem(1, "发送通知", "|{上一步结果}", Ic.Bell, "action.post_notification")
        assertEquals("发送通知：{上一步结果}", emptyTitle.display)
        assertEquals("{上一步结果}", notificationDisplayText(emptyTitle.parameter))

        val withTitle = CommandItem(2, "发送通知", "每日报告|{上一步结果}|保留", Ic.Bell, "action.post_notification")
        assertEquals("发送通知：每日报告 · {上一步结果}|保留", withTitle.display)

        val fields = ParameterForm.fields(meta, "|{上一步结果}")
        assertEquals("", fields["title"])
        assertEquals("{上一步结果}", fields["content"])
        assertEquals("|{上一步结果}", ParameterForm.compose(meta, fields).getOrThrow())

        assertEquals(2, parameterSummaryMaxLines("action.post_notification"))
        assertEquals(1, parameterSummaryMaxLines("action.toast"))
        assertEquals(1, parameterSummaryMaxLines(null))

        val command = Cmd(
            id = 3, auto = false, ic = Ic.Bell, title = "通知测试", desc = "",
            actions = listOf(
                CommandItem(4, "复制到剪贴板", "已复制", Ic.Copy, "action.copy_clipboard"),
                CommandItem(5, "发送通知", "|{上一步结果}", Ic.Bell, "action.post_notification"),
            ),
        )
        assertEquals("复制到剪贴板：已复制 → 发送通知：{上一步结果}", command.actions.joinToString(" → "))
    }
}

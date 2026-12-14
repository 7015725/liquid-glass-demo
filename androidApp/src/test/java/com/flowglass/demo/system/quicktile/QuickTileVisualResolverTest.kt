package com.flowglass.demo.system.quicktile

import com.flowglass.demo.ui.Cmd
import com.flowglass.demo.ui.Ic
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QuickTileVisualResolverTest {

    private fun sampleCmd(id: Long, title: String, auto: Boolean = false, iconId: String? = "tabler:sun") =
        Cmd(
            id = id,
            auto = auto,
            ic = Ic.Tap,
            title = title,
            desc = "",
            actions = emptyList(),
            iconId = iconId,
        )

    @Test
    fun resolvesTitleIconFallbackAndTruthyGlobalVariable() {
        val cmd = sampleCmd(10L, "开启省电模式", iconId = "tabler:battery")
        val resolved = QuickTileVisualResolver.resolve(
            config = QuickTileSlotConfig(
                slot = 1,
                cmdId = 10L,
                label = "",
                subtitle = "省电开关",
                stateVar = "power_save",
                toggleStateVarOnClick = true,
            ),
            commandsById = mapOf(10L to cmd),
            globals = mapOf("power_save" to JsonPrimitive(true)),
        )

        assertEquals("开启省电模式", resolved.title)
        assertEquals("省电开关", resolved.subtitle)
        assertEquals("tabler:battery", resolved.iconId)
        assertTrue(resolved.active)
        assertFalse(resolved.missingCommand)
        assertFalse(resolved.missingStateVar)
        assertEquals("true", resolved.stateVarCurrentValue)
        assertTrue(
            QuickTileVisualResolver.summaryLine(
                QuickTileSlotConfig(slot = 1, cmdId = 10L, stateVar = "power_save", toggleStateVarOnClick = true),
                resolved,
            ).contains("翻转：power_save"),
        )
    }

    @Test
    fun flagsDeletedCommandAndDeletedVariableWithoutSilentlyFallingBack() {
        val config = QuickTileSlotConfig(
            slot = 2,
            cmdId = 999L,
            label = "",
            stateVar = "removed_flag",
        )
        val resolved = QuickTileVisualResolver.resolve(
            config = config,
            commandsById = emptyMap(),
            globals = emptyMap(),
        )

        assertTrue(resolved.missingCommand)
        assertTrue(resolved.missingStateVar)
        assertFalse(resolved.active)
        assertEquals("流光 2", resolved.title)
        val summary = QuickTileVisualResolver.summaryLine(config, resolved)
        assertTrue(summary.contains("绑定指令已删除"))
        assertTrue(summary.contains("变量已删除"))
    }

    @Test
    fun disabledSlotProducesClearActivationPrompt() {
        val config = QuickTileSlotConfig.defaultFor(7)
        val resolved = QuickTileVisualResolver.resolve(config, emptyMap(), emptyMap())
        assertFalse(resolved.enabled)
        assertEquals("流光 7", resolved.title)
        assertTrue(QuickTileVisualResolver.summaryLine(config, resolved).contains("未启用"))
    }
}

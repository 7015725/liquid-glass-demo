package com.flowglass.engine

import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class FloatingToolModelTest {
    private val registry = BuiltInComponents.registry()

    @Test
    fun defaultSpecRoundTripsThroughJson() {
        val original = FloatingToolSpec()
        val encoded = FloatingToolCodec.encode(original)
        val decoded = FloatingToolCodec.decode(encoded)
        assertEquals(original, decoded)
        assertEquals(1, decoded.buttons.size)
        assertEquals(FloatingToolLayout.HORIZONTAL, decoded.layout)
    }

    @Test
    fun sanitizesOutOfRangeAppearanceBehaviorAndButtonBounds() {
        val hugeButtons = (1..30).map { i ->
            FloatingToolButton(
                id = "btn_$i",
                label = "  按钮 $i  ",
                tapActions = List(40) {
                    RuleComponent("action.toast", mapOf("text" to JsonPrimitive("t")))
                },
            )
        }
        val dirty = FloatingToolSpec(
            layout = FloatingToolLayout.GRID,
            columns = 99,
            appearance = FloatingToolAppearance(
                style = "invalid",
                opacityPercent = 5,
                size = "giant",
                cornerStyle = "triangle",
                accentTone = "rainbow",
            ),
            behavior = FloatingToolBehavior(
                initialXPercent = -20,
                initialYPercent = 180,
                autoCloseSeconds = 999_999,
            ),
            buttons = hugeButtons,
        )
        val clean = dirty.sanitized()
        assertEquals(FloatingToolSpec.MAX_COLUMNS, clean.columns)
        assertEquals("theme", clean.appearance.style)
        assertEquals(FloatingToolAppearance.MIN_OPACITY, clean.appearance.opacityPercent)
        assertEquals("medium", clean.appearance.size)
        assertEquals("rounded", clean.appearance.cornerStyle)
        assertEquals("primary", clean.appearance.accentTone)
        assertEquals(0, clean.behavior.initialXPercent)
        assertEquals(100, clean.behavior.initialYPercent)
        assertEquals(FloatingToolBehavior.MAX_AUTO_CLOSE_SECONDS, clean.behavior.autoCloseSeconds)
        assertEquals(FloatingToolSpec.MAX_BUTTONS, clean.buttons.size)
        assertEquals(FloatingToolButton.MAX_ACTIONS_PER_TRIGGER, clean.buttons.first().tapActions.size)
        assertEquals("按钮 1", clean.buttons.first().label)
    }

    @Test
    fun validationRejectsSelfNestingAndContainerBlocksWhileAllowingNormalAndCloseActions() {
        val badSpec = FloatingToolSpec(
            buttons = listOf(
                FloatingToolButton(
                    id = "b1",
                    label = "坏按钮",
                    tapActions = listOf(
                        RuleComponent("action.show_floating_tool"),
                        RuleComponent("block.if"),
                    ),
                    longPressActions = listOf(
                        RuleComponent("block.loop"),
                    ),
                ),
            ),
        )
        val errors = FloatingToolCodec.validate(badSpec, registry)
        assertTrue(errors.any { "显示悬浮工具" in it || "action.show_floating_tool" in it }, "Errors=$errors")
        assertTrue(errors.any { "如果" in it || "循环" in it || "容器" in it }, "Errors=$errors")

        val goodSpec = FloatingToolSpec(
            buttons = listOf(
                FloatingToolButton(
                    id = "b1",
                    label = "复制并关闭",
                    tapActions = listOf(
                        RuleComponent("action.copy_clipboard", mapOf("text" to JsonPrimitive("{local.code}"))),
                        RuleComponent("action.close_floating_tool", mapOf("tag" to JsonPrimitive("otp"))),
                    ),
                    longPressActions = listOf(
                        RuleComponent("action.toast", mapOf("text" to JsonPrimitive("长按"))),
                    ),
                ),
            ),
        )
        assertEquals(emptyList(), FloatingToolCodec.validate(goodSpec, registry))
    }

    @Test
    fun expandsDisplayLabelsSafelyEvenWithQuotesAndNewlinesAndRewritesVariables() {
        val spec = FloatingToolSpec(
            buttons = listOf(
                FloatingToolButton(
                    id = "b1",
                    label = "复制 {rule.验证码}",
                    tapActions = listOf(
                        RuleComponent("action.copy_clipboard", mapOf("text" to JsonPrimitive("{rule.验证码}-{global.后缀}"))),
                    ),
                    longPressActions = listOf(
                        RuleComponent("action.toast", mapOf("text" to JsonPrimitive("来自 {rule.验证码}"))),
                    ),
                ),
            ),
        )
        val expanded = FloatingToolCodec.expandDisplayLabels(
            spec,
            mapOf(
                "rule.验证码" to "\"8842\"\n换行",
                "验证码" to "\"8842\"\n换行",
            ),
        )
        assertEquals("复制 \"8842\"\n换行", expanded.buttons.single().label)
        // Re-encoding expanded spec must still be valid JSON!
        assertEquals(expanded, FloatingToolCodec.decode(FloatingToolCodec.encode(expanded)))

        val renamed = FloatingToolCodec.rewriteVariables(spec) { text ->
            text.replace("{rule.验证码}", "{rule.动态码}")
        }
        assertEquals("复制 {rule.动态码}", renamed.buttons.single().label)
        assertEquals(
            JsonPrimitive("{rule.动态码}-{global.后缀}"),
            renamed.buttons.single().tapActions.single().params["text"],
        )
        assertEquals(
            JsonPrimitive("来自 {rule.动态码}"),
            renamed.buttons.single().longPressActions.single().params["text"],
        )
        assertFalse(FloatingToolCodec.summaryText("otp_bar", spec).isBlank())
    }
}

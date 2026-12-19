package com.flowglass.engine

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Structural guard: every built-in component must declare how it executes. This is intentionally
 * a loop over the registry rather than a hard-coded count, so a newly added component is checked
 * automatically.
 */
class ComponentLayerDeclarationTest {
    @Test
    fun everyComponentDeclaresAtLeastOneImplementation() {
        BuiltInComponents.all.forEach { meta ->
            assertTrue(meta.supports.isNotEmpty(), "${meta.typeId} 没有声明执行层")
            assertEquals(
                meta.supports.size,
                meta.supports.map { it.layer }.distinct().size,
                "${meta.typeId} 重复声明了执行层",
            )
        }
    }

    @Test
    fun engineInternalComponentsOnlyDeclareNormal() {
        val multiLayerConditions = mapOf(
            "condition.variable" to listOf(ExecutionLayer.ROOT, ExecutionLayer.NORMAL),
            "condition.foreground_app" to listOf(ExecutionLayer.XPOSED, ExecutionLayer.ROOT, ExecutionLayer.NORMAL),
            "condition.current_activity" to listOf(ExecutionLayer.XPOSED, ExecutionLayer.ROOT, ExecutionLayer.NORMAL),
            "condition.app_audio_focus" to listOf(ExecutionLayer.XPOSED),
            "condition.ime_visible" to listOf(ExecutionLayer.XPOSED, ExecutionLayer.NORMAL),
            "condition.notification_panel" to listOf(ExecutionLayer.XPOSED),
            "condition.qs_tile_state" to listOf(ExecutionLayer.XPOSED),
            "condition.screen_color_match" to listOf(ExecutionLayer.ROOT, ExecutionLayer.NORMAL),
            "condition.screen_image_exists" to listOf(ExecutionLayer.ROOT, ExecutionLayer.NORMAL),
            "condition.screen_region_stable" to listOf(ExecutionLayer.ROOT, ExecutionLayer.NORMAL),
            "condition.screen_text_ocr" to listOf(ExecutionLayer.ROOT, ExecutionLayer.NORMAL),
            "condition.sensors_off" to listOf(ExecutionLayer.ROOT, ExecutionLayer.NORMAL),
            "condition.service_running" to listOf(ExecutionLayer.ROOT, ExecutionLayer.NORMAL),
            "condition.app_has_task" to listOf(ExecutionLayer.ROOT),
        )
        BuiltInComponents.all
            .filter {
                (it.kind == ComponentKind.CONDITION && it.typeId !in multiLayerConditions) ||
                    it.block != null
            }
            .forEach { meta ->
                assertEquals(
                    listOf(ExecutionLayer.NORMAL),
                    meta.supports.map { it.layer },
                    "${meta.typeId} 是普通层组件，只能声明普通层",
                )
            }
        multiLayerConditions.forEach { (typeId, expectedLayers) ->
            val meta = BuiltInComponents.registry().find(typeId)!!
            assertEquals(
                expectedLayers,
                meta.supports.map { it.layer },
                "$typeId 的执行层声明与预期不符",
            )
        }
    }

    @Test
    fun everyActionAndTriggerPublishesAnExecutableLayer() {
        // The process/crash triggers are deliberately XPOSED-only: they are system-server events
        // with no normal or Root fallback, and declaring a fake normal implementation would make
        // the editor promise behavior the app cannot deliver.
        val xposedOnlyTriggers = setOf(
            "trigger.app_process", "trigger.app_crash", "trigger.keyguard", "trigger.media",
            "trigger.foreground_service", "trigger.app_method_call", "trigger.activity",
            "trigger.task_removed", "trigger.audio_focus",
            "trigger.back_nav_start", "trigger.back_nav_done", "trigger.dynamic_shortcut",
            "trigger.key_event", "trigger.key_advanced", "trigger.key_combine",
            "trigger.shade",
        )
        BuiltInComponents.all
            .filter { it.kind == ComponentKind.ACTION && it.block == null || it.kind == ComponentKind.TRIGGER }
            .forEach { meta ->
                assertTrue(
                    meta.supports.any { it.layer != ExecutionLayer.XPOSED } || meta.typeId in xposedOnlyTriggers,
                    "${meta.typeId} 只有 LSPosed 事件层，缺少可执行层",
                )
            }
    }

    @Test
    fun rootOnlyShellHasNoNormalFallback() {
        val shell = BuiltInComponents.registry().find("action.root_shell")!!
        assertEquals(listOf(ExecutionLayer.ROOT), shell.supports.map { it.layer })
        assertFalse(shell.supports.any { it.layer == ExecutionLayer.NORMAL })
    }

    @Test
    fun foregroundTriggerDeclaresForegroundApplicationCapability() {
        val foreground = BuiltInComponents.registry().find("trigger.app_foreground")!!
        assertEquals(ApplicationCapability.FOREGROUND_EVENTS, foreground.applicationCapability)
        assertTrue(foreground.supports.any { it.layer == ExecutionLayer.NORMAL })
    }
}

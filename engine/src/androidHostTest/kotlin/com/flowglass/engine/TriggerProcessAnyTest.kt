package com.flowglass.engine

import com.flowglass.engine.trigger.TriggerBinding
import com.flowglass.engine.trigger.TriggerComponent
import com.flowglass.engine.trigger.TriggerEvent
import com.flowglass.engine.trigger.TriggerKinds
import com.flowglass.engine.trigger.TriggerMatcher
import com.flowglass.engine.trigger.TriggerRule
import com.flowglass.engine.trigger.TriggerSource
import com.flowglass.engine.trigger.TriggerStateStore
import com.flowglass.engine.trigger.TriggerTypes
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TriggerProcessAnyTest {
    private fun binding(packageName: String?): TriggerBinding {
        val params = buildMap {
            put("event", JsonPrimitive("started"))
            if (packageName != null) put("package", JsonPrimitive(packageName))
        }
        val component = TriggerComponent(
            typeId = TriggerTypes.APP_PROCESS,
            name = "app_process",
            params = params,
        )
        val rule = TriggerRule(
            id = "r",
            cmdId = 1L,
            name = "r",
            enabled = true,
            triggers = listOf(component),
        )
        return TriggerBinding(rule, 0, component, TriggerTypes.sourceOf(TriggerTypes.APP_PROCESS))
    }

    private fun match(packageName: String?, app: String): Boolean = TriggerMatcher.matches(
        binding = binding(packageName),
        event = TriggerEvent(
            kind = TriggerKinds.APP_PROCESS_STARTED,
            source = TriggerSource.SYSTEM,
            atEpochMs = 0L,
            data = mapOf("app" to app, "event" to "started"),
        ),
        states = TriggerStateStore(),
    )

    @Test
    fun blankPackageMatchesAnyApp() {
        assertTrue(match(null, "com.example.any"))
        assertTrue(match("", "com.other.app"))
    }

    @Test
    fun explicitPackageStillFilters() {
        assertTrue(match("com.example.app", "com.example.app"))
        assertTrue(match("com.example.app", "com.example.app@0"))
        assertFalse(match("com.example.app", "com.other.app"))
    }

    @Test
    fun blankPackageStillRequiresEventKind() {
        val binding = binding(null)
        val ended = TriggerEvent(
            kind = TriggerKinds.APP_PROCESS_ENDED,
            source = TriggerSource.SYSTEM,
            atEpochMs = 0L,
            data = mapOf("app" to "com.example.any", "event" to "ended"),
        )
        assertFalse(TriggerMatcher.matches(binding, ended, TriggerStateStore()))
    }
}

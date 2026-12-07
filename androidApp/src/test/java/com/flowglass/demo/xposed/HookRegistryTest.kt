package com.flowglass.demo.xposed

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HookRegistryTest {

    @Test
    fun everyFamilyHasAtLeastOneSpec() {
        val byFamily = SystemHookCandidates.allSpecs()
            .flatMap { spec -> listOfNotNull(spec.family, spec.alsoFamily).map { it to spec } }
            .groupBy({ it.first }, { it.second })
        listOf(
            SystemHookFamily.FOREGROUND,
            SystemHookFamily.PROCESS,
            SystemHookFamily.CRASH,
            SystemHookFamily.KEYGUARD,
            SystemHookFamily.MEDIA,
            SystemHookFamily.FOREGROUND_SERVICE,
            SystemHookFamily.CLIPBOARD,
            SystemHookFamily.KEYS,
            SystemHookFamily.ACTIVITY,
            SystemHookFamily.TASK,
            SystemHookFamily.AUDIO,
            SystemHookFamily.IME,
            SystemHookFamily.BACK_NAV,
            SystemHookFamily.SHORTCUT,
            SystemHookFamily.GESTURE,
        ).forEach { family ->
            assertTrue("family $family has no spec", byFamily[family].orEmpty().isNotEmpty())
        }
    }

    @Test
    fun onlyTheReviewedWritePointsMayIntercept() {
        val intercepts = SystemHookCandidates.allSpecs().filter { it.intent == HookIntent.INTERCEPT }
        assertEquals(
            listOf("inputFilter.sendInputEvent", "pwm.interceptKeyBeforeQueueing"),
            intercepts.map { it.label }.sorted(),
        )
        val key = intercepts.single { it.label == "pwm.interceptKeyBeforeQueueing" }
        assertEquals("interceptKeyBeforeQueueing", key.methodName)
        assertEquals(HookEventSource.FIRST_ARGUMENT_KEY_EVENT, key.source)
        val filter = intercepts.single { it.label == "inputFilter.sendInputEvent" }
        assertEquals("android.view.InputFilter", filter.className)
        assertEquals("sendInputEvent", filter.methodName)
    }

    @Test
    fun labelsAreUnique() {
        val labels = SystemHookCandidates.allSpecs().map { it.label }
        assertEquals(labels.size, labels.toSet().size)
    }
}

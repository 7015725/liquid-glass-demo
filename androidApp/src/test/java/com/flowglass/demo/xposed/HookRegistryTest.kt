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

    @Test
    fun inventoryCountsBothIntentsAndMatchesInterceptList() {
        assertTrue(HookInventory.describe().contains("KEYS(obs=1,int=1)"))
        assertEquals(2, HookInventory.intercepting().size)
    }

    @Test
    fun hookSpecDefaultsToObserveEnforcesAllowlistAndRejectsBlanks() {
        fun spec(intent: HookIntent = HookIntent.OBSERVE, allowed: Boolean = false) = HookSpec(
            label = "demo", className = "com.example.Target", methodName = "run",
            source = HookEventSource.FIRST_ARGUMENT_KEY_EVENT, family = SystemHookFamily.KEYS,
            kind = SystemHookProtocol.EVENT_KEY_DOWN, intent = intent, interceptAllowed = allowed,
        )
        assertEquals(HookIntent.OBSERVE, spec().intent)
        org.junit.Assert.assertThrows(IllegalArgumentException::class.java) { spec(HookIntent.INTERCEPT, allowed = false) }
        assertEquals(HookIntent.INTERCEPT, spec(HookIntent.INTERCEPT, allowed = true).intent)
        org.junit.Assert.assertThrows(IllegalArgumentException::class.java) { spec().copy(label = " ") }
        org.junit.Assert.assertThrows(IllegalArgumentException::class.java) { spec().copy(methodName = "") }
    }

    @Test
    fun bridgeContractAndCallbackSplitKeepObserveReadOnly() {
        val names = HookBridge::class.java.methods.map { it.name }.toSet()
        assertEquals(
            setOf("getApiLevel", "log", "findClass", "hookAllMethods", "hookAllMethodsIntercept",
                "hookMethod", "getObjectField", "callMethod", "callStaticMethod", "readPreferences"),
            names,
        )
        org.junit.Assert.assertFalse(names.any { it.contains("replace", ignoreCase = true) })
        org.junit.Assert.assertFalse(names.any { it.contains("setArg", ignoreCase = true) })
        org.junit.Assert.assertFalse(names.any { it.contains("skip", ignoreCase = true) })

        assertTrue(ObserveCallback::class.java.methods.none { it.name == "before" })
        assertTrue(InterceptCallback::class.java.methods.any { it.name == "before" })
        assertTrue(BeforeHookDecision.swallow(0).skip)
        assertEquals(0, BeforeHookDecision.swallow(0).result)

        var seen: Triple<Any?, Array<Any?>, Any?>? = null
        ObserveCallback { thisObject, args, result -> seen = Triple(thisObject, args, result) }
            .after("receiver", arrayOf("first"), "result")
        assertEquals("receiver", seen!!.first)
        assertEquals("first", seen!!.second.single())
        assertEquals("result", seen!!.third)

        var beforeRuns = 0
        var skipRequested = false
        val bridge = object : HookBridge {
            override val apiLevel = 101
            override fun log(message: String) = Unit
            override fun findClass(name: String, loader: ClassLoader): Class<*> = Any::class.java
            override fun readPreferences(name: String): Map<String, String> = emptyMap()
            override fun getObjectField(instance: Any?, name: String): Any? = null
            override fun callMethod(instance: Any?, name: String, vararg args: Any?): Any? = null
            override fun callStaticMethod(clazz: Class<*>, name: String, vararg args: Any?): Any? = null
            override fun hookMethod(method: java.lang.reflect.Method, spec: HookSpec, callback: ObserveCallback) = true
            override fun hookAllMethods(clazz: Class<*>, methodName: String, spec: HookSpec, callback: ObserveCallback) = 1
            override fun hookAllMethodsIntercept(clazz: Class<*>, methodName: String, spec: HookSpec, callback: InterceptCallback): Int {
                beforeRuns++
                skipRequested = callback.before(null, arrayOf<Any?>()).skip
                return 1
            }
        }
        val keySpec = HookSpec(
            "pwm.key", "com.android.server.wm.PhoneWindowManager", "interceptKeyBeforeQueueing",
            HookEventSource.FIRST_ARGUMENT_KEY_EVENT, SystemHookFamily.KEYS,
            SystemHookProtocol.EVENT_KEY_DOWN, HookIntent.INTERCEPT, interceptAllowed = true,
        )
        bridge.hookAllMethodsIntercept(Any::class.java, "run", keySpec, object : InterceptCallback {
            override fun before(thisObject: Any?, args: Array<Any?>) = BeforeHookDecision.swallow(0)
            override fun after(thisObject: Any?, args: Array<Any?>, result: Any?) = Unit
        })
        assertEquals(1, beforeRuns)
        assertTrue(skipRequested)
    }

    @Test
    fun writePolicyHonoursObserveOnlyAndPreferences() {
        val observeSpec = HookSpec(
            "obs", "c", "m", HookEventSource.FIRST_ARGUMENT_KEY_EVENT,
            SystemHookFamily.KEYS, SystemHookProtocol.EVENT_KEY_DOWN,
        )
        val interceptSpec = observeSpec.copy(label = "int", intent = HookIntent.INTERCEPT, interceptAllowed = true)
        try {
            org.junit.Assert.assertFalse(HookWritePolicy.allowsIntercept(observeSpec))
            assertTrue(HookWritePolicy.allowsIntercept(interceptSpec))

            HookWritePolicy.observeOnly = true
            org.junit.Assert.assertFalse(HookWritePolicy.allowsIntercept(interceptSpec))

            HookWritePolicy.observeOnly = false
            HookWritePolicy.apply(mapOf(HookWritePolicy.KEY_OBSERVE_ONLY to "true"))
            assertTrue(HookWritePolicy.observeOnly)
            org.junit.Assert.assertFalse(HookWritePolicy.allowsIntercept(interceptSpec))

            HookWritePolicy.apply(emptyMap())
            org.junit.Assert.assertFalse(HookWritePolicy.observeOnly)
            HookWritePolicy.apply(mapOf(HookWritePolicy.KEY_OBSERVE_ONLY to "yes please"))
            org.junit.Assert.assertFalse(HookWritePolicy.observeOnly)
            assertTrue(HookWritePolicy.allowsIntercept(interceptSpec))
        } finally {
            HookWritePolicy.observeOnly = false
        }
    }
}

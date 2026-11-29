package com.flowglass.demo.xposed

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Keeps the bridge from growing a write surface. This is intentionally a reflection test: adding
 * a `replaceResult`/`setArgument` method would be visible here even if no current caller uses it.
 */
class HookBridgeContractTest {
    @Test
    fun bridgeOnlyExposesReadAndObserveOperations() {
        val names = HookBridge::class.java.methods.map { it.name }.toSet()
        assertEquals(
            setOf("getApiLevel", "log", "findClass", "hookAllMethods", "hookAllMethodsIntercept",
                "hookMethod", "getObjectField", "callMethod", "callStaticMethod", "readPreferences"),
            names,
        )
        assertFalse(names.any { it.contains("replace", ignoreCase = true) })
        assertFalse(names.any { it.contains("setArg", ignoreCase = true) })
        assertFalse(names.any { it.contains("skip", ignoreCase = true) })
    }

    @Test
    fun observersCannotReachTheBeforePhase() {
        // 观察回调只有 after；before 只存在于 InterceptCallback，且安装入口要过 HookWritePolicy。
        assertTrue(ObserveCallback::class.java.methods.none { it.name == "before" })
        assertTrue(InterceptCallback::class.java.methods.any { it.name == "before" })
        assertTrue(BeforeHookDecision.swallow(0).skip)
        assertEquals(0, BeforeHookDecision.swallow(0).result)
    }

    @Test
    fun callbackReceivesAThreePartObservation() {
        var seen: Triple<Any?, Array<Any?>, Any?>? = null
        val callback = ObserveCallback { thisObject, args, result ->
            seen = Triple(thisObject, args, result)
        }
        callback.after("receiver", arrayOf("first"), "result")
        assertTrue(seen != null)
        assertEquals("receiver", seen!!.first)
        assertEquals("first", seen!!.second.single())
        assertEquals("result", seen!!.third)
    }
}

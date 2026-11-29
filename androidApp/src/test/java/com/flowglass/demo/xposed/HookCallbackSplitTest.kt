package com.flowglass.demo.xposed

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HookCallbackSplitTest {

    private class RecordingBridge : HookBridge {
        override val apiLevel = 101
        val logs = mutableListOf<String>()
        var beforeRuns = 0
        var skipRequested = false

        override fun log(message: String) { logs += message }
        override fun findClass(name: String, loader: ClassLoader): Class<*> = Any::class.java
        override fun readPreferences(name: String): Map<String, String> = emptyMap()
        override fun getObjectField(instance: Any?, name: String): Any? = null
        override fun callMethod(instance: Any?, name: String, vararg args: Any?): Any? = null
        override fun callStaticMethod(clazz: Class<*>, name: String, vararg args: Any?): Any? = null
        override fun hookMethod(
            method: java.lang.reflect.Method,
            spec: HookSpec,
            callback: ObserveCallback,
        ): Boolean = true

        override fun hookAllMethods(
            clazz: Class<*>,
            methodName: String,
            spec: HookSpec,
            callback: ObserveCallback,
        ): Int = 1

        override fun hookAllMethodsIntercept(
            clazz: Class<*>,
            methodName: String,
            spec: HookSpec,
            callback: InterceptCallback,
        ): Int {
            beforeRuns++
            skipRequested = callback.before(null, arrayOf<Any?>()).skip
            return 1
        }
    }

    private val keySpec = HookSpec(
        label = "pwm.key",
        className = "com.android.server.wm.PhoneWindowManager",
        methodName = "interceptKeyBeforeQueueing",
        source = HookEventSource.FIRST_ARGUMENT_KEY_EVENT,
        family = SystemHookFamily.KEYS,
        kind = SystemHookProtocol.EVENT_KEY_DOWN,
        intent = HookIntent.INTERCEPT,
        interceptAllowed = true,
    )

    @Test
    fun anInterceptSpecCanReachBefore() {
        val bridge = RecordingBridge()
        bridge.hookAllMethodsIntercept(Any::class.java, "run", keySpec, object : InterceptCallback {
            override fun before(thisObject: Any?, args: Array<Any?>) = BeforeHookDecision.swallow(0)
            override fun after(thisObject: Any?, args: Array<Any?>, result: Any?) = Unit
        })
        assertEquals(1, bridge.beforeRuns)
        assertTrue(bridge.skipRequested)
    }

    @Test
    fun observeCallbacksCannotSkip() {
        val observe = ObserveCallback { _, _, _ -> Unit }
        // 编译期就失败：observe 上没有 before/swallow。此处用反射断言接口形状。
        assertFalse(ObserveCallback::class.java.methods.any { it.name == "before" })
        assertTrue(InterceptCallback::class.java.methods.any { it.name == "before" })
    }
}

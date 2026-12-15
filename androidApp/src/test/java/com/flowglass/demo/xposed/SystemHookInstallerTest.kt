package com.flowglass.demo.xposed

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 安装计划是行为的一部分：顺序改变会让首次 LOADED 心跳看到不完整的计数，按键回退点选错则会
 * 重复上报。这里用假桥把「装哪些、按什么顺序、计数怎么记」钉死，不依赖框架。
 */
class SystemHookInstallerTest {

    private val loader: ClassLoader =
        SystemHookInstallerTest::class.java.classLoader ?: ClassLoader.getSystemClassLoader()

    private class RecordingBridge : HookBridge {
        override val apiLevel = 101
        val installs = mutableListOf<String>()
        val logs = mutableListOf<String>()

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
        ): Int {
            installs += spec.label
            return 1
        }

        override fun hookAllMethodsIntercept(
            clazz: Class<*>,
            methodName: String,
            spec: HookSpec,
            callback: InterceptCallback,
        ): Int {
            installs += spec.label
            return 1
        }
    }

    private fun installer(
        bridge: RecordingBridge,
        counts: MutableMap<SystemHookFamily, Int>,
        contexts: MutableList<String>,
    ) = SystemHookInstaller(
        bridge = { bridge },
        log = bridge::log,
        installed = { family, count -> counts.merge(family, count, Int::plus) },
        contextReady = { contexts += it },
        observeHook = { ObserveCallback { _, _, _ -> } },
        interceptHook = {
            object : InterceptCallback {
                override fun before(thisObject: Any?, args: Array<Any?>) = BeforeHookDecision.CONTINUE
                override fun after(thisObject: Any?, args: Array<Any?>, result: Any?) = Unit
            }
        },
    )

    @Test
    fun theInstallPlanKeepsTheOriginalOrder() {
        val bridge = RecordingBridge()
        val counts = mutableMapOf<SystemHookFamily, Int>()
        val contexts = mutableListOf<String>()

        installer(bridge, counts, contexts).installAll(loader)

        val expected = (
            SystemHookCandidates.resumed +
                SystemHookCandidates.tasks +
                SystemHookCandidates.audioFocus +
                SystemHookCandidates.ime +
                SystemHookCandidates.backNav +
                SystemHookCandidates.shortcuts +
                SystemHookCandidates.gesture +
                SystemHookCandidates.process +
                SystemHookCandidates.keyguard +
                SystemHookCandidates.media +
                SystemHookCandidates.foregroundService +
                SystemHookCandidates.clipboard
            ).map { it.label } + listOf(
            "pwm.interceptKeyBeforeQueueing",
            "bootstrap.systemMain",
            "bootstrap.startBootstrapServices",
            "bootstrap.systemReady",
        )
        assertEquals(expected, bridge.installs)
    }

    @Test
    fun countsAreReportedPerFamilyAndKeysStopAfterTheFirstWorkingPoint() {
        val bridge = RecordingBridge()
        val counts = mutableMapOf<SystemHookFamily, Int>()
        val contexts = mutableListOf<String>()

        installer(bridge, counts, contexts).installAll(loader)

        assertEquals(1, counts[SystemHookFamily.KEYS])
        assertEquals(SystemHookCandidates.resumed.size, counts[SystemHookFamily.FOREGROUND])
        assertEquals(1, counts[SystemHookFamily.ACTIVITY])
        assertEquals(1, counts[SystemHookFamily.TASK])
        assertEquals(2, counts[SystemHookFamily.AUDIO])
        assertEquals(SystemHookCandidates.ime.size, counts[SystemHookFamily.IME])
        assertEquals(3, counts[SystemHookFamily.BACK_NAV])
        assertEquals(2, counts[SystemHookFamily.SHORTCUT])
        assertEquals(2, counts[SystemHookFamily.GESTURE])
        assertEquals(4, counts[SystemHookFamily.PROCESS])
        assertEquals(2, counts[SystemHookFamily.CRASH])
        assertEquals(listOf("register state receiver (initial)"), contexts)
    }
}

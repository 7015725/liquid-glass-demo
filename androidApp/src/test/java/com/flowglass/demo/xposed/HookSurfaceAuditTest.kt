package com.flowglass.demo.xposed

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 用源码扫描把「受控写入」边界钉死：新增拦截、跳过原方法或设置写入都必须显式出现在白名单里，
 * 让评审看到。只观察不再是唯一允许的形态。
 */
class HookSurfaceAuditTest {

    private val mainSources: File = generateSequence(File("").absoluteFile) { it.parentFile }
        .map { File(it, "src/main/java") }
        .first { it.isDirectory }

    private fun kotlinFiles(): List<File> =
        mainSources.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()

    @Test
    fun skippingTheOriginalMethodIsLimitedToTheSystemHook() {
        val swallowCallers = kotlinFiles()
            .filter { it.readText().contains("BeforeHookDecision.swallow(") }
            .map { it.name }
            .sorted()
        assertTrue(
            "unexpected swallow callers: $swallowCallers",
            swallowCallers.all { it in setOf("SystemHook.kt", "SystemUiHook.kt") },
        )

        // The factory itself lives in HookBridge.kt; no other file may build a skip decision by hand.
        val skipBuilders = kotlinFiles()
            .filter { it.readText().contains("skip = true") }
            .map { it.name }
            .sorted()
        assertEquals(listOf("HookBridge.kt"), skipBuilders)
    }

    @Test
    fun everyInterceptSpecIsExplicitlyAllowlisted() {
        val intercepts = SystemHookCandidates.allSpecs().filter { it.intent == HookIntent.INTERCEPT }
        assertTrue("at least the key interception must remain available", intercepts.isNotEmpty())
        assertTrue(
            "every intercepting spec needs interceptAllowed=true: ${intercepts.map { it.label }}",
            intercepts.all { it.interceptAllowed },
        )
        // Two reviewed write points only: PWM key swallow and the input-filter chaining hook.
        // Adding a third is a deliberate policy change, not a drive-by.
        assertEquals(
            listOf("inputFilter.sendInputEvent", "pwm.interceptKeyBeforeQueueing"),
            intercepts.map { it.label }.sorted(),
        )
    }

    @Test
    fun theBridgeExposesNoResultOrArgumentMutationApi() {
        val forbidden = listOf("setResult", "setThrowable", "proceedWith", "replaceArgs", "setArgs")
        val exposed = HookBridge::class.java.methods.map { it.name }
        forbidden.forEach { name ->
            assertTrue("HookBridge must not expose $name", exposed.none { it.contains(name, ignoreCase = true) })
        }
    }

    @Test
    fun userMethodHooksStayObserveOnly() {
        val methodPackage = File(mainSources, "com/flowglass/demo/xposed/method")
        val offenders = methodPackage.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .filter { file ->
                val text = file.readText()
                text.contains("InterceptCallback") || text.contains("BeforeHookDecision")
            }
            .map { it.name }
            .toList()
        assertTrue("user method hooks must stay read-only: $offenders", offenders.isEmpty())
    }

    @Test
    fun accessibilityHooksStayObserveOnly() {
        val a11y = File(mainSources, "com/flowglass/demo/xposed/a11y")
        val offenders = a11y.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .filter { it.readText().contains("BeforeHookDecision") }
            .map { it.name }
            .toList()
        assertTrue("a11y hooks must stay read-only: $offenders", offenders.isEmpty())
    }

    @Test
    fun settingsWritesAreLimitedToTheAccessibilityWriteBack() {
        // The keep-alive is the one place that writes system state, and it only writes
        // enabled_accessibility_services: one in-process path, one system_server path.
        val writers = kotlinFiles()
            .filter { it.readText().contains("Settings.Secure.putString(") }
            .map { it.name }
            .sorted()
        assertEquals(listOf("A11yDirectWriter.kt", "A11yKeepAliveHook.kt"), writers)
    }
}

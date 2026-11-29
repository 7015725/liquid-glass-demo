package com.flowglass.demo.xposed

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 用源码扫描把「只观察」这条产品边界钉死。新增写钩子必须先改这里的白名单，从而在评审里
 * 被看到——这正是本测试存在的意义。
 */
class HookSurfaceAuditTest {

    private val mainSources: File = generateSequence(File("").absoluteFile) { it.parentFile }
        .map { File(it, "src/main/java") }
        .first { it.isDirectory }

    private fun kotlinFiles(): List<File> =
        mainSources.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()

    @Test
    fun skippingTheOriginalMethodIsAllowedInExactlyOneFile() {
        val offenders = kotlinFiles()
            .filter { file -> file.readText().contains("BeforeHookDecision.swallow(") }
            .map { it.name }
            .sorted()
        assertEquals(listOf("SystemHook.kt"), offenders)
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
}

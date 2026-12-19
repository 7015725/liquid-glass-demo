package com.flowglass.demo.system.dexkit

import com.flowglass.demo.xposed.HookIntent
import com.flowglass.demo.xposed.SystemHookCandidates
import com.flowglass.demo.xposed.SystemHookFamily
import com.flowglass.engine.methodhook.MethodHookSpec
import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Pure-JVM unit & architectural boundary tests for Phase 5 DexKit resolution.
 */
class DexKitResolutionTest {

    @After
    fun tearDown() {
        DexKitScanner.resetBackendForTest()
    }

    @Test
    fun systemCacheInvalidatesOnFingerprintChangeAndPersistsNegativeCache() {
        val dir = Files.createTempDirectory("dexkit-sys-cache").toFile()
        try {
            val cache = HookResolutionCache(File(dir, "cache.json"), clockMs = { 10_000L })
            val calls = AtomicInteger(0)
            DexKitScanner.backend = object : DexScanBackend {
                override fun isAvailable(): Boolean = true
                override fun findMethods(apkPath: String, query: DexMethodQuery): DexScanResult {
                    val n = calls.incrementAndGet()
                    return if (n == 1) {
                        DexScanResult.Ok(emptyList())
                    } else {
                        DexScanResult.Ok(
                            listOf(
                                ResolvedMethodDescriptor(
                                    className = "com.android.server.wm.ActivityTaskSupervisor",
                                    methodName = "onRecentTaskRemovedOem",
                                    paramTypes = listOf("com.android.server.wm.Task"),
                                    returnType = "void",
                                ),
                            ),
                        )
                    }
                }
            }

            val rule = SystemHookDexResolver.readOnlyRules.first { it.family == SystemHookFamily.TASK }

            // First scan returns empty -> persisted as negative cache for fp-1.
            val first = SystemHookDexResolver.resolveRule(
                rule = rule,
                cache = cache,
                fingerprint = "vendor/device/fp-1",
                jarPathOverride = "/system/framework/services.jar",
            )
            assertFalse(first.found)
            assertEquals(1, calls.get())

            // Second call with same fingerprint hits negative cache without invoking backend again.
            val second = SystemHookDexResolver.resolveRule(
                rule = rule,
                cache = cache,
                fingerprint = "vendor/device/fp-1",
                jarPathOverride = "/system/framework/services.jar",
            )
            assertFalse(second.found)
            assertEquals(1, calls.get())

            // Fingerprint change (OTA update) invalidates cache and triggers a fresh scan.
            val afterOta = SystemHookDexResolver.resolveRule(
                rule = rule,
                cache = cache,
                fingerprint = "vendor/device/fp-2",
                jarPathOverride = "/system/framework/services.jar",
            )
            assertTrue(afterOta.found)
            assertEquals(1, afterOta.candidates.size)
            assertEquals("onRecentTaskRemovedOem", afterOta.candidates.single().methodName)
            assertEquals(2, calls.get())

            // Old fingerprint no longer matches stored entry.
            assertNull(cache.getSystemEntry(rule.ruleId, "vendor/device/fp-1"))
            assertNotNull(cache.getSystemEntry(rule.ruleId, "vendor/device/fp-2"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun systemResolverRefusesInterceptFamiliesAndFindsZeroHookReadOnlyFamilies() {
        // Every INTERCEPT family (KEYS, GESTURE) and non-system_server family must be rejected.
        assertFalse(SystemHookDexResolver.isAllowedFamily(SystemHookFamily.KEYS))
        assertFalse(SystemHookDexResolver.isAllowedFamily(SystemHookFamily.GESTURE))
        assertFalse(SystemHookDexResolver.isAllowedFamily(SystemHookFamily.QS_TILE))
        assertTrue(SystemHookDexResolver.isAllowedFamily(SystemHookFamily.TASK))
        assertTrue(SystemHookDexResolver.isAllowedFamily(SystemHookFamily.FOREGROUND))

        // Every declared rule in readOnlyRules must belong to an allowed read-only family.
        val interceptFamilies = SystemHookCandidates.allSpecs()
            .filter { it.intent == HookIntent.INTERCEPT }
            .map { it.family }
            .toSet()
        for (rule in SystemHookDexResolver.readOnlyRules) {
            assertTrue("rule ${rule.ruleId} must be read-only", SystemHookDexResolver.isAllowedFamily(rule.family))
            assertFalse("rule ${rule.ruleId} must not target intercept family", rule.family in interceptFamilies)
        }

        val dir = Files.createTempDirectory("dexkit-refuse").toFile()
        try {
            val cache = HookResolutionCache(File(dir, "cache.json"))
            val forbiddenRule = SystemHookSignatureRule(
                ruleId = "forbidden.keys",
                family = SystemHookFamily.KEYS,
                query = DexMethodQuery(classNameContains = "PhoneWindowManager"),
                description = "must be rejected",
            )
            try {
                SystemHookDexResolver.resolveRule(forbiddenRule, cache, fingerprint = "fp")
                fail("Expected IllegalArgumentException for INTERCEPT family")
            } catch (_: IllegalArgumentException) {
                // expected
            }
        } finally {
            dir.deleteRecursively()
        }

        // Only read-only families whose reported static specs are all 0 should be flagged.
        val missing = SystemHookDexResolver.findZeroHookReadOnlyFamilies(
            mapOf(
                "ats.onRecentTaskRemoved" to 0,
                "keyguard.setKeyguardShown" to 1,
                "pwm.interceptKeyBeforeQueueing" to 0,
                "ims.interceptKeyBeforeDispatching" to 0,
                "clipboard.setPrimaryClip" to 0,
            ),
        )
        assertTrue(SystemHookFamily.TASK in missing)
        assertTrue(SystemHookFamily.CLIPBOARD in missing)
        assertFalse(SystemHookFamily.KEYGUARD in missing)
        assertFalse(SystemHookFamily.KEYS in missing)
    }

    @Test
    fun appMethodFinderReconcilesAcrossVersionUpgradeAndFailsClosedOnAmbiguity() {
        val dir = Files.createTempDirectory("dexkit-app-finder").toFile()
        try {
            val cache = HookResolutionCache(File(dir, "cache.json"), clockMs = { 20_000L })
            val calls = AtomicInteger(0)
            var nextCandidates: List<ResolvedMethodDescriptor> = listOf(
                ResolvedMethodDescriptor(
                    className = "com.example.shop.a.b",
                    methodName = "c",
                    paramTypes = listOf("java.lang.String", "int"),
                    returnType = "boolean",
                ),
            )
            DexKitScanner.backend = object : DexScanBackend {
                override fun isAvailable(): Boolean = true
                override fun findMethods(apkPath: String, query: DexMethodQuery): DexScanResult {
                    calls.incrementAndGet()
                    return DexScanResult.Ok(nextCandidates)
                }
            }

            val query = DexMethodQuery(
                usingStrings = listOf("order_checkout_confirm"),
                paramCount = 2,
            )
            val original = MethodHookSpec(
                id = "call-1-2",
                packageName = "com.example.shop",
                className = "com.example.shop.old.Checkout",
                methodName = "submit",
                paramTypes = listOf("java.lang.String", "int"),
            )

            // v100 scan resolves unique obfuscated target.
            val v100 = AppMethodDexFinder.reconcileHookSpec(
                spec = original,
                versionCode = 100L,
                apkPaths = listOf("/data/app/com.example.shop/base.apk"),
                query = query,
                cache = cache,
            )
            assertTrue(v100 is MethodHookReconcileResult.Updated)
            val updatedV100 = v100 as MethodHookReconcileResult.Updated
            assertFalse(updatedV100.fromCache)
            assertEquals("com.example.shop.a.b", updatedV100.spec.className)
            assertEquals("c", updatedV100.spec.methodName)
            assertEquals(1, calls.get())

            // Same version hits cache without re-scanning.
            val v100Cached = AppMethodDexFinder.reconcileHookSpec(
                spec = original,
                versionCode = 100L,
                apkPaths = listOf("/data/app/com.example.shop/base.apk"),
                query = query,
                cache = cache,
            )
            assertTrue(v100Cached is MethodHookReconcileResult.Updated)
            assertTrue((v100Cached as MethodHookReconcileResult.Updated).fromCache)
            assertEquals(1, calls.get())

            // App upgrades to v101 with new obfuscated method -> invalidates cache and recomputes.
            nextCandidates = listOf(
                ResolvedMethodDescriptor(
                    className = "com.example.shop.x.y",
                    methodName = "z",
                    paramTypes = listOf("java.lang.String", "int"),
                    returnType = "boolean",
                ),
            )
            val v101 = AppMethodDexFinder.reconcileHookSpec(
                spec = updatedV100.spec,
                versionCode = 101L,
                apkPaths = listOf("/data/app/com.example.shop/base.apk"),
                query = query,
                cache = cache,
            )
            assertTrue(v101 is MethodHookReconcileResult.Updated)
            assertEquals("com.example.shop.x.y", (v101 as MethodHookReconcileResult.Updated).spec.className)
            assertEquals("z", v101.spec.methodName)
            assertEquals(2, calls.get())

            // Ambiguous match (2 candidates) must fail closed and refuse to guess.
            nextCandidates = listOf(
                ResolvedMethodDescriptor("com.example.shop.x.y", "z1", listOf("java.lang.String", "int")),
                ResolvedMethodDescriptor("com.example.shop.x.y", "z2", listOf("java.lang.String", "int")),
            )
            val v102 = AppMethodDexFinder.reconcileHookSpec(
                spec = v101.spec,
                versionCode = 102L,
                apkPaths = listOf("/data/app/com.example.shop/base.apk"),
                query = query,
                cache = cache,
            )
            assertTrue(v102 is MethodHookReconcileResult.Ambiguous)
            assertEquals(2, (v102 as MethodHookReconcileResult.Ambiguous).candidates.size)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun xposedPackageNeverReferencesDexKitOrLoadsLibDexKit() {
        val mainSources = generateSequence(File("").absoluteFile) { it.parentFile }
            .map { File(it, "src/main/java") }
            .first { it.isDirectory }
        val xposedDir = File(mainSources, "com/flowglass/demo/xposed")
        assertTrue("xposed source dir must exist", xposedDir.isDirectory)
        val offenders = xposedDir.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .filter { file ->
                val text = file.readText()
                text.contains("org.luckypray.dexkit") ||
                    text.contains("com.flowglass.demo.system.dexkit") ||
                    text.contains("loadLibrary(\"dexkit\")")
            }
            .map { it.relativeTo(xposedDir).path }
            .toList()
        assertTrue(
            "DexKit must run strictly in the Flowglass main app process, never in xposed/: $offenders",
            offenders.isEmpty(),
        )
    }
}

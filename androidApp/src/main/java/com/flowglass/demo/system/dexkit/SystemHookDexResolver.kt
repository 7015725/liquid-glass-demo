package com.flowglass.demo.system.dexkit

import android.content.Context
import com.flowglass.demo.system.SystemHookSettings
import com.flowglass.demo.xposed.HookIntent
import com.flowglass.demo.xposed.SystemHookCandidates
import com.flowglass.demo.xposed.SystemHookFamily
import java.io.File

/**
 * One read-only AOSP structural signature rule used to locate a renamed/drifted system_server
 * observation point when static candidate names report `hooks=0` on a specific ROM.
 *
 * Policy invariant:
 * - Derived solely from public AOSP class/method structure already declared in [SystemHookCandidates].
 * - Strictly limited to read-only (`HookIntent.OBSERVE`) families; intercepting specs are refused.
 * - Executed exclusively inside the Flowglass main app process, never inside `system_server`.
 */
internal data class SystemHookSignatureRule(
    val ruleId: String,
    val family: SystemHookFamily,
    val targetJarPath: String = DEFAULT_SERVICES_JAR,
    val query: DexMethodQuery,
    val description: String,
) {
    companion object {
        const val DEFAULT_SERVICES_JAR = "/system/framework/services.jar"
    }
}

internal data class SystemHookAssistReport(
    val fingerprint: String,
    val missingReadOnlyFamilies: List<SystemHookFamily>,
    val resolutions: List<SystemHookResolutionEntry>,
)

/**
 * Main-app-only anti-ROM-drift resolver for read-only [SystemHookFamily] observation points.
 */
internal object SystemHookDexResolver {

    /** Families that own any INTERCEPT spec are hard-excluded from automated DexKit resolution. */
    private val interceptFamilies: Set<SystemHookFamily> by lazy {
        SystemHookCandidates.allSpecs()
            .filter { it.intent == HookIntent.INTERCEPT }
            .map { it.family }
            .toSet()
    }

    /** Public AOSP structural rules for read-only observation families. */
    val readOnlyRules: List<SystemHookSignatureRule> = listOf(
        SystemHookSignatureRule(
            ruleId = "aosp.foreground.resumed_activity",
            family = SystemHookFamily.FOREGROUND,
            query = DexMethodQuery(
                searchPackages = listOf("com.android.server.wm"),
                classNameContains = "ActivityTaskManagerService",
                methodNameContains = "ResumedActivity",
                paramTypes = listOf("com.android.server.wm.ActivityRecord", null),
                maxResults = 8,
            ),
            description = "AOSP ActivityTaskManagerService 前台恢复观察点",
        ),
        SystemHookSignatureRule(
            ruleId = "aosp.task.recent_removed",
            family = SystemHookFamily.TASK,
            query = DexMethodQuery(
                searchPackages = listOf("com.android.server.wm"),
                classNameContains = "ActivityTaskSupervisor",
                methodNameContains = "RecentTaskRemoved",
                maxResults = 8,
            ),
            description = "AOSP ActivityTaskSupervisor 最近任务移除观察点",
        ),
        SystemHookSignatureRule(
            ruleId = "aosp.keyguard.shown",
            family = SystemHookFamily.KEYGUARD,
            query = DexMethodQuery(
                searchPackages = listOf("com.android.server.wm"),
                classNameContains = "KeyguardController",
                methodNameContains = "KeyguardShown",
                maxResults = 8,
            ),
            description = "AOSP KeyguardController 锁屏状态观察点",
        ),
        SystemHookSignatureRule(
            ruleId = "aosp.media.playback_state",
            family = SystemHookFamily.MEDIA,
            query = DexMethodQuery(
                searchPackages = listOf("com.android.server.media"),
                classNameContains = "MediaSessionService",
                methodNameContains = "PlaybackState",
                maxResults = 8,
            ),
            description = "AOSP MediaSessionService 播放状态观察点",
        ),
        SystemHookSignatureRule(
            ruleId = "aosp.clipboard.set_primary",
            family = SystemHookFamily.CLIPBOARD,
            query = DexMethodQuery(
                searchPackages = listOf("com.android.server.clipboard"),
                classNameContains = "ClipboardService",
                methodNameContains = "PrimaryClip",
                maxResults = 8,
            ),
            description = "AOSP ClipboardService 剪贴板写入观察点",
        ),
        SystemHookSignatureRule(
            ruleId = "aosp.ime.visibility",
            family = SystemHookFamily.IME,
            query = DexMethodQuery(
                searchPackages = listOf("com.android.server.inputmethod"),
                classNameContains = "InputMethodManagerService",
                methodNameContains = "SoftInput",
                maxResults = 8,
            ),
            description = "AOSP InputMethodManagerService 输入法显隐观察点",
        ),
        SystemHookSignatureRule(
            ruleId = "aosp.back_nav.controller",
            family = SystemHookFamily.BACK_NAV,
            query = DexMethodQuery(
                searchPackages = listOf("com.android.server.wm"),
                classNameContains = "BackNavigationController",
                methodNameContains = "BackNavigation",
                maxResults = 8,
            ),
            description = "AOSP BackNavigationController 返回导航观察点",
        ),
    )

    /** Guard ensuring DexKit resolution never expands or touches any INTERCEPT family. */
    fun isAllowedFamily(family: SystemHookFamily): Boolean =
        family.systemServer && family !in interceptFamilies

    /**
     * Identifies read-only system_server families whose every declared static candidate currently
     * reports 0 installed hooks.
     */
    fun findZeroHookReadOnlyFamilies(candidateCounts: Map<String, Int>): List<SystemHookFamily> {
        if (candidateCounts.isEmpty()) return emptyList()
        val byFamily = SystemHookCandidates.allSpecs()
            .filter { it.intent == HookIntent.OBSERVE && isAllowedFamily(it.family) }
            .groupBy { it.family }
        return byFamily.entries
            .filter { (_, specs) ->
                val reported = specs.mapNotNull { candidateCounts[it.label] }
                reported.isNotEmpty() && reported.all { it == 0 }
            }
            .map { it.key }
    }

    /**
     * Resolves a single read-only rule, checking [HookResolutionCache] by [fingerprint] first and
     * storing both positive and negative outcomes.
     */
    fun resolveRule(
        rule: SystemHookSignatureRule,
        cache: HookResolutionCache,
        fingerprint: String = HookResolutionCache.defaultFingerprint(),
        jarPathOverride: String? = null,
        forceRefresh: Boolean = false,
    ): SystemHookResolutionEntry {
        require(isAllowedFamily(rule.family)) {
            "DexKit system resolver refuses non-read-only or non-system_server family: ${rule.family.name}"
        }
        if (!forceRefresh) {
            cache.getSystemEntry(rule.ruleId, fingerprint)?.let { return it }
        }
        val path = jarPathOverride ?: rule.targetJarPath
        val result = DexKitScanner.findMethods(path, rule.query)
        val entry = when (result) {
            is DexScanResult.Ok -> SystemHookResolutionEntry(
                familyName = rule.family.name,
                ruleId = rule.ruleId,
                fingerprint = fingerprint,
                found = result.candidates.isNotEmpty(),
                candidates = result.candidates,
                note = if (result.candidates.isNotEmpty()) {
                    "命中 ${result.candidates.size} 个只读候选方法"
                } else {
                    "未命中匹配方法（已记录负缓存，避免重复扫描）"
                },
            )
            is DexScanResult.Unavailable -> SystemHookResolutionEntry(
                familyName = rule.family.name,
                ruleId = rule.ruleId,
                fingerprint = fingerprint,
                found = false,
                note = result.reason,
            )
            is DexScanResult.Failed -> SystemHookResolutionEntry(
                familyName = rule.family.name,
                ruleId = rule.ruleId,
                fingerprint = fingerprint,
                found = false,
                note = result.reason,
            )
        }
        // Only cache definitive scan outcomes (Ok) or unreadable-file failures; don't poison cache
        // if native engine was temporarily unavailable.
        if (result !is DexScanResult.Unavailable) {
            cache.putSystemEntry(entry)
        }
        return entry
    }

    /**
     * Resolves all `hooks=0` read-only families reported by the active system hook.
     */
    fun resolveMissingForContext(
        context: Context,
        forceRefresh: Boolean = false,
        jarPathOverride: String? = null,
    ): SystemHookAssistReport {
        val fingerprint = HookResolutionCache.defaultFingerprint()
        val counts = runCatching { SystemHookSettings.candidateCounts(context) }.getOrDefault(emptyMap())
        val missing = findZeroHookReadOnlyFamilies(counts)
        val cache = HookResolutionCache.forContext(context)
        val rulesByFamily = readOnlyRules.associateBy { it.family }
        val entries = missing.mapNotNull { family ->
            val rule = rulesByFamily[family] ?: return@mapNotNull null
            resolveRule(
                rule = rule,
                cache = cache,
                fingerprint = fingerprint,
                jarPathOverride = jarPathOverride,
                forceRefresh = forceRefresh,
            )
        }
        return SystemHookAssistReport(
            fingerprint = fingerprint,
            missingReadOnlyFamilies = missing,
            resolutions = entries,
        )
    }

    /** Quick non-scanning status snapshot for `DeviceCapabilityProbe`. */
    fun probeSummary(context: Context): ProbeSnapshot {
        val fingerprint = HookResolutionCache.defaultFingerprint()
        val cache = HookResolutionCache.forContext(context)
        val stats = cache.statsForFingerprint(fingerprint)
        val counts = runCatching { SystemHookSettings.candidateCounts(context) }.getOrDefault(emptyMap())
        val missing = findZeroHookReadOnlyFamilies(counts)
        val servicesJarReadable = runCatching {
            val f = File(SystemHookSignatureRule.DEFAULT_SERVICES_JAR)
            f.isFile && f.canRead()
        }.getOrDefault(false)
        return ProbeSnapshot(
            nativeAvailable = DexKitScanner.isNativeAvailable(),
            servicesJarReadable = servicesJarReadable,
            missingReadOnlyFamilies = missing.map { it.label },
            cacheStats = stats,
        )
    }

    data class ProbeSnapshot(
        val nativeAvailable: Boolean,
        val servicesJarReadable: Boolean,
        val missingReadOnlyFamilies: List<String>,
        val cacheStats: HookResolutionCache.CacheStats,
    )
}

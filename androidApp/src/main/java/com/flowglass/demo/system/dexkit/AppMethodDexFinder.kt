package com.flowglass.demo.system.dexkit

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import com.flowglass.engine.methodhook.MethodHookSpec

/** Outcome of searching a target app's APK with DexKit inside the Flowglass main process. */
sealed interface AppMethodFindResult {
    data class Found(
        val packageName: String,
        val versionCode: Long,
        val candidates: List<ResolvedMethodDescriptor>,
        val fromCache: Boolean,
    ) : AppMethodFindResult

    data class NotFound(
        val packageName: String,
        val versionCode: Long,
        val reason: String,
        val fromCache: Boolean,
    ) : AppMethodFindResult

    data class Failed(val reason: String) : AppMethodFindResult
}

/**
 * Outcome of reconciling a `trigger.app_method_call` [MethodHookSpec] after the target app updates.
 * Follows `MethodHookResolver`'s fail-closed contract: only a unique (size == 1) match updates the
 * coordinates; 0 or 2+ matches refuse to guess.
 */
sealed interface MethodHookReconcileResult {
    data class Updated(
        val spec: MethodHookSpec,
        val resolved: ResolvedMethodDescriptor,
        val fromCache: Boolean,
    ) : MethodHookReconcileResult

    data class Ambiguous(
        val candidates: List<ResolvedMethodDescriptor>,
        val reason: String,
    ) : MethodHookReconcileResult

    data class NotFound(val reason: String) : MethodHookReconcileResult
}

/**
 * Main-app-only DexKit helper for `trigger.app_method_call`.
 *
 * Reads the target app's installed APK (`ApplicationInfo.sourceDir` + splits) directly inside the
 * Flowglass process without requiring Root and without loading `libdexkit.so` into the target app.
 */
object AppMethodDexFinder {

    /** Searches an installed target package's APK using [query] with version-keyed caching. */
    fun findForInstalledPackage(
        context: Context,
        packageName: String,
        query: DexMethodQuery,
        forceRefresh: Boolean = false,
    ): AppMethodFindResult {
        val pkg = packageName.trim()
        if (pkg.isEmpty()) return AppMethodFindResult.Failed("目标包名为空")
        val pm = context.packageManager
        val info = getPackageInfoCompat(pm, pkg)
            ?: return AppMethodFindResult.Failed("未找到已安装应用：$pkg")
        val appInfo = info.applicationInfo
            ?: return AppMethodFindResult.Failed("无法读取目标应用 APK 路径：$pkg")
        val apkPaths = buildList {
            appInfo.sourceDir?.takeIf { it.isNotBlank() }?.let { add(it) }
            appInfo.splitSourceDirs?.filter { it.isNotBlank() }?.let { addAll(it) }
        }
        if (apkPaths.isEmpty()) {
            return AppMethodFindResult.Failed("目标应用未提供可读 APK 路径：$pkg")
        }
        val versionCode = longVersionCodeCompat(info)
        return findInApkPaths(
            packageName = pkg,
            versionCode = versionCode,
            apkPaths = apkPaths,
            query = query,
            cache = HookResolutionCache.forContext(context),
            forceRefresh = forceRefresh,
        )
    }

    /** Pure-testable entry accepting explicit `(packageName, versionCode, apkPaths, cache)`. */
    fun findInApkPaths(
        packageName: String,
        versionCode: Long,
        apkPaths: List<String>,
        query: DexMethodQuery,
        cache: HookResolutionCache,
        forceRefresh: Boolean = false,
    ): AppMethodFindResult {
        if (packageName.isBlank()) return AppMethodFindResult.Failed("目标包名为空")
        if (apkPaths.isEmpty()) return AppMethodFindResult.Failed("目标 APK 路径列表为空")
        if (query.isEmpty()) return AppMethodFindResult.Failed("请至少输入一个检索特征（字符串、类名、方法名或参数）")

        val queryHash = query.queryHash()
        if (!forceRefresh) {
            cache.getAppEntry(packageName, versionCode, queryHash)?.let { cached ->
                return if (cached.found && cached.candidates.isNotEmpty()) {
                    AppMethodFindResult.Found(
                        packageName = packageName,
                        versionCode = versionCode,
                        candidates = cached.candidates,
                        fromCache = true,
                    )
                } else {
                    AppMethodFindResult.NotFound(
                        packageName = packageName,
                        versionCode = versionCode,
                        reason = cached.note.ifBlank { "未命中匹配方法（缓存）" },
                        fromCache = true,
                    )
                }
            }
        }

        val aggregated = LinkedHashMap<String, ResolvedMethodDescriptor>()
        var lastError: String? = null
        var anyOk = false

        for (path in apkPaths) {
            when (val res = DexKitScanner.findMethods(path, query)) {
                is DexScanResult.Ok -> {
                    anyOk = true
                    for (candidate in res.candidates) {
                        val key = "${candidate.className}#${candidate.methodName}(${candidate.paramTypes.joinToString(",")})"
                        aggregated.putIfAbsent(key, candidate)
                        if (aggregated.size >= query.maxResults) break
                    }
                    if (aggregated.size >= query.maxResults) break
                }
                is DexScanResult.Unavailable -> {
                    return AppMethodFindResult.Failed(res.reason)
                }
                is DexScanResult.Failed -> {
                    lastError = res.reason
                }
            }
        }

        if (!anyOk) {
            return AppMethodFindResult.Failed(lastError ?: "无法扫描目标 APK")
        }

        val candidates = aggregated.values.toList()
        cache.putAppEntry(
            AppMethodResolutionEntry(
                packageName = packageName,
                versionCode = versionCode,
                queryHash = queryHash,
                found = candidates.isNotEmpty(),
                candidates = candidates,
                note = if (candidates.isEmpty()) "未命中匹配方法" else "命中 ${candidates.size} 个候选",
            ),
        )

        return if (candidates.isNotEmpty()) {
            AppMethodFindResult.Found(
                packageName = packageName,
                versionCode = versionCode,
                candidates = candidates,
                fromCache = false,
            )
        } else {
            AppMethodFindResult.NotFound(
                packageName = packageName,
                versionCode = versionCode,
                reason = "未在 $packageName (v$versionCode) 中找到符合特征的方法",
                fromCache = false,
            )
        }
    }

    /**
     * Reconciles a [MethodHookSpec] when the target app upgrades to [versionCode].
     * Only converges when DexKit returns a unique candidate (size == 1); otherwise fails closed.
     */
    fun reconcileHookSpec(
        spec: MethodHookSpec,
        versionCode: Long,
        apkPaths: List<String>,
        query: DexMethodQuery,
        cache: HookResolutionCache,
        forceRefresh: Boolean = false,
    ): MethodHookReconcileResult {
        return when (val found = findInApkPaths(spec.packageName, versionCode, apkPaths, query, cache, forceRefresh)) {
            is AppMethodFindResult.Found -> {
                if (found.candidates.size == 1) {
                    val only = found.candidates.single()
                    val updated = spec.copy(
                        className = only.className,
                        methodName = only.methodName,
                        paramTypes = only.paramTypes,
                    )
                    MethodHookReconcileResult.Updated(
                        spec = updated,
                        resolved = only,
                        fromCache = found.fromCache,
                    )
                } else {
                    MethodHookReconcileResult.Ambiguous(
                        candidates = found.candidates,
                        reason = "特征命中 ${found.candidates.size} 个候选方法，拒绝自动覆盖，请收紧检索条件",
                    )
                }
            }
            is AppMethodFindResult.NotFound -> MethodHookReconcileResult.NotFound(found.reason)
            is AppMethodFindResult.Failed -> MethodHookReconcileResult.NotFound(found.reason)
        }
    }

    @Suppress("DEPRECATION")
    private fun getPackageInfoCompat(pm: PackageManager, packageName: String): PackageInfo? =
        runCatching {
            if (Build.VERSION.SDK_INT >= 33) {
                pm.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0L))
            } else {
                pm.getPackageInfo(packageName, 0)
            }
        }.getOrNull()

    @Suppress("DEPRECATION")
    private fun longVersionCodeCompat(info: PackageInfo): Long =
        if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()
}

package com.flowglass.demo.system.dexkit

import java.io.File
import org.luckypray.dexkit.DexKitBridge
import org.luckypray.dexkit.query.FindMethod
import org.luckypray.dexkit.query.enums.StringMatchType
import org.luckypray.dexkit.result.MethodData

/**
 * Pure-data bytecode query executed by [DexKitScanner] strictly inside the Flowglass main app
 * process. Never sent to or executed inside `system_server`, `SystemUI`, or target app processes.
 */
data class DexMethodQuery(
    val searchPackages: List<String> = emptyList(),
    val classNameContains: String = "",
    val methodNameContains: String = "",
    val exactMethodName: String = "",
    val returnType: String = "",
    val paramTypes: List<String?> = emptyList(),
    val paramCount: Int? = null,
    val usingStrings: List<String> = emptyList(),
    val includeConstructors: Boolean = false,
    val maxResults: Int = DEFAULT_MAX_RESULTS,
) {
    fun isEmpty(): Boolean =
        searchPackages.isEmpty() &&
            classNameContains.isBlank() &&
            methodNameContains.isBlank() &&
            exactMethodName.isBlank() &&
            returnType.isBlank() &&
            paramTypes.isEmpty() &&
            paramCount == null &&
            usingStrings.none { it.isNotBlank() }

    fun queryHash(): String = HookResolutionCache.stableHash(
        listOf(
            "pkg=${searchPackages.sorted().joinToString(",")}",
            "cls=${classNameContains.trim()}",
            "mcontains=${methodNameContains.trim()}",
            "mexact=${exactMethodName.trim()}",
            "ret=${returnType.trim()}",
            "ptypes=${paramTypes.joinToString(",") { it ?: "*" }}",
            "pcount=${paramCount?.toString().orEmpty()}",
            "strs=${usingStrings.map { it.trim() }.filter { it.isNotEmpty() }.sorted().joinToString("|")}",
            "ctor=$includeConstructors",
            "max=$maxResults",
        ),
    )

    companion object {
        const val DEFAULT_MAX_RESULTS = 32
    }
}

sealed interface DexScanResult {
    data class Ok(val candidates: List<ResolvedMethodDescriptor>) : DexScanResult
    data class Unavailable(val reason: String) : DexScanResult
    data class Failed(val reason: String) : DexScanResult
}

/** Injectable scanning backend so pure-JVM tests can exercise caching and reconciliation. */
interface DexScanBackend {
    fun isAvailable(): Boolean
    fun findMethods(apkPath: String, query: DexMethodQuery): DexScanResult
}

/**
 * Main-app-only wrapper around `org.luckypray:dexkit` (`libdexkit.so`).
 *
 * Guarantees:
 * - Lazy `System.loadLibrary("dexkit")` with graceful [DexScanResult.Unavailable] fallback on hosts
 *   without the native binary (e.g., JVM unit tests or unsupported ABIs).
 * - Always closes [DexKitBridge] via `use {}` right after each query so native memory is released.
 * - Bounds worker threads (`threadNum = 2`) to avoid starving UI/automation execution.
 */
object DexKitScanner {
    @Volatile
    private var nativeLoaded: Boolean? = null

    @Volatile
    internal var backend: DexScanBackend = NativeDexKitBackend

    fun isNativeAvailable(): Boolean = backend.isAvailable()

    fun findMethods(apkPath: String, query: DexMethodQuery): DexScanResult {
        if (apkPath.isBlank()) return DexScanResult.Failed("目标 DEX/APK 路径为空")
        if (query.isEmpty()) return DexScanResult.Failed("至少需要提供一个检索条件（包名、类名、方法名、参数或常量字符串）")
        if (!backend.isAvailable()) {
            return DexScanResult.Unavailable("当前运行环境未加载 libdexkit.so")
        }
        return backend.findMethods(apkPath, query)
    }

    internal fun resetBackendForTest() {
        backend = NativeDexKitBackend
    }

    private fun ensureNativeLoaded(): Boolean {
        nativeLoaded?.let { return it }
        synchronized(this) {
            nativeLoaded?.let { return it }
            val loaded = try {
                System.loadLibrary("dexkit")
                true
            } catch (_: UnsatisfiedLinkError) {
                false
            } catch (_: SecurityException) {
                false
            }
            nativeLoaded = loaded
            return loaded
        }
    }

    private object NativeDexKitBackend : DexScanBackend {
        override fun isAvailable(): Boolean = ensureNativeLoaded()

        override fun findMethods(apkPath: String, query: DexMethodQuery): DexScanResult {
            val target = File(apkPath)
            if (!target.isFile || !target.canRead()) {
                return DexScanResult.Failed("无法读取目标字节码文件：$apkPath")
            }
            return try {
                DexKitBridge.create(target.absolutePath).use { bridge ->
                    bridge.setThreadNum(2)
                    val finder = buildFinder(query)
                    val matched = bridge.findMethod(finder)
                    val limit = query.maxResults.coerceIn(1, 200)
                    val candidates = matched
                        .asSequence()
                        .filter { data ->
                            query.includeConstructors || (data.isMethod && !data.isConstructor && !data.isStaticInitializer)
                        }
                        .map { it.toResolvedDescriptor() }
                        .distinctBy { "${it.className}#${it.methodName}(${it.paramTypes.joinToString(",")})" }
                        .take(limit)
                        .toList()
                    DexScanResult.Ok(candidates)
                }
            } catch (t: Throwable) {
                DexScanResult.Failed("DexKit 扫描失败：${t.message ?: t::class.java.simpleName}")
            }
        }

        private fun buildFinder(query: DexMethodQuery): FindMethod = FindMethod.create().apply {
            val packages = query.searchPackages.map { it.trim() }.filter { it.isNotEmpty() }
            if (packages.isNotEmpty()) {
                searchPackages(packages)
            }
            matcher {
                val cls = query.classNameContains.trim()
                if (cls.isNotEmpty()) {
                    declaredClass(cls, StringMatchType.Contains, ignoreCase = false)
                }
                val exact = query.exactMethodName.trim()
                val contains = query.methodNameContains.trim()
                if (exact.isNotEmpty()) {
                    name(exact, StringMatchType.Equals, ignoreCase = false)
                } else if (contains.isNotEmpty()) {
                    name(contains, StringMatchType.Contains, ignoreCase = false)
                }
                val ret = query.returnType.trim()
                if (ret.isNotEmpty()) {
                    returnType(ret)
                }
                if (query.paramTypes.isNotEmpty()) {
                    paramTypes(query.paramTypes)
                } else if (query.paramCount != null) {
                    paramCount(query.paramCount)
                }
                val strings = query.usingStrings.map { it.trim() }.filter { it.isNotEmpty() }
                if (strings.isNotEmpty()) {
                    usingStrings(strings)
                }
            }
        }

        private fun MethodData.toResolvedDescriptor(): ResolvedMethodDescriptor =
            ResolvedMethodDescriptor(
                className = className,
                methodName = methodName,
                paramTypes = paramTypeNames.toList(),
                returnType = returnTypeName,
                descriptor = descriptor,
            )
    }
}

package com.flowglass.demo.xposed

/**
 * 系统侧钩子的安装计划：装哪些方法、按什么顺序、计数怎么记。
 *
 * 事件提取与运行时仍留在 [SystemHook]，观察器与按键回调由构造参数注入；因此这里只依赖
 * [HookBridge] 和注册表，可以用假桥做纯 JVM 测试。安装顺序与重构前完全一致：先全部 family，
 * 最后系统上下文——首次 LOADED 心跳必须看到完整计数。
 */
internal class SystemHookInstaller(
    private val bridge: () -> HookBridge,
    private val log: (String) -> Unit,
    private val installed: (SystemHookFamily, Int) -> Unit,
    private val contextReady: (String) -> Unit,
    private val observeHook: (HookSpec) -> ObserveCallback,
    private val interceptHook: (HookSpec) -> InterceptCallback,
    /** Read-only per-candidate install count, including zero. Never carries argument values. */
    private val candidateResult: (label: String, count: Int) -> Unit = { _, _ -> },
) {
    private val counts = mutableMapOf<SystemHookFamily, Int>()

    fun installAll(classLoader: ClassLoader) {
        hookCandidates(classLoader, SystemHookCandidates.resumed, SystemHookFamily.FOREGROUND)
        hookCandidates(classLoader, SystemHookCandidates.tasks, SystemHookFamily.TASK)
        hookCandidates(classLoader, SystemHookCandidates.audioFocus, SystemHookFamily.AUDIO)
        hookCandidates(classLoader, SystemHookCandidates.ime, SystemHookFamily.IME)
        hookCandidates(classLoader, SystemHookCandidates.backNav, SystemHookFamily.BACK_NAV)
        hookCandidates(classLoader, SystemHookCandidates.shortcuts, SystemHookFamily.SHORTCUT)
        hookCandidates(classLoader, SystemHookCandidates.gesture, SystemHookFamily.GESTURE)
        hookCandidates(classLoader, SystemHookCandidates.process, null)
        hookCandidates(classLoader, SystemHookCandidates.keyguard, SystemHookFamily.KEYGUARD)
        hookCandidates(classLoader, SystemHookCandidates.media, SystemHookFamily.MEDIA)
        hookCandidates(
            classLoader,
            SystemHookCandidates.foregroundService,
            SystemHookFamily.FOREGROUND_SERVICE,
        )
        hookCandidates(classLoader, SystemHookCandidates.clipboard, SystemHookFamily.CLIPBOARD)
        hookKeys(classLoader)
        hookBootstrap(classLoader)
    }

    /**
     * Installs the first working key observation point and stops. Hooking both PWM and IMS would
     * deliver every key twice, so a second successful install is treated as a bug, not a bonus.
     */
    private fun hookKeys(classLoader: ClassLoader) {
        for (candidate in SystemHookCandidates.keys) {
            val hookCount = try {
                val clazz = bridge().findClass(candidate.className, classLoader)
                // PWM 是按键族的拦截入口；回退的 IMS 只观察，否则桥会为它记一条拒绝日志。
                // 手势族另有 InputFilter.sendInputEvent 链式写点，由同一个 interceptHook 分发。
                if (candidate.intent == HookIntent.INTERCEPT) {
                    bridge().hookAllMethodsIntercept(clazz, candidate.methodName, candidate, interceptHook(candidate))
                } else {
                    bridge().hookAllMethods(clazz, candidate.methodName, candidate, interceptHook(candidate))
                }
            } catch (failure: Throwable) {
                log(
                    "candidate ${candidate.label}: class missing " +
                        "(${failure.javaClass.simpleName}: ${failure.message})",
                )
                0
            }
            log("candidate ${candidate.label}: hooks=$hookCount")
            candidateResult(candidate.label, hookCount)
            if (hookCount > 0) {
                counts.merge(SystemHookFamily.KEYS, hookCount, Int::plus)
                installed(SystemHookFamily.KEYS, hookCount)
                if (candidate.source != HookEventSource.FIRST_ARGUMENT_KEY_EVENT) {
                    // Intercept needs the policy entry: skipping the input-service fallback would
                    // leave the volume change (which happens inside PWM) untouched.
                    log("key intercept unavailable: observing via ${candidate.label}")
                }
                return
            }
        }
        log("key events unavailable: no observation point installed")
    }

    /**
     * Hooks every candidate once and records its own count. A family can contain candidates from
     * several classes; the total is what makes that family available to the app.
     */
    private fun hookCandidates(
        classLoader: ClassLoader,
        candidates: List<HookSpec>,
        family: SystemHookFamily?,
    ) {
        for (candidate in candidates) {
            var classFound = false
            var candidateCount = 0
            try {
                val clazz = bridge().findClass(candidate.className, classLoader)
                classFound = true
                candidateCount = if (candidate.intent == HookIntent.INTERCEPT) {
                    bridge().hookAllMethodsIntercept(
                        clazz,
                        candidate.methodName,
                        candidate,
                        interceptHook(candidate),
                    )
                } else {
                    bridge().hookAllMethods(
                        clazz,
                        candidate.methodName,
                        candidate,
                        observeHook(candidate),
                    )
                }
                if (candidateCount > 0) {
                    val targetFamily = family ?: candidate.family
                    counts.merge(targetFamily, candidateCount, Int::plus)
                    installed(targetFamily, candidateCount)
                    candidate.alsoFamily?.let { extra ->
                        counts.merge(extra, candidateCount, Int::plus)
                        installed(extra, candidateCount)
                    }
                }
                log(
                    "candidate ${candidate.label}: class=found family=${(family ?: candidate.family).name} " +
                        "hooks=$candidateCount"
                )
            } catch (failure: Throwable) {
                log(
                    "candidate ${candidate.label}: class=${if (classFound) "found" else "missing"} " +
                        "family=${(family ?: candidate.family).name} hooks=0 " +
                        "(${failure.javaClass.simpleName}: ${failure.message})"
                )
            }
            candidateResult(candidate.label, candidateCount)
        }
        val active = counts.entries
            .filter { it.value > 0 }
            .joinToString(",") { "${it.key.name}(${it.value})" }
        log("hooks installed=${counts.values.sum()} active=${active.ifEmpty { "none" }}")
    }

    /**
     * 系统上下文就绪点。systemMain 常在本模块加载前就调用过，所以这里除了挂三个回调，
     * 还会立刻尝试一次注册（contextReady 的 initial 调用）。
     */
    private fun hookBootstrap(classLoader: ClassLoader) {
        val activityThread = bridge().findClass("android.app.ActivityThread", classLoader)
        bridge().hookAllMethods(
            activityThread,
            "systemMain",
            observeOnlySpec("bootstrap.systemMain", "android.app.ActivityThread", "systemMain"),
            ObserveCallback { _, _, _ ->
                HookFailureGuard.run("systemMain callback", log) {
                    contextReady("register state receiver (systemMain)")
                }
            },
        )
        // Try immediately as well: some LSPosed versions handleLoadPackage is already running
        // after the system context exists, so systemMain may have been called before our hook.
        contextReady("register state receiver (initial)")
        // Some ROMs install modules too late for systemMain; startBootstrapServices runs after
        // the system context exists and gives us a second, harmless registration attempt.
        runCatching {
            val systemServer = bridge().findClass("com.android.server.SystemServer", classLoader)
            bridge().hookAllMethods(
                systemServer,
                "startBootstrapServices",
                observeOnlySpec(
                    "bootstrap.startBootstrapServices",
                    "com.android.server.SystemServer",
                    "startBootstrapServices",
                ),
                ObserveCallback { _, _, _ ->
                    HookFailureGuard.run("bootstrap callback", log) {
                        contextReady("register state receiver (bootstrap)")
                    }
                },
            )
        }.onFailure { log("bootstrap hook unavailable: ${it.javaClass.simpleName}: ${it.message}") }
        runCatching {
            val ams = bridge().findClass("com.android.server.am.ActivityManagerService", classLoader)
            bridge().hookAllMethods(
                ams,
                "systemReady",
                observeOnlySpec(
                    "bootstrap.systemReady",
                    "com.android.server.am.ActivityManagerService",
                    "systemReady",
                ),
                ObserveCallback { _, _, _ ->
                    HookFailureGuard.run("AMS systemReady callback", log) {
                        contextReady("register state receiver (ams)")
                    }
                },
            )
        }.onFailure { log("AMS systemReady hook unavailable: ${it.javaClass.simpleName}: ${it.message}") }
    }
}

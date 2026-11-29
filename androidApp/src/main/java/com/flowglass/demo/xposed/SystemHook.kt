package com.flowglass.demo.xposed

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Handler
import android.os.Looper
import com.flowglass.demo.system.KeyCodeNames
import com.flowglass.engine.trigger.SystemActionWhitelist
import com.flowglass.engine.trigger.SystemRuleSnapshotCodec
import com.flowglass.engine.trigger.SystemRunReport
import com.flowglass.engine.trigger.SystemRunReportCodec
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * System-server side of the LSPosed integration. It is deliberately read-only: hooks only observe
 * candidate methods and enqueue package/user data; nothing is replaced or mutated. The actual
 * broadcast is sent by [SystemHookDispatcher] on its own HandlerThread, after the callback has
 * returned and outside the WindowManager/ActivityManager locks held by the hooked methods.
 *
 * Every callback and every posted Runnable is routed through [HookFailureGuard]: an unexpected
 * ROM layout or SecurityException is logged and can never escape into system_server.
 */
internal object SystemHook {
    private val enabled = AtomicBoolean(false)
    private val subscribedFamilies = AtomicInteger(SystemHookFamily.defaultMask)
    private val watchedKeys = AtomicReference<Set<String>>(emptySet())
    private val subscribedKeys = AtomicReference<Map<Int, Int>>(emptyMap())
    private val keyLock = Any()
    private var keyTimerAt = Long.MAX_VALUE
    private val keyLongPressMs = AtomicInteger(KeyGestureTracker.LONG_PRESS_MS.toInt())
    private val keyMultiPressMs = AtomicInteger(KeyGestureTracker.MULTI_PRESS_MS.toInt())
    private val keyTracker = KeyGestureTracker(
        uptime = { android.os.SystemClock.uptimeMillis() },
        wallClock = { System.currentTimeMillis() },
        subscriptions = { subscribedKeys.get() },
        emit = ::enqueueKey,
        longPressMs = { keyLongPressMs.get().toLong() },
        multiPressMs = { keyMultiPressMs.get().toLong() },
    )
    private val lastIdentity = AtomicReference<String?>(null)
    private val lastKeyguard = AtomicReference<Boolean?>(null)
    private val lastProcessEvent = ConcurrentHashMap<String, Long>()
    private val lastMediaState = ConcurrentHashMap<String, String>()
    private val lastForegroundServiceState = ConcurrentHashMap<String, String>()
    private val stateGate = ContentGate()
    private val stateLogLimiter = BroadcastRateLimiter(STATE_LOG_MIN_INTERVAL_MS)
    private val loadedLimiter = BroadcastRateLimiter(LOADED_MIN_INTERVAL_MS)
    private val installedCounts = ConcurrentHashMap<SystemHookFamily, Int>()
    private val sequence = AtomicLong(0L)
    @Volatile private var bridge: HookBridge? = null
    @Volatile private var systemContext: Context? = null
    @Volatile private var lastKeyAt: Long = 0L
    @Volatile private var lastKeyLabel: String = ""
    @Volatile private var lastResult: String = ""
    @Volatile private var receiverRegistered = false

    /** android.media.PlaybackState constants, copied to avoid a compile-time system dependency. */
    private const val MEDIA_STATE_STOPPED = 1
    private const val MEDIA_STATE_PAUSED = 2
    private const val MEDIA_STATE_PLAYING = 3
    /** Rule snapshot published by the app; drives the system-side runtime. */
    private val ruleSnapshots = RuleSnapshotStore()
    private val systemRuntime: SystemTriggerRuntime by lazy {
        SystemTriggerRuntime(
            log = ::log,
            store = ruleSnapshots,
            actions = SystemActionExecutor(contextProvider = { systemContext }, log = ::log),
            environment = SystemTriggerEnvironment { systemContext },
            report = ::sendResult,
        )
    }

    /**
     * Hands the execution report to the app. A missing app only loses the log line: the rule has
     * already run, and no retry is attempted because actions are not idempotent.
     */
    private fun sendResult(report: SystemRunReport) {
        lastResult = when (report.status) {
            SystemRunReport.STATUS_SUCCESS -> "已在系统侧执行 ${report.steps} 个动作"
            SystemRunReport.STATUS_APP_ONLY -> "规则含应用侧动作，已交给应用"
            else -> "系统侧执行失败：${report.detail}"
        }
        sendRuntimeStatus()
        val context = systemContext ?: return
        safe("send result") {
            context.sendBroadcast(
                Intent(SystemHookProtocol.ACTION_RESULT)
                    .setClassName(SystemHookProtocol.APP_PACKAGE, SystemHookProtocol.SYSTEM_RECEIVER)
                    .putExtra(SystemHookProtocol.EXTRA_RESULT_JSON, SystemRunReportCodec.encode(report)),
            )
        }
    }
    @Volatile private var heartbeat: Runnable? = null
    private val heartbeatLock = Any()
    private val skipped = ConcurrentHashMap<String, Boolean>()
    private val dispatcher: SystemHookDispatcher by lazy {
        SystemHookDispatcher(
            capacity = EVENT_QUEUE_CAPACITY,
            log = ::log,
            sender = ::sendEvent,
        )
    }

    fun install(hookBridge: HookBridge, classLoader: ClassLoader) {
        safe("install") {
            bridge = hookBridge
            dispatcher.warmUp()
            // Install detection points before any receiver can request a heartbeat, so the first
            // heartbeat always reports the real installed count (including zero).
            hookForegroundCandidates(classLoader)
            hookProcessCandidates(classLoader)
            hookKeyguardCandidates(classLoader)
            hookMediaCandidates(classLoader)
            hookForegroundServiceCandidates(classLoader)
            hookClipboardCandidates(classLoader)
            hookKeyCandidates(classLoader)
            hookSystemContext(classLoader)
            // P0: prove the rule engine can run here before any snapshot work lands.
            SystemRuntimeSelfCheck.run(::log)
        }
    }

    private fun bridge(): HookBridge = bridge ?: error("HookBridge not installed")

    /**
     * 迁移期适配：注册表仍是 HookCandidate，而桥已按 HookSpec 声明。只有 PWM 入口允许拦截。
     * T4 把注册表改成 HookSpec 后这个方法会被删除。
     */
    private fun HookCandidate.asSpec(): HookSpec {
        val intercept = source == HookEventSource.FIRST_ARGUMENT_KEY_EVENT
        return HookSpec(
            label = label,
            className = className,
            methodName = methodName,
            source = source,
            family = family,
            kind = kind,
            intent = if (intercept) HookIntent.INTERCEPT else HookIntent.OBSERVE,
            interceptAllowed = intercept,
        )
    }

    private fun hookSystemContext(classLoader: ClassLoader) {
        val activityThread = bridge().findClass("android.app.ActivityThread", classLoader)
        bridge().hookAllMethods(
            activityThread,
            "systemMain",
            observeOnlySpec("bootstrap.systemMain", "android.app.ActivityThread", "systemMain"),
            ObserveCallback { _, _, _ ->
                safe("systemMain callback") {
                    postToMain("register state receiver (systemMain)", classLoader)
                }
            },
        )
        // Try immediately as well: some LSPosed versions handleLoadPackage is already running
        // after the system context exists, so systemMain may have been called before our hook.
        postToMain("register state receiver (initial)", classLoader)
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
                    safe("bootstrap callback") {
                        postToMain("register state receiver (bootstrap)", classLoader)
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
                    safe("AMS systemReady callback") {
                        postToMain("register state receiver (ams)", classLoader)
                    }
                },
            )
        }.onFailure { log("AMS systemReady hook unavailable: ${it.javaClass.simpleName}: ${it.message}") }
    }

    /** Schedules on the main Looper; both post() and the posted Runnable are protected. */
    private fun postToMain(where: String, classLoader: ClassLoader) {
        HookFailureGuard.post(
            handler = Handler(Looper.getMainLooper()),
            where = where,
            log = ::log,
        ) {
            registerStateReceiver(classLoader)
        }
    }

    private fun registerStateReceiver(classLoader: ClassLoader) {
        if (receiverRegistered) return
        val context = systemContext ?: runCatching {
            val threadClass = bridge().findClass("android.app.ActivityThread", classLoader)
            val thread = bridge().callStaticMethod(threadClass, "currentActivityThread")
            bridge().callMethod(thread, "getSystemContext") as? Context
        }.getOrNull() ?: return
        systemContext = context
        val filter = IntentFilter().apply {
            addAction(SystemHookProtocol.ACTION_STATE)
            addAction(SystemHookProtocol.ACTION_CONFIG)
            addAction(SystemHookProtocol.ACTION_RULES_UPDATED)
        }
        if (Build.VERSION.SDK_INT >= 33) {
            context.registerReceiver(
                stateReceiver,
                filter,
                SystemHookProtocol.PERMISSION,
                null,
                Context.RECEIVER_EXPORTED,
            )
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            context.registerReceiver(stateReceiver, filter, SystemHookProtocol.PERMISSION, null)
        }
        receiverRegistered = true
        log("state receiver registered")
        // Announce availability regardless of the switch. If the app started first, its earlier
        // state broadcast was lost; this announcement makes it reply with the persisted switch.
        sendLoaded(context)
        if (enabled.get()) startHeartbeat(context)
    }

    private fun hookForegroundCandidates(classLoader: ClassLoader) {
        hookCandidates(
            classLoader = classLoader,
            candidates = SystemHookCandidates.resumed,
            hookFactory = ::foregroundHook,
            family = SystemHookFamily.FOREGROUND,
        )
    }

    private fun hookProcessCandidates(classLoader: ClassLoader) {
        hookCandidates(
            classLoader = classLoader,
            candidates = SystemHookCandidates.process,
            hookFactory = ::processHook,
            family = null,
        )
    }

    private fun hookKeyguardCandidates(classLoader: ClassLoader) {
        hookCandidates(
            classLoader = classLoader,
            candidates = SystemHookCandidates.keyguard,
            hookFactory = ::keyguardHook,
            family = SystemHookFamily.KEYGUARD,
        )
    }

    private fun hookMediaCandidates(classLoader: ClassLoader) {
        hookCandidates(
            classLoader = classLoader,
            candidates = SystemHookCandidates.media,
            hookFactory = ::mediaHook,
            family = SystemHookFamily.MEDIA,
        )
    }

    private fun hookForegroundServiceCandidates(classLoader: ClassLoader) {
        hookCandidates(
            classLoader = classLoader,
            candidates = SystemHookCandidates.foregroundService,
            hookFactory = ::foregroundServiceHook,
            family = SystemHookFamily.FOREGROUND_SERVICE,
        )
    }

    private fun hookClipboardCandidates(classLoader: ClassLoader) {
        hookCandidates(
            classLoader = classLoader,
            candidates = SystemHookCandidates.clipboard,
            hookFactory = ::clipboardHook,
            family = SystemHookFamily.CLIPBOARD,
        )
    }

    private fun clipboardHook(candidate: HookCandidate): ObserveCallback =
        ObserveCallback { _, args, _ ->
            safe("clipboard event ${candidate.label}") {
                if (!canEmit(SystemHookFamily.CLIPBOARD)) return@safe
                val payload = ClipboardHookPayloadReader.read(args) ?: return@safe
                android.util.Log.i(
                    "FlowGlass/SystemHook",
                    "clipboard event package=${payload.packageName} len=${payload.text.length}",
                )
                dispatcher.enqueue(
                    HookEvent(
                        family = SystemHookFamily.CLIPBOARD,
                        kind = SystemHookProtocol.EVENT_CLIPBOARD_CHANGED,
                        packageName = payload.packageName.ifBlank { null },
                        userId = payload.userId,
                        text = payload.text,
                        mimeType = payload.mimeType,
                        label = payload.label,
                    ),
                )
            }
        }

    /**
     * Installs the first working key observation point and stops. Hooking both PWM and IMS would
     * deliver every key twice, so a second successful install is treated as a bug, not a bonus.
     */
    private fun hookKeyCandidates(classLoader: ClassLoader) {
        for (candidate in SystemHookCandidates.keys) {
            val hook = keyHook(candidate)
            val spec = candidate.asSpec()
            val installed = try {
                val clazz = bridge().findClass(candidate.className, classLoader)
                // PWM 是唯一允许拦截的入口；回退的 IMS 只观察，否则桥会为它记一条拒绝日志。
                if (spec.intent == HookIntent.INTERCEPT) {
                    bridge().hookAllMethodsIntercept(clazz, candidate.methodName, spec, hook)
                } else {
                    bridge().hookAllMethods(clazz, candidate.methodName, spec, hook)
                }
            } catch (failure: Throwable) {
                log(
                    "candidate ${candidate.label}: class missing " +
                        "(${failure.javaClass.simpleName}: ${failure.message})",
                )
                0
            }
            log("candidate ${candidate.label}: hooks=$installed")
            if (installed > 0) {
                installedCounts.merge(SystemHookFamily.KEYS, installed, Int::plus)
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

    private fun keyHook(candidate: HookCandidate): InterceptCallback = object : InterceptCallback {
        override fun after(thisObject: Any?, args: Array<Any?>, result: Any?) {
            safe("key event ${candidate.label}") { observeKey(candidate, args) }
        }

        /**
         * Swallows the key before the policy runs, but only on the power-window entry: skipping
         * the input-service fallback would not stop the volume change, which happens inside PWM.
         * Any failure continues, so a broken rule can never eat input.
         */
        override fun before(thisObject: Any?, args: Array<Any?>): BeforeHookDecision {
            if (candidate.source != HookEventSource.FIRST_ARGUMENT_KEY_EVENT) {
                return BeforeHookDecision.CONTINUE
            }
            if (!canEmit(SystemHookFamily.KEYS)) return BeforeHookDecision.CONTINUE
            val event = args.getOrNull(0) ?: return BeforeHookDecision.CONTINUE
            return try {
                val code = (bridge().callMethod(event, "getKeyCode") as? Number)?.toInt()
                    ?: return BeforeHookDecision.CONTINUE
                val action = (bridge().callMethod(event, "getAction") as? Number)?.toInt()
                    ?: return BeforeHookDecision.CONTINUE
                if (KeyInterceptPolicy.shouldSwallow(code, action, subscribedKeys.get()[code])) {
                    BeforeHookDecision.swallow(0)
                } else {
                    BeforeHookDecision.CONTINUE
                }
            } catch (failure: Throwable) {
                log("key intercept failed: ${failure.javaClass.simpleName}: ${failure.message}")
                BeforeHookDecision.CONTINUE
            }
        }
    }

    private fun observeKey(candidate: HookCandidate, args: Array<Any?>) {
        if (!canEmit(SystemHookFamily.KEYS)) return
        val index = when (candidate.source) {
            HookEventSource.FIRST_ARGUMENT_KEY_EVENT -> 0
            HookEventSource.SECOND_ARGUMENT_KEY_EVENT -> 1
            else -> return
        }
        val event = args.getOrNull(index) ?: return
        val code = (bridge().callMethod(event, "getKeyCode") as? Number)?.toInt() ?: return
        if (code !in 1..KeySubscriptionSpec.MAX_CODE) return
        if (subscribedKeys.get()[code] == null) return
        val action = (bridge().callMethod(event, "getAction") as? Number)?.toInt() ?: return
        val repeat = (bridge().callMethod(event, "getRepeatCount") as? Number)?.toInt() ?: 0
        synchronized(keyLock) {
            keyTracker.onKey(code, action, repeat)
            scheduleKeyTimerLocked()
        }
    }

    /** Must be called with [keyLock] held. */
    private fun scheduleKeyTimerLocked() {
        val deadline = keyTracker.nextDeadline() ?: return
        if (deadline >= keyTimerAt) return
        keyTimerAt = deadline
        val delay = (deadline - android.os.SystemClock.uptimeMillis()).coerceAtLeast(0L)
        dispatcher.postDelayed(delay) {
            synchronized(keyLock) {
                keyTimerAt = Long.MAX_VALUE
                keyTracker.onDeadline()
                scheduleKeyTimerLocked()
            }
        }
    }

    private fun enqueueKey(gesture: KeyGestureTracker.KeyGesture) {
        if (!canEmit(SystemHookFamily.KEYS)) return
        lastKeyAt = System.currentTimeMillis()
        lastKeyLabel = buildString {
            append(KeyCodeNames.label(gesture.keyCode))
            if (gesture.secondKeyCode != null) append("+").append(KeyCodeNames.label(gesture.secondKeyCode))
            when (gesture.kind) {
                KeyGestureTracker.Kind.DOUBLE -> append(" 双击")
                KeyGestureTracker.Kind.TRIPLE -> append(" 三击")
                KeyGestureTracker.Kind.LONG -> append(" 长按")
                KeyGestureTracker.Kind.COMBINE -> append(" 组合")
                else -> Unit
            }
        }
        log(
            "key ${lastKeyLabel} snapshot=v${ruleSnapshots.version} rules=${ruleSnapshots.currentRules.size} " +
                "system=${ruleSnapshots.entryById.count { it.value.executionSide == SystemActionWhitelist.EXECUTION_SYSTEM }}",
        )
        // System-side execution first: it must not depend on the app process being alive. The
        // broadcast below still goes out so the app can log / run app-only rules.
        if (ruleSnapshots.currentRules.isNotEmpty()) {
            runCatching { systemRuntime.onKey(gesture) }
                .onFailure { log("system runtime enqueue failed: ${it.javaClass.simpleName}") }
        }
        val kind = when (gesture.kind) {
            KeyGestureTracker.Kind.PLAIN -> SystemHookProtocol.EVENT_KEY_DOWN
            KeyGestureTracker.Kind.COMBINE -> SystemHookProtocol.EVENT_KEY_COMBINE
            else -> SystemHookProtocol.EVENT_KEY_GESTURE
        }
        dispatcher.enqueue(
            HookEvent(
                family = SystemHookFamily.KEYS,
                kind = kind,
                atEpochMs = gesture.atEpochMs,
                keyCode = gesture.keyCode,
                keyCode2 = gesture.secondKeyCode,
                gesture = when (gesture.kind) {
                    KeyGestureTracker.Kind.SINGLE -> "press"
                    KeyGestureTracker.Kind.DOUBLE -> "double"
                    KeyGestureTracker.Kind.TRIPLE -> "triple"
                    KeyGestureTracker.Kind.LONG -> "long"
                    else -> null
                },
                pressTimes = gesture.pressTimes,
            ),
        )
    }

    /**
     * Hooks every candidate once and records its own count. A family can contain candidates from
     * several classes; the total is what makes that family available to the app.
     */
    private fun hookCandidates(
        classLoader: ClassLoader,
        candidates: List<HookCandidate>,
        hookFactory: (HookCandidate) -> ObserveCallback,
        family: SystemHookFamily?,
    ) {
        for (candidate in candidates) {
            var classFound = false
            try {
                val clazz = bridge().findClass(candidate.className, classLoader)
                classFound = true
                val count = bridge().hookAllMethods(
                    clazz,
                    candidate.methodName,
                    candidate.asSpec(),
                    hookFactory(candidate),
                )
                if (count > 0) {
                    val targetFamily = family ?: candidate.family
                    installedCounts.merge(targetFamily, count, Int::plus)
                }
                log(
                    "candidate ${candidate.label}: class=found family=${(family ?: candidate.family).name} " +
                        "hooks=$count"
                )
            } catch (failure: Throwable) {
                log(
                    "candidate ${candidate.label}: class=${if (classFound) "found" else "missing"} " +
                        "family=${(family ?: candidate.family).name} hooks=0 " +
                        "(${failure.javaClass.simpleName}: ${failure.message})"
                )
            }
        }
        val active = installedCounts.entries
            .filter { it.value > 0 }
            .joinToString(",") { "${it.key.name}(${it.value})" }
        log("hooks installed=${installedHooks()} active=${active.ifEmpty { "none" }}")
    }

    private fun foregroundHook(candidate: HookCandidate): ObserveCallback =
        ObserveCallback { thisObject, args, result ->
            safe("foreground event ${candidate.label}") {
                observeForeground(candidate, thisObject, args, result)
            }
        }

    private fun processHook(candidate: HookCandidate): ObserveCallback =
        ObserveCallback { thisObject, args, result ->
            safe("process event ${candidate.label}") {
                observeProcess(candidate, thisObject, args, result)
            }
        }

    private fun keyguardHook(candidate: HookCandidate): ObserveCallback =
        ObserveCallback { thisObject, args, result ->
            safe("keyguard event ${candidate.label}") {
                observeKeyguard(candidate, thisObject, args, result)
            }
        }

    private fun mediaHook(candidate: HookCandidate): ObserveCallback =
        ObserveCallback { thisObject, args, result ->
            safe("media event ${candidate.label}") {
                observeMedia(candidate, thisObject, args, result)
            }
        }

    private fun foregroundServiceHook(candidate: HookCandidate): ObserveCallback =
        ObserveCallback { thisObject, args, result ->
            safe("foreground-service event ${candidate.label}") {
                observeForegroundService(candidate, thisObject, args, result)
            }
        }

    /**
     * Runs on the hooked system-server thread while WMS/AMS locks may be held. It must not send a
     * broadcast or call into ActivityManager here; only copy plain data into the bounded queue.
     */
    private fun observeForeground(
        candidate: HookCandidate,
        thisObject: Any?,
        arguments: Array<Any?>,
        result: Any?,
    ) {
        if (!canEmit(SystemHookFamily.FOREGROUND)) return
        val record = when (candidate.source) {
            HookEventSource.FIRST_ARGUMENT_ACTIVITY -> arguments.getOrNull(0)
            HookEventSource.THIS_ACTIVITY_STATE -> {
                if (!isResumedState(arguments.getOrNull(0))) return
                thisObject
            }
            else -> return
        } ?: run {
            logSkip(candidate, "activity record is null")
            return
        }
        val identity = readActivityIdentity(record) ?: run {
            logSkip(candidate, "packageName/mUserId unavailable")
            return
        }
        if (lastIdentity.get() == identity.key) return
        lastIdentity.set(identity.key)
        emit(SystemHookFamily.FOREGROUND, SystemHookProtocol.EVENT_FOREGROUND, identity)
    }

    private fun observeProcess(
        candidate: HookCandidate,
        thisObject: Any?,
        arguments: Array<Any?>,
        result: Any?,
    ) {
        if (!canEmit(candidate.family)) return
        val identity = when (candidate.source) {
            HookEventSource.SECOND_ARGUMENT_APPLICATION -> {
                // startProcessLocked returns null when the process was not actually started.
                if (result == null) {
                    logSkip(candidate, "startProcessLocked returned null")
                    return
                }
                readApplicationIdentity(arguments.getOrNull(1))
            }
            HookEventSource.FIRST_ARGUMENT_PROCESS -> readProcessIdentity(arguments.getOrNull(0))
            HookEventSource.SECOND_ARGUMENT_PROCESS -> readProcessIdentity(arguments.getOrNull(1))
            HookEventSource.PROCESS_START_ARGUMENTS ->
                readProcessStartIdentity(arguments, result)
            HookEventSource.CLEANUP_PROCESS_RECORD -> {
                // A restarting app is not an exit; it immediately gets a new process.
                if (arguments.getOrNull(2) == true) return
                readProcessIdentity(arguments.getOrNull(0))
            }
            HookEventSource.PROCESS_DIED_RECORD -> {
                // handleAppDiedLocked(ProcessRecord, restarting, allowRestart): a crash/restart
                // is not an exit. The cleanup callback may arrive separately for a real exit.
                if (arguments.getOrNull(1) == true) return
                readProcessIdentity(arguments.getOrNull(0))
            }
            else -> null
        } ?: run {
            logSkip(candidate, "ProcessRecord identity unavailable")
            return
        }
        if (!isWatched(identity)) {
            logSkip(candidate, "package/user not subscribed")
            return
        }
        if (!dedupeProcess(identity, candidate.kind)) return
        emit(candidate.family, candidate.kind, identity)
    }

    private fun observeKeyguard(
        candidate: HookCandidate,
        thisObject: Any?,
        arguments: Array<Any?>,
        result: Any?,
    ) {
        if (!canEmit(SystemHookFamily.KEYGUARD)) return
        // 12 是 (boolean, boolean)，13–15 是 (int displayId, boolean, boolean)：按类型取第一个
        // Boolean，不能固定取 args[0]。
        val showing = SystemHookArguments.keyguardShowing(arguments) ?: run {
            logSkip(candidate, "keyguard boolean unavailable")
            return
        }
        if (lastKeyguard.getAndSet(showing) == showing) return
        val kind = if (showing) {
            SystemHookProtocol.EVENT_KEYGUARD_LOCKED
        } else {
            SystemHookProtocol.EVENT_KEYGUARD_UNLOCKED
        }
        emit(SystemHookFamily.KEYGUARD, kind, null)
    }

    private fun observeMedia(
        candidate: HookCandidate,
        thisObject: Any?,
        arguments: Array<Any?>,
        result: Any?,
    ) {
        if (!canEmit(SystemHookFamily.MEDIA)) return
        val record = arguments.getOrNull(0) ?: run {
            logSkip(candidate, "media session record unavailable")
            return
        }
        val identity = readMediaIdentity(record) ?: run {
            logSkip(candidate, "media package/user unavailable")
            return
        }
        if (!isWatched(identity)) {
            logSkip(candidate, "media package/user not subscribed")
            return
        }
        val kind = when (candidate.source) {
            HookEventSource.FIRST_ARGUMENT_MEDIA_SESSION -> SystemHookProtocol.EVENT_MEDIA_STOPPED
            HookEventSource.FIRST_ARGUMENT_MEDIA_SESSION_WITH_PLAYBACK_STATE -> {
                // 12–14 的回调没有 PlaybackState 参数（只有 record 和 shouldUpdatePriority），
                // 状态要从 record 上读；15 之后才可能直接带 PlaybackState 实参。
                val playback = SystemHookArguments.playbackState(arguments, record) { target, name ->
                    bridge().callMethod(target, name)
                } ?: run {
                    logSkip(candidate, "playback state unavailable")
                    return
                }
                val state = runCatching {
                    bridge().callMethod(playback, "getState") as? Number
                }.getOrNull()?.toInt() ?: return
                when (state) {
                    MEDIA_STATE_PLAYING -> SystemHookProtocol.EVENT_MEDIA_PLAYING
                    MEDIA_STATE_PAUSED -> SystemHookProtocol.EVENT_MEDIA_PAUSED
                    MEDIA_STATE_STOPPED -> SystemHookProtocol.EVENT_MEDIA_STOPPED
                    else -> return
                }
            }
            else -> return
        }
        if (lastMediaState.put(identity.key, kind) == kind) return
        emit(SystemHookFamily.MEDIA, kind, identity)
    }

    private fun observeForegroundService(
        candidate: HookCandidate,
        thisObject: Any?,
        arguments: Array<Any?>,
        result: Any?,
    ) {
        if (!canEmit(SystemHookFamily.FOREGROUND_SERVICE)) return
        val record = arguments.getOrNull(0) ?: run {
            logSkip(candidate, "service record unavailable")
            return
        }
        val notificationId = (arguments.getOrNull(1) as? Number)?.toInt() ?: run {
            logSkip(candidate, "foreground notification id unavailable")
            return
        }
        val identity = readServiceIdentity(record) ?: run {
            logSkip(candidate, "service package/user unavailable")
            return
        }
        if (!isWatched(identity)) {
            logSkip(candidate, "service package/user not subscribed")
            return
        }
        val kind = if (notificationId != 0) {
            SystemHookProtocol.EVENT_FOREGROUND_SERVICE_STARTED
        } else {
            SystemHookProtocol.EVENT_FOREGROUND_SERVICE_STOPPED
        }
        if (lastForegroundServiceState.put(identity.key, kind) == kind) return
        emit(SystemHookFamily.FOREGROUND_SERVICE, kind, identity)
    }

    private fun emit(family: SystemHookFamily, kind: String, identity: HookIdentity?) {
        if (!canEmit(family)) return
        dispatcher.enqueue(
            HookEvent(
                family = family,
                kind = kind,
                packageName = identity?.packageName,
                userId = identity?.userId,
                atEpochMs = System.currentTimeMillis(),
            )
        )
    }

    private fun canEmit(family: SystemHookFamily): Boolean =
        enabled.get() && (subscribedFamilies.get() and family.mask) != 0

    private fun isWatched(identity: HookIdentity): Boolean =
        watchedKeys.get().contains(identity.key)

    private fun dedupeProcess(identity: HookIdentity, kind: String): Boolean {
        val key = "${identity.key}:$kind"
        val now = System.currentTimeMillis()
        val previous = lastProcessEvent.put(key, now) ?: return true
        if (now - previous < PROCESS_DEDUPE_MS) return false
        return true
    }

    private fun isResumedState(state: Any?): Boolean {
        if (state == null) return false
        val name = runCatching { bridge().callMethod(state, "name") as? String }.getOrNull()
        return name == "RESUMED"
    }

    private fun readActivityIdentity(record: Any?): HookIdentity? {
        if (record == null) return null
        val packageName = runCatching {
            bridge().getObjectField(record, "packageName") as? String
        }.getOrNull()
        val userId = when (val raw = runCatching {
            bridge().getObjectField(record, "mUserId")
        }.getOrNull()) {
            is Number -> raw.toInt()
            else -> null
        }
        return HookIdentityReader.of(packageName, userId)
    }

    private fun readApplicationIdentity(info: Any?): HookIdentity? {
        if (info == null) return null
        val packageName = runCatching {
            bridge().getObjectField(info, "packageName") as? String
        }.getOrNull()
        val uid = when (val raw = runCatching {
            bridge().getObjectField(info, "uid")
        }.getOrNull()) {
            is Number -> raw.toInt()
            else -> null
        } ?: return null
        return HookIdentityReader.of(packageName, uid / 100_000)
    }

    /**
     * ProcessList#startProcessLocked is overloaded on Android 10/11:
     *  - String processName + ApplicationInfo (the real start path, returns ProcessRecord)
     *  - ProcessRecord + HostingRecord (returns boolean/void)
     *  - HostingRecord + entryPoint + ProcessRecord (returns boolean)
     *
     * Do not assume argument positions. Try the layouts that carry an ApplicationInfo or a
     * ProcessRecord, but require a non-null/non-false result so a no-op/on-hold call does not
     * become a false "process started" event.
     */
    private fun readProcessStartIdentity(arguments: Array<Any?>, result: Any?): HookIdentity? {
        when (result) {
            null -> return null
            is Boolean -> if (!result) return null
            else -> Unit
        }
        readApplicationIdentity(arguments.getOrNull(1))?.let { return it }
        readProcessIdentity(arguments.getOrNull(0))?.let { return it }
        readProcessIdentity(arguments.getOrNull(2))?.let { return it }
        return null
    }

    private fun readProcessIdentity(record: Any?): HookIdentity? {
        if (record == null) return null
        val info = runCatching { bridge().getObjectField(record, "info") }.getOrNull()
        val packageName = runCatching {
            bridge().getObjectField(info, "packageName") as? String
        }.getOrNull()
        val uid = when (val raw = runCatching {
            bridge().getObjectField(info, "uid")
        }.getOrNull()) {
            is Number -> raw.toInt()
            else -> null
        } ?: return null
        val userId = when (val raw = runCatching {
            bridge().getObjectField(record, "userId")
        }.getOrNull()) {
            is Number -> raw.toInt()
            else -> uid / 100_000
        }
        return HookIdentityReader.of(packageName, userId)
    }

    private fun readMediaIdentity(record: Any?): HookIdentity? {
        if (record == null) return null
        val packageName = runCatching {
            bridge().callMethod(record, "getPackageName") as? String
        }.getOrNull() ?: runCatching {
            bridge().getObjectField(record, "mPackageName") as? String
        }.getOrNull()
        val userId = when (val raw = runCatching {
            bridge().callMethod(record, "getUserId")
        }.getOrNull()) {
            is Number -> raw.toInt()
            else -> runCatching { bridge().getObjectField(record, "mUserId") as? Number }
                .getOrNull()?.toInt()
        }
        return HookIdentityReader.of(packageName, userId)
    }

    private fun readServiceIdentity(record: Any?): HookIdentity? {
        if (record == null) return null
        val packageName = runCatching {
            bridge().getObjectField(record, "packageName") as? String
        }.getOrNull() ?: runCatching {
            val appInfo = bridge().getObjectField(record, "appInfo")
            bridge().getObjectField(appInfo, "packageName") as? String
        }.getOrNull()
        val userId = when (val raw = runCatching {
            bridge().getObjectField(record, "userId")
        }.getOrNull()) {
            is Number -> raw.toInt()
            else -> runCatching {
                val appInfo = bridge().getObjectField(record, "appInfo")
                val uid = bridge().getObjectField(appInfo, "uid") as Number
                uid.toInt() / 100_000
            }.getOrNull()
        }
        return HookIdentityReader.of(packageName, userId)
    }

    private fun logSkip(candidate: HookCandidate, reason: String) {
        val key = "${candidate.label}:$reason"
        if (skipped.putIfAbsent(key, true) == null) {
            log("candidate ${candidate.label} skipped: $reason")
        }
    }

    /** Runs on the dispatcher's HandlerThread, never under the hooked method's lock. */
    private fun sendEvent(event: HookEvent) {
        val context = systemContext ?: return
        val intent = Intent(SystemHookProtocol.ACTION_EVENT)
            .setClassName(SystemHookProtocol.APP_PACKAGE, SystemHookProtocol.SYSTEM_RECEIVER)
            .putExtra(SystemHookProtocol.EXTRA_EVENT, event.kind)
            .putExtra(SystemHookProtocol.EXTRA_TIME, event.atEpochMs)
            .putExtra(SystemHookProtocol.EXTRA_SEQ, sequence.incrementAndGet())
        event.packageName?.let { intent.putExtra(SystemHookProtocol.EXTRA_PACKAGE, it) }
        event.userId?.let { intent.putExtra(SystemHookProtocol.EXTRA_USER, it) }
        event.text?.let { intent.putExtra(SystemHookProtocol.EXTRA_CLIP_TEXT, it) }
        event.mimeType?.let { intent.putExtra(SystemHookProtocol.EXTRA_CLIP_MIME, it) }
        event.label?.let { intent.putExtra(SystemHookProtocol.EXTRA_CLIP_LABEL, it) }
        event.keyCode?.let { intent.putExtra(SystemHookProtocol.EXTRA_KEY_CODE, it) }
        event.keyCode2?.let { intent.putExtra(SystemHookProtocol.EXTRA_KEY_CODE2, it) }
        event.gesture?.let { intent.putExtra(SystemHookProtocol.EXTRA_KEY_GESTURE, it) }
        if (event.pressTimes > 0) {
            intent.putExtra(SystemHookProtocol.EXTRA_KEY_PRESS, event.pressTimes)
        }
        context.sendBroadcast(intent)
    }

    /**
     * Tell the app that the system hook is present. This is sent even when the switch is off, so
     * the app can distinguish "hook never loaded" from "loaded but disabled". The app replies
     * with its persisted state and an acknowledgement flag.
     */
    private fun sendLoaded(context: Context?) {
        val ctx = context ?: return
        val key = "loaded:${installedHooks()}:${availableFamilyMask()}"
        if (!loadedLimiter.allow(key, System.currentTimeMillis())) return
        safe("send loaded") {
            ctx.sendBroadcast(
                Intent(SystemHookProtocol.ACTION_LOADED)
                    .setClassName(SystemHookProtocol.APP_PACKAGE, SystemHookProtocol.SYSTEM_RECEIVER)
                    .putExtra(SystemHookProtocol.EXTRA_HOOKS, installedHooks())
                    .putExtra(SystemHookProtocol.EXTRA_AVAILABLE_FAMILIES, availableFamilyMask())
            )
        }
    }

    private val stateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            safe("state receiver") {
                val action = intent?.action
                if (action == SystemHookProtocol.ACTION_RULES_UPDATED) {
                    refreshRuleSnapshot()
                    return@safe
                }
                if (action != SystemHookProtocol.ACTION_STATE &&
                    action != SystemHookProtocol.ACTION_CONFIG
                ) return@safe
                val now = System.currentTimeMillis()
                val enabledValue = intent.getBooleanExtra(SystemHookProtocol.EXTRA_ENABLED, false)
                val families = intent.getIntExtra(
                    SystemHookProtocol.EXTRA_FAMILIES,
                    SystemHookFamily.defaultMask,
                ) and knownFamilyMask()
                val watched = parseWatched(intent.getStringExtra(SystemHookProtocol.EXTRA_WATCHED))
                val keys = KeySubscriptionSpec.decode(
                    intent.getStringExtra(SystemHookProtocol.EXTRA_KEYS),
                )
                val longPressMs = intent.getIntExtra(
                    SystemHookProtocol.EXTRA_KEY_LONG_PRESS_MS,
                    KeyGestureTracker.LONG_PRESS_MS.toInt(),
                ).coerceIn(200, 2_000)
                val multiPressMs = intent.getIntExtra(
                    SystemHookProtocol.EXTRA_KEY_MULTI_PRESS_MS,
                    KeyGestureTracker.MULTI_PRESS_MS.toInt(),
                ).coerceIn(100, 1_000)
                val appKnowsLoaded = intent.getBooleanExtra(
                    SystemHookProtocol.EXTRA_APP_KNOWS_LOADED,
                    false,
                )
                val stateKey = "$enabledValue|$families|${watched.sorted().joinToString(",")}|" +
                    "${keys.entries.joinToString(",") { "${it.key}:${it.value}" }}|" +
                    "$longPressMs|$multiPressMs|$appKnowsLoaded"
                val changed = stateGate.allow(stateKey)
                if (changed) {
                    enabled.set(enabledValue)
                    if (enabledValue) lastKeyguard.set(null)
                    subscribedFamilies.set(families)
                    watchedKeys.set(watched)
                    subscribedKeys.set(keys)
                    keyLongPressMs.set(longPressMs)
                    keyMultiPressMs.set(multiPressMs)
                    synchronized(keyLock) {
                        keyTracker.reset()
                        keyTimerAt = Long.MAX_VALUE
                    }
                    if (stateLogLimiter.allow("state", now)) {
                        log(
                            "enabled=${enabled.get()} families=0x${subscribedFamilies.get().toString(16)} " +
                                "watched=${watchedKeys.get().size} appKnowsLoaded=$appKnowsLoaded"
                        )
                    }
                }
                // A repeated identical STATE/CONFIG must not restart the heartbeat: doing that
                // posts an immediate heartbeat, which makes the app refresh its config, which
                // arrives right back here (the 2026-11 broadcast storm).
                if (!appKnowsLoaded) sendLoaded(systemContext)
                if (enabledValue) startHeartbeat(systemContext) else stopHeartbeat()
                // Cheap when unchanged: the app only moves the version on a real rule change.
                refreshRuleSnapshot()
            }
        }
    }

    private fun refreshRuleSnapshot() {
        runCatching {
            val prefs = bridge().readPreferences(SystemRuleSnapshotCodec.PREFS_NAME)
            val applied = ruleSnapshots.refresh(prefs, ::log)
            if (!applied) {
                log(
                    "system-runtime snapshot v${ruleSnapshots.version} rules=${ruleSnapshots.currentRules.size} " +
                        "(prefs keys=${prefs.size})",
                )
            }
            sendRuntimeStatus()
        }.onFailure { log("system-runtime refresh failed: ${it.javaClass.simpleName}: ${it.message}") }
    }

    /** Lets the app show what the hook actually holds, without needing logcat. */
    private fun sendRuntimeStatus() {
        val context = systemContext ?: return
        safe("send runtime status") {
            context.sendBroadcast(
                Intent(SystemHookProtocol.ACTION_RUNTIME_STATUS)
                    .setClassName(SystemHookProtocol.APP_PACKAGE, SystemHookProtocol.SYSTEM_RECEIVER)
                    .putExtra(SystemHookProtocol.EXTRA_RUNTIME_RULES, ruleSnapshots.currentRules.size)
                    .putExtra(
                        SystemHookProtocol.EXTRA_RUNTIME_SYSTEM_RULES,
                        ruleSnapshots.entryById.count {
                            it.value.executionSide == SystemActionWhitelist.EXECUTION_SYSTEM
                        },
                    )
                    .putExtra(SystemHookProtocol.EXTRA_RUNTIME_VERSION, ruleSnapshots.version)
                    .putExtra(SystemHookProtocol.EXTRA_RUNTIME_KEY_AT, lastKeyAt)
                    .putExtra(SystemHookProtocol.EXTRA_RUNTIME_KEY_LABEL, lastKeyLabel)
                    .putExtra(SystemHookProtocol.EXTRA_RUNTIME_RESULT, lastResult),
            )
        }
    }

    private fun parseWatched(raw: String?): Set<String> {
        if (raw.isNullOrBlank()) return emptySet()
        return raw.split(',')
            .asSequence()
            .take(MAX_WATCHED)
            .mapNotNull { HookIdentityReader.fromKey(it)?.key }
            .toSet()
    }

    private fun installedHooks(): Int = installedCounts.values.sum()

    private fun availableFamilyMask(): Int =
        installedCounts.entries.fold(0) { result, entry ->
            if (entry.value > 0) result or entry.key.mask else result
        }

    private fun knownFamilyMask(): Int =
        SystemHookFamily.entries.fold(0) { result, family -> result or family.mask }

    private fun safe(where: String, block: () -> Unit) {
        HookFailureGuard.run(where, log = ::log, block = block)
    }

    private fun log(message: String) {
        runCatching { bridge?.log(message) }
    }

    private fun startHeartbeat(context: Context?) {
        if (context == null || !enabled.get()) {
            stopHeartbeat()
            return
        }
        // Do not reset an already-running heartbeat. Every STATE/CONFIG used to call
        // stopHeartbeat() + an immediate sendHeartbeat(), so a config sent in response to a
        // heartbeat produced another heartbeat and another config at broadcast speed.
        synchronized(heartbeatLock) {
            if (heartbeat != null) return
            val handler = Handler(Looper.getMainLooper())
            val task = object : Runnable {
                override fun run() {
                    safe("heartbeat") {
                        sendHeartbeat(context)
                        if (enabled.get()) handler.postDelayed(this, HEARTBEAT_MS)
                    }
                }
            }
            heartbeat = task
            safe("schedule heartbeat") { handler.post(task) }
        }
    }

    private fun sendHeartbeat(context: Context) {
        context.sendBroadcast(
            Intent(SystemHookProtocol.ACTION_HEARTBEAT)
                .setClassName(SystemHookProtocol.APP_PACKAGE, SystemHookProtocol.SYSTEM_RECEIVER)
                .putExtra(SystemHookProtocol.EXTRA_HOOKS, installedHooks())
                .putExtra(SystemHookProtocol.EXTRA_AVAILABLE_FAMILIES, availableFamilyMask())
        )
    }

    private fun stopHeartbeat() {
        synchronized(heartbeatLock) {
            val task = heartbeat
            heartbeat = null
            if (task == null) return
            safe("stop heartbeat") {
                Handler(Looper.getMainLooper()).removeCallbacks(task)
            }
        }
    }

    private const val HEARTBEAT_MS = 20_000L
    private const val STATE_LOG_MIN_INTERVAL_MS = 2_000L
    private const val LOADED_MIN_INTERVAL_MS = 2_000L
    private const val EVENT_QUEUE_CAPACITY = 32
    private const val PROCESS_DEDUPE_MS = 750L
    private const val MAX_WATCHED = 128
}

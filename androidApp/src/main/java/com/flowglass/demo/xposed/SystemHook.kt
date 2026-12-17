package com.flowglass.demo.xposed

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Point
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Binder
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.Parcel
import android.os.SystemClock
import android.view.Display
import android.view.InputEvent
import android.view.MotionEvent
import com.flowglass.demo.system.KeyCodeNames
import com.flowglass.engine.trigger.SystemActionWhitelist
import com.flowglass.engine.trigger.SystemRuleSnapshotCodec
import com.flowglass.engine.trigger.SystemRunReport
import com.flowglass.engine.trigger.SystemRunReportCodec
import java.util.Collections
import java.util.WeakHashMap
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
    private val triggerFamilies = AtomicInteger(0)
    private val watchedKeys = AtomicReference<Set<String>>(emptySet())
    private val watchAllProcess = AtomicBoolean(false)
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
    private val lastAudioFocus = AtomicReference<String?>(null)
    private val lastImeShown = AtomicReference<Boolean?>(null)
    /**
     * Last logical lifecycle state per ActivityRecord. Weak keys keep system-server records
     * collectable; the map exists only to avoid emitting the same STARTED/STOPPED twice.
     */
    private val lastActivityState = Collections.synchronizedMap(WeakHashMap<Any, String>())
    private val stateGate = ContentGate()
    private val stateLogLimiter = BroadcastRateLimiter(STATE_LOG_MIN_INTERVAL_MS)
    private val loadedLimiter = BroadcastRateLimiter(LOADED_MIN_INTERVAL_MS)
    private val installedCounts = ConcurrentHashMap<SystemHookFamily, Int>()
    private val candidateHookCounts = ConcurrentHashMap<String, Int>()
    private val sequence = AtomicLong(0L)
    private val gestureZones = AtomicInteger(0)
    private val gestureSegments = AtomicInteger(0)
    @Volatile private var gestureThickness = 0.06f
    @Volatile private var gestureLength = 1f
    private val inputManager = AtomicReference<Any?>(null)
    @Volatile private var gestureInputActive = false
    @Volatile private var lastGestureLogAt = 0L
    @Volatile private var inputFilterProxy: Any? = null
    @Volatile private var filterHost: Any? = null
    @Volatile private var filterSend: java.lang.reflect.Method? = null
    private val filterChaining = AtomicBoolean(false)
    @Volatile private var filterOwnerReadable = true
    @Volatile private var filterSelfUninstall = false
    @Volatile private var lastFilterOwner: String? = null
    @Volatile private var lastFilterErrorAt = 0L
    /** Worker-thread only; used to prove the ROM actually delivers events to the filter. */
    private var filterEventCount = 0L
    @Volatile private var inputClassLoader: ClassLoader? = null
    @Volatile private var bridge: HookBridge? = null
    @Volatile private var systemContext: Context? = null
    @Volatile private var lastKeyAt: Long = 0L
    @Volatile private var lastKeyLabel: String = ""
    @Volatile private var lastResult: String = ""
    @Volatile private var receiverRegistered = false
    private val bootPinged = AtomicBoolean(false)
    /**
     * Last time the app talked to the hook (state/config/watch). The liveness heartbeat only runs
     * while someone is watching or while rules actually consume system events; otherwise it would
     * wake a frozen background app every 20 seconds for a signal nobody reads.
     */
    @Volatile private var lastAppContactAt = 0L

    /** android.media.PlaybackState constants, copied to avoid a compile-time system dependency. */
    private const val MEDIA_STATE_STOPPED = 1
    private const val MEDIA_STATE_PAUSED = 2
    private const val MEDIA_STATE_PLAYING = 3

    /** android.view.IInputFilter AIDL contract. */
    private const val INPUT_FILTER_DESCRIPTOR = "android.view.IInputFilter"
    private const val TRANSACTION_INSTALL = 1
    private const val TRANSACTION_UNINSTALL = 2
    private const val TRANSACTION_FILTER_EVENT = 3
    private const val FILTER_ERROR_LOG_INTERVAL_MS = 5_000L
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
            context.sendToAppProcess(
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
            inputClassLoader = classLoader
            runCatching { HookWritePolicy.apply(hookBridge.readPreferences(SystemRuleSnapshotCodec.PREFS_NAME)) }
                .onFailure { HookWritePolicy.observeOnly = false }
            dispatcher.warmUp()
            // Install detection points before any receiver can request a heartbeat, so the first
            // heartbeat always reports the real installed count (including zero).
            SystemHookInstaller(
                bridge = ::bridge,
                log = ::log,
                installed = { family, count -> installedCounts.merge(family, count, Int::plus) },
                contextReady = { where -> postToMain(where, classLoader) },
                observeHook = ::eventHook,
                interceptHook = ::interceptHook,
                candidateResult = { label, count -> candidateHookCounts[label] = count },
            ).installAll(classLoader)
            // P0: prove the rule engine can run here before any snapshot work lands.
            SystemRuntimeSelfCheck.run(::log)
            log("hook inventory ${HookInventory.describe()} observeOnly=${HookWritePolicy.observeOnly}")
        }
    }

    private fun bridge(): HookBridge = bridge ?: error("HookBridge not installed")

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
            addAction(SystemHookProtocol.ACTION_RETIRE)
            addAction(SystemHookProtocol.ACTION_WATCH)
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
        // 联想等 ROM 会拒绝把 BOOT_COMPLETED 投递给第三方应用，导致引擎重启后永远「已暂停」。
        // 模块已经在 system_server 里，直接拉起触发器服务，绕开隐式广播限制；只做一次。
        if (bootPinged.compareAndSet(false, true)) {
            log("boot ping ${if (SystemBootPing.start(context)) "sent" else "failed"}")
        }
        // Announce availability regardless of the switch. If the app started first, its earlier
        // state broadcast was lost; this announcement makes it reply with the persisted switch.
        sendLoaded(context)
        if (enabled.get()) startHeartbeat(context)
    }

    private fun clipboardHook(candidate: HookSpec): ObserveCallback =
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
                        clipOriginalLength = payload.originalLength,
                        clipTruncated = payload.truncated,
                    ),
                )
            }
        }

    /** Dispatches the two reviewed write points; everything else observes. */
    private fun interceptHook(candidate: HookSpec): InterceptCallback =
        when (candidate.family) {
            SystemHookFamily.GESTURE -> filterHook(candidate)
            else -> keyHook(candidate)
        }

    /**
     * Chaining interception: the system's AccessibilityInputFilter forwards pass-through events
     * through android.view.InputFilter.sendInputEvent(). Skipping that call for a configured zone
     * consumes the whole gesture without replacing the single system IInputFilter, so accessibility
     * gesture injection (TalkBack/Tasker/Eta/ShortX) keeps working.
     */
    private fun filterHook(candidate: HookSpec): InterceptCallback = object : InterceptCallback {
        override fun after(thisObject: Any?, args: Array<Any?>, result: Any?) = Unit

        override fun before(thisObject: Any?, args: Array<Any?>): BeforeHookDecision {
            if (!filterChaining.get()) return BeforeHookDecision.CONTINUE
            val zones = gestureZones.get()
            val segments = gestureSegments.get()
            if (zones == 0 && segments == 0) return BeforeHookDecision.CONTINUE
            return try {
                val event = args.getOrNull(0) as? MotionEvent
                if (event != null && consumeFilterEvent(event)) {
                    BeforeHookDecision.swallow(null)
                } else {
                    BeforeHookDecision.CONTINUE
                }
            } catch (failure: Throwable) {
                log(
                    "input filter chain failed: " +
                        "${failure.javaClass.simpleName}: ${failure.message}",
                )
                BeforeHookDecision.CONTINUE
            }
        }
    }

    private fun keyHook(candidate: HookSpec): InterceptCallback = object : InterceptCallback {
        override fun after(thisObject: Any?, args: Array<Any?>, result: Any?) {
            safe("key event ${candidate.label}") { observeKey(candidate, args) }
        }

        /**
         * Swallows the key before the policy runs, but only on the power-window entry: skipping
         * the input-service fallback would not stop the volume change, which happens inside PWM.
         * Any failure continues, so a broken rule can never eat input.
         */
        override fun before(thisObject: Any?, args: Array<Any?>): BeforeHookDecision {
            if (!KeyEventExtractor.interceptable(candidate)) return BeforeHookDecision.CONTINUE
            if (!canEmit(SystemHookFamily.KEYS)) return BeforeHookDecision.CONTINUE
            return try {
                val snapshot = KeyEventExtractor.snapshot(args.getOrNull(0)) { event, name ->
                    bridge().callMethod(event, name)
                } ?: return BeforeHookDecision.CONTINUE
                if (KeyInterceptPolicy.shouldSwallow(
                        snapshot.keyCode,
                        snapshot.action,
                        subscribedKeys.get()[snapshot.keyCode],
                    )
                ) {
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

    private fun observeKey(candidate: HookSpec, args: Array<Any?>) {
        if (!canEmit(SystemHookFamily.KEYS)) return
        val index = when (candidate.source) {
            HookEventSource.FIRST_ARGUMENT_KEY_EVENT -> 0
            HookEventSource.SECOND_ARGUMENT_KEY_EVENT -> 1
            else -> return
        }
        val event = args.getOrNull(index) ?: return
        val delivery = KeyEventExtractor.observation(event, { target, name -> bridge().callMethod(target, name) }) { code ->
            code in 1..KeySubscriptionSpec.MAX_CODE && subscribedKeys.get()[code] != null
        } ?: return
        synchronized(keyLock) {
            keyTracker.onDelivery(delivery)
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
     * 安装器与事件提取之间的唯一接缝：按 family 选择观察器，日志前缀保持原样。
     * 按键由 [SystemHookInstaller.hookKeys] 单独安装，不经过这里。
     */
    private fun eventHook(candidate: HookSpec): ObserveCallback = when (candidate.family) {
        SystemHookFamily.FOREGROUND -> foregroundHook(candidate)
        SystemHookFamily.ACTIVITY -> foregroundHook(candidate)
        SystemHookFamily.TASK -> taskHook(candidate)
        SystemHookFamily.AUDIO -> audioHook(candidate)
        SystemHookFamily.IME -> imeHook(candidate)
        SystemHookFamily.BACK_NAV -> backNavHook(candidate)
        SystemHookFamily.SHORTCUT -> shortcutHook(candidate)
        SystemHookFamily.GESTURE -> inputServiceHook(candidate)
        SystemHookFamily.PROCESS, SystemHookFamily.CRASH -> processHook(candidate)
        SystemHookFamily.KEYGUARD -> keyguardHook(candidate)
        SystemHookFamily.MEDIA -> mediaHook(candidate)
        SystemHookFamily.FOREGROUND_SERVICE -> foregroundServiceHook(candidate)
        SystemHookFamily.CLIPBOARD -> clipboardHook(candidate)
        SystemHookFamily.KEYS -> error("keys are installed by the key installer")
        SystemHookFamily.QS_TILE, SystemHookFamily.SHADE ->
            error("SystemUI families are installed by SystemUiHook")
    }

    private fun foregroundHook(candidate: HookSpec): ObserveCallback =
        ObserveCallback { thisObject, args, result ->
            safe("foreground event ${candidate.label}") {
                observeForeground(candidate, thisObject, args, result)
            }
        }

    private fun processHook(candidate: HookSpec): ObserveCallback =
        ObserveCallback { thisObject, args, result ->
            safe("process event ${candidate.label}") {
                observeProcess(candidate, thisObject, args, result)
            }
        }

    private fun keyguardHook(candidate: HookSpec): ObserveCallback =
        ObserveCallback { thisObject, args, result ->
            safe("keyguard event ${candidate.label}") {
                observeKeyguard(candidate, thisObject, args, result)
            }
        }

    private fun mediaHook(candidate: HookSpec): ObserveCallback =
        ObserveCallback { thisObject, args, result ->
            safe("media event ${candidate.label}") {
                observeMedia(candidate, thisObject, args, result)
            }
        }

    private fun foregroundServiceHook(candidate: HookSpec): ObserveCallback =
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
        candidate: HookSpec,
        thisObject: Any?,
        arguments: Array<Any?>,
        result: Any?,
    ) {
        val activityState = when (candidate.source) {
            HookEventSource.THIS_ACTIVITY_STATE -> stateName(arguments.getOrNull(0))
            else -> null
        }
        val record = when (candidate.source) {
            HookEventSource.FIRST_ARGUMENT_ACTIVITY -> arguments.getOrNull(0)
            HookEventSource.THIS_ACTIVITY_STATE -> thisObject
            else -> return
        } ?: run {
            logSkip(candidate, "activity record is null")
            return
        }
        // Activity lifecycle is independent from “top resumed app”: a rule may subscribe to
        // one family without the other. Both are fed by the same ActivityRecord.setState hook.
        if (activityState != null && canEmit(SystemHookFamily.ACTIVITY)) {
            observeActivityLifecycle(candidate, record, activityState)
        }
        if (!canEmit(SystemHookFamily.FOREGROUND)) return
        if (activityState != null && activityState != "RESUMED") return
        val identity = readActivityIdentity(record) ?: run {
            logSkip(candidate, "packageName/mUserId unavailable")
            return
        }
        if (lastIdentity.get() == identity.key) return
        lastIdentity.set(identity.key)
        emit(SystemHookFamily.FOREGROUND, SystemHookProtocol.EVENT_FOREGROUND, identity)
    }

    /** Maps an ActivityRecord.State name to one lifecycle event, deduped per record. */
    private fun observeActivityLifecycle(candidate: HookSpec, record: Any, state: String) {
        val logical = when (state) {
            "STOPPING", "STOPPED" -> "STOPPED"
            else -> state
        }
        val previous = lastActivityState.put(record, logical)
        if (previous == logical) return
        val event = when (logical) {
            "RESUMED" -> SystemHookProtocol.EVENT_ACTIVITY_STARTED
            "STOPPED" -> SystemHookProtocol.EVENT_ACTIVITY_STOPPED
            "DESTROYED", "DESTROYING" -> SystemHookProtocol.EVENT_ACTIVITY_DESTROYED
            else -> return
        }
        val identity = readActivityIdentity(record) ?: run {
            logSkip(candidate, "packageName/mUserId unavailable")
            return
        }
        emit(SystemHookFamily.ACTIVITY, event, identity, readActivityClass(record))
    }

    private fun stateName(state: Any?): String? =
        runCatching { bridge().callMethod(state, "name") as? String }.getOrNull()

    private fun taskHook(candidate: HookSpec): ObserveCallback =
        ObserveCallback { _, args, _ ->
            safe("task event ${candidate.label}") {
                if (!canEmit(SystemHookFamily.TASK)) return@safe
                val task = args.getOrNull(0) ?: return@safe
                val (identity, className) = readTaskIdentity(task) ?: run {
                    logSkip(candidate, "task realActivity unavailable")
                    return@safe
                }
                emit(SystemHookFamily.TASK, candidate.kind, identity, className)
            }
        }

    private fun readTaskIdentity(task: Any): Pair<HookIdentity, String?>? {
        val component = runCatching { bridge().getObjectField(task, "realActivity") }.getOrNull()
            ?: runCatching { bridge().getObjectField(task, "mRealActivity") }.getOrNull()
        val packageName = runCatching {
            bridge().callMethod(component, "getPackageName") as? String
        }.getOrNull() ?: runCatching {
            bridge().getObjectField(task, "mCallingPackage") as? String
        }.getOrNull()
        val className = runCatching {
            bridge().callMethod(component, "getClassName") as? String
        }.getOrNull()
        val userId = when (val raw = runCatching {
            bridge().getObjectField(task, "userId")
        }.getOrNull() ?: runCatching {
            bridge().getObjectField(task, "mUserId")
        }.getOrNull() ?: runCatching {
            bridge().callMethod(task, "getUserId")
        }.getOrNull()) {
            is Number -> raw.toInt()
            else -> 0
        }
        val identity = HookIdentityReader.of(packageName, userId) ?: return null
        return identity to className
    }

    private fun readActivityClass(record: Any?): String? {
        val component = runCatching {
            bridge().getObjectField(record, "mActivityComponent")
        }.getOrNull()
        val fromComponent = runCatching {
            bridge().callMethod(component, "getClassName") as? String
        }.getOrNull()
        if (!fromComponent.isNullOrBlank()) return fromComponent
        val info = runCatching { bridge().getObjectField(record, "info") }.getOrNull()
        return runCatching { bridge().getObjectField(info, "name") as? String }.getOrNull()
    }

    private fun audioHook(candidate: HookSpec): ObserveCallback =
        ObserveCallback { _, args, result ->
            safe("audio focus event ${candidate.label}") {
                observeAudioFocus(candidate, args, result)
            }
        }

    /**
     * Reads the calling package from the last package-shaped string argument. `clientId` is
     * usually a package name too; `callingPackageName` sits after it in every supported overload,
     * so scanning from the end picks the caller.
     */
    private fun observeAudioFocus(candidate: HookSpec, args: Array<Any?>, result: Any?) {
        if (!canEmit(SystemHookFamily.AUDIO)) return
        val identity = args.asSequence()
            .mapNotNull { it as? String }
            .lastOrNull { HookIdentityReader.isValidPackage(it) }
            ?.let { HookIdentityReader.of(it, 0) }
            ?: return
        when (candidate.source) {
            HookEventSource.AUDIO_FOCUS_REQUEST -> {
                // AudioManager.AUDIOFOCUS_REQUEST_GRANTED == 1.
                if ((result as? Number)?.toInt() != 1) return
                val previous = lastAudioFocus.getAndSet(identity.key)
                if (previous == identity.key) return
                previous?.let { HookIdentityReader.fromKey(it) }?.let {
                    emit(SystemHookFamily.AUDIO, SystemHookProtocol.EVENT_AUDIO_FOCUS_LOST, it)
                }
                emit(SystemHookFamily.AUDIO, SystemHookProtocol.EVENT_AUDIO_FOCUS_GAINED, identity)
            }
            HookEventSource.AUDIO_FOCUS_ABANDON -> {
                lastAudioFocus.compareAndSet(identity.key, null)
                emit(SystemHookFamily.AUDIO, SystemHookProtocol.EVENT_AUDIO_FOCUS_LOST, identity)
            }
            else -> Unit
        }
    }

    private fun imeHook(candidate: HookSpec): ObserveCallback =
        ObserveCallback { thisObject, args, result ->
            safe("ime event ${candidate.label}") {
                observeIme(candidate, thisObject, args, result)
            }
        }

    internal fun observeIme(
        candidate: HookSpec,
        service: Any?,
        args: Array<Any?>,
        result: Any?,
    ) {
        if (!canEmit(SystemHookFamily.IME)) return
        val shown = resolveImeShown(candidate.source, args, result) ?: return
        val previous = lastImeShown.getAndSet(shown)
        if (!shouldEmitImeTransition(previous, shown)) return
        val packageName = resolveImePackage(service)
        val identity = HookIdentityReader.of(packageName, 0) ?: HookIdentityReader.of("android", 0) ?: return
        val kind = if (shown) {
            SystemHookProtocol.EVENT_IME_SHOWN
        } else {
            SystemHookProtocol.EVENT_IME_HIDDEN
        }
        emit(SystemHookFamily.IME, kind, identity)
    }

    internal fun shouldEmitImeTransition(previous: Boolean?, shown: Boolean): Boolean {
        if (previous == shown) return false
        // First observation after boot/hook install is the baseline; do not emit a synthetic
        // hidden edge before an IME has ever been shown.
        return !(previous == null && !shown)
    }

    internal fun resolveImeShown(
        source: HookEventSource,
        args: Array<Any?>,
        result: Any?,
    ): Boolean? = when (source) {
        HookEventSource.IME_SHOW -> {
            // showSoftInput / showCurrentInputLocked return false when rejected.
            if ((result as? Boolean) == false) null else true
        }
        HookEventSource.IME_HIDE -> false
        HookEventSource.IME_STATE -> args.firstOrNull { it is Boolean } as? Boolean
        HookEventSource.IME_VISIBILITY_BITS -> {
            // android.inputmethodservice.InputMethodService.IME_VISIBLE == 0x2.
            val vis = args.firstOrNull { it is Int } as? Int ?: return null
            (vis and 0x2) != 0
        }
        else -> null
    }

    internal fun resolveImePackage(service: Any?): String {
        val raw = readStringField(service, "mCurMethodId")
            ?: readStringField(service, "mCurId")
            ?: readStringField(service, "mCurMethod")
            ?: readNestedImeId(service, "mBindingController")
            ?: readNestedImeId(service, "mVisibilityStateComputer")
            ?: invokeStringMethod(service, "getCurIdLocked")
            ?: invokeStringMethod(service, "getSelectedMethodIdLocked")
            ?: readSettingsImeId(service)
        val pkg = raw?.substringBefore('/')?.trim().orEmpty()
        return pkg.ifEmpty { "android" }
    }

    private fun readNestedImeId(service: Any?, fieldName: String): String? {
        val nested = readObjectField(service, fieldName) ?: return null
        return readStringField(nested, "mCurId")
            ?: readStringField(nested, "mSelectedMethodId")
            ?: invokeStringMethod(nested, "getCurId")
            ?: invokeStringMethod(nested, "getSelectedMethodId")
    }

    private fun readSettingsImeId(service: Any?): String? {
        val settings = readObjectField(service, "mSettings") ?: return null
        return invokeStringMethod(settings, "getSelectedInputMethod")
    }

    private fun readObjectField(instance: Any?, name: String): Any? {
        if (instance == null) return null
        return runCatching { bridge?.getObjectField(instance, name) }.getOrNull()
            ?: runCatching {
                var cls: Class<*>? = instance.javaClass
                while (cls != null) {
                    try {
                        val field = cls.getDeclaredField(name)
                        field.isAccessible = true
                        return@runCatching field.get(instance)
                    } catch (_: NoSuchFieldException) {
                        cls = cls.superclass
                    }
                }
                null
            }.getOrNull()
    }

    private fun invokeStringMethod(instance: Any?, name: String): String? {
        if (instance == null) return null
        return runCatching {
            var cls: Class<*>? = instance.javaClass
            while (cls != null) {
                try {
                    val method = cls.getDeclaredMethod(name)
                    method.isAccessible = true
                    return@runCatching method.invoke(instance) as? String
                } catch (_: NoSuchMethodException) {
                    cls = cls.superclass
                }
            }
            null
        }.getOrNull()
    }

    private fun readStringField(instance: Any?, name: String): String? =
        readObjectField(instance, name) as? String

    private fun inputServiceHook(candidate: HookSpec): ObserveCallback =
        ObserveCallback { thisObject, _, _ ->
            safe("input service ${candidate.label}") {
                inputManager.set(thisObject)
                scheduleInputFilterUpdate()
            }
        }

    /**
     * All input-filter work runs on one dedicated thread. setInputFilter() is a Binder call into
     * InputManagerService and must not run inside the hooked start() or the config receiver.
     */
    private fun scheduleInputFilterUpdate() {
        inputFilterWorker.post { applyInputFilter() }
    }

    private val inputFilterWorker: Handler by lazy {
        val thread = HandlerThread("FlowGlassInputFilter")
        thread.start()
        Handler(thread.looper)
    }

    /**
     * The system owns at most one IInputFilter. AccessibilityManagerService installs an
     * AccessibilityInputFilter as soon as a bound accessibility service can perform gestures
     * (TalkBack/Tasker/Eta/ShortX). Replacing it breaks accessibility gesture injection until the
     * next accessibility toggle or reboot, and AOSP does not reinstall it on its own because
     * `mHasInputFilter` stays true.
     *
     * Therefore:
     *  - no filter installed -> install ours directly (the old path);
     *  - foreign filter installed -> never replace it; enable the sendInputEvent chaining hook;
     *  - our filter installed -> keep it, or remove it when zones/observe-only turn it off.
     */
    private fun applyInputFilter() {
        val zones = gestureZones.get()
        val segments = gestureSegments.get()
        val manager = inputManager.get() ?: return
        val allowed = gestureInterceptAllowed(
            enabled = enabled.get(),
            families = subscribedFamilies.get(),
            zones = zones,
            segments = segments,
            observeOnly = HookWritePolicy.observeOnly,
        )

        val current = currentInputFilter(manager)
        if (!filterOwnerReadable) {
            filterChaining.set(false)
            logFilterOwnerOnce("input filter owner unreadable; chaining stays off")
            return
        }

        if (current != null && current === inputFilterProxy) {
            if (filterChaining.getAndSet(false)) gestureInputActive = false
            if (!allowed) removeOwnFilter(manager, zones)
            return
        }

        if (current != null) {
            // Foreign owner: chain on its forwarding call instead of replacing it.
            if (inputFilterProxy != null) {
                inputFilterProxy = null
                detachFilterHost("replaced by foreign filter")
            }
            val chainable = allowed && canChain(current)
            if (filterChaining.getAndSet(chainable) != chainable) gestureInputActive = false
            logFilterOwner(current, allowed, chainable)
            return
        }

        // No filter installed.
        if (filterChaining.getAndSet(false)) gestureInputActive = false
        lastFilterOwner = null
        if (inputFilterProxy != null) {
            inputFilterProxy = null
            detachFilterHost("missing from manager")
        }
        if (!allowed) return
        installOwnFilter(manager, zones)
    }

    /**
     * Reads IInputManagerService.mInputFilter without holding mInputFilterLock. A failed read is
     * treated as "unknown owner": chaining stays off and no filter is installed, so a renamed ROM
     * field can never cause an accessibility filter to be replaced by accident.
     */
    private fun currentInputFilter(manager: Any): Any? = try {
        filterOwnerReadable = true
        bridge().getObjectField(manager, "mInputFilter")
    } catch (failure: Throwable) {
        filterOwnerReadable = false
        null
    }

    /**
     * True when the installed filter ultimately extends android.view.InputFilter, which is the
     * class that forwards pass-through events through sendInputEvent. Filters implementing
     * IInputFilter directly are not chainable; they are left untouched and logged.
     */
    private fun canChain(filter: Any): Boolean {
        if (bridge().apiLevel < 101) return false
        var type: Class<*>? = filter.javaClass
        while (type != null) {
            if (type.name == "android.view.InputFilter") return true
            type = type.superclass
        }
        return false
    }

    private fun logFilterOwner(owner: Any, allowed: Boolean, chainable: Boolean) {
        val key = "${owner.javaClass.name}|$allowed|$chainable"
        if (key == lastFilterOwner) return
        lastFilterOwner = key
        log(
            "input filter owner=${owner.javaClass.name} " +
                "chaining=${if (chainable) "on" else "off"} allowed=$allowed",
        )
    }

    private fun logFilterOwnerOnce(message: String) {
        if (lastFilterOwner == message) return
        lastFilterOwner = message
        log(message)
    }

    private fun removeOwnFilter(manager: Any, zones: Int) {
        filterSelfUninstall = true
        runCatching { bridge().callMethod(manager, "setInputFilter", null) }
        filterSelfUninstall = false
        inputFilterProxy = null
        detachFilterHost("config")
        filterChaining.set(false)
        log(
            "input filter removed zones=$zones segments=${gestureSegments.get()} " +
                "observeOnly=${HookWritePolicy.observeOnly}",
        )
    }

    private fun installOwnFilter(manager: Any, zones: Int) {
        if (inputFilterProxy != null) return
        val loader = inputClassLoader ?: return
        val stubClass = runCatching {
            bridge().findClass("android.view.IInputFilter\$Stub", loader)
        }.getOrNull() ?: run {
            log("input filter unavailable: IInputFilter.Stub missing")
            return
        }
        val binder = object : Binder() {
            override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
                return when (code) {
                    TRANSACTION_INSTALL -> {
                        data.enforceInterface(INPUT_FILTER_DESCRIPTOR)
                        attachFilterHost(data.readStrongBinder())
                        true
                    }
                    TRANSACTION_UNINSTALL -> {
                        detachFilterHost("uninstall")
                        true
                    }
                    TRANSACTION_FILTER_EVENT -> {
                        data.enforceInterface(INPUT_FILTER_DESCRIPTOR)
                        val event = data.readTypedObject(InputEvent.CREATOR)
                        val policyFlags = data.readInt()
                        if (event != null) enqueueFilterEvent(event, policyFlags)
                        true
                    }
                    else -> super.onTransact(code, data, reply, flags)
                }
            }
        }
        val proxy = runCatching {
            bridge().callStaticMethod(stubClass, "asInterface", binder)
        }.getOrNull() ?: run {
            log("input filter unavailable: asInterface failed")
            return
        }
        runCatching { bridge().callMethod(manager, "setInputFilter", proxy) }
            .onFailure { log("input filter rejected: ${it.javaClass.simpleName}: ${it.message}") }
            .onSuccess {
                inputFilterProxy = proxy
                // install() is synchronous for a local binder. If the host is unusable, never
                // leave the system with a filter that would swallow every event.
                if (filterSend == null) {
                    filterSelfUninstall = true
                    runCatching { bridge().callMethod(manager, "setInputFilter", null) }
                    filterSelfUninstall = false
                    inputFilterProxy = null
                    detachFilterHost("missing host")
                    log("input filter rolled back: host missing")
                } else {
                    log("input filter installed zones=$zones segments=${gestureSegments.get()}")
                }
            }
    }

    private fun attachFilterHost(hostBinder: IBinder?) {
        val loader = inputClassLoader ?: return
        if (hostBinder == null) {
            log("input filter install without host binder")
            return
        }
        val host = runCatching {
            val stub = bridge().findClass("android.view.IInputFilterHost\$Stub", loader)
            bridge().callStaticMethod(stub, "asInterface", hostBinder)
        }.getOrNull()
        val send = runCatching {
            bridge().findClass("android.view.IInputFilterHost", loader)
                .getMethod("sendInputEvent", InputEvent::class.java, Integer.TYPE)
                .also { it.isAccessible = true }
        }.getOrNull()
        filterHost = host
        filterSend = send
        gestureInputActive = false
        log("input filter host attached=${host != null} send=${send != null}")
    }

    private fun detachFilterHost(reason: String) {
        val hadHost = filterHost != null
        filterHost = null
        filterSend = null
        inputFilterProxy = null
        gestureInputActive = false
        filterEventCount = 0L
        if (hadHost) log("input filter host detached ($reason)")
        // A foreign filter replacing ours calls uninstall() from setInputFilter(). Re-check the
        // owner so the chaining hook turns on without waiting for the next config broadcast. Our
        // own setInputFilter(null) calls set the guard and must not trigger a retry loop.
        if (reason == "uninstall" && !filterSelfUninstall) {
            inputFilterWorker.post { applyInputFilter() }
        }
    }

    private fun enqueueFilterEvent(event: InputEvent, policyFlags: Int) {
        if (!inputFilterWorker.post { handleFilterEvent(event, policyFlags) }) {
            recycleFilterEvent(event)
        }
    }

    /**
     * InputEvent.recycle() is @hide; MotionEvent.recycle() is public and the only one that owns
     * native memory. KeyEvent falls back to reflection and is harmless if unavailable.
     */
    private fun recycleFilterEvent(event: InputEvent) {
        if (event is MotionEvent) {
            runCatching { event.recycle() }
            return
        }
        runCatching { event.javaClass.getMethod("recycle").invoke(event) }
    }

    private fun handleFilterEvent(event: InputEvent, policyFlags: Int) {
        var forwarded = false
        try {
            filterEventCount++
            if (filterEventCount == 1L) {
                val action = (event as? MotionEvent)?.actionMasked ?: -1
                log("input filter first event type=${event.javaClass.simpleName} action=$action")
            }
            val host = filterHost
            val send = filterSend
            if (host == null || send == null) return
            if (!consumeFilterEvent(event)) {
                send.invoke(host, event, policyFlags)
                forwarded = true
            }
        } catch (t: Throwable) {
            // Fail open: a broken decision must not turn into a dead touchscreen.
            if (!forwarded) {
                runCatching { filterSend?.invoke(filterHost, event, policyFlags) }
            }
            logFilterFailure(t)
        } finally {
            recycleFilterEvent(event)
        }
    }

    private fun logFilterFailure(t: Throwable) {
        val now = SystemClock.uptimeMillis()
        if (now - lastFilterErrorAt < FILTER_ERROR_LOG_INTERVAL_MS) return
        lastFilterErrorAt = now
        log("input filter event failed: ${t.javaClass.simpleName}: ${t.message}")
    }

    private fun consumeFilterEvent(event: InputEvent): Boolean {
        val motion = event as? MotionEvent ?: return false
        val zones = gestureZones.get()
        val segments = gestureSegments.get()
        if (zones == 0 && segments == 0) {
            gestureInputActive = false
            return false
        }
        return when (motion.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val displayId = runCatching {
                    (motion.javaClass.getMethod("getDisplayId").invoke(motion) as? Int)
                        ?: Display.DEFAULT_DISPLAY
                }.getOrDefault(Display.DEFAULT_DISPLAY)
                val (width, height) = displaySize(displayId)
                val hit = width > 0 && height > 0 &&
                    GestureZones.hit(
                        zones,
                        segments,
                        motion.rawX / width,
                        motion.rawY / height,
                        edgeFraction = gestureThickness,
                        lengthFraction = gestureLength,
                    )
                gestureInputActive = hit
                logGestureDown(motion, width, height, hit)
                hit
            }
            MotionEvent.ACTION_MOVE, MotionEvent.ACTION_POINTER_DOWN,
            MotionEvent.ACTION_POINTER_UP -> gestureInputActive
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val active = gestureInputActive
                gestureInputActive = false
                active
            }
            else -> false
        }
    }

    private fun displaySize(displayId: Int = Display.DEFAULT_DISPLAY): Pair<Int, Int> {
        val context = systemContext
        val displayManager = context?.getSystemService(DisplayManager::class.java)
        val display = displayManager?.getDisplay(displayId)
            ?: displayManager?.getDisplay(Display.DEFAULT_DISPLAY)
        if (display != null) {
            val point = Point()
            display.getRealSize(point)
            if (point.x > 0 && point.y > 0) return point.x to point.y
        }
        val metrics = context?.resources?.displayMetrics
        return (metrics?.widthPixels ?: 0) to (metrics?.heightPixels ?: 0)
    }

    private fun logGestureDown(event: MotionEvent, width: Int, height: Int, hit: Boolean) {
        val now = SystemClock.uptimeMillis()
        if (now - lastGestureLogAt < 1_000) return
        lastGestureLogAt = now
        android.util.Log.i(
            "FlowGlass/SystemHook",
            "input down raw=${event.rawX},${event.rawY} size=${width}x$height " +
                "normalized=${if (width > 0) event.rawX / width else -1f}," +
                "${if (height > 0) event.rawY / height else -1f} " +
                "zones=${gestureZones.get()} segments=${gestureSegments.get()} " +
                "thickness=$gestureThickness length=$gestureLength hit=$hit",
        )
    }

    private fun backNavHook(candidate: HookSpec): ObserveCallback =
        ObserveCallback { _, args, _ ->
            safe("back navigation event ${candidate.label}") {
                observeBackNavigation(candidate, args)
            }
        }

    private fun observeBackNavigation(candidate: HookSpec, args: Array<Any?>) {
        if (!canEmit(SystemHookFamily.BACK_NAV)) return
        when (candidate.source) {
            HookEventSource.BACK_NAV_START ->
                emit(SystemHookFamily.BACK_NAV, SystemHookProtocol.EVENT_BACK_NAV_START, null)
            HookEventSource.BACK_NAV_DONE -> {
                // AOSP 14: onBackNavigationDone(Bundle result, int backType); ColorOS merges it
                // into lambda$startBackNavigation$1. TriggerBack lives inside the Bundle.
                val bundle = args.filterIsInstance<android.os.Bundle>().firstOrNull()
                val triggered = bundle?.getBoolean("TriggerBack")
                val backType = args.firstOrNull { it is Number }?.let { (it as Number).toInt() }
                val payload = "${triggered?.toString().orEmpty()}|${backType?.toString().orEmpty()}"
                emit(
                    SystemHookFamily.BACK_NAV,
                    SystemHookProtocol.EVENT_BACK_NAV_DONE,
                    null,
                    payload = payload.takeIf { it != "|" },
                )
            }
            else -> Unit
        }
    }

    private fun shortcutHook(candidate: HookSpec): ObserveCallback =
        ObserveCallback { _, args, _ ->
            safe("shortcut event ${candidate.label}") {
                observeShortcut(candidate, args)
            }
        }

    /**
     * LauncherAppsService$LauncherAppsImpl uses
     * (callingPackage, packageName, featureId, shortcutId, ...) on AOSP 14. ShortcutService on
     * older/ROM builds uses (packageName, shortcutId, ...). The fallback keeps the event useful
     * when a ROM reorders the overload.
     */
    private fun observeShortcut(candidate: HookSpec, args: Array<Any?>) {
        if (!canEmit(SystemHookFamily.SHORTCUT)) return
        val strings = args.mapNotNull { it as? String }
        val packages = strings.filter { HookIdentityReader.isValidPackage(it) }
        val launcherStyle = candidate.label.startsWith("launcherApps")
        val packageName: String
        val shortcutId: String
        if (launcherStyle) {
            packageName = strings.getOrNull(1)?.takeIf { HookIdentityReader.isValidPackage(it) }
                ?: packages.getOrNull(1) ?: packages.firstOrNull() ?: return
            shortcutId = strings.getOrNull(3) ?: strings.getOrNull(1) ?: return
        } else {
            packageName = strings.firstOrNull()?.takeIf { HookIdentityReader.isValidPackage(it) }
                ?: packages.firstOrNull() ?: return
            shortcutId = strings.getOrNull(1) ?: return
        }
        if (shortcutId.isBlank()) return
        val userId = args.asSequence().mapNotNull { (it as? Number)?.toInt() }
            .firstOrNull { it in 0..999_999 } ?: 0
        val identity = HookIdentityReader.of(packageName, userId) ?: return
        emit(
            SystemHookFamily.SHORTCUT,
            SystemHookProtocol.EVENT_SHORTCUT_STARTED,
            identity,
            payload = shortcutId,
        )
    }

    private fun observeProcess(
        candidate: HookSpec,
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
        if (!watchAllProcess.get() && !isWatched(identity)) {
            logSkip(candidate, "package/user not subscribed")
            return
        }
        if (!dedupeProcess(identity, candidate.kind)) return
        emit(candidate.family, candidate.kind, identity)
    }

    private fun observeKeyguard(
        candidate: HookSpec,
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
        candidate: HookSpec,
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
        candidate: HookSpec,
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

    private fun emit(
        family: SystemHookFamily,
        kind: String,
        identity: HookIdentity?,
        activityClass: String? = null,
        payload: String? = null,
    ) {
        if (!canEmit(family)) return
        dispatcher.enqueue(
            HookEvent(
                family = family,
                kind = kind,
                packageName = identity?.packageName,
                userId = identity?.userId,
                atEpochMs = System.currentTimeMillis(),
                activityClass = activityClass,
                payload = payload,
            )
        )
    }

    private fun canEmit(family: SystemHookFamily): Boolean =
        enabled.get() && (subscribedFamilies.get() and family.mask) != 0

    private fun isWatched(identity: HookIdentity): Boolean =
        watchedKeys.get().contains(identity.key)

    private fun dedupeProcess(identity: HookIdentity, kind: String): Boolean {
        val key = "${identity.key}:$kind"
        val now = SystemClock.elapsedRealtime()
        val previous = lastProcessEvent.put(key, now) ?: return true
        if (now - previous < PROCESS_DEDUPE_MS) return false
        return true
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

    private fun logSkip(candidate: HookSpec, reason: String) {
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
        event.activityClass?.let {
            intent.putExtra(SystemHookProtocol.EXTRA_ACTIVITY_CLASS, it)
        }
        event.shortcutId?.let {
            intent.putExtra(SystemHookProtocol.EXTRA_SHORTCUT_ID, it)
        }
        event.payload?.let {
            intent.putExtra(SystemHookProtocol.EXTRA_PAYLOAD, it)
        }
        event.text?.let { intent.putExtra(SystemHookProtocol.EXTRA_CLIP_TEXT, it) }
        event.mimeType?.let { intent.putExtra(SystemHookProtocol.EXTRA_CLIP_MIME, it) }
        event.label?.let { intent.putExtra(SystemHookProtocol.EXTRA_CLIP_LABEL, it) }
        event.clipOriginalLength?.let {
            intent.putExtra(SystemHookProtocol.EXTRA_CLIP_ORIGINAL_LENGTH, it)
            intent.putExtra(SystemHookProtocol.EXTRA_CLIP_TRUNCATED, event.clipTruncated)
        }
        event.keyCode?.let { intent.putExtra(SystemHookProtocol.EXTRA_KEY_CODE, it) }
        event.keyCode2?.let { intent.putExtra(SystemHookProtocol.EXTRA_KEY_CODE2, it) }
        event.gesture?.let { intent.putExtra(SystemHookProtocol.EXTRA_KEY_GESTURE, it) }
        if (event.pressTimes > 0) {
            intent.putExtra(SystemHookProtocol.EXTRA_KEY_PRESS, event.pressTimes)
        }
        context.sendToAppProcess(intent)
    }

    /**
     * Tell the app that the system hook is present. This is sent even when the switch is off, so
     * the app can distinguish "hook never loaded" from "loaded but disabled". The app replies
     * with its persisted state and an acknowledgement flag.
     */
    private fun sendLoaded(context: Context?) {
        val ctx = context ?: return
        val key = "loaded:${installedHooks()}:${availableFamilyMask()}"
        if (!loadedLimiter.allow(key, SystemClock.elapsedRealtime())) return
        safe("send loaded") {
            ctx.sendToAppProcess(
                Intent(SystemHookProtocol.ACTION_LOADED)
                    .setClassName(SystemHookProtocol.APP_PACKAGE, SystemHookProtocol.SYSTEM_RECEIVER)
                    .putExtra(SystemHookProtocol.EXTRA_HOOKS, installedHooks())
                    .putExtra(SystemHookProtocol.EXTRA_AVAILABLE_FAMILIES, availableFamilyMask())
                    .putExtra(SystemHookProtocol.EXTRA_CANDIDATE_REPORT, candidateReport())
                    .putExtra(SystemHookProtocol.EXTRA_BRIDGE_TYPE, bridgeTypeName())
            )
        }
    }

    private val stateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            safe("state receiver") {
                val action = intent?.action
                // Any app -> hook message proves the app process is alive right now. The heartbeat
                // uses this to avoid waking a frozen background app for a signal nobody reads.
                lastAppContactAt = SystemClock.elapsedRealtime()
                if (action == SystemHookProtocol.ACTION_WATCH) {
                    if (enabled.get()) startHeartbeat(systemContext)
                    return@safe
                }
                if (action == SystemHookProtocol.ACTION_RULES_UPDATED) {
                    // Prefer the inline snapshot: an API 101 hook may not be able to read the
                    // module's normal SharedPreferences group. Fall back to the preferences
                    // channel for old apps and for snapshots above the broadcast cap.
                    val inline = intent.getStringExtra(SystemHookProtocol.EXTRA_RULES_JSON)
                    @Suppress("DEPRECATION")
                    val rawVersion = intent.extras?.get(SystemHookProtocol.EXTRA_RULES_VERSION)
                    val inlineVersion = when (rawVersion) {
                        is Long -> rawVersion
                        is Int -> rawVersion.toLong()
                        is String -> rawVersion.toLongOrNull() ?: -1L
                        else -> -1L
                    }
                    val appliedInline = inline != null && inlineVersion >= 0L && ruleSnapshots.refresh(
                        mapOf(
                            SystemRuleSnapshotCodec.KEY_JSON to inline,
                            SystemRuleSnapshotCodec.KEY_HASH to
                                intent.getStringExtra(SystemHookProtocol.EXTRA_RULES_HASH).orEmpty(),
                            SystemRuleSnapshotCodec.KEY_VERSION to inlineVersion.toString(),
                        ),
                        ::log,
                    )
                    if (appliedInline || (inline != null && inlineVersion >= 0L && ruleSnapshots.version >= inlineVersion)) {
                        sendRuntimeStatus()
                    } else {
                        refreshRuleSnapshot()
                    }
                    return@safe
                }
                if (action == SystemHookProtocol.ACTION_RETIRE) {
                    val ids = intent.getStringArrayExtra(SystemHookProtocol.EXTRA_RULE_IDS)
                        ?.toSet().orEmpty()
                    ruleSnapshots.retire(ids, ::log)
                    sendRuntimeStatus()
                    return@safe
                }
                if (action != SystemHookProtocol.ACTION_STATE &&
                    action != SystemHookProtocol.ACTION_CONFIG
                ) return@safe
                val now = SystemClock.elapsedRealtime()
                val enabledValue = intent.getBooleanExtra(SystemHookProtocol.EXTRA_ENABLED, false)
                val families = intent.getIntExtra(
                    SystemHookProtocol.EXTRA_FAMILIES,
                    SystemHookFamily.defaultMask,
                ) and knownFamilyMask()
                // Older apps do not send the split. Treating their whole mask as trigger-owned is
                // the safe direction: it keeps the heartbeat running instead of going silent.
                val ruleFamilies = intent.getIntExtra(
                    SystemHookProtocol.EXTRA_TRIGGER_FAMILIES,
                    families,
                ) and knownFamilyMask()
                val watched = parseWatched(intent.getStringExtra(SystemHookProtocol.EXTRA_WATCHED))
                val watchAll = intent.getBooleanExtra(
                    SystemHookProtocol.EXTRA_WATCH_ALL_PROCESS,
                    false,
                )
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
                val gestureZoneMask = intent.getIntExtra(SystemHookProtocol.EXTRA_GESTURE_ZONES, 0)
                val gestureSegmentMask = intent.getIntExtra(SystemHookProtocol.EXTRA_GESTURE_SEGMENTS, 0)
                val gestureThicknessValue = intent.getFloatExtra(
                    SystemHookProtocol.EXTRA_GESTURE_THICKNESS,
                    0.06f,
                ).coerceIn(0.02f, 0.15f)
                val gestureLengthValue = intent.getFloatExtra(
                    SystemHookProtocol.EXTRA_GESTURE_LENGTH,
                    1f,
                ).coerceIn(0.25f, 1f)
                val appKnowsLoaded = intent.getBooleanExtra(
                    SystemHookProtocol.EXTRA_APP_KNOWS_LOADED,
                    false,
                )
                val stateKey = "$enabledValue|$families|$ruleFamilies|${watched.sorted().joinToString(",")}|" +
                    "${keys.entries.joinToString(",") { "${it.key}:${it.value}" }}|" +
                    "$longPressMs|$multiPressMs|$gestureZoneMask|$gestureSegmentMask|" +
                    "$gestureThicknessValue|$gestureLengthValue|$appKnowsLoaded|$watchAll"
                val changed = stateGate.allow(stateKey)
                if (changed) {
                    enabled.set(enabledValue)
                    if (enabledValue) lastKeyguard.set(null)
                    subscribedFamilies.set(families)
                    triggerFamilies.set(ruleFamilies)
                    watchedKeys.set(watched)
                    watchAllProcess.set(watchAll)
                    subscribedKeys.set(keys)
                    keyLongPressMs.set(longPressMs)
                    keyMultiPressMs.set(multiPressMs)
                    gestureZones.set(gestureZoneMask)
                    gestureSegments.set(gestureSegmentMask)
                    gestureThickness = gestureThicknessValue
                    gestureLength = gestureLengthValue
                    scheduleInputFilterUpdate()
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
            if (prefs[SystemRuleSnapshotCodec.KEY_JSON] == null) {
                // A classic hook reads the module's prefs file; a modern one reads the framework
                // remote group. An empty read means the publisher did not reach this store, not
                // that the user has no rules.
                log("system-runtime prefs empty (keys=${prefs.size})")
            }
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
            context.sendToAppProcess(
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

    private fun candidateReport(): String =
        SystemHookProtocol.encodeCandidateCounts(candidateHookCounts)

    /** API 101+ bridges are the modern inline-snapshot contract; older bridges are Classic. */
    private fun bridgeTypeName(): String {
        val active = bridge ?: return SystemHookProtocol.BRIDGE_CLASSIC
        return if (active.apiLevel >= 101) {
            SystemHookProtocol.BRIDGE_API102
        } else {
            SystemHookProtocol.BRIDGE_CLASSIC
        }
    }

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
        // Vector 会吞掉模块 logger 的 INFO 行；镜像到 logcat 才能现场取证（hook inventory 等）。
        runCatching { android.util.Log.i("FlowGlass/SystemHook", message) }
    }

    private fun startHeartbeat(context: Context?) {
        if (context == null || !enabled.get() || !heartbeatNeeded()) {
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
                    if (!enabled.get() || !heartbeatNeeded()) {
                        synchronized(heartbeatLock) {
                            if (heartbeat === this) heartbeat = null
                        }
                        return
                    }
                    safe("heartbeat") { sendHeartbeat(context) }
                    if (enabled.get() && heartbeatNeeded()) handler.postDelayed(this, HEARTBEAT_MS)
                    else synchronized(heartbeatLock) { if (heartbeat === this) heartbeat = null }
                }
            }
            heartbeat = task
            safe("schedule heartbeat") { handler.post(task) }
        }
    }

    /**
     * Liveness is only useful to an app that is actually looking at it (settings screen open) or
     * that runs rules consuming system events. With no rules and no visible screen the heartbeat
     * used to wake a frozen background app every 20 s for nothing; after this window it stops and
     * an ACTION_WATCH/STATE/CONFIG from the app starts it again.
     */
    private fun heartbeatNeeded(): Boolean =
        enabled.get() &&
            (triggerFamilies.get() != 0 ||
                ruleSnapshots.currentRules.isNotEmpty() ||
                SystemClock.elapsedRealtime() - lastAppContactAt <= APP_CONTACT_WINDOW_MS)

    private fun sendHeartbeat(context: Context) {
        context.sendToAppProcess(
            Intent(SystemHookProtocol.ACTION_HEARTBEAT)
                .setClassName(SystemHookProtocol.APP_PACKAGE, SystemHookProtocol.SYSTEM_RECEIVER)
                .putExtra(SystemHookProtocol.EXTRA_HOOKS, installedHooks())
                .putExtra(SystemHookProtocol.EXTRA_AVAILABLE_FAMILIES, availableFamilyMask())
                .putExtra(SystemHookProtocol.EXTRA_CANDIDATE_REPORT, candidateReport())
                .putExtra(SystemHookProtocol.EXTRA_BRIDGE_TYPE, bridgeTypeName())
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
    /** How long an app contact keeps the heartbeat alive while nothing else needs it. */
    private const val APP_CONTACT_WINDOW_MS = 90_000L
    private const val STATE_LOG_MIN_INTERVAL_MS = 2_000L
    private const val LOADED_MIN_INTERVAL_MS = 2_000L
    private const val EVENT_QUEUE_CAPACITY = 32
    private const val PROCESS_DEDUPE_MS = 750L
    private const val MAX_WATCHED = 128
}

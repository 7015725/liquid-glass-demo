package com.flowglass.demo.system.trigger

import android.app.AlarmManager
import android.app.NotificationManager
import android.app.PendingIntent
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.location.LocationManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.os.UserManager
import android.provider.Settings
import android.util.Log
import androidx.compose.runtime.snapshotFlow
import com.flowglass.demo.system.SystemHookSettings
import com.flowglass.demo.system.SystemUiSettings
import com.flowglass.demo.system.Perms
import com.flowglass.demo.system.exec.ConditionFileAccess
import com.flowglass.demo.system.exec.ExecutionRuntime
import com.flowglass.demo.system.log.LogSettings
import com.flowglass.demo.system.log.recordDiagnostic
import com.flowglass.demo.system.SystemRulePublisher
import com.flowglass.demo.ui.AppRuntime
import com.flowglass.demo.ui.AppState
import com.flowglass.demo.ui.Cmd
import com.flowglass.demo.ui.snapshot
import com.flowglass.demo.xposed.ModuleStatus
import com.flowglass.demo.xposed.SystemHookFamily
import com.flowglass.demo.xposed.method.MethodHookEventSink
import com.flowglass.engine.log.TraceKind
import com.flowglass.engine.log.TraceLevel
import com.flowglass.engine.log.TraceStatus
import com.flowglass.engine.methodhook.AppMethodCall
import com.flowglass.engine.methodhook.MethodHookVariables
import com.flowglass.engine.Clock
import com.flowglass.engine.ExecutionLayer
import com.flowglass.engine.trigger.TriggerBinding
import com.flowglass.engine.trigger.TriggerDispatcher
import com.flowglass.engine.trigger.TriggerEnvironment
import com.flowglass.engine.trigger.TriggerEvent
import com.flowglass.engine.trigger.TriggerExecutor
import com.flowglass.engine.trigger.TriggerKinds
import com.flowglass.engine.trigger.NetworkType
import com.flowglass.engine.trigger.TriggerPlan
import com.flowglass.engine.trigger.TriggerRule
import com.flowglass.engine.trigger.TriggerMatcher
import com.flowglass.engine.trigger.TriggerSkipRecorder
import com.flowglass.engine.trigger.TriggerSource
import com.flowglass.engine.trigger.TriggerSourceRegistry
import com.flowglass.engine.trigger.TriggerTypes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import java.time.Duration
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import kotlin.random.Random

internal data class TriggerInput(
    val running: Boolean,
    val rules: List<TriggerRule>,
    val permissionsEpoch: Int,
    /**
     * Hash of the system projection (actions, parameters, execution side, enabled). TriggerRule
     * deliberately carries only triggers/conditions, so without this an action-only edit never
     * emits from snapshotFlow and the hook keeps the old rule until reboot.
     */
    val systemRevision: Int = 0,
)

private fun AppState.triggerInput(): TriggerInput {
    // A rule with no action can only produce a SKIPPED run; keep it out of the listening set so
    // the engine does not wake the executor (and the UI does not show a phantom "running" state).
    val runnable = autoCmds.filter { it.actions.isNotEmpty() }
    val entries = runnable.mapNotNull { cmd ->
        runCatching { cmd.toSystemRuleEntry() }.getOrNull()
    }
    val quitRules = (autoCmds + oneTaps).mapNotNull { it.toQuitTriggerRule() }
    return TriggerInput(
        running = running,
        rules = runnable.map(Cmd::toTriggerRule) + quitRules,
        permissionsEpoch = permissionsEpoch,
        systemRevision = entries.hashCode(),
    )
}

internal class AndroidTriggerEnvironment(
    private val context: Context,
    private val persisted: (String) -> Map<String, Any?> = { emptyMap() },
    ruleEnabledLookup: ((String) -> Boolean?)? = null,
    private val provider: com.flowglass.demo.system.exec.AndroidConditionProvider =
        com.flowglass.demo.system.exec.AndroidConditionProvider(context, ruleEnabledLookup),
) : TriggerEnvironment, com.flowglass.engine.ConditionEnvironment by provider {
    override fun fileExists(path: String): Boolean? = provider.fileExists(path, null)

    override fun fileExists(path: String, layer: com.flowglass.engine.ExecutionLayer?): Boolean? =
        provider.fileExists(path, layer)

    override fun persistedVariables(ruleId: String): Map<String, Any?> = persisted(ruleId)

    override fun clockEpoch(): Long = com.flowglass.demo.system.ClockEpoch.observe(context)
}

internal fun canScheduleExactAlarms(context: Context): Boolean =
    Build.VERSION.SDK_INT < 31 ||
        context.getSystemService(AlarmManager::class.java)?.canScheduleExactAlarms() == true

/**
 * Owns everything that must live as long as the foreground service: the bounded event mailbox,
 * the reference-counted receiver set, the alarms and the dispatcher.
 */
internal class TriggerHost(
    private val context: Context,
    private val state: AppState,
    private val scope: CoroutineScope,
    private val onStatus: (listeningRules: Int, sources: Int) -> Unit,
    private val onShouldStop: () -> Unit,
    alarmClock: () -> Long = System::currentTimeMillis,
) {
    private val environment = AndroidTriggerEnvironment(
        context = context,
        persisted = { ruleId -> state.persistedVariablesFor(ruleId) },
        ruleEnabledLookup = { name ->
            state.autoCmds.firstOrNull {
                it.title == name ||
                    com.flowglass.engine.LegacyCommandMigration.uuidForLegacyId(it.id) == name
            }?.enabled
        },
    )

    /**
     * Producers on binder, broadcast and sensor threads append to one bounded queue; a single
     * drain job runs on the serial worker. Launching one coroutine per event into the executor's
     * unbounded task queue bypassed every downstream limit, so the old 64-slot flow never bounded
     * a real backlog. Control commands have their own queue and are always drained first.
     */
    private val mailboxLock = Any()
    private val inbox = ArrayDeque<TriggerEvent>()
    private val controlCommands = ArrayDeque<() -> Unit>()
    private val uiDedupeLock = Any()
    private val lastUiEvents = HashMap<String, Pair<Long, TriggerSource>>()
    private var drainScheduled = false // Guarded by mailboxLock, including across worker yields.
    private val engine = ExecutionRuntime.engine(context)
    private val executor = object : TriggerExecutor {
        override fun isRunning(rule: TriggerRule): Boolean = state.activeExecutionCount(rule.cmdId) > 0

        override fun activeCount(rule: TriggerRule): Int = state.activeExecutionCount(rule.cmdId)

        override fun cancel(rule: TriggerRule) = state.cancelExecution(rule.cmdId)

        override fun execute(
            rule: TriggerRule,
            binding: TriggerBinding,
            reason: String,
            variables: Map<String, Any?>,
            readOnlyNames: Set<String>,
        ): Boolean = executeInternal(rule, binding, reason, variables, readOnlyNames, "")

        override fun executeTraced(
            rule: TriggerRule,
            binding: TriggerBinding,
            reason: String,
            variables: Map<String, Any?>,
            readOnlyNames: Set<String>,
            traceId: String,
        ): Boolean = executeInternal(rule, binding, reason, variables, readOnlyNames, traceId)

        private fun executeInternal(
            rule: TriggerRule,
            binding: TriggerBinding,
            reason: String,
            variables: Map<String, Any?>,
            readOnlyNames: Set<String>,
            traceId: String,
        ): Boolean {
            val cmd = state.find(rule.cmdId) ?: return false
            if (rule.isQuitRule) {
                return state.triggerQuit(
                    cmd = cmd,
                    scope = scope,
                    reason = "退出指令 · $reason",
                    variables = variables,
                    readOnlyNames = readOnlyNames,
                    traceId = traceId.ifBlank { null },
                )
            }
            val job = state.executeWithPolicy(
                cmd,
                scope,
                reason,
                variables,
                rule.runMode,
                readOnlyNames,
                traceId.ifBlank { null },
            ) ?: return false
            job.invokeOnCompletion {
                // The engine completes on its own dispatcher; the completion mutates the dispatcher
                // queue and the execution maps, so it belongs to the same serial worker as events.
                TriggerWorker.scope.launch {
                    dispatcher.onRunFinished(rule)
                    withContext(Dispatchers.Main.immediate) {
                        AppRuntime.of(context).requestSave { state.snapshot() }
                    }
                }
            }
            return true
        }
    }
    private val dispatcher: TriggerDispatcher = TriggerDispatcher(
        clock = Clock { System.currentTimeMillis() },
        environment = environment,
        executor = executor,
        skipRecorder = TriggerSkipRecorder { rule, reason, detail, _ ->
            TriggerWorker.scope.launch {
                state.recordSkippedRun(rule.cmdId, reason, detail)
                AppRuntime.of(context).requestSave { state.snapshot() }
            }
        },
        trace = AppRuntime.of(context).logStore,
        includeRawEvents = { LogSettings(context).includeRawEvents },
        // Debounce and ALL windows use event occurrence time (atEpochMs); this monotonic clock
        // only throttles skip logs, so a wall-clock correction cannot hide a repeated skip.
        uptime = Clock { android.os.SystemClock.elapsedRealtime() },
    )
    private val sourceRegistry = TriggerSourceRegistry({ installSource(it) }, ::uninstallSource)
    private fun traceSource(
        source: TriggerSource,
        status: TraceStatus,
        message: String,
        error: Throwable? = null,
        detail: String = "",
    ) {
        val level = when {
            error != null || status == TraceStatus.FAILURE -> TraceLevel.ERROR
            status == TraceStatus.SKIPPED -> TraceLevel.WARN
            else -> TraceLevel.INFO
        }
        AppRuntime.of(context).logStore.recordDiagnostic(
            kind = TraceKind.SOURCE,
            status = status,
            source = source.name,
            message = message,
            detail = detail,
            level = level,
            error = error,
        )
    }
    private val alarms = AlarmScheduler(context, clock = alarmClock)
    /** Repairs one-shot schedules whose TIME event was evicted before the worker saw it. */
    private val alarmRecovery = EvictedAlarms(context)
    private val alarmClockReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != Intent.ACTION_TIME_CHANGED && intent.action != Intent.ACTION_TIMEZONE_CHANGED) return
            val session = generation.get()
            postControl(session) {
                if (started && generation.get() == session) {
                    syncAlarms(lastRules, canScheduleExactAlarms(context), force = true)
                }
            }
        }
    }
    private val wifiWatcher = WifiWatcher(context, scope, ::emitEvent)
    private val bluetoothWatcher = BluetoothWatcher(context, ::emitEvent)
    private val headsetWatcher = HeadsetWatcher(context, ::emitEvent)
    private val locationWatcher = LocationWatcher(context, ::emitEvent)
    private val appWatcher = AppForegroundWatcher(context, scope, ::emitEvent)
    private val rootAppWatcher = RootForegroundWatcher(context, scope, ::emitEvent)
    private val systemBroadcastSource = SystemBroadcastSource(context, scope, ::emit) { lastRules }
    private val httpTriggerServer = HttpTriggerServer(context, scope, ::emit, { lastRules }) { message, error ->
        traceSource(TriggerSource.HTTP, TraceStatus.FAILURE, message, error)
    }
    private val phoneStateSource = PhoneStateSource(context, ::emit)
    private val calendarWatcher = CalendarWatcher(context, ::emit)
    private val mediaTrackSource = MediaTrackSource(context, ::emit)
    private val windowFocusWatcher = WindowFocusWatcher(context, ::emitEvent)
    private val screenNodeWatcher = ScreenNodeWatcher(context, ::emitEvent)
    private val uiClickWatcher = UiClickWatcher(context, ::emitEvent)
    private val browserUrlWatcher = BrowserUrlWatcher(context, ::emitEvent)
    private val imeVisibilityWatcher = ImeVisibilityWatcher(::emitEvent)
    private val logcatSource = LogcatSource(scope, ::emitEvent)
    private val rootInputSource = RootInputSource(context, scope, ::emitEvent)
    private val notificationListener: (NotificationInfo) -> Unit = { info ->
        // A clone and the main app share a package; the persisted app identity includes the
        // profile so a notification rule cannot fire for the wrong clone.
        val identity = if (info.userId == 0) info.app else "${info.app}@${info.userId}"
        val kind = when {
            info.removed -> TriggerKinds.NOTIFICATION_REMOVED
            info.updated -> TriggerKinds.NOTIFICATION_UPDATED
            else -> TriggerKinds.NOTIFICATION
        }
        emitEvent(
            kind,
            TriggerSource.NOTIFICATION,
            mapOf(
                "notification.app" to identity,
                "notification.user" to info.userId.toString(),
                "notification.title" to info.title,
                "notification.text" to info.text,
                "notification.subtext" to info.subtext,
                "notification.category" to info.category,
                "notification.channel" to info.channel,
                "notification.ongoing" to info.ongoing.toString(),
                "notification.updated" to info.updated.toString(),
            ),
        )
    }
    private var collectJob: Job? = null
    private var snapshotJob: Job? = null
    private var startupGraceJob: Job? = null
    @Volatile private var hostStartedAtMs: Long = 0L
    @Volatile private var started = false
    @Volatile private var collectorReady = false
    /** Test/diagnostic signals for the snapshotFlow collector; never used for behaviour. */
    @Volatile private var snapshotJobStarted = false
    private val snapshotEmits = java.util.concurrent.atomic.AtomicInteger(0)
    @Volatile private var snapshotLastEnabled = -1
    /** True until the first user unlock after boot; reset from UserManager when the host starts. */
    private var firstUnlockPending = false
    /** Bumped when a session starts or a teardown is queued, so a stale teardown cannot apply. */
    private val generation = java.util.concurrent.atomic.AtomicInteger(0)
    @Volatile private var pendingCancelAlarms = false
    private var alarmSignature: String? = null
    @Volatile private var lastRules: List<TriggerRule> = emptyList()
    private val cornerPriority = CornerPriorityGate()
    /** Previous foreground app; used to give “任意应用离开前台” the app that actually left. */
    private var lastForegroundApp: String? = null
    private var lastBlockedSources: Set<TriggerSource> = emptySet()
    // Only the worker changes the selected layer. The small lock coalesces notifications from
    // broadcasts, settings and the module binder before they wake the worker.
    private var appForegroundLayer: ExecutionLayer? = null
    private val hookReadinessLock = Any()
    private var lastReconciledHookReady: Boolean? = null
    private var pendingHookRefresh: Int? = null

    /** Routes a verified target-process event into the normal trigger dispatcher. */
    private val methodHookSink: (String, Map<String, String>) -> Unit = { hookId, variables ->
        // The Binder callback arrives on a binder thread; emit() hands it to the serial worker.
        emit(
            TriggerEvent(
                kind = TriggerKinds.METHOD_CALL,
                source = TriggerSource.METHOD_HOOK,
                atEpochMs = System.currentTimeMillis(),
                data = AppMethodCall.eventData(
                    packageName = variables[MethodHookVariables.APP].orEmpty(),
                    userId = variables[MethodHookVariables.USER]?.toIntOrNull() ?: 0,
                    className = variables[MethodHookVariables.METHOD]
                        ?.substringBeforeLast('#').orEmpty(),
                    methodName = variables[MethodHookVariables.METHOD]
                        ?.substringAfterLast('#').orEmpty(),
                    signature = variables[MethodHookVariables.SIGNATURE].orEmpty(),
                ).let { data ->
                    // The matcher compares the actual parameter types, not the display string.
                    data + ("method.parameterTypes" to variables[MethodHookVariables.SIGNATURE]
                        ?.substringAfter('(', "")
                        ?.substringBeforeLast(')', "")
                        .orEmpty()) + ("hook.id" to hookId)
                },
                methodHookVariables = variables,
            ),
        )
    }

    /** True while the host owns listeners and the event collector. */
    val isRunning: Boolean get() = started

    /** Test-only signals for the snapshotFlow collector; see TriggerHostThreadingTest. */
    internal val snapshotCollectorStarted: Boolean get() = snapshotJobStarted
    internal val snapshotEmitCount: Int get() = snapshotEmits.get()
    internal val snapshotLastEnabledCount: Int get() = snapshotLastEnabled
    internal fun snapshotDiagnostics(): String {
        val worker = Thread.getAllStackTraces().entries
            .firstOrNull { it.key.name == TriggerWorker.THREAD_NAME }
        val frames = worker?.value?.take(10)
            ?.joinToString(" | ") { "${it.className}.${it.methodName}:${it.lineNumber}" }
            .orEmpty()
        return "gen=${generation.get()}, started=$snapshotJobStarted, emits=${snapshotEmits.get()}, " +
            "lastEnabled=$snapshotLastEnabled, jobActive=${snapshotJob?.isActive}, " +
            "worker=${worker?.key?.state ?: "none"}, stack=$frames"
    }

    fun start() {
        if (started) return
        started = true
        hostStartedAtMs = android.os.SystemClock.elapsedRealtime()
        firstUnlockPending = runCatching {
            context.getSystemService(UserManager::class.java)?.isUserUnlocked == false
        }.getOrDefault(false)
        MethodHookEventSink.listener = methodHookSink
        // Seed the rule set before any event is dispatched; a boot/alarm start otherwise races
        // the first snapshotFlow emission and drops the event against an empty rule list.
        val initial = state.triggerInput()
        lastRules = eligibleRules(initial.rules)
        val session = generation.incrementAndGet()
        if (pendingCancelAlarms) {
            // A start can overtake the teardown that was supposed to cancel the old schedule.
            // Drop the signature so the reconcile below performs a full sync instead of returning
            // early, and let the sync replace the cancelled alarms.
            pendingCancelAlarms = false
            alarmSignature = null
        }
        collectJob = TriggerWorker.scope.launch {
            if (!started || generation.get() != session) return@launch
            // Publish before the first reconcile: ownership must follow the snapshot the hook
            // accepted, otherwise a cold start can register an app-only key plan and never
            // re-check it until the next rule edit.
            SystemRulePublisher.publish(context, state)
            // Reconcile on the worker that will evaluate events: a blocking file condition inside a
            // rule must never stall the UI, and the dispatcher queue has exactly one owner.
            reconcile(initial)
            if (!started || generation.get() != session) return@launch
            val opened = synchronized(mailboxLock) {
                if (!started || generation.get() != session) {
                    false
                } else {
                    collectorReady = true
                    scheduleDrainLocked()
                    true
                }
            }
            if (!opened) return@launch
        }
        TriggerWorker.scope.launch {
            snapshotJobStarted = true
            snapshotFlow { state.triggerInput() }.collect { input ->
                // Counted before the generation guard and before postControl: the counter is the
                // observable "this emission happened after commitSubscriptionChanges()" point that
                // TriggerHostThreadingTest synchronises on. Moving it later would silently reopen
                // the read->subscribe race.
                snapshotEmits.incrementAndGet()
                snapshotLastEnabled = input.rules.count { it.enabled }
                if (generation.get() != session) return@collect
                // Rule changes are control commands: they jump ahead of queued ordinary events.
                postControl(session) {
                    // Publish first: ownership below must follow the snapshot the hook accepted,
                    // not the live projection (a rejected write must not hand over a rule twice).
                    SystemRulePublisher.publish(context, state)
                    lastRules = eligibleRules(input.rules)
                    reconcile(input)
                }
            }
        }.also { snapshotJob = it }
    }

    private fun handle(event: TriggerEvent) {
        // A corner start is emitted as a corner event followed by an edge event. If a corner
        // rule actually handled the gesture, the edge rule for the same physical swipe must not
        // also run; if no corner rule matched, the edge rule keeps working.
        if (cornerPriority.claims(event)) return
        val resolved = withForegroundHistory(event)
        alarmRecovery.forget(resolved.alarmTargetKey())
        val outcome = dispatcher.dispatch(resolved, lastRules)
        cornerPriority.record(
            resolved,
            outcome.executions.isNotEmpty() || outcome.queued > 0,
        )
        if (outcome.dropped > 0) TriggerStatus.droppedEvents += outcome.dropped
        if (resolved.kind == TriggerKinds.TIME) {
            // A one-shot alarm must arm its next occurrence after this run. Only re-arm the
            // binding that fired: re-syncing every alarm at the same minute could cancel a
            // sibling alarm whose broadcast has not arrived yet.
            val target = resolved.targetRuleId?.let { ruleId ->
                TriggerPlan.timeBindings(lastRules).firstOrNull { binding ->
                    binding.rule.id == ruleId &&
                        (resolved.targetTriggerIndex == null || binding.triggerIndex == resolved.targetTriggerIndex)
                }
            }
            if (target != null) alarms.scheduleNext(target, canScheduleExactAlarms(context))
            else syncAlarms(lastRules, canScheduleExactAlarms(context), force = true)
        }
        if (outcome.executions.isNotEmpty() || outcome.skips.isNotEmpty()) {
            AppRuntime.of(context).requestSave { state.snapshot() }
        }
    }

    /**
     * Foreground events only name the new app. “任意应用离开前台” needs the previous app, so the
     * dispatcher input is enriched once here; the original event stays untouched for every other
     * trigger.
     */
    private fun withForegroundHistory(event: TriggerEvent): TriggerEvent {
        if (event.kind != TriggerKinds.APP || event.source != TriggerSource.APP) return event
        val current = event.data["app"].orEmpty()
        if (current.isEmpty()) return event
        val previous = lastForegroundApp
        lastForegroundApp = current
        if (previous.isNullOrEmpty() || previous == current) return event
        return event.copy(data = event.data + ("app.previous" to previous))
    }

    private data class GestureInterceptMasks(val zones: Int, val segments: Int)

    /** Enabled edge/corner rules that asked to consume touches, encoded for the input filter. */
    private fun gestureInterceptZones(rules: List<TriggerRule>): GestureInterceptMasks {
        var zones = 0
        var segments = 0
        for (rule in rules.asSequence().filter { it.enabled }) {
            for (trigger in rule.triggers) {
                if (!trigger.enabled) continue
                val intercept = (trigger.params["intercept"] as? kotlinx.serialization.json.JsonPrimitive)
                    ?.content == "on"
                if (!intercept) continue
                when (trigger.typeId) {
                    TriggerTypes.EDGE_GESTURE -> {
                        val edge = (trigger.params["edge"] as? kotlinx.serialization.json.JsonPrimitive)
                            ?.content ?: "any"
                        val segment = (trigger.params["segment"] as? kotlinx.serialization.json.JsonPrimitive)
                            ?.content ?: "any"
                        segments = segments or com.flowglass.demo.xposed.GestureZones.segmentMask(edge, segment)
                        // Always keep the legacy whole-edge bit. A hook that predates the
                        // segment extra (or an app/hook version skew before the next reboot)
                        // then still intercepts the edge, just without third-level precision.
                        zones = zones or when (edge) {
                            "left" -> com.flowglass.demo.xposed.GestureZones.LEFT
                            "right" -> com.flowglass.demo.xposed.GestureZones.RIGHT
                            "top" -> com.flowglass.demo.xposed.GestureZones.TOP
                            "bottom" -> com.flowglass.demo.xposed.GestureZones.BOTTOM
                            else -> com.flowglass.demo.xposed.GestureZones.ALL_EDGES
                        }
                    }
                    TriggerTypes.CORNER_SWIPE -> {
                        zones = zones or when (
                            (trigger.params["corner"] as? kotlinx.serialization.json.JsonPrimitive)?.content
                        ) {
                            "top_left" -> com.flowglass.demo.xposed.GestureZones.TOP_LEFT
                            "top_right" -> com.flowglass.demo.xposed.GestureZones.TOP_RIGHT
                            "bottom_left" -> com.flowglass.demo.xposed.GestureZones.BOTTOM_LEFT
                            "bottom_right" -> com.flowglass.demo.xposed.GestureZones.BOTTOM_RIGHT
                            else -> com.flowglass.demo.xposed.GestureZones.ALL_CORNERS
                        }
                    }
                }
            }
        }
        return GestureInterceptMasks(zones, segments)
    }

    /** Cold-start replay; shares the producer mailbox and is bounded like any other ingress. */
    fun prime(events: Collection<TriggerEvent>) {
        val evicted = mutableListOf<TriggerEvent>()
        // Replay in occurrence order even if the caller collected events from several processes
        // or storage pages. Events without an occurrence time keep their relative order last.
        val ordered = events.sortedWith(
            compareBy<TriggerEvent>({ it.atEpochMs <= 0L }, { it.atEpochMs }, { it.enqueuedAtEpochMs }),
        )
        synchronized(mailboxLock) {
            if (started) return
            for (event in ordered) offerLocked(event, MAX_COLD_EVENTS)?.let(evicted::add)
        }
        recordDrops(evicted)
    }

    private var lastImeState: String? = null
    private var pendingImeJob: Job? = null
    private val imeSettleLock = Any()

    /** Synchronous producer entry: never spawns a worker task per event. */
    fun emit(event: TriggerEvent) {
        if (event.kind == TriggerKinds.IME_VISIBILITY) {
            scheduleImeVisibility(event)
            return
        }
        enqueueEvent(event)
    }

    private fun enqueueEvent(event: TriggerEvent) {
        if (isCrossSourceDuplicate(event)) return
        val evicted = synchronized(mailboxLock) {
            offerLocked(event, if (collectorReady) MAX_QUEUED_EVENTS else MAX_COLD_EVENTS)
        }
        evicted?.let { recordDrops(listOf(it)) }
    }

    /**
     * InputMethodManagerService can emit a sub-50ms transient `shown -> hidden -> shown` bounce
     * while binding/refocusing an editor. Coalesce rapid `ime_visibility` transitions over a short
     * settle window (80ms) and only dispatch if the settled state actually changed from the last
     * dispatched state.
     */
    private fun scheduleImeVisibility(event: TriggerEvent) {
        val state = event.data["ime.state"].orEmpty()
        if (state.isEmpty()) {
            enqueueEvent(event)
            return
        }
        synchronized(imeSettleLock) {
            pendingImeJob?.cancel()
            pendingImeJob = TriggerWorker.scope.launch {
                kotlinx.coroutines.delay(IME_SETTLE_MS)
                val shouldDispatch = synchronized(imeSettleLock) {
                    if (lastImeState == state) {
                        false
                    } else {
                        lastImeState = state
                        true
                    }
                }
                if (shouldDispatch) {
                    enqueueEvent(event)
                }
            }
        }
    }

    /**
     * The same user action can arrive from two independent observers: a QS tap from the
     * accessibility click watcher and from the SystemUI hook, or a keyguard transition from
     * system_server and SystemUI. Drop only the second copy from a different source; two rapid
     * taps from the same source stay distinct.
     */
    private fun isCrossSourceDuplicate(event: TriggerEvent): Boolean {
        val key = when (event.kind) {
            TriggerKinds.QS_TILE -> "qs:${normalizeQSText(event.data["click.text"].orEmpty())}"
            TriggerKinds.KEYGUARD -> "kg:${event.data["event"].orEmpty()}"
            TriggerKinds.SHADE -> "shade:${event.data["shade.state"].orEmpty()}"
            TriggerKinds.IME_VISIBILITY -> "ime:${event.data["ime.state"].orEmpty()}"
            else -> return false
        }
        val window = when (event.kind) {
            TriggerKinds.QS_TILE -> 900L
            TriggerKinds.KEYGUARD -> 1_200L
            TriggerKinds.IME_VISIBILITY -> 900L
            else -> 250L
        }
        val now = System.currentTimeMillis()
        synchronized(uiDedupeLock) {
            val previous = lastUiEvents[key]
            // Drop only the second copy. Keep the accepted event's source/timestamp, otherwise a
            // follow-up tap from the accepted source would look like another cross-source pair.
            if (previous != null && now - previous.first <= window && previous.second != event.source) {
                return true
            }
            if (lastUiEvents.size >= 64) {
                lastUiEvents.entries.removeAll { (_, entry) -> now - entry.first > 5_000L }
                if (lastUiEvents.size >= 64) lastUiEvents.clear()
            }
            lastUiEvents[key] = now to event.source
            return false
        }
    }

    /** Accessibility appends the tile state after a comma; the hook reports only the label. */
    private fun normalizeQSText(text: String): String =
        text.substringBefore(',').substringBefore('，').trim().lowercase()

    /** Observable backlog for tests and diagnostics; never used to drive dispatch. */
    internal fun queuedEventCount(): Int = synchronized(mailboxLock) { inbox.size }

    /** Adds [event], evicting the oldest entry when [capacity] is reached. */
    private fun offerLocked(event: TriggerEvent, capacity: Int): TriggerEvent? {
        val evicted = if (inbox.size >= capacity) inbox.removeFirst() else null
        evicted?.let(alarmRecovery::record)
        inbox.addLast(event)
        scheduleDrainLocked()
        return evicted
    }

    private fun recordDrops(events: List<TriggerEvent>) {
        if (events.isEmpty()) return
        TriggerStatus.droppedEvents += events.size
        events.groupingBy { it.source }.eachCount().forEach { (source, count) ->
            TriggerStatus.recordDrop(source, count)
        }
    }

    /** Runs [action] on the worker before any further ordinary event. */
    private fun postControl(session: Int, action: () -> Unit) {
        val guarded = {
            if (started && generation.get() == session) action()
        }
        val direct = synchronized(mailboxLock) {
            if (!started || generation.get() != session) return
            if (collectorReady) {
                controlCommands.addLast(guarded)
                scheduleDrainLocked()
                false
            } else {
                // The start coroutine was launched first, so FIFO keeps the initial reconcile
                // ahead of this control command even before the mailbox opens.
                true
            }
        }
        if (direct) TriggerWorker.scope.launch { guarded() }
    }

    /** Adds one drain job at most, never one worker task per event or per yield. */
    private fun scheduleDrainLocked() {
        if (!collectorReady || drainScheduled) return
        if (inbox.isEmpty() && controlCommands.isEmpty() && !alarmRecovery.hasPending()) return
        drainScheduled = true
        val session = generation.get()
        TriggerWorker.scope.launch {
            try {
                drainMailbox(session)
            } finally {
                synchronized(mailboxLock) {
                    drainScheduled = false
                    // No lost wakeup across an empty mailbox, a stop or a restart.
                    scheduleDrainLocked()
                }
            }
        }
    }

    /** Runs on the serial worker; yields after every item so control commands are not starved. */
    private suspend fun drainMailbox(session: Int) {
        while (true) {
            val control = synchronized(mailboxLock) {
                if (!collectorReady || generation.get() != session) return
                controlCommands.removeFirstOrNull()
            }
            if (control != null) {
                control()
                yield()
                continue
            }
            val rearm = synchronized(mailboxLock) {
                if (!collectorReady || generation.get() != session) return
                alarmRecovery.take()
            }
            if (rearm != null) {
                if (collectorReady && generation.get() == session) rearmEvictedAlarm(rearm)
                yield()
                continue
            }
            val event = synchronized(mailboxLock) {
                if (!collectorReady || generation.get() != session) return
                inbox.removeFirstOrNull()
            } ?: return
            handle(event)
            yield()
        }
    }

    /** Re-arms exactly the evicted binding; never re-plans an undelivered sibling. */
    private fun rearmEvictedAlarm(key: String) {
        val binding = TriggerPlan.timeBindings(lastRules).firstOrNull { it.key == key } ?: return
        alarms.scheduleNext(binding, canScheduleExactAlarms(context))
    }

    fun stop(cancelAlarms: Boolean) {
        var teardown = -1
        synchronized(mailboxLock) {
            val wasStarted = started
            // Only the flags and the mailbox are touched here: everything below belongs to the
            // serial worker, which may still be inside a blocking condition.
            started = false
            collectorReady = false
            lastForegroundApp = null
            MethodHookEventSink.listener = null
            // Cancelling a job is safe from any thread; a run already inside a blocking condition
            // keeps the worker busy, so the collection teardown below still has to wait its turn.
            collectJob?.cancel()
            collectJob = null
            snapshotJob?.cancel()
            snapshotJob = null
            startupGraceJob?.cancel()
            startupGraceJob = null
            synchronized(imeSettleLock) {
                pendingImeJob?.cancel()
                pendingImeJob = null
                lastImeState = null
            }
            if (cancelAlarms) {
                pendingCancelAlarms = true
            }
            // A later stop (onDestroy right after ACTION_STOP) must not invalidate a teardown that
            // is still waiting behind a blocking run: only the session that was running owns it.
            if (!wasStarted && !cancelAlarms) return
            teardown = if (wasStarted) generation.incrementAndGet() else generation.get()
            // The old session's backlog must never leak into a restart. A timed alarm that already
            // fired cannot replay its action, but its next occurrence still needs re-arming; keep
            // the obligation even when the teardown will cancel the current schedule, because a
            // start can overtake that teardown.
            inbox.forEach(alarmRecovery::record)
            inbox.clear()
            controlCommands.clear()
        }
        TriggerWorker.scope.launch {
            if (generation.get() != teardown || started) return@launch
            imeVisibilityWatcher.stop()
            sourceRegistry.clear()
            if (pendingCancelAlarms) {
                pendingCancelAlarms = false
                alarms.cancelAll()
                // cancelAll just removed every scheduled repair target.
                alarmRecovery.clear()
                // Only a real cancellation invalidates the schedule signature; a plain restart
                // reuses it so an undelivered sibling alarm is not replaced.
                alarmSignature = null
            }
            dispatcher.reset()
            TriggerStatus.reset()
            lastRules = emptyList()
        }
    }

    /** Resample the input to the APP layer selector, not the last persisted heartbeat payload. */
    private fun hookReadyForForeground(): Boolean =
        SystemHookSettings.isAlive(context) && ModuleStatus.isActive()

    /**
     * Re-evaluates system ownership after the hook reports a new applied snapshot. Without this,
     * the app would keep executing a rule the system side has just taken over (double run) until
     * the next rule edit forced a reconcile.
     */
    fun refreshSystemRuleOwnership() {
        val session = generation.get()
        postControl(session) {
            if (!started || generation.get() != session) return@postControl
            reconcile(state.triggerInput())
        }
    }

    fun refreshAppSource() {
        val session = generation.get()
        synchronized(hookReadinessLock) {
            if (!started || generation.get() != session || pendingHookRefresh == session ||
                lastReconciledHookReady == hookReadyForForeground()
            ) return
            pendingHookRefresh = session
        }
        postControl(session) {
            synchronized(hookReadinessLock) {
                if (pendingHookRefresh == session) pendingHookRefresh = null
                if (!started || generation.get() != session) return@postControl
                if (lastReconciledHookReady == hookReadyForForeground()) return@postControl
            }
            val observable = observableRules(state.triggerInput().rules)
            val masks = gestureInterceptZones(observable)
            val families = SystemHookSubscriptions.requiredFamilies(observable)
            SystemHookSettings.broadcastConfig(
                context,
                families and SystemHookFamily.systemServerMask,
                SystemHookSubscriptions.watchedPackages(observable),
                SystemHookSubscriptions.requiredKeys(observable, systemOwnedRuleIds()),
                watchAllProcess = SystemHookSubscriptions.watchAllProcess(observable),
                gestureZones = masks.zones,
                gestureSegments = masks.segments,
            )
            SystemUiSettings.publish(context, families)
            reconcileAppForegroundSource()
            // Readiness changes the permission gate, not just the source implementation: rules
            // rejected while the hook was unavailable must be re-admitted (and vice versa).
            val input = state.triggerInput()
            lastRules = eligibleRules(input.rules)
            reconcile(input)
            rememberAppliedHookReadiness()
        }
    }

    private fun rememberAppliedHookReadiness() {
        synchronized(hookReadinessLock) {
            lastReconciledHookReady = appForegroundLayer?.let { it == ExecutionLayer.XPOSED }
                ?: hookReadyForForeground()
        }
        // A change racing selection/install could have compared equal to the previous layer;
        // recheck after publishing the layer actually applied so that edge is not lost.
        refreshAppSource()
    }

    private fun reconcileAppForegroundSource() {
        if (TriggerSource.APP !in sourceRegistry.registered) return
        val layer = TriggerLayers.appForegroundLayer(context)
        val permissionReady = layer != ExecutionLayer.XPOSED &&
            (Perms.isA11yEnabled(context) || Perms.hasUsageAccess(context))
        // Layer equality alone is not enough: a watcher installed while its permission was missing
        // is registered but silent. Re-check the real attachment whenever the permission exists.
        val silent = permissionReady && !appWatcher.isListening()
        if (appForegroundLayer == layer && !silent) return
        uninstallSource(TriggerSource.APP)
        installSource(TriggerSource.APP, layer)
    }

    private fun reconcile(input: TriggerInput) {
        val systemOwned = if (SystemHookSettings.isLoaded(context)) systemOwnedRuleIds() else emptySet()
        // FG-EV-01: the system runtime may own a rule, but the app still has to observe it. If a
        // system-only key rule is filtered out here, its key is never subscribed and the rule is
        // silently dead. Only execution/sources/alarms use the app-owned subset below.
        val observable = observableRules(input.rules)
        val eligible = observable.filter { it.id !in systemOwned }
        // A key rule whose key did not fit the 16-slot allowlist cannot receive an event. Keep it
        // out of the listening set instead of showing 「监听中」 while the hook drops every key.
        val admittedKeys = SystemHookSubscriptions.admittedKeyCodes(observable, systemOwned)
        val runnable = eligible.filter { rule ->
            SystemHookSubscriptions.keyCodes(rule).all { it in admittedKeys }
        }
        lastRules = runnable
        val blockedBySource = linkedMapOf<TriggerSource, MutableSet<String>>()
        for (rule in input.rules) {
            if (!rule.enabled || rule.permissionsGranted(context)) continue
            val missing = rule.missingPermissionKeys(context)
            for (trigger in rule.triggers) {
                if (!trigger.enabled) continue
                val source = TriggerTypes.sourceOf(trigger.typeId.orEmpty()) ?: continue
                blockedBySource.getOrPut(source) { linkedSetOf() }.addAll(missing)
            }
        }
        val blockedSources = blockedBySource.keys
        val inStartupGrace = blockedSources.isNotEmpty() && isWithinStartupGraceWindow()
        if (inStartupGrace) {
            scheduleStartupGraceRecheck()
        } else {
            startupGraceJob?.cancel()
            startupGraceJob = null
            (blockedSources - lastBlockedSources).forEach { source ->
                val missing = blockedBySource[source].orEmpty()
                val detail = if (missing.isEmpty()) "" else "缺少权限：${missing.joinToString(", ")}"
                traceSource(source, TraceStatus.SKIPPED, "触发器源缺少权限，相关规则未监听", detail = detail)
            }
            lastBlockedSources = blockedSources
        }
        if (!input.running || observable.isEmpty()) {
            imeVisibilityWatcher.stop()
            SystemHookSettings.clearSubscriptions(context)
            SystemUiSettings.publish(context, 0)
            dispatcher.prune(emptyList())
            if (!input.running || input.rules.none { it.enabled }) {
                stop(cancelAlarms = true)
                onShouldStop()
            } else {
                // Rules are enabled but currently blocked (missing fallback permission, or a
                // layer that is not ready yet). Keep the host alive so a later readiness or
                // permission change can re-admit them; stopping here makes the readiness
                // broadcast unreachable and the rules silently dead.
                TriggerStatus.markServiceActive()
                TriggerStatus.listeningRules = 0
                TriggerStatus.registeredSources = 0
                TriggerStatus.listeningRuleIds = emptySet()
                TriggerStatus.systemListeningRuleIds = emptySet()
                TriggerStatus.locationRulesActive = false
                onStatus(0, 0)
            }
            return
        }
        val masks = gestureInterceptZones(observable)
        val families = SystemHookSubscriptions.requiredFamilies(observable)
        SystemHookSettings.broadcastConfig(
            context,
            families and SystemHookFamily.systemServerMask,
            SystemHookSubscriptions.watchedPackages(observable),
            SystemHookSubscriptions.requiredKeys(observable, systemOwned),
            watchAllProcess = SystemHookSubscriptions.watchAllProcess(observable),
            gestureZones = masks.zones,
            gestureSegments = masks.segments,
        )
        SystemUiSettings.publish(context, families)
        dispatcher.prune(runnable)
        val listening = runnable.filter { rule ->
            rule.triggers.any { it.enabled && TriggerTypes.sourceOf(it.typeId) != null }
        }
        val systemListening = observable.asSequence()
            .filter { it.id in systemOwned }
            .filter { rule -> SystemHookSubscriptions.keyCodes(rule).all { it in admittedKeys } }
            .map { it.cmdId }.toSet()
        val listeningCount = countListeningRules(listening.map { it.cmdId }, systemListening)
        val required = TriggerPlan.requiredSources(runnable)
        val appAlreadyRegistered = TriggerSource.APP in sourceRegistry.registered
        sourceRegistry.update(required)
        if (appAlreadyRegistered) reconcileAppForegroundSource()
        rememberAppliedHookReadiness()
        if (TriggerSource.BROADCAST in sourceRegistry.registered) {
            systemBroadcastSource.sync(runnable)
        }
        if (TriggerSource.A11Y in sourceRegistry.registered) {
            screenNodeWatcher.sync(runnable)
            browserUrlWatcher.sync(runnable)
            uiClickWatcher.sync(runnable)
        }
        if (TriggerSource.HTTP in sourceRegistry.registered) {
            httpTriggerServer.sync()
        }
        val needsImeWatcher = runnable.any { rule ->
            rule.triggers.any { it.enabled && it.typeId == TriggerTypes.IME_VISIBILITY }
        }
        if (needsImeWatcher) imeVisibilityWatcher.start() else imeVisibilityWatcher.stop()
        val exact = canScheduleExactAlarms(context)
        TriggerStatus.exactAlarmAllowed = exact
        syncAlarms(runnable, exact)
        TriggerStatus.markServiceActive()
        TriggerStatus.listeningRules = listeningCount
        TriggerStatus.registeredSources = sourceRegistry.registered.size
        TriggerStatus.listeningRuleIds = listening.map { it.cmdId }.toSet()
        TriggerStatus.systemListeningRuleIds = systemListening
        TriggerStatus.locationRulesActive = runnable.any { rule ->
            rule.triggers.any {
                it.enabled && (it.typeId == TriggerTypes.LOCATION_ENTER || it.typeId == TriggerTypes.LOCATION_EXIT)
            }
        }
        onStatus(listeningCount, sourceRegistry.registered.size)
    }

    /** Enabled and permitted rules, regardless of which side executes them. */
    private fun observableRules(rules: List<TriggerRule>): List<TriggerRule> =
        rules.filter { it.enabled && it.permissionsGranted(context) }

    private fun eligibleRules(rules: List<TriggerRule>): List<TriggerRule> {
        val systemOwned = if (SystemHookSettings.isLoaded(context)) systemOwnedRuleIds() else emptySet()
        return observableRules(rules).filter { it.id !in systemOwned }
    }

    /**
     * Rules the system runtime executes. They are skipped here so a key press cannot run the same
     * rule twice; when the hook is not loaded the filter above is empty and the app takes over.
     */
    private fun systemOwnedRuleIds(): Set<String> = runCatching {
        SystemRulePublisher.acceptedSystemIds(context)
    }.getOrElse { failure ->
        Log.w("FlowGlass/TriggerHost", "system ownership lookup failed", failure)
        emptySet()
    }

    private fun hasCloneTarget(): Boolean = lastRules.any { rule ->
        rule.triggers.any { trigger ->
            trigger.enabled && trigger.typeId == TriggerTypes.APP_FOREGROUND &&
                trigger.params["package"]?.toString()?.trim('"')?.contains('@') == true
        }
    }

    private fun syncAlarms(rules: List<TriggerRule>, exact: Boolean, force: Boolean = false) {
        val bindings = TriggerPlan.timeBindings(rules)
        // A repair obligation only survives while its binding is still in the active plan.
        alarmRecovery.retain(bindings.map { it.key }.toSet())
        val signature = bindings.joinToString("|") { binding ->
            "${binding.key}:${binding.component.params["time"]}:${binding.component.params["days"]}"
        } + "#$exact#${ZoneId.systemDefault().id}"
        if (!force && signature == alarmSignature) return
        alarms.sync(bindings, exact)
        alarmSignature = signature
    }

    private fun installSource(source: TriggerSource, appLayer: ExecutionLayer? = null) {
        try {
        when (source) {
            TriggerSource.SCREEN -> register(TriggerSource.SCREEN, screenReceiver, IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_USER_PRESENT)
            })
            TriggerSource.POWER -> register(TriggerSource.POWER, powerReceiver, IntentFilter().apply {
                addAction(Intent.ACTION_POWER_CONNECTED)
                addAction(Intent.ACTION_POWER_DISCONNECTED)
            })
            TriggerSource.BATTERY -> {
                val filter = IntentFilter(Intent.ACTION_BATTERY_CHANGED)
                val sticky = register(TriggerSource.BATTERY, batteryReceiver, filter)
                // Initialize the stateful baseline from the sticky broadcast.
                if (sticky != null) batteryReceiver.onReceive(context, sticky)
            }
            TriggerSource.WIFI -> wifiWatcher.start()
            TriggerSource.BLUETOOTH -> bluetoothWatcher.start()
            TriggerSource.NOTIFICATION -> NotificationEvents.add(notificationListener)
            TriggerSource.APP -> {
                val layer = appLayer ?: TriggerLayers.appForegroundLayer(context)
                appForegroundLayer = layer
                when (layer) {
                    ExecutionLayer.XPOSED -> Unit
                    ExecutionLayer.ROOT -> {
                        // Normal watcher keeps main-app events; Root polls clones only.
                        appWatcher.start()
                        rootAppWatcher.start(::hasCloneTarget)
                    }
                    ExecutionLayer.NORMAL -> appWatcher.start()
                }
            }
            TriggerSource.HEADSET -> headsetWatcher.start()
            TriggerSource.LOCATION -> locationWatcher.start()
            TriggerSource.BROADCAST -> systemBroadcastSource.start()
            TriggerSource.HTTP -> httpTriggerServer.sync()
            TriggerSource.PHONE -> phoneStateSource.start()
            TriggerSource.CALENDAR -> calendarWatcher.start()
            TriggerSource.MEDIA -> mediaTrackSource.start()
            TriggerSource.A11Y -> {
                windowFocusWatcher.start()
                screenNodeWatcher.start()
                uiClickWatcher.start()
                browserUrlWatcher.start()
            }
            TriggerSource.LOGCAT -> logcatSource.start()
            TriggerSource.ROOT_INPUT -> rootInputSource.start()
            // Time rules must rearm on a clock change even without a system-broadcast rule.
            TriggerSource.TIME -> register(TriggerSource.TIME, alarmClockReceiver, IntentFilter().apply {
                addAction(Intent.ACTION_TIME_CHANGED)
                addAction(Intent.ACTION_TIMEZONE_CHANGED)
            })
            // BOOT/SMS/INTENT/TILE/SHARE arrive through manifest components; SYSTEM events
            // are emitted by the already-installed LSPosed hook.
            TriggerSource.BOOT, TriggerSource.SYSTEM, TriggerSource.METHOD_HOOK,
            TriggerSource.INTENT, TriggerSource.TILE, TriggerSource.SHARE, TriggerSource.SMS,
            TriggerSource.CLIPBOARD, TriggerSource.SHORTCUT, TriggerSource.BROWSER,
            TriggerSource.SYSTEM_UI -> Unit
        }
            traceSource(source, TraceStatus.STARTED, "触发器源已启动")
        } catch (t: Throwable) {
            traceSource(source, TraceStatus.FAILURE, "触发器源启动失败", t)
            Log.e("TriggerHost", "install source $source failed", t)
        }
    }

    private fun uninstallSource(source: TriggerSource) {
        try {
        when (source) {
            TriggerSource.SCREEN -> unregister(screenReceiver)
            TriggerSource.POWER -> unregister(powerReceiver)
            TriggerSource.BATTERY -> unregister(batteryReceiver)
            TriggerSource.WIFI -> wifiWatcher.stop()
            TriggerSource.BLUETOOTH -> bluetoothWatcher.stop()
            TriggerSource.NOTIFICATION -> NotificationEvents.remove(notificationListener)
            TriggerSource.APP -> {
                appForegroundLayer = null
                appWatcher.stop()
                rootAppWatcher.stop()
            }
            TriggerSource.HEADSET -> headsetWatcher.stop()
            TriggerSource.LOCATION -> locationWatcher.stop()
            TriggerSource.BROADCAST -> systemBroadcastSource.stop()
            TriggerSource.HTTP -> httpTriggerServer.stop()
            TriggerSource.PHONE -> phoneStateSource.stop()
            TriggerSource.CALENDAR -> calendarWatcher.stop()
            TriggerSource.MEDIA -> mediaTrackSource.stop()
            TriggerSource.A11Y -> {
                windowFocusWatcher.stop()
                screenNodeWatcher.stop()
                uiClickWatcher.stop()
                browserUrlWatcher.stop()
            }
            TriggerSource.LOGCAT -> logcatSource.stop()
            TriggerSource.ROOT_INPUT -> rootInputSource.stop()
            TriggerSource.TIME -> unregister(alarmClockReceiver)
            TriggerSource.BOOT, TriggerSource.SYSTEM, TriggerSource.METHOD_HOOK,
            TriggerSource.INTENT, TriggerSource.TILE, TriggerSource.SHARE, TriggerSource.SMS,
            TriggerSource.CLIPBOARD, TriggerSource.SHORTCUT, TriggerSource.BROWSER,
            TriggerSource.SYSTEM_UI -> Unit
        }
            traceSource(source, TraceStatus.INFO, "触发器源已停止")
        } catch (t: Throwable) {
            traceSource(source, TraceStatus.FAILURE, "触发器源停止失败", t)
            Log.e("TriggerHost", "uninstall source $source failed", t)
        }
    }

    private fun register(source: TriggerSource, receiver: BroadcastReceiver, filter: IntentFilter): Intent? = try {
        if (Build.VERSION.SDK_INT >= 33) {
            context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            context.registerReceiver(receiver, filter)
        }
    } catch (t: Throwable) {
        traceSource(source, TraceStatus.FAILURE, "广播监听注册失败", t)
        null
    }

    private fun unregister(receiver: BroadcastReceiver) {
        try { context.unregisterReceiver(receiver) } catch (_: Throwable) { }
    }

    private fun emitSimple(kind: String, source: TriggerSource, data: Map<String, String> = emptyMap()) {
        emit(TriggerEvent(kind, source, System.currentTimeMillis(), data))
    }

    private fun emitEvent(kind: String, source: TriggerSource, data: Map<String, String>) {
        emitSimple(kind, source, data)
    }

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_SCREEN_ON -> emitSimple(TriggerKinds.SCREEN_ON, TriggerSource.SCREEN)
                Intent.ACTION_SCREEN_OFF -> emitSimple(TriggerKinds.SCREEN_OFF, TriggerSource.SCREEN)
                Intent.ACTION_USER_PRESENT -> {
                    emitSimple(TriggerKinds.USER_PRESENT, TriggerSource.SCREEN)
                    if (firstUnlockPending) {
                        firstUnlockPending = false
                        val now = LocalTime.now()
                        emitEvent(
                            TriggerKinds.FIRST_UNLOCK, TriggerSource.SCREEN,
                            mapOf("time" to String.format("%02d:%02d", now.hour, now.minute)),
                        )
                    }
                }
            }
        }
    }

    private val powerReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_POWER_CONNECTED ->
                    emitSimple(TriggerKinds.POWER_CONNECTED, TriggerSource.POWER)
                Intent.ACTION_POWER_DISCONNECTED ->
                    emitSimple(TriggerKinds.POWER_DISCONNECTED, TriggerSource.POWER)
            }
        }
    }

    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val level = intent.getIntExtra("level", -1)
            val scale = intent.getIntExtra("scale", -1)
            if (level < 0 || scale <= 0) return
            val percent = (level * 100 / scale).coerceIn(0, 100)
            emitSimple(
                TriggerKinds.BATTERY, TriggerSource.BATTERY,
                mapOf("battery" to percent.toString()),
            )
            val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
            val full = status == BatteryManager.BATTERY_STATUS_FULL
            emitSimple(
                TriggerKinds.BATTERY_FULL, TriggerSource.BATTERY,
                mapOf("battery" to percent.toString(), "full" to full.toString()),
            )
            val temperature = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1)
            if (temperature > 0) {
                val value = (temperature / 10).toString()
                emitSimple(
                    TriggerKinds.BATTERY_OVERHEAT, TriggerSource.BATTERY,
                    mapOf("battery" to percent.toString(), "battery.temperature" to value),
                )
                emitSimple(
                    TriggerKinds.BATTERY_TEMPERATURE, TriggerSource.BATTERY,
                    mapOf("battery" to percent.toString(), "battery.temperature" to value),
                )
            }
        }
    }

    private fun isWithinStartupGraceWindow(): Boolean {
        val startedAt = hostStartedAtMs
        if (startedAt <= 0L) return false
        val elapsed = android.os.SystemClock.elapsedRealtime() - startedAt
        if (elapsed !in 0L until STARTUP_PERMISSION_GRACE_MS) return false
        return com.flowglass.demo.system.a11y.A11yKeepAliveSettings.isEnabled(context) ||
            SystemHookSettings.isEnabled(context)
    }

    private fun scheduleStartupGraceRecheck() {
        if (startupGraceJob?.isActive == true) return
        val session = generation.get()
        val remainingMs = (STARTUP_PERMISSION_GRACE_MS - (android.os.SystemClock.elapsedRealtime() - hostStartedAtMs))
            .coerceIn(100L, STARTUP_PERMISSION_GRACE_MS)
        startupGraceJob = scope.launch {
            kotlinx.coroutines.delay(remainingMs)
            postControl(session) {
                if (started && generation.get() == session) {
                    reconcile(state.triggerInput())
                }
            }
        }
    }

    companion object {
        /** Ordinary-event ceiling once the worker owns the rule snapshot. */
        const val MAX_QUEUED_EVENTS = 64
        /** Cold-start window before emitting missing-permission warnings while watchdog/hook settles. */
        const val STARTUP_PERMISSION_GRACE_MS = 2_500L
        /** Coalescing window for sub-50ms IMMS show->hide->show glitches on focus handoff. */
        const val IME_SETTLE_MS = 80L

        /** Startup/stopped ceiling, aligned with [PendingSystemEvents.MAX] so cold replay never truncates. */
        const val MAX_COLD_EVENTS = PendingSystemEvents.MAX
    }
}

/**
 * Repair markers for one-shot alarms whose TIME event was evicted before dispatch.
 *
 * Only binding keys are stored, never event payloads, so an evicted alarm can be re-armed
 * without replaying its action. Persisted so a same-process service rebuild also repairs.
 */
internal class EvictedAlarms(context: Context) {
    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private var pending: MutableSet<String> =
        prefs.getStringSet(KEY, emptySet()).orEmpty().toMutableSet()

    @Synchronized fun record(event: TriggerEvent) {
        val key = event.alarmTargetKey() ?: return
        if (pending.add(key)) persist()
    }

    @Synchronized fun take(): String? = pending.firstOrNull()?.also {
        pending.remove(it)
        persist()
    }

    @Synchronized fun forget(key: String?) {
        if (key != null && pending.remove(key)) persist()
    }

    @Synchronized fun retain(keys: Set<String>) {
        if (pending.retainAll(keys)) persist()
    }

    @Synchronized fun hasPending(): Boolean = pending.isNotEmpty()

    @Synchronized fun clear() {
        if (pending.isNotEmpty()) {
            pending.clear()
            persist()
        }
    }

    private fun persist() {
        prefs.edit().putStringSet(KEY, pending.toSet()).apply()
    }

    companion object {
        private const val PREFS = "trigger_evicted_alarms"
        private const val KEY = "pending"
    }
}

private fun TriggerEvent.alarmTargetKey(): String? =
    if (kind == TriggerKinds.TIME && source == TriggerSource.TIME &&
        targetRuleId != null && targetTriggerIndex != null
    ) {
        "$targetRuleId#$targetTriggerIndex"
    } else {
        null
    }

/** Per-trigger exact/inexact alarms; the persisted key set lets a restart cancel stale alarms. */
internal class AlarmScheduler(
    private val context: Context,
    private val clock: () -> Long = System::currentTimeMillis,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
    private val random: () -> Double = { Random.nextDouble() },
) {
    private val prefs = context.getSharedPreferences("trigger_alarms", Context.MODE_PRIVATE)
    private val manager = context.getSystemService(AlarmManager::class.java)

    fun sync(bindings: List<TriggerBinding>, exact: Boolean) {
        val desired = bindings.associateBy { it.key }
        val previous = prefs.getStringSet(KEY, emptySet()).orEmpty().toMutableSet()
        (previous - desired.keys).toList().forEach { key ->
            cancel(key)
            previous.remove(key)
        }
        for ((key, binding) in desired) {
            if (scheduleNext(binding, exact)) previous += key
        }
        prefs.edit().putStringSet(KEY, previous).apply()
    }

    /** Arms the next occurrence of one binding; returns false when its parameters are unusable. */
    fun scheduleNext(binding: TriggerBinding, exact: Boolean): Boolean {
        val component = binding.component
        val days = TriggerMatcher.weekdaySet(component.params["days"]?.toString()?.trim('"')) ?: (1..7).toSet()
        val now = Instant.ofEpochMilli(clock()).atZone(zone())
        val next = when (component.typeId) {
            TriggerTypes.TIME -> nextFixedInstant(now, component.params["time"], days)
            TriggerTypes.TIME_FIXED -> nextWindowFixed(now, component, days)
            TriggerTypes.TIME_RANDOM -> nextWindowRandom(now, component, days)
            else -> null
        } ?: return false
        Log.i(TriggerService.ALARM_TAG, "arming next alarm key=${binding.key} at=${next.toInstant().toEpochMilli()} exact=$exact")
        schedule(binding, next.toInstant().toEpochMilli(), exact)
        // Remember the key even when this arm came from a single binding (e.g. a cold-start
        // recovery), so a later cancelAll can still find it.
        val remembered = prefs.getStringSet(KEY, emptySet()).orEmpty().toMutableSet()
        if (remembered.add(binding.key)) prefs.edit().putStringSet(KEY, remembered).apply()
        return true
    }

    private fun localTime(value: kotlinx.serialization.json.JsonElement?): LocalTime? {
        val raw = value?.toString()?.trim('"') ?: return null
        val parts = raw.split(':')
        if (parts.size != 2) return null
        val hour = parts[0].toIntOrNull()?.takeIf { it in 0..23 } ?: return null
        val minute = parts[1].toIntOrNull()?.takeIf { it in 0..59 } ?: return null
        return LocalTime.of(hour, minute)
    }

    private fun windowEnd(
        date: java.time.LocalDate,
        start: LocalTime,
        end: LocalTime,
        zone: java.time.ZoneId,
    ): java.time.ZonedDateTime {
        val endAt = date.atTime(end).atZone(zone)
        val startAt = date.atTime(start).atZone(zone)
        return if (endAt.isAfter(startAt)) endAt else date.plusDays(1).atTime(end).atZone(zone)
    }

    private fun nextFixedInstant(
        now: java.time.ZonedDateTime,
        time: kotlinx.serialization.json.JsonElement?,
        days: Set<Int>,
    ): java.time.ZonedDateTime? {
        val localTime = localTime(time) ?: return null
        return (0L..7L).asSequence()
            .map { now.toLocalDate().plusDays(it) }
            .filter { it.dayOfWeek.value in days }
            .map { it.atTime(localTime).atZone(now.zone) }
            .firstOrNull { it.isAfter(now) }
    }

    private fun nextWindowFixed(
        now: java.time.ZonedDateTime,
        component: com.flowglass.engine.trigger.TriggerComponent,
        days: Set<Int>,
    ): java.time.ZonedDateTime? {
        val start = localTime(component.params["start"]) ?: return null
        val end = localTime(component.params["end"]) ?: return null
        val fixed = localTime(component.params["time"]) ?: return null
        val overnight = !end.isAfter(start)
        return (0L..7L).asSequence()
            .map { now.toLocalDate().plusDays(it) }
            .filter { it.dayOfWeek.value in days }
            .mapNotNull { date ->
                val startAt = date.atTime(start).atZone(now.zone)
                val endAt = windowEnd(date, start, end, now.zone)
                val targetDate = if (overnight && fixed.isBefore(start)) date.plusDays(1) else date
                val candidate = targetDate.atTime(fixed).atZone(now.zone)
                if (!candidate.isAfter(now)) return@mapNotNull null
                if (candidate.isBefore(startAt) || candidate.isAfter(endAt)) null else candidate
            }
            .firstOrNull()
    }

    private fun nextWindowRandom(
        now: java.time.ZonedDateTime,
        component: com.flowglass.engine.trigger.TriggerComponent,
        days: Set<Int>,
    ): java.time.ZonedDateTime? {
        val start = localTime(component.params["start"]) ?: return null
        val end = localTime(component.params["end"]) ?: return null
        for (offset in 0L..7L) {
            val date = now.toLocalDate().plusDays(offset)
            if (date.dayOfWeek.value !in days) continue
            val startAt = date.atTime(start).atZone(now.zone)
            val endAt = windowEnd(date, start, end, now.zone)
            val lower = if (startAt.isAfter(now)) startAt else now.plusSeconds(1)
            if (!lower.isBefore(endAt)) continue
            val span = Duration.between(lower, endAt).toMillis().coerceAtLeast(1L)
            val extra = (random().coerceIn(0.0, 1.0) * span).toLong().coerceAtMost(span - 1)
            return lower.plus(Duration.ofMillis(extra))
        }
        return null
    }

    fun cancelAll() {
        prefs.getStringSet(KEY, emptySet()).orEmpty().toList().forEach { cancel(it) }
        prefs.edit().remove(KEY).apply()
    }

    private fun schedule(binding: TriggerBinding, atEpochMs: Long, exact: Boolean) {
        val alarm = manager ?: return
        val pending = pendingIntent(binding, PendingIntent.FLAG_UPDATE_CURRENT)
        alarm.cancel(pending)
        try {
            if (exact) {
                alarm.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atEpochMs, pending)
            } else {
                alarm.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atEpochMs, pending)
            }
        } catch (_: SecurityException) {
            // Some ROMs revoke exact alarms between the check and the call; retry inexact.
            alarm.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atEpochMs, pending)
        }
    }

    private fun cancel(key: String) {
        val binding = key.split('#')
        if (binding.size != 2) return
        val index = binding[1].toIntOrNull() ?: return
        val intent = Intent(context, TriggerAlarmReceiver::class.java).apply {
            action = TriggerAlarmReceiver.ACTION_ALARM
            putExtra(TriggerAlarmReceiver.EXTRA_RULE_ID, binding[0])
            putExtra(TriggerAlarmReceiver.EXTRA_TRIGGER_INDEX, index)
        }
        val pending = PendingIntent.getBroadcast(
            context, requestCode(key), intent,
            PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE,
        ) ?: return
        manager?.cancel(pending)
        pending.cancel()
    }

    private fun pendingIntent(binding: TriggerBinding, flags: Int): PendingIntent {
        val intent = Intent(context, TriggerAlarmReceiver::class.java).apply {
            action = TriggerAlarmReceiver.ACTION_ALARM
            putExtra(TriggerAlarmReceiver.EXTRA_RULE_ID, binding.rule.id)
            putExtra(TriggerAlarmReceiver.EXTRA_CMD_ID, binding.rule.cmdId)
            putExtra(TriggerAlarmReceiver.EXTRA_TRIGGER_INDEX, binding.triggerIndex)
            putExtra(TriggerAlarmReceiver.EXTRA_TRIGGER_NAME, binding.component.name)
            putExtra(
                TriggerAlarmReceiver.EXTRA_TIME,
                binding.component.params["time"]?.toString()?.trim('"').orEmpty(),
            )
        }
        return PendingIntent.getBroadcast(
            context, requestCode(binding.key), intent,
            flags or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun requestCode(key: String): Int = key.hashCode() and 0x3FFFFFFF

    companion object {
        private const val KEY = "scheduled"
    }
}

/** A command can be listening on both app and system sides; count its cmd id once. */
internal fun countListeningRules(appRuleIds: Collection<Long>, systemRuleIds: Set<Long>): Int =
    (appRuleIds.toSet() + systemRuleIds).size

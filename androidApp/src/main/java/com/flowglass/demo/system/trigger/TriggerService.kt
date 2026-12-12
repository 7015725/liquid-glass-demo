package com.flowglass.demo.system.trigger

import android.app.ActivityManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.provider.Settings
import android.util.AtomicFile
import android.util.Log
import com.flowglass.demo.system.KeyCodeNames
import com.flowglass.demo.system.ProcessVisibility
import com.flowglass.demo.system.RunningNotification
import com.flowglass.demo.system.SystemHookSettings
import com.flowglass.demo.system.exec.ExecutionRuntime
import com.flowglass.demo.system.log.recordDiagnostic
import com.flowglass.demo.ui.AppRuntime
import com.flowglass.demo.ui.snapshot
import com.flowglass.demo.xposed.SystemHookProtocol
import com.flowglass.engine.log.TraceKind
import com.flowglass.engine.log.TraceLevel
import com.flowglass.engine.log.TraceStatus
import com.flowglass.engine.trigger.TriggerEvent
import com.flowglass.engine.trigger.TriggerKinds
import com.flowglass.engine.trigger.TriggerPlan
import com.flowglass.engine.trigger.TriggerRule
import com.flowglass.engine.trigger.TriggerSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException

private fun Context.triggerServiceTrace(
    status: TraceStatus,
    message: String,
    detail: String = "",
    error: Throwable? = null,
    level: TraceLevel? = null,
) {
    AppRuntime.of(this).logStore.recordDiagnostic(
        kind = TraceKind.SYSTEM,
        status = status,
        source = "TRIGGER_SERVICE",
        message = message,
        detail = detail,
        level = level ?: if (error != null || status == TraceStatus.FAILURE) TraceLevel.ERROR else TraceLevel.INFO,
        error = error,
    )
}

/**
 * A dedicated `specialUse|location` foreground service instead of reusing KeepAliveService.
 *
 * KeepAlive's lifetime follows the user's keep-alive switches; trigger listening follows the
 * engine switch and the enabled-rule set. Keeping them separate means pausing the engine can
 * stop this service without silently turning off the user's keep-alive preference, and the
 * notification can truthfully report "正在监听 N 条自动指令".
 */
class TriggerService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    @Volatile private var host: TriggerHost? = null
    private var starting = false
    private var lastStartId = 0
    private var locationUpgradeJob: Job? = null
    private val pending = ArrayDeque<TriggerEvent>()
    private val alarmRecovery by lazy { EvictedAlarms(this) }
    private var startedAtElapsed = 0L
    private val handledEvents = java.util.concurrent.atomic.AtomicInteger(0)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        current = this
        com.flowglass.demo.system.EngineDiagnostics.recordServiceStart(this)
        com.flowglass.demo.system.exec.FlashlightStateTracker.ensureStarted(this)
        com.flowglass.demo.system.exec.ScreenOnTimeTracker.ensureStarted(this)
        startedAtElapsed = SystemClock.elapsedRealtime()
        handledEvents.set(0)
        // A healthy engine starts and stops this service around every system event. INFO is
        // reserved for runs that actually did something; raw lifecycle is DEBUG-visible.
        triggerServiceTrace(TraceStatus.STARTED, "触发器服务已启动", level = TraceLevel.DEBUG)
        // The service can be the first component started after a reboot, possibly before the
        // system hook receiver is registered. Re-send the persisted hook state here; the hook
        // replays its loaded announcement if this state still arrived too early.
        SystemHookSettings.broadcastState(this)
        // Start with the safe type. Location is only requested after the rule set is known and
        // the app is actually visible; background starts must never downgrade an existing type.
        RunningNotification.start(this, RunningNotification.OWNER_TRIGGER, includeLocation = false)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        if (intent?.action == ACTION_STOP) {
            host?.stop(cancelAlarms = true)
            stopSelf(startId)
            return START_NOT_STICKY
        }
        // 开机事件可能来自两条路：ROM 的 BOOT_COMPLETED，以及 system_server 的显式拉起。
        // 两条都到齐时只认第一次，避免开机规则跑两遍。
        if (intent?.action == ACTION_BOOT && !claimBootEvent(this)) {
            ensureHost()
            return START_STICKY
        }
        val allowLocationUpgrade = intent?.getBooleanExtra(EXTRA_ALLOW_LOCATION_UPGRADE, false) == true
        if (intent?.action == ACTION_SYSTEM_HOOK_READY) {
            host?.refreshAppSource()
        }
        intent?.toTriggerEvent()?.let(::deliver)
        ensureHost()
        if (intent?.action == ACTION_REPLAY_PENDING) drainPendingEvents()
        if (allowLocationUpgrade) requestLocationUpgradeIfEligible()
        return START_STICKY
    }

    override fun onDestroy() {
        // Do not cancel alarms here: a system kill must let the alarm restart this service.
        host?.stop(cancelAlarms = false)
        host = null
        if (current === this) current = null
        TriggerStatus.reset()
        val uptimeMs = if (startedAtElapsed > 0) {
            SystemClock.elapsedRealtime() - startedAtElapsed
        } else {
            0L
        }
        triggerServiceTrace(
            TraceStatus.INFO,
            "触发器服务已停止",
            detail = "存活 ${uptimeMs / 1000}s · 处理 ${handledEvents.get()} 个事件",
            level = if (handledEvents.get() > 0) TraceLevel.INFO else TraceLevel.DEBUG,
        )
        RunningNotification.stop(this, RunningNotification.OWNER_TRIGGER)
        scope.cancel()
        super.onDestroy()
    }

    /** A running host consumes the event directly, without another service start. */
    private fun deliver(event: TriggerEvent) {
        val existing = host
        if (existing == null) {
            queuePending(event)
            return
        }
        if (!existing.isRunning) existing.start()
        if (existing.isRunning) {
            existing.emit(event)
            handledEvents.incrementAndGet()
        } else {
            queuePending(event)
        }
    }

    /** The cold-start queue is bounded: a long engine-off period must not grow without limit. */
    private fun queuePending(event: TriggerEvent) {
        val evicted = if (pending.size >= TriggerHost.MAX_COLD_EVENTS) pending.removeFirst() else null
        pending.addLast(event)
        if (evicted != null) {
            alarmRecovery.record(evicted)
            TriggerStatus.droppedEvents += 1
            TriggerStatus.recordDrop(evicted.source)
        }
    }

    private fun drainPendingEvents() {
        val drained = PendingSystemEvents.drainEvents(this)
        if (drained.expired > 0) {
            // Expiry is an explicit, visible policy: an old occurrence is not replayed as if it
            // happened now, and the drop is counted instead of silently disappearing.
            TriggerStatus.droppedEvents += drained.expired
            triggerServiceTrace(
                TraceStatus.DROPPED,
                "补投事件已过期 ${drained.expired} 条",
                detail = "超过 ${PendingSystemEvents.MAX_REPLAY_AGE_MS / 60_000} 分钟",
            )
        }
        if (drained.invalid > 0) {
            TriggerStatus.droppedEvents += drained.invalid
            triggerServiceTrace(TraceStatus.DROPPED, "补投事件无法解析 ${drained.invalid} 条")
        }
        for (queued in drained.events) {
            val event = queued.intent.toTriggerEvent(
                occurredAtEpochMs = queued.occurredAtEpochMs,
                enqueuedAtEpochMs = queued.enqueuedAtEpochMs,
            )?.copy(clockEpoch = queued.clockEpoch) ?: continue
            deliver(event)
        }
    }

    private fun ensureHost() {
        val existing = host
        if (existing != null) {
            // A quick engine off -> on can leave a stopped host behind; start it again instead
            // of returning early and silently dropping every later event.
            if (!existing.isRunning) existing.start()
            return
        }
        if (starting) return
        starting = true
        scope.launch {
            try {
                val state = withContext(Dispatchers.IO) { AppRuntime.of(this@TriggerService).load() }
                val created = TriggerHost(
                    context = this@TriggerService,
                    state = state,
                    scope = scope,
                    onStatus = { count, _ -> updateNotification(count) },
                    // stopSelf(startId) only stops this start; a newer onStartCommand survives.
                    onShouldStop = { stopSelf(lastStartId) },
                )
                host = created
                created.prime(pending)
                pending.clear()
                created.start()
            } catch (t: Throwable) {
                host = null
                triggerServiceTrace(
                    TraceStatus.FAILURE,
                    "触发器服务初始化失败",
                    error = t,
                )
                RunningNotification.stop(this@TriggerService, RunningNotification.OWNER_TRIGGER)
                stopSelf(lastStartId)
            } finally {
                starting = false
            }
        }
    }

    private fun updateNotification(count: Int) {
        TriggerStatus.markServiceActive()
        RunningNotification.onTriggerStatus(this, count)
    }

    /**
     * Called only for a start intent that came from a visible screen. Background starts
     * (boot, alarms, JobScheduler) leave an already-location service untouched.
     */
    private fun requestLocationUpgradeIfEligible() {
        if (!isAppForeground()) return
        if (locationUpgradeJob?.isActive == true) return
        locationUpgradeJob = scope.launch {
            val state = withContext(Dispatchers.IO) { AppRuntime.of(this@TriggerService).load() }
            if (!state.hasEligibleLocationTrigger(this@TriggerService)) return@launch
            RunningNotification.promote(
                this@TriggerService,
                RunningNotification.OWNER_TRIGGER,
                includeLocation = true,
            )
        }
    }

    private fun isAppForeground(): Boolean = ProcessVisibility.isForeground(this)

    companion object {
        const val ACTION_START = "com.flowglass.demo.trigger.START"
        const val ACTION_EVENT = "com.flowglass.demo.trigger.EVENT"
        const val ACTION_SYSTEM_FOREGROUND = "com.flowglass.demo.trigger.SYSTEM_FOREGROUND"
        const val ACTION_SYSTEM_EVENT = "com.flowglass.demo.trigger.SYSTEM_EVENT"
        const val ACTION_SYSTEM_HOOK_READY = "com.flowglass.demo.trigger.SYSTEM_HOOK_READY"
        const val ACTION_BOOT = "com.flowglass.demo.trigger.BOOT"
        const val ACTION_INTENT = "com.flowglass.demo.trigger.INTENT"
        const val ACTION_TILE = "com.flowglass.demo.trigger.TILE"
        const val ACTION_SHARE = "com.flowglass.demo.trigger.SHARE"
        const val ACTION_SMS = "com.flowglass.demo.trigger.SMS"
        const val ACTION_BROWSER = "com.flowglass.demo.trigger.BROWSER"
        const val ACTION_STOP = "com.flowglass.demo.trigger.STOP"
        const val EXTRA_BROWSER_URL = "browser_url"
        const val EXTRA_BROWSER_HOST = "browser_host"
        const val EXTRA_BROWSER_SCHEME = "browser_scheme"
        const val EXTRA_BROWSER_SOURCE = "browser_source"
        internal const val ACTION_REPLAY_PENDING = "com.flowglass.demo.action.REPLAY_PENDING"
        private const val EXTRA_ALLOW_LOCATION_UPGRADE = "allow_location_upgrade"
        private const val EXTRA_RULE_ID = "rule_id"
        private const val EXTRA_CMD_ID = "cmd_id"
        private const val EXTRA_TRIGGER_INDEX = "trigger_index"
        private const val EXTRA_TRIGGER_NAME = "trigger_name"
        private const val EXTRA_TIME = "time"
        const val ALARM_TAG = "FlowAlarm"
        private const val EVENT_TAG = "FlowGlass"

        @Volatile
        private var current: TriggerService? = null

        private val bootClaimLock = Any()
        private var processBootId: Long? = null
        private var bootClaimedWithoutId = false

        /** Both boot receivers reach this same app process; the device-local marker survives restarts. */
        internal fun claimBootEvent(context: Context): Boolean = synchronized(bootClaimLock) {
            val currentId = try {
                Settings.Global.getLong(context.contentResolver, Settings.Global.BOOT_COUNT, -1L)
            } catch (_: RuntimeException) {
                -1L
            }
            if (currentId < 0L) {
                // Some ROMs do not expose BOOT_COUNT. Do not drop the first real boot event or
                // attempt to read a privileged source; deduplication then stops at process death.
                if (processBootId != null || bootClaimedWithoutId) return false
                bootClaimedWithoutId = true
                Log.w(ALARM_TAG, "boot count unavailable; using process-only deduplication")
                return true
            }
            if (processBootId == currentId) return false
            val marker = AtomicFile(File(context.noBackupFilesDir, "trigger-boot-count"))
            if (tryReadBootCount(marker) == currentId) {
                processBootId = currentId
                bootClaimedWithoutId = false
                return false
            }
            val alreadyClaimedWithoutId = bootClaimedWithoutId
            bootClaimedWithoutId = false
            processBootId = currentId
            val bytes = currentId.toString().toByteArray(Charsets.UTF_8)
            try {
                val stream = marker.startWrite()
                try {
                    stream.write(bytes)
                    marker.finishWrite(stream)
                } catch (e: IOException) {
                    marker.failWrite(stream)
                    throw e
                }
                // finishWrite itself can log a rename/fsync error and still return normally.
                if (!marker.baseFile.readBytes().contentEquals(bytes)) throw IOException("boot marker not committed")
            } catch (_: IOException) {
                Log.w(ALARM_TAG, "boot marker write failed; using process-only deduplication")
            }
            !alreadyClaimedWithoutId
        }

        private fun tryReadBootCount(marker: AtomicFile): Long? = try {
            marker.openRead().bufferedReader().use { it.readLine()?.toLongOrNull() }
        } catch (_: FileNotFoundException) {
            null
        } catch (_: IOException) {
            Log.w(ALARM_TAG, "boot marker read failed")
            null
        }

        internal fun resetProcessBootClaimForTest() = synchronized(bootClaimLock) {
            processBootId = null
            bootClaimedWithoutId = false
        }

        /** Alarm fast path: true when a live in-process host accepted the event itself. */
        fun deliverIfRunning(event: TriggerEvent): Boolean {
            val service = current
            val running = service?.host
            // Callers are not only alarms (clipboard, SMS, intents), so do not reuse ALARM_TAG.
            Log.d(EVENT_TAG, "deliverIfRunning deliver=${running?.isRunning == true}")
            if (service == null || running == null || !running.isRunning) return false
            running.emit(event)
            service.handledEvents.incrementAndGet()
            return true
        }

        fun intent(
            context: Context,
            action: String = ACTION_START,
            allowLocationUpgrade: Boolean = false,
            configure: Intent.() -> Unit = { },
        ): Intent {
            val intent = Intent(context, TriggerService::class.java).setAction(action)
            intent.putExtra(EXTRA_ALLOW_LOCATION_UPGRADE, allowLocationUpgrade)
            intent.configure()
            return intent
        }

        fun start(
            context: Context,
            action: String = ACTION_START,
            allowLocationUpgrade: Boolean = false,
            configure: Intent.() -> Unit = { },
        ): Boolean = if (action == ACTION_SYSTEM_HOOK_READY) notifySystemHookReadinessChanged()
            else startIntent(context, intent(context, action, allowLocationUpgrade, configure))

        /** A readiness notification can only reach an already running, in-process host. */
        internal fun notifySystemHookReadinessChanged(): Boolean {
            val runningHost = current?.host?.takeIf { it.isRunning } ?: return false
            runningHost.refreshAppSource()
            return true
        }

        /** The hook applied a different snapshot; move system-owned rules out of app execution. */
        internal fun notifySystemRuleOwnershipChanged(): Boolean {
            val runningHost = current?.host?.takeIf { it.isRunning } ?: return false
            runningHost.refreshSystemRuleOwnership()
            return true
        }

        /** Returns false when the background service start was rejected by the system. */
        fun startIntent(context: Context, intent: Intent): Boolean = try {
            if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(intent)
            else context.startService(intent)
            true
        } catch (t: Throwable) {
            context.triggerServiceTrace(
                TraceStatus.FAILURE,
                "触发器服务启动失败",
                detail = intent.action.orEmpty(),
                error = t,
            )
            false
        }

        /** Used by screens / jobs after the engine is switched back on. */
        fun ensureStarted(context: Context, allowLocationUpgrade: Boolean = false) {
            // Mark before the async load/start; the card otherwise renders "监听服务未启动"
            // for the gap between enabling the rule and the host publishing its first status.
            TriggerStatus.markServiceStarting()
            ExecutionRuntime.scope.launch {
                val state = withContext(Dispatchers.IO) { AppRuntime.of(context).load() }
                val decision = when {
                    !state.running -> "跳过：引擎开关关闭"
                    state.autoCmds.none { it.enabled } -> "跳过：没有启用的规则"
                    else -> "启动监听"
                }
                com.flowglass.demo.system.EngineDiagnostics.recordDecision(context, decision)
                if (state.running && state.autoCmds.any { it.enabled }) {
                    // A rejected background start can leave hook events on disk; this start is in
                    // the foreground and is the allowed moment to drain them.
                    val action = if (PendingSystemEvents.isNotEmpty(context)) ACTION_REPLAY_PENDING else ACTION_START
                    start(context, action, allowLocationUpgrade = allowLocationUpgrade)
                }
            }
        }

    }
}

internal fun Intent.putAlarmEvent(
    ruleId: String,
    cmdId: Long,
    triggerIndex: Int,
    triggerName: String,
    time: String,
): Intent = apply {
    putExtra("rule_id", ruleId)
    putExtra("cmd_id", cmdId)
    putExtra("trigger_index", triggerIndex)
    putExtra("trigger_name", triggerName)
    putExtra("time", time)
}

/** Wire -> engine boundary; internal so [TriggerServiceEventMappingTest] can pin the mapping. */
internal fun Intent.toTriggerEvent(
    occurredAtEpochMs: Long = 0L,
    enqueuedAtEpochMs: Long = 0L,
): TriggerEvent? = when (action) {
    TriggerService.ACTION_BOOT -> TriggerEvent(
        TriggerKinds.BOOT_COMPLETED, TriggerSource.BOOT, System.currentTimeMillis(),
    )
    TriggerService.ACTION_SYSTEM_HOOK_READY -> null
    TriggerService.ACTION_SYSTEM_FOREGROUND -> {
        val packageName = getStringExtra(SystemHookProtocol.EXTRA_PACKAGE) ?: return null
        val userId = getIntExtra(SystemHookProtocol.EXTRA_USER, 0).coerceIn(0, 999_999)
        val identity = if (userId == 0) packageName else "$packageName@$userId"
        TriggerEvent(
            kind = TriggerKinds.APP,
            source = TriggerSource.APP,
            atEpochMs = occurredAtEpochMs.takeIf { it > 0L }
                ?: getLongExtra(SystemHookProtocol.EXTRA_TIME, System.currentTimeMillis()),
            data = mapOf(
                "app" to identity,
                "app.user" to userId.toString(),
            ),
            enqueuedAtEpochMs = enqueuedAtEpochMs,
        )
    }
    TriggerService.ACTION_SYSTEM_EVENT -> {
        val event = getStringExtra(SystemHookProtocol.EXTRA_EVENT) ?: return null
        val eventTime = occurredAtEpochMs.takeIf { it > 0L }
            ?: getLongExtra(SystemHookProtocol.EXTRA_TIME, System.currentTimeMillis())
        val systemUiSource = getStringExtra(SystemHookProtocol.EXTRA_EVENT_SOURCE) ==
            SystemHookProtocol.EVENT_SOURCE_SYSTEM_UI
        if (event == SystemHookProtocol.EVENT_UI_QS_TILE) {
            val label = getStringExtra(SystemHookProtocol.EXTRA_PAYLOAD)
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?: return null
            return TriggerEvent(
                kind = TriggerKinds.QS_TILE,
                source = TriggerSource.SYSTEM_UI,
                atEpochMs = eventTime,
                enqueuedAtEpochMs = enqueuedAtEpochMs,
                data = mapOf(
                    "click.scope" to "systemui",
                    "click.package" to "com.android.systemui",
                    "click.text" to label,
                    "click.viewId" to "",
                    "click.class" to "",
                ),
            )
        }
        if (event == SystemHookProtocol.EVENT_UI_SHADE) {
            val state = getStringExtra(SystemHookProtocol.EXTRA_PAYLOAD) ?: return null
            if (state != "expanded" && state != "collapsed") return null
            return TriggerEvent(
                kind = TriggerKinds.SHADE,
                source = TriggerSource.SYSTEM_UI,
                atEpochMs = eventTime,
                enqueuedAtEpochMs = enqueuedAtEpochMs,
                data = mapOf("shade.state" to state),
            )
        }
        if (event == SystemHookProtocol.EVENT_KEYGUARD_LOCKED ||
            event == SystemHookProtocol.EVENT_KEYGUARD_UNLOCKED
        ) {
            // The wire speaks `keyguard_locked`/`keyguard_unlocked`; `trigger.keyguard` matches
            // the canonical `locked`/`unlocked` values from BuiltInComponents.
            val state = if (event == SystemHookProtocol.EVENT_KEYGUARD_LOCKED) "locked" else "unlocked"
            return TriggerEvent(
                kind = TriggerKinds.KEYGUARD,
                source = if (systemUiSource) TriggerSource.SYSTEM_UI else TriggerSource.SYSTEM,
                atEpochMs = eventTime,
                enqueuedAtEpochMs = enqueuedAtEpochMs,
                data = mapOf("event" to state),
            )
        }
        if (event == SystemHookProtocol.EVENT_BACK_NAV_START ||
            event == SystemHookProtocol.EVENT_BACK_NAV_DONE
        ) {
            val kind = if (event == SystemHookProtocol.EVENT_BACK_NAV_START) {
                TriggerKinds.BACK_NAV_START
            } else {
                TriggerKinds.BACK_NAV_DONE
            }
            return TriggerEvent(
                kind = kind,
                source = TriggerSource.SYSTEM,
                atEpochMs = eventTime,
                enqueuedAtEpochMs = enqueuedAtEpochMs,
                data = buildMap {
                    put("event", if (kind == TriggerKinds.BACK_NAV_START) "started" else "done")
                    getStringExtra(SystemHookProtocol.EXTRA_PAYLOAD)?.let { payload ->
                        val parts = payload.split('|', limit = 2)
                        parts.getOrNull(0)?.takeIf { it.isNotEmpty() }?.let { put("back.triggered", it) }
                        parts.getOrNull(1)?.takeIf { it.isNotEmpty() }?.let { put("back.type", it) }
                    }
                },
            )
        }
        if (event == SystemHookProtocol.EVENT_KEY_DOWN ||
            event == SystemHookProtocol.EVENT_KEY_GESTURE ||
            event == SystemHookProtocol.EVENT_KEY_COMBINE
        ) {
            val code = getIntExtra(SystemHookProtocol.EXTRA_KEY_CODE, -1)
            if (code !in 1..1023) return null
            if (event == SystemHookProtocol.EVENT_KEY_COMBINE) {
                val second = getIntExtra(SystemHookProtocol.EXTRA_KEY_CODE2, -1)
                if (second !in 1..1023) return null
                return TriggerEvent(
                    kind = TriggerKinds.KEY_COMBINE,
                    source = TriggerSource.SYSTEM,
                    atEpochMs = eventTime,
                    enqueuedAtEpochMs = enqueuedAtEpochMs,
                    data = mapOf(
                        "key.code" to code.toString(),
                        "key.name" to KeyCodeNames.label(code),
                        "key.code1" to code.toString(),
                        "key.code2" to second.toString(),
                        "key.name2" to KeyCodeNames.label(second),
                    ),
                )
            }
            val data = mutableMapOf(
                "key.code" to code.toString(),
                "key.name" to KeyCodeNames.label(code),
            )
            if (event == SystemHookProtocol.EVENT_KEY_GESTURE) {
                val gesture = getStringExtra(SystemHookProtocol.EXTRA_KEY_GESTURE) ?: return null
                if (gesture !in SystemHookProtocol.KEY_GESTURES) return null
                data["key.gesture"] = gesture
                data["key.press"] = getIntExtra(SystemHookProtocol.EXTRA_KEY_PRESS, 1)
                    .coerceIn(1, 3).toString()
                return TriggerEvent(
                    TriggerKinds.KEY_GESTURE, TriggerSource.SYSTEM, eventTime, data,
                    enqueuedAtEpochMs = enqueuedAtEpochMs,
                )
            }
            return TriggerEvent(
                TriggerKinds.KEY_DOWN, TriggerSource.SYSTEM, eventTime, data,
                enqueuedAtEpochMs = enqueuedAtEpochMs,
            )
        }
        val packageName = getStringExtra(SystemHookProtocol.EXTRA_PACKAGE) ?: return null
        val userId = getIntExtra(SystemHookProtocol.EXTRA_USER, -1)
        if (userId !in 0..999_999) return null
        val identity = if (userId == 0) packageName else "$packageName@$userId"
        val lifecycleEvent = when (event) {
            SystemHookProtocol.EVENT_ACTIVITY_STARTED -> "started"
            SystemHookProtocol.EVENT_ACTIVITY_STOPPED -> "stopped"
            SystemHookProtocol.EVENT_ACTIVITY_DESTROYED -> "destroyed"
            SystemHookProtocol.EVENT_TASK_REMOVED -> "removed"
            SystemHookProtocol.EVENT_AUDIO_FOCUS_GAINED -> "gained"
            SystemHookProtocol.EVENT_AUDIO_FOCUS_LOST -> "lost"
            SystemHookProtocol.EVENT_IME_SHOWN -> "shown"
            SystemHookProtocol.EVENT_IME_HIDDEN -> "hidden"
            else -> null        }
        val kind = when (event) {
            SystemHookProtocol.EVENT_PROCESS_STARTED -> TriggerKinds.APP_PROCESS_STARTED
            SystemHookProtocol.EVENT_PROCESS_ENDED -> TriggerKinds.APP_PROCESS_ENDED
            SystemHookProtocol.EVENT_APP_CRASH -> TriggerKinds.APP_CRASH
            SystemHookProtocol.EVENT_APP_ANR -> TriggerKinds.APP_ANR
            SystemHookProtocol.EVENT_MEDIA_PLAYING -> TriggerKinds.MEDIA_PLAYING
            SystemHookProtocol.EVENT_MEDIA_PAUSED -> TriggerKinds.MEDIA_PAUSED
            SystemHookProtocol.EVENT_MEDIA_STOPPED -> TriggerKinds.MEDIA_STOPPED
            SystemHookProtocol.EVENT_FOREGROUND_SERVICE_STARTED -> TriggerKinds.FOREGROUND_SERVICE_STARTED
            SystemHookProtocol.EVENT_FOREGROUND_SERVICE_STOPPED -> TriggerKinds.FOREGROUND_SERVICE_STOPPED
            SystemHookProtocol.EVENT_ACTIVITY_STARTED,
            SystemHookProtocol.EVENT_ACTIVITY_STOPPED,
            SystemHookProtocol.EVENT_ACTIVITY_DESTROYED -> TriggerKinds.ACTIVITY
            SystemHookProtocol.EVENT_TASK_REMOVED -> TriggerKinds.TASK_REMOVED
            SystemHookProtocol.EVENT_AUDIO_FOCUS_GAINED,
            SystemHookProtocol.EVENT_AUDIO_FOCUS_LOST -> TriggerKinds.AUDIO_FOCUS
            SystemHookProtocol.EVENT_IME_SHOWN,
            SystemHookProtocol.EVENT_IME_HIDDEN -> TriggerKinds.IME_VISIBILITY
            SystemHookProtocol.EVENT_SHORTCUT_STARTED -> TriggerKinds.DYNAMIC_SHORTCUT
            else -> return null
        }
        val data = buildMap {
            put("app", identity)
            put("app.user", userId.toString())
            put("event", lifecycleEvent ?: event)
            when (event) {
                SystemHookProtocol.EVENT_AUDIO_FOCUS_GAINED,
                SystemHookProtocol.EVENT_AUDIO_FOCUS_LOST ->
                    lifecycleEvent?.let { put("audio.state", it) }
                SystemHookProtocol.EVENT_IME_SHOWN,
                SystemHookProtocol.EVENT_IME_HIDDEN ->
                    lifecycleEvent?.let { put("ime.state", it) }
            }
            getStringExtra(SystemHookProtocol.EXTRA_ACTIVITY_CLASS)
                ?.takeIf { it.isNotBlank() }
                ?.let { put("activity.class", it) }
            getStringExtra(SystemHookProtocol.EXTRA_PAYLOAD)
                ?.takeIf { it.isNotBlank() }
                ?.let { put("shortcut.id", it) }
        }
        TriggerEvent(
            kind = kind,
            source = TriggerSource.SYSTEM,
            atEpochMs = eventTime,
            enqueuedAtEpochMs = enqueuedAtEpochMs,
            data = data,
        )
    }
    TriggerService.ACTION_INTENT -> {
        // Empty token is the open mode; it must still reach the dispatcher so open rules can
        // match. A missing extra is treated the same as an explicitly empty one.
        val token = getStringExtra(IntentTriggerReceiver.EXTRA_INTENT_TOKEN).orEmpty()
        TriggerEvent(
            kind = TriggerKinds.INTENT_RECEIVED,
            source = TriggerSource.INTENT,
            atEpochMs = System.currentTimeMillis(),
            data = mapOf(
                "intent.token" to token,
                "intent.action" to getStringExtra(IntentTriggerReceiver.EXTRA_INTENT_ACTION).orEmpty(),
                "intent.data" to getStringExtra(IntentTriggerReceiver.EXTRA_INTENT_DATA).orEmpty(),
                "intent.extras" to getStringExtra(IntentTriggerReceiver.EXTRA_INTENT_EXTRAS).orEmpty(),
            ),
        )
    }
    TriggerService.ACTION_TILE -> TriggerEvent(
        kind = TriggerKinds.QUICK_SETTING,
        source = TriggerSource.TILE,
        atEpochMs = System.currentTimeMillis(),
    )
    TriggerService.ACTION_SHARE -> TriggerEvent(
        kind = TriggerKinds.SHARE_RECEIVED,
        source = TriggerSource.SHARE,
        atEpochMs = System.currentTimeMillis(),
        data = mapOf(
            "share.text" to getStringExtra(ShareReceiverActivity.EXTRA_SHARE_TEXT).orEmpty(),
            "share.uri" to getStringExtra(ShareReceiverActivity.EXTRA_SHARE_URI).orEmpty(),
            "share.mime" to getStringExtra(ShareReceiverActivity.EXTRA_SHARE_MIME).orEmpty(),
        ),
    )
    TriggerService.ACTION_SMS -> TriggerEvent(
        kind = TriggerKinds.SMS_RECEIVED,
        source = TriggerSource.SMS,
        atEpochMs = System.currentTimeMillis(),
        data = mapOf(
            "sms.sender" to getStringExtra(SmsTriggerReceiver.EXTRA_SMS_SENDER).orEmpty(),
            "sms.body" to getStringExtra(SmsTriggerReceiver.EXTRA_SMS_BODY).orEmpty(),
            "sms.timestamp" to getLongExtra(SmsTriggerReceiver.EXTRA_SMS_TIMESTAMP, System.currentTimeMillis()).toString(),
        ),
    )
    TriggerService.ACTION_BROWSER -> TriggerEvent(
        kind = TriggerKinds.BROWSER_INTERCEPT,
        source = TriggerSource.BROWSER,
        atEpochMs = System.currentTimeMillis(),
        data = mapOf(
            "browser.url" to getStringExtra(TriggerService.EXTRA_BROWSER_URL).orEmpty(),
            "browser.host" to getStringExtra(TriggerService.EXTRA_BROWSER_HOST).orEmpty(),
            "browser.scheme" to getStringExtra(TriggerService.EXTRA_BROWSER_SCHEME).orEmpty(),
            "browser.source" to getStringExtra(TriggerService.EXTRA_BROWSER_SOURCE).orEmpty(),
        ),
    )
    TriggerService.ACTION_EVENT -> {
        val ruleId = getStringExtra("rule_id") ?: return null
        val index = getIntExtra("trigger_index", -1).takeIf { it >= 0 } ?: return null
        val time = getStringExtra("time") ?: return null
        TriggerEvent(
            kind = TriggerKinds.TIME,
            source = TriggerSource.TIME,
            atEpochMs = System.currentTimeMillis(),
            data = mapOf(
                "time" to time,
                "zone_offset_minutes" to
                    (java.util.TimeZone.getDefault().getOffset(System.currentTimeMillis()) / 60_000).toString(),
            ),
            targetRuleId = ruleId,
            targetTriggerIndex = index,
        )
    }
    else -> null
}

/** Re-arm one time trigger after a rejected cold start; scheduling does not start the service. */
internal fun rescheduleTimeRule(
    context: Context,
    rule: TriggerRule,
    triggerIndex: Int,
    exact: Boolean,
): Boolean {
    val binding = TriggerPlan.timeBindings(listOf(rule))
        .firstOrNull { it.triggerIndex == triggerIndex } ?: return false
    return AlarmScheduler(context).scheduleNext(binding, exact)
}

/** Exact or inexact alarm delivery; always restarts the foreground service with the event. */
class TriggerAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_ALARM) return
        val ruleId = intent.getStringExtra(EXTRA_RULE_ID) ?: return
        val index = intent.getIntExtra(EXTRA_TRIGGER_INDEX, -1)
        if (index < 0) return
        val time = intent.getStringExtra(EXTRA_TIME) ?: formatLocalNow()
        val triggerName = intent.getStringExtra(EXTRA_TRIGGER_NAME).orEmpty()
        val cmdId = intent.getLongExtra(EXTRA_CMD_ID, 0L)
        val now = System.currentTimeMillis()
        val offset = java.util.TimeZone.getDefault().getOffset(now) / 60_000

        // If the process and host are still alive, hand the event straight to the running
        // dispatcher. Starting a foreground service from the background is restricted on
        // Android 12+ (especially without the exact-alarm exemption) and must not be the
        // default path for every alarm.
        val event = TriggerEvent(
            kind = TriggerKinds.TIME,
            source = TriggerSource.TIME,
            atEpochMs = now,
            data = mapOf("time" to time, "zone_offset_minutes" to offset.toString()),
            targetRuleId = ruleId,
            targetTriggerIndex = index,
        )
        if (TriggerService.deliverIfRunning(event)) {
            Log.i(TriggerService.ALARM_TAG, "alarm delivered by fast path")
            return
        }

        Log.i(TriggerService.ALARM_TAG, "alarm taking slow path: startForegroundService")
        val started = TriggerService.start(context, TriggerService.ACTION_EVENT) {
            putAlarmEvent(
                ruleId = ruleId,
                cmdId = cmdId,
                triggerIndex = index,
                triggerName = triggerName,
                time = time,
            )
        }
        Log.i(TriggerService.ALARM_TAG, "slow path startForegroundService accepted=$started")
        if (!started) recordStartFailure(context, cmdId, ruleId, index, triggerName)
    }

    private fun recordStartFailure(
        context: Context,
        cmdId: Long,
        ruleId: String,
        triggerIndex: Int,
        triggerName: String,
    ) {
        Log.w(TriggerService.ALARM_TAG, "recording start failure cmd=$cmdId trigger=$triggerName")
        val pending = runCatching { goAsync() }.getOrNull()
        ExecutionRuntime.scope.launch {
            try {
                val state = withContext(Dispatchers.IO) { AppRuntime.of(context).load() }
                withContext(Dispatchers.Main.immediate) {
                    // The one-shot alarm that just fired is gone. Re-arm the next occurrence from
                    // the persisted rule even when the cold-start was rejected, so a later date is
                    // not silently lost. This only schedules an alarm; it does not bypass the
                    // background-start restriction that caused the failure.
                    val rule = state.autoCmds
                        .firstOrNull { it.id == cmdId || it.toTriggerRule().id == ruleId }
                        ?.toTriggerRule()
                    if (rule != null && rule.enabled && rule.permissionsGranted(context)) {
                        val armed = rescheduleTimeRule(
                            context,
                            rule,
                            triggerIndex,
                            canScheduleExactAlarms(context),
                        )
                        Log.i(TriggerService.ALARM_TAG, "cold-start recovery re-armed=$armed rule=${rule.id}")
                    }
                    state.recordTriggerFailure(
                        cmdId,
                        "触发：${triggerName.ifBlank { "时间" }}",
                        "定时触发未能启动后台服务，请授予精确闹钟权限",
                    )
                    AppRuntime.of(context).requestSave { state.snapshot() }
                }
            } catch (_: Throwable) {
            } finally {
                runCatching { pending?.finish() }
            }
        }
    }

    private fun formatLocalNow(): String {
        val calendar = java.util.Calendar.getInstance()
        return "%02d:%02d".format(calendar.get(java.util.Calendar.HOUR_OF_DAY), calendar.get(java.util.Calendar.MINUTE))
    }

    companion object {
        const val ACTION_ALARM = "com.flowglass.demo.trigger.ALARM"
        const val EXTRA_RULE_ID = "rule_id"
        const val EXTRA_CMD_ID = "cmd_id"
        const val EXTRA_TRIGGER_INDEX = "trigger_index"
        const val EXTRA_TRIGGER_NAME = "trigger_name"
        const val EXTRA_TIME = "time"
    }
}

/**
 * system_server 侧的显式开机广播（ROM 拦掉 BOOT_COMPLETED 时的替代路径）。
 * 用 android.permission.DUMP 保护：只有 system / shell 持有。
 */
class SystemBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != com.flowglass.demo.xposed.SystemBootPing.ACTION_BOOT) return
        com.flowglass.demo.system.EngineDiagnostics.recordBoot(context)
        TriggerService.start(context, TriggerService.ACTION_BOOT)
    }
}

class TriggerBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED) {
            com.flowglass.demo.system.EngineDiagnostics.recordBoot(context)
            TriggerService.start(context, TriggerService.ACTION_BOOT)
        }
    }
}

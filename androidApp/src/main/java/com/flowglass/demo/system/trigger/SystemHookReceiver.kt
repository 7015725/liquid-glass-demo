package com.flowglass.demo.system.trigger

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.flowglass.demo.system.SystemHookSettings
import com.flowglass.demo.system.SystemUiSettings
import com.flowglass.demo.system.log.DiagnosticChannel
import com.flowglass.demo.system.log.DiagnosticLevel
import com.flowglass.demo.system.log.FlowLog
import com.flowglass.demo.ui.AppRuntime
import com.flowglass.engine.log.TraceEvent
import com.flowglass.engine.log.TraceKind
import com.flowglass.engine.log.TraceLevel
import com.flowglass.engine.log.TraceStatus
import com.flowglass.engine.log.newTraceId
import com.flowglass.engine.trigger.SystemRunReport
import com.flowglass.engine.trigger.SystemRunReportCodec
import com.flowglass.demo.system.clipboard.ClipboardArchive
import com.flowglass.demo.system.clipboard.ClipboardCaptureSource
import com.flowglass.demo.system.clipboard.ClipboardPayload
import com.flowglass.demo.system.clipboard.ClipboardTriggerDispatch
import com.flowglass.demo.system.clipboard.UNKNOWN_CLIP_ORIGINAL_LENGTH
import com.flowglass.demo.xposed.SystemHookFamily
import com.flowglass.demo.xposed.SystemHookProtocol

/**
 * Receives the protected explicit broadcast sent by the system-framework hook.
 *
 * P0 carries process start/end and app crash/ANR events through [SystemHookProtocol.ACTION_EVENT].
 * The old [SystemHookProtocol.ACTION_FOREGROUND] path remains accepted so an app update does not
 * break an older loaded hook.
 */
class SystemHookReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == SystemHookProtocol.ACTION_LOADED) {
            val hookCount = intent.getIntExtra(SystemHookProtocol.EXTRA_HOOKS, -1)
            val families = intent.getIntExtra(
                SystemHookProtocol.EXTRA_AVAILABLE_FAMILIES,
                com.flowglass.demo.xposed.SystemHookFamily.defaultMask,
            )
            // Always answer LOADED so a restarted hook learns the current switch after the app
            // process survived. SystemHookSettings.send() still drops the identical reply if it
            // was already sent within two seconds, so repeated LOADED cannot flood.
            val candidateCounts = SystemHookProtocol.decodeCandidateCounts(
                intent.getStringExtra(SystemHookProtocol.EXTRA_CANDIDATE_REPORT),
            )
            val bridgeType = intent.getStringExtra(SystemHookProtocol.EXTRA_BRIDGE_TYPE).orEmpty()
            SystemHookSettings.markLoaded(context, hookCount, families, candidateCounts, bridgeType)
            if (FlowLog.isChannelEnabled(DiagnosticChannel.HOOK)) {
                FlowLog.hook(
                    DiagnosticLevel.INFO,
                    "SystemHook",
                    "模块已加载 hooks=$hookCount families=0x${families.toString(16)}",
                )
            }
            SystemHookSettings.broadcastState(context)
            // The hook holds the rule snapshot in memory only; a framework restart starts empty.
            com.flowglass.demo.system.SystemRulePublisher.announce(context)
            return
        }
        if (intent.action == SystemHookProtocol.ACTION_HEARTBEAT) {
            val hookCount = intent.getIntExtra(SystemHookProtocol.EXTRA_HOOKS, -1)
            val families = intent.getIntExtra(
                SystemHookProtocol.EXTRA_AVAILABLE_FAMILIES,
                com.flowglass.demo.xposed.SystemHookFamily.defaultMask,
            )
            val candidateCounts = SystemHookProtocol.decodeCandidateCounts(
                intent.getStringExtra(SystemHookProtocol.EXTRA_CANDIDATE_REPORT),
            )
            val bridgeType = intent.getStringExtra(SystemHookProtocol.EXTRA_BRIDGE_TYPE).orEmpty()
            SystemHookSettings.markHeartbeat(context, hookCount, families, candidateCounts, bridgeType)
            return
        }
        if (intent.action == SystemHookProtocol.ACTION_RUNTIME_STATUS) {
            val rulesCount = intent.getIntExtra(SystemHookProtocol.EXTRA_RUNTIME_RULES, 0)
            val systemRulesCount = intent.getIntExtra(SystemHookProtocol.EXTRA_RUNTIME_SYSTEM_RULES, 0)
            val runtimeVersion = intent.getLongExtra(SystemHookProtocol.EXTRA_RUNTIME_VERSION, 0)
            val versionChanged = SystemHookSettings.recordRuntimeStatus(
                context = context,
                rules = rulesCount,
                systemRules = systemRulesCount,
                version = runtimeVersion,
                keyAt = intent.getLongExtra(SystemHookProtocol.EXTRA_RUNTIME_KEY_AT, 0),
                keyLabel = intent.getStringExtra(SystemHookProtocol.EXTRA_RUNTIME_KEY_LABEL).orEmpty(),
                result = intent.getStringExtra(SystemHookProtocol.EXTRA_RUNTIME_RESULT).orEmpty(),
            )
            if (versionChanged && FlowLog.isChannelEnabled(DiagnosticChannel.HOOK)) {
                FlowLog.hook(
                    DiagnosticLevel.INFO,
                    "SystemHook",
                    "运行时规则状态更新 version=$runtimeVersion rules=$rulesCount systemRules=$systemRulesCount",
                )
            }
            // A newly applied snapshot changes who owns the rule. Ask a live host to move the
            // rule out of app execution immediately instead of waiting for the next edit.
            if (versionChanged) TriggerService.notifySystemRuleOwnershipChanged()
            return
        }
        if (intent.action == SystemHookProtocol.ACTION_RESULT) {
            receiveResult(context, intent)
            return
        }
        if (intent.action == SystemHookProtocol.ACTION_EVENT) {
            receiveEvent(context, intent)
            return
        }
        // Compatibility with an older hook that only knew the foreground action.
        if (intent.action != SystemHookProtocol.ACTION_FOREGROUND) return
        receiveForeground(context, intent)
    }

    /**
     * Logs a rule the system side already ran. Best-effort by design: the actions are done, so a
     * storage failure must never turn into a retry.
     */
    private fun receiveResult(context: Context, intent: Intent) {
        val report = SystemRunReportCodec.decode(
            intent.getStringExtra(SystemHookProtocol.EXTRA_RESULT_JSON),
        ) ?: return
        val status = when (report.status) {
            SystemRunReport.STATUS_SUCCESS -> TraceStatus.SUCCESS
            SystemRunReport.STATUS_APP_ONLY -> TraceStatus.SKIPPED
            else -> TraceStatus.FAILURE
        }
        if (FlowLog.isChannelEnabled(DiagnosticChannel.HOOK)) {
            val level = if (status == TraceStatus.FAILURE) DiagnosticLevel.WARN else DiagnosticLevel.INFO
            val extra = report.detail.take(160).takeIf { it.isNotBlank() }?.let { " detail=$it" }.orEmpty()
            FlowLog.hook(
                level,
                "SystemHook",
                "系统侧执行结果 rule=${report.ruleName} status=${report.status} durationMs=${report.durationMs} steps=${report.steps}$extra",
            )
        }
        runCatching {
            AppRuntime.of(context).logStore.record(
                TraceEvent(
                    traceId = newTraceId(),
                    atEpochMs = report.atEpochMs.takeIf { it > 0 } ?: System.currentTimeMillis(),
                    kind = TraceKind.RUN,
                    status = status,
                    level = if (status == TraceStatus.FAILURE) TraceLevel.WARN else TraceLevel.INFO,
                    source = "SYSTEM_SIDE",
                    ruleId = report.ruleId,
                    ruleName = report.ruleName,
                    message = when (status) {
                        TraceStatus.SUCCESS -> "系统侧执行完成"
                        TraceStatus.SKIPPED -> "规则需要应用侧执行"
                        else -> "系统侧执行失败"
                    },
                    detail = buildString {
                        append("耗时 ").append(report.durationMs).append(" ms")
                        if (report.steps > 0) append(" · ").append(report.steps).append(" 个动作")
                        if (report.detail.isNotBlank()) append(" · ").append(report.detail)
                    },
                ),
            )
        }
    }

    private fun receiveEvent(context: Context, intent: Intent) {
        val event = intent.getStringExtra(SystemHookProtocol.EXTRA_EVENT) ?: return
        if (event == SystemHookProtocol.EVENT_FOREGROUND) {
            receiveForeground(context, intent)
            return
        }
        if (event == SystemHookProtocol.EVENT_CLIPBOARD_CHANGED) {
            val text = intent.getStringExtra(SystemHookProtocol.EXTRA_CLIP_TEXT) ?: return
            if (text.isBlank()) return
            // Older loaded hooks send neither field. Keep that distinct from confirmed completeness.
            val originalLength = intent.getIntExtra(
                SystemHookProtocol.EXTRA_CLIP_ORIGINAL_LENGTH, UNKNOWN_CLIP_ORIGINAL_LENGTH,
            ).takeIf { it >= text.length } ?: UNKNOWN_CLIP_ORIGINAL_LENGTH
            val payload = ClipboardPayload(
                content = text,
                originalLength = originalLength,
                packageName = intent.getStringExtra(SystemHookProtocol.EXTRA_PACKAGE).orEmpty(),
                userId = intent.getIntExtra(SystemHookProtocol.EXTRA_USER, 0).coerceIn(0, 999_999),
                mimeType = intent.getStringExtra(SystemHookProtocol.EXTRA_CLIP_MIME).orEmpty()
                    .ifBlank { "text/plain" },
                label = intent.getStringExtra(SystemHookProtocol.EXTRA_CLIP_LABEL).orEmpty(),
                source = ClipboardCaptureSource.SYSTEM_HOOK,
                atEpochMs = intent.getLongExtra(
                    SystemHookProtocol.EXTRA_TIME,
                    System.currentTimeMillis(),
                ),
                truncated = originalLength != UNKNOWN_CLIP_ORIGINAL_LENGTH &&
                    (originalLength > text.length || intent.getBooleanExtra(SystemHookProtocol.EXTRA_CLIP_TRUNCATED, false)),
            )
            val pending = goAsync()
            ClipboardArchive.recordFromSystem(context, payload) { recorded ->
                try {
                    if (recorded) ClipboardTriggerDispatch.deliver(context, payload)
                } finally {
                    pending.finish()
                }
            }
            return
        }
        if (event == SystemHookProtocol.EVENT_UI_QS_TILE ||
            event == SystemHookProtocol.EVENT_UI_SHADE
        ) {
            val family = if (event == SystemHookProtocol.EVENT_UI_QS_TILE) {
                SystemHookFamily.QS_TILE
            } else {
                SystemHookFamily.SHADE
            }
            if (SystemUiSettings.families(context) and family.mask == 0) return
            val occurredAt = intent.occurredAt()
            val payload = intent.getStringExtra(SystemHookProtocol.EXTRA_PAYLOAD)
            SystemEventCache.recordSystemUi(event, payload, occurredAt)
            startOrQueue(context, TriggerService.ACTION_SYSTEM_EVENT, occurredAt) {
                putExtra(SystemHookProtocol.EXTRA_EVENT, event)
                putExtra(SystemHookProtocol.EXTRA_TIME, occurredAt)
                payload?.let {
                    putExtra(SystemHookProtocol.EXTRA_PAYLOAD, it)
                }
                putExtra(SystemHookProtocol.EXTRA_EVENT_SOURCE, SystemHookProtocol.EVENT_SOURCE_SYSTEM_UI)
            }
            return
        }
        if (event == SystemHookProtocol.EVENT_KEYGUARD_LOCKED ||
            event == SystemHookProtocol.EVENT_KEYGUARD_UNLOCKED
        ) {
            val fromSystemUi = intent.getStringExtra(SystemHookProtocol.EXTRA_EVENT_SOURCE) ==
                SystemHookProtocol.EVENT_SOURCE_SYSTEM_UI
            if (fromSystemUi) {
                if (SystemUiSettings.families(context) and SystemHookFamily.KEYGUARD.mask == 0) return
            } else if (!hasRuleConsumer(context, SystemHookFamily.KEYGUARD)) {
                return
            }
            val occurredAt = intent.occurredAt()
            startOrQueue(context, TriggerService.ACTION_SYSTEM_EVENT, occurredAt) {
                putExtra(SystemHookProtocol.EXTRA_EVENT, event)
                putExtra(SystemHookProtocol.EXTRA_TIME, occurredAt)
                if (fromSystemUi) {
                    putExtra(
                        SystemHookProtocol.EXTRA_EVENT_SOURCE,
                        SystemHookProtocol.EVENT_SOURCE_SYSTEM_UI,
                    )
                }
            }
            return
        }
        if (event == SystemHookProtocol.EVENT_BACK_NAV_START ||
            event == SystemHookProtocol.EVENT_BACK_NAV_DONE
        ) {
            if (!hasRuleConsumer(context, SystemHookFamily.BACK_NAV)) return
            val occurredAt = intent.occurredAt()
            startOrQueue(context, TriggerService.ACTION_SYSTEM_EVENT, occurredAt) {
                putExtra(SystemHookProtocol.EXTRA_EVENT, event)
                putExtra(SystemHookProtocol.EXTRA_TIME, occurredAt)
                intent.getStringExtra(SystemHookProtocol.EXTRA_PAYLOAD)?.let {
                    putExtra(SystemHookProtocol.EXTRA_PAYLOAD, it)
                }
            }
            return
        }
        if (event in KEY_EVENTS) {
            val code = intent.getIntExtra(SystemHookProtocol.EXTRA_KEY_CODE, -1)
            if (code !in 1..1023) return
            val gesture = intent.getStringExtra(SystemHookProtocol.EXTRA_KEY_GESTURE)
            if (event == SystemHookProtocol.EVENT_KEY_GESTURE) {
                if (gesture == null || gesture !in SystemHookProtocol.KEY_GESTURES) return
            }
            val second = intent.getIntExtra(SystemHookProtocol.EXTRA_KEY_CODE2, -1)
            if (event == SystemHookProtocol.EVENT_KEY_COMBINE && second !in 1..1023) return
            if (!hasRuleConsumer(context, SystemHookFamily.KEYS)) return
            val occurredAt = intent.occurredAt()
            startOrQueue(context, TriggerService.ACTION_SYSTEM_EVENT, occurredAt) {
                putExtra(SystemHookProtocol.EXTRA_EVENT, event)
                putExtra(SystemHookProtocol.EXTRA_KEY_CODE, code)
                if (event == SystemHookProtocol.EVENT_KEY_COMBINE) {
                    putExtra(SystemHookProtocol.EXTRA_KEY_CODE2, second)
                }
                if (event == SystemHookProtocol.EVENT_KEY_GESTURE) {
                    putExtra(SystemHookProtocol.EXTRA_KEY_GESTURE, gesture)
                    putExtra(
                        SystemHookProtocol.EXTRA_KEY_PRESS,
                        intent.getIntExtra(SystemHookProtocol.EXTRA_KEY_PRESS, 1),
                    )
                }
                putExtra(SystemHookProtocol.EXTRA_TIME, occurredAt)
            }
            return
        }
        if (event !in SUPPORTED_EVENTS) return
        val packageName = intent.getStringExtra(SystemHookProtocol.EXTRA_PACKAGE) ?: return
        if (!PACKAGE_PATTERN.matches(packageName)) return
        val userId = intent.getIntExtra(SystemHookProtocol.EXTRA_USER, -1)
        if (userId !in 0..999_999) return
        val family = familyOf(event) ?: return
        val occurredAt = intent.occurredAt()
        val activityClass = intent.getStringExtra(SystemHookProtocol.EXTRA_ACTIVITY_CLASS)
        val payload = intent.getStringExtra(SystemHookProtocol.EXTRA_PAYLOAD)
        // The cache feeds hook-backed conditions later; the broadcast already woke this process,
        // so keep it accurate even when no rule starts the foreground service.
        SystemEventCache.record(event, packageName, userId, occurredAt, activityClass, payload)
        if (!hasRuleConsumer(context, family)) return
        startOrQueue(context, TriggerService.ACTION_SYSTEM_EVENT, occurredAt) {
            putExtra(SystemHookProtocol.EXTRA_EVENT, event)
            putExtra(SystemHookProtocol.EXTRA_PACKAGE, packageName)
            putExtra(SystemHookProtocol.EXTRA_USER, userId)
            putExtra(SystemHookProtocol.EXTRA_TIME, occurredAt)
            if (!activityClass.isNullOrBlank()) {
                putExtra(SystemHookProtocol.EXTRA_ACTIVITY_CLASS, activityClass)
            }
            payload?.let {
                putExtra(SystemHookProtocol.EXTRA_PAYLOAD, it)
            }
        }
    }

    private fun receiveForeground(context: Context, intent: Intent) {
        val packageName = intent.getStringExtra(SystemHookProtocol.EXTRA_PACKAGE) ?: return
        if (!PACKAGE_PATTERN.matches(packageName)) return
        val userId = intent.getIntExtra(SystemHookProtocol.EXTRA_USER, 0)
        if (userId !in 0..999_999) return
        val occurredAt = intent.occurredAt()
        SystemEventCache.recordForeground(packageName, userId, occurredAt)
        if (!hasRuleConsumer(context, SystemHookFamily.FOREGROUND)) return
        startOrQueue(context, TriggerService.ACTION_SYSTEM_FOREGROUND, occurredAt) {
            putExtra(SystemHookProtocol.EXTRA_PACKAGE, packageName)
            putExtra(SystemHookProtocol.EXTRA_USER, userId)
            putExtra(SystemHookProtocol.EXTRA_TIME, occurredAt)
        }
    }

    /**
     * The hook only emits families an enabled rule subscribed to, but a just-changed configuration
     * can still deliver an event nobody consumes. Starting the foreground service for it only
     * writes a start/stop pair and wakes the process; skip it instead.
     * `null` means the app has never published a rule set, so the legacy behavior is kept.
     */
    private fun hasRuleConsumer(context: Context, family: SystemHookFamily): Boolean {
        val ruleFamilies = SystemHookSettings.ruleFamilies(context) ?: return true
        return ruleFamilies and family.mask != 0
    }

    private fun familyOf(event: String): SystemHookFamily? = when (event) {
        SystemHookProtocol.EVENT_PROCESS_STARTED,
        SystemHookProtocol.EVENT_PROCESS_ENDED -> SystemHookFamily.PROCESS
        SystemHookProtocol.EVENT_APP_CRASH,
        SystemHookProtocol.EVENT_APP_ANR -> SystemHookFamily.CRASH
        SystemHookProtocol.EVENT_MEDIA_PLAYING,
        SystemHookProtocol.EVENT_MEDIA_PAUSED,
        SystemHookProtocol.EVENT_MEDIA_STOPPED -> SystemHookFamily.MEDIA
        SystemHookProtocol.EVENT_FOREGROUND_SERVICE_STARTED,
        SystemHookProtocol.EVENT_FOREGROUND_SERVICE_STOPPED -> SystemHookFamily.FOREGROUND_SERVICE
        SystemHookProtocol.EVENT_CLIPBOARD_CHANGED -> SystemHookFamily.CLIPBOARD
        SystemHookProtocol.EVENT_KEYGUARD_LOCKED,
        SystemHookProtocol.EVENT_KEYGUARD_UNLOCKED -> SystemHookFamily.KEYGUARD
        SystemHookProtocol.EVENT_UI_QS_TILE -> SystemHookFamily.QS_TILE
        SystemHookProtocol.EVENT_UI_SHADE -> SystemHookFamily.SHADE
        SystemHookProtocol.EVENT_FOREGROUND -> SystemHookFamily.FOREGROUND
        SystemHookProtocol.EVENT_ACTIVITY_STARTED,
        SystemHookProtocol.EVENT_ACTIVITY_STOPPED,
        SystemHookProtocol.EVENT_ACTIVITY_DESTROYED -> SystemHookFamily.ACTIVITY
        SystemHookProtocol.EVENT_TASK_REMOVED -> SystemHookFamily.TASK
        SystemHookProtocol.EVENT_AUDIO_FOCUS_GAINED,
        SystemHookProtocol.EVENT_AUDIO_FOCUS_LOST -> SystemHookFamily.AUDIO
        SystemHookProtocol.EVENT_IME_SHOWN,
        SystemHookProtocol.EVENT_IME_HIDDEN -> SystemHookFamily.IME
        SystemHookProtocol.EVENT_BACK_NAV_START,
        SystemHookProtocol.EVENT_BACK_NAV_DONE -> SystemHookFamily.BACK_NAV
        SystemHookProtocol.EVENT_SHORTCUT_STARTED -> SystemHookFamily.SHORTCUT
        SystemHookProtocol.EVENT_KEY_DOWN,
        SystemHookProtocol.EVENT_KEY_GESTURE,
        SystemHookProtocol.EVENT_KEY_COMBINE -> SystemHookFamily.KEYS
        else -> null
    }

    private companion object {
        /** A hook clock more than five minutes ahead is treated as wrong, not as a future event. */
        const val MAX_FUTURE_SKEW_MS = 5 * 60_000L
        val PACKAGE_PATTERN = Regex("[A-Za-z][A-Za-z0-9_]*(?:\\.[A-Za-z0-9_]+)*")
        private val KEY_EVENTS = setOf(
            SystemHookProtocol.EVENT_KEY_DOWN,
            SystemHookProtocol.EVENT_KEY_GESTURE,
            SystemHookProtocol.EVENT_KEY_COMBINE,
        )
        private val SUPPORTED_EVENTS = setOf(
            SystemHookProtocol.EVENT_PROCESS_STARTED,
            SystemHookProtocol.EVENT_PROCESS_ENDED,
            SystemHookProtocol.EVENT_APP_CRASH,
            SystemHookProtocol.EVENT_APP_ANR,
            SystemHookProtocol.EVENT_MEDIA_PLAYING,
            SystemHookProtocol.EVENT_MEDIA_PAUSED,
            SystemHookProtocol.EVENT_MEDIA_STOPPED,
            SystemHookProtocol.EVENT_FOREGROUND_SERVICE_STARTED,
            SystemHookProtocol.EVENT_FOREGROUND_SERVICE_STOPPED,
            SystemHookProtocol.EVENT_CLIPBOARD_CHANGED,
            SystemHookProtocol.EVENT_ACTIVITY_STARTED,
            SystemHookProtocol.EVENT_ACTIVITY_STOPPED,
            SystemHookProtocol.EVENT_ACTIVITY_DESTROYED,
            SystemHookProtocol.EVENT_TASK_REMOVED,
            SystemHookProtocol.EVENT_AUDIO_FOCUS_GAINED,
            SystemHookProtocol.EVENT_AUDIO_FOCUS_LOST,
            SystemHookProtocol.EVENT_IME_SHOWN,
            SystemHookProtocol.EVENT_IME_HIDDEN,
            SystemHookProtocol.EVENT_SHORTCUT_STARTED,
        )
    }
    /**
     * Android 12+ can reject a background FGS start. Persist the event instead of dropping it;
     * [TriggerService.ensureStarted] replays the bounded queue on the next allowed start.
     *
     * [occurredAtEpochMs] is the hook's wall-clock event time, not the receipt time; the queue
     * and the debounce/ALL matching keep using this same value after a delayed replay.
     */
    internal fun startOrQueue(
        context: Context,
        action: String,
        occurredAtEpochMs: Long = System.currentTimeMillis(),
        start: (android.content.Intent) -> Boolean = { TriggerService.startIntent(context, it) },
        configure: android.content.Intent.() -> Unit,
    ) {
        val intent = TriggerService.intent(context, action, configure = configure)
        if (!start(intent)) PendingSystemEvents.enqueue(context, intent, occurredAtEpochMs)
    }

    /**
     * Uses the hook timestamps when they are usable, and the receipt time only when the extra is
     * missing or the hook clock is implausibly ahead. A very old value is preserved so the
     * explicit replay-expiry rule, not this receiver, decides whether the event is stale.
     */
    private fun Intent.occurredAt(receivedAt: Long = System.currentTimeMillis()): Long {
        val raw = getLongExtra(SystemHookProtocol.EXTRA_TIME, 0L)
        if (raw <= 0L) return receivedAt
        if (raw > receivedAt + MAX_FUTURE_SKEW_MS) return receivedAt
        return raw
    }

}

package com.flowglass.demo.system

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import androidx.core.content.edit
import com.flowglass.demo.system.trigger.TriggerService
import com.flowglass.demo.xposed.BroadcastRateLimiter
import com.flowglass.demo.xposed.HookIdentityReader
import com.flowglass.demo.xposed.SystemHookFamily
import com.flowglass.demo.xposed.SystemHookProtocol

/**
 * Per-family subscription and handshake state for the system-framework hook.
 *
 * There is no user switch: the LSPosed scope is the opt-in. The hook announces that it is
 * loaded with a protected broadcast; the app replies with its persisted subscriptions and an
 * [SystemHookProtocol.EXTRA_APP_KNOWS_LOADED] flag. That flag lets the hook distinguish a normal
 * app update from an acknowledgement of the loaded announcement, so the two broadcasts cannot
 * form a loop.
 */
object SystemHookSettings {
    private const val PREFS = "system_hook"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_RUNTIME_RULES = "runtime_rules"
    private const val KEY_RUNTIME_SYSTEM_RULES = "runtime_system_rules"
    private const val KEY_RUNTIME_VERSION = "runtime_version"
    private const val KEY_RUNTIME_KEY_AT = "runtime_key_at"
    private const val KEY_RUNTIME_KEY_LABEL = "runtime_key_label"
    private const val KEY_RUNTIME_RESULT = "runtime_result"
    private const val KEY_LOADED = "hook_loaded"
    private const val KEY_HEARTBEAT = "last_heartbeat"
    private const val KEY_HOOKS = "hook_count"
    private const val KEY_AVAILABLE_FAMILIES = "available_families"
    private const val KEY_CANDIDATE_COUNTS = "candidate_hook_counts"
    private const val KEY_BRIDGE_TYPE = "bridge_type"
    private const val KEY_SUBSCRIBED_FAMILIES = "subscribed_families"
    private const val KEY_AUXILIARY_FAMILIES = "auxiliary_families"
    private const val KEY_WATCHED = "watched_packages"
    private const val KEY_WATCH_ALL_PROCESS = "watch_all_process"
    private const val KEY_KEYS = "subscribed_keys"
    private const val KEY_LONG_PRESS_MS = "key_long_press_ms"
    private const val KEY_MULTI_PRESS_MS = "key_multi_press_ms"
    private const val KEY_GESTURE_ZONES = "gesture_zones"
    private const val KEY_GESTURE_SEGMENTS = "gesture_segments"
    private const val KEY_GESTURE_THICKNESS = "gesture_thickness"
    private const val KEY_GESTURE_LENGTH = "gesture_length"
    private const val HEARTBEAT_TTL_MS = 60_000L
    private const val HEARTBEAT_MIN_WRITE_MS = 2_000L
    private const val MAX_WATCHED = 128
    private const val SEND_MIN_INTERVAL_MS = 2_000L

    /** Default long-press threshold; AOSP config_globalActionsKeyTimeout. */
    const val DEFAULT_KEY_LONG_PRESS_MS = 500
    const val DEFAULT_GESTURE_THICKNESS = 0.06f
    const val MIN_GESTURE_THICKNESS = 0.02f
    const val MAX_GESTURE_THICKNESS = 0.15f
    const val DEFAULT_GESTURE_LENGTH = 1f
    const val MIN_GESTURE_LENGTH = 0.25f

    /** Default double/triple-press window; AOSP ViewConfiguration#getMultiPressTimeout. */
    const val DEFAULT_KEY_MULTI_PRESS_MS = 300
    val KEY_LONG_PRESS_RANGE = 200..2_000
    val KEY_MULTI_PRESS_RANGE = 100..1_000
    private val sendLimiter = BroadcastRateLimiter(SEND_MIN_INTERVAL_MS)
    private val retryHandler by lazy { Handler(Looper.getMainLooper()) }
    /** Test seam: the limiter keeps real epoch millis in production. */
    internal var clock: () -> Long = System::currentTimeMillis
    private val configRetryLock = Any()
    private var pendingConfigRetry: Runnable? = null
    private val retryLock = Any()
    private var pendingStateRetry: Runnable? = null

    enum class Status {
        /** No ACTION_LOADED has ever reached this app process. */
        NOT_LOADED,
        /** Legacy: a persisted "off" from an older build; current builds auto-enable. */
        LOADED_DISABLED,
        /** The hook is installed, but no recent heartbeat has proved that it is working. */
        LOADED_WAITING,
        /** A fresh heartbeat arrived but none of the expected detection points was installed. */
        NO_HOOKS,
        /** At least one subscribed family has no installed detection point on this ROM. */
        FAMILY_UNAVAILABLE,
        /** Loaded, enabled, heartbeat fresh, and every subscribed family is available. */
        READY,
    }

    fun isEnabled(context: Context): Boolean = prefs(context).getBoolean(KEY_ENABLED, true)

    /** Clear a legacy persisted "off" once the user opens this build; the scope is the opt-in. */
    fun migrateToAutoEnabled(context: Context) {
        val store = prefs(context)
        if (!store.getBoolean(KEY_ENABLED, true)) {
            store.edit { putBoolean(KEY_ENABLED, true) }
        }
    }

    /** What the hook reports about its own rule set and last key, for the settings page. */
    data class RuntimeStatus(
        val rules: Int,
        val systemRules: Int,
        val version: Long,
        val keyAt: Long,
        val keyLabel: String,
        val result: String,
    )

    fun recordRuntimeStatus(
        context: Context,
        rules: Int,
        systemRules: Int,
        version: Long,
        keyAt: Long,
        keyLabel: String,
        result: String,
    ): Boolean {
        val store = prefs(context)
        // The caller uses this to re-evaluate system-owned rules: only a version move means the
        // hook applied a different snapshot. Heartbeats and repeated results must stay cheap.
        val versionChanged = store.getLong(KEY_RUNTIME_VERSION, Long.MIN_VALUE) != version
        store.edit()
            .putInt(KEY_RUNTIME_RULES, rules)
            .putInt(KEY_RUNTIME_SYSTEM_RULES, systemRules)
            .putLong(KEY_RUNTIME_VERSION, version)
            .putLong(KEY_RUNTIME_KEY_AT, keyAt)
            .putString(KEY_RUNTIME_KEY_LABEL, keyLabel)
            .putString(KEY_RUNTIME_RESULT, result)
            .apply()
        return versionChanged
    }

    fun runtimeStatus(context: Context): RuntimeStatus? {
        val store = prefs(context)
        if (!store.contains(KEY_RUNTIME_VERSION)) return null
        return RuntimeStatus(
            rules = store.getInt(KEY_RUNTIME_RULES, 0),
            systemRules = store.getInt(KEY_RUNTIME_SYSTEM_RULES, 0),
            version = store.getLong(KEY_RUNTIME_VERSION, 0),
            keyAt = store.getLong(KEY_RUNTIME_KEY_AT, 0),
            keyLabel = store.getString(KEY_RUNTIME_KEY_LABEL, "").orEmpty(),
            result = store.getString(KEY_RUNTIME_RESULT, "").orEmpty(),
        )
    }

    /** Whether the hook has announced itself to this app process (or sent a heartbeat). */
    fun isLoaded(context: Context): Boolean = prefs(context).getBoolean(KEY_LOADED, false)

    fun availableFamilies(context: Context): Int =
        prefs(context).getInt(KEY_AVAILABLE_FAMILIES, SystemHookFamily.defaultMask)

    /** Read-only per-candidate hook counts reported by the active module; empty when absent. */
    fun candidateCounts(context: Context): Map<String, Int> =
        SystemHookProtocol.decodeCandidateCounts(prefs(context).getString(KEY_CANDIDATE_COUNTS, ""))

    /** Active bridge kind; older modules did not report it, so assume the modern default. */
    fun bridgeType(context: Context): String {
        val stored = prefs(context).getString(KEY_BRIDGE_TYPE, "").orEmpty()
        return if (stored == SystemHookProtocol.BRIDGE_CLASSIC) {
            SystemHookProtocol.BRIDGE_CLASSIC
        } else {
            SystemHookProtocol.BRIDGE_API102
        }
    }

    fun subscribedFamilies(context: Context): Int {
        val store = prefs(context)
        return (store.getInt(KEY_SUBSCRIBED_FAMILIES, SystemHookFamily.defaultMask) or
            store.getInt(KEY_AUXILIARY_FAMILIES, 0)) and knownFamilyMask()
    }

    /**
     * The rule-owned part of the subscription mask. `null` means the app has not published a rule
     * set yet, which must not be confused with "no enabled rule needs any family".
     */
    fun ruleFamilies(context: Context): Int? {
        val store = prefs(context)
        if (!store.contains(KEY_SUBSCRIBED_FAMILIES)) return null
        return store.getInt(KEY_SUBSCRIBED_FAMILIES, 0) and knownFamilyMask()
    }

    fun auxiliaryFamilies(context: Context): Int =
        prefs(context).getInt(KEY_AUXILIARY_FAMILIES, 0) and knownFamilyMask()

    fun watchedPackages(context: Context): Set<String> =
        parseWatched(prefs(context).getString(KEY_WATCHED, "").orEmpty())

    fun subscribedKeys(context: Context): String =
        prefs(context).getString(KEY_KEYS, "").orEmpty()

    /** Edge/corner zone bitmask consumed by the system input filter. */
    fun gestureZones(context: Context): Int = prefs(context).getInt(KEY_GESTURE_ZONES, 0)

    /** Three-bit-per-edge segment mask; see GestureZones. */
    fun gestureSegments(context: Context): Int = prefs(context).getInt(KEY_GESTURE_SEGMENTS, 0)

    /** Per-axis edge band thickness as a fraction of the display axis. */
    fun gestureThickness(context: Context): Float =
        prefs(context).getFloat(KEY_GESTURE_THICKNESS, DEFAULT_GESTURE_THICKNESS)
            .coerceIn(MIN_GESTURE_THICKNESS, MAX_GESTURE_THICKNESS)

    /** Centered active length of each edge as a fraction of the edge axis. */
    fun gestureActiveLength(context: Context): Float =
        prefs(context).getFloat(KEY_GESTURE_LENGTH, DEFAULT_GESTURE_LENGTH)
            .coerceIn(MIN_GESTURE_LENGTH, 1f)

    fun setGestureThickness(context: Context, value: Float) {
        prefs(context).edit {
            putFloat(KEY_GESTURE_THICKNESS, value.coerceIn(MIN_GESTURE_THICKNESS, MAX_GESTURE_THICKNESS))
        }
        broadcastState(context)
    }

    fun setGestureActiveLength(context: Context, value: Float) {
        prefs(context).edit {
            putFloat(KEY_GESTURE_LENGTH, value.coerceIn(MIN_GESTURE_LENGTH, 1f))
        }
        broadcastState(context)
    }

    /** Long-press threshold in ms, shipped to the hook so the state machine uses the user value. */
    fun keyLongPressMs(context: Context): Int =
        prefs(context).getInt(KEY_LONG_PRESS_MS, DEFAULT_KEY_LONG_PRESS_MS)
            .coerceIn(KEY_LONG_PRESS_RANGE)

    fun setKeyLongPressMs(context: Context, value: Int) {
        prefs(context).edit { putInt(KEY_LONG_PRESS_MS, value.coerceIn(KEY_LONG_PRESS_RANGE)) }
        rebroadcastKeyTiming(context)
    }

    /** Double/triple-press window in ms. */
    fun keyMultiPressMs(context: Context): Int =
        prefs(context).getInt(KEY_MULTI_PRESS_MS, DEFAULT_KEY_MULTI_PRESS_MS)
            .coerceIn(KEY_MULTI_PRESS_RANGE)

    fun setKeyMultiPressMs(context: Context, value: Int) {
        prefs(context).edit { putInt(KEY_MULTI_PRESS_MS, value.coerceIn(KEY_MULTI_PRESS_RANGE)) }
        rebroadcastKeyTiming(context)
    }

    private fun rebroadcastKeyTiming(context: Context) {
        val store = prefs(context)
        val mask = (store.getInt(KEY_SUBSCRIBED_FAMILIES, SystemHookFamily.defaultMask) or
            store.getInt(KEY_AUXILIARY_FAMILIES, 0)) and knownFamilyMask()
        val watched = parseWatched(store.getString(KEY_WATCHED, "").orEmpty())
        val watchAllProcess = store.getBoolean(KEY_WATCH_ALL_PROCESS, false)
        val ruleMask = store.getInt(KEY_SUBSCRIBED_FAMILIES, SystemHookFamily.defaultMask) and
            knownFamilyMask()
        if (!send(context, SystemHookProtocol.ACTION_CONFIG, mask, watched, subscribedKeys(context), ruleMask,
                watchAllProcess = watchAllProcess)) {
            scheduleConfigRetry(context)
        }
    }

    fun status(context: Context): Status {
        val store = prefs(context)
        return status(
            enabled = store.getBoolean(KEY_ENABLED, true),
            loaded = store.getBoolean(KEY_LOADED, false),
            heartbeatFresh = heartbeatFresh(store.getLong(KEY_HEARTBEAT, 0L)),
            hookCount = store.getInt(KEY_HOOKS, -1),
            availableFamilies = store.getInt(KEY_AVAILABLE_FAMILIES, SystemHookFamily.defaultMask),
            subscribedFamilies = subscribedFamilies(context),
        )
    }

    internal fun status(
        enabled: Boolean,
        loaded: Boolean,
        heartbeatFresh: Boolean,
        hookCount: Int,
        availableFamilies: Int = SystemHookFamily.defaultMask,
        subscribedFamilies: Int = SystemHookFamily.defaultMask,
    ): Status = when {
        !loaded -> Status.NOT_LOADED
        !enabled -> Status.LOADED_DISABLED
        !heartbeatFresh -> Status.LOADED_WAITING
        hookCount <= 0 -> Status.NO_HOOKS
        (subscribedFamilies and availableFamilies) != subscribedFamilies -> Status.FAMILY_UNAVAILABLE
        else -> Status.READY
    }

    fun isAlive(context: Context): Boolean = status(context) == Status.READY

    /**
     * Record the hook's protected "I am loaded" announcement. Older hooks do not send the family
     * mask; they are treated as foreground-only so an app update does not imply new capabilities.
     */
    fun markLoaded(
        context: Context,
        hookCount: Int,
        availableFamilies: Int = SystemHookFamily.defaultMask,
        candidateCounts: Map<String, Int> = emptyMap(),
        bridgeType: String = "",
    ) {
        val store = prefs(context)
        val families = availableFamilies and knownFamilyMask()
        val candidateRaw = SystemHookProtocol.encodeCandidateCounts(candidateCounts)
        val resolvedCandidateRaw = candidateRaw.ifBlank { store.getString(KEY_CANDIDATE_COUNTS, "").orEmpty() }
        val resolvedBridge = bridgeType.takeIf {
            it == SystemHookProtocol.BRIDGE_API102 || it == SystemHookProtocol.BRIDGE_CLASSIC
        } ?: store.getString(KEY_BRIDGE_TYPE, "").orEmpty().ifBlank { SystemHookProtocol.BRIDGE_API102 }
        if (!store.getBoolean(KEY_LOADED, false) ||
            store.getInt(KEY_HOOKS, -1) != hookCount ||
            store.getInt(KEY_AVAILABLE_FAMILIES, SystemHookFamily.defaultMask) != families ||
            store.getString(KEY_CANDIDATE_COUNTS, "").orEmpty() != resolvedCandidateRaw ||
            store.getString(KEY_BRIDGE_TYPE, "").orEmpty() != resolvedBridge
        ) {
            store.edit {
                putBoolean(KEY_LOADED, true)
                putInt(KEY_HOOKS, hookCount)
                putInt(KEY_AVAILABLE_FAMILIES, families)
                putString(KEY_CANDIDATE_COUNTS, resolvedCandidateRaw)
                putString(KEY_BRIDGE_TYPE, resolvedBridge)
            }
        }
        TriggerService.notifySystemHookReadinessChanged()
    }

    /** The write throttle is independent of the active host's applied readiness. */
    fun markHeartbeat(
        context: Context,
        hookCount: Int,
        availableFamilies: Int = SystemHookFamily.defaultMask,
        candidateCounts: Map<String, Int> = emptyMap(),
        bridgeType: String = "",
    ): Boolean {
        val store = prefs(context)
        val now = clock()
        val families = availableFamilies and knownFamilyMask()
        val last = store.getLong(KEY_HEARTBEAT, 0L)
        val candidateRaw = SystemHookProtocol.encodeCandidateCounts(candidateCounts)
        val resolvedCandidateRaw = candidateRaw.ifBlank { store.getString(KEY_CANDIDATE_COUNTS, "").orEmpty() }
        val resolvedBridge = bridgeType.takeIf {
            it == SystemHookProtocol.BRIDGE_API102 || it == SystemHookProtocol.BRIDGE_CLASSIC
        } ?: store.getString(KEY_BRIDGE_TYPE, "").orEmpty().ifBlank { SystemHookProtocol.BRIDGE_API102 }
        val metadataChanged =
            store.getString(KEY_CANDIDATE_COUNTS, "").orEmpty() != resolvedCandidateRaw ||
                store.getString(KEY_BRIDGE_TYPE, "").orEmpty() != resolvedBridge
        val heartbeatChanged = !store.getBoolean(KEY_LOADED, false) ||
            store.getInt(KEY_HOOKS, -1) != hookCount ||
            store.getInt(KEY_AVAILABLE_FAMILIES, SystemHookFamily.defaultMask) != families ||
            metadataChanged ||
            !heartbeatFresh(last, now)
        if (heartbeatChanged || now - last !in 0 until HEARTBEAT_MIN_WRITE_MS) {
            store.edit {
                putBoolean(KEY_LOADED, true)
                putLong(KEY_HEARTBEAT, now)
                putInt(KEY_HOOKS, hookCount)
                putInt(KEY_AVAILABLE_FAMILIES, families)
                putString(KEY_CANDIDATE_COUNTS, resolvedCandidateRaw)
                putString(KEY_BRIDGE_TYPE, resolvedBridge)
            }
        }
        // LOADED, the user switch or module activation may already have changed the inputs.
        // Only the running host can tell if the effective layer still needs to be applied.
        TriggerService.notifySystemHookReadinessChanged()
        return heartbeatChanged
    }

    private fun heartbeatFresh(last: Long, now: Long = clock()): Boolean =
        last > 0L && now - last in 0..HEARTBEAT_TTL_MS

    fun setEnabled(context: Context, enabled: Boolean) {
        val store = prefs(context)
        store.edit {
            putBoolean(KEY_ENABLED, enabled)
            // Preserve the historical foreground behavior for an older install that has never
            // received a subscription from TriggerHost.
            if (enabled && !store.contains(KEY_SUBSCRIBED_FAMILIES)) {
                putInt(KEY_SUBSCRIBED_FAMILIES, SystemHookFamily.defaultMask)
            }
        }
        broadcastState(context)
        TriggerService.notifySystemHookReadinessChanged()
    }

    /**
     * Persist the rules-derived subscription and send it to the hook. Called by TriggerHost when
     * the eligible rule set changes. A family is only requested while at least one enabled rule
     * uses it, so the hook does not collect events nobody listens to.
     */
    fun broadcastConfig(
        context: Context,
        families: Int,
        watched: Collection<String>,
        keys: String = subscribedKeys(context),
        watchAllProcess: Boolean = prefs(context).getBoolean(KEY_WATCH_ALL_PROCESS, false),
        gestureZones: Int = gestureZones(context),
        gestureSegments: Int = gestureSegments(context),
        gestureThickness: Float = gestureThickness(context),
        gestureLength: Float = gestureActiveLength(context),
    ) {
        val mask = (families and knownFamilyMask())
        val effective = (mask or auxiliaryFamilies(context)) and knownFamilyMask()
        val normalized = normalizeWatched(watched)
        prefs(context).edit {
            putInt(KEY_SUBSCRIBED_FAMILIES, mask)
            putString(KEY_WATCHED, normalized.joinToString(","))
            putBoolean(KEY_WATCH_ALL_PROCESS, watchAllProcess)
            putString(KEY_KEYS, keys)
            putInt(KEY_GESTURE_ZONES, gestureZones)
            putInt(KEY_GESTURE_SEGMENTS, gestureSegments)
        }
        if (!send(
                context,
                SystemHookProtocol.ACTION_CONFIG,
                effective,
                normalized,
                keys,
                mask,
                watchAllProcess = watchAllProcess,
                gestureZones = gestureZones,
                gestureSegments = gestureSegments,
                gestureThickness = gestureThickness,
                gestureLength = gestureLength,
            )
        ) {
            scheduleConfigRetry(context)
        }
    }

    /**
     * Subscribe to a family that belongs to a feature, not to the rule set. The clipboard
     * archive uses this so it keeps recording while TriggerService has no eligible rules.
     */
    internal fun setAuxiliaryFamily(context: Context, family: SystemHookFamily, enabled: Boolean) {
        val store = prefs(context)
        val current = store.getInt(KEY_AUXILIARY_FAMILIES, 0)
        val next = if (enabled) current or family.mask else current and family.mask.inv()
        store.edit { putInt(KEY_AUXILIARY_FAMILIES, next and knownFamilyMask()) }
        TriggerService.notifySystemHookReadinessChanged()
        val mask = (store.getInt(KEY_SUBSCRIBED_FAMILIES, SystemHookFamily.defaultMask) or
            (next and knownFamilyMask())) and knownFamilyMask()
        val watched = parseWatched(store.getString(KEY_WATCHED, "").orEmpty())
        val watchAllProcess = store.getBoolean(KEY_WATCH_ALL_PROCESS, false)
        if (!send(
                context,
                SystemHookProtocol.ACTION_CONFIG,
                mask,
                watched,
                subscribedKeys(context),
                store.getInt(KEY_SUBSCRIBED_FAMILIES, 0) and knownFamilyMask(),
                watchAllProcess = watchAllProcess,
            )
        ) {
            scheduleConfigRetry(context)
        }
    }

    /**
     * A→B→A within the two-second window: the trailing A carries the same content key as the
     * first A and would be dropped, leaving the hook on B while prefs say A. Re-send the persisted
     * config after the window so the last state always wins.
     */
    private fun scheduleConfigRetry(context: Context) {
        val appContext = context.applicationContext
        synchronized(configRetryLock) {
            if (pendingConfigRetry != null) return
            val task = object : Runnable {
                override fun run() {
                    synchronized(configRetryLock) { pendingConfigRetry = null }
                    val store = prefs(appContext)
                    val mask = store.getInt(KEY_SUBSCRIBED_FAMILIES, 0) and knownFamilyMask()
                    val effective = (mask or (store.getInt(KEY_AUXILIARY_FAMILIES, 0) and knownFamilyMask())) and knownFamilyMask()
                    val watched = parseWatched(store.getString(KEY_WATCHED, "").orEmpty())
                    val watchAllProcess = store.getBoolean(KEY_WATCH_ALL_PROCESS, false)
                    if (!send(
                            appContext,
                            SystemHookProtocol.ACTION_CONFIG,
                            effective,
                            watched,
                            store.getString(KEY_KEYS, "").orEmpty(),
                            mask,
                            watchAllProcess = watchAllProcess,
                        )
                    ) {
                        scheduleConfigRetry(appContext)
                    }
                }
            }
            pendingConfigRetry = task
            retryHandler.postDelayed(task, SEND_MIN_INTERVAL_MS)
        }
    }

    /** Clear subscriptions when the trigger host stops; the auto-enabled state is not changed. */
    fun clearSubscriptions(context: Context) {
        prefs(context).edit {
            putInt(KEY_SUBSCRIBED_FAMILIES, 0)
            putString(KEY_WATCHED, "")
            putBoolean(KEY_WATCH_ALL_PROCESS, false)
            putString(KEY_KEYS, "")
            // A stopped engine must also release the input filter/chain. Without this the hook
            // keeps the last zone mask and the edge stays blocked while no rule can run.
            putInt(KEY_GESTURE_ZONES, 0)
            putInt(KEY_GESTURE_SEGMENTS, 0)
        }
        if (!send(
                context,
                SystemHookProtocol.ACTION_CONFIG,
                subscribedFamilies(context),
                emptySet(),
                "",
                0,
                gestureZones = 0,
                gestureSegments = 0,
            )
        ) {
            scheduleConfigRetry(context)
        }
    }

    /**
     * Send the current switch state to the system hook. The loaded flag is part of the reply so a
     * hook that just announced itself does not announce again in response to this state. The
     * subscribed mask is repeated here so a hook that missed the preceding config still gets it.
     */
    fun broadcastState(context: Context) {
        val store = prefs(context)
        val mask = (store.getInt(KEY_SUBSCRIBED_FAMILIES, SystemHookFamily.defaultMask) or
            store.getInt(KEY_AUXILIARY_FAMILIES, 0)) and knownFamilyMask()
        val watched = parseWatched(store.getString(KEY_WATCHED, "").orEmpty())
        val watchAllProcess = store.getBoolean(KEY_WATCH_ALL_PROCESS, false)
        val ruleMask = store.getInt(KEY_SUBSCRIBED_FAMILIES, SystemHookFamily.defaultMask) and
            knownFamilyMask()
        if (!send(context, SystemHookProtocol.ACTION_STATE, mask, watched, subscribedKeys(context), ruleMask,
                watchAllProcess = watchAllProcess)) {
            scheduleStateRetry(context)
        }
    }

    /**
     * Tells the hook that the settings screen is visible. The hook only uses this to keep its
     * liveness heartbeat running; it never changes the switch or the subscription. Sending a
     * watch while the app is backgrounded is harmless: the hook stops again shortly after.
     */
    fun watchHook(context: Context) {
        runCatching {
            context.applicationContext.sendBroadcast(
                Intent(SystemHookProtocol.ACTION_WATCH).setPackage("android"),
            )
        }
    }

    /**
     * A hook that restarted while the app process stayed alive may announce LOADED in the same
     * two-second window as our previous identical state. Dropping that reply would leave the new
     * hook without the switch value, so retry once after the window instead of bypassing the
     * limiter (which would reopen the flood path).
     */
    private fun scheduleStateRetry(context: Context) {
        val appContext = context.applicationContext
        synchronized(retryLock) {
            if (pendingStateRetry != null) return
            val task = object : Runnable {
                override fun run() {
                    synchronized(retryLock) { pendingStateRetry = null }
                    broadcastState(appContext)
                }
            }
            pendingStateRetry = task
            retryHandler.postDelayed(task, SEND_MIN_INTERVAL_MS)
        }
    }

    private fun send(
        context: Context,
        action: String,
        families: Int,
        watched: Collection<String>,
        keys: String,
        triggerFamilies: Int = families,
        longPressMs: Int = keyLongPressMs(context),
        multiPressMs: Int = keyMultiPressMs(context),
        gestureZones: Int = gestureZones(context),
        gestureSegments: Int = gestureSegments(context),
        gestureThickness: Float = gestureThickness(context),
        gestureLength: Float = gestureActiveLength(context),
        watchAllProcess: Boolean = false,
    ): Boolean {
        val enabled = isEnabled(context)
        val loaded = isLoaded(context)
        val normalizedWatched = watched.asSequence()
            .mapNotNull { HookIdentityReader.fromKey(it)?.key }
            .sorted()
            .joinToString(",")
        val key = "$action|$enabled|$loaded|$families|$triggerFamilies|$normalizedWatched|$keys|" +
            "$longPressMs|$multiPressMs|$gestureZones|$gestureSegments|$gestureThickness|$gestureLength|" +
            "$watchAllProcess"
        if (!sendLimiter.allow(key, clock())) return false
        runCatching {
            context.applicationContext.sendBroadcast(
                Intent(action)
                    .setPackage("android")
                    .putExtra(SystemHookProtocol.EXTRA_ENABLED, enabled)
                    .putExtra(SystemHookProtocol.EXTRA_APP_KNOWS_LOADED, loaded)
                    .putExtra(SystemHookProtocol.EXTRA_FAMILIES, families)
                    .putExtra(SystemHookProtocol.EXTRA_TRIGGER_FAMILIES, triggerFamilies)
                    .putExtra(SystemHookProtocol.EXTRA_WATCHED, normalizedWatched)
                    .putExtra(SystemHookProtocol.EXTRA_WATCH_ALL_PROCESS, watchAllProcess)
                    .putExtra(SystemHookProtocol.EXTRA_KEYS, keys)
                    .putExtra(SystemHookProtocol.EXTRA_KEY_LONG_PRESS_MS, longPressMs)
                    .putExtra(SystemHookProtocol.EXTRA_KEY_MULTI_PRESS_MS, multiPressMs)
                    .putExtra(SystemHookProtocol.EXTRA_GESTURE_ZONES, gestureZones)
                    .putExtra(SystemHookProtocol.EXTRA_GESTURE_SEGMENTS, gestureSegments)
                    .putExtra(SystemHookProtocol.EXTRA_GESTURE_THICKNESS, gestureThickness)
                    .putExtra(SystemHookProtocol.EXTRA_GESTURE_LENGTH, gestureLength)
            )
        }
        return true
    }

    /** Test seam; production never needs to reset the rate limiter. */
    internal fun resetBroadcastThrottle() {
        val pending = synchronized(retryLock) {
            pendingStateRetry.also { pendingStateRetry = null }
        }
        if (pending != null) retryHandler.removeCallbacks(pending)
        val pendingConfig = synchronized(configRetryLock) {
            pendingConfigRetry.also { pendingConfigRetry = null }
        }
        if (pendingConfig != null) retryHandler.removeCallbacks(pendingConfig)
        sendLimiter.clear()
    }

    fun normalizeWatched(values: Collection<String>): Set<String> {
        val result = LinkedHashSet<String>()
        for (value in values) {
            val identity = HookIdentityReader.fromKey(value) ?: continue
            result += identity.key
            if (result.size >= MAX_WATCHED) break
        }
        return result
    }

    private fun parseWatched(raw: String): Set<String> =
        if (raw.isBlank()) emptySet()
        else raw.split(',').asSequence().take(MAX_WATCHED)
            .mapNotNull { HookIdentityReader.fromKey(it)?.key }
            .toSet()

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun knownFamilyMask(): Int = SystemHookFamily.systemServerMask
}

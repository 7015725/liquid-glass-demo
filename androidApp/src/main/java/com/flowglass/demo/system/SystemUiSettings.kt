package com.flowglass.demo.system

import android.content.Context
import android.content.Intent
import android.util.Base64
import androidx.core.content.edit
import com.flowglass.demo.system.trigger.TriggerService
import com.flowglass.demo.xposed.ModernModuleStatus
import com.flowglass.demo.xposed.SystemHookFamily
import com.flowglass.demo.xposed.SystemHookProtocol
import com.flowglass.demo.xposed.systemui.SystemUiProtocol
import java.security.SecureRandom

/**
 * App-side state for the read-only SystemUI hook.
 *
 * There is no user switch: selecting `com.android.systemui` in the LSPosed scope and rebooting is
 * the opt-in. The status row only reports whether that process has connected and produced events.
 */
object SystemUiSettings {
    private const val HEARTBEAT_TTL_MS = 60_000L
    private const val HEARTBEAT_MIN_WRITE_MS = 2_000L

    /** Families the SystemUI process can produce. Keyguard is shared with the framework hook. */
    val supportedMask: Int =
        SystemHookFamily.QS_TILE.mask or
            SystemHookFamily.SHADE.mask or
            SystemHookFamily.KEYGUARD.mask

    enum class Status {
        NOT_LOADED,
        LOADED_DISABLED,
        LOADED_WAITING,
        NO_HOOKS,
        READY,
    }

    fun isEnabled(context: Context): Boolean =
        prefs(context).getBoolean(SystemUiProtocol.KEY_ENABLED, true)

    /** Clear a legacy persisted "off" once the user opens this build; the scope is the opt-in. */
    fun migrateToAutoEnabled(context: Context) {
        val store = prefs(context)
        if (!store.getBoolean(SystemUiProtocol.KEY_ENABLED, true)) {
            store.edit { putBoolean(SystemUiProtocol.KEY_ENABLED, true) }
        }
    }

    fun isLoaded(context: Context): Boolean = prefs(context).getBoolean(SystemUiProtocol.KEY_LOADED, false)

    fun families(context: Context): Int =
        prefs(context).getInt(SystemUiProtocol.KEY_FAMILIES, 0) and supportedMask

    fun availableFamilies(context: Context): Int =
        prefs(context).getInt(SystemUiProtocol.KEY_AVAILABLE_FAMILIES, 0) and supportedMask

    /** Read-only per-candidate SystemUI hook counts; empty until the hook reports them. */
    fun candidateCounts(context: Context): Map<String, Int> =
        SystemHookProtocol.decodeCandidateCounts(
            prefs(context).getString(SystemUiProtocol.KEY_CANDIDATE_COUNTS, ""),
        )

    /** `api102` or `classic`; older hooks did not report it, so default to the modern kind. */
    fun bridgeType(context: Context): String =
        if (prefs(context).getString(SystemUiProtocol.KEY_BRIDGE_TYPE, "") ==
            SystemHookProtocol.BRIDGE_CLASSIC
        ) {
            SystemHookProtocol.BRIDGE_CLASSIC
        } else {
            SystemHookProtocol.BRIDGE_API102
        }

    /** Stores just the read-only metadata extras carried by HELLO / HEARTBEAT. */
    fun recordDiagnostics(context: Context, candidateReport: String, bridgeType: String) {
        val store = prefs(context)
        val resolvedReport = candidateReport.takeIf { it.isNotBlank() }
            ?: store.getString(SystemUiProtocol.KEY_CANDIDATE_COUNTS, "").orEmpty()
        val resolvedBridge = bridgeType.takeIf {
            it == SystemHookProtocol.BRIDGE_API102 || it == SystemHookProtocol.BRIDGE_CLASSIC
        } ?: store.getString(SystemUiProtocol.KEY_BRIDGE_TYPE, "").orEmpty()
            .ifBlank { SystemHookProtocol.BRIDGE_API102 }
        if (store.getString(SystemUiProtocol.KEY_CANDIDATE_COUNTS, "").orEmpty() != resolvedReport ||
            store.getString(SystemUiProtocol.KEY_BRIDGE_TYPE, "").orEmpty() != resolvedBridge
        ) {
            store.edit {
                putString(SystemUiProtocol.KEY_CANDIDATE_COUNTS, resolvedReport)
                putString(SystemUiProtocol.KEY_BRIDGE_TYPE, resolvedBridge)
            }
        }
    }

    fun hooks(context: Context): Int = prefs(context).getInt(SystemUiProtocol.KEY_HOOKS, -1)

    fun token(context: Context): String? =
        prefs(context).getString(SystemUiProtocol.KEY_TOKEN, null)?.takeIf { it.isNotBlank() }

    @Synchronized
    fun ensureToken(context: Context): String {
        token(context)?.let { return it }
        val bytes = ByteArray(32)
        SecureRandom().nextBytes(bytes)
        val value = Base64.encodeToString(
            bytes,
            Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING,
        )
        prefs(context).edit { putString(SystemUiProtocol.KEY_TOKEN, value) }
        publishRemote(context)
        return value
    }

    /** Rule-derived subscription; called by TriggerHost whenever the eligible rule set changes. */
    fun publish(context: Context, families: Int) {
        // There is no user switch: selecting the LSPosed scope and rebooting is the opt-in.
        ensureToken(context)
        val mask = families and supportedMask
        val store = prefs(context)
        if (store.getInt(SystemUiProtocol.KEY_FAMILIES, 0) != mask ||
            !store.getBoolean(SystemUiProtocol.KEY_ENABLED, true)
        ) {
            store.edit {
                putInt(SystemUiProtocol.KEY_FAMILIES, mask)
                putBoolean(SystemUiProtocol.KEY_ENABLED, true)
            }
        }
        publishRemote(context)
        broadcastConfig(context)
    }

    fun markLoaded(context: Context, hooks: Int, availableFamilies: Int) {
        val store = prefs(context)
        val available = availableFamilies and supportedMask
        if (!store.getBoolean(SystemUiProtocol.KEY_LOADED, false) ||
            store.getInt(SystemUiProtocol.KEY_HOOKS, -1) != hooks ||
            store.getInt(SystemUiProtocol.KEY_AVAILABLE_FAMILIES, 0) != available
        ) {
            store.edit {
                putBoolean(SystemUiProtocol.KEY_LOADED, true)
                putInt(SystemUiProtocol.KEY_HOOKS, hooks)
                putInt(SystemUiProtocol.KEY_AVAILABLE_FAMILIES, available)
            }
        }
        // A rule that was waiting for the SystemUI process may now be admissible.
        TriggerService.notifySystemHookReadinessChanged()
    }

    fun markHeartbeat(context: Context, hooks: Int, availableFamilies: Int) {
        val store = prefs(context)
        val now = System.currentTimeMillis()
        val available = availableFamilies and supportedMask
        val last = store.getLong(SystemUiProtocol.KEY_HEARTBEAT, 0L)
        if (!store.getBoolean(SystemUiProtocol.KEY_LOADED, false) ||
            store.getInt(SystemUiProtocol.KEY_HOOKS, -1) != hooks ||
            store.getInt(SystemUiProtocol.KEY_AVAILABLE_FAMILIES, 0) != available ||
            now - last !in 0 until HEARTBEAT_TTL_MS
        ) {
            store.edit {
                putBoolean(SystemUiProtocol.KEY_LOADED, true)
                putLong(SystemUiProtocol.KEY_HEARTBEAT, now)
                putInt(SystemUiProtocol.KEY_HOOKS, hooks)
                putInt(SystemUiProtocol.KEY_AVAILABLE_FAMILIES, available)
            }
        } else if (now - last >= HEARTBEAT_MIN_WRITE_MS) {
            store.edit { putLong(SystemUiProtocol.KEY_HEARTBEAT, now) }
        }
    }

    fun status(context: Context): Status = status(
        enabled = isEnabled(context),
        loaded = prefs(context).getBoolean(SystemUiProtocol.KEY_LOADED, false),
        heartbeatFresh = heartbeatFresh(prefs(context).getLong(SystemUiProtocol.KEY_HEARTBEAT, 0L)),
        hooks = prefs(context).getInt(SystemUiProtocol.KEY_HOOKS, -1),
        availableFamilies = prefs(context).getInt(SystemUiProtocol.KEY_AVAILABLE_FAMILIES, 0),
        families = families(context),
    )

    internal fun status(
        enabled: Boolean,
        loaded: Boolean,
        heartbeatFresh: Boolean,
        hooks: Int,
        availableFamilies: Int,
        families: Int,
    ): Status = when {
        !loaded -> Status.NOT_LOADED
        !enabled -> Status.LOADED_DISABLED
        !heartbeatFresh -> Status.LOADED_WAITING
        hooks <= 0 -> Status.NO_HOOKS
        (families and availableFamilies) != families -> Status.NO_HOOKS
        else -> Status.READY
    }

    /** Re-read the prefs group and nudge the hook without exposing the token over broadcast. */
    fun broadcastConfig(context: Context) {
        runCatching {
            context.applicationContext.sendBroadcast(
                Intent(SystemUiProtocol.ACTION_CONFIG)
                    .setPackage(SystemUiProtocol.SYSTEM_UI_PACKAGE),
            )
        }
    }

    private fun heartbeatFresh(last: Long, now: Long = System.currentTimeMillis()): Boolean =
        last > 0L && now - last in 0..HEARTBEAT_TTL_MS

    private fun publishRemote(context: Context) {
        val store = prefs(context)
        val service = ModernModuleStatus.service() ?: return
        runCatching {
            service.getRemotePreferences(SystemUiProtocol.PREFS)?.edit()?.apply {
                putBoolean(SystemUiProtocol.KEY_ENABLED, store.getBoolean(SystemUiProtocol.KEY_ENABLED, true))
                putInt(SystemUiProtocol.KEY_FAMILIES, store.getInt(SystemUiProtocol.KEY_FAMILIES, 0))
                putString(SystemUiProtocol.KEY_TOKEN, store.getString(SystemUiProtocol.KEY_TOKEN, null))
            }?.apply()
        }
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(SystemUiProtocol.PREFS, Context.MODE_PRIVATE)
}

package com.flowglass.demo.system.trigger

import android.content.Context
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.flowglass.demo.system.Perms
import com.flowglass.demo.system.PermItem
import com.flowglass.demo.system.SystemHookSettings
import com.flowglass.demo.ui.Cmd
import com.flowglass.engine.BuiltInComponents
import com.flowglass.engine.trigger.TriggerRule
import com.flowglass.engine.trigger.TriggerSource
import com.flowglass.engine.trigger.TriggerTypes

enum class RuleListenState(val label: String) {
    LISTENING("监听中"),
    PAUSED("引擎已暂停"),
    SERVICE_UNAVAILABLE("监听服务未启动"),
    STARTING("正在启动"),
    NOT_LISTENING("尚未监听"),
    MISSING_PERMISSION("缺少权限"),
    WAITING_SYSTEM_HOOK("等待系统钩子"),
    DISABLED("未启用"),
    UNSUPPORTED("暂不支持"),
    UNCONFIGURED("未配置触发器"),
}

/** Live values published by the foreground service; the UI only reads them. */
object TriggerStatus {
    var serviceActive by mutableStateOf(false)
    /** Monotonic timestamp of the latest start request; suppresses the startup flash. */
    private var serviceStartingAt by mutableLongStateOf(0L)
    var listeningRules by mutableIntStateOf(0)
    var registeredSources by mutableIntStateOf(0)
    /** App-owned listeners only; system-owned rules must never enter the App executor. */
    var listeningRuleIds by mutableStateOf<Set<Long>>(emptySet())
    /** Accepted system-owned rules whose keys fit the active subscription budget. */
    var systemListeningRuleIds by mutableStateOf<Set<Long>>(emptySet())
    var exactAlarmAllowed by mutableStateOf(true)
    var locationRulesActive by mutableStateOf(false)
    var locationNeedsForeground by mutableStateOf(false)

    /** Events dropped by a full queue; Compose state so the home banner refreshes at once. */
    var droppedEvents by mutableIntStateOf(0)

    private val dropLock = Any()

    /** Drop counts per listener family; keeps a noisy sensor from masking a starved broadcast. */
    var droppedBySource by mutableStateOf<Map<String, Int>>(emptyMap())
        private set

    fun recordDrop(source: TriggerSource?, count: Int = 1) {
        if (count <= 0) return
        val key = source?.name ?: "UNKNOWN"
        synchronized(dropLock) {
            droppedBySource = droppedBySource + (key to ((droppedBySource[key] ?: 0) + count))
        }
    }

    /** Called before the asynchronous service start so the card does not flash an error. */
    fun markServiceStarting() {
        serviceStartingAt = SystemClock.elapsedRealtime()
    }

    fun isServiceStarting(graceMs: Long = 4_000): Boolean =
        serviceStartingAt != 0L &&
            SystemClock.elapsedRealtime() - serviceStartingAt < graceMs

    fun markServiceActive() {
        serviceStartingAt = 0L
        serviceActive = true
    }

    fun reset() {
        serviceActive = false
        serviceStartingAt = 0L
        listeningRules = 0
        registeredSources = 0
        listeningRuleIds = emptySet()
        systemListeningRuleIds = emptySet()
        locationRulesActive = false
        locationNeedsForeground = false
        droppedEvents = 0
        droppedBySource = emptyMap()
    }
}

private val registry = BuiltInComponents.registry()

fun Cmd.listenState(running: Boolean, context: Context): RuleListenState = when {
    !enabled -> RuleListenState.DISABLED
    !running -> RuleListenState.PAUSED
    triggers.isEmpty() -> RuleListenState.UNCONFIGURED
    triggers.none { TriggerTypes.sourceOf(it.typeId.orEmpty()) != null } -> RuleListenState.UNSUPPORTED
    missingPermissionItems(context).isNotEmpty() -> RuleListenState.MISSING_PERMISSION
    triggers.any { needsUnreadyHook(it.typeId.orEmpty(), context) } ->
        RuleListenState.WAITING_SYSTEM_HOOK
    !TriggerStatus.serviceActive && TriggerStatus.isServiceStarting() -> RuleListenState.STARTING
    !TriggerStatus.serviceActive -> RuleListenState.SERVICE_UNAVAILABLE
    id !in TriggerStatus.listeningRuleIds && id !in TriggerStatus.systemListeningRuleIds -> RuleListenState.NOT_LISTENING
    else -> RuleListenState.LISTENING
}

/**
 * A trigger is blocked only while none of its possible providers is ready. Shade is served by
 * SystemUI alone; keyguard can come from either process.
 */
private fun needsUnreadyHook(typeId: String, context: Context): Boolean = when {
    typeId == TriggerTypes.SHADE -> !TriggerLayers.uiHookReady(context)
    typeId == TriggerTypes.KEYGUARD ->
        !SystemHookSettings.isAlive(context) && !TriggerLayers.uiHookReady(context)
    TriggerLayers.requiresSystemHook(typeId) -> !SystemHookSettings.isAlive(context)
    else -> false
}

/**
 * Only permissions the selected implementation actually needs block listening. A ready system
 * hook serves the foreground trigger without the normal fallback's accessibility/usage access;
 * a normal-layer trigger in the same rule still reports its own missing permission.
 */
fun Cmd.missingPermissionItems(context: Context): List<PermItem> {
    val items = mutableListOf<PermItem>()
    for (item in (triggers + conditions + actions).filter { it.enabled }.distinctBy { it.typeId }) {
        val meta = item.typeId?.let(registry::find) ?: continue
        for (key in TriggerLayers.requiredPermissions(meta, context)) {
            val permission = Perms.all.firstOrNull { it.key == key } ?: continue
            if (!permission.check(context) && items.none { it.key == key }) items += permission
        }
    }
    return items
}

internal fun TriggerRule.missingPermissionKeys(context: Context): Set<String> =
    requiredPermissionKeys(context).filterTo(linkedSetOf()) { key ->
        Perms.all.firstOrNull { it.key == key }?.check(context) == false
    }

/**
 * Permission keys the rule must hold under the layers selected right now. Keys bound only to a
 * non-selected implementation (the normal foreground fallback while XPOSED is ready) are
 * dropped; permissions declared outside every layer stay unconditional.
 */
internal fun TriggerRule.requiredPermissionKeys(context: Context): Set<String> {
    // TriggerRule keeps actions only as flat permission keys; they have no layer selector and
    // therefore stay in `permissions` (never relaxed) unless a selected layer also declares them.
    val metas = (triggers + conditions).mapNotNull { registry.find(it.typeId) }
    val active = metas.flatMap { TriggerLayers.requiredPermissions(it, context) }.toSet()
    val layerBound = metas.flatMap { meta -> meta.supports.flatMap { it.permissions } }.toSet()
    val relaxed = (permissions.toSet() - active) intersect layerBound
    return permissions.toSet() - relaxed
}

/** Host-side gate: a rule with any missing required permission never registers listeners. */
internal fun TriggerRule.permissionsGranted(context: Context): Boolean =
    requiredPermissionKeys(context).all { key ->
        Perms.all.firstOrNull { it.key == key }?.check(context) != false
    }

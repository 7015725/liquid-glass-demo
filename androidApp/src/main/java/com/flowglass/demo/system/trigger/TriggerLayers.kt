package com.flowglass.demo.system.trigger

import android.content.Context
import com.flowglass.demo.system.Root
import com.flowglass.demo.system.SystemHookSettings
import com.flowglass.demo.system.SystemUiSettings
import com.flowglass.demo.xposed.ModuleStatus
import com.flowglass.engine.ComponentKind
import com.flowglass.engine.ComponentMeta
import com.flowglass.engine.ExecutionLayer
import com.flowglass.engine.trigger.TriggerTypes

/**
 * Host trigger implementation registry. Normal watchers cover every source; the app-foreground
 * trigger additionally has a system-hook provider and a clone-only Root poller.
 */
internal object TriggerLayers {
    private val xposedOnly = setOf(
        TriggerTypes.APP_PROCESS,
        TriggerTypes.APP_CRASH,
        TriggerTypes.KEYGUARD,
        TriggerTypes.MEDIA,
        TriggerTypes.FOREGROUND_SERVICE,
        TriggerTypes.KEY_EVENT,
        TriggerTypes.KEY_ADVANCED,
        TriggerTypes.KEY_COMBINE,
        TriggerTypes.AUDIO_FOCUS,
        TriggerTypes.ACTIVITY,
        TriggerTypes.TASK_REMOVED,
        TriggerTypes.BACK_NAV_START,
        TriggerTypes.BACK_NAV_DONE,
        TriggerTypes.DYNAMIC_SHORTCUT,
        TriggerTypes.SHADE,
    )

    /**
     * Sources that have both a normal fallback and a system-hook provider. This is a static
     * capability declaration: it says a layer *can* serve the trigger, not that it is ready now.
     */
    private val dualLayer = setOf(
        TriggerTypes.CLIPBOARD_CHANGED,
        TriggerTypes.QS_TILE,
        TriggerTypes.IME_VISIBILITY,
    )

    fun requiresSystemHook(typeId: String): Boolean = typeId in xposedOnly

    fun hasImplementation(typeId: String, layer: ExecutionLayer): Boolean = when (layer) {
        ExecutionLayer.NORMAL ->
            TriggerTypes.sourceOf(typeId) != null &&
                (typeId !in xposedOnly || typeId in dualLayer) &&
                typeId != TriggerTypes.APP_METHOD_CALL
        ExecutionLayer.XPOSED ->
            typeId == TriggerTypes.APP_FOREGROUND || typeId == TriggerTypes.APP_FOREGROUND_ANY ||
                typeId == TriggerTypes.APP_METHOD_CALL ||
                typeId in xposedOnly || typeId in dualLayer
        ExecutionLayer.ROOT -> typeId == TriggerTypes.APP_FOREGROUND ||
            typeId == TriggerTypes.APP_FOREGROUND_ANY ||
            typeId == TriggerTypes.LOGCAT ||
            typeId == TriggerTypes.EDGE_GESTURE ||
            typeId == TriggerTypes.SCREEN_GESTURE ||
            typeId == TriggerTypes.CORNER_SWIPE ||
            typeId == TriggerTypes.BACK_NAV
    }

    /** True while the LSPosed hook can serve its event families: loaded, enabled, fresh heartbeat. */
    fun hookReady(context: Context): Boolean =
        SystemHookSettings.isAlive(context) && ModuleStatus.isActive()

    /**
     * The SystemUI hook has no system_server heartbeat; a loaded SystemUI process plus the user
     * switch is enough to admit a rule. The first real event proves the hook points work.
     */
    fun uiHookReady(context: Context): Boolean =
        SystemUiSettings.isLoaded(context) && SystemUiSettings.isEnabled(context)

    /** The system hook wins when the user enabled it and the module is active. */
    fun appForegroundLayer(context: Context): ExecutionLayer = when {
        hookReady(context) -> ExecutionLayer.XPOSED
        Root.findSu() != null -> ExecutionLayer.ROOT
        else -> ExecutionLayer.NORMAL
    }

    /**
     * The implementation that will actually serve this trigger now, using the same preference
     * as the source installer: the ready system hook, Root for the foreground trigger, then the
     * normal watcher. Null means no declared implementation is currently available.
     */
    fun selectedLayer(meta: ComponentMeta, context: Context): ExecutionLayer? {
        if (meta.kind != ComponentKind.TRIGGER) return null
        if (meta.typeId == TriggerTypes.APP_FOREGROUND) return appForegroundLayer(context)
        if (meta.typeId == TriggerTypes.SHADE) {
            return if (uiHookReady(context)) ExecutionLayer.XPOSED else null
        }
        if (meta.typeId == TriggerTypes.KEYGUARD) {
            return if (hookReady(context) || uiHookReady(context)) ExecutionLayer.XPOSED else null
        }
        if (meta.typeId == TriggerTypes.QS_TILE) {
            // The tile provider lives in the SystemUI process, so the system_server heartbeat
            // means nothing here; only the SystemUI switch decides. When it is off, fall back to
            // the accessibility implementation rather than reporting "no layer": NORMAL is a real
            // provider and its permission request is what the editor must show.
            return if (uiHookReady(context)) ExecutionLayer.XPOSED else ExecutionLayer.NORMAL
        }
        val layers = meta.supports.map { it.layer }.toSet()
        return when {
            ExecutionLayer.XPOSED in layers && hookReady(context) -> ExecutionLayer.XPOSED
            ExecutionLayer.ROOT in layers && Root.findSu() != null -> ExecutionLayer.ROOT
            ExecutionLayer.NORMAL in layers -> ExecutionLayer.NORMAL
            else -> null
        }
    }

    /**
     * Permission keys the selected implementation really needs. [ComponentMeta.permissions] is
     * the declared union across layers; the normal fallback's accessibility/usage permission
     * must not block a foreground rule that a ready system hook already serves. Permissions
     * declared outside every layer stay unconditional.
     */
    fun requiredPermissions(meta: ComponentMeta, context: Context): List<String> {
        if (meta.kind != ComponentKind.TRIGGER) return meta.permissions
        val layer = selectedLayer(meta, context) ?: return meta.permissions
        return requiredPermissionsFor(meta, layer)
    }

    /**
     * Permission keys for an explicitly chosen layer. Only the ready system hook may drop the
     * normal foreground fallback's permission: Root serves clones, but the main app's foreground
     * events still come from the normal watcher, so ROOT keeps [ExecutionLayer.NORMAL]'s keys.
     */
    internal fun requiredPermissionsFor(meta: ComponentMeta, layer: ExecutionLayer): List<String> {
        if (meta.kind != ComponentKind.TRIGGER) return meta.permissions
        val support = meta.supports.firstOrNull { it.layer == layer } ?: return meta.permissions
        val normal = meta.supports.firstOrNull { it.layer == ExecutionLayer.NORMAL }?.permissions.orEmpty()
        val layerBound = meta.supports.flatMap { it.permissions }.toSet()
        val unmapped = meta.permissions.filterNot { it in layerBound }
        val fallback = if (layer == ExecutionLayer.XPOSED) emptyList() else normal
        return (support.permissions + fallback + unmapped).distinct()
    }
}

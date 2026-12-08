package com.flowglass.demo.xposed.systemui

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import com.flowglass.demo.xposed.HookBridge
import com.flowglass.demo.xposed.HookEvent
import com.flowglass.demo.xposed.HookFailureGuard
import com.flowglass.demo.xposed.HookSpec
import com.flowglass.demo.xposed.ObserveCallback
import com.flowglass.demo.xposed.SystemHookDispatcher
import com.flowglass.demo.xposed.SystemHookFamily
import com.flowglass.demo.xposed.SystemHookProtocol

private const val TAG = "FlowGlass/SystemUIHook"

/**
 * Read-only hooks inside the SystemUI process.
 *
 * This is deliberately separate from the system_server [com.flowglass.demo.xposed.SystemHook]:
 * SystemUI has its own process lifecycle, its own scope checkbox in LSPosed, and different class
 * names for the same user actions. Installing here never changes a return value or skips a method.
 */
internal object SystemUiHook {
    @Volatile private var installed = false

    fun install(bridge: HookBridge, classLoader: ClassLoader) {
        if (installed) return
        installed = true
        val runtime = SystemUiRuntime(bridge)
        runtime.installBootstrap(classLoader)
    }
}

private class SystemUiRuntime(private val bridge: HookBridge) {
    private data class Config(
        val enabled: Boolean,
        val token: String,
        val families: Int,
    )

    private val log: (String) -> Unit = { message -> runCatching { bridge.log("$TAG $message") } }
    private val dispatcher = SystemHookDispatcher(log = log, sender = { event -> client?.send(event) })
    private var client: SystemUiEventClient? = null
    private var context: Context? = null
    private var classLoader: ClassLoader? = null
    private var receiverRegistered = false
    private var installedFamilies = 0
    private var hooks = 0
    private var availableFamilies = 0
    private var lastKeyguardShowing: Boolean? = null
    private var lastShadeExpanded: Boolean? = null
    @Volatile private var config = Config(enabled = false, token = "", families = 0)

    private val configReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != SystemUiProtocol.ACTION_CONFIG) return
            HookFailureGuard.run("systemui config receiver", log) { onConfigChanged() }
        }
    }

    fun installBootstrap(loader: ClassLoader) {
        classLoader = loader
        var hooked = 0
        for (spec in SystemUiHookCandidates.bootstrap) {
            val count = runCatching {
                val clazz = bridge.findClass(spec.className, loader)
                bridge.hookAllMethods(
                    clazz,
                    spec.methodName,
                    spec,
                    ObserveCallback { thisObject, _, _ ->
                        val ctx = thisObject as? Context ?: return@ObserveCallback
                        HookFailureGuard.run("systemui context ready", log) { onContext(ctx) }
                    },
                )
            }.onFailure {
                log("bootstrap ${spec.label} failed: ${it.javaClass.simpleName}: ${it.message}")
            }.getOrDefault(0)
            hooked += count
        }
        log("bootstrap hooks=$hooked")
        dispatcher.warmUp()
    }

    private fun onContext(context: Context) {
        if (this.context != null) return
        this.context = context.applicationContext ?: context
        registerConfigReceiver()
        applyConfig()
    }

    @SuppressLint("UnspecifiedRegisterReceiverFlag")
    private fun registerConfigReceiver() {
        if (receiverRegistered) return
        val ctx = context ?: return
        runCatching {
            val filter = IntentFilter(SystemUiProtocol.ACTION_CONFIG)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                ctx.registerReceiver(configReceiver, filter, Context.RECEIVER_EXPORTED)
            } else {
                ctx.registerReceiver(configReceiver, filter)
            }
            receiverRegistered = true
        }.onFailure { log("config receiver failed: ${it.javaClass.simpleName}") }
    }

    private fun onConfigChanged() {
        applyConfig()
    }

    private fun applyConfig() {
        val ctx = context ?: return
        val prefs = bridge.readPreferences(SystemUiProtocol.PREFS)
        config = Config(
            enabled = prefs[SystemUiProtocol.KEY_ENABLED]?.toBoolean() ?: false,
            token = prefs[SystemUiProtocol.KEY_TOKEN].orEmpty(),
            families = (prefs[SystemUiProtocol.KEY_FAMILIES]?.toIntOrNull() ?: 0) and
                (SystemHookFamily.QS_TILE.mask or SystemHookFamily.SHADE.mask or SystemHookFamily.KEYGUARD.mask),
        )
        log("config enabled=${config.enabled} families=${config.families} token=${config.token.isNotBlank()}")
        if (config.enabled) {
            installEventHooks()
            ensureClient(ctx)
        }
        client?.onConfigChanged()
    }

    private fun ensureClient(ctx: Context) {
        if (client == null) {
            client = SystemUiEventClient(
                context = ctx,
                log = log,
                config = {
                    val current = config
                    SystemUiEventClient.Config(
                        enabled = current.enabled,
                        token = current.token,
                        families = current.families,
                    )
                },
                stats = {
                    SystemUiEventClient.Stats(hooks, availableFamilies)
                },
            )
        }
        client?.onConfigChanged()
    }

    private fun installEventHooks() {
        installFamily(SystemUiHookCandidates.qsTile, SystemHookFamily.QS_TILE)
        installFamily(SystemUiHookCandidates.shade, SystemHookFamily.SHADE)
        installFamily(SystemUiHookCandidates.keyguard, SystemHookFamily.KEYGUARD)
        log("event hooks=$hooks available=${availableFamilies.toString(16)} families=${installedFamilies.toString(16)}")
    }

    /** Installed families are skipped; a family that was missing is retried on the next config. */
    private fun installFamily(candidates: List<HookSpec>, family: SystemHookFamily) {
        if (installedFamilies and family.mask != 0) return
        val count = installFirst(candidates, family)
        if (count > 0) {
            installedFamilies = installedFamilies or family.mask
            hooks += count
        }
    }

    private fun installFirst(candidates: List<HookSpec>, family: SystemHookFamily): Int {
        val loader = classLoader ?: return 0
        for (spec in candidates) {
            val count = runCatching {
                val clazz = bridge.findClass(spec.className, loader)
                bridge.hookAllMethods(clazz, spec.methodName, spec, callbackFor(spec))
            }.onFailure {
                log("hook ${spec.label} failed: ${it.javaClass.simpleName}: ${it.message}")
            }.getOrDefault(0)
            if (count > 0) {
                availableFamilies = availableFamilies or family.mask
                log("installed ${spec.label} hooks=$count")
                return count
            }
        }
        log("no hook point for ${family.name}")
        return 0
    }

    private fun callbackFor(spec: HookSpec): ObserveCallback = when (spec.family) {
        SystemHookFamily.QS_TILE -> ObserveCallback { thisObject, _, _ ->
            HookFailureGuard.run("qs tile callback", log) { onQSTile(thisObject) }
        }
        SystemHookFamily.SHADE -> ObserveCallback { thisObject, args, _ ->
            HookFailureGuard.run("shade callback", log) { onShade(thisObject, args, spec) }
        }
        else -> ObserveCallback { _, args, _ ->
            HookFailureGuard.run("keyguard callback", log) { onKeyguard(args) }
        }
    }

    private fun onQSTile(thisObject: Any?) {
        if (thisObject == null) return
        val spec = runCatching { bridge.callMethod(thisObject, "getTileSpec") as? String }.getOrNull()
        val label = runCatching {
            (bridge.callMethod(thisObject, "getTileLabel") as? CharSequence)?.toString()
        }.getOrNull()
        val text = label?.takeIf { it.isNotBlank() } ?: spec?.takeIf { it.isNotBlank() } ?: return
        emit(
            family = SystemHookFamily.QS_TILE,
            kind = SystemHookProtocol.EVENT_UI_QS_TILE,
            label = text,
            payload = spec.orEmpty(),
        )
    }

    private fun onKeyguard(args: Array<Any?>) {
        val showing = args.firstOrNull { it is Boolean } as? Boolean ?: return
        if (lastKeyguardShowing == showing) return
        lastKeyguardShowing = showing
        emit(
            family = SystemHookFamily.KEYGUARD,
            kind = if (showing) SystemHookProtocol.EVENT_KEYGUARD_LOCKED
            else SystemHookProtocol.EVENT_KEYGUARD_UNLOCKED,
            payload = if (showing) "locked" else "unlocked",
        )
    }

    private fun onShade(thisObject: Any?, args: Array<Any?>, spec: HookSpec) {
        // The primary candidate's boolean IS the fully-expanded flag. `setState(int, boolean)`'s
        // boolean is `force`, so read the controller's own flag after the call instead.
        val expanded = if (spec.methodName == "onShadeExpansionFullyChanged") {
            args.firstOrNull { it is Boolean } as? Boolean
        } else {
            runCatching { bridge.callMethod(thisObject, "isExpanded") as? Boolean }.getOrNull()
        } ?: return
        if (lastShadeExpanded == expanded) return
        lastShadeExpanded = expanded
        emit(
            family = SystemHookFamily.SHADE,
            kind = SystemHookProtocol.EVENT_UI_SHADE,
            payload = if (expanded) "expanded" else "collapsed",
        )
    }

    private fun emit(family: SystemHookFamily, kind: String, label: String? = null, payload: String? = null) {
        val current = config
        if (!current.enabled || current.families and family.mask == 0) return
        if (installedFamilies == 0) return
        dispatcher.enqueue(
            HookEvent(
                family = family,
                kind = kind,
                label = label,
                payload = payload,
                atEpochMs = System.currentTimeMillis(),
            ),
        )
    }
}

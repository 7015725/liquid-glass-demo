package com.flowglass.demo.xposed.a11y

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import com.flowglass.demo.system.a11y.A11yDirectWriter
import com.flowglass.demo.system.a11y.A11yEnforcePolicy
import com.flowglass.demo.system.a11y.A11yKeepAlivePolicy
import com.flowglass.demo.system.a11y.A11yServiceCatalog
import com.flowglass.demo.xposed.BroadcastRateLimiter
import com.flowglass.demo.xposed.ContentGate
import com.flowglass.demo.xposed.HookBridge
import com.flowglass.demo.xposed.HookFailureGuard
import com.flowglass.demo.xposed.HookSpec
import com.flowglass.demo.xposed.ObserveCallback
import com.flowglass.demo.xposed.observeOnlySpec
import com.flowglass.demo.xposed.sendToAppProcess

/**
 * system_server side of the multi-target keep-alive.
 *
 * Two jobs:
 * 1. observe disconnect callbacks and call the framework's own `bindLocked()` on a worker thread;
 * 2. observe the accessibility settings observer and, when a checked component disappears from
 *    `enabled_accessibility_services` (user toggle or ROM cleanup), write it back through
 *    `Settings.Secure` after a short delay. That is the only settings write in this module; the
 *    method-hook surface stays observe-only and the key intercept stays the only skip.
 *
 * Every callback and posted task is wrapped in [HookFailureGuard]; nothing here touches the hook's
 * read-only event bus.
 */
internal object A11yKeepAliveHook {
    private const val CONNECTION = "com.android.server.accessibility.AccessibilityServiceConnection"
    private const val ABSTRACT_CONNECTION = "com.android.server.accessibility.AbstractAccessibilityServiceConnection"
    // AOSP 10 names it AccessibilityContentObserver; some newer/ROM builds use SettingsObserver.
    private val SETTINGS_OBSERVERS = listOf(
        "com.android.server.accessibility.AccessibilityManagerService\$AccessibilityContentObserver",
        "com.android.server.accessibility.AccessibilityManagerService\$SettingsObserver",
    )
    private const val RECONCILE_DELAY_MS = 1_500L
    private const val FIELD_COMPONENT = "mComponentName"
    private const val FIELD_LOCK = "mLock"
    private const val FIELD_SERVICE = "mService"
    private const val FIELD_BOUND = "mBound"
    private const val MAX_TARGETS = 64
    private val COMPONENT = Regex("""^[A-Za-z0-9_]+(\.[A-Za-z0-9_]+)+/[A-Za-z0-9_.$]+$""")

    private val configGate = ContentGate()
    private val statusLimiter = BroadcastRateLimiter(1_000L)
    private val loadedLimiter = BroadcastRateLimiter(2_000L)
    private val disconnectLimiter = BroadcastRateLimiter(1_000L)
    private val lastWriteBack = HashMap<String, Long>()

    @Volatile private var bridge: HookBridge? = null
    @Volatile private var loader: ClassLoader? = null
    @Volatile private var context: Context? = null
    @Volatile private var receiverRegistered = false
    @Volatile private var enabled = false
    @Volatile private var targets: Set<String> = emptySet()
    @Volatile private var hookCount = 0
    @Volatile private var worker: A11yRepairWorker? = null
    @Volatile private var repairHandler: Handler? = null
    private val reconcileQueued = java.util.concurrent.atomic.AtomicBoolean(false)
    private val contextLock = Any()

    fun install(hookBridge: HookBridge, classLoader: ClassLoader) {
        HookFailureGuard.run("a11y keepalive install", hookBridge::log) {
            bridge = hookBridge
            loader = classLoader
            val classes = listOf(CONNECTION, ABSTRACT_CONNECTION)
                .mapNotNull { name -> runCatching { hookBridge.findClass(name, classLoader) }.getOrNull() }
            for (clazz in classes) {
                hookCount += hookBridge.hookAllMethods(
                    clazz,
                    "binderDied",
                    a11ySpec(clazz, "binderDied"),
                    ObserveCallback { conn, _, _ ->
                        onDisconnected(conn, null)
                    },
                )
                hookCount += hookBridge.hookAllMethods(
                    clazz,
                    "onServiceDisconnected",
                    a11ySpec(clazz, "onServiceDisconnected"),
                    ObserveCallback { conn, args, _ ->
                        onDisconnected(conn, args.firstOrNull() as? ComponentName)
                    },
                )
                hookCount += hookBridge.hookAllMethods(
                    clazz,
                    "onServiceConnected",
                    a11ySpec(clazz, "onServiceConnected"),
                    ObserveCallback { conn, args, _ ->
                        (args.firstOrNull() as? ComponentName)?.let { onConnected(conn, it) }
                    },
                )
                // Disabling a service in Settings unbinds it; that is the zero-delay signal to
                // check whether a checked component just disappeared from the enabled list.
                // Wrapped: an unsupported hook must not abort the rest of the install.
                hookCount += runCatching {
                    hookBridge.hookAllMethods(
                        clazz,
                        "unbindLocked",
                        a11ySpec(clazz, "unbindLocked"),
                        ObserveCallback { _, _, _ -> scheduleReconcile() },
                    )
                }.getOrDefault(0)
            }
            val handler = Handler(
                HandlerThread("flowglass-a11y-keepalive").apply { start() }.looper,
            )
            worker = A11yRepairWorker(
                ops = connectionOps(hookBridge),
                schedule = { delayMs, task -> handler.postDelayed(task, delayMs) },
                now = SystemClock::elapsedRealtime,
                log = ::log,
                onStatus = ::sendStatus,
            )
            repairHandler = handler
            // The framework's own settings observer is the earliest signal that the enabled list
            // changed; reconcile after it settles. No candidate class = this ROM renamed it, and
            // the app watchdog / root module still cover the gap.
            var observerHooks = 0
            for (name in SETTINGS_OBSERVERS) {
                val observer = runCatching { hookBridge.findClass(name, classLoader) }.getOrNull() ?: continue
                observerHooks += runCatching {
                    hookBridge.hookAllMethods(
                        observer,
                        "onChange",
                        a11ySpec(observer, "onChange"),
                        ObserveCallback { _, _, _ -> scheduleReconcile() },
                    )
                }.getOrDefault(0)
            }
            hookCount += observerHooks
            if (observerHooks == 0) hookBridge.log("a11y settings observer unavailable")
            hookBridge.log("a11y keepalive hooks=$hookCount")
            bootstrapContext(hookBridge, classLoader)
        }
    }

    fun supported(): Boolean = hookCount > 0

    /**
     * LSPosed can load a module after `ActivityThread.systemMain()` has already run (observed on
     * Android 14 + KernelSU), so a systemMain hook alone never yields a Context and the state
     * broadcast never leaves system_server. Try immediately, then retry from every late but
     * guaranteed system_server callback.
     */
    private fun bootstrapContext(b: HookBridge, classLoader: ClassLoader) {
        val retry = {
            HookFailureGuard.post(
                handler = Handler(Looper.getMainLooper()),
                where = "a11y system context",
                log = b::log,
            ) { ensureContext()?.let(::sendLoaded) }
        }
        retry()
        for ((className, method) in listOf(
            "android.app.ActivityThread" to "systemMain",
            "com.android.server.SystemServer" to "startBootstrapServices",
            "com.android.server.am.ActivityManagerService" to "systemReady",
        )) {
            runCatching {
                val clazz = b.findClass(className, classLoader)
                b.hookAllMethods(
                    clazz,
                    method,
                    observeOnlySpec("a11y.bootstrap.$method", className, method),
                    ObserveCallback { _, _, _ -> retry() },
                )
            }.onFailure {
                b.log("a11y bootstrap $className#$method unavailable: ${it.javaClass.simpleName}")
            }
        }
    }

    /** 无障碍保活只观察连接状态，不属于系统事件注册表，因此用只读声明。 */
    private fun a11ySpec(clazz: Class<*>, method: String): HookSpec =
        observeOnlySpec("a11y.${clazz.name.substringAfterLast('.')}.$method", clazz.name, method)

    private fun onConnected(connection: Any?, component: ComponentName) {
        HookFailureGuard.run("a11y connected", ::log) {
            sendStatus(component.flattenToString(), "active", "")
        }
    }

    private fun onDisconnected(connection: Any?, explicit: ComponentName?) {
        val b = bridge ?: return
        HookFailureGuard.run("a11y disconnected", b::log) {
            if (!enabled) return@run
            val component = explicit ?: readComponent(connection) ?: return@run
            val key = component.flattenToString()
            if (!disconnectLimiter.allow(key, SystemClock.elapsedRealtime())) return@run
            if (key !in targets) return@run
            sendStatus(key, "disconnected", "")
            val target = connection ?: return@run
            worker?.onDisconnected(key, target)
        }
    }

    private fun readComponent(connection: Any?): ComponentName? = runCatching {
        bridge?.getObjectField(connection, FIELD_COMPONENT) as? ComponentName
    }.getOrNull()

    /** Coalesces the burst of onChange calls that a single settings edit can produce. */
    private fun scheduleReconcile() {
        if (!enabled || targets.isEmpty()) return
        val handler = repairHandler ?: return
        if (!reconcileQueued.compareAndSet(false, true)) return
        handler.postDelayed(
            {
                HookFailureGuard.run("a11y reconcile", ::log) { reconcile() }
            },
            RECONCILE_DELAY_MS,
        )
    }

    /**
     * Re-adds checked components that were removed from `enabled_accessibility_services`.
     * Never touches an uninstalled or force-stopped (`FLAG_STOPPED`) package, and enforces the
     * 60 s per-component throttle via [A11yEnforcePolicy] so a ROM that keeps dropping the entry
     * does not turn this into a write loop.
     */
    private fun reconcile() {
        reconcileQueued.set(false)
        if (!enabled || targets.isEmpty()) return
        val ctx = ensureContext() ?: return
        val enabledComponents = A11yServiceCatalog.enabledComponents(ctx)
        var repaired = 0
        for (component in targets) {
            val canonical = A11yServiceCatalog.canonicalComponent(component) ?: continue
            if (canonical in enabledComponents) continue
            val info = runCatching {
                ctx.packageManager.getApplicationInfo(component.substringBefore('/'), 0)
            }.getOrNull() ?: continue
            val now = SystemClock.elapsedRealtime()
            val decision = A11yEnforcePolicy.decide(
                isTarget = true,
                componentEnabled = false,
                installed = true,
                appStopped = (info.flags and ApplicationInfo.FLAG_STOPPED) != 0,
                lastAttemptAt = lastWriteBack[canonical] ?: 0L,
                now = now,
            )
            if (!decision.enable) continue
            lastWriteBack[canonical] = now
            if (writeBack(ctx, canonical)) {
                repaired++
                sendStatus(component, "repaired", "hook")
            } else {
                sendStatus(component, "error", "write_failed")
            }
        }
        if (repaired > 0) log("settings write-back repaired=$repaired")
    }

    private fun writeBack(ctx: Context, component: String): Boolean = runCatching {
        val key = Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        val current = Settings.Secure.getString(ctx.contentResolver, key).orEmpty()
        val next = A11yDirectWriter.append(current, component) ?: return true
        Settings.Secure.putString(ctx.contentResolver, key, next)
        Settings.Secure.putInt(ctx.contentResolver, Settings.Secure.ACCESSIBILITY_ENABLED, 1)
        component in A11yServiceCatalog.enabledComponents(ctx)
    }.getOrDefault(false)

    private fun connectionOps(b: HookBridge): A11yConnectionOps = object : A11yConnectionOps {
        override fun componentOf(connection: Any): String? = readComponent(connection)?.flattenToString()

        override fun isAlive(connection: Any): Boolean = isAliveWith(b, connection)

        override fun decide(component: String, connection: Any, attempts: Int): A11yKeepAlivePolicy.Result {
            val ctx = ensureContext()
                ?: return A11yKeepAlivePolicy.Result(false, "no_context")
            val pkg = component.substringBefore('/')
            val master = runCatching {
                Settings.Secure.getInt(ctx.contentResolver, Settings.Secure.ACCESSIBILITY_ENABLED, 0) == 1
            }.getOrDefault(false)
            val stillEnabled = component in A11yServiceCatalog.enabledComponents(ctx)
            val stopped = runCatching {
                (ctx.packageManager.getApplicationInfo(pkg, 0).flags and ApplicationInfo.FLAG_STOPPED) != 0
            }.getOrDefault(true)
            return A11yKeepAlivePolicy.decide(
                isTarget = component in targets,
                keepAliveEnabled = enabled && targets.isNotEmpty(),
                a11yMasterEnabled = master,
                componentEnabled = stillEnabled,
                appStopped = stopped,
                alreadyBound = isAliveWith(b, connection),
                attempts = attempts,
            )
        }

        override fun bind(connection: Any): Boolean = bindLocked(b, connection)

        override fun onRepaired(component: String) = sendStatus(component, "repaired", "")
    }

    /**
     * Calls the framework's own binding path. `bindLocked` expects the connection lock to be held;
     * when the framework still thinks it is bound to a dead binder, drop that stale binding first.
     */
    private fun bindLocked(b: HookBridge, connection: Any): Boolean {
        val lock = runCatching { b.getObjectField(connection, FIELD_LOCK) }.getOrNull() ?: return false
        synchronized(lock) {
            if (isAliveWith(b, connection)) return true
            val stillBound = runCatching { b.getObjectField(connection, FIELD_BOUND) as? Boolean ?: false }
                .getOrDefault(false)
            if (stillBound) runCatching { b.callMethod(connection, "unbindLocked") }
            return runCatching { b.callMethod(connection, "bindLocked") != false }.getOrDefault(false)
        }
    }

    private fun isAliveWith(b: HookBridge, connection: Any): Boolean =
        runCatching { b.getObjectField(connection, FIELD_SERVICE) }.getOrNull() != null

    private fun ensureContext(): Context? {
        context?.let { return it }
        synchronized(contextLock) {
            context?.let { return it }
            val b = bridge ?: return null
            val cl = loader ?: return null
            val captured = runCatching {
                val threadClass = b.findClass("android.app.ActivityThread", cl)
                val thread = b.callStaticMethod(threadClass, "currentActivityThread")
                b.callMethod(thread, "getSystemContext") as? Context
            }.getOrNull() ?: return null
            context = captured
            registerConfigReceiver(captured)
            return captured
        }
    }

    private fun registerConfigReceiver(ctx: Context) {
        if (receiverRegistered) return
        val filter = IntentFilter(A11yKeepAliveProtocol.ACTION_CONFIG)
        if (Build.VERSION.SDK_INT >= 33) {
            ctx.registerReceiver(configReceiver, filter, A11yKeepAliveProtocol.PERMISSION, null, Context.RECEIVER_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            ctx.registerReceiver(configReceiver, filter, A11yKeepAliveProtocol.PERMISSION, null)
        }
        receiverRegistered = true
    }

    private val configReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            HookFailureGuard.run("a11y config", ::log) {
                if (intent?.action != A11yKeepAliveProtocol.ACTION_CONFIG) return@run
                val newEnabled = intent.getBooleanExtra(A11yKeepAliveProtocol.EXTRA_ENABLED, false)
                val newTargets = parseTargets(intent.getStringExtra(A11yKeepAliveProtocol.EXTRA_TARGETS))
                val appKnowsLoaded = intent.getBooleanExtra(A11yKeepAliveProtocol.EXTRA_APP_KNOWS_LOADED, false)
                if (configGate.allow("$newEnabled|${newTargets.sorted()}|$appKnowsLoaded")) {
                    enabled = newEnabled
                    targets = newTargets
                    log("config enabled=$newEnabled targets=${newTargets.size}")
                }
                if (newEnabled && newTargets.isNotEmpty()) scheduleReconcile()
                if (!appKnowsLoaded) ensureContext()?.let(::sendLoaded)
            }
        }
    }

    private fun parseTargets(raw: String?): Set<String> {
        if (raw.isNullOrBlank()) return emptySet()
        return raw.split('\n').asSequence().filter { COMPONENT.matches(it) }.take(MAX_TARGETS).toSet()
    }

    private fun sendLoaded(ctx: Context) {
        if (!loadedLimiter.allow("loaded:$hookCount", SystemClock.elapsedRealtime())) return
        runCatching {
            ctx.sendToAppProcess(
                Intent(A11yKeepAliveProtocol.ACTION_LOADED)
                    .setClassName(A11yKeepAliveProtocol.APP_PACKAGE, A11yKeepAliveProtocol.RECEIVER)
                    .putExtra(A11yKeepAliveProtocol.EXTRA_HOOKS, hookCount)
                    .putExtra(A11yKeepAliveProtocol.EXTRA_SUPPORTED, hookCount > 0),
            )
        }
    }

    internal fun sendStatus(component: String, state: String, reason: String) {
        val ctx = context ?: return
        if (!statusLimiter.allow("$component|$state", SystemClock.elapsedRealtime())) return
        val now = System.currentTimeMillis()
        runCatching {
            ctx.sendToAppProcess(
                Intent(A11yKeepAliveProtocol.ACTION_STATUS)
                    .setClassName(A11yKeepAliveProtocol.APP_PACKAGE, A11yKeepAliveProtocol.RECEIVER)
                    .putExtra(A11yKeepAliveProtocol.EXTRA_COMPONENT, component)
                    .putExtra(A11yKeepAliveProtocol.EXTRA_STATE, state)
                    .putExtra(A11yKeepAliveProtocol.EXTRA_REASON, reason)
                    .putExtra(A11yKeepAliveProtocol.EXTRA_AT, now),
            )
        }
    }

    private fun log(message: String) {
        runCatching { bridge?.log(message) }
    }
}

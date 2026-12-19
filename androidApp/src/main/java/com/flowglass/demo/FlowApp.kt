package com.flowglass.demo

import android.app.Activity
import android.app.Application
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import com.flowglass.demo.system.Perms
import com.flowglass.demo.system.Root
import com.flowglass.demo.system.RunningNotification
import com.flowglass.demo.system.SystemHookSettings
import com.flowglass.demo.system.SystemRulePublisher
import com.flowglass.demo.system.exec.JavaCodeCrashMarker
import com.flowglass.demo.system.log.CrashLogHandler
import com.flowglass.demo.system.log.DiagnosticLevel
import com.flowglass.demo.system.log.FlowLog
import com.flowglass.demo.system.trigger.FlowNotificationListener
import com.flowglass.demo.system.trigger.TriggerService
import com.flowglass.demo.ui.AppRuntime
import com.flowglass.demo.ui.primeComposeStateOnMainThread
import com.flowglass.demo.xposed.ModernModuleStatus
import com.flowglass.demo.xposed.method.MethodHookConfigPublisher

/**
 * Installs the root-grant cache for every entry point, not just the Activity: a background
 * service or a boot receiver can execute a rule before any screen exists.
 */
class FlowApp : Application() {
    private var resumedActivities = 0
    private var lastListenerRebindAt = 0L
    private val watchHandler = Handler(Looper.getMainLooper())
    private val hookWatch = object : Runnable {
        override fun run() {
            if (resumedActivities == 0) return
            SystemHookSettings.watchHook(this@FlowApp)
            watchHandler.postDelayed(this, HOOK_WATCH_INTERVAL_MS)
        }
    }

    private fun ensureNotificationListenerBinding() {
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - lastListenerRebindAt < 5_000L) return
        if (!Perms.isNotificationListenerEnabled(this) || FlowNotificationListener.instance != null) return
        lastListenerRebindAt = now
        FlowLog.app(DiagnosticLevel.INFO, "FlowApp", "listener permission granted but not bound; start ensureConnected")
        Thread({
            runCatching { FlowNotificationListener.ensureConnected(this, 4_500L) }
        }, "flowglass-listener-rebind").apply { isDaemon = true }.start()
    }

    override fun onCreate() {
        super.onCreate()
        val runtime = AppRuntime.of(this)
        val crashHandler = CrashLogHandler.installProcessDefault(this, runtime.diagnosticLogs)
        FlowLog.install(runtime.diagnosticLogs, crashHandler)
        FlowLog.app(
            level = DiagnosticLevel.INFO,
            tag = "FlowApp",
            message = "application started",
        )
        // While any screen is visible the app is not a frozen background process, so it is safe
        // (and useful) to keep the system hook's liveness heartbeat running. It stops as soon as
        // the last activity pauses; the hook also stops on its own after a short grace period.
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityResumed(activity: Activity) {
                if (resumedActivities++ == 0) {
                    SystemHookSettings.watchHook(this@FlowApp)
                    watchHandler.postDelayed(hookWatch, HOOK_WATCH_INTERVAL_MS)
                    ensureNotificationListenerBinding()
                }
            }

            override fun onActivityPaused(activity: Activity) {
                if (resumedActivities > 0 && --resumedActivities == 0) {
                    watchHandler.removeCallbacks(hookWatch)
                }
            }

            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
            override fun onActivityStarted(activity: Activity) = Unit
            override fun onActivityStopped(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        })
        // Object-level Compose state must be initialized on main before any service or
        // broadcast receiver can touch it from a worker thread.
        primeComposeStateOnMainThread()
        Root.install(this)
        com.flowglass.demo.system.privileged.PrivilegedDaemons.install(this)
        // API101 no longer injects the module into its own app. Bind the framework service and
        // mark activation from that; the classic entry still marks itself through XposedEntry.
        ModernModuleStatus.install {
            MethodHookConfigPublisher.publish(this)
            // A rule snapshot published before the framework service was bound only reached the
            // module's normal SharedPreferences. Re-publish now so an API 101 hook can read the
            // framework remote group too.
            Thread { SystemRulePublisher.publish(this) }.start()
        }
        MethodHookConfigPublisher.publish(this)
        // Upgrade path: old builds created keepalive/triggers channels; only "running" remains.
        RunningNotification.cleanupLegacyChannels(this)
        // Re-send the persisted hook state after process/system restarts; the system hook starts
        // disabled when its own process is recreated.
        SystemHookSettings.broadcastState(this)
        // Seed the system-side rule snapshot; rule edits republish through TriggerHost.
        Thread { SystemRulePublisher.publish(this) }.start()
        // The hook may have loaded before this process existed and holds no rules yet.
        SystemRulePublisher.announce(this)
        com.flowglass.demo.system.clipboard.ClipboardArchive.sync(this)
        com.flowglass.demo.system.exec.ScreenOnTimeTracker.ensureStarted(this)
        // A reboot, an alarm or a plain launch all end here; the service itself decides whether
        // the engine switch and the enabled-rule set still justify listening.
        TriggerService.ensureStarted(this)
        // Package updates and OEM cleanups can leave notification access granted but the system
        // listener unbound; rebind off the main thread so notification components are not
        // incorrectly reported as degraded.
        ensureNotificationListenerBinding()
        // The accessibility watchdog follows the process and the checked list, not a particular
        // service: whenever Flowglass is alive and targets exist, checked services are re-added.
        val a11yTargets = com.flowglass.demo.system.a11y.A11yKeepAliveSettings.targets(this)
        com.flowglass.demo.system.a11y.A11yWatchdog.sync(this)
        if (a11yTargets.isNotEmpty()) {
            // system_server loses the hook config across its own restart; re-send it as soon as
            // the app comes up so the zero-delay write-back has the checked list again.
            com.flowglass.demo.system.a11y.A11yKeepAliveSettings.broadcastConfig(this)
        }
        // A leftover run marker means the last Java Code action took the process down.
        val javaCodeCrashed = JavaCodeCrashMarker.consumeCrash(this)
        if (javaCodeCrashed) {
            FlowLog.recordCrash(
                source = "JavaCodeCrashMarker",
                summary = "上次 Java 代码运行异常结束（进程在执行期间退出）",
            )
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                android.widget.Toast.makeText(
                    this, "上次 Java 代码运行异常结束", android.widget.Toast.LENGTH_LONG,
                ).show()
            }
        }
        val leftoverScriptBreadcrumb = com.flowglass.demo.system.exec.ScriptCrashBreadcrumb.consumeLeftover(this)
        com.flowglass.demo.system.log.ProcessExitReasonRecorder.collectAndRecordAsync(
            context = this,
            leftoverBreadcrumb = leftoverScriptBreadcrumb,
            javaCodeMarkerAlreadyRecorded = javaCodeCrashed,
        )
    }
}

/** How often a visible app screen re-arms the system hook's liveness heartbeat. */
private const val HOOK_WATCH_INTERVAL_MS = 30_000L

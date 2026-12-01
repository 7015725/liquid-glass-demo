package com.flowglass.demo

import android.app.Application
import com.flowglass.demo.system.Root
import com.flowglass.demo.system.RunningNotification
import com.flowglass.demo.system.SystemHookSettings
import com.flowglass.demo.system.SystemRulePublisher
import com.flowglass.demo.system.exec.JavaCodeCrashMarker
import com.flowglass.demo.system.trigger.TriggerService
import com.flowglass.demo.ui.primeComposeStateOnMainThread
import com.flowglass.demo.xposed.ModernModuleStatus
import com.flowglass.demo.xposed.method.MethodHookConfigPublisher

/**
 * Installs the root-grant cache for every entry point, not just the Activity: a background
 * service or a boot receiver can execute a rule before any screen exists.
 */
class FlowApp : Application() {
    override fun onCreate() {
        super.onCreate()
        // Object-level Compose state must be initialized on main before any service or
        // broadcast receiver can touch it from a worker thread.
        primeComposeStateOnMainThread()
        Root.install(this)
        // API101 no longer injects the module into its own app. Bind the framework service and
        // mark activation from that; the classic entry still marks itself through XposedEntry.
        ModernModuleStatus.install {
            MethodHookConfigPublisher.publish(this)
        }
        MethodHookConfigPublisher.publish(this)
        // Upgrade path: old builds created keepalive/triggers channels; only "running" remains.
        RunningNotification.cleanupLegacyChannels(this)
        // Re-send the persisted hook state after process/system restarts; the system hook starts
        // disabled when its own process is recreated.
        SystemHookSettings.broadcastState(this)
        // Seed the system-side rule snapshot; rule edits republish through TriggerHost.
        Thread { SystemRulePublisher.publish(this) }.start()
        com.flowglass.demo.system.clipboard.ClipboardArchive.sync(this)
        // A reboot, an alarm or a plain launch all end here; the service itself decides whether
        // the engine switch and the enabled-rule set still justify listening.
        TriggerService.ensureStarted(this)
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
        if (JavaCodeCrashMarker.consumeCrash(this)) {
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                android.widget.Toast.makeText(
                    this, "上次 Java 代码运行异常结束", android.widget.Toast.LENGTH_LONG,
                ).show()
            }
        }
    }
}

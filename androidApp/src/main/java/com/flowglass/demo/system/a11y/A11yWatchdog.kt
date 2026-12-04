package com.flowglass.demo.system.a11y

import android.content.Context
import android.content.pm.ApplicationInfo
import android.util.Log
import com.flowglass.demo.system.Root
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/**
 * App-side enforcement. While the Flowglass process is alive it re-adds every checked service that
 * disappeared from `enabled_accessibility_services` within [PERIOD_MS], preferring the in-process
 * [A11yDirectWriter] and falling back to the same root script the button uses.
 *
 * The root module does the same from boot and does not depend on this process; this loop only
 * shortens the gap while Flowglass is running. The "do not fight the user" rules live in
 * [A11yEnforcePolicy]: only checked services, only while keep-alive is on, never a force-stopped
 * package. The system master switch is deliberately not consulted.
 */
internal object A11yWatchdog {
    private const val PERIOD_MS = 10_000L
    private const val TAG = "FlowglassA11y"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lastAttempt = ConcurrentHashMap<String, Long>()

    @Volatile private var job: Job? = null

    /** Read-only lifetime probe for diagnostics and the lifetime tests. */
    internal val isRunning: Boolean get() = job?.isActive == true

    /**
     * Single coordinator for the patrol lifetime: the checked target list is the only input.
     * Every owner (application start, keep-alive service, accessibility page, settings change)
     * calls this instead of starting or stopping the loop directly, so tearing down one service
     * cannot cancel a patrol that another selected target still needs.
     */
    @Synchronized
    fun sync(context: Context) {
        if (A11yKeepAliveSettings.targets(context).isEmpty()) stop() else start(context)
    }

    @Synchronized
    private fun start(context: Context) {
        if (job?.isActive == true) return
        val app = context.applicationContext
        job = scope.launch {
            while (isActive) {
                runCatching { enforceOnce(app) }
                    .onFailure { Log.w(TAG, "watchdog failed: ${it.javaClass.simpleName}") }
                delay(PERIOD_MS)
            }
        }
    }

    @Synchronized
    fun stop() {
        job?.cancel()
        job = null
    }

    /** Boot path: one pass without starting the foreground service. */
    fun enforceOnceAsync(context: Context) {
        val app = context.applicationContext
        scope.launch { runCatching { enforceOnce(app) } }
    }

    /** Returns how many components were written back. Also records per-row status for the page. */
    suspend fun enforceOnce(context: Context): Int {
        val targets = A11yKeepAliveSettings.targets(context)
        if (targets.isEmpty()) return 0
        // Nothing to write with: do not paint every row as failed while the user has neither the
        // direct permission nor a root grant yet.
        if (!A11yDirectWriter.canWrite(context) && !Root.check(request = false).granted) return 0
        val enabled = A11yServiceCatalog.enabledComponents(context)
        val pm = context.packageManager
        var repaired = 0
        for (target in targets) {
            val canonical = A11yServiceCatalog.canonicalComponent(target) ?: continue
            if (canonical in enabled) continue
            val pkg = target.substringBefore('/')
            val info = runCatching { pm.getApplicationInfo(pkg, 0) }.getOrNull()
            val now = System.currentTimeMillis()
            val decision = A11yEnforcePolicy.decide(
                isTarget = true,
                componentEnabled = false,
                installed = info != null,
                appStopped = info?.let { (it.flags and ApplicationInfo.FLAG_STOPPED) != 0 } ?: false,
                lastAttemptAt = lastAttempt[canonical] ?: 0L,
                now = now,
            )
            if (!decision.enable) continue
            lastAttempt[canonical] = now
            if (enableNow(context, target)) {
                repaired++
                A11yKeepAliveSettings.recordStatus(
                    context, canonical, A11yKeepAliveSettings.State.REPAIRED, "", now,
                )
                A11yKeepAliveSettings.bumpRestored(context)
            } else {
                A11yKeepAliveSettings.recordStatus(
                    context, canonical, A11yKeepAliveSettings.State.ERROR, "enable_failed", now,
                )
            }
        }
        return repaired
    }

    private suspend fun enableNow(context: Context, component: String): Boolean {
        if (A11yDirectWriter.enable(context, component)) return true
        val info = Root.check(request = false)
        if (!info.granted) return false
        val direct = A11yServiceEnabler.enable(productionRunner(info), component)
        if (direct !is A11yServiceEnabler.Result.Failed) return true
        // A persistent root shell can refuse `settings`; a one-shot `su -c` often still writes.
        val oneShot = A11yServiceEnabler.enable(
            A11yKsuModuleRunner { script ->
                Root.runProcess(listOf(info.suPath, "-c", script), timeoutMs = 30_000, outputLimit = 8_000)
            },
            component,
        )
        return oneShot !is A11yServiceEnabler.Result.Failed
    }
}

package com.flowglass.demo.system.trigger

import android.content.Context
import android.os.PowerManager
import android.util.Log
import com.flowglass.demo.system.Root
import com.flowglass.demo.system.exec.RootSessions
import com.flowglass.engine.trigger.TriggerKinds
import com.flowglass.engine.trigger.TriggerSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

internal data class ForegroundApp(val packageName: String, val userId: Int)

/**
 * Clone-only fallback for foreground events. The main app is still watched by the normal
 * UsageStats watcher; this poller only reads the system task dump when a rule actually names a
 * clone, and only while the screen is interactive.
 */
internal class RootForegroundWatcher(
    private val context: Context,
    private val scope: CoroutineScope,
    private val emit: (String, TriggerSource, Map<String, String>) -> Unit,
    private val screenOn: (() -> Boolean)? = null,
    private val dump: (suspend () -> String?)? = null,
) {
    private var job: Job? = null
    private var lastForeground: ForegroundApp? = null

    fun start(hasCloneTarget: () -> Boolean) {
        if (job?.isActive == true) return
        job = scope.launch {
            while (isActive) {
                if (!hasCloneTarget() || !isScreenOn()) {
                    delay(POLL_MS)
                    continue
                }
                // Root may be granted, revoked or restored after this watcher started. A missing
                // grant is a retryable state, not the end of the watcher.
                val foreground = if (dump != null) {
                    val output = dump.invoke()
                    if (output == null) {
                        delay(ROOT_RETRY_MS)
                        continue
                    }
                    parseForeground(output)
                } else {
                    queryDefaultForeground() ?: run {
                        delay(ROOT_RETRY_MS)
                        continue
                    }
                }
                if (foreground != null && foreground != lastForeground) {
                    // A main-user app ends a clone's foreground stay without emitting here.
                    lastForeground = foreground
                    if (foreground.userId != 0) {
                        emit(
                            TriggerKinds.APP,
                            TriggerSource.APP,
                            mapOf(
                                "app" to "${foreground.packageName}@${foreground.userId}",
                                "app.user" to foreground.userId.toString(),
                            ),
                        )
                    }
                }
                delay(POLL_MS)
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
        lastForeground = null
    }

    private fun isScreenOn(): Boolean =
        screenOn?.invoke() ?: (context.getSystemService(PowerManager::class.java)?.isInteractive == true)

    private suspend fun queryDefaultForeground(): ForegroundApp? {
        val root = runCatching { Root.check(request = false) }.getOrNull() ?: return null
        if (!root.granted) return null
        val fast = runCatching {
            com.flowglass.demo.system.privileged.PrivilegedDaemons.getTopActivity(root, timeoutMs = 2_500L)
        }.getOrNull()
        val fastInfo = (fast as? com.flowglass.demo.system.privileged.PrivilegedResult.Ok)?.value
        if (fastInfo != null && fastInfo.packageName.isNotBlank()) {
            return ForegroundApp(fastInfo.packageName, fastInfo.userId)
        }
        val output = defaultDump(root) ?: return null
        return parseForeground(output)
    }

    private suspend fun defaultDump(root: com.flowglass.demo.system.RootInfo): String? {
        val result = runCatching {
            RootSessions.run(
                root,
                "dumpsys activity activities | grep -E 'topResumedActivity=|mResumedActivity:' | head -n 4",
                timeoutMs = 8_000,
                outputLimit = 16 * 1024,
            )
        }.getOrNull() ?: return null
        return result.takeUnless { it.timedOut || it.truncated }?.output
    }

    companion object {
        private const val POLL_MS = 2_000L
        private const val ROOT_RETRY_MS = 30_000L
        private val TOP_RESUMED = Regex(
            """topResumedActivity=ActivityRecord\{[^\n]*?\bu(\d+)\s+([A-Za-z0-9_.]+)/""",
        )
        private val RESUMED = Regex(
            """mResumedActivity:\s*ActivityRecord\{[^\n]*?\bu(\d+)\s+([A-Za-z0-9_.]+)/""",
        )

        internal fun parseForeground(output: String): ForegroundApp? {
            val match = TOP_RESUMED.find(output) ?: RESUMED.find(output) ?: return null
            val userId = match.groupValues[1].toIntOrNull() ?: return null
            val packageName = match.groupValues[2]
            return ForegroundApp(packageName, userId)
        }
    }
}

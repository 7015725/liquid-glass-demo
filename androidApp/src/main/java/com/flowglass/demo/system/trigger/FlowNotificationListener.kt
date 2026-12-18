package com.flowglass.demo.system.trigger

import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.IBinder
import android.os.SystemClock
import com.flowglass.demo.system.log.DiagnosticLevel
import com.flowglass.demo.system.log.FlowLog
import android.service.notification.NotificationListenerService
import android.service.notification.NotificationListenerService.RankingMap
import android.service.notification.StatusBarNotification
import com.flowglass.demo.system.Perms
import com.flowglass.demo.system.Root
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.runBlocking

internal data class NotificationInfo(
    val app: String,
    val title: String,
    val text: String,
    val subtext: String,
    val category: String,
    val channel: String,
    val ongoing: Boolean,
    val userId: Int,
    val id: Int,
    val tag: String,
    val postedAt: Long,
    val removed: Boolean,
    /** True when the same notification key was already seen and its displayed fields changed. */
    val updated: Boolean = false,
)

/** Process-wide fan-out from the system notification listener to the trigger host. */
internal object NotificationEvents {
    typealias Listener = (NotificationInfo) -> Unit
    private val listeners = CopyOnWriteArrayList<Listener>()

    fun add(listener: Listener) {
        listeners.addIfAbsent(listener)
    }

    fun remove(listener: Listener) {
        listeners.remove(listener)
    }

    fun dispatch(info: NotificationInfo) {
        listeners.forEach { listener -> runCatching { listener(info) } }
    }
}

/**
 * Requires notification access in system settings. It forwards only display fields and state
 * flags; the full payload, RemoteViews and PendingIntents remain inside the system service.
 */
open class FlowNotificationListener : NotificationListenerService() {
    /** Recent notification keys and their display fingerprints; bounded to avoid process growth. */
    private val seen = LinkedHashMap<String, String>()

    override fun onCreate() {
        super.onCreate()
        FlowLog.app(DiagnosticLevel.INFO, "NotifListener", "service onCreate")
    }

    override fun onBind(intent: Intent?): IBinder? {
        FlowLog.app(DiagnosticLevel.INFO, "NotifListener", "service onBind action=${intent?.action}")
        return super.onBind(intent)
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        instance = this
        FlowLog.app(DiagnosticLevel.INFO, "NotifListener", "onListenerConnected")
    }

    override fun onListenerDisconnected() {
        FlowLog.app(DiagnosticLevel.WARN, "NotifListener", "onListenerDisconnected")
        if (instance === this) instance = null
        super.onListenerDisconnected()
    }

    override fun onDestroy() {
        FlowLog.app(DiagnosticLevel.INFO, "NotifListener", "service onDestroy")
        if (instance === this) instance = null
        super.onDestroy()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        val info = snapshot(sbn, removed = false) ?: return
        val key = notificationKey(sbn)
        val fingerprint = fingerprint(info)
        val previous = synchronized(seen) {
            val old = seen.put(key, fingerprint)
            if (seen.size > 128) {
                val oldest = seen.entries.iterator()
                if (oldest.hasNext()) {
                    oldest.next()
                    oldest.remove()
                }
            }
            old
        }
        NotificationEvents.dispatch(info.copy(updated = previous != null && previous != fingerprint))
    }

    override fun onNotificationRemoved(
        sbn: StatusBarNotification?,
        rankingMap: RankingMap?,
        reason: Int,
    ) {
        val info = snapshot(sbn, removed = true) ?: return
        synchronized(seen) { seen.remove(notificationKey(sbn)) }
        NotificationEvents.dispatch(info)
    }

    private fun notificationKey(sbn: StatusBarNotification?): String {
        val packageName = sbn?.packageName.orEmpty()
        val user = sbn?.user?.hashCode() ?: 0
        return "$packageName|$user|${sbn?.id}|${sbn?.tag.orEmpty()}"
    }

    private fun fingerprint(info: NotificationInfo): String =
        listOf(
            info.title, info.text, info.subtext, info.category, info.channel,
            info.ongoing.toString(), info.postedAt.toString(),
        ).joinToString("\u0000")

    private fun snapshot(sbn: StatusBarNotification?, removed: Boolean): NotificationInfo? {
        val packageName = sbn?.packageName ?: return null
        // The foreground service updates its own notification whenever the listening count
        // changes; feeding that back into a notification rule would loop forever.
        if (packageName == this.packageName) return null
        val notification = sbn.notification
        val extras = notification?.extras
        val bigText = extras?.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString().orEmpty()
        val rawText = extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
        val text = if (rawText.isEmpty()) bigText else rawText
        return NotificationInfo(
            app = packageName,
            title = extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty(),
            text = text,
            subtext = extras?.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString().orEmpty(),
            category = notification?.category.orEmpty(),
            channel = notification?.channelId.orEmpty(),
            ongoing = notification?.flags?.and(Notification.FLAG_ONGOING_EVENT) != 0,
            userId = sbn.user?.hashCode() ?: 0,
            id = sbn.id,
            tag = sbn.tag.orEmpty(),
            postedAt = sbn.postTime,
            removed = removed,
        )
    }

    companion object {
        @Volatile
        var instance: FlowNotificationListener? = null
            private set

        private const val REBIND_INTERVAL_MS = 500L
        private val lastRebindAt = AtomicLong(0L)

        /** Last connection attempt summary surfaced by the read-only deep probe. */
        @Volatile
        var lastConnectDiagnostic: String = "尚未执行重绑"
            private set

        /**
         * Waits for a granted listener to finish binding. Android can leave the permission
         * enabled (e.g. right after an APK update or returning from Settings) while the system
         * has not yet re-bound the service, which otherwise surfaces as seven degraded
         * notification components. Blocking; call from an IO/background thread.
         */
        fun ensureConnected(
            context: Context,
            timeoutMs: Long = 3_000L,
            allowRootRepair: Boolean = false,
        ): Boolean {
            val app = context.applicationContext ?: context
            if (!Perms.isNotificationListenerEnabled(app)) {
                lastConnectDiagnostic = "rawPermission=false"
                return false
            }
            if (instance != null) {
                lastConnectDiagnostic = "alreadyLive"
                return true
            }
            val component = ComponentName(app, FlowNotificationListener::class.java)
            val startedAt = SystemClock.elapsedRealtime()
            val first = pollForConnection(component, timeoutMs)
            var live = first.live
            var attempts = first.attempts
            var lastError = first.error
            var repair = "notNeeded"
            if (!live && allowRootRepair) {
                repair = repairWithRoot(app)
                if (repair.startsWith("rootRepair exit=0 timedOut=false")) {
                    val second = pollForConnection(component, 2_500L)
                    live = second.live
                    attempts += second.attempts
                    if (second.error.isNotBlank()) lastError = second.error
                }
            }
            val elapsed = SystemClock.elapsedRealtime() - startedAt
            lastConnectDiagnostic =
                "live=$live attempts=$attempts waited=${elapsed}ms error=${lastError.ifBlank { "none" }} repair=$repair"
            FlowLog.app(DiagnosticLevel.INFO, "NotifListener", "ensureConnected: $lastConnectDiagnostic")
            return live
        }

        private data class PollResult(val live: Boolean, val attempts: Int, val error: String)

        private fun pollForConnection(component: ComponentName, timeoutMs: Long): PollResult {
            val deadline = SystemClock.elapsedRealtime() + timeoutMs
            var nextRequestAt = 0L
            var attempts = 0
            var lastError = ""
            while (instance == null) {
                val now = SystemClock.elapsedRealtime()
                if (now >= deadline) break
                if (now >= nextRequestAt) {
                    val last = lastRebindAt.get()
                    if (now - last >= REBIND_INTERVAL_MS && lastRebindAt.compareAndSet(last, now)) {
                        attempts++
                        runCatching { NotificationListenerService.requestRebind(component) }
                            .onFailure {
                                lastError = "${it.javaClass.simpleName}:${it.message.orEmpty().take(100)}"
                            }
                    }
                    nextRequestAt = now + REBIND_INTERVAL_MS
                }
                runCatching { Thread.sleep(50L) }
            }
            return PollResult(instance != null, attempts, lastError)
        }

        /**
         * ColorOS can leave NMS with a stale bound entry after rapid APK updates: the listener is
         * allowed and not snoozed, but requestRebind is a no-op and the service is never created.
         * Cycle the grant once through the shell (root only, same access the user already holds) to
         * force NMS to unregister and bind a fresh connection.
         */
        private fun repairWithRoot(context: Context): String {
            val root = runBlocking {
                runCatching { Root.check(request = false) }.getOrNull()
            } ?: return "rootCheckFailed"
            if (!root.granted) return "rootUnavailable"
            val component = ComponentName(context, FlowNotificationListener::class.java).flattenToString()
            val altComponent = ComponentName(context, FlowNotificationListenerAlt::class.java).flattenToString()
            val quoted = "\"" + component + "\""
            val altQuoted = "\"" + altComponent + "\""
            val script = """
                COMP=$quoted
                ALT=$altQuoted
                has() { case "${'$'}1" in *FlowNotificationListener*) echo 1;; *) echo 0;; esac; }
                cur=${'$'}(/system/bin/settings get secure enabled_notification_listeners 2>&1)
                d=${'$'}(/system/bin/cmd notification disallow_listener "${'$'}COMP" 2>&1)
                /system/bin/sleep 1
                mid=${'$'}(/system/bin/settings get secure enabled_notification_listeners 2>&1)
                a=${'$'}(/system/bin/cmd notification allow_listener "${'$'}COMP" 2>&1)
                alt=${'$'}(/system/bin/cmd notification allow_listener "${'$'}ALT" 2>&1)
                /system/bin/sleep 2
                fin=${'$'}(/system/bin/settings get secure enabled_notification_listeners 2>&1)
                log=${'$'}(/system/bin/logcat -d -v threadtime -t 800 2>&1 | /system/bin/grep -iE 'Not binding|Unable to bind|notification listener|FlowNotificationListener|registerService|Enabling component|SecurityException|bindService' | /system/bin/tail -6)
                printf 'curHas=%s d=[%s] midHas=%s a=[%s] alt=[%s] finHas=%s\nlog=%s\n' "${'$'}(has "${'$'}cur")" "${'$'}d" "${'$'}(has "${'$'}mid")" "${'$'}a" "${'$'}alt" "${'$'}(has "${'$'}fin")" "${'$'}log"
            """.trimIndent()
            val result = runBlocking {
                runCatching {
                    Root.runProcess(
                        arguments = listOf(root.suPath, "-c", script),
                        timeoutMs = 8_000,
                        outputLimit = 2_000,
                    )
                }.getOrNull()
            } ?: return "rootRepair execFailed"
            val output = result.output.trim().replace('\n', ' ').take(900)
            return "rootRepair exit=${result.exitCode} timedOut=${result.timedOut} ${output.ifBlank { "out=empty" }}"
        }

        fun activeNotificationsSnapshot(): List<com.flowglass.engine.ActiveNotificationInfo>? {
            val service = instance ?: return null
            val list = runCatching { service.activeNotifications }.getOrNull() ?: return null
            return list.mapNotNull { sbn ->
                val pkg = sbn?.packageName ?: return@mapNotNull null
                if (pkg == service.packageName) return@mapNotNull null
                val extras = sbn.notification?.extras
                val title = extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
                val rawText = extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
                val text = rawText.ifEmpty {
                    extras?.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString().orEmpty()
                }
                com.flowglass.engine.ActiveNotificationInfo(pkg, title, text)
            }
        }

        fun removeNotifications(packageName: String, keyword: String, clearAll: Boolean): Int? {
            val service = instance ?: return null
            val list = runCatching { service.activeNotifications }.getOrNull() ?: return null
            val pkgFilter = packageName.trim()
            val kwFilter = keyword.trim()
            var removed = 0
            for (sbn in list) {
                val pkg = sbn?.packageName ?: continue
                if (pkg == service.packageName) continue
                if (!sbn.isClearable) continue
                if (!clearAll) {
                    if (pkgFilter.isNotEmpty() && pkg != pkgFilter) continue
                    if (kwFilter.isNotEmpty()) {
                        val extras = sbn.notification?.extras
                        val title = extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
                        val rawText = extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
                        val bigText = extras?.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString().orEmpty()
                        val combined = "$title\n$rawText\n$bigText"
                        if (!combined.contains(kwFilter, ignoreCase = true)) continue
                    }
                }
                if (runCatching { service.cancelNotification(sbn.key) }.isSuccess) {
                    removed++
                }
            }
            return removed
        }

        fun clickNotification(
            packageName: String,
            keyword: String,
            buttonText: String,
        ): Pair<Boolean, String> {
            val service = instance ?: return false to "通知使用权服务未连接"
            val list = runCatching { service.activeNotifications }.getOrNull()
                ?: return false to "无法读取当前活跃通知"
            val pkgFilter = packageName.trim()
            val kwFilter = keyword.trim()
            val btnFilter = buttonText.trim()
            val matched = list.firstOrNull { sbn ->
                val pkg = sbn?.packageName ?: return@firstOrNull false
                if (pkg == service.packageName) return@firstOrNull false
                if (pkgFilter.isNotEmpty() && pkg != pkgFilter) return@firstOrNull false
                if (kwFilter.isNotEmpty()) {
                    val extras = sbn.notification?.extras
                    val title = extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
                    val rawText = extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty()
                    val bigText = extras?.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString().orEmpty()
                    if (!"$title\n$rawText\n$bigText".contains(kwFilter, ignoreCase = true)) {
                        return@firstOrNull false
                    }
                }
                true
            } ?: return false to "未找到匹配的活跃通知"

            val notification = matched.notification
            val intent = if (btnFilter.isNotEmpty()) {
                val action = notification?.actions?.firstOrNull { act ->
                    act.title?.toString()?.contains(btnFilter, ignoreCase = true) == true
                } ?: return false to "通知中未找到按钮「$btnFilter」"
                action.actionIntent ?: return false to "按钮「$btnFilter」不可触发"
            } else {
                notification?.contentIntent ?: return false to "该通知没有点击跳转动作"
            }
            return try {
                intent.send()
                val label = if (btnFilter.isNotEmpty()) "按钮「$btnFilter」" else "通知正文"
                true to "已点击 ${matched.packageName} 的$label"
            } catch (error: Throwable) {
                false to "触发通知失败：${error.message.orEmpty()}"
            }
        }
    }
}

/**
 * Alternate manifest component with a fresh ComponentName. ColorOS can leave the primary
 * component in NMS's mServicesBound forever after an aborted bind ("is already bound"),
 * which makes every rebind a no-op even though the service was never created. A distinct
 * component name is not in that stale set and can bind normally.
 */
class FlowNotificationListenerAlt : FlowNotificationListener()

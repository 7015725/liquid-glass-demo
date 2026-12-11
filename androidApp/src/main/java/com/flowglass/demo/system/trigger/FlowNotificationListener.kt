package com.flowglass.demo.system.trigger

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.NotificationListenerService.RankingMap
import android.service.notification.StatusBarNotification
import java.util.concurrent.CopyOnWriteArrayList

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
class FlowNotificationListener : NotificationListenerService() {
    /** Recent notification keys and their display fingerprints; bounded to avoid process growth. */
    private val seen = LinkedHashMap<String, String>()

    override fun onListenerConnected() {
        super.onListenerConnected()
        instance = this
    }

    override fun onListenerDisconnected() {
        if (instance === this) instance = null
        super.onListenerDisconnected()
    }

    override fun onDestroy() {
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
    }
}

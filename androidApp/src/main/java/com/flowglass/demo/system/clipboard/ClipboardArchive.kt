package com.flowglass.demo.system.clipboard

import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import com.flowglass.demo.system.ProcessVisibility
import com.flowglass.demo.system.SystemHookSettings
import com.flowglass.demo.xposed.SystemHookFamily
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicReference

internal object ClipboardArchive {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val appContext = AtomicReference<Context?>(null)
    private val storeRef = AtomicReference<Pair<Context, ClipboardHistoryStore>?>(null)
    private val suppressed = AtomicReference<Pair<String, Long>?>(null)
    private val _changes = MutableStateFlow(0L)
    val changes: StateFlow<Long> = _changes
    @Volatile private var listenerRegistered = false

    fun notifyChanged() {
        _changes.value = _changes.value + 1L
    }

    private val listener = ClipboardManager.OnPrimaryClipChangedListener {
        val context = appContext.get() ?: return@OnPrimaryClipChangedListener
        if (!ClipboardSettings.isEnabled(context)) return@OnPrimaryClipChangedListener
        // The system hook archives clipboard changes in system_server, including while this app
        // is in the background, so there is nothing left to read here.
        if (SystemHookSettings.isAlive(context)) return@OnPrimaryClipChangedListener
        // Android 10+ denies clipboard reads to a background app. Trying anyway only produces a
        // red "E ClipboardService: Denying clipboard access" line for every copy.
        if (Build.VERSION.SDK_INT >= 29 && !ProcessVisibility.isForeground(context)) {
            return@OnPrimaryClipChangedListener
        }
        val manager = context.getSystemService(ClipboardManager::class.java)
            ?: return@OnPrimaryClipChangedListener
        val payload = ClipboardPayloadReader.fromClip(
            clip = runCatching { manager.primaryClip }.getOrNull(),
            packageName = "",
            userId = 0,
            source = ClipboardCaptureSource.FOREGROUND,
            atEpochMs = System.currentTimeMillis(),
        ) ?: return@OnPrimaryClipChangedListener
        recordAndDispatch(context, payload)
    }

    private fun recordAndDispatch(context: Context, payload: ClipboardPayload) {
        scope.launch {
            val recorded = runCatching { recordForTest(payload, store(context)) }.getOrDefault(false)
            if (recorded) {
                kotlinx.coroutines.withContext(Dispatchers.Main.immediate) {
                    ClipboardTriggerDispatch.deliver(context, payload)
                }
            }
        }
    }

    fun sync(context: Context) {
        val app = context.applicationContext
        appContext.set(app)
        if (ClipboardSettings.isEnabled(app)) install(app) else uninstall(app)
    }

    private fun install(context: Context) {
        val manager = context.getSystemService(ClipboardManager::class.java) ?: return
        if (!listenerRegistered) {
            manager.addPrimaryClipChangedListener(listener)
            listenerRegistered = true
        }
        // The auxiliary family is independent of the trigger rule set. This is what keeps
        // clipboard capture alive when TriggerService has zero eligible rules.
        SystemHookSettings.setAuxiliaryFamily(
            context,
            SystemHookFamily.CLIPBOARD,
            true,
        )
        val settings = ClipboardSettings(context)
        scope.launch {
            runCatching {
                val history = store(context)
                if (settings.mergeDuplicates) history.deduplicateExisting()
                settings.trimHistory(history)
                notifyChanged()
            }
        }
    }

    private fun uninstall(context: Context) {
        val manager = context.getSystemService(ClipboardManager::class.java)
        if (listenerRegistered) {
            runCatching { manager?.removePrimaryClipChangedListener(listener) }
            listenerRegistered = false
        }
        SystemHookSettings.setAuxiliaryFamily(
            context,
            SystemHookFamily.CLIPBOARD,
            false,
        )
    }

    fun recordFromSystem(
        context: Context,
        payload: ClipboardPayload,
        onDone: (Boolean) -> Unit = {},
    ) {
        val app = context.applicationContext
        appContext.set(app)
        if (!ClipboardSettings.isEnabled(app)) {
            onDone(false)
            return
        }
        scope.launch {
            val recorded = runCatching { recordForTest(payload, store(app)) }.getOrDefault(false)
            kotlinx.coroutines.withContext(Dispatchers.Main.immediate) {
                onDone(recorded)
            }
        }
    }

    internal suspend fun recordForTest(payload: ClipboardPayload, store: ClipboardHistoryStore): Boolean {
        val settings = appContext.get()?.let(::ClipboardSettings)
        if (settings?.isPackageIgnored(payload.packageName) == true) return false
        val now = System.currentTimeMillis()
        val suppress = suppressed.get()
        if (suppress != null && suppress.first == payload.content && now - suppress.second < 1_000L) {
            return false
        }
        val time = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault())
            .format(Date(payload.atEpochMs))
        val entry = ClipboardEntry(
            changedAt = payload.atEpochMs,
            changedAtText = time,
            packageName = payload.packageName,
            userId = payload.userId,
            mimeType = payload.mimeType,
            label = payload.label,
            content = payload.content,
            contentLength = payload.originalLength,
            source = payload.source,
            truncated = payload.truncated,
        )
        val id = store.record(
            entry = entry,
            mergeDuplicates = settings?.mergeDuplicates ?: false,
        ) ?: return false
        settings?.trimHistory(store)
        notifyChanged()
        return id > 0
    }

    fun suppressNext(text: String) {
        suppressed.set(text to System.currentTimeMillis())
        scope.launch {
            delay(1_200L)
            val current = suppressed.get()
            if (current?.first == text) suppressed.set(null)
        }
    }

    internal fun suppressNextForTest(text: String) = suppressNext(text)

    fun latestContent(context: Context): String? =
        runCatching { sharedStore(context).query(ClipboardQuery(limit = 1)).rows.firstOrNull()?.content }.getOrNull()

    /**
     * Returns the process-wide [ClipboardHistoryStore] bound to [context]'s application context.
     * Re-binds automatically if the application context changes (e.g., across Robolectric tests).
     */
    internal fun sharedStore(context: Context): ClipboardHistoryStore {
        val app = context.applicationContext ?: context
        storeRef.get()?.let { cached ->
            if (cached.first === app) return cached.second
        }
        return synchronized(this) {
            val current = storeRef.get()
            if (current != null && current.first === app) {
                current.second
            } else {
                val created = ClipboardHistoryStore(app)
                storeRef.set(app to created)
                runCatching { current?.second?.close() }
                created
            }
        }
    }

    private fun store(context: Context): ClipboardHistoryStore = sharedStore(context)
}

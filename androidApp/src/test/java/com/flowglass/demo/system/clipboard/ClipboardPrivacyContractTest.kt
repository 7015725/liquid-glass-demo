package com.flowglass.demo.system.clipboard

import android.app.Application
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Looper
import android.os.PersistableBundle
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import com.flowglass.demo.system.trigger.SystemHookReceiver
import com.flowglass.demo.xposed.ClipboardHookPayloadReader
import com.flowglass.demo.xposed.HookSpec
import com.flowglass.demo.xposed.ObserveCallback
import com.flowglass.demo.xposed.SystemHook
import com.flowglass.demo.xposed.SystemHookCandidates
import com.flowglass.demo.xposed.SystemHookDispatcher
import com.flowglass.demo.xposed.SystemHookFamily
import com.flowglass.demo.xposed.SystemHookProtocol
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowBroadcastPendingResult
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter
import java.time.Duration
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class ClipboardPrivacyContractTest {
    @Test @Config(sdk = [26, 35])
    fun foregroundRejectsMarkedClipBeforeReadingItemOrLabel() = assertRejectedUnread { clip ->
        ClipboardPayloadReader.fromClip(clip, "", 0, ClipboardCaptureSource.FOREGROUND, 1L)
    }

    @Test @Config(sdk = [26, 35])
    fun hookRejectsMarkedClipBeforeReadingItemOrLabel() = assertRejectedUnread { clip ->
        ClipboardHookPayloadReader.read(arrayOf(clip, "com.example.notebook", 0))
    }

    private fun assertRejectedUnread(read: (ClipData) -> Any?) {
        val accesses = mutableListOf<String>()
        val description = object : ClipDescription("示例插图", arrayOf(ClipDescription.MIMETYPE_TEXT_URILIST)) {
            override fun getLabel(): CharSequence {
                accesses += "label"
                return super.getLabel()
            }
        }.apply { extras = sensitivity(true) }
        val clip = object : ClipData(description, ClipData.Item(Uri.parse("content://example.test/drawing"))) {
            override fun getItemAt(index: Int): Item {
                accesses += "item"
                return super.getItemAt(index)
            }
        }
        accesses.clear() // Only the production read below is under test.
        val payload = read(clip)
        assertEquals("带标记项不应读取 item 或 label", emptyList<String>(), accesses)
        assertNull("带标记项不应产生可分发载荷", payload)
    }

    @Test
    fun bothSourcesArchiveOnlyUnmarkedClipsAndOnlyThePublicHookEventIsBroadcast() {
        val app = RuntimeEnvironment.getApplication()
        ClipboardArchive.sync(app)
        val manager = requireNotNull(app.getSystemService(ClipboardManager::class.java))
        val store = ClipboardHistoryStore(app)
        try {
            withSandboxClipboardCallback(app) { callback ->
                manager.setPrimaryClip(note("前台示例草稿", true))
                shadowOf(Looper.getMainLooper()).idle()
                manager.setPrimaryClip(note("前台公开插图", null))
                shadowOf(Looper.getMainLooper()).idle()
                callback.after(null, arrayOf(note("系统示例草稿", true), "com.example.notebook", 0), null)
                callback.after(null, arrayOf(note("系统公开插图", false), "com.example.notebook", 0), null)

                val publicNotes = mapOf("前台公开插图" to ClipboardCaptureSource.FOREGROUND,
                    "系统公开插图" to ClipboardCaptureSource.SYSTEM_HOOK)
                val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8)
                while (!store.query(ClipboardQuery()).rows.map { it.content }.containsAll(publicNotes.keys) &&
                    System.nanoTime() < deadline) {
                    shadowOf(Looper.getMainLooper()).idle()
                    Thread.sleep(10)
                }
                assertTrue("两个正对照都必须经过正式来源并写入数据库", store.query(ClipboardQuery()).rows
                    .map { it.content }.containsAll(publicNotes.keys))
                val sent = shadowOf(app).broadcastIntents.filter {
                    it.action == SystemHookProtocol.ACTION_EVENT &&
                        it.getStringExtra(SystemHookProtocol.EXTRA_EVENT) == SystemHookProtocol.EVENT_CLIPBOARD_CHANGED
                }
                assertEquals(listOf("系统公开插图"), sent.map { it.getStringExtra(SystemHookProtocol.EXTRA_CLIP_TEXT) })
                // Reopen the SQLite store and query exactly the list/search API used by the overlay.
                val reopened = ClipboardHistoryStore(app)
                try {
                    assertEquals(publicNotes.size, reopened.count())
                    assertEquals(publicNotes, reopened.query(ClipboardQuery()).rows.associate { it.content to it.source })
                    assertEquals(0, reopened.query(ClipboardQuery(search = "示例草稿")).total)
                } finally {
                    reopened.close()
                }
            }
        } finally {
            store.close()
            ClipboardSettings(app).enabled = false
            ClipboardArchive.sync(app)
        }
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class ClipboardTruncationContractTest {
    @OptIn(ExperimentalComposeUiApi::class)
    @Test
    fun historyShowsOriginalLengthsAndTruncationFromBothLegitimateSources() {
        val app = RuntimeEnvironment.getApplication()
        val cap = ClipboardHookPayloadReader.MAX_TEXT_CHARS
        val foreground = "前".repeat(cap)
        val system = "钩".repeat(cap)
        val complete = "便".repeat(cap)
        ClipboardArchive.sync(app)
        val manager = requireNotNull(app.getSystemService(ClipboardManager::class.java))
        val store = ClipboardHistoryStore(app)
        val looper = shadowOf(Looper.getMainLooper())
        try {
            withSandboxClipboardCallback(app) { callback ->
                manager.setPrimaryClip(note(foreground + "尾", null))
                looper.idle()
                callback.after(null, arrayOf(note(system + "尾端", null), "com.example.notebook", 0), null)
                callback.after(null, arrayOf(note(complete, null), "com.example.notebook", 0), null)
                val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8)
                while (store.count() < 3 && System.nanoTime() < deadline) {
                    looper.idle()
                    Thread.sleep(10)
                }
                val rows = store.query(ClipboardQuery()).rows.associateBy { it.content.first() }
                assertEquals(setOf('前', '钩', '便'), rows.keys)
                val foregroundRow = rows.getValue('前')
                val hookRow = rows.getValue('钩')
                val completeRow = rows.getValue('便')
                assertEquals(ClipboardCaptureSource.FOREGROUND, foregroundRow.source)
                assertEquals(ClipboardCaptureSource.SYSTEM_HOOK, hookRow.source)
                assertTrue("历史只能保存现有前缀", foregroundRow.content == foreground && hookRow.content == system)
                assertEquals(cap + 1, foregroundRow.contentLength)
                assertTrue(foregroundRow.truncated)
                assertEquals("系统历史应保留裁切前的长度", cap + 2, hookRow.contentLength)
                assertTrue("系统历史应保留已截断状态", hookRow.truncated)
                assertEquals(cap, completeRow.contentLength)
                assertEquals("恰好达到上限的完整记录不能标为截断", false, completeRow.truncated)

                val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
                val activity = controller.get()
                try {
                    activity.setContent {
                        ClipboardOverlayScreen(store, 0, false, onClose = {}, onCopy = {}, onInsert = {})
                    }
                    val decor = activity.window.decorView
                    val uiDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8)
                    var text: List<String>
                    do {
                        looper.idleFor(Duration.ofMillis(32))
                        decor.measure(View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
                            View.MeasureSpec.makeMeasureSpec(1600, View.MeasureSpec.EXACTLY))
                        decor.layout(0, 0, 1080, 1600)
                        text = overlayText(decor)
                        if ("$cap 字符" !in text) Thread.sleep(10)
                    } while ("$cap 字符" !in text && System.nanoTime() < uiDeadline)
                    assertTrue("完整记录应显示其实际长度", "$cap 字符" in text)
                    assertTrue("前台记录应显示原长", "${cap + 1} 字符" in text)
                    assertTrue("系统记录应显示原长", "${cap + 2} 字符" in text)
                    assertEquals("仅两条已截断记录应有徽标", 2, text.count { it == "已截断" })
                } finally {
                    controller.pause().stop().destroy()
                    looper.idle()
                }
            }
        } finally {
            store.close()
            ClipboardSettings(app).enabled = false
            ClipboardArchive.sync(app)
        }
    }

    @OptIn(ExperimentalComposeUiApi::class)
    private fun overlayText(view: View): List<String> {
        fun text(node: SemanticsNode): List<String> =
            node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } +
                node.children.flatMap(::text)
        return if (view is ViewRootForTest) {
            view.measureAndLayoutForTest()
            text(view.semanticsOwner.unmergedRootSemanticsNode)
        } else if (view is ViewGroup) {
            (0 until view.childCount).flatMap { overlayText(view.getChildAt(it)) }
        } else emptyList()
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class ClipboardLegacyReportContractTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val cap = ClipboardPayloadReader.MAX_CONTENT_CHARS
    private val prefix = "示".repeat(cap)
    private lateinit var store: ClipboardHistoryStore
    private val archiveStore get() = ReflectionHelpers.getStaticField<AtomicReference<Pair<Context, ClipboardHistoryStore>?>>(
        ClipboardArchive::class.java, "storeRef",
    )
    private val archiveContext get() = ReflectionHelpers.getStaticField<AtomicReference<Context?>>(
        ClipboardArchive::class.java, "appContext",
    )
    private var priorStore: Pair<Context, ClipboardHistoryStore>? = null
    private var priorContext: Context? = null

    @Before
    fun enableHistoryWithoutRegisteringAnOsListener() {
        ClipboardSettings(app).enabled = true
        store = ClipboardHistoryStore(app)
        // Robolectric can reuse the singleton but not the previous test's filesystem.
        // The shared store is keyed by application identity; bind this test's store to [app].
        priorStore = archiveStore.getAndSet(app to store)
        priorContext = archiveContext.getAndSet(null)
        store.clear()
    }

    @After
    fun closeHistory() {
        ClipboardSettings(app).enabled = false
        archiveStore.set(priorStore)
        archiveContext.set(priorContext)
        store.close()
    }

    @Test
    fun foregroundFirstMergesAnOlderLegacyReportAndPreservesKnownLength() {
        val at = System.currentTimeMillis() - 2_000L
        assertTrue(recordForeground(at + 100))
        reportHook(at) // Earlier event timestamp, later arrival.
        assertEquals("旧系统报文和前台观察不应各留一条", 1, store.count())
        val row = store.query(ClipboardQuery()).rows.single()
        assertEquals(cap + 2, row.contentLength)
        assertTrue(row.truncated)
        assertEquals("com.example.notebook", row.packageName)
        assertEquals(7, row.userId)

        reportHook(at + 1_300) // The original window is exclusive at its upper bound.
        assertEquals("到去重窗口边界应保留下一次复制", 2, store.count())
    }

    @Test
    fun legacyFirstUpgradesTheSingleRowWithoutDispatchingAgain() {
        val at = System.currentTimeMillis() - 2_000L
        reportHook(at)
        assertEquals("旧系统报文必须先真实入库", 1, store.count())
        val original = store.query(ClipboardQuery()).rows.single()
        assertFalse("同次上报不应再次进入触发派发路径", recordForeground(at + 100))
        reportHook(at + 200) // A retry still matches the upgraded row.
        val row = store.query(ClipboardQuery()).rows.single()
        assertEquals(original.id, row.id)
        assertEquals(cap + 2, row.contentLength)
        assertTrue(row.truncated)
        assertEquals("com.example.notebook", row.packageName)
        assertEquals(7, row.userId)
    }

    @Test
    fun missingMetadataIsNotAConfirmedCompleteReportFromTheSameSource() {
        val at = System.currentTimeMillis() - 2_000L
        reportHook(at)
        reportHook(at + 50) // Ordinary duplicate of the legacy packet.
        assertEquals(1, store.count())
        reportHook(at + 100, originalLength = cap)
        assertEquals("旧报文的未知状态不应被当作确认完整", 2, store.count())
        val latest = store.query(ClipboardQuery()).rows.first()
        assertEquals(cap, latest.contentLength)
        assertFalse(latest.truncated)
    }

    private fun recordForeground(at: Long): Boolean {
        val payload = requireNotNull(ClipboardPayloadReader.fromClip(
            note(prefix + "尾端", null), "", 0, ClipboardCaptureSource.FOREGROUND, at,
        ))
        return runBlocking { ClipboardArchive.recordForTest(payload, store) }
    }

    private fun reportHook(at: Long, originalLength: Int? = null) {
        val intent = Intent(SystemHookProtocol.ACTION_EVENT)
            .putExtra(SystemHookProtocol.EXTRA_EVENT, SystemHookProtocol.EVENT_CLIPBOARD_CHANGED)
            .putExtra(SystemHookProtocol.EXTRA_CLIP_TEXT, prefix)
            .putExtra(SystemHookProtocol.EXTRA_PACKAGE, "com.example.notebook")
            .putExtra(SystemHookProtocol.EXTRA_USER, 7)
            .putExtra(SystemHookProtocol.EXTRA_TIME, at)
        if (originalLength != null) {
            intent.putExtra(SystemHookProtocol.EXTRA_CLIP_ORIGINAL_LENGTH, originalLength)
            intent.putExtra(SystemHookProtocol.EXTRA_CLIP_TRUNCATED, false)
        }
        // Exercise the real receiver, with a sandbox PendingResult and no system broadcast/hook.
        val pending = ReflectionHelpers.callStaticMethod<BroadcastReceiver.PendingResult>(
            ShadowBroadcastPendingResult::class.java, "create",
            ClassParameter.from(Int::class.javaPrimitiveType, 0),
            ClassParameter.from(String::class.java, ""),
            ClassParameter.from(Bundle::class.java, Bundle()),
            ClassParameter.from(Boolean::class.javaPrimitiveType, true),
        )
        val receiver = SystemHookReceiver()
        ReflectionHelpers.callInstanceMethod<Unit>(receiver, "setPendingResult",
            ClassParameter.from(BroadcastReceiver.PendingResult::class.java, pending))
        receiver.onReceive(app, intent)
        val done = Shadow.extract<ShadowBroadcastPendingResult>(pending).future
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(8)
        val looper = shadowOf(Looper.getMainLooper())
        while (!done.isDone && System.nanoTime() < deadline) {
            looper.idle()
            Thread.sleep(10)
        }
        assertTrue("系统接收器必须完成本次归档回调", done.isDone)
    }
}

private fun note(text: String, marked: Boolean?) = ClipData.newPlainText("插图", text).apply {
    if (marked != null) description.extras = sensitivity(marked)
}

private fun sensitivity(value: Boolean) = PersistableBundle().apply {
    putBoolean("android.content.extra.IS_SENSITIVE", value)
}

// Supply the sandbox context/subscription normally set at framework bootstrap. No system hook
// is installed: only the product clipboard callback, sender and manifest receiver run here.
private fun withSandboxClipboardCallback(context: Context, test: (ObserveCallback) -> Unit) {
    val type = SystemHook::class.java
    val enabled = ReflectionHelpers.getStaticField<AtomicBoolean>(type, "enabled")
    val families = ReflectionHelpers.getStaticField<AtomicInteger>(type, "subscribedFamilies")
    val oldEnabled = enabled.getAndSet(true)
    val oldFamilies = families.getAndSet(SystemHookFamily.CLIPBOARD.mask)
    val oldContext = ReflectionHelpers.getStaticField<Context?>(type, "systemContext")
    ReflectionHelpers.setStaticField(type, "systemContext", context)
    try {
        val callback = ReflectionHelpers.callInstanceMethod<ObserveCallback>(SystemHook, "eventHook",
            ClassParameter.from(HookSpec::class.java, SystemHookCandidates.clipboard.single()))
        test(callback)
    } finally {
        ReflectionHelpers.callInstanceMethod<SystemHookDispatcher>(SystemHook, "getDispatcher").close()
        ReflectionHelpers.setStaticField(type, "systemContext", oldContext)
        families.set(oldFamilies)
        enabled.set(oldEnabled)
    }
}

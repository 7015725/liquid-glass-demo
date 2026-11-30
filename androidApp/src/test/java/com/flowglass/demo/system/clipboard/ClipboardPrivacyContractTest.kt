package com.flowglass.demo.system.clipboard

import android.app.Application
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.os.Looper
import android.os.PersistableBundle
import com.flowglass.demo.xposed.ClipboardHookPayloadReader
import com.flowglass.demo.xposed.HookSpec
import com.flowglass.demo.xposed.ObserveCallback
import com.flowglass.demo.xposed.SystemHook
import com.flowglass.demo.xposed.SystemHookCandidates
import com.flowglass.demo.xposed.SystemHookDispatcher
import com.flowglass.demo.xposed.SystemHookFamily
import com.flowglass.demo.xposed.SystemHookProtocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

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
}

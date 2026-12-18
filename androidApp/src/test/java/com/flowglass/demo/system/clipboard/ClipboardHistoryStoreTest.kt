package com.flowglass.demo.system.clipboard

import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ClipboardHistoryStoreTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()

    private fun store(name: String): ClipboardHistoryStore =
        ClipboardHistoryStore(context, "test-$name-${System.nanoTime()}.db")

    private fun entry(
        content: String = "hello",
        at: Long = 1_700_000_000_000,
        packageName: String = "com.android.chrome",
    ) = ClipboardEntry(
        changedAt = at,
        changedAtText = "2023-11-14 06:13:20",
        packageName = packageName,
        userId = 0,
        mimeType = "text/plain",
        label = "",
        content = content,
        contentLength = content.length,
        source = ClipboardCaptureSource.SYSTEM_HOOK,
        truncated = false,
    )

    @Test
    fun recordsAllRequiredColumnsAndReadsNewestFirst() {
        val store = store("columns")
        val first = store.record(entry())
        val second = store.record(entry(content = "world", at = 1_700_000_001_000))
        assertNotNull(first)
        assertNotNull(second)

        val page = store.query(ClipboardQuery(limit = 10))
        assertEquals(2, page.total)
        assertEquals(listOf("world", "hello"), page.rows.map { it.content })
        val row = page.rows.last()
        assertEquals(1_700_000_000_000, row.changedAt)
        assertEquals("2023-11-14 06:13:20", row.changedAtText)
        assertEquals("com.android.chrome", row.packageName)
        assertEquals(0, row.userId)
        assertEquals("text/plain", row.mimeType)
        assertEquals(5, row.contentLength)
        store.close()
    }

    @Test
    fun searchesContentAndPackageAndPaginates() {
        val store = store("search")
        store.record(entry(content = "alpha 50% done", packageName = "com.a"))
        store.record(entry(content = "beta event", packageName = "com.b", at = 1_700_000_001_000))
        store.record(entry(content = "alpha again", packageName = "com.c", at = 1_700_000_002_000))

        val byContent = store.query(ClipboardQuery(search = "alpha", limit = 10))
        assertEquals(2, byContent.total)
        assertEquals(2, byContent.rows.size)

        val byPackage = store.query(ClipboardQuery(search = "com.b", limit = 10))
        assertEquals(1, byPackage.total)
        assertEquals("beta event", byPackage.rows.single().content)

        val page = store.query(ClipboardQuery(search = "alpha", limit = 1, offset = 1))
        assertEquals(2, page.total)
        assertEquals(1, page.rows.size)
        store.close()
    }

    @Test
    fun deduplicatesTheSameHashInsideTheWindowButKeepsRepeatedCopiesAfterIt() {
        val store = store("dedupe")
        assertNotNull(store.record(entry(content = "same", at = 1_000)))
        assertNull(store.record(entry(content = "same", at = 1_500)))
        assertNotNull(store.record(entry(content = "same", at = 3_000)))
        assertEquals(2, store.query(ClipboardQuery(limit = 10)).total)
        store.close()
    }

    @Test
    fun aTruncatedPrefixDoesNotMergeIntoAnEarlierCompleteCopy() {
        val store = store("dedupe-prefix")
        try {
            val complete = entry(content = "示例", at = 1_000)
            val truncated = complete.copy(changedAt = 1_100, contentLength = 3, truncated = true)
            assertNotNull(store.record(complete))
            assertNotNull("前缀相同的截断记录不应合并为完整记录", store.record(truncated))
            assertNull(store.record(truncated.copy(changedAt = 1_200)))
            assertEquals(listOf(3 to true, 2 to false), store.query(ClipboardQuery()).rows
                .map { it.contentLength to it.truncated })
        } finally {
            store.close()
        }
    }

    @Test
    fun trimsByRetentionAndMaximumRows() {
        val store = store("trim")
        repeat(5) { index ->
            store.record(entry(content = "v$index", at = 10_000L + index))
        }
        store.trim(now = 20_000L, retentionDays = 1, maxEntries = 3)
        val page = store.query(ClipboardQuery(limit = 10))
        assertEquals(3, page.total)
        assertEquals(listOf("v4", "v3", "v2"), page.rows.map { it.content })
        store.close()
    }

    @Test
    fun mergesDuplicateContentAndBumpsTimestampWhenEnabled() {
        val store = store("merge-dups")
        try {
            val firstId = store.record(entry(content = "repeat", at = 1_000L, packageName = "com.a"), mergeDuplicates = true)
            assertNotNull(firstId)
            store.setPinned(firstId!!, true)
            store.record(entry(content = "other", at = 2_000L, packageName = "com.b"), mergeDuplicates = true)

            val mergedId = store.record(entry(content = "repeat", at = 5_000L, packageName = ""), mergeDuplicates = true)
            assertEquals("合并重复记录应复用原行 ID", firstId, mergedId)

            val page = store.query(ClipboardQuery(limit = 10))
            assertEquals(2, page.total)
            val top = page.rows.first()
            assertEquals("repeat", top.content)
            assertEquals(5_000L, top.changedAt)
            assertEquals("com.a", top.packageName)
            assertEquals(true, top.pinned)
        } finally {
            store.close()
        }
    }

    @Test
    fun deduplicateExistingCollapsesLegacyDuplicateRows() {
        val store = store("dedupe-existing")
        try {
            val first = store.record(entry(content = "dup", at = 1_000L, packageName = "com.source"))!!
            store.setPinned(first, true)
            store.record(entry(content = "dup", at = 5_000L, packageName = ""))
            store.record(entry(content = "dup", at = 9_000L, packageName = ""))
            assertEquals(3, store.count())

            val removed = store.deduplicateExisting()
            assertEquals(2, removed)
            assertEquals(1, store.count())
            val remaining = store.query(ClipboardQuery(limit = 10)).rows.single()
            assertEquals(9_000L, remaining.changedAt)
            assertEquals("com.source", remaining.packageName)
            assertEquals(true, remaining.pinned)
        } finally {
            store.close()
        }
    }

    @Test
    fun pinnedEntriesStayOnTopAndSurviveTrimAndClear() {
        val store = store("pin")
        try {
            val oldPinned = store.record(entry(content = "pinned-old", at = 1_000L))!!
            store.setPinned(oldPinned, true)
            store.record(entry(content = "normal-1", at = 10_000L))
            store.record(entry(content = "normal-2", at = 20_000L))
            store.record(entry(content = "normal-3", at = 30_000L))

            val before = store.query(ClipboardQuery(limit = 10))
            assertEquals(1, before.pinnedCount)
            assertEquals("pinned-old", before.rows.first().content)

            // Both retention cutoff (2 days later) and maxEntries (2) must spare the pinned row.
            store.trim(now = 3L * 86_400_000L, retentionDays = 1, maxEntries = 2)
            val afterTrim = store.query(ClipboardQuery(limit = 10))
            assertEquals(listOf("pinned-old"), afterTrim.rows.map { it.content })

            store.record(entry(content = "fresh", at = 3L * 86_400_000L))
            store.clear(includePinned = false)
            assertEquals(listOf("pinned-old"), store.query(ClipboardQuery(limit = 10)).rows.map { it.content })

            store.clear(includePinned = true)
            assertEquals(0, store.count())
        } finally {
            store.close()
        }
    }

    @Test
    fun filtersByPinnedAndLinks() {
        val store = store("filters")
        try {
            val linkId = store.record(entry(content = "visit https://example.com/docs", at = 1_000L))!!
            store.record(entry(content = "plain text note", at = 2_000L))
            val pinnedPlain = store.record(entry(content = "my email", at = 3_000L))!!
            store.setPinned(pinnedPlain, true)

            val pinnedPage = store.query(ClipboardQuery(filter = ClipboardFilter.PINNED))
            assertEquals(listOf("my email"), pinnedPage.rows.map { it.content })

            val linkPage = store.query(ClipboardQuery(filter = ClipboardFilter.LINKS))
            assertEquals(listOf(linkId), linkPage.rows.map { it.id })

            val combined = store.query(ClipboardQuery(search = "docs", filter = ClipboardFilter.LINKS))
            assertEquals(1, combined.total)
        } finally {
            store.close()
        }
    }

    @Test
    fun searchEscapesSqlLikeWildcards() {
        val store = store("like-escape")
        try {
            store.record(entry(content = "100% complete", at = 1_000L))
            store.record(entry(content = "1000 complete", at = 2_000L))
            store.record(entry(content = "foo_bar", at = 3_000L))
            store.record(entry(content = "fooxbar", at = 4_000L))

            val percent = store.query(ClipboardQuery(search = "100%"))
            assertEquals(listOf("100% complete"), percent.rows.map { it.content })

            val underscore = store.query(ClipboardQuery(search = "foo_bar"))
            assertEquals(listOf("foo_bar"), underscore.rows.map { it.content })
        } finally {
            store.close()
        }
    }

    @Test
    fun settingsDefaultsPersistAndClamp() {
        context.getSharedPreferences(ClipboardSettings.PREFS, Context.MODE_PRIVATE).edit().clear().commit()
        val settings = ClipboardSettings(context)
        org.junit.Assert.assertTrue(settings.enabled)
        org.junit.Assert.assertTrue(settings.mergeDuplicates)
        assertEquals(emptySet<String>(), settings.ignoredPackages)
        assertEquals(7, settings.retentionDays)
        assertEquals(5_000, settings.maxEntries)

        settings.enabled = false
        settings.ignoredPackages = setOf("com.keepass.app", " ", "com.bank.app")
        kotlinx.coroutines.runBlocking { settings.changeRetention(200, shownDays = settings.retentionDays) }
        settings.maxEntries = 10
        assertEquals(false, settings.enabled)
        assertEquals(setOf("com.keepass.app", "com.bank.app"), settings.ignoredPackages)
        org.junit.Assert.assertTrue(settings.isPackageIgnored("com.keepass.app"))
        assertEquals(false, settings.isPackageIgnored(""))
        assertEquals(90, settings.retentionDays)
        assertEquals(100, settings.maxEntries)
    }

    @Test
    fun payloadReaderReadsTextIgnoresEmptyAndTruncates() {
        val payload = ClipboardPayloadReader.fromClip(
            clip = android.content.ClipData.newPlainText("标签", "第一行\n第二行"),
            packageName = "com.android.chrome",
            userId = 10,
            source = ClipboardCaptureSource.SYSTEM_HOOK,
            atEpochMs = 1_700_000_000_000,
        )
        assertNotNull(payload)
        assertEquals("第一行\n第二行", payload!!.content)
        assertEquals("com.android.chrome", payload.packageName)
        assertEquals(10, payload.userId)
        assertEquals("text/plain", payload.mimeType)
        assertEquals(ClipboardCaptureSource.SYSTEM_HOOK, payload.source)

        assertNull(
            ClipboardPayloadReader.fromClip(
                clip = android.content.ClipData.newPlainText("空", ""),
                packageName = "com.a", userId = 0,
                source = ClipboardCaptureSource.FOREGROUND, atEpochMs = 1L,
            ),
        )

        val longPayload = ClipboardPayloadReader.fromClip(
            clip = android.content.ClipData.newPlainText("长文本", "x".repeat(40_000)),
            packageName = "", userId = 0,
            source = ClipboardCaptureSource.FOREGROUND, atEpochMs = 1L,
        )
        assertNotNull(longPayload)
        assertEquals(ClipboardPayloadReader.MAX_CONTENT_CHARS, longPayload!!.content.length)
        org.junit.Assert.assertTrue(longPayload.truncated)
        assertEquals(40_000, longPayload.originalLength)
    }

    @Test
    fun archiveRecordsSuppressesOwnCopyAndSkipsIgnoredPackages() {
        val s1 = store("archive")
        try {
            val payload = ClipboardPayload(
                content = "全局内容", originalLength = 4,
                packageName = "com.android.chrome", userId = 10,
                mimeType = "text/plain", label = "标签",
                source = ClipboardCaptureSource.SYSTEM_HOOK,
                atEpochMs = System.currentTimeMillis(), truncated = false,
            )
            org.junit.Assert.assertTrue(kotlinx.coroutines.runBlocking { ClipboardArchive.recordForTest(payload, s1) })
            val row = s1.query(ClipboardQuery(limit = 1)).rows.single()
            assertEquals("全局内容", row.content)
            assertEquals("com.android.chrome", row.packageName)
            assertEquals(10, row.userId)
        } finally {
            s1.close()
        }

        val s2 = store("suppress")
        try {
            val own = ClipboardPayload(
                content = "来自浮窗的复制", originalLength = 7,
                packageName = "com.flowglass.demo", userId = 0,
                mimeType = "text/plain", label = "",
                source = ClipboardCaptureSource.FOREGROUND,
                atEpochMs = System.currentTimeMillis(), truncated = false,
            )
            ClipboardArchive.suppressNextForTest("来自浮窗的复制")
            org.junit.Assert.assertFalse(kotlinx.coroutines.runBlocking { ClipboardArchive.recordForTest(own, s2) })
            org.junit.Assert.assertTrue(s2.query(ClipboardQuery(limit = 10)).rows.isEmpty())
        } finally {
            s2.close()
        }

        val settings = ClipboardSettings(context)
        settings.ignoredPackages = setOf("com.vault.password")
        ClipboardArchive.sync(context)
        val s3 = store("ignored")
        try {
            val secret = ClipboardPayload(
                content = "secret-token", originalLength = 12,
                packageName = "com.vault.password", userId = 0,
                mimeType = "text/plain", label = "",
                source = ClipboardCaptureSource.SYSTEM_HOOK,
                atEpochMs = System.currentTimeMillis(), truncated = false,
            )
            org.junit.Assert.assertFalse(kotlinx.coroutines.runBlocking { ClipboardArchive.recordForTest(secret, s3) })
            assertEquals(0, s3.count())
        } finally {
            s3.close()
            settings.ignoredPackages = emptySet()
            settings.enabled = false
            ClipboardArchive.sync(context)
        }
    }
}

package com.flowglass.demo.system.log

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.TimeZone
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

class AsyncFileLogSinkTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val utc = TimeZone.getTimeZone("UTC")
    private val day1 = 1_700_000_000_000L // 2023-11-14T22:13:20Z
    private val day2 = day1 + 86_400_000L // 2023-11-15
    private val day6 = day1 + 5L * 86_400_000L // 2023-11-19

    @Test
    fun dailyRolloverCreatesNewFileAndDeletesExpiredFiles() {
        val dir = temp.newFolder("app")
        val clock = AtomicLong(day1)
        val sink = AsyncFileLogSink(
            dir = dir,
            channel = DiagnosticChannel.APP,
            retentionDaysProvider = { 3 },
            maxFileBytes = 1024 * 1024,
            maxDirBytes = 4 * 1024 * 1024,
            clock = { clock.get() },
            zone = utc,
            appVersion = "0.8.0-test",
            fallbackLog = { _, _ -> },
        )
        try {
            sink.print(DiagnosticRecord(day1, DiagnosticLevel.INFO, "App", "day-one"))
            assertTrue(sink.flush(3_000))
            val firstFile = File(dir, "2023-11-14.log")
            assertTrue(firstFile.isFile)
            assertTrue(firstFile.readText().contains("===== session "))
            assertTrue(firstFile.readText().contains("day-one"))

            clock.set(day2)
            sink.print(DiagnosticRecord(day2, DiagnosticLevel.INFO, "App", "day-two"))
            assertTrue(sink.flush(3_000))
            assertTrue(firstFile.isFile)
            assertTrue(File(dir, "2023-11-15.log").isFile)

            firstFile.setLastModified(day1)
            clock.set(day6)
            sink.print(DiagnosticRecord(day6, DiagnosticLevel.INFO, "App", "day-six"))
            assertTrue(sink.flush(3_000))
            assertFalse("过期文件必须被清理", firstFile.exists())
            assertTrue(File(dir, "2023-11-19.log").isFile)
        } finally {
            sink.close()
        }
    }

    @Test
    fun sizeRotationRenamesToBakAndRespectsDirectoryByteBudget() {
        val dir = temp.newFolder("http")
        val sink = AsyncFileLogSink(
            dir = dir,
            channel = DiagnosticChannel.HTTP,
            retentionDaysProvider = { 7 },
            maxFileBytes = 512,
            maxDirBytes = 1_500,
            clock = { day1 },
            zone = utc,
            appVersion = "0.8.0-test",
            fallbackLog = { _, _ -> },
        )
        try {
            repeat(20) { i ->
                sink.print(DiagnosticRecord(day1 + i, DiagnosticLevel.INFO, "HTTP", "line-$i-" + "x".repeat(60)))
            }
            assertTrue(sink.flush(3_000))
            val active = File(dir, "2023-11-14.log")
            val bak = File(dir, "2023-11-14.log.bak")
            assertTrue(active.isFile)
            assertTrue("超过单文件上限后应轮转出 .bak", bak.isFile)
            val totalBytes = dir.listFiles()?.sumOf { it.length() } ?: 0L
            assertTrue("目录总大小应受控: actual=$totalBytes", totalBytes <= 1_500L + 512L)
        } finally {
            sink.close()
        }
    }

    @Test
    fun boundedQueueDropsOldestAndCountsDroppedRecords() {
        val dir = temp.newFolder("queue")
        val blockFirst = CountDownLatch(1)
        val release = CountDownLatch(1)
        val sink = AsyncFileLogSink(
            dir = dir,
            channel = DiagnosticChannel.APP,
            retentionDaysProvider = { 7 },
            queueCapacity = 4,
            clock = { day1 },
            zone = utc,
            appVersion = "0.8.0-test",
            fallbackLog = { _, _ -> },
            beforeWriteHook = { record ->
                if (record.message == "hold-0") {
                    blockFirst.countDown()
                    release.await(5, TimeUnit.SECONDS)
                }
            },
        )
        try {
            sink.print(DiagnosticRecord(day1, DiagnosticLevel.INFO, "App", "hold-0"))
            assertTrue(blockFirst.await(3, TimeUnit.SECONDS))
            repeat(12) { i ->
                sink.print(DiagnosticRecord(day1 + i + 1, DiagnosticLevel.INFO, "App", "msg-$i"))
            }
            assertTrue("满队列必须递增丢弃计数", sink.droppedCount() >= 8L)
            release.countDown()
            assertTrue(sink.flush(3_000))
            val content = File(dir, "2023-11-14.log").readText()
            assertTrue("丢最旧后最新日志应保留", content.contains("msg-11"))
            assertFalse("最早被挤出的日志不应落盘", content.contains("msg-0\n"))
        } finally {
            release.countDown()
            sink.close()
        }
    }

    @Test
    fun workerSurvivesWriteExceptionAndContinuesLogging() {
        val dir = temp.newFolder("fault")
        val calls = AtomicInteger(0)
        val fallbackCount = AtomicInteger(0)
        val sink = AsyncFileLogSink(
            dir = dir,
            channel = DiagnosticChannel.APP,
            retentionDaysProvider = { 7 },
            clock = { day1 },
            zone = utc,
            appVersion = "0.8.0-test",
            fallbackLog = { _, _ -> fallbackCount.incrementAndGet() },
            beforeWriteHook = {
                if (calls.incrementAndGet() == 1) throw IllegalStateException("simulated I/O fault")
            },
        )
        try {
            sink.print(DiagnosticRecord(day1, DiagnosticLevel.ERROR, "App", "first-fails"))
            sink.print(DiagnosticRecord(day1 + 1, DiagnosticLevel.INFO, "App", "second-succeeds"))
            assertTrue(sink.flush(3_000))
            assertTrue(fallbackCount.get() >= 1)
            val content = File(dir, "2023-11-14.log").readText()
            assertTrue("异常后 worker 必须继续存活并写入后续日志", content.contains("second-succeeds"))
        } finally {
            sink.close()
        }
    }

    @Test
    fun clearRewritesFileWithHeaderAndDropsStaleBakFiles() {
        val dir = temp.newFolder("clear")
        val sink = AsyncFileLogSink(
            dir = dir,
            channel = DiagnosticChannel.SCRIPT,
            retentionDaysProvider = { 7 },
            clock = { day1 },
            zone = utc,
            appVersion = "0.8.0-test",
            fallbackLog = { _, _ -> },
        )
        try {
            File(dir, "2023-11-14.log.bak").writeText("old backup\n")
            sink.print(DiagnosticRecord(day1, DiagnosticLevel.INFO, "Script", "before-clear"))
            assertTrue(sink.flush(3_000))

            sink.clear()
            val active = File(dir, "2023-11-14.log")
            assertTrue("清空后文件必须仍存在", active.isFile)
            assertFalse("旧 .bak 应一并清除", File(dir, "2023-11-14.log.bak").exists())
            val text = active.readText()
            assertTrue("清空后应写入新段首", text.contains("===== cleared "))
            assertFalse("清空前的行不得残留", text.contains("before-clear"))

            sink.print(DiagnosticRecord(day1 + 10, DiagnosticLevel.INFO, "Script", "after-clear"))
            assertTrue(sink.flush(3_000))
            assertTrue(active.readText().contains("after-clear"))
        } finally {
            sink.close()
        }
    }

    @Test
    fun versionUpgradeOnSameDayAppendsNewSessionHeader() {
        val dir = temp.newFolder("upgrade")
        val sink1 = AsyncFileLogSink(
            dir = dir,
            channel = DiagnosticChannel.APP,
            retentionDaysProvider = { 7 },
            clock = { day1 },
            zone = utc,
            appVersion = "0.8.0-alpha240",
            fallbackLog = { _, _ -> },
        )
        try {
            sink1.print(DiagnosticRecord(day1, DiagnosticLevel.INFO, "App", "from-240"))
            assertTrue(sink1.flush(3_000))
        } finally {
            sink1.close()
        }

        // Same version reopen must not spam a duplicate header.
        val sink1Again = AsyncFileLogSink(
            dir = dir,
            channel = DiagnosticChannel.APP,
            retentionDaysProvider = { 7 },
            clock = { day1 + 1_000 },
            zone = utc,
            appVersion = "0.8.0-alpha240",
            fallbackLog = { _, _ -> },
        )
        try {
            sink1Again.print(DiagnosticRecord(day1 + 1_000, DiagnosticLevel.INFO, "App", "from-240-again"))
            assertTrue(sink1Again.flush(3_000))
        } finally {
            sink1Again.close()
        }

        // Upgraded version on the same calendar day must append a new session header.
        val sink2 = AsyncFileLogSink(
            dir = dir,
            channel = DiagnosticChannel.APP,
            retentionDaysProvider = { 7 },
            clock = { day1 + 2_000 },
            zone = utc,
            appVersion = "0.8.0-alpha242",
            fallbackLog = { _, _ -> },
        )
        try {
            sink2.print(DiagnosticRecord(day1 + 2_000, DiagnosticLevel.INFO, "App", "from-242"))
            assertTrue(sink2.flush(3_000))
        } finally {
            sink2.close()
        }

        val lines = File(dir, "2023-11-14.log").readLines()
        val headers = lines.filter { it.startsWith("===== session ") }
        assertEquals(2, headers.size)
        assertTrue(headers[0].contains("version=0.8.0-alpha240"))
        assertTrue(headers[1].contains("version=0.8.0-alpha242"))
    }
}

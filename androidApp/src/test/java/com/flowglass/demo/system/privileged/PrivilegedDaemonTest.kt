package com.flowglass.demo.system.privileged

import com.flowglass.demo.system.RootInfo
import com.flowglass.demo.system.exec.ScreenInputActions
import com.flowglass.demo.system.exec.StepStatus
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import java.io.RandomAccessFile
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout

/** Pure-JVM unit tests for Phase 1 privileged daemon protocol, lifecycle, and fast-path routing. */
class PrivilegedDaemonTest {

    private val grantedRoot = RootInfo(
        suFound = true,
        granted = true,
        uidLine = "uid=0(root)",
        manager = "Magisk",
        suPath = "/system/bin/su",
    )

    @After
    fun tearDown() {
        PrivilegedDaemons.overrideForTests(null)
    }

    @Test
    fun protocolRoundTripsAllPayloadsAndSkipsSuNoiseBanner() {
        val info = DaemonInfo(
            pid = 4242,
            uid = 0,
            sdkInt = 35,
            protocolVersion = PrivilegedProtocol.PROTOCOL_VERSION.toInt(),
            capabilities = PrivilegedCapability.INPUT or PrivilegedCapability.CAPTURE or
                PrivilegedCapability.FRAME_STREAM or PrivilegedCapability.REGION_CAPTURE,
        )
        val raw = ByteArrayOutputStream()
        raw.write("MagiskSU banner warning\nstarting daemon...\n".toByteArray())
        PrivilegedProtocol.writeFrame(
            raw,
            PrivilegedProtocol.Frame(
                op = PrivilegedProtocol.Op.READY,
                reqId = 0,
                status = PrivilegedProtocol.Status.OK,
                payload = PrivilegedProtocol.encodeDaemonInfo(info),
            ),
        )

        val handshake = PrivilegedProtocol.readHandshakeFrame(ByteArrayInputStream(raw.toByteArray()))
        assertEquals(PrivilegedProtocol.Op.READY, handshake.op)
        assertEquals(info, PrivilegedProtocol.decodeDaemonInfo(handshake.payload))

        val captureReq = PrivilegedProtocol.decodeCaptureRequest(
            PrivilegedProtocol.encodeCaptureRequest(
                PrivilegedProtocol.CaptureRequest(
                    format = CaptureFormat.RAW_GRAY,
                    region = CaptureRegion(10, 20, 110, 220),
                    scaleDiv = 4,
                    maxAgeMs = 120L,
                ),
            ),
        )
        assertEquals(CaptureFormat.RAW_GRAY, captureReq.format)
        assertEquals(CaptureRegion(10, 20, 110, 220), captureReq.region)
        assertEquals(4, captureReq.scaleDiv)
        assertEquals(120L, captureReq.maxAgeMs)
        assertEquals(
            CaptureFormat.RAW_RGBA,
            PrivilegedProtocol.decodeCaptureRequest(
                PrivilegedProtocol.encodeCaptureRequest(CaptureFormat.RAW_RGBA, CaptureRegion(10, 20, 110, 220)),
            ).format,
        )

        val streamInfo = FrameStreamInfo(2, PrivilegedFrameStream.SLOT_META_BYTES, 256 * 1024)
        assertEquals(streamInfo, PrivilegedProtocol.decodeFrameStreamInfo(PrivilegedProtocol.encodeFrameStreamInfo(streamInfo)))
        val acquire = PrivilegedProtocol.decodeStreamAcquireRequest(
            PrivilegedProtocol.encodeStreamAcquireRequest("/data/cache/frame_ring.bin", 24 * 1024 * 1024),
        )
        assertEquals("/data/cache/frame_ring.bin", acquire.filePath)
        assertEquals(24 * 1024 * 1024, acquire.slotDataCapacity)
        val notification = CaptureNotification(
            seq = 77L,
            slotIndex = 1,
            width = 64,
            height = 32,
            format = CaptureFormat.RAW_GRAY,
            byteLen = 2048,
            metaCrc = 0x1234ABCD,
        )
        assertEquals(
            notification,
            PrivilegedProtocol.decodeCaptureNotification(PrivilegedProtocol.encodeCaptureNotification(notification)),
        )

        val frame = CapturedFrame(2, 2, CaptureFormat.RAW_RGBA, byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16))
        assertEquals(frame, PrivilegedProtocol.decodeCapturedFrame(PrivilegedProtocol.encodeCapturedFrame(frame)))

        val tap = PrivilegedProtocol.decodeTapRequest(PrivilegedProtocol.encodeTapRequest(123.5f, 456.25f, 80L))
        assertEquals(123.5f, tap.x, 0.001f)
        assertEquals(456.25f, tap.y, 0.001f)
        assertEquals(80L, tap.durationMs)

        val swipe = PrivilegedProtocol.decodeSwipeRequest(
            PrivilegedProtocol.encodeSwipeRequest(1f, 2f, 300f, 400f, 250L),
        )
        assertEquals(300f, swipe.endX, 0.001f)
        assertEquals(250L, swipe.durationMs)

        val key = PrivilegedProtocol.decodeInjectKeyRequest(
            PrivilegedProtocol.encodeInjectKeyRequest(KeyInjectMode.COMBO, 113, 50),
        )
        assertEquals(KeyInjectMode.COMBO, key.mode)
        assertEquals(113, key.keyCode)
        assertEquals(50, key.secondKeyCode)

        assertNull(PrivilegedProtocol.decodeOptionalText(PrivilegedProtocol.encodeOptionalText(null)))
        assertEquals("你好流光", PrivilegedProtocol.decodeOptionalText(PrivilegedProtocol.encodeOptionalText("你好流光")))

        val top = TopActivityInfo("com.example.app", "com.example.app.MainActivity", 10)
        assertEquals(top, PrivilegedProtocol.decodeTopActivity(PrivilegedProtocol.encodeTopActivity(top)))
        assertNull(PrivilegedProtocol.decodeTopActivity(PrivilegedProtocol.encodeTopActivity(null)))
    }

    @Test(expected = IOException::class)
    fun protocolRejectsCorruptMagic() {
        val bad = ByteArray(PrivilegedProtocol.HEADER_BYTES) { 0x55 }
        PrivilegedProtocol.readFrame(ByteArrayInputStream(bad))
    }

    @Test
    fun clientCommunicatesEndToEndWithDaemonLoopAndKeepsAliveOnUnsupported() = runBlocking {
        val ops = FakeOps()
        val spawns = AtomicInteger(0)
        val client = AppProcessPrivilegedClient(
            apkPathProvider = { "/data/app/base.apk" },
            launcher = { _, _ ->
                spawns.incrementAndGet()
                spawnInMemoryDaemon(ops, noisePrefix = "su-init-line\n")
            },
        )
        try {
            val ping = client.ping(grantedRoot)
            assertTrue(ping is PrivilegedResult.Ok)
            assertEquals(999, (ping as PrivilegedResult.Ok).value.pid)
            assertEquals(1, spawns.get())

            assertTrue(client.tap(grantedRoot, 100f, 200f, 60L) is PrivilegedResult.Ok)
            assertTrue(client.swipe(grantedRoot, 10f, 20f, 30f, 40f, 200L) is PrivilegedResult.Ok)
            assertTrue(client.injectKey(grantedRoot, KeyInjectMode.SINGLE, 279) is PrivilegedResult.Ok)
            assertTrue(client.setClipboard(grantedRoot, "测试剪贴板") is PrivilegedResult.Ok)
            assertEquals("测试剪贴板", (client.getClipboard(grantedRoot) as PrivilegedResult.Ok).value)

            val top = client.getTopActivity(grantedRoot) as PrivilegedResult.Ok
            assertEquals("com.demo.target", top.value?.packageName)
            assertEquals(0, top.value?.userId)

            val cap = client.captureScreen(grantedRoot, CaptureFormat.RAW_RGBA, CaptureRegion(0, 0, 1, 1))
            assertTrue(cap is PrivilegedResult.Ok)
            assertArrayEquals(ops.frame.bytes, (cap as PrivilegedResult.Ok).value.bytes)

            // An UNSUPPORTED response must NOT tear down or respawn the daemon.
            ops.captureUnsupported = true
            val unsupported = client.captureScreen(grantedRoot, CaptureFormat.PNG)
            assertTrue(unsupported is PrivilegedResult.Unsupported)
            assertTrue(client.ping(grantedRoot) is PrivilegedResult.Ok)
            assertEquals(1, spawns.get())
        } finally {
            client.close()
        }
    }

    @Test
    fun circuitBreakerEntersCooldownAfterConsecutiveStartFailuresAndForceRetryClearsIt() = runBlocking {
        var nowMs = 10_000L
        val spawns = AtomicInteger(0)
        var shouldFail = true
        val ops = FakeOps()
        val client = AppProcessPrivilegedClient(
            apkPathProvider = { "/data/app/base.apk" },
            launcher = { _, _ ->
                spawns.incrementAndGet()
                if (shouldFail) throw IOException("su spawn blocked")
                spawnInMemoryDaemon(ops)
            },
            clockMs = { nowMs },
            cooldownMs = 60_000L,
            maxConsecutiveStartFailures = 2,
        )
        try {
            assertTrue(client.tap(grantedRoot, 1f, 2f) is PrivilegedResult.Failed)
            assertTrue(client.tap(grantedRoot, 1f, 2f) is PrivilegedResult.Failed)
            assertEquals(2, spawns.get())

            // Inside cooldown window: must fail fast without attempting another spawn.
            nowMs += 5_000L
            val cooled = client.tap(grantedRoot, 1f, 2f)
            assertTrue(cooled is PrivilegedResult.Failed)
            assertEquals(2, spawns.get())

            // Explicit forceRetry ping bypasses cooldown and recovers once launcher works.
            shouldFail = false
            val recovered = client.ping(grantedRoot, forceRetry = true)
            assertTrue(recovered is PrivilegedResult.Ok)
            assertEquals(3, spawns.get())
        } finally {
            client.close()
        }
    }

    @Test
    fun timeoutDestroysStalledDaemonAndNextCallRestartsCleanly() = runBlocking {
        val ops = FakeOps()
        val spawns = AtomicInteger(0)
        val blocker = CountDownLatch(1)
        val client = AppProcessPrivilegedClient(
            apkPathProvider = { "/data/app/base.apk" },
            launcher = { _, _ ->
                val count = spawns.incrementAndGet()
                if (count == 1) {
                    ops.tapBlocker = blocker
                } else {
                    ops.tapBlocker = null
                }
                spawnInMemoryDaemon(ops)
            },
        )
        try {
            val timedOut = client.tap(grantedRoot, 10f, 10f, timeoutMs = 150L)
            assertTrue(timedOut is PrivilegedResult.Failed)
            blocker.countDown()

            val next = client.tap(grantedRoot, 20f, 30f, timeoutMs = 2_000L)
            assertTrue(next is PrivilegedResult.Ok)
            assertEquals(2, spawns.get())
        } finally {
            blocker.countDown()
            client.close()
        }
    }

    @Test
    fun findColorInRgbaAppliesRegionOffsetAndInvokesTapper() = runBlocking {
        // 4x3 RGBA image; pixel (2, 1) is #112233.
        val width = 4
        val height = 3
        val rgba = ByteArray(width * height * 4)
        val idx = (1 * width + 2) * 4
        rgba[idx] = 0x11
        rgba[idx + 1] = 0x22
        rgba[idx + 2] = 0x33
        rgba[idx + 3] = 0xFF.toByte()

        var tappedX = -1
        var tappedY = -1
        val outcome = ScreenInputActions.findColorInRgba(
            width = width,
            height = height,
            rgba = rgba,
            offsetX = 100,
            offsetY = 200,
            raw = """{"color":"#112233","tolerance":4,"tapOnFound":"on"}""",
        ) { x, y ->
            tappedX = x
            tappedY = y
            true
        }

        assertEquals(StepStatus.SUCCESS, outcome.status)
        assertEquals(true, outcome.outputs["color.found"])
        assertEquals(102L, outcome.outputs["color.x"])
        assertEquals(201L, outcome.outputs["color.y"])
        assertEquals(102, tappedX)
        assertEquals(201, tappedY)
    }

    @Test
    fun screenInputActionsUsePrivilegedFastPathBeforeRootShell() = runBlocking {
        val calls = mutableListOf<String>()
        PrivilegedDaemons.overrideForTests {
            object : PrivilegedBackend {
                override suspend fun ping(forceRetry: Boolean, timeoutMs: Long) =
                    PrivilegedResult.Ok(DaemonInfo(1, 0, 35, 1, PrivilegedCapability.INPUT))
                override suspend fun captureScreen(format: CaptureFormat, region: CaptureRegion?, timeoutMs: Long) =
                    PrivilegedResult.Unsupported("unused")
                override suspend fun tap(x: Float, y: Float, durationMs: Long, timeoutMs: Long): PrivilegedResult<Unit> {
                    calls += "tap:${x.toInt()},${y.toInt()},$durationMs"
                    return PrivilegedResult.Ok(Unit)
                }
                override suspend fun swipe(startX: Float, startY: Float, endX: Float, endY: Float, durationMs: Long, timeoutMs: Long): PrivilegedResult<Unit> {
                    calls += "swipe:${startX.toInt()},${startY.toInt()}->${endX.toInt()},${endY.toInt()}"
                    return PrivilegedResult.Ok(Unit)
                }
                override suspend fun injectKey(mode: KeyInjectMode, keyCode: Int, secondKeyCode: Int, timeoutMs: Long): PrivilegedResult<Unit> {
                    calls += "key:$mode:$keyCode:$secondKeyCode"
                    return PrivilegedResult.Ok(Unit)
                }
                override suspend fun getClipboard(timeoutMs: Long) = PrivilegedResult.Ok(null)
                override suspend fun setClipboard(text: String, timeoutMs: Long) = PrivilegedResult.Ok(Unit)
                override suspend fun getTopActivity(timeoutMs: Long) = PrivilegedResult.Ok(null)
                override suspend fun close() = Unit
            }
        }

        val tapRes = ScreenInputActions.tapRoot("""{"x":"320","y":"640","duration":"70 毫秒"}""", grantedRoot)
        assertEquals(StepStatus.SUCCESS, tapRes.status)
        val swipeRes = ScreenInputActions.swipeRoot("""{"startX":"10","startY":"20","endX":"300","endY":"400","duration":"250 毫秒"}""", grantedRoot)
        assertEquals(StepStatus.SUCCESS, swipeRes.status)
        val keyRes = ScreenInputActions.injectKeyRoot("""{"mode":"combo","keyCode":113,"secondKeyCode":50}""", grantedRoot)
        assertEquals(StepStatus.SUCCESS, keyRes.status)

        assertEquals(
            listOf("tap:320,640,70", "swipe:10,20->300,400", "key:COMBO:113:50"),
            calls,
        )
        assertFalse(PrivilegedCapability.describe(PrivilegedCapability.INPUT or PrivilegedCapability.CAPTURE).isBlank())
    }

    @Test
    fun captureMathClampsRegionsScaleAndConvertsGrayscale() {
        val full = PrivilegedCaptureMath.clampRegion(CaptureRegion(-5, -3, 100, 1000), 20, 10)
        assertEquals(PrivilegedCaptureMath.Cropped(0, 0, 20, 10), full)
        val partial = PrivilegedCaptureMath.clampRegion(CaptureRegion(5, 4, 7, 8), 20, 10)
        assertEquals(PrivilegedCaptureMath.Cropped(5, 4, 3, 5), partial)
        assertEquals(20 to 10, PrivilegedCaptureMath.scaledSize(20, 10, 1))
        assertEquals(10 to 5, PrivilegedCaptureMath.scaledSize(20, 10, 2))
        assertEquals(5 to 2, PrivilegedCaptureMath.scaledSize(20, 10, 4))
        assertEquals(1 to 1, PrivilegedCaptureMath.scaledSize(2, 2, 4))
        val gray = PrivilegedCaptureMath.argbToGray(
            intArrayOf(0xFFFF0000.toInt(), 0xFF00FF00.toInt(), 0xFF0000FF.toInt(), 0xFFFFFFFF.toInt()),
        )
        assertEquals(77, gray[0].toInt() and 0xFF)
        assertEquals(149, gray[1].toInt() and 0xFF)
        assertEquals(29, gray[2].toInt() and 0xFF)
        assertEquals(255, gray[3].toInt() and 0xFF)
        assertTrue(PrivilegedCapability.describe(PrivilegedCapability.CAPTURE or PrivilegedCapability.REGION_CAPTURE or PrivilegedCapability.FRAME_STREAM).contains("共享内存帧流"))
    }

    @Test
    fun frameStreamRingPingPongsSlotsValidatesMetadataAndDetectsCorruption() {
        val dir = File(System.getProperty("java.io.tmpdir") ?: ".", "fg-stream-test-${System.nanoTime()}").apply { mkdirs() }
        val file = File(dir, "ring.bin")
        try {
            val info = PrivilegedFrameStream.prepareFile(file, 64 * 1024)
            val writer = PrivilegedFrameStreamWriter.open(file)
            val f1 = CapturedFrame(
                width = 3, height = 2, format = CaptureFormat.RAW_GRAY,
                bytes = ByteArray(6) { it.toByte() }, offsetX = 10, offsetY = 20, scaleDiv = 2,
            )
            val f2 = CapturedFrame(
                width = 4, height = 1, format = CaptureFormat.RAW_RGBA,
                bytes = ByteArray(16) { (it + 1).toByte() }, offsetX = 5, offsetY = 6, scaleDiv = 1,
            )
            val n1 = writer.write(f1, 1L)
            val n2 = writer.write(f2, 2L)
            assertEquals(1, n1.slotIndex)
            assertEquals(0, n2.slotIndex)
            writer.close()

            PrivilegedFrameStreamReader.open(file, info).use { reader ->
                assertEquals(f1, reader.read(n1))
                assertEquals(f2, reader.read(n2))
                assertNull("seq 不匹配的通知帧必须拒绝", reader.read(n1.copy(seq = 999L)))
            }

            // Flip one byte of slot 1 metadata CRC -> reader must reject.
            RandomAccessFile(file, "rw").use { raf ->
                val crcOffset = PrivilegedFrameStream.slotMetaOffset(info, 1) + 48
                raf.seek(crcOffset)
                val original = raf.read()
                raf.seek(crcOffset)
                raf.write(original xor 0xFF)
            }
            PrivilegedFrameStreamReader.open(file, info).use { reader ->
                assertNull("元数据 CRC 损坏必须拒绝", reader.read(n1))
            }
        } finally {
            runCatching { file.delete() }
            runCatching { dir.delete() }
        }
    }

    @Test
    fun clientUsesSharedMemoryStreamForRawCaptureAndReleasesOnClose() = runBlocking {
        val dir = File(System.getProperty("java.io.tmpdir") ?: ".", "fg-client-stream-${System.nanoTime()}").apply { mkdirs() }
        val ops = FakeOps().apply { streamEnabled = true }
        val client = AppProcessPrivilegedClient(
            apkPathProvider = { "/data/app/base.apk" },
            launcher = { _, _ -> spawnInMemoryDaemon(ops) },
            frameDirProvider = { dir },
            streamIdleMs = 5_000L,
        )
        try {
            val first = client.captureScreen(
                grantedRoot,
                CaptureSpec(CaptureFormat.RAW_RGBA, CaptureRegion(2, 3, 9, 9), scaleDiv = 2, maxAgeMs = 120L),
                timeoutMs = 3_000L,
            ) as PrivilegedResult.Ok
            assertEquals(ops.frame.bytes.toList(), first.value.bytes.toList())
            assertEquals(2, first.value.offsetX)
            assertEquals(3, first.value.offsetY)
            assertEquals(2, first.value.scaleDiv)

            val second = client.captureScreen(
                grantedRoot,
                CaptureSpec(CaptureFormat.RAW_GRAY, null, scaleDiv = 1, maxAgeMs = 0L),
                timeoutMs = 3_000L,
            ) as PrivilegedResult.Ok
            assertEquals(CaptureFormat.RAW_GRAY, second.value.format)
            assertEquals(1, ops.streamAcquireCount)
            assertEquals(2, ops.streamWrites)

            val ringFile = File(dir, "flowglass_frame_stream.bin")
            assertTrue("共享内存环形文件应存在", ringFile.isFile)
            client.close()
            assertTrue("close 必须发送 STREAM_RELEASE", ops.streamReleased)
            assertFalse("释放后应删除环形文件", ringFile.exists())
        } finally {
            client.close()
            runCatching { dir.deleteRecursively() }
        }
    }

    @Test
    fun clientAutoReleasesIdleStreamAfterConfiguredTimeout() = runBlocking {
        val dir = File(System.getProperty("java.io.tmpdir") ?: ".", "fg-client-idle-${System.nanoTime()}").apply { mkdirs() }
        val ops = FakeOps().apply { streamEnabled = true }
        val client = AppProcessPrivilegedClient(
            apkPathProvider = { "/data/app/base.apk" },
            launcher = { _, _ -> spawnInMemoryDaemon(ops) },
            frameDirProvider = { dir },
            streamIdleMs = 150L,
        )
        try {
            val captured = client.captureScreen(
                grantedRoot,
                CaptureSpec(CaptureFormat.RAW_RGBA, null),
                timeoutMs = 3_000L,
            )
            assertTrue(captured is PrivilegedResult.Ok)
            assertEquals(1, ops.streamWrites)
            withTimeout(2_000L) {
                while (!ops.streamReleased) delay(20L)
            }
            assertFalse("空闲释放后本地环形文件应删除", File(dir, "flowglass_frame_stream.bin").exists())
        } finally {
            client.close()
            runCatching { dir.deleteRecursively() }
        }
    }

    @Test
    fun daemonFrameStreamWatchdogReleasesIdleWriter() {
        val dir = File(System.getProperty("java.io.tmpdir") ?: ".", "fg-daemon-idle-${System.nanoTime()}").apply { mkdirs() }
        val file = File(dir, "ring.bin")
        try {
            val info = PrivilegedFrameStream.prepareFile(file, 64 * 1024)
            val ops = PrivilegedOps(streamIdleTimeoutMs = 150L)
            val res = ops.acquireFrameStream(file.absolutePath, info.slotDataCapacity)
            assertTrue(res is PrivilegedResult.Ok)
            assertTrue(ops.hasActiveFrameStream())
            Thread.sleep(700L)
            assertFalse("空闲超过阈值后守护端应关闭帧流写入器", ops.hasActiveFrameStream())
            assertTrue(ops.releaseFrameStream() is PrivilegedResult.Ok)
        } finally {
            runCatching { file.delete() }
            runCatching { dir.delete() }
        }
    }

    private fun spawnInMemoryDaemon(
        ops: PrivilegedOpsDelegate,
        noisePrefix: String = "",
    ): PrivilegedProcess {
        val clientToDaemonOut = PipedOutputStream()
        val daemonIn = PipedInputStream(clientToDaemonOut, 64 * 1024)
        val daemonToClientOut = PipedOutputStream()
        val clientIn = PipedInputStream(daemonToClientOut, 64 * 1024)
        val alive = AtomicBoolean(true)

        val thread = Thread({
            try {
                if (noisePrefix.isNotEmpty()) {
                    daemonToClientOut.write(noisePrefix.toByteArray())
                    daemonToClientOut.flush()
                }
                PrivilegedDaemonMain.serve(daemonIn, daemonToClientOut, ops)
            } catch (_: Throwable) {
                // Normal shutdown on close/interrupt
            } finally {
                alive.set(false)
                runCatching { daemonIn.close() }.getOrNull()
                runCatching { daemonToClientOut.close() }.getOrNull()
            }
        }, "test-privileged-daemon").apply {
            isDaemon = true
            start()
        }

        return object : PrivilegedProcess {
            override val inputStream: InputStream = clientIn
            override val outputStream: OutputStream = clientToDaemonOut
            override fun isAlive(): Boolean = alive.get() && thread.isAlive
            override fun destroy() {
                alive.set(false)
                runCatching { clientToDaemonOut.close() }.getOrNull()
                runCatching { clientIn.close() }.getOrNull()
                thread.interrupt()
            }
        }
    }

    private class FakeOps : PrivilegedOpsDelegate {
        @Volatile var captureUnsupported = false
        @Volatile var tapBlocker: CountDownLatch? = null
        @Volatile var clip: String? = null
        @Volatile var streamEnabled = false
        @Volatile var streamAcquireCount = 0
        @Volatile var streamWrites = 0
        @Volatile var streamReleased = false
        private var streamWriter: PrivilegedFrameStreamWriter? = null
        private var streamSeq = 1L
        val frame = CapturedFrame(2, 2, CaptureFormat.RAW_RGBA, ByteArray(16) { it.toByte() })

        override fun ping(): DaemonInfo = DaemonInfo(
            pid = 999,
            uid = 0,
            sdkInt = 35,
            protocolVersion = PrivilegedProtocol.PROTOCOL_VERSION.toInt(),
            capabilities = PrivilegedCapability.INPUT or
                PrivilegedCapability.CAPTURE or
                PrivilegedCapability.CLIPBOARD or
                PrivilegedCapability.TOP_ACTIVITY or
                PrivilegedCapability.FRAME_STREAM or
                PrivilegedCapability.REGION_CAPTURE,
        )

        override fun captureScreen(format: CaptureFormat, region: CaptureRegion?): PrivilegedResult<CapturedFrame> =
            if (captureUnsupported) PrivilegedResult.Unsupported("no capture") else PrivilegedResult.Ok(frame.copy(format = format))

        override fun captureScreenV2(request: PrivilegedProtocol.CaptureRequest): PrivilegedResult<CaptureOutcome> {
            if (captureUnsupported) return PrivilegedResult.Unsupported("no capture")
            val writer = streamWriter
            if (writer != null && request.format.isRaw) {
                val out = CapturedFrame(
                    width = frame.width,
                    height = frame.height,
                    format = request.format,
                    bytes = frame.bytes.copyOf(),
                    offsetX = request.region?.left?.coerceAtLeast(0) ?: 0,
                    offsetY = request.region?.top?.coerceAtLeast(0) ?: 0,
                    scaleDiv = request.scaleDiv,
                )
                val notification = writer.write(out, streamSeq++)
                streamWrites++
                return PrivilegedResult.Ok(CaptureOutcome.Stream(notification))
            }
            return PrivilegedResult.Ok(CaptureOutcome.Inline(frame.copy(format = request.format)))
        }

        override fun acquireFrameStream(filePath: String, slotDataCapacity: Int): PrivilegedResult<FrameStreamInfo> {
            if (!streamEnabled) return PrivilegedResult.Unsupported("当前特权进程不支持共享内存帧流")
            val writer = PrivilegedFrameStreamWriter.open(File(filePath))
            streamWriter = writer
            streamAcquireCount++
            streamReleased = false
            return PrivilegedResult.Ok(writer.info)
        }

        override fun releaseFrameStream(): PrivilegedResult<Unit> {
            streamReleased = true
            runCatching { streamWriter?.close() }
            streamWriter = null
            return PrivilegedResult.Ok(Unit)
        }

        override fun tap(x: Float, y: Float, durationMs: Long): PrivilegedResult<Unit> {
            tapBlocker?.await(5, TimeUnit.SECONDS)
            return PrivilegedResult.Ok(Unit)
        }

        override fun swipe(startX: Float, startY: Float, endX: Float, endY: Float, durationMs: Long): PrivilegedResult<Unit> =
            PrivilegedResult.Ok(Unit)

        override fun injectKey(mode: KeyInjectMode, keyCode: Int, secondKeyCode: Int): PrivilegedResult<Unit> =
            PrivilegedResult.Ok(Unit)

        override fun getClipboard(): PrivilegedResult<String?> = PrivilegedResult.Ok(clip)

        override fun setClipboard(text: String): PrivilegedResult<Unit> {
            clip = text
            return PrivilegedResult.Ok(Unit)
        }

        override fun getTopActivity(): PrivilegedResult<TopActivityInfo?> =
            PrivilegedResult.Ok(TopActivityInfo("com.demo.target", "com.demo.target.Home", 0))
    }
}

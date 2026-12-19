package com.flowglass.demo.system.privileged

import android.content.Context
import com.flowglass.demo.system.RootInfo
import com.flowglass.demo.system.exec.shellQuote
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Test seam for a running privileged daemon process. */
internal interface PrivilegedProcess {
    val inputStream: InputStream
    val outputStream: OutputStream
    fun isAlive(): Boolean
    fun destroy()
}

internal fun interface PrivilegedProcessLauncher {
    fun launch(root: RootInfo, apkPath: String): PrivilegedProcess
}

private class SuAppProcess(private val process: Process) : PrivilegedProcess {
    override val inputStream: InputStream = BufferedInputStream(process.inputStream, 64 * 1024)
    override val outputStream: OutputStream = BufferedOutputStream(process.outputStream, 64 * 1024)

    override fun isAlive(): Boolean = process.isAlive

    override fun destroy() {
        runCatching { outputStream.close() }
        runCatching { inputStream.close() }
        runCatching { process.errorStream.close() }
        runCatching {
            process.destroy()
            if (!process.waitFor(250, TimeUnit.MILLISECONDS)) {
                process.destroyForcibly()
            }
        }
    }
}

internal object SuAppProcessLauncher : PrivilegedProcessLauncher {
    private const val MAIN_CLASS = "com.flowglass.demo.system.privileged.PrivilegedDaemonMain"

    override fun launch(root: RootInfo, apkPath: String): PrivilegedProcess {
        val quotedApk = shellQuote(apkPath)
        val command = "if [ -x /system/bin/app_process64 ]; then " +
            "exec env CLASSPATH=$quotedApk /system/bin/app_process64 /system/bin --nice-name=flowglass_daemon $MAIN_CLASS; " +
            "else " +
            "exec env CLASSPATH=$quotedApk /system/bin/app_process /system/bin --nice-name=flowglass_daemon $MAIN_CLASS; " +
            "fi"
        val process = ProcessBuilder(root.suPath, "-c", command)
            .redirectErrorStream(false)
            .start()
        // Drain stderr on a daemon thread so error logs never block the child process.
        Thread({
            runCatching {
                process.errorStream.bufferedReader().use { reader ->
                    while (reader.readLine() != null) {
                        // Intentionally drained; keep RPC pipe isolated.
                    }
                }
            }
        }, "flowglass-daemon-stderr").apply { isDaemon = true }.start()
        return SuAppProcess(process)
    }
}

/**
 * Manages a long-lived `app_process` privileged daemon started through an already-authorized
 * [RootInfo]. Requests are serialized with [Mutex], framed with [PrivilegedProtocol], and bounded
 * by per-call timeouts. Startup failures enter a 60-second cooldown so callers transparently fall
 * back to `RootSessions` without paying repeated spawn latency.
 */
internal class AppProcessPrivilegedClient(
    private val apkPathProvider: () -> String?,
    private val launcher: PrivilegedProcessLauncher = SuAppProcessLauncher,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val handshakeTimeoutMs: Long = 5_000L,
    private val cooldownMs: Long = 60_000L,
    private val maxConsecutiveStartFailures: Int = 2,
    private val frameDirProvider: () -> File? = { null },
    private val streamIdleMs: Long = 5_000L,
) {
    private val mutex = Mutex()
    private val activeProcess = AtomicReference<PrivilegedProcess?>(null)
    private var activeSuPath: String? = null
    private var activeApkPath: String? = null
    private var cachedInfo: DaemonInfo? = null
    private val nextReqId = AtomicInteger(1)
    private var consecutiveStartFailures = 0
    private var cooldownUntilMs = 0L

    private val streamScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var streamFile: File? = null
    private var streamInfo: FrameStreamInfo? = null
    private var streamReader: PrivilegedFrameStreamReader? = null
    private var streamActive = false
    private var streamUnsupported = false
    private var streamIdleJob: Job? = null
    private var lastStreamUseMs = 0L

    fun bind(root: RootInfo): PrivilegedBackend = BoundBackend(this, root)

    suspend fun ping(
        root: RootInfo,
        forceRetry: Boolean = false,
        timeoutMs: Long = 4_000L,
    ): PrivilegedResult<DaemonInfo> = request(
        root = root,
        op = PrivilegedProtocol.Op.PING,
        payload = PrivilegedProtocol.EMPTY_BYTES,
        timeoutMs = timeoutMs,
        forceRetry = forceRetry,
        decode = { PrivilegedProtocol.decodeDaemonInfo(it) },
    )

    suspend fun captureScreen(
        root: RootInfo,
        format: CaptureFormat = CaptureFormat.PNG,
        region: CaptureRegion? = null,
        timeoutMs: Long = 6_000L,
    ): PrivilegedResult<CapturedFrame> = captureScreen(root, CaptureSpec(format, region), timeoutMs)

    suspend fun captureScreen(
        root: RootInfo,
        spec: CaptureSpec,
        timeoutMs: Long = 6_000L,
    ): PrivilegedResult<CapturedFrame> {
        if (!root.granted || root.suPath.isBlank() || root.suPath == "未找到") {
            return PrivilegedResult.Failed("Root 未授权")
        }
        val apkPath = apkPathProvider()?.takeIf { it.isNotBlank() }
            ?: return PrivilegedResult.Failed("未初始化 APK 路径")
        val safeSpec = spec.copy(scaleDiv = if (spec.scaleDiv in setOf(1, 2, 4)) spec.scaleDiv else 1)

        return mutex.withLock {
            val process = when (val ensured = ensureStartedLocked(root, apkPath, false)) {
                is PrivilegedResult.Ok -> ensured.value
                is PrivilegedResult.Unsupported -> return@withLock ensured
                is PrivilegedResult.Failed -> return@withLock ensured
            }
            var attempt = 0
            while (attempt < 3) {
                attempt++
                val usingStream = if (safeSpec.format.isRaw) {
                    ensureFrameStreamLocked(process, apkPath)
                } else {
                    false
                }
                val request = PrivilegedProtocol.CaptureRequest(
                    format = safeSpec.format,
                    region = safeSpec.region,
                    scaleDiv = safeSpec.scaleDiv,
                    maxAgeMs = safeSpec.maxAgeMs,
                )
                val payload = PrivilegedProtocol.encodeCaptureRequest(request)
                val raw = roundTripLocked(
                    process = process,
                    op = PrivilegedProtocol.Op.CAPTURE_SCREEN,
                    payload = payload,
                    timeoutMs = timeoutMs,
                )
                when (raw) {
                    is PrivilegedResult.Ok -> {
                        if (usingStream) {
                            val notification = runCatching {
                                PrivilegedProtocol.decodeCaptureNotification(raw.value)
                            }.getOrNull()
                            if (notification != null) {
                                val frame = try {
                                    streamReader?.read(notification)
                                } catch (_: Throwable) {
                                    null
                                }
                                if (frame != null) {
                                    lastStreamUseMs = clockMs()
                                    if (safeSpec.maxAgeMs <= 0L) {
                                        // Keep streaming anyway; cache retention is daemon-side only.
                                    }
                                    scheduleStreamIdleLocked()
                                    return@withLock PrivilegedResult.Ok(frame)
                                }
                                closeFrameStreamLocalLocked()
                                continue
                            }
                            // Daemon fell back to an inline frame (e.g. its idle watchdog released the ring).
                            closeFrameStreamLocalLocked()
                        }
                        val inline = runCatching { PrivilegedProtocol.decodeCapturedFrame(raw.value) }.getOrNull()
                        if (inline != null) {
                            return@withLock PrivilegedResult.Ok(inline)
                        }
                        // Malformed payload: restart daemon on the next attempt.
                        destroyProcessLocked()
                        continue
                    }
                    is PrivilegedResult.Unsupported -> {
                        if (usingStream && (raw.reason.contains("帧流") || raw.reason.contains("STREAM", ignoreCase = true))) {
                            closeFrameStreamLocalLocked()
                            continue
                        }
                        return@withLock raw
                    }
                    is PrivilegedResult.Failed -> {
                        if (usingStream) closeFrameStreamLocalLocked()
                        return@withLock raw
                    }
                }
            }
            PrivilegedResult.Failed("特权截屏失败：响应连续无效")
        }
    }

    private suspend fun ensureFrameStreamLocked(process: PrivilegedProcess, apkPath: String): Boolean {
        if (streamUnsupported) return false
        if (streamActive && streamReader != null && streamFile?.isFile == true) return true
        val dir = frameDirProvider() ?: return false
        val file = File(dir, "flowglass_frame_stream.bin")
        val info = try {
            dir.mkdirs()
            runCatching { file.delete() }
            val prepared = PrivilegedFrameStream.prepareFile(file, PrivilegedFrameStream.DEFAULT_SLOT_CAPACITY)
            runCatching {
                file.setReadable(false, false)
                file.setWritable(false, false)
                file.setReadable(true, true)
                file.setWritable(true, true)
            }
            prepared
        } catch (_: Throwable) {
            runCatching { file.delete() }
            return false
        }
        val payload = PrivilegedProtocol.encodeStreamAcquireRequest(file.absolutePath, info.slotDataCapacity)
        return when (val raw = roundTripLocked(process, PrivilegedProtocol.Op.STREAM_ACQUIRE, payload, 4_000L)) {
            is PrivilegedResult.Ok -> {
                val negotiated = runCatching { PrivilegedProtocol.decodeFrameStreamInfo(raw.value) }.getOrNull()
                val reader = negotiated?.let { runCatching { PrivilegedFrameStreamReader.open(file, it) }.getOrNull() }
                if (negotiated != null && reader != null) {
                    streamFile = file
                    streamInfo = negotiated
                    streamReader = reader
                    streamActive = true
                    lastStreamUseMs = clockMs()
                    true
                } else {
                    runCatching { reader?.close() }
                    runCatching { file.delete() }
                    streamUnsupported = true
                    false
                }
            }
            is PrivilegedResult.Unsupported -> {
                runCatching { file.delete() }
                streamUnsupported = true
                false
            }
            is PrivilegedResult.Failed -> {
                runCatching { file.delete() }
                false
            }
        }
    }

    private fun scheduleStreamIdleLocked() {
        streamIdleJob?.cancel()
        if (!streamActive) return
        streamIdleJob = streamScope.launch {
            delay(streamIdleMs)
            mutex.withLock {
                if (streamActive && clockMs() - lastStreamUseMs >= streamIdleMs) {
                    releaseFrameStreamLocked()
                }
            }
        }
    }

    /** Sends STREAM_RELEASE (best effort) and tears down local ring state. Caller must hold [mutex]. */
    private suspend fun releaseFrameStreamLocked() {
        val selfJob = kotlinx.coroutines.currentCoroutineContext()[Job]
        if (streamIdleJob != null && streamIdleJob !== selfJob) {
            streamIdleJob?.cancel()
        }
        streamIdleJob = null
        try {
            if (streamActive) {
                val process = activeProcess.get()
                if (process != null && process.isAlive()) {
                    runCatching {
                        roundTripLocked(
                            process = process,
                            op = PrivilegedProtocol.Op.STREAM_RELEASE,
                            payload = PrivilegedProtocol.EMPTY_BYTES,
                            timeoutMs = 1_000L,
                        )
                    }
                }
            }
        } finally {
            closeFrameStreamLocalLocked()
        }
    }

    /** Local-only teardown used on daemon death/restart and close. Caller must hold [mutex]. */
    private fun closeFrameStreamLocalLocked() {
        streamIdleJob?.cancel()
        streamIdleJob = null
        runCatching { streamReader?.close() }
        streamReader = null
        streamInfo = null
        streamActive = false
        lastStreamUseMs = 0L
        streamFile?.let { file -> runCatching { file.delete() } }
        streamFile = null
    }

    suspend fun tap(
        root: RootInfo,
        x: Float,
        y: Float,
        durationMs: Long = 50L,
        timeoutMs: Long = 8_000L,
    ): PrivilegedResult<Unit> = request(
        root = root,
        op = PrivilegedProtocol.Op.TAP,
        payload = PrivilegedProtocol.encodeTapRequest(x, y, durationMs),
        timeoutMs = timeoutMs,
        forceRetry = false,
        decode = { Unit },
    )

    suspend fun swipe(
        root: RootInfo,
        startX: Float,
        startY: Float,
        endX: Float,
        endY: Float,
        durationMs: Long = 300L,
        timeoutMs: Long = 12_000L,
    ): PrivilegedResult<Unit> = request(
        root = root,
        op = PrivilegedProtocol.Op.SWIPE,
        payload = PrivilegedProtocol.encodeSwipeRequest(startX, startY, endX, endY, durationMs),
        timeoutMs = timeoutMs,
        forceRetry = false,
        decode = { Unit },
    )

    suspend fun injectKey(
        root: RootInfo,
        mode: KeyInjectMode,
        keyCode: Int,
        secondKeyCode: Int = 0,
        timeoutMs: Long = 6_000L,
    ): PrivilegedResult<Unit> = request(
        root = root,
        op = PrivilegedProtocol.Op.INJECT_KEY,
        payload = PrivilegedProtocol.encodeInjectKeyRequest(mode, keyCode, secondKeyCode),
        timeoutMs = timeoutMs,
        forceRetry = false,
        decode = { Unit },
    )

    suspend fun getClipboard(
        root: RootInfo,
        timeoutMs: Long = 3_000L,
    ): PrivilegedResult<String?> = request(
        root = root,
        op = PrivilegedProtocol.Op.GET_CLIPBOARD,
        payload = PrivilegedProtocol.EMPTY_BYTES,
        timeoutMs = timeoutMs,
        forceRetry = false,
        decode = { PrivilegedProtocol.decodeOptionalText(it) },
    )

    suspend fun setClipboard(
        root: RootInfo,
        text: String,
        timeoutMs: Long = 3_000L,
    ): PrivilegedResult<Unit> = request(
        root = root,
        op = PrivilegedProtocol.Op.SET_CLIPBOARD,
        payload = PrivilegedProtocol.encodeText(text),
        timeoutMs = timeoutMs,
        forceRetry = false,
        decode = { Unit },
    )

    suspend fun getTopActivity(
        root: RootInfo,
        timeoutMs: Long = 3_000L,
    ): PrivilegedResult<TopActivityInfo?> = request(
        root = root,
        op = PrivilegedProtocol.Op.GET_TOP_ACTIVITY,
        payload = PrivilegedProtocol.EMPTY_BYTES,
        timeoutMs = timeoutMs,
        forceRetry = false,
        decode = { PrivilegedProtocol.decodeTopActivity(it) },
    )

    suspend fun close() {
        streamScope.cancel()
        if (mutex.tryLock()) {
            try {
                releaseFrameStreamLocked()
            } finally {
                mutex.unlock()
            }
        }
        // Destroy immediately without waiting behind an in-flight mutex request.
        activeProcess.getAndSet(null)?.let { runCatching { it.destroy() } }
        mutex.withLock {
            destroyProcessLocked()
            consecutiveStartFailures = 0
            cooldownUntilMs = 0L
        }
    }

    private suspend fun <T> request(
        root: RootInfo,
        op: Short,
        payload: ByteArray,
        timeoutMs: Long,
        forceRetry: Boolean,
        decode: (ByteArray) -> T,
    ): PrivilegedResult<T> {
        if (!root.granted || root.suPath.isBlank() || root.suPath == "未找到") {
            return PrivilegedResult.Failed("Root 未授权")
        }
        val apkPath = apkPathProvider()?.takeIf { it.isNotBlank() }
            ?: return PrivilegedResult.Failed("未初始化 APK 路径")

        return mutex.withLock {
            val process = when (val ensured = ensureStartedLocked(root, apkPath, forceRetry)) {
                is PrivilegedResult.Ok -> ensured.value
                is PrivilegedResult.Unsupported -> return@withLock ensured
                is PrivilegedResult.Failed -> return@withLock ensured
            }
            when (val raw = roundTripLocked(process, op, payload, timeoutMs)) {
                is PrivilegedResult.Ok -> try {
                    PrivilegedResult.Ok(decode(raw.value))
                } catch (error: Throwable) {
                    destroyProcessLocked()
                    PrivilegedResult.Failed("特权响应解码失败：${error.message ?: error.javaClass.simpleName}")
                }
                is PrivilegedResult.Unsupported -> raw
                is PrivilegedResult.Failed -> raw
            }
        }
    }

    /** Caller must hold [mutex]. */
    private suspend fun roundTripLocked(
        process: PrivilegedProcess,
        op: Short,
        payload: ByteArray,
        timeoutMs: Long,
    ): PrivilegedResult<ByteArray> {
        val reqId = nextReqId.getAndIncrement()
        val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val deferred = ioScope.async {
            PrivilegedProtocol.writeFrame(
                process.outputStream,
                PrivilegedProtocol.Frame(op = op, reqId = reqId, payload = payload),
            )
            PrivilegedProtocol.readFrame(process.inputStream)
        }
        return try {
            val frame = withTimeoutOrNull(timeoutMs) { deferred.await() }
            if (frame == null) {
                deferred.cancel()
                withContext(NonCancellable) { destroyProcessLocked() }
                return PrivilegedResult.Failed("特权守护进程请求超时（${timeoutMs}ms）")
            }
            if (frame.reqId != reqId || frame.op != op) {
                withContext(NonCancellable) { destroyProcessLocked() }
                return PrivilegedResult.Failed("特权守护进程响应错位（reqId=${frame.reqId}）")
            }
            when (frame.status) {
                PrivilegedProtocol.Status.OK -> PrivilegedResult.Ok(frame.payload)
                PrivilegedProtocol.Status.UNSUPPORTED -> PrivilegedResult.Unsupported(
                    runCatching { PrivilegedProtocol.decodeText(frame.payload) }
                        .getOrDefault("当前系统不支持该特权快通道"),
                )
                PrivilegedProtocol.Status.DENIED -> PrivilegedResult.Failed(
                    runCatching { PrivilegedProtocol.decodeText(frame.payload) }
                        .getOrDefault("特权操作被拒绝"),
                )
                else -> PrivilegedResult.Failed(
                    runCatching { PrivilegedProtocol.decodeText(frame.payload) }
                        .getOrDefault("特权操作失败（status=${frame.status}）"),
                )
            }
        } catch (cancelled: CancellationException) {
            deferred.cancel()
            withContext(NonCancellable) { destroyProcessLocked() }
            throw cancelled
        } catch (error: Throwable) {
            withContext(NonCancellable) { destroyProcessLocked() }
            PrivilegedResult.Failed("特权守护进程通信中断：${error.message ?: error.javaClass.simpleName}")
        } finally {
            ioScope.cancel()
        }
    }

    private suspend fun ensureStartedLocked(
        root: RootInfo,
        apkPath: String,
        forceRetry: Boolean,
    ): PrivilegedResult<PrivilegedProcess> {
        val existing = activeProcess.get()
        if (existing != null && existing.isAlive() && activeSuPath == root.suPath && activeApkPath == apkPath) {
            return PrivilegedResult.Ok(existing)
        }
        destroyProcessLocked()

        val now = clockMs()
        if (!forceRetry && now < cooldownUntilMs) {
            return PrivilegedResult.Failed("特权守护进程冷却中，自动回退 Shell")
        }
        if (forceRetry) {
            consecutiveStartFailures = 0
            cooldownUntilMs = 0L
        }

        val spawned = try {
            withContext(Dispatchers.IO) { launcher.launch(root, apkPath) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            recordStartFailure()
            return PrivilegedResult.Failed("启动特权守护进程失败：${error.message ?: error.javaClass.simpleName}")
        }

        val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val handshake = ioScope.async {
            val ready = PrivilegedProtocol.readHandshakeFrame(spawned.inputStream)
            PrivilegedProtocol.decodeDaemonInfo(ready.payload)
        }
        return try {
            val info = withTimeoutOrNull(handshakeTimeoutMs) { handshake.await() }
            if (info == null) {
                handshake.cancel()
                withContext(NonCancellable) { runCatching { spawned.destroy() } }
                recordStartFailure()
                PrivilegedResult.Failed("特权守护进程握手超时（${handshakeTimeoutMs}ms）")
            } else {
                activeProcess.set(spawned)
                activeSuPath = root.suPath
                activeApkPath = apkPath
                cachedInfo = info
                consecutiveStartFailures = 0
                cooldownUntilMs = 0L
                PrivilegedResult.Ok(spawned)
            }
        } catch (cancelled: CancellationException) {
            handshake.cancel()
            withContext(NonCancellable) { runCatching { spawned.destroy() } }
            throw cancelled
        } catch (error: Throwable) {
            withContext(NonCancellable) { runCatching { spawned.destroy() } }
            recordStartFailure()
            PrivilegedResult.Failed("特权守护进程握手失败：${error.message ?: error.javaClass.simpleName}")
        } finally {
            ioScope.cancel()
        }
    }

    private fun recordStartFailure() {
        consecutiveStartFailures++
        if (consecutiveStartFailures >= maxConsecutiveStartFailures) {
            cooldownUntilMs = clockMs() + cooldownMs
        }
    }

    private fun destroyProcessLocked() {
        activeProcess.getAndSet(null)?.let { runCatching { it.destroy() } }
        activeSuPath = null
        activeApkPath = null
        cachedInfo = null
        closeFrameStreamLocalLocked()
        streamUnsupported = false
    }

    private class BoundBackend(
        private val client: AppProcessPrivilegedClient,
        private val root: RootInfo,
    ) : PrivilegedBackend {
        override suspend fun ping(forceRetry: Boolean, timeoutMs: Long): PrivilegedResult<DaemonInfo> =
            client.ping(root, forceRetry = forceRetry, timeoutMs = timeoutMs)

        override suspend fun captureScreen(
            format: CaptureFormat,
            region: CaptureRegion?,
            timeoutMs: Long,
        ): PrivilegedResult<CapturedFrame> = client.captureScreen(root, format, region, timeoutMs)

        override suspend fun captureScreen(
            spec: CaptureSpec,
            timeoutMs: Long,
        ): PrivilegedResult<CapturedFrame> = client.captureScreen(root, spec, timeoutMs)

        override suspend fun tap(x: Float, y: Float, durationMs: Long, timeoutMs: Long): PrivilegedResult<Unit> =
            client.tap(root, x, y, durationMs, timeoutMs)

        override suspend fun swipe(
            startX: Float,
            startY: Float,
            endX: Float,
            endY: Float,
            durationMs: Long,
            timeoutMs: Long,
        ): PrivilegedResult<Unit> = client.swipe(root, startX, startY, endX, endY, durationMs, timeoutMs)

        override suspend fun injectKey(
            mode: KeyInjectMode,
            keyCode: Int,
            secondKeyCode: Int,
            timeoutMs: Long,
        ): PrivilegedResult<Unit> = client.injectKey(root, mode, keyCode, secondKeyCode, timeoutMs)

        override suspend fun getClipboard(timeoutMs: Long): PrivilegedResult<String?> =
            client.getClipboard(root, timeoutMs)

        override suspend fun setClipboard(text: String, timeoutMs: Long): PrivilegedResult<Unit> =
            client.setClipboard(root, text, timeoutMs)

        override suspend fun getTopActivity(timeoutMs: Long): PrivilegedResult<TopActivityInfo?> =
            client.getTopActivity(root, timeoutMs)

        override suspend fun close() = client.close()
    }
}

/**
 * Process-wide privileged daemon facade paired with `RootSessions`.
 *
 * Call [install] once from `FlowApp.onCreate` so the daemon launcher knows the APK path. Every
 * consumer treats failures and [PrivilegedResult.Unsupported] as fallback triggers to the
 * existing Root shell path.
 */
internal object PrivilegedDaemons {
    @Volatile
    private var apkPath: String? = null

    @Volatile
    private var frameDir: File? = null

    @Volatile
    private var shizukuClient: ShizukuPrivilegedClient? = null

    @Volatile
    private var shizukuOverride: PrivilegedBackend? = null

    @Volatile
    private var backendFactory: (RootInfo) -> PrivilegedBackend = { root -> defaultClient.bind(root) }

    private val defaultClient = AppProcessPrivilegedClient(
        apkPathProvider = { apkPath },
        frameDirProvider = { frameDir },
    )

    fun install(context: Context) {
        val app = context.applicationContext ?: context
        apkPath = runCatching { app.applicationInfo.sourceDir }.getOrNull()
        frameDir = runCatching { app.cacheDir }.getOrNull()
        shizukuClient = ShizukuPrivilegedClient(RealShizukuHost(app))
    }

    /** Test seam for swapping the backend in unit tests without spawning `su`. */
    internal fun overrideForTests(factory: ((RootInfo) -> PrivilegedBackend)?) {
        backendFactory = factory ?: { root -> defaultClient.bind(root) }
    }

    internal fun overrideShizukuForTests(backend: PrivilegedBackend?) {
        shizukuOverride = backend
    }

    fun backend(root: RootInfo): PrivilegedBackend = backendFactory(root)

    /** Shizuku backend when Shizuku binder is alive and permission granted (or test override). */
    fun shizukuBackendOrNull(): PrivilegedBackend? =
        shizukuOverride ?: shizukuClient?.takeIf { runCatching { it.isReady() }.getOrDefault(false) }

    fun shizukuState(): ShizukuBackendState? =
        runCatching { shizukuClient?.state() }.getOrNull()

    /** Returns the Shizuku client for diagnostic probes even when not yet authorized/connected. */
    fun shizukuClientForProbe(): ShizukuPrivilegedClient? = shizukuClient

    fun requestShizukuPermission(permissionCode: Int = 1001) {
        val viaClient = runCatching { shizukuClient?.requestPermission(permissionCode) }.isSuccess
        if (!viaClient) {
            runCatching { rikka.shizuku.Shizuku.requestPermission(permissionCode) }
        }
    }

    /** Pure routing rule: granted Root wins; otherwise Shizuku; otherwise null (a11y fallback). */
    internal fun selectAutoBackend(root: RootInfo?, shizuku: PrivilegedBackend?): PrivilegedBackend? =
        if (root?.granted == true) backend(root) else shizuku

    suspend fun autoBackend(): PrivilegedBackend? {
        val root = runCatching { com.flowglass.demo.system.Root.check(request = false) }.getOrNull()
        return selectAutoBackend(root, shizukuBackendOrNull())
    }

    suspend fun ping(
        root: RootInfo,
        forceRetry: Boolean = false,
        timeoutMs: Long = 4_000L,
    ): PrivilegedResult<DaemonInfo> = backend(root).ping(forceRetry = forceRetry, timeoutMs = timeoutMs)

    suspend fun captureScreen(
        root: RootInfo,
        format: CaptureFormat = CaptureFormat.PNG,
        region: CaptureRegion? = null,
        timeoutMs: Long = 6_000L,
        scaleDiv: Int = 1,
        maxAgeMs: Long = 0L,
    ): PrivilegedResult<CapturedFrame> = backend(root).captureScreen(
        CaptureSpec(format = format, region = region, scaleDiv = scaleDiv, maxAgeMs = maxAgeMs),
        timeoutMs = timeoutMs,
    )

    suspend fun tap(
        root: RootInfo,
        x: Float,
        y: Float,
        durationMs: Long = 50L,
        timeoutMs: Long = 8_000L,
    ): PrivilegedResult<Unit> = backend(root).tap(x, y, durationMs, timeoutMs)

    suspend fun swipe(
        root: RootInfo,
        startX: Float,
        startY: Float,
        endX: Float,
        endY: Float,
        durationMs: Long = 300L,
        timeoutMs: Long = 12_000L,
    ): PrivilegedResult<Unit> = backend(root).swipe(startX, startY, endX, endY, durationMs, timeoutMs)

    suspend fun injectKey(
        root: RootInfo,
        mode: KeyInjectMode,
        keyCode: Int,
        secondKeyCode: Int = 0,
        timeoutMs: Long = 6_000L,
    ): PrivilegedResult<Unit> = backend(root).injectKey(mode, keyCode, secondKeyCode, timeoutMs)

    suspend fun getClipboard(
        root: RootInfo,
        timeoutMs: Long = 3_000L,
    ): PrivilegedResult<String?> = backend(root).getClipboard(timeoutMs)

    suspend fun setClipboard(
        root: RootInfo,
        text: String,
        timeoutMs: Long = 3_000L,
    ): PrivilegedResult<Unit> = backend(root).setClipboard(text, timeoutMs)

    suspend fun getTopActivity(
        root: RootInfo,
        timeoutMs: Long = 3_000L,
    ): PrivilegedResult<TopActivityInfo?> = backend(root).getTopActivity(timeoutMs)

    suspend fun close() = defaultClient.close()
}

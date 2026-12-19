package com.flowglass.demo.system.privileged

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ComponentName
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Build
import android.os.IBinder
import android.os.Process
import android.os.SystemClock
import android.view.Display
import android.view.InputDevice
import android.view.InputEvent
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.MotionEvent
import java.io.ByteArrayOutputStream
import java.io.File
import java.lang.reflect.Method
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.roundToInt

/**
 * Reflective Android framework operations executed inside a privileged process (`app_process`
 * running as root, or a future Shizuku `UserService` running as shell).
 *
 * Every hidden-API lookup is defensive across API 26–37 and returns
 * [PrivilegedResult.Unsupported] whenever a vendor ROM changes an internal signature so the app
 * process can fall back to the existing shell path without losing stability.
 */
@SuppressLint("PrivateApi", "DiscouragedPrivateApi")
internal class PrivilegedOps(
    private val streamIdleTimeoutMs: Long = DEFAULT_STREAM_IDLE_MS,
    private val clockNs: () -> Long = { System.nanoTime() },
) : PrivilegedOpsDelegate {

    private val streamLock = Any()
    @Volatile private var frameStreamWriter: PrivilegedFrameStreamWriter? = null
    @Volatile private var frameStreamLastUseNs = 0L
    @Volatile private var streamWatchdogRunning = false
    private val streamSeq = AtomicLong(1L)
    @Volatile private var cachedBitmap: Bitmap? = null
    @Volatile private var cachedBitmapAtNs = 0L

    private val inputBridge: InputBridge? by lazy { resolveInputBridge() }
    private val serviceManagerGet: Method? by lazy {
        runCatching {
            Class.forName("android.os.ServiceManager").getMethod("getService", String::class.java)
        }.getOrNull()
    }
    private val clipboardService: Any? by lazy { resolveInterface("clipboard", "android.content.IClipboard\$Stub") }
    private val activityTaskService: Any? by lazy {
        resolveInterface("activity_task", "android.app.IActivityTaskManager\$Stub")
    }
    private val activityService: Any? by lazy {
        resolveInterface("activity", "android.app.IActivityManager\$Stub")
    }
    private val windowService: Any? by lazy {
        resolveInterface("window", "android.view.IWindowManager\$Stub")
    }

    override fun ping(): DaemonInfo {
        var caps = 0
        if (inputBridge != null) caps = caps or PrivilegedCapability.INPUT
        if (hasCaptureSupport()) {
            caps = caps or PrivilegedCapability.CAPTURE or
                PrivilegedCapability.REGION_CAPTURE or
                PrivilegedCapability.FRAME_STREAM
        }
        if (clipboardService != null) caps = caps or PrivilegedCapability.CLIPBOARD
        if (activityTaskService != null || activityService != null) {
            caps = caps or PrivilegedCapability.TOP_ACTIVITY
        }
        return DaemonInfo(
            pid = Process.myPid(),
            uid = Process.myUid(),
            sdkInt = Build.VERSION.SDK_INT,
            protocolVersion = PrivilegedProtocol.PROTOCOL_VERSION.toInt(),
            capabilities = caps,
        )
    }

    // ── Input injection ───────────────────────────────────────────────────

    override fun tap(x: Float, y: Float, durationMs: Long): PrivilegedResult<Unit> {
        val bridge = inputBridge ?: return PrivilegedResult.Unsupported("InputManager 注入接口不可用")
        val clampedDuration = durationMs.coerceIn(10L, 10_000L)
        val downTime = SystemClock.uptimeMillis()
        val down = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, x, y, 0)
        down.source = InputDevice.SOURCE_TOUCHSCREEN
        try {
            if (!bridge.inject(down)) {
                return PrivilegedResult.Failed("注入 ACTION_DOWN 失败")
            }
        } finally {
            down.recycle()
        }
        if (clampedDuration > 0L) {
            Thread.sleep(clampedDuration)
        }
        val upTime = SystemClock.uptimeMillis()
        val up = MotionEvent.obtain(downTime, upTime, MotionEvent.ACTION_UP, x, y, 0)
        up.source = InputDevice.SOURCE_TOUCHSCREEN
        try {
            if (!bridge.inject(up)) {
                return PrivilegedResult.Failed("注入 ACTION_UP 失败")
            }
        } finally {
            up.recycle()
        }
        return PrivilegedResult.Ok(Unit)
    }

    override fun swipe(
        startX: Float,
        startY: Float,
        endX: Float,
        endY: Float,
        durationMs: Long,
    ): PrivilegedResult<Unit> {
        val bridge = inputBridge ?: return PrivilegedResult.Unsupported("InputManager 注入接口不可用")
        val clampedDuration = durationMs.coerceIn(50L, 10_000L)
        val steps = (clampedDuration / 8L).toInt().coerceIn(4, 160)
        val downTime = SystemClock.uptimeMillis()

        val down = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, startX, startY, 0)
        down.source = InputDevice.SOURCE_TOUCHSCREEN
        try {
            if (!bridge.inject(down)) return PrivilegedResult.Failed("滑动 ACTION_DOWN 失败")
        } finally {
            down.recycle()
        }

        for (i in 1 until steps) {
            val targetElapsed = (clampedDuration * i) / steps
            val now = SystemClock.uptimeMillis()
            val sleepMs = (downTime + targetElapsed) - now
            if (sleepMs > 0L) Thread.sleep(sleepMs)
            val fraction = i.toFloat() / steps.toFloat()
            val cx = startX + (endX - startX) * fraction
            val cy = startY + (endY - startY) * fraction
            val move = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), MotionEvent.ACTION_MOVE, cx, cy, 0)
            move.source = InputDevice.SOURCE_TOUCHSCREEN
            try {
                if (!bridge.inject(move)) return PrivilegedResult.Failed("滑动 ACTION_MOVE 失败")
            } finally {
                move.recycle()
            }
        }

        val remaining = (downTime + clampedDuration) - SystemClock.uptimeMillis()
        if (remaining > 0L) Thread.sleep(remaining)

        val up = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, endX, endY, 0)
        up.source = InputDevice.SOURCE_TOUCHSCREEN
        try {
            if (!bridge.inject(up)) return PrivilegedResult.Failed("滑动 ACTION_UP 失败")
        } finally {
            up.recycle()
        }
        return PrivilegedResult.Ok(Unit)
    }

    override fun injectKey(
        mode: KeyInjectMode,
        keyCode: Int,
        secondKeyCode: Int,
    ): PrivilegedResult<Unit> {
        val bridge = inputBridge ?: return PrivilegedResult.Unsupported("InputManager 按键注入接口不可用")
        if (keyCode !in 1..350) return PrivilegedResult.Failed("无效按键码：$keyCode")
        return when (mode) {
            KeyInjectMode.SINGLE -> sendKeyClick(bridge, keyCode)
            KeyInjectMode.LONG_PRESS -> sendKeyLongPress(bridge, keyCode)
            KeyInjectMode.DOUBLE_TAP -> {
                val first = sendKeyClick(bridge, keyCode)
                if (first !is PrivilegedResult.Ok) return first
                Thread.sleep(80L)
                sendKeyClick(bridge, keyCode)
            }
            KeyInjectMode.COMBO -> {
                if (secondKeyCode !in 1..350) return PrivilegedResult.Failed("组合键第二按键码无效：$secondKeyCode")
                val now = SystemClock.uptimeMillis()
                if (!bridge.inject(keyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode))) {
                    return PrivilegedResult.Failed("组合键主按键按下失败")
                }
                if (!bridge.inject(keyEvent(now, now, KeyEvent.ACTION_DOWN, secondKeyCode))) {
                    bridge.inject(keyEvent(now, SystemClock.uptimeMillis(), KeyEvent.ACTION_UP, keyCode))
                    return PrivilegedResult.Failed("组合键第二按键按下失败")
                }
                Thread.sleep(40L)
                val up = SystemClock.uptimeMillis()
                bridge.inject(keyEvent(now, up, KeyEvent.ACTION_UP, secondKeyCode))
                bridge.inject(keyEvent(now, up, KeyEvent.ACTION_UP, keyCode))
                PrivilegedResult.Ok(Unit)
            }
        }
    }

    private fun sendKeyClick(bridge: InputBridge, keyCode: Int): PrivilegedResult<Unit> {
        val now = SystemClock.uptimeMillis()
        if (!bridge.inject(keyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode))) {
            return PrivilegedResult.Failed("按键 ACTION_DOWN 失败")
        }
        val up = SystemClock.uptimeMillis()
        if (!bridge.inject(keyEvent(now, up, KeyEvent.ACTION_UP, keyCode))) {
            return PrivilegedResult.Failed("按键 ACTION_UP 失败")
        }
        return PrivilegedResult.Ok(Unit)
    }

    private fun sendKeyLongPress(bridge: InputBridge, keyCode: Int): PrivilegedResult<Unit> {
        val downTime = SystemClock.uptimeMillis()
        if (!bridge.inject(keyEvent(downTime, downTime, KeyEvent.ACTION_DOWN, keyCode))) {
            return PrivilegedResult.Failed("长按 ACTION_DOWN 失败")
        }
        Thread.sleep(500L)
        val repeat = keyEvent(
            downTime = downTime,
            eventTime = SystemClock.uptimeMillis(),
            action = KeyEvent.ACTION_DOWN,
            code = keyCode,
            repeat = 1,
            flags = KeyEvent.FLAG_LONG_PRESS,
        )
        bridge.inject(repeat)
        val up = keyEvent(downTime, SystemClock.uptimeMillis(), KeyEvent.ACTION_UP, keyCode)
        if (!bridge.inject(up)) return PrivilegedResult.Failed("长按 ACTION_UP 失败")
        return PrivilegedResult.Ok(Unit)
    }

    private fun keyEvent(
        downTime: Long,
        eventTime: Long,
        action: Int,
        code: Int,
        repeat: Int = 0,
        flags: Int = 0,
    ): KeyEvent = KeyEvent(
        downTime,
        eventTime,
        action,
        code,
        repeat,
        0,
        KeyCharacterMap.VIRTUAL_KEYBOARD,
        0,
        flags,
        InputDevice.SOURCE_KEYBOARD,
    )

    // ── Screen capture ────────────────────────────────────────────────────

    override fun captureScreen(
        format: CaptureFormat,
        region: CaptureRegion?,
    ): PrivilegedResult<CapturedFrame> = when (val outcome = captureScreenV2(
        PrivilegedProtocol.CaptureRequest(format, region, scaleDiv = 1, maxAgeMs = 0L),
        allowStream = false,
    )) {
        is PrivilegedResult.Ok -> when (val value = outcome.value) {
            is CaptureOutcome.Inline -> PrivilegedResult.Ok(value.frame)
            is CaptureOutcome.Stream -> PrivilegedResult.Failed("旧截屏接口不应返回共享内存帧")
        }
        is PrivilegedResult.Unsupported -> outcome
        is PrivilegedResult.Failed -> outcome
    }

    override fun captureScreenV2(request: PrivilegedProtocol.CaptureRequest): PrivilegedResult<CaptureOutcome> =
        captureScreenV2(request, allowStream = true)

    override fun acquireFrameStream(filePath: String, slotDataCapacity: Int): PrivilegedResult<FrameStreamInfo> {
        return try {
            val file = File(filePath)
            if (!file.isFile) return PrivilegedResult.Failed("帧流文件不存在：$filePath")
            val writer = PrivilegedFrameStreamWriter.open(file)
            val info = writer.info
            if (info.slotDataCapacity != slotDataCapacity) {
                writer.close()
                return PrivilegedResult.Failed("帧流容量不匹配：${info.slotDataCapacity} != $slotDataCapacity")
            }
            synchronized(streamLock) {
                closeFrameStreamLocked(recycleCache = false)
                frameStreamWriter = writer
                frameStreamLastUseNs = clockNs()
                ensureStreamWatchdogLocked()
            }
            PrivilegedResult.Ok(info)
        } catch (error: Throwable) {
            PrivilegedResult.Failed("打开共享内存帧流失败：${error.message ?: error.javaClass.simpleName}")
        }
    }

    override fun releaseFrameStream(): PrivilegedResult<Unit> {
        synchronized(streamLock) { closeFrameStreamLocked(recycleCache = true) }
        return PrivilegedResult.Ok(Unit)
    }

    /** Test seam: whether a shared-memory ring writer is currently attached. */
    internal fun hasActiveFrameStream(): Boolean = frameStreamWriter != null

    private fun ensureStreamWatchdogLocked() {
        if (streamWatchdogRunning) return
        streamWatchdogRunning = true
        Thread({
            try {
                var running = true
                while (running) {
                    Thread.sleep(200L)
                    synchronized(streamLock) {
                        val writer = frameStreamWriter
                        if (writer == null) {
                            streamWatchdogRunning = false
                            running = false
                        } else if (clockNs() - frameStreamLastUseNs >= streamIdleTimeoutMs * 1_000_000L) {
                            closeFrameStreamLocked(recycleCache = true)
                            streamWatchdogRunning = false
                            running = false
                        }
                    }
                }
            } catch (_: InterruptedException) {
                synchronized(streamLock) { streamWatchdogRunning = false }
            }
        }, "flowglass-frame-stream-idle").apply {
            isDaemon = true
            start()
        }
    }

    private fun closeFrameStreamLocked(recycleCache: Boolean) {
        runCatching { frameStreamWriter?.close() }
        frameStreamWriter = null
        frameStreamLastUseNs = 0L
        if (recycleCache) {
            cachedBitmap?.let { bmp -> runCatching { if (!bmp.isRecycled) bmp.recycle() } }
            cachedBitmap = null
            cachedBitmapAtNs = 0L
        }
    }

    private fun captureScreenV2(
        request: PrivilegedProtocol.CaptureRequest,
        allowStream: Boolean,
    ): PrivilegedResult<CaptureOutcome> {
        if (request.scaleDiv !in setOf(1, 2, 4)) {
            return PrivilegedResult.Failed("非法降采样因子：${request.scaleDiv}")
        }
        val nowNs = clockNs()
        val cached = cachedBitmap
        val reuse = cached != null && !cached.isRecycled && request.maxAgeMs > 0L &&
            (nowNs - cachedBitmapAtNs) / 1_000_000L <= request.maxAgeMs
        var freshCaptured = false
        val source: Bitmap = if (reuse) {
            cached!!
        } else {
            val rawFresh = captureBitmapReflective()
                ?: return PrivilegedResult.Unsupported("当前系统隐藏截屏 API 不可用，已回退 Shell 截屏")
            val fresh = if (rawFresh.config == Bitmap.Config.HARDWARE) {
                val copy = rawFresh.copy(Bitmap.Config.ARGB_8888, false)
                    ?: return PrivilegedResult.Failed("截屏位图转 ARGB_8888 失败")
                rawFresh.recycle()
                copy
            } else {
                rawFresh
            }
            freshCaptured = true
            val old = cachedBitmap
            if (request.maxAgeMs > 0L) {
                cachedBitmap = fresh
                cachedBitmapAtNs = nowNs
            } else {
                cachedBitmap = null
                cachedBitmapAtNs = 0L
            }
            if (old != null && old !== fresh && !old.isRecycled) old.recycle()
            fresh
        }

        var cropped: Bitmap? = null
        var scaled: Bitmap? = null
        return try {
            val clamp = PrivilegedCaptureMath.clampRegion(request.region, source.width, source.height)
            cropped = if (clamp.left == 0 && clamp.top == 0 && clamp.width == source.width && clamp.height == source.height) {
                source
            } else {
                Bitmap.createBitmap(source, clamp.left, clamp.top, clamp.width, clamp.height)
            }
            val (targetW, targetH) = PrivilegedCaptureMath.scaledSize(cropped.width, cropped.height, request.scaleDiv)
            scaled = if (request.scaleDiv == 1 || (targetW == cropped.width && targetH == cropped.height)) {
                cropped
            } else {
                Bitmap.createScaledBitmap(cropped, targetW, targetH, false)
            }
            val out = scaled
            val bytes = when (request.format) {
                CaptureFormat.PNG -> {
                    val baos = ByteArrayOutputStream()
                    if (!out.compress(Bitmap.CompressFormat.PNG, 100, baos)) {
                        return PrivilegedResult.Failed("PNG 编码失败")
                    }
                    baos.toByteArray()
                }
                CaptureFormat.RAW_RGBA -> {
                    val buf = ByteBuffer.allocate(out.width * out.height * 4)
                    out.copyPixelsToBuffer(buf)
                    buf.array()
                }
                CaptureFormat.RAW_GRAY -> {
                    val pixels = IntArray(out.width * out.height)
                    out.getPixels(pixels, 0, out.width, 0, 0, out.width, out.height)
                    PrivilegedCaptureMath.argbToGray(pixels)
                }
            }
            val frame = CapturedFrame(
                width = out.width,
                height = out.height,
                format = request.format,
                bytes = bytes,
                offsetX = clamp.left,
                offsetY = clamp.top,
                scaleDiv = request.scaleDiv,
            )
            if (allowStream && request.format.isRaw) {
                val noteResult = synchronized(streamLock) {
                    val writer = frameStreamWriter
                    if (writer == null) {
                        null
                    } else {
                        try {
                            frameStreamLastUseNs = clockNs()
                            PrivilegedResult.Ok(writer.write(frame, streamSeq.getAndIncrement()))
                        } catch (error: Throwable) {
                            closeFrameStreamLocked(recycleCache = false)
                            PrivilegedResult.Failed("共享内存帧流写入失败：${error.message ?: error.javaClass.simpleName}")
                        }
                    }
                }
                if (noteResult != null) {
                    return when (noteResult) {
                        is PrivilegedResult.Ok -> PrivilegedResult.Ok(CaptureOutcome.Stream(noteResult.value))
                        is PrivilegedResult.Failed -> noteResult
                        is PrivilegedResult.Unsupported -> noteResult
                    }
                }
            }
            PrivilegedResult.Ok(CaptureOutcome.Inline(frame))
        } catch (error: Throwable) {
            PrivilegedResult.Failed("内存截屏异常：${error.message ?: error.javaClass.simpleName}")
        } finally {
            if (scaled != null && scaled !== cropped && scaled !== source && !scaled.isRecycled) scaled.recycle()
            if (cropped != null && cropped !== source && !cropped.isRecycled) cropped.recycle()
            if (freshCaptured && request.maxAgeMs <= 0L && !source.isRecycled) source.recycle()
        }
    }

    private fun hasCaptureSupport(): Boolean {
        if (Build.VERSION.SDK_INT >= 34) {
            if (runCatching { Class.forName("android.window.ScreenCapture") }.isSuccess) return true
        }
        return runCatching { Class.forName("android.view.SurfaceControl") }.isSuccess
    }

    private fun captureBitmapReflective(): Bitmap? {
        // Strategy 1 (API 34+): IWindowManager.captureDisplay(DEFAULT_DISPLAY, args, syncListener)
        // Works without DisplayControl physical display token on Android 14/15/16/17.
        if (Build.VERSION.SDK_INT >= 34) {
            captureViaWindowManager34()?.let { return it }
            captureViaScreenCapture34()?.let { return it }
        }
        // Strategy 2 (API 30-33): SurfaceControl.captureDisplay(DisplayCaptureArgs)
        if (Build.VERSION.SDK_INT in 30..33) {
            captureViaSurfaceControl31()?.let { return it }
        }
        // Strategy 3 (API 26-30): SurfaceControl.screenshot(...)
        return captureViaLegacySurfaceControl()
    }

    private fun captureViaWindowManager34(): Bitmap? = runCatching {
        val wm = windowService ?: return null
        val screenCapture = Class.forName("android.window.ScreenCapture")
        val syncListener = screenCapture.getMethod("createSyncCaptureListener").invoke(null) ?: return null
        val captureMethod = wm.javaClass.methods.firstOrNull { m ->
            m.name == "captureDisplay" && m.parameterTypes.size == 3 &&
                m.parameterTypes[0] == Int::class.javaPrimitiveType
        } ?: return null
        captureMethod.invoke(wm, Display.DEFAULT_DISPLAY, null, syncListener)
        val buffer = syncListener.javaClass.getMethod("getBuffer").invoke(syncListener) ?: return null
        buffer.javaClass.getMethod("asBitmap").invoke(buffer) as? Bitmap
    }.getOrNull()

    private fun captureViaScreenCapture34(): Bitmap? = runCatching {
        val token = getInternalDisplayToken() ?: return null
        val screenCapture = Class.forName("android.window.ScreenCapture")
        val argsBuilderClass = Class.forName("android.window.ScreenCapture\$DisplayCaptureArgs\$Builder")
        val builder = argsBuilderClass.getConstructor(IBinder::class.java).newInstance(token)
        val args = argsBuilderClass.getMethod("build").invoke(builder)
        val argsClass = Class.forName("android.window.ScreenCapture\$DisplayCaptureArgs")
        val buffer = screenCapture.getMethod("captureDisplay", argsClass).invoke(null, args) ?: return null
        buffer.javaClass.getMethod("asBitmap").invoke(buffer) as? Bitmap
    }.getOrNull()

    private fun captureViaSurfaceControl31(): Bitmap? = runCatching {
        val token = getInternalDisplayToken() ?: return null
        val sc = Class.forName("android.view.SurfaceControl")
        val argsBuilderClass = Class.forName("android.view.SurfaceControl\$DisplayCaptureArgs\$Builder")
        val builder = argsBuilderClass.getConstructor(IBinder::class.java).newInstance(token)
        val args = argsBuilderClass.getMethod("build").invoke(builder)
        val argsClass = Class.forName("android.view.SurfaceControl\$DisplayCaptureArgs")
        val buffer = sc.getMethod("captureDisplay", argsClass).invoke(null, args) ?: return null
        buffer.javaClass.getMethod("asBitmap").invoke(buffer) as? Bitmap
    }.getOrNull()

    private fun captureViaLegacySurfaceControl(): Bitmap? = runCatching {
        val sc = Class.forName("android.view.SurfaceControl")
        val (w, h) = displayDimensions() ?: return null
        // API 28-30: screenshot(Rect sourceCrop, int width, int height, int rotation)
        runCatching {
            val m = sc.getMethod(
                "screenshot",
                Rect::class.java,
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
            )
            m.invoke(null, Rect(), w, h, 0) as? Bitmap
        }.getOrNull()?.let { return it }
        // API 26-27: screenshot(int width, int height)
        runCatching {
            val m = sc.getMethod("screenshot", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
            m.invoke(null, w, h) as? Bitmap
        }.getOrNull()
    }.getOrNull()

    private fun getInternalDisplayToken(): IBinder? = runCatching {
        val sc = Class.forName("android.view.SurfaceControl")
        runCatching { sc.getMethod("getInternalDisplayToken").invoke(null) as? IBinder }.getOrNull()
            ?: runCatching {
                val ids = sc.getMethod("getPhysicalDisplayIds").invoke(null) as? LongArray
                if (ids != null && ids.isNotEmpty()) {
                    sc.getMethod("getPhysicalDisplayToken", Long::class.javaPrimitiveType)
                        .invoke(null, ids[0]) as? IBinder
                } else {
                    null
                }
            }.getOrNull()
            ?: runCatching {
                sc.getMethod("getBuiltInDisplay", Int::class.javaPrimitiveType).invoke(null, 0) as? IBinder
            }.getOrNull()
    }.getOrNull()

    private fun displayDimensions(): Pair<Int, Int>? = runCatching {
        val dmgClass = Class.forName("android.hardware.display.DisplayManagerGlobal")
        val dmg = dmgClass.getMethod("getInstance").invoke(null) ?: return null
        val info = dmgClass.getMethod("getDisplayInfo", Int::class.javaPrimitiveType)
            .invoke(dmg, Display.DEFAULT_DISPLAY) ?: return null
        val w = info.javaClass.getField("logicalWidth").getInt(info)
        val h = info.javaClass.getField("logicalHeight").getInt(info)
        if (w > 0 && h > 0) w to h else null
    }.getOrNull()

    // ── Clipboard ─────────────────────────────────────────────────────────

    override fun getClipboard(): PrivilegedResult<String?> {
        val svc = clipboardService ?: return PrivilegedResult.Unsupported("IClipboard 服务不可用")
        val methods = svc.javaClass.methods
            .filter { it.name == "getPrimaryClip" }
            .sortedBy { it.parameterTypes.size }
        var lastError: Throwable? = null
        for (method in methods) {
            val args = buildClipboardArgs(method.parameterTypes, clip = null) ?: continue
            try {
                val clip = method.invoke(svc, *args) as? ClipData
                val text = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString()
                return PrivilegedResult.Ok(text)
            } catch (error: Throwable) {
                lastError = error
            }
        }
        return PrivilegedResult.Unsupported(
            "IClipboard.getPrimaryClip 签名不匹配：${lastError?.cause?.message ?: lastError?.message ?: "无候选"}",
        )
    }

    override fun setClipboard(text: String): PrivilegedResult<Unit> {
        val svc = clipboardService ?: return PrivilegedResult.Unsupported("IClipboard 服务不可用")
        val clip = ClipData.newPlainText("流光输入", text)
        val methods = svc.javaClass.methods
            .filter { it.name == "setPrimaryClip" }
            .sortedBy { it.parameterTypes.size }
        var lastError: Throwable? = null
        for (method in methods) {
            val args = buildClipboardArgs(method.parameterTypes, clip = clip) ?: continue
            try {
                method.invoke(svc, *args)
                return PrivilegedResult.Ok(Unit)
            } catch (error: Throwable) {
                lastError = error
            }
        }
        return PrivilegedResult.Unsupported(
            "IClipboard.setPrimaryClip 签名不匹配：${lastError?.cause?.message ?: lastError?.message ?: "无候选"}",
        )
    }

    private fun buildClipboardArgs(types: Array<Class<*>>, clip: ClipData?): Array<Any?>? {
        var stringIndex = 0
        var intIndex = 0
        return Array(types.size) { idx ->
            when (types[idx]) {
                ClipData::class.java -> clip ?: return null
                String::class.java -> {
                    val v = if (stringIndex == 0) SHELL_PACKAGE else null
                    stringIndex++
                    v
                }
                Int::class.javaPrimitiveType, Int::class.javaObjectType -> {
                    // First int is userId (0), second int (API 34+) is deviceId (0 = DEVICE_ID_DEFAULT).
                    intIndex++
                    0
                }
                Boolean::class.javaPrimitiveType, Boolean::class.javaObjectType -> false
                else -> return null
            }
        }
    }

    // ── Top activity / foreground task ────────────────────────────────────

    override fun getTopActivity(): PrivilegedResult<TopActivityInfo?> {
        queryFocusedRootTask()?.let { return PrivilegedResult.Ok(it) }
        queryTopRunningTask(activityTaskService)?.let { return PrivilegedResult.Ok(it) }
        queryTopRunningTask(activityService)?.let { return PrivilegedResult.Ok(it) }
        if (activityTaskService == null && activityService == null) {
            return PrivilegedResult.Unsupported("IActivityTaskManager / IActivityManager 不可用")
        }
        return PrivilegedResult.Unsupported("无法通过系统服务读取焦点任务")
    }

    private fun queryFocusedRootTask(): TopActivityInfo? = runCatching {
        val atm = activityTaskService ?: return null
        val method = atm.javaClass.methods.firstOrNull {
            (it.name == "getFocusedRootTaskInfo" || it.name == "getFocusedStackInfo") &&
                it.parameterTypes.isEmpty()
        } ?: return null
        val info = method.invoke(atm) ?: return null
        extractTaskComponent(info)
    }.getOrNull()

    private fun queryTopRunningTask(service: Any?): TopActivityInfo? = runCatching {
        if (service == null) return null
        val method = service.javaClass.methods.firstOrNull { m ->
            m.name == "getTasks" && m.parameterTypes.size == 1 &&
                m.parameterTypes[0] == Int::class.javaPrimitiveType
        } ?: return null
        val tasks = method.invoke(service, 1) as? List<*> ?: return null
        val first = tasks.firstOrNull() ?: return null
        extractTaskComponent(first)
    }.getOrNull()

    private fun extractTaskComponent(taskInfo: Any): TopActivityInfo? {
        val component = readField(taskInfo, "topActivity") as? ComponentName
            ?: readField(taskInfo, "realActivity") as? ComponentName
            ?: return null
        val userId = (readField(taskInfo, "userId") as? Int) ?: 0
        val pkg = component.packageName.orEmpty()
        if (pkg.isBlank()) return null
        return TopActivityInfo(pkg, component.className.orEmpty(), userId)
    }

    private fun readField(target: Any, name: String): Any? {
        var cls: Class<*>? = target.javaClass
        while (cls != null) {
            try {
                val f = cls.getDeclaredField(name)
                f.isAccessible = true
                return f.get(target)
            } catch (_: NoSuchFieldException) {
                cls = cls.superclass
            }
        }
        return null
    }

    // ── Force-stop (regular apps only) ───────────────────────────────────

    override fun forceStopPackage(packageName: String, userId: Int): PrivilegedResult<Unit> {
        if (packageName.length > 200 || !PACKAGE_PATTERN.matches(packageName) || userId !in 0..999_999) {
            return PrivilegedResult.Failed("参数非法：应用包名或 userId 不合法")
        }
        if (packageName in RESERVED_FORCE_STOP_PACKAGES) {
            return PrivilegedResult.Failed("不允许强制停止系统组件或本应用：$packageName")
        }
        val service = activityService ?: return PrivilegedResult.Unsupported("IActivityManager 服务不可用")
        var lastError: Throwable? = null
        val methods = service.javaClass.methods
            .filter { it.name == "forceStopPackage" }
            .sortedByDescending { it.parameterTypes.size }
        for (method in methods) {
            val args: Array<Any?> = when {
                method.parameterTypes.size == 2 &&
                    method.parameterTypes[0] == String::class.java &&
                    (method.parameterTypes[1] == Int::class.javaPrimitiveType ||
                        method.parameterTypes[1] == Int::class.javaObjectType) -> arrayOf(packageName, userId)
                method.parameterTypes.size == 1 &&
                    method.parameterTypes[0] == String::class.java && userId == 0 -> arrayOf(packageName)
                else -> continue
            }
            try {
                method.invoke(service, *args)
                return PrivilegedResult.Ok(Unit)
            } catch (error: Throwable) {
                lastError = error.cause ?: error
            }
        }
        return if (lastError != null) {
            PrivilegedResult.Failed("forceStopPackage 调用失败：${lastError.message ?: lastError.javaClass.simpleName}")
        } else {
            PrivilegedResult.Unsupported("IActivityManager 缺少 forceStopPackage 签名")
        }
    }

    // ── Reflection helpers ────────────────────────────────────────────────

    private class InputBridge(
        private val instance: Any,
        private val injectMethod: Method,
    ) {
        fun inject(event: InputEvent): Boolean =
            runCatching {
                injectMethod.invoke(instance, event, INJECT_INPUT_EVENT_MODE_WAIT_FOR_FINISH) as? Boolean ?: false
            }.getOrDefault(false)
    }

    private fun resolveInputBridge(): InputBridge? {
        val candidates = listOf(
            "android.hardware.input.InputManagerGlobal",
            "android.hardware.input.InputManager",
        )
        for (className in candidates) {
            val bridge = runCatching {
                val cls = Class.forName(className)
                val instance = cls.getMethod("getInstance").invoke(null) ?: return@runCatching null
                val method = cls.getMethod(
                    "injectInputEvent",
                    InputEvent::class.java,
                    Int::class.javaPrimitiveType,
                )
                InputBridge(instance, method)
            }.getOrNull()
            if (bridge != null) return bridge
        }
        return null
    }

    private fun resolveInterface(serviceName: String, stubClassName: String): Any? = runCatching {
        val binder = serviceManagerGet?.invoke(null, serviceName) as? IBinder ?: return null
        val stub = Class.forName(stubClassName)
        stub.getMethod("asInterface", IBinder::class.java).invoke(null, binder)
    }.getOrNull()

    private companion object {
        const val INJECT_INPUT_EVENT_MODE_WAIT_FOR_FINISH = 2
        const val SHELL_PACKAGE = "com.android.shell"
        const val DEFAULT_STREAM_IDLE_MS = 5_000L
        val PACKAGE_PATTERN = Regex("[A-Za-z][A-Za-z0-9_]*(?:\\\\.[A-Za-z0-9_]+)*")
        val RESERVED_FORCE_STOP_PACKAGES = setOf("android", "com.android.systemui", "com.flowglass.demo")
    }
}

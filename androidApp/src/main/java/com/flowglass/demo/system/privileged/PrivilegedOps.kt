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
import java.lang.reflect.Method
import java.nio.ByteBuffer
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
internal class PrivilegedOps : PrivilegedOpsDelegate {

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
        if (hasCaptureSupport()) caps = caps or PrivilegedCapability.CAPTURE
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
    ): PrivilegedResult<CapturedFrame> {
        val captured = captureBitmapReflective()
            ?: return PrivilegedResult.Unsupported("当前系统隐藏截屏 API 不可用，已回退 Shell 截屏")
        var software: Bitmap? = null
        var finalBitmap: Bitmap? = null
        return try {
            software = if (captured.config == Bitmap.Config.ARGB_8888 && !isHardware(captured)) {
                captured
            } else {
                captured.copy(Bitmap.Config.ARGB_8888, false)
                    ?: return PrivilegedResult.Failed("截屏位图转 ARGB_8888 失败")
            }
            if (software !== captured) {
                captured.recycle()
            }
            finalBitmap = cropBitmap(software, region)
            if (finalBitmap !== software) {
                software.recycle()
            }
            val w = finalBitmap.width
            val h = finalBitmap.height
            val bytes = when (format) {
                CaptureFormat.PNG -> {
                    val out = ByteArrayOutputStream()
                    if (!finalBitmap.compress(Bitmap.CompressFormat.PNG, 100, out)) {
                        return PrivilegedResult.Failed("PNG 编码失败")
                    }
                    out.toByteArray()
                }
                CaptureFormat.RAW_RGBA -> {
                    val buf = ByteBuffer.allocate(w * h * 4)
                    finalBitmap.copyPixelsToBuffer(buf)
                    buf.array()
                }
            }
            PrivilegedResult.Ok(CapturedFrame(w, h, format, bytes))
        } catch (error: Throwable) {
            PrivilegedResult.Failed("内存截屏异常：${error.message ?: error.javaClass.simpleName}")
        } finally {
            if (finalBitmap != null && !finalBitmap.isRecycled) finalBitmap.recycle()
            if (software != null && software !== finalBitmap && !software.isRecycled) software.recycle()
            if (!captured.isRecycled && captured !== software && captured !== finalBitmap) captured.recycle()
        }
    }

    private fun isHardware(bitmap: Bitmap): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && bitmap.config == Bitmap.Config.HARDWARE

    private fun cropBitmap(source: Bitmap, region: CaptureRegion?): Bitmap {
        if (region == null) return source
        val l = region.left.coerceIn(0, source.width - 1)
        val t = region.top.coerceIn(0, source.height - 1)
        val r = region.right.coerceIn(l, source.width - 1)
        val b = region.bottom.coerceIn(t, source.height - 1)
        val w = (r - l + 1).coerceAtLeast(1)
        val h = (b - t + 1).coerceAtLeast(1)
        if (l == 0 && t == 0 && w == source.width && h == source.height) return source
        return Bitmap.createBitmap(source, l, t, w, h)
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
    }
}

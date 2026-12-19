package com.flowglass.demo.system.privileged

/** Bitmask of fast-path capabilities reported by a privileged backend. */
internal object PrivilegedCapability {
    const val INPUT: Int = 1 shl 0
    const val CAPTURE: Int = 1 shl 1
    const val CLIPBOARD: Int = 1 shl 2
    const val TOP_ACTIVITY: Int = 1 shl 3
    const val FRAME_STREAM: Int = 1 shl 4
    const val REGION_CAPTURE: Int = 1 shl 5

    fun describe(mask: Int): String {
        val items = buildList {
            if (mask and INPUT != 0) add("输入注入")
            if (mask and CAPTURE != 0) add("内存截屏")
            if (mask and REGION_CAPTURE != 0) add("区域直出")
            if (mask and FRAME_STREAM != 0) add("共享内存帧流")
            if (mask and CLIPBOARD != 0) add("后台剪贴板")
            if (mask and TOP_ACTIVITY != 0) add("前台查询")
        }
        return if (items.isEmpty()) "无可用快通道" else items.joinToString("、")
    }
}

internal enum class CaptureFormat(val wireCode: Int) {
    PNG(1),
    RAW_RGBA(2),
    RAW_GRAY(3),
    ;

    val isRaw: Boolean get() = this != PNG

    companion object {
        fun fromWireCode(code: Int): CaptureFormat? = entries.firstOrNull { it.wireCode == code }
    }
}

internal data class CaptureRegion(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
)

internal data class CaptureSpec(
    val format: CaptureFormat = CaptureFormat.PNG,
    val region: CaptureRegion? = null,
    val scaleDiv: Int = 1,
    val maxAgeMs: Long = 0L,
)

internal enum class KeyInjectMode(val wireCode: Int) {
    SINGLE(0),
    LONG_PRESS(1),
    DOUBLE_TAP(2),
    COMBO(3),
    ;

    companion object {
        fun fromWireCode(code: Int): KeyInjectMode? = entries.firstOrNull { it.wireCode == code }

        fun fromParam(raw: String): KeyInjectMode = when (raw.trim().lowercase()) {
            "long_press" -> LONG_PRESS
            "double_tap" -> DOUBLE_TAP
            "combo" -> COMBO
            else -> SINGLE
        }
    }
}

internal data class DaemonInfo(
    val pid: Int,
    val uid: Int,
    val sdkInt: Int,
    val protocolVersion: Int,
    val capabilities: Int,
)

internal data class CapturedFrame(
    val width: Int,
    val height: Int,
    val format: CaptureFormat,
    val bytes: ByteArray,
    val offsetX: Int = 0,
    val offsetY: Int = 0,
    val scaleDiv: Int = 1,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is CapturedFrame) return false
        return width == other.width &&
            height == other.height &&
            format == other.format &&
            offsetX == other.offsetX &&
            offsetY == other.offsetY &&
            scaleDiv == other.scaleDiv &&
            bytes.contentEquals(other.bytes)
    }

    override fun hashCode(): Int {
        var result = width
        result = 31 * result + height
        result = 31 * result + format.hashCode()
        result = 31 * result + offsetX
        result = 31 * result + offsetY
        result = 31 * result + scaleDiv
        result = 31 * result + bytes.contentHashCode()
        return result
    }
}

/** Tiny pipe notification sent when the frame bytes live in the shared-memory ring. */
internal data class CaptureNotification(
    val seq: Long,
    val slotIndex: Int,
    val width: Int,
    val height: Int,
    val format: CaptureFormat,
    val byteLen: Int,
    val metaCrc: Int,
)

/** Daemon response for `CAPTURE_SCREEN`: inline payload or shared-memory slot reference. */
internal sealed class CaptureOutcome {
    data class Inline(val frame: CapturedFrame) : CaptureOutcome()
    data class Stream(val notification: CaptureNotification) : CaptureOutcome()
}

internal data class TopActivityInfo(
    val packageName: String,
    val activityClass: String,
    val userId: Int,
)

internal sealed class PrivilegedResult<out T> {
    data class Ok<T>(val value: T) : PrivilegedResult<T>()

    /**
     * The privileged process is healthy, but this specific hidden API is unavailable on the
     * current ROM/SDK. Callers should fall back without tripping the daemon circuit breaker.
     */
    data class Unsupported(val reason: String) : PrivilegedResult<Nothing>()

    /** Transport, authorization, timeout, or process failure. */
    data class Failed(val reason: String) : PrivilegedResult<Nothing>()

    val valueOrNull: T?
        get() = (this as? Ok)?.value
}

/**
 * Transport-agnostic privileged operation contract.
 *
 * Phase 1 implements this over an `app_process` Root daemon ([AppProcessPrivilegedClient]); a
 * follow-up Shizuku PR can back the exact same interface with a Shizuku `UserService` delegating
 * to [PrivilegedOps].
 */
internal interface PrivilegedBackend {
    suspend fun ping(
        forceRetry: Boolean = false,
        timeoutMs: Long = 4_000L,
    ): PrivilegedResult<DaemonInfo>

    suspend fun captureScreen(
        format: CaptureFormat = CaptureFormat.PNG,
        region: CaptureRegion? = null,
        timeoutMs: Long = 6_000L,
    ): PrivilegedResult<CapturedFrame>

    /** Extended capture contract (region pushdown, scale factor, recent-frame cache). */
    suspend fun captureScreen(
        spec: CaptureSpec,
        timeoutMs: Long = 6_000L,
    ): PrivilegedResult<CapturedFrame> = captureScreen(spec.format, spec.region, timeoutMs)

    suspend fun tap(
        x: Float,
        y: Float,
        durationMs: Long = 50L,
        timeoutMs: Long = 8_000L,
    ): PrivilegedResult<Unit>

    suspend fun swipe(
        startX: Float,
        startY: Float,
        endX: Float,
        endY: Float,
        durationMs: Long = 300L,
        timeoutMs: Long = 12_000L,
    ): PrivilegedResult<Unit>

    suspend fun injectKey(
        mode: KeyInjectMode,
        keyCode: Int,
        secondKeyCode: Int = 0,
        timeoutMs: Long = 6_000L,
    ): PrivilegedResult<Unit>

    suspend fun getClipboard(timeoutMs: Long = 3_000L): PrivilegedResult<String?>

    suspend fun setClipboard(text: String, timeoutMs: Long = 3_000L): PrivilegedResult<Unit>

    suspend fun getTopActivity(timeoutMs: Long = 3_000L): PrivilegedResult<TopActivityInfo?>

    /** Stops a regular app package; reserved system packages are rejected by both client and server. */
    suspend fun forceStopPackage(
        packageName: String,
        userId: Int = 0,
        timeoutMs: Long = 6_000L,
    ): PrivilegedResult<Unit> = PrivilegedResult.Unsupported("当前特权后端不支持强制停止应用")

    suspend fun close()
}

/** Synchronous execution contract run inside the privileged process (Root daemon or Shizuku). */
internal interface PrivilegedOpsDelegate {
    fun ping(): DaemonInfo
    fun captureScreen(format: CaptureFormat, region: CaptureRegion?): PrivilegedResult<CapturedFrame>
    fun tap(x: Float, y: Float, durationMs: Long): PrivilegedResult<Unit>
    fun swipe(startX: Float, startY: Float, endX: Float, endY: Float, durationMs: Long): PrivilegedResult<Unit>
    fun injectKey(mode: KeyInjectMode, keyCode: Int, secondKeyCode: Int): PrivilegedResult<Unit>
    fun getClipboard(): PrivilegedResult<String?>
    fun setClipboard(text: String): PrivilegedResult<Unit>
    fun getTopActivity(): PrivilegedResult<TopActivityInfo?>

    fun forceStopPackage(packageName: String, userId: Int): PrivilegedResult<Unit> =
        PrivilegedResult.Unsupported("当前特权进程不支持强制停止应用")

    /** v2 capture with region/scale/maxAge; default adapts legacy test fakes. */
    fun captureScreenV2(request: PrivilegedProtocol.CaptureRequest): PrivilegedResult<CaptureOutcome> =
        when (val legacy = captureScreen(request.format, request.region)) {
            is PrivilegedResult.Ok -> PrivilegedResult.Ok(CaptureOutcome.Inline(legacy.value))
            is PrivilegedResult.Unsupported -> legacy
            is PrivilegedResult.Failed -> legacy
        }

    /** Enables the dual-slot shared-memory ring channel for RAW captures. */
    fun acquireFrameStream(filePath: String, slotDataCapacity: Int): PrivilegedResult<FrameStreamInfo> =
        PrivilegedResult.Unsupported("当前特权进程不支持共享内存帧流")

    fun releaseFrameStream(): PrivilegedResult<Unit> = PrivilegedResult.Ok(Unit)
}

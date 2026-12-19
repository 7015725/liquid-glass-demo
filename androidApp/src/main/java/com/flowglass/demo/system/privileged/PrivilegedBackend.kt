package com.flowglass.demo.system.privileged

/** Bitmask of fast-path capabilities reported by a privileged backend. */
internal object PrivilegedCapability {
    const val INPUT: Int = 1 shl 0
    const val CAPTURE: Int = 1 shl 1
    const val CLIPBOARD: Int = 1 shl 2
    const val TOP_ACTIVITY: Int = 1 shl 3

    fun describe(mask: Int): String {
        val items = buildList {
            if (mask and INPUT != 0) add("输入注入")
            if (mask and CAPTURE != 0) add("内存截屏")
            if (mask and CLIPBOARD != 0) add("后台剪贴板")
            if (mask and TOP_ACTIVITY != 0) add("前台查询")
        }
        return if (items.isEmpty()) "无可用快通道" else items.joinToString("、")
    }
}

internal enum class CaptureFormat(val wireCode: Int) {
    PNG(1),
    RAW_RGBA(2),
    ;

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
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is CapturedFrame) return false
        return width == other.width &&
            height == other.height &&
            format == other.format &&
            bytes.contentEquals(other.bytes)
    }

    override fun hashCode(): Int {
        var result = width
        result = 31 * result + height
        result = 31 * result + format.hashCode()
        result = 31 * result + bytes.contentHashCode()
        return result
    }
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
}

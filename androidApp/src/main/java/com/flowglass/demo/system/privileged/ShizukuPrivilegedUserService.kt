package com.flowglass.demo.system.privileged

import android.content.Context
import android.os.ParcelFileDescriptor
import androidx.annotation.Keep
import java.io.DataOutputStream

/**
 * Shizuku UserService entry running inside a separate dex process with shell (uid 2000) or root
 * privileges. All operations delegate to [PrivilegedOps]; large capture frames flow through a pipe
 * [ParcelFileDescriptor] so Binder transactions stay far below the 1 MB limit.
 */
internal class ShizukuPrivilegedUserService : IPrivilegedUserService.Stub {
    private val ops = PrivilegedOps()

    constructor() : super()

    @Keep
    constructor(@Suppress("UNUSED_PARAMETER") context: Context) : super()

    override fun destroy() {
        runCatching { ops.releaseFrameStream() }
        System.exit(0)
    }

    override fun ping(): String = ShizukuWire.encodeDaemonInfo(ops.ping())

    override fun captureScreen(
        formatWire: Int,
        hasRegion: Int,
        left: Int,
        top: Int,
        right: Int,
        bottom: Int,
        scaleDiv: Int,
        maxAgeMs: Int,
    ): ParcelFileDescriptor {
        val format = CaptureFormat.fromWireCode(formatWire)
        val pipe = ParcelFileDescriptor.createPipe()
        val region = if (hasRegion != 0) CaptureRegion(left, top, right, bottom) else null
        val result: PrivilegedResult<CaptureOutcome> = if (format == null) {
            PrivilegedResult.Failed("未知截屏格式编码：$formatWire")
        } else {
            try {
                ops.captureScreenV2(
                    PrivilegedProtocol.CaptureRequest(
                        format = format,
                        region = region,
                        scaleDiv = if (scaleDiv in setOf(1, 2, 4)) scaleDiv else 1,
                        maxAgeMs = maxAgeMs.toLong().coerceAtLeast(0L),
                    ),
                )
            } catch (error: Throwable) {
                PrivilegedResult.Failed("Shizuku 截屏异常：${error.message ?: error.javaClass.simpleName}")
            }
        }
        Thread({
            try {
                DataOutputStream(ParcelFileDescriptor.AutoCloseOutputStream(pipe[1])).use { out ->
                    when (result) {
                        is PrivilegedResult.Ok -> when (val outcome = result.value) {
                            is CaptureOutcome.Inline -> ShizukuWire.encodeCaptureSuccess(out, outcome.frame)
                            is CaptureOutcome.Stream -> ShizukuWire.encodeCaptureError(
                                out,
                                unsupported = false,
                                message = "Shizuku 通道未启用共享内存帧流",
                            )
                        }
                        is PrivilegedResult.Unsupported -> ShizukuWire.encodeCaptureError(
                            out,
                            unsupported = true,
                            message = result.reason,
                        )
                        is PrivilegedResult.Failed -> ShizukuWire.encodeCaptureError(
                            out,
                            unsupported = false,
                            message = result.reason,
                        )
                    }
                }
            } catch (_: Throwable) {
                runCatching { pipe[1].close() }
            }
        }, "flowglass-shizuku-capture").apply {
            isDaemon = true
            start()
        }
        return pipe[0]
    }

    override fun tap(x: Float, y: Float, durationMs: Long) {
        requireOk(ops.tap(x, y, durationMs))
    }

    override fun swipe(startX: Float, startY: Float, endX: Float, endY: Float, durationMs: Long) {
        requireOk(ops.swipe(startX, startY, endX, endY, durationMs))
    }

    override fun injectKey(modeWire: Int, keyCode: Int, secondKeyCode: Int) {
        val mode = KeyInjectMode.fromWireCode(modeWire)
            ?: throw IllegalArgumentException("未知按键注入模式：$modeWire")
        requireOk(ops.injectKey(mode, keyCode, secondKeyCode))
    }

    override fun getClipboard(): String? = requireOk(ops.getClipboard())

    override fun setClipboard(text: String) {
        requireOk(ops.setClipboard(text))
    }

    override fun getTopActivity(): String? =
        ShizukuWire.encodeTopActivity(requireOk(ops.getTopActivity()))

    override fun forceStopPackage(packageName: String, userId: Int): Boolean {
        requireOk(ops.forceStopPackage(packageName, userId))
        return true
    }

    private fun <T> requireOk(result: PrivilegedResult<T>): T = when (result) {
        is PrivilegedResult.Ok -> result.value
        is PrivilegedResult.Unsupported -> throw UnsupportedOperationException(result.reason)
        is PrivilegedResult.Failed -> throw IllegalStateException(result.reason)
    }
}

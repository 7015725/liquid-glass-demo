package com.flowglass.demo.system.privileged

import android.os.Looper
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.EOFException
import java.io.FileDescriptor
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import kotlin.system.exitProcess

/**
 * Entry point executed via `app_process` under Root (`su`).
 *
 * The raw stdout file descriptor is captured for binary RPC frames and [System.out] is redirected
 * to [System.err] so framework log calls cannot corrupt the wire stream. When the parent app
 * process exits or closes stdin, the loop receives EOF and terminates immediately.
 */
object PrivilegedDaemonMain {
    @JvmStatic
    fun main(args: Array<String>) {
        val rawIn = BufferedInputStream(FileInputStream(FileDescriptor.`in`), 64 * 1024)
        val rawOut = BufferedOutputStream(FileOutputStream(FileDescriptor.out), 64 * 1024)
        System.setOut(System.err)

        runCatching {
            if (Looper.getMainLooper() == null) {
                @Suppress("DEPRECATION")
                Looper.prepareMainLooper()
            }
        }

        val ops = PrivilegedOps()
        try {
            serve(rawIn, rawOut, ops)
        } catch (_: EOFException) {
            // Parent closed stdin -> normal shutdown.
        } catch (error: Throwable) {
            System.err.println("flowglass_daemon fatal: ${error.javaClass.simpleName}: ${error.message}")
            exitProcess(1)
        }
        exitProcess(0)
    }

    /** Pure stream loop shared with pure-JVM unit tests. */
    internal fun serve(
        input: InputStream,
        output: OutputStream,
        ops: PrivilegedOpsDelegate,
    ) {
        val readyPayload = PrivilegedProtocol.encodeDaemonInfo(ops.ping())
        PrivilegedProtocol.writeFrame(
            output,
            PrivilegedProtocol.Frame(
                op = PrivilegedProtocol.Op.READY,
                reqId = 0,
                status = PrivilegedProtocol.Status.OK,
                payload = readyPayload,
            ),
        )

        while (true) {
            val request = try {
                PrivilegedProtocol.readFrame(input)
            } catch (_: EOFException) {
                return
            }
            if (request.op == PrivilegedProtocol.Op.SHUTDOWN) {
                PrivilegedProtocol.writeFrame(
                    output,
                    PrivilegedProtocol.Frame(
                        op = PrivilegedProtocol.Op.SHUTDOWN,
                        reqId = request.reqId,
                        status = PrivilegedProtocol.Status.OK,
                    ),
                )
                return
            }
            val response = handleRequest(request, ops)
            PrivilegedProtocol.writeFrame(output, response)
        }
    }

    private fun handleRequest(
        request: PrivilegedProtocol.Frame,
        ops: PrivilegedOpsDelegate,
    ): PrivilegedProtocol.Frame = try {
        when (request.op) {
            PrivilegedProtocol.Op.PING -> okFrame(
                request,
                PrivilegedProtocol.encodeDaemonInfo(ops.ping()),
            )
            PrivilegedProtocol.Op.CAPTURE_SCREEN -> {
                val req = PrivilegedProtocol.decodeCaptureRequest(request.payload)
                resultFrame(request, ops.captureScreenV2(req)) { outcome ->
                    when (outcome) {
                        is CaptureOutcome.Inline -> PrivilegedProtocol.encodeCapturedFrame(outcome.frame)
                        is CaptureOutcome.Stream -> PrivilegedProtocol.encodeCaptureNotification(outcome.notification)
                    }
                }
            }
            PrivilegedProtocol.Op.STREAM_ACQUIRE -> {
                val req = PrivilegedProtocol.decodeStreamAcquireRequest(request.payload)
                resultFrame(request, ops.acquireFrameStream(req.filePath, req.slotDataCapacity)) {
                    PrivilegedProtocol.encodeFrameStreamInfo(it)
                }
            }
            PrivilegedProtocol.Op.STREAM_RELEASE -> {
                resultFrame(request, ops.releaseFrameStream()) {
                    PrivilegedProtocol.EMPTY_BYTES
                }
            }
            PrivilegedProtocol.Op.TAP -> {
                val req = PrivilegedProtocol.decodeTapRequest(request.payload)
                resultFrame(request, ops.tap(req.x, req.y, req.durationMs)) {
                    PrivilegedProtocol.EMPTY_BYTES
                }
            }
            PrivilegedProtocol.Op.SWIPE -> {
                val req = PrivilegedProtocol.decodeSwipeRequest(request.payload)
                resultFrame(request, ops.swipe(req.startX, req.startY, req.endX, req.endY, req.durationMs)) {
                    PrivilegedProtocol.EMPTY_BYTES
                }
            }
            PrivilegedProtocol.Op.INJECT_KEY -> {
                val req = PrivilegedProtocol.decodeInjectKeyRequest(request.payload)
                resultFrame(request, ops.injectKey(req.mode, req.keyCode, req.secondKeyCode)) {
                    PrivilegedProtocol.EMPTY_BYTES
                }
            }
            PrivilegedProtocol.Op.GET_CLIPBOARD -> {
                resultFrame(request, ops.getClipboard()) {
                    PrivilegedProtocol.encodeOptionalText(it)
                }
            }
            PrivilegedProtocol.Op.SET_CLIPBOARD -> {
                val text = PrivilegedProtocol.decodeText(request.payload)
                resultFrame(request, ops.setClipboard(text)) {
                    PrivilegedProtocol.EMPTY_BYTES
                }
            }
            PrivilegedProtocol.Op.GET_TOP_ACTIVITY -> {
                resultFrame(request, ops.getTopActivity()) {
                    PrivilegedProtocol.encodeTopActivity(it)
                }
            }
            else -> PrivilegedProtocol.Frame(
                op = request.op,
                reqId = request.reqId,
                status = PrivilegedProtocol.Status.UNSUPPORTED,
                payload = PrivilegedProtocol.encodeText("未知特权操作码：${request.op}"),
            )
        }
    } catch (error: Throwable) {
        PrivilegedProtocol.Frame(
            op = request.op,
            reqId = request.reqId,
            status = PrivilegedProtocol.Status.INTERNAL_ERROR,
            payload = PrivilegedProtocol.encodeText(error.message ?: error.javaClass.simpleName),
        )
    }

    private fun okFrame(request: PrivilegedProtocol.Frame, payload: ByteArray): PrivilegedProtocol.Frame =
        PrivilegedProtocol.Frame(
            op = request.op,
            reqId = request.reqId,
            status = PrivilegedProtocol.Status.OK,
            payload = payload,
        )

    private inline fun <T> resultFrame(
        request: PrivilegedProtocol.Frame,
        result: PrivilegedResult<T>,
        encode: (T) -> ByteArray,
    ): PrivilegedProtocol.Frame = when (result) {
        is PrivilegedResult.Ok -> okFrame(request, encode(result.value))
        is PrivilegedResult.Unsupported -> PrivilegedProtocol.Frame(
            op = request.op,
            reqId = request.reqId,
            status = PrivilegedProtocol.Status.UNSUPPORTED,
            payload = PrivilegedProtocol.encodeText(result.reason),
        )
        is PrivilegedResult.Failed -> PrivilegedProtocol.Frame(
            op = request.op,
            reqId = request.reqId,
            status = PrivilegedProtocol.Status.INTERNAL_ERROR,
            payload = PrivilegedProtocol.encodeText(result.reason),
        )
    }
}

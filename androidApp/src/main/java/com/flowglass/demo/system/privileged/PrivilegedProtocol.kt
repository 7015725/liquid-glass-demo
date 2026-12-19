package com.flowglass.demo.system.privileged

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets

/**
 * Pure JVM binary length-prefixed framing protocol between the Flowglass app process and the
 * `app_process` privileged daemon.
 *
 * Frame wire layout (20-byte big-endian header + payload):
 * - magic: 4 bytes (`0x46 0x47 0x50 0x44` = "FGPD")
 * - version: 2 bytes (`PROTOCOL_VERSION`)
 * - op: 2 bytes ([PrivilegedOp])
 * - reqId: 4 bytes (monotonically increasing request id; 0 for handshake)
 * - status: 2 bytes ([PrivilegedStatus]; 0 for requests)
 * - reserved: 2 bytes (0)
 * - payloadLen: 4 bytes (0..[MAX_PAYLOAD_BYTES])
 */
internal object PrivilegedProtocol {
    const val MAGIC: Int = 0x46475044 // "FGPD"
    const val PROTOCOL_VERSION: Short = 2
    const val HEADER_BYTES: Int = 20
    const val MAX_PAYLOAD_BYTES: Int = 32 * 1024 * 1024
    const val MAX_TEXT_BYTES: Int = 1 * 1024 * 1024
    const val MAX_HANDSHAKE_NOISE_BYTES: Int = 64 * 1024

    object Op {
        const val READY: Short = 0
        const val PING: Short = 1
        const val CAPTURE_SCREEN: Short = 2
        const val TAP: Short = 3
        const val SWIPE: Short = 4
        const val INJECT_KEY: Short = 5
        const val GET_CLIPBOARD: Short = 6
        const val SET_CLIPBOARD: Short = 7
        const val GET_TOP_ACTIVITY: Short = 8
        const val SHUTDOWN: Short = 9
        const val STREAM_ACQUIRE: Short = 10
        const val STREAM_RELEASE: Short = 11
    }

    object Status {
        const val OK: Short = 0
        const val UNSUPPORTED: Short = 1
        const val DENIED: Short = 2
        const val INVALID_ARGUMENT: Short = 3
        const val INTERNAL_ERROR: Short = 4
    }

    data class Frame(
        val op: Short,
        val reqId: Int,
        val status: Short = Status.OK,
        val payload: ByteArray = EMPTY_BYTES,
    ) {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is Frame) return false
            return op == other.op &&
                reqId == other.reqId &&
                status == other.status &&
                payload.contentEquals(other.payload)
        }

        override fun hashCode(): Int {
            var result = op.toInt()
            result = 31 * result + reqId
            result = 31 * result + status.toInt()
            result = 31 * result + payload.contentHashCode()
            return result
        }
    }

    val EMPTY_BYTES: ByteArray = ByteArray(0)

    fun writeFrame(output: OutputStream, frame: Frame) {
        if (frame.payload.size > MAX_PAYLOAD_BYTES) {
            throw IOException("特权协议帧超出上限：${frame.payload.size} 字节")
        }
        val out = DataOutputStream(output)
        out.writeInt(MAGIC)
        out.writeShort(PROTOCOL_VERSION.toInt())
        out.writeShort(frame.op.toInt())
        out.writeInt(frame.reqId)
        out.writeShort(frame.status.toInt())
        out.writeShort(0)
        out.writeInt(frame.payload.size)
        if (frame.payload.isNotEmpty()) {
            out.write(frame.payload)
        }
        out.flush()
    }

    fun readFrame(input: InputStream): Frame {
        val data = DataInputStream(input)
        val magic = data.readInt()
        if (magic != MAGIC) {
            throw IOException("特权协议魔数无效：0x${magic.toUInt().toString(16)}")
        }
        return readFrameAfterMagic(data)
    }

    /**
     * Reads the initial [Op.READY] frame while skipping any stray banner lines emitted by `su`
     * before `exec app_process` takes over stdout.
     */
    fun readHandshakeFrame(
        input: InputStream,
        maxNoiseBytes: Int = MAX_HANDSHAKE_NOISE_BYTES,
    ): Frame {
        var window = 0
        var seen = 0
        while (seen <= maxNoiseBytes + 4) {
            val b = input.read()
            if (b < 0) throw EOFException("特权守护进程在握手前退出")
            window = (window shl 8) or (b and 0xFF)
            seen++
            if (seen >= 4 && window == MAGIC) {
                val frame = readFrameAfterMagic(DataInputStream(input))
                if (frame.op != Op.READY) {
                    throw IOException("特权守护进程握手帧类型异常：op=${frame.op}")
                }
                return frame
            }
        }
        throw IOException("特权守护进程握手超时：未找到 FGPD 帧头")
    }

    private fun readFrameAfterMagic(data: DataInputStream): Frame {
        val version = data.readShort()
        if (version != PROTOCOL_VERSION) {
            throw IOException("特权协议版本不兼容：$version（期望 $PROTOCOL_VERSION）")
        }
        val op = data.readShort()
        val reqId = data.readInt()
        val status = data.readShort()
        data.readShort() // reserved
        val len = data.readInt()
        if (len < 0 || len > MAX_PAYLOAD_BYTES) {
            throw IOException("特权协议负载长度非法：$len")
        }
        val payload = if (len == 0) {
            EMPTY_BYTES
        } else {
            ByteArray(len).also { data.readFully(it) }
        }
        return Frame(op = op, reqId = reqId, status = status, payload = payload)
    }

    // ── Payload codecs ────────────────────────────────────────────────────

    fun encodeDaemonInfo(info: DaemonInfo): ByteArray = buildBytes {
        writeInt(info.pid)
        writeInt(info.uid)
        writeInt(info.sdkInt)
        writeInt(info.protocolVersion)
        writeInt(info.capabilities)
    }

    fun decodeDaemonInfo(payload: ByteArray): DaemonInfo = readBytes(payload) {
        DaemonInfo(
            pid = readInt(),
            uid = readInt(),
            sdkInt = readInt(),
            protocolVersion = readInt(),
            capabilities = readInt(),
        )
    }

    fun encodeCaptureRequest(format: CaptureFormat, region: CaptureRegion?): ByteArray =
        encodeCaptureRequest(CaptureRequest(format, region, scaleDiv = 1, maxAgeMs = 0L))

    fun encodeCaptureRequest(request: CaptureRequest): ByteArray = buildBytes {
        writeInt(request.format.wireCode)
        val region = request.region
        if (region == null) {
            writeBoolean(false)
        } else {
            writeBoolean(true)
            writeInt(region.left)
            writeInt(region.top)
            writeInt(region.right)
            writeInt(region.bottom)
        }
        val scaleDiv = if (request.scaleDiv in setOf(1, 2, 4)) request.scaleDiv else 1
        writeInt(scaleDiv)
        writeInt(request.maxAgeMs.coerceAtLeast(0L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
    }

    data class CaptureRequest(
        val format: CaptureFormat,
        val region: CaptureRegion?,
        val scaleDiv: Int = 1,
        val maxAgeMs: Long = 0L,
    )

    fun decodeCaptureRequest(payload: ByteArray): CaptureRequest = readBytes(payload) {
        val format = CaptureFormat.fromWireCode(readInt())
            ?: throw IOException("未知截屏格式编码")
        val hasRegion = readBoolean()
        val region = if (hasRegion) {
            CaptureRegion(readInt(), readInt(), readInt(), readInt())
        } else {
            null
        }
        val scaleDiv = readInt().also {
            if (it !in setOf(1, 2, 4)) throw IOException("非法降采样因子：$it")
        }
        val maxAgeMs = readInt().toLong().also {
            if (it < 0L) throw IOException("非法缓存时长：$it")
        }
        CaptureRequest(format, region, scaleDiv, maxAgeMs)
    }

    fun encodeCapturedFrame(frame: CapturedFrame): ByteArray = buildBytes {
        writeInt(frame.width)
        writeInt(frame.height)
        writeInt(frame.format.wireCode)
        writeInt(frame.bytes.size)
        write(frame.bytes)
    }

    fun decodeCapturedFrame(payload: ByteArray): CapturedFrame = readBytes(payload) {
        val width = readInt()
        val height = readInt()
        val format = CaptureFormat.fromWireCode(readInt())
            ?: throw IOException("响应截屏格式编码无效")
        val len = readInt()
        if (width <= 0 || height <= 0 || len < 0 || len > MAX_PAYLOAD_BYTES) {
            throw IOException("响应截屏数据尺寸非法：${width}x$height len=$len")
        }
        val bytes = ByteArray(len)
        readFully(bytes)
        CapturedFrame(width, height, format, bytes)
    }

    fun encodeCaptureNotification(notification: CaptureNotification): ByteArray = buildBytes {
        writeLong(notification.seq)
        writeInt(notification.slotIndex)
        writeInt(notification.width)
        writeInt(notification.height)
        writeInt(notification.format.wireCode)
        writeInt(notification.byteLen)
        writeInt(notification.metaCrc)
    }

    fun decodeCaptureNotification(payload: ByteArray): CaptureNotification = readBytes(payload) {
        val seq = readLong()
        val slotIndex = readInt()
        val width = readInt()
        val height = readInt()
        val format = CaptureFormat.fromWireCode(readInt())
            ?: throw IOException("通知帧截屏格式编码无效")
        val byteLen = readInt()
        val metaCrc = readInt()
        if (slotIndex !in 0..3 || width <= 0 || height <= 0 || byteLen <= 0) {
            throw IOException("通知帧字段非法：slot=$slotIndex ${width}x$height len=$byteLen")
        }
        CaptureNotification(seq, slotIndex, width, height, format, byteLen, metaCrc)
    }

    fun encodeFrameStreamInfo(info: FrameStreamInfo): ByteArray = buildBytes {
        writeInt(info.slotCount)
        writeInt(info.slotMetaBytes)
        writeInt(info.slotDataCapacity)
    }

    fun decodeFrameStreamInfo(payload: ByteArray): FrameStreamInfo = readBytes(payload) {
        val slotCount = readInt()
        val slotMetaBytes = readInt()
        val capacity = readInt()
        if (slotCount < 2 || slotCount > 4 || slotMetaBytes != PrivilegedFrameStream.SLOT_META_BYTES ||
            capacity < 64 * 1024 || capacity > 64 * 1024 * 1024
        ) {
            throw IOException("帧流协商参数非法：slots=$slotCount meta=$slotMetaBytes cap=$capacity")
        }
        FrameStreamInfo(slotCount, slotMetaBytes, capacity)
    }

    fun encodeStreamAcquireRequest(filePath: String, slotDataCapacity: Int): ByteArray = buildBytes {
        writeString(filePath)
        writeInt(slotDataCapacity)
    }

    data class StreamAcquireRequest(val filePath: String, val slotDataCapacity: Int)

    fun decodeStreamAcquireRequest(payload: ByteArray): StreamAcquireRequest = readBytes(payload) {
        val path = readString()
        val capacity = readInt()
        if (path.isBlank() || capacity < 64 * 1024 || capacity > 64 * 1024 * 1024) {
            throw IOException("帧流申请参数非法：capacity=$capacity")
        }
        StreamAcquireRequest(path, capacity)
    }

    fun encodeTapRequest(x: Float, y: Float, durationMs: Long): ByteArray = buildBytes {
        writeFloat(x)
        writeFloat(y)
        writeLong(durationMs)
    }

    data class TapRequest(val x: Float, val y: Float, val durationMs: Long)

    fun decodeTapRequest(payload: ByteArray): TapRequest = readBytes(payload) {
        TapRequest(readFloat(), readFloat(), readLong())
    }

    fun encodeSwipeRequest(
        startX: Float,
        startY: Float,
        endX: Float,
        endY: Float,
        durationMs: Long,
    ): ByteArray = buildBytes {
        writeFloat(startX)
        writeFloat(startY)
        writeFloat(endX)
        writeFloat(endY)
        writeLong(durationMs)
    }

    data class SwipeRequest(
        val startX: Float,
        val startY: Float,
        val endX: Float,
        val endY: Float,
        val durationMs: Long,
    )

    fun decodeSwipeRequest(payload: ByteArray): SwipeRequest = readBytes(payload) {
        SwipeRequest(readFloat(), readFloat(), readFloat(), readFloat(), readLong())
    }

    fun encodeInjectKeyRequest(mode: KeyInjectMode, keyCode: Int, secondKeyCode: Int): ByteArray = buildBytes {
        writeInt(mode.wireCode)
        writeInt(keyCode)
        writeInt(secondKeyCode)
    }

    data class InjectKeyRequest(val mode: KeyInjectMode, val keyCode: Int, val secondKeyCode: Int)

    fun decodeInjectKeyRequest(payload: ByteArray): InjectKeyRequest = readBytes(payload) {
        val mode = KeyInjectMode.fromWireCode(readInt())
            ?: throw IOException("未知按键注入模式")
        InjectKeyRequest(mode, readInt(), readInt())
    }

    fun encodeOptionalText(text: String?): ByteArray = buildBytes {
        if (text == null) {
            writeBoolean(false)
        } else {
            val raw = text.toByteArray(StandardCharsets.UTF_8)
            if (raw.size > MAX_TEXT_BYTES) {
                throw IOException("文本负载超过上限：${raw.size} 字节")
            }
            writeBoolean(true)
            writeInt(raw.size)
            write(raw)
        }
    }

    fun decodeOptionalText(payload: ByteArray): String? = readBytes(payload) {
        if (!readBoolean()) return@readBytes null
        val len = readInt()
        if (len < 0 || len > MAX_TEXT_BYTES) throw IOException("文本负载长度非法：$len")
        val raw = ByteArray(len)
        readFully(raw)
        String(raw, StandardCharsets.UTF_8)
    }

    fun encodeText(text: String): ByteArray {
        val raw = text.toByteArray(StandardCharsets.UTF_8)
        if (raw.size > MAX_TEXT_BYTES) {
            throw IOException("文本负载超过上限：${raw.size} 字节")
        }
        return raw
    }

    fun decodeText(payload: ByteArray): String {
        if (payload.size > MAX_TEXT_BYTES) {
            throw IOException("文本负载长度非法：${payload.size}")
        }
        return String(payload, StandardCharsets.UTF_8)
    }

    fun encodeTopActivity(info: TopActivityInfo?): ByteArray = buildBytes {
        if (info == null) {
            writeBoolean(false)
        } else {
            writeBoolean(true)
            writeString(info.packageName)
            writeString(info.activityClass)
            writeInt(info.userId)
        }
    }

    fun decodeTopActivity(payload: ByteArray): TopActivityInfo? = readBytes(payload) {
        if (!readBoolean()) return@readBytes null
        val pkg = readString()
        val cls = readString()
        val userId = readInt()
        TopActivityInfo(pkg, cls, userId)
    }

    private fun DataOutputStream.writeString(value: String) {
        val raw = value.toByteArray(StandardCharsets.UTF_8)
        if (raw.size > MAX_TEXT_BYTES) throw IOException("字符串字段过长：${raw.size}")
        writeInt(raw.size)
        write(raw)
    }

    private fun DataInputStream.readString(): String {
        val len = readInt()
        if (len < 0 || len > MAX_TEXT_BYTES) throw IOException("字符串字段长度非法：$len")
        val raw = ByteArray(len)
        readFully(raw)
        return String(raw, StandardCharsets.UTF_8)
    }

    private inline fun buildBytes(block: DataOutputStream.() -> Unit): ByteArray {
        val baos = ByteArrayOutputStream()
        DataOutputStream(baos).use { it.block() }
        return baos.toByteArray()
    }

    private inline fun <T> readBytes(payload: ByteArray, block: DataInputStream.() -> T): T =
        DataInputStream(ByteArrayInputStream(payload)).use { it.block() }
}

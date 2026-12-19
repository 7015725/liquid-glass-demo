package com.flowglass.demo.system.privileged

import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32

internal data class FrameStreamInfo(
    val slotCount: Int,
    val slotMetaBytes: Int,
    val slotDataCapacity: Int,
)

/**
 * Shared-memory ring file shared between the app process and the privileged daemon.
 *
 * Layout (big-endian):
 * - 64-byte file header: magic, version, slotCount, slotMetaBytes, slotDataCapacity, reserved
 * - [slotCount] slots, each `slotMetaBytes (64) + slotDataCapacity`
 * - Slot metadata (64 bytes): readyFlag, seq, timestampNs, width, height, formatWire, byteLen,
 *   offsetX, offsetY, scaleDiv, metaCrc32 (over bytes 0..47), reserved
 *
 * The daemon writes pixel bytes first and publishes metadata last so readers can validate
 * `ready + seq + CRCs` and retry instead of observing torn frames.
 */
internal object PrivilegedFrameStream {
    const val MAGIC: Int = 0x46474652 // "FGFR"
    const val VERSION: Int = 1
    const val HEADER_BYTES: Int = 64
    const val SLOT_META_BYTES: Int = 64
    const val SLOT_COUNT: Int = 2
    const val DEFAULT_SLOT_CAPACITY: Int = 24 * 1024 * 1024

    private fun headerBytes(info: FrameStreamInfo): ByteArray =
        ByteBuffer.allocate(HEADER_BYTES).order(ByteOrder.BIG_ENDIAN).apply {
            putInt(MAGIC)
            putInt(VERSION)
            putInt(info.slotCount)
            putInt(info.slotMetaBytes)
            putInt(info.slotDataCapacity)
        }.array()

    fun decodeHeader(data: ByteArray): FrameStreamInfo {
        if (data.size < HEADER_BYTES) throw IOException("帧流文件头长度不足：${data.size}")
        val buf = ByteBuffer.wrap(data).order(ByteOrder.BIG_ENDIAN)
        val magic = buf.getInt()
        if (magic != MAGIC) throw IOException("帧流文件魔数无效：0x${magic.toUInt().toString(16)}")
        val version = buf.getInt()
        if (version != VERSION) throw IOException("帧流文件版本不兼容：$version")
        val slotCount = buf.getInt()
        val slotMetaBytes = buf.getInt()
        val capacity = buf.getInt()
        if (slotCount < 2 || slotCount > 4) throw IOException("帧流槽位数量非法：$slotCount")
        if (slotMetaBytes != SLOT_META_BYTES) throw IOException("帧流元数据尺寸非法：$slotMetaBytes")
        if (capacity < 64 * 1024 || capacity > 64 * 1024 * 1024) throw IOException("帧流槽位容量非法：$capacity")
        return FrameStreamInfo(slotCount, slotMetaBytes, capacity)
    }

    fun expectedLength(info: FrameStreamInfo): Long =
        HEADER_BYTES.toLong() + info.slotCount.toLong() * (info.slotMetaBytes.toLong() + info.slotDataCapacity.toLong())

    fun slotMetaOffset(info: FrameStreamInfo, slotIndex: Int): Long =
        HEADER_BYTES.toLong() + slotIndex.toLong() * (info.slotMetaBytes.toLong() + info.slotDataCapacity.toLong())

    fun slotDataOffset(info: FrameStreamInfo, slotIndex: Int): Long =
        slotMetaOffset(info, slotIndex) + info.slotMetaBytes

    /** App-side preparation: create/resize the ring file and write the header. */
    fun prepareFile(file: File, slotCapacity: Int = DEFAULT_SLOT_CAPACITY): FrameStreamInfo {
        val info = FrameStreamInfo(SLOT_COUNT, SLOT_META_BYTES, slotCapacity)
        file.parentFile?.mkdirs()
        RandomAccessFile(file, "rw").use { raf ->
            raf.setLength(expectedLength(info))
            raf.seek(0)
            raf.write(headerBytes(info))
            // Zero both slot metadata headers so stale data from identical file names is never read.
            val zeroMeta = ByteArray(SLOT_META_BYTES)
            for (slot in 0 until info.slotCount) {
                raf.seek(slotMetaOffset(info, slot))
                raf.write(zeroMeta)
            }
        }
        return info
    }

    fun readHeader(file: File): FrameStreamInfo = RandomAccessFile(file, "r").use { raf ->
        if (raf.length() < HEADER_BYTES) throw IOException("帧流文件过短：${raf.length()}")
        val header = ByteArray(HEADER_BYTES)
        raf.readFully(header)
        decodeHeader(header)
    }

    fun encodeSlotMeta(
        ready: Int,
        seq: Long,
        timestampNs: Long,
        width: Int,
        height: Int,
        formatWire: Int,
        byteLen: Int,
        offsetX: Int,
        offsetY: Int,
        scaleDiv: Int,
    ): Pair<ByteArray, Int> {
        val meta = ByteArray(SLOT_META_BYTES)
        val buf = ByteBuffer.wrap(meta).order(ByteOrder.BIG_ENDIAN)
        buf.putInt(ready)
        buf.putLong(seq)
        buf.putLong(timestampNs)
        buf.putInt(width)
        buf.putInt(height)
        buf.putInt(formatWire)
        buf.putInt(byteLen)
        buf.putInt(offsetX)
        buf.putInt(offsetY)
        buf.putInt(scaleDiv)
        val crc = CRC32().apply { update(meta, 0, 48) }.value.toInt()
        buf.putInt(crc)
        return meta to crc
    }

    data class SlotMeta(
        val ready: Int,
        val seq: Long,
        val timestampNs: Long,
        val width: Int,
        val height: Int,
        val formatWire: Int,
        val byteLen: Int,
        val offsetX: Int,
        val offsetY: Int,
        val scaleDiv: Int,
        val crc: Int,
        val crcValid: Boolean,
    )

    fun decodeSlotMeta(meta: ByteArray): SlotMeta {
        if (meta.size < SLOT_META_BYTES) throw IOException("帧槽元数据长度不足：${meta.size}")
        val buf = ByteBuffer.wrap(meta).order(ByteOrder.BIG_ENDIAN)
        val ready = buf.getInt()
        val seq = buf.getLong()
        val timestampNs = buf.getLong()
        val width = buf.getInt()
        val height = buf.getInt()
        val formatWire = buf.getInt()
        val byteLen = buf.getInt()
        val offsetX = buf.getInt()
        val offsetY = buf.getInt()
        val scaleDiv = buf.getInt()
        val crc = buf.getInt()
        val expected = CRC32().apply { update(meta, 0, 48) }.value.toInt()
        return SlotMeta(
            ready = ready,
            seq = seq,
            timestampNs = timestampNs,
            width = width,
            height = height,
            formatWire = formatWire,
            byteLen = byteLen,
            offsetX = offsetX,
            offsetY = offsetY,
            scaleDiv = scaleDiv,
            crc = crc,
            crcValid = crc == expected,
        )
    }
}

/** Daemon-side writer keeping the ring file open across captures. */
internal class PrivilegedFrameStreamWriter private constructor(
    private val file: File,
    val info: FrameStreamInfo,
    private val raf: RandomAccessFile,
) : Closeable {

    fun write(frame: CapturedFrame, seq: Long): CaptureNotification {
        if (frame.bytes.size > info.slotDataCapacity) {
            throw IOException("帧数据超出槽位容量：${frame.bytes.size} > ${info.slotDataCapacity}")
        }
        val slotIndex = ((seq % info.slotCount) + info.slotCount).toInt() % info.slotCount
        val dataOffset = PrivilegedFrameStream.slotDataOffset(info, slotIndex)
        raf.seek(dataOffset)
        raf.write(frame.bytes)

        val (meta, crc) = PrivilegedFrameStream.encodeSlotMeta(
            ready = 1,
            seq = seq,
            timestampNs = System.nanoTime(),
            width = frame.width,
            height = frame.height,
            formatWire = frame.format.wireCode,
            byteLen = frame.bytes.size,
            offsetX = frame.offsetX,
            offsetY = frame.offsetY,
            scaleDiv = frame.scaleDiv,
        )
        raf.seek(PrivilegedFrameStream.slotMetaOffset(info, slotIndex))
        raf.write(meta)
        return CaptureNotification(
            seq = seq,
            slotIndex = slotIndex,
            width = frame.width,
            height = frame.height,
            format = frame.format,
            byteLen = frame.bytes.size,
            metaCrc = crc,
        )
    }

    override fun close() {
        runCatching { raf.close() }
    }

    companion object {
        fun open(file: File): PrivilegedFrameStreamWriter {
            val raf = RandomAccessFile(file, "rw")
            try {
                val info = PrivilegedFrameStream.readHeader(file)
                if (raf.length() < PrivilegedFrameStream.expectedLength(info)) {
                    throw IOException("帧流文件长度不足：${raf.length()}")
                }
                return PrivilegedFrameStreamWriter(file, info, raf)
            } catch (error: Throwable) {
                runCatching { raf.close() }
                throw error
            }
        }
    }
}

/** Client-side reader; validates metadata before copying pixel bytes out of the ring slot. */
internal class PrivilegedFrameStreamReader(
    private val info: FrameStreamInfo,
    private val raf: RandomAccessFile,
) : Closeable {

    fun read(notification: CaptureNotification): CapturedFrame? {
        if (notification.slotIndex !in 0 until info.slotCount) return null
        if (notification.byteLen <= 0 || notification.byteLen > info.slotDataCapacity) return null
        val metaOffset = PrivilegedFrameStream.slotMetaOffset(info, notification.slotIndex)
        raf.seek(metaOffset)
        val metaBytes = ByteArray(PrivilegedFrameStream.SLOT_META_BYTES)
        raf.readFully(metaBytes)
        val meta = PrivilegedFrameStream.decodeSlotMeta(metaBytes)
        if (meta.ready != 1 || !meta.crcValid) return null
        if (meta.seq != notification.seq || meta.crc != notification.metaCrc) return null
        if (meta.width != notification.width || meta.height != notification.height) return null
        if (meta.formatWire != notification.format.wireCode || meta.byteLen != notification.byteLen) return null
        val dataOffset = PrivilegedFrameStream.slotDataOffset(info, notification.slotIndex)
        val bytes = ByteArray(meta.byteLen)
        raf.seek(dataOffset)
        raf.readFully(bytes)
        return CapturedFrame(
            width = meta.width,
            height = meta.height,
            format = notification.format,
            bytes = bytes,
            offsetX = meta.offsetX,
            offsetY = meta.offsetY,
            scaleDiv = meta.scaleDiv,
        )
    }

    override fun close() {
        runCatching { raf.close() }
    }

    companion object {
        fun open(file: File, info: FrameStreamInfo): PrivilegedFrameStreamReader {
            val raf = RandomAccessFile(file, "r")
            try {
                val actual = PrivilegedFrameStream.readHeader(file)
                if (actual != info) throw IOException("帧流文件头与协商结果不一致")
                if (raf.length() < PrivilegedFrameStream.expectedLength(info)) {
                    throw IOException("帧流文件长度不足：${raf.length()}")
                }
                return PrivilegedFrameStreamReader(info, raf)
            } catch (error: Throwable) {
                runCatching { raf.close() }
                throw error
            }
        }
    }
}

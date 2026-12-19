package com.flowglass.demo.system.privileged

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException

/** Pure-JVM codecs shared by the Shizuku UserService and its client. */
internal object ShizukuWire {
    const val CAPTURE_MAGIC: Int = 0x46474331 // "FGC1"
    const val STATUS_OK: Int = 0
    const val STATUS_UNSUPPORTED: Int = 1
    const val STATUS_FAILED: Int = 2
    private const val MAX_FRAME_BYTES: Int = 64 * 1024 * 1024
    private const val MAX_ERROR_BYTES: Int = 64 * 1024

    fun encodeCaptureSuccess(out: DataOutputStream, frame: CapturedFrame) {
        out.writeInt(CAPTURE_MAGIC)
        out.writeInt(STATUS_OK)
        out.writeInt(frame.width)
        out.writeInt(frame.height)
        out.writeInt(frame.format.wireCode)
        out.writeInt(frame.scaleDiv)
        out.writeInt(frame.offsetX)
        out.writeInt(frame.offsetY)
        out.writeInt(frame.bytes.size)
        out.write(frame.bytes)
        out.flush()
    }

    fun encodeCaptureError(out: DataOutputStream, unsupported: Boolean, message: String) {
        out.writeInt(CAPTURE_MAGIC)
        out.writeInt(if (unsupported) STATUS_UNSUPPORTED else STATUS_FAILED)
        val raw = message.toByteArray(Charsets.UTF_8).let { if (it.size > MAX_ERROR_BYTES) it.copyOf(MAX_ERROR_BYTES) else it }
        out.writeInt(raw.size)
        out.write(raw)
        out.flush()
    }

    fun readCapture(input: DataInputStream): PrivilegedResult<CapturedFrame> {
        return try {
            val magic = input.readInt()
            if (magic != CAPTURE_MAGIC) {
                return PrivilegedResult.Failed("Shizuku 截屏响应魔数无效：0x${magic.toUInt().toString(16)}")
            }
            when (val status = input.readInt()) {
                STATUS_OK -> {
                    val width = input.readInt()
                    val height = input.readInt()
                    val format = CaptureFormat.fromWireCode(input.readInt())
                        ?: return PrivilegedResult.Failed("Shizuku 截屏格式编码无效")
                    val scaleDiv = input.readInt()
                    val offsetX = input.readInt()
                    val offsetY = input.readInt()
                    val len = input.readInt()
                    if (width <= 0 || height <= 0 || len <= 0 || len > MAX_FRAME_BYTES) {
                        return PrivilegedResult.Failed("Shizuku 截屏数据尺寸非法：${width}x$height len=$len")
                    }
                    val bytes = ByteArray(len)
                    input.readFully(bytes)
                    PrivilegedResult.Ok(
                        CapturedFrame(
                            width = width,
                            height = height,
                            format = format,
                            bytes = bytes,
                            offsetX = offsetX,
                            offsetY = offsetY,
                            scaleDiv = scaleDiv,
                        ),
                    )
                }
                STATUS_UNSUPPORTED, STATUS_FAILED -> {
                    val len = input.readInt()
                    val message = if (len in 0..MAX_ERROR_BYTES) {
                        val raw = ByteArray(len)
                        input.readFully(raw)
                        String(raw, Charsets.UTF_8)
                    } else {
                        "错误信息长度非法：$len"
                    }
                    if (status == STATUS_UNSUPPORTED) {
                        PrivilegedResult.Unsupported(message.ifBlank { "Shizuku 截屏暂不支持" })
                    } else {
                        PrivilegedResult.Failed(message.ifBlank { "Shizuku 截屏失败" })
                    }
                }
                else -> PrivilegedResult.Failed("Shizuku 截屏返回未知状态：$status")
            }
        } catch (error: IOException) {
            PrivilegedResult.Failed("读取 Shizuku 截屏管道失败：${error.message ?: error.javaClass.simpleName}")
        } catch (error: Throwable) {
            PrivilegedResult.Failed("解析 Shizuku 截屏响应失败：${error.message ?: error.javaClass.simpleName}")
        }
    }

    fun encodeDaemonInfo(info: DaemonInfo): String =
        "${info.pid}|${info.uid}|${info.sdkInt}|${info.protocolVersion}|${info.capabilities}"

    fun decodeDaemonInfo(raw: String): DaemonInfo? {
        val parts = raw.trim().split('|')
        if (parts.size < 5) return null
        val pid = parts[0].toIntOrNull() ?: return null
        val uid = parts[1].toIntOrNull() ?: return null
        val sdk = parts[2].toIntOrNull() ?: return null
        val protocol = parts[3].toIntOrNull() ?: return null
        val caps = parts[4].toIntOrNull() ?: return null
        return DaemonInfo(pid, uid, sdk, protocol, caps)
    }

    fun encodeTopActivity(info: TopActivityInfo?): String? =
        if (info == null) null else "${info.packageName}\n${info.activityClass}\n${info.userId}"

    fun decodeTopActivity(raw: String?): TopActivityInfo? {
        if (raw.isNullOrBlank()) return null
        val lines = raw.split('\n')
        if (lines.size < 3) return null
        val pkg = lines[0].trim()
        if (pkg.isEmpty()) return null
        val userId = lines[2].trim().toIntOrNull() ?: 0
        return TopActivityInfo(pkg, lines[1].trim(), userId)
    }
}

package com.flowglass.demo.system.ext

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import java.util.zip.ZipFile

/**
 * Cryptographic, path-traversal, and ELF 16 KB page-alignment verifier for `.fgpack` archives.
 */
internal fun interface PackSignatureVerifier {
    fun verify(manifestBytes: ByteArray, signatureBytes: ByteArray): Boolean
}

internal object ExtensionVerifier {
    const val ALLOWED_ABI = "arm64-v8a"
    const val MIN_ELF_ALIGN = 16_384
    const val MAX_PACK_UNCOMPRESSED_BYTES = 200L * 1024L * 1024L
    const val MAX_ENTRIES = 256

    /** Default JCA verifier supporting X.509 ECDSA (SHA256withECDSA) or Ed25519 public keys. */
    fun jcaVerifier(algorithm: String, spkiBase64: String): PackSignatureVerifier = PackSignatureVerifier { data, sig ->
        runCatching {
            val keySpec = X509EncodedKeySpec(Base64.getDecoder().decode(spkiBase64))
            val keyAlg = if (algorithm.equals("Ed25519", ignoreCase = true)) "Ed25519" else "EC"
            val publicKey = KeyFactory.getInstance(keyAlg).generatePublic(keySpec)
            val verifier = Signature.getInstance(algorithm)
            verifier.initVerify(publicKey)
            verifier.update(data)
            verifier.verify(sig)
        }.getOrDefault(false)
    }

    /** Rejects Zip Slip, absolute paths, Windows backslashes, and empty segments. */
    fun isSafeRelativePath(entryName: String): Boolean {
        if (entryName.isBlank() || entryName.startsWith("/") || '\\' in entryName) return false
        val segments = entryName.split('/')
        return segments.none { it == ".." || it == "." || it.isEmpty() }
    }

    fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    fun sha256Hex(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(16 * 1024)
            while (true) {
                val read = input.read(buf)
                if (read <= 0) break
                digest.update(buf, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /**
     * Pure Kotlin ELF32/ELF64 `PT_LOAD` minimum `p_align` parser matching
     * `.github/scripts/check_apk_elf_alignment.py`.
     */
    fun parseMinPtLoadAlign(data: ByteArray): Int? {
        if (data.size < 52) return null
        if (data[0] != 0x7F.toByte() || data[1] != 'E'.code.toByte() ||
            data[2] != 'L'.code.toByte() || data[3] != 'F'.code.toByte()
        ) {
            return null
        }
        val eiClass = data[4].toInt() and 0xFF
        val eiData = data[5].toInt() and 0xFF
        val order = when (eiData) {
            1 -> ByteOrder.LITTLE_ENDIAN
            2 -> ByteOrder.BIG_ENDIAN
            else -> return null
        }
        val buf = ByteBuffer.wrap(data).order(order)
        var minAlign: Long? = null
        when (eiClass) {
            2 -> {
                if (data.size < 64) return null
                val phoff = buf.getLong(32)
                val phentsize = buf.getShort(54).toInt() and 0xFFFF
                val phnum = buf.getShort(56).toInt() and 0xFFFF
                if (phoff < 0 || phentsize < 56) return null
                for (i in 0 until phnum) {
                    val off = phoff + i.toLong() * phentsize
                    if (off < 0 || off + 56 > data.size) return null
                    val pType = buf.getInt(off.toInt())
                    val pAlign = buf.getLong(off.toInt() + 48)
                    if (pType == 1) { // PT_LOAD
                        minAlign = if (minAlign == null) pAlign else minOf(minAlign, pAlign)
                    }
                }
            }
            1 -> {
                val phoff = buf.getInt(28).toLong() and 0xFFFFFFFFL
                val phentsize = buf.getShort(42).toInt() and 0xFFFF
                val phnum = buf.getShort(44).toInt() and 0xFFFF
                if (phentsize < 32) return null
                for (i in 0 until phnum) {
                    val off = phoff + i.toLong() * phentsize
                    if (off < 0 || off + 32 > data.size) return null
                    val pType = buf.getInt(off.toInt())
                    val pAlign = buf.getInt(off.toInt() + 28).toLong() and 0xFFFFFFFFL
                    if (pType == 1) { // PT_LOAD
                        minAlign = if (minAlign == null) pAlign else minOf(minAlign, pAlign)
                    }
                }
            }
            else -> return null
        }
        return minAlign?.coerceAtMost(Int.MAX_VALUE.toLong())?.toInt()
    }

    sealed class VerifyOutcome {
        data class Valid(val manifest: ExtensionPackManifest) : VerifyOutcome()
        data class Invalid(val reason: String) : VerifyOutcome()
    }

    /**
     * Verifies archive structure, signature, ABI policy, 16 KB ELF alignment, and extracts files
     * into [stagingDir] while checking every file's SHA-256 against `manifest.files`.
     */
    fun verifyAndExtract(
        archiveFile: File,
        stagingDir: File,
        currentAppVersionCode: Int,
        signatureVerifier: PackSignatureVerifier,
    ): VerifyOutcome {
        if (!archiveFile.isFile) return VerifyOutcome.Invalid("扩展包文件不存在")
        return try {
            ZipFile(archiveFile).use { zip ->
                val entries = zip.entries().toList()
                if (entries.isEmpty() || entries.size > MAX_ENTRIES) {
                    return VerifyOutcome.Invalid("扩展包条目数异常（${entries.size}）")
                }
                for (entry in entries) {
                    if (!entry.isDirectory && !isSafeRelativePath(entry.name)) {
                        return VerifyOutcome.Invalid("检测到非法路径条目：${entry.name}")
                    }
                }
                val manifestEntry = zip.getEntry("manifest.json")
                    ?: return VerifyOutcome.Invalid("缺少 manifest.json")
                val sigEntry = zip.getEntry("manifest.sig")
                    ?: return VerifyOutcome.Invalid("缺少 manifest.sig 签名文件")

                val manifestBytes = zip.getInputStream(manifestEntry).use { it.readBytes() }
                val sigBytes = zip.getInputStream(sigEntry).use { it.readBytes() }
                if (!signatureVerifier.verify(manifestBytes, sigBytes)) {
                    return VerifyOutcome.Invalid("扩展包签名校验失败，已拒绝加载")
                }

                val manifest = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
                    .decodeFromString(ExtensionPackManifest.serializer(), String(manifestBytes, Charsets.UTF_8))

                if (manifest.packId.isBlank() || !Regex("^[a-z0-9._-]+$").matches(manifest.packId)) {
                    return VerifyOutcome.Invalid("扩展包 ID 非法：${manifest.packId}")
                }
                if (manifest.abi != ALLOWED_ABI) {
                    return VerifyOutcome.Invalid("仅支持 $ALLOWED_ABI 扩展包，当前为 ${manifest.abi}")
                }
                if (currentAppVersionCode < manifest.minAppVersionCode) {
                    return VerifyOutcome.Invalid("需要应用版本 >= ${manifest.minAppVersionCode}")
                }
                if (manifest.files.isEmpty()) {
                    return VerifyOutcome.Invalid("扩展包文件清单为空")
                }

                stagingDir.mkdirs()
                val canonicalRoot = stagingDir.canonicalFile
                var totalBytes = 0L

                for ((relPath, expectedSha) in manifest.files) {
                    if (!isSafeRelativePath(relPath)) {
                        return VerifyOutcome.Invalid("清单包含非法路径：$relPath")
                    }
                    val entry = zip.getEntry(relPath)
                        ?: return VerifyOutcome.Invalid("扩展包缺少清单声明的文件：$relPath")
                    val bytes = zip.getInputStream(entry).use { it.readBytes() }
                    totalBytes += bytes.size
                    if (totalBytes > MAX_PACK_UNCOMPRESSED_BYTES) {
                        return VerifyOutcome.Invalid("扩展包解压体积超过安全上限")
                    }
                    val actualSha = sha256Hex(bytes)
                    if (!actualSha.equals(expectedSha, ignoreCase = true)) {
                        return VerifyOutcome.Invalid("文件完整性校验失败：$relPath")
                    }
                    if (relPath.endsWith(".so")) {
                        val parts = relPath.split('/')
                        val abi = if (parts.size >= 3 && parts[0] == "lib") parts[1] else ""
                        if (abi != ALLOWED_ABI) {
                            return VerifyOutcome.Invalid("原生库 ABI 不被允许：$relPath")
                        }
                        val align = parseMinPtLoadAlign(bytes)
                        if (align == null || align < MIN_ELF_ALIGN || align % MIN_ELF_ALIGN != 0) {
                            return VerifyOutcome.Invalid("原生库未满足 16 KB ELF 页对齐：$relPath（align=$align）")
                        }
                    }
                    val target = File(stagingDir, relPath).canonicalFile
                    if (!target.path.startsWith(canonicalRoot.path + File.separator)) {
                        return VerifyOutcome.Invalid("路径越界：$relPath")
                    }
                    target.parentFile?.mkdirs()
                    target.writeBytes(bytes)
                    if (relPath.endsWith(".dex") || relPath.endsWith(".so")) {
                        // Android 14+ requires dynamically loaded dex/so files to be read-only.
                        target.setWritable(false, false)
                        target.setReadable(true, true)
                    }
                }
                File(stagingDir, "manifest.json").writeBytes(manifestBytes)
                VerifyOutcome.Valid(manifest)
            }
        } catch (error: Throwable) {
            VerifyOutcome.Invalid("扩展包解析失败：${error.message ?: error.javaClass.simpleName}")
        }
    }
}

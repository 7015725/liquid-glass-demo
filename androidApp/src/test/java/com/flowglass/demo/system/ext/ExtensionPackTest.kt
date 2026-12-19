package com.flowglass.demo.system.ext

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Pure-JVM tests for Phase 4 .fgpack cryptographic/integrity/16KB-ELF/Zip-Slip verification. */
class ExtensionPackTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val acceptAllSig = PackSignatureVerifier { data, sig ->
        sig.contentEquals(ExtensionVerifier.sha256Hex(data).toByteArray())
    }

    private fun syntheticElf64(pAlign: Long): ByteArray {
        val buf = ByteBuffer.allocate(64 + 56).order(ByteOrder.LITTLE_ENDIAN)
        buf.put(0x7F).put('E'.code.toByte()).put('L'.code.toByte()).put('F'.code.toByte())
        buf.put(2).put(1).put(1) // ELF64, LE, v1
        buf.position(16)
        buf.putShort(3)          // ET_DYN
        buf.putShort(183)        // EM_AARCH64
        buf.putInt(1)            // EV_CURRENT
        buf.putLong(0)           // e_entry
        buf.putLong(64)          // e_phoff
        buf.putLong(0)           // e_shoff
        buf.putInt(0)            // e_flags
        buf.putShort(64)         // e_ehsize
        buf.putShort(56)         // e_phentsize
        buf.putShort(1)          // e_phnum
        buf.position(64)
        buf.putInt(1)            // PT_LOAD
        buf.putInt(5)            // PF_R|PF_X
        buf.putLong(0)
        buf.putLong(0)
        buf.putLong(0)
        buf.putLong(4096)
        buf.putLong(4096)
        buf.putLong(pAlign)
        return buf.array()
    }

    private fun createPack(
        name: String,
        packId: String = "pack.ocr.rapid",
        abi: String = "arm64-v8a",
        files: Map<String, ByteArray>,
        tamperManifestSha: Boolean = false,
        badSignature: Boolean = false,
        extraRawEntry: Pair<String, ByteArray>? = null,
    ): File {
        val out = tmp.newFile(name)
        val hashes = files.mapValues { (_, bytes) ->
            val h = ExtensionVerifier.sha256Hex(bytes)
            if (tamperManifestSha) "0".repeat(64) else h
        }
        val manifest = ExtensionPackManifest(
            packId = packId,
            displayName = "测试 OCR 扩展包",
            version = "1.0.0",
            minAppVersionCode = 100,
            abi = abi,
            entryClass = "com.example.FakeOcrProvider",
            files = hashes,
        )
        val manifestBytes = Json.encodeToString(manifest).toByteArray(Charsets.UTF_8)
        val sigBytes = if (badSignature) "invalid-sig".toByteArray() else ExtensionVerifier.sha256Hex(manifestBytes).toByteArray()
        ZipOutputStream(out.outputStream()).use { zos ->
            zos.putNextEntry(ZipEntry("manifest.json"))
            zos.write(manifestBytes)
            zos.closeEntry()
            zos.putNextEntry(ZipEntry("manifest.sig"))
            zos.write(sigBytes)
            zos.closeEntry()
            for ((path, content) in files) {
                zos.putNextEntry(ZipEntry(path))
                zos.write(content)
                zos.closeEntry()
            }
            if (extraRawEntry != null) {
                zos.putNextEntry(ZipEntry(extraRawEntry.first))
                zos.write(extraRawEntry.second)
                zos.closeEntry()
            }
        }
        return out
    }

    @Test
    fun validPackInstallsSetsReadOnlyAndUninstallsCleanly() {
        val dexBytes = "dex\n035\u0000fake".toByteArray()
        val soBytes = syntheticElf64(16_384L)
        val archive = createPack(
            "valid.fgpack",
            files = mapOf(
                "classes.dex" to dexBytes,
                "lib/arm64-v8a/libocr_test.so" to soBytes,
                "models/dict.txt" to "你好\n流光".toByteArray(),
            ),
        )
        val mgr = ExtensionPackManager(tmp.newFolder("app_files"), appVersionCode = 324, signatureVerifier = acceptAllSig)
        val outcome = mgr.installFromArchive(archive)
        assertTrue("expected Valid, got $outcome", outcome is ExtensionVerifier.VerifyOutcome.Valid)

        val installed = mgr.getInstalled("pack.ocr.rapid")
        assertNotNull(installed)
        assertEquals("1.0.0", installed!!.manifest.version)
        val installedDex = File(installed.directory, "classes.dex")
        assertTrue(installedDex.isFile)
        assertFalse("dex must be marked read-only for Android 14+ DCL", installedDex.canWrite())

        assertTrue(mgr.uninstall("pack.ocr.rapid"))
        assertNull(mgr.getInstalled("pack.ocr.rapid"))
    }

    @Test
    fun rejectsBadSignatureTamperedHashZipSlip4KbElfAndDisallowedAbi() {
        val mgr = ExtensionPackManager(tmp.newFolder("rejects"), appVersionCode = 324, signatureVerifier = acceptAllSig)
        val goodFiles = mapOf("classes.dex" to byteArrayOf(1, 2, 3))

        val badSig = createPack("badsig.fgpack", files = goodFiles, badSignature = true)
        assertTrue(mgr.installFromArchive(badSig) is ExtensionVerifier.VerifyOutcome.Invalid)

        val tampered = createPack("tampered.fgpack", files = goodFiles, tamperManifestSha = true)
        assertTrue(mgr.installFromArchive(tampered) is ExtensionVerifier.VerifyOutcome.Invalid)

        val zipSlip = createPack("zipslip.fgpack", files = goodFiles, extraRawEntry = "../evil.sh" to byteArrayOf(9))
        assertTrue(mgr.installFromArchive(zipSlip) is ExtensionVerifier.VerifyOutcome.Invalid)

        val bad4k = createPack(
            "bad4k.fgpack",
            files = mapOf("classes.dex" to byteArrayOf(1), "lib/arm64-v8a/libold.so" to syntheticElf64(4096L)),
        )
        val bad4kRes = mgr.installFromArchive(bad4k)
        assertTrue(bad4kRes is ExtensionVerifier.VerifyOutcome.Invalid)
        assertTrue((bad4kRes as ExtensionVerifier.VerifyOutcome.Invalid).reason.contains("16 KB"))

        val badAbi = createPack(
            "badabi.fgpack",
            abi = "armeabi-v7a",
            files = mapOf("classes.dex" to byteArrayOf(1)),
        )
        assertTrue(mgr.installFromArchive(badAbi) is ExtensionVerifier.VerifyOutcome.Invalid)
    }

    @Test
    fun ocrTextMatcherSupportsContainsExactAndRegex() {
        assertTrue(ExtensionRuntimeActions.matchesText("确认支付 100 元", "支付", "contains"))
        assertTrue(ExtensionRuntimeActions.matchesText("确定", "确定", "exact"))
        assertFalse(ExtensionRuntimeActions.matchesText("确定按钮", "确定", "exact"))
        assertTrue(ExtensionRuntimeActions.matchesText("验证码：482910", "\\d{6}", "regex"))
    }

    @Test
    fun defaultSignatureVerifierLoadsOfficialEcdsaKeyAndRejectsForgedBytes() {
        val verifier = ExtensionPackManager.defaultSignatureVerifier()
        assertFalse(verifier.verify("{}".toByteArray(), byteArrayOf(1, 2, 3, 4)))
    }
}

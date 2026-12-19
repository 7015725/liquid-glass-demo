package com.flowglass.demo.system.ext

import android.content.Context
import dalvik.system.DexClassLoader
import kotlinx.serialization.json.Json
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

data class InstalledExtensionInfo(
    val manifest: ExtensionPackManifest,
    val directory: File,
    val totalBytes: Long,
)

/**
 * SPI implemented by dynamically loaded OCR extension packs (`pack.ocr.rapid`).
 */
interface OcrEngineProvider {
    fun initialize(modelDir: File): Boolean
    fun recognizeRgba(rgba: ByteArray, width: Int, height: Int): List<OcrBlock>
    fun release()
}

data class OcrBlock(
    val text: String,
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
    val confidence: Float,
) {
    val centerX: Int get() = (left + right) / 2
    val centerY: Int get() = (top + bottom) / 2
}

/**
 * SPI implemented by dynamically loaded offline speech extension packs (`pack.speech.sherpa`).
 */
interface SpeechEngineProvider {
    fun initialize(modelDir: File): Boolean
    fun transcribePcm16(pcmSamples: ShortArray, sampleRateHz: Int): String
    fun release()
}

/**
 * Manages installation, signature/SHA-256/16KB verification, atomic activation, removal, and
 * read-only `DexClassLoader` loading of `.fgpack` extension packs.
 */
internal class ExtensionPackManager(
    private val rootDir: File,
    private val appVersionCode: Int,
    private val signatureVerifier: PackSignatureVerifier = defaultSignatureVerifier(),
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val loadedProviders = mutableMapOf<String, Any>()

    fun listInstalled(): List<InstalledExtensionInfo> {
        val base = File(rootDir, "extensions")
        if (!base.isDirectory) return emptyList()
        return base.listFiles().orEmpty()
            .filter { it.isDirectory && !it.name.startsWith(".tmp-") }
            .mapNotNull { dir -> loadInstalledFrom(dir) }
            .sortedBy { it.manifest.packId }
    }

    fun getInstalled(packId: String): InstalledExtensionInfo? =
        loadInstalledFrom(File(File(rootDir, "extensions"), packId))

    fun installFromArchive(archiveFile: File): ExtensionVerifier.VerifyOutcome {
        val base = File(rootDir, "extensions").apply { mkdirs() }
        val staging = File(base, ".tmp-${System.nanoTime()}")
        try {
            val outcome = ExtensionVerifier.verifyAndExtract(
                archiveFile = archiveFile,
                stagingDir = staging,
                currentAppVersionCode = appVersionCode,
                signatureVerifier = signatureVerifier,
            )
            if (outcome !is ExtensionVerifier.VerifyOutcome.Valid) {
                deleteRecursivelyWritable(staging)
                return outcome
            }
            val target = File(base, outcome.manifest.packId)
            if (target.exists()) {
                deleteRecursivelyWritable(target)
            }
            if (!staging.renameTo(target)) {
                deleteRecursivelyWritable(staging)
                return ExtensionVerifier.VerifyOutcome.Invalid("激活扩展包目录失败")
            }
            loadedProviders.remove(outcome.manifest.packId)
            return outcome
        } catch (error: Throwable) {
            deleteRecursivelyWritable(staging)
            return ExtensionVerifier.VerifyOutcome.Invalid("安装扩展包异常：${error.message ?: error.javaClass.simpleName}")
        }
    }

    fun downloadAndInstall(
        spec: OfficialPackSpec,
        onProgress: (Float) -> Unit = {},
    ): ExtensionVerifier.VerifyOutcome {
        val tempFile = File(rootDir, "dl_${spec.packId}_${System.nanoTime()}.fgpack")
        return try {
            val conn = (URL(spec.downloadUrl).openConnection() as HttpURLConnection).apply {
                connectTimeout = 15_000
                readTimeout = 30_000
                instanceFollowRedirects = true
            }
            try {
                val code = conn.responseCode
                if (code !in 200..299) {
                    return ExtensionVerifier.VerifyOutcome.Invalid("下载失败（HTTP $code），可改用本地导入 .fgpack")
                }
                val total = conn.contentLengthLong
                var received = 0L
                conn.inputStream.use { input ->
                    tempFile.outputStream().use { out ->
                        val buf = ByteArray(16 * 1024)
                        while (true) {
                            val read = input.read(buf)
                            if (read <= 0) break
                            out.write(buf, 0, read)
                            received += read
                            if (total > 0L) onProgress((received.toFloat() / total).coerceIn(0f, 1f))
                        }
                    }
                }
            } finally {
                conn.disconnect()
            }
            installFromArchive(tempFile)
        } catch (error: Throwable) {
            ExtensionVerifier.VerifyOutcome.Invalid("下载扩展包失败：${error.message ?: error.javaClass.simpleName}")
        } finally {
            runCatching { tempFile.delete() }.getOrNull()
        }
    }

    fun uninstall(packId: String): Boolean {
        val removed = loadedProviders.remove(packId)
        (removed as? OcrEngineProvider)?.let { runCatching { it.release() }.getOrNull() }
        (removed as? SpeechEngineProvider)?.let { runCatching { it.release() }.getOrNull() }
        val target = File(File(rootDir, "extensions"), packId)
        if (!target.exists()) return false
        return deleteRecursivelyWritable(target)
    }

    @Synchronized
    fun <T : Any> loadProvider(
        context: Context,
        packId: String,
        expectedType: Class<T>,
    ): T? {
        loadedProviders[packId]?.let { existing ->
            if (expectedType.isInstance(existing)) return expectedType.cast(existing)
        }
        val installed = getInstalled(packId) ?: return null
        val dexFile = File(installed.directory, "classes.dex")
        if (!dexFile.isFile) return null
        // Android 14+ strictly enforces read-only dex before DexClassLoader.
        dexFile.setWritable(false, false)
        val libDir = File(installed.directory, "lib/${ExtensionVerifier.ALLOWED_ABI}")
        val optDir = File(context.codeCacheDir, "ext_opt/$packId").apply { mkdirs() }
        val loader = DexClassLoader(
            dexFile.absolutePath,
            optDir.absolutePath,
            if (libDir.isDirectory) libDir.absolutePath else null,
            context.classLoader,
        )
        val clazz = loader.loadClass(installed.manifest.entryClass)
        val instance = clazz.getDeclaredConstructor().newInstance()
        if (!expectedType.isInstance(instance)) return null
        val typed = expectedType.cast(instance)!!
        val modelDir = File(installed.directory, "models")
        val initOk = when (typed) {
            is OcrEngineProvider -> typed.initialize(modelDir)
            is SpeechEngineProvider -> typed.initialize(modelDir)
            else -> true
        }
        if (!initOk) return null
        loadedProviders[packId] = typed
        return typed
    }

    private fun loadInstalledFrom(dir: File): InstalledExtensionInfo? {
        val manifestFile = File(dir, "manifest.json")
        if (!manifestFile.isFile) return null
        val manifest = runCatching {
            json.decodeFromString(ExtensionPackManifest.serializer(), manifestFile.readText())
        }.getOrNull() ?: return null
        val bytes = dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
        return InstalledExtensionInfo(manifest, dir, bytes)
    }

    private fun deleteRecursivelyWritable(dir: File): Boolean {
        dir.walkBottomUp().forEach { f ->
            runCatching { f.setWritable(true, false) }.getOrNull()
        }
        return dir.deleteRecursively()
    }

    companion object {
        // Placeholder official release signing public key (Ed25519 SPKI Base64);
        // real signing key pair is kept in CI release environment (never committed).
        private const val OFFICIAL_ED25519_SPKI_B64 =
            "MCowBQYDK2VwAyEAf1o7g2r8c4J6pQ9mN2sT5vX8yA1bC4dE7fG0hI3jK6k="

        fun defaultSignatureVerifier(): PackSignatureVerifier =
            ExtensionVerifier.jcaVerifier("Ed25519", OFFICIAL_ED25519_SPKI_B64)

        fun of(context: Context): ExtensionPackManager {
            val verCode = runCatching {
                val info = context.packageManager.getPackageInfo(context.packageName, 0)
                if (android.os.Build.VERSION.SDK_INT >= 28) info.longVersionCode.toInt() else @Suppress("DEPRECATION") info.versionCode
            }.getOrDefault(1)
            return ExtensionPackManager(context.filesDir, verCode)
        }
    }
}

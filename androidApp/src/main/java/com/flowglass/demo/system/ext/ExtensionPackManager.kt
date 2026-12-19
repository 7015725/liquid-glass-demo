package com.flowglass.demo.system.ext

import android.content.Context
import com.flowglass.demo.system.log.DiagnosticLevel
import com.flowglass.demo.system.log.FlowLog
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
                if (outcome is ExtensionVerifier.VerifyOutcome.Invalid) {
                    FlowLog.app(DiagnosticLevel.WARN, "ExtPack", "install rejected: ${outcome.reason}")
                }
                return outcome
            }
            val target = File(base, outcome.manifest.packId)
            releaseCachedProvider(outcome.manifest.packId)
            if (target.exists()) {
                deleteRecursivelyWritable(target)
            }
            if (!staging.renameTo(target)) {
                deleteRecursivelyWritable(staging)
                return ExtensionVerifier.VerifyOutcome.Invalid("激活扩展包目录失败")
            }
            FlowLog.app(
                DiagnosticLevel.INFO,
                "ExtPack",
                "installed ${outcome.manifest.packId} v${outcome.manifest.version} (${outcome.manifest.files.size} files)",
            )
            return outcome
        } catch (error: Throwable) {
            deleteRecursivelyWritable(staging)
            FlowLog.app(DiagnosticLevel.ERROR, "ExtPack", "install exception", error)
            return ExtensionVerifier.VerifyOutcome.Invalid("安装扩展包异常：${error.message ?: error.javaClass.simpleName}")
        }
    }

    fun downloadAndInstall(
        spec: OfficialPackSpec,
        onProgress: (Float) -> Unit = {},
    ): ExtensionVerifier.VerifyOutcome {
        val tempFile = File(rootDir, "dl_${spec.packId}_${System.nanoTime()}.fgpack")
        FlowLog.app(DiagnosticLevel.INFO, "ExtPack", "download start: ${spec.packId} <- ${spec.downloadUrl}")
        return try {
            var currentUrl = spec.downloadUrl
            var conn: HttpURLConnection? = null
            var code = -1
            var hops = 0
            while (hops++ < MAX_REDIRECTS) {
                val c = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 20_000
                    readTimeout = 60_000
                    instanceFollowRedirects = false
                    setRequestProperty("User-Agent", "Flowglass-Extension-Client/1.0")
                    setRequestProperty("Accept", "application/octet-stream, */*")
                }
                code = c.responseCode
                if (code in setOf(301, 302, 303, 307, 308)) {
                    val loc = c.getHeaderField("Location")
                    c.disconnect()
                    if (loc.isNullOrBlank()) break
                    currentUrl = URL(URL(currentUrl), loc).toString()
                    continue
                }
                conn = c
                break
            }
            if (conn == null || code !in 200..299) {
                conn?.disconnect()
                val msg = "下载失败（HTTP $code），请检查网络或改用本地导入 .fgpack"
                FlowLog.app(DiagnosticLevel.WARN, "ExtPack", "${spec.packId}: $msg")
                return ExtensionVerifier.VerifyOutcome.Invalid(msg)
            }
            try {
                val total = conn.contentLengthLong
                var received = 0L
                conn.inputStream.use { input ->
                    tempFile.outputStream().use { out ->
                        val buf = ByteArray(32 * 1024)
                        while (true) {
                            val read = input.read(buf)
                            if (read <= 0) break
                            out.write(buf, 0, read)
                            received += read
                            if (total > 0L) onProgress((received.toFloat() / total).coerceIn(0f, 1f))
                        }
                    }
                }
                FlowLog.app(DiagnosticLevel.INFO, "ExtPack", "downloaded ${spec.packId}: $received bytes")
            } finally {
                conn.disconnect()
            }
            installFromArchive(tempFile)
        } catch (error: Throwable) {
            FlowLog.app(DiagnosticLevel.ERROR, "ExtPack", "download failed: ${spec.packId}", error)
            ExtensionVerifier.VerifyOutcome.Invalid("下载扩展包失败：${error.message ?: error.javaClass.simpleName}")
        } finally {
            runCatching { tempFile.delete() }.getOrNull()
        }
    }

    fun uninstall(packId: String): Boolean {
        releaseCachedProvider(packId)
        val target = File(File(rootDir, "extensions"), packId)
        if (!target.exists()) return false
        return deleteRecursivelyWritable(target)
    }

    fun <T : Any> loadProvider(
        context: Context,
        packId: String,
        expectedType: Class<T>,
    ): T? = synchronized(providerLock) {
        val cacheKey = "${rootDir.absolutePath}::$packId"
        sharedLoadedProviders[cacheKey]?.let { existing ->
            if (expectedType.isInstance(existing)) return expectedType.cast(existing)
        }
        val installed = getInstalled(packId) ?: return null
        val dexFile = File(installed.directory, "classes.dex")
        if (!dexFile.isFile) return null
        // Android 14+ strictly enforces read-only dex/so before DexClassLoader.
        dexFile.setWritable(false, false)
        val libDir = File(installed.directory, "lib/${ExtensionVerifier.ALLOWED_ABI}")
        if (libDir.isDirectory) {
            libDir.listFiles().orEmpty().forEach { so ->
                if (so.isFile) runCatching { so.setWritable(false, false) }.getOrNull()
            }
        }
        val optDir = File(context.codeCacheDir, "ext_opt/$packId").apply { mkdirs() }
        return try {
            val loader = DexClassLoader(
                dexFile.absolutePath,
                optDir.absolutePath,
                if (libDir.isDirectory) libDir.absolutePath else null,
                context.classLoader,
            )
            val clazz = loader.loadClass(installed.manifest.entryClass)
            val instance = clazz.getDeclaredConstructor().newInstance()
            if (!expectedType.isInstance(instance)) {
                FlowLog.app(DiagnosticLevel.ERROR, "ExtPack", "provider type mismatch for $packId: ${instance.javaClass.name}")
                return null
            }
            val typed = expectedType.cast(instance)!!
            val modelDir = File(installed.directory, "models")
            val initOk = when (typed) {
                is OcrEngineProvider -> typed.initialize(modelDir)
                is SpeechEngineProvider -> typed.initialize(modelDir)
                else -> true
            }
            if (!initOk) {
                FlowLog.app(DiagnosticLevel.ERROR, "ExtPack", "provider initialize() returned false for $packId")
                return null
            }
            sharedLoadedProviders[cacheKey] = typed
            FlowLog.app(DiagnosticLevel.INFO, "ExtPack", "loaded provider $packId (${installed.manifest.entryClass})")
            typed
        } catch (error: Throwable) {
            FlowLog.app(DiagnosticLevel.ERROR, "ExtPack", "loadProvider failed for $packId", error)
            null
        }
    }

    private fun releaseCachedProvider(packId: String) = synchronized(providerLock) {
        val cacheKey = "${rootDir.absolutePath}::$packId"
        val removed = sharedLoadedProviders.remove(cacheKey)
        (removed as? OcrEngineProvider)?.let { runCatching { it.release() }.getOrNull() }
        (removed as? SpeechEngineProvider)?.let { runCatching { it.release() }.getOrNull() }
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
        private const val MAX_REDIRECTS = 6
        private val providerLock = Any()
        private val sharedLoadedProviders = mutableMapOf<String, Any>()

        // Official release signing public key (EC P-256 / SHA256withECDSA SPKI Base64; works across Android API 26-37).
        // Corresponding private key is stored strictly outside the repository (~/.flowglass/signing).
        private const val OFFICIAL_ECDSA_P256_SPKI_B64 =
            "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEEQsorr7xYM5YrmCM8Xlyv7HptSWjP5EhCN5la7IiK369Z3vBu7ypHC7XldV6idIHp2puIaEhfRm/SB82EG7QnQ=="

        fun defaultSignatureVerifier(): PackSignatureVerifier =
            ExtensionVerifier.jcaVerifier("SHA256withECDSA", OFFICIAL_ECDSA_P256_SPKI_B64)

        fun of(context: Context): ExtensionPackManager {
            val verCode = runCatching {
                val info = context.packageManager.getPackageInfo(context.packageName, 0)
                if (android.os.Build.VERSION.SDK_INT >= 28) info.longVersionCode.toInt() else @Suppress("DEPRECATION") info.versionCode
            }.getOrDefault(1)
            return ExtensionPackManager(context.filesDir, verCode)
        }
    }
}

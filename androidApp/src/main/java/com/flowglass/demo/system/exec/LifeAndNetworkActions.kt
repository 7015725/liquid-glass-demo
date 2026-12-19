package com.flowglass.demo.system.exec

import android.Manifest
import androidx.annotation.RequiresApi
import android.app.Activity
import android.app.WallpaperManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.hardware.biometrics.BiometricPrompt
import android.location.Address
import android.location.Geocoder
import android.location.Location
import android.location.LocationManager
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.os.Environment
import android.telephony.SmsManager
import androidx.core.content.FileProvider
import com.flowglass.demo.system.Root
import com.flowglass.demo.system.RootInfo
import com.flowglass.demo.system.log.DiagnosticChannel
import com.flowglass.demo.system.log.FlowLog
import com.flowglass.demo.system.log.HttpDirection
import com.flowglass.demo.system.log.HttpLogEntry
import com.flowglass.demo.system.vision.NativeBarcode
import com.flowglass.demo.system.vision.RgbaBuffer
import com.flowglass.demo.system.vision.ScreenVisionActions
import com.flowglass.engine.ExecutionLayer
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.WriterException
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * Runtime handlers for Phase 3B (Download / Share) & Phase 3C (Location, Map, SMS,
 * Wallpaper, Audio Record, Screen-On Time, Biometric Verify, QR Code).
 */
internal object LifeAndNetworkActions {
    private const val MAX_DOWNLOAD_BYTES = 64L * 1024L * 1024L // 64 MB
    private val bgScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val recordLock = Any()
    private var activeRecorder: MediaRecorder? = null
    private var activeRecordFile: File? = null
    private var recordStopJob: Job? = null

    // ── Download File ─────────────────────────────────────────────────────
    suspend fun downloadFile(context: Context, raw: String): TaskOutcome = withContext(Dispatchers.IO) {
        val params = parseActionParams("action.download_file", raw)
        val urlText = params.str("url").trim()
        val fileNameArg = params.str("fileName").trim()
        if (!urlText.startsWith("http://", true) && !urlText.startsWith("https://", true)) {
            return@withContext TaskOutcome(StepStatus.FAILURE, "下载地址必须以 http:// 或 https:// 开头")
        }
        val dir = File(
            context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context.filesDir,
            "Flowglass",
        ).apply { mkdirs() }
        val inferredName = runCatching {
            URL(urlText).path.substringAfterLast('/').takeIf { it.isNotBlank() }
        }.getOrNull()
        val cleanName = (fileNameArg.ifEmpty { inferredName.orEmpty() })
            .replace(Regex("[^A-Za-z0-9._\\-\\u4e00-\\u9fa5]"), "_")
            .trim('_', '.')
            .take(80)
            .takeIf { it.isNotEmpty() && it != "." && it != ".." }
            ?: "download_${System.currentTimeMillis()}.bin"
        val outFile = File(dir, cleanName)
        val canonicalDir = runCatching { dir.canonicalFile }.getOrDefault(dir)
        val canonicalOut = runCatching { outFile.canonicalFile }.getOrDefault(outFile)
        if (canonicalOut.parentFile != canonicalDir) {
            return@withContext TaskOutcome(StepStatus.FAILURE, "下载文件名不合法")
        }
        var conn: HttpURLConnection? = null
        val startedAt = System.nanoTime()
        var lastUrl = urlText
        var finalCode: Int? = null
        var finalHeaders: Map<String, String> = emptyMap()
        try {
            var currentUrl = URL(urlText)
            lastUrl = currentUrl.toString()
            var redirects = 0
            while (true) {
                currentCoroutineContext().ensureActive()
                conn?.disconnect()
                conn = (currentUrl.openConnection() as HttpURLConnection).apply {
                    connectTimeout = 15_000
                    readTimeout = 30_000
                    instanceFollowRedirects = false
                    requestMethod = "GET"
                }
                val code = conn.responseCode
                finalCode = code
                if (code in setOf(301, 302, 303, 307, 308)) {
                    if (redirects >= MAX_DOWNLOAD_REDIRECTS) {
                        recordDownloadHttp(lastUrl, startedAt, statusCode = code, error = "下载重定向次数过多")
                        return@withContext TaskOutcome(StepStatus.FAILURE, "下载重定向次数过多")
                    }
                    val location = conn.getHeaderField("Location")?.trim().orEmpty()
                    if (location.isEmpty()) {
                        recordDownloadHttp(lastUrl, startedAt, statusCode = code, error = "下载失败：重定向缺少目标地址")
                        return@withContext TaskOutcome(StepStatus.FAILURE, "下载失败：重定向缺少目标地址")
                    }
                    val nextUrl = runCatching { URL(currentUrl, location) }.getOrNull()
                        ?: run {
                            recordDownloadHttp(lastUrl, startedAt, statusCode = code, error = "下载失败：重定向地址无效")
                            return@withContext TaskOutcome(StepStatus.FAILURE, "下载失败：重定向地址无效")
                        }
                    val nextProto = nextUrl.protocol.lowercase()
                    if (nextProto != "http" && nextProto != "https") {
                        recordDownloadHttp(
                            lastUrl,
                            startedAt,
                            statusCode = code,
                            error = "下载失败：不支持重定向协议 $nextProto",
                        )
                        return@withContext TaskOutcome(StepStatus.FAILURE, "下载失败：不支持重定向协议 $nextProto")
                    }
                    if (currentUrl.protocol.equals("https", ignoreCase = true) && nextProto != "https") {
                        recordDownloadHttp(
                            lastUrl,
                            startedAt,
                            statusCode = code,
                            error = "下载失败：禁止从 HTTPS 降级重定向至 HTTP",
                        )
                        return@withContext TaskOutcome(StepStatus.FAILURE, "下载失败：禁止从 HTTPS 降级重定向至 HTTP")
                    }
                    currentUrl = nextUrl
                    lastUrl = currentUrl.toString()
                    redirects++
                    continue
                }
                finalHeaders = captureDownloadResponseHeaders(conn)
                if (code !in 200..299) {
                    recordDownloadHttp(lastUrl, startedAt, statusCode = code, responseHeaders = finalHeaders)
                    return@withContext TaskOutcome(StepStatus.FAILURE, "下载失败：HTTP $code")
                }
                break
            }
            var total = 0L
            checkNotNull(conn).inputStream.use { input ->
                FileOutputStream(outFile).use { output ->
                    val buffer = ByteArray(16 * 1024)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val read = input.read(buffer)
                        if (read < 0) break
                        total += read
                        if (total > MAX_DOWNLOAD_BYTES) {
                            runCatching { outFile.delete() }
                            recordDownloadHttp(
                                lastUrl,
                                startedAt,
                                statusCode = finalCode,
                                responseHeaders = finalHeaders,
                                error = "文件超过 64 MB 下载上限",
                            )
                            return@withContext TaskOutcome(StepStatus.FAILURE, "文件超过 64 MB 下载上限")
                        }
                        output.write(buffer, 0, read)
                    }
                }
            }
            recordDownloadHttp(
                lastUrl,
                startedAt,
                statusCode = finalCode,
                responseHeaders = finalHeaders,
            )
            TaskOutcome(
                status = StepStatus.SUCCESS,
                detail = "已下载 ${outFile.name}（${total} 字节）",
                outputs = mapOf(
                    "download.path" to outFile.absolutePath,
                    "download.size" to total,
                ),
            )
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            runCatching { outFile.delete() }
            throw cancelled
        } catch (error: Throwable) {
            runCatching { outFile.delete() }
            recordDownloadHttp(
                lastUrl,
                startedAt,
                statusCode = finalCode,
                responseHeaders = finalHeaders,
                error = error.message ?: error.javaClass.simpleName,
            )
            val host = LocalNetworkGuard.hostOf(lastUrl)
            if (LocalNetworkGuard.needsLocalNetworkPermission(context, host)) {
                return@withContext TaskOutcome(StepStatus.FAILURE, LocalNetworkGuard.PERMISSION_HINT)
            }
            TaskOutcome(StepStatus.FAILURE, "下载失败：${error.message.orEmpty()}")
        } finally {
            conn?.disconnect()
        }
    }

    private fun captureDownloadResponseHeaders(connection: HttpURLConnection): Map<String, String> {
        if (!FlowLog.isChannelEnabled(DiagnosticChannel.HTTP)) return emptyMap()
        if (FlowLog.storeOrNull()?.settings?.httpLogIncludeBodyAndHeaders != true) return emptyMap()
        return runCatching {
            val raw = connection.headerFields ?: return emptyMap()
            buildMap {
                for ((key, values) in raw) {
                    if (!key.isNullOrBlank() && !values.isNullOrEmpty()) {
                        put(key, values.filterNotNull().joinToString(", "))
                    }
                }
            }
        }.getOrDefault(emptyMap())
    }

    private fun recordDownloadHttp(
        url: String,
        startedAt: Long,
        statusCode: Int? = null,
        responseHeaders: Map<String, String> = emptyMap(),
        error: String? = null,
    ) {
        if (!FlowLog.isChannelEnabled(DiagnosticChannel.HTTP)) return
        val includeDetails = FlowLog.storeOrNull()?.settings?.httpLogIncludeBodyAndHeaders == true
        val durationMs = ((System.nanoTime() - startedAt) / 1_000_000L).coerceAtLeast(0L)
        FlowLog.http(
            HttpLogEntry(
                direction = HttpDirection.OUTBOUND,
                method = "GET",
                url = url,
                statusCode = statusCode,
                durationMs = durationMs,
                responseHeaders = if (includeDetails) responseHeaders else emptyMap(),
                error = error,
            ),
        )
    }

    // ── Share Content ─────────────────────────────────────────────────────
    suspend fun shareContent(context: Context, raw: String): TaskOutcome {
        val params = parseActionParams("action.share_content", raw)
        val kind = params.str("kind", "text")
        val content = params.str("content")
        val title = params.str("title", "分享").ifBlank { "分享" }
        if (content.isBlank()) return TaskOutcome(StepStatus.FAILURE, "分享内容不能为空")
        val intent = if (kind == "file") {
            val prepared = withContext(Dispatchers.IO) {
                val src = File(content.trim())
                if (!src.exists() || !src.isFile) {
                    return@withContext null to "找不到待分享文件：${src.absolutePath}"
                }
                if (isBlockedPrivateFile(context, src)) {
                    return@withContext null to "出于安全策略，不允许分享应用内部隐私数据文件"
                }
                if (src.length() > MAX_DOWNLOAD_BYTES) {
                    return@withContext null to "待分享文件超过 64 MB 大小上限"
                }
                runCatching { ensureShareableFile(context, src) to null }
                    .getOrElse { null to "准备分享文件失败：${it.message.orEmpty()}" }
            }
            val shareFile = prepared.first
                ?: return TaskOutcome(StepStatus.FAILURE, prepared.second ?: "准备分享文件失败")
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.logfiles", shareFile)
            Intent(Intent.ACTION_SEND).apply {
                type = guessMimeType(shareFile.name)
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        } else {
            Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, content)
            }
        }
        return withContext(Dispatchers.Main.immediate) {
            val chooser = Intent.createChooser(intent, title).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching {
                context.startActivity(chooser)
                TaskOutcome(StepStatus.SUCCESS, "已拉起系统分享面板")
            }.getOrElse {
                TaskOutcome(StepStatus.FAILURE, "拉起系统分享失败：${it.message.orEmpty()}")
            }
        }
    }

    private fun isPathInside(file: File, dir: File): Boolean {
        val canonicalFile = runCatching { file.canonicalFile }.getOrDefault(file.absoluteFile)
        val canonicalDir = runCatching { dir.canonicalFile }.getOrDefault(dir.absoluteFile)
        val dirPath = canonicalDir.path
        val filePath = canonicalFile.path
        return filePath == dirPath || filePath.startsWith(dirPath + File.separator)
    }

    private fun isBlockedPrivateFile(context: Context, src: File): Boolean {
        val app = context.applicationContext
        val dataRoot = app.filesDir.parentFile ?: return false
        if (!isPathInside(src, dataRoot)) return false
        val allowedPrivateSubdirs = listOf(
            File(app.cacheDir, "shared"),
            File(app.cacheDir, "log-exports"),
            File(app.filesDir, "qrcodes"),
            File(app.filesDir, "recordings"),
            File(app.filesDir, "Flowglass"),
        )
        return allowedPrivateSubdirs.none { isPathInside(src, it) }
    }

    private fun ensureShareableFile(context: Context, src: File): File {
        val app = context.applicationContext
        val allowedRoots = listOfNotNull(
            File(app.cacheDir, "shared"),
            File(app.cacheDir, "log-exports"),
            File(app.filesDir, "qrcodes"),
            File(app.filesDir, "recordings"),
            File(app.filesDir, "Flowglass"),
            app.getExternalFilesDir(null),
        )
        if (allowedRoots.any { root -> isPathInside(src, root) }) {
            return src
        }
        val stagingDir = File(app.cacheDir, "shared").apply { mkdirs() }
        pruneStagingDir(stagingDir)
        val safeName = src.name
            .replace(Regex("[^A-Za-z0-9._\\-\\u4e00-\\u9fa5]"), "_")
            .trim('_', '.')
            .take(80)
            .ifEmpty { "shared_${System.currentTimeMillis()}.bin" }
        val copy = File(stagingDir, safeName)
        src.copyTo(copy, overwrite = true)
        return copy
    }

    private fun pruneStagingDir(stagingDir: File) {
        val cutoff = System.currentTimeMillis() - 60 * 60_000L
        val files = stagingDir.listFiles()?.filter { it.isFile }?.sortedByDescending { it.lastModified() }
            ?: return
        files.forEachIndexed { index, file ->
            if (index >= 8 || file.lastModified() < cutoff) {
                runCatching { file.delete() }
            }
        }
    }

    private fun guessMimeType(name: String): String = when (name.substringAfterLast('.', "").lowercase()) {
        "png" -> "image/png"
        "jpg", "jpeg" -> "image/jpeg"
        "webp" -> "image/webp"
        "gif" -> "image/gif"
        "mp4" -> "video/mp4"
        "m4a", "mp3", "aac" -> "audio/*"
        "pdf" -> "application/pdf"
        "txt", "log", "json", "md" -> "text/plain"
        else -> "*/*"
    }

    // ── Get Location ──────────────────────────────────────────────────────
    @Suppress("MissingPermission", "DEPRECATION")
    suspend fun getLocation(context: Context, raw: String): TaskOutcome = withContext(Dispatchers.IO) {
        val granted = context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            context.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (!granted) return@withContext TaskOutcome(StepStatus.FAILURE, "缺少位置信息权限")
        val lm = context.getSystemService(LocationManager::class.java)
            ?: return@withContext TaskOutcome(StepStatus.FAILURE, "定位服务不可用")
        val providers = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER, LocationManager.PASSIVE_PROVIDER)
        val best: Location = providers.mapNotNull { provider ->
            runCatching { lm.getLastKnownLocation(provider) }.getOrNull()
        }.maxByOrNull { it.time }
            ?: return@withContext TaskOutcome(StepStatus.FAILURE, "暂无可用定位数据，请确认系统定位已开启")

        val lat = String.format(Locale.US, "%.6f", best.latitude)
        val lng = String.format(Locale.US, "%.6f", best.longitude)
        val resolveAddr = parseActionParams("action.get_location", raw).str("resolveAddress", "on") == "on"
        val address = if (resolveAddr) {
            reverseGeocode(context, best.latitude, best.longitude)
        } else ""
        TaskOutcome(
            status = StepStatus.SUCCESS,
            detail = if (address.isNotEmpty()) "$lat, $lng（$address）" else "$lat, $lng",
            outputs = mapOf(
                "location.lat" to lat,
                "location.lng" to lng,
                "location.address" to address,
            ),
        )
    }

    private suspend fun reverseGeocode(context: Context, lat: Double, lng: Double): String {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            return reverseGeocodeAsync(context, lat, lng)
        }
        return runCatching {
            Geocoder(context, Locale.getDefault()).getFromLocation(lat, lng, 1)
                ?.firstOrNull()?.getAddressLine(0).orEmpty()
        }.getOrDefault("")
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private suspend fun reverseGeocodeAsync(context: Context, lat: Double, lng: Double): String {
        val geocoder = Geocoder(context, Locale.getDefault())
        return withTimeoutOrNull(4_000L) {
            suspendCancellableCoroutine { continuation ->
                try {
                    geocoder.getFromLocation(
                        lat,
                        lng,
                        1,
                        object : Geocoder.GeocodeListener {
                            override fun onGeocode(addresses: MutableList<Address>) {
                                if (continuation.isActive) {
                                    continuation.resume(addresses.firstOrNull()?.getAddressLine(0).orEmpty())
                                }
                            }

                            override fun onError(errorMessage: String?) {
                                if (continuation.isActive) continuation.resume("")
                            }
                        },
                    )
                } catch (_: Throwable) {
                    if (continuation.isActive) continuation.resume("")
                }
            }
        } ?: ""
    }

    // ── Map Navigate ──────────────────────────────────────────────────────
    suspend fun mapNavigate(context: Context, raw: String): TaskOutcome =
        withContext(Dispatchers.Main.immediate) {
            val params = parseActionParams("action.map_navigate", raw)
            val provider = params.str("provider", "system")
            val dest = params.str("destination").trim()
            val travel = params.str("travelMode", "drive")
            if (dest.isEmpty()) return@withContext TaskOutcome(StepStatus.FAILURE, "目的地不能为空")
            val encoded = URLEncoder.encode(dest, "UTF-8")
            val coords = dest.split(',', '，').mapNotNull { it.trim().toDoubleOrNull() }
                .takeIf { it.size == 2 }
            val primaryUri = when (provider) {
                "amap" -> {
                    val t = when (travel) { "transit" -> 1; "walk" -> 2; else -> 0 }
                    if (coords != null) "amapuri://route/plan/?dlat=${coords[0]}&dlon=${coords[1]}&dev=0&t=$t"
                    else "amapuri://route/plan/?dname=$encoded&dev=0&t=$t"
                }
                "baidu" -> {
                    val mode = when (travel) { "transit" -> "transit"; "walk" -> "walking"; else -> "driving" }
                    if (coords != null) "baidumap://map/direction?destination=${coords[0]},${coords[1]}&mode=$mode"
                    else "baidumap://map/direction?destination=$encoded&mode=$mode"
                }
                else -> {
                    if (coords != null) "geo:${coords[0]},${coords[1]}?q=${coords[0]},${coords[1]}"
                    else "geo:0,0?q=$encoded"
                }
            }
            val fallbackUri = if (coords != null) "geo:${coords[0]},${coords[1]}?q=${coords[0]},${coords[1]}"
            else "geo:0,0?q=$encoded"

            val started = runCatching {
                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(primaryUri)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                true
            }.getOrElse {
                runCatching {
                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(fallbackUri)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    true
                }.getOrDefault(false)
            }
            if (started) TaskOutcome(StepStatus.SUCCESS, "已发起导航：$dest")
            else TaskOutcome(StepStatus.FAILURE, "未找到可用的地图应用")
        }

    // ── Send SMS ──────────────────────────────────────────────────────────
    suspend fun sendSms(context: Context, raw: String): TaskOutcome {
        val params = parseActionParams("action.send_sms", raw)
        val mode = params.str("mode", "draft")
        val recipient = params.str("recipient").trim()
        val body = params.str("body")
        if (recipient.isEmpty()) return TaskOutcome(StepStatus.FAILURE, "收件人号码不能为空")
        if (body.isEmpty()) return TaskOutcome(StepStatus.FAILURE, "短信内容不能为空")

        if (mode == "draft") {
            return withContext(Dispatchers.Main.immediate) {
                val intent = Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:${Uri.encode(recipient)}")).apply {
                    putExtra("sms_body", body)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                runCatching {
                    context.startActivity(intent)
                    TaskOutcome(StepStatus.SUCCESS, "已打开短信草稿：$recipient")
                }.getOrElse {
                    TaskOutcome(StepStatus.FAILURE, "无法打开短信应用：${it.message.orEmpty()}")
                }
            }
        }

        if (context.checkSelfPermission(Manifest.permission.SEND_SMS) != PackageManager.PERMISSION_GRANTED) {
            return TaskOutcome(StepStatus.FAILURE, "后台直发短信缺少「发送短信」权限（或改用打开短信草稿模式）")
        }
        return withContext(Dispatchers.IO) {
            runCatching {
                val sms = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    context.getSystemService(SmsManager::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    SmsManager.getDefault()
                } ?: return@withContext TaskOutcome(StepStatus.FAILURE, "系统短信服务不可用")
                val parts = sms.divideMessage(body)
                if (parts.size > 1) {
                    sms.sendMultipartTextMessage(recipient, null, parts, null, null)
                } else {
                    sms.sendTextMessage(recipient, null, body, null, null)
                }
                TaskOutcome(StepStatus.SUCCESS, "已发送短信给 $recipient")
            }.getOrElse {
                TaskOutcome(StepStatus.FAILURE, "发送短信失败：${it.message.orEmpty()}")
            }
        }
    }

    // ── Set Wallpaper ─────────────────────────────────────────────────────
    suspend fun setWallpaper(context: Context, raw: String): TaskOutcome = withContext(Dispatchers.IO) {
        val params = parseActionParams("action.set_wallpaper", raw)
        val path = params.str("path").trim()
        val target = params.str("target", "both")
        if (path.isEmpty()) return@withContext TaskOutcome(StepStatus.FAILURE, "图片路径不能为空")
        val file = File(path)
        if (!file.exists() || !file.isFile) {
            return@withContext TaskOutcome(StepStatus.FAILURE, "找不到图片文件：$path")
        }
        val bitmap = decodeSampledBitmap(file, maxDim = 2560)
            ?: return@withContext TaskOutcome(StepStatus.FAILURE, "无法解码图片：$path")
        try {
            val wm = WallpaperManager.getInstance(context)
            val flags = when (target) {
                "home" -> WallpaperManager.FLAG_SYSTEM
                "lock" -> WallpaperManager.FLAG_LOCK
                else -> WallpaperManager.FLAG_SYSTEM or WallpaperManager.FLAG_LOCK
            }
            wm.setBitmap(bitmap, null, true, flags)
            TaskOutcome(StepStatus.SUCCESS, "壁纸已设置（${file.name}）")
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            TaskOutcome(StepStatus.FAILURE, "设置壁纸失败：${error.message.orEmpty()}")
        } finally {
            bitmap.recycle()
        }
    }

    // ── Audio Record ──────────────────────────────────────────────────────
    fun audioRecord(context: Context, raw: String): TaskOutcome {
        val params = parseActionParams("action.audio_record", raw)
        val op = params.str("operation", "start")
        val maxMs = params.longVal("maxDuration", 60_000L).coerceIn(3_000L, 60 * 60_000L)
        if (op == "stop") {
            val savedPath = stopRecordingInternal()
            return if (savedPath != null) {
                TaskOutcome(
                    status = StepStatus.SUCCESS,
                    detail = "已停止录音：${File(savedPath).name}",
                    outputs = mapOf("audio.path" to savedPath),
                )
            } else {
                TaskOutcome(StepStatus.SUCCESS, "当前没有正在进行的录音", outputs = mapOf("audio.path" to ""))
            }
        }
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            return TaskOutcome(StepStatus.FAILURE, "缺少麦克风录音权限")
        }
        return synchronized(recordLock) {
            stopRecordingLocked()
            val dir = File(
                context.getExternalFilesDir(Environment.DIRECTORY_MUSIC) ?: context.filesDir,
                "recordings",
            ).apply { mkdirs() }
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            val outFile = File(dir, "rec_$stamp.m4a")
            val recorder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                MediaRecorder(context)
            } else {
                @Suppress("DEPRECATION")
                MediaRecorder()
            }
            runCatching {
                recorder.setAudioSource(MediaRecorder.AudioSource.MIC)
                recorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                recorder.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                recorder.setAudioEncodingBitRate(96_000)
                recorder.setAudioSamplingRate(44_100)
                recorder.setOutputFile(outFile.absolutePath)
                recorder.prepare()
                recorder.start()
                activeRecorder = recorder
                activeRecordFile = outFile
                recordStopJob = bgScope.launch {
                    delay(maxMs)
                    stopRecordingInternal()
                }
                TaskOutcome(
                    status = StepStatus.SUCCESS,
                    detail = "已开始录音：${outFile.name}",
                    outputs = mapOf("audio.path" to outFile.absolutePath),
                )
            }.getOrElse { error ->
                runCatching { recorder.release() }
                runCatching { outFile.delete() }
                TaskOutcome(StepStatus.FAILURE, "启动录音失败：${error.message.orEmpty()}")
            }
        }
    }

    private fun stopRecordingInternal(): String? = synchronized(recordLock) { stopRecordingLocked() }

    private fun stopRecordingLocked(): String? {
        recordStopJob?.cancel()
        recordStopJob = null
        val rec = activeRecorder ?: return null
        val file = activeRecordFile
        activeRecorder = null
        activeRecordFile = null
        runCatching { rec.stop() }
        runCatching { rec.release() }
        return file?.absolutePath
    }

    // ── Get Screen On Time ────────────────────────────────────────────────
    fun getScreenOnTime(context: Context): TaskOutcome {
        val snapshot = ScreenOnTimeTracker.todaySnapshot(context)
        val minutes = snapshot.minutes
        val formatted = if (minutes >= 60L) {
            "${minutes / 60L} 小时 ${minutes % 60L} 分钟（共 $minutes 分钟）"
        } else {
            "$minutes 分钟"
        }
        val suffix = if (snapshot.fromUsageStats) "" else "（未授予使用情况访问权限，当前仅统计应用运行期间）"
        return TaskOutcome(
            status = StepStatus.SUCCESS,
            detail = "今日累计亮屏 $formatted$suffix",
            outputs = mapOf("screen.on_minutes" to minutes),
        )
    }

    // ── Biometric Verify ──────────────────────────────────────────────────
    suspend fun biometricVerify(context: Context, raw: String): TaskOutcome {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            return TaskOutcome(StepStatus.FAILURE, "生物识别验证需要 Android 9 及以上", mapOf("biometric.passed" to false))
        }
        val params = parseActionParams("action.biometric_verify", raw)
        val title = params.str("title", "身份验证").ifBlank { "身份验证" }
        val subtitle = params.str("subtitle", "请验证指纹或面容以继续执行")
        val requestId = BiometricBridge.nextId()
        val deferred = CompletableDeferred<Pair<Boolean, String>>()
        BiometricBridge.pending[requestId] = deferred
        val app = context.applicationContext
        val notifId = (0x5B00_0000 or (requestId.toInt() and 0x00FF_FFFF))
        val notifManager = app.getSystemService(android.app.NotificationManager::class.java)
        try {
            val intent = Intent(app, BiometricPromptActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                putExtra(BiometricPromptActivity.EXTRA_REQUEST_ID, requestId)
                putExtra(BiometricPromptActivity.EXTRA_TITLE, title)
                putExtra(BiometricPromptActivity.EXTRA_SUBTITLE, subtitle)
            }
            val inForeground = isProcessForeground(app)
            if (!inForeground) {
                postBiometricFallbackNotification(app, notifManager, notifId, title, subtitle, intent)
            }
            withContext(Dispatchers.Main.immediate) {
                runCatching { app.startActivity(intent) }
            }
            val result = withTimeoutOrNull(60_000L) { deferred.await() }
                ?: (false to if (inForeground) "生物识别验证超时" else "生物识别验证超时（后台拉起可能被系统拦截，可点击通知完成验证）")
            return TaskOutcome(
                status = if (result.first) StepStatus.SUCCESS else StepStatus.FAILURE,
                detail = result.second,
                outputs = mapOf("biometric.passed" to result.first),
            )
        } catch (error: Throwable) {
            if (error is kotlinx.coroutines.CancellationException) throw error
            return TaskOutcome(
                StepStatus.FAILURE,
                "启动生物识别失败：${error.message.orEmpty()}",
                mapOf("biometric.passed" to false),
            )
        } finally {
            BiometricBridge.cancel(requestId)
            runCatching { notifManager?.cancel(notifId) }
        }
    }

    private fun isProcessForeground(context: Context): Boolean {
        val am = context.getSystemService(android.app.ActivityManager::class.java) ?: return false
        val processes = runCatching { am.runningAppProcesses }.getOrNull() ?: return false
        val myPid = android.os.Process.myPid()
        val mine = processes.firstOrNull { it.pid == myPid } ?: return false
        return mine.importance == android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
    }

    private fun postBiometricFallbackNotification(
        context: Context,
        manager: android.app.NotificationManager?,
        notifId: Int,
        title: String,
        subtitle: String,
        intent: Intent,
    ) {
        if (manager == null) return
        val channelId = "flowglass_biometric_prompt"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            if (manager.getNotificationChannel(channelId) == null) {
                manager.createNotificationChannel(
                    android.app.NotificationChannel(
                        channelId,
                        "身份验证请求",
                        android.app.NotificationManager.IMPORTANCE_HIGH,
                    ),
                )
            }
        }
        val pi = android.app.PendingIntent.getActivity(
            context,
            notifId,
            intent,
            android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE,
        )
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            android.app.Notification.Builder(context, channelId)
        } else {
            @Suppress("DEPRECATION")
            android.app.Notification.Builder(context)
        }
        val notification = builder
            .setSmallIcon(com.flowglass.demo.R.mipmap.ic_launcher)
            .setContentTitle(title)
            .setContentText(subtitle.ifBlank { "轻点此通知以完成生物识别验证" })
            .setContentIntent(pi)
            .setAutoCancel(true)
            .build()
        runCatching { manager.notify(notifId, notification) }
    }

    // ── QR Code Generate & Decode (ZXing Core + Native zxing-cpp) ────────
    suspend fun qrCode(
        context: Context,
        raw: String,
        preferredLayer: ExecutionLayer = ExecutionLayer.NORMAL,
        root: RootInfo? = null,
    ): TaskOutcome = withContext(Dispatchers.IO) {
        val params = parseActionParams("action.qr_code", raw)
        val op = params.str("operation", "generate")
        val content = params.str("content")
        val size = params.intVal("size", 512).coerceIn(128, 2048)
        when (op) {
            "decode_screen" -> decodeQrScreen(
                context = context,
                preferredLayer = preferredLayer,
                root = root,
            )
            "decode" -> {
                if (content.isBlank()) {
                    TaskOutcome(StepStatus.FAILURE, "图片路径或 content:// URI 不能为空")
                } else {
                    decodeQrFile(context = context, path = content.trim(), root = root)
                }
            }
            else -> {
                if (content.isBlank()) {
                    TaskOutcome(StepStatus.FAILURE, "内容或图片路径不能为空")
                } else {
                    generateQrFile(context, content, size)
                }
            }
        }
    }

    suspend fun qrCodeRoot(context: Context, raw: String, root: RootInfo): TaskOutcome =
        qrCode(context = context, raw = raw, preferredLayer = ExecutionLayer.ROOT, root = root)

    internal const val QR_MAX_UTF8_BYTES = 2_953

    internal fun generateQrFile(context: Context, text: String, size: Int): TaskOutcome {
        val utf8Bytes = text.toByteArray(Charsets.UTF_8).size
        if (utf8Bytes > QR_MAX_UTF8_BYTES) {
            return TaskOutcome(
                StepStatus.FAILURE,
                "生成二维码失败：内容过长（当前 $utf8Bytes 字节，二维码上限约 $QR_MAX_UTF8_BYTES 字节），请精简内容后重试",
            )
        }
        val ecLevel = if (utf8Bytes > 1_000) ErrorCorrectionLevel.L else ErrorCorrectionLevel.M
        val hints = mapOf(
            EncodeHintType.CHARACTER_SET to "UTF-8",
            EncodeHintType.MARGIN to 1,
            EncodeHintType.ERROR_CORRECTION to ecLevel,
        )
        return runCatching {
            val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size, hints)
            val width = matrix.width
            val height = matrix.height
            val pixels = IntArray(width * height)
            for (y in 0 until height) {
                val rowOffset = y * width
                for (x in 0 until width) {
                    pixels[rowOffset + x] = if (matrix[x, y]) Color.BLACK else Color.WHITE
                }
            }
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            bitmap.setPixels(pixels, 0, width, 0, 0, width, height)
            val dir = File(
                context.getExternalFilesDir(Environment.DIRECTORY_PICTURES) ?: context.filesDir,
                "qrcodes",
            ).apply { mkdirs() }
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date())
            val outFile = File(dir, "qr_$stamp.png")
            try {
                FileOutputStream(outFile).use { fos ->
                    bitmap.compress(Bitmap.CompressFormat.PNG, 100, fos)
                }
            } finally {
                bitmap.recycle()
            }
            TaskOutcome(
                status = StepStatus.SUCCESS,
                detail = "已生成二维码：${outFile.name}",
                outputs = mapOf(
                    "qr.text" to text,
                    "qr.path" to outFile.absolutePath,
                    "qr.format" to "QR_CODE",
                    "qr.count" to 1L,
                    "qr.x" to -1L,
                    "qr.y" to -1L,
                ),
            )
        }.getOrElse { error ->
            val msg = error.message.orEmpty()
            val detail = if (error is WriterException && msg.contains("Data too big", ignoreCase = true)) {
                "生成二维码失败：内容过长（当前 $utf8Bytes 字节，超出二维码编码容量），请精简内容后重试"
            } else {
                "生成二维码失败：$msg"
            }
            TaskOutcome(StepStatus.FAILURE, detail)
        }
    }

    internal fun decodeQrFile(path: String): TaskOutcome =
        decodeQrBitmapFile(path = path, bitmap = loadDirectQrBitmap(path))

    internal suspend fun decodeQrFile(
        context: Context,
        path: String,
        root: RootInfo? = null,
    ): TaskOutcome = withContext(Dispatchers.IO) {
        val trimmed = path.trim()
        val bitmap = loadQrBitmap(context, trimmed, root)
            ?: return@withContext TaskOutcome(
                StepStatus.FAILURE,
                if (trimmed.startsWith("content://")) {
                    "无法读取或解码图片 URI：$trimmed"
                } else {
                    "找不到或无法解码图片：$trimmed（若位于系统相册/截图目录，需要已授权 Root 或改用 content:// URI）"
                },
            )
        decodeQrBitmapFile(path = trimmed, bitmap = bitmap)
    }

    internal suspend fun decodeQrScreen(
        context: Context,
        preferredLayer: ExecutionLayer = ExecutionLayer.NORMAL,
        root: RootInfo? = null,
        frameProvider: suspend () -> RgbaBuffer? = {
            ScreenVisionActions.captureScreenRgba(context, null, preferredLayer, root)
        },
    ): TaskOutcome = withContext(Dispatchers.IO) {
        val frame = frameProvider()
            ?: return@withContext TaskOutcome(
                StepStatus.FAILURE,
                if (preferredLayer == ExecutionLayer.ROOT) {
                    "Root 截屏识别二维码失败"
                } else {
                    "屏幕截屏失败：识别屏幕二维码需要已启用无障碍服务（Android 11+）或 Root"
                },
            )
        val decoded = NativeBarcode.decodeRgba(
            rgba = frame.rgba,
            width = frame.width,
            height = frame.height,
            tryHarder = true,
            tryRotate = true,
            tryInvert = true,
            maxSymbols = 8,
        )
        if (decoded.isEmpty()) {
            return@withContext TaskOutcome(
                status = StepStatus.FAILURE,
                detail = "当前屏幕未识别到二维码或条形码",
                outputs = mapOf(
                    "qr.text" to "",
                    "qr.path" to "",
                    "qr.format" to "",
                    "qr.count" to 0L,
                    "qr.x" to -1L,
                    "qr.y" to -1L,
                ),
            )
        }
        val first = decoded.first()
        val absX = if (first.centerX >= 0) frame.offsetX + first.centerX else -1
        val absY = if (first.centerY >= 0) frame.offsetY + first.centerY else -1
        val suffix = if (decoded.size > 1) "（共 ${decoded.size} 个码）" else ""
        TaskOutcome(
            status = StepStatus.SUCCESS,
            detail = "识别屏幕 ${first.format}：${first.text.take(80)}$suffix",
            outputs = mapOf(
                "qr.text" to first.text,
                "qr.path" to "",
                "qr.format" to first.format,
                "qr.count" to decoded.size.toLong(),
                "qr.x" to absX.toLong(),
                "qr.y" to absY.toLong(),
            ),
        )
    }

    private fun loadDirectQrBitmap(path: String): Bitmap? {
        val file = File(path)
        if (!file.exists() || !file.isFile) return null
        return decodeSampledBitmap(file, maxDim = 2048)
    }

    private suspend fun loadQrBitmap(context: Context, path: String, explicitRoot: RootInfo?): Bitmap? {
        if (path.isEmpty()) return null
        if (path.startsWith("content://")) {
            return runCatching {
                context.contentResolver.openInputStream(Uri.parse(path))?.use { stream ->
                    decodeSampledStream(stream.readBytes(), maxDim = 2048)
                }
            }.getOrNull()
        }
        val file = File(path)
        if (file.isFile && file.canRead()) {
            decodeSampledBitmap(file, maxDim = 2048)?.let { return it }
        }
        val root = explicitRoot ?: runCatching { Root.check(request = false) }.getOrNull()
        if (root?.granted == true) {
            val tmp = File(context.cacheDir, "fg_qr_${System.nanoTime()}.img")
            try {
                val src = shellQuote(path)
                val dst = shellQuote(tmp.absolutePath)
                val res = RootSessions.run(root, "cp $src $dst && chmod 644 $dst", timeoutMs = 5_000)
                if (!res.timedOut && tmp.exists() && tmp.length() > 0L) {
                    return decodeSampledBitmap(tmp, maxDim = 2048)
                }
            } finally {
                runCatching { tmp.delete() }.getOrNull()
            }
        }
        return null
    }

    private fun decodeQrBitmapFile(path: String, bitmap: Bitmap?): TaskOutcome {
        if (bitmap == null) {
            val file = File(path)
            return if (!path.startsWith("content://") && (!file.exists() || !file.isFile)) {
                TaskOutcome(StepStatus.FAILURE, "找不到图片文件：$path")
            } else {
                TaskOutcome(StepStatus.FAILURE, "无法解码图片：$path")
            }
        }
        return try {
            val rgba = ScreenVisionActions.bitmapToRgba(bitmap)
            val decoded = NativeBarcode.decodeRgba(
                rgba = rgba.rgba,
                width = rgba.width,
                height = rgba.height,
                tryHarder = true,
                tryRotate = true,
                tryInvert = true,
                maxSymbols = 8,
            )
            if (decoded.isEmpty()) {
                TaskOutcome(
                    status = StepStatus.FAILURE,
                    detail = "图片中未识别到二维码",
                    outputs = mapOf(
                        "qr.text" to "",
                        "qr.path" to path,
                        "qr.format" to "",
                        "qr.count" to 0L,
                        "qr.x" to -1L,
                        "qr.y" to -1L,
                    ),
                )
            } else {
                val first = decoded.first()
                val suffix = if (decoded.size > 1) "（共 ${decoded.size} 个码）" else ""
                TaskOutcome(
                    status = StepStatus.SUCCESS,
                    detail = "二维码内容：${first.text.take(80)}$suffix",
                    outputs = mapOf(
                        "qr.text" to first.text,
                        "qr.path" to if (path.startsWith("content://")) path else File(path).absolutePath,
                        "qr.format" to first.format,
                        "qr.count" to decoded.size.toLong(),
                        "qr.x" to first.centerX.toLong(),
                        "qr.y" to first.centerY.toLong(),
                    ),
                )
            }
        } catch (_: Throwable) {
            TaskOutcome(StepStatus.FAILURE, "图片中未识别到二维码")
        } finally {
            bitmap.recycle()
        }
    }

    private fun decodeSampledStream(bytes: ByteArray, maxDim: Int): Bitmap? {
        if (bytes.isEmpty()) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val width = bounds.outWidth
        val height = bounds.outHeight
        var sampleSize = 1
        if (width > 0 && height > 0 && maxDim > 0) {
            while ((width / sampleSize) > maxDim || (height / sampleSize) > maxDim) {
                sampleSize *= 2
            }
        }
        val opts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
    }

    private const val MAX_DOWNLOAD_REDIRECTS = 5
}

internal fun decodeSampledBitmap(file: File, maxDim: Int): Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.absolutePath, bounds)
    val width = bounds.outWidth
    val height = bounds.outHeight
    var sampleSize = 1
    if (width > 0 && height > 0 && maxDim > 0) {
        while ((width / sampleSize) > maxDim || (height / sampleSize) > maxDim) {
            sampleSize *= 2
        }
    }
    val opts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
    return BitmapFactory.decodeFile(file.absolutePath, opts)
}

internal object BiometricBridge {
    private val seq = AtomicLong(1L)
    val pending = ConcurrentHashMap<Long, CompletableDeferred<Pair<Boolean, String>>>()
    private val cancelCallbacks = ConcurrentHashMap<Long, () -> Unit>()

    fun nextId(): Long = seq.getAndIncrement()

    fun registerCancel(id: Long, onCancel: () -> Unit): Boolean {
        if (!pending.containsKey(id)) return false
        cancelCallbacks[id] = onCancel
        if (!pending.containsKey(id)) {
            cancelCallbacks.remove(id, onCancel)
            return false
        }
        return true
    }

    fun unregisterCancel(id: Long) {
        cancelCallbacks.remove(id)
    }

    fun complete(id: Long, passed: Boolean, detail: String) {
        cancelCallbacks.remove(id)
        pending.remove(id)?.complete(passed to detail)
    }

    fun cancel(id: Long) {
        pending.remove(id)
        cancelCallbacks.remove(id)?.invoke()
    }
}

/**
 * Transparent non-exported Activity hosting the native Android 9+ BiometricPrompt dialog.
 */
class BiometricPromptActivity : Activity() {
    private var requestId: Long = -1L
    private var completed = false
    private val cancelSignal = CancellationSignal()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestId = intent.getLongExtra(EXTRA_REQUEST_ID, -1L)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P || requestId < 0L) {
            finishWith(false, "当前系统不支持生物识别弹窗")
            return
        }
        if (!BiometricBridge.registerCancel(requestId) { runOnUiThread { cancelFromHost() } }) {
            completed = true
            finish()
            return
        }
        val title = intent.getStringExtra(EXTRA_TITLE).orEmpty().ifBlank { "身份验证" }
        val subtitle = intent.getStringExtra(EXTRA_SUBTITLE).orEmpty()
        try {
            val prompt = BiometricPrompt.Builder(this)
                .setTitle(title)
                .apply { if (subtitle.isNotBlank()) setSubtitle(subtitle) }
                .setNegativeButton("取消", mainExecutor) { _, _ ->
                    finishWith(false, "用户已取消生物识别验证")
                }
                .build()
            prompt.authenticate(
                cancelSignal,
                mainExecutor,
                object : BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult?) {
                        finishWith(true, "生物识别验证通过")
                    }

                    override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) {
                        finishWith(false, errString?.toString().orEmpty().ifBlank { "生物识别验证失败" })
                    }

                    override fun onAuthenticationFailed() {
                        // System prompt remains visible for retry.
                    }
                },
            )
        } catch (error: Throwable) {
            finishWith(false, "无法调起生物识别：${error.message.orEmpty()}")
        }
    }

    override fun onDestroy() {
        if (requestId >= 0L) {
            BiometricBridge.unregisterCancel(requestId)
            if (!completed) {
                BiometricBridge.complete(requestId, false, "生物识别界面已关闭")
            }
        }
        super.onDestroy()
    }

    private fun cancelFromHost() {
        if (completed) return
        completed = true
        runCatching { cancelSignal.cancel() }
        if (!isFinishing && !isDestroyed) finish()
    }

    private fun finishWith(passed: Boolean, detail: String) {
        if (!completed) {
            completed = true
            BiometricBridge.complete(requestId, passed, detail)
        }
        if (!isFinishing && !isDestroyed) finish()
    }

    companion object {
        const val EXTRA_REQUEST_ID = "req_id"
        const val EXTRA_TITLE = "title"
        const val EXTRA_SUBTITLE = "subtitle"
    }
}

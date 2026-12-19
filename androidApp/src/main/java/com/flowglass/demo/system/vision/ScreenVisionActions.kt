package com.flowglass.demo.system.vision

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import com.flowglass.demo.system.FlowAccessibilityService
import com.flowglass.demo.system.Root
import com.flowglass.demo.system.RootInfo
import com.flowglass.demo.system.exec.RootSessions
import com.flowglass.demo.system.exec.StepStatus
import com.flowglass.demo.system.exec.TaskOutcome
import com.flowglass.demo.system.exec.parseActionParams
import com.flowglass.demo.system.exec.shellQuote
import com.flowglass.demo.system.exec.str
import com.flowglass.demo.system.privileged.CaptureFormat
import com.flowglass.demo.system.privileged.CaptureRegion
import com.flowglass.demo.system.privileged.CaptureSpec
import com.flowglass.demo.system.privileged.PrivilegedBackend
import com.flowglass.demo.system.privileged.PrivilegedDaemons
import com.flowglass.demo.system.privileged.PrivilegedResult
import com.flowglass.engine.ExecutionLayer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteBuffer

internal data class RgbaBuffer(
    val width: Int,
    val height: Int,
    val rgba: ByteArray,
    val offsetX: Int = 0,
    val offsetY: Int = 0,
)

internal data class GrayBuffer(
    val width: Int,
    val height: Int,
    val gray: ByteArray,
    val offsetX: Int = 0,
    val offsetY: Int = 0,
)

/**
 * Runtime handlers for Phase 3 native vision actions and conditions (`action.find_image`,
 * `condition.screen_image_exists`, `condition.screen_region_stable`).
 */
internal object ScreenVisionActions {

    internal fun parseRegion(raw: String): CaptureRegion? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        val parts = trimmed.split(',', '，').mapNotNull { it.trim().toIntOrNull() }
        if (parts.size != 4) return null
        return CaptureRegion(parts[0], parts[1], parts[2], parts[3])
    }

    internal fun bitmapToRgba(bitmap: Bitmap, region: CaptureRegion? = null): RgbaBuffer {
        val sw = if (bitmap.config == Bitmap.Config.ARGB_8888) bitmap else bitmap.copy(Bitmap.Config.ARGB_8888, false)
        val cropped: Bitmap
        val offsetX: Int
        val offsetY: Int
        if (region != null) {
            val l = region.left.coerceIn(0, sw.width - 1)
            val t = region.top.coerceIn(0, sw.height - 1)
            val r = region.right.coerceIn(l, sw.width - 1)
            val b = region.bottom.coerceIn(t, sw.height - 1)
            offsetX = l
            offsetY = t
            cropped = Bitmap.createBitmap(sw, l, t, (r - l + 1).coerceAtLeast(1), (b - t + 1).coerceAtLeast(1))
        } else {
            offsetX = 0
            offsetY = 0
            cropped = sw
        }
        return try {
            val buf = ByteBuffer.allocate(cropped.width * cropped.height * 4)
            cropped.copyPixelsToBuffer(buf)
            RgbaBuffer(cropped.width, cropped.height, buf.array(), offsetX, offsetY)
        } finally {
            if (cropped !== sw && !cropped.isRecycled) cropped.recycle()
            if (sw !== bitmap && !sw.isRecycled) sw.recycle()
        }
    }

    internal suspend fun captureScreenRgba(
        context: Context,
        region: CaptureRegion?,
        preferredLayer: ExecutionLayer?,
        explicitRoot: RootInfo? = null,
    ): RgbaBuffer? = withContext(Dispatchers.IO) {
        suspend fun viaRoot(): RgbaBuffer? {
            val root = explicitRoot ?: runCatching { Root.check(request = false) }.getOrNull()
            if (root?.granted != true) return null
            val fast = PrivilegedDaemons.captureScreen(
                root = root,
                format = CaptureFormat.RAW_RGBA,
                region = region,
                timeoutMs = 6_000L,
            )
            if (fast is PrivilegedResult.Ok) {
                val frame = fast.value
                return RgbaBuffer(
                    width = frame.width,
                    height = frame.height,
                    rgba = frame.bytes,
                    offsetX = if (frame.offsetX != 0 || frame.offsetY != 0) frame.offsetX else (region?.left?.coerceAtLeast(0) ?: 0),
                    offsetY = if (frame.offsetX != 0 || frame.offsetY != 0) frame.offsetY else (region?.top?.coerceAtLeast(0) ?: 0),
                )
            }
            val tmp = File(context.cacheDir, "fg_vision_${System.nanoTime()}.png")
            return try {
                val q = shellQuote(tmp.absolutePath)
                val res = RootSessions.run(root, "screencap -p $q && chmod 644 $q", timeoutMs = 8_000)
                if (res.timedOut || !tmp.exists() || tmp.length() <= 0L) return null
                val bmp = BitmapFactory.decodeFile(tmp.absolutePath) ?: return null
                try {
                    bitmapToRgba(bmp, region)
                } finally {
                    bmp.recycle()
                }
            } finally {
                runCatching { tmp.delete() }.getOrNull()
            }
        }

        fun viaA11y(): RgbaBuffer? {
            val bmp = FlowAccessibilityService.instance?.captureFullBitmap() ?: return null
            return try {
                bitmapToRgba(bmp, region)
            } finally {
                bmp.recycle()
            }
        }

        suspend fun viaShizuku(): RgbaBuffer? {
            val backend = PrivilegedDaemons.shizukuBackendOrNull() ?: return null
            val fast = backend.captureScreen(
                CaptureSpec(
                    format = CaptureFormat.RAW_RGBA,
                    region = region,
                ),
                timeoutMs = 6_000L,
            )
            if (fast is PrivilegedResult.Ok) {
                val frame = fast.value
                if (frame.bytes.size >= frame.width * frame.height * 4) {
                    return RgbaBuffer(
                        width = frame.width,
                        height = frame.height,
                        rgba = frame.bytes,
                        offsetX = if (frame.offsetX != 0 || frame.offsetY != 0) frame.offsetX else (region?.left?.coerceAtLeast(0) ?: 0),
                        offsetY = if (frame.offsetX != 0 || frame.offsetY != 0) frame.offsetY else (region?.top?.coerceAtLeast(0) ?: 0),
                    )
                }
            }
            return null
        }

        when (preferredLayer) {
            ExecutionLayer.ROOT -> viaRoot()
            ExecutionLayer.NORMAL -> viaShizuku() ?: viaA11y()
            else -> viaRoot() ?: viaShizuku() ?: viaA11y()
        }
    }

    private suspend fun loadTemplateRgba(
        context: Context,
        path: String,
        explicitRoot: RootInfo? = null,
    ): RgbaBuffer? {
        val trimmed = path.trim()
        if (trimmed.isEmpty()) return null
        // 1. Support SAF / MediaStore content:// URIs without requiring storage permissions.
        if (trimmed.startsWith("content://")) {
            val bmp = runCatching {
                context.contentResolver.openInputStream(Uri.parse(trimmed))?.use { stream ->
                    BitmapFactory.decodeStream(stream)
                }
            }.getOrNull() ?: return null
            return try {
                bitmapToRgba(bmp, null)
            } finally {
                bmp.recycle()
            }
        }
        // 2. Direct POSIX file read (app-private directories or readable external files).
        val file = File(trimmed)
        if (file.isFile && file.canRead()) {
            val bmp = BitmapFactory.decodeFile(file.absolutePath)
            if (bmp != null) {
                return try {
                    bitmapToRgba(bmp, null)
                } finally {
                    bmp.recycle()
                }
            }
        }
        // 3. Scoped-storage fallback: when Root is already granted, copy read-only to cacheDir.
        val root = explicitRoot ?: runCatching { Root.check(request = false) }.getOrNull()
        if (root?.granted == true) {
            val tmp = File(context.cacheDir, "fg_tpl_${System.nanoTime()}.img")
            return try {
                val src = shellQuote(trimmed)
                val dst = shellQuote(tmp.absolutePath)
                val res = RootSessions.run(root, "cp $src $dst && chmod 644 $dst", timeoutMs = 5_000)
                if (res.timedOut || !tmp.exists() || tmp.length() <= 0L) return null
                val bmp = BitmapFactory.decodeFile(tmp.absolutePath) ?: return null
                try {
                    bitmapToRgba(bmp, null)
                } finally {
                    bmp.recycle()
                }
            } finally {
                runCatching { tmp.delete() }.getOrNull()
            }
        }
        return null
    }

    suspend fun findImageNormal(context: Context, raw: String): TaskOutcome =
        findImage(context, raw, ExecutionLayer.NORMAL, null)

    suspend fun findImageRoot(context: Context, raw: String, root: RootInfo): TaskOutcome =
        findImage(context, raw, ExecutionLayer.ROOT, root)

    private suspend fun findImage(
        context: Context,
        raw: String,
        layer: ExecutionLayer,
        root: RootInfo?,
    ): TaskOutcome = withContext(Dispatchers.IO) {
        val params = parseActionParams("action.find_image", raw)
        val templatePath = params.str("templatePath").trim()
        if (templatePath.isEmpty()) {
            return@withContext TaskOutcome(StepStatus.FAILURE, "模板图片路径不能为空")
        }
        val regionRaw = params.str("region").trim()
        val region = if (regionRaw.isNotEmpty()) {
            parseRegion(regionRaw) ?: return@withContext TaskOutcome(
                StepStatus.FAILURE,
                "查找区域格式应为 left,top,right,bottom",
            )
        } else {
            null
        }
        val threshold = (params.str("threshold", "85").toDoubleOrNull() ?: 85.0)
            .let { if (it > 1.0) it / 100.0 else it }
            .coerceIn(0.3, 1.0)
        val tapOnFound = params.str("tapOnFound", "off") == "on"

        val template = loadTemplateRgba(context, templatePath, root)
            ?: return@withContext TaskOutcome(
                StepStatus.FAILURE,
                "无法读取模板图片：$templatePath（若位于系统相册/截图目录，需要已授权 Root 或改用应用私有路径/content://）",
            )
        val screen = captureScreenRgba(context, region, layer, root)
            ?: return@withContext TaskOutcome(
                StepStatus.FAILURE,
                if (layer == ExecutionLayer.ROOT) "Root 截屏找图失败" else "无障碍截屏找图失败（需要 Android 11+）",
            )
        if (template.width > screen.width || template.height > screen.height) {
            return@withContext TaskOutcome(
                StepStatus.FAILURE,
                "模板图片尺寸（${template.width}×${template.height}）大于查找画面（${screen.width}×${screen.height}），请先裁剪目标区域",
            )
        }

        val match = NativeVision.findTemplate(
            screenRgba = screen.rgba,
            screenWidth = screen.width,
            screenHeight = screen.height,
            templateRgba = template.rgba,
            templateWidth = template.width,
            templateHeight = template.height,
            threshold = threshold,
        )
        val centerX = if (match.found) screen.offsetX + match.x + template.width / 2 else -1
        val centerY = if (match.found) screen.offsetY + match.y + template.height / 2 else -1
        if (match.found && tapOnFound) {
            if (layer == ExecutionLayer.ROOT && root != null) {
                val tapped = PrivilegedDaemons.tap(root, centerX.toFloat(), centerY.toFloat(), 50L, 5_000L)
                if (tapped !is PrivilegedResult.Ok) {
                    RootSessions.run(root, "input tap $centerX $centerY", timeoutMs = 5_000)
                }
            } else {
                FlowAccessibilityService.instance?.dispatchTap(centerX.toFloat(), centerY.toFloat(), 50L)
            }
        }
        val scorePct = (match.score * 100.0).toInt()
        TaskOutcome(
            status = StepStatus.SUCCESS,
            detail = if (match.found) {
                "找到目标图像：($centerX, $centerY)，相似度 $scorePct%" + if (tapOnFound) "，已点击" else ""
            } else {
                "未找到匹配图像（最高相似度 $scorePct%）"
            },
            outputs = mapOf(
                "image.found" to match.found,
                "image.x" to centerX.toLong(),
                "image.y" to centerY.toLong(),
                "image.score" to scorePct.toLong(),
            ),
        )
    }

    /** Synchronous host hook for `condition.screen_image_exists`. */
    fun screenImageExists(
        context: Context,
        templatePath: String,
        threshold: Double,
        regionRaw: String,
        layer: ExecutionLayer?,
    ): Boolean? {
        val template = runBlocking { loadTemplateRgba(context, templatePath, null) } ?: return false
        val region = parseRegion(regionRaw)
        val screen = runBlocking { captureScreenRgba(context, region, layer) } ?: return null
        val match = NativeVision.findTemplate(
            screenRgba = screen.rgba,
            screenWidth = screen.width,
            screenHeight = screen.height,
            templateRgba = template.rgba,
            templateWidth = template.width,
            templateHeight = template.height,
            threshold = threshold.coerceIn(0.3, 1.0),
        )
        return match.found
    }

    /** Root-only grayscale fast path (`RAW_GRAY`, optional 1/2 or 1/4 downscale) for frame diffing. */
    internal suspend fun captureScreenGray(
        context: Context,
        region: CaptureRegion?,
        preferredLayer: ExecutionLayer?,
        explicitRoot: RootInfo? = null,
        scaleDiv: Int = 1,
    ): GrayBuffer? = withContext(Dispatchers.IO) {
        val root = explicitRoot ?: runCatching { Root.check(request = false) }.getOrNull()
        val backend: PrivilegedBackend = when {
            root?.granted == true -> PrivilegedDaemons.backend(root)
            preferredLayer != ExecutionLayer.ROOT ->
                PrivilegedDaemons.shizukuBackendOrNull() ?: return@withContext null
            else -> return@withContext null
        }
        val fast = backend.captureScreen(
            CaptureSpec(
                format = CaptureFormat.RAW_GRAY,
                region = region,
                scaleDiv = if (scaleDiv in setOf(2, 4)) scaleDiv else 1,
            ),
            timeoutMs = 6_000L,
        )
        if (fast is PrivilegedResult.Ok) {
            val frame = fast.value
            val expected = frame.width * frame.height
            if (frame.bytes.size >= expected) {
                return@withContext GrayBuffer(
                    width = frame.width,
                    height = frame.height,
                    gray = frame.bytes,
                    offsetX = frame.offsetX,
                    offsetY = frame.offsetY,
                )
            }
        }
        null
    }

    internal fun grayDiffRatio(
        grayA: ByteArray,
        grayB: ByteArray,
        width: Int,
        height: Int,
        channelThreshold: Int = 12,
    ): Double {
        val total = width * height
        if (width <= 0 || height <= 0 || grayA.size < total || grayB.size < total) return 1.0
        var changed = 0
        for (i in 0 until total) {
            val diff = kotlin.math.abs((grayA[i].toInt() and 0xFF) - (grayB[i].toInt() and 0xFF))
            if (diff > channelThreshold) changed++
        }
        return changed.toDouble() / total.toDouble()
    }

    /** Synchronous host hook for `condition.screen_region_stable`. */
    fun screenRegionStable(
        context: Context,
        intervalMs: Long,
        maxDiffPercent: Int,
        regionRaw: String,
        layer: ExecutionLayer?,
    ): Boolean? = runBlocking {
        val region = parseRegion(regionRaw)
        val maxDiff = maxDiffPercent.coerceIn(0, 100).toDouble()
        if (layer == ExecutionLayer.ROOT ||
            (layer == ExecutionLayer.NORMAL && PrivilegedDaemons.shizukuBackendOrNull() != null)
        ) {
            // Daemon-side crop + 1/2 grayscale downscale over the fast channel for ROOT/Shizuku loops.
            val first = captureScreenGray(context, region, layer, scaleDiv = 2)
            if (first != null) {
                delay(intervalMs.coerceIn(100L, 5_000L))
                val second = captureScreenGray(context, region, layer, scaleDiv = 2) ?: return@runBlocking null
                if (first.width != second.width || first.height != second.height) return@runBlocking false
                val ratio = grayDiffRatio(first.gray, second.gray, first.width, first.height)
                return@runBlocking (ratio * 100.0) <= maxDiff
            }
        }
        val first = captureScreenRgba(context, region, layer) ?: return@runBlocking null
        delay(intervalMs.coerceIn(100L, 5_000L))
        val second = captureScreenRgba(context, region, layer) ?: return@runBlocking null
        if (first.width != second.width || first.height != second.height) return@runBlocking false
        val diffRatio = NativeVision.regionDiffRatio(first.rgba, second.rgba, first.width, first.height)
        (diffRatio * 100.0) <= maxDiff
    }
}

package com.flowglass.demo.system.quicktile

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.drawable.Icon
import androidx.core.graphics.PathParser
import com.flowglass.demo.R
import com.flowglass.demo.ui.IconCatalog

/**
 * Renders any [IconCatalog] vector icon into a crisp monochrome alpha-mask [Bitmap] / [Icon]
 * suitable for Android Quick Settings tiles so SystemUI can tint active/inactive states natively.
 */
internal object QuickTileIconRenderer {
    private const val DEFAULT_SIZE_PX = 72
    private const val VIEWPORT = 24f
    private const val OPTICAL_INSET_RATIO = 0.08f
    private const val MAX_CACHE_ENTRIES = 32

    private val bitmapCache = object : LinkedHashMap<String, Bitmap>(MAX_CACHE_ENTRIES, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Bitmap>?): Boolean =
            size > MAX_CACHE_ENTRIES
    }

    fun renderBitmap(
        context: Context,
        iconId: String?,
        sizePx: Int = DEFAULT_SIZE_PX,
    ): Bitmap? {
        val cleanId = iconId?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val cacheKey = "$cleanId@$sizePx"
        synchronized(bitmapCache) {
            bitmapCache[cacheKey]?.takeIf { !it.isRecycled }?.let { return it }
        }
        val rawPaths = IconCatalog.rawPathsFor(context.applicationContext, cleanId) ?: return null
        if (rawPaths.isEmpty()) return null
        val bitmap = rasterize(rawPaths, sizePx) ?: return null
        synchronized(bitmapCache) {
            bitmapCache[cacheKey] = bitmap
        }
        return bitmap
    }

    fun renderIcon(context: Context, iconId: String?): Icon {
        val bitmap = renderBitmap(context, iconId)
        return if (bitmap != null) {
            Icon.createWithBitmap(bitmap)
        } else {
            Icon.createWithResource(context.applicationContext, R.drawable.ic_launcher_foreground)
        }
    }

    internal fun rasterize(rawPaths: List<String>, sizePx: Int = DEFAULT_SIZE_PX): Bitmap? {
        if (rawPaths.isEmpty() || sizePx <= 0) return null
        val inset = sizePx * OPTICAL_INSET_RATIO
        val drawSpan = sizePx - inset * 2f
        val scale = drawSpan / VIEWPORT
        val matrix = Matrix().apply {
            setScale(scale, scale)
            postTranslate(inset, inset)
        }
        val bitmap = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.FILL
        }
        val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = 2f * scale
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        var drewAny = false
        for (raw in rawPaths) {
            if (raw.length < 3) continue
            val filled = raw.startsWith("f:")
            val path = runCatching {
                PathParser.createPathFromPathData(raw.substring(2))
            }.getOrNull() ?: continue
            path.transform(matrix)
            canvas.drawPath(path, if (filled) fillPaint else strokePaint)
            drewAny = true
        }
        return if (drewAny) bitmap else {
            bitmap.recycle()
            null
        }
    }
}

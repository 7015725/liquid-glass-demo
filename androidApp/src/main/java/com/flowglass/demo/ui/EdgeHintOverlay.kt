package com.flowglass.demo.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import com.flowglass.demo.system.FlowAccessibilityService

/** The 12 visible edge thirds, in the same order as ShortX's hint palette. */
internal enum class EdgeHintSegment(
    val color: Int,
    val side: Side,
    val part: Int,
) {
    LEFT_TOP(0xFFFF5145.toInt(), Side.LEFT, 0),
    LEFT_CENTER(0xFF00BBDF.toInt(), Side.LEFT, 1),
    LEFT_BOTTOM(0xFFF8B62E.toInt(), Side.LEFT, 2),
    RIGHT_TOP(0xFFF02D7D.toInt(), Side.RIGHT, 0),
    RIGHT_CENTER(0xFF1A9431.toInt(), Side.RIGHT, 1),
    RIGHT_BOTTOM(0xFF4586F3.toInt(), Side.RIGHT, 2),
    TOP_LEFT(0xFFEB4334.toInt(), Side.TOP, 0),
    TOP_CENTER(0xFFFBBD06.toInt(), Side.TOP, 1),
    TOP_RIGHT(0xFF35AA53.toInt(), Side.TOP, 2),
    BOTTOM_LEFT(0xFFFFDC00.toInt(), Side.BOTTOM, 0),
    BOTTOM_CENTER(0xFFC88C32.toInt(), Side.BOTTOM, 1),
    BOTTOM_RIGHT(0xFF1C7670.toInt(), Side.BOTTOM, 2),
    ;

    enum class Side { LEFT, RIGHT, TOP, BOTTOM }
}

/**
 * Geometry for the settings preview. It deliberately follows FlowGlass's runtime semantics, not
 * ShortX's drawing code: thickness is a fraction of each edge axis, and the active length is one
 * centered span split into three equal parts. Corners may overlap; left/right are drawn last so
 * the picture matches the classifier's left/right priority.
 */
internal object EdgeHintGeometry {
    data class Band(
        val segment: EdgeHintSegment,
        val left: Float,
        val top: Float,
        val right: Float,
        val bottom: Float,
    )

    fun bands(
        width: Float,
        height: Float,
        thickness: Float,
        length: Float,
    ): List<Band> {
        if (width <= 0f || height <= 0f) return emptyList()
        val t = thickness.coerceIn(0.01f, 0.25f)
        val l = length.coerceIn(0.1f, 1f)
        val spanStart = (1f - l) / 2f
        val xThickness = width * t
        val yThickness = height * t
        val spanWidth = width * l
        val spanHeight = height * l
        val horizontalPart = spanWidth / 3f
        val verticalPart = spanHeight / 3f

        val top = EdgeHintSegment.entries.groupBy { it.side }[EdgeHintSegment.Side.TOP]!!
        val bottom = EdgeHintSegment.entries.groupBy { it.side }[EdgeHintSegment.Side.BOTTOM]!!
        val left = EdgeHintSegment.entries.groupBy { it.side }[EdgeHintSegment.Side.LEFT]!!
        val right = EdgeHintSegment.entries.groupBy { it.side }[EdgeHintSegment.Side.RIGHT]!!

        return buildList {
            // Top/bottom first, then left/right: the latter wins at corners, matching the
            // classifier's edge priority.
            for (part in 0..2) {
                val x = spanStart * width + part * horizontalPart
                add(Band(top[part], x, 0f, x + horizontalPart, yThickness))
                add(Band(bottom[part], x, height - yThickness, x + horizontalPart, height))
            }
            for (part in 0..2) {
                val y = spanStart * height + part * verticalPart
                add(Band(left[part], 0f, y, xThickness, y + verticalPart))
                add(Band(right[part], width - xThickness, y, width, y + verticalPart))
            }
        }
    }
}

internal class EdgeHintView(context: Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    var thickness = 0.06f
    var length = 1f

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val bands = EdgeHintGeometry.bands(
            width = width.toFloat(),
            height = height.toFloat(),
            thickness = thickness,
            length = length,
        )
        for (band in bands) {
            paint.color = band.segment.color
            paint.alpha = 0xB8
            canvas.drawRect(band.left, band.top, band.right, band.bottom, paint)
        }
    }
}

internal class EdgeHintOverlay(context: Context) : FrameLayout(context) {
    private val hint = EdgeHintView(context)

    init {
        addView(hint, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    fun update(thickness: Float, length: Float) {
        hint.thickness = thickness
        hint.length = length
        hint.invalidate()
    }

    fun layoutParams(type: Int): WindowManager.LayoutParams {
        val flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
        return WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            type,
            flags,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            if (Build.VERSION.SDK_INT >= 28) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            }
            if (Build.VERSION.SDK_INT >= 30) {
                setFitInsetsTypes(0)
            }
            title = "FlowGlassEdgeHint"
        }
    }
}

/**
 * Shows the 12-band preview for a few seconds while the settings sliders move. It prefers the
 * accessibility overlay (covers system bars), then falls back to SYSTEM_ALERT_WINDOW. It never
 * uses ShortX's TYPE_SYSTEM_OVERLAY, which a normal app cannot add.
 */
internal class EdgeHintController(private val appContext: Context) {
    private val handler = Handler(Looper.getMainLooper())
    private var overlay: EdgeHintOverlay? = null
    private var windowManager: WindowManager? = null
    private var windowType = 0
    private val hide = Runnable { detach() }

    fun canPreview(): Boolean =
        FlowAccessibilityService.instance != null || Settings.canDrawOverlays(appContext)

    fun show(thickness: Float, length: Float, durationMs: Long = 2_600L) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            handler.post { show(thickness, length, durationMs) }
            return
        }
        val target = resolveTarget()
        if (target == null) return
        if (overlay != null && (target.type != windowType || target.manager !== windowManager)) {
            detach()
        }
        if (overlay == null) {
            val added = addOverlay(target)
            if (!added && target.type == WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY) {
                // Some ROMs reject accessibility overlays even with a live service. Fall back
                // to the app overlay when the user granted it.
                if (Settings.canDrawOverlays(appContext)) {
                    addOverlay(
                        Target(
                            appContext,
                            appContext.getSystemService(WindowManager::class.java),
                            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                        ),
                    )
                }
            }
        }
        val current = overlay ?: return
        current.update(thickness, length)
        handler.removeCallbacks(hide)
        handler.postDelayed(hide, durationMs)
    }

    fun detach() {
        handler.removeCallbacks(hide)
        val current = overlay ?: return
        runCatching { windowManager?.removeViewImmediate(current) }
        overlay = null
        windowManager = null
        windowType = 0
    }

    private fun addOverlay(target: Target): Boolean {
        val manager = target.manager ?: return false
        val candidate = EdgeHintOverlay(target.context)
        val added = runCatching {
            manager.addView(candidate, candidate.layoutParams(target.type))
        }.isSuccess
        if (!added) return false
        overlay = candidate
        windowManager = manager
        windowType = target.type
        return true
    }

    private fun resolveTarget(): Target? {
        FlowAccessibilityService.instance?.let { service ->
            return Target(
                service,
                service.getSystemService(WindowManager::class.java),
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            )
        }
        if (!Settings.canDrawOverlays(appContext)) return null
        return Target(
            appContext,
            appContext.getSystemService(WindowManager::class.java),
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        )
    }

    private data class Target(
        val context: Context,
        val manager: WindowManager?,
        val type: Int,
    )
}

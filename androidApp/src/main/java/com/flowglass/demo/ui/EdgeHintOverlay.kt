package com.flowglass.demo.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import com.flowglass.demo.system.FlowAccessibilityService
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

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

internal data class EdgeHintThemeColors(
    val activeColor: Int,
    val referenceColor: Int,
    val outwardColor: Int,
    val haloColor: Int,
    val dotCoreColor: Int,
)

internal class EdgeHintView(context: Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val arrowPath = Path()
    private val dashEffect by lazy {
        val d = resources.displayMetrics.density.coerceAtLeast(1f)
        DashPathEffect(floatArrayOf(9f * d, 6f * d), 0f)
    }

    var thickness = 0.06f
    var length = 1f
    private var previewSpec: EdgeGesturePreviewSpec? = null
    private var themeColors: EdgeHintThemeColors? = null
    private var motionPhase = 0f
    private var motionAnimator: ValueAnimator? = null

    fun showAllBands(nextThickness: Float, nextLength: Float) {
        thickness = nextThickness
        length = nextLength
        previewSpec = null
        themeColors = null
        stopMotion()
        invalidate()
    }

    fun showSpec(spec: EdgeGesturePreviewSpec, colors: EdgeHintThemeColors) {
        thickness = spec.clampedThickness
        length = spec.clampedActiveLength
        previewSpec = spec
        themeColors = colors
        if (spec.direction != EdgePreviewDirection.ANY) {
            startMotion()
        } else {
            stopMotion()
        }
        invalidate()
    }

    fun stopMotion() {
        motionAnimator?.cancel()
        motionAnimator = null
        motionPhase = 0f
    }

    private fun startMotion() {
        if (motionAnimator != null) return
        val motionOk = runCatching {
            Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f
        }.getOrDefault(true)
        if (!motionOk) {
            stopMotion()
            return
        }
        motionAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = MotionTokens.EdgeHintPhaseMs
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.RESTART
            interpolator = DecelerateInterpolator(1.3f)
            addUpdateListener { anim ->
                motionPhase = anim.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    override fun onDetachedFromWindow() {
        stopMotion()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val spec = previewSpec
        val colors = themeColors
        if (spec == null || colors == null) {
            val bands = EdgeHintGeometry.bands(w, h, thickness, length)
            for (band in bands) {
                paint.color = band.segment.color
                paint.alpha = 0xB8
                canvas.drawRect(band.left, band.top, band.right, band.bottom, paint)
            }
            return
        }
        drawFilteredPreview(canvas, w, h, spec, colors)
    }

    private fun drawFilteredPreview(
        canvas: Canvas,
        w: Float,
        h: Float,
        spec: EdgeGesturePreviewSpec,
        colors: EdgeHintThemeColors,
    ) {
        val density = resources.displayMetrics.density.coerceAtLeast(1f)
        val bands = EdgeHintGeometry.bands(w, h, spec.clampedThickness, spec.clampedActiveLength)
        val activeSegments = EdgeGesturePreviewGeometry.activeSegments(spec)
        val referenceSegments = EdgeGesturePreviewGeometry.referenceSegments(spec)

        // 1) Faint reference thirds on the same selected edge(s) so 1/3 boundaries are clear.
        strokePaint.pathEffect = null
        strokePaint.strokeWidth = 1.5f * density
        for (band in bands) {
            if (band.segment !in referenceSegments) continue
            paint.color = colors.referenceColor
            paint.alpha = 0x26
            canvas.drawRect(band.left, band.top, band.right, band.bottom, paint)

            strokePaint.color = colors.referenceColor
            strokePaint.alpha = 0x80
            canvas.drawRect(band.left, band.top, band.right, band.bottom, strokePaint)
        }

        // 2) Vivid active edge band(s).
        val borderStroke = 2.5f * density
        val borderInset = borderStroke / 2f
        strokePaint.strokeWidth = borderStroke
        for (band in bands) {
            if (band.segment !in activeSegments) continue
            paint.color = colors.activeColor
            paint.alpha = 0x9C
            canvas.drawRect(band.left, band.top, band.right, band.bottom, paint)

            strokePaint.color = colors.activeColor
            strokePaint.alpha = 0xF2
            canvas.drawRect(
                band.left + borderInset,
                band.top + borderInset,
                band.right - borderInset,
                band.bottom - borderInset,
                strokePaint,
            )
        }

        // 3) Directional swipe arrow(s) — drawn only after the user picks a concrete direction.
        val vectors = EdgeGesturePreviewGeometry.vectors(spec, w, h)
        if (vectors.isEmpty()) return

        val haloWidth = 10f * density
        val shaftWidth = 5f * density
        val headLength = 16f * density
        val startHaloRadius = 9f * density
        val startRadius = 6f * density
        val startCoreRadius = 2.5f * density

        for (v in vectors) {
            val baseColor = if (v.outward) colors.outwardColor else colors.activeColor
            val dist = hypot((v.endX - v.startX).toDouble(), (v.endY - v.startY).toDouble()).toFloat()
            val angle = atan2((v.endY - v.startY).toDouble(), (v.endX - v.startX).toDouble())
            val cosA = cos(angle).toFloat()
            val sinA = sin(angle).toFloat()
            // Pull shaft end slightly back so rounded cap stays cleanly inside the arrowhead.
            val shaftBackoff = (headLength * 0.55f).coerceAtMost(dist * 0.45f)
            val shaftEndX = v.endX - cosA * shaftBackoff
            val shaftEndY = v.endY - sinA * shaftBackoff

            // Contrast halo under shaft + start anchor
            strokePaint.pathEffect = null
            strokePaint.color = colors.haloColor
            strokePaint.alpha = 0xC8
            strokePaint.strokeWidth = haloWidth
            canvas.drawLine(v.startX, v.startY, shaftEndX, shaftEndY, strokePaint)
            paint.color = colors.haloColor
            paint.alpha = 0xD8
            canvas.drawCircle(v.startX, v.startY, startHaloRadius, paint)

            // Main directional shaft
            strokePaint.pathEffect = if (v.outward) dashEffect else null
            strokePaint.color = baseColor
            strokePaint.alpha = 0xF5
            strokePaint.strokeWidth = shaftWidth
            canvas.drawLine(v.startX, v.startY, shaftEndX, shaftEndY, strokePaint)
            strokePaint.pathEffect = null

            // Start touch anchor
            paint.color = baseColor
            paint.alpha = 0xFF
            canvas.drawCircle(v.startX, v.startY, startRadius, paint)
            paint.color = colors.dotCoreColor
            paint.alpha = 0xFF
            canvas.drawCircle(v.startX, v.startY, startCoreRadius, paint)

            // Solid triangular arrowhead with crisp contrast halo
            val spread = Math.toRadians(28.0)
            val tip1X = v.endX - (headLength * cos(angle - spread)).toFloat()
            val tip1Y = v.endY - (headLength * sin(angle - spread)).toFloat()
            val tip2X = v.endX - (headLength * cos(angle + spread)).toFloat()
            val tip2Y = v.endY - (headLength * sin(angle + spread)).toFloat()
            arrowPath.reset()
            arrowPath.moveTo(v.endX, v.endY)
            arrowPath.lineTo(tip1X, tip1Y)
            arrowPath.lineTo(tip2X, tip2Y)
            arrowPath.close()

            strokePaint.color = colors.haloColor
            strokePaint.alpha = 0xD0
            strokePaint.strokeWidth = 3f * density
            canvas.drawPath(arrowPath, strokePaint)

            paint.color = baseColor
            paint.alpha = 0xFF
            canvas.drawPath(arrowPath, paint)

            // Smooth moving guide pulse gliding from start to end
            val progress = (motionPhase / 0.82f).coerceIn(0f, 1f)
            val pulseAlpha = if (motionPhase > 0.86f) {
                (((1f - motionPhase) / 0.14f).coerceIn(0f, 1f) * 255f).toInt()
            } else {
                255
            }
            val dotX = v.startX + (v.endX - v.startX) * progress
            val dotY = v.startY + (v.endY - v.startY) * progress
            paint.color = colors.haloColor
            paint.alpha = (pulseAlpha * 0.7f).toInt()
            canvas.drawCircle(dotX, dotY, 7.5f * density, paint)
            paint.color = baseColor
            paint.alpha = pulseAlpha
            canvas.drawCircle(dotX, dotY, 5f * density, paint)
            paint.color = colors.dotCoreColor
            paint.alpha = pulseAlpha
            canvas.drawCircle(dotX, dotY, 2.2f * density, paint)
        }
    }
}

internal class EdgeHintOverlay(context: Context) : FrameLayout(context) {
    private val hint = EdgeHintView(context)

    init {
        addView(hint, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
    }

    fun update(thickness: Float, length: Float) {
        hint.showAllBands(thickness, length)
    }

    fun updateSpec(spec: EdgeGesturePreviewSpec, colors: EdgeHintThemeColors) {
        hint.showSpec(spec, colors)
    }

    fun stop() {
        hint.stopMotion()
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
        val current = ensureOverlay() ?: return
        current.update(thickness, length)
        scheduleHide(durationMs)
    }

    fun showSpec(
        spec: EdgeGesturePreviewSpec,
        colors: EdgeHintThemeColors,
        durationMs: Long = 2_600L,
    ) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            handler.post { showSpec(spec, colors, durationMs) }
            return
        }
        val current = ensureOverlay() ?: return
        current.updateSpec(spec, colors)
        scheduleHide(durationMs)
    }

    fun detach() {
        handler.removeCallbacks(hide)
        val current = overlay ?: return
        current.stop()
        runCatching { windowManager?.removeViewImmediate(current) }
        overlay = null
        windowManager = null
        windowType = 0
    }

    private fun ensureOverlay(): EdgeHintOverlay? {
        val target = resolveTarget() ?: return null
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
        return overlay
    }

    private fun scheduleHide(durationMs: Long) {
        handler.removeCallbacks(hide)
        handler.postDelayed(hide, durationMs)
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

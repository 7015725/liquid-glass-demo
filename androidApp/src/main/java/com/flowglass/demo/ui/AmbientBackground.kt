package com.flowglass.demo.ui

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import kotlin.math.cos
import kotlin.math.sin
import kotlinx.coroutines.isActive
import androidx.compose.runtime.withFrameNanos

/**
 * Low-frequency ambient colour behind the whole page.
 *
 * Liquid glass needs something to refract; a flat page background made the lens, vibrancy and
 * chromatic edge invisible. The blobs stay under 10% alpha so opaque cards keep their contrast,
 * while the gaps, the top bar and the floating navigation get visible colour and texture to bend.
 */
@Composable
fun AmbientBackground(modifier: Modifier = Modifier) {
    val motion = rememberMotionEnabled()
    val t by produceState(0f, motion) {
        if (!motion) {
            value = 0f
            return@produceState
        }
        val start = withFrameNanos { it }
        var lastUpdate = start
        while (isActive) {
            withFrameNanos { now ->
                // Ambient motion is low-frequency; 30 fps is enough and keeps three full-screen
                // radial gradients from running at 120 Hz.
                if (now - lastUpdate >= 33_000_000L) {
                    lastUpdate = now
                    value = (now - start) / 1_000_000_000f
                }
            }
        }
    }
    val dark = C.dark
    // Strong enough that blur and refraction have something to bend; cards stay opaque, so this
    // only affects the margins, the top bar and the area behind the floating navigation.
    val primary = if (dark) C.Primary.copy(alpha = 0.22f) else C.Primary.copy(alpha = 0.16f)
    val good = if (dark) C.Good.copy(alpha = 0.14f) else C.Good.copy(alpha = 0.10f)
    val warm = if (dark) C.Mid.copy(alpha = 0.12f) else C.Mid.copy(alpha = 0.07f)
    val primarySoft = primary.copy(alpha = primary.alpha * 0.6f)

    Canvas(modifier) {
        drawRect(C.Bg)
        val drift = if (motion) t else 0f
        fun blob(color: Color, cx: Float, cy: Float, radius: Float, phase: Float) {
            val center = Offset(
                cx * size.width + sin(drift * 0.045f + phase) * size.width * 0.08f,
                cy * size.height + cos(drift * 0.038f + phase * 1.7f) * size.height * 0.06f,
            )
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(color, color.copy(alpha = 0f)),
                    center = center,
                    radius = radius,
                ),
                radius = radius,
                center = center,
            )
        }
        blob(primary, 0.12f, 0.06f, size.maxDimension * 0.80f, 0.4f)
        blob(good, 0.95f, 0.18f, size.maxDimension * 0.62f, 2.1f)
        blob(warm, 0.55f, 1.00f, size.maxDimension * 0.70f, 4.0f)
        // Second cool blob behind the bottom bar so the nav and sheets refract more than one hue.
        blob(primarySoft, 0.08f, 0.92f, size.maxDimension * 0.58f, 5.3f)
    }
}

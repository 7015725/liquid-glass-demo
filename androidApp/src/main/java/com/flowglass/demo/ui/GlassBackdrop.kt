package com.flowglass.demo.ui

import androidx.compose.runtime.compositionLocalOf
import com.kyant.backdrop.Backdrop

/**
 * Page-level backdrop available to deeply nested glass controls (sliders, segmented controls).
 * Null outside a glass host so components can fall back to an opaque surface instead of drawing
 * an empty refraction.
 */
val LocalGlassBackdrop = compositionLocalOf<Backdrop?> { null }

package com.flowglass.demo.ui

import androidx.compose.foundation.border
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import com.kyant.backdrop.BackdropEffectScope
import com.kyant.backdrop.isRenderEffectSupported
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.colorControls
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.effects.runtimeShaderEffect
import com.kyant.backdrop.effects.vibrancy
import com.kyant.backdrop.highlight.Highlight
import com.kyant.backdrop.shadow.InnerShadow
import com.kyant.backdrop.shadow.Shadow

/**
 * Backdrop parameters need their own dark values: a saturated white-glass recipe looks washed
 * out over a dark background, while an over-strong lens distorts the small dark text on panels.
 */
fun BackdropEffectScope.themedVibrancy() {
    if (C.dark) {
        colorControls(brightness = -0.02f, contrast = 1.06f, saturation = 1.18f)
    } else {
        vibrancy()
    }
}

fun themedBlur(basePx: Float): Float = if (C.dark) basePx * 1.18f else basePx

fun themedLensX(basePx: Float): Float = if (C.dark) basePx * 0.88f else basePx

fun themedLensY(basePx: Float): Float = if (C.dark) basePx * 0.92f else basePx

/** Theme-aware resting shadow for floating chrome (navigation, capsules, sheets). */
fun chromeShadow(radius: Dp = 24.dp): Shadow = Shadow(radius = radius, color = C.NavShadow)

/** A slightly heavier shadow for modal glass panels. */
fun sheetShadow(radius: Dp = 32.dp): Shadow = Shadow(radius = radius, color = C.NavShadow)

/**
 * Glass parameters in one place. Components pass a semantic blur radius and the shared chain
 * applies vibrancy → blur → grain → lens in the order the library requires
 * (colour filter, blur, lens). Chromatic aberration and the depth term are what make the
 * surfaces read as glass instead of a frosted white card.
 */
object GlassTokens {
    /** Top bar. */
    val ChromeBlur = 18.dp

    /** Dropdown menus. */
    val MenuBlur = 14.dp

    /** Modal sheets and editor panels. */
    val PanelBlur = 20.dp

    /** Search, undo and bottom-bar chrome. */
    val BarBlur = 8.dp

    /** Small floating buttons. */
    val ButtonBlur = 2.dp

    val LensHeight = 12.dp
    val LensAmount = 24.dp
    val PanelLensHeight = 18.dp
    val PanelLensAmount = 32.dp

    /** Frosted grain amplitude in 0..1; ~4% reads as texture, not noise. */
    const val Grain = 0.04f
}

object GlassHighlight {
    private val glass get() = AppStyle.current.usesGlassBackdrop && GraphicsCapability.blurActive()

    /** Large surfaces: ambient light wraps the whole edge. */
    val Panel: Highlight? get() = if (glass) Highlight.Ambient.copy(width = 1.dp) else null

    /** Medium surfaces (menus, bars): directional rim. */
    val Chrome: Highlight? get() = if (glass) Highlight.Default else null

    /** Small controls. */
    val Control: Highlight? get() = if (glass) Highlight.Default else null

    /** Inset or shadowed surfaces that should not add light. */
    val Flat: Highlight? get() = if (glass) Highlight.Plain else null
}

/** Theme-aware inner shadow: glass panels get a soft dark edge so they read as thick. */
fun glassInnerPanel(): InnerShadow? = if (!AppStyle.current.usesGlassBackdrop || !GraphicsCapability.blurActive()) null else if (C.dark) {
    InnerShadow(radius = 12.dp, offset = DpOffset(0.dp, 1.dp), color = Color.Black.copy(alpha = 0.45f), alpha = 0.45f)
} else {
    InnerShadow(radius = 8.dp, offset = DpOffset(0.dp, 1.dp), color = Color.Black.copy(alpha = 0.28f), alpha = 0.32f)
}

/** Smaller inner shadow for controls and menus. */
fun glassInnerControl(): InnerShadow? = if (!AppStyle.current.usesGlassBackdrop || !GraphicsCapability.blurActive()) null else if (C.dark) {
    InnerShadow(radius = 5.dp, offset = DpOffset(0.dp, 1.dp), color = Color.Black.copy(alpha = 0.4f), alpha = 0.4f)
} else {
    InnerShadow(radius = 4.dp, offset = DpOffset(0.dp, 1.dp), color = Color.Black.copy(alpha = 0.22f), alpha = 0.28f)
}

/**
 * Shared effect chain for every glass surface. Callers only choose blur strength and, when the
 * surface is interactive, `depth`. Keep this the only place that orders the effects.
 */
fun BackdropEffectScope.glassEffects(
    blurRadius: Dp,
    lensHeight: Dp = GlassTokens.LensHeight,
    lensAmount: Dp = GlassTokens.LensAmount,
    depth: Boolean = false,
    grain: Boolean = true,
    chromaticAberration: Boolean = true,
    lensEnabled: Boolean = true,
) {
    // Miuix is flat by design: no blur, refraction, grain or chromatic fringing.
    if (!AppStyle.current.usesGlassBackdrop || !GraphicsCapability.blurActive()) return
    themedVibrancy()
    blur(themedBlur(blurRadius.toPx()))
    if (grain) glassGrain(GlassTokens.Grain)
    // lens() only supports rounded shapes; a full-width RectangleShape must skip it.
    if (lensEnabled) {
        lens(
            themedLensX(lensHeight.toPx()),
            themedLensY(lensAmount.toPx()),
            depthEffect = depth,
            chromaticAberration = chromaticAberration,
        )
    }
}

/**
 * Android 11 and below cannot run RenderEffects: blur, lens, grain and shader highlights all
 * become no-ops. Give the surface enough fill and an edge so it still reads as a panel instead of
 * a nearly transparent rectangle over scrolling content.
 */
fun glassFill(color: Color): Color = when {
    !AppStyle.current.usesGlassBackdrop -> color.copy(alpha = 1f)
    !GraphicsCapability.blurActive() -> color.copy(alpha = maxOf(color.alpha, 0.92f))
    isRenderEffectSupported() -> color
    else -> color.copy(alpha = maxOf(color.alpha, 0.92f))
}

fun Modifier.glassFallbackRim(shape: Shape): Modifier =
    if (!AppStyle.current.usesGlassBackdrop || GraphicsCapability.blurActive() && isRenderEffectSupported()) this
    else border(1.dp, C.Divider, shape)

internal const val GlassGrainShader = """
uniform shader content;
uniform float amount;

float hash21(float2 p) {
    p = fract(p * float2(123.34, 456.21));
    p += dot(p, p + 45.32);
    return fract(p.x * p.y);
}

half4 main(float2 coord) {
    half4 color = content.eval(coord);
    float n = hash21(floor(coord)) - 0.5;
    color.rgb += half3(n * amount, n * amount, n * amount);
    return color;
}
"""

/** Static (non-animated) frosted grain; animated noise would shimmer under blur. */
private fun BackdropEffectScope.glassGrain(amount: Float) {
    runtimeShaderEffect("GlassGrain", GlassGrainShader, "content") {
        setFloatUniform("amount", amount)
    }
}

// ---------------------------------------------------------------- COUI floating chrome

/**
 * COUI samples the page through its floating bar and circular back button. This is separate from
 * the glass brand effect chain: COUI keeps opaque content surfaces and only blurs its chrome,
 * falling back to a solid fill when RenderEffect / runtime shaders are unavailable.
 */
internal fun couiChromeBlurActive(): Boolean =
    AppStyle.current.usesChromeBackdrop && GraphicsCapability.blurActive() && isRenderEffectSupported()

internal fun BackdropEffectScope.couiBarGlassEffects(
    blurRadiusPx: Float = CouiChromeTokens.BarBlurRadiusPx,
    withLens: Boolean = true,
) {
    if (!couiChromeBlurActive()) return
    themedVibrancy()
    blur(blurRadiusPx)
    if (withLens) {
        lens(
            refractionHeight = CouiChromeTokens.BarLensHeight.toPx(),
            refractionAmount = CouiChromeTokens.BarLensAmount.toPx(),
            depthEffect = true,
        )
    }
}

/** COUI 17 scrolled detail top bar: progressive frosted blur kept inside the glass helper. */
internal fun BackdropEffectScope.couiTopBarGlassEffects() {
    if (!couiChromeBlurActive()) return
    themedVibrancy()
    blur(6.dp.toPx())
}

/** COUI 17 circular back button: 4dp blur + 10/20dp lens (brand glass chain stays separate). */
internal fun BackdropEffectScope.couiBackGlassEffects() {
    if (!couiChromeBlurActive()) return
    themedVibrancy()
    blur(CouiChromeTokens.BackBlurRadiusPx)
    lens(
        refractionHeight = CouiChromeTokens.BackLensHeight.toPx(),
        refractionAmount = CouiChromeTokens.BackLensAmount.toPx(),
        depthEffect = true,
    )
}

internal fun couiBarHighlight(dark: Boolean): Highlight? =
    if (couiChromeBlurActive()) Highlight(width = 0.85.dp, alpha = if (dark) 0.80f else 0.35f) else null

internal fun couiBackHighlight(dark: Boolean): Highlight? =
    if (couiChromeBlurActive()) Highlight(width = 0.75.dp, alpha = if (dark) 0.45f else 0.90f) else null

internal fun couiBarShadow(): Shadow =
    Shadow(radius = 24.dp, offset = DpOffset(0.dp, 4.8.dp), color = C.NavShadow)

internal fun couiBackShadow(dark: Boolean): Shadow =
    Shadow(radius = 18.dp, offset = DpOffset(0.dp, 5.dp), color = CouiChromeTokens.backShadow(dark))

package com.flowglass.demo.ui

import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.spring
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import top.yukonga.miuix.kmp.theme.Colors
import top.yukonga.miuix.kmp.theme.TextStyles
import top.yukonga.miuix.kmp.theme.darkColorScheme
import top.yukonga.miuix.kmp.theme.defaultTextStyles
import top.yukonga.miuix.kmp.theme.lightColorScheme

object C {
    /** Kept observable so every component reading a token is invalidated by a theme switch. */
    var dark by mutableStateOf(false)

    val palette: Palette
        get() = AppStyle.current.palette(dark)

    val Bg get() = palette.bg
    val Card get() = palette.card
    val Tonal get() = palette.tonal
    val TonalStrong get() = palette.tonalStrong
    val Primary get() = palette.primary
    val PrimarySoft get() = palette.primarySoft
    val OnSurface get() = palette.onSurface
    val OnSurfaceVar get() = palette.onSurfaceVar
    val Muted get() = palette.muted
    val Divider get() = palette.divider
    val Good get() = palette.good
    val GoodSoft get() = palette.goodSoft
    val GoodText get() = palette.goodText
    val Mid get() = palette.mid
    val MidSoft get() = palette.midSoft
    val Bad get() = palette.bad
    val BadSoft get() = palette.badSoft
    val WarnSoft get() = palette.warnSoft
    val WarnText get() = palette.warnText
    val OnPrimary get() = palette.onPrimary
    val OnGood get() = palette.onGood
    val OnBad get() = palette.onBad
    val InverseSurface get() = palette.inverseSurface
    val InverseOnSurface get() = palette.inverseOnSurface
    val InversePrimary get() = palette.inversePrimary
    val Glass get() = palette.glass
    val GlassStrong get() = palette.glassStrong
    val GlassBase get() = palette.glassBase
    val Field get() = palette.field
    val Scrim get() = palette.scrim
    val ScrimSubtle get() = palette.scrimSubtle
    val NavSurface get() = palette.navSurface
    val NavAccent get() = palette.navAccent
    val NavSelection get() = palette.navSelection
    val NavPress get() = palette.navPress
    val NavShadow get() = palette.navShadow
    val ToggleTrack get() = palette.toggleTrack
    val ToggleThumb get() = palette.toggleThumb
    val ToggleShadow get() = palette.toggleShadow
    val Highlight get() = palette.highlight
    val Shimmer get() = palette.shimmer
    val IconCutout get() = palette.iconCutout
}

/** Semantic colors. Keep component code on these names rather than raw hex values. */
data class Palette(
    val name: String,
    val bg: Color,
    val card: Color,
    val tonal: Color,
    val tonalStrong: Color,
    val primary: Color,
    val primarySoft: Color,
    val onSurface: Color,
    val onSurfaceVar: Color,
    val muted: Color,
    val divider: Color,
    val good: Color,
    val goodSoft: Color,
    val goodText: Color,
    val mid: Color,
    val midSoft: Color,
    val bad: Color,
    val badSoft: Color,
    val warnSoft: Color,
    val warnText: Color,
    val onPrimary: Color,
    val onGood: Color,
    val onBad: Color,
    val inverseSurface: Color,
    val inverseOnSurface: Color,
    val inversePrimary: Color,
    val glass: Color,
    val glassStrong: Color,
    val glassBase: Color,
    val field: Color,
    val scrim: Color,
    val scrimSubtle: Color,
    val navSurface: Color,
    val navAccent: Color,
    val navSelection: Color,
    val navPress: Color,
    val navShadow: Color,
    val toggleTrack: Color,
    val toggleThumb: Color,
    val toggleShadow: Color,
    val highlight: Color,
    val shimmer: Color,
    val iconCutout: Color,
)

val LightPalette = Palette(
    name = "浅色",
    // Restrained ladder: page, card and inset are ~1.29 / 1.15 apart in luminance so the
    // hierarchy is visible without shadows. UiDesignSpecTest enforces these ratios.
    bg = Color(0xFFDFDDE6),
    card = Color(0xFFFBFAFD),
    tonal = Color(0xFFECE9F2),
    tonalStrong = Color(0xFFE2DFE9),
    primary = Color(0xFF0965CC),
    // Slightly lighter than the old #D6E7FF so Primary-on-PrimarySoft reaches 4.5:1.
    primarySoft = Color(0xFFD8E9FF),
    onSurface = Color(0xFF1B1B1F),
    onSurfaceVar = Color(0xFF45454E),
    // Slightly darker than before: the page background is deeper now, and muted text must still
    // reach 4.5:1 on it (tokens contrast test).
    muted = Color(0xFF5C5C64),
    divider = Color(0x12000000),
    good = Color(0xFF17A34A),
    goodSoft = Color(0xFFDDF5E4),
    goodText = Color(0xFF0F6B32),
    mid = Color(0xFF8A5A00),
    midSoft = Color(0xFFFCEBC4),
    bad = Color(0xFFC0272D),
    badSoft = Color(0xFFFBE3E3),
    warnSoft = Color(0xFFFFE7A0),
    warnText = Color(0xFF6B4A00),
    onPrimary = Color(0xFFFFFFFF),
    onGood = Color(0xFFFFFFFF),
    onBad = Color(0xFFFFFFFF),
    inverseSurface = Color(0xFF1B1B1F),
    inverseOnSurface = Color(0xFFFFFFFF),
    inversePrimary = Color(0xFF8CC2FF),
    glass = Color(0x59FFFFFF),
    glassStrong = Color(0xD9FFFFFF),
    glassBase = Color(0xFFF5F4F9),
    field = Color(0xFFFFFFFF),
    scrim = Color(0x4D000000),
    scrimSubtle = Color(0x1A000000),
    navSurface = Color(0x66FAFAFA),
    navAccent = Color(0xFF0965CC),
    navSelection = Color(0x2E0965CC),
    navPress = Color(0x08000000),
    navShadow = Color(0x14000000),
    toggleTrack = Color(0x38787880),
    toggleThumb = Color(0xFFFFFFFF),
    toggleShadow = Color(0x0D000000),
    highlight = Color(0xFFFFFFFF),
    shimmer = Color(0xFFFFFFFF),
    iconCutout = Color(0xFFFBFAFD),
)

val DarkPalette = Palette(
    name = "深色",
    // Same ladder in dark: card/page ≈ 1.25, inset/card ≈ 1.21.
    bg = Color(0xFF090B0E),
    card = Color(0xFF1E232B),
    tonal = Color(0xFF2B313B),
    tonalStrong = Color(0xFF353C47),
    primary = Color(0xFF7CB7FF),
    primarySoft = Color(0xFF16324D),
    onSurface = Color(0xFFF2F4F8),
    onSurfaceVar = Color(0xFFC3C8D2),
    muted = Color(0xFFA7AFBD),
    divider = Color(0x16FFFFFF),
    good = Color(0xFF4ADE80),
    goodSoft = Color(0xFF14351F),
    goodText = Color(0xFF7EE2A0),
    mid = Color(0xFFFFC46B),
    midSoft = Color(0xFF3A2A10),
    bad = Color(0xFFFF8A8A),
    badSoft = Color(0xFF3B1D1D),
    warnSoft = Color(0xFF4A350F),
    warnText = Color(0xFFFFD48A),
    onPrimary = Color(0xFF06121F),
    onGood = Color(0xFF052012),
    onBad = Color(0xFF2A0606),
    inverseSurface = Color(0xFFF2F4F8),
    inverseOnSurface = Color(0xFF11151A),
    inversePrimary = Color(0xFF0965CC),
    glass = Color(0x99141A22),
    glassStrong = Color(0xE01A2028),
    glassBase = Color(0xFF171C24),
    field = Color(0xFF14181F),
    scrim = Color(0x8C000000),
    scrimSubtle = Color(0x40000000),
    navSurface = Color(0x9E121820),
    navAccent = Color(0xFF7CB7FF),
    navSelection = Color(0x337CB7FF),
    navPress = Color(0x0AFFFFFF),
    navShadow = Color(0x66000000),
    toggleTrack = Color(0x479AA3B2),
    toggleThumb = Color(0xFFF2F5F8),
    toggleShadow = Color(0x59000000),
    highlight = Color(0xFFEAF2FF),
    shimmer = Color(0xFFFFFFFF),
    iconCutout = Color(0xFF0B0D10),
)

/**
 * Miuix style: flat HyperOS-like surfaces. Glass tokens stay defined so the glass palette compiles
 * in both modes; the Miuix palette simply makes every glass surface opaque.
 */
val MiuixLightPalette = LightPalette.copy(
    name = "Miuix 浅色",
    bg = Color(0xFFF2F3F5),
    card = Color(0xFFFFFFFF),
    tonal = Color(0xFFF0F1F4),
    tonalStrong = Color(0xFFE6E7EB),
    // Deeper than the stock Miuix blue so white label text clears 4.5:1.
    primary = Color(0xFF0965CC),
    primarySoft = Color(0xFFE4EEFF),
    onSurface = Color(0xFF191919),
    onSurfaceVar = Color(0xFF4A4A4A),
    muted = Color(0xFF6B6B6B),
    divider = Color(0x14000000),
    field = Color(0xFFF7F7F9),
    glass = Color(0xFFFFFFFF),
    glassStrong = Color(0xFFFFFFFF),
    glassBase = Color(0xFFF7F7F9),
    navSurface = Color(0xFFFFFFFF),
    navAccent = Color(0xFF0965CC),
    navSelection = Color(0x1F3482FF),
    navShadow = Color(0x14000000),
    toggleTrack = Color(0x33787880),
    iconCutout = Color(0xFFFFFFFF),
)

val MiuixDarkPalette = DarkPalette.copy(
    name = "Miuix 深色",
    bg = Color(0xFF121212),
    card = Color(0xFF1E1E1E),
    tonal = Color(0xFF2A2A2A),
    tonalStrong = Color(0xFF333333),
    primary = Color(0xFF5B9DFF),
    primarySoft = Color(0xFF1B2C44),
    onSurface = Color(0xFFF2F2F2),
    onSurfaceVar = Color(0xFFC9C9C9),
    muted = Color(0xFF9E9E9E),
    divider = Color(0x1FFFFFFF),
    field = Color(0xFF242424),
    glass = Color(0xFF1E1E1E),
    glassStrong = Color(0xFF1E1E1E),
    glassBase = Color(0xFF171717),
    navSurface = Color(0xFF1E1E1E),
    navAccent = Color(0xFF5B9DFF),
    navSelection = Color(0x335B9DFF),
    navShadow = Color(0x66000000),
    iconCutout = Color(0xFF1E1E1E),
)

/**
 * COUI (ColorOS 17) palette: inverted canvas (light #F0F1F3 / AMOLED #000000) with pure white
 * or elevated dark cards. Semantic success/warning/danger colours stay inherited from the
 * validated glass palettes; text and control colours are calibrated for WCAG on both surfaces.
 */
val CouiLightPalette = LightPalette.copy(
    name = "COUI 浅色",
    bg = Color(0xFFF0F1F3),
    card = Color(0xFFFFFFFF),
    tonal = Color(0xFFE8E9EB),
    tonalStrong = Color(0xFFD8DADC),
    primary = Color(0xFF0060EB),
    primarySoft = Color(0xFFE3EEFF),
    onSurface = Color(0xFF191919),
    onSurfaceVar = Color(0xFF4E5157),
    muted = Color(0xFF61646B),
    divider = Color(0x14000000),
    field = Color(0xFFF5F6F8),
    scrim = Color(0x33000000),
    scrimSubtle = Color(0x1A000000),
    navSurface = Color(0xFFFAFAFA),
    navAccent = Color(0xFF0060EB),
    navSelection = Color(0x1A0060EB),
    navShadow = Color(0x2D000000),
    toggleTrack = Color(0xFFD8DADC),
    toggleThumb = Color(0xFFFFFFFF),
    glass = Color(0xFFFFFFFF),
    glassStrong = Color(0xFFFFFFFF),
    glassBase = Color(0xFFF0F1F3),
    iconCutout = Color(0xFFFFFFFF),
)

val CouiDarkPalette = DarkPalette.copy(
    name = "COUI 深色",
    bg = Color(0xFF000000),
    card = Color(0xFF1C1C1E),
    tonal = Color(0xFF2C2C2E),
    tonalStrong = Color(0xFF3A3A3C),
    primary = Color(0xFF5C9DFF),
    primarySoft = Color(0xFF142A47),
    onSurface = Color(0xFFEBEBF0),
    onSurfaceVar = Color(0xFFB5B5BC),
    muted = Color(0xFF98989F),
    divider = Color(0x24FFFFFF),
    field = Color(0xFF242426),
    scrim = Color(0x99000000),
    scrimSubtle = Color(0x4D000000),
    navSurface = Color(0xFF1E1E1E),
    navAccent = Color(0xFF5C9DFF),
    navSelection = Color(0x295C9DFF),
    navShadow = Color(0x2D000000),
    toggleTrack = Color(0xFF48484A),
    toggleThumb = Color(0xFFFFFFFF),
    glass = Color(0xFF242426),
    glassStrong = Color(0xFF242426),
    glassBase = Color(0xFF141416),
    iconCutout = Color(0xFF1C1C1E),
)

/**
 * Miuix components and the `C.*` tokens must resolve to the same palette, otherwise a Miuix
 * control and its surrounding card disagree by a shade. The scheme is derived from [Palette]
 * so there is exactly one source of truth in Miuix mode.
 */
fun miuixColorScheme(p: Palette, dark: Boolean): Colors =
    (if (dark) darkColorScheme() else lightColorScheme()).copy(
        primary = p.primary,
        onPrimary = p.onPrimary,
        primaryVariant = p.primary,
        onPrimaryVariant = p.primarySoft,
        error = p.bad,
        onError = p.onBad,
        errorContainer = p.badSoft,
        onErrorContainer = p.bad,
        disabledPrimary = p.primary.copy(alpha = 0.38f),
        disabledOnPrimary = p.onPrimary.copy(alpha = 0.6f),
        disabledPrimaryButton = p.primary.copy(alpha = 0.38f),
        disabledOnPrimaryButton = p.onPrimary,
        disabledPrimarySlider = p.primary.copy(alpha = 0.5f),
        primaryContainer = p.primarySoft,
        onPrimaryContainer = p.primary,
        // Unchecked switch track/thumb. The thumb must stay light in both themes, otherwise it
        // reads as a checked dark knob.
        secondary = p.tonalStrong,
        onSecondary = Color.White,
        secondaryVariant = p.tonal,
        onSecondaryVariant = p.onSurface,
        disabledSecondary = p.tonalStrong,
        disabledOnSecondary = Color.White.copy(alpha = 0.55f),
        disabledSecondaryVariant = p.tonal,
        disabledOnSecondaryVariant = p.muted,
        secondaryContainer = p.field,
        onSecondaryContainer = p.onSurfaceVar,
        secondaryContainerVariant = p.field,
        onSecondaryContainerVariant = p.muted,
        tertiaryContainer = p.primarySoft,
        onTertiaryContainer = p.primary,
        tertiaryContainerVariant = p.primarySoft,
        background = p.bg,
        onBackground = p.onSurface,
        onBackgroundVariant = p.onSurfaceVar,
        surface = p.card,
        onSurface = p.onSurface,
        surfaceVariant = p.tonal,
        onSurfaceSecondary = p.onSurfaceVar,
        onSurfaceVariantSummary = p.muted,
        onSurfaceVariantActions = p.muted,
        disabledOnSurface = p.muted,
        surfaceContainer = p.card,
        onSurfaceContainer = p.onSurface,
        onSurfaceContainerVariant = p.onSurfaceVar,
        surfaceContainerHigh = p.tonal,
        onSurfaceContainerHigh = p.onSurfaceVar,
        surfaceContainerHighest = p.tonalStrong,
        onSurfaceContainerHighest = p.onSurface,
        outline = p.divider,
        dividerLine = p.divider,
        windowDimming = p.scrim,
        sliderKeyPoint = p.primary.copy(alpha = 0.3f),
        sliderKeyPointForeground = p.primary,
        sliderBackground = p.tonalStrong,
    )

/** Miuix ships an 11sp footnote; the project keeps a 12sp floor for Chinese legibility. */
val MiuixTextStyles: TextStyles = defaultTextStyles(footnote2 = TextStyle(fontSize = Type.Caption))

/**
 * Two content radii plus the modal sheet. Anything smaller is a control and uses [Capsule];
 * the design spec forbids adding more container radii. Miuix uses slightly tighter corners.
 */
object Corners {
    val Md: Dp get() = AppStyle.current.corners.md
    val Card: Dp get() = AppStyle.current.corners.card
    val Sheet: Dp get() = AppStyle.current.corners.sheet
    /** COUI dialogs use 28dp continuous corners; other themes keep their card radius. */
    val Dialog: Dp get() = if (AppStyle.current == UiStyle.COUI) 28.dp else Card
    /** Extra press-radius inflation; shared so no surface hardcodes a raw radius delta. */
    val PressDelta: Dp = 6.dp
}

/** Shared typography scale (minimum 12sp for Chinese legibility). */
object Type {
    val Hero = 44.sp
    val HeroMd = 40.sp
    val HeroCompact = 30.sp
    val PageTitle = 28.sp
    /** Miuix large title (its title1); legacy page header token retained for compatibility. */
    val MiuixPageTitle = 32.sp
    val Title = 20.sp
    val Section = 18.sp
    val CardTitle = 16.sp
    val Field = 16.sp
    val Body = 15.sp
    val BodySm = 14.sp
    val Label = 13.sp
    val Caption = 12.sp
    /** COUI root Settings large title (32-34sp Bold). */
    val CouiLarge = 32.sp
    /** COUI pill button label (16sp Medium). */
    val Pill = 16.sp
}

/** Compact layout density shared by every page. Touch targets stay in ActionTouch/TopBar tokens. */
object Compact {
    val PageInset: Dp get() = AppStyle.current.pageInset
    val SectionGap: Dp = 8.dp
    val CardPadding: Dp get() = if (AppStyle.current == UiStyle.COUI) 16.dp else 12.dp
    val CardGap: Dp = 8.dp
    val RowMinHeight: Dp = 52.dp
    val RowVertical: Dp get() = if (AppStyle.current == UiStyle.COUI) 14.dp else 8.dp
    val RowIconGap: Dp = 10.dp
    val GroupTitleFirstTop: Dp = 4.dp
    val GroupTitleTop: Dp = 10.dp
    val GroupTitleBottom: Dp = 2.dp
    val DividerTop: Dp = 6.dp
    val NoteVertical: Dp = 8.dp
    val IconTile: Dp = 38.dp
    val EmptyIconTile: Dp = 44.dp
    val DividerStart: Dp get() = AppStyle.current.dividerStart
}

/** Shared line-height tokens paired with [Type], keeping UI files free of raw `.sp` literals. */
object LineHeight {
    val Field = 24.sp
    val Body = 22.sp
    val BodySm = 20.sp
    val Label = 18.sp
    val Caption = 17.sp
    val Tight = 16.sp
}

/** Spatial springs (position / size / scale). */
fun <T> spatial(): SpringSpec<T> = spring(dampingRatio = 0.8f, stiffness = 380f)

/** Effect springs (color / alpha). */
fun <T> effect(): SpringSpec<T> = spring(dampingRatio = 1f, stiffness = 1600f)

/**
 * Motion values owned by the glass brand branch. Miuix-branch components use Miuix's native
 * defaults directly; these tokens are only for the registered glass exceptions and shared
 * drag/dialog primitives. See docs/uiux-motion.md.
 */
object MotionTokens {
    const val GlassPageDurationMs = 220
    const val GlassPageFadeInMs = 160
    const val GlassPageFadeOutMs = 120
    const val GlassDialogExitMs = 160
    const val GlassClipboardSearchMs = 220
    const val FloatingToolPressMs = 110
    const val ScreenFlashInMs = 180
    const val ScreenFlashOutMs = 220
    const val GlassSheetDismissDp = 108
    const val GlassSheetDismissVelocity = 1_100f
    const val GlassNavIconBounceMs = 360
    const val GlassPanelStartScale = 0.96f
    const val GlassMenuMinScale = 0.25f
    const val LoadingPulseMs = 900
    const val StatusBreathMs = 3200
    const val ScallopRotateMs = 20_000
    const val ScallopGlowMs = 2400
    const val ShimmerMs = 1100
    const val SpinMs = 800
    const val SpinnerSweepMs = 700
    const val EdgeHintPhaseMs = 1150L
    val DragReturn: SpringSpec<Float> = spring(dampingRatio = 0.78f, stiffness = 420f)
}

/** COUI floating-chrome material values (ColorOS 17 bottom-bar recipe). */
internal object CouiChromeTokens {
    const val BarBlurRadiusPx = 25f
    const val BackBlurRadiusPx = 4f
    val BarLensHeight = 12.dp
    val BarLensAmount = 24.dp
    val BackLensHeight = 10.dp
    val BackLensAmount = 20.dp
    val LightFirstTint = Color(0xB3666666)
    val LightLuminosityTint = Color(0x99F5F5F5)
    val DarkFirstTint = Color(0x80666666)
    val DarkLuminosityTint = Color(0xB3262626)
    val LightBackFill = Color(0xB8F6F7F9)
    val DarkBackFill = Color(0x28FFFFFF)
    val MenuItemPressRadius = 14.dp
    val LightHairline = Color(0x14000000)
    val DarkHairline = Color(0x1FFFFFFF)
    val LightMenuPress = Color(0x0F000000)
    val DarkMenuPress = Color(0x16FFFFFF)
    val LightMenuShadow = Color(0x30000000)
    val DarkMenuShadow = Color(0x96000000)
    val LightNavSelected = Color(0xFF141414)
    val DarkNavSelected = Color(0xFFFAFAFA)
    val LightNavUnselected = Color(0xFF555555)
    val DarkNavUnselected = Color(0xFFA8FFFFFF)
    val LightSpotLight = Color(0x1FFFFFFF)
    val DarkSpotLight = Color(0x14FFFFFF)
    val LightSliderTrack = Color(0xFFE5E6EA)
    val DarkSliderTrack = Color(0xFF2C2C2E)
    val LightThumbShadow = Color(0x26000000)
    val DarkThumbShadow = Color(0x38000000)
    val LightBarEdge = Color(0x40FFFFFF)
    val DarkBarEdge = Color(0xCCFFFFFF)
    val LightBackShadow = Color(0x17000000)
    val DarkBackShadow = Color(0x52000000)
    fun hairline(dark: Boolean): Color = if (dark) DarkHairline else LightHairline
    fun menuPress(dark: Boolean): Color = if (dark) DarkMenuPress else LightMenuPress
    fun menuShadow(dark: Boolean): Color = if (dark) DarkMenuShadow else LightMenuShadow
    fun navSelected(dark: Boolean): Color = if (dark) DarkNavSelected else LightNavSelected
    fun navUnselected(dark: Boolean): Color = if (dark) DarkNavUnselected else LightNavUnselected
    fun spotLight(dark: Boolean): Color = if (dark) DarkSpotLight else LightSpotLight
    fun sliderTrack(dark: Boolean): Color = if (dark) DarkSliderTrack else LightSliderTrack
    fun thumbShadow(dark: Boolean): Color = if (dark) DarkThumbShadow else LightThumbShadow
    fun barEdge(dark: Boolean): Color = if (dark) DarkBarEdge else LightBarEdge
    fun backShadow(dark: Boolean): Color = if (dark) DarkBackShadow else LightBackShadow
}

/** COUI physical motion values: ColorOS (response, bounce) pairs converted to Compose springs. */
internal object CouiMotionTokens {
    fun <T> springOf(response: Float, bounce: Float = 0f): SpringSpec<T> {
        val w = (2.0 * Math.PI / response.toDouble()).toFloat()
        return spring(dampingRatio = (1f - bounce).coerceAtLeast(0.05f), stiffness = w * w)
    }

    const val PressScale = 0.97f
    fun <T> pressSpring(): SpringSpec<T> = springOf(response = 0.25f, bounce = 0f)
    fun <T> releaseSpring(): SpringSpec<T> = springOf(response = 0.50f, bounce = 0.60f)

    const val SwitchStretchPeak = 1.30f
    const val SwitchStretchMid = 0.347f
    fun <T> switchSpring(): SpringSpec<T> = springOf(response = 0.40f, bounce = 0.30f)

    fun <T> menuOpenScale(): SpringSpec<T> = springOf(response = 0.40f, bounce = 0.20f)
    fun <T> menuOpenOpacity(): SpringSpec<T> = springOf(response = 0.27f, bounce = 0f)
    fun <T> menuOpenPath(): SpringSpec<T> = springOf(response = 0.29f, bounce = 0.13f)
    fun <T> menuCloseScale(): SpringSpec<T> = springOf(response = 0.21f, bounce = 0f)
    fun <T> menuCloseOpacity(): SpringSpec<T> = springOf(response = 0.23f, bounce = 0f)
    fun <T> menuClosePath(): SpringSpec<T> = springOf(response = 0.26f, bounce = 0f)

    const val DialogExitMs = 180
    const val DialogEnterMs = 220
    const val DepthSlideMs = 340
    const val BarHideMs = 280
    val BarRestoreSpring: SpringSpec<Float> = spring(dampingRatio = 0.9f, stiffness = 500f)
    val BackPressSpring: SpringSpec<Float> = spring(dampingRatio = 0.70f, stiffness = 600f)
    const val BackPressScale = 0.94f
    const val NavPressScale = 0.985f
    const val DialogEnterScale = 0.90f
    const val ScrollHideThresholdDp = 50f
    const val EdgeHapticDragDp = 10f
    const val ReverseFlingThreshold = 6000f

    const val OverscrollFriction = 12.19f
    const val OverscrollTension = 16f * 2.15f
    const val OverscrollDragResistance = 0.40f
    const val OverscrollFlingSaturation = 0.3731f
}

fun <T> pressSpring(): SpringSpec<T> = spring(dampingRatio = 0.8f, stiffness = 380f)
fun <T> pressMorphSpring(): SpringSpec<T> = spring(dampingRatio = 0.45f, stiffness = 500f)
fun <T> pressDrawSpring(): SpringSpec<T> = spring(dampingRatio = 1f, stiffness = 300f)

val AppFont: FontFamily = FontFamily.SansSerif

@Composable
fun T(
    text: String,
    size: TextUnit = Type.Body,
    weight: FontWeight = FontWeight.Normal,
    color: Color = C.OnSurface,
    modifier: Modifier = Modifier,
    tabular: Boolean = false,
    maxLines: Int = Int.MAX_VALUE,
    lineHeight: TextUnit = TextUnit.Unspecified,
    letterSpacing: TextUnit = TextUnit.Unspecified,
    textAlign: androidx.compose.ui.text.style.TextAlign? = null,
) {
    BasicText(
        text = text,
        modifier = modifier,
        style = TextStyle(
            color = color,
            fontSize = size,
            fontWeight = weight,
            fontFamily = AppFont,
            fontFeatureSettings = if (tabular) "tnum" else null,
            lineHeight = lineHeight,
            letterSpacing = letterSpacing,
            textAlign = textAlign ?: androidx.compose.ui.text.style.TextAlign.Unspecified,
            platformStyle = if (AppStyle.current == UiStyle.COUI) {
                PlatformTextStyle(includeFontPadding = true)
            } else {
                null
            },
            lineHeightStyle = if (AppStyle.current == UiStyle.COUI) {
                LineHeightStyle(
                    alignment = LineHeightStyle.Alignment.Top,
                    trim = LineHeightStyle.Trim.LastLineBottom,
                    mode = LineHeightStyle.Mode.Minimum,
                )
            } else {
                null
            },
        ),
        maxLines = maxLines,
        overflow = TextOverflow.Ellipsis,
    )
}

@Composable
fun Gap(modifier: Modifier) = Box(modifier)

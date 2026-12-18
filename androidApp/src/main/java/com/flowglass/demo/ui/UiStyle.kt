package com.flowglass.demo.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

internal data class ThemeCornerScale(val md: Dp, val card: Dp, val sheet: Dp)

/**
 * UI styles share the same screens. Components read [AppStyle] and render the primitive for the
 * active style, so layouts only exist once. Theme capabilities live on the enum itself so a new
 * theme must fill every branch at compile time.
 */
enum class UiStyle(
    val label: String,
    val description: String,
    val usesGlassBackdrop: Boolean,
    val usesChromeBackdrop: Boolean,
    val pageInset: Dp,
    val dividerStart: Dp,
    internal val corners: ThemeCornerScale,
    internal val selectorIcon: Ic,
) {
    GLASS(
        label = "液态玻璃",
        description = "半透明、折射与柔和阴影，悬浮层次",
        usesGlassBackdrop = true,
        usesChromeBackdrop = true,
        pageInset = 16.dp,
        dividerStart = 56.dp,
        corners = ThemeCornerScale(md = 20.dp, card = 28.dp, sheet = 32.dp),
        selectorIcon = Ic.Layers,
    ),
    MIUIX(
        label = "Miuix",
        description = "扁平通栏、系统化控件与清晰排版",
        usesGlassBackdrop = false,
        usesChromeBackdrop = false,
        pageInset = 12.dp,
        dividerStart = 50.dp,
        corners = ThemeCornerScale(md = 16.dp, card = 20.dp, sheet = 24.dp),
        selectorIcon = Ic.Grid,
    ),
    COUI(
        label = "COUI",
        description = "ColorOS 17 连续超椭圆、弹性物理与通透悬浮栏",
        usesGlassBackdrop = false,
        usesChromeBackdrop = true,
        pageInset = 16.dp,
        dividerStart = 16.dp,
        corners = ThemeCornerScale(md = 16.dp, card = 20.dp, sheet = 28.dp),
        selectorIcon = Ic.Leaf,
    );

    fun palette(dark: Boolean): Palette = when (this) {
        GLASS -> if (dark) DarkPalette else LightPalette
        MIUIX -> if (dark) MiuixDarkPalette else MiuixLightPalette
        COUI -> if (dark) CouiDarkPalette else CouiLightPalette
    }

    /** Miuix-only widgets (native cards, spinners, WindowDialog hosts) stay on Miuix. */
    val usesMiuixControls: Boolean get() = this == MIUIX

    /** Flat themes share the solid, non-glass branches (Miuix and COUI). */
    val usesFlatControls: Boolean get() = !usesGlassBackdrop
}

object AppStyle {
    var current by mutableStateOf(UiStyle.GLASS)
}

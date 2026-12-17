package com.flowglass.demo.ui

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp

/**
 * Horizontal-only display-cutout safe padding for landscape/cutout screens.
 * Portrait screens normally report zero horizontal insets, so this is a no-op there.
 */
@Composable
internal fun Modifier.displayCutoutHorizontalPadding(): Modifier =
    windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal))

/**
 * Actual app-window dimensions in dp. Prefer LocalWindowInfo.containerSize so split-screen and
 * freeform windows use their own bounds instead of the full physical display; fall back to the
 * configuration when the container has not been laid out yet (e.g. some Robolectric tests).
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun rememberWindowContainerSizeDp(): DpSize {
    val density = LocalDensity.current
    val container = LocalWindowInfo.current.containerSize
    val configuration = LocalConfiguration.current
    return remember(container.width, container.height, density, configuration.screenWidthDp, configuration.screenHeightDp) {
        val width = if (container.width > 0) with(density) { container.width.toDp() } else configuration.screenWidthDp.dp
        val height = if (container.height > 0) with(density) { container.height.toDp() } else configuration.screenHeightDp.dp
        DpSize(width, height)
    }
}

@Composable
internal fun rememberWindowContainerHeightDp(): Dp = rememberWindowContainerSizeDp().height

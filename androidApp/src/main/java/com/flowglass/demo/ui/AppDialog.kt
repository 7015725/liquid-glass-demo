package com.flowglass.demo.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.delay
import top.yukonga.miuix.kmp.layout.DialogMotion
import top.yukonga.miuix.kmp.window.WindowDialog

/**
 * The single window-dialog host for the app.
 *
 * Miuix branch: [WindowDialog], keeping the dialog composed for the whole enter/exit lifecycle.
 * Glass branch: the registered brand dialog exception, kept mounted until its fade-out finishes.
 * Business pages must call this (or a composable built on it), never platform [Dialog] directly.
 */
@Composable
internal fun AppDialog(
    show: Boolean,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    when (AppStyle.current) {
        UiStyle.MIUIX -> {
            WindowDialog(
                show = show,
                modifier = modifier,
                backgroundColor = Color.Transparent,
                enableWindowDim = true,
                onDismissRequest = onDismissRequest,
                outsideMargin = DpSize(0.dp, 0.dp),
                insideMargin = DpSize(0.dp, 0.dp),
                defaultWindowInsetsPadding = false,
                maxWidth = 480.dp,
                cornerRadius = 0.dp,
                motion = DialogMotion.Default,
            ) {
                content()
            }
            return
        }
        UiStyle.COUI -> {
            var alive by remember { mutableStateOf(show) }
            LaunchedEffect(show) {
                if (show) alive = true
            }
            if (!alive) return
            Dialog(
                onDismissRequest = onDismissRequest,
                properties = DialogProperties(
                    usePlatformDefaultWidth = false,
                    decorFitsSystemWindows = false,
                ),
            ) {
                CouiScaleVisibility(
                    visible = show,
                    onDismissFinished = { alive = false },
                    modifier = modifier,
                ) {
                    content()
                }
            }
            return
        }
        UiStyle.GLASS -> Unit
    }

    var visible by remember { mutableStateOf(show) }
    val alpha by animateFloatAsState(
        targetValue = if (show) 1f else 0f,
        animationSpec = tween(durationMillis = MotionTokens.GlassDialogExitMs),
        label = "glassDialogAlpha",
    )
    LaunchedEffect(show) {
        if (show) {
            visible = true
        } else if (visible) {
            delay(MotionTokens.GlassDialogExitMs.toLong())
            visible = false
        }
    }
    if (visible) {
        Dialog(
            onDismissRequest = onDismissRequest,
            properties = DialogProperties(
                usePlatformDefaultWidth = false,
                decorFitsSystemWindows = false,
            ),
        ) {
            Box(Modifier.graphicsLayer { this.alpha = alpha }) { content() }
        }
    }
}

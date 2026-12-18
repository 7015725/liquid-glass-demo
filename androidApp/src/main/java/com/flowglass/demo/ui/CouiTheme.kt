package com.flowglass.demo.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.LocalOverscrollFactory
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import kotlinx.coroutines.launch

/**
 * COUI root wrapper: installs ColorOS overscroll physics for both the main app tree and the
 * application-context overlay hosts. Visual theming itself is token-driven (`C.*`, `Corners.*`).
 */
@Composable
internal fun CouiThemeRoot(content: @Composable () -> Unit) {
    val factory = rememberCouiOverscrollFactory()
    CompositionLocalProvider(LocalOverscrollFactory provides factory) {
        content()
    }
}

/**
 * ColorOS 17 press feedback: no Material ripple, a 0.97 scale spring on press and a bouncier
 * release spring. Uses the system low-motion setting to skip the scale animation.
 */
internal fun Modifier.couiPressable(
    enabled: Boolean = true,
    scaleTo: Float = CouiMotionTokens.PressScale,
    pressTint: Color? = null,
    haptic: Boolean = false,
    role: Role = Role.Button,
    onClick: () -> Unit,
): Modifier = composed {
    val view = LocalView.current
    val motion = rememberMotionEnabled()
    var pressed by remember { mutableStateOf(false) }
    val scale = remember { Animatable(1f) }
    val scope = rememberCoroutineScope()
    val currentOnClick by rememberUpdatedState(onClick)

    fun settle(down: Boolean) {
        pressed = down
        scope.launch {
            if (down) {
                scale.animateTo(
                    if (motion) scaleTo else 1f,
                    if (motion) CouiMotionTokens.pressSpring() else tween(0),
                )
            } else {
                scale.animateTo(1f, if (motion) CouiMotionTokens.releaseSpring() else tween(0))
            }
        }
    }

    this
        .then(if (pressTint != null && pressed) Modifier.background(pressTint) else Modifier)
        .semantics {
            if (enabled) {
                this.role = role
                onClick {
                    currentOnClick()
                    true
                }
            }
        }
        .focusable(enabled)
        .onKeyEvent { event ->
            if (enabled && event.type == KeyEventType.KeyUp &&
                (event.key == Key.Enter || event.key == Key.Spacebar)
            ) {
                if (haptic) performCouiSwitchHaptic(view)
                currentOnClick()
                true
            } else {
                false
            }
        }
        .graphicsLayer {
            scaleX = scale.value
            scaleY = scale.value
        }
        .pointerInput(enabled) {
            if (!enabled) return@pointerInput
            detectTapGestures(
                onPress = {
                    settle(true)
                    tryAwaitRelease()
                    settle(false)
                },
                onTap = {
                    if (haptic) performCouiSwitchHaptic(view)
                    currentOnClick()
                },
            )
        }
}

/**
 * Keeps content composed while its exit animation runs, then reports completion. Dialogs, panels
 * and the clipboard drawer use this so windows are only removed after the exit settles.
 */
@Composable
internal fun CouiScaleVisibility(
    visible: Boolean,
    onDismissFinished: () -> Unit = {},
    modifier: Modifier = Modifier,
    enterFrom: Float = 0.92f,
    content: @Composable () -> Unit,
) {
    var mounted by remember { mutableStateOf(visible) }
    val progress = remember { Animatable(if (visible) 1f else 0f) }
    val latestDismiss by rememberUpdatedState(onDismissFinished)

    LaunchedEffect(visible) {
        if (visible) {
            mounted = true
            progress.animateTo(1f, CouiMotionTokens.springOf(response = 0.35f, bounce = 0.15f))
        } else if (mounted) {
            progress.animateTo(0f, tween(durationMillis = CouiMotionTokens.DialogExitMs))
            mounted = false
            latestDismiss()
        }
    }
    if (!mounted) return
    Box(
        modifier.graphicsLayer {
            val p = progress.value.coerceIn(0f, 1f)
            alpha = p
            val s = enterFrom + (1f - enterFrom) * p
            scaleX = s
            scaleY = s
        },
        contentAlignment = Alignment.Center,
    ) {
        content()
    }
}

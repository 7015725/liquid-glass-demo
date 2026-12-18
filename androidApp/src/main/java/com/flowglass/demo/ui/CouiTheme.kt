package com.flowglass.demo.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.LocalOverscrollFactory
import androidx.compose.foundation.background
import androidx.compose.ui.draw.clip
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
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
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
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.kyant.shapes.UnevenRoundedRectangle
import kotlinx.coroutines.coroutineScope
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
    pressShape: Shape? = null,
    haptic: Boolean = false,
    role: Role = Role.Button,
    pressSpec: SpringSpec<Float> = CouiMotionTokens.pressSpring(),
    releaseSpec: SpringSpec<Float> = CouiMotionTokens.releaseSpring(),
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
                    if (motion) pressSpec else tween(0),
                )
            } else {
                scale.animateTo(1f, if (motion) releaseSpec else tween(0))
            }
        }
    }

    this
        .then(
            if (pressTint != null && pressed) {
                Modifier.clip(pressShape ?: RectangleShape).background(pressTint)
            } else {
                Modifier
            },
        )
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
 * Keeps content composed while its enter/exit spring channels run, then reports completion.
 * Dialogs, panels and the clipboard drawer use this so windows are only removed after settle.
 */
@Composable
internal fun CouiScaleVisibility(
    visible: Boolean,
    onDismissFinished: () -> Unit = {},
    modifier: Modifier = Modifier,
    enterFrom: Float = CouiMotionTokens.DialogEnterScale,
    exitTo: Float = CouiMotionTokens.DialogEnterScale,
    content: @Composable () -> Unit,
) {
    var mounted by remember { mutableStateOf(visible) }
    val scale = remember { Animatable(enterFrom) }
    val alpha = remember { Animatable(0f) }
    val latestDismiss by rememberUpdatedState(onDismissFinished)

    LaunchedEffect(visible) {
        if (visible) {
            mounted = true
            coroutineScope {
                launch { scale.animateTo(1f, CouiMotionTokens.menuOpenScale()) }
                launch { alpha.animateTo(1f, CouiMotionTokens.menuOpenOpacity()) }
            }
        } else if (mounted) {
            coroutineScope {
                launch { scale.animateTo(exitTo, CouiMotionTokens.menuCloseScale()) }
                launch { alpha.animateTo(0f, CouiMotionTokens.menuCloseOpacity()) }
            }
            mounted = false
            latestDismiss()
        }
    }
    if (!mounted) return
    Box(
        modifier.graphicsLayer {
            val s = scale.value
            scaleX = s
            scaleY = s
            this.alpha = alpha.value.coerceIn(0f, 1f)
        },
        contentAlignment = Alignment.Center,
    ) {
        content()
    }
}

/** Top-only continuous ColorOS 17 sheet shape (28dp top corners). */
internal fun couiTopSheetShape(radius: Dp = Corners.Sheet): Shape {
    val flat = 0.dp
    return UnevenRoundedRectangle(
        topStart = radius,
        topEnd = radius,
        bottomEnd = flat,
        bottomStart = flat,
    )
}

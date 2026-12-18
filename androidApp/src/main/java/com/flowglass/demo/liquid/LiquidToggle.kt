// Adapted from Kyant0/AndroidLiquidGlass (Apache-2.0): components/LiquidToggle.kt
package com.flowglass.demo.liquid

import android.view.KeyEvent
import android.view.View
import android.view.ViewTreeObserver
import androidx.compose.foundation.focusable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.fastCoerceIn
import androidx.compose.ui.util.lerp
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberBackdrop
import com.kyant.backdrop.backdrops.rememberCombinedBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.flowglass.demo.liquid.DampedDragAnimation
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.highlight.Highlight
import com.kyant.backdrop.shadow.InnerShadow
import com.kyant.backdrop.shadow.Shadow
import com.kyant.shapes.Capsule
import com.flowglass.demo.ui.AppStyle
import com.flowglass.demo.ui.C
import com.flowglass.demo.ui.UiStyle
import com.flowglass.demo.ui.CouiSwitch
import com.flowglass.demo.ui.themedBlur
import com.flowglass.demo.ui.themedLensX
import com.flowglass.demo.ui.themedLensY
import com.flowglass.demo.ui.themedVibrancy
import kotlinx.coroutines.flow.collectLatest
import top.yukonga.miuix.kmp.basic.Switch
import kotlinx.coroutines.launch

private data class ToggleKey(val keyCode: Int, val deviceId: Int, val source: Int, val scanCode: Int)

@Composable
fun LiquidToggle(
    selected: () -> Boolean,
    onSelect: (Boolean) -> Unit,
    backdrop: Backdrop,
    modifier: Modifier = Modifier,
    label: String? = null
) {
    // Miuix switch: same state contract, native HyperOS look.
    when (AppStyle.current) {
        UiStyle.MIUIX -> {
            Switch(
                checked = selected(),
                onCheckedChange = { onSelect(it) },
                modifier = modifier.semantics { if (label != null) contentDescription = label },
            )
            return
        }
        UiStyle.COUI -> {
            CouiSwitch(
                checked = selected(),
                onCheckedChange = { onSelect(it) },
                modifier = modifier,
                label = label,
            )
            return
        }
        UiStyle.GLASS -> Unit
    }
    val accentColor = C.Primary
    val trackColor = C.ToggleTrack

    val density = LocalDensity.current
    val isLtr = LocalLayoutDirection.current == LayoutDirection.Ltr
    val dragWidth = with(density) { 20f.dp.toPx() }
    val animationScope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    val currentSelected by rememberUpdatedState(selected)
    val currentOnSelect by rememberUpdatedState(onSelect)
    val currentIsLtr by rememberUpdatedState(isLtr)
    val currentDragWidth by rememberUpdatedState(dragWidth)
    var didDrag by remember { mutableStateOf(false) }
    var fraction by remember { mutableFloatStateOf(if (currentSelected()) 1f else 0f) }
    var gestureGeneration by remember { mutableLongStateOf(0L) }
    val view = LocalView.current
    // Keep only the latest downTime per native key; Compose can drop a second logical UP.
    val pressedKeys = remember(view) { mutableMapOf<ToggleKey, Long>() }
    DisposableEffect(view) {
        // Window focus can leave and return without changing the focused Compose node.
        val listener = ViewTreeObserver.OnWindowFocusChangeListener { focused ->
            if (!focused) pressedKeys.clear()
        }
        var observer: ViewTreeObserver? = null
        fun detach() {
            observer?.takeIf { it.isAlive }?.removeOnWindowFocusChangeListener(listener)
            observer = null
            pressedKeys.clear()
        }
        val attachListener = object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {
                observer = v.viewTreeObserver.also { it.addOnWindowFocusChangeListener(listener) }
            }

            override fun onViewDetachedFromWindow(v: View) = detach()
        }
        view.addOnAttachStateChangeListener(attachListener)
        if (view.isAttachedToWindow) attachListener.onViewAttachedToWindow(view)
        onDispose {
            view.removeOnAttachStateChangeListener(attachListener)
            detach()
        }
    }

    fun settleAfterRelease(generation: Long, preview: Boolean? = null) {
        // Give the host two frames to publish the real value (it may refuse or defer).
        animationScope.launch {
            withFrameNanos { }
            withFrameNanos { }
            if (generation != gestureGeneration) return@launch
            val committed = currentSelected()
            if (committed != preview) fraction = if (committed) 1f else 0f
        }
    }

    val dampedDragAnimation = remember(animationScope) {
        DampedDragAnimation(
            animationScope = animationScope,
            initialValue = fraction,
            valueRange = 0f..1f,
            visibilityThreshold = 0.001f,
            initialScale = 1f,
            pressedScale = 1.5f,
            onDragStarted = {
                gestureGeneration++ // Any pending feedback belongs to an older gesture.
                // Every gesture starts from the state the parent actually holds, so a preview
                // left behind by an earlier cancelled press can never leak into this one.
                didDrag = false
                fraction = if (currentSelected()) 1f else 0f
            },
            onDragCancelled = {
                // Parent scroll or ACTION_CANCEL: spring back to the real selection and never
                // run the business callback. For the keep-alive switch that callback would
                // clear the checked service list.
                didDrag = false
                fraction = if (currentSelected()) 1f else 0f
            },
            onDragStopped = {
                val generation = gestureGeneration
                val latest = currentSelected()
                if (didDrag) {
                    val desired = fraction >= 0.5f
                    didDrag = false
                    if (desired == latest) {
                        // Returning to the endpoint the switch already sits on is not a toggle.
                        fraction = if (latest) 1f else 0f
                    } else {
                        fraction = if (desired) 1f else 0f
                        currentOnSelect(desired)
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        settleAfterRelease(generation, preview = desired)
                    }
                } else {
                    didDrag = false
                    currentOnSelect(!latest)
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    settleAfterRelease(generation)
                }
            },
            onDrag = { _, dragAmount ->
                // Only a confirmed horizontal drag reaches this callback; the gesture inspector
                // cancels a vertical scroll before it can turn into a toggle.
                didDrag = true
                val delta = dragAmount.x / currentDragWidth
                fraction =
                    if (currentIsLtr) (fraction + delta).fastCoerceIn(0f, 1f)
                    else (fraction - delta).fastCoerceIn(0f, 1f)
            }
        )
    }
    LaunchedEffect(dampedDragAnimation) {
        snapshotFlow { fraction }
            .collectLatest { fraction ->
                dampedDragAnimation.updateValue(fraction)
            }
    }
    LaunchedEffect(dampedDragAnimation) {
        snapshotFlow { currentSelected() }
            .collectLatest { isSelected ->
                val target = if (isSelected) 1f else 0f
                // A held drag owns the preview; release/cancel reconciles against live selection.
                if (!didDrag && target != fraction) {
                    fraction = target
                    dampedDragAnimation.animateToValue(target)
                }
            }
    }

    val trackBackdrop = rememberLayerBackdrop()

    fun activate() {
        currentOnSelect(!currentSelected())
    }

    Box(
        modifier
            .onKeyEvent { event ->
                val native = event.nativeKeyEvent
                when (native.keyCode) {
                    KeyEvent.KEYCODE_SPACE, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER,
                    KeyEvent.KEYCODE_DPAD_CENTER -> Unit
                    else -> return@onKeyEvent false
                }
                if (native.action != KeyEvent.ACTION_DOWN && native.action != KeyEvent.ACTION_UP) {
                    return@onKeyEvent false
                }
                if (!view.hasWindowFocus()) {
                    pressedKeys.clear()
                    return@onKeyEvent true
                }
                val key = ToggleKey(native.keyCode, native.deviceId, native.source, native.scanCode)
                if (native.action == KeyEvent.ACTION_DOWN) {
                    if (native.isCanceled) {
                        pressedKeys.remove(key, native.downTime)
                    } else if (native.repeatCount == 0) {
                        pressedKeys[key] = native.downTime
                    }
                } else if (pressedKeys.remove(key, native.downTime) && !native.isCanceled) {
                    activate()
                }
                // Consume invalid/canceled activation events as well, so a parent cannot act on them.
                true
            }
            .onFocusChanged { if (!it.isFocused) pressedKeys.clear() }
            .focusable()
            .heightIn(min = 48.dp)
            .semantics(mergeDescendants = true) {
                role = Role.Switch
                toggleableState = if (currentSelected()) ToggleableState.On else ToggleableState.Off
                if (label != null) contentDescription = label
                onClick {
                    activate()
                    true
                }
            },
        contentAlignment = Alignment.CenterStart
    ) {
        Box(
            Modifier
                .layerBackdrop(trackBackdrop)
                .clip(Capsule())
                .drawBehind {
                    val fraction = dampedDragAnimation.value
                    drawRect(lerp(trackColor, accentColor, fraction))
                }
                .size(60f.dp, 30f.dp)
        )

        Box(
            Modifier
                .testTag("liquid-toggle-thumb")
                .graphicsLayer {
                    val fraction = dampedDragAnimation.value
                    val padding = 3f.dp.toPx()
                    translationX =
                        if (isLtr) lerp(padding, padding + dragWidth, fraction)
                        else lerp(-padding, -(padding + dragWidth), fraction)
                }
                .then(dampedDragAnimation.modifier)
                .drawBackdrop(
                    backdrop = rememberCombinedBackdrop(
                        backdrop,
                        rememberBackdrop(trackBackdrop) { drawBackdrop ->
                            val progress = dampedDragAnimation.pressProgress
                            val scaleX = lerp(2f / 3f, 0.75f, progress)
                            val scaleY = lerp(0f, 0.75f, progress)
                            scale(scaleX, scaleY) {
                                drawBackdrop()
                            }
                        }
                    ),
                    shape = { Capsule() },
                    effects = {
                        val progress = dampedDragAnimation.pressProgress
                        blur(themedBlur(8.dp.toPx() * (1f - progress)))
                        lens(
                            themedLensX(5.dp.toPx() * progress),
                            themedLensY(10.dp.toPx() * progress),
                            chromaticAberration = true
                        )
                    },
                    highlight = {
                        val progress = dampedDragAnimation.pressProgress
                        if (progress <= 0f) null else Highlight.Ambient.copy(
                            width = Highlight.Ambient.width / 1.5f,
                            blurRadius = Highlight.Ambient.blurRadius / 1.5f,
                            alpha = progress
                        )
                    },
                    shadow = {
                        Shadow(
                            radius = 4f.dp,
                            color = C.ToggleShadow
                        )
                    },
                    innerShadow = {
                        val progress = dampedDragAnimation.pressProgress
                        if (progress <= 0f) null else InnerShadow(
                            radius = 4f.dp * progress,
                            alpha = progress
                        )
                    },
                    layerBlock = {
                        scaleX = dampedDragAnimation.scaleX
                        scaleY = dampedDragAnimation.scaleY
                        val velocity = dampedDragAnimation.velocity / 50f
                        scaleX /= 1f - (velocity * 0.75f).fastCoerceIn(-0.2f, 0.2f)
                        scaleY *= 1f - (velocity * 0.25f).fastCoerceIn(-0.2f, 0.2f)
                    },
                    onDrawSurface = {
                        val progress = dampedDragAnimation.pressProgress
                        drawRect(C.ToggleThumb.copy(alpha = 1f - progress))
                    }
                )
                .size(34f.dp, 24f.dp)
        )
    }
}

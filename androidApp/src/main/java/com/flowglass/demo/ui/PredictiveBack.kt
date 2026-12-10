package com.flowglass.demo.ui

import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException

internal fun predictiveBackOffset(progress: Float): Float =
    progress.coerceIn(0f, 1f)

/**
 * 只负责“当前页”的返回进度视觉；真正的页面关闭仍由调用方的 onBack 改状态。
 * 手势取消就回零，手势提交就执行 onBack，不额外维护第二套返回栈。
 */
@Composable
internal fun rememberPredictiveBackModifier(
    enabled: Boolean,
    onBack: () -> Unit,
): Modifier {
    val progress = remember { Animatable(0f) }
    val currentOnBack by rememberUpdatedState(onBack)

    LaunchedEffect(enabled) {
        if (!enabled) progress.snapTo(0f)
    }

    PredictiveBackHandler(enabled = enabled) { events ->
        try {
            events.collect { event -> progress.snapTo(event.progress) }
            progress.snapTo(0f)
            currentOnBack()
        } catch (cancelled: CancellationException) {
            progress.snapTo(0f)
            throw cancelled
        }
    }

    return Modifier.graphicsLayer {
        val p = predictiveBackOffset(progress.value)
        translationX = p * 48.dp.toPx()
        alpha = 1f - p * 0.08f
    }
}

package com.flowglass.demo.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.ScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.kyant.shapes.Capsule
import com.kyant.shapes.RoundedRectangle
import kotlinx.coroutines.launch

/**
 * Shared long-press drag reorder list for editor rows. The whole row is the drag surface; tapping
 * still invokes [onItemClick]. Items must carry a stable [keyOf] so a drop can animate into place
 * after the caller writes the new order.
 */
@Composable
internal fun <T> DragReorderColumn(
    items: List<T>,
    keyOf: (T) -> Any,
    onMove: (fromIndex: Int, toIndex: Int) -> Unit,
    onItemClick: (T) -> Unit,
    itemLabel: (index: Int, item: T) -> String,
    modifier: Modifier = Modifier,
    spacing: Dp = 0.dp,
    stepGap: Dp = spacing,
    divider: (@Composable () -> Unit)? = null,
    itemTag: (index: Int, item: T) -> String? = { _, _ -> null },
    onDragPointer: (Float) -> Unit = {},
    content: @Composable (index: Int, item: T, dragging: Boolean) -> Unit,
) {
    var previewOrder by remember { mutableStateOf<List<Any>?>(null) }
    var draggingKey by remember { mutableStateOf<Any?>(null) }
    var startIndex by remember { mutableIntStateOf(0) }
    var dragY by remember { mutableFloatStateOf(0f) }
    val offset = remember { Animatable(0f) }
    val heights = remember { mutableMapOf<Any, Int>() }
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    val dragShape = RoundedRectangle(Corners.Md)
    val dragShadow = with(density) {
        when (AppStyle.current) {
            UiStyle.MIUIX -> 3.dp.toPx()
            UiStyle.COUI -> 4.dp.toPx()
            UiStyle.GLASS -> 10.dp.toPx()
        }
    }
    val latestItems by rememberUpdatedState(items)
    val latestKeyOf by rememberUpdatedState(keyOf)
    val latestMove by rememberUpdatedState(onMove)
    val latestClick by rememberUpdatedState(onItemClick)
    val latestPointer by rememberUpdatedState(onDragPointer)
    val latestLabel by rememberUpdatedState(itemLabel)
    val gapPx = with(density) { stepGap.toPx() }

    val shown = previewOrder?.let { order ->
        order.mapNotNull { key -> latestItems.firstOrNull { latestKeyOf(it) == key } }
    } ?: items

    fun movePreview(key: Any, direction: Int) {
        val order = (previewOrder ?: latestItems.map { latestKeyOf(it) }).toMutableList()
        val from = order.indexOf(key)
        val to = from + direction
        if (from >= 0 && to in order.indices) {
            order[from] = order[to]
            order[to] = key
            previewOrder = order
        }
    }

    Column(modifier, verticalArrangement = Arrangement.spacedBy(spacing)) {
        shown.forEachIndexed { index, item ->
            if (divider != null && index > 0) divider()
            val itemKey = keyOf(item)
            key(itemKey) {
                val isDragging = draggingKey == itemKey
                var topInRoot by remember(itemKey) { mutableFloatStateOf(0f) }
                val label = itemLabel(index, item)
                val tag = itemTag(index, item)
                Box(
                    Modifier
                        .fillMaxWidth()
                        .zIndex(if (isDragging) 1f else 0f)
                        .graphicsLayer {
                            if (isDragging) {
                                translationY = offset.value
                                scaleX = 1.01f
                                scaleY = 1.01f
                                shape = dragShape
                                clip = true
                                shadowElevation = dragShadow
                            }
                        }
                        .then(
                            if (isDragging) {
                                Modifier.background(C.Card, dragShape)
                                    .then(if (!AppStyle.current.usesGlassBackdrop) Modifier.border(1.dp, C.Divider, dragShape) else Modifier)
                            } else Modifier.animatePlacement(),
                        )
                        .then(if (tag != null) Modifier.testTag(tag) else Modifier)
                        .semantics {
                            contentDescription = label
                            role = Role.Button
                            onClick(label = label) {
                                latestClick(item)
                                true
                            }
                        }
                        .pointerInput(itemKey) {
                            detectTapGestures {
                                if (draggingKey == null) latestClick(item)
                            }
                        }
                        .pointerInput(itemKey) {
                            detectDragGesturesAfterLongPress(
                                onDragStart = {
                                    if (draggingKey == null) {
                                        draggingKey = itemKey
                                        startIndex = latestItems.indexOfFirst { latestKeyOf(it) == itemKey }
                                        previewOrder = latestItems.map { latestKeyOf(it) }
                                        dragY = 0f
                                        scope.launch { offset.snapTo(0f) }
                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    }
                                },
                                onDragEnd = {
                                    if (draggingKey == itemKey) {
                                        val target = previewOrder?.indexOf(itemKey) ?: startIndex
                                        if (target != startIndex) latestMove(startIndex, target)
                                        previewOrder = null
                                        dragY = 0f
                                        scope.launch {
                                            offset.animateTo(0f, MotionTokens.DragReturn)
                                            if (draggingKey == itemKey) draggingKey = null
                                        }
                                    }
                                },
                                onDragCancel = {
                                    previewOrder = null
                                    dragY = 0f
                                    scope.launch {
                                        offset.animateTo(0f, MotionTokens.DragReturn)
                                        if (draggingKey == itemKey) draggingKey = null
                                    }
                                },
                                onDrag = { change, amount ->
                                    change.consume()
                                    if (draggingKey == itemKey) {
                                        dragY += amount.y
                                        while (true) {
                                            val order = previewOrder ?: latestItems.map { latestKeyOf(it) }
                                            val pos = order.indexOf(itemKey)
                                            if (pos < 0) break
                                            val downStep = order.getOrNull(pos + 1)?.let { key ->
                                                heights[key]?.let { it + gapPx }
                                            }
                                            val upStep = order.getOrNull(pos - 1)?.let { key ->
                                                heights[key]?.let { it + gapPx }
                                            }
                                            when {
                                                downStep != null && dragY > downStep / 2f -> {
                                                    movePreview(itemKey, 1)
                                                    dragY -= downStep
                                                }
                                                upStep != null && dragY < -upStep / 2f -> {
                                                    movePreview(itemKey, -1)
                                                    dragY += upStep
                                                }
                                                else -> break
                                            }
                                        }
                                        scope.launch { offset.snapTo(dragY) }
                                        latestPointer(topInRoot + change.position.y)
                                    }
                                },
                            )
                        }
                        .onGloballyPositioned {
                            topInRoot = it.positionInRoot().y
                            heights[itemKey] = it.size.height
                        },
                ) {
                    content(index, item, isDragging)
                    if (isDragging) {
                        Box(
                            Modifier.align(Alignment.TopCenter).fillMaxWidth()
                                .padding(horizontal = 16.dp).height(2.dp)
                                .clip(Capsule()).background(C.Primary),
                        )
                    }
                }
            }
        }
    }
}

/** Page-level edge auto scroll shared by `verticalScroll` editor lists. */
@Composable
internal fun rememberEditorAutoScroll(scrollState: ScrollState): (Float) -> Unit {
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val screenHeightPx = with(density) { rememberWindowContainerHeightDp().toPx() }
    val edgePx = with(density) { 72.dp.toPx() }
    return remember(scrollState, scope, screenHeightPx, edgePx) {
        { pointerY ->
            val delta = when {
                pointerY < edgePx -> (pointerY - edgePx) * 0.45f
                pointerY > screenHeightPx - edgePx -> (pointerY - (screenHeightPx - edgePx)) * 0.45f
                else -> 0f
            }
            if (delta != 0f) scope.launch { scrollState.scrollBy(delta.coerceIn(-28f, 28f)) }
        }
    }
}

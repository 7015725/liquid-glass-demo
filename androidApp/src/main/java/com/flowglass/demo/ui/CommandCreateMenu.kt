package com.flowglass.demo.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.*
import com.kyant.backdrop.Backdrop

/** Root-owned dropdown: outside touch consumes once, so pressing + cannot dismiss/reopen a Popup. */
@Composable
internal fun CommandCreateMenu(anchor: Rect?, auto: Boolean, progress: MenuProgress, backdrop: Backdrop,
    onDismiss: () -> Unit, onCommand: () -> Unit, onCategory: () -> Unit) {
    if (anchor == null) return
    BackHandler(onBack = onDismiss)
    val density = LocalDensity.current
    var measured by remember { mutableStateOf(IntSize.Zero) }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val window = with(density) { IntSize(maxWidth.roundToPx(), maxHeight.roundToPx()) }
        val width = maxWidth.coerceAtMost(232.dp)
        val offset = menuOffset(
            IntRect(anchor.left.toInt(), anchor.top.toInt(), anchor.right.toInt(), anchor.bottom.toInt()),
            window, if (measured == IntSize.Zero) with(density) { IntSize(width.roundToPx(), 112.dp.roundToPx()) } else measured,
            with(density) { 8.dp.roundToPx() }, with(density) { 6.dp.roundToPx() },
        )
        Box(Modifier.fillMaxSize().testTag("command-create-dismiss")
            .pointerInput(onDismiss) { detectTapGestures { onDismiss() } })
        MenuSurface(
            listOf(
                MenuItemSpec(if (auto) "新建自动指令" else "新建一键指令", Ic.Plus, onClick = onCommand),
                MenuItemSpec("新建分类", Ic.Grid, onClick = onCategory),
            ), onDismiss,
            Modifier.offset { offset }
                .graphicsLayer {
                    val p = progress.value
                    alpha = p.coerceIn(0f, 1f)
                    val s = 0.6f + 0.4f * p
                    scaleX = s; scaleY = s
                    transformOrigin = TransformOrigin(1f, 0f)
                }
                .onSizeChanged { measured = it }.testTag("command-create-menu"),
            width = width, itemHeight = 48.dp, maxHeight = maxHeight - 16.dp,
            dividers = true, flexibleRows = true, backdrop = backdrop,
        )
    }
}

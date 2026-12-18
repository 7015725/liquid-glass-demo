package com.flowglass.demo.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.*
import com.kyant.backdrop.Backdrop

/** Root-owned dropdown: outside touch consumes once, so pressing + cannot dismiss/reopen a Popup. */
@Composable
internal fun CommandCreateMenu(
    show: Boolean,
    anchor: Rect?,
    auto: Boolean,
    progress: MenuProgress,
    backdrop: Backdrop,
    onDismiss: () -> Unit,
    onCommand: () -> Unit,
    onCategory: () -> Unit,
    onTemplate: (() -> Unit)? = null,
) {
    val items = buildList {
        add(MenuItemSpec(if (auto) "新建自动指令" else "新建一键指令", Ic.Plus, onClick = onCommand))
        if (onTemplate != null) {
            add(MenuItemSpec("从场景模板创建", Ic.Layers, onClick = onTemplate))
        }
        add(MenuItemSpec("新建分类", Ic.Grid, onClick = onCategory))
    }
    if (AppStyle.current.usesMiuixControls) {
        AnchoredMenu(show = show, anchor = anchor, onDismiss = onDismiss, items = items)
        return
    }
    if (anchor == null) return
    BackHandler(onBack = onDismiss)
    val coui = AppStyle.current == UiStyle.COUI
    val density = LocalDensity.current
    var measured by remember { mutableStateOf(IntSize.Zero) }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val window = with(density) { IntSize(maxWidth.roundToPx(), maxHeight.roundToPx()) }
        val width = maxWidth.coerceAtMost(232.dp)
        val rowHeight = if (coui) 44.dp else 48.dp
        val estimatedHeight = (items.size * if (coui) 44 else 48 + if (coui) 16 else 16).dp
        val popup = if (measured == IntSize.Zero) with(density) { IntSize(width.roundToPx(), estimatedHeight.roundToPx()) } else measured
        val offset = menuOffset(
            IntRect(anchor.left.toInt(), anchor.top.toInt(), anchor.right.toInt(), anchor.bottom.toInt()),
            window, popup,
            with(density) { 8.dp.roundToPx() }, with(density) { 6.dp.roundToPx() },
        )
        val pivotX = (anchor.center.x - offset.x) / popup.width
        val pivotY = (anchor.center.y - offset.y) / popup.height
        Box(Modifier.fillMaxSize().testTag("command-create-dismiss")
            .pointerInput(onDismiss) { detectTapGestures { onDismiss() } })
        if (coui) {
            CouiMenuSurface(
                items = items,
                onDismiss = onDismiss,
                modifier = Modifier.offset { offset }
                    .onSizeChanged { measured = it }.testTag("command-create-menu"),
                width = width,
                itemHeight = rowHeight,
                maxHeight = maxHeight - 16.dp,
                dividers = true,
            )
        } else {
            MenuSurface(
                items, onDismiss,
                Modifier.offset { offset }
                    .pressOriginTransition(progress, pivotX, pivotY)
                    .onSizeChanged { measured = it }.testTag("command-create-menu"),
                width = width, itemHeight = rowHeight, maxHeight = maxHeight - 16.dp,
                dividers = true, flexibleRows = true, backdrop = backdrop,
            )
        }
    }
}

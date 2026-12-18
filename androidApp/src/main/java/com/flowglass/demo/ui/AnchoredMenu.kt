package com.flowglass.demo.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.shapes.Capsule
import com.kyant.shapes.RoundedRectangle
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import top.yukonga.miuix.kmp.basic.DropdownImpl
import top.yukonga.miuix.kmp.basic.DropdownItem
import top.yukonga.miuix.kmp.basic.ListPopupColumn
import top.yukonga.miuix.kmp.window.WindowListPopup

typealias MenuProgress = Animatable<Float, AnimationVector1D>

internal data class MenuItemSpec(
    val label: String,
    val icon: Ic? = null,
    val danger: Boolean = false,
    val enabled: Boolean = true,
    val testTag: String? = null,
    val dismissOnClick: Boolean = true,
    val onClick: () -> Unit,
)

/**
 * Shared dropdown surface. It has no fixed negative offsets: the provider flips above the anchor
 * and clamps to the window so a menu near an edge is never cut off.
 */
internal class MiuixMenuPositionProvider(private val anchor: Rect) : top.yukonga.miuix.kmp.basic.PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect,
        windowBounds: IntRect,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize,
        popupMargin: IntRect,
        alignment: top.yukonga.miuix.kmp.basic.PopupPositionProvider.Align,
    ): IntOffset {
        val rect = IntRect(
            left = anchor.left.roundToInt(),
            top = anchor.top.roundToInt(),
            right = anchor.right.roundToInt(),
            bottom = anchor.bottom.roundToInt(),
        )
        return menuOffset(
            rect,
            window = IntSize(windowBounds.width, windowBounds.height),
            popup = popupContentSize,
            marginPx = 8,
            gapPx = 6,
        )
    }

    override fun getMargins(): androidx.compose.foundation.layout.PaddingValues =
        androidx.compose.foundation.layout.PaddingValues(0.dp)
}

@Composable
internal fun MiuixAnchoredMenu(
    show: Boolean,
    anchor: Rect,
    onDismiss: () -> Unit,
    content: @Composable () -> Unit,
) {
    WindowListPopup(
        show = show,
        popupPositionProvider = remember(anchor) { MiuixMenuPositionProvider(anchor) },
        onDismissRequest = onDismiss,
    ) {
        ListPopupColumn { content() }
    }
}

@Composable
internal fun MiuixMenuRow(
    optionSize: Int,
    index: Int,
    item: MenuItemSpec,
    onDismiss: () -> Unit,
) {
    val selected = item.label.startsWith("✓ ")
    val color = when {
        !item.enabled -> C.Muted
        item.danger -> C.Bad
        else -> C.OnSurface
    }
    DropdownImpl(
        item = DropdownItem(
            text = item.label.removePrefix("✓ "),
            enabled = item.enabled,
            selected = selected,
            icon = item.icon?.let { ic ->
                { modifier -> LineIcon(ic, color, 20.dp, modifier = modifier) }
            },
        ),
        optionSize = optionSize,
        isSelected = selected,
        index = index,
        enabled = item.enabled,
        onSelectedIndexChange = {
            if (item.dismissOnClick) onDismiss()
            if (item.enabled) item.onClick()
        },
    )
}

@Composable
internal fun AnchoredMenu(
    show: Boolean,
    anchor: Rect?,
    onDismiss: () -> Unit,
    items: List<MenuItemSpec>,
) {
    if (anchor == null || items.isEmpty()) return
    if (AppStyle.current.usesMiuixControls) {
        MiuixAnchoredMenu(show = show, anchor = anchor, onDismiss = onDismiss) {
            items.forEachIndexed { index, item ->
                MiuixMenuRow(items.size, index, item, onDismiss)
            }
        }
        return
    }
    val coui = AppStyle.current == UiStyle.COUI
    var mounted by remember { mutableStateOf(show) }
    LaunchedEffect(show) {
        if (show) mounted = true
    }
    if (coui) {
        if (!mounted) return
    } else {
        if (!show) return
    }
    Popup(
        popupPositionProvider = remember(anchor) { MenuPositionProvider(anchor) },
        onDismissRequest = onDismiss,
        properties = PopupProperties(focusable = true),
    ) {
        if (coui) {
            CouiMenuTransitionHost(
                request = if (show) Unit else null,
                onDismissed = { mounted = false },
            ) { _, _ ->
                CouiMenuSurface(items, onDismiss)
            }
        } else {
            MenuSurface(items, onDismiss)
        }
    }
}

/**
 * In-tree variant of [AnchoredMenu] for hosts that can supply the page backdrop. A real Popup
 * lives in its own window and cannot sample the page, so the editor's more-menu uses this to stay
 * liquid-glass like the long-press and create menus.
 */
@Composable
internal fun OverlayMenu(
    anchor: Rect?,
    open: Boolean,
    onDismiss: () -> Unit,
    items: List<MenuItemSpec>,
    backdrop: Backdrop,
    width: Dp = 208.dp,
    itemHeight: Dp = 44.dp,
) {
    when (AppStyle.current) {
        UiStyle.MIUIX -> {
            AnchoredMenu(show = open, anchor = anchor, onDismiss = onDismiss, items = items)
            return
        }
        UiStyle.COUI -> {
            BackHandler(enabled = open, onBack = onDismiss)
            CouiMenuTransitionHost(if (open) Unit else null) { _, _ ->
                BoxWithConstraints(Modifier.fillMaxSize()) {
                    val density = LocalDensity.current
                    val window = with(density) { IntSize(maxWidth.roundToPx(), maxHeight.roundToPx()) }
                    val margin = with(density) { 8.dp.roundToPx() }
                    val gap = with(density) { 6.dp.roundToPx() }
                    val menuW = with(density) { width.roundToPx() }
                    val menuH = with(density) { (itemHeight * items.size + 8.dp * 2).roundToPx() }
                    val rect = anchor?.let {
                        IntRect(it.left.roundToInt(), it.top.roundToInt(), it.right.roundToInt(), it.bottom.roundToInt())
                    } ?: IntRect.Zero
                    val offset = menuOffset(rect, window, IntSize(menuW, menuH), margin, gap)
                    Box(
                        Modifier.fillMaxSize().pointerInput(onDismiss) {
                            detectTapGestures { onDismiss() }
                        },
                    )
                    CouiMenuSurface(
                        items = items,
                        onDismiss = onDismiss,
                        modifier = Modifier.offset { IntOffset(offset.x, offset.y) },
                        width = width,
                        itemHeight = itemHeight,
                    )
                }
            }
            return
        }
        UiStyle.GLASS -> Unit
    }
    // No early return: the transition host must stay composed to play the exit frame.
    BackHandler(enabled = open, onBack = onDismiss)
    // Unit stands in as the request payload; a null value is what starts the close animation.
    MenuTransitionHost(if (open) Unit else null) { _, progress ->
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val density = LocalDensity.current
            val window = with(density) { IntSize(maxWidth.roundToPx(), maxHeight.roundToPx()) }
            val margin = with(density) { 8.dp.roundToPx() }
            val gap = with(density) { 6.dp.roundToPx() }
            val menuW = with(density) { width.roundToPx() }
            // The item list is static, so a measured estimate keeps the first frame in place.
            val menuH = with(density) { (itemHeight * items.size + 6.dp * 2).roundToPx() }
            val rect = anchor?.let {
                IntRect(it.left.roundToInt(), it.top.roundToInt(), it.right.roundToInt(), it.bottom.roundToInt())
            } ?: IntRect.Zero
            val offset = menuOffset(rect, window, IntSize(menuW, menuH), margin, gap)
            val pivotX = (rect.right - offset.x) / menuW.toFloat()
            val pivotY = (rect.bottom - offset.y) / menuH.toFloat()
            Box(Modifier.fillMaxSize().pointerInput(onDismiss) { detectTapGestures { onDismiss() } })
            MenuSurface(
                items = items,
                onDismiss = onDismiss,
                modifier = Modifier
                    .offset { IntOffset(offset.x, offset.y) }
                    .pressOriginTransition(progress, pivotX, pivotY),
                width = width,
                itemHeight = itemHeight,
                backdrop = backdrop,
            )
        }
    }
}

/** Pure position math, kept separate so edge cases can be tested without a Popup window. */
internal fun menuOffset(
    anchor: IntRect,
    window: IntSize,
    popup: IntSize,
    marginPx: Int,
    gapPx: Int,
): IntOffset {
    val maxX = (window.width - popup.width - marginPx).coerceAtLeast(marginPx)
    val x = (anchor.right - popup.width).coerceIn(marginPx, maxX)
    val below = anchor.bottom + gapPx
    val above = anchor.top - popup.height - gapPx
    val maxY = (window.height - popup.height - marginPx).coerceAtLeast(marginPx)
    val y = if (below <= maxY) below else above.coerceIn(marginPx, maxY)
    return IntOffset(x, y)
}

/** Records the anchor only while the menu is open, avoiding layout loops in idle screens. */
internal fun Modifier.trackMenuAnchor(state: MutableState<Rect?>, active: Boolean): Modifier =
    onGloballyPositioned { coordinates ->
        if (active) {
            val bounds = coordinates.boundsInWindow()
            if (state.value != bounds) state.value = bounds
        }
    }

private class MenuPositionProvider(private val anchor: Rect) : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize,
    ): IntOffset {
        val rect = IntRect(
            left = anchor.left.roundToInt(),
            top = anchor.top.roundToInt(),
            right = anchor.right.roundToInt(),
            bottom = anchor.bottom.roundToInt(),
        )
        return menuOffset(rect, windowSize, popupContentSize, marginPx = 8, gapPx = 6)
    }
}

/**
 * Keeps the last request composed while its exit animation runs. The content receives the open
 * progress (0 to 1) and reads it inside graphicsLayer, so menus scale in from their anchor and fade out.
 */
@Composable
internal fun <T : Any> MenuTransitionHost(request: T?, content: @Composable (T, MenuProgress) -> Unit) {
    val progress = remember { Animatable(0f) }
    var shown by remember { mutableStateOf<T?>(null) }
    LaunchedEffect(request) {
        if (request != null) {
            shown = request
            progress.snapTo(0f)
            progress.animateTo(1f, spatial())
        } else if (shown != null) {
            progress.animateTo(0f, effect())
            shown = null
        }
    }
    val current = shown ?: return
    content(current, progress)
}

private const val MENU_MIN_SCALE = MotionTokens.GlassMenuMinScale

/** Grows from the press point with the fade: [pivotX]/[pivotY] are fractions of the menu box and may sit just outside it. */
internal fun Modifier.pressOriginTransition(progress: MenuProgress, pivotX: Float, pivotY: Float): Modifier =
    graphicsLayer {
        val p = progress.value
        alpha = p.coerceIn(0f, 1f)
        val s = MENU_MIN_SCALE + (1f - MENU_MIN_SCALE) * p
        scaleX = s; scaleY = s
        transformOrigin = TransformOrigin(pivotX, pivotY)
    }

@Composable
internal fun MenuSurface(
    items: List<MenuItemSpec>,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    width: Dp = 208.dp,
    itemHeight: Dp = 44.dp,
    maxHeight: Dp = Dp.Unspecified,
    dividers: Boolean = false,
    flexibleRows: Boolean = false,
    backdrop: Backdrop? = null,
) {
    val heightCap = if (maxHeight == Dp.Unspecified) Modifier else Modifier.heightIn(max = maxHeight)
    // Miuix menus are flat: reuse the opaque branch instead of sampling the backdrop.
    val surface = if (backdrop == null || !AppStyle.current.usesGlassBackdrop) {
        val shape = if (AppStyle.current == UiStyle.COUI) RoundedRectangle(Corners.Sheet) else RoundedRectangle(Corners.Md)
        Modifier
            .shadow(14.dp, shape)
            .clip(shape)
            .background(if (AppStyle.current == UiStyle.COUI) C.GlassStrong else C.Card)
            .then(
                if (AppStyle.current == UiStyle.COUI) {
                    Modifier.border(1.dp, CouiChromeTokens.hairline(C.dark), shape)
                } else {
                    Modifier
                },
            )
    } else {
        Modifier
            .drawBackdrop(
                backdrop = backdrop,
                shape = { RoundedRectangle(Corners.Md) },
                effects = { glassEffects(GlassTokens.MenuBlur, lensAmount = 20.dp) },
                highlight = { GlassHighlight.Chrome },
                innerShadow = { glassInnerControl() },
                shadow = { sheetShadow(24.dp) },
                onDrawSurface = { drawRect(glassFill(C.GlassStrong)) },
            )
            .glassFallbackRim(RoundedRectangle(Corners.Md))
            .clip(RoundedRectangle(Corners.Md))
    }
    Column(
        modifier
            .width(width)
            .then(heightCap)
            .then(surface)
            .verticalScroll(rememberScrollState())
            .padding(vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(1.dp),
    ) {
        items.forEachIndexed { index, item ->
            if (dividers && index > 0) Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp).height(1.dp).background(C.Divider))
            MenuItemRow(item, itemHeight, flexibleRows) {
                if (item.dismissOnClick) onDismiss()
                if (item.enabled) item.onClick()
            }
        }
    }
}

@Composable
private fun MenuItemRow(item: MenuItemSpec, height: Dp, flexible: Boolean, onClick: () -> Unit) {
    val color = when {
        !item.enabled -> C.Muted
        item.danger -> C.Bad
        else -> C.OnSurface
    }
    Row(
        Modifier
            .fillMaxWidth()
            .then(if (item.testTag != null) Modifier.testTag(item.testTag) else Modifier)
            .then(if (flexible) Modifier.heightIn(min = height) else Modifier.height(height))
            .then(
                if (item.enabled) Modifier
                    .semantics {
                        role = Role.Button
                        contentDescription = item.label
                    }
                    .clickable(onClick = onClick)
                else Modifier.semantics { contentDescription = item.label }
            )
            .padding(horizontal = 16.dp, vertical = if (flexible) 12.dp else 0.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (item.icon != null) {
            LineIcon(item.icon, color, 20.dp)
            Spacer(Modifier.width(10.dp))
        }
        T(item.label, Type.BodySm, if (item.danger) FontWeight.SemiBold else FontWeight.Medium, color, maxLines = 1)
    }
}

/** Caps a popup to the space actually available; the menu then scrolls instead of clipping. */
internal fun boundedMenuPx(desired: Float, available: Float): Float =
    desired.coerceAtMost(available).coerceAtLeast(0f)

internal data class QuickMenuHeader(
    val title: String,
    val icon: Ic,
    val statusLabel: String,
    val statusActive: Boolean,
)

internal data class QuickMenuAction(
    val label: String,
    val subtitle: String? = null,
    val icon: Ic,
    val accent: Boolean = false,
    val danger: Boolean = false,
    val enabled: Boolean = true,
    val dividerBefore: Boolean = false,
    val dismissOnClick: Boolean = true,
    val testTag: String? = null,
    val onClick: () -> Unit,
)

private data class QuickMenuPayload(
    val anchor: Rect,
    val header: QuickMenuHeader,
    val actions: List<QuickMenuAction>,
)

/**
 * Multi-function anchored quick menu for editor list items (triggers, conditions, actions, blocks).
 * Renders a subtle scrim, contextual item header, and extensible action rows in both Miuix and
 * Liquid Glass styles, measuring its real size so it flips cleanly above/below the anchor.
 */
@Composable
internal fun ItemQuickMenu(
    anchor: Rect?,
    open: Boolean,
    header: QuickMenuHeader?,
    actions: List<QuickMenuAction>,
    onDismiss: () -> Unit,
    backdrop: Backdrop,
    width: Dp = 244.dp,
) {
    BackHandler(enabled = open, onBack = onDismiss)
    val livePayload = if (open && anchor != null && header != null && actions.isNotEmpty()) {
        QuickMenuPayload(anchor, header, actions)
    } else {
        null
    }
    var lastPayload by remember { mutableStateOf<QuickMenuPayload?>(null) }
    if (livePayload != null) lastPayload = livePayload
    when (AppStyle.current) {
        UiStyle.MIUIX -> {
        val shown = livePayload ?: lastPayload ?: return
        MiuixAnchoredMenu(
            show = open && livePayload != null,
            anchor = shown.anchor,
            onDismiss = onDismiss,
        ) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                LineIcon(shown.header.icon, C.OnSurface, 20.dp)
                Spacer(Modifier.width(8.dp))
                Column(Modifier.weight(1f)) {
                    T(shown.header.title, Type.BodySm, FontWeight.SemiBold, maxLines = 1)
                    T(
                        shown.header.statusLabel,
                        Type.Caption,
                        color = if (shown.header.statusActive) C.Primary else C.Muted,
                    )
                }
            }
            Box(Modifier.fillMaxWidth().height(1.dp).background(C.Divider))
            shown.actions.forEachIndexed { index, action ->
                if (action.dividerBefore) {
                    Box(Modifier.padding(horizontal = 12.dp).fillMaxWidth().height(1.dp).background(C.Divider))
                }
                val color = when {
                    !action.enabled -> C.Muted
                    action.danger -> C.Bad
                    else -> C.OnSurface
                }
                DropdownImpl(
                    item = DropdownItem(
                        text = action.label,
                        summary = action.subtitle,
                        enabled = action.enabled,
                        selected = false,
                        icon = { modifier -> LineIcon(action.icon, color, 20.dp, modifier = modifier) },
                    ),
                    optionSize = shown.actions.size,
                    isSelected = false,
                    index = index,
                    enabled = action.enabled,
                    onSelectedIndexChange = {
                        if (action.dismissOnClick) onDismiss()
                        if (action.enabled) action.onClick()
                    },
                )
            }
        }
        return
        }
        UiStyle.COUI -> {
            CouiMenuTransitionHost(livePayload?.anchor) { _, _ ->
                val shown = livePayload ?: lastPayload ?: return@CouiMenuTransitionHost
                QuickMenuCoui(shown, open, width, onDismiss)
            }
            return
        }
        UiStyle.GLASS -> Unit
    }
    // Key the transition on the anchor Rect (value-equal across recompositions) instead of
    // livePayload so unrelated ticks never replay the open animation, while lastPayload keeps
    // the card populated throughout the exit fade/scale.
    MenuTransitionHost(livePayload?.anchor) { _, progress ->
        val shown = livePayload ?: lastPayload ?: return@MenuTransitionHost
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val density = LocalDensity.current
            val window = with(density) { IntSize(maxWidth.roundToPx(), maxHeight.roundToPx()) }
            val topInset = WindowInsets.statusBars.getTop(density)
            val bottomInset = WindowInsets.navigationBars.getBottom(density)
            val marginX = with(density) { 16.dp.roundToPx() }
            val marginY = with(density) { 12.dp.roundToPx() }
            val gap = with(density) { 8.dp.roundToPx() }
            val cardWidth = maxWidth.coerceAtMost(width)
            val estWidthPx = with(density) { cardWidth.roundToPx() }
            val estHeightPx = with(density) { (52.dp + 54.dp * shown.actions.size + 14.dp).roundToPx() }
            var measured by remember { mutableStateOf(IntSize.Zero) }
            val popupSize = if (measured == IntSize.Zero) IntSize(estWidthPx, estHeightPx) else measured
            val rect = IntRect(
                shown.anchor.left.roundToInt(),
                shown.anchor.top.roundToInt(),
                shown.anchor.right.roundToInt(),
                shown.anchor.bottom.roundToInt(),
            )
            val minY = topInset + marginY
            val maxY = (window.height - bottomInset - popupSize.height - marginY).coerceAtLeast(minY)
            val maxX = (window.width - popupSize.width - marginX).coerceAtLeast(marginX)
            val x = rect.left.coerceIn(marginX, maxX)
            val below = rect.bottom + gap
            val above = rect.top - popupSize.height - gap
            val y = if (below <= maxY) below else above.coerceIn(minY, maxY)
            val pivotX = ((rect.left + rect.right) / 2f - x) / popupSize.width.coerceAtLeast(1).toFloat()
            val pivotY = ((rect.top + rect.bottom) / 2f - y) / popupSize.height.coerceAtLeast(1).toFloat()
            val maxMenuHeight = with(density) {
                (window.height - topInset - bottomInset - marginY * 2).coerceAtLeast(120).toDp()
            }

            Box(
                Modifier.fillMaxSize()
                    .testTag("item-quick-menu-dismiss")
                    .graphicsLayer { alpha = progress.value.coerceIn(0f, 1f) }
                    .background(C.ScrimSubtle)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClickLabel = "关闭快捷操作菜单",
                    ) {
                        if (open) onDismiss()
                    },
            )

            val shape = RoundedRectangle(Corners.Card)
            val surface = if (!AppStyle.current.usesGlassBackdrop) {
                Modifier
                    .shadow(16.dp, shape)
                    .clip(shape)
                    .background(if (AppStyle.current == UiStyle.COUI) C.GlassStrong else C.Card)
                    .border(
                        1.dp,
                        if (AppStyle.current == UiStyle.COUI) CouiChromeTokens.hairline(C.dark) else C.Divider,
                        shape,
                    )
            } else {
                Modifier
                    .drawBackdrop(
                        backdrop = backdrop,
                        shape = { shape },
                        effects = { glassEffects(GlassTokens.MenuBlur, lensAmount = 20.dp) },
                        highlight = { GlassHighlight.Chrome },
                        innerShadow = { glassInnerControl() },
                        shadow = { sheetShadow(24.dp) },
                        onDrawSurface = { drawRect(glassFill(C.GlassStrong)) },
                    )
                    .glassFallbackRim(shape)
                    .clip(shape)
            }

            Column(
                Modifier
                    .offset { IntOffset(x, y) }
                    .pressOriginTransition(progress, pivotX, pivotY)
                    .onSizeChanged { measured = it }
                    .width(cardWidth)
                    .heightIn(max = maxMenuHeight)
                    .testTag("item-quick-menu")
                    .then(surface)
                    .pointerInput(Unit) { detectTapGestures { } },
            ) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        Modifier.size(26.dp).clip(Capsule()).background(C.Tonal),
                        contentAlignment = Alignment.Center,
                    ) {
                        LineIcon(
                            shown.header.icon,
                            if (shown.header.statusActive) C.OnSurfaceVar else C.Muted,
                            16.dp,
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    T(
                        shown.header.title,
                        Type.BodySm,
                        FontWeight.SemiBold,
                        C.OnSurface,
                        maxLines = 1,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(8.dp))
                    Box(
                        Modifier
                            .clip(Capsule())
                            .background(if (shown.header.statusActive) C.GoodSoft else C.Tonal)
                            .padding(horizontal = 7.dp, vertical = 2.dp),
                    ) {
                        T(
                            shown.header.statusLabel,
                            Type.Caption,
                            FontWeight.SemiBold,
                            if (shown.header.statusActive) C.GoodText else C.Muted,
                            maxLines = 1,
                        )
                    }
                }
                Box(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp)
                        .height(1.dp)
                        .background(C.Divider),
                )
                Column(
                    Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 6.dp, vertical = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    shown.actions.forEachIndexed { index, action ->
                        if (index > 0 && action.dividerBefore) {
                            Box(
                                Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 10.dp, vertical = 4.dp)
                                    .height(1.dp)
                                    .background(C.Divider),
                            )
                        }
                        QuickMenuActionRow(action) {
                            if (open) {
                                if (action.dismissOnClick) onDismiss()
                                if (action.enabled) action.onClick()
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun QuickMenuCoui(
    shown: QuickMenuPayload,
    open: Boolean,
    width: Dp,
    onDismiss: () -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val density = LocalDensity.current
        val window = with(density) { IntSize(maxWidth.roundToPx(), maxHeight.roundToPx()) }
        val topInset = WindowInsets.statusBars.getTop(density)
        val bottomInset = WindowInsets.navigationBars.getBottom(density)
        val marginX = with(density) { 16.dp.roundToPx() }
        val marginY = with(density) { 12.dp.roundToPx() }
        val gap = with(density) { 8.dp.roundToPx() }
        val cardWidth = maxWidth.coerceAtMost(width)
        val estWidthPx = with(density) { cardWidth.roundToPx() }
        val estHeightPx = with(density) { (52.dp + 46.dp * shown.actions.size + 16.dp).roundToPx() }
        var measured by remember { mutableStateOf(IntSize.Zero) }
        val popupSize = if (measured == IntSize.Zero) IntSize(estWidthPx, estHeightPx) else measured
        val rect = IntRect(
            shown.anchor.left.roundToInt(),
            shown.anchor.top.roundToInt(),
            shown.anchor.right.roundToInt(),
            shown.anchor.bottom.roundToInt(),
        )
        val minY = topInset + marginY
        val maxY = (window.height - bottomInset - popupSize.height - marginY).coerceAtLeast(minY)
        val maxX = (window.width - popupSize.width - marginX).coerceAtLeast(marginX)
        val x = rect.left.coerceIn(marginX, maxX)
        val below = rect.bottom + gap
        val above = rect.top - popupSize.height - gap
        val y = if (below <= maxY) below else above.coerceIn(minY, maxY)
        val maxMenuHeight = with(density) {
            (window.height - topInset - bottomInset - marginY * 2).coerceAtLeast(120).toDp()
        }

        Box(
            Modifier
                .fillMaxSize()
                .testTag("item-quick-menu-dismiss")
                .background(C.ScrimSubtle)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClickLabel = "关闭快捷操作菜单",
                ) {
                    if (open) onDismiss()
                },
        )

        val shape = RoundedRectangle(Corners.Sheet)
        Column(
            Modifier
                .offset { IntOffset(x, y) }
                .onSizeChanged { measured = it }
                .width(cardWidth)
                .heightIn(max = maxMenuHeight)
                .testTag("item-quick-menu")
                .shadow(
                    elevation = if (C.dark) 18.dp else 14.dp,
                    shape = shape,
                    clip = false,
                    ambientColor = CouiChromeTokens.menuShadow(C.dark),
                    spotColor = CouiChromeTokens.menuShadow(C.dark),
                )
                .clip(shape)
                .background(C.GlassStrong)
                .border(1.dp, CouiChromeTokens.hairline(C.dark), shape)
                .pointerInput(Unit) { detectTapGestures { } },
        ) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 44.dp)
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                LineIcon(shown.header.icon, C.OnSurfaceVar, 20.dp)
                Spacer(Modifier.width(12.dp))
                T(
                    shown.header.title,
                    Type.BodySm,
                    FontWeight.Medium,
                    C.OnSurface,
                    maxLines = 1,
                    modifier = Modifier.weight(1f),
                )
                Spacer(Modifier.width(8.dp))
                T(
                    shown.header.statusLabel,
                    Type.Caption,
                    color = if (shown.header.statusActive) C.Primary else C.Muted,
                    maxLines = 1,
                )
            }
            Box(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 5.dp)
                    .height(1.dp)
                    .background(C.Divider),
            )
            Column(
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 8.dp, vertical = 8.dp),
            ) {
                shown.actions.forEachIndexed { index, action ->
                    if (index > 0 && action.dividerBefore) {
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 8.dp, vertical = 5.dp)
                                .height(1.dp)
                                .background(C.Divider),
                        )
                    }
                    val labelColor = when {
                        !action.enabled -> C.Muted
                        action.danger -> C.Bad
                        action.accent -> C.Primary
                        else -> C.OnSurface
                    }
                    val iconColor = when {
                        !action.enabled -> C.Muted
                        action.danger -> C.Bad
                        action.accent -> C.Primary
                        else -> C.OnSurfaceVar
                    }
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .then(if (action.testTag != null) Modifier.testTag(action.testTag) else Modifier)
                            .heightIn(min = if (action.subtitle != null) 52.dp else 44.dp)
                            .then(
                                if (action.enabled) {
                                    Modifier.couiPressable(
                                        scaleTo = 1f,
                                        pressTint = CouiChromeTokens.menuPress(C.dark),
                                        pressShape = RoundedRectangle(CouiChromeTokens.MenuItemPressRadius),
                                        onClick = {
                                            if (open) {
                                                if (action.dismissOnClick) onDismiss()
                                                action.onClick()
                                            }
                                        },
                                    )
                                } else {
                                    Modifier
                                },
                            )
                            .semantics { contentDescription = action.label }
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        LineIcon(action.icon, iconColor, 20.dp)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                            T(action.label, Type.BodySm, FontWeight.Medium, labelColor, maxLines = 1)
                            if (!action.subtitle.isNullOrBlank()) {
                                T(action.subtitle, Type.Caption, color = C.Muted, maxLines = 1)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun QuickMenuActionRow(action: QuickMenuAction, onClick: () -> Unit) {
    val iconBg = when {
        !action.enabled -> C.Tonal
        action.danger -> C.BadSoft
        action.accent -> C.GoodSoft
        else -> C.Tonal
    }
    val iconTint = when {
        !action.enabled -> C.Muted
        action.danger -> C.Bad
        action.accent -> C.GoodText
        else -> C.OnSurfaceVar
    }
    val titleColor = when {
        !action.enabled -> C.Muted
        action.danger -> C.Bad
        else -> C.OnSurface
    }
    Row(
        Modifier
            .fillMaxWidth()
            .then(if (action.testTag != null) Modifier.testTag(action.testTag) else Modifier)
            .clip(RoundedRectangle(Corners.Md))
            .then(
                if (action.enabled) {
                    Modifier
                        .semantics {
                            role = Role.Button
                            contentDescription = action.label
                        }
                        .clickable(onClick = onClick)
                } else {
                    Modifier.semantics { contentDescription = action.label }
                },
            )
            .padding(horizontal = 8.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(32.dp).clip(Capsule()).background(iconBg),
            contentAlignment = Alignment.Center,
        ) {
            LineIcon(action.icon, iconTint, 16.dp)
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            T(action.label, Type.BodySm, FontWeight.SemiBold, titleColor, maxLines = 1)
            if (!action.subtitle.isNullOrBlank()) {
                T(action.subtitle, Type.Caption, color = C.Muted, maxLines = 1)
            }
        }
    }
}

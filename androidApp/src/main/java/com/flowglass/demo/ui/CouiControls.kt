package com.flowglass.demo.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.KeyboardActionHandler
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.Shape
import com.kyant.shapes.Capsule
import com.kyant.shapes.RoundedRectangle
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.text.input.TextFieldDecorator
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import top.yukonga.miuix.kmp.basic.Card

// ---------------------------------------------------------------- switch

/** ColorOS 17 switch: 44x24dp track, 18dp white thumb, 1.3x stretch at the toggle peak. */
@Composable
internal fun CouiSwitch(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    loading: Boolean = false,
    label: String? = null,
) {
    val view = LocalView.current
    val motion = rememberMotionEnabled()
    val progress = remember { Animatable(if (checked) 1f else 0f) }
    var dragging by remember { mutableStateOf(false) }
    var dragValue by remember { mutableStateOf<Float?>(null) }
    LaunchedEffect(checked, dragging) {
        if (!dragging) {
            progress.animateTo(
                if (checked) 1f else 0f,
                if (motion) CouiMotionTokens.switchSpring() else tween(0),
            )
        }
    }
    fun toggle() {
        if (!enabled || loading) return
        performCouiSwitchHaptic(view)
        onCheckedChange?.invoke(!checked)
    }
    val visual = dragValue ?: progress.value
    val stretch = if (motion) {
        val p = visual
        val mid = CouiMotionTokens.SwitchStretchMid
        val bump = if (p <= mid) p / mid else (1f - p) / (1f - mid)
        1f + (CouiMotionTokens.SwitchStretchPeak - 1f) * bump.coerceIn(0f, 1f)
    } else {
        1f
    }
    val spin = rememberInfiniteTransition(label = "couiSwitchLoading")
    val angle by spin.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(800, easing = LinearEasing)),
        label = "couiSwitchAngle",
    )
    Box(
        modifier
            .heightIn(min = 48.dp)
            .semantics(mergeDescendants = true) {
                role = Role.Switch
                toggleableState = if (checked) ToggleableState.On else ToggleableState.Off
                if (label != null) contentDescription = label
                if (!loading) {
                    onClick {
                        toggle()
                        true
                    }
                }
            }
            .then(if (onCheckedChange != null && enabled && !loading) {
                Modifier.pointerInput(enabled, checked, loading) {
                    val widthPx = 44.dp.toPx()
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        dragging = true
                        var startX = down.position.x
                        var lastX = startX
                        var moved = false
                        down.consume()
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (!change.pressed) break
                            lastX = change.position.x
                            val dx = lastX - startX
                            if (abs(dx) > 3.dp.toPx()) moved = true
                            if (moved) {
                                dragValue = ((dragValue ?: progress.value) + (change.position.x - change.previousPosition.x) / widthPx).coerceIn(0f, 1f)
                                change.consume()
                            }
                        }
                        if (!moved) {
                            dragValue = null
                            dragging = false
                            toggle()
                        } else {
                            val next = (dragValue ?: progress.value) >= 0.5f
                            dragValue = null
                            dragging = false
                            if (next != checked) {
                                performCouiSwitchHaptic(view)
                                onCheckedChange?.invoke(next)
                            }
                        }
                    }
                }
            } else Modifier),
        contentAlignment = Alignment.CenterStart,
    ) {
        Box(
            Modifier
                .graphicsLayer {
                    scaleX = stretch
                    scaleY = 1f
                }
                .size(44.dp, 24.dp)
                .clip(Capsule())
                .background(if (checked) C.Primary else C.ToggleTrack),
        )
        if (loading) {
            Canvas(Modifier.padding(start = 3.dp, top = 3.dp).size(18.dp).graphicsLayer { rotationZ = angle }) {
                drawArc(
                    color = C.Primary,
                    startAngle = 0f,
                    sweepAngle = 312f,
                    useCenter = false,
                    style = Stroke(width = 2.dp.toPx()),
                )
            }
        } else {
            Box(
                Modifier
                    .padding(start = 3.dp, top = 3.dp)
                    .graphicsLayer { translationX = 20.dp.toPx() * visual.coerceIn(0f, 1f) }
                    .size(18.dp)
                    .clip(Capsule())
                    .background(C.ToggleThumb),
            )
        }
    }
}

// ---------------------------------------------------------------- slider

/** ColorOS 17 thick capsule slider: 18dp track, 13.6dp thumb wrapped by the active fill. */
@Composable
internal fun CouiSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    valueRange: ClosedFloatingPointRange<Float>,
    modifier: Modifier = Modifier,
    tag: String? = null,
    enabled: Boolean = true,
    hapticDetents: Int = 0,
) {
    val span = (valueRange.endInclusive - valueRange.start).takeIf { it > 0f } ?: 1f
    fun progressOf(v: Float): Float = ((v - valueRange.start) / span).coerceIn(0f, 1f)
    val view = LocalView.current
    var dragging by remember { mutableStateOf(false) }
    var local by remember { mutableStateOf(value) }
    LaunchedEffect(value, dragging) {
        if (!dragging) local = value
    }
    val shown = if (dragging) local else value
    val press by animateFloatAsState(if (dragging) 1f else 0f, spatial(), label = "couiSliderPress")
    BoxWithConstraints(
        modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .then(if (tag != null) Modifier.testTag(tag) else Modifier)
            .semantics {
                progressBarRangeInfo = ProgressBarRangeInfo(shown, valueRange, 0)
                setProgress { target ->
                    val next = target.coerceIn(valueRange)
                    local = next
                    onValueChange(next)
                    true
                }
            },
    ) {
        val widthPx = constraints.maxWidth.toFloat()
        Box(
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .pointerInput(enabled, valueRange, widthPx) {
                    if (!enabled) return@pointerInput
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        dragging = true
                        var lastStep = if (hapticDetents > 0) (progressOf(valueAt(down.position.x, widthPx, valueRange, span)) * hapticDetents).roundToInt() else 0
                        fun apply(x: Float) {
                            val next = valueAt(x, widthPx, valueRange, span)
                            local = next
                            onValueChange(next)
                            if (hapticDetents > 0) {
                                val step = (progressOf(next) * hapticDetents).roundToInt()
                                if (step != lastStep) {
                                    lastStep = step
                                    performCouiSliderStepHaptic(view)
                                }
                            }
                        }
                        apply(down.position.x)
                        down.consume()
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (!change.pressed) break
                            apply(change.position.x)
                            change.consume()
                        }
                        dragging = false
                    }
                },
            contentAlignment = Alignment.CenterStart,
        ) {
            val frac = progressOf(shown).coerceIn(0f, 1f)
            Canvas(
                Modifier
                    .fillMaxWidth()
                    .height(18.dp),
            ) {
                val r = size.height / 2f
                val thumbR = r - 2.2.dp.toPx()
                val centerX = r + frac * (size.width - 2f * r)
                drawRoundRect(
                    color = CouiChromeTokens.sliderTrack(C.dark),
                    size = size,
                    cornerRadius = CornerRadius(r, r),
                )
                drawRoundRect(
                    color = C.Primary,
                    size = Size((centerX + r).coerceAtMost(size.width), size.height),
                    cornerRadius = CornerRadius(r, r),
                )
                drawCircle(
                    color = CouiChromeTokens.thumbShadow(C.dark),
                    radius = thumbR + 1.5.dp.toPx(),
                    center = Offset(centerX, size.height / 2f + 0.7.dp.toPx()),
                )
                drawCircle(
                    color = C.ToggleThumb,
                    radius = thumbR,
                    center = Offset(centerX, size.height / 2f),
                )
            }
        }
    }
}

private fun valueAt(
    x: Float,
    widthPx: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    span: Float,
): Float {
    if (widthPx <= 0f) return valueRange.start
    val r = 9f
    val trip = (widthPx - 2f * r).coerceAtLeast(1f)
    val frac = ((x - r) / trip).coerceIn(0f, 1f)
    return valueRange.start + span * frac
}

// ---------------------------------------------------------------- card

/** Continuous-squircle COUI card; opaque surface with the ColorOS press spring. */
@Composable
internal fun CouiCard(
    modifier: Modifier = Modifier,
    radius: Dp = Corners.Card,
    color: Color = C.Card,
    onClick: (() -> Unit)? = null,
    onLongPress: ((rootPosition: Offset) -> Unit)? = null,
    contentPadding: Dp = Compact.CardPadding,
    background: (@Composable BoxScope.() -> Unit)? = null,
    foreground: Modifier? = null,
    content: @Composable () -> Unit,
) {
    val motion = rememberMotionEnabled()
    val view = LocalView.current
    var pressed by remember { mutableStateOf(false) }
    val p by animateFloatAsState(if (pressed) 1f else 0f, CouiMotionTokens.pressSpring(), label = "couiCardPress")
    val shape = RoundedRectangle(radius)
    val click by rememberUpdatedState(onClick)
    val longPress by rememberUpdatedState(onLongPress)
    var coords by remember { mutableStateOf<LayoutCoordinates?>(null) }
    val action = click
    Box(
        modifier
            .then(
                if (action != null) {
                    Modifier
                        .semantics {
                            role = Role.Button
                            onClick { action(); true }
                            longPress?.let { press ->
                                onLongClick(label = "长按菜单") { press(Offset.Zero); true }
                            }
                        }
                        .focusable()
                        .onKeyEvent { event ->
                            if (event.type == KeyEventType.KeyUp &&
                                (event.key == Key.Enter || event.key == Key.Spacebar)
                            ) {
                                action(); true
                            } else false
                        }
                } else Modifier
            )
            .onGloballyPositioned { coords = it }
            .graphicsLayer {
                val s = if (motion) 1f - (1f - CouiMotionTokens.PressScale) * p else 1f
                scaleX = s
                scaleY = s
            }
            .clip(shape)
            .background(color)
            .border(1.dp, C.Divider, shape)
            .pointerInput(action != null || longPress != null) {
                detectTapGestures(
                    onPress = {
                        pressed = true
                        tryAwaitRelease()
                        pressed = false
                    },
                    onTap = {
                        click?.invoke()
                    },
                    onLongPress = { local ->
                        val c = coords
                        val lp = longPress
                        if (c != null && lp != null && c.isAttached) lp(c.positionInRoot() + local)
                    },
                )
            },
    ) {
        background?.invoke(this)
        Box(Modifier.padding(contentPadding)) { content() }
        if (foreground != null) Box(Modifier.matchParentSize().then(foreground))
    }
}

// ---------------------------------------------------------------- segmented

@Composable
internal fun CouiSegmented(
    options: List<String>,
    selected: Int,
    modifier: Modifier = Modifier,
    onSelect: (Int) -> Unit,
) {
    if (options.isEmpty()) return
    val index = selected.coerceIn(0, options.lastIndex)
    val anim by animateFloatAsState(
        index.toFloat(),
        CouiMotionTokens.springOf(response = 0.45f, bounce = 0.2f),
        label = "couiSegment",
    )
    BoxWithConstraints(
        modifier
            .fillMaxWidth()
            .height(48.dp)
            .clip(Capsule())
            .background(C.Tonal)
            .padding(3.dp),
    ) {
        val density = LocalDensity.current
        val itemWidth = maxWidth / options.size
        val itemWidthPx = with(density) { itemWidth.toPx() }
        Box(
            Modifier
                .offset { IntOffset((anim * itemWidthPx).roundToInt(), 0) }
                .width(itemWidth)
                .fillMaxHeight()
                .shadow(2.dp, Capsule(), clip = false)
                .clip(Capsule())
                .background(C.Card),
        )
        Row(Modifier.fillMaxWidth().fillMaxHeight()) {
            options.forEachIndexed { i, label ->
                Box(
                    Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .couiPressable(scaleTo = 1f, onClick = { onSelect(i) })
                        .semantics(mergeDescendants = true) {
                            contentDescription = label
                            this.selected = i == index
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    T(
                        label,
                        Type.Caption,
                        if (i == index) FontWeight.SemiBold else FontWeight.Medium,
                        if (i == index) C.Primary else C.OnSurfaceVar,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

// ---------------------------------------------------------------- text fields

@Composable
internal fun CouiTextField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    singleLine: Boolean = false,
    minLines: Int = 1,
    maxLines: Int = Int.MAX_VALUE,
    placeholder: String? = null,
    textStyle: TextStyle = TextStyle(color = C.OnSurface, fontSize = Type.Field),
    containerColor: Color = C.Field,
    focusBorderColor: Color = C.Primary,
    insideMargin: DpSize = DpSize(16.dp, 16.dp),
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    onDone: (() -> Unit)? = null,
    inputTransformation: InputTransformation? = null,
    leadingIcon: @Composable (() -> Unit)? = null,
    trailingIcon: @Composable (() -> Unit)? = null,
    initialSelection: TextRange = TextRange.Zero,
    stateKey: Any? = Unit,
) {
    // The shared dispatcher mirrors String state for flat themes; the transformation is applied
    // here because the String BasicTextField overload does not accept an InputTransformation.
    val state = key(stateKey) { rememberTextFieldState(value, initialSelection) }
    val currentValue by rememberUpdatedState(value)
    val currentOnValueChange by rememberUpdatedState(onValueChange)
    LaunchedEffect(value) {
        if (state.text.toString() != value) state.setTextAndPlaceCursorAtEnd(value)
    }
    LaunchedEffect(state) {
        snapshotFlow { state.text.toString() }.collect { text ->
            if (text != currentValue) currentOnValueChange(text)
        }
    }
    CouiTextField(
        state = state,
        modifier = modifier,
        enabled = enabled,
        singleLine = singleLine,
        minLines = minLines,
        maxLines = maxLines,
        placeholder = placeholder,
        textStyle = textStyle,
        containerColor = containerColor,
        focusBorderColor = focusBorderColor,
        insideMargin = insideMargin,
        keyboardOptions = keyboardOptions,
        onDone = onDone,
        inputTransformation = inputTransformation,
        leadingIcon = leadingIcon,
        trailingIcon = trailingIcon,
    )
}

@Composable
internal fun CouiTextField(
    state: TextFieldState,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    singleLine: Boolean = false,
    minLines: Int = 1,
    maxLines: Int = Int.MAX_VALUE,
    placeholder: String? = null,
    textStyle: TextStyle = TextStyle(color = C.OnSurface, fontSize = Type.Field),
    containerColor: Color = C.Field,
    focusBorderColor: Color = C.Primary,
    insideMargin: DpSize = DpSize(16.dp, 16.dp),
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    onDone: (() -> Unit)? = null,
    inputTransformation: InputTransformation? = null,
    leadingIcon: @Composable (() -> Unit)? = null,
    trailingIcon: @Composable (() -> Unit)? = null,
) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedRectangle(Corners.Md)
    val decorator = object : TextFieldDecorator {
        @Composable
        override fun Decoration(innerTextField: @Composable () -> Unit) {
            val bare = containerColor.alpha == 0f
            val chrome = if (bare) {
                Modifier
            } else {
                Modifier
                    .clip(shape)
                    .background(containerColor)
                    .border(1.dp, if (focused) focusBorderColor else C.Divider, shape)
            }
            Row(
                Modifier
                    .fillMaxWidth()
                    .then(chrome)
                    .padding(
                        start = if (bare) 0.dp else insideMargin.width,
                        top = if (bare) 0.dp else insideMargin.height,
                        end = if (bare) 0.dp else insideMargin.width,
                        bottom = if (bare) 0.dp else insideMargin.height,
                    ),
                verticalAlignment = if (singleLine) Alignment.CenterVertically else Alignment.Top,
            ) {
                if (leadingIcon != null) {
                    leadingIcon()
                    Spacer(Modifier.width(8.dp))
                }
                Box(Modifier.weight(1f)) {
                    if (state.text.isEmpty() && placeholder != null) {
                        T(placeholder, textStyle.fontSize, color = C.Muted, maxLines = 1)
                    }
                    innerTextField()
                }
                if (trailingIcon != null) {
                    Spacer(Modifier.width(8.dp))
                    trailingIcon()
                }
            }
        }
    }
    BasicTextField(
        state = state,
        modifier = modifier.onFocusChanged { focused = it.isFocused },
        enabled = enabled,
        inputTransformation = inputTransformation,
        textStyle = textStyle.copy(color = if (enabled) textStyle.color else C.Muted),
        keyboardOptions = keyboardOptions,
        onKeyboardAction = onDone?.let { done ->
            object : KeyboardActionHandler {
                override fun onKeyboardAction(performDefaultAction: () -> Unit) {
                    done()
                    performDefaultAction()
                }
            }
        },
        lineLimits = if (singleLine) {
            TextFieldLineLimits.SingleLine
        } else {
            TextFieldLineLimits.MultiLine(minHeightInLines = minLines, maxHeightInLines = maxLines)
        },
        cursorBrush = SolidColor(focusBorderColor),
        decorator = decorator,
    )
}

// ---------------------------------------------------------------- buttons

@Composable
internal fun CouiPillButton(
    text: String,
    label: String,
    modifier: Modifier = Modifier,
    icon: Ic? = null,
    primary: Boolean = false,
    danger: Boolean = false,
    enabled: Boolean = true,
    action: () -> Unit,
) {
    val background = when {
        !enabled -> C.Tonal
        danger -> C.Bad
        primary -> C.Primary
        else -> C.Tonal
    }
    val foreground = when {
        !enabled -> C.Muted
        danger -> C.OnBad
        primary -> C.OnPrimary
        else -> C.OnSurface
    }
    Row(
        modifier
            .heightIn(min = 46.dp)
            .clip(Capsule())
            .background(background)
            .then(
                if (enabled) {
                    Modifier.couiPressable(haptic = true, onClick = action)
                } else {
                    Modifier.semantics { contentDescription = label }
                },
            )
            .semantics(mergeDescendants = true) { contentDescription = label }
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
    ) {
        if (icon != null) LineIcon(icon, foreground, ActionGlyph)
        T(text, Type.Pill, FontWeight.Medium, foreground, maxLines = 1)
    }
}

@Composable
internal fun CouiIconButton(
    ic: Ic,
    label: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    size: Dp = ActionTouch,
    glyph: Dp = ActionGlyph,
    filled: Boolean = false,
    background: Color = C.Tonal,
    tint: Color = C.OnSurfaceVar,
    onClick: () -> Unit,
) {
    Box(
        modifier
            .size(size)
            .clip(Capsule())
            .background(background)
            .then(
                if (enabled) {
                    Modifier.couiPressable(haptic = true, onClick = onClick)
                } else {
                    Modifier.semantics { contentDescription = label }
                },
            )
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        LineIcon(ic, if (enabled) tint else C.Muted, glyph, filled = filled)
    }
}

// ---------------------------------------------------------------- list row

/** Flat COUI settings/editor row: no ripple, no leading icon, 16dp inset hairline divider. */
@Composable
internal fun CouiListRow(
    row: Row1,
    divider: Boolean,
    trailing: (@Composable () -> Unit)? = null,
) {
    Column {
        val wholeRowClickable = row.onClick != null
        val contentClickable = false
        val rowModifier = Modifier
            .fillMaxWidth()
            .heightIn(min = Compact.RowMinHeight)
            .couiPressable(
                enabled = wholeRowClickable,
                scaleTo = 1f,
                pressTint = C.Tonal,
                onClick = { row.onClick?.invoke() },
            )
            .padding(horizontal = Compact.PageInset, vertical = Compact.RowVertical)
        Row(rowModifier, verticalAlignment = Alignment.CenterVertically) {
            Row(
                Modifier
                    .weight(1f)
                    .then(
                        if (contentClickable) {
                            Modifier.couiPressable(scaleTo = 1f, pressTint = C.Tonal, onClick = {
                                row.onClick?.invoke()
                            })
                        } else {
                            Modifier
                        },
                    ),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    T(row.label, Type.CardTitle, FontWeight.Medium)
                    if (row.sub != null) {
                        Spacer(Modifier.height(2.dp))
                        T(row.sub, Type.Label, color = C.Muted, lineHeight = LineHeight.Label)
                    }
                }
            }
            Spacer(Modifier.width(8.dp))
            if (trailing != null) {
                trailing()
            } else {
                if (row.value != null) {
                    T(
                        row.value,
                        Type.BodySm,
                        color = row.valueColor,
                        maxLines = 1,
                        modifier = Modifier.widthIn(max = 136.dp),
                    )
                    Spacer(Modifier.width(4.dp))
                }
                if (row.onClick != null || row.upDown) {
                    LineIcon(if (row.upDown) Ic.UpDown else Ic.ChevronRight, C.Muted, 20.dp)
                }
            }
        }
        if (divider) {
            Box(
                Modifier
                    .padding(start = Compact.DividerStart, end = Compact.PageInset)
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(C.Divider),
            )
        }
    }
}

// ---------------------------------------------------------------- menus

@Composable
internal fun CouiMenuSurface(
    items: List<MenuItemSpec>,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    width: Dp = 208.dp,
    itemHeight: Dp = 44.dp,
    maxHeight: Dp = Dp.Unspecified,
    dividers: Boolean = false,
) {
    val shape = RoundedRectangle(Corners.Sheet)
    val heightCap = if (maxHeight == Dp.Unspecified) Modifier else Modifier.heightIn(max = maxHeight)
    Column(
        modifier
            .width(width)
            .then(heightCap)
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
            .verticalScroll(rememberScrollState())
            .padding(vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(1.dp),
    ) {
        items.forEachIndexed { index, item ->
            if (dividers && index > 0) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 5.dp)
                        .height(1.dp)
                        .background(C.Divider),
                )
            }
            CouiMenuItemRow(item, itemHeight) {
                if (item.dismissOnClick) onDismiss()
                if (item.enabled) item.onClick()
            }
        }
    }
}

@Composable
private fun CouiMenuItemRow(item: MenuItemSpec, height: Dp, onClick: () -> Unit) {
    val color = when {
        !item.enabled -> C.Muted
        item.danger -> C.Bad
        else -> C.OnSurface
    }
    Row(
        Modifier
            .fillMaxWidth()
            .then(if (item.testTag != null) Modifier.testTag(item.testTag) else Modifier)
            .padding(horizontal = 8.dp, vertical = 1.dp)
            .heightIn(min = height - 2.dp)
            .then(
                if (item.enabled) {
                    Modifier.couiPressable(
                        scaleTo = 1f,
                        pressTint = CouiChromeTokens.menuPress(C.dark),
                        pressShape = RoundedRectangle(CouiChromeTokens.MenuItemPressRadius),
                        onClick = onClick,
                    )
                } else {
                    Modifier
                },
            )
            .semantics { contentDescription = item.label }
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (item.icon != null) {
            LineIcon(item.icon, color, 20.dp)
            Spacer(Modifier.width(12.dp))
        }
        T(item.label, Type.BodySm, if (item.danger) FontWeight.SemiBold else FontWeight.Medium, color, maxLines = 1)
    }
}

/**
 * Three-channel COUI menu transition: scale, opacity and anchor path each use their own ColorOS
 * response/bounce spring. The last request stays composed until the close springs converge.
 */
@Composable
internal fun <T : Any> CouiMenuTransitionHost(
    request: T?,
    onDismissed: () -> Unit = {},
    content: @Composable (T, Float) -> Unit,
) {
    var shown by remember { mutableStateOf<T?>(null) }
    val scale = remember { Animatable(CouiMotionTokens.DialogEnterScale) }
    val alpha = remember { Animatable(0f) }
    val path = remember { Animatable(0f) }
    val dismissed by rememberUpdatedState(onDismissed)
    LaunchedEffect(request) {
        if (request != null) {
            shown = request
            kotlinx.coroutines.coroutineScope {
                launch { scale.animateTo(1f, CouiMotionTokens.menuOpenScale()) }
                launch { alpha.animateTo(1f, CouiMotionTokens.menuOpenOpacity()) }
                launch { path.animateTo(1f, CouiMotionTokens.menuOpenPath()) }
            }
        } else if (shown != null) {
            kotlinx.coroutines.coroutineScope {
                launch { scale.animateTo(CouiMotionTokens.DialogEnterScale, CouiMotionTokens.menuCloseScale()) }
                launch { alpha.animateTo(0f, CouiMotionTokens.menuCloseOpacity()) }
                launch { path.animateTo(0f, CouiMotionTokens.menuClosePath()) }
            }
            shown = null
            dismissed()
        }
    }
    val current = shown ?: return
    Box(
        Modifier.graphicsLayer {
            scaleX = scale.value
            scaleY = scale.value
            this.alpha = alpha.value.coerceIn(0f, 1f)
            translationY = (1f - path.value) * 8.dp.toPx()
        },
    ) {
        content(current, alpha.value)
    }
}

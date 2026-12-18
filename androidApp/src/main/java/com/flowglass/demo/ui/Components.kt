package com.flowglass.demo.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.Crossfade
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.unit.round
import androidx.compose.animation.core.AnimationVector2D
import androidx.compose.animation.core.VectorConverter
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import kotlinx.coroutines.launch
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import com.kyant.shapes.Capsule
import com.kyant.shapes.RoundedRectangle
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

// ---------------------------------------------------------------- cards

/**
 * A 1px rim instead of a heavy drop shadow. Opaque cards sit on a low-contrast page background;
 * a top highlight plus a soft bottom edge gives them the same "lit glass" thickness as the
 * floating chrome without turning the UI into a Material elevation stack.
 */
fun Modifier.cardRim(shape: Shape, strength: Float = 1f): Modifier = border(
    width = 1.dp,
    brush = Brush.verticalGradient(
        0f to C.Highlight.copy(alpha = (if (C.dark) 0.10f else 0.62f) * strength),
        0.45f to Color.Transparent,
        1f to Color.Black.copy(alpha = (if (C.dark) 0.24f else 0.06f) * strength),
    ),
    shape = shape,
)

/**
 * A 1px dark line just inside the top edge. Used on inset fields so they read as recessed
 * instead of painted on the card; the caller is expected to clip to the field shape first.
 */
fun Modifier.insetWell(): Modifier = drawWithContent {
    drawContent()
    val inset = 1.dp.toPx()
    drawLine(
        color = Color.Black.copy(alpha = if (C.dark) 0.38f else 0.16f),
        start = Offset(inset * 2, inset),
        end = Offset(size.width - inset * 2, inset),
        strokeWidth = 1.dp.toPx(),
    )
}

/** Large rounded card; scales to 0.97 and rounds its corners a bit more while pressed. */
@Composable
fun PressCard(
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
    when (AppStyle.current) {
        UiStyle.MIUIX -> {
        // Miuix owns the press feedback. The menu still needs a root position to grow from, so
        // track the card's bounds instead of falling back to the self-drawn glass card.
        var coords by remember { mutableStateOf<LayoutCoordinates?>(null) }
        Card(
            modifier = modifier.onGloballyPositioned { coords = it },
            cornerRadius = radius,
            insideMargin = PaddingValues(contentPadding),
            onClick = onClick,
            onLongPress = onLongPress?.let { press ->
                { press(coords?.positionInRoot() ?: Offset.Zero) }
            },
        ) {
            Box {
                Column { content() }
                // Glass uses the foreground for the busy shimmer; keep that hint in Miuix too.
                if (foreground != null) Box(Modifier.matchParentSize().then(foreground))
            }
        }
        return
        }
        UiStyle.COUI -> {
            CouiCard(
                modifier = modifier,
                radius = radius,
                color = color,
                onClick = onClick,
                onLongPress = onLongPress,
                contentPadding = contentPadding,
                // ColorOS cards stay matte: the decorative glass blob stays glass-only.
                background = null,
                foreground = foreground,
                content = content,
            )
            return
        }
        UiStyle.GLASS -> Unit
    }
    var pressed by remember { mutableStateOf(false) }
    val p by animateFloatAsState(if (pressed) 1f else 0f, spatial(), label = "press")
    val shape = RoundedRectangle(radius + Corners.PressDelta * p)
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
                val s = 1f - 0.03f * p
                scaleX = s; scaleY = s
            }
            .clip(shape)
            .background(color)
            .pointerInput(Unit) {
                detectTapGestures(
                    onPress = {
                        pressed = true
                        tryAwaitRelease()
                        pressed = false
                    },
                    onTap = { click?.invoke() },
                    onLongPress = { local ->
                        val c = coords
                        val lp = longPress
                        if (c != null && lp != null && c.isAttached) lp(c.positionInRoot() + local)
                    }
                )
            }
    ) {
        background?.invoke(this)
        Box(Modifier.padding(contentPadding)) { content() }
        // Drawn after the content so an opaque card background cannot cover the rim.
        Box(Modifier.matchParentSize().cardRim(shape))
        if (foreground != null) Box(Modifier.matchParentSize().then(foreground))
    }
}

/** Animates an item from its previous position to its new one when the list reorders. */
fun Modifier.animatePlacement(): Modifier = composed {
    val scope = rememberCoroutineScope()
    var target by remember { mutableStateOf(IntOffset.Zero) }
    var anim by remember { mutableStateOf<Animatable<IntOffset, AnimationVector2D>?>(null) }
    this
        .onPlaced { target = it.positionInParent().round() }
        .offset {
            val a = anim ?: Animatable(target, IntOffset.VectorConverter).also { anim = it }
            if (a.targetValue != target) {
                scope.launch { a.animateTo(target, pressSpring()) }
            }
            a.value - target
        }
}

/** Shared press-scale behaviour for small controls. */
fun Modifier.pressable(scaleTo: Float = 0.92f, onClick: () -> Unit): Modifier = composed {
    if (AppStyle.current == UiStyle.COUI) {
        couiPressable(scaleTo = CouiMotionTokens.PressScale, haptic = true, onClick = onClick)
    } else {
        var pressed by remember { mutableStateOf(false) }
        val p by animateFloatAsState(if (pressed) 1f else 0f, spatial(), label = "pressable")
        val click by rememberUpdatedState(onClick)
        val action = click
        this
            .semantics {
                role = Role.Button
                onClick { action(); true }
            }
            .focusable()
            .onKeyEvent { event ->
                if (event.type == KeyEventType.KeyUp && (event.key == Key.Enter || event.key == Key.Spacebar)) {
                    action(); true
                } else false
            }
            .graphicsLayer {
                val s = 1f - (1f - scaleTo) * p
                scaleX = s; scaleY = s
            }
            .pointerInput(Unit) {
                detectTapGestures(
                    onPress = { pressed = true; tryAwaitRelease(); pressed = false },
                    onTap = { click() }
                )
            }
    }
}

// ---------------------------------------------------------------- pills & labels

@Composable
fun StatusPill(text: String, active: Boolean) {
    val bg by animateColorAsState(if (active) C.GoodSoft else C.Tonal, effect(), label = "pillBg")
    val fg by animateColorAsState(if (active) C.GoodText else C.OnSurfaceVar, effect(), label = "pillFg")
    val motionOk = rememberMotionEnabled()
    val breath = rememberInfiniteTransition(label = "breath")
    val a by if (active && motionOk) {
        breath.animateFloat(
            0.55f, 1f,
            infiniteRepeatable(tween(MotionTokens.StatusBreathMs), RepeatMode.Reverse), label = "dot"
        )
    } else {
        remember { mutableFloatStateOf(1f) }
    }
    Row(
        Modifier.clip(Capsule()).background(bg).padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier.size(7.dp)
                .graphicsLayer { alpha = if (active) a else 1f }
                .clip(Capsule()).background(fg)
        )
        Gap(Modifier.width(6.dp))
        AnimatedContent(text, transitionSpec = { fadeIn(effect()) togetherWith fadeOut(effect()) }, label = "pillText") {
            T(it, Type.Caption, FontWeight.Medium, fg)
        }
    }
}

@Composable
fun TonalChip(text: String, icon: Ic? = null) {
    Row(
        Modifier.clip(Capsule()).background(C.Tonal).padding(horizontal = 12.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (icon != null) {
            LineIcon(icon, C.OnSurfaceVar, 16.dp)
            Gap(Modifier.width(6.dp))
        }
        T(text, Type.Label, FontWeight.Medium, C.OnSurfaceVar, maxLines = 1)
    }
}

/** Digits roll vertically when they change. */
@Composable
fun RollingText(
    text: String,
    size: TextUnit,
    weight: FontWeight = FontWeight.Bold,
    color: Color = C.OnSurface,
) {
    Row {
        text.forEachIndexed { i, ch ->
            key(i) {
                AnimatedContent(
                    targetState = ch,
                    transitionSpec = {
                        val up = targetState > initialState
                        (slideInVertically(spatial()) { if (up) it else -it } + fadeIn(effect())) togetherWith
                                (slideOutVertically(spatial()) { if (up) -it else it } + fadeOut(effect())) using
                                SizeTransform(clip = true)
                    },
                    label = "digit"
                ) { c -> T(c.toString(), size, weight, color, tabular = true) }
            }
        }
    }
}

@Composable
fun BigValue(value: String, unit: String, size: TextUnit = Type.HeroMd, color: Color = C.OnSurface) {
    Row(verticalAlignment = Alignment.Bottom) {
        RollingText(value, size, FontWeight.Bold, color)
        Gap(Modifier.width(4.dp))
        T(unit, Type.Label, FontWeight.Normal, C.Muted, Modifier.padding(bottom = (size.value * 0.16f).dp))
    }
}

class LiveSeries(val points: List<Float>, val shift: Float = 0f)

@Composable
fun Sparkline(series: LiveSeries, color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val pts = series.points
        if (pts.size < 3) return@Canvas
        val min = pts.min()
        val max = pts.max()
        val range = (max - min).coerceAtLeast(0.001f)
        val step = size.width / (pts.size - 3)
        fun x(i: Int) = (i - 1 - series.shift) * step
        fun y(v: Float) = size.height * 0.15f + (1f - (v - min) / range) * size.height * 0.7f
        val line = Path()
        line.moveTo(x(0), y(pts[0]))
        for (i in 1 until pts.size) {
            val px = x(i - 1); val py = y(pts[i - 1])
            val cx = x(i); val cy = y(pts[i])
            val mx = (px + cx) / 2f
            line.cubicTo(mx, py, mx, cy, cx, cy)
        }
        val fill = Path().apply {
            addPath(line)
            lineTo(x(pts.size - 1), size.height)
            lineTo(x(0), size.height)
            close()
        }
        drawPath(fill, Brush.verticalGradient(listOf(color.copy(alpha = 0.28f), color.copy(alpha = 0f))))
        drawPath(line, color, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

// ---------------------------------------------------------------- organic decoration

@Composable
fun rememberTime(): Float {
    val t by produceState(0f) {
        val start = withFrameNanos { it }
        while (isActive) {
            withFrameNanos { value = (it - start) / 1_000_000_000f }
        }
    }
    return t
}

private fun readMotionEnabled(context: android.content.Context): Boolean =
    runCatching {
        android.provider.Settings.Global.getFloat(
            context.contentResolver,
            android.provider.Settings.Global.ANIMATOR_DURATION_SCALE,
            1f,
        ) > 0f
    }.getOrDefault(true)

/**
 * Whether system animator duration scale allows ambient/decorative motion.
 * Observes the system setting while composed so low-motion changes take effect without restart.
 */
@Composable
fun rememberMotionEnabled(): Boolean {
    val context = androidx.compose.ui.platform.LocalContext.current
    var enabled by remember(context) { mutableStateOf(readMotionEnabled(context)) }
    DisposableEffect(context) {
        val observer = object : android.database.ContentObserver(android.os.Handler(android.os.Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                enabled = readMotionEnabled(context)
            }
        }
        val uri = android.provider.Settings.Global.getUriFor(
            android.provider.Settings.Global.ANIMATOR_DURATION_SCALE
        )
        val registered = runCatching {
            context.contentResolver.registerContentObserver(uri, false, observer)
        }.isSuccess
        onDispose {
            if (registered) {
                runCatching { context.contentResolver.unregisterContentObserver(observer) }
            }
        }
    }
    return enabled
}

/** A slowly drifting, softly deforming fluid blob. Pauses when [active] is false or reduced-motion is set. */
@Composable
fun Blob(color: Color, modifier: Modifier = Modifier, seed: Int = 1, active: Boolean = false) {
    val motionOk = rememberMotionEnabled()
    val time = produceState(0f, active, motionOk) {
        if (!active || !motionOk) {
            value = 0f
            return@produceState
        }
        val start = withFrameNanos { it }
        while (isActive) withFrameNanos { value = (it - start) / 1_000_000_000f }
    }
    val phases = remember { val r = Random(seed); FloatArray(14) { r.nextFloat() * 6.28f } }
    Canvas(modifier) {
        val t = time.value
        val n = 7
        val cx = size.width / 2f + sin(t * 0.35f + phases[0]) * size.width * 0.06f
        val cy = size.height / 2f + sin(t * 0.28f + phases[1]) * size.height * 0.06f
        val baseR = size.minDimension * 0.42f
        val pts = List(n) { i ->
            val a = (i / n.toFloat()) * 2f * PI.toFloat() + t * 0.05f
            val r = baseR * (1f + 0.13f * sin(t * (0.5f + i * 0.07f) + phases[i + 2]))
            Offset(cx + r * kotlin.math.cos(a), cy + r * sin(a))
        }
        val path = Path()
        val mid = { a: Offset, b: Offset -> Offset((a.x + b.x) / 2f, (a.y + b.y) / 2f) }
        val m0 = mid(pts[n - 1], pts[0])
        path.moveTo(m0.x, m0.y)
        for (i in 0 until n) {
            val p = pts[i]
            val m = mid(p, pts[(i + 1) % n])
            path.quadraticTo(p.x, p.y, m.x, m.y)
        }
        path.close()
        drawPath(path, color)
    }
}

// ---------------------------------------------------------------- the hero button

@Composable
fun ScallopButton(running: Boolean, onToggle: () -> Unit, size: Dp = 120.dp) {
    when (AppStyle.current) {
        UiStyle.MIUIX -> {
            // The rotating scallop is a glass-mode signature; Miuix uses a plain action button.
            Button(
                onClick = onToggle,
                modifier = Modifier.height(56.dp)
                    .semantics { contentDescription = if (running) "暂停自动化引擎" else "启动自动化引擎" },
                colors = ButtonDefaults.buttonColors(color = C.Primary, contentColor = C.OnPrimary),
            ) {
                LineIcon(if (running) Ic.Stop else Ic.Play, C.OnPrimary, 20.dp)
                Spacer(Modifier.width(8.dp))
                T(if (running) "暂停" else "启动", Type.Body, FontWeight.SemiBold, C.OnPrimary)
            }
            return
        }
        UiStyle.COUI -> {
            Row(
                Modifier.height(56.dp).clip(Capsule()).background(C.Primary)
                    .couiPressable(haptic = true, onClick = onToggle)
                    .semantics { contentDescription = if (running) "暂停自动化引擎" else "启动自动化引擎" }
                    .padding(horizontal = 28.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
            ) {
                LineIcon(if (running) Ic.Stop else Ic.Play, C.OnPrimary, 20.dp)
                Spacer(Modifier.width(8.dp))
                T(if (running) "暂停" else "启动", Type.Body, FontWeight.SemiBold, C.OnPrimary)
            }
            return
        }
        UiStyle.GLASS -> Unit
    }
    val motionOk = rememberMotionEnabled()
    val rotation = remember { Animatable(0f) }
    LaunchedEffect(running, motionOk) {
        if (running && motionOk) {
            while (isActive) {
                rotation.animateTo(
                    rotation.value + 360f,
                    tween(MotionTokens.ScallopRotateMs, easing = LinearEasing),
                )
            }
        }
    }
    val glow = rememberInfiniteTransition(label = "glow")
    val glowA by if (motionOk) {
        glow.animateFloat(0.25f, 0.45f, infiniteRepeatable(tween(MotionTokens.ScallopGlowMs), RepeatMode.Reverse), label = "glowA")
    } else {
        remember { mutableFloatStateOf(0.25f) }
    }
    val glowS by if (motionOk) {
        glow.animateFloat(1.0f, 1.08f, infiniteRepeatable(tween(MotionTokens.ScallopGlowMs), RepeatMode.Reverse), label = "glowS")
    } else {
        remember { mutableFloatStateOf(1f) }
    }

    var pressed by remember { mutableStateOf(false) }
    val press by animateFloatAsState(if (pressed) 1f else 0f, spatial(), label = "press")
    val state by animateFloatAsState(if (running) 0f else 1f, spatial(), label = "state")
    val fill by animateColorAsState(if (running) C.Primary else C.TonalStrong, effect(), label = "fill")
    val runA by animateFloatAsState(if (running) 1f else 0f, effect(), label = "runA")
    val path = remember { Path() }

    Box(
        Modifier
            .size(size)
            .semantics { contentDescription = if (running) "暂停自动指令引擎" else "启动自动指令引擎" }
            .pointerInput(Unit) {
                detectTapGestures(
                    onPress = { pressed = true; tryAwaitRelease(); pressed = false },
                    onTap = { onToggle() }
                )
            },
        contentAlignment = Alignment.Center
    ) {
        Canvas(Modifier.size(size)) {
            // soft outer glow
            val gr = this.size.minDimension * 0.62f * glowS
            drawCircle(
                Brush.radialGradient(
                    listOf(C.Primary.copy(alpha = glowA * runA), Color.Transparent),
                    center = center, radius = gr
                ),
                radius = gr, center = center
            )
            val cubics = if (press > 0.005f) {
                (if (state < 0.5f) M3EShapes.CookieToCircle else M3EShapes.SunnyToCircle).asCubics(press)
            } else {
                M3EShapes.CookieToSunny.asCubics(state)
            }
            val s = 1f - 0.08f * press
            val inset = this.size.width * (1f - s) / 2f
            rotate(rotation.value) {
                cubics.toComposePath(androidx.compose.ui.geometry.Size(this.size.width * s, this.size.height * s), path)
                path.translate(Offset(inset, inset))
                drawPath(path, fill)
            }
        }
        Crossfade(running, animationSpec = effect(), label = "icon") { r ->
            if (r) LineIcon(Ic.Stop, C.OnPrimary, 24.dp) else LineIcon(Ic.Play, C.OnSurfaceVar, 24.dp)
        }
    }
}

// ---------------------------------------------------------------- selection controls

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SegmentedSelector(options: List<Pair<Ic, String>>, selected: Int, onSelect: (Int) -> Unit) {
    FlowRow(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        options.forEachIndexed { i, (ic, label) ->
            val on = i == selected
            val fg by animateColorAsState(if (on) C.OnPrimary else C.OnSurfaceVar, effect(), label = "segFg")
            Box(
                Modifier.heightIn(min = 80.dp).clip(RoundedRectangle(Corners.Md))
                    .background(if (on) C.Primary else C.Tonal)
                    .pressable(0.95f) { onSelect(i) }
                    .semantics { contentDescription = label }
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                contentAlignment = Alignment.Center,
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    LineIcon(ic, fg, 24.dp, filled = on)
                    Gap(Modifier.height(6.dp))
                    T(label, Type.Label, FontWeight.SemiBold, fg, maxLines = 1)
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun FilterChips(
    items: List<String>,
    selected: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    tags: List<String>? = null,
) {
    FlowRow(
        modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        items.forEachIndexed { i, label ->
            val on = i == selected
            val bg by animateColorAsState(if (on) C.Primary else C.Card, effect(), label = "chipBg")
            val fg by animateColorAsState(if (on) C.OnPrimary else C.OnSurfaceVar, effect(), label = "chipFg")
            Box(
                Modifier.heightIn(min = 40.dp).clip(Capsule()).background(bg)
                    .then(
                        if (tags != null && tags.getOrNull(i) != null) {
                            Modifier.testTag(tags[i])
                        } else Modifier,
                    )
                    .pressable(0.94f) { onSelect(i) }
                    .padding(horizontal = 14.dp),
                contentAlignment = Alignment.Center,
            ) { T(label, Type.Label, FontWeight.SemiBold, fg, maxLines = 1) }
        }
    }
}

/** Primary circle with a check that springs in (overshoot) and draws its stroke. */
@Composable
fun CheckBadge(visible: Boolean, size: Dp = 24.dp, modifier: Modifier = Modifier) {
    val scale = remember { Animatable(if (visible) 1f else 0f) }
    val draw = remember { Animatable(if (visible) 1f else 0f) }
    LaunchedEffect(visible) {
        if (visible) {
            draw.snapTo(0f)
            scale.animateTo(1f, pressMorphSpring())
        } else {
            scale.animateTo(0f, spatial())
        }
    }
    LaunchedEffect(visible) {
        if (visible) {
            delay(80)
            draw.animateTo(1f, pressDrawSpring())
        }
    }
    val full = remember { Path() }
    val seg = remember { Path() }
    Canvas(modifier.size(size).graphicsLayer { scaleX = scale.value; scaleY = scale.value }) {
        if (scale.value <= 0.001f) return@Canvas
        drawCircle(C.Primary)
        val w = this.size.width
        full.reset()
        full.moveTo(w * 0.28f, w * 0.52f)
        full.lineTo(w * 0.44f, w * 0.67f)
        full.lineTo(w * 0.73f, w * 0.36f)
        val pm = PathMeasure()
        pm.setPath(full, false)
        seg.reset()
        pm.getSegment(0f, pm.length * draw.value, seg, true)
        drawPath(seg, C.OnPrimary, style = Stroke(w * 0.11f, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

// ---------------------------------------------------------------- motion helpers

/** Track already-entered screens so staggered card rises play on first visit rather than every tab switch. */
internal val SeenStaggerScopes = mutableSetOf<Int>()
internal val LocalStaggerScope = androidx.compose.runtime.compositionLocalOf { -1 }

/** Staggered entrance: fade in + rise 16dp, 30ms apart on initial visit. */
fun Modifier.staggerIn(index: Int): Modifier = composed {
    val scopeKey = LocalStaggerScope.current
    val motionOk = rememberMotionEnabled()
    val shouldAnimate = remember(scopeKey) { motionOk && (scopeKey < 0 || scopeKey !in SeenStaggerScopes) }
    val p = remember { Animatable(if (shouldAnimate) 0f else 1f) }
    LaunchedEffect(shouldAnimate) {
        if (shouldAnimate) {
            delay(index * 30L)
            p.animateTo(1f, spatial())
            if (scopeKey >= 0) SeenStaggerScopes.add(scopeKey)
        }
    }
    val d = LocalDensity.current
    graphicsLayer {
        alpha = p.value.coerceIn(0f, 1f)
        translationY = (1f - p.value) * with(d) { 16.dp.toPx() }
    }
}

/** Shimmer sweep while [active]. */
fun Modifier.shimmer(active: Boolean): Modifier = composed {
    // Only a running card owns an infinite animation. Previously every card, including off-screen
    // rows, subscribed to the frame clock while idle.
    val motionOk = rememberMotionEnabled()
    val tr = rememberInfiniteTransition(label = "shimmer")
    val x by if (active && motionOk) {
        tr.animateFloat(-1f, 2f, infiniteRepeatable(tween(MotionTokens.ShimmerMs, easing = LinearEasing)), label = "shimmerX")
    } else {
        remember { mutableFloatStateOf(0f) }
    }
    val a by animateFloatAsState(if (active && motionOk) 1f else 0f, effect(), label = "shimmerA")
    drawWithContent {
        drawContent()
        if (a > 0.01f) {
            drawRect(C.Tonal.copy(alpha = 0.85f * a))
            val w = size.width
            drawRect(
                Brush.linearGradient(
                    listOf(Color.Transparent, C.Shimmer.copy(alpha = 0.75f * a), Color.Transparent),
                    start = Offset(w * x - w * 0.5f, 0f),
                    end = Offset(w * x + w * 0.5f, size.height)
                )
            )
        }
    }
}

@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier, trailing: @Composable RowScope.() -> Unit = {}) {
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        T(text, Type.CardTitle, FontWeight.Bold, C.OnSurface, Modifier.weight(1f))
        trailing()
    }
}


package com.flowglass.demo.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.kyant.backdrop.backdrops.LayerBackdrop
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.shapes.Capsule
import com.kyant.shapes.RoundedRectangle
import top.yukonga.miuix.kmp.basic.ScrollBehavior
import kotlin.math.abs
import kotlin.math.roundToInt

internal val CouiTopBarHeight: Dp = 64.dp
internal val CouiSettingsHeaderHeight: Dp = 160.dp

@Composable
internal fun CouiAuthorizationDetourScaffold(
    state: AppState,
    authorizationPage: Int,
    title: String,
    scroll: ScrollState,
    statusTop: Dp,
    navBottom: Dp,
    onBack: () -> Unit,
) {
    PageColumn(
        scroll, statusTop, navBottom, title,
        collapse = { 0f },
        onBack = onBack,
        flat = true,
        includeInlineHeader = true,
    ) {
        SettingsHost(state, authorizationPage)
    }
}

@Composable
internal fun CouiMainShell(
    state: AppState,
    nav: NavSnapshot,
    pageKey: Int,
    dark: Boolean,
    statusTop: Dp,
    navBottom: Dp,
    topBarVisible: Boolean,
    topBarHide: Float,
    navHide: Float,
    connection: NestedScrollConnection,
    backdrop: LayerBackdrop,
    titleOf: (Int) -> String,
    onTabSelected: (Int) -> Unit,
    onSearchTab: (Int) -> Unit,
    triggerCreateMenu: () -> Unit,
    createAnchor: MutableState<Rect?>,
    gridScroll: ScrollState,
    content: @Composable (PaddingValues) -> Unit,
) {
    val settingsRoot = pageKey == 30
    val headerHeight = if (settingsRoot) CouiSettingsHeaderHeight else CouiTopBarHeight
    var settingsSearchOpen by remember { mutableStateOf(false) }

    Box(Modifier.fillMaxSize().background(C.Bg).nestedScroll(connection)) {
        // 1. Content layer: the only backdrop source for the floating bar / back button / header.
        Box(
            Modifier
                .fillMaxSize()
                .then(if (couiChromeBlurActive()) Modifier.layerBackdrop(backdrop) else Modifier),
        ) {
            content(PaddingValues(top = statusTop + headerHeight, bottom = navBottom + 88.dp))
        }
        // 2. Top header lives outside the backdrop layer to avoid self-sampling.
        CouiRootTopBar(
            state = state,
            nav = nav,
            pageKey = pageKey,
            dark = dark,
            statusTop = statusTop,
            backdrop = backdrop,
            topBarHide = topBarHide,
            headerHeight = headerHeight,
            titleOf = titleOf,
            onSearchTab = onSearchTab,
            triggerCreateMenu = triggerCreateMenu,
            createAnchor = createAnchor,
            onOpenSettingsSearch = { settingsSearchOpen = true },
            onSettingsBack = { onTabSelected(0) },
        )
        SearchBarOverlay(
            state, backdrop,
            Modifier.align(Alignment.TopCenter).padding(top = statusTop + 6.dp, start = 16.dp, end = 16.dp),
        )
        if (nav.tab == 1) ScrollThumb(gridScroll, statusTop, Modifier.align(Alignment.TopEnd))

        // 3. Floating capsule navigation, no bottom fade scrim.
        if (state.editing == null) {
            CouiFloatingNavBar(
                state = state,
                nav = nav,
                dark = dark,
                navBottom = navBottom,
                navHide = navHide,
                backdrop = backdrop,
                onTabSelected = onTabSelected,
                modifier = Modifier.align(Alignment.BottomCenter),
            )
        }
        if (settingsSearchOpen) {
            CouiSettingsSearchOverlay(
                state = state,
                statusTop = statusTop,
                onDismiss = { settingsSearchOpen = false },
            )
        }
    }
}

@Composable
private fun CouiRootTopBar(
    state: AppState,
    nav: NavSnapshot,
    pageKey: Int,
    dark: Boolean,
    statusTop: Dp,
    backdrop: LayerBackdrop,
    topBarHide: Float,
    headerHeight: Dp,
    titleOf: (Int) -> String,
    onSearchTab: (Int) -> Unit,
    triggerCreateMenu: () -> Unit,
    createAnchor: MutableState<Rect?>,
    onOpenSettingsSearch: () -> Unit,
    onSettingsBack: () -> Unit,
) {
    val subpage = pageKey > 30
    val settingsRoot = pageKey == 30
    val barTab = nav.tab
    Box(
        Modifier
            .fillMaxWidth()
            .displayCutoutHorizontalPadding()
            .height(statusTop + headerHeight)
            .graphicsLayer {
                translationY = -topBarHide * (headerHeight + 12.dp).toPx()
                alpha = 1f - topBarHide
            },
    ) {
        Column(Modifier.fillMaxSize()) {
            Spacer(Modifier.height(statusTop))
            if (settingsRoot) {
                Column(
                    Modifier.fillMaxWidth().height(headerHeight).background(C.Bg).padding(horizontal = 16.dp),
                ) {
                    Spacer(Modifier.height(2.dp))
                    CouiBarBackButton(
                        dark = dark,
                        backdrop = backdrop,
                        onClick = onSettingsBack,
                    )
                    Spacer(Modifier.height(4.dp))
                    T(
                        titleOf(pageKey),
                        Type.CouiLarge,
                        FontWeight.Bold,
                        C.OnSurface,
                        maxLines = 1,
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .height(42.dp)
                            .clip(Capsule())
                            .background(C.Card)
                            .border(1.dp, CouiChromeTokens.hairline(dark), Capsule())
                            .couiPressable(
                                scaleTo = 1f,
                                haptic = true,
                                onClick = onOpenSettingsSearch,
                            )
                            .padding(horizontal = 16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        LineIcon(Ic.Search, C.Muted, 20.dp)
                        Spacer(Modifier.width(10.dp))
                        T("搜索设置", Type.BodySm, color = C.Muted, maxLines = 1)
                    }
                    Spacer(Modifier.height(12.dp))
                }
            } else {
                val barSurface = if (subpage && couiChromeBlurActive()) {
                    Modifier.drawBackdrop(
                        backdrop = backdrop,
                        shape = { RectangleShape },
                        effects = { couiTopBarGlassEffects() },
                        onDrawSurface = { drawRect(C.Bg.copy(alpha = 0.86f)) },
                    )
                } else {
                    Modifier.background(C.Bg)
                }
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(CouiTopBarHeight)
                        .then(barSurface),
                ) {
                    if (subpage) {
                        CouiBarBackButton(
                            dark = dark,
                            backdrop = backdrop,
                            onClick = { state.settingsPage = SettingsPage.parentOf(state.settingsPage) },
                            modifier = Modifier.align(Alignment.CenterStart).padding(start = 12.dp),
                        )
                        T(
                            titleOf(pageKey),
                            Type.Title,
                            FontWeight.Medium,
                            C.OnSurface,
                            maxLines = 1,
                            modifier = Modifier
                                .align(Alignment.CenterStart)
                                .padding(start = 70.dp, end = 96.dp),
                        )
                    } else {
                        T(
                            titleOf(pageKey),
                            Type.Title,
                            FontWeight.Medium,
                            C.OnSurface,
                            maxLines = 1,
                            modifier = Modifier.align(Alignment.CenterStart).padding(start = 16.dp),
                        )
                        if (state.query == null && (barTab == 1 || barTab == 2)) {
                            Box(
                                Modifier.align(Alignment.CenterEnd).padding(end = 12.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                TopBarSearchAction(state, barTab, onSearchTab)
                                Spacer(Modifier.width(4.dp))
                                Box(
                                    Modifier
                                        .size(48.dp)
                                        .testTag("command-create")
                                        .onGloballyPositioned { createAnchor.value = it.boundsInWindow() }
                                        .semantics {
                                            role = Role.Button
                                            contentDescription = "新建"
                                        }
                                        .couiPressable(haptic = true, onClick = triggerCreateMenu),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Box(
                                        Modifier
                                            .size(TopBarControlVisual)
                                            .clip(Capsule())
                                            .background(C.Card)
                                            .border(1.dp, CouiChromeTokens.hairline(dark), Capsule()),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        LineIcon(Ic.Plus, C.OnSurface, 24.dp)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CouiBarBackButton(
    dark: Boolean,
    backdrop: LayerBackdrop,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val blur = couiChromeBlurActive()
    Box(
        modifier.size(TopBarControlTouch),
        contentAlignment = Alignment.Center,
    ) {
        val visual = Modifier
            .size(46.dp)
            .clip(Capsule())
            .couiPressable(
                scaleTo = CouiMotionTokens.BackPressScale,
                pressSpec = CouiMotionTokens.BackPressSpring,
                releaseSpec = CouiMotionTokens.BackPressSpring,
                haptic = true,
                onClick = onClick,
            )
            .semantics { contentDescription = "返回" }
        val rendered = if (blur) {
            visual.drawBackdrop(
                backdrop = backdrop,
                shape = { Capsule() },
                effects = { couiBackGlassEffects() },
                highlight = { couiBackHighlight(dark) },
                shadow = { couiBackShadow(dark) },
                onDrawSurface = {
                    drawRect(if (dark) CouiChromeTokens.DarkBackFill else CouiChromeTokens.LightBackFill)
                },
            )
        } else {
            visual
                .shadow(10.dp, Capsule(), clip = false)
                .background(if (dark) CouiChromeTokens.DarkBackFill else CouiChromeTokens.LightBackFill)
                .border(1.dp, CouiChromeTokens.hairline(dark), Capsule())
        }
        Box(rendered, contentAlignment = Alignment.Center) {
            CouiStockBackArrow(C.OnSurface)
        }
    }
}

/** Exact stock ColorOS 17 `coui_back_arrow_normal` geometry (24x24 viewport, 1.4dp stroke). */
@Composable
private fun CouiStockBackArrow(color: Color) {
    Canvas(Modifier.size(24.dp)) {
        val w = size.width
        val h = size.height
        fun x(v: Float) = v / 24f * w
        fun y(v: Float) = v / 24f * h
        val stroke = 1.4.dp.toPx()
        drawLine(
            color = color,
            start = Offset(x(10.1f), y(4.4f)),
            end = Offset(x(2.5f), y(12f)),
            strokeWidth = stroke,
            cap = StrokeCap.Round,
        )
        drawLine(
            color = color,
            start = Offset(x(2.5f), y(12f)),
            end = Offset(x(10.1f), y(19.6f)),
            strokeWidth = stroke,
            cap = StrokeCap.Round,
        )
        drawLine(
            color = color,
            start = Offset(x(2.5f), y(12f)),
            end = Offset(x(21.5f), y(12.001f)),
            strokeWidth = stroke,
            cap = StrokeCap.Round,
        )
    }
}

@Composable
private fun CouiSettingsSearchOverlay(
    state: AppState,
    statusTop: Dp,
    onDismiss: () -> Unit,
) {
    val pages = remember {
        (1..26).map { it to SettingsPage.title(it) }.distinctBy { it.second }
    }
    var query by remember { mutableStateOf("") }
    val results = remember(query) {
        val q = query.trim()
        if (q.isEmpty()) pages else pages.filter { it.second.contains(q, ignoreCase = true) }
    }
    Box(
        Modifier
            .fillMaxSize()
            .background(C.ScrimSubtle)
            .pointerInput(Unit) { detectTapGestures { onDismiss() } },
    ) {
        Column(
            Modifier
                .align(Alignment.TopCenter)
                .padding(top = statusTop + 8.dp, start = 16.dp, end = 16.dp)
                .widthIn(max = 560.dp)
                .fillMaxWidth()
                .clip(RoundedRectangle(Corners.Sheet))
                .background(C.Card)
                .border(1.dp, CouiChromeTokens.hairline(C.dark), RoundedRectangle(Corners.Sheet))
                .pointerInput(Unit) { detectTapGestures { } }
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            CouiTextField(
                value = query,
                onValueChange = { query = it },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                placeholder = "搜索设置项",
                leadingIcon = { LineIcon(Ic.Search, C.Muted, 20.dp) },
            )
            Column(Modifier.fillMaxWidth().heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                results.forEach { (page, title) ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 44.dp)
                            .couiPressable(
                                scaleTo = 1f,
                                pressTint = C.Tonal,
                                pressShape = Capsule(),
                                onClick = {
                                    state.settingsPage = page
                                    onDismiss()
                                },
                            )
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        T(title, Type.BodySm, FontWeight.Medium, C.OnSurface, maxLines = 1)
                    }
                }
            }
        }
    }
}

@Composable
private fun CouiFloatingNavBar(
    state: AppState,
    nav: NavSnapshot,
    dark: Boolean,
    navBottom: Dp,
    navHide: Float,
    backdrop: LayerBackdrop,
    onTabSelected: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val blur = couiChromeBlurActive()
    val view = LocalView.current
    val density = LocalDensity.current
    var rowWidthPx by remember { mutableIntStateOf(0) }
    var press by remember { mutableStateOf(false) }
    var dragX by remember { mutableStateOf<Float?>(null) }
    val pressP by animateFloatAsState(
        targetValue = if (press) 1f else 0f,
        animationSpec = CouiMotionTokens.pressSpring(),
        label = "couiNavPress",
    )
    fun indexAt(x: Float): Int {
        val pad = with(density) { 12.dp.toPx() }
        val gap = with(density) { 8.dp.toPx() }
        val itemW = ((rowWidthPx - pad * 2f - gap * (Dests.size - 1)).coerceAtLeast(1f)) / Dests.size
        return ((x - pad) / (itemW + gap)).toInt().coerceIn(0, Dests.lastIndex)
    }
    val hoverIndex = dragX?.takeIf { rowWidthPx > 0 }?.let { indexAt(it) }
    Box(
        modifier
            .fillMaxWidth()
            .displayCutoutHorizontalPadding()
            .testTag("bottom-navigation")
            .graphicsLayer {
                translationY = navHide * (56.dp.toPx() + navBottom.toPx() + 8.dp.toPx())
            }
            .navigationBarsPadding()
            .padding(horizontal = 16.dp)
            .padding(bottom = 16.dp),
        contentAlignment = Alignment.Center,
    ) {
        BoxWithConstraints(contentAlignment = Alignment.Center) {
            val barWidth = maxWidth.coerceAtMost(328.dp)
            val surface = if (blur) {
                Modifier
                    .drawBackdrop(
                        backdrop = backdrop,
                        shape = { Capsule() },
                        effects = { couiBarGlassEffects() },
                        highlight = { couiBarHighlight(dark) },
                        shadow = { couiBarShadow() },
                        onDrawSurface = {
                            drawRect(
                                if (dark) CouiChromeTokens.DarkBackFill else CouiChromeTokens.LightBackFill,
                            )
                            drawRect(
                                color = if (dark) CouiChromeTokens.DarkFirstTint else CouiChromeTokens.LightFirstTint,
                                blendMode = if (dark) BlendMode.Overlay else BlendMode.ColorDodge,
                            )
                            drawRect(
                                color = if (dark) CouiChromeTokens.DarkLuminosityTint else CouiChromeTokens.LightLuminosityTint,
                                blendMode = BlendMode.Luminosity,
                            )
                        },
                    )
                    .border(1.dp, CouiChromeTokens.barEdge(dark), Capsule())
            } else {
                Modifier
                    .shadow(12.dp, Capsule(), clip = false)
                    .clip(Capsule())
                    .background(C.NavSurface)
                    .border(1.dp, CouiChromeTokens.hairline(dark), Capsule())
            }
            Row(
                Modifier
                    .width(barWidth)
                    .height(56.dp)
                    .graphicsLayer {
                        val s = 1f - (1f - CouiMotionTokens.NavPressScale) * pressP
                        scaleX = s
                        scaleY = s
                    }
                    .then(surface)
                    .clip(Capsule())
                    .onSizeChanged { rowWidthPx = it.width }
                    .pointerInput(Dests.size) {
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            press = true
                            dragX = down.position.x
                            down.consume()
                            var upX = down.position.x
                            while (true) {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                upX = change.position.x
                                dragX = upX
                                if (!change.pressed) break
                                change.consume()
                            }
                            val target = indexAt(upX)
                            press = false
                            dragX = null
                            if (target != nav.tab) {
                                performCouiSwitchHaptic(view)
                                onTabSelected(target)
                            }
                        }
                    }
                    .drawWithContent {
                        drawContent()
                        val x = dragX
                        if (x != null) {
                            val radius = 56.dp.toPx()
                            val center = Offset(x, size.height / 2f)
                            drawCircle(
                                brush = Brush.radialGradient(
                                    colors = listOf(
                                        CouiChromeTokens.spotLight(dark),
                                        CouiChromeTokens.spotLight(dark).copy(alpha = 0f),
                                    ),
                                    center = center,
                                    radius = radius,
                                ),
                                radius = radius,
                                center = center,
                            )
                        }
                    }
                    .padding(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Dests.forEachIndexed { i, d ->
                    val active = nav.tab == i
                    val shownSelected = i == (hoverIndex ?: nav.tab)
                    val tint = if (shownSelected) {
                        CouiChromeTokens.navSelected(dark)
                    } else {
                        CouiChromeTokens.navUnselected(dark)
                    }
                    Box(
                        Modifier
                            .weight(1f)
                            .height(48.dp)
                            .semantics(mergeDescendants = true) {
                                role = Role.Tab
                                contentDescription = d.label
                                selected = active
                                onClick {
                                    onTabSelected(i)
                                    true
                                }
                                if (i == 3 && state.settingsPage != SettingsPage.Main) {
                                    customActions = listOf(
                                        CustomAccessibilityAction("返回设置首页") {
                                            onTabSelected(3)
                                            true
                                        },
                                    )
                                    onClick(label = "返回设置首页", action = null)
                                }
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center,
                        ) {
                            LineIcon(
                                d.ic,
                                tint,
                                24.dp,
                                filled = shownSelected,
                            )
                            T(
                                d.label,
                                Type.Caption,
                                if (shownSelected) FontWeight.SemiBold else FontWeight.Medium,
                                tint,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
        }
    }
}

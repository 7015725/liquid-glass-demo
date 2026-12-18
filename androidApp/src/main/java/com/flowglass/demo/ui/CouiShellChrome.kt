package com.flowglass.demo.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.ScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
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
import top.yukonga.miuix.kmp.basic.ScrollBehavior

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
    Box(Modifier.fillMaxSize().background(C.Bg).nestedScroll(connection)) {
        // 1. Content layer: the only backdrop source for the floating bar / back button.
        Box(
            Modifier
                .fillMaxSize()
                .then(if (couiChromeBlurActive()) Modifier.layerBackdrop(backdrop) else Modifier),
        ) {
            content(PaddingValues(top = statusTop + 64.dp, bottom = navBottom + 88.dp))
        }
        // 2. Top bar lives outside the backdrop layer to avoid self-sampling.
        CouiRootTopBar(
            state = state,
            nav = nav,
            pageKey = pageKey,
            dark = dark,
            statusTop = statusTop,
            backdrop = backdrop,
            topBarHide = topBarHide,
            titleOf = titleOf,
            onSearchTab = onSearchTab,
            triggerCreateMenu = triggerCreateMenu,
            createAnchor = createAnchor,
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
    titleOf: (Int) -> String,
    onSearchTab: (Int) -> Unit,
    triggerCreateMenu: () -> Unit,
    createAnchor: MutableState<Rect?>,
) {
    val subpage = pageKey > 30
    val barTab = nav.tab
    Box(
        Modifier
            .fillMaxWidth()
            .displayCutoutHorizontalPadding()
            .height(statusTop + 64.dp)
            .graphicsLayer {
                translationY = -topBarHide * 64.dp.toPx()
                alpha = 1f - topBarHide
            },
    ) {
        Column(Modifier.fillMaxSize()) {
            Spacer(Modifier.height(statusTop))
            Box(Modifier.fillMaxWidth().height(64.dp)) {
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
                        FontWeight.SemiBold,
                        C.OnSurface,
                        maxLines = 1,
                        modifier = Modifier
                            .align(Alignment.CenterStart)
                            .padding(start = 68.dp, end = 96.dp),
                    )
                } else {
                    T(
                        titleOf(pageKey),
                        Type.Title,
                        FontWeight.SemiBold,
                        C.OnSurface,
                        maxLines = 1,
                        modifier = Modifier.align(Alignment.CenterStart).padding(start = 20.dp),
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

@Composable
private fun CouiBarBackButton(
    dark: Boolean,
    backdrop: LayerBackdrop,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val blur = couiChromeBlurActive()
    Box(
        modifier
            .size(TopBarControlTouch)
            .editorAction("返回", onClick),
        contentAlignment = Alignment.Center,
    ) {
        val visual = Modifier.size(TopBarControlVisual).clip(Capsule())
        val rendered = if (blur) {
            visual.drawBackdrop(
                backdrop = backdrop,
                shape = { Capsule() },
                effects = { couiBarGlassEffects(withLens = false) },
                highlight = { couiBarHighlight(dark) },
                shadow = { couiBarShadow() },
                onDrawSurface = {
                    drawRect(if (dark) CouiChromeTokens.DarkBackFill else CouiChromeTokens.LightBackFill)
                },
            )
        } else {
            visual
                .shadow(8.dp, Capsule(), clip = false)
                .background(C.Card)
                .border(1.dp, CouiChromeTokens.hairline(dark), Capsule())
        }
        Box(rendered, contentAlignment = Alignment.Center) {
            LineIcon(Ic.Back, C.OnSurface, 24.dp)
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
    Box(
        modifier
            .fillMaxWidth()
            .displayCutoutHorizontalPadding()
            .testTag("bottom-navigation")
            .graphicsLayer { translationY = navHide * (96.dp.toPx() + navBottom.toPx()) }
            .navigationBarsPadding()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        BoxWithConstraints(contentAlignment = Alignment.Center) {
            val barWidth = (maxWidth - 0.dp).coerceAtMost(328.dp)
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
                    .then(surface)
                    .padding(horizontal = 4.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(0.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Dests.forEachIndexed { i, d ->
                    val active = nav.tab == i
                    Box(
                        Modifier
                            .weight(1f)
                            .height(48.dp)
                            .clip(Capsule())
                            .then(if (active) Modifier.background(C.NavSelection) else Modifier)
                            .couiPressable(
                                scaleTo = 0.96f,
                                haptic = true,
                                role = Role.Tab,
                                onClick = { onTabSelected(i) },
                            )
                            .semantics(mergeDescendants = true) {
                                contentDescription = d.label
                                selected = active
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
                                if (active) C.NavAccent else C.OnSurfaceVar,
                                24.dp,
                                filled = active,
                            )
                            T(
                                d.label,
                                Type.Caption,
                                if (active) FontWeight.SemiBold else FontWeight.Medium,
                                if (active) C.NavAccent else C.OnSurfaceVar,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
        }
    }
}

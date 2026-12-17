package com.flowglass.demo.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.keyframes
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.flowglass.demo.liquid.LiquidBottomTab
import com.flowglass.demo.liquid.LiquidBottomTabs
import com.flowglass.demo.liquid.LiquidButton
import com.kyant.backdrop.backdrops.LayerBackdrop
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.shapes.Capsule

@Composable
internal fun GlassMainShell(
    state: AppState,
    tab: Int,
    pageKey: Int,
    statusTop: Dp,
    navBottom: Dp,
    collapse: Float,
    navHide: Float,
    connection: NestedScrollConnection,
    backdrop: LayerBackdrop,
    titleOf: (Int) -> String,
    createAnchor: MutableState<Rect?>,
    onTabSelected: (Int) -> Unit,
    onSearchTab: (Int) -> Unit,
    triggerCreateMenu: () -> Unit,
    gridScroll: ScrollState,
    content: @Composable () -> Unit,
) {
    Box(Modifier.fillMaxSize()) {
        // ---------------- content (also the backdrop the glass samples)
        Box(
            Modifier
                .layerBackdrop(backdrop)
                .fillMaxSize()
                .background(C.Bg)
                .nestedScroll(connection)
        ) {
            // The ambient blobs only give glass something to refract; flat settings screens stay
            // clean without color blobs behind edge-to-edge text.
            if (AppStyle.current.usesGlassBackdrop && pageKey < 30) AmbientBackground(Modifier.matchParentSize())
            content()
            // Painted inside the backdrop layer ONLY for glass mode so the floating nav pill
            // samples faded content instead of crisp text.
            if (state.editing == null && AppStyle.current.usesGlassBackdrop) Box(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(navBottom + 96.dp)
                    .background(Brush.verticalGradient(0f to Color.Transparent, 0.72f to C.Bg, 1f to C.Bg))
            )
        }

        // ---------------- glass top bar that fades in once the title collapses
        Box(
            Modifier
                .fillMaxWidth()
                .displayCutoutHorizontalPadding()
                .height(statusTop + 64.dp)
                .graphicsLayer { alpha = collapse }
                .drawBackdrop(
                    backdrop = backdrop,
                    shape = { RectangleShape },
                    // The bar is a full-width rectangle, which the lens shader cannot sample.
                    effects = { glassEffects(GlassTokens.ChromeBlur, lensEnabled = false) },
                    highlight = { GlassHighlight.Panel },
                    innerShadow = { glassInnerPanel() },
                    shadow = null,
                    onDrawSurface = {
                        drawRect(glassFill(C.Bg.copy(alpha = 0.38f)))
                        drawLine(
                            color = C.Divider,
                            start = Offset(0f, size.height),
                            end = Offset(size.width, size.height),
                            strokeWidth = 1.dp.toPx(),
                        )
                    },
                    // Specular sweep: a faint diagonal sheen across the top edge.
                    onDrawFront = {
                        if (!C.dark) {
                            drawRect(
                                brush = Brush.linearGradient(
                                    0f to Color.White.copy(alpha = 0.10f),
                                    0.6f to Color.Transparent,
                                    start = Offset(0f, 0f),
                                    end = Offset(size.width * 0.7f, size.height),
                                )
                            )
                        }
                    },
                )
                .glassFallbackRim(RectangleShape)
        ) {
            T(
                titleOf(pageKey), Type.Section, FontWeight.Bold,
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(start = 20.dp, bottom = 20.dp)
                    // The large title fades out by 60% collapse; the bar title only appears once
                    // the large title is gone, so the two never show at the same time.
                    .graphicsLayer { alpha = ((collapse - 0.7f) / 0.3f).coerceIn(0f, 1f) }
            )
        }

        // ---------------- top-right capsule with two actions
        if (state.query == null && (tab == 1 || tab == 2)) {
            LiquidButton(
                onClick = null,
                backdrop = backdrop,
                modifier = Modifier.align(Alignment.TopEnd).padding(top = statusTop + 8.dp, end = 16.dp),
                surfaceColor = C.Glass
            ) {
                TopBarSearchAction(state, tab, onSearchTab)
                Box(Modifier.width(1.dp).height(18.dp).background(C.Divider))
                Box(
                    Modifier.size(48.dp).clip(Capsule()).testTag("command-create")
                        .onGloballyPositioned { createAnchor.value = it.boundsInWindow() }
                        .semantics {
                            role = Role.Button
                            contentDescription = "新建"
                        }
                        .pressable(0.92f) { triggerCreateMenu() },
                    contentAlignment = Alignment.Center
                ) { LineIcon(Ic.Plus, C.OnSurface, 24.dp) }
            }
        }
        SearchBarOverlay(
            state, backdrop,
            Modifier.align(Alignment.TopCenter).padding(top = statusTop + 6.dp, start = 16.dp, end = 16.dp)
        )

        // ---------------- thin capsule scrollbar on the grid page
        if (tab == 1) ScrollThumb(gridScroll, statusTop, Modifier.align(Alignment.TopEnd))

        // ---------------- bottom navigation (glass capsule)
        if (state.editing == null) {
            Box(
                Modifier
                    .displayCutoutHorizontalPadding()
                    .testTag("bottom-navigation")
                    .align(Alignment.BottomCenter)
                    .graphicsLayer { translationY = navHide * (96.dp.toPx() + navBottom.toPx()) }
                    .navigationBarsPadding()
                    .padding(start = 20.dp, end = 20.dp, bottom = 10.dp)
            ) {
                LiquidBottomTabs(
                    selectedTabIndex = { tab },
                    onTabSelected = onTabSelected,
                    backdrop = backdrop,
                    tabsCount = Dests.size,
                ) {
                    Dests.forEachIndexed { i, d ->
                        LiquidBottomTab(
                            selected = tab == i,
                            onClick = { onTabSelected(i) },
                            reselectActionLabel = "返回设置首页".takeIf {
                                i == 3 && state.settingsPage != SettingsPage.Main
                            },
                        ) {
                            val active = tab == i
                            NavIcon(d.ic, selected = active)
                            T(
                                d.label,
                                Type.Caption,
                                if (active) FontWeight.SemiBold else FontWeight.Medium,
                                if (active) C.NavAccent else C.OnSurfaceVar,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun NavIcon(ic: Ic, selected: Boolean) {
    val s = remember { Animatable(1f) }
    LaunchedEffect(selected) {
        if (selected) {
            s.animateTo(1f, keyframes {
                durationMillis = MotionTokens.GlassNavIconBounceMs
                1.15f at 140
                1f at MotionTokens.GlassNavIconBounceMs
            })
        }
    }
    Box(Modifier.graphicsLayer { scaleX = s.value; scaleY = s.value }) {
        LineIcon(ic, if (selected) C.NavAccent else C.OnSurfaceVar, 24.dp, filled = selected)
    }
}

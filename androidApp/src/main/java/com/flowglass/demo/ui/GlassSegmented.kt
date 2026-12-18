package com.flowglass.demo.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.shapes.Capsule
import com.kyant.shapes.RoundedRectangle
import kotlin.math.roundToInt
import top.yukonga.miuix.kmp.basic.TabRow
import top.yukonga.miuix.kmp.basic.TabRowDefaults

/**
 * Capsule segmented control on glass. Selection is the only accent; unselected labels stay
 * neutral so the control does not compete with the page title.
 */
@Composable
internal fun GlassSegmented(
    options: List<String>,
    selected: Int,
    backdrop: Backdrop,
    modifier: Modifier = Modifier,
    onSelect: (Int) -> Unit,
) {
    if (options.isEmpty()) return
    when (AppStyle.current) {
        UiStyle.MIUIX -> {
        // Native Miuix tabs: no backdrop is sampled in the flat style.
        //
        // The tab row sits on a white card, and Miuix paints the selected tab with the surface
        // colour. Without an inset the selected pill merges into the card at the track's rounded
        // edge, so the control looks cut in half (the first/last tab loses its outline). Keep a
        // 3dp tonal rim around the transparent tab row so the pill always reads as a segment.
        Box(
            modifier
                .fillMaxWidth()
                .testTag("segmented-track")
                .clip(RoundedRectangle(Corners.Md))
                .background(C.Tonal)
                .padding(3.dp),
        ) {
            TabRow(
                tabs = options,
                selectedTabIndex = selected.coerceIn(0, options.lastIndex),
                onTabSelected = onSelect,
                modifier = Modifier.fillMaxWidth().testTag("segmented-tabs"),
                // The row sits on a white card, so the default white track and white pill would
                // vanish; use a tonal track with a card-coloured selection.
                colors = TabRowDefaults.tabRowColors(
                    backgroundColor = Color.Transparent,
                    contentColor = C.OnSurfaceVar,
                    selectedBackgroundColor = C.Card,
                    selectedContentColor = C.OnSurface,
                ),
                cornerRadius = Corners.Md - 3.dp,
                itemSpacing = 4.dp,
            )
        }
        return
        }
        UiStyle.COUI -> {
            CouiSegmented(options, selected, modifier, onSelect)
            return
        }
        UiStyle.GLASS -> Unit
    }
    val index = selected.coerceIn(0, options.lastIndex)
    val anim by animateFloatAsState(index.toFloat(), spatial(), label = "segment")
    BoxWithConstraints(
        modifier
            .fillMaxWidth()
            .height(48.dp)
            .drawBackdrop(
                backdrop = backdrop,
                shape = { Capsule() },
                effects = { glassEffects(GlassTokens.BarBlur, 10.dp, 18.dp) },
                highlight = { GlassHighlight.Control },
                innerShadow = { glassInnerControl() },
                shadow = null,
                // A neutral tint keeps the track readable on a white card while the edges still
                // sample the page through the glass.
                onDrawSurface = { drawRect(C.Tonal.copy(alpha = 0.72f)) },
            )
            .glassFallbackRim(Capsule())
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
                .clip(Capsule())
                .background(C.PrimarySoft)
        )
        Row(Modifier.fillMaxWidth().fillMaxHeight()) {
            options.forEachIndexed { i, label ->
                Box(
                    Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .pressable { onSelect(i) }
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

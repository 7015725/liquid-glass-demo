package com.flowglass.demo.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import com.kyant.shapes.Capsule
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.IconButton

/** Shared header tokens: 44dp of visible surface inside a 48dp touch target. */
internal val TopBarControlVisual: Dp = 44.dp
internal val TopBarControlTouch: Dp = 48.dp
internal val TopBarGlyph: Dp = 24.dp

/** Detail pages share the compact page inset with their content. */
internal val TopBarPageInset: Dp get() = Compact.PageInset

@Composable
internal fun TopBarIconButton(
    ic: Ic,
    label: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    when (AppStyle.current) {
        UiStyle.MIUIX -> {
            // Flat header: a bare icon button instead of the glass circle on a card.
            IconButton(
                onClick = onClick,
                modifier = modifier.size(TopBarControlTouch).semantics { contentDescription = label },
            ) { LineIcon(ic, C.OnSurface, TopBarGlyph) }
            return
        }
        UiStyle.COUI -> {
            Box(
                modifier
                    .size(TopBarControlTouch)
                    .couiPressable(haptic = true, onClick = onClick)
                    .semantics { contentDescription = label },
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    Modifier
                        .size(TopBarControlVisual)
                        .clip(Capsule())
                        .background(C.Card)
                        .border(1.dp, CouiChromeTokens.hairline(C.dark), Capsule()),
                    contentAlignment = Alignment.Center,
                ) {
                    LineIcon(ic, C.OnSurface, TopBarGlyph)
                }
            }
            return
        }
        UiStyle.GLASS -> Unit
    }
    Box(
        modifier
            .size(TopBarControlTouch)
            .editorAction(label, onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .size(TopBarControlVisual)
                .clip(Capsule())
                .background(C.Card),
            contentAlignment = Alignment.Center,
        ) {
            LineIcon(ic, C.OnSurface, TopBarGlyph)
        }
    }
}

/**
 * The one compact header used by every detail page (command editor, block pages, parameter
 * pages, pickers, history and log pages).
 *
 * Canonical anatomy: a 48dp row with the back control on the leading edge, a left-aligned
 * [Type.Title] title, an optional [Type.Caption] subtitle, and trailing controls built from
 * [TopBarIconButton] / [TopBarTextButton]. Titles stay inside the bar; pages never draw a second
 * title row below it. Keep the row inside [TopBarPageInset] (16dp) on all sides unless the page
 * column already applies that padding. The title slot is vertically centered by construction;
 * callers can supply an editable field.
 */
@Composable
internal fun DetailTopBar(
    onBack: (() -> Unit)?,
    modifier: Modifier = Modifier,
    title: @Composable () -> Unit,
    subtitle: String? = null,
    trailing: @Composable RowScope.() -> Unit = {},
) {
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = TopBarControlTouch),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (onBack != null) {
            TopBarIconButton(Ic.Back, "返回", onClick = onBack)
            Spacer(Modifier.width(8.dp))
        }
        // Android 10 / ZUI drops text drawn on a transparent strip above the first glass card; an
        // opaque background keeps the title composited there. Newer devices get the ambient
        // background instead, so the title strip does not turn into a solid rectangle.
        val legacyCompositing = android.os.Build.VERSION.SDK_INT <= 29
        Column(
            Modifier.weight(1f).fillMaxWidth()
                .then(if (legacyCompositing) Modifier.background(C.Bg) else Modifier),
            verticalArrangement = Arrangement.Center,
        ) {
            Box(Modifier.fillMaxWidth()) { title() }
            if (subtitle != null) {
                T(subtitle, Type.Caption, color = C.Muted, maxLines = 1, modifier = Modifier.fillMaxWidth())
            }
        }
        // One uniform gap keeps trailing pills and icons at the same rhythm on every page.
        Row(
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
            content = trailing,
        )
    }
}

@Composable
internal fun TopBarTextButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    when (AppStyle.current) {
        UiStyle.MIUIX -> {
            Button(
                onClick = onClick,
                modifier = modifier.heightIn(min = TopBarControlVisual).semantics { contentDescription = label },
                colors = ButtonDefaults.buttonColors(color = C.PrimarySoft, contentColor = C.Primary),
                insideMargin = PaddingValues(horizontal = 18.dp, vertical = 8.dp),
            ) {
                T(label, Type.Label, FontWeight.SemiBold, C.Primary, maxLines = 1)
            }
            return
        }
        UiStyle.COUI -> {
            Box(
                modifier
                    .heightIn(min = TopBarControlTouch)
                    .couiPressable(haptic = true, onClick = onClick)
                    .semantics { contentDescription = label }
                    .padding(vertical = 2.dp),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    Modifier
                        .heightIn(min = TopBarControlVisual)
                        .clip(Capsule())
                        .background(C.PrimarySoft)
                        .padding(horizontal = 14.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    T(label, Type.Label, FontWeight.SemiBold, C.Primary, maxLines = 1)
                }
            }
            return
        }
        UiStyle.GLASS -> Unit
    }
    Box(
        modifier
            .heightIn(min = TopBarControlTouch)
            .editorAction(label, onClick)
            .padding(vertical = 2.dp),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .heightIn(min = TopBarControlVisual)
                .clip(Capsule())
                .background(C.PrimarySoft)
                .padding(horizontal = 14.dp),
            contentAlignment = Alignment.Center,
        ) {
            T(label, Type.Label, FontWeight.SemiBold, C.Primary, maxLines = 1)
        }
    }
}

/** Large typographic header kept for root pages; detail pages use [DetailTopBar]. */
@Composable
internal fun LargePageHeader(
    title: String,
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
    collapse: () -> Float = { 0f },
    fontSize: TextUnit = Type.Title,
) {
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = TopBarControlTouch)
            .padding(start = 0.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (onBack != null) {
            Box(Modifier.graphicsLayer { alpha = 1f - collapse() }) {
                TopBarIconButton(Ic.Back, "返回", onClick = onBack)
            }
            Spacer(Modifier.width(10.dp))
        }
        T(
            title,
            fontSize,
            FontWeight.Bold,
            modifier = Modifier.graphicsLayer {
                val c = collapse()
                // Fully gone at 60% collapse, so the glass bar title (which starts at 70%) never overlaps.
                alpha = (1f - c / 0.6f).coerceIn(0f, 1f)
                val sc = 1f - 0.25f * c
                scaleX = sc
                scaleY = sc
                transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0f, 0.5f)
            },
        )
    }
}

/** Header used inside glass sheets: back sits on the trailing edge, like the command menu. */
@Composable
internal fun SheetTopBar(
    title: String,
    onClose: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = TopBarControlTouch),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        T(title, Type.Title, FontWeight.Bold, modifier = Modifier.weight(1f), maxLines = 1)
        // Sheets are dismissed, not navigated back: a close glyph and label match the action.
        TopBarIconButton(Ic.Close, "关闭", onClick = onClose)
    }
}

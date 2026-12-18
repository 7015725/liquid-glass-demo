package com.flowglass.demo.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.kyant.shapes.Capsule
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.TextButton

internal val ActionTouch: Dp = 40.dp
internal val ActionVisual: Dp = 32.dp
internal val ActionGlyph: Dp = 20.dp

internal enum class RowIconStyle { Neutral, PrimarySoft }
internal enum class InlineActionStyle { Link, Pill, Filter, InversePill }

/** Shared compact text action. 40dp touch; no filled primary CTA (use EditorPill/Primary). */
@Composable
internal fun InlineTextAction(
    text: String,
    modifier: Modifier = Modifier,
    icon: Ic? = null,
    style: InlineActionStyle = InlineActionStyle.Link,
    selected: Boolean? = null,
    enabled: Boolean = true,
    tag: String? = null,
    role: Role = Role.Button,
    onClick: () -> Unit,
) {
    val bg = when (style) {
        InlineActionStyle.Link -> androidx.compose.ui.graphics.Color.Transparent
        InlineActionStyle.Pill -> C.Card
        InlineActionStyle.Filter -> if (selected == true) C.PrimarySoft else C.Card
        InlineActionStyle.InversePill -> C.InverseOnSurface.copy(alpha = 0.16f)
    }
    val fg = when {
        !enabled -> C.Muted
        style == InlineActionStyle.Link -> C.Primary
        style == InlineActionStyle.InversePill -> C.InversePrimary
        style == InlineActionStyle.Filter && selected == true -> C.Primary
        else -> C.OnSurfaceVar
    }
    val base = modifier
        .then(if (tag != null) Modifier.testTag(tag) else Modifier)
        .heightIn(min = ActionTouch)
        .semantics {
            contentDescription = text
            this.role = role
            if (selected != null) this.selected = selected
        }
    when (AppStyle.current) {
        UiStyle.MIUIX -> {
        if (icon == null) {
            TextButton(
                text = text,
                onClick = onClick,
                modifier = base,
                enabled = enabled,
                minWidth = if (style == InlineActionStyle.Link) 0.dp else 48.dp,
                minHeight = ActionTouch,
                colors = ButtonDefaults.textButtonColors(color = bg, textColor = fg),
                insideMargin = PaddingValues(
                    horizontal = if (style == InlineActionStyle.Link) 8.dp else 12.dp,
                    vertical = 4.dp,
                ),
                textStyle = TextStyle(fontSize = Type.Label, fontWeight = FontWeight.SemiBold),
            )
        } else {
            Button(
                onClick = onClick,
                modifier = base,
                enabled = enabled,
                minWidth = if (style == InlineActionStyle.Link) 0.dp else 48.dp,
                minHeight = ActionTouch,
                colors = ButtonDefaults.buttonColors(color = bg, contentColor = fg),
                insideMargin = PaddingValues(
                    horizontal = if (style == InlineActionStyle.Link) 8.dp else 12.dp,
                    vertical = 4.dp,
                ),
            ) {
                LineIcon(icon, fg, 16.dp)
                Spacer(Modifier.width(4.dp))
                T(text, Type.Label, FontWeight.SemiBold, fg, maxLines = 1)
            }
        }
        return
        }
        UiStyle.COUI -> {
            Row(
                base.clip(Capsule()).background(bg)
                    .then(
                        if (enabled) Modifier.couiPressable(haptic = true, onClick = onClick)
                        else Modifier,
                    )
                    .padding(horizontal = if (style == InlineActionStyle.Link) 6.dp else 12.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
            ) {
                if (icon != null) {
                    LineIcon(icon, fg, 16.dp)
                    Spacer(Modifier.width(4.dp))
                }
                T(text, Type.Label, FontWeight.SemiBold, fg, maxLines = 1)
            }
            return
        }
        UiStyle.GLASS -> Unit
    }
    Row(
        base.clip(Capsule()).background(bg)
            .then(if (enabled) Modifier.editorAction(text, onClick) else Modifier)
            .padding(horizontal = if (style == InlineActionStyle.Link) 6.dp else 12.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        if (icon != null) {
            LineIcon(icon, fg, 16.dp)
            Spacer(Modifier.width(4.dp))
        }
        T(text, Type.Label, FontWeight.SemiBold, fg, maxLines = 1)
    }
}

@Composable
internal fun InlineClearButton(
    label: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onClick: () -> Unit,
) = RowIconButton(
    ic = Ic.Close,
    label = label,
    modifier = modifier,
    enabled = enabled,
    glyphSize = 16.dp,
    onClick = onClick,
)

/** Shared inline glyph action: 40dp touch target, 32dp tonal disc, 20dp glyph. */
@Composable
internal fun RowIconButton(
    ic: Ic,
    label: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    rotateDeg: Float = 0f,
    style: RowIconStyle = RowIconStyle.Neutral,
    glyphSize: Dp = ActionGlyph,
    onClick: () -> Unit,
) {
    val background = if (style == RowIconStyle.PrimarySoft) C.PrimarySoft else C.Tonal
    val glyph = when {
        !enabled -> C.Muted
        style == RowIconStyle.PrimarySoft -> C.Primary
        else -> C.OnSurfaceVar
    }
    val disc: @Composable () -> Unit = {
        Box(
            Modifier.size(ActionVisual).clip(Capsule()).background(background),
            contentAlignment = Alignment.Center,
        ) {
            LineIcon(
                ic,
                glyph,
                glyphSize,
                modifier = if (rotateDeg != 0f) Modifier.rotate(rotateDeg) else Modifier,
            )
        }
    }
    when (AppStyle.current) {
        UiStyle.MIUIX -> IconButton(
            onClick = onClick,
            enabled = enabled,
            modifier = modifier.size(ActionTouch).semantics { contentDescription = label },
        ) { disc() }
        UiStyle.COUI -> Box(
            modifier
                .size(ActionTouch)
                .semantics { contentDescription = label }
                .then(
                    if (enabled) Modifier.couiPressable(haptic = true, onClick = onClick)
                    else Modifier,
                ),
            contentAlignment = Alignment.Center,
        ) { disc() }
        UiStyle.GLASS -> Box(
            modifier
                .size(ActionTouch)
                .then(
                    if (enabled) Modifier.editorAction(label, onClick)
                    else Modifier.semantics { contentDescription = label },
                ),
            contentAlignment = Alignment.Center,
        ) { disc() }
    }
}

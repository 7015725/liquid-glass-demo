package com.flowglass.demo.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.kyant.shapes.Capsule
import top.yukonga.miuix.kmp.basic.IconButton

internal val ActionTouch: Dp = 40.dp
internal val ActionVisual: Dp = 32.dp
internal val ActionGlyph: Dp = 20.dp

internal enum class RowIconStyle { Neutral, PrimarySoft }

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
    if (AppStyle.current == UiStyle.MIUIX) {
        IconButton(
            onClick = onClick,
            enabled = enabled,
            modifier = modifier.size(ActionTouch).semantics { contentDescription = label },
        ) { disc() }
    } else {
        Box(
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

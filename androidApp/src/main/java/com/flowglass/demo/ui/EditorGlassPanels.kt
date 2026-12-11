package com.flowglass.demo.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.backdrops.rememberCombinedBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.shapes.Capsule
import com.kyant.shapes.RoundedRectangle
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.TextButton

@Composable
internal fun EditorGlassPanel(backdrop: Backdrop, title: String, bottom: Boolean, onClose: () -> Unit,
    contentScrollable: Boolean = true,
    maxHeightFraction: Float = 0.78f,
    content: @Composable ColumnScope.() -> Unit) {
    val close by rememberUpdatedState(onClose)
    // Export the panel surface so nested controls can refract the sheet itself, not just the page.
    val panelSurface = rememberLayerBackdrop()
    val pageBackdrop = LocalGlassBackdrop.current
    val nestedBackdrop = if (pageBackdrop != null) {
        rememberCombinedBackdrop(pageBackdrop, panelSurface)
    } else {
        panelSurface
    }
    var entered by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { entered = true }
    val scale by animateFloatAsState(if (entered) 1f else 0.96f, spatial(), label = "panelScale")
    val alpha by animateFloatAsState(if (entered) 1f else 0f, effect(), label = "panelAlpha")
    BoxWithConstraints(Modifier.fillMaxSize().testTag("editor-panel").imePadding()) {
        Box(Modifier.fillMaxSize().background(C.Scrim.copy(alpha = C.Scrim.alpha * alpha))
            .testTag("editor-scrim").semantics {
                role = Role.Button
                contentDescription = "关闭面板"
                onClick { onClose(); true }
            }.pointerInput(Unit) { detectTapGestures { close() } })
        val shape = RoundedRectangle(Corners.Sheet)
        val base = Modifier.align(if (bottom) Alignment.BottomCenter else Alignment.Center)
            .navigationBarsPadding().statusBarsPadding().padding(16.dp).fillMaxWidth()
            .heightIn(max = maxHeight * maxHeightFraction)
            .graphicsLayer { scaleX = scale; scaleY = scale; this.alpha = alpha }
            .testTag("editor-panel-surface")
        val body: @Composable ColumnScope.() -> Unit = {
            SheetTopBar(title, onClose)
            Spacer(Modifier.height(12.dp))
            Column(
                Modifier.fillMaxWidth()
                    .then(
                        if (contentScrollable) Modifier.verticalScroll(rememberScrollState())
                        // The header sits in the same bounded Column; using fillMaxHeight here
                        // would request the panel height again and push the footer past the
                        // rounded edge. Weight takes only the remaining viewport.
                        else Modifier.weight(1f),
                    ),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                content = content,
            )
        }
        if (AppStyle.current == UiStyle.MIUIX) {
            // Flat Miuix panel: opaque card surface, no backdrop recording or shader pass.
            Column(
                base.clip(shape).background(C.Card)
                    .pointerInput(Unit) { detectTapGestures { } }
                    .padding(16.dp),
            ) { body() }
        } else {
            Column(
                base.drawBackdrop(backdrop, shape = { shape }, effects = {
                    glassEffects(GlassTokens.PanelBlur, GlassTokens.PanelLensHeight, GlassTokens.PanelLensAmount)
                }, highlight = { GlassHighlight.Panel }, innerShadow = { glassInnerPanel() },
                    exportedBackdrop = panelSurface,
                    shadow = { sheetShadow(32.dp) }, onDrawSurface = { drawRect(glassFill(C.GlassStrong)) })
                .glassFallbackRim(shape)
                .pointerInput(Unit) { detectTapGestures { } }
                .padding(16.dp),
            ) {
                CompositionLocalProvider(LocalGlassBackdrop provides nestedBackdrop) { body() }
            }
        }
    }
}

@Composable
internal fun EditorPill(text: String, label: String, modifier: Modifier = Modifier, action: () -> Unit) =
    EditorPillStyled(text, label, modifier, primary = false, action = action)

/** The one blue action in a panel footer; use sparingly. */
@Composable
internal fun EditorPrimaryPill(text: String, label: String, modifier: Modifier = Modifier, action: () -> Unit) =
    EditorPillStyled(text, label, modifier, primary = true, action = action)

@Composable
private fun EditorPillStyled(
    text: String,
    label: String,
    modifier: Modifier,
    primary: Boolean,
    action: () -> Unit,
) {
    if (AppStyle.current == UiStyle.MIUIX) {
        TextButton(
            text = text,
            onClick = action,
            modifier = modifier.heightIn(min = 48.dp).semantics { contentDescription = label },
            colors = if (primary) {
                ButtonDefaults.textButtonColorsPrimary(color = C.Primary, textColor = C.OnPrimary)
            } else {
                ButtonDefaults.textButtonColors(color = C.Tonal, textColor = C.OnSurface)
            },
        )
        return
    }
    // Ordinary actions are neutral; blue is reserved for selection and the single primary action.
    Box(modifier.heightIn(min = 48.dp).clip(Capsule()).background(if (primary) C.Primary else C.TonalStrong)
        .editorAction(label, action).padding(horizontal = 18.dp, vertical = 12.dp), contentAlignment = Alignment.Center) {
        T(text, 14.sp, FontWeight.SemiBold, if (primary) C.OnPrimary else C.OnSurface, maxLines = 1)
    }
}

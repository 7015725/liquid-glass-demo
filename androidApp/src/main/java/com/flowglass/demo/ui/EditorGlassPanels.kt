package com.flowglass.demo.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.backdrops.rememberCombinedBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.shapes.Capsule
import com.kyant.shapes.RoundedRectangle
import kotlinx.coroutines.delay
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.TextButton

@Composable
internal fun EditorGlassPanel(
    show: Boolean,
    backdrop: Backdrop,
    title: String,
    bottom: Boolean,
    onClose: () -> Unit,
    contentScrollable: Boolean = true,
    maxHeightFraction: Float = 0.78f,
    content: @Composable ColumnScope.() -> Unit,
) {
    when (AppStyle.current) {
        UiStyle.MIUIX -> {
        val screenHeight = rememberWindowContainerHeightDp()
        val panelMaxHeight = screenHeight * maxHeightFraction
        val body: @Composable ColumnScope.() -> Unit = {
            SheetTopBar(title, onClose)
            Spacer(Modifier.height(12.dp))
            Column(
                Modifier.fillMaxWidth()
                    .then(
                        if (contentScrollable) Modifier.verticalScroll(rememberScrollState())
                        else Modifier.weight(1f),
                    ),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                content = content,
            )
        }
        if (bottom) {
            top.yukonga.miuix.kmp.window.WindowBottomSheet(
                show = show,
                title = null,
                backgroundColor = C.Card,
                enableWindowDim = true,
                cornerRadius = Corners.Sheet,
                onDismissRequest = onClose,
                enableNestedScroll = false,
                defaultWindowInsetsPadding = true,
            ) {
                Box(Modifier.fillMaxWidth().testTag("editor-panel")) {
                    Column(
                        Modifier.fillMaxWidth().heightIn(max = panelMaxHeight)
                            .testTag("editor-panel-surface")
                            .padding(horizontal = 16.dp).padding(bottom = 16.dp),
                    ) { body() }
                }
            }
        } else {
            AppDialog(show = show, onDismissRequest = onClose) {
                Box(
                    Modifier.fillMaxWidth().testTag("editor-panel").padding(horizontal = 24.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(
                        Modifier.fillMaxWidth().heightIn(max = panelMaxHeight)
                            .testTag("editor-panel-surface")
                            .clip(RoundedRectangle(Corners.Sheet)).background(C.Card).padding(16.dp),
                    ) { body() }
                }
            }
        }
        return
        }
        UiStyle.COUI -> {
            val close by rememberUpdatedState(onClose)
            val motionOk = rememberMotionEnabled()
            var mounted by remember { mutableStateOf(show) }
            val progress = remember { Animatable(0f) }
            LaunchedEffect(show) {
                if (show) {
                    mounted = true
                    progress.animateTo(
                        1f,
                        if (motionOk) CouiMotionTokens.menuOpenScale() else tween(0),
                    )
                } else if (mounted) {
                    progress.animateTo(
                        0f,
                        if (motionOk) CouiMotionTokens.menuCloseScale() else tween(0),
                    )
                    mounted = false
                }
            }
            if (!mounted) return
            BoxWithConstraints(Modifier.fillMaxSize().testTag("editor-panel").imePadding()) {
                Box(
                    Modifier.fillMaxSize()
                        .background(C.Scrim.copy(alpha = C.Scrim.alpha * progress.value.coerceIn(0f, 1f)))
                        .testTag("editor-scrim")
                        .semantics {
                            role = Role.Button
                            contentDescription = "关闭面板"
                            onClick { onClose(); true }
                        }
                        .pointerInput(Unit) { detectTapGestures { close() } },
                )
                val shape = RoundedRectangle(Corners.Sheet)
                Column(
                    Modifier.align(if (bottom) Alignment.BottomCenter else Alignment.Center)
                        .navigationBarsPadding().statusBarsPadding().padding(16.dp).fillMaxWidth()
                        .heightIn(max = maxHeight * maxHeightFraction)
                        .graphicsLayer {
                            val p = progress.value.coerceIn(0f, 1f)
                            alpha = p
                            val s = 0.94f + 0.06f * p
                            scaleX = s
                            scaleY = s
                            translationY = if (bottom) (1f - p) * 48.dp.toPx() else 0f
                        }
                        .testTag("editor-panel-surface")
                        .clip(shape)
                        .background(C.Card)
                        .border(1.dp, CouiChromeTokens.hairline(C.dark), shape)
                        .pointerInput(Unit) { detectTapGestures { } }
                        .padding(16.dp),
                ) {
                    SheetTopBar(title, onClose)
                    Spacer(Modifier.height(12.dp))
                    Column(
                        Modifier.fillMaxWidth()
                            .then(
                                if (contentScrollable) Modifier.verticalScroll(rememberScrollState())
                                else Modifier.weight(1f),
                            ),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        content = content,
                    )
                }
            }
            return
        }
        UiStyle.GLASS -> Unit
    }

    val close by rememberUpdatedState(onClose)
    // Export the panel surface so nested controls can refract the sheet itself, not just the page.
    val panelSurface = rememberLayerBackdrop()
    val pageBackdrop = LocalGlassBackdrop.current
    val nestedBackdrop = if (pageBackdrop != null) {
        rememberCombinedBackdrop(pageBackdrop, panelSurface)
    } else {
        panelSurface
    }
    var visible by remember { mutableStateOf(show) }
    LaunchedEffect(show) {
        if (show) {
            visible = true
        } else if (visible) {
            kotlinx.coroutines.delay(MotionTokens.GlassDialogExitMs.toLong())
            visible = false
        }
    }
    if (!visible) return
    val progress by animateFloatAsState(
        targetValue = if (show) 1f else 0f,
        animationSpec = tween(durationMillis = MotionTokens.GlassDialogExitMs),
        label = "panel",
    )
    BoxWithConstraints(Modifier.fillMaxSize().testTag("editor-panel").imePadding()) {
        Box(Modifier.fillMaxSize().background(C.Scrim.copy(alpha = C.Scrim.alpha * progress))
            .testTag("editor-scrim").semantics {
                role = Role.Button
                contentDescription = "关闭面板"
                onClick { onClose(); true }
            }.pointerInput(Unit) { detectTapGestures { close() } })
        val shape = RoundedRectangle(Corners.Sheet)
        val base = Modifier.align(if (bottom) Alignment.BottomCenter else Alignment.Center)
            .navigationBarsPadding().statusBarsPadding().padding(16.dp).fillMaxWidth()
            .heightIn(max = maxHeight * maxHeightFraction)
            .graphicsLayer {
                val scale = MotionTokens.GlassPanelStartScale + (1f - MotionTokens.GlassPanelStartScale) * progress
                scaleX = scale; scaleY = scale; alpha = progress
            }
            .testTag("editor-panel-surface")
        val body: @Composable ColumnScope.() -> Unit = {
            SheetTopBar(title, onClose)
            Spacer(Modifier.height(12.dp))
            Column(
                Modifier.fillMaxWidth()
                    .then(
                        if (contentScrollable) Modifier.verticalScroll(rememberScrollState())
                        // Weight takes only the remaining viewport instead of requesting the panel height again.
                        else Modifier.weight(1f),
                    ),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                content = content,
            )
        }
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

@Composable
internal fun EditorPill(
    text: String,
    label: String,
    modifier: Modifier = Modifier,
    icon: Ic? = null,
    enabled: Boolean = true,
    danger: Boolean = false,
    action: () -> Unit,
) = EditorPillStyled(text, label, modifier, primary = false, icon = icon, danger = danger, enabled = enabled, action = action)

/** The one blue action in a panel footer; use sparingly. */
@Composable
internal fun EditorPrimaryPill(
    text: String,
    label: String,
    modifier: Modifier = Modifier,
    icon: Ic? = null,
    danger: Boolean = false,
    enabled: Boolean = true,
    action: () -> Unit,
) = EditorPillStyled(
    text, label, modifier, primary = true, icon = icon, danger = danger, enabled = enabled, action = action,
)

/** Every list "add" affordance uses Ic.Plus; never write "+" or "＋" into the label text. */
@Composable
internal fun EditorAddButton(
    text: String,
    label: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    action: () -> Unit,
) = EditorPillStyled(
    text, label, modifier, primary = false, icon = Ic.Plus, enabled = enabled, action = action,
)

@Composable
private fun EditorPillStyled(
    text: String,
    label: String,
    modifier: Modifier,
    primary: Boolean,
    icon: Ic? = null,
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
    val glassBackground = when {
        !enabled -> C.Tonal
        danger -> C.Bad
        primary -> C.Primary
        else -> C.TonalStrong
    }
    when (AppStyle.current) {
        UiStyle.MIUIX -> {
            Button(
                onClick = action,
                enabled = enabled,
                modifier = modifier.heightIn(min = 48.dp).semantics { contentDescription = label },
                colors = ButtonDefaults.buttonColors(color = background, contentColor = foreground),
                insideMargin = PaddingValues(horizontal = 18.dp, vertical = 8.dp),
            ) {
                if (icon != null) {
                    LineIcon(icon, foreground, ActionGlyph)
                    Spacer(Modifier.width(8.dp))
                }
                T(text, Type.BodySm, FontWeight.SemiBold, foreground, maxLines = 1)
            }
            return
        }
        UiStyle.COUI -> {
            CouiPillButton(
                text = text,
                label = label,
                modifier = modifier,
                icon = icon,
                primary = primary,
                danger = danger,
                enabled = enabled,
                action = action,
            )
            return
        }
        UiStyle.GLASS -> Unit
    }
    Row(
        modifier.heightIn(min = 48.dp).clip(Capsule()).background(glassBackground)
            .then(
                if (enabled) Modifier.editorAction(label, action)
                else Modifier.semantics { contentDescription = label },
            )
            .padding(horizontal = 18.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
    ) {
        if (icon != null) LineIcon(icon, foreground, ActionGlyph)
        T(text, Type.BodySm, FontWeight.SemiBold, foreground, maxLines = 1)
    }
}

package com.flowglass.demo.ui

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.kyant.shapes.Capsule

/**
 * Shared empty state: an icon tile, a short title and one line of guidance. Used wherever a
 * list can legitimately have nothing to show so the screen never looks broken or unfinished.
 */
@Composable
fun EmptyState(
    ic: Ic,
    title: String,
    hint: String,
    modifier: Modifier = Modifier,
    actionLabel: String? = null,
    actionTag: String? = null,
    onAction: (() -> Unit)? = null,
) {
    Column(
        modifier.fillMaxWidth().padding(vertical = 24.dp, horizontal = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            Modifier.size(54.dp).clip(Capsule()).background(C.Tonal),
            contentAlignment = Alignment.Center,
        ) { LineIcon(ic, C.OnSurfaceVar, 24.dp) }
        T(title, Type.Body, FontWeight.SemiBold, C.OnSurface, textAlign = TextAlign.Center)
        T(hint, Type.Label, color = C.OnSurfaceVar, textAlign = TextAlign.Center, lineHeight = LineHeight.BodySm)
        if (actionLabel != null && onAction != null) {
            Spacer(Modifier.height(2.dp))
            Box(
                Modifier.height(44.dp)
                    .clip(Capsule()).background(C.Primary)
                    .then(if (actionTag != null) Modifier.testTag(actionTag) else Modifier)
                    .editorAction(actionLabel) { onAction() }
                    .padding(horizontal = 24.dp),
                contentAlignment = Alignment.Center,
            ) { T(actionLabel, Type.BodySm, FontWeight.SemiBold, C.OnPrimary) }
        }
    }
}

/** Small capsule used for tiers, "即将支持" and other table-stakes metadata. */
@Composable
fun BadgePill(text: String, fg: androidx.compose.ui.graphics.Color, bg: androidx.compose.ui.graphics.Color) {
    Box(
        Modifier.clip(Capsule()).background(bg).padding(horizontal = 10.dp, vertical = 4.dp),
        contentAlignment = Alignment.Center,
    ) { T(text, Type.Caption, FontWeight.Medium, fg) }
}

/**
 * First-frame state: local storage is read on the IO dispatcher, so the very first composition
 * shows this instead of a bare text line.
 */
@Composable
fun LoadingScreen() {
    val motionOk = rememberMotionEnabled()
    val pulse = rememberInfiniteTransition(label = "loading")
    val scale by if (motionOk) {
        pulse.animateFloat(
            0.94f, 1.04f,
            infiniteRepeatable(tween(MotionTokens.LoadingPulseMs), RepeatMode.Reverse),
            label = "pulse",
        )
    } else {
        remember { mutableFloatStateOf(1f) }
    }
    Box(Modifier.fillMaxSize().background(C.Bg).testTag("app-loading"), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Box(
                Modifier.size(88.dp).graphicsLayer { scaleX = scale; scaleY = scale }
                    .clip(PolygonShape(M3EShapes.Clover4)).background(C.PrimarySoft),
                contentAlignment = Alignment.Center,
            ) { LineIcon(Ic.Bolt, C.Primary, 24.dp) }
            Spacer(Modifier.height(18.dp))
            T("流光自动化", Type.Title, FontWeight.Bold)
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Spinner(C.Primary, 16.dp)
                Spacer(Modifier.width(8.dp))
                T("正在读取本地指令…", Type.Label, color = C.Muted)
            }
            Spacer(Modifier.height(6.dp))
            T("首次打开需要解析已保存的指令", Type.Caption, color = C.Muted)
        }
    }
}

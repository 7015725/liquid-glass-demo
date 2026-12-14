package com.flowglass.demo.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.flowglass.demo.system.SysTick
import com.flowglass.demo.system.SystemHookSettings
import com.flowglass.engine.ParamOption
import com.flowglass.engine.ParamSpec
import com.flowglass.engine.ParameterCodec
import com.kyant.shapes.Capsule
import com.kyant.shapes.RoundedRectangle
import kotlin.math.roundToInt

/** Lightweight test seam so Robolectric tests can verify exact real-screen preview triggers. */
internal object EdgeGesturePreviewTestHooks {
    @Volatile
    var onPreview: ((EdgeGesturePreviewSpec) -> Unit)? = null
}

/**
 * Adapts `trigger.edge_gesture`'s `segment` options to the currently selected edge axis:
 * - left / right -> 整条边 / 上 / 中 / 下
 * - top / bottom -> 整条边 / 左 / 中 / 右
 * - any -> 整条边 / 上/左 / 中 / 下/右
 */
internal fun edgeSegmentSpecForUi(spec: ParamSpec, edgeField: String?): ParamSpec {
    if (spec.key != "segment") return spec
    val edge = edgeField.orEmpty().trim()
    return spec.copy(
        options = spec.options.map { option ->
            val dynamicLabel = ParameterCodec.edgeSegmentLabel(edge, option.value)
            val allAliases = (option.aliases + option.label).distinct().filterNot { it == dynamicLabel }
            ParamOption(value = option.value, label = dynamicLabel, aliases = allAliases)
        },
    )
}

/**
 * Re-normalizes the draft's `segment` field onto the newly selected edge axis label when `edge`
 * changes (e.g. switching from 右侧 + 下 to 顶部 keeps `end` and updates display to 右).
 */
internal fun normalizeEdgeGestureDraftFields(
    fields: Map<String, String>,
    changedKey: String,
): Map<String, String> {
    if (changedKey != "edge") return fields
    val rawSegment = fields["segment"].orEmpty().trim()
    val canonicalSegment = when (EdgeGesturePreviewSpec.fromFields(fields).segment) {
        EdgePreviewSegment.START -> "start"
        EdgePreviewSegment.MIDDLE -> "middle"
        EdgePreviewSegment.END -> "end"
        EdgePreviewSegment.ANY -> "any"
    }
    if (rawSegment.isEmpty()) return fields
    val nextLabel = ParameterCodec.edgeSegmentLabel(fields["edge"].orEmpty(), canonicalSegment)
    return fields + ("segment" to nextLabel)
}

internal class EdgeGesturePreviewDispatcher(
    private val controller: EdgeHintController,
    val thicknessFraction: Float,
    val activeLengthFraction: Float,
    private val primaryArgb: Int,
    private val badArgb: Int,
    private val referenceArgb: Int,
    private val warnArgb: Int,
    private val haloArgb: Int,
    private val dotCoreArgb: Int,
) {
    val canPreview: Boolean get() = controller.canPreview()
    val thicknessPercent: Int get() = (thicknessFraction * 100f).roundToInt()
    val activeLengthPercent: Int get() = (activeLengthFraction * 100f).roundToInt()

    fun specOf(fields: Map<String, String>): EdgeGesturePreviewSpec = EdgeGesturePreviewSpec.fromFields(
        fields = fields,
        thicknessFraction = thicknessFraction,
        activeLengthFraction = activeLengthFraction,
    )

    fun show(fields: Map<String, String>) {
        val spec = specOf(fields)
        EdgeGesturePreviewTestHooks.onPreview?.invoke(spec)
        if (!controller.canPreview()) return
        val activeArgb = if (spec.intercept) badArgb else primaryArgb
        controller.showSpec(
            spec = spec,
            colors = EdgeHintThemeColors(
                activeColor = activeArgb,
                referenceColor = referenceArgb,
                outwardColor = warnArgb,
                haloColor = haloArgb,
                dotCoreColor = dotCoreArgb,
            ),
        )
    }

    fun detach() = controller.detach()
}

@Composable
internal fun rememberEdgeGesturePreviewDispatcher(): EdgeGesturePreviewDispatcher {
    val ctx = LocalContext.current
    val tick = SysTick.tick
    val controller = remember(ctx) { EdgeHintController(ctx) }
    DisposableEffect(controller) { onDispose { controller.detach() } }
    val thickness = remember(ctx, tick) { SystemHookSettings.gestureThickness(ctx) }
    val activeLength = remember(ctx, tick) { SystemHookSettings.gestureActiveLength(ctx) }
    val primaryArgb = C.Primary.toArgb()
    val badArgb = C.Bad.toArgb()
    val referenceArgb = C.OnSurfaceVar.toArgb()
    val warnArgb = C.WarnText.toArgb()
    val haloArgb = C.Bg.toArgb()
    val dotCoreArgb = C.OnPrimary.toArgb()
    return remember(
        controller,
        tick,
        thickness,
        activeLength,
        primaryArgb,
        badArgb,
        referenceArgb,
        warnArgb,
        haloArgb,
        dotCoreArgb,
    ) {
        EdgeGesturePreviewDispatcher(
            controller = controller,
            thicknessFraction = thickness,
            activeLengthFraction = activeLength,
            primaryArgb = primaryArgb,
            badArgb = badArgb,
            referenceArgb = referenceArgb,
            warnArgb = warnArgb,
            haloArgb = haloArgb,
            dotCoreArgb = dotCoreArgb,
        )
    }
}

/**
 * Lightweight inline status/permission strip for real-screen edge highlight preview.
 * Keeps the parameter page flat and clean without any embedded mockup phone card.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun EdgeGesturePreviewStrip(
    fields: Map<String, String>,
    dispatcher: EdgeGesturePreviewDispatcher,
    onAuthorization: (Int) -> Unit,
) {
    val spec = remember(fields, dispatcher.thicknessFraction, dispatcher.activeLengthFraction) {
        dispatcher.specOf(fields)
    }
    val warning = remember(spec) { EdgeGesturePreviewCopy.warning(spec) }

    Column(
        Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (dispatcher.canPreview) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                T(
                    text = "点选下方边缘、位置或方向会在当前屏幕边缘高亮预览（全局宽 ${dispatcher.thicknessPercent}% · 长 ${dispatcher.activeLengthPercent}%）。",
                    size = Type.Caption,
                    color = C.OnSurfaceVar,
                    lineHeight = LineHeight.Label,
                    modifier = Modifier.weight(1f),
                )
                Box(
                    Modifier
                        .clip(Capsule())
                        .background(C.Tonal)
                        .pressable(0.95f) { dispatcher.show(fields) }
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                        .testTag("edge-gesture-replay-preview"),
                ) {
                    T("预览位置", Type.Caption, FontWeight.Medium, C.OnSurface, maxLines = 1)
                }
            }
        } else {
            FlowRow(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedRectangle(Corners.Md))
                    .background(C.Tonal)
                    .padding(12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                T(
                    text = "开启「悬浮窗」或「无障碍服务」后，点选边缘、位置或方向将在当前屏幕边缘实时高亮预览。",
                    size = Type.Caption,
                    color = C.OnSurfaceVar,
                    lineHeight = LineHeight.Label,
                )
                Box(
                    Modifier
                        .clip(Capsule())
                        .background(C.Primary)
                        .pressable { onAuthorization(SettingsPage.Permissions) }
                        .padding(horizontal = 12.dp, vertical = 7.dp),
                ) {
                    T("去授权", Type.Caption, FontWeight.SemiBold, C.OnPrimary, maxLines = 1)
                }
            }
        }

        warning?.let { warn ->
            T(
                text = warn,
                size = Type.Caption,
                color = C.WarnText,
                lineHeight = LineHeight.Caption,
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedRectangle(Corners.Md))
                    .background(C.WarnSoft)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
            )
        }
    }
}

package com.flowglass.demo.system.exec

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.provider.Settings
import android.view.Gravity
import android.view.WindowManager
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.flowglass.demo.system.FlowAccessibilityService
import com.flowglass.demo.system.PickedNodeInfo
import com.flowglass.demo.system.Root
import com.flowglass.demo.ui.AppStyle
import com.flowglass.demo.ui.C
import com.flowglass.demo.ui.Corners
import com.flowglass.demo.ui.Type
import com.flowglass.demo.ui.UiStyle
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import kotlin.math.roundToInt

internal data class PickedPoint(
    val pixelX: Int,
    val pixelY: Int,
    val ratioX: String,
    val ratioY: String,
    val useRatio: Boolean,
) {
    val xText: String get() = if (useRatio) ratioX else pixelX.toString()
    val yText: String get() = if (useRatio) ratioY else pixelY.toString()
}

internal data class PickedSwipe(
    val startX: String,
    val startY: String,
    val endX: String,
    val endY: String,
    val durationMs: Long,
)

internal data class PickedColor(
    val pixelX: Int,
    val pixelY: Int,
    val hex: String,
) {
    val pointSpec: String get() = "$pixelX,$pixelY:$hex"
}

/**
 * Interactive floating pickers backed by [OverlayHost] and [FlowAccessibilityService] so users
 * can visually pick coordinates, swipes, accessibility nodes, screen colors, and live activities
 * instead of typing raw pixels or IDs by hand.
 */
internal object ScreenPickerOverlay {

    /** Wait on a small non-blocking top bar until user switches to target screen and taps Capture. */
    private suspend fun waitForReadyBar(context: Context, prompt: String, actionLabel: String): Boolean {
        val deferred = CompletableDeferred<Boolean>()
        val host = withContext(Dispatchers.Main.immediate) {
            OverlayHost(
                context = context.applicationContext,
                width = WindowManager.LayoutParams.WRAP_CONTENT,
                height = WindowManager.LayoutParams.WRAP_CONTENT,
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL,
                flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                yOffset = 96,
            ) { dismiss ->
                PickerFloatingBar(
                    title = prompt,
                    actionLabel = actionLabel,
                    onAction = {
                        deferred.complete(true)
                        dismiss()
                    },
                    onCancel = {
                        deferred.complete(false)
                        dismiss()
                    },
                )
            }.also { it.show() }
        }
        return try {
            deferred.await()
        } finally {
            withContext(NonCancellable + Dispatchers.Main.immediate) { host.hide() }
        }
    }

    suspend fun pickPoint(context: Context): PickedPoint? {
        val app = context.applicationContext
        if (!Settings.canDrawOverlays(app)) return null
        if (!waitForReadyBar(app, "切到目标界面后点击「开始取点」", "开始取点")) return null
        delay(180)
        val (screenW, screenH) = com.flowglass.demo.system.DisplayWindowCompat.fullScreenBoundsPx(app)
        val deferred = CompletableDeferred<PickedPoint?>()
        val host = withContext(Dispatchers.Main.immediate) {
            OverlayHost(
                context = app,
                width = WindowManager.LayoutParams.MATCH_PARENT,
                height = WindowManager.LayoutParams.MATCH_PARENT,
                gravity = Gravity.TOP or Gravity.START,
                flags = WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                fullScreenBounds = true,
            ) { dismiss ->
                PointPickerSurface(
                    screenW = screenW,
                    screenH = screenH,
                    onConfirm = { picked ->
                        deferred.complete(picked)
                        dismiss()
                    },
                    onCancel = {
                        deferred.complete(null)
                        dismiss()
                    },
                )
            }.also { it.show() }
        }
        return try {
            deferred.await()
        } finally {
            withContext(NonCancellable + Dispatchers.Main.immediate) { host.hide() }
        }
    }

    suspend fun pickSwipe(context: Context): PickedSwipe? {
        val app = context.applicationContext
        if (!Settings.canDrawOverlays(app)) return null
        if (!waitForReadyBar(app, "切到目标界面后点击「录制滑动」", "录制滑动")) return null
        delay(180)
        val (screenW, screenH) = com.flowglass.demo.system.DisplayWindowCompat.fullScreenBoundsPx(app)
        val deferred = CompletableDeferred<PickedSwipe?>()
        val host = withContext(Dispatchers.Main.immediate) {
            OverlayHost(
                context = app,
                width = WindowManager.LayoutParams.MATCH_PARENT,
                height = WindowManager.LayoutParams.MATCH_PARENT,
                gravity = Gravity.TOP or Gravity.START,
                flags = WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                fullScreenBounds = true,
            ) { dismiss ->
                SwipePickerSurface(
                    screenW = screenW,
                    screenH = screenH,
                    onConfirm = { picked ->
                        deferred.complete(picked)
                        dismiss()
                    },
                    onCancel = {
                        deferred.complete(null)
                        dismiss()
                    },
                )
            }.also { it.show() }
        }
        return try {
            deferred.await()
        } finally {
            withContext(NonCancellable + Dispatchers.Main.immediate) { host.hide() }
        }
    }

    suspend fun pickNode(context: Context): PickedNodeInfo? {
        val app = context.applicationContext
        if (!Settings.canDrawOverlays(app)) return null
        if (FlowAccessibilityService.instance == null) return null
        if (!waitForReadyBar(app, "切到目标界面后点击「捕获控件」", "捕获控件")) return null
        delay(220)
        val nodes = withContext(Dispatchers.IO) {
            FlowAccessibilityService.instance?.snapshotVisibleNodes().orEmpty()
        }
        if (nodes.isEmpty()) return null
        val deferred = CompletableDeferred<PickedNodeInfo?>()
        val host = withContext(Dispatchers.Main.immediate) {
            OverlayHost(
                context = app,
                width = WindowManager.LayoutParams.MATCH_PARENT,
                height = WindowManager.LayoutParams.MATCH_PARENT,
                gravity = Gravity.TOP or Gravity.START,
                flags = WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                fullScreenBounds = true,
            ) { dismiss ->
                NodePickerSurface(
                    nodes = nodes,
                    onConfirm = { node ->
                        deferred.complete(node)
                        dismiss()
                    },
                    onCancel = {
                        deferred.complete(null)
                        dismiss()
                    },
                )
            }.also { it.show() }
        }
        return try {
            deferred.await()
        } finally {
            withContext(NonCancellable + Dispatchers.Main.immediate) { host.hide() }
        }
    }

    suspend fun pickColorPoint(context: Context): PickedColor? {
        val app = context.applicationContext
        if (!Settings.canDrawOverlays(app)) return null
        if (!waitForReadyBar(app, "切到目标画面后点击「截屏取色」", "截屏取色")) return null
        delay(240)
        val bitmap = captureScreenBitmap(app) ?: return null
        val deferred = CompletableDeferred<PickedColor?>()
        val host = withContext(Dispatchers.Main.immediate) {
            OverlayHost(
                context = app,
                width = WindowManager.LayoutParams.MATCH_PARENT,
                height = WindowManager.LayoutParams.MATCH_PARENT,
                gravity = Gravity.TOP or Gravity.START,
                flags = WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                fullScreenBounds = true,
            ) { dismiss ->
                ColorPickerSurface(
                    bitmap = bitmap,
                    onConfirm = { picked ->
                        deferred.complete(picked)
                        dismiss()
                    },
                    onCancel = {
                        deferred.complete(null)
                        dismiss()
                    },
                )
            }.also { it.show() }
        }
        return try {
            deferred.await()
        } finally {
            withContext(NonCancellable + Dispatchers.Main.immediate) { host.hide() }
            runCatching { bitmap.recycle() }
        }
    }

    suspend fun pickActivity(context: Context): Pair<String, String>? {
        val app = context.applicationContext
        if (!Settings.canDrawOverlays(app)) return null
        if (FlowAccessibilityService.instance == null) return null
        if (!waitForReadyBar(app, "打开目标页面后点击「捕获当前页」", "捕获当前页")) return null
        delay(120)
        val a11y = FlowAccessibilityService.instance ?: return null
        val snap = a11y.currentActivitySnapshot()
        if (snap != null && snap.first.isNotBlank()) return snap
        val pkg = a11y.currentForegroundPackage()?.takeIf { it.isNotBlank() } ?: return null
        return pkg to ""
    }

    private suspend fun captureScreenBitmap(context: Context): Bitmap? = withContext(Dispatchers.IO) {
        FlowAccessibilityService.instance?.captureFullBitmap()?.let { return@withContext it }
        val root = runCatching { Root.check(request = false) }.getOrNull()?.takeIf { it.granted }
            ?: return@withContext null
        val fast = com.flowglass.demo.system.privileged.PrivilegedDaemons.captureScreen(
            root = root,
            format = com.flowglass.demo.system.privileged.CaptureFormat.PNG,
            timeoutMs = 6_000L,
        )
        if (fast is com.flowglass.demo.system.privileged.PrivilegedResult.Ok && fast.value.bytes.isNotEmpty()) {
            BitmapFactory.decodeByteArray(fast.value.bytes, 0, fast.value.bytes.size)?.let { return@withContext it }
        }
        val tmp = File(context.cacheDir, "picker-cap-${System.currentTimeMillis()}.png")
        try {
            val res = RootSessions.run(root, "screencap -p '${tmp.absolutePath}'", timeoutMs = 8_000)
            if (res.exitCode == 0 && tmp.exists()) BitmapFactory.decodeFile(tmp.absolutePath) else null
        } finally {
            runCatching { tmp.delete() }
        }
    }
}

@Composable
private fun PickerFloatingBar(
    title: String,
    actionLabel: String,
    onAction: () -> Unit,
    onCancel: () -> Unit,
) {
    val bg = if (AppStyle.current.usesGlassBackdrop) C.GlassStrong else C.Card
    val shape = RoundedCornerShape(Corners.Card)
    Row(
        modifier = Modifier
            .padding(horizontal = 12.dp)
            .clip(shape)
            .background(bg)
            .border(1.dp, C.Divider, shape)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        BasicText(
            text = title,
            style = TextStyle(color = C.OnSurface, fontSize = Type.Caption, fontWeight = FontWeight.Medium),
        )
        Box(
            modifier = Modifier
                .clip(CircleShape)
                .background(C.Primary)
                .clickable(onClick = onAction)
                .padding(horizontal = 12.dp, vertical = 6.dp),
        ) {
            BasicText(
                text = actionLabel,
                style = TextStyle(color = C.OnPrimary, fontSize = Type.Caption, fontWeight = FontWeight.SemiBold),
            )
        }
        Box(
            modifier = Modifier
                .clip(CircleShape)
                .background(C.Tonal)
                .clickable(onClick = onCancel)
                .padding(horizontal = 10.dp, vertical = 6.dp),
        ) {
            BasicText(
                text = "取消",
                style = TextStyle(color = C.OnSurfaceVar, fontSize = Type.Caption, fontWeight = FontWeight.Medium),
            )
        }
    }
}

@Composable
private fun PointPickerSurface(
    screenW: Int,
    screenH: Int,
    onConfirm: (PickedPoint) -> Unit,
    onCancel: () -> Unit,
) {
    var point by remember { mutableStateOf<Offset?>(null) }
    var useRatio by remember { mutableStateOf(true) }
    val accent = C.Primary
    val scrim = C.ScrimSubtle

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(scrim)
            .pointerInput(Unit) {
                detectTapGestures { offset -> point = offset }
            },
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val p = point ?: return@Canvas
            drawLine(accent, Offset(p.x, 0f), Offset(p.x, size.height), strokeWidth = 2f)
            drawLine(accent, Offset(0f, p.y), Offset(size.width, p.y), strokeWidth = 2f)
            drawCircle(accent, radius = 20f, center = p, style = Stroke(width = 4f))
            drawCircle(accent, radius = 5f, center = p)
        }
        PickerBottomControls(
            modifier = Modifier.align(Alignment.BottomCenter),
            headline = point?.let { p ->
                val rx = String.format(Locale.US, "%.3f", (p.x / screenW.coerceAtLeast(1)).coerceIn(0f, 1f))
                val ry = String.format(Locale.US, "%.3f", (p.y / screenH.coerceAtLeast(1)).coerceIn(0f, 1f))
                if (useRatio) "比例坐标：($rx, $ry)  ·  像素 (${p.x.roundToInt()}, ${p.y.roundToInt()})"
                else "像素坐标：(${p.x.roundToInt()}, ${p.y.roundToInt()})  ·  比例 ($rx, $ry)"
            } ?: "点击屏幕任意位置选取坐标",
            secondaryLabel = if (useRatio) "切为像素" else "切为比例",
            onSecondary = { useRatio = !useRatio },
            confirmEnabled = point != null,
            onConfirm = {
                val p = point ?: return@PickerBottomControls
                val rx = String.format(Locale.US, "%.3f", (p.x / screenW.coerceAtLeast(1)).coerceIn(0f, 1f))
                val ry = String.format(Locale.US, "%.3f", (p.y / screenH.coerceAtLeast(1)).coerceIn(0f, 1f))
                onConfirm(PickedPoint(p.x.roundToInt(), p.y.roundToInt(), rx, ry, useRatio))
            },
            onCancel = onCancel,
        )
    }
}

@Composable
private fun SwipePickerSurface(
    screenW: Int,
    screenH: Int,
    onConfirm: (PickedSwipe) -> Unit,
    onCancel: () -> Unit,
) {
    var start by remember { mutableStateOf<Offset?>(null) }
    var end by remember { mutableStateOf<Offset?>(null) }
    var durationMs by remember { mutableLongStateOf(300L) }
    val accent = C.Primary
    val scrim = C.ScrimSubtle

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(scrim)
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    val t0 = android.os.SystemClock.elapsedRealtime()
                    start = down.position
                    end = down.position
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull() ?: break
                        end = change.position
                        if (!change.pressed) {
                            durationMs = (android.os.SystemClock.elapsedRealtime() - t0).coerceIn(100L, 3_000L)
                            break
                        }
                    }
                }
            },
    ) {
        Canvas(Modifier.fillMaxSize()) {
            val s = start
            val e = end
            if (s != null && e != null) {
                drawLine(accent, s, e, strokeWidth = 6f)
                drawCircle(accent, radius = 14f, center = s)
                drawCircle(accent, radius = 18f, center = e, style = Stroke(width = 5f))
            }
        }
        PickerBottomControls(
            modifier = Modifier.align(Alignment.BottomCenter),
            headline = if (start != null && end != null) {
                "已录制滑动（约 ${durationMs}ms），将自动填入比例坐标"
            } else {
                "在屏幕上按住并拖动，录制起止滑动轨迹"
            },
            confirmEnabled = start != null && end != null,
            onConfirm = {
                val s = start ?: return@PickerBottomControls
                val e = end ?: return@PickerBottomControls
                val sw = screenW.coerceAtLeast(1).toFloat()
                val sh = screenH.coerceAtLeast(1).toFloat()
                onConfirm(
                    PickedSwipe(
                        startX = String.format(Locale.US, "%.3f", (s.x / sw).coerceIn(0f, 1f)),
                        startY = String.format(Locale.US, "%.3f", (s.y / sh).coerceIn(0f, 1f)),
                        endX = String.format(Locale.US, "%.3f", (e.x / sw).coerceIn(0f, 1f)),
                        endY = String.format(Locale.US, "%.3f", (e.y / sh).coerceIn(0f, 1f)),
                        durationMs = durationMs,
                    ),
                )
            },
            onCancel = onCancel,
        )
    }
}

@Composable
private fun NodePickerSurface(
    nodes: List<PickedNodeInfo>,
    onConfirm: (PickedNodeInfo) -> Unit,
    onCancel: () -> Unit,
) {
    var selected by remember { mutableStateOf<PickedNodeInfo?>(null) }
    val primary = C.Primary
    val muted = C.OnSurfaceVar.copy(alpha = 0.45f)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(C.ScrimSubtle)
            .pointerInput(nodes) {
                detectTapGestures { offset ->
                    val x = offset.x.roundToInt()
                    val y = offset.y.roundToInt()
                    // Pick the smallest bounding box containing the tapped point.
                    selected = nodes
                        .filter { x in it.left..it.right && y in it.top..it.bottom }
                        .minByOrNull { (it.right - it.left).toLong() * (it.bottom - it.top).toLong() }
                }
            },
    ) {
        Canvas(Modifier.fillMaxSize()) {
            for (n in nodes) {
                val isSel = n == selected
                drawRect(
                    color = if (isSel) primary else muted,
                    topLeft = Offset(n.left.toFloat(), n.top.toFloat()),
                    size = Size((n.right - n.left).toFloat(), (n.bottom - n.top).toFloat()),
                    style = Stroke(width = if (isSel) 5f else 1.5f),
                )
            }
        }
        PickerBottomControls(
            modifier = Modifier.align(Alignment.BottomCenter),
            headline = selected?.let { n ->
                buildString {
                    if (n.text.isNotEmpty()) append("文本：${n.text.take(28)}  ")
                    if (n.viewId.isNotEmpty()) append("ID：${n.viewId.substringAfterLast('/')}")
                    if (isEmpty() && n.contentDesc.isNotEmpty()) append("描述：${n.contentDesc.take(28)}")
                    if (isEmpty()) append("已选控件（${n.packageName}）")
                }
            } ?: "已捕获 ${nodes.size} 个可见控件，点选目标框体",
            confirmEnabled = selected != null,
            onConfirm = { selected?.let(onConfirm) },
            onCancel = onCancel,
        )
    }
}

@Composable
private fun ColorPickerSurface(
    bitmap: Bitmap,
    onConfirm: (PickedColor) -> Unit,
    onCancel: () -> Unit,
) {
    var picked by remember { mutableStateOf<PickedColor?>(null) }
    var tapPos by remember { mutableStateOf<Offset?>(null) }
    val accent = C.Primary

    Box(
        modifier = Modifier
            .fillMaxSize()
            .pointerInput(bitmap) {
                detectTapGestures { offset ->
                    tapPos = offset
                    val px = ((offset.x / size.width.coerceAtLeast(1)) * bitmap.width)
                        .roundToInt().coerceIn(0, bitmap.width - 1)
                    val py = ((offset.y / size.height.coerceAtLeast(1)) * bitmap.height)
                        .roundToInt().coerceIn(0, bitmap.height - 1)
                    val rgb = bitmap.getPixel(px, py) and 0x00FFFFFF
                    val hex = String.format(Locale.US, "#%06X", rgb)
                    picked = PickedColor(px, py, hex)
                }
            },
    ) {
        Image(
            bitmap = bitmap.asImageBitmap(),
            contentDescription = "截屏取色画布",
            contentScale = ContentScale.FillBounds,
            modifier = Modifier.fillMaxSize(),
        )
        Canvas(Modifier.fillMaxSize()) {
            val p = tapPos ?: return@Canvas
            drawCircle(accent, radius = 24f, center = p, style = Stroke(width = 4f))
            drawCircle(accent, radius = 4f, center = p)
        }
        PickerBottomControls(
            modifier = Modifier.align(Alignment.BottomCenter),
            headline = picked?.let { "取色结果：${it.pointSpec}" } ?: "点击画面任意像素取色",
            swatchRgb = picked?.let { bitmap.getPixel(it.pixelX, it.pixelY) },
            confirmEnabled = picked != null,
            onConfirm = { picked?.let(onConfirm) },
            onCancel = onCancel,
        )
    }
}

@Composable
private fun PickerBottomControls(
    modifier: Modifier = Modifier,
    headline: String,
    secondaryLabel: String? = null,
    onSecondary: (() -> Unit)? = null,
    swatchRgb: Int? = null,
    confirmEnabled: Boolean,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
) {
    val surface = if (AppStyle.current.usesGlassBackdrop) C.GlassStrong else C.Card
    val shape = RoundedCornerShape(Corners.Sheet)
    Column(
        modifier = modifier
            .statusBarsPadding()
            .padding(16.dp)
            .widthIn(max = 480.dp)
            .fillMaxWidth()
            .clip(shape)
            .background(surface)
            .border(1.dp, C.Divider, shape)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            if (swatchRgb != null) {
                Box(
                    Modifier
                        .size(24.dp)
                        .clip(CircleShape)
                        .background(Color(swatchRgb or (0xFF shl 24)))
                        .border(1.dp, C.Divider, CircleShape),
                )
            }
            BasicText(
                text = headline,
                style = TextStyle(color = C.OnSurface, fontSize = Type.BodySm, fontWeight = FontWeight.Medium),
                modifier = Modifier.weight(1f),
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .clip(CircleShape)
                    .background(C.Tonal)
                    .clickable(onClick = onCancel)
                    .padding(vertical = 10.dp),
                contentAlignment = Alignment.Center,
            ) {
                BasicText(
                    text = "取消",
                    style = TextStyle(color = C.OnSurfaceVar, fontSize = Type.BodySm, fontWeight = FontWeight.Medium),
                )
            }
            if (secondaryLabel != null && onSecondary != null) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .clip(CircleShape)
                        .background(C.Tonal)
                        .clickable(onClick = onSecondary)
                        .padding(vertical = 10.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    BasicText(
                        text = secondaryLabel,
                        style = TextStyle(color = C.OnSurface, fontSize = Type.BodySm, fontWeight = FontWeight.Medium),
                    )
                }
            }
            Box(
                modifier = Modifier
                    .weight(1f)
                    .clip(CircleShape)
                    .background(if (confirmEnabled) C.Primary else C.Tonal)
                    .clickable(enabled = confirmEnabled, onClick = onConfirm)
                    .padding(vertical = 10.dp),
                contentAlignment = Alignment.Center,
            ) {
                BasicText(
                    text = "填入参数",
                    style = TextStyle(
                        color = if (confirmEnabled) C.OnPrimary else C.Muted,
                        fontSize = Type.BodySm,
                        fontWeight = FontWeight.SemiBold,
                    ),
                )
            }
        }
    }
}

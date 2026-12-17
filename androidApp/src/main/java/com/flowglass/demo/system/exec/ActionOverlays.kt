package com.flowglass.demo.system.exec

import android.content.Context
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.os.Build
import android.provider.Settings
import android.view.Gravity
import android.view.WindowManager
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.OnBackPressedDispatcherOwner
import androidx.activity.setViewTreeOnBackPressedDispatcherOwner
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.navigationevent.DirectNavigationEventInput
import androidx.navigationevent.NavigationEvent
import androidx.navigationevent.NavigationEventDispatcher
import androidx.navigationevent.NavigationEventDispatcherOwner
import androidx.navigationevent.OnBackCompletedFallback
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.flowglass.demo.system.clipboard.OverlayNavigationOwnerProvider
import com.flowglass.demo.ui.AppStyle
import com.flowglass.demo.ui.AppearanceSettings
import com.flowglass.demo.ui.C
import com.flowglass.demo.ui.Corners
import com.flowglass.demo.ui.MiuixTextStyles
import com.flowglass.demo.ui.MotionTokens
import com.flowglass.demo.ui.Type
import com.flowglass.demo.ui.UiStyle
import com.flowglass.demo.ui.miuixColorScheme
import com.flowglass.demo.ui.resolveDark
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.io.File

/**
 * Interactive floating UI overlays for Phase 3A (`action.show_dialog`, `action.show_danmu`,
 * `action.screen_flash`, `action.display_image`). Uses Tokens.kt exclusively and respects the
 * active Miuix / Liquid Glass theme & dark mode.
 */
internal object ActionOverlays {

    private data class DialogResult(val confirmed: Boolean, val value: String, val index: Long)

    // ── Show Dialog ───────────────────────────────────────────────────────
    suspend fun showDialog(context: Context, raw: String): TaskOutcome {
        val app = context.applicationContext
        if (!Settings.canDrawOverlays(app)) {
            return TaskOutcome(StepStatus.FAILURE, "缺少悬浮窗权限，请先在设置中授权")
        }
        val params = parseActionParams("action.show_dialog", raw)
        val mode = params.str("mode", "confirm")
        val title = params.str("title", "提示").ifBlank { "提示" }
        val message = params.str("message")
        val defaultValue = params.str("defaultValue")
        val timeoutMs = params.longVal("timeout", 30_000L).coerceIn(3_000L, 300_000L)
        val choices = if (mode == "single_choice" || mode == "multi_choice") {
            message.split('\n', ',', '，').map { it.trim() }.filter { it.isNotEmpty() }
        } else emptyList()

        val deferred = CompletableDeferred<DialogResult>()
        var shown = false
        val host = withContext(Dispatchers.Main.immediate) {
            OverlayHost(
                context = app,
                width = WindowManager.LayoutParams.MATCH_PARENT,
                height = WindowManager.LayoutParams.MATCH_PARENT,
                gravity = Gravity.CENTER,
                flags = WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowManager.LayoutParams.FLAG_DIM_BEHIND,
                dimAmount = 0.45f,
            ) { dismiss ->
                DialogOverlayContent(
                    mode = mode,
                    title = title,
                    message = message,
                    defaultValue = defaultValue,
                    choices = choices,
                    onConfirm = { value, index ->
                        deferred.complete(DialogResult(true, value, index))
                        dismiss()
                    },
                    onCancel = {
                        deferred.complete(DialogResult(false, "", -1L))
                        dismiss()
                    },
                )
            }.also { shown = it.show() }
        }
        if (!shown) {
            return TaskOutcome(
                status = StepStatus.FAILURE,
                detail = "无法显示悬浮弹窗（系统拒绝或窗口初始化失败）",
                outputs = mapOf(
                    "dialog.confirmed" to false,
                    "dialog.value" to "",
                    "dialog.index" to -1L,
                ),
            )
        }

        val result = try {
            withTimeoutOrNull(timeoutMs) { deferred.await() }
                ?: DialogResult(false, "", -1L)
        } finally {
            withContext(NonCancellable + Dispatchers.Main.immediate) { host.hide() }
        }

        val detail = if (result.confirmed) {
            if (result.value.isNotEmpty()) "用户已确认：${result.value.take(60)}" else "用户已确认"
        } else {
            "用户已取消或超时"
        }
        return TaskOutcome(
            status = StepStatus.SUCCESS,
            detail = detail,
            outputs = mapOf(
                "dialog.confirmed" to result.confirmed,
                "dialog.value" to result.value,
                "dialog.index" to result.index,
            ),
        )
    }

    // ── Show Danmu Banner ─────────────────────────────────────────────────
    suspend fun showDanmu(context: Context, raw: String): TaskOutcome {
        val app = context.applicationContext
        if (!Settings.canDrawOverlays(app)) {
            return TaskOutcome(StepStatus.FAILURE, "缺少悬浮窗权限，请先在设置中授权")
        }
        val params = parseActionParams("action.show_danmu", raw)
        val text = params.str("text", "任务已触发").trim()
        if (text.isEmpty()) return TaskOutcome(StepStatus.FAILURE, "弹幕内容不能为空")
        val durationMs = params.longVal("duration", 3_000L).coerceIn(500L, 30_000L)

        var shown = false
        val host = withContext(Dispatchers.Main.immediate) {
            OverlayHost(
                context = app,
                width = WindowManager.LayoutParams.WRAP_CONTENT,
                height = WindowManager.LayoutParams.WRAP_CONTENT,
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL,
                flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                yOffset = 120,
            ) { _ ->
                DanmuOverlayContent(text)
            }.also { shown = it.show() }
        }
        if (!shown) {
            return TaskOutcome(StepStatus.FAILURE, "无法显示悬浮弹幕")
        }
        try {
            delay(durationMs)
        } finally {
            withContext(NonCancellable + Dispatchers.Main.immediate) { host.hide() }
        }
        return TaskOutcome(StepStatus.SUCCESS, "已显示悬浮弹幕：${text.take(40)}")
    }

    // ── Screen Flash ──────────────────────────────────────────────────────
    suspend fun screenFlash(context: Context, raw: String): TaskOutcome {
        val app = context.applicationContext
        if (!Settings.canDrawOverlays(app)) {
            return TaskOutcome(StepStatus.FAILURE, "缺少悬浮窗权限，请先在设置中授权")
        }
        val params = parseActionParams("action.screen_flash", raw)
        val colorHex = params.str("color", "#38BDF8").trim()
        val parsedColor = runCatching {
            Color(android.graphics.Color.parseColor(colorHex))
        }.getOrNull()
        val times = params.intVal("times", 2).coerceIn(1, 10)
        val totalMs = times * 440L

        var shown = false
        val host = withContext(Dispatchers.Main.immediate) {
            OverlayHost(
                context = app,
                width = WindowManager.LayoutParams.MATCH_PARENT,
                height = WindowManager.LayoutParams.MATCH_PARENT,
                gravity = Gravity.CENTER,
                flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            ) { _ ->
                FlashOverlayContent(parsedColor, times)
            }.also { shown = it.show() }
        }
        if (!shown) {
            return TaskOutcome(StepStatus.FAILURE, "无法显示屏幕闪光提醒")
        }
        try {
            delay(totalMs)
        } finally {
            withContext(NonCancellable + Dispatchers.Main.immediate) { host.hide() }
        }
        return TaskOutcome(StepStatus.SUCCESS, "已完成屏幕闪光提醒（$times 次）")
    }

    // ── Display Image ─────────────────────────────────────────────────────
    internal data class ImageOverlaySpec(
        val width: Int,
        val height: Int,
        val gravity: Int,
        val flags: Int,
        val dimAmount: Float,
    )

    internal fun imageOverlaySpec(): ImageOverlaySpec = ImageOverlaySpec(
        width = WindowManager.LayoutParams.WRAP_CONTENT,
        height = WindowManager.LayoutParams.WRAP_CONTENT,
        gravity = Gravity.CENTER,
        flags = WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
        dimAmount = 0f,
    )

    suspend fun displayImage(context: Context, raw: String): TaskOutcome {
        val app = context.applicationContext
        if (!Settings.canDrawOverlays(app)) {
            return TaskOutcome(StepStatus.FAILURE, "缺少悬浮窗权限，请先在设置中授权")
        }
        val params = parseActionParams("action.display_image", raw)
        val path = params.str("path").trim()
        val durationMs = params.longVal("duration", 5_000L).coerceIn(0L, 120_000L)
        if (path.isEmpty()) return TaskOutcome(StepStatus.FAILURE, "图片路径不能为空")
        val file = File(path)
        if (!file.exists() || !file.isFile) {
            return TaskOutcome(StepStatus.FAILURE, "找不到图片文件：$path")
        }
        val bitmap = withContext(Dispatchers.IO) { decodeSampledBitmap(file, maxDim = 2048) }
            ?: return TaskOutcome(StepStatus.FAILURE, "无法解码图片：$path")

        val spec = imageOverlaySpec()
        val closed = CompletableDeferred<Unit>()
        var shown = false
        val host = withContext(Dispatchers.Main.immediate) {
            OverlayHost(
                context = app,
                width = spec.width,
                height = spec.height,
                gravity = spec.gravity,
                flags = spec.flags,
                dimAmount = spec.dimAmount,
            ) { dismiss ->
                ImageOverlayContent(bitmap) {
                    closed.complete(Unit)
                    dismiss()
                }
            }.also { shown = it.show() }
        }
        if (!shown) {
            bitmap.recycle()
            return TaskOutcome(StepStatus.FAILURE, "无法显示悬浮图片预览")
        }
        try {
            if (durationMs > 0L) {
                withTimeoutOrNull(durationMs) { closed.await() }
            } else {
                withTimeoutOrNull(120_000L) { closed.await() }
            }
        } finally {
            withContext(NonCancellable + Dispatchers.Main.immediate) { host.hide() }
            bitmap.recycle()
        }
        return TaskOutcome(StepStatus.SUCCESS, "已预览图片：${file.name}")
    }
}

@Composable
private fun OverlayThemeWrapper(content: @Composable () -> Unit) {
    if (AppStyle.current == UiStyle.MIUIX) {
        MiuixTheme(colors = miuixColorScheme(C.palette, C.dark), textStyles = MiuixTextStyles) {
            content()
        }
    } else {
        content()
    }
}

@Composable
private fun DialogOverlayContent(
    mode: String,
    title: String,
    message: String,
    defaultValue: String,
    choices: List<String>,
    onConfirm: (String, Long) -> Unit,
    onCancel: () -> Unit,
) {
    var inputText by remember { mutableStateOf(defaultValue) }
    var selectedIdx by remember { mutableIntStateOf(if (choices.isNotEmpty()) 0 else -1) }
    val multiSelected = remember { mutableStateListOf<Int>() }
    val cardShape = RoundedCornerShape(Corners.Sheet)
    val surfaceColor = if (AppStyle.current.usesGlassBackdrop) C.GlassStrong else C.Card

    Box(
        modifier = Modifier
            .fillMaxSize()
            .clickable(onClick = onCancel),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            modifier = Modifier
                .widthIn(min = 280.dp, max = 360.dp)
                .padding(horizontal = 24.dp)
                .clip(cardShape)
                .background(surfaceColor)
                .border(1.dp, C.Divider, cardShape)
                .clickable(enabled = false) {}
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = title,
                color = C.OnSurface,
                fontSize = Type.Title,
                fontWeight = FontWeight.SemiBold,
            )

            when (mode) {
                "input" -> {
                    if (message.isNotBlank()) {
                        Text(text = message, color = C.OnSurfaceVar, fontSize = Type.Body)
                    }
                    val fieldShape = RoundedCornerShape(Corners.Md)
                    BasicTextField(
                        value = inputText,
                        onValueChange = { inputText = it },
                        textStyle = TextStyle(color = C.OnSurface, fontSize = Type.Body),
                        cursorBrush = SolidColor(C.Primary),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(fieldShape)
                            .background(C.Field)
                            .border(1.dp, C.Divider, fieldShape)
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                    )
                }
                "single_choice", "multi_choice" -> {
                    val isMulti = mode == "multi_choice"
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 260.dp)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        choices.forEachIndexed { idx, option ->
                            val picked = if (isMulti) idx in multiSelected else idx == selectedIdx
                            val rowShape = RoundedCornerShape(Corners.Md)
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(rowShape)
                                    .background(if (picked) C.PrimarySoft else C.Tonal)
                                    .border(1.dp, if (picked) C.Primary else C.Divider, rowShape)
                                    .clickable {
                                        if (isMulti) {
                                            if (idx in multiSelected) multiSelected.remove(idx)
                                            else multiSelected.add(idx)
                                        } else {
                                            selectedIdx = idx
                                        }
                                    }
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = option,
                                    color = if (picked) C.Primary else C.OnSurface,
                                    fontSize = Type.Body,
                                    fontWeight = if (picked) FontWeight.Medium else FontWeight.Normal,
                                )
                                if (picked) {
                                    Text(
                                        text = "✓",
                                        color = C.Primary,
                                        fontSize = Type.Body,
                                        fontWeight = FontWeight.Bold,
                                    )
                                }
                            }
                        }
                    }
                }
                else -> {
                    if (message.isNotBlank()) {
                        Text(text = message, color = C.OnSurfaceVar, fontSize = Type.Body)
                    }
                }
            }

            Spacer(Modifier.height(4.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                TextButton(
                    text = "取消",
                    onClick = onCancel,
                    modifier = Modifier.weight(1f),
                )
                Button(
                    onClick = {
                        when (mode) {
                            "input" -> onConfirm(inputText, -1L)
                            "single_choice" -> {
                                val text = choices.getOrNull(selectedIdx).orEmpty()
                                onConfirm(text, selectedIdx.toLong())
                            }
                            "multi_choice" -> {
                                val sorted = multiSelected.sorted()
                                val text = sorted.mapNotNull { choices.getOrNull(it) }.joinToString(",")
                                onConfirm(text, sorted.firstOrNull()?.toLong() ?: -1L)
                            }
                            else -> onConfirm("confirmed", 0L)
                        }
                    },
                    colors = ButtonDefaults.buttonColorsPrimary(),
                    modifier = Modifier.weight(1f),
                ) {
                    Text(
                        text = "确定",
                        color = C.OnPrimary,
                        fontSize = Type.Body,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }
        }
    }
}

@Composable
private fun DanmuOverlayContent(text: String) {
    val bg = (if (AppStyle.current.usesGlassBackdrop) C.GlassStrong else C.Card).copy(alpha = 0.94f)
    Box(
        modifier = Modifier
            .padding(horizontal = 16.dp)
            .clip(CircleShape)
            .background(bg)
            .border(1.dp, C.Primary.copy(alpha = 0.4f), CircleShape)
            .padding(horizontal = 16.dp, vertical = 10.dp),
    ) {
        BasicText(
            text = text,
            style = TextStyle(
                color = C.OnSurface,
                fontSize = Type.Body,
                fontWeight = FontWeight.Medium,
            ),
        )
    }
}

@Composable
private fun FlashOverlayContent(customColor: Color?, times: Int) {
    val alpha = remember { Animatable(0f) }
    val tint = customColor ?: C.Primary
    LaunchedEffect(times) {
        repeat(times) {
            alpha.animateTo(0.45f, animationSpec = tween(MotionTokens.ScreenFlashInMs))
            alpha.animateTo(0f, animationSpec = tween(MotionTokens.ScreenFlashOutMs))
        }
    }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .border(10.dp, tint.copy(alpha = alpha.value * 1.8f))
            .background(tint.copy(alpha = alpha.value * 0.5f)),
    )
}

@Composable
private fun ImageOverlayContent(bitmap: android.graphics.Bitmap, onDismiss: () -> Unit) {
    Image(
        bitmap = bitmap.asImageBitmap(),
        contentDescription = "悬浮预览图片",
        contentScale = ContentScale.Fit,
        modifier = Modifier
            .widthIn(max = 320.dp)
            .heightIn(max = 460.dp)
            .clip(RoundedCornerShape(Corners.Card))
            .clickable(onClick = onDismiss),
    )
}

internal class OverlayDragContainer(
    context: Context,
    private val draggable: Boolean,
    private val currentPosition: () -> Pair<Int, Int>,
    private val onMoveTo: (Int, Int) -> Unit,
    private val onDragEnd: () -> Unit,
) : android.widget.FrameLayout(context) {
    private val touchSlop = android.view.ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private var downRawX = 0f
    private var downRawY = 0f
    private var startWinX = 0
    private var startWinY = 0
    private var dragging = false

    override fun onInterceptTouchEvent(ev: android.view.MotionEvent): Boolean {
        if (!draggable) return false
        when (ev.actionMasked) {
            android.view.MotionEvent.ACTION_DOWN -> {
                downRawX = ev.rawX
                downRawY = ev.rawY
                val (x, y) = currentPosition()
                startWinX = x
                startWinY = y
                dragging = false
                return false
            }
            android.view.MotionEvent.ACTION_MOVE -> {
                val dx = ev.rawX - downRawX
                val dy = ev.rawY - downRawY
                if (kotlin.math.hypot(dx.toDouble(), dy.toDouble()) >= touchSlop) {
                    dragging = true
                    onMoveTo((startWinX + dx).toInt(), (startWinY + dy).toInt())
                    return true
                }
            }
            android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> {
                dragging = false
            }
        }
        return false
    }

    override fun onTouchEvent(ev: android.view.MotionEvent): Boolean {
        if (!draggable) return super.onTouchEvent(ev)
        when (ev.actionMasked) {
            android.view.MotionEvent.ACTION_DOWN -> {
                downRawX = ev.rawX
                downRawY = ev.rawY
                val (x, y) = currentPosition()
                startWinX = x
                startWinY = y
                dragging = false
                return true
            }
            android.view.MotionEvent.ACTION_MOVE -> {
                val dx = ev.rawX - downRawX
                val dy = ev.rawY - downRawY
                if (!dragging && kotlin.math.hypot(dx.toDouble(), dy.toDouble()) >= touchSlop) {
                    dragging = true
                }
                if (dragging) {
                    onMoveTo((startWinX + dx).toInt(), (startWinY + dy).toInt())
                }
                return true
            }
            android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> {
                val wasDragging = dragging
                dragging = false
                if (wasDragging) onDragEnd()
                return true
            }
        }
        return super.onTouchEvent(ev)
    }
}

internal class OverlayHost(
    private val context: Context,
    private val width: Int,
    private val height: Int,
    private val gravity: Int,
    private val flags: Int,
    private val dimAmount: Float = 0f,
    private val xOffset: Int = 0,
    private val yOffset: Int = 0,
    private val draggable: Boolean = false,
    private val fullScreenBounds: Boolean = false,
    private val initialXPercent: Int? = null,
    private val initialYPercent: Int? = null,
    private val onDragEnd: () -> Unit = {},
    private val onDismissed: () -> Unit = {},
    private val content: @Composable (dismiss: () -> Unit) -> Unit,
) : LifecycleOwner, SavedStateRegistryOwner, OnBackPressedDispatcherOwner, NavigationEventDispatcherOwner {
    private val windowManager = context.getSystemService(WindowManager::class.java)
    private val lifecycleRegistry = LifecycleRegistry(this)
    private val savedStateController = SavedStateRegistryController.create(this)
    override val lifecycle: Lifecycle get() = lifecycleRegistry
    override val savedStateRegistry: SavedStateRegistry get() = savedStateController.savedStateRegistry
    override val onBackPressedDispatcher = OnBackPressedDispatcher { hide() }
    private val navigationInput = DirectNavigationEventInput()
    override val navigationEventDispatcher = NavigationEventDispatcher(
        object : OnBackCompletedFallback {
            override fun onBackCompletedFallback() {
                onBackPressedDispatcher.onBackPressed()
            }
        },
    ).apply { addInput(navigationInput) }
    private var navigationDisposed = false

    private var rootView: android.view.View? = null
    private var windowParams: WindowManager.LayoutParams? = null

    private fun handleBack() {
        navigationInput.backStarted(NavigationEvent())
        navigationInput.backCompleted()
    }

    fun currentPosition(): Pair<Int, Int> {
        val params = windowParams ?: return xOffset to yOffset
        return params.x to params.y
    }

    fun currentSize(): Pair<Int, Int> {
        val view = rootView ?: return 0 to 0
        return view.width to view.height
    }

    fun updatePosition(x: Int, y: Int, clampToScreen: Boolean = true) {
        val view = rootView ?: return
        val params = windowParams ?: return
        val wm = windowManager ?: return
        val (screenW, screenH) = screenBounds(wm)
        val maxX = (screenW - view.width).coerceAtLeast(0)
        val maxY = (screenH - view.height).coerceAtLeast(0)
        params.x = if (clampToScreen) x.coerceIn(0, maxX) else x
        params.y = if (clampToScreen) y.coerceIn(0, maxY) else y
        runCatching { wm.updateViewLayout(view, params) }
    }

    private fun screenBounds(wm: WindowManager): Pair<Int, Int> {
        if (fullScreenBounds) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val bounds = wm.currentWindowMetrics.bounds
                if (bounds.width() > 0 && bounds.height() > 0) {
                    return bounds.width() to bounds.height()
                }
            } else {
                val size = android.graphics.Point()
                @Suppress("DEPRECATION")
                wm.defaultDisplay?.getRealSize(size)
                if (size.x > 0 && size.y > 0) {
                    return size.x to size.y
                }
            }
        }
        val dm = context.resources.displayMetrics
        return dm.widthPixels to dm.heightPixels
    }

    fun show(): Boolean {
        val wm = windowManager ?: return false
        savedStateController.performAttach()
        savedStateController.performRestore(null)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
        AppStyle.current = AppearanceSettings.readUiStyle(context)
        C.dark = AppearanceSettings.read(context).resolveDark(
            (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                Configuration.UI_MODE_NIGHT_YES,
        )
        val compose = ComposeView(context).apply {
            setBackgroundColor(android.graphics.Color.TRANSPARENT)
            setViewTreeLifecycleOwner(this@OverlayHost)
            setViewTreeSavedStateRegistryOwner(this@OverlayHost)
            setViewTreeOnBackPressedDispatcherOwner(this@OverlayHost)
            setContent {
                OverlayNavigationOwnerProvider(this@OverlayHost) {
                    OverlayThemeWrapper {
                        content { hide() }
                    }
                }
            }
        }
        val focusable = (flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE) == 0
        val childLayoutParams = android.widget.FrameLayout.LayoutParams(
            if (width == WindowManager.LayoutParams.WRAP_CONTENT) {
                android.widget.FrameLayout.LayoutParams.WRAP_CONTENT
            } else {
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT
            },
            if (height == WindowManager.LayoutParams.WRAP_CONTENT) {
                android.widget.FrameLayout.LayoutParams.WRAP_CONTENT
            } else {
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT
            },
        )
        val attachedView: android.view.View = when {
            focusable -> com.flowglass.demo.system.clipboard.OverlayBackContainer(
                context,
                onBackPressedDispatcher,
                onBack = { handleBack() },
            ).apply {
                setViewTreeLifecycleOwner(this@OverlayHost)
                setViewTreeSavedStateRegistryOwner(this@OverlayHost)
                setViewTreeOnBackPressedDispatcherOwner(this@OverlayHost)
                addView(compose, childLayoutParams)
            }
            draggable -> OverlayDragContainer(
                context = context,
                draggable = true,
                currentPosition = ::currentPosition,
                onMoveTo = { x, y -> updatePosition(x, y, clampToScreen = true) },
                onDragEnd = onDragEnd,
            ).apply {
                setViewTreeLifecycleOwner(this@OverlayHost)
                setViewTreeSavedStateRegistryOwner(this@OverlayHost)
                setViewTreeOnBackPressedDispatcherOwner(this@OverlayHost)
                addView(compose, childLayoutParams)
            }
            else -> compose
        }
        val params = WindowManager.LayoutParams(
            width,
            height,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            } else {
                @Suppress("DEPRECATION")
                WindowManager.LayoutParams.TYPE_PHONE
            },
            flags,
            PixelFormat.TRANSLUCENT,
        ).apply {
            this.gravity = this@OverlayHost.gravity
            this.x = this@OverlayHost.xOffset
            this.y = this@OverlayHost.yOffset
            if (dimAmount > 0f) this.dimAmount = dimAmount
            if (fullScreenBounds) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    layoutInDisplayCutoutMode =
                        WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    setFitInsetsTypes(0)
                }
            }
        }
        return runCatching {
            wm.addView(attachedView, params)
            if (focusable) attachedView.requestFocus()
            rootView = attachedView
            windowParams = params
            if (initialXPercent != null || initialYPercent != null) {
                var positioned = false
                attachedView.addOnLayoutChangeListener(
                    object : android.view.View.OnLayoutChangeListener {
                        override fun onLayoutChange(
                            v: android.view.View,
                            left: Int,
                            top: Int,
                            right: Int,
                            bottom: Int,
                            oldLeft: Int,
                            oldTop: Int,
                            oldRight: Int,
                            oldBottom: Int,
                        ) {
                            val w = right - left
                            val h = bottom - top
                            if (positioned || w <= 0 || h <= 0) return
                            positioned = true
                            v.removeOnLayoutChangeListener(this)
                            val (screenW, screenH) = screenBounds(wm)
                            val xPct = (initialXPercent ?: 0).coerceIn(0, 100) / 100f
                            val yPct = (initialYPercent ?: 0).coerceIn(0, 100) / 100f
                            val maxX = (screenW - w).coerceAtLeast(0)
                            val maxY = (screenH - h).coerceAtLeast(0)
                            val targetX = if (initialXPercent != null) kotlin.math.round(maxX * xPct).toInt() else params.x
                            val targetY = if (initialYPercent != null) kotlin.math.round(maxY * yPct).toInt() else params.y
                            updatePosition(targetX, targetY, clampToScreen = true)
                        }
                    },
                )
            }
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_START)
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
            true
        }.getOrDefault(false)
    }

    fun hide() {
        val view = rootView ?: return
        rootView = null
        windowParams = null
        if (!navigationDisposed) {
            navigationDisposed = true
            runCatching { navigationEventDispatcher.dispose() }
        }
        runCatching {
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
        }
        runCatching { windowManager?.removeViewImmediate(view) }
        onDismissed()
    }
}

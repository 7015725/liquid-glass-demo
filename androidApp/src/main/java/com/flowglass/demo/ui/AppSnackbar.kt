package com.flowglass.demo.ui

import android.os.SystemClock
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.kyant.shapes.Capsule
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.SnackbarDuration
import top.yukonga.miuix.kmp.basic.SnackbarHost
import top.yukonga.miuix.kmp.basic.SnackbarHostState
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

internal data class AppFeedbackMessage(
    val id: Long,
    val message: String,
    val long: Boolean = false,
)

/**
 * Unified transient in-app feedback channel replacing android.widget.Toast across UI screens.
 * Deduplicates rapid identical bursts and feeds the root Miuix [SnackbarHost] (or Glass pill).
 */
internal object AppFeedback {
    private const val DEDUPE_WINDOW_MS = 1200L

    private val seq = AtomicLong(0L)
    private val lock = Any()
    private var lastShownText: String? = null
    private var lastShownAtMs: Long = -DEDUPE_WINDOW_MS * 2
    internal var clockMs: () -> Long = {
        runCatching { SystemClock.uptimeMillis() }.getOrElse { System.currentTimeMillis() }
    }

    private val _events = MutableSharedFlow<AppFeedbackMessage>(
        replay = 0,
        extraBufferCapacity = 16,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val events: SharedFlow<AppFeedbackMessage> = _events.asSharedFlow()

    @Volatile
    var lastMessage: String? = null
        private set

    fun show(message: String, long: Boolean = false): Boolean {
        val text = message.trim()
        if (text.isEmpty()) return false
        val now = clockMs()
        val id = synchronized(lock) {
            if (text == lastShownText && (now - lastShownAtMs) in 0L..DEDUPE_WINDOW_MS) {
                return false
            }
            lastShownText = text
            lastShownAtMs = now
            lastMessage = text
            seq.incrementAndGet()
        }
        _events.tryEmit(AppFeedbackMessage(id = id, message = text, long = long))
        return true
    }

    internal fun resetForTests() {
        synchronized(lock) {
            lastShownText = null
            lastShownAtMs = -DEDUPE_WINDOW_MS * 2
            lastMessage = null
        }
    }
}

/**
 * Root snackbar host mounted above full-screen editors and bottom navigation so feedback from
 * every page (including settings subpages and editors) stays unobstructed.
 */
@Composable
internal fun AppSnackbarOverlay(
    bottomClearance: androidx.compose.ui.unit.Dp,
    modifier: Modifier = Modifier,
) {
    val miuixHostState = remember { SnackbarHostState() }
    var glassMessage by remember { mutableStateOf<AppFeedbackMessage?>(null) }

    LaunchedEffect(Unit) {
        var activeJob: Job? = null
        AppFeedback.events.collect { event ->
            activeJob?.cancel()
            activeJob = launch {
                when (AppStyle.current) {
                    UiStyle.MIUIX -> {
                        glassMessage = null
                        miuixHostState.showSnackbar(
                            message = event.message,
                            duration = if (event.long) SnackbarDuration.Long else SnackbarDuration.Short,
                        )
                    }
                    UiStyle.COUI, UiStyle.GLASS -> {
                        glassMessage = event
                        delay(if (event.long) 3400L else 2200L)
                        if (glassMessage?.id == event.id) glassMessage = null
                    }
                }
            }
        }
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .imePadding()
            .padding(start = 16.dp, end = 16.dp, bottom = bottomClearance)
            .testTag("app-snackbar-host"),
        contentAlignment = Alignment.BottomCenter,
    ) {
        when (AppStyle.current) {
            UiStyle.MIUIX -> SnackbarHost(state = miuixHostState)
            UiStyle.COUI, UiStyle.GLASS -> {
            val active = glassMessage
            AnimatedVisibility(
                visible = active != null,
                enter = fadeIn(effect()) + slideInVertically(spatial()) { it / 2 },
                exit = fadeOut(effect()) + slideOutVertically(effect()) { it / 2 },
            ) {
                active?.let { msg ->
                    Box(
                        Modifier
                            .widthIn(max = 420.dp)
                            .clip(Capsule())
                            .background(C.InverseSurface)
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        T(
                            msg.message,
                            Type.BodySm,
                            FontWeight.Medium,
                            C.InverseOnSurface,
                            maxLines = 2,
                        )
                    }
                }
            }
            }
        }
    }
}

/**
 * Cached 24dp ImageVector icons for Miuix [top.yukonga.miuix.kmp.basic.FloatingNavigationBarItem]
 * (and the retained [top.yukonga.miuix.kmp.basic.NavigationBarItem] contract), matching
 * Flowglass's [Ic] destination silhouettes while using the native Miuix navigation bar API.
 */
internal object NavVectorIcons {
    fun forDestination(ic: Ic, selected: Boolean): ImageVector = when (ic) {
        Ic.Home -> if (selected) homeFilled else homeOutline
        Ic.Grid -> if (selected) gridFilled else gridOutline
        Ic.Tap -> if (selected) tapFilled else tapOutline
        Ic.Settings -> if (selected) settingsFilled else settingsOutline
        else -> if (selected) homeFilled else homeOutline
    }

    private val strokeTint = SolidColor(Color.Black)

    private val homeOutline: ImageVector = buildNavIcon("nav_home_outline") {
        path(
            stroke = strokeTint,
            strokeLineWidth = 2f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        ) {
            moveTo(4f, 10.5f)
            lineTo(12f, 4f)
            lineTo(20f, 10.5f)
            lineTo(20f, 19f)
            quadTo(20f, 20f, 19f, 20f)
            lineTo(5f, 20f)
            quadTo(4f, 20f, 4f, 19f)
            close()
            moveTo(10f, 20f)
            lineTo(10f, 15f)
            lineTo(14f, 15f)
            lineTo(14f, 20f)
        }
    }

    private val homeFilled: ImageVector = buildNavIcon("nav_home_filled") {
        path(
            fill = strokeTint,
            pathFillType = PathFillType.EvenOdd,
        ) {
            moveTo(4f, 10.5f)
            lineTo(12f, 4f)
            lineTo(20f, 10.5f)
            lineTo(20f, 19f)
            quadTo(20f, 20f, 19f, 20f)
            lineTo(5f, 20f)
            quadTo(4f, 20f, 4f, 19f)
            close()
            // Door cutout
            moveTo(10f, 14.5f)
            lineTo(14f, 14.5f)
            lineTo(14f, 20f)
            lineTo(10f, 20f)
            close()
        }
    }

    private val gridOutline: ImageVector = buildNavIcon("nav_grid_outline") {
        listOf(4f to 4f, 13f to 4f, 4f to 13f, 13f to 13f).forEach { (x, y) ->
            path(
                stroke = strokeTint,
                strokeLineWidth = 2f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            ) {
                roundedSquare(x, y, 7f, 2f)
            }
        }
    }

    private val gridFilled: ImageVector = buildNavIcon("nav_grid_filled") {
        listOf(4f to 4f, 13f to 4f, 4f to 13f, 13f to 13f).forEach { (x, y) ->
            path(fill = strokeTint) {
                roundedSquare(x, y, 7f, 2f)
            }
        }
    }

    private val tapOutline: ImageVector = buildNavIcon("nav_tap_outline") {
        path(
            stroke = strokeTint,
            strokeLineWidth = 2f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        ) {
            circle(12f, 12f, 3.2f)
            circle(12f, 12f, 7.2f)
        }
    }

    private val tapFilled: ImageVector = buildNavIcon("nav_tap_filled") {
        path(fill = strokeTint) {
            circle(12f, 12f, 4.2f)
        }
        path(
            stroke = strokeTint,
            strokeLineWidth = 2f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        ) {
            circle(12f, 12f, 8.2f)
        }
    }

    private val settingsOutline: ImageVector = buildNavIcon("nav_settings_outline") {
        path(
            stroke = strokeTint,
            strokeLineWidth = 2f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        ) {
            gearOutline()
            circle(12f, 12f, 3f)
        }
    }

    private val settingsFilled: ImageVector = buildNavIcon("nav_settings_filled") {
        path(
            fill = strokeTint,
            pathFillType = PathFillType.EvenOdd,
        ) {
            gearOutline()
            circle(12f, 12f, 3.2f)
        }
    }

    private fun buildNavIcon(
        name: String,
        body: ImageVector.Builder.() -> Unit,
    ): ImageVector = ImageVector.Builder(
        name = name,
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    ).apply(body).build()

    private fun androidx.compose.ui.graphics.vector.PathBuilder.roundedSquare(
        x: Float,
        y: Float,
        size: Float,
        r: Float,
    ) {
        moveTo(x + r, y)
        lineTo(x + size - r, y)
        quadTo(x + size, y, x + size, y + r)
        lineTo(x + size, y + size - r)
        quadTo(x + size, y + size, x + size - r, y + size)
        lineTo(x + r, y + size)
        quadTo(x, y + size, x, y + size - r)
        lineTo(x, y + r)
        quadTo(x, y, x + r, y)
        close()
    }

    private fun androidx.compose.ui.graphics.vector.PathBuilder.circle(
        cx: Float,
        cy: Float,
        r: Float,
    ) {
        moveTo(cx + r, cy)
        arcTo(r, r, 0f, isMoreThanHalf = true, isPositiveArc = false, cx - r, cy)
        arcTo(r, r, 0f, isMoreThanHalf = true, isPositiveArc = false, cx + r, cy)
        close()
    }

    private fun androidx.compose.ui.graphics.vector.PathBuilder.gearOutline() {
        val n = 8
        for (i in 0 until n * 2) {
            val a = (i / (n * 2f)) * 2 * PI - PI / 2
            val r = if (i % 2 == 0) 9f else 7f
            val x = 12f + (r * cos(a)).toFloat()
            val y = 12f + (r * sin(a)).toFloat()
            if (i == 0) moveTo(x, y) else lineTo(x, y)
        }
        close()
    }
}

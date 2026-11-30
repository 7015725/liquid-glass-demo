package com.flowglass.demo.liquid

import android.os.Looper
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewConfiguration
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.dp
import com.flowglass.demo.system.a11y.A11yKeepAliveSettings
import com.flowglass.demo.ui.A11yManagerPage
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowChoreographer

/**
 * FG-VIS-01: a cancelled gesture or a release that never became a horizontal drag must not
 * commit the switch. The keep-alive master switch is the real entry point: committing "off"
 * clears the checked service list through A11yKeepAliveSettings.setTargets(emptySet()).
 */
@OptIn(ExperimentalComposeUiApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w400dp-h800dp-mdpi")
class LiquidToggleGestureTest {
    private val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
    private val activity = controller.get()
    private val slop = ViewConfiguration.get(activity).scaledTouchSlop.toFloat()
    private val callbacks = mutableListOf<Boolean>()
    private val targets = setOf("example.reader/.Reader", "example.speech/.Speech")
    private var origin = Offset.Zero
    private var downTime = 0L

    @Before fun pauseFrames() {
        // The settings screen keeps drawing; drive vsync only from the test's idle loop.
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
    }

    @After fun close() {
        controller.pause().stop().destroy()
    }

    // ---------------------------------------------------------- keep-alive page

    @Test fun actionCancelKeepsCheckedTargetsUntilARealTap() {
        showSettings()
        down()
        send(MotionEvent.ACTION_CANCEL)
        settle()
        assertEquals("取消手势不得改动勾选列表", targets, A11yKeepAliveSettings.targets(activity))
        assertTrue("取消手势不得关闭保活开关", A11yKeepAliveSettings.isEnabled(activity))

        down()
        send(MotionEvent.ACTION_UP)
        settle()
        assertEquals("真实点按才提交关闭", emptySet<String>(), A11yKeepAliveSettings.targets(activity))
        assertFalse(A11yKeepAliveSettings.isEnabled(activity))
    }

    @Test fun verticalDragOnKeepAliveSwitchKeepsCheckedTargets() {
        showSettings()
        down()
        for (i in 1..4) send(MotionEvent.ACTION_MOVE, y = -i * slop)
        send(MotionEvent.ACTION_UP, y = -4 * slop)
        settle()
        assertEquals("纵滑不得改动勾选列表", targets, A11yKeepAliveSettings.targets(activity))
        assertTrue("纵滑不得关闭保活开关", A11yKeepAliveSettings.isEnabled(activity))
    }

    // ---------------------------------------------------------- switch callbacks

    @Test fun actionCancelDoesNotCommit() {
        showToggle()
        down()
        send(MotionEvent.ACTION_CANCEL)
        settle()
        assertEquals(emptyList<Boolean>(), callbacks)
    }

    @Test fun verticalDragPastSlopDoesNotCommit() {
        showToggle()
        down()
        send(MotionEvent.ACTION_MOVE, y = 2 * slop)
        send(MotionEvent.ACTION_UP, y = 2 * slop)
        settle()
        assertEquals(emptyList<Boolean>(), callbacks)
    }

    @Test fun verticalDisplacementOnReleaseIsNotATap() {
        showToggle()
        down()
        send(MotionEvent.ACTION_UP, y = 2 * slop)
        settle()
        assertEquals(emptyList<Boolean>(), callbacks)
    }

    @Test fun consumedReleaseDoesNotCommitAndDoesNotPoisonNextTap() {
        var intercept = true
        showToggle(Modifier.pointerInput(Unit) {
            awaitPointerEventScope {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    if (intercept && event.type == PointerEventType.Release) {
                        event.changes.forEach { it.consume() }
                    }
                }
            }
        })
        down()
        send(MotionEvent.ACTION_UP)
        settle()
        assertEquals("被父级消费的抬起不得提交", emptyList<Boolean>(), callbacks)

        intercept = false
        down()
        send(MotionEvent.ACTION_UP)
        settle()
        assertEquals("取消后下一次真实点按仍须提交一次", listOf(false), callbacks)
    }

    @Test fun tapCommitsExactlyOnce() {
        showToggle()
        down()
        send(MotionEvent.ACTION_UP)
        settle()
        assertEquals(listOf(false), callbacks)
    }

    @Test fun horizontalDragRightTurnsOn() {
        showToggle(selected = false)
        down()
        send(MotionEvent.ACTION_MOVE, x = 4 * slop)
        settle()
        send(MotionEvent.ACTION_UP, x = 4 * slop)
        settle()
        assertEquals(listOf(true), callbacks)
    }

    @Test fun horizontalDragLeftTurnsOff() {
        showToggle(selected = true)
        down()
        send(MotionEvent.ACTION_MOVE, x = -4 * slop)
        settle()
        send(MotionEvent.ACTION_UP, x = -4 * slop)
        settle()
        assertEquals(listOf(false), callbacks)
    }

    // ------------------------------------------------------------------ harness

    private fun showToggle(parent: Modifier = Modifier, selected: Boolean = true) {
        val state = mutableStateOf(selected)
        activity.setContent {
            Box(parent.fillMaxSize(), contentAlignment = Alignment.Center) {
                LiquidToggle(
                    selected = { state.value },
                    onSelect = { callbacks += it; state.value = it },
                    backdrop = rememberLayerBackdrop(),
                )
            }
        }
        settle()
    }

    private fun showSettings() {
        A11yKeepAliveSettings.setTargets(activity, targets)
        A11yKeepAliveSettings.setEnabled(activity, true, seed = false)
        activity.setContent {
            Column(Modifier.height(700.dp).verticalScroll(ScrollState(0))) {
                A11yManagerPage()
            }
        }
        settle()
        assertEquals(targets, A11yKeepAliveSettings.targets(activity))
        assertTrue(A11yKeepAliveSettings.isEnabled(activity))
    }

    private fun settle() = repeat(50) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16)) }

    private fun root(view: View = activity.window.decorView): ViewRootForTest? = when (view) {
        is ViewRootForTest -> view
        is ViewGroup -> (0 until view.childCount).firstNotNullOfOrNull { root(view.getChildAt(it)) }
        else -> null
    }

    private fun switchThumb(): Offset {
        val viewRoot = requireNotNull(root()) { "Compose view root not found" }
        viewRoot.measureAndLayoutForTest()
        fun find(node: SemanticsNode): SemanticsNode? =
            if (node.config.getOrNull(SemanticsProperties.Role) == Role.Switch) node
            else node.children.firstNotNullOfOrNull(::find)
        val node = requireNotNull(find(viewRoot.semanticsOwner.unmergedRootSemanticsNode)) {
            "switch semantics node not found"
        }
        val bounds = node.boundsInRoot
        require(!bounds.isEmpty) { "switch is not visible: $bounds" }
        return bounds.center
    }

    private fun down() {
        origin = switchThumb()
        downTime = SystemClock.uptimeMillis()
        send(MotionEvent.ACTION_DOWN)
    }

    private fun send(action: Int, x: Float = 0f, y: Float = 0f) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
        val event = MotionEvent.obtain(
            downTime,
            SystemClock.uptimeMillis(),
            action,
            origin.x + x,
            origin.y + y,
            0,
        )
        event.source = InputDevice.SOURCE_TOUCHSCREEN
        try {
            (requireNotNull(root()) as View).dispatchTouchEvent(event)
        } finally {
            event.recycle()
        }
    }
}

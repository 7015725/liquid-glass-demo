package com.flowglass.demo.system.floatingtool

import android.app.Application
import com.flowglass.demo.system.exec.StepStatus
import com.flowglass.engine.FloatingToolBehavior
import com.flowglass.engine.FloatingToolButton
import com.flowglass.engine.FloatingToolSpec
import com.flowglass.engine.RuleComponent
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class FloatingToolManagerTest {

    private class FakeHandle(
        var x: Int,
        var y: Int,
        var hidden: Boolean = false,
    ) : FloatingToolWindowHandle {
        override fun currentPosition(): Pair<Int, Int> = x to y
        override fun currentSize(): Pair<Int, Int> = 200 to 80
        override fun updatePosition(x: Int, y: Int, clampToScreen: Boolean) {
            this.x = x
            this.y = y
        }
        override fun hide() {
            hidden = true
        }
    }

    private val createdHandles = mutableListOf<Pair<FloatingToolSpec, FakeHandle>>()

    @Before
    fun setUp() {
        createdHandles.clear()
        FloatingToolManager.closeAllForTest()
        FloatingToolManager.overlayPermissionOverride = { true }
        FloatingToolManager.windowFactoryOverride = FloatingToolWindowFactory { _, spec, x, y, _, _, _, _, _ ->
            FakeHandle(x, y).also { createdHandles += spec to it }
        }
    }

    @After
    fun tearDown() {
        FloatingToolManager.closeAllForTest()
        FloatingToolManager.overlayPermissionOverride = null
        FloatingToolManager.windowFactoryOverride = null
    }

    @Test
    fun multipleTagsCoexistAndCloseTargetsSingleTagOrAllWhenBlank() = runBlocking {
        val ctx = RuntimeEnvironment.getApplication()
        val spec = FloatingToolSpec()

        val r1 = FloatingToolManager.show(ctx, FloatingToolManager.formatShowParams("alpha", spec))
        val r2 = FloatingToolManager.show(ctx, FloatingToolManager.formatShowParams("beta", spec))
        assertEquals(StepStatus.SUCCESS, r1.status)
        assertEquals(StepStatus.SUCCESS, r2.status)
        assertEquals(setOf("alpha", "beta"), FloatingToolManager.activeTags())

        val closeAlpha = FloatingToolManager.close(ctx, "alpha")
        assertEquals(StepStatus.SUCCESS, closeAlpha.status)
        assertEquals(1, closeAlpha.outputs["floating_tool.closed_count"])
        assertFalse(FloatingToolManager.isShowing("alpha"))
        assertTrue(FloatingToolManager.isShowing("beta"))
        assertTrue(createdHandles[0].second.hidden)
        assertFalse(createdHandles[1].second.hidden)

        val closeMissing = FloatingToolManager.close(ctx, "nonexistent")
        assertEquals(StepStatus.SUCCESS, closeMissing.status)
        assertEquals(0, closeMissing.outputs["floating_tool.closed_count"])

        val closeAll = FloatingToolManager.close(ctx, "")
        assertEquals(StepStatus.SUCCESS, closeAll.status)
        assertEquals(1, closeAll.outputs["floating_tool.closed_count"])
        assertTrue(FloatingToolManager.activeTags().isEmpty())
    }

    @Test
    fun showingSameTagUpdatesInPlacePreservingDraggedPositionAndExpandingVariables() = runBlocking {
        val ctx = RuntimeEnvironment.getApplication()
        val initialSpec = FloatingToolSpec(
            buttons = listOf(FloatingToolButton(id = "b1", label = "复制 {code}")),
        )
        FloatingToolManager.show(
            ctx,
            FloatingToolManager.formatShowParams("bar_{scope}", initialSpec),
            capturedVariables = mapOf("scope" to "otp", "code" to "1111"),
        )
        assertTrue(FloatingToolManager.isShowing("bar_otp"))
        assertEquals("复制 1111", createdHandles.last().first.buttons.single().label)

        // Simulate user dragging the floating tool to (321, 654)
        createdHandles.last().second.updatePosition(321, 654)

        // Re-showing with same expanded tag must hide old window and reuse (321, 654)
        val res = FloatingToolManager.show(
            ctx,
            FloatingToolManager.formatShowParams("bar_{scope}", initialSpec),
            capturedVariables = mapOf("scope" to "otp", "code" to "9999"),
        )
        assertEquals(StepStatus.SUCCESS, res.status)
        assertTrue(createdHandles[0].second.hidden)
        assertEquals(321 to 654, createdHandles[1].second.currentPosition())
        assertEquals("复制 9999", createdHandles[1].first.buttons.single().label)
    }

    @Test
    fun tapAndLongPressDispatchDistinctActionsAndRespectAutoCloseFlags() = runBlocking {
        val ctx = RuntimeEnvironment.getApplication()
        val triggered = mutableListOf<Pair<String, List<RuleComponent>>>()
        val tapAct = RuleComponent("action.toast", mapOf("text" to JsonPrimitive("tap")))
        val longAct = RuleComponent("action.toast", mapOf("text" to JsonPrimitive("long")))
        val spec = FloatingToolSpec(
            behavior = FloatingToolBehavior(closeOnTap = false, closeOnLongPress = true),
            buttons = listOf(
                FloatingToolButton(
                    id = "b1",
                    label = "操作",
                    tapActions = listOf(tapAct),
                    longPressActions = listOf(longAct),
                ),
            ),
        )
        FloatingToolManager.show(
            ctx,
            FloatingToolManager.formatShowParams("ops", spec),
            adHocRunner = { _, actions, reason, _ -> triggered += reason to actions },
        )

        FloatingToolManager.dispatchButtonTrigger(ctx, "ops", "b1", longPress = false)
        assertTrue("closeOnTap=false must keep floating tool visible", FloatingToolManager.isShowing("ops"))

        FloatingToolManager.dispatchButtonTrigger(ctx, "ops", "b1", longPress = true)
        assertFalse("closeOnLongPress=true must close floating tool immediately", FloatingToolManager.isShowing("ops"))

        // Allow async ExecutionRuntime launch to run
        kotlinx.coroutines.delay(250)
        assertTrue(triggered.any { it.second == listOf(tapAct) })
        assertTrue(triggered.any { it.second == listOf(longAct) })
    }

    @Test
    fun failsCleanlyWhenOverlayPermissionMissing() = runBlocking {
        FloatingToolManager.overlayPermissionOverride = { false }
        val ctx = RuntimeEnvironment.getApplication()
        val res = FloatingToolManager.show(ctx, FloatingToolManager.formatShowParams("x", FloatingToolSpec()))
        assertEquals(StepStatus.FAILURE, res.status)
        assertTrue(res.detail.contains("悬浮窗权限"))
    }

    @Test
    fun overlayDragContainerMovesMonotonicallyInScreenSpaceWithoutOscillation() {
        val ctx = RuntimeEnvironment.getApplication()
        var winX = 200
        var winY = 400
        val moves = mutableListOf<Pair<Int, Int>>()
        var dragEnded = 0
        val container = com.flowglass.demo.system.exec.OverlayDragContainer(
            context = ctx,
            draggable = true,
            currentPosition = { winX to winY },
            onMoveTo = { x, y ->
                winX = x
                winY = y
                moves += x to y
            },
            onDragEnd = { dragEnded++ },
        )

        fun rawEvent(action: Int, rawX: Float, rawY: Float): android.view.MotionEvent =
            android.view.MotionEvent.obtain(0L, 10L, action, rawX, rawY, 0)

        // Down at screen (250, 450)
        assertFalse(container.onInterceptTouchEvent(rawEvent(android.view.MotionEvent.ACTION_DOWN, 250f, 450f)))
        // Small move within touch slop does not intercept (leaves tap/long-press to child button)
        assertFalse(container.onInterceptTouchEvent(rawEvent(android.view.MotionEvent.ACTION_MOVE, 252f, 451f)))
        // Larger move crosses touch slop -> intercepts and moves smoothly in screen space!
        assertTrue(container.onInterceptTouchEvent(rawEvent(android.view.MotionEvent.ACTION_MOVE, 290f, 420f)))
        assertTrue(container.onTouchEvent(rawEvent(android.view.MotionEvent.ACTION_MOVE, 330f, 380f)))
        assertTrue(container.onTouchEvent(rawEvent(android.view.MotionEvent.ACTION_MOVE, 370f, 340f)))
        assertTrue(container.onTouchEvent(rawEvent(android.view.MotionEvent.ACTION_UP, 370f, 340f)))

        assertEquals(
            "Screen-space rawX/rawY drag must move monotonically without bouncing",
            listOf(240 to 370, 280 to 330, 320 to 290),
            moves,
        )
        assertEquals(1, dragEnded)
    }

    @Test
    fun initialPositionSpansFullScreenEdgesFrom0To100Percent() {
        val screenW = 1264
        val screenH = 2780
        val viewW = 264
        val viewH = 180
        // 0% -> top-left exact edge (0, 0)
        assertEquals(0 to 0, FloatingToolManager.initialPositionPx(screenW, screenH, viewW, viewH, 0, 0))
        // 100% -> exact bottom-right edge (screenW - viewW, screenH - viewH)
        assertEquals(1000 to 2600, FloatingToolManager.initialPositionPx(screenW, screenH, viewW, viewH, 100, 100))
        // 50% -> exact visual center
        assertEquals(500 to 1300, FloatingToolManager.initialPositionPx(screenW, screenH, viewW, viewH, 50, 50))
    }
}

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
}

package com.flowglass.demo.ui

import android.app.Application
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Pins the Robolectric timing contract every UI harness in this package must honour.
 *
 * Two failures motivated it:
 *  - a `waitFor` whose Boolean was discarded could return silently on timeout;
 *  - state written outside composition was only visible when a frame happened to deliver
 *    the Compose snapshot apply, which is a timing accident rather than a guarantee.
 *
 * The assertions below lock the replacement behaviour: `await` must fail closed with the
 * caller's message, and `pump()` must deliver snapshot apply notifications like a real frame.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class HarnessTimingContractTest {

    /**
     * The falsifiable core: a condition that never holds must not let `await` return normally.
     * With the old discard-the-boolean pattern this test fails because no exception is thrown.
     */
    @Test
    fun awaitFailsClosedWithTheCallerMessage() {
        ScreenHarness { }.use { h ->
            val failure = try {
                h.await("自定义文案", timeoutMs = 300) { false }
                null
            } catch (error: AssertionError) {
                error
            }
            assertNotNull("条件永不成立时 await 必须抛 AssertionError，不能静默返回", failure)
            assertTrue(
                "AssertionError 必须原样携带调用方文案；实际=${failure?.message}",
                failure!!.message.orEmpty().contains("自定义文案"),
            )
        }
    }

    /** A write outside composition must be applied during `pump()`, observable via the apply hook. */
    @Test
    fun pumpDeliversSnapshotApplyNotificationsForWritesOutsideComposition() {
        val external = mutableStateOf("initial-apply-probe")
        ScreenHarness { BasicText(external.value) }.use { h ->
            // Drain whatever the initial composition left pending, so the only possible apply
            // below is the write we make right before pump().
            Snapshot.sendApplyNotifications()
            var applied = false
            val handle = Snapshot.registerApplyObserver { _, _ -> applied = true }
            try {
                external.value = "apply-probe-${System.nanoTime()}"
                h.pump()
                assertTrue("pump() 必须在本次帧内投递快照 apply 通知", applied)
            } finally {
                handle.dispose()
            }
        }
    }

    /** After `pump()` the same outside-composition write must be visible in the semantics tree. */
    @Test
    fun stateWrittenOutsideCompositionReachesTheSemanticsTreeAfterPump() {
        val external = mutableStateOf("before-pump")
        ScreenHarness { BasicText(external.value) }.use { h ->
            assertTrue("初始文案必须先反映到语义树", h.hasLabel("before-pump"))

            val probe = "after-pump-${System.nanoTime()}"
            external.value = probe
            h.pump()

            assertTrue("组合外写入经 pump 后必须出现在语义树（hasLabel）", h.hasLabel(probe))
            assertTrue(
                "组合外写入经 pump 后必须出现在语义树（texts）；当前文本=${h.texts()}",
                h.texts().contains(probe),
            )
        }
    }
}

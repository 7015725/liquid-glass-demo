package com.flowglass.demo.ui

import android.os.Bundle
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowChoreographer
import org.robolectric.shadows.ShadowDialog
import java.time.Duration

/**
 * Drives the real Compose screens under Robolectric through their accessibility semantics.
 *
 * Runs frame callbacks in bounded steps, including screens with continuous animation.
 */
@OptIn(ExperimentalComposeUiApi::class)
internal class EditorFollowupUiHarness(
    savedState: Bundle? = null,
    content: @Composable () -> Unit,
) : AutoCloseable {
    private val wasPaused = ShadowChoreographer.isPaused()
    private val frameDelay = ShadowChoreographer.getFrameDelay()

    init {
        // Auto-advancing vsync can keep idleFor() draining newly enqueued frames forever.
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
    }

    private val controller = Robolectric.buildActivity(ComponentActivity::class.java)
        .create(savedState).start().resume().visible()
    val activity: ComponentActivity = controller.get()

    init {
        activity.setContent {
            Box(Modifier.fillMaxSize()) { content() }
        }
        pump()
    }

    fun saveState(): Bundle = Bundle().also { controller.saveInstanceState(it) }

    /** Runs the main looper in slices; Robolectric composes and lays out on the main thread. */
    fun pump(cycles: Int = 16) {
        repeat(cycles) {
            // Deliver snapshot applies like a real frame so state written outside composition is
            // visible without relying on Robolectric's implicit frame timing.
            Snapshot.sendApplyNotifications()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(32))
            val decor = activity.window.decorView
            decor.measure(
                View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY),
            )
            decor.layout(0, 0, 1080, 1920)
            roots(decor).forEach { it.measureAndLayoutForTest() }
        }
    }

    /** Pumps until [condition] holds or the timeout expires; returns the final verdict. */
    fun waitFor(timeoutMs: Long = 5_000, condition: () -> Boolean): Boolean {
        val deadline = System.nanoTime() + timeoutMs * 1_000_000
        while (System.nanoTime() < deadline) {
            pump(cycles = 4)
            if (condition()) return true
            Thread.sleep(10)
        }
        pump()
        return condition()
    }

    /**
     * Fails closed: pumps the frame budget until [condition] holds or [timeoutMs] elapses, then
     * asserts with [message]. Unlike [waitFor], a caller can never silently discard the verdict.
     */
    fun await(message: String, timeoutMs: Long = 5_000, condition: () -> Boolean) {
        val deadline = System.nanoTime() + timeoutMs * 1_000_000
        while (System.nanoTime() < deadline) {
            pump(cycles = 4)
            if (condition()) return
            Thread.sleep(10)
        }
        org.junit.Assert.assertTrue(message, condition())
    }

    fun nodes(dialog: Boolean = false): List<SemanticsNode> {
        val view: View = if (dialog) {
            // Absence is a valid outcome for the assertions; only clicks demand a node.
            val shown = ShadowDialog.getLatestDialog() ?: return emptyList()
            if (!shown.isShowing) return emptyList()
            shown.window?.decorView ?: return emptyList()
        } else {
            activity.window.decorView
        }
        return roots(view).flatMap { root ->
            val owner = root.semanticsOwner ?: return@flatMap emptyList()
            val top = owner.unmergedRootSemanticsNode ?: return@flatMap emptyList()
            descendants(top)
        }
    }

    fun hasTag(tag: String, dialog: Boolean = false): Boolean =
        nodes(dialog).any { it.config.getOrNull(SemanticsProperties.TestTag) == tag }

    fun textsInTag(tag: String, dialog: Boolean = false): List<String> =
        descendants(tagged(tag, dialog)).flatMap { it.followupText() }

    fun clickInTag(label: String, tag: String, dialog: Boolean = false) {
        val node = descendants(tagged(tag, dialog)).firstOrNull { it.matches(label) }
            ?: error("找不到「$label」($tag)；当前文本=${textsInTag(tag, dialog)}")
        invokeClick(node)
    }

    private fun tagged(tag: String, dialog: Boolean): SemanticsNode = nodes(dialog)
        .singleOrNull { it.config.getOrNull(SemanticsProperties.TestTag) == tag }
        ?: error("找不到唯一标签 $tag；当前文本=${texts(dialog)}")

    fun hasLabel(label: String, dialog: Boolean = false): Boolean =
        nodes(dialog).any { it.matches(label) }

    fun hasTextContaining(part: String, dialog: Boolean = false): Boolean =
        nodes(dialog).any { node -> (node.followupLabels() + node.followupText()).any { it.contains(part) } }

    fun texts(dialog: Boolean = false): List<String> =
        nodes(dialog).flatMap { it.followupText() }.distinct()

    /** Clicks the node whose label or text equals [label], then its clickable ancestor. */
    fun click(label: String, dialog: Boolean = false) {
        val node = nodes(dialog).firstOrNull { it.matches(label) }
            ?: error("找不到「$label」；当前文本=${texts(dialog)}")
        invokeClick(node)
    }

    private fun invokeClick(node: SemanticsNode) {
        val clickable = generateSequence(node) { it.parent }
            .firstOrNull { it.config.getOrNull(SemanticsActions.OnClick) != null }
            ?: error("「${node.followupText() + node.followupLabels()}」没有可点击祖先")
        requireNotNull(clickable.config[SemanticsActions.OnClick].action).invoke()
        pump()
    }

    override fun close() {
        try {
            activity.setContent { }
            pump(cycles = 4)
            controller.pause().stop().destroy()
            shadowOf(Looper.getMainLooper()).idle()
        } finally {
            ShadowChoreographer.setFrameDelay(frameDelay)
            ShadowChoreographer.setPaused(wasPaused)
        }
    }
}

private fun SemanticsNode.matches(label: String): Boolean =
    label in followupLabels() || label in followupText()

private fun SemanticsNode.followupLabels(): List<String> =
    config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()

private fun SemanticsNode.followupText(): List<String> =
    config.getOrNull(SemanticsProperties.Text)?.map { it.text }.orEmpty()

private fun descendants(node: SemanticsNode): List<SemanticsNode> =
    listOf(node) + node.children.flatMap(::descendants)

private fun roots(view: View): List<ViewRootForTest> =
    (if (view is ViewRootForTest) listOf(view) else emptyList()) +
        (if (view is ViewGroup) (0 until view.childCount).flatMap { roots(view.getChildAt(it)) } else emptyList())

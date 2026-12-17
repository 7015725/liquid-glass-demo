package com.flowglass.demo.ui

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
import androidx.compose.ui.text.AnnotatedString
import org.robolectric.Robolectric
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowChoreographer
import org.robolectric.shadows.ShadowDialog
import java.time.Duration

/**
 * Drives the real Compose screens under Robolectric through their accessibility semantics.
 *
 * The existing editor tests each open-code these helpers; this batch shares one copy so the four
 * lane tests click the same production entry points (a pressable row, a text field's SetText
 * action) instead of calling AppState methods directly.
 */
@OptIn(ExperimentalComposeUiApi::class)
internal class ScreenHarness(
    private val heightPx: Int = 1920,
    private val widthPx: Int = 1080,
    fontScale: Float = 1f,
    content: @Composable () -> Unit,
) : AutoCloseable {
    private val wasPaused = ShadowChoreographer.isPaused()
    private val frameDelay = ShadowChoreographer.getFrameDelay()

    init {
        // The log hero animates continuously. Auto-advancing vsync from every frame can
        // keep idleFor() draining newly enqueued frames forever.
        val dialogsToDismiss = ShadowDialog.getShownDialogs()
        dialogsToDismiss.forEach { runCatching { it.dismiss() } }
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
    }

    private val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
    val activity: ComponentActivity = controller.get()

    init {
        if (fontScale != 1f) {
            val config = activity.resources.configuration
            config.fontScale = fontScale
            activity.resources.updateConfiguration(config, activity.resources.displayMetrics)
        }
        activity.setContent {
            Box(Modifier.fillMaxSize()) { content() }
        }
        pump()
    }

    /** Runs the main looper in slices; Robolectric composes and lays out on the main thread. */
    fun pump(cycles: Int = 16) {
        repeat(cycles) {
            // Deliver snapshot applies like a real frame so state written outside composition is
            // visible without relying on Robolectric's implicit frame timing.
            Snapshot.sendApplyNotifications()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(32))
            val decor = activity.window.decorView
            decor.measure(
                View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(heightPx, View.MeasureSpec.EXACTLY),
            )
            decor.layout(0, 0, widthPx, heightPx)
            roots(decor).forEach { it.measureAndLayoutForTest() }
            // Stock Miuix dialogs/sheets/popups render in a separate dialog window; lay it out too so
            // semantics assertions and clicks can see the native surface.
            val dialogDecorViews = ShadowDialog.getShownDialogs().mapNotNull { it.window?.decorView }
            dialogDecorViews.forEach { dialogDecor ->
                dialogDecor.measure(
                    View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(heightPx, View.MeasureSpec.EXACTLY),
                )
                dialogDecor.layout(0, 0, widthPx, heightPx)
                roots(dialogDecor).forEach { it.measureAndLayoutForTest() }
            }
        }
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

    fun nodes(dialog: Boolean = false): List<SemanticsNode> {
        val views: List<View> = if (dialog) {
            // Absence is a valid outcome for the assertions; only clicks demand a node.
            ShadowDialog.getShownDialogs().mapNotNull { it.window?.decorView }
        } else {
            listOf(activity.window.decorView)
        }
        if (views.isEmpty()) return emptyList()
        return views.flatMap { view ->
            roots(view).flatMap { root ->
                val owner = root.semanticsOwner ?: return@flatMap emptyList()
                val top = owner.unmergedRootSemanticsNode ?: return@flatMap emptyList()
                descendants(top)
            }
        }
    }

    fun hasTag(tag: String, dialog: Boolean = false): Boolean =
        nodes(dialog).any { it.config.getOrNull(SemanticsProperties.TestTag) == tag }

    fun hasLabel(label: String, dialog: Boolean = false): Boolean =
        nodes(dialog).any { it.matches(label) }

    fun hasTextContaining(part: String, dialog: Boolean = false): Boolean =
        nodes(dialog).any { node -> node.labels().any { it.contains(part) } || node.text().any { it.contains(part) } }

    fun texts(dialog: Boolean = false): List<String> =
        nodes(dialog).flatMap { it.text() }.distinct()

    /** Clicks the node whose label or text equals [label], then its clickable ancestor. */
    fun click(label: String, dialog: Boolean = false) {
        val node = nodes(dialog).firstOrNull { it.matches(label) }
            ?: error("找不到「$label」；当前文本=${texts(dialog)}")
        invokeClick(node)
    }

    fun clickTagged(tag: String) {
        val node = nodes().firstOrNull { it.config.getOrNull(SemanticsProperties.TestTag) == tag }
            ?: error("找不到 testTag=$tag")
        invokeClick(node)
    }

    /** Types [text] through the field's own SetText semantics action, as an IME would. */
    fun type(tag: String, text: String, dialog: Boolean = false) {
        val node = nodes(dialog).firstOrNull { it.config.getOrNull(SemanticsProperties.TestTag) == tag }
            ?: error("找不到输入框 testTag=$tag")
        val action = node.config.getOrNull(SemanticsActions.SetText)
            ?: error("$tag 没有 SetText 语义；可用的动作=${node.config.joinToString { it.key.name }}")
        requireNotNull(action.action).invoke(AnnotatedString(text))
        pump()
    }

    /** Text currently displayed by the field carrying [tag]. */
    fun fieldText(tag: String): String {
        val node = nodes().firstOrNull { it.config.getOrNull(SemanticsProperties.TestTag) == tag }
            ?: error("找不到输入框 testTag=$tag")
        return node.config.getOrNull(SemanticsProperties.EditableText)?.text
            ?: node.text().firstOrNull().orEmpty()
    }

    private fun invokeClick(node: SemanticsNode) {
        val clickable = generateSequence(node) { it.parent }
            .firstOrNull { it.config.getOrNull(SemanticsActions.OnClick) != null }
            ?: error("「${node.text() + node.labels()}」没有可点击祖先")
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
    labels().any { it == label } || text().any { it == label }

internal fun SemanticsNode.labels(): List<String> =
    config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()

internal fun SemanticsNode.text(): List<String> =
    config.getOrNull(SemanticsProperties.Text)?.map { it.text }.orEmpty()

private fun descendants(node: SemanticsNode): List<SemanticsNode> =
    listOf(node) + node.children.flatMap(::descendants)

private fun roots(view: View): List<ViewRootForTest> =
    (if (view is ViewRootForTest) listOf(view) else emptyList()) +
        (if (view is ViewGroup) (0 until view.childCount).flatMap { roots(view.getChildAt(it)) } else emptyList())

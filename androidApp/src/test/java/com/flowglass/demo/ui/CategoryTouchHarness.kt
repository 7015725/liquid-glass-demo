package com.flowglass.demo.ui

import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull

@OptIn(ExperimentalComposeUiApi::class)
internal fun ScreenHarness.touch(node: SemanticsNode, long: Boolean = false) {
    val point = node.boundsInRoot.center
    val start = SystemClock.uptimeMillis()
    sendTouch(start, MotionEvent.ACTION_DOWN, point)
    pump(if (long) 24 else 1)
    if (long) { Thread.sleep(650); pump(4) }
    sendTouch(start, MotionEvent.ACTION_UP, point)
    pump()
}
@OptIn(ExperimentalComposeUiApi::class)
internal fun ScreenHarness.sendTouch(start: Long, action: Int, point: Offset) {
    fun roots(v: View): List<View> = if (v is ViewRootForTest) listOf(v) else if (v is ViewGroup)
        (0 until v.childCount).flatMap { roots(v.getChildAt(it)) } else emptyList()
    val event = MotionEvent.obtain(start, SystemClock.uptimeMillis(), action, point.x, point.y, 0)
    try { roots(activity.window.decorView).single().dispatchTouchEvent(event) } finally { event.recycle() }
}
internal fun ScreenHarness.tagNode(tag: String, dialog: Boolean = false): SemanticsNode = nodes(dialog).single {
    it.config.getOrNull(SemanticsProperties.TestTag) == tag
}
internal fun ScreenHarness.labelNode(label: String): SemanticsNode = nodes().last { label in it.labels() }

internal fun ScreenHarness.dragCategoryBar(auto: Boolean, towardEnd: Boolean) {
    val viewport = tagNode("category-bar-${if (auto) "auto" else "onetap"}").boundsInRoot
    val a = Offset(viewport.right - 12f, viewport.center.y)
    val b = Offset(viewport.left + 12f, viewport.center.y)
    val start = if (towardEnd) a else b
    val end = if (towardEnd) b else a
    repeat(5) {
        val down = SystemClock.uptimeMillis()
        sendTouch(down, MotionEvent.ACTION_DOWN, start)
        repeat(8) { step -> pump(1); sendTouch(down, MotionEvent.ACTION_MOVE, start + (end - start) * ((step + 1) / 8f)) }
        sendTouch(down, MotionEvent.ACTION_UP, end); pump()
    }
}

/** Dispatches Android's real accessibility long-click, not the Compose callback directly. */
@OptIn(ExperimentalComposeUiApi::class)
internal fun ScreenHarness.accessibilityLongPress(node: SemanticsNode) {
    val target = generateSequence(node) { it.parent }.first {
        it.config.getOrNull(androidx.compose.ui.semantics.SemanticsActions.OnLongClick) != null
    }
    fun roots(v: View): List<View> = if (v is ViewRootForTest) listOf(v) else if (v is ViewGroup)
        (0 until v.childCount).flatMap { roots(v.getChildAt(it)) } else emptyList()
    val provider = requireNotNull(roots(activity.window.decorView).single().accessibilityNodeProvider)
    check(provider.performAction(target.id, android.view.accessibility.AccessibilityNodeInfo.ACTION_LONG_CLICK, null))
    pump()
}

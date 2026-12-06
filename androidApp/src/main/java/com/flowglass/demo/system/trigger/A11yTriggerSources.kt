package com.flowglass.demo.system.trigger

import android.content.Context
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.flowglass.demo.system.AccessibilityFocus
import com.flowglass.demo.system.FlowAccessibilityService
import com.flowglass.demo.system.Perms
import com.flowglass.engine.trigger.TriggerKinds
import com.flowglass.engine.trigger.TriggerRule
import com.flowglass.engine.trigger.TriggerSource
import com.flowglass.engine.trigger.TriggerTypes
import kotlinx.serialization.json.JsonPrimitive

/**
 * Tracks which application window currently has focus. The accessibility service reports the
 * focused window; this watcher turns the first sample into a baseline and then emits a lost /
 * gained pair whenever the package or title changes.
 */
internal class WindowFocusWatcher(
    private val context: Context,
    private val emit: TriggerEmit,
) {
    private var last: AccessibilityFocus? = null

    private val listener: (AccessibilityFocus) -> Unit = focusL@{ focus ->
        val packageName = focus.packageName?.trim().orEmpty()
        val title = focus.title?.trim().orEmpty()
        if (packageName.isEmpty() && title.isEmpty()) return@focusL
        val previous = last
        if (previous?.packageName == packageName && previous.title == title) return@focusL
        last = AccessibilityFocus(packageName, title)
        // The first sample is the current focus, not an edge: establish a baseline and wait for
        // the next real transition.
        if (previous == null) return@focusL
        emitFocus("lost", previous)
        emitFocus("gained", AccessibilityFocus(packageName, title))
    }

    fun start() {
        FlowAccessibilityService.addWindowFocusListener(listener)
    }

    fun stop() {
        FlowAccessibilityService.removeWindowFocusListener(listener)
        last = null
    }

    fun isListening(): Boolean =
        Perms.isA11yEnabled(context) && FlowAccessibilityService.hasWindowFocusListener(listener)

    private fun emitFocus(state: String, focus: AccessibilityFocus) {
        emit(
            TriggerKinds.WINDOW_FOCUS,
            TriggerSource.A11Y,
            mapOf(
                "app" to focus.packageName.orEmpty(),
                "window.title" to focus.title.orEmpty(),
                "window.state" to state,
            ),
        )
    }
}

/**
 * Scans the active accessibility window for the node filters used by enabled rules. Scans are
 * throttled, bounded, and deduplicated by node fingerprint so a static page cannot fire a rule on
 * every content update.
 */
internal class ScreenNodeWatcher(
    private val context: Context,
    private val emit: TriggerEmit,
) {
    private data class NodeSpec(
        val text: String,
        val viewId: String,
        val packageName: String,
        val mode: String,
    )

    private var specs: List<NodeSpec> = emptyList()
    private val recent = LinkedHashMap<String, Long>()
    private var lastScanAt = 0L

    private val listener: (AccessibilityNodeInfo, AccessibilityEvent) -> Unit = { root, _ ->
        scan(root)
    }

    fun start() {
        FlowAccessibilityService.addNodeListener(listener)
    }

    fun stop() {
        FlowAccessibilityService.removeNodeListener(listener)
        specs = emptyList()
        recent.clear()
        lastScanAt = 0L
    }

    fun isListening(): Boolean =
        Perms.isA11yEnabled(context) && FlowAccessibilityService.hasNodeListener(listener)

    /** Called whenever the rule set changes; only SCREEN_NODE triggers contribute filters. */
    fun sync(rules: List<TriggerRule>) {
        specs = rules.asSequence()
            .filter { it.enabled }
            .flatMap { it.triggers.asSequence() }
            .filter { it.typeId == TriggerTypes.SCREEN_NODE }
            .mapNotNull { component ->
                fun value(key: String) = (component.params[key] as? JsonPrimitive)?.content?.trim().orEmpty()
                val text = value("text")
                val viewId = value("viewId")
                if (text.isEmpty() && viewId.isEmpty()) {
                    null
                } else {
                    NodeSpec(text, viewId, value("package"), value("matchMode").ifEmpty { "contains" })
                }
            }
            .take(MAX_SPECS)
            .toList()
    }

    private fun scan(root: AccessibilityNodeInfo) {
        if (specs.isEmpty()) return
        val now = android.os.SystemClock.uptimeMillis()
        if (now - lastScanAt < MIN_SCAN_INTERVAL_MS) return
        lastScanAt = now

        val queue = ArrayDeque<Pair<AccessibilityNodeInfo, Int>>()
        queue.addLast(root to 0)
        var visited = 0
        while (queue.isNotEmpty() && visited < MAX_NODES) {
            val (node, depth) = queue.removeFirst()
            visited++
            inspect(node)
            if (depth < MAX_DEPTH) {
                for (index in 0 until node.childCount) {
                    runCatching { node.getChild(index) }.getOrNull()?.let { child ->
                        queue.addLast(child to depth + 1)
                    }
                }
            }
        }
        pruneRecent(now)
    }

    private fun inspect(node: AccessibilityNodeInfo) {
        val text = node.text?.toString()?.trim().orEmpty()
            .ifEmpty { node.contentDescription?.toString()?.trim().orEmpty() }
        val viewId = node.viewIdResourceName.orEmpty()
        if (text.isEmpty() && viewId.isEmpty()) return
        val packageName = node.packageName?.toString().orEmpty()
        val className = node.className?.toString().orEmpty()
        val spec = specs.firstOrNull { it.matches(text, viewId, packageName) } ?: return

        val fingerprint = "$packageName|$viewId|$className|$text"
        val now = android.os.SystemClock.uptimeMillis()
        val previous = recent[fingerprint]
        if (previous != null && now - previous < DEDUPE_MS) return
        recent[fingerprint] = now
        emit(
            TriggerKinds.SCREEN_NODE,
            TriggerSource.A11Y,
            mapOf(
                "node.text" to text,
                "node.viewId" to viewId,
                "node.class" to className,
                "node.package" to packageName,
            ),
        )
    }

    private fun pruneRecent(now: Long) {
        recent.entries.removeAll { now - it.value > DEDUPE_MS }
        while (recent.size > MAX_RECENT) {
            recent.remove(recent.keys.first())
        }
    }

    private fun NodeSpec.matches(text: String, viewId: String, packageName: String): Boolean {
        if (this.packageName.isNotEmpty() && this.packageName != packageName) return false
        if (this.text.isNotEmpty() && !match(this.text, text, mode)) return false
        if (this.viewId.isNotEmpty() && !match(this.viewId, viewId, mode)) return false
        return true
    }

    private fun match(pattern: String, value: String, mode: String): Boolean = when (mode) {
        "regex" -> runCatching {
            Regex(pattern, RegexOption.IGNORE_CASE).containsMatchIn(value)
        }.getOrDefault(false)
        "exact" -> value.equals(pattern, ignoreCase = true)
        else -> value.contains(pattern, ignoreCase = true)
    }

    private companion object {
        const val MAX_NODES = 300
        const val MAX_DEPTH = 12
        const val MAX_SPECS = 16
        const val MAX_RECENT = 64
        const val MIN_SCAN_INTERVAL_MS = 400L
        const val DEDUPE_MS = 5_000L
    }
}

package com.flowglass.demo.system.trigger

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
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
        val textRegex: Regex? = null,
        val viewIdRegex: Regex? = null,
    )

    @Volatile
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
            .filter { it.enabled && it.typeId == TriggerTypes.SCREEN_NODE }
            .mapNotNull { component ->
                fun value(key: String) = (component.params[key] as? JsonPrimitive)?.content?.trim().orEmpty()
                val text = value("text")
                val viewId = value("viewId")
                if (text.isEmpty() && viewId.isEmpty()) {
                    null
                } else {
                    val mode = value("matchMode").ifEmpty { "contains" }
                    val textRegex = if (mode == "regex" && text.isNotEmpty()) compileRegex(text) else null
                    val viewIdRegex = if (mode == "regex" && viewId.isNotEmpty()) compileRegex(viewId) else null
                    if (mode == "regex" && ((text.isNotEmpty() && textRegex == null) || (viewId.isNotEmpty() && viewIdRegex == null))) {
                        null
                    } else {
                        NodeSpec(text, viewId, value("package"), mode, textRegex, viewIdRegex)
                    }
                }
            }
            .take(MAX_SPECS)
            .toList()
    }

    private fun compileRegex(pattern: String): Regex? {
        if (pattern.length > MAX_REGEX_LENGTH) return null
        return runCatching { Regex(pattern, RegexOption.IGNORE_CASE) }.getOrNull()
    }

    private fun scan(root: AccessibilityNodeInfo) {
        val currentSpecs = specs
        if (currentSpecs.isEmpty()) return
        val now = android.os.SystemClock.uptimeMillis()
        if (now - lastScanAt < MIN_SCAN_INTERVAL_MS) return
        lastScanAt = now

        val queue = ArrayDeque<Pair<AccessibilityNodeInfo, Int>>()
        queue.addLast(root to 0)
        var visited = 0
        while (queue.isNotEmpty() && visited < MAX_NODES) {
            val (node, depth) = queue.removeFirst()
            visited++
            inspect(node, currentSpecs)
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

    private fun inspect(node: AccessibilityNodeInfo, currentSpecs: List<NodeSpec>) {
        val text = node.text?.toString()?.trim().orEmpty()
            .ifEmpty { node.contentDescription?.toString()?.trim().orEmpty() }
        val viewId = node.viewIdResourceName.orEmpty()
        if (text.isEmpty() && viewId.isEmpty()) return
        val packageName = node.packageName?.toString().orEmpty()
        val className = node.className?.toString().orEmpty()
        val spec = currentSpecs.firstOrNull { it.matches(text, viewId, packageName) } ?: return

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
        if (this.text.isNotEmpty() && !match(this.text, this.textRegex, text, mode)) return false
        if (this.viewId.isNotEmpty() && !match(this.viewId, this.viewIdRegex, viewId, mode)) return false
        return true
    }

    private fun match(pattern: String, compiled: Regex?, value: String, mode: String): Boolean = when (mode) {
        "regex" -> compiled?.containsMatchIn(value) == true
        "exact" -> value.equals(pattern, ignoreCase = true)
        else -> value.contains(pattern, ignoreCase = true)
    }

    private companion object {
        const val MAX_NODES = 300
        const val MAX_DEPTH = 12
        const val MAX_SPECS = 16
        const val MAX_RECENT = 64
        const val MAX_REGEX_LENGTH = 512
        const val MIN_SCAN_INTERVAL_MS = 400L
        const val DEDUPE_MS = 5_000L
    }
}

/**
 * Turns accessibility click events into QS-tile, launcher-shortcut and generic UI-click events.
 * Scope is derived from the source package so the engine can apply different filters without the
 * watcher knowing the rule set.
 */
internal class UiClickWatcher(
    private val context: Context,
    private val emit: TriggerEmit,
) {
    private val homePackage: String by lazy {
        runCatching {
            val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            context.packageManager.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)
                ?.activityInfo?.packageName
        }.getOrNull().orEmpty()
    }
    @Volatile
    private var scopes: Set<String> = emptySet()

    /** Only observes scopes used by an enabled rule; avoids dispatching every app click. */
    fun sync(rules: List<TriggerRule>) {
        scopes = rules.asSequence()
            .filter { it.enabled }
            .flatMap { it.triggers.asSequence() }
            .filter { it.enabled }
            .mapNotNull { trigger ->
                when (trigger.typeId) {
                    TriggerTypes.QS_TILE -> "systemui"
                    TriggerTypes.MENU_ACTION -> "app"
                    TriggerTypes.SHORTCUT -> "launcher"
                    else -> null
                }
            }
            .toSet()
    }

    private val listener: (AccessibilityEvent, AccessibilityNodeInfo?) -> Unit =
        clickL@{ event, source ->
        val packageName = event.packageName?.toString()
            ?: source?.packageName?.toString().orEmpty()
        if (packageName.isEmpty() || packageName == context.packageName) return@clickL
        val scope = when {
            packageName == "com.android.systemui" -> "systemui"
            packageName == homePackage -> "launcher"
            else -> "app"
        }
        if (scope !in scopes) return@clickL
        val eventText = event.text
            ?.mapNotNull { it?.toString()?.trim()?.takeIf(String::isNotEmpty) }
            ?.joinToString(" ")
            .orEmpty()
        val text = eventText
            .ifEmpty { source?.text?.toString()?.trim().orEmpty() }
            .ifEmpty { source?.contentDescription?.toString()?.trim().orEmpty() }
        val viewId = source?.viewIdResourceName.orEmpty()
        if (text.isEmpty() && viewId.isEmpty()) return@clickL
        val className = event.className?.toString().orEmpty()
            .ifEmpty { source?.className?.toString().orEmpty() }
        val kind = when (scope) {
            "systemui" -> TriggerKinds.QS_TILE
            "launcher" -> TriggerKinds.SHORTCUT
            else -> TriggerKinds.MENU_ACTION
        }
        emit(
            kind,
            TriggerSource.A11Y,
            mapOf(
                "click.scope" to scope,
                "click.package" to packageName,
                "click.text" to text.take(MAX_TEXT_CHARS),
                "click.viewId" to viewId,
                "click.class" to className,
            ),
        )
    }

    fun start() {
        FlowAccessibilityService.addClickListener(listener)
    }

    fun stop() {
        FlowAccessibilityService.removeClickListener(listener)
        scopes = emptySet()
    }

    fun isListening(): Boolean =
        Perms.isA11yEnabled(context) && FlowAccessibilityService.hasClickListener(listener)

    private companion object {
        const val MAX_TEXT_CHARS = 256
    }
}

/**
 * Scans the active window for URL-like text in the configured browser packages. Only visible node
 * text is read; the watcher does not request page content or network state.
 */
internal class BrowserUrlWatcher(
    private val context: Context,
    private val emit: TriggerEmit,
) {
    private data class Spec(val packageName: String)

    @Volatile
    private var specs: List<Spec> = emptyList()
    private var lastScanAt = 0L
    private val lastUrlByPackage = mutableMapOf<String, String>()

    private val listener: (AccessibilityNodeInfo, AccessibilityEvent) -> Unit = { root, _ ->
        scan(root)
    }

    fun start() {
        FlowAccessibilityService.addNodeListener(listener)
    }

    fun stop() {
        FlowAccessibilityService.removeNodeListener(listener)
        specs = emptyList()
        lastUrlByPackage.clear()
        lastScanAt = 0L
    }

    fun isListening(): Boolean =
        Perms.isA11yEnabled(context) && FlowAccessibilityService.hasNodeListener(listener)

    fun sync(rules: List<TriggerRule>) {
        specs = rules.asSequence()
            .filter { it.enabled }
            .flatMap { it.triggers.asSequence() }
            .filter { it.enabled && it.typeId == TriggerTypes.BROWSER_URL }
            .mapNotNull { component ->
                val packageName = (component.params["package"] as? JsonPrimitive)?.content?.trim().orEmpty()
                packageName.takeIf { it.isNotEmpty() }?.let { Spec(it) }
            }
            .distinct()
            .take(MAX_SPECS)
            .toList()
    }

    private fun scan(root: AccessibilityNodeInfo) {
        if (specs.isEmpty()) return
        val now = android.os.SystemClock.uptimeMillis()
        if (now - lastScanAt < MIN_SCAN_INTERVAL_MS) return
        lastScanAt = now
        val packages = specs.map { it.packageName }.toSet()

        val queue = ArrayDeque<Pair<AccessibilityNodeInfo, Int>>()
        queue.addLast(root to 0)
        var visited = 0
        while (queue.isNotEmpty() && visited < MAX_NODES) {
            val (node, depth) = queue.removeFirst()
            visited++
            inspect(node, packages)
            if (depth < MAX_DEPTH) {
                for (index in 0 until node.childCount) {
                    runCatching { node.getChild(index) }.getOrNull()?.let { child ->
                        queue.addLast(child to depth + 1)
                    }
                }
            }
        }
    }

    private fun inspect(node: AccessibilityNodeInfo, packages: Set<String>) {
        val packageName = node.packageName?.toString().orEmpty()
        if (packageName !in packages) return
        val text = node.text?.toString()?.trim().orEmpty()
            .ifEmpty { node.contentDescription?.toString()?.trim().orEmpty() }
        if (text.isEmpty() || text.length > MAX_URL_CHARS) return
        val viewId = node.viewIdResourceName.orEmpty()
        val className = node.className?.toString().orEmpty()
        val looksLikeBar = viewId.contains("url", true) ||
            viewId.contains("omnibox", true) ||
            viewId.contains("address", true) ||
            className.contains("EditText", true)
        if (!looksLikeBar && !text.startsWith("http://", true) && !text.startsWith("https://", true)) {
            return
        }
        if (!URL_PATTERN.matches(text)) return
        if (lastUrlByPackage[packageName] == text) return
        lastUrlByPackage[packageName] = text
        emit(
            TriggerKinds.BROWSER_URL,
            TriggerSource.A11Y,
            mapOf(
                "url.url" to text,
                "url.package" to packageName,
                "url.viewId" to viewId,
            ),
        )
    }

    private companion object {
        const val MAX_NODES = 300
        const val MAX_DEPTH = 12
        const val MAX_SPECS = 8
        const val MAX_URL_CHARS = 2_048
        const val MIN_SCAN_INTERVAL_MS = 500L
        val URL_PATTERN = Regex(
            """^(https?://)?(www\.)?[a-zA-Z0-9][a-zA-Z0-9\-.]*\.[a-zA-Z]{2,}(:\d+)?(/[^\s]*)?$""",
        )
    }
}

/**
 * Normal-layer observer for soft-keyboard visibility via [FlowAccessibilityService].
 *
 * Works both as the fallback when LSPosed is unavailable and as an immediate runtime observer
 * alongside the system_server hook (cross-source edges are deduplicated in [TriggerHost]).
 */
internal class ImeVisibilityWatcher(
    private val emit: (String, TriggerSource, Map<String, String>) -> Unit,
) {
    private var started = false
    private val listener: (Boolean, String) -> Unit = { visible, packageName ->
        val state = if (visible) "shown" else "hidden"
        emit(
            TriggerKinds.IME_VISIBILITY,
            TriggerSource.A11Y,
            mapOf(
                "app" to packageName.ifBlank { "android" },
                "event" to state,
                "ime.state" to state,
            ),
        )
    }

    fun start() {
        if (started) return
        started = true
        FlowAccessibilityService.addImeVisibilityListener(listener)
    }

    fun stop() {
        if (!started) return
        started = false
        FlowAccessibilityService.removeImeVisibilityListener(listener)
    }

    internal fun isListening(): Boolean = started && FlowAccessibilityService.hasImeVisibilityListener(listener)
}

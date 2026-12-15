package com.flowglass.demo.system.floatingtool

import android.content.Context
import android.provider.Settings
import android.view.Gravity
import android.view.WindowManager
import android.widget.Toast
import com.flowglass.demo.system.exec.ExecutionRuntime
import com.flowglass.demo.system.exec.OverlayHost
import com.flowglass.demo.system.exec.StepStatus
import com.flowglass.demo.system.exec.TaskOutcome
import com.flowglass.demo.ui.AppRuntime
import com.flowglass.engine.BuiltInComponents
import com.flowglass.engine.FloatingToolButton
import com.flowglass.engine.FloatingToolCodec
import com.flowglass.engine.FloatingToolSpec
import com.flowglass.engine.ParamExpansion
import com.flowglass.engine.ParamTemplate
import com.flowglass.engine.ParameterCodec
import com.flowglass.engine.RuleComponent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonPrimitive
import kotlin.math.roundToInt

internal interface FloatingToolWindowHandle {
    fun currentPosition(): Pair<Int, Int>
    fun currentSize(): Pair<Int, Int>
    fun updatePosition(x: Int, y: Int, clampToScreen: Boolean = true)
    fun hide()
}

internal fun interface FloatingToolWindowFactory {
    fun createAndShow(
        context: Context,
        spec: FloatingToolSpec,
        initialX: Int,
        initialY: Int,
        onTap: (FloatingToolButton) -> Unit,
        onLongPress: (FloatingToolButton) -> Unit,
        onDragBy: (Float, Float) -> Unit,
        onDragEnd: () -> Unit,
        onDismissed: () -> Unit,
    ): FloatingToolWindowHandle?
}

/**
 * Multi-instance runtime manager for dynamic floating button tools (`action.show_floating_tool`
 * and `action.close_floating_tool`), indexed by unique tag ID.
 */
internal object FloatingToolManager {
    const val PREVIEW_TAG = "__floating_tool_preview__"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val instances = linkedMapOf<String, Instance>()

    /** Test seam for unit tests without needing real WindowManager views. */
    @Volatile
    internal var overlayPermissionOverride: (() -> Boolean)? = null

    /** Test seam for injecting fake window handles. */
    @Volatile
    internal var windowFactoryOverride: FloatingToolWindowFactory? = null

    private data class Instance(
        val tag: String,
        val spec: FloatingToolSpec,
        val handle: FloatingToolWindowHandle,
        val capturedVariables: Map<String, Any?>,
        val sourceCmdId: Long,
        val sourceCmdTitle: String,
        val adHocRunner: (suspend (String, List<RuleComponent>, String, Map<String, Any?>) -> Unit)?,
        var autoCloseJob: Job? = null,
    )

    fun activeTags(): Set<String> = synchronized(instances) { instances.keys.toSet() }

    fun isShowing(tag: String): Boolean = synchronized(instances) { tag in instances }

    fun closeAllForTest() {
        val snapshot = synchronized(instances) {
            val list = instances.values.toList()
            instances.clear()
            list
        }
        snapshot.forEach {
            it.autoCloseJob?.cancel()
            it.handle.hide()
        }
    }

    suspend fun show(
        context: Context,
        rawParam: String,
        capturedVariables: Map<String, Any?> = emptyMap(),
        sourceCmdId: Long = 0L,
        sourceCmdTitle: String = "",
        adHocRunner: (suspend (String, List<RuleComponent>, String, Map<String, Any?>) -> Unit)? = null,
    ): TaskOutcome {
        val app = context.applicationContext
        if (!hasOverlayPermission(app)) {
            return TaskOutcome(StepStatus.FAILURE, "缺少悬浮窗权限，请先在设置中授权")
        }
        val (rawTag, rawConfig) = parseShowParams(rawParam)
        val expandedTag = ParamTemplate.expand(rawTag, capturedVariables, ParamExpansion.PLAIN)
            .trim()
            .ifEmpty { "default" }
        val baseSpec = FloatingToolCodec.decodeOrDefault(rawConfig)
        val expandedSpec = FloatingToolCodec.expandDisplayLabels(baseSpec, capturedVariables).sanitized()

        return withContext(Dispatchers.Main.immediate) {
            val existing = synchronized(instances) { instances.remove(expandedTag) }
            val preservedPos = existing?.handle?.currentPosition()
            existing?.autoCloseJob?.cancel()
            existing?.handle?.hide()

            val (initX, initY) = preservedPos ?: initialPositionPx(app, expandedSpec)
            val created = showWindow(
                app = app,
                tag = expandedTag,
                spec = expandedSpec,
                initialX = initX,
                initialY = initY,
                capturedVariables = capturedVariables,
                sourceCmdId = sourceCmdId,
                sourceCmdTitle = sourceCmdTitle,
                adHocRunner = adHocRunner,
            )
            if (created) {
                val verb = if (existing != null) "已更新" else "已显示"
                TaskOutcome(
                    StepStatus.SUCCESS,
                    "${verb}悬浮工具：$expandedTag（${expandedSpec.buttons.size} 个按钮）",
                    outputs = mapOf("floating_tool.tag" to expandedTag),
                )
            } else {
                TaskOutcome(StepStatus.FAILURE, "无法显示悬浮工具：$expandedTag（系统拒绝或窗口初始化失败）")
            }
        }
    }

    /** Live preview from the floating tool editor using the exact same renderer & drag behavior. */
    fun showPreview(context: Context, spec: FloatingToolSpec): Boolean {
        val app = context.applicationContext
        if (!hasOverlayPermission(app)) return false
        val clean = spec.sanitized()
        val existing = synchronized(instances) { instances.remove(PREVIEW_TAG) }
        existing?.autoCloseJob?.cancel()
        existing?.handle?.hide()
        val (initX, initY) = initialPositionPx(app, clean)
        return showWindow(
            app = app,
            tag = PREVIEW_TAG,
            spec = clean,
            initialX = initX,
            initialY = initY,
            capturedVariables = emptyMap(),
            sourceCmdId = 0L,
            sourceCmdTitle = "悬浮工具预览",
            adHocRunner = null,
            previewToast = true,
        )
    }

    fun hidePreview() {
        val existing = synchronized(instances) { instances.remove(PREVIEW_TAG) } ?: return
        existing.autoCloseJob?.cancel()
        existing.handle.hide()
    }

    suspend fun close(context: Context, rawParam: String): TaskOutcome {
        val tag = rawParam.trim()
        return withContext(Dispatchers.Main.immediate) {
            if (tag.isEmpty()) {
                val all = synchronized(instances) {
                    val list = instances.values.toList()
                    instances.clear()
                    list
                }
                all.forEach {
                    it.autoCloseJob?.cancel()
                    it.handle.hide()
                }
                val detail = if (all.isEmpty()) "没有运行中的悬浮工具" else "已关闭全部悬浮工具（${all.size} 个）"
                TaskOutcome(
                    StepStatus.SUCCESS,
                    detail,
                    outputs = mapOf("floating_tool.closed_count" to all.size),
                )
            } else {
                val target = synchronized(instances) { instances.remove(tag) }
                if (target == null) {
                    TaskOutcome(
                        StepStatus.SUCCESS,
                        "未找到运行中的悬浮工具：$tag",
                        outputs = mapOf("floating_tool.closed_count" to 0),
                    )
                } else {
                    target.autoCloseJob?.cancel()
                    target.handle.hide()
                    TaskOutcome(
                        StepStatus.SUCCESS,
                        "已关闭悬浮工具：$tag",
                        outputs = mapOf("floating_tool.closed_count" to 1),
                    )
                }
            }
        }
    }

    /** Test/UI helper to simulate a button tap or long-press on a live instance. */
    internal fun dispatchButtonTrigger(context: Context, tag: String, buttonId: String, longPress: Boolean) {
        val instance = synchronized(instances) { instances[tag] } ?: return
        val button = instance.spec.buttons.firstOrNull { it.id == buttonId } ?: return
        handleButtonTrigger(context.applicationContext, instance, button, longPress, previewToast = false)
    }

    private fun showWindow(
        app: Context,
        tag: String,
        spec: FloatingToolSpec,
        initialX: Int,
        initialY: Int,
        capturedVariables: Map<String, Any?>,
        sourceCmdId: Long,
        sourceCmdTitle: String,
        adHocRunner: (suspend (String, List<RuleComponent>, String, Map<String, Any?>) -> Unit)?,
        previewToast: Boolean = false,
    ): Boolean {
        var holderRef: Instance? = null
        val factory = windowFactoryOverride ?: defaultWindowFactory()
        val handle = factory.createAndShow(
            context = app,
            spec = spec,
            initialX = initialX,
            initialY = initialY,
            onTap = { btn ->
                holderRef?.let { handleButtonTrigger(app, it, btn, longPress = false, previewToast = previewToast) }
            },
            onLongPress = { btn ->
                holderRef?.let { handleButtonTrigger(app, it, btn, longPress = true, previewToast = previewToast) }
            },
            onDragBy = { dx, dy ->
                val inst = holderRef ?: return@createAndShow
                val (cx, cy) = inst.handle.currentPosition()
                inst.handle.updatePosition((cx + dx).roundToInt(), (cy + dy).roundToInt(), clampToScreen = true)
            },
            onDragEnd = {
                val inst = holderRef ?: return@createAndShow
                if (!inst.spec.behavior.edgeSnap) return@createAndShow
                val (cx, cy) = inst.handle.currentPosition()
                val (vw, _) = inst.handle.currentSize()
                val (screenW, _) = fullScreenSize(app)
                val margin = (8f * app.resources.displayMetrics.density).roundToInt()
                val centerX = cx + vw / 2
                val targetX = if (centerX < screenW / 2) margin else (screenW - vw - margin).coerceAtLeast(0)
                inst.handle.updatePosition(targetX, cy, clampToScreen = true)
            },
            onDismissed = {
                synchronized(instances) {
                    if (instances[tag] === holderRef) {
                        instances.remove(tag)
                    }
                }
                holderRef?.autoCloseJob?.cancel()
            },
        ) ?: return false

        val instance = Instance(
            tag = tag,
            spec = spec,
            handle = handle,
            capturedVariables = capturedVariables,
            sourceCmdId = sourceCmdId,
            sourceCmdTitle = sourceCmdTitle,
            adHocRunner = adHocRunner,
        )
        holderRef = instance

        if (spec.behavior.autoCloseSeconds > 0) {
            instance.autoCloseJob = scope.launch {
                delay(spec.behavior.autoCloseSeconds * 1_000L)
                val removed = synchronized(instances) {
                    if (instances[tag] === instance) instances.remove(tag) else null
                }
                removed?.handle?.hide()
            }
        }
        synchronized(instances) { instances[tag] = instance }
        return true
    }

    private fun handleButtonTrigger(
        app: Context,
        instance: Instance,
        button: FloatingToolButton,
        longPress: Boolean,
        previewToast: Boolean,
    ) {
        val kindLabel = if (longPress) "长按" else "单击"
        val actions = if (longPress) button.longPressActions else button.tapActions
        val shouldClose = if (longPress) {
            instance.spec.behavior.closeOnLongPress
        } else {
            instance.spec.behavior.closeOnTap
        }

        if (previewToast) {
            val msg = if (actions.isEmpty()) {
                "预览${kindLabel}「${button.label}」（未配置动作）"
            } else {
                "预览${kindLabel}「${button.label}」（含 ${actions.size} 步动作）"
            }
            Toast.makeText(app, msg, Toast.LENGTH_SHORT).show()
            if (shouldClose) hidePreview()
            return
        }

        if (shouldClose) {
            val removed = synchronized(instances) {
                if (instances[instance.tag] === instance) instances.remove(instance.tag) else null
            }
            removed?.autoCloseJob?.cancel()
            removed?.handle?.hide()
        }

        if (actions.isEmpty()) return

        val title = "${instance.sourceCmdTitle.ifBlank { "悬浮工具" }} · ${button.label.ifBlank { "按钮" }}"
        val reason = "悬浮工具(${instance.tag}) · $kindLabel"
        ExecutionRuntime.scope.launch {
            if (shouldClose) delay(120)
            val runner = instance.adHocRunner
            if (runner != null) {
                runner(title, actions, reason, instance.capturedVariables)
            } else {
                val state = withContext(Dispatchers.IO) { AppRuntime.of(app).load() }
                state.runAdHocActions(
                    title = title,
                    sourceCmdId = instance.sourceCmdId,
                    actions = actions,
                    reason = reason,
                    capturedVariables = instance.capturedVariables,
                )
            }
        }
    }

    private fun defaultWindowFactory(): FloatingToolWindowFactory = FloatingToolWindowFactory {
        context, spec, initialX, initialY, onTap, onLongPress, onDragBy, onDragEnd, onDismissed ->
        val flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED
        val host = OverlayHost(
            context = context,
            width = WindowManager.LayoutParams.WRAP_CONTENT,
            height = WindowManager.LayoutParams.WRAP_CONTENT,
            gravity = Gravity.TOP or Gravity.START,
            flags = flags,
            dimAmount = 0f,
            xOffset = initialX,
            yOffset = initialY,
            draggable = spec.behavior.draggable,
            fullScreenBounds = true,
            initialXPercent = spec.behavior.initialXPercent,
            initialYPercent = spec.behavior.initialYPercent,
            onDragEnd = onDragEnd,
            onDismissed = onDismissed,
        ) { _ ->
            FloatingToolOverlayContent(
                spec = spec,
                previewMode = false,
                onTapButton = onTap,
                onLongPressButton = onLongPress,
            )
        }
        if (!host.show()) return@FloatingToolWindowFactory null
        object : FloatingToolWindowHandle {
            override fun currentPosition(): Pair<Int, Int> = host.currentPosition()
            override fun currentSize(): Pair<Int, Int> = host.currentSize()
            override fun updatePosition(x: Int, y: Int, clampToScreen: Boolean) =
                host.updatePosition(x, y, clampToScreen)
            override fun hide() = host.hide()
        }
    }

    private fun hasOverlayPermission(app: Context): Boolean =
        overlayPermissionOverride?.invoke() ?: Settings.canDrawOverlays(app)

    private fun fullScreenSize(app: Context): Pair<Int, Int> {
        val wm = app.getSystemService(WindowManager::class.java)
        if (wm != null) {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
                val bounds = wm.currentWindowMetrics.bounds
                if (bounds.width() > 0 && bounds.height() > 0) {
                    return bounds.width() to bounds.height()
                }
            } else {
                val size = android.graphics.Point()
                @Suppress("DEPRECATION")
                wm.defaultDisplay?.getRealSize(size)
                if (size.x > 0 && size.y > 0) {
                    return size.x to size.y
                }
            }
        }
        val dm = app.resources.displayMetrics
        return dm.widthPixels to dm.heightPixels
    }

    internal fun initialPositionPx(
        screenW: Int,
        screenH: Int,
        viewW: Int,
        viewH: Int,
        xPercent: Int,
        yPercent: Int,
    ): Pair<Int, Int> {
        val maxX = (screenW - viewW).coerceAtLeast(0)
        val maxY = (screenH - viewH).coerceAtLeast(0)
        val x = (maxX * (xPercent.coerceIn(0, 100) / 100f)).roundToInt()
        val y = (maxY * (yPercent.coerceIn(0, 100) / 100f)).roundToInt()
        return x to y
    }

    private fun initialPositionPx(app: Context, spec: FloatingToolSpec): Pair<Int, Int> {
        val (screenW, screenH) = fullScreenSize(app)
        return initialPositionPx(
            screenW = screenW,
            screenH = screenH,
            viewW = 0,
            viewH = 0,
            xPercent = spec.behavior.initialXPercent,
            yPercent = spec.behavior.initialYPercent,
        )
    }

    fun parseShowParams(rawParam: String): Pair<String, String> {
        val meta = BuiltInComponents.registry().find(FloatingToolCodec.SHOW_TYPE_ID)
            ?: return "tool_1" to ""
        val parsed = runCatching { ParameterCodec.parseComponent(meta, rawParam) }.getOrNull()
            ?: return "tool_1" to ""
        val tag = (parsed["tag"] as? JsonPrimitive)?.content ?: "tool_1"
        val config = (parsed["config"] as? JsonPrimitive)?.content ?: ""
        return tag to config
    }

    fun formatShowParams(tag: String, spec: FloatingToolSpec): String {
        val meta = BuiltInComponents.registry().find(FloatingToolCodec.SHOW_TYPE_ID)
            ?: return FloatingToolCodec.encode(spec)
        return ParameterCodec.formatComponent(
            meta,
            mapOf(
                "tag" to JsonPrimitive(tag.trim().ifEmpty { "tool_1" }),
                "config" to JsonPrimitive(FloatingToolCodec.encode(spec.sanitized())),
            ),
        )
    }
}

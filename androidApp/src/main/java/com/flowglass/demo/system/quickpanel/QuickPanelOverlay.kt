package com.flowglass.demo.system.quickpanel

import android.content.Context
import android.provider.Settings
import android.view.Gravity
import android.view.WindowManager
import android.widget.Toast
import com.flowglass.demo.system.QuickCommandRunner
import com.flowglass.demo.system.exec.OverlayHost
import com.flowglass.demo.system.exec.StepStatus
import com.flowglass.demo.system.exec.TaskOutcome
import com.flowglass.demo.ui.AppRuntime
import com.flowglass.demo.ui.Cmd
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Runtime host for floating Quick Panel overlays triggered by `action.quick_panel` or previewed
 * from the Quick Panel settings editor.
 */
internal object QuickPanelOverlay {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var activeHost: OverlayHost? = null
    private var activePanelId: String? = null

    fun isShowing(): Boolean = activeHost != null

    fun hide() {
        val host = activeHost ?: return
        activeHost = null
        activePanelId = null
        host.hide()
    }

    /**
     * Entry point for `action.quick_panel`: non-blocking show (or toggle-off if the same panel is
     * already open). Clicking a bound cell hides the panel (when configured) and invokes the bound
     * one-tap command via [QuickCommandRunner.runById].
     */
    suspend fun trigger(context: Context, rawParam: String): TaskOutcome {
        val app = context.applicationContext
        if (!Settings.canDrawOverlays(app)) {
            return TaskOutcome(StepStatus.FAILURE, "缺少悬浮窗权限，请先在设置中授权")
        }
        val requestedId = QuickPanelStore.extractPanelId(rawParam)
        val presets = withContext(Dispatchers.IO) { QuickPanelStore.load(app) }
        val preset = if (requestedId.isEmpty()) {
            presets.firstOrNull()
                ?: return TaskOutcome(
                    StepStatus.FAILURE,
                    "尚未创建快捷面板预设，请先在「设置 → 功能设置 → 快捷面板」中创建",
                )
        } else {
            presets.firstOrNull { it.id == requestedId }
                ?: return TaskOutcome(StepStatus.FAILURE, "未找到对应的快捷面板预设，请重新选择")
        }

        val state = withContext(Dispatchers.IO) { AppRuntime.of(app).load() }
        val commandsById = withContext(Dispatchers.Main.immediate) {
            state.oneTaps.associateBy { it.id }
        }

        return withContext(Dispatchers.Main.immediate) {
            if (activeHost != null && activePanelId == preset.id) {
                hide()
                return@withContext TaskOutcome(StepStatus.SUCCESS, "已收起快捷面板：${preset.name}")
            }
            val shown = showInternal(app, preset, commandsById)
            if (shown) {
                TaskOutcome(StepStatus.SUCCESS, "已打开快捷面板：${preset.name}")
            } else {
                TaskOutcome(StepStatus.FAILURE, "无法显示快捷面板（系统拒绝或窗口初始化失败）")
            }
        }
    }

    /** Shows a live preview overlay directly from the Quick Panel editor using the same renderer. */
    fun showPreview(context: Context, preset: QuickPanelPreset, commandsById: Map<Long, Cmd>): Boolean {
        val app = context.applicationContext
        if (!Settings.canDrawOverlays(app)) return false
        return showInternal(app, preset.sanitized(), commandsById)
    }

    private fun showInternal(
        app: Context,
        preset: QuickPanelPreset,
        commandsById: Map<Long, Cmd>,
    ): Boolean {
        hide()
        var flags = WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
        if (preset.behavior.dimBackdrop) {
            flags = flags or WindowManager.LayoutParams.FLAG_DIM_BEHIND
        }
        lateinit var created: OverlayHost
        created = OverlayHost(
            context = app,
            width = WindowManager.LayoutParams.MATCH_PARENT,
            height = WindowManager.LayoutParams.MATCH_PARENT,
            gravity = Gravity.TOP or Gravity.START,
            flags = flags,
            dimAmount = if (preset.behavior.dimBackdrop) 0.32f else 0f,
            onDismissed = {
                if (activeHost === created) {
                    activeHost = null
                    activePanelId = null
                }
            },
        ) { dismiss ->
            QuickPanelOverlayContent(
                preset = preset,
                commandsById = commandsById,
                onTriggerSlot = { slot -> handleSlotClick(app, preset, slot, commandsById, dismiss) },
                onDismiss = dismiss,
            )
        }
        return if (created.show()) {
            activeHost = created
            activePanelId = preset.id
            true
        } else {
            false
        }
    }

    private fun handleSlotClick(
        app: Context,
        preset: QuickPanelPreset,
        slot: QuickPanelSlot,
        commandsById: Map<Long, Cmd>,
        dismiss: () -> Unit,
    ) {
        if (!slot.isBound) return
        val cmd = commandsById[slot.cmdId]
        if (cmd == null) {
            Toast.makeText(app, "绑定的一键指令已被删除", Toast.LENGTH_SHORT).show()
            return
        }
        if (preset.behavior.closeOnAction) {
            dismiss()
            scope.launch {
                // Allow the underlying window to regain focus before running actions like text input.
                delay(180)
                QuickCommandRunner.runById(app, cmd.id, reason = "快捷面板：${preset.name}")
            }
        } else {
            QuickCommandRunner.runById(app, cmd.id, reason = "快捷面板：${preset.name}")
        }
    }
}

package com.flowglass.demo.system.quicktile

import android.app.StatusBarManager
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.annotation.RequiresApi

/** Result of invoking the Android 13+ native "add tile to Quick Settings" system prompt. */
internal data class QuickTileAddFeedback(
    val accepted: Boolean,
    val message: String,
)

/**
 * Encapsulates Android 13+ [StatusBarManager.requestAddTileService] so users can add any of the
 * 9 Flowglass tile slots directly to their system control center without manually searching the
 * QS edit drawer.
 */
internal object QuickTileInstaller {

    fun supportsOneTapAdd(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU

    fun requestAdd(
        context: Context,
        slot: Int,
        label: String,
        iconId: String?,
        onResult: (QuickTileAddFeedback) -> Unit,
    ) {
        val app = context.applicationContext
        val existing = QuickTileStore.read(app, slot)
        val wasDisabled = !existing.enabled
        if (wasDisabled) {
            QuickTileCoordinator.saveSlot(app, existing.copy(enabled = true))
        } else {
            QuickTileRegistry.setSlotEnabled(app, slot, enabled = true)
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            onResult(
                QuickTileAddFeedback(
                    accepted = false,
                    message = "当前系统需手动添加：下拉系统控制中心 → 点击编辑 → 拖入「$label」磁贴",
                ),
            )
            return
        }
        val launch = { requestAddApi33(app, slot, label, iconId, onResult) }
        if (wasDisabled) {
            // Give PackageManagerService a brief beat to broadcast the newly enabled TileService.
            Handler(Looper.getMainLooper()).postDelayed(launch, 120L)
        } else {
            launch()
        }
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun requestAddApi33(
        app: Context,
        slot: Int,
        label: String,
        iconId: String?,
        onResult: (QuickTileAddFeedback) -> Unit,
    ) {
        val cn = QuickTileRegistry.componentNameOf(app, slot)
        val sbm = app.getSystemService(StatusBarManager::class.java)
        if (cn == null || sbm == null) {
            onResult(QuickTileAddFeedback(false, "系统暂不支持直接添加，请在控制中心编辑面板手动拖入"))
            return
        }
        val tileIcon = QuickTileIconRenderer.renderIcon(app, iconId)
        runCatching {
            sbm.requestAddTileService(
                cn,
                label.ifBlank { QuickTileSlotConfig.defaultLabel(slot) },
                tileIcon,
                app.mainExecutor,
            ) { resultCode ->
                val feedback = mapResultCode(resultCode, label)
                if (feedback.accepted) {
                    QuickTileCoordinator.markAdded(app, slot, added = true)
                }
                onResult(feedback)
            }
        }.onFailure {
            onResult(QuickTileAddFeedback(false, "无法呼出系统添加弹窗，请在控制中心编辑面板手动添加"))
        }
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    internal fun mapResultCode(resultCode: Int, label: String): QuickTileAddFeedback = when (resultCode) {
        StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED ->
            QuickTileAddFeedback(true, "已将「$label」添加到控制中心")
        StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED ->
            QuickTileAddFeedback(true, "「$label」已在控制中心中")
        StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_NOT_ADDED ->
            QuickTileAddFeedback(false, "已取消添加")
        else ->
            QuickTileAddFeedback(false, "系统未接受添加请求（代码 $resultCode），请下拉控制中心手动添加")
    }
}

package com.flowglass.demo.ui

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.flowglass.demo.system.quickpanel.QuickPanelOverlay
import com.flowglass.demo.system.quickpanel.QuickPanelStore
import com.flowglass.demo.system.quickpanel.resolveQuickPanelIc

/**
 * External preset manager for Quick Panels (`设置 → 功能设置 → 快捷面板`).
 * Flat full-width layout with no card frames and no duplicate top group title.
 */
@Composable
internal fun QuickPanelsSettingsPage(state: AppState) {
    val ctx = LocalContext.current
    var rev by remember { mutableIntStateOf(0) }
    val presets = remember(rev) { QuickPanelStore.load(ctx) }
    val oneTapMap = remember(state.oneTaps.toList()) { state.oneTaps.associateBy { it.id } }

    fun createAndEdit() {
        val created = QuickPanelStore.createNew(ctx)
        rev += 1
        state.activeQuickPanelId = created.id
        state.settingsPage = SettingsPage.QuickPanelEditor
    }

    if (presets.isEmpty()) {
        EmptyState(
            ic = Ic.Grid,
            title = "还没有快捷面板",
            hint = "提前预设 2×2 至 5×5 宫格并绑定一键指令，可在任意指令里通过「打开快捷面板」随时唤出。",
            actionLabel = "新建快捷面板",
            onAction = ::createAndEdit,
        )
        return
    }

    var k = 0
    GroupCard(k++) {
        ListRow(
            Row1(
                Ic.Plus,
                "新建快捷面板",
                sub = "支持多个预设，独立配置网格、位置与一键指令",
            ) { createAndEdit() },
            false,
        )
    }

    GroupTitle("已保存预设（${presets.size}）", k++)
    GroupCard(k++) {
        presets.forEachIndexed { idx, preset ->
            val summary = "${preset.grid.label} · 已绑 ${preset.boundCount()}/${preset.grid.capacity} 项 · ${preset.position.summaryLabel()}"
            ListRow(
                Row1(
                    resolveQuickPanelIc(preset.fallbackIc, Ic.Grid),
                    preset.name,
                    sub = summary,
                ) {
                    state.activeQuickPanelId = preset.id
                    state.settingsPage = SettingsPage.QuickPanelEditor
                },
                divider = idx < presets.lastIndex,
                trailing = {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        StatusPillButton("预览", primary = false) {
                            if (!Settings.canDrawOverlays(ctx)) {
                                Toast.makeText(ctx, "请先授予悬浮窗权限后再预览", Toast.LENGTH_SHORT).show()
                                runCatching {
                                    ctx.startActivity(
                                        Intent(
                                            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                            Uri.parse("package:${ctx.packageName}"),
                                        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                                    )
                                }
                            } else {
                                QuickPanelOverlay.showPreview(ctx, preset, oneTapMap)
                            }
                        }
                    }
                },
            )
        }
    }

    Spacer(Modifier.height(4.dp))
    NoteCard(
        index = k,
        text = "• 在自动指令或一键指令中添加「打开快捷面板」动作，即可选择这里的任意预设。\n" +
            "• 面板外观自动跟随当前主题（Miuix / 液态玻璃与深浅色）；弹窗需要悬浮窗权限。",
    )
}

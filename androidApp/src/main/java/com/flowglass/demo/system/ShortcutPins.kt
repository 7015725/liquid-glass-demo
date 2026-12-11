package com.flowglass.demo.system

import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import com.flowglass.demo.R
import com.flowglass.demo.ui.Cmd

/** Pins one-tap commands as home-screen shortcuts backed by [ShortcutLauncherActivity]. */
internal object ShortcutPins {

    fun isSupported(context: Context): Boolean =
        ShortcutManagerCompat.isRequestPinShortcutSupported(context)

    fun pin(context: Context, cmd: Cmd): Boolean {
        val app = context.applicationContext
        if (!ShortcutManagerCompat.isRequestPinShortcutSupported(app)) {
            Toast.makeText(app, "当前桌面不支持创建快捷方式", Toast.LENGTH_SHORT).show()
            return false
        }
        val intent = Intent(app, ShortcutLauncherActivity::class.java).apply {
            action = ShortcutLauncherActivity.ACTION_RUN_COMMAND
            putExtra(ShortcutLauncherActivity.EXTRA_CMD_ID, cmd.id)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        val label = cmd.title.ifBlank { "一键指令" }
        val info = ShortcutInfoCompat.Builder(app, "flowglass_cmd_${cmd.id}")
            .setShortLabel(label.take(18))
            .setLongLabel(label.take(40))
            .setIcon(IconCompat.createWithResource(app, R.mipmap.ic_launcher))
            .setIntent(intent)
            .build()
        val ok = ShortcutManagerCompat.requestPinShortcut(app, info, null)
        if (ok) {
            Toast.makeText(app, "已请求将「$label」添加到桌面", Toast.LENGTH_SHORT).show()
        } else {
            Toast.makeText(app, "桌面拒绝了快捷方式请求，请检查桌面权限", Toast.LENGTH_SHORT).show()
        }
        return ok
    }
}

package com.flowglass.demo.system

import android.content.Context
import android.content.Intent
import android.util.Base64
import android.widget.Toast
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import com.flowglass.demo.R
import com.flowglass.demo.ui.Cmd
import java.security.MessageDigest
import java.security.SecureRandom

/** Pins one-tap commands as home-screen shortcuts backed by [ShortcutLauncherActivity]. */
internal object ShortcutPins {

    private const val PREFS = "shortcut_pin_tokens"
    private const val TOKEN_BYTES = 32
    private val random = SecureRandom()

    fun isSupported(context: Context): Boolean =
        ShortcutManagerCompat.isRequestPinShortcutSupported(context)

    fun pin(context: Context, cmd: Cmd): Boolean {
        val app = context.applicationContext
        if (!ShortcutManagerCompat.isRequestPinShortcutSupported(app)) {
            Toast.makeText(app, "当前桌面不支持创建快捷方式", Toast.LENGTH_SHORT).show()
            return false
        }
        val token = issueToken(app, cmd.id)
        val intent = Intent(app, ShortcutLauncherActivity::class.java).apply {
            action = ShortcutLauncherActivity.ACTION_RUN_COMMAND
            putExtra(ShortcutLauncherActivity.EXTRA_CMD_ID, cmd.id)
            putExtra(ShortcutLauncherActivity.EXTRA_SHORTCUT_TOKEN, token)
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

    @Synchronized
    internal fun issueToken(context: Context, cmdId: Long): String {
        val store = prefs(context)
        val key = tokenKey(cmdId)
        store.getString(key, null)?.takeIf { it.isNotBlank() }?.let { return it }
        val bytes = ByteArray(TOKEN_BYTES)
        random.nextBytes(bytes)
        val created = Base64.encodeToString(
            bytes,
            Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING,
        )
        store.edit().putString(key, created).apply()
        return created
    }

    internal fun verifyToken(context: Context, cmdId: Long, candidate: String?): Boolean {
        if (cmdId <= 0L || candidate.isNullOrBlank()) return false
        val expected = prefs(context).getString(tokenKey(cmdId), null) ?: return false
        if (expected.isBlank()) return false
        return MessageDigest.isEqual(
            expected.toByteArray(Charsets.UTF_8),
            candidate.toByteArray(Charsets.UTF_8),
        )
    }

    private fun tokenKey(cmdId: Long): String = "cmd_$cmdId"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}

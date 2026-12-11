package com.flowglass.demo.system

import android.app.Activity
import android.os.Bundle

/**
 * Transparent trampoline activity invoked by pinned home-screen shortcuts.
 * Dispatches the referenced command via [QuickCommandRunner] and immediately exits.
 */
class ShortcutLauncherActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val cmdId = intent?.getLongExtra(EXTRA_CMD_ID, -1L) ?: -1L
        if (cmdId > 0L) {
            QuickCommandRunner.runById(this, cmdId, reason = "桌面快捷方式")
        }
        finish()
    }

    companion object {
        const val ACTION_RUN_COMMAND = "com.flowglass.demo.action.RUN_SHORTCUT_COMMAND"
        const val EXTRA_CMD_ID = "com.flowglass.demo.extra.CMD_ID"
    }
}

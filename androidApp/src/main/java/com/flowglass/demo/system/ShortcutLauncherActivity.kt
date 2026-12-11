package com.flowglass.demo.system

import android.app.Activity
import android.os.Bundle
import android.util.Log

/**
 * Transparent trampoline activity invoked by pinned home-screen shortcuts.
 * Verifies the per-shortcut secret token issued by [ShortcutPins] before dispatching via
 * [QuickCommandRunner] so third-party apps cannot forge or enumerate shortcut invocations.
 */
class ShortcutLauncherActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val incoming = intent
        val cmdId = incoming?.getLongExtra(EXTRA_CMD_ID, -1L) ?: -1L
        val token = incoming?.getStringExtra(EXTRA_SHORTCUT_TOKEN)
        if (incoming?.action == ACTION_RUN_COMMAND &&
            ShortcutPins.verifyToken(this, cmdId, token)
        ) {
            QuickCommandRunner.runById(this, cmdId, reason = "桌面快捷方式")
        } else {
            Log.w(TAG, "rejected unauthenticated shortcut launch cmdId=$cmdId")
        }
        finish()
    }

    companion object {
        private const val TAG = "FlowGlass/Shortcut"
        const val ACTION_RUN_COMMAND = "com.flowglass.demo.action.RUN_SHORTCUT_COMMAND"
        const val EXTRA_CMD_ID = "com.flowglass.demo.extra.CMD_ID"
        const val EXTRA_SHORTCUT_TOKEN = "com.flowglass.demo.extra.SHORTCUT_TOKEN"
    }
}

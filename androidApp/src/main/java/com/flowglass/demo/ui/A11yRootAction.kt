package com.flowglass.demo.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.flowglass.demo.system.RootInfo

/**
 * Busy state for one Root-backed action on the accessibility page. The button label and the
 * re-entry guard both read [busy]; [run] owns its whole lifecycle. A denied grant is a retryable
 * outcome, so the flag must be cleared on every exit path.
 */
internal class A11yRootAction {
    var busy by mutableStateOf(false)
        private set

    suspend fun run(
        check: suspend () -> RootInfo,
        action: suspend (RootInfo) -> String,
    ): String? {
        if (busy) return null
        busy = true
        return try {
            val info = check()
            if (info.granted) action(info) else DENIED
        } finally {
            busy = false
        }
    }

    companion object {
        const val DENIED = "未获得 Root 权限"
    }
}

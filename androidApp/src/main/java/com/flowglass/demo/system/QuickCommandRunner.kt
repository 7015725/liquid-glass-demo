package com.flowglass.demo.system

import android.content.Context
import android.widget.Toast
import com.flowglass.demo.system.exec.ExecutionRuntime
import com.flowglass.demo.ui.AppRuntime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Headless entry point for launching a saved command by ID from external surfaces
 * (desktop shortcuts, Quick Settings tiles, floating quick-command drawer).
 */
internal object QuickCommandRunner {

    fun runById(context: Context, cmdId: Long, reason: String) {
        val app = context.applicationContext
        ExecutionRuntime.scope.launch {
            val state = withContext(Dispatchers.IO) { AppRuntime.of(app).load() }
            withContext(Dispatchers.Main.immediate) {
                val cmd = state.find(cmdId)
                if (cmd == null) {
                    Toast.makeText(app, "找不到对应的流光指令，可能已被删除", Toast.LENGTH_SHORT).show()
                    return@withContext
                }
                val job = state.execute(cmd, ExecutionRuntime.scope, reason = reason)
                if (job == null) {
                    Toast.makeText(app, "「${cmd.title}」正在执行中", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(app, "已触发「${cmd.title}」", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }
}

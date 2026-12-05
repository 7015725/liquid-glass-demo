package com.flowglass.demo.system

import android.app.ActivityManager
import android.content.Context
import android.os.Process

/** Whether this app process is currently the user-visible foreground process. */
internal object ProcessVisibility {
    fun isForeground(context: Context): Boolean {
        val manager = context.getSystemService(ActivityManager::class.java) ?: return false
        val pid = Process.myPid()
        return manager.runningAppProcesses
            ?.firstOrNull { it.pid == pid }
            ?.importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
    }
}

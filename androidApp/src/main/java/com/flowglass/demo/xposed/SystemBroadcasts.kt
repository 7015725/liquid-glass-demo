package com.flowglass.demo.xposed

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.os.UserHandle

/**
 * The LSPosed hooks run inside `system_server`, where the plain system [Context] is not bound to
 * a user. Calling [Context.sendBroadcast] from there logs a full
 * "Calling a method in the system process without a qualified user" stack trace for every message
 * and can resolve the receiver for the wrong profile. Always qualify the user; keep the plain call
 * only as a last-resort fallback so a restricted ROM cannot silence the hook entirely.
 */
@SuppressLint("MissingPermission") // system_server (uid 1000) holds INTERACT_ACROSS_USERS.
internal fun Context.sendToAppProcess(intent: Intent): Boolean {
    val user = currentUserHandle()
    if (user != null && runCatching { sendBroadcastAsUser(intent, user) }.isSuccess) return true
    return runCatching { sendBroadcast(intent) }.isSuccess
}

/**
 * `ActivityManager.getCurrentUser()` and `UserHandle.of()` are not in the public SDK stubs this
 * module compiles against, but the hook runs inside the framework process where they exist.
 */
private fun currentUserHandle(): UserHandle? = runCatching {
    val userId = Class.forName("android.app.ActivityManager")
        .getMethod("getCurrentUser")
        .invoke(null) as Int
    UserHandle::class.java
        .getMethod("of", Integer.TYPE)
        .invoke(null, userId) as UserHandle
}.getOrNull()

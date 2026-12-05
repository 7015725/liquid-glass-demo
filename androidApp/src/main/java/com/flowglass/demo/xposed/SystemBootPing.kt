package com.flowglass.demo.xposed

import android.content.ComponentName
import android.content.Context
import android.content.Intent

/**
 * 部分 ROM（联想实测）会拒绝把 BOOT_COMPLETED 投递给第三方应用，BroadcastQueue 只留一条
 * "Background execution not allowed"，结果引擎重启后永远停在「已暂停」。
 *
 * 模块本身就在 system_server 里，改发一条显式广播（显式广播不受隐式广播的后台限制）；接收方
 * SystemBootReceiver 用 android.permission.DUMP 保护，只有 system / shell 能触发。
 * 注意：不能直接 startService —— 目标服务 exported=false，跨 uid 启动会被 AMS 判为 not found。
 */
internal object SystemBootPing {

    const val APP_PACKAGE = "com.flowglass.demo"
    const val RECEIVER = "$APP_PACKAGE.system.trigger.SystemBootReceiver"
    const val ACTION_BOOT = "$APP_PACKAGE.SYSTEM_BOOT"

    fun intent(): Intent = Intent(ACTION_BOOT)
        .setComponent(ComponentName(APP_PACKAGE, RECEIVER))

    /** 失败只返回 false，绝不抛出：system_server 里任何异常都不能扩散。 */
    fun start(context: Context): Boolean = runCatching {
        context.sendToAppProcess(intent())
        true
    }.getOrDefault(false)
}

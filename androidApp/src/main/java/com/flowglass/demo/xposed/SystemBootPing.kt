package com.flowglass.demo.xposed

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build

/**
 * 部分 ROM（联想实测）会拒绝把 BOOT_COMPLETED 投递给第三方应用，BroadcastQueue 只留一条
 * "Background execution not allowed"，结果引擎重启后永远停在「已暂停」。模块本身就在
 * system_server 里，可以直接拉起 App 的触发器服务，绕开这条隐式广播限制。
 *
 * 只做「拉起」，不做任何状态判断：引擎开关由 TriggerService 自己读持久化状态决定是否订阅。
 */
internal object SystemBootPing {

    const val APP_PACKAGE = "com.flowglass.demo"
    const val TRIGGER_SERVICE = "$APP_PACKAGE.system.trigger.TriggerService"
    const val ACTION_BOOT = "$APP_PACKAGE.trigger.BOOT"

    fun intent(): Intent = Intent()
        .setComponent(ComponentName(APP_PACKAGE, TRIGGER_SERVICE))
        .setAction(ACTION_BOOT)

    /** 失败只返回 false，绝不抛出：system_server 里任何异常都不能扩散。 */
    fun start(context: Context): Boolean = runCatching {
        if (Build.VERSION.SDK_INT >= 26) {
            context.startForegroundService(intent())
        } else {
            context.startService(intent())
        }
        true
    }.getOrDefault(false)
}

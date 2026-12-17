package com.flowglass.demo.system

import android.annotation.SuppressLint
import android.app.Service
import android.app.job.JobScheduler
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue

/** Bumped on every Activity resume so Compose re-reads system states. */
object SysTick {
    var tick by mutableIntStateOf(0)
}

/**
 * Standard, policy-friendly keep-alive measures: foreground service,
 * battery-optimization exemption and vendor auto-start settings.
 */
object KeepAlive {
    private const val PREFS = "keepalive"
    const val KEY_FGS = "fgs"
    private const val LEGACY_KEY_BOOT = "boot"
    private const val LEGACY_KEY_JOB = "job"
    private const val LEGACY_JOB_ID = 7015

    @Volatile var serviceRunning = false

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    fun isOn(ctx: Context, key: String) = prefs(ctx).getBoolean(key, key == KEY_FGS)

    fun set(ctx: Context, key: String, on: Boolean) {
        prefs(ctx).edit().putBoolean(key, on).apply()
        if (key == KEY_FGS) {
            if (on) startService(ctx) else stopService(ctx)
        }
    }

    fun startService(ctx: Context) {
        try {
            val i = Intent(ctx, KeepAliveService::class.java)
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i) else ctx.startService(i)
        } catch (error: Throwable) {
            com.flowglass.demo.system.log.FlowLog.app(
                com.flowglass.demo.system.log.DiagnosticLevel.WARN,
                "KeepAlive",
                "前台服务启动失败（API ${Build.VERSION.SDK_INT}）：${error.javaClass.simpleName}: ${error.message.orEmpty()}",
                error,
            )
        }
    }

    fun stopService(ctx: Context) {
        ctx.stopService(Intent(ctx, KeepAliveService::class.java))
    }

    fun ensure(ctx: Context) {
        cancelLegacyJob(ctx)
        if (isOn(ctx, KEY_FGS) && !serviceRunning) startService(ctx)
    }

    private fun cancelLegacyJob(ctx: Context) {
        runCatching { ctx.getSystemService(JobScheduler::class.java)?.cancel(LEGACY_JOB_ID) }
        val p = prefs(ctx)
        if (p.contains(LEGACY_KEY_BOOT) || p.contains(LEGACY_KEY_JOB)) {
            p.edit().remove(LEGACY_KEY_BOOT).remove(LEGACY_KEY_JOB).apply()
        }
    }

    fun isIgnoringBattery(ctx: Context): Boolean =
        ctx.getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(ctx.packageName) == true

    @SuppressLint("BatteryLife")
    fun batteryIntent(ctx: Context): Intent =
        Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${ctx.packageName}"))

    private val vendorAutoStart = listOf(
        "com.miui.securitycenter" to "com.miui.permcenter.autostart.AutoStartManagementActivity",
        "com.huawei.systemmanager" to "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity",
        "com.huawei.systemmanager" to "com.huawei.systemmanager.optimize.process.ProtectActivity",
        "com.coloros.safecenter" to "com.coloros.safecenter.permission.startup.StartupAppListActivity",
        "com.oppo.safe" to "com.oppo.safe.permission.startup.StartupAppListActivity",
        "com.oplus.battery" to "com.oplus.battery.ui.BatteryActivity",
        "com.oplus.safecenter" to "com.oplus.safecenter.permission.startup.StartupAppListActivity",
        "com.vivo.permissionmanager" to "com.vivo.permissionmanager.activity.BgStartUpManagerActivity",
        "com.iqoo.secure" to "com.iqoo.secure.ui.phoneoptimize.AddWhiteListActivity",
        "com.samsung.android.lool" to "com.samsung.android.sm.ui.battery.BatteryActivity",
        "com.samsung.android.sm_cn" to "com.samsung.android.sm_cn.ui.BatteryActivity",
        "com.oneplus.security" to "com.oneplus.security.chainlaunch.view.ChainLaunchAppListActivity",
        "com.meizu.safe" to "com.meizu.safe.security.SHOW_APPSEC",
        "com.hihonor.systemmanager" to "com.hihonor.systemmanager.startupmgr.ui.StartupNormalAppListActivity",
        "com.zui.safecenter" to "com.zui.safecenter.permission.startup.StartupAppListActivity",
    )

    /** Opens the vendor background-popup permission page when available; app details otherwise. */
    fun openBackgroundPopupSettings(ctx: Context): Boolean {
        val family = DeviceCompatProfile.family(ctx)
        val candidates = when (family) {
            RomFamily.HYPEROS -> listOf(
                Intent("miui.intent.action.APP_PERM_EDITOR")
                    .setClassName(
                        "com.miui.securitycenter",
                        "com.miui.permcenter.permissions.PermissionsEditorActivity",
                    )
                    .putExtra("extra_pkgname", ctx.packageName),
                Intent("miui.intent.action.APP_PERM_EDITOR").putExtra("extra_pkgname", ctx.packageName),
            )
            RomFamily.COLOROS -> listOf(
                Intent().setClassName(
                    "com.oplus.safecenter",
                    "com.oplus.safecenter.permission.startup.StartupAppListActivity",
                ),
                Intent().setClassName(
                    "com.coloros.safecenter",
                    "com.coloros.safecenter.permission.startup.StartupAppListActivity",
                ),
            )
            RomFamily.ORIGINOS -> listOf(
                Intent().setClassName(
                    "com.iqoo.secure",
                    "com.iqoo.secure.ui.phoneoptimize.AddWhiteListActivity",
                ),
                Intent().setClassName(
                    "com.vivo.permissionmanager",
                    "com.vivo.permissionmanager.activity.BgStartUpManagerActivity",
                ),
            )
            else -> emptyList()
        }
        for (intent in candidates) {
            try {
                ctx.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                return true
            } catch (_: Throwable) {
            }
        }
        openAppDetails(ctx)
        return false
    }

    /** Opens the ROM's auto-start manager if one is found, else the app details page. */
    fun openAutoStart(ctx: Context) {
        for ((pkg, cls) in vendorAutoStart) {
            val i = Intent().setComponent(ComponentName(pkg, cls)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            try {
                ctx.startActivity(i); return
            } catch (_: Throwable) {
            }
        }
        openAppDetails(ctx)
    }

    /** Read-only reachability check used by the compatibility deep probe. */
    internal fun autoStartReachable(ctx: Context): Boolean = vendorAutoStart.any { (pkg, cls) ->
        runCatching {
            ctx.packageManager.resolveActivity(
                Intent().setComponent(ComponentName(pkg, cls)),
                0,
            ) != null
        }.getOrDefault(false)
    }

    /** Read-only reachability check for the ROM background-popup/startup permission page. */
    internal fun backgroundPopupReachable(ctx: Context): Boolean {
        val family = DeviceCompatProfile.family(ctx)
        val candidates = when (family) {
            RomFamily.HYPEROS -> listOf(
                Intent("miui.intent.action.APP_PERM_EDITOR").setClassName(
                    "com.miui.securitycenter",
                    "com.miui.permcenter.permissions.PermissionsEditorActivity",
                ),
                Intent("miui.intent.action.APP_PERM_EDITOR"),
            )
            RomFamily.COLOROS -> listOf(
                Intent().setClassName(
                    "com.oplus.safecenter",
                    "com.oplus.safecenter.permission.startup.StartupAppListActivity",
                ),
                Intent().setClassName(
                    "com.coloros.safecenter",
                    "com.coloros.safecenter.permission.startup.StartupAppListActivity",
                ),
            )
            RomFamily.ORIGINOS -> listOf(
                Intent().setClassName(
                    "com.iqoo.secure",
                    "com.iqoo.secure.ui.phoneoptimize.AddWhiteListActivity",
                ),
                Intent().setClassName(
                    "com.vivo.permissionmanager",
                    "com.vivo.permissionmanager.activity.BgStartUpManagerActivity",
                ),
            )
            else -> emptyList()
        }
        return candidates.any { intent ->
            runCatching { ctx.packageManager.resolveActivity(intent, 0) != null }.getOrDefault(false)
        }
    }

    fun openAppDetails(ctx: Context) {
        try {
            ctx.startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${ctx.packageName}"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        } catch (_: Throwable) {
        }
    }

    fun vendorName(): String = DeviceCompatProfile.vendorName()
}

class KeepAliveService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        KeepAlive.serviceRunning = true
        RunningNotification.start(this, RunningNotification.OWNER_KEEPALIVE)
        com.flowglass.demo.system.a11y.A11yWatchdog.sync(this)
        return START_STICKY
    }

    override fun onDestroy() {
        // The patrol follows the checked targets, not this service: closing the ordinary
        // foreground service must not cancel a patrol that still has targets to repair.
        com.flowglass.demo.system.a11y.A11yWatchdog.sync(this)
        KeepAlive.serviceRunning = false
        RunningNotification.stop(this, RunningNotification.OWNER_KEEPALIVE)
        super.onDestroy()
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        // 无障碍保活勾选后不依赖「App 保活」开关：开机也拉起前台服务与巡查，尽量把勾选
        // 的服务在系统无障碍列表里重新打开；Root 模块则是没有进程时的兜底。
        if (com.flowglass.demo.system.a11y.A11yKeepAliveSettings.targets(context).isNotEmpty()) {
            KeepAlive.startService(context)
            com.flowglass.demo.system.a11y.A11yWatchdog.sync(context)
            com.flowglass.demo.system.a11y.A11yWatchdog.enforceOnceAsync(context)
        }
    }
}

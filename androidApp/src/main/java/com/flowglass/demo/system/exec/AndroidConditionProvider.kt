package com.flowglass.demo.system.exec

import android.Manifest
import android.app.ActivityManager
import android.app.KeyguardManager
import android.app.NotificationManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.location.LocationManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import android.view.Surface
import android.view.WindowManager
import androidx.core.content.ContextCompat
import com.flowglass.demo.system.FlowAccessibilityService
import com.flowglass.demo.system.Root
import com.flowglass.demo.system.clipboard.ClipboardArchive
import com.flowglass.demo.system.trigger.FlowNotificationListener
import com.flowglass.demo.system.WifiCompat
import com.flowglass.demo.system.trigger.SystemEventCache
import com.flowglass.demo.system.trigger.readMobileDataState
import com.flowglass.engine.ActiveNotificationInfo
import com.flowglass.engine.ColorPointSpec
import com.flowglass.engine.ConditionEnvironment
import com.flowglass.engine.ConditionEvaluation
import com.flowglass.engine.ExecutionLayer
import com.flowglass.engine.trigger.NetworkType

/**
 * Single Android implementation of [ConditionEnvironment], shared by both trigger dispatch
 * ([com.flowglass.demo.system.trigger.AndroidTriggerEnvironment]) and task-block execution
 * ([ExecutionEngine]) so every condition reads the exact same live device state everywhere.
 */
internal class AndroidConditionProvider(
    context: Context,
    private val ruleEnabledLookup: ((String) -> Boolean?)? = null,
) : ConditionEnvironment {
    private val context: Context = context.applicationContext

    override fun zoneOffsetMinutes(atEpochMs: Long): Int =
        java.util.TimeZone.getDefault().getOffset(atEpochMs) / 60_000

    override fun batteryPercent(): Int? = runCatching {
        val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        if (level >= 0 && scale > 0) return@runCatching (level * 100 / scale).coerceIn(0, 100)
        val manager = context.getSystemService(BatteryManager::class.java)
        manager?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)?.takeIf { it in 0..100 }
    }.getOrNull()

    override fun isCharging(): Boolean = runCatching {
        val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val status = intent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL
    }.getOrDefault(false)

    override fun isScreenOn(): Boolean = runCatching {
        context.getSystemService(PowerManager::class.java)?.isInteractive == true
    }.getOrDefault(true)

    override fun isDndOn(): Boolean? = runCatching {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return@runCatching null
        val filter = manager.currentInterruptionFilter
        if (filter == NotificationManager.INTERRUPTION_FILTER_UNKNOWN) null
        else filter != NotificationManager.INTERRUPTION_FILTER_ALL
    }.getOrNull()

    override fun networkType(): NetworkType = runCatching {
        val connectivity = context.getSystemService(ConnectivityManager::class.java)
            ?: return@runCatching NetworkType.NONE
        val network = connectivity.activeNetwork ?: return@runCatching NetworkType.NONE
        val capabilities = connectivity.getNetworkCapabilities(network)
            ?: return@runCatching NetworkType.NONE
        when {
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> NetworkType.WIFI
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> NetworkType.MOBILE
            else -> NetworkType.NONE
        }
    }.getOrDefault(NetworkType.NONE)

    override fun clipboardText(): String? = runCatching { ClipboardArchive.latestContent(context) }.getOrNull()

    override fun wifiSsid(): String? = runCatching { WifiCompat.ssid(context) }.getOrNull()

    override fun wifiEnabled(): Boolean? =
        runCatching { context.getSystemService(WifiManager::class.java)?.isWifiEnabled }.getOrNull()

    override fun bluetoothEnabled(): Boolean? =
        runCatching { context.getSystemService(BluetoothManager::class.java)?.adapter?.isEnabled }.getOrNull()

    override fun mobileDataEnabled(): Boolean? = readMobileDataState(context)

    @Suppress("MissingPermission")
    override fun mobileDataEnabled(slotId: Int?): Boolean? {
        if (slotId == null) return mobileDataEnabled()
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_PHONE_STATE) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return null
        }
        return runCatching {
            val sm = context.getSystemService(SubscriptionManager::class.java) ?: return@runCatching null
            val subId = sm.getActiveSubscriptionInfoForSimSlotIndex(slotId)?.subscriptionId
                ?: return@runCatching null
            val tm = context.getSystemService(TelephonyManager::class.java)
                ?.createForSubscriptionId(subId) ?: return@runCatching null
            tm.isDataEnabled
        }.getOrNull()
    }

    override fun isScreenStayAwake(): Boolean? = runCatching {
        Settings.Global.getInt(context.contentResolver, Settings.Global.STAY_ON_WHILE_PLUGGED_IN, 0) != 0
    }.getOrNull()

    override fun isSensorsOff(layer: ExecutionLayer?): Boolean? {
        val fromSettings = runCatching {
            val v = Settings.Global.getInt(context.contentResolver, "sensor_privacy_enabled", -1)
            when (v) {
                1 -> true
                0 -> false
                else -> null
            }
        }.getOrNull()
        if (layer == ExecutionLayer.NORMAL) return fromSettings
        if (fromSettings != null) return fromSettings
        val root = runCatching {
            kotlinx.coroutines.runBlocking { Root.check(request = false) }
        }.getOrNull() ?: return null
        if (!root.granted) return null
        val res = runCatching {
            kotlinx.coroutines.runBlocking {
                RootSessions.run(
                    root,
                    "settings get global sensor_privacy_enabled",
                    timeoutMs = 3_000,
                    outputLimit = 256,
                )
            }
        }.getOrNull() ?: return null
        if (res.timedOut) return null
        return when (res.output.trim()) {
            "1", "true" -> true
            "0", "false", "null" -> false
            else -> null
        }
    }

    override fun locationEnabled(): Boolean? = runCatching {
        val manager = context.getSystemService(LocationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            manager?.isLocationEnabled
        } else {
            @Suppress("DEPRECATION")
            val mode = Settings.Secure.getInt(
                context.contentResolver,
                Settings.Secure.LOCATION_MODE,
                Settings.Secure.LOCATION_MODE_OFF,
            )
            mode != Settings.Secure.LOCATION_MODE_OFF
        }
    }.getOrNull()

    override fun darkModeEnabled(): Boolean? = runCatching {
        val mode = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        mode == Configuration.UI_MODE_NIGHT_YES
    }.getOrNull()

    override fun powerSaveEnabled(): Boolean? =
        runCatching { context.getSystemService(PowerManager::class.java)?.isPowerSaveMode }.getOrNull()

    override fun vpnConnected(): Boolean? = runCatching {
        val manager = context.getSystemService(ConnectivityManager::class.java) ?: return@runCatching false
        val network = manager.activeNetwork ?: return@runCatching false
        manager.getNetworkCapabilities(network)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
    }.getOrNull()

    override fun appProcessRunning(packageName: String, userId: Int): Boolean? =
        SystemEventCache.isProcessRunning(packageName, userId)

    override fun fileExists(path: String, layer: ExecutionLayer?): Boolean? =
        ConditionFileAccess.exists(path, layer)

    // --- Phase 1: Standard Android APIs & Logic ---
    override fun isKeyguardLocked(): Boolean? = runCatching {
        context.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked
    }.getOrNull()

    @Suppress("DEPRECATION")
    override fun screenRotationDegrees(): Int? = runCatching {
        val rotation = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching { context.display?.rotation }.getOrNull()
                ?: context.getSystemService(WindowManager::class.java)?.defaultDisplay?.rotation
        } else {
            context.getSystemService(WindowManager::class.java)?.defaultDisplay?.rotation
        } ?: return@runCatching null
        when (rotation) {
            Surface.ROTATION_0 -> 0
            Surface.ROTATION_90 -> 90
            Surface.ROTATION_180 -> 180
            Surface.ROTATION_270 -> 270
            else -> null
        }
    }.getOrNull()

    override fun isPortrait(): Boolean? = runCatching {
        when (context.resources.configuration.orientation) {
            Configuration.ORIENTATION_PORTRAIT -> true
            Configuration.ORIENTATION_LANDSCAPE -> false
            else -> null
        }
    }.getOrNull()

    override fun ringerMode(): String? = runCatching {
        when (context.getSystemService(AudioManager::class.java)?.ringerMode) {
            AudioManager.RINGER_MODE_NORMAL -> "normal"
            AudioManager.RINGER_MODE_VIBRATE -> "vibrate"
            AudioManager.RINGER_MODE_SILENT -> "silent"
            else -> null
        }
    }.getOrNull()

    override fun isAirplaneModeOn(): Boolean? = runCatching {
        Settings.Global.getInt(context.contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0) != 0
    }.getOrNull()

    @Suppress("DEPRECATION")
    override fun callState(): String? = runCatching {
        val hasPhonePerm = ContextCompat.checkSelfPermission(
            context, Manifest.permission.READ_PHONE_STATE,
        ) == PackageManager.PERMISSION_GRANTED
        if (hasPhonePerm) {
            val tm = context.getSystemService(TelephonyManager::class.java)
            when (tm?.callState) {
                TelephonyManager.CALL_STATE_IDLE -> return@runCatching "idle"
                TelephonyManager.CALL_STATE_RINGING -> return@runCatching "ringing"
                TelephonyManager.CALL_STATE_OFFHOOK -> return@runCatching "offhook"
            }
        }
        when (context.getSystemService(AudioManager::class.java)?.mode) {
            AudioManager.MODE_RINGTONE -> "ringing"
            AudioManager.MODE_IN_CALL, AudioManager.MODE_IN_COMMUNICATION -> "offhook"
            else -> "idle"
        }
    }.getOrNull()

    override fun isHeadsetConnected(kind: String): Boolean? = runCatching {
        val audio = context.getSystemService(AudioManager::class.java) ?: return@runCatching null
        val outputs = audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        val wired = outputs.any {
            it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                it.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                it.type == AudioDeviceInfo.TYPE_USB_HEADSET
        }
        val bluetooth = outputs.any {
            it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                    (it.type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                        it.type == AudioDeviceInfo.TYPE_BLE_SPEAKER))
        }
        when (kind) {
            "wired" -> wired
            "bluetooth" -> bluetooth
            else -> wired || bluetooth
        }
    }.getOrNull()

    override fun chargePlugType(): String? = runCatching {
        val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            ?: return@runCatching null
        when (intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0)) {
            BatteryManager.BATTERY_PLUGGED_AC -> "ac"
            BatteryManager.BATTERY_PLUGGED_USB -> "usb"
            BatteryManager.BATTERY_PLUGGED_WIRELESS -> "wireless"
            else -> "unplugged"
        }
    }.getOrNull()

    override fun availableMemoryMb(): Long? = runCatching {
        val am = context.getSystemService(ActivityManager::class.java) ?: return@runCatching null
        val info = ActivityManager.MemoryInfo()
        am.getMemoryInfo(info)
        info.availMem / (1024L * 1024L)
    }.getOrNull()

    override fun isFlashlightOn(): Boolean? = FlashlightStateTracker.isTorchOn(context)

    @Suppress("DEPRECATION")
    override fun wifiSignalLevel(): Int? = runCatching {
        if (networkType() != NetworkType.WIFI) return@runCatching null
        val rssi = WifiCompat.currentInfo(context)?.rssi ?: return@runCatching null
        if (rssi <= -127) return@runCatching null
        val wifi = context.getSystemService(WifiManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && wifi != null) {
            val max = wifi.maxSignalLevel.coerceAtLeast(1)
            val raw = wifi.calculateSignalLevel(rssi)
            ((raw * 4) / max).coerceIn(0, 4)
        } else {
            WifiManager.calculateSignalLevel(rssi, 5).coerceIn(0, 4)
        }
    }.getOrNull()

    @Suppress("MissingPermission")
    override fun connectedBluetoothDevices(): Set<String>? = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return@runCatching null
        }
        val manager = context.getSystemService(BluetoothManager::class.java) ?: return@runCatching null
        val adapter = manager.adapter ?: return@runCatching null
        if (!adapter.isEnabled) return@runCatching emptySet()
        val connected = linkedSetOf<String>()
        for (profile in listOf(BluetoothProfile.GATT, BluetoothProfile.GATT_SERVER)) {
            runCatching {
                manager.getConnectedDevices(profile).forEach { device ->
                    device.name?.takeIf { it.isNotBlank() }?.let(connected::add)
                }
            }
        }
        // Also inspect bonded devices for active connection via reflective isConnected() when available.
        runCatching {
            val isConnectedMethod = android.bluetooth.BluetoothDevice::class.java.getMethod("isConnected")
            adapter.bondedDevices.orEmpty().forEach { device ->
                val isConn = runCatching { isConnectedMethod.invoke(device) as? Boolean == true }
                    .getOrDefault(false)
                if (isConn) {
                    val label = device.name?.takeIf { it.isNotBlank() } ?: device.address.orEmpty()
                    if (label.isNotBlank()) connected.add(label)
                }
            }
        }
        connected
    }.getOrNull()

    override fun isRuleEnabled(ruleNameOrId: String): Boolean? =
        ruleEnabledLookup?.invoke(ruleNameOrId)

    override fun evaluateJsCondition(
        script: String,
        timeoutSeconds: Int,
        variables: Map<String, Any?>,
    ): ConditionEvaluation = ScriptTask.evaluateBooleanExpression(context, script, timeoutSeconds, variables)

    override fun incrementAndReadCounter(counterKey: String, periodKey: String): Long =
        ConditionCounterStore.incrementAndRead(context, counterKey, periodKey)

    override fun readCounter(counterKey: String, periodKey: String): Long =
        ConditionCounterStore.read(context, counterKey, periodKey)

    // --- Phase 2: App / Notification / SystemUI / Hook ---
    override fun foregroundApp(layer: ExecutionLayer?): Pair<String, Int>? {
        return when (layer) {
            ExecutionLayer.XPOSED -> SystemEventCache.foregroundApp()
            ExecutionLayer.ROOT -> queryRootTopActivity()?.let { it.first to it.third }
            ExecutionLayer.NORMAL -> queryNormalForegroundApp()
            else -> SystemEventCache.foregroundApp()
                ?: queryNormalForegroundApp()
                ?: queryRootTopActivity()?.let { it.first to it.third }
        }
    }

    override fun currentActivity(layer: ExecutionLayer?): Pair<String, String>? {
        return when (layer) {
            ExecutionLayer.XPOSED -> SystemEventCache.currentActivity()
            ExecutionLayer.ROOT -> queryRootTopActivity()?.let { it.first to it.second }
            ExecutionLayer.NORMAL -> FlowAccessibilityService.instance?.currentActivitySnapshot()
            else -> SystemEventCache.currentActivity()
                ?: FlowAccessibilityService.instance?.currentActivitySnapshot()
                ?: queryRootTopActivity()?.let { it.first to it.second }
        }
    }

    override fun activeNotifications(): List<ActiveNotificationInfo>? =
        FlowNotificationListener.activeNotificationsSnapshot()

    override fun focusedWindow(): Pair<String, String>? =
        FlowAccessibilityService.instance?.currentFocusSnapshot()

    override fun audioFocusPackages(): Set<String>? =
        SystemEventCache.audioFocusPackages()

    override fun isImeVisible(layer: ExecutionLayer?): Boolean? = when (layer) {
        ExecutionLayer.XPOSED -> SystemEventCache.isImeVisible()
        ExecutionLayer.NORMAL -> FlowAccessibilityService.instance?.isImeWindowVisible()
        else -> SystemEventCache.isImeVisible()
            ?: FlowAccessibilityService.instance?.isImeWindowVisible()
    }

    override fun isNotificationPanelExpanded(): Boolean? =
        SystemEventCache.isNotificationPanelExpanded()

    override fun qsTileState(tileSpec: String): String? =
        SystemEventCache.qsTileState(tileSpec)

    override fun isServiceRunning(packageName: String, serviceClass: String, layer: ExecutionLayer?): Boolean? {
        if (!SAFE_PACKAGE_PATTERN.matches(packageName)) return null
        if (layer != ExecutionLayer.NORMAL) {
            queryRootServiceRunning(packageName, serviceClass)?.let { return it }
            if (layer == ExecutionLayer.ROOT) return null
        }
        // Normal fallback only sees own app services on Android 8+.
        if (packageName != context.packageName) return null
        return runCatching {
            val am = context.getSystemService(ActivityManager::class.java) ?: return@runCatching null
            @Suppress("DEPRECATION")
            val running = am.getRunningServices(Int.MAX_VALUE).orEmpty()
            running.any { info ->
                val comp = info.service
                comp.packageName == packageName &&
                    (serviceClass.isEmpty() ||
                        comp.className.equals(serviceClass, ignoreCase = true) ||
                        comp.className.endsWith(serviceClass, ignoreCase = true) ||
                        comp.shortClassName.endsWith(serviceClass, ignoreCase = true))
            }
        }.getOrNull()
    }

    override fun appHasRecentTask(packageName: String, userId: Int, layer: ExecutionLayer?): Boolean? {
        if (!SAFE_PACKAGE_PATTERN.matches(packageName)) return null
        if (layer == ExecutionLayer.NORMAL) return null
        val root = runCatching {
            kotlinx.coroutines.runBlocking { Root.check(request = false) }
        }.getOrNull() ?: return null
        if (!root.granted) return null
        val res = runCatching {
            kotlinx.coroutines.runBlocking {
                RootSessions.run(
                    root,
                    "dumpsys activity recents",
                    timeoutMs = 4_000,
                    outputLimit = 64 * 1024,
                )
            }
        }.getOrNull() ?: return null
        if (res.timedOut) return null
        return parseRecentTasksContains(res.output, packageName, userId)
    }

    override fun isBluetoothDeviceNearby(
        namePattern: String,
        address: String,
        matchMode: String,
        timeoutSeconds: Int,
    ): Boolean? = BluetoothNearbyScanner.isNearby(context, namePattern, address, matchMode, timeoutSeconds)

    // --- Phase 3: Accessibility Screen Content, Screen-On Time & Color Match ---
    override fun screenNodeExists(
        packageName: String,
        text: String,
        viewId: String,
        matchMode: String,
    ): Boolean? = FlowAccessibilityService.instance?.hasMatchingScreenNode(
        packageName, text, viewId, matchMode,
    )

    override fun screenNodeTexts(viewId: String): List<String>? =
        FlowAccessibilityService.instance?.screenNodeTextsById(viewId)

    override fun screenOnDurationMinutesToday(atEpochMs: Long): Long =
        ScreenOnTimeTracker.todayDurationMinutes(context, atEpochMs)

    override fun screenOnDurationSinceLastUnlockMinutes(atEpochMs: Long): Long =
        ScreenOnTimeTracker.currentSessionMinutes(context, atEpochMs)

    override fun screenPixelsMatch(
        points: List<ColorPointSpec>,
        tolerance: Int,
        matchAll: Boolean,
        layer: ExecutionLayer?,
    ): Boolean? = ScreenColorSampler.matches(context, points, tolerance, matchAll, layer)

    override fun screenImageExists(
        templatePath: String,
        threshold: Double,
        regionRaw: String,
        layer: ExecutionLayer?,
    ): Boolean? = com.flowglass.demo.system.vision.ScreenVisionActions.screenImageExists(
        context, templatePath, threshold, regionRaw, layer,
    )

    override fun screenRegionStable(
        intervalMs: Long,
        maxDiffPercent: Int,
        regionRaw: String,
        layer: ExecutionLayer?,
    ): Boolean? = com.flowglass.demo.system.vision.ScreenVisionActions.screenRegionStable(
        context, intervalMs, maxDiffPercent, regionRaw, layer,
    )

    override fun screenTextOcrExists(
        query: String,
        matchMode: String,
        regionRaw: String,
        layer: ExecutionLayer?,
    ): Boolean? = com.flowglass.demo.system.ext.ExtensionRuntimeActions.screenTextOcrExists(
        context, query, matchMode, regionRaw, layer,
    )

    private fun queryNormalForegroundApp(): Pair<String, Int>? {
        FlowAccessibilityService.instance?.currentForegroundPackage()?.let { return it to 0 }
        return runCatching {
            val usm = context.getSystemService(UsageStatsManager::class.java) ?: return@runCatching null
            val end = System.currentTimeMillis()
            val events = usm.queryEvents(end - 5 * 60_000L, end) ?: return@runCatching null
            val event = UsageEvents.Event()
            var latestPkg: String? = null
            while (events.hasNextEvent()) {
                events.getNextEvent(event)
                @Suppress("DEPRECATION")
                if (event.eventType == UsageEvents.Event.ACTIVITY_RESUMED ||
                    event.eventType == UsageEvents.Event.MOVE_TO_FOREGROUND
                ) {
                    latestPkg = event.packageName
                }
            }
            latestPkg?.takeIf { it.isNotBlank() }?.let { it to 0 }
        }.getOrNull()
    }

    /** Returns `(packageName, activityClass, userId)` from privileged daemon or Root `dumpsys`. */
    private fun queryRootTopActivity(): Triple<String, String, Int>? {
        val root = runCatching {
            kotlinx.coroutines.runBlocking { Root.check(request = false) }
        }.getOrNull() ?: return null
        if (!root.granted) return null
        val fast = runCatching {
            kotlinx.coroutines.runBlocking {
                com.flowglass.demo.system.privileged.PrivilegedDaemons.getTopActivity(root, timeoutMs = 2_500L)
            }
        }.getOrNull()
        val fastInfo = (fast as? com.flowglass.demo.system.privileged.PrivilegedResult.Ok)?.value
        if (fastInfo != null && fastInfo.packageName.isNotBlank()) {
            return Triple(fastInfo.packageName, fastInfo.activityClass, fastInfo.userId)
        }
        val res = runCatching {
            kotlinx.coroutines.runBlocking {
                RootSessions.run(
                    root,
                    "dumpsys activity activities | grep -E 'topResumedActivity=|mResumedActivity:' | head -n 4",
                    timeoutMs = 4_000,
                    outputLimit = 16 * 1024,
                )
            }
        }.getOrNull() ?: return null
        if (res.timedOut) return null
        val match = TOP_ACTIVITY_PATTERN.find(res.output)
            ?: RESUMED_ACTIVITY_PATTERN.find(res.output)
            ?: return null
        val userId = match.groupValues[1].toIntOrNull() ?: 0
        val pkg = match.groupValues[2]
        val rawClass = match.groupValues[3]
        val fullClass = if (rawClass.startsWith(".")) "$pkg$rawClass" else rawClass
        return Triple(pkg, fullClass, userId)
    }

    private fun queryRootServiceRunning(packageName: String, serviceClass: String): Boolean? {
        val root = runCatching {
            kotlinx.coroutines.runBlocking { Root.check(request = false) }
        }.getOrNull() ?: return null
        if (!root.granted) return null
        val res = runCatching {
            kotlinx.coroutines.runBlocking {
                RootSessions.run(
                    root,
                    "dumpsys activity services '$packageName'",
                    timeoutMs = 4_000,
                    outputLimit = 64 * 1024,
                )
            }
        }.getOrNull() ?: return null
        if (res.timedOut) return null
        return parseRunningServicesContains(res.output, packageName, serviceClass)
    }

    internal companion object {
        private val SAFE_PACKAGE_PATTERN = Regex("""[A-Za-z][A-Za-z0-9_]*(?:\.[A-Za-z0-9_]+)*""")
        private val SERVICE_RECORD_PATTERN = Regex(
            """ServiceRecord\{[^\n]*?\bu\d+\s+([A-Za-z0-9_.]+)/([A-Za-z0-9_.$]+)""",
        )
        private val RECENT_TASK_LINE_PATTERN = Regex("""(?:Task\{|Recent #\d+:|affinity=|A=)""")

        internal fun parseRunningServicesContains(
            output: String,
            packageName: String,
            serviceClass: String,
        ): Boolean {
            for (match in SERVICE_RECORD_PATTERN.findAll(output)) {
                val pkg = match.groupValues[1]
                val rawCls = match.groupValues[2]
                if (pkg != packageName) continue
                if (serviceClass.isEmpty()) return true
                val fullCls = if (rawCls.startsWith(".")) "$pkg$rawCls" else rawCls
                if (fullCls.equals(serviceClass, ignoreCase = true) ||
                    fullCls.endsWith(serviceClass, ignoreCase = true) ||
                    rawCls.endsWith(serviceClass, ignoreCase = true)
                ) {
                    return true
                }
            }
            return false
        }

        internal fun parseRecentTasksContains(
            output: String,
            packageName: String,
            userId: Int,
        ): Boolean {
            val escapedPkg = Regex.escape(packageName)
            val pkgRegex = Regex("""(?<![A-Za-z0-9_.])$escapedPkg(?![A-Za-z0-9_.])""")
            val userRegex = Regex("""\b(?:userId=|U=)(\d+)\b""")
            for (line in output.lineSequence()) {
                if (!RECENT_TASK_LINE_PATTERN.containsMatchIn(line)) continue
                if (!pkgRegex.containsMatchIn(line)) continue
                if (userId == 0) return true
                val userMatch = userRegex.find(line)
                if (userMatch != null && userMatch.groupValues[1].toIntOrNull() == userId) {
                    return true
                }
            }
            return false
        }

        val TOP_ACTIVITY_PATTERN = Regex(
            """topResumedActivity=ActivityRecord\{[^\n]*?\bu(\d+)\s+([A-Za-z0-9_.]+)/([A-Za-z0-9_.$]+)""",
        )
        val RESUMED_ACTIVITY_PATTERN = Regex(
            """mResumedActivity:\s*ActivityRecord\{[^\n]*?\bu(\d+)\s+([A-Za-z0-9_.]+)/([A-Za-z0-9_.$]+)""",
        )
    }
}

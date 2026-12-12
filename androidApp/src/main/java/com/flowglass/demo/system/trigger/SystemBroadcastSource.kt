package com.flowglass.demo.system.trigger

import android.app.AlarmManager
import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.ContentObserver
import android.hardware.display.DisplayManager
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.location.LocationManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.StatFs
import android.provider.Settings
import android.view.Display
import android.view.Surface
import com.flowglass.engine.trigger.TriggerBinding
import com.flowglass.engine.trigger.TriggerEvent
import com.flowglass.engine.trigger.TriggerKinds
import com.flowglass.engine.trigger.TriggerPlan
import com.flowglass.engine.trigger.TriggerRule
import com.flowglass.engine.trigger.TriggerSource
import com.flowglass.engine.trigger.TriggerTypes
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive

/**
 * Runtime listeners for the system-broadcast trigger family. Everything here is registered while
 * the trigger service is alive; nothing is exported from the manifest, so a stopped app is silent
 * by design (Android will not deliver broadcasts to a force-stopped package either).
 *
 * The receiver is registered NOT_EXPORTED: every action below is a protected system broadcast, so
 * other apps cannot forge it, and the system UID is still allowed to deliver it.
 */
internal class SystemBroadcastSource(
    private val context: Context,
    private val scope: CoroutineScope,
    private val emit: (TriggerEvent) -> Unit,
    private val rules: () -> List<TriggerRule>,
) {
    private var receiver: BroadcastReceiver? = null
    private var packageReceiver: BroadcastReceiver? = null
    private val observers = linkedMapOf<Uri, ContentObserver>()
    private var periodicJob: Job? = null
    private var periodicShape: String = ""
    private val lastTickAt = mutableMapOf<String, Long>()
    private var lastStorageCheckAt = 0L
    private var lastAccessibilityValue: String? = null
    private var mobileObserver: ContentObserver? = null
    private var lastMobileData: Boolean? = null
    private var lastLocation: Boolean? = null
    private var lastDnd: Boolean? = null
    private var lastDarkMode: Boolean? = null
    private var lastPowerSave: Boolean? = null
    private var lastRotation: Int? = null
    private var lastVpn: Boolean? = null
    private var userReceiver: BroadcastReceiver? = null
    private var userSchemeReceiver: BroadcastReceiver? = null
    private var userActions: Set<String> = emptySet()
    private var userSchemes: Set<String> = emptySet()
    private var vpnCallback: ConnectivityManager.NetworkCallback? = null

    fun start() {
        if (receiver != null) return
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_DATE_CHANGED)
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
            addAction(Intent.ACTION_LOCALE_CHANGED)
            addAction(Intent.ACTION_WALLPAPER_CHANGED)
            addAction(Intent.ACTION_SHUTDOWN)
            addAction(Intent.ACTION_DEVICE_STORAGE_LOW)
            addAction(AlarmManager.ACTION_NEXT_ALARM_CLOCK_CHANGED)
            addAction(LocationManager.PROVIDERS_CHANGED_ACTION)
            addAction(LocationManager.MODE_CHANGED_ACTION)
            addAction(NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED)
            addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
            addAction(Intent.ACTION_CONFIGURATION_CHANGED)
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        }
        lastLocation = readLocationEnabled()
        lastDnd = readDndEnabled()
        lastDarkMode = readDarkModeEnabled()
        lastPowerSave = readPowerSaveEnabled()
        lastRotation = readRotation()
        lastMobileData = readMobileDataEnabled()
        lastVpn = readVpnConnected()
        runCatching {
            val connectivity = context.getSystemService(ConnectivityManager::class.java) ?: return@runCatching
            val callback = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) = emitVpnStatus()
                override fun onLost(network: Network) = emitVpnStatus()
            }
            connectivity.registerNetworkCallback(
                NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_VPN).build(),
                callback,
            )
            vpnCallback = callback
        }
        runCatching {
            val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
                override fun onChange(selfChange: Boolean) {
                    emitMobileDataStatus()
                }
            }
            context.contentResolver.registerContentObserver(
                Settings.Global.getUriFor("mobile_data"),
                false,
                observer,
            )
            mobileObserver = observer
        }
        val next = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                onBroadcast(intent)
            }
        }
        register(context, next, filter)
        receiver = next

        // Volume broadcasts carry a file: URI; a separate filter preserves data-less matches.
        // Sharing the receiver lets stop() unregister both filters together.
        val mediaFilter = IntentFilter().apply {
            addAction(Intent.ACTION_MEDIA_MOUNTED)
            addAction(Intent.ACTION_MEDIA_UNMOUNTED)
            addAction(Intent.ACTION_MEDIA_REMOVED)
            addDataScheme("file")
        }
        register(context, next, mediaFilter)

        // Package broadcasts carry a package: data URI. An IntentFilter without a matching data
        // scheme silently fails to match them, so they need their own filter.
        val packageFilter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_REPLACED)
            addDataScheme("package")
        }
        val packages = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                onBroadcast(intent)
            }
        }
        register(context, packages, packageFilter)
        packageReceiver = packages
    }

    fun sync(currentRules: List<TriggerRule>) {
        syncSettingObservers(currentRules)
        syncAccessibilityObserver(currentRules)
        syncPeriodic(currentRules)
        syncUserBroadcasts(currentRules)
    }

    private fun syncUserBroadcasts(currentRules: List<TriggerRule>) {
        val components = currentRules.asSequence()
            .filter { it.enabled }
            .flatMap { it.triggers.asSequence() }
            .filter { it.enabled && it.typeId == TriggerTypes.USER_BROADCAST }
            .toList()
        val actions = components.asSequence()
            .flatMap { component ->
                component.params["actions"]?.jsonPrimitive?.content.orEmpty().lineSequence()
            }
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toSet()
        val schemes = components.asSequence()
            .map { it.params["dataScheme"]?.jsonPrimitive?.content?.trim().orEmpty() }
            .toSet()
        val wantsAnyData = schemes.isEmpty() || "" in schemes
        val dataSchemes = schemes.filter { it.isNotEmpty() }
        if (actions == userActions && schemes == userSchemes &&
            (userReceiver != null || userSchemeReceiver != null)
        ) return
        userReceiver?.let { runCatching { context.unregisterReceiver(it) } }
        userSchemeReceiver?.let { runCatching { context.unregisterReceiver(it) } }
        userReceiver = null
        userSchemeReceiver = null
        userActions = actions
        userSchemes = schemes
        if (actions.isEmpty()) return
        fun receiver() = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                val action = intent.action ?: return
                if (action !in userActions) return
                val extras = intent.extras?.keySet().orEmpty()
                    .asSequence()
                    .take(32)
                    .mapNotNull { key ->
                        when (val value = intent.extras?.get(key)) {
                            is String, is Number, is Boolean -> "$key=$value"
                            else -> null
                        }
                    }
                    .joinToString("\n")
                    .take(4_000)
                emit(
                    TriggerEvent(
                        kind = TriggerKinds.USER_BROADCAST,
                        source = TriggerSource.BROADCAST,
                        atEpochMs = System.currentTimeMillis(),
                        data = mapOf(
                            "broadcast.action" to action,
                            "broadcast.scheme" to (intent.data?.scheme.orEmpty()),
                            "broadcast.data" to (intent.dataString.orEmpty()),
                            "broadcast.extras" to extras,
                        ),
                    ),
                )
            }
        }
        if (wantsAnyData) {
            val noScheme = receiver()
            register(context, noScheme, IntentFilter().apply { actions.forEach(::addAction) }, exported = true)
            userReceiver = noScheme
        }
        if (dataSchemes.isNotEmpty()) {
            val schemeReceiver = receiver()
            register(
                context,
                schemeReceiver,
                IntentFilter().apply {
                    actions.forEach(::addAction)
                    dataSchemes.forEach(::addDataScheme)
                },
                exported = true,
            )
            userSchemeReceiver = schemeReceiver
        }
    }

    fun stop() {
        receiver?.let { runCatching { context.unregisterReceiver(it) } }
        receiver = null
        packageReceiver?.let { runCatching { context.unregisterReceiver(it) } }
        packageReceiver = null
        observers.keys.toList().forEach(::unobserve)
        periodicJob?.cancel()
        periodicJob = null
        periodicShape = ""
        lastTickAt.clear()
        lastStorageCheckAt = 0L
        lastAccessibilityValue = null
        mobileObserver?.let { runCatching { context.contentResolver.unregisterContentObserver(it) } }
        mobileObserver = null
        lastMobileData = null
        lastLocation = null
        lastDnd = null
        lastDarkMode = null
        lastPowerSave = null
        lastRotation = null
        lastVpn = null
        userReceiver?.let { runCatching { context.unregisterReceiver(it) } }
        userReceiver = null
        userSchemeReceiver?.let { runCatching { context.unregisterReceiver(it) } }
        userSchemeReceiver = null
        userActions = emptySet()
        userSchemes = emptySet()
        vpnCallback?.let { runCatching { context.getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(it) } }
        vpnCallback = null
    }

    private fun onBroadcast(intent: Intent) {
        when (intent.action) {
            Intent.ACTION_DATE_CHANGED -> emitTime("date")
            Intent.ACTION_TIME_CHANGED -> emitTime("time")
            Intent.ACTION_TIMEZONE_CHANGED -> emitTime("timezone")
            Intent.ACTION_LOCALE_CHANGED -> emit(
                TriggerEvent(
                    kind = TriggerKinds.LOCALE_CHANGED,
                    source = TriggerSource.BROADCAST,
                    atEpochMs = System.currentTimeMillis(),
                    data = mapOf("locale.tag" to Locale.getDefault().toLanguageTag()),
                ),
            )
            Intent.ACTION_WALLPAPER_CHANGED -> emitSimple(TriggerKinds.WALLPAPER_CHANGED)
            Intent.ACTION_SHUTDOWN -> emitSimple(TriggerKinds.SHUTDOWN)
            Intent.ACTION_MEDIA_MOUNTED -> emitMedia("mounted", intent)
            Intent.ACTION_MEDIA_UNMOUNTED -> emitMedia("unmounted", intent)
            Intent.ACTION_MEDIA_REMOVED -> emitMedia("removed", intent)
            Intent.ACTION_DEVICE_STORAGE_LOW -> emitStorageLow()
            Intent.ACTION_PACKAGE_ADDED -> emitPackage("added", intent)
            Intent.ACTION_PACKAGE_REMOVED -> emitPackage("removed", intent)
            Intent.ACTION_PACKAGE_REPLACED -> emitPackage("replaced", intent)
            AlarmManager.ACTION_NEXT_ALARM_CLOCK_CHANGED -> emitNextAlarm()
            LocationManager.PROVIDERS_CHANGED_ACTION,
            LocationManager.MODE_CHANGED_ACTION -> emitLocationStatus()
            NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED -> emitDndStatus()
            PowerManager.ACTION_POWER_SAVE_MODE_CHANGED -> emitPowerSaveStatus()
            Intent.ACTION_CONFIGURATION_CHANGED -> {
                emitDarkModeStatus()
                emitRotationStatus()
            }
            UsbManager.ACTION_USB_DEVICE_ATTACHED -> emitUsbStatus(intent, "attached")
            UsbManager.ACTION_USB_DEVICE_DETACHED -> emitUsbStatus(intent, "detached")
        }
    }

    private fun emitEnabledStatus(kind: String, enabled: Boolean) {
        emit(
            TriggerEvent(
                kind = kind,
                source = TriggerSource.BROADCAST,
                atEpochMs = System.currentTimeMillis(),
                data = mapOf("enabled" to enabled.toString(), "state" to if (enabled) "on" else "off"),
            ),
        )
    }

    private fun emitLocationStatus() {
        val enabled = readLocationEnabled() ?: return
        if (enabled == lastLocation) return
        lastLocation = enabled
        emitEnabledStatus(TriggerKinds.LOCATION_STATUS, enabled)
    }

    private fun emitDndStatus() {
        val enabled = readDndEnabled() ?: return
        if (enabled == lastDnd) return
        lastDnd = enabled
        emitEnabledStatus(TriggerKinds.DND_STATUS, enabled)
    }

    private fun emitDarkModeStatus() {
        val enabled = readDarkModeEnabled() ?: return
        if (enabled == lastDarkMode) return
        lastDarkMode = enabled
        emitEnabledStatus(TriggerKinds.DARK_MODE_STATUS, enabled)
    }

    private fun emitPowerSaveStatus() {
        val enabled = readPowerSaveEnabled() ?: return
        if (enabled == lastPowerSave) return
        lastPowerSave = enabled
        emitEnabledStatus(TriggerKinds.POWER_SAVE_STATUS, enabled)
    }

    private fun emitMobileDataStatus() {
        val enabled = readMobileDataEnabled() ?: return
        if (enabled == lastMobileData) return
        lastMobileData = enabled
        emitEnabledStatus(TriggerKinds.MOBILE_DATA_STATUS, enabled)
    }

    private fun emitVpnStatus() {
        val enabled = readVpnConnected() ?: return
        if (enabled == lastVpn) return
        lastVpn = enabled
        emitEnabledStatus(TriggerKinds.VPN_STATUS, enabled)
    }

    private fun emitRotationStatus() {
        val rotation = readRotation() ?: return
        if (rotation == lastRotation) return
        lastRotation = rotation
        val degree = when (rotation) {
            Surface.ROTATION_90 -> 90
            Surface.ROTATION_180 -> 180
            Surface.ROTATION_270 -> 270
            else -> 0
        }
        emit(
            TriggerEvent(
                kind = TriggerKinds.SCREEN_ROTATION,
                source = TriggerSource.BROADCAST,
                atEpochMs = System.currentTimeMillis(),
                data = mapOf("rotation.degree" to degree.toString(), "rotation.surface" to rotation.toString()),
            ),
        )
    }

    private fun emitUsbStatus(intent: Intent, action: String) {
        @Suppress("DEPRECATION")
        val device = intent.getParcelableExtra<UsbDevice>(UsbManager.EXTRA_DEVICE)
        emit(
            TriggerEvent(
                kind = TriggerKinds.USB_DEVICE,
                source = TriggerSource.BROADCAST,
                atEpochMs = System.currentTimeMillis(),
                data = buildMap {
                    put("usb.action", action)
                    put("usb.product", device?.productName.orEmpty())
                    put("usb.manufacturer", device?.manufacturerName.orEmpty())
                },
            ),
        )
    }

    private fun readLocationEnabled(): Boolean? = runCatching {
        val manager = context.getSystemService(LocationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            manager?.isLocationEnabled
        } else {
            val mode = Settings.Secure.getInt(
                context.contentResolver,
                Settings.Secure.LOCATION_MODE,
                Settings.Secure.LOCATION_MODE_OFF,
            )
            mode != Settings.Secure.LOCATION_MODE_OFF
        }
    }.getOrNull()

    private fun readDndEnabled(): Boolean? {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return null
        val filter = manager.currentInterruptionFilter
        if (filter == NotificationManager.INTERRUPTION_FILTER_UNKNOWN) return null
        return filter != NotificationManager.INTERRUPTION_FILTER_ALL
    }

    private fun readDarkModeEnabled(): Boolean? = runCatching {
        val mode = context.resources.configuration.uiMode and
            android.content.res.Configuration.UI_MODE_NIGHT_MASK
        mode == android.content.res.Configuration.UI_MODE_NIGHT_YES
    }.getOrNull()

    private fun readPowerSaveEnabled(): Boolean? =
        runCatching { context.getSystemService(PowerManager::class.java)?.isPowerSaveMode }.getOrNull()

    private fun readMobileDataEnabled(): Boolean? = readMobileDataState(context)

    private fun readVpnConnected(): Boolean? = runCatching {
        val manager = context.getSystemService(ConnectivityManager::class.java) ?: return@runCatching false
        @Suppress("DEPRECATION")
        val all = manager.allNetworks
        if (all.isNotEmpty()) {
            all.any { manager.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true }
        } else {
            val network = manager.activeNetwork ?: return@runCatching false
            manager.getNetworkCapabilities(network)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
        }
    }.getOrNull()

    private fun readRotation(): Int? = runCatching {
        context.getSystemService(DisplayManager::class.java)
            ?.getDisplay(Display.DEFAULT_DISPLAY)
            ?.rotation
    }.getOrNull()

    private fun emitTime(kind: String) {
        emit(
            TriggerEvent(
                kind = TriggerKinds.SYSTEM_TIME_CHANGED,
                source = TriggerSource.BROADCAST,
                atEpochMs = System.currentTimeMillis(),
                data = mapOf("event" to kind),
            ),
        )
    }

    private fun emitSimple(kind: String) {
        emit(TriggerEvent(kind, TriggerSource.BROADCAST, System.currentTimeMillis()))
    }

    private fun emitMedia(event: String, intent: Intent) {
        emit(
            TriggerEvent(
                kind = TriggerKinds.STORAGE_MEDIA,
                source = TriggerSource.BROADCAST,
                atEpochMs = System.currentTimeMillis(),
                data = mapOf(
                    "event" to event,
                    "storage.path" to intent.data?.path.orEmpty(),
                ),
            ),
        )
    }

    private fun emitPackage(event: String, intent: Intent) {
        // An update is delivered as REMOVED(replacing) -> ADDED(replacing) -> REPLACED. Only
        // REPLACED is surfaced, otherwise one update would run the rule two or three times.
        val replacing = intent.getBooleanExtra(Intent.EXTRA_REPLACING, false)
        if (intent.action != Intent.ACTION_PACKAGE_REPLACED && replacing) return
        val packageName = intent.data?.schemeSpecificPart?.takeIf { it.isNotBlank() } ?: return
        emit(
            TriggerEvent(
                kind = TriggerKinds.PACKAGE_CHANGE,
                source = TriggerSource.BROADCAST,
                atEpochMs = System.currentTimeMillis(),
                data = mapOf(
                    "event" to event,
                    "package.name" to packageName,
                    "package.label" to labelOf(packageName),
                ),
            ),
        )
    }

    private fun emitStorageLow() {
        val free = freePercent() ?: return
        emit(
            TriggerEvent(
                kind = TriggerKinds.STORAGE_LOW,
                source = TriggerSource.BROADCAST,
                atEpochMs = System.currentTimeMillis(),
                data = mapOf("storage.freePercent" to free.toString()),
            ),
        )
    }

    private fun emitNextAlarm() {
        val manager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
        val info = manager?.nextAlarmClock
        val formatter = SimpleDateFormat("HH:mm", Locale.getDefault())
        emit(
            TriggerEvent(
                kind = TriggerKinds.NEXT_ALARM_CHANGED,
                source = TriggerSource.BROADCAST,
                atEpochMs = System.currentTimeMillis(),
                data = mapOf(
                    "alarm.time" to (info?.let { formatter.format(Date(it.triggerTime)) } ?: ""),
                    "alarm.package" to (info?.showIntent?.creatorPackage ?: ""),
                ),
            ),
        )
    }

    private fun syncSettingObservers(currentRules: List<TriggerRule>) {
        val wanted = currentRules.any { rule ->
            rule.triggers.any { it.enabled && it.typeId == TriggerTypes.SETTING_CHANGED }
        }
        val targets = listOf("system" to Settings.System.CONTENT_URI) +
            listOf("secure" to Settings.Secure.CONTENT_URI) +
            listOf("global" to Settings.Global.CONTENT_URI)
        if (!wanted) {
            targets.forEach { (_, uri) -> unobserve(uri) }
            return
        }
        targets.forEach { (namespace, uri) ->
            observe(uri, notifyForDescendants = true) { changed ->
                val key = changed?.lastPathSegment?.takeIf { it.isNotEmpty() && it != namespace }
                    ?: return@observe
                val value = readSetting(namespace, key).orEmpty()
                emit(
                    TriggerEvent(
                        kind = TriggerKinds.SETTING_CHANGED,
                        source = TriggerSource.BROADCAST,
                        atEpochMs = System.currentTimeMillis(),
                        data = mapOf(
                            "setting.namespace" to namespace,
                            "setting.key" to key,
                            "setting.value" to value,
                        ),
                    ),
                )
            }
        }
    }

    private fun syncAccessibilityObserver(currentRules: List<TriggerRule>) {
        val wanted = currentRules.any { rule ->
            rule.triggers.any { it.enabled && it.typeId == TriggerTypes.ACCESSIBILITY_CHANGED }
        }
        val uri = Settings.Secure.getUriFor(Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
        if (!wanted) {
            unobserve(uri)
            lastAccessibilityValue = null
            return
        }
        observe(uri, notifyForDescendants = false) {
            val raw = readSetting("secure", Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
            if (raw == lastAccessibilityValue) return@observe
            lastAccessibilityValue = raw
            val services = raw.split(':').map { it.trim() }.filter { it.isNotEmpty() }
            emit(
                TriggerEvent(
                    kind = TriggerKinds.ACCESSIBILITY_CHANGED,
                    source = TriggerSource.BROADCAST,
                    atEpochMs = System.currentTimeMillis(),
                    data = mapOf(
                        "accessibility.count" to services.size.toString(),
                        "accessibility.services" to services.joinToString(","),
                    ),
                ),
            )
        }
    }

    private fun syncPeriodic(currentRules: List<TriggerRule>) {
        val bindings = periodicBindings(currentRules)
        val tickKeys = bindings.filter { it.component.typeId == TriggerTypes.TICK }.map { it.key }.sorted()
        val lowKeys = bindings.filter { it.component.typeId == TriggerTypes.STORAGE_LOW }.map { it.key }.sorted()
        val shape = tickKeys.joinToString(",") + "|" + lowKeys.joinToString(",")
        if (shape == periodicShape && periodicJob?.isActive == true) return
        periodicShape = shape
        periodicJob?.cancel()
        lastTickAt.keys.retainAll(tickKeys.toSet())
        if (bindings.isEmpty()) {
            periodicJob = null
            return
        }
        periodicJob = scope.launch {
            while (isActive) {
                val live = periodicBindings(rules())
                val ticks = live.filter { it.component.typeId == TriggerTypes.TICK }
                val low = live.filter { it.component.typeId == TriggerTypes.STORAGE_LOW }
                delay(if (ticks.isNotEmpty()) 1_000L else 60_000L)
                val nowElapsed = android.os.SystemClock.elapsedRealtime()
                val nowEpoch = System.currentTimeMillis()
                for (binding in ticks) {
                    val seconds = runCatching {
                        binding.component.params["interval"]?.jsonPrimitive?.intOrNull
                    }.getOrNull()?.coerceIn(MIN_TICK_SECONDS, MAX_TICK_SECONDS)
                        ?: DEFAULT_TICK_SECONDS
                    val intervalMs = seconds * 1_000L
                    val previous = lastTickAt[binding.key]
                    if (previous == null) {
                        lastTickAt[binding.key] = nowElapsed
                        continue
                    }
                    if (nowElapsed - previous < intervalMs) continue
                    lastTickAt[binding.key] = nowElapsed
                    emit(
                        TriggerEvent(
                            kind = TriggerKinds.TICK,
                            source = TriggerSource.BROADCAST,
                            atEpochMs = nowEpoch,
                            data = mapOf("tick.interval" to seconds.toString()),
                            targetRuleId = binding.rule.id,
                            targetTriggerIndex = binding.triggerIndex,
                        ),
                    )
                }
                if (low.isNotEmpty() && nowElapsed - lastStorageCheckAt >= STORAGE_CHECK_MS) {
                    lastStorageCheckAt = nowElapsed
                    val free = freePercent() ?: continue
                    emit(
                        TriggerEvent(
                            kind = TriggerKinds.STORAGE_LOW,
                            source = TriggerSource.BROADCAST,
                            atEpochMs = nowEpoch,
                            data = mapOf("storage.freePercent" to free.toString()),
                        ),
                    )
                }
            }
        }
    }

    private fun periodicBindings(currentRules: List<TriggerRule>): List<TriggerBinding> =
        currentRules.asSequence()
            .filter { it.enabled }
            .flatMap { TriggerPlan.bindings(it).asSequence() }
            .filter {
                it.source == TriggerSource.BROADCAST &&
                    (it.component.typeId == TriggerTypes.TICK ||
                        it.component.typeId == TriggerTypes.STORAGE_LOW)
            }
            .toList()

    private fun observe(uri: Uri, notifyForDescendants: Boolean, onChange: (Uri?) -> Unit) {
        if (observers.containsKey(uri)) return
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean, uri: Uri?) {
                onChange(uri)
            }
        }
        val registered = runCatching {
            context.contentResolver.registerContentObserver(uri, notifyForDescendants, observer)
            true
        }.getOrDefault(false)
        if (registered) observers[uri] = observer
    }

    private fun unobserve(uri: Uri) {
        observers.remove(uri)?.let { observer ->
            runCatching { context.contentResolver.unregisterContentObserver(observer) }
        }
    }

    private fun readSetting(namespace: String, key: String): String? = runCatching {
        val resolver: ContentResolver = context.contentResolver
        when (namespace) {
            "system" -> Settings.System.getString(resolver, key)
            "secure" -> Settings.Secure.getString(resolver, key)
            "global" -> Settings.Global.getString(resolver, key)
            else -> null
        }
    }.getOrNull()

    private fun labelOf(packageName: String): String = runCatching {
        val manager = context.packageManager
        manager.getApplicationLabel(manager.getApplicationInfo(packageName, 0)).toString()
    }.getOrDefault("")

    private fun freePercent(): Int? = runCatching {
        val stat = StatFs(context.filesDir.absolutePath)
        val total = stat.totalBytes
        if (total <= 0L) null else ((stat.availableBytes * 100L) / total).toInt().coerceIn(0, 100)
    }.getOrNull()

    private companion object {
        const val MIN_TICK_SECONDS = 5
        const val MAX_TICK_SECONDS = 86_400
        const val DEFAULT_TICK_SECONDS = 30
        const val STORAGE_CHECK_MS = 60_000L
    }
}

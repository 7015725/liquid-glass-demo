package com.flowglass.demo.system.exec

import android.accessibilityservice.AccessibilityService
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.Ringtone
import android.media.RingtoneManager
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import com.flowglass.demo.system.FlowAccessibilityService
import com.flowglass.demo.system.RootInfo
import com.flowglass.engine.BuiltInActions
import com.flowglass.engine.ParameterCodec
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import java.util.concurrent.atomic.AtomicReference

internal fun parseActionParams(typeId: String, raw: String): Map<String, JsonElement> {
    val meta = BuiltInActions.metadata.firstOrNull { it.typeId == typeId } ?: return emptyMap()
    return runCatching { ParameterCodec.parseComponent(meta, raw) }
        .getOrElse { meta.params.associate { it.key to it.defaultValue } }
}

internal fun Map<String, JsonElement>.str(key: String, default: String = ""): String =
    (this[key] as? JsonPrimitive)?.contentOrNull ?: default

internal fun Map<String, JsonElement>.longVal(key: String, default: Long = 0L): Long =
    (this[key] as? JsonPrimitive)?.longOrNull ?: default

internal fun Map<String, JsonElement>.intVal(key: String, default: Int = 0): Int =
    (this[key] as? JsonPrimitive)?.intOrNull ?: default

internal fun shellQuote(text: String): String = "'" + text.replace("'", "'\\''") + "'"

/**
 * Runtime handlers for Phase 1A system & hardware control actions (Normal & Root layers).
 */
internal object SystemControlActions {
    private val bgScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val wakeLockLock = Any()
    private var managedWakeLock: PowerManager.WakeLock? = null
    private var wakeReleaseJob: Job? = null

    private val ringtoneLock = Any()
    private val activeRingtone = AtomicReference<Ringtone?>(null)
    private var ringtoneStopJob: Job? = null

    private val focusLock = Any()
    private var activeFocusRequest: AudioFocusRequest? = null
    private var focusReleaseJob: Job? = null

    // ── Auto Brightness ───────────────────────────────────────────────────
    suspend fun autoBrightnessNormal(context: Context, raw: String): TaskOutcome = withContext(Dispatchers.IO) {
        if (!Settings.System.canWrite(context)) {
            return@withContext TaskOutcome(StepStatus.FAILURE, "缺少修改系统设置权限")
        }
        val mode = TaskParameters.mode(raw)
        val current = runCatching {
            Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE)
        }.getOrDefault(Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
        val enable = when (mode) {
            SwitchMode.ON -> true
            SwitchMode.OFF -> false
            SwitchMode.TOGGLE -> current != Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC
        }
        val target = if (enable) Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC
        else Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL
        val ok = Settings.System.putInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS_MODE, target)
        if (ok) TaskOutcome(StepStatus.SUCCESS, if (enable) "已开启自动亮度" else "已关闭自动亮度")
        else TaskOutcome(StepStatus.FAILURE, "写入自动亮度设置失败")
    }

    suspend fun autoBrightnessRoot(raw: String, root: RootInfo): TaskOutcome {
        val mode = TaskParameters.mode(raw)
        val enable = when (mode) {
            SwitchMode.ON -> true
            SwitchMode.OFF -> false
            SwitchMode.TOGGLE -> {
                val cur = RootSessions.run(root, "settings get system screen_brightness_mode", timeoutMs = 5_000)
                cur.output.trim() != "1"
            }
        }
        val v = if (enable) 1 else 0
        val res = RootSessions.run(root, "settings put system screen_brightness_mode $v", timeoutMs = 8_000)
        return rootResult(res, if (enable) "已开启自动亮度（Root）" else "已关闭自动亮度（Root）", "切换自动亮度失败")
    }

    // ── Dark Mode (Root) ──────────────────────────────────────────────────
    suspend fun darkModeRoot(raw: String, root: RootInfo): TaskOutcome {
        val mode = TaskParameters.mode(raw)
        val enable = when (mode) {
            SwitchMode.ON -> true
            SwitchMode.OFF -> false
            SwitchMode.TOGGLE -> {
                val cur = RootSessions.run(root, "cmd uimode night", timeoutMs = 5_000)
                !cur.output.contains("yes", ignoreCase = true)
            }
        }
        val arg = if (enable) "yes" else "no"
        val res = RootSessions.run(root, "cmd uimode night $arg", timeoutMs = 8_000)
        return rootResult(res, if (enable) "已开启深色模式（Root）" else "已关闭深色模式（Root）", "切换深色模式失败")
    }

    // ── Location Switch ───────────────────────────────────────────────────
    suspend fun locationSwitchNormal(context: Context): TaskOutcome =
        openSettingsPage(context, Settings.ACTION_LOCATION_SOURCE_SETTINGS, "已打开定位设置页，请手动确认")

    suspend fun locationSwitchRoot(raw: String, root: RootInfo): TaskOutcome {
        val mode = TaskParameters.mode(raw)
        val enable = when (mode) {
            SwitchMode.ON -> true
            SwitchMode.OFF -> false
            SwitchMode.TOGGLE -> {
                val cur = RootSessions.run(root, "settings get secure location_mode", timeoutMs = 5_000)
                cur.output.trim() == "0" || cur.output.trim().equals("null", ignoreCase = true)
            }
        }
        val value = if (enable) 3 else 0
        val res = RootSessions.run(root, "settings put secure location_mode $value", timeoutMs = 8_000)
        return rootResult(res, if (enable) "已开启定位服务（Root）" else "已关闭定位服务（Root）", "切换定位服务失败")
    }

    // ── NFC Switch ────────────────────────────────────────────────────────
    suspend fun nfcSwitchNormal(context: Context): TaskOutcome =
        openSettingsPage(context, Settings.ACTION_NFC_SETTINGS, "已打开 NFC 设置页，请手动确认")

    suspend fun nfcSwitchRoot(context: Context, raw: String, root: RootInfo): TaskOutcome {
        val mode = TaskParameters.mode(raw)
        val enable = when (mode) {
            SwitchMode.ON -> true
            SwitchMode.OFF -> false
            SwitchMode.TOGGLE -> {
                val adapter = runCatching { android.nfc.NfcAdapter.getDefaultAdapter(context) }.getOrNull()
                adapter?.isEnabled != true
            }
        }
        val cmd = if (enable) "svc nfc enable" else "svc nfc disable"
        val res = RootSessions.run(root, cmd, timeoutMs = 8_000)
        return rootResult(res, if (enable) "已开启 NFC（Root）" else "已关闭 NFC（Root）", "切换 NFC 失败")
    }

    // ── Hotspot Switch ────────────────────────────────────────────────────
    suspend fun hotspotSwitchNormal(context: Context): TaskOutcome =
        openSettingsPage(context, Settings.ACTION_WIRELESS_SETTINGS, "已打开网络与热点设置页，请手动确认")

    suspend fun hotspotSwitchRoot(raw: String, root: RootInfo): TaskOutcome {
        val mode = TaskParameters.mode(raw)
        val enable = when (mode) {
            SwitchMode.ON -> true
            SwitchMode.OFF -> false
            SwitchMode.TOGGLE -> {
                val tether = RootSessions.run(
                    root,
                    "dumpsys tethering | grep -i -m 1 TetheredState || true",
                    timeoutMs = 5_000,
                    outputLimit = 4_000,
                )
                val activeByTether = tether.output.contains("TetheredState", ignoreCase = true)
                if (activeByTether) {
                    false
                } else {
                    val st = RootSessions.run(root, "cmd wifi status", timeoutMs = 5_000)
                    !st.output.contains("SoftApState: enabled", ignoreCase = true) &&
                        !st.output.contains("AP enabled", ignoreCase = true)
                }
            }
        }
        if (!enable) {
            val res = RootSessions.run(
                root,
                "cmd connectivity stop-tethering wifi 2>/dev/null || cmd wifi stop-softap",
                timeoutMs = 10_000,
            )
            return rootResult(res, "已关闭个人热点（Root）", "关闭个人热点失败")
        }
        val res = RootSessions.run(root, "cmd connectivity start-tethering wifi", timeoutMs = 10_000)
        if (!res.timedOut && res.exitCode == 0) {
            return TaskOutcome(StepStatus.SUCCESS, "已开启个人热点（Root）")
        }
        if (res.combinedOutput.contains("Unknown command", ignoreCase = true)) {
            return TaskOutcome(
                StepStatus.FAILURE,
                "当前系统不支持命令行静默开启个人热点（Android 11+ 限制），可改用普通层打开热点设置页",
            )
        }
        return rootResult(res, "已开启个人热点（Root）", "开启个人热点失败")
    }

    // ── Master Sync ───────────────────────────────────────────────────────
    suspend fun masterSyncNormal(raw: String): TaskOutcome = withContext(Dispatchers.IO) {
        val mode = TaskParameters.mode(raw)
        val enable = when (mode) {
            SwitchMode.ON -> true
            SwitchMode.OFF -> false
            SwitchMode.TOGGLE -> !ContentResolver.getMasterSyncAutomatically()
        }
        runCatching {
            ContentResolver.setMasterSyncAutomatically(enable)
        }.fold(
            onSuccess = { TaskOutcome(StepStatus.SUCCESS, if (enable) "已开启自动同步" else "已关闭自动同步") },
            onFailure = { TaskOutcome(StepStatus.FAILURE, "切换自动同步失败：${it.message.orEmpty()}") },
        )
    }

    suspend fun masterSyncRoot(raw: String, root: RootInfo): TaskOutcome {
        val direct = masterSyncNormal(raw)
        if (direct.status == StepStatus.SUCCESS) return direct
        val mode = TaskParameters.mode(raw)
        val enable = when (mode) {
            SwitchMode.ON -> true
            SwitchMode.OFF -> false
            SwitchMode.TOGGLE -> runCatching { !ContentResolver.getMasterSyncAutomatically() }.getOrElse {
                return TaskOutcome(StepStatus.FAILURE, "读取当前自动同步状态失败：${it.message.orEmpty()}")
            }
        }
        // WRITE_SYNC_SETTINGS is declared in AndroidManifest.xml; if OEM policy revoked or
        // restricted direct setting, retry via ContentResolver after ensuring app-op access.
        RootSessions.run(
            root,
            "cmd appops set com.flowglass.demo WRITE_SETTINGS allow 2>/dev/null; true",
            timeoutMs = 5_000,
        )
        return runCatching {
            ContentResolver.setMasterSyncAutomatically(enable)
        }.fold(
            onSuccess = {
                TaskOutcome(StepStatus.SUCCESS, if (enable) "已开启自动同步（Root）" else "已关闭自动同步（Root）")
            },
            onFailure = {
                TaskOutcome(StepStatus.FAILURE, "切换自动同步失败：${it.message.orEmpty()}")
            },
        )
    }

    // ── Screen Power ──────────────────────────────────────────────────────
    suspend fun screenPowerNormal(context: Context, raw: String): TaskOutcome {
        val params = parseActionParams("action.screen_power", raw)
        return when (params.str("action", "lock")) {
            "wakeup" -> {
                val pm = context.getSystemService(PowerManager::class.java)
                    ?: return TaskOutcome(StepStatus.FAILURE, "电源服务不可用")
                @Suppress("DEPRECATION")
                val wl = pm.newWakeLock(
                    PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP,
                    "flowglass:wakeup",
                )
                wl.acquire(3_000L)
                runCatching { if (wl.isHeld) wl.release() }
                TaskOutcome(StepStatus.SUCCESS, "已点亮屏幕")
            }
            "sleep", "lock" -> {
                val a11y = FlowAccessibilityService.instance
                    ?: return TaskOutcome(StepStatus.FAILURE, "无障碍服务未启用")
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
                    return TaskOutcome(StepStatus.FAILURE, "锁屏需要 Android 9 及以上")
                }
                val ok = a11y.perform(AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN)
                if (ok) TaskOutcome(StepStatus.SUCCESS, "已锁定屏幕")
                else TaskOutcome(StepStatus.FAILURE, "锁屏执行失败")
            }
            "power_menu" -> {
                val a11y = FlowAccessibilityService.instance
                    ?: return TaskOutcome(StepStatus.FAILURE, "无障碍服务未启用")
                val ok = a11y.perform(AccessibilityService.GLOBAL_ACTION_POWER_DIALOG)
                if (ok) TaskOutcome(StepStatus.SUCCESS, "已打开电源菜单")
                else TaskOutcome(StepStatus.FAILURE, "无法打开电源菜单")
            }
            else -> TaskOutcome(StepStatus.FAILURE, "未知屏幕电源操作")
        }
    }

    suspend fun screenPowerRoot(raw: String, root: RootInfo): TaskOutcome {
        val params = parseActionParams("action.screen_power", raw)
        val (cmd, okText) = when (params.str("action", "lock")) {
            "wakeup" -> "input keyevent KEYCODE_WAKEUP" to "已点亮屏幕（Root）"
            "sleep" -> "input keyevent KEYCODE_SLEEP" to "已关闭屏幕（Root）"
            "lock" -> "input keyevent KEYCODE_SLEEP" to "已锁定屏幕（Root）"
            "power_menu" -> "input keyevent --longpress KEYCODE_POWER" to "已打开电源菜单（Root）"
            else -> return TaskOutcome(StepStatus.FAILURE, "未知屏幕电源操作")
        }
        val res = RootSessions.run(root, cmd, timeoutMs = 8_000)
        return rootResult(res, okText, "执行屏幕电源操作失败")
    }

    // ── Stay Awake ────────────────────────────────────────────────────────
    suspend fun stayAwakeNormal(context: Context, raw: String): TaskOutcome {
        val params = parseActionParams("action.stay_awake", raw)
        val mode = TaskParameters.mode(params.str("mode", "on"))
        val timeoutMs = params.longVal("timeout", 300_000L).let {
            if (it <= 0L) 30 * 60_000L else it.coerceIn(5_000L, 60 * 60_000L)
        }
        val pm = context.getSystemService(PowerManager::class.java)
            ?: return TaskOutcome(StepStatus.FAILURE, "电源服务不可用")
        return synchronized(wakeLockLock) {
            val isHeld = managedWakeLock?.isHeld == true
            val enable = when (mode) {
                SwitchMode.ON -> true
                SwitchMode.OFF -> false
                SwitchMode.TOGGLE -> !isHeld
            }
            if (!enable) {
                releaseWakeLockLocked()
                TaskOutcome(StepStatus.SUCCESS, "已取消屏幕常亮")
            } else {
                releaseWakeLockLocked()
                @Suppress("DEPRECATION")
                val wl = pm.newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK, "flowglass:stay_awake")
                wl.setReferenceCounted(false)
                wl.acquire(timeoutMs)
                managedWakeLock = wl
                wakeReleaseJob = bgScope.launch {
                    delay(timeoutMs)
                    synchronized(wakeLockLock) { releaseWakeLockLocked() }
                }
                TaskOutcome(StepStatus.SUCCESS, "已保持屏幕常亮（最长 ${timeoutMs / 1000} 秒）")
            }
        }
    }

    private fun releaseWakeLockLocked() {
        wakeReleaseJob?.cancel()
        wakeReleaseJob = null
        runCatching {
            val wl = managedWakeLock
            if (wl != null && wl.isHeld) wl.release()
        }
        managedWakeLock = null
    }

    suspend fun stayAwakeRoot(raw: String, root: RootInfo): TaskOutcome {
        val params = parseActionParams("action.stay_awake", raw)
        val mode = TaskParameters.mode(params.str("mode", "on"))
        val enable = when (mode) {
            SwitchMode.ON -> true
            SwitchMode.OFF -> false
            SwitchMode.TOGGLE -> {
                val cur = RootSessions.run(root, "settings get global stay_on_while_plugged_in", timeoutMs = 5_000)
                cur.output.trim() == "0" || cur.output.trim().equals("null", ignoreCase = true)
            }
        }
        val cmd = if (enable) "svc power stayon true" else "svc power stayon false"
        val res = RootSessions.run(root, cmd, timeoutMs = 8_000)
        return rootResult(res, if (enable) "已开启充电常亮（Root）" else "已关闭充电常亮（Root）", "设置屏幕常亮失败")
    }

    // ── Adjust Volume ─────────────────────────────────────────────────────
    fun adjustVolume(context: Context, raw: String): TaskOutcome {
        val params = parseActionParams("action.adjust_volume", raw)
        val audio = context.getSystemService(AudioManager::class.java)
            ?: return TaskOutcome(StepStatus.FAILURE, "音频服务不可用")
        val streamKey = params.str("stream", "media")
        val (stream, streamLabel) = when (streamKey) {
            "ring" -> AudioManager.STREAM_RING to "铃声"
            "notification" -> AudioManager.STREAM_NOTIFICATION to "通知"
            "alarm" -> AudioManager.STREAM_ALARM to "闹钟"
            "call" -> AudioManager.STREAM_VOICE_CALL to "通话"
            else -> AudioManager.STREAM_MUSIC to "媒体"
        }
        val flags = if (params.str("showUi", "off") == "on") AudioManager.FLAG_SHOW_UI else 0
        return when (val op = params.str("operation", "set")) {
            "set" -> {
                val pct = params.intVal("value", 50).coerceIn(0, 100)
                val max = audio.getStreamMaxVolume(stream)
                val target = kotlin.math.round(max * pct / 100.0).toInt().coerceIn(0, max)
                audio.setStreamVolume(stream, target, flags)
                TaskOutcome(StepStatus.SUCCESS, "${streamLabel}音量已设为 $pct%")
            }
            "raise" -> {
                audio.adjustStreamVolume(stream, AudioManager.ADJUST_RAISE, flags)
                TaskOutcome(StepStatus.SUCCESS, "已调高${streamLabel}音量")
            }
            "lower" -> {
                audio.adjustStreamVolume(stream, AudioManager.ADJUST_LOWER, flags)
                TaskOutcome(StepStatus.SUCCESS, "已调低${streamLabel}音量")
            }
            "mute" -> {
                audio.adjustStreamVolume(stream, AudioManager.ADJUST_MUTE, flags)
                TaskOutcome(StepStatus.SUCCESS, "${streamLabel}已静音")
            }
            "unmute" -> {
                audio.adjustStreamVolume(stream, AudioManager.ADJUST_UNMUTE, flags)
                TaskOutcome(StepStatus.SUCCESS, "${streamLabel}已取消静音")
            }
            "toggle_mute" -> {
                audio.adjustStreamVolume(stream, AudioManager.ADJUST_TOGGLE_MUTE, flags)
                TaskOutcome(StepStatus.SUCCESS, "已切换${streamLabel}静音状态")
            }
            else -> TaskOutcome(StepStatus.FAILURE, "未知音量操作：$op")
        }
    }

    // ── Screen Rotation ───────────────────────────────────────────────────
    suspend fun screenRotationNormal(context: Context, raw: String): TaskOutcome = withContext(Dispatchers.IO) {
        if (!Settings.System.canWrite(context)) {
            return@withContext TaskOutcome(StepStatus.FAILURE, "缺少修改系统设置权限")
        }
        val params = parseActionParams("action.screen_rotation", raw)
        val orientation = params.str("orientation", "rot_zero")
        val resolver = context.contentResolver
        if (orientation == "auto") {
            Settings.System.putInt(resolver, Settings.System.ACCELEROMETER_ROTATION, 1)
            return@withContext TaskOutcome(StepStatus.SUCCESS, "已恢复自动旋转")
        }
        val (rot, label) = rotationValue(orientation)
        Settings.System.putInt(resolver, Settings.System.ACCELEROMETER_ROTATION, 0)
        Settings.System.putInt(resolver, Settings.System.USER_ROTATION, rot)
        TaskOutcome(StepStatus.SUCCESS, "屏幕方向已固定为$label")
    }

    suspend fun screenRotationRoot(raw: String, root: RootInfo): TaskOutcome {
        val params = parseActionParams("action.screen_rotation", raw)
        val orientation = params.str("orientation", "rot_zero")
        if (orientation == "auto") {
            val res = RootSessions.run(root, "settings put system accelerometer_rotation 1", timeoutMs = 8_000)
            return rootResult(res, "已恢复自动旋转（Root）", "恢复自动旋转失败")
        }
        val (rot, label) = rotationValue(orientation)
        val res = RootSessions.run(
            root,
            "settings put system accelerometer_rotation 0 && settings put system user_rotation $rot",
            timeoutMs = 8_000,
        )
        return rootResult(res, "屏幕方向已固定为$label（Root）", "固定屏幕方向失败")
    }

    private fun rotationValue(orientation: String): Pair<Int, String> = when (orientation) {
        "rot_ninety" -> 1 to "横屏（90°）"
        "rot_one_eighty" -> 2 to "倒竖（180°）"
        "rot_two_seventy" -> 3 to "反横（270°）"
        else -> 0 to "竖屏（0°）"
    }

    // ── Play Ringtone ─────────────────────────────────────────────────────
    fun playRingtone(context: Context, raw: String): TaskOutcome {
        val params = parseActionParams("action.play_ringtone", raw)
        val kind = params.str("kind", "notification")
        val durationMs = params.longVal("duration", 3_000L).coerceIn(0L, 60_000L)
        return synchronized(ringtoneLock) {
            ringtoneStopJob?.cancel()
            ringtoneStopJob = null
            activeRingtone.getAndSet(null)?.let { runCatching { it.stop() } }
            if (kind == "stop") {
                return@synchronized TaskOutcome(StepStatus.SUCCESS, "已停止提示音播放")
            }
            val type = when (kind) {
                "alarm" -> RingtoneManager.TYPE_ALARM
                "ringtone" -> RingtoneManager.TYPE_RINGTONE
                else -> RingtoneManager.TYPE_NOTIFICATION
            }
            val uri = RingtoneManager.getDefaultUri(type)
                ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
                ?: return@synchronized TaskOutcome(StepStatus.FAILURE, "未找到系统默认提示音")
            val ringtone = RingtoneManager.getRingtone(context, uri)
                ?: return@synchronized TaskOutcome(StepStatus.FAILURE, "无法创建系统提示音播放器")
            runCatching {
                ringtone.play()
                activeRingtone.set(ringtone)
                if (durationMs > 0L) {
                    ringtoneStopJob = bgScope.launch {
                        delay(durationMs)
                        synchronized(ringtoneLock) {
                            if (activeRingtone.compareAndSet(ringtone, null)) {
                                runCatching { ringtone.stop() }
                            }
                        }
                    }
                }
                TaskOutcome(StepStatus.SUCCESS, "已播放提示音")
            }.getOrElse {
                TaskOutcome(StepStatus.FAILURE, "播放提示音失败：${it.message.orEmpty()}")
            }
        }
    }

    // ── Audio Focus ───────────────────────────────────────────────────────
    fun audioFocus(context: Context, raw: String): TaskOutcome {
        val params = parseActionParams("action.audio_focus", raw)
        val mode = params.str("mode", "gain")
        val durationMs = params.longVal("duration", 0L).coerceIn(0L, 3_600_000L)
        val audio = context.getSystemService(AudioManager::class.java)
            ?: return TaskOutcome(StepStatus.FAILURE, "音频服务不可用")
        return synchronized(focusLock) {
            focusReleaseJob?.cancel()
            focusReleaseJob = null
            activeFocusRequest?.let { prev ->
                runCatching { audio.abandonAudioFocusRequest(prev) }
                activeFocusRequest = null
            }
            if (mode == "abandon") {
                return@synchronized TaskOutcome(StepStatus.SUCCESS, "已释放音频焦点")
            }
            val gainType = if (mode == "duck") {
                AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK
            } else {
                AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE
            }
            val req = AudioFocusRequest.Builder(gainType)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build(),
                )
                .build()
            val granted = audio.requestAudioFocus(req) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
            if (!granted) {
                return@synchronized TaskOutcome(StepStatus.FAILURE, "系统拒绝授予音频焦点")
            }
            activeFocusRequest = req
            if (durationMs > 0L) {
                focusReleaseJob = bgScope.launch {
                    delay(durationMs)
                    synchronized(focusLock) {
                        if (activeFocusRequest === req) {
                            runCatching { audio.abandonAudioFocusRequest(req) }
                            activeFocusRequest = null
                        }
                    }
                }
            }
            TaskOutcome(
                StepStatus.SUCCESS,
                if (mode == "duck") "已申请压低其他音频焦点" else "已申请独占音频焦点",
            )
        }
    }

    // ── Sensors Off (Root) ────────────────────────────────────────────────
    suspend fun sensorsOffRoot(raw: String, root: RootInfo): TaskOutcome {
        val mode = TaskParameters.mode(raw)
        val enable = when (mode) {
            SwitchMode.ON -> true
            SwitchMode.OFF -> false
            SwitchMode.TOGGLE -> {
                val cur = RootSessions.run(root, "settings get global sensor_privacy_enabled", timeoutMs = 5_000)
                cur.output.trim() != "1"
            }
        }
        val state = if (enable) "enable" else "disable"
        val flag = if (enable) 1 else 0
        val cmd = "cmd sensor_privacy $state 0 microphone && cmd sensor_privacy $state 0 camera && " +
            "settings put global sensor_privacy_enabled $flag"
        val res = RootSessions.run(root, cmd, timeoutMs = 8_000)
        return rootResult(res, if (enable) "已停用传感器隐私开关（Root）" else "已恢复传感器隐私开关（Root）", "切换传感器状态失败")
    }

    // ── WiFi Connect / Disconnect (Root) ──────────────────────────────────
    suspend fun wifiConnectRoot(raw: String, root: RootInfo): TaskOutcome {
        val params = parseActionParams("action.wifi_connect", raw)
        val op = params.str("operation", "connect")
        if (op == "disconnect") {
            val res = RootSessions.run(root, "cmd wifi disconnect || wpa_cli disconnect", timeoutMs = 10_000)
            return rootResult(res, "已断开当前 WiFi（Root）", "断开 WiFi 失败")
        }
        val ssid = params.str("ssid").trim()
        if (ssid.isEmpty()) return TaskOutcome(StepStatus.FAILURE, "WiFi 名称不能为空")
        val security = when (params.str("security", "wpa")) {
            "wpa_three" -> "wpa3"
            "open" -> "open"
            else -> "wpa2"
        }
        val password = params.str("password")
        val cmd = if (security == "open") {
            "cmd wifi connect-network ${shellQuote(ssid)} open"
        } else {
            if (password.isEmpty()) return TaskOutcome(StepStatus.FAILURE, "加密 WiFi 必须填写密码")
            "cmd wifi connect-network ${shellQuote(ssid)} $security ${shellQuote(password)}"
        }
        val res = RootSessions.run(root, cmd, timeoutMs = 15_000)
        return rootResult(res, "已发起连接 WiFi：$ssid（Root）", "连接 WiFi 失败")
    }

    // ── SIM & 5G Control (Root, Experimental) ─────────────────────────────
    suspend fun simNetworkRoot(raw: String, root: RootInfo, context: Context? = null): TaskOutcome {
        val params = parseActionParams("action.sim_network", raw)
        val op = params.str("operation", "toggle_five_g")
        val slot = (params.intVal("slot", 1) - 1).coerceIn(0, 1)
        val subId = resolveSubId(context, slot)
        val cmd = when (op) {
            "enable_five_g" -> "cmd phone set-allowed-network-types-for-users -s $subId 524287"
            "disable_five_g" -> "cmd phone set-allowed-network-types-for-users -s $subId 32767"
            "toggle_five_g" -> {
                val cur = RootSessions.run(root, "settings get global preferred_network_mode$subId", timeoutMs = 5_000)
                val enable = cur.output.trim() != "26"
                if (enable) "cmd phone set-allowed-network-types-for-users -s $subId 524287"
                else "cmd phone set-allowed-network-types-for-users -s $subId 32767"
            }
            "switch_data_sim" -> "cmd phone set-default-data-sub-id $subId"
            "enable_slot" -> "cmd phone set-sim-power-state-for-slot $slot 1"
            "disable_slot" -> "cmd phone set-sim-power-state-for-slot $slot 0"
            else -> return TaskOutcome(StepStatus.FAILURE, "未知 SIM 与网络操作：$op")
        }
        val res = RootSessions.run(root, cmd, timeoutMs = 10_000)
        return rootResult(res, "已执行 SIM/网络控制命令（卡槽 ${slot + 1}）", "SIM/网络控制失败（部分 ROM 可能不支持）")
    }

    private fun resolveSubId(context: Context?, slot: Int): Int {
        if (context == null) return slot + 1
        return runCatching {
            val sm = context.getSystemService(android.telephony.SubscriptionManager::class.java)
            @Suppress("MissingPermission")
            sm?.getActiveSubscriptionInfoForSimSlotIndex(slot)?.subscriptionId
        }.getOrNull()?.takeIf { it > 0 } ?: (slot + 1)
    }

    private suspend fun openSettingsPage(context: Context, action: String, okText: String): TaskOutcome =
        withContext(Dispatchers.Main.immediate) {
            runCatching {
                context.startActivity(Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                TaskOutcome(StepStatus.SUCCESS, okText)
            }.getOrElse {
                TaskOutcome(StepStatus.FAILURE, "无法打开系统设置页")
            }
        }

    internal fun rootResult(res: ProcessResult, okText: String, failPrefix: String): TaskOutcome = when {
        res.timedOut -> TaskOutcome(StepStatus.FAILURE, "$failPrefix：命令超时")
        res.exitCode != 0 -> {
            val msg = res.combinedOutput.trim().take(200)
            TaskOutcome(StepStatus.FAILURE, if (msg.isNotEmpty()) "$failPrefix：$msg" else "$failPrefix（退出码 ${res.exitCode}）")
        }
        else -> TaskOutcome(StepStatus.SUCCESS, okText)
    }
}

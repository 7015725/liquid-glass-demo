package com.flowglass.engine

import com.flowglass.engine.trigger.NetworkType
import com.flowglass.engine.trigger.TriggerMatcher
import com.flowglass.engine.trigger.TriggerSchedule
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlin.math.abs

/** A condition result plus the reason shown in the run log when it fails. */
data class ConditionEvaluation(val passed: Boolean, val detail: String = "")

/** Snapshot of one active status-bar notification exposed by the host notification listener. */
data class ActiveNotificationInfo(
    val packageName: String,
    val title: String = "",
    val text: String = "",
)

/** One target pixel coordinate and expected RGB color (0x00RRGGBB). */
data class ColorPointSpec(
    val x: Int,
    val y: Int,
    val rgb: Int,
) {
    companion object {
        private val pointPattern = Regex("^(\\d+)\\s*,\\s*(\\d+)\\s*:\\s*#?([0-9A-Fa-f]{6})$")

        /** Parses `"x,y:#RRGGBB; x2,y2:#RRGGBB"` (also accepts newline or Chinese semicolon). */
        fun parseAll(raw: String): List<ColorPointSpec>? {
            val parts = raw.split(';', '；', '\n')
                .map { it.trim() }
                .filter { it.isNotEmpty() }
            if (parts.isEmpty() || parts.size > 16) return null
            val result = ArrayList<ColorPointSpec>(parts.size)
            for (part in parts) {
                val match = pointPattern.matchEntire(part) ?: return null
                val x = match.groupValues[1].toIntOrNull() ?: return null
                val y = match.groupValues[2].toIntOrNull() ?: return null
                val rgb = match.groupValues[3].toIntOrNull(16) ?: return null
                result += ColorPointSpec(x, y, rgb)
            }
            return result
        }

        fun colorMatches(actualRgb: Int, expectedRgb: Int, tolerance: Int): Boolean {
            val dr = abs(((actualRgb shr 16) and 0xFF) - ((expectedRgb shr 16) and 0xFF))
            val dg = abs(((actualRgb shr 8) and 0xFF) - ((expectedRgb shr 8) and 0xFF))
            val db = abs((actualRgb and 0xFF) - (expectedRgb and 0xFF))
            return dr <= tolerance && dg <= tolerance && db <= tolerance
        }
    }
}

/** Read-only host state a condition may query. Shared by trigger dispatch and task blocks. */
interface ConditionEnvironment {
    fun zoneOffsetMinutes(atEpochMs: Long): Int
    fun batteryPercent(): Int?
    fun isCharging(): Boolean
    fun isScreenOn(): Boolean
    fun isDndOn(): Boolean? = null
    fun networkType(): NetworkType = NetworkType.NONE
    /** Latest clipboard text captured by Flowglass; null when unavailable. */
    fun clipboardText(): String? = null

    /** SSID of the current Wi-Fi connection, or null when unknown/not connected. */
    fun wifiSsid(): String? = null
    fun wifiEnabled(): Boolean? = null
    fun bluetoothEnabled(): Boolean? = null
    fun mobileDataEnabled(): Boolean? = null
    /** Per-SIM-slot mobile data check; null slotId delegates to [mobileDataEnabled]. */
    fun mobileDataEnabled(slotId: Int?): Boolean? = mobileDataEnabled()
    fun locationEnabled(): Boolean? = null
    fun darkModeEnabled(): Boolean? = null
    fun powerSaveEnabled(): Boolean? = null
    fun vpnConnected(): Boolean? = null
    fun isScreenStayAwake(): Boolean? = null
    /** Whether system sensor privacy ("Sensors Off") is currently active. */
    fun isSensorsOff(layer: ExecutionLayer? = null): Boolean? = null

    /**
     * Last known process state from the LSPosed event cache. Null means unknown or stale; the
     * condition fails closed rather than assuming the process is running.
     */
    fun appProcessRunning(packageName: String, userId: Int): Boolean? = null

    /**
     * File existence for the variable condition. Hosts should use their highest available layer;
     * [layer] is the layer selected by the condition resolver, or null for trigger dispatch.
     */
    fun fileExists(path: String, layer: ExecutionLayer? = null): Boolean? = null

    // --- Phase 1: Standard Android API & Logic Conditions ---
    fun isKeyguardLocked(): Boolean? = null
    /** Screen rotation in degrees: 0, 90, 180, 270. */
    fun screenRotationDegrees(): Int? = null
    fun isPortrait(): Boolean? = null
    /** Ringer mode: "normal", "vibrate", or "silent". */
    fun ringerMode(): String? = null
    fun isAirplaneModeOn(): Boolean? = null
    /** Call state: "idle", "ringing", or "offhook". */
    fun callState(): String? = null
    /** Headset state for kind in {"any", "wired", "bluetooth"}. */
    fun isHeadsetConnected(kind: String): Boolean? = null
    /** Charging plug type: "ac", "usb", "wireless", or "unplugged". */
    fun chargePlugType(): String? = null
    fun availableMemoryMb(): Long? = null
    fun isFlashlightOn(): Boolean? = null
    /** Current Wi-Fi signal level in 0..4, or null when not connected / unavailable. */
    fun wifiSignalLevel(): Int? = null
    /** Connected Bluetooth device names; null when permission/adapter unavailable. */
    fun connectedBluetoothDevices(): Set<String>? = null
    /** Whether another rule (by name or id) is currently enabled; null if not found. */
    fun isRuleEnabled(ruleNameOrId: String): Boolean? = null
    /** Read-only JS expression evaluation returning boolean truthiness. */
    fun evaluateJsCondition(
        script: String,
        timeoutSeconds: Int,
        variables: Map<String, Any?>,
    ): ConditionEvaluation? = null
    /** Increments and returns the 1-based trigger count for a rule+condition in [periodKey]. */
    fun incrementAndReadCounter(counterKey: String, periodKey: String): Long? = null
    /** Side-effect-free counter read used during polling (e.g. `block.wait_until`). */
    fun readCounter(counterKey: String, periodKey: String): Long? = null

    // --- Phase 2: App / Notification / SystemUI / Hook Conditions ---
    /** Current foreground app `(packageName, userId)` using available execution layers. */
    fun foregroundApp(layer: ExecutionLayer? = null): Pair<String, Int>? = null
    /** Current top activity `(packageName, className)` using available execution layers. */
    fun currentActivity(layer: ExecutionLayer? = null): Pair<String, String>? = null
    /** Snapshot of active notifications; null when notification listener is not enabled. */
    fun activeNotifications(): List<ActiveNotificationInfo>? = null
    /** Current focused window `(packageName, title)`; null when accessibility is unavailable. */
    fun focusedWindow(): Pair<String, String>? = null
    /** Packages currently holding audio focus from LSPosed hook cache; null when unavailable. */
    fun audioFocusPackages(): Set<String>? = null
    fun isImeVisible(layer: ExecutionLayer? = null): Boolean? = null
    fun isNotificationPanelExpanded(): Boolean? = null
    /** QS tile state: "active", "inactive", "unavailable"; null when unknown. */
    fun qsTileState(tileSpec: String): String? = null
    /** Whether a service of [packageName] (and optional [serviceClass] substring/suffix) is running. */
    fun isServiceRunning(packageName: String, serviceClass: String = "", layer: ExecutionLayer? = null): Boolean? = null
    /** Whether [packageName] (with optional [userId]) has an entry in recent tasks. */
    fun appHasRecentTask(packageName: String, userId: Int = 0, layer: ExecutionLayer? = null): Boolean? = null
    /** Bounded Bluetooth LE scan for a nearby device matching [namePattern] and/or [address]. */
    fun isBluetoothDeviceNearby(
        namePattern: String,
        address: String,
        matchMode: String,
        timeoutSeconds: Int,
    ): Boolean? = null

    // --- Phase 3: Accessibility Screen Content, Screen-On Time & Pixel Color ---
    fun screenNodeExists(
        packageName: String,
        text: String,
        viewId: String,
        matchMode: String,
    ): Boolean? = null
    fun screenNodeTexts(viewId: String): List<String>? = null
    fun screenOnDurationMinutesToday(atEpochMs: Long): Long? = null
    /** Continuous screen-on duration in minutes since the latest screen-on/unlock session. */
    fun screenOnDurationSinceLastUnlockMinutes(atEpochMs: Long): Long? = null
    fun screenPixelsMatch(
        points: List<ColorPointSpec>,
        tolerance: Int,
        matchAll: Boolean,
        layer: ExecutionLayer? = null,
    ): Boolean? = null
    fun screenImageExists(
        templatePath: String,
        threshold: Double,
        regionRaw: String,
        layer: ExecutionLayer? = null,
    ): Boolean? = null
    fun screenRegionStable(
        intervalMs: Long,
        maxDiffPercent: Int,
        regionRaw: String,
        layer: ExecutionLayer? = null,
    ): Boolean? = null
    fun screenTextOcrExists(
        query: String,
        matchMode: String,
        regionRaw: String,
        layer: ExecutionLayer? = null,
    ): Boolean? = null
}

/** Path checks and shell quoting shared by the engine tests and the Android host. */
object ConditionPaths {
    /** Returns null when a path cannot safely be passed to a file API or a root command. */
    fun validate(raw: String): String? {
        if (raw.isEmpty()) return null
        if ('\n' in raw || '\r' in raw || '\u0000' in raw) return null
        return raw
    }

    /** Builds a read-only `test -e` command with the path passed as one quoted shell word. */
    fun rootTestCommand(path: String): String {
        require(validate(path) != null) { "文件路径不能包含换行或 NUL" }
        return "test -e " + quote(path)
    }

    private fun quote(value: String): String = "'" + value.replace("'", "'\\''") + "'"
}

/**
 * Single implementation of the condition components.
 *
 * Trigger dispatch and task blocks both call this, so a condition means exactly the same thing
 * before a run and inside one. `{名字}` is expanded with PLAIN semantics; unknown names stay
 * literal, which makes a typo visible instead of silently comparing against "".
 */
object Conditions {
    private const val MAX_REGEX_LENGTH = 512

    private data class RawEval(
        val passed: Boolean,
        val detail: String = "",
        /** False for invalid config or unavailable host data so `invert` still fails closed. */
        val invertible: Boolean = true,
    )

    fun evaluate(
        condition: RuleComponent,
        variables: Map<String, Any?> = emptyMap(),
        environment: ConditionEnvironment,
        nowEpochMs: Long,
        layer: ExecutionLayer? = null,
        ruleId: String = "",
        sideEffectFree: Boolean = false,
        previewNextCounter: Boolean = false,
    ): Boolean = evaluateDetailed(
        condition,
        variables,
        environment,
        nowEpochMs,
        layer,
        ruleId,
        sideEffectFree,
        previewNextCounter,
    ).passed

    fun evaluateDetailed(
        condition: RuleComponent,
        variables: Map<String, Any?> = emptyMap(),
        environment: ConditionEnvironment,
        nowEpochMs: Long,
        layer: ExecutionLayer? = null,
        ruleId: String = "",
        sideEffectFree: Boolean = false,
        previewNextCounter: Boolean = false,
    ): ConditionEvaluation {
        val raw = evaluateRaw(
            condition,
            variables,
            environment,
            nowEpochMs,
            layer,
            ruleId,
            sideEffectFree,
            previewNextCounter,
        )
        if (!condition.invert || !raw.invertible) {
            return ConditionEvaluation(raw.passed, raw.detail)
        }
        val invertedPassed = !raw.passed
        val detail = if (!invertedPassed) {
            if (raw.detail.isBlank()) "条件成立（已取反）" else "${raw.detail}（已取反）"
        } else ""
        return ConditionEvaluation(invertedPassed, detail)
    }

    private fun evaluateRaw(
        condition: RuleComponent,
        variables: Map<String, Any?>,
        environment: ConditionEnvironment,
        nowEpochMs: Long,
        layer: ExecutionLayer?,
        ruleId: String,
        sideEffectFree: Boolean = false,
        previewNextCounter: Boolean = false,
    ): RawEval = when (condition.type) {
        "condition.time_range" -> {
            val range = condition.params["range"] as? JsonObject ?: return errorResult("时间范围无效")
            val from = range["from"]?.jsonPrimitive?.content ?: return errorResult("时间范围缺少开始")
            val to = range["to"]?.jsonPrimitive?.content ?: return errorResult("时间范围缺少结束")
            val now = TriggerSchedule.localTime(nowEpochMs, environment.zoneOffsetMinutes(nowEpochMs))
            RawEval(if (from <= to) now >= from && now < to else now >= from || now < to)
        }
        "condition.weekday" -> {
            val rawDays = condition.params["days"]?.stringValue() ?: return errorResult("星期未设置")
            val weekday = TriggerMatcher.isoWeekday(nowEpochMs, environment.zoneOffsetMinutes(nowEpochMs))
            val matched = when (rawDays.lowercase()) {
                "everyday", "all", "每天" -> true
                "workday", "weekdays", "工作日" -> weekday in 1..5
                "weekend", "周末" -> weekday in 6..7
                else -> {
                    val days = rawDays.split(',').mapNotNull { it.trim().toIntOrNull() }.filter { it in 1..7 }
                    if (days.isEmpty()) return errorResult("星期设置无效")
                    weekday in days
                }
            }
            RawEval(matched)
        }
        "condition.battery_range" -> {
            val range = condition.params["range"] as? JsonObject ?: return errorResult("电量范围无效")
            val min = range["min"]?.jsonPrimitive?.intOrNull ?: return errorResult("电量范围缺少下限")
            val max = range["max"]?.jsonPrimitive?.intOrNull ?: return errorResult("电量范围缺少上限")
            val level = environment.batteryPercent() ?: return errorResult("无法读取电量")
            RawEval(level in min..max)
        }
        "condition.charging" -> RawEval(when (condition.params["state"]?.stringValue()) {
            "charging" -> environment.isCharging()
            "not_charging" -> !environment.isCharging()
            else -> return errorResult("充电状态参数无效")
        })
        "condition.dnd_state" -> {
            val dnd = environment.isDndOn() ?: return errorResult("无法读取勿扰状态")
            RawEval(when (condition.params["state"]?.stringValue()) {
                "on" -> dnd
                "off" -> !dnd
                else -> return errorResult("勿扰状态参数无效")
            })
        }
        "condition.network_type" -> RawEval(when (condition.params["network"]?.stringValue()) {
            "wifi" -> environment.networkType() == NetworkType.WIFI
            "mobile" -> environment.networkType() == NetworkType.MOBILE
            "none" -> environment.networkType() == NetworkType.NONE
            else -> return errorResult("网络类型参数无效")
        })
        "condition.screen_state" -> RawEval(when (condition.params["state"]?.stringValue()) {
            "on" -> environment.isScreenOn()
            "off" -> !environment.isScreenOn()
            else -> return errorResult("屏幕状态参数无效")
        })
        "condition.app_process_state" -> {
            val targets = parseAppTargets(condition.params["package"]?.stringValue(), variables)
                ?: return errorResult("应用标识无效")
            val states = targets.map { environment.appProcessRunning(it.first, it.second) }
            if (states.any { it == null }) return errorResult("进程状态未知")
            val anyRunning = states.any { it == true }
            RawEval(when (condition.params["state"]?.stringValue()) {
                "running" -> anyRunning
                "not_running" -> !anyRunning
                else -> return errorResult("进程状态参数无效")
            })
        }
        "condition.variable" -> variable(condition, variables, environment, layer)

        // --- Phase 1: Device & Hardware ---
        "condition.keyguard_locked" -> {
            val locked = environment.isKeyguardLocked() ?: return errorResult("无法读取锁屏状态")
            RawEval(when (condition.params["state"]?.stringValue()) {
                "locked" -> locked
                "unlocked" -> !locked
                else -> return errorResult("锁屏状态参数无效")
            })
        }
        "condition.screen_orientation" -> {
            val expected = condition.params["orientation"]?.stringValue()
                ?: return errorResult("屏幕方向未设置")
            when (expected) {
                "portrait", "landscape" -> {
                    val portrait = environment.isPortrait()
                        ?: environment.screenRotationDegrees()?.let { it == 0 || it == 180 }
                        ?: return errorResult("无法读取屏幕方向")
                    RawEval(if (expected == "portrait") portrait else !portrait)
                }
                "rot_zero", "rot_ninety", "rot_one_eighty", "rot_two_seventy",
                "rot_0", "rot_90", "rot_180", "rot_270" -> {
                    val deg = environment.screenRotationDegrees()
                        ?: return errorResult("无法读取屏幕旋转角度")
                    val want = when (expected) {
                        "rot_zero", "rot_0" -> 0
                        "rot_ninety", "rot_90" -> 90
                        "rot_one_eighty", "rot_180" -> 180
                        else -> 270
                    }
                    RawEval(deg == want)
                }
                else -> errorResult("屏幕方向参数无效")
            }
        }
        "condition.ringer_mode" -> {
            val actual = environment.ringerMode() ?: return errorResult("无法读取铃音模式")
            val expected = condition.params["mode"]?.stringValue()
                ?: return errorResult("铃音模式未设置")
            if (expected !in setOf("normal", "vibrate", "silent")) return errorResult("铃音模式参数无效")
            RawEval(actual == expected)
        }
        "condition.airplane_mode" -> {
            val on = environment.isAirplaneModeOn() ?: return errorResult("无法读取飞行模式状态")
            RawEval(when (condition.params["state"]?.stringValue()) {
                "on" -> on
                "off" -> !on
                else -> return errorResult("飞行模式参数无效")
            })
        }
        "condition.call_state" -> {
            val actual = environment.callState() ?: return errorResult("无法读取通话状态")
            RawEval(when (condition.params["state"]?.stringValue()) {
                "idle" -> actual == "idle"
                "ringing" -> actual == "ringing"
                "offhook" -> actual == "offhook"
                "in_call" -> actual == "ringing" || actual == "offhook"
                else -> return errorResult("通话状态参数无效")
            })
        }
        "condition.headset_connected" -> {
            val kind = condition.params["kind"]?.stringValue() ?: "any"
            if (kind !in setOf("any", "wired", "bluetooth")) return errorResult("耳机类型无效")
            val connected = environment.isHeadsetConnected(kind) ?: return errorResult("无法读取耳机连接状态")
            RawEval(when (condition.params["state"]?.stringValue()) {
                "connected" -> connected
                "disconnected" -> !connected
                else -> return errorResult("耳机状态参数无效")
            })
        }
        "condition.charge_type" -> {
            val actual = environment.chargePlugType() ?: return errorResult("无法读取充电方式")
            val expected = condition.params["plug"]?.stringValue() ?: return errorResult("充电方式未设置")
            if (expected !in setOf("ac", "usb", "wireless", "unplugged")) return errorResult("充电方式参数无效")
            RawEval(actual == expected)
        }
        "condition.available_memory" -> {
            val op = condition.params["op"]?.stringValue() ?: "lt"
            val threshold = condition.params["thresholdMb"]?.longValue()
                ?: return errorResult("内存阈值无效")
            val actual = environment.availableMemoryMb() ?: return errorResult("无法读取可用内存")
            RawEval(compareLong(actual, op, threshold) ?: return errorResult("比较方式无效"))
        }
        "condition.flashlight_state" -> {
            val on = environment.isFlashlightOn() ?: return errorResult("手电筒状态暂不可用")
            RawEval(when (condition.params["state"]?.stringValue()) {
                "on" -> on
                "off" -> !on
                else -> return errorResult("手电筒状态参数无效")
            })
        }

        // --- Phase 1: Network & Connectivity ---
        "condition.wifi_connected" -> {
            val wantState = condition.params["state"]?.stringValue() ?: "connected"
            val rawSsid = ParamTemplate.expand(condition.params["ssid"]?.stringValue().orEmpty(), variables).trim()
            val matchMode = condition.params["matchMode"]?.stringValue() ?: "exact"
            val connected = environment.networkType() == NetworkType.WIFI
            if (rawSsid.isEmpty()) {
                RawEval(when (wantState) {
                    "connected" -> connected
                    "disconnected" -> !connected
                    else -> return errorResult("WiFi 状态参数无效")
                })
            } else {
                val actualSsid = environment.wifiSsid()
                val matchedSsid = connected && actualSsid != null &&
                    (matchText(rawSsid, actualSsid, matchMode) ?: return errorResult("WiFi 名称正则无效"))
                RawEval(when (wantState) {
                    "connected" -> matchedSsid
                    "disconnected" -> !matchedSsid
                    else -> return errorResult("WiFi 状态参数无效")
                })
            }
        }
        "condition.wifi_signal" -> {
            val op = condition.params["op"]?.stringValue() ?: "ge"
            val target = condition.params["level"]?.longValue() ?: return errorResult("信号等级无效")
            val level = environment.wifiSignalLevel() ?: return errorResult("未连接 WiFi 或无法读取信号")
            RawEval(compareLong(level.toLong(), op, target) ?: return errorResult("比较方式无效"))
        }
        "condition.bluetooth_connected" -> {
            val wantState = condition.params["state"]?.stringValue() ?: "connected"
            val rawDevice = ParamTemplate.expand(condition.params["device"]?.stringValue().orEmpty(), variables).trim()
            val matchMode = condition.params["matchMode"]?.stringValue() ?: "contains"
            val devices = environment.connectedBluetoothDevices()
                ?: return errorResult("无法读取已连接蓝牙设备（请检查蓝牙权限）")
            val matched = if (rawDevice.isEmpty()) {
                devices.isNotEmpty()
            } else {
                var hit = false
                for (name in devices) {
                    val m = matchText(rawDevice, name, matchMode) ?: return errorResult("蓝牙设备名称正则无效")
                    if (m) { hit = true; break }
                }
                hit
            }
            RawEval(when (wantState) {
                "connected" -> matched
                "disconnected" -> !matched
                else -> return errorResult("蓝牙状态参数无效")
            })
        }
        "condition.mobile_data" -> {
            val slot = when (condition.params["slot"]?.stringValue()?.trim().orEmpty()) {
                "", "default" -> null
                "sim_one", "0" -> 0
                "sim_two", "1" -> 1
                else -> return errorResult("SIM 卡槽参数无效")
            }
            val enabled = environment.mobileDataEnabled(slot) ?: return errorResult("无法读取移动数据状态")
            RawEval(when (condition.params["state"]?.stringValue()) {
                "on" -> enabled
                "off" -> !enabled
                else -> return errorResult("移动数据参数无效")
            })
        }
        "condition.vpn_connected" -> {
            val connected = environment.vpnConnected() ?: return errorResult("无法读取 VPN 状态")
            RawEval(when (condition.params["state"]?.stringValue()) {
                "connected" -> connected
                "disconnected" -> !connected
                else -> return errorResult("VPN 状态参数无效")
            })
        }

        // --- Phase 1: Rule / Script / Counter ---
        "condition.rule_enabled" -> {
            val ruleName = ParamTemplate.expand(condition.params["rule"]?.stringValue().orEmpty(), variables).trim()
            if (ruleName.isEmpty()) return errorResult("请选择目标指令")
            val enabled = environment.isRuleEnabled(ruleName)
                ?: return errorResult("找不到指令：$ruleName")
            RawEval(when (condition.params["state"]?.stringValue()) {
                "enabled" -> enabled
                "disabled" -> !enabled
                else -> return errorResult("指令开关参数无效")
            })
        }
        "condition.js_expression" -> {
            val script = condition.params["script"]?.stringValue().orEmpty().trim()
            if (script.isEmpty()) return errorResult("脚本表达式不能为空")
            val timeout = (condition.params["timeout"]?.longValue() ?: 3L).coerceIn(1L, 10L).toInt()
            val result = environment.evaluateJsCondition(script, timeout, variables)
                ?: return errorResult("当前环境不支持脚本条件")
            if (!result.passed && result.detail.isNotBlank() && result.detail.startsWith("脚本")) {
                return errorResult(result.detail)
            }
            RawEval(result.passed, result.detail)
        }
        "condition.trigger_count" -> {
            val period = condition.params["period"]?.stringValue() ?: "day"
            val op = condition.params["op"]?.stringValue() ?: "le"
            val target = condition.params["count"]?.longValue() ?: return errorResult("次数阈值无效")
            if (target < 1L) return errorResult("次数阈值必须大于 0")
            val periodKey = counterPeriodKey(period, nowEpochMs, environment.zoneOffsetMinutes(nowEpochMs))
                ?: return errorResult("统计周期无效")
            val counterKey = "${ruleId.ifBlank { "rule" }}:${condition.id ?: condition.hashCode()}:$period"
            val current = (if (sideEffectFree) {
                val read = environment.readCounter(counterKey, periodKey)
                if (previewNextCounter) read?.plus(1L) else read
            } else {
                environment.incrementAndReadCounter(counterKey, periodKey)
            }) ?: return errorResult("计数存储不可用")
            val passed = when (op) {
                "eq" -> current == target
                "le" -> current <= target
                "ge" -> current >= target
                "mod" -> current % target == 0L
                else -> return errorResult("次数比较方式无效")
            }
            RawEval(passed, if (passed) "" else "当前第 $current 次")
        }

        // --- Phase 2: App / Notification / SystemUI / Hook ---
        "condition.foreground_app" -> {
            val targets = parseAppTargets(condition.params["package"]?.stringValue(), variables)
                ?: return errorResult("请选择应用")
            val current = environment.foregroundApp(layer)
                ?: return errorResult("无法获取当前前台应用")
            val isFront = targets.any { target ->
                current.first == target.first && (target.second == 0 || current.second == target.second)
            }
            RawEval(when (condition.params["state"]?.stringValue()) {
                "in_foreground" -> isFront
                "not_in_foreground" -> !isFront
                else -> return errorResult("前台状态参数无效")
            })
        }
        "condition.current_activity" -> {
            val rawPkg = condition.params["package"]?.stringValue()
            val targetPkgs = if (rawPkg.isNullOrBlank()) emptyList() else {
                parseAppTargets(rawPkg, variables)?.map { it.first }
                    ?: return errorResult("应用标识无效")
            }
            val pattern = ParamTemplate.expand(condition.params["activity"]?.stringValue().orEmpty(), variables).trim()
            val matchMode = condition.params["matchMode"]?.stringValue() ?: "contains"
            if (targetPkgs.isEmpty() && pattern.isEmpty()) return errorResult("请填写包名或页面名称")
            val current = environment.currentActivity(layer)
                ?: return errorResult("无法获取当前页面信息")
            val pkgOk = targetPkgs.isEmpty() || current.first in targetPkgs
            val actOk = if (pattern.isEmpty()) true else {
                matchText(pattern, current.second, matchMode) ?: return errorResult("页面名称正则无效")
            }
            RawEval(pkgOk && actOk)
        }
        "condition.app_has_notification" -> {
            val rawPkg = condition.params["package"]?.stringValue()
            val targetPkgs = if (rawPkg.isNullOrBlank()) emptyList() else {
                parseAppTargets(rawPkg, variables)?.map { it.first }
                    ?: return errorResult("应用标识无效")
            }
            val titlePattern = ParamTemplate.expand(condition.params["title"]?.stringValue().orEmpty(), variables).trim()
            val textPattern = ParamTemplate.expand(condition.params["text"]?.stringValue().orEmpty(), variables).trim()
            val matchMode = condition.params["matchMode"]?.stringValue() ?: "contains"
            val list = environment.activeNotifications()
                ?: return errorResult("通知监听服务未开启")
            var hit = false
            for (item in list) {
                if (targetPkgs.isNotEmpty() && item.packageName !in targetPkgs) continue
                if (titlePattern.isNotEmpty()) {
                    val m = matchText(titlePattern, item.title, matchMode) ?: return errorResult("标题正则无效")
                    if (!m) continue
                }
                if (textPattern.isNotEmpty()) {
                    val m = matchText(textPattern, item.text, matchMode) ?: return errorResult("正文正则无效")
                    if (!m) continue
                }
                hit = true
                break
            }
            RawEval(hit)
        }
        "condition.app_window_focus" -> {
            val targetPkgs = parseAppTargets(condition.params["package"]?.stringValue(), variables)?.map { it.first }
                ?: return errorResult("请选择应用")
            val titlePattern = ParamTemplate.expand(condition.params["title"]?.stringValue().orEmpty(), variables).trim()
            val focus = environment.focusedWindow()
                ?: return errorResult("无障碍服务未开启或暂无窗口焦点信息")
            val pkgOk = focus.first in targetPkgs
            val titleOk = titlePattern.isEmpty() || focus.second.contains(titlePattern, ignoreCase = true)
            RawEval(pkgOk && titleOk)
        }
        "condition.app_audio_focus" -> {
            val targetPkgs = parseAppTargets(condition.params["package"]?.stringValue(), variables)?.map { it.first }
                ?: return errorResult("请选择应用")
            val active = environment.audioFocusPackages()
                ?: return errorResult("音频焦点缓存不可用（需要 LSPosed 钩子）")
            val playing = targetPkgs.any { it in active }
            RawEval(when (condition.params["state"]?.stringValue()) {
                "playing" -> playing
                "not_playing" -> !playing
                else -> return errorResult("音频焦点参数无效")
            })
        }
        "condition.ime_visible" -> {
            val visible = environment.isImeVisible(layer)
                ?: return errorResult("无法读取输入法可见状态")
            RawEval(when (condition.params["state"]?.stringValue()) {
                "visible" -> visible
                "hidden" -> !visible
                else -> return errorResult("输入法状态参数无效")
            })
        }
        "condition.notification_panel" -> {
            val expanded = environment.isNotificationPanelExpanded()
                ?: return errorResult("通知栏状态不可用（需要 SystemUI 钩子）")
            RawEval(when (condition.params["state"]?.stringValue()) {
                "expanded" -> expanded
                "collapsed" -> !expanded
                else -> return errorResult("通知栏状态参数无效")
            })
        }
        "condition.qs_tile_state" -> {
            val tile = ParamTemplate.expand(condition.params["tile"]?.stringValue().orEmpty(), variables).trim()
            if (tile.isEmpty()) return errorResult("请填写快捷磁贴标识")
            val expected = condition.params["state"]?.stringValue() ?: "active"
            if (expected !in setOf("active", "inactive", "unavailable")) return errorResult("磁贴状态参数无效")
            val actual = environment.qsTileState(tile)
                ?: return errorResult("快捷磁贴状态不可用（需要 SystemUI 钩子）")
            RawEval(actual == expected)
        }
        "condition.service_running" -> {
            val targets = parseAppTargets(condition.params["package"]?.stringValue(), variables)
                ?: return errorResult("请选择应用")
            val serviceClass = ParamTemplate.expand(condition.params["service"]?.stringValue().orEmpty(), variables).trim()
            val states = targets.map { environment.isServiceRunning(it.first, serviceClass, layer) }
            if (states.any { it == null }) return errorResult("无法读取服务运行状态（需要 Root 或本应用可见）")
            val running = states.any { it == true }
            RawEval(when (condition.params["state"]?.stringValue()) {
                "running" -> running
                "not_running" -> !running
                else -> return errorResult("服务状态参数无效")
            })
        }
        "condition.app_has_task" -> {
            val targets = parseAppTargets(condition.params["package"]?.stringValue(), variables)
                ?: return errorResult("请选择应用")
            val states = targets.map { environment.appHasRecentTask(it.first, it.second, layer) }
            if (states.any { it == null }) return errorResult("无法读取最近任务列表（需要 Root）")
            val present = states.any { it == true }
            RawEval(when (condition.params["state"]?.stringValue()) {
                "present" -> present
                "absent" -> !present
                else -> return errorResult("最近任务状态参数无效")
            })
        }
        "condition.bluetooth_nearby" -> {
            val namePattern = ParamTemplate.expand(condition.params["device"]?.stringValue().orEmpty(), variables).trim()
            val address = ParamTemplate.expand(condition.params["address"]?.stringValue().orEmpty(), variables).trim()
            if (namePattern.isEmpty() && address.isEmpty()) return errorResult("请填写设备名称或蓝牙地址")
            val matchMode = condition.params["matchMode"]?.stringValue() ?: "contains"
            if (matchMode == "regex" && namePattern.isNotEmpty() && !isValidRegex(namePattern)) {
                return errorResult("蓝牙设备名称正则无效")
            }
            val timeout = (condition.params["timeout"]?.longValue() ?: 5L).coerceIn(2L, 15L).toInt()
            val found = environment.isBluetoothDeviceNearby(namePattern, address, matchMode, timeout)
                ?: return errorResult("无法扫描附近蓝牙设备（请检查蓝牙开关与扫描权限）")
            RawEval(found)
        }

        // --- Phase 3: Accessibility Screen Content, Screen-On Time & Color Match ---
        "condition.screen_node_exists" -> {
            val rawPkg = condition.params["package"]?.stringValue()
            val targetPkgs = if (rawPkg.isNullOrBlank()) emptyList() else {
                parseAppTargets(rawPkg, variables)?.map { it.first }
                    ?: return errorResult("应用标识无效")
            }
            val text = ParamTemplate.expand(condition.params["text"]?.stringValue().orEmpty(), variables).trim()
            val viewId = ParamTemplate.expand(condition.params["viewId"]?.stringValue().orEmpty(), variables).trim()
            val matchMode = condition.params["matchMode"]?.stringValue() ?: "contains"
            if (text.isEmpty() && viewId.isEmpty()) return errorResult("请填写节点文本或视图 ID")
            if (matchMode == "regex") {
                if (text.isNotEmpty() && !isValidRegex(text)) return errorResult("节点文本正则无效")
                if (viewId.isNotEmpty() && !isValidRegex(viewId)) return errorResult("视图 ID 正则无效")
            }
            val found = if (targetPkgs.isEmpty()) {
                environment.screenNodeExists("", text, viewId, matchMode)
                    ?: return errorResult("无障碍服务未开启或无法读取屏幕节点")
            } else {
                var matched = false
                for (pkg in targetPkgs) {
                    val res = environment.screenNodeExists(pkg, text, viewId, matchMode)
                        ?: return errorResult("无障碍服务未开启或无法读取屏幕节点")
                    if (res) {
                        matched = true
                        break
                    }
                }
                matched
            }
            RawEval(found)
        }
        "condition.screen_node_text" -> {
            val viewId = ParamTemplate.expand(condition.params["viewId"]?.stringValue().orEmpty(), variables).trim()
            if (viewId.isEmpty()) return errorResult("请填写视图 ID")
            val op = condition.params["op"]?.stringValue() ?: "contains"
            val value = ParamTemplate.expand(condition.params["value"]?.stringValue().orEmpty(), variables)
            val texts = environment.screenNodeTexts(viewId)
                ?: return errorResult("无障碍服务未开启或无法读取屏幕节点")
            val passed = when (op) {
                "not_empty" -> texts.any { it.isNotEmpty() }
                "empty" -> texts.isEmpty() || texts.all { it.isEmpty() }
                "exact" -> texts.any { it == value }
                "contains" -> texts.any { it.contains(value) }
                "regex" -> {
                    val regex = compileRegex(value) ?: return errorResult("正则表达式无效")
                    texts.any { regex.containsMatchIn(it) }
                }
                else -> return errorResult("节点文本判断方式无效")
            }
            RawEval(passed)
        }
        "condition.screen_on_duration" -> {
            val op = condition.params["op"]?.stringValue() ?: "ge"
            val minutes = condition.params["minutes"]?.longValue() ?: return errorResult("亮屏时长阈值无效")
            val since = condition.params["since"]?.stringValue()?.trim().orEmpty().ifEmpty { "today" }
            val actual = when (since) {
                "today" -> environment.screenOnDurationMinutesToday(nowEpochMs)
                "session" -> environment.screenOnDurationSinceLastUnlockMinutes(nowEpochMs)
                else -> return errorResult("亮屏时长统计口径无效")
            } ?: return errorResult("亮屏时长统计暂不可用")
            RawEval(compareLong(actual, op, minutes) ?: return errorResult("比较方式无效"))
        }
        "condition.always_true" -> RawEval(true)
        "condition.screen_stay_awake" -> {
            val awake = environment.isScreenStayAwake() ?: return errorResult("无法读取屏幕常亮状态")
            RawEval(when (condition.params["state"]?.stringValue()) {
                "on" -> awake
                "off" -> !awake
                else -> return errorResult("屏幕常亮参数无效")
            })
        }
        "condition.sensors_off" -> {
            val sensorsOff = environment.isSensorsOff(layer) ?: return errorResult("无法读取传感器隐私状态")
            RawEval(when (condition.params["state"]?.stringValue()) {
                "off" -> sensorsOff
                "on" -> !sensorsOff
                else -> return errorResult("传感器隐私参数无效")
            })
        }
        "condition.calendar_day_type" -> {
            val dayType = condition.params["dayType"]?.stringValue() ?: return errorResult("日期类型未设置")
            val offset = environment.zoneOffsetMinutes(nowEpochMs)
            val localEpochDays = Math.floorDiv(nowEpochMs + offset * 60_000L, 86_400_000L)
            val (year, month, day) = civilFromDays(localEpochDays)
            val weekday = TriggerMatcher.isoWeekday(nowEpochMs, offset)
            val daysInMonth = daysInMonth(year, month)
            val matched = when (dayType) {
                "workday" -> weekday in 1..5
                "weekend" -> weekday in 6..7
                "month_start" -> day == 1
                "month_end" -> day == daysInMonth
                "odd_day" -> day % 2 == 1
                "even_day" -> day % 2 == 0
                else -> return errorResult("日期类型参数无效")
            }
            RawEval(matched)
        }
        "condition.screen_color_match" -> {
            val rawPoints = ParamTemplate.expand(condition.params["points"]?.stringValue().orEmpty(), variables).trim()
            val points = ColorPointSpec.parseAll(rawPoints)
                ?: return errorResult("取色点格式无效，请使用 x,y:#RRGGBB（多点用 ; 分隔）")
            val tolerance = (condition.params["tolerance"]?.longValue() ?: 16L).coerceIn(0L, 255L).toInt()
            val matchAll = (condition.params["matchMode"]?.stringValue() ?: "all") != "any"
            val matched = environment.screenPixelsMatch(points, tolerance, matchAll, layer)
                ?: return errorResult("屏幕取色不可用（需要 Root 或 Android 11+ 无障碍服务）")
            RawEval(matched)
        }
        "condition.screen_image_exists" -> {
            val path = ParamTemplate.expand(condition.params["templatePath"]?.stringValue().orEmpty(), variables).trim()
            if (path.isEmpty()) return errorResult("模板图片路径不能为空")
            val thresholdPct = (condition.params["threshold"]?.longValue() ?: 85L).coerceIn(30L, 100L)
            val region = ParamTemplate.expand(condition.params["region"]?.stringValue().orEmpty(), variables).trim()
            val matched = environment.screenImageExists(path, thresholdPct / 100.0, region, layer)
                ?: return errorResult("屏幕找图不可用（需要 Root 或 Android 11+ 无障碍服务）")
            RawEval(matched)
        }
        "condition.screen_region_stable" -> {
            val intervalMs = (condition.params["intervalMs"]?.longValue() ?: 400L).coerceIn(100L, 5000L)
            val maxDiff = (condition.params["maxDiffPercent"]?.longValue() ?: 2L).coerceIn(0L, 100L).toInt()
            val region = ParamTemplate.expand(condition.params["region"]?.stringValue().orEmpty(), variables).trim()
            val stable = environment.screenRegionStable(intervalMs, maxDiff, region, layer)
                ?: return errorResult("屏幕静止检测不可用（需要 Root 或 Android 11+ 无障碍服务）")
            RawEval(stable)
        }
        "condition.screen_text_ocr" -> {
            val query = ParamTemplate.expand(condition.params["query"]?.stringValue().orEmpty(), variables).trim()
            if (query.isEmpty()) return errorResult("目标文字不能为空")
            val matchMode = condition.params["matchMode"]?.stringValue() ?: "contains"
            val region = ParamTemplate.expand(condition.params["region"]?.stringValue().orEmpty(), variables).trim()
            val matched = environment.screenTextOcrExists(query, matchMode, region, layer)
                ?: return errorResult("离线 OCR 不可用（请安装离线 OCR 扩展包并授予截屏能力）")
            RawEval(matched)
        }
        else -> errorResult("未知条件：${condition.type}")
    }

    private fun variable(
        condition: RuleComponent,
        variables: Map<String, Any?>,
        environment: ConditionEnvironment,
        layer: ExecutionLayer?,
    ): RawEval {
        val rawLeft = condition.params["left"]?.stringValue().orEmpty()
        val op = condition.params["op"]?.stringValue() ?: "eq"
        val rawRight = condition.params["right"]?.stringValue().orEmpty()
        val left = ParamTemplate.expand(rawLeft, variables)
        val right = ParamTemplate.expand(rawRight, variables)

        if (op in setOf("unset", "set", "empty", "not_empty")) {
            val name = referencedName(rawLeft) ?: return errorResult("请选择变量")
            val exists = variables.containsKey(name) && variables[name] != null
            val content = VariableValues.text(variables[name])
            val passed = when (op) {
                "unset" -> !exists
                "set" -> exists
                "empty" -> exists && content.isEmpty()
                else -> exists && content.isNotEmpty()
            }
            return RawEval(passed)
        }

        if (op == "file_exists" || op == "file_not_exists") {
            if (left.isEmpty()) return errorResult("请选择变量或填写路径")
            val path = ConditionPaths.validate(left)
                ?: return errorResult("文件路径不能包含换行或 NUL")
            val exists = environment.fileExists(path, layer)
                ?: return errorResult("文件判断不可用")
            return RawEval(if (op == "file_exists") exists else !exists)
        }

        if (op in setOf("gt", "ge", "lt", "le")) {
            val l = left.trim().toDoubleOrNull()?.takeIf { it.isFinite() }
                ?: return errorResult("『$left』不是数字")
            val r = right.trim().toDoubleOrNull()?.takeIf { it.isFinite() }
                ?: return errorResult("『$right』不是数字")
            val passed = when (op) {
                "gt" -> l > r
                "ge" -> l >= r
                "lt" -> l < r
                else -> l <= r
            }
            return RawEval(passed)
        }

        if (op == "contains" || op == "not_contains") {
            val contains = left.contains(right)
            return RawEval(if (op == "contains") contains else !contains)
        }

        if (op == "starts_with") return RawEval(left.startsWith(right))
        if (op == "ends_with") return RawEval(left.endsWith(right))

        if (op == "regex" || op == "not_regex") {
            val regex = compileRegex(right) ?: return errorResult("正则表达式无效")
            val matched = regex.containsMatchIn(left)
            return RawEval(if (op == "regex") matched else !matched)
        }

        if (op == "eq" || op == "ne") {
            val equal = equalsByType(left, right)
            return RawEval(if (op == "eq") equal else !equal)
        }

        return errorResult("未知判断方式：$op")
    }

    private fun equalsByType(left: String, right: String): Boolean {
        val lb = runCatching { VariableValues.parseBoolean(left) }.getOrNull()
        val rb = runCatching { VariableValues.parseBoolean(right) }.getOrNull()
        if (lb != null && rb != null) return lb == rb
        val li = left.trim().toLongOrNull()
        val ri = right.trim().toLongOrNull()
        if (li != null && ri != null) return li == ri
        val ld = left.trim().toDoubleOrNull()?.takeIf { it.isFinite() }
        val rd = right.trim().toDoubleOrNull()?.takeIf { it.isFinite() }
        if (ld != null && rd != null) return ld == rd
        return left == right
    }

    private fun compareLong(actual: Long, op: String, target: Long): Boolean? = when (op) {
        "gt" -> actual > target
        "ge" -> actual >= target
        "lt" -> actual < target
        "le" -> actual <= target
        "eq" -> actual == target
        else -> null
    }

    private fun matchText(pattern: String, value: String, mode: String): Boolean? = when (mode) {
        "exact" -> value.equals(pattern, ignoreCase = true)
        "regex" -> compileRegex(pattern, ignoreCase = true)?.containsMatchIn(value)
        else -> value.contains(pattern, ignoreCase = true)
    }

    private fun isValidRegex(pattern: String): Boolean = compileRegex(pattern) != null

    private fun compileRegex(pattern: String, ignoreCase: Boolean = false): Regex? {
        if (pattern.length > MAX_REGEX_LENGTH) return null
        return runCatching {
            if (ignoreCase) Regex(pattern, RegexOption.IGNORE_CASE) else Regex(pattern)
        }.getOrNull()
    }

    private fun counterPeriodKey(period: String, nowEpochMs: Long, zoneOffsetMinutes: Int): String? {
        if (period == "total") return "total"
        val localEpochDays = Math.floorDiv(nowEpochMs + zoneOffsetMinutes * 60_000L, 86_400_000L)
        val (year, month, day) = civilFromDays(localEpochDays)
        return when (period) {
            "day" -> "$year-${month.toString().padStart(2, '0')}-${day.toString().padStart(2, '0')}"
            "month" -> "$year-${month.toString().padStart(2, '0')}"
            "week" -> {
                // ISO week Monday epoch day (1970-01-01 was Thursday = 4).
                val weekday = TriggerMatcher.isoWeekday(nowEpochMs, zoneOffsetMinutes)
                val mondayEpochDay = localEpochDays - (weekday - 1)
                "w$mondayEpochDay"
            }
            else -> null
        }
    }

    /** Howard Hinnant's civil-from-days conversion (pure commonMain, zero java.time needed). */
    private fun civilFromDays(daysSinceEpoch: Long): Triple<Int, Int, Int> {
        val z = daysSinceEpoch + 719468
        val era = (if (z >= 0) z else z - 146096) / 146097
        val doe = (z - era * 146097).toInt()
        val yoe = (doe - doe / 1460 + doe / 36524 - doe / 146096) / 365
        val y = yoe + era.toInt() * 400
        val doy = doe - (365 * yoe + yoe / 4 - yoe / 100)
        val mp = (5 * doy + 2) / 153
        val d = doy - (153 * mp + 2) / 5 + 1
        val m = mp + (if (mp < 10) 3 else -9)
        return Triple(y + if (m <= 2) 1 else 0, m, d)
    }

    private fun referencedName(raw: String): String? {
        val text = raw.trim()
        if (!text.startsWith("{") || !text.endsWith("}")) return null
        val name = text.substring(1, text.length - 1)
        if (name.isEmpty() || '{' in name || '}' in name) return null
        return name
    }

    private fun errorResult(detail: String): RawEval = RawEval(false, detail, invertible = false)

    private fun parseAppTargets(raw: String?, variables: Map<String, Any?>): List<Pair<String, Int>>? {
        val expanded = ParamTemplate.expand(raw.orEmpty(), variables).trim()
        if (expanded.isEmpty() || expanded == "应用包名") return null
        val parts = expanded.split(Regex("[,，;；\r\n]+"))
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        if (parts.isEmpty()) return null
        val result = ArrayList<Pair<String, Int>>(parts.size)
        for (part in parts) {
            result += parseAppTarget(part) ?: return null
        }
        return result
    }

    private fun daysInMonth(year: Int, month: Int): Int = when (month) {
        1, 3, 5, 7, 8, 10, 12 -> 31
        4, 6, 9, 11 -> 30
        2 -> if ((year % 4 == 0 && year % 100 != 0) || year % 400 == 0) 29 else 28
        else -> 31
    }

    private fun parseAppTarget(raw: String?): Pair<String, Int>? {
        val value = raw?.trim().orEmpty()
        if (value.isEmpty() || value == "应用包名") return null
        val at = value.lastIndexOf('@')
        val packageName = if (at < 0) value else value.substring(0, at)
        val userId = if (at < 0) 0 else value.substring(at + 1).toIntOrNull() ?: return null
        if (!PACKAGE_PATTERN.matches(packageName)) return null
        if (userId !in 0..999_999) return null
        return packageName to userId
    }
}

private fun kotlinx.serialization.json.JsonElement.stringValue(): String? = when (this) {
    is JsonObject, is kotlinx.serialization.json.JsonArray -> null
    else -> jsonPrimitive.content
}

private fun kotlinx.serialization.json.JsonElement.longValue(): Long? = when (this) {
    is JsonObject, is kotlinx.serialization.json.JsonArray -> null
    else -> jsonPrimitive.longOrNull ?: jsonPrimitive.content.trim().toLongOrNull()
}

private val PACKAGE_PATTERN = Regex("[A-Za-z][A-Za-z0-9_]*(?:\\.[A-Za-z0-9_]+)*")

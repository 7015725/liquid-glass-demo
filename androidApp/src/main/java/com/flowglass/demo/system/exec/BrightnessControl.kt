package com.flowglass.demo.system.exec

import android.content.Context
import android.content.res.Resources
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.util.Locale
import kotlin.math.roundToInt

internal data class BrightnessRange(
    val min: Int,
    val max: Int,
)

/**
 * Resolves the device's real screen brightness range (e.g. 1..255 on AOSP, 1..4095 / 1..8191 on
 * high-bit-depth OEM panels) and applies both integer and Android 11+ float / DisplayManager
 * brightness values so manual brightness works consistently across OEM ROMs.
 */
internal object BrightnessControl {
    private val HARDWARE_MAX_TIERS = intArrayOf(255, 1023, 2047, 4095, 8191, 16383, 32767, 65535)

    fun parsePercent(raw: String): Double {
        val trimmed = raw.trim()
        if (trimmed.startsWith("{")) {
            val fromJson = runCatching {
                val obj = Json.parseToJsonElement(trimmed) as? JsonObject
                obj?.get("value")?.jsonPrimitive?.content?.trim()
            }.getOrNull().orEmpty()
            if (fromJson.isNotEmpty()) {
                return TaskParameters.percent(fromJson).coerceIn(0.0, 100.0)
            }
        }
        return TaskParameters.percent(trimmed).coerceIn(0.0, 100.0)
    }

    fun resolveRange(context: Context): BrightnessRange {
        val app = context.applicationContext
        val pm = app.getSystemService(PowerManager::class.java)
        val pmMin = pm?.let { readPowerManagerInt(it, "getMinimumScreenBrightnessSetting") }
        val pmMax = pm?.let { readPowerManagerInt(it, "getMaximumScreenBrightnessSetting") }
        val resMin = readSystemInteger("config_screenBrightnessSettingMinimum")
        val resMax = readSystemInteger("config_screenBrightnessSettingMaximum")

        val min = (pmMin ?: resMin ?: 1).coerceIn(0, 255)
        val declaredMax = maxOf(pmMax ?: 0, resMax ?: 0, 255)
        val current = runCatching {
            Settings.System.getInt(app.contentResolver, Settings.System.SCREEN_BRIGHTNESS, -1)
        }.getOrDefault(-1)
        val max = inferMaxFromCurrent(declaredMax, current).coerceAtLeast(min + 1)
        return BrightnessRange(min = min, max = max)
    }

    fun inferMaxFromCurrent(declaredMax: Int, currentValue: Int): Int {
        val base = declaredMax.coerceAtLeast(255)
        if (currentValue <= base) return base
        return HARDWARE_MAX_TIERS.firstOrNull { it >= currentValue } ?: currentValue
    }

    fun toHardwareValue(percent: Double, range: BrightnessRange): Int {
        val ratio = (percent / 100.0).coerceIn(0.0, 1.0)
        return (range.min + (range.max - range.min) * ratio).roundToInt().coerceIn(range.min, range.max)
    }

    fun formatFloat(percent: Double): String {
        val ratio = (percent / 100.0).coerceIn(0.0, 1.0)
        return String.format(Locale.US, "%.4f", ratio)
    }

    fun buildRootCommand(
        percent: Double,
        range: BrightnessRange,
        sdkInt: Int = Build.VERSION.SDK_INT,
    ): String {
        val clamped = percent.coerceIn(0.0, 100.0)
        val value = toHardwareValue(clamped, range)
        val floatText = formatFloat(clamped)
        return buildString {
            append("settings put system screen_brightness_mode 0")
            append(" && settings put system screen_brightness ").append(value)
            append(" && settings put system screen_brightness_float ").append(floatText)
            if (sdkInt >= Build.VERSION_CODES.S) {
                append(" && (cmd display set-brightness ").append(floatText).append(" >/dev/null 2>&1 || true)")
            }
        }
    }

    fun setNormal(context: Context, parameter: String): TaskOutcome {
        val percent = parsePercent(parameter)
        if (!Settings.System.canWrite(context)) {
            return TaskOutcome(StepStatus.FAILURE, "缺少修改系统设置权限")
        }
        val resolver = context.contentResolver
        check(
            Settings.System.putInt(
                resolver,
                Settings.System.SCREEN_BRIGHTNESS_MODE,
                Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL,
            ),
        ) { "无法切换手动亮度模式" }
        val range = resolveRange(context)
        val value = toHardwareValue(percent, range)
        check(
            Settings.System.putInt(resolver, Settings.System.SCREEN_BRIGHTNESS, value),
        ) { "亮度写入失败" }
        // Android 11+ DisplayPowerController also observes screen_brightness_float on many OEMs;
        // ignore SecurityException / IllegalArgumentException on ROMs that keep it non-public.
        runCatching {
            Settings.System.putFloat(
                resolver,
                "screen_brightness_float",
                (percent / 100.0).toFloat().coerceIn(0f, 1f),
            )
        }.getOrNull()
        val label = if (percent % 1.0 == 0.0) "${percent.toInt()}%" else "$percent%"
        return TaskOutcome(StepStatus.SUCCESS, "亮度已设为 $label")
    }

    private fun readPowerManagerInt(pm: PowerManager, methodName: String): Int? = runCatching {
        val value = pm.javaClass.getMethod(methodName).invoke(pm) as? Int
        value?.takeIf { it > 0 }
    }.getOrNull()

    private fun readSystemInteger(name: String): Int? = runCatching {
        val res = Resources.getSystem()
        val id = res.getIdentifier(name, "integer", "android")
        if (id != 0) res.getInteger(id).takeIf { it > 0 } else null
    }.getOrNull()
}

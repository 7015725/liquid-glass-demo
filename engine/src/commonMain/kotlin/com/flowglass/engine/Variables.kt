package com.flowglass.engine

import com.flowglass.engine.trigger.TriggerMatcher
import com.flowglass.engine.trigger.TriggerSchedule
import kotlinx.serialization.Serializable

/** Which table a user-visible variable belongs to. */
enum class VariableScope { ENV, BUILTIN, OUTPUT, LOCAL, GLOBAL }

/** The six storage/editor types. Values are converted at every boundary. */
@Serializable
enum class VariableType {
    INT,
    BOOLEAN,
    TEXT,
    INT_LIST,
    BOOLEAN_LIST,
    TEXT_LIST;

    val storageKey: String get() = name.lowercase()

    val isList: Boolean get() = this == INT_LIST || this == BOOLEAN_LIST || this == TEXT_LIST

    companion object {
        fun fromStorage(raw: String?): VariableType? =
            values().firstOrNull { it.storageKey == raw?.trim()?.lowercase() }
    }
}

/** One built-in or event variable described for insertion and the management page. */
data class VariableSpec(
    val name: String,
    val scope: VariableScope,
    val type: VariableType,
    val description: String,
    /** Trigger kind that produces this event variable; empty for run/action built-ins. */
    val source: String = "",
)

/** A variable created or type-changed during a run; the host persists its metadata. */
data class VariableDefinition(
    val name: String,
    val scope: VariableScope,
    val type: VariableType,
    val resetEachRun: Boolean = false,
    val initial: Any? = null,
)

/**
 * Scope projection shared by the trigger host (top-level conditions run before a rule) and
 * [com.flowglass.engine.RunScopes.flattened]. Globals are published first, then rule locals shadow
 * same-named globals; every value also gets its explicit `global.` / `rule.` alias so
 * `{global.名字}` keeps working even when a local shadows `名字`. Callers overlay event outputs.
 */
object VariableScopes {
    fun persisted(globals: Map<String, Any?>, locals: Map<String, Any?>): Map<String, Any?> {
        val values = LinkedHashMap<String, Any?>()
        globals.forEach { (name, value) ->
            values[name] = value
            values["global.$name"] = value
        }
        locals.forEach { (name, value) ->
            values[name] = value
            values["rule.$name"] = value
        }
        return values
    }
}

/** Naming rules for user-defined `{名字}` variables. */
object VariableName {
    const val MAX_LENGTH = 64

    fun normalize(raw: String): String = raw.trim()

    fun isValid(raw: String): Boolean {
        val name = normalize(raw)
        if (name.length !in 1..MAX_LENGTH) return false
        val first = name[0]
        if (!first.isLetter() && first != '_') return false
        for (char in name) {
            if (!char.isLetterOrDigit() && char != '_' && char != '-') return false
        }
        return true
    }

    fun error(raw: String): String? = when {
        normalize(raw).isEmpty() -> "名字不能为空"
        !isValid(raw) -> "名字只能用中文、字母、数字、_ 或 -，不能有空格和点，长度 1–64"
        else -> null
    }

    fun token(name: String): String = "{$name}"
}

/**
 * Built-in variable catalogue. After the output-variable migration only true system values
 * remain here; trigger events and action results are component outputs with instance names.
 */
object BuiltInVariables {
    val all: List<VariableSpec> = listOf(
        VariableSpec("上一步结果", VariableScope.BUILTIN, VariableType.TEXT,
            "上一步执行的结果摘要"),
    )

    val byName: Map<String, VariableSpec> = all.associateBy { it.name }

    fun specsForSource(source: String): List<VariableSpec> = all.filter { it.source == source }
}

/**
 * Read-only runtime environment variables exposed under the explicit `{env.名字}` scope.
 * They are evaluated live for each parameter/condition expansion and never persisted.
 */
object EnvironmentVariables {
    val all: List<VariableSpec> = listOf(
        VariableSpec("当前时间", VariableScope.ENV, VariableType.TEXT,
            "当前本地时间（HH:mm）"),
        VariableSpec("当前日期", VariableScope.ENV, VariableType.TEXT,
            "当前本地日期（yyyy-MM-dd）"),
        VariableSpec("当前星期", VariableScope.ENV, VariableType.TEXT,
            "当前星期（周一至周日）"),
        VariableSpec("时间戳", VariableScope.ENV, VariableType.INT,
            "当前 Unix 时间戳（毫秒）"),
        VariableSpec("电量", VariableScope.ENV, VariableType.INT,
            "当前电池电量（0–100）；无法读取时为空"),
        VariableSpec("充电中", VariableScope.ENV, VariableType.BOOLEAN,
            "当前是否正在充电"),
        VariableSpec("屏幕亮屏", VariableScope.ENV, VariableType.BOOLEAN,
            "当前屏幕是否亮起"),
        VariableSpec("锁屏", VariableScope.ENV, VariableType.BOOLEAN,
            "当前是否处于锁屏状态；无法读取时为空"),
        VariableSpec("免打扰", VariableScope.ENV, VariableType.BOOLEAN,
            "当前是否开启免打扰；无法读取时为空"),
        VariableSpec("省电模式", VariableScope.ENV, VariableType.BOOLEAN,
            "当前是否开启省电模式；无法读取时为空"),
        VariableSpec("深色模式", VariableScope.ENV, VariableType.BOOLEAN,
            "当前是否处于深色模式；无法读取时为空"),
        VariableSpec("网络类型", VariableScope.ENV, VariableType.TEXT,
            "当前网络类型：WiFi / 移动网络 / 无网络"),
        VariableSpec("WiFi名称", VariableScope.ENV, VariableType.TEXT,
            "当前连接的 WiFi 名称（SSID）；未连接或无法读取时为空"),
        VariableSpec("剪贴板", VariableScope.ENV, VariableType.TEXT,
            "Flowglass 最近捕获的剪贴板文本；无记录或未监听时为空"),
    )

    val byName: Map<String, VariableSpec> = all.associateBy { it.name }

    fun read(nowEpochMs: Long, environment: ConditionEnvironment): Map<String, Any?> {
        val offset = environment.zoneOffsetMinutes(nowEpochMs)
        val localMs = nowEpochMs + offset * 60_000L
        val weekday = listOf("周一", "周二", "周三", "周四", "周五", "周六", "周日")[
            (TriggerMatcher.isoWeekday(nowEpochMs, offset) - 1).coerceIn(0, 6)
        ]
        return linkedMapOf(
            "当前时间" to TriggerSchedule.localTime(nowEpochMs, offset),
            "当前日期" to formatDate(epochDayOf(localMs)),
            "当前星期" to weekday,
            "时间戳" to nowEpochMs,
            "电量" to (environment.batteryPercent()?.toLong() ?: ""),
            "充电中" to environment.isCharging(),
            "屏幕亮屏" to environment.isScreenOn(),
            "锁屏" to (environment.isKeyguardLocked() ?: ""),
            "免打扰" to (environment.isDndOn() ?: ""),
            "省电模式" to (environment.powerSaveEnabled() ?: ""),
            "深色模式" to (environment.darkModeEnabled() ?: ""),
            "网络类型" to when (environment.networkType()) {
                com.flowglass.engine.trigger.NetworkType.WIFI -> "WiFi"
                com.flowglass.engine.trigger.NetworkType.MOBILE -> "移动网络"
                com.flowglass.engine.trigger.NetworkType.NONE -> "无网络"
            },
            "WiFi名称" to (environment.wifiSsid() ?: ""),
            "剪贴板" to (environment.clipboardText() ?: ""),
        )
    }

    private const val DAY_MS = 86_400_000L

    private fun epochDayOf(epochMs: Long): Long {
        val q = epochMs / DAY_MS
        return if (epochMs < 0 && epochMs % DAY_MS != 0L) q - 1 else q
    }

    /** Howard Hinnant's civil-from-days conversion (pure commonMain, no java.time needed). */
    private fun formatDate(epochDays: Long): String {
        val z = epochDays + 719468
        val era = (if (z >= 0) z else z - 146096) / 146097
        val doe = (z - era * 146097).toInt()
        val yoe = (doe - doe / 1460 + doe / 36524 - doe / 146096) / 365
        val y = yoe + era.toInt() * 400
        val doy = doe - (365 * yoe + yoe / 4 - yoe / 100)
        val mp = (5 * doy + 2) / 153
        val d = doy - (153 * mp + 2) / 5 + 1
        val m = mp + if (mp < 10) 3 else -9
        val year = y + if (m <= 2) 1 else 0
        return year.toString().padStart(4, '0') + "-" +
            m.toString().padStart(2, '0') + "-" +
            d.toString().padStart(2, '0')
    }
}

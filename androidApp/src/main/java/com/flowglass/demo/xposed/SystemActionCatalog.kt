package com.flowglass.demo.xposed

import com.flowglass.engine.trigger.SystemComponentEntry
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonPrimitive

/**
 * Which actions the system-side runtime is allowed to run, and why the rest stay on the app side.
 *
 * The rule is deliberate: an action executes in `system_server` only when it needs nothing that
 * belongs to the app identity (notification channel, Toast window token, accessibility service,
 * user JavaScript). Everything else makes the whole rule fall back to the app, so a rule never
 * half-runs.
 */
internal object SystemActionCatalog {

    /** Single source of truth lives in the engine so both processes agree. */
    val supported: Set<String> get() = com.flowglass.engine.trigger.SystemActionWhitelist.supported

    fun supports(typeId: String): Boolean =
        com.flowglass.engine.trigger.SystemActionWhitelist.supports(typeId)

    fun appOnlyReason(typeId: String): String = when (typeId) {
        "action.script", "action.java_code" -> "用户代码只在应用侧执行"
        "action.post_notification" -> "需要应用身份才能显示"
        "action.toast" -> "Toast 需要应用身份（窗口令牌）"
        "action.speak", "action.input_text", "action.open_clipboard_history" -> "依赖应用侧能力"
        else -> "系统侧尚未实现"
    }

    /** The same effective duration is used for admission and for the eventual sleep. */
    fun delayDurationMs(entry: SystemComponentEntry): Long =
        (intParam(entry, "duration") ?: 1_000L).coerceIn(0L, 600_000L)

    /** Reads a numeric parameter that the codec stored as a JSON number. */
    fun intParam(entry: SystemComponentEntry, key: String): Long? =
        entry.params[key]?.let { raw ->
            runCatching { Json.parseToJsonElement(raw).jsonPrimitive.content.toLongOrNull() }
                .getOrNull()
        }

    /** Reads a text parameter, tolerating both quoted and bare values. */
    fun textParam(entry: SystemComponentEntry, key: String): String? =
        entry.params[key]?.let { raw ->
            runCatching { Json.parseToJsonElement(raw).jsonPrimitive.content }
                .getOrNull()
                ?.takeIf { it.isNotBlank() }
        }
}

/** Result of one action step, kept tiny so the runtime can log without pulling in the engine. */
internal data class SystemStepOutcome(val ok: Boolean, val detail: String = "")

internal interface SystemActionRunner {
    fun supports(typeId: String): Boolean
    fun run(entry: SystemComponentEntry, variables: MutableMap<String, Any?>): SystemStepOutcome
}

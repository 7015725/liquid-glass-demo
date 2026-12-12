package com.flowglass.engine.log

import com.flowglass.engine.ComponentMeta
import com.flowglass.engine.ParamEditor
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive

object TraceRedaction {
    private val secretKey = Regex(
        "(?i)(token|password|secret|authorization|cookie|api[-_]?key|clipboard\\.(text|content)|剪贴板内容)",
    )
    private const val MAX_VALUE = 512

    fun text(key: String, raw: String, force: Boolean = false): String {
        if (force || secretKey.containsMatchIn(key)) return "***"
        return if (raw.length <= MAX_VALUE) raw else raw.take(MAX_VALUE) + "…"
    }

    fun params(
        meta: ComponentMeta?,
        params: Map<String, JsonElement>,
        forceKeys: Set<String> = emptySet(),
        secretValues: List<String> = emptyList(),
    ): Map<String, String> {
        val specs = meta?.params?.associateBy { it.key }.orEmpty()
        return params.entries.associate { (key, value) ->
            val spec = specs[key]
            val raw = if (value is JsonPrimitive) value.content else value.toString()
            val force = key in forceKeys || spec?.editor == ParamEditor.TOKEN || spec?.sensitive == true
            key to maskSecrets(text(key, raw, force = force), secretValues)
        }
    }

    fun values(
        values: Map<String, Any?>,
        secretValues: List<String> = emptyList(),
    ): Map<String, String> = values.entries.associate { (key, value) ->
        val raw = when (value) {
            null -> ""
            is JsonElement -> if (value is JsonPrimitive) value.content else value.toString()
            else -> value.toString()
        }
        key to maskSecrets(text(key, raw), secretValues)
    }

    /** Redacts known runtime secret variable values from free-form trace text. */
    fun maskSecrets(raw: String, secretValues: List<String>): String {
        if (raw.isEmpty() || secretValues.isEmpty()) return raw
        var masked = raw
        for (secret in secretValues) {
            if (secret.length >= MIN_MASK_LEN && masked.contains(secret)) {
                masked = masked.replace(secret, "***")
            }
        }
        return masked
    }

    private const val MIN_MASK_LEN = 3

    fun event(data: Map<String, String>, includeRaw: Boolean): Map<String, String> =
        data.mapValues { (key, value) ->
            when {
                secretKey.containsMatchIn(key) -> "***"
                includeRaw -> value.take(MAX_VALUE)
                else -> "***"
            }
        }
}

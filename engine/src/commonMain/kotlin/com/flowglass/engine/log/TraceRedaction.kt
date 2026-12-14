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

    private val inlineAuthPattern = Regex(
        "(?i)(Authorization|Proxy-Authorization)\\s*:\\s*(?:(?:Bearer|Basic|Digest|Token)\\s+)?[^\\s,;\"'\\r\\n]+",
    )
    private val inlineCookiePattern = Regex(
        "(?i)(Cookie|Set-Cookie)\\s*:\\s*[^\\s,\\r\\n]+(?:;\\s*[^\\s,\\r\\n]+)*",
    )
    private val inlineKvPattern = Regex(
        "(?i)\\b(token|password|passwd|secret|api[-_]?key|access[-_]?token|refresh[-_]?token)\\s*([=:])\\s*[^\\s&;,\"'\\r\\n]+",
    )

    fun truncate(raw: String, maxChars: Int = MAX_VALUE): String {
        val limit = maxChars.coerceAtLeast(1)
        return if (raw.length <= limit) raw else raw.take(limit) + "…"
    }

    fun redactUrl(rawUrl: String, secretValues: List<String> = emptyList()): String {
        if (rawUrl.isBlank()) return rawUrl
        val hashIndex = rawUrl.indexOf('#')
        val withoutFragment = if (hashIndex >= 0) rawUrl.substring(0, hashIndex) else rawUrl
        val fragment = if (hashIndex >= 0) rawUrl.substring(hashIndex) else ""

        val queryIndex = withoutFragment.indexOf('?')
        val basePart = if (queryIndex >= 0) withoutFragment.substring(0, queryIndex) else withoutFragment
        val queryPart = if (queryIndex >= 0) withoutFragment.substring(queryIndex + 1) else null

        val maskedBase = maskUserInfo(basePart)
        val maskedQuery = queryPart?.split('&')?.joinToString("&") { pair ->
            val eq = pair.indexOf('=')
            if (eq <= 0) {
                pair
            } else {
                val key = pair.substring(0, eq)
                val value = pair.substring(eq + 1)
                if (secretKey.containsMatchIn(key)) "$key=***" else "$key=${maskSecrets(value, secretValues)}"
            }
        }
        val rebuilt = buildString {
            append(maskedBase)
            if (maskedQuery != null) append('?').append(maskedQuery)
            append(fragment)
        }
        return maskSecrets(rebuilt, secretValues)
    }

    private fun maskUserInfo(base: String): String {
        val schemeEnd = base.indexOf("://")
        if (schemeEnd < 0) return base
        val authorityStart = schemeEnd + 3
        val pathStart = base.indexOf('/', authorityStart).let { if (it < 0) base.length else it }
        val authority = base.substring(authorityStart, pathStart)
        val at = authority.lastIndexOf('@')
        if (at < 0) return base
        return base.substring(0, authorityStart) + "***@" + authority.substring(at + 1) + base.substring(pathStart)
    }

    fun redactHeaders(
        headers: Map<String, String>,
        secretValues: List<String> = emptyList(),
    ): Map<String, String> = headers.entries.associate { (key, value) ->
        key to maskSecrets(text(key, value), secretValues)
    }

    fun redactFreeText(
        raw: String,
        secretValues: List<String> = emptyList(),
        maxChars: Int = MAX_VALUE,
    ): String {
        if (raw.isEmpty()) return raw
        var masked = inlineAuthPattern.replace(raw) { match -> "${match.groupValues[1]}: ***" }
        masked = inlineCookiePattern.replace(masked) { match -> "${match.groupValues[1]}: ***" }
        masked = inlineKvPattern.replace(masked) { match ->
            "${match.groupValues[1]}${match.groupValues[2]}***"
        }
        masked = maskSecrets(masked, secretValues)
        return truncate(masked, maxChars)
    }
}

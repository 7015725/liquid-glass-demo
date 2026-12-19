package com.flowglass.demo.system.script

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

internal enum class JsEngineKind(val paramValue: String) {
    QUICKJS("quickjs"),
    RHINO("rhino"),
    ;

    companion object {
        fun fromParam(raw: String?): JsEngineKind? = when (raw?.trim()?.lowercase()) {
            "quickjs" -> QUICKJS
            "rhino" -> RHINO
            else -> null
        }
    }
}

internal interface JsHostCallbacks {
    fun readVariable(name: String): Any?
    fun writeVariable(name: String, value: Any?)
    fun log(line: String)
    fun toast(text: String)
    fun notify(title: String, text: String)
    fun http(method: String, url: String, body: String?): String
    fun sleep(millis: Long)
}

internal object JsScriptRuntime {
    private val json = Json { ignoreUnknownKeys = true }

    /**
     * Resolves which JS engine executes a serialized `action.script` parameter.
     *
     * - Explicit `"engine": "quickjs"` -> [JsEngineKind.QUICKJS] (default for newly created rules).
     * - Explicit `"engine": "rhino"` -> [JsEngineKind.RHINO].
     * - Legacy JSON without `"engine"` or bare script strings -> [JsEngineKind.RHINO] so existing
     *   rules calling `context` / `Packages.*` continue working without migration breakage.
     */
    fun resolveEngine(parameter: String): JsEngineKind {
        val text = parameter.trim()
        if (!text.startsWith("{")) return JsEngineKind.RHINO
        val parsed = runCatching {
            val obj = json.parseToJsonElement(text) as? JsonObject ?: return@runCatching null
            (obj["engine"] as? JsonPrimitive)?.content
        }.getOrNull()
        return JsEngineKind.fromParam(parsed) ?: JsEngineKind.RHINO
    }
}

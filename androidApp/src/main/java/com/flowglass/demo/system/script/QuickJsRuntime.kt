package com.flowglass.demo.system.script

import com.dokar.quickjs.QuickJs
import com.dokar.quickjs.binding.FunctionBinding
import com.flowglass.engine.PreparedLanguageScript
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import java.util.IdentityHashMap

/**
 * Sandboxed modern ES2023 JavaScript runtime backed by QuickJS-NG (`quickjs-kt`).
 *
 * Enforces native memory limit (32 MiB), stack size (512 KiB), and native interrupt deadline
 * (`evaluationTimeoutMillis`). No Java reflection or Android `context` is exposed.
 */
internal object QuickJsRuntime {
    private const val MEMORY_LIMIT_BYTES = 32L * 1024 * 1024
    private const val MAX_STACK_BYTES = 512L * 1024
    private const val MAX_JS_ARRAY_ELEMENTS = 10_000
    private const val MAX_JS_ARRAY_DEPTH = 16

    class QuickJsTimeoutException(message: String) : RuntimeException(message)
    class QuickJsLimitException(message: String) : RuntimeException(message)

    private val available: Boolean by lazy {
        runCatching {
            QuickJs.create(Dispatchers.IO).use { true }
        }.getOrDefault(false)
    }

    fun isAvailable(): Boolean = available

    fun execute(
        prepared: PreparedLanguageScript,
        timeoutSeconds: Long,
        host: JsHostCallbacks,
    ): String {
        val qjs = QuickJs.create(Dispatchers.IO)
        return try {
            qjs.memoryLimit = MEMORY_LIMIT_BYTES
            qjs.maxStackSize = MAX_STACK_BYTES
            qjs.evaluationTimeoutMillis = (timeoutSeconds * 1000L).coerceIn(1_000L, 60_000L)

            qjs.defineBinding("log", FunctionBinding { args ->
                host.log(args.joinToString(" ") { formatArg(it) })
                Unit
            })
            qjs.defineBinding("get", FunctionBinding { args ->
                val name = formatArg(args.firstOrNull())
                toQuickJsValue(host.readVariable(name))
            })
            qjs.defineBinding("__fg_read_binding", FunctionBinding { args ->
                val name = formatArg(args.firstOrNull())
                toQuickJsValue(host.readVariable(name))
            })
            qjs.defineBinding("set", FunctionBinding { args ->
                val name = formatArg(args.firstOrNull())
                val raw = args.getOrNull(1)
                val converted = fromQuickJsValue(raw)
                host.writeVariable(name, converted)
                raw
            })
            qjs.defineBinding("toast", FunctionBinding { args ->
                host.toast(formatArg(args.firstOrNull()).take(500))
                Unit
            })
            qjs.defineBinding("notify", FunctionBinding { args ->
                host.notify(formatArg(args.firstOrNull()), formatArg(args.getOrNull(1)))
                Unit
            })
            qjs.defineBinding("http", FunctionBinding { args ->
                val method = formatArg(args.firstOrNull()).uppercase()
                val url = formatArg(args.getOrNull(1))
                val body = args.getOrNull(2)?.let { formatArg(it) }
                host.http(method, url, body)
            })
            qjs.defineBinding("sleep", FunctionBinding { args ->
                val millis = (args.firstOrNull() as? Number)?.toLong()
                    ?: formatArg(args.firstOrNull()).toDoubleOrNull()?.toLong()
                    ?: 0L
                host.sleep(millis)
                Unit
            })

            val wrapped = buildBindingPrologue(prepared, liveReader = true) + prepared.source
            runBlocking {
                val result = qjs.evaluate<Any?>(wrapped, "script.js", false)
                stringifyResult(result)
            }
        } catch (error: Throwable) {
            throw translateError(error)
        } finally {
            runCatching { qjs.close() }.getOrNull()
        }
    }

    fun evaluateBoolean(
        prepared: PreparedLanguageScript,
        variables: Map<String, Any?>,
        timeoutSeconds: Long,
    ): Boolean {
        val qjs = QuickJs.create(Dispatchers.IO)
        return try {
            qjs.memoryLimit = MEMORY_LIMIT_BYTES
            qjs.maxStackSize = MAX_STACK_BYTES
            qjs.evaluationTimeoutMillis = (timeoutSeconds * 1000L).coerceIn(1_000L, 10_000L)

            qjs.defineBinding("get", FunctionBinding { args ->
                val name = formatArg(args.firstOrNull())
                toQuickJsValue(variables[name])
            })
            qjs.defineBinding("__fg_read_binding", FunctionBinding { args ->
                val name = formatArg(args.firstOrNull())
                toQuickJsValue(variables[name])
            })

            val prologue = buildBindingPrologue(prepared, liveReader = true)
            val source = "${prologue}Boolean((function(){\nreturn (${prepared.source});\n})())"
            runBlocking {
                val evaluated = runCatching {
                    qjs.evaluate<Boolean>(source, "condition.js", false)
                }.getOrElse {
                    // Fallback for multi-statement scripts where `(return (...))` is not valid syntax.
                    val raw = qjs.evaluate<Any?>(prologue + prepared.source, "condition.js", false)
                    jsTruthy(raw)
                }
                evaluated
            }
        } catch (error: Throwable) {
            throw translateError(error)
        } finally {
            runCatching { qjs.close() }.getOrNull()
        }
    }

    private fun buildBindingPrologue(prepared: PreparedLanguageScript, liveReader: Boolean): String {
        if (prepared.bindings.isEmpty()) return ""
        return buildString {
            for ((name, _) in prepared.bindings) {
                val sourceKey = prepared.bindingSources[name] ?: name
                val escapedKey = escapeJsString(sourceKey)
                val escapedName = escapeJsString(name)
                if (liveReader) {
                    append("Object.defineProperty(globalThis, \"")
                    append(escapedName)
                    append("\", { get: function(){ return __fg_read_binding(\"")
                    append(escapedKey)
                    append("\"); }, enumerable: true, configurable: false });\n")
                }
            }
        }
    }

    private fun escapeJsString(text: String): String = buildString(text.length + 4) {
        for (ch in text) {
            when (ch) {
                '\\' -> append("\\\\")
                '"' -> append("\\\"")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                else -> append(ch)
            }
        }
    }

    private fun toQuickJsValue(value: Any?): Any? = when (value) {
        null, is JsonNull -> null
        is Boolean, is String -> value
        is Double -> if (value == value.toLong().toDouble()) value.toLong() else value
        is Float -> if (value == value.toLong().toFloat()) value.toLong() else value
        is Number -> value
        is JsonPrimitive -> when {
            value.isString -> value.content
            value.content == "true" -> true
            value.content == "false" -> false
            else -> value.content.toLongOrNull() ?: value.content.toDoubleOrNull() ?: value.content
        }
        is JsonArray -> value.map { toQuickJsValue(it) }
        is List<*> -> value.map { toQuickJsValue(it) }
        is Array<*> -> value.map { toQuickJsValue(it) }
        else -> value.toString()
    }

    internal fun fromQuickJsValue(
        value: Any?,
        depth: Int = 0,
        seen: IdentityHashMap<Any, Boolean> = IdentityHashMap(),
    ): Any? = when (value) {
        null -> null
        is List<*> -> {
            if (depth >= MAX_JS_ARRAY_DEPTH) {
                throw QuickJsLimitException("脚本数组嵌套过深（最多 $MAX_JS_ARRAY_DEPTH 层）")
            }
            if (value.size > MAX_JS_ARRAY_ELEMENTS) {
                throw QuickJsLimitException("脚本数组长度超过上限（最多 $MAX_JS_ARRAY_ELEMENTS 项）")
            }
            if (seen.put(value, true) != null) {
                throw QuickJsLimitException("脚本数组包含循环引用")
            }
            try {
                value.map { fromQuickJsValue(it, depth + 1, seen) }
            } finally {
                seen.remove(value)
            }
        }
        is Array<*> -> {
            if (depth >= MAX_JS_ARRAY_DEPTH) {
                throw QuickJsLimitException("脚本数组嵌套过深（最多 $MAX_JS_ARRAY_DEPTH 层）")
            }
            if (value.size > MAX_JS_ARRAY_ELEMENTS) {
                throw QuickJsLimitException("脚本数组长度超过上限（最多 $MAX_JS_ARRAY_ELEMENTS 项）")
            }
            if (seen.put(value, true) != null) {
                throw QuickJsLimitException("脚本数组包含循环引用")
            }
            try {
                value.map { fromQuickJsValue(it, depth + 1, seen) }
            } finally {
                seen.remove(value)
            }
        }
        is Double -> if (value == value.toLong().toDouble()) value.toLong() else value
        is Float -> if (value == value.toLong().toFloat()) value.toLong() else value
        is CharSequence -> value.toString()
        else -> value
    }

    private fun jsTruthy(value: Any?): Boolean = when (value) {
        null -> false
        is Boolean -> value
        is Number -> {
            val d = value.toDouble()
            d != 0.0 && !d.isNaN()
        }
        is String -> value.isNotEmpty()
        else -> true
    }

    private fun formatArg(value: Any?): String = when (value) {
        null -> "null"
        is Double -> if (value == value.toLong().toDouble()) value.toLong().toString() else value.toString()
        else -> value.toString()
    }

    private fun stringifyResult(value: Any?): String = when (value) {
        null -> "undefined"
        is Double -> if (value == value.toLong().toDouble()) value.toLong().toString() else value.toString()
        else -> value.toString()
    }

    private fun translateError(error: Throwable): Throwable {
        if (error is QuickJsTimeoutException || error is QuickJsLimitException) return error
        val msg = error.message.orEmpty()
        if ("interrupted" in msg.lowercase() || "timeout" in msg.lowercase() || "timed out" in msg.lowercase()) {
            return QuickJsTimeoutException("脚本执行超时")
        }
        if ("out of memory" in msg.lowercase() || "stack overflow" in msg.lowercase()) {
            return QuickJsLimitException("脚本内存或调用栈超过保护上限")
        }
        return error
    }
}

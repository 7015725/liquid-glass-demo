package com.flowglass.demo.system.exec

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import com.flowglass.demo.system.log.DiagnosticChannel
import com.flowglass.demo.system.log.DiagnosticLevel
import com.flowglass.demo.system.log.FlowLog
import com.flowglass.demo.system.script.JsEngineKind
import com.flowglass.demo.system.script.JsHostCallbacks
import com.flowglass.demo.system.script.JsScriptRuntime
import com.flowglass.demo.system.script.QuickJsRuntime
import com.flowglass.demo.ui.Cmd
import com.flowglass.demo.ui.CommandItem
import com.flowglass.engine.JavaScriptLanguage
import com.flowglass.engine.LanguageBinding
import com.flowglass.engine.PreparedLanguageScript
import com.flowglass.engine.ScriptVariableAccess
import kotlinx.coroutines.runBlocking
import org.mozilla.javascript.BaseFunction
import org.mozilla.javascript.Context as RhinoContext
import org.mozilla.javascript.ContextFactory
import org.mozilla.javascript.EvaluatorException
import org.mozilla.javascript.NativeArray
import org.mozilla.javascript.Scriptable
import org.mozilla.javascript.ScriptableObject
import java.net.URL
import java.util.concurrent.atomic.AtomicInteger

/**
 * JavaScript action. Rhino is interpreted (no bytecode generation) and exposes the app Context
 * plus the full Java/Android class namespace. There is no sandbox: scripts run with the app's
 * permissions, so the editor warns before they are created.
 */
internal object ScriptTask {
    private const val MAX_SCRIPT_CHARS = 64 * 1024
    internal const val MAX_RESULT_CHARS = 256 * 1024
    private const val MAX_LOG_CHARS = 64 * 1024
    internal const val MAX_DETAIL_CHARS = 16_000
    private const val MAX_SCRIPT_CHANNEL_LINES = 64
    private const val MAX_INSTRUCTIONS = 2_000_000
    private const val MAX_STACK_DEPTH = 256
    private const val MAX_SLEEP_MS = 5_000L

    private class ScriptTimeoutException(message: String) : RuntimeException(message)
    private class ScriptMemoryException(message: String) : RuntimeException(message)

    private class DeadlineFactory(
        private val deadlineNanos: Long,
    ) : ContextFactory() {
        override fun makeContext(): RhinoContext = super.makeContext().apply {
            optimizationLevel = -1
            languageVersion = RhinoContext.VERSION_ES6
            maximumInterpreterStackDepth = MAX_STACK_DEPTH
            instructionObserverThreshold = 10_000
        }

        override fun observeInstructionCount(cx: RhinoContext, instructionCount: Int) {
            if (Thread.currentThread().isInterrupted) {
                throw ScriptTimeoutException("脚本已停止")
            }
            if (System.nanoTime() >= deadlineNanos) {
                throw ScriptTimeoutException("脚本执行超时")
            }
            if (instructionCount > MAX_INSTRUCTIONS) {
                throw ScriptMemoryException("脚本指令数超过保护上限")
            }
        }
    }

    fun run(context: Context, cmd: Cmd, task: CommandItem, variables: ScriptVariableAccess?): TaskOutcome {
        val script = scriptOf(task.parameter).trim()
        require(script.isNotEmpty()) { "参数格式不正确：脚本不能为空" }
        require(script.length <= MAX_SCRIPT_CHARS) { "脚本过长（最多 ${MAX_SCRIPT_CHARS / 1024} KiB）" }
        val timeoutSeconds = parseTimeout(task.parameter)
        val logs = StringBuilder()
        val channelLines = AtomicInteger(0)
        val startedAt = System.nanoTime()
        val deadline = startedAt + timeoutSeconds * 1_000_000_000L
        val bindings = variables?.names().orEmpty().sorted().map { name ->
            LanguageBinding(name, variables?.read(name))
        }
        val prepared = JavaScriptLanguage.prepare(script, bindings)

        val preferredEngine = JsScriptRuntime.resolveEngine(task.parameter)
        val useQuickJs = preferredEngine == JsEngineKind.QUICKJS && QuickJsRuntime.isAvailable()

        ScriptCrashBreadcrumb.markEnter(context, "action.script", cmd.title, script.length)
        return try {
            val text = if (useQuickJs) {
                QuickJsRuntime.execute(
                    prepared = prepared,
                    timeoutSeconds = timeoutSeconds,
                    host = object : JsHostCallbacks {
                        override fun readVariable(name: String): Any? = variables?.read(name)
                        override fun writeVariable(name: String, value: Any?) {
                            variables?.write(name, value)
                        }
                        override fun log(line: String) {
                            if (logs.length < MAX_LOG_CHARS) logs.append(line).append('\n')
                            if (FlowLog.isChannelEnabled(DiagnosticChannel.SCRIPT) &&
                                channelLines.incrementAndGet() <= MAX_SCRIPT_CHANNEL_LINES
                            ) {
                                FlowLog.script(
                                    level = DiagnosticLevel.INFO,
                                    tag = "JS",
                                    message = "[${cmd.title}] $line",
                                )
                            }
                        }
                        override fun toast(text: String) {
                            Handler(Looper.getMainLooper()).post {
                                Toast.makeText(context, text.take(500), Toast.LENGTH_SHORT).show()
                            }
                        }
                        override fun notify(title: String, text: String) {
                            CommandNotifications.post(context, title.ifBlank { cmd.title }.take(80), text.take(500))
                        }
                        override fun http(method: String, url: String, body: String?): String =
                            this@ScriptTask.http(method, url, body, deadline)
                        override fun sleep(millis: Long) {
                            val clamped = millis.coerceIn(0L, MAX_SLEEP_MS)
                            val remaining = (deadline - System.nanoTime()) / 1_000_000L
                            if (remaining <= 0) throw ScriptTimeoutException("脚本执行超时")
                            Thread.sleep(clamped.coerceAtMost(remaining))
                        }
                    },
                )
            } else {
                DeadlineFactory(deadline).call { cx ->
                    val scope = cx.initStandardObjects()
                    installApi(cx, scope, context, cmd, variables, prepared, logs, channelLines, deadline)
                    val result = cx.evaluateString(scope, prepared.source, "script.js", 1, null)
                    // Convert while Rhino's Context is still current. NativeArray.toString()
                    // and other wrapped values need the active context; doing this after call()
                    // throws "No Context associated with current Thread".
                    RhinoContext.toString(result)
                }
            }
            val logText = logs.toString().take(MAX_LOG_CHARS)
            val output = text.take(MAX_RESULT_CHARS)
            if (FlowLog.isChannelEnabled(DiagnosticChannel.SCRIPT)) {
                val durationMs = ((System.nanoTime() - startedAt) / 1_000_000L).coerceAtLeast(0L)
                val summary = if (output.isBlank()) "done (${durationMs}ms)" else "result (${durationMs}ms): $output"
                FlowLog.script(
                    level = DiagnosticLevel.INFO,
                    tag = "JS",
                    message = "[${cmd.title}] $summary",
                )
            }
            val detail = buildString {
                if (logText.isNotBlank()) append(logText).append('\n')
                append(if (output.isBlank()) "脚本执行完成" else "脚本返回：$output")
            }
            val boundedDetail = if (detail.length <= MAX_DETAIL_CHARS) {
                detail
            } else {
                val omitted = detail.length - MAX_DETAIL_CHARS
                detail.take(MAX_DETAIL_CHARS).trimEnd() +
                    "\n…（已省略 $omitted 字符，完整返回已保存在输出变量 script.result）"
            }
            TaskOutcome(StepStatus.SUCCESS, boundedDetail, mapOf("script.result" to output))
        } catch (timeout: ScriptTimeoutException) {
            val message = "${timeout.message}（上限 ${timeoutSeconds} 秒）"
            logScriptError(cmd.title, message)
            TaskOutcome(StepStatus.FAILURE, message)
        } catch (timeout: QuickJsRuntime.QuickJsTimeoutException) {
            val message = "${timeout.message}（上限 ${timeoutSeconds} 秒）"
            logScriptError(cmd.title, message)
            TaskOutcome(StepStatus.FAILURE, message)
        } catch (memory: ScriptMemoryException) {
            val message = memory.message ?: "脚本资源超过保护上限"
            logScriptError(cmd.title, message)
            TaskOutcome(StepStatus.FAILURE, message)
        } catch (memory: QuickJsRuntime.QuickJsLimitException) {
            val message = memory.message ?: "脚本资源超过保护上限"
            logScriptError(cmd.title, message)
            TaskOutcome(StepStatus.FAILURE, message)
        } catch (error: EvaluatorException) {
            val message = "脚本第 ${error.lineNumber} 行：${error.details()}"
            logScriptError(cmd.title, message)
            TaskOutcome(StepStatus.FAILURE, message)
        } catch (error: kotlinx.coroutines.CancellationException) {
            throw error
        } catch (error: InterruptedException) {
            throw error
        } catch (error: Throwable) {
            val message = "脚本执行失败：${error.message?.take(500) ?: error.javaClass.simpleName}"
            logScriptError(cmd.title, message, error)
            TaskOutcome(StepStatus.FAILURE, message)
        } finally {
            ScriptCrashBreadcrumb.markExit(context)
        }
    }

    private fun logScriptError(title: String, message: String, throwable: Throwable? = null) {
        if (!FlowLog.isChannelEnabled(DiagnosticChannel.SCRIPT)) return
        FlowLog.script(
            level = DiagnosticLevel.ERROR,
            tag = "JS",
            message = "[$title] $message",
            throwable = throwable,
        )
    }

    /**
     * Sandboxed read-only JavaScript evaluation for `condition.js_expression`. Exposes `get(name)`
     * and read-only variable bindings without Java reflection (`ClassShutter`) or Android `context`.
     */
    fun evaluateBooleanExpression(
        @Suppress("UNUSED_PARAMETER") context: Context,
        rawScript: String,
        timeoutSeconds: Int,
        variables: Map<String, Any?>,
    ): com.flowglass.engine.ConditionEvaluation {
        val script = scriptOf(rawScript).trim()
        if (script.isEmpty()) return com.flowglass.engine.ConditionEvaluation(false, "脚本表达式不能为空")
        if (script.length > MAX_SCRIPT_CHARS) {
            return com.flowglass.engine.ConditionEvaluation(false, "脚本过长（最多 ${MAX_SCRIPT_CHARS / 1024} KiB）")
        }
        val boundedTimeout = timeoutSeconds.coerceIn(1, 10).toLong()
        val deadline = System.nanoTime() + boundedTimeout * 1_000_000_000L
        val bindings = variables.keys.sorted().map { name -> LanguageBinding(name, variables[name]) }
        val prepared = JavaScriptLanguage.prepare(script, bindings)
        return try {
            val truthy = if (QuickJsRuntime.isAvailable()) {
                QuickJsRuntime.evaluateBoolean(prepared, variables, boundedTimeout)
            } else {
                DeadlineFactory(deadline).call { cx ->
                    cx.setClassShutter { false }
                    val scope = cx.initSafeStandardObjects()
                    val scriptable = scope as? ScriptableObject
                    for ((name, value) in prepared.bindings) {
                        ScriptableObject.putProperty(scope, name, jsValue(cx, scope, value))
                        scriptable?.setAttributes(name, ScriptableObject.READONLY)
                    }
                    ScriptableObject.putProperty(scope, "get", object : BaseFunction() {
                        override fun getFunctionName(): String = "get"
                        override fun call(
                            cx: RhinoContext,
                            scope: Scriptable,
                            thisObj: Scriptable,
                            args: Array<Any?>,
                        ): Any? = jsValue(cx, scope, variables[RhinoContext.toString(args.firstOrNull())])
                    })
                    val result = cx.evaluateString(scope, prepared.source, "condition.js", 1, null)
                    RhinoContext.toBoolean(result)
                }
            }
            com.flowglass.engine.ConditionEvaluation(truthy)
        } catch (error: kotlinx.coroutines.CancellationException) {
            throw error
        } catch (error: InterruptedException) {
            throw error
        } catch (timeout: ScriptTimeoutException) {
            com.flowglass.engine.ConditionEvaluation(false, "${timeout.message}（上限 ${boundedTimeout} 秒）")
        } catch (timeout: QuickJsRuntime.QuickJsTimeoutException) {
            com.flowglass.engine.ConditionEvaluation(false, "${timeout.message}（上限 ${boundedTimeout} 秒）")
        } catch (memory: ScriptMemoryException) {
            com.flowglass.engine.ConditionEvaluation(false, memory.message ?: "脚本资源超过保护上限")
        } catch (memory: QuickJsRuntime.QuickJsLimitException) {
            com.flowglass.engine.ConditionEvaluation(false, memory.message ?: "脚本资源超过保护上限")
        } catch (error: EvaluatorException) {
            com.flowglass.engine.ConditionEvaluation(false, "脚本第 ${error.lineNumber} 行：${error.details()}")
        } catch (error: Throwable) {
            com.flowglass.engine.ConditionEvaluation(
                false,
                "脚本条件执行失败：${error.message?.take(300) ?: error.javaClass.simpleName}",
            )
        }
    }

    /** The timeout parameter is parsed by ParameterCodec before execution; this keeps the
     * action usable from direct tests and hand-edited documents. */
    private fun parseTimeout(parameter: String): Long {
        val raw = parameter.timeoutOrNull() ?: 10L
        return raw.coerceIn(1L, 60L)
    }

    private fun scriptOf(parameter: String): String {
        val text = parameter.trim()
        if (!text.startsWith("{")) return text
        return runCatching {
            kotlinx.serialization.json.Json.parseToJsonElement(text).let { element ->
                (element as? kotlinx.serialization.json.JsonObject)
                    ?.get("script")?.let { (it as? kotlinx.serialization.json.JsonPrimitive)?.content }
            }
        }.getOrNull() ?: text
    }

    private fun String.timeoutOrNull(): Long? {
        if (!trim().startsWith("{")) return null
        return runCatching {
            kotlinx.serialization.json.Json.parseToJsonElement(this).let { element ->
                (element as? kotlinx.serialization.json.JsonObject)
                    ?.get("timeout")?.let { (it as? kotlinx.serialization.json.JsonPrimitive)?.content?.toLongOrNull() }
            }
        }.getOrNull()
    }

    private fun installApi(
        cx: RhinoContext,
        scope: Scriptable,
        context: Context,
        cmd: Cmd,
        variables: ScriptVariableAccess?,
        prepared: PreparedLanguageScript,
        logs: StringBuilder,
        channelLines: AtomicInteger,
        deadline: Long,
    ) {
        val scriptable = scope as? ScriptableObject
        // Android Context is the entry point for public SDK services. Rhino's Java bridge also
        // exposes Packages.* / Java.type / reflection; this is intentionally unsandboxed.
        ScriptableObject.putProperty(scope, "context", RhinoContext.javaToJS(context, scope))
        for ((name, value) in prepared.bindings) {
            val source = prepared.bindingSources[name]
            // `{变量}` is a read-only view, but it must not be a snapshot: after set() the next
            // read in the same script sees the new value. Rhino getter slots give us that while
            // still rejecting assignment from script code.
            if (scriptable != null && source != null && variables != null) {
                val getter = ScriptableObject.LambdaGetterFunction { _ ->
                    jsValue(cx, scope, variables.read(source))
                }
                scriptable.defineProperty(cx, name, getter, ScriptableObject.READONLY)
            } else {
                ScriptableObject.putProperty(scope, name, jsValue(cx, scope, value))
                scriptable?.setAttributes(name, ScriptableObject.READONLY)
            }
        }
        fun put(name: String, fn: (Array<Any?>) -> Any?) {
            ScriptableObject.putProperty(scope, name, object : BaseFunction() {
                override fun getFunctionName(): String = name
                override fun call(cx: RhinoContext, scope: Scriptable, thisObj: Scriptable, args: Array<Any?>): Any? =
                    fn(args)
            })
        }

        put("log") { args ->
            val line = args.joinToString(" ") { RhinoContext.toString(it) }
            if (logs.length < MAX_LOG_CHARS) logs.append(line).append('\n')
            if (FlowLog.isChannelEnabled(DiagnosticChannel.SCRIPT) &&
                channelLines.incrementAndGet() <= MAX_SCRIPT_CHANNEL_LINES
            ) {
                FlowLog.script(
                    level = DiagnosticLevel.INFO,
                    tag = "JS",
                    message = "[${cmd.title}] $line",
                )
            }
            null
        }
        put("get") { args -> readVariable(cx, scope, variables, RhinoContext.toString(args.firstOrNull())) }
        put("set") { args ->
            val name = RhinoContext.toString(args.firstOrNull())
            val value = args.getOrNull(1)
            variables?.write(name, fromJsValue(value))
            value
        }
        put("toast") { args ->
            val text = RhinoContext.toString(args.firstOrNull()).take(500)
            Handler(Looper.getMainLooper()).post {
                Toast.makeText(context, text, Toast.LENGTH_SHORT).show()
            }
            null
        }
        put("notify") { args ->
            val title = RhinoContext.toString(args.firstOrNull()).ifBlank { cmd.title }.take(80)
            val text = RhinoContext.toString(args.getOrNull(1)).take(500)
            CommandNotifications.post(context, title, text)
            null
        }
        put("http") { args ->
            val method = RhinoContext.toString(args.firstOrNull()).uppercase()
            val url = RhinoContext.toString(args.getOrNull(1))
            val body = args.getOrNull(2)?.let { RhinoContext.toString(it) }
            http(method, url, body, deadline)
        }
        put("sleep") { args ->
            val millis = (args.firstOrNull()?.let { org.mozilla.javascript.ScriptRuntime.toNumber(it) } ?: 0.0)
                .toLong().coerceIn(0L, MAX_SLEEP_MS)
            val remaining = (deadline - System.nanoTime()) / 1_000_000L
            if (remaining <= 0) throw ScriptTimeoutException("脚本执行超时")
            Thread.sleep(millis.coerceAtMost(remaining))
            null
        }
    }

    private fun readVariable(
        cx: RhinoContext,
        scope: Scriptable,
        variables: ScriptVariableAccess?,
        name: String,
    ): Any? {
        if (variables == null) return null
        return jsValue(cx, scope, variables.read(name))
    }

    private fun jsValue(cx: RhinoContext, scope: Scriptable, value: Any?): Any? = when (value) {
        null -> null
        is Boolean, is String -> value
        is Double -> if (value == value.toLong().toDouble()) value.toLong() else value
        is Float -> if (value == value.toLong().toFloat()) value.toLong() else value
        is Number -> value
        is kotlinx.serialization.json.JsonNull -> null
        is kotlinx.serialization.json.JsonPrimitive -> when {
            value.isString -> value.content
            value.content == "true" -> true
            value.content == "false" -> false
            else -> value.content.toLongOrNull() ?: value.content
        }
        is kotlinx.serialization.json.JsonArray ->
            cx.newArray(scope, value.map { jsValue(cx, scope, it) }.toTypedArray())
        is List<*> -> cx.newArray(scope, value.map { jsValue(cx, scope, it) }.toTypedArray())
        is Array<*> -> cx.newArray(scope, value.map { jsValue(cx, scope, it) }.toTypedArray())
        else -> value.toString()
    }

    private fun fromJsValue(
        value: Any?,
        depth: Int = 0,
        seen: java.util.IdentityHashMap<Any, Boolean> = java.util.IdentityHashMap(),
    ): Any? = when (value) {
        is NativeArray -> {
            if (depth >= MAX_JS_ARRAY_DEPTH) {
                throw ScriptMemoryException("脚本数组嵌套过深（最多 $MAX_JS_ARRAY_DEPTH 层）")
            }
            val length = value.length
            if (length > MAX_JS_ARRAY_ELEMENTS) {
                throw ScriptMemoryException("脚本数组长度超过上限（最多 $MAX_JS_ARRAY_ELEMENTS 项）")
            }
            if (seen.put(value, true) != null) {
                throw ScriptMemoryException("脚本数组包含循环引用")
            }
            try {
                (0 until length.toInt()).map { fromJsValue(value.get(it, value), depth + 1, seen) }
            } finally {
                seen.remove(value)
            }
        }
        is Array<*> -> {
            if (depth >= MAX_JS_ARRAY_DEPTH) {
                throw ScriptMemoryException("脚本数组嵌套过深（最多 $MAX_JS_ARRAY_DEPTH 层）")
            }
            if (value.size > MAX_JS_ARRAY_ELEMENTS) {
                throw ScriptMemoryException("脚本数组长度超过上限（最多 $MAX_JS_ARRAY_ELEMENTS 项）")
            }
            if (seen.put(value, true) != null) {
                throw ScriptMemoryException("脚本数组包含循环引用")
            }
            try {
                value.map { fromJsValue(it, depth + 1, seen) }
            } finally {
                seen.remove(value)
            }
        }
        is Double -> if (value == value.toLong().toDouble()) value.toLong() else value
        is Float -> if (value == value.toLong().toFloat()) value.toLong() else value
        is CharSequence -> value.toString()
        else -> value
    }

    private const val MAX_JS_ARRAY_ELEMENTS = 10_000
    private const val MAX_JS_ARRAY_DEPTH = 16

    private fun http(method: String, rawUrl: String, body: String?, deadline: Long): String {
        require(method == "GET" || method == "POST") { "http 仅支持 GET / POST" }
        val url = try { URL(rawUrl) } catch (_: Exception) { throw IllegalArgumentException("http URL 无效") }
        require(url.protocol == "http" || url.protocol == "https") { "http 仅支持 http(s)" }
        require(url.host.isNotBlank()) { "http URL 缺少主机名" }
        val spec = HttpRequestSpec(method, url, if (method == "GET") null else body)
        // The script budget wins over the per-request cap: Rhino cannot observe instructions while
        // this blocking call runs, so the remaining script deadline has to bound the request itself.
        val remainingMs = (deadline - System.nanoTime()) / 1_000_000
        if (remainingMs <= 0) throw ScriptTimeoutException("脚本执行超时")
        val budget = remainingMs.coerceAtMost(8_000)
        val outcome = runBlocking { HttpTask.run(spec, timeoutMs = budget) }
        if (outcome.status != StepStatus.SUCCESS) {
            // Only the exact HTTP timeout sentinel may be re-attributed; a 4xx/5xx body can contain 超时 too.
            if (budget < 8_000 && outcome.detail == "HTTP 请求超时") throw ScriptTimeoutException("脚本执行超时")
            throw IllegalStateException(outcome.detail)
        }
        if (System.nanoTime() >= deadline) throw ScriptTimeoutException("脚本执行超时")
        return outcome.outputs["http.body"]?.toString().orEmpty()
    }

}

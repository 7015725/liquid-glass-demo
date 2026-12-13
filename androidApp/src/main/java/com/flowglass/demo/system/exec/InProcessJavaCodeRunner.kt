package com.flowglass.demo.system.exec

import android.content.Context
import bsh.EvalError
import bsh.Interpreter
import bsh.ParseException
import bsh.TargetError
import com.flowglass.demo.system.log.DiagnosticChannel
import com.flowglass.demo.system.log.DiagnosticLevel
import com.flowglass.demo.system.log.FlowLog
import com.flowglass.engine.ScriptVariableAccess
import java.io.ByteArrayOutputStream
import java.io.PrintStream

/**
 * Runs BeanShell inside the app process with the app's full privileges. No ClassShutter.
 * A script that never returns cannot be killed, so the timeout abandons the worker thread.
 */
internal class InProcessJavaCodeRunner(private val context: Context) : JavaCodeRunner {
    override fun run(request: JavaCodeRequest): JavaCodeResult {
        val logs = StringBuilder()
        val printed = JavaConsoleBuffer(MAX_CONSOLE_BYTES)
        val writes = linkedMapOf<String, Any?>()
        val startedAt = System.nanoTime()
        val deadline = startedAt + request.timeoutSeconds * 1_000_000_000L
        val host = JavaCodeHost(
            context, request.taskName, request.taskId,
            OverlayAccess(request.variables, writes), logs, deadline,
        )
        var value: Any? = null
        var failure: Throwable? = null

        JavaCodeCrashMarker.markRunning(context)
        ScriptCrashBreadcrumb.markEnter(context, "action.java_code", request.taskName, request.code.length)
        try {
            val worker = Thread({
                try {
                    val interpreter = Interpreter()
                    interpreter.setClassLoader(context.classLoader)
                    interpreter.setOut(PrintStream(printed, true, "UTF-8"))
                    interpreter.setErr(PrintStream(printed, true, "UTF-8"))
                    interpreter.set("context", context)
                    interpreter.set("host", host)
                    value = interpreter.eval(request.code)
                } catch (error: Throwable) {
                    failure = error
                }
            }, "flowglass-java-code")
            worker.isDaemon = true
            worker.start()
            try {
                worker.join(request.timeoutSeconds * 1000L)
            } catch (cancelled: InterruptedException) {
                worker.interrupt()
                throw cancelled
            }
            if (worker.isAlive) {
                // Do not read value/failure here: the worker may still be writing them. Abandon
                // the thread and report the deadline; the interrupt only helps cooperative code.
                worker.interrupt()
                return timeoutResult(request, writes, startedAt)
            }
            failure?.let {
                if (isTimeout(it)) return timeoutResult(request, writes, startedAt)
                if (FlowLog.isChannelEnabled(DiagnosticChannel.SCRIPT)) {
                    val (errConsole, _) = printed.readOutput()
                    val trimmed = errConsole.utf16Prefix(MAX_LOG_CHARS).trimEnd()
                    if (trimmed.isNotEmpty()) {
                        FlowLog.script(
                            level = DiagnosticLevel.INFO,
                            tag = "Java",
                            message = "[${request.taskName}] console: $trimmed",
                        )
                    }
                }
                return failureResult(request.taskName, it, writes, startedAt)
            }
        } finally {
            ScriptCrashBreadcrumb.markExit(context)
            JavaCodeCrashMarker.clear(context)
        }

        val text = value?.toString().orEmpty().utf16Prefix(MAX_RESULT_CHARS)
        val (console, discarded) = printed.readOutput()
        val stdout = console.utf16Prefix(MAX_LOG_CHARS).trimEnd()
        val logText = logs.toString().utf16Prefix(MAX_LOG_CHARS)
        if (FlowLog.isChannelEnabled(DiagnosticChannel.SCRIPT)) {
            if (stdout.isNotEmpty()) {
                FlowLog.script(
                    level = DiagnosticLevel.INFO,
                    tag = "Java",
                    message = "[${request.taskName}] console: $stdout",
                )
            }
            val durationMs = ((System.nanoTime() - startedAt) / 1_000_000L).coerceAtLeast(0L)
            val summary = if (text.isBlank()) "done (${durationMs}ms)" else "result (${durationMs}ms): $text"
            FlowLog.script(
                level = DiagnosticLevel.INFO,
                tag = "Java",
                message = "[${request.taskName}] $summary",
            )
        }
        val detail = buildString {
            if (stdout.isNotEmpty()) append(stdout).append('\n')
            if (logText.isNotBlank()) append(logText.trimEnd()).append('\n')
            append(if (text.isBlank()) "Java 代码执行完成" else "返回：$text")
        }
        val truncationNote = if (discarded || console.length > MAX_LOG_CHARS || stdout.length > MAX_DETAIL_CHARS) {
            "\n控制台输出已截断"
        } else ""
        return JavaCodeResult(
            StepStatus.SUCCESS,
            detail.utf16Prefix(MAX_DETAIL_CHARS - truncationNote.length).trimEnd() + truncationNote,
            mapOf("java.result" to text),
            snapshot(writes),
        )
    }

    // Budgets are in UTF-16 units: give up the last unit rather than split a pair or exceed it.
    private fun String.utf16Prefix(limit: Int): String {
        if (length <= limit) return this
        val end = if (limit > 0 && this[limit - 1].isHighSurrogate() && this[limit].isLowSurrogate()) {
            limit - 1
        } else limit
        return substring(0, end)
    }

    private fun timeoutResult(
        request: JavaCodeRequest,
        writes: MutableMap<String, Any?>,
        startedAt: Long,
    ): JavaCodeResult {
        val detail = "Java 代码执行超时（上限 ${request.timeoutSeconds} 秒）；已放弃等待，未响应的代码可能仍在后台运行，必要时请结束应用"
        if (FlowLog.isChannelEnabled(DiagnosticChannel.SCRIPT)) {
            val durationMs = ((System.nanoTime() - startedAt) / 1_000_000L).coerceAtLeast(0L)
            FlowLog.script(
                level = DiagnosticLevel.ERROR,
                tag = "Java",
                message = "[${request.taskName}] timeout (${durationMs}ms): $detail",
            )
        }
        return JavaCodeResult(
            StepStatus.FAILURE,
            detail,
            writes = snapshot(writes),
        )
    }

    private fun isTimeout(error: Throwable): Boolean {
        var current: Throwable? = error
        while (current != null) {
            if (current is InterruptedException) return true
            if (current.message.orEmpty().contains("Java 代码执行超时")) return true
            current = current.cause
        }
        return false
    }

    private fun failureResult(
        taskName: String,
        error: Throwable,
        writes: Map<String, Any?>,
        startedAt: Long,
    ): JavaCodeResult {
        val eval = findEvalError(error)
        val line = eval?.errorLineNumber ?: 0
        val rawMessage = (error as? TargetError)?.target?.message ?: eval?.message ?: error.message
        val cleaned = rawMessage
            ?.replace(INLINE_EVAL_PREFIX_REGEX, "")
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: error.javaClass.simpleName
        val syntaxHint = if (isJava14SyntaxError(error, eval, cleaned)) {
            "（提示：内置 BeanShell 解释器仅支持 Java 1.4 语法，请将泛型通配符 ?、钻石语法 <> 或 Lambda -> 改写为原始类型与匿名类）"
        } else ""
        val where = if (line > 0) "第 $line 行：" else ""
        val body = (cleaned + syntaxHint).utf16Prefix(500)
        val detail = "Java 代码$where$body"
        if (FlowLog.isChannelEnabled(DiagnosticChannel.SCRIPT)) {
            val durationMs = ((System.nanoTime() - startedAt) / 1_000_000L).coerceAtLeast(0L)
            // Unwrap BeanShell EvalError/TargetError so raw script source code is never dumped to logs.
            val loggedThrowable = when (error) {
                is TargetError -> error.target
                is EvalError -> null
                else -> error
            }
            FlowLog.script(
                level = DiagnosticLevel.ERROR,
                tag = "Java",
                message = "[$taskName] error (${durationMs}ms): $detail",
                throwable = loggedThrowable,
            )
        }
        return JavaCodeResult(StepStatus.FAILURE, detail, writes = writes)
    }

    private fun isJava14SyntaxError(error: Throwable, eval: EvalError?, message: String): Boolean {
        val isParse = error is ParseException || eval is ParseException ||
            message.contains("Encountered ", ignoreCase = false)
        if (!isParse) return false
        return JAVA5_SYNTAX_TOKEN_REGEX.containsMatchIn(message)
    }

    private fun findEvalError(error: Throwable): EvalError? {
        var current: Throwable? = error
        while (current != null) {
            if (current is EvalError) return current
            current = current.cause
        }
        return null
    }

    /** Reads fall through to the snapshot; writes stay in [writes] until the action finishes. */
    private class OverlayAccess(
        private val snapshot: Map<String, Any?>,
        private val writes: MutableMap<String, Any?>,
    ) : ScriptVariableAccess {
        override fun read(name: String): Any? = synchronized(writes) {
            if (writes.containsKey(name)) writes[name] else snapshot[name]
        }

        override fun write(name: String, value: Any?) {
            synchronized(writes) { writes[name] = value }
        }

        override fun names(): Set<String> = synchronized(writes) { snapshot.keys + writes.keys }
    }

    private fun snapshot(writes: Map<String, Any?>): Map<String, Any?> =
        synchronized(writes) { writes.toMap() }

    internal companion object {
        const val MAX_RESULT_CHARS = 256 * 1024
        const val MAX_LOG_CHARS = 64 * 1024
        const val MAX_CONSOLE_BYTES = MAX_LOG_CHARS * 4 // Leave room for multibyte UTF-8.
        const val MAX_DETAIL_CHARS = 16_000
        private val INLINE_EVAL_PREFIX_REGEX =
            Regex("""^In file:\s*inline evaluation of:\s*``.*?''\s*""", RegexOption.DOT_MATCHES_ALL)
        private val JAVA5_SYNTAX_TOKEN_REGEX =
            Regex("""Encountered\s+"(\?|<|>|<>|->|::|var|@)"""")
    }
}

/** Both interpreter streams share this fixed-size prefix buffer. */
internal class JavaConsoleBuffer(private val maxBytes: Int) : ByteArrayOutputStream(maxBytes) {
    var truncated = false
        private set

    @Synchronized
    override fun write(value: Int) {
        if (size() < maxBytes) super.write(value) else truncated = true
    }

    @Synchronized
    override fun write(bytes: ByteArray, offset: Int, length: Int) {
        if (offset < 0 || length < 0 || offset > bytes.size - length) throw IndexOutOfBoundsException()
        val retained = minOf(length, maxBytes - size())
        super.write(bytes, offset, retained)
        if (retained < length) truncated = true
    }

    @Synchronized
    fun readOutput(): Pair<String, Boolean> = toString("UTF-8") to truncated
}

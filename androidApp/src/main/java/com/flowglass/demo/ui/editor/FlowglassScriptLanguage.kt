package com.flowglass.demo.ui.editor

import android.content.Context
import android.os.Bundle
import com.flowglass.demo.ui.VariableOption
import com.flowglass.demo.ui.referenceName
import com.flowglass.demo.ui.templateReference
import com.flowglass.engine.VariableScope
import io.github.rosemoe.sora.lang.EmptyLanguage
import io.github.rosemoe.sora.lang.Language
import io.github.rosemoe.sora.lang.completion.CompletionItemKind
import io.github.rosemoe.sora.lang.completion.CompletionPublisher
import io.github.rosemoe.sora.lang.completion.SimpleCompletionItem
import io.github.rosemoe.sora.langs.textmate.TextMateLanguage
import io.github.rosemoe.sora.langs.textmate.registry.GrammarRegistry
import io.github.rosemoe.sora.langs.textmate.registry.ThemeRegistry
import io.github.rosemoe.sora.text.CharPosition
import io.github.rosemoe.sora.text.ContentReference
import org.eclipse.tm4e.core.grammar.IGrammar
import org.eclipse.tm4e.languageconfiguration.internal.model.LanguageConfiguration

internal data class ScriptCompletionEntry(
    val label: String,
    val description: String,
    val commitText: String,
    val kind: CompletionItemKind,
)

/**
 * TextMate-backed language for Flowglass script actions.
 *
 * Preserves Sora's TextMate syntax highlighting, bracket matching, smart indentation, and document
 * identifier collection, while layering Flowglass host APIs and live scoped rule/global variables
 * into the auto-completion popup.
 */
internal class FlowglassScriptLanguage private constructor(
    private val kind: ScriptLanguageKind,
    grammar: IGrammar,
    languageConfiguration: LanguageConfiguration?,
    grammarRegistry: GrammarRegistry,
    themeRegistry: ThemeRegistry,
    initialVariables: List<VariableOption>,
) : TextMateLanguage(grammar, languageConfiguration, grammarRegistry, themeRegistry, true) {

    @Volatile
    var variables: List<VariableOption> = initialVariables

    init {
        tabSize = kind.tabWidth
        useTab(false)
        setAutoCompleteEnabled(true)
        setCompleterKeywords(keywordsFor(kind))
    }

    override fun requireAutoComplete(
        content: ContentReference,
        position: CharPosition,
        publisher: CompletionPublisher,
        extraArguments: Bundle,
    ) {
        if (!isAutoCompleteEnabled) return

        val line = content.getLine(position.line)
        val col = position.column.coerceIn(0, line.length)
        val linePrefix = line.substring(0, col)
        val tokenPrefix = extractCompletionPrefix(kind, linePrefix)

        if (tokenPrefix.isNotEmpty()) {
            val matches = computeFlowglassCompletions(kind, tokenPrefix, variables)
            for (entry in matches) {
                val item = SimpleCompletionItem(
                    entry.label,
                    entry.description,
                    tokenPrefix.length,
                    entry.commitText,
                ).kind(entry.kind)
                publisher.addItem(item)
            }
        }

        // Keep TextMate's built-in keyword + document identifier completion intact.
        runCatching {
            super.requireAutoComplete(content, position, publisher, extraArguments)
        }
    }

    companion object {
        fun create(
            context: Context,
            kind: ScriptLanguageKind,
            variables: List<VariableOption>,
        ): Language {
            if (!SoraTextMateRegistry.ensureInitialized(context)) {
                return EmptyLanguage()
            }
            return runCatching {
                val grammarRegistry = GrammarRegistry.getInstance()
                val grammar = grammarRegistry.findGrammar(kind.scopeName)
                    ?: return EmptyLanguage()
                val config = grammarRegistry.findLanguageConfiguration(grammar.scopeName)
                FlowglassScriptLanguage(
                    kind = kind,
                    grammar = grammar,
                    languageConfiguration = config,
                    grammarRegistry = grammarRegistry,
                    themeRegistry = ThemeRegistry.getInstance(),
                    initialVariables = variables,
                )
            }.getOrElse { EmptyLanguage() }
        }

        internal fun extractCompletionPrefix(kind: ScriptLanguageKind, linePrefix: String): String {
            if (linePrefix.isEmpty()) return ""
            var i = linePrefix.length - 1
            while (i >= 0) {
                val ch = linePrefix[i]
                val allowed = ch.isLetterOrDigit() || ch == '_' || ch == '$' ||
                    (kind == ScriptLanguageKind.JAVA && ch == '.') ||
                    (kind != ScriptLanguageKind.JAVA && (ch == '{' || ch == '.'))
                if (!allowed) break
                i--
                if (ch == '{') break
            }
            return linePrefix.substring(i + 1)
        }

        internal fun computeFlowglassCompletions(
            kind: ScriptLanguageKind,
            prefix: String,
            variables: List<VariableOption>,
        ): List<ScriptCompletionEntry> {
            if (prefix.isEmpty()) return emptyList()
            val needle = prefix.lowercase()
            val out = mutableListOf<ScriptCompletionEntry>()
            val seen = mutableSetOf<String>()

            fun addIfMatches(entry: ScriptCompletionEntry) {
                val labelMatch = entry.label.lowercase().startsWith(needle)
                val commitMatch = entry.commitText.lowercase().startsWith(needle)
                if ((labelMatch || commitMatch) && seen.add(entry.commitText)) {
                    out += entry
                }
            }

            apiEntriesFor(kind).forEach(::addIfMatches)

            for (option in variables) {
                val scopeLabel = when (option.scope) {
                    VariableScope.ENV -> "系统环境"
                    VariableScope.LOCAL -> "局部"
                    VariableScope.GLOBAL -> "全局"
                    VariableScope.BUILTIN -> "内置"
                    VariableScope.OUTPUT -> "输出"
                }
                val entry = when (kind) {
                    ScriptLanguageKind.JAVA -> ScriptCompletionEntry(
                        label = "host.getVariable(\"${option.referenceName}\")",
                        description = "${scopeLabel}变量 · ${option.name}",
                        commitText = "host.getVariable(\"${option.referenceName}\")",
                        kind = CompletionItemKind.Variable,
                    )
                    else -> {
                        val token = option.templateReference()
                        ScriptCompletionEntry(
                            label = token,
                            description = "${scopeLabel}变量 · ${option.name}",
                            commitText = token,
                            kind = CompletionItemKind.Variable,
                        )
                    }
                }
                val varMatch = entry.label.lowercase().contains(needle) ||
                    option.name.lowercase().startsWith(needle.removePrefix("{"))
                if (varMatch && seen.add(entry.commitText)) {
                    out += entry
                }
            }
            return out
        }

        private fun apiEntriesFor(kind: ScriptLanguageKind): List<ScriptCompletionEntry> = when (kind) {
            ScriptLanguageKind.JAVASCRIPT -> JS_API_ENTRIES
            ScriptLanguageKind.JAVA -> JAVA_API_ENTRIES
            ScriptLanguageKind.SHELL -> SHELL_API_ENTRIES
        }

        private fun keywordsFor(kind: ScriptLanguageKind): Array<String> = when (kind) {
            ScriptLanguageKind.JAVASCRIPT -> JS_KEYWORDS
            ScriptLanguageKind.JAVA -> JAVA_KEYWORDS
            ScriptLanguageKind.SHELL -> SHELL_KEYWORDS
        }

        private val JS_API_ENTRIES = listOf(
            ScriptCompletionEntry("get(name)", "读取 Flowglass 变量", "get(\"\")", CompletionItemKind.Function),
            ScriptCompletionEntry("set(name, value)", "写入 Flowglass 变量", "set(\"\", )", CompletionItemKind.Function),
            ScriptCompletionEntry("log(text)", "写入执行日志", "log(\"\")", CompletionItemKind.Function),
            ScriptCompletionEntry("toast(text)", "显示 Toast 提示", "toast(\"\")", CompletionItemKind.Function),
            ScriptCompletionEntry("notify(title, text)", "发送系统通知", "notify(\"\", \"\")", CompletionItemKind.Function),
            ScriptCompletionEntry("http(method, url, body)", "发送 HTTP 请求", "http(\"GET\", \"\")", CompletionItemKind.Function),
            ScriptCompletionEntry("sleep(ms)", "休眠等待（≤5000ms）", "sleep(1000)", CompletionItemKind.Function),
            ScriptCompletionEntry("context", "Android 应用 Context", "context", CompletionItemKind.Variable),
            ScriptCompletionEntry("Packages", "访问 Java/Android 类", "Packages.", CompletionItemKind.Module),
            ScriptCompletionEntry("Java.type(className)", "加载指定 Java 类", "Java.type(\"\")", CompletionItemKind.Function),
        )

        private val JAVA_API_ENTRIES = listOf(
            ScriptCompletionEntry("context", "Android 应用 Context", "context", CompletionItemKind.Variable),
            ScriptCompletionEntry("host", "Flowglass 宿主桥接对象", "host.", CompletionItemKind.Variable),
            ScriptCompletionEntry("host.getVariable(name)", "读取变量", "host.getVariable(\"\")", CompletionItemKind.Method),
            ScriptCompletionEntry("host.setVariable(name, value)", "写入变量", "host.setVariable(\"\", )", CompletionItemKind.Method),
            ScriptCompletionEntry("host.clearVariable(name)", "清除变量", "host.clearVariable(\"\")", CompletionItemKind.Method),
            ScriptCompletionEntry("host.log(message)", "写入执行日志", "host.log(\"\")", CompletionItemKind.Method),
            ScriptCompletionEntry("host.showToast(text)", "显示 Toast 提示", "host.showToast(\"\")", CompletionItemKind.Method),
            ScriptCompletionEntry("host.notify(title, text)", "发送系统通知", "host.notify(\"\", \"\")", CompletionItemKind.Method),
            ScriptCompletionEntry("host.http(method, url, body)", "发送 HTTP 请求", "host.http(\"GET\", \"\", \"\")", CompletionItemKind.Method),
            ScriptCompletionEntry("host.sleep(millis)", "休眠等待（≤5000ms）", "host.sleep(1000)", CompletionItemKind.Method),
            ScriptCompletionEntry("host.getTaskName()", "当前动作名称", "host.getTaskName()", CompletionItemKind.Method),
            ScriptCompletionEntry("host.getTaskId()", "当前动作 ID", "host.getTaskId()", CompletionItemKind.Method),
        )

        private val SHELL_API_ENTRIES = listOf(
            ScriptCompletionEntry("pm list packages", "列出已安装应用包名", "pm list packages", CompletionItemKind.Snippet),
            ScriptCompletionEntry("am start -n", "启动指定 Activity", "am start -n ", CompletionItemKind.Snippet),
            ScriptCompletionEntry("settings get", "读取系统设置项", "settings get ", CompletionItemKind.Snippet),
            ScriptCompletionEntry("settings put", "写入系统设置项", "settings put ", CompletionItemKind.Snippet),
            ScriptCompletionEntry("dumpsys", "查询系统服务状态", "dumpsys ", CompletionItemKind.Function),
            ScriptCompletionEntry("input tap", "模拟点击坐标", "input tap ", CompletionItemKind.Snippet),
            ScriptCompletionEntry("input swipe", "模拟滑动手势", "input swipe ", CompletionItemKind.Snippet),
            ScriptCompletionEntry("input keyevent", "发送按键事件", "input keyevent ", CompletionItemKind.Snippet),
            ScriptCompletionEntry("getprop", "读取系统属性", "getprop ", CompletionItemKind.Function),
            ScriptCompletionEntry("setprop", "设置系统属性", "setprop ", CompletionItemKind.Function),
            ScriptCompletionEntry("cmd", "调用 Android cmd 服务", "cmd ", CompletionItemKind.Function),
            ScriptCompletionEntry("service call", "调用 Binder 服务", "service call ", CompletionItemKind.Snippet),
        )

        private val JS_KEYWORDS = arrayOf(
            "break", "case", "catch", "class", "const", "continue", "default", "delete",
            "do", "else", "false", "finally", "for", "function", "if", "in", "instanceof",
            "let", "new", "null", "of", "return", "switch", "this", "throw", "true", "try",
            "typeof", "undefined", "var", "void", "while", "JSON", "Math", "Date", "Array",
            "Object", "String", "Number", "Boolean", "RegExp", "Error", "parseInt", "parseFloat",
        )

        private val JAVA_KEYWORDS = arrayOf(
            "abstract", "boolean", "break", "byte", "case", "catch", "char", "class",
            "continue", "default", "do", "double", "else", "extends", "false", "final",
            "finally", "float", "for", "if", "implements", "import", "instanceof", "int",
            "interface", "long", "new", "null", "private", "protected", "public", "return",
            "short", "static", "super", "switch", "synchronized", "this", "throw", "throws",
            "true", "try", "var", "void", "while", "String", "Object", "Integer", "Long",
            "Double", "Boolean", "List", "ArrayList", "Map", "HashMap", "Set", "HashSet",
            "System", "Math", "Exception", "RuntimeException", "StringBuilder",
        )

        private val SHELL_KEYWORDS = arrayOf(
            "if", "then", "elif", "else", "fi", "for", "in", "do", "done", "while", "until",
            "case", "esac", "function", "local", "export", "readonly", "return", "exit",
            "break", "continue", "true", "false", "echo", "printf", "cat", "grep", "egrep",
            "sed", "awk", "cut", "tr", "head", "tail", "sort", "uniq", "wc", "find", "xargs",
            "chmod", "chown", "cp", "mv", "rm", "mkdir", "ls", "stat", "touch", "tee",
            "sleep", "kill", "pkill", "pidof", "ps", "id", "whoami", "pwd", "cd", "mount",
            "umount", "toybox", "sh", "su", "pm", "am", "cmd", "dumpsys", "settings",
            "input", "service", "getprop", "setprop", "logcat", "wm", "svc",
        )
    }
}

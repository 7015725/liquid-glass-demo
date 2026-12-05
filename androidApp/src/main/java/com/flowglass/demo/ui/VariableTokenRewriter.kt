package com.flowglass.demo.ui

import com.flowglass.engine.VariableName
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.mozilla.javascript.CompilerEnvirons
import org.mozilla.javascript.Context as RhinoContext
import org.mozilla.javascript.Parser as RhinoParser
import org.mozilla.javascript.Token as RhinoToken
import org.mozilla.javascript.ast.FunctionCall
import org.mozilla.javascript.ast.Name
import org.mozilla.javascript.ast.NewExpression
import org.mozilla.javascript.ast.ObjectProperty
import org.mozilla.javascript.ast.PropertyGet
import org.mozilla.javascript.ast.RegExpLiteral
import org.mozilla.javascript.ast.StringLiteral
import org.mozilla.javascript.ast.WithStatement

private val variableTokenScopes = setOf("rule", "global", "run", "event")

/** Edit only the meaning-bearing fields; don't reformat compact enums or touch unrelated values. */
internal fun renameSetVariableParameter(
    parameter: String,
    renameTarget: (String) -> String,
    resolve: (String) -> String?,
): String {
    fun renameValue(value: String) = rewriteVariableTokens(value, resolve)
    rewriteJsonStrings(parameter, mapOf("name" to renameTarget, "value" to ::renameValue))?.let { return it }
    val fields = parameter.split('|').toMutableList()
    if (fields.size != 3 && fields.size != 6) return parameter
    // Both legacy name|op|value and current name|type|value|op|scope|retain use these indices.
    fields[0] = renameTarget(fields[0])
    fields[2] = renameValue(fields[2])
    return fields.joinToString("|")
}

internal fun rewriteJsonStrings(parameter: String, fields: Map<String, (String) -> String>): String? {
    if (!parameter.trimStart().startsWith('{')) return null
    val json = runCatching { Json.parseToJsonElement(parameter) as? JsonObject }.getOrNull() ?: return null
    if (!json.containsKey(fields.keys.first())) return null
    var updated = json.toMap()
    for ((key, transform) in fields) {
        val value = (json[key] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: continue
        val next = transform(value)
        if (next != value) updated = updated + (key to JsonPrimitive(next))
    }
    return if (updated == json) parameter else JsonObject(updated).toString()
}

internal enum class RenameTokenMode { PLAIN, JAVASCRIPT, SHELL }
private enum class RenameJsState { CODE, SINGLE, DOUBLE, COMMENT, BLOCK_COMMENT, TEMPLATE }
private data class RenameHeredoc(val delimiter: String, val stripTabs: Boolean, val quoted: Boolean)
private val renameHeredoc = Regex("""<<(-)?[ \t]*(?:'([^'\n]+)'|"([^"\n]+)"|([^\s;|&()<>]+))""")
internal data class ScriptNameEdit(val start: Int, val end: Int, val source: String)
private val jsVariableApis = setOf("get", "set")
private val jsDynamicBindings = setOf("eval", "Function", "globalThis", "__parent__", "__proto__", "constructor", "Packages", "java", "context")

/** Syntax only: use Rhino's AST, never evaluate the script during a rename. */
internal fun rewriteJavaScriptVariableNames(
    source: String,
    resolve: (String) -> String?,
    rename: (String) -> String,
    onUnresolved: () -> Unit,
): String {
    fun parse(code: String) = runCatching {
        RhinoParser(CompilerEnvirons().apply { languageVersion = RhinoContext.VERSION_ES6 }).parse(code, "rename.js", 1)
    }.getOrNull()
    val root = if (source.length > 64 * 1024) null else parse(source) ?: parse(
        rewriteVariableTokens(source, resolve, RenameTokenMode.JAVASCRIPT, maskJavaScriptTokens = true),
    )
    if (root == null) {
        onUnresolved()
        return rewriteVariableTokens(source, resolve, RenameTokenMode.JAVASCRIPT)
    }
    val calls = mutableListOf<FunctionCall>()
    val shadowed = mutableSetOf<String>()
    val edits = mutableMapOf<Int, ScriptNameEdit>()
    var dynamic = false
    root.visit { node ->
        when (node) {
            is WithStatement -> dynamic = true
            is RegExpLiteral -> {
                val start = node.absolutePosition
                val end = start + node.length
                if (start >= 0 && end <= source.length) edits[start] = ScriptNameEdit(start, end, source.substring(start, end))
            }
            is Name -> {
                val parent = node.parent
                val direct = parent is FunctionCall && parent !is NewExpression &&
                    parent.target === node && !parent.isOptionalCall
                val property = (parent is PropertyGet && parent.property === node) ||
                    (parent is ObjectProperty && parent.key === node)
                if (node.identifier in jsDynamicBindings) dynamic = true
                if (node.identifier in jsVariableApis && !property) {
                    if (direct) calls += parent as FunctionCall else shadowed += node.identifier
                }
            }
        }
        if (node.type == RhinoToken.THIS) dynamic = true
        true
    }
    if (dynamic || shadowed.isNotEmpty()) onUnresolved()
    for (call in calls) {
        val name = (call.target as Name).identifier
        if (dynamic || name in shadowed) continue
        val literal = call.arguments.firstOrNull() as? StringLiteral
        if (literal == null) {
            onUnresolved()
            continue
        }
        val start = literal.absolutePosition
        val end = start + literal.length
        val quote = literal.quoteCharacter
        if (start < 0 || end > source.length || source.substring(start, end) != "$quote${literal.value}$quote") {
            onUnresolved() // Leave escapes and any position not mapped to the original text alone.
            continue
        }
        val next = rename(literal.value)
        if (next != literal.value) edits[start] = ScriptNameEdit(start, end, "$quote$next$quote")
    }
    return rewriteVariableTokens(source, resolve, RenameTokenMode.JAVASCRIPT, edits = edits)
}

private val javaVariableApis = setOf("getVariable", "setVariable", "clearVariable")
private val javaDynamicBindings = setOf("this", "super", "global", "eval", "source", "namespace", "bsh", "getClass")
private val scriptLineBreak = Regex("\r\n?|\n")

/** BeanShell's own lexer locates literals without treating comments or arbitrary strings as code. */
internal fun rewriteJavaHostVariableNames(
    source: String,
    rename: (String, Boolean) -> String,
    isUncertainRead: (String) -> Boolean,
    onUnresolved: () -> Unit,
): String {
    if (source.length > 64 * 1024 || "\\u" in source) {
        onUnresolved()
        return source
    }
    val tokens = runCatching {
        // A tab has an expanded column in JavaCharStream; lex equal-length spaces for offsets.
        val lexer = bsh.ParserTokenManager(bsh.JavaCharStream(source.replace('\t', ' ').reader()))
        generateSequence { lexer.nextToken }.takeWhile { it.kind != bsh.ParserConstants.EOF }
            .filterNot { it.kind == bsh.ParserConstants.FORMAL_COMMENT }.toList()
    }.getOrNull()
    if (tokens == null || tokens.any { it.image in javaDynamicBindings }) {
        onUnresolved()
        return source
    }
    val lines = listOf(0) + scriptLineBreak.findAll(source).map { it.range.last + 1 }.toList()
    val edits = mutableListOf<ScriptNameEdit>()
    for (i in tokens.indices) {
        if (tokens[i].image != "host") continue
        fun token(offset: Int) = tokens.getOrNull(i + offset)?.image
        if (token(-1) == "." || token(1) != "." || token(3) != "(") {
            onUnresolved() // `host` may be reassigned, shadowed or aliased.
            return source
        }
        val method = token(2)
        if (method !in javaVariableApis) continue
        val literal = tokens.getOrNull(i + 4)
        if (literal?.kind != bsh.ParserConstants.STRING_LITERAL ||
            token(5) != if (method == "setVariable") "," else ")") {
            onUnresolved()
            continue
        }
        val start = lines[literal.beginLine - 1] + literal.beginColumn - 1
        val end = start + literal.image.length
        val name = literal.image.removeSurrounding("\"")
        if ('\\' in name || start < 0 || end > source.length || source.substring(start, end) != literal.image) {
            onUnresolved()
            continue
        }
        val read = method == "getVariable"
        // BeanShell reads the exact key in its snapshot or staged writes. Only the writes are
        // cleaned by RunScopes after this action. Do not split a possibly paired staged read/write.
        if (read && isUncertainRead(name)) {
            onUnresolved()
            return source
        }
        val next = rename(name, read)
        if (next != name) edits += ScriptNameEdit(start, end, "\"$next\"")
    }
    return if (edits.isEmpty()) source else StringBuilder(source).apply {
        edits.asReversed().forEach { replace(it.start, it.end, it.source) }
    }.toString()
}

/** Find a token's closing brace without searching through arbitrary surrounding text. */
private fun variableNameEnd(text: String, start: Int): Int? {
    var end = start
    while (end < text.length) {
        val c = text[end]
        if (c == '}') break
        if (!c.isLetterOrDigit() && c != '_' && c != '-' && c != '.') return null
        end++
    }
    if (end == start || end == text.length) return null
    val name = text.substring(start, end)
    if (VariableName.isValid(name)) return end
    val dot = name.indexOf('.')
    return end.takeIf { dot > 0 && name.substring(0, dot) in variableTokenScopes &&
        VariableName.isValid(name.substring(dot + 1)) }
}

/**
 * Like the runtime scanners, only rename FlowGlass reads, leaving escaped and language-native
 * text in place. Unlike expansion this preserves the original spelling and all literal braces.
 */
internal fun rewriteVariableTokens(
    text: String,
    resolve: (String) -> String?,
    mode: RenameTokenMode = RenameTokenMode.PLAIN,
    maskJavaScriptTokens: Boolean = false,
    edits: Map<Int, ScriptNameEdit> = emptyMap(),
): String {
    if ('{' !in text && edits.isEmpty()) return text
    val out = StringBuilder(text.length)
    var index = 0
    var js = RenameJsState.CODE
    val expressions = ArrayDeque<Int>()
    var shellQuote: Char? = null
    var heredoc: RenameHeredoc? = null
    val shellQuotes = ArrayDeque<Char?>()
    var parenDepth = 0
    var backtick = false

    fun copy(count: Int) {
        val end = minOf(text.length, index + count)
        out.append(text, index, end)
        index = end
    }
    while (index < text.length) {
        val edit = edits[index]
        if (edit != null && js == RenameJsState.CODE) {
            out.append(edit.source)
            index = edit.end
            continue
        }
        val c = text[index]
        val next = text.getOrNull(index + 1)
        if (mode == RenameTokenMode.JAVASCRIPT) {
            when (js) {
                RenameJsState.SINGLE, RenameJsState.DOUBLE -> {
                    if (c == '\\') { copy(2); continue }
                    if (c == (if (js == RenameJsState.SINGLE) '\'' else '"')) js = RenameJsState.CODE
                    copy(1)
                    continue
                }
                RenameJsState.COMMENT -> {
                    if (c == '\n') js = RenameJsState.CODE
                    copy(1)
                    continue
                }
                RenameJsState.BLOCK_COMMENT -> {
                    if (c == '*' && next == '/') { js = RenameJsState.CODE; copy(2) } else copy(1)
                    continue
                }
                RenameJsState.TEMPLATE -> {
                    when {
                        c == '\\' -> copy(2)
                        c == '`' -> { js = RenameJsState.CODE; copy(1) }
                        c == '$' && next == '{' -> { expressions.addLast(1); js = RenameJsState.CODE; copy(2) }
                        else -> copy(1)
                    }
                    continue
                }
                RenameJsState.CODE -> when {
                    c == '/' && next == '/' -> { js = RenameJsState.COMMENT; copy(2); continue }
                    c == '/' && next == '*' -> { js = RenameJsState.BLOCK_COMMENT; copy(2); continue }
                    c == '\'' -> { js = RenameJsState.SINGLE; copy(1); continue }
                    c == '"' -> { js = RenameJsState.DOUBLE; copy(1); continue }
                    c == '`' -> { js = RenameJsState.TEMPLATE; copy(1); continue }
                    else -> Unit
                }
            }
        }
        if (c == '{' && next == '{') {
            val end = variableNameEnd(text, index + 2)
            if (end != null && text.getOrNull(end + 1) == '}') {
                copy(end + 2 - index)
                continue
            }
        }
        val start = when {
            c == '%' && next == '{' -> index + 2
            c == '{' && next != '{' && text.getOrNull(index - 1) != '$' -> index + 1
            else -> null
        }
        val end = start?.let { variableNameEnd(text, it) }
        if (start != null && end != null) {
            if (maskJavaScriptTokens) {
                out.append('x').append(" ".repeat(end - index))
                index = end + 1
                continue
            }
            val replacement = resolve(text.substring(start, end))
            if (replacement == null) copy(end + 1 - index)
            else { out.append(text, index, start).append(replacement).append('}'); index = end + 1 }
            continue
        }
        if (mode == RenameTokenMode.JAVASCRIPT && expressions.isNotEmpty()) {
            if (c == '{') expressions.addLast(expressions.removeLast() + 1)
            if (c == '}') {
                val depth = expressions.removeLast() - 1
                if (depth == 0) js = RenameJsState.TEMPLATE else expressions.addLast(depth)
            }
        }
        if (mode == RenameTokenMode.SHELL) {
            if (shellQuote == null && c == '<' && next == '<' &&
                (index == 0 || text[index - 1].isWhitespace() || text[index - 1] in ";|&()")) {
                val match = renameHeredoc.matchAt(text, index)
                if (match != null) {
                    val quoted = match.groups[2]?.value ?: match.groups[3]?.value
                    val delimiter = quoted ?: match.groups[4]?.value?.takeUnless { it.first() in "'\"" }
                    if (delimiter != null) {
                        heredoc = RenameHeredoc(delimiter, match.groups[1] != null, quoted != null)
                        copy(match.value.length)
                        continue
                    }
                }
            }
            val pending = heredoc
            if (shellQuote == null && c == '\n' && pending != null) {
                copy(1)
                while (index < text.length) {
                    val lineEnd = text.indexOf('\n', index).let { if (it < 0) text.length else it }
                    val line = text.substring(index, lineEnd)
                    if ((if (pending.stripTabs) line.trimStart('\t') else line) == pending.delimiter) {
                        copy(lineEnd + 1 - index)
                        break
                    }
                    if (pending.quoted) copy(lineEnd + 1 - index) else {
                        out.append(rewriteVariableTokens(line, resolve))
                        index = lineEnd
                        if (index < text.length) copy(1)
                    }
                }
                heredoc = null
                continue
            }
            if (shellQuote != '\'') {
                if (!backtick && c == '$' && next == '(') {
                    shellQuotes.addLast(shellQuote)
                    shellQuote = null
                    parenDepth++
                    copy(2)
                    continue
                }
                if (c == '`') {
                    if (backtick) shellQuote = shellQuotes.removeLast() else {
                        shellQuotes.addLast(shellQuote)
                        shellQuote = null
                    }
                    backtick = !backtick
                    copy(1)
                    continue
                }
                if (parenDepth > 0 && shellQuote == null) {
                    if (c == '(') parenDepth++
                    if (c == ')' && --parenDepth == 0) shellQuote = shellQuotes.removeLast()
                }
                if (c == '\\') { copy(2); continue }
            }
            if (c == shellQuote) shellQuote = null
            else if (shellQuote == null && c in "'\"") shellQuote = c
        }
        copy(1)
    }
    return out.toString()
}

package com.flowglass.engine

/**
 * Shared POSIX shell quote, command-substitution (`$(...)` / backticks), backslash-escape,
 * and heredoc state machine used by both runtime expansion ([ParamTemplate]) and editor
 * variable-rename scanning so the two scanners cannot drift apart.
 */
enum class ShellQuote { NONE, SINGLE, DOUBLE }

data class ShellHeredoc(
    val delimiter: String,
    val quoted: Boolean,
    val stripTabs: Boolean,
)

object ShellQuoteLexer {
    private class CmdFrame(
        val outerQuote: ShellQuote,
        val backtick: Boolean,
        var nestedParens: Int = 0,
    )

    private data class HeredocStart(val end: Int, val heredoc: ShellHeredoc)

    /**
     * Scans [text] from left to right while tracking shell quote state, nested `$(...)` and
     * backtick command substitutions, backslash escapes, and heredoc bodies.
     *
     * At every character index outside a heredoc body, [onToken] is invoked first with the
     * current `index`, active [ShellQuote], and output [StringBuilder]. Returning a non-null next
     * index marks `[index, nextIndex)` as handled by the caller; returning `null` lets the lexer
     * advance through shell syntax and copy characters to `out`.
     *
     * For each line inside an unquoted heredoc body, [onHeredocLine] is invoked with the line text
     * (without trailing newline) and `out`. Quoted heredoc lines are copied verbatim.
     */
    fun scan(
        text: String,
        onToken: (index: Int, quote: ShellQuote, out: StringBuilder) -> Int?,
        onHeredocLine: (line: String, out: StringBuilder) -> Unit,
    ): String {
        val out = StringBuilder(text.length)
        var index = 0
        var quote = ShellQuote.NONE
        val pendingHeredocs = ArrayDeque<ShellHeredoc>()
        val cmdStack = ArrayDeque<CmdFrame>()

        while (index < text.length) {
            val handledUntil = onToken(index, quote, out)
            if (handledUntil != null) {
                index = handledUntil
                continue
            }
            val char = text[index]
            if (quote == ShellQuote.NONE && char == '<' && index + 1 < text.length &&
                text[index + 1] == '<' && isHeredocPosition(text, index)
            ) {
                val heredoc = parseHeredoc(text, index)
                if (heredoc != null) {
                    out.append(text, index, heredoc.end)
                    pendingHeredocs.addLast(heredoc.heredoc)
                    index = heredoc.end
                    continue
                }
            }
            if (quote == ShellQuote.NONE && char == '\n' && pendingHeredocs.isNotEmpty()) {
                out.append('\n')
                index++
                while (pendingHeredocs.isNotEmpty() && index <= text.length) {
                    val heredoc = pendingHeredocs.removeFirst()
                    index = consumeHeredoc(text, index, heredoc, out, onHeredocLine)
                }
                continue
            }
            if (quote != ShellQuote.SINGLE && char == '\\') {
                if (index + 1 < text.length) {
                    out.append(char).append(text[index + 1])
                    index += 2
                } else {
                    out.append(char)
                    index++
                }
                continue
            }
            // `$(...)` and backticks open a fresh command context. A token inside is not
            // protected by surrounding double quotes for word-splitting purposes.
            val topFrame = cmdStack.lastOrNull()
            if (quote != ShellQuote.SINGLE) {
                if (topFrame?.backtick != true && char == '$' &&
                    index + 1 < text.length && text[index + 1] == '('
                ) {
                    cmdStack.addLast(CmdFrame(quote, backtick = false))
                    quote = ShellQuote.NONE
                    out.append("$(")
                    index += 2
                    continue
                }
                if (char == '`') {
                    if (topFrame?.backtick == true) {
                        quote = cmdStack.removeLast().outerQuote
                    } else {
                        cmdStack.addLast(CmdFrame(quote, backtick = true))
                        quote = ShellQuote.NONE
                    }
                    out.append(char)
                    index++
                    continue
                }
                if (topFrame != null && !topFrame.backtick && quote == ShellQuote.NONE) {
                    when (char) {
                        '(' -> {
                            topFrame.nestedParens++
                            out.append(char)
                            index++
                            continue
                        }
                        ')' -> {
                            if (topFrame.nestedParens > 0) {
                                topFrame.nestedParens--
                            } else {
                                quote = cmdStack.removeLast().outerQuote
                            }
                            out.append(char)
                            index++
                            continue
                        }
                    }
                }
            }
            when (quote) {
                ShellQuote.NONE -> when (char) {
                    '\'' -> quote = ShellQuote.SINGLE
                    '"' -> quote = ShellQuote.DOUBLE
                }
                ShellQuote.SINGLE -> if (char == '\'') quote = ShellQuote.NONE
                ShellQuote.DOUBLE -> if (char == '"') quote = ShellQuote.NONE
            }
            out.append(char)
            index++
        }
        return out.toString()
    }

    private fun consumeHeredoc(
        text: String,
        start: Int,
        heredoc: ShellHeredoc,
        out: StringBuilder,
        onHeredocLine: (line: String, out: StringBuilder) -> Unit,
    ): Int {
        var index = start
        while (index < text.length) {
            val newline = text.indexOf('\n', index)
            val lineEnd = if (newline < 0) text.length else newline
            val line = text.substring(index, lineEnd)
            val compared = if (heredoc.stripTabs) line.trimStart('\t') else line
            if (compared == heredoc.delimiter) {
                out.append(line)
                if (newline < 0) return text.length
                out.append('\n')
                return newline + 1
            }
            if (heredoc.quoted) {
                out.append(line)
            } else {
                onHeredocLine(line, out)
            }
            if (newline < 0) return text.length
            out.append('\n')
            index = newline + 1
        }
        return text.length
    }

    private fun isHeredocPosition(text: String, index: Int): Boolean {
        if (index == 0) return true
        val previous = text[index - 1]
        return previous.isWhitespace() || previous == ';' || previous == '|' ||
            previous == '&' || previous == '(' || previous == ')'
    }

    private fun parseHeredoc(text: String, start: Int): HeredocStart? {
        var index = start + 2
        var stripTabs = false
        if (index < text.length && text[index] == '-') {
            stripTabs = true
            index++
        }
        while (index < text.length && (text[index] == ' ' || text[index] == '\t')) index++
        if (index >= text.length) return null
        val quoted: Boolean
        val delimiter: String
        if (text[index] == '\'' || text[index] == '"') {
            val quoteChar = text[index++]
            val begin = index
            while (index < text.length && text[index] != quoteChar && text[index] != '\n') index++
            if (index >= text.length || text[index] != quoteChar) return null
            delimiter = text.substring(begin, index)
            quoted = true
            index++
        } else {
            val begin = index
            while (index < text.length && !text[index].isWhitespace() &&
                text[index] != ';' && text[index] != '|' && text[index] != '&' &&
                text[index] != '(' && text[index] != ')' && text[index] != '<' && text[index] != '>'
            ) {
                index++
            }
            if (index == begin) return null
            delimiter = text.substring(begin, index)
            quoted = false
        }
        if (delimiter.isEmpty()) return null
        return HeredocStart(index, ShellHeredoc(delimiter, quoted, stripTabs))
    }
}

package com.flowglass.demo.ui.editor

internal data class QuickSymbol(
    val label: String,
    val commitText: String = label,
)

internal enum class ScriptLanguageKind(
    val scopeName: String,
    val displayName: String,
    val parameterKey: String,
    val tabWidth: Int,
    val quickSymbols: List<QuickSymbol>,
) {
    SHELL(
        scopeName = "source.shell",
        displayName = "Shell",
        parameterKey = "command",
        tabWidth = 2,
        quickSymbols = listOf(
            QuickSymbol("Tab", "  "),
            QuickSymbol("\""),
            QuickSymbol("'"),
            QuickSymbol("$"),
            QuickSymbol("{"),
            QuickSymbol("}"),
            QuickSymbol("("),
            QuickSymbol(")"),
            QuickSymbol("|"),
            QuickSymbol("&"),
            QuickSymbol(">"),
            QuickSymbol("<"),
            QuickSymbol(";"),
            QuickSymbol("/"),
            QuickSymbol("-"),
            QuickSymbol("_"),
            QuickSymbol("="),
        ),
    ),
    JAVASCRIPT(
        scopeName = "source.js",
        displayName = "JavaScript",
        parameterKey = "script",
        tabWidth = 2,
        quickSymbols = listOf(
            QuickSymbol("Tab", "  "),
            QuickSymbol("{"),
            QuickSymbol("}"),
            QuickSymbol("("),
            QuickSymbol(")"),
            QuickSymbol("["),
            QuickSymbol("]"),
            QuickSymbol("\""),
            QuickSymbol("'"),
            QuickSymbol("`"),
            QuickSymbol(";"),
            QuickSymbol("."),
            QuickSymbol("="),
            QuickSymbol(":"),
            QuickSymbol(","),
            QuickSymbol("=>"),
            QuickSymbol("!"),
            QuickSymbol("$"),
        ),
    ),
    JAVA(
        scopeName = "source.java",
        displayName = "Java",
        parameterKey = "code",
        tabWidth = 4,
        quickSymbols = listOf(
            QuickSymbol("Tab", "    "),
            QuickSymbol("{"),
            QuickSymbol("}"),
            QuickSymbol("("),
            QuickSymbol(")"),
            QuickSymbol("["),
            QuickSymbol("]"),
            QuickSymbol("\""),
            QuickSymbol(";"),
            QuickSymbol("."),
            QuickSymbol("="),
            QuickSymbol(","),
            QuickSymbol(":"),
            QuickSymbol("<"),
            QuickSymbol(">"),
            QuickSymbol("+"),
            QuickSymbol("!"),
            QuickSymbol("&"),
        ),
    );

    companion object {
        fun fromTypeId(typeId: String?): ScriptLanguageKind = when (typeId) {
            "action.root_shell" -> SHELL
            "action.java_code" -> JAVA
            else -> JAVASCRIPT
        }
    }
}

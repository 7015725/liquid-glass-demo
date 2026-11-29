package com.flowglass.demo.xposed

/**
 * Renders `{变量名}` placeholders in an action's text with the trigger outputs the dispatcher
 * already resolved. Unknown placeholders are left untouched so a user can see what did not
 * resolve instead of getting a silently empty string.
 */
internal object SystemTemplate {

    private val token = Regex("""\{([^{}]{1,40})}""")

    fun render(template: String, values: Map<String, Any?>): String {
        if (template.isEmpty() || '{' !in template) return template
        return token.replace(template) { match ->
            val name = match.groupValues[1].trim()
            when (val value = values[name]) {
                null -> match.value
                is String -> value
                else -> value.toString()
            }
        }
    }
}

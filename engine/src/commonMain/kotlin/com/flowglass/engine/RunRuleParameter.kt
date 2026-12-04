package com.flowglass.engine

/** UI representation of a rule call. Only the final pipe separates the finite wait option;
 * every earlier character belongs to the target title. Canonical storage still uses two fields.
 * An unfinished row without an option is retained as a draft, not accepted by the codec. */
data class RunRuleParameter(val target: String, val waitOption: String?) {
    fun display(): String = if (waitOption == null) target else "$target|$waitOption"

    companion object {
        fun fromDisplay(text: String): RunRuleParameter {
            val split = text.lastIndexOf('|')
            return if (split < 0) RunRuleParameter(text, null)
            else RunRuleParameter(text.substring(0, split), text.substring(split + 1))
        }
    }
}

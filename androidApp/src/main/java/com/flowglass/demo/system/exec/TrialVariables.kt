package com.flowglass.demo.system.exec

import com.flowglass.demo.ui.VariableOption
import com.flowglass.engine.ScriptVariableAccess
import com.flowglass.engine.VariableScope
import com.flowglass.engine.VariableValues

/**
 * The variable snapshot an editor trial run sees: saved locals and globals, no outputs or
 * builtins (those only exist while a rule runs). Writes stay in this snapshot and are discarded with
 * the preview — a trial run must never persist anything.
 */
class TrialVariables private constructor(
    private val local: MutableMap<String, Any?>,
    private val global: MutableMap<String, Any?>,
) : ScriptVariableAccess {
    private val run = linkedMapOf<String, Any?>()

    override fun read(name: String): Any? = when {
        name.startsWith("env.") -> null
        name.startsWith("rule.") -> local[name.removePrefix("rule.")]
        name.startsWith("global.") -> global[name.removePrefix("global.")]
        name.startsWith("run.") -> run[name.removePrefix("run.")]
        else -> local[name] ?: global[name] ?: run[name]
    }

    override fun write(name: String, value: Any?) {
        if (name.startsWith("env.")) {
            throw IllegalArgumentException("系统环境变量「$name」只读，不能修改")
        }
        when {
            name.startsWith("rule.") -> local[name.removePrefix("rule.")] = value
            name.startsWith("global.") -> global[name.removePrefix("global.")] = value
            name.startsWith("run.") -> run[name.removePrefix("run.")] = value
            name in local -> local[name] = value
            name in global -> global[name] = value
            else -> run[name] = value
        }
    }

    // Java preview copies names + values into the BeanShell host; it needs the qualified keys too.
    override fun names(): Set<String> = forTemplate().keys

    /** Map shaped like the interpreter's run scope, including the explicit prefixes. */
    fun forTemplate(): Map<String, Any?> = buildMap {
        run.forEach { (name, value) -> put(name, value); put("run.$name", value) }
        global.forEach { (name, value) -> put(name, value); put("global.$name", value) }
        local.forEach { (name, value) -> put(name, value); put("rule.$name", value) }
    }

    companion object {
        fun from(options: List<VariableOption>): TrialVariables {
            val local = linkedMapOf<String, Any?>()
            val global = linkedMapOf<String, Any?>()
            for (option in options) {
                val scope = when (option.scope) {
                    VariableScope.LOCAL -> local
                    VariableScope.GLOBAL -> global
                    else -> continue
                }
                val value = runCatching { VariableValues.parse(option.value, option.type) }.getOrNull()
                    ?: continue
                scope[option.name] = value
            }
            return TrialVariables(local, global)
        }
    }
}

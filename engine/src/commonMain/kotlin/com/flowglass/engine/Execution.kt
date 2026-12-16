package com.flowglass.engine

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import com.flowglass.engine.log.NoopTraceSink
import com.flowglass.engine.log.TraceEvent
import com.flowglass.engine.log.TraceKind
import com.flowglass.engine.log.TraceLevel
import com.flowglass.engine.log.TraceRedaction
import com.flowglass.engine.log.TraceSink
import com.flowglass.engine.log.TraceStatus
import com.flowglass.engine.log.newTraceId
import com.flowglass.engine.log.toTraceStatus
import kotlin.coroutines.cancellation.CancellationException

@Serializable
enum class StepStatus { SUCCESS, FAILURE, SKIPPED }

@Serializable
data class StepResult(
    val componentType: String,
    val status: StepStatus,
    val detail: String,
    val durationMs: Long,
    /**
     * Position inside the task tree. Non-negative numbers index a sequence; a negative number
     * `-(branch + 1)` selects an if else-if/else branch before the following indices. The host
     * maps an executed step back to the node that produced it.
     */
    val path: List<Int> = emptyList(),
    /** Layer selected for this step; null for engine-internal/skipped steps and old logs. */
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val layer: ExecutionLayer? = null,
)

@Serializable
data class RunLog(
    val id: String,
    val ruleId: String,
    val ruleName: String,
    val reason: String,
    val startedAtEpochMs: Long,
    val durationMs: Long,
    val status: StepStatus,
    val detail: String,
    val steps: List<StepResult>,
)

data class RunContext(
    val rule: Rule,
    val reason: String,
    /** Correlation id for the whole rule run; actions/conditions reuse it. */
    val runId: String = newTraceId(),
    val variables: MutableMap<String, Any?> = linkedMapOf(),
    /** 当前正在执行的步骤下标（从 0 开始）；-1 表示未开始。 */
    var currentStep: Int = -1,
    /** 当前步骤在任务树中的路径，与 [StepResult.path] 同一套编码。 */
    var currentPath: List<Int> = emptyList(),
    /** Present only for hosts that allow the sandboxed script action to read/write variables. */
    var scriptVariables: ScriptVariableAccess? = null,
)

/** [outputs] maps stable output keys (for example `shell.stdout`) to their runtime values. */
data class ActionOutcome(
    val status: StepStatus,
    val detail: String,
    val outputs: Map<String, Any?> = emptyMap(),
    /** Layer used by the host; engine tests can omit it. */
    val layer: ExecutionLayer? = null,
)

interface Trigger {
    val meta: ComponentMeta
    fun start(emit: (Map<String, String>) -> Unit)
    fun stop()
}

fun interface Condition {
    suspend fun check(context: RunContext, component: RuleComponent): Boolean
}

fun interface Action {
    suspend fun run(context: RunContext, component: RuleComponent): ActionOutcome
}

fun interface Clock {
    fun nowEpochMs(): Long
}

/** The host must throw CancellationException when the current execution is cancelled. */
fun interface CancellationCheckpoint {
    suspend fun ensureActive()
}

/** Nested execution of another rule; implemented by the host, which owns the rule list. */
interface RuleCaller {
    /** `wait = true`: shares [budget] and runs inside the parent's coroutine scope. */
    suspend fun call(ruleId: String, depth: Int, budget: RunBudget, variables: Map<String, Any?>): ActionOutcome

    /** `wait = false`: starts an independent run; must not throw when the parent is cancelled. */
    fun launch(ruleId: String, depth: Int, variables: Map<String, Any?>): ActionOutcome
}

/** Persists rule/global variable changes when a run ends normally (success or failure). */
fun interface VariableSink {
    fun persist(rule: Map<String, Any?>, global: Map<String, Any?>)

    /** Metadata for variables created or type-changed by this run. */
    fun persistDefinitions(rule: List<VariableDefinition>, global: List<VariableDefinition>) {}

    /** Names of local / global variables deleted during this run. */
    fun persistDeletions(rule: Set<String>, global: Set<String>) {}

    companion object {
        val Noop = VariableSink { _, _ -> }
    }
}

/** Step counter shared by a run and its synchronous child runs. */
class RunBudget(val maxSteps: Int = 10_000) {
    var steps: Int = 0
        private set

    fun consume() {
        steps++
        if (steps > maxSteps) throw BudgetExceeded(maxSteps)
    }
}

class BudgetExceeded(val maxSteps: Int) : RuntimeException("超过单次运行 $maxSteps 步")

private class BreakSignal : RuntimeException()
private class StopSignal(val success: Boolean, val text: String) : RuntimeException()

private class SequenceOutcome(val status: StepStatus, val detail: String)

private const val LAST_DETAIL = "last"
private const val MAX_LOOP = 1000
private const val MAX_DEPTH = 5

/**
 * Scoped variable table.
 *
 * Bare `{名字}` resolves local -> global -> builtin -> output -> run.
 * `event.` / `rule.` / `global.` / `run.` prefixes opt into the corresponding scope.
 */
internal class RunScopes(
    rule: Rule,
    initial: Map<String, Any?>,
    globals: Map<String, Any?>,
    globalVariableMeta: Map<String, GlobalVariableMeta> = emptyMap(),
    initialOutputNames: Set<String> = emptySet(),
    private val environmentValues: () -> Map<String, Any?> = { emptyMap() },
) {
    val event: MutableMap<String, Any?> = linkedMapOf()
    val builtins: MutableMap<String, Any?> = linkedMapOf()
    val run: MutableMap<String, Any?> = linkedMapOf()
    /** Read-only instance outputs; the name is what parameters and conditions reference. */
    val outputs: MutableMap<String, Any?> = linkedMapOf()
    val outputNames: MutableSet<String> = linkedSetOf<String>().apply { addAll(initialOutputNames) }
    val ruleVars: MutableMap<String, Any?> = linkedMapOf()
    val global: MutableMap<String, Any?> = LinkedHashMap(globals)
    private val ruleDirty = linkedSetOf<String>()
    private val globalDirty = linkedSetOf<String>()
    private val ruleDeleted = linkedSetOf<String>()
    private val globalDeleted = linkedSetOf<String>()
    private val localMeta = rule.locals.associateBy { it.name }.toMutableMap()
    private val globalMeta = globalVariableMeta.toMutableMap()
    private val createdLocals = linkedMapOf<String, VariableDefinition>()
    private val createdGlobals = linkedMapOf<String, VariableDefinition>()
    /** Output names published by each component instance when it last completed. */
    private val publishedOutputNames = mutableMapOf<List<Int>, Set<String>>()

    init {
        for (local in rule.locals) {
            val type = VariableType.fromStorage(local.type) ?: throw IllegalArgumentException("未知变量类型：${local.type}")
            ruleVars[local.name] = VariableValues.fromJson(local.initial, type)
        }
        for ((key, value) in initial) {
            when {
                key.startsWith("env.") -> Unit
                key in outputNames -> outputs[key] = value
                key.startsWith("event.") -> event[key.removePrefix("event.")] = value
                BuiltInVariables.byName.containsKey(key) -> builtins[key] = value
                else -> run[key] = value
            }
        }
        for ((name, value) in globals) {
            val type = VariableType.fromStorage(globalMeta[name]?.type)
            if (value is kotlinx.serialization.json.JsonElement && type != null) {
                global[name] = VariableValues.fromJson(value, type)
            }
        }
    }

    fun flattened(): Map<String, Any?> {
        // Bare names resolve local -> global -> builtin -> output -> run, matching the
        // documented order. Later puts win; explicit prefixes stay unambiguous.
        val base = buildMap {
            putAll(run)
            run.forEach { (k, v) -> put("run.$k", v) }
            outputs.forEach { (k, v) -> put(k, v) }
            putAll(builtins)
            // Same projection the trigger host publishes before a run: globals then locals (shadowing),
            // each with its explicit `global.` / `rule.` alias.
            putAll(VariableScopes.persisted(global, ruleVars))
            event.forEach { (k, v) -> put("event.$k", v) }
        }
        // Environment values are lazy: a rule that never references `{env.*}` must not touch the
        // battery/WiFi/clipboard providers on every action; the first lookup snapshots the map.
        val snapshot = lazy(LazyThreadSafetyMode.NONE) { environmentValues() }
        return ScopedVariablesMap(
            base = base,
            environmentNames = EnvironmentVariables.all.map { it.name },
            environmentLookup = { name -> snapshot.value[name] },
        )
    }

    fun names(): Set<String> = flattened().keys

    fun ruleWrites(): Map<String, Any?> = ruleDirty
        .filterNot { localMeta[it]?.resetEachRun == true || createdLocals[it]?.resetEachRun == true }
        .associateWith { ruleVars[it] }

    fun globalWrites(): Map<String, Any?> = globalDirty.associateWith { global[it] }

    fun definitions(): Pair<List<VariableDefinition>, List<VariableDefinition>> =
        createdLocals.values.toList() to createdGlobals.values.toList()

    fun deletedVariables(): Pair<Set<String>, Set<String>> =
        ruleDeleted.toSet() to globalDeleted.toSet()

    /** Replaces one instance's whole output set, dropping names this completion did not produce. */
    fun replacePublishedOutputs(instance: List<Int>, names: Set<String>) {
        val previous = publishedOutputNames[instance].orEmpty()
        for (name in previous) if (name !in names) outputs.remove(name)
        publishedOutputNames[instance] = names
    }

    fun read(name: String): Any? {
        val trimmed = clean(name)
        return when {
            trimmed.startsWith("env.") -> environmentValues()[trimmed.removePrefix("env.")]
            trimmed.startsWith("global.") -> global[trimmed.removePrefix("global.")]
            trimmed.startsWith("rule.") -> ruleVars[trimmed.removePrefix("rule.")]
            trimmed.startsWith("run.") -> run[trimmed.removePrefix("run.")]
            trimmed.startsWith("event.") -> event[trimmed.removePrefix("event.")]
            else -> ruleVars[trimmed] ?: global[trimmed] ?: builtins[trimmed] ?: outputs[trimmed] ?: run[trimmed]
        }
    }

    fun isSecret(rawName: String): Boolean {
        val trimmed = clean(rawName)
        return when {
            trimmed.startsWith("env.") -> false
            trimmed.startsWith("global.") -> globalMeta[trimmed.removePrefix("global.")]?.secret == true
            trimmed.startsWith("rule.") -> localMeta[trimmed.removePrefix("rule.")]?.secret == true
            trimmed.startsWith("run.") || trimmed.startsWith("event.") -> false
            else -> localMeta[trimmed]?.secret == true ||
                (trimmed !in ruleVars && globalMeta[trimmed]?.secret == true)
        }
    }

    /** Current non-empty string values of all variables marked `secret = true`, longest first. */
    fun secretValues(): List<String> {
        val values = linkedSetOf<String>()
        for ((name, meta) in localMeta) {
            if (!meta.secret) continue
            val text = VariableValues.text(ruleVars[name])
            if (text.isNotEmpty()) values += text
        }
        for ((name, meta) in globalMeta) {
            if (!meta.secret) continue
            val text = VariableValues.text(global[name])
            if (text.isNotEmpty()) values += text
        }
        return values.sortedByDescending { it.length }
    }

    /**
     * SET_VAR resolves a bare name local -> global; absent names are created in [scope].
     * [retain] applies to a newly created local variable.
     */
    fun setNamed(
        rawName: String,
        rawValue: String,
        type: VariableType,
        op: String,
        scope: VariableScope,
        retain: Boolean,
    ): String {
        val trimmed = clean(rawName)
        require(trimmed.isNotEmpty()) { "变量名不能为空" }
        if (trimmed.startsWith("env.")) {
            throw IllegalArgumentException("系统环境变量「$trimmed」只读，不能修改")
        }
        if (trimmed.startsWith("event.")) {
            throw IllegalArgumentException("事件变量「$trimmed」只读，不能修改")
        }
        val isRunScope = trimmed.startsWith("run.")
        val prefix = when {
            trimmed.startsWith("global.") -> VariableScope.GLOBAL
            trimmed.startsWith("rule.") -> VariableScope.LOCAL
            else -> null
        }
        val key = when {
            prefix == VariableScope.GLOBAL -> trimmed.removePrefix("global.")
            prefix == VariableScope.LOCAL -> trimmed.removePrefix("rule.")
            isRunScope -> trimmed.removePrefix("run.")
            else -> trimmed
        }
        require(key.isNotEmpty()) { "变量名不能为空" }
        if (key in outputNames) throw IllegalArgumentException("输出变量「$key」只读，不能修改")
        if (prefix == null && !isRunScope && (key in builtins || BuiltInVariables.byName.containsKey(key))) {
            throw IllegalArgumentException("内置变量「$key」只读，不能修改")
        }
        if (isRunScope) {
            val existing = run.containsKey(key)
            val next = applyOperation(
                current = if (existing) run[key] else null,
                raw = rawValue,
                type = type,
                op = op,
                hasCurrent = existing,
            )
            run[key] = next
            return VariableValues.text(next)
        }

        val isLocal = when {
            prefix == VariableScope.LOCAL -> true
            prefix == VariableScope.GLOBAL -> false
            prefix == null && ruleVars.containsKey(key) -> true
            prefix == null && global.containsKey(key) -> false
            prefix == null && scope == VariableScope.LOCAL -> true
            else -> false
        }
        val target = if (isLocal) ruleVars else global
        val existing = target.containsKey(key)
        val nextType = type
        val next = applyOperation(
            current = if (existing) target[key] else null,
            raw = rawValue,
            type = nextType,
            op = op,
            hasCurrent = existing,
        )
        target[key] = next
        if (isLocal) {
            ruleDirty += key
            ruleDeleted.remove(key)
            val previous = localMeta[key]
            if (!existing || previous?.type != nextType.storageKey) {
                val reset = if (existing) previous?.resetEachRun ?: false else !retain
                localMeta[key] = LocalVariable(
                    name = key,
                    type = nextType.storageKey,
                    initial = VariableValues.toJson(next),
                    resetEachRun = reset,
                    note = previous?.note.orEmpty(),
                    secret = previous?.secret == true,
                )
                createdLocals[key] = VariableDefinition(key, VariableScope.LOCAL, nextType, reset, next)
            }
        } else {
            globalDirty += key
            globalDeleted.remove(key)
            // A script later in this same run must convert with the definition just created or
            // type-changed here, not with the startup snapshot.
            val previous = globalMeta[key]
            globalMeta[key] = GlobalVariableMeta(
                type = nextType.storageKey,
                note = previous?.note.orEmpty(),
                secret = previous?.secret == true,
            )
            createdGlobals[key] = VariableDefinition(key, VariableScope.GLOBAL, nextType, false, next)
        }
        return VariableValues.text(next)
    }

    fun deleteNamed(rawName: String, scopeHint: String): String {
        val trimmed = clean(rawName)
        require(trimmed.isNotEmpty()) { "变量名不能为空" }
        if (trimmed.startsWith("env.")) {
            throw IllegalArgumentException("系统环境变量「$trimmed」只读，不能删除")
        }
        val prefix = when {
            trimmed.startsWith("global.") -> "global"
            trimmed.startsWith("rule.") -> "local"
            trimmed.startsWith("run.") -> "run"
            trimmed.startsWith("event.") -> throw IllegalArgumentException("事件变量「$trimmed」只读，不能删除")
            else -> null
        }
        val key = when (prefix) {
            "global" -> trimmed.removePrefix("global.")
            "local" -> trimmed.removePrefix("rule.")
            "run" -> trimmed.removePrefix("run.")
            else -> trimmed
        }
        require(key.isNotEmpty()) { "变量名不能为空" }
        if (key in outputNames) throw IllegalArgumentException("输出变量「$key」只读，不能删除")
        if (prefix == null && (key in builtins || BuiltInVariables.byName.containsKey(key))) {
            throw IllegalArgumentException("内置变量「$key」只读，不能删除")
        }
        fun removeLocal(): Boolean {
            val existed = ruleVars.containsKey(key) || localMeta.containsKey(key)
            ruleVars.remove(key)
            localMeta.remove(key)
            ruleDirty.remove(key)
            createdLocals.remove(key)
            if (existed) ruleDeleted += key
            return existed
        }
        fun removeGlobal(): Boolean {
            val existed = global.containsKey(key) || globalMeta.containsKey(key)
            global.remove(key)
            globalMeta.remove(key)
            globalDirty.remove(key)
            createdGlobals.remove(key)
            if (existed) globalDeleted += key
            return existed
        }
        val deleted = when (prefix ?: scopeHint) {
            "local" -> removeLocal()
            "global" -> removeGlobal()
            "run" -> run.remove(key) != null
            else -> when {
                ruleVars.containsKey(key) || localMeta.containsKey(key) -> removeLocal()
                global.containsKey(key) || globalMeta.containsKey(key) -> removeGlobal()
                run.containsKey(key) -> run.remove(key) != null
                else -> false
            }
        }
        return if (deleted) "已删除变量 $key" else "变量 $key 不存在，已忽略"
    }

    /** Script `set(name, value)`: an existing variable keeps its declared type. */
    fun writeScript(name: String, value: Any?): Any? {
        val trimmed = clean(name)
        require(trimmed.isNotEmpty()) { "变量名不能为空" }
        if (trimmed.startsWith("env.")) {
            throw IllegalArgumentException("系统环境变量「$trimmed」只读，不能修改")
        }
        val bare = trimmed.substringAfter('.', trimmed)
        if (bare in outputNames) throw IllegalArgumentException("输出变量「$bare」只读，不能修改")
        if (trimmed.startsWith("global.")) {
            val key = trimmed.removePrefix("global.")
            require(key.isNotEmpty()) { "变量名不能为空" }
            if (key in outputNames) throw IllegalArgumentException("输出变量「$key」只读，不能修改")
            val type = VariableType.fromStorage(globalMeta[key]?.type) ?: VariableValues.inferType(value)
            val converted = VariableValues.fromScript(value, type)
            global[key] = converted
            globalDirty += key
            globalDeleted.remove(key)
            val previous = globalMeta[key]
            globalMeta[key] = GlobalVariableMeta(
                type = type.storageKey,
                note = previous?.note.orEmpty(),
                secret = previous?.secret == true,
            )
            createdGlobals[key] = VariableDefinition(key, VariableScope.GLOBAL, type, false, converted)
            return converted
        }
        if (trimmed.startsWith("rule.")) {
            val key = trimmed.removePrefix("rule.")
            require(key.isNotEmpty()) { "变量名不能为空" }
            return writeLocalScript(key, value)
        }
        if (trimmed.startsWith("run.")) {
            val key = trimmed.removePrefix("run.")
            require(key.isNotEmpty()) { "变量名不能为空" }
            run[key] = value
            return value
        }
        if (trimmed.startsWith("event.")) throw IllegalArgumentException("事件变量「$trimmed」只读，不能修改")
        if (trimmed in outputNames) throw IllegalArgumentException("输出变量「$trimmed」只读，不能修改")
        if (trimmed in builtins || BuiltInVariables.byName.containsKey(trimmed)) {
            throw IllegalArgumentException("内置变量「$trimmed」只读，不能修改")
        }
        if (ruleVars.containsKey(trimmed)) return writeLocalScript(trimmed, value)
        if (global.containsKey(trimmed)) {
            val type = VariableType.fromStorage(globalMeta[trimmed]?.type) ?: VariableValues.inferType(value)
            val converted = VariableValues.fromScript(value, type)
            global[trimmed] = converted
            globalDirty += trimmed
            globalDeleted.remove(trimmed)
            val previous = globalMeta[trimmed]
            globalMeta[trimmed] = GlobalVariableMeta(
                type = type.storageKey,
                note = previous?.note.orEmpty(),
                secret = previous?.secret == true,
            )
            createdGlobals[trimmed] = VariableDefinition(trimmed, VariableScope.GLOBAL, type, false, converted)
            return converted
        }
        return writeLocalScript(trimmed, value, create = true)
    }

    private fun writeLocalScript(key: String, value: Any?, create: Boolean = false): Any? {
        val type = VariableType.fromStorage(localMeta[key]?.type) ?: VariableValues.inferType(value)
        val converted = VariableValues.fromScript(value, type)
        ruleVars[key] = converted
        ruleDirty += key
        ruleDeleted.remove(key)
        if (create && !localMeta.containsKey(key)) {
            localMeta[key] = LocalVariable(
                name = key,
                type = type.storageKey,
                initial = VariableValues.toJson(converted),
                resetEachRun = true,
            )
            createdLocals[key] = VariableDefinition(key, VariableScope.LOCAL, type, true, converted)
        }
        return converted
    }

    private fun clean(raw: String): String {
        val trimmed = raw.trim()
        return if (trimmed.startsWith("{") && trimmed.endsWith("}")) trimmed.substring(1, trimmed.length - 1) else trimmed
    }

    private fun applyOperation(current: Any?, raw: String, type: VariableType, op: String, hasCurrent: Boolean): Any {
        if (type != VariableType.INT && op != "set") {
            throw IllegalArgumentException("只有整数类型支持加、减、乘、除")
        }
        if (op == "set") return VariableValues.parse(raw, type)
        if (!hasCurrent) throw IllegalArgumentException("变量还不存在，不能做运算")
        val left = VariableValues.parseInt(current)
        val right = VariableValues.parseInt(raw)
        if (op == "div" && right == 0L) throw IllegalArgumentException("不能除以 0")
        return when (op) {
            "add" -> left + right
            "sub" -> left - right
            "mul" -> left * right
            "div" -> left / right
            else -> throw IllegalArgumentException("未知运算：$op")
        }
    }

}

/** Map view with lazily-read `env.` entries appended to the regular scoped value table. */
private class ScopedVariablesMap(
    private val base: Map<String, Any?>,
    private val environmentNames: List<String>,
    private val environmentLookup: (String) -> Any?,
) : Map<String, Any?> {
    private val environmentKeys: List<String> = environmentNames.map { "env.$it" }

    override val size: Int
        get() = base.size + environmentKeys.count { it !in base }
    override val keys: Set<String>
        get() = base.keys + environmentKeys
    override val values: Collection<Any?>
        get() = entries.map { it.value }
    override val entries: Set<Map.Entry<String, Any?>>
        get() = keys.mapTo(linkedSetOf()) { entryKey ->
            object : Map.Entry<String, Any?> {
                override val key: String = entryKey
                override val value: Any? get() = get(entryKey)
            }
        }

    override fun containsKey(key: String): Boolean =
        base.containsKey(key) || key in environmentKeys
    override fun containsValue(value: Any?): Boolean = entries.any { it.value == value }
    override fun isEmpty(): Boolean = base.isEmpty() && environmentKeys.isEmpty()
    override fun get(key: String): Any? = when {
        base.containsKey(key) -> base[key]
        key in environmentKeys -> environmentLookup(key.removePrefix("env."))
        else -> null
    }
}

class RuleExecutor(
    private val registry: ComponentRegistry,
    private val actions: Map<String, Action>,
    private val cancellationCheckpoint: CancellationCheckpoint,
    private val clock: Clock = Clock { System.currentTimeMillis() },
    private val caller: RuleCaller? = null,
    private val sink: VariableSink = VariableSink.Noop,
    private val maxSteps: Int = 10_000,
    private val environment: ConditionEnvironment? = null,
    /** Host-selected layer for conditions; null lets the environment choose its normal path. */
    private val conditionLayerSelector: ((ComponentMeta) -> ExecutionLayer?)? = null,
    /** Type metadata for globals; values alone cannot tell an empty list from empty text. */
    private val globalVariableMeta: Map<String, GlobalVariableMeta> = emptyMap(),
    /**
     * Wait poll. The host injects a cancellable `delay`; `Thread.sleep` stays as the fallback for
     * pure-JVM hosts so a long wait never blocks a coroutine dispatcher on Android.
     */
    private val sleeper: suspend (Long) -> Unit = { Thread.sleep(it) },
    private val trace: TraceSink = NoopTraceSink,
    private val traceId: String = newTraceId(),
    private val parentSpanId: String? = null,
    /** Optional parallel runner injected by coroutine-capable hosts; defaults to sequential. */
    private val parallelRunner: (suspend (List<suspend () -> Unit>) -> Unit)? = null,
) {
    suspend fun run(
        rule: Rule,
        reason: String,
        initialVariables: Map<String, Any?> = emptyMap(),
        globals: Map<String, Any?> = emptyMap(),
        budget: RunBudget = RunBudget(maxSteps),
        startDepth: Int = 0,
        initialReadOnlyNames: Set<String> = emptySet(),
    ): RunLog {
        cancellationCheckpoint.ensureActive()
        val start = clock.nowEpochMs()
        val runId = newTraceId()
        val monotonicStart = kotlin.time.TimeSource.Monotonic.markNow()
        val steps = mutableListOf<StepResult>()
        // Normalise output bindings before the first step so a hand-edited or pre-migration
        // rule still gets unique, read-only names.
        val normalized = OutputCatalog.normalizeRule(rule, registry)
        val context = RunContext(normalized, reason, runId)
        val outputNames = readOnlyOutputNames(normalized) + initialReadOnlyNames
        val environmentSource = environment ?: DefaultEnvironment
        val scopes = RunScopes(
            normalized,
            initialVariables,
            globals,
            globalVariableMeta,
            outputNames,
            environmentValues = { EnvironmentVariables.read(clock.nowEpochMs(), environmentSource) },
        )
        context.scriptVariables = object : ScriptVariableAccess {
            override fun read(name: String): Any? = scopes.read(name)
            override fun write(name: String, value: Any?) {
                scopes.writeScript(name, value)
            }
            override fun names(): Set<String> = scopes.names()
        }
        trace.record(
            TraceEvent(
                traceId = traceId,
                spanId = runId,
                parentSpanId = parentSpanId,
                runId = runId,
                atEpochMs = start,
                kind = TraceKind.RUN,
                status = TraceStatus.STARTED,
                ruleId = normalized.id,
                ruleName = normalized.name,
                message = "开始执行",
                detail = reason,
            ),
        )
        var budgetExceeded: BudgetExceeded? = null
        var stopped: StopSignal? = null

        try {
            if (normalized.actionMode == ActionExecutionMode.PARALLEL &&
                parallelRunner != null &&
                normalized.actions.size > 1
            ) {
                execParallel(normalized.actions, emptyList(), startDepth, context, scopes, budget, steps)
            } else {
                execSequence(normalized.actions, emptyList(), startDepth, context, scopes, budget, steps)
            }
        } catch (stop: StopSignal) {
            stopped = stop
        } catch (broken: BreakSignal) {
            // Only loops catch BreakSignal; at the root it means a hand-edited or called rule.
            steps += StepResult("block.break", StepStatus.FAILURE, "跳出循环必须放在循环里", 0, emptyList())
        } catch (exceeded: BudgetExceeded) {
            budgetExceeded = exceeded
        } catch (cancelled: CancellationException) {
            trace.record(
                TraceEvent(
                    traceId = traceId,
                    spanId = runId,
                    parentSpanId = parentSpanId,
                    runId = runId,
                    atEpochMs = clock.nowEpochMs(),
                    kind = TraceKind.RUN,
                    status = TraceStatus.CANCELLED,
                    level = TraceLevel.WARN,
                    ruleId = normalized.id,
                    ruleName = normalized.name,
                    message = "执行已取消",
                ),
            )
            // A manual stop must not persist half-finished variables or fabricate a result.
            throw cancelled
        } catch (failure: Throwable) {
            trace.record(
                TraceEvent(
                    traceId = traceId,
                    spanId = runId,
                    parentSpanId = parentSpanId,
                    runId = runId,
                    atEpochMs = clock.nowEpochMs(),
                    kind = TraceKind.RUN,
                    status = TraceStatus.FAILURE,
                    level = TraceLevel.ERROR,
                    ruleId = normalized.id,
                    ruleName = normalized.name,
                    message = "执行异常",
                    errorCode = "run_exception",
                    errorStack = failure.stackTraceToString().take(16_384),
                ),
            )
            throw failure
        }

        val failed = steps.firstOrNull { it.status == StepStatus.FAILURE }
        val status = when {
            budgetExceeded != null -> StepStatus.FAILURE
            stopped != null && !stopped.success -> StepStatus.FAILURE
            failed != null -> StepStatus.FAILURE
            steps.isEmpty() || steps.all { it.status == StepStatus.SKIPPED } ->
                if (stopped?.success == true) StepStatus.SUCCESS else StepStatus.SKIPPED
            else -> StepStatus.SUCCESS
        }
        val detail = when {
            budgetExceeded != null -> "超过单次运行 ${budgetExceeded.maxSteps} 步"
            stopped != null && stopped.text.isNotBlank() -> stopped.text
            stopped != null && !stopped.success -> "任务按失败结束"
            failed != null -> failed.detail
            else -> steps.joinToString("；") { it.detail }.ifEmpty { "没有可执行动作" }
                .let { if (it.length <= 4_000) it else it.take(4_000) + "…" }
        }
        val elapsed = java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(
            monotonicStart.elapsedNow().inWholeNanoseconds.coerceAtLeast(0),
        )
        val finishedAt = maxOf(clock.nowEpochMs(), start)
        trace.record(
            TraceEvent(
                traceId = traceId,
                spanId = runId,
                parentSpanId = parentSpanId,
                runId = runId,
                atEpochMs = finishedAt,
                kind = TraceKind.RUN,
                status = status.toTraceStatus(),
                level = if (status == StepStatus.FAILURE) TraceLevel.ERROR else TraceLevel.INFO,
                ruleId = normalized.id,
                ruleName = normalized.name,
                message = "执行结束",
                detail = detail,
                durationMs = elapsed,
            ),
        )
        // Success and failure both persist variables; cancellation already returned above.
        sink.persist(scopes.ruleWrites(), scopes.globalWrites())
        val (ruleDefinitions, globalDefinitions) = scopes.definitions()
        sink.persistDefinitions(ruleDefinitions, globalDefinitions)
        val (deletedRule, deletedGlobal) = scopes.deletedVariables()
        if (deletedRule.isNotEmpty() || deletedGlobal.isNotEmpty()) {
            sink.persistDeletions(deletedRule, deletedGlobal)
        }
        return RunLog(
            id = runId,
            ruleId = rule.id,
            ruleName = rule.name,
            reason = reason,
            startedAtEpochMs = start,
            durationMs = elapsed,
            status = status,
            detail = detail,
            steps = steps,
        )
    }

    private suspend fun execParallel(
        nodes: List<RuleComponent>,
        path: List<Int>,
        depth: Int,
        context: RunContext,
        scopes: RunScopes,
        budget: RunBudget,
        steps: MutableList<StepResult>,
    ): SequenceOutcome {
        val perBranchSteps = Array(nodes.size) { mutableListOf<StepResult>() }
        val outcomes = arrayOfNulls<SequenceOutcome>(nodes.size)
        val tasks: List<suspend () -> Unit> = nodes.mapIndexed { index, node ->
            suspend {
                budget.consume()
                cancellationCheckpoint.ensureActive()
                if (!node.enabled) {
                    perBranchSteps[index] += StepResult(node.type, StepStatus.SKIPPED, "动作已停用，已跳过", 0, path + index)
                    outcomes[index] = SequenceOutcome(StepStatus.SKIPPED, "")
                } else {
                    outcomes[index] = execNode(node, path + index, depth, context, scopes, budget, perBranchSteps[index])
                }
            }
        }
        try {
            parallelRunner?.invoke(tasks) ?: tasks.forEach { it() }
        } finally {
            for (branchSteps in perBranchSteps) {
                steps += branchSteps
            }
        }
        val firstFailure = outcomes.firstOrNull { it?.status == StepStatus.FAILURE }
        return firstFailure ?: SequenceOutcome(StepStatus.SUCCESS, "")
    }

    private suspend fun execSequence(
        nodes: List<RuleComponent>,
        path: List<Int>,
        depth: Int,
        context: RunContext,
        scopes: RunScopes,
        budget: RunBudget,
        steps: MutableList<StepResult>,
    ): SequenceOutcome {
        for ((index, node) in nodes.withIndex()) {
            budget.consume()
            cancellationCheckpoint.ensureActive()
            if (!node.enabled) {
                steps += StepResult(node.type, StepStatus.SKIPPED, "动作已停用，已跳过", 0, path + index)
                continue
            }
            val outcome = execNode(node, path + index, depth, context, scopes, budget, steps)
            if (outcome.status == StepStatus.FAILURE && node.onError != OnError.CONTINUE) {
                for (rest in index + 1 until nodes.size) {
                    steps += StepResult(nodes[rest].type, StepStatus.SKIPPED, "前序动作失败，未执行", 0, path + rest)
                }
                return outcome
            }
        }
        return SequenceOutcome(StepStatus.SUCCESS, "")
    }

    private suspend fun execNode(
        node: RuleComponent,
        path: List<Int>,
        depth: Int,
        context: RunContext,
        scopes: RunScopes,
        budget: RunBudget,
        steps: MutableList<StepResult>,
    ): SequenceOutcome {
        val meta = registry.find(node.type)
        if (meta == null || meta.kind != ComponentKind.ACTION) {
            // A missing implementation is a configuration error, not a benign skip. Keeping it
            // SKIPPED made a run with only unknown actions look successful.
            val detail = when {
                node.type == "legacy.unknown" -> "旧版动作尚未迁移，请重新编辑"
                meta == null -> "动作类型未注册：${node.type}"
                else -> "组件类型不是动作：${node.type}"
            }
            steps += StepResult(node.type, StepStatus.FAILURE, detail, 0, path)
            return SequenceOutcome(StepStatus.FAILURE, detail)
        }
        context.currentPath = path
        val started = kotlin.time.TimeSource.Monotonic.markNow()
        fun record(status: StepStatus, detail: String, extraOutputs: Map<String, Any?> = emptyMap()) {
            val ms = java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(started.elapsedNow().inWholeNanoseconds.coerceAtLeast(0))
            // A growing variable (e.g. 10k appends) must not turn one step detail into megabytes.
            val text = if (detail.length <= 200) detail else detail.take(200) + "…"
            steps += StepResult(node.type, status, text, ms, path)
            // Flow blocks complete here, after their children: publish the same "previous result"
            // pair as a plain action so a following step sees this block's summary.
            scopes.run[LAST_DETAIL] = detail
            scopes.builtins["上一步结果"] = detail
            publishOutputs(node, meta, text, extraOutputs, scopes, path)
        }
        val block = meta.block ?: return runPlainStep(node, meta, path, context, scopes, steps)

        return when (block) {
            BlockKind.IF -> runIf(node, path, depth, context, scopes, budget, steps) { s, d -> record(s, d) }
            BlockKind.LOOP -> runLoop(node, path, depth, context, scopes, budget, steps) { s, d -> record(s, d) }
            BlockKind.WAIT -> runWait(node, context, scopes) { s, d -> record(s, d) }
            BlockKind.BREAK -> throw BreakSignal()
            BlockKind.STOP -> {
                val success = node.params["status"]?.stringValue() != "failure"
                val message = ParamTemplate.expand(node.params["message"]?.stringValue().orEmpty(), scopes.flattened())
                    .ifBlank { if (success) "任务提前结束" else "任务按失败结束" }
                record(if (success) StepStatus.SUCCESS else StepStatus.FAILURE, message)
                throw StopSignal(success, message)
            }
            BlockKind.SET_VAR -> runSetVar(node, context, scopes) { s, d -> record(s, d) }
            BlockKind.RUN_RULE -> runChain(node, depth, budget, scopes, ::record)
            BlockKind.DELETE_VAR -> runDeleteVar(node, scopes) { s, d -> record(s, d) }
            BlockKind.FOREACH -> runForEach(node, meta, path, depth, context, scopes, budget, steps, ::record)
            BlockKind.SWITCH -> runSwitch(node, path, depth, context, scopes, budget, steps) { s, d -> record(s, d) }
            BlockKind.NOOP -> {
                val note = ParamTemplate.expand(node.params["note"]?.stringValue().orEmpty(), scopes.flattened()).trim()
                val detail = note.ifEmpty { "空动作" }
                record(StepStatus.SUCCESS, detail)
                SequenceOutcome(StepStatus.SUCCESS, detail)
            }
        }
    }

    private suspend fun runPlainStep(
        node: RuleComponent,
        meta: ComponentMeta,
        path: List<Int>,
        context: RunContext,
        scopes: RunScopes,
        steps: MutableList<StepResult>,
    ): SequenceOutcome {
        val action = actions[node.type]
        if (action == null) {
            val detail = when (node.type) {
                "legacy.unknown" -> "旧版动作尚未迁移，请重新编辑"
                else -> "动作实现未注册：${node.type}"
            }
            steps += StepResult(node.type, StepStatus.FAILURE, detail, 0, path)
            return SequenceOutcome(StepStatus.FAILURE, detail)
        }
        val variables = scopes.flattened()
        val secretParamKeys = node.params.entries.mapNotNullTo(mutableSetOf()) { (key, element) ->
            val raw = (element as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return@mapNotNullTo null
            val referencesSecret = ParamTemplate.references(raw).any { ref ->
                val fullName = if (ref.scope != null) "${ref.scope}.${ref.name}" else ref.name
                scopes.isSecret(fullName)
            }
            if (referencesSecret) key else null
        }
        val secretValues = scopes.secretValues()
        val expanded = ParamTemplate.expand(node.params, meta.params, variables)
        val resolved = if (expanded == node.params) node else node.copy(params = expanded)
        val redactedParams = TraceRedaction.params(meta, resolved.params, secretParamKeys, secretValues)
        val spanId = newTraceId()
        val started = kotlin.time.TimeSource.Monotonic.markNow()
        trace.record(
            TraceEvent(
                traceId = traceId,
                spanId = spanId,
                parentSpanId = parentSpanId,
                runId = context.runId,
                atEpochMs = clock.nowEpochMs(),
                kind = TraceKind.ACTION,
                status = TraceStatus.STARTED,
                ruleId = context.rule.id,
                ruleName = context.rule.name,
                componentTypeId = node.type,
                componentPath = path,
                message = "开始执行 ${meta.name}",
                params = redactedParams,
            ),
        )
        // Exceptions propagate: the host owns the "internal error" wording and its log row.
        // Only a FAILURE outcome participates in RETRY.
        suspend fun attempt(): ActionOutcome = action.run(context, resolved)
        var result: ActionOutcome
        try {
            result = attempt()
            if (result.status == StepStatus.FAILURE && node.onError == OnError.RETRY) result = attempt()
        } catch (cancelled: CancellationException) {
            trace.record(
                TraceEvent(
                    traceId = traceId,
                    spanId = spanId,
                    parentSpanId = parentSpanId,
                    runId = context.runId,
                    atEpochMs = clock.nowEpochMs(),
                    kind = TraceKind.ACTION,
                    status = TraceStatus.CANCELLED,
                    level = TraceLevel.INFO,
                    ruleId = context.rule.id,
                    ruleName = context.rule.name,
                    componentTypeId = node.type,
                    componentPath = path,
                    message = meta.name,
                    detail = TraceRedaction.maskSecrets(
                        cancelled.message.orEmpty().ifBlank { "执行已取消" },
                        secretValues,
                    ),
                    durationMs = java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(
                        started.elapsedNow().inWholeNanoseconds.coerceAtLeast(0),
                    ),
                    params = redactedParams,
                ),
            )
            throw cancelled
        } catch (failure: Throwable) {
            trace.record(
                TraceEvent(
                    traceId = traceId,
                    spanId = spanId,
                    parentSpanId = parentSpanId,
                    runId = context.runId,
                    atEpochMs = clock.nowEpochMs(),
                    kind = TraceKind.ACTION,
                    status = TraceStatus.FAILURE,
                    level = TraceLevel.ERROR,
                    ruleId = context.rule.id,
                    ruleName = context.rule.name,
                    componentTypeId = node.type,
                    componentPath = path,
                    message = meta.name,
                    detail = TraceRedaction.maskSecrets(failure.message.orEmpty(), secretValues),
                    durationMs = java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(
                        started.elapsedNow().inWholeNanoseconds.coerceAtLeast(0),
                    ),
                    params = redactedParams,
                    errorCode = "action_exception",
                    errorStack = TraceRedaction.maskSecrets(
                        failure.stackTraceToString().take(16_384),
                        secretValues,
                    ),
                ),
            )
            throw failure
        }
        cancellationCheckpoint.ensureActive()
        val duration = java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(started.elapsedNow().inWholeNanoseconds.coerceAtLeast(0))
        val maskedDetail = TraceRedaction.maskSecrets(result.detail, secretValues)
        trace.record(
            TraceEvent(
                traceId = traceId,
                spanId = spanId,
                parentSpanId = parentSpanId,
                runId = context.runId,
                atEpochMs = clock.nowEpochMs(),
                kind = TraceKind.ACTION,
                status = result.status.toTraceStatus(),
                level = if (result.status == StepStatus.FAILURE) TraceLevel.ERROR else TraceLevel.INFO,
                ruleId = context.rule.id,
                ruleName = context.rule.name,
                componentTypeId = node.type,
                componentPath = path,
                message = meta.name,
                detail = maskedDetail,
                durationMs = duration,
                params = redactedParams,
                outputs = TraceRedaction.values(result.outputs, secretValues),
            ),
        )
        steps += StepResult(node.type, result.status, maskedDetail, duration, path, result.layer)
        scopes.run[LAST_DETAIL] = result.detail
        scopes.builtins["上一步结果"] = result.detail
        publishOutputs(node, meta, result.detail, result.outputs, scopes, path)
        return SequenceOutcome(result.status, result.detail)
    }

    /** Converts and publishes every enabled binding of one component instance. */
    private fun publishOutputs(
        node: RuleComponent,
        meta: ComponentMeta,
        detail: String,
        extra: Map<String, Any?>,
        scopes: RunScopes,
        instanceKey: List<Int>,
    ) {
        val values = linkedMapOf<String, Any?>()
        OutputCatalog.primaryKey(meta)?.let { values[it] = detail }
        values.putAll(extra)
        val published = linkedSetOf<String>()
        for (binding in OutputCatalog.effectiveBindings(node, meta)) {
            if (!binding.enabled) continue
            val spec = OutputCatalog.spec(meta, binding.key) ?: continue
            val converted = OutputValues.convert(spec, values[binding.key]) ?: continue
            scopes.outputs[binding.name] = converted
            scopes.outputNames += binding.name
            published += binding.name
        }
        // The completion replaces this instance's whole output set; an output the action did not
        // return this time must not leak the previous iteration's value.
        scopes.replacePublishedOutputs(instanceKey, published)
    }

    /** Every output name declared inside the tree; trigger names are added by the host. */
    private fun readOnlyOutputNames(rule: Rule): Set<String> {
        val names = linkedSetOf<String>()
        fun walk(component: RuleComponent) {
            val meta = registry.find(component.type)
            if (meta != null) names += OutputCatalog.enabledNames(component, meta)
            component.conditions.forEach(::walk)
            component.children.forEach(::walk)
            component.branches.forEach { branch ->
                branch.conditions.forEach(::walk)
                branch.children.forEach(::walk)
            }
        }
        (rule.triggers + rule.conditions + rule.actions).forEach(::walk)
        return names
    }

    private suspend fun runIf(
        node: RuleComponent,
        path: List<Int>,
        depth: Int,
        context: RunContext,
        scopes: RunScopes,
        budget: RunBudget,
        steps: MutableList<StepResult>,
        record: (StepStatus, String) -> Unit,
    ): SequenceOutcome {
        val variables = scopes.flattened()
        fun results(conditions: List<RuleComponent>): List<ConditionEvaluation> =
            conditions.filter { it.enabled }.map { evaluate(it, variables, context) }
        // Evaluate each condition once. The failure detail and the branch decision must see the
        // same live values (battery/time/process state can change between two calls).
        val activeMain = node.conditions.filter { it.enabled }
        val evaluated = results(activeMain)
        val passed = activeMain.isNotEmpty() && evaluated.all { it.passed }
        val branchIndex: Int
        val children: List<RuleComponent>
        var missed: ConditionEvaluation? = null
        when {
            passed -> { branchIndex = -1; children = node.children }
            else -> {
                missed = evaluated.firstOrNull { !it.passed }
                var elseIf = -1
                for (index in node.branches.indices) {
                    val branch = node.branches[index]
                    val activeBranch = branch.conditions.filter { it.enabled }
                    if (activeBranch.isEmpty() || !results(activeBranch).all { it.passed }) continue
                    elseIf = index
                    break
                }
                if (elseIf >= 0) {
                    branchIndex = elseIf; children = node.branches[elseIf].children
                } else {
                    val elseBranch = node.branches.indexOfFirst { it.conditions.isEmpty() }
                    if (elseBranch < 0) {
                        val detail = "没有命中的分支" + missed?.detail?.takeIf { it.isNotBlank() }?.let { "：$it" }.orEmpty()
                        record(StepStatus.SKIPPED, detail)
                        return SequenceOutcome(StepStatus.SKIPPED, detail)
                    }
                    branchIndex = elseBranch; children = node.branches[elseBranch].children
                }
            }
        }
        // Then branch keeps plain indices; only else-if/else need a marker, so no ambiguity.
        val childPath = if (branchIndex < 0) path else path + (-(branchIndex + 1))
        val outcome = execSequence(children, childPath, depth, context, scopes, budget, steps)
        val picked = when {
            branchIndex < 0 -> "条件命中"
            node.branches.getOrNull(branchIndex)?.conditions?.isNotEmpty() == true -> "否则如果命中"
            else -> "进入否则"
        } + missed?.detail?.takeIf { it.isNotBlank() }?.let { "：$it" }.orEmpty()
        record(outcome.status, if (outcome.status == StepStatus.FAILURE) outcome.detail else picked)
        return outcome
    }

    private suspend fun runLoop(
        node: RuleComponent,
        path: List<Int>,
        depth: Int,
        context: RunContext,
        scopes: RunScopes,
        budget: RunBudget,
        steps: MutableList<StepResult>,
        record: (StepStatus, String) -> Unit,
    ): SequenceOutcome {
        val whileMode = node.params["mode"]?.stringValue() == "while"
        val requested = node.params["times"]?.stringValue()?.toIntOrNull() ?: 3
        val limit = if (whileMode) MAX_LOOP else requested.coerceIn(0, MAX_LOOP)
        var iterations = 0
        var failure: SequenceOutcome? = null
        var lastConditionDetail = ""
        try {
            while (iterations < limit) {
                if (whileMode) {
                    val variables = scopes.flattened()
                    val active = node.conditions.filter { it.enabled }
                    val evaluated = active.map { evaluate(it, variables, context) }
                    val pass = active.isNotEmpty() && evaluated.all { it.passed }
                    if (!pass) {
                        lastConditionDetail = evaluated.firstOrNull { !it.passed }?.detail.orEmpty()
                        break
                    }
                }
                iterations++
                // The iteration index is runtime state, not part of the tree: step paths stay
                // [block, child] so the host can map every iteration back to the same node.
                val outcome = execSequence(node.children, path, depth, context, scopes, budget, steps)
                if (outcome.status == StepStatus.FAILURE && node.onError != OnError.CONTINUE) {
                    failure = outcome
                    break
                }
            }
        } catch (broken: BreakSignal) {
            record(StepStatus.SUCCESS, "已跳出循环（第 $iterations 次）")
            return SequenceOutcome(StepStatus.SUCCESS, "已跳出循环")
        }
        failure?.let {
            record(StepStatus.FAILURE, it.detail)
            return it
        }
        if (iterations == 0) {
            val detail = "循环体未执行" + lastConditionDetail.takeIf { it.isNotBlank() }?.let { "：$it" }.orEmpty()
            record(StepStatus.SKIPPED, detail)
            return SequenceOutcome(StepStatus.SKIPPED, detail)
        }
        record(StepStatus.SUCCESS, "循环 $iterations 次")
        return SequenceOutcome(StepStatus.SUCCESS, "循环 $iterations 次")
    }

    private suspend fun runWait(
        node: RuleComponent,
        context: RunContext,
        scopes: RunScopes,
        record: (StepStatus, String) -> Unit,
    ): SequenceOutcome {
        val activeConditions = node.conditions.filter { it.enabled }
        if (activeConditions.isEmpty()) {
            record(StepStatus.FAILURE, "等待缺少条件")
            return SequenceOutcome(StepStatus.FAILURE, "等待缺少条件")
        }
        val timeout = (node.params["timeout"]?.stringValue()?.toLongOrNull() ?: 30_000L).coerceIn(1_000L, 3_600_000L)
        val poll = (node.params["poll"]?.stringValue()?.toLongOrNull() ?: 1_000L).coerceIn(250L, 5_000L)
        val started = kotlin.time.TimeSource.Monotonic.markNow()
        while (true) {
            cancellationCheckpoint.ensureActive()
            val variables = scopes.flattened()
            val evaluated = activeConditions.map { evaluate(it, variables, context, sideEffectFree = true) }
            if (evaluated.all { it.passed }) {
                record(StepStatus.SUCCESS, "条件已成立")
                return SequenceOutcome(StepStatus.SUCCESS, "条件已成立")
            }
            val elapsed = started.elapsedNow().inWholeMilliseconds
            if (elapsed >= timeout) {
                val names = activeConditions.joinToString("、") { it.type.substringAfter('.') }
                val reason = evaluated.firstOrNull { !it.passed }?.detail?.takeIf { it.isNotBlank() }
                val detail = "等待超时：$names" + reason?.let { "（$it）" }.orEmpty()
                record(StepStatus.FAILURE, detail)
                return SequenceOutcome(StepStatus.FAILURE, detail)
            }
            sleeper(minOf(poll, timeout - elapsed).coerceAtLeast(1))
        }
    }

    private fun runSetVar(
        node: RuleComponent,
        context: RunContext,
        scopes: RunScopes,
        record: (StepStatus, String) -> Unit,
    ): SequenceOutcome {
        val name = node.params["name"]?.stringValue().orEmpty()
        val value = ParamTemplate.expand(node.params["value"]?.stringValue().orEmpty(), scopes.flattened())
        val op = node.params["op"]?.stringValue() ?: "set"
        return try {
            val type = VariableType.fromStorage(node.params["type"]?.stringValue())
                ?: throw IllegalArgumentException("未知变量类型")
            val scope = when (node.params["scope"]?.stringValue() ?: "local") {
                "global" -> VariableScope.GLOBAL
                "local" -> VariableScope.LOCAL
                else -> throw IllegalArgumentException("未知保存范围")
            }
            val retain = (node.params["retain"]?.stringValue() ?: "false") == "true"
            val wasSecret = scopes.isSecret(name)
            val before = scopes.read(name)
            val stored = scopes.setNamed(name, value, type, op, scope, retain)
            val secret = wasSecret || scopes.isSecret(name)
            val maskedAfter = TraceRedaction.text(name, stored, force = secret)
            trace.record(
                TraceEvent(
                    traceId = traceId,
                    runId = context.runId,
                    atEpochMs = clock.nowEpochMs(),
                    kind = TraceKind.VARIABLE,
                    status = TraceStatus.SUCCESS,
                    ruleId = context.rule.id,
                    ruleName = context.rule.name,
                    componentTypeId = node.type,
                    componentPath = context.currentPath,
                    message = "$name = $maskedAfter",
                    params = mapOf(
                        "name" to name,
                        "op" to op,
                        "scope" to scope.name,
                        "before" to TraceRedaction.text(name, before?.toString().orEmpty(), force = secret),
                        "after" to maskedAfter,
                    ),
                ),
            )
            val shown = if (secret) "***" else stored.ifEmpty { "(空)" }
            record(StepStatus.SUCCESS, "$name = $shown")
            SequenceOutcome(StepStatus.SUCCESS, "$name = $shown")
        } catch (invalid: IllegalArgumentException) {
            record(StepStatus.FAILURE, invalid.message ?: "变量赋值失败")
            SequenceOutcome(StepStatus.FAILURE, invalid.message ?: "变量赋值失败")
        }
    }

    private suspend fun runChain(
        node: RuleComponent,
        depth: Int,
        budget: RunBudget,
        scopes: RunScopes,
        record: (StepStatus, String, Map<String, Any?>) -> Unit,
    ): SequenceOutcome {
        val target = node.params["rule"]?.stringValue().orEmpty().trim()
        if (target.isEmpty()) {
            record(StepStatus.FAILURE, "未选择目标指令", mapOf("run_rule.result" to "未选择目标指令", "run_rule.ok" to false))
            return SequenceOutcome(StepStatus.FAILURE, "未选择目标指令")
        }
        if (depth + 1 > MAX_DEPTH) {
            val msg = "调用层级超过 $MAX_DEPTH 层"
            record(StepStatus.FAILURE, msg, mapOf("run_rule.result" to msg, "run_rule.ok" to false))
            return SequenceOutcome(StepStatus.FAILURE, msg)
        }
        val host = caller ?: run {
            val msg = "当前执行器不支持调用指令"
            record(StepStatus.FAILURE, msg, mapOf("run_rule.result" to msg, "run_rule.ok" to false))
            return SequenceOutcome(StepStatus.FAILURE, msg)
        }
        val wait = node.params["wait"]?.stringValue() != "false"
        val outcome = if (wait) {
            host.call(target, depth + 1, budget, scopes.flattened())
        } else {
            host.launch(target, depth + 1, scopes.flattened())
        }
        val outputs = outcome.outputs + mapOf(
            "run_rule.result" to outcome.detail,
            "run_rule.ok" to (outcome.status == StepStatus.SUCCESS),
        )
        record(outcome.status, outcome.detail, outputs)
        return SequenceOutcome(outcome.status, outcome.detail)
    }

    private fun runDeleteVar(
        node: RuleComponent,
        scopes: RunScopes,
        record: (StepStatus, String) -> Unit,
    ): SequenceOutcome {
        val name = node.params["name"]?.stringValue().orEmpty()
        val scope = node.params["scope"]?.stringValue() ?: "auto"
        return try {
            val detail = scopes.deleteNamed(name, scope)
            record(StepStatus.SUCCESS, detail)
            SequenceOutcome(StepStatus.SUCCESS, detail)
        } catch (invalid: IllegalArgumentException) {
            val detail = invalid.message ?: "删除变量失败"
            record(StepStatus.FAILURE, detail)
            SequenceOutcome(StepStatus.FAILURE, detail)
        }
    }

    private suspend fun runForEach(
        node: RuleComponent,
        meta: ComponentMeta,
        path: List<Int>,
        depth: Int,
        context: RunContext,
        scopes: RunScopes,
        budget: RunBudget,
        steps: MutableList<StepResult>,
        record: (StepStatus, String, Map<String, Any?>) -> Unit,
    ): SequenceOutcome {
        val rawSource = node.params["source"]?.stringValue().orEmpty()
        val separator = node.params["separator"]?.stringValue() ?: "auto"
        val customSep = ParamTemplate.expand(
            node.params["customSeparator"]?.stringValue().orEmpty(),
            scopes.flattened(),
        )
        val items = resolveForEachItems(rawSource, separator, customSep, scopes).take(MAX_LOOP)
        if (items.isEmpty()) {
            record(StepStatus.SKIPPED, "列表为空，遍历体未执行", emptyMap())
            return SequenceOutcome(StepStatus.SKIPPED, "列表为空，遍历体未执行")
        }
        var iterations = 0
        var lastOutputs: Map<String, Any?> = emptyMap()
        var failure: SequenceOutcome? = null
        try {
            for ((idx, item) in items.withIndex()) {
                iterations++
                lastOutputs = mapOf("foreach.item" to item, "foreach.index" to idx.toLong())
                publishOutputs(node, meta, item, lastOutputs, scopes, path)
                val outcome = execSequence(node.children, path, depth, context, scopes, budget, steps)
                if (outcome.status == StepStatus.FAILURE && node.onError != OnError.CONTINUE) {
                    failure = outcome
                    break
                }
            }
        } catch (broken: BreakSignal) {
            record(StepStatus.SUCCESS, "已跳出遍历（第 $iterations 项）", lastOutputs)
            return SequenceOutcome(StepStatus.SUCCESS, "已跳出遍历（第 $iterations 项）")
        }
        failure?.let {
            record(StepStatus.FAILURE, it.detail, lastOutputs)
            return it
        }
        val detail = "遍历完成（共 $iterations 项）"
        record(StepStatus.SUCCESS, detail, lastOutputs)
        return SequenceOutcome(StepStatus.SUCCESS, detail)
    }

    private fun resolveForEachItems(
        rawSource: String,
        separator: String,
        customSeparator: String,
        scopes: RunScopes,
    ): List<String> {
        val trimmed = rawSource.trim()
        if (trimmed.isEmpty()) return emptyList()
        val directVarName = if (trimmed.startsWith("{") && trimmed.endsWith("}") && trimmed.count { it == '{' } == 1) {
            trimmed.substring(1, trimmed.length - 1).trim()
        } else if ('{' !in trimmed && '}' !in trimmed) {
            trimmed
        } else null
        if (directVarName != null) {
            val directVal = scopes.read(directVarName)
            if (directVal is List<*>) {
                return directVal.map { VariableValues.text(it) }
            }
        }
        val expanded = ParamTemplate.expand(rawSource, scopes.flattened())
        if (expanded.isEmpty()) return emptyList()
        val rawParts = when (separator) {
            "newline" -> expanded.split(Regex("\\r?\\n"))
            "comma" -> expanded.split(',', '，')
            "pipe" -> expanded.split('|')
            "space" -> expanded.trim().split(Regex("\\s+"))
            "custom" -> if (customSeparator.isEmpty()) expanded.map { it.toString() } else expanded.split(customSeparator)
            else -> if ('\n' in expanded) expanded.split(Regex("\\r?\\n")) else expanded.split(',', '，')
        }
        return rawParts.map { it.trim() }.filter { it.isNotEmpty() }
    }

    private suspend fun runSwitch(
        node: RuleComponent,
        path: List<Int>,
        depth: Int,
        context: RunContext,
        scopes: RunScopes,
        budget: RunBudget,
        steps: MutableList<StepResult>,
        record: (StepStatus, String) -> Unit,
    ): SequenceOutcome {
        val variables = scopes.flattened()
        val subject = ParamTemplate.expand(node.params["subject"]?.stringValue().orEmpty(), variables)
        val matchMode = node.params["matchMode"]?.stringValue() ?: "exact"

        var matchedBranchIndex = -1
        var matchedLabel = ""
        var defaultBranchIndex = -1

        for ((index, branch) in node.branches.withIndex()) {
            val rawCase = branch.caseValue
            if (rawCase.isEmpty() && branch.conditions.isEmpty()) {
                if (defaultBranchIndex < 0) defaultBranchIndex = index
                continue
            }
            val caseMatched = if (rawCase.isNotEmpty()) {
                val expandedCase = ParamTemplate.expand(rawCase, variables)
                matchesSwitchCase(subject, expandedCase, matchMode)
            } else {
                val active = branch.conditions.filter { it.enabled }
                active.isNotEmpty() && active.all { evaluate(it, variables, context).passed }
            }
            if (caseMatched) {
                matchedBranchIndex = index
                matchedLabel = rawCase.ifEmpty { "条件分支 ${index + 1}" }
                break
            }
        }

        val chosenIndex: Int
        val children: List<RuleComponent>
        val picked: String
        when {
            matchedBranchIndex >= 0 -> {
                chosenIndex = matchedBranchIndex
                children = node.branches[matchedBranchIndex].children
                picked = "命中分支：$matchedLabel"
            }
            defaultBranchIndex >= 0 -> {
                chosenIndex = defaultBranchIndex
                children = node.branches[defaultBranchIndex].children
                picked = "进入默认分支"
            }
            node.children.isNotEmpty() -> {
                chosenIndex = -1
                children = node.children
                picked = "进入默认步骤"
            }
            else -> {
                val detail = "未命中任何分支（对象：$subject）"
                record(StepStatus.SKIPPED, detail)
                return SequenceOutcome(StepStatus.SKIPPED, detail)
            }
        }
        val childPath = if (chosenIndex < 0) path else path + (-(chosenIndex + 1))
        val outcome = execSequence(children, childPath, depth, context, scopes, budget, steps)
        record(outcome.status, if (outcome.status == StepStatus.FAILURE) outcome.detail else picked)
        return outcome
    }

    private fun matchesSwitchCase(subject: String, caseSpec: String, matchMode: String): Boolean {
        if (matchMode == "regex") {
            return runCatching { Regex(caseSpec).containsMatchIn(subject) }.getOrDefault(false)
        }
        val candidates = caseSpec.split('|').map { it.trim() }
        return candidates.any { candidate ->
            when (matchMode) {
                "ignore_case" -> subject.equals(candidate, ignoreCase = true)
                "contains" -> candidate.isNotEmpty() && subject.contains(candidate)
                else -> subject == candidate
            }
        }
    }

    private fun evaluate(
        condition: RuleComponent,
        variables: Map<String, Any?>,
        context: RunContext,
        sideEffectFree: Boolean = false,
    ): ConditionEvaluation {
        val meta = registry.find(condition.type)
        val layer = meta?.let { conditionLayerSelector?.invoke(it) }
        val started = kotlin.time.TimeSource.Monotonic.markNow()
        val result = Conditions.evaluateDetailed(
            condition,
            variables,
            environment ?: DefaultEnvironment,
            clock.nowEpochMs(),
            layer,
            ruleId = context.rule.id,
            sideEffectFree = sideEffectFree,
        )
        trace.record(
            TraceEvent(
                traceId = traceId,
                parentSpanId = parentSpanId,
                runId = context.runId,
                atEpochMs = clock.nowEpochMs(),
                kind = TraceKind.CONDITION,
                status = if (result.passed) TraceStatus.SUCCESS else TraceStatus.FAILURE,
                level = if (result.passed) TraceLevel.DEBUG else TraceLevel.INFO,
                ruleId = context.rule.id,
                ruleName = context.rule.name,
                componentTypeId = condition.type,
                componentPath = context.currentPath,
                message = meta?.name ?: condition.type,
                detail = result.detail,
                durationMs = java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(
                    started.elapsedNow().inWholeNanoseconds.coerceAtLeast(0),
                ),
                params = TraceRedaction.params(meta, condition.params),
            ),
        )
        return result
    }

    private companion object {
        /**
         * Fallback for host tests: real time zone, no battery/screen information. The app injects
         * the Android environment so battery/screen conditions keep working inside blocks.
         */
        val DefaultEnvironment = object : ConditionEnvironment {
            override fun zoneOffsetMinutes(atEpochMs: Long): Int =
                (java.util.TimeZone.getDefault().getOffset(atEpochMs) / 60_000).toInt()
            override fun batteryPercent(): Int? = null
            override fun isCharging(): Boolean = false
            override fun isScreenOn(): Boolean = true
        }
    }
}

private fun kotlinx.serialization.json.JsonElement.stringValue(): String? = when (this) {
    is JsonObject, is JsonArray -> null
    else -> jsonPrimitive.content
}

package com.flowglass.engine.trigger

import com.flowglass.engine.MatchSpec
import com.flowglass.engine.OnError
import com.flowglass.engine.OutputBinding
import com.flowglass.engine.RunMode
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/**
 * Wire format for the rule set the app hands to the system-side runtime.
 *
 * The snapshot is deliberately a DTO instead of the runtime model: the system process may be
 * running an older build than the app, so field additions must be ignorable and parameter values
 * travel as raw JSON literals so `INTEGER`/`BOOLEAN`/`ENUM` keep their type across the trip.
 */
@Serializable
data class SystemRuleSnapshot(
    val version: Long,
    val generatedAtEpochMs: Long,
    val rules: List<SystemRuleEntry> = emptyList(),
)

@Serializable
data class SystemRuleEntry(
    val id: String,
    val cmdId: Long,
    val name: String,
    val enabled: Boolean = true,
    val triggers: List<SystemComponentEntry> = emptyList(),
    val conditions: List<SystemComponentEntry> = emptyList(),
    val actions: List<SystemComponentEntry> = emptyList(),
    val permissions: List<String> = emptyList(),
    val triggerMatch: MatchSpec = MatchSpec(),
    val conditionMatch: MatchSpec = MatchSpec(mode = com.flowglass.engine.MatchMode.ALL),
    val runMode: RunMode = RunMode.DROP,
    /** "app" or "system"; computed by the whitelist, honoured by both sides. */
    val executionSide: String = SystemActionWhitelist.EXECUTION_APP,
    /** True when the rule uses app-only concurrency/quit/hook features that must stay on the app side. */
    val requiresAppSide: Boolean = false,
)

@Serializable
data class SystemComponentEntry(
    val typeId: String,
    val name: String,
    val itemId: Long = 0,
    /** Parameter values as raw JSON literals (`"24"`, `"\"on\""`, `"true"`), never re-quoted. */
    val params: Map<String, String> = emptyMap(),
    val outputs: List<OutputBinding> = emptyList(),
    /** Per-action failure policy; omitted legacy entries behave like STOP. */
    val onError: OnError = OnError.STOP,
    /** Condition-only: invert the evaluated boolean result when true. */
    val invert: Boolean = false,
    /** Condition-only: disabled conditions are skipped during evaluation. */
    val enabled: Boolean = true,
)

object SystemRuleSnapshotCodec {
    /** Hard ceiling: the snapshot travels through SharedPreferences and is parsed on every boot. */
    const val MAX_CHARS = 512 * 1024
    const val MAX_RULES = 500

    /** Shared storage contract between the app publisher and the system-side reader. */
    const val PREFS_NAME = "system_runtime"
    const val KEY_JSON = "rules_json"
    const val KEY_VERSION = "rules_version"
    const val KEY_HASH = "rules_hash"

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }

    fun encode(snapshot: SystemRuleSnapshot): String = json.encodeToString(snapshot)

    /** Rules-only payload used for change detection, so timestamps never look like a change. */
    fun encodeRules(rules: List<SystemRuleEntry>): String = json.encodeToString(rules)

    /** Returns null when the payload is oversized, malformed or structurally unusable. */
    fun decode(raw: String): SystemRuleSnapshot? {
        if (raw.isBlank() || raw.length > MAX_CHARS) return null
        val parsed = runCatching { json.decodeFromString<SystemRuleSnapshot>(raw) }.getOrNull()
            ?: return null
        if (parsed.rules.size > MAX_RULES) return null
        return parsed
    }

    /**
     * FNV-1a over the payload. Only used to decide whether the system side must re-parse, so a
     * fast non-cryptographic hash is enough and keeps this code in commonMain.
     */
    fun hash(raw: String): String {
        var hash = -0x340d631b7bdddcdbL // 0xcbf29ce484222325
        for (char in raw) {
            hash = hash xor char.code.toLong()
            hash *= 0x100000001b3L
        }
        return hash.toULong().toString(16).padStart(16, '0')
    }
}

fun SystemComponentEntry.toTriggerComponent(): TriggerComponent = TriggerComponent(
    typeId = typeId,
    name = name,
    itemId = itemId,
    params = params.mapNotNull { (key, value) ->
        val element = runCatching { Json.parseToJsonElement(value) }.getOrNull() ?: return@mapNotNull null
        key to element
    }.toMap(),
    outputs = outputs,
    invert = invert,
    enabled = enabled,
)

fun TriggerComponent.toEntry(): SystemComponentEntry = SystemComponentEntry(
    typeId = typeId,
    name = name,
    itemId = itemId,
    params = params.mapValues { (_, value) -> value.toString() },
    outputs = outputs,
    invert = invert,
    enabled = enabled,
)

fun SystemRuleEntry.toTriggerRule(): TriggerRule = TriggerRule(
    id = id,
    cmdId = cmdId,
    name = name,
    enabled = enabled,
    triggers = triggers.map { it.toTriggerComponent() },
    conditions = conditions.map { it.toTriggerComponent() },
    permissions = permissions,
    triggerMatch = triggerMatch,
    conditionMatch = conditionMatch,
    runMode = runMode,
)

/** Runtime view of the snapshot; drops entries the system side cannot match anyway. */
fun SystemRuleSnapshot.triggerRules(): List<TriggerRule> = rules
    .asSequence()
    .filter { it.enabled }
    .filter { entry -> entry.triggers.any { it.enabled && TriggerTypes.sourceOf(it.typeId) != null } }
    .map { it.toTriggerRule() }
    .toList()

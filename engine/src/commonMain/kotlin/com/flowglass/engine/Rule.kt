package com.flowglass.engine

import com.flowglass.engine.trigger.SystemActionWhitelist

import kotlinx.serialization.Serializable
import kotlinx.serialization.SerialName
import kotlinx.serialization.encodeToString
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlin.random.Random

internal fun newIdString(): String {
    val bytes = Random.Default.nextBytes(16)
    bytes[6] = ((bytes[6].toInt() and 0x0f) or 0x40).toByte()
    bytes[8] = ((bytes[8].toInt() and 0x3f) or 0x80).toByte()
    val hex = bytes.joinToString("") { "%02x".format(it.toInt() and 0xff) }
    return "${hex.substring(0, 8)}-${hex.substring(8, 12)}-${hex.substring(12, 16)}-${hex.substring(16, 20)}-${hex.substring(20)}"
}

@Serializable
enum class RuleType {
    @SerialName("auto") AUTO,
    @SerialName("manual") MANUAL,
}

@Serializable
enum class RunMode {
    @SerialName("drop") DROP,
    @SerialName("queue") QUEUE,
    @SerialName("restart") RESTART,
    @SerialName("parallel") PARALLEL,
}

@Serializable
enum class MatchMode {
    @SerialName("all") ALL,
    @SerialName("any") ANY,
    @SerialName("none") NONE,
    @SerialName("custom") CUSTOM,
}

@Serializable
enum class OnError {
    @SerialName("stop") STOP,
    @SerialName("continue") CONTINUE,
    @SerialName("retry") RETRY,
}

@Serializable
enum class ActionExecutionMode {
    @SerialName("serial") SERIAL,
    @SerialName("parallel") PARALLEL,
}

@Serializable
enum class RuleConcurrency {
    @SerialName("async") ASYNC,
    @SerialName("sync") SYNC,
}

@Serializable
enum class QuitPolicy {
    @SerialName("only_when_running") ONLY_WHEN_RUNNING,
    @SerialName("always") ALWAYS,
    @SerialName("once") ONCE,
}

@Serializable
data class QuitSpec(
    val enabled: Boolean = false,
    val policy: QuitPolicy = QuitPolicy.ONLY_WHEN_RUNNING,
    val triggers: List<RuleComponent> = emptyList(),
    val conditionMatch: MatchSpec = MatchSpec(mode = MatchMode.ALL),
    val conditions: List<RuleComponent> = emptyList(),
    val actions: List<RuleComponent> = emptyList(),
    val actionMode: ActionExecutionMode = ActionExecutionMode.SERIAL,
) {
    val isDefault: Boolean
        get() = !enabled && triggers.isEmpty() && conditions.isEmpty() && actions.isEmpty()
}

@Serializable
data class HookActionGroup(
    val actions: List<RuleComponent> = emptyList(),
    val actionMode: ActionExecutionMode = ActionExecutionMode.SERIAL,
) {
    val isEmpty: Boolean get() = actions.isEmpty()
}

@Serializable
data class RuleHooks(
    val onEnabled: HookActionGroup = HookActionGroup(),
    val onDisabled: HookActionGroup = HookActionGroup(),
    val onDeleted: HookActionGroup = HookActionGroup(),
    val onUpdated: HookActionGroup = HookActionGroup(),
    val onStopped: HookActionGroup = HookActionGroup(),
    val onStart: HookActionGroup = HookActionGroup(),
) {
    val isEmpty: Boolean
        get() = onEnabled.isEmpty && onDisabled.isEmpty && onDeleted.isEmpty &&
            onUpdated.isEmpty && onStopped.isEmpty && onStart.isEmpty

    val hasAutoOnlyHooks: Boolean
        get() = !onEnabled.isEmpty || !onDisabled.isEmpty || !onDeleted.isEmpty || !onUpdated.isEmpty

    fun allActions(): List<RuleComponent> =
        onEnabled.actions + onDisabled.actions + onDeleted.actions +
            onUpdated.actions + onStopped.actions + onStart.actions
}

@Serializable
data class MatchSpec(
    val mode: MatchMode = MatchMode.ANY,
    val windowSeconds: Int = 60,
    val atLeast: Int? = null,
    val tree: MatchNode? = null,
)

@Serializable
data class MatchNode(
    val op: String = "leaf",
    val ref: String? = null,
    val children: List<MatchNode> = emptyList(),
)

/** Why a match spec cannot run, or null when the mode and payload are supported. */
fun MatchSpec.unsupportedReason(condition: Boolean): String? = when {
    mode == MatchMode.CUSTOM -> "自定义匹配尚未实现"
    atLeast != null -> "自定义命中数尚未实现"
    tree != null -> "自定义匹配树尚未实现"
    !condition && mode == MatchMode.NONE -> "触发器不支持“全部不满足”"
    else -> null
}

fun MatchSpec.isSupportedForTrigger(): Boolean = unsupportedReason(condition = false) == null

fun MatchSpec.isSupportedForCondition(): Boolean = unsupportedReason(condition = true) == null

@Serializable
data class Rule(
    val id: String,
    val name: String = "",
    val description: String = "",
    val type: RuleType = RuleType.AUTO,
    val enabled: Boolean = false,
    val runMode: RunMode = RunMode.DROP,
    val triggerMatch: MatchSpec = MatchSpec(),
    /** auto | app | system; auto derives the side from the trigger and action whitelist. */
    val executionSide: String = SystemActionWhitelist.PREFERENCE_AUTO,
    val triggers: List<RuleComponent> = emptyList(),
    val conditionMatch: MatchSpec = MatchSpec(),
    val conditions: List<RuleComponent> = emptyList(),
    val actions: List<RuleComponent> = emptyList(),
    val locals: List<LocalVariable> = emptyList(),
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val actionMode: ActionExecutionMode = ActionExecutionMode.SERIAL,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val ruleConcurrency: RuleConcurrency = RuleConcurrency.ASYNC,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val quit: QuitSpec? = null,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val hooks: RuleHooks? = null,
)

@Serializable
data class LocalVariable(
    val name: String,
    val type: String,
    val initial: kotlinx.serialization.json.JsonElement,
    val resetEachRun: Boolean = false,
    /** User note shown by the variable manager and the insertion dialog. */
    val note: String = "",
    /** Masked in UI and trace logs, and stripped when sharing a single command. */
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val secret: Boolean = false,
) {
    init {
        require(VariableType.fromStorage(type) != null) {
            "数据格式已更新，请清除应用数据或重新安装"
        }
    }
}

@Serializable
data class GlobalVariableMeta(
    val type: String = "text",
    val note: String = "",
    /** Masked in UI and trace logs, and stripped when sharing a single command. */
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val secret: Boolean = false,
) {
    init {
        require(VariableType.fromStorage(type) != null) {
            "数据格式已更新，请清除应用数据或重新安装"
        }
    }
}

@Serializable
data class RulePresentation(
    val category: Int = 0,
    /** v7: user-owned UI category; never affects execution. */
    val userCategoryId: String? = null,
    val icon: String = "Bolt",
    val pinned: Boolean = false,
    val lastRun: String = "从未",
    val descriptionEdited: Boolean = true,
    val legacyId: Long? = null,
    /** v3: every component id (any depth) mapped to its icon; structure lives in the rule tree. */
    val items: Map<Long, ComponentPresentation> = emptyMap(),
    /** C2: collapsed container ids; a UI hint only, never affects execution. */
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val collapsed: List<Long> = emptyList(),
    // v2 fields kept so old files still decode; v3 migrates them into [items] and writes them empty.
    val triggers: List<ComponentPresentation> = emptyList(),
    val conditions: List<ComponentPresentation> = emptyList(),
    val actions: List<ComponentPresentation> = emptyList(),
)

@Serializable
data class RuleDocument(
    val formatVersion: Int = CURRENT_FORMAT_VERSION,
    val rules: List<Rule> = emptyList(),
    val ui: RuleUiMetadata = RuleUiMetadata(),
    /** Cross-rule variables written by `global.` assignments. */
    val globals: Map<String, kotlinx.serialization.json.JsonElement> = emptyMap(),
    /** Type/note metadata for globals; values stay in [globals] for compatibility. */
    val globalMeta: Map<String, GlobalVariableMeta> = emptyMap(),
)

@Serializable
data class RuleUiMetadata(
    val running: Boolean = true,
    val mode: Int = 1,
    /** Epoch millis when the engine last started; 0 for files written before this field existed. */
    val startedAt: Long = 0,
    val logs: List<PersistedLog> = emptyList(),
    val presentation: Map<String, RulePresentation> = emptyMap(),
    val categories: List<CommandCategory> = emptyList(),
)

/** Stable UUID identity and page-local user name. */
@Serializable
data class CommandCategory(val id: String, val name: String, val auto: Boolean)

@Serializable
data class PersistedLog(
    val id: Long,
    val title: String,
    val reason: String,
    val time: String,
    val ok: Boolean,
    val icon: String,
    val detail: String = "",
    val steps: List<PersistedLogStep> = emptyList(),
    /** Condition/support failures are kept in the same log list but render as 跳过. */
    val skipped: Boolean = false,
    /** Epoch millis of the run; 0 for legacy rows that only carried a "HH:mm" label. */
    val at: Long = 0,
    /** Wall-clock duration of the run; 0 for legacy rows. */
    val durationMs: Long = 0,
)

@Serializable
data class PersistedLogStep(
    val itemId: Long,
    val name: String,
    val status: String,
    val detail: String,
    val durationMs: Long,
    /** Execution layer name; null for legacy rows or engine-internal steps. */
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val layer: String? = null,
)

object RuleFactory {
    fun create(type: RuleType, name: String = ""): Rule {
        return Rule(id = newIdString(), type = type, name = name)
    }
}

object RuleJson {
    val format = Json {
        encodeDefaults = true
        explicitNulls = true
        ignoreUnknownKeys = false
    }

    data class Decoded(val document: RuleDocument, val migratedFrom: Int? = null)

    fun encode(document: RuleDocument): String {
        require(document.formatVersion == CURRENT_FORMAT_VERSION) { "不支持的格式版本" }
        // Saving repairs missing/legacy bindings so the file is self-contained and every
        // registered trigger/action carries at least one output name.
        val normalized = OutputCatalog.normalizeDocument(document)
        ParameterCodec.validateDocument(normalized)
        return format.encodeToString(normalized)
    }

    fun decode(text: String): RuleDocument = decodeWithMigration(text).document

    /** Reads v2 or v3. v2 files are converted in memory; the caller decides about the backup. */
    fun decodeWithMigration(text: String): Decoded {
        val element = format.parseToJsonElement(text)
        val version = (element as? kotlinx.serialization.json.JsonObject)
            ?.get("formatVersion")?.jsonPrimitive?.intOrNull
            ?: throw IllegalArgumentException("缺少格式版本")
        require(version in 2..CURRENT_FORMAT_VERSION) { "不支持的格式版本 $version" }
        val document = format.decodeFromJsonElement(RuleDocument.serializer(), element)
        val migrated = version < CURRENT_FORMAT_VERSION
        val upgraded = if (migrated) {
            document.migrateToCurrent()
        } else {
            // Current files may still contain the old shared output keys; repair them before
            // validation so an upgrade can open the rule instead of failing closed.
            OutputCatalog.normalizeDocument(document)
        }
        ParameterCodec.validateDocument(upgraded)
        return Decoded(upgraded, if (migrated) version else null)
    }

    private fun RuleDocument.migrateToCurrent(): RuleDocument {
        val v3 = if (formatVersion < 3) migrateToV3() else this
        val v9 = if (formatVersion < 9) v3.migrateHttpRequestsToV9() else v3
        val meta = linkedMapOf<String, GlobalVariableMeta>()
        for (name in v9.globals.keys) meta[name] = v9.globalMeta[name] ?: GlobalVariableMeta()
        for ((name, value) in v9.globalMeta) meta.putIfAbsent(name, value)
        return OutputCatalog.normalizeDocument(
            v9.copy(formatVersion = CURRENT_FORMAT_VERSION, globalMeta = meta),
        )
    }

    private val legacyHttpMeta by lazy {
        BuiltInComponents.all.first { it.typeId == "action.http_request" }
    }

    private fun RuleDocument.migrateHttpRequestsToV9(): RuleDocument = copy(
        rules = rules.map { rule ->
            rule.copy(
                triggers = rule.triggers.map { it.migrateHttpTree() },
                conditions = rule.conditions.map { it.migrateHttpTree() },
                actions = rule.actions.map { it.migrateHttpTree() },
                quit = rule.quit?.let { quit ->
                    quit.copy(
                        triggers = quit.triggers.map { it.migrateHttpTree() },
                        conditions = quit.conditions.map { it.migrateHttpTree() },
                        actions = quit.actions.map { it.migrateHttpTree() },
                    )
                },
                hooks = rule.hooks?.let { hooks ->
                    hooks.copy(
                        onEnabled = hooks.onEnabled.migrateHttpGroup(),
                        onDisabled = hooks.onDisabled.migrateHttpGroup(),
                        onDeleted = hooks.onDeleted.migrateHttpGroup(),
                        onUpdated = hooks.onUpdated.migrateHttpGroup(),
                        onStopped = hooks.onStopped.migrateHttpGroup(),
                        onStart = hooks.onStart.migrateHttpGroup(),
                    )
                },
            )
        },
    )

    private fun HookActionGroup.migrateHttpGroup(): HookActionGroup =
        copy(actions = actions.map { it.migrateHttpTree() })

    private fun RuleComponent.migrateHttpTree(): RuleComponent {
        val self = migrateLegacyHttpParams()
        return self.copy(
            conditions = self.conditions.map { it.migrateHttpTree() },
            children = self.children.map { it.migrateHttpTree() },
            branches = self.branches.map { branch ->
                branch.copy(
                    conditions = branch.conditions.map { it.migrateHttpTree() },
                    children = branch.children.map { it.migrateHttpTree() },
                )
            },
        )
    }

    private fun RuleComponent.migrateLegacyHttpParams(): RuleComponent {
        if (type != "action.http_request" || params.containsKey("url")) return this
        val legacy = (params["request"] as? kotlinx.serialization.json.JsonPrimitive)
            ?.takeIf { it.isString }?.content ?: return this
        val parsed = runCatching { ParameterCodec.parseComponent(legacyHttpMeta, legacy) }
            .getOrElse {
                mapOf(
                    "method" to kotlinx.serialization.json.JsonPrimitive("get"),
                    "url" to kotlinx.serialization.json.JsonPrimitive(""),
                    "headers" to kotlinx.serialization.json.JsonPrimitive(""),
                    "body" to kotlinx.serialization.json.JsonPrimitive(""),
                    "timeout" to kotlinx.serialization.json.JsonPrimitive(30),
                )
            }
        return copy(params = params - "request" + parsed)
    }

    private fun RuleDocument.migrateToV3(): RuleDocument {
        val presentation = ui.presentation.mapValues { (_, sidecar) ->
            if (sidecar.items.isNotEmpty()) sidecar else sidecar.copy(
                items = (sidecar.triggers + sidecar.conditions + sidecar.actions).associateBy { it.id },
                triggers = emptyList(),
                conditions = emptyList(),
                actions = emptyList(),
            )
        }
        // v2 sidecars were positional: adopt those ids so nothing renumbers on upgrade.
        val migratedRules = rules.map { rule ->
            val sidecar = ui.presentation[rule.id] ?: return@map rule
            fun adopt(components: List<RuleComponent>, ids: List<ComponentPresentation>) =
                components.mapIndexed { index, component ->
                    component.adoptId(ids.getOrNull(index)?.id)
                }
            rule.copy(
                triggers = adopt(rule.triggers, sidecar.triggers),
                conditions = adopt(rule.conditions, sidecar.conditions),
                actions = adopt(rule.actions, sidecar.actions),
            )
        }
        return copy(
            formatVersion = CURRENT_FORMAT_VERSION,
            rules = migratedRules,
            ui = ui.copy(presentation = presentation),
        )
    }

    private fun RuleComponent.adoptId(value: Long?): RuleComponent = copy(
        id = id ?: value,
        children = children.map { it.adoptId(null) },
        conditions = conditions.map { it.adoptId(null) },
        branches = branches.map { branch ->
            branch.copy(
                children = branch.children.map { it.adoptId(null) },
                conditions = branch.conditions.map { it.adoptId(null) },
            )
        },
    )
}

const val CURRENT_FORMAT_VERSION = 9

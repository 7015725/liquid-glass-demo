package com.flowglass.demo.ui

import android.content.Context
import com.flowglass.demo.system.compat.CompatStatus
import com.flowglass.demo.system.compat.DeviceCapabilityProbe
import com.flowglass.engine.BuiltInComponents
import com.flowglass.engine.ComponentPresentation
import com.flowglass.engine.GlobalVariableMeta
import com.flowglass.engine.LegacyCommandMigration
import com.flowglass.engine.ParamTemplate
import com.flowglass.engine.Rule
import com.flowglass.engine.RuleBranch
import com.flowglass.engine.RuleComponent
import com.flowglass.engine.RuleDocument
import com.flowglass.engine.RuleJson
import com.flowglass.engine.RulePresentation
import com.flowglass.engine.RuleValidator
import com.flowglass.engine.RuleUiMetadata
import com.flowglass.engine.RunRuleParameter
import com.flowglass.engine.methodhook.AppMethodCall
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.jsonPrimitive

internal const val COMMAND_FILE_FORMAT = "flowglass.command"
internal const val BACKUP_FILE_FORMAT = "flowglass.backup"
internal const val TRANSFER_FORMAT_VERSION = 1
/** 读取保护状态下拒绝追加导入；原文件不可读时覆盖它就是丢掉唯一副本。 */
internal const val PROTECTED_IMPORT_MESSAGE =
    "本地存档当前不可写，未导入任何指令；请先用「从备份恢复」修复存档，原文件已保留。"
private const val MAX_TRANSFER_CHARS = 2_000_000
private const val MAX_TRANSFER_DEPTH = 128

private val transferJson = Json {
    encodeDefaults = true
    explicitNulls = true
    ignoreUnknownKeys = false
    prettyPrint = true
}

internal data class BackupSettings(
    /** ThemeMode.name; unknown values fall back to SYSTEM. */
    val themeMode: String = ThemeMode.SYSTEM.name,
    /** App-local settings that are safe to restore; root authorization is never included. */
    val appSettings: Map<String, String> = emptyMap(),
)

internal enum class ImportKind { COMMAND, BACKUP }

internal data class PreviewCommand(
    val title: String,
    val auto: Boolean,
    val triggerCount: Int,
    val conditionCount: Int,
    val actionCount: Int,
    val triggers: List<String>,
    val conditions: List<String>,
    val actions: List<String>,
    val sensitive: List<String>,
    /** Actions whose only implementation is the Root layer. */
    val rootRequired: List<String> = emptyList(),
    /** Secret variable names stripped during export that the importer should refill. */
    val secretVariables: List<String> = emptyList(),
    /** Local compatibility warnings for imported component steps (empty when unavailable). */
    val compatIssues: List<String> = emptyList(),
)

internal data class ImportPreview(
    val kind: ImportKind,
    val commands: List<PreviewCommand>,
    val themeMode: ThemeMode? = null,
)

internal data class ParsedImport(
    val kind: ImportKind,
    val document: RuleDocument,
    val converted: PersistedAppState,
    val preview: ImportPreview,
    val settings: BackupSettings? = null,
)

/** Human-readable text used by both share entry points. */
internal fun commandShareText(cmd: Cmd): String = buildString {
    appendLine("【流光自动化】${cmd.title}")
    appendLine(cmd.desc)
    appendLine(if (cmd.auto) "类型：自动指令" else "类型：一键指令")
    if (cmd.auto) {
        appendLine("触发器：${cmd.triggers.joinToString("、")}")
        if (cmd.conditions.isNotEmpty()) appendLine("条件：${cmd.conditions.joinToString("、")}")
    }
    append("任务：${cmd.actions.joinToString(" → ")}")
}

internal fun exportCommandJson(state: AppState, cmd: Cmd): String {
    val document = commandDocument(state, cmd)
    // Validate the embedded document before producing a file users may restore later.
    RuleJson.encode(document)
    return transferJson.encodeToString(
        JsonElement.serializer(),
        envelope(COMMAND_FILE_FORMAT, document),
    ).also(::validateTransferText)
}

internal fun exportBackupJson(
    state: AppState,
    themeMode: ThemeMode,
    appSettings: Map<String, String> = emptyMap(),
): String = exportBackupJson(state.snapshot(), themeMode, appSettings)

/** Same backup envelope, built from an already-captured immutable snapshot. */
internal fun exportBackupJson(
    snapshot: PersistedAppState,
    themeMode: ThemeMode,
    appSettings: Map<String, String> = emptyMap(),
): String {
    val sanitized = stripSecretValues(snapshot)
    val document = sanitized.toRuleDocument()
    RuleJson.encode(document)
    return transferJson.encodeToString(
        JsonElement.serializer(),
        envelope(BACKUP_FILE_FORMAT, document, BackupSettings(themeMode.name, appSettings)),
    ).also(::validateTransferText)
}

private fun blankInitialJson(typeStorageKey: String?): JsonElement {
    val t = com.flowglass.engine.VariableType.fromStorage(typeStorageKey)
        ?: com.flowglass.engine.VariableType.TEXT
    val blank: Any = when (t) {
        com.flowglass.engine.VariableType.INT -> 0L
        com.flowglass.engine.VariableType.BOOLEAN -> false
        com.flowglass.engine.VariableType.TEXT -> ""
        com.flowglass.engine.VariableType.INT_LIST -> emptyList<Long>()
        com.flowglass.engine.VariableType.BOOLEAN_LIST -> emptyList<Boolean>()
        com.flowglass.engine.VariableType.TEXT_LIST -> emptyList<String>()
    }
    return com.flowglass.engine.VariableValues.toJson(blank)
}

private fun stripSecretValues(snapshot: PersistedAppState): PersistedAppState {
    val sanitizedRules = snapshot.engineRules.map { rule ->
        if (rule.locals.none { it.secret }) rule else rule.copy(
            locals = rule.locals.map { local ->
                if (!local.secret) local else local.copy(initial = blankInitialJson(local.type))
            },
        )
    }
    val secretGlobals = snapshot.engineGlobalMeta.filterValues { it.secret }
    val sanitizedGlobals = if (secretGlobals.isEmpty()) snapshot.engineGlobals else {
        snapshot.engineGlobals.mapValues { (name, value) ->
            val meta = secretGlobals[name]
            if (meta == null) value else blankInitialJson(meta.type)
        }
    }
    return PersistedAppState(
        autoCmds = snapshot.autoCmds,
        oneTaps = snapshot.oneTaps,
        logs = snapshot.logs,
        running = snapshot.running,
        mode = snapshot.mode,
        engineRules = sanitizedRules,
        engineUi = snapshot.engineUi,
        engineGlobals = sanitizedGlobals,
        engineGlobalMeta = snapshot.engineGlobalMeta,
    )
}

private fun envelope(format: String, document: RuleDocument, settings: BackupSettings? = null) =
    buildJsonObject {
        put("format", format)
        put("formatVersion", TRANSFER_FORMAT_VERSION)
        put("exportedAt", System.currentTimeMillis())
        if (settings != null) {
            put("settings", buildJsonObject {
                put("themeMode", settings.themeMode)
                settings.appSettings.forEach { (key, value) -> put(key, value) }
            })
        }
        put("document", transferJson.parseToJsonElement(RuleJson.encode(document)))
    }

private fun commandDocument(state: AppState, cmd: Cmd): RuleDocument {
    // A command that calls another command is not usable on its own. Export the transitive call
    // closure so importing the file cannot produce a dangling reference.
    val included = LinkedHashMap<String, Cmd>()
    fun add(command: Cmd) {
        val key = command.title.trim()
        if (included.putIfAbsent(key, command) != null) return
        callTargets(command).forEach { target ->
            (state.autoCmds + state.oneTaps).firstOrNull { it.title.trim() == target }?.let(::add)
        }
    }
    add(cmd)
    val commands = included.values.toList()
    val ruleIds = commands.mapNotNull { command ->
        state.engineUi.presentation.entries.firstOrNull { it.value.legacyId == command.id }?.key
    }
    val presentation = ruleIds.mapNotNull { ruleId ->
        state.engineUi.presentation[ruleId]?.let { ruleId to it }
    }.toMap()
    val knownGlobals = state.engineGlobals.keys + state.engineGlobalMeta.keys
    val usedGlobals = usedGlobalNames(state, commands, knownGlobals)
    val exportedRules = ruleIds.mapNotNull { id -> state.engineRules.firstOrNull { it.id == id } }
        .map { rule ->
            rule.copy(
                locals = rule.locals.map { local ->
                    if (!local.secret) local else local.copy(initial = blankInitialJson(local.type))
                },
            )
        }
    return PersistedAppState(
        autoCmds = commands.filter { it.auto }.map { it.copy(userCategoryId = null) },
        oneTaps = commands.filterNot { it.auto }.map { it.copy(userCategoryId = null) },
        logs = emptyList(),
        running = state.running,
        mode = state.mode,
        engineRules = exportedRules,
        engineUi = state.engineUi.copy(logs = emptyList(), categories = emptyList(),
            presentation = presentation.mapValues { (_, p) -> p.copy(userCategoryId = null) }),
        engineGlobals = emptyMap(),
        engineGlobalMeta = state.engineGlobalMeta.filterKeys { it in usedGlobals },
    ).toRuleDocument()
}

/** Names referenced by `action.run_rule`, including nested blocks and branches. */
private fun callTargets(command: Cmd): List<String> {
    val targets = linkedSetOf<String>()
    fun walk(item: CommandItem) {
        if (item.typeId == "action.run_rule") {
            RunRuleParameter.fromDisplay(item.parameter).target.trim().takeIf { it.isNotEmpty() }?.let(targets::add)
        }
        item.children.forEach(::walk)
        item.conditions.forEach(::walk)
        item.branches.forEach { branch ->
            branch.children.forEach(::walk)
            branch.conditions.forEach(::walk)
        }
    }
    command.actions.forEach(::walk)
    return targets.toList()
}

/**
 * A single-command export only declares globals that the command actually references.
 * The scan uses the engine's own token lexer: `{global.x}` and an unshadowed `{x}` reach the
 * global, `{{x}}` is a literal, and a rule-local `x` hides the global of the same name.
 */
private fun usedGlobalNames(state: AppState, commands: List<Cmd>, candidates: Set<String>): Set<String> {
    fun localNames(command: Cmd): Set<String> {
        val ruleId = state.engineUi.presentation.entries.firstOrNull { it.value.legacyId == command.id }?.key
        return state.engineRules.firstOrNull { it.id == ruleId }?.locals.orEmpty()
            .mapTo(mutableSetOf()) { it.name }
    }
    val names = linkedSetOf<String>()
    for (command in commands) {
        val locals = localNames(command)
        val parameters = (command.triggers + command.conditions + command.actions).allItems().map { it.parameter }
        for (text in parameters) {
            for (reference in ParamTemplate.references(text)) {
                when (reference.scope) {
                    // Only an explicit global scope or a bare name that no local shadows is global.
                    "global" -> if (reference.name in candidates) names += reference.name
                    null -> if (reference.name in candidates && reference.name !in locals) names += reference.name
                    else -> Unit
                }
            }
        }
    }
    return names
}

/** Retired pre-release trigger that [CommandStore.load] refuses to read. */
private fun RuleComponent.isRetiredMethodHook(): Boolean =
    type == "trigger.method_hook" ||
        children.any { it.isRetiredMethodHook() } ||
        branches.any { branch -> branch.children.any { it.isRetiredMethodHook() } }

private fun RuleDocument.hasRetiredMethodHookTrigger(): Boolean =
    rules.any { rule ->
        (rule.triggers + rule.conditions + rule.actions).any { it.isRetiredMethodHook() }
    }

/**
 * 有界读取导入文件：先按 UTF-8 最多 4 字节/字符截断，再用严格解码器校验。
 * 不能在 readText() 之后再检查长度——那已经把整个文件放进内存了。
 */
internal fun readImportText(input: java.io.InputStream, maxChars: Int = MAX_TRANSFER_CHARS): String {
    val maxBytes = maxChars.toLong() * 4L + 4L
    val collected = java.io.ByteArrayOutputStream()
    val chunk = ByteArray(16 * 1024)
    var total = 0L
    while (true) {
        val read = input.read(chunk)
        if (read < 0) break
        total += read
        require(total <= maxBytes) { "文件过大" }
        collected.write(chunk, 0, read)
    }
    val decoder = Charsets.UTF_8.newDecoder()
        .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
        .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
    val text = decoder.decode(java.nio.ByteBuffer.wrap(collected.toByteArray())).toString()
    require(text.length <= maxChars) { "文件过大" }
    return text
}

internal fun parseImport(text: String, state: AppState, context: Context? = null): ParsedImport {
    validateTransferText(text)
    val root = transferJson.parseToJsonElement(text) as? JsonObject
        ?: throw IllegalArgumentException("文件内容不是 JSON 对象")
    val format = root["format"]?.jsonPrimitive?.contentOrNull
    return when (format) {
        COMMAND_FILE_FORMAT -> {
            require(root["formatVersion"]?.jsonPrimitive?.intOrNull == TRANSFER_FORMAT_VERSION) {
                "不支持的导入格式版本"
            }
            buildParsed(ImportKind.COMMAND, documentField(root), state, null, context)
        }
        BACKUP_FILE_FORMAT -> {
            require(root["formatVersion"]?.jsonPrimitive?.intOrNull == TRANSFER_FORMAT_VERSION) {
                "不支持的备份格式版本"
            }
            val settings = (root["settings"] as? JsonObject)?.let { settings ->
                BackupSettings(
                    themeMode = settings["themeMode"]?.jsonPrimitive?.contentOrNull
                        ?: ThemeMode.SYSTEM.name,
                    appSettings = settings.entries
                        .filter { it.key != "themeMode" && it.value is JsonPrimitive }
                        .associate { (key, value) -> key to value.jsonPrimitive.content },
                )
            }
            buildParsed(ImportKind.BACKUP, documentField(root), state, settings, context)
        }
        null -> {
            // Accept a bare RuleDocument for compatibility with hand-written/test fixtures.
            val document = transferJson.decodeFromJsonElement(RuleDocument.serializer(), root)
            buildParsed(ImportKind.COMMAND, document, state, null, context)
        }
        else -> throw IllegalArgumentException("不支持的文件格式：$format")
    }
}

private fun documentField(root: JsonObject): RuleDocument {
    val element = root["document"] ?: throw IllegalArgumentException("文件缺少指令数据")
    return transferJson.decodeFromJsonElement(RuleDocument.serializer(), element)
}

private fun buildParsed(
    kind: ImportKind,
    rawDocument: RuleDocument,
    state: AppState,
    settings: BackupSettings?,
    context: Context? = null,
): ParsedImport {
    val document = normalizeDocument(rawDocument)
    // Same policy as CommandStore.load: a document that could never be loaded again must never be
    // written. Checked on the rule document because the legacy conversion drops the retired type.
    require(!document.hasRetiredMethodHookTrigger()) {
        "文件包含已退役的方法钩子触发器，当前版本无法导入；请在新版中重新创建该规则。"
    }
    // Unknown component types and unsupported match modes would silently do nothing at runtime.
    // Reject them at the import boundary; low-level storage stays tolerant for backup/export.
    val supportIssues = RuleValidator.validateSupport(document, BuiltInComponents.registry())
    require(supportIssues.isEmpty()) {
        "文件包含当前版本不支持的配置：${supportIssues.first().message}"
    }
    val initial = document.toPersistedAppState()
    // A method-listening command is sensitive: importing never silently enables it, even in a
    // full backup. Auto commands are disabled for one-shot command imports below as well.
    fun List<Cmd>.disableMethodCallCommands(): List<Cmd> = map { command ->
        if (command.triggers.any { it.typeId == AppMethodCall.TYPE_ID }) {
            command.copy(enabled = false)
        } else {
            command
        }
    }
    val converted = PersistedAppState(
        autoCmds = initial.autoCmds.disableMethodCallCommands(),
        oneTaps = initial.oneTaps.disableMethodCallCommands(),
        logs = initial.logs,
        running = initial.running,
        mode = initial.mode,
        engineRules = initial.engineRules,
        engineUi = initial.engineUi,
        engineGlobals = initial.engineGlobals,
        engineGlobalMeta = initial.engineGlobalMeta,
    )
    val commands = converted.autoCmds + converted.oneTaps
    require(commands.isNotEmpty() || kind == ImportKind.BACKUP) { "文件不包含任何指令" }
    // Only an append import renames colliding titles. A full backup replaces the whole document,
    // so its preview must show the title the restore will actually write.
    val used = (state.autoCmds + state.oneTaps)
        .mapTo(mutableSetOf()) { it.title.trim().lowercase(Locale.ROOT) }
    val localAssessments = if (context != null) {
        runCatching { DeviceCapabilityProbe.assessmentsByType(context) }.getOrDefault(emptyMap())
    } else {
        emptyMap()
    }
    val previewCommands = commands.map { cmd ->
        val planned = if (kind == ImportKind.COMMAND) {
            uniqueCommandTitle(cmd.title, cmd.auto, used).also { used += it.trim().lowercase(Locale.ROOT) }
        } else {
            cmd.title
        }
        val ruleForCmd = document.rules.firstOrNull { rule ->
            document.ui.presentation[rule.id]?.legacyId == cmd.id || rule.name == cmd.title
        }
        val secretNames = buildList {
            ruleForCmd?.locals?.filter { it.secret }?.forEach { add(it.name) }
            document.globalMeta.filterValues { it.secret }.keys.forEach { add(it) }
        }.distinct()
        val compatIssues = if (localAssessments.isEmpty()) emptyList() else {
            val items = buildList {
                addAll(cmd.triggers.allItems())
                addAll(cmd.conditions.allItems())
                addAll(cmd.actions.allItems())
            }
            items.distinctBy { it.typeId }.mapNotNull { item ->
                val assessment = item.typeId?.let { localAssessments[it] } ?: return@mapNotNull null
                if (assessment.status == CompatStatus.UNSUPPORTED || assessment.status == CompatStatus.DEGRADED) {
                    "${assessment.name}（${assessment.summary}）"
                } else null
            }
        }
        PreviewCommand(
            title = planned,
            auto = cmd.auto,
            triggerCount = cmd.triggers.size,
            conditionCount = cmd.conditions.size,
            actionCount = cmd.actions.allItems().size,
            triggers = cmd.triggers.map { it.display },
            conditions = cmd.conditions.map { it.display },
            actions = cmd.actions.allItems().map { it.display },
            sensitive = sensitiveActions(cmd),
            rootRequired = rootOnlyActions(cmd),
            secretVariables = secretNames,
            compatIssues = compatIssues,
        )
    }
    return ParsedImport(
        kind = kind,
        document = document,
        converted = converted,
        preview = ImportPreview(
            kind = kind,
            commands = previewCommands,
            themeMode = settings?.themeMode?.let { raw ->
                ThemeMode.entries.firstOrNull { it.name == raw }
            },
        ),
        settings = settings,
    )
}

private fun normalizeDocument(document: RuleDocument): RuleDocument {
    val text = transferJson.encodeToString(RuleDocument.serializer(), document)
    return RuleJson.decodeWithMigration(text).document
}

/**
 * 单指令导入的合并候选：文档先写盘校验，发布时只追加新增的指令、规则与缺失元数据，
 * 因此不会取消与本次导入无关的运行中任务，也不推进文档世代或清除撤销。
 */
internal class CommandImportPlan internal constructor(
    /** 完整候选文档；只有它成功写盘并读回一致后才允许发布。 */
    val candidate: PersistedAppState,
    internal val commands: List<Cmd>,
    internal val rules: List<Rule>,
    internal val presentation: Map<String, RulePresentation>,
    internal val globalMeta: Map<String, GlobalVariableMeta>,
)

/**
 * 计算合并候选但不触碰线上文档。新 id 在这里一次性分配：后续写盘失败只会浪费编号，
 * 不会留下半合并的状态。
 */
internal fun AppState.planCommandImport(parsed: ParsedImport): CommandImportPlan {
    require(parsed.kind == ImportKind.COMMAND) { "这不是指令文件" }
    val current = snapshot().toRuleDocument()
    val importedState = parsed.converted
    val used = (autoCmds + oneTaps).mapTo(mutableSetOf()) { it.title.trim().lowercase(Locale.ROOT) }
    val sources = importedState.autoCmds + importedState.oneTaps
    // Allocate every title before cloning so callers can be rewritten to the imported names.
    val planned = sources.associate { source ->
        val title = uniqueCommandTitle(source.title, source.auto, used)
        used += title.trim().lowercase(Locale.ROOT)
        source.id to title
    }
    val titleMap = sources.mapNotNull { source ->
        source.title.trim().takeIf { it.isNotEmpty() }?.let { it to planned.getValue(source.id) }
    }.toMap()
    val pieces = mutableListOf<RuleDocument>()
    val clonedCommands = mutableListOf<Cmd>()
    for (source in sources) {
        val sourceRuleId = importedState.engineUi.presentation.entries
            .firstOrNull { it.value.legacyId == source.id }?.key
        val sourceRule = importedState.engineRules.firstOrNull { it.id == sourceRuleId }
        val sourceSidecar = sourceRuleId?.let { importedState.engineUi.presentation[it] }
        val newCommandId = newId()
        val plannedTitle = planned.getValue(source.id)
        val idMap = mutableMapOf<Long, Long>()
        registerItemIds(source.actions, idMap)
        registerItemIds(source.triggers, idMap)
        registerItemIds(source.conditions, idMap)
        val clonedCommand = cloneCommand(
            source, newCommandId, plannedTitle,
            enabled = if (source.auto) false else source.enabled,
            idMap = idMap,
        ).let { command -> command.copy(userCategoryId = null, actions = rewriteImportedCalls(command.actions, titleMap)) }
        val newRuleId = LegacyCommandMigration.uuidForLegacyId(newCommandId)
        val clonedRule = sourceRule?.let {
            cloneRule(it, newRuleId, plannedTitle, clonedCommand.enabled, idMap)
        }
        val clonedSidecar = sourceSidecar?.let { sidecar ->
            RulePresentation(
                category = sidecar.category,
                icon = clonedCommand.iconString,
                pinned = clonedCommand.pinned,
                lastRun = "从未",
                descriptionEdited = clonedCommand.descriptionEdited,
                legacyId = newCommandId,
                items = sidecar.items.mapNotNull { (oldId, presentation) ->
                    idMap[oldId]?.let { it to ComponentPresentation(it, presentation.icon) }
                }.toMap(),
                collapsed = sidecar.collapsed.mapNotNull(idMap::get),
            )
        }
        val tempUi = RuleUiMetadata(
            presentation = if (clonedRule != null && clonedSidecar != null) {
                mapOf(newRuleId to clonedSidecar)
            } else emptyMap(),
        )
        clonedCommands += clonedCommand
        pieces += PersistedAppState(
            autoCmds = if (clonedCommand.auto) listOf(clonedCommand) else emptyList(),
            oneTaps = if (clonedCommand.auto) emptyList() else listOf(clonedCommand),
            logs = emptyList(),
            running = running,
            mode = mode,
            engineRules = listOfNotNull(clonedRule),
            engineUi = tempUi,
            engineGlobals = emptyMap(),
            engineGlobalMeta = importedState.engineGlobalMeta,
        ).toRuleDocument()
    }
    val importedMeta = pieces.flatMap { piece -> piece.globalMeta.entries }
        .associate { (name, meta) -> name to meta }
    val merged = current.copy(
        rules = current.rules + pieces.flatMap { it.rules },
        globalMeta = importedMeta + current.globalMeta,
        ui = current.ui.copy(
            presentation = current.ui.presentation + pieces.flatMap { it.ui.presentation.entries }
                .associate { it.key to it.value },
        ),
    )
    val candidate = merged.toPersistedAppState()
    // The round-trip may allocate ids of its own; the next live allocation must clear them.
    reserveIds(candidate)
    return CommandImportPlan(
        candidate = candidate,
        commands = clonedCommands,
        // Read the canonical rule and sidecar back from the piece: a source without a stored
        // rule still gets one synthesized by the document mapper, and the live append must
        // carry exactly the rule the persisted candidate has.
        rules = pieces.flatMap { it.rules },
        presentation = pieces.flatMap { it.ui.presentation.entries }.associate { it.key to it.value },
        // Existing declarations and notes always win; only missing metadata is appended.
        globalMeta = importedMeta.filterKeys { it !in engineGlobalMeta },
    )
}

/** 追加发布：只扩展文档，保留执行标记、文档世代与撤销记录。 */
internal fun AppState.publishCommandImport(plan: CommandImportPlan) {
    autoCmds.addAll(plan.commands.filter { it.auto })
    oneTaps.addAll(plan.commands.filterNot { it.auto })
    engineRules = engineRules + plan.rules
    engineUi = engineUi.copy(presentation = engineUi.presentation + plan.presentation)
    engineGlobalMeta = plan.globalMeta + engineGlobalMeta
}

/** 内存内合并；设置页必须走 [commitCommandImport]，先落盘再发布。 */
internal fun AppState.applyCommandImport(parsed: ParsedImport) =
    publishCommandImport(planCommandImport(parsed))

/**
 * 设置页的单指令导入入口：先串行写盘并读回校验，成功后才发布，页面也才报告成功。
 * 读取保护状态下直接拒绝，绝不覆盖不可读的原文件。
 */
internal suspend fun AppRuntime.commitCommandImport(
    state: AppState,
    parsed: ParsedImport,
    beforePublish: () -> Unit = {},
) {
    require(parsed.kind == ImportKind.COMMAND) { "这不是指令文件" }
    check(canSaveNow) { PROTECTED_IMPORT_MESSAGE }
    val plan = state.planCommandImport(parsed)
    commitAppend(plan.candidate, beforePublish = beforePublish) {
        state.publishCommandImport(plan)
    }
}

/** Re-points imported `run_rule` steps after every imported command received a unique title. */
private fun rewriteImportedCalls(items: List<CommandItem>, titles: Map<String, String>): List<CommandItem> = items.map { item ->
    val parameter = if (item.typeId == "action.run_rule") {
        val call = RunRuleParameter.fromDisplay(item.parameter)
        titles[call.target.trim()]?.let { call.copy(target = it).display() } ?: item.parameter
    } else item.parameter
    item.copy(
        parameter = parameter,
        children = rewriteImportedCalls(item.children, titles),
        conditions = rewriteImportedCalls(item.conditions, titles),
        branches = item.branches.map { branch ->
            branch.copy(
                children = rewriteImportedCalls(branch.children, titles),
                conditions = rewriteImportedCalls(branch.conditions, titles),
            )
        },
    )
}

/**
 * A restore is data import, not consent to run it. Automatic rules, the engine and background
 * capabilities from the file start disabled; the user re-enables them explicitly afterwards.
 */
internal fun PersistedAppState.disarmedAfterRestore(): PersistedAppState = PersistedAppState(
    autoCmds = autoCmds.map { it.copy(enabled = false) },
    oneTaps = oneTaps,
    logs = logs,
    running = false,
    mode = mode,
    engineRules = engineRules,
    engineUi = engineUi.copy(running = false),
    engineGlobals = engineGlobals,
    engineGlobalMeta = engineGlobalMeta,
)

/**
 * Restores a full backup after writing the current in-memory snapshot to a safety file. The
 * document has already been validated and converted by [parseImport].
 */
internal fun restoreBackup(context: Context, state: AppState, parsed: ParsedImport): File =
    restoreBackup(
        state,
        parsed,
        File(context.filesDir, "backups"),
        exportBackupJson(state, AppearanceSettings.read(context), readBackupAppSettings(context)),
    )

internal fun restoreBackup(
    state: AppState,
    parsed: ParsedImport,
    backupFolder: File,
    now: () -> Long = System::currentTimeMillis,
    newId: () -> String = { java.util.UUID.randomUUID().toString() },
    readBack: (File) -> ByteArray = File::readBytes,
): File = restoreBackup(state, parsed, backupFolder, exportBackupJson(state, ThemeMode.SYSTEM), now, newId, readBack)

private fun restoreBackup(
    state: AppState,
    parsed: ParsedImport,
    backupFolder: File,
    safetyText: String,
    now: () -> Long = System::currentTimeMillis,
    newId: () -> String = { java.util.UUID.randomUUID().toString() },
    readBack: (File) -> ByteArray = File::readBytes,
): File {
    require(parsed.kind == ImportKind.BACKUP) { "这不是备份文件" }
    val safety = writeSafetyBackup(backupFolder, safetyText, now, newId, readBack)
    state.replaceWith(parsed.converted)
    return safety
}

/**
 * Immutable inputs for the pre-restore safety copy. Captured on the caller's thread so that the
 * blocking serialization, write and read-back pass never has to read live state from a worker.
 */
internal class RestoreSafetyInput internal constructor(
    internal val snapshot: PersistedAppState,
    internal val themeMode: ThemeMode,
    internal val appSettings: Map<String, String>,
)

/** Captures the safety-copy inputs without writing anything; safe to call on the main thread. */
internal fun restoreSafetyInput(context: Context, state: AppState): RestoreSafetyInput =
    RestoreSafetyInput(
        snapshot = state.snapshot(),
        themeMode = AppearanceSettings.read(context),
        appSettings = readBackupAppSettings(context),
    )

/**
 * Serializes, writes and byte-verifies the pre-restore safety copy. This performs blocking disk
 * I/O and must be called from a worker dispatcher, never from the Compose main thread.
 */
internal fun writeRestoreSafety(folder: File, input: RestoreSafetyInput): File =
    writeSafetyBackup(
        folder,
        exportBackupJson(input.snapshot, input.themeMode, input.appSettings),
        System::currentTimeMillis,
        { java.util.UUID.randomUUID().toString() },
        File::readBytes,
    )

private fun writeSafetyBackup(folder: File, text: String, now: () -> Long, newId: () -> String, readBack: (File) -> ByteArray): File {
    check(folder.exists() || folder.mkdirs()) { "无法创建备份目录" }
    val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date(now()))
    repeat(32) {
        val file = File(folder, "before-restore-$stamp-${newId()}.json")
        if (!file.createNewFile()) return@repeat
        val atomic = android.util.AtomicFile(file)
        var stream: java.io.FileOutputStream? = null
        try {
            stream = atomic.startWrite()
            stream.write(text.toByteArray(Charsets.UTF_8))
            atomic.finishWrite(stream)
            check(readBack(file).contentEquals(text.toByteArray(Charsets.UTF_8))) { "安全副本校验失败，已取消恢复" }
            return file
        } catch (failure: Throwable) {
            runCatching { atomic.failWrite(stream) }
            runCatching { atomic.delete() }
            throw failure
        }
    }
    error("无法创建不重复的安全副本")
}

internal fun listSafetyBackups(folder: File, @Suppress("UNUSED_PARAMETER") state: AppState): List<File> =
    folder.listFiles().orEmpty()
        .filter { file ->
            file.isFile && file.name.startsWith("before-restore-") && file.extension == "json" &&
                file.canonicalFile.parentFile == folder.canonicalFile &&
                isReadableSafetyBackupHeader(file)
        }
        .sortedWith(compareByDescending<File> { it.lastModified() }.thenByDescending { it.name })

/**
 * Lightweight backup list filter: checks file size, JSON nesting, and top-level backup envelope
 * (`format == BACKUP_FILE_FORMAT`, supported `formatVersion`, and `document` object) without
 * decoding and migrating every rule tree until the user actually selects a copy to preview.
 */
private fun isReadableSafetyBackupHeader(file: File): Boolean = runCatching {
    val text = file.bufferedReader(Charsets.UTF_8).use { reader ->
        val sb = StringBuilder()
        val buffer = CharArray(8192)
        while (true) {
            val count = reader.read(buffer)
            if (count < 0) break
            require(sb.length + count <= MAX_TRANSFER_CHARS) { "文件过大" }
            sb.append(buffer, 0, count)
        }
        sb.toString()
    }
    validateTransferText(text)
    val root = transferJson.parseToJsonElement(text) as? JsonObject ?: return false
    root["format"]?.jsonPrimitive?.contentOrNull == BACKUP_FILE_FORMAT &&
        root["formatVersion"]?.jsonPrimitive?.intOrNull == TRANSFER_FORMAT_VERSION &&
        root["document"] is JsonObject
}.getOrDefault(false)

internal fun readSafetyBackup(file: File, state: AppState): ParsedImport {
    val text = file.bufferedReader(Charsets.UTF_8).use { reader ->
        val text = StringBuilder()
        val buffer = CharArray(8192)
        while (true) {
            val count = reader.read(buffer)
            if (count < 0) break
            require(text.length + count <= MAX_TRANSFER_CHARS) { "文件过大" }
            text.append(buffer, 0, count)
        }
        text.toString()
    }
    return parseImport(text, state).also { require(it.kind == ImportKind.BACKUP) { "这不是完整备份文件" } }
}

private fun validateTransferText(text: String) {
    require(text.length <= MAX_TRANSFER_CHARS) { "文件过大" }
    var depth = 0
    var quote = '\u0000'
    var escaped = false
    for (char in text) {
        if (quote != '\u0000') {
            if (escaped) escaped = false
            else if (char == '\\') escaped = true
            else if (char == quote) quote = '\u0000'
        } else when (char) {
            '"' -> quote = char
            '{', '[' -> {
                depth++
                require(depth <= MAX_TRANSFER_DEPTH) { "文件嵌套过深" }
            }
            '}', ']' -> depth--
        }
    }
    require(depth == 0) { "文件 JSON 结构不完整" }
}

private fun sensitiveActions(cmd: Cmd): List<String> {
    val methodCall = cmd.triggers
        .filter { it.typeId == AppMethodCall.TYPE_ID }
        .map { "应用方法调用（敏感：会在其他应用内监听方法）" }
    val registry = com.flowglass.engine.BuiltInComponents.registry()
    val allConditions = buildList {
        addAll(cmd.conditions)
        fun collectConditions(items: List<CommandItem>) {
            for (item in items) {
                addAll(item.conditions)
                collectConditions(item.children)
                item.branches.forEach { branch ->
                    addAll(branch.conditions)
                    collectConditions(branch.children)
                }
            }
        }
        collectConditions(cmd.actions)
    }
    val sensitiveConditions = allConditions.mapNotNull { item ->
        if (item.typeId == "condition.js_expression") {
            registry.find(item.typeId)?.name ?: "JavaScript 表达式"
        } else null
    }.distinct()
    val sensitiveOps = cmd.actions.allItems().mapNotNull { item ->
        val meta = item.typeId?.let(registry::find) ?: return@mapNotNull null
        val rootOnly = meta.supports.any {
            it.layer == com.flowglass.engine.ExecutionLayer.ROOT
        } && meta.supports.none { it.layer == com.flowglass.engine.ExecutionLayer.NORMAL }
        val dangerous = item.typeId in setOf(
            "action.root_shell", "action.http_request", "action.run_rule", "action.script",
            "action.java_code", "action.send_sms", "action.make_call", "action.share_content",
            "action.download_file",
        ) || rootOnly
        if (dangerous) meta.name else null
    }.distinct()
    return (methodCall + sensitiveConditions + sensitiveOps).distinct()
}

/** Root-only means there is no NORMAL implementation declared by the new layer framework. */
private fun rootOnlyActions(cmd: Cmd): List<String> {
    val registry = com.flowglass.engine.BuiltInComponents.registry()
    return cmd.actions.allItems().mapNotNull { item ->
        val meta = item.typeId?.let(registry::find) ?: return@mapNotNull null
        val rootOnly = meta.supports.any { it.layer == com.flowglass.engine.ExecutionLayer.ROOT } &&
            meta.supports.none { it.layer == com.flowglass.engine.ExecutionLayer.NORMAL }
        if (rootOnly) meta.name else null
    }.distinct()
}

/**
 * App-local settings that are safe and useful to move with a backup. Root authorization is
 * deliberately absent: it belongs to the device's root manager and must be granted again.
 */
internal fun readBackupAppSettings(context: Context): Map<String, String> {
    val out = linkedMapOf<String, String>()
    val keep = context.getSharedPreferences("keepalive", Context.MODE_PRIVATE)
    val fgsKey = com.flowglass.demo.system.KeepAlive.KEY_FGS
    if (keep.contains(fgsKey)) out["keepalive.$fgsKey"] = keep.getBoolean(fgsKey, false).toString()
    out["system_hook.enabled"] =
        com.flowglass.demo.system.SystemHookSettings.isEnabled(context).toString()
    val quickPanels = com.flowglass.demo.system.quickpanel.QuickPanelStore.load(context)
    if (quickPanels.isNotEmpty()) {
        out["quick_panels.v1"] =
            com.flowglass.demo.system.quickpanel.QuickPanelStore.encodeForBackup(quickPanels)
    }
    val quickTiles = com.flowglass.demo.system.quicktile.QuickTileStore.loadAll(context)
    if (quickTiles.any { it.isCustomized || it.enabled != com.flowglass.demo.system.quicktile.QuickTileSlotConfig.defaultEnabled(it.slot) }) {
        out["quick_tiles.v1"] =
            com.flowglass.demo.system.quicktile.QuickTileStore.encodeForBackup(quickTiles)
    }
    return out
}

internal fun applyBackupAppSettings(
    context: Context,
    settings: Map<String, String>,
    includeBackground: Boolean = false,
) {
    // Non-privileged UI presets restore cleanly without granting background or hook execution.
    settings["quick_panels.v1"]?.let { raw ->
        com.flowglass.demo.system.quickpanel.QuickPanelStore.decodeFromBackup(raw)?.let { panels ->
            com.flowglass.demo.system.quickpanel.QuickPanelStore.save(context, panels)
        }
    }
    settings["quick_tiles.v1"]?.let { raw ->
        com.flowglass.demo.system.quicktile.QuickTileStore.decodeFromBackup(raw)?.let { tiles ->
            com.flowglass.demo.system.quicktile.QuickTileCoordinator.applyAllFromBackup(context, tiles)
        }
    }
    if (!includeBackground) return
    val fgsKey = com.flowglass.demo.system.KeepAlive.KEY_FGS
    settings["keepalive.$fgsKey"]?.toBooleanStrictOrNull()?.let {
        com.flowglass.demo.system.KeepAlive.set(context, fgsKey, it)
    }
    settings["system_hook.enabled"]?.toBooleanStrictOrNull()?.let {
        com.flowglass.demo.system.SystemHookSettings.setEnabled(context, it)
    }
}

internal fun uniqueCommandTitle(base: String, auto: Boolean, used: MutableSet<String>): String {
    val clean = base.trim().ifBlank { if (auto) "未命名指令" else "未命名一键指令" }
    if (clean.lowercase(Locale.ROOT) !in used) return clean
    var index = 1
    while (true) {
        val suffix = if (index == 1) "（导入）" else "（导入 $index）"
        val candidate = clean + suffix
        if (candidate.lowercase(Locale.ROOT) !in used) return candidate
        index++
        check(index < 10_000) { "名称冲突过多" }
    }
}

private fun registerItemIds(items: List<CommandItem>, map: MutableMap<Long, Long>) {
    for (item in items) {
        map[item.id] = newId()
        registerItemIds(item.conditions, map)
        registerItemIds(item.children, map)
        for (branch in item.branches) {
            registerItemIds(branch.conditions, map)
            registerItemIds(branch.children, map)
        }
    }
}

private fun cloneCommand(
    source: Cmd,
    id: Long,
    title: String,
    enabled: Boolean,
    idMap: Map<Long, Long>,
): Cmd {
    fun items(values: List<CommandItem>): List<CommandItem> = values.map { item ->
        item.copy(
            id = idMap[item.id] ?: newId(),
            conditions = items(item.conditions),
            children = items(item.children),
            branches = item.branches.map { branch ->
                CommandBranch(
                    children = items(branch.children),
                    conditions = items(branch.conditions),
                    caseValue = branch.caseValue,
                )
            },
        )
    }
    return source.copy(
        id = id,
        title = title,
        enabled = enabled,
        pinned = false,
        lastRun = "从未",
        triggers = items(source.triggers),
        conditions = items(source.conditions),
        actions = items(source.actions),
    )
}

private fun cloneRule(
    source: Rule,
    id: String,
    name: String,
    enabled: Boolean,
    idMap: Map<Long, Long>,
): Rule {
    fun components(values: List<RuleComponent>): List<RuleComponent> = values.map { component ->
        component.copy(
            id = component.id?.let { idMap[it] },
            conditions = components(component.conditions),
            children = components(component.children),
            branches = component.branches.map { branch ->
                RuleBranch(
                    conditions = components(branch.conditions),
                    children = components(branch.children),
                    caseValue = branch.caseValue,
                )
            },
        )
    }
    return source.copy(
        id = id,
        name = name,
        enabled = enabled,
        triggers = components(source.triggers),
        conditions = components(source.conditions),
        actions = components(source.actions),
    )
}

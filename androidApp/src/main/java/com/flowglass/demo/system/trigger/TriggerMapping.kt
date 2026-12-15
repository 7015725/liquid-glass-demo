package com.flowglass.demo.system.trigger

import com.flowglass.demo.ui.AppState
import com.flowglass.demo.ui.Cmd
import com.flowglass.demo.ui.CommandItem
import com.flowglass.demo.ui.allItems
import com.flowglass.engine.BuiltInComponents
import com.flowglass.engine.LegacyCommandMigration
import com.flowglass.engine.ParameterCodec
import com.flowglass.engine.trigger.SystemActionWhitelist
import com.flowglass.engine.trigger.SystemRuleEntry
import com.flowglass.engine.trigger.TriggerComponent
import com.flowglass.engine.trigger.TriggerRule
import com.flowglass.engine.trigger.TriggerTypes
import com.flowglass.engine.trigger.toEntry

private val componentRegistry = BuiltInComponents.registry()

internal fun Cmd.toTriggerRule(): TriggerRule = TriggerRule(
    id = LegacyCommandMigration.uuidForLegacyId(id),
    cmdId = id,
    name = title,
    enabled = enabled,
    triggers = triggers.map { it.toTriggerComponent() },
    conditions = conditions.map { it.toTriggerComponent() },
    // Block conditions are evaluated by the block executor, not the rule-level pass; carry them
    // separately so subscription scans (PROCESS family, watched packages) can still see them.
    nestedConditions = actions.allItems().asSequence()
        .filter { it.typeId?.startsWith("condition.") == true }
        .map { it.toTriggerComponent() }
        .toList(),
    permissions = enabledRulePermissions(triggers, conditions, actions),
    triggerMatch = triggerMatch,
    conditionMatch = conditionMatch,
    runMode = runMode,
)

internal fun Cmd.toQuitTriggerRule(): TriggerRule? {
    if (!quit.enabled) return null
    val activeTriggers = quit.triggers.filter { it.enabled }
    if (activeTriggers.isEmpty()) return null
    // Auto commands only listen for quit while the parent rule itself is enabled;
    // manual commands have no enable switch so their quit rule is active whenever quit.enabled.
    val effectiveEnabled = if (auto) enabled else true
    return TriggerRule(
        id = "${LegacyCommandMigration.uuidForLegacyId(id)}#quit",
        cmdId = id,
        name = "$title · 退出指令",
        enabled = effectiveEnabled,
        triggers = quit.triggers.map { it.toTriggerComponent() },
        conditions = quit.conditions.map { it.toTriggerComponent() },
        nestedConditions = quit.actions.allItems().asSequence()
            .filter { it.typeId?.startsWith("condition.") == true }
            .map { it.toTriggerComponent() }
            .toList(),
        permissions = enabledRulePermissions(quit.triggers, quit.conditions, quit.actions),
        triggerMatch = com.flowglass.engine.MatchSpec(mode = com.flowglass.engine.MatchMode.ANY),
        conditionMatch = quit.conditionMatch,
        runMode = com.flowglass.engine.RunMode.PARALLEL,
        isQuitRule = true,
    )
}

private fun enabledRulePermissions(
    triggers: List<CommandItem>,
    conditions: List<CommandItem>,
    actions: List<CommandItem>,
): List<String> = (triggers + conditions + actions)
    .asSequence()
    .filter { it.enabled }
    .flatMap { collectEnabledItems(it) }
    .mapNotNull { item -> item.typeId?.let(componentRegistry::find) }
    .flatMap { it.permissions }
    .distinct()
    .toList()

private fun collectEnabledItems(item: CommandItem): Sequence<CommandItem> = sequence {
    if (!item.enabled) return@sequence
    yield(item)
    for (child in item.conditions) {
        if (child.enabled) yieldAll(collectEnabledItems(child))
    }
    for (child in item.children) {
        if (child.enabled) yieldAll(collectEnabledItems(child))
    }
    for (branch in item.branches) {
        for (child in branch.conditions) {
            if (child.enabled) yieldAll(collectEnabledItems(child))
        }
        for (child in branch.children) {
            if (child.enabled) yieldAll(collectEnabledItems(child))
        }
    }
}

internal fun CommandItem.toTriggerComponent(): TriggerComponent {
    val type = this.typeId
    val meta = type?.let(componentRegistry::find)
    val parsed = meta?.let { runCatching { ParameterCodec.parseComponent(it, parameter) }.getOrNull() }
    return TriggerComponent(
        typeId = if (meta != null && parsed != null) meta.typeId else "legacy.unknown",
        name = meta?.name ?: name,
        itemId = id,
        params = parsed.orEmpty(),
        outputs = outputs,
        invert = invert,
        enabled = enabled,
    )
}

/**
 * Snapshot entry for the system-side runtime. Actions are kept flat and top-level for now; the
 * nested if/loop tree is a P2 concern and is not part of the channel this phase builds.
 */
internal fun Cmd.toSystemRuleEntry(): SystemRuleEntry = SystemRuleEntry(
    id = LegacyCommandMigration.uuidForLegacyId(id),
    cmdId = id,
    name = title,
    enabled = enabled,
    triggers = triggers.map { it.toTriggerComponent().toEntry() },
    conditions = conditions.map { it.toTriggerComponent().toEntry() },
    actions = actions.map { item ->
        item.toTriggerComponent().toEntry().copy(onError = item.onError)
    },
    permissions = enabledRulePermissions(triggers, conditions, actions),
    triggerMatch = triggerMatch,
    conditionMatch = conditionMatch,
    runMode = runMode,
    requiresAppSide = actionMode != com.flowglass.engine.ActionExecutionMode.SERIAL ||
        ruleConcurrency != com.flowglass.engine.RuleConcurrency.ASYNC ||
        quit.enabled ||
        !hooks.isEmpty,
).let { entry -> entry.copy(executionSide = SystemActionWhitelist.resolve(entry, executionSide)) }

internal fun Cmd.hasSupportedTrigger(): Boolean = triggers.any {
    com.flowglass.engine.trigger.TriggerTypes.sourceOf(it.typeId.orEmpty()) != null
}

internal fun Cmd.hasUnsupportedTrigger(): Boolean = triggers.any {
    val type = it.typeId.orEmpty()
    type.isNotEmpty() && com.flowglass.engine.trigger.TriggerTypes.sourceOf(type) == null
}

/** True only when a location trigger can actually listen: enabled and all permissions granted. */
internal fun AppState.hasEligibleLocationTrigger(context: android.content.Context): Boolean =
    running && autoCmds.any { cmd ->
        cmd.enabled && cmd.toTriggerRule().let { rule ->
            rule.permissionsGranted(context) && rule.triggers.any {
                it.enabled && (it.typeId == TriggerTypes.LOCATION_ENTER || it.typeId == TriggerTypes.LOCATION_EXIT)
            }
        }
    }

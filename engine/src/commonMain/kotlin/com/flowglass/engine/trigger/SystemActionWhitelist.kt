package com.flowglass.engine.trigger

/**
 * The single source of truth for "can this rule run in system_server".
 *
 * Both sides import it: the app uses it to decide whether to leave a rule to the system, and the
 * system runtime uses it to refuse anything else. Keeping one list prevents the two sides from
 * disagreeing and running a rule twice or not at all.
 */
object SystemActionWhitelist {

    val supported: Set<String> = setOf(
        "action.delay",
        "action.global_action",
        "action.launch_app",
        "action.set_volume",
        "action.vibrate",
        "action.open_url",
    )

    private val keyTriggers = setOf(
        TriggerTypes.KEY_EVENT,
        TriggerTypes.KEY_ADVANCED,
        TriggerTypes.KEY_COMBINE,
    )

    fun supports(typeId: String): Boolean = typeId in supported

    /**
     * P2 scope: key triggers only. Moving other trigger families to the system side needs their
     * own event sources wired first; until then those rules stay on the app.
     */
    fun canRunOnSystem(entry: SystemRuleEntry): Boolean =
        entry.enabled &&
            entry.triggers.isNotEmpty() &&
            entry.triggers.all { it.typeId in keyTriggers } &&
            entry.actions.isNotEmpty() &&
            entry.actions.all { supports(it.typeId) }

    /** Applies the decision to an entry, preserving an explicit "system" from a future editor. */
    fun executionSideOf(entry: SystemRuleEntry): String = when {
        entry.executionSide == EXECUTION_APP && canRunOnSystem(entry) -> EXECUTION_SYSTEM
        else -> entry.executionSide
    }

    const val EXECUTION_APP = "app"
    const val EXECUTION_SYSTEM = "system"
}

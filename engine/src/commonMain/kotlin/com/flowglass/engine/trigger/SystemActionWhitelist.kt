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
        // Toast is shown by system_server itself; the rule's text is rendered with the trigger
        // outputs (e.g. 按键名称) so the common "show what happened" rules stay system-side.
        "action.toast",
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

    /**
     * Resolves the side for a rule. An explicit choice always wins; `auto` lets the whitelist
     * decide, which is how key rules land on the system side without any user action.
     */
    fun resolve(entry: SystemRuleEntry, preference: String = PREFERENCE_AUTO): String = when {
        preference == EXECUTION_APP -> EXECUTION_APP
        // An explicit "system" still needs the whitelist: a rule that cannot run there must fall
        // back to the app, otherwise both sides skip it and it never runs at all.
        canRunOnSystem(entry) -> EXECUTION_SYSTEM
        else -> EXECUTION_APP
    }

    /** Kept for callers that only have a resolved entry. */
    fun executionSideOf(entry: SystemRuleEntry): String =
        resolve(entry, if (entry.executionSide == EXECUTION_APP) PREFERENCE_AUTO else entry.executionSide)

    const val PREFERENCE_AUTO = "auto"

    const val EXECUTION_APP = "app"
    const val EXECUTION_SYSTEM = "system"
}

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
        // Toast intentionally stays on the app side: it is attributed to the app identity (window
        // token), and some ROMs cannot initialize android.widget.Toast inside system_server at all
        // (observed as ExceptionInInitializerError on ColorOS). Running it there either fails or
        // shows the wrong owner, so the whole rule falls back to the app.
    )

    private val keyTriggers = setOf(
        TriggerTypes.KEY_EVENT,
        TriggerTypes.KEY_ADVANCED,
        TriggerTypes.KEY_COMBINE,
    )

    fun supports(typeId: String): Boolean = typeId in supported

    private val systemNavigation = setOf("back", "home", "recents")

    /**
     * Conditions the system side evaluates from its own environment: clock/calendar, battery,
     * charging, DND and screen. Anything else (network, persisted variables, app-process state or
     * a future type) must keep the whole rule on the app, where the live providers exist.
     */
    private val systemConditions = setOf(
        "condition.time_range",
        "condition.weekday",
        "condition.battery_range",
        "condition.charging",
        "condition.dnd_state",
        "condition.screen_state",
    )

    private fun supportsEntry(action: SystemComponentEntry): Boolean {
        if (!supports(action.typeId)) return false
        val params = action.toTriggerComponent().params
        // SystemActionExecutor does not perform template variable expansion; keep rules with
        // variable references on the app side where the full engine evaluates them.
        val hasTemplateRef = params.values.any { element ->
            val primitive = element as? kotlinx.serialization.json.JsonPrimitive
            primitive != null && primitive.isString &&
                com.flowglass.engine.ParamTemplate.references(primitive.content).isNotEmpty()
        }
        if (hasTemplateRef) return false
        if (action.typeId == "action.launch_app") {
            val pkg = (params["package"] as? kotlinx.serialization.json.JsonPrimitive)
                ?.takeIf { it.isString }?.content.orEmpty()
            // Clone/work-profile suffix (`pkg@userId`) requires user-aware launch on the app side.
            if ('@' in pkg) return false
        }
        if (action.typeId != "action.global_action") return true
        val selected = params["action"] as? kotlinx.serialization.json.JsonPrimitive
            ?: return false
        return selected.isString && selected.content in systemNavigation
    }

    /**
     * P2 scope: key triggers only. Moving other trigger families to the system side needs their
     * own event sources wired first; until then those rules stay on the app.
     */
    fun canRunOnSystem(entry: SystemRuleEntry): Boolean {
        val activeTriggers = entry.triggers.filter { it.enabled }
        val activeActions = entry.actions.filter { it.enabled }
        return entry.enabled &&
            !entry.requiresAppSide &&
            activeTriggers.isNotEmpty() &&
            activeTriggers.all { it.typeId in keyTriggers } &&
            // Only conditions the system can evaluate accurately: the app-side runtimes own
            // network state, persisted variables, app-process state, and inverted/disabled overrides.
            entry.conditions.all { it.typeId in systemConditions && !it.invert && it.enabled } &&
            activeActions.isNotEmpty() &&
            activeActions.all(::supportsEntry)
    }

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

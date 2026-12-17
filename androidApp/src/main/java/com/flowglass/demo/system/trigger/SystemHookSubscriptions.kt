package com.flowglass.demo.system.trigger

import com.flowglass.demo.system.SystemHookSettings
import com.flowglass.demo.xposed.KeySubscriptionSpec
import com.flowglass.demo.xposed.SystemHookFamily
import com.flowglass.engine.trigger.TriggerComponent
import com.flowglass.engine.trigger.TriggerRule
import com.flowglass.engine.trigger.TriggerTypes
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive

/**
 * Translates the enabled automatic rules into the smallest hook subscription. A family is only
 * requested while a rule listens to it; process/crash additionally send a package allowlist so
 * system-server does not have to build events for unrelated apps.
 */
internal object SystemHookSubscriptions {
    /** A condition that reads the process cache; only PROCESS events can refresh it. */
    private const val APP_PROCESS_STATE = "condition.app_process_state"

    private val packageScopedTriggers = setOf(
        TriggerTypes.APP_PROCESS,
        TriggerTypes.APP_CRASH,
        TriggerTypes.MEDIA,
        TriggerTypes.FOREGROUND_SERVICE,
    )

    fun requiredFamilies(rules: List<TriggerRule>): Int {
        val fromTriggers = rules.asSequence()
            .filter { it.enabled }
            .flatMap { it.triggers.asSequence() }
            .filter { it.enabled }
            .mapNotNull { familyOf(it.typeId) }
            .fold(0) { mask, family -> mask or family.mask }
        // Conditions that read SystemEventCache (rule-level or inside blocks) also require their
        // corresponding hook families, otherwise the cache never populates.
        val fromConditions = rules.asSequence()
            .filter { it.enabled }
            .flatMap { it.conditions.asSequence() + it.nestedConditions.asSequence() }
            .filter { it.enabled }
            .mapNotNull { conditionFamilyOf(it.typeId) }
            .fold(0) { mask, family -> mask or family.mask }
        return fromTriggers or fromConditions
    }

    internal fun conditionFamilyOf(typeId: String): SystemHookFamily? = when (typeId) {
        APP_PROCESS_STATE -> SystemHookFamily.PROCESS
        "condition.foreground_app" -> SystemHookFamily.FOREGROUND
        "condition.current_activity" -> SystemHookFamily.ACTIVITY
        "condition.app_audio_focus" -> SystemHookFamily.AUDIO
        "condition.ime_visible" -> SystemHookFamily.IME
        "condition.notification_panel" -> SystemHookFamily.SHADE
        "condition.qs_tile_state" -> SystemHookFamily.QS_TILE
        else -> null
    }

    fun watchedPackages(rules: List<TriggerRule>): Set<String> {
        val enabled = rules.asSequence().filter { it.enabled }
        // Explicit process/crash/media/foreground-service targets get the 128 slots first; a
        // process condition only uses the remaining budget. Otherwise a condition on an early
        // rule can evict a later rule's explicit target.
        val explicitTargets = enabled
            .flatMap { it.triggers.asSequence() }
            .filter { it.enabled && it.typeId in packageScopedTriggers }
            .mapNotNull { it.params["package"]?.toString()?.trim('"') }
            .filter { it.isNotBlank() }
        val conditionTargets = enabled
            .flatMap { it.processConditionComponents() }
            .mapNotNull { it.params["package"]?.toString()?.trim('"') }
            .filter { it.isNotBlank() }
        return SystemHookSettings.normalizeWatched(
            explicitTargets.toList() + conditionTargets.toList()
        )
    }

    /**
     * True when an enabled process trigger deliberately omits its package filter. The hook then
     * skips the package allowlist for PROCESS only; crash/media/foreground-service still require
     * explicit targets.
     */
    fun watchAllProcess(rules: List<TriggerRule>): Boolean =
        rules.asSequence()
            .filter { it.enabled }
            .flatMap { it.triggers.asSequence() }
            .any { trigger ->
                trigger.enabled && trigger.typeId == TriggerTypes.APP_PROCESS &&
                    trigger.params["package"]?.toString()?.trim('"').isNullOrBlank()
            }

    /** Conditions that read the process cache, at rule level or inside a block. */
    private fun TriggerRule.processConditionComponents(): Sequence<TriggerComponent> =
        (conditions.asSequence() + nestedConditions.asSequence())
            .filter { it.enabled && it.typeId == APP_PROCESS_STATE }

    /**
     * The key allowlist for the system hook. Only keys an enabled rule actually listens to are
     * requested; the hook drops every other key without starting a timer.
     */
    fun requiredKeys(rules: List<TriggerRule>, priorityRuleIds: Set<String> = emptySet()): String {
        val plan = keyPlan(rules, priorityRuleIds)
        return KeySubscriptionSpec.encode(plan.specs, plan.priorityCodes)
    }

    /** Codes actually admitted by the 16-slot key budget; rules using others must not listen. */
    fun admittedKeyCodes(rules: List<TriggerRule>, priorityRuleIds: Set<String> = emptySet()): Set<Int> {
        val plan = keyPlan(rules, priorityRuleIds)
        return KeySubscriptionSpec.admittedCodes(plan.specs, plan.priorityCodes)
    }

    /** All key codes a rule listens to, used to keep unadmitted rules out of the listening set. */
    fun keyCodes(rule: TriggerRule): Set<Int> = keyPlan(listOf(rule), emptySet()).specs.keys

    private data class KeyPlan(val specs: Map<Int, Int>, val priorityCodes: Set<Int>)

    private fun keyPlan(rules: List<TriggerRule>, priorityRuleIds: Set<String>): KeyPlan {
        val specs = sortedMapOf<Int, Int>()
        val priorityCodes = mutableSetOf<Int>()
        fun add(raw: JsonElement?, bit: Int, priority: Boolean) {
            val code = (raw as? JsonPrimitive)?.content?.toIntOrNull()
                ?.takeIf { it in 1..KeySubscriptionSpec.MAX_CODE } ?: return
            specs[code] = (specs[code] ?: 0) or bit
            if (priority) priorityCodes += code
        }
        rules.asSequence()
            .filter { it.enabled }
            .forEach { rule ->
                val priority = rule.id in priorityRuleIds
                rule.triggers.filter { it.enabled }.forEach { trigger ->
                    when (trigger.typeId) {
                        TriggerTypes.KEY_EVENT ->
                            add(
                                trigger.params["keyCode"],
                                KeySubscriptionSpec.PLAIN or interceptBit(trigger.params),
                                priority,
                            )
                        TriggerTypes.KEY_ADVANCED ->
                            add(
                                trigger.params["keyCode"],
                                gestureBit(trigger.params["gesture"]) or interceptBit(trigger.params),
                                priority,
                            )
                        TriggerTypes.KEY_COMBINE -> {
                            add(trigger.params["keyCode1"], KeySubscriptionSpec.COMBINE, priority)
                            add(trigger.params["keyCode2"], KeySubscriptionSpec.COMBINE, priority)
                        }
                    }
                }
            }
        return KeyPlan(specs, priorityCodes)
    }

    /** The rule asked to swallow this key; the hook only honours it for the PWM entry. */
    private fun interceptBit(params: Map<String, JsonElement>): Int =
        if ((params["intercept"] as? JsonPrimitive)?.content == "on") {
            KeySubscriptionSpec.INTERCEPT
        } else {
            0
        }

    private fun gestureBit(raw: JsonElement?): Int =
        when ((raw as? JsonPrimitive)?.content) {
            "double" -> KeySubscriptionSpec.DOUBLE
            "triple" -> KeySubscriptionSpec.TRIPLE
            "long" -> KeySubscriptionSpec.LONG
            else -> KeySubscriptionSpec.SINGLE
        }

    internal fun familyOf(typeId: String): SystemHookFamily? = when (typeId) {
        TriggerTypes.APP_FOREGROUND, TriggerTypes.APP_FOREGROUND_ANY -> SystemHookFamily.FOREGROUND
        TriggerTypes.APP_PROCESS -> SystemHookFamily.PROCESS
        TriggerTypes.APP_CRASH -> SystemHookFamily.CRASH
        TriggerTypes.ACTIVITY -> SystemHookFamily.ACTIVITY
        TriggerTypes.TASK_REMOVED -> SystemHookFamily.TASK
        TriggerTypes.AUDIO_FOCUS -> SystemHookFamily.AUDIO
        TriggerTypes.IME_VISIBILITY -> SystemHookFamily.IME
        TriggerTypes.BACK_NAV_START, TriggerTypes.BACK_NAV_DONE -> SystemHookFamily.BACK_NAV
        TriggerTypes.DYNAMIC_SHORTCUT -> SystemHookFamily.SHORTCUT
        TriggerTypes.KEYGUARD -> SystemHookFamily.KEYGUARD
        TriggerTypes.SHADE -> SystemHookFamily.SHADE
        TriggerTypes.QS_TILE -> SystemHookFamily.QS_TILE
        TriggerTypes.MEDIA -> SystemHookFamily.MEDIA
        TriggerTypes.FOREGROUND_SERVICE -> SystemHookFamily.FOREGROUND_SERVICE
        TriggerTypes.CLIPBOARD_CHANGED -> SystemHookFamily.CLIPBOARD
        TriggerTypes.EDGE_GESTURE, TriggerTypes.CORNER_SWIPE -> SystemHookFamily.GESTURE
        TriggerTypes.KEY_EVENT, TriggerTypes.KEY_ADVANCED, TriggerTypes.KEY_COMBINE ->
            SystemHookFamily.KEYS
        else -> null
    }
}

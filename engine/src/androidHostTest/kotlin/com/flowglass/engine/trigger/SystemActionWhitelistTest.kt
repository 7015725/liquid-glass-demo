package com.flowglass.engine.trigger

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SystemActionWhitelistTest {

    private fun rule(
        triggers: List<String> = listOf(TriggerTypes.KEY_EVENT),
        actions: List<String> = listOf("action.delay"),
        enabled: Boolean = true,
        side: String = SystemActionWhitelist.EXECUTION_APP,
    ) = SystemRuleEntry(
        id = "r",
        cmdId = 1,
        name = "n",
        enabled = enabled,
        triggers = triggers.map { SystemComponentEntry(typeId = it, name = it) },
        actions = actions.map { SystemComponentEntry(typeId = it, name = it) },
        executionSide = side,
    )

    @Test
    fun keyRuleWithOnlySupportedActionsRunsOnTheSystemSide() {
        assertTrue(SystemActionWhitelist.canRunOnSystem(rule()))
        assertEquals(
            SystemActionWhitelist.EXECUTION_SYSTEM,
            SystemActionWhitelist.executionSideOf(rule()),
        )
    }

    @Test
    fun networkConditionsAreOwnedByTheAppEvenWithAnExplicitSystemPreference() {
        for (network in listOf("none", "wifi", "mobile")) {
            val entry = rule().copy(conditions = listOf(
                SystemComponentEntry("condition.network_type", "网络", params = mapOf("network" to "\"$network\"")),
            ))
            for (side in listOf("auto", "system")) {
                assertEquals("app", SystemActionWhitelist.resolve(entry, side), "$side: $network")
            }
        }
    }

    @Test
    fun onlyConditionsTheSystemCanEvaluateStayOnTheSystemSide() {
        for (type in listOf(
            "condition.time_range", "condition.weekday", "condition.battery_range",
            "condition.charging", "condition.dnd_state", "condition.screen_state",
        )) {
            val entry = rule().copy(conditions = listOf(SystemComponentEntry(type, type)))
            assertEquals("system", SystemActionWhitelist.resolve(entry, "auto"), type)
        }
        for (type in listOf(
            "condition.variable", "condition.app_process_state", "condition.future_unknown",
        )) {
            val entry = rule().copy(conditions = listOf(SystemComponentEntry(type, type)))
            for (side in listOf("auto", "system")) {
                assertEquals("app", SystemActionWhitelist.resolve(entry, side), "$side: $type")
            }
        }
    }

    @Test
    fun navigationOwnershipDependsOnTheSelectedAction() {
        for (name in listOf("back", "home", "recents", "lock", "screenshot")) {
            val entry = rule().copy(actions = listOf(
                SystemComponentEntry("action.global_action", "系统导航", params = mapOf("action" to "\"$name\"")),
            ))
            val expected = if (name in setOf("back", "home", "recents")) "system" else "app"
            for (side in listOf("auto", "system")) assertEquals(expected, SystemActionWhitelist.resolve(entry, side), name)
        }
    }

    @Test
    fun oneUnsupportedActionKeepsTheWholeRuleOnTheApp() {
        val entry = rule(actions = listOf("action.delay", "action.post_notification"))
        assertFalse(SystemActionWhitelist.canRunOnSystem(entry))
        assertEquals(SystemActionWhitelist.EXECUTION_APP, SystemActionWhitelist.executionSideOf(entry))
    }

    @Test
    fun userCodeIsNeverSystemSide() {
        assertFalse(SystemActionWhitelist.canRunOnSystem(rule(actions = listOf("action.script"))))
        assertFalse(SystemActionWhitelist.canRunOnSystem(rule(actions = listOf("action.java_code"))))
    }

    @Test
    fun nonKeyTriggersStayOnTheAppForNow() {
        assertFalse(
            SystemActionWhitelist.canRunOnSystem(
                rule(triggers = listOf("trigger.app_foreground")),
            ),
        )
        assertFalse(SystemActionWhitelist.canRunOnSystem(rule(triggers = emptyList())))
    }

    @Test
    fun rulesWithoutActionsOrDisabledStayOnTheApp() {
        assertFalse(SystemActionWhitelist.canRunOnSystem(rule(actions = emptyList())))
        assertFalse(SystemActionWhitelist.canRunOnSystem(rule(enabled = false)))
    }

    @Test
    fun anExplicitSystemChoiceFallsBackToTheAppWhenTheWhitelistRefuses() {
        val entry = rule(actions = listOf("action.post_notification"), side = SystemActionWhitelist.EXECUTION_SYSTEM)
        assertEquals(
            SystemActionWhitelist.EXECUTION_APP,
            SystemActionWhitelist.resolve(entry, SystemActionWhitelist.EXECUTION_SYSTEM),
        )
    }

    @Test
    fun anExplicitAppChoiceIsNeverOverriddenByAuto() {
        assertEquals(
            SystemActionWhitelist.EXECUTION_APP,
            SystemActionWhitelist.resolve(rule(), SystemActionWhitelist.EXECUTION_APP),
        )
    }

    @Test
    fun allKeyTriggerKindsAreAccepted() {
        assertTrue(
            SystemActionWhitelist.canRunOnSystem(
                rule(
                    triggers = listOf(
                        TriggerTypes.KEY_EVENT,
                        TriggerTypes.KEY_ADVANCED,
                        TriggerTypes.KEY_COMBINE,
                    ),
                ),
            ),
        )
    }

    @Test
    fun actionsWithVariableTemplatesStayOnTheApp() {
        val entry = rule().copy(
            actions = listOf(
                SystemComponentEntry(
                    "action.open_url",
                    "打开网页",
                    params = mapOf("url" to "\"https://example.com/{target}\""),
                ),
            ),
        )
        assertFalse(SystemActionWhitelist.canRunOnSystem(entry))
    }

    @Test
    fun cloneLaunchAppTargetsStayOnTheApp() {
        val normal = rule().copy(
            actions = listOf(
                SystemComponentEntry(
                    "action.launch_app",
                    "打开应用",
                    params = mapOf("package" to "\"com.example.app\""),
                ),
            ),
        )
        val clone = rule().copy(
            actions = listOf(
                SystemComponentEntry(
                    "action.launch_app",
                    "打开应用",
                    params = mapOf("package" to "\"com.example.app@999\""),
                ),
            ),
        )
        assertTrue(SystemActionWhitelist.canRunOnSystem(normal))
        assertFalse(SystemActionWhitelist.canRunOnSystem(clone))
    }

    @Test
    fun disabledUnsupportedActionDoesNotBlockSystemExecution() {
        val entry = rule().copy(
            actions = listOf(
                SystemComponentEntry("action.delay", "延时", enabled = true),
                SystemComponentEntry("action.post_notification", "通知", enabled = false),
            ),
        )
        assertTrue(SystemActionWhitelist.canRunOnSystem(entry))
    }
}

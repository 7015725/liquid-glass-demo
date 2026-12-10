package com.flowglass.demo.system.trigger

import com.flowglass.demo.xposed.SystemHookFamily
import com.flowglass.engine.trigger.TriggerComponent
import com.flowglass.engine.trigger.TriggerRule
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Test

class SystemHookSubscriptionsTest {
    private fun rule(id: String, vararg triggers: Pair<String, Map<String, String>>) = TriggerRule(
        id = id,
        cmdId = id.hashCode().toLong(),
        name = id,
        enabled = true,
        triggers = triggers.map { (type, params) ->
            TriggerComponent(type, type.substringAfterLast('.'), params.mapValues { JsonPrimitive(it.value) })
        },
    )

    @Test
    fun onlyFamiliesUsedByEnabledRulesAreRequested() {
        val rules = listOf(
            rule("foreground", "trigger.app_foreground" to mapOf("state" to "foreground", "package" to "com.a")),
            rule("process", "trigger.app_process" to mapOf("event" to "started", "package" to "com.b@10")),
            rule("crash", "trigger.app_crash" to mapOf("event" to "crash", "package" to "com.c")),
        )
        assertEquals(
            SystemHookFamily.FOREGROUND.mask or SystemHookFamily.PROCESS.mask or SystemHookFamily.CRASH.mask,
            SystemHookSubscriptions.requiredFamilies(rules),
        )
        assertEquals(
            setOf("com.b@10", "com.c"),
            SystemHookSubscriptions.watchedPackages(rules),
        )
        assertEquals(
            SystemHookFamily.FOREGROUND.mask,
            SystemHookSubscriptions.requiredFamilies(
                rules.map { if (it.id == "process" || it.id == "crash") it.copy(enabled = false) else it },
            ),
        )
    }

    @Test
    fun clipboardTriggerUsesClipboardFamilyWithoutAWatchedPackage() {
        val rules = listOf(rule("clipboard", "trigger.clipboard_changed" to emptyMap()))
        assertEquals(SystemHookFamily.CLIPBOARD.mask, SystemHookSubscriptions.requiredFamilies(rules))
        assertEquals(emptySet<String>(), SystemHookSubscriptions.watchedPackages(rules))
    }

    @Test
    fun keyguardUsesTheKeyguardFamilyWithoutAPackageAllowlist() {
        val rules = listOf(rule("keyguard", "trigger.keyguard" to mapOf("state" to "locked")))
        assertEquals(SystemHookFamily.KEYGUARD.mask, SystemHookSubscriptions.requiredFamilies(rules))
        assertEquals(emptySet<String>(), SystemHookSubscriptions.watchedPackages(rules))
    }

    @Test
    fun mediaUsesTheMediaFamilyAndItsPackageAllowlist() {
        val rules = listOf(rule(
            "media",
            "trigger.media" to mapOf("state" to "playing", "package" to "com.music.app@10"),
        ))
        assertEquals(SystemHookFamily.MEDIA.mask, SystemHookSubscriptions.requiredFamilies(rules))
        assertEquals(setOf("com.music.app@10"), SystemHookSubscriptions.watchedPackages(rules))
    }

    @Test
    fun foregroundServiceUsesItsFamilyAndPackageAllowlist() {
        val rules = listOf(rule(
            "fgs",
            "trigger.foreground_service" to mapOf("state" to "started", "package" to "com.example.app"),
        ))
        assertEquals(
            SystemHookFamily.FOREGROUND_SERVICE.mask,
            SystemHookSubscriptions.requiredFamilies(rules),
        )
        assertEquals(setOf("com.example.app"), SystemHookSubscriptions.watchedPackages(rules))
    }

    @Test
    fun gestureRulesSubscribeTheGestureFamily() {
        val rules = listOf(
            rule(
                "edge",
                "trigger.edge_gesture" to mapOf(
                    "edge" to "left",
                    "segment" to "middle",
                    "direction" to "right",
                    "intercept" to "on",
                ),
            ),
            rule(
                "corner",
                "trigger.corner_swipe" to mapOf(
                    "corner" to "top_left",
                    "direction" to "right",
                    "intercept" to "on",
                ),
            ),
        )
        assertEquals(SystemHookFamily.GESTURE.mask, SystemHookSubscriptions.requiredFamilies(rules))
    }

    @Test
    fun keyRulesProduceACompactSubscriptionSpec() {
        val rules = listOf(
            rule("plain", "trigger.key_event" to mapOf("keyCode" to "24")),
            rule("long", "trigger.key_advanced" to
                mapOf("keyCode" to "24", "gesture" to "long")),
            rule("combo", "trigger.key_combine" to
                mapOf("keyCode1" to "24", "keyCode2" to "25")),
        )

        assertEquals("24:49,25:32", SystemHookSubscriptions.requiredKeys(rules))
        assertEquals(
            SystemHookFamily.KEYS.mask,
            SystemHookSubscriptions.requiredFamilies(rules),
        )
    }

    @Test
    fun interceptAddsTheInterceptBitToTheSameKey() {
        val rules = listOf(
            rule("plain", "trigger.key_event" to mapOf("keyCode" to "24", "intercept" to "on")),
            rule(
                "long",
                "trigger.key_advanced" to
                    mapOf("keyCode" to "24", "gesture" to "long", "intercept" to "on"),
            ),
        )

        // PLAIN(1) | LONG(16) | INTERCEPT(64)
        assertEquals("24:81", SystemHookSubscriptions.requiredKeys(rules))
    }

    @Test
    fun disabledRulesDoNotSubscribeKeys() {
        val disabled = TriggerRule(
            id = "plain",
            cmdId = 1L,
            name = "plain",
            enabled = false,
            triggers = listOf(
                TriggerComponent(
                    "trigger.key_event", "key_event",
                    mapOf("keyCode" to JsonPrimitive("24")),
                ),
            ),
        )

        assertEquals("", SystemHookSubscriptions.requiredKeys(listOf(disabled)))
        assertEquals(0, SystemHookSubscriptions.requiredFamilies(listOf(disabled)))
    }

    @Test
    fun emptyRulesRequestNothingAndInvalidPackagesAreRejected() {
        assertEquals(0, SystemHookSubscriptions.requiredFamilies(emptyList()))
        assertEquals(emptySet<String>(), SystemHookSubscriptions.watchedPackages(emptyList()))
        assertEquals(
            emptySet<String>(),
            SystemHookSubscriptions.watchedPackages(
                listOf(rule("bad", "trigger.app_process" to mapOf("event" to "started", "package" to "not a package"))),
            ),
        )
    }

    @Test
    fun blankProcessPackageRequestsWatchAllApps() {
        val rules = listOf(
            rule("process", "trigger.app_process" to mapOf("event" to "started", "package" to "")),
        )
        assertEquals(true, SystemHookSubscriptions.watchAllProcess(rules))
        assertEquals(emptySet<String>(), SystemHookSubscriptions.watchedPackages(rules))
    }

    @Test
    fun explicitProcessPackageDoesNotRequestWatchAllApps() {
        val rules = listOf(
            rule(
                "process",
                "trigger.app_process" to mapOf("event" to "started", "package" to "com.example.app"),
            ),
        )
        assertEquals(false, SystemHookSubscriptions.watchAllProcess(rules))
    }

    @Test
    fun blankCrashPackageDoesNotRequestWatchAllApps() {
        val rules = listOf(
            rule("crash", "trigger.app_crash" to mapOf("event" to "crash", "package" to "")),
        )
        assertEquals(false, SystemHookSubscriptions.watchAllProcess(rules))
    }
}

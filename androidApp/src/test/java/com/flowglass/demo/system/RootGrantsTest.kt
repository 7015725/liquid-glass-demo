package com.flowglass.demo.system

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RootGrantsTest {
    private val specs = RootGrants.specs(
        packageName = "com.flowglass.demo",
        accessibilityComponent = "com.flowglass.demo/.system.FlowAccessibilityService",
        listenerComponent = "com.flowglass.demo/.system.trigger.FlowNotificationListener",
        sdk = 35,
    )

    @Test fun everyRootGrantUsesAFixedPackageScopedCommand() {
        assertTrue(specs.any { it.key == "write_settings" })
        assertTrue(specs.any { it.key == "dnd" })
        assertTrue(specs.any { it.key == "a11y" })
        assertTrue(specs.any { it.key == "usage" })
        assertTrue(specs.any { it.key == "alarm" })
        assertTrue(specs.any { it.key == "overlay" })
        // 巡查直接写入需要它；权限没有设置页，由 spec 自己的 check 判定。
        assertTrue(
            specs.any {
                it.key == "secure_settings" &&
                    it.commands == listOf(
                        "pm grant 'com.flowglass.demo' android.permission.WRITE_SECURE_SETTINGS",
                    )
            },
        )
        specs.flatMap { it.commands }.forEach { command ->
            assertTrue(command, command.contains("com.flowglass.demo") || command.contains("FlowAccessibility"))
            assertTrue(
                command,
                command.startsWith("appops ") || command.startsWith("pm grant ") ||
                    command.startsWith("settings ") || command.startsWith("cmd notification ") ||
                    command.startsWith("dumpsys ") || command.startsWith("cur="),
            )
        }
    }

    @Test fun accessibilityCommandAppendsWithoutDroppingExistingServices() {
        val commands = specs.first { it.key == "a11y" }.commands
        val command = commands.first { it.startsWith("cur=") }
        assertTrue(command.contains("case \":\$cur:\""))
        assertTrue(command.contains("enabled_accessibility_services"))
        assertTrue(command.contains("FlowAccessibilityService"))
    }

    @Test fun restrictedSettingsAreUnlockedBeforeWritingOnAndroid13Plus() {
        val commands = specs.first { it.key == "a11y" }.commands
        assertEquals(2, commands.size)
        // A denied appop makes the framework drop the component we just wrote, so it goes first.
        assertEquals(
            "appops set 'com.flowglass.demo' ACCESS_RESTRICTED_SETTINGS allow || true",
            commands.first(),
        )
        assertTrue(commands.last().startsWith("cur="))

        val old = RootGrants.specs("com.flowglass.demo", "com.flowglass.demo/.A", "com.flowglass.demo/.B", 32)
        assertTrue(old.first { it.key == "a11y" }.commands.none { it.contains("ACCESS_RESTRICTED_SETTINGS") })
    }

    @Test fun everySpecHasAUniqueKeyAndANonEmptyCommandList() {
        assertEquals(specs.map { it.key }.distinct().size, specs.size)
        assertTrue(specs.all { it.commands.isNotEmpty() })
    }

    @Test fun olderSystemsDoNotRunGrantsForPermissionsTheyDoNotHave() {
        val old = RootGrants.specs("com.flowglass.demo", "com.flowglass.demo/.A", "com.flowglass.demo/.B", 30)
        assertTrue(old.none { it.key == "notify" })
        assertTrue(old.none { it.key == "bluetooth_connect" })
        assertTrue(old.none { it.key == "alarm" })
    }

    @Test fun locationRequestsBothAccuracyLevels() {
        val item = Perms.all.single { it.key == "location" }
        val grant = item.grant as Grant.Runtime
        assertTrue(grant.permissions.contains(android.Manifest.permission.ACCESS_FINE_LOCATION))
        assertTrue(grant.permissions.contains(android.Manifest.permission.ACCESS_COARSE_LOCATION))
    }

    @Test fun foregroundTypeStateKeepsSpecialUseAndAcceptedLocation() {
        val state = ForegroundTypeState()
        assertEquals(ForegroundStartAction.SPECIAL_USE, state.next(includeLocation = false))
        state.onStarted(ForegroundStartAction.SPECIAL_USE)
        assertEquals(ForegroundStartAction.LOCATION, state.next(includeLocation = true))
        state.onLocationFailure()
        assertEquals(android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE, state.currentTypes)
        org.junit.Assert.assertFalse(state.hasLocation)

        val accepted = ForegroundTypeState()
        accepted.onStarted(ForegroundStartAction.LOCATION)
        assertEquals(ForegroundStartAction.NONE, accepted.next(includeLocation = false))
        assertEquals(ForegroundStartAction.NONE, accepted.next(includeLocation = true))
        accepted.onLocationFailure()
        assertTrue(accepted.hasLocation)
        assertEquals(
            android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE or
                android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION,
            accepted.currentTypes,
        )
    }
}

package com.flowglass.demo.ui

import android.content.Context
import android.provider.Settings
import com.flowglass.demo.xposed.ModuleStatus
import com.flowglass.demo.xposed.systemui.SystemUiProtocol
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * The editor's missing-permission banner must use the same layer-aware permission call as
 * runtime admission (TriggerLayers.requiredPermissions), so the two can never disagree:
 * a qs_tile rule served by a ready SystemUI hook must not demand accessibility, and the same
 * rule with the SystemUI switch off must still demand it even when the system hook is alive.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h640dp-xhdpi")
class QsTileAuthorizationUiTest {
    private val app get() = RuntimeEnvironment.getApplication()

    @Before fun reset() {
        app.getSharedPreferences("system_hook", Context.MODE_PRIVATE).edit().clear().commit()
        app.getSharedPreferences(SystemUiProtocol.PREFS, Context.MODE_PRIVATE).edit().clear().commit()
        Settings.Secure.putString(app.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, "")
        ModuleStatus.clearModern()
    }

    @After fun teardown() = reset()

    private fun seedSystemHookAlive() {
        app.getSharedPreferences("system_hook", Context.MODE_PRIVATE).edit()
            .putBoolean("enabled", true)
            .putBoolean("hook_loaded", true)
            .putInt("hook_count", 3)
            .putInt("available_families", 255)
            .putLong("last_heartbeat", System.currentTimeMillis())
            .commit()
        ModuleStatus.markModern(101, "Synthetic", "1", 1, listOf("system"))
    }

    private fun seedSystemUiHook(enabled: Boolean) {
        app.getSharedPreferences(SystemUiProtocol.PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean(SystemUiProtocol.KEY_LOADED, true)
            .putBoolean(SystemUiProtocol.KEY_ENABLED, enabled)
            .putLong(SystemUiProtocol.KEY_HEARTBEAT, System.currentTimeMillis())
            .putInt(SystemUiProtocol.KEY_HOOKS, 3)
            .commit()
    }

    private fun qsTileState(): Pair<AppState, Cmd> {
        val state = AppState()
        val cmd = state.create(auto = true)
        state.addItem(cmd.id, CommandSection.TRIGGERS,
            CommandCatalog.options(CommandSection.TRIGGERS).single { it.typeId == "trigger.qs_tile" })
        state.openEditor(cmd.id)
        return state to requireNotNull(state.find(cmd.id))
    }

    private fun withEditor(state: AppState, block: (EditorFollowupUiHarness) -> Unit) {
        EditorFollowupUiHarness {
            MiuixTheme(colors = miuixColorScheme(C.palette, false)) {
                CommandEditorHost(state)
            }
        }.use(block)
    }

    @Test fun systemUiSwitchOffStillDemandsAccessibilityDespiteAliveSystemHook() {
        seedSystemHookAlive()
        seedSystemUiHook(enabled = false)
        val (state, cmd) = qsTileState()
        assertTrue("无障碍被拒且 SystemUI 开关关着，编辑器必须按声明提示缺权限",
            cmd.missingPermissions(app).any { it.key == "a11y" })
        withEditor(state) { ui ->
            assertTrue("缺权限黄条必须出现", ui.hasTag("editor-missing-permission"))
            assertTrue(ui.hasTextContaining("无障碍服务"))
        }
    }

    @Test fun readySystemUiHookDropsTheAccessibilityDemand() {
        seedSystemUiHook(enabled = true)
        val (state, cmd) = qsTileState()
        assertTrue("SystemUI 钩子就绪时不应再要求无障碍",
            cmd.missingPermissions(app).none { it.key == "a11y" })
        withEditor(state) { ui ->
            assertFalse("钩子用户的编辑器不能永远挂缺权限黄条", ui.hasTag("editor-missing-permission"))
        }
    }

    /**
     * Relaxation is per component, not "accessibility is somehow satisfied": a click trigger in
     * the same rule still needs accessibility, so the banner must survive next to a hook-served
     * qs_tile trigger.
     */
    @Test fun aClickTriggerInTheSameRuleKeepsTheBanner() {
        seedSystemUiHook(enabled = true)
        val state = AppState()
        val cmd = state.create(auto = true)
        state.addItem(cmd.id, CommandSection.TRIGGERS,
            CommandCatalog.options(CommandSection.TRIGGERS).single { it.typeId == "trigger.qs_tile" })
        state.addItem(cmd.id, CommandSection.TRIGGERS,
            CommandCatalog.options(CommandSection.TRIGGERS).single { it.typeId == "trigger.menu_action" })
        state.openEditor(cmd.id)
        assertTrue("同一规则里的点击触发器仍要求无障碍，黄条必须还在",
            requireNotNull(state.find(cmd.id)).missingPermissions(app).any { it.key == "a11y" })
        withEditor(state) { ui ->
            assertTrue(ui.hasTag("editor-missing-permission"))
        }
    }

    @Test fun actionsStillUseTheDeclaredPermissionPath() {
        seedSystemUiHook(enabled = true)
        val state = AppState()
        val cmd = state.create(auto = true)
        state.addItem(cmd.id, CommandSection.ACTIONS,
            CommandCatalog.options(CommandSection.ACTIONS).single { it.typeId == "action.post_notification" })
        state.openEditor(cmd.id)
        // Notification posting is a declared action permission; the layer-aware change must not
        // swallow action requirements.
        val missing = requireNotNull(state.find(cmd.id)).missingPermissions(app)
        assertTrue("动作的声明权限必须继续被检查", missing.any { it.key == "notify" })
    }
}

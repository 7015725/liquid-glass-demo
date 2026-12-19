package com.flowglass.demo.ui

import android.app.Application
import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import com.flowglass.demo.system.KeepAlive
import com.flowglass.demo.system.RootInfo
import com.flowglass.demo.system.a11y.A11yKeepAliveSettings
import com.flowglass.demo.system.clipboard.ClipboardSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import top.yukonga.miuix.kmp.theme.MiuixTheme

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w411dp-h891dp-440dpi")
class SettingsRuntimeHierarchyTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()

    @Test fun settingsPageHierarchyAndCompatibilityMapping() {
        assertEquals(SettingsPage.Main, SettingsPage.parentOf(SettingsPage.Runtime))
        assertEquals(SettingsPage.Main, SettingsPage.parentOf(SettingsPage.A11yManager))
        assertEquals(SettingsPage.Main, SettingsPage.parentOf(SettingsPage.KeepAlive))
        assertEquals(SettingsPage.Runtime, SettingsPage.parentOf(SettingsPage.Permissions))
        assertEquals(SettingsPage.Runtime, SettingsPage.parentOf(SettingsPage.Privileged))
        assertEquals(SettingsPage.Runtime, SettingsPage.parentOf(SettingsPage.Root))
        assertEquals(SettingsPage.Runtime, SettingsPage.parentOf(SettingsPage.LSPosed))
        assertEquals(SettingsPage.Licenses, SettingsPage.parentOf(SettingsPage.LicenseTabler))
        assertEquals(SettingsPage.Licenses, SettingsPage.parentOf(SettingsPage.LicenseLucide))
        assertEquals(SettingsPage.Logs, SettingsPage.parentOf(SettingsPage.LogTrace))
        assertEquals(SettingsPage.Logs, SettingsPage.parentOf(SettingsPage.LogChannel))
        assertEquals(SettingsPage.LogTrace, SettingsPage.parentOf(SettingsPage.LogTraceDetail))
        assertEquals(SettingsPage.Main, SettingsPage.parentOf(SettingsPage.QuickTiles))
        assertEquals(SettingsPage.QuickTiles, SettingsPage.parentOf(SettingsPage.QuickTileEditor))
        assertEquals(SettingsPage.Main, SettingsPage.parentOf(SettingsPage.QuickPanels))
        assertEquals(SettingsPage.QuickPanels, SettingsPage.parentOf(SettingsPage.QuickPanelEditor))
        assertEquals(SettingsPage.Main, SettingsPage.parentOf(SettingsPage.Appearance))
        assertEquals(SettingsPage.Runtime, SettingsPage.parentOf(SettingsPage.DeviceCompat))
        assertEquals(SettingsPage.Runtime, SettingsPage.parentOf(SettingsPage.Extensions))

        assertEquals(0, SettingsPage.depth(SettingsPage.Main))
        assertEquals(1, SettingsPage.depth(SettingsPage.Runtime))
        assertEquals(1, SettingsPage.depth(SettingsPage.A11yManager))
        assertEquals(1, SettingsPage.depth(SettingsPage.QuickTiles))
        assertEquals(1, SettingsPage.depth(SettingsPage.QuickPanels))
        assertEquals(2, SettingsPage.depth(SettingsPage.Permissions))
        assertEquals(2, SettingsPage.depth(SettingsPage.Privileged))
        assertEquals(2, SettingsPage.depth(SettingsPage.LicenseTabler))
        assertEquals(2, SettingsPage.depth(SettingsPage.LogTrace))
        assertEquals(2, SettingsPage.depth(SettingsPage.LogChannel))
        assertEquals(2, SettingsPage.depth(SettingsPage.QuickTileEditor))
        assertEquals(2, SettingsPage.depth(SettingsPage.QuickPanelEditor))
        assertEquals(2, SettingsPage.depth(SettingsPage.DeviceCompat))
        assertEquals(2, SettingsPage.depth(SettingsPage.Extensions))
        assertEquals(3, SettingsPage.depth(SettingsPage.LogTraceDetail))

        assertTrue(SettingsPage.isRestorable(SettingsPage.Runtime))
        assertTrue(SettingsPage.isRestorable(SettingsPage.A11yManager))
        assertTrue(SettingsPage.isRestorable(SettingsPage.Privileged))
        assertTrue(SettingsPage.isRestorable(SettingsPage.QuickTiles))
        assertTrue(SettingsPage.isRestorable(SettingsPage.QuickPanels))
        assertTrue(SettingsPage.isRestorable(SettingsPage.DeviceCompat))
        assertTrue(SettingsPage.isRestorable(SettingsPage.Extensions))
        assertFalse(SettingsPage.isRestorable(SettingsPage.QuickTileEditor))
        assertFalse(SettingsPage.isRestorable(SettingsPage.QuickPanelEditor))
        assertFalse(SettingsPage.isRestorable(SettingsPage.Main))
        assertFalse(SettingsPage.isRestorable(99))
    }

    @Test fun foregroundKeepAliveDefaultsToEnabled() {
        context.getSharedPreferences("keepalive", Context.MODE_PRIVATE).edit().clear().commit()
        assertTrue("前台服务默认应开启，不再要求手动打开开关", KeepAlive.isOn(context, KeepAlive.KEY_FGS))
    }

    @Test fun settingsMainListsRuntimeEnvironmentAndStandaloneA11yManager() {
        val state = AppState().apply { root = RootInfo(false, false, "", "", "") }
        EditorFollowupUiHarness {
            MiuixTheme(colors = miuixColorScheme(C.palette, dark = false)) {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    SettingsHost(state, SettingsPage.Main)
                }
            }
        }.use { ui ->
            assertTrue("设置首页必须保留运行环境入口", ui.hasLabel("运行环境"))
            assertTrue("设置首页必须独立列出无障碍管理", ui.hasLabel("无障碍管理"))
            for (legacy in listOf("执行层级", "权限声明管理", "App 保活", "Root 激活", "LSPosed 激活")) {
                assertFalse("设置首页不应再平铺旧条目：$legacy", ui.hasLabel(legacy))
            }
        }
    }

    @Test fun runtimeHubFlattensKeepAliveWhitelistAndExposesSubpages() {
        val state = AppState().apply { root = RootInfo(false, false, "", "", "") }
        EditorFollowupUiHarness {
            MiuixTheme(colors = miuixColorScheme(C.palette, dark = false)) {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    SettingsHost(state, SettingsPage.Runtime)
                }
            }
        }.use { ui ->
            assertTrue(ui.hasLabel("权限管理"))
            assertTrue(ui.hasLabel("Root 与 LSPosed"))
            assertTrue("后台保活白名单应直接展平在运行环境页", ui.hasLabel("忽略电池优化"))
            assertTrue(ui.hasTextContaining("当前层级"))
            assertFalse("无障碍管理不应嵌套在运行环境内", ui.hasLabel("后台与无障碍保活"))
            assertFalse("不应再显示前台服务常驻开关", ui.hasTextContaining("前台服务常驻"))
        }
    }

    @Test fun standaloneA11yManagerRemovesMasterSwitchAndClearsTargets() {
        val targets = setOf("example.reader/.Reader", "example.speech/.Speech")
        A11yKeepAliveSettings.setTargets(context, targets)
        A11yKeepAliveSettings.setEnabled(context, true, seed = false)
        EditorFollowupUiHarness {
            MiuixTheme(colors = miuixColorScheme(C.palette, dark = false)) {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    SettingsHost(AppState(), SettingsPage.A11yManager)
                }
            }
        }.use { ui ->
            assertFalse("不应再显示无障碍总开关", ui.hasTextContaining("启用无障碍保活"))
            assertFalse("无障碍管理页不应重复系统白名单", ui.hasTextContaining("忽略电池优化"))
            assertTrue("有勾选目标时应提供一键清空", ui.hasLabel("清空全部保活勾选"))

            ui.click("清空全部保活勾选")
            assertEquals(emptySet<String>(), A11yKeepAliveSettings.targets(context))
            assertFalse(A11yKeepAliveSettings.isEnabled(context))
        }
    }

    @Test fun clipboardSettingsPageRemovesMergeDuplicatesSwitchAndAlwaysMerges() {
        val settings = ClipboardSettings(context)
        assertTrue(settings.mergeDuplicates)
        EditorFollowupUiHarness {
            MiuixTheme(colors = miuixColorScheme(C.palette, dark = false)) {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    SettingsHost(AppState(), SettingsPage.Clipboard)
                }
            }
        }.use { ui ->
            assertTrue(ui.hasLabel("记录剪贴板变化"))
            assertFalse("合并重复记录开关应已移除", ui.hasTextContaining("合并重复记录"))
        }
    }
}

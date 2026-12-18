package com.flowglass.demo.ui

import android.app.Application
import androidx.compose.runtime.Composable
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import top.yukonga.miuix.kmp.theme.MiuixTheme
import com.flowglass.demo.system.compat.ComponentCompatEvidenceStore

/** Page navigation and filter switching in both themes. Kept alone for a clean harness. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35], qualifiers = "w360dp-h640dp-xhdpi")
class DeviceCompatPageUiTest {
    private var savedStyle = UiStyle.GLASS

    @Before
    fun setUp() {
        savedStyle = AppStyle.current
        AppFeedback.resetForTests()
        ComponentCompatEvidenceStore.clearAllForTest(RuntimeEnvironment.getApplication())
    }

    @After
    fun tearDown() {
        AppStyle.current = savedStyle
        AppFeedback.resetForTests()
    }

    @Composable
    private fun Themed(style: UiStyle, content: @Composable () -> Unit) {
        if (style == UiStyle.MIUIX) {
            MiuixTheme(
                colors = miuixColorScheme(C.palette, dark = false),
                textStyles = MiuixTextStyles,
            ) { content() }
        } else if (style == UiStyle.COUI) {
            CouiThemeRoot { content() }
        } else {
            content()
        }
    }

    @Test
    fun runtimeEntryNavigatesToDeviceCompatAndFiltersWorkInBothStyles() {
        for (style in UiStyle.entries) {
            AppStyle.current = style
            AppFeedback.resetForTests()
            val state = AppState()
            state.settingsPage = SettingsPage.Runtime
            ScreenHarness {
                Themed(style) {
                    SettingsHost(state, SettingsPage.Runtime)
                }
            }.use { ui ->
                ui.await("运行环境页应显示「设备兼容体检」一级入口", 7_000) {
                    ui.hasTextContaining("设备兼容体检")
                }
                assertEquals("入口名与顶栏标题必须一致", "设备兼容体检", SettingsPage.title(SettingsPage.DeviceCompat))

                ui.click("设备兼容体检")
                ui.pump()
                assertEquals("点击入口应更新设置页", SettingsPage.DeviceCompat, state.settingsPage)
            }

            ScreenHarness {
                Themed(style) {
                    SettingsHost(state, SettingsPage.DeviceCompat)
                }
            }.use { ui ->
                ui.await("设备兼容体检页应包含分组标题（$style）", 7_000) {
                    ui.hasTextContaining("体检与报告")
                }
                assertTrue("应包含纯平分组标题", ui.hasTextContaining("系统能力与 Hook 命中"))
                assertTrue("应包含组件支持度清单", ui.hasTextContaining("组件支持度清单"))
                assertTrue("默认筛选应为全部并含各状态项", ui.hasTextContaining("全部") && ui.hasTextContaining("不兼容"))

                ui.clickTagged("compat-filter-DEGRADED")
                ui.await("切换到降级后应显示筛选计数（$style）", 10_000) {
                    ui.hasTextContaining("降级：")
                }
                ui.clickTagged("compat-filter-PRIVILEGE")
                ui.await("切换到待解锁后应显示筛选计数（$style）", 10_000) {
                    ui.hasTextContaining("待解锁：")
                }
            }
        }
    }

    @Test
    fun probeDiagnosticIsSplitFromDescriptionAndFormatted() {
        val parts = splitProbeDetail(
            "用于收到通知、通知移除等触发器。 诊断：systemGranted=true raw=[a, b] componentState=0 live=true",
        )
        assertEquals("用于收到通知、通知移除等触发器。", parts.description)
        assertEquals("systemGranted=true raw=[a, b] componentState=0 live=true", parts.diagnostic)
        assertEquals(
            "systemGranted=true\nraw=[a, b]\ncomponentState=0\nlive=true",
            formatDiagnostic(parts.diagnostic),
        )
        val plain = splitProbeDetail("只读说明，不含诊断")
        assertEquals("只读说明，不含诊断", plain.description)
        assertEquals("", plain.diagnostic)
    }
}

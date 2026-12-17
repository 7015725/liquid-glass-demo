package com.flowglass.demo.ui

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.flowglass.demo.system.compat.ComponentCompatEvidenceStore
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** Deep-probe action flow on the compatibility page. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35], qualifiers = "w360dp-h640dp-xhdpi")
class DeviceCompatFlowUiTest {
    private var savedStyle = UiStyle.GLASS

    @Before
    fun setUp() {
        savedStyle = AppStyle.current
        AppStyle.current = UiStyle.MIUIX
        AppFeedback.resetForTests()
        ComponentCompatEvidenceStore.clearAllForTest(RuntimeEnvironment.getApplication())
    }

    @After
    fun tearDown() {
        AppStyle.current = savedStyle
        AppFeedback.resetForTests()
    }

    @Composable
    private fun Themed(content: @Composable () -> Unit) {
        MiuixTheme(
            colors = miuixColorScheme(C.palette, dark = false),
            textStyles = MiuixTextStyles,
        ) { content() }
    }

    @Test
    fun deepProbeRunsFromPageWithoutCrashingOrLeavingRunningState() {
        val state = AppState()
        state.settingsPage = SettingsPage.DeviceCompat
        ScreenHarness {
            Themed {
                Column(Modifier.fillMaxSize()) {
                    Box(Modifier.weight(1f)) {
                        SettingsHost(state, state.settingsPage)
                    }
                    AppSnackbarOverlay(bottomClearance = 0.dp)
                }
            }
        }.use { ui ->
            ui.await("深度体检页应加载", 7_000) { ui.hasTextContaining("运行只读深度体检") }
            ui.click("运行")
            ui.await("只读深度体检应在超时前结束并更新行状态", 16_000) {
                ui.hasTextContaining("已完成") || AppFeedback.lastMessage?.contains("深度体检") == true
            }
            assertTrue("运行后页面仍应停留在体检页", state.settingsPage == SettingsPage.DeviceCompat)
            assertTrue("应提示体检完成", AppFeedback.lastMessage?.contains("深度体检") == true)
        }
    }
}

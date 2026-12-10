package com.flowglass.demo.ui

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import com.flowglass.demo.system.SystemUiSettings
import com.flowglass.demo.xposed.systemui.SystemUiProtocol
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
@Config(sdk = [35], qualifiers = "w360dp-h640dp-xhdpi")
class SystemUiDiagnosticsUiTest {
    @Test fun notLoadedDiagnosticIsVisible() {
        withSystemUiDiagnostic(SystemUiSettings.Status.NOT_LOADED) { ui ->
            assertTrue(ui.hasTextContaining("未连接"))
        }
    }

    @Test fun waitingDiagnosticIsVisible() {
        withSystemUiDiagnostic(SystemUiSettings.Status.LOADED_WAITING) { ui ->
            assertTrue(ui.hasTextContaining("等待心跳"))
        }
    }

    @Test fun noHooksDiagnosticDoesNotClaimOnlyPartialUnavailability() {
        withSystemUiDiagnostic(SystemUiSettings.Status.NO_HOOKS) { ui ->
            assertTrue("零检测点也是 NO_HOOKS，不能只写部分不可用",
                ui.hasTextContaining("检测点不可用"))
        }
    }

    @Test fun readyDiagnosticIsVisible() {
        withSystemUiDiagnostic(SystemUiSettings.Status.READY) { ui ->
            assertTrue(ui.hasTextContaining("正常"))
        }
    }

    @Test fun pageHasNoToggleAndExplainsAutomaticActivation() {
        withSystemUiDiagnostic(SystemUiSettings.Status.READY) { ui ->
            assertTrue("页面必须说明勾选作用域后自动生效",
                ui.hasTextContaining("应用内没有开关"))
            assertTrue(ui.hasTextContaining("系统框架"))
            assertTrue(ui.hasTextContaining("SystemUI"))
            assertFalse("旧的开关文案必须消失", ui.hasTextContaining("开关关闭"))
        }
    }

    @Test fun statusAndActivationCopySurviveBothStylesAndThemes() {
        for (style in UiStyle.entries) for (dark in listOf(false, true)) {
            withSystemUiDiagnostic(SystemUiSettings.Status.READY, style, dark) { ui ->
                assertTrue("$style / dark=$dark 必须保留状态诊断",
                    ui.hasTextContaining("正常"))
                assertTrue(ui.hasTextContaining("钩子状态"))
                assertTrue(ui.hasTextContaining("应用内没有开关"))
            }
        }
    }
}

internal fun withSystemUiDiagnostic(
    status: SystemUiSettings.Status,
    style: UiStyle = UiStyle.MIUIX,
    dark: Boolean = false,
    block: (EditorFollowupUiHarness) -> Unit,
) {
    val context = RuntimeEnvironment.getApplication()
    val prefs = context.getSharedPreferences(SystemUiProtocol.PREFS, Context.MODE_PRIVATE)
    val beforeStyle = AppStyle.current
    val beforeDark = C.dark
    prefs.edit().clear()
        .putBoolean(SystemUiProtocol.KEY_LOADED, status != SystemUiSettings.Status.NOT_LOADED)
        .putBoolean(SystemUiProtocol.KEY_ENABLED, status != SystemUiSettings.Status.LOADED_DISABLED)
        .putLong(SystemUiProtocol.KEY_HEARTBEAT,
            if (status == SystemUiSettings.Status.LOADED_WAITING) 0L else System.currentTimeMillis())
        .putInt(SystemUiProtocol.KEY_HOOKS, if (status == SystemUiSettings.Status.NO_HOOKS) 0 else 3)
        .putInt(SystemUiProtocol.KEY_AVAILABLE_FAMILIES, SystemUiSettings.supportedMask)
        .putInt(SystemUiProtocol.KEY_FAMILIES, 0)
        .commit()
    try {
        AppStyle.current = style
        C.dark = dark
        assertEquals("测试必须经过真实状态枚举判定", status, SystemUiSettings.status(context))
        EditorFollowupUiHarness {
            MiuixTheme(colors = miuixColorScheme(C.palette, dark)) {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    SettingsHost(AppState(), SettingsPage.LSPosed)
                }
            }
        }.use(block)
    } finally {
        prefs.edit().clear().commit()
        AppStyle.current = beforeStyle
        C.dark = beforeDark
    }
}

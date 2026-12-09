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
    @Test fun notLoadedDiagnosticRemainsVisibleBesideTheSwitch() {
        withSystemUiDiagnostic(SystemUiSettings.Status.NOT_LOADED) { ui ->
            assertTrue("带开关的设置行不能吞掉连接诊断", ui.hasTextContaining(
                "未连接；请在 LSPosed 勾选「流光自动化」和「系统界面」并重启",
            ))
        }
    }

    @Test fun waitingDiagnosticIsVisible() {
        withSystemUiDiagnostic(SystemUiSettings.Status.LOADED_WAITING) { ui ->
            assertTrue(ui.hasTextContaining("已连接；等待 SystemUI 心跳"))
        }
    }

    @Test fun noHooksDiagnosticDoesNotClaimOnlyPartialUnavailability() {
        withSystemUiDiagnostic(SystemUiSettings.Status.NO_HOOKS) { ui ->
            assertTrue("零检测点也是 NO_HOOKS，不能只写部分不可用", ui.hasTextContaining(
                "已连接，但无可用检测点或已订阅事件缺少检测点",
            ))
        }
    }

    @Test fun readyDiagnosticIsVisible() {
        withSystemUiDiagnostic(SystemUiSettings.Status.READY) { ui ->
            assertTrue(ui.hasTextContaining("已连接且开启；心跳正常"))
        }
    }

    @Test fun shadeDescriptionAndDiagnosticSurviveBothStylesAndThemes() {
        for (style in UiStyle.entries) for (dark in listOf(false, true)) {
            withSystemUiDiagnostic(SystemUiSettings.Status.READY, style, dark) { ui ->
                assertTrue("$style / dark=$dark 必须保留状态诊断",
                    ui.hasTextContaining("已连接且开启；心跳正常"))
                assertTrue(ui.hasTextContaining("SystemUI 钩子（状态）"))
                assertTrue(ui.hasTextContaining("状态栏拉出 / 收起"))
                assertTrue("磁贴行必须写清第一个逗号后的内容不参与匹配",
                    ui.hasTextContaining("按第一个逗号前的名称匹配，逗号后的内容不参与"))
                assertTrue("$style / dark=$dark 必须说明部分拉出也会触发",
                    ui.hasTextContaining("trigger.shade · 只观察拉出边沿（含部分）/ 完全收起"))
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

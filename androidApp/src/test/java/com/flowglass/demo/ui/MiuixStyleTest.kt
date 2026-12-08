package com.flowglass.demo.ui

import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The dual UI switch must persist and the Miuix shell must render without crashing. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h640dp-xhdpi")
class MiuixStyleTest {
    @Test
    fun uiStyleRoundTripsThroughPreferences() {
        val context: Context = RuntimeEnvironment.getApplication()
        val before = AppearanceSettings.readUiStyle(context)
        try {
            AppearanceSettings.writeUiStyle(context, UiStyle.MIUIX)
            assertEquals(UiStyle.MIUIX, AppearanceSettings.readUiStyle(context))
            AppearanceSettings.writeUiStyle(context, UiStyle.GLASS)
            assertEquals(UiStyle.GLASS, AppearanceSettings.readUiStyle(context))
        } finally {
            AppearanceSettings.writeUiStyle(context, before)
        }
    }

    @Test
    fun unsetPreferenceDefaultsToMiuix() {
        val context: Context = RuntimeEnvironment.getApplication()
        val prefs = context.getSharedPreferences("appearance", Context.MODE_PRIVATE)
        val before = prefs.getString("ui_style", null)
        try {
            prefs.edit().remove("ui_style").commit()
            assertEquals(UiStyle.MIUIX, AppearanceSettings.readUiStyle(context))
        } finally {
            if (before == null) prefs.edit().remove("ui_style").commit()
            else prefs.edit().putString("ui_style", before).commit()
        }
    }

    @Test
    fun miuixStyleRendersTheShell() {
        val before = AppStyle.current
        try {
            AppStyle.current = UiStyle.MIUIX
            ScreenHarness { FlowGlassApp() }.use { ui ->
                assertTrue("Miuix 模式必须渲染底部导航", ui.hasTag("bottom-navigation"))
                assertTrue("Miuix 模式必须渲染首页", ui.hasTextContaining("自动化引擎"))
            }
        } finally {
            AppStyle.current = before
        }
    }
}

package com.flowglass.demo.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** Miuix mode swaps the custom parameter field for the native Miuix TextField. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h640dp-xhdpi")
class MiuixTextFieldTest {
    @Test
    fun parameterFieldAcceptsImeText() {
        val before = AppStyle.current
        var value by mutableStateOf("")
        try {
            AppStyle.current = UiStyle.MIUIX
            ScreenHarness {
                MiuixTheme(colors = miuixColorScheme(C.palette, dark = false)) {
                    ParameterTextField(value, "parameter-field", { value = it })
                }
            }.use { ui ->
                ui.type("parameter-field", "你好")
                assertEquals("你好", ui.fieldText("parameter-field"))
                assertEquals("你好", value)
            }
        } finally {
            AppStyle.current = before
        }
    }
}

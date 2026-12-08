package com.flowglass.demo.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** Numeric fields must filter input through InputTransformation, not by rewriting the model. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h640dp-xhdpi")
class MiuixTextFieldFilterTest {
    @Test
    fun digitsOnlyFilterStripsLettersAndCapsLength() {
        val before = AppStyle.current
        var value by mutableStateOf("")
        try {
            AppStyle.current = UiStyle.MIUIX
            ScreenHarness {
                MiuixTheme(colors = miuixColorScheme(C.palette, dark = false)) {
                    MiuixTextField(
                        value,
                        { value = it },
                        Modifier.testTag("number-field"),
                        singleLine = true,
                        inputTransformation = digitsOnly(4),
                    )
                }
            }.use { ui ->
                ui.type("number-field", "a1b22c333")
                assertEquals("1223", ui.fieldText("number-field"))
                assertEquals("1223", value)
            }
        } finally {
            AppStyle.current = before
        }
    }
}

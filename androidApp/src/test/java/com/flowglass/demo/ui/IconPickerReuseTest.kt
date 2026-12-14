package com.flowglass.demo.ui

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import top.yukonga.miuix.kmp.theme.MiuixTheme

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w411dp-h891dp-440dpi")
class IconPickerReuseTest {
    @Test
    fun iconPickerContentSelectsBuiltinIconWithoutCommandState() {
        var picked: Ic? = null
        EditorFollowupUiHarness {
            MiuixTheme(colors = miuixColorScheme(C.palette, dark = false)) {
                Box(Modifier.fillMaxSize()) {
                    IconPickerContent(
                        selectedIconId = null,
                        selectedBuiltin = Ic.Grid,
                        onSelectBuiltin = { picked = it },
                        onSelectCatalog = {},
                    )
                }
            }
        }.use { ui ->
            ui.click("内置")
            ui.click(Ic.Bolt.editorLabel)
            assertNotNull(picked)
            assertEquals(Ic.Bolt, picked)
        }
    }
}

package com.flowglass.demo.ui

import android.app.Application
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** Isolated from the page navigation test so picker coroutines see a clean Compose harness. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35], qualifiers = "w360dp-h640dp-xhdpi")
class DeviceCompatPickerUiTest {
    private var savedStyle = UiStyle.GLASS

    @Before
    fun setUp() {
        savedStyle = AppStyle.current
        AppStyle.current = UiStyle.MIUIX
        AppFeedback.resetForTests()
    }

    @After
    fun tearDown() {
        AppStyle.current = savedStyle
        AppFeedback.resetForTests()
    }

    @Test
    fun pickerGraysUnsupportedHardwareRowAndExplainsOnClick() {
        ScreenHarness {
            MiuixTheme(
                colors = miuixColorScheme(C.palette, dark = false),
                textStyles = MiuixTextStyles,
            ) {
                ComponentPicker(
                    section = CommandSection.ACTIONS,
                    onLocked = {},
                    onPick = {},
                )
            }
        }.use { ui ->
            ui.await("组件选择器应加载硬件兼容结果", 15_000) {
                ui.hasTag("component-option-action.flashlight")
            }
            ui.await("组件选择器应标出无闪光灯的不兼容原因", 15_000) {
                ui.hasTextContaining("无 闪光灯") || ui.hasTextContaining("无闪光灯")
            }
            val row = ui.nodes().firstOrNull { node -> node.labels().any { it.contains("手电筒") } }
                ?: error("应显示手电筒组件行；当前文本=${ui.texts().take(20)}")
            assertTrue(
                "不支持行的描述应标出「无 闪光灯」：${row.labels()}",
                row.labels().any { it.contains("无 闪光灯") || it.contains("无闪光灯") },
            )
            ui.clickTagged("component-option-action.flashlight")
            ui.await("点击不兼容项应通过 Snackbar 说明原因", 3_000) {
                AppFeedback.lastMessage?.contains("闪光灯") == true
            }
            assertTrue(AppFeedback.lastMessage.orEmpty().contains("本机未检测到"))
        }
    }
}

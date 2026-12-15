package com.flowglass.demo.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * Isolated class because [ScreenHarness] scenarios involving dialogs should not share a class with
 * root navigation touch tests under Robolectric.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MiuixDialogAlignmentTest {

    private var savedStyle: UiStyle = UiStyle.GLASS

    @Before
    fun setUp() {
        savedStyle = AppStyle.current
    }

    @After
    fun tearDown() {
        AppStyle.current = savedStyle
    }

    @Test
    fun miuixDeleteCommandDialogKeepsWindowDialogComposedAndRespondsToActions() {
        AppStyle.current = UiStyle.MIUIX
        var show by mutableStateOf(false)
        var confirmed = 0
        var cancelled = 0

        ScreenHarness {
            MiuixTheme(
                colors = miuixColorScheme(C.palette, dark = false),
                textStyles = MiuixTextStyles,
            ) {
                DeleteCommandDialog(
                    show = show,
                    title = "测试指令",
                    onCancel = {
                        cancelled++
                        show = false
                    },
                    onConfirm = {
                        confirmed++
                        show = false
                    },
                )
            }
        }.use { ui ->
            assertFalse("关闭态不应显示删除确认弹窗内容", ui.hasTextContaining("删除指令？", dialog = true))

            show = true
            ui.pump()
            assertTrue("开启态应显示 Miuix WindowDialog 标题", ui.hasTextContaining("删除指令？", dialog = true))
            ui.click("取消", dialog = true)
            assertEquals(1, cancelled)
            assertEquals(0, confirmed)

            show = true
            ui.pump()
            ui.click("删除", dialog = true)
            assertEquals(1, confirmed)
        }
    }
}

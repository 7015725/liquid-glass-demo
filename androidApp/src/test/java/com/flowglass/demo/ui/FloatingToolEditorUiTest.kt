package com.flowglass.demo.ui

import android.app.Application
import com.flowglass.demo.system.floatingtool.FloatingToolManager
import com.flowglass.engine.FloatingToolCodec
import com.flowglass.engine.FloatingToolLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class FloatingToolEditorUiTest {

    @Test
    fun editorConfiguresTagButtonsAppearanceAndTapLongPressActionsAndPersistsRoundTrip() {
        val state = AppState()
        val cmd = state.create(auto = true)
        state.setLocal(cmd.id, "验证码", "8842", "text")
        val option = CommandCatalog.options(CommandSection.ACTIONS)
            .single { it.typeId == FloatingToolCodec.SHOW_TYPE_ID }
        state.addItem(cmd.id, CommandSection.ACTIONS, option)
        state.openEditor(cmd.id)
        val action = requireNotNull(state.find(cmd.id)).actions.single()
        state.openComponentEditor(cmd.id, CommandSection.ACTIONS, action)

        ScreenHarness {
            ComponentEditorHost(state)
        }.use { h ->
            assertTrue("应打开专用悬浮工具编辑器", h.hasTag("floating-tool-editor"))
            assertTrue("应显示外观实时预览", h.hasTextContaining("外观实时预览"))
            assertFalse("标签 ID 区域不应展示变量快捷胶囊", h.hasTextContaining("{验证码}"))

            // Edit tag ID
            h.type("floating-tool-tag-input", "otp_bar")

            // Add a second button
            h.click("添加悬浮按钮")
            assertTrue("应显示 2 个按钮", h.hasTextContaining("悬浮按钮（2）"))

            // Switch layout to 纵向 and style to 大号 + 胶囊
            h.click("纵向")
            h.click("大号")
            h.click("胶囊")

            // Open button #1 sub-editor
            h.clickTagged("floating-tool-btn-row-0")
            assertTrue("应进入按钮配置页", h.hasTag("floating-tool-button-editor"))

            // Set label with variable
            h.type("floating-tool-btn-label-input", "复制 {验证码}")

            // Add a tap action: 关闭悬浮工具 (no required params, adds then opens editor)
            h.click("+ 添加单击动作")
            assertTrue("应弹出按钮动作选择器", h.hasTag("floating-tool-action-picker", dialog = true))
            h.type("floating-tool-action-search", "关闭悬浮工具", dialog = true)
            h.click("关闭悬浮工具", dialog = true)
            assertTrue("应打开子动作参数页", h.hasTag("floating-tool-subaction-editor"))
            h.click("完成")

            // Switch to long-press tab and add Toast 提示
            h.clickTagged("floating-tool-tab-longpress")
            h.click("+ 添加长按动作")
            h.type("floating-tool-action-search", "Toast", dialog = true)
            h.click("Toast 提示", dialog = true)
            assertTrue("应打开长按子动作参数页", h.hasTag("floating-tool-subaction-editor"))
            h.click("完成")

            // Return from button editor to main floating tool editor, then save
            h.click("完成")
            assertTrue("应返回悬浮工具主编辑页", h.hasTag("floating-tool-editor"))
            h.click("完成")
            assertNull("保存后草稿应关闭", state.componentDraft)
        }

        val savedParam = requireNotNull(state.find(cmd.id)).actions.single().parameter
        val (savedTag, rawConfig) = FloatingToolManager.parseShowParams(savedParam)
        val decoded = FloatingToolCodec.decode(rawConfig)
        assertEquals("otp_bar", savedTag)
        assertEquals(FloatingToolLayout.VERTICAL, decoded.layout)
        assertEquals("large", decoded.appearance.size)
        assertEquals("pill", decoded.appearance.cornerStyle)
        assertEquals(2, decoded.buttons.size)
        assertEquals("复制 {验证码}", decoded.buttons[0].label)
        assertEquals(1, decoded.buttons[0].tapActions.size)
        assertEquals(FloatingToolCodec.CLOSE_TYPE_ID, decoded.buttons[0].tapActions.single().type)
        assertEquals(1, decoded.buttons[0].longPressActions.size)
        assertEquals("action.toast", decoded.buttons[0].longPressActions.single().type)
    }
}

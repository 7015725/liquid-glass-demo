package com.flowglass.demo.ui

import android.app.Application
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import com.flowglass.demo.system.RootInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class EditorAuthorizationDraftTest {
    @Test
    fun systemBackFromAuthorizationReturnsToUnsavedNewTrigger() {
        val state = setUpEditorState()
        val cmd = state.create(auto = true)
        state.openEditor(cmd.id)
        EditorFollowupUiHarness { FlowGlassApp() }.use { ui ->
            ui.click("添加触发器")
            assertTrue(ui.waitFor { ui.hasLabel("时间") })
            ui.click("时间")
            ui.click("工作日")
            assertEquals("08:00|工作日", state.componentDraft?.item?.parameter)

            openAuthorization(ui, state, cmd.id)
            assertTrue(checkNotNull(state.find(cmd.id)).triggers.isEmpty())
            ui.activity.onBackPressedDispatcher.onBackPressed()
            assertReturned(ui, state, "08:00|工作日")
            assertTrue(checkNotNull(state.find(cmd.id)).triggers.isEmpty())

            ui.activity.onBackPressedDispatcher.onBackPressed()
            assertTrue(ui.waitFor { ui.hasLabel("放弃添加？", dialog = true) })
            ui.click("继续编辑", dialog = true)
            assertReturned(ui, state, "08:00|工作日")
            ui.activity.onBackPressedDispatcher.onBackPressed()
            assertTrue(ui.waitFor { ui.hasLabel("放弃添加？", dialog = true) })
            ui.click("放弃修改", dialog = true)
            assertNull(state.componentDraft)
            assertTrue(checkNotNull(state.find(cmd.id)).triggers.isEmpty())
        }
    }

    @Test
    fun toolbarBackFromAuthorizationReturnsToEditedExistingTriggerWithoutSaving() {
        val state = setUpEditorState()
        val cmd = state.create(auto = true)
        state.openEditor(cmd.id)
        val section = CommandSection.TRIGGERS
        state.addItem(cmd.id, section, CommandCatalog.options(section).single { it.typeId == "trigger.time" }
            .copy(defaultParameter = "17:25|每天"))
        val original = checkNotNull(state.find(cmd.id)).triggers.single()
        assertTrue(state.openComponentEditor(cmd.id, section, original))
        EditorFollowupUiHarness { FlowGlassApp() }.use { ui ->
            ui.click("工作日")
            assertEquals("17:25|工作日", state.componentDraft?.item?.parameter)

            openAuthorization(ui, state, cmd.id)
            assertEquals(original, checkNotNull(state.find(cmd.id)).triggers.single())
            ui.click("返回")
            assertReturned(ui, state, "17:25|工作日")
            assertEquals(original, checkNotNull(state.find(cmd.id)).triggers.single())
            ui.click("完成")
            assertNull(state.componentDraft)
            assertEquals(original.id, checkNotNull(state.find(cmd.id)).triggers.single().id)
            assertEquals("17:25|工作日", checkNotNull(state.find(cmd.id)).triggers.single().parameter)
        }
    }

    @Test
    fun arabicTimeWheelDraftSurvivesAuthorizationAndSameProcessRecreation() {
        val previousLocale = Locale.getDefault()
        val previousFormat = Locale.getDefault(Locale.Category.FORMAT)
        val previousDisplay = Locale.getDefault(Locale.Category.DISPLAY)
        val arabic = Locale.forLanguageTag("ar-EG")
        Locale.setDefault(arabic)
        try {
            val state = setUpEditorState()
            val cmd = state.create(auto = true)
            state.openEditor(cmd.id)
            val section = CommandSection.TRIGGERS
            state.addItem(cmd.id, section, CommandCatalog.options(section).single { it.typeId == "trigger.time" }
                .copy(defaultParameter = "08:00|每天"))
            val original = checkNotNull(state.find(cmd.id)).triggers.single()
            assertTrue(state.openComponentEditor(cmd.id, section, original))
            val localized = String.format(arabic, "%02d:%02d", 9, 1)
            assertEquals("夹具必须实际使用阿拉伯-印度数字", "٠٩:٠١", localized)
            lateinit var picked: String
            var errorShown: Boolean
            lateinit var oldActivity: androidx.activity.ComponentActivity
            val saved = EditorFollowupUiHarness { FlowGlassApp() }.use { ui ->
                ui.click("工作日")
                ui.click("选择")
                selectWheelValue(ui, "time-wheel-小时", 9, arabic)
                selectWheelValue(ui, "time-wheel-分钟", 1, arabic)
                ui.click("确定时间", dialog = true)
                picked = ui.textsInTag("param-time").single { it.contains(':') }
                assertTrue("两只真实时间轮必须都写入所选值；实际=$picked", picked == "09:01" || picked == localized)
                errorShown = ui.hasTextContaining("参数无效：")
                assertEquals(picked == localized, errorShown)

                openAuthorization(ui, state, cmd.id)
                assertEquals(original, checkNotNull(state.find(cmd.id)).triggers.single())
                oldActivity = ui.activity
                ui.saveState()
            }

            EditorFollowupUiHarness(saved) { FlowGlassApp() }.use { ui ->
                assertTrue(oldActivity.isDestroyed)
                assertNotSame(oldActivity, ui.activity)
                assertSame(state, AppRuntime.of(ui.activity.application).load())
                assertTrue("重建后仍应处于应用内授权子页", ui.waitFor { ui.hasLabel("授权概况") })
                ui.activity.onBackPressedDispatcher.onBackPressed()
                assertTrue(ui.waitFor { ui.hasTag("action-editor") })
                assertEquals("应逐字保留真实选择，即使仍未解析", picked,
                    ui.textsInTag("param-time").single { it.contains(':') })
                assertEquals("授权往返不可吞掉校验错误", errorShown, ui.hasTextContaining("参数无效："))
                assertEquals(original, checkNotNull(state.find(cmd.id)).triggers.single())
                if (errorShown) {
                    // The pre-fix wheel can really generate invalid input; exercise its save block.
                    ui.click("完成")
                    assertNotNull("仍然非法时不能完成", state.componentDraft)
                    assertEquals(original, checkNotNull(state.find(cmd.id)).triggers.single())
                }
                assertEquals("时间轮必须生成内部契约所需的 ASCII 时间", "09:01", picked)
                assertEquals("09:01|工作日", state.componentDraft?.item?.parameter)
                ui.click("完成")
                assertNull(state.componentDraft)
                assertEquals(original.copy(parameter = "09:01|工作日"), checkNotNull(state.find(cmd.id)).triggers.single())
                assertNull("不得真正打开系统设置", shadowOf(ui.activity).nextStartedActivity)
            }
        } finally {
            Locale.setDefault(previousLocale)
            Locale.setDefault(Locale.Category.FORMAT, previousFormat)
            Locale.setDefault(Locale.Category.DISPLAY, previousDisplay)
        }
    }

    private fun selectWheelValue(ui: EditorFollowupUiHarness, tag: String, value: Int, locale: Locale) {
        val wheel = ui.nodes(dialog = true).single { it.config.getOrNull(SemanticsProperties.TestTag) == tag }
        val scroll = checkNotNull(wheel.config.getOrNull(SemanticsActions.ScrollToIndex)?.action)
        assertTrue("实际时间轮应支持滚动到 $value", scroll(value))
        val label = String.format(locale, "%02d", value)
        assertTrue("滚动后真实选项应可操作：$tag $label", ui.waitFor { label in ui.textsInTag(tag, dialog = true) })
        ui.clickInTag(label, tag, dialog = true)
    }

    private fun setUpEditorState(): AppState {
        ShadowAlarmManager.setCanScheduleExactAlarms(false)
        return AppRuntime.of(RuntimeEnvironment.getApplication()).load().apply {
            setEngineRunning(false)
            root = RootInfo(false, false, "", "", "")
        }
    }

    private fun openAuthorization(ui: EditorFollowupUiHarness, state: AppState, cmdId: Long) {
        assertTrue(ui.hasTag("action-editor"))
        ui.click("去授权")
        assertNotNull("去授权不能丢弃参数草稿", state.componentDraft)
        assertEquals(cmdId, state.editing)
        assertTrue("必须打开 App 内权限管理页", ui.waitFor { ui.hasLabel("授权概况") })
        assertFalse("权限页不能被参数编辑器挡住", ui.hasTag("action-editor"))
        assertFalse("权限页不能被指令编辑器挡住", ui.hasTag("command-editor"))
        assertNull("不得自行打开系统设置", shadowOf(ui.activity).nextStartedActivity)
    }

    private fun assertReturned(ui: EditorFollowupUiHarness, state: AppState, expected: String) {
        assertTrue("返回后必须显示原参数编辑页", ui.waitFor { ui.hasTag("action-editor") })
        assertFalse(ui.hasLabel("授权概况"))
        assertFalse(ui.hasLabel("放弃添加？", dialog = true))
        assertEquals(expected, state.componentDraft?.item?.parameter)
        assertTrue("返回后星期选项应该显示已编辑值", ui.hasLabel("工作日"))
    }
}

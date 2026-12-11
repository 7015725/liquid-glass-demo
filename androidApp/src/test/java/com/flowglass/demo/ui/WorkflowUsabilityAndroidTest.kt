package com.flowglass.demo.ui

import com.flowglass.demo.system.exec.ScreenInputActions
import com.flowglass.demo.system.trigger.QuickTileSlotConfig
import com.flowglass.demo.system.trigger.QuickTileSlots
import com.flowglass.engine.BuiltInComponents
import com.flowglass.engine.OnError
import com.flowglass.engine.RuleJson
import com.flowglass.engine.RuleValidator
import com.flowglass.engine.VariableScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class WorkflowUsabilityAndroidTest {

    private val context get() = RuntimeEnvironment.getApplication()

    @Test
    fun screenCoordResolverSupportsPercentageNormalizedAndPixels() {
        assertEquals(540f, ScreenInputActions.resolveCoord("50%", 1080)!!, 0.5f)
        assertEquals(1200f, ScreenInputActions.resolveCoord("50%", 2400)!!, 0.5f)
        assertEquals(540f, ScreenInputActions.resolveCoord("0.5", 1080)!!, 0.5f)
        assertEquals(270f, ScreenInputActions.resolveCoord("0.25", 1080)!!, 0.5f)
        assertEquals(1080f, ScreenInputActions.resolveCoord("1.0", 1080)!!, 0.5f)
        assertEquals(0f, ScreenInputActions.resolveCoord("0", 1080)!!, 0.5f)
        assertEquals(360f, ScreenInputActions.resolveCoord("360", 1080)!!, 0.5f)
        assertEquals(1080f, ScreenInputActions.resolveCoord("150%", 1080)!!, 0.5f)
        assertNull(ScreenInputActions.resolveCoord("", 1080))
        assertNull(ScreenInputActions.resolveCoord("abc", 1080))
    }

    @Test
    fun allBuiltInTemplatesPassSupportValidationAndImportCleanly() {
        val registry = BuiltInComponents.registry()
        val state = AppState()
        assertEquals(10, CommandTemplates.all.size)
        CommandTemplates.all.forEach { tpl ->
            val doc = tpl.toRuleDocument()
            val issues = RuleValidator.validateSupport(doc, registry)
            assertTrue(
                "Template ${tpl.id} failed support validation: ${issues.joinToString { it.message }}",
                issues.isEmpty(),
            )
            val json = RuleJson.encode(doc)
            val parsed = parseImport(json, state)
            assertEquals(ImportKind.COMMAND, parsed.kind)
            assertEquals(1, parsed.preview.commands.size)
            if (tpl.auto) {
                assertFalse("Auto template ${tpl.id} must import disabled", parsed.converted.autoCmds.single().enabled)
            }
        }
    }

    @Test
    fun componentCatalogSearchAliasesMatchCommonKeywords() {
        val actions = CommandCatalog.options(CommandSection.ACTIONS)
        fun hasMatch(query: String, expectedTypeId: String): Boolean =
            actions.any { it.typeId == expectedTypeId && it.searchAliases.contains(query, ignoreCase = true) }

        assertTrue(hasMatch("qr", "action.qr_code"))
        assertTrue(hasMatch("tts", "action.speak"))
        assertTrue(hasMatch("js", "action.script"))
        assertTrue(hasMatch("biometric", "action.biometric_verify"))
        assertTrue(hasMatch("regex", "action.regex_match"))
        assertTrue(hasMatch("bt", "action.bluetooth_switch"))
        assertTrue(hasMatch("swipe", "action.swipe"))
        assertTrue(hasMatch("clipboard", "action.read_clipboard"))
    }

    @Test
    fun componentDraftTracksOnErrorEnabledAndInvertAsDirty() {
        val base = CommandItem(
            id = 1L,
            name = "Toast 提示",
            parameter = "hello",
            ic = Ic.Message,
            typeId = "action.toast",
        )
        val draft = ComponentDraft(
            cmdId = 10L,
            section = CommandSection.ACTIONS,
            item = base,
            original = base,
            parentId = null,
            branch = null,
        )
        assertFalse(draft.dirty)
        assertTrue(draft.copy(item = base.copy(onError = OnError.CONTINUE)).dirty)
        assertTrue(draft.copy(item = base.copy(onError = OnError.RETRY)).dirty)
        assertTrue(draft.copy(item = base.copy(enabled = false)).dirty)
        assertTrue(draft.copy(item = base.copy(invert = true)).dirty)
    }

    @Test
    fun singleCommandExportStripsSecretLocalVariableValuesAndFlagsPreview() {
        val state = AppState()
        val cmd = state.create(auto = false)
        state.createVariable(
            scope = VariableScope.LOCAL,
            commandId = cmd.id,
            name = "webhook_key",
            type = "text",
            note = "令牌",
            value = "sk-top-secret-999",
            secret = true,
        )
        val exported = exportCommandJson(state, state.find(cmd.id)!!)
        assertFalse("Exported command JSON leaked secret initial value!", exported.contains("sk-top-secret-999"))
        val parsed = parseImport(exported, AppState())
        assertTrue(
            "Import preview must warn about stripped secret variable",
            "webhook_key" in parsed.preview.commands.single().secretVariables,
        )
    }

    @Test
    fun quickTileSlotsAndRecentComponentsPersistAcrossReads() {
        QuickTileSlots.write(
            context,
            QuickTileSlotConfig(slot = 2, cmdId = 42L, label = "夜间模式", stateVar = "night_on"),
        )
        val readBack = QuickTileSlots.read(context, 2)
        assertEquals(42L, readBack.cmdId)
        assertEquals("夜间模式", readBack.label)
        assertEquals("night_on", readBack.stateVar)

        RecentComponentsStore.record(context, CommandSection.ACTIONS, "action.toast")
        RecentComponentsStore.record(context, CommandSection.ACTIONS, "action.qr_code")
        RecentComponentsStore.record(context, CommandSection.ACTIONS, "action.toast")
        val recents = RecentComponentsStore.read(context, CommandSection.ACTIONS)
        assertEquals(listOf("action.toast", "action.qr_code"), recents)
    }

    @Test
    fun failureFixHintsCoverCommonRealDeviceErrors() {
        assertNotNull(failureFixHint("未开启流光无障碍服务"))
        assertNotNull(failureFixHint("缺少悬浮窗权限"))
        assertNotNull(failureFixHint("Root 权限不足"))
        assertNotNull(failureFixHint("生物识别验证超时"))
        assertNotNull(failureFixHint("Android 后台拉起页面被拦截"))
        assertNull(failureFixHint("自定义未知文本"))
    }
}

package com.flowglass.demo.system.exec

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Color
import com.flowglass.demo.system.Perms
import com.flowglass.demo.system.RootInfo
import com.flowglass.demo.ui.Cmd
import com.flowglass.demo.ui.CommandBranch
import com.flowglass.demo.ui.CommandItem
import com.flowglass.demo.ui.Ic
import com.flowglass.demo.ui.PersistedAppState
import com.flowglass.demo.ui.toPersistedAppState
import com.flowglass.demo.ui.toRuleDocument
import com.flowglass.engine.BuiltInActions
import com.flowglass.engine.ExecutionLayer
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ActionExpansionAndroidTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val fakeRoot = RootInfo(
        suFound = true,
        granted = true,
        uidLine = "uid=0(root)",
        manager = "KernelSU",
        suPath = "/system/bin/su",
    )

    @Test
    fun actionLayersMatchBuiltInActionsExactly() {
        val declaredNormal = BuiltInActions.metadata
            .filter { meta -> meta.supports.any { it.layer == ExecutionLayer.NORMAL } }
            .map { it.typeId }.toSet()
        val declaredRoot = BuiltInActions.metadata
            .filter { meta -> meta.supports.any { it.layer == ExecutionLayer.ROOT } }
            .map { it.typeId }.toSet()
        assertEquals(declaredNormal, ActionLayers.normalTypes)
        assertEquals(declaredRoot, ActionLayers.rootTypes)
    }

    @Test
    fun newPermissionsAreRegisteredInPermsAndManifest() {
        val permKeys = Perms.all.map { it.key }.toSet()
        assertTrue("record_audio" in permKeys)
        assertTrue("send_sms" in permKeys)

        val info = context.packageManager.getPackageInfo(
            context.packageName,
            PackageManager.GET_PERMISSIONS,
        )
        val requested = info.requestedPermissions.orEmpty().toSet()
        assertTrue(Manifest.permission.SEND_SMS in requested)
        assertTrue(Manifest.permission.RECORD_AUDIO in requested)
        assertTrue(Manifest.permission.SET_WALLPAPER in requested)
        assertTrue(Manifest.permission.WAKE_LOCK in requested)
        assertTrue(Manifest.permission.USE_BIOMETRIC in requested)
    }

    @Test
    fun appControlGetAppInfoAndIntentBuildingWork() = runBlocking {
        val infoOutcome = AppControlActions.getAppInfo(context, context.packageName)
        assertEquals(StepStatus.SUCCESS, infoOutcome.status)
        assertEquals(true, infoOutcome.outputs["app.enabled"])
        assertNotNull(infoOutcome.outputs["app.name"])

        val missingOutcome = AppControlActions.getAppInfo(context, "com.nonexistent.flowglass.pkg")
        assertEquals(StepStatus.FAILURE, missingOutcome.status)

        val extras = AppControlActions.parseExtras("count=42\nflag=true\nlabel=hello=world")
        assertEquals(3, extras.size)
        assertEquals("count" to 42, extras[0])
        assertEquals("flag" to true, extras[1])
        assertEquals("label" to "hello=world", extras[2])

        val intent = AppControlActions.buildIntent(
            mode = "custom",
            target = "android.intent.action.VIEW",
            data = "https://example.com",
            extrasRaw = "k=v",
        )
        assertEquals("android.intent.action.VIEW", intent.action)
        assertEquals("https://example.com", intent.dataString)
        assertEquals("v", intent.getStringExtra("k"))
    }

    @Test
    fun appStateRootRejectsProtectedPackagesViaForceStopGuard() = runBlocking {
        for (protectedPkg in listOf("android", "com.android.systemui", context.packageName)) {
            val outcome = AppControlActions.appStateRoot(context, "$protectedPkg|freeze", fakeRoot)
            assertEquals("Expected failure for $protectedPkg", StepStatus.FAILURE, outcome.status)
        }
        val selfOutcome = AppControlActions.appStateRoot(context, "${context.packageName}|freeze", fakeRoot)
        assertTrue(
            "Expected protected rejection: ${selfOutcome.detail}",
            selfOutcome.detail.contains("不允许"),
        )
    }

    @Test
    fun qrCodeGenerateAndDecodeRoundTripWithZxing(): Unit = runBlocking {
        val payload = "https://flowglass.example/qr?id=42&ok=1"
        val generated = LifeAndNetworkActions.generateQrFile(context, payload, 256)
        assertEquals(StepStatus.SUCCESS, generated.status)
        val path = generated.outputs["qr.path"] as? String
        assertNotNull(path)
        assertTrue(File(path!!).exists())

        val decoded = LifeAndNetworkActions.decodeQrFile(path)
        assertEquals(StepStatus.SUCCESS, decoded.status)
        assertEquals(payload, decoded.outputs["qr.text"])
        File(path).delete()
    }

    @Test
    fun sendSmsDraftModeAndDirectPermissionCheck() = runBlocking {
        // Direct mode without SEND_SMS permission must fail cleanly.
        shadowOf(context).denyPermissions(Manifest.permission.SEND_SMS)
        val denied = LifeAndNetworkActions.sendSms(context, "direct|13800138000|测试内容")
        assertEquals(StepStatus.FAILURE, denied.status)
        assertTrue("Expected SMS permission error: ${denied.detail}", denied.detail.contains("短信"))

        // Draft mode works without SEND_SMS permission by launching ACTION_SENDTO smsto:.
        val draft = LifeAndNetworkActions.sendSms(context, "draft|13800138000|草稿内容")
        assertEquals(StepStatus.SUCCESS, draft.status)
        val started = shadowOf(context).nextStartedActivity
        assertNotNull(started)
        assertEquals("smsto:13800138000", started.dataString)
        assertEquals("草稿内容", started.getStringExtra("sms_body"))
    }

    @Test
    fun findColorInBitmapMatchesAndTaps() = runBlocking {
        val bitmap = Bitmap.createBitmap(20, 20, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.BLACK)
        bitmap.setPixel(7, 11, Color.rgb(0xFF, 0x33, 0x66))

        var tapped: Pair<Int, Int>? = null
        val found = ScreenInputActions.findColorInBitmap(
            bitmap = bitmap,
            raw = "#FF3366|4||on",
            tapper = { x, y -> tapped = x to y; true },
        )
        assertEquals(StepStatus.SUCCESS, found.status)
        assertEquals(true, found.outputs["color.found"])
        assertEquals(7L, found.outputs["color.x"])
        assertEquals(11L, found.outputs["color.y"])
        assertEquals(7 to 11, tapped)

        val missed = ScreenInputActions.findColorInBitmap(
            bitmap = bitmap,
            raw = "#00FF00|0||off",
            tapper = { _, _ -> false },
        )
        assertEquals(StepStatus.SUCCESS, missed.status)
        assertEquals(false, missed.outputs["color.found"])
        bitmap.recycle()
    }

    @Test
    fun executionEngineRunsNewTextRuleControlDeleteAndDisabledSkip() = runBlocking {
        val engine = ExecutionEngine(context)
        var toggledTarget: Pair<String, String>? = null
        var stoppedCalled = false
        var deletedLocals: Set<String> = emptySet()

        engine.ruleToggler = { target, mode ->
            toggledTarget = target to mode
            TaskOutcome(StepStatus.SUCCESS, "已切换 $target -> $mode")
        }
        engine.stopAllRuns = {
            stoppedCalled = true
            2
        }
        engine.variableDeleter = { _, locals, _, _ ->
            deletedLocals = locals
        }

        val cmd = Cmd(
            id = 99L,
            auto = false,
            ic = Ic.Bolt,
            title = "动作扩展联调",
            desc = "",
            actions = listOf(
                CommandItem(1, "设置变量", "tmp|文本|hello_world|设为|本指令|关闭", Ic.Variable, "action.set_var"),
                CommandItem(2, "文本处理", "{tmp}|upper|", Ic.Edit, "action.text_process"),
                CommandItem(3, "正则匹配", "订单号:12345|\\d+|off", Ic.Edit, "action.regex_match"),
                CommandItem(4, "开关自动指令", "夜间模式|off", Ic.Bolt, "action.set_rule_enabled"),
                CommandItem(5, "空动作与备注", "已停用的测试动作", Ic.More, "action.noop", enabled = false),
                CommandItem(6, "删除变量", "tmp|local", Ic.Trash, "action.delete_var"),
                CommandItem(7, "停止所有指令", "", Ic.Stop, "action.stop_all_runs"),
            ),
        )
        val result = engine.run(cmd, "单测")
        assertTrue("Expected ok run, got: ${result.detail}", result.ok)
        assertEquals("夜间模式" to "off", toggledTarget)
        assertTrue(stoppedCalled)
        assertTrue("tmp" in deletedLocals)
        val disabledStep = result.steps.firstOrNull { it.itemId == 5L }
        assertNotNull(disabledStep)
        assertEquals(StepStatus.SKIPPED, disabledStep!!.status)
    }

    @Test
    fun ruleDocumentMapperPreservesActionEnabledAndSwitchCaseValue() {
        val switchBlock = CommandItem(
            id = 10L,
            name = "多分支匹配",
            parameter = "{code}|exact",
            ic = Ic.Layers,
            typeId = "block.switch",
            enabled = false,
            branches = listOf(
                CommandBranch(
                    caseValue = "200",
                    children = listOf(
                        CommandItem(11L, "空动作与备注", "ok", Ic.More, "action.noop", enabled = false),
                    ),
                ),
                CommandBranch(
                    caseValue = "",
                    children = listOf(
                        CommandItem(12L, "空动作与备注", "fallback", Ic.More, "action.noop", enabled = true),
                    ),
                ),
            ),
        )
        val cmd = Cmd(id = 1L, auto = false, ic = Ic.Bolt, title = "映射测试", desc = "", actions = listOf(switchBlock))
        val doc = PersistedAppState(
            autoCmds = emptyList(),
            oneTaps = listOf(cmd),
            logs = emptyList(),
            running = true,
            mode = 1,
        ).toRuleDocument()
        val roundTripped = doc.toPersistedAppState().oneTaps.single()
        val mappedSwitch = roundTripped.actions.single()
        assertFalse(mappedSwitch.enabled)
        assertEquals("200", mappedSwitch.branches[0].caseValue)
        assertFalse(mappedSwitch.branches[0].children.single().enabled)
        assertEquals("", mappedSwitch.branches[1].caseValue)
        assertTrue(mappedSwitch.branches[1].children.single().enabled)
    }
}

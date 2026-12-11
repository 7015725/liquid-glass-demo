package com.flowglass.demo.ui

import android.Manifest
import android.os.Looper
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import androidx.activity.ComponentActivity
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.dp
import com.flowglass.demo.liquid.LiquidToggle
import com.flowglass.demo.system.KeepAlive
import com.flowglass.demo.system.a11y.A11yKeepAliveSettings
import com.flowglass.demo.system.trigger.missingPermissionItems
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import java.lang.reflect.Proxy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.time.Duration
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowChoreographer
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter

/** Real settings, editor, card and permission dialog in a host Activity (not a pixel test). */
@OptIn(ExperimentalComposeUiApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w400dp-h800dp-mdpi")
class LiquidSwitchBehaviorTest {
    private val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
    private val activity = controller.get()
    private val state = AppState()
    private val frameClock = BroadcastFrameClock()
    private val composeScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + frameClock)
    private val recomposer = Recomposer(composeScope.coroutineContext)
    private lateinit var contentView: ComposeView
    private val context get() = activity.applicationContext
    private val travel get() = 20f * activity.resources.displayMetrics.density
    private val looper get() = shadowOf(Looper.getMainLooper())
    private var origin = Offset.Zero
    private var downTime = 0L

    @Before fun start() {
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        PermissionGate.dismiss()
        composeScope.launch { recomposer.runRecomposeAndApplyChanges() }
        contentView = ComposeView(activity)
        contentView.setParentCompositionContext(recomposer)
        activity.setContentView(contentView)
    }

    @After fun stop() {
        PermissionGate.dismiss()
        contentView.disposeComposition()
        recomposer.cancel()
        composeScope.cancel()
        controller.pause().stop().destroy()
    }

    @Test fun settingsNamedSwitchTogglesPersistedValueExactlyOnceAndSupportsKeyboard() {
        KeepAlive.set(context, KeepAlive.KEY_FGS, false)
        show { SettingsHost(state, SettingsPage.KeepAlive, ThemeMode.SYSTEM) }
        fun named(): SemanticsNode {
            val matches = nodes().filter { it.role() == Role.Switch &&
                it.config.getOrNull(SemanticsProperties.ContentDescription)?.contains("前台服务常驻") == true }
            assertEquals("设置中的命名开关必须是唯一的可执行 Switch 节点", 1, matches.size)
            assertEquals("常驻页只有一个开关，不应另暴露拇指角色", 1, nodes().count { it.role() == Role.Switch })
            return matches.single()
        }
        val off = named()
        assertEquals(ToggleableState.Off, off.toggleState())
        assertTrue("语义动作未消费", off.click())
        settle()
        assertTrue("设置未写入真实偏好", KeepAlive.isOn(context, KeepAlive.KEY_FGS))
        val on = named()
        assertEquals(off.id, on.id)
        assertEquals(ToggleableState.On, on.toggleState())
        windowFocus(true)
        assertTrue("开关必须可获得键盘焦点", on.config[SemanticsActions.RequestFocus].action!!.invoke())
        val press = SystemClock.uptimeMillis()
        key(press, KeyEvent.ACTION_DOWN)
        key(press, KeyEvent.ACTION_UP)
        settle()
        assertFalse("键盘空格应切回关闭", KeepAlive.isOn(context, KeepAlive.KEY_FGS))
        assertEquals(ToggleableState.Off, named().toggleState())
    }

    @Test fun commandCardAndEditorEachExposeOneCompleteSwitch() {
        for (editor in listOf(false, true)) {
            val cmd = state.create(auto = true)
            val tag = showCommand(cmd.id, editor, enabled = true)
            val track = node(tag)
            val subtree = walk(track)
            assertEquals("$tag：不应另暴露拇指 Switch", listOf(track.id), subtree.filter { it.role() == Role.Switch }.map { it.id })
            assertEquals("$tag：应只有一个点击语义", 1, subtree.count { it.config.getOrNull(SemanticsActions.OnClick) != null })
            assertEquals(ToggleableState.On, track.toggleState())
            assertEquals(listOf(if (editor) "启用指令" else "启用${cmd.title}"),
                track.config.getOrNull(SemanticsProperties.ContentDescription))
            assertTrue(track.click())
            settle()
            assertFalse(state.find(cmd.id)!!.enabled)
            assertEquals(ToggleableState.Off, node(tag).toggleState())
            assertEquals("语义操作不能误打开卡片", if (editor) cmd.id else null, state.editing)
        }
    }

    @Test fun canceledKeyUpDoesNotClearCheckedKeepAliveServices() {
        val keepAlive = showCheckedKeepAlive()
        keepAlive.requestFocus()
        val press = SystemClock.uptimeMillis()
        key(press, KeyEvent.ACTION_DOWN)
        assertKeepAliveChecked()
        key(press, KeyEvent.ACTION_UP, flags = KeyEvent.FLAG_CANCELED)
        settle()
        assertKeepAliveChecked()
    }

    @Test fun keyPressedOnSiblingCannotToggleKeepAliveOnRelease() {
        val keepAlive = showCheckedKeepAlive()
        node("other-focus").requestFocus()
        val press = SystemClock.uptimeMillis()
        key(press, KeyEvent.ACTION_DOWN)
        keepAlive.requestFocus()
        key(press, KeyEvent.ACTION_UP)
        settle()
        assertKeepAliveChecked()
    }

    @Test fun interleavedSameKeyFromAnotherDeviceCannotClearCheckedKeepAliveServices() {
        unmatchedSpaceUpKeepsServices(releasedDevice = 11, focusedDevice = 22)
    }

    @Test fun staleDownTimeFromSameDeviceCannotClearCheckedKeepAliveServices() {
        unmatchedSpaceUpKeepsServices(releasedDevice = 11, focusedDevice = 11, newerDown = true)
    }

    @Test fun mismatchedScanCodeCannotClearCheckedKeepAliveServices() {
        unmatchedSpaceUpKeepsServices(releasedDevice = 11, focusedDevice = 11, focusedScanCode = 58)
    }

    @Test fun mismatchedInputSourceCannotClearCheckedKeepAliveServices() {
        unmatchedSpaceUpKeepsServices(releasedDevice = 11, focusedDevice = 11, focusedSource = InputDevice.SOURCE_GAMEPAD)
    }

    private fun unmatchedSpaceUpKeepsServices(
        releasedDevice: Int, focusedDevice: Int, newerDown: Boolean = false,
        focusedScanCode: Int = 57, focusedSource: Int = InputDevice.SOURCE_KEYBOARD,
    ) {
        val siblingKeys = mutableListOf<KeyEvent>()
        val parentKeys = mutableListOf<KeyEvent>()
        var parentClicks = 0
        val keepAlive = showCheckedKeepAlive(
            parent = Modifier.clickable { parentClicks++ }.onKeyEvent { parentKeys += it.nativeKeyEvent; false },
            sibling = Modifier.onKeyEvent { siblingKeys += it.nativeKeyEvent; false },
        )
        node("other-focus").requestFocus()
        val earlier = SystemClock.uptimeMillis()
        key(earlier, KeyEvent.ACTION_DOWN, deviceId = releasedDevice)
        assertEquals("起始按下必须到达兄弟焦点", listOf(releasedDevice), siblingKeys.map { it.deviceId })
        parentKeys.clear()

        keepAlive.requestFocus()
        advanceFrame()
        // Change one identity field per case; two devices can report the same millisecond.
        val current = if (newerDown) SystemClock.uptimeMillis() else earlier
        if (newerDown) assertTrue("新按压必须使用不同的原生 downTime", current > earlier)
        assertTrue(key(current, KeyEvent.ACTION_DOWN, deviceId = focusedDevice,
            scanCode = focusedScanCode, source = focusedSource))
        assertKeepAliveChecked()
        assertTrue("错误抬手不能冒泡到父控件", key(earlier, KeyEvent.ACTION_UP, deviceId = releasedDevice))
        assertKeepAliveChecked()
        assertTrue("父级不得收到开关焦点期间的错配激活事件", parentKeys.isEmpty())
        assertEquals(0, parentClicks)
        // Compose may drop the second logical Space UP. This case only proves the wrong UP is inert.
    }

    @Test fun losingAndRegainingWindowFocusDisarmsKeepAliveWithoutChangingComposeFocus() {
        val keepAlive = showCheckedKeepAlive()
        keepAlive.requestFocus()
        val press = SystemClock.uptimeMillis()
        assertTrue(key(press, KeyEvent.ACTION_DOWN, deviceId = 22))
        windowFocus(false)
        windowFocus(true)
        assertEquals(true, nodes().single { it.id == keepAlive.id }.config.getOrNull(SemanticsProperties.Focused))
        key(press, KeyEvent.ACTION_UP, deviceId = 22)
        assertKeepAliveChecked()
    }

    private fun windowFocus(focused: Boolean) {
        val decor = activity.window.decorView
        val root = ReflectionHelpers.callInstanceMethod<Any>(decor, "getViewRootImpl")
        // Drive the SDK 35 ViewRoot's real focus dispatch synchronously without a frame or WMS.
        val boolean = Boolean::class.javaPrimitiveType!!
        ReflectionHelpers.callInstanceMethod<Any?>(root, "dispatchFocusEvent",
            ClassParameter.from(boolean, focused), ClassParameter.from(boolean, false))
        assertEquals("本地窗口焦点必须确实切换", focused, decor.hasWindowFocus())
    }

    @Test fun oneNativeKeyPairDisablesKeepAliveExactlyOnce() {
        var parentClicks = 0
        val keepAlive = showCheckedKeepAlive(Modifier.clickable { parentClicks++ })
        keepAlive.requestFocus()
        val press = SystemClock.uptimeMillis()
        key(press, KeyEvent.ACTION_DOWN, deviceId = 22)
        advanceFrame()
        key(press, KeyEvent.ACTION_DOWN, repeat = 1, deviceId = 22)
        assertKeepAliveChecked()
        assertTrue(key(press, KeyEvent.ACTION_UP, deviceId = 22))
        settle()
        assertFalse("单条完整配对必须关闭保活，重复 DOWN 不得产生额外动作", A11yKeepAliveSettings.isEnabled(context))
        assertEquals(emptySet<String>(), A11yKeepAliveSettings.targets(context))
        key(press, KeyEvent.ACTION_UP, deviceId = 22)
        settle()
        assertFalse("重复 UP 不得再切换", A11yKeepAliveSettings.isEnabled(context))
        assertEquals(0, parentClicks)
    }

    @Test fun losingAndRegainingFocusDisarmsKeepAliveEvenWithARepeat() {
        val keepAlive = showCheckedKeepAlive()
        keepAlive.requestFocus()
        val press = SystemClock.uptimeMillis()
        key(press, KeyEvent.ACTION_DOWN)
        node("other-focus").requestFocus()
        keepAlive.requestFocus()
        key(press, KeyEvent.ACTION_DOWN, repeat = 1)
        key(press, KeyEvent.ACTION_UP)
        settle()
        assertKeepAliveChecked()
    }

    @Test fun keyUpMustMatchTheOriginalDownAndCanceledKeyDoesNotReachParent() {
        val selected = mutableStateOf(false)
        val changes = mutableListOf<Boolean>()
        val parentKeys = mutableListOf<KeyEvent>()
        var parentClicks = 0
        show {
            Box(Modifier.onKeyEvent { parentKeys += it.nativeKeyEvent; false }.clickable { parentClicks++ }) {
                Column {
                    otherFocus()
                    LiquidToggle({ selected.value }, { changes += it; selected.value = it },
                        rememberLayerBackdrop(), Modifier.testTag("key-switch"), label = "测试开关")
                }
            }
        }
        windowFocus(true)
        val toggle = node("key-switch")
        // Compose remembers DOWN at the owner level. Give Enter a DOWN outside the switch
        // so its UP reaches the switch while a different key (Space) is armed locally.
        node("other-focus").requestFocus()
        val press = SystemClock.uptimeMillis()
        key(press, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER)
        toggle.requestFocus()
        key(press, KeyEvent.ACTION_DOWN)
        key(press, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER)
        assertEquals("别的激活键释放不得提交", emptyList<Boolean>(), changes)
        key(press, KeyEvent.ACTION_UP, flags = KeyEvent.FLAG_CANCELED)
        assertEquals("取消不得提交", emptyList<Boolean>(), changes)
        assertFalse("取消的激活键不得交给父级", parentKeys.any { it.isCanceled })
        assertEquals(0, parentClicks)

        val next = SystemClock.uptimeMillis()
        key(next, KeyEvent.ACTION_DOWN)
        key(next, KeyEvent.ACTION_DOWN, repeat = 1)
        key(next, KeyEvent.ACTION_UP)
        assertEquals("取消后下一次有效配对恰好提交一次", listOf(true), changes)
        key(next, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_A)
        key(next, KeyEvent.ACTION_UP, KeyEvent.KEYCODE_A)
        assertTrue("非激活键仍走正常传播", parentKeys.any { it.keyCode == KeyEvent.KEYCODE_A })
        assertEquals(0, parentClicks)
    }

    @Test fun delayedTapSettleDoesNotOverwriteTheNextDrag() {
        val cmd = state.create(auto = true)
        add(cmd.id, CommandSection.TRIGGERS, "trigger.screen_on")
        add(cmd.id, CommandSection.ACTIONS, "action.toast")
        assertTrue(state.validationIssues(state.find(cmd.id)!!).isEmpty())
        assertTrue(state.find(cmd.id)!!.missingPermissionItems(context).isEmpty())
        val tag = showCommand(cmd.id, editor = true, enabled = false)
        val off = position(tag)
        down(tag)
        input(MotionEvent.ACTION_UP) // Do not send the two settle frames yet.
        assertTrue("第一次真实点按必须已经启用指令", state.find(cmd.id)!!.enabled)
        advanceFrame() // Publish the new selection, but keep the second (writeback) frame pending.
        down(tag)
        input(MotionEvent.ACTION_MOVE, dx = -travel)
        // Run the old writeback and all thumb animation frames while the second finger is still down.
        settle()
        val held = position(tag)
        assertTrue("第二次拖动在抬手前不能提交", state.find(cmd.id)!!.enabled)
        input(MotionEvent.ACTION_UP, dx = -travel) // No MOVE after the old feedback.
        settle()
        assertFalse("第一次点按的延迟回写不能吞掉第二次左拖提交", state.find(cmd.id)!!.enabled)
        assertEquals("旧帧不得把正在拖动的拇指推回开启端", off, held, 1f)
    }

    @Test fun delayedRejectionFromOneDragDoesNotOverwriteTheNextDrag() {
        val selected = mutableStateOf(false)
        val changes = mutableListOf<Boolean>()
        val tag = "overlap-switch"
        show {
            LiquidToggle({ selected.value }, { desired ->
                changes += desired
                if (changes.size > 1) selected.value = desired // First request is rejected by the host.
            }, rememberLayerBackdrop(), Modifier.testTag(tag))
        }
        val off = position(tag)
        down(tag)
        input(MotionEvent.ACTION_MOVE, dx = travel)
        input(MotionEvent.ACTION_UP, dx = travel)
        assertEquals(listOf(true), changes)
        assertFalse("第一个拖动请求必须保持拒绝", selected.value)
        advanceFrame()
        down(tag)
        input(MotionEvent.ACTION_MOVE, dx = travel)
        settle()
        val held = position(tag)
        assertFalse("抬手前不得提交", selected.value)
        input(MotionEvent.ACTION_UP, dx = travel)
        settle()
        assertEquals("之前的拒绝只属于之前的拖动", listOf(true, true), changes)
        assertTrue(selected.value)
        assertEquals("抬手前新拖动的预览必须保持在开启端", off + travel, held, 1f)
    }

    @Test fun validationRejectsTapAndDragAndReturnsThumbToOff() {
        val cmd = state.create(auto = true)
        add(cmd.id, CommandSection.ACTIONS, "block.loop")
        assertTrue("夹具应被正式校验拒绝", state.validationIssues(state.find(cmd.id)!!).isNotEmpty())
        val tag = showCommand(cmd.id, editor = true, enabled = false)
        val off = position(tag)
        tap(tag)
        assertFalse(state.find(cmd.id)!!.enabled)
        assertNotNull("应显示校验拒绝原因", state.editorNotice)
        val afterTap = position(tag)
        state.editorNotice = null
        settle()
        down(tag)
        input(MotionEvent.ACTION_MOVE, dx = travel)
        settle()
        assertTrue("抬手前应能预览开启 (off=$off, preview=${position(tag)})", position(tag) > off + travel * .6f)
        input(MotionEvent.ACTION_UP, dx = travel)
        settle()
        assertFalse(state.find(cmd.id)!!.enabled)
        assertNotNull("拖动提交也应显示拒绝原因", state.editorNotice)
        assertEquals("校验拒绝后拇指不得停在开启端（点按）", off, afterTap, 1f)
        assertEquals("校验拒绝后拇指不得停在开启端（拖动）", off, position(tag), 1f)
    }

    @Test fun permissionDialogCancelLeavesBusinessStateAndThumbOff() {
        shadowOf(RuntimeEnvironment.getApplication()).denyPermissions(Manifest.permission.RECEIVE_SMS)
        val cmd = state.create(auto = true)
        add(cmd.id, CommandSection.TRIGGERS, "trigger.sms_received")
        add(cmd.id, CommandSection.ACTIONS, "action.toast")
        val fixture = state.find(cmd.id)!!
        assertTrue("夹具应通过校验：${state.validationIssues(fixture)}", state.validationIssues(fixture).isEmpty())
        assertTrue("夹具必须缺少短信运行时权限", fixture.missingPermissionItems(context).any { it.key == "sms" })
        val tag = showCommand(cmd.id, editor = true, enabled = false)
        val off = position(tag)
        down(tag)
        input(MotionEvent.ACTION_MOVE, dx = travel)
        settle()
        assertTrue(position(tag) > off + travel * .6f)
        input(MotionEvent.ACTION_UP, dx = travel)
        settle()
        assertEquals(cmd.id, PermissionGate.pending?.cmdId)
        assertFalse(state.find(cmd.id)!!.enabled)
        val whilePending = position(tag)
        assertTrue("正式对话框应提供暂不开启动作", node("permission-cancel").click())
        settle()
        assertNull(PermissionGate.pending)
        assertFalse(nodes().any { it.tag() == "permission-prompt" })
        assertFalse(state.find(cmd.id)!!.enabled)
        assertEquals("缺权限等待期间拇指不得显示已开启", off, whilePending, 1f)
        assertEquals("取消授权后拇指不得显示已开启", off, position(tag), 1f)
    }

    @Test fun editorOnAndOffDragsBackToOriginalEndpointThenCrosses() = exerciseEndpoints(editor = true)
    @Test fun cardOnAndOffDragsBackToOriginalEndpointThenCrossesWithoutOpeningCard() = exerciseEndpoints(editor = false)

    private fun exerciseEndpoints(editor: Boolean) {
        val cmd = state.create(auto = true)
        add(cmd.id, CommandSection.TRIGGERS, "trigger.screen_on")
        add(cmd.id, CommandSection.ACTIONS, "action.toast")
        assertTrue("跨阈值须可启用：${state.validationIssues(state.find(cmd.id)!!)}", state.validationIssues(state.find(cmd.id)!!).isEmpty())
        assertTrue("跨阈值正例不得索要权限", state.find(cmd.id)!!.missingPermissionItems(context).isEmpty())
        for (initial in listOf(true, false)) {
            val tag = showCommand(cmd.id, editor, initial)
            val start = position(tag)
            val dx = if (initial) -travel else travel
            down(tag)
            input(MotionEvent.ACTION_MOVE, dx = dx)
            settle()
            val preview = position(tag)
            assertTrue("$tag/$initial 首次移动未进入另一端的拖动预览: $start -> $preview",
                if (initial) preview < start - travel * .6f else preview > start + travel * .6f)
            assertEquals("拖动预览不能提前提交", initial, state.find(cmd.id)!!.enabled)
            input(MotionEvent.ACTION_MOVE)
            settle()
            assertEquals("抬手前拇指应已拖回起点", start, position(tag), 1f)
            input(MotionEvent.ACTION_UP)
            settle()
            assertEquals("$tag: 拖回 $initial 端点不得反转真实状态", initial, state.find(cmd.id)!!.enabled)
            assertNull("回到原位不能触发授权", PermissionGate.pending)

            down(tag)
            input(MotionEvent.ACTION_MOVE, dx = dx)
            input(MotionEvent.ACTION_UP, dx = dx)
            settle()
            assertEquals("$tag: 跨过阈值必须提交目标状态", !initial, state.find(cmd.id)!!.enabled)
            assertTrue("提交后拇指也须停在目标端点", if (initial) position(tag) < start - travel * .6f else position(tag) > start + travel * .6f)
            assertEquals("拖开关不能打开指令卡", if (editor) cmd.id else null, state.editing)
        }
    }

    private fun showCommand(id: Long, editor: Boolean, enabled: Boolean): String {
        state.setEnabled(id, enabled)
        if (editor) state.openEditor(id) else if (state.editing != null) state.closeEditor()
        show {
            if (editor) CommandEditorHost(state)
            else CommandCard(requireNotNull(state.find(id)), state, Modifier)
            PermissionPromptHost(state)
        }
        assertEquals("夹具真实状态不符", enabled, state.find(id)!!.enabled)
        return if (editor) "editor-toggle" else "command-toggle-$id"
    }

    private fun add(id: Long, section: CommandSection, type: String) {
        state.addItem(id, section, CommandCatalog.options(section).single { it.typeId == type })
    }

    private fun show(content: @Composable () -> Unit) {
        contentView.setContent(content)
        settle()
    }

    private fun settle() = repeat(40) { advanceFrame() }

    private fun advanceFrame() {
        looper.idleFor(Duration.ofMillis(16))
        Snapshot.sendApplyNotifications()
        frameClock.sendFrame(SystemClock.uptimeMillis() * 1_000_000L)
        looper.idle()
        val metrics = activity.resources.displayMetrics
        for (view in WindowInspector.getGlobalWindowViews()) {
            view.measure(View.MeasureSpec.makeMeasureSpec(metrics.widthPixels, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(metrics.heightPixels, View.MeasureSpec.EXACTLY))
            view.layout(0, 0, metrics.widthPixels, metrics.heightPixels)
            roots(view).forEach { it.measureAndLayoutForTest() }
        }
    }

    private fun roots(view: View): List<ViewRootForTest> =
        (if (view is ViewRootForTest) listOf(view) else emptyList()) +
            (if (view is ViewGroup) (0 until view.childCount).flatMap { roots(view.getChildAt(it)) } else emptyList())

    private fun walk(n: SemanticsNode): List<SemanticsNode> = listOf(n) + n.children.flatMap(::walk)
    private fun nodes(): List<SemanticsNode> = WindowInspector.getGlobalWindowViews().flatMap(::roots)
        .flatMap { walk(it.semanticsOwner.unmergedRootSemanticsNode) }
    private fun node(tag: String) = nodes().single { it.tag() == tag }
    private fun SemanticsNode.tag() = config.getOrNull(SemanticsProperties.TestTag)
    private fun SemanticsNode.role() = config.getOrNull(SemanticsProperties.Role)
    private fun SemanticsNode.toggleState() = config.getOrNull(SemanticsProperties.ToggleableState)
    private fun SemanticsNode.click() = config[SemanticsActions.OnClick].action!!.invoke()

    private val checkedTargets = setOf("example.reader/.Reader", "example.speech/.Speech")

    private fun showCheckedKeepAlive(parent: Modifier = Modifier, sibling: Modifier = Modifier): SemanticsNode {
        A11yKeepAliveSettings.setTargets(context, checkedTargets)
        A11yKeepAliveSettings.setEnabled(context, true, seed = false)
        show { Column(parent) { otherFocus(sibling); A11yManagerPage() } }
        windowFocus(true) // Robolectric's visible Activity is not necessarily window-focused.
        assertKeepAliveChecked()
        return nodes().single { it.role() == Role.Switch &&
            it.config.getOrNull(SemanticsProperties.ContentDescription) == listOf("启用无障碍保活") }
    }

    private fun assertKeepAliveChecked() {
        assertEquals("无效按压不得清空已勾选服务", checkedTargets, A11yKeepAliveSettings.targets(context))
        assertTrue("无效按压不得关闭保活", A11yKeepAliveSettings.isEnabled(context))
    }

    @Composable private fun otherFocus(modifier: Modifier = Modifier) {
        Box(modifier.size(24.dp).testTag("other-focus").focusable())
    }

    private fun SemanticsNode.requestFocus() {
        assertTrue("目标必须能获取真实 Compose 焦点", config[SemanticsActions.RequestFocus].action!!.invoke())
        val current = nodes().single { it.id == id }
        assertEquals("按键分发前必须已聚焦目标", true, current.config.getOrNull(SemanticsProperties.Focused))
    }

    private fun key(
        down: Long, action: Int, code: Int = KeyEvent.KEYCODE_SPACE, repeat: Int = 0, flags: Int = 0,
        deviceId: Int = 0, scanCode: Int = 57, source: Int = InputDevice.SOURCE_KEYBOARD,
    ): Boolean {
        val decor = activity.window.decorView
        assertTrue("派发前夹具必须是活动窗口", decor.hasWindowFocus())
        return decor.dispatchKeyEvent(KeyEvent(
            down, SystemClock.uptimeMillis(), action, code, repeat, 0,
            deviceId, scanCode, flags, source,
        ))
    }

    // On RED, the thumb is the old nested Switch-role node. GREEN tags the same layout node.
    private fun thumb(tag: String) = walk(node(tag)).drop(1).single {
        it.tag() == "liquid-toggle-thumb" || it.role() == Role.Switch
    }

    private fun down(tag: String) {
        val track = node(tag)
        val thumb = thumb(tag)
        val bounds = thumb.boundsInRoot
        assertFalse("必须从实际可见拇指按下", bounds.isEmpty)
        // The old Role and the new test tag sit on different sides of graphicsLayer.
        // Derive the actual pointer origin from the track and measured production translation.
        origin = Offset(track.boundsInRoot.left + position(tag) + thumb.size.width / 2f, bounds.center.y)
        downTime = SystemClock.uptimeMillis()
        input(MotionEvent.ACTION_DOWN)
    }

    private fun tap(tag: String) {
        down(tag)
        input(MotionEvent.ACTION_UP)
        settle()
    }

    private fun input(action: Int, dx: Float = 0f) {
        looper.idleFor(Duration.ofMillis(16))
        val event = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, origin.x + dx, origin.y, 0)
        event.source = InputDevice.SOURCE_TOUCHSCREEN
        try {
            (roots(activity.window.decorView).single() as View).dispatchTouchEvent(event)
        } finally { event.recycle() }
    }

    // Observe the production translation block (not layout bounds and not a pixel comparison).
    private fun position(tag: String): Float {
        val element = thumb(tag).layoutInfo.getModifierInfo().map { it.modifier }
            .first { it.javaClass.name.endsWith("BlockGraphicsLayerElement") }
        val block = element.javaClass.getDeclaredField("block").apply { isAccessible = true }.get(element)
        var tx: Float? = null
        val scope = Proxy.newProxyInstance(element.javaClass.classLoader, arrayOf(GraphicsLayerScope::class.java)) { _, m, a ->
            when (m.name) {
                "setTranslationX" -> { tx = (a!![0] as Number).toFloat(); null }
                "getDensity" -> activity.resources.displayMetrics.density
                "getFontScale" -> 1f
                else -> if (m.name.startsWith("toPx-") && a?.singleOrNull() is Float) {
                    (a[0] as Float) * activity.resources.displayMetrics.density
                } else error("Unexpected translation block call ${m.name}")
            }
        }
        block.javaClass.getMethod("invoke", Any::class.java).apply { isAccessible = true }.invoke(block, scope)
        return requireNotNull(tx)
    }
}

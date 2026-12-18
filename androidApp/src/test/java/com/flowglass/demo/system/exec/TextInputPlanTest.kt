package com.flowglass.demo.system.exec

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TextInputPlanTest {
    @Test fun insertsAtCaretAndReplacesSelection() {
        assertEquals("hello world", TextInputPlan.insert("hello", 5, 5, " world"))
        assertEquals("hello there", TextInputPlan.insert("hello", 5, 5, " there"))
        assertEquals("hello brave world", TextInputPlan.insert("hello world", 6, 11, "brave world"))
        assertEquals("ho", TextInputPlan.insert("hello", 1, 4, ""))
    }

    @Test fun invalidSelectionsAppendInsteadOfThrowing() {
        assertEquals("hello!", TextInputPlan.insert("hello", -1, -1, "!"))
        assertEquals("hello!", TextInputPlan.insert("hello", 99, 99, "!"))
        assertEquals("he!o", TextInputPlan.insert("hello", 4, 2, "!"))
    }

    @Test fun rootCommandEncodesSpacesAndQuotesTheArgument() {
        assertEquals("input text 'hello%sworld'", TextInputPlan.rootCommand("hello world"))
        assertEquals("input text 'it'\\''s'", TextInputPlan.rootCommand("it's"))
        assertEquals("input text 'ASCII-123'", TextInputPlan.rootCommand("ASCII-123"))
    }

    @Test fun rootCommandRejectsUnicodeAndControlCharacters() {
        assertNull(TextInputPlan.rootCommand("中文"))
        assertNull(TextInputPlan.rootCommand("line\nbreak"))
        assertNull(TextInputPlan.rootCommand(""))
        assertTrue(TextInputPlan.rootCommand("plain text") != null)
    }

    @Test fun rootCommandDoesNotCollapseLiteralPercentSIntoASpace() {
        // `input text` turns every %s into a space and there is no escape. A literal %s must
        // take the clipboard path, otherwise it and a real space are indistinguishable.
        assertNull(TextInputPlan.rootCommand("left%sright"))
        assertNotEquals(
            TextInputPlan.rootCommand("left right"),
            TextInputPlan.rootCommand("left%sright"),
        )
        assertEquals("input text 'left%sright'", TextInputPlan.rootCommand("left right"))
    }

    @Test fun globalClipboardActionExistsAndHasANormalImplementation() {
        val meta = com.flowglass.engine.BuiltInActions.metadata.single { it.typeId == "action.open_clipboard_history" }
        assertEquals("全局剪贴板", meta.name)
        assertEquals(listOf("overlay"), meta.permissions)
        assertTrue(meta.supports.any { it.layer == com.flowglass.engine.ExecutionLayer.NORMAL })
        assertTrue(ActionLayers.hasImplementation(meta.typeId, com.flowglass.engine.ExecutionLayer.NORMAL))
    }

    @Test fun launchTargetParsesProfileAndRejectsMalformedOrEmpty() {
        assertEquals("com.example" to null, LaunchableApps.parseLaunchTarget("com.example"))
        assertEquals("com.example" to 10, LaunchableApps.parseLaunchTarget("com.example@10"))
        org.junit.Assert.assertThrows(IllegalArgumentException::class.java) { LaunchableApps.parseLaunchTarget("com.example@work") }
        org.junit.Assert.assertThrows(IllegalArgumentException::class.java) { LaunchableApps.parseLaunchTarget("   ") }
    }

    @Test fun forceStopGuardParsesUserAndRejectsReservedOrMalformedTargets() {
        assertEquals(ForceStopTarget("com.example.app", 0), ForceStopGuard.parse(" com.example.app "))
        assertEquals(ForceStopTarget("com.example.app", 10), ForceStopGuard.parse("com.example.app@10"))
        assertEquals("am force-stop --user 10 com.example.app", ForceStopGuard.parse("com.example.app@10").command)
        listOf("", "android", "com.android.systemui", "com.flowglass.demo", "com.example.app;rm -rf /",
            "com.example.app@-1", "com.example.app@1@2", "com.example.app@abc").forEach { bad ->
            org.junit.Assert.assertThrows(IllegalArgumentException::class.java) { ForceStopGuard.parse(bad) }
        }
        org.junit.Assert.assertThrows(IllegalArgumentException::class.java) {
            ForceStopGuard.parse("com.example.launcher", setOf("com.example.launcher"))
        }
    }

    @Test fun notificationAndToastParametersParseLegacyAndStructured() {
        val notificationMeta = com.flowglass.engine.BuiltInActions.metadata.single { it.typeId == "action.post_notification" }
        val toastMeta = com.flowglass.engine.BuiltInActions.metadata.single { it.typeId == "action.toast" }
        assertEquals(NotificationSpec("标题", "正文", "system", "short"), TaskParameters.notification("标题|正文"))
        val text = com.flowglass.engine.ParameterCodec.formatComponent(notificationMeta, mapOf(
            "title" to kotlinx.serialization.json.JsonPrimitive("标题"),
            "content" to kotlinx.serialization.json.JsonPrimitive("正文"),
            "mode" to kotlinx.serialization.json.JsonPrimitive("both"),
            "toastDuration" to kotlinx.serialization.json.JsonPrimitive("long"),
        ))
        assertEquals(NotificationSpec("标题", "正文", "both", "long"), TaskParameters.notification(text))
        assertEquals(ToastSpec("提示", "short"), TaskParameters.toast("提示"))
        val toastText = com.flowglass.engine.ParameterCodec.formatComponent(toastMeta, mapOf(
            "text" to kotlinx.serialization.json.JsonPrimitive("提示"),
            "duration" to kotlinx.serialization.json.JsonPrimitive("long"),
        ))
        assertEquals(ToastSpec("提示", "long"), TaskParameters.toast(toastText))
        assertEquals("正文", NotificationSpec("", "正文", "toast", "short").toastText)
        assertEquals("标题", NotificationSpec("标题", "", "toast", "short").toastText)
        assertEquals("标题 · 正文", NotificationSpec("标题", "正文", "toast", "short").toastText)
    }

    @Test fun biometricBridgeHandlesCancelTimeoutAndComplete() {
        val id1 = BiometricBridge.nextId()
        BiometricBridge.pending[id1] = kotlinx.coroutines.CompletableDeferred()
        var cancelled = false
        assertTrue(BiometricBridge.registerCancel(id1) { cancelled = true })
        BiometricBridge.cancel(id1)
        assertTrue(cancelled)
        org.junit.Assert.assertFalse(BiometricBridge.pending.containsKey(id1))

        val id2 = BiometricBridge.nextId()
        BiometricBridge.pending[id2] = kotlinx.coroutines.CompletableDeferred()
        BiometricBridge.cancel(id2)
        var invoked = false
        org.junit.Assert.assertFalse(BiometricBridge.registerCancel(id2) { invoked = true })
        org.junit.Assert.assertFalse(invoked)

        val id3 = BiometricBridge.nextId()
        val deferred = kotlinx.coroutines.CompletableDeferred<Pair<Boolean, String>>()
        BiometricBridge.pending[id3] = deferred
        var cancelledAfterComplete = false
        assertTrue(BiometricBridge.registerCancel(id3) { cancelledAfterComplete = true })
        BiometricBridge.complete(id3, true, "ok")
        BiometricBridge.cancel(id3)
        org.junit.Assert.assertFalse(cancelledAfterComplete)
        assertTrue(deferred.isCompleted)
    }

    @Test fun brightnessControlParsesScalesInfersBitDepthAndBuildsRootCommand() {
        assertEquals(50.0, BrightnessControl.parsePercent("50%"), 0.001)
        assertEquals(75.0, BrightnessControl.parsePercent("75"), 0.001)
        assertEquals(30.0, BrightnessControl.parsePercent("""{"value":"30%"}"""), 0.001)
        assertEquals(80.0, BrightnessControl.parsePercent("""{"value":80}"""), 0.001)
        assertEquals(0.0, BrightnessControl.parsePercent("0%"), 0.001)
        assertEquals(100.0, BrightnessControl.parsePercent("100%"), 0.001)

        assertEquals(128, BrightnessControl.toHardwareValue(50.0, BrightnessRange(1, 255)))
        assertEquals(255, BrightnessControl.toHardwareValue(100.0, BrightnessRange(1, 255)))
        assertEquals(1, BrightnessControl.toHardwareValue(0.0, BrightnessRange(1, 255)))
        assertEquals(2048, BrightnessControl.toHardwareValue(50.0, BrightnessRange(1, 4095)))
        assertEquals(4095, BrightnessControl.toHardwareValue(100.0, BrightnessRange(1, 4095)))
        assertEquals(410, BrightnessControl.toHardwareValue(10.0, BrightnessRange(1, 4095)))

        assertEquals(2047, BrightnessControl.inferMaxFromCurrent(255, 1800))
        assertEquals(4095, BrightnessControl.inferMaxFromCurrent(255, 2800))
        assertEquals(8191, BrightnessControl.inferMaxFromCurrent(255, 5000))
        assertEquals(255, BrightnessControl.inferMaxFromCurrent(255, 128))

        val cmd = BrightnessControl.buildRootCommand(50.0, BrightnessRange(1, 4095), sdkInt = 34)
        assertTrue(cmd.contains("settings put system screen_brightness_mode 0"))
        assertTrue(cmd.contains("settings put system screen_brightness 2048"))
        assertTrue(cmd.contains("settings put system screen_brightness_float 0.5000"))
        assertTrue(cmd.contains("cmd display set-brightness 0.5000"))
        assertTrue(cmd.indexOf("settings put system screen_brightness 2048") < cmd.indexOf("cmd display set-brightness 0.5000"))
    }

    @Test fun layerHeadlineReportsActionAndEventLayersAcrossCombinations() {
        val all = LayerHeadline.of(LayerStatusSnapshot(LayerState.READY, LayerState.READY, LayerState.READY))
        assertEquals(com.flowglass.engine.ExecutionLayer.ROOT, all.action)
        assertEquals(com.flowglass.engine.ExecutionLayer.XPOSED, all.event)
        assertEquals("Root / LSPosed", all.big)
        assertEquals("动作：Root · 事件：LSPosed", all.pill)
        org.junit.Assert.assertFalse(all.normalOnly)

        val normal = LayerHeadline.of(LayerStatusSnapshot(LayerState.READY, LayerState.UNAVAILABLE, LayerState.UNAVAILABLE))
        assertTrue(normal.normalOnly)
        assertEquals("普通", normal.big)
        assertEquals("层", normal.unit)
        assertEquals("普通可用", normal.pill)

        val rootOnly = LayerHeadline.of(LayerStatusSnapshot(LayerState.READY, LayerState.READY, LayerState.UNAVAILABLE))
        assertEquals("Root", rootOnly.big)
        assertEquals("动作：Root · 事件：Root", rootOnly.pill)

        val xposedOnly = LayerHeadline.of(LayerStatusSnapshot(LayerState.READY, LayerState.UNAVAILABLE, LayerState.READY))
        assertEquals("普通 / LSPosed", xposedOnly.big)
        assertEquals("动作：普通 · 事件：LSPosed", xposedOnly.pill)
    }
}

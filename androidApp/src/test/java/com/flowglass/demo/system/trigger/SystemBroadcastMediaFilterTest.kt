package com.flowglass.demo.system.trigger

import android.app.Application
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.hardware.usb.UsbManager
import android.location.LocationManager
import android.net.Uri
import android.os.PowerManager
import com.flowglass.engine.trigger.TriggerComponent
import com.flowglass.engine.trigger.TriggerEvent
import com.flowglass.engine.trigger.TriggerKinds
import com.flowglass.engine.trigger.TriggerRule
import com.flowglass.engine.trigger.TriggerSource
import com.flowglass.engine.trigger.TriggerTypes
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * 存储卡挂载/卸载广播携带 file: 卷路径。Android 的广播匹配要求过滤器声明对应 data scheme，
 * 否则正常插拔在系统匹配阶段就被丢弃，应用连 onReceive 都收不到。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class SystemBroadcastMediaFilterTest {
    private fun app() = RuntimeEnvironment.getApplication().also {
        shadowOf(it).clearRegisteredReceivers()
    }

    private fun source(app: Context, emit: (TriggerEvent) -> Unit = {}) = SystemBroadcastSource(
        context = app,
        scope = CoroutineScope(Dispatchers.Unconfined),
        emit = emit,
        rules = { emptyList() },
    )

    private fun matchingReceivers(app: Application, intent: Intent) =
        shadowOf(app).registeredReceivers.filter { entry ->
            entry.intentFilter.match(intent.action, intent.type, intent.scheme, intent.data, intent.categories, "test") >= 0
        }

    private fun matches(app: Application, intent: Intent) = matchingReceivers(app, intent).isNotEmpty()

    private fun volumeIntent(action: String) =
        Intent(action).setData(Uri.parse("file:///storage/test-volume"))

    @Test
    fun mediaVolumeBroadcastsMatchARegisteredFilter() {
        val app = app()
        val events = mutableListOf<TriggerEvent>()
        val source = source(app) { events += it }
        source.start()
        source.start() // Repeated start must not register another matching receiver.
        try {
            for ((action, state) in listOf(
                Intent.ACTION_MEDIA_MOUNTED to "mounted",
                Intent.ACTION_MEDIA_UNMOUNTED to "unmounted",
                Intent.ACTION_MEDIA_REMOVED to "removed",
            )) {
                val intent = volumeIntent(action)
                val receivers = matchingReceivers(app, intent)
                assertEquals(
                    "$action 携带 file: 卷路径时必须能匹配已注册的广播过滤器",
                    1,
                    receivers.size,
                )
                assertFalse(matches(app, Intent(action)))
                assertFalse(matches(app, Intent(action, Uri.parse("content://test/volume"))))

                // Call only the matched receiver in this JVM; no broadcast is sent.
                events.clear()
                val receiver = receivers.single()
                assertEquals(Context.RECEIVER_NOT_EXPORTED, receiver.flags)
                receiver.broadcastReceiver.onReceive(app, intent)
                val event = events.single()
                assertEquals(TriggerKinds.STORAGE_MEDIA, event.kind)
                assertEquals(TriggerSource.BROADCAST, event.source)
                assertEquals(mapOf("event" to state, "storage.path" to "/storage/test-volume"), event.data)
            }
        } finally {
            source.stop()
        }
    }

    @Test
    fun stopRemovesAllRegistrationsBeforeRestart() {
        val app = app()
        val source = source(app)
        source.start()
        source.stop()
        assertTrue("停止后所有过滤器应一起解绑", shadowOf(app).registeredReceivers.isEmpty())

        source.start()
        try {
            assertEquals(1, matchingReceivers(app, Intent(Intent.ACTION_TIME_CHANGED)).size)
        } finally {
            source.stop()
        }
        assertTrue(shadowOf(app).registeredReceivers.isEmpty())
    }

    @Test
    fun systemBroadcastsWithoutDataStillMatch() {
        val app = app()
        val source = source(app)
        source.start()
        try {
            for (action in listOf(
                Intent.ACTION_TIME_CHANGED,
                Intent.ACTION_TIMEZONE_CHANGED,
                Intent.ACTION_SHUTDOWN,
                Intent.ACTION_DEVICE_STORAGE_LOW,
                LocationManager.PROVIDERS_CHANGED_ACTION,
                LocationManager.MODE_CHANGED_ACTION,
                NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED,
                PowerManager.ACTION_POWER_SAVE_MODE_CHANGED,
                Intent.ACTION_CONFIGURATION_CHANGED,
                UsbManager.ACTION_USB_DEVICE_ATTACHED,
                UsbManager.ACTION_USB_DEVICE_DETACHED,
            )) {
                assertTrue(
                    "$action 没有 data，仍必须由无 scheme 的过滤器接收",
                    matches(app, Intent(action)),
                )
            }
        } finally {
            source.stop()
        }
    }

    @Test
    fun userBroadcastRegistersRequestedActionsAndEmitsTheirData() {
        val app = app()
        val events = mutableListOf<TriggerEvent>()
        val source = source(app) { events += it }
        source.start()
        val component = TriggerComponent(
            typeId = TriggerTypes.USER_BROADCAST,
            name = "广播",
            params = mapOf(
                "actions" to JsonPrimitive("com.example.ONE\ncom.example.TWO"),
                "dataScheme" to JsonPrimitive("https"),
            ),
        )
        val rule = TriggerRule(
            id = "broadcast-rule",
            cmdId = 1L,
            name = "广播规则",
            enabled = true,
            triggers = listOf(component),
        )
        source.sync(listOf(rule))
        try {
            val intent = Intent("com.example.ONE").setData(Uri.parse("https://example.com/path"))
            val receivers = matchingReceivers(app, intent)
            assertEquals("用户 action 必须注册一个接收器", 1, receivers.size)
            events.clear()
            receivers.single().broadcastReceiver.onReceive(app, intent)
            val event = events.single()
            assertEquals(TriggerKinds.USER_BROADCAST, event.kind)
            assertEquals("com.example.ONE", event.data["broadcast.action"])
            assertEquals("https", event.data["broadcast.scheme"])
            assertEquals("https://example.com/path", event.data["broadcast.data"])
        } finally {
            source.stop()
        }
    }

    @Test
    fun packageBroadcastsStillMatchTheirPackageScheme() {
        val app = app()
        val source = source(app)
        source.start()
        try {
            val added = Intent(Intent.ACTION_PACKAGE_ADDED)
                .setData(Uri.parse("package:com.example.app"))
            assertTrue(
                "包安装广播必须继续匹配 package: scheme",
                matches(app, added),
            )
        } finally {
            source.stop()
        }
    }
}

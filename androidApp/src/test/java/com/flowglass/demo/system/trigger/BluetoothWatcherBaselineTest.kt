package com.flowglass.demo.system.trigger

import android.Manifest
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Intent
import android.os.Looper
import com.flowglass.engine.trigger.TriggerBinding
import com.flowglass.engine.trigger.TriggerComponent
import com.flowglass.engine.trigger.TriggerEvent
import com.flowglass.engine.trigger.TriggerKinds
import com.flowglass.engine.trigger.TriggerMatcher
import com.flowglass.engine.trigger.TriggerRule
import com.flowglass.engine.trigger.TriggerSource
import com.flowglass.engine.trigger.TriggerStateStore
import com.flowglass.engine.trigger.TriggerTypes
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowBluetoothDevice

/**
 * 初始化基线时按 profile 选用受支持的查询途径。单个 profile 不受支持（例如
 * BluetoothManager.getConnectedDevices 不支持 A2DP/HEADSET）不能把已经查到的音频设备
 * 一起丢掉，更不能把“查询失败”当成“确定没有连接”。启动快照只建立已知基线，不是真实的
 * 连接/断开广播边沿。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class BluetoothWatcherBaselineTest {
    private fun app() = RuntimeEnvironment.getApplication().also {
        shadowOf(it).grantPermissions(Manifest.permission.BLUETOOTH_CONNECT)
        shadowOf(it).clearRegisteredReceivers()
        val adapter = it.getSystemService(BluetoothManager::class.java).adapter
        shadowOf(adapter).setEnabled(true)
        // No actual profile service is bound; Robolectric invokes the synthetic public profile proxy.
        shadowOf(adapter).setProfileProxy(BluetoothProfile.A2DP, profile(emptyList()))
        shadowOf(adapter).setProfileProxy(BluetoothProfile.HEADSET, profile(emptyList()))
    }

    private fun device(address: String, name: String): BluetoothDevice =
        ShadowBluetoothDevice.newInstance(address).also {
            Shadow.extract<ShadowBluetoothDevice>(it).setName(name)
        }

    private fun profile(devices: List<BluetoothDevice>, fail: Boolean = false) = object : BluetoothProfile {
        override fun getConnectedDevices(): List<BluetoothDevice> {
            if (fail) throw IllegalStateException("profile unavailable")
            return devices
        }
        override fun getDevicesMatchingConnectionStates(states: IntArray): List<BluetoothDevice> = devices
        override fun getConnectionState(device: BluetoothDevice): Int =
            if (device in devices) BluetoothProfile.STATE_CONNECTED else BluetoothProfile.STATE_DISCONNECTED
    }

    @Test
    fun theFirstRealDisconnectUsesTheExistingHeadsetBaseline() {
        val app = app()
        val headset = device("02:00:00:00:00:01", "测试耳机")
        val androidAdapter = app.getSystemService(BluetoothManager::class.java).adapter
        val adapter = shadowOf(androidAdapter)
        adapter.setProfileProxy(BluetoothProfile.HEADSET, profile(listOf(headset)))
        val states = TriggerStateStore()
        val component = TriggerComponent(typeId = TriggerTypes.BLUETOOTH, name = "蓝牙断开", params = mapOf(
            "state" to JsonPrimitive("disconnected"), "name" to JsonPrimitive("测试耳机"),
        ))
        val rule = TriggerRule(id = "rule", cmdId = 1, name = "蓝牙断开", enabled = true, triggers = listOf(component))
        val binding = TriggerBinding(rule, 0, component, TriggerSource.BLUETOOTH)
        val emitted = mutableListOf<Map<String, String>>()
        val matched = mutableListOf<Boolean>()
        val watcher = BluetoothWatcher(
            context = app,
            emit = { kind, source, data ->
                emitted += data
                matched += TriggerMatcher.matches(binding, TriggerEvent(kind, source, 1000L, data), states)
            },
            connectedDevices = { _, _ -> throw IllegalArgumentException("未能读取 GATT") },
        )
        watcher.start()
        try {
            app.sendBroadcast(Intent(BluetoothDevice.ACTION_ACL_DISCONNECTED).putExtra(BluetoothDevice.EXTRA_DEVICE, headset))
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals("初始化不能丢掉音频 profile 的真实设备，首次断开必须命中", listOf(false, true), matched)
            assertEquals(listOf("connected", "disconnected"), emitted.map { it["state"] })
            assertEquals("测试耳机", emitted.first()["name"])
            assertTrue("快照完成后必须关闭临时 profile proxy", !adapter.hasActiveProfileProxy(BluetoothProfile.HEADSET))
        } finally {
            watcher.stop()
        }
    }

    @Test
    fun allProfileQueriesFailingIsNotADisconnectedBaseline() {
        val app = app()
        val adapter = shadowOf(app.getSystemService(BluetoothManager::class.java).adapter)
        adapter.setProfileProxy(BluetoothProfile.A2DP, profile(emptyList(), fail = true))
        adapter.setProfileProxy(BluetoothProfile.HEADSET, profile(emptyList(), fail = true))
        val emitted = mutableListOf<Map<String, String>>()
        val watcher = BluetoothWatcher(
            context = app,
            emit = { _, _, data -> emitted += data },
            connectedDevices = { _, profile ->
                throw IllegalArgumentException("Profile not supported: $profile")
            },
        )

        watcher.start()
        try {
            assertTrue(
                "所有 profile 查询都失败时状态未知，不能伪造 disconnected 基线",
                emitted.isEmpty(),
            )
        } finally {
            watcher.stop()
        }
    }

    @Test
    fun aSuccessfulEmptyQueryStillSeedsTheDisconnectedBaseline() {
        val app = app()
        val emitted = mutableListOf<Map<String, String>>()
        val watcher = BluetoothWatcher(
            context = app,
            emit = { _, _, data -> emitted += data },
            connectedDevices = { _, _ -> emptyList() },
        )

        watcher.start()
        try {
            assertEquals(
                "查询成功且确实没有设备时，仍要建立 disconnected 基线",
                listOf("disconnected"),
                emitted.map { it["state"] },
            )
        } finally {
            watcher.stop()
        }
    }

    @Test
    fun baselineSnapshotNeverFiresAConnectedRuleEvenWithSeveralDevices() {
        val app = app()
        val first = device("02:00:00:00:00:11", "耳机 A")
        val second = device("02:00:00:00:00:12", "耳机 B")
        val third = device("02:00:00:00:00:13", "耳机 C")
        val adapter = shadowOf(app.getSystemService(BluetoothManager::class.java).adapter)
        adapter.setProfileProxy(BluetoothProfile.A2DP, profile(listOf(first, second)))
        val states = TriggerStateStore()
        val component = TriggerComponent(typeId = TriggerTypes.BLUETOOTH, name = "蓝牙连接", params = mapOf(
            "state" to JsonPrimitive("connected"),
        ))
        val rule = TriggerRule(id = "any", cmdId = 1, name = "任意设备", enabled = true, triggers = listOf(component))
        val binding = TriggerBinding(rule, 0, component, TriggerSource.BLUETOOTH)
        val events = mutableListOf<Map<String, String>>()
        val watcher = BluetoothWatcher(
            context = app,
            emit = { _, _, data -> events += data },
            connectedDevices = { _, _ -> emptyList() },
        )

        watcher.start()
        try {
            val baseline = events.toList()
            val baselineMatches = baseline.map {
                TriggerMatcher.matches(
                    binding,
                    TriggerEvent(TriggerKinds.BLUETOOTH, TriggerSource.BLUETOOTH, 1000L, it),
                    states,
                )
            }
            assertTrue(
                "初始化快照只是基线，不能把第二台已连接设备当成新的连接边沿",
                baselineMatches.none { it },
            )

            app.sendBroadcast(Intent(BluetoothDevice.ACTION_ACL_CONNECTED).putExtra(BluetoothDevice.EXTRA_DEVICE, third))
            shadowOf(Looper.getMainLooper()).idle()
            val live = events.drop(baseline.size)
            assertEquals("实时连接广播仍必须产生边沿", 1, live.size)
            assertTrue(
                "实时 ACL_CONNECTED 必须命中连接规则",
                TriggerMatcher.matches(
                    binding,
                    TriggerEvent(TriggerKinds.BLUETOOTH, TriggerSource.BLUETOOTH, 1000L, live.single()),
                    states,
                ),
            )
        } finally {
            watcher.stop()
        }
    }

    @Test
    fun aSecondConnectedSnapshotWouldBeInterpretedAsALiveEdgeByTheRawMatcher() {
        val component = TriggerComponent(typeId = TriggerTypes.BLUETOOTH, name = "蓝牙连接", params = mapOf(
            "state" to JsonPrimitive("connected"),
        ))
        val rule = TriggerRule(id = "any", cmdId = 1, name = "任意设备", enabled = true, triggers = listOf(component))
        val binding = TriggerBinding(rule, 0, component, TriggerSource.BLUETOOTH)
        val states = TriggerStateStore()
        val results = listOf("耳机 A", "耳机 B").map {
            TriggerMatcher.matches(binding, TriggerEvent(
                TriggerKinds.BLUETOOTH, TriggerSource.BLUETOOTH, 1000L,
                mapOf("state" to "connected", "name" to it),
            ), states)
        }
        // 诊断：未标记的快照事件若逐台进入匹配器，第二台会被当成真实连接。生产路径必须标记快照。
        assertEquals(listOf(false, true), results)
    }

    @Test
    fun bluetoothOffSeedsBaselineTaggedDisconnectedEvent() {
        val app = app()
        val adapter = app.getSystemService(BluetoothManager::class.java).adapter
        shadowOf(adapter).setEnabled(false)
        val events = mutableListOf<Map<String, String>>()
        val watcher = BluetoothWatcher(context = app, emit = { _, _, data -> events += data })
        watcher.start()
        try {
            assertEquals(1, events.size)
            assertEquals("disconnected", events.single()["state"])
            assertEquals("true", events.single()[TriggerMatcher.BASELINE])
        } finally {
            watcher.stop()
        }
    }
}

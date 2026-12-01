package com.flowglass.demo.system.trigger

import android.Manifest
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.NetworkInfo
import android.net.wifi.WifiManager
import android.os.Looper
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetworkCapabilities
import org.robolectric.shadows.ShadowNetworkInfo
import org.robolectric.shadows.ShadowWifiInfo

/**
 * FG-EV-05（源侧）：800ms 合并窗口只比较“是否连上”会把 A→B 的漫游吞掉；读不到 SSID 时
 * 也不能伪造空名称，否则下游无法区分“名称未知”和“没有名称”。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class WifiWatcherRoamingTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val connectivity get() = app.getSystemService(ConnectivityManager::class.java)
    private val wifi get() = app.getSystemService(WifiManager::class.java)
    private val scope = CoroutineScope(Dispatchers.Main.immediate + SupervisorJob())

    private class Recorder {
        val events = mutableListOf<Map<String, String>>()
        val emit: TriggerEmit = { _, _, data -> events += data }
    }

    @Before
    fun grantLocationAndActivateNetwork() {
        shadowOf(app).grantPermissions(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION,
        )
        shadowOf(connectivity).setDefaultNetworkActive(true)
    }

    @After
    fun stopScope() {
        scope.cancel()
    }

    /** Drives the real ConnectivityManager / WifiManager shadows the production watcher reads. */
    private fun connectWifi(ssid: String) {
        val manager = shadowOf(connectivity)
        val info = ShadowNetworkInfo.newInstance(
            NetworkInfo.DetailedState.CONNECTED,
            ConnectivityManager.TYPE_WIFI,
            0,
            true,
            NetworkInfo.State.CONNECTED,
        )
        manager.setNetworkInfo(ConnectivityManager.TYPE_WIFI, info)
        manager.setActiveNetworkInfo(info)
        val network = requireNotNull(connectivity.activeNetwork)
        val capabilities = ShadowNetworkCapabilities.newInstance()
        shadowOf(capabilities).addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
        manager.setNetworkCapabilities(network, capabilities)
        val wifiInfo = ShadowWifiInfo.newInstance()
        shadowOf(wifiInfo).setSSID("\"$ssid\"")
        shadowOf(wifi).setConnectionInfo(wifiInfo)
    }

    private fun disconnectWifi() {
        shadowOf(connectivity).setActiveNetworkInfo(null)
    }

    private fun registeredCallback() = shadowOf(connectivity).networkCallbacks.single()

    private fun idleCoalescingWindow() {
        shadowOf(Looper.getMainLooper()).idleFor(800, TimeUnit.MILLISECONDS)
    }

    @Test
    fun roamingFromOneNetworkToAnotherPublishesANewConnectedEvent() {
        connectWifi("Home")
        val recorder = Recorder()
        val watcher = WifiWatcher(app, scope, recorder.emit)
        try {
            watcher.start()
            assertEquals(
                "启动基线应报告当前网络",
                listOf(mapOf("state" to "connected", "ssid" to "Home")),
                recorder.events,
            )

            // ConnectivityManager reports onAvailable for the new network; the transport never
            // drops, so only the SSID changes.
            connectWifi("Cafe")
            registeredCallback().onAvailable(requireNotNull(connectivity.activeNetwork))
            idleCoalescingWindow()

            assertEquals(
                "从 Home 漫游到 Cafe 必须发出新的 connected 事件，实际=${recorder.events}",
                2,
                recorder.events.size,
            )
            assertEquals("Cafe", recorder.events[1]["ssid"])
            assertEquals("connected", recorder.events[1]["state"])
        } finally {
            watcher.stop()
        }
    }

    @Test
    fun anUnreadableNameIsOmittedInsteadOfBeingEmpty() {
        shadowOf(app).denyPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_COARSE_LOCATION)
        connectWifi(WifiManager.UNKNOWN_SSID)
        val recorder = Recorder()
        val watcher = WifiWatcher(app, scope, recorder.emit)
        try {
            watcher.start()
            val network = requireNotNull(connectivity.activeNetwork)
            disconnectWifi()
            registeredCallback().onLost(network)
            idleCoalescingWindow()

            assertEquals("断开仍必须上报", 2, recorder.events.size)
            assertEquals("connected", recorder.events[0]["state"])
            assertEquals("disconnected", recorder.events[1]["state"])
            assertFalse(
                "名称未知时不能伪造空名称，否则会被当成一次真实的网络名称：${recorder.events[0]}",
                recorder.events[0].containsKey("ssid"),
            )
            assertFalse(
                "断开事件也不应携带伪造的空名称：${recorder.events[1]}",
                recorder.events[1].containsKey("ssid"),
            )
        } finally {
            watcher.stop()
        }
    }
}

package com.flowglass.demo.system.privileged

import android.content.ComponentName
import android.content.ServiceConnection
import android.os.Binder
import android.os.IBinder
import android.os.ParcelFileDescriptor
import com.flowglass.demo.system.RootInfo
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ShizukuPrivilegedClientTest {

    @After
    fun tearDown() {
        PrivilegedDaemons.overrideShizukuForTests(null)
        PrivilegedDaemons.overrideForTests(null)
    }

    @Test
    fun wireRoundTripsFramesErrorsDaemonInfoAndTopActivity() {
        val frame = CapturedFrame(
            width = 4,
            height = 3,
            format = CaptureFormat.RAW_GRAY,
            bytes = ByteArray(12) { (it + 1).toByte() },
            offsetX = 10,
            offsetY = 20,
            scaleDiv = 2,
        )
        val out = ByteArrayOutputStream()
        ShizukuWire.encodeCaptureSuccess(DataOutputStream(out), frame)
        val ok = ShizukuWire.readCapture(DataInputStream(ByteArrayInputStream(out.toByteArray())))
        assertEquals(frame, (ok as PrivilegedResult.Ok).value)

        val unsupportedBytes = ByteArrayOutputStream().also {
            ShizukuWire.encodeCaptureError(DataOutputStream(it), unsupported = true, message = "当前系统不支持")
        }.toByteArray()
        val unsupported = ShizukuWire.readCapture(DataInputStream(ByteArrayInputStream(unsupportedBytes)))
        assertEquals("当前系统不支持", (unsupported as PrivilegedResult.Unsupported).reason)

        val failedBytes = ByteArrayOutputStream().also {
            ShizukuWire.encodeCaptureError(DataOutputStream(it), unsupported = false, message = "截屏失败")
        }.toByteArray()
        val failed = ShizukuWire.readCapture(DataInputStream(ByteArrayInputStream(failedBytes)))
        assertEquals("截屏失败", (failed as PrivilegedResult.Failed).reason)

        val info = DaemonInfo(1234, 2000, 35, 2, PrivilegedCapability.CAPTURE or PrivilegedCapability.FRAME_STREAM)
        assertEquals(info, ShizukuWire.decodeDaemonInfo(ShizukuWire.encodeDaemonInfo(info)))
        val top = TopActivityInfo("com.example.app", "com.example.app.Main", 10)
        assertEquals(top, ShizukuWire.decodeTopActivity(ShizukuWire.encodeTopActivity(top)))
        assertNull(ShizukuWire.decodeTopActivity(null))
    }

    @Test
    fun clientUsesAidlServiceForAllOperationsAndClosesCleanly() = runBlocking {
        val host = FakeHost()
        val service = FakeUserService()
        val client = ShizukuPrivilegedClient(
            host = host,
            serviceFactory = { service },
            bindTimeoutMs = 1_000L,
        )

        val ping = client.ping(forceRetry = true, timeoutMs = 1_000L) as PrivilegedResult.Ok
        assertEquals(4321, ping.value.pid)
        assertEquals(2000, ping.value.uid)
        assertEquals(1, host.bindCount)

        val capture = client.captureScreen(
            CaptureSpec(
                format = CaptureFormat.RAW_GRAY,
                region = CaptureRegion(1, 2, 5, 6),
                scaleDiv = 2,
                maxAgeMs = 120L,
            ),
            timeoutMs = 2_000L,
        ) as PrivilegedResult.Ok
        assertEquals(CaptureFormat.RAW_GRAY, capture.value.format)
        assertArrayEquals(service.captureBytes, capture.value.bytes)
        assertEquals(1, service.lastHasRegion)
        assertEquals(1, service.lastLeft)
        assertEquals(2, service.lastTop)
        assertEquals(5, service.lastRight)
        assertEquals(6, service.lastBottom)
        assertEquals(2, service.lastScaleDiv)
        assertEquals(120, service.lastMaxAgeMs)

        assertTrue(client.tap(100f, 200f, 60L, timeoutMs = 1_000L) is PrivilegedResult.Ok)
        assertTrue(client.swipe(1f, 2f, 30f, 40f, 250L, timeoutMs = 1_000L) is PrivilegedResult.Ok)
        assertTrue(client.injectKey(KeyInjectMode.COMBO, 113, 50, timeoutMs = 1_000L) is PrivilegedResult.Ok)
        assertEquals("tap:100.0,200.0,60", service.calls["tap"])
        assertEquals("swipe:1.0,2.0,30.0,40.0,250", service.calls["swipe"])
        assertEquals("key:3:113:50", service.calls["key"])

        assertTrue(client.setClipboard("流光剪贴板", timeoutMs = 1_000L) is PrivilegedResult.Ok)
        assertEquals("流光剪贴板", (client.getClipboard(timeoutMs = 1_000L) as PrivilegedResult.Ok).value)
        val top = (client.getTopActivity(timeoutMs = 1_000L) as PrivilegedResult.Ok).value
        assertNotNull(top)
        assertEquals("com.demo.target", top?.packageName)
        assertEquals(0, top?.userId)
        assertTrue(client.forceStopPackage("com.demo.app", 0, timeoutMs = 1_000L) is PrivilegedResult.Ok)
        assertEquals("com.demo.app@0", service.calls["forceStop"])

        client.close()
        assertTrue(service.destroyed)
        assertTrue(host.unbindCalled)
        assertTrue(host.closed)
    }

    @Test
    fun clientMapsShizukuStatesAndUnsupportedPipe() = runBlocking {
        val notInstalledHost = FakeHost(alive = false, granted = false, installedCheck = false)
        val notInstalled = ShizukuPrivilegedClient(host = notInstalledHost, serviceFactory = { FakeUserService() })
        assertEquals(ShizukuBackendState.NOT_INSTALLED, notInstalled.state())
        val res1 = notInstalled.ping(forceRetry = true, timeoutMs = 500L)
        assertTrue(res1 is PrivilegedResult.Unsupported)
        assertTrue((res1 as PrivilegedResult.Unsupported).reason.contains("未安装"))

        val notRunningHost = FakeHost(alive = false, granted = false, installedCheck = true)
        val notRunning = ShizukuPrivilegedClient(host = notRunningHost, serviceFactory = { FakeUserService() })
        assertEquals(ShizukuBackendState.NOT_RUNNING, notRunning.state())
        assertTrue((notRunning.ping(forceRetry = true, timeoutMs = 500L) as PrivilegedResult.Unsupported).reason.contains("未启动"))

        val unauthorizedHost = FakeHost(alive = true, granted = false)
        val unauthorized = ShizukuPrivilegedClient(host = unauthorizedHost, serviceFactory = { FakeUserService() })
        assertEquals(ShizukuBackendState.UNAUTHORIZED, unauthorized.state())
        assertTrue((unauthorized.ping(forceRetry = true, timeoutMs = 500L) as PrivilegedResult.Unsupported).reason.contains("未授权"))
        unauthorized.requestPermission(1001)
        assertEquals(1001, unauthorizedHost.requestedPermissionCode)

        val service = FakeUserService().apply { captureUnsupported = true }
        val host = FakeHost()
        val unsupportedClient = ShizukuPrivilegedClient(host = host, serviceFactory = { service })
        val capture = unsupportedClient.captureScreen(CaptureSpec(CaptureFormat.RAW_RGBA, null), timeoutMs = 1_000L)
        assertTrue(capture is PrivilegedResult.Unsupported)
        assertTrue((capture as PrivilegedResult.Unsupported).reason.contains("当前系统不支持"))
    }

    @Test
    fun clientCircuitBreakerCoolsDownAndForceRetryRecovers() = runBlocking {
        var nowMs = 10_000L
        val host = FakeHost().apply { bindShouldFail = true }
        val service = FakeUserService()
        val client = ShizukuPrivilegedClient(
            host = host,
            serviceFactory = { service },
            clockMs = { nowMs },
            bindTimeoutMs = 300L,
            cooldownMs = 60_000L,
            maxConsecutiveFailures = 2,
        )
        assertTrue(client.ping(forceRetry = false, timeoutMs = 300L) is PrivilegedResult.Failed)
        assertTrue(client.ping(forceRetry = false, timeoutMs = 300L) is PrivilegedResult.Failed)
        assertEquals(2, host.bindCount)

        nowMs += 5_000L
        val cooled = client.ping(forceRetry = false, timeoutMs = 300L)
        assertTrue(cooled is PrivilegedResult.Failed)
        assertTrue((cooled as PrivilegedResult.Failed).reason.contains("冷却"))
        assertEquals(2, host.bindCount)

        host.bindShouldFail = false
        val recovered = client.ping(forceRetry = true, timeoutMs = 1_000L)
        assertTrue(recovered is PrivilegedResult.Ok)
        assertEquals(3, host.bindCount)
        client.close()
    }

    @Test
    fun clientRebindsAfterBinderDeathAndRejectsReservedForceStop() = runBlocking {
        val host = FakeHost()
        val service = FakeUserService()
        val client = ShizukuPrivilegedClient(host = host, serviceFactory = { service })
        assertTrue(client.ping(forceRetry = true, timeoutMs = 1_000L) is PrivilegedResult.Ok)
        assertEquals(1, host.bindCount)
        host.fireBinderDead()
        assertTrue(client.ping(forceRetry = false, timeoutMs = 1_000L) is PrivilegedResult.Ok)
        assertEquals(2, host.bindCount)
        assertTrue(client.forceStopPackage("android", 0, timeoutMs = 1_000L) is PrivilegedResult.Failed)
        assertTrue(client.forceStopPackage("com.android.systemui", 0, timeoutMs = 1_000L) is PrivilegedResult.Failed)
        client.close()
    }

    @Test
    fun routingPrefersGrantedRootThenShizukuThenFallback() {
        val rootBackend = FakeBackend("root")
        val shizukuBackend = FakeBackend("shizuku")
        PrivilegedDaemons.overrideForTests { rootBackend }
        PrivilegedDaemons.overrideShizukuForTests(shizukuBackend)
        val granted = RootInfo(suFound = true, granted = true, uidLine = "uid=0(root)", manager = "Magisk", suPath = "/system/bin/su")
        val denied = granted.copy(granted = false)
        assertTrue(PrivilegedDaemons.selectAutoBackend(granted, shizukuBackend) === rootBackend)
        assertTrue(PrivilegedDaemons.selectAutoBackend(denied, shizukuBackend) === shizukuBackend)
        assertTrue(PrivilegedDaemons.selectAutoBackend(null, shizukuBackend) === shizukuBackend)
        assertNull(PrivilegedDaemons.selectAutoBackend(denied, null))
        assertTrue(PrivilegedDaemons.shizukuBackendOrNull() === shizukuBackend)
    }

    private class FakeBackend(private val label: String) : PrivilegedBackend {
        override suspend fun ping(forceRetry: Boolean, timeoutMs: Long): PrivilegedResult<DaemonInfo> =
            PrivilegedResult.Failed(label)

        override suspend fun captureScreen(format: CaptureFormat, region: CaptureRegion?, timeoutMs: Long): PrivilegedResult<CapturedFrame> =
            PrivilegedResult.Failed(label)

        override suspend fun tap(x: Float, y: Float, durationMs: Long, timeoutMs: Long): PrivilegedResult<Unit> =
            PrivilegedResult.Failed(label)

        override suspend fun swipe(
            startX: Float, startY: Float, endX: Float, endY: Float, durationMs: Long, timeoutMs: Long,
        ): PrivilegedResult<Unit> = PrivilegedResult.Failed(label)

        override suspend fun injectKey(
            mode: KeyInjectMode, keyCode: Int, secondKeyCode: Int, timeoutMs: Long,
        ): PrivilegedResult<Unit> = PrivilegedResult.Failed(label)

        override suspend fun getClipboard(timeoutMs: Long): PrivilegedResult<String?> = PrivilegedResult.Failed(label)
        override suspend fun setClipboard(text: String, timeoutMs: Long): PrivilegedResult<Unit> = PrivilegedResult.Failed(label)
        override suspend fun getTopActivity(timeoutMs: Long): PrivilegedResult<TopActivityInfo?> = PrivilegedResult.Failed(label)
        override suspend fun close() = Unit
    }

    private class FakeHost(
        alive: Boolean = true,
        granted: Boolean = true,
        installedCheck: Boolean = true,
    ) : ShizukuHost {
        var alive = alive
        var granted = granted
        var installed = installedCheck
        var bindShouldFail = false
        var bindCount = 0
        var unbindCalled = false
        var closed = false
        var requestedPermissionCode = -1
        private var connection: ServiceConnection? = null
        private var deadListener: (() -> Unit)? = null

        override fun isInstalled(): Boolean = installed
        override fun isBinderAlive(): Boolean = alive
        override fun isPermissionGranted(): Boolean = granted
        override fun bind(serviceClass: Class<*>, connection: ServiceConnection): Boolean {
            this.connection = connection
            bindCount++
            if (bindShouldFail) return false
            val mockBinder = Binder()
            connection.onServiceConnected(ComponentName("com.flowglass.demo", serviceClass.name), mockBinder)
            return true
        }

        override fun unbind(connection: ServiceConnection) {
            unbindCalled = true
        }

        override fun addBinderDeadListener(listener: () -> Unit) {
            deadListener = listener
        }

        override fun requestPermission(permissionCode: Int) {
            requestedPermissionCode = permissionCode
        }

        override fun close() {
            closed = true
        }

        fun fireBinderDead() {
            deadListener?.invoke()
        }
    }

    private class FakeUserService : IPrivilegedUserService.Stub() {
        val calls = mutableMapOf<String, String>()
        val captureBytes = byteArrayOf(9, 8, 7, 6)
        var captureUnsupported = false
        var destroyed = false
        var lastHasRegion = -1
        var lastLeft = -1
        var lastTop = -1
        var lastRight = -1
        var lastBottom = -1
        var lastScaleDiv = -1
        var lastMaxAgeMs = -1
        private var clip: String? = null

        override fun destroy() {
            destroyed = true
        }

        override fun ping(): String = ShizukuWire.encodeDaemonInfo(
            DaemonInfo(
                pid = 4321,
                uid = 2000,
                sdkInt = 35,
                protocolVersion = PrivilegedProtocol.PROTOCOL_VERSION.toInt(),
                capabilities = PrivilegedCapability.INPUT or PrivilegedCapability.CAPTURE or
                    PrivilegedCapability.FRAME_STREAM or PrivilegedCapability.REGION_CAPTURE,
            ),
        )

        override fun captureScreen(
            formatWire: Int,
            hasRegion: Int,
            left: Int,
            top: Int,
            right: Int,
            bottom: Int,
            scaleDiv: Int,
            maxAgeMs: Int,
        ): ParcelFileDescriptor {
            lastHasRegion = hasRegion
            lastLeft = left
            lastTop = top
            lastRight = right
            lastBottom = bottom
            lastScaleDiv = scaleDiv
            lastMaxAgeMs = maxAgeMs
            val pipe = ParcelFileDescriptor.createPipe()
            ParcelFileDescriptor.AutoCloseOutputStream(pipe[1]).use { stream ->
                DataOutputStream(stream).use { out ->
                    if (captureUnsupported) {
                        ShizukuWire.encodeCaptureError(out, unsupported = true, message = "当前系统不支持截屏")
                    } else {
                        val format = CaptureFormat.fromWireCode(formatWire) ?: CaptureFormat.RAW_RGBA
                        ShizukuWire.encodeCaptureSuccess(
                            out,
                            CapturedFrame(2, 2, format, captureBytes.copyOf(), offsetX = left, offsetY = top, scaleDiv = scaleDiv),
                        )
                    }
                }
            }
            return pipe[0]
        }

        override fun tap(x: Float, y: Float, durationMs: Long) {
            calls["tap"] = "tap:$x,$y,$durationMs"
        }

        override fun swipe(startX: Float, startY: Float, endX: Float, endY: Float, durationMs: Long) {
            calls["swipe"] = "swipe:$startX,$startY,$endX,$endY,$durationMs"
        }

        override fun injectKey(modeWire: Int, keyCode: Int, secondKeyCode: Int) {
            calls["key"] = "key:$modeWire:$keyCode:$secondKeyCode"
        }

        override fun getClipboard(): String? = clip

        override fun setClipboard(text: String?) {
            clip = text
        }

        override fun getTopActivity(): String? = "com.demo.target\ncom.demo.Main\n0"

        override fun forceStopPackage(packageName: String?, userId: Int): Boolean {
            if (packageName == "android" || packageName == "com.android.systemui" || packageName == "com.flowglass.demo") {
                return false
            }
            calls["forceStop"] = "$packageName@$userId"
            return true
        }
    }
}

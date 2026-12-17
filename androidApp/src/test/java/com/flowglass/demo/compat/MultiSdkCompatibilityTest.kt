package com.flowglass.demo.compat

import android.app.Application
import android.os.Looper
import android.view.WindowManager
import androidx.compose.foundation.text.BasicText
import androidx.navigationevent.NavigationEventDispatcherOwner
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import com.flowglass.demo.system.DisplayWindowCompat
import com.flowglass.demo.system.ForegroundStartAction
import com.flowglass.demo.system.ForegroundTypeState
import com.flowglass.demo.system.Perms
import com.flowglass.demo.system.exec.LocalNetworkGuard
import com.flowglass.demo.system.exec.OverlayHost
import com.flowglass.demo.ui.AppStyle
import com.flowglass.demo.ui.C
import com.flowglass.demo.ui.GlassHighlight
import com.flowglass.demo.ui.GlassRenderTier
import com.flowglass.demo.ui.GraphicsCapability
import com.flowglass.demo.ui.UiStyle
import com.flowglass.demo.ui.glassFill
import org.junit.After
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
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MultiSdkCompatibilityTest {
    private var savedStyle = UiStyle.MIUIX

    @After
    fun tearDown() {
        AppStyle.current = savedStyle
        GraphicsCapability.resetForTest()
    }

    @Test
    fun cutoutModeUsesApiSafeConstantsForEveryVersionBranch() {
        val params = WindowManager.LayoutParams()
        val defaultMode = params.layoutInDisplayCutoutMode
        DisplayWindowCompat.applyFullScreenCutoutMode(params, 26)
        assertEquals("API 26 不应写入刘海模式", defaultMode, params.layoutInDisplayCutoutMode)
        DisplayWindowCompat.applyFullScreenCutoutMode(params, 27)
        assertEquals("API 27 不应写入刘海模式", defaultMode, params.layoutInDisplayCutoutMode)
        DisplayWindowCompat.applyFullScreenCutoutMode(params, 28)
        assertEquals(
            "API 28–29 必须使用 shortEdges 而非 API 30 的 ALWAYS",
            WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES,
            params.layoutInDisplayCutoutMode,
        )
        DisplayWindowCompat.applyFullScreenCutoutMode(params, 29)
        assertEquals(
            WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES,
            params.layoutInDisplayCutoutMode,
        )
        DisplayWindowCompat.applyFullScreenCutoutMode(params, 30)
        assertEquals(
            "API 30+ 才允许 ALWAYS",
            WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS,
            params.layoutInDisplayCutoutMode,
        )
        DisplayWindowCompat.applyFullScreenCutoutMode(params, 35)
        assertEquals(
            WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS,
            params.layoutInDisplayCutoutMode,
        )
    }

    @Test
    @Config(sdk = [26])
    fun api26FallsBackToHighOpacityGlassFill() {
        savedStyle = AppStyle.current
        AppStyle.current = UiStyle.GLASS
        assertEquals(GlassRenderTier.OPAQUE_FALLBACK, GraphicsCapability.resolveTier())
        assertFalse(GraphicsCapability.blurActive())
        val filled = glassFill(C.Glass)
        assertTrue("API 26 渲染兜底填充必须接近不透明，实际 ${filled.alpha}", filled.alpha >= 0.92f)
        assertEquals(C.Glass.red, filled.red, 0.001f)
    }

    @Test
    @Config(sdk = [30])
    fun api30FallsBackToHighOpacityGlassFill() {
        savedStyle = AppStyle.current
        AppStyle.current = UiStyle.GLASS
        assertEquals(GlassRenderTier.OPAQUE_FALLBACK, GraphicsCapability.resolveTier())
        val filled = glassFill(C.Glass)
        assertTrue("API 30 渲染兜底填充必须接近不透明，实际 ${filled.alpha}", filled.alpha >= 0.92f)
    }

    @Test
    @Config(sdk = [32])
    fun api32UsesBlurOnlyTierAndKeepsDesignedAlpha() {
        savedStyle = AppStyle.current
        AppStyle.current = UiStyle.GLASS
        assertEquals(GlassRenderTier.BLUR_ONLY, GraphicsCapability.resolveTier())
        assertTrue(GraphicsCapability.blurActive())
        val filled = glassFill(C.Glass)
        assertEquals(C.Glass.alpha, filled.alpha, 0.001f)
    }

    @Test
    @Config(sdk = [35])
    fun api35UsesFullShaderTier() {
        savedStyle = AppStyle.current
        AppStyle.current = UiStyle.GLASS
        assertEquals(GlassRenderTier.FULL_AGSL, GraphicsCapability.resolveTier())
        assertTrue(GraphicsCapability.blurActive())
        assertEquals(C.Glass.alpha, glassFill(C.Glass).alpha, 0.001f)
    }

    @Test
    fun lowRamPowerSaveAndManualToggleUseOpaqueFallback() {
        savedStyle = AppStyle.current
        AppStyle.current = UiStyle.GLASS
        try {
            assertEquals(GlassRenderTier.OPAQUE_FALLBACK, GraphicsCapability.resolveTier(isLowRam = true))
            assertEquals(GlassRenderTier.OPAQUE_FALLBACK, GraphicsCapability.resolveTier(isPowerSave = true))
            GraphicsCapability.runtimeOverrideForTest = GlassRenderTier.OPAQUE_FALLBACK
            assertFalse(GraphicsCapability.blurActive())
            assertEquals(null, GlassHighlight.Panel)
            GraphicsCapability.runtimeOverrideForTest = null
            GraphicsCapability.userReducedTransparency = true
            assertFalse(GraphicsCapability.blurActive())
            val filled = glassFill(C.Glass)
            assertTrue("手动降级必须走高不透明填充", filled.alpha >= 0.92f)
            assertEquals("降级时玻璃高光应关闭", null, GlassHighlight.Panel)
        } finally {
            GraphicsCapability.resetForTest()
        }
    }

    @Test
    @Config(sdk = [35], application = Application::class)
    fun overlayHostProvidesNavigationOwnerForEveryTheme() {
        val app = RuntimeEnvironment.getApplication()
        savedStyle = AppStyle.current
        for (style in UiStyle.entries) {
            AppStyle.current = style
            C.dark = false
            var owner: NavigationEventDispatcherOwner? = null
            val host = OverlayHost(
                context = app,
                width = WindowManager.LayoutParams.MATCH_PARENT,
                height = WindowManager.LayoutParams.MATCH_PARENT,
                gravity = android.view.Gravity.CENTER,
                flags = WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            ) { _ ->
                owner = LocalNavigationEventDispatcherOwner.current
                BasicText("兼容测试")
            }
            try {
                assertTrue("OverlayHost($style) 应能挂载", host.show())
                val looper = shadowOf(Looper.getMainLooper())
                val deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos()
                while (owner == null && System.nanoTime() < deadline) {
                    looper.idleFor(Duration.ofMillis(32))
                    Thread.sleep(10)
                }
                assertNotNull("OverlayHost($style) 必须向应用上下文 ComposeView 提供 NavigationEventDispatcherOwner", owner)
            } finally {
                host.hide()
            }
        }
    }

    @Test
    @Config(sdk = [26, 30, 33, 34, 35])
    fun permissionCatalogAndForegroundTypesHoldAcrossSdks() {
        val keys = Perms.all.map { it.key }
        assertTrue("权限目录必须始终包含通知权限", "notify" in keys)
        assertTrue("本地网络权限条目在 API 37 前也必须存在", "local_network" in keys)
        val local = Perms.all.first { it.key == "local_network" }
        assertTrue("API 37 前本地网络权限按已满足处理", local.check(RuntimeEnvironment.getApplication()))

        val state = ForegroundTypeState()
        assertEquals(ForegroundStartAction.SPECIAL_USE, state.next(includeLocation = false))
        state.onStarted(ForegroundStartAction.SPECIAL_USE)
        assertEquals(ForegroundStartAction.NONE, state.next(includeLocation = false))
        assertEquals(ForegroundStartAction.LOCATION, state.next(includeLocation = true))
        state.onStarted(ForegroundStartAction.LOCATION)
        assertTrue("升级位置类型后必须保留 location 位", state.hasLocation)
        assertEquals(ForegroundStartAction.NONE, state.next(includeLocation = false))
    }

    @Test
    fun localNetworkHostClassifierHandlesPrivateIpv4Ipv6AndLocalDomains() {
        listOf(
            "10.0.0.1",
            "172.16.0.1",
            "172.31.255.254",
            "192.168.1.20",
            "127.0.0.1",
            "169.254.10.2",
            "100.64.0.1",
            "localhost",
            "printer.local",
            "printer.local.",
            "::1",
            "fe80::1",
            "fd00::1",
            "::ffff:192.168.1.2",
        ).forEach { host ->
            assertTrue("$host 应识别为本地/私网主机", LocalNetworkGuard.isPrivateOrLocalHost(host))
        }
        listOf(
            "8.8.8.8",
            "1.1.1.1",
            "example.com",
            "172.32.0.1",
            "192.169.1.1",
            "::ffff:8.8.8.8",
            "",
        ).forEach { host ->
            assertFalse("$host 不应识别为本地/私网主机", LocalNetworkGuard.isPrivateOrLocalHost(host))
        }
        assertTrue(LocalNetworkGuard.hostOf("http://192.168.1.8:8080/api") == "192.168.1.8")
    }
}

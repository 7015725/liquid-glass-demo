package com.flowglass.demo.system.exec

import android.app.Application
import android.os.Looper
import android.view.WindowManager
import androidx.navigationevent.NavigationEventDispatcherOwner
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import com.flowglass.demo.system.clipboard.OverlayBackContainer
import com.flowglass.demo.ui.AppStyle
import com.flowglass.demo.ui.C
import com.flowglass.demo.ui.UiStyle
import org.junit.After
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import top.yukonga.miuix.kmp.basic.Scaffold as MiuixScaffold
import top.yukonga.miuix.kmp.overlay.OverlayDialog
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class OverlayHostNavigationOwnerTest {
    private var savedStyle = UiStyle.GLASS

    @Before
    fun setUp() {
        savedStyle = AppStyle.current
        AppStyle.current = UiStyle.MIUIX
        C.dark = false
    }

    @After
    fun tearDown() {
        AppStyle.current = savedStyle
    }

    @Test
    fun overlayHostProvidesNavigationOwnerAndBackClosesMiuixOverlay() {
        val app = RuntimeEnvironment.getApplication()
        var owner: NavigationEventDispatcherOwner? = null
        var backRequested = false
        var dismissed = false
        val host = OverlayHost(
            context = app,
            width = WindowManager.LayoutParams.MATCH_PARENT,
            height = WindowManager.LayoutParams.MATCH_PARENT,
            gravity = android.view.Gravity.CENTER,
            flags = WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            onDismissed = { dismissed = true },
        ) { dismiss ->
            owner = LocalNavigationEventDispatcherOwner.current
            MiuixScaffold {
                OverlayDialog(
                    show = true,
                    title = "测试浮层",
                    onDismissRequest = {
                        backRequested = true
                        dismiss()
                    },
                ) {}
            }
        }
        assertTrue("OverlayHost 应能挂载覆盖窗", host.show())
        val looper = shadowOf(Looper.getMainLooper())
        val deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos()
        while (owner == null && System.nanoTime() < deadline) {
            looper.idleFor(Duration.ofMillis(32))
            Thread.sleep(10)
        }
        assertNotNull("OverlayHost 必须向应用上下文 ComposeView 注入 NavigationEventDispatcherOwner", owner)

        val rootField = OverlayHost::class.java.getDeclaredField("rootView").apply { isAccessible = true }
        val root = rootField.get(host) as OverlayBackContainer
        root.invokeSystemBackForTest()
        val backDeadline = System.nanoTime() + Duration.ofSeconds(5).toNanos()
        while (!backRequested && System.nanoTime() < backDeadline) {
            looper.idleFor(Duration.ofMillis(32))
            Thread.sleep(10)
        }
        assertTrue("平台返回应触发 Miuix 浮层关闭，而不是抛出 No NavigationEventDispatcher", backRequested)
        assertTrue("浮层关闭回调应被执行", dismissed)
        host.hide()
    }
}

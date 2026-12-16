package com.flowglass.demo.system.clipboard

import android.app.Application
import android.graphics.Color
import android.os.Looper
import android.view.ContextThemeWrapper
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.setViewTreeOnBackPressedDispatcherOwner
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.navigationevent.NavigationEventDispatcher
import androidx.navigationevent.NavigationEventDispatcherOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.flowglass.demo.ui.AppStyle
import com.flowglass.demo.ui.C
import com.flowglass.demo.ui.MiuixTextStyles
import com.flowglass.demo.ui.UiStyle
import com.flowglass.demo.ui.miuixColorScheme
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class ClipboardOverlayNavigationOwnerTest {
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

    @OptIn(ExperimentalComposeUiApi::class)
    @Test
    fun miuixSheetComposesInApplicationContextWhenNavigationOwnerIsProvided() {
        val app = RuntimeEnvironment.getApplication()
        val store = ClipboardHistoryStore(app)
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        val activity = controller.get()
        try {
            store.record(
                ClipboardEntry(
                    changedAt = System.currentTimeMillis(),
                    changedAtText = "刚刚",
                    packageName = "",
                    userId = 0,
                    mimeType = "text/plain",
                    label = "",
                    content = "应用上下文浮窗内容",
                    contentLength = "应用上下文浮窗内容".length,
                    source = ClipboardCaptureSource.FOREGROUND,
                    truncated = false,
                ),
            )
            val owner = object : NavigationEventDispatcherOwner {
                override val navigationEventDispatcher = NavigationEventDispatcher()
            }
            // The real overlay ComposeView uses the application context, which is not a
            // NavigationEventDispatcherOwner. Miuix's OverlayBottomSheet registers a
            // NavigationBackHandler during composition, so the overlay root must provide the
            // owner explicitly or opening the sheet crashes with "No NavigationEventDispatcher".
            val overlayContext = ContextThemeWrapper(app, android.R.style.Theme_DeviceDefault_NoActionBar)
            val compose = ComposeView(overlayContext).apply {
                setBackgroundColor(Color.TRANSPARENT)
                setViewTreeLifecycleOwner(activity)
                setViewTreeSavedStateRegistryOwner(activity)
                setViewTreeOnBackPressedDispatcherOwner(activity)
                setContent {
                    OverlayNavigationOwnerProvider(owner) {
                        MiuixTheme(
                            colors = miuixColorScheme(C.palette, dark = false),
                            textStyles = MiuixTextStyles,
                        ) {
                            ClipboardOverlayScreen(
                                store = store,
                                refreshTick = 0,
                                canInsert = false,
                                onClose = {},
                                onCopy = {},
                                onInsert = {},
                            )
                        }
                    }
                }
            }
            activity.setContentView(compose)
            val decor = activity.window.decorView
            val looper = shadowOf(Looper.getMainLooper())
            val deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos()
            var texts = emptyList<String>()
            while (System.nanoTime() < deadline) {
                looper.idleFor(Duration.ofMillis(32))
                decor.measure(
                    View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY),
                )
                decor.layout(0, 0, 1080, 1920)
                texts = overlayText(decor)
                if ("全局剪贴板" in texts) break
                Thread.sleep(10)
            }
            assertTrue("Miuix 浮窗应在应用上下文覆盖窗中完成组合：$texts", "全局剪贴板" in texts)
        } finally {
            controller.pause().stop().destroy()
            store.close()
        }
    }

    @OptIn(ExperimentalComposeUiApi::class)
    private fun overlayText(view: View): List<String> {
        fun text(node: SemanticsNode): List<String> =
            node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } +
                node.children.flatMap(::text)
        return if (view is ViewRootForTest) {
            view.measureAndLayoutForTest()
            text(view.semanticsOwner.unmergedRootSemanticsNode)
        } else if (view is ViewGroup) {
            (0 until view.childCount).flatMap { overlayText(view.getChildAt(it)) }
        } else {
            emptyList()
        }
    }
}

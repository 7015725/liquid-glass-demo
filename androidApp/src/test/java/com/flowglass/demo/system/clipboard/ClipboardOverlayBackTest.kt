package com.flowglass.demo.system.clipboard

import android.app.Application
import android.view.KeyEvent
import androidx.activity.OnBackPressedCallback
import androidx.activity.OnBackPressedDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, manifest = Config.NONE)
class ClipboardOverlayBackTest {
    @Test
    fun keycodeBackInvokesRegisteredBackHandler() {
        val context = RuntimeEnvironment.getApplication()
        var handled = 0
        var fallback = 0
        val dispatcher = OnBackPressedDispatcher { fallback++ }
        dispatcher.addCallback(object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                handled++
            }
        })
        val container = OverlayBackContainer(context, dispatcher)

        val down = KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK)
        val up = KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK)
        assertTrue(container.dispatchKeyEvent(down))
        assertTrue(container.dispatchKeyEvent(up))
        assertEquals(1, handled)
        assertEquals(0, fallback)
    }

    @Test
    fun systemBackInvocationTriggersFallbackWhenNoInnerCallbackEnabled() {
        val context = RuntimeEnvironment.getApplication()
        var closed = 0
        val dispatcher = OnBackPressedDispatcher { closed++ }
        val container = OverlayBackContainer(context, dispatcher)

        container.invokeSystemBackForTest()
        assertEquals(1, closed)
    }

    @Test
    fun overlayBackContainerForwardsSystemBackToOwnerSink() {
        val context = RuntimeEnvironment.getApplication()
        var fallback = 0
        var forwarded = 0
        val dispatcher = OnBackPressedDispatcher { fallback++ }
        val container = OverlayBackContainer(context, dispatcher, onBack = { forwarded++ })

        container.invokeSystemBackForTest()
        val down = KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_BACK)
        val up = KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_BACK)
        assertTrue(container.dispatchKeyEvent(down))
        assertTrue(container.dispatchKeyEvent(up))
        assertEquals(2, forwarded)
        assertEquals(0, fallback)
    }
}

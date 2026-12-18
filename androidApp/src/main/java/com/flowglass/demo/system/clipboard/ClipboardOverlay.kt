package com.flowglass.demo.system.clipboard

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.Toast
import android.window.OnBackInvokedCallback
import android.window.OnBackInvokedDispatcher
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.OnBackPressedDispatcherOwner
import androidx.activity.setViewTreeOnBackPressedDispatcherOwner
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.navigationevent.DirectNavigationEventInput
import androidx.navigationevent.NavigationEvent
import androidx.navigationevent.NavigationEventDispatcher
import androidx.navigationevent.NavigationEventDispatcherOwner
import androidx.navigationevent.OnBackCompletedFallback
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import com.flowglass.demo.ui.resolveDark
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.flowglass.demo.system.Root
import com.flowglass.demo.system.RootInfo
import com.flowglass.demo.system.exec.StepStatus
import com.flowglass.demo.system.exec.TextInputTask
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.theme.MiuixTheme

internal object ClipboardOverlay {
    private var window: OverlayWindow? = null
    private val insertScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    fun show(context: Context): Boolean {
        val app = context.applicationContext
        if (!Settings.canDrawOverlays(app)) return false
        val existing = window
        if (existing != null && !existing.closeRequested.value) {
            existing.refresh()
            return true
        }
        if (existing != null) existing.finishHide()
        val created = OverlayWindow(
            app,
            canInsert = TextInputTask.hasFocusedEditable() || Root.findSu() != null,
        )
        return if (created.show()) {
            window = created
            true
        } else {
            false
        }
    }

    fun hide() {
        window?.requestClose()
    }

    internal fun onWindowClosed(closed: OverlayWindow) {
        if (window === closed) window = null
    }

    /**
     * Selection closes the picker so the previous app can regain input focus, then inserts the
     * entry at its caret. If no field accepts the text, preserve the old copy behavior.
     */
    fun insertText(context: Context, text: String) {
        val app = context.applicationContext
        hide()
        insertScope.launch {
            val deadline = System.currentTimeMillis() + 1_200L
            while (window != null && System.currentTimeMillis() < deadline) delay(16)
            delay(220)
            val root = resolveRoot()
            // Root can inject without a separate focus probe: on newer ROMs the
            // dumpsys input_method format no longer exposes mServedView reliably.
            // Only the unrooted/accessibility-only path needs a focus check here.
            if (root == null && !TextInputTask.hasFocusedInput(null)) {
                copyToClipboard(app, text)
                Toast.makeText(app, "未找到输入框，已复制", Toast.LENGTH_SHORT).show()
                return@launch
            }
            val outcome = TextInputTask.run(app, text, root)
            if (outcome.status == StepStatus.SUCCESS) {
                Toast.makeText(app, "已输入到当前输入框", Toast.LENGTH_SHORT).show()
            } else {
                copyToClipboard(app, text)
                val detail = outcome.detail.replace('\n', ' ').take(60)
                val message = if (root == null) {
                    "未找到输入框，已复制"
                } else {
                    "输入失败：$detail，已复制"
                }
                Toast.makeText(app, message, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private suspend fun resolveRoot(): RootInfo? {
        val cached = runCatching { Root.check(request = false) }.getOrNull()
            ?.takeIf { it.granted }
        if (cached != null) return cached
        if (Root.findSu() == null) return null
        // The Root layer may not have been refreshed yet in this process; ask once so
        // the overlay follows the Root-first convention instead of silently copying.
        return runCatching { Root.check(request = true) }.getOrNull()
            ?.takeIf { it.granted }
    }

    private fun copyToClipboard(context: Context, text: String) {
        ClipboardArchive.suppressNext(text)
        context.getSystemService(android.content.ClipboardManager::class.java)
            ?.setPrimaryClip(android.content.ClipData.newPlainText("流光剪贴板", text))
    }
}

internal class OverlayBackContainer(
    context: Context,
    private val backDispatcher: OnBackPressedDispatcher,
    private val onBack: () -> Unit = { backDispatcher.onBackPressed() },
) : FrameLayout(context) {
    private var backCallback: Any? = null

    init {
        isFocusable = true
        isFocusableInTouchMode = true
        setBackgroundColor(Color.TRANSPARENT)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && backCallback == null) {
            val dispatcher = findOnBackInvokedDispatcher() ?: return
            val callback = OnBackInvokedCallback { onBack() }
            dispatcher.registerOnBackInvokedCallback(
                OnBackInvokedDispatcher.PRIORITY_DEFAULT,
                callback,
            )
            backCallback = callback
        }
    }

    override fun onDetachedFromWindow() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val callback = backCallback as? OnBackInvokedCallback
            if (callback != null) {
                runCatching { findOnBackInvokedDispatcher()?.unregisterOnBackInvokedCallback(callback) }
                backCallback = null
            }
        }
        super.onDetachedFromWindow()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.keyCode == KeyEvent.KEYCODE_BACK) {
            val state = keyDispatcherState
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                state?.startTracking(event, this)
                return true
            }
            if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) {
                onBack()
                return true
            }
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    internal fun invokeSystemBackForTest() {
        onBack()
    }
}

internal class OverlayWindow(
    private val context: Context,
    private val canInsert: Boolean,
) :
    LifecycleOwner, SavedStateRegistryOwner, OnBackPressedDispatcherOwner, NavigationEventDispatcherOwner {
    private val lifecycleRegistry = LifecycleRegistry(this)
    private val savedStateController = SavedStateRegistryController.create(this)
    private val backDispatcher = OnBackPressedDispatcher { requestClose() }
    private val navigationInput = DirectNavigationEventInput()
    override val navigationEventDispatcher = NavigationEventDispatcher(
        object : OnBackCompletedFallback {
            override fun onBackCompletedFallback() {
                backDispatcher.onBackPressed()
            }
        },
    ).apply { addInput(navigationInput) }
    private val windowManager = context.getSystemService(WindowManager::class.java)
    private val mainHandler = Handler(Looper.getMainLooper())
    private var view: View? = null
    private var params: WindowManager.LayoutParams? = null
    private var closeFallbackScheduled = false
    private var navigationDisposed = false
    private val refreshTick = mutableStateOf(0)
    internal val closeRequested = mutableStateOf(false)

    override val lifecycle: Lifecycle get() = lifecycleRegistry
    override val savedStateRegistry: SavedStateRegistry get() = savedStateController.savedStateRegistry
    override val onBackPressedDispatcher: OnBackPressedDispatcher get() = backDispatcher

    fun refresh() {
        refreshTick.value += 1
    }

    fun show(): Boolean {
        val wm = windowManager ?: return false
        if (view != null) return true
        savedStateController.performRestore(null)
        val layout = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            if (Build.VERSION.SDK_INT >= 26) {
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            } else {
                @Suppress("DEPRECATION")
                WindowManager.LayoutParams.TYPE_PHONE
            },
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
            if (Build.VERSION.SDK_INT >= 28) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        com.flowglass.demo.ui.AppStyle.current =
            com.flowglass.demo.ui.AppearanceSettings.readUiStyle(context)
        com.flowglass.demo.ui.C.dark = com.flowglass.demo.ui.AppearanceSettings.read(context)
            .resolveDark(
                (context.resources.configuration.uiMode and
                    android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
                    android.content.res.Configuration.UI_MODE_NIGHT_YES,
            )
        val compose = ComposeView(context).apply {
            setBackgroundColor(Color.TRANSPARENT)
            setViewTreeLifecycleOwner(this@OverlayWindow)
            setViewTreeSavedStateRegistryOwner(this@OverlayWindow)
            setViewTreeOnBackPressedDispatcherOwner(this@OverlayWindow)
            setContent {
                OverlayNavigationOwnerProvider(this@OverlayWindow) {
                    val store = androidx.compose.runtime.remember {
                        ClipboardArchive.sharedStore(context)
                    }
                    val content = @androidx.compose.runtime.Composable {
                        ClipboardOverlayScreen(
                            store = store,
                            refreshTick = refreshTick.value,
                            canInsert = canInsert,
                            onClose = { requestClose() },
                            onCopy = { entry ->
                                ClipboardArchive.suppressNext(entry.content)
                                context.getSystemService(android.content.ClipboardManager::class.java)
                                    ?.setPrimaryClip(
                                        android.content.ClipData.newPlainText("流光剪贴板", entry.content),
                                    )
                            },
                            onInsert = { entry -> ClipboardOverlay.insertText(context, entry.content) },
                            closeRequested = closeRequested.value,
                            onDismissFinished = { finishHide() },
                        )
                    }
                    when (com.flowglass.demo.ui.AppStyle.current) {
                        com.flowglass.demo.ui.UiStyle.MIUIX -> MiuixTheme(
                            colors = com.flowglass.demo.ui.miuixColorScheme(
                                com.flowglass.demo.ui.C.palette,
                                com.flowglass.demo.ui.C.dark,
                            ),
                            textStyles = com.flowglass.demo.ui.MiuixTextStyles,
                        ) {
                            content()
                        }
                        com.flowglass.demo.ui.UiStyle.COUI -> com.flowglass.demo.ui.CouiThemeRoot { content() }
                        com.flowglass.demo.ui.UiStyle.GLASS -> content()
                    }
                }
            }
        }
        val container = OverlayBackContainer(
            context,
            backDispatcher,
            onBack = { handleBack() },
        ).apply {
            setViewTreeLifecycleOwner(this@OverlayWindow)
            setViewTreeSavedStateRegistryOwner(this@OverlayWindow)
            setViewTreeOnBackPressedDispatcherOwner(this@OverlayWindow)
            addView(
                compose,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT,
                ),
            )
        }
        return try {
            lifecycleRegistry.currentState = Lifecycle.State.RESUMED
            wm.addView(container, layout)
            container.requestFocus()
            view = container
            params = layout
            applySystemBarsAppearance(container)
            true
        } catch (_: Throwable) {
            lifecycleRegistry.currentState = Lifecycle.State.DESTROYED
            false
        }
    }

    private fun handleBack() {
        navigationInput.backStarted(NavigationEvent())
        navigationInput.backCompleted()
    }

    fun requestClose() {
        if (view == null) return
        closeRequested.value = true
        if (closeFallbackScheduled) return
        closeFallbackScheduled = true
        mainHandler.postDelayed(
            {
                closeFallbackScheduled = false
                if (view != null) finishHide()
            },
            1_100L,
        )
    }

    internal fun finishHide() {
        mainHandler.removeCallbacksAndMessages(null)
        closeFallbackScheduled = false
        if (!navigationDisposed) {
            navigationDisposed = true
            runCatching { navigationEventDispatcher.dispose() }
        }
        val wm = windowManager ?: return
        view?.let { runCatching { wm.removeView(it) } }
        view = null
        params = null
        lifecycleRegistry.currentState = Lifecycle.State.DESTROYED
        ClipboardOverlay.onWindowClosed(this)
    }

    private fun applySystemBarsAppearance(container: View) {
        val dark = com.flowglass.demo.ui.C.dark
        if (Build.VERSION.SDK_INT >= 30) {
            val mask = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            val appearance = if (dark) 0 else WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
            container.windowInsetsController?.setSystemBarsAppearance(appearance, mask)
        } else {
            @Suppress("DEPRECATION")
            val clear = container.systemUiVisibility and
                View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR.inv() and
                View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR.inv()
            @Suppress("DEPRECATION")
            container.systemUiVisibility =
                if (dark) clear else clear or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        }
    }
}

@androidx.compose.runtime.Composable
internal fun OverlayNavigationOwnerProvider(
    owner: NavigationEventDispatcherOwner,
    content: @androidx.compose.runtime.Composable () -> Unit,
) {
    CompositionLocalProvider(LocalNavigationEventDispatcherOwner provides owner) {
        content()
    }
}

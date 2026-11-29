package com.flowglass.demo.xposed

import android.content.Context
import android.content.Intent
import android.hardware.input.InputManager
import android.media.AudioManager
import android.net.Uri
import android.os.SystemClock
import android.os.Vibrator
import android.view.KeyEvent
import com.flowglass.engine.trigger.SystemComponentEntry

/**
 * Action implementations that genuinely work from `system_server`.
 *
 * Everything here is best-effort and side-effect checked: a missing service, a denied internal
 * call or a malformed parameter returns a failure instead of throwing, because these run inside
 * the process that owns the whole UI.
 */
internal class SystemActionExecutor(
    private val contextProvider: () -> Context?,
    private val log: (String) -> Unit,
) : SystemActionRunner {

    override fun supports(typeId: String): Boolean = SystemActionCatalog.supports(typeId)

    override fun run(
        entry: SystemComponentEntry,
        variables: MutableMap<String, Any?>,
    ): SystemStepOutcome = runCatching {
        when (entry.typeId) {
            "action.delay" -> delay(entry)
            "action.global_action" -> globalAction(entry)
            "action.launch_app" -> launchApp(entry)
            "action.set_volume" -> setVolume(entry)
            "action.vibrate" -> vibrate(entry)
            "action.open_url" -> openUrl(entry)
            "action.toast" -> toast(entry, variables)
            else -> SystemStepOutcome(false, SystemActionCatalog.appOnlyReason(entry.typeId))
        }
    }.getOrElse { failure ->
        SystemStepOutcome(false, "${failure.javaClass.simpleName}: ${failure.message}")
    }

    private fun delay(entry: SystemComponentEntry): SystemStepOutcome {
        val ms = (SystemActionCatalog.intParam(entry, "duration") ?: 1_000L)
            .coerceIn(0L, MAX_DELAY_MS)
        Thread.sleep(ms)
        return SystemStepOutcome(true, "slept ${ms}ms")
    }

    private fun globalAction(entry: SystemComponentEntry): SystemStepOutcome {
        val action = SystemActionCatalog.textParam(entry, "action") ?: "home"
        val keyCode = when (action) {
            "back" -> KeyEvent.KEYCODE_BACK
            "home" -> KeyEvent.KEYCODE_HOME
            "recents" -> KeyEvent.KEYCODE_APP_SWITCH
            else -> return SystemStepOutcome(false, "unsupported navigation: $action")
        }
        return if (injectKey(keyCode)) {
            SystemStepOutcome(true, "injected $action")
        } else {
            SystemStepOutcome(false, "inject failed for $action")
        }
    }

    private fun injectKey(keyCode: Int): Boolean {
        val inputManager = runCatching {
            val clazz = Class.forName("android.hardware.input.InputManager")
            clazz.getMethod("getInstance").invoke(null) as InputManager
        }.getOrNull() ?: return false
        val downTime = SystemClock.uptimeMillis()
        val down = KeyEvent(downTime, downTime, KeyEvent.ACTION_DOWN, keyCode, 0)
        val up = KeyEvent(downTime, downTime + 20, KeyEvent.ACTION_UP, keyCode, 0)
        val inject = inputManager.javaClass.getMethod(
            "injectInputEvent",
            android.view.InputEvent::class.java,
            Int::class.javaPrimitiveType,
        )
        inject.invoke(inputManager, down, 0)
        inject.invoke(inputManager, up, 0)
        return true
    }

    private fun launchApp(entry: SystemComponentEntry): SystemStepOutcome {
        val context = contextProvider() ?: return SystemStepOutcome(false, "no system context")
        val pkg = SystemActionCatalog.textParam(entry, "package")
            ?: return SystemStepOutcome(false, "missing package")
        val intent = context.packageManager.getLaunchIntentForPackage(pkg)
            ?: return SystemStepOutcome(false, "no launcher activity: $pkg")
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        // system uid starts activities without the background-start restriction that kills the
        // app-side launcher when the app was swiped away.
        runCatching { context.startActivity(intent) }.onFailure { failure ->
            log("launch_app failed: ${failure.javaClass.simpleName}: ${failure.message}")
            return SystemStepOutcome(false, "start failed")
        }
        return SystemStepOutcome(true, "launched $pkg")
    }

    private fun setVolume(entry: SystemComponentEntry): SystemStepOutcome {
        val context = contextProvider() ?: return SystemStepOutcome(false, "no system context")
        val percent = (SystemActionCatalog.intParam(entry, "value") ?: 50L).coerceIn(0L, 100L)
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            ?: return SystemStepOutcome(false, "no audio service")
        val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        val index = (max * percent / 100L).toInt().coerceIn(0, max)
        audio.setStreamVolume(AudioManager.STREAM_MUSIC, index, 0)
        return SystemStepOutcome(true, "volume $index/$max")
    }

    private fun vibrate(entry: SystemComponentEntry): SystemStepOutcome {
        val context = contextProvider() ?: return SystemStepOutcome(false, "no system context")
        val ms = (SystemActionCatalog.intParam(entry, "duration") ?: 500L)
            .coerceIn(1L, MAX_VIBRATE_MS)
        val vibrator = context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            ?: return SystemStepOutcome(false, "no vibrator")
        vibrator.vibrate(ms)
        return SystemStepOutcome(true, "vibrated ${ms}ms")
    }

    private fun toast(
        entry: SystemComponentEntry,
        variables: MutableMap<String, Any?>,
    ): SystemStepOutcome {
        val context = contextProvider() ?: return SystemStepOutcome(false, "no system context")
        val template = SystemActionCatalog.textParam(entry, "text") ?: return SystemStepOutcome(false, "missing text")
        val text = SystemTemplate.render(template, variables)
        val long = SystemActionCatalog.textParam(entry, "duration") == "long"
        val duration = if (long) android.widget.Toast.LENGTH_LONG else android.widget.Toast.LENGTH_SHORT
        // Toast needs a Looper: we run on the runtime worker, so hand it to the main thread.
        mainHandler.post {
            runCatching { android.widget.Toast.makeText(context, text, duration).show() }
                .onFailure { log("toast failed: ${it.javaClass.simpleName}: ${it.message}") }
        }
        return SystemStepOutcome(true, "toast queued")
    }

    private fun openUrl(entry: SystemComponentEntry): SystemStepOutcome {
        val context = contextProvider() ?: return SystemStepOutcome(false, "no system context")
        val url = SystemActionCatalog.textParam(entry, "url")
            ?: return SystemStepOutcome(false, "missing url")
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            return SystemStepOutcome(false, "url must be http(s)")
        }
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
        return SystemStepOutcome(true, "opened url")
    }

    private val mainHandler by lazy { android.os.Handler(android.os.Looper.getMainLooper()) }

    private companion object {
        const val MAX_DELAY_MS = 10 * 60 * 1000L
        const val MAX_VIBRATE_MS = 5_000L
    }
}

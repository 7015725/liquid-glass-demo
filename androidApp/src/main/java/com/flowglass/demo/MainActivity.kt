package com.flowglass.demo

import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.flowglass.demo.system.KeepAlive
import com.flowglass.demo.system.SysTick
import com.flowglass.demo.system.SystemHookSettings
import com.flowglass.demo.system.SystemUiSettings
import com.flowglass.demo.system.trigger.TriggerService
import com.flowglass.demo.ui.AppearanceSettings
import com.flowglass.demo.ui.AppStyle
import com.flowglass.demo.ui.C
import com.flowglass.demo.ui.FlowGlassApp
import com.flowglass.demo.ui.isSystemDark
import com.flowglass.demo.ui.resolveDark

/** Keeps transparent edge-to-edge system bars aligned with the active light/dark palette. */
internal fun enableFlowglassEdgeToEdge(activity: ComponentActivity, dark: Boolean) {
    val transparent = Color.TRANSPARENT
    activity.enableEdgeToEdge(
        statusBarStyle = if (dark) {
            SystemBarStyle.dark(transparent)
        } else {
            SystemBarStyle.light(transparent, transparent)
        },
        navigationBarStyle = if (dark) {
            SystemBarStyle.dark(transparent)
        } else {
            SystemBarStyle.light(transparent, transparent)
        },
    )
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val seedDark = AppearanceSettings.read(this).resolveDark(isSystemDark())
        enableFlowglassEdgeToEdge(this, seedDark)
        // Seed the palette before the first frame to avoid a light flash on a dark launch.
        C.dark = seedDark
        AppStyle.current = AppearanceSettings.readUiStyle(this)
        com.flowglass.demo.ui.GraphicsCapability.refreshRuntime(this)
        // The LSPosed scope is the opt-in; clear an old persisted "off" from builds with switches.
        SystemHookSettings.migrateToAutoEnabled(this)
        SystemUiSettings.migrateToAutoEnabled(this)
        setContent { FlowGlassApp() }
    }

    override fun onResume() {
        super.onResume()
        KeepAlive.ensure(this)
        TriggerService.ensureStarted(this, allowLocationUpgrade = true)
        SysTick.tick++
    }
}

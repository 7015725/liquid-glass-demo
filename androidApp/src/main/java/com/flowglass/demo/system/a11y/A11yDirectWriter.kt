package com.flowglass.demo.system.a11y

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.Settings

/**
 * In-process write of `enabled_accessibility_services`, used when the one-click root grant has
 * given the app `WRITE_SECURE_SETTINGS`. Without that permission nothing here runs and the
 * watchdog falls back to the root script — a normal install cannot reach the setting.
 */
internal object A11yDirectWriter {
    fun canWrite(context: Context): Boolean =
        context.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) ==
            PackageManager.PERMISSION_GRANTED

    /** Appends [component] if the setting changed and re-reads it; true means it is enabled. */
    fun enable(context: Context, component: String): Boolean {
        if (!canWrite(context)) return false
        val canonical = A11yServiceCatalog.canonicalComponent(component) ?: return false
        val raw = Settings.Secure.getString(
            context.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
        ).orEmpty()
        val next = append(raw, canonical) ?: return true
        val written = runCatching {
            Settings.Secure.putString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
                next,
            )
        }.isSuccess
        if (!written) return false
        // The master switch is already on when the policy allows a write; re-assert it for the
        // boot case where the list survived but the switch was reset by the ROM.
        runCatching {
            Settings.Secure.putInt(context.contentResolver, Settings.Secure.ACCESSIBILITY_ENABLED, 1)
        }
        return canonical in A11yServiceCatalog.enabledComponents(context)
    }

    /** Returns the new value, or null when [component] is already in [current]. */
    internal fun append(current: String, component: String): String? {
        // `settings get` returns the literal "null" when the key was never written.
        val parts = current.split(':').filter { it.isNotBlank() && it != "null" }
        if (parts.any { A11yServiceCatalog.canonicalComponent(it) == component }) return null
        return (parts + component).joinToString(":")
    }
}

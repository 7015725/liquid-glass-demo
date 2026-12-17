package com.flowglass.demo.ui

import android.content.Context
import android.content.res.Configuration

/** User-selected appearance mode. SYSTEM follows the current configuration. */
enum class ThemeMode(val label: String, val description: String) {
    SYSTEM("跟随系统", "自动随系统浅色或深色切换"),
    LIGHT("浅色", "始终使用浅色"),
    DARK("深色", "始终使用深色"),
}

fun ThemeMode.resolveDark(systemDark: Boolean): Boolean = when (this) {
    ThemeMode.SYSTEM -> systemDark
    ThemeMode.LIGHT -> false
    ThemeMode.DARK -> true
}

fun Context.isSystemDark(): Boolean =
    (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
        Configuration.UI_MODE_NIGHT_YES

object AppearanceSettings {
    private const val PREFS = "appearance"
    private const val KEY_THEME = "theme_mode"
    private const val KEY_UI_STYLE = "ui_style"
    private const val KEY_REDUCED_TRANSPARENCY = "reduced_transparency"

    fun read(context: Context): ThemeMode {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_THEME, null)
        return ThemeMode.entries.firstOrNull { it.name == raw } ?: ThemeMode.SYSTEM
    }

    fun write(context: Context, mode: ThemeMode) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_THEME, mode.name)
            .apply()
    }

    fun readUiStyle(context: Context): UiStyle {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_UI_STYLE, null)
        // Miuix is the shipping default; an explicit choice (including glass) is persisted and wins.
        return UiStyle.entries.firstOrNull { it.name == raw } ?: UiStyle.MIUIX
    }

    fun writeUiStyle(context: Context, style: UiStyle) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_UI_STYLE, style.name)
            .apply()
    }

    fun readReducedTransparency(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_REDUCED_TRANSPARENCY, false)

    fun writeReducedTransparency(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_REDUCED_TRANSPARENCY, enabled)
            .apply()
    }
}

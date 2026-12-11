package com.flowglass.demo.ui.editor

import android.content.Context
import io.github.rosemoe.sora.langs.textmate.TextMateColorScheme
import io.github.rosemoe.sora.langs.textmate.registry.FileProviderRegistry
import io.github.rosemoe.sora.langs.textmate.registry.GrammarRegistry
import io.github.rosemoe.sora.langs.textmate.registry.ThemeRegistry
import io.github.rosemoe.sora.langs.textmate.registry.model.ThemeModel
import io.github.rosemoe.sora.langs.textmate.registry.provider.AssetsFileResolver
import io.github.rosemoe.sora.widget.schemes.EditorColorScheme
import org.eclipse.tm4e.core.registry.IThemeSource

/**
 * Lazy, idempotent initialization for Sora Editor's TextMate grammar & theme registries.
 *
 * Initialized on demand rather than solely inside `FlowApp.onCreate()` so Robolectric tests that
 * instantiate `ScriptActionEditorPage` with a bare `Application` still resolve grammars and themes.
 */
internal object SoraTextMateRegistry {
    const val LIGHT_THEME = "flowglass-light"
    const val DARK_THEME = "flowglass-dark"
    private const val LANGUAGES_MANIFEST = "textmate/languages.json"

    private val lock = Any()

    @Volatile
    private var initialized = false

    fun themeName(dark: Boolean): String = if (dark) DARK_THEME else LIGHT_THEME

    fun ensureInitialized(context: Context): Boolean {
        if (initialized) return true
        synchronized(lock) {
            if (initialized) return true
            return runCatching {
                val assets = context.applicationContext.assets
                FileProviderRegistry.getInstance().addFileProvider(AssetsFileResolver(assets))
                val themeRegistry = ThemeRegistry.getInstance()
                loadTheme(themeRegistry, LIGHT_THEME, "textmate/themes/$LIGHT_THEME.json", dark = false)
                loadTheme(themeRegistry, DARK_THEME, "textmate/themes/$DARK_THEME.json", dark = true)
                themeRegistry.setTheme(LIGHT_THEME)
                GrammarRegistry.getInstance().loadGrammars(LANGUAGES_MANIFEST)
                initialized = true
                true
            }.getOrDefault(false)
        }
    }

    private fun loadTheme(
        registry: ThemeRegistry,
        name: String,
        assetPath: String,
        dark: Boolean,
    ) {
        val stream = FileProviderRegistry.getInstance().tryGetInputStream(assetPath)
            ?: error("Missing TextMate theme asset: $assetPath")
        val source = IThemeSource.fromInputStream(stream, assetPath, null)
        val model = ThemeModel(source, name).apply { isDark = dark }
        registry.loadTheme(model)
    }

    fun selectTheme(dark: Boolean) {
        if (!initialized) return
        runCatching {
            ThemeRegistry.getInstance().setTheme(themeName(dark))
        }
    }

    fun createColorScheme(context: Context, dark: Boolean): EditorColorScheme {
        if (!ensureInitialized(context)) {
            return FallbackColorScheme(dark)
        }
        return runCatching {
            val registry = ThemeRegistry.getInstance()
            registry.setTheme(themeName(dark))
            TextMateColorScheme.create(registry)
        }.getOrElse { FallbackColorScheme(dark) }
    }

    private class FallbackColorScheme(dark: Boolean) : EditorColorScheme(dark)
}

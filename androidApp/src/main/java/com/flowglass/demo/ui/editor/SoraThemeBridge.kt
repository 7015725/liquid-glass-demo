package com.flowglass.demo.ui.editor

import androidx.compose.ui.graphics.toArgb
import com.flowglass.demo.ui.Palette
import io.github.rosemoe.sora.widget.schemes.EditorColorScheme

/**
 * Aligns Sora Editor's chrome colors (surface, gutter, active line, selection, completion popup,
 * text action bar, search matches) with the active Flowglass [Palette] across Light/Dark and
 * Liquid Glass/Miuix styles, without hardcoding any hex color values in Kotlin.
 */
internal object SoraThemeBridge {
    fun applyPalette(scheme: EditorColorScheme, palette: Palette) {
        val surface = palette.card.toArgb()
        val tonal = palette.tonal.toArgb()
        val primary = palette.primary.toArgb()
        val primarySoft = palette.primarySoft.toArgb()
        val onSurface = palette.onSurface.toArgb()
        val muted = palette.muted.toArgb()
        val divider = palette.divider.toArgb()

        scheme.setColor(EditorColorScheme.WHOLE_BACKGROUND, surface)
        scheme.setColor(EditorColorScheme.LINE_NUMBER_BACKGROUND, surface)
        scheme.setColor(EditorColorScheme.LINE_NUMBER, muted)
        scheme.setColor(EditorColorScheme.LINE_NUMBER_CURRENT, primary)
        scheme.setColor(EditorColorScheme.LINE_DIVIDER, divider)
        scheme.setColor(EditorColorScheme.STICKY_SCROLL_DIVIDER, divider)
        scheme.setColor(EditorColorScheme.TEXT_NORMAL, onSurface)
        scheme.setColor(EditorColorScheme.CURRENT_LINE, palette.tonal.copy(alpha = 0.55f).toArgb())
        scheme.setColor(EditorColorScheme.BLOCK_LINE, divider)
        scheme.setColor(EditorColorScheme.BLOCK_LINE_CURRENT, palette.primary.copy(alpha = 0.5f).toArgb())
        scheme.setColor(EditorColorScheme.SIDE_BLOCK_LINE, divider)

        scheme.setColor(EditorColorScheme.SELECTION_INSERT, primary)
        scheme.setColor(EditorColorScheme.SELECTION_HANDLE, primary)
        scheme.setColor(EditorColorScheme.SELECTED_TEXT_BACKGROUND, primarySoft)
        scheme.setColor(EditorColorScheme.HIGHLIGHTED_DELIMITERS_BACKGROUND, primarySoft)
        scheme.setColor(EditorColorScheme.HIGHLIGHTED_DELIMITERS_FOREGROUND, primary)
        scheme.setColor(EditorColorScheme.HIGHLIGHTED_DELIMITERS_UNDERLINE, primary)

        scheme.setColor(EditorColorScheme.MATCHED_TEXT_BACKGROUND, palette.warnSoft.toArgb())
        scheme.setColor(EditorColorScheme.MATCHED_TEXT_BORDER, palette.warnText.toArgb())

        scheme.setColor(EditorColorScheme.COMPLETION_WND_BACKGROUND, surface)
        scheme.setColor(EditorColorScheme.COMPLETION_WND_CORNER, divider)
        scheme.setColor(EditorColorScheme.COMPLETION_WND_TEXT_PRIMARY, onSurface)
        scheme.setColor(EditorColorScheme.COMPLETION_WND_TEXT_SECONDARY, muted)
        scheme.setColor(EditorColorScheme.COMPLETION_WND_TEXT_MATCHED, primary)
        scheme.setColor(EditorColorScheme.COMPLETION_WND_ITEM_CURRENT, primarySoft)

        scheme.setColor(EditorColorScheme.TEXT_ACTION_WINDOW_BACKGROUND, surface)
        scheme.setColor(EditorColorScheme.TEXT_ACTION_WINDOW_ICON_COLOR, onSurface)
        scheme.setColor(EditorColorScheme.LINE_NUMBER_PANEL, tonal)
        scheme.setColor(EditorColorScheme.LINE_NUMBER_PANEL_TEXT, onSurface)
        scheme.setColor(EditorColorScheme.SCROLL_BAR_THUMB, palette.muted.copy(alpha = 0.35f).toArgb())
        scheme.setColor(EditorColorScheme.SCROLL_BAR_THUMB_PRESSED, primary)
    }
}

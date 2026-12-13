package com.flowglass.demo.ui.editor

import android.content.Context
import android.graphics.Typeface
import android.os.Build
import android.util.TypedValue
import android.view.ViewGroup
import androidx.core.content.edit
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import com.flowglass.demo.ui.AppStyle
import com.flowglass.demo.ui.C
import com.flowglass.demo.ui.VariableOption
import io.github.rosemoe.sora.event.ContentChangeEvent
import io.github.rosemoe.sora.event.PublishSearchResultEvent
import io.github.rosemoe.sora.event.SelectionChangeEvent
import io.github.rosemoe.sora.event.TextSizeChangeEvent
import io.github.rosemoe.sora.widget.CodeEditor
import io.github.rosemoe.sora.widget.EditorSearcher
import io.github.rosemoe.sora.widget.component.EditorAutoCompletion
import io.github.rosemoe.sora.widget.getComponent
import io.github.rosemoe.sora.widget.subscribeAlways

internal object SoraEditorPrefs {
    private const val PREFS_NAME = "flowglass_code_editor"
    private const val KEY_FONT_SIZE_SP = "font_size_sp"
    private const val KEY_WORD_WRAP = "word_wrap"
    const val DEFAULT_FONT_SP = 14f
    const val MIN_FONT_SP = 10f
    const val MAX_FONT_SP = 28f

    fun readFontSizeSp(context: Context): Float = runCatching {
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getFloat(KEY_FONT_SIZE_SP, DEFAULT_FONT_SP)
            .coerceIn(MIN_FONT_SP, MAX_FONT_SP)
    }.getOrDefault(DEFAULT_FONT_SP)

    fun saveFontSizeSp(context: Context, sizeSp: Float) {
        runCatching {
            context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit {
                    putFloat(KEY_FONT_SIZE_SP, sizeSp.coerceIn(MIN_FONT_SP, MAX_FONT_SP))
                }
        }
    }

    fun readWordWrap(context: Context): Boolean = runCatching {
        context.applicationContext
            .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_WORD_WRAP, false)
    }.getOrDefault(false)

    fun saveWordWrap(context: Context, enabled: Boolean) {
        runCatching {
            context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit {
                    putBoolean(KEY_WORD_WRAP, enabled)
                }
        }
    }
}

/**
 * State & command bridge between Compose UI chrome (toolbar, search bar, variable picker, quick
 * symbols) and the underlying Sora [CodeEditor].
 */
@Stable
internal class SoraEditorController(
    initialText: String,
    initialWordWrap: Boolean,
    initialFontSp: Float,
) {
    private var editor: CodeEditor? = null
    private var language: FlowglassScriptLanguage? = null
    private var appliedKind: ScriptLanguageKind? = null
    private var appliedThemeKey: Pair<Boolean, Any>? = null
    private var fallbackCallback: ((String) -> Unit)? = null

    internal var lastSyncedText: String = initialText
    var currentText by mutableStateOf(initialText)
        private set
    var lineCount by mutableIntStateOf(initialText.lineSequence().count().coerceAtLeast(1))
        private set
    var cursorLine by mutableIntStateOf(1)
        private set
    var cursorColumn by mutableIntStateOf(1)
        private set
    var canUndo by mutableStateOf(false)
        private set
    var canRedo by mutableStateOf(false)
        private set
    var wordWrap by mutableStateOf(initialWordWrap)
        private set
    var fontSizeSp by mutableStateOf(initialFontSp)
        private set
    var searchMatchCount by mutableIntStateOf(0)
        private set
    var searchCurrentIndex by mutableIntStateOf(-1)
        private set

    internal fun attach(
        view: CodeEditor,
        lang: FlowglassScriptLanguage?,
        kind: ScriptLanguageKind? = null,
        themeKey: Pair<Boolean, Any>? = null,
        onTextChange: (String) -> Unit,
    ) {
        editor = view
        language = lang
        appliedKind = kind
        appliedThemeKey = themeKey
        fallbackCallback = onTextChange
        syncMetrics(view)
    }

    internal fun detach(view: CodeEditor) {
        if (editor === view) {
            editor = null
            language = null
            appliedKind = null
            appliedThemeKey = null
        }
    }

    internal fun applyLanguage(
        context: Context,
        kind: ScriptLanguageKind,
        variables: List<VariableOption>,
    ) {
        val view = editor ?: return
        if (appliedKind == kind) return
        val next = FlowglassScriptLanguage.create(context, kind, variables)
        view.tabWidth = kind.tabWidth
        view.setEditorLanguage(next)
        language = next as? FlowglassScriptLanguage
        appliedKind = kind
    }

    internal fun updateVariables(variables: List<VariableOption>) {
        language?.variables = variables
    }

    internal fun updateCallback(onTextChange: (String) -> Unit) {
        fallbackCallback = onTextChange
    }

    internal fun syncExternalText(text: String) {
        if (text == lastSyncedText) return
        lastSyncedText = text
        currentText = text
        lineCount = text.lineSequence().count().coerceAtLeast(1)
        val view = editor
        if (view != null && view.text.toString() != text) {
            view.setText(text)
            syncMetrics(view)
        }
    }

    internal fun onEditorContentChanged(view: CodeEditor, onTextChange: (String) -> Unit) {
        val updated = view.text.toString()
        syncMetrics(view)
        if (updated != lastSyncedText) {
            lastSyncedText = updated
            currentText = updated
            onTextChange(updated)
        }
    }

    internal fun syncMetrics(view: CodeEditor) {
        lineCount = view.lineCount.coerceAtLeast(1)
        val cursor = view.cursor
        cursorLine = cursor.leftLine + 1
        cursorColumn = cursor.leftColumn + 1
        canUndo = view.canUndo()
        canRedo = view.canRedo()
    }

    internal fun syncSearchState(view: CodeEditor) {
        val searcher = view.searcher
        if (searcher.hasQuery()) {
            searchMatchCount = runCatching { searcher.matchedPositionCount }.getOrDefault(0)
            searchCurrentIndex = runCatching { searcher.currentMatchedPositionIndex }.getOrDefault(-1)
        } else {
            searchMatchCount = 0
            searchCurrentIndex = -1
        }
    }

    internal fun onFontScaled(newSizePx: Float, context: Context) {
        val resources = context.resources
        val sp = if (Build.VERSION.SDK_INT >= 34) {
            TypedValue.deriveDimension(TypedValue.COMPLEX_UNIT_SP, newSizePx, resources.displayMetrics)
        } else {
            val factor = resources.displayMetrics.density * resources.configuration.fontScale.coerceAtLeast(0.5f)
            if (factor > 0f) newSizePx / factor else SoraEditorPrefs.DEFAULT_FONT_SP
        }.coerceIn(
            SoraEditorPrefs.MIN_FONT_SP,
            SoraEditorPrefs.MAX_FONT_SP,
        )
        fontSizeSp = sp
        SoraEditorPrefs.saveFontSizeSp(context, sp)
    }

    fun insertAtCursor(snippet: String) {
        val view = editor
        if (view != null) {
            view.insertText(snippet, snippet.length)
            val updated = view.text.toString()
            syncMetrics(view)
            if (updated != lastSyncedText) {
                lastSyncedText = updated
                currentText = updated
                fallbackCallback?.invoke(updated)
            }
            return
        }
        // Fallback when the AndroidView has not attached yet (e.g., unit test before layout).
        val updated = currentText + snippet
        lastSyncedText = updated
        currentText = updated
        lineCount = updated.lineSequence().count().coerceAtLeast(1)
        fallbackCallback?.invoke(updated)
    }

    fun commitSymbol(symbol: String) {
        val view = editor ?: return insertAtCursor(symbol)
        view.commitText(symbol)
        val updated = view.text.toString()
        syncMetrics(view)
        if (updated != lastSyncedText) {
            lastSyncedText = updated
            currentText = updated
            fallbackCallback?.invoke(updated)
        }
    }

    fun undo() {
        val view = editor ?: return
        if (view.canUndo()) {
            view.undo()
            syncMetrics(view)
        }
    }

    fun redo() {
        val view = editor ?: return
        if (view.canRedo()) {
            view.redo()
            syncMetrics(view)
        }
    }

    fun toggleWordWrap(context: Context) {
        val next = !wordWrap
        wordWrap = next
        editor?.isWordwrap = next
        SoraEditorPrefs.saveWordWrap(context, next)
    }

    fun search(query: String, caseSensitive: Boolean, regex: Boolean) {
        val view = editor ?: return
        if (query.isEmpty()) {
            stopSearch()
            return
        }
        val type = if (regex) {
            EditorSearcher.SearchOptions.TYPE_REGULAR_EXPRESSION
        } else {
            EditorSearcher.SearchOptions.TYPE_NORMAL
        }
        runCatching {
            view.searcher.search(query, EditorSearcher.SearchOptions(type, !caseSensitive))
        }
    }

    fun stopSearch() {
        val view = editor
        if (view != null && view.searcher.hasQuery()) {
            view.searcher.stopSearch()
        }
        searchMatchCount = 0
        searchCurrentIndex = -1
    }

    fun gotoNextMatch() {
        val view = editor ?: return
        if (view.searcher.hasQuery()) {
            runCatching { view.searcher.gotoNext() }
            syncSearchState(view)
        }
    }

    fun gotoPreviousMatch() {
        val view = editor ?: return
        if (view.searcher.hasQuery()) {
            runCatching { view.searcher.gotoPrevious() }
            syncSearchState(view)
        }
    }

    fun replaceCurrent(replacement: String) {
        val view = editor ?: return
        if (view.searcher.hasQuery()) {
            runCatching { view.searcher.replaceCurrentMatch(replacement) }
            syncSearchState(view)
        }
    }

    fun replaceAll(replacement: String) {
        val view = editor ?: return
        if (view.searcher.hasQuery()) {
            runCatching { view.searcher.replaceAll(replacement) }
        }
    }

    internal fun applyTheme(
        context: Context,
        dark: Boolean,
        styleKey: Any,
        palette: com.flowglass.demo.ui.Palette,
    ) {
        val view = editor ?: return
        val key = dark to styleKey
        if (appliedThemeKey == key) return
        val scheme = SoraTextMateRegistry.createColorScheme(context, dark)
        SoraThemeBridge.applyPalette(scheme, palette)
        view.colorScheme = scheme
        appliedThemeKey = key
        view.invalidate()
    }
}

@Composable
internal fun rememberSoraEditorController(
    key: Any?,
    initialText: String,
): SoraEditorController {
    val context = LocalContext.current
    return remember(key) {
        SoraEditorController(
            initialText = initialText,
            initialWordWrap = SoraEditorPrefs.readWordWrap(context),
            initialFontSp = SoraEditorPrefs.readFontSizeSp(context),
        )
    }
}

@Composable
internal fun SoraCodeEditor(
    text: String,
    kind: ScriptLanguageKind,
    variables: List<VariableOption>,
    controller: SoraEditorController,
    onTextChange: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val currentOnTextChange by rememberUpdatedState(onTextChange)
    val dark = C.dark
    val style = AppStyle.current
    val palette = C.palette

    LaunchedEffect(variables) {
        controller.updateVariables(variables)
    }

    LaunchedEffect(kind) {
        controller.applyLanguage(context, kind, variables)
    }

    LaunchedEffect(dark, style) {
        controller.applyTheme(context, dark, style, palette)
    }

    AndroidView(
        modifier = modifier,
        factory = { viewContext ->
            val metrics = viewContext.resources.displayMetrics
            val minPx = TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_SP,
                SoraEditorPrefs.MIN_FONT_SP,
                metrics,
            )
            val maxPx = TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_SP,
                SoraEditorPrefs.MAX_FONT_SP,
                metrics,
            )
            val scheme = SoraTextMateRegistry.createColorScheme(viewContext, dark).also {
                SoraThemeBridge.applyPalette(it, palette)
            }
            val language = FlowglassScriptLanguage.create(viewContext, kind, variables)
            val density = metrics.density
            CodeEditor(viewContext).apply {
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                )
                typefaceText = Typeface.MONOSPACE
                typefaceLineNumber = Typeface.MONOSPACE
                setTextSize(controller.fontSizeSp)
                isScalable = true
                setScaleTextSizes(minPx, maxPx)
                isLineNumberEnabled = true
                setLineNumberMarginLeft(10f * density)
                setDividerWidth(1f * density)
                setDividerMargin(8f * density, 10f * density)
                isHighlightBracketPair = true
                isBlockLineEnabled = true
                isWordwrap = controller.wordWrap
                isUndoEnabled = true
                tabWidth = kind.tabWidth
                setLineSpacing(2f, 1.25f)
                props.stickyScroll = true
                props.autoIndent = true
                props.symbolPairAutoCompletion = true
                props.deleteEmptyLineFast = false
                searcher.replaceOptions = EditorSearcher.ReplaceOptions(false)
                getComponent<EditorAutoCompletion>().setEnabledAnimation(true)

                colorScheme = scheme
                setText(text)
                setEditorLanguage(language)
                controller.lastSyncedText = text

                subscribeAlways<ContentChangeEvent> {
                    controller.onEditorContentChanged(this) { updated ->
                        currentOnTextChange(updated)
                    }
                }
                subscribeAlways<SelectionChangeEvent> {
                    controller.syncMetrics(this)
                    if (searcher.hasQuery()) {
                        controller.syncSearchState(this)
                    }
                }
                subscribeAlways<PublishSearchResultEvent> {
                    controller.syncSearchState(this)
                }
                subscribeAlways<TextSizeChangeEvent> { event ->
                    controller.onFontScaled(event.newTextSize, viewContext)
                }

                controller.attach(
                    view = this,
                    lang = language as? FlowglassScriptLanguage,
                    kind = kind,
                    themeKey = dark to style,
                    onTextChange = { updated -> currentOnTextChange(updated) },
                )
            }
        },
        update = { editor ->
            controller.updateCallback { updated -> currentOnTextChange(updated) }
            controller.updateVariables(variables)
            controller.syncExternalText(text)
            if (editor.isWordwrap != controller.wordWrap) {
                editor.isWordwrap = controller.wordWrap
            }
        },
        onRelease = { editor ->
            controller.detach(editor)
            editor.release()
        },
    )
}

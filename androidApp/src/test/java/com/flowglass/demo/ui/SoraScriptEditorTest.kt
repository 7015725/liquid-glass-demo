package com.flowglass.demo.ui

import android.app.Application
import androidx.compose.ui.graphics.toArgb
import com.flowglass.demo.ui.editor.FlowglassScriptLanguage
import com.flowglass.demo.ui.editor.ScriptLanguageKind
import com.flowglass.demo.ui.editor.SoraEditorController
import com.flowglass.demo.ui.editor.SoraEditorPrefs
import com.flowglass.demo.ui.editor.SoraTextMateRegistry
import com.flowglass.demo.ui.editor.SoraThemeBridge
import com.flowglass.engine.VariableScope
import com.flowglass.engine.VariableType
import io.github.rosemoe.sora.langs.textmate.TextMateColorScheme
import io.github.rosemoe.sora.langs.textmate.registry.GrammarRegistry
import io.github.rosemoe.sora.widget.CodeEditor
import io.github.rosemoe.sora.widget.schemes.EditorColorScheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class SoraScriptEditorTest {

    private val sampleVariables = listOf(
        VariableOption("城市", VariableScope.LOCAL, VariableType.TEXT, "局部", "上海", 0, ownerId = 1),
        VariableOption("令牌", VariableScope.GLOBAL, VariableType.TEXT, "全局", "abc", 0),
    )

    @Test
    fun textMateRegistryLoadsAllThreeScriptGrammarsAndBothThemes() {
        val context = RuntimeEnvironment.getApplication()
        assertTrue("TextMate 初始化必须成功", SoraTextMateRegistry.ensureInitialized(context))

        val sampleLines = mapOf(
            ScriptLanguageKind.SHELL to "echo \"hello \${USER}\" | grep -E 'foo'",
            ScriptLanguageKind.JAVASCRIPT to "const count = Number(get(\"run.count\") || 0) + 1;",
            ScriptLanguageKind.JAVA to "public String run() { host.log(\"ok\"); return \"done\"; }",
        )
        val registry = GrammarRegistry.getInstance()
        for (kind in ScriptLanguageKind.entries) {
            val grammar = registry.findGrammar(kind.scopeName)
            assertNotNull("缺少 ${kind.displayName} TextMate 语法：${kind.scopeName}", grammar)
            val tokenized = grammar!!.tokenizeLine(sampleLines.getValue(kind))
            assertTrue(
                "${kind.displayName} 必须产出多个语法高亮 token，实际仅 ${tokenized.tokens.size} 个",
                tokenized.tokens.size >= 3,
            )
            val lang = FlowglassScriptLanguage.create(context, kind, sampleVariables)
            assertTrue(
                "${kind.displayName} 应返回 FlowglassScriptLanguage，实际为 ${lang::class.simpleName}",
                lang is FlowglassScriptLanguage,
            )
        }

        val lightScheme = SoraTextMateRegistry.createColorScheme(context, dark = false)
        val darkScheme = SoraTextMateRegistry.createColorScheme(context, dark = true)
        assertTrue(lightScheme is TextMateColorScheme)
        assertTrue(darkScheme is TextMateColorScheme)
    }

    @Test
    fun themeBridgeSynchronizesAllFourFlowglassPalettes() {
        val context = RuntimeEnvironment.getApplication()
        for (pair in listOf(
            LightPalette to false,
            DarkPalette to true,
            MiuixLightPalette to false,
            MiuixDarkPalette to true,
        )) {
            val palette = pair.first
            val dark = pair.second
            val scheme = SoraTextMateRegistry.createColorScheme(context, dark = dark)
            SoraThemeBridge.applyPalette(scheme, palette)
            assertEquals(palette.card.toArgb(), scheme.getColor(EditorColorScheme.WHOLE_BACKGROUND))
            assertEquals(palette.card.toArgb(), scheme.getColor(EditorColorScheme.LINE_NUMBER_BACKGROUND))
            assertEquals(palette.primary.toArgb(), scheme.getColor(EditorColorScheme.LINE_NUMBER_CURRENT))
            assertEquals(palette.primarySoft.toArgb(), scheme.getColor(EditorColorScheme.SELECTED_TEXT_BACKGROUND))
            assertEquals(palette.onSurface.toArgb(), scheme.getColor(EditorColorScheme.COMPLETION_WND_TEXT_PRIMARY))
        }
    }

    @Test
    fun customCompletionsProvideHostApisAndScopedVariables() {
        val jsApis = FlowglassScriptLanguage.computeFlowglassCompletions(
            ScriptLanguageKind.JAVASCRIPT,
            "ht",
            sampleVariables,
        )
        assertTrue(jsApis.any { it.label.startsWith("http(") })

        val jsVars = FlowglassScriptLanguage.computeFlowglassCompletions(
            ScriptLanguageKind.JAVASCRIPT,
            "{",
            sampleVariables,
        )
        assertTrue(jsVars.any { it.commitText == "{rule.城市}" })
        assertTrue(jsVars.any { it.commitText == "{global.令牌}" })

        val javaApis = FlowglassScriptLanguage.computeFlowglassCompletions(
            ScriptLanguageKind.JAVA,
            "host.get",
            sampleVariables,
        )
        assertTrue(javaApis.any { it.commitText == "host.getVariable(\"\")" })
        assertTrue(javaApis.any { it.commitText == "host.getVariable(\"rule.城市\")" })
        assertTrue(javaApis.any { it.commitText == "host.getVariable(\"global.令牌\")" })

        val shellCmds = FlowglassScriptLanguage.computeFlowglassCompletions(
            ScriptLanguageKind.SHELL,
            "pm",
            sampleVariables,
        )
        assertTrue(shellCmds.any { it.commitText == "pm list packages" })
    }

    @Test
    fun editorControllerSupportsInsertUndoRedoAndWordWrap() {
        val context = RuntimeEnvironment.getApplication()
        var latest = "echo start"
        val controller = SoraEditorController(
            initialText = latest,
            initialWordWrap = false,
            initialFontSp = SoraEditorPrefs.DEFAULT_FONT_SP,
        )
        val editor = CodeEditor(context).apply {
            isUndoEnabled = true
            isScalable = true
            setText(latest)
        }
        try {
            val lang = FlowglassScriptLanguage.create(context, ScriptLanguageKind.SHELL, sampleVariables)
            editor.setEditorLanguage(lang)
            controller.attach(editor, lang as? FlowglassScriptLanguage) { latest = it }

            assertTrue("手势缩放必须默认启用", editor.isScalable)
            editor.setSelection(0, latest.length)
            controller.insertAtCursor(" && id")
            assertEquals("echo start && id", latest)
            assertEquals("echo start && id", editor.text.toString())
            assertTrue(controller.canUndo)

            controller.undo()
            assertEquals("echo start", editor.text.toString())
            assertTrue(controller.canRedo)

            controller.redo()
            assertEquals("echo start && id", editor.text.toString())

            assertFalse(controller.wordWrap)
            controller.toggleWordWrap(context)
            assertTrue(controller.wordWrap)
            assertTrue(editor.isWordwrap)
            assertTrue(SoraEditorPrefs.readWordWrap(context))
        } finally {
            controller.detach(editor)
            editor.release()
        }
    }

    @Test
    fun fontSizePreferenceClampsWithinAllowedRange() {
        val context = RuntimeEnvironment.getApplication()
        SoraEditorPrefs.saveFontSizeSp(context, 40f)
        assertEquals(SoraEditorPrefs.MAX_FONT_SP, SoraEditorPrefs.readFontSizeSp(context), 0.01f)

        SoraEditorPrefs.saveFontSizeSp(context, 4f)
        assertEquals(SoraEditorPrefs.MIN_FONT_SP, SoraEditorPrefs.readFontSizeSp(context), 0.01f)

        SoraEditorPrefs.saveFontSizeSp(context, 18.5f)
        assertEquals(18.5f, SoraEditorPrefs.readFontSizeSp(context), 0.01f)
    }
}

package com.flowglass.demo.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.flowglass.demo.system.RootInfo
import com.flowglass.demo.system.exec.JavaCodeGate
import com.flowglass.demo.system.exec.JavaCodeTask
import com.flowglass.demo.system.exec.RootTasks
import com.flowglass.demo.system.exec.ScriptTask
import com.flowglass.demo.system.exec.StepStatus
import com.flowglass.demo.system.exec.TaskOutcome
import com.flowglass.demo.system.exec.TrialVariables
import com.flowglass.demo.ui.editor.ScriptLanguageKind
import com.flowglass.demo.ui.editor.SoraCodeEditor
import com.flowglass.demo.ui.editor.SoraEditorController
import com.flowglass.demo.ui.editor.rememberSoraEditorController
import com.flowglass.engine.ComponentMeta
import com.flowglass.engine.ParamExpansion
import com.flowglass.engine.ParamSpec
import com.flowglass.engine.ParamTemplate
import com.kyant.shapes.Capsule
import com.kyant.shapes.RoundedRectangle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible

internal val CodeActionIds = setOf("action.script", "action.root_shell", "action.java_code")

/**
 * Dedicated, full-height Sora Editor page for Shell, JavaScript, and Java code actions.
 *
 * Preserves Sora Editor's TextMate syntax highlighting, auto-completion (with Flowglass APIs and
 * scoped variables), two-finger pinch zoom, bracket matching, sticky scroll, undo/redo, find &
 * replace, word-wrap toggle, and language-tailored quick symbol bar.
 */
@Composable
internal fun ScriptActionEditorPage(
    item: CommandItem,
    meta: ComponentMeta,
    cmd: Cmd,
    root: RootInfo?,
    variables: List<VariableOption>,
    hasOutputs: Boolean,
    onParameter: (String) -> Unit,
    onDone: () -> Unit,
    onBack: () -> Unit,
    onOutputs: () -> Unit,
    onHelp: () -> Unit,
) {
    var fields by remember(item.id) { mutableStateOf(ParameterForm.fields(meta, item.parameter)) }
    var variableMenu by remember { mutableStateOf(false) }
    var timeoutOpen by remember { mutableStateOf(false) }
    var searchOpen by remember(item.id) { mutableStateOf(false) }
    var replaceOpen by remember(item.id) { mutableStateOf(false) }
    var searchQuery by remember(item.id) { mutableStateOf("") }
    var replaceQuery by remember(item.id) { mutableStateOf("") }
    var searchCaseSensitive by remember(item.id) { mutableStateOf(false) }
    var searchRegex by remember(item.id) { mutableStateOf(false) }
    val timeoutSpec: ParamSpec? = meta.params.firstOrNull { it.key == "timeout" }

    fun update(key: String, value: String) {
        val next = fields + (key to value)
        fields = next
        ParameterForm.compose(meta, next).onSuccess(onParameter)
    }

    val languageKind = ScriptLanguageKind.fromTypeId(meta.typeId)
    val codeKey = languageKind.parameterKey
    val script = fields[codeKey].orEmpty()
    val hint = meta.params.firstOrNull { it.key == codeKey }?.hint.orEmpty()
    val timeout = fields["timeout"].orEmpty()
    val controller = rememberSoraEditorController(item.id, script)

    LaunchedEffect(script) {
        controller.syncExternalText(script)
    }
    LaunchedEffect(searchOpen, searchQuery, searchCaseSensitive, searchRegex) {
        if (searchOpen && searchQuery.isNotEmpty()) {
            controller.search(searchQuery, searchCaseSensitive, searchRegex)
        } else {
            controller.stopSearch()
        }
    }

    // A trial run uses the text on screen, not the last saved parameter, so typing is never lost.
    val appContext = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var running by remember { mutableStateOf(false) }
    var confirmed by remember(item.id) { mutableStateOf(false) }
    val needsConfirm = meta.typeId == "action.java_code" &&
        !confirmed && JavaCodeGate.isPending(appContext, controller.currentText.trim())
    var runResult by remember(item.id) { mutableStateOf<RunInfo?>(null) }
    var copied by remember(item.id) { mutableStateOf(false) }
    // Saved locals/globals are visible read-only-ish; writes stay in this map and are dropped.
    val trial = remember(item.id, variables) { TrialVariables.from(variables) }

    fun runNow() {
        if (running) return
        val parameter = ParameterForm.compose(meta, fields + (codeKey to controller.currentText)).getOrElse { error ->
            runResult = RunInfo(false, "参数无效：${error.message?.take(200)}", 0)
            return
        }
        val probe = item.copy(parameter = parameter)
        running = true
        runResult = null
        copied = false
        scope.launch {
            val started = System.nanoTime()
            val outcome = runCatching {
                when (meta.typeId) {
                    "action.root_shell" -> {
                        val authorized = root ?: error("需要 Root 授权，请先在设置里授权 Root")
                        val expanded = probe.copy(
                            parameter = ParamTemplate.expand(
                                probe.parameter,
                                trial.forTemplate(),
                                ParamExpansion.SHELL_QUOTED,
                            ),
                        )
                        RootTasks.run(appContext, cmd, expanded, authorized)
                    }
                    "action.java_code" ->
                        runInterruptible(Dispatchers.Default) { JavaCodeTask.run(appContext, cmd, probe, trial) }
                    else ->
                        runInterruptible(Dispatchers.Default) { ScriptTask.run(appContext, cmd, probe, trial) }
                }
            }.getOrElse { error ->
                TaskOutcome(StepStatus.FAILURE, error.message?.take(400) ?: "执行失败")
            }
            runResult = RunInfo(
                ok = outcome.status == StepStatus.SUCCESS,
                detail = outcome.detail,
                millis = (System.nanoTime() - started) / 1_000_000,
            )
            running = false
        }
    }

    val headerSubtitle = if (hint.isNotBlank()) {
        "${languageKind.displayName} · $hint"
    } else {
        languageKind.displayName
    }

    Column(
        Modifier.fillMaxSize().background(C.Bg).statusBarsPadding().navigationBarsPadding().imePadding(),
    ) {
        DetailTopBar(
            onBack = onBack,
            modifier = Modifier.padding(
                start = TopBarPageInset, end = TopBarPageInset, top = TopBarPageInset,
            ),
            title = { T(item.name, Type.Title, FontWeight.Bold, maxLines = 1) },
            subtitle = headerSubtitle,
            trailing = {
                TopBarIconButton(Ic.Info, "代码帮助", onClick = onHelp)
                TopBarIconButton(
                    ic = if (running) Ic.Refresh else Ic.Play,
                    label = if (running) "运行中…" else "运行",
                    onClick = { if (!running && !needsConfirm) runNow() },
                )
                TopBarTextButton("完成", onClick = onDone)
            },
        )
        Column(
            Modifier.weight(1f).fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, top = 8.dp)
                .clip(RoundedRectangle(Corners.Md))
                .background(C.Card),
        ) {
            ScriptEditorToolbar(
                controller = controller,
                searchOpen = searchOpen,
                onToggleWordWrap = { controller.toggleWordWrap(appContext) },
                onToggleSearch = {
                    searchOpen = !searchOpen
                    if (!searchOpen) {
                        replaceOpen = false
                        controller.stopSearch()
                    }
                },
            )
            EditorSurfaceDivider()
            if (searchOpen) {
                ScriptSearchBar(
                    query = searchQuery,
                    onQueryChange = { searchQuery = it },
                    replaceText = replaceQuery,
                    onReplaceChange = { replaceQuery = it },
                    replaceOpen = replaceOpen,
                    onToggleReplace = { replaceOpen = !replaceOpen },
                    caseSensitive = searchCaseSensitive,
                    onToggleCase = { searchCaseSensitive = !searchCaseSensitive },
                    regex = searchRegex,
                    onToggleRegex = { searchRegex = !searchRegex },
                    matchCount = controller.searchMatchCount,
                    currentIndex = controller.searchCurrentIndex,
                    onPrevious = controller::gotoPreviousMatch,
                    onNext = controller::gotoNextMatch,
                    onReplaceOne = { controller.replaceCurrent(replaceQuery) },
                    onReplaceAll = { controller.replaceAll(replaceQuery) },
                    onClose = {
                        searchOpen = false
                        replaceOpen = false
                        controller.stopSearch()
                    },
                )
                EditorSurfaceDivider()
            }
            Box(Modifier.weight(1f).fillMaxWidth().padding(top = 4.dp)) {
                SoraCodeEditor(
                    text = script,
                    kind = languageKind,
                    variables = variables,
                    controller = controller,
                    onTextChange = { updated ->
                        if (updated != fields[codeKey]) update(codeKey, updated)
                    },
                    modifier = Modifier.fillMaxSize().testTag("script-editor"),
                )
            }
            EditorSurfaceDivider()
            QuickSymbolStrip(
                symbols = languageKind.quickSymbols,
                onCommit = controller::commitSymbol,
            )
        }
        runResult?.let { info ->
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(top = 8.dp)
                    .clip(RoundedRectangle(Corners.Md))
                    .background(if (info.ok) C.GoodSoft else C.BadSoft)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    T(
                        if (info.ok) "运行成功" else "运行失败", Type.Caption, FontWeight.SemiBold,
                        color = if (info.ok) C.GoodText else C.Bad,
                    )
                    T("${info.millis} ms", Type.Caption, color = C.Muted, tabular = true)
                    Spacer(Modifier.weight(1f))
                    Box(
                        Modifier.heightIn(min = 28.dp)
                            .clip(Capsule())
                            .background(C.Card.copy(alpha = 0.75f))
                            .editorAction("复制运行结果") {
                                val text = info.detail.ifBlank { "没有输出" }
                                val manager = appContext.getSystemService(android.content.Context.CLIPBOARD_SERVICE)
                                    as android.content.ClipboardManager
                                manager.setPrimaryClip(android.content.ClipData.newPlainText("脚本运行结果", text))
                                android.widget.Toast.makeText(appContext, "已复制", android.widget.Toast.LENGTH_SHORT).show()
                                copied = true
                            }
                            .padding(horizontal = 12.dp, vertical = 4.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        T(if (copied) "已复制" else "复制", Type.Caption, FontWeight.SemiBold, C.Primary)
                    }
                    Box(
                        Modifier.heightIn(min = 28.dp)
                            .clip(Capsule())
                            .background(C.Card.copy(alpha = 0.75f))
                            .editorAction("关闭运行结果") { runResult = null }
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        LineIcon(Ic.Close, C.OnSurfaceVar, 16.dp)
                    }
                }
                T(
                    info.detail.ifBlank { "没有输出" }, Type.Caption, color = C.OnSurfaceVar,
                    modifier = Modifier.heightIn(max = 112.dp).verticalScroll(rememberScrollState()),
                )
            }
        }
        if (needsConfirm) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(top = 8.dp)
                    .clip(RoundedRectangle(Corners.Md)).background(C.BadSoft)
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                T("该步骤来自导入，尚未在本机启用。", Type.Caption, color = C.Bad, modifier = Modifier.weight(1f))
                Box(
                    Modifier.heightIn(min = 32.dp)
                        .clip(Capsule())
                        .background(C.Card)
                        .editorAction("启用该 Java 代码步骤") {
                            JavaCodeGate.confirm(appContext, controller.currentText.trim())
                            confirmed = true
                        }
                        .padding(horizontal = 12.dp, vertical = 4.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    T("了解风险并启用", Type.Caption, FontWeight.SemiBold, C.Bad, maxLines = 1)
                }
            }
        }
        if (variables.isNotEmpty() || hasOutputs || timeoutSpec != null) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (variables.isNotEmpty()) {
                    CompactDockChip(
                        ic = Ic.Variable,
                        text = "插入变量",
                        label = "插入变量",
                        onClick = { variableMenu = true },
                    )
                }
                if (hasOutputs) {
                    CompactDockChip(
                        ic = Ic.Output,
                        text = "输出",
                        label = "配置输出变量",
                        onClick = onOutputs,
                    )
                }
                Spacer(Modifier.weight(1f))
                if (timeoutSpec != null) {
                    CompactDockChip(
                        ic = Ic.Timer,
                        text = if (timeout.isBlank()) "超时" else "超时 ${timeout}s",
                        label = "设置超时",
                        onClick = { timeoutOpen = true },
                    )
                }
            }
        } else {
            Spacer(Modifier.height(8.dp))
        }
    }

    LaunchedEffect(copied) {
        if (copied) {
            delay(1500)
            copied = false
        }
    }

    if (variableMenu) {
        VariableListDialog(variables, onDismiss = { variableMenu = false }) { option ->
            val snippet = if (meta.typeId == "action.java_code") {
                "host.getVariable(\"${option.referenceName}\")"
            } else {
                option.templateReference()
            }
            controller.insertAtCursor(snippet)
            variableMenu = false
        }
    }

    if (timeoutOpen && timeoutSpec != null) {
        Dialog(
            onDismissRequest = { timeoutOpen = false },
            properties = DialogProperties(usePlatformDefaultWidth = false),
        ) {
            Column(
                Modifier.fillMaxWidth().padding(24.dp).clip(RoundedRectangle(Corners.Md))
                    .background(C.Card).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                T("超时", Type.CardTitle, FontWeight.SemiBold)
                T(
                    if (meta.typeId == "action.java_code") {
                        "代码超过这个时间会被判失败；死循环无法强制终止，必要时请结束应用。"
                    } else {
                        "脚本超过这个时间会被中断，并把这个动作标记为失败。"
                    },
                    Type.Caption,
                    color = C.OnSurfaceVar,
                )
                ParamField(
                    spec = timeoutSpec,
                    current = fields["timeout"].orEmpty(),
                    tag = "script-timeout",
                    onValue = { value -> update("timeout", value) },
                )
                EditorPill("完成", "关闭超时设置") { timeoutOpen = false }
            }
        }
    }
}

@Composable
private fun EditorSurfaceDivider() {
    Box(Modifier.fillMaxWidth().height(1.dp).background(C.Divider))
}

@Composable
private fun ScriptEditorToolbar(
    controller: SoraEditorController,
    searchOpen: Boolean,
    onToggleWordWrap: () -> Unit,
    onToggleSearch: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        T(
            "${controller.cursorLine}:${controller.cursorColumn} · ${controller.lineCount} 行",
            Type.Caption,
            color = C.Muted,
            tabular = true,
            maxLines = 1,
            modifier = Modifier.weight(1f),
        )
        ToolbarChip(
            text = "撤销",
            label = "撤销编辑",
            enabled = controller.canUndo,
            onClick = controller::undo,
        )
        ToolbarChip(
            text = "重做",
            label = "重做编辑",
            enabled = controller.canRedo,
            onClick = controller::redo,
        )
        ToolbarChip(
            text = "换行",
            label = "切换自动换行",
            selected = controller.wordWrap,
            onClick = onToggleWordWrap,
        )
        ToolbarIconChip(
            ic = Ic.Search,
            label = "查找与替换",
            selected = searchOpen,
            onClick = onToggleSearch,
        )
    }
}

@Composable
private fun ToolbarChip(
    text: String,
    label: String,
    enabled: Boolean = true,
    selected: Boolean = false,
    onClick: () -> Unit,
) {
    val bg = if (selected) C.PrimarySoft else Color.Transparent
    val fg = when {
        !enabled -> C.Muted
        selected -> C.Primary
        else -> C.OnSurface
    }
    Box(
        Modifier.heightIn(min = 32.dp)
            .clip(Capsule())
            .background(bg)
            .then(if (enabled) Modifier.editorAction(label, onClick) else Modifier)
            .padding(horizontal = 8.dp, vertical = 4.dp),
        contentAlignment = Alignment.Center,
    ) {
        T(text, Type.Caption, FontWeight.SemiBold, fg, maxLines = 1)
    }
}

@Composable
private fun ToolbarIconChip(
    ic: Ic,
    label: String,
    selected: Boolean = false,
    onClick: () -> Unit,
) {
    Box(
        Modifier.heightIn(min = 32.dp)
            .clip(Capsule())
            .background(if (selected) C.PrimarySoft else Color.Transparent)
            .editorAction(label, onClick)
            .padding(horizontal = 8.dp, vertical = 4.dp),
        contentAlignment = Alignment.Center,
    ) {
        LineIcon(ic, if (selected) C.OnSurface else C.OnSurfaceVar, 16.dp)
    }
}

@Composable
private fun CompactDockChip(
    ic: Ic,
    text: String,
    label: String,
    onClick: () -> Unit,
) {
    Row(
        Modifier.heightIn(min = 36.dp)
            .clip(Capsule())
            .background(C.Card)
            .editorAction(label, onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        LineIcon(ic, C.OnSurfaceVar, 16.dp)
        T(text, Type.Caption, FontWeight.SemiBold, C.OnSurface, maxLines = 1)
    }
}

@Composable
private fun ScriptSearchBar(
    query: String,
    onQueryChange: (String) -> Unit,
    replaceText: String,
    onReplaceChange: (String) -> Unit,
    replaceOpen: Boolean,
    onToggleReplace: () -> Unit,
    caseSensitive: Boolean,
    onToggleCase: () -> Unit,
    regex: Boolean,
    onToggleRegex: () -> Unit,
    matchCount: Int,
    currentIndex: Int,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onReplaceOne: () -> Unit,
    onReplaceAll: () -> Unit,
    onClose: () -> Unit,
) {
    Column(
        Modifier.fillMaxWidth()
            .background(C.Tonal)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SearchFieldBox(
                value = query,
                placeholder = "查找内容",
                onValueChange = onQueryChange,
                modifier = Modifier.weight(1f).testTag("script-search-input"),
            )
            if (query.isNotEmpty()) {
                val badge = if (matchCount > 0) "${(currentIndex + 1).coerceAtLeast(1)}/$matchCount" else "0"
                T(badge, Type.Caption, color = C.Muted, tabular = true, maxLines = 1)
            }
            ToolbarIconChip(Ic.ArrowUp, "上一个匹配", onClick = onPrevious)
            ToolbarIconChip(Ic.ArrowDown, "下一个匹配", onClick = onNext)
            ToolbarChip("替换", "展开替换", selected = replaceOpen, onClick = onToggleReplace)
            ToolbarIconChip(Ic.Close, "关闭查找", onClick = onClose)
        }
        if (replaceOpen) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SearchFieldBox(
                    value = replaceText,
                    placeholder = "替换为",
                    onValueChange = onReplaceChange,
                    modifier = Modifier.weight(1f).testTag("script-replace-input"),
                )
                ToolbarChip("Aa", "区分大小写", selected = caseSensitive, onClick = onToggleCase)
                ToolbarChip(".*", "正则表达式", selected = regex, onClick = onToggleRegex)
                ToolbarChip("替换", "替换当前", enabled = matchCount > 0, onClick = onReplaceOne)
                ToolbarChip("全部", "全部替换", enabled = matchCount > 0, onClick = onReplaceAll)
            }
        }
    }
}

@Composable
private fun SearchFieldBox(
    value: String,
    placeholder: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val state = rememberTextFieldState(value)
    LaunchedEffect(value) {
        if (state.text.toString() != value) state.setTextAndPlaceCursorAtEnd(value)
    }
    LaunchedEffect(state) {
        snapshotFlow { state.text.toString() }.collect { current ->
            if (current != value) onValueChange(current)
        }
    }
    Box(
        modifier
            .heightIn(min = 32.dp)
            .clip(RoundedRectangle(Corners.Md))
            .background(C.Field)
            .padding(horizontal = 12.dp, vertical = 4.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        if (state.text.isEmpty()) {
            T(placeholder, Type.Caption, color = C.Muted, maxLines = 1)
        }
        BasicTextField(
            state = state,
            lineLimits = TextFieldLineLimits.SingleLine,
            textStyle = TextStyle(
                color = C.OnSurface,
                fontSize = Type.Caption,
                fontFamily = AppFont,
            ),
            cursorBrush = SolidColor(C.Primary),
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun QuickSymbolStrip(
    symbols: List<com.flowglass.demo.ui.editor.QuickSymbol>,
    onCommit: (String) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 8.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        for (symbol in symbols) {
            Box(
                Modifier.heightIn(min = 28.dp)
                    .widthIn(min = 32.dp)
                    .clip(Capsule())
                    .background(C.Tonal)
                    .editorAction("输入符号 ${symbol.label}") { onCommit(symbol.commitText) }
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                contentAlignment = Alignment.Center,
            ) {
                BasicText(
                    text = symbol.label,
                    style = TextStyle(
                        color = C.OnSurface,
                        fontSize = Type.Caption,
                        fontWeight = FontWeight.SemiBold,
                        fontFamily = FontFamily.Monospace,
                    ),
                    maxLines = 1,
                )
            }
        }
    }
}

private data class RunInfo(val ok: Boolean, val detail: String, val millis: Long)

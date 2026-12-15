package com.flowglass.demo.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.flowglass.demo.xposed.ModernModuleStatus
import com.flowglass.demo.xposed.ModuleStatus
import com.flowglass.demo.xposed.method.MethodHookStatusRegistry
import com.flowglass.engine.BuiltInComponents
import com.flowglass.engine.methodhook.AppMethodCall
import com.flowglass.engine.methodhook.MethodHookStatus
import io.github.libxposed.service.XposedService
import kotlinx.coroutines.launch
import com.kyant.shapes.RoundedRectangle

/**
 * One parameter page for triggers, conditions and actions. It edits [AppState.componentDraft]
 * only; [AppState.saveComponentDraft] is the single place that mutates the command.
 */
@Composable
internal fun ComponentEditorHost(
    state: AppState,
    onAuthorization: (Int) -> Unit = {},
) {
    val draft = state.componentDraft
    val rawParameters = state.componentRawParameters
    val legacyCmd = state.actionEditingCmd
    val legacyItem = state.actionEditing
    LaunchedEffect(draft, legacyCmd, legacyItem) {
        // Navigation snapshots only store ids. Rebuild the draft after process restore so an
        // already-open action page does not turn into a blank screen.
        if (draft == null && legacyCmd != null && legacyItem != null) {
            val item = state.itemById(legacyCmd, legacyItem)
            if (item != null) state.openComponentEditor(legacyCmd, CommandSection.ACTIONS, item)
        }
    }
    // A plain full-screen slot instead of AnimatedVisibility: the animated container measured
    // its content with unbounded height, so the page background stopped short of the navigation
    // bar and the editor underneath showed through.
    if (draft != null && rawParameters != null) {
        Box(Modifier.fillMaxSize().background(C.Bg)) {
            key(rawParameters) {
                ComponentEditorPage(state, draft, rawParameters, onAuthorization)
            }
        }
    }
}

/** Compatibility entry point used by existing hosts and tests. */
@Composable
internal fun ActionEditorHost(state: AppState) = ComponentEditorHost(state)

@Composable
private fun ComponentEditorPage(
    state: AppState,
    draft: ComponentDraft,
    rawParameters: MultiParameterDraft,
    onAuthorization: (Int) -> Unit,
) {
    val cmd = state.find(draft.cmdId) ?: return
    val item = draft.item
    var discardOpen by remember { mutableStateOf(false) }
    var moveOpen by remember(item.id) { mutableStateOf(false) }
    var helpOpen by remember(item.id) { mutableStateOf(false) }
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(helpOpen) {
        if (helpOpen) {
            focusManager.clearFocus(force = true)
            keyboard?.hide()
        }
    }
    val meta = item.typeId?.let { BuiltInComponents.registry().find(it) }
    val hasOutputs = meta != null && meta.kind != com.flowglass.engine.ComponentKind.CONDITION &&
        com.flowglass.engine.OutputCatalog.allOutputs(meta).isNotEmpty()
    var outputPage by rememberSaveable(item.id) { mutableStateOf(false) }

    var parameterInvalid by remember(draft.item.id) { mutableStateOf(false) }

    fun save() {
        if (parameterInvalid || state.componentRawParameters !== rawParameters) return
        if (state.saveComponentDraft()) discardOpen = false
    }

    fun requestClose() {
        if (draft.dirty || (rawParameters.fields != null && rawParameters.error != null)) {
            discardOpen = true
        } else state.cancelComponentDraft()
    }

    BackHandler(enabled = true) {
        when {
            helpOpen -> helpOpen = false
            moveOpen -> moveOpen = false
            outputPage -> outputPage = false
            else -> requestClose()
        }
    }

    if (helpOpen) {
        CodeHelpPage(typeId = item.typeId.orEmpty(), onBack = { helpOpen = false })
        return
    }

    if (moveOpen) {
        Column(
            Modifier.fillMaxSize().background(C.Bg).testTag("action-editor-move")
                .statusBarsPadding().navigationBarsPadding()
                .verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            DetailTopBar(
                onBack = { moveOpen = false },
                title = { T("移动到…", Type.Title, FontWeight.Bold, maxLines = 1) },
                subtitle = "选择动作要放入的位置",
            )
            MoveToPanel(state, cmd, item.id) { moveOpen = false }
        }
        return
    }

    if (outputPage && hasOutputs) {
        ComponentOutputPage(
            item = item,
            section = draft.section,
            cmdTitle = cmd.title,
            onBack = { outputPage = false },
            onSave = { outputs ->
                state.updateComponentOutputs(outputs)
                outputPage = false
            },
            onConfigureExtractions = { outputPage = false },
            validateName = { name ->
                VariableCatalog.validateName(
                    state, name, draft.cmdId, com.flowglass.engine.VariableScope.OUTPUT,
                    ignoreOwner = draft.cmdId,
                    ignoreItem = item.id,
                )
            },
        )
        return
    }

    if (item.typeId == com.flowglass.engine.FloatingToolCodec.SHOW_TYPE_ID && meta != null) {
        FloatingToolEditorPage(
            item = item,
            meta = meta,
            cmd = cmd,
            targets = (state.autoCmds + state.oneTaps).map { it.title },
            variables = parameterVariables(state, cmd, draft),
            hasOutputs = hasOutputs,
            onAuthorization = onAuthorization,
            onItemChange = { updated -> state.updateComponentDraft(updated) },
            onDone = ::save,
            onBack = ::requestClose,
            onOutputs = { outputPage = true },
        )
        if (discardOpen) {
            DiscardDraftDialog(
                title = if (draft.isNew) "放弃添加？" else "放弃修改？",
                message = if (draft.isNew) "还没有保存，返回后不会添加该组件。" else "返回后本次修改不会保留。",
                onKeep = { discardOpen = false },
                onDiscard = {
                    discardOpen = false
                    state.cancelComponentDraft()
                },
            )
        }
        return
    }

    if (item.typeId in CodeActionIds && meta != null) {
        ScriptActionEditorPage(
            item = item,
            meta = meta,
            cmd = cmd,
            root = state.root,
            variables = parameterVariables(state, cmd, draft),
            hasOutputs = hasOutputs,
            onParameter = { value -> state.updateComponentDraft(item.copy(parameter = value)) },
            onDone = ::save,
            onBack = ::requestClose,
            onOutputs = { outputPage = true },
            onHelp = { helpOpen = true },
        )
        if (discardOpen) {
            DiscardDraftDialog(
                title = if (draft.isNew) "放弃添加？" else "放弃修改？",
                message = if (draft.isNew) "还没有保存，返回后不会添加该组件。" else "返回后本次修改不会保留。",
                onKeep = { discardOpen = false },
                onDiscard = {
                    discardOpen = false
                    state.cancelComponentDraft()
                },
            )
        }
        return
    }

    Column(
        Modifier.fillMaxSize().background(C.Bg).testTag("action-editor")
            .statusBarsPadding().navigationBarsPadding().imePadding()
            .verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        DetailTopBar(
            onBack = { requestClose() },
            title = { T(item.name, Type.Title, FontWeight.Bold, maxLines = 1) },
            subtitle = "${parameterSectionLabel(draft.section)}参数 · ${cmd.title}",
            trailing = {
                TopBarTextButton("完成", onClick = ::save)
            },
        )
        ActionParameterEditor(
            section = draft.section,
            item = item,
            onParameter = { value -> state.updateComponentDraft(item.copy(parameter = value)) },
            onDone = ::save,
            commandTitle = cmd.title,
            onAuthorization = onAuthorization,
            targets = (state.autoCmds + state.oneTaps).map { it.title },
            variables = parameterVariables(state, cmd, draft),
            showDone = false,
            canConfigureOutputs = hasOutputs,
            onConfigureOutputs = { outputPage = true },
            onValidity = { parameterInvalid = it },
            multiParameterDraft = rawParameters,
        )
        if (draft.section == CommandSection.CONDITIONS) {
            ConditionOptionsCard(
                enabled = item.enabled,
                invert = item.invert,
                onEnabled = { checked -> state.updateComponentDraft(item.copy(enabled = checked)) },
                onInvert = { checked -> state.updateComponentDraft(item.copy(invert = checked)) },
            )
        }
        if (draft.section == CommandSection.ACTIONS) {
            ActionOptionsCard(
                enabled = item.enabled,
                onError = item.onError,
                isBlock = meta?.block != null,
                onEnabled = { checked -> state.updateComponentDraft(item.copy(enabled = checked)) },
                onErrorChanged = { policy -> state.updateComponentDraft(item.copy(onError = policy)) },
            )
        }
        if (draft.section == CommandSection.ACTIONS && !draft.isNew && draft.customCommit == null) {
            EditorPill("移动到…", "移动到其他位置") { moveOpen = true }
        }
        if (item.typeId == AppMethodCall.TYPE_ID) AppMethodCallStatus(cmd, item)
    }

    if (discardOpen) {
        DiscardDraftDialog(
            title = if (draft.isNew) "放弃添加？" else "放弃修改？",
            message = if (draft.isNew) "还没有保存，返回后不会添加该组件。" else "返回后本次修改不会保留。",
            onKeep = { discardOpen = false },
            onDiscard = {
                discardOpen = false
                state.cancelComponentDraft()
            },
        )
    }
}

@Composable
private fun AppMethodCallStatus(cmd: Cmd, item: CommandItem) {
    val meta = BuiltInComponents.registry().find(AppMethodCall.TYPE_ID) ?: return
    val fields = remember(item.parameter) { ParameterForm.fields(meta, item.parameter) }
    val rawTarget = fields[AppMethodCall.KEY_PACKAGE].orEmpty().trim()
    val target = AppMethodCall.targetKey(rawTarget)
    val hookId = AppMethodCall.hookId(cmd.id, item.id)
    val composeScope = rememberCoroutineScope()
    var scopeApproved by remember(rawTarget) { mutableStateOf(false) }
    var message by remember(rawTarget) { mutableStateOf<String?>(null) }
    LaunchedEffect(rawTarget) {
        scopeApproved = target != null && ModuleStatus.scope().contains(target.first)
    }
    val active = ModuleStatus.isActive()
    val modern = ModuleStatus.isModern()
    val inScope = when {
        target == null -> false
        scopeApproved || ModuleStatus.scope().contains(target.first) -> true
        else -> false
    }
    val installed = MethodHookStatusRegistry.snapshot()
        .filter { it.hookId == hookId && target?.first == it.packageName }
        .maxByOrNull { it.updatedAt }
    Column(
        Modifier.fillMaxWidth().clip(RoundedRectangle(Corners.Md)).background(C.Tonal).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        T("状态", Type.BodySm, FontWeight.SemiBold)
        T("LSPosed：${if (active) "已激活" else "未激活"}", Type.Label,
            color = if (active) C.GoodText else C.Bad)
        T(
            "目标作用域：" + when {
                target == null -> "先选择目标应用"
                inScope -> "已包含"
                modern -> "未包含"
                else -> "旧版接口无法读取，请手动确认"
            },
            Type.Label, color = if (inScope) C.GoodText else C.OnSurfaceVar,
        )
        T(
            "方法：" + when {
                installed == null -> "等待目标应用启动后回报"
                installed.status == MethodHookStatus.INSTALLED ->
                    "已挂上${installed.detail?.takeIf { it.isNotBlank() }?.let { "（$it）" } ?: ""}"
                installed.status == MethodHookStatus.NOT_FOUND -> "未找到方法"
                installed.status == MethodHookStatus.AMBIGUOUS -> "有多个重载，请补充参数类型"
                else -> "挂载失败${installed.detail?.takeIf { it.isNotBlank() }?.let { "：$it" } ?: ""}"
            },
            Type.Label, color = if (installed?.status == MethodHookStatus.INSTALLED) C.GoodText else C.OnSurfaceVar,
        )
        message?.let { T(it, Type.Caption, color = C.OnSurfaceVar, lineHeight = LineHeight.Label) }
        if (target != null && !inScope) {
            val pkg = target.first
            if (modern) {
                EditorPill("请求加入作用域", "请求加入作用域") {
                    val service = ModernModuleStatus.service()
                    if (service == null) {
                        message = "请在 LSPosed 里为本模块勾选『$pkg』，然后重启该应用"
                    } else {
                        runCatching {
                            service.requestScope(listOf(pkg), object : XposedService.OnScopeEventListener {
                                override fun onScopeRequestApproved(scope: List<String>) {
                                    composeScope.launch {
                                        scopeApproved = true
                                        message = "已加入作用域：$pkg"
                                    }
                                }

                                override fun onScopeRequestFailed(reason: String) {
                                    composeScope.launch {
                                        message = "加入作用域失败：$reason；请在 LSPosed 里手动勾选『$pkg』后重启该应用"
                                    }
                                }
                            })
                        }.onFailure {
                            message = "请在 LSPosed 里为本模块勾选『$pkg』，然后重启该应用"
                        }
                    }
                }
            } else {
                T("请在 LSPosed 里为本模块勾选『$pkg』，然后重启该应用", Type.Caption,
                    color = C.OnSurfaceVar, lineHeight = LineHeight.Label)
            }
        }
    }
}

@Composable
private fun ConditionOptionsCard(
    enabled: Boolean,
    invert: Boolean,
    onEnabled: (Boolean) -> Unit,
    onInvert: (Boolean) -> Unit,
) {
    Column(
        Modifier.fillMaxWidth().testTag("condition-options-card"),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        T("条件选项", Type.Caption, FontWeight.SemiBold, C.Muted)
        if (AppStyle.current == UiStyle.MIUIX) {
            top.yukonga.miuix.kmp.basic.Card(
                modifier = Modifier.fillMaxWidth(),
            ) {
                top.yukonga.miuix.kmp.preference.SwitchPreference(
                    title = "启用此条件",
                    summary = "关闭后将临时跳过该条件，不参与判断",
                    checked = enabled,
                    onCheckedChange = onEnabled,
                )
                top.yukonga.miuix.kmp.preference.SwitchPreference(
                    title = "结果取反",
                    summary = "条件不满足时视为通过，满足时视为不通过",
                    checked = invert,
                    onCheckedChange = onInvert,
                )
            }
            return
        }
        val backdrop = com.kyant.backdrop.backdrops.rememberLayerBackdrop()
        Column(
            Modifier.fillMaxWidth().clip(RoundedRectangle(Corners.Card)).background(C.Card)
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    T("启用此条件", Type.Body, FontWeight.Medium)
                    T("关闭后将临时跳过该条件，不参与判断", Type.Caption, color = C.Muted)
                }
                com.flowglass.demo.liquid.LiquidToggle(
                    selected = { enabled },
                    onSelect = onEnabled,
                    backdrop = backdrop,
                    label = "启用此条件",
                )
            }
            Box(Modifier.fillMaxWidth().height(1.dp).background(C.Divider))
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    T("结果取反", Type.Body, FontWeight.Medium)
                    T("条件不满足时视为通过，满足时视为不通过", Type.Caption, color = C.Muted)
                }
                com.flowglass.demo.liquid.LiquidToggle(
                    selected = { invert },
                    onSelect = onInvert,
                    backdrop = backdrop,
                    label = "结果取反",
                )
            }
        }
    }
}

@Composable
internal fun ActionOptionsCard(
    enabled: Boolean,
    onError: com.flowglass.engine.OnError,
    isBlock: Boolean,
    onEnabled: (Boolean) -> Unit,
    onErrorChanged: (com.flowglass.engine.OnError) -> Unit,
) {
    val policies = if (isBlock) {
        listOf(
            com.flowglass.engine.OnError.STOP to "失败即停",
            com.flowglass.engine.OnError.CONTINUE to "忽略继续",
        )
    } else {
        listOf(
            com.flowglass.engine.OnError.STOP to "失败即停",
            com.flowglass.engine.OnError.CONTINUE to "忽略继续",
            com.flowglass.engine.OnError.RETRY to "重试一次",
        )
    }
    val selectedIndex = policies.indexOfFirst { it.first == onError }.coerceAtLeast(0)

    Column(
        Modifier.fillMaxWidth().testTag("action-options-card"),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        T("动作选项", Type.Caption, FontWeight.SemiBold, C.Muted)
        if (AppStyle.current == UiStyle.MIUIX) {
            top.yukonga.miuix.kmp.basic.Card(
                modifier = Modifier.fillMaxWidth(),
            ) {
                top.yukonga.miuix.kmp.preference.SwitchPreference(
                    title = "启用此动作",
                    summary = "关闭后执行流程将临时跳过此动作",
                    checked = enabled,
                    onCheckedChange = onEnabled,
                )
                top.yukonga.miuix.kmp.preference.WindowDropdownPreference(
                    title = "失败策略",
                    summary = if (isBlock) "控制块失败后的后续行为" else "本动作执行失败时的处理方式",
                    items = policies.map { it.second },
                    selectedIndex = selectedIndex,
                    onSelectedIndexChange = { idx ->
                        policies.getOrNull(idx)?.first?.let(onErrorChanged)
                    },
                )
            }
            return
        }
        val backdrop = com.kyant.backdrop.backdrops.rememberLayerBackdrop()
        Column(
            Modifier.fillMaxWidth().clip(RoundedRectangle(Corners.Card)).background(C.Card)
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    T("启用此动作", Type.Body, FontWeight.Medium)
                    T("关闭后执行流程将临时跳过此动作", Type.Caption, color = C.Muted)
                }
                com.flowglass.demo.liquid.LiquidToggle(
                    selected = { enabled },
                    onSelect = onEnabled,
                    backdrop = backdrop,
                    label = "启用此动作",
                )
            }
            Box(Modifier.fillMaxWidth().height(1.dp).background(C.Divider))
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                T("失败策略", Type.Body, FontWeight.Medium)
                T(
                    if (isBlock) "控制块失败后的后续行为" else "本动作执行失败时的处理方式",
                    Type.Caption,
                    color = C.Muted,
                )
                GlassSegmented(
                    options = policies.map { it.second },
                    selected = selectedIndex,
                    onSelect = { idx -> policies.getOrNull(idx)?.first?.let(onErrorChanged) },
                    backdrop = backdrop,
                    modifier = Modifier.fillMaxWidth().testTag("action-onerror-picker"),
                )
            }
        }
    }
}

@Composable
private fun DiscardDraftDialog(
    title: String,
    message: String,
    onKeep: () -> Unit,
    onDiscard: () -> Unit,
) {
    Dialog(onDismissRequest = onKeep, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.fillMaxSize().background(C.ScrimSubtle).padding(24.dp), contentAlignment = Alignment.Center) {
            Column(
                Modifier.fillMaxWidth().clip(RoundedRectangle(Corners.Card)).background(C.Card).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                T(title, Type.Section, FontWeight.Bold)
                T(message, Type.Label, color = C.OnSurfaceVar, lineHeight = LineHeight.BodySm)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    EditorPill("继续编辑", "继续编辑", action = onKeep, modifier = Modifier.weight(1f))
                    EditorPill("放弃", "放弃修改", action = onDiscard, modifier = Modifier.weight(1f))
                }
            }
        }
    }
}

private fun parameterSectionLabel(section: CommandSection): String = when (section) {
    CommandSection.TRIGGERS -> "触发器"
    CommandSection.CONDITIONS -> "条件"
    CommandSection.ACTIONS -> "动作"
}

/**
 * `eval {x}` or `sh -c {x}` deliberately executes the value a second time. That is the
 * user's explicit intent, not an escaping bug, so the editor only warns. The check is
 * intentionally textual: it is a hint, not a security boundary.
 */
internal fun shellReexecutionWarning(command: String): String? {
    if (com.flowglass.engine.ParamTemplate.references(command).isEmpty()) return null
    val reexecution = Regex("""(?i)\b(?:eval|(?:sh|bash)\s+-c)\b""")
    if (!reexecution.containsMatchIn(command)) return null
    return "提示：命令包含 eval 或 sh -c，并且引用了 {变量}。变量值会被当作命令再次执行，请确认这是你的意图。"
}

/** Names offered by the parameter-field variable inserter; new UI only inserts `{名字}`. */
private fun parameterVariables(state: AppState, cmd: Cmd, draft: ComponentDraft): List<VariableOption> =
    VariableCatalog.forEditor(
        state, cmd.id,
        VariablePickerContext(
            section = draft.section,
            itemId = draft.item.id,
            parentId = draft.parentId,
            branch = draft.branch,
        ),
    )

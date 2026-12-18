package com.flowglass.demo.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.flowglass.demo.liquid.LiquidToggle
import com.flowglass.engine.BlockKind
import com.flowglass.engine.BuiltInComponents
import com.flowglass.engine.ParameterCodec
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.kyant.shapes.Capsule
import com.kyant.shapes.RoundedRectangle
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonPrimitive
import top.yukonga.miuix.kmp.utils.overScrollVertical
import top.yukonga.miuix.kmp.utils.scrollEndHaptic

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun BlockPage(
    state: AppState,
    cmd: Cmd,
    block: CommandItem,
    onPanel: (EditorPanel) -> Unit,
) {
    val meta = block.typeId?.let { BuiltInComponents.registry().find(it) }
    val kind = meta?.block
    var outputPage by rememberSaveable(block.id) { mutableStateOf(false) }
    if (outputPage && meta != null) {
        val closeOutputs: () -> Unit = { outputPage = false }
        BackHandler(enabled = state.editing == cmd.id, onBack = closeOutputs)
        ComponentOutputPage(
            item = block,
            section = CommandSection.ACTIONS,
            cmdTitle = cmd.title,
            onBack = closeOutputs,
            onSave = { outputs ->
                state.updateBlockOutputs(cmd.id, block.id, outputs)
                closeOutputs()
            },
            validateName = { name -> state.validateOutputName(cmd.id, block.id, name) },
        )
        return
    }
    val crumbs = buildList {
        add(cmd.title)
        state.blockPath.forEach { id -> cmd.actions.findActionNode(id)?.let { add(it.name) } }
    }
    val blockScroll = rememberScrollState()
    val blockScope = rememberCoroutineScope()
    val density = LocalDensity.current
    val screenHeightPx = with(density) { rememberWindowContainerHeightDp().toPx() }
    val edgePx = with(density) { 72.dp.toPx() }
    val blockAutoScroll: (Float) -> Unit = { pointerY ->
        val delta = when {
            pointerY < edgePx -> (pointerY - edgePx) * 0.45f
            pointerY > screenHeightPx - edgePx -> (pointerY - (screenHeightPx - edgePx)) * 0.45f
            else -> 0f
        }
        if (delta != 0f) blockScope.launch { blockScroll.scrollBy(delta.coerceIn(-28f, 28f)) }
    }
    Column(
        Modifier.fillMaxSize().background(C.Bg).testTag("block-page")
            .statusBarsPadding().navigationBarsPadding().imePadding()
            .then(
                when (AppStyle.current) {
                    UiStyle.MIUIX -> Modifier.scrollEndHaptic().overScrollVertical()
                    UiStyle.COUI, UiStyle.GLASS -> Modifier
                },
            )
            .then(
                when (AppStyle.current) {
                    UiStyle.MIUIX, UiStyle.GLASS -> Modifier.verticalScroll(blockScroll)
                    UiStyle.COUI -> Modifier.verticalScroll(blockScroll, overscrollEffect = rememberCouiOverscrollEffect())
                },
            ).padding(Compact.PageInset),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        DetailTopBar(
            onBack = { state.backBlock() },
            title = { T(block.name, Type.Title, FontWeight.Bold, modifier = Modifier.fillMaxWidth(), maxLines = 1) },
            trailing = {
                TopBarIconButton(Ic.UpDown, "移动到其他位置") { onPanel(EditorPanel.Move(block.id)) }
                if (meta != null) TopBarIconButton(Ic.OutputVars, "配置输出变量") { outputPage = true }
            },
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            crumbs.forEachIndexed { index, label ->
                Box(
                    Modifier.clip(Capsule())
                        .background(if (index == crumbs.lastIndex) C.PrimarySoft else C.Card)
                        .pressable {
                            if (index == 0) state.gotoBlock(-1) else state.gotoBlock(index - 1)
                        }
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                ) {
                    T(label, Type.Caption, FontWeight.SemiBold, if (index == crumbs.lastIndex) C.Primary else C.OnSurfaceVar, maxLines = 1)
                }
                if (index < crumbs.lastIndex) LineIcon(Ic.ChevronRight, C.Muted, 16.dp)
            }
            Box(
                Modifier.testTag("editor-outline")
                    .clip(Capsule())
                    .background(C.Tonal)
                    .editorAction("查看流程大纲") { onPanel(EditorPanel.Outline) }
                    .padding(horizontal = 10.dp, vertical = 6.dp),
            ) {
                T("大纲", Type.Caption, FontWeight.SemiBold, C.OnSurfaceVar, maxLines = 1)
            }
        }
        ValidationBanner(
            state, cmd,
            state.validationItems(cmd).filter { issue ->
                issue.ownerId?.let { owner -> state.blockPathTo(owner)?.contains(block.id) == true } == true
            },
        )
        when (kind) {
            BlockKind.IF -> IfBlockSections(state, cmd, block, onPanel, blockAutoScroll)
            BlockKind.LOOP -> LoopBlockSections(state, cmd, block, onPanel, blockAutoScroll)
            BlockKind.WAIT -> WaitBlockSections(state, cmd, block, onPanel)
            BlockKind.FOREACH -> ForeachBlockSections(state, cmd, block, onPanel, blockAutoScroll)
            BlockKind.SWITCH -> SwitchBlockSections(state, cmd, block, onPanel, blockAutoScroll)
            else -> Unit
        }
        BlockEnabledSection(
            enabled = block.enabled,
            onEnabled = { checked -> state.setItemEnabled(cmd.id, block.id, checked) },
        )
        Spacer(Modifier.height(16.dp))
    }
}

@Composable
private fun PageSection(title: String, tag: String, content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxWidth().testTag(tag).background(C.Card, RoundedRectangle(Corners.Card)).padding(Compact.CardPadding),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        T(title, Type.Section, FontWeight.Bold)
        content()
    }
}

@Composable
private fun ConditionSection(
    state: AppState,
    cmd: Cmd,
    block: CommandItem,
    onPanel: (EditorPanel) -> Unit,
) {
    if (block.conditions.isEmpty()) T("还没有条件", Type.Label, color = C.Muted)
    block.conditions.forEach { condition ->
        ConditionLine(
            state = state, cmd = cmd, item = block, branch = null,
            condition = condition,
        )
    }
    EditorAddButton("添加条件", "添加条件") {
        onPanel(EditorPanel.Add(CommandSection.CONDITIONS, block.id))
    }
}

@Composable
private fun StepSection(
    state: AppState,
    cmd: Cmd,
    items: List<CommandItem>,
    parentId: Long,
    branch: Int?,
    addTag: String,
    addLabel: String,
    onPanel: (EditorPanel) -> Unit,
    onDragPointer: (Float) -> Unit = {},
) {
    if (items.isEmpty()) T("还没有步骤", Type.Label, color = C.Muted)
    ActionList(
        state = state, cmd = cmd, items = items, depth = 0,
        parentId = parentId, branch = branch, onPanel = onPanel,
        cards = true, flat = true, onOpenBlock = { state.openBlock(it) },
        onDragPointer = onDragPointer,
    )
    BlockAddButton(
        label = addLabel,
        tag = addTag,
        entries = listOf(AddMenuEntry("步骤") { onPanel(EditorPanel.Add(CommandSection.ACTIONS, parentId, branch)) }),
    )
}

@Composable
private fun IfBlockSections(
    state: AppState,
    cmd: Cmd,
    block: CommandItem,
    onPanel: (EditorPanel) -> Unit,
    onDragPointer: (Float) -> Unit = {},
) {
    PageSection("如果", "block-page-section-if") {
        ConditionSection(state, cmd, block, onPanel)
    }
    PageSection("就", "block-page-section-then") {
        StepSection(
            state = state, cmd = cmd, items = block.children, parentId = block.id, branch = null,
            addTag = "block-page-add-${block.id}",
            addLabel = "向就添加步骤", onPanel = onPanel, onDragPointer = onDragPointer,
        )
    }
    val elseIndex = block.branches.indexOfFirst { it.conditions.isEmpty() }
    PageSection("否则", "block-page-section-else") {
        if (elseIndex < 0) {
            EditorAddButton("添加否则", "添加否则", Modifier.testTag("block-page-add-else-${block.id}")) {
                state.addBranch(cmd.id, block.id, withCondition = false)
            }
        } else {
            val branch = block.branches[elseIndex]
            StepSection(
                state = state, cmd = cmd, items = branch.children,
                parentId = block.id, branch = elseIndex,
                addTag = "block-page-add-else-step-${block.id}",
                addLabel = "向否则添加步骤", onPanel = onPanel, onDragPointer = onDragPointer,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LoopBlockSections(
    state: AppState,
    cmd: Cmd,
    block: CommandItem,
    onPanel: (EditorPanel) -> Unit,
    onDragPointer: (Float) -> Unit = {},
) {
    val mode = block.parameter.substringBefore('|').trim().ifBlank { "按次数" }
    val timesLoop = mode in listOf("按次数", "times")
    var timesText by remember(block.id) { mutableStateOf(block.parameter.substringAfter('|', "3")) }
    LaunchedEffect(block.parameter) {
        val incoming = block.parameter.substringAfter('|', "3")
        if (incoming != timesText && incoming.toIntOrNull() != timesText.toIntOrNull()) timesText = incoming
    }
    fun setMode(nextMode: String) {
        val times = timesText.toIntOrNull()?.coerceIn(1, 1000) ?: 3
        state.setItemParameter(cmd.id, CommandSection.ACTIONS, block.id, "$nextMode|$times")
    }
    PageSection("方式", "block-page-section-mode") {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ModeChip("按次数", timesLoop, "循环方式：按次数") { setMode("按次数") }
            ModeChip("条件循环", !timesLoop, "循环方式：条件循环") { setMode("条件成立时一直循环") }
        }
        if (timesLoop) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                T("次数", Type.BodySm, color = C.OnSurfaceVar)
                if (AppStyle.current.usesFlatControls) {
                    ThemedTextField(
                        timesText,
                        { raw ->
                            timesText = raw.filter(Char::isDigit).take(4)
                            val times = timesText.toIntOrNull()
                            if (times != null && times in 1..1000) {
                                state.setItemParameter(cmd.id, CommandSection.ACTIONS, block.id, "按次数|$times")
                            }
                        },
                        Modifier.width(84.dp).testTag("loop-times-field").imeAutoScroll(),
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        inputTransformation = digitsOnly(4),
                    )
                } else {
                    BasicTextField(
                        timesText,
                        { raw ->
                            timesText = raw.filter(Char::isDigit).take(4)
                            val times = timesText.toIntOrNull()
                            if (times != null && times in 1..1000) {
                                state.setItemParameter(cmd.id, CommandSection.ACTIONS, block.id, "按次数|$times")
                            }
                        },
                        Modifier.width(84.dp).testTag("loop-times-field").imeAutoScroll()
                            .clip(RoundedRectangle(Corners.Md)).background(C.Tonal).padding(horizontal = 10.dp, vertical = 8.dp),
                        textStyle = TextStyle(color = C.OnSurface, fontSize = Type.Body),
                        singleLine = true,
                        cursorBrush = SolidColor(C.Primary),
                    )
                }
                T("1–1000 次", Type.Caption, color = C.Muted)
            }
        } else {
            ConditionSection(state, cmd, block, onPanel)
        }
    }
    PageSection("循环体", "block-page-section-body") {
        StepSection(
            state = state, cmd = cmd, items = block.children, parentId = block.id, branch = null,
            addTag = "block-page-add-${block.id}",
            addLabel = "向循环体添加步骤", onPanel = onPanel, onDragPointer = onDragPointer,
        )
    }
}

@Composable
private fun ModeChip(label: String, selected: Boolean, description: String, onClick: () -> Unit) {
    Box(
        Modifier.clip(Capsule()).background(if (selected) C.PrimarySoft else C.Tonal)
            .editorAction(description, onClick).padding(horizontal = 14.dp, vertical = 8.dp),
    ) { T(label, Type.Label, FontWeight.SemiBold, if (selected) C.Primary else C.OnSurfaceVar, maxLines = 1) }
}

@Composable
private fun BlockEnabledSection(
    enabled: Boolean,
    onEnabled: (Boolean) -> Unit,
) {
    if (AppStyle.current.usesMiuixControls) {
        top.yukonga.miuix.kmp.basic.Card(
            modifier = Modifier.fillMaxWidth().testTag("block-enabled-card"),
        ) {
            top.yukonga.miuix.kmp.preference.SwitchPreference(
                title = "启用此流程块",
                summary = "关闭后执行流程将临时跳过该块及其内部步骤",
                checked = enabled,
                onCheckedChange = onEnabled,
            )
        }
        return
    }
    val backdrop = LocalGlassBackdrop.current ?: rememberLayerBackdrop()
    Row(
        Modifier.fillMaxWidth().testTag("block-enabled-card")
            .clip(RoundedRectangle(Corners.Card)).background(C.Card)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            T("启用此流程块", Type.Body, FontWeight.Medium)
            T("关闭后执行流程将临时跳过该块及其内部步骤", Type.Caption, color = C.Muted)
        }
        LiquidToggle(
            selected = { enabled },
            onSelect = onEnabled,
            backdrop = backdrop,
            label = "启用此流程块",
        )
    }
}

@Composable
private fun BlockTextInput(
    value: String,
    placeholder: String,
    tag: String,
    onValueChange: (String) -> Unit,
) {
    if (AppStyle.current.usesFlatControls) {
        ThemedTextField(
            value = value,
            onValueChange = onValueChange,
            modifier = Modifier.fillMaxWidth().testTag(tag).imeAutoScroll(),
            placeholder = placeholder,
            singleLine = true,
        )
    } else {
        Box(
            Modifier.fillMaxWidth().clip(RoundedRectangle(Corners.Md)).background(C.Tonal)
                .padding(horizontal = 12.dp, vertical = 10.dp),
        ) {
            if (value.isEmpty()) T(placeholder, Type.Body, color = C.Muted, maxLines = 1)
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                modifier = Modifier.fillMaxWidth().testTag(tag).imeAutoScroll(),
                textStyle = TextStyle(color = C.OnSurface, fontSize = Type.Body),
                singleLine = true,
                cursorBrush = SolidColor(C.Primary),
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ForeachBlockSections(
    state: AppState,
    cmd: Cmd,
    block: CommandItem,
    onPanel: (EditorPanel) -> Unit,
    onDragPointer: (Float) -> Unit = {},
) {
    val meta = remember { BuiltInComponents.registry().find("block.foreach") }
    val parsed = remember(block.parameter) {
        meta?.let { runCatching { ParameterCodec.parseComponent(it, block.parameter) }.getOrNull() }
            .orEmpty()
    }
    var sourceText by remember(block.id) {
        mutableStateOf((parsed["source"] as? JsonPrimitive)?.content.orEmpty())
    }
    val currentSeparator = (parsed["separator"] as? JsonPrimitive)?.content ?: "auto"
    var customSepText by remember(block.id) {
        mutableStateOf((parsed["customSeparator"] as? JsonPrimitive)?.content ?: ",")
    }
    fun commit(nextSource: String, nextSeparator: String, nextCustom: String) {
        val m = meta ?: return
        val formatted = ParameterCodec.formatComponent(
            m,
            mapOf(
                "source" to JsonPrimitive(nextSource),
                "separator" to JsonPrimitive(nextSeparator),
                "customSeparator" to JsonPrimitive(nextCustom),
            ),
        )
        state.setItemParameter(cmd.id, CommandSection.ACTIONS, block.id, formatted)
    }
    PageSection("遍历设置", "block-page-section-foreach") {
        T("数据源（列表变量 {列表} 或分隔文本）", Type.Caption, color = C.OnSurfaceVar)
        BlockTextInput(sourceText, "例如：{items} 或 苹果,香蕉,橙子", "foreach-source-field") { next ->
            sourceText = next
            commit(next, currentSeparator, customSepText)
        }
        T("分隔符", Type.Caption, color = C.OnSurfaceVar)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(
                "auto" to "自动",
                "newline" to "换行",
                "comma" to "逗号",
                "pipe" to "竖线",
                "space" to "空格",
                "custom" to "自定义",
            ).forEach { entry ->
                val key = entry.first
                val label = entry.second
                ModeChip(label, currentSeparator == key, "分隔符：$label") {
                    commit(sourceText, key, customSepText)
                }
            }
        }
        if (currentSeparator == "custom") {
            T("自定义分隔符", Type.Caption, color = C.OnSurfaceVar)
            BlockTextInput(customSepText, "输入自定义分隔符", "foreach-custom-sep-field") { next ->
                customSepText = next
                commit(sourceText, currentSeparator, next)
            }
        }
    }
    PageSection("循环体", "block-page-section-body") {
        StepSection(
            state = state, cmd = cmd, items = block.children, parentId = block.id, branch = null,
            addTag = "block-page-add-${block.id}",
            addLabel = "向循环体添加步骤", onPanel = onPanel, onDragPointer = onDragPointer,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SwitchBlockSections(
    state: AppState,
    cmd: Cmd,
    block: CommandItem,
    onPanel: (EditorPanel) -> Unit,
    onDragPointer: (Float) -> Unit = {},
) {
    val meta = remember { BuiltInComponents.registry().find("block.switch") }
    val parsed = remember(block.parameter) {
        meta?.let { runCatching { ParameterCodec.parseComponent(it, block.parameter) }.getOrNull() }
            .orEmpty()
    }
    var subjectText by remember(block.id) {
        mutableStateOf((parsed["subject"] as? JsonPrimitive)?.content.orEmpty())
    }
    val currentMatchMode = (parsed["matchMode"] as? JsonPrimitive)?.content ?: "exact"
    fun commit(nextSubject: String, nextMode: String) {
        val m = meta ?: return
        val formatted = ParameterCodec.formatComponent(
            m,
            mapOf(
                "subject" to JsonPrimitive(nextSubject),
                "matchMode" to JsonPrimitive(nextMode),
            ),
        )
        state.setItemParameter(cmd.id, CommandSection.ACTIONS, block.id, formatted)
    }
    PageSection("分流设置", "block-page-section-switch") {
        T("待匹配值（支持变量，如 {status}）", Type.Caption, color = C.OnSurfaceVar)
        BlockTextInput(subjectText, "输入变量或文本", "switch-subject-field") { next ->
            subjectText = next
            commit(next, currentMatchMode)
        }
        T("匹配方式", Type.Caption, color = C.OnSurfaceVar)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(
                "exact" to "精确匹配",
                "ignore_case" to "忽略大小写",
                "contains" to "包含",
                "regex" to "正则",
            ).forEach { entry ->
                val key = entry.first
                val label = entry.second
                ModeChip(label, currentMatchMode == key, "匹配方式：$label") {
                    commit(subjectText, key)
                }
            }
        }
    }
    PageSection("分支", "block-page-section-cases") {
        if (block.branches.isEmpty()) T("还没有分支，请点击下方添加", Type.Label, color = C.Muted)
        block.branches.forEachIndexed { branchIndex, branch ->
            val isDefault = branch.caseValue.isBlank() && branch.conditions.isEmpty()
            Column(
                Modifier.fillMaxWidth().clip(RoundedRectangle(Corners.Md)).background(C.Tonal).padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    T(
                        if (isDefault) "默认分支（兜底）" else "分支 ${branchIndex + 1}",
                        Type.BodySm,
                        FontWeight.SemiBold,
                        modifier = Modifier.weight(1f),
                    )
                    DeleteItemButton(label = "删除分支${branchIndex + 1}") {
                        state.removeBranch(cmd.id, block.id, branchIndex)
                    }
                }
                BlockTextInput(
                    value = branch.caseValue,
                    placeholder = "留空则作为默认分支（其他情况）",
                    tag = "switch-case-field-${block.id}-$branchIndex",
                ) { next ->
                    state.setBranchCaseValue(cmd.id, block.id, branchIndex, next)
                }
                StepSection(
                    state = state, cmd = cmd, items = branch.children,
                    parentId = block.id, branch = branchIndex,
                    addTag = "switch-branch-add-${block.id}-$branchIndex",
                    addLabel = "向该分支添加步骤", onPanel = onPanel, onDragPointer = onDragPointer,
                )
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            EditorAddButton("添加匹配分支", "添加匹配分支", Modifier.testTag("switch-add-case-${block.id}")) {
                state.addCaseBranch(cmd.id, block.id, "分支${block.branches.size + 1}")
            }
            if (block.branches.none { it.caseValue.isBlank() && it.conditions.isEmpty() }) {
                EditorAddButton("添加默认分支", "添加默认分支", Modifier.testTag("switch-add-default-${block.id}")) {
                    state.addCaseBranch(cmd.id, block.id, "")
                }
            }
        }
    }
}

@Composable
private fun WaitBlockSections(
    state: AppState,
    cmd: Cmd,
    block: CommandItem,
    onPanel: (EditorPanel) -> Unit,
) {
    var timeoutText by remember(block.id) { mutableStateOf(waitTimeoutSeconds(block.parameter).toString()) }
    LaunchedEffect(block.parameter) {
        val incoming = waitTimeoutSeconds(block.parameter).toString()
        if (incoming != timeoutText) timeoutText = incoming
    }
    PageSection("等待条件", "block-page-section-wait-condition") {
        ConditionSection(state, cmd, block, onPanel)
    }
    PageSection("超时", "block-page-section-timeout") {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            T("最长等待", Type.BodySm, color = C.OnSurfaceVar)
            if (AppStyle.current.usesFlatControls) {
                ThemedTextField(
                    timeoutText,
                    { raw ->
                        timeoutText = raw.filter(Char::isDigit).take(4)
                        val seconds = timeoutText.toIntOrNull()
                        if (seconds != null && seconds in 1..3600) {
                            val poll = block.parameter.substringAfter('|', "1 秒").ifBlank { "1 秒" }
                            state.setItemParameter(cmd.id, CommandSection.ACTIONS, block.id, "$seconds 秒|$poll")
                        }
                    },
                    Modifier.width(84.dp).testTag("wait-timeout-field").imeAutoScroll(),
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    inputTransformation = digitsOnly(4),
                )
            } else {
                BasicTextField(
                    timeoutText,
                    { raw ->
                        timeoutText = raw.filter(Char::isDigit).take(4)
                        val seconds = timeoutText.toIntOrNull()
                        if (seconds != null && seconds in 1..3600) {
                            val poll = block.parameter.substringAfter('|', "1 秒").ifBlank { "1 秒" }
                            state.setItemParameter(cmd.id, CommandSection.ACTIONS, block.id, "$seconds 秒|$poll")
                        }
                    },
                    Modifier.width(84.dp).testTag("wait-timeout-field").imeAutoScroll()
                        .clip(RoundedRectangle(Corners.Md)).background(C.Tonal).padding(horizontal = 10.dp, vertical = 8.dp),
                    textStyle = TextStyle(color = C.OnSurface, fontSize = Type.Body),
                    singleLine = true,
                    cursorBrush = SolidColor(C.Primary),
                )
            }
            T("秒（1–3600）", Type.Caption, color = C.Muted)
        }
    }
}

private fun waitTimeoutSeconds(parameter: String): Int {
    val head = parameter.substringBefore('|').trim()
    val match = Regex("""([0-9]+)\s*(毫秒|秒|分钟)""").matchEntire(head) ?: return 30
    val value = match.groupValues[1].toIntOrNull() ?: return 30
    return when (match.groupValues[2]) {
        "分钟" -> value * 60
        "毫秒" -> (value / 1000).coerceAtLeast(1)
        else -> value
    }.coerceIn(1, 3600)
}

@Composable
internal fun ConditionDeleteButton(
    state: AppState,
    cmd: Cmd,
    item: CommandItem,
    condition: CommandItem,
    branch: Int?,
) {
    DeleteItemButton(
        label = "删除条件${condition.name}",
        testTag = "delete-item-${condition.id}",
    ) {
        state.removeConditionItemWithUndo(cmd.id, item.id, branch, condition.id)
    }
}

@Composable
internal fun ConditionLine(
    state: AppState,
    cmd: Cmd,
    item: CommandItem,
    branch: Int?,
    condition: CommandItem,
    compact: Boolean = false,
) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedRectangle(Corners.Md)).background(C.Tonal)
            .editorAction("编辑条件${condition.name}") {
                state.openComponentEditor(cmd.id, CommandSection.CONDITIONS, condition, item.id, branch)
            }
            .padding(start = 8.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ItemIconTrigger(
            section = CommandSection.CONDITIONS,
            item = condition,
            size = 28.dp,
            onTonal = true,
            badge = true,
        )
        Spacer(Modifier.width(8.dp))
        Column(Modifier.weight(1f)) {
            T(
                ActionSummary.conditionRowText(condition),
                Type.Caption,
                color = if (condition.enabled) C.OnSurfaceVar else C.Muted,
                maxLines = 1,
            )
            if (condition.note.isNotBlank()) {
                T(condition.note, Type.Caption, color = C.Primary, maxLines = 1)
            }
        }
        ConditionDeleteButton(state, cmd, item, condition, branch)
    }
}

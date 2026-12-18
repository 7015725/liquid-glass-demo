package com.flowglass.demo.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.flowglass.engine.VariableScope
import com.kyant.shapes.RoundedRectangle

/** Read-only view of the built-in catalogue, plus editable local/global variables. */
@Composable
fun VariableManagerPage(state: AppState) {
    val options = VariableCatalog.forManager(state)
    var editing by remember { mutableStateOf<VariableOption?>(null) }
    var creating by remember { mutableStateOf(false) }

    Column(
        Modifier.fillMaxWidth().testTag("variable-manager").padding(bottom = 24.dp),
    ) {
        var k = 0
        GroupTitle("管理", k++)
        GroupCard(k++) {
            ListRow(
                Row1(
                    Ic.Variable,
                    "自定义变量",
                    sub = "局部变量属于单条指令，全局变量所有指令共用；引用写作 {名字}",
                    onClick = { creating = true },
                ),
                false,
            ) {
                StatusPillButton("新建", true) { creating = true }
            }
        }
        VariableScope.values().forEach { scope ->
            val rows = options.filter { it.scope == scope }
            if (rows.isNotEmpty()) {
                GroupTitle(VariableCatalog.scopeLabel(scope), k++)
                GroupCard(k++) {
                    rows.forEachIndexed { index, option ->
                        Column(Modifier.fillMaxWidth()) {
                            Row(
                                Modifier.fillMaxWidth()
                                    .pressable { editing = option }
                                    .padding(horizontal = 20.dp, vertical = 14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        T(
                                            VariableCatalog.displayToken(scope, option.name),
                                            Type.Body,
                                            FontWeight.SemiBold,
                                            maxLines = 1,
                                            modifier = Modifier.weight(1f, fill = false),
                                        )
                                        BadgePill(VariableCatalog.typeLabel(option.type), C.OnSurfaceVar, C.Tonal)
                                        if (option.secret) {
                                            BadgePill("密钥", C.WarnText, C.WarnSoft)
                                        }
                                    }
                                    if (option.ownerTitle.isNotBlank()) {
                                        T("来自：${option.ownerTitle}", Type.Caption, color = C.OnSurfaceVar)
                                    }
                                    T(
                                        option.note.ifBlank { if (scope == VariableScope.BUILTIN) "无说明" else "未填写备注" },
                                        Type.Caption, color = C.OnSurfaceVar,
                                    )
                                }
                                Column(
                                    horizontalAlignment = Alignment.End,
                                    verticalArrangement = Arrangement.spacedBy(2.dp),
                                ) {
                                    T(
                                        if (option.secret) "••••••••" else option.value.take(24),
                                        Type.Caption, color = C.OnSurfaceVar, maxLines = 1,
                                    )
                                    T(
                                        "引用 ${option.references} 次",
                                        Type.Caption,
                                        color = if (option.references > 0) C.Primary else C.OnSurfaceVar,
                                    )
                                }
                            }
                            if (index < rows.lastIndex) {
                                Box(
                                    Modifier.padding(horizontal = 20.dp).fillMaxWidth()
                                        .height(1.dp).background(C.Divider),
                                )
                            }
                        }
                    }
                }
            }
        }
        NoteCard(k, "系统环境变量、内置变量和输出变量由引擎或组件提供，只读；自定义局部或全局变量可随时编辑和删除。")
    }

    var lastEditing by remember { mutableStateOf<VariableOption?>(null) }
    editing?.let { lastEditing = it }
    lastEditing?.let { option ->
        VariableDetailDialog(
            show = editing != null,
            state = state,
            option = option,
            onDismiss = { editing = null },
        )
    }
    NewVariableDialog(show = creating, state = state, onDismiss = { creating = false })
}

@Composable
private fun NewVariableDialog(show: Boolean, state: AppState, onDismiss: () -> Unit) {
    var scope by remember { mutableStateOf(VariableScope.LOCAL) }
    var name by remember { mutableStateOf("") }
    var note by remember { mutableStateOf("") }
    var value by remember { mutableStateOf("") }
    var type by remember { mutableStateOf(com.flowglass.engine.VariableType.TEXT) }
    var secret by remember { mutableStateOf(false) }
    var commandIndex by remember { mutableStateOf(0) }
    var error by remember { mutableStateOf<String?>(null) }
    val commands = state.allCommands()
    val target = commands.getOrNull(commandIndex)

    AppDialog(show = show,onDismissRequest = onDismiss, ) {
        Box(Modifier.fillMaxWidth().imePadding().padding(16.dp), contentAlignment = Alignment.Center) {
            Column(
                Modifier.fillMaxWidth().heightIn(max = 620.dp).clip(RoundedRectangle(Corners.Sheet))
                    .background(C.Card).verticalScroll(rememberScrollState()).padding(Compact.PageInset),
                verticalArrangement = Arrangement.spacedBy(9.dp),
            ) {
                T("新建变量", Type.Section, FontWeight.SemiBold)
                T("保存范围", Type.Caption, color = C.OnSurfaceVar)
                FilterChips(
                    listOf("本指令", "所有指令"),
                    if (scope == VariableScope.LOCAL) 0 else 1,
                    onSelect = { scope = if (it == 0) VariableScope.LOCAL else VariableScope.GLOBAL },
                )
                if (scope == VariableScope.LOCAL) {
                    T("所属指令", Type.Caption, color = C.OnSurfaceVar)
                    if (commands.isEmpty()) {
                        T("还没有指令，请先创建一条指令。", Type.Caption, color = C.Bad)
                    } else {
                        FilterChips(
                            commands.map { it.title.ifBlank { "未命名指令" } },
                            commandIndex.coerceIn(0, commands.lastIndex),
                            onSelect = { commandIndex = it },
                        )
                    }
                }
                T("变量名", Type.Caption, color = C.OnSurfaceVar)
                ParameterTextField(name, "new-variable-name") { name = it }
                T("备注", Type.Caption, color = C.OnSurfaceVar)
                ParameterTextField(note, "new-variable-note") { note = it }
                T("类型", Type.Caption, color = C.OnSurfaceVar)
                VariableTypePicker(type, onSelect = { type = it })
                T("初始值", Type.Caption, color = C.OnSurfaceVar)
                ParameterTextField(value, "new-variable-value") { value = it }
                SecretToggleRow(secret = secret, onToggle = { secret = it })
                error?.let { T(it, Type.Caption, color = C.Bad) }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    EditorPill("取消", "取消新建变量", modifier = Modifier.weight(1f), action = onDismiss)
                    EditorPrimaryPill("创建", "创建变量", modifier = Modifier.weight(1f)) {
                        val parseError = runCatching {
                            com.flowglass.engine.VariableValues.parse(value, type)
                        }.exceptionOrNull()?.message
                        val invalid = VariableCatalog.validateName(
                            state, name.trim(), target?.id, scope,
                            ignoreOwner = if (scope == VariableScope.LOCAL) target?.id else null,
                        ) ?: if (scope == VariableScope.LOCAL && target == null) "请先创建一条指令"
                        else parseError
                        if (invalid != null) {
                            error = invalid
                        } else {
                            state.createVariable(
                                scope = scope,
                                commandId = if (scope == VariableScope.LOCAL) target?.id else null,
                                name = name.trim(),
                                type = type.storageKey,
                                note = note,
                                value = value,
                                secret = secret,
                            )
                            onDismiss()
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun VariableDetailDialog(show: Boolean, state: AppState, option: VariableOption, onDismiss: () -> Unit) {
    var name by remember(option) { mutableStateOf(option.name) }
    var note by remember(option) { mutableStateOf(option.note) }
    var value by remember(option) { mutableStateOf(option.value) }
    var type by remember(option) { mutableStateOf(option.type) }
    var secret by remember(option) { mutableStateOf(option.secret) }
    var revealed by remember(option) { mutableStateOf(!option.secret) }
    var error by remember(option) { mutableStateOf<String?>(null) }
    var confirmDelete by remember(option) { mutableStateOf(false) }
    val editable = option.scope == VariableScope.LOCAL || option.scope == VariableScope.GLOBAL

    AppDialog(show = show,onDismissRequest = onDismiss, ) {
        Box(Modifier.fillMaxWidth().imePadding().padding(16.dp), contentAlignment = Alignment.Center) {
            Column(
                Modifier.fillMaxWidth().heightIn(max = 560.dp).clip(RoundedRectangle(Corners.Sheet))
                    .background(C.Card).verticalScroll(rememberScrollState()).padding(Compact.PageInset),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                T(
                    when {
                        editable -> "编辑变量"
                        option.scope == VariableScope.OUTPUT -> "输出变量"
                        option.scope == VariableScope.ENV -> "系统环境变量"
                        else -> "内置变量"
                    },
                    Type.Section, FontWeight.SemiBold,
                )
                if (editable) {
                    T("变量名", Type.Caption, color = C.OnSurfaceVar)
                    ParameterTextField(name, "variable-name") { name = it }
                } else {
                    T(VariableCatalog.displayToken(option.scope, option.name), Type.Body, FontWeight.SemiBold)
                }
                T("备注", Type.Caption, color = C.OnSurfaceVar)
                if (editable) {
                    ParameterTextField(note, "variable-note") { note = it }
                } else {
                    T(option.note, Type.Label, color = C.OnSurfaceVar)
                }
                if (option.scope == VariableScope.GLOBAL || option.scope == VariableScope.LOCAL) {
                    T("类型", Type.Caption, color = C.OnSurfaceVar)
                    VariableTypePicker(type, onSelect = { type = it }, tagPrefix = "variable-detail-type")
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        T("当前值 / 初始值", Type.Caption, color = C.OnSurfaceVar)
                        if (secret) {
                            EditorPill(if (revealed) "隐藏" else "显示", "切换密钥可见性") {
                                revealed = !revealed
                            }
                        }
                    }
                    if (secret && !revealed) {
                        Box(
                            Modifier.fillMaxWidth().clip(RoundedRectangle(Corners.Md))
                                .background(C.Tonal).padding(14.dp),
                        ) {
                            T("••••••••（点击上方「显示」查看或编辑）", Type.Caption, color = C.Muted)
                        }
                    } else {
                        ParameterTextField(value, "variable-value") { value = it }
                    }
                    SecretToggleRow(secret = secret, onToggle = { next ->
                        secret = next
                        if (!next) revealed = true
                    })
                }
                T(
                    "被引用 ${option.references} 次" +
                        if (option.references > 0 && editable) "；改名会自动更新引用" else "",
                    Type.Caption, color = if (option.references > 0) C.Primary else C.Muted,
                )
                error?.let { T(it, Type.Caption, color = C.Bad) }
                if (confirmDelete) {
                    T("删除后，引用会保留原名字但不再解析。确定删除？", Type.Caption, color = C.Bad)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        EditorPill("取消", "取消删除变量", modifier = Modifier.weight(1f)) { confirmDelete = false }
                        EditorPill("确定删除", "确认删除变量", modifier = Modifier.weight(1f), danger = true) {
                            state.deleteVariable(option.ownerId, option.name, option.scope, option.ownerRuleId)
                            onDismiss()
                        }
                    }
                } else {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (editable) {
                            EditorPill("删除", "删除变量", modifier = Modifier.weight(1f)) { confirmDelete = true }
                            EditorPill("关闭", "关闭变量详情", modifier = Modifier.weight(1f), action = onDismiss)
                            EditorPrimaryPill("保存", "保存变量", modifier = Modifier.weight(1f)) {
                                val nextName = name.trim()
                                val invalid = com.flowglass.engine.VariableName.error(nextName)
                                    ?: if (nextName == option.name) null
                                    else VariableCatalog.validateName(
                                        state, nextName, option.ownerId, option.scope,
                                        ignoreOwner = if (option.scope == VariableScope.LOCAL) option.ownerId else null,
                                        ignoreName = option.name,
                                    )
                                val parseError = runCatching {
                                    com.flowglass.engine.VariableValues.parse(value, type)
                                }.exceptionOrNull()?.message
                                if (invalid != null) {
                                    error = invalid
                                } else if (parseError != null) {
                                    error = parseError
                                } else {
                                    val saveError = state.saveVariableEdits(
                                        option, nextName, type, note, value, secret = secret,
                                    )
                                    if (saveError != null) error = saveError else onDismiss()
                                }
                            }
                        } else {
                            EditorPill("关闭", "关闭变量详情", modifier = Modifier.fillMaxWidth(), action = onDismiss)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SecretToggleRow(secret: Boolean, onToggle: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedRectangle(Corners.Md)).background(C.Tonal)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            T("密钥变量（敏感脱敏）", Type.BodySm, FontWeight.Medium)
            T("列表与日志自动掩码，分享指令时自动清空初始值", Type.Caption, color = C.Muted)
        }
        if (AppStyle.current.usesMiuixControls) {
            top.yukonga.miuix.kmp.basic.Switch(
                checked = secret,
                onCheckedChange = onToggle,
            )
        } else {
            val backdrop = LocalGlassBackdrop.current ?: com.kyant.backdrop.backdrops.rememberLayerBackdrop()
            com.flowglass.demo.liquid.LiquidToggle(
                selected = { secret },
                onSelect = onToggle,
                backdrop = backdrop,
                label = "密钥变量",
            )
        }
    }
}

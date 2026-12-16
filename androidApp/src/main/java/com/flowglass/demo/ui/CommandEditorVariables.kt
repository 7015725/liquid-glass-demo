package com.flowglass.demo.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import com.flowglass.engine.VariableScope
import com.flowglass.engine.VariableType
import com.flowglass.engine.VariableValues
import com.kyant.shapes.RoundedRectangle

@Composable
internal fun VariablePanel(state: AppState, cmd: Cmd) {
    val locals = state.localsOf(cmd.id)
    val globals = state.engineGlobals.toSortedMap()
    var addingLocal by remember(cmd.id) { mutableStateOf(false) }
    var addingGlobal by remember(cmd.id) { mutableStateOf(false) }

    T("指令变量", Type.Body, FontWeight.SemiBold)
    T("只在这条指令里有效，运行结束后写回初始值。", Type.Caption, color = C.Muted)
    locals.forEachIndexed { index, variable ->
        if (index > 0) Box(Modifier.fillMaxWidth().height(1.dp).background(C.Divider))
        val varType = VariableType.fromStorage(variable.type) ?: VariableType.TEXT
        val formattedValue = runCatching {
            VariableValues.uiText(VariableValues.fromJson(variable.initial, varType))
        }.getOrElse { variable.initial.toString().removeSurrounding("\"") }
        key(variable.name) {
            VariableRow(
                name = variable.name,
                scope = VariableScope.LOCAL,
                value = formattedValue,
                type = varType,
                secret = variable.secret,
                onRename = { nextName ->
                    val invalid = VariableCatalog.validateName(
                        state, nextName, cmd.id, VariableScope.LOCAL,
                        ignoreOwner = cmd.id,
                        ignoreName = variable.name,
                    )
                    if (invalid != null) invalid
                    else if (!state.renameVariable(cmd.id, variable.name, nextName, VariableScope.LOCAL)) {
                        "改名未执行：存在无法安全判定的引用，请先手动消歧后重试"
                    } else null
                },
                onValue = { state.setLocal(cmd.id, variable.name, it, variable.type) },
                onDelete = { state.removeLocal(cmd.id, variable.name) },
            )
        }
    }
    if (addingLocal) {
        AddVariableRow(
            nameTag = "new-local-var-name",
            valueTag = "new-local-var-value",
            cancelLabel = "取消添加指令变量",
            confirmLabel = "确认添加指令变量",
            onCancel = { addingLocal = false },
            onConfirm = { name, value ->
                val invalid = VariableCatalog.validateName(
                    state, name, cmd.id, VariableScope.LOCAL,
                )
                if (invalid != null) {
                    invalid
                } else {
                    state.createVariable(VariableScope.LOCAL, cmd.id, name, "text", "", value)
                    addingLocal = false
                    null
                }
            },
        )
    } else {
        EditorAddButton("指令变量", "添加指令变量") { addingLocal = true }
    }
    Spacer(Modifier.height(6.dp))
    T("全局变量", Type.Body, FontWeight.SemiBold)
    T("所有指令共用；运行成功或失败都会写回，手动停止不写。", Type.Caption, color = C.Muted)
    globals.entries.forEachIndexed { index, (name, json) ->
        if (index > 0) Box(Modifier.fillMaxWidth().height(1.dp).background(C.Divider))
        val varType = VariableType.fromStorage(state.engineGlobalMeta[name]?.type)
            ?: VariableType.TEXT
        val formattedValue = runCatching {
            VariableValues.uiText(VariableValues.fromJson(json, varType))
        }.getOrElse { json.toString().removeSurrounding("\"") }
        key(name) {
            VariableRow(
                name = name,
                scope = VariableScope.GLOBAL,
                value = formattedValue,
                type = varType,
                secret = state.engineGlobalMeta[name]?.secret == true,
                onRename = { nextName ->
                    val invalid = VariableCatalog.validateName(
                        state, nextName, null, VariableScope.GLOBAL,
                        ignoreName = name,
                    )
                    if (invalid != null) invalid
                    else if (!state.renameVariable(null, name, nextName, VariableScope.GLOBAL)) {
                        "改名未执行：存在无法安全判定的引用，请先手动消歧后重试"
                    } else null
                },
                onValue = { state.setGlobal(name, it) },
                onDelete = { state.removeGlobal(name) },
            )
        }
    }
    if (addingGlobal) {
        AddVariableRow(
            nameTag = "new-global-var-name",
            valueTag = "new-global-var-value",
            cancelLabel = "取消添加全局变量",
            confirmLabel = "确认添加全局变量",
            onCancel = { addingGlobal = false },
            onConfirm = { name, value ->
                val invalid = VariableCatalog.validateName(
                    state, name, null, VariableScope.GLOBAL,
                )
                if (invalid != null) {
                    invalid
                } else {
                    state.createVariable(VariableScope.GLOBAL, null, name, "text", "", value)
                    addingGlobal = false
                    null
                }
            },
        )
    } else {
        EditorAddButton("全局变量", "添加全局变量") { addingGlobal = true }
    }
    Spacer(Modifier.height(6.dp))
    T(
        "点击变量名即可复制；参数里写 {rule.名字}（当前指令）或 {global.名字}（全局）。",
        Type.Caption,
        color = C.Muted,
        lineHeight = LineHeight.Caption,
    )
}

@Composable
private fun VariableRow(
    name: String,
    scope: VariableScope,
    value: String,
    type: VariableType = VariableType.TEXT,
    secret: Boolean = false,
    onRename: (String) -> String?,
    onValue: (String) -> Unit,
    onDelete: () -> Unit,
) {
    val context = LocalContext.current
    var editing by remember(name) { mutableStateOf(false) }
    var draftName by remember(name) { mutableStateOf(name) }
    var draftValue by remember(name, value) { mutableStateOf(value) }
    var error by remember(name) { mutableStateOf<String?>(null) }
    var valueError by remember(name, value) { mutableStateOf<String?>(null) }
    var revealed by remember(name, secret) { mutableStateOf(!secret) }
    val fullToken = when (scope) {
        VariableScope.LOCAL -> "{rule.$name}"
        VariableScope.GLOBAL -> "{global.$name}"
        else -> "{$name}"
    }

    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (editing) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                VariableField(
                    value = draftName,
                    placeholder = "变量名",
                    tag = "variable-name-$name",
                    modifier = Modifier.weight(1f),
                ) {
                    draftName = it
                    error = null
                }
                VariableRowIconButton(Ic.Check, "保存变量名$name") {
                    val trimmed = draftName.trim()
                    if (trimmed == name) {
                        editing = false
                        error = null
                    } else {
                        val issue = onRename(trimmed)
                        if (issue != null) error = issue else {
                            error = null
                            editing = false
                        }
                    }
                }
                VariableRowIconButton(Ic.Close, "取消修改变量名$name", tint = C.Muted) {
                    draftName = name
                    error = null
                    editing = false
                }
            }
        } else {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                VariableTokenCopyBar(
                    token = fullToken,
                    tag = "variable-token-$name",
                    modifier = Modifier.weight(1f),
                ) { copyVariableToken(context, fullToken) }
                VariableRowIconButton(
                    ic = Ic.Edit,
                    label = "修改变量名$name",
                    modifier = Modifier.testTag("variable-edit-$name"),
                ) {
                    draftName = name
                    error = null
                    editing = true
                }
                VariableRowIconButton(
                    ic = Ic.TrashMin,
                    label = "删除变量$name",
                    tint = C.Muted,
                ) { onDelete() }
            }
        }
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            T("初始值", Type.Caption, color = C.Muted)
            if (secret && !revealed) {
                T("••••••••", Type.Label, color = C.Muted, modifier = Modifier.weight(1f))
                EditorPill("显示", "显示密钥变量$name") { revealed = true }
            } else {
                VariableField(
                    value = draftValue,
                    placeholder = "值",
                    tag = "variable-value-$name",
                    modifier = Modifier.weight(1f),
                    onValue = { raw ->
                        draftValue = raw
                        val parseIssue = runCatching {
                            VariableValues.parse(raw, type)
                        }.exceptionOrNull()?.message
                        if (parseIssue != null) {
                            valueError = parseIssue
                        } else {
                            valueError = null
                            onValue(raw)
                        }
                    },
                )
                if (secret) {
                    EditorPill("隐藏", "隐藏密钥变量$name") { revealed = false }
                }
            }
        }
        error?.let { T(it, Type.Caption, color = C.Bad) }
        valueError?.let { T(it, Type.Caption, color = C.Bad) }
    }
}

@Composable
private fun AddVariableRow(
    nameTag: String,
    valueTag: String,
    cancelLabel: String,
    confirmLabel: String,
    onCancel: () -> Unit,
    onConfirm: (String, String) -> String?,
) {
    var name by remember { mutableStateOf("") }
    var value by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            VariableField(
                value = name,
                placeholder = "输入变量名",
                tag = nameTag,
                modifier = Modifier.weight(0.45f),
            ) {
                name = it
                error = null
            }
            VariableField(
                value = value,
                placeholder = "初始值",
                tag = valueTag,
                modifier = Modifier.weight(0.55f),
            ) {
                value = it
            }
        }
        error?.let { T(it, Type.Caption, color = C.Bad) }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            EditorPill("取消", cancelLabel, Modifier.weight(1f), action = onCancel)
            EditorPrimaryPill("添加", confirmLabel, Modifier.weight(1f)) {
                error = onConfirm(name.trim(), value)
            }
        }
    }
}

@Composable
private fun VariableField(
    value: String,
    placeholder: String,
    tag: String,
    modifier: Modifier = Modifier,
    onValue: (String) -> Unit,
) {
    if (AppStyle.current == UiStyle.MIUIX) {
        Box(modifier, contentAlignment = Alignment.CenterStart) {
            MiuixTextField(
                value, onValue,
                Modifier.fillMaxWidth().testTag(tag).imeAutoScroll(),
                singleLine = true,
                placeholder = null,
                textStyle = TextStyle(color = C.OnSurface, fontSize = Type.Label),
                containerColor = C.Tonal,
                insideMargin = DpSize(10.dp, 8.dp),
            )
            if (value.isEmpty()) {
                T(placeholder, Type.Label, color = C.Muted, maxLines = 1, modifier = Modifier.padding(horizontal = 10.dp))
            }
        }
    } else {
        BasicTextField(
            value, onValue,
            modifier.testTag(tag).imeAutoScroll().clip(RoundedRectangle(Corners.Md)).background(C.Card).padding(8.dp),
            textStyle = TextStyle(color = C.OnSurface, fontSize = Type.Label),
            singleLine = true,
            cursorBrush = SolidColor(C.Primary),
            decorationBox = { inner ->
                Box {
                    if (value.isEmpty()) T(placeholder, Type.Label, color = C.Muted, maxLines = 1)
                    inner()
                }
            },
        )
    }
}

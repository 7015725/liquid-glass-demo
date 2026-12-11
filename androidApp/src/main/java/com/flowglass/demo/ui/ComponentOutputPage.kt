package com.flowglass.demo.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.flowglass.engine.BuiltInComponents
import com.flowglass.engine.ComponentKind
import com.flowglass.engine.ComponentMeta
import com.flowglass.engine.OutputBinding
import com.flowglass.engine.OutputCatalog
import com.flowglass.engine.VariableName
import com.flowglass.engine.VariableType
import com.flowglass.engine.methodhook.AppMethodCall
import com.kyant.shapes.Capsule
import com.kyant.shapes.RoundedRectangle

private val OutputDraftSaver = listSaver<List<OutputBinding>, Any>(
    save = { bindings -> bindings.flatMap { listOf(it.key, it.name, it.enabled) } },
    restore = { saved ->
        saved.chunked(3).map { (key, name, enabled) ->
            OutputBinding(key as String, name as String, enabled as Boolean)
        }
    },
)

internal fun copyVariableToken(context: Context, token: String) {
    val manager = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    manager.setPrimaryClip(ClipData.newPlainText("变量", token))
    Toast.makeText(context.applicationContext, "已复制 $token", Toast.LENGTH_SHORT).show()
}

/**
 * Single-line full variable token chip (including braces, e.g. `{JS返回值}` / `{rule.name}`).
 * Tapping copies the complete braced variable expression to the system clipboard.
 */
@Composable
internal fun VariableTokenCopyBar(
    token: String,
    tag: String,
    modifier: Modifier = Modifier,
    onCopy: () -> Unit,
) {
    Row(
        modifier
            .heightIn(min = 44.dp)
            .clip(RoundedRectangle(Corners.Md))
            .background(C.Tonal)
            .testTag(tag)
            .editorAction("复制变量$token", onCopy)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        T(
            text = token,
            size = Type.BodySm,
            weight = FontWeight.SemiBold,
            color = C.OnSurface,
            maxLines = 1,
            modifier = Modifier.weight(1f),
        )
        LineIcon(Ic.Copy, C.Muted, 16.dp)
    }
}

@Composable
internal fun VariableRowIconButton(
    ic: Ic,
    label: String,
    modifier: Modifier = Modifier,
    tint: Color = C.OnSurfaceVar,
    background: Color = C.Tonal,
    action: () -> Unit,
) {
    Box(
        modifier
            .size(44.dp)
            .clip(Capsule())
            .background(background)
            .editorAction(label, action),
        contentAlignment = Alignment.Center,
    ) {
        LineIcon(ic, tint, 20.dp)
    }
}

/**
 * Component-level output editor. It edits a copy and only calls [onSave] after every name is
 * valid and at least one row is enabled, so the command is never left with an invalid binding.
 */
@Composable
internal fun ComponentOutputPage(
    item: CommandItem,
    section: CommandSection,
    cmdTitle: String,
    onBack: () -> Unit,
    onSave: (List<OutputBinding>) -> Unit,
    onConfigureExtractions: (() -> Unit)? = null,
    validateName: ((String) -> String?)? = null,
) {
    val meta = item.typeId?.let { BuiltInComponents.registry().find(it) } ?: return
    if (meta.kind == ComponentKind.CONDITION) return
    val context = LocalContext.current
    val specs = remember(meta.typeId) { OutputCatalog.allOutputs(meta) }
    var outputs by rememberSaveable(item.id, meta.typeId, stateSaver = OutputDraftSaver) {
        mutableStateOf(OutputCatalog.bindingsForEditor(item.outputs, meta))
    }
    var editingIndex by rememberSaveable(item.id, meta.typeId) { mutableStateOf<Int?>(null) }
    var error by remember { mutableStateOf<String?>(null) }

    fun update(index: Int, binding: OutputBinding) {
        outputs = outputs.toMutableList().also { it[index] = binding }
        error = null
    }

    // 有这个动作/触发器就一定有这个输出，界面不再提供启用/禁用；保存时统一按启用写回。
    // Trimming at save time keeps the stored key equal to what the insertion picker emits;
    // validation already trims, so a name with edge spaces would otherwise pass and never resolve.
    fun normalized(): List<OutputBinding> = outputs.map { it.copy(name = it.name.trim(), enabled = true) }

    Column(
        Modifier.fillMaxSize().background(C.Bg).testTag("component-output-page")
            .statusBarsPadding().navigationBarsPadding().imePadding()
            .verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        DetailTopBar(
            onBack = onBack,
            title = { T("输出变量", Type.Title, FontWeight.Bold, maxLines = 1) },
            subtitle = "${meta.name} · ${if (section == CommandSection.TRIGGERS) "触发器" else "动作"} · $cmdTitle",
            trailing = {
                TopBarTextButton("保存", onClick = {
                    val issues = validateOutputs(normalized(), meta, validateName)
                    if (issues != null) error = issues else onSave(normalized())
                })
            },
        )
        Column(
            Modifier.fillMaxWidth().clip(RoundedRectangle(Corners.Md)).background(C.Tonal).padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            T(
                if (section == CommandSection.TRIGGERS) "触发时写入，条件和动作可使用；点击变量名即可复制。" else "该动作完成后写入，后续步骤可使用；点击变量名即可复制。",
                Type.Label, color = C.OnSurfaceVar,
            )
            T("输出变量只读，不会被「设置变量」或脚本改写。", Type.Caption, color = C.Muted)
        }

        for ((index, binding) in outputs.withIndex()) {
            val spec = specs.firstOrNull { it.key == binding.key } ?: continue
            // 同一 key 的第二条起是历史别名：界面不再新增，但已有数据必须能移除。
            val isAlias = outputs.take(index).any { it.key == binding.key }
            val editing = editingIndex == index
            OutputRow(
                spec = spec,
                binding = binding,
                index = index,
                editing = editing,
                isAlias = isAlias,
                onCopy = { token -> copyVariableToken(context, token) },
                onStartEdit = {
                    editingIndex = index
                    error = null
                },
                onFinishEdit = {
                    val trimmed = binding.name.trim()
                    val issue = VariableName.error(trimmed) ?: validateName?.invoke(trimmed)
                    if (issue != null) {
                        error = issue
                    } else {
                        update(index, binding.copy(name = trimmed))
                        editingIndex = null
                    }
                },
                onChange = { update(index, it) },
                onRemoveAlias = {
                    outputs = outputs.toMutableList().also { it.removeAt(index) }
                    if (editingIndex == index) editingIndex = null
                    else if ((editingIndex ?: -1) > index) editingIndex = editingIndex!! - 1
                    error = null
                },
                onRestore = {
                    update(index, binding.copy(name = OutputCatalog.defaultName(spec)))
                },
            )
        }

        if (item.typeId == AppMethodCall.TYPE_ID) {
            val extractions = remember(item.parameter) {
                OutputCatalog.methodExtractionNames(item.typeId.orEmpty(), parseParams(item))
            }
            if (extractions.isNotEmpty()) {
                Column(
                    Modifier.fillMaxWidth().clip(RoundedRectangle(Corners.Md)).background(C.Card).padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    T("提取输出（只读）", Type.Body, FontWeight.SemiBold)
                    T("这些名字来自「配置提取数据」，点击变量名即可复制。", Type.Caption, color = C.OnSurfaceVar)
                    extractions.forEach { name ->
                        val token = "{$name}"
                        VariableTokenCopyBar(
                            token = token,
                            tag = "output-extraction-$name",
                            modifier = Modifier.fillMaxWidth(),
                        ) { copyVariableToken(context, token) }
                    }
                    if (onConfigureExtractions != null) {
                        EditorPill("去配置提取数据", "去配置提取数据", action = onConfigureExtractions)
                    }
                }
            }
        }

        error?.let { T(it, Type.Label, color = C.Bad) }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            EditorPill("取消", "取消", action = onBack, modifier = Modifier.weight(1f))
            EditorPrimaryPill("保存", "保存输出变量", action = {
                val issues = validateOutputs(normalized(), meta, validateName)
                if (issues != null) error = issues else onSave(normalized())
            }, modifier = Modifier.weight(1f))
        }
    }
}

@Composable
private fun OutputRow(
    spec: com.flowglass.engine.OutputSpec,
    binding: OutputBinding,
    index: Int,
    editing: Boolean,
    isAlias: Boolean = false,
    onCopy: (String) -> Unit,
    onStartEdit: () -> Unit,
    onFinishEdit: () -> Unit,
    onChange: (OutputBinding) -> Unit,
    onRemoveAlias: () -> Unit = {},
    onRestore: () -> Unit,
) {
    val trimmedName = binding.name.trim()
    val fullToken = "{$trimmedName}"
    val renamed = trimmedName.replace(" ", "") != spec.label.replace(" ", "")
    val metaLine = buildList {
        if (renamed) add(spec.label)
        add(typeLabel(spec.type))
        if (isAlias) add("别名")
        if (spec.description.isNotBlank()) add(spec.description)
    }.joinToString(" · ")
    Column(
        Modifier.fillMaxWidth().clip(RoundedRectangle(Corners.Md)).background(C.Card).padding(14.dp)
            .testTag("output-row-${spec.key}"),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (editing) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (AppStyle.current == UiStyle.MIUIX) {
                    MiuixTextField(
                        binding.name,
                        { onChange(binding.copy(name = it)) },
                        Modifier.weight(1f).testTag("output-name-${spec.key}-$index"),
                        singleLine = true,
                        textStyle = TextStyle(color = C.OnSurface, fontSize = Type.BodySm),
                    )
                } else {
                    BasicTextField(
                        binding.name,
                        { onChange(binding.copy(name = it)) },
                        Modifier.weight(1f).heightIn(min = 44.dp)
                            .clip(RoundedRectangle(Corners.Md)).background(C.Tonal)
                            .padding(horizontal = 12.dp, vertical = 11.dp)
                            .testTag("output-name-${spec.key}-$index"),
                        textStyle = TextStyle(color = C.OnSurface, fontSize = Type.BodySm),
                        cursorBrush = SolidColor(C.Primary),
                        singleLine = true,
                    )
                }
                VariableRowIconButton(
                    ic = Ic.Check,
                    label = "完成修改${spec.label}",
                    modifier = Modifier.testTag("output-edit-done-${spec.key}-$index"),
                    action = onFinishEdit,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (isAlias) {
                    EditorPill("移除别名", "移除${spec.label}的别名", action = onRemoveAlias)
                }
                EditorPill("恢复默认", "恢复默认名", action = onRestore)
            }
        } else {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                VariableTokenCopyBar(
                    token = fullToken,
                    tag = "output-token-${spec.key}-$index",
                    modifier = Modifier.weight(1f),
                    onCopy = { onCopy(fullToken) },
                )
                VariableRowIconButton(
                    ic = Ic.Edit,
                    label = "修改变量名${spec.label}",
                    modifier = Modifier.testTag("output-edit-${spec.key}-$index"),
                    action = onStartEdit,
                )
                if (isAlias) {
                    VariableRowIconButton(
                        ic = Ic.TrashMin,
                        label = "移除${spec.label}的别名",
                        tint = C.Muted,
                        action = onRemoveAlias,
                    )
                }
            }
        }
        T(metaLine, Type.Caption, color = C.OnSurfaceVar)
    }
}

private fun validateOutputs(
    outputs: List<OutputBinding>,
    meta: ComponentMeta,
    validateName: ((String) -> String?)? = null,
): String? {
    if (outputs.none { it.enabled }) return "至少要启用一个输出"
    val seen = mutableSetOf<String>()
    for (binding in outputs) {
        if (!VariableName.isValid(binding.name)) {
            return VariableName.error(binding.name) ?: "变量名「${binding.name}」无效"
        }
        if (!seen.add(binding.name)) return "变量名重复：${binding.name}"
        validateName?.invoke(binding.name)?.let { return it }
    }
    OutputCatalog.validateBindings(meta, outputs).firstOrNull()?.let { return it }
    return null
}

private fun parseParams(item: CommandItem): Map<String, kotlinx.serialization.json.JsonElement> {
    val meta = item.typeId?.let { BuiltInComponents.registry().find(it) } ?: return emptyMap()
    return runCatching { com.flowglass.engine.ParameterCodec.parseComponent(meta, item.parameter) }
        .getOrDefault(emptyMap())
}

private fun typeLabel(type: VariableType): String = when (type) {
    VariableType.INT -> "整数"
    VariableType.BOOLEAN -> "真假"
    VariableType.TEXT -> "文本"
    VariableType.INT_LIST -> "整数列表"
    VariableType.BOOLEAN_LIST -> "真假列表"
    VariableType.TEXT_LIST -> "文本列表"
}

package com.flowglass.demo.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.flowglass.demo.system.trigger.canScheduleExactAlarms
import com.flowglass.engine.ComponentMeta
import com.flowglass.engine.ParameterCodec
import com.kyant.shapes.Capsule
import com.kyant.shapes.RoundedRectangle
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** Raw form input and its error stay together, even when not representable by CommandItem.parameter. */
internal class MultiParameterDraft {
    var fields by mutableStateOf<Map<String, String>?>(null)
    var error by mutableStateOf<String?>(null)
}

private fun Throwable.formError(): String = message?.replace('\n', ' ')?.take(120) ?: "请检查输入"

/**
 * Shared parameter page. Fields are selected from ParamSpec metadata; this file deliberately has
 * no `typeId` branches. The special JSON/string codecs live in ParameterCodec, not here.
 */
@Composable
internal fun ActionParameterEditor(
    section: CommandSection,
    item: CommandItem,
    onParameter: (String) -> Unit,
    onDone: () -> Unit,
    commandTitle: String = "",
    onAuthorization: (Int) -> Unit = {},
    targets: List<String> = emptyList(),
    variables: List<VariableOption> = emptyList(),
    showDone: Boolean = true,
    canConfigureOutputs: Boolean = false,
    onConfigureOutputs: (() -> Unit)? = null,
    onValidity: (Boolean) -> Unit = {},
    multiParameterDraft: MultiParameterDraft? = null,
) {
    val meta = item.typeId?.let { id -> com.flowglass.engine.BuiltInComponents.registry().find(id) }
    if (meta == null || meta.params.isEmpty()) {
        if (showDone) EditorPill("完成", "完成", action = onDone)
        return
    }
    if (section == CommandSection.TRIGGERS) {
        T("触发器参数不支持变量；这里只按固定值匹配。", Type.Caption, color = C.OnSurfaceVar,
            lineHeight = LineHeight.Label, modifier = Modifier.testTag("trigger-parameter-hint"))
    }

    if (meta.params.size > 1) {
        if (item.typeId == "condition.variable") {
            VariableConditionEditor(meta, item, onParameter, variables, onValidity)
        } else if (item.typeId == "action.set_var") {
            SetVariableEditor(meta, item, onParameter, targets, variables, onValidity)
        } else {
            val rawDraft = multiParameterDraft ?: remember(item.id) { MultiParameterDraft() }
            MultiParameterEditor(meta, item, onParameter, onAuthorization, targets,
                if (section == CommandSection.TRIGGERS) emptyList() else variables,
                canConfigureOutputs, onConfigureOutputs, rawDraft)
        }
    } else {
        val spec = meta.params.single()
        var problem by remember(item.id) { mutableStateOf<String?>(null) }
        LaunchedEffect(item.id) {
            problem = ParameterForm.triggerProblem(meta, mapOf(spec.key to item.parameter))
            onValidity(problem != null || ParameterForm.compose(meta, mapOf(spec.key to item.parameter)).isFailure)
        }
        ParamField(
            spec = spec,
            current = item.parameter,
            tag = "item-parameter",
            onValue = { raw ->
                onParameter(raw)
                problem = ParameterForm.triggerProblem(meta, mapOf(spec.key to raw))
                onValidity(problem != null || ParameterForm.compose(meta, mapOf(spec.key to raw)).isFailure)
            },
            targets = targets,
            variables = if (section == CommandSection.TRIGGERS) emptyList() else variables,
            canConfigureOutputs = canConfigureOutputs,
            onConfigureOutputs = onConfigureOutputs,
        )
        problem?.let { T(it, Type.Caption, color = C.Bad) }
        if (spec.hint.isNotBlank()) {
            T(spec.hint, Type.Label, color = C.OnSurfaceVar, lineHeight = LineHeight.BodySm,
                modifier = Modifier.testTag("parameter-help"))
        } else {
            val default = runCatching { ParameterCodec.format(spec, spec.defaultValue) }.getOrDefault("")
            if (default.isNotEmpty()) {
                T("示例：$default", Type.Label, color = C.OnSurfaceVar, lineHeight = LineHeight.BodySm,
                    modifier = Modifier.testTag("parameter-help"))
            }
        }
    }
    if (showDone) EditorPill("完成", "完成", action = onDone)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SetVariableEditor(
    meta: ComponentMeta,
    item: CommandItem,
    onParameter: (String) -> Unit,
    targets: List<String>,
    variables: List<VariableOption>,
    onValidity: (Boolean) -> Unit = {},
) {
    var fields by remember(item.id) {
        mutableStateOf(
            ParameterForm.fields(meta, item.parameter).let { initial ->
                if (variableTypeOfField(initial["type"].orEmpty()) != com.flowglass.engine.VariableType.INT) {
                    initial + ("op" to "set")
                } else initial
            },
        )
    }
    var error by remember(item.id) { mutableStateOf<String?>(null) }

    fun nameProblem(next: Map<String, String>): String? {
        val candidate = next["name"].orEmpty().trim().removeSurrounding("{", "}")
        if (candidate.isEmpty()) return "变量名不能为空"
        com.flowglass.engine.VariableName.error(candidate)?.let { return it }
        // Same-name local shadowing a global is legal; only a name that is neither editable nor
        // already a user variable is occupied.
        val exists = variables.any {
            it.scope != com.flowglass.engine.VariableScope.BUILTIN &&
                it.scope != com.flowglass.engine.VariableScope.OUTPUT && it.name == candidate
        }
        return if (!exists && variables.any { it.name == candidate }) "名字已被占用：$candidate" else null
    }

    fun update(key: String, value: String) {
        val next = fields + (key to value)
        fields = next
        val composed = ParameterForm.compose(meta, next)
            .onSuccess { onParameter(it); error = null }
            .onFailure { error = it.message?.replace('\n', ' ')?.take(120) }
        onValidity(composed.isFailure || nameProblem(next) != null)
    }

    fun selectType(next: com.flowglass.engine.VariableType) {
        val nextFields = fields + ("type" to next.storageKey) +
            if (next == com.flowglass.engine.VariableType.INT) emptyMap() else mapOf("op" to "set")
        fields = nextFields
        val result = ParameterForm.compose(meta, nextFields)
        result
            .onSuccess { onParameter(it); error = null }
            .onFailure { error = it.message?.replace('\n', ' ')?.take(120) }
        onValidity(result.isFailure || nameProblem(nextFields) != null)
    }
    val name = fields["name"].orEmpty().trim().removeSurrounding("{", "}")
    val exists = name.isNotEmpty() && variables.any {
        it.scope != com.flowglass.engine.VariableScope.BUILTIN &&
            it.scope != com.flowglass.engine.VariableScope.OUTPUT && it.name == name
    }
    val scope = when (fields["scope"].orEmpty()) {
        "所有指令", "global" -> "global"
        else -> "local"
    }
    val type = variableTypeOfField(fields["type"].orEmpty())
    LaunchedEffect(item.id) {
        onValidity(ParameterForm.compose(meta, fields).isFailure || nameProblem(fields) != null)
    }
    val nameError = com.flowglass.engine.VariableName.error(name)
        ?: if (!exists && variables.any { it.name == name }) "名字已被占用：$name" else null

    Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
        T("变量名", Type.BodySm, FontWeight.SemiBold)
        ParameterTextField(name, "param-name") { update("name", it) }
        T("只填名字，例如 城市。已有变量直接改名即可；新变量会自动创建。", Type.Caption,
            color = C.OnSurfaceVar, lineHeight = LineHeight.Label)
        nameError?.let { T(it, Type.Caption, color = C.Bad) }
        if (error != null) T("参数无效：$error", Type.Caption, color = C.Bad)

        for (spec in meta.params) {
            if (spec.key == "name") continue
            if (exists && (spec.key == "scope" || spec.key == "retain")) continue
            if (spec.key == "retain" && scope != "local") continue
            if (spec.key == "op" && type != com.flowglass.engine.VariableType.INT) {
                T("操作", Type.BodySm, FontWeight.SemiBold)
                T("设为", Type.BodySm, color = C.OnSurfaceVar)
                continue
            }
            if (spec.key == "type") {
                T("类型", Type.BodySm, FontWeight.SemiBold)
                VariableTypePicker(type, onSelect = { selectType(it) }, tagPrefix = "set-var-type")
                continue
            }
            if (spec.key == "value") {
                T("内容", Type.BodySm, FontWeight.SemiBold)
                VariableTextField(fields[spec.key].orEmpty(), "param-value", variables, multiline = type.isList,
                    onValue = { update(spec.key, it) })
                T(
                    if (type.isList) "列表用英文逗号或换行分隔，也接受 [1,2,3]。" else "支持 {变量}。",
                    Type.Caption, color = C.OnSurfaceVar,
                )
                continue
            }
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                T(ParameterForm.fieldLabel(spec), Type.BodySm, FontWeight.SemiBold)
                ParamField(
                    spec = spec,
                    current = fields[spec.key].orEmpty(),
                    tag = "param-${spec.key}",
                    onValue = { update(spec.key, it) },
                    targets = targets,
                    variables = variables,
                )
                if (spec.hint.isNotBlank()) T(spec.hint, Type.Caption, color = C.OnSurfaceVar, lineHeight = LineHeight.Label)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MultiParameterEditor(
    meta: ComponentMeta,
    item: CommandItem,
    onParameter: (String) -> Unit,
    onAuthorization: (Int) -> Unit,
    targets: List<String> = emptyList(),
    variables: List<VariableOption> = emptyList(),
    canConfigureOutputs: Boolean = false,
    onConfigureOutputs: (() -> Unit)? = null,
    rawDraft: MultiParameterDraft,
) {
    val initialFields = remember(meta, item.parameter) { ParameterForm.fields(meta, item.parameter) }
    val fields = rawDraft.fields ?: initialFields
    LaunchedEffect(item.id) {
        if (rawDraft.fields == null) {
            rawDraft.error = ParameterForm.triggerProblem(meta, initialFields)
                ?: ParameterForm.compose(meta, initialFields).exceptionOrNull()?.formError()
        }
    }

    val edgePreview = if (meta.typeId == "trigger.edge_gesture") {
        rememberEdgeGesturePreviewDispatcher()
    } else {
        null
    }

    fun update(key: String, value: String) {
        val rawNext = (rawDraft.fields ?: initialFields) + (key to value)
        val next = if (meta.typeId == "trigger.edge_gesture") {
            normalizeEdgeGestureDraftFields(rawNext, key)
        } else {
            rawNext
        }
        rawDraft.fields = next
        ParameterForm.compose(meta, next)
            .onSuccess {
                rawDraft.error = ParameterForm.triggerProblem(meta, next)
                onParameter(it)
            }
            .onFailure { rawDraft.error = it.formError() }
        edgePreview?.show(next)
    }

    if (item.typeId == "trigger.time" && !canScheduleExactAlarms(androidx.compose.ui.platform.LocalContext.current)) {
        FlowRow(
            Modifier.fillMaxWidth().clip(RoundedRectangle(Corners.Md)).background(C.Tonal).padding(12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            T("未授予「精确闹钟」权限，触发时间可能有几分钟误差。", Type.Caption, color = C.OnSurfaceVar,
                lineHeight = LineHeight.Label)
            Box(
                Modifier.clip(Capsule()).background(C.Primary).pressable { onAuthorization(SettingsPage.Permissions) }
                    .padding(horizontal = 12.dp, vertical = 7.dp),
            ) { T("去授权", Type.Caption, FontWeight.SemiBold, C.OnPrimary, maxLines = 1) }
        }
    }
    rawDraft.error?.let { T("参数无效：$it", Type.Caption, color = C.Bad) }

    ScreenPickerHelperBar(
        typeId = meta.typeId,
        currentFields = fields,
        onBatchUpdate = { patch ->
            val next = (rawDraft.fields ?: initialFields) + patch
            rawDraft.fields = next
            ParameterForm.compose(meta, next)
                .onSuccess {
                    rawDraft.error = ParameterForm.triggerProblem(meta, next)
                    onParameter(it)
                }
                .onFailure { rawDraft.error = it.formError() }
        },
        onAuthorization = onAuthorization,
    )

    if (edgePreview != null) {
        EdgeGesturePreviewStrip(
            fields = fields,
            dispatcher = edgePreview,
            onAuthorization = onAuthorization,
        )
    }

    val params = visibleParams(meta)
    if (meta.typeId == "trigger.http_request") {
        val byKey = params.associateBy { it.key }
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(20.dp)) {
            TriggerSection("监听", listOfNotNull(byKey["port"], byKey["bind"])) { spec ->
                TriggerParamBlock(spec, fields, targets, variables, canConfigureOutputs,
                    onConfigureOutputs, ::update)
            }
            TriggerSection("请求匹配", listOfNotNull(byKey["method"], byKey["path"])) { spec ->
                TriggerParamBlock(spec, fields, targets, variables, canConfigureOutputs,
                    onConfigureOutputs, ::update)
            }
        }
    } else if (meta.typeId == "trigger.intent_received") {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(20.dp)) {
            TriggerSection("匹配条件", params) { spec ->
                TriggerParamBlock(spec, fields, targets, variables, canConfigureOutputs,
                    onConfigureOutputs, ::update)
            }
        }
    } else {
        params.forEach { spec ->
            val effectiveSpec = if (meta.typeId == "trigger.edge_gesture") {
                edgeSegmentSpecForUi(spec, fields["edge"])
            } else {
                spec
            }
            TriggerParamBlock(effectiveSpec, fields, targets, variables, canConfigureOutputs,
                onConfigureOutputs, ::update)
        }
    }
    if (meta.kind == com.flowglass.engine.ComponentKind.TRIGGER &&
        meta.params.any { it.key == "matchMode" }
    ) {
        TriggerMatchPreview(meta, fields)
    }
}

private fun visibleParams(meta: ComponentMeta): List<com.flowglass.engine.ParamSpec> =
    if (meta.kind == com.flowglass.engine.ComponentKind.TRIGGER &&
        meta.typeId in setOf("trigger.intent_received", "trigger.http_request")
    ) {
        // Token is legacy-only for these two open entries; it must not render a subtitle or box.
        meta.params.filterNot { it.key == "token" }
    } else {
        meta.params
    }

@Composable
private fun TriggerSection(
    title: String,
    params: List<com.flowglass.engine.ParamSpec>,
    content: @Composable (com.flowglass.engine.ParamSpec) -> Unit,
) {
    if (params.isEmpty()) return
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (title.isNotBlank()) {
            T(title, Type.Caption, FontWeight.SemiBold, color = C.OnSurfaceVar)
        }
        params.forEach { content(it) }
    }
}

@Composable
private fun TriggerParamBlock(
    spec: com.flowglass.engine.ParamSpec,
    fields: Map<String, String>,
    targets: List<String>,
    variables: List<VariableOption>,
    canConfigureOutputs: Boolean,
    onConfigureOutputs: (() -> Unit)?,
    update: (String, String) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        T(ParameterForm.fieldLabel(spec), Type.BodySm, FontWeight.SemiBold)
        ParamField(
            spec = spec,
            current = fields[spec.key].orEmpty(),
            tag = "param-${spec.key}",
            onValue = { update(spec.key, it) },
            targets = targets,
            variables = variables,
            canConfigureOutputs = canConfigureOutputs,
            onConfigureOutputs = onConfigureOutputs,
        )
        if (spec.hint.isNotBlank()) {
            T(spec.hint, Type.Caption, color = C.OnSurfaceVar, lineHeight = LineHeight.Label)
        }
    }
}

@Composable
private fun TriggerMatchPreview(meta: ComponentMeta, fields: Map<String, String>) {
    var sample by remember(meta.typeId) { mutableStateOf("") }
    val keys = when {
        meta.params.any { it.key == "title" } -> listOf("title", "text", "subtext")
        meta.params.any { it.key == "keyword" } -> listOf("keyword")
        meta.params.any { it.key == "ssid" } -> listOf("ssid")
        meta.params.any { it.key == "name" } -> listOf("name")
        else -> emptyList()
    }
    if (keys.isEmpty()) return
    val mode = fields["matchMode"].orEmpty()
    val regex = mode == "regex" || mode == "正则表达式"
    val exact = mode == "exact" || mode == "精确"
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        T("测试匹配（本地预览）", Type.BodySm, FontWeight.SemiBold)
        T("粘贴一段示例文本；只在本页计算，不读取真实通知、短信或设备名称。", Type.Caption,
            color = C.OnSurfaceVar, lineHeight = LineHeight.Label)
        ParameterTextField(sample, "trigger-match-sample") { sample = it }
        val rows = keys.mapNotNull { key ->
            val pattern = fields[key].orEmpty().trim()
            if (pattern.isEmpty()) null else {
                val hit = runCatching {
                    when {
                        regex -> Regex(pattern, RegexOption.IGNORE_CASE).containsMatchIn(sample)
                        exact -> sample.equals(pattern, ignoreCase = true)
                        else -> sample.contains(pattern, ignoreCase = true)
                    }
                }.getOrDefault(false)
                val label = meta.params.firstOrNull { it.key == key }?.label ?: key
                "$label：${if (hit) "命中" else "未命中"}"
            }
        }
        T(if (rows.isEmpty()) "先填写一个关键字再测试。" else rows.joinToString(" · "), Type.Caption,
            color = if (rows.any { it.endsWith("：命中") }) C.Primary else C.OnSurfaceVar,
            lineHeight = LineHeight.Label)
    }
}

@Composable
internal fun ParameterTextField(value: String, tag: String, onValue: (String) -> Unit) {
    if (AppStyle.current == UiStyle.MIUIX) {
        // Native Miuix field: field surface, 16dp radius and the shared focus border.
        MiuixTextField(value, onValue, Modifier.fillMaxWidth().testTag(tag).imeAutoScroll())
        return
    }
    BasicTextField(value, onValue,
        Modifier.fillMaxWidth().heightIn(min = 64.dp).testTag(tag).imeAutoScroll()
            .clip(RoundedRectangle(Corners.Md)).background(C.Card).insetWell().padding(16.dp),
        textStyle = TextStyle(color = C.OnSurface, fontSize = Type.Field, lineHeight = LineHeight.Field),
        cursorBrush = SolidColor(C.Primary))
}

@Composable
internal fun PercentSlider(value: Float, tag: String = "parameter-percent-slider", onValueChange: (Float) -> Unit) {
    com.flowglass.demo.liquid.LiquidSlider(
        value = value,
        onValueChange = onValueChange,
        valueRange = 0f..100f,
        backdrop = LocalGlassBackdrop.current,
        tag = tag,
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ScreenPickerHelperBar(
    typeId: String,
    currentFields: Map<String, String>,
    onBatchUpdate: (Map<String, String>) -> Unit,
    onAuthorization: (Int) -> Unit,
) {
    val label = when (typeId) {
        "action.tap" -> "屏幕取点"
        "action.swipe" -> "录制滑动轨迹"
        "action.click_node", "action.read_node_text", "condition.screen_node_text" -> "屏幕拾取控件"
        "condition.screen_color_match", "action.find_color" -> "截屏吸管取色"
        "action.start_activity" -> "捕获当前页面"
        else -> return
    }
    val needsA11y = typeId in setOf(
        "action.click_node",
        "action.read_node_text",
        "condition.screen_node_text",
        "action.start_activity",
    )
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var status by remember(typeId) { mutableStateOf<String?>(null) }

    Column(
        Modifier.fillMaxWidth().clip(RoundedRectangle(Corners.Md)).background(C.Tonal).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            EditorPill(label, label) {
                if (!android.provider.Settings.canDrawOverlays(context)) {
                    status = "需要「悬浮窗」权限才能在其他界面上拾取"
                    return@EditorPill
                }
                if (needsA11y && com.flowglass.demo.system.FlowAccessibilityService.instance == null) {
                    status = "需要启用「无障碍服务」才能读取屏幕控件或当前页面"
                    return@EditorPill
                }
                status = null
                scope.launch {
                    when (typeId) {
                        "action.tap" -> {
                            val picked = com.flowglass.demo.system.exec.ScreenPickerOverlay.pickPoint(context)
                            if (picked != null) {
                                onBatchUpdate(mapOf("x" to picked.xText, "y" to picked.yText))
                                status = "已填入坐标 (${picked.xText}, ${picked.yText})"
                            }
                        }
                        "action.swipe" -> {
                            val picked = com.flowglass.demo.system.exec.ScreenPickerOverlay.pickSwipe(context)
                            if (picked != null) {
                                onBatchUpdate(
                                    mapOf(
                                        "startX" to picked.startX,
                                        "startY" to picked.startY,
                                        "endX" to picked.endX,
                                        "endY" to picked.endY,
                                        "duration" to "${picked.durationMs} 毫秒",
                                    ),
                                )
                                status = "已填入录制滑动轨迹（${picked.durationMs}ms）"
                            }
                        }
                        "action.click_node", "action.read_node_text" -> {
                            val node = com.flowglass.demo.system.exec.ScreenPickerOverlay.pickNode(context)
                            if (node != null) {
                                val (by, query) = when {
                                    node.viewId.isNotEmpty() -> "view_id" to node.viewId
                                    node.text.isNotEmpty() -> "text" to node.text
                                    node.contentDesc.isNotEmpty() -> "desc" to node.contentDesc
                                    else -> "text" to ""
                                }
                                if (query.isNotEmpty()) {
                                    onBatchUpdate(mapOf("by" to by, "query" to query))
                                    status = "已填入控件（$by：$query）"
                                } else {
                                    status = "所选控件无文本或资源 ID，请重新选择"
                                }
                            }
                        }
                        "condition.screen_node_text" -> {
                            val node = com.flowglass.demo.system.exec.ScreenPickerOverlay.pickNode(context)
                            if (node != null) {
                                onBatchUpdate(
                                    mapOf(
                                        "package" to node.packageName,
                                        "text" to node.text.ifEmpty { node.contentDesc },
                                        "viewId" to node.viewId,
                                    ),
                                )
                                status = "已填入控件特征"
                            }
                        }
                        "condition.screen_color_match" -> {
                            val picked = com.flowglass.demo.system.exec.ScreenPickerOverlay.pickColorPoint(context)
                            if (picked != null) {
                                val existing = currentFields["points"].orEmpty().trim()
                                val combined = if (existing.isEmpty()) picked.pointSpec else "$existing\n${picked.pointSpec}"
                                onBatchUpdate(mapOf("points" to combined))
                                status = "已追加取色点：${picked.pointSpec}"
                            }
                        }
                        "action.find_color" -> {
                            val picked = com.flowglass.demo.system.exec.ScreenPickerOverlay.pickColorPoint(context)
                            if (picked != null) {
                                onBatchUpdate(mapOf("color" to picked.hex))
                                status = "已填入颜色：${picked.hex}"
                            }
                        }
                        "action.start_activity" -> {
                            val snap = com.flowglass.demo.system.exec.ScreenPickerOverlay.pickActivity(context)
                            if (snap != null) {
                                onBatchUpdate(mapOf("package" to snap.first, "activity" to snap.second))
                                status = "已捕获：${snap.first}${if (snap.second.isNotEmpty()) "/${snap.second}" else ""}"
                            }
                        }
                    }
                }
            }
            if (status?.contains("权限") == true || status?.contains("无障碍") == true) {
                EditorPill("去授权", "去权限设置") { onAuthorization(SettingsPage.Permissions) }
            }
        }
        status?.let { T(it, Type.Caption, color = C.OnSurfaceVar) }
    }
}


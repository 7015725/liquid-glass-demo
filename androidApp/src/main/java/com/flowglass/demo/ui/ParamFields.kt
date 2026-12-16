package com.flowglass.demo.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import android.location.Location
import com.flowglass.engine.ParamEditor
import com.flowglass.engine.ParamSource
import com.flowglass.engine.ParamSpec
import com.flowglass.engine.ParameterCodec
import com.flowglass.engine.methodhook.AppMethodCall
import com.flowglass.engine.methodhook.MethodExtraction
import com.flowglass.engine.methodhook.MethodExtractionSource
import com.flowglass.engine.methodhook.MethodHookNames
import com.flowglass.engine.methodhook.MethodHookVariables
import com.flowglass.demo.system.KeyCodeNames
import com.flowglass.engine.resolvedEditor
import com.kyant.shapes.Capsule
import com.kyant.shapes.RoundedRectangle
import java.security.SecureRandom
import kotlin.math.roundToInt

private val weekdayLabels = listOf("周一", "周二", "周三", "周四", "周五", "周六", "周日")

/**
 * One parameter field. The field only receives a [ParamSpec]; it never branches on a component
 * type id, so a newly registered component gets the right control from its metadata alone.
 */
@Composable
internal fun ParamField(
    spec: ParamSpec,
    current: String,
    tag: String,
    onValue: (String) -> Unit,
    targets: List<String> = emptyList(),
    variables: List<VariableOption> = emptyList(),
    canConfigureOutputs: Boolean = false,
    onConfigureOutputs: (() -> Unit)? = null,
) {
    when (spec.source) {
        ParamSource.PAIRED_BLUETOOTH -> BluetoothNameField(current, tag, onValue)
        ParamSource.WIFI_NETWORKS -> WifiNameField(current, tag, onValue)
        else -> when (spec.resolvedEditor()) {
            ParamEditor.SEGMENTED -> SegmentedField(spec, current, onValue)
            ParamEditor.SLIDER -> PercentageField(current, onValue)
            ParamEditor.WEEKDAYS -> WeekdayField(current, onValue)
            ParamEditor.APPLICATION -> ApplicationParameterPicker(
                current = current,
                spec = spec,
                stateKey = tag,
                onParameter = onValue,
            )
            ParamEditor.RULE -> RuleField(targets, current, tag, onValue)
            ParamEditor.LOCATION -> LocationField(current, tag, onValue)
            ParamEditor.MULTILINE -> VariableTextField(current, tag, variables, multiline = true, onValue,
                canConfigureOutputs, onConfigureOutputs)
            // Script actions render their own full page; other CODE parameters keep a usable
            // multi-line fallback here.
            ParamEditor.CODE -> VariableTextField(current, tag, variables, multiline = true, onValue,
                canConfigureOutputs, onConfigureOutputs)
            ParamEditor.TEXT -> VariableTextField(current, tag, variables, multiline = false, onValue,
                canConfigureOutputs, onConfigureOutputs)
            ParamEditor.TOKEN -> TokenField(current, tag, onValue)
            ParamEditor.APP_METHOD_EXTRACTIONS -> ExtractionEditorField(current, tag, onValue, variables)
            ParamEditor.STEPPER -> StepperField(spec, current, tag, onValue)
            ParamEditor.KEYCODE -> KeyCodeField(current, tag, onValue)
            ParamEditor.TIME -> TimeField(current, tag, onValue)
            ParamEditor.TIME_RANGE -> TimeRangeField(current, onValue)
            ParamEditor.INT_RANGE -> IntegerRangeField(spec, current, tag, onValue)
            ParamEditor.DURATION -> DurationField(current, tag, onValue)
            ParamEditor.QUICK_PANEL -> QuickPanelField(current, tag, onValue)
            ParamEditor.AUTO -> ParameterTextField(current, tag, onValue)
        }
    }
}

@Composable
private fun TokenField(current: String, tag: String, onValue: (String) -> Unit) {
    var revealed by rememberSaveable(tag) { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    val context = LocalContext.current
    val clipboard = remember(context) {
        context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 64.dp)
                .clip(RoundedRectangle(Corners.Md)).background(C.Card)
                .padding(start = 16.dp, end = 12.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (revealed || current.isBlank()) {
                if (AppStyle.current == UiStyle.MIUIX) {
                    // The row already paints the card, so the field stays transparent.
                    MiuixTextField(
                        current,
                        { next -> onValue(next); message = null },
                        Modifier.weight(1f).testTag(tag).imeAutoScroll(),
                        containerColor = androidx.compose.ui.graphics.Color.Transparent,
                        insideMargin = androidx.compose.ui.unit.DpSize(0.dp, 12.dp),
                    )
                } else {
                    BasicTextField(
                        current,
                        { next -> onValue(next); message = null },
                        Modifier.weight(1f).testTag(tag).imeAutoScroll().padding(vertical = 12.dp),
                        textStyle = TextStyle(color = C.OnSurface, fontSize = Type.Field, lineHeight = LineHeight.Field),
                        cursorBrush = SolidColor(C.Primary),
                    )
                }
            } else {
                T(
                    "•".repeat(current.length.coerceIn(8, 32)),
                    Type.Field,
                    color = C.OnSurface,
                    modifier = Modifier.weight(1f).testTag(tag),
                )
            }
            T(if (current.isBlank()) "未设置" else "${current.length} 字符", Type.Caption, color = C.Muted)
        }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            EditorPill(if (revealed) "隐藏" else "显示", "显示令牌") { revealed = !revealed }
            EditorPill("生成", "生成令牌") {
                val bytes = ByteArray(24)
                SecureRandom().nextBytes(bytes)
                val token = bytes.joinToString("") { "%02x".format(it.toInt() and 0xff) }
                revealed = true
                message = "已生成 48 字符令牌"
                onValue(token)
            }
            EditorPill("复制", "复制令牌") {
                if (current.isBlank()) {
                    message = "先填写或生成令牌"
                } else {
                    clipboard.setPrimaryClip(
                        android.content.ClipData.newPlainText("Flowglass token", current),
                    )
                    message = "令牌已复制到剪贴板"
                }
            }
            EditorPill("清空", "清空令牌（开放入口）") {
                revealed = false
                message = "已清空：入口不再校验令牌"
                onValue("")
            }
        }
        if (current.isBlank()) {
            T("当前完全开放：任何应用或请求都能触发。", Type.Caption, color = C.Bad, lineHeight = LineHeight.Label)
        }
        message?.let { T(it, Type.Caption, color = C.OnSurfaceVar) }
    }
}

@Composable
private fun ExtractionEditorField(
    current: String,
    tag: String,
    onValue: (String) -> Unit,
    variables: List<VariableOption>,
) {
    var expanded by rememberSaveable(tag) { mutableStateOf(false) }
    var rows by remember(current) {
        mutableStateOf(
            runCatching { AppMethodCall.decodeExtractions(current) }.getOrDefault(emptyList()),
        )
    }
    fun publish(next: List<MethodExtraction>) {
        rows = next
        onValue(AppMethodCall.encodeExtractions(next))
    }
    EditorPill(
        if (expanded) "收起提取数据" else "配置提取数据（${rows.size}）",
        "提取数据",
    ) { expanded = !expanded }
    if (!expanded) {
        T("默认不提取；点上面的按钮可把参数或返回值复制到 {变量名}。", Type.Caption, color = C.OnSurfaceVar)
    } else {
        rows.forEachIndexed { index, row ->
            Column(
                Modifier.fillMaxWidth().clip(RoundedRectangle(Corners.Md)).background(C.Card)
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                T("提取项 ${index + 1}", Type.Label, FontWeight.SemiBold)
                T("变量名（规则里写 {变量名}）", Type.Caption, color = C.OnSurfaceVar)
                ParameterTextField(row.name, "$tag-$index-name") { value ->
                    publish(rows.toMutableList().also {
                        it[index] = it[index].copy(name = value)
                    })
                }
                T("来源", Type.Caption, color = C.OnSurfaceVar)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    EditorPill(
                        if (row.source == MethodExtractionSource.ARGUMENT) "第 N 个参数" else "返回值",
                        "来源",
                    ) {
                        publish(rows.toMutableList().also {
                            it[index] = it[index].copy(
                                source = if (it[index].source == MethodExtractionSource.ARGUMENT) {
                                    MethodExtractionSource.RESULT
                                } else {
                                    MethodExtractionSource.ARGUMENT
                                },
                                argIndex = if (it[index].source == MethodExtractionSource.ARGUMENT) {
                                    it[index].argIndex
                                } else {
                                    null
                                },
                            )
                        })
                    }
                }
                if (row.source == MethodExtractionSource.ARGUMENT) {
                    T("参数序号（从 0 开始）", Type.Caption, color = C.OnSurfaceVar)
                    ParameterTextField((row.argIndex ?: 0).toString(), "$tag-$index-arg") { value ->
                        publish(rows.toMutableList().also {
                            it[index] = it[index].copy(argIndex = value.toIntOrNull())
                        })
                    }
                }
                T("字段路径（可选，用点分字段名）", Type.Caption, color = C.OnSurfaceVar)
                ParameterTextField(row.path, "$tag-$index-path") { value ->
                    publish(rows.toMutableList().also {
                        it[index] = it[index].copy(path = value)
                    })
                }
                val normalized = MethodHookNames.normalizeExtractionName(row.name)
                val error = when {
                    normalized.isBlank() -> "请填写变量名"
                    !MethodHookNames.isValidExtractionName(normalized) ->
                        "变量名只能用中文、字母、数字、_ 或 -"
                    normalized in MethodHookVariables.reserved -> "不能使用内置变量名"
                    variables.any { it.name == normalized && it.note.startsWith("应用方法调用") } ->
                        "变量名已被其他提取项使用"
                    else -> null
                }
                error?.let { T(it, Type.Caption, color = C.Bad) }
                EditorPill("删除提取项", "删除", danger = true) {
                    publish(rows.toMutableList().also { it.removeAt(index) })
                }
            }
        }
        EditorAddButton("添加提取项", "添加提取项") {
            publish(rows + MethodExtraction(name = "", source = MethodExtractionSource.ARGUMENT, argIndex = 0))
        }
    }
}

@Composable
private fun SegmentedField(spec: ParamSpec, current: String, onValue: (String) -> Unit) {
    val labels = spec.options.map { it.label }
    if (labels.isEmpty()) {
        ParameterTextField(current, "item-parameter", onValue)
        return
    }
    val selected = spec.options.indexOfFirst {
        it.value == current || it.label == current || current in it.aliases
    }.coerceAtLeast(0)
    FilterChips(labels, selected, onSelect = { index -> onValue(spec.options[index].label) })
}

@Composable
private fun PercentageField(current: String, onValue: (String) -> Unit) {
    val percent = current.trim().removeSuffix("%").trim().toIntOrNull()?.takeIf { it in 0..100 }
    T(percent?.let { "$it%" } ?: current.ifBlank { "未设置百分比" }, Type.Title, FontWeight.SemiBold, tabular = true)
    PercentSlider((percent ?: 0).toFloat()) { onValue("${it.roundToInt().coerceIn(0, 100)}%") }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WeekdayField(current: String, onValue: (String) -> Unit) {
    val selected = runCatching { ParameterCodec.weekdays(current) }
        .getOrElse { "1,2,3,4,5,6,7" }
        .split(',').mapNotNull { it.toIntOrNull() }.toSet()
    FlowRow(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        listOf("每天" to "1,2,3,4,5,6,7", "工作日" to "1,2,3,4,5", "周末" to "6,7").forEach { (label, days) ->
            val selectedDays = days.split(',').mapNotNull { it.toIntOrNull() }.toSet()
            val on = selected == selectedDays
            Box(
                Modifier.height(34.dp).clip(Capsule())
                    .background(if (on) C.PrimarySoft else C.Card)
                    .pressable(0.94f) { onValue(ParameterCodec.weekdayLabel(selectedDays.sorted().joinToString(","))) }
                    .padding(horizontal = 12.dp),
                contentAlignment = Alignment.Center,
            ) { T(label, Type.Caption, color = if (on) C.Primary else C.OnSurfaceVar) }
        }
    }
    FlowRow(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        weekdayLabels.forEachIndexed { index, label ->
            val day = index + 1
            val on = day in selected
            Box(
                Modifier.height(44.dp).widthIn(min = 40.dp).clip(Capsule())
                    .background(if (on) C.Primary else C.Tonal)
                    .pressable(0.94f) {
                        val next = if (on) selected - day else selected + day
                        if (next.isNotEmpty()) onValue(ParameterCodec.weekdayLabel(next.sorted().joinToString(",")))
                    },
                contentAlignment = Alignment.Center,
            ) {
                T(label.takeLast(1), Type.Label, FontWeight.SemiBold,
                    if (on) C.OnPrimary else C.OnSurfaceVar, maxLines = 1)
            }
        }
    }
}

@Composable
private fun NumberTextField(value: String, tag: String, onValue: (String) -> Unit) {
    if (AppStyle.current == UiStyle.MIUIX) {
        MiuixTextField(
            value,
            onValue,
            Modifier.fillMaxWidth().testTag(tag).imeAutoScroll(),
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        )
        return
    }
    BasicTextField(value, onValue,
        Modifier.fillMaxWidth().heightIn(min = 64.dp).testTag(tag).imeAutoScroll()
            .clip(RoundedRectangle(Corners.Md)).background(C.Card).padding(16.dp),
        textStyle = TextStyle(color = C.OnSurface, fontSize = Type.Field, lineHeight = LineHeight.Field),
        cursorBrush = SolidColor(C.Primary),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
}

@Composable
private fun RuleField(targets: List<String>, current: String, tag: String, onValue: (String) -> Unit) {
    var query by rememberSaveable(tag) { mutableStateOf("") }
    ParameterTextField(query, "$tag-search", { query = it })
    T("点选后保存指令名称；返回不会清空原选择。", Type.Caption, color = C.OnSurfaceVar)
    if (current.isNotBlank() && targets.none { it == current }) {
        T("当前目标「$current」已不存在，重新选一个", Type.Caption, color = C.Bad)
    }
    val filtered = targets.filter { it.contains(query.trim(), ignoreCase = true) }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        filtered.take(12).forEach { name ->
            Row(
                Modifier.fillMaxWidth().clip(RoundedRectangle(Corners.Md))
                    .background(if (name == current) C.PrimarySoft else C.Card)
                    .editorAction("选择目标：$name") { onValue(name) }
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                T(name, Type.BodySm, color = if (name == current) C.Primary else C.OnSurface,
                    modifier = Modifier.weight(1f))
                if (name == current) T("已选", Type.Caption, color = C.Primary)
            }
        }
        if (filtered.isEmpty()) T("没有匹配的指令", Type.Caption, color = C.Muted)
    }
}

@Composable
private fun QuickPanelField(current: String, tag: String, onValue: (String) -> Unit) {
    val context = LocalContext.current
    val presets = remember(context) {
        com.flowglass.demo.system.quickpanel.QuickPanelStore.load(context)
    }
    val selectedId = com.flowglass.demo.system.quickpanel.QuickPanelStore.extractPanelId(current)
    T("点选要打开的快捷面板预设；留空默认打开第一个预设。", Type.Caption, color = C.OnSurfaceVar)
    if (selectedId.isNotEmpty() && presets.none { it.id == selectedId }) {
        T("当前选中的快捷面板已删除，请重新选择", Type.Caption, color = C.Bad)
    }
    Column(
        Modifier.fillMaxWidth().testTag(tag),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        val defaultSelected = selectedId.isEmpty()
        Row(
            Modifier
                .fillMaxWidth()
                .clip(RoundedRectangle(Corners.Md))
                .background(if (defaultSelected) C.PrimarySoft else C.Card)
                .editorAction("跟随第一个预设") { onValue("") }
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                T(
                    "跟随第一个预设（默认）",
                    Type.BodySm,
                    color = if (defaultSelected) C.Primary else C.OnSurface,
                )
                T("自动打开列表中的第一个快捷面板", Type.Caption, color = C.OnSurfaceVar)
            }
            if (defaultSelected) T("已选", Type.Caption, color = C.Primary)
        }
        presets.forEach { preset ->
            val picked = preset.id == selectedId
            Row(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedRectangle(Corners.Md))
                    .background(if (picked) C.PrimarySoft else C.Card)
                    .editorAction("选择快捷面板：${preset.name}") { onValue(preset.id) }
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                CommandGlyph(
                    iconId = preset.iconId,
                    fallback = com.flowglass.demo.system.quickpanel.resolveQuickPanelIc(preset.fallbackIc, Ic.Grid),
                    color = if (picked) C.Primary else C.OnSurfaceVar,
                    size = 20.dp,
                )
                Column(Modifier.weight(1f)) {
                    T(
                        preset.name,
                        Type.BodySm,
                        color = if (picked) C.Primary else C.OnSurface,
                    )
                    T(
                        "${preset.grid.label} · 已绑 ${preset.boundCount()}/${preset.grid.capacity} 项 · ${preset.position.summaryLabel()}",
                        Type.Caption,
                        color = C.OnSurfaceVar,
                    )
                }
                if (picked) T("已选", Type.Caption, color = C.Primary)
            }
        }
        if (presets.isEmpty()) {
            T(
                "还没有快捷面板预设，请先前往「设置 → 功能设置 → 快捷面板」创建。",
                Type.Caption,
                color = C.Muted,
            )
        }
    }
}

@Composable
private fun LocationField(current: String, tag: String, onValue: (String) -> Unit) {
    val context = LocalContext.current
    var message by remember { mutableStateOf<String?>(null) }
    var staleLocation by remember { mutableStateOf<Location?>(null) }
    ParameterTextField(current, tag, onValue)
    EditorPill("填入当前位置", "填入当前位置") {
        currentLocation(context) { result ->
            when (result) {
                is LocationFillResult.Current -> {
                    staleLocation = null
                    val text = "${result.location.latitude},${result.location.longitude}"
                    message = if (result.fromCache) "已填入缓存中的当前位置：$text"
                    else "已填入当前位置：$text"
                    onValue(text)
                }
                is LocationFillResult.StaleCache -> {
                    staleLocation = result.location
                    message = "未能获取新定位。上次位置采样于 ${locationSampleLabel(result.sampledAtMillis)}" +
                        "（${result.ageMillis / 60_000} 分钟前）；如仍要使用，请单独确认。"
                }
                LocationFillResult.Unavailable -> {
                    staleLocation = null
                    message = "无法读取当前位置，请检查定位权限和定位开关"
                }
            }
        }
    }
    message?.let { T(it, Type.Caption, color = C.OnSurfaceVar, lineHeight = LineHeight.Label) }
    staleLocation?.let { cached ->
        EditorPill("使用上次位置（${locationSampleLabel(cached.time)}）", "使用上次位置") {
            val text = "${cached.latitude},${cached.longitude}"
            message = "已填入上次位置：$text（采样于 ${locationSampleLabel(cached.time)}）"
            staleLocation = null
            onValue(text)
        }
    }
}

@Composable
private fun KeyCodeField(current: String, tag: String, onValue: (String) -> Unit) {
    val code = current.trim().toIntOrNull()
    var open by rememberSaveable(tag) { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        T(code?.let { "${KeyCodeNames.label(it)}（$it）" } ?: "未设置按键", Type.CardTitle, FontWeight.SemiBold)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            EditorPill("选择常用按键", "选择按键") { open = true }
            EditorPill("清空", "清空按键") { onValue("") }
        }
        T(
            "也可以直接填 Android 键码（1–1023）；用 adb shell getevent -l 可查未知键。",
            Type.Caption,
            color = C.OnSurfaceVar,
        )
        NumberTextField(current, tag) { onValue(it.filter(Char::isDigit).take(4)) }
    }
    if (!open) return
    Dialog(
        onDismissRequest = { open = false },
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Column(
            Modifier.fillMaxWidth().padding(24.dp).clip(RoundedRectangle(Corners.Md))
                .background(C.Card).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            T("选择按键", Type.CardTitle, FontWeight.SemiBold)
            FilterChips(
                items = KeyCodeNames.picker.map { "${it.second} ${it.first}" },
                selected = KeyCodeNames.picker.indexOfFirst { it.first == code },
                onSelect = { index ->
                    onValue(KeyCodeNames.picker[index].first.toString())
                    open = false
                },
            )
            EditorPill("取消", "取消按键选择") { open = false }
        }
    }
}

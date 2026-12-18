package com.flowglass.demo.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.flowglass.engine.ParamSpec
import com.flowglass.engine.ParamType
import com.flowglass.engine.ParameterCodec
import com.flowglass.engine.VariableScope
import com.kyant.shapes.Capsule
import com.kyant.shapes.RoundedRectangle
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.distinctUntilChanged

private val durationUnits = listOf("毫秒", "秒", "分钟")
private val durationPresets = listOf("1 秒", "5 秒", "30 秒", "1 分钟")
private val durationSpec = ParamSpec("duration", "时长", ParamType.DURATION)

internal val VariableOption.referenceName: String
    get() = when (scope) {
        VariableScope.ENV -> "env.$name"
        VariableScope.LOCAL -> "rule.$name"
        VariableScope.GLOBAL -> "global.$name"
        VariableScope.BUILTIN, VariableScope.OUTPUT -> name
    }

internal fun VariableOption.templateReference(): String = "{$referenceName}"

@Composable
internal fun VariableTextField(
    value: String,
    tag: String,
    variables: List<VariableOption>,
    multiline: Boolean,
    onValue: (String) -> Unit,
    canConfigureOutputs: Boolean = false,
    onConfigureOutputs: (() -> Unit)? = null,
) {
    var field by remember(tag) { mutableStateOf(TextFieldValue(value)) }
    var menu by remember { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(value) {
        if (field.text != value) field = field.copy(text = value, selection = TextRange(value.length))
    }
    // The Miuix branch needs the caret to insert a variable at the cursor position.
    val miuixState = androidx.compose.foundation.text.input.rememberTextFieldState(value)
    LaunchedEffect(value) {
        if (miuixState.text.toString() != value) miuixState.setTextAndPlaceCursorAtEnd(value)
    }
    LaunchedEffect(miuixState) {
        snapshotFlow { miuixState.text.toString() }.collect { next ->
            if (next != value) onValue(next)
        }
    }
    Row(
        Modifier.fillMaxWidth().heightIn(min = if (multiline) 120.dp else 64.dp)
            .clip(RoundedRectangle(Corners.Md)).background(C.Card)
            .padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = if (multiline) Alignment.Top else Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (AppStyle.current.usesFlatControls) {
            ThemedTextField(
                miuixState,
                Modifier.weight(1f).testTag(tag).imeAutoScroll().focusRequester(focus),
                singleLine = !multiline,
                minLines = if (multiline) 4 else 1,
                containerColor = Color.Transparent,
                insideMargin = androidx.compose.ui.unit.DpSize(4.dp, if (multiline) 8.dp else 12.dp),
            )
        } else {
            BasicTextField(
                field,
                { next -> field = next; onValue(next.text) },
                Modifier.weight(1f).testTag(tag).imeAutoScroll().focusRequester(focus)
                    .padding(vertical = if (multiline) 0.dp else 12.dp)
                    .heightIn(min = if (multiline) 104.dp else 24.dp),
                textStyle = TextStyle(color = C.OnSurface, fontSize = Type.Field, lineHeight = LineHeight.Field),
                cursorBrush = SolidColor(C.Primary),
            )
        }
        if (variables.isNotEmpty()) {
            Box(
                Modifier.size(44.dp).clip(RoundedRectangle(Corners.Md)).background(C.Tonal)
                    .testTag("$tag-insert-variable")
                    .editorAction("插入变量") {
                        // The caret is only meaningful after the field owns focus.
                        focus.requestFocus()
                        menu = true
                    },
                contentAlignment = Alignment.Center,
            ) {
                LineIcon(Ic.Variable, C.Primary, 20.dp)
            }
        }
        if (canConfigureOutputs && onConfigureOutputs != null) {
            Box(
                Modifier.size(44.dp).clip(RoundedRectangle(Corners.Md)).background(C.Tonal)
                    .testTag("$tag-configure-outputs")
                    .editorAction("配置输出变量", onConfigureOutputs),
                contentAlignment = Alignment.Center,
            ) {
                LineIcon(Ic.ArrowRight, C.Primary, 20.dp)
            }
        }
    }
    VariableListDialog(show = menu, variables, onDismiss = { menu = false }) { option ->
        val snippet = option.templateReference()
        if (AppStyle.current.usesFlatControls) {
            val text = miuixState.text
            val start = miuixState.selection.min.coerceIn(0, text.length)
            val end = miuixState.selection.max.coerceIn(start, text.length)
            miuixState.edit {
                replace(start, end, snippet)
                selection = TextRange(start + snippet.length)
            }
        } else {
            val start = field.selection.min.coerceIn(0, field.text.length)
            val end = field.selection.max.coerceIn(start, field.text.length)
            val next = field.text.substring(0, start) + snippet + field.text.substring(end)
            field = TextFieldValue(next, TextRange(start + snippet.length))
            onValue(next)
        }
        menu = false
    }
}

@Composable
internal fun VariableListDialog(show: Boolean, variables: List<VariableOption>, onDismiss: () -> Unit, onPick: (VariableOption) -> Unit) {
    AppDialog(show = show, onDismissRequest = onDismiss) {
        BoxWithConstraints(
            Modifier.fillMaxWidth().imePadding().padding(horizontal = 24.dp, vertical = 16.dp),
            contentAlignment = Alignment.Center,
        ) {
            val groups = remember(variables) {
                VariableScope.values().map { scope ->
                    scope to variables.filter { it.scope == scope }
                }.filter { it.second.isNotEmpty() }
            }
            var selectedScope by remember(show) { mutableStateOf<VariableScope?>(null) }
            val activeScope = selectedScope?.takeIf { scope -> groups.any { it.first == scope } }
                ?: groups.firstOrNull()?.first
            val activeRows = groups.firstOrNull { it.first == activeScope }?.second.orEmpty()
            val maxListHeight = if (maxHeight.value == Float.POSITIVE_INFINITY) {
                380.dp
            } else {
                (maxHeight - 164.dp).coerceIn(180.dp, 380.dp)
            }
            Column(
                Modifier.fillMaxWidth().clip(RoundedRectangle(Corners.Md)).background(C.Card).padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                T("插入变量", Type.CardTitle, FontWeight.SemiBold)
                if (groups.isEmpty()) {
                    T(
                        "没有可插入的变量",
                        Type.BodySm,
                        color = C.Muted,
                        modifier = Modifier.padding(vertical = 12.dp),
                    )
                } else {
                    VariableScopeTabs(
                        scopes = groups.map { it.first },
                        selected = activeScope,
                        onSelect = { selectedScope = it },
                    )
                    LazyColumn(
                        Modifier.fillMaxWidth().heightIn(max = maxListHeight).testTag("variable-list"),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(activeRows, key = { "${it.scope}-${it.ownerId}-${it.ownerItemId}-${it.name}" }) { option ->
                            Column(
                                Modifier.fillMaxWidth().clip(RoundedRectangle(Corners.Md)).background(C.Tonal)
                                    .pressable { onPick(option) }.padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(3.dp),
                            ) {
                                T(option.templateReference(), Type.Label, FontWeight.SemiBold)
                                val detail = buildString {
                                    append(VariableCatalog.typeLabel(option.type))
                                    if (option.ownerTitle.isNotBlank()) append(" · ${option.ownerTitle}")
                                }
                                T(detail, Type.Caption, color = C.Muted)
                                if (option.note.isNotBlank()) T(option.note, Type.Caption, color = C.OnSurfaceVar)
                            }
                        }
                    }
                }
                EditorPill("取消", "取消插入变量", action = onDismiss)
            }
        }
    }
}

@Composable
private fun VariableScopeTabs(
    scopes: List<VariableScope>,
    selected: VariableScope?,
    onSelect: (VariableScope) -> Unit,
) {
    LazyRow(
        Modifier.fillMaxWidth().heightIn(min = 40.dp).testTag("variable-scope-tabs"),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        items(scopes, key = { it.name }) { scope ->
            val on = scope == selected
            val label = when (scope) {
                VariableScope.ENV -> "系统环境"
                VariableScope.BUILTIN -> "内置变量"
                VariableScope.OUTPUT -> "输出变量"
                VariableScope.LOCAL -> "局部变量"
                VariableScope.GLOBAL -> "全局变量"
            }
            Box(
                Modifier.heightIn(min = 40.dp).clip(Capsule())
                    .background(if (on) C.PrimarySoft else C.Tonal)
                    .selectable(selected = on, onClick = { onSelect(scope) }, role = Role.Tab)
                    .testTag("variable-scope-${scope.name}")
                    .padding(horizontal = 12.dp),
                contentAlignment = Alignment.Center,
            ) {
                T(
                    label,
                    Type.Label,
                    if (on) FontWeight.SemiBold else FontWeight.Normal,
                    if (on) C.Primary else C.OnSurfaceVar,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
internal fun TimeField(value: String, tag: String, onValue: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().clip(RoundedRectangle(Corners.Md)).background(C.Card)
            .testTag(tag)
            .pressable { open = true }.padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        T(value.ifBlank { "选择时间" }, Type.Field, color = if (value.isBlank()) C.Muted else C.OnSurface,
            modifier = Modifier.weight(1f))
        T("选择", Type.Label, color = C.Primary)
    }
    TimePickerDialog(show = open, value, onDismiss = { open = false }) {
        onValue(it)
        open = false
    }
}

@Composable
internal fun TimeRangeField(value: String, onValue: (String) -> Unit) {
    val parts = value.split(Regex("\\s*[–—~-]\\s*"))
    val from = parts.getOrNull(0)?.takeIf { it.matches(Regex("([01]?\\d|2[0-3]):[0-5]\\d")) } ?: "08:00"
    val to = parts.getOrNull(1)?.takeIf { it.matches(Regex("([01]?\\d|2[0-3]):[0-5]\\d")) } ?: "22:00"
    T("开始", Type.Label, color = C.Muted)
    TimeField(from, "param-range-from") { onValue("$it–$to") }
    T("结束", Type.Label, color = C.Muted)
    TimeField(to, "param-range-to") { onValue("$from–$it") }
    T("支持跨夜；结束时间早于开始时间时按次日处理。", Type.Caption, color = C.OnSurfaceVar)
}

@Composable
private fun TimePickerDialog(show: Boolean, initial: String, onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    val match = Regex("([01]?\\d|2[0-3]):([0-5]\\d)").matchEntire(initial.trim())
    var hour by remember(initial) { mutableIntStateOf(match?.groupValues?.get(1)?.toIntOrNull() ?: 8) }
    var minute by remember(initial) { mutableIntStateOf(match?.groupValues?.get(2)?.toIntOrNull() ?: 0) }
    AppDialog(show = show,onDismissRequest = onDismiss, ) {
        Box(
            Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 20.dp),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                Modifier.widthIn(max = 360.dp).fillMaxWidth()
                    .clip(RoundedRectangle(Corners.Dialog)).background(C.Card).padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    T("选择时间", Type.Section, FontWeight.SemiBold)
                    Spacer(Modifier.weight(1f))
                    BadgePill("24 小时制", C.OnSurfaceVar, C.Tonal)
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    NumberWheel(0..23, hour, "小时", Modifier.weight(1f)) { hour = it }
                    NumberWheel(0..59, minute, "分钟", Modifier.weight(1f)) { minute = it }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    EditorPill("取消", "取消时间选择", action = onDismiss, modifier = Modifier.weight(1f))
                    TimeConfirmPill(
                        modifier = Modifier.weight(1f),
                        onClick = {
                            // The parameter codec expects ASCII digits; only the wheel labels are localized.
                            onConfirm(String.format(Locale.ROOT, "%02d:%02d", hour, minute))
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun TimeConfirmPill(modifier: Modifier, onClick: () -> Unit) {
    EditorPrimaryPill(
        text = "确定",
        label = "确定时间",
        modifier = modifier,
        action = onClick,
    )
}

@Composable
private fun NumberWheel(
    values: IntRange,
    selected: Int,
    label: String,
    modifier: Modifier = Modifier,
    onSelect: (Int) -> Unit,
) {
    val rowHeight = 44.dp
    val visibleRows = 5
    val listState = rememberLazyListState()
    val snap = rememberSnapFlingBehavior(lazyListState = listState)
    val rowPx = with(LocalDensity.current) { rowHeight.toPx() }
    val currentSelected by rememberUpdatedState(selected)
    val currentOnSelect by rememberUpdatedState(onSelect)
    var ready by remember { mutableStateOf(false) }

    // Keep the selection indicator fixed at the vertical centre. This value updates while the
    // wheel is still moving, so the number passing under the blue capsule is highlighted live;
    // the parent value is committed when the scroll settles.
    val centerValue by remember(listState) {
        derivedStateOf {
            val info = listState.layoutInfo
            val center = (info.viewportStartOffset + info.viewportEndOffset) / 2f
            info.visibleItemsInfo
                .asSequence()
                .filter { it.key is Int }
                .minByOrNull { abs(it.offset + it.size / 2f - center) }
                ?.key as? Int
        }
    }

    LaunchedEffect(selected) {
        withFrameNanos { }
        // Top spacer occupies two rows, so putting the selected item two rows below the top
        // leaves it exactly on the centre line. The negative offset is what moves it down.
        listState.scrollToItem(selected + 1, scrollOffset = -(2 * rowPx).roundToInt())
        ready = true
    }
    LaunchedEffect(listState, ready) {
        if (!ready) return@LaunchedEffect
        snapshotFlow { listState.isScrollInProgress }
            .distinctUntilChanged()
            .collect { scrolling ->
                if (!scrolling) {
                    centerValue?.let { value ->
                        if (value != currentSelected) currentOnSelect(value)
                    }
                }
            }
    }

    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        T(label, Type.Caption, color = C.Muted)
        Spacer(Modifier.height(4.dp))
        Box(Modifier.fillMaxWidth().height(rowHeight * visibleRows)) {
            // Fixed selection cursor, painted behind the scrolling numbers. The item directly
            // under it uses OnPrimary text; the capsule itself never moves with the list.
            Box(
                Modifier.align(Alignment.Center).fillMaxWidth().padding(horizontal = 6.dp)
                    .height(36.dp).clip(Capsule()).background(C.Primary),
            )
            LazyColumn(
                state = listState,
                flingBehavior = snap,
                modifier = Modifier.fillMaxWidth().height(rowHeight * visibleRows)
                    .testTag("time-wheel-$label"),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                item(key = "top") { Spacer(Modifier.height(rowHeight * 2)) }
                items(values.toList(), key = { it }) { value ->
                    val on = value == (centerValue ?: selected)
                    Box(
                        Modifier.fillMaxWidth().height(rowHeight)
                            .selectable(selected = on, role = Role.RadioButton) { onSelect(value) },
                        contentAlignment = Alignment.Center,
                    ) {
                        T(
                            "%02d".format(value), Type.Title, FontWeight.SemiBold,
                            if (on) C.OnPrimary else C.OnSurfaceVar,
                        )
                    }
                }
                item(key = "bottom") { Spacer(Modifier.height(rowHeight * 2)) }
            }
            // Soft edges make the wheel read as scrollable without showing a scrollbar.
            Box(
                Modifier.align(Alignment.TopCenter).fillMaxWidth().height(rowHeight)
                    .background(Brush.verticalGradient(listOf(C.Card, Color.Transparent))),
            )
            Box(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(rowHeight)
                    .background(Brush.verticalGradient(listOf(Color.Transparent, C.Card))),
            )
        }
    }
}

internal fun parseDuration(value: String): Pair<String, String>? {
    val match = Regex("([0-9]+(?:\\.[0-9]+)?)\\s*(毫秒|秒|分钟)").matchEntire(value.trim()) ?: return null
    return match.groupValues[1] to match.groupValues[2]
}

private fun isSerializableDuration(value: String): Boolean = try {
    ParameterCodec.parse(durationSpec, value)
    true
} catch (_: IllegalArgumentException) {
    false
}

private data class DurationInput(val number: String, val unit: String) {
    companion object {
        fun from(value: String): DurationInput =
            parseDuration(value)?.let { DurationInput(it.first, it.second) } ?: DurationInput("", "秒")
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DurationField(value: String, tag: String, onValue: (String) -> Unit) {
    var draft by remember { mutableStateOf(DurationInput.from(value)) }
    var expectedValue by remember { mutableStateOf(value) }

    LaunchedEffect(value) {
        // Only an external replacement resets the local draft; the parent may echo our write.
        if (value != expectedValue) draft = DurationInput.from(value)
        expectedValue = value
    }

    fun edit(next: DurationInput, commitNumber: String = next.number) {
        draft = next
        val candidate = "$commitNumber ${next.unit}"
        if (isSerializableDuration(candidate)) {
            expectedValue = candidate
            onValue(candidate)
        }
    }

    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        if (AppStyle.current.usesFlatControls) {
            ThemedTextField(
                draft.number,
                { next -> edit(draft.copy(number = next)) },
                Modifier.weight(1f).testTag(tag).imeAutoScroll(),
                singleLine = true,
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                    keyboardType = androidx.compose.ui.text.input.KeyboardType.Decimal,
                ),
            )
        } else {
            BasicTextField(
                draft.number,
                { next -> edit(draft.copy(number = next)) },
                Modifier.weight(1f).heightIn(min = 56.dp).testTag(tag).imeAutoScroll()
                    .clip(RoundedRectangle(Corners.Md)).background(C.Card).padding(12.dp),
                textStyle = TextStyle(color = C.OnSurface, fontSize = Type.Field),
                cursorBrush = SolidColor(C.Primary),
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                    keyboardType = androidx.compose.ui.text.input.KeyboardType.Decimal,
                ),
            )
        }
        FilterChips(durationUnits, durationUnits.indexOf(draft.unit).coerceAtLeast(0), onSelect = { index ->
            // Changing units is explicit; use the available integer without erasing a pending dot.
            edit(draft.copy(unit = durationUnits[index]), commitNumber = draft.number.removeSuffix("."))
        }, modifier = Modifier.width(160.dp))
    }
    if (!isSerializableDuration("${draft.number} ${draft.unit}")) {
        T("请输入完整的时长；输入未完成时保留上次有效值。", Type.Caption, color = C.Muted)
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        durationPresets.forEach { preset ->
            EditorPill(preset, "设置时长$preset") {
                edit(DurationInput.from(preset))
            }
        }
    }
}

@Composable
internal fun StepperField(spec: ParamSpec, value: String, tag: String, onValue: (String) -> Unit) {
    val current = value.toLongOrNull()
    val min = spec.minValue ?: 0L
    val max = spec.maxValue ?: Long.MAX_VALUE
    fun commit(next: Long) = onValue(next.coerceIn(min, max).toString())
    Row(
        Modifier.fillMaxWidth().clip(RoundedRectangle(Corners.Md)).background(C.Card).padding(8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        EditorPill("－", "减少${spec.label}") { commit((current ?: min) - 1) }
        if (AppStyle.current.usesFlatControls) {
            ThemedTextField(
                value,
                { text -> text.toLongOrNull()?.let(::commit) },
                Modifier.weight(1f).testTag(tag).imeAutoScroll(),
                singleLine = true,
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                    keyboardType = androidx.compose.ui.text.input.KeyboardType.Number,
                ),
                inputTransformation = digitsOnly(6),
            )
        } else {
            BasicTextField(
                value,
                { text -> text.toLongOrNull()?.let(::commit) },
                Modifier.weight(1f).heightIn(min = 48.dp).testTag(tag).imeAutoScroll()
                    .clip(RoundedRectangle(Corners.Md)).background(C.Tonal).insetWell().padding(10.dp),
                textStyle = TextStyle(color = C.OnSurface, fontSize = Type.Section, fontWeight = FontWeight.SemiBold),
                cursorBrush = SolidColor(C.Primary),
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                    keyboardType = androidx.compose.ui.text.input.KeyboardType.Number,
                ),
            )
        }
        EditorPill("＋", "增加${spec.label}") { commit((current ?: min) + 1) }
    }
}

@Composable
internal fun IntegerRangeField(spec: ParamSpec, value: String, tag: String, onValue: (String) -> Unit) {
    val suffix = spec.suffix
    val parts = value.split(Regex("\\s*[–—~]\\s*|\\s+-\\s+"))
    val lower = parts.getOrNull(0)?.removeSuffix(suffix)?.trim()?.toIntOrNull() ?: (spec.minValue ?: 0L).toInt()
    val upper = parts.getOrNull(1)?.removeSuffix(suffix)?.trim()?.toIntOrNull() ?: (spec.maxValue ?: 100L).toInt()
    val min = (spec.minValue ?: 0L).toInt()
    val max = (spec.maxValue ?: 100L).toInt()
    fun emit(a: Int, b: Int) {
        val lo = a.coerceIn(min, max)
        val hi = b.coerceIn(min, max)
        onValue("$lo$suffix–${maxOf(lo, hi)}$suffix")
    }
    // Keep the raw field so existing text-based callers and accessibility can edit both endpoints.
    ParameterTextField(value, "item-parameter", onValue)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(Modifier.weight(1f)) {
            T("$lower$suffix", Type.Label, color = C.OnSurfaceVar)
            // Each endpoint is clamped by the other and never drags it along.
            PercentSlider(lower.toFloat(), "parameter-range-lower") {
                emit(it.roundToInt().coerceAtMost(upper), upper)
            }
        }
        Box(Modifier.weight(1f)) {
            T("$upper$suffix", Type.Label, color = C.OnSurfaceVar)
            PercentSlider(upper.toFloat(), "parameter-range-upper") {
                emit(lower, it.roundToInt().coerceAtLeast(lower))
            }
        }
    }
}

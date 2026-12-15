package com.flowglass.demo.ui

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.flowglass.demo.liquid.LiquidSlider
import com.flowglass.demo.liquid.LiquidToggle
import com.flowglass.demo.system.floatingtool.FloatingToolManager
import com.flowglass.demo.system.floatingtool.FloatingToolOverlayContent
import com.flowglass.engine.ComponentMeta
import com.flowglass.engine.FloatingToolButton
import com.flowglass.engine.FloatingToolCodec
import com.flowglass.engine.FloatingToolLayout
import com.flowglass.engine.FloatingToolSpec
import com.flowglass.engine.OnError
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.kyant.shapes.Capsule
import com.kyant.shapes.RoundedRectangle
import top.yukonga.miuix.kmp.basic.DropdownItem
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.preference.WindowSpinnerPreference
import kotlin.math.roundToInt

/**
 * Dedicated full-screen action editor for `action.show_floating_tool`.
 *
 * Manages the unique tag ID, arbitrary button list (each opening [FloatingToolButtonEditorPage]
 * for tap/long-press tasks), live inline + real-screen preview, appearance, layout, and drag/close
 * behavior — all stored inside the action's structured parameter.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun FloatingToolEditorPage(
    item: CommandItem,
    meta: ComponentMeta,
    cmd: Cmd,
    targets: List<String>,
    variables: List<VariableOption>,
    hasOutputs: Boolean,
    onAuthorization: (Int) -> Unit,
    onItemChange: (CommandItem) -> Unit,
    onDone: () -> Unit,
    onBack: () -> Unit,
    onOutputs: () -> Unit,
) {
    val ctx = LocalContext.current
    val initialPair = remember(item.id) { FloatingToolManager.parseShowParams(item.parameter) }
    var tag by remember(item.id) { mutableStateOf(initialPair.first) }
    var spec by remember(item.id) { mutableStateOf(FloatingToolCodec.decodeOrDefault(initialPair.second)) }
    var editingButtonId by remember(item.id) { mutableStateOf<String?>(null) }

    DisposableEffect(Unit) {
        onDispose { FloatingToolManager.hidePreview() }
    }

    fun publish(nextTag: String = tag, nextSpec: FloatingToolSpec = spec) {
        val clean = nextSpec.sanitized()
        tag = nextTag
        spec = clean
        onItemChange(item.copy(parameter = FloatingToolManager.formatShowParams(nextTag, clean)))
    }

    val activeBtnId = editingButtonId
    if (activeBtnId != null) {
        val btnIdx = spec.buttons.indexOfFirst { it.id == activeBtnId }
        if (btnIdx >= 0) {
            FloatingToolButtonEditorPage(
                button = spec.buttons[btnIdx],
                buttonNumber = btnIdx + 1,
                cmd = cmd,
                targets = targets,
                variables = variables,
                onAuthorization = onAuthorization,
                onUpdate = { updated ->
                    val nextButtons = spec.buttons.toMutableList()
                    nextButtons[btnIdx] = updated
                    publish(nextSpec = spec.copy(buttons = nextButtons))
                },
                onBack = { editingButtonId = null },
            )
            return
        } else {
            editingButtonId = null
        }
    }

    BackHandler(enabled = true) { onBack() }

    val toggleBackdrop = LocalGlassBackdrop.current ?: rememberLayerBackdrop()

    Column(
        Modifier
            .fillMaxSize()
            .background(C.Bg)
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(16.dp)
            .testTag("floating-tool-editor"),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        DetailTopBar(
            onBack = onBack,
            title = { T(meta.name, Type.Title, FontWeight.Bold, maxLines = 1) },
            subtitle = "任务参数 · ${cmd.title}",
            trailing = { TopBarTextButton("完成", onClick = onDone) },
        )

        // 1. Live WYSIWYG preview using the exact overlay renderer
        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedRectangle(Corners.Card))
                .background(C.Card)
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    T("外观实时预览", Type.BodySm, FontWeight.SemiBold, C.OnSurface)
                    T("悬浮工具在屏幕上的真实渲染样式", Type.Caption, color = C.Muted)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(
                        Modifier
                            .clip(Capsule())
                            .background(C.Primary)
                            .clickable {
                                if (!Settings.canDrawOverlays(ctx)) {
                                    AppFeedback.show("需要悬浮窗权限才能在当前屏幕试用")
                                    runCatching {
                                        ctx.startActivity(
                                            Intent(
                                                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                                Uri.parse("package:${ctx.packageName}"),
                                            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                                        )
                                    }
                                } else {
                                    FloatingToolManager.showPreview(ctx, spec)
                                }
                            }
                            .padding(horizontal = 12.dp, vertical = 6.dp)
                            .testTag("floating-tool-live-preview-btn"),
                    ) {
                        T("屏幕试用", Type.Caption, FontWeight.SemiBold, C.OnPrimary)
                    }
                    if (FloatingToolManager.isShowing(FloatingToolManager.PREVIEW_TAG)) {
                        Box(
                            Modifier
                                .clip(Capsule())
                                .background(C.Tonal)
                                .clickable { FloatingToolManager.hidePreview() }
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                        ) {
                            T("关闭试用", Type.Caption, FontWeight.Medium, C.OnSurfaceVar)
                        }
                    }
                }
            }
            Box(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedRectangle(Corners.Md))
                    .background(C.Bg)
                    .padding(vertical = 22.dp, horizontal = 14.dp),
                contentAlignment = Alignment.Center,
            ) {
                FloatingToolOverlayContent(spec = spec, previewMode = true)
            }
        }

        // 2. Tag ID (unique identifier for updating & closing)
        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedRectangle(Corners.Card))
                .background(C.Card)
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            T("标签 ID（唯一标识）", Type.Label, FontWeight.SemiBold, C.OnSurfaceVar)
            Box(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedRectangle(Corners.Md))
                    .background(C.Field)
                    .border(1.dp, C.Divider, RoundedRectangle(Corners.Md))
                    .padding(horizontal = 12.dp, vertical = 10.dp),
            ) {
                BasicTextField(
                    value = tag,
                    onValueChange = { publish(nextTag = it.take(64)) },
                    singleLine = true,
                    textStyle = TextStyle(color = C.OnSurface, fontSize = Type.Field, lineHeight = LineHeight.Field),
                    cursorBrush = SolidColor(C.Primary),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("floating-tool-tag-input"),
                )
            }
            T(
                "在「关闭悬浮工具」中填写相同标签 ID 即可关闭；同 ID 再次显示将更新内容并保留已拖动位置。",
                Type.Caption,
                color = C.Muted,
                lineHeight = LineHeight.Caption,
            )
        }

        // 3. Buttons section (arbitrary count, tap + long-press actions per button)
        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedRectangle(Corners.Card))
                .background(C.Card)
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                T("悬浮按钮（${spec.buttons.size}）", Type.Label, FontWeight.SemiBold, C.OnSurfaceVar)
                T("点按条目配置单击与长按任务", Type.Caption, color = C.Muted)
            }

            spec.buttons.forEachIndexed { idx, btn ->
                val fallbackIc = runCatching { Ic.valueOf(btn.fallbackIc) }.getOrDefault(Ic.Bolt)
                if (idx > 0) {
                    Box(Modifier.fillMaxWidth().height(1.dp).background(C.Divider))
                }
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedRectangle(Corners.Md))
                        .clickable { editingButtonId = btn.id }
                        .padding(horizontal = 4.dp, vertical = 10.dp)
                        .testTag("floating-tool-btn-row-$idx"),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        Modifier
                            .size(36.dp)
                            .clip(CircleShape)
                            .background(C.PrimarySoft),
                        contentAlignment = Alignment.Center,
                    ) {
                        CommandGlyph(
                            iconId = btn.iconId,
                            fallback = fallbackIc,
                            color = C.Primary,
                            size = 20.dp,
                        )
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        T(btn.label.ifBlank { "按钮 ${idx + 1}" }, Type.BodySm, FontWeight.SemiBold, maxLines = 1)
                        T(
                            "单击 ${btn.tapActions.size} · 长按 ${btn.longPressActions.size}",
                            Type.Caption,
                            color = C.Muted,
                            maxLines = 1,
                        )
                    }
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (idx > 0) {
                            IconActionButton(Ic.ChevronUp, "上移") {
                                val list = spec.buttons.toMutableList()
                                val moved = list.removeAt(idx)
                                list.add(idx - 1, moved)
                                publish(nextSpec = spec.copy(buttons = list))
                            }
                        }
                        if (idx < spec.buttons.lastIndex) {
                            IconActionButton(Ic.ChevronUp, "下移", rotateDeg = 180f) {
                                val list = spec.buttons.toMutableList()
                                val moved = list.removeAt(idx)
                                list.add(idx + 1, moved)
                                publish(nextSpec = spec.copy(buttons = list))
                            }
                        }
                        if (spec.buttons.size > 1) {
                            IconActionButton(Ic.Trash, "删除", danger = true) {
                                val list = spec.buttons.toMutableList()
                                list.removeAt(idx)
                                publish(nextSpec = spec.copy(buttons = list))
                            }
                        }
                    }
                }
            }

            if (spec.buttons.size < FloatingToolSpec.MAX_BUTTONS) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .clip(Capsule())
                        .background(C.PrimarySoft)
                        .clickable {
                            val nextNum = spec.buttons.size + 1
                            val nextId = "btn_${System.currentTimeMillis()}_$nextNum"
                            val added = FloatingToolButton(id = nextId, label = "按钮 $nextNum", fallbackIc = "Bolt")
                            publish(nextSpec = spec.copy(buttons = spec.buttons + added))
                        }
                        .padding(vertical = 10.dp)
                        .testTag("floating-tool-add-button"),
                    contentAlignment = Alignment.Center,
                ) {
                    T("+ 添加按钮", Type.BodySm, FontWeight.SemiBold, C.Primary)
                }
            }
        }

        // 4. Layout & Appearance section
        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedRectangle(Corners.Card))
                .background(C.Card)
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            T("外观与排列", Type.Label, FontWeight.SemiBold, C.OnSurfaceVar)

            ChipGroupRow(
                label = "排列方式",
                options = FloatingToolLayout.entries.map { it to it.label },
                selected = spec.layout,
                onSelect = { publish(nextSpec = spec.copy(layout = it)) },
                summaries = listOf(
                    "所有按钮排成一行，适合少量按钮",
                    "按钮竖向排列，适合贴边窄条",
                    "多行多列网格排列",
                ),
            )

            if (spec.layout == FloatingToolLayout.GRID) {
                ChipGroupRow(
                    label = "每行列数",
                    options = (2..5).map { it to "$it 列" },
                    selected = spec.columns,
                    onSelect = { publish(nextSpec = spec.copy(columns = it)) },
                    summaries = listOf("每行 2 个按钮", "每行 3 个按钮", "每行 4 个按钮", "每行 5 个按钮"),
                )
            }

            ChipGroupRow(
                label = "风格",
                options = listOf("theme" to "跟随主题", "light" to "浅色", "dark" to "深色", "translucent" to "半透明"),
                selected = spec.appearance.style,
                onSelect = { publish(nextSpec = spec.copy(appearance = spec.appearance.copy(style = it))) },
                summaries = listOf("跟随系统深浅色自动切换", "始终浅色背景", "始终深色背景", "半透明磨砂质感"),
            )

            ChipGroupRow(
                label = "按钮尺寸",
                options = listOf("compact" to "紧凑", "medium" to "标准", "large" to "大号"),
                selected = spec.appearance.size,
                onSelect = { publish(nextSpec = spec.copy(appearance = spec.appearance.copy(size = it))) },
                summaries = listOf("图标 16dp，最省空间", "图标 20dp，默认尺寸", "图标 24dp，更大易点按"),
            )

            ChipGroupRow(
                label = "圆角样式",
                options = listOf("pill" to "胶囊", "rounded" to "圆角", "square" to "方角"),
                selected = spec.appearance.cornerStyle,
                onSelect = { publish(nextSpec = spec.copy(appearance = spec.appearance.copy(cornerStyle = it))) },
                summaries = listOf("完整胶囊圆角", "适中圆角", "更方正的圆角"),
            )

            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    T("背景不透明度", Type.BodySm, FontWeight.Medium)
                    T("${spec.appearance.opacityPercent}%", Type.BodySm, FontWeight.SemiBold, C.Primary, tabular = true)
                }
                LiquidSlider(
                    value = spec.appearance.opacityPercent.toFloat(),
                    onValueChange = { v ->
                        publish(nextSpec = spec.copy(appearance = spec.appearance.copy(opacityPercent = v.roundToInt())))
                    },
                    valueRange = 30f..100f,
                    backdrop = LocalGlassBackdrop.current,
                    tag = "floating-tool-opacity-slider",
                )
            }

            ToggleRow(
                title = "显示按钮名称",
                sub = "关闭后仅显示图标，浮窗更小巧",
                checked = spec.appearance.showLabel,
                backdrop = toggleBackdrop,
                onChange = { publish(nextSpec = spec.copy(appearance = spec.appearance.copy(showLabel = it))) },
            )

            ToggleRow(
                title = "显示拖动手柄",
                sub = "按住浮窗背景或手柄即可随意拖动位置",
                checked = spec.appearance.showDragHandle,
                backdrop = toggleBackdrop,
                onChange = { publish(nextSpec = spec.copy(appearance = spec.appearance.copy(showDragHandle = it))) },
            )
        }

        // 5. Interaction & Position section
        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedRectangle(Corners.Card))
                .background(C.Card)
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            T("交互与初始位置", Type.Label, FontWeight.SemiBold, C.OnSurfaceVar)

            ToggleRow(
                title = "允许随意拖动",
                sub = "拖动浮窗背景可自由移动，按钮专注单击/长按",
                checked = spec.behavior.draggable,
                backdrop = toggleBackdrop,
                onChange = { publish(nextSpec = spec.copy(behavior = spec.behavior.copy(draggable = it))) },
            )

            ToggleRow(
                title = "松手自动贴边",
                sub = "拖动结束后自动吸附到较近的左/右屏幕边缘",
                checked = spec.behavior.edgeSnap,
                backdrop = toggleBackdrop,
                onChange = { publish(nextSpec = spec.copy(behavior = spec.behavior.copy(edgeSnap = it))) },
            )

            ToggleRow(
                title = "单击按钮后自动关闭",
                sub = "执行完单击触发立即关闭此悬浮工具",
                checked = spec.behavior.closeOnTap,
                backdrop = toggleBackdrop,
                onChange = { publish(nextSpec = spec.copy(behavior = spec.behavior.copy(closeOnTap = it))) },
            )

            ToggleRow(
                title = "长按按钮后自动关闭",
                sub = "触发长按动作后立即关闭此悬浮工具",
                checked = spec.behavior.closeOnLongPress,
                backdrop = toggleBackdrop,
                onChange = { publish(nextSpec = spec.copy(behavior = spec.behavior.copy(closeOnLongPress = it))) },
            )

            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    T("初始水平位置", Type.BodySm, FontWeight.Medium)
                    T("${spec.behavior.initialXPercent}%", Type.BodySm, FontWeight.SemiBold, C.Primary, tabular = true)
                }
                LiquidSlider(
                    value = spec.behavior.initialXPercent.toFloat(),
                    onValueChange = { v ->
                        publish(nextSpec = spec.copy(behavior = spec.behavior.copy(initialXPercent = v.roundToInt())))
                    },
                    valueRange = 0f..100f,
                    backdrop = LocalGlassBackdrop.current,
                    tag = "floating-tool-x-slider",
                )
            }

            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    T("初始垂直位置", Type.BodySm, FontWeight.Medium)
                    T("${spec.behavior.initialYPercent}%", Type.BodySm, FontWeight.SemiBold, C.Primary, tabular = true)
                }
                LiquidSlider(
                    value = spec.behavior.initialYPercent.toFloat(),
                    onValueChange = { v ->
                        publish(nextSpec = spec.copy(behavior = spec.behavior.copy(initialYPercent = v.roundToInt())))
                    },
                    valueRange = 0f..100f,
                    backdrop = LocalGlassBackdrop.current,
                    tag = "floating-tool-y-slider",
                )
            }

            ChipGroupRow(
                label = "自动关闭倒计时",
                options = listOf(0 to "不自动关闭", 10 to "10 秒", 30 to "30 秒", 60 to "60 秒", 300 to "5 分钟"),
                selected = spec.behavior.autoCloseSeconds,
                onSelect = { publish(nextSpec = spec.copy(behavior = spec.behavior.copy(autoCloseSeconds = it))) },
                summaries = listOf("显示后一直保留，直到手动关闭", "显示 10 秒后自动关闭", "显示 30 秒后自动关闭", "显示 60 秒后自动关闭", "显示 5 分钟后自动关闭"),
            )
        }

        if (hasOutputs) {
            EditorPill("配置输出变量", "输出变量") { onOutputs() }
        }

        ActionOptionsCard(
            enabled = item.enabled,
            onError = item.onError,
            isBlock = false,
            onEnabled = { checked -> onItemChange(item.copy(enabled = checked)) },
            onErrorChanged = { policy: OnError -> onItemChange(item.copy(onError = policy)) },
        )

        Spacer(Modifier.height(16.dp))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun <T> ChipGroupRow(
    label: String,
    options: List<Pair<T, String>>,
    selected: T,
    onSelect: (T) -> Unit,
    summaries: List<String> = emptyList(),
) {
    if (AppStyle.current == UiStyle.MIUIX) {
        // Native Miuix selector row: a single-line row with a wheel dialog avoids squeezing
        // 4-option labels into equal-width tabs (where "跟随主题" got clipped to "随…").
        val selectedIndex = options.indexOfFirst { it.first == selected }.coerceIn(0, options.lastIndex)
        val items = remember(options, summaries) {
            options.mapIndexed { idx, (_, text) ->
                DropdownItem(text = text, summary = summaries.getOrNull(idx).orEmpty())
            }
        }
        WindowSpinnerPreference(
            items = items,
            selectedIndex = selectedIndex,
            title = label,
            summary = summaries.getOrNull(selectedIndex) ?: label,
            insideMargin = androidx.compose.foundation.layout.PaddingValues(horizontal = 2.dp, vertical = 6.dp),
            onSelectedIndexChange = { idx -> options.getOrNull(idx)?.first?.let(onSelect) },
        )
        return
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        T(label, Type.Caption, FontWeight.SemiBold, C.Muted)
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            options.forEach { (value, text) ->
                val active = value == selected
                Box(
                    Modifier
                        .clip(Capsule())
                        .background(if (active) C.Primary else C.Tonal)
                        .clickable { onSelect(value) }
                        .padding(horizontal = 12.dp, vertical = 7.dp),
                ) {
                    T(
                        text,
                        Type.Caption,
                        if (active) FontWeight.SemiBold else FontWeight.Medium,
                        if (active) C.OnPrimary else C.OnSurface,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

@Composable
private fun ToggleRow(
    title: String,
    sub: String,
    checked: Boolean,
    backdrop: com.kyant.backdrop.Backdrop,
    onChange: (Boolean) -> Unit,
) {
    if (AppStyle.current == UiStyle.MIUIX) {
        SwitchPreference(
            title = title,
            summary = sub,
            checked = checked,
            onCheckedChange = onChange,
            insideMargin = androidx.compose.foundation.layout.PaddingValues(horizontal = 2.dp, vertical = 6.dp),
        )
        return
    }
    Row(
        Modifier
            .fillMaxWidth()
            .clickable { onChange(!checked) }
            .padding(vertical = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            T(title, Type.BodySm, FontWeight.Medium)
            T(sub, Type.Caption, color = C.OnSurfaceVar)
        }
        LiquidToggle(
            selected = { checked },
            onSelect = onChange,
            backdrop = backdrop,
            label = title,
        )
    }
}

@Composable
private fun IconActionButton(
    ic: Ic,
    label: String,
    danger: Boolean = false,
    rotateDeg: Float = 0f,
    onClick: () -> Unit,
) {
    Box(
        Modifier
            .size(32.dp)
            .clip(CircleShape)
            .background(if (danger) C.BadSoft else C.Tonal)
            .editorAction(label, onClick),
        contentAlignment = Alignment.Center,
    ) {
        LineIcon(
            ic,
            if (danger) C.Bad else C.OnSurfaceVar,
            16.dp,
            modifier = if (rotateDeg != 0f) Modifier.rotate(rotateDeg) else Modifier,
        )
    }
}

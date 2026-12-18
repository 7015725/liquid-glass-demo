package com.flowglass.demo.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.flowglass.demo.system.SystemHookSettings
import com.flowglass.demo.system.compat.CompatStatus
import com.flowglass.demo.system.compat.DeviceCapabilityProbe
import com.flowglass.demo.system.compat.PassiveDeviceEnv
import com.flowglass.demo.system.exec.ComponentAvailability
import com.flowglass.demo.system.exec.LayerStatus
import com.flowglass.demo.system.exec.LayerStatusSnapshot
import com.flowglass.demo.system.exec.componentAvailability
import com.flowglass.engine.BuiltInComponents
import com.flowglass.engine.ExecutionLayer
import com.flowglass.engine.Tier
import com.kyant.shapes.Capsule
import com.kyant.shapes.RoundedRectangle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Catalog picker used by the editor's "添加" panel.
 *
 * Everything here is derived from [com.flowglass.engine.ComponentMeta]: the options, their
 * categories, the capability badge and whether the row is selectable. There is deliberately no
 * hand-written component list, so triggers/actions added by another branch appear on their own.
 */
@Composable
internal fun ComponentPicker(
    section: CommandSection,
    modifier: Modifier = Modifier,
    headerColor: Color = C.Card,
    onLocked: (Set<ExecutionLayer>) -> Unit,
    onPick: (CommandOption) -> Unit,
) {
    val context = LocalContext.current
    val all = remember(section) { CommandCatalog.options(section) }
    val categories = remember(all) { all.map { it.categoryName }.distinct() }
    val recentOptions = remember(section, all) {
        val ids = RecentComponentsStore.read(context, section)
        ids.mapNotNull { id -> all.firstOrNull { it.typeId == id } }
    }
    val recordAndPick: (CommandOption) -> Unit = { option ->
        option.typeId?.let { RecentComponentsStore.record(context, section, it) }
        onPick(option)
    }
    var query by remember(section) { mutableStateOf("") }
    var category by remember(section) { mutableStateOf<String?>(null) }
    var snapshot by remember { mutableStateOf(LayerStatus.current()) }
    var checking by remember { mutableStateOf(true) }
    var compatEnv by remember { mutableStateOf<PassiveDeviceEnv?>(null) }
    LaunchedEffect(Unit) {
        // Reading prefs, probing Root and collecting hardware flags are blocking; never do them
        // on the main thread. Root probing stays passive, so opening the panel never prompts.
        snapshot = try {
            withContext(Dispatchers.IO) {
                LayerStatus.refresh(
                    requestRoot = false,
                    systemHookReady = SystemHookSettings.isAlive(context),
                )
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            LayerStatus.current()
        }
        compatEnv = try {
            withContext(Dispatchers.IO) { DeviceCapabilityProbe.collectPassive(context) }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
        checking = false
    }
    val needle = query.trim()
    val visible = all.filter { option ->
        (category == null || option.categoryName == category) &&
            (needle.isEmpty() || option.name.contains(needle, true) ||
                option.categoryName.contains(needle, true) || option.detail.contains(needle, true) ||
                option.searchAliases.contains(needle, true) ||
                (option.typeId?.contains(needle, true) == true))
    }

    val listScroll = rememberScrollState()
    // Header is outside the scroller, so changing a filter returns the list to the top without
    // taking the search field or the category bar away from the user.
    LaunchedEffect(category, needle) { listScroll.scrollTo(0) }

    Column(modifier.fillMaxWidth().fillMaxHeight().testTag("component-picker")) {
        Column(
            Modifier.fillMaxWidth().background(headerColor).padding(bottom = 10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            PickerSearch(query) { query = it }
            PickerCategoryBar(
                categories = categories,
                selected = category,
                section = section,
                surfaceColor = headerColor,
                onSelect = { next -> category = if (next == category) null else next },
            )
            Box(Modifier.fillMaxWidth().height(1.dp).background(C.Divider))
        }
        Spacer(Modifier.height(10.dp))
        Column(
            Modifier.fillMaxWidth().weight(1f).verticalScroll(listScroll).padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (visible.isEmpty()) {
                EmptyState(
                    Ic.Search, "没有匹配的组件",
                    if (needle.isEmpty()) "这个分类下暂时没有可添加的组件" else "换个说法，或清空搜索词",
                    actionLabel = "清空筛选",
                    actionTag = "component-clear-filter",
                ) { query = ""; category = null }
            } else {
                var row = 0
                if (category == null && needle.isEmpty()) {
                    if (recentOptions.isNotEmpty()) {
                        CategoryHeader("最近使用", recentOptions.size, section)
                        recentOptions.forEach { option ->
                            ComponentRow(
                                option = option,
                                availability = availabilityFor(option, checking, snapshot, compatEnv),
                                index = row++,
                                onPick = recordAndPick,
                                onLocked = onLocked,
                            )
                        }
                    }
                    visible.groupBy { it.categoryName }.forEach { (name, options) ->
                        CategoryHeader(name, options.size, section)
                        options.forEach { option ->
                            ComponentRow(
                                option = option,
                                availability = availabilityFor(option, checking, snapshot, compatEnv),
                                index = row++,
                                onPick = recordAndPick,
                                onLocked = onLocked,
                            )
                        }
                    }
                } else {
                    visible.forEach { option ->
                        ComponentRow(
                            option = option,
                            availability = availabilityFor(option, checking, snapshot),
                            index = row++,
                            onPick = recordAndPick,
                            onLocked = onLocked,
                        )
                    }
                }
            }
        }
    }
}

/**
 * Full-screen catalog page for the editor's "添加" action. The picker used to live inside a
 * bottom sheet, which clipped the category strip and the last rows on tall lists; a page has the
 * full window height, safe-area padding and a real back target.
 */
@Composable
internal fun ComponentPickerPage(
    title: String,
    section: CommandSection,
    onBack: () -> Unit,
    onLocked: (Set<ExecutionLayer>) -> Unit,
    onPick: (CommandOption) -> Unit,
) {
    Column(
        Modifier.fillMaxSize().background(C.Bg).testTag("component-picker-page")
            .statusBarsPadding().navigationBarsPadding().imePadding()
            .pointerInput(Unit) { detectTapGestures { } },
    ) {
        DetailTopBar(
            onBack = onBack,
            modifier = Modifier.padding(
                start = TopBarPageInset, end = TopBarPageInset, top = TopBarPageInset,
            ),
            title = { T(title, Type.Title, FontWeight.Bold, maxLines = 1) },
        )
        ComponentPicker(
            section = section,
            modifier = Modifier.weight(1f).fillMaxWidth()
                .padding(horizontal = 16.dp).padding(top = 12.dp),
            headerColor = C.Bg,
            onLocked = onLocked,
            onPick = onPick,
        )
    }
}

/**
 * Single-row category strip. Deliberately separate from the shared [FilterChips] used by other
 * pages: this picker has more categories than fit on one phone width and must never wrap into a
 * second row. The strip is horizontally scrollable, keeps the selected capsule visible, and
 * exposes the usual tab semantics for accessibility.
 */
@Composable
private fun PickerCategoryBar(
    categories: List<String>,
    selected: String?,
    section: CommandSection,
    surfaceColor: Color = C.Card,
    onSelect: (String?) -> Unit,
) {
    val allRequester = remember { BringIntoViewRequester() }
    val requesters = remember(categories) {
        categories.associateWith { BringIntoViewRequester() }
    }
    val rowState = rememberLazyListState()
    LaunchedEffect(selected) {
        // Wait for one layout frame so the target has a measured bounds before asking it to
        // scroll into view; otherwise a restored/selected off-screen item can be a no-op.
        withFrameNanos { }
        (if (selected == null) allRequester else requesters[selected])?.bringIntoView()
    }

    Box(Modifier.fillMaxWidth().heightIn(min = 36.dp).testTag("component-categories")) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 36.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.weight(1f)) {
                LazyRow(
                    state = rowState,
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    contentPadding = PaddingValues(end = 8.dp),
                ) {
                    item(key = "__all__") {
                        PickerCategoryTab(
                            label = "全部",
                            icon = Ic.Grid,
                            selected = selected == null,
                            modifier = Modifier.bringIntoViewRequester(allRequester),
                        ) { onSelect(null) }
                    }
                    categories.forEach { name ->
                        item(key = name) {
                            PickerCategoryTab(
                                label = name,
                                icon = CommandCatalog.categoryIcon(name, section.kindOf()),
                                selected = selected == name,
                                modifier = Modifier.bringIntoViewRequester(requesters.getValue(name)),
                            ) { onSelect(name) }
                        }
                    }
                }
                if (rowState.canScrollForward) {
                    Box(
                        Modifier.matchParentSize(),
                        contentAlignment = Alignment.CenterEnd,
                    ) {
                        Box(
                            Modifier.fillMaxHeight().width(28.dp)
                                .background(Brush.horizontalGradient(listOf(Color.Transparent, surfaceColor))),
                        )
                    }
                }
            }
            // Reserve a rail for the affordance instead of drawing it on top of the last tab.
            if (rowState.canScrollForward) {
                Box(
                    Modifier.width(28.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        Modifier.size(28.dp).clip(Capsule()).background(surfaceColor),
                        contentAlignment = Alignment.Center,
                    ) { LineIcon(Ic.ChevronRight, C.Muted, 16.dp) }
                }
            }
        }
    }
}

@Composable
private fun PickerCategoryTab(
    label: String,
    icon: Ic,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val bg by androidx.compose.animation.animateColorAsState(
        if (selected) C.Primary else C.Card, effect(), label = "pickerTabBg",
    )
    val fg by androidx.compose.animation.animateColorAsState(
        if (selected) C.OnPrimary else C.OnSurfaceVar, effect(), label = "pickerTabFg",
    )
    Row(
        modifier.heightIn(min = 36.dp).clip(Capsule()).background(bg)
            .selectable(selected = selected, role = Role.Tab, onClick = onClick)
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        LineIcon(icon, fg, 16.dp)
        T(
            label, Type.Label, FontWeight.SemiBold, fg, maxLines = 1,
            modifier = Modifier.widthIn(max = 200.dp),
        )
    }
}

@Composable
private fun CategoryHeader(name: String, count: Int, section: CommandSection) {
    Row(
        Modifier.fillMaxWidth().padding(top = 6.dp, start = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        LineIcon(CommandCatalog.categoryIcon(name, section.kindOf()), C.Muted, 16.dp)
        Spacer(Modifier.width(6.dp))
        T(name, Type.Caption, FontWeight.Bold, C.Muted, modifier = Modifier.weight(1f))
        T("$count", Type.Caption, color = C.Muted)
    }
}

private fun CommandSection.kindOf() = when (this) {
    CommandSection.TRIGGERS -> com.flowglass.engine.ComponentKind.TRIGGER
    CommandSection.CONDITIONS -> com.flowglass.engine.ComponentKind.CONDITION
    CommandSection.ACTIONS -> com.flowglass.engine.ComponentKind.ACTION
}

@Composable
private fun PickerSearch(query: String, onQuery: (String) -> Unit) {
    if (AppStyle.current.usesFlatControls) {
        ThemedTextField(
            query, onQuery,
            Modifier.fillMaxWidth().testTag("component-search").imeAutoScroll(),
            singleLine = true,
            placeholder = "搜索组件名称或分类",
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            leadingIcon = { LineIcon(Ic.Search, C.Muted, 20.dp) },
            trailingIcon = if (query.isNotEmpty()) {
                {
                    InlineClearButton("清空搜索") { onQuery("") }
                }
            } else {
                null
            },
        )
        return
    }
    Row(
        Modifier.fillMaxWidth().heightIn(min = 46.dp).clip(Capsule())
            .background(C.Field).padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        LineIcon(Ic.Search, C.Muted, 20.dp)
        Box(Modifier.weight(1f).padding(horizontal = 8.dp)) {
            if (query.isEmpty()) T("搜索组件名称或分类", Type.BodySm, color = C.Muted)
            BasicTextField(
                value = query,
                onValueChange = onQuery,
                singleLine = true,
                textStyle = TextStyle(color = C.OnSurface, fontSize = Type.BodySm),
                cursorBrush = SolidColor(C.Primary),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                modifier = Modifier.fillMaxWidth().testTag("component-search").imeAutoScroll(),
            )
        }
        if (query.isNotEmpty()) {
            InlineClearButton("清空搜索") { onQuery("") }
        }
    }
}

/**
 * While the passive layer probe is running, rows that have a NORMAL implementation stay usable
 * immediately. Only rows that depend exclusively on Root/LSPosed wait for the fresh snapshot, so
 * they never show a false "需 LSPosed" lock before the probe completes.
 */
private fun availabilityFor(
    option: CommandOption,
    checking: Boolean,
    snapshot: LayerStatusSnapshot,
    compatEnv: PassiveDeviceEnv? = null,
): ComponentAvailability? {
    val waitsForProbe = checking &&
        option.supports.isNotEmpty() &&
        option.supports.none { it.layer == ExecutionLayer.NORMAL }
    if (waitsForProbe) return null
    if (compatEnv != null && option.typeId != null) {
        val meta = BuiltInComponents.registry().find(option.typeId)
        if (meta != null) {
            val assessment = com.flowglass.demo.system.compat.DeviceCompatEvaluator
                .evaluateComponent(meta, compatEnv)
            if (assessment.status == CompatStatus.UNSUPPORTED) {
                return ComponentAvailability.Unsupported(
                    reason = assessment.summary,
                    detail = listOf(assessment.detail, assessment.actionHint)
                        .filter { it.isNotBlank() }
                        .joinToString(" "),
                )
            }
        }
    }
    return componentAvailability(option.typeId, option.supports, snapshot)
}

@Composable
private fun ComponentRow(
    option: CommandOption,
    availability: ComponentAvailability?,
    index: Int,
    onPick: (CommandOption) -> Unit,
    onLocked: (Set<ExecutionLayer>) -> Unit,
) {
    val checking = availability == null
    val lock = availability as? ComponentAvailability.Locked
    val unsupported = availability as? ComponentAvailability.Unsupported
    val hint = (availability as? ComponentAvailability.AvailableWithHint)?.hint
    val blocked = checking || lock != null || unsupported != null || option.comingSoon
    val tag = option.typeId ?: option.name
    val actionLabel = when {
        option.comingSoon -> "${option.name}，即将支持，当前不可选择"
        checking -> "${option.name}，正在检查执行层"
        unsupported != null -> "${option.name}，${unsupported.reason}，点击查看原因"
        lock != null -> "${option.name}，${lock.reason}，点击前往激活"
        hint != null -> "${option.name}，$hint"
        else -> option.name
    }
    Row(
        Modifier.fillMaxWidth().heightIn(min = 60.dp).testTag("component-option-$tag").staggerIn(index.coerceAtMost(10))
            .clip(RoundedRectangle(Corners.Md)).background(if (blocked) C.Tonal else C.Card)
            .then(
                if (option.comingSoon || checking) Modifier.semantics(mergeDescendants = true) {
                    contentDescription = actionLabel
                    disabled()
                } else Modifier.editorAction(actionLabel) {
                    when {
                        unsupported != null -> AppFeedback.show(
                            "${option.name}：${unsupported.reason}。${unsupported.detail}",
                        )
                        lock != null -> onLocked(lock.requiredLayers)
                        else -> onPick(option)
                    }
                }
            )
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(40.dp).clip(PolygonShape(M3EShapes.Clover4))
                .background(if (blocked) C.TonalStrong else C.Tonal),
            contentAlignment = Alignment.Center,
        ) { LineIcon(option.ic, if (blocked) C.Muted else C.OnSurfaceVar, 20.dp) }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            T(option.name, Type.Body, FontWeight.SemiBold, if (blocked) C.OnSurfaceVar else C.OnSurface, maxLines = 1)
            if (option.detail.isNotBlank()) {
                T(option.detail, Type.Caption, color = C.Muted, maxLines = 1)
            }
        }
        Spacer(Modifier.width(8.dp))
        when {
            option.comingSoon -> BadgePill("即将支持", C.OnSurfaceVar, C.TonalStrong)
            checking -> T("检查中…", Type.Caption, FontWeight.Medium, C.Muted)
            unsupported != null -> BadgePill(unsupported.reason, C.Bad, C.BadSoft)
            lock != null -> Row(verticalAlignment = Alignment.CenterVertically) {
                LineIcon(Ic.Lock, C.Muted, 16.dp)
                Spacer(Modifier.width(4.dp))
                T(lock.reason, Type.Caption, FontWeight.Medium, C.Muted)
            }
            hint != null -> T(hint, Type.Caption, FontWeight.Medium, C.Muted)
            option.minTier != Tier.NORMAL -> BadgePill(option.minTier.badgeLabel, C.Primary, C.PrimarySoft)
            else -> LineIcon(Ic.Plus, C.Primary, 20.dp)
        }
    }
}

/** Remembers the last 6 picked component typeIds per section for quick reuse. */
internal object RecentComponentsStore {
    private const val PREFS = "flowglass_recent_components"
    private const val MAX_ITEMS = 6

    fun read(context: android.content.Context, section: CommandSection): List<String> {
        val raw = context.applicationContext
            .getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE)
            .getString(section.name, "")
            .orEmpty()
        return raw.split(',').map { it.trim() }.filter { it.isNotEmpty() }.take(MAX_ITEMS)
    }

    fun record(context: android.content.Context, section: CommandSection, typeId: String) {
        if (typeId.isBlank()) return
        val next = (listOf(typeId) + read(context, section).filterNot { it == typeId }).take(MAX_ITEMS)
        context.applicationContext
            .getSharedPreferences(PREFS, android.content.Context.MODE_PRIVATE)
            .edit()
            .putString(section.name, next.joinToString(","))
            .apply()
    }
}

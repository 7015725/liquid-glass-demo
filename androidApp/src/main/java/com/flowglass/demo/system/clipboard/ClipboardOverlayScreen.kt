package com.flowglass.demo.system.clipboard

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import com.flowglass.demo.ui.AppStyle
import com.flowglass.demo.ui.C
import com.flowglass.demo.ui.Corners
import com.flowglass.demo.ui.Ic
import com.flowglass.demo.ui.LineIcon
import com.flowglass.demo.ui.MiuixTextField
import com.flowglass.demo.ui.MotionTokens
import com.flowglass.demo.ui.Spinner
import com.flowglass.demo.ui.T
import com.flowglass.demo.ui.Type
import com.flowglass.demo.ui.UiStyle
import com.flowglass.demo.ui.spatial
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.Scaffold as MiuixScaffold
import top.yukonga.miuix.kmp.basic.TabRowWithContour
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.overlay.OverlayBottomSheet
import top.yukonga.miuix.kmp.overlay.OverlayDialog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

private const val PAGE_SIZE = 50
private const val LONG_PREVIEW_THRESHOLD = 60

@Composable
internal fun ClipboardOverlayScreen(
    store: ClipboardHistoryStore,
    refreshTick: Int,
    canInsert: Boolean,
    onClose: () -> Unit,
    onCopy: (ClipboardEntry) -> Unit,
    onInsert: (ClipboardEntry) -> Unit,
    closeRequested: Boolean = false,
    onDismissFinished: () -> Unit = onClose,
) {
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    val searchFocus = remember { FocusRequester() }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val miuix = AppStyle.current == UiStyle.MIUIX

    var sheetVisible by remember { mutableStateOf(true) }
    var dismissFinished by remember { mutableStateOf(false) }
    fun requestClose() {
        if (sheetVisible) {
            sheetVisible = false
            onClose()
        }
    }
    fun finishDismiss() {
        if (!dismissFinished) {
            dismissFinished = true
            onDismissFinished()
        }
    }

    var searchOpen by remember { mutableStateOf(false) }
    var search by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf(ClipboardFilter.ALL) }
    var rows by remember { mutableStateOf<List<ClipboardEntry>>(emptyList()) }
    var total by remember { mutableIntStateOf(0) }
    var pinnedCount by remember { mutableIntStateOf(0) }
    var initialized by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(true) }
    var loadingMore by remember { mutableStateOf(false) }
    var refresh by remember { mutableIntStateOf(0) }
    var copiedId by remember { mutableStateOf<Long?>(null) }
    var confirmClear by remember { mutableStateOf(false) }
    var previewEntry by remember { mutableStateOf<ClipboardEntry?>(null) }
    var quickCommandsMode by remember { mutableStateOf(false) }
    var quickCommands by remember { mutableStateOf<List<com.flowglass.demo.ui.Cmd>>(emptyList()) }
    val retentionDays = remember { ClipboardSettings(context).retentionDays }

    val sheetOffsetY = remember { Animatable(0f) }
    val dismissThresholdPx = with(density) { MotionTokens.GlassSheetDismissDp.dp.toPx() }

    LaunchedEffect(closeRequested) {
        if (closeRequested) sheetVisible = false
    }
    LaunchedEffect(sheetVisible, miuix) {
        if (!miuix && !sheetVisible) {
            delay(MotionTokens.GlassDialogExitMs.toLong())
            finishDismiss()
        }
    }

    LaunchedEffect(quickCommandsMode, refreshTick) {
        if (quickCommandsMode) {
            val loaded = withContext(Dispatchers.IO) {
                com.flowglass.demo.ui.AppRuntime.of(context).load()
            }
            quickCommands = loaded.oneTaps.sortedWith(
                compareByDescending<com.flowglass.demo.ui.Cmd> { it.pinned }.thenBy { it.title },
            )
        }
    }

    LaunchedEffect(search, filter, refreshTick, refresh) {
        loading = true
        if (search.isNotBlank()) delay(180)
        val firstPage = withContext(Dispatchers.IO) {
            store.query(ClipboardQuery(search = search, limit = PAGE_SIZE, offset = 0, filter = filter))
        }
        rows = firstPage.rows
        total = firstPage.total
        pinnedCount = firstPage.pinnedCount
        initialized = true
        loading = false
        loadingMore = false
        previewEntry?.let { open ->
            previewEntry = firstPage.rows.firstOrNull { it.id == open.id }
        }
    }

    val shouldLoadMore by remember {
        derivedStateOf {
            val lastVisible = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1
            initialized && !loading && !loadingMore && rows.size < total && lastVisible >= rows.size - 8
        }
    }

    LaunchedEffect(shouldLoadMore, rows.size, search, filter) {
        if (!shouldLoadMore) return@LaunchedEffect
        loadingMore = true
        val offset = rows.size
        val nextPage = withContext(Dispatchers.IO) {
            store.query(ClipboardQuery(search = search, limit = PAGE_SIZE, offset = offset, filter = filter))
        }
        val seen = rows.mapTo(HashSet(rows.size)) { it.id }
        val appended = nextPage.rows.filter { seen.add(it.id) }
        rows = rows + appended
        total = nextPage.total
        pinnedCount = nextPage.pinnedCount
        loadingMore = false
    }

    LaunchedEffect(searchOpen) {
        if (searchOpen) {
            delay(80)
            runCatching { searchFocus.requestFocus() }
        } else {
            focusManager.clearFocus()
        }
    }

    LaunchedEffect(copiedId) {
        if (copiedId != null) {
            delay(1_500)
            copiedId = null
        }
    }

    LaunchedEffect(confirmClear) {
        if (confirmClear) {
            delay(2_500)
            confirmClear = false
        }
    }

    if (!miuix) {
        BackHandler(enabled = sheetVisible) {
            when {
                previewEntry != null -> previewEntry = null
                searchOpen -> {
                    searchOpen = false
                    search = ""
                }
                else -> requestClose()
            }
        }
    }

    val visibleQuickCommands = remember(quickCommands, search) {
        val needle = search.trim()
        if (needle.isEmpty()) quickCommands
        else quickCommands.filter {
            it.title.contains(needle, ignoreCase = true) ||
                it.desc.contains(needle, ignoreCase = true)
        }
    }
    val renderSheet: @Composable (Boolean) -> Unit = { nativeHost ->
        ClipboardSheet(
            rows = rows,
            total = total,
            pinnedCount = pinnedCount,
            initialized = initialized,
            loading = loading,
            loadingMore = loadingMore,
            listState = listState,
            search = search,
            searchOpen = searchOpen,
            searchFocus = searchFocus,
            filter = filter,
            copiedId = copiedId,
            confirmClear = confirmClear,
            retentionDays = retentionDays,
            canInsert = canInsert,
            quickCommandsMode = quickCommandsMode,
            quickCommands = visibleQuickCommands,
            nativeHost = nativeHost,
            onQuickCommandsMode = { enabled -> quickCommandsMode = enabled },
            onRunQuickCommand = { cmd ->
                requestClose()
                com.flowglass.demo.system.QuickCommandRunner.runById(
                    context,
                    cmd.id,
                    reason = "悬浮快捷面板",
                )
            },
            onDragDelta = { delta ->
                scope.launch {
                    val target = (sheetOffsetY.value + delta).coerceAtLeast(0f)
                    sheetOffsetY.snapTo(target)
                }
            },
            onDragEnd = { velocity ->
                scope.launch {
                    if (sheetOffsetY.value > dismissThresholdPx ||
                        velocity > MotionTokens.GlassSheetDismissVelocity
                    ) {
                        requestClose()
                    } else {
                        sheetOffsetY.animateTo(0f, spatial())
                    }
                }
            },
            onSearchToggle = {
                searchOpen = !searchOpen
                if (!searchOpen) search = ""
            },
            onSearchChange = { search = it },
            onSearchClose = {
                searchOpen = false
                search = ""
            },
            onFilterChange = { next ->
                if (filter != next) {
                    filter = next
                    scope.launch { listState.scrollToItem(0) }
                }
            },
            onCopy = { entry ->
                onCopy(entry)
                copiedId = entry.id
            },
            onInsert = { entry -> onInsert(entry) },
            onTogglePin = { entry ->
                scope.launch {
                    withContext(Dispatchers.IO) { store.setPinned(entry.id, !entry.pinned) }
                    ClipboardArchive.notifyChanged()
                    refresh += 1
                }
            },
            onPreview = { entry -> previewEntry = entry },
            onDelete = { entry ->
                scope.launch {
                    withContext(Dispatchers.IO) { store.delete(entry.id) }
                    ClipboardArchive.notifyChanged()
                    refresh += 1
                }
            },
            onClear = {
                if (confirmClear) {
                    scope.launch {
                        withContext(Dispatchers.IO) { store.clear(includePinned = false) }
                        ClipboardArchive.notifyChanged()
                        confirmClear = false
                        refresh += 1
                    }
                } else {
                    confirmClear = true
                }
            },
            onClose = { requestClose() },
        )
    }

    if (miuix) {
        var lastPreview by remember { mutableStateOf<ClipboardEntry?>(null) }
        previewEntry?.let { lastPreview = it }
        val closeSearch = {
            searchOpen = false
            search = ""
        }
        MiuixScaffold(
            modifier = Modifier.fillMaxSize(),
            containerColor = Color.Transparent,
        ) { _ ->
            OverlayBottomSheet(
                show = sheetVisible,
                title = if (quickCommandsMode) "一键指令" else "全局剪贴板",
                startAction = {
                    IconButton(
                        onClick = {
                            if (searchOpen) closeSearch() else searchOpen = true
                        },
                        modifier = Modifier.semantics {
                            contentDescription = if (searchOpen) "关闭搜索" else "搜索"
                        },
                    ) {
                        LineIcon(if (searchOpen) Ic.Close else Ic.Search, C.OnSurfaceVar, 20.dp)
                    }
                },
                endAction = {
                    IconButton(
                        onClick = { requestClose() },
                        modifier = Modifier.semantics { contentDescription = "关闭" },
                    ) {
                        LineIcon(Ic.Close, C.OnSurfaceVar, 20.dp)
                    }
                },
                backgroundColor = C.Bg,
                cornerRadius = Corners.Sheet,
                sheetMaxWidth = 560.dp,
                insideMargin = DpSize(16.dp, 0.dp),
                onDismissRequest = { requestClose() },
                onDismissFinished = { finishDismiss() },
            ) {
                renderSheet(true)
            }
            lastPreview?.let { entry ->
                MiuixClipboardDetailDialog(
                    entry = entry,
                    show = previewEntry != null,
                    copied = copiedId == entry.id,
                    canInsert = canInsert,
                    onDismiss = { previewEntry = null },
                    onCopy = {
                        onCopy(entry)
                        copiedId = entry.id
                    },
                    onInsert = {
                        previewEntry = null
                        onInsert(entry)
                    },
                    onTogglePin = {
                        val nextPinned = !entry.pinned
                        previewEntry = entry.copy(pinned = nextPinned)
                        scope.launch {
                            withContext(Dispatchers.IO) { store.setPinned(entry.id, nextPinned) }
                            ClipboardArchive.notifyChanged()
                            refresh += 1
                        }
                    },
                    onDelete = {
                        previewEntry = null
                        scope.launch {
                            withContext(Dispatchers.IO) { store.delete(entry.id) }
                            ClipboardArchive.notifyChanged()
                            refresh += 1
                        }
                    },
                )
            }
        }
        return
    }

    val glassAlpha by animateFloatAsState(
        targetValue = if (sheetVisible) 1f else 0f,
        animationSpec = tween(durationMillis = MotionTokens.GlassDialogExitMs),
        label = "clipboardSheetExit",
    )
    Box(
        Modifier
            .fillMaxSize()
            .background(C.Scrim.copy(alpha = C.Scrim.alpha * glassAlpha)),
    ) {
        Box(
            Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .fillMaxHeight(0.22f)
                .clickable(enabled = sheetVisible, onClick = { requestClose() }),
        )
        Column(
            Modifier
                .align(Alignment.BottomCenter)
                .widthIn(max = 560.dp)
                .fillMaxWidth()
                .fillMaxHeight(0.78f)
                .navigationBarsPadding()
                .imePadding()
                .graphicsLayer {
                    alpha = glassAlpha
                    translationY = sheetOffsetY.value.coerceAtLeast(0f) +
                        (1f - glassAlpha) * dismissThresholdPx
                },
        ) {
            renderSheet(false)
        }

        previewEntry?.let { entry ->
            ClipboardDetailOverlay(
                entry = entry,
                copied = copiedId == entry.id,
                canInsert = canInsert,
                onCopy = {
                    onCopy(entry)
                    copiedId = entry.id
                },
                onInsert = {
                    previewEntry = null
                    onInsert(entry)
                },
                onTogglePin = {
                    val nextPinned = !entry.pinned
                    previewEntry = entry.copy(pinned = nextPinned)
                    scope.launch {
                        withContext(Dispatchers.IO) { store.setPinned(entry.id, nextPinned) }
                        ClipboardArchive.notifyChanged()
                        refresh += 1
                    }
                },
                onDelete = {
                    previewEntry = null
                    scope.launch {
                        withContext(Dispatchers.IO) { store.delete(entry.id) }
                        ClipboardArchive.notifyChanged()
                        refresh += 1
                    }
                },
                onDismiss = { previewEntry = null },
            )
        }
    }
}

@Composable
private fun ClipboardSheet(
    rows: List<ClipboardEntry>,
    total: Int,
    pinnedCount: Int,
    initialized: Boolean,
    loading: Boolean,
    loadingMore: Boolean,
    listState: LazyListState,
    search: String,
    searchOpen: Boolean,
    searchFocus: FocusRequester,
    filter: ClipboardFilter,
    copiedId: Long?,
    confirmClear: Boolean,
    retentionDays: Int,
    canInsert: Boolean,
    quickCommandsMode: Boolean,
    quickCommands: List<com.flowglass.demo.ui.Cmd>,
    nativeHost: Boolean,
    onQuickCommandsMode: (Boolean) -> Unit,
    onRunQuickCommand: (com.flowglass.demo.ui.Cmd) -> Unit,
    onDragDelta: (Float) -> Unit,
    onDragEnd: (Float) -> Unit,
    onSearchToggle: () -> Unit,
    onSearchChange: (String) -> Unit,
    onSearchClose: () -> Unit,
    onFilterChange: (ClipboardFilter) -> Unit,
    onCopy: (ClipboardEntry) -> Unit,
    onInsert: (ClipboardEntry) -> Unit,
    onTogglePin: (ClipboardEntry) -> Unit,
    onPreview: (ClipboardEntry) -> Unit,
    onDelete: (ClipboardEntry) -> Unit,
    onClear: () -> Unit,
    onClose: () -> Unit,
) {
    val miuix = AppStyle.current == UiStyle.MIUIX
    val shape = RoundedCornerShape(
        topStart = Corners.Sheet,
        topEnd = Corners.Sheet,
        bottomStart = Corners.Card,
        bottomEnd = Corners.Card,
    )
    val sheetModifier = if (nativeHost) {
        Modifier
            .fillMaxWidth()
            .fillMaxHeight(0.78f)
    } else {
        Modifier
            .fillMaxWidth()
            .fillMaxHeight()
            .clip(shape)
            .background(C.Bg)
            .then(
                if (miuix) {
                    Modifier
                } else {
                    Modifier
                        .background(
                            Brush.verticalGradient(
                                listOf(
                                    C.TonalStrong.copy(alpha = 0.56f),
                                    C.Card.copy(alpha = 0.16f),
                                    Color.Transparent,
                                ),
                            ),
                        )
                        .border(
                            1.dp,
                            Brush.verticalGradient(
                                listOf(
                                    C.OnSurface.copy(alpha = 0.16f),
                                    C.Divider,
                                ),
                            ),
                            shape,
                        )
                },
            )
    }
    val subtitle = when {
        quickCommandsMode -> "${quickCommands.size} 条一键指令 · 轻点立即执行"
        !initialized -> "正在读取本机记录…"
        search.isNotBlank() || filter != ClipboardFilter.ALL -> "匹配 $total 条 · 仅本机"
        else -> "$total 条 · 保留 $retentionDays 天 · 仅本机"
    }

    Column(sheetModifier) {
        if (nativeHost) {
            Column(Modifier.fillMaxWidth()) {
                T(subtitle, Type.Caption, color = C.Muted, maxLines = 1)
                if (searchOpen) {
                    Spacer(Modifier.height(8.dp))
                    ClipboardMiuixSearchField(
                        value = search,
                        focusRequester = searchFocus,
                        onValueChange = onSearchChange,
                        onClose = onSearchClose,
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
        } else {
            val dragModifier = Modifier.draggable(
                orientation = Orientation.Vertical,
                state = rememberDraggableState(onDragDelta),
                onDragStopped = { velocity -> onDragEnd(velocity) },
            )
            // Grabber + header share the vertical drag-to-dismiss gesture.
            Column(
                Modifier
                    .fillMaxWidth()
                    .then(dragModifier),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(
                    Modifier
                        .padding(top = 10.dp, bottom = 4.dp)
                        .width(36.dp)
                        .height(4.dp)
                        .clip(CircleShape)
                        .background(C.Muted.copy(alpha = 0.35f)),
                )

                val searchProgress by animateFloatAsState(
                    targetValue = if (searchOpen) 1f else 0f,
                    animationSpec = tween(
                        durationMillis = MotionTokens.GlassClipboardSearchMs,
                        easing = FastOutSlowInEasing,
                    ),
                    label = "clipboardSearch",
                )
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 12.dp, top = 4.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        Modifier
                            .weight(1f)
                            .height(48.dp),
                    ) {
                        Row(
                            Modifier
                                .fillMaxSize()
                                .graphicsLayer { alpha = (1f - searchProgress).coerceIn(0f, 1f) },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                T(
                                    if (quickCommandsMode) "一键指令" else "全局剪贴板",
                                    Type.Title,
                                    FontWeight.Bold,
                                    C.OnSurface,
                                    maxLines = 1,
                                )
                                Spacer(Modifier.height(2.dp))
                                T(subtitle, Type.Caption, color = C.Muted, maxLines = 1)
                            }
                            OverlayIconButton(
                                icon = Ic.Search,
                                contentDescription = "搜索",
                                onClick = onSearchToggle,
                            )
                        }
                        if (searchProgress > 0.001f) {
                            Box(
                                Modifier
                                    .fillMaxSize()
                                    .graphicsLayer {
                                        alpha = searchProgress
                                        scaleX = 0.2f + 0.8f * searchProgress
                                        transformOrigin = TransformOrigin(1f, 0.5f)
                                    },
                                contentAlignment = Alignment.CenterStart,
                            ) {
                                ClipboardSearchField(
                                    value = search,
                                    focusRequester = searchFocus,
                                    onValueChange = onSearchChange,
                                    onClose = onSearchClose,
                                )
                            }
                        }
                    }
                    Spacer(Modifier.width(6.dp))
                    OverlayIconButton(
                        icon = Ic.Close,
                        contentDescription = "关闭",
                        onClick = onClose,
                    )
                }
            }
        }

        if (nativeHost) {
            val tabs = listOf(
                "全部",
                if (pinnedCount > 0) "已置顶 $pinnedCount" else "已置顶",
                "链接",
                "一键指令",
            )
            val selectedIndex = when {
                quickCommandsMode -> 3
                filter == ClipboardFilter.PINNED -> 1
                filter == ClipboardFilter.LINKS -> 2
                else -> 0
            }
            TabRowWithContour(
                tabs = tabs,
                selectedTabIndex = selectedIndex,
                onTabSelected = { index ->
                    when (index) {
                        0 -> {
                            onQuickCommandsMode(false)
                            onFilterChange(ClipboardFilter.ALL)
                        }
                        1 -> {
                            onQuickCommandsMode(false)
                            onFilterChange(ClipboardFilter.PINNED)
                        }
                        2 -> {
                            onQuickCommandsMode(false)
                            onFilterChange(ClipboardFilter.LINKS)
                        }
                        else -> onQuickCommandsMode(true)
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 8.dp),
            )
        } else {
            // Compact filter chips row.
            Row(
                Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(start = 16.dp, end = 16.dp, bottom = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                FilterChip(
                    label = "全部",
                    selected = !quickCommandsMode && filter == ClipboardFilter.ALL,
                    onClick = {
                        onQuickCommandsMode(false)
                        onFilterChange(ClipboardFilter.ALL)
                    },
                )
                FilterChip(
                    label = if (pinnedCount > 0) "已置顶 $pinnedCount" else "已置顶",
                    selected = !quickCommandsMode && filter == ClipboardFilter.PINNED,
                    onClick = {
                        onQuickCommandsMode(false)
                        onFilterChange(ClipboardFilter.PINNED)
                    },
                )
                FilterChip(
                    label = "链接",
                    selected = !quickCommandsMode && filter == ClipboardFilter.LINKS,
                    onClick = {
                        onQuickCommandsMode(false)
                        onFilterChange(ClipboardFilter.LINKS)
                    },
                )
                FilterChip(
                    label = "一键指令",
                    selected = quickCommandsMode,
                    onClick = { onQuickCommandsMode(true) },
                )
            }
        }

        val listPadH = if (nativeHost) 0.dp else 16.dp
        if (quickCommandsMode) {
            if (quickCommands.isEmpty()) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    contentAlignment = Alignment.Center,
                ) {
                    T(
                        if (search.isNotBlank()) "没有匹配的一键指令" else "还没有一键指令，在流光首页创建后会显示在这里",
                        Type.BodySm,
                        color = C.Muted,
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    contentPadding = PaddingValues(start = listPadH, end = listPadH, top = 2.dp, bottom = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(quickCommands, key = { it.id }) { cmd ->
                        if (nativeHost) {
                            MiuixQuickCommandCard(
                                title = cmd.title,
                                desc = cmd.desc,
                                icon = cmd.ic,
                                onClick = { onRunQuickCommand(cmd) },
                            )
                        } else {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(Corners.Card))
                                    .background(C.Card)
                                    .clickable { onRunQuickCommand(cmd) }
                                    .padding(horizontal = 14.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(40.dp)
                                        .clip(CircleShape)
                                        .background(C.Tonal),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    LineIcon(cmd.ic, C.OnSurfaceVar, 20.dp)
                                }
                                Spacer(Modifier.width(12.dp))
                                Column(Modifier.weight(1f)) {
                                    T(cmd.title, Type.CardTitle, FontWeight.SemiBold, C.OnSurface, maxLines = 1)
                                    if (cmd.desc.isNotBlank()) {
                                        Spacer(Modifier.height(2.dp))
                                        T(cmd.desc, Type.Caption, color = C.Muted, maxLines = 1)
                                    }
                                }
                                Spacer(Modifier.width(8.dp))
                                Box(
                                    modifier = Modifier
                                        .clip(CircleShape)
                                        .background(C.PrimarySoft)
                                        .padding(horizontal = 10.dp, vertical = 5.dp),
                                ) {
                                    T("运行", Type.Caption, FontWeight.SemiBold, C.Primary)
                                }
                            }
                        }
                    }
                }
            }
        } else if (loading && !initialized) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentAlignment = Alignment.Center,
            ) {
                Spinner(C.Primary, 20.dp)
            }
        } else if (rows.isEmpty()) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .weight(1f),
            ) {
                EmptyClipboard(
                    searched = search.isNotBlank(),
                    filter = filter,
                )
            }
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentPadding = PaddingValues(start = listPadH, end = listPadH, top = 2.dp, bottom = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(rows, key = { it.id }) { entry ->
                    ClipboardRow(
                        entry = entry,
                        copied = copiedId == entry.id,
                        onSelect = {
                            if (canInsert) onInsert(entry) else onCopy(entry)
                        },
                        onPreview = { onPreview(entry) },
                        onTogglePin = { onTogglePin(entry) },
                        onCopy = { onCopy(entry) },
                        onDelete = { onDelete(entry) },
                    )
                }
                if (loadingMore) {
                    item(key = "loading_more") {
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .padding(vertical = 12.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Spinner(C.Primary, 16.dp)
                        }
                    }
                }
            }
        }

        Row(
            Modifier
                .fillMaxWidth()
                .padding(
                    horizontal = if (nativeHost) 0.dp else 16.dp,
                    vertical = if (nativeHost) 4.dp else 10.dp,
                ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            T(
                when {
                    quickCommandsMode -> "轻点指令立即执行并关闭面板"
                    canInsert -> "轻点输入 · 长按看全文"
                    else -> "轻点复制 · 长按看全文"
                },
                Type.Caption,
                color = C.Muted,
                maxLines = 1,
                modifier = Modifier.weight(1f),
            )
            val hasClearable = !quickCommandsMode && when (filter) {
                ClipboardFilter.PINNED -> false
                ClipboardFilter.ALL -> total > pinnedCount
                ClipboardFilter.LINKS -> total > 0
            }
            if (hasClearable || confirmClear) {
                val clearLabel = when {
                    confirmClear -> "再点一次清空"
                    pinnedCount > 0 -> "清空未置顶"
                    else -> "清空全部"
                }
                if (nativeHost) {
                    TextButton(
                        text = clearLabel,
                        onClick = onClear,
                        modifier = Modifier
                            .heightIn(min = 40.dp)
                            .semantics { contentDescription = clearLabel },
                        minHeight = 40.dp,
                        colors = ButtonDefaults.textButtonColors(
                            color = Color.Transparent,
                            textColor = if (confirmClear) C.WarnText else C.Muted,
                        ),
                        insideMargin = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
                    )
                } else {
                    Box(
                        Modifier
                            .heightIn(min = 40.dp)
                            .clip(CircleShape)
                            .clickable(onClick = onClear)
                            .padding(horizontal = 12.dp, vertical = 4.dp)
                            .semantics { contentDescription = clearLabel },
                        contentAlignment = Alignment.Center,
                    ) {
                        T(
                            clearLabel,
                            Type.Caption,
                            FontWeight.Medium,
                            if (confirmClear) C.WarnText else C.Muted,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun FilterChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val miuix = AppStyle.current == UiStyle.MIUIX
    val bg = when {
        selected -> C.PrimarySoft
        miuix -> C.Card
        else -> C.Tonal
    }
    Box(
        Modifier
            .heightIn(min = 40.dp)
            .clip(CircleShape)
            .selectable(selected = selected, onClick = onClick, role = Role.Tab),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .clip(CircleShape)
                .background(bg)
                .padding(horizontal = 12.dp, vertical = 6.dp),
        ) {
            T(
                label,
                Type.Caption,
                if (selected) FontWeight.SemiBold else FontWeight.Normal,
                if (selected) C.Primary else C.OnSurfaceVar,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun ClipboardSearchField(
    value: String,
    focusRequester: FocusRequester,
    onValueChange: (String) -> Unit,
    onClose: () -> Unit,
) {
    val focusManager = LocalFocusManager.current
    Row(
        Modifier
            .fillMaxWidth()
            .height(40.dp)
            .clip(CircleShape)
            .background(C.Field)
            .padding(start = 12.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        LineIcon(Ic.Search, C.Muted, 16.dp)
        Spacer(Modifier.width(8.dp))
        Box(Modifier.weight(1f)) {
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(focusRequester),
                textStyle = TextStyle(
                    color = C.OnSurface,
                    fontSize = Type.BodySm,
                    fontWeight = FontWeight.Normal,
                ),
                singleLine = true,
                cursorBrush = SolidColor(C.Primary),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { focusManager.clearFocus() }),
            )
            if (value.isEmpty()) {
                T("搜索内容或应用", Type.BodySm, color = C.Muted, maxLines = 1)
            }
        }
        Box(
            Modifier
                .size(40.dp)
                .clip(CircleShape)
                .clickable(role = Role.Button, onClick = onClose)
                .semanticsDescription("关闭搜索"),
            contentAlignment = Alignment.Center,
        ) {
            LineIcon(Ic.Close, C.Muted, 16.dp)
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ClipboardRow(
    entry: ClipboardEntry,
    copied: Boolean,
    onSelect: () -> Unit,
    onPreview: () -> Unit,
    onTogglePin: () -> Unit,
    onCopy: () -> Unit,
    onDelete: () -> Unit,
) {
    val context = LocalContext.current
    val miuix = AppStyle.current == UiStyle.MIUIX
    val app = remember(entry.packageName) { appLabelOrNull(context, entry.packageName) }
    val time = remember(entry.changedAt) { relativeOrShortTime(entry.changedAt) }
    val cleanMime = remember(entry.mimeType) { entry.mimeType.substringBefore(';').trim() }
    val showFullButton = remember(entry.content, entry.truncated) {
        entry.truncated || entry.content.length > LONG_PREVIEW_THRESHOLD || '\n' in entry.content
    }
    if (miuix) {
        Card(
            modifier = Modifier.fillMaxWidth(),
            cornerRadius = Corners.Md,
            insideMargin = PaddingValues(start = 14.dp, end = 8.dp, top = 10.dp, bottom = 8.dp),
            colors = CardDefaults.defaultColors(color = C.Card, contentColor = C.OnSurface),
            onClick = onSelect,
            onLongPress = onPreview,
        ) {
            ClipboardRowBody(
                entry = entry,
                app = app,
                time = time,
                cleanMime = cleanMime,
                showFullButton = showFullButton,
                copied = copied,
                onPreview = onPreview,
                onTogglePin = onTogglePin,
                onCopy = onCopy,
                onDelete = onDelete,
            )
        }
    } else {
        val shape = RoundedCornerShape(Corners.Md)
        val cardModifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(C.Card)
            .border(1.dp, C.Divider, shape)
            .combinedClickable(
                onClick = onSelect,
                onLongClick = onPreview,
            )
            .padding(start = 14.dp, end = 8.dp, top = 10.dp, bottom = 8.dp)
        Column(cardModifier) {
            ClipboardRowBody(
                entry = entry,
                app = app,
                time = time,
                cleanMime = cleanMime,
                showFullButton = showFullButton,
                copied = copied,
                onPreview = onPreview,
                onTogglePin = onTogglePin,
                onCopy = onCopy,
                onDelete = onDelete,
            )
        }
    }
}

@Composable
private fun ClipboardRowBody(
    entry: ClipboardEntry,
    app: String?,
    time: String,
    cleanMime: String,
    showFullButton: Boolean,
    copied: Boolean,
    onPreview: () -> Unit,
    onTogglePin: () -> Unit,
    onCopy: () -> Unit,
    onDelete: () -> Unit,
) {
    T(
        text = entry.content,
        size = Type.BodySm,
        color = C.OnSurface,
        maxLines = 2,
    )
    Spacer(Modifier.height(6.dp))
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            Modifier.weight(1f),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (entry.pinned) {
                LineIcon(Ic.Pin, C.OnSurfaceVar, 16.dp, filled = true)
            }
            if (app != null) {
                T(app, Type.Caption, FontWeight.Medium, C.OnSurfaceVar, maxLines = 1)
            }
            T(time, Type.Caption, color = C.Muted, maxLines = 1)
            T("${entry.contentLength} 字符", Type.Caption, color = C.Muted, maxLines = 1)
            if (cleanMime.isNotEmpty() && !cleanMime.equals("text/plain", ignoreCase = true)) {
                Box(
                    Modifier
                        .clip(CircleShape)
                        .background(C.Tonal)
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                ) {
                    T(cleanMime, Type.Caption, color = C.Muted, maxLines = 1)
                }
            }
            if (entry.truncated) {
                Box(
                    Modifier
                        .clip(CircleShape)
                        .background(C.WarnSoft)
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                ) {
                    T("已截断", Type.Caption, color = C.WarnText, maxLines = 1)
                }
            }
            if (showFullButton) {
                Box(
                    Modifier
                        .heightIn(min = 40.dp)
                        .clip(CircleShape)
                        .clickable(onClick = onPreview)
                        .padding(horizontal = 8.dp)
                        .semanticsDescription("查看全文"),
                    contentAlignment = Alignment.Center,
                ) {
                    T("全文", Type.Caption, FontWeight.Medium, C.Primary, maxLines = 1)
                }
            }
        }
        RowIconAction(
            icon = Ic.Pin,
            tint = if (entry.pinned) C.Primary else C.Muted,
            filled = entry.pinned,
            contentDescription = if (entry.pinned) "取消置顶" else "置顶",
            onClick = onTogglePin,
        )
        RowIconAction(
            icon = if (copied) Ic.Check else Ic.Copy,
            tint = if (copied) C.GoodText else C.OnSurfaceVar,
            filled = false,
            contentDescription = if (copied) "已复制" else "复制",
            onClick = onCopy,
        )
        RowIconAction(
            icon = Ic.TrashMin,
            tint = C.Muted,
            filled = false,
            contentDescription = "删除",
            onClick = onDelete,
        )
    }
}

@Composable
private fun RowIconAction(
    icon: Ic,
    tint: Color,
    filled: Boolean,
    contentDescription: String,
    onClick: () -> Unit,
) {
    val miuix = AppStyle.current == UiStyle.MIUIX
    val description = Modifier.semanticsDescription(contentDescription)
    if (miuix) {
        IconButton(
            onClick = onClick,
            modifier = Modifier
                .size(40.dp)
                .then(description),
        ) {
            LineIcon(icon, tint, 20.dp, filled = filled)
        }
    } else {
        Box(
            Modifier
                .size(40.dp)
                .clip(CircleShape)
                .clickable(role = Role.Button, onClick = onClick)
                .then(description),
            contentAlignment = Alignment.Center,
        ) {
            LineIcon(icon, tint, 16.dp, filled = filled)
        }
    }
}

@Composable
private fun ClipboardDetailOverlay(
    entry: ClipboardEntry,
    copied: Boolean,
    canInsert: Boolean,
    onCopy: () -> Unit,
    onInsert: () -> Unit,
    onTogglePin: () -> Unit,
    onDelete: () -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val app = remember(entry.packageName) { appLabelOrNull(context, entry.packageName) }
    val shape = RoundedCornerShape(Corners.Card)
    Box(
        Modifier
            .fillMaxSize()
            .background(C.Scrim)
            .clickable(onClick = onDismiss)
            .padding(horizontal = 20.dp, vertical = 32.dp),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier
                .widthIn(max = 520.dp)
                .fillMaxWidth()
                .clip(shape)
                .background(C.Card)
                .clickable(enabled = false, onClick = {})
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    T(
                        app ?: "剪贴板全文",
                        Type.CardTitle,
                        FontWeight.Bold,
                        C.OnSurface,
                        maxLines = 1,
                    )
                    Spacer(Modifier.height(2.dp))
                    T(
                        "${entry.changedAtText} · ${entry.contentLength} 字符",
                        Type.Caption,
                        color = C.Muted,
                        maxLines = 1,
                    )
                }
                OverlayIconButton(
                    icon = Ic.Close,
                    contentDescription = "关闭详情",
                    onClick = onDismiss,
                )
            }

            Box(
                Modifier
                    .fillMaxWidth()
                    .height(260.dp)
                    .clip(RoundedCornerShape(Corners.Md))
                    .background(C.Tonal)
                    .verticalScroll(rememberScrollState())
                    .padding(12.dp),
            ) {
                SelectionContainer {
                    T(entry.content, Type.BodySm, color = C.OnSurface)
                }
            }

            if (entry.truncated) {
                T(
                    "原文超出存储上限（共 ${entry.contentLength} 字符），此处仅保留前缀。",
                    Type.Caption,
                    color = C.WarnText,
                )
            }

            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                DetailActionPill(
                    label = if (entry.pinned) "已置顶" else "置顶",
                    icon = Ic.Pin,
                    filled = entry.pinned,
                    accent = entry.pinned,
                    onClick = onTogglePin,
                    modifier = Modifier.weight(1f),
                )
                DetailActionPill(
                    label = if (copied) "已复制" else "复制",
                    icon = if (copied) Ic.Check else Ic.Copy,
                    filled = false,
                    accent = !canInsert,
                    onClick = onCopy,
                    modifier = Modifier.weight(1f),
                )
                if (canInsert) {
                    DetailActionPill(
                        label = "输入",
                        icon = Ic.ArrowRight,
                        filled = false,
                        accent = true,
                        onClick = onInsert,
                        modifier = Modifier.weight(1f),
                    )
                }
                Box(
                    Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .background(C.Tonal)
                        .clickable(onClick = onDelete)
                        .semanticsDescription("删除此记录"),
                    contentAlignment = Alignment.Center,
                ) {
                    LineIcon(Ic.TrashMin, C.Muted, 20.dp)
                }
            }
        }
    }
}

@Composable
private fun DetailActionPill(
    label: String,
    icon: Ic,
    filled: Boolean,
    accent: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier
            .heightIn(min = 48.dp)
            .clip(CircleShape)
            .background(if (accent) C.PrimarySoft else C.Tonal)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp)
            .semanticsDescription(label),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        LineIcon(icon, C.OnSurfaceVar, 16.dp, filled = filled)
        Spacer(Modifier.width(6.dp))
        T(
            label,
            Type.Label,
            FontWeight.SemiBold,
            if (accent) C.Primary else C.OnSurface,
            maxLines = 1,
        )
    }
}

@Composable
private fun EmptyClipboard(searched: Boolean, filter: ClipboardFilter) {
    val title = when {
        searched -> "没有找到匹配记录"
        filter == ClipboardFilter.PINNED -> "还没有置顶记录"
        filter == ClipboardFilter.LINKS -> "还没有链接记录"
        else -> "还没有剪贴板记录"
    }
    val hint = when {
        searched -> "试试其他关键词或应用名"
        filter == ClipboardFilter.PINNED -> "点击条目右侧图钉即可固定常用内容"
        filter == ClipboardFilter.LINKS -> "复制包含网址的文本会自动归类到这里"
        else -> "复制一段文字，这里会自动保存"
    }
    Column(
        Modifier
            .fillMaxSize()
            .padding(horizontal = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(
            Modifier
                .size(48.dp)
                .clip(RoundedCornerShape(Corners.Md))
                .background(C.Card),
            contentAlignment = Alignment.Center,
        ) {
            val icon = when {
                searched -> Ic.Search
                filter == ClipboardFilter.PINNED -> Ic.Pin
                filter == ClipboardFilter.LINKS -> Ic.Link
                else -> Ic.Copy
            }
            LineIcon(icon, C.Muted, 20.dp)
        }
        Spacer(Modifier.height(12.dp))
        T(title, Type.BodySm, FontWeight.Medium, C.OnSurfaceVar)
        Spacer(Modifier.height(4.dp))
        T(hint, Type.Caption, color = C.Muted)
    }
}

@Composable
private fun ClipboardMiuixSearchField(
    value: String,
    focusRequester: FocusRequester,
    onValueChange: (String) -> Unit,
    onClose: () -> Unit,
) {
    val focusManager = LocalFocusManager.current
    MiuixTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = Modifier
            .fillMaxWidth()
            .focusRequester(focusRequester),
        singleLine = true,
        placeholder = "搜索内容或应用",
        textStyle = TextStyle(
            color = C.OnSurface,
            fontSize = Type.BodySm,
            fontWeight = FontWeight.Normal,
        ),
        containerColor = C.Field,
        insideMargin = DpSize(12.dp, 10.dp),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        onDone = { focusManager.clearFocus() },
        leadingIcon = { LineIcon(Ic.Search, C.Muted, 16.dp) },
        trailingIcon = {
            IconButton(
                onClick = onClose,
                modifier = Modifier.semantics { contentDescription = "关闭搜索" },
            ) {
                LineIcon(Ic.Close, C.Muted, 16.dp)
            }
        },
    )
}

@Composable
private fun MiuixQuickCommandCard(
    title: String,
    desc: String,
    icon: Ic,
    onClick: () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        cornerRadius = Corners.Card,
        insideMargin = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
        colors = CardDefaults.defaultColors(color = C.Card, contentColor = C.OnSurface),
        onClick = onClick,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(C.Tonal),
                contentAlignment = Alignment.Center,
            ) {
                LineIcon(icon, C.OnSurfaceVar, 20.dp)
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                T(title, Type.CardTitle, FontWeight.SemiBold, C.OnSurface, maxLines = 1)
                if (desc.isNotBlank()) {
                    Spacer(Modifier.height(2.dp))
                    T(desc, Type.Caption, color = C.Muted, maxLines = 1)
                }
            }
            Spacer(Modifier.width(8.dp))
            Box(
                modifier = Modifier
                    .clip(CircleShape)
                    .background(C.PrimarySoft)
                    .padding(horizontal = 10.dp, vertical = 5.dp),
            ) {
                T("运行", Type.Caption, FontWeight.SemiBold, C.Primary)
            }
        }
    }
}

@Composable
private fun MiuixClipboardDetailDialog(
    entry: ClipboardEntry,
    show: Boolean,
    copied: Boolean,
    canInsert: Boolean,
    onDismiss: () -> Unit,
    onCopy: () -> Unit,
    onInsert: () -> Unit,
    onTogglePin: () -> Unit,
    onDelete: () -> Unit,
) {
    val context = LocalContext.current
    val app = remember(entry.packageName) { appLabelOrNull(context, entry.packageName) }
    OverlayDialog(
        show = show,
        title = app ?: "剪贴板全文",
        summary = "${entry.changedAtText} · ${entry.contentLength} 字符",
        backgroundColor = C.Card,
        onDismissRequest = onDismiss,
        outsideMargin = DpSize(20.dp, 24.dp),
        insideMargin = DpSize(20.dp, 20.dp),
        maxWidth = 520.dp,
    ) {
        Column(
            Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(260.dp)
                    .clip(RoundedCornerShape(Corners.Md))
                    .background(C.Tonal)
                    .verticalScroll(rememberScrollState())
                    .padding(12.dp),
            ) {
                SelectionContainer {
                    T(entry.content, Type.BodySm, color = C.OnSurface)
                }
            }
            if (entry.truncated) {
                T(
                    "原文超出存储上限（共 ${entry.contentLength} 字符），此处仅保留前缀。",
                    Type.Caption,
                    color = C.WarnText,
                )
            }
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                MiuixDetailAction(
                    label = if (entry.pinned) "已置顶" else "置顶",
                    icon = Ic.Pin,
                    filled = entry.pinned,
                    accent = entry.pinned,
                    onClick = onTogglePin,
                    modifier = Modifier.weight(1f),
                )
                MiuixDetailAction(
                    label = if (copied) "已复制" else "复制",
                    icon = if (copied) Ic.Check else Ic.Copy,
                    filled = false,
                    accent = !canInsert,
                    onClick = onCopy,
                    modifier = Modifier.weight(1f),
                )
                if (canInsert) {
                    MiuixDetailAction(
                        label = "输入",
                        icon = Ic.ArrowRight,
                        filled = false,
                        accent = true,
                        onClick = onInsert,
                        modifier = Modifier.weight(1f),
                    )
                }
                IconButton(
                    onClick = onDelete,
                    modifier = Modifier
                        .size(48.dp)
                        .semantics { contentDescription = "删除此记录" },
                ) {
                    LineIcon(Ic.TrashMin, C.Muted, 20.dp)
                }
            }
        }
    }
}

@Composable
private fun MiuixDetailAction(
    label: String,
    icon: Ic,
    filled: Boolean,
    accent: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Button(
        onClick = onClick,
        modifier = modifier
            .heightIn(min = 48.dp)
            .semantics { contentDescription = label },
        colors = ButtonDefaults.buttonColors(
            color = if (accent) C.PrimarySoft else C.Tonal,
            contentColor = if (accent) C.Primary else C.OnSurface,
        ),
        insideMargin = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
    ) {
        LineIcon(icon, C.OnSurfaceVar, 16.dp, filled = filled)
        Spacer(Modifier.width(4.dp))
        T(
            label,
            Type.Label,
            FontWeight.SemiBold,
            if (accent) C.Primary else C.OnSurface,
            maxLines = 1,
        )
    }
}

@Composable
private fun OverlayIconButton(
    icon: Ic,
    contentDescription: String,
    onClick: () -> Unit,
) {
    val miuix = AppStyle.current == UiStyle.MIUIX
    Box(
        Modifier
            .size(40.dp)
            .clip(CircleShape)
            .background(if (miuix) C.Card else C.Tonal)
            .then(if (miuix) Modifier else Modifier.border(1.dp, C.Divider, CircleShape))
            .clickable(role = Role.Button, onClick = onClick)
            .semanticsDescription(contentDescription),
        contentAlignment = Alignment.Center,
    ) {
        LineIcon(icon, C.OnSurfaceVar, 20.dp)
    }
}

private fun Modifier.semanticsDescription(description: String): Modifier =
    this.semantics { contentDescription = description }

private fun appLabelOrNull(context: android.content.Context, packageName: String): String? {
    if (packageName.isBlank()) return null
    when (packageName) {
        "com.android.chrome" -> return "Chrome"
        "com.microsoft.emmx" -> return "Edge"
        "com.tencent.mm" -> return "微信"
        "com.android.systemui" -> return "系统 UI"
        "tv.danmaku.bili" -> return "哔哩哔哩"
    }
    return runCatching {
        val pm = context.packageManager
        val info = pm.getApplicationInfo(packageName, 0)
        pm.getApplicationLabel(info).toString()
    }.getOrDefault(packageName)
}

private fun relativeOrShortTime(epochMs: Long): String {
    val now = System.currentTimeMillis()
    val diff = now - epochMs
    if (diff in 0 until 60_000L) return "刚刚"
    if (diff in 60_000L until 3_600_000L) return "${diff / 60_000L} 分钟前"
    val nowCal = Calendar.getInstance().apply { timeInMillis = now }
    val targetCal = Calendar.getInstance().apply { timeInMillis = epochMs }
    val sameYear = nowCal.get(Calendar.YEAR) == targetCal.get(Calendar.YEAR)
    val sameDay = sameYear && nowCal.get(Calendar.DAY_OF_YEAR) == targetCal.get(Calendar.DAY_OF_YEAR)
    val pattern = when {
        sameDay -> "HH:mm"
        sameYear -> "MM-dd HH:mm"
        else -> "yyyy-MM-dd"
    }
    return SimpleDateFormat(pattern, Locale.getDefault()).format(Date(epochMs))
}

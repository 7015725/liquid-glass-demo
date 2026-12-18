package com.flowglass.demo.system.clipboard

import com.kyant.shapes.RoundedRectangle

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
import com.flowglass.demo.ui.CouiMotionTokens
import com.flowglass.demo.ui.Ic
import com.flowglass.demo.ui.InlineActionStyle
import com.flowglass.demo.ui.InlineTextAction
import com.flowglass.demo.ui.LineIcon
import com.flowglass.demo.ui.ThemedTextField
import com.flowglass.demo.ui.MotionTokens
import com.flowglass.demo.ui.Spinner
import com.flowglass.demo.ui.T
import com.flowglass.demo.ui.Type
import com.flowglass.demo.ui.UiStyle
import com.flowglass.demo.ui.couiTopSheetShape
import com.flowglass.demo.ui.spatial
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.Scaffold as MiuixScaffold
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
    val miuix = AppStyle.current.usesMiuixControls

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
    var rows by remember { mutableStateOf<List<ClipboardEntry>>(emptyList()) }
    var total by remember { mutableIntStateOf(0) }
    var initialized by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(true) }
    var loadingMore by remember { mutableStateOf(false) }
    var refresh by remember { mutableIntStateOf(0) }
    var copiedId by remember { mutableStateOf<Long?>(null) }
    var previewEntry by remember { mutableStateOf<ClipboardEntry?>(null) }

    val sheetOffsetY = remember { Animatable(0f) }
    val dismissThresholdPx = with(density) { MotionTokens.GlassSheetDismissDp.dp.toPx() }
    val coui = AppStyle.current == UiStyle.COUI
    val sheetAlpha = remember { Animatable(if (sheetVisible) 1f else 0f) }

    LaunchedEffect(closeRequested) {
        if (closeRequested) sheetVisible = false
    }
    LaunchedEffect(sheetVisible, miuix) {
        if (miuix) return@LaunchedEffect
        if (sheetVisible) {
            if (coui) {
                sheetAlpha.animateTo(1f, CouiMotionTokens.menuOpenOpacity())
            } else {
                sheetAlpha.animateTo(1f, tween(MotionTokens.GlassDialogExitMs))
            }
        } else {
            if (coui) {
                sheetAlpha.animateTo(0f, CouiMotionTokens.menuCloseOpacity())
            } else {
                sheetAlpha.animateTo(0f, tween(MotionTokens.GlassDialogExitMs))
            }
            finishDismiss()
        }
    }

    LaunchedEffect(search, refreshTick, refresh) {
        loading = true
        if (search.isNotBlank()) delay(180)
        val firstPage = withContext(Dispatchers.IO) {
            store.query(ClipboardQuery(search = search, limit = PAGE_SIZE, offset = 0, filter = ClipboardFilter.ALL))
        }
        rows = firstPage.rows
        total = firstPage.total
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

    LaunchedEffect(shouldLoadMore, rows.size, search) {
        if (!shouldLoadMore) return@LaunchedEffect
        loadingMore = true
        val offset = rows.size
        val nextPage = withContext(Dispatchers.IO) {
            store.query(ClipboardQuery(search = search, limit = PAGE_SIZE, offset = offset, filter = ClipboardFilter.ALL))
        }
        val seen = rows.mapTo(HashSet(rows.size)) { it.id }
        val appended = nextPage.rows.filter { seen.add(it.id) }
        rows = rows + appended
        total = nextPage.total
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

    val renderSheet: @Composable (Boolean) -> Unit = { nativeHost ->
        ClipboardSheet(
            rows = rows,
            total = total,
            initialized = initialized,
            loading = loading,
            loadingMore = loadingMore,
            listState = listState,
            search = search,
            searchOpen = searchOpen,
            searchFocus = searchFocus,
            copiedId = copiedId,
            canInsert = canInsert,
            nativeHost = nativeHost,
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
            onClose = { requestClose() },
        )
    }

    if (miuix) {
        var lastPreview by remember { mutableStateOf<ClipboardEntry?>(null) }
        previewEntry?.let { lastPreview = it }
        MiuixScaffold(
            modifier = Modifier.fillMaxSize(),
            containerColor = Color.Transparent,
        ) { _ ->
            OverlayBottomSheet(
                show = sheetVisible,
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

    val glassAlpha = sheetAlpha.value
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
    initialized: Boolean,
    loading: Boolean,
    loadingMore: Boolean,
    listState: LazyListState,
    search: String,
    searchOpen: Boolean,
    searchFocus: FocusRequester,
    copiedId: Long?,
    canInsert: Boolean,
    nativeHost: Boolean,
    onDragDelta: (Float) -> Unit,
    onDragEnd: (Float) -> Unit,
    onSearchToggle: () -> Unit,
    onSearchChange: (String) -> Unit,
    onSearchClose: () -> Unit,
    onCopy: (ClipboardEntry) -> Unit,
    onInsert: (ClipboardEntry) -> Unit,
    onTogglePin: (ClipboardEntry) -> Unit,
    onPreview: (ClipboardEntry) -> Unit,
    onDelete: (ClipboardEntry) -> Unit,
    onClose: () -> Unit,
) {
    val miuix = AppStyle.current.usesMiuixControls
    val shape = if (AppStyle.current == UiStyle.COUI) {
        couiTopSheetShape()
    } else {
        RoundedCornerShape(
            topStart = Corners.Sheet,
            topEnd = Corners.Sheet,
            bottomStart = Corners.Card,
            bottomEnd = Corners.Card,
        )
    }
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
                if (miuix || !AppStyle.current.usesGlassBackdrop) {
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
    Column(sheetModifier) {
        if (nativeHost) {
            Row(
                Modifier.fillMaxWidth().padding(bottom = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (searchOpen) {
                    ClipboardMiuixSearchField(
                        value = search,
                        focusRequester = searchFocus,
                        onValueChange = onSearchChange,
                        onClose = onSearchClose,
                        modifier = Modifier.weight(1f),
                    )
                } else {
                    OverlayIconButton(
                        icon = Ic.Search,
                        contentDescription = "搜索",
                        onClick = onSearchToggle,
                    )
                    Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                        T("全局剪贴板", Type.Title, FontWeight.Bold, C.OnSurface, maxLines = 1)
                    }
                }
                Spacer(Modifier.width(4.dp))
                OverlayIconButton(
                    icon = Ic.Close,
                    contentDescription = "关闭",
                    onClick = onClose,
                )
            }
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
                        .padding(top = 4.dp)
                        .width(32.dp)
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
                        .padding(start = 12.dp, end = 8.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        Modifier
                            .weight(1f)
                            .height(40.dp),
                    ) {
                        Row(
                            Modifier
                                .fillMaxSize()
                                .graphicsLayer { alpha = (1f - searchProgress).coerceIn(0f, 1f) },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            T(
                                "全局剪贴板",
                                Type.Title,
                                FontWeight.Bold,
                                C.OnSurface,
                                maxLines = 1,
                                modifier = Modifier.weight(1f),
                            )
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

        val listPadH = if (nativeHost) 0.dp else 16.dp
        if (loading && !initialized) {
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
                EmptyClipboard(searched = search.isNotBlank())
            }
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentPadding = PaddingValues(start = listPadH, end = listPadH, top = 2.dp, bottom = 6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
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
    val miuix = AppStyle.current.usesMiuixControls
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
            insideMargin = PaddingValues(start = 12.dp, end = 6.dp, top = 8.dp, bottom = 6.dp),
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
        val shape = if (AppStyle.current == UiStyle.COUI) RoundedRectangle(Corners.Card) else RoundedCornerShape(Corners.Md)
        val cardModifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(C.Card)
            .border(1.dp, C.Divider, shape)
            .combinedClickable(
                onClick = onSelect,
                onLongClick = onPreview,
            )
            .padding(start = 12.dp, end = 6.dp, top = 8.dp, bottom = 6.dp)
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
                InlineTextAction(
                    text = "全文",
                    style = InlineActionStyle.Link,
                ) { onPreview() }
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
    val miuix = AppStyle.current.usesMiuixControls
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
    val shape = if (AppStyle.current == UiStyle.COUI) RoundedRectangle(Corners.Dialog) else RoundedCornerShape(Corners.Card)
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
                    .clip(if (AppStyle.current == UiStyle.COUI) RoundedRectangle(Corners.Md) else RoundedCornerShape(Corners.Md))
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
private fun EmptyClipboard(searched: Boolean) {
    val title = if (searched) "没有找到匹配记录" else "还没有剪贴板记录"
    val hint = if (searched) "试试其他关键词或应用名" else "复制一段文字，这里会自动保存"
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
                .clip(if (AppStyle.current == UiStyle.COUI) RoundedRectangle(Corners.Md) else RoundedCornerShape(Corners.Md))
                .background(C.Card),
            contentAlignment = Alignment.Center,
        ) {
            LineIcon(if (searched) Ic.Search else Ic.Copy, C.Muted, 20.dp)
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
    modifier: Modifier = Modifier,
) {
    val focusManager = LocalFocusManager.current
    ThemedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier
            .focusRequester(focusRequester),
        singleLine = true,
        placeholder = "搜索内容或应用",
        textStyle = TextStyle(
            color = C.OnSurface,
            fontSize = Type.BodySm,
            fontWeight = FontWeight.Normal,
        ),
        containerColor = C.Field,
        insideMargin = DpSize(12.dp, 8.dp),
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
                    .clip(if (AppStyle.current == UiStyle.COUI) RoundedRectangle(Corners.Md) else RoundedCornerShape(Corners.Md))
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
    if (AppStyle.current.usesMiuixControls) {
        IconButton(
            onClick = onClick,
            modifier = Modifier.size(40.dp).semantics { this.contentDescription = contentDescription },
        ) {
            LineIcon(icon, C.OnSurfaceVar, 20.dp)
        }
        return
    }
    Box(
        Modifier
            .size(40.dp)
            .clip(CircleShape)
            .background(C.Tonal)
            .border(1.dp, C.Divider, CircleShape)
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

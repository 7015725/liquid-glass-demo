package com.flowglass.demo.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import android.app.Activity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import com.flowglass.demo.liquid.LiquidBottomTab
import com.flowglass.demo.liquid.LiquidBottomTabs
import com.flowglass.demo.liquid.LiquidButton
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.shapes.Capsule
import top.yukonga.miuix.kmp.basic.FloatingNavigationBar
import top.yukonga.miuix.kmp.basic.FloatingNavigationBarItem
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.Scaffold as MiuixScaffold
import top.yukonga.miuix.kmp.basic.ScrollBehavior
import top.yukonga.miuix.kmp.basic.SmallTopAppBar
import top.yukonga.miuix.kmp.basic.TopAppBar
import top.yukonga.miuix.kmp.basic.TopAppBarState
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.overScrollVertical
import top.yukonga.miuix.kmp.utils.scrollEndHaptic

internal sealed interface ActiveAppOverlay {
    data class CreateMenu(val tab: Int) : ActiveAppOverlay
    data class TemplateGallery(val initialAutoFilter: Boolean?) : ActiveAppOverlay
}

@Composable
private fun AppThemeRoot(dark: Boolean, content: @Composable () -> Unit) {
    if (AppStyle.current == UiStyle.MIUIX) {
        MiuixTheme(colors = miuixColorScheme(C.palette, dark), textStyles = MiuixTextStyles) {
            content()
        }
    } else {
        content()
    }
}

private data class Dest(val title: String, val label: String, val ic: Ic)

private val Dests = listOf(
    Dest("概览", "概览", Ic.Home),
    Dest("自动指令", "自动指令", Ic.Grid),
    Dest("一键指令", "一键指令", Ic.Tap),
    Dest("设置", "设置", Ic.Settings),
)

@Composable
internal fun TopBarSearchAction(state: AppState, tab: Int, setTab: (Int) -> Unit) {
    Box(
        Modifier.size(40.dp).clip(Capsule())
            .semantics { contentDescription = "搜索" }
            .pressable {
                if (tab != 1 && tab != 2) setTab(1)
                state.query = ""
            },
        contentAlignment = Alignment.Center
    ) { LineIcon(Ic.Search, C.OnSurface, 24.dp) }
}

@Composable
fun FlowGlassApp() {
    val localContext = LocalContext.current
    val appContext = localContext.applicationContext
    var themeMode by remember { mutableStateOf(AppearanceSettings.read(appContext)) }
    val systemDark = isSystemInDarkTheme()
    val dark = when (themeMode) {
        ThemeMode.SYSTEM -> systemDark
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }
    // Synchronize palette dark flag during composition so the first frame uses the matching palette.
    C.dark = dark
    val view = LocalView.current
    SideEffect {
        val window = (localContext as? Activity)?.window ?: return@SideEffect
        WindowCompat.getInsetsController(window, view).apply {
            isAppearanceLightStatusBars = !dark
            isAppearanceLightNavigationBars = !dark
        }
    }

    val state = rememberStoredAppState()
    if (state == null) {
        LoadingScreen()
        return
    }

    // Root tier gates the editor's action catalog, so seed it once at startup instead of
    // waiting for the user to open settings: the persisted grant makes this prompt-free.
    LaunchedEffect(Unit) { if (state.root == null) state.root = com.flowglass.demo.system.Root.check(request = false) }
    LaunchedEffect(state.running, state.autoCmds.count { it.enabled }) {
        if (state.running && state.autoCmds.any { it.enabled }) {
            com.flowglass.demo.system.trigger.TriggerService.ensureStarted(appContext, allowLocationUpgrade = true)
        }
    }
    val backdrop = rememberLayerBackdrop()
    var nav by rememberSaveable(stateSaver = NavSnapshotSaver) { mutableStateOf(NavSnapshot()) }
    val tab = nav.tab
    var activeOverlay by remember { mutableStateOf<ActiveAppOverlay?>(null) }
    val createAnchor = remember { mutableStateOf<androidx.compose.ui.geometry.Rect?>(null) }
    fun clearStateOverlays() {
        state.historyOpen = false
        state.selectedLog = null
        state.menu = null
        state.renaming = null
        state.categoryCreatingAuto = null
        state.categoryAssigningId = null
    }
    fun openOverlay(next: ActiveAppOverlay) {
        clearStateOverlays()
        activeOverlay = next
    }
    fun setTab(value: Int) {
        activeOverlay = null
        state.categoryCreatingAuto = null
        nav = nav.copy(tab = value.coerceIn(0, Dests.lastIndex))
    }
    LaunchedEffect(tab, state.query, state.editing) {
        if (activeOverlay is ActiveAppOverlay.CreateMenu) activeOverlay = null
    }
    LaunchedEffect(
        state.historyOpen,
        state.selectedLog,
        state.menu,
        state.renaming,
        state.categoryCreatingAuto,
        state.categoryAssigningId,
    ) {
        if (
            state.historyOpen ||
            state.selectedLog != null ||
            state.menu != null ||
            state.renaming != null ||
            state.categoryCreatingAuto != null ||
            state.categoryAssigningId != null
        ) {
            activeOverlay = null
        }
    }
    var navRestored by remember(state) { mutableStateOf(false) }
    LaunchedEffect(state) {
        if (!navRestored) {
            nav = restoreNavigation(state, nav)
            navRestored = true
        }
    }
    // Read the draft state in composition (not only inside SideEffect) so opening or closing
    // a draft recomposes this scope and the snapshot below is rewritten.
    val draftOpen = state.componentDraft != null
    val autoCategoryId = state.autoCategoryId
    val oneTapCategoryId = state.oneTapCategoryId
    val onlyEnabled = state.onlyEnabled
    // Keep the saveable snapshot in step with navigation performed directly on AppState.
    SideEffect {
        if (navRestored) {
            val next = nav.copy(
                editing = state.editing ?: 0L,
                actionCmd = state.actionEditingCmd ?: 0L,
                action = state.actionEditing ?: 0L,
                settingsPage = state.settingsPage,
                blockPath = state.blockPath,
                draft = draftOpen,
                autoCategoryId = autoCategoryId,
                oneTapCategoryId = oneTapCategoryId,
                onlyEnabled = onlyEnabled,
            )
            if (next != nav) nav = next
        }
    }
    val scrolls = remember { mutableMapOf<Int, ScrollState>() }
    fun scrollOf(key: Int) = scrolls.getOrPut(key) { ScrollState(0) }
    val statusTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    PermissionResumeEffect(state)

    // Single root MiuixTheme wrapper covering both authorization detours and the main app shell.
    AppThemeRoot(dark = dark) {
        // A component's permission page is a detour, not a tab change. Neither editor is mounted
        // here: otherwise it would still own system Back and cover the settings content.
        val authorizationPage = state.componentAuthorizationPage
        if (authorizationPage != null) {
            val closeAuthorization = { state.componentAuthorizationPage = null }
            BackHandler(onBack = closeAuthorization)
            val authTitle = SettingsPage.title(authorizationPage)
            Box(Modifier.fillMaxSize().background(C.Bg)) {
                if (AppStyle.current == UiStyle.MIUIX) {
                    val authScrollBehavior = MiuixScrollBehavior()
                    MiuixScaffold(
                        containerColor = C.Bg,
                        topBar = {
                            SmallTopAppBar(
                                title = authTitle,
                                color = C.Bg,
                                titleColor = C.OnSurface,
                                scrollBehavior = authScrollBehavior,
                                navigationIcon = {
                                    IconButton(
                                        onClick = closeAuthorization,
                                        modifier = Modifier
                                            .padding(start = 12.dp)
                                            .semantics { contentDescription = "返回" },
                                    ) {
                                        LineIcon(Ic.Back, C.OnSurface, 24.dp)
                                    }
                                },
                            )
                        },
                    ) { innerPadding ->
                        PageColumn(
                            scrollOf(30 + authorizationPage), statusTop, navBottom, authTitle,
                            collapse = { 0f },
                            onBack = closeAuthorization,
                            flat = true,
                            includeInlineHeader = false,
                            scrollBehavior = authScrollBehavior,
                            scaffoldPadding = innerPadding,
                        ) {
                            SettingsHost(state, authorizationPage)
                        }
                    }
                } else {
                    PageColumn(
                        scrollOf(30 + authorizationPage), statusTop, navBottom, authTitle,
                        collapse = { 0f },
                        onBack = closeAuthorization,
                        flat = true,
                    ) {
                        SettingsHost(state, authorizationPage)
                    }
                }
                PermissionPromptHost(state)
                AppSnackbarOverlay(
                    bottomClearance = 16.dp,
                    modifier = Modifier.align(Alignment.BottomCenter),
                )
            }
            return@AppThemeRoot
        }

        // settings sub pages get their own page key so each keeps its own scroll position
        val pageKey = if (tab == 3) 30 + state.settingsPage else tab
        fun titleOf(key: Int) = when {
            key == 30 + SettingsPage.LogChannel ->
                com.flowglass.demo.system.log.DiagnosticChannel.entries
                    .firstOrNull { it.id == state.activeLogChannelId }?.title
                    ?: SettingsPage.title(SettingsPage.LogChannel)
            key == 30 + SettingsPage.QuickTileEditor ->
                "磁贴槽位 ${state.activeQuickTileSlot}"
            key == 30 + SettingsPage.QuickPanelEditor ->
                state.activeQuickPanelId
                    ?.let { com.flowglass.demo.system.quickpanel.QuickPanelStore.cachedName(it) }
                    ?: SettingsPage.title(SettingsPage.QuickPanelEditor)
            key >= 30 -> SettingsPage.title(key - 30)
            else -> Dests[key].title
        }
        BackHandler(enabled = state.query != null) { state.query = null }
        BackHandler(enabled = activeOverlay != null) { activeOverlay = null }
        BackHandler(enabled = state.menu != null || state.renaming != null) {
            state.menu = null
            state.renaming = null
        }
        val settingsBackModifier = rememberPredictiveBackModifier(
            enabled = tab == 3 && state.settingsPage != SettingsPage.Main,
            onBack = { state.settingsPage = SettingsPage.parentOf(state.settingsPage) },
        )
        val density = LocalDensity.current

        // bottom bar and Miuix top bar sink on actual scroll-down, float back on scroll-up/top
        val currentScroll = scrollOf(pageKey)
        val hideThresholdPx = with(density) { 24.dp.toPx() }
        val atTop by remember(currentScroll, hideThresholdPx) {
            derivedStateOf { currentScroll.value <= hideThresholdPx }
        }
        var chromeVisible by remember { mutableStateOf(true) }
        LaunchedEffect(pageKey, atTop) {
            if (atTop) chromeVisible = true
        }
        LaunchedEffect(pageKey) { chromeVisible = true }
        val topBarVisible = chromeVisible || state.query != null || activeOverlay != null
        val navHide by animateFloatAsState(if (chromeVisible) 0f else 1f, spatial(), label = "navHide")
        val topBarHide by animateFloatAsState(if (topBarVisible) 0f else 1f, spatial(), label = "topBarHide")
        val connection = remember(currentScroll, hideThresholdPx) {
            object : NestedScrollConnection {
                override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                    if (available.y > 4f) chromeVisible = true
                    return Offset.Zero
                }

                override fun onPostScroll(
                    consumed: Offset,
                    available: Offset,
                    source: NestedScrollSource,
                ): Offset {
                    if (consumed.y < -4f && currentScroll.value > hideThresholdPx) {
                        chromeVisible = false
                    } else if (consumed.y > 4f) {
                        chromeVisible = true
                    }
                    return Offset.Zero
                }
            }
        }

        // large title collapses into the top bar (Glass mode)
        val collapse by remember(currentScroll) {
            derivedStateOf {
                val px = currentScroll.value.toFloat()
                val start = with(density) { 20.dp.toPx() }
                val range = with(density) { 44.dp.toPx() }
                ((px - start) / range).coerceIn(0f, 1f)
            }
        }

        val miuixTopBarStates = remember { mutableMapOf<Int, TopAppBarState>() }
        fun miuixTopBarStateOf(key: Int) =
            miuixTopBarStates.getOrPut(key) { TopAppBarState(-Float.MAX_VALUE, 0f, 0f) }

        fun selectBottomTab(index: Int) {
            if (index == nav.tab && index == 3) state.settingsPage = SettingsPage.Main
            setTab(index)
        }

        val triggerCreateMenu: () -> Unit = {
            val currentTab = nav.tab
            if (currentTab == 1 || currentTab == 2) {
                if ((activeOverlay as? ActiveAppOverlay.CreateMenu)?.tab == currentTab) {
                    activeOverlay = null
                } else {
                    openOverlay(ActiveAppOverlay.CreateMenu(currentTab))
                }
            } else {
                setTab(1)
                state.openEditor(state.create(auto = true).id)
            }
        }

        @Composable
        fun PageSwitchHost(
            includeInlineHeader: Boolean,
            scrollBehavior: ScrollBehavior? = null,
            scaffoldPadding: PaddingValues? = null,
        ) {
            val activeTab = nav.tab
            val activePageKey = if (activeTab == 3) 30 + state.settingsPage else activeTab
            val pageContent: @Composable (Int) -> Unit = { page ->
                CompositionLocalProvider(LocalStaggerScope provides page) {
                    PageColumn(
                        scrollOf(page), statusTop, navBottom, titleOf(page),
                        collapse = { if (page == activePageKey) collapse else 0f },
                        onBack = if (page > 30) ({ state.settingsPage = SettingsPage.parentOf(state.settingsPage) }) else null,
                        flat = page >= 30,
                        includeInlineHeader = includeInlineHeader,
                        scrollBehavior = if (page == activePageKey) scrollBehavior else null,
                        scaffoldPadding = scaffoldPadding,
                        modifier = settingsBackModifier,
                    ) {
                        if (page >= 30 && state.storageError != null) {
                            Box(Modifier.padding(horizontal = TopBarPageInset, vertical = 8.dp)) {
                                StorageErrorNotice(state.storageError)
                            }
                        } else {
                            StorageErrorNotice(state.storageError)
                        }
                        when {
                            page == 0 -> HomeScreen(state) { setTab(it) }
                            page == 1 -> AutoCommandsScreen(state)
                            page == 2 -> OneTapCommandsScreen(state)
                            else -> SettingsHost(
                                state,
                                page - 30,
                                themeMode = themeMode,
                                onThemeModeChange = { mode ->
                                    themeMode = mode
                                    AppearanceSettings.write(appContext, mode)
                                },
                            )
                        }
                    }
                }
            }
            if (AppStyle.current == UiStyle.MIUIX) {
                // Miuix: four peer destinations switch directly (3+ sibling pages),
                // and settings depth changes are owned by the stock navigation/back host.
                key(activePageKey) { pageContent(activePageKey) }
            } else {
                // Glass brand transition; kept only for the glass style and tokenized below.
                AnimatedContent(
                    targetState = activePageKey,
                    transitionSpec = {
                        val targetDepth = if (targetState >= 30) SettingsPage.depth(targetState - 30) else 0
                        val initialDepth = if (initialState >= 30) SettingsPage.depth(initialState - 30) else 0
                        val forward = if (targetState >= 30 && initialState >= 30 && targetDepth != initialDepth) {
                            targetDepth > initialDepth
                        } else {
                            targetState > initialState
                        }
                        val motion = tween<androidx.compose.ui.unit.IntOffset>(
                            durationMillis = MotionTokens.GlassPageDurationMs,
                            easing = FastOutSlowInEasing,
                        )
                        val enter = slideInHorizontally(motion) { width ->
                            if (forward) width / 12 else -width / 12
                        } + fadeIn(tween(durationMillis = MotionTokens.GlassPageFadeInMs))
                        val exit = slideOutHorizontally(motion) { width ->
                            if (forward) -width / 12 else width / 12
                        } + fadeOut(tween(durationMillis = MotionTokens.GlassPageFadeOutMs))
                        enter togetherWith exit
                    },
                    label = "page",
                ) { page -> pageContent(page) }
            }
        }

        val overlayOpen = state.editing != null ||
            state.menu != null ||
            state.renaming != null ||
            state.historyOpen ||
            state.selectedLog != null ||
            activeOverlay is ActiveAppOverlay.TemplateGallery

        Box(Modifier.fillMaxSize().background(C.Bg)) {
            Box(Modifier.fillMaxSize().then(if (overlayOpen) Modifier.clearAndSetSemantics { } else Modifier)) {
                if (AppStyle.current == UiStyle.MIUIX) {
                    val miuixScrollBehavior = MiuixScrollBehavior(state = miuixTopBarStateOf(pageKey))
                    MiuixScaffold(
                        modifier = Modifier
                            .fillMaxSize()
                            .nestedScroll(connection),
                        containerColor = C.Bg,
                        topBar = {
                            val barTab = nav.tab
                            val barPageKey = if (barTab == 3) 30 + state.settingsPage else barTab
                            Box(
                                Modifier
                                    .fillMaxWidth()
                                    .height(statusTop + 52.dp),
                            ) {
                                Box(
                                    Modifier
                                        .fillMaxWidth()
                                        .drawWithContent {
                                            clipRect(top = statusTop.toPx()) {
                                                this@drawWithContent.drawContent()
                                            }
                                        },
                                ) {
                                    Box(
                                        Modifier
                                            .fillMaxWidth()
                                            .testTag("top-app-bar")
                                            .semantics {
                                                stateDescription = if (topBarVisible) "已显示" else "已收起"
                                            }
                                            .graphicsLayer {
                                                translationY = -topBarHide * 52.dp.toPx()
                                                alpha = 1f - topBarHide
                                            },
                                    ) {
                                        if (barPageKey > 30) {
                                            SmallTopAppBar(
                                                title = titleOf(barPageKey),
                                                color = C.Bg,
                                                titleColor = C.OnSurface,
                                                scrollBehavior = miuixScrollBehavior,
                                                navigationIcon = {
                                                    IconButton(
                                                        onClick = { state.settingsPage = SettingsPage.parentOf(state.settingsPage) },
                                                        modifier = Modifier
                                                            .padding(start = 12.dp)
                                                            .semantics { contentDescription = "返回" },
                                                    ) {
                                                        LineIcon(Ic.Back, C.OnSurface, 24.dp)
                                                    }
                                                },
                                            )
                                        } else {
                                            SmallTopAppBar(
                                                title = titleOf(barPageKey),
                                                color = C.Bg,
                                                titleColor = C.OnSurface,
                                                scrollBehavior = miuixScrollBehavior,
                                                actions = {
                                                    if (state.query == null && (barTab == 1 || barTab == 2)) {
                                                        TopBarSearchAction(state, barTab, ::setTab)
                                                        IconButton(
                                                            onClick = triggerCreateMenu,
                                                            modifier = Modifier
                                                                .padding(end = 12.dp)
                                                                .testTag("command-create")
                                                                .onGloballyPositioned { createAnchor.value = it.boundsInWindow() }
                                                                .semantics { contentDescription = "新建" },
                                                        ) {
                                                            LineIcon(Ic.Plus, C.OnSurface, 24.dp)
                                                        }
                                                    }
                                                },
                                            )
                                        }
                                    }
                                }
                                // Keep the system status bar clean while the title row slides away.
                                Box(
                                    Modifier
                                        .fillMaxWidth()
                                        .height(statusTop)
                                        .background(C.Bg),
                                )
                            }
                        },
                        bottomBar = {
                            val currentTab = nav.tab
                            if (state.editing == null) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("bottom-navigation")
                                        .graphicsLayer { translationY = navHide * (96.dp.toPx() + navBottom.toPx()) },
                                ) {
                                    FloatingNavigationBar(
                                        showDivider = dark,
                                    ) {
                                        Dests.forEachIndexed { i, d ->
                                            val active = currentTab == i
                                            FloatingNavigationBarItem(
                                                selected = active,
                                                onClick = { selectBottomTab(i) },
                                                icon = NavVectorIcons.forDestination(d.ic, selected = active),
                                                label = d.label,
                                                modifier = if (i == 3 && state.settingsPage != SettingsPage.Main) {
                                                    Modifier.semantics {
                                                        onClick(label = "返回设置首页", action = null)
                                                    }
                                                } else {
                                                    Modifier
                                                },
                                            )
                                        }
                                    }
                                }
                            }
                        },
                    ) { innerPadding ->
                        Box(Modifier.fillMaxSize().background(C.Bg)) {
                            PageSwitchHost(
                                includeInlineHeader = false,
                                scrollBehavior = miuixScrollBehavior,
                                scaffoldPadding = innerPadding,
                            )
                        }
                    }
                    SearchBarOverlay(
                        state, backdrop,
                        Modifier.align(Alignment.TopCenter).padding(top = statusTop + 6.dp, start = 16.dp, end = 16.dp),
                    )
                    if (tab == 1) ScrollThumb(scrollOf(1), statusTop, Modifier.align(Alignment.TopEnd))
                } else {
                    // ---------------- content (also the backdrop the glass samples)
                    Box(
                        Modifier
                            .layerBackdrop(backdrop)
                            .fillMaxSize()
                            .background(C.Bg)
                            .nestedScroll(connection)
                    ) {
                        // Miuix is flat; the ambient blobs only exist to give glass something to refract,
                        // and flat settings screens stay clean without color blobs behind edge-to-edge text.
                        if (AppStyle.current != UiStyle.MIUIX && pageKey < 30) AmbientBackground(Modifier.matchParentSize())
                        PageSwitchHost(includeInlineHeader = true)
                        // Painted inside the backdrop layer ONLY for glass mode so the floating nav pill
                        // samples faded content instead of crisp text. Miuix uses an opaque bottom bar and
                        // must not wash out the last visible list row with a tall scrim.
                        if (state.editing == null && AppStyle.current != UiStyle.MIUIX) Box(
                            Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(navBottom + 96.dp)
                                .background(Brush.verticalGradient(0f to Color.Transparent, 0.72f to C.Bg, 1f to C.Bg))
                        )
                    }

                    // ---------------- glass top bar that fades in once the title collapses
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .height(statusTop + 64.dp)
                            .graphicsLayer { alpha = collapse }
                            .drawBackdrop(
                                backdrop = backdrop,
                                shape = { RectangleShape },
                                // The bar is a full-width rectangle, which the lens shader cannot sample.
                                effects = { glassEffects(GlassTokens.ChromeBlur, lensEnabled = false) },
                                highlight = { GlassHighlight.Panel },
                                innerShadow = { glassInnerPanel() },
                                shadow = null,
                                onDrawSurface = {
                                    drawRect(glassFill(C.Bg.copy(alpha = 0.38f)))
                                    drawLine(
                                        color = C.Divider,
                                        start = Offset(0f, size.height),
                                        end = Offset(size.width, size.height),
                                        strokeWidth = 1.dp.toPx(),
                                    )
                                },
                                // Specular sweep: a faint diagonal sheen across the top edge.
                                onDrawFront = {
                                    if (!C.dark) {
                                        drawRect(
                                            brush = Brush.linearGradient(
                                                0f to Color.White.copy(alpha = 0.10f),
                                                0.6f to Color.Transparent,
                                                start = Offset(0f, 0f),
                                                end = Offset(size.width * 0.7f, size.height),
                                            )
                                        )
                                    }
                                },
                            )
                            .glassFallbackRim(RectangleShape)
                    ) {
                        T(
                            titleOf(pageKey), Type.Section, FontWeight.Bold,
                            modifier = Modifier
                                .align(Alignment.BottomStart)
                                .padding(start = 20.dp, bottom = 20.dp)
                                // The large title fades out by 60% collapse; the bar title only appears once
                                // the large title is gone, so the two never show at the same time.
                                .graphicsLayer { alpha = ((collapse - 0.7f) / 0.3f).coerceIn(0f, 1f) }
                        )
                    }

                    // ---------------- top-right capsule with two actions
                    if (state.query == null && (tab == 1 || tab == 2)) {
                        LiquidButton(
                            onClick = null,
                            backdrop = backdrop,
                            modifier = Modifier.align(Alignment.TopEnd).padding(top = statusTop + 8.dp, end = 16.dp),
                            surfaceColor = C.Glass
                        ) {
                            TopBarSearchAction(state, tab, ::setTab)
                            Box(Modifier.width(1.dp).height(18.dp).background(C.Divider))
                            Box(
                                Modifier.size(48.dp).clip(Capsule()).testTag("command-create")
                                    .onGloballyPositioned { createAnchor.value = it.boundsInWindow() }
                                    .semantics {
                                        role = Role.Button
                                        contentDescription = "新建"
                                    }
                                    .pressable(0.92f) { triggerCreateMenu() },
                                contentAlignment = Alignment.Center
                            ) { LineIcon(Ic.Plus, C.OnSurface, 24.dp) }
                        }
                    }
                    SearchBarOverlay(
                        state, backdrop,
                        Modifier.align(Alignment.TopCenter).padding(top = statusTop + 6.dp, start = 16.dp, end = 16.dp)
                    )

                    // ---------------- thin capsule scrollbar on the grid page
                    if (tab == 1) ScrollThumb(scrollOf(1), statusTop, Modifier.align(Alignment.TopEnd))

                    // ---------------- bottom navigation (glass capsule)
                    if (state.editing == null) {
                        Box(
                            Modifier
                                .testTag("bottom-navigation")
                                .align(Alignment.BottomCenter)
                                .graphicsLayer { translationY = navHide * (96.dp.toPx() + navBottom.toPx()) }
                                .navigationBarsPadding()
                                .padding(start = 20.dp, end = 20.dp, bottom = 10.dp)
                        ) {
                            LiquidBottomTabs(
                                selectedTabIndex = { tab },
                                onTabSelected = ::selectBottomTab,
                                backdrop = backdrop,
                                tabsCount = Dests.size,
                            ) {
                                Dests.forEachIndexed { i, d ->
                                    LiquidBottomTab(
                                        selected = tab == i,
                                        onClick = { selectBottomTab(i) },
                                        reselectActionLabel = "返回设置首页".takeIf {
                                            i == 3 && state.settingsPage != SettingsPage.Main
                                        },
                                    ) {
                                        val active = tab == i
                                        NavIcon(d.ic, selected = active)
                                        T(
                                            d.label,
                                            Type.Caption,
                                            if (active) FontWeight.SemiBold else FontWeight.Medium,
                                            if (active) C.NavAccent else C.OnSurfaceVar,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
            // Deeply nested glass controls (slider, segmented) sample the page through this local.
            CompositionLocalProvider(LocalGlassBackdrop provides backdrop) {
                CommandEditorHost(state) { destination ->
                    // Edits are already in the persisted AppState; close overlays before changing tabs.
                    state.closeEditor()
                    state.settingsPage = destination
                    setTab(3)
                }
                ComponentEditorHost(state) { destination ->
                    state.componentAuthorizationPage = destination
                }
            }
            if (state.historyOpen) HistoryPanel(state) { state.historyOpen = false }
            state.selectedLog?.let { log -> RunLogPanel(log) { state.selectedLog = null } }
            PermissionPromptHost(state)

            // ---------------- undo bar, long-press menu and rename dialog float above everything
            UndoBar(
                state, backdrop,
                Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(start = 24.dp, end = 24.dp, bottom = 92.dp)
            )
            CommandMenuOverlay(state, backdrop)
            RenameOverlay(state, backdrop)
            CategoryCreateOverlay(state)
            CategoryAssignmentOverlay(state)
            val createMenuTab = (activeOverlay as? ActiveAppOverlay.CreateMenu)?.tab
            var lastCreateMenuTab by remember { mutableStateOf<Int?>(null) }
            createMenuTab?.let { lastCreateMenuTab = it }
            val effectiveCreateMenuTab = createMenuTab ?: lastCreateMenuTab
            if (AppStyle.current == UiStyle.MIUIX) {
                if (effectiveCreateMenuTab != null) {
                    CommandCreateMenu(
                        show = createMenuTab != null,
                        anchor = createAnchor.value,
                        auto = effectiveCreateMenuTab == 1,
                        progress = remember { androidx.compose.animation.core.Animatable(0f) },
                        backdrop = backdrop,
                        onDismiss = { activeOverlay = null },
                        onCommand = {
                            activeOverlay = null
                            state.openEditor(state.create(auto = effectiveCreateMenuTab == 1).id)
                        },
                        onTemplate = {
                            openOverlay(ActiveAppOverlay.TemplateGallery(initialAutoFilter = effectiveCreateMenuTab == 1))
                        },
                        onCategory = {
                            activeOverlay = null
                            state.categoryCreatingAuto = effectiveCreateMenuTab == 1
                        },
                    )
                }
            } else {
                MenuTransitionHost(createMenuTab) { menuTab, progress ->
                    CommandCreateMenu(
                        show = true,
                        anchor = createAnchor.value,
                        auto = menuTab == 1,
                        progress = progress,
                        backdrop = backdrop,
                        onDismiss = { activeOverlay = null },
                        onCommand = {
                            activeOverlay = null
                            state.openEditor(state.create(auto = menuTab == 1).id)
                        },
                        onTemplate = {
                            openOverlay(ActiveAppOverlay.TemplateGallery(initialAutoFilter = menuTab == 1))
                        },
                        onCategory = {
                            activeOverlay = null
                            state.categoryCreatingAuto = menuTab == 1
                        },
                    )
                }
            }
            val galleryOverlay = activeOverlay as? ActiveAppOverlay.TemplateGallery
            if (galleryOverlay != null) {
                TemplateGalleryPage(
                    state = state,
                    initialAutoFilter = galleryOverlay.initialAutoFilter,
                    onClose = { activeOverlay = null },
                    onImported = { cmdId ->
                        activeOverlay = null
                        state.openEditor(cmdId)
                    },
                )
            }

            // Root snackbar host stays visible above bottom nav and full-screen editors.
            AppSnackbarOverlay(
                bottomClearance = if (state.editing == null) 88.dp else 16.dp,
                modifier = Modifier.align(Alignment.BottomCenter),
            )
        }
    }
}

@Composable
private fun NavIcon(ic: Ic, selected: Boolean) {
    val s = remember { Animatable(1f) }
    LaunchedEffect(selected) {
        if (selected) {
            s.animateTo(1f, keyframes {
                durationMillis = MotionTokens.GlassNavIconBounceMs
                1.15f at 140
                1f at MotionTokens.GlassNavIconBounceMs
            })
        }
    }
    Box(Modifier.graphicsLayer { scaleX = s.value; scaleY = s.value }) {
        LineIcon(ic, if (selected) C.NavAccent else C.OnSurfaceVar, 24.dp, filled = selected)
    }
}

@Composable
private fun PageColumn(
    scroll: ScrollState,
    statusTop: androidx.compose.ui.unit.Dp,
    navBottom: androidx.compose.ui.unit.Dp,
    title: String,
    collapse: () -> Float,
    onBack: (() -> Unit)?,
    flat: Boolean = false,
    includeInlineHeader: Boolean = true,
    scrollBehavior: ScrollBehavior? = null,
    scaffoldPadding: PaddingValues? = null,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val isMiuix = AppStyle.current == UiStyle.MIUIX
    val scrollModifier = if (isMiuix) {
        Modifier
            .scrollEndHaptic()
            .overScrollVertical(
                onOffsetChanged = { offset -> scrollBehavior?.state?.overscrollOffset = offset },
            )
            .then(scrollBehavior?.let { Modifier.nestedScroll(it.nestedScrollConnection) } ?: Modifier)
            .verticalScroll(scroll)
    } else {
        Modifier.verticalScroll(scroll)
    }
    val topInset = if (scaffoldPadding != null) {
        scaffoldPadding.calculateTopPadding() + if (flat) 0.dp else Compact.SectionGap
    } else {
        statusTop + Compact.SectionGap
    }
    val bottomClearance = if (scaffoldPadding != null) {
        scaffoldPadding.calculateBottomPadding() + 24.dp
    } else {
        navBottom + 116.dp
    }
    Box(
        Modifier
            .fillMaxSize()
            .imePadding()
            .then(scrollModifier)
            .then(modifier),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .widthIn(max = 680.dp)
                // Root pages share the top of the floating actions (8dp). Detail pages use the
                // same 16dp inset as every other detail page, so back headers line up.
                .padding(
                    start = if (flat) 0.dp else Compact.PageInset,
                    end = if (flat) 0.dp else Compact.PageInset,
                    top = topInset,
                ),
            verticalArrangement = Arrangement.spacedBy(if (flat) 0.dp else Compact.SectionGap)
        ) {
            if (includeInlineHeader) {
                val headerMod = if (flat) Modifier.padding(horizontal = TopBarPageInset) else Modifier
                Box(headerMod) {
                    if (onBack == null) {
                        LargePageHeader(title = title, collapse = collapse)
                    } else {
                        DetailTopBar(
                            onBack = onBack,
                            title = { T(title, Type.Title, FontWeight.Bold, maxLines = 1) },
                        )
                    }
                }
                if (flat) Spacer(Modifier.height(6.dp))
            }
            content()
            Spacer(Modifier.height(bottomClearance))
        }
    }
}

@Composable
private fun ScrollThumb(scroll: ScrollState, statusTop: androidx.compose.ui.unit.Dp, modifier: Modifier) {
    if (scroll.maxValue <= 0) return
    val visible by animateFloatAsState(if (scroll.isScrollInProgress) 1f else 0.28f, effect(), label = "thumb")
    val frac = (scroll.value / scroll.maxValue.toFloat()).coerceIn(0f, 1f)
    val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    androidx.compose.foundation.layout.BoxWithConstraints(modifier.fillMaxSize()) {
        val trackTop = statusTop + 80.dp
        val trackBottom = navBottom + 104.dp
        val thumbH = 44.dp
        val trackH = (maxHeight - trackTop - trackBottom).coerceAtLeast(thumbH + 24.dp)
        Box(
            Modifier
                .align(Alignment.TopEnd)
                .padding(top = trackTop + (trackH - thumbH) * frac, end = 4.dp)
                .graphicsLayer { alpha = visible }
                .size(4.dp, thumbH)
                .clip(Capsule())
                .background(C.OnSurface.copy(alpha = 0.32f))
        )
    }
}

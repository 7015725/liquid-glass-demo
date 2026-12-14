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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import com.flowglass.demo.liquid.LiquidBottomTab
import com.flowglass.demo.liquid.LiquidBottomTabs
import com.flowglass.demo.liquid.LiquidButton
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.shapes.Capsule
import top.yukonga.miuix.kmp.basic.NavigationBar
import top.yukonga.miuix.kmp.theme.MiuixTheme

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
    ) { LineIcon(Ic.Search, C.OnSurface, 22.dp) }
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
    var createMenuTab by remember { mutableStateOf<Int?>(null) }
    var templateGalleryAuto by remember { mutableStateOf<Boolean?>(null) }
    var templateGalleryOpen by remember { mutableStateOf(false) }
    val createAnchor = remember { mutableStateOf<androidx.compose.ui.geometry.Rect?>(null) }
    fun setTab(value: Int) {
        createMenuTab = null
        state.categoryCreatingAuto = null
        nav = nav.copy(tab = value.coerceIn(0, Dests.lastIndex))
    }
    LaunchedEffect(tab, state.query, state.editing) { createMenuTab = null }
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

    // A component's permission page is a detour, not a tab change. Neither editor is mounted
    // here: otherwise it would still own system Back and cover the settings content.
    val authorizationPage = state.componentAuthorizationPage
    if (authorizationPage != null) {
        val closeAuthorization = { state.componentAuthorizationPage = null }
        BackHandler(onBack = closeAuthorization)
        val authContent: @Composable () -> Unit = {
            Box(Modifier.fillMaxSize().background(C.Bg)) {
                PageColumn(
                    scrollOf(30 + authorizationPage), statusTop, navBottom, SettingsPage.title(authorizationPage),
                    collapse = { 0f },
                    onBack = closeAuthorization,
                    flat = true,
                ) {
                    SettingsHost(state, authorizationPage)
                }
                PermissionPromptHost(state)
            }
        }
        if (AppStyle.current == UiStyle.MIUIX) {
            MiuixTheme(colors = miuixColorScheme(C.palette, dark), textStyles = MiuixTextStyles) {
                authContent()
            }
        } else {
            authContent()
        }
        return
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
    BackHandler(enabled = state.menu != null || state.renaming != null) {
        state.menu = null
        state.renaming = null
    }
    val settingsBackModifier = rememberPredictiveBackModifier(
        enabled = tab == 3 && state.settingsPage != SettingsPage.Main,
        onBack = { state.settingsPage = SettingsPage.parentOf(state.settingsPage) },
    )
    val density = LocalDensity.current

    // bottom bar sinks on scroll-down, floats back on scroll-up
    var navVisible by remember { mutableStateOf(true) }
    val navHide by animateFloatAsState(if (navVisible) 0f else 1f, spatial(), label = "navHide")
    val connection = remember {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (available.y < -4f) navVisible = false
                else if (available.y > 4f) navVisible = true
                return Offset.Zero
            }
        }
    }
    LaunchedEffect(pageKey) { navVisible = true }

    // large title collapses into the top bar
    val currentScroll = scrollOf(pageKey)
    val collapse by remember(currentScroll) {
        derivedStateOf {
            val px = currentScroll.value.toFloat()
            val start = with(density) { 20.dp.toPx() }
            val range = with(density) { 44.dp.toPx() }
            ((px - start) / range).coerceIn(0f, 1f)
        }
    }

    val appContent: @Composable () -> Unit = {
    Box(Modifier.fillMaxSize().background(C.Bg)) {
        Box(Modifier.fillMaxSize().then(if (state.editing != null || state.menu != null || state.renaming != null || state.historyOpen || state.selectedLog != null) Modifier.clearAndSetSemantics { } else Modifier)) {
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
            AnimatedContent(
                targetState = pageKey,
                transitionSpec = {
                    val targetDepth = if (targetState >= 30) SettingsPage.depth(targetState - 30) else 0
                    val initialDepth = if (initialState >= 30) SettingsPage.depth(initialState - 30) else 0
                    val forward = if (targetState >= 30 && initialState >= 30 && targetDepth != initialDepth) {
                        targetDepth > initialDepth
                    } else {
                        targetState > initialState
                    }
                    val motion = tween<androidx.compose.ui.unit.IntOffset>(
                        durationMillis = 220,
                        easing = FastOutSlowInEasing,
                    )
                    val enter = slideInHorizontally(motion) { width ->
                        if (forward) width / 12 else -width / 12
                    } + fadeIn(tween(durationMillis = 160))
                    val exit = slideOutHorizontally(motion) { width ->
                        if (forward) -width / 12 else width / 12
                    } + fadeOut(tween(durationMillis = 120))
                    enter togetherWith exit
                },
                label = "page"
            ) { page ->
                androidx.compose.runtime.CompositionLocalProvider(LocalStaggerScope provides page) {
                    PageColumn(
                        scrollOf(page), statusTop, navBottom, titleOf(page),
                        collapse = { if (page == pageKey) collapse else 0f },
                        onBack = if (page > 30) ({ state.settingsPage = SettingsPage.parentOf(state.settingsPage) }) else null,
                        flat = page >= 30,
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
            // Painted inside the backdrop layer ONLY for glass mode so the floating nav pill
            // samples faded content instead of crisp text. Miuix uses an opaque bottom bar and
            // must not wash out the last visible list row with a tall scrim.
            if (state.editing == null && AppStyle.current != UiStyle.MIUIX) Box(
                Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .height(navBottom + 96.dp)
                    .background(
                        Brush.verticalGradient(
                            0f to Color.Transparent,
                            0.72f to C.Bg,
                            1f to C.Bg,
                        )
                    )
            )
        }

        // ---------------- glass top bar that fades in once the title collapses
        Box(
            Modifier
                .fillMaxWidth()
                .height(statusTop + 64.dp)
                .graphicsLayer { alpha = collapse }
                .then(
                    if (AppStyle.current == UiStyle.MIUIX) {
                        // Flat Miuix bar: opaque page surface plus a divider, no shader pass.
                        Modifier.background(C.Bg)
                    } else {
                        Modifier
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
                    }
                )
        ) {
            if (AppStyle.current == UiStyle.MIUIX) {
                Box(
                    Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(1.dp).background(C.Divider)
                )
            }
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
            val create: () -> Unit = {
                if (tab == 1 || tab == 2) createMenuTab = if (createMenuTab == tab) null else tab
                else { setTab(1); state.openEditor(state.create(auto = true).id) }
            }
            val actions: @Composable () -> Unit = {
                TopBarSearchAction(state, tab, ::setTab)
                Box(Modifier.width(1.dp).height(18.dp).background(C.Divider))
                Box(
                    Modifier.size(48.dp).clip(Capsule()).testTag("command-create")
                        .onGloballyPositioned { createAnchor.value = it.boundsInWindow() }
                        .semantics {
                            role = Role.Button
                            contentDescription = "新建"
                        }
                        .pressable(0.92f) { create() },
                    contentAlignment = Alignment.Center
                ) { LineIcon(Ic.Plus, C.OnSurface, 22.dp) }
            }
            if (AppStyle.current == UiStyle.MIUIX) {
                // Flat Miuix capsule: opaque card surface instead of the glass button.
                Row(
                    Modifier.align(Alignment.TopEnd).padding(top = statusTop + 8.dp, end = 16.dp)
                        .clip(Capsule()).background(C.Card).padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) { actions() }
            } else {
                LiquidButton(
                    onClick = null,
                    backdrop = backdrop,
                    modifier = Modifier.align(Alignment.TopEnd).padding(top = statusTop + 8.dp, end = 16.dp),
                    surfaceColor = C.Glass
                ) { actions() }
            }
        }
        SearchBarOverlay(
            state, backdrop,
            Modifier.align(Alignment.TopCenter).padding(top = statusTop + 6.dp, start = 16.dp, end = 16.dp)
        )

        // ---------------- thin capsule scrollbar on the grid page
        if (tab == 1) ScrollThumb(scrollOf(1), statusTop, Modifier.align(Alignment.TopEnd))

        // ---------------- bottom navigation (glass capsule or Miuix bar)
        if (state.editing == null) {
            fun selectBottomTab(index: Int) {
                if (index == tab && index == 3) state.settingsPage = SettingsPage.Main
                setTab(index)
            }
            if (AppStyle.current == UiStyle.MIUIX) {
                NavigationBar(
                    modifier = Modifier
                        .testTag("bottom-navigation")
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .graphicsLayer { translationY = navHide * (96.dp.toPx() + navBottom.toPx()) },
                    showDivider = true,
                ) {
                    Dests.forEachIndexed { i, d ->
                        val active = tab == i
                        Column(
                            // NavigationBar does not constrain custom items; a fixed item height
                            // keeps the bar at the bottom instead of stretching to the screen.
                            Modifier.weight(1f).height(56.dp)
                                .selectable(selected = active, role = Role.Tab) { selectBottomTab(i) },
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center,
                        ) {
                            NavIcon(d.ic, selected = active)
                            Spacer(Modifier.height(2.dp))
                            T(
                                d.label,
                                Type.Caption,
                                if (active) FontWeight.SemiBold else FontWeight.Medium,
                                if (active) C.NavAccent else C.OnSurfaceVar,
                            )
                        }
                    }
                }
            } else {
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
        MenuTransitionHost(createMenuTab) { menuTab, progress ->
            CommandCreateMenu(
                anchor = createAnchor.value,
                auto = menuTab == 1,
                progress = progress,
                backdrop = backdrop,
                onDismiss = { createMenuTab = null },
                onCommand = { state.openEditor(state.create(auto = menuTab == 1).id) },
                onTemplate = {
                    createMenuTab = null
                    templateGalleryAuto = (menuTab == 1)
                    templateGalleryOpen = true
                },
                onCategory = { state.categoryCreatingAuto = menuTab == 1 },
            )
        }
        if (templateGalleryOpen) {
            TemplateGalleryPage(
                state = state,
                initialAutoFilter = templateGalleryAuto,
                onClose = { templateGalleryOpen = false },
                onImported = { cmdId ->
                    templateGalleryOpen = false
                    state.openEditor(cmdId)
                },
            )
        }

    }
    }
    // Miuix components need their theme locals; glass mode keeps the plain composition.
    // The scheme is derived from the same palette as C.*, so both agree in Miuix mode.
    if (AppStyle.current == UiStyle.MIUIX) {
        MiuixTheme(colors = miuixColorScheme(C.palette, dark), textStyles = MiuixTextStyles) {
            appContent()
        }
    } else {
        appContent()
    }
}

@Composable
private fun NavIcon(ic: Ic, selected: Boolean) {
    val s = remember { Animatable(1f) }
    LaunchedEffect(selected) {
        if (selected) {
            s.animateTo(1f, keyframes {
                durationMillis = 360
                1.15f at 140
                1f at 360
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
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Box(
        Modifier
            .fillMaxSize()
            .imePadding()
            .verticalScroll(scroll)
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
                    start = if (flat) 0.dp else 16.dp,
                    end = if (flat) 0.dp else 16.dp,
                    top = statusTop + (if (onBack == null) 8.dp else TopBarPageInset),
                ),
            verticalArrangement = Arrangement.spacedBy(if (flat) 0.dp else 16.dp)
        ) {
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
            if (flat) Spacer(Modifier.height(8.dp))
            content()
            Spacer(Modifier.height(navBottom + 116.dp))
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

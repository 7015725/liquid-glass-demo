package com.flowglass.demo.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.ScrollState
import com.kyant.backdrop.Backdrop
import top.yukonga.miuix.kmp.basic.FloatingNavigationBar
import top.yukonga.miuix.kmp.basic.FloatingNavigationBarItem
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.Scaffold as MiuixScaffold
import top.yukonga.miuix.kmp.basic.ScrollBehavior
import top.yukonga.miuix.kmp.basic.SmallTopAppBar
import top.yukonga.miuix.kmp.basic.TopAppBarState

@Composable
internal fun MiuixAuthorizationDetourScaffold(
    state: AppState,
    authorizationPage: Int,
    title: String,
    scroll: ScrollState,
    statusTop: Dp,
    navBottom: Dp,
    onBack: () -> Unit,
) {
    val authScrollBehavior = MiuixScrollBehavior()
    MiuixScaffold(
        containerColor = C.Bg,
        topBar = {
            SmallTopAppBar(
                title = title,
                color = C.Bg,
                titleColor = C.OnSurface,
                scrollBehavior = authScrollBehavior,
                navigationIcon = {
                    IconButton(
                        onClick = onBack,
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
            scroll, statusTop, navBottom, title,
            collapse = { 0f },
            onBack = onBack,
            flat = true,
            includeInlineHeader = false,
            scrollBehavior = authScrollBehavior,
            scaffoldPadding = innerPadding,
        ) {
            SettingsHost(state, authorizationPage)
        }
    }
}

@Composable
internal fun MiuixMainShell(
    state: AppState,
    nav: NavSnapshot,
    pageKey: Int,
    dark: Boolean,
    statusTop: Dp,
    navBottom: Dp,
    topBarVisible: Boolean,
    topBarHide: Float,
    navHide: Float,
    connection: NestedScrollConnection,
    backdrop: Backdrop,
    titleOf: (Int) -> String,
    miuixTopBarStateOf: (Int) -> TopAppBarState,
    onTabSelected: (Int) -> Unit,
    onSearchTab: (Int) -> Unit,
    triggerCreateMenu: () -> Unit,
    createAnchor: MutableState<Rect?>,
    gridScroll: ScrollState,
    content: @Composable (PaddingValues, ScrollBehavior) -> Unit,
) {
    val miuixScrollBehavior = MiuixScrollBehavior(state = miuixTopBarStateOf(pageKey))
    val density = LocalDensity.current
    val highFontScale = density.fontScale > 1.15f
    var topBarHeightPx by remember { mutableIntStateOf(0) }
    val statusTopPx = with(density) { statusTop.toPx() }
    Box(Modifier.fillMaxSize()) {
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
                    .displayCutoutHorizontalPadding()
                    .then(
                        if (highFontScale) Modifier.heightIn(min = statusTop + 52.dp)
                        else Modifier.height(statusTop + 52.dp),
                    )
                    .onSizeChanged { topBarHeightPx = it.height },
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
                                val slidePx = if (highFontScale) {
                                    (topBarHeightPx - statusTopPx).coerceAtLeast(52.dp.toPx())
                                } else {
                                    52.dp.toPx()
                                }
                                translationY = -topBarHide * slidePx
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
                                        TopBarSearchAction(state, barTab, onSearchTab)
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
                        .displayCutoutHorizontalPadding()
                        .testTag("bottom-navigation")
                        .graphicsLayer { translationY = navHide * (96.dp.toPx() + navBottom.toPx()) },
                ) {
                    FloatingNavigationBar(
                        showDivider = dark,
                    ) {
                        Dests.forEachIndexed { i, d ->
                            val active = currentTab == i
                            val settingsSubpage = i == 3 && state.settingsPage != SettingsPage.Main
                            FloatingNavigationBarItem(
                                selected = active,
                                onClick = { onTabSelected(i) },
                                icon = NavVectorIcons.forDestination(d.ic, selected = active),
                                label = d.label,
                                modifier = when {
                                    settingsSubpage && active -> Modifier.semantics {
                                        onClick(label = "返回设置首页", action = null)
                                        customActions = listOf(
                                            CustomAccessibilityAction("返回设置首页") {
                                                onTabSelected(3)
                                                true
                                            },
                                        )
                                    }
                                    settingsSubpage -> Modifier.semantics {
                                        onClick(label = "返回设置首页", action = null)
                                    }
                                    else -> Modifier
                                },
                            )
                        }
                    }
                }
            }
        },
    ) { innerPadding ->
        Box(Modifier.fillMaxSize().background(C.Bg)) {
            content(innerPadding, miuixScrollBehavior)
        }
    }
        SearchBarOverlay(
            state, backdrop,
            Modifier.align(Alignment.TopCenter).padding(top = statusTop + 6.dp, start = 16.dp, end = 16.dp),
        )
        if (nav.tab == 1) ScrollThumb(gridScroll, statusTop, Modifier.align(Alignment.TopEnd))
    }
}

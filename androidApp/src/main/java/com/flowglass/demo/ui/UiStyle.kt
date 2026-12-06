package com.flowglass.demo.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * Two UI styles share the same screens. Components read [AppStyle] and render either the liquid
 * glass primitive or the Miuix equivalent, so layouts only exist once.
 */
enum class UiStyle(val label: String, val description: String) {
    GLASS("液态玻璃", "半透明、折射与柔和阴影，悬浮层次"),
    MIUIX("Miuix", "扁平卡片、方形控件与系统化排版"),
}

object AppStyle {
    var current by mutableStateOf(UiStyle.GLASS)
}

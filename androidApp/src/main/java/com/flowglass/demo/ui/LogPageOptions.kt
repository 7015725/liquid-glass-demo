package com.flowglass.demo.ui

import com.flowglass.engine.log.TraceLevel

internal fun TraceLevel.logLabel(): String = when (this) {
    TraceLevel.ERROR -> "错误"
    TraceLevel.WARN -> "警告"
    TraceLevel.INFO -> "信息"
    TraceLevel.DEBUG -> "调试"
    TraceLevel.TRACE -> "跟踪"
}

internal fun logRetentionOptions(current: Int): List<Int> =
    (listOf(7, 14, 30) + current).filter { it > 0 }.distinct().sorted()

package com.flowglass.demo.ui

import com.flowglass.engine.log.TraceLevel
import org.junit.Assert.assertEquals
import org.junit.Test

class LogMenuOptionsTest {
    @Test
    fun levelLabelsCoverAllLevelsInSeverityOrder() {
        assertEquals(
            listOf("错误", "警告", "信息", "调试", "跟踪"),
            TraceLevel.entries.map { it.logLabel() },
        )
    }

    @Test
    fun retentionOptionsKeepACustomCurrentValue() {
        assertEquals(listOf(7, 14, 30), logRetentionOptions(7))
        assertEquals(listOf(3, 7, 14, 30), logRetentionOptions(3))
    }
}

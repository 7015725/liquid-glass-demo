package com.flowglass.demo.xposed

import org.junit.Assert.assertEquals
import org.junit.Test

class SystemTemplateTest {

    @Test
    fun replacesKnownPlaceholders() {
        val out = SystemTemplate.render(
            "按下 {按键名称}（{按键码}）",
            mapOf("按键名称" to "音量上", "按键码" to 24),
        )
        assertEquals("按下 音量上（24）", out)
    }

    @Test
    fun unknownPlaceholdersStayVisible() {
        assertEquals("{没有这个} 和 x", SystemTemplate.render("{没有这个} 和 x", emptyMap()))
    }

    @Test
    fun emptyValueRendersEmpty() {
        assertEquals("键：", SystemTemplate.render("键：{按键名称2}", mapOf("按键名称2" to "")))
    }

    @Test
    fun textWithoutBracesIsReturnedAsIs() {
        assertEquals("任务已完成", SystemTemplate.render("任务已完成", mapOf("a" to 1)))
    }

    @Test
    fun bracesWithTooMuchInsideAreNotTokens() {
        val long = "{".repeat(1) + "x".repeat(50) + "}"
        assertEquals(long, SystemTemplate.render(long, mapOf("x" to "y")))
    }
}

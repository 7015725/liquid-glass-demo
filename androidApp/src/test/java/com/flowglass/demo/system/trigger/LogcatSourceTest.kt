package com.flowglass.demo.system.trigger

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LogcatSourceTest {
    private fun source() = LogcatSource(CoroutineScope(Job())) { _, _, _ -> }

    @Test
    fun parsesBriefLinesAndIgnoresUnknownOnes() {
        val line = requireNotNull(source().parse("I/Auth( 1234): Login token success"))
        assertEquals("I", line.level)
        assertEquals("Auth", line.tag)
        assertEquals(1234, line.pid)
        assertEquals("Login token success", line.message)

        val spaced = requireNotNull(source().parse("W/Tag with space(  42): disk almost full"))
        assertEquals("Tag with space", spaced.tag)
        assertEquals(42, spaced.pid)

        assertNull(source().parse("--------- beginning of main"))
        assertNull(source().parse(""))
        assertNull(source().parse("I/Auth: missing pid"))
    }

    @Test
    fun rejectsOversizedRawLines() {
        val source = source()
        assertNull(source.parse("I/Tag(1): " + "x".repeat(9_000)))
    }
}

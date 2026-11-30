package com.flowglass.demo.system.a11y

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class A11yDirectWriterTest {

    @Test
    fun `append starts from an empty value`() {
        assertEquals("com.a/com.a.A", A11yDirectWriter.append("", "com.a/com.a.A"))
        assertEquals("com.a/com.a.A", A11yDirectWriter.append("null", "com.a/com.a.A"))
    }

    @Test
    fun `append keeps existing entries and never duplicates`() {
        assertEquals(
            "com.b/com.b.B:com.a/com.a.A",
            A11yDirectWriter.append("com.b/com.b.B", "com.a/com.a.A"),
        )
        // The framework may persist the short form; the canonical comparison still matches.
        assertNull(A11yDirectWriter.append("com.a/.A", "com.a/com.a.A"))
        assertNull(A11yDirectWriter.append("com.b/com.b.B:com.a/com.a.A", "com.a/com.a.A"))
    }
}

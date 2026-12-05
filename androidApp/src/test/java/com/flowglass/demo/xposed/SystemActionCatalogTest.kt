package com.flowglass.demo.xposed

import com.flowglass.engine.trigger.SystemComponentEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SystemActionCatalogTest {

    @Test
    fun supportsOnlyTheSystemSafeSubset() {
        assertTrue(SystemActionCatalog.supports("action.delay"))
        assertTrue(SystemActionCatalog.supports("action.global_action"))
        assertTrue(SystemActionCatalog.supports("action.launch_app"))
        assertTrue(SystemActionCatalog.supports("action.set_volume"))
        assertTrue(SystemActionCatalog.supports("action.vibrate"))
        assertTrue(SystemActionCatalog.supports("action.open_url"))
        assertFalse("Toast 需要应用身份，不能由 system_server 执行", SystemActionCatalog.supports("action.toast"))
        assertFalse(SystemActionCatalog.supports("action.post_notification"))
        assertFalse(SystemActionCatalog.supports("action.script"))
        assertFalse(SystemActionCatalog.supports("action.java_code"))
    }

    @Test
    fun appOnlyReasonsNameTheBlockingCapability() {
        assertTrue(SystemActionCatalog.appOnlyReason("action.script").contains("用户代码"))
        assertTrue(SystemActionCatalog.appOnlyReason("action.post_notification").contains("应用身份"))
        assertTrue(SystemActionCatalog.appOnlyReason("action.toast").contains("应用身份"))
        assertTrue(SystemActionCatalog.appOnlyReason("action.unknown").isNotEmpty())
    }

    @Test
    fun numericParametersAreReadFromQuotedAndBareLiterals() {
        val entry = SystemComponentEntry(
            typeId = "action.delay",
            name = "延时",
            params = mapOf("duration" to "1500", "quoted" to "\"250\""),
        )
        assertEquals(1500L, SystemActionCatalog.intParam(entry, "duration"))
        assertEquals(250L, SystemActionCatalog.intParam(entry, "quoted"))
        assertNull(SystemActionCatalog.intParam(entry, "missing"))
        assertNull(SystemActionCatalog.intParam(entry, "missing2"))
    }

    @Test
    fun textParametersUnquoteTheirLiteral() {
        val entry = SystemComponentEntry(
            typeId = "action.open_url",
            name = "打开网页",
            params = mapOf("url" to "\"https://example.com\"", "bare" to "home"),
        )
        assertEquals("https://example.com", SystemActionCatalog.textParam(entry, "url"))
        assertEquals("home", SystemActionCatalog.textParam(entry, "bare"))
        assertNull(SystemActionCatalog.textParam(entry, "nope"))
    }
}

package com.flowglass.demo.xposed

import com.flowglass.demo.R
import com.flowglass.demo.xposed.systemui.SystemUiProtocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.Properties

/**
 * Pins the modern module metadata that LSPosed reads at install time. These files are not
 * Android resources, so a plain JVM resource lookup is enough for module.prop and scope.list;
 * the legacy xposedscope array is checked through Robolectric.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class XposedModuleMetadataTest {
    private fun resource(name: String): String =
        requireNotNull(javaClass.classLoader?.getResourceAsStream(name)) {
            "missing classpath resource $name"
        }.bufferedReader().use { it.readText() }

    @Test
    fun modernModuleTargetsApi102AndKeepsApi101Compatibility() {
        val properties = Properties().apply {
            resource("META-INF/xposed/module.prop").reader().use { load(it) }
        }
        assertEquals("101", properties.getProperty("minApiVersion"))
        assertEquals("102", properties.getProperty("targetApiVersion"))
        assertEquals("false", properties.getProperty("staticScope"))
        assertEquals("false", properties.getProperty("autoHotReload"))
    }

    @Test
    fun scopeListRecommendsSystemAndSystemUi() {
        val scopes = resource("META-INF/xposed/scope.list")
            .lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toList()
        assertEquals(scopes.distinct(), scopes)
        assertTrue(scopes.contains(SystemUiProtocol.APP_PACKAGE))
        assertTrue(scopes.contains("system"))
        assertTrue(scopes.contains(SystemUiProtocol.SYSTEM_UI_PACKAGE))
    }

    @Test
    fun legacyScopeArrayAlsoContainsSystemUi() {
        val context = RuntimeEnvironment.getApplication()
        val scopes = context.resources.getStringArray(R.array.xposed_scope).toList()
        assertTrue(scopes.contains("android"))
        assertTrue(scopes.contains(SystemUiProtocol.SYSTEM_UI_PACKAGE))
    }
}

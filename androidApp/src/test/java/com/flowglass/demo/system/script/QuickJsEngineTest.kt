package com.flowglass.demo.system.script

import com.flowglass.engine.BuiltInActions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure-JVM tests for Phase 2 JS engine selection, migration compatibility, and QuickJS guards. */
class QuickJsEngineTest {

    @Test
    fun resolveEngineDefaultsLegacyScriptsToRhinoAndHonorsExplicitChoice() {
        assertEquals(JsEngineKind.RHINO, JsScriptRuntime.resolveEngine("log('legacy');"))
        assertEquals(JsEngineKind.RHINO, JsScriptRuntime.resolveEngine("""{"script":"context.getPackageName()","timeout":5}"""))
        assertEquals(JsEngineKind.QUICKJS, JsScriptRuntime.resolveEngine("""{"script":"const x = 1","engine":"quickjs","timeout":5}"""))
        assertEquals(JsEngineKind.RHINO, JsScriptRuntime.resolveEngine("""{"script":"context.getPackageName()","engine":"rhino","timeout":5}"""))
    }

    @Test
    fun builtInScriptActionDeclaresQuickJsAsDefaultEngine() {
        val meta = BuiltInActions.metadata.firstOrNull { it.typeId == "action.script" }
        assertNotNull(meta)
        val engineParam = meta!!.params.firstOrNull { it.key == "engine" }
        assertNotNull(engineParam)
        assertEquals("quickjs", (engineParam!!.defaultValue as? kotlinx.serialization.json.JsonPrimitive)?.content)
        assertEquals(listOf("quickjs", "rhino"), engineParam.options.map { it.value })
    }

    @Test(expected = QuickJsRuntime.QuickJsLimitException::class)
    fun fromQuickJsValueRejectsCyclicList() {
        val list = mutableListOf<Any?>()
        list.add(list)
        QuickJsRuntime.fromQuickJsValue(list)
    }

    @Test(expected = QuickJsRuntime.QuickJsLimitException::class)
    fun fromQuickJsValueRejectsOversizedArray() {
        val huge = List(10_001) { it }
        QuickJsRuntime.fromQuickJsValue(huge)
    }

    @Test
    fun nativeRuntimeBridgeDegradesGracefullyOnJvmHost() {
        assertTrue(NativeRuntimeBridge.pageSizeOrDefault() >= 4096)
        assertTrue(NativeRuntimeBridge.abiOrUnknown().isNotBlank())
    }

    @Test
    fun scriptEditorParameterFormRoundTripsNewQuickJsAndLegacyRhino() {
        val meta = BuiltInActions.metadata.first { it.typeId == "action.script" }
        val defaultJson = com.flowglass.engine.ParameterCodec.formatComponent(
            meta,
            meta.params.associate { it.key to it.defaultValue },
        )
        assertEquals(JsEngineKind.QUICKJS, JsScriptRuntime.resolveEngine(defaultJson))
        val newFields = com.flowglass.demo.ui.ParameterForm.fields(meta, defaultJson)
        val composedNew = com.flowglass.demo.ui.ParameterForm.compose(
            meta,
            newFields + ("script" to "const x = 1 + 2; x;"),
        ).getOrThrow()
        assertEquals(JsEngineKind.QUICKJS, JsScriptRuntime.resolveEngine(composedNew))

        val legacyFields = com.flowglass.demo.ui.ParameterForm.fields(meta, """{"script":"log(1);","timeout":"10"}""")
        val composedLegacy = com.flowglass.demo.ui.ParameterForm.compose(meta, legacyFields).getOrThrow()
        assertEquals(JsEngineKind.RHINO, JsScriptRuntime.resolveEngine(composedLegacy))
    }
}

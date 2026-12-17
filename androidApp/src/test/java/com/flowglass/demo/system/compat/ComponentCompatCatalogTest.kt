package com.flowglass.demo.system.compat

import com.flowglass.demo.system.trigger.SystemHookSubscriptions
import com.flowglass.engine.BuiltInComponents
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ComponentCompatCatalogTest {
    @Test
    fun everyCatalogRuleTargetsARealBuiltInComponent() {
        val registry = BuiltInComponents.registry()
        val missing = ComponentCompatCatalog.all().map { it.typeId }.filter { registry.find(it) == null }
        assertTrue("兼容规则存在不在内置组件注册表中的 typeId：$missing", missing.isEmpty())
    }

    @Test
    fun hookFamiliesStayAlignedWithTheRuntimeSubscriptionSource() {
        val registry = BuiltInComponents.registry()
        var checked = 0
        registry.all().forEach { meta ->
            val expected = SystemHookSubscriptions.familyOf(meta.typeId)
                ?: SystemHookSubscriptions.conditionFamilyOf(meta.typeId)
            assertEquals(
                "${meta.typeId} 的 Hook 族映射与 SystemHookSubscriptions 不一致",
                expected,
                ComponentCompatCatalog.hookFamilyOf(meta.typeId),
            )
            if (expected != null) checked++
        }
        assertTrue("应校验到真实的 Hook 族组件，而不是空集", checked > 0)
    }

    @Test
    fun rootReadOnlyProbeContainsNoWriteOrRedirectKeywords() {
        val script = DeviceCapabilityProbe.readOnlyRootProbeScript("com.flowglass.demo")
        val forbidden = listOf(
            "put ", "set ", "pm disable", "am force-stop", "rm ", ">", "chmod", "kill ",
            "settings put", "appops set", "svc ", "reboot", "install ",
        )
        forbidden.forEach { keyword ->
            assertFalse(
                "Root 只读探针包含写操作关键字「$keyword」：\n$script",
                script.contains(keyword, ignoreCase = true),
            )
        }
        assertTrue(script.contains("cmd -l"))
        assertTrue(script.contains("/dev/input/event*"))
        assertTrue(script.contains("appops get com.flowglass.demo ACCESS_RESTRICTED_SETTINGS"))
    }

    @Test
    fun candidateReportWireFormatRoundTripsIncludingZeroCounts() {
        val source = mapOf(
            "systemui.shade.manager" to 0,
            "systemui.qs.click" to 3,
            "bootstrap.systemMain" to 2,
        )
        val encoded = com.flowglass.demo.xposed.SystemHookProtocol.encodeCandidateCounts(source)
        assertEquals(source, com.flowglass.demo.xposed.SystemHookProtocol.decodeCandidateCounts(encoded))
        assertTrue(encoded.startsWith("bootstrap.systemMain=2;"))
    }
}

package com.flowglass.demo.ui

import com.flowglass.engine.BuiltInComponents
import org.junit.Assert.assertFalse
import org.junit.Test

class TriggerProcessAnyUiTest {
    @Test
    fun processPackageIsOptional() {
        val meta = BuiltInComponents.triggers.first { it.typeId == "trigger.app_process" }
        val packageParam = meta.params.first { it.key == "package" }
        assertFalse(packageParam.required)
    }
}

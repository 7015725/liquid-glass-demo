package com.flowglass.demo.system.a11y

import android.content.Context
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class A11yKsuAssetsTest {

    private val app: Context = RuntimeEnvironment.getApplication()

    private fun asset(name: String): String =
        app.assets.open("a11y-keepalive/$name").bufferedReader().use { it.readText() }

    @Test
    fun `module prop declares the module id`() {
        val text = asset("module.prop")
        assertTrue(text.contains("id=flowglass_a11y_keepalive"))
        assertTrue(text.contains("version=v1"))
    }

    @Test
    fun `service script is posix sh and enforces checked services`() {
        val text = asset("service.sh")
        assertTrue(text.startsWith("#!/system/bin/sh"))
        assertTrue(text.contains("INTERVAL=10"))
        assertTrue(text.contains("THROTTLE=60"))
        assertTrue(text.contains("pidof"))
        assertTrue(text.contains("stopped=true"))
        assertTrue(text.contains("enabled_accessibility_services"))
        // 被移出列表的勾选组件要加回，而不是像旧版那样跳过。
        assertTrue(text.contains("enable \$comp"))
        assertTrue(text.contains("pm list packages"))
        assertTrue(text.contains("ACCESS_RESTRICTED_SETTINGS"))
        // 系统总开关关闭时不写回。
        assertTrue(text.contains("accessibility_enabled"))
    }
}

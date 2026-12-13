package com.flowglass.demo.ui

import android.app.Application
import com.flowglass.demo.system.log.AppLogStore
import com.flowglass.demo.system.log.LogSettings
import com.flowglass.engine.log.TraceLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class LogCenterMenuUiTest {
    @Test
    fun pageExposesNewFilterEntriesAndRetentionPicker() {
        val app = RuntimeEnvironment.getApplication()
        val settings = LogSettings(app).apply {
            enabled = true
            level = TraceLevel.TRACE
            retentionDays = 7
        }
        val store = AppLogStore(app, settings)
        try {
            ScreenHarness {
                LogCenterPage(
                    store,
                    AppState(),
                    levelPicker = { _, _ -> },
                    retentionPicker = { _, onSelect ->
                        EditorPill("选择十四天", "测试选择十四天") { onSelect(14) }
                    },
                )
            }.use { h ->
                assertTrue(h.waitFor { h.hasLabel("启用日志记录") })
                assertTrue(h.hasLabel("导出日志"))
                assertTrue(h.hasLabel("清空全部日志"))
                assertTrue(h.hasLabel("执行追踪"))
                assertTrue(h.hasLabel("选择十四天"))
                h.click("选择十四天")
                assertEquals(14, LogSettings(app).retentionDays)
                h.click("执行追踪")
                assertTrue(h.waitFor { h.hasLabel("只看触发器异常") })
            }
        } finally {
            store.close()
        }
    }
}

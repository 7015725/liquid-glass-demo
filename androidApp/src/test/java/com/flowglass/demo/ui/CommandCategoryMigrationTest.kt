package com.flowglass.demo.ui

import com.flowglass.engine.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.nio.file.Files

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CommandCategoryMigrationTest {
    @Test fun oldSixIsBackedUpAndUpgradedWithoutAutomaticCategories() {
        // AtomicFile rename-over cannot overwrite an existing file on Windows; Linux CI covers this.
        org.junit.Assume.assumeFalse(
            "AtomicFile 在 Windows 上无法覆盖已有文件，请在 Linux CI 上运行",
            System.getProperty("os.name").startsWith("Windows"),
        )
        val state = AppState().also { it.autoCmds += Cmd(72, true, Ic.Bolt, "旧亮屏", "保留",
            actions = emptyList(), category = 4, enabled = true, executionSide = "system") }
        val old = JSONObject(AppStateJson.encode(state.snapshot())).put("formatVersion", 6).apply {
            getJSONObject("ui").remove("categories")
            getJSONObject("ui").getJSONObject("presentation").keys().forEach { key ->
                getJSONObject("ui").getJSONObject("presentation").getJSONObject(key).remove("userCategoryId")
            }
        }.toString()
        val folder = Files.createTempDirectory("category-migrate").toFile()
        val file = java.io.File(folder, "commands.json").also { it.writeText(old) }
        val loaded = CommandStore(file).load()
        assertNull(loaded.error)
        assertEquals("文档格式必须升级", com.flowglass.engine.CURRENT_FORMAT_VERSION, JSONObject(file.readText()).getInt("formatVersion"))
        assertEquals(old, java.io.File(folder, "commands.v6.bak.json").readText())
        val cmd = loaded.saved!!.autoCmds.single()
        assertEquals("旧亮屏", cmd.title)
        assertTrue(cmd.enabled)
        assertEquals("system", cmd.executionSide)
        assertEquals(4, cmd.category)
        val json = JSONObject(AppStateJson.encode(loaded.saved))
        assertEquals(0, json.getJSONObject("ui").getJSONArray("categories").length())
        val sidecars = json.getJSONObject("ui").getJSONObject("presentation")
        assertTrue(sidecars.getJSONObject(sidecars.keys().next()).isNull("userCategoryId"))
    }
}

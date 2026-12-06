package com.flowglass.demo.ui

import android.content.Context
import androidx.compose.ui.graphics.vector.addPathNodes
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The bundled catalog must stay complete and every path must parse into an ImageVector. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h640dp-xhdpi")
class IconCatalogTest {
    @Test
    fun indexCoversBothSetsAndEveryEntryHasPaths() = runBlocking {
        val context: Context = RuntimeEnvironment.getApplication()
        val entries = IconCatalog.index(context)
        assertTrue("图标索引过小：${entries.size}", entries.size >= 9_000)
        assertTrue(entries.any { it.set == "tabler" })
        assertTrue(entries.any { it.set == "lucide" })
        assertTrue("缺少 filled 图标", entries.any { it.style == "filled" })
        assertTrue("中文别名不足", entries.count { it.zh.isNotBlank() } >= 600)

        val json = Json { ignoreUnknownKeys = true }
        val assetIds = HashSet<String>()
        var pathCount = 0
        for (set in listOf("tabler", "tabler-filled", "lucide")) {
            val names = context.assets.list("icons/paths/$set").orEmpty()
            assertTrue("$set 缺少路径分片", names.isNotEmpty())
            for (file in names.filter { it.endsWith(".json") }) {
                val raw = context.assets.open("icons/paths/$set/$file").use { it.readBytes().decodeToString() }
                val shard = json.decodeFromString<Map<String, List<String>>>(raw)
                assetIds += shard.keys
                // Parse every path so a malformed upstream glyph fails here, not at render time.
                for (paths in shard.values) {
                    for (rawPath in paths) {
                        assertTrue("未知路径前缀：$rawPath", rawPath.startsWith("s:") || rawPath.startsWith("f:"))
                        addPathNodes(rawPath.substring(2))
                        pathCount++
                    }
                }
            }
        }
        val indexIds = entries.map { it.id }.toSet()
        assertEquals("索引与路径分片的图标集合不一致", indexIds, assetIds)
        assertTrue("路径数量异常：$pathCount", pathCount >= 10_000)

        // Build a sample of ImageVectors across all shards; the geometry was parsed above.
        val sample = entries.filterIndexed { i, _ -> i % 97 == 0 }
        var parsed = 0
        for (entry in sample) {
            val vector = IconCatalog.vector(context, entry.id)
            assertNotNull("无法解析图标 ${entry.id}", vector)
            parsed++
        }
        assertTrue("样本过小", parsed > 50)
    }

    @Test
    fun commandIconStringKeepsLegacyAndLibraryIds() {
        val builtin = Cmd(1, true, Ic.Rocket, "t", "", actions = emptyList())
        assertEquals("Rocket", builtin.iconString)
        val library = builtin.copy(iconId = "tabler:rocket")
        assertEquals("tabler:rocket", library.iconString)
        assertEquals(Ic.Rocket, library.ic)
    }

    @Test
    fun shardUsesFirstLetter() {
        assertEquals("r", IconCatalog.shardOf("rocket"))
        assertEquals("a", IconCatalog.shardOf("Arrow-Up"))
        assertEquals("_", IconCatalog.shardOf("↔"))
    }
}

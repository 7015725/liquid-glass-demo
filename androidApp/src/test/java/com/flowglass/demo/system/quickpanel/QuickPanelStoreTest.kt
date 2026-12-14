package com.flowglass.demo.system.quickpanel

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class QuickPanelStoreTest {
    @get:Rule val folder = TemporaryFolder()

    private fun storeFile(): File = File(folder.root, "quick_panels.json")

    @Test
    fun createUpsertDuplicateDeleteRoundTripsAtomically() {
        val file = storeFile()
        val first = QuickPanelStore.createNew(file)
        assertEquals("快捷面板", first.name)
        assertEquals(QuickPanelGrid.GRID_3X3, first.grid)
        assertEquals(QuickPanelPosition.LowerCenter, first.position)
        assertTrue(first.behavior.closeOnAction)

        val second = QuickPanelStore.createNew(file, QuickPanelGrid.GRID_4X4)
        assertEquals("快捷面板 2", second.name)
        assertEquals(QuickPanelGrid.GRID_4X4.defaultWidthPercent, second.behavior.widthPercent)

        val bound = first.copy(name = "常用工具").withSlot(
            QuickPanelSlot(index = 0, cmdId = 42L, label = "手电筒", iconId = "tabler:bolt"),
        )
        QuickPanelStore.upsert(file, bound)
        assertEquals("常用工具", QuickPanelStore.cachedName(first.id))

        val dup = requireNotNull(QuickPanelStore.duplicate(file, first.id))
        assertNotEquals(first.id, dup.id)
        assertEquals("常用工具 副本", dup.name)
        assertEquals(42L, dup.visibleSlots()[0].cmdId)

        val loaded = QuickPanelStore.load(file)
        assertEquals(3, loaded.size)
        assertEquals("常用工具", loaded.first { it.id == first.id }.name)

        QuickPanelStore.delete(file, second.id)
        val afterDelete = QuickPanelStore.load(file)
        assertEquals(2, afterDelete.size)
        assertNull(afterDelete.firstOrNull { it.id == second.id })
    }

    @Test
    fun shrinkingAndExpandingGridPreservesHigherSlotBindings() {
        val base = QuickPanelPreset(id = "qp_1", name = "测试", grid = QuickPanelGrid.GRID_3X3)
            .withSlot(QuickPanelSlot(index = 0, cmdId = 10L, label = "零号"))
            .withSlot(QuickPanelSlot(index = 7, cmdId = 77L, label = "七号"))

        assertEquals(9, base.visibleSlots().size)
        assertEquals(77L, base.visibleSlots()[7].cmdId)
        assertEquals(2, base.boundCount())

        val shrunk = base.withGrid(QuickPanelGrid.GRID_2X2)
        assertEquals(4, shrunk.visibleSlots().size)
        assertEquals(1, shrunk.boundCount())
        assertEquals(QuickPanelGrid.GRID_2X2.defaultWidthPercent, shrunk.behavior.widthPercent)

        val restored = shrunk.withGrid(QuickPanelGrid.GRID_3X3)
        assertEquals(9, restored.visibleSlots().size)
        assertEquals(77L, restored.visibleSlots()[7].cmdId)
        assertEquals("七号", restored.visibleSlots()[7].label)
    }

    @Test
    fun layoutMathClampsInsideSafeInsetsAndMatchesDefaultLowerCenter() {
        val (cx, cy) = QuickPanelLayoutMath.computeOffsetPx(
            containerW = 1080,
            containerH = 2400,
            panelW = 880,
            panelH = 900,
            insetLeft = 24,
            insetTop = 100,
            insetRight = 24,
            insetBottom = 80,
            xPercent = QuickPanelPosition.DEFAULT_X_PERCENT,
            yPercent = QuickPanelPosition.DEFAULT_Y_PERCENT,
        )
        // Horizontally centered: (1080 - 880) / 2 = 100
        assertEquals(100, cx)
        // Lower middle: minY=100, maxY=2400-80-900=1420 -> 100 + 1320 * 0.78 = 1129
        assertEquals(1129, cy)

        val (minX, minY) = QuickPanelLayoutMath.computeOffsetPx(
            containerW = 1080, containerH = 2400, panelW = 880, panelH = 900,
            insetLeft = 24, insetTop = 100, insetRight = 24, insetBottom = 80,
            xPercent = -0.5f, yPercent = -1f,
        )
        assertEquals(24, minX)
        assertEquals(100, minY)

        val (maxX, maxY) = QuickPanelLayoutMath.computeOffsetPx(
            containerW = 1080, containerH = 2400, panelW = 880, panelH = 900,
            insetLeft = 24, insetTop = 100, insetRight = 24, insetBottom = 80,
            xPercent = 2.0f, yPercent = 2.0f,
        )
        assertEquals(176, maxX)
        assertEquals(1420, maxY)
    }

    @Test
    fun corruptedFileReturnsEmptyWithoutDestroyingDiskContents() {
        val file = storeFile()
        val broken = "{not valid json"
        file.writeText(broken)
        assertTrue(QuickPanelStore.load(file).isEmpty())
        assertEquals(broken, file.readText())
    }

    @Test
    fun backupCodecAndExtractPanelIdHandleStructuredAndPlainInput() {
        val presets = listOf(
            QuickPanelPreset(
                id = "qp_home",
                name = "居家控制",
                grid = QuickPanelGrid.GRID_2X2,
                position = QuickPanelPosition(0.3f, 0.7f),
                slots = listOf(QuickPanelSlot(index = 1, cmdId = 99L, label = "开灯")),
            ),
        )
        val encoded = QuickPanelStore.encodeForBackup(presets)
        val decoded = requireNotNull(QuickPanelStore.decodeFromBackup(encoded))
        assertEquals(1, decoded.size)
        assertEquals("居家控制", decoded.single().name)
        assertEquals(99L, decoded.single().visibleSlots()[1].cmdId)
        assertNull(QuickPanelStore.decodeFromBackup("{\"version\":99,\"panels\":[]}"))

        assertEquals("qp_home", QuickPanelStore.extractPanelId("qp_home"))
        assertEquals("qp_home", QuickPanelStore.extractPanelId("""{"panelId":"qp_home"}"""))
        assertEquals("", QuickPanelStore.extractPanelId("   "))
        assertNotNull(decoded.single().position.summaryLabel())
    }
}

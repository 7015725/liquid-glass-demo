package com.flowglass.demo.ui

import com.flowglass.engine.RuleUiMetadata
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class CommandCategorySnapshotTest {
    @Test fun uiOnlyChangesAreDistinctSnapshots() {
        val before = PersistedAppState(emptyList(), emptyList(), emptyList(), true, 1)
        val after = PersistedAppState(emptyList(), emptyList(), emptyList(), true, 1,
            engineUi = RuleUiMetadata(startedAt = 17))
        assertNotEquals("仅 UI metadata 变化也必须触发 snapshotFlow", before, after)
        assertNotEquals(before.hashCode(), after.hashCode())
    }
}

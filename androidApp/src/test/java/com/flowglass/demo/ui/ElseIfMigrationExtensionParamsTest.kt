package com.flowglass.demo.ui

import com.flowglass.engine.Rule as EngineRule
import com.flowglass.engine.RuleBranch
import com.flowglass.engine.RuleComponent
import com.flowglass.engine.RuleDocument
import com.flowglass.engine.RuleJson
import com.flowglass.engine.RuleType
import com.flowglass.engine.RuleUiMetadata
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * FG-STO-12: importing a legacy else-if chain normalizes the UI tree. The canonical rule kept
 * for the first save must be normalized the same way, or withIds binds the branch action's ID to
 * the new wrapper if and the action's unknown extension params disappear on that first save.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ElseIfMigrationExtensionParamsTest {
    @get:Rule val folder = TemporaryFolder()

    private fun condition(name: String) = RuleComponent(
        "condition.variable",
        params = mapOf(
            "left" to JsonPrimitive("{$name}"),
            "op" to JsonPrimitive("eq"),
            "right" to JsonPrimitive("yes"),
        ),
    )

    private fun action(id: Long, text: String, extension: String? = null) = RuleComponent(
        "action.toast",
        params = buildMap {
            put("text", JsonPrimitive(text))
            if (extension != null) put("audit.extension", JsonPrimitive(extension))
        },
        id = id,
    )

    private fun oldElseIfRule() = RuleComponent(
        "block.if",
        id = 7000,
        conditions = listOf(condition("a")),
        children = listOf(action(7002, "A")),
        branches = listOf(
            RuleBranch(conditions = listOf(condition("b")), children = listOf(action(7001, "B", "保留"))),
            RuleBranch(children = listOf(action(7003, "Z"))),
        ),
    )

    private fun List<RuleComponent>.findComponent(id: Long): RuleComponent? {
        for (component in this) {
            if (component.id == id) return component
            component.children.findComponent(id)?.let { return it }
            component.conditions.findComponent(id)?.let { return it }
            for (branch in component.branches) {
                branch.conditions.findComponent(id)?.let { return it }
                branch.children.findComponent(id)?.let { return it }
            }
        }
        return null
    }

    @Test
    fun firstSaveKeepsTheOriginalBranchActionIdAndItsExtensionParams() {
        val document = RuleDocument(
            rules = listOf(EngineRule("r", "旧数据", type = RuleType.MANUAL, actions = listOf(oldElseIfRule()))),
            ui = RuleUiMetadata(),
        )
        val file = folder.newFile("commands.json")
        file.writeText(RuleJson.encode(document))
        val store = CommandStore(file)
        val loaded = store.load()
        assertNull("旧式 else-if 存档必须能打开", loaded.error)
        val state = loaded.appState()
        val command = state.oneTaps.single()
        state.setDescription(command.id, "只改无关说明")

        assertTrue(store.save(state.snapshot()))
        val saved = RuleJson.decode(file.readText()).rules.single().actions
        val nested = saved.single().branches.single().children.single()
        assertEquals("block.if", nested.type)
        val kept = saved.findComponent(7001)
        assertNotNull("原分支动作必须保留自己的 ID", kept)
        assertEquals("action.toast", kept!!.type)
        assertEquals(JsonPrimitive("B"), kept.params["text"])
        assertEquals(
            "首次保存不得丢失分支步骤的扩展参数",
            JsonPrimitive("保留"),
            kept.params["audit.extension"],
        )
    }
}

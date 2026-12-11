package com.flowglass.demo.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.flowglass.engine.BlockKind
import com.flowglass.engine.BuiltInComponents

/**
 * Owns block-page breadcrumb navigation inside the command editor.
 * Must be instantiated synchronously during [AppState] construction on the main thread.
 */
internal class EditorBlockNavigator(
    private val currentCommand: () -> Cmd?,
) {
    /** 当前块编辑页路径；空表示指令根页。 */
    var blockPath by mutableStateOf<List<Long>>(emptyList())

    fun reset() {
        blockPath = emptyList()
    }

    /** True when [id] can be opened from the current page as a block page. */
    fun canOpenBlock(id: Long): Boolean {
        val cmd = currentCommand() ?: return false
        val node = cmd.actions.findActionNode(id) ?: return false
        if (blockKind(node) !in BlockPageKinds) return false
        val parentId = blockPath.lastOrNull() ?: return cmd.actions.any { it.id == id }
        val parent = cmd.actions.findActionNode(parentId) ?: return false
        return (parent.children + parent.branches.flatMap { it.children }).any { it.id == id }
    }

    fun openBlock(id: Long) {
        if (canOpenBlock(id)) blockPath = blockPath + id
    }

    fun backBlock() {
        blockPath = blockPath.dropLast(1)
    }

    fun gotoBlock(index: Int) {
        blockPath = blockPath.take((index + 1).coerceAtLeast(0))
    }

    /** Path from the command root to [blockId], or null when it is not an openable block. */
    fun blockPathTo(blockId: Long): List<Long>? {
        val cmd = currentCommand() ?: return null
        fun walk(items: List<CommandItem>, ancestors: List<Long>): List<Long>? {
            for (item in items) {
                val isBlock = blockKind(item) in BlockPageKinds
                val next = if (isBlock) ancestors + item.id else ancestors
                if (isBlock && item.id == blockId) return next
                walk(item.children, next)?.let { return it }
                for (branch in item.branches) {
                    walk(branch.children, next)?.let { return it }
                }
            }
            return null
        }
        return walk(cmd.actions, emptyList())
    }

    /** Opens the page that owns [blockId], including a nested block from a validation row. */
    fun openBlockAt(blockId: Long) {
        val path = blockPathTo(blockId) ?: return
        blockPath = validBlockPath(path)
    }

    /** Drops any path level whose node is missing, wrong kind or no longer a direct child. */
    fun validBlockPath(path: List<Long>): List<Long> {
        val cmd = currentCommand() ?: return emptyList()
        var items = cmd.actions
        val out = mutableListOf<Long>()
        for (id in path) {
            val node = items.firstOrNull { it.id == id } ?: break
            if (blockKind(node) !in BlockPageKinds) break
            out += id
            items = node.children + node.branches.flatMap { it.children }
        }
        return out
    }

    private fun blockKind(item: CommandItem): BlockKind? =
        item.typeId?.let { BuiltInComponents.registry().find(it)?.block }

    companion object {
        internal val BlockPageKinds = setOf(
            BlockKind.IF,
            BlockKind.LOOP,
            BlockKind.WAIT,
            BlockKind.FOREACH,
            BlockKind.SWITCH,
        )
    }
}

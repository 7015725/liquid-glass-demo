package com.flowglass.demo.ui

import com.flowglass.engine.normalizeElseIfBranchChain

/**
 * UI-side fallback for commands constructed directly (tests, legacy in-memory snapshots).
 * Normal file loads go through the engine normalizer before mapping; this delegates to the
 * shared [normalizeElseIfBranchChain] helper so branch-ordering rules stay in one place.
 */
internal fun List<CommandItem>.normalizeUiElseIfBranches(nextId: () -> Long): List<CommandItem> =
    map { item ->
        val children = item.children.normalizeUiElseIfBranches(nextId)
        val conditions = item.conditions.normalizeUiElseIfBranches(nextId)
        val branches = item.branches.map { branch ->
            branch.copy(
                children = branch.children.normalizeUiElseIfBranches(nextId),
                conditions = branch.conditions.normalizeUiElseIfBranches(nextId),
            )
        }
        val normalized = item.copy(children = children, conditions = conditions, branches = branches)
        if (normalized.typeId == "block.if") {
            normalized.copy(
                branches = normalized.branches.normalizeElseIfBranchChain(
                    hasConditions = { it.conditions.isNotEmpty() },
                    makeNestedIf = { first, tail ->
                        CommandItem(
                            id = nextId(),
                            name = "如果",
                            parameter = "",
                            ic = Ic.Puzzle,
                            typeId = "block.if",
                            children = first.children,
                            branches = tail,
                            conditions = first.conditions,
                        )
                    },
                    makeElseBranch = { nested -> CommandBranch(children = listOf(nested)) },
                ),
            )
        } else {
            normalized
        }
    }

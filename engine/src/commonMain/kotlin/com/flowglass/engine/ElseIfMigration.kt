package com.flowglass.engine

/**
 * Converts an if-block with old-style else-if branches into the nested-if representation used by
 * the editor:
 *
 * `if A then X else if B then Y else Z`
 * -> `if A then X else (if B then Y else Z)`
 *
 * The engine can still execute conditioned branches directly; this conversion is for the editor's
 * three-section if page. It is pure and preserves component params/conditions/children.
 */
fun RuleComponent.normalizeElseIfBranches(): RuleComponent {
    fun normalizeBranch(branch: RuleBranch): RuleBranch = RuleBranch(
        conditions = branch.conditions.map { it.normalizeElseIfBranches() },
        children = branch.children.map { it.normalizeElseIfBranches() },
        caseValue = branch.caseValue,
    )

    val normalized = copy(
        children = children.map { it.normalizeElseIfBranches() },
        branches = branches.map(::normalizeBranch),
        conditions = conditions.map { it.normalizeElseIfBranches() },
    )
    if (normalized.type != "block.if") return normalized
    return normalized.copy(branches = normalized.branches.normalizedIfChain())
}

/**
 * Shared branch-chain normalization used by both the engine (`RuleBranch`/`RuleComponent`) and
 * the UI (`CommandBranch`/`CommandItem`). If [this] starts with one or more conditioned branches,
 * wraps the first one as the body of a new plain-else branch and recurses into the remaining chain.
 * An invalid ordering (plain `else` before a later `else-if`) is preserved untouched rather than
 * silently dropping the conditioned branch.
 */
fun <B, N> List<B>.normalizeElseIfBranchChain(
    hasConditions: (B) -> Boolean,
    makeNestedIf: (B, List<B>) -> N,
    makeElseBranch: (N) -> B,
): List<B> {
    val firstElseIf = indexOfFirst(hasConditions)
    if (firstElseIf < 0) return this
    if (take(firstElseIf).any { !hasConditions(it) }) return this
    val first = this[firstElseIf]
    val nested = makeNestedIf(
        first,
        drop(firstElseIf + 1).normalizeElseIfBranchChain(hasConditions, makeNestedIf, makeElseBranch),
    )
    return take(firstElseIf) + makeElseBranch(nested)
}

private fun List<RuleBranch>.normalizedIfChain(): List<RuleBranch> =
    normalizeElseIfBranchChain(
        hasConditions = { it.conditions.isNotEmpty() },
        makeNestedIf = { first, tail ->
            RuleComponent(
                type = "block.if",
                children = first.children,
                branches = tail,
                conditions = first.conditions,
            )
        },
        makeElseBranch = { nested -> RuleBranch(children = listOf(nested)) },
    )

package com.flowglass.demo.ui

import com.flowglass.engine.BlockKind
import com.flowglass.engine.BuiltInComponents
import com.flowglass.engine.ComponentKind
import com.flowglass.engine.RunRuleParameter
import com.flowglass.engine.trigger.TriggerTypes
import com.flowglass.engine.unsupportedReason

/**
 * C2 编辑期校验：块是否完整、调用目标是否存在、是否成环。
 * 这里只负责在界面上提前说清楚；保存不因调用图问题失败，执行期由深度上限兜底。
 */
internal data class ValidationIssue(val ownerId: Long?, val text: String)

internal fun AppState.validationIssues(cmd: Cmd): List<String> = validationItems(cmd).map { it.text }

/** Validation entries keep the owning block id so a block card can show its own count. */
internal fun AppState.validationItems(cmd: Cmd): List<ValidationIssue> {
    val issues = mutableListOf<ValidationIssue>()
    fun issue(ownerId: Long?, text: String) { issues += ValidationIssue(ownerId, text) }
    val titles = (autoCmds + oneTaps).map { it.title.trim() }
    val registry = BuiltInComponents.registry()

    cmd.triggerMatch.unsupportedReason(condition = false)?.let { reason ->
        issue(null, "触发器匹配方式未实现：$reason")
    }
    cmd.conditionMatch.unsupportedReason(condition = true)?.let { reason ->
        issue(null, "条件匹配方式未实现：$reason")
    }

    fun checkComponent(item: CommandItem, expected: ComponentKind, section: String) {
        val type = item.typeId
        if (!type.isNullOrBlank()) {
            when {
                type == "legacy.unknown" -> issue(item.id, "「${item.name}」是旧版组件，请重新编辑")
                else -> {
                    val meta = registry.find(type)
                    when {
                        meta == null -> issue(item.id, "「${item.name}」类型未注册：$type")
                        meta.kind != expected -> issue(item.id, "「${item.name}」与${section}位置不匹配")
                        expected == ComponentKind.TRIGGER && TriggerTypes.sourceOf(type) == null ->
                            issue(item.id, "「${item.name}」触发器暂不支持监听")
                    }
                }
            }
        }
        item.conditions.forEach { checkComponent(it, ComponentKind.CONDITION, "条件") }
        item.children.forEach { checkComponent(it, ComponentKind.ACTION, "动作") }
        item.branches.forEach { branch ->
            branch.conditions.forEach { checkComponent(it, ComponentKind.CONDITION, "条件") }
            branch.children.forEach { checkComponent(it, ComponentKind.ACTION, "动作") }
        }
    }

    cmd.triggers.forEach { checkComponent(it, ComponentKind.TRIGGER, "触发器") }
    cmd.conditions.forEach { checkComponent(it, ComponentKind.CONDITION, "条件") }
    cmd.actions.forEach { checkComponent(it, ComponentKind.ACTION, "动作") }

    fun loopTimes(item: CommandItem): Int? =
        item.parameter.split('|').getOrNull(1)?.trim()?.toIntOrNull()

    fun walk(items: List<CommandItem>, loopDepth: Int) {
        for (item in items) {
            val block = item.typeId?.let { BuiltInComponents.registry().find(it)?.block }
            when (block) {
                BlockKind.IF -> {
                    if (item.conditions.isEmpty()) issue(item.id, "「${item.name}」缺少条件")
                    if (item.children.isEmpty() && item.branches.all { it.children.isEmpty() }) {
                        issue(item.id, "「${item.name}」还没有任何步骤")
                    }
                }
                BlockKind.LOOP -> {
                    val byTimes = item.parameter.contains("按次数")
                    if (byTimes) {
                        val times = loopTimes(item)
                        if (times == null || times <= 0) issue(item.id, "「${item.name}」的次数无效")
                        if (times != null && times > 1000) issue(item.id, "「${item.name}」最多循环 1000 次")
                    } else if (item.conditions.isEmpty()) {
                        issue(item.id, "「${item.name}」缺少循环条件")
                    }
                    if (item.children.isEmpty()) issue(item.id, "「${item.name}」循环体为空")
                }
                BlockKind.WAIT -> if (item.conditions.isEmpty()) issue(item.id, "「${item.name}」缺少等待条件")
                BlockKind.FOREACH -> {
                    val source = item.parameter.substringBefore('|').trim()
                    if (source.isEmpty()) issue(item.id, "「${item.name}」未设置列表来源")
                    if (item.children.isEmpty()) issue(item.id, "「${item.name}」循环体为空")
                }
                BlockKind.SWITCH -> {
                    val subject = item.parameter.substringBefore('|').trim()
                    if (subject.isEmpty()) issue(item.id, "「${item.name}」未设置匹配值")
                    if (item.branches.isEmpty() || item.branches.all { it.children.isEmpty() }) {
                        issue(item.id, "「${item.name}」还没有任何分支步骤")
                    }
                }
                BlockKind.DELETE_VAR -> {
                    val varName = item.parameter.substringBefore('|').trim()
                    if (varName.isEmpty()) issue(item.id, "「${item.name}」未设置变量名")
                }
                BlockKind.NOOP -> Unit
                BlockKind.BREAK -> if (loopDepth == 0) issue(item.id, "「${item.name}」不在循环内")
                BlockKind.RUN_RULE -> {
                    val target = RunRuleParameter.fromDisplay(item.parameter).target.trim()
                    when {
                        target.isEmpty() -> issue(item.id, "「${item.name}」还没有选择目标指令")
                        titles.none { it == target } -> issue(item.id, "找不到目标指令「$target」")
                    }
                }
                else -> Unit
            }
            val nextLoopDepth = loopDepth + if (block == BlockKind.LOOP || block == BlockKind.FOREACH) 1 else 0
            walk(item.children, nextLoopDepth)
            item.branches.forEach { walk(it.children, loopDepth) }
        }
    }

    walk(cmd.actions, 0)

    // 以当前指令为起点沿 run_rule 走一遍，发现回到自己即认为成环。
    val graph = mutableMapOf<String, List<String>>()
    (autoCmds + oneTaps).forEach { command ->
        val targets = mutableListOf<String>()
        fun collect(items: List<CommandItem>) {
            items.forEach { item ->
                if (item.typeId == "action.run_rule") {
                    val target = RunRuleParameter.fromDisplay(item.parameter).target.trim()
                    if (target.isNotEmpty()) targets += target
                }
                collect(item.children)
                item.branches.forEach { collect(it.children) }
            }
        }
        collect(command.actions)
        graph[command.title.trim()] = targets.distinct()
    }
    val start = cmd.title.trim()
    val stack = ArrayDeque<String>()
    // Reachability only needs one visit per node: a node that did not lead back to [start] once
    // cannot lead back later, and forgetting it re-walks the same subgraph per duplicate edge.
    val seen = mutableSetOf<String>()
    fun findCycle(node: String): List<String>? {
        if (node == start && stack.isNotEmpty()) return stack.toList() + node
        if (!seen.add(node)) return null
        stack.addLast(node)
        for (next in graph[node].orEmpty()) {
            findCycle(next)?.let { return it }
        }
        stack.removeLast()
        return null
    }
    findCycle(start)?.let { path ->
        if (issues.none { it.text.contains("成环") }) issue(null, "指令调用成环：${path.joinToString(" → ")}")
    }
    return issues
}

/** Issues owned by [blockId] or any nested block, in the same order as the global banner. */
internal fun AppState.blockValidationIssues(cmd: Cmd, blockId: Long): List<String> {
    val block = cmd.actions.findActionNode(blockId) ?: return emptyList()
    val ids = buildSet {
        fun add(item: CommandItem) {
            add(item.id)
            item.children.forEach(::add)
            item.branches.forEach { branch -> branch.children.forEach(::add) }
        }
        add(block)
    }
    return validationItems(cmd).filter { it.ownerId in ids }.map { it.text }
}

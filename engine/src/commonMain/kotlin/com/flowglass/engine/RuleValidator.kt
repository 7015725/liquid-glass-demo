package com.flowglass.engine

import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive

data class ValidationIssue(val path: String, val message: String)

object RuleValidator {
    private const val MAX_BLOCK_DEPTH = 32
    private const val MAX_CALL_DEPTH = 5

    fun validate(
        rule: Rule,
        registry: ComponentRegistry? = null,
        globalNames: Set<String> = emptySet(),
    ): List<ValidationIssue> = buildList {
        if (rule.id.isBlank()) add(ValidationIssue("id", "规则标识不能为空"))
        if (rule.name.isBlank()) add(ValidationIssue("name", "规则名称不能为空"))
        if (rule.type == RuleType.MANUAL && (rule.triggers.isNotEmpty() || rule.conditions.isNotEmpty())) {
            add(ValidationIssue("type", "一键指令不能包含触发器或条件"))
        }
        if (rule.type == RuleType.MANUAL && rule.hooks?.hasAutoOnlyHooks == true) {
            add(ValidationIssue("hooks", "一键指令仅支持「开始时」与「被停止时」钩子"))
        }
        validateMatch("triggerMatch", rule.triggerMatch, rule.triggers.size, condition = false, addIssue = ::add)
        validateMatch("conditionMatch", rule.conditionMatch, rule.conditions.size, condition = true, addIssue = ::add)
        rule.triggers.forEachIndexed { index, component -> validateComponent("triggers[$index]", component, ComponentKind.TRIGGER, registry, ::add) }
        rule.conditions.forEachIndexed { index, component -> validateComponent("conditions[$index]", component, ComponentKind.CONDITION, registry, ::add) }
        rule.actions.forEachIndexed { index, component ->
            validateComponent("actions[$index]", component, ComponentKind.ACTION, registry, ::add)
            validateNested("actions[$index]", component, registry, insideLoop = false, depth = 1, addIssue = ::add)
        }
        rule.quit?.let { quit ->
            validateMatch("quit.conditionMatch", quit.conditionMatch, quit.conditions.size, condition = true, addIssue = ::add)
            quit.triggers.forEachIndexed { index, component ->
                validateComponent("quit.triggers[$index]", component, ComponentKind.TRIGGER, registry, ::add)
                if (component.children.isNotEmpty() || component.branches.isNotEmpty()) {
                    add(ValidationIssue("quit.triggers[$index]", "触发器不能包含块"))
                }
            }
            quit.conditions.forEachIndexed { index, component ->
                validateComponent("quit.conditions[$index]", component, ComponentKind.CONDITION, registry, ::add)
            }
            quit.actions.forEachIndexed { index, component ->
                validateComponent("quit.actions[$index]", component, ComponentKind.ACTION, registry, ::add)
                validateNested("quit.actions[$index]", component, registry, insideLoop = false, depth = 1, addIssue = ::add)
            }
        }
        rule.hooks?.let { hooks ->
            listOf(
                "onEnabled" to hooks.onEnabled.actions,
                "onDisabled" to hooks.onDisabled.actions,
                "onDeleted" to hooks.onDeleted.actions,
                "onUpdated" to hooks.onUpdated.actions,
                "onStopped" to hooks.onStopped.actions,
                "onStart" to hooks.onStart.actions,
            ).forEach { (slot, list) ->
                list.forEachIndexed { index, component ->
                    validateComponent("hooks.$slot[$index]", component, ComponentKind.ACTION, registry, ::add)
                    validateNested("hooks.$slot[$index]", component, registry, insideLoop = false, depth = 1, addIssue = ::add)
                }
            }
        }
        rule.locals.forEachIndexed { index, local ->
            if (local.name.isBlank()) add(ValidationIssue("locals[$index].name", "变量名不能为空"))
            else if (!VariableName.isValid(local.name)) add(ValidationIssue("locals[$index].name", "变量名不合法：${local.name}"))
        }
        rule.triggers.forEachIndexed { index, component ->
            if (component.children.isNotEmpty() || component.branches.isNotEmpty()) {
                add(ValidationIssue("triggers[$index]", "触发器不能包含块"))
            }
        }
        if (registry != null) addAll(validateOutputs(rule, registry, globalNames))
    }

    /**
     * Whole-document checks that a single rule cannot answer: call cycles, missing targets and
     * the nesting depth limit.
     */
    fun validateDocument(document: RuleDocument, registry: ComponentRegistry? = null): List<ValidationIssue> = buildList {
        document.rules.forEachIndexed { index, rule ->
            validate(rule, registry, document.globals.keys).forEach { add(ValidationIssue("rules[$index].${it.path}", it.message)) }
        }
        val names = document.rules.map { it.name.trim() }
        names.groupBy { it }.filter { (name, group) -> name.isNotEmpty() && group.size > 1 }
            .forEach { (name, _) -> add(ValidationIssue("rules", "指令名称重复，串联时只会找到第一条：$name")) }

        val byName = document.rules.associateBy { it.name.trim() }
        val edges = document.rules.associate { rule ->
            rule.name.trim() to callsIn(rule.actions).map { it.first }.distinct()
        }
        for ((from, targets) in edges) for (target in targets) {
            if (target !in byName) add(ValidationIssue("rules", "「$from」调用的指令不存在：$target"))
        }

        val state = mutableMapOf<String, Int>()
        val stack = mutableListOf<String>()
        fun visit(name: String) {
            when (state[name]) {
                1 -> {
                    val cycle = stack.dropWhile { it != name } + name
                    add(ValidationIssue("rules", "指令调用成环：${cycle.joinToString(" → ")}"))
                    return
                }
                2 -> return
            }
            state[name] = 1
            stack += name
            for (target in edges[name].orEmpty()) if (target in byName) visit(target)
            stack.removeAt(stack.lastIndex)
            state[name] = 2
        }
        for (name in byName.keys) if (state[name] == null) visit(name)

        fun longest(name: String, seen: MutableSet<String>): Int {
            if (!seen.add(name)) return 0
            val deepest = edges[name].orEmpty().filter { it in byName }.maxOfOrNull { longest(it, seen) } ?: 0
            seen.remove(name)
            return deepest + 1
        }
        for (name in byName.keys) {
            val depth = longest(name, mutableSetOf())
            if (depth - 1 > MAX_CALL_DEPTH) add(ValidationIssue("rules", "调用层级超过 $MAX_CALL_DEPTH 层：$name"))
        }
    }

    private fun callsIn(nodes: List<RuleComponent>): List<Pair<String, RuleComponent>> {
        val result = mutableListOf<Pair<String, RuleComponent>>()
        fun walk(component: RuleComponent) {
            if (component.type == "action.run_rule") {
                val target = (component.params["rule"] as? JsonPrimitive)?.content?.trim().orEmpty()
                if (target.isNotEmpty()) result += target to component
            }
            component.children.forEach(::walk)
            component.branches.forEach { branch -> branch.children.forEach(::walk) }
        }
        nodes.forEach(::walk)
        return result
    }

    private fun validateNested(
        path: String,
        component: RuleComponent,
        registry: ComponentRegistry?,
        insideLoop: Boolean,
        depth: Int,
        addIssue: (ValidationIssue) -> Unit,
    ) {
        if (depth > MAX_BLOCK_DEPTH) {
            addIssue(ValidationIssue(path, "块嵌套超过 $MAX_BLOCK_DEPTH 层"))
            return
        }
        val meta = registry?.find(component.type)
        val block = meta?.block
        val isContainer = block == BlockKind.IF || block == BlockKind.LOOP ||
            block == BlockKind.FOREACH || block == BlockKind.SWITCH
        if (!isContainer && (component.children.isNotEmpty() || component.branches.isNotEmpty())) {
            addIssue(ValidationIssue(path, "「${meta?.name ?: component.type}」不能包含子步骤"))
        }
        if (component.onError == OnError.RETRY && block != null) {
            addIssue(ValidationIssue("$path.onError", "块级错误处理只支持停止或继续，重试请设在普通步骤上"))
        }
        when (block) {
            BlockKind.IF -> {
                if (component.conditions.isEmpty()) addIssue(ValidationIssue("$path.conditions", "如果块缺少条件"))
                val elseCount = component.branches.count { it.conditions.isEmpty() }
                if (elseCount > 1) addIssue(ValidationIssue("$path.branches", "最多只能有一个否则分支"))
                if (component.branches.dropLast(elseCount).any { it.conditions.isEmpty() }) {
                    addIssue(ValidationIssue("$path.branches", "否则如果缺少条件"))
                }
                if (component.children.isEmpty() && component.branches.all { it.children.isEmpty() }) {
                    addIssue(ValidationIssue("$path.children", "如果块没有任何步骤"))
                }
            }
            BlockKind.LOOP -> {
                val mode = (component.params["mode"] as? JsonPrimitive)?.content ?: "times"
                if (mode == "while" && component.conditions.isEmpty()) {
                    addIssue(ValidationIssue("$path.conditions", "条件循环缺少条件"))
                }
                if (mode != "while") {
                    val times = (component.params["times"] as? JsonPrimitive)?.content?.toIntOrNull()
                    if (times == null || times !in 1..1000) addIssue(ValidationIssue("$path.params.times", "循环次数需在 1–1000"))
                }
                if (component.children.isEmpty()) addIssue(ValidationIssue("$path.children", "循环体为空"))
            }
            BlockKind.FOREACH -> {
                val source = (component.params["source"] as? JsonPrimitive)?.content?.trim().orEmpty()
                if (source.isEmpty()) addIssue(ValidationIssue("$path.params.source", "遍历列表缺少数据源"))
                if (component.children.isEmpty()) addIssue(ValidationIssue("$path.children", "遍历循环体为空"))
            }
            BlockKind.SWITCH -> {
                val subject = (component.params["subject"] as? JsonPrimitive)?.content?.trim().orEmpty()
                if (subject.isEmpty()) addIssue(ValidationIssue("$path.params.subject", "多分支匹配缺少待匹配值"))
                if (component.children.isEmpty() && component.branches.all { it.children.isEmpty() }) {
                    addIssue(ValidationIssue("$path.branches", "多分支匹配没有任何步骤"))
                }
            }
            BlockKind.WAIT -> {
                if (component.conditions.isEmpty()) addIssue(ValidationIssue("$path.conditions", "等待块缺少条件"))
                val timeout = (component.params["timeout"] as? JsonPrimitive)?.content?.toLongOrNull()
                if (timeout == null || timeout !in 1_000..3_600_000) {
                    addIssue(ValidationIssue("$path.params.timeout", "超时需在 1 秒到 1 小时之间"))
                }
                val poll = (component.params["poll"] as? JsonPrimitive)?.content?.toLongOrNull()
                if (poll != null && poll !in 250..5_000) {
                    addIssue(ValidationIssue("$path.params.poll", "轮询间隔需在 250 毫秒到 5 秒之间"))
                }
            }
            BlockKind.BREAK -> if (!insideLoop) addIssue(ValidationIssue(path, "跳出循环只能放在循环内"))
            BlockKind.RUN_RULE -> {
                val target = (component.params["rule"] as? JsonPrimitive)?.content?.trim().orEmpty()
                if (target.isEmpty()) addIssue(ValidationIssue("$path.params.rule", "未选择目标指令"))
            }
            else -> Unit
        }
        if (component.conditions.isNotEmpty() && block !in setOf(BlockKind.IF, BlockKind.LOOP, BlockKind.WAIT)) {
            if (block != null) addIssue(ValidationIssue("$path.conditions", "该块不支持条件"))
        }
        val childInsideLoop = insideLoop || block == BlockKind.LOOP || block == BlockKind.FOREACH
        component.children.forEachIndexed { index, child ->
            validateComponent("$path.children[$index]", child, ComponentKind.ACTION, registry, addIssue)
            validateNested("$path.children[$index]", child, registry, childInsideLoop, depth + 1, addIssue)
        }
        component.branches.forEachIndexed { branchIndex, branch ->
            branch.conditions.forEachIndexed { index, condition ->
                validateComponent("$path.branches[$branchIndex].conditions[$index]", condition, ComponentKind.CONDITION, registry, addIssue)
            }
            branch.children.forEachIndexed { index, child ->
                val childPath = "$path.branches[$branchIndex].children[$index]"
                validateComponent(childPath, child, ComponentKind.ACTION, registry, addIssue)
                validateNested(childPath, child, registry, insideLoop, depth + 1, addIssue)
            }
        }
    }

    private fun validateOutputs(
        rule: Rule,
        registry: ComponentRegistry,
        globalNames: Set<String>,
    ): List<ValidationIssue> = buildList {
        val reserved = linkedSetOf<String>()
        reserved += BuiltInVariables.all.map { it.name }
        reserved += rule.locals.map { it.name }
        reserved += globalNames
        rule.triggers.forEach { trigger ->
            reserved += OutputCatalog.methodExtractionNames(trigger.type, trigger.params)
        }
        val used = linkedMapOf<String, String>() // name -> component path

        fun check(path: String, component: RuleComponent) {
            val meta = registry.find(component.type)
            if (meta == null) {
                if (component.outputs.isNotEmpty()) add(ValidationIssue("$path.outputs", "未知组件不能声明输出"))
                return
            }
            if (meta.kind == ComponentKind.CONDITION) {
                if (component.outputs.isNotEmpty()) add(ValidationIssue("$path.outputs", "条件没有输出"))
                return
            }
            val specs = OutputCatalog.allOutputs(meta)
            if (specs.isEmpty()) {
                add(ValidationIssue("$path.outputs", "「${meta.name}」没有声明输出"))
            } else if (component.outputs.isEmpty()) {
                add(ValidationIssue("$path.outputs", "「${meta.name}」缺少输出绑定"))
                return
            }
            OutputCatalog.validateBindings(meta, component.outputs).forEach { issue ->
                add(ValidationIssue("$path.outputs", issue))
            }
            for (binding in component.outputs.filter { it.enabled }) {
                if (!VariableName.isValid(binding.name)) continue
                if (binding.name in reserved) {
                    add(ValidationIssue("$path.outputs", "输出变量名与内置/局部/全局/提取变量冲突：${binding.name}"))
                    continue
                }
                val previous = used.putIfAbsent(binding.name, path)
                if (previous != null) {
                    add(ValidationIssue("$path.outputs", "输出变量名重复：${binding.name}（也用于 $previous）"))
                }
            }
        }

        fun walk(path: String, component: RuleComponent) {
            check(path, component)
            component.conditions.forEachIndexed { index, child ->
                walk("$path.conditions[$index]", child)
            }
            component.children.forEachIndexed { index, child ->
                walk("$path.children[$index]", child)
            }
            component.branches.forEachIndexed { index, branch ->
                branch.conditions.forEachIndexed { cIndex, child ->
                    walk("$path.branches[$index].conditions[$cIndex]", child)
                }
                branch.children.forEachIndexed { cIndex, child ->
                    walk("$path.branches[$index].children[$cIndex]", child)
                }
            }
        }

        rule.triggers.forEachIndexed { index, component -> walk("triggers[$index]", component) }
        rule.conditions.forEachIndexed { index, component -> walk("conditions[$index]", component) }
        rule.actions.forEachIndexed { index, component -> walk("actions[$index]", component) }
    }

    /**
     * Narrow import/save gate: reject configurations the runtime cannot execute. Unlike
     * [validateDocument], this does not enforce required parameters, so old documents with
     * intentionally missing values can still be inspected and edited; unknown component types and
     * unsupported match modes are rejected because they would silently do nothing.
     */
    fun validateSupport(
        document: RuleDocument,
        registry: ComponentRegistry? = null,
    ): List<ValidationIssue> = buildList {
        document.rules.forEachIndexed { index, rule ->
            validateMatch("rules[$index].triggerMatch", rule.triggerMatch, rule.triggers.size, condition = false, addIssue = ::add)
            validateMatch("rules[$index].conditionMatch", rule.conditionMatch, rule.conditions.size, condition = true, addIssue = ::add)

            fun walkComponent(path: String, component: RuleComponent, expectedKind: ComponentKind) {
                if (component.type != "legacy.unknown") {
                    val meta = registry?.find(component.type)
                    if (registry != null && meta == null) {
                        add(ValidationIssue("$path.type", "未注册的组件 typeId：${component.type}"))
                    } else if (meta != null && meta.kind != expectedKind) {
                        add(ValidationIssue("$path.type", "组件类型与所在列表不匹配"))
                    }
                }
                component.conditions.forEachIndexed { childIndex, child ->
                    walkComponent("$path.conditions[$childIndex]", child, ComponentKind.CONDITION)
                }
                component.children.forEachIndexed { childIndex, child ->
                    walkComponent("$path.children[$childIndex]", child, ComponentKind.ACTION)
                }
                component.branches.forEachIndexed { branchIndex, branch ->
                    branch.conditions.forEachIndexed { childIndex, child ->
                        walkComponent("$path.branches[$branchIndex].conditions[$childIndex]", child, ComponentKind.CONDITION)
                    }
                    branch.children.forEachIndexed { childIndex, child ->
                        walkComponent("$path.branches[$branchIndex].children[$childIndex]", child, ComponentKind.ACTION)
                    }
                }
            }

            rule.triggers.forEachIndexed { i, component ->
                walkComponent("rules[$index].triggers[$i]", component, ComponentKind.TRIGGER)
            }
            rule.conditions.forEachIndexed { i, component ->
                walkComponent("rules[$index].conditions[$i]", component, ComponentKind.CONDITION)
            }
            rule.actions.forEachIndexed { i, component ->
                walkComponent("rules[$index].actions[$i]", component, ComponentKind.ACTION)
            }
        }
    }

    private fun validateMatch(
        path: String,
        match: MatchSpec,
        count: Int,
        condition: Boolean,
        addIssue: (ValidationIssue) -> Unit,
    ) {
        if (match.windowSeconds < 0) addIssue(ValidationIssue("$path.windowSeconds", "有效窗口不能小于零"))
        when {
            match.mode == MatchMode.CUSTOM -> addIssue(ValidationIssue(path, "自定义匹配尚未实现，请选择任一/全部"))
            match.atLeast != null -> addIssue(ValidationIssue("$path.atLeast", "自定义命中数尚未实现"))
            match.tree != null -> addIssue(ValidationIssue("$path.tree", "自定义匹配树尚未实现"))
            !condition && match.mode == MatchMode.NONE ->
                addIssue(ValidationIssue(path, "触发器不支持“全部不满足”"))
        }
        if (match.atLeast != null && (match.atLeast !in 1..count)) {
            addIssue(ValidationIssue("$path.atLeast", "至少命中数量超出组件数"))
        }
    }

    private fun validateComponent(
        path: String,
        component: RuleComponent,
        expectedKind: ComponentKind,
        registry: ComponentRegistry?,
        addIssue: (ValidationIssue) -> Unit,
    ) {
        if (component.type.isBlank()) addIssue(ValidationIssue("$path.type", "组件 typeId 不能为空"))
        if (component.type == "legacy.unknown") return
        val meta = registry?.find(component.type)
        if (registry != null && meta == null) {
            addIssue(ValidationIssue("$path.type", "未注册的组件 typeId"))
            return
        }
        meta ?: return
        if (meta.kind != expectedKind) addIssue(ValidationIssue("$path.type", "组件类型与所在列表不匹配"))
        meta.params.filter { it.required }.forEach { param ->
            if (component.params[param.key] == null || component.params[param.key] == JsonNull) addIssue(ValidationIssue("$path.params.${param.key}", "缺少必填参数"))
        }
    }
}

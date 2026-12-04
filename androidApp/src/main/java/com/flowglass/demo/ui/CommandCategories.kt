package com.flowglass.demo.ui

import com.flowglass.engine.CommandCategory
import com.flowglass.engine.RuleUiMetadata
import java.util.UUID

/** A detached, UI-only operation. The writer re-applies it to the latest snapshot before commit. */
internal sealed interface CategoryEdit {
    data class Add(val category: CommandCategory) : CategoryEdit
    data class Assign(val commandId: Long, val categoryId: String?) : CategoryEdit
}

internal fun categoryNameProblem(name: String, auto: Boolean, categories: List<CommandCategory>): String? {
    val clean = name.trim()
    return when {
        clean.isBlank() -> "分类名称不能为空"
        clean.codePointCount(0, clean.length) > 64 -> "分类名称最多64个字符"
        categories.any { it.auto == auto && it.name.equals(clean, ignoreCase = true) } -> "已有同名分类，请换一个名称"
        else -> null
    }
}

internal fun newCategory(auto: Boolean, name: String) = CommandCategory(UUID.randomUUID().toString(), name.trim(), auto)
internal fun AppState.categories(auto: Boolean) = engineUi.categories.filter { it.auto == auto }

internal fun CategoryEdit.applyTo(before: PersistedAppState): PersistedAppState {
    var ui = before.engineUi
    var autos = before.autoCmds
    var taps = before.oneTaps
    when (this) {
        is CategoryEdit.Add -> {
            require(category.id.matches(Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}"))) { "分类标识无效" }
            require(ui.categories.none { it.id == category.id }) { "分类标识重复" }
            categoryNameProblem(category.name, category.auto, ui.categories)?.let { throw IllegalArgumentException(it) }
            ui = ui.copy(categories = ui.categories + category.copy(name = category.name.trim()))
        }
        is CategoryEdit.Assign -> {
            val command = (autos + taps).firstOrNull { it.id == commandId } ?: error("指令已不存在")
            require(categoryId == null || ui.categories.any { it.id == categoryId && it.auto == command.auto }) { "分类不属于当前页面" }
            fun assign(values: List<Cmd>) = values.map { if (it.id == commandId) it.copy(userCategoryId = categoryId) else it }
            autos = assign(autos); taps = assign(taps)
            ui = ui.copy(presentation = ui.presentation.mapValues { (_, p) -> if (p.legacyId == commandId) p.copy(userCategoryId = categoryId) else p })
        }
    }
    return PersistedAppState(autos, taps, before.logs, before.running, before.mode, before.engineRules, ui, before.engineGlobals, before.engineGlobalMeta)
}

/** Only called after an exact writer receipt and an unchanged base snapshot. No restore side effects. */
internal fun AppState.publishCategoryEdit(edit: CategoryEdit) {
    when (edit) {
        is CategoryEdit.Add -> engineUi = engineUi.copy(categories = engineUi.categories + edit.category.copy(name = edit.category.name.trim()))
        is CategoryEdit.Assign -> {
            for (list in arrayOf(autoCmds, oneTaps)) {
                val index = list.indexOfFirst { it.id == edit.commandId }
                if (index >= 0) list[index] = list[index].copy(userCategoryId = edit.categoryId)
            }
            engineUi = engineUi.copy(presentation = engineUi.presentation.mapValues { (_, p) ->
                if (p.legacyId == edit.commandId) p.copy(userCategoryId = edit.categoryId) else p
            })
        }
    }
}


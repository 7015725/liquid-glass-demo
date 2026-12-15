package com.flowglass.demo.ui

/**
 * The parameter page edits a private copy. Nothing in the command changes until [AppState.saveComponentDraft]
 * runs, so backing out of a new component leaves the task list untouched.
 */
data class ComponentDraft(
    val cmdId: Long,
    val section: CommandSection,
    val item: CommandItem,
    val original: CommandItem?,
    val parentId: Long? = null,
    val branch: Int? = null,
    val category: Int? = null,
    val insertAfterId: Long? = null,
    /** Optional custom save callback for sub-editors (Quit / Hooks) instead of mutating the main command tree. */
    val customCommit: ((CommandItem) -> Unit)? = null,
) {
    val isNew: Boolean get() = original == null
    val dirty: Boolean
        get() = item.parameter != original?.parameter ||
            item.outputs != original?.outputs ||
            item.enabled != original?.enabled ||
            item.invert != original?.invert ||
            item.onError != original?.onError ||
            item.note != original?.note
}

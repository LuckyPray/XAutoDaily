package me.teble.xposed.autodaily.ui.dialog

internal data class SelectionTarget(
    val id: String,
    val title: String,
    val keywords: String = title,
    val description: String = id
)

internal fun parseSelectedIds(value: String): List<String> =
    value.split(",").map { it.trim() }.filter { it.isNotEmpty() }.distinct()

internal fun includeSavedSelectionTargets(
    targets: List<SelectionTarget>,
    savedIds: List<String>
): List<SelectionTarget> = buildList {
    val knownIds = HashSet<String>()
    for (target in targets) {
        if (knownIds.add(target.id)) add(target)
    }
    for (id in savedIds) {
        if (knownIds.add(id)) add(SelectionTarget(id, id, description = "未在当前列表中找到"))
    }
}

/** 名单和首次展示的顺序一起准备好，打开面板时直接使用。 */
internal class LoadedSelectionTargets(val targets: List<SelectionTarget>, val initialSelection: List<String>) {
    val initialIds = initialSelection.toSet()
    private val initialOrder = selectedTargetsFirst(targets, initialIds)

    fun ordered(selectedIds: Set<String>): List<SelectionTarget> =
        if (selectedIds == initialIds) initialOrder else selectedTargetsFirst(targets, selectedIds)
}

internal fun filterSelectionTargets(
    targets: List<SelectionTarget>,
    query: String
): List<SelectionTarget> {
    val keyword = query.trim()
    if (keyword.isEmpty()) return targets
    return targets.filter {
        it.id.contains(keyword, ignoreCase = true) ||
            it.title.contains(keyword, ignoreCase = true) ||
            it.keywords.contains(keyword, ignoreCase = true)
    }
}

/** 将已勾选项排在前面，各组内沿用原列表顺序。 */
internal fun selectedTargetsFirst(
    targets: List<SelectionTarget>,
    selectedIds: Set<String>
): List<SelectionTarget> {
    if (selectedIds.isEmpty()) return targets
    val (selected, unselected) = targets.partition { it.id in selectedIds }
    return selected + unselected
}

/** Bulk actions affect the visible results, preserving IDs outside the current search. */
internal fun updateTargetSelection(
    selected: List<String>,
    visibleIds: List<String>,
    invert: Boolean
): List<String> = selected.toMutableSet().apply {
    visibleIds.distinct().forEach { id ->
        if (invert && id in this) remove(id) else add(id)
    }
}.toList()

internal const val TASK_ENV_SELECTION_RESULT = "taskEnvSelection"

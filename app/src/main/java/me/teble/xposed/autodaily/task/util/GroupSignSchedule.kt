package me.teble.xposed.autodaily.task.util

import me.teble.xposed.autodaily.shizuku.WakeProtocol
import me.teble.xposed.autodaily.task.model.Task
import me.teble.xposed.autodaily.task.model.TaskEnv

internal const val GROUP_SIGN_IN_URL_PREFIX = "xa://GroupSignInManager/signIn"
internal const val SECOND_ENV_NAME = "second"

internal fun Task.isPreciseGroupSignTask(): Boolean =
    isCronTask && reqUrl.startsWith(GROUP_SIGN_IN_URL_PREFIX)

internal fun editableEnvsFor(task: Task): List<TaskEnv> {
    val editable = task.envs.orEmpty().filter { it.isEditable }
    if (!task.isPreciseGroupSignTask() || editable.any { it.name == SECOND_ENV_NAME }) {
        return editable
    }
    return editable + TaskEnv(
        name = SECOND_ENV_NAME,
        type = "num",
        limit = 59,
        default = "0",
        desc = "执行秒数（0-59，默认 0）",
    )
}

internal fun parseCronSecond(raw: String?): Int =
    raw?.trim()?.toIntOrNull()?.coerceIn(0, 59) ?: 0

internal fun applySecondToCron(cron: String, second: Int): String {
    val normalizedSecond = second.coerceIn(0, 59).toString()
    val parts = cron.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
    return when (parts.size) {
        5 -> "$normalizedSecond ${parts.joinToString(" ")}"
        6, 7 -> {
            val updated = parts.toMutableList()
            updated[0] = normalizedSecond
            updated.joinToString(" ")
        }
        else -> cron.trim()
    }
}

internal data class PreciseScheduleDiff(
    val removed: List<String>,
    val added: Map<String, String>,
    val updated: Map<String, String>,
)

internal fun diffPreciseSchedules(
    current: Map<String, String>,
    desired: Map<String, String>,
): PreciseScheduleDiff {
    val removed = current.keys.filter { it !in desired }
    val added = linkedMapOf<String, String>()
    val updated = linkedMapOf<String, String>()
    desired.forEach { (scheduleId, cron) ->
        val existing = current[scheduleId]
        when {
            existing == null -> added[scheduleId] = cron
            existing != cron -> updated[scheduleId] = cron
        }
    }
    return PreciseScheduleDiff(removed = removed, added = added, updated = updated)
}

internal fun computeTaskCheckAt(
    due: Boolean,
    blocked: Boolean,
    precise: Boolean,
    dueAt: Long,
    now: Long,
): Long {
    if (precise && !due && !blocked) {
        return maxOf(dueAt, now + 1_000)
    }
    return WakeProtocol.nextCronCheck(dueAt, now)
}

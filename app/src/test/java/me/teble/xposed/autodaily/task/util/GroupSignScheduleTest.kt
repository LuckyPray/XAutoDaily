package me.teble.xposed.autodaily.task.util

import kotlinx.collections.immutable.persistentListOf
import me.teble.xposed.autodaily.shizuku.WakeProtocol
import me.teble.xposed.autodaily.task.cron.pattent.CronPattern
import me.teble.xposed.autodaily.task.cron.pattent.CronPatternUtil
import me.teble.xposed.autodaily.task.model.Task
import me.teble.xposed.autodaily.task.model.TaskCallback
import me.teble.xposed.autodaily.task.model.TaskEnv
import me.teble.xposed.autodaily.ui.scene.TaskTimeSelection
import me.teble.xposed.autodaily.ui.scene.taskEnvValueError
import me.teble.xposed.autodaily.ui.scene.taskTime
import me.teble.xposed.autodaily.utils.TaskScheduleEvents
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

class GroupSignScheduleTest {

    private fun sampleTask(
        cron: String? = "0 \${minute} \${hour} * * *",
        reqUrl: String = "$GROUP_SIGN_IN_URL_PREFIX?uin=123456",
        envs: List<TaskEnv> = listOf(
            TaskEnv("hour", "num", 23, "8", "时"),
            TaskEnv("minute", "num", 59, "0", "分"),
        ),
    ) = Task(
        id = "group_sign_in",
        desc = "群打卡",
        cron = cron,
        relay = null,
        rear = null,
        envs = persistentListOf<TaskEnv>().builder().apply { addAll(envs) }.build(),
        conditions = null,
        repeat = "1",
        delay = 0,
        reqUrl = reqUrl,
        reqMethod = "",
        reqHeaders = null,
        reqData = null,
        domain = null,
        callback = TaskCallback(null, null, null, null, null, null),
    )

    @Test
    fun `identifies only cron group sign-in tasks as precise`() {
        assertTrue(sampleTask().isPreciseGroupSignTask())
        assertFalse(sampleTask(cron = "basic").isPreciseGroupSignTask())
        assertFalse(sampleTask(cron = null).isPreciseGroupSignTask())
        assertFalse(sampleTask(reqUrl = "xa://FavoriteManager/favorite").isPreciseGroupSignTask())
    }

    @Test
    fun `editableEnvsFor appends second env once only for group sign-in tasks`() {
        val groupTask = sampleTask()
        val withSecond = editableEnvsFor(groupTask)
        assertEquals(listOf("hour", "minute", SECOND_ENV_NAME), withSecond.map { it.name })
        val secondEnv = withSecond.last()
        assertEquals("num", secondEnv.type)
        assertEquals(59, secondEnv.limit)
        assertEquals("0", secondEnv.default)

        val explicitSecond = sampleTask(
            envs = listOf(
                TaskEnv("hour", "num", 23, "8", "时"),
                TaskEnv("minute", "num", 59, "0", "分"),
                TaskEnv(SECOND_ENV_NAME, "num", 59, "5", "秒"),
            )
        )
        assertEquals(listOf("hour", "minute", SECOND_ENV_NAME), editableEnvsFor(explicitSecond).map { it.name })

        val otherTask = sampleTask(reqUrl = "xa://FavoriteManager/favorite")
        assertEquals(listOf("hour", "minute"), editableEnvsFor(otherTask).map { it.name })
    }

    @Test
    fun `applySecondToCron supports 5, 6, 7 field crons and schedules exact second`() {
        assertEquals("15 5 8 * * *", applySecondToCron("5 8 * * *", 15))
        assertEquals("15 5 8 * * ?", applySecondToCron("0 5 8 * * ?", 15))
        assertEquals("59 5 8 * * ? *", applySecondToCron("0 5 8 * * ? *", 99))
        assertEquals("0 5 8 * * *", applySecondToCron("0 5 8 * * *", -3))

        val tz = TimeZone.getTimeZone("GMT+8")
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA).apply { timeZone = tz }
        val start = fmt.parse("2026-12-17 08:04:00")!!
        val next = CronPatternUtil.nextDateAfter(
            tz,
            CronPattern(applySecondToCron("0 5 8 * * *", 15)),
            start,
            true,
        )!!
        assertEquals("2026-12-17 08:05:15", fmt.format(next))
    }

    @Test
    fun `taskEnvValueError and taskTime validate and expose second selection`() {
        val envs = editableEnvsFor(sampleTask())
        val secondEnv = envs.last()
        assertNull(taskEnvValueError(secondEnv, "0"))
        assertNull(taskEnvValueError(secondEnv, "59"))
        assertFalse(taskEnvValueError(secondEnv, "60").isNullOrEmpty())
        assertFalse(taskEnvValueError(secondEnv, "-1").isNullOrEmpty())
        assertFalse(taskEnvValueError(secondEnv, "abc").isNullOrEmpty())

        assertEquals(
            TaskTimeSelection(hour = 8, minute = 5, second = 15),
            taskTime(envs, mapOf("hour" to "8", "minute" to "5", "second" to "15"), mapOf("hour" to "0", "minute" to "0", "second" to "0")),
        )
        assertNull(
            taskTime(envs, mapOf("hour" to "8", "minute" to "5", "second" to "60"), mapOf("hour" to "0", "minute" to "0", "second" to "0")),
        )

        val nonGroupEnvs = editableEnvsFor(sampleTask(reqUrl = "xa://FavoriteManager/favorite"))
        assertEquals(
            TaskTimeSelection(hour = 8, minute = 5, second = null),
            taskTime(nonGroupEnvs, mapOf("hour" to "8", "minute" to "5"), mapOf("hour" to "0", "minute" to "0")),
        )
    }

    @Test
    fun `computeTaskCheckAt preserves exact timestamp only for active precise tasks`() {
        val tz = TimeZone.getTimeZone("GMT+8")
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA).apply { timeZone = tz }
        val now = fmt.parse("2026-12-17 08:00:00")!!.time
        val dueAt = fmt.parse("2026-12-17 08:05:15")!!.time
        val roundedTenMin = WakeProtocol.nextCronCheck(dueAt, now)

        assertEquals(
            dueAt,
            computeTaskCheckAt(due = false, blocked = false, precise = true, dueAt = dueAt, now = now),
        )
        assertEquals(
            roundedTenMin,
            computeTaskCheckAt(due = false, blocked = false, precise = false, dueAt = dueAt, now = now),
        )
        assertEquals(
            roundedTenMin,
            computeTaskCheckAt(due = true, blocked = false, precise = true, dueAt = dueAt, now = now),
        )
        assertEquals(
            roundedTenMin,
            computeTaskCheckAt(due = false, blocked = true, precise = true, dueAt = dueAt, now = now),
        )
    }

    @Test
    fun `diffPreciseSchedules reports only added updated and removed schedules`() {
        val current = linkedMapOf(
            "precise_group_sign_g#keep" to "0 0 0 * * *",
            "precise_group_sign_g#update" to "5 0 8 * * *",
            "precise_group_sign_g#remove" to "10 30 9 * * *",
        )
        val desired = linkedMapOf(
            "precise_group_sign_g#keep" to "0 0 0 * * *",
            "precise_group_sign_g#update" to "15 0 8 * * *",
            "precise_group_sign_g#add" to "20 5 12 * * *",
        )
        val diff = diffPreciseSchedules(current, desired)
        assertEquals(listOf("precise_group_sign_g#remove"), diff.removed)
        assertEquals(mapOf("precise_group_sign_g#update" to "15 0 8 * * *"), diff.updated)
        assertEquals(mapOf("precise_group_sign_g#add" to "20 5 12 * * *"), diff.added)

        val unchanged = diffPreciseSchedules(desired, desired)
        assertTrue(unchanged.removed.isEmpty())
        assertTrue(unchanged.updated.isEmpty())
        assertTrue(unchanged.added.isEmpty())
    }

    @Test
    fun `TaskScheduleEvents notifies all registered listeners cleanly`() {
        var first = 0
        var second = 0
        val l1: () -> Unit = { first++ }
        val l2: () -> Unit = { second++ }
        TaskScheduleEvents.addListener(l1)
        TaskScheduleEvents.addListener(l1)
        TaskScheduleEvents.addListener(l2)
        try {
            TaskScheduleEvents.changed()
            assertEquals(1, first)
            assertEquals(1, second)

            TaskScheduleEvents.removeListener(l1)
            TaskScheduleEvents.changed()
            assertEquals(1, first)
            assertEquals(2, second)
        } finally {
            TaskScheduleEvents.removeListener(l1)
            TaskScheduleEvents.removeListener(l2)
        }
    }
}

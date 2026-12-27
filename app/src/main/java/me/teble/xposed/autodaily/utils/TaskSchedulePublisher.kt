package me.teble.xposed.autodaily.utils

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import me.teble.xposed.autodaily.hook.utils.HostAccountSession
import me.teble.xposed.autodaily.hook.utils.QApplicationUtil
import me.teble.xposed.autodaily.shizuku.HostDaemonClient
import me.teble.xposed.autodaily.shizuku.WakeProtocol
import me.teble.xposed.autodaily.task.util.ConfigUtil
import me.teble.xposed.autodaily.ui.ConfUnit
import me.teble.xposed.autodaily.ui.enable
import me.teble.xposed.autodaily.ui.errInfo
import java.text.SimpleDateFormat
import java.time.Duration
import java.time.ZoneId
import java.util.Locale
import java.util.concurrent.CancellationException
import java.util.concurrent.CopyOnWriteArrayList
import me.teble.xposed.autodaily.task.util.computeTaskCheckAt
import me.teble.xposed.autodaily.task.util.isPreciseGroupSignTask

/**
 * 提供轻量的计划变更通知；配置设置方法也会在不含宿主类的模块应用进程中调用。
 */
object TaskScheduleEvents {
    private val listeners = CopyOnWriteArrayList<() -> Unit>()

    fun addListener(listener: () -> Unit) {
        listeners.addIfAbsent(listener)
    }

    fun removeListener(listener: () -> Unit) {
        listeners.remove(listener)
    }

    fun changed() {
        listeners.forEach { it.invoke() }
    }
}

object TaskSchedulePublisher {
    private data class RetrySnapshot(
        val account: HostAccountSession?,
        val taskIds: Set<String>,
        val notBefore: Long,
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val stateLock = Any()
    private val publishLock = Any()
    private val publication = SchedulePublication(HostDaemonClient::publish)
    private var job: Job? = null
    private var installed = false
    private var calculating = false
    private var dirty = false
    private var retryAccount: HostAccountSession? = null
    private var retryTaskIds: Set<String> = emptySet()
    private var retryNotBefore = 0L
    private var publishFailures = 0

    fun install() {
        val newlyInstalled = synchronized(stateLock) {
            if (installed) false else {
                installed = true
                true
            }
        }
        if (!newlyInstalled) return
        TaskScheduleEvents.addListener(::changed)
        scope.launch { QApplicationUtil.sessions.collect { changed() } }
    }

    fun changed() {
        synchronized(stateLock) {
            publishFailures = 0
            schedulePublishLocked(750L)
        }
    }

    private fun schedulePublishLocked(delayMs: Long) {
        if (!installed || !HostDaemonClient.isConnected) return
        if (calculating || TaskExecutor.isRunning) {
            dirty = true
            return
        }
        job?.cancel()
        job = scope.launch {
            delay(delayMs)
            if (!isActive) return@launch
            publish(coroutineContext[Job])
        }
    }

    fun connectionChanged() {
        publication.invalidate()
    }

    /**
     * 异步发布本批任务结束后的计划，守护响应缓慢时不占用签到的执行状态。
     */
    internal fun afterRun(owner: HostAccountSession, attemptedTaskIds: Set<String>): Job =
        scope.launch {
            val isOwnerCurrent = owner.isCurrent()
            val shouldPublish = synchronized(stateLock) {
                if (!installed) return@synchronized false
                job?.cancel()
                job = null
                publishFailures = 0
                if (isOwnerCurrent && attemptedTaskIds.isNotEmpty()) {
                    retryAccount = owner
                    retryTaskIds = attemptedTaskIds
                    retryNotBefore = System.currentTimeMillis() + WakeProtocol.RETRY_MS
                } else {
                    retryAccount = null
                    retryTaskIds = emptySet()
                    retryNotBefore = 0L
                }
                true
            }
            if (shouldPublish) publish()
        }

    private fun publish(expectedJob: Job? = null) {
        // 仅在后台 IO 线程上通过 publishLock 串行执行 Cron 计算与 Binder IPC，
        // 绝不持有 stateLock，避免主线程触发 changed() 时被间接阻塞。
        synchronized(publishLock) {
            val snapshot = synchronized(stateLock) {
                if (expectedJob != null) {
                    if (job !== expectedJob) return
                    job = null
                } else {
                    job?.cancel()
                    job = null
                }
                if (!installed || !HostDaemonClient.isConnected) return
                if (TaskExecutor.isRunning) {
                    dirty = true
                    return
                }
                calculating = true
                dirty = false
                RetrySnapshot(retryAccount, retryTaskIds, retryNotBefore)
            }
            var failed = false
            var shouldClearRetry = false
            try {
                val account = QApplicationUtil.refreshAccount()
                val activeRetryIds: Set<String>
                val activeRetryNotBefore: Long
                if (snapshot.account !== account) {
                    shouldClearRetry = true
                    activeRetryIds = emptySet()
                    activeRetryNotBefore = 0L
                } else {
                    activeRetryIds = snapshot.taskIds
                    activeRetryNotBefore = snapshot.notBefore
                }
                val cronCheck = account?.let {
                    QApplicationUtil.withAccount(it) { nextCronCheck(activeRetryIds, activeRetryNotBefore) }
                } ?: 0L
                if (publication.publish(account?.uin ?: 0L, cronCheck)) {
                    if (cronCheck == 0L) LogUtil.i("已取消宿主预唤醒计划")
                    else LogUtil.i("发布宿主下次 Cron 检查时间: $cronCheck")
                }
                synchronized(stateLock) { publishFailures = 0 }
            } catch (_: CancellationException) {
                synchronized(stateLock) { dirty = true }
            } catch (e: Exception) {
                failed = true
                LogUtil.e(e, "发布任务时间失败")
            } finally {
                synchronized(stateLock) {
                    if (shouldClearRetry && retryAccount === snapshot.account) {
                        retryAccount = null
                        retryTaskIds = emptySet()
                        retryNotBefore = 0L
                    }
                    calculating = false
                    if (dirty) {
                        dirty = false
                        schedulePublishLocked(750L)
                    } else if (failed) {
                        publishFailures++
                        if (publishFailures <= 3) {
                            schedulePublishLocked(publishFailures * 5_000L)
                        }
                    }
                }
            }
        }
    }

    private fun nextCronCheck(activeRetryIds: Set<String>, activeRetryNotBefore: Long): Long {
        if (!ConfUnit.globalEnable) return 0L
        val now = System.currentTimeMillis()
        val taskNow = TimeUtil.getCNDate()
        val format = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA)
        val taskClock = taskNow.toInstant().atZone(ZoneId.systemDefault())
        val day = taskClock.toLocalDate()
        val nextDay = day.plusDays(1).atStartOfDay(taskClock.zone)
        val nextDayAt = now + Duration.between(taskClock, nextDay).toMillis()
        return ConfigUtil.loadSaveConf().taskGroups.flatMap { it.tasks }.filter { it.enable }
            .mapNotNull { task ->
                runCatching {
                    val peek = ConfigUtil.peekTaskSchedule(task) ?: return@runCatching null
                    // 按任务引擎的时间计算执行间隔，再换算为设备上的闹钟时间。
                    val blocked = task.errInfo.isBlockedOn(day.toString())
                    val earliest = if (blocked) nextDayAt else now + 1_000
                    val dueAt = if (peek.due) {
                        if (task.id in activeRetryIds) maxOf(earliest, activeRetryNotBefore) else earliest
                    } else {
                        maxOf(earliest, now + (format.parse(peek.nextShouldExecTime)!!.time - taskNow.time))
                    }
                    computeTaskCheckAt(
                        due = peek.due,
                        blocked = blocked,
                        precise = task.isPreciseGroupSignTask(),
                        dueAt = dueAt,
                        now = now,
                    )
                }.onFailure { LogUtil.e(it, "计算任务 ${task.id} 下次唤醒失败") }.getOrNull()
            }.minOrNull() ?: 0L
    }
}

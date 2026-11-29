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
import me.teble.xposed.autodaily.ui.nextShouldExecTime
import java.text.SimpleDateFormat
import java.time.Duration
import java.time.ZoneId
import java.util.Locale
import java.util.concurrent.CancellationException

/**
 * 提供轻量的计划变更通知；配置设置方法也会在不含宿主类的模块应用进程中调用。
 */
object TaskScheduleEvents {
    @Volatile
    var listener: (() -> Unit)? = null
    fun changed() { listener?.invoke() }
}

object TaskSchedulePublisher {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val publication = SchedulePublication(HostDaemonClient::publish)
    private var job: Job? = null
    @Volatile
    private var installed = false
    @Volatile
    private var calculating = false
    @Volatile
    private var dirty = false
    private var retryAccount: HostAccountSession? = null
    private var retryNotBefore = 0L

    @Synchronized
    fun install() {
        if (installed) return
        installed = true
        TaskScheduleEvents.listener = ::changed
        scope.launch { QApplicationUtil.sessions.collect { changed() } }
    }
    @Synchronized
    fun changed() {
        if (!installed || !HostDaemonClient.isConnected) return
        if (calculating || TaskExecutor.isRunning) { dirty = true; return }
        job?.cancel()
        job = scope.launch {
            delay(750)
            synchronized(this@TaskSchedulePublisher) {
                if (!isActive) return@synchronized
                if (TaskExecutor.isRunning) dirty = true else publish()
            }
        }
    }
    fun connectionChanged() {
        publication.invalidate()
    }
    /**
     * 异步发布本批任务结束后的计划，守护响应缓慢时不占用签到的执行状态。
     *
     * @return 本次计划发布作业，调用方可在有限等待后释放任务保护
     */
    internal fun afterRun(owner: HostAccountSession): Job = scope.launch { publishAfterRun(owner) }

    @Synchronized
    private fun publishAfterRun(owner: HostAccountSession) {
        if (!installed) return
        job?.cancel()
        job = null
        if (owner.isCurrent()) {
            retryAccount = owner
            retryNotBefore = System.currentTimeMillis() + WakeProtocol.RETRY_MS
        }
        publish()
    }
    @Synchronized
    private fun publish() {
        if (!HostDaemonClient.isConnected) {
            return
        }
        calculating = true
        dirty = false
        try {
            val account = QApplicationUtil.refreshAccount()
            if (retryAccount !== account) {
                retryAccount = null
                retryNotBefore = 0L
            }
            val cronCheck = account?.let { QApplicationUtil.withAccount(it) { nextCronCheck() } } ?: 0L
            if (publication.publish(account?.uin ?: 0L, cronCheck)) {
                if (cronCheck == 0L) LogUtil.i("已取消宿主预唤醒计划")
                else LogUtil.i("发布宿主下次 Cron 检查时间: $cronCheck")
            }
        } catch (_: CancellationException) {
            dirty = true
        } catch (e: Exception) { LogUtil.e(e, "发布任务时间失败") }
        finally {
            calculating = false
            if (dirty) { dirty = false; changed() }
        }
    }

    private fun nextCronCheck(): Long {
        if (!ConfUnit.globalEnable) return 0L
        val now = System.currentTimeMillis()
        val taskNow = TimeUtil.getCNDate()
        val format = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA)
        val taskClock = taskNow.toInstant().atZone(ZoneId.systemDefault())
        val day = taskClock.toLocalDate()
        val nextDay = day.plusDays(1).atStartOfDay(taskClock.zone)
        val nextDayAt = now + Duration.between(taskClock, nextDay).toMillis()
        val next = ConfigUtil.loadSaveConf().taskGroups.flatMap { it.tasks }.filter { it.enable }
            .mapNotNull { task ->
                runCatching {
                    val due = ConfigUtil.checkExecuteTask(task)
                    // 按任务引擎的时间计算执行间隔，再换算为设备上的闹钟时间。
                    val earliest = if (task.errInfo.isBlockedOn(day.toString())) nextDayAt else now + 1_000
                    if (due) maxOf(earliest, retryNotBefore)
                    else task.nextShouldExecTime?.let { maxOf(earliest, now + (format.parse(it)!!.time - taskNow.time)) }
                }.onFailure { LogUtil.e(it, "计算任务 ${task.id} 下次唤醒失败") }.getOrNull()
            }.minOrNull() ?: return 0L
        return WakeProtocol.nextCronCheck(next, now)
    }
}

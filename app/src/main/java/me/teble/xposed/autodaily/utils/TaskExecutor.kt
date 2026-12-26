package me.teble.xposed.autodaily.utils

import android.os.Handler
import android.os.HandlerThread
import android.os.Message
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import me.teble.xposed.autodaily.hook.base.moduleLoadInit
import me.teble.xposed.autodaily.hook.function.proxy.FunctionPool
import me.teble.xposed.autodaily.hook.notification.XANotification
import me.teble.xposed.autodaily.hook.utils.HostAccountSession
import me.teble.xposed.autodaily.hook.utils.QApplicationUtil
import me.teble.xposed.autodaily.hook.utils.ToastUtil
import me.teble.xposed.autodaily.shizuku.HostDaemonClient
import me.teble.xposed.autodaily.shizuku.WakeProtocol
import me.teble.xposed.autodaily.task.cron.CronUtil
import me.teble.xposed.autodaily.task.cron.pattent.CronPattern
import me.teble.xposed.autodaily.task.filter.GroupTaskFilterChain
import me.teble.xposed.autodaily.task.model.TaskGroup
import me.teble.xposed.autodaily.task.model.TaskProperties
import me.teble.xposed.autodaily.task.util.ConfigUtil
import me.teble.xposed.autodaily.task.util.TaskUtil
import me.teble.xposed.autodaily.task.util.diffPreciseSchedules
import me.teble.xposed.autodaily.task.util.formatDate
import me.teble.xposed.autodaily.task.util.isPreciseGroupSignTask
import me.teble.xposed.autodaily.ui.ConfUnit
import me.teble.xposed.autodaily.ui.enable
import me.teble.xposed.autodaily.ui.errInfo
import java.time.LocalDateTime
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.CancellationException
import java.util.concurrent.CompletableFuture.runAsync
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

object TaskExecutor {

    const val CORE_SERVICE_FLAG = "XAutoDaily:core_service_flag"
    const val CORE_SERVICE_TOAST_FLAG = "XAutoDaily:core_service_toast_flag"

    private val lock = ReentrantLock()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    const val EXEC_TASK = 1
    const val AUTO_EXEC = 2
    const val START_CRON = 3
    const val PRECISE_GROUP_SIGN_EXEC = 4
    private const val PRECISE_GROUP_SIGN_PREFIX = "precise_group_sign_"
    private val handlerThread by lazy {
        HandlerThread("CoreServiceHookThread").apply { start() }
    }
    private val runtimeTasks = mutableSetOf<TaskGroup>()
    private val preciseScheduleLock = Any()
    private val preciseGroupSignSchedules = mutableMapOf<String, String>()
    private val scheduleListenerInstalled = AtomicBoolean(false)
    private val groupSignInWarmedUp = AtomicBoolean(false)
    private val groupSignInWarmupRunning = AtomicBoolean(false)

    private data class Trigger(
        val account: HostAccountSession,
        val userExec: Boolean,
        val targetTaskIds: Set<String>? = null,
    )

    private class Run(val trigger: Trigger) {
        val control = TaskRunControl(UUID.randomUUID().toString(), WakeProtocol.MAX_RUN_MS)
    }

    private val runLock = Any()
    @Volatile
    private var active: Run? = null
    private var pending: Trigger? = null
    val isRunning get() = active != null

    val handler = object : Handler(handlerThread.looper) {
        override fun handleMessage(msg: Message) {
            when (msg.what) {
                EXEC_TASK -> requestRun(true, msg.obj as? HostAccountSession)
                AUTO_EXEC -> runTasks(false)
                START_CRON -> startCorn()
                PRECISE_GROUP_SIGN_EXEC -> {
                    val taskId = msg.obj as? String ?: return
                    requestRun(userExec = false, requestedAccount = null, targetTaskIds = setOf(taskId))
                }
            }
        }
    }

    fun runTasks(userExec: Boolean) = requestRun(userExec, null)

    private fun requestRun(
        userExec: Boolean,
        requestedAccount: HostAccountSession?,
        targetTaskIds: Set<String>? = null,
    ) {
        scope.launch(Dispatchers.IO) {
            try {
                withTimeout(WakeProtocol.BOOTSTRAP_MS) { while (!moduleLoadInit) delay(200) }
                val account = QApplicationUtil.refreshAccount()
                if (account == null) {
                    active?.control?.cancelIfAccountChanged()
                    if (userExec) ToastUtil.send("账号尚未登录或仍在初始化")
                    return@launch
                }
                if (requestedAccount != null && requestedAccount !== account) return@launch
                submit(Trigger(account, userExec, targetTaskIds))
            } catch (e: Exception) {
                LogUtil.e(e, "准备签到失败")
                if (userExec) ToastUtil.send("任务停止: ${e.message}", true)
            }
        }
    }

    private fun mergeSameAccountTrigger(existing: Trigger, incoming: Trigger): Trigger {
        val mergedTargetIds =
            if (existing.targetTaskIds == null || incoming.targetTaskIds == null) null
            else existing.targetTaskIds + incoming.targetTaskIds
        return existing.copy(
            userExec = existing.userExec || incoming.userExec,
            targetTaskIds = mergedTargetIds,
        )
    }

    /** 只保留新账号实际收到的一次触发，同一会话的手动请求或跨类型触发通过 pending 合并排队。 */
    private fun submit(trigger: Trigger) {
        var queuedPending = false
        val previous = synchronized(runLock) {
            if (QApplicationUtil.sessions.value !== trigger.account) return
            val run = active
            if (run == null) {
                startLocked(trigger)
                return
            }
            when {
                run.trigger.account !== trigger.account -> {
                    pending =
                        if (pending?.account !== trigger.account) trigger
                        else mergeSameAccountTrigger(pending!!, trigger)
                }
                run.trigger.targetTaskIds == null && trigger.targetTaskIds == null -> Unit
                run.trigger.targetTaskIds != null &&
                    trigger.targetTaskIds != null &&
                    trigger.targetTaskIds.all { it in run.trigger.targetTaskIds } -> Unit
                else -> {
                    pending =
                        if (pending?.account === trigger.account) mergeSameAccountTrigger(pending!!, trigger)
                        else trigger
                    queuedPending = true
                }
            }
            run
        }
        if (previous.trigger.account !== trigger.account) {
            previous.control.cancel(TaskRunControl.ACCOUNT_CHANGED)
            if (trigger.userExec) ToastUtil.send("等待上一账号签到结束后自动开始")
        } else if (queuedPending) {
            val activeLabel = previous.trigger.targetTaskIds?.joinToString(",") ?: "ALL"
            val incomingLabel = trigger.targetTaskIds?.joinToString(",") ?: "ALL"
            LogUtil.i("本账号已有任务执行中(tasks=$activeLabel)，已排队后续触发 tasks=$incomingLabel")
            if (trigger.userExec) ToastUtil.send("等待当前精准打卡结束后自动开始")
        } else if (trigger.userExec) {
            ToastUtil.send("已有任务正在执行")
        } else {
            LogUtil.w("自动检查被跳过：本账号已有任务正在执行")
        }
    }

    /** 调用方持有 runLock，先登记批次再启动工作线程。 */
    private fun startLocked(trigger: Trigger) {
        val run = Run(trigger)
        active = run
        scope.launch(Dispatchers.IO) { executeRun(run) }
    }

    private suspend fun executeRun(run: Run) {
        val (account, userExec, targetTaskIds) = run.trigger
        val control = run.control
        var protection: Job? = null
        val attemptedTaskIds = mutableSetOf<String>()
        try {
            control.withAccount(account) {
                if (!ConfUnit.globalEnable) {
                    if (userExec) ToastUtil.send("未启用总开关，跳过执行")
                    return@withAccount
                }
                executorTask(ConfigUtil.loadSaveConf(), control, attemptedTaskIds, targetTaskIds) {
                    protection = HostDaemonClient.protect(control.id)
                    when {
                        userExec -> ToastUtil.send("开始执行签到")
                        targetTaskIds != null ->
                            LogUtil.i("精准执行 run=${control.id} tasks=${targetTaskIds.joinToString(",")}")
                        else -> LogUtil.i("定时执行 run=${control.id}")
                    }
                }
            }
        } catch (e: Exception) {
            control.cancel(e.message ?: "任务失败")
            if (e is CancellationException) LogUtil.i("本次任务已停止：${e.message}")
            else LogUtil.e(e, "本次任务已停止")
            if (userExec) ToastUtil.send("任务停止: ${e.message}", true)
        } finally {
            var startedNext = false
            try {
                val remaining = control.workers
                if (remaining != null && !remaining.isTerminated) {
                    protection?.cancel()
                    var waited = 0
                    while (!remaining.awaitTermination(1, TimeUnit.SECONDS) && ++waited < 15) {
                        delay(100)
                    }
                    if (!remaining.isTerminated) {
                        LogUtil.w("部分任务工作线程未能在限定时间内结束，强制结束本批运行状态")
                    }
                }
            } finally {
                synchronized(runLock) {
                    active = null
                    val next = pending
                    pending = null
                    if (next != null && next.account === QApplicationUtil.sessions.value) {
                        startLocked(next)
                        startedNext = true
                    }
                }
                val currentProtection = protection
                protection = null
                if (!startedNext) {
                    // 必须在清空 active 并完成批次交接后再触发 afterRun()，否则 publish() 会看到 isRunning == true 而跳过发布。
                    val publication = TaskSchedulePublisher.afterRun(account, attemptedTaskIds.toSet())
                    if (currentProtection != null && QApplicationUtil.sessions.value === account) {
                        scope.launch {
                            try {
                                withTimeoutOrNull(3_000) { publication.join() }
                            } finally {
                                currentProtection.cancel()
                            }
                        }
                    } else {
                        currentProtection?.cancel()
                    }
                } else {
                    currentProtection?.cancel()
                }
            }
        }
    }

    private suspend fun executorTask(
        conf: TaskProperties,
        control: TaskRunControl,
        attemptedTaskIds: MutableSet<String>,
        targetTaskIds: Set<String>?,
        protect: suspend () -> Unit,
    ) {
        val needExecGroups = mutableListOf<TaskGroup>()
        val preciseGroupIds = hashSetOf<String>()
        val dueTasks = mutableListOf<String>()
        var enabledTaskCount = 0
        var blockedTaskCount = 0
        val runningGroups = mutableSetOf<String>()
        val currDateStr = TimeUtil.getCNDate().formatDate()
        lock.withLock {
            for (group in conf.taskGroups) {
                var hasEligibleTask = false
                for (task in group.tasks) {
                    if (targetTaskIds != null && task.id !in targetTaskIds) continue
                    if (!task.enable) continue
                    enabledTaskCount++
                    if (!ConfigUtil.checkExecuteTask(task)) continue
                    val name = "${group.id}/${task.id}"
                    val errors = task.errInfo
                    if (errors.isBlockedOn(currDateStr)) {
                        dueTasks.add("$name(${errors.dateStr} 异常 ${errors.count} 次)")
                        blockedTaskCount++
                    } else {
                        dueTasks.add(name)
                        attemptedTaskIds.add(task.id)
                        if (task.isPreciseGroupSignTask()) {
                            preciseGroupIds.add(group.id)
                        }
                        hasEligibleTask = true
                    }
                }
                if (!hasEligibleTask) continue
                if (group in runtimeTasks) runningGroups.add(group.id) else needExecGroups.add(group)
            }
        }
        needExecGroups.sortBy { it.id !in preciseGroupIds }
        if (needExecGroups.isEmpty()) {
            LogUtil.i(
                "自动检查未找到可执行任务 enabled=$enabledTaskCount due=${dueTasks.size} " +
                    "blocked=$blockedTaskCount runningGroup=${runningGroups.size} " +
                    "dueTasks=${dueTasks.take(20).joinToString(",")}"
            )
            return
        }
        LogUtil.i(
            "自动检查选择任务组 groups=${needExecGroups.joinToString(",") { it.id }} " +
                "dueTasks=${dueTasks.take(20).joinToString(",")}"
        )
        control.check()
        protect()
        val threadPool = control.startWorkers(if (ConfUnit.usedThreadPool) 5 else 1)
        try {
            control.check()
            XANotification.start()
            lock.withLock { runtimeTasks.addAll(needExecGroups) }
            for (taskGroup in needExecGroups) {
                threadPool.execute {
                    try {
                        control.within {
                            GroupTaskFilterChain.build(taskGroup, targetTaskIds)
                                .doFilter(mutableMapOf(), mutableListOf(), mutableMapOf())
                        }
                    } catch (e: Exception) {
                        if (control.cancelled == null) LogUtil.e(e)
                    }
                }
            }
            threadPool.shutdown()
            while (!threadPool.awaitTermination(1, TimeUnit.SECONDS)) control.check()
            control.check()
        } catch (e: RejectedExecutionException) {
            control.check()
            throw e
        } finally {
            control.cancel("本批任务已结束")
            threadPool.awaitTermination(5, TimeUnit.SECONDS)
            lock.withLock { runtimeTasks.removeAll(needExecGroups.toSet()) }
            XANotification.setContent("任务执行已结束", onGoing = false, isTask = true)
            XANotification.stop()
        }
    }

    fun refreshPreciseGroupSignTasks() {
        val scheduler = CronUtil.scheduler
        if (!scheduler.isStarted) {
            return
        }
        val account = QApplicationUtil.sessions.value ?: QApplicationUtil.refreshAccount()
        val schedules = if (account != null) {
            QApplicationUtil.withAccount(account) {
                if (!ConfUnit.globalEnable) {
                    emptyList()
                } else {
                    ConfigUtil.loadSaveConf().taskGroups.flatMap { group ->
                        group.tasks
                            .filter { it.enable && it.isPreciseGroupSignTask() }
                            .mapNotNull { task ->
                                runCatching {
                                    Triple(group.id, task.id, TaskUtil.getRealCron(task))
                                }.onFailure {
                                    LogUtil.e(it, "解析群打卡精准 Cron 失败 -> ${task.id}")
                                }.getOrNull()
                            }
                    }
                }
            }
        } else {
            emptyList()
        }
        val desiredCrons = linkedMapOf<String, String>()
        val taskIdByScheduleId = hashMapOf<String, String>()
        schedules.forEach { (groupId, taskId, cron) ->
            val scheduleId = "$PRECISE_GROUP_SIGN_PREFIX$groupId#$taskId"
            if (scheduleId !in desiredCrons) {
                desiredCrons[scheduleId] = cron
                taskIdByScheduleId[scheduleId] = taskId
            }
        }
        synchronized(preciseScheduleLock) {
            if (!CronUtil.scheduler.isStarted) {
                return
            }
            val diff = diffPreciseSchedules(preciseGroupSignSchedules, desiredCrons)
            if (diff.removed.isEmpty() && diff.added.isEmpty() && diff.updated.isEmpty()) {
                return@synchronized
            }
            diff.removed.forEach { scheduleId ->
                CronUtil.remove(scheduleId)
                preciseGroupSignSchedules.remove(scheduleId)
                LogUtil.i("移除群打卡精准调度 -> $scheduleId")
            }
            diff.updated.forEach { (scheduleId, cron) ->
                val taskId = taskIdByScheduleId.getValue(scheduleId)
                runCatching {
                    val pattern = CronPattern(cron)
                    val updated = CronUtil.scheduler.taskTable.updatePattern(scheduleId, pattern)
                    if (!updated) {
                        CronUtil.remove(scheduleId)
                        CronUtil.schedule(scheduleId, cron) {
                            handler.obtainMessage(PRECISE_GROUP_SIGN_EXEC, taskId).sendToTarget()
                        }
                    }
                    preciseGroupSignSchedules[scheduleId] = cron
                    LogUtil.i("更新群打卡精准调度 -> $taskId, cron=$cron")
                }.onFailure {
                    LogUtil.e(it, "更新群打卡精准 Cron 失败 -> $taskId, cron=$cron")
                }
            }
            diff.added.forEach { (scheduleId, cron) ->
                val taskId = taskIdByScheduleId.getValue(scheduleId)
                CronUtil.schedule(scheduleId, cron) {
                    handler.obtainMessage(PRECISE_GROUP_SIGN_EXEC, taskId).sendToTarget()
                }
                preciseGroupSignSchedules[scheduleId] = cron
                LogUtil.i("注册群打卡精准调度 -> $taskId, cron=$cron")
            }
        }
        if (desiredCrons.isNotEmpty()) {
            warmUpGroupSignInAsync()
        }
    }

    private fun warmUpGroupSignInAsync() {
        if (groupSignInWarmedUp.get() || !groupSignInWarmupRunning.compareAndSet(false, true)) {
            return
        }
        scope.launch(Dispatchers.IO) {
            try {
                withTimeout(WakeProtocol.BOOTSTRAP_MS) { while (!moduleLoadInit) delay(200) }
                // 预初始化 FunctionPool，避免首个群打卡请求承担 ByteBuddy 代理生成耗时。
                FunctionPool.groupSignInManager
                groupSignInWarmedUp.set(true)
                LogUtil.d("群打卡功能代理预热完成")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                LogUtil.w("预热群打卡功能失败，将在执行时按需初始化: ${e.message}")
            } finally {
                groupSignInWarmupRunning.set(false)
            }
        }
    }

    fun startCorn() {
        val scheduler = CronUtil.scheduler
        if (scheduler.isStarted) {
            return
        }
        runAsync {
            TimeUtil.init()
            TaskSchedulePublisher.changed()
            CronUtil.setMatchSecond(true)
            scheduler.setTimeZone(TimeZone.getTimeZone("GMT+8"))
            try {
                CronUtil.start()
            } catch (e: Throwable) {
                LogUtil.e(e, "CronUtil.start error: ")
                ToastUtil.send("任务调度器启动失败，详情请查看日志")
            }
            LogUtil.i("CoreService 进程已经启动，启动时间 -> ${LocalDateTime.now()}")
            LogUtil.i("任务调度器启动成功")
            CronUtil.schedule(
                "task_timer",
                "0 */10 * * * *"
            ) {
                handler.sendEmptyMessage(AUTO_EXEC)
            }
            CronUtil.schedule(
                "check_update_task",
                "0 0 9/3 * * *"
            ) {
                ConfigUtil.checkUpdate()
            }
            if (scheduleListenerInstalled.compareAndSet(false, true)) {
                TaskScheduleEvents.addListener {
                    scope.launch(Dispatchers.IO) { refreshPreciseGroupSignTasks() }
                }
                scope.launch(Dispatchers.IO) {
                    QApplicationUtil.sessions.collect { refreshPreciseGroupSignTasks() }
                }
            }
            refreshPreciseGroupSignTasks()
            LogUtil.d("任务调度器存在任务：${scheduler.taskTable.ids}")
            // 宿主可能在任务到期后才重新启动，不能等待下一次十分钟 Cron 检查才补执行。
            // SplashActivityHook 也会触发一次检查，running 状态会合并重复请求。
            LogUtil.i("调度器启动后将在十秒内执行一次到期任务补偿检查")
            handler.sendEmptyMessageDelayed(AUTO_EXEC, 10_000)
        }
    }
}

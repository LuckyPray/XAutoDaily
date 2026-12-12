package me.teble.xposed.autodaily.shizuku

import android.app.AlarmManager
import android.content.Context
import android.os.Binder
import android.os.IBinder
import android.os.IInterface
import android.os.Parcel
import android.os.PowerManager
import android.os.Process
import android.util.Log
import org.json.JSONObject
import java.io.File
import java.lang.reflect.Proxy
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

internal object NativeAlarmTimer {
    @Volatile
    private var loaded = false

    @Synchronized
    fun ensureLoaded(context: Context): Boolean {
        if (loaded) return true
        val attempts = listOf(
            { System.loadLibrary("xa_native") },
            {
                val file = File(context.applicationInfo.nativeLibraryDir, "libxa_native.so")
                check(file.isFile) { "missing ${file.path}" }
                System.load(file.absolutePath)
            },
            {
                val abi = if (Process.is64Bit()) "arm64-v8a" else "armeabi-v7a"
                System.load("${context.applicationInfo.sourceDir}!/lib/$abi/libxa_native.so")
            },
        )
        for (attempt in attempts) {
            if (runCatching { attempt() }.isSuccess) {
                loaded = true
                return true
            }
        }
        return false
    }

    external fun nativeCreate(): LongArray?
    external fun nativeSet(timerFd: Int, epochMillis: Long): Boolean
    external fun nativeWait(epFd: Int, timerFd: Int, wakeFd: Int): Int
    external fun nativeSignal(wakeFd: Int)
    external fun nativeClose(epFd: Int, timerFd: Int, wakeFd: Int)
}

internal data class WakePlan(
    val target: Long,
    val checkAt: Long,
    val revision: Long,
    val attempts: Int = 0,
) {
    val active: Boolean get() = target > 0 && attempts < MAX_ATTEMPTS

    fun alarmAt(now: Long): Long = maxOf(checkAt - WakeProtocol.PRE_WAKE_MS, now + 1_000)

    fun catchUp(now: Long): WakePlan = if (active && checkAt < now - 1_000) {
        copy(checkAt = WakeProtocol.nextCronCheck(now, now), revision = revision + 1)
    } else {
        this
    }

    fun consumed(): WakePlan = copy(
        checkAt = WakeProtocol.nextCronCheck(checkAt + WakeProtocol.CRON_CHECK_MS, checkAt),
        revision = revision + 1,
        attempts = attempts + 1,
    )

    companion object {
        const val MAX_ATTEMPTS = 4

        fun replace(previous: WakePlan?, target: Long): WakePlan {
            require(target >= 0)
            return if (previous?.target == target) {
                previous
            } else {
                WakePlan(target, target, (previous?.revision ?: 0) + 1)
            }
        }
    }
}

/**
 * 守护进程内的预唤醒调度器：
 * - ADB 模式（UID 2000）直接在进程内通过 IAlarmManager 登记闹钟；
 * - Root 模式（UID 0）通过原生 CLOCK_REALTIME_ALARM + EPOLLWAKEUP timerfd 硬件唤醒；
 * - 初始化或运行时登记失败时自动切换到进程内定时器，全部失败时向宿主抛错以便重试。
 */
internal class DaemonAlarmScheduler(
    private val context: Context,
    private val directory: File,
    private val executor: Executor,
    private val isEnabled: (String) -> Boolean,
    private val onHostDue: (pkg: String, checkAt: Long) -> Unit,
) {
    private interface AlarmBackend {
        val name: String
        val isAlive: Boolean
        fun set(triggerAtEpochMs: Long)
        fun cancel()
        fun close()
    }

    private data class DueHost(val pkg: String, val checkAt: Long, val target: Long)

    private val lock = Any()
    private val file = File(directory, "wake-plans.json")
    private val power = context.getSystemService(Context.POWER_SERVICE) as PowerManager
    private val plans = mutableMapOf<String, WakePlan>()
    private var plansLoaded = false
    private var plansDirty = false
    private var armedAt: Long = 0L
    private var closed = false
    private var backend: AlarmBackend

    val backendName: String get() = synchronized(lock) { backend.name }

    @Volatile
    var lastAlarmAt: Long = 0L
        private set

    init {
        tryLoadPlansLocked()
        backend = createBackend()
        Log.i(TAG, "预唤醒调度后端已初始化: ${backend.name}")
    }

    fun getPlan(pkg: String): WakePlan? = synchronized(lock) { plans[pkg] }

    fun saveSchedule(pkg: String, nextAt: Long) {
        require(nextAt >= 0)
        synchronized(lock) {
            check(!closed) { "调度器已关闭" }
            val previous = plans[pkg]
            val updated = WakePlan.replace(previous, nextAt)
            if (updated != previous) {
                updatePlanLocked(pkg, updated)
                Log.i(TAG, "守护已保存宿主计划 $pkg target=$nextAt revision=${updated.revision}")
            }
            reconcileLocked(forceRearm = false, propagateError = true)
        }
    }

    fun reconcile(forceRearm: Boolean = false) {
        synchronized(lock) {
            if (!closed) {
                if (!plansLoaded) tryLoadPlansLocked()
                if (plansDirty && plansLoaded) flushPlansLocked()
                reconcileLocked(forceRearm = forceRearm, propagateError = false)
            }
        }
    }

    fun close() {
        val toClose: AlarmBackend
        synchronized(lock) {
            if (closed) return
            closed = true
            armedAt = 0L
            toClose = backend
        }
        runCatching { toClose.close() }
    }

    private fun reconcileLocked(forceRearm: Boolean, propagateError: Boolean) {
        val now = System.currentTimeMillis()
        var earliest = Long.MAX_VALUE
        for (pkg in WakeProtocol.hosts) {
            val previous = plans[pkg] ?: continue
            val plan = previous.catchUp(now)
            if (plan != previous) {
                updatePlanLocked(pkg, plan)
            }
            if (isEnabled(pkg) && plan.active) {
                earliest = minOf(earliest, plan.alarmAt(now))
            }
        }
        val nextAlarm = if (earliest == Long.MAX_VALUE) 0L else earliest
        if (!forceRearm && nextAlarm == armedAt && backend.isAlive) return
        if (nextAlarm == 0L) {
            runCatching { backend.cancel() }
            armedAt = 0L
            return
        }
        armLocked(nextAlarm, propagateError)
    }

    private fun armLocked(nextAlarm: Long, propagateError: Boolean) {
        if (!backend.isAlive) {
            switchToFallbackLocked("原闹钟后端已失效")
        }
        val firstAttempt = runCatching {
            backend.set(nextAlarm)
            armedAt = nextAlarm
            Log.i(TAG, "已登记预唤醒闹钟 at=$nextAlarm backend=${backend.name}")
        }
        if (firstAttempt.isSuccess) return

        val err = firstAttempt.exceptionOrNull()!!
        Log.w(TAG, "登记预唤醒闹钟失败 (${backend.name})，尝试降级: ${err.message}")
        armedAt = 0L
        if (backend !is FallbackAlarmBackend) {
            switchToFallbackLocked("登记闹钟失败")
            val fallbackAttempt = runCatching {
                backend.set(nextAlarm)
                armedAt = nextAlarm
                Log.i(TAG, "已降级登记预唤醒闹钟 at=$nextAlarm backend=${backend.name}")
            }
            if (fallbackAttempt.isSuccess) return
            armedAt = 0L
            if (propagateError) throw fallbackAttempt.exceptionOrNull()!!
        } else if (propagateError) {
            throw err
        }
    }

    private fun switchToFallbackLocked(reason: String) {
        if (backend is FallbackAlarmBackend) return
        val old = backend
        Log.w(TAG, "切换预唤醒调度后端为 fallback-timer ($reason)")
        backend = FallbackAlarmBackend(::dispatchAlarm)
        executor.execute { runCatching { old.close() } }
    }

    private fun onAlarmTriggered(releaseHandoffLock: () -> Unit) {
        val dueList = mutableListOf<DueHost>()
        try {
            synchronized(lock) {
                if (closed) return
                armedAt = 0L
                val now = System.currentTimeMillis()
                for (pkg in WakeProtocol.hosts) {
                    if (!isEnabled(pkg)) continue
                    val plan = plans[pkg] ?: continue
                    val current = plan.catchUp(now)
                    if (current != plan) {
                        updatePlanLocked(pkg, current)
                        continue
                    }
                    if (!current.active) continue
                    if (current.checkAt - now <= WakeProtocol.PRE_WAKE_MS + 2_000) {
                        // 先推进内存中的计划，避免存储异常导致每秒重复触发。
                        updatePlanLocked(pkg, current.consumed())
                        lastAlarmAt = now
                        dueList.add(DueHost(pkg, current.checkAt, current.target))
                    }
                }
                reconcileLocked(forceRearm = false, propagateError = false)
            }
            // 每个到期宿主独立并发执行唤醒，避免 QQ 与 TIM 同点到期时互相阻塞。
            for (due in dueList) {
                dispatchDueHost(due)
            }
        } finally {
            releaseHandoffLock()
        }
    }

    private fun dispatchDueHost(due: DueHost) {
        val wakeLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "XAutoDaily:wake:${due.pkg}").apply {
            setReferenceCounted(false)
        }
        val released = AtomicBoolean(false)
        val release = {
            if (released.compareAndSet(false, true) && wakeLock.isHeld) {
                runCatching { wakeLock.release() }
            }
        }
        try {
            wakeLock.acquire(30_000)
            executor.execute {
                try {
                    val stillValid = synchronized(lock) {
                        !closed && isEnabled(due.pkg) && plans[due.pkg]?.target == due.target
                    }
                    if (!stillValid) return@execute
                    Log.i(TAG, "预唤醒触发 ${due.pkg} target=${due.checkAt}")
                    onHostDue(due.pkg, due.checkAt)
                } catch (e: Exception) {
                    Log.e(TAG, "处理预唤醒失败 ${due.pkg}", e)
                } finally {
                    release()
                }
            }
        } catch (e: Exception) {
            release()
            Log.e(TAG, "提交宿主预唤醒任务失败 ${due.pkg}", e)
        }
    }

    /**
     * 必须在唤醒线程上同步取得 WakeLock 后再返回，以确保与内核 EPOLLWAKEUP / AMS alarmComplete 无缝交接。
     */
    private fun dispatchAlarm() {
        val wakeLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "XAutoDaily:alarm-handoff").apply {
            setReferenceCounted(false)
        }
        val released = AtomicBoolean(false)
        val release = {
            if (released.compareAndSet(false, true) && wakeLock.isHeld) {
                runCatching { wakeLock.release() }
            }
        }
        try {
            wakeLock.acquire(30_000)
            executor.execute { onAlarmTriggered(release) }
        } catch (e: Exception) {
            release()
            Log.e(TAG, "分发预唤醒失败", e)
        }
    }

    private fun dispatchTimeChanged() {
        executor.execute {
            synchronized(lock) {
                if (!closed) {
                    armedAt = 0L
                    reconcileLocked(forceRearm = true, propagateError = false)
                }
            }
        }
    }

    private fun onNativeBackendFailed() {
        executor.execute {
            synchronized(lock) {
                if (!closed && backend is NativeTimerFdBackend) {
                    armedAt = 0L
                    switchToFallbackLocked("timerfd 等待线程异常退出")
                    reconcileLocked(forceRearm = true, propagateError = false)
                }
            }
        }
    }

    private fun createBackend(): AlarmBackend {
        val uid = Process.myUid()
        if (uid == 2000) {
            runCatching { return ShellAlarmBackend(::dispatchAlarm) }
                .onFailure { Log.w(TAG, "初始化 Shell IAlarmManager 失败，将降级", it) }
        } else if (uid == 0) {
            runCatching {
                if (NativeAlarmTimer.ensureLoaded(context)) {
                    val fds = NativeAlarmTimer.nativeCreate()
                    if (fds != null && fds.size >= 4) {
                        val hasBlockSuspend = fds[3] != 0L
                        if (!hasBlockSuspend) {
                            Log.w(TAG, "缺少 CAP_BLOCK_SUSPEND，native timerfd 无法使用 EPOLLWAKEUP")
                        }
                        return NativeTimerFdBackend(
                            epFd = fds[0].toInt(),
                            timerFd = fds[1].toInt(),
                            wakeFd = fds[2].toInt(),
                            hasBlockSuspend = hasBlockSuspend,
                            onFired = ::dispatchAlarm,
                            onTimeChanged = ::dispatchTimeChanged,
                            onFailed = ::onNativeBackendFailed,
                        )
                    }
                }
            }.onFailure { Log.w(TAG, "初始化 Native timerfd 失败，将降级", it) }
        }
        return FallbackAlarmBackend(::dispatchAlarm)
    }

    private fun tryLoadPlansLocked(createParentIfMissing: Boolean = false): Boolean {
        if (plansLoaded) return true
        return try {
            val text = readFileAtomically(file, createParentIfMissing = createParentIfMissing)
            if (text != null) {
                val json = JSONObject(text)
                var mergedExisting = false
                WakeProtocol.hosts.forEach { pkg ->
                    json.optJSONObject(pkg)?.let {
                        if (pkg !in plans) {
                            plans[pkg] = WakePlan(
                                target = it.getLong("target"),
                                checkAt = it.getLong("checkAt"),
                                revision = it.getLong("revision"),
                                attempts = it.getInt("attempts"),
                            )
                            mergedExisting = true
                        } else {
                            // 内存中已有启动后新发布的计划，合并磁盘中其他宿主后继续标记待落盘。
                            plansDirty = true
                        }
                    }
                }
                if (mergedExisting) {
                    Log.i(TAG, "已恢复持久化唤醒计划: ${plans.keys}")
                }
            }
            plansLoaded = true
            true
        } catch (e: Exception) {
            Log.w(TAG, "读取唤醒计划失败，将在后续重试（暂不覆盖旧计划）", e)
            false
        }
    }

    private fun updatePlanLocked(pkg: String, plan: WakePlan) {
        plans[pkg] = plan
        plansDirty = true
        flushPlansLocked()
    }

    private fun flushPlansLocked() {
        // 读取旧计划文件成功前禁止回写，避免外部存储临时不可读时覆盖另一宿主的唤醒计划。
        if (!tryLoadPlansLocked(createParentIfMissing = true)) return
        runCatching {
            val json = JSONObject()
            plans.forEach { (name, item) ->
                json.put(
                    name,
                    JSONObject()
                        .put("target", item.target)
                        .put("checkAt", item.checkAt)
                        .put("revision", item.revision)
                        .put("attempts", item.attempts),
                )
            }
            writeFileAtomically(file, json.toString().toByteArray(Charsets.UTF_8))
            plansDirty = false
        }.onFailure { Log.w(TAG, "持久化唤醒计划失败，将在后续维护重试", it) }
    }

    /**
     * ADB 模式（UID 2000）进程内直接调用 IAlarmManager，不启动子进程。
     */
    private class ShellAlarmBackend(
        private val onFired: () -> Unit,
    ) : AlarmBackend {
        override val name = "shell-alarm"

        @Volatile
        override var isAlive: Boolean = true
            private set

        private val alarmBinder = Class.forName("android.os.ServiceManager")
            .getMethod("getService", String::class.java)
            .invoke(null, "alarm") as IBinder
        private val api = Class.forName("android.app.IAlarmManager")
        private val alarm = Class.forName("android.app.IAlarmManager\$Stub")
            .getMethod("asInterface", IBinder::class.java)
            .invoke(null, alarmBinder)
        private val listenerClass = Class.forName("android.app.IAlarmListener")
        private val setMethod = api.methods.first { it.name == "set" && it.parameterTypes.size == 11 }
        private val removeMethod = api.methods.first { it.name == "remove" && it.parameterTypes.size == 2 }
        private var currentListener: Any? = null

        @Synchronized
        override fun set(triggerAtEpochMs: Long) {
            check(isAlive) { "shell alarm backend closed" }
            cancel()
            val binder = AlarmBinder(onFired)
            val proxy = Proxy.newProxyInstance(listenerClass.classLoader, arrayOf(listenerClass)) { p, method, args ->
                when (method.name) {
                    "asBinder" -> binder
                    "hashCode" -> System.identityHashCode(p)
                    "equals" -> p === args?.firstOrNull()
                    "toString" -> "XAutoDailyAlarmListener"
                    else -> null
                }
            }
            // callingUid == 2000 且 workSource == null 时由 AlarmManagerService 自动赋予 Doze 豁免。
            setMethod.invoke(
                alarm,
                "com.android.shell",
                AlarmManager.RTC_WAKEUP,
                triggerAtEpochMs,
                0L,
                0L,
                0,
                null,
                proxy,
                "XAutoDaily:wake",
                null,
                null,
            )
            currentListener = proxy
        }

        @Synchronized
        override fun cancel() {
            val prev = currentListener ?: return
            currentListener = null
            runCatching { removeMethod.invoke(alarm, null, prev) }
        }

        @Synchronized
        override fun close() {
            isAlive = false
            cancel()
        }

        private class AlarmBinder(private val onFired: () -> Unit) : Binder(), IInterface {
            init {
                attachInterface(this, "android.app.IAlarmListener")
            }

            override fun asBinder(): IBinder = this

            override fun onTransact(code: Int, data: Parcel, reply: Parcel?, flags: Int): Boolean {
                if (code != FIRST_CALL_TRANSACTION) return super.onTransact(code, data, reply, flags)
                data.enforceInterface("android.app.IAlarmListener")
                val completion = data.readStrongBinder()
                try {
                    onFired()
                } finally {
                    runCatching {
                        val completed = Class.forName("android.app.IAlarmCompleteListener\$Stub")
                            .getMethod("asInterface", IBinder::class.java)
                            .invoke(null, completion)
                        Class.forName("android.app.IAlarmCompleteListener")
                            .getMethod("alarmComplete", IBinder::class.java)
                            .invoke(completed, this)
                    }.onFailure { Log.w(TAG, "闹钟完成回调失败", it) }
                }
                return true
            }
        }
    }

    /**
     * Root 模式（UID 0）使用 CLOCK_REALTIME_ALARM + EPOLLWAKEUP 实现内核级无空窗唤醒。
     * FD 仅在等待线程退出后的 finally 中在锁内统一关闭，彻底避免 FD 复用竞态。
     */
    private class NativeTimerFdBackend(
        private val epFd: Int,
        private val timerFd: Int,
        private val wakeFd: Int,
        hasBlockSuspend: Boolean,
        private val onFired: () -> Unit,
        private val onTimeChanged: () -> Unit,
        private val onFailed: () -> Unit,
    ) : AlarmBackend {
        override val name = if (hasBlockSuspend) "native-timerfd" else "native-timerfd(no-block-suspend)"

        private val fdLock = Any()
        private var stopped = false
        private var fdsClosed = false

        @Volatile
        override var isAlive: Boolean = true
            private set

        private val thread = Thread({
            var unexpectedExit = false
            try {
                while (true) {
                    val shouldStop = synchronized(fdLock) { stopped }
                    if (shouldStop) break
                    when (NativeAlarmTimer.nativeWait(epFd, timerFd, wakeFd)) {
                        1 -> if (!synchronized(fdLock) { stopped }) onFired()
                        2 -> if (!synchronized(fdLock) { stopped }) onTimeChanged()
                        0 -> break
                        else -> {
                            unexpectedExit = true
                            break
                        }
                    }
                }
            } finally {
                val notifyFailure = synchronized(fdLock) {
                    isAlive = false
                    val shouldNotify = unexpectedExit && !stopped
                    stopped = true
                    if (!fdsClosed) {
                        fdsClosed = true
                        NativeAlarmTimer.nativeClose(epFd, timerFd, wakeFd)
                    }
                    shouldNotify
                }
                if (notifyFailure) onFailed()
            }
        }, "xa-alarm-timerfd").apply {
            isDaemon = true
            start()
        }

        override fun set(triggerAtEpochMs: Long) {
            synchronized(fdLock) {
                check(!stopped && !fdsClosed && isAlive) { "timerfd backend unavailable" }
                check(NativeAlarmTimer.nativeSet(timerFd, triggerAtEpochMs)) { "timerfd_settime failed" }
            }
        }

        override fun cancel() {
            synchronized(fdLock) {
                if (!stopped && !fdsClosed) {
                    NativeAlarmTimer.nativeSet(timerFd, 0L)
                }
            }
        }

        override fun close() {
            synchronized(fdLock) {
                if (stopped) return
                stopped = true
                isAlive = false
                if (!fdsClosed) {
                    NativeAlarmTimer.nativeSet(timerFd, 0L)
                    NativeAlarmTimer.nativeSignal(wakeFd)
                }
            }
            runCatching { thread.join(2_000) }
        }
    }

    private class FallbackAlarmBackend(
        private val onFired: () -> Unit,
    ) : AlarmBackend {
        override val name = "fallback-timer"

        @Volatile
        override var isAlive: Boolean = true
            private set

        private val scheduler = Executors.newSingleThreadScheduledExecutor { r ->
            Thread(r, "xa-alarm-fallback").apply { isDaemon = true }
        }
        private var future: ScheduledFuture<*>? = null

        @Synchronized
        override fun set(triggerAtEpochMs: Long) {
            check(isAlive) { "fallback backend closed" }
            future?.cancel(false)
            val delayMs = (triggerAtEpochMs - System.currentTimeMillis()).coerceAtLeast(1_000L)
            future = scheduler.schedule(onFired, delayMs, TimeUnit.MILLISECONDS)
        }

        @Synchronized
        override fun cancel() {
            future?.cancel(false)
            future = null
        }

        @Synchronized
        override fun close() {
            isAlive = false
            cancel()
            scheduler.shutdownNow()
        }
    }

    companion object {
        private const val TAG = "XALog"
    }
}

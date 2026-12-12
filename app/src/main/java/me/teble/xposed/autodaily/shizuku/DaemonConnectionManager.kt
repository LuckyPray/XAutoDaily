package me.teble.xposed.autodaily.shizuku

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import me.teble.xposed.autodaily.BuildConfig
import me.teble.xposed.autodaily.IUserService
import me.teble.xposed.autodaily.application.xaApp
import me.teble.xposed.autodaily.config.PACKAGE_NAME_QQ
import me.teble.xposed.autodaily.config.PACKAGE_NAME_TIM
import me.teble.xposed.autodaily.ui.ConfUnit
import rikka.shizuku.Shizuku
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

data class WakeTestResult(
    val packageName: String,
    val running: Boolean,
    val summary: String,
    val steps: List<Step>,
    val details: String,
) {
    val hostName: String get() = if (packageName == PACKAGE_NAME_QQ) "QQ" else "TIM"

    data class Step(val title: String, val result: String, val success: Boolean? = null)
}

/**
 * 管理模块应用与守护进程的连接与唤醒检查，所有 Compose 状态变更统一在主线程执行。
 */
object DaemonConnectionManager {
    private sealed interface PeekResult {
        data object Absent : PeekResult
        data class Present(val binder: IBinder) : PeekResult
        data object Uncertain : PeekResult
    }

    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainHandler = Handler(Looper.getMainLooper())
    private val mutex = Mutex()
    private val configMutex = Mutex()
    private val configRevision = AtomicLong(0)
    private val configSyncPending = AtomicBoolean(false)
    private val applicationReady = CompletableDeferred<Unit>()

    @Volatile
    private var service: IUserService? = null

    @Volatile
    private var connection: ServiceConnection? = null

    @Volatile
    private var retiringBinder: IBinder? = null

    @Volatile
    private var retiringDied: CompletableDeferred<Unit>? = null

    private var recoveryJob: Job? = null
    private var configRetryJob: Job? = null

    var running by mutableStateOf(false)
        private set
    var starting by mutableStateOf(false)
        private set
    var error by mutableStateOf("")
        private set

    private val wakeTestResults = mutableStateMapOf<String, WakeTestResult>()
    private var wakeTestPackage by mutableStateOf<String?>(null)
    val wakeTestResult: WakeTestResult? get() = wakeTestPackage?.let { wakeTestResults[it] }
    val wakeTestVisible: Boolean get() = wakeTestPackage != null
    private val wakeTestJobs = mutableMapOf<String, Job>()

    private val preferences get() = xaApp.getSharedPreferences("task_daemon", 0)
    val paused: Boolean get() = preferences.getBoolean("paused", false)

    private val installedUpdatedAt: Long by lazy {
        runCatching {
            xaApp.packageManager.getPackageInfo(BuildConfig.APPLICATION_ID, 0).lastUpdateTime
        }.getOrDefault(0L)
    }
    private val installedApkPath: String by lazy { xaApp.applicationInfo.sourceDir }

    private val androidUserId: Int by lazy { xaApp.applicationInfo.uid / 100000 }

    private val serviceArgs: Shizuku.UserServiceArgs by lazy {
        val versionHash = (31 * installedUpdatedAt.hashCode() + installedApkPath.hashCode() + WakeProtocol.VERSION) and Int.MAX_VALUE
        Shizuku.UserServiceArgs(ComponentName(BuildConfig.APPLICATION_ID, UserService::class.java.name))
            .daemon(true)
            .processNameSuffix(if (androidUserId == 0) "service" else "service_u$androidUserId")
            .debuggable(BuildConfig.DEBUG)
            .version(versionHash)
            .apply {
                // 非主用户（工作资料/多空间）使用独立 tag，避免多用户共享同一 Shizuku 时互相移除守护。
                if (androidUserId != 0) tag("u$androidUserId")
            }
    }

    private fun onMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else mainHandler.post(block)
    }

    private fun newConnection(awaiting: CompletableDeferred<IUserService>) = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            if (connection !== this) return
            if (binder == null || !binder.pingBinder()) {
                awaiting.completeExceptionally(IllegalStateException("守护服务连接异常"))
                return
            }
            val remote = IUserService.Stub.asInterface(binder)
            runCatching {
                binder.linkToDeath({
                    if (service?.asBinder() == binder) {
                        clearConnection(shouldRecover = true)
                    }
                }, 0)
                awaiting.complete(remote)
            }.onFailure { awaiting.completeExceptionally(it) }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            if (connection === this) {
                awaiting.completeExceptionally(IllegalStateException("守护连接已断开"))
                clearConnection(shouldRecover = true)
            }
        }
    }

    fun initialize() {
        applicationReady.complete(Unit)
        if (ConfUnit.keepAlive && !paused) {
            scope.launch { runCatching { ensureConnected() } }
        }
    }

    fun onShizukuDead() {
        clearConnection(shouldRecover = false)
    }

    private fun clearConnection(shouldRecover: Boolean) {
        service = null
        ShizukuApi.clearUserServiceBinder()
        onMain { running = false }
        if (shouldRecover && applicationReady.isCompleted && ConfUnit.keepAlive && !paused) {
            recover()
        }
    }

    @Synchronized
    fun recover() {
        if (recoveryJob?.isActive == true) return
        recoveryJob = scope.launch {
            withTimeoutOrNull(5_000) { applicationReady.await() } ?: return@launch
            if (!ConfUnit.keepAlive || paused) return@launch
            repeat(3) { attempt ->
                delay((attempt + 1) * 1_500L)
                if (!ConfUnit.keepAlive || paused || !Shizuku.pingBinder() ||
                    Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED
                ) return@launch
                if (runCatching { ensureConnected() }.isSuccess) return@launch
            }
        }
    }

    suspend fun ensureConnected(): IUserService = mutex.withLock {
        withTimeout(5_000) { applicationReady.await() }
        check(ConfUnit.keepAlive && !paused) { "任务守护未启用或已手动停止" }
        check(Shizuku.pingBinder() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) {
            "Shizuku 未运行或未授权"
        }
        service?.takeIf { it.asBinder().isBinderAlive && running }?.let { active ->
            // 此前外部存储不可写导致配置同步失败时，复用连接前顺带补同步最新配置。
            if (configSyncPending.get()) {
                val rev = configRevision.get()
                runCatching {
                    ShizukuConfigStore.saveCurrent()
                    active.reloadConfig()
                    if (configRevision.get() == rev) configSyncPending.set(false)
                }.onFailure {
                    Log.w("XALog", "复用守护连接时补同步配置失败", it)
                }
            }
            return@withLock active
        }

        try {
            withContext(Dispatchers.Main.immediate) {
                starting = true
                error = ""
            }
            check(awaitRetiringDaemon(5_000)) { "旧守护正在退出，请稍后再试" }
            // 首次绑定或覆盖更新后先探测已有守护实例；若存在旧版本守护先显式移除并等待退出，
            // 若探测回调超时（Uncertain）则中止本次绑定交由重试，避免新旧守护重叠。
            when (val existing = peekExistingDaemon()) {
                PeekResult.Absent -> Unit
                PeekResult.Uncertain -> error("检测守护状态超时，请稍后重试")
                is PeekResult.Present -> {
                    if (!matchesCurrentBuild(IUserService.Stub.asInterface(existing.binder))) {
                        Log.w("XALog", "检测到旧版本守护进程，先停止并等待其退出")
                        val removed = removeDaemonService(null, existing.binder)
                        check(removed) { "停止旧守护失败，请稍后重试" }
                        check(awaitRetiringDaemon(5_000)) { "旧守护正在退出，请稍后再试" }
                    }
                }
            }
            val revBeforeSave = configRevision.get()
            ShizukuConfigStore.saveCurrent()
            var verified: IUserService? = null
            for (attempt in 0..1) {
                val deferred = CompletableDeferred<IUserService>()
                val listener = newConnection(deferred)
                connection = listener
                withContext(Dispatchers.Main) { Shizuku.bindUserService(serviceArgs, listener) }
                val candidate = withTimeout(10_000) { deferred.await() }
                if (matchesCurrentBuild(candidate)) {
                    verified = candidate
                    break
                }
                connection = null
                val removed = removeDaemonService(listener, candidate.asBinder())
                check(removed) { "停止旧守护失败，请稍后重试" }
                check(attempt == 0) { "守护仍是旧版本，请停止后重新启动" }
                check(awaitRetiringDaemon(3_000)) { "旧守护正在退出，请稍后再试" }
                Log.w("XALog", "守护安装版本不一致，等待重建")
                delay(400)
            }
            val remote = checkNotNull(verified)
            withTimeout(10_000) {
                while (!remote.isRunning) delay(100)
            }
            service = remote
            ShizukuApi.initBinder(remote.asBinder())
            // 每次实际完成绑定后均落盘并主动刷新一次配置，避免此前保存失败后重连同版本守护时停留在旧配置。
            val revBeforeReload = configRevision.get()
            ShizukuConfigStore.saveCurrent()
            remote.reloadConfig()
            if (configRevision.get() == revBeforeReload && revBeforeReload >= revBeforeSave) {
                configSyncPending.set(false)
            }
            check(!paused && ConfUnit.keepAlive) { "任务守护已关闭" }
            withContext(Dispatchers.Main.immediate) { running = true }
            val info = remote.daemonInfo
            Log.i("XALog", "模块已连接守护 pid=${info.getInt("daemonPid")} alarm=${info.getString("alarmBackend")}")
            remote
        } catch (e: CancellationException) {
            val isTimeout = e is TimeoutCancellationException
            withContext(NonCancellable) {
                if (isTimeout) {
                    withContext(Dispatchers.Main.immediate) { error = "连接守护进程超时" }
                    Log.w("XALog", "连接守护进程超时")
                }
                clearConnection(shouldRecover = false)
                val prev = connection
                connection = null
                if (prev != null) {
                    runCatching {
                        withContext(Dispatchers.Main) { Shizuku.unbindUserService(serviceArgs, prev, false) }
                    }
                }
            }
            throw e
        } catch (e: Exception) {
            val msg = e.message ?: e.javaClass.simpleName
            withContext(NonCancellable) {
                if (ConfUnit.keepAlive && !paused) {
                    withContext(Dispatchers.Main.immediate) { error = msg }
                }
                clearConnection(shouldRecover = false)
                val prev = connection
                connection = null
                if (prev != null) {
                    runCatching {
                        withContext(Dispatchers.Main) { Shizuku.unbindUserService(serviceArgs, prev, false) }
                    }
                }
            }
            Log.w("XALog", "连接守护进程失败: $msg")
            throw e
        } finally {
            // 使用非挂起主线程回调，确保即使外层协程已取消也能重置 starting，避免首页卡片卡死。
            onMain { starting = false }
        }
    }

    private fun matchesCurrentBuild(remote: IUserService): Boolean = runCatching {
        val info = remote.daemonInfo
        info.getInt("protocol") == WakeProtocol.VERSION &&
            info.getInt("versionCode") == BuildConfig.VERSION_CODE &&
            info.getLong("updatedAt") == installedUpdatedAt &&
            info.getString("apkPath") == installedApkPath
    }.getOrDefault(false)

    private suspend fun peekExistingDaemon(): PeekResult {
        if (!Shizuku.pingBinder() || Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
            return PeekResult.Uncertain
        }
        val deferred = CompletableDeferred<IBinder?>()
        val conn = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                deferred.complete(binder?.takeIf { it.isBinderAlive })
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                deferred.complete(null)
            }
        }
        var peeked = false
        return try {
            val rc = withContext(Dispatchers.Main) {
                peeked = true
                Shizuku.peekUserService(serviceArgs, conn)
            }
            if (rc < 0) {
                PeekResult.Absent
            } else {
                val binder = withTimeoutOrNull(1_500) { deferred.await() }
                if (binder != null) PeekResult.Present(binder) else PeekResult.Uncertain
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("XALog", "探测已有守护进程失败", e)
            PeekResult.Uncertain
        } finally {
            if (peeked) {
                withContext(NonCancellable) {
                    runCatching {
                        withContext(Dispatchers.Main) { Shizuku.unbindUserService(serviceArgs, conn, false) }
                    }
                }
            }
        }
    }

    private suspend fun awaitRetiringDaemon(timeoutMs: Long): Boolean {
        val binder = retiringBinder ?: return true
        if (!binder.isBinderAlive) {
            retiringBinder = null
            retiringDied = null
            return true
        }
        val died = retiringDied ?: return !binder.isBinderAlive
        withTimeoutOrNull(timeoutMs) { died.await() }
        val dead = !binder.isBinderAlive
        if (dead && retiringBinder === binder) {
            retiringBinder = null
            retiringDied = null
        }
        return dead
    }

    private suspend fun removeDaemonService(prev: ServiceConnection?, oldBinder: IBinder?): Boolean =
        withContext(NonCancellable) {
            if (!Shizuku.pingBinder() || Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
                return@withContext false
            }
            val died = CompletableDeferred<Unit>()
            val recipient = IBinder.DeathRecipient {
                if (retiringBinder === oldBinder) {
                    retiringBinder = null
                    retiringDied = null
                }
                died.complete(Unit)
            }
            val watching = oldBinder != null && oldBinder.isBinderAlive && runCatching {
                oldBinder.linkToDeath(recipient, 0)
                true
            }.getOrDefault(false)

            var removed = runCatching {
                withContext(Dispatchers.Main) { Shizuku.unbindUserService(serviceArgs, null, true) }
                true
            }.onFailure {
                Log.w("XALog", "移除守护进程失败", it)
            }.getOrDefault(false)
            if (!removed && oldBinder != null && oldBinder.isBinderAlive) {
                removed = runCatching {
                    IUserService.Stub.asInterface(oldBinder).exit()
                    true
                }.onFailure {
                    Log.w("XALog", "直接退出守护进程失败", it)
                }.getOrDefault(false)
            }

            if (removed || oldBinder == null || !oldBinder.isBinderAlive) {
                // Shizuku 13.1.5 的 unbindUserService(remove=true) 不会清理客户端 ShizukuServiceConnections 缓存；
                // 移除确认后再以 remove=false 清掉本地连接缓存，避免旧死亡回调波及新监听器。
                runCatching {
                    withContext(Dispatchers.Main) { Shizuku.unbindUserService(serviceArgs, prev, false) }
                }
            }

            if (removed) {
                // 仅在移除/退出请求确实发出后才登记 retiringBinder，避免请求失败时永久卡死在等待旧守护退出。
                if (watching && oldBinder.isBinderAlive) {
                    retiringBinder = oldBinder
                    retiringDied = died
                    awaitRetiringDaemon(3_000)
                }
            } else if (watching) {
                runCatching { oldBinder.unlinkToDeath(recipient, 0) }
            }
            removed
        }

    /**
     * 尝试停止并移除守护进程。
     * - 未连接时探测返回 Absent：仍发送一次 remove=true，清除可能仍在启动中的服务端记录；
     * - 未连接时探测返回 Uncertain 且 Shizuku 在线：无法追踪旧实例退出，直接返回 false 交由重试，避免快速重启造成重叠；
     * - 移除失败且旧守护仍存活：保留现有连接并返回 false，避免界面误显示已停止。
     */
    private suspend fun stopDaemonLocked(): Boolean {
        val prev = connection
        val remote = service
        val oldBinder = when {
            remote != null -> remote.asBinder()
            else -> when (val peeked = peekExistingDaemon()) {
                PeekResult.Absent -> null
                is PeekResult.Present -> peeked.binder
                PeekResult.Uncertain -> {
                    val shizukuReady = Shizuku.pingBinder() &&
                        Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
                    if (shizukuReady) return false
                    connection = null
                    clearConnection(shouldRecover = false)
                    return true
                }
            }
        }
        val removed = removeDaemonService(prev, oldBinder)
        val shizukuReady = Shizuku.pingBinder() &&
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        if (!removed && ((oldBinder != null && oldBinder.isBinderAlive) || (oldBinder == null && shizukuReady))) {
            return false
        }
        connection = null
        clearConnection(shouldRecover = false)
        return true
    }

    suspend fun start() {
        configRevision.incrementAndGet()
        preferences.edit().putBoolean("paused", false).commit()
        ensureConnected().reloadConfig()
    }

    suspend fun stop() {
        configRevision.incrementAndGet()
        preferences.edit().putBoolean("paused", true).commit()
        // 停止守护与配置落盘解耦：即使外部存储不可写，也必须尝试解绑与移除守护。
        runCatching { ShizukuConfigStore.saveCurrent() }
            .onFailure {
                configSyncPending.set(true)
                Log.w("XALog", "停止守护前保存配置失败，仍将继续停止守护", it)
            }
        val stopped = withContext(NonCancellable) {
            mutex.withLock { stopDaemonLocked() }
        }
        if (!stopped) {
            preferences.edit().putBoolean("paused", false).commit()
            // 停止失败回滚 paused 后立即恢复磁盘配置，并触发 configChanged() 复用失败重试机制，
            // 避免后续 reloadConfig() 按已落盘的关闭配置关掉仍在运行的守护。
            runCatching { ShizukuConfigStore.saveCurrent() }
                .onFailure {
                    configSyncPending.set(true)
                    Log.w("XALog", "停止失败后回滚守护配置失败，交由后台重试", it)
                }
            configChanged()
            error("停止失败，守护仍在运行")
        }
    }

    fun configChanged() {
        val expectedRevision = configRevision.incrementAndGet()
        configSyncPending.set(true)
        scope.launch {
            val synced = configMutex.withLock {
                syncConfigLocked(expectedRevision)
            }
            if (!synced) scheduleConfigSyncRetry()
        }
    }

    private suspend fun syncConfigLocked(expectedRevision: Long): Boolean {
        return runCatching {
            withTimeout(5_000) { applicationReady.await() }
            val keepAliveEnabled = ConfUnit.keepAlive && !paused
            if (!keepAliveEnabled) {
                val savedOk = runCatching { ShizukuConfigStore.saveCurrent() }
                    .onFailure { Log.w("XALog", "关闭守护时保存配置失败，仍将继续停止守护", it) }
                    .isSuccess
                // 模块重启后可能在重连完成前关闭总开关；即使尚未持有 service，也要直接移除旧守护实例。
                val stopped = withContext(NonCancellable) {
                    mutex.withLock {
                        // 获取锁后再次校验当前开关与版本号，防止旧的异步停止请求关闭刚启动的守护。
                        if (configRevision.get() != expectedRevision || (ConfUnit.keepAlive && !paused)) {
                            return@withLock true
                        }
                        stopDaemonLocked()
                    }
                }
                if (stopped && savedOk && configRevision.get() == expectedRevision) {
                    configSyncPending.set(false)
                }
                return stopped && savedOk
            }
            ShizukuConfigStore.saveCurrent()
            val active = service?.takeIf { it.asBinder().isBinderAlive }
            if (active != null) {
                active.reloadConfig()
            } else {
                ensureConnected().reloadConfig()
            }
            if (configRevision.get() == expectedRevision) {
                configSyncPending.set(false)
            }
            true
        }.onFailure {
            Log.w("XALog", "更新任务守护配置失败，将在后台重试", it)
        }.getOrDefault(false)
    }

    @Synchronized
    private fun scheduleConfigSyncRetry() {
        if (configRetryJob?.isActive == true) return
        configRetryJob = scope.launch {
            var delayMs = 5_000L
            repeat(15) {
                delay(delayMs)
                if (!configSyncPending.get()) return@launch
                val ok = configMutex.withLock {
                    if (!configSyncPending.get()) true else syncConfigLocked(configRevision.get())
                }
                if (ok) return@launch
                delayMs = (delayMs * 2).coerceAtMost(60_000L)
            }
        }
    }

    @Synchronized
    fun testWake(packageName: String) {
        val hostName = when (packageName) {
            PACKAGE_NAME_QQ -> "QQ"
            PACKAGE_NAME_TIM -> "TIM"
            else -> return
        }
        onMain {
            wakeTestPackage = packageName
            if (wakeTestJobs[packageName]?.isActive != true) {
                wakeTestResults[packageName] = WakeTestResult(
                    packageName = packageName,
                    running = true,
                    summary = "正在尝试唤醒 $hostName…",
                    steps = emptyList(),
                    details = "",
                )
            }
        }
        if (wakeTestJobs[packageName]?.isActive == true) return
        wakeTestJobs[packageName] = scope.launch {
            val prerequisite = when {
                !Shizuku.pingBinder() -> "请先启动 Shizuku"
                Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED -> "请先授权 Shizuku"
                !ConfUnit.keepAlive -> "请先开启任务守护"
                paused -> "请先在首页运行任务守护"
                !(if (packageName == PACKAGE_NAME_QQ) ConfUnit.qKeepAlive else ConfUnit.timKeepAlive) ->
                    "请先开启 $hostName 任务守护"
                else -> null
            }
            if (prerequisite != null) {
                publishWakeResult(
                    WakeTestResult(packageName, running = false, summary = prerequisite, steps = emptyList(), details = prerequisite),
                )
                return@launch
            }
            try {
                val remote = ensureConnected()
                val bundle = withTimeout(25_000) { remote.testWake(packageName) }
                publishWakeResult(parseWakeBundle(packageName, hostName, bundle))
            } catch (e: CancellationException) {
                if (e !is TimeoutCancellationException) throw e
                publishWakeResult(
                    WakeTestResult(packageName, running = false, summary = "唤醒超时，请重试", steps = emptyList(), details = "超时"),
                )
            } catch (e: Exception) {
                Log.w("XALog", "$packageName 唤醒测试失败", e)
                publishWakeResult(
                    WakeTestResult(
                        packageName = packageName,
                        running = false,
                        summary = "唤醒测试失败: ${e.message ?: e.javaClass.simpleName}",
                        steps = emptyList(),
                        details = e.stackTraceToString(),
                    ),
                )
            }
        }
    }

    private suspend fun publishWakeResult(result: WakeTestResult) {
        withContext(Dispatchers.Main.immediate) {
            wakeTestResults[result.packageName] = result
        }
    }

    private fun parseWakeBundle(pkg: String, hostName: String, bundle: Bundle): WakeTestResult {
        fun mapStep(title: String, state: String?, passedText: String, failedText: String) = when (state) {
            "passed" -> WakeTestResult.Step(title, passedText, true)
            "failed" -> WakeTestResult.Step(title, failedText, false)
            "unsupported" -> WakeTestResult.Step(title, "系统不支持", false)
            "not_needed" -> WakeTestResult.Step(title, "无需恢复", null)
            else -> WakeTestResult.Step(title, "未检查", null)
        }
        val connected = bundle.getBoolean("connected")
        val ready = bundle.getBoolean("hostReady")
        val steps = listOf(
            WakeTestResult.Step("任务守护", "运行中", true),
            mapStep("唤醒 $hostName", bundle.getString("provider"), "已拉起", "失败"),
            WakeTestResult.Step("模块回连", if (connected) "已连接" else "未连接", connected),
            WakeTestResult.Step("账号状态", if (!connected) "未确认" else if (ready) "已登录" else "未就绪", if (connected) ready else null),
            mapStep("防冻结保护", bundle.getString("protection"), "可用", "未生效"),
            mapStep("恢复系统冻结", bundle.getString("restore"), "正常", "待重试"),
        )
        return WakeTestResult(
            packageName = pkg,
            running = false,
            summary = bundle.getString("summary").orEmpty(),
            steps = steps,
            details = bundle.getString("details").orEmpty(),
        )
    }

    fun dismissWakeTest() {
        onMain { wakeTestPackage = null }
    }
}

/**
 * 开机、模块更新或系统时间变化后恢复守护连接并重新校准预唤醒闹钟。
 */
class DaemonBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        DaemonConnectionManager.scope.launch {
            try {
                // 限制在广播超时时间内完成，避免触发 ANR。
                withTimeoutOrNull(6_000) {
                    runCatching { DaemonConnectionManager.ensureConnected().reloadConfig() }
                }
            } finally {
                pending.finish()
            }
        }
    }
}
